package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import com.amplayer.navidrome.core.designsystem.components.AmHaptics
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiThemeBridge
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment

val LocalAmColors: ProvidableCompositionLocal<AmColors> = staticCompositionLocalOf { AmLightColors }
val LocalAmTypography: ProvidableCompositionLocal<AmTypography> = staticCompositionLocalOf { DefaultAmTypography }
val LocalAmShapes: ProvidableCompositionLocal<AmShapeTokens> = staticCompositionLocalOf { DefaultAmShapes }
val LocalAmSpacing: ProvidableCompositionLocal<AmSpacing> = staticCompositionLocalOf { DefaultAmSpacing }
val LocalAmThemeMode: ProvidableCompositionLocal<AmThemeMode> = staticCompositionLocalOf { AmThemeMode.SYSTEM }
val LocalAmCustomFontFamily: ProvidableCompositionLocal<FontFamily?> = staticCompositionLocalOf { null }

/**
 * Primary entry point to read Apple Music design tokens in Compose.
 */
object AmTheme {
    val colors: AmColors
        @Composable
        @ReadOnlyComposable
        get() = LocalAmColors.current

    val typography: AmTypography
        @Composable
        @ReadOnlyComposable
        get() = LocalAmTypography.current

    val shapes: AmShapeTokens
        @Composable
        @ReadOnlyComposable
        get() = LocalAmShapes.current

    val spacing: AmSpacing
        @Composable
        @ReadOnlyComposable
        get() = LocalAmSpacing.current

    val themeMode: AmThemeMode
        @Composable
        @ReadOnlyComposable
        get() = LocalAmThemeMode.current

    val customFontFamily: FontFamily?
        @Composable
        @ReadOnlyComposable
        get() = LocalAmCustomFontFamily.current
}

/**
 * Root theme provider supplying Apple Music colors (Light / standard iOS Dark / OLED Black),
 * 11-step typography, G2 continuous shapes, and spacing tokens while bridging Material 3 locals
 * so third-party or shared Material 3 primitives never fall back to purple defaults.
 */
@Composable
fun AppleMusicTheme(
    themeMode: AmThemeMode = AmThemeMode.SYSTEM,
    customFontFamily: FontFamily? = null,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val colors = amColorsFor(themeMode = themeMode, systemInDarkTheme = systemDark)
    val typography = remember(customFontFamily) {
        if (customFontFamily != null) {
            createAmTypography(customFontFamily)
        } else {
            DefaultAmTypography
        }
    }
    val shapes = DefaultAmShapes
    val spacing = DefaultAmSpacing

    val m3ColorScheme = remember(colors) { colors.toMaterial3ColorScheme() }
    val m3Typography = remember(typography) { typography.toMaterial3Typography() }
    val view = LocalView.current
    val motionTimeScale = LocalAmMotionConfig.current.slowMotionFactor
    val liquidGlassEnv = remember(colors, view, motionTimeScale) {
        LiquidGlassEnvironment(
            isDark = colors.isDark,
            isOled = colors.isOled,
            defaultSurfaceTint = colors.glassTintBar,
            defaultBorderHighlight = colors.glassBorderHighlight,
            defaultBrandAccent = colors.brandPrimary,
            defaultOnArtworkPillTint = colors.onArtworkSurfacePill,
            motionTimeScale = motionTimeScale,
            onConfirmHaptic = { AmHaptics.confirm(view) },
        )
    }

    CompositionLocalProvider(
        LocalAmColors provides colors,
        LocalAmTypography provides typography,
        LocalAmShapes provides shapes,
        LocalAmSpacing provides spacing,
        LocalAmThemeMode provides themeMode,
        LocalAmCustomFontFamily provides customFontFamily,
        LocalJellyTimeScale provides motionTimeScale,
        LocalLiquidGlassEnvironment provides liquidGlassEnv,
    ) {
        WeiloMochiThemeBridge(
            amColors = colors,
            amTypography = typography,
            customFontFamily = customFontFamily,
            motionTimeScale = motionTimeScale,
        ) {
            MaterialTheme(
                colorScheme = m3ColorScheme,
                typography = m3Typography,
                content = content,
            )
        }
    }
}

private fun AmColors.toMaterial3ColorScheme(): ColorScheme = if (isDark) {
    darkColorScheme(
        primary = brandPrimary,
        onPrimary = onBrandPrimary,
        primaryContainer = brandContainer,
        onPrimaryContainer = brandPrimary,
        secondary = brandPrimary,
        onSecondary = onBrandPrimary,
        background = bgCanvas,
        onBackground = labelPrimary,
        surface = surfaceCard,
        onSurface = labelPrimary,
        surfaceVariant = surfaceElevated,
        onSurfaceVariant = labelSecondary,
        surfaceContainerLowest = bgCanvas,
        surfaceContainerLow = surfaceCard,
        surfaceContainer = surfaceCard,
        surfaceContainerHigh = surfaceElevated,
        surfaceContainerHighest = surfaceElevated,
        outline = labelTertiary,
        outlineVariant = separatorHairline,
        error = destructive,
        onError = onBrandPrimary,
    )
} else {
    lightColorScheme(
        primary = brandPrimary,
        onPrimary = onBrandPrimary,
        primaryContainer = brandContainer,
        onPrimaryContainer = brandPrimary,
        secondary = brandPrimary,
        onSecondary = onBrandPrimary,
        background = bgCanvas,
        onBackground = labelPrimary,
        surface = surfaceCard,
        onSurface = labelPrimary,
        surfaceVariant = surfaceElevated,
        onSurfaceVariant = labelSecondary,
        surfaceContainerLowest = bgCanvas,
        surfaceContainerLow = bgGroupedPrimary,
        surfaceContainer = surfaceCard,
        surfaceContainerHigh = surfaceElevated,
        surfaceContainerHighest = surfaceElevated,
        outline = labelTertiary,
        outlineVariant = separatorHairline,
        error = destructive,
        onError = onBrandPrimary,
    )
}

internal fun AmTypography.toMaterial3Typography(): Typography {
    val defaultM3 = Typography()
    val activeFamily = largeTitle.fontFamily
    return Typography(
        displayLarge = defaultM3.displayLarge.copy(fontFamily = activeFamily),
        displayMedium = defaultM3.displayMedium.copy(fontFamily = activeFamily),
        displaySmall = largeTitle,
        headlineLarge = title1,
        headlineMedium = title2,
        headlineSmall = title3,
        titleLarge = title2,
        titleMedium = headline,
        titleSmall = navInlineTitle,
        bodyLarge = body,
        bodyMedium = subhead,
        bodySmall = caption1,
        labelLarge = headline,
        labelMedium = caption1,
        labelSmall = badgeMicro,
    )
}
