package com.agy.hybrid.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Exact surface, accent, and status tokens mirrored from `web/jetbox.css`
 * and `web/index.html` so native Compose screens match the upstream UI.
 */
object AgyColors {
    val CanvasDark = Color(0xFF101010)        // --sdk-color-canvas
    val BaseDark = Color(0xFF151515)          // --sdk-background-base
    val SurfaceDark = Color(0xFF191919)       // --sdk-color-surface / --sdk-sidebar-bg
    val TertiaryDark = Color(0xFF272727)      // --sdk-background-tertiary
    val TextDark = Color(0xFFCCCCCC)          // --sdk-color-text-base
    val MutedDark = Color(0xFF858585)         // --sdk-color-text-muted
    val BorderDark = Color(0x14FFFFFF)        // rgba(255,255,255,0.08)

    val Primary = Color(0xFF007ACC)           // --sdk-primary
    val Info = Color(0xFF38BDF8)              // --sdk-text-info
    val Success = Color(0xFF4ADE80)           // --sdk-text-success
    val Warning = Color(0xFFFBBF24)           // --sdk-text-warning
    val Error = Color(0xFFF87171)             // --sdk-text-error

    val CanvasLight = Color(0xFFFFFFFF)       // web/index.html html.light
    val SurfaceLight = Color(0xFFF4F6F8)
    val TextLight = Color(0xFF0F172A)
    val MutedLight = Color(0xFF64748B)
    val PrimaryLight = Color(0xFF0284C7)
    val BorderLight = Color(0x1A0F172A)
}

private val AgyDarkColorScheme = darkColorScheme(
    primary = AgyColors.Primary,
    onPrimary = Color.White,
    secondary = AgyColors.TertiaryDark,
    onSecondary = AgyColors.TextDark,
    background = AgyColors.CanvasDark,
    onBackground = AgyColors.TextDark,
    surface = AgyColors.SurfaceDark,
    onSurface = AgyColors.TextDark,
    surfaceVariant = AgyColors.BaseDark,
    onSurfaceVariant = AgyColors.MutedDark,
    outline = AgyColors.BorderDark,
    error = AgyColors.Error,
    onError = Color.Black,
)

private val AgyLightColorScheme = lightColorScheme(
    primary = AgyColors.PrimaryLight,
    onPrimary = Color.White,
    secondary = AgyColors.SurfaceLight,
    onSecondary = AgyColors.TextLight,
    background = AgyColors.CanvasLight,
    onBackground = AgyColors.TextLight,
    surface = AgyColors.SurfaceLight,
    onSurface = AgyColors.TextLight,
    surfaceVariant = AgyColors.SurfaceLight,
    onSurfaceVariant = AgyColors.MutedLight,
    outline = AgyColors.BorderLight,
    error = AgyColors.Error,
    onError = Color.White,
)

@Composable
fun AgyTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) AgyDarkColorScheme else AgyLightColorScheme,
        content = content,
    )
}
