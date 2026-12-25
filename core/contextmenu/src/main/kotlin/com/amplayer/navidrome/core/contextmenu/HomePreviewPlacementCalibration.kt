package com.amplayer.navidrome.core.contextmenu

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

internal const val HOME_PREVIEW_REFERENCE_WIDTH_DP: Float = 420f
internal const val HOME_PREVIEW_WIDTH_RATIO: Float = 356f / 420f
internal const val HOME_PREVIEW_MIN_WIDTH_DP: Float = 280f
internal const val HOME_PREVIEW_MAX_WIDTH_DP: Float = 396f
internal const val HOME_PREVIEW_TABLET_WIDTH_CAP_DP: Float = 460f
internal const val HOME_PREVIEW_ARTWORK_INSET_DP: Float = 16f
internal const val HOME_PREVIEW_FOOTER_HEIGHT_DP: Float = 73f
internal const val HOME_PREVIEW_MENU_GAP_DP: Float = 20f
internal const val HOME_PREVIEW_MENU_WIDTH_RATIO: Float = 250f / 356f
internal const val HOME_PREVIEW_MENU_MIN_WIDTH_DP: Float = 220f
internal const val HOME_PREVIEW_MENU_MAX_WIDTH_DP: Float = 280f
internal const val HOME_PREVIEW_DARK_SCRIM_ALPHA: Float = 0.46f
internal const val HOME_PREVIEW_LIGHT_SCRIM_ALPHA: Float = 0.23f
internal const val HOME_PREVIEW_PEAK_OVERSHOOT_Y_DP: Float = 6f
internal const val HOME_PREVIEW_PEAK_OVERSHOOT_SCALE: Float = 0.006f

/**
 * Calibrated floating preview geometry for Home square cards (`HOME_PROMINENT_SQUARE`):
 * - Outer preview frame: `~85% W` (`356.dp` on `420W`), clamped for tablets/landscape.
 * - Inner artwork: `16.dp` top/left/right inset (`324.dp` cover on `420W`, `1.91x` original `170.dp`).
 * - Footer: `73.dp` two-line left-aligned title & artist aligned to cover left edge.
 * - Detached menu: `20.dp` gap below preview, `~70%` preview width (`250.dp` on `420W`).
 */
@Immutable
data class HomeProminentPreviewSpec(
    val previewWidthDp: Dp,
    val coverSizeDp: Dp,
    val artworkInsetDp: Dp,
    val footerHeightDp: Dp,
    val menuGapDp: Dp,
    val menuWidthDp: Dp,
    val scrimAlpha: Float,
)

/**
 * Draw-phase launch calibration delta applied during opening flight so the preview starts from the
 * live lifted pre-launch scale (no shrink back to 1.0x), settles with a subtle upward Y overshoot
 * (~6dp) and ~0.6% scale settle with zero second bounce, and returns to exact 1.0x resting bounds
 * on dismiss.
 */
@Immutable
data class HomePreviewLaunchMotionDelta(
    val scaleMultiplier: Float = 1f,
    val extraTranslationYDp: Float = 0f,
)

private fun calibrationSmoothstep(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * Computes calibrated [HomeProminentPreviewSpec] dimensions from available viewport width/height.
 */
fun computeHomeProminentPreviewSpec(
    availableWidthDp: Float,
    availableHeightDp: Float = 0f,
    isDarkSurface: Boolean = false,
): HomeProminentPreviewSpec {
    val safeWidthDp = if (availableWidthDp.isFinite() && availableWidthDp > 1f) {
        availableWidthDp
    } else {
        HOME_PREVIEW_REFERENCE_WIDTH_DP
    }
    val effectiveWidthDp = min(safeWidthDp, HOME_PREVIEW_TABLET_WIDTH_CAP_DP)
    val maxWidthInsideMargins = (safeWidthDp - 32f).coerceAtLeast(180f)
    var previewWidth = (effectiveWidthDp * HOME_PREVIEW_WIDTH_RATIO)
        .roundToInt()
        .toFloat()
        .coerceIn(
            min(HOME_PREVIEW_MIN_WIDTH_DP, maxWidthInsideMargins),
            min(HOME_PREVIEW_MAX_WIDTH_DP, maxWidthInsideMargins),
        )
    if (availableHeightDp.isFinite() && availableHeightDp in 240f..680f) {
        val maxPreviewTotalH = (availableHeightDp - 140f) * 0.54f
        val maxSquareFromHeight = (maxPreviewTotalH - HOME_PREVIEW_FOOTER_HEIGHT_DP).coerceAtLeast(200f)
        previewWidth = min(previewWidth, maxSquareFromHeight)
    }
    val coverSize = (previewWidth - 2f * HOME_PREVIEW_ARTWORK_INSET_DP).coerceAtLeast(120f)
    val menuWidth = (previewWidth * HOME_PREVIEW_MENU_WIDTH_RATIO)
        .roundToInt()
        .toFloat()
        .coerceIn(
            min(HOME_PREVIEW_MENU_MIN_WIDTH_DP, previewWidth),
            min(HOME_PREVIEW_MENU_MAX_WIDTH_DP, previewWidth),
        )
    return HomeProminentPreviewSpec(
        previewWidthDp = previewWidth.dp,
        coverSizeDp = coverSize.dp,
        artworkInsetDp = HOME_PREVIEW_ARTWORK_INSET_DP.dp,
        footerHeightDp = HOME_PREVIEW_FOOTER_HEIGHT_DP.dp,
        menuGapDp = HOME_PREVIEW_MENU_GAP_DP.dp,
        menuWidthDp = menuWidth.dp,
        scrimAlpha = if (isDarkSurface) HOME_PREVIEW_DARK_SCRIM_ALPHA else HOME_PREVIEW_LIGHT_SCRIM_ALPHA,
    )
}

/**
 * Resolves the live lifted start scale ratio from [restingBounds] -> [liftedBounds] when provided,
 * falling back to [explicitOpenStartScale].
 */
fun resolveHomePreviewOpenStartScale(
    restingBounds: Rect?,
    liftedBounds: Rect?,
    explicitOpenStartScale: Float,
): Float {
    if (restingBounds != null &&
        liftedBounds != null &&
        !restingBounds.isEmpty &&
        !liftedBounds.isEmpty &&
        restingBounds.width > 1f &&
        liftedBounds.width > 1f
    ) {
        val ratio = liftedBounds.width / restingBounds.width
        if (ratio.isFinite() && ratio > 1.001f) {
            return ratio.coerceIn(1f, 1.15f)
        }
    }
    return if (explicitOpenStartScale.isFinite() && explicitOpenStartScale > 0.5f) {
        explicitOpenStartScale.coerceIn(0.85f, 1.15f)
    } else {
        1f
    }
}

/**
 * Computes draw-phase handoff scale & subtle Y-overshoot calibration during opening flight.
 * Always returns identity `(1f, 0f)` while closing so return lands cleanly at resting bounds.
 */
fun computeHomePreviewLaunchMotionDelta(
    flightProgress: Float,
    isOpening: Boolean,
    openStartScale: Float,
    enableProminentOvershoot: Boolean = true,
): HomePreviewLaunchMotionDelta {
    if (!isOpening || !flightProgress.isFinite()) {
        return HomePreviewLaunchMotionDelta()
    }
    val p = flightProgress.coerceIn(0f, 1f)
    val liftCompensation = if (openStartScale.isFinite() && openStartScale > 1.001f) {
        val clampedStart = openStartScale.coerceIn(1f, 1.15f)
        val release = calibrationSmoothstep(0f, 0.40f, p)
        clampedStart + (1f - clampedStart) * release
    } else {
        1f
    }
    if (!enableProminentOvershoot || p <= 0.35f || p >= 0.999f) {
        return HomePreviewLaunchMotionDelta(
            scaleMultiplier = liftCompensation,
            extraTranslationYDp = 0f,
        )
    }
    // Single smooth half-sine overshoot lobe peaking near flightProgress ~0.72, zero second bounce.
    val u = ((p - 0.35f) / 0.65f).coerceIn(0f, 1f)
    val lobe = sin(u * PI).toFloat().coerceAtLeast(0f)
    val smoothLobe = lobe * lobe
    return HomePreviewLaunchMotionDelta(
        scaleMultiplier = liftCompensation * (1f + HOME_PREVIEW_PEAK_OVERSHOOT_SCALE * smoothLobe),
        extraTranslationYDp = -HOME_PREVIEW_PEAK_OVERSHOOT_Y_DP * smoothLobe,
    )
}
