package com.vivocam.ios

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Memory-safe (Zero-OOM) Flash-Immune Gimbal-Lock EIS + Locked 30.000 FPS Real-Time Pacing Engine.
 *
 * Key properties:
 *  1) Zero Optical Flow / Zero synthetic pixel morphing -> zero flash ghosting & near-instant processing.
 *  2) Flash-Immune motion estimation -> ignores sudden luma jumps (>25) caused by torch/strobe pop.
 *  3) Real-Time Pacing onto exact 30.000 FPS (33,333 us) timeline -> even if the sensor drops a frame
 *     during dark scenes or JPEG flash capture, playback stays strictly 30.000 FPS at 1.0x real-time speed
 *     (never 2x fast!).
 *  4) Single-Pass Warp -> combines EIS translational stabilization + 5.5% border crop + optional 0.5x
 *     Perspective Warp into one reusable scratch buffer.
 */
object LiveStabilizer {
    private const val CROP_MARGIN = 0.055f // 5.5% border margin
    const val TARGET_STEP_NS = 33_333_333L // Exact 30.000 FPS (33.333 ms)
    const val TARGET_STEP_US = 33_333L

    class Prepared30FpsStream(
        private val rawFrames: List<Frame>,
        private val normTs: LongArray,
        private val corrX: FloatArray,
        private val corrY: FloatArray,
        private val w: Int,
        private val h: Int,
        val totalOutFrames: Int,
        private val perspMapX: IntArray?,
        private val perspMapY: IntArray?
    ) {
        private val warpScratch = ByteArray(w * h * 3 / 2)
        private var lastRenderedSrcIdx = -1

        fun timestampUsAt(outIdx: Int): Long = outIdx * TARGET_STEP_US

        /**
         * Returns the stabilized (and optionally 0.5x perspective-warped) I420 frame at exact 30.000 FPS
         * real-time grid position `outIdx`. Uses nearest real-time frame hold (no morphing/blending).
         */
        fun getFrameBytesAt(outIdx: Int): ByteArray {
            val targetTs = outIdx * TARGET_STEP_NS
            var srcIdx = 0
            while (srcIdx < normTs.size - 1 && normTs[srcIdx + 1] <= targetTs) {
                srcIdx++
            }
            // Pick closer of srcIdx and srcIdx + 1
            if (srcIdx + 1 < normTs.size) {
                val dCurr = abs(targetTs - normTs[srcIdx])
                val dNext = abs(normTs[srcIdx + 1] - targetTs)
                if (dNext < dCurr) srcIdx++
            }

            if (srcIdx == lastRenderedSrcIdx) {
                return warpScratch
            }
            lastRenderedSrcIdx = srcIdx

            val raw = rawFrames[srcIdx].data
            val cx = corrX[srcIdx]
            val cy = corrY[srcIdx]

            if (perspMapX != null && perspMapY != null) {
                applyCombinedEisAndPerspectiveI420(raw, warpScratch, w, h, perspMapX, perspMapY, cx, cy)
            } else {
                warpAndCropSubPixelI420Into(raw, warpScratch, w, h, cx, cy)
            }
            return warpScratch
        }
    }

    fun prepareStabilized30FpsStream(
        rawFrames: List<Frame>,
        w: Int,
        h: Int,
        rotation: Int = 90,
        isFrontCamera: Boolean = false,
        perspective: PerspectiveConfig = PerspectiveConfig.NONE
    ): Prepared30FpsStream {
        val n = rawFrames.size

        val (perspMapX, perspMapY) = if (perspective.isActive && w >= 64 && h >= 64) {
            PerspectiveEngine.buildPerspectiveMaps(w, h, rotation, isFrontCamera, perspective)
        } else {
            Pair(null, null)
        }

        // Build clean real-time timeline from sensor timestamps
        val normTs = LongArray(n)
        normTs[0] = 0L
        for (i in 1 until n) {
            val sDt = rawFrames[i].sensorTs - rawFrames[i - 1].sensorTs
            val aDt = rawFrames[i].ts - rawFrames[i - 1].ts
            val rawDt = if (sDt in 5_000_000L..500_000_000L) sDt else aDt
            // Preserve true elapsed time up to 180ms per gap so dark/flash shots NEVER speed up to 2x!
            val cleanDt = if (rawDt > 0L) rawDt.coerceIn(10_000_000L, 180_000_000L) else TARGET_STEP_NS
            normTs[i] = normTs[i - 1] + cleanDt
        }

        val totalOutFrames = ((normTs.last() / TARGET_STEP_NS).toInt() + 1).coerceIn(2, 240)

        if (n < 4 || w < 64 || h < 64) {
            return Prepared30FpsStream(
                rawFrames, normTs, FloatArray(n), FloatArray(n), w, h,
                totalOutFrames, perspMapX, perspMapY
            )
        }

        // Step 1: Flash-immune sub-pixel frame-to-frame camera motion estimation (dx, dy)
        val stepX = FloatArray(n)
        val stepY = FloatArray(n)
        for (i in 1 until n) {
            if (abs(rawFrames[i].luma - rawFrames[i - 1].luma) > 25) {
                // Skip motion estimation across sudden flash brightness transitions
                stepX[i] = 0f
                stepY[i] = 0f
            } else {
                val (dx, dy) = estimateSubPixelMotionI420(rawFrames[i - 1].data, rawFrames[i].data, w, h)
                stepX[i] = dx
                stepY[i] = dy
            }
        }

        // Step 2: Cumulative raw camera trajectory
        val pathX = FloatArray(n)
        val pathY = FloatArray(n)
        for (i in 1 until n) {
            pathX[i] = pathX[i - 1] + stepX[i]
            pathY[i] = pathY[i - 1] + stepY[i]
        }

        // Step 3: Gimbal-Lock + Tripod Deadzone Trajectory Filter
        val maxShiftX = w * CROP_MARGIN * 0.94f
        val maxShiftY = h * CROP_MARGIN * 0.94f

        val meanX = pathX.average().toFloat()
        val meanY = pathY.average().toFloat()
        var maxDevX = 0f
        var maxDevY = 0f
        for (i in 0 until n) {
            maxDevX = maxOf(maxDevX, abs(pathX[i] - meanX))
            maxDevY = maxOf(maxDevY, abs(pathY[i] - meanY))
        }

        val smoothX = FloatArray(n)
        val smoothY = FloatArray(n)
        val radius = 14
        val sigma = 7.0f
        val gWeights = FloatArray(radius + 1) { k -> exp(-(k * k) / (2f * sigma * sigma)) }
        for (i in 0 until n) {
            var sx = 0f
            var sy = 0f
            var sw = 0f
            for (k in -radius..radius) {
                val idx = (i + k).coerceIn(0, n - 1)
                val wt = gWeights[abs(k)]
                sx += pathX[idx] * wt
                sy += pathY[idx] * wt
                sw += wt
            }
            smoothX[i] = sx / sw
            smoothY[i] = sy / sw
        }

        val tripodBlendX = (1f - (maxDevX / (maxShiftX * 1.4f))).coerceIn(0.35f, 0.92f)
        val tripodBlendY = (1f - (maxDevY / (maxShiftY * 1.4f))).coerceIn(0.35f, 0.92f)

        val corrX = FloatArray(n)
        val corrY = FloatArray(n)
        for (i in 0 until n) {
            val targetX = smoothX[i] * (1f - tripodBlendX) + meanX * tripodBlendX
            val targetY = smoothY[i] * (1f - tripodBlendY) + meanY * tripodBlendY
            val rawCx = targetX - pathX[i]
            val rawCy = targetY - pathY[i]
            corrX[i] = maxShiftX * tanh((rawCx / maxOf(1f, maxShiftX)).toDouble()).toFloat()
            corrY[i] = maxShiftY * tanh((rawCy / maxOf(1f, maxShiftY)).toDouble()).toFloat()
        }

        return Prepared30FpsStream(
            rawFrames, normTs, corrX, corrY, w, h,
            totalOutFrames, perspMapX, perspMapY
        )
    }

    private fun applyCombinedEisAndPerspectiveI420(
        src: ByteArray,
        dst: ByteArray,
        w: Int,
        h: Int,
        mapX: IntArray,
        mapY: IntArray,
        shiftX: Float,
        shiftY: Float
    ) {
        val scale = 1f - 2f * CROP_MARGIN
        val scale256 = (scale * 256f).roundToInt()
        val originX256 = ((w * CROP_MARGIN - shiftX) * 256f).roundToInt()
        val originY256 = ((h * CROP_MARGIN - shiftY) * 256f).roundToInt()
        val maxFixedX = ((w - 2) * 256).coerceAtLeast(0)
        val maxFixedY = ((h - 2) * 256).coerceAtLeast(0)

        val ySize = w * h
        for (i in 0 until ySize) {
            val sxFixed = (originX256 + ((mapX[i] * scale256) shr 8)).coerceIn(0, maxFixedX)
            val syFixed = (originY256 + ((mapY[i] * scale256) shr 8)).coerceIn(0, maxFixedY)
            val xi = sxFixed shr 8
            val yi = syFixed shr 8
            val xf = sxFixed and 0xFF
            val yf = syFixed and 0xFF
            val xfInv = 256 - xf
            val yfInv = 256 - yf
            val r0 = yi * w + xi
            val r1 = r0 + w
            val v00 = src[r0].toInt() and 0xFF
            val v01 = src[r0 + 1].toInt() and 0xFF
            val v10 = src[r1].toInt() and 0xFF
            val v11 = src[r1 + 1].toInt() and 0xFF
            val top = v00 * xfInv + v01 * xf
            val bot = v10 * xfInv + v11 * xf
            dst[i] = ((top * yfInv + bot * yf + 32768) shr 16).toByte()
        }

        val cw = w / 2
        val ch = h / 2
        val uvSize = cw * ch
        val uOff = ySize
        val vOff = ySize + uvSize
        val maxCx = ((cw - 2) * 256).coerceAtLeast(0)
        val maxCy = ((ch - 2) * 256).coerceAtLeast(0)
        val cOriginX256 = originX256 shr 1
        val cOriginY256 = originY256 shr 1

        for (cy in 0 until ch) {
            val fullRow = (cy * 2) * w
            val cRow = cy * cw
            for (cx in 0 until cw) {
                val pIdx = fullRow + (cx * 2)
                val sxFixed = (cOriginX256 + (((mapX[pIdx] shr 1) * scale256) shr 8)).coerceIn(0, maxCx)
                val syFixed = (cOriginY256 + (((mapY[pIdx] shr 1) * scale256) shr 8)).coerceIn(0, maxCy)
                val xi = sxFixed shr 8
                val yi = syFixed shr 8
                val xf = sxFixed and 0xFF
                val yf = syFixed and 0xFF
                val xfInv = 256 - xf
                val yfInv = 256 - yf

                val u0 = uOff + yi * cw + xi
                val u1 = u0 + cw
                val ut = (src[u0].toInt() and 0xFF) * xfInv + (src[u0 + 1].toInt() and 0xFF) * xf
                val ub = (src[u1].toInt() and 0xFF) * xfInv + (src[u1 + 1].toInt() and 0xFF) * xf
                dst[uOff + cRow + cx] = ((ut * yfInv + ub * yf + 32768) shr 16).toByte()

                val v0 = vOff + yi * cw + xi
                val v1 = v0 + cw
                val vt = (src[v0].toInt() and 0xFF) * xfInv + (src[v0 + 1].toInt() and 0xFF) * xf
                val vb = (src[v1].toInt() and 0xFF) * xfInv + (src[v1 + 1].toInt() and 0xFF) * xf
                dst[vOff + cRow + cx] = ((vt * yfInv + vb * yf + 32768) shr 16).toByte()
            }
        }
    }

    private fun warpAndCropSubPixelI420Into(
        src: ByteArray,
        dst: ByteArray,
        w: Int,
        h: Int,
        shiftX: Float,
        shiftY: Float
    ) {
        val scale = 1f - 2f * CROP_MARGIN
        val originX = w * CROP_MARGIN - shiftX
        val originY = h * CROP_MARGIN - shiftY

        warpPlaneBilinear(src, 0, dst, 0, w, h, originX, originY, scale)

        val cw = w / 2
        val ch = h / 2
        val ySize = w * h
        val uvSize = cw * ch
        warpPlaneBilinear(src, ySize, dst, ySize, cw, ch, originX * 0.5f, originY * 0.5f, scale)
        warpPlaneBilinear(src, ySize + uvSize, dst, ySize + uvSize, cw, ch, originX * 0.5f, originY * 0.5f, scale)
    }

    private fun warpPlaneBilinear(
        src: ByteArray, srcOff: Int,
        dst: ByteArray, dstOff: Int,
        pw: Int, ph: Int,
        originX: Float, originY: Float, scale: Float
    ) {
        val xInt = IntArray(pw)
        val xFrac = IntArray(pw)
        val maxX = (pw - 2).toFloat()
        val maxY = (ph - 2).toFloat()
        for (x in 0 until pw) {
            val sx = (originX + x * scale).coerceIn(0f, maxX)
            val xi = sx.toInt()
            xInt[x] = xi
            xFrac[x] = ((sx - xi) * 256f).toInt()
        }
        for (y in 0 until ph) {
            val sy = (originY + y * scale).coerceIn(0f, maxY)
            val yi = sy.toInt()
            val yf = ((sy - yi) * 256f).toInt()
            val yfInv = 256 - yf
            val row0 = srcOff + yi * pw
            val row1 = row0 + pw
            val dstRow = dstOff + y * pw
            for (x in 0 until pw) {
                val xi = xInt[x]
                val xf = xFrac[x]
                val xfInv = 256 - xf
                val v00 = src[row0 + xi].toInt() and 0xFF
                val v01 = src[row0 + xi + 1].toInt() and 0xFF
                val v10 = src[row1 + xi].toInt() and 0xFF
                val v11 = src[row1 + xi + 1].toInt() and 0xFF
                val top = v00 * xfInv + v01 * xf
                val bot = v10 * xfInv + v11 * xf
                dst[dstRow + x] = ((top * yfInv + bot * yf + 32768) shr 16).toByte()
            }
        }
    }

    private fun estimateSubPixelMotionI420(prev: ByteArray, curr: ByteArray, w: Int, h: Int): Pair<Float, Float> {
        val zw = 64
        val zh = 64
        val xs = intArrayOf(w / 4 - zw / 2, w / 2 - zw / 2, 3 * w / 4 - zw / 2)
        val ys = intArrayOf(h / 4 - zh / 2, h / 2 - zh / 2, 3 * h / 4 - zh / 2)
        val dxList = FloatArray(9)
        val dyList = FloatArray(9)
        var z = 0

        for (zy in ys) {
            for (zx in xs) {
                val x0 = zx.coerceIn(28, w - zw - 28)
                val y0 = zy.coerceIn(28, h - zh - 28)

                var bestDx = 0
                var bestDy = 0
                var bestSad = Int.MAX_VALUE
                for (dy in -20..20 step 4) {
                    for (dx in -20..20 step 4) {
                        val sad = computeZoneSad(prev, curr, w, x0, y0, zw, zh, dx, dy, 4)
                        if (sad < bestSad) {
                            bestSad = sad; bestDx = dx; bestDy = dy
                        }
                    }
                }
                val cDx = bestDx
                val cDy = bestDy
                bestSad = Int.MAX_VALUE
                for (dy in (cDy - 4)..(cDy + 4)) {
                    for (dx in (cDx - 4)..(cDx + 4)) {
                        val sad = computeZoneSad(prev, curr, w, x0, y0, zw, zh, dx, dy, 2)
                        if (sad < bestSad) {
                            bestSad = sad; bestDx = dx; bestDy = dy
                        }
                    }
                }

                val sadLeft = computeZoneSad(prev, curr, w, x0, y0, zw, zh, bestDx - 1, bestDy, 2).toFloat()
                val sadRight = computeZoneSad(prev, curr, w, x0, y0, zw, zh, bestDx + 1, bestDy, 2).toFloat()
                val sadUp = computeZoneSad(prev, curr, w, x0, y0, zw, zh, bestDx, bestDy - 1, 2).toFloat()
                val sadDown = computeZoneSad(prev, curr, w, x0, y0, zw, zh, bestDx, bestDy + 1, 2).toFloat()
                val sadCenter = bestSad.toFloat()

                val denomX = 2f * (sadLeft - 2f * sadCenter + sadRight)
                val subX = if (abs(denomX) > 1e-3f) ((sadLeft - sadRight) / denomX).coerceIn(-0.5f, 0.5f) else 0f

                val denomY = 2f * (sadUp - 2f * sadCenter + sadDown)
                val subY = if (abs(denomY) > 1e-3f) ((sadUp - sadDown) / denomY).coerceIn(-0.5f, 0.5f) else 0f

                dxList[z] = bestDx + subX
                dyList[z] = bestDy + subY
                z++
            }
        }

        dxList.sort()
        dyList.sort()
        val avgDx = (dxList[3] + dxList[4] + dxList[5]) / 3f
        val avgDy = (dyList[3] + dyList[4] + dyList[5]) / 3f
        return Pair(avgDx, avgDy)
    }

    private fun computeZoneSad(
        prev: ByteArray, curr: ByteArray, w: Int,
        x0: Int, y0: Int, zw: Int, zh: Int,
        dx: Int, dy: Int, step: Int
    ): Int {
        var sad = 0
        var y = y0
        val yEnd = y0 + zh
        val xEnd = x0 + zw
        while (y < yEnd) {
            val rPrev = y * w
            val rCurr = (y + dy) * w
            var x = x0
            while (x < xEnd) {
                val p = prev[rPrev + x].toInt() and 0xFF
                val c = curr[rCurr + x + dx].toInt() and 0xFF
                sad += abs(c - p)
                x += step
            }
            y += step
        }
        return sad
    }
}
