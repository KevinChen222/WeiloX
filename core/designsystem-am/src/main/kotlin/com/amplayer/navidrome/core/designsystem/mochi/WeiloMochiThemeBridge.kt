package com.amplayer.navidrome.core.designsystem.mochi

import android.os.Build
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmOledBlackColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AmTypography
import com.amplayer.navidrome.core.designsystem.theme.amColorsFor
import com.amplayer.navidrome.core.designsystem.theme.createAmTypography
import com.amplayer.navidrome.core.designsystem.theme.toMochiTextStyles
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.asRawBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.backdropEpoch
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassTuning
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.amplayer.navidrome.core.liquidglass.tuning.MAX_EFFECTIVE_GLASS_BLUR_DP
import ui.feice.mochi.effect.content.MochiThemeRevealHost
import ui.feice.mochi.effect.content.MochiThemeRevealState
import ui.feice.mochi.effect.content.rememberMochiThemeRevealState
import ui.feice.mochi.effect.glass.LocalMochiGlassTuning
import ui.feice.mochi.effect.glass.MochiGlassTuning
import ui.feice.mochi.effect.glass.ProvideMochiExternalBackdrop
import ui.feice.mochi.effect.glass.mochiBackdropFromRaw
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
import ui.feice.mochi.theme.animateMochiColorScheme
import ui.feice.mochi.theme.defaultMotionScheme

/**
 * Primary grouped card surface color for [AmThemeMode.OLED_BLACK] (`#0C0C0E`), preserving true
 * OLED depth over pure `#000000` canvas without flattening to standard Dark (`#1C1C1E`).
 */
val WeiloOledCardSurfaceColor: Color = AmOledBlackColors.surfaceCard

/**
 * Elevated / popover / sheet surface color for [AmThemeMode.OLED_BLACK] (`#16161A`), keeping
 * modal layers subtly discernible over `#000000` canvas and `#0C0C0E` cards.
 */
val WeiloOledCardElevatedColor: Color = AmOledBlackColors.surfaceElevated

private val WeiloOledSeparatorColor: Color = Color(0x2EFFFFFF)
private val WeiloOledFillColor: Color = Color(0x3D787880)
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
 * Builds an iOS 26 [IosPalette] bridged with WeiloX brand red accents (`#FA233B` Light / `#FB5C74`
 * Dark & OLED, `#CC1429` AA link/brandText on Light), iOS 26 system green switch track (`#34C759` /
 * `#30D158`), destructive red (`#D70015` / `#FF4245`), and pure `#000000` OLED canvas with `#0C0C0E`
 * card depth and `#16161A` elevated layers when [amColors.isOled] is set.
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
            separator = WeiloOledSeparatorColor,
            fill = WeiloOledFillColor,
            background = Color.Black,
            secondaryBackground = WeiloOledCardSurfaceColor,
            tertiaryBackground = WeiloOledCardElevatedColor,
            groupedBackground = Color.Black,
            secondaryGroupedBackground = WeiloOledCardSurfaceColor,
            tertiaryGroupedBackground = WeiloOledCardElevatedColor,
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
 * - Replaces default iOS blue `primary` with WeiloX brand red (`#FA233B` Light / `#FB5C74` Dark & OLED).
 * - Maps destructive/error accents to `#D70015` (Light) / `#FF4245` (Dark & OLED).
 * - Preserves `OLED_BLACK` pure `#000000` canvas/grouped background with `#0C0C0E` (`surfaceContainer` /
 *   `surfaceContainerLow`) card depth and `#16161A` (`surfaceContainerHigh`) elevated popovers/sheets.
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
        surfaceVariant = WeiloOledCardSurfaceColor,
        surfaceBright = WeiloOledCardElevatedColor,
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = WeiloOledCardSurfaceColor,
        surfaceContainer = WeiloOledCardSurfaceColor,
        surfaceContainerHigh = WeiloOledCardElevatedColor,
        surfaceContainerHighest = WeiloOledHighestSurfaceColor,
        outlineVariant = WeiloOledSeparatorColor,
    )
}

/**
 * Builds [MochiControlPalette] preserving iOS 26 system green switch tracks (`#34C759` Light /
 * `#30D158` Dark & OLED) and OLED-tuned translucent dividers (`#2EFFFFFF`) and fills (`#3D787880`).
 */
fun buildWeiloMochiControlPalette(
    amColors: AmColors,
    highContrast: Boolean = false,
): MochiControlPalette {
    val base = iosControlPalette(isDark = amColors.isDark, highContrast = highContrast)
    return if (amColors.isOled) {
        base.copy(
            fill = WeiloOledFillColor,
            listDivider = WeiloOledSeparatorColor,
        )
    } else {
        base
    }
}

/**
 * Bridges WeiloX's [LocalAmCustomFontFamily] onto all 20 Mochi text scale entries via
 * [AmTypography.toMochiTextStyles], without allocating when the system default font is active.
 */
fun buildWeiloMochiTextStyles(customFontFamily: FontFamily?): MochiTextStyles =
    createAmTypography(customFontFamily ?: FontFamily.Default).toMochiTextStyles()

/**
 * Scales Mochi's motion scheme stiffness quadratically (`k' = max(k * f^2, 0.5f)`) via
 * [JellyTimeScale] so Debug Motion Lab slow-motion multipliers apply consistently across Mochi controls.
 */
fun buildWeiloMochiMotionScheme(timeScale: Float): MochiMotionScheme {
    val safeScale = JellyTimeScale.clampTimeScale(timeScale)
    if (safeScale == JellyTimeScale.DEFAULT_TIME_SCALE) return defaultMotionScheme()
    val base = defaultMotionScheme()
    return base.copy(
        fastSpatial = spring(
            dampingRatio = 0.6f,
            stiffness = JellyTimeScale.scaleStiffness(800f, safeScale),
        ),
        defaultSpatial = spring(
            dampingRatio = 0.8f,
            stiffness = JellyTimeScale.scaleStiffness(380f, safeScale),
        ),
        slowSpatial = spring(
            dampingRatio = 0.8f,
            stiffness = JellyTimeScale.scaleStiffness(200f, safeScale),
        ),
        fastEffects = spring(
            dampingRatio = 1f,
            stiffness = JellyTimeScale.scaleStiffness(3800f, safeScale),
        ),
        defaultEffects = spring(
            dampingRatio = 1f,
            stiffness = JellyTimeScale.scaleStiffness(1600f, safeScale),
        ),
        slowEffects = spring(
            dampingRatio = 1f,
            stiffness = JellyTimeScale.scaleStiffness(800f, safeScale),
        ),
    )
}

/**
 * Bridges WeiloX's [LiquidGlassTuning] onto Mochi's clean-room Apache-2.0 [MochiGlassTuning].
 *
 * Passes Glasmio Regular/Thick/Frosted blur and refraction straight through from
 * [LiquidGlassTuning.optics] (no artificial floors), drives Clear vs Tinted veil alphas from
 * `isTinted`, sources the Glasmio face-matrix transfer (`Light`/`Dark Regular`/`Dark Thick`, plus
 * deeper `OLED_BLACK` black point/roll-off) from [LiquidGlassFaceRecipe], and keeps the `Y +8.dp`
 * elevation shadow while explicitly setting `allowAdaptiveLumaSampling = false` so WeiloX's
 * event-driven zero-scroll-polling `BackdropLuminanceSampler` remains the single polarity pipeline.
 */
fun buildWeiloMochiGlassTuning(
    liquidTuning: LiquidGlassTuning,
    isOled: Boolean = false,
    isTinted: Boolean = false,
): MochiGlassTuning {
    val surfaceOptics = liquidTuning.optics.surfaceDefault
    val menuOptics = liquidTuning.optics.contextMenuPanel
    val press = liquidTuning.pressHighlight
    val lightFace = if (isTinted) LiquidGlassFaceRecipe.LightRegularTinted else LiquidGlassFaceRecipe.LightRegular
    val darkRegularFace = LiquidGlassFaceRecipe.resolve(
        isDark = true,
        isOled = isOled,
        isLarge = false,
        isTinted = isTinted,
    )
    val darkThickFace = LiquidGlassFaceRecipe.resolve(
        isDark = true,
        isOled = isOled,
        isLarge = true,
        isTinted = isTinted,
    )
    return MochiGlassTuning.Default.copy(
        regularBlurRadius = surfaceOptics.blurRadius,
        thickBlurRadius = menuOptics.blurRadius,
        frostedBlurRadius = (surfaceOptics.blurRadius * 1.8f).coerceAtMost(MAX_EFFECTIVE_GLASS_BLUR_DP),
        refractionHeight = surfaceOptics.refractionHeight,
        refractionAmount = surfaceOptics.refractionAmount,
        thickRefractionHeight = menuOptics.refractionHeight,
        thickRefractionAmount = menuOptics.refractionAmount,
        depthEffect = surfaceOptics.depthEffect,
        chromaticAberration = surfaceOptics.chromaticAberration,
        vibrancy = surfaceOptics.vibrancy,
        highlightAlpha = 0.30f,
        highlightAngle = 0f,
        highlightColorAlphaLight = press.backdropHighlightColorAlphaLight,
        highlightColorAlphaDark = press.backdropHighlightColorAlphaDark,
        shadowRadius = 24.dp,
        shadowOffsetY = 8.dp,
        shadowAlphaLight = 0.16f,
        shadowAlphaDark = 0.22f,
        pressHighlightScale = press.masterBrightnessScale.coerceIn(0f, 1f),
        regularTintAlphaLight = if (isTinted) 0.28f else 0.04f,
        regularTintAlphaDark = if (isTinted) 0.24f else 0.04f,
        thickTintAlphaLight = if (isTinted) 0.26f else 0.08f,
        thickTintAlphaDark = if (isTinted) 0.26f else 0.08f,
        frostedTintAlphaLight = if (isTinted) 0.64f else 0.54f,
        frostedTintAlphaDark = if (isTinted) 0.56f else 0.44f,
        faceSaturationLight = lightFace.saturation,
        faceSaturationDark = darkRegularFace.saturation,
        faceBlackLight = lightFace.black,
        faceBlackDark = darkRegularFace.black,
        faceWhiteLight = lightFace.white,
        faceWhiteDark = darkRegularFace.white,
        faceSaturationDarkThick = darkThickFace.saturation,
        faceBlackDarkThick = darkThickFace.black,
        faceWhiteDarkThick = darkThickFace.white,
        faceWhiteFillLight = lightFace.faceFillAlpha,
        faceLumaRollOffDarkRegular = darkRegularFace.lumaRollOff,
        faceLumaRollOffDarkThick = darkThickFace.lumaRollOff,
        allowAdaptiveLumaSampling = false,
    )
}

/**
 * Bridges WeiloX's single-pass [LiquidBackdrop] into Mochi's `LocalMochiBackdrop` and overlay
 * backdrop sources (`LocalGlassSources`) via [LiquidBackdrop.asRawBackdrop] + [mochiBackdropFromRaw]
 * with zero duplicate `GraphicsLayer` recording passes and zero idle overhead.
 */
@Composable
fun ProvideWeiloMochiBackdrop(
    backdrop: LiquidBackdrop?,
    content: @Composable () -> Unit,
) {
    val mochiBackdrop = remember(backdrop) {
        backdrop?.let { mochiBackdropFromRaw(it.asRawBackdrop()) { it.backdropEpoch() } }
    }
    ProvideMochiExternalBackdrop(
        backdrop = mochiBackdrop,
        content = content,
    )
}

/**
 * Root theme-reveal state supplied by [WeiloThemeRevealHost] above `AppleMusicTheme` so theme
 * selectors can trigger tap-origin circular reveals or soft crossfades while [WeiloMochiThemeBridge]
 * disables color-scheme interpolation (`animate = !isRevealing`) during active reveals.
 */
val LocalWeiloThemeRevealState: ProvidableCompositionLocal<MochiThemeRevealState?> =
    staticCompositionLocalOf { null }

/**
 * Transition kind resolved for a user-initiated switch across WeiloX's 4 [AmThemeMode] states.
 */
enum class WeiloThemeTransitionKind {
    /** Circular screen-corner-matched reveal expanding from the tap point (`revealState.reveal`). */
    REVEAL,

    /** 500ms static blurred crossfade for same-dark shade switches (`DARK <-> OLED_BLACK`). */
    CROSSFADE,

    /** Direct synchronous apply (no-op, identical resolved palette, or reduce-motion active). */
    IMMEDIATE,
}

/**
 * Pure routing classifier for 4-state [AmThemeMode] (`SYSTEM`, `LIGHT`, `DARK`, `OLED_BLACK`):
 * - `fromMode == toMode` or [reduceMotion] → [WeiloThemeTransitionKind.IMMEDIATE]
 * - Polarity flip (`fromDark != toDark`) → [WeiloThemeTransitionKind.REVEAL]
 * - Same-dark shade switch (`fromOled != toOled`, e.g. `DARK <-> OLED_BLACK` or `SYSTEM(dark) <-> OLED_BLACK`) →
 *   [WeiloThemeTransitionKind.CROSSFADE]
 * - Identical resolved palette (e.g. `SYSTEM(light) <-> LIGHT` or `SYSTEM(dark) <-> DARK`) →
 *   [WeiloThemeTransitionKind.IMMEDIATE]
 */
fun resolveWeiloThemeTransitionKind(
    fromMode: AmThemeMode,
    toMode: AmThemeMode,
    systemIsDark: Boolean,
    reduceMotion: Boolean,
): WeiloThemeTransitionKind {
    if (fromMode == toMode || reduceMotion) return WeiloThemeTransitionKind.IMMEDIATE
    val fromColors = amColorsFor(themeMode = fromMode, systemInDarkTheme = systemIsDark)
    val toColors = amColorsFor(themeMode = toMode, systemInDarkTheme = systemIsDark)
    return when {
        fromColors.isDark != toColors.isDark -> WeiloThemeTransitionKind.REVEAL
        fromColors.isOled != toColors.isOled -> WeiloThemeTransitionKind.CROSSFADE
        else -> WeiloThemeTransitionKind.IMMEDIATE
    }
}

/**
 * Returns whether [animateMochiColorScheme] should interpolate color changes.
 *
 * Must return `false` while [MochiThemeRevealState.isRevealing] is `true` so the expanding reveal
 * hole exposes the crisp final theme immediately without half-old transition tint.
 */
fun shouldAnimateWeiloMochiColorScheme(isRevealing: Boolean): Boolean = !isRevealing

/**
 * Remembers a [MochiThemeRevealState] for [WeiloThemeRevealHost].
 */
@Composable
fun rememberWeiloThemeRevealState(): MochiThemeRevealState = rememberMochiThemeRevealState()

/**
 * Root theme-reveal host wrapping `AppleMusicTheme`, `WeiloMochiToastHost`, and all overlays while
 * providing [LocalWeiloThemeRevealState] down the Compose tree.
 */
@Composable
fun WeiloThemeRevealHost(
    state: MochiThemeRevealState,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalWeiloThemeRevealState provides state) {
        MochiThemeRevealHost(
            state = state,
            modifier = modifier,
            content = content,
        )
    }
}

/**
 * Applies a user-initiated [AmThemeMode] transition through [revealState]:
 * - Polarity flip (`fromDark != toDark`) → `revealState.reveal(origin = origin) { onApply() }`
 * - Same-dark shade switch (`DARK <-> OLED_BLACK`) → `revealState.crossfade { onApply() }` (`500ms`)
 * - [reduceMotion], no-op, identical resolved palette, or null [revealState] → direct `onApply()`
 */
fun triggerWeiloThemeChange(
    revealState: MochiThemeRevealState?,
    fromMode: AmThemeMode,
    toMode: AmThemeMode,
    systemIsDark: Boolean,
    reduceMotion: Boolean,
    origin: Offset? = null,
    onApply: () -> Unit,
) {
    if (revealState == null) {
        onApply()
        return
    }
    when (
        resolveWeiloThemeTransitionKind(
            fromMode = fromMode,
            toMode = toMode,
            systemIsDark = systemIsDark,
            reduceMotion = reduceMotion,
        )
    ) {
        WeiloThemeTransitionKind.REVEAL -> revealState.reveal(origin = origin, change = onApply)
        WeiloThemeTransitionKind.CROSSFADE -> revealState.crossfade(change = onApply)
        WeiloThemeTransitionKind.IMMEDIATE -> onApply()
    }
}

/**
 * Non-breaking theme bridge hosted inside `AppleMusicTheme` that makes Mochi iOS 26 theme locals,
 * brand-red [IosPalette], `OLED_BLACK` `#0C0C0E`/`#16161A` surfaces, custom font propagation,
 * [LocalJellyTimeScale] slow-motion springs, API 29–32 safe degradation, and [LocalMochiGlassTuning]
 * live across the entire Compose tree while leaving WeiloX's decoupled system bar management and
 * theme-invariant `AmImmersiveColorBackdrop` untouched.
 */
@Composable
fun WeiloMochiThemeBridge(
    amColors: AmColors = AmTheme.colors,
    amTypography: AmTypography = AmTheme.typography,
    customFontFamily: FontFamily? = AmTheme.customFontFamily,
    motionTimeScale: Float = LocalJellyTimeScale.current,
    highContrast: Boolean = false,
    content: @Composable () -> Unit,
) {
    val liquidTuning = LocalLiquidGlassTuning.current
    val glassTier = LocalLiquidGlassTier.current
    val revealState = LocalWeiloThemeRevealState.current
    val isRevealing = revealState?.isRevealing == true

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
    val targetColorScheme = remember(amColors, highContrast) {
        buildWeiloMochiColorScheme(amColors = amColors, highContrast = highContrast)
    }
    val colorScheme = animateMochiColorScheme(
        target = targetColorScheme,
        animate = shouldAnimateWeiloMochiColorScheme(isRevealing = isRevealing),
    )
    val textStyles = remember(amTypography, customFontFamily) {
        if (customFontFamily != null) {
            buildWeiloMochiTextStyles(customFontFamily = customFontFamily)
        } else {
            amTypography.toMochiTextStyles()
        }
    }
    val motionScheme = remember(motionTimeScale) {
        buildWeiloMochiMotionScheme(timeScale = motionTimeScale)
    }
    val glassTuning = remember(liquidTuning, amColors.isOled, glassTier) {
        buildWeiloMochiGlassTuning(
            liquidTuning = liquidTuning,
            isOled = amColors.isOled,
            isTinted = glassTier.isTintedStyle(),
        )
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
