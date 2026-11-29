package com.vivocam.ios

import android.graphics.Bitmap
import android.graphics.Matrix
import kotlin.math.pow

/**
 * Real-time non-freezing Live Effect Preview Renderer.
 *
 * Converts incoming camera I420 frames into a live color-graded Bitmap using the exact same
 * `IosEffect` LUT + YCbCr chroma science as the photo & video engines, without ever touching
 * `PreviewView.setLayerType` or `PreviewView.setRenderEffect` (which freezes TextureView on MediaTek/PowerVR).
 */
object LivePreviewFilter {
    private var cachedEffect: IosEffect? = null
    private var cachedYLut = IntArray(256) { it }

    private fun getYLut(fx: IosEffect): IntArray {
        if (cachedEffect == fx) return cachedYLut
        val lut = IntArray(256) { i ->
            val x = (i / 255f).coerceIn(0f, 1f)
            val a = x.pow(fx.midGamma)
            val s = a * a * (3f - 2f * a)
            val b = a + fx.contrast * (s - a)
            val lifted = (fx.shadowLift + b * (1f - fx.shadowLift)).coerceIn(0f, 1f)
            (lifted * 255f + 0.5f).toInt().coerceIn(0, 255)
        }
        cachedEffect = fx
        cachedYLut = lut
        return lut
    }

    /**
     * Renders an I420 frame at 1/2 subsampled resolution (360x270) with the given `IosEffect`
     * and rotates/mirrors it to match the portrait viewfinder in ~2.5ms.
     */
    fun renderPreviewBitmap(
        i420: ByteArray,
        srcW: Int,
        srcH: Int,
        rotation: Int,
        isFrontCamera: Boolean,
        fx: IosEffect,
        perspective: PerspectiveConfig = PerspectiveConfig.NONE
    ): Bitmap? {
        val ySize = srcW * srcH
        val uvSize = (srcW / 2) * (srcH / 2)
        if (srcW <= 0 || srcH <= 0 || i420.size < ySize + uvSize * 2) return null

        val yLut = getYLut(fx)
        val uOff = ySize
        val vOff = ySize + uvSize
        val mono = fx.mono
        val sat = (fx.sat * 256f).toInt()
        val satSkin = (fx.satSkin * 256f).toInt()
        val shiftU = fx.shiftCb.toInt()
        val shiftV = fx.shiftCr.toInt()

        // Subsample 2x (e.g. 720x540 -> 360x270) for <2.5ms 30fps real-time rendering
        val outW = srcW / 2
        val outH = srcH / 2
        val px = IntArray(outW * outH)
        val cw = srcW / 2

        for (oy in 0 until outH) {
            val sy = oy * 2
            val yRow = sy * srcW
            val uvRow = oy * cw
            val dstRow = oy * outW
            for (ox in 0 until outW) {
                val sx = ox * 2
                val yRaw = i420[yRow + sx].toInt() and 0xFF
                val yVal = yLut[yRaw]

                if (mono) {
                    px[dstRow + ox] = (0xFF shl 24) or (yVal shl 16) or (yVal shl 8) or yVal
                } else {
                    val cb = i420[uOff + uvRow + ox].toInt() and 0xFF
                    val cr = i420[vOff + uvRow + ox].toInt() and 0xFF
                    val isSkin = cb in 75..128 && cr in 132..176
                    val sQ = if (isSkin) satSkin else sat
                    val du = (((cb - 128) * sQ) shr 8) + shiftU
                    val dv = (((cr - 128) * sQ) shr 8) + shiftV

                    val r = (yVal + ((359 * dv) shr 8)).coerceIn(0, 255)
                    val g = (yVal - ((88 * du + 183 * dv) shr 8)).coerceIn(0, 255)
                    val b = (yVal + ((454 * du) shr 8)).coerceIn(0, 255)
                    px[dstRow + ox] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }

        val rawBmp = Bitmap.createBitmap(px, outW, outH, Bitmap.Config.ARGB_8888)
        val oriented = if (rotation == 0 && !isFrontCamera) {
            rawBmp
        } else {
            val m = Matrix().apply {
                if (rotation != 0) postRotate(rotation.toFloat())
                if (isFrontCamera) postScale(-1f, 1f)
            }
            val rotated = Bitmap.createBitmap(rawBmp, 0, 0, outW, outH, m, true)
            if (rotated != rawBmp) rawBmp.recycle()
            rotated
        }
        if (!perspective.isActive) return oriented
        val warped = PerspectiveEngine.warpPortraitBitmap(oriented, perspective)
        if (warped != oriented) oriented.recycle()
        return warped
    }
}
