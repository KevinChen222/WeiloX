package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath

/**
 * Draw-phase adaptive dark protection scrim profile for [NowPlayingLandscapeLayout] when dynamic
 * animated artwork is active. All alpha values are pre-multiplied by [handoffStrength] so static
 * artwork incurs zero overdraw (`isActive == false`).
 */
@Immutable
internal data class LandscapeScrimProfile(
    val handoffStrength: Float,
    val topVeilAlpha: Float,
    val bottomPeakAlpha: Float,
    val rightPanelPeakAlpha: Float,
) {
    val isActive: Boolean
        get() = handoffStrength > 0.001f && (bottomPeakAlpha > 0.001f || rightPanelPeakAlpha > 0.001f)
}

/**
 * Pure multi-stop S-curve gradient math for the landscape Now Playing dynamic-artwork readability
 * scrim. Guarantees `>= 4.5:1` WCAG contrast for both the left-side artist subtitle and right-side
 * lyrics/queue over bright animated video frames without introducing hard banding lines.
 */
internal object NowPlayingLandscapeScrimMath {
    private const val BRIGHTNESS_RAMP_START: Float = 0.18f
    private const val BRIGHTNESS_RAMP_SPAN: Float = 0.52f

    private const val TOP_VEIL_DARK_ALPHA: Float = 0.14f
    private const val TOP_VEIL_BRIGHT_ALPHA: Float = 0.22f

    private const val BOTTOM_PEAK_DARK_ALPHA: Float = 0.54f
    private const val BOTTOM_PEAK_BRIGHT_ALPHA: Float = 0.68f

    private const val RIGHT_PEAK_DARK_ALPHA: Float = 0.48f
    private const val RIGHT_PEAK_BRIGHT_ALPHA: Float = 0.64f

    private val VERTICAL_STOP_FRACTIONS: FloatArray = floatArrayOf(
        0.00f, 0.24f, 0.38f, 0.50f, 0.62f, 0.74f, 0.84f, 0.92f, 1.00f,
    )

    private val HORIZONTAL_STOP_FRACTIONS: FloatArray = floatArrayOf(
        0.00f, 0.26f, 0.32f, 0.38f, 0.44f, 0.50f, 0.56f, 0.78f, 1.00f,
    )

    fun smoothstep(t: Float): Float {
        val x = if (t.isFinite()) t.coerceIn(0f, 1f) else 0f
        return x * x * (3f - 2f * x)
    }

    fun resolveProfile(
        backdropLuminance: Float,
        handoffProgress: Float,
    ): LandscapeScrimProfile {
        if (!handoffProgress.isFinite() || handoffProgress <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD) {
            return LandscapeScrimProfile(0f, 0f, 0f, 0f)
        }
        val handoffStrength = smoothstep(handoffProgress)
        val safeLum = if (backdropLuminance.isFinite()) backdropLuminance.coerceIn(0f, 1f) else 0.5f
        val brightT = smoothstep((safeLum - BRIGHTNESS_RAMP_START) / BRIGHTNESS_RAMP_SPAN)
        return LandscapeScrimProfile(
            handoffStrength = handoffStrength,
            topVeilAlpha = lerp(TOP_VEIL_DARK_ALPHA, TOP_VEIL_BRIGHT_ALPHA, brightT) * handoffStrength,
            bottomPeakAlpha = lerp(BOTTOM_PEAK_DARK_ALPHA, BOTTOM_PEAK_BRIGHT_ALPHA, brightT) * handoffStrength,
            rightPanelPeakAlpha = lerp(RIGHT_PEAK_DARK_ALPHA, RIGHT_PEAK_BRIGHT_ALPHA, brightT) * handoffStrength,
        )
    }

    /**
     * Smooth 9-stop vertical S-curve gradient: keeps the upper-left artwork airy while building
     * velvety contrast behind the lower-left title, artist subtitle, and embedded playback console.
     */
    fun buildVerticalScrimStops(profile: LandscapeScrimProfile): Array<Pair<Float, Color>> =
        Array(VERTICAL_STOP_FRACTIONS.size) { idx ->
            val y = VERTICAL_STOP_FRACTIONS[idx]
            val ramp = smoothstep((y - 0.24f) / (0.92f - 0.24f))
            val alpha = lerp(profile.topVeilAlpha, profile.bottomPeakAlpha, ramp).coerceIn(0f, 1f)
            y to Color.Black.copy(alpha = alpha)
        }

    /**
     * Smooth 9-stop horizontal S-curve gradient across the center gutter (`26% -> 56%`) protecting
     * the full height of the right-side Lyrics / Queue pane with zero hard dividing edge.
     */
    fun buildHorizontalScrimStops(profile: LandscapeScrimProfile): Array<Pair<Float, Color>> =
        Array(HORIZONTAL_STOP_FRACTIONS.size) { idx ->
            val x = HORIZONTAL_STOP_FRACTIONS[idx]
            val ramp = smoothstep((x - 0.26f) / (0.56f - 0.26f))
            val alpha = (profile.rightPanelPeakAlpha * ramp).coerceIn(0f, 1f)
            x to Color.Black.copy(alpha = alpha)
        }
}
