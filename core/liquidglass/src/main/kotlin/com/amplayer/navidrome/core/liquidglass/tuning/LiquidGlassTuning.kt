package com.amplayer.navidrome.core.liquidglass.tuning

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Centralized optical, highlight, and touch-physics tuning parameters for `:core:liquidglass`.
 *
 * All interactive press highlight alphas, refraction presets, shadow curves, and spring physics
 * live here instead of being scattered across components, allowing single-point visual calibration
 * (e.g. dimming press highlights via [LiquidPressHighlightTuning.masterBrightnessScale] or gating
 * resting dock lens refraction via [LiquidOpticsPresets.gateDockRestingLens]).
 */
@Immutable
data class LiquidGlassTuning(
    val pressHighlight: LiquidPressHighlightTuning = LiquidPressHighlightTuning.Default,
    val optics: LiquidOpticsPresets = LiquidOpticsPresets.Default,
    val physics: LiquidPhysicsDefaults = LiquidPhysicsDefaults.Default,
) {
    companion object {
        val Default: LiquidGlassTuning = LiquidGlassTuning()
    }
}

/**
 * Single source of truth for press highlight brightness, fingertip radial bloom, directional rim
 * sheen, backdrop specular highlight, and dual-contrast glass contour alphas.
 */
@Immutable
data class LiquidPressHighlightTuning(
    /** Global brightness scalar applied to all interactive press highlight and rim layers. */
    val masterBrightnessScale: Float = 0.45f,
    /** Global brightness scalar applied to sliding lens specular/fingertip/meniscus overlays. */
    val lensSheenBrightnessScale: Float = 0.50f,

    // Unclipped outer liquid-light bloom halo
    val outerHaloCoreAlphaLight: Float = 0.07f,
    val outerHaloCoreAlphaDark: Float = 0.08f,
    val outerHaloMidAlphaLight: Float = 0.035f,
    val outerHaloMidAlphaDark: Float = 0.04f,

    // Full-surface luminous glass lift on press
    val surfaceLiftAlphaLight: Float = 0.055f,
    val surfaceLiftAlphaDark: Float = 0.05f,

    // Fingertip radial specular pool (Light surface: SrcOver base + Plus boost)
    val lightPoolCoreAlpha: Float = 0.24f,
    val lightPoolMidAlpha: Float = 0.14f,
    val lightPoolOuterAlpha: Float = 0.06f,
    val lightPoolPlusCoreAlpha: Float = 0.12f,
    val lightPoolPlusMidAlpha: Float = 0.05f,

    // Fingertip radial specular pool (Dark surface: Plus)
    val darkPoolCoreAlpha: Float = 0.24f,
    val darkPoolMidAlpha: Float = 0.13f,
    val darkPoolOuterAlpha: Float = 0.05f,

    // Directional edge specular rim oriented toward drag/touch vector
    val rimBaseAlphaLight: Float = 0.18f,
    val rimBaseAlphaDark: Float = 0.16f,
    val rimPeakAlphaLight: Float = 0.30f,
    val rimPeakAlphaDark: Float = 0.30f,

    // Backdrop Highlight pass on interactive LiquidGlassButton
    val backdropHighlightBaseAlphaLight: Float = 0.22f,
    val backdropHighlightBaseAlphaDark: Float = 0.18f,
    val backdropHighlightPeakAlphaLight: Float = 0.36f,
    val backdropHighlightPeakAlphaDark: Float = 0.34f,
    val backdropHighlightColorAlphaLight: Float = 0.56f,
    val backdropHighlightColorAlphaDark: Float = 0.46f,

    // Dual-contrast glass contour (outer dark hairline + top-lit white rim)
    val contourDarkAlphaLight: Float = 0.10f,
    val contourDarkAlphaDark: Float = 0.18f,
    val contourWhiteTopBaseLight: Float = 0.32f,
    val contourWhiteTopPeakLight: Float = 0.48f,
    val contourWhiteTopBaseDark: Float = 0.18f,
    val contourWhiteTopPeakDark: Float = 0.32f,
    val contourWhiteBottomBaseLight: Float = 0.12f,
    val contourWhiteBottomPeakLight: Float = 0.22f,
    val contourWhiteBottomBaseDark: Float = 0.06f,
    val contourWhiteBottomPeakDark: Float = 0.14f,
) {
    /** Scales a highlight alpha by [masterBrightnessScale], safely clamped to `[0f, 1f]`. */
    fun scaledAlpha(baseAlpha: Float): Float {
        if (!baseAlpha.isFinite() || !masterBrightnessScale.isFinite()) return 0f
        return (baseAlpha * masterBrightnessScale.coerceAtLeast(0f)).coerceIn(0f, 1f)
    }

    /** Scales a sliding-lens overlay alpha by both [masterBrightnessScale] and [lensSheenBrightnessScale]. */
    fun scaledLensAlpha(baseAlpha: Float): Float {
        if (!baseAlpha.isFinite() || !masterBrightnessScale.isFinite() || !lensSheenBrightnessScale.isFinite()) {
            return 0f
        }
        val combined = masterBrightnessScale.coerceAtLeast(0f) * lensSheenBrightnessScale.coerceAtLeast(0f)
        return (baseAlpha * combined).coerceIn(0f, 1f)
    }

    companion object {
        val Default: LiquidPressHighlightTuning = LiquidPressHighlightTuning()
    }
}

/**
 * Surface face color transfer recipe evaluated in gamma-encoded sRGB on top of the refracted
 * backdrop (`pre-face lumaRollOff + chroma comp -> level/saturation remap -> faceFill mix`).
 */
@Immutable
data class LiquidGlassFaceRecipe(
    val saturation: Float = 1.20f,
    val black: Float = 0.40f,
    val white: Float = 1.03f,
    val faceFillRed: Float = 1f,
    val faceFillGreen: Float = 1f,
    val faceFillBlue: Float = 1f,
    val faceFillAlpha: Float = 0.20f,
    val lumaRollOff: Float = 0f,
    val enabled: Boolean = true,
) {
    /** Quantized cache key used by shader and RenderEffect caches to avoid redundant rebuilds. */
    fun quantizedHashKey(): Int {
        if (!enabled) return 0
        var h = 17
        h = 31 * h + (saturation * 100f).roundToInt()
        h = 31 * h + (black * 200f).roundToInt()
        h = 31 * h + (white * 200f).roundToInt()
        h = 31 * h + (faceFillRed * 100f).roundToInt()
        h = 31 * h + (faceFillGreen * 100f).roundToInt()
        h = 31 * h + (faceFillBlue * 100f).roundToInt()
        h = 31 * h + (faceFillAlpha * 200f).roundToInt()
        h = 31 * h + (lumaRollOff * 200f).roundToInt()
        return if (h == 0) 1 else h
    }

    companion object {
        /** Light-mode Regular glass face: bright lift (`black=0.40, white=1.03`), subtle white frost (`0.20`). */
        val LightRegular: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.20f,
            black = 0.40f,
            white = 1.03f,
            faceFillRed = 1f,
            faceFillGreen = 1f,
            faceFillBlue = 1f,
            faceFillAlpha = 0.20f,
            lumaRollOff = 0.0f,
        )

        /** Dark-mode Small capsule face (`minDim <= 128dp`): `rollOff=0.40` protects white foreground legibility. */
        val DarkSmall: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.30f,
            black = 0.125f,
            white = 1.125f,
            faceFillRed = 1f,
            faceFillGreen = 1f,
            faceFillBlue = 1f,
            faceFillAlpha = 0.0f,
            lumaRollOff = 0.40f,
        )

        /** OLED Dark Small capsule face: deeper black point (`0.08`) and roll-off (`0.48`) preserving `#000000` depth. */
        val OledDarkSmall: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.28f,
            black = 0.08f,
            white = 1.10f,
            faceFillRed = 1f,
            faceFillGreen = 1f,
            faceFillBlue = 1f,
            faceFillAlpha = 0.0f,
            lumaRollOff = 0.48f,
        )

        /** Dark-mode Medium/Large panel face (`minDim > 128dp` menus/sheets): stronger `rollOff=0.65`. */
        val DarkLarge: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.30f,
            black = 0.125f,
            white = 1.125f,
            faceFillRed = 1f,
            faceFillGreen = 1f,
            faceFillBlue = 1f,
            faceFillAlpha = 0.0f,
            lumaRollOff = 0.65f,
        )

        /** OLED Dark Large panel face: deeper black point (`0.08`) and `rollOff=0.70`. */
        val OledDarkLarge: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.28f,
            black = 0.08f,
            white = 1.10f,
            faceFillRed = 1f,
            faceFillGreen = 1f,
            faceFillBlue = 1f,
            faceFillAlpha = 0.0f,
            lumaRollOff = 0.70f,
        )

        /** Clear optical glass (on-artwork buttons / active lifted lenses): minimal color shift, zero roll-off. */
        val Clear: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.06f,
            black = 0.125f,
            white = 1.08f,
            faceFillRed = 1f,
            faceFillGreen = 1f,
            faceFillBlue = 1f,
            faceFillAlpha = 0.0f,
            lumaRollOff = 0.0f,
        )

        /** Identity/disabled face recipe that passes refracted backdrop pixels through unmodified. */
        val Disabled: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.0f,
            black = 0.0f,
            white = 1.0f,
            faceFillRed = 0f,
            faceFillGreen = 0f,
            faceFillBlue = 0f,
            faceFillAlpha = 0f,
            lumaRollOff = 0f,
            enabled = false,
        )

        /** Threshold separating Small capsules from Medium/Large glass panels (`128.dp`). */
        const val LARGE_FACE_MIN_DIM_DP: Float = 128f

        /**
         * Lower bound applied to the adaptive [darkFraction] while the app theme is dark.
         *
         * Without it, a brightly coloured backdrop (album art under the dock) drives
         * `darkFraction -> 0`, which resolves to [LightRegular] — a bright face with `black=0.40`,
         * `saturation=1.20` and a 20% white frosting. On a dark theme that inverts the glass
         * polarity: a dark-theme dock renders as pale, milky glass and the artwork behind it stays
         * legible instead of being suppressed.
         *
         * Theme polarity is the authority. On a dark theme the face is always the dark preset;
         * backdrop luminance may only modulate *within* light-theme glass (`0..1`), never flip a
         * dark-theme surface to the light recipe.
         */
        const val DARK_THEME_MIN_DARK_FRACTION: Float = 1f

        /**
         * Linearly interpolates between [light] (`darkFraction = 0f`) and [dark] (`darkFraction = 1f`)
         * for smooth adaptive Light <-> Dark transitions driven by behind-dock luminance.
         */
        fun lerp(
            light: LiquidGlassFaceRecipe,
            dark: LiquidGlassFaceRecipe,
            darkFraction: Float,
        ): LiquidGlassFaceRecipe {
            val t = if (darkFraction.isFinite()) darkFraction.coerceIn(0f, 1f) else 0f
            if (t <= 0.0001f) return light
            if (t >= 0.9999f) return dark
            return LiquidGlassFaceRecipe(
                saturation = light.saturation + (dark.saturation - light.saturation) * t,
                black = light.black + (dark.black - light.black) * t,
                white = light.white + (dark.white - light.white) * t,
                faceFillRed = light.faceFillRed + (dark.faceFillRed - light.faceFillRed) * t,
                faceFillGreen = light.faceFillGreen + (dark.faceFillGreen - light.faceFillGreen) * t,
                faceFillBlue = light.faceFillBlue + (dark.faceFillBlue - light.faceFillBlue) * t,
                faceFillAlpha = light.faceFillAlpha + (dark.faceFillAlpha - light.faceFillAlpha) * t,
                lumaRollOff = light.lumaRollOff + (dark.lumaRollOff - light.lumaRollOff) * t,
                enabled = light.enabled || dark.enabled,
            )
        }

        /**
         * Resolves the calibrated [LiquidGlassFaceRecipe] for polarity, OLED mode, surface size,
         * Clear style, and optional continuous [darkFraction] override.
         *
         * Theme polarity sets the floor for [darkFraction]: on a dark theme the adaptive fraction is
         * clamped up to [DARK_THEME_MIN_DARK_FRACTION], so a bright backdrop can never flip a dark
         * dock to [LightRegular]. On a light theme the fraction keeps its full `0..1` range (a dark
         * backdrop legitimately darkens light-theme glass, which is the intended iOS behaviour).
         */
        fun resolve(
            isDark: Boolean,
            isOled: Boolean = false,
            isLarge: Boolean = false,
            isClear: Boolean = false,
            darkFraction: Float? = null,
        ): LiquidGlassFaceRecipe {
            if (isClear) return Clear
            val darkPreset = when {
                isLarge && isOled -> OledDarkLarge
                isLarge -> DarkLarge
                isOled -> OledDarkSmall
                else -> DarkSmall
            }
            if (darkFraction != null && darkFraction.isFinite()) {
                val lowerBound = if (isDark) DARK_THEME_MIN_DARK_FRACTION else 0f
                return lerp(LightRegular, darkPreset, darkFraction.coerceIn(lowerBound, 1f))
            }
            return if (isDark) darkPreset else LightRegular
        }
    }
}

/**
 * Optical blur and dual-ray edge refraction parameters for a Liquid Glass surface role.
 */
@Immutable
data class LiquidOpticsSpec(
    val blurRadius: Dp,
    val refractionHeight: Dp,
    val refractionAmount: Dp,
    val depthEffect: Boolean = true,
    val chromaticAberration: Boolean = false,
    val vibrancy: Boolean = true,
    val outerRefractionHeight: Dp = 16.dp,
    val outerRefractionAmount: Dp = 16.dp,
    val outerRefractionOpacity: Float = 0.60f,
)

/**
 * Named optical presets shared across buttons, surfaces, docks, mini-player, and context menus.
 */
@Immutable
data class LiquidOpticsPresets(
    val surfaceDefault: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 12.dp,
        refractionAmount = 24.dp,
        outerRefractionHeight = 16.dp,
        outerRefractionAmount = 16.dp,
        outerRefractionOpacity = 0.60f,
    ),
    val buttonDefault: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 12.dp,
        refractionAmount = 24.dp,
        outerRefractionHeight = 16.dp,
        outerRefractionAmount = 16.dp,
        outerRefractionOpacity = 0.60f,
    ),
    val circleButtonDefault: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 12.dp,
        refractionAmount = 24.dp,
        outerRefractionHeight = 16.dp,
        outerRefractionAmount = 16.dp,
        outerRefractionOpacity = 0.60f,
    ),
    val onArtworkButton: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = 2.dp,
        refractionHeight = 12.dp,
        refractionAmount = 24.dp,
        outerRefractionHeight = 0.dp,
        outerRefractionAmount = 0.dp,
        outerRefractionOpacity = 0f,
    ),
    val dockCapsule: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 14.dp,
        refractionAmount = 28.dp,
        // No surface-level dispersion: the Dock's glass face keeps the shared half-res strip.
        // The RGB fringe belongs to the sliding lens rim only and is switched there, per style
        // (`LiquidSlidingLensStyle.chromaticAberration`), so it can never leak into the menu pill.
        chromaticAberration = false,
        outerRefractionHeight = 16.dp,
        outerRefractionAmount = 16.dp,
        outerRefractionOpacity = 0.60f,
    ),
    val miniPlayerCapsule: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 14.dp,
        refractionAmount = 28.dp,
        outerRefractionHeight = 16.dp,
        outerRefractionAmount = 16.dp,
        outerRefractionOpacity = 0.60f,
    ),
    val contextMenuPanel: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 20.dp,
        refractionAmount = 48.dp,
        depthEffect = true,
        chromaticAberration = false,
        vibrancy = true,
        outerRefractionHeight = 16.dp,
        outerRefractionAmount = 16.dp,
        outerRefractionOpacity = 0.60f,
    ),
    val pinnedTopBar: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 0.dp,
        refractionAmount = 0.dp,
        depthEffect = false,
        chromaticAberration = false,
        vibrancy = true,
        outerRefractionHeight = 0.dp,
        outerRefractionAmount = 0.dp,
        outerRefractionOpacity = 0f,
    ),
    val buttonPressRefractionHeightBoost: Float = 0.38f,
    val buttonPressRefractionAmountBoost: Float = 0.62f,
    val surfaceHighlightWidth: Dp = 0.75.dp,
    val surfaceHighlightBlur: Dp = 0.55.dp,
    val surfaceHighlightAlpha: Float = 0.30f,
    val surfaceHighlightColorAlpha: Float = 0.56f,
    val surfaceHighlightFalloff: Float = 1.15f,
    /**
     * When `true`, resting sliding lenses (`liquidIntensity <= restThreshold`) render as a quiet
     * translucent capsule mask with zero backdrop refraction cost; active press/glide smoothly
     * engages full optical lens refraction.
     */
    val gateDockRestingLens: Boolean = true,
) {
    companion object {
        val UNIFIED_BLUR_RADIUS: Dp = 5.dp
        val Default: LiquidOpticsPresets = LiquidOpticsPresets()
    }
}

/**
 * Default physical deformation and spring response constants for interactive Liquid Glass buttons,
 * calibrated to iOS 26 / Mochi `GlassFlex` (`PressDown` `0.22s/0.62`, `PressRelease` `0.38s/0.62`)
 * and `GlassGlowState` radial release dispersion.
 */
@Immutable
data class LiquidPhysicsDefaults(
    val pressSwell: Float = 0.145f,
    val maxDirectionalStretch: Float = 0.155f,
    val crossAxisThinning: Float = 0.45f,
    val maxTranslationXDp: Float = 12f,
    val maxTranslationYDp: Float = 9f,
    val translationDecayDp: Float = 42f,
    val stretchDecayDp: Float = 36f,
    val contentParallaxRatio: Float = 0.24f,
    val reducedMotionScale: Float = 0.28f,
    val pressAttackDamping: Float = 0.62f,
    val pressAttackStiffness: Float = 815.67f,
    val reboundDamping: Float = 0.62f,
    val reboundStiffness: Float = 273.40f,
    val catchDamping: Float = 0.72f,
    val catchStiffness: Float = 438.65f,
    val glowDispersionDamping: Float = 1.0f,
    val glowDispersionStiffness: Float = 560f,
) {
    companion object {
        val Default: LiquidPhysicsDefaults = LiquidPhysicsDefaults()
    }
}

val LocalLiquidGlassTuning: ProvidableCompositionLocal<LiquidGlassTuning> =
    staticCompositionLocalOf { LiquidGlassTuning.Default }
