package com.anotir.stemlab.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Accent = Color(0xFF8B5CF6)
val AccentSoft = Color(0xFFB794FF)
val Background = Color(0xFF0E0E14)
val SurfaceColor = Color(0xFF17171F)
val SurfaceHigh = Color(0xFF22222D)

private val Colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF2E1F5E),
    onPrimaryContainer = AccentSoft,
    secondary = Color(0xFF3DDC97),
    background = Background,
    onBackground = Color(0xFFEDEDF4),
    surface = SurfaceColor,
    onSurface = Color(0xFFEDEDF4),
    surfaceVariant = SurfaceHigh,
    onSurfaceVariant = Color(0xFFA0A0B2),
    surfaceContainer = SurfaceColor,
    surfaceContainerHigh = SurfaceHigh,
    error = Color(0xFFFF6B6B),
)

private val AppTypography = Typography(
    headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontSize = 14.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun StemLabTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, typography = AppTypography, content = content)
}
