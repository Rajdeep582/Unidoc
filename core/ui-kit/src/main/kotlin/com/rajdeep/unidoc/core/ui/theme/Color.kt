package com.rajdeep.unidoc.core.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Raw brand palette: "scan light" — cobalt blue into a cyan scan beam, on cool clean whites and a
 * deep navy for dark mode. Prefer [MaterialTheme.colorScheme] or [UnidocTheme.colors] in UI code.
 */
object BrandPalette {
    val Cobalt900 = Color(0xFF0A1A5C)
    val Cobalt800 = Color(0xFF13298A)
    val Cobalt700 = Color(0xFF1D3BC0)
    val Cobalt600 = Color(0xFF2952E3)
    val Cobalt500 = Color(0xFF3D6BFF)
    val Cobalt400 = Color(0xFF6E92FF)
    val Cobalt300 = Color(0xFFA3BAFF)
    val Cobalt200 = Color(0xFFCAD7FF)
    val Cobalt100 = Color(0xFFE1E8FF)
    val Cobalt50 = Color(0xFFF1F4FF)
    val Cyan = Color(0xFF14C4F0)
    val CyanBright = Color(0xFF5FE3FF)
    val Violet = Color(0xFF6B4EFF)
    val Navy = Color(0xFF080C16)
    val Frost = Color(0xFFF6F8FD)
}

internal val LightColors = lightColorScheme(
    primary = BrandPalette.Cobalt600,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = BrandPalette.Cobalt100,
    onPrimaryContainer = BrandPalette.Cobalt900,
    inversePrimary = BrandPalette.Cobalt300,
    secondary = Color(0xFF0089B0),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCFF2FC),
    onSecondaryContainer = Color(0xFF00303D),
    tertiary = BrandPalette.Violet,
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE7E1FF),
    onTertiaryContainer = Color(0xFF22106B),
    background = BrandPalette.Frost,
    onBackground = Color(0xFF111726),
    surface = BrandPalette.Frost,
    onSurface = Color(0xFF111726),
    surfaceVariant = Color(0xFFE2E7F2),
    onSurfaceVariant = Color(0xFF4A5468),
    surfaceTint = BrandPalette.Cobalt600,
    inverseSurface = Color(0xFF1C2232),
    inverseOnSurface = Color(0xFFEEF2FA),
    error = Color(0xFFC7364A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFBDDE1),
    onErrorContainer = Color(0xFF4D0812),
    outline = Color(0xFF7A8499),
    outlineVariant = Color(0xFFD3D9E6),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFD8DEEA),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F4FB),
    surfaceContainer = Color(0xFFEBEFF8),
    surfaceContainerHigh = Color(0xFFE5EAF5),
    surfaceContainerHighest = Color(0xFFDFE5F2)
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFF8EA8FF),
    onPrimary = Color(0xFF0A1A5C),
    primaryContainer = Color(0xFF1F379E),
    onPrimaryContainer = BrandPalette.Cobalt100,
    inversePrimary = BrandPalette.Cobalt600,
    secondary = Color(0xFF6ADCF7),
    onSecondary = Color(0xFF00313D),
    secondaryContainer = Color(0xFF004A5C),
    onSecondaryContainer = Color(0xFFCFF2FC),
    tertiary = Color(0xFFBBA9FF),
    onTertiary = Color(0xFF22106B),
    tertiaryContainer = Color(0xFF3B2A99),
    onTertiaryContainer = Color(0xFFE7E1FF),
    background = BrandPalette.Navy,
    onBackground = Color(0xFFE2E7F4),
    surface = BrandPalette.Navy,
    onSurface = Color(0xFFE2E7F4),
    surfaceVariant = Color(0xFF232A3B),
    onSurfaceVariant = Color(0xFFA9B2C6),
    surfaceTint = Color(0xFF8EA8FF),
    inverseSurface = Color(0xFFE2E7F4),
    inverseOnSurface = Color(0xFF161B27),
    error = Color(0xFFFF8E9C),
    onError = Color(0xFF4D0812),
    errorContainer = Color(0xFF7A1B2A),
    onErrorContainer = Color(0xFFFBDDE1),
    outline = Color(0xFF6E788E),
    outlineVariant = Color(0xFF283044),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF2A3245),
    surfaceDim = BrandPalette.Navy,
    surfaceContainerLowest = Color(0xFF05080F),
    surfaceContainerLow = Color(0xFF0F1420),
    surfaceContainer = Color(0xFF141A27),
    surfaceContainerHigh = Color(0xFF1A2130),
    surfaceContainerHighest = Color(0xFF21293A)
)
