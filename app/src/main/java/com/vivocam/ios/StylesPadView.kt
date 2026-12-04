package com.vivocam.ios

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Authentic iPhone 16 / iOS 26 Photographic Styles 2D Control Pad.
 *
 * - Horizontal X axis: Warmth (-1.0 Cool .. +1.0 Warm)
 * - Vertical Y axis: Tone (+1.0 Bright Lift top .. -1.0 Deep Contrast bottom)
 * - Double-tap anywhere on the pad to snap back to (0, 0) neutral.
 */
class StylesPadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var toneValue: Float = 0f
        set(value) {
            field = value.coerceIn(-1f, 1f)
            invalidate()
        }

    var warmValue: Float = 0f
        set(value) {
            field = value.coerceIn(-1f, 1f)
            invalidate()
        }

    var onPadChanged: ((tone: Float, warm: Float, fromUser: Boolean) -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private var lastTapMs = 0L
    private var dragging = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFFFFF
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55FFFFFF
        strokeWidth = 1f * dp
        style = Paint.Style.STROKE
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x30FFFFFF
        strokeWidth = 0.8f * dp
        style = Paint.Style.STROKE
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        strokeWidth = 1.1f * dp
        style = Paint.Style.STROKE
    }
    private val thumbGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55FFD60A
        style = Paint.Style.FILL
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val thumbRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFD60A.toInt()
        strokeWidth = 2f * dp
        style = Paint.Style.STROKE
    }
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pad = 8f * dp
        rect.set(pad, pad, w - pad, h - pad)
        val r = 14f * dp
        canvas.drawRoundRect(rect, r, r, bgPaint)
        canvas.drawRoundRect(rect, r, r, borderPaint)

        val iw = rect.width()
        val ih = rect.height()
        // 4x4 subtle grid
        for (i in 1..3) {
            val gx = rect.left + iw * i / 4f
            val gy = rect.top + ih * i / 4f
            val p = if (i == 2) axisPaint else gridPaint
            canvas.drawLine(gx, rect.top, gx, rect.bottom, p)
            canvas.drawLine(rect.left, gy, rect.right, gy, p)
        }

        // Thumb position
        val tx = rect.left + ((warmValue + 1f) * 0.5f) * iw
        val ty = rect.top + ((1f - toneValue) * 0.5f) * ih
        val thumbR = if (dragging) 10f * dp else 8f * dp
        canvas.drawCircle(tx, ty, thumbR + 4f * dp, thumbGlowPaint)
        canvas.drawCircle(tx, ty, thumbR, thumbPaint)
        canvas.drawCircle(tx, ty, thumbR, thumbRingPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val pad = 8f * dp
        val iw = (width - 2f * pad).coerceAtLeast(1f)
        val ih = (height - 2f * pad).coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val now = System.currentTimeMillis()
                if (now - lastTapMs < 260L) {
                    toneValue = 0f
                    warmValue = 0f
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onPadChanged?.invoke(0f, 0f, true)
                    lastTapMs = 0L
                    return true
                }
                lastTapMs = now
                dragging = true
                updateFromTouch(event.x, event.y, pad, iw, ih)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging) updateFromTouch(event.x, event.y, pad, iw, ih)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateFromTouch(x: Float, y: Float, pad: Float, iw: Float, ih: Float) {
        val nx = (((x - pad) / iw) * 2f - 1f).coerceIn(-1f, 1f)
        val ny = (1f - ((y - pad) / ih) * 2f).coerceIn(-1f, 1f)
        // Soft center magnetic snap within 0.06
        val snapW = if (abs(nx) < 0.06f) 0f else nx
        val snapT = if (abs(ny) < 0.06f) 0f else ny
        warmValue = snapW
        toneValue = snapT
        onPadChanged?.invoke(toneValue, warmValue, true)
    }
}
