package com.vivocam.ios

/**
 * Lightweight Real-Time AI Scene Classifier (< 0.4ms on 720x540 I420 frames).
 *
 * Detects:
 *  - NIGHT (low-light -> activates Night Mode shadow lift & chroma noise suppression)
 *  - PORTRAIT (skin-tone subject -> protects skin warmth & avoids over-sharpening)
 *  - FOOD (rich warm tones -> boosts appetizing saturation & contrast)
 *  - SKY_OUTDOOR (high blue sky/outdoor -> deepens sky & crisp foliage)
 *  - AUTO (balanced standard)
 */
enum class AiScene(
    val badge: String?,
    val extraSat: Float,
    val extraWarmCr: Float,
    val extraShadowLift: Float,
    val isNight: Boolean = false
) {
    AUTO(null, 1.0f, 0f, 0f),
    NIGHT("🌙 NIGHT", 0.96f, 0f, 0.024f, isNight = true),
    PORTRAIT("👤 PORTRAIT", 0.98f, 1.2f, 0.008f),
    FOOD("🍽 FOOD", 1.12f, 2.8f, 0.004f),
    SKY_OUTDOOR("☁ OUTDOOR", 1.08f, -0.5f, 0f)
}

object SceneAnalyzer {

    fun classifyI420(data: ByteArray, w: Int, h: Int, avgLuma: Int): AiScene {
        if (w < 32 || h < 32 || data.size < w * h * 3 / 2) return AiScene.AUTO
        if (avgLuma < 52) return AiScene.NIGHT

        val ySize = w * h
        val cw = w / 2
        val ch = h / 2
        val uOff = ySize
        val vOff = ySize + cw * ch

        var total = 0
        var skinCount = 0
        var warmCount = 0
        var blueCount = 0

        var cy = 2
        while (cy < ch - 2) {
            val uvRow = cy * cw
            val yRow = (cy * 2) * w
            var cx = 2
            while (cx < cw - 2) {
                val yv = data[yRow + cx * 2].toInt() and 0xFF
                val cb = data[uOff + uvRow + cx].toInt() and 0xFF
                val cr = data[vOff + uvRow + cx].toInt() and 0xFF
                total++

                if (yv > 45 && cb in 76..126 && cr in 133..175) {
                    skinCount++
                }
                if (yv > 55 && cr >= 142 && cb <= 122) {
                    warmCount++
                }
                if (yv > 70 && cb >= 140 && cr <= 124) {
                    blueCount++
                }
                cx += 6
            }
            cy += 6
        }

        if (total == 0) return AiScene.AUTO
        val skinRatio = skinCount.toFloat() / total
        val warmRatio = warmCount.toFloat() / total
        val blueRatio = blueCount.toFloat() / total

        return when {
            skinRatio > 0.11f -> AiScene.PORTRAIT
            warmRatio > 0.24f -> AiScene.FOOD
            blueRatio > 0.20f -> AiScene.SKY_OUTDOOR
            else -> AiScene.AUTO
        }
    }
}
