package com.amplayer.navidrome.ui.navigation

import kotlin.math.roundToInt

internal const val ROOT_FADE_DURATION_MS: Int = 320
internal const val ROOT_FADE_MIN_REVERSAL_DURATION_MS: Int = 75
internal const val ROOT_FADE_INCOMING_START_SCALE: Float = 0.985f
internal const val POP_STIFFNESS_SCALE: Float = 0.98f

/**
 * Returns true on a fresh [NavTransitionMode.PUSH] or [NavTransitionMode.POP] starting at `0f` so
 * [IosParallaxNavHost] waits one choreographer frame for the incoming/re-mounted route's initial
 * composition and measure pass before starting the spring clock.
 */
internal fun shouldDeferFirstFrameForPush(mode: NavTransitionMode, startProgress: Float): Boolean =
    (
        mode == NavTransitionMode.PUSH ||
            mode == NavTransitionMode.POP ||
            mode == NavTransitionMode.ANCHOR_EXPAND ||
            mode == NavTransitionMode.ANCHOR_COLLAPSE ||
            mode == NavTransitionMode.LIBRARY_TITLE_EXPAND ||
            mode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE
        ) &&
        startProgress.isFinite() &&
        startProgress <= 0.001f

/**
 * Shares Motion Lab's spring-time stretch with the anchor container transform:
 * `k' = k * f^2` preserves damping while stretching flight duration by `1 / f`.
 */
internal fun scaledStiffness(baseStiffness: Float, slowMotionFactor: Float): Float {
    val safeBase = if (baseStiffness.isFinite()) baseStiffness.coerceAtLeast(0.5f) else 0.5f
    val safeFactor = if (slowMotionFactor.isFinite()) slowMotionFactor.coerceIn(0.05f, 4f) else 1f
    return (safeBase * safeFactor * safeFactor).coerceAtLeast(0.5f)
}

/**
 * Calibrates [NavTransitionMode.POP] slide-back stiffness (`stiffness * 0.98`) so popping a
 * detail route feels nearly as crisp and responsive as pushing it.
 */
internal fun popTransitionStiffness(pushStiffness: Float): Float {
    val safePush = if (pushStiffness.isFinite()) pushStiffness.coerceAtLeast(1f) else 310f
    return (safePush * POP_STIFFNESS_SCALE).coerceAtLeast(0.5f)
}

/**
 * Keeps the outgoing root tab at full opacity underneath (`zIndex = 0f`) while the incoming opaque
 * tab fades `0f -> 1f` on top (`zIndex = 1f`), eliminating mid-transition transparency dips.
 */
internal fun rootFadeLayerAlpha(isActive: Boolean, progress: Float): Float =
    if (isActive) progress.coerceIn(0f, 1f) else 1f

/**
 * Subtle MeiloX-calibrated entrance scale (`0.985f -> 1f`) for the incoming root tab layer while
 * keeping the outgoing layer stationary underneath.
 */
internal fun rootFadeLayerScale(isActive: Boolean, progress: Float): Float =
    if (isActive) {
        val p = progress.coerceIn(0f, 1f)
        ROOT_FADE_INCOMING_START_SCALE + (1f - ROOT_FADE_INCOMING_START_SCALE) * p
    } else {
        1f
    }

internal fun rootFadeDurationMillis(startProgress: Float): Int {
    val remaining = (1f - startProgress.coerceIn(0f, 1f))
    return (ROOT_FADE_DURATION_MS * remaining)
        .roundToInt()
        .coerceIn(ROOT_FADE_MIN_REVERSAL_DURATION_MS, ROOT_FADE_DURATION_MS)
}
