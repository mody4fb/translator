package com.mody.translator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.min

/** The one big button. Its ring follows the voice while recording and spins while translating. */
class MicButton(context: Context) : View(context) {
    enum class Mode { READY, RECORDING, WORKING, SPEAKING }

    var mode = Mode.READY
        set(value) {
            field = value
            level = 0f
            invalidate()
        }

    /** Loudness from 0 to 1. */
    var level = 0f
        set(value) {
            // Rise at once, fall slowly, so the ring looks steady.
            field = if (value > field) value else field * 0.8f + value * 0.2f
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val box = RectF()

    init {
        isClickable = true
        isFocusable = true
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        alpha = if (isPressed) 0.8f else 1f
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) * 0.34f
        val color = if (mode == Mode.RECORDING) CORAL else AMBER

        if (mode == Mode.RECORDING) {
            fill.color = color
            fill.alpha = 60
            canvas.drawCircle(cx, cy, r * (1.08f + 0.36f * level), fill)
        }
        fill.color = color
        fill.alpha = if (mode == Mode.WORKING) 110 else 255
        canvas.drawCircle(cx, cy, r, fill)

        if (mode == Mode.WORKING || isFocused) {
            line.color = AMBER
            line.strokeWidth = r * 0.06f
            val ring = r * 1.2f
            box.set(cx - ring, cy - ring, cx + ring, cy + ring)
            if (mode == Mode.WORKING) {
                val angle = (SystemClock.uptimeMillis() % 1100) / 1100f * 360f
                canvas.drawArc(box, angle, 90f, false, line)
                postInvalidateOnAnimation()
            } else {
                canvas.drawOval(box, line)
            }
        }

        fill.color = INK
        if (mode == Mode.RECORDING) {
            // A stop square: the next press ends the recording.
            val s = r * 0.3f
            box.set(cx - s, cy - s, cx + s, cy + s)
            canvas.drawRoundRect(box, s * 0.3f, s * 0.3f, fill)
        } else {
            drawMic(canvas, cx, cy, r)
        }
    }

    private fun drawMic(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val w = r * 0.17f
        box.set(cx - w, cy - r * 0.48f, cx + w, cy + r * 0.12f)
        canvas.drawRoundRect(box, w, w, fill)
        line.color = INK
        line.strokeWidth = r * 0.08f
        val a = r * 0.32f
        box.set(cx - a, cy - a - r * 0.04f, cx + a, cy + a - r * 0.04f)
        canvas.drawArc(box, 0f, 180f, false, line)
        canvas.drawLine(cx, cy + a - r * 0.04f, cx, cy + r * 0.48f, line)
        canvas.drawLine(cx - w, cy + r * 0.48f, cx + w, cy + r * 0.48f, line)
    }

    private companion object {
        val AMBER = Color.parseColor("#F2B84B")
        val CORAL = Color.parseColor("#FF6B57")
        val INK = Color.parseColor("#12201E")
    }
}
