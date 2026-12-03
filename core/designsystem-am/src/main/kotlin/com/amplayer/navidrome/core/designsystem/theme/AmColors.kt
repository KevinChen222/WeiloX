package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Semantic Apple Music color tokens covering Light, standard iOS Dark, and pure OLED Black tiers,
 * plus full-screen Now Playing on-artwork vibrancy tokens (`APPLE_MUSIC_UI_SPEC.md` §1.1).
 */
@Immutable
data class AmColors(
    val isDark: Boolean,
    val isOled: Boolean,
    val brandPrimary: Color,
    val brandText: Color,
    val brandContainer: Color,
    val onBrandPrimary: Color,
    val bgCanvas: Color,
    val bgGroupedPrimary: Color,
    val surfaceCard: Color,
    val surfaceElevated: Color,
    val glassTintBar: Color,
    val glassFallbackBar: Color,
    val glassBorderHighlight: Color,
    val artworkBorder: Color,
    val artworkPlaceholder: Color,
    val labelPrimary: Color,
    val labelSecondary: Color,
    val labelTertiary: Color,
    val labelQuaternary: Color,
    val separatorHairline: Color,
    val destructive: Color,
    val onArtworkPrimary: Color,
    val onArtworkSecondary: Color,
    val onArtworkTrackInactive: Color,
    val onArtworkSurfacePill: Color,
)

val AmLightColors: AmColors = AmColors(
    isDark = false,
    isOled = false,
    brandPrimary = Color(0xFFFA233B),
    brandText = Color(0xFFCC1429),
    brandContainer = Color(0xFFFA233B).copy(alpha = 0.12f),
    onBrandPrimary = Color.White,
    bgCanvas = Color(0xFFFFFFFF),
    bgGroupedPrimary = Color(0xFFF2F2F7),
    surfaceCard = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFF2F2F7),
    glassTintBar = Color(0xFFF9F9FB).copy(alpha = 0.76f),
    glassFallbackBar = Color(0xFFF9F9FB).copy(alpha = 0.92f),
    glassBorderHighlight = Color.Black.copy(alpha = 0.08f),
    artworkBorder = Color.Black.copy(alpha = 0.08f),
    artworkPlaceholder = Color(0xFFE5E5EA),
    labelPrimary = Color(0xFF000000),
    labelSecondary = Color(0xFF3C3C43).copy(alpha = 0.74f),
    labelTertiary = Color(0xFF3C3C43).copy(alpha = 0.30f),
    labelQuaternary = Color(0xFF3C3C43).copy(alpha = 0.18f),
    separatorHairline = Color(0xFF3C3C43).copy(alpha = 0.29f),
    destructive = Color(0xFFD70015),
    onArtworkPrimary = Color.White.copy(alpha = 0.96f),
    onArtworkSecondary = Color.White.copy(alpha = 0.58f),
    onArtworkTrackInactive = Color.White.copy(alpha = 0.22f),
    onArtworkSurfacePill = Color.White.copy(alpha = 0.14f),
)

val AmDarkColors: AmColors = AmColors(
    isDark = true,
    isOled = false,
    brandPrimary = Color(0xFFFB5C74),
    brandText = Color(0xFFFB5C74),
    brandContainer = Color(0xFFFB5C74).copy(alpha = 0.16f),
    onBrandPrimary = Color.White,
    bgCanvas = Color(0xFF000000),
    bgGroupedPrimary = Color(0xFF000000),
    surfaceCard = Color(0xFF1C1C1E),
    surfaceElevated = Color(0xFF2C2C2E),
    glassTintBar = Color(0xFF1E1E20).copy(alpha = 0.72f),
    glassFallbackBar = Color(0xFF1C1C1E).copy(alpha = 0.92f),
    glassBorderHighlight = Color.White.copy(alpha = 0.14f),
    artworkBorder = Color.White.copy(alpha = 0.12f),
    artworkPlaceholder = Color(0xFF2C2C2E),
    labelPrimary = Color(0xFFFFFFFF),
    labelSecondary = Color(0xFFEBEBF5).copy(alpha = 0.60f),
    labelTertiary = Color(0xFFEBEBF5).copy(alpha = 0.30f),
    labelQuaternary = Color(0xFFEBEBF5).copy(alpha = 0.18f),
    separatorHairline = Color(0xFF545458).copy(alpha = 0.60f),
    destructive = Color(0xFFFF453A),
    onArtworkPrimary = Color.White.copy(alpha = 0.96f),
    onArtworkSecondary = Color.White.copy(alpha = 0.58f),
    onArtworkTrackInactive = Color.White.copy(alpha = 0.22f),
    onArtworkSurfacePill = Color.White.copy(alpha = 0.14f),
)

val AmOledBlackColors: AmColors = AmColors(
    isDark = true,
    isOled = true,
    brandPrimary = Color(0xFFFB5C74),
    brandText = Color(0xFFFB5C74),
    brandContainer = Color(0xFFFB5C74).copy(alpha = 0.16f),
    onBrandPrimary = Color.White,
    bgCanvas = Color(0xFF000000),
    bgGroupedPrimary = Color(0xFF000000),
    surfaceCard = Color(0xFF0C0C0E),
    surfaceElevated = Color(0xFF16161A),
    glassTintBar = Color(0xFF08080A).copy(alpha = 0.84f),
    glassFallbackBar = Color(0xFF0A0A0C).copy(alpha = 0.94f),
    glassBorderHighlight = Color.White.copy(alpha = 0.12f),
    artworkBorder = Color.White.copy(alpha = 0.12f),
    artworkPlaceholder = Color(0xFF16161A),
    labelPrimary = Color(0xFFFFFFFF).copy(alpha = 0.96f),
    labelSecondary = Color(0xFFEBEBF5).copy(alpha = 0.58f),
    labelTertiary = Color(0xFFEBEBF5).copy(alpha = 0.28f),
    labelQuaternary = Color(0xFFEBEBF5).copy(alpha = 0.16f),
    separatorHairline = Color(0xFF38383C).copy(alpha = 0.55f),
    destructive = Color(0xFFFF453A),
    onArtworkPrimary = Color.White.copy(alpha = 0.96f),
    onArtworkSecondary = Color.White.copy(alpha = 0.58f),
    onArtworkTrackInactive = Color.White.copy(alpha = 0.22f),
    onArtworkSurfacePill = Color.White.copy(alpha = 0.14f),
)

/**
 * Resolves the active [AmColors] palette from [themeMode] and [systemInDarkTheme].
 */
fun amColorsFor(
    themeMode: AmThemeMode,
    systemInDarkTheme: Boolean,
): AmColors = when (themeMode) {
    AmThemeMode.LIGHT -> AmLightColors
    AmThemeMode.DARK -> AmDarkColors
    AmThemeMode.OLED_BLACK -> AmOledBlackColors
    AmThemeMode.SYSTEM -> if (systemInDarkTheme) AmDarkColors else AmLightColors
}
