package com.amplayer.navidrome.core.liquidglass.tuning

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
 * Optical blur and edge refraction parameters for a Liquid Glass surface role.
 */
@Immutable
data class LiquidOpticsSpec(
    val blurRadius: Dp,
    val refractionHeight: Dp,
    val refractionAmount: Dp,
    val depthEffect: Boolean = true,
    val chromaticAberration: Boolean = false,
    val vibrancy: Boolean = true,
)

/**
 * Named optical presets shared across buttons, surfaces, docks, mini-player, and context menus.
 */
@Immutable
data class LiquidOpticsPresets(
    val surfaceDefault: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 10.dp,
        refractionAmount = 20.dp,
    ),
    val buttonDefault: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 12.dp,
        refractionAmount = 24.dp,
    ),
    val circleButtonDefault: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 11.dp,
        refractionAmount = 22.dp,
    ),
    val onArtworkButton: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 8.dp,
        refractionAmount = 16.dp,
    ),
    val dockCapsule: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 12.dp,
        refractionAmount = 24.dp,
    ),
    val miniPlayerCapsule: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 12.dp,
        refractionAmount = 24.dp,
    ),
    val contextMenuPanel: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 18.dp,
        refractionAmount = 34.dp,
        depthEffect = true,
        chromaticAberration = false,
        vibrancy = true,
    ),
    val pinnedTopBar: LiquidOpticsSpec = LiquidOpticsSpec(
        blurRadius = UNIFIED_BLUR_RADIUS,
        refractionHeight = 0.dp,
        refractionAmount = 0.dp,
        depthEffect = false,
        chromaticAberration = false,
        vibrancy = true,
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
        val UNIFIED_BLUR_RADIUS: Dp = 4.dp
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
