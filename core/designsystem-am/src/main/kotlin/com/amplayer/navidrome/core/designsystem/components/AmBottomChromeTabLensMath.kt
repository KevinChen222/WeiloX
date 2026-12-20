package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tanh
import ui.feice.mochi.effect.elastic.MochiFollowSpring
import ui.feice.mochi.effect.elastic.rubberBand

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

/**
 * Decides whether a change in [currentTabs] / [selectedPrimaryIndex] requires snapping the
 * dual-spring indicator position instead of gliding smoothly.
 *
 * Returns a non-null snap target only when the tab list itself changed (tabs added, removed, or
 * reordered) or when indicator coordinates are non-finite:
 * - If the tab list shrank leaving [liveHeadPos] / [liveTailPos] outside `[0, maxIndex]`, clamps
 *   cleanly to the valid target slot.
 * - If the same active tab remained selected while shifting to a new slot index (for example,
 *   [AmTabDestination.LIBRARY] shifting between index 1, 2, and 3 when extra tabs are edited),
 *   snaps to its new index without a spurious cross-bar glide.
 *
 * Always returns `null` on normal tab switches (`previousTabs == currentTabs`), even when
 * underdamped spring overshoot or endpoint rubber-band temporarily puts [liveHeadPos] or
 * [liveTailPos] beyond `maxIndex` (`> lastIndex`) or below `0f`, so reversing from the last tab
 * to any earlier tab always animates smoothly instead of flashing/snapping.
 */
internal fun resolveTabBarListChangeSnapTarget(
    previousTabs: List<AmTabDestination>,
    currentTabs: List<AmTabDestination>,
    previousSelectedTab: AmTabDestination,
    currentSelectedTab: AmTabDestination,
    selectedPrimaryIndex: Int,
    liveHeadPos: Float,
    liveTailPos: Float,
): Float? {
    val maxIndex = (currentTabs.size - 1).coerceAtLeast(0).toFloat()
    val safeTarget = (if (selectedPrimaryIndex >= 0) selectedPrimaryIndex.toFloat() else 0f)
        .coerceIn(0f, maxIndex)
    if (!liveHeadPos.isFinite() || !liveTailPos.isFinite()) return safeTarget
    if (previousTabs == currentTabs) return null
    val outOfBoundsAfterShrink = currentTabs.size < previousTabs.size &&
        (liveHeadPos > maxIndex || liveTailPos > maxIndex || liveHeadPos < 0f || liveTailPos < 0f)
    val sameTabMovedIndex = currentSelectedTab == previousSelectedTab && selectedPrimaryIndex >= 0
    return if (outOfBoundsAfterShrink || sameTabMovedIndex) safeTarget else null
}
