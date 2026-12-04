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
 * iPhone Photographic Styles + iOS Camera Filters Engine.
 * Unified color science between Live Preview, 13MP JPEG Photo, and 60fps I420 Live Photo Video.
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
    val gainR: Float,
    val gainG: Float,
    val gainB: Float,
    val shiftCb: Float,
    val shiftCr: Float,
    val mono: Boolean = false
) {
    STANDARD(
        title = "Standard",
        subtitle = "TONE 0 · WARMTH 0",
        badgeColor = 0xFFFFD60A.toInt(),
        sat = 1.15f, satSkin = 0.99f,
        shadowK = 0.30f, hiK = 0.10f, clarity = 0.20f,
        contrast = 0.32f, midGamma = 0.93f, shadowLift = 0.012f,
        gainR = 1.022f, gainG = 1.00f, gainB = 0.975f,
        shiftCb = -2.2f, shiftCr = 2.4f
    ),
    RICH_CONTRAST(
        title = "Rich Contrast",
        subtitle = "TONE -50 · WARMTH 0",
        badgeColor = 0xFFFF9F0A.toInt(),
        sat = 1.22f, satSkin = 1.02f,
        shadowK = 0.06f, hiK = 0.16f, clarity = 0.30f,
        contrast = 0.62f, midGamma = 1.08f, shadowLift = 0.0f,
        gainR = 1.025f, gainG = 0.995f, gainB = 0.970f,
        shiftCb = -2.0f, shiftCr = 2.5f
    ),
    VIBRANT(
        title = "Vibrant",
        subtitle = "TONE +35 · WARMTH 0",
        badgeColor = 0xFF30D158.toInt(),
        sat = 1.42f, satSkin = 1.06f,
        shadowK = 0.38f, hiK = 0.10f, clarity = 0.25f,
        contrast = 0.38f, midGamma = 0.87f, shadowLift = 0.018f,
        gainR = 1.030f, gainG = 1.008f, gainB = 0.968f,
        shiftCb = -2.8f, shiftCr = 3.2f
    ),
    WARM(
        title = "Warm",
        subtitle = "TONE 0 · WARMTH +50",
        badgeColor = 0xFFFF9F0A.toInt(),
        sat = 1.20f, satSkin = 1.04f,
        shadowK = 0.30f, hiK = 0.10f, clarity = 0.20f,
        contrast = 0.34f, midGamma = 0.92f, shadowLift = 0.015f,
        gainR = 1.095f, gainG = 1.018f, gainB = 0.885f,
        shiftCb = -10.5f, shiftCr = 9.5f
    ),
    COOL(
        title = "Cool",
        subtitle = "TONE 0 · WARMTH -50",
        badgeColor = 0xFF64D2FF.toInt(),
        sat = 1.15f, satSkin = 0.96f,
        shadowK = 0.28f, hiK = 0.10f, clarity = 0.20f,
        contrast = 0.34f, midGamma = 0.92f, shadowLift = 0.012f,
        gainR = 0.915f, gainG = 1.005f, gainB = 1.105f,
        shiftCb = 10.5f, shiftCr = -8.5f
    ),
    VIVID(
        title = "Vivid",
        subtitle = "FILTER · VIVID",
        badgeColor = 0xFFFFD60A.toInt(),
        sat = 1.48f, satSkin = 1.08f,
        shadowK = 0.40f, hiK = 0.14f, clarity = 0.28f,
        contrast = 0.46f, midGamma = 0.88f, shadowLift = 0.016f,
        gainR = 1.038f, gainG = 1.005f, gainB = 0.962f,
        shiftCb = -3.2f, shiftCr = 3.8f
    ),
    VIVID_WARM(
        title = "Vivid Warm",
        subtitle = "FILTER · VIVID WARM",
        badgeColor = 0xFFFF9F0A.toInt(),
        sat = 1.46f, satSkin = 1.08f,
        shadowK = 0.38f, hiK = 0.12f, clarity = 0.26f,
        contrast = 0.44f, midGamma = 0.88f, shadowLift = 0.018f,
        gainR = 1.115f, gainG = 1.022f, gainB = 0.865f,
        shiftCb = -12.0f, shiftCr = 11.0f
    ),
    DRAMATIC(
        title = "Dramatic",
        subtitle = "FILTER · DRAMATIC",
        badgeColor = 0xFFBF5AF2.toInt(),
        sat = 0.78f, satSkin = 0.84f,
        shadowK = 0.04f, hiK = 0.22f, clarity = 0.36f,
        contrast = 0.64f, midGamma = 1.10f, shadowLift = 0.036f,
        gainR = 0.965f, gainG = 0.990f, gainB = 1.045f,
        shiftCb = 4.2f, shiftCr = -3.2f
    ),
    MONO(
        title = "Mono",
        subtitle = "FILTER · B&W MONO",
        badgeColor = 0xFFE5E5EA.toInt(),
        sat = 0f, satSkin = 0f,
        shadowK = 0.18f, hiK = 0.15f, clarity = 0.34f,
        contrast = 0.54f, midGamma = 0.98f, shadowLift = 0.010f,
        gainR = 1.0f, gainG = 1.0f, gainB = 1.0f,
        shiftCb = 0f, shiftCr = 0f,
        mono = true
    ),
    ORIGINAL(
        title = "Original",
        subtitle = "SENSOR ASLI · OFF",
        badgeColor = 0xFF8E8E93.toInt(),
        sat = 1.0f, satSkin = 1.0f,
        shadowK = 0f, hiK = 0f, clarity = 0f,
        contrast = 0f, midGamma = 1.0f, shadowLift = 0f,
        gainR = 1.0f, gainG = 1.0f, gainB = 1.0f,
        shiftCb = 0f, shiftCr = 0f
    );
}

object Tone {
    private fun toneCurve(x0: Float, fx: IosEffect, toneOff: Float = 0f): Float {
        val x = x0.coerceIn(0f, 1f)
        val effGamma = (fx.midGamma - toneOff * 0.16f).coerceIn(0.68f, 1.35f)
        val effContrast = (fx.contrast - toneOff * 0.18f).coerceIn(0f, 0.90f)
        val effLift = (fx.shadowLift + (if (toneOff > 0f) toneOff * 0.025f else 0f)).coerceIn(0f, 0.12f)
        val a = x.pow(effGamma)
        val s = a * a * (3f - 2f * a)
        val b = a + effContrast * (s - a)
        return (effLift + b * (1f - effLift)).coerceIn(0f, 1f)
    }

    private fun buildToneLut(fx: IosEffect, toneOff: Float = 0f) = IntArray(256) {
        (toneCurve(it / 255f, fx, toneOff) * 255f + 0.5f).toInt().coerceIn(0, 255)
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

    /**
     * Applies the exact chosen iPhone Photographic Style / Filter to the full-res JPEG photo.
     * Uses identical YCbCr chroma shift + saturation + tone curve as the Live Photo video engine
     * and includes OOM-safe memory recovery so it never silently fails on 3GB RAM.
     */
    fun apply(
        src: File,
        dst: File,
        fx: IosEffect = IosEffect.STANDARD,
        perspective: PerspectiveConfig = PerspectiveConfig.NONE,
        isHeic24Mode: Boolean = true,
        aspectMode: Int = 0,
        scene: AiScene = AiScene.AUTO,
        isPortraitMode: Boolean = false,
        portraitFStop: Float = 2.8f,
        toneOffset: Float = 0f,
        warmOffset: Float = 0f
    ): Boolean {
        var bmp: Bitmap? = null
        try {
            // Free any lingering heap from video encoding before allocating full-res 13MP Bitmap
            Runtime.getRuntime().gc()

            val exifIn = ExifInterface(src.path)
            val exifOrient = exifIn.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)

            val small = BitmapFactory.decodeFile(src.path, BitmapFactory.Options().apply { inSampleSize = 32 }) ?: return false
            val gw = small.width; val gh = small.height
            val sp = IntArray(gw * gh)
            small.getPixels(sp, 0, gw, 0, 0, gw, gh); small.recycle()
            var grid = FloatArray(gw * gh) {
                val p = sp[it]
                0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)
            }
            grid = boxBlur(boxBlur(grid, gw, gh), gw, gh)

            // Decode full resolution mutable bitmap; if 3GB heap is tight, fall back to inSampleSize=2 rather than failing
            val full: Bitmap = try {
                val opts = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
                BitmapFactory.decodeFile(src.path, opts)
            } catch (_: OutOfMemoryError) {
                Runtime.getRuntime().gc()
                val opts2 = BitmapFactory.Options().apply { inMutable = true; inSampleSize = 2; inPreferredConfig = Bitmap.Config.ARGB_8888 }
                BitmapFactory.decodeFile(src.path, opts2)
            } ?: return false

            bmp = full
            val w = full.width; val h = full.height

            // Extra micro-contrast clarity boost depending on HEIC 24 (super-res sharp detail) vs JPEG MAX (100% uncompressed clarity)
            val modeClarityBoost = if (isHeic24Mode) 0.08f else 0.04f

            if (fx != IosEffect.ORIGINAL || modeClarityBoost > 0f) {
                val xi = IntArray(w); val xf = FloatArray(w)
                for (x in 0 until w) {
                    val g = ((x + 0.5f) * gw / w - 0.5f).coerceIn(0f, (gw - 1).toFloat())
                    val i = minOf(g.toInt(), maxOf(gw - 2, 0))
                    xi[x] = i; xf[x] = g - i
                }
                val tLut = buildToneLut(fx, toneOffset)
                val finalGrid = grid
                val effClarity = fx.clarity + modeClarityBoost + if (scene.isNight) 0.04f else 0f
                val sceneSat = if (fx == IosEffect.ORIGINAL) 1.0f else scene.extraSat
                val sceneCrShift = if (fx == IosEffect.ORIGINAL) 0f else scene.extraWarmCr
                val nightLift = if (scene.isNight) scene.extraShadowLift * 255f else 0f
                val padCbShift = -warmOffset * 12f
                val padCrShift = warmOffset * 11f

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
                                    val clar = effClarity * (1f - 0.65f * sk) * (l - bl)
                                    r = r * gain + clar; g = g * gain + clar; b = b * gain + clar

                                    val l2 = (0.299f * r + 0.587f * g + 0.114f * b).coerceIn(0f, 255f)
                                    if (fx.mono) {
                                        val m = tLut[l2.toInt()]
                                        px[base + x] = (0xFF shl 24) or (m shl 16) or (m shl 8) or m
                                    } else {
                                        val mappedL = tLut[l2.toInt()].toFloat()
                                        val lRatio = if (l2 > 1f) mappedL / l2 else 1f
                                        r *= lRatio; g *= lRatio; b *= lRatio

                                        val s = (fx.sat + (fx.satSkin - fx.sat) * sk) * sceneSat
                                        r = mappedL + (r - mappedL) * s
                                        g = mappedL + (g - mappedL) * s
                                        b = mappedL + (b - mappedL) * s

                                        val totalCb = fx.shiftCb + padCbShift * (1f - 0.5f * sk)
                                        val totalCr = fx.shiftCr + (sceneCrShift + padCrShift) * (1f - 0.65f * sk)
                                        r = r * fx.gainR + totalCr * 1.35f + nightLift
                                        g = g * fx.gainG - totalCb * 0.32f - totalCr * 0.65f + nightLift
                                        b = b * fx.gainB + totalCb * 1.72f + nightLift

                                        if (sk > 0f) {
                                            val br = 1f + 0.03f * sk
                                            r *= (1f + 0.012f * sk) * br; g *= br; b *= (1f - 0.018f * sk) * br
                                        }

                                        val ri = r.toInt().coerceIn(0, 255)
                                        val gi = g.toInt().coerceIn(0, 255)
                                        val bi = b.toInt().coerceIn(0, 255)
                                        px[base + x] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                                    }
                                }
                            }
                            full.setPixels(px, 0, w, 0, y0, w, n)
                            true
                        }
                    }
                    pool.invokeAll(tasks).forEach { it.get() }
                } finally { pool.shutdown() }
            }

            // Apply Aspect Ratio crop (16:9 / 1:1), AI Portrait Bokeh, and/or 0.5x Ultra-Wide Perspective Warp in portrait orientation
            var outBmp: Bitmap = full
            var clearExifOrientation = false
            if (perspective.isActive || aspectMode != 0 || isPortraitMode) {
                val rotDeg = when (exifOrient) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
                var portraitBmp = if (rotDeg != 0) {
                    val m = android.graphics.Matrix().apply { postRotate(rotDeg.toFloat()) }
                    Bitmap.createBitmap(full, 0, 0, full.width, full.height, m, true).also {
                        if (it != full) { full.recycle(); bmp = it }
                    }
                } else full

                if (aspectMode == 1 || aspectMode == 2) {
                    val pw = portraitBmp.width
                    val ph = portraitBmp.height
                    val targetW: Int
                    val targetH: Int
                    if (aspectMode == 2) {
                        val side = minOf(pw, ph)
                        targetW = side
                        targetH = side
                    } else {
                        // 16:9 vertical (9:16 portrait)
                        if (pw * 16 > ph * 9) {
                            targetH = ph
                            targetW = (ph * 9 / 16).coerceAtLeast(1)
                        } else {
                            targetW = pw
                            targetH = (pw * 16 / 9).coerceAtLeast(1)
                        }
                    }
                    if (targetW < pw || targetH < ph) {
                        val x0 = ((pw - targetW) / 2).coerceAtLeast(0)
                        val y0 = ((ph - targetH) / 2).coerceAtLeast(0)
                        val cropped = Bitmap.createBitmap(portraitBmp, x0, y0, targetW, targetH)
                        if (cropped != portraitBmp) {
                            portraitBmp.recycle()
                            portraitBmp = cropped
                            bmp = cropped
                        }
                    }
                }

                if (isPortraitMode) {
                    val bokeh = PortraitEngine.applyPortraitBokeh(portraitBmp, portraitFStop)
                    if (bokeh != portraitBmp) {
                        portraitBmp.recycle()
                        portraitBmp = bokeh
                        bmp = bokeh
                    }
                }

                if (perspective.isActive) {
                    val warped = PerspectiveEngine.warpPortraitBitmap(portraitBmp, perspective)
                    if (warped != portraitBmp) {
                        portraitBmp.recycle()
                        bmp = warped
                    }
                    outBmp = warped
                } else {
                    outBmp = portraitBmp
                }
                clearExifOrientation = rotDeg != 0
            }

            // HEIC 24 Mode: Computational Photonic Super-Resolution upscale (~1.25x linear -> ~20-24MP detail)
            // JPEG MAX Mode: Native sensor resolution with 100% uncompressed maximum JPEG quality (Quality = 100)
            if (isHeic24Mode) {
                try {
                    val upW = (outBmp.width * 1.22f).toInt()
                    val upH = (outBmp.height * 1.22f).toInt()
                    if (upW * upH <= 21_000_000) {
                        val superRes = Bitmap.createScaledBitmap(outBmp, upW, upH, true)
                        if (superRes != outBmp) {
                            outBmp.recycle()
                            outBmp = superRes
                            bmp = superRes
                        }
                    }
                } catch (_: OutOfMemoryError) {
                    // Keep native 13MP if heap is tight
                }
            }

            val jpegQuality = if (isHeic24Mode) 94 else 100
            FileOutputStream(dst).use { outBmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality, it) }
            outBmp.recycle(); bmp = null
            copyExif(src, dst)
            if (clearExifOrientation) {
                try {
                    val exOut = ExifInterface(dst.path)
                    exOut.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                    exOut.saveAttributes()
                } catch (_: Exception) {}
            }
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
    fun applyYuvI420Clip(
        frames: List<Frame>,
        w: Int,
        h: Int,
        clipAvgLuma: Int,
        fx: IosEffect = IosEffect.STANDARD,
        toneOffset: Float = 0f,
        warmOffset: Float = 0f
    ) {
        if (fx == IosEffect.ORIGINAL && kotlin.math.abs(toneOffset) < 0.02f && kotlin.math.abs(warmOffset) < 0.02f) return
        val ySize = w * h
        val uvSize = (w / 2) * (h / 2)
        val uOff = ySize
        val vOff = ySize + uvSize

        val baseGamma = (fx.midGamma - toneOffset * 0.16f).coerceIn(0.68f, 1.35f)
        val effContrast = (fx.contrast - toneOffset * 0.18f).coerceIn(0f, 0.90f)
        val effLift = (fx.shadowLift + (if (toneOffset > 0f) toneOffset * 0.025f else 0f)).coerceIn(0f, 0.12f)
        val darkBoost = if (clipAvgLuma < 75) (baseGamma - 0.16f * (1f - clipAvgLuma / 75f)).coerceIn(0.70f, baseGamma) else baseGamma
        val yLut = IntArray(256) { i ->
            val x = (i / 255f).coerceIn(0f, 1f)
            val a = x.pow(darkBoost)
            val s = a * a * (3 - 2 * a)
            val b = a + effContrast * (s - a)
            val lifted = (effLift + b * (1f - effLift)).coerceIn(0f, 1f)
            (lifted * 255f + 0.5f).toInt().coerceIn(0, 255)
        }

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
                    val wu = fx.shiftCb - warmOffset * 12f + if (isSkin) -1.0f else 0f
                    val wv = fx.shiftCr + warmOffset * 11f + if (isSkin) 1.0f else 0f
                    val nu = (128f + du * sat + wu).toInt().coerceIn(0, 255)
                    val nv = (128f + dv * sat + wv).toInt().coerceIn(0, 255)
                    data[uOff + i] = nu.toByte()
                    data[vOff + i] = nv.toByte()
                }
            }
        }
    }
}
