package com.vivocam.ios

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * In-app Electronic Image Stabilization (EIS) + 60 FPS Motion Interpolation Engine for I420 Live Photo clips.
 *
 * 1) Estimates inter-frame 2D camera shake (dx, dy) using fast multi-zone SAD block matching on luma.
 * 2) Computes cumulative camera trajectory and smooths it with a bidirectional low-pass Gaussian kernel
 *    so intentional pans remain smooth while high-frequency hand/shutter shake is cancelled out.
 * 3) Warps & crops (~7.5% margin) each frame with bilinear resampling in parallel threads.
 * 4) Generates intermediate 60fps frames between consecutive stabilized frames.
 */
object LiveStabilizer {
    private const val CROP_MARGIN = 0.075f // 7.5% border margin for stabilization + clean crop

    fun stabilizeAndInterpolate60Fps(rawFrames: List<Frame>, w: Int, h: Int): List<Frame> {
        val n = rawFrames.size
        if (n < 4 || w < 64 || h < 64) return rawFrames

        // Step 1: Estimate frame-to-frame motion (dx, dy) in full-res pixel units
        val stepX = FloatArray(n)
        val stepY = FloatArray(n)
        for (i in 1 until n) {
            val (dx, dy) = estimateMotionI420(rawFrames[i - 1].data, rawFrames[i].data, w, h)
            stepX[i] = dx
            stepY[i] = dy
        }

        // Step 2: Cumulative camera trajectory
        val pathX = FloatArray(n)
        val pathY = FloatArray(n)
        for (i in 1 until n) {
            pathX[i] = pathX[i - 1] + stepX[i]
            pathY[i] = pathY[i - 1] + stepY[i]
        }

        // Step 3: Smooth trajectory using a wide bidirectional Gaussian filter (radius = 8 frames)
        val maxShiftX = w * CROP_MARGIN * 0.92f
        val maxShiftY = h * CROP_MARGIN * 0.92f
        val corrX = FloatArray(n)
        val corrY = FloatArray(n)
        val weights = floatArrayOf(1.0f, 0.92f, 0.78f, 0.60f, 0.42f, 0.27f, 0.16f, 0.08f, 0.03f)
        for (i in 0 until n) {
            var sx = 0f
            var sy = 0f
            var sw = 0f
            for (k in -8..8) {
                val idx = (i + k).coerceIn(0, n - 1)
                val wt = weights[abs(k)]
                sx += pathX[idx] * wt
                sy += pathY[idx] * wt
                sw += wt
            }
            val smoothX = sx / sw
            val smoothY = sy / sw
            // Correction needed to move frame `i` onto the smooth trajectory
            corrX[i] = (smoothX - pathX[i]).coerceIn(-maxShiftX, maxShiftX)
            corrY[i] = (smoothY - pathY[i]).coerceIn(-maxShiftY, maxShiftY)
        }

        // Step 4: Parallel warp + 7.5% zoom crop on all frames to remove borders and apply stabilization shift
        val stabilized = Array<Frame?>(n) { null }
        val pool = Executors.newFixedThreadPool(3)
        try {
            val tasks = (0 until n).map { idx ->
                Callable {
                    val f = rawFrames[idx]
                    val warped = warpAndCropI420(f.data, w, h, corrX[idx], corrY[idx])
                    stabilized[idx] = Frame(f.ts, warped, f.luma)
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
        } finally {
            pool.shutdown()
        }

        val stabList = stabilized.filterNotNull()
        if (stabList.size < 2) return rawFrames

        // Step 5: 60 FPS temporal interpolation (insert sub-frame between each pair of stabilized 30fps frames)
        val out60 = ArrayList<Frame>(stabList.size * 2 - 1)
        val frameBytes = w * h * 3 / 2
        for (i in 0 until stabList.size - 1) {
            val a = stabList[i]
            val b = stabList[i + 1]
            out60.add(a)

            val midTs = a.ts + (b.ts - a.ts) / 2L
            val midLuma = (a.luma + b.luma) shr 1
            val midData = ByteArray(frameBytes)
            val ad = a.data
            val bd = b.data
            // Residual motion between stabilized frames a and b for sharper motion-compensated midpoint blend
            val resDx = ((pathX[i + 1] + corrX[i + 1]) - (pathX[i] + corrX[i])).coerceIn(-6f, 6f)
            val resDy = ((pathY[i + 1] + corrY[i + 1]) - (pathY[i] + corrY[i])).coerceIn(-6f, 6f)
            blendMidFrameI420(ad, bd, midData, w, h, resDx, resDy)
            out60.add(Frame(midTs, midData, midLuma))
        }
        out60.add(stabList.last())
        return out60
    }

    /**
     * Multi-zone coarse-to-fine SAD block matching on Y plane (subsampled 4x for speed).
     * Returns (dx, dy) meaning how much content in `curr` moved relative to `prev`.
     */
    private fun estimateMotionI420(prev: ByteArray, curr: ByteArray, w: Int, h: Int): Pair<Float, Float> {
        // Use 5 interior zones (center + 4 quadrants) to ignore moving edges and focus on global camera shake
        val zones = arrayOf(
            intArrayOf(w / 2 - 48, h / 2 - 48, 96, 96),
            intArrayOf(w / 4 - 36, h / 4 - 36, 72, 72),
            intArrayOf(3 * w / 4 - 36, h / 4 - 36, 72, 72),
            intArrayOf(w / 4 - 36, 3 * h / 4 - 36, 72, 72),
            intArrayOf(3 * w / 4 - 36, 3 * h / 4 - 36, 72, 72)
        )
        val dxList = FloatArray(zones.size)
        val dyList = FloatArray(zones.size)

        for (z in zones.indices) {
            val x0 = zones[z][0].coerceIn(28, w - 124)
            val y0 = zones[z][1].coerceIn(28, h - 124)
            val zw = zones[z][2]
            val zh = zones[z][3]

            // Coarse search: range [-20..20] step 4
            var bestDx = 0
            var bestDy = 0
            var bestSad = Int.MAX_VALUE
            for (dy in -20..20 step 4) {
                for (dx in -20..20 step 4) {
                    val sad = computeZoneSad(prev, curr, w, x0, y0, zw, zh, dx, dy, 4)
                    if (sad < bestSad) {
                        bestSad = sad
                        bestDx = dx
                        bestDy = dy
                    }
                }
            }
            // Fine search around best coarse: range [-3..3] step 1
            val cDx = bestDx
            val cDy = bestDy
            for (dy in (cDy - 3)..(cDy + 3)) {
                for (dx in (cDx - 3)..(cDx + 3)) {
                    val sad = computeZoneSad(prev, curr, w, x0, y0, zw, zh, dx, dy, 2)
                    if (sad < bestSad) {
                        bestSad = sad
                        bestDx = dx
                        bestDy = dy
                    }
                }
            }
            dxList[z] = bestDx.toFloat()
            dyList[z] = bestDy.toFloat()
        }

        // Median across the 5 zones is robust against moving foreground subjects
        dxList.sort()
        dyList.sort()
        return Pair(dxList[2], dyList[2])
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

    /**
     * Warps and crops an I420 frame by translation (shiftX, shiftY) and CROP_MARGIN zoom
     * back to (w x h) using fast fixed-point bilinear interpolation.
     */
    private fun warpAndCropI420(src: ByteArray, w: Int, h: Int, shiftX: Float, shiftY: Float): ByteArray {
        val out = ByteArray(w * h * 3 / 2)
        val scale = 1f - 2f * CROP_MARGIN
        val originX = w * CROP_MARGIN - shiftX
        val originY = h * CROP_MARGIN - shiftY

        // Precompute X mapping for Y plane (8-bit fixed-point fraction)
        val xInt = IntArray(w)
        val xFrac = IntArray(w)
        for (x in 0 until w) {
            val sx = (originX + x * scale).coerceIn(0f, (w - 2).toFloat())
            val xi = sx.toInt()
            xInt[x] = xi
            xFrac[x] = ((sx - xi) * 256f).toInt()
        }

        // Y plane
        for (y in 0 until h) {
            val sy = (originY + y * scale).coerceIn(0f, (h - 2).toFloat())
            val yi = sy.toInt()
            val yf = ((sy - yi) * 256f).toInt()
            val yfInv = 256 - yf
            val row0 = yi * w
            val row1 = (yi + 1) * w
            val dstRow = y * w
            for (x in 0 until w) {
                val xi = xInt[x]
                val xf = xFrac[x]
                val xfInv = 256 - xf
                val v00 = src[row0 + xi].toInt() and 0xFF
                val v01 = src[row0 + xi + 1].toInt() and 0xFF
                val v10 = src[row1 + xi].toInt() and 0xFF
                val v11 = src[row1 + xi + 1].toInt() and 0xFF
                val top = v00 * xfInv + v01 * xf
                val bot = v10 * xfInv + v11 * xf
                val v = (top * yfInv + bot * yf + 32768) shr 16
                out[dstRow + x] = v.toByte()
            }
        }

        // U and V planes (half resolution)
        val cw = w / 2
        val ch = h / 2
        val ySize = w * h
        val uvSize = cw * ch
        val uOff = ySize
        val vOff = ySize + uvSize
        val cOriginX = originX * 0.5f
        val cOriginY = originY * 0.5f

        val cxInt = IntArray(cw)
        for (x in 0 until cw) {
            cxInt[x] = (cOriginX + x * scale + 0.5f).toInt().coerceIn(0, cw - 1)
        }
        for (y in 0 until ch) {
            val cyi = (cOriginY + y * scale + 0.5f).toInt().coerceIn(0, ch - 1)
            val srcURow = uOff + cyi * cw
            val srcVRow = vOff + cyi * cw
            val dstURow = uOff + y * cw
            val dstVRow = vOff + y * cw
            for (x in 0 until cw) {
                val cxi = cxInt[x]
                out[dstURow + x] = src[srcURow + cxi]
                out[dstVRow + x] = src[srcVRow + cxi]
            }
        }
        return out
    }

    /**
     * Motion-compensated 60fps midpoint frame synthesis between stabilized frame A and frame B.
     * Samples A shifted by (+resDx/2, +resDy/2) and B shifted by (-resDx/2, -resDy/2) so moving edges stay crisp.
     */
    private fun blendMidFrameI420(
        a: ByteArray, b: ByteArray, out: ByteArray,
        w: Int, h: Int, resDx: Float, resDy: Float
    ) {
        val hx = (resDx * 0.5f).roundToInt()
        val hy = (resDy * 0.5f).roundToInt()
        val ySize = w * h
        if (hx == 0 && hy == 0) {
            val total = a.size
            for (i in 0 until total) {
                val av = a[i].toInt() and 0xFF
                val bv = b[i].toInt() and 0xFF
                out[i] = ((av + bv + 1) shr 1).toByte()
            }
            return
        }

        for (y in 0 until h) {
            val ya = (y + hy).coerceIn(0, h - 1) * w
            val yb = (y - hy).coerceIn(0, h - 1) * w
            val dst = y * w
            for (x in 0 until w) {
                val xa = (x + hx).coerceIn(0, w - 1)
                val xb = (x - hx).coerceIn(0, w - 1)
                val av = a[ya + xa].toInt() and 0xFF
                val bv = b[yb + xb].toInt() and 0xFF
                out[dst + x] = ((av + bv + 1) shr 1).toByte()
            }
        }
        for (i in ySize until a.size) {
            val av = a[i].toInt() and 0xFF
            val bv = b[i].toInt() and 0xFF
            out[i] = ((av + bv + 1) shr 1).toByte()
        }
    }
}
