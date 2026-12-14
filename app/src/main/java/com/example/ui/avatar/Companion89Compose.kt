package com.example.ui.avatar

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.AvatarExpression
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Clean animated "89" Companion Emblem in Jetpack Compose.
 * Reflects live assistant states: idle, listening, speaking/audio playback, working, greeting, success, alert.
 */
@Composable
fun Companion89Badge(
    expression: AvatarExpression,
    size: Dp = 60.dp,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "companion89Loop")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 10).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "companion89Phase"
    )

    val ringColor = when (expression) {
        AvatarExpression.LISTENING -> Color(0xFFFF4D6A)
        AvatarExpression.SPEAKING -> Color(0xFF00E5C3)
        AvatarExpression.GREETING_WAVE -> Color(0xFF38BDF8)
        AvatarExpression.THINKING_WORKING -> Color(0xFF8B5CF6)
        AvatarExpression.HAPPY_SUCCESS -> Color(0xFF10B981)
        AvatarExpression.EMPHATIC_ALERT -> Color(0xFFF59E0B)
        AvatarExpression.IDLE -> Color(0xFF00E5C3)
    }

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val r = this.size.minDimension * 0.45f
            val cx = center.x
            val cy = center.y

            // Outer ambient halo / sonar pulse
            val pulseAlpha = 0.25f + 0.24f * abs(sin(phase * 1.4f))
            drawCircle(
                color = ringColor.copy(alpha = pulseAlpha),
                radius = r * 1.09f,
                style = Stroke(width = r * 0.085f)
            )

            // Obsidian-indigo disc background
            drawCircle(
                brush = Brush.linearGradient(
                    listOf(Color(0xFF091326), Color(0xFF171C42))
                ),
                radius = r
            )

            // Radial inner glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(ringColor.copy(alpha = 0.24f), Color.Transparent),
                    center = center,
                    radius = r * 0.9f
                ),
                radius = r * 0.9f
            )

            // Subtle base ring
            drawCircle(
                color = ringColor.copy(alpha = 0.42f),
                radius = r,
                style = Stroke(width = (r * 0.06f).coerceAtLeast(1.8f))
            )

            // Orbital active arc
            val rotSpeed = when (expression) {
                AvatarExpression.THINKING_WORKING -> 150f
                AvatarExpression.SPEAKING -> 105f
                AvatarExpression.LISTENING -> 90f
                else -> 36f
            }
            val sweep = when (expression) {
                AvatarExpression.THINKING_WORKING -> 115f
                AvatarExpression.SPEAKING -> 140f
                AvatarExpression.LISTENING -> 170f
                else -> 92f
            }
            val startAngle = (phase * rotSpeed) % 360f
            drawArc(
                color = ringColor,
                startAngle = startAngle,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = Offset(cx - r, cy - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(width = (r * 0.095f).coerceAtLeast(2.4f), cap = StrokeCap.Round)
            )

            if (expression == AvatarExpression.THINKING_WORKING) {
                drawArc(
                    color = ringColor,
                    startAngle = startAngle + 180f,
                    sweepAngle = 95f,
                    useCenter = false,
                    topLeft = Offset(cx - r, cy - r),
                    size = Size(r * 2f, r * 2f),
                    style = Stroke(width = (r * 0.095f).coerceAtLeast(2.4f), cap = StrokeCap.Round)
                )
            }

            // Equalizer waveform bars for audio playback / listening
            if (expression == AvatarExpression.SPEAKING || expression == AvatarExpression.LISTENING) {
                val barCount = 5
                val spacing = r * 0.16f
                val baseY = cy + r * 0.66f
                for (i in 0 until barCount) {
                    val bx = cx + (i - 2) * spacing
                    val barH = r * (0.08f + 0.16f * abs(sin(phase * 5.2f + i * 0.9f)))
                    drawRoundRect(
                        color = ringColor,
                        topLeft = Offset(bx - r * 0.038f, baseY - barH),
                        size = Size(r * 0.076f, barH),
                        cornerRadius = CornerRadius(r * 0.03f, r * 0.03f)
                    )
                }
            } else if (expression == AvatarExpression.GREETING_WAVE || expression == AvatarExpression.HAPPY_SUCCESS) {
                val rad = Math.toRadians((startAngle + sweep).toDouble())
                drawCircle(
                    color = ringColor,
                    radius = r * 0.095f,
                    center = Offset(
                        (cx + cos(rad) * r).toFloat(),
                        (cy + sin(rad) * r).toFloat()
                    )
                )
            }
        }

        val scaleTextSize = (size.value * 0.37f).sp
        Text(
            text = "89",
            fontSize = scaleTextSize,
            fontWeight = FontWeight.ExtraBold,
            color = Color.White,
            letterSpacing = (-0.5).sp
        )
    }
}
