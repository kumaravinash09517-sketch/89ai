package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val SponticDarkColorScheme = darkColorScheme(
    primary = SponticCyan,
    onPrimary = ObsidianBg,
    primaryContainer = Color(0xFF0A3333),
    onPrimaryContainer = SponticCyan,
    secondary = SponticIndigo,
    onSecondary = Color.White,
    secondaryContainer = SponticIndigoSoft,
    onSecondaryContainer = Color(0xFFD6D4FF),
    tertiary = StatusAmber,
    onTertiary = ObsidianBg,
    background = ObsidianBg,
    onBackground = TextPrimaryDark,
    surface = MidnightSurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = ElevatedSlate,
    onSurfaceVariant = TextSecondaryDark,
    outline = BorderSlate,
    error = StatusCoral,
    onError = Color.White,
    errorContainer = StatusCoralBg,
    onErrorContainer = StatusCoral
)

private val SponticLightColorScheme = lightColorScheme(
    primary = SponticTealLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD0F4EE),
    onPrimaryContainer = Color(0xFF003830),
    secondary = SponticIndigoLight,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE5E4FF),
    onSecondaryContainer = Color(0xFF1F1A70),
    tertiary = Color(0xFFB45309),
    onTertiary = Color.White,
    background = CloudBg,
    onBackground = InkPrimary,
    surface = CrispSurface,
    onSurface = InkPrimary,
    surfaceVariant = CrispSurfaceVariant,
    onSurfaceVariant = InkSecondary,
    outline = Color(0xFFCBD5E1),
    error = Color(0xFFDC2626),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF991B1B)
)

val Assistant89Shapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun Assistant89Theme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) SponticDarkColorScheme else SponticLightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Assistant89Typography,
        shapes = Assistant89Shapes,
        content = content
    )
}
