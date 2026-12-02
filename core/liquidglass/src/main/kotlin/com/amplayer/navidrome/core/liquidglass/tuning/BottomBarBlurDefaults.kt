package com.amplayer.navidrome.core.liquidglass.tuning

/**
 * Fixed 4dp Liquid Glass blur baseline and continuous TabBar sliding-lens blur curve.
 */
object BottomBarBlurDefaults {
    const val UNIFIED_BLUR_RADIUS_DP: Float = 4f
    const val TAB_LENS_REST_BLUR_DP: Float = 1.2f
    const val TAB_LENS_ACTIVE_BLUR_DP: Float = 0f

    /**
     * Resolves the floating TabBar sliding-lens blur radius on the fixed 4dp dock baseline,
     * interpolating continuously from [TAB_LENS_REST_BLUR_DP] (`1.2 dp`) at rest
     * (`activeProgress = 0f`) to [TAB_LENS_ACTIVE_BLUR_DP] (`0 dp`) at full press/glide
     * (`activeProgress = 1f`) with zero hard cutoff jump.
     */
    fun resolveTabLensBlurDp(activeProgress: Float): Float {
        val t = if (activeProgress.isFinite()) activeProgress.coerceIn(0f, 1f) else 0f
        return TAB_LENS_REST_BLUR_DP + (TAB_LENS_ACTIVE_BLUR_DP - TAB_LENS_REST_BLUR_DP) * t
    }
}
