package com.vivocam.ios

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import kotlin.math.pow

/** iPhone "Standard"-like look: bright mids, soft S-curve, lifted shadows, vibrant but natural color, slight warmth. */
object Tone {
    private const val SAT = 1.12f
    private const val CONTRAST = 0.38f
    private const val MID_GAMMA = 0.92f
    private const val SHADOW_LIFT = 0.018f
    private const val WARM_R = 1.025f
    private const val WARM_B = 0.972f

    private fun curve(x0: Float): Float {
        val x = x0.coerceIn(0f, 1f)
        val a = x.pow(MID_GAMMA)
        val s = a * a * (3 - 2 * a)
        val b = a + CONTRAST * (s - a)
        return (SHADOW_LIFT + b * (1f - SHADOW_LIFT)).coerceIn(0f, 1f)
    }

    private fun lut(mul: Float) = IntArray(256) { (curve(it / 255f * mul) * 255f + 0.5f).toInt().coerceIn(0, 255) }

    fun apply(src: File, dst: File): Boolean {
        var bmp: Bitmap? = null
        try {
            val opts = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            bmp = BitmapFactory.decodeFile(src.path, opts) ?: return false
            val w = bmp.width; val h = bmp.height
            val lr = lut(WARM_R); val lg = lut(1f); val lb = lut(WARM_B)
            val satQ = (SAT * 256).toInt()
            val rows = 256
            val px = IntArray(w * rows)
            var y = 0
            while (y < h) {
                val n = minOf(rows, h - y)
                bmp.getPixels(px, 0, w, 0, y, w, n)
                for (i in 0 until w * n) {
                    val p = px[i]
                    var r = (p shr 16) and 255; var g = (p shr 8) and 255; var b = p and 255
                    val l = (77 * r + 150 * g + 29 * b) shr 8
                    r = (l + (((r - l) * satQ) shr 8)).coerceIn(0, 255)
                    g = (l + (((g - l) * satQ) shr 8)).coerceIn(0, 255)
                    b = (l + (((b - l) * satQ) shr 8)).coerceIn(0, 255)
                    px[i] = (0xFF shl 24) or (lr[r] shl 16) or (lg[g] shl 8) or lb[b]
                }
                bmp.setPixels(px, 0, w, 0, y, w, n)
                y += n
            }
            val outBmp: Bitmap = bmp
            FileOutputStream(dst).use { outBmp.compress(Bitmap.CompressFormat.JPEG, 96, it) }
            outBmp.recycle(); bmp = null
            copyExif(src, dst)
            return true
        } catch (e: Throwable) {
            return false
        } finally { bmp?.recycle() }
    }

    private val tags = arrayOf(
        ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_FLASH
    )

    fun copyExif(src: File, dst: File) {
        try {
            val a = ExifInterface(src.path); val b = ExifInterface(dst.path)
            for (t in tags) a.getAttribute(t)?.let { b.setAttribute(t, it) }
            b.saveAttributes()
        } catch (_: Exception) {}
    }
}
