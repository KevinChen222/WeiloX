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
    val regularBlurRadius: Dp = 6.dp,
    val thickBlurRadius: Dp = 10.dp,
    val frostedBlurRadius: Dp = 12.dp,
    val refractionHeight: Dp = 10.dp,
    val refractionAmount: Dp = 20.dp,
    val depthEffect: Boolean = true,
    val chromaticAberration: Boolean = false,
    val vibrancy: Boolean = true,
    val highlightWidth: Dp = 0.75.dp,
    val highlightBlurRadius: Dp = 0.55.dp,
    val highlightAlpha: Float = 0.32f,
    val highlightColorAlphaLight: Float = 0.56f,
    val highlightColorAlphaDark: Float = 0.44f,
    val highlightAngle: Float = 45f,
    val highlightFalloff: Float = 1.15f,
    val shadowRadius: Dp = 12.dp,
    val shadowAlphaLight: Float = 0.12f,
    val shadowAlphaDark: Float = 0.22f,
    val pressHighlightScale: Float = 0.45f,
    val regularTintAlphaLight: Float = 0.24f,
    val regularTintAlphaDark: Float = 0.24f,
    val thickTintAlphaLight: Float = 0.62f,
    val thickTintAlphaDark: Float = 0.56f,
    val frostedTintAlphaLight: Float = 0.44f,
    val frostedTintAlphaDark: Float = 0.42f,
    val allowAdaptiveLumaSampling: Boolean = false,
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
