package com.vivocam.ios

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Visible iOS 26 Zoom Ruler Wheel Dial.
 *
 * Appears when swiping or long-pressing on the zoom bar, displaying precision tick marks,
 * a glowing iOS yellow center needle, and live zoom readout (e.g. 1.0x .. 8.0x) with haptic ticks.
 */
class ZoomDialView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var zoomRatio: Float = 1f
        set(value) {
            field = value.coerceIn(1f, maxZoom)
            invalidate()
        }

    var maxZoom: Float = 8f
    var onZoomChanged: ((Float) -> Unit)? = null
    var onDialInteractionEnd: (() -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private var lastTouchX = 0f
    private var lastHapticStep = 10

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA18181C.toInt()
        style = Paint.Style.FILL
    }
    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x4CFFFFFF
        strokeWidth = 0.9f * dp
        style = Paint.Style.STROKE
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x77FFFFFF
        strokeWidth = 1.2f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val majorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xEEFFFFFF.toInt()
        strokeWidth = 1.7f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFD60A.toInt()
        strokeWidth = 2.4f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFD60A.toInt()
        textSize = 12f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        rect.set(1f * dp, 1f * dp, w - 1f * dp, h - 1f * dp)
        val r = h * 0.5f
        canvas.drawRoundRect(rect, r, r, pillPaint)
        canvas.drawRoundRect(rect, r, r, pillBorderPaint)

        val cx = w * 0.5f
        val pxPerLogUnit = 95f * dp
        val curLog = ln(zoomRatio.toDouble()).toFloat()

        // Draw tick marks in log-zoom space from 1.0x to maxZoom (0.1x / 0.2x steps)
        val totalTicks = 40
        val maxLog = ln(maxZoom.toDouble()).toFloat()
        for (i in 0..totalTicks) {
            val frac = i.toFloat() / totalTicks
            val tLog = frac * maxLog
            val x = cx + (tLog - curLog) * pxPerLogUnit
            if (x < 14f * dp || x > w - 14f * dp) continue
            val isMajor = (i % 5) == 0
            val topY = h * 0.52f
            val botY = topY + (if (isMajor) 12f * dp else 7f * dp)
            canvas.drawLine(x, topY, x, botY, if (isMajor) majorTickPaint else tickPaint)
        }

        // Fixed iOS Yellow Center Needle + live readout
        canvas.drawLine(cx, h * 0.44f, cx, h - 5f * dp, needlePaint)
        val label = String.format(Locale.US, "%.1fx", zoomRatio).replace(".0x", "x")
        canvas.drawText(label, cx, h * 0.37f, textPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastTouchX = event.x
                lastHapticStep = (zoomRatio * 5f).roundToInt()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastTouchX
                lastTouchX = event.x
                // Dragging left increases zoom (like scrolling ruler right-to-left on iPhone)
                val deltaLog = -dx / (95f * dp)
                val nextZoom = (zoomRatio * exp(deltaLog.toDouble()).toFloat()).coerceIn(1f, maxZoom)
                zoomRatio = nextZoom
                onZoomChanged?.invoke(nextZoom)
                val stepNow = (nextZoom * 5f).roundToInt()
                if (stepNow != lastHapticStep) {
                    lastHapticStep = stepNow
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                onDialInteractionEnd?.invoke()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
