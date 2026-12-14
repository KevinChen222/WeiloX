// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package ui.feice.mochi.effect.glass

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Optical and interactive tuning parameters for the Apache-2.0 `kyant0:backdrop` glass renderer.
 *
 * Host applications can override [LocalMochiGlassTuning] to align Mochi glass surfaces with their
 * own optical design system (blur radius, edge lens refraction, directional specular rim, press
 * luminance bloom scale, and adaptive polarity behavior) without introducing module cycles.
 */
@Immutable
public data class MochiGlassTuning(
    val regularBlurRadius: Dp = 5.dp,
    val thickBlurRadius: Dp = 6.dp,
    val frostedBlurRadius: Dp = 12.dp,
    val refractionHeight: Dp = 12.dp,
    val refractionAmount: Dp = 24.dp,
    val depthEffect: Boolean = true,
    val chromaticAberration: Boolean = false,
    val vibrancy: Boolean = true,
    val highlightWidth: Dp = 0.75.dp,
    val highlightBlurRadius: Dp = 0.55.dp,
    val highlightAlpha: Float = 0.32f,
    val highlightColorAlphaLight: Float = 0.56f,
    val highlightColorAlphaDark: Float = 0.44f,
    val highlightAngle: Float = 0f,
    val highlightFalloff: Float = 1.15f,
    val shadowRadius: Dp = 24.dp,
    val shadowOffsetY: Dp = 8.dp,
    val shadowAlphaLight: Float = 0.16f,
    val shadowAlphaDark: Float = 0.22f,
    val pressHighlightScale: Float = 0.45f,
    val regularTintAlphaLight: Float = 0.04f,
    val regularTintAlphaDark: Float = 0.02f,
    val thickTintAlphaLight: Float = 0.16f,
    val thickTintAlphaDark: Float = 0.14f,
    val frostedTintAlphaLight: Float = 0.64f,
    val frostedTintAlphaDark: Float = 0.54f,
    val faceSaturationLight: Float = 1.20f,
    val faceSaturationDark: Float = 1.30f,
    val faceBlackLight: Float = 0.40f,
    val faceBlackDark: Float = 0.125f,
    val faceWhiteLight: Float = 1.03f,
    val faceWhiteDark: Float = 1.125f,
    val faceWhiteFillLight: Float = 0.20f,
    val faceLumaRollOffDarkRegular: Float = 0.40f,
    val faceLumaRollOffDarkThick: Float = 0.65f,
    val allowAdaptiveLumaSampling: Boolean = false,
    val thickRefractionHeight: Dp = refractionHeight,
    val thickRefractionAmount: Dp = refractionAmount,
    val faceSaturationDarkThick: Float = faceSaturationDark,
    val faceBlackDarkThick: Float = faceBlackDark,
    val faceWhiteDarkThick: Float = faceWhiteDark,
) {
    public companion object {
        public val Default: MochiGlassTuning = MochiGlassTuning()
    }
}

/**
 * CompositionLocal controlling [MochiGlassTuning] for all glass surfaces rendered by [MochiGlassSurface],
 * [MochiGlassCapsule], [MochiGlassBlobs], [MochiGlassGroup], and glass-styled controls.
 */
public val LocalMochiGlassTuning: ProvidableCompositionLocal<MochiGlassTuning> =
    staticCompositionLocalOf { MochiGlassTuning.Default }
