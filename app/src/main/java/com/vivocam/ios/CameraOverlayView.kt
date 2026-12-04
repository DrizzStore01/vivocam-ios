package com.vivocam.ios

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws authentic iPhone iOS 17/18 camera viewfinder overlays:
 *  - Rule-of-thirds 3x3 ultra-thin grid lines
 *  - Center Gyro/Accelerometer Horizon Level bar (turns iOS Yellow #FFD60A when level within ±1.2°)
 *  - iOS Yellow Focus Square with 4 inner ticks + vertical Sun Exposure slider right beside the focus box
 */
class CameraOverlayView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var showGrid: Boolean = true
        set(value) { field = value; invalidate() }

    /** Device roll angle in degrees (-45..+45). */
    var rollDeg: Float = 0f
        set(value) { field = value; invalidate() }

    var showLevel: Boolean = true
        set(value) { field = value; invalidate() }

    // Focus square & sun EV slider state
    var focusVisible: Boolean = false
    var focusX: Float = 0f
    var focusY: Float = 0f
    var focusScale: Float = 1f
    var focusAlpha: Float = 1f
    /** Normalized exposure compensation in -1f..+1f */
    var evNorm: Float = 0f

    /** Flat-lay top-down dual crosshairs state */
    var flatActive: Boolean = false
    var flatDx: Float = 0f
    var flatDy: Float = 0f

    private val dp = resources.displayMetrics.density

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x40FFFFFF
        strokeWidth = 0.8f * dp
        style = Paint.Style.STROKE
    }
    private val gridShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x22000000
        strokeWidth = 1.4f * dp
        style = Paint.Style.STROKE
    }
    private val levelWhitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x88FFFFFF.toInt()
        strokeWidth = 1.3f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val levelYellowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFD60A.toInt()
        strokeWidth = 1.8f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFD60A.toInt()
        strokeWidth = 1.4f * dp
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val sunFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFD60A.toInt()
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1) Rule-of-thirds 3x3 iOS Grid
        if (showGrid) {
            val x1 = w / 3f; val x2 = w * 2f / 3f
            val y1 = h / 3f; val y2 = h * 2f / 3f
            for (p in arrayOf(gridShadowPaint, gridPaint)) {
                canvas.drawLine(x1, 0f, x1, h, p)
                canvas.drawLine(x2, 0f, x2, h, p)
                canvas.drawLine(0f, y1, w, y1, p)
                canvas.drawLine(0f, y2, w, y2, p)
            }
        }

        // 2) iOS Center Horizon Level Bar (visible when roll is within ±15°)
        if (showLevel && abs(rollDeg) < 15f) {
            val isLevel = abs(rollDeg) <= 1.15f
            val cx = w * 0.5f
            val cy = h * 0.5f
            val outerHalf = 34f * dp
            val innerGap = 17f * dp
            val p = if (isLevel) levelYellowPaint else levelWhitePaint

            if (isLevel) {
                canvas.drawLine(cx - outerHalf, cy, cx + outerHalf, cy, p)
            } else {
                canvas.drawLine(cx - outerHalf, cy, cx - innerGap, cy, levelWhitePaint)
                canvas.drawLine(cx + innerGap, cy, cx + outerHalf, cy, levelWhitePaint)
                canvas.save()
                canvas.rotate(-rollDeg, cx, cy)
                canvas.drawLine(cx - innerGap + 2f * dp, cy, cx + innerGap - 2f * dp, cy, p)
                canvas.restore()
            }
        }

        // 2b) iOS Flat-Lay Top-Down Dual Crosshairs (when phone points straight down/up)
        if (flatActive) {
            val cx = w * 0.5f
            val cy = h * 0.5f
            val ox = (flatDx * 22f * dp).coerceIn(-28f * dp, 28f * dp)
            val oy = (flatDy * 22f * dp).coerceIn(-28f * dp, 28f * dp)
            val aligned = abs(flatDx) < 0.28f && abs(flatDy) < 0.28f
            val cSize = 11f * dp
            if (aligned) {
                canvas.drawLine(cx - cSize, cy, cx + cSize, cy, levelYellowPaint)
                canvas.drawLine(cx, cy - cSize, cx, cy + cSize, levelYellowPaint)
            } else {
                // Fixed target cross (white)
                canvas.drawLine(cx - cSize, cy, cx + cSize, cy, levelWhitePaint)
                canvas.drawLine(cx, cy - cSize, cx, cy + cSize, levelWhitePaint)
                // Floating gravity cross (yellow)
                canvas.drawLine(cx + ox - cSize * 0.85f, cy + oy, cx + ox + cSize * 0.85f, cy + oy, levelYellowPaint)
                canvas.drawLine(cx + ox, cy + oy - cSize * 0.85f, cx + ox, cy + oy + cSize * 0.85f, levelYellowPaint)
            }
        }

        // 3) iOS Focus Square + 4 inner ticks + Sun Exposure Vertical Slider
        if (focusVisible && focusAlpha > 0.02f) {
            val a = (focusAlpha * 255).toInt().coerceIn(0, 255)
            focusPaint.alpha = a
            sunFillPaint.alpha = a

            val boxHalf = 36f * dp * focusScale
            val tickLen = 5.5f * dp * focusScale
            val left = focusX - boxHalf
            val top = focusY - boxHalf
            val right = focusX + boxHalf
            val bottom = focusY + boxHalf

            canvas.drawRect(left, top, right, bottom, focusPaint)
            canvas.drawLine(focusX, top, focusX, top + tickLen, focusPaint)
            canvas.drawLine(focusX, bottom - tickLen, focusX, bottom, focusPaint)
            canvas.drawLine(left, focusY, left + tickLen, focusY, focusPaint)
            canvas.drawLine(right - tickLen, focusY, right, focusY, focusPaint)

            val sliderX = if (right + 28f * dp < w) right + 18f * dp else left - 18f * dp
            val trackHalf = 38f * dp
            val trackTop = focusY - trackHalf
            val trackBot = focusY + trackHalf
            val sunY = (focusY - evNorm.coerceIn(-1f, 1f) * (trackHalf - 10f * dp))
            val sunGap = 11f * dp

            if (sunY - sunGap > trackTop) {
                canvas.drawLine(sliderX, trackTop, sliderX, sunY - sunGap, focusPaint)
            }
            if (sunY + sunGap < trackBot) {
                canvas.drawLine(sliderX, sunY + sunGap, sliderX, trackBot, focusPaint)
            }

            val sunR = 3.5f * dp
            canvas.drawCircle(sliderX, sunY, sunR, sunFillPaint)
            val rayIn = 5.2f * dp
            val rayOut = 7.6f * dp
            for (k in 0 until 8) {
                val ang = (k * Math.PI / 4.0)
                val cs = cos(ang).toFloat()
                val sn = sin(ang).toFloat()
                canvas.drawLine(
                    sliderX + cs * rayIn, sunY + sn * rayIn,
                    sliderX + cs * rayOut, sunY + sn * rayOut,
                    focusPaint
                )
            }
        }
    }
}
