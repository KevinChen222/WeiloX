package com.amplayer.navidrome.core.designsystem.components

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.R
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.designsystem.motion.AmSheetReboundPhysics
import com.amplayer.navidrome.core.designsystem.motion.MiniPlayerLandingRebound
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.liquidglass.optics.BackdropSampleRegion
import com.amplayer.navidrome.core.liquidglass.optics.BackdropSurfaceVeil
import com.amplayer.navidrome.core.liquidglass.optics.BackdropTransitionPreviewState
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tanh
import ui.feice.mochi.effect.elastic.MochiFollowSpring
import ui.feice.mochi.effect.elastic.rubberBand

/**
 * Propagates the exact bottom safe-clearance height occupied by the floating TabBar + optional
 * floating MiniPlayer + system navigation bar insets so inner scrolling lists pad their last item
 * cleanly above the frosted glass bottom chrome (`APPLE_MUSIC_UI_SPEC.md` §1.4).
 */
val LocalAmBottomChromePadding: ProvidableCompositionLocal<Dp> = compositionLocalOf { 0.dp }

/**
 * Primary top-level Apple Music navigation tabs (iOS 26 split layout: left pill hosts
 * [LISTEN_NOW] & [LIBRARY]; right standalone glass circle hosts [SEARCH]).
 */
@Immutable
enum class AmTabDestination(
    val label: String,
    @param:StringRes val labelRes: Int,
    val testTag: String,
) {
    LISTEN_NOW(label = "Home", labelRes = R.string.am_tab_listen_now, testTag = "tab_listen_now"),
    LIBRARY(label = "Library", labelRes = R.string.am_tab_library, testTag = "tab_library"),
    SEARCH(label = "Search", labelRes = R.string.am_tab_search, testTag = "tab_search"),
}

/**
 * Immutable render state snapshot for floating MiniPlayer chrome.
 */
@Immutable
internal data class AmMiniPlayerState(
    val title: String,
    val artist: String,
    val coverRequest: SubsonicCoverRequest? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val hasNext: Boolean = true,
)

/**
 * Real-time liquid lens deformation output computed by [AmTabLensMath.computeLiquidDeformation].
 */
@Immutable
internal data class AmTabLensDeformation(
    val scaleX: Float,
    val scaleY: Float,
    val highlightBoost: Float,
)

/**
 * Elastic omnidirectional response output for the outer tab capsule container computed by
 * [AmTabLensMath.computeContainerCoupling] when the user presses or drags in any direction.
 */
@Immutable
internal data class AmTabContainerDeformation(
    val translationXPx: Float,
    val scaleX: Float,
    val scaleY: Float,
    val translationYPx: Float = 0f,
)

/**
 * Dual-spring leading/trailing indicator geometry aligned with Mochi `TabBarState`:
 * elongates the active lens smoothly across `[min(head, back), max(head, back)]` while applying
 * volume-preserving cross-axis thinning (`<= 16%`) during fast tab transitions.
 */
@Immutable
internal data class AmTabTrailIndicatorGeometry(
    val centerProgress: Float,
    val widthMultiplier: Float,
    val heightThinningScale: Float,
    val trailSpan: Float,
)

/**
 * Pure Kotlin snapshot of the dual-spring leading/trailing tab indicator state.
 */
@Immutable
internal data class AmTabDualSpringSnapshot(
    val pos: Float,
    val tail: Float,
    val velocity: Float,
    val isAtRest: Boolean,
)

/**
 * Calibrated active tab lens & resting mask fill tokens adapting to both theme polarity and the
 * live luminance/color-depth of the real content behind the dock:
 * - Over bright/white backgrounds (`backdropDarkness -> 0f`), renders a crisp dark-neutral
 *   translucent mask pill so the active indicator maintains clean contrast without glare.
 * - Over dark/colorful imagery (`backdropDarkness -> 1f`), lifts smoothly to a luminous translucent
 *   mask pill so the indicator never disappears into dark artwork showing through the glass.
 */
@Immutable
internal data class AmTabLensSurfaceTokens(
    val fillColor: Color,
    val liveFillAlpha: Float,
    val fallbackTopAlpha: Float,
    val fallbackBottomAlpha: Float,
    val brandTintAlpha: Float,
    val restingBorderColor: Color = Color.Transparent,
)

internal fun resolveTabLensSurfaceTokens(
    isDark: Boolean,
    liquidIntensity: Float,
    backdropDarkness: Float = if (isDark) 1f else 0f,
): AmTabLensSurfaceTokens {
    val liquid = if (liquidIntensity.isFinite()) liquidIntensity.coerceIn(0f, 1f) else 0f
    val darkness = if (backdropDarkness.isFinite()) {
        backdropDarkness.coerceIn(0f, 1f)
    } else if (isDark) {
        1f
    } else {
        0f
    }
    return if (isDark) {
        // Dark theme over dark content (darkness = 1f) vs bright/white artwork (darkness = 0f).
        // Resting mask is pure neutral translucent lift; active lens clears to crystal glass.
        val overDark = AmTabLensSurfaceTokens(
            fillColor = Color(0xFFE5E5EA),
            liveFillAlpha = lerp(0.16f, 0.04f, liquid),
            fallbackTopAlpha = lerp(0.17f, 0.22f, liquid),
            fallbackBottomAlpha = lerp(0.10f, 0.14f, liquid),
            brandTintAlpha = 0f,
            restingBorderColor = Color.White.copy(alpha = 0.04f),
        )
        val overBright = AmTabLensSurfaceTokens(
            fillColor = Color(0xFF0E0E12),
            liveFillAlpha = lerp(0.24f, 0.08f, liquid),
            fallbackTopAlpha = lerp(0.26f, 0.18f, liquid),
            fallbackBottomAlpha = lerp(0.20f, 0.12f, liquid),
            brandTintAlpha = 0f,
            restingBorderColor = Color.White.copy(alpha = 0.10f),
        )
        if (darkness >= 0.999f) overDark
        else if (darkness <= 0.001f) overBright
        else lerpTabLensSurfaceTokens(overBright, overDark, darkness)
    } else {
        // Light theme over bright/white page (darkness = 0f) vs dark/colorful imagery (darkness = 1f)
        val overBright = AmTabLensSurfaceTokens(
            fillColor = Color(0xFF1C1C22),
            liveFillAlpha = lerp(0.115f, 0.045f, liquid),
            fallbackTopAlpha = lerp(0.105f, 0.135f, liquid),
            fallbackBottomAlpha = lerp(0.135f, 0.165f, liquid),
            brandTintAlpha = 0f,
            restingBorderColor = Color.Black.copy(alpha = 0.03f),
        )
        val overDark = AmTabLensSurfaceTokens(
            fillColor = Color(0xFFFFFFFF),
            liveFillAlpha = lerp(0.24f, 0.06f, liquid),
            fallbackTopAlpha = lerp(0.26f, 0.20f, liquid),
            fallbackBottomAlpha = lerp(0.18f, 0.12f, liquid),
            brandTintAlpha = 0f,
            restingBorderColor = Color.White.copy(alpha = 0.14f),
        )
        if (darkness <= 0.001f) overBright
        else if (darkness >= 0.999f) overDark
        else lerpTabLensSurfaceTokens(overBright, overDark, darkness)
    }
}

private fun lerpTabLensSurfaceTokens(
    start: AmTabLensSurfaceTokens,
    stop: AmTabLensSurfaceTokens,
    fraction: Float,
): AmTabLensSurfaceTokens = AmTabLensSurfaceTokens(
    fillColor = lerpColor(start.fillColor, stop.fillColor, fraction),
    liveFillAlpha = lerp(start.liveFillAlpha, stop.liveFillAlpha, fraction),
    fallbackTopAlpha = lerp(start.fallbackTopAlpha, stop.fallbackTopAlpha, fraction),
    fallbackBottomAlpha = lerp(start.fallbackBottomAlpha, stop.fallbackBottomAlpha, fraction),
    brandTintAlpha = lerp(start.brandTintAlpha, stop.brandTintAlpha, fraction),
    restingBorderColor = lerpColor(start.restingBorderColor, stop.restingBorderColor, fraction),
)

/**
 * Frame-accurate melt state for MiniPlayer text, controls, and artwork as the Now Playing sheet
 * begins expanding from the bottom dock.
 */
@Immutable
data class AmMiniPlayerExpandMelt(
    val alpha: Float,
    val blurDp: Float,
    val hideArtwork: Boolean,
)

/**
 * Sheet expand progress threshold above which the MiniPlayer's permanent thumbnail hides so the
 * pixel-aligned shared morphing cover takes over cleanly. Keeping the MiniPlayer cover visible
 * down to `p <= 0.003f` while the overlay shared cover stays mounted down to `p > 0.001f` provides
 * a zero-flash overlap handoff on collapse completion and avoids 1-frame composition lag.
 */
internal const val MINI_ARTWORK_HIDE_PROGRESS_THRESHOLD: Float = 0.003f

/**
 * Normalizes any MiniPlayer cover request to [CoverArtTier.THUMBNAIL_240] so it hits the exact
 * shared memory cache key without re-decoding.
 */
fun resolveMiniPlayerCoverRequest(request: SubsonicCoverRequest?): SubsonicCoverRequest? =
    request?.let { if (it.tier == CoverArtTier.THUMBNAIL_240) it else it.copy(tier = CoverArtTier.THUMBNAIL_240) }

fun computeMiniPlayerExpandMelt(
    sheetExpandProgress: Float,
    hideMiniArtworkForSharedTransition: Boolean = false,
    fadeEndProgress: Float = 0.18f,
    maxBlurDp: Float = 10f,
): AmMiniPlayerExpandMelt {
    val safeP = if (sheetExpandProgress.isFinite()) sheetExpandProgress.coerceIn(0f, 1f) else 0f
    // Drive thumbnail visibility strictly from the live draw-phase sheet expand progress with a
    // tiny safe overlap band (`<= 0.003f`), ignoring composition-lagged visibility booleans at rest.
    val hideArtwork = safeP > MINI_ARTWORK_HIDE_PROGRESS_THRESHOLD
    if (safeP <= 0.0001f) {
        return AmMiniPlayerExpandMelt(
            alpha = 1f,
            blurDp = 0f,
            hideArtwork = hideArtwork,
        )
    }
    val t = (safeP / fadeEndProgress.coerceAtLeast(0.01f)).coerceIn(0f, 1f)
    return AmMiniPlayerExpandMelt(
        alpha = (1f - t).coerceIn(0f, 1f),
        blurDp = t * maxBlurDp.coerceAtLeast(0f),
        hideArtwork = hideArtwork,
    )
}

/**
 * Pure Kotlin math backing the iOS 26 Liquid Glass TabBar sliding lens indicator and outer capsule
 * omnidirectional elastic coupling:
 * - Maps pointer coordinates to continuous progress with subtle logarithmic edge rubber-banding.
 * - Resolves midpoint threshold crossings to discrete tab indices.
 * - Computes press magnification (`~1.07f`) + velocity-driven liquid horizontal stretch.
 * - Couples the outer capsule container with generous omnidirectional press swell (`~1.085f`),
 *   damped X + Y translation toward the finger, and directional stretch along the drag vector.
 */
@Immutable
internal object AmTabLensMath {
    const val DEFAULT_PRESS_SCALE: Float = 1.07f
    const val DEFAULT_MAX_STRETCH: Float = 0.11f
    const val DEFAULT_MAX_OVERSCROLL: Float = 0.08f
    const val DEFAULT_CONTAINER_PRESS_SCALE: Float = 1.085f
    const val DEFAULT_CONTAINER_MAX_DRAG_STRETCH: Float = 0.045f

    // Mochi TabBarState dual-spring trail & rubberband tokens
    const val TAB_TRAIL_FRACTION: Float = 0.55f
    const val TAB_MAX_CROSS_AXIS_THINNING: Float = 0.16f
    const val TAB_ENDPOINT_RUBBERBAND_MAX: Float = 0.35f
    const val TAB_TRACK_MAX_FOLLOW_X_DP: Float = 4f
    const val TAB_TRACK_MAX_FOLLOW_Y_DP: Float = 2f
    const val TAB_PRIMARY_RESPONSE_SEC: Float = 0.42f
    const val TAB_PRIMARY_DAMPING: Float = 0.72f
    const val TAB_PRIMARY_HELD_RESPONSE_SEC: Float = 0.22f
    const val TAB_PRIMARY_HELD_DAMPING: Float = 0.86f
    const val TAB_TRAIL_RESPONSE_SEC: Float = 0.24f
    const val TAB_TRAIL_DAMPING: Float = 0.90f
    const val TAB_TRAIL_HELD_RESPONSE_SEC: Float = 0.16f
    const val TAB_TRAIL_HELD_DAMPING: Float = 0.90f

    /**
     * Computes omnidirectional elastic coupling for the outer tab capsule bar so pressing swells
     * it generously in all directions and dragging along X, Y, or diagonally pulls and stretches
     * the capsule smoothly toward the finger.
     */
    fun computeContainerCoupling(
        dragDeltaPx: Float,
        containerWidthPx: Float,
        pressFraction: Float,
        maxTranslationXPx: Float,
        pressScale: Float = DEFAULT_CONTAINER_PRESS_SCALE,
        maxDragStretch: Float = DEFAULT_CONTAINER_MAX_DRAG_STRETCH,
        dragDyPx: Float = 0f,
        containerHeightPx: Float = containerWidthPx * 0.25f,
        maxTranslationYPx: Float = maxTranslationXPx * 0.6f,
    ): AmTabContainerDeformation {
        val safePress = if (pressFraction.isFinite()) pressFraction.coerceIn(0f, 1.15f) else 0f
        val safeDx = if (dragDeltaPx.isFinite()) dragDeltaPx else 0f
        val safeDy = if (dragDyPx.isFinite()) dragDyPx else 0f
        val safeMaxTx = if (maxTranslationXPx.isFinite()) maxTranslationXPx.coerceAtLeast(0f) else 0f
        val safeMaxTy = if (maxTranslationYPx.isFinite()) maxTranslationYPx.coerceAtLeast(0f) else 0f
        val safeWidth = if (containerWidthPx.isFinite() && containerWidthPx > 1f) containerWidthPx else 0f
        val safeHeight = if (containerHeightPx.isFinite() && containerHeightPx > 1f) {
            containerHeightPx
        } else {
            safeWidth * 0.25f
        }

        val normalizedPullX = if (safeWidth > 0f && abs(safeDx) > 0.01f) {
            tanh((safeDx / (safeWidth * 0.40f)).toDouble()).toFloat().coerceIn(-1f, 1f)
        } else {
            0f
        }
        val normalizedPullY = if (safeHeight > 0f && abs(safeDy) > 0.01f) {
            tanh((safeDy / (safeHeight * 1.15f)).toDouble()).toFloat().coerceIn(-1f, 1f)
        } else {
            0f
        }
        val translationXPx = safeMaxTx * normalizedPullX
        val translationYPx = safeMaxTy * normalizedPullY
        val pullX = abs(normalizedPullX)
        val pullY = abs(normalizedPullY)
        val baseScale = 1f + (pressScale - 1f) * safePress
        val safeStretch = maxDragStretch.coerceAtLeast(0f)
        val stretchX = safeStretch * (pullX - 0.25f * pullY * (1f - pullX))
        val stretchY = safeStretch * (pullY - 0.30f * pullX * (1f - pullY))
        val scaleX = baseScale * (1f + stretchX)
        val scaleY = baseScale * (1f + stretchY)
        return AmTabContainerDeformation(
            translationXPx = translationXPx,
            scaleX = scaleX,
            scaleY = scaleY,
            translationYPx = translationYPx,
        )
    }

    /**
     * Resolves continuous lens progress (e.g., `0f` = first tab, `1f` = second tab) to the
     * nearest discrete index in `0 until tabCount`.
     */
    fun resolveTargetIndex(progress: Float, tabCount: Int): Int {
        if (tabCount <= 1 || !progress.isFinite()) return 0
        return progress.roundToInt().coerceIn(0, tabCount - 1)
    }

    /**
     * Maps horizontal pointer X inside the tab capsule to continuous lens progress where each tab
     * slot center maps cleanly to its integer index (`0f`, `1f`, ...) and dragging past either end
     * yields bounded logarithmic overscroll within `[-maxOverscroll, (tabCount - 1) + maxOverscroll]`.
     */
    fun computeDragProgress(
        pointerX: Float,
        containerWidthPx: Float,
        tabCount: Int,
        horizontalPaddingPx: Float = 0f,
        maxOverscroll: Float = DEFAULT_MAX_OVERSCROLL,
    ): Float {
        if (tabCount <= 1 || !pointerX.isFinite() || !containerWidthPx.isFinite()) return 0f
        val safePadding = horizontalPaddingPx.coerceAtLeast(0f)
        val usableWidth = containerWidthPx - safePadding * 2f
        if (usableWidth <= 1f) return 0f

        val slotWidth = usableWidth / tabCount.toFloat()
        val firstCenter = safePadding + slotWidth * 0.5f
        val raw = (pointerX - firstCenter) / slotWidth
        val maxIndex = (tabCount - 1).toFloat()
        if (raw in 0f..maxIndex) return raw

        val safeOverscroll = maxOverscroll.coerceAtLeast(0f)
        if (safeOverscroll == 0f) return raw.coerceIn(0f, maxIndex)

        return if (raw < 0f) {
            val over = -raw
            val damped = safeOverscroll * (1.0 - exp((-over / 0.5f).toDouble())).toFloat()
            -damped
        } else {
            val over = raw - maxIndex
            val damped = safeOverscroll * (1.0 - exp((-over / 0.5f).toDouble())).toFloat()
            maxIndex + damped
        }
    }

    /**
     * Computes organic horizontal liquid elongation & press swell for the sliding lens indicator.
     */
    fun computeLiquidDeformation(
        velocityTabsPerSec: Float,
        pressFraction: Float,
        maxStretch: Float = DEFAULT_MAX_STRETCH,
        pressScale: Float = DEFAULT_PRESS_SCALE,
        pressScaleY: Float = pressScale,
    ): AmTabLensDeformation {
        val safePress = if (pressFraction.isFinite()) pressFraction.coerceIn(0f, 1.18f) else 0f
        val safeVelocity = if (velocityTabsPerSec.isFinite()) abs(velocityTabsPerSec) else 0f
        val normalizedVel = (1.0 - exp((-safeVelocity / 5.5f).toDouble())).toFloat().coerceIn(0f, 1f)
        val stretch = maxStretch.coerceAtLeast(0f) * normalizedVel
        val baseScaleX = 1f + (pressScale - 1f) * safePress
        val baseScaleY = 1f + (pressScaleY - 1f) * safePress
        val scaleX = baseScaleX * (1f + stretch)
        val scaleY = baseScaleY * (1f - stretch * 0.42f)
        val highlightBoost = (safePress * 0.72f + normalizedVel * 0.28f).coerceIn(0f, 1f)
        return AmTabLensDeformation(
            scaleX = scaleX,
            scaleY = scaleY,
            highlightBoost = highlightBoost,
        )
    }

    /**
     * Maps horizontal pointer X inside the tab capsule to continuous progress using Mochi's
     * UIScrollView endpoint [rubberBand] (`maxOverscroll = 0.35f`) so dragging past either end
     * stretches smoothly with natural elastic resistance and stays strictly bounded.
     */
    fun computeRubberBandDragProgress(
        pointerX: Float,
        containerWidthPx: Float,
        tabCount: Int,
        horizontalPaddingPx: Float = 0f,
        maxOverscroll: Float = TAB_ENDPOINT_RUBBERBAND_MAX,
    ): Float {
        if (tabCount <= 1 || !pointerX.isFinite() || !containerWidthPx.isFinite()) return 0f
        val safePadding = horizontalPaddingPx.coerceAtLeast(0f)
        val usableWidth = containerWidthPx - safePadding * 2f
        if (usableWidth <= 1f) return 0f

        val slotWidth = usableWidth / tabCount.toFloat()
        val firstCenter = safePadding + slotWidth * 0.5f
        val raw = (pointerX - firstCenter) / slotWidth
        return applyEndpointRubberBand(raw, tabCount, maxOverscroll)
    }

    /**
     * Applies Mochi [rubberBand] (`dimension = 1f, max = 0.35f`) to continuous tab progress
     * beyond `[0f, tabCount - 1]`.
     */
    fun applyEndpointRubberBand(
        rawProgress: Float,
        tabCount: Int,
        maxOverscroll: Float = TAB_ENDPOINT_RUBBERBAND_MAX,
    ): Float {
        if (tabCount <= 1 || !rawProgress.isFinite()) return 0f
        val maxIndex = (tabCount - 1).toFloat()
        val clamped = rawProgress.coerceIn(0f, maxIndex)
        val overshoot = rawProgress - clamped
        if (overshoot == 0f) return clamped
        val safeMax = if (maxOverscroll.isFinite()) maxOverscroll.coerceAtLeast(0f) else TAB_ENDPOINT_RUBBERBAND_MAX
        if (safeMax == 0f) return clamped
        return clamped + rubberBand(overshoot, 1f, safeMax)
    }

    /**
     * Computes dual-spring leading/trailing capsule elongation (`trail = 0.55f`) and
     * volume-preserving cross-axis thinning (`<= 16%`) matching Mochi `TabBarState` /
     * `MochiSegmentedControl`.
     */
    fun computeTrailIndicatorGeometry(
        headPos: Float,
        tailPos: Float,
        trailFactor: Float = TAB_TRAIL_FRACTION,
        maxCrossAxisThinning: Float = TAB_MAX_CROSS_AXIS_THINNING,
        gel: Float = 0.6f,
    ): AmTabTrailIndicatorGeometry {
        val safeHead = if (headPos.isFinite()) headPos else 0f
        val safeTail = if (tailPos.isFinite()) tailPos else safeHead
        val safeTrail = if (trailFactor.isFinite()) trailFactor.coerceIn(0f, 1f) else TAB_TRAIL_FRACTION
        val safeThinCap = if (maxCrossAxisThinning.isFinite()) {
            maxCrossAxisThinning.coerceIn(0f, TAB_MAX_CROSS_AXIS_THINNING)
        } else {
            TAB_MAX_CROSS_AXIS_THINNING
        }
        val safeGel = if (gel.isFinite()) gel.coerceIn(0f, 1f) else 0.6f

        val back = lerp(safeHead, safeTail, safeTrail)
        val minEdge = min(safeHead, back)
        val maxEdge = max(safeHead, back)
        val span = abs(safeHead - back)
        val centerProgress = (minEdge + maxEdge) * 0.5f
        val widthMultiplier = (1f + span).coerceIn(1f, 1.85f)
        val smoothSpan = AmJellyPhysics.smoothstep((span / 1.2f).coerceIn(0f, 1f))
        val thinning = (safeThinCap * smoothSpan * (safeGel / 0.6f)).coerceIn(0f, TAB_MAX_CROSS_AXIS_THINNING)
        return AmTabTrailIndicatorGeometry(
            centerProgress = centerProgress,
            widthMultiplier = widthMultiplier,
            heightThinningScale = (1f - thinning).coerceIn(1f - TAB_MAX_CROSS_AXIS_THINNING, 1f),
            trailSpan = span,
        )
    }

    /**
     * Computes subtle rubber-banded outer track follow bounded strictly inside
     * `[-maxFollowXPx, +maxFollowXPx] x [-maxFollowYPx, +maxFollowYPx]` (default `<= 4dp x 2dp`).
     */
    fun computeSubtleTrackFollow(
        dragDxPx: Float,
        dragDyPx: Float,
        containerWidthPx: Float,
        containerHeightPx: Float,
        maxFollowXPx: Float,
        maxFollowYPx: Float,
    ): Offset {
        val safeDx = if (dragDxPx.isFinite()) dragDxPx else 0f
        val safeDy = if (dragDyPx.isFinite()) dragDyPx else 0f
        val safeW = if (containerWidthPx.isFinite() && containerWidthPx > 1f) containerWidthPx else 1f
        val safeH = if (containerHeightPx.isFinite() && containerHeightPx > 1f) containerHeightPx else 1f
        val safeMaxX = if (maxFollowXPx.isFinite()) maxFollowXPx.coerceAtLeast(0f) else 0f
        val safeMaxY = if (maxFollowYPx.isFinite()) maxFollowYPx.coerceAtLeast(0f) else 0f
        return Offset(
            x = rubberBand(safeDx, safeW, safeMaxX),
            y = rubberBand(safeDy, safeH * 4f, safeMaxY),
        )
    }

    /**
     * Continuous selection weight in `[0f, 1f]` for Normal <-> SemiBold label crossfade during
     * active tab motion.
     */
    fun computeTabLabelSelectionWeight(
        indicatorProgress: Float,
        tabIndex: Int,
    ): Float {
        if (!indicatorProgress.isFinite()) return 0f
        return (1f - abs(indicatorProgress - tabIndex.toFloat())).coerceIn(0f, 1f)
    }
}

/**
 * Pure Kotlin dual-spring tab indicator state matching Mochi `TabBarState`:
 * - Primary spring: `0.42s / 0.72` (held: `0.22s / 0.86`).
 * - Trailing ghost spring: `0.24s / 0.90` (held: `0.16s / 0.90`).
 * - Scales natural frequency cleanly with `JellyTimeScale` (`response / timeScale`) and collapses
 *   immediately to target under `reduceMotion = true` with zero overshoot.
 */
internal class AmTabDualSpringState(initialPos: Float = 0f) {
    private val primarySpring = MochiFollowSpring(
        response = AmTabLensMath.TAB_PRIMARY_RESPONSE_SEC,
        dampingRatio = AmTabLensMath.TAB_PRIMARY_DAMPING,
    )
    private val trailingSpring = MochiFollowSpring(
        response = AmTabLensMath.TAB_TRAIL_RESPONSE_SEC,
        dampingRatio = AmTabLensMath.TAB_TRAIL_DAMPING,
    )

    var pos: Float = if (initialPos.isFinite()) initialPos else 0f
        private set

    var tail: Float = pos
        private set

    var velocity: Float = 0f
        private set

    init {
        primarySpring.snapTo(Offset(pos, 0f))
        trailingSpring.snapTo(Offset(tail, 0f))
    }

    fun snapTo(value: Float) {
        val safe = if (value.isFinite()) value else 0f
        pos = safe
        tail = safe
        velocity = 0f
        primarySpring.snapTo(Offset(safe, 0f))
        trailingSpring.snapTo(Offset(safe, 0f))
    }

    fun isAtRest(target: Float): Boolean {
        val safeTarget = if (target.isFinite()) target else pos
        return abs(pos - safeTarget) < 0.001f &&
            abs(primarySpring.velocity.x) < 0.01f &&
            abs(tail - safeTarget) < 0.001f &&
            abs(trailingSpring.velocity.x) < 0.01f
    }

    fun step(
        target: Float,
        dtSeconds: Float,
        held: Boolean,
        timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE,
        reduceMotion: Boolean = false,
    ): AmTabDualSpringSnapshot {
        val safeTarget = if (target.isFinite()) target else pos
        if (reduceMotion) {
            snapTo(safeTarget)
            return AmTabDualSpringSnapshot(pos = pos, tail = tail, velocity = 0f, isAtRest = true)
        }
        val safeDt = if (dtSeconds.isFinite()) dtSeconds.coerceIn(0f, 0.05f) else 0f
        if (safeDt <= 0f) {
            return AmTabDualSpringSnapshot(pos = pos, tail = tail, velocity = velocity, isAtRest = isAtRest(safeTarget))
        }
        val scale = JellyTimeScale.clampTimeScale(timeScale)
        val scaledDt = (safeDt * scale).coerceAtLeast(0f)
        primarySpring.response = if (held) {
            AmTabLensMath.TAB_PRIMARY_HELD_RESPONSE_SEC
        } else {
            AmTabLensMath.TAB_PRIMARY_RESPONSE_SEC
        }
        primarySpring.dampingRatio = if (held) {
            AmTabLensMath.TAB_PRIMARY_HELD_DAMPING
        } else {
            AmTabLensMath.TAB_PRIMARY_DAMPING
        }
        trailingSpring.response = if (held) {
            AmTabLensMath.TAB_TRAIL_HELD_RESPONSE_SEC
        } else {
            AmTabLensMath.TAB_TRAIL_RESPONSE_SEC
        }
        trailingSpring.dampingRatio = if (held) {
            AmTabLensMath.TAB_TRAIL_HELD_DAMPING
        } else {
            AmTabLensMath.TAB_TRAIL_DAMPING
        }

        pos = primarySpring.step(Offset(safeTarget, 0f), scaledDt).x
        velocity = primarySpring.velocity.x * scale
        tail = trailingSpring.step(Offset(pos, 0f), scaledDt).x

        val settled = !held && isAtRest(safeTarget)
        if (settled) {
            snapTo(safeTarget)
        }
        return AmTabDualSpringSnapshot(
            pos = pos,
            tail = tail,
            velocity = velocity,
            isAtRest = settled,
        )
    }
}

/** Hold duration on the minimized left tab circle before expanding into live lens scrubbing. */
internal const val HOLD_TO_EXPAND_DELAY_MS: Long = 160L

/** Rightward slide threshold (dp) on the minimized left tab circle to expand immediately. */
internal const val SLIDE_TO_EXPAND_THRESHOLD_DP: Float = 10f

/** Calm, graceful spring parameters for expanding the minimized tab circle into the full capsule. */
internal const val DOCK_CAPSULE_EXPAND_DAMPING: Float = 0.84f
internal const val DOCK_CAPSULE_EXPAND_STIFFNESS: Float = 145f

/**
 * Critically damped release spring for the tab lens `pressProgress` channel (`1f -> 0f`) so
 * finger release settles monotonically (~220ms) with zero negative undershoot and zero delayed
 * positive bounce back across the optical lens rest threshold.
 */
internal const val DOCK_PRESS_RELEASE_DAMPING: Float = 1.0f
internal const val DOCK_PRESS_RELEASE_STIFFNESS: Float = 220f

/** Responsive spring attack for engaging the refractive dock tab lens on press down. */
internal const val DOCK_LENS_ENGAGE_ATTACK_DAMPING: Float = 0.62f
internal const val DOCK_LENS_ENGAGE_ATTACK_STIFFNESS: Float = 420f

/**
 * Short-tap bloom parameters ensuring brief finger taps (where `ACTION_UP` arrives before the
 * press-down spring crosses full optical lens engagement) complete a crisp crystal-glass pulse
 * before decaying monotonically back to the resting translucent capsule mask.
 */
internal const val DOCK_TAP_LENS_PULSE_THRESHOLD: Float = 0.72f
internal const val DOCK_TAP_LENS_PULSE_PEAK: Float = 0.88f
internal const val DOCK_TAP_LENS_PULSE_DURATION_MS: Int = 65

/** Calibrated subtle outer dock capsule press swell (193/185 = 1.043x in reference video). */
internal const val DOCK_CONTAINER_PRESS_SCALE: Float = 1.045f

/**
 * Returns `true` when pointer down on the primary dock capsule should immediately engage the
 * refractive liquid-glass tab lens (expanded two-tab capsule only; collapsed single-icon states
 * stay on their circular press highlight until expanded into live scrubbing).
 */
internal fun shouldEngageDockLensOnPointerDown(
    startedMinimized: Boolean,
    startedSearchCollapsed: Boolean,
): Boolean = !startedMinimized && !startedSearchCollapsed

/**
 * Returns `true` when a clean non-dragged tap on the expanded primary dock capsule should run a
 * brief liquid-glass bloom pulse before critically damped release so short clicks show the same
 * refractive glass effect as press-and-drag scrubbing.
 */
internal fun shouldPulseDockTapLens(
    releasedCleanly: Boolean,
    hasDragged: Boolean,
    startedMinimized: Boolean,
    startedSearchCollapsed: Boolean,
    currentEngageProgress: Float,
    pulseThreshold: Float = DOCK_TAP_LENS_PULSE_THRESHOLD,
): Boolean {
    if (!releasedCleanly || hasDragged || startedMinimized || startedSearchCollapsed) return false
    val safeThreshold = if (pulseThreshold.isFinite()) pulseThreshold.coerceIn(0f, 1f) else DOCK_TAP_LENS_PULSE_THRESHOLD
    val safeProgress = if (currentEngageProgress.isFinite()) currentEngageProgress.coerceIn(0f, 1f) else 0f
    return safeProgress < safeThreshold
}

/**
 * Scales the short-tap liquid-glass bloom duration inversely with Motion Lab's [slowMotionFactor].
 */
internal fun computeDockTapPulseDurationMs(
    slowMotionFactor: Float,
    baseDurationMs: Int = DOCK_TAP_LENS_PULSE_DURATION_MS,
): Int {
    val safeBase = baseDurationMs.coerceAtLeast(16)
    val safeFactor = if (slowMotionFactor.isFinite()) slowMotionFactor.coerceIn(0.15f, 2.0f) else 1f
    return (safeBase / safeFactor).roundToInt().coerceIn(25, 450)
}

/**
 * Decides whether releasing a primary dock capsule interaction should invoke `onSelectTab`.
 *
 * - Expanded dock taps/releases always dispatch `onSelectTab(targetTab)`, including taps on the
 *   already-selected tab (enabling scroll-to-top / active-tab reselect actions).
 * - Search-collapsed return circle taps always dispatch `onSelectTab(targetTab)`.
 * - Minimized dock interactions expand the dock via `onExpandFromMinimized` without re-selecting
 *   the already-active tab, dispatching `onSelectTab` only when switching to a different tab or
 *   when no `onExpandFromMinimized` callback is provided.
 */
internal fun shouldDispatchPrimaryTabSelection(
    targetTab: AmTabDestination,
    selectedTab: AmTabDestination,
    startedMinimized: Boolean,
    startedSearchCollapsed: Boolean,
    hasExpandFromMinimizedCallback: Boolean,
): Boolean {
    if (startedSearchCollapsed || !startedMinimized) return true
    if (!hasExpandFromMinimizedCallback) return true
    return targetTab != selectedTab
}

/**
 * Computes the optical liquid-lens intensity `[0f, 1f]` for the bottom dock indicator.
 *
 * While the pointer is active, both press swell and drag velocity engage full optical refraction.
 * After release (`!isPointerActive`), velocity contribution is smoothly gated by distance to the
 * destination tab and a low-speed floor so spring settle micro-velocities can never re-ignite the
 * optical glass lens once it begins dissolving back into the resting mask.
 */
internal fun computeDockLensOpticalIntensity(
    pressProgress: Float,
    velocityTabsPerSec: Float,
    distanceToTarget: Float,
    isPointerActive: Boolean,
): Float {
    val press = if (pressProgress.isFinite()) pressProgress.coerceIn(0f, 1f) else 0f
    val safeVel = if (velocityTabsPerSec.isFinite()) abs(velocityTabsPerSec) else 0f
    val rawGlide = (1.0 - exp((-safeVel / 3.8f).toDouble())).toFloat().coerceIn(0f, 1f)
    val glide = if (isPointerActive) {
        rawGlide * 0.82f
    } else {
        val safeDist = if (distanceToTarget.isFinite()) abs(distanceToTarget) else 0f
        val distGate = AmJellyPhysics.smoothstep((safeDist / 0.10f).coerceIn(0f, 1f))
        val velGate = AmJellyPhysics.smoothstep(((safeVel - 0.35f) / 1.15f).coerceIn(0f, 1f))
        rawGlide * 0.72f * distGate * velGate
    }
    return max(press, glide).coerceIn(0f, 1f)
}

/**
 * Reference-calibrated Dock & Split-Row geometry tokens shared across expanded (`54dp`) and
 * inline collapsed (`44dp`) states (proportional to 1260px reference @ typical 360–390dp Android).
 */
const val DOCK_COMPACT_ROW_HEIGHT_DP: Float = 44f
const val DOCK_HORIZONTAL_GAP_DP: Float = 7f
const val DOCK_STACKED_EXTRA_HORIZONTAL_INSET_DP: Float = 3f
const val DOCK_COMPACT_EXTRA_HORIZONTAL_INSET_DP: Float = 8f
internal const val DOCK_ACTIVE_PILL_HORIZONTAL_INSET_DP: Float = 3.5f
internal const val DOCK_ACTIVE_PILL_VERTICAL_INSET_DP: Float = 3.5f
internal const val DOCK_TAB_ICON_SIZE_DP: Float = 22f
internal const val DOCK_TAB_ICON_LABEL_GAP_DP: Float = 2f
internal const val DOCK_TAB_LABEL_FONT_SIZE_SP: Float = 9f
internal const val DOCK_TAB_LABEL_LINE_HEIGHT_SP: Float = 10.5f
internal const val DOCK_COLLAPSED_ACTIVE_ICON_SIZE_DP: Float = 21.5f
internal const val DOCK_SEARCH_ICON_EXPANDED_SIZE_DP: Float = 21f
internal const val DOCK_SEARCH_ICON_COLLAPSED_SIZE_DP: Float = 20f

/**
 * Snapshot-backed browse scroll & discrete-navigation signal consumed by the floating Bottom Dock
 * to gate behind-dock luminance sampling strictly to post-scroll and discrete UI settles without
 * recomposing the root app shell.
 */
@Stable
class AmDockBackdropScrollSignal {
    private val activeScrollSources = LinkedHashSet<Any>()

    val transitionPreview: BackdropTransitionPreviewState = BackdropTransitionPreviewState()

    var isScrolling: Boolean by mutableStateOf(false)
        private set

    var sampleTriggerEpoch: Int by mutableIntStateOf(0)
        private set

    fun setSourceScrolling(sourceKey: Any, scrolling: Boolean) {
        val changed = if (scrolling) {
            activeScrollSources.add(sourceKey)
        } else {
            activeScrollSources.remove(sourceKey)
        }
        if (changed) {
            isScrolling = activeScrollSources.isNotEmpty()
        }
    }

    fun clearSource(sourceKey: Any) {
        if (activeScrollSources.remove(sourceKey)) {
            isScrolling = activeScrollSources.isNotEmpty()
        }
    }

    fun requestSettledSample() {
        sampleTriggerEpoch += 1
    }

    fun snapshotParentBackdrop() {
        transitionPreview.snapshotParentBackdrop()
    }

    fun previewSolidBackdropColor(color: Color) {
        transitionPreview.previewSolidBackdropColor(color)
    }

    fun restoreParentBackdropPreview() {
        transitionPreview.restoreParentBackdropPreview()
    }

    fun clearParentBackdropSnapshot() {
        transitionPreview.clearParentBackdropSnapshot()
    }
}

/**
 * Optional CompositionLocal supplying [AmDockBackdropScrollSignal] from the app browse stage to
 * [AmSplitGlassBottomDock] and [AmFloatingGlassTabBar].
 */
val LocalAmDockBackdropScrollSignal: ProvidableCompositionLocal<AmDockBackdropScrollSignal?> =
    compositionLocalOf { null }

/**
 * Crossfade alphas governing the continuous morph between the minimized single-icon circle
 * (`expandFraction = 0f`) and the expanded multi-tab capsule (`expandFraction = 1f`).
 */
@Immutable
internal data class AmTabCapsuleMorphAlphas(
    val collapsedIconAlpha: Float,
    val expandedTabsAlpha: Float,
    val lensVisibilityAlpha: Float,
)

internal fun computeTabCapsuleMorphAlphas(expandFraction: Float): AmTabCapsuleMorphAlphas {
    val p = if (expandFraction.isFinite()) expandFraction.coerceIn(0f, 1f) else 1f
    val collapsedAlpha = (1f - ((p - 0.20f) / 0.35f)).coerceIn(0f, 1f)
    val expandedAlpha = ((p - 0.55f) / 0.37f).coerceIn(0f, 1f)
    val lensAlpha = ((p - 0.35f) / 0.40f).coerceIn(0f, 1f)
    return AmTabCapsuleMorphAlphas(
        collapsedIconAlpha = collapsedAlpha,
        expandedTabsAlpha = expandedAlpha,
        lensVisibilityAlpha = lensAlpha,
    )
}

/**
 * Unified Mochi `MochiMotionTokens.Present` spring tokens driving the synchronized scroll-collapse
 * & restore choreography of the split bottom dock (Left Tab capsule, Right Search circle, and
 * MiniPlayer accessory capsule share one clock, mirroring `MochiTabBar.kt` / `tabBarFrame`).
 */
internal const val DOCK_SCROLL_COLLAPSE_DAMPING: Float = 0.86f
internal const val DOCK_SCROLL_COLLAPSE_STIFFNESS: Float = 223.80f

/**
 * Unified single-clock layout frame (px) for all three floating capsules in [AmSplitGlassBottomDock]
 * across scroll collapse (`collapseProgress = 0f -> 1f`) and restore (`1f -> 0f`), directly aligned
 * with Mochi's `tabBarFrame` (`lerpRect` + `placedAt`) so every capsule glides in exact lockstep
 * with zero non-uniform `scaleX` distortion on the MiniPlayer or Search circle.
 */
@Immutable
data class AmSplitDockCollapseFrame(
    val leftTabLeftPx: Float,
    val leftTabWidthPx: Float,
    val leftTabHeightPx: Float,
    val searchRightInsetPx: Float,
    val searchSizePx: Float,
    val miniPlayerLeftPx: Float,
    val miniPlayerBottomOffsetPx: Float,
    val miniPlayerWidthPx: Float,
    val miniPlayerHeightPx: Float,
    val rowExpandFraction: Float,
)

/**
 * Pure Kotlin single-clock layout solver matching Mochi `MochiTabBar.kt`'s `tabBarFrame`:
 * interpolates the expanded stacked two-tier dock (`collapseProgress = 0f`) and collapsed inline
 * single-row dock (`collapseProgress = 1f`) linearly on one unified spring clock while guarding
 * against non-finite inputs and preserving positive capsule bounds across subtle spring settle.
 */
fun computeSplitDockCollapseFrame(
    containerWidthPx: Float,
    stackedInsetPx: Float,
    compactInsetPx: Float,
    regularTabHeightPx: Float,
    compactRowHeightPx: Float,
    regularMiniHeightPx: Float,
    chromeGapPx: Float,
    inlineGapPx: Float,
    minStackedMiniWidthPx: Float,
    minInlineMiniWidthPx: Float,
    collapseProgress: Float,
): AmSplitDockCollapseFrame {
    val safeCompactRow = if (compactRowHeightPx.isFinite()) compactRowHeightPx.coerceAtLeast(1f) else 44f
    val safeRegularTab = if (regularTabHeightPx.isFinite()) regularTabHeightPx.coerceAtLeast(safeCompactRow) else 54f
    val safeMiniHeight = if (regularMiniHeightPx.isFinite()) regularMiniHeightPx.coerceAtLeast(1f) else safeCompactRow
    val safeChromeGap = if (chromeGapPx.isFinite()) chromeGapPx.coerceAtLeast(0f) else 7f
    val safeInlineGap = if (inlineGapPx.isFinite()) inlineGapPx.coerceAtLeast(0f) else 7f
    val safeStackedInset = if (stackedInsetPx.isFinite()) stackedInsetPx.coerceAtLeast(0f) else 0f
    val safeCompactInset = if (compactInsetPx.isFinite()) compactInsetPx.coerceAtLeast(0f) else 0f
    val safeMinStacked = if (minStackedMiniWidthPx.isFinite()) minStackedMiniWidthPx.coerceAtLeast(1f) else 160f
    val safeMinInline = if (minInlineMiniWidthPx.isFinite()) minInlineMiniWidthPx.coerceAtLeast(1f) else 120f
    val safeContainerW = if (containerWidthPx.isFinite()) {
        containerWidthPx.coerceAtLeast(safeCompactRow * 2f + safeInlineGap * 2f + safeMinInline)
    } else {
        safeCompactRow * 2f + safeInlineGap * 2f + safeMinInline
    }
    // Allow subtle ~3% organic spring overshoot on spatial coordinates (Mochi `Present` peaks at
    // ~0.5% overshoot) while keeping `rowExpandFraction` strictly inside `[0f, 1f]`.
    val rawP = if (collapseProgress.isFinite()) collapseProgress.coerceIn(-0.03f, 1.03f) else 0f
    val clampedP = rawP.coerceIn(0f, 1f)
    val rowExpand = (1f - clampedP).coerceIn(0f, 1f)

    val stackedWidth = (safeContainerW - safeStackedInset * 2f).coerceAtLeast(safeMinStacked)
    val fullLeftTabWidth = (stackedWidth - safeRegularTab - safeInlineGap).coerceAtLeast(safeCompactRow)
    val inlineStart = safeCompactInset + safeCompactRow + safeInlineGap
    val inlineWidth = (safeContainerW - safeCompactInset * 2f - safeCompactRow * 2f - safeInlineGap * 2f)
        .coerceAtLeast(safeMinInline)
    val regularBottomOffset = safeRegularTab + safeChromeGap

    val leftTabLeft = lerp(safeStackedInset, safeCompactInset, clampedP)
    val leftTabWidth = lerp(fullLeftTabWidth, safeCompactRow, clampedP).coerceAtLeast(safeCompactRow)
    val leftTabHeight = lerp(safeRegularTab, safeCompactRow, clampedP).coerceAtLeast(safeCompactRow)
    val searchRightInset = lerp(safeStackedInset, safeCompactInset, clampedP)
    val searchSize = lerp(safeRegularTab, safeCompactRow, clampedP).coerceAtLeast(safeCompactRow)

    val miniLeft = lerp(safeStackedInset, inlineStart, rawP).coerceAtLeast(0f)
    val miniWidth = lerp(stackedWidth, inlineWidth, rawP).coerceIn(
        safeMinInline.coerceAtMost(inlineWidth),
        safeContainerW,
    )
    val miniBottomOffset = lerp(regularBottomOffset, 0f, rawP)

    return AmSplitDockCollapseFrame(
        leftTabLeftPx = leftTabLeft,
        leftTabWidthPx = leftTabWidth,
        leftTabHeightPx = leftTabHeight,
        searchRightInsetPx = searchRightInset,
        searchSizePx = searchSize,
        miniPlayerLeftPx = miniLeft,
        miniPlayerBottomOffsetPx = miniBottomOffset,
        miniPlayerWidthPx = miniWidth,
        miniPlayerHeightPx = safeMiniHeight,
        rowExpandFraction = rowExpand,
    )
}

/**
 * Calibrated spring parameters for morphing between the split TabBar + circular Search button
 * and the expanded Search Bar capsule (plus left return-tab circle and right `✕` close circle).
 */
internal const val DOCK_SEARCH_MORPH_DAMPING: Float = 0.85f
internal const val DOCK_SEARCH_MORPH_STIFFNESS: Float = 340f
internal const val DOCK_SEARCH_AUX_CIRCLE_DAMPING: Float = 0.88f
internal const val DOCK_SEARCH_AUX_CIRCLE_STIFFNESS: Float = 420f

/**
 * Resolved horizontal geometry & visibility frame for all three bottom-row capsules in
 * [AmSplitGlassBottomDock] across normal tab mode, scroll-minimized inline mode, Search Browse,
 * Search Active with keyboard open, and Search Active with keyboard dismissed.
 *
 * All X coordinates are relative to the start of the inner content span (`extraHorizontalInset`).
 */
@Immutable
internal data class AmSplitDockSearchRowGeometry(
    val leftCapsuleWidthDp: Float,
    val leftCapsuleAlpha: Float,
    val leftCapsuleScale: Float,
    val searchCapsuleStartDp: Float,
    val searchCapsuleWidthDp: Float,
    val searchContentAlpha: Float,
    val closeButtonStartDp: Float,
    val closeButtonWidthDp: Float,
    val closeButtonAlpha: Float,
    val closeButtonScale: Float,
)

/**
 * Pure Kotlin layout solver for [AmSplitGlassBottomDock]'s bottom row across every state and
 * mid-flight transition:
 * - State A (`searchBarExpand = 0`): left tab capsule + `gapDp` + right circular `🔍` button
 *   (supports `compactBlend` scroll minimization with zero change to existing math).
 * - State B (`searchBarExpand = 1, searchCloseExpand = 0, searchLeftHide = 0`): left circular
 *   previous-tab button + `gapDp` + wide Search Bar pill filling the remaining width.
 * - State C (`searchBarExpand = 1, searchCloseExpand = 1, searchLeftHide = 1`): left tab circle
 *   collapsed away, wide Search Bar pill starting at `0dp` + `gapDp` + right circular `✕` button.
 * - State D (`searchBarExpand = 1, searchCloseExpand = 1, searchLeftHide = 0`): left circular
 *   previous-tab button + `gapDp` + middle Search Bar pill + `gapDp` + right circular `✕` button.
 *
 * Across the entire `searchBarExpand` sweep (`0f..1f`) when `compactBlend == 0`, the gap between
 * the shrinking left tab capsule and the expanding search capsule remains strictly constant at
 * `gapDp` with zero overlap and zero drift.
 */
internal fun computeSplitDockSearchRowGeometry(
    contentWidthDp: Float,
    circleSizeDp: Float,
    gapDp: Float,
    compactBlend: Float,
    searchBarExpand: Float,
    searchCloseExpand: Float,
    searchLeftHide: Float,
): AmSplitDockSearchRowGeometry {
    val safeCircle = if (circleSizeDp.isFinite()) circleSizeDp.coerceAtLeast(32f) else 44f
    val safeGap = if (gapDp.isFinite()) gapDp.coerceAtLeast(0f) else DOCK_HORIZONTAL_GAP_DP
    val safeWidth = if (contentWidthDp.isFinite()) {
        contentWidthDp.coerceAtLeast(safeCircle * 2f + safeGap)
    } else {
        safeCircle * 2f + safeGap
    }
    val cBlend = if (compactBlend.isFinite()) compactBlend.coerceIn(0f, 1f) else 0f
    val sExpand = if (searchBarExpand.isFinite()) searchBarExpand.coerceIn(0f, 1f) else 0f
    val closeExp = if (searchCloseExpand.isFinite()) searchCloseExpand.coerceIn(0f, 1f) else 0f
    val leftHide = if (searchLeftHide.isFinite()) searchLeftHide.coerceIn(0f, 1f) else 0f

    val regularLeftFullWidth = (safeWidth - safeCircle - safeGap).coerceAtLeast(safeCircle)
    val normalLeftWidth = lerp(safeCircle, regularLeftFullWidth, 1f - cBlend)
    val leftCapsuleWidth = lerp(normalLeftWidth, safeCircle, sExpand)

    val effectiveLeftHide = leftHide * sExpand
    val leftCirclePresence = (1f - effectiveLeftHide).coerceIn(0f, 1f)
    val leftCapsuleAlpha = (1f - effectiveLeftHide * 1.45f).coerceIn(0f, 1f)
    val leftCapsuleScale = lerp(1f, 0.56f, effectiveLeftHide)

    val leftSearchFootprint = (safeCircle + safeGap) * leftCirclePresence
    val effectiveCloseExpand = closeExp * sExpand
    val closeSearchFootprint = (safeCircle + safeGap) * effectiveCloseExpand

    val expandedSearchStart = leftSearchFootprint
    val expandedSearchEnd = (safeWidth - closeSearchFootprint)
        .coerceAtLeast(expandedSearchStart + safeCircle)
    val collapsedSearchStart = safeWidth - safeCircle
    val collapsedSearchEnd = safeWidth

    val actualSearchStart = lerp(collapsedSearchStart, expandedSearchStart, sExpand)
    val actualSearchEnd = lerp(collapsedSearchEnd, expandedSearchEnd, sExpand)
    val actualSearchWidth = (actualSearchEnd - actualSearchStart).coerceAtLeast(safeCircle)

    val searchContentAlpha = AmJellyPhysics.smoothstep(((sExpand - 0.28f) / 0.52f).coerceIn(0f, 1f))
    val closeAlpha = AmJellyPhysics.smoothstep(((effectiveCloseExpand - 0.12f) / 0.72f).coerceIn(0f, 1f))
    val closeScale = lerp(0.56f, 1f, effectiveCloseExpand)

    return AmSplitDockSearchRowGeometry(
        leftCapsuleWidthDp = leftCapsuleWidth,
        leftCapsuleAlpha = leftCapsuleAlpha,
        leftCapsuleScale = leftCapsuleScale,
        searchCapsuleStartDp = actualSearchStart,
        searchCapsuleWidthDp = actualSearchWidth,
        searchContentAlpha = searchContentAlpha,
        closeButtonStartDp = (safeWidth - safeCircle).coerceAtLeast(0f),
        closeButtonWidthDp = safeCircle,
        closeButtonAlpha = closeAlpha,
        closeButtonScale = closeScale,
    )
}

/**
 * Computes C1-continuous upward pixel lift for the bottom dock Search Bar when the soft keyboard
 * (`imeBottomPx`) rises above the system navigation bar (`navBarBottomPx`).
 *
 * Returns `0` when the keyboard is below or flush with the navigation bar and smoothly adds up to
 * [extraGapPx] breathing clearance above the keyboard without any step discontinuity.
 */
fun computeDockSearchImeLiftPx(
    imeBottomPx: Int,
    navBarBottomPx: Int,
    extraGapPx: Int,
): Int {
    val excess = (imeBottomPx - navBarBottomPx).coerceAtLeast(0)
    if (excess <= 0) return 0
    val safeGap = extraGapPx.coerceAtLeast(0)
    if (safeGap == 0) return excess
    val smoothGap = ((excess.toLong() * safeGap.toLong()) / (excess.toLong() + safeGap.toLong())).toInt()
    return excess + smoothGap
}

/**
 * Returns `true` when a finger pressing the minimized left tab circle slides rightward past
 * [slideThresholdPx] without moving predominantly vertically.
 */
internal fun shouldTriggerMinimizedSlideExpand(
    totalDxPx: Float,
    totalDyPx: Float,
    slideThresholdPx: Float,
): Boolean {
    if (!totalDxPx.isFinite() || !totalDyPx.isFinite() || !slideThresholdPx.isFinite()) return false
    val threshold = slideThresholdPx.coerceAtLeast(1f)
    return totalDxPx > threshold && abs(totalDyPx) <= totalDxPx * 1.15f
}

/**
 * Returns `true` when a finger pressing the minimized left tab circle drags predominantly vertically
 * past [cancelThresholdPx], cancelling the hold-to-expand timer.
 */
internal fun shouldCancelMinimizedHold(
    totalDxPx: Float,
    totalDyPx: Float,
    cancelThresholdPx: Float,
): Boolean {
    if (!totalDxPx.isFinite() || !totalDyPx.isFinite() || !cancelThresholdPx.isFinite()) return false
    val threshold = cancelThresholdPx.coerceAtLeast(1f)
    return abs(totalDyPx) > threshold && abs(totalDyPx) > abs(totalDxPx) * 1.35f
}

/**
 * Force-proportional sympathetic landing squeeze for the bottom dock & search button when the
 * Now Playing sheet collapses onto the MiniPlayer (`rawSheetProgress < 0f`).
 *
 * When the dock is minimized/collapsed (`isDockMinimized == true` or `compactBlend >= 0.999f`),
 * the MiniPlayer sits inline between the side circles rather than above the dock, so the squeeze
 * attenuates smoothly to identity (`translationYDp = 0f, scaleX = 1f, scaleY = 1f`).
 */
internal fun computeTabBarSympathyCushion(
    rawSheetProgress: Float,
    isDockMinimized: Boolean = false,
    compactBlend: Float = if (isDockMinimized) 1f else 0f,
): MiniPlayerLandingRebound {
    if (isDockMinimized) return MiniPlayerLandingRebound()
    val clampedCompact = if (compactBlend.isFinite()) compactBlend.coerceIn(0f, 1f) else 1f
    val intensity = (1f - clampedCompact).coerceIn(0f, 1f)
    if (intensity <= 0.001f) return MiniPlayerLandingRebound()
    val bounce = AmSheetReboundPhysics.decomposeOvershoot(rawSheetProgress).collapseBounce
    val j = AmJellyPhysics.computeSympathyJelly(bounce, intensity = intensity)
    return MiniPlayerLandingRebound(
        translationYDp = j.translationYDp,
        scaleX = j.scaleX,
        scaleY = j.scaleY,
    )
}

/**
 * Minimum effective bottom navigation bar inset (`16.dp`) applied when the system gesture pill is
 * hidden (`WindowInsets.navigationBars` bottom `< 16.dp`), raising the floating bottom dock to a
 * comfortable floating clearance (`16.dp + 4.dp = 20.dp`) while preserving devices reporting
 * `>= 16.dp` (e.g. `16.dp`, `24.dp`, or 3-button `48.dp`) with zero extra pixels.
 */
const val HIDDEN_PILL_MIN_BOTTOM_INSET_DP: Float = 16f

/**
 * Resolves the effective bottom navigation bar inset in [Dp] for all coupled bottom-dock sites.
 * Returns [minInset] (`16.dp`) when the system reports a hidden or tiny navigation pill
 * (`rawNavigationBarBottom < minInset`), and returns [rawNavigationBarBottom] untouched otherwise.
 */
fun resolveEffectiveDockNavigationBarBottom(
    rawNavigationBarBottom: Dp,
    minInset: Dp = HIDDEN_PILL_MIN_BOTTOM_INSET_DP.dp,
): Dp {
    val safeRaw = if (rawNavigationBarBottom.value.isFinite()) {
        rawNavigationBarBottom.coerceAtLeast(0.dp)
    } else {
        0.dp
    }
    val safeMin = if (minInset.value.isFinite()) {
        minInset.coerceAtLeast(0.dp)
    } else {
        HIDDEN_PILL_MIN_BOTTOM_INSET_DP.dp
    }
    return maxOf(safeRaw, safeMin)
}

/**
 * Pixel overload of [resolveEffectiveDockNavigationBarBottom] for draw-phase scrim bounds and
 * MiniPlayer cold-start fallback math.
 */
fun resolveEffectiveDockNavigationBarBottomPx(
    rawNavigationBarBottomPx: Float,
    density: Float,
    minInsetDp: Float = HIDDEN_PILL_MIN_BOTTOM_INSET_DP,
): Float {
    val safeRaw = if (rawNavigationBarBottomPx.isFinite()) rawNavigationBarBottomPx.coerceAtLeast(0f) else 0f
    val safeDensity = if (density.isFinite()) density.coerceAtLeast(0f) else 0f
    val safeMinDp = if (minInsetDp.isFinite()) minInsetDp.coerceAtLeast(0f) else HIDDEN_PILL_MIN_BOTTOM_INSET_DP
    return maxOf(safeRaw, safeMinDp * safeDensity)
}

/**
 * Integer-pixel overload of [resolveEffectiveDockNavigationBarBottom] for IME lift calculation.
 */
fun resolveEffectiveDockNavigationBarBottomPx(
    rawNavigationBarBottomPx: Int,
    density: Float,
    minInsetDp: Float = HIDDEN_PILL_MIN_BOTTOM_INSET_DP,
): Int {
    val safeRaw = rawNavigationBarBottomPx.coerceAtLeast(0)
    val safeDensity = if (density.isFinite()) density.coerceAtLeast(0f) else 0f
    val safeMinDp = if (minInsetDp.isFinite()) minInsetDp.coerceAtLeast(0f) else HIDDEN_PILL_MIN_BOTTOM_INSET_DP
    return maxOf(safeRaw, (safeMinDp * safeDensity).roundToInt())
}

/**
 * Computes exact bottom clearance padding for [LocalAmBottomChromePadding].
 */
fun amBottomChromeHeight(
    showMiniPlayer: Boolean,
    navigationBarBottom: Dp,
    tabBarHeight: Dp = 54.dp,
    miniPlayerHeight: Dp = 44.dp,
    gap: Dp = 7.dp,
    bottomMargin: Dp = 10.dp,
    extraScrollBreathingRoom: Dp = 12.dp,
    isMinimizedOnScroll: Boolean = false,
): Dp {
    val chrome = when {
        isMinimizedOnScroll -> miniPlayerHeight
        showMiniPlayer -> tabBarHeight + gap + miniPlayerHeight
        else -> tabBarHeight
    }
    return navigationBarBottom + bottomMargin + chrome + extraScrollBreathingRoom
}

/**
 * Content- and theme-aware vertical gradient stops for the soft bottom-edge shadow/veil rendered
 * beneath [AmSplitGlassBottomDock] (covering both the regular TabBar dock and compact inline dock).
 *
 * Calibrated against the iOS 26 Apple Music bottom gradient curve:
 * - Light theme over bright/white backgrounds (`backdropDarkness = 0f`): clean canvas-white mist
 *   that softly dissolves scrolling text without leaving a muddy gray smudge.
 * - Light theme over dark/colorful imagery (`backdropDarkness = 1f`): smooth translucent black
 *   shadow peaking near `0.30f` alpha so dark thumbnails anchor the floating glass pills cleanly.
 * - Dark theme: matches the same directional tone law — deeper black vignette (`~0.72f` over dark
 *   content, relaxing subtly on pitch-black canvases) softening cleanly to `~0.38f` over bright covers.
 */
@Immutable
internal data class AmBottomDockEdgeScrimTokens(
    val stop0Color: Color,
    val stop1Color: Color,
    val stop2Color: Color,
    val stop3Color: Color,
)

/**
 * Vertical top/bottom bounds (in px) for the bottom gradient shadow so the falloff begins gently
 * above the dock row (`~0.45 * barRowHeight` in dark mode, `~0.12 * barRowHeight` in light mode)
 * with zero horizontal seam.
 */
@Immutable
internal data class AmBottomDockEdgeScrimBounds(
    val topY: Float,
    val bottomY: Float,
)

internal fun computeBottomDockEdgeScrimBounds(
    containerHeightPx: Float,
    barRowHeightPx: Float,
    navBarBottomPx: Float,
    extraBottomBleedPx: Float,
    isDark: Boolean = true,
): AmBottomDockEdgeScrimBounds {
    val safeContainer = if (containerHeightPx.isFinite()) containerHeightPx.coerceAtLeast(1f) else 1f
    val safeRow = if (barRowHeightPx.isFinite()) barRowHeightPx.coerceAtLeast(1f) else 1f
    val safeNav = if (navBarBottomPx.isFinite()) navBarBottomPx.coerceAtLeast(0f) else 0f
    val safeBleed = if (extraBottomBleedPx.isFinite()) extraBottomBleedPx.coerceAtLeast(0f) else 0f
    val topExtentMultiplier = if (isDark) 1.45f else 1.12f
    val topY = safeContainer - safeRow * topExtentMultiplier
    val bottomY = (safeContainer + safeNav + safeBleed).coerceAtLeast(topY + 1f)
    return AmBottomDockEdgeScrimBounds(topY = topY, bottomY = bottomY)
}

internal fun resolveBottomDockEdgeScrimTokens(
    isDark: Boolean,
    canvasColor: Color = if (isDark) Color.Black else Color.White,
    backdropDarkness: Float = if (isDark) 1f else 0f,
    contentBrightness: Float? = null,
): AmBottomDockEdgeScrimTokens {
    val darkness = if (backdropDarkness.isFinite()) {
        backdropDarkness.coerceIn(0f, 1f)
    } else if (isDark) {
        1f
    } else {
        0f
    }
    return if (isDark) {
        // Dark theme matches the same directional law as light theme (reference video):
        // dark content behind the dock gets a deeper dark vignette, while bright/white artwork
        // behind the dock softens cleanly so bright covers are never crushed under a heavier slab.
        val pitchBlackEase = if (contentBrightness != null && contentBrightness.isFinite()) {
            lerp(0.86f, 1.0f, (contentBrightness / 0.10f).coerceIn(0f, 1f))
        } else {
            1f
        }
        val overDark = AmBottomDockEdgeScrimTokens(
            stop0Color = Color.Transparent,
            stop1Color = Color.Black.copy(alpha = 0.20f * pitchBlackEase),
            stop2Color = Color.Black.copy(alpha = 0.52f * pitchBlackEase),
            stop3Color = Color.Black.copy(alpha = 0.72f * pitchBlackEase),
        )
        val overBright = AmBottomDockEdgeScrimTokens(
            stop0Color = Color.Transparent,
            stop1Color = Color.Black.copy(alpha = 0.08f),
            stop2Color = Color.Black.copy(alpha = 0.24f),
            stop3Color = Color.Black.copy(alpha = 0.38f),
        )
        if (darkness >= 0.999f) overDark
        else if (darkness <= 0.001f) overBright
        else lerpBottomDockEdgeScrimTokens(overBright, overDark, darkness)
    } else {
        // Light theme: restrained cool-neutral mist over bright canvases (keeps covers vivid without
        // glaring white wash), smoothly shifting to translucent black shadow over dark imagery.
        val overBright = AmBottomDockEdgeScrimTokens(
            stop0Color = Color.Transparent,
            stop1Color = Color(0xFFEEEEF3).copy(alpha = 0.12f),
            stop2Color = Color(0xFFEBEBF0).copy(alpha = 0.36f),
            stop3Color = Color(0xFFE8E8EE).copy(alpha = 0.58f),
        )
        val overDark = AmBottomDockEdgeScrimTokens(
            stop0Color = Color.Transparent,
            stop1Color = Color.Black.copy(alpha = 0.06f),
            stop2Color = Color.Black.copy(alpha = 0.20f),
            stop3Color = Color.Black.copy(alpha = 0.30f),
        )
        if (darkness <= 0.001f) overBright
        else if (darkness >= 0.999f) overDark
        else lerpBottomDockEdgeScrimTokens(overBright, overDark, darkness)
    }
}

private fun lerpBottomDockEdgeScrimTokens(
    start: AmBottomDockEdgeScrimTokens,
    stop: AmBottomDockEdgeScrimTokens,
    fraction: Float,
): AmBottomDockEdgeScrimTokens = AmBottomDockEdgeScrimTokens(
    stop0Color = lerpColor(start.stop0Color, stop.stop0Color, fraction),
    stop1Color = lerpColor(start.stop1Color, stop.stop1Color, fraction),
    stop2Color = lerpColor(start.stop2Color, stop.stop2Color, fraction),
    stop3Color = lerpColor(start.stop3Color, stop.stop3Color, fraction),
)

internal fun computeBottomDockEdgeScrimAlpha(sheetExpandProgress: Float): Float {
    if (!sheetExpandProgress.isFinite()) return 1f
    val p = sheetExpandProgress.coerceIn(0f, 1f)
    return (1f - AmJellyPhysics.smoothstep((p / 0.35f).coerceIn(0f, 1f))).coerceIn(0f, 1f)
}

/**
 * Event-driven adaptive foreground ink tokens shared by the floating Bottom Dock capsules,
 * circular Search/Close buttons, and MiniPlayer chrome.
 *
 * Driven solely by the settled `backdropDarkness` signal (zero scroll sampling, `[0.46, 0.55]`
 * symmetric WCAG hysteresis + `760ms` transition from `BackdropLuminanceSampler`), smoothly
 * inverting unselected icons, labels, and search text between dark ink (`darkness -> 0f`) and
 * bright white ink (`darkness -> 1f`).
 */
@Immutable
data class AmDockAdaptiveForegroundTokens(
    val primaryInk: Color,
    val secondaryInk: Color,
    val placeholderInk: Color,
)

internal fun resolveDockAdaptiveForegroundTokens(
    isDarkTheme: Boolean,
    defaultPrimary: Color,
    defaultSecondary: Color,
    backdropDarkness: Float?,
): AmDockAdaptiveForegroundTokens {
    if (backdropDarkness == null || !backdropDarkness.isFinite()) {
        return AmDockAdaptiveForegroundTokens(
            primaryInk = defaultPrimary,
            secondaryInk = defaultSecondary,
            placeholderInk = if (isDarkTheme) defaultSecondary.copy(alpha = 0.72f) else Color(0xFF7A7A84),
        )
    }
    val darkness = backdropDarkness.coerceIn(0f, 1f)
    val overBrightPrimary = Color(0xFF0A0A0C)
    val overDarkPrimary = Color(0xFFF7F7FA)
    val overBrightSecondary = Color(0xFF3C3C43).copy(alpha = 0.74f)
    val overDarkSecondary = Color(0xFFEBEBF5).copy(alpha = 0.70f)
    val overBrightPlaceholder = Color(0xFF7A7A84)
    val overDarkPlaceholder = Color(0xFFEBEBF5).copy(alpha = 0.54f)
    return AmDockAdaptiveForegroundTokens(
        primaryInk = lerpColor(overBrightPrimary, overDarkPrimary, darkness),
        secondaryInk = lerpColor(overBrightSecondary, overDarkSecondary, darkness),
        placeholderInk = lerpColor(overBrightPlaceholder, overDarkPlaceholder, darkness),
    )
}

/**
 * Resolves a tab item's foreground tint by blending the already-animated adaptive [unselectedInk]
 * toward [selectedInk] using only the independent [selectionWeight] (`0f..1f`).
 *
 * Keeping selection animation decoupled from [unselectedInk] guarantees that unselected tabs track
 * `backdropDarkness` transitions frame-for-frame in lockstep with MiniPlayer and Search controls
 * without restarting a `tween` on every frame of the 760ms luminance sweep.
 */
internal fun resolveTabItemForegroundColor(
    unselectedInk: Color,
    selectedInk: Color,
    selectionWeight: Float,
): Color {
    val w = if (selectionWeight.isFinite()) selectionWeight.coerceIn(0f, 1f) else 0f
    return when {
        w <= 0.001f -> unselectedInk
        w >= 0.999f -> selectedInk
        else -> lerpColor(unselectedInk, selectedInk, w)
    }
}

/**
 * Resolves normalized `[0f, 1f]` behind-dock luminance sampling regions aligned to where adaptive
 * black/white bottom-bar text and icons render across every dock state, excluding outer glass rims,
 * inter-capsule gaps, and opaque MiniPlayer cover artwork.
 */
internal fun resolveDockTextProbeRegions(
    selectedTab: AmTabDestination,
    isCompactInline: Boolean = false,
    isSearchMode: Boolean = false,
    isSearchActive: Boolean = false,
    isSearchImeOpen: Boolean = false,
): List<BackdropSampleRegion> = when {
    isSearchMode && isSearchImeOpen -> listOf(
        // State C: [Search input][✕] — focus on search text field + close button
        BackdropSampleRegion(left = 0.06f, top = 0.24f, right = 0.78f, bottom = 0.76f, weight = 3.5f),
        BackdropSampleRegion(left = 0.87f, top = 0.28f, right = 0.96f, bottom = 0.72f, weight = 0.8f),
    )

    isSearchMode && isSearchActive -> listOf(
        // State D: [Return tab circle][Search input][✕]
        BackdropSampleRegion(left = 0.04f, top = 0.28f, right = 0.14f, bottom = 0.72f, weight = 0.8f),
        BackdropSampleRegion(left = 0.20f, top = 0.24f, right = 0.80f, bottom = 0.76f, weight = 3.5f),
        BackdropSampleRegion(left = 0.87f, top = 0.28f, right = 0.96f, bottom = 0.72f, weight = 0.8f),
    )

    isSearchMode -> listOf(
        // State B: [Return tab circle][Search placeholder pill]
        BackdropSampleRegion(left = 0.04f, top = 0.28f, right = 0.14f, bottom = 0.72f, weight = 0.8f),
        BackdropSampleRegion(left = 0.20f, top = 0.24f, right = 0.90f, bottom = 0.76f, weight = 3.5f),
    )

    isCompactInline -> listOf(
        // Compact inline 44dp row: [Left tab circle (red)] [gap] [Art | Title+Artist | Play] [gap] [Search]
        // Weight the left-aligned title/artist text strip highest, exclude opaque artwork [0.16..0.30] and gaps.
        BackdropSampleRegion(left = 0.30f, top = 0.18f, right = 0.58f, bottom = 0.82f, weight = 4.0f),
        BackdropSampleRegion(left = 0.58f, top = 0.20f, right = 0.81f, bottom = 0.80f, weight = 1.5f),
        BackdropSampleRegion(left = 0.87f, top = 0.26f, right = 0.96f, bottom = 0.74f, weight = 0.8f),
    )

    else -> {
        // Expanded 54dp TabBar: [主页 | 资料库] [7dp gap] [🔍]
        // Selected tab uses fixed brandPrimary red; prioritize the unselected adaptive-ink tab's
        // icon+label band (extra emphasis on label text v ∈ [0.56..0.84]) + Search icon.
        val isLibrarySelected = selectedTab == AmTabDestination.LIBRARY
        val adaptiveTabLeft = if (isLibrarySelected) 0.10f else 0.48f
        val adaptiveTabRight = if (isLibrarySelected) 0.34f else 0.74f
        val selectedTabLeft = if (isLibrarySelected) 0.48f else 0.10f
        val selectedTabRight = if (isLibrarySelected) 0.74f else 0.34f
        listOf(
            BackdropSampleRegion(
                left = adaptiveTabLeft,
                top = 0.18f,
                right = adaptiveTabRight,
                bottom = 0.84f,
                weight = 2.5f,
            ),
            BackdropSampleRegion(
                left = adaptiveTabLeft,
                top = 0.56f,
                right = adaptiveTabRight,
                bottom = 0.84f,
                weight = 1.5f,
            ),
            BackdropSampleRegion(
                left = 0.87f,
                top = 0.28f,
                right = 0.96f,
                bottom = 0.72f,
                weight = 1.2f,
            ),
            BackdropSampleRegion(
                left = selectedTabLeft,
                top = 0.18f,
                right = selectedTabRight,
                bottom = 0.84f,
                weight = 0.35f,
            ),
        )
    }
}

private fun effectiveFeatheredGlassVeilAlpha(rawAlpha: Float): Float {
    val a = rawAlpha.coerceIn(0f, 1f)
    return (a - 0.2304f * a * a).coerceIn(0f, 1f)
}

/**
 * Resolves the effective optical glass veil composited behind bottom-bar text and icons for WCAG
 * legibility evaluation in [analyzeBackdropPixels].
 *
 * Derived from [resolveDockGlassTint] and `drawInsetFeatheredGlassVeil`'s interior effective alpha
 * (`a - 0.2304 * a^2`), calibrated for Light mode's `vibrancy()` lift over dark saturated covers
 * and Dark mode's darker glass veil over medium-light covers.
 */
internal fun resolveDockProbeSurfaceVeil(isDarkSurface: Boolean): BackdropSurfaceVeil =
    if (isDarkSurface) {
        BackdropSurfaceVeil(
            overBright = Color(0xFF121216).copy(
                alpha = effectiveFeatheredGlassVeilAlpha(0.48f) * 0.56f,
            ),
            overDark = Color(0xFF1A1A1E).copy(
                alpha = effectiveFeatheredGlassVeilAlpha(0.36f) * 0.49f,
            ),
        )
    } else {
        BackdropSurfaceVeil(
            overBright = Color(0xFFF3F3F7).copy(
                alpha = effectiveFeatheredGlassVeilAlpha(0.44f) * 0.125f,
            ),
            overDark = Color(0xFFEAEAF0).copy(
                alpha = effectiveFeatheredGlassVeilAlpha(0.38f) * 0.086f,
            ),
        )
    }
