package com.parth.nectaglide.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object NectaColors {
    val BgDark = Color(0xFF070A12)
    val SurfaceDark = Color(0xFF0F1629)
    val SurfaceVariant = Color(0xFF17223B)
    val BorderSubtle = Color(0xFF233254)
    val NeonCyan = Color(0xFF00F0FF)
    val NeonPurple = Color(0xFFA855F7)
    val AlertRed = Color(0xFFFF2E63)
    val WarnAmber = Color(0xFFFFE066)
    val SuccessGreen = Color(0xFF22C55E)
    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)
}

private val NectaDarkScheme = darkColorScheme(
    primary = NectaColors.NeonCyan,
    onPrimary = NectaColors.BgDark,
    secondary = NectaColors.NeonPurple,
    onSecondary = Color.White,
    error = NectaColors.AlertRed,
    onError = Color.White,
    background = NectaColors.BgDark,
    onBackground = NectaColors.TextPrimary,
    surface = NectaColors.SurfaceDark,
    onSurface = NectaColors.TextPrimary,
    surfaceVariant = NectaColors.SurfaceVariant,
    onSurfaceVariant = NectaColors.TextSecondary,
    outline = NectaColors.BorderSubtle
)

@Composable
fun NectaGlideTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NectaDarkScheme,
        content = content
    )
}
