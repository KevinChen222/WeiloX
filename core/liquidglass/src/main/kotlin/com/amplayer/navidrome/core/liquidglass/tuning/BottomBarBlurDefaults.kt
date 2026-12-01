package com.amplayer.navidrome.core.liquidglass.tuning

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * User-configurable Liquid Glass blur defaults and safety bounds for bottom chrome surfaces
 * (TabBar capsule, circular Search button, MiniPlayer capsule, and UnifiedMiniPlayerHost morph).
 */
object BottomBarBlurDefaults {
    const val DEFAULT_RADIUS_DP: Float = 10f
    const val MIN_RADIUS_DP: Float = 0f
    const val MAX_RADIUS_DP: Float = 32f
    const val BLUR_DISABLE_THRESHOLD_DP: Float = 0.5f

    fun clampRadiusDp(radiusDp: Float): Float {
        if (!radiusDp.isFinite()) return DEFAULT_RADIUS_DP
        return radiusDp.coerceIn(MIN_RADIUS_DP, MAX_RADIUS_DP)
    }

    /**
     * Resolves the effective blur radius passed into Liquid Glass backdrop surfaces for bottom
     * chrome. Values `<= 0.5f` dp collapse cleanly to `0.dp` so blur is skipped without risking
     * an invalid RenderEffect radius.
     */
    fun resolveEffectiveBlurDp(requestedRadiusDp: Float): Dp {
        val clamped = clampRadiusDp(requestedRadiusDp)
        if (clamped <= BLUR_DISABLE_THRESHOLD_DP) return 0.dp
        return clamped.dp
    }

    /**
     * Resolves the floating TabBar lens blur radius proportionally to the user's bottom-bar blur
     * setting (`3 dp` resting / `1 dp` active at default `10 dp`), collapsing cleanly to `0f` when
     * bottom-bar blur is disabled.
     */
    fun resolveTabLensBlurDp(
        requestedRadiusDp: Float,
        liquidIntensity: Float,
    ): Float {
        val clamped = clampRadiusDp(requestedRadiusDp)
        if (clamped <= BLUR_DISABLE_THRESHOLD_DP) return 0f
        val scale = (clamped / DEFAULT_RADIUS_DP).coerceIn(0f, 1.5f)
        val restBlur = 3f * scale
        val activeBlur = 1f * scale
        val t = if (liquidIntensity.isFinite()) liquidIntensity.coerceIn(0f, 1f) else 0f
        val resolved = restBlur + (activeBlur - restBlur) * t
        return if (resolved <= BLUR_DISABLE_THRESHOLD_DP) 0f else resolved
    }
}
