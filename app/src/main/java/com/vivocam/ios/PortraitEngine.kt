package com.vivocam.ios

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Offline AI Portrait Mode (iPhone Depth-of-Field Bokeh Engine) powered by ML Kit Selfie Segmentation.
 *
 * Separates the foreground subject from the background and blends a creamy optical bokeh blur
 * scaled to the selected f-stop (f/1.4 to f/16), staying completely OOM-safe on 3GB RAM.
 */
object PortraitEngine {

    private val segmenter by lazy {
        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        Segmentation.getClient(opts)
    }

    private val streamSegmenter by lazy {
        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
            .build()
        Segmentation.getClient(opts)
    }

    data class StreamMask(val bytes: ByteArray, val width: Int, val height: Int)

    /**
     * Fast real-time STREAM_MODE segmentation on subsampled I420 frame (e.g. 720x540 -> 180x135)
     * returning a portrait-oriented 0..255 alpha mask for the GPU live viewfinder shader.
     */
    fun segmentStreamMask(
        i420: ByteArray,
        srcW: Int,
        srcH: Int,
        rotation: Int,
        isFrontCamera: Boolean
    ): StreamMask? {
        val ySize = srcW * srcH
        val uvSize = (srcW / 2) * (srcH / 2)
        if (srcW < 64 || srcH < 64 || i420.size < ySize + uvSize * 2) return null

        var rawBmp: Bitmap? = null
        var orientedBmp: Bitmap? = null
        return try {
            // Subsample 4x (720x540 -> 180x135) for ultra-fast ~20ms ML Kit inference
            val subW = srcW / 4
            val subH = srcH / 4
            val px = IntArray(subW * subH)
            val cw = srcW / 2
            val uOff = ySize
            val vOff = ySize + uvSize
            for (oy in 0 until subH) {
                val sy = oy * 4
                val yRow = sy * srcW
                val uvRow = (sy / 2) * cw
                val dstRow = oy * subW
                for (ox in 0 until subW) {
                    val sx = ox * 4
                    val yv = i420[yRow + sx].toInt() and 0xFF
                    val cb = (i420[uOff + uvRow + (sx / 2)].toInt() and 0xFF) - 128
                    val cr = (i420[vOff + uvRow + (sx / 2)].toInt() and 0xFF) - 128
                    val r = (yv + ((359 * cr) shr 8)).coerceIn(0, 255)
                    val g = (yv - ((88 * cb + 183 * cr) shr 8)).coerceIn(0, 255)
                    val b = (yv + ((454 * cb) shr 8)).coerceIn(0, 255)
                    px[dstRow + ox] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            rawBmp = Bitmap.createBitmap(px, subW, subH, Bitmap.Config.ARGB_8888)
            orientedBmp = if (rotation == 0 && !isFrontCamera) {
                rawBmp
            } else {
                val m = android.graphics.Matrix().apply {
                    if (rotation != 0) postRotate(rotation.toFloat())
                    if (isFrontCamera) postScale(-1f, 1f)
                }
                Bitmap.createBitmap(rawBmp, 0, 0, subW, subH, m, false)
            }

            val input = InputImage.fromBitmap(orientedBmp, 0)
            val res = Tasks.await(streamSegmenter.process(input), 400, TimeUnit.MILLISECONDS)
            val buf = res.buffer
            val mw = res.width
            val mh = res.height
            buf.rewind()
            val out = ByteArray(mw * mh)
            for (i in out.indices) {
                val conf = buf.float
                val a = ((conf - 0.35f) / 0.40f).coerceIn(0f, 1f)
                out[i] = (a * 255f).roundToInt().coerceIn(0, 255).toByte()
            }
            StreamMask(out, mw, mh)
        } catch (_: Throwable) {
            null
        } finally {
            if (orientedBmp != null && orientedBmp != rawBmp) {
                try { orientedBmp.recycle() } catch (_: Throwable) {}
            }
            try { rawBmp?.recycle() } catch (_: Throwable) {}
        }
    }

    /**
     * Applies AI Portrait bokeh to `src` (portrait-oriented ARGB_8888 Bitmap).
     * Returns a newly composited Bitmap, or `src` unchanged if no clear subject is found.
     */
    fun applyPortraitBokeh(src: Bitmap, fStop: Float = 2.8f): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 64 || h < 64) return src

        var smallBmp: Bitmap? = null
        var bgSmall: Bitmap? = null
        var bgFull: Bitmap? = null
        try {
            // 1) Downscale to max 512px for fast ML Kit inference (~100ms on Helio P35)
            val maxSide = 512f
            val scale = minOf(maxSide / w, maxSide / h).coerceAtMost(1f)
            val sw = (w * scale).roundToInt().coerceAtLeast(32)
            val sh = (h * scale).roundToInt().coerceAtLeast(32)
            smallBmp = Bitmap.createScaledBitmap(src, sw, sh, true)

            val input = InputImage.fromBitmap(smallBmp, 0)
            val maskResult = Tasks.await(segmenter.process(input), 2500, TimeUnit.MILLISECONDS)
            val maskBuf = maskResult.buffer
            val mw = maskResult.width
            val mh = maskResult.height
            maskBuf.rewind()

            val maskFloats = FloatArray(mw * mh)
            var fgCount = 0
            for (i in maskFloats.indices) {
                val conf = maskBuf.float
                maskFloats[i] = conf
                if (conf > 0.55f) fgCount++
            }

            // If no subject/person detected (< 2% foreground), return original untouched
            if (fgCount < (mw * mh) / 50) {
                return src
            }

            // 2) Compute blur strength from f-stop (f/1.4 -> strong, f/2.8 -> iPhone default, f/11 -> subtle)
            val blurFactor = ((11f - fStop.coerceIn(1.4f, 16f)) / 9.6f).coerceIn(0.12f, 1.0f)
            val blurRadius = (4 + (blurFactor * 12f).roundToInt()).coerceIn(3, 18)

            // 3) Create creamy optical bokeh background at 1/3 resolution
            val bw = (w / 3).coerceAtLeast(48)
            val bh = (h / 3).coerceAtLeast(48)
            bgSmall = Bitmap.createScaledBitmap(src, bw, bh, true)
            fastBoxBlurInPlace(bgSmall, blurRadius)
            fastBoxBlurInPlace(bgSmall, (blurRadius * 0.7f).roundToInt().coerceAtLeast(2))
            bgFull = Bitmap.createScaledBitmap(bgSmall, w, h, true)
            bgSmall.recycle(); bgSmall = null

            // 4) Composite sharp foreground + bokeh background row-by-row (low heap footprint)
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val fgRow = IntArray(w)
            val bgRow = IntArray(w)

            for (y in 0 until h) {
                src.getPixels(fgRow, 0, w, 0, y, w, 1)
                bgFull.getPixels(bgRow, 0, w, 0, y, w, 1)

                val my = (y.toFloat() / h) * (mh - 1)
                val y0 = my.toInt().coerceIn(0, mh - 1)
                val y1 = (y0 + 1).coerceIn(0, mh - 1)
                val fy = my - y0
                val row0 = y0 * mw
                val row1 = y1 * mw

                for (x in 0 until w) {
                    val mx = (x.toFloat() / w) * (mw - 1)
                    val x0 = mx.toInt().coerceIn(0, mw - 1)
                    val x1 = (x0 + 1).coerceIn(0, mw - 1)
                    val fx = mx - x0

                    val c00 = maskFloats[row0 + x0]
                    val c01 = maskFloats[row0 + x1]
                    val c10 = maskFloats[row1 + x0]
                    val c11 = maskFloats[row1 + x1]
                    val top = c00 + (c01 - c00) * fx
                    val bot = c10 + (c11 - c10) * fx
                    val rawConf = top + (bot - top) * fy

                    // Soft feathering curve around edge (0.35 .. 0.75)
                    val alpha = ((rawConf - 0.35f) / 0.40f).coerceIn(0f, 1f)
                    if (alpha >= 0.99f) continue
                    if (alpha <= 0.01f) {
                        fgRow[x] = bgRow[x]
                        continue
                    }

                    val a256 = (alpha * 256f).roundToInt()
                    val invA = 256 - a256
                    val fgP = fgRow[x]
                    val bgP = bgRow[x]
                    val r = ((((fgP shr 16) and 0xFF) * a256) + (((bgP shr 16) and 0xFF) * invA)) shr 8
                    val g = ((((fgP shr 8) and 0xFF) * a256) + (((bgP shr 8) and 0xFF) * invA)) shr 8
                    val b = (((fgP and 0xFF) * a256) + ((bgP and 0xFF) * invA)) shr 8
                    fgRow[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
                out.setPixels(fgRow, 0, w, 0, y, w, 1)
            }
            return out
        } catch (_: Throwable) {
            return src
        } finally {
            try { smallBmp?.recycle() } catch (_: Throwable) {}
            try { bgSmall?.recycle() } catch (_: Throwable) {}
            try { bgFull?.recycle() } catch (_: Throwable) {}
        }
    }

    /** Fast separable 2-pass box blur on a small Bitmap (O(W*H) independent of radius). */
    private fun fastBoxBlurInPlace(bmp: Bitmap, radius: Int) {
        if (radius < 1) return
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        val tmp = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val div = radius * 2 + 1

        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            var sr = 0; var sg = 0; var sb = 0
            for (k in -radius..radius) {
                val p = px[row + k.coerceIn(0, w - 1)]
                sr += (p shr 16) and 0xFF
                sg += (p shr 8) and 0xFF
                sb += p and 0xFF
            }
            for (x in 0 until w) {
                tmp[row + x] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val addP = px[row + (x + radius + 1).coerceIn(0, w - 1)]
                val remP = px[row + (x - radius).coerceIn(0, w - 1)]
                sr += ((addP shr 16) and 0xFF) - ((remP shr 16) and 0xFF)
                sg += ((addP shr 8) and 0xFF) - ((remP shr 8) and 0xFF)
                sb += (addP and 0xFF) - (remP and 0xFF)
            }
        }

        // Vertical pass
        for (x in 0 until w) {
            var sr = 0; var sg = 0; var sb = 0
            for (k in -radius..radius) {
                val p = tmp[k.coerceIn(0, h - 1) * w + x]
                sr += (p shr 16) and 0xFF
                sg += (p shr 8) and 0xFF
                sb += p and 0xFF
            }
            for (y in 0 until h) {
                px[y * w + x] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val addP = tmp[(y + radius + 1).coerceIn(0, h - 1) * w + x]
                val remP = tmp[(y - radius).coerceIn(0, h - 1) * w + x]
                sr += ((addP shr 16) and 0xFF) - ((remP shr 16) and 0xFF)
                sg += ((addP shr 8) and 0xFF) - ((remP shr 8) and 0xFF)
                sb += (addP and 0xFF) - (remP and 0xFF)
            }
        }

        bmp.setPixels(px, 0, w, 0, 0, w, h)
    }
}
