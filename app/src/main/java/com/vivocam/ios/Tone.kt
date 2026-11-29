package com.vivocam.ios

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorMatrix
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.pow

/**
 * iPhone Photographic Styles + iOS Camera Effects Engine:
 *  - Real-time GPU ColorMatrix for zero-lag Live Preview on PreviewView
 *  - Full-resolution 13MP Smart-HDR local tone mapping + skin-aware color grading for JPEG photos
 *  - Fast LUT + chroma grading for 60fps I420 Live Photo video clips
 */
enum class IosEffect(
    val title: String,
    val subtitle: String,
    val badgeColor: Int,
    val sat: Float,
    val satSkin: Float,
    val shadowK: Float,
    val hiK: Float,
    val clarity: Float,
    val contrast: Float,
    val midGamma: Float,
    val shadowLift: Float,
    val warmR: Float,
    val warmG: Float,
    val warmB: Float,
    val mono: Boolean = false
) {
    STANDARD(
        title = "Standard",
        subtitle = "TONE 0 · WARMTH 0",
        badgeColor = 0xFFFFD60A.toInt(),
        sat = 1.14f, satSkin = 0.98f,
        shadowK = 0.30f, hiK = 0.10f, clarity = 0.20f,
        contrast = 0.32f, midGamma = 0.93f, shadowLift = 0.012f,
        warmR = 1.022f, warmG = 1.00f, warmB = 0.975f
    ),
    RICH_CONTRAST(
        title = "Rich Contrast",
        subtitle = "TONE -50 · WARMTH 0",
        badgeColor = 0xFFFF9F0A.toInt(),
        sat = 1.18f, satSkin = 1.00f,
        shadowK = 0.14f, hiK = 0.14f, clarity = 0.28f,
        contrast = 0.52f, midGamma = 1.03f, shadowLift = 0.004f,
        warmR = 1.020f, warmG = 1.00f, warmB = 0.978f
    ),
    VIBRANT(
        title = "Vibrant",
        subtitle = "TONE +35 · WARMTH 0",
        badgeColor = 0xFF30D158.toInt(),
        sat = 1.32f, satSkin = 1.03f,
        shadowK = 0.36f, hiK = 0.11f, clarity = 0.24f,
        contrast = 0.36f, midGamma = 0.89f, shadowLift = 0.016f,
        warmR = 1.025f, warmG = 1.005f, warmB = 0.972f
    ),
    WARM(
        title = "Warm",
        subtitle = "TONE 0 · WARMTH +50",
        badgeColor = 0xFFFF9F0A.toInt(),
        sat = 1.16f, satSkin = 1.01f,
        shadowK = 0.30f, hiK = 0.10f, clarity = 0.20f,
        contrast = 0.33f, midGamma = 0.92f, shadowLift = 0.014f,
        warmR = 1.068f, warmG = 1.012f, warmB = 0.915f
    ),
    COOL(
        title = "Cool",
        subtitle = "TONE 0 · WARMTH -50",
        badgeColor = 0xFF64D2FF.toInt(),
        sat = 1.12f, satSkin = 0.97f,
        shadowK = 0.28f, hiK = 0.10f, clarity = 0.20f,
        contrast = 0.33f, midGamma = 0.93f, shadowLift = 0.012f,
        warmR = 0.955f, warmG = 1.005f, warmB = 1.065f
    ),
    VIVID(
        title = "Vivid",
        subtitle = "FILTER · VIVID",
        badgeColor = 0xFFFFD60A.toInt(),
        sat = 1.38f, satSkin = 1.04f,
        shadowK = 0.38f, hiK = 0.14f, clarity = 0.26f,
        contrast = 0.42f, midGamma = 0.90f, shadowLift = 0.015f,
        warmR = 1.030f, warmG = 1.00f, warmB = 0.970f
    ),
    VIVID_WARM(
        title = "Vivid Warm",
        subtitle = "FILTER · VIVID WARM",
        badgeColor = 0xFFFF9F0A.toInt(),
        sat = 1.36f, satSkin = 1.04f,
        shadowK = 0.36f, hiK = 0.12f, clarity = 0.24f,
        contrast = 0.40f, midGamma = 0.90f, shadowLift = 0.018f,
        warmR = 1.080f, warmG = 1.015f, warmB = 0.900f
    ),
    DRAMATIC(
        title = "Dramatic",
        subtitle = "FILTER · DRAMATIC",
        badgeColor = 0xFFBF5AF2.toInt(),
        sat = 0.88f, satSkin = 0.90f,
        shadowK = 0.10f, hiK = 0.18f, clarity = 0.32f,
        contrast = 0.58f, midGamma = 1.06f, shadowLift = 0.028f,
        warmR = 0.985f, warmG = 0.995f, warmB = 1.020f
    ),
    MONO(
        title = "Mono",
        subtitle = "FILTER · B&W MONO",
        badgeColor = 0xFFE5E5EA.toInt(),
        sat = 0f, satSkin = 0f,
        shadowK = 0.22f, hiK = 0.14f, clarity = 0.30f,
        contrast = 0.48f, midGamma = 0.96f, shadowLift = 0.010f,
        warmR = 1.0f, warmG = 1.0f, warmB = 1.0f,
        mono = true
    ),
    ORIGINAL(
        title = "Original",
        subtitle = "SENSOR ASLI · OFF",
        badgeColor = 0xFF8E8E93.toInt(),
        sat = 1.0f, satSkin = 1.0f,
        shadowK = 0f, hiK = 0f, clarity = 0f,
        contrast = 0f, midGamma = 1.0f, shadowLift = 0f,
        warmR = 1.0f, warmG = 1.0f, warmB = 1.0f
    );

    /** Builds a fast GPU ColorMatrix to preview this effect in real time on PreviewView. */
    fun toPreviewColorMatrix(): ColorMatrix {
        if (this == ORIGINAL) return ColorMatrix()
        val cm = ColorMatrix()
        cm.setSaturation(if (mono) 0f else sat)

        // Contrast + brightness shift around midpoint
        val c = 1f + contrast * 0.42f
        val lift = shadowLift * 255f + (1f - midGamma) * 28f
        val t = (1f - c) * 128f + lift
        val scaleMat = ColorMatrix(
            floatArrayOf(
                c * warmR, 0f, 0f, 0f, t,
                0f, c * warmG, 0f, 0f, t,
                0f, 0f, c * warmB, 0f, t,
                0f, 0f, 0f, 1f, 0f
            )
        )
        cm.postConcat(scaleMat)
        return cm
    }
}

object Tone {
    private fun curve(x0: Float, fx: IosEffect): Float {
        val x = x0.coerceIn(0f, 1f)
        val a = x.pow(fx.midGamma)
        val s = a * a * (3 - 2 * a)
        val b = a + fx.contrast * (s - a)
        return (fx.shadowLift + b * (1f - fx.shadowLift)).coerceIn(0f, 1f)
    }

    private fun lut(mul: Float, fx: IosEffect) = IntArray(256) {
        (curve(it / 255f * mul, fx) * 255f + 0.5f).toInt().coerceIn(0, 255)
    }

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

    fun apply(src: File, dst: File, fx: IosEffect = IosEffect.STANDARD): Boolean {
        if (fx == IosEffect.ORIGINAL) return false
        var bmp: Bitmap? = null
        try {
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
            val lr = lut(fx.warmR, fx); val lg = lut(fx.warmG, fx); val lb = lut(fx.warmB, fx)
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

                                val cb = 128f - 0.1687f * r - 0.3313f * g + 0.5f * b
                                val cr = 128f + 0.5f * r - 0.4187f * g - 0.0813f * b
                                var sk = minOf(minOf((cb - 72f) / 8f, (130f - cb) / 8f), minOf((cr - 130f) / 8f, (176f - cr) / 8f))
                                sk = if (l < 40f || fx.mono) 0f else sk.coerceIn(0f, 1f)

                                var gain = 1f + fx.shadowK * (1f - bl / 140f).coerceIn(0f, 1f)
                                if (bl > 170f) gain -= fx.hiK * (bl - 170f) / 85f
                                val clar = fx.clarity * (1f - 0.65f * sk) * (l - bl)
                                r = r * gain + clar; g = g * gain + clar; b = b * gain + clar

                                val l2 = 0.299f * r + 0.587f * g + 0.114f * b
                                if (fx.mono) {
                                    val m = lr[l2.toInt().coerceIn(0, 255)]
                                    px[base + x] = (0xFF shl 24) or (m shl 16) or (m shl 8) or m
                                } else {
                                    val s = fx.sat + (fx.satSkin - fx.sat) * sk
                                    r = l2 + (r - l2) * s; g = l2 + (g - l2) * s; b = l2 + (b - l2) * s
                                    if (sk > 0f) {
                                        val br = 1f + 0.032f * sk
                                        r *= (1f + 0.014f * sk) * br; g *= br; b *= (1f - 0.022f * sk) * br
                                    }
                                    val ri = r.toInt().coerceIn(0, 255)
                                    val gi = g.toInt().coerceIn(0, 255)
                                    val bi = b.toInt().coerceIn(0, 255)
                                    px[base + x] = (0xFF shl 24) or (lr[ri] shl 16) or (lg[gi] shl 8) or lb[bi]
                                }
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
     * Fast in-place iPhone Photographic Style + low-light shadow lift for an entire I420 video clip.
     */
    fun applyYuvI420Clip(frames: List<Frame>, w: Int, h: Int, clipAvgLuma: Int, fx: IosEffect = IosEffect.STANDARD) {
        if (fx == IosEffect.ORIGINAL) return
        val ySize = w * h
        val uvSize = (w / 2) * (h / 2)
        val uOff = ySize
        val vOff = ySize + uvSize

        val baseGamma = fx.midGamma
        val darkBoost = if (clipAvgLuma < 75) (baseGamma - 0.16f * (1f - clipAvgLuma / 75f)).coerceIn(0.74f, baseGamma) else baseGamma
        val yLut = IntArray(256) { i ->
            val x = (i / 255f).coerceIn(0f, 1f)
            val a = x.pow(darkBoost)
            val s = a * a * (3 - 2 * a)
            val b = a + fx.contrast * (s - a)
            val lifted = (fx.shadowLift + b * (1f - fx.shadowLift)).coerceIn(0f, 1f)
            (lifted * 255f + 0.5f).toInt().coerceIn(0, 255)
        }

        // Convert RGB warm multipliers into YUV (Cb, Cr) tint offsets
        val warmShiftU = (fx.warmB - 1f) * 78f - (fx.warmR - 1f) * 28f
        val warmShiftV = (fx.warmR - 1f) * 85f - (fx.warmB - 1f) * 24f

        for (f in frames) {
            val data = f.data
            if (data.size < ySize + uvSize * 2) continue
            for (i in 0 until ySize) {
                val yVal = data[i].toInt() and 0xFF
                data[i] = yLut[yVal].toByte()
            }
            if (fx.mono) {
                java.util.Arrays.fill(data, uOff, uOff + uvSize * 2, 128.toByte())
            } else {
                for (i in 0 until uvSize) {
                    val cb = data[uOff + i].toInt() and 0xFF
                    val cr = data[vOff + i].toInt() and 0xFF
                    val du = cb - 128f
                    val dv = cr - 128f
                    val isSkin = cb in 75..128 && cr in 132..176
                    val sat = if (isSkin) fx.satSkin else fx.sat
                    val wu = warmShiftU + if (isSkin) -1.2f else 0f
                    val wv = warmShiftV + if (isSkin) 1.2f else 0f
                    val nu = (128f + du * sat + wu).toInt().coerceIn(0, 255)
                    val nv = (128f + dv * sat + wv).toInt().coerceIn(0, 255)
                    data[uOff + i] = nu.toByte()
                    data[vOff + i] = nv.toByte()
                }
            }
        }
    }
}
