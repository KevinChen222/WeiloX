package com.amplayer.navidrome.core.designsystem.mochi

import android.os.Build
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.amColorsFor
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassTuning
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import ui.feice.mochi.effect.glass.LocalMochiGlassTuning
import ui.feice.mochi.effect.glass.MochiGlassTuning
import ui.feice.mochi.ios.IosPalette
import ui.feice.mochi.ios.LocalIosPalette
import ui.feice.mochi.ios.iosColorScheme
import ui.feice.mochi.ios.iosControlPalette
import ui.feice.mochi.ios.iosMaterials
import ui.feice.mochi.theme.LocalMochiControlPalette
import ui.feice.mochi.theme.MochiColorScheme
import ui.feice.mochi.theme.MochiControlPalette
import ui.feice.mochi.theme.MochiGraphics
import ui.feice.mochi.theme.MochiGraphicsLevel
import ui.feice.mochi.theme.MochiMotionScheme
import ui.feice.mochi.theme.MochiTextStyles
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.theme.defaultMotionScheme
import ui.feice.mochi.theme.defaultTextStyles

/**
 * Elevated card surface color for [AmThemeMode.OLED_BLACK], providing crisp separation over the
 * pure `#000000` OLED canvas while remaining deeper than standard iOS Dark (`#1C1C1E`).
 */
val WeiloOledCardElevatedColor: Color = Color(0xFF121214)

private val WeiloOledHighestSurfaceColor: Color = Color(0xFF1E1E22)
private const val ANDROID_12_API: Int = 31
private const val ANDROID_13_API: Int = 33

/**
 * Resolved Mochi rendering tier derived from Android API level and WeiloX's [LiquidGlassTier].
 *
 * - API 33+ (live glass enabled): [MochiGraphicsLevel.High], optical glass + blur enabled.
 * - API 31–32 (no AGSL RuntimeShader): [MochiGraphicsLevel.Mid], static glass + RenderEffect blur.
 * - API 29–30 or explicit [LiquidGlassTier.FEATHER_STATIC]: [MochiGraphicsLevel.Mid], static fallback.
 */
@Immutable
data class WeiloMochiGraphicsTier(
    val level: MochiGraphicsLevel,
    val enableGlass: Boolean,
    val enableBlur: Boolean,
)

/**
 * Pure decision function mapping Android [sdkInt] and WeiloX's [glassTier] into Mochi's
 * graphics degradation tier so API 29–32 devices never execute unsupported shaders.
 */
fun resolveWeiloMochiGraphicsTier(
    sdkInt: Int,
    glassTier: LiquidGlassTier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
): WeiloMochiGraphicsTier {
    if (glassTier == LiquidGlassTier.FEATHER_STATIC || sdkInt < ANDROID_12_API) {
        return WeiloMochiGraphicsTier(
            level = MochiGraphicsLevel.Mid,
            enableGlass = false,
            enableBlur = false,
        )
    }
    if (sdkInt < ANDROID_13_API) {
        return WeiloMochiGraphicsTier(
            level = MochiGraphicsLevel.Mid,
            enableGlass = false,
            enableBlur = true,
        )
    }
    return WeiloMochiGraphicsTier(
        level = MochiGraphicsLevel.High,
        enableGlass = true,
        enableBlur = true,
    )
}

/**
 * Builds an iOS 26 [IosPalette] bridged with WeiloX brand red accents (`brandPrimary` / `brandText`)
 * and pure `#000000` OLED canvas + elevated `#121214` card separation when [amColors.isOled] is set.
 */
fun buildWeiloIosPalette(
    amColors: AmColors,
    highContrast: Boolean = false,
): IosPalette {
    val base = IosPalette.of(isDark = amColors.isDark, highContrast = highContrast)
    return if (amColors.isOled) {
        base.copy(
            tint = amColors.brandPrimary,
            link = amColors.brandText,
            red = amColors.destructive,
            separator = amColors.separatorHairline,
            background = Color.Black,
            secondaryBackground = WeiloOledCardElevatedColor,
            tertiaryBackground = amColors.surfaceElevated,
            groupedBackground = Color.Black,
            secondaryGroupedBackground = WeiloOledCardElevatedColor,
            tertiaryGroupedBackground = amColors.surfaceElevated,
        )
    } else {
        base.copy(
            tint = amColors.brandPrimary,
            link = amColors.brandText,
            red = amColors.destructive,
        )
    }
}

/**
 * Maps WeiloX's 4-state [AmThemeMode] (`SYSTEM`, `LIGHT`, `DARK`, `OLED_BLACK`) and system dark
 * flag into a Mochi [MochiColorScheme] using [IosPalette] neutral ramps + WeiloX brand red.
 */
fun buildWeiloMochiColorScheme(
    themeMode: AmThemeMode,
    systemInDarkTheme: Boolean,
    highContrast: Boolean = false,
): MochiColorScheme = buildWeiloMochiColorScheme(
    amColors = amColorsFor(themeMode = themeMode, systemInDarkTheme = systemInDarkTheme),
    highContrast = highContrast,
)

/**
 * Maps resolved [AmColors] into a Mochi [MochiColorScheme]:
 * - Replaces default iOS blue `primary` with WeiloX brand red (`#FA233B` Light / `#FB5C74` Dark).
 * - Preserves `OLED_BLACK` pure `#000000` background/surface/grouped canvas with distinct
 *   `#121214` (`surfaceContainer`) and `#16161A` (`surfaceContainerHigh`) card elevation.
 */
fun buildWeiloMochiColorScheme(
    amColors: AmColors,
    highContrast: Boolean = false,
): MochiColorScheme {
    val base = iosColorScheme(isDark = amColors.isDark, highContrast = highContrast)
    val inverseBrand = if (amColors.isDark) AmLightColors.brandPrimary else AmDarkColors.brandPrimary
    val branded = base.copy(
        primary = amColors.brandPrimary,
        onPrimary = amColors.onBrandPrimary,
        inversePrimary = inverseBrand,
        error = amColors.destructive,
        onError = amColors.onBrandPrimary,
        onErrorContainer = amColors.destructive,
    )
    if (!amColors.isOled) return branded
    return branded.copy(
        background = Color.Black,
        surface = Color.Black,
        surfaceDim = Color.Black,
        surfaceVariant = WeiloOledCardElevatedColor,
        surfaceBright = WeiloOledHighestSurfaceColor,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = amColors.surfaceCard,
        surfaceContainer = WeiloOledCardElevatedColor,
        surfaceContainerHigh = amColors.surfaceElevated,
        surfaceContainerHighest = WeiloOledHighestSurfaceColor,
        outlineVariant = amColors.separatorHairline,
    )
}

/**
 * Builds [MochiControlPalette] preserving iOS 26 system green switch tracks and OLED-tuned dividers.
 */
fun buildWeiloMochiControlPalette(
    amColors: AmColors,
    highContrast: Boolean = false,
): MochiControlPalette {
    val base = iosControlPalette(isDark = amColors.isDark, highContrast = highContrast)
    return if (amColors.isOled) {
        base.copy(listDivider = amColors.separatorHairline)
    } else {
        base
    }
}

/**
 * Bridges WeiloX's [LocalAmCustomFontFamily] onto all Mochi text scale entries without allocating
 * when the system default font is active.
 */
fun buildWeiloMochiTextStyles(customFontFamily: FontFamily?): MochiTextStyles {
    val base = defaultTextStyles()
    if (customFontFamily == null) return base
    return base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = customFontFamily),
        displayMedium = base.displayMedium.copy(fontFamily = customFontFamily),
        displaySmall = base.displaySmall.copy(fontFamily = customFontFamily),
        headlineLarge = base.headlineLarge.copy(fontFamily = customFontFamily),
        headlineMedium = base.headlineMedium.copy(fontFamily = customFontFamily),
        headlineSmall = base.headlineSmall.copy(fontFamily = customFontFamily),
        titleLarge = base.titleLarge.copy(fontFamily = customFontFamily),
        titleMedium = base.titleMedium.copy(fontFamily = customFontFamily),
        titleSmall = base.titleSmall.copy(fontFamily = customFontFamily),
        bodyLarge = base.bodyLarge.copy(fontFamily = customFontFamily),
        bodyMedium = base.bodyMedium.copy(fontFamily = customFontFamily),
        bodySmall = base.bodySmall.copy(fontFamily = customFontFamily),
        labelLarge = base.labelLarge.copy(fontFamily = customFontFamily),
        labelMedium = base.labelMedium.copy(fontFamily = customFontFamily),
        labelSmall = base.labelSmall.copy(fontFamily = customFontFamily),
        largeTitle = base.largeTitle.copy(fontFamily = customFontFamily),
        navTitle = base.navTitle.copy(fontFamily = customFontFamily),
        body = base.body.copy(fontFamily = customFontFamily),
        subhead = base.subhead.copy(fontFamily = customFontFamily),
        footnote = base.footnote.copy(fontFamily = customFontFamily),
    )
}

/**
 * Scales Mochi's motion scheme stiffness quadratically (`k' = k * f^2`) via [JellyTimeScale] so
 * Debug Motion Lab slow-motion multipliers apply consistently across Mochi controls.
 */
fun buildWeiloMochiMotionScheme(timeScale: Float): MochiMotionScheme {
    val safeScale = JellyTimeScale.clampTimeScale(timeScale)
    if (safeScale == JellyTimeScale.DEFAULT_TIME_SCALE) return defaultMotionScheme()
    val base = defaultMotionScheme()
    return base.copy(
        fastSpatial = spring(
            dampingRatio = 0.6f,
            stiffness = JellyTimeScale.effectiveSpringStiffness(800f, safeScale),
        ),
        defaultSpatial = spring(
            dampingRatio = 0.8f,
            stiffness = JellyTimeScale.effectiveSpringStiffness(380f, safeScale),
        ),
        slowSpatial = spring(
            dampingRatio = 0.8f,
            stiffness = JellyTimeScale.effectiveSpringStiffness(200f, safeScale),
        ),
        fastEffects = spring(
            dampingRatio = 1f,
            stiffness = JellyTimeScale.effectiveSpringStiffness(3800f, safeScale),
        ),
        defaultEffects = spring(
            dampingRatio = 1f,
            stiffness = JellyTimeScale.effectiveSpringStiffness(1600f, safeScale),
        ),
        slowEffects = spring(
            dampingRatio = 1f,
            stiffness = JellyTimeScale.effectiveSpringStiffness(800f, safeScale),
        ),
    )
}

/**
 * Bridges WeiloX's [LiquidGlassTuning] onto Mochi's clean-room Apache-2.0 [MochiGlassTuning].
 *
 * Explicitly keeps `allowAdaptiveLumaSampling = false` so WeiloX's event-driven zero-scroll-polling
 * `BackdropLuminanceSampler` remains the single polarity pipeline (no 250ms polling loops).
 */
fun buildWeiloMochiGlassTuning(liquidTuning: LiquidGlassTuning): MochiGlassTuning {
    val surfaceOptics = liquidTuning.optics.surfaceDefault
    val menuOptics = liquidTuning.optics.contextMenuPanel
    val press = liquidTuning.pressHighlight
    return MochiGlassTuning.Default.copy(
        regularBlurRadius = surfaceOptics.blurRadius,
        thickBlurRadius = menuOptics.blurRadius.coerceAtLeast(surfaceOptics.blurRadius),
        frostedBlurRadius = (surfaceOptics.blurRadius * 2f).coerceAtLeast(8.dp),
        refractionHeight = surfaceOptics.refractionHeight,
        refractionAmount = surfaceOptics.refractionAmount,
        depthEffect = surfaceOptics.depthEffect,
        chromaticAberration = surfaceOptics.chromaticAberration,
        vibrancy = surfaceOptics.vibrancy,
        highlightColorAlphaLight = press.backdropHighlightColorAlphaLight,
        highlightColorAlphaDark = press.backdropHighlightColorAlphaDark,
        pressHighlightScale = press.masterBrightnessScale.coerceIn(0f, 1f),
        allowAdaptiveLumaSampling = false,
    )
}

/**
 * Non-breaking theme bridge hosted inside `AppleMusicTheme` that makes Mochi iOS 26 theme locals,
 * brand-red [IosPalette], `OLED_BLACK` surfaces, custom font propagation, [LocalJellyTimeScale]
 * slow-motion springs, API 29–32 safe degradation, and [LocalMochiGlassTuning] live across the
 * entire Compose tree while leaving WeiloX's decoupled system bar management untouched.
 */
@Composable
fun WeiloMochiThemeBridge(
    amColors: AmColors = AmTheme.colors,
    customFontFamily: FontFamily? = AmTheme.customFontFamily,
    motionTimeScale: Float = LocalJellyTimeScale.current,
    highContrast: Boolean = false,
    content: @Composable () -> Unit,
) {
    val liquidTuning = LocalLiquidGlassTuning.current
    val glassTier = LocalLiquidGlassTier.current

    val graphicsTier = remember(glassTier) {
        resolveWeiloMochiGraphicsTier(
            sdkInt = Build.VERSION.SDK_INT,
            glassTier = glassTier,
        )
    }
    SideEffect {
        if (MochiGraphics.level != graphicsTier.level) {
            MochiGraphics.level = graphicsTier.level
        }
    }

    val iosPalette = remember(amColors, highContrast) {
        buildWeiloIosPalette(amColors = amColors, highContrast = highContrast)
    }
    val controlPalette = remember(amColors, highContrast) {
        buildWeiloMochiControlPalette(amColors = amColors, highContrast = highContrast)
    }
    val colorScheme = remember(amColors, highContrast) {
        buildWeiloMochiColorScheme(amColors = amColors, highContrast = highContrast)
    }
    val textStyles = remember(customFontFamily) {
        buildWeiloMochiTextStyles(customFontFamily = customFontFamily)
    }
    val motionScheme = remember(motionTimeScale) {
        buildWeiloMochiMotionScheme(timeScale = motionTimeScale)
    }
    val glassTuning = remember(liquidTuning) {
        buildWeiloMochiGlassTuning(liquidTuning = liquidTuning)
    }
    val materials = remember(graphicsTier) {
        iosMaterials(
            glass = graphicsTier.enableGlass,
            blur = graphicsTier.enableBlur,
        )
    }

    CompositionLocalProvider(
        LocalMochiControlPalette provides controlPalette,
        LocalIosPalette provides iosPalette,
        LocalMochiGlassTuning provides glassTuning,
    ) {
        MochiTheme(
            colors = colorScheme,
            textStyles = textStyles,
            motionScheme = motionScheme,
            // WeiloX manages status/navigation bar polarity via MainActivity + AdaptiveAppShellSystemBarEffect.
            systemBarAppearance = false,
            materials = materials,
            content = content,
        )
    }
}
