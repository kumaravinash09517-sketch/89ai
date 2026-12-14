package com.example.ui.avatar

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.example.data.AvatarExpression
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Clean animated "89" companion emblem View for OverlayService.
 * Responds dynamically to live assistant states:
 * - IDLE: subtle breathing cyan ring + slow orbital arc
 * - LISTENING: expanding coral sonar rings + mic-level ticks
 * - SPEAKING: animated teal equalizer waveform arcs around "89"
 * - THINKING_WORKING: rotating indigo/violet dual scanner arcs
 * - GREETING_WAVE / HAPPY_SUCCESS / EMPHATIC_ALERT: state-colored pulse & beacon dot
 */
class Companion89View @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var expression: AvatarExpression = AvatarExpression.IDLE
    private var phase: Float = 0f

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val coreGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        strokeCap = Paint.Cap.ROUND
    }
    private val numeralPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    private val arcRect = RectF()

    private val animator = ValueAnimator.ofFloat(0f, (Math.PI * 20).toFloat()).apply {
        duration = 10_000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!animator.isStarted) animator.start()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator.cancel()
    }

    fun setExpression(newExpression: AvatarExpression) {
        if (expression != newExpression) {
            expression = newExpression
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val radius = minOf(w, h) * 0.43f

        val ringColor = when (expression) {
            AvatarExpression.LISTENING -> Color.parseColor("#FF4D6A")
            AvatarExpression.SPEAKING -> Color.parseColor("#00E5C3")
            AvatarExpression.GREETING_WAVE -> Color.parseColor("#38BDF8")
            AvatarExpression.THINKING_WORKING -> Color.parseColor("#8B5CF6")
            AvatarExpression.HAPPY_SUCCESS -> Color.parseColor("#10B981")
            AvatarExpression.EMPHATIC_ALERT -> Color.parseColor("#F59E0B")
            AvatarExpression.IDLE -> Color.parseColor("#00E5C3")
        }

        // Outer state halo / sonar ripple
        val pulse = 0.5f + 0.5f * sin(phase * 2.4f)
        if (expression == AvatarExpression.LISTENING || expression == AvatarExpression.EMPHATIC_ALERT) {
            val waveR = radius + radius * (0.04f + 0.14f * ((phase * 0.6f) % 1f))
            haloPaint.color = Color.argb((160 - 110 * ((phase * 0.6f) % 1f)).toInt().coerceIn(25, 175), Color.red(ringColor), Color.green(ringColor), Color.blue(ringColor))
            haloPaint.strokeWidth = radius * 0.08f
            canvas.drawCircle(cx, cy, waveR, haloPaint)
        } else {
            haloPaint.color = Color.argb((55 + (pulse * 70).toInt()).coerceIn(35, 150), Color.red(ringColor), Color.green(ringColor), Color.blue(ringColor))
            haloPaint.strokeWidth = radius * 0.09f
            canvas.drawCircle(cx, cy, radius * 1.07f, haloPaint)
        }

        // Obsidian-indigo disc
        bgPaint.shader = LinearGradient(
            0f, 0f, w, h,
            Color.parseColor("#091326"),
            Color.parseColor("#171C42"),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius, bgPaint)

        // Subtle inner radial core glow
        coreGlowPaint.shader = RadialGradient(
            cx, cy, radius * 0.9f,
            Color.argb(60, Color.red(ringColor), Color.green(ringColor), Color.blue(ringColor)),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius * 0.9f, coreGlowPaint)

        // Crisp main border ring
        ringPaint.color = Color.argb(110, Color.red(ringColor), Color.green(ringColor), Color.blue(ringColor))
        ringPaint.strokeWidth = (radius * 0.06f).coerceAtLeast(2f)
        canvas.drawCircle(cx, cy, radius, ringPaint)

        // Dynamic rotating/animated orbital arc according to state
        val sweep = when (expression) {
            AvatarExpression.THINKING_WORKING -> 115f
            AvatarExpression.SPEAKING -> 140f
            AvatarExpression.LISTENING -> 170f
            else -> 88f
        }
        val rotSpeed = when (expression) {
            AvatarExpression.THINKING_WORKING -> 150f
            AvatarExpression.SPEAKING -> 105f
            AvatarExpression.LISTENING -> 90f
            else -> 36f
        }
        val startAngle = (phase * rotSpeed) % 360f
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        ringPaint.color = ringColor
        ringPaint.strokeWidth = (radius * 0.095f).coerceAtLeast(2.5f)
        canvas.drawArc(arcRect, startAngle, sweep, false, ringPaint)

        if (expression == AvatarExpression.THINKING_WORKING) {
            canvas.drawArc(arcRect, startAngle + 180f, 95f, false, ringPaint)
        }

        // Equalizer audio bars at bottom edge when SPEAKING or LISTENING
        if (expression == AvatarExpression.SPEAKING || expression == AvatarExpression.LISTENING) {
            accentPaint.color = ringColor
            val barCount = 5
            val spacing = radius * 0.16f
            val baseY = cy + radius * 0.62f
            for (i in 0 until barCount) {
                val bx = cx + (i - 2) * spacing
                val barH = radius * (0.08f + 0.16f * abs(sin(phase * 5.2f + i * 0.9f)))
                canvas.drawRoundRect(
                    bx - radius * 0.04f,
                    baseY - barH,
                    bx + radius * 0.04f,
                    baseY,
                    radius * 0.03f,
                    radius * 0.03f,
                    accentPaint
                )
            }
        } else if (expression == AvatarExpression.GREETING_WAVE || expression == AvatarExpression.HAPPY_SUCCESS) {
            val dotAngle = Math.toRadians((startAngle + sweep).toDouble())
            accentPaint.color = ringColor
            canvas.drawCircle(
                (cx + cos(dotAngle) * radius).toFloat(),
                (cy + sin(dotAngle) * radius).toFloat(),
                radius * 0.10f,
                accentPaint
            )
        }

        // Bold "89" centerpiece identity
        val textScale = if (expression == AvatarExpression.SPEAKING) 1f + 0.04f * sin(phase * 6f) else 1f
        numeralPaint.color = Color.WHITE
        numeralPaint.textSize = radius * 0.88f * textScale
        val baselineShift = numeralPaint.textSize * 0.34f
        canvas.drawText("89", cx, cy + baselineShift - radius * 0.04f, numeralPaint)

        // Subtle state micro-tag under 89 on larger bubble
        if (radius >= 45f && expression != AvatarExpression.SPEAKING && expression != AvatarExpression.LISTENING) {
            subPaint.color = ringColor
            subPaint.textSize = radius * 0.22f
            val tag = when (expression) {
                AvatarExpression.THINKING_WORKING -> "WORK"
                AvatarExpression.HAPPY_SUCCESS -> "DONE"
                AvatarExpression.EMPHATIC_ALERT -> "ALERT"
                AvatarExpression.GREETING_WAVE -> "LIVE"
                else -> "AI"
            }
            canvas.drawText(tag, cx, cy + radius * 0.68f, subPaint)
        }
    }
}
