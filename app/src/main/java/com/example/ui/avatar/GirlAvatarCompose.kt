package com.example.ui.avatar

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.AvatarExpression
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sin

/**
 * Animated Jetpack Compose companion avatar (~18yo stylized girl character) with live expressions
 * (speaking, greeting wave, listening, thinking, happy) and optional Photo Picker custom image override.
 */
@Composable
fun GirlAvatarBadge(
    expression: AvatarExpression,
    customAvatarUri: String = "",
    size: Dp = 56.dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var customBitmap by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(customAvatarUri) {
        val clean = customAvatarUri.trim()
        if (clean.isBlank()) {
            customBitmap = null
        } else {
            customBitmap = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(Uri.parse(clean))?.use { stream ->
                        val decoded = BitmapFactory.decodeStream(stream)
                        decoded?.let { Bitmap.createScaledBitmap(it, 256, 256, true) }
                    }
                }.getOrNull()
            }
        }
    }

    val transition = rememberInfiniteTransition(label = "girlAvatarLoop")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 10).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "avatarPhase"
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
        val loaded = customBitmap
        if (loaded != null) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = "Assistant 89 Avatar",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .border(2.5.dp, ringColor, CircleShape)
            )
        } else {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = this.size.minDimension * 0.46f
                val cx = center.x
                val cy = center.y
                val bobY = sin(phase * 1.4f) * r * 0.035f

                // Outer glow ring
                drawCircle(
                    color = ringColor.copy(alpha = 0.28f + 0.22f * abs(sin(phase))),
                    radius = r * 1.07f,
                    style = Stroke(width = r * 0.09f)
                )

                // Disc gradient background
                drawCircle(
                    brush = Brush.linearGradient(
                        listOf(Color(0xFF0C1630), Color(0xFF1E1645))
                    ),
                    radius = r
                )

                val headCy = cy - r * 0.05f + bobY
                val skin = Color(0xFFFFD2B8)
                val hairBack = Color(0xFF1D1B4B)
                val hairFront = Color(0xFF2E1065)

                // Back hair silhouette
                drawCircle(
                    color = hairBack,
                    radius = r * 0.62f,
                    center = Offset(cx, headCy - r * 0.03f)
                )
                drawOval(
                    color = hairBack,
                    topLeft = Offset(cx - r * 0.56f, headCy - r * 0.05f),
                    size = Size(r * 1.12f, r * 0.88f)
                )

                // Outfit collar inside lower circle
                drawOval(
                    color = Color(0xFF2563EB),
                    topLeft = Offset(cx - r * 0.56f, cy + r * 0.42f),
                    size = Size(r * 1.12f, r * 0.52f)
                )

                // Face
                drawOval(
                    color = skin,
                    topLeft = Offset(cx - r * 0.42f, headCy - r * 0.44f),
                    size = Size(r * 0.84f, r * 0.90f)
                )

                // Blush cheeks
                drawOval(
                    color = Color(0x70FF6E91),
                    topLeft = Offset(cx - r * 0.31f, headCy + r * 0.08f),
                    size = Size(r * 0.17f, r * 0.09f)
                )
                drawOval(
                    color = Color(0x70FF6E91),
                    topLeft = Offset(cx + r * 0.14f, headCy + r * 0.08f),
                    size = Size(r * 0.17f, r * 0.09f)
                )

                // Eyes + blink
                val blink = abs(sin(phase * 0.8f)) > 0.985f
                val eyeY = headCy - r * 0.01f
                val eyeOffsetX = r * 0.18f
                val eyeR = r * 0.095f
                if (blink || expression == AvatarExpression.HAPPY_SUCCESS) {
                    for (dir in listOf(-1f, 1f)) {
                        val ex = cx + dir * eyeOffsetX
                        drawArc(
                            color = Color(0xFF111827),
                            startAngle = 195f,
                            sweepAngle = 150f,
                            useCenter = false,
                            topLeft = Offset(ex - eyeR, eyeY - eyeR * 0.6f),
                            size = Size(eyeR * 2f, eyeR * 1.2f),
                            style = Stroke(width = (r * 0.036f).coerceAtLeast(1.8f), cap = StrokeCap.Round)
                        )
                    }
                } else {
                    for (dir in listOf(-1f, 1f)) {
                        val ex = cx + dir * eyeOffsetX
                        drawCircle(Color.White, radius = eyeR, center = Offset(ex, eyeY))
                        drawCircle(Color(0xFF0EA5E9), radius = eyeR * 0.68f, center = Offset(ex, eyeY))
                        drawCircle(Color(0xFF0F172A), radius = eyeR * 0.34f, center = Offset(ex, eyeY))
                        drawCircle(Color.White, radius = eyeR * 0.24f, center = Offset(ex - eyeR * 0.24f, eyeY - eyeR * 0.24f))
                    }
                }

                // Mouth expression
                val mouthY = headCy + r * 0.22f
                when (expression) {
                    AvatarExpression.SPEAKING -> {
                        val openH = (0.045f + 0.08f * abs(sin(phase * 6.5f))) * r
                        drawOval(
                            color = Color(0xFFE11D48),
                            topLeft = Offset(cx - r * 0.11f, mouthY - openH),
                            size = Size(r * 0.22f, openH * 2f)
                        )
                    }
                    AvatarExpression.GREETING_WAVE, AvatarExpression.HAPPY_SUCCESS -> {
                        drawArc(
                            color = Color(0xFFE11D48),
                            startAngle = 0f,
                            sweepAngle = 180f,
                            useCenter = true,
                            topLeft = Offset(cx - r * 0.13f, mouthY - r * 0.04f),
                            size = Size(r * 0.26f, r * 0.16f)
                        )
                    }
                    else -> {
                        drawArc(
                            color = Color(0xFFE11D48),
                            startAngle = 15f,
                            sweepAngle = 150f,
                            useCenter = false,
                            topLeft = Offset(cx - r * 0.11f, mouthY - r * 0.04f),
                            size = Size(r * 0.22f, r * 0.11f),
                            style = Stroke(width = (r * 0.036f).coerceAtLeast(1.8f), cap = StrokeCap.Round)
                        )
                    }
                }

                // Bangs
                val bangs = Path().apply {
                    moveTo(cx - r * 0.45f, headCy - r * 0.10f)
                    quadraticTo(cx - r * 0.14f, headCy - r * 0.22f, cx + r * 0.05f, headCy - r * 0.46f)
                    quadraticTo(cx + r * 0.26f, headCy - r * 0.22f, cx + r * 0.45f, headCy - r * 0.06f)
                    arcTo(
                        rect = Rect(cx - r * 0.49f, headCy - r * 0.54f, cx + r * 0.49f, headCy + r * 0.28f),
                        startAngleDegrees = -15f,
                        sweepAngleDegrees = -155f,
                        forceMoveTo = false
                    )
                    close()
                }
                drawPath(bangs, color = hairFront)
                drawLine(
                    color = Color(0xFF22D3EE),
                    start = Offset(cx - r * 0.28f, headCy - r * 0.22f),
                    end = Offset(cx - r * 0.12f, headCy - r * 0.35f),
                    strokeWidth = (r * 0.04f).coerceAtLeast(1.8f),
                    cap = StrokeCap.Round
                )

                // Waving hand accent when greeting
                if (expression == AvatarExpression.GREETING_WAVE) {
                    val handCenter = Offset(cx + r * 0.72f, cy - r * 0.42f)
                    rotate(degrees = sin(phase * 7.5f) * 20f, pivot = handCenter) {
                        drawCircle(color = skin, radius = r * 0.15f, center = handCenter)
                    }
                }

                // Crisp ring border
                drawCircle(
                    color = ringColor,
                    radius = r,
                    style = Stroke(width = r * 0.075f)
                )
            }
        }

        // Small "89" jewel badge in bottom-right
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 1.dp, y = 1.dp)
                .size((size * 0.34f).coerceAtLeast(18.dp))
                .clip(CircleShape)
                .background(ringColor)
                .border(1.5.dp, Color(0xFF091124), CircleShape)
                .padding(1.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "89",
                fontSize = 9.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color(0xFF06101C)
            )
        }
    }
}
