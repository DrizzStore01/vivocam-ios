package com.vivocam.ios

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.pow

/**
 * iPhone-like look:
 *  - local tone mapping (Smart-HDR-ish): lifts shadows, recovers highlights, adds clarity
 *  - skin-aware color: skin keeps natural saturation, gets a soft warm glow, less clarity (smoother)
 *  - gentle S-curve, bright mids, slight warmth elsewhere
 */
object Tone {
    private const val SAT = 1.14f
    private const val SAT_SKIN = 0.98f
    private const val SHADOW_K = 0.30f
    private const val HI_K = 0.10f
    private const val CLARITY = 0.20f
    private const val CONTRAST = 0.32f
    private const val MID_GAMMA = 0.93f
    private const val SHADOW_LIFT = 0.012f
    private const val WARM_R = 1.02f
    private const val WARM_B = 0.975f

    private fun curve(x0: Float): Float {
        val x = x0.coerceIn(0f, 1f)
        val a = x.pow(MID_GAMMA)
        val s = a * a * (3 - 2 * a)
        val b = a + CONTRAST * (s - a)
        return (SHADOW_LIFT + b * (1f - SHADOW_LIFT)).coerceIn(0f, 1f)
    }

    private fun lut(mul: Float) = IntArray(256) { (curve(it / 255f * mul) * 255f + 0.5f).toInt().coerceIn(0, 255) }

    private fun boxBlur(g: FloatArray, w: Int, h: Int): FloatArray {
        val o = FloatArray(g.size)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (dy in -1..1) for (dx in -1..1) {
                val yy = (y + dy).coerceIn(0, h - 1); val xx = (x + dx).coerceIn(0, w - 1)
                s += g[yy * w + xx]
            }
            o[y * w + x] = s / 9f
        }
        return o
    }

    fun apply(src: File, dst: File): Boolean {
        var bmp: Bitmap? = null
        try {
            // low-res luminance map for local tone mapping
            val small = BitmapFactory.decodeFile(src.path, BitmapFactory.Options().apply { inSampleSize = 32 }) ?: return false
            val gw = small.width; val gh = small.height
            val sp = IntArray(gw * gh)
            small.getPixels(sp, 0, gw, 0, 0, gw, gh); small.recycle()
            var grid = FloatArray(gw * gh) {
                val p = sp[it]
                0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)
            }
            grid = boxBlur(boxBlur(grid, gw, gh), gw, gh)

            val opts = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val full = BitmapFactory.decodeFile(src.path, opts) ?: return false
            bmp = full
            val w = full.width; val h = full.height

            val xi = IntArray(w); val xf = FloatArray(w)
            for (x in 0 until w) {
                val g = ((x + 0.5f) * gw / w - 0.5f).coerceIn(0f, (gw - 1).toFloat())
                val i = minOf(g.toInt(), maxOf(gw - 2, 0))
                xi[x] = i; xf[x] = g - i
            }
            val lr = lut(WARM_R); val lg = lut(1f); val lb = lut(WARM_B)
            val finalGrid = grid

            val pool = Executors.newFixedThreadPool(3)
            try {
                val rowsPer = 64
                val tasks = (0 until h step rowsPer).map { y0 ->
                    Callable {
                        val n = minOf(rowsPer, h - y0)
                        val px = IntArray(w * n)
                        full.getPixels(px, 0, w, 0, y0, w, n)
                        val rowB = FloatArray(gw + 1)
                        for (ry in 0 until n) {
                            val y = y0 + ry
                            val gy = ((y + 0.5f) * gh / h - 0.5f).coerceIn(0f, (gh - 1).toFloat())
                            val j = minOf(gy.toInt(), maxOf(gh - 2, 0)); val fy = gy - j
                            val j1 = minOf(j + 1, gh - 1)
                            for (k in 0 until gw) rowB[k] = finalGrid[j * gw + k] * (1 - fy) + finalGrid[j1 * gw + k] * fy
                            rowB[gw] = rowB[gw - 1]
                            val base = ry * w
                            for (x in 0 until w) {
                                val p = px[base + x]
                                var r = ((p shr 16) and 255).toFloat()
                                var g = ((p shr 8) and 255).toFloat()
                                var b = (p and 255).toFloat()
                                val i = xi[x]
                                val bl = rowB[i] + (rowB[i + 1] - rowB[i]) * xf[x]
                                val l = 0.299f * r + 0.587f * g + 0.114f * b
                                // skin weight (YCbCr)
                                val cb = 128f - 0.1687f * r - 0.3313f * g + 0.5f * b
                                val cr = 128f + 0.5f * r - 0.4187f * g - 0.0813f * b
                                var sk = minOf(minOf((cb - 72f) / 8f, (130f - cb) / 8f), minOf((cr - 130f) / 8f, (176f - cr) / 8f))
                                sk = if (l < 40f) 0f else sk.coerceIn(0f, 1f)
                                // local tone: lift shadows, recover highlights, clarity (softer on skin)
                                var gain = 1f + SHADOW_K * (1f - bl / 140f).coerceIn(0f, 1f)
                                if (bl > 170f) gain -= HI_K * (bl - 170f) / 85f
                                val clar = CLARITY * (1f - 0.65f * sk) * (l - bl)
                                r = r * gain + clar; g = g * gain + clar; b = b * gain + clar
                                // saturation (skin protected)
                                val l2 = 0.299f * r + 0.587f * g + 0.114f * b
                                val s = SAT + (SAT_SKIN - SAT) * sk
                                r = l2 + (r - l2) * s; g = l2 + (g - l2) * s; b = l2 + (b - l2) * s
                                if (sk > 0f) {
                                    val br = 1f + 0.03f * sk
                                    r *= (1f + 0.012f * sk) * br; g *= br; b *= (1f - 0.022f * sk) * br
                                }
                                val ri = r.toInt().coerceIn(0, 255)
                                val gi = g.toInt().coerceIn(0, 255)
                                val bi = b.toInt().coerceIn(0, 255)
                                px[base + x] = (0xFF shl 24) or (lr[ri] shl 16) or (lg[gi] shl 8) or lb[bi]
                            }
                        }
                        full.setPixels(px, 0, w, 0, y0, w, n)
                        true
                    }
                }
                pool.invokeAll(tasks).forEach { it.get() }
            } finally { pool.shutdown() }

            FileOutputStream(dst).use { full.compress(Bitmap.CompressFormat.JPEG, 96, it) }
            full.recycle(); bmp = null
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

    /**
     * Fast in-place iPhone tone + skin-aware grading + low-light shadow lift for an entire I420 video clip
     * using a single consistent LUT across all frames (prevents brightness flicker between frames).
     */
    fun applyYuvI420Clip(frames: List<Frame>, w: Int, h: Int, clipAvgLuma: Int) {
        val ySize = w * h
        val uvSize = (w / 2) * (h / 2)
        val uOff = ySize
        val vOff = ySize + uvSize

        val darkBoost = if (clipAvgLuma < 75) (0.76f + 0.17f * (clipAvgLuma / 75f)).coerceIn(0.76f, 0.93f) else MID_GAMMA
        val yLut = IntArray(256) { i ->
            val x = (i / 255f).coerceIn(0f, 1f)
            val a = x.pow(darkBoost)
            val s = a * a * (3 - 2 * a)
            val b = a + CONTRAST * (s - a)
            val lifted = (SHADOW_LIFT + b * (1f - SHADOW_LIFT)).coerceIn(0f, 1f)
            (lifted * 255f + 0.5f).toInt().coerceIn(0, 255)
        }

        for (f in frames) {
            val data = f.data
            if (data.size < ySize + uvSize * 2) continue
            for (i in 0 until ySize) {
                val yVal = data[i].toInt() and 0xFF
                data[i] = yLut[yVal].toByte()
            }
            for (i in 0 until uvSize) {
                val cb = data[uOff + i].toInt() and 0xFF
                val cr = data[vOff + i].toInt() and 0xFF
                val du = cb - 128f
                val dv = cr - 128f
                val isSkin = cb in 75..128 && cr in 132..176
                val sat = if (isSkin) 1.02f else 1.15f
                val warmU = if (isSkin) -3.0f else -2.2f
                val warmV = if (isSkin) 2.8f else 2.2f
                val nu = (128f + du * sat + warmU).toInt().coerceIn(0, 255)
                val nv = (128f + dv * sat + warmV).toInt().coerceIn(0, 255)
                data[uOff + i] = nu.toByte()
                data[vOff + i] = nv.toByte()
            }
        }
    }
}
