package com.rajdeep.unidoc.core.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * Brand colors that stay constant even when Material You dynamic color is enabled,
 * so the Unidoc cobalt-to-cyan "scan light" identity never changes.
 */
@Immutable
data class UnidocColors(
    val gradientStart: Color,
    val gradientMid: Color,
    val gradientEnd: Color,
    val onGradient: Color,
    val glow: Color,
    val success: Color,
    val warning: Color,
    val isDark: Boolean
) {
    val brandColors: List<Color> get() = listOf(gradientStart, gradientMid, gradientEnd)

    /** Diagonal brand gradient for CTAs, indicators and the logo. */
    val brandBrush: Brush get() = Brush.linearGradient(brandColors)

    /** Horizontal variant used on pills and progress bars. */
    val brandHorizontalBrush: Brush get() = Brush.horizontalGradient(brandColors)
}

internal val LightUnidocColors = UnidocColors(
    gradientStart = BrandPalette.Cobalt700,
    gradientMid = BrandPalette.Cobalt500,
    gradientEnd = BrandPalette.Cyan,
    onGradient = Color.White,
    glow = BrandPalette.Cobalt500.copy(alpha = 0.12f),
    success = Color(0xFF16A06A),
    warning = Color(0xFFD08A10),
    isDark = false
)

internal val DarkUnidocColors = UnidocColors(
    gradientStart = BrandPalette.Cobalt600,
    gradientMid = BrandPalette.Cobalt500,
    gradientEnd = BrandPalette.CyanBright,
    onGradient = Color.White,
    glow = BrandPalette.Cobalt400.copy(alpha = 0.22f),
    success = Color(0xFF4ADE9A),
    warning = Color(0xFFF5C451),
    isDark = true
)

val LocalUnidocColors = staticCompositionLocalOf { LightUnidocColors }
