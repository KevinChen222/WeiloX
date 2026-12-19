package com.amplayer.navidrome.core.liquidglass.tuning

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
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
    val contourDarkAlphaLight: Float = 0.045f,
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
        /** Light-mode Clear glass face: bright lift, subtle white frost, no highlight compression. */
        val LightRegular: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.15f,
            black = 0.36f,
            white = 1.00f,
            faceFillRed = 1f,
            faceFillGreen = 1f,
            faceFillBlue = 1f,
            faceFillAlpha = 0.22f,
            lumaRollOff = 0.0f,
        )

        /** Light-mode Tinted glass face: denser white frost for Balanced Haze chrome. */
        val LightRegularTinted: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.08f,
            black = 0.48f,
            white = 1.00f,
            faceFillRed = 0.97f,
            faceFillGreen = 0.97f,
            faceFillBlue = 0.99f,
            faceFillAlpha = 0.44f,
            lumaRollOff = 0.0f,
        )

        /**
         * Light-mode Clear glass face over dark/colorful backdrops: stays bright, frosted, and
         * light-toned (`Y' ≈ 177–224`) while softly desaturating underlying cover hues and keeping
         * dark foreground ink crisp without ever flipping to dark glass.
         */
        val LightOnDark: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 0.62f,
            black = 0.40f,
            white = 1.00f,
            faceFillRed = 0.985f,
            faceFillGreen = 0.985f,
            faceFillBlue = 0.992f,
            faceFillAlpha = 0.40f,
            lumaRollOff = 0.0f,
        )

        /**
         * Light-mode Tinted glass face over dark/colorful backdrops: denser luminous white frost
         * and stronger saturation convergence than [LightOnDark] for maximum dark-ink legibility.
         */
        val LightOnDarkTinted: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 0.50f,
            black = 0.50f,
            white = 1.00f,
            faceFillRed = 0.975f,
            faceFillGreen = 0.975f,
            faceFillBlue = 0.990f,
            faceFillAlpha = 0.54f,
            lumaRollOff = 0.0f,
        )

        /** Dark-mode Clear Small capsule face (`minDim <= 128dp`): soft highlight roll-off. */
        val DarkSmall: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.18f,
            black = 0.06f,
            white = 0.92f,
            faceFillRed = 0.043f,
            faceFillGreen = 0.043f,
            faceFillBlue = 0.063f,
            faceFillAlpha = 0.16f,
            lumaRollOff = 0.55f,
        )

        /** Dark-mode Tinted Small capsule face. */
        val DarkSmallTinted: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.12f,
            black = 0.05f,
            white = 0.80f,
            faceFillRed = 0.043f,
            faceFillGreen = 0.043f,
            faceFillBlue = 0.063f,
            faceFillAlpha = 0.36f,
            lumaRollOff = 0.78f,
        )

        /** OLED Dark Small clear face: deeper black point and stronger roll-off. */
        val OledDarkSmall: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.16f,
            black = 0.04f,
            white = 0.88f,
            faceFillRed = 0.035f,
            faceFillGreen = 0.035f,
            faceFillBlue = 0.055f,
            faceFillAlpha = 0.20f,
            lumaRollOff = 0.62f,
        )

        /** OLED Dark Small tinted face. */
        val OledDarkSmallTinted: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.10f,
            black = 0.03f,
            white = 0.76f,
            faceFillRed = 0.035f,
            faceFillGreen = 0.035f,
            faceFillBlue = 0.055f,
            faceFillAlpha = 0.42f,
            lumaRollOff = 0.85f,
        )

        /** Dark-mode Medium/Large clear panel face (`minDim > 128dp` menus/sheets). */
        val DarkLarge: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.22f,
            black = 0.03f,
            white = 0.88f,
            faceFillRed = 0.043f,
            faceFillGreen = 0.043f,
            faceFillBlue = 0.063f,
            faceFillAlpha = 0.22f,
            lumaRollOff = 0.72f,
        )

        /** Dark-mode Medium/Large tinted panel face. */
        val DarkLargeTinted: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.20f,
            black = 0.025f,
            white = 0.78f,
            faceFillRed = 0.043f,
            faceFillGreen = 0.043f,
            faceFillBlue = 0.063f,
            faceFillAlpha = 0.42f,
            lumaRollOff = 0.90f,
        )

        /** OLED Dark Large clear panel face. */
        val OledDarkLarge: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.20f,
            black = 0.02f,
            white = 0.84f,
            faceFillRed = 0.035f,
            faceFillGreen = 0.035f,
            faceFillBlue = 0.055f,
            faceFillAlpha = 0.26f,
            lumaRollOff = 0.80f,
        )

        /** OLED Dark Large tinted panel face. */
        val OledDarkLargeTinted: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe(
            saturation = 1.18f,
            black = 0.02f,
            white = 0.74f,
            faceFillRed = 0.035f,
            faceFillGreen = 0.035f,
            faceFillBlue = 0.055f,
            faceFillAlpha = 0.48f,
            lumaRollOff = 0.95f,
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
         * Minimum `darkFraction` enforced when the app theme itself is dark (`isDark = true`).
         * Clamped to `1f` so a bright backdrop behind dark/OLED chrome never flips dark-theme
         * glass toward `LightRegular`, keeping dark/OLED glass and light foreground ink aligned.
         */
        const val DARK_THEME_MIN_DARK_FRACTION: Float = 1f

        fun clampDarkThemeBackdropDarkness(
            isDarkTheme: Boolean,
            backdropDarkness: Float?,
        ): Float? {
            if (backdropDarkness == null || !backdropDarkness.isFinite()) return null
            val coerced = backdropDarkness.coerceIn(0f, 1f)
            return if (isDarkTheme) maxOf(coerced, DARK_THEME_MIN_DARK_FRACTION) else coerced
        }

        fun clampDarkThemeDarkFraction(
            isDarkTheme: Boolean,
            darkFraction: Float,
        ): Float {
            val safe = if (darkFraction.isFinite()) darkFraction.coerceIn(0f, 1f) else if (isDarkTheme) 1f else 0f
            return if (isDarkTheme) maxOf(safe, DARK_THEME_MIN_DARK_FRACTION) else safe
        }

        /**
         * Resolves the calibrated [LiquidGlassFaceRecipe] for polarity, OLED mode, surface size,
         * Clear/Tinted style, and optional continuous [darkFraction] override (`0f` = bright/white
         * backdrop .. `1f` = dark/colorful backdrop).
         *
         * Polarity strictly follows theme:
         * - Dark/OLED theme (`isDark = true`) always stays on its calibrated dark recipe.
         * - Light theme (`isDark = false`) interpolates smoothly within bright frosted light recipes
         *   ([LightRegular] <-> [LightOnDark], or [LightRegularTinted] <-> [LightOnDarkTinted]) so
         *   dark covers softly tint frosted light glass without ever flipping to dark black glass.
         */
        fun resolve(
            isDark: Boolean,
            isOled: Boolean = false,
            isLarge: Boolean = false,
            isClear: Boolean = false,
            darkFraction: Float? = null,
            isTinted: Boolean = false,
        ): LiquidGlassFaceRecipe {
            if (isClear) return Clear
            if (isDark) {
                return when {
                    isLarge && isOled -> if (isTinted) OledDarkLargeTinted else OledDarkLarge
                    isLarge -> if (isTinted) DarkLargeTinted else DarkLarge
                    isOled -> if (isTinted) OledDarkSmallTinted else OledDarkSmall
                    else -> if (isTinted) DarkSmallTinted else DarkSmall
                }
            }
            val lightPreset = if (isTinted) LightRegularTinted else LightRegular
            val lightOnDarkPreset = if (isTinted) LightOnDarkTinted else LightOnDark
            if (darkFraction != null && darkFraction.isFinite()) {
                return lerp(lightPreset, lightOnDarkPreset, darkFraction.coerceIn(0f, 1f))
            }
            return lightPreset
        }
    }
}

/**
 * Pure-Kotlin mirror of the AGSL face luma math for an achromatic gray input, used to calibrate
 * and unit-test [LiquidGlassFaceRecipe] highlight compression without a GPU.
 */
fun evaluateLiquidGlassFaceLuma(luma: Float, recipe: LiquidGlassFaceRecipe): Float {
    if (!recipe.enabled) return luma.coerceIn(0f, 1f)
    var y = luma.coerceIn(0f, 1f)
    if (recipe.lumaRollOff > 0.0001f) {
        y = y / (1f + y * recipe.lumaRollOff * 2.2f)
    }
    val mappedY = (y * (recipe.white - recipe.black) + recipe.black).coerceIn(0f, 1f)
    val fillLuma = 0.2126f * recipe.faceFillRed +
        0.7152f * recipe.faceFillGreen +
        0.0722f * recipe.faceFillBlue
    return (mappedY + (fillLuma - mappedY) * recipe.faceFillAlpha).coerceIn(0f, 1f)
}

/** Default global blur strength multiplier applied on top of the optical presets. */
const val DEFAULT_GLASS_BLUR_STRENGTH: Float = 1.0f

/** Lowest permitted global blur strength multiplier (`0f` = fully sharp backdrop). */
const val MIN_GLASS_BLUR_STRENGTH: Float = 0.0f

/** Highest permitted global blur strength multiplier. */
const val MAX_GLASS_BLUR_STRENGTH: Float = 2.0f

/** Hard ceiling for any resolved glass blur radius, keeping GPU blur cost bounded. */
val MAX_EFFECTIVE_GLASS_BLUR_DP: Dp = 64.dp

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

        private val ClearCapsuleSpec: LiquidOpticsSpec = LiquidOpticsSpec(
            blurRadius = 6.dp,
            refractionHeight = 10.dp,
            refractionAmount = 16.dp,
            outerRefractionHeight = 12.dp,
            outerRefractionAmount = 10.dp,
            outerRefractionOpacity = 0.48f,
        )

        private val ClearContextMenuSpec: LiquidOpticsSpec = LiquidOpticsSpec(
            blurRadius = 8.dp,
            refractionHeight = 20.dp,
            refractionAmount = 42.dp,
            outerRefractionHeight = 14.dp,
            outerRefractionAmount = 12.dp,
            outerRefractionOpacity = 0.50f,
        )

        private val ClearOnArtworkSpec: LiquidOpticsSpec = LiquidOpticsSpec(
            blurRadius = 2.dp,
            refractionHeight = 10.dp,
            refractionAmount = 16.dp,
            outerRefractionHeight = 0.dp,
            outerRefractionAmount = 0.dp,
            outerRefractionOpacity = 0f,
        )

        private val ClearPinnedTopBarSpec: LiquidOpticsSpec = LiquidOpticsSpec(
            blurRadius = 6.dp,
            refractionHeight = 0.dp,
            refractionAmount = 0.dp,
            depthEffect = false,
            chromaticAberration = false,
            vibrancy = true,
            outerRefractionHeight = 0.dp,
            outerRefractionAmount = 0.dp,
            outerRefractionOpacity = 0f,
        )

        private val TintedCapsuleSpec: LiquidOpticsSpec = LiquidOpticsSpec(
            blurRadius = 14.dp,
            refractionHeight = 8.dp,
            refractionAmount = 8.dp,
            outerRefractionHeight = 8.dp,
            outerRefractionAmount = 6.dp,
            outerRefractionOpacity = 0.35f,
        )

        private val TintedContextMenuSpec: LiquidOpticsSpec = LiquidOpticsSpec(
            blurRadius = 18.dp,
            refractionHeight = 18.dp,
            refractionAmount = 34.dp,
            outerRefractionHeight = 12.dp,
            outerRefractionAmount = 10.dp,
            outerRefractionOpacity = 0.42f,
        )

        private val TintedOnArtworkSpec: LiquidOpticsSpec = LiquidOpticsSpec(
            blurRadius = 6.dp,
            refractionHeight = 8.dp,
            refractionAmount = 8.dp,
            outerRefractionHeight = 0.dp,
            outerRefractionAmount = 0.dp,
            outerRefractionOpacity = 0f,
        )

        private val TintedPinnedTopBarSpec: LiquidOpticsSpec = LiquidOpticsSpec(
            blurRadius = 14.dp,
            refractionHeight = 0.dp,
            refractionAmount = 0.dp,
            depthEffect = false,
            chromaticAberration = false,
            vibrancy = true,
            outerRefractionHeight = 0.dp,
            outerRefractionAmount = 0.dp,
            outerRefractionOpacity = 0f,
        )

        /** Clear optical preset with minimal frosting and pronounced edge lens refraction. */
        val ClearDefault: LiquidOpticsPresets = LiquidOpticsPresets(
            surfaceDefault = ClearCapsuleSpec,
            buttonDefault = ClearCapsuleSpec,
            circleButtonDefault = ClearCapsuleSpec,
            onArtworkButton = ClearOnArtworkSpec,
            dockCapsule = ClearCapsuleSpec,
            miniPlayerCapsule = ClearCapsuleSpec,
            contextMenuPanel = ClearContextMenuSpec,
            pinnedTopBar = ClearPinnedTopBarSpec,
        )

        /** Tinted Balanced-Haze preset with stronger frosting and quieter edge refraction. */
        val TintedDefault: LiquidOpticsPresets = LiquidOpticsPresets(
            surfaceDefault = TintedCapsuleSpec,
            buttonDefault = TintedCapsuleSpec,
            circleButtonDefault = TintedCapsuleSpec,
            onArtworkButton = TintedOnArtworkSpec,
            dockCapsule = TintedCapsuleSpec,
            miniPlayerCapsule = TintedCapsuleSpec,
            contextMenuPanel = TintedContextMenuSpec,
            pinnedTopBar = TintedPinnedTopBarSpec,
        )

        val Default: LiquidOpticsPresets = ClearDefault
    }
}

/**
 * Resolves the tier-appropriate optical presets and scales each role's blur radius by
 * [blurStrength] (clamped to `[MIN_GLASS_BLUR_STRENGTH, MAX_GLASS_BLUR_STRENGTH]` and
 * [MAX_EFFECTIVE_GLASS_BLUR_DP]), preserving [base]'s press-highlight and physics tuning.
 *
 * [LiquidOpticsSpec.blurRadius] for `pinnedTopBar` intentionally stays unscaled so the pinned
 * top bar's blur remains visually fixed for every global blur-strength setting.
 */
fun resolveLiquidGlassTuning(
    tier: LiquidGlassTier,
    blurStrength: Float = DEFAULT_GLASS_BLUR_STRENGTH,
    base: LiquidGlassTuning = LiquidGlassTuning.Default,
): LiquidGlassTuning {
    val presets = if (tier.isTintedStyle()) LiquidOpticsPresets.TintedDefault else LiquidOpticsPresets.ClearDefault
    val safeScale = if (blurStrength.isFinite()) {
        blurStrength.coerceIn(MIN_GLASS_BLUR_STRENGTH, MAX_GLASS_BLUR_STRENGTH)
    } else {
        DEFAULT_GLASS_BLUR_STRENGTH
    }
    fun LiquidOpticsSpec.scaled(): LiquidOpticsSpec = copy(
        blurRadius = (blurRadius * safeScale).coerceIn(0.dp, MAX_EFFECTIVE_GLASS_BLUR_DP),
    )
    return base.copy(
        optics = presets.copy(
            surfaceDefault = presets.surfaceDefault.scaled(),
            buttonDefault = presets.buttonDefault.scaled(),
            circleButtonDefault = presets.circleButtonDefault.scaled(),
            onArtworkButton = presets.onArtworkButton.scaled(),
            dockCapsule = presets.dockCapsule.scaled(),
            miniPlayerCapsule = presets.miniPlayerCapsule.scaled(),
            contextMenuPanel = presets.contextMenuPanel.scaled(),
            pinnedTopBar = presets.pinnedTopBar,
        ),
    )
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
