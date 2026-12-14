package com.example.ui.avatar

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.example.data.AvatarExpression
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Custom animated female companion character View (~18yo stylized AI companion) for OverlayService.
 * Supports smooth speaking lip animation, waving hand on greetings, eye blinks, thinking sparkles,
 * listening ring, and optional custom photo URI override.
 */
class GirlAvatarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var expression: AvatarExpression = AvatarExpression.IDLE
    private var customBitmap: Bitmap? = null
    private var loadedUriString: String = ""
    private var phase: Float = 0f

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val hairPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hairHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val skinPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blushPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(115, 255, 110, 145)
    }
    private val outfitPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val eyeWhitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val irisPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val darkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#111827")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val lipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val clipPath = Path()
    private val faceRect = RectF()
    private val mouthRect = RectF()
    private val eyeRect = RectF()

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

    fun setCustomAvatarUri(uriString: String) {
        val clean = uriString.trim()
        if (clean == loadedUriString) return
        loadedUriString = clean
        if (clean.isBlank()) {
            customBitmap = null
            invalidate()
            return
        }
        runCatching {
            val uri = Uri.parse(clean)
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val raw = BitmapFactory.decodeStream(stream)
                if (raw != null) {
                    customBitmap = Bitmap.createScaledBitmap(raw, 256, 256, true)
                    if (customBitmap !== raw) raw.recycle()
                }
            }
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cx = w / 2f
        val cy = h / 2f
        val radius = (minOf(w, h) * 0.45f)
        val bobY = sin(phase * 1.4f) * radius * 0.035f

        val ringColor = when (expression) {
            AvatarExpression.LISTENING -> Color.parseColor("#FF4D6A")
            AvatarExpression.SPEAKING -> Color.parseColor("#00E5C3")
            AvatarExpression.GREETING_WAVE -> Color.parseColor("#38BDF8")
            AvatarExpression.THINKING_WORKING -> Color.parseColor("#8B5CF6")
            AvatarExpression.HAPPY_SUCCESS -> Color.parseColor("#10B981")
            AvatarExpression.EMPHATIC_ALERT -> Color.parseColor("#F59E0B")
            AvatarExpression.IDLE -> Color.parseColor("#00E5C3")
        }

        // Outer ambient pulse halo
        val pulse = 0.5f + 0.5f * sin(phase * 2.2f)
        ringPaint.color = Color.argb((70 + (pulse * 75).toInt()).coerceIn(40, 170), Color.red(ringColor), Color.green(ringColor), Color.blue(ringColor))
        ringPaint.strokeWidth = radius * 0.10f
        canvas.drawCircle(cx, cy, radius + radius * 0.06f, ringPaint)

        // Background disc
        bgPaint.shader = LinearGradient(
            0f, 0f, w, h,
            Color.parseColor("#0C1630"),
            Color.parseColor("#1B1440"),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius, bgPaint)

        val custom = customBitmap
        if (custom != null) {
            canvas.save()
            clipPath.reset()
            clipPath.addCircle(cx, cy, radius * 0.94f, Path.Direction.CW)
            canvas.clipPath(clipPath)
            val dest = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
            canvas.drawBitmap(custom, null, dest, null)
            canvas.restore()
        } else {
            drawStylizedGirlCharacter(canvas, cx, cy, radius, bobY, ringColor)
        }

        // Crisp glowing status ring border
        ringPaint.color = ringColor
        ringPaint.strokeWidth = radius * 0.075f
        canvas.drawCircle(cx, cy, radius, ringPaint)

        // Animated greeting hand / sparkle overlay on top-right edge
        if (expression == AvatarExpression.GREETING_WAVE) {
            drawWavingHandAccent(canvas, cx, cy, radius)
        } else if (expression == AvatarExpression.THINKING_WORKING) {
            val orbitAngle = phase * 2.4f
            accentPaint.color = Color.parseColor("#C4B5FD")
            canvas.drawCircle(
                cx + cos(orbitAngle) * radius * 0.88f,
                cy + sin(orbitAngle) * radius * 0.88f,
                radius * 0.09f,
                accentPaint
            )
        }

        // Subtle "89" jewel pin in bottom-right corner
        val badgeCx = cx + radius * 0.68f
        val badgeCy = cy + radius * 0.68f
        val badgeR = radius * 0.25f
        accentPaint.color = Color.parseColor("#091124")
        canvas.drawCircle(badgeCx, badgeCy, badgeR + 1.5f, accentPaint)
        accentPaint.color = ringColor
        canvas.drawCircle(badgeCx, badgeCy, badgeR * 0.86f, accentPaint)
        badgeTextPaint.color = Color.parseColor("#06101C")
        badgeTextPaint.textSize = badgeR * 1.05f
        canvas.drawText("89", badgeCx, badgeCy + badgeR * 0.36f, badgeTextPaint)
    }

    private fun drawStylizedGirlCharacter(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        bobY: Float,
        accentColor: Int
    ) {
        canvas.save()
        clipPath.reset()
        clipPath.addCircle(cx, cy, radius * 0.95f, Path.Direction.CW)
        canvas.clipPath(clipPath)

        // Back hair (rich indigo-violet)
        hairPaint.color = Color.parseColor("#1D1B4B")
        canvas.drawCircle(cx, cy - radius * 0.08f + bobY, radius * 0.62f, hairPaint)
        canvas.drawOval(
            cx - radius * 0.62f,
            cy - radius * 0.16f + bobY,
            cx + radius * 0.62f,
            cy + radius * 0.85f + bobY,
            hairPaint
        )

        // Shoulders & sleek cyber-jacket collar
        outfitPaint.color = Color.parseColor("#2563EB")
        canvas.drawOval(
            cx - radius * 0.66f,
            cy + radius * 0.42f + bobY * 0.5f,
            cx + radius * 0.66f,
            cy + radius * 1.18f + bobY * 0.5f,
            outfitPaint
        )
        accentPaint.color = accentColor
        canvas.drawRect(
            cx - radius * 0.18f,
            cy + radius * 0.48f + bobY * 0.5f,
            cx + radius * 0.18f,
            cy + radius * 0.92f + bobY * 0.5f,
            accentPaint
        )

        // Neck & Head (warm peach skin)
        skinPaint.color = Color.parseColor("#FFD2B8")
        canvas.drawRect(
            cx - radius * 0.13f,
            cy + radius * 0.24f + bobY * 0.7f,
            cx + radius * 0.13f,
            cy + radius * 0.54f + bobY * 0.7f,
            skinPaint
        )

        val headCy = cy - radius * 0.05f + bobY
        val headRx = radius * 0.43f
        val headRy = radius * 0.46f
        faceRect.set(cx - headRx, headCy - headRy, cx + headRx, headCy + headRy)
        canvas.drawOval(faceRect, skinPaint)

        // Rosy blush cheeks
        canvas.drawOval(
            cx - radius * 0.31f,
            headCy + radius * 0.08f,
            cx - radius * 0.14f,
            headCy + radius * 0.18f,
            blushPaint
        )
        canvas.drawOval(
            cx + radius * 0.14f,
            headCy + radius * 0.08f,
            cx + radius * 0.31f,
            headCy + radius * 0.18f,
            blushPaint
        )

        // Expressive Eyes + Periodic Blink
        val blinkWave = abs(sin(phase * 0.75f))
        val isBlinking = blinkWave > 0.985f
        val eyeY = headCy - radius * 0.01f
        val eyeOffsetX = radius * 0.18f
        val eyeR = radius * 0.095f

        darkPaint.strokeWidth = (radius * 0.036f).coerceAtLeast(1.8f)

        if (isBlinking || expression == AvatarExpression.HAPPY_SUCCESS) {
            // Happy / blink curved arches
            for (dir in listOf(-1f, 1f)) {
                val ex = cx + dir * eyeOffsetX
                eyeRect.set(ex - eyeR, eyeY - eyeR * 0.6f, ex + eyeR, eyeY + eyeR * 0.7f)
                canvas.drawArc(eyeRect, 195f, 150f, false, darkPaint)
            }
        } else {
            irisPaint.color = Color.parseColor("#0EA5E9")
            for (dir in listOf(-1f, 1f)) {
                val ex = cx + dir * eyeOffsetX
                canvas.drawCircle(ex, eyeY, eyeR, eyeWhitePaint)
                canvas.drawCircle(ex, eyeY + eyeR * 0.06f, eyeR * 0.68f, irisPaint)
                accentPaint.color = Color.parseColor("#0F172A")
                canvas.drawCircle(ex, eyeY + eyeR * 0.06f, eyeR * 0.34f, accentPaint)
                canvas.drawCircle(ex - eyeR * 0.25f, eyeY - eyeR * 0.24f, eyeR * 0.24f, eyeWhitePaint)
            }
        }

        // Eyebrows reacting to mood
        val browRaise = when (expression) {
            AvatarExpression.LISTENING, AvatarExpression.GREETING_WAVE -> -radius * 0.03f
            AvatarExpression.THINKING_WORKING -> -radius * 0.02f
            AvatarExpression.EMPHATIC_ALERT -> radius * 0.02f
            else -> 0f
        }
        for (dir in listOf(-1f, 1f)) {
            val bx = cx + dir * eyeOffsetX
            val tilt = if (expression == AvatarExpression.THINKING_WORKING && dir > 0) -radius * 0.03f else 0f
            canvas.drawLine(
                bx - eyeR * 0.85f,
                eyeY - eyeR * 1.45f + browRaise,
                bx + eyeR * 0.85f,
                eyeY - eyeR * 1.52f + browRaise + tilt,
                darkPaint
            )
        }

        // Mouth animation (speaking cadence / warm smile / thoughtful 'o')
        val mouthY = headCy + radius * 0.22f
        lipPaint.color = Color.parseColor("#E11D48")
        when (expression) {
            AvatarExpression.SPEAKING -> {
                val openH = (0.04f + 0.085f * abs(sin(phase * 6.5f))) * radius
                mouthRect.set(cx - radius * 0.11f, mouthY - openH, cx + radius * 0.11f, mouthY + openH)
                lipPaint.style = Paint.Style.FILL
                canvas.drawOval(mouthRect, lipPaint)
            }
            AvatarExpression.GREETING_WAVE, AvatarExpression.HAPPY_SUCCESS -> {
                mouthRect.set(cx - radius * 0.13f, mouthY - radius * 0.05f, cx + radius * 0.13f, mouthY + radius * 0.11f)
                lipPaint.style = Paint.Style.FILL
                canvas.drawArc(mouthRect, 0f, 180f, true, lipPaint)
            }
            AvatarExpression.THINKING_WORKING -> {
                lipPaint.style = Paint.Style.FILL
                canvas.drawCircle(cx + radius * 0.03f, mouthY + radius * 0.02f, radius * 0.045f, lipPaint)
            }
            else -> {
                mouthRect.set(cx - radius * 0.11f, mouthY - radius * 0.04f, cx + radius * 0.11f, mouthY + radius * 0.07f)
                lipPaint.style = Paint.Style.STROKE
                lipPaint.strokeWidth = (radius * 0.034f).coerceAtLeast(1.8f)
                lipPaint.strokeCap = Paint.Cap.ROUND
                canvas.drawArc(mouthRect, 15f, 150f, false, lipPaint)
            }
        }

        // Front side-swept bangs & hair clip
        hairPaint.color = Color.parseColor("#2E1065")
        val bangsPath = Path().apply {
            moveTo(cx - radius * 0.48f, headCy - radius * 0.10f)
            quadTo(cx - radius * 0.15f, headCy - radius * 0.22f, cx + radius * 0.05f, headCy - radius * 0.48f)
            quadTo(cx + radius * 0.28f, headCy - radius * 0.24f, cx + radius * 0.48f, headCy - radius * 0.05f)
            arcTo(
                RectF(cx - radius * 0.52f, headCy - radius * 0.56f, cx + radius * 0.52f, headCy + radius * 0.30f),
                -15f,
                -155f,
                false
            )
            close()
        }
        canvas.drawPath(bangsPath, hairPaint)

        // Neon teal hair highlight strand & cute pin
        hairHighlightPaint.color = Color.parseColor("#22D3EE")
        hairHighlightPaint.style = Paint.Style.STROKE
        hairHighlightPaint.strokeWidth = (radius * 0.042f).coerceAtLeast(2f)
        hairHighlightPaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(
            cx - radius * 0.30f,
            headCy - radius * 0.22f,
            cx - radius * 0.14f,
            headCy - radius * 0.36f,
            hairHighlightPaint
        )

        canvas.restore()
    }

    private fun drawWavingHandAccent(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        val waveDeg = sin(phase * 8f) * 20f
        val hx = cx + radius * 0.72f
        val hy = cy - radius * 0.46f
        canvas.save()
        canvas.rotate(waveDeg, hx, hy)
        skinPaint.color = Color.parseColor("#FFD2B8")
        canvas.drawCircle(hx, hy, radius * 0.16f, skinPaint)
        for (i in -1..1) {
            canvas.drawLine(
                hx + i * radius * 0.07f,
                hy - radius * 0.08f,
                hx + i * radius * 0.09f,
                hy - radius * 0.23f,
                skinPaint.apply {
                    strokeWidth = (radius * 0.065f).coerceAtLeast(2f)
                    strokeCap = Paint.Cap.ROUND
                }
            )
        }
        canvas.restore()
    }
}
