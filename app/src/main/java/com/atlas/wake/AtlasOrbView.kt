package com.atlas.wake

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * Animated emerald holographic interface for ATLAS.
 * The ambient rings move while listening; the waveform becomes more energetic
 * while ATLAS is speaking.
 */
class AtlasOrbView(context: Context) : View(context) {

    private val green = Color.rgb(0, 255, 132)
    private val softGreen = Color.rgb(0, 190, 105)
    private val dimGreen = Color.rgb(0, 92, 58)

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.4f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create(
            "sans-serif-light",
            android.graphics.Typeface.NORMAL
        )
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private var speaking = false
    private var animationTime = 0f
    private var animationScheduled = false
    private var attached = false

    fun setSpeaking(value: Boolean) {
        speaking = value
        invalidate()
    }

    private fun scheduleAnimation() {
        if (!attached || animationScheduled) return
        animationScheduled = true
        postOnAnimation {
            animationScheduled = false
            if (attached) {
                animationTime += if (speaking) 0.075f else 0.028f
                invalidate()
                scheduleAnimation()
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        scheduleAnimation()
    }

    override fun onDetachedFromWindow() {
        attached = false
        animationScheduled = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(1, 7, 7))

        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) * 0.34f
        if (radius <= 0f) return

        val energy = if (speaking) 1f else 0.58f
        val pulse = 1f + sin(animationTime * 1.7f) * 0.025f

        // Soft green atmospheric glow.
        glowPaint.color = Color.argb(
            if (speaking) 42 else 24, 0, 255, 130
        )
        glowPaint.strokeWidth = radius * 0.18f
        canvas.drawCircle(cx, cy, radius * pulse, glowPaint)

        // Layered holographic rings.
        for (i in 0..4) {
            val ringRadius = radius * (0.48f + i * 0.145f)
            ringPaint.color = Color.argb(
                95 - i * 12, 0, 230, 125
            )
            ringPaint.strokeWidth = if (i == 2) 2.2f else 1.1f
            val rotation = animationTime * (if (i % 2 == 0) 1f else -0.72f)
            val oval = RectF(
                cx - ringRadius,
                cy - ringRadius,
                cx + ringRadius,
                cy + ringRadius
            )
            canvas.save()
            canvas.rotate(rotation * 22f, cx, cy)
            canvas.drawArc(oval, 18f + i * 13f, 238f - i * 19f, false, ringPaint)
            canvas.drawArc(oval, 270f + i * 8f, 48f + i * 12f, false, ringPaint)
            canvas.restore()
        }

        // Radial sound-wave bars around the core.
        val bars = 72
        for (i in 0 until bars) {
            val angle = (Math.PI * 2.0 * i / bars).toFloat()
            val wave = (sin(animationTime * 3.2f + i * 0.42f) + 1f) * 0.5f
            val secondary = (sin(animationTime * 1.4f - i * 0.19f) + 1f) * 0.5f
            val inner = radius * 0.72f
            val length = radius * (0.035f + wave * 0.10f * energy + secondary * 0.025f)
            val outer = inner + length
            val x1 = cx + cos(angle) * inner
            val y1 = cy + sin(angle) * inner
            val x2 = cx + cos(angle) * outer
            val y2 = cy + sin(angle) * outer
            barPaint.color = Color.argb(
                (115 + wave * 115).toInt(), 0, 255, 132
            )
            barPaint.strokeWidth = if (i % 3 == 0) 3f else 1.7f
            canvas.drawLine(x1, y1, x2, y2, barPaint)
        }

        // Small orbiting data points.
        for (i in 0 until 12) {
            val angle = animationTime * (if (i % 2 == 0) 0.55f else -0.4f) +
                i * (Math.PI.toFloat() / 6f)
            val orbit = radius * (0.92f + (i % 3) * 0.055f)
            dotPaint.color = Color.argb(150, 0, 255, 145)
            val dotRadius = if (i % 3 == 0) 3.2f else 1.8f
            canvas.drawCircle(
                cx + cos(angle) * orbit,
                cy + sin(angle) * orbit,
                dotRadius,
                dotPaint
            )
        }

        // Central holographic core.
        ringPaint.color = Color.argb(170, 0, 255, 135)
        ringPaint.strokeWidth = 1.5f
        canvas.drawCircle(cx, cy, radius * 0.48f, ringPaint)
        canvas.drawCircle(cx, cy, radius * 0.43f, ringPaint)

        textPaint.color = green
        textPaint.textSize = radius * 0.24f
        textPaint.letterSpacing = 0.16f
        textPaint.setShadowLayer(18f, 0f, 0f, green)
        canvas.drawText("ATLAS", cx, cy + radius * 0.055f, textPaint)
        textPaint.clearShadowLayer()

        textPaint.color = softGreen
        textPaint.textSize = radius * 0.065f
        textPaint.letterSpacing = 0.24f
        canvas.drawText(
            if (speaking) "TRANSMITTING" else "SYSTEM ONLINE",
            cx,
            cy + radius * 0.20f,
            textPaint
        )

        // Fine horizontal holographic scan.
        val scanY = cy + sin(animationTime * 1.2f) * radius * 0.37f
        ringPaint.color = Color.argb(65, 0, 255, 130)
        ringPaint.strokeWidth = 1f
        canvas.drawLine(
            cx - radius * 0.42f, scanY,
            cx + radius * 0.42f, scanY,
            ringPaint
        )

        // Status caption beneath the hologram.
        textPaint.color = Color.argb(180, 0, 205, 112)
        textPaint.textSize = 11f
        textPaint.letterSpacing = 0.18f
        canvas.drawText(
            if (speaking) "VOICE OUTPUT ACTIVE" else "VOICE INTERFACE READY",
            cx,
            minOf(height - 12f, cy + radius * 1.30f),
            textPaint
        )
    }
}