package com.amplayer.navidrome.ui.navigation

import android.os.SystemClock
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Tracks scroll direction, cumulative upward distance, upward swipe velocity, and top-of-list
 * proximity for minimizing or expanding the bottom dock.
 *
 * Design goals:
 * - Preserves existing dock state on screen entry `(0, 0)` or back-navigation restoration until
 *   the user actively scrolls.
 * - Minimizes crisply on modest downward scroll (`> 32.dp` / `> 90px`).
 * - Expands deliberately on upward scroll ONLY when one of three conditions is met:
 *   1. Actively scrolling upward into the very top of the list (`index == 0 && offset < 20`).
 *   2. Continuous upward scroll distance reaches [expandDistanceThresholdPx] (`~320.dp`).
 *   3. Brisk deliberate upward fling/swipe reaches [expandVelocityThresholdPxPerSec] (`~1850.dp/s`)
 *      over at least [expandVelocityMinDistancePx] (`~56.dp`) of upward travel.
 * - Small gentle upward nudges stay silent (`null`), and any downward movement resets accumulated
 *   upward distance and velocity history.
 * - When [allowUpwardExpand] is `false` (non-Home screens such as Album / Artist / Playlist detail),
 *   downward scroll still minimizes normally, while ALL upward scroll events return `null` so only
 *   explicit dock interaction or tab switches expand the dock.
 */
internal class DockScrollMinimizeTracker(
    initialIndex: Int,
    initialOffset: Int,
    private val topExpandThresholdPx: Int = DEFAULT_TOP_EXPAND_THRESHOLD_PX,
    private val minimizeDistanceThresholdPx: Float = DEFAULT_MINIMIZE_DISTANCE_THRESHOLD_PX,
    private val expandDistanceThresholdPx: Float = DEFAULT_EXPAND_DISTANCE_THRESHOLD_PX,
    private val expandVelocityThresholdPxPerSec: Float = DEFAULT_EXPAND_VELOCITY_THRESHOLD_PX_PER_SEC,
    private val expandVelocityMinDistancePx: Float = DEFAULT_EXPAND_VELOCITY_MIN_DISTANCE_PX,
    private val fallbackBoundaryStepPx: Float = DEFAULT_FALLBACK_BOUNDARY_STEP_PX,
    private val allowUpwardExpand: Boolean = true,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var prevIndex: Int = initialIndex
    private var prevOffset: Int = initialOffset
    private var accumulatedDownPx: Float = 0f
    private var accumulatedUpPx: Float = 0f
    private var lastEventMs: Long = clockMs()

    // Fixed-capacity sliding window of upward movement intervals `[startMs, endMs] -> deltaPx`.
    private val sampleStartMs = LongArray(VELOCITY_BUFFER_CAPACITY)
    private val sampleEndMs = LongArray(VELOCITY_BUFFER_CAPACITY)
    private val sampleDeltaPx = FloatArray(VELOCITY_BUFFER_CAPACITY)
    private var sampleHead: Int = 0
    private var sampleCount: Int = 0

    /**
     * Feeds the latest scroll position and optional pixel-accurate [scrollDeltaPx]
     * (`> 0` downward / toward minimize, `< 0` upward / toward expand).
     *
     * Returns `true` to minimize the dock, `false` to expand it, or `null` to keep current state.
     */
    fun onScrollPosition(
        index: Int,
        offset: Int,
        scrollDeltaPx: Float? = null,
    ): Boolean? {
        val nowMs = clockMs()
        if (index == prevIndex && offset == prevOffset && (scrollDeltaPx == null || scrollDeltaPx == 0f)) {
            return null
        }

        val deltaPx = resolveScrollDeltaPx(
            index = index,
            offset = offset,
            explicitDeltaPx = scrollDeltaPx,
        )
        val prevEventMs = lastEventMs
        prevIndex = index
        prevOffset = offset
        lastEventMs = nowMs

        if (!deltaPx.isFinite() || deltaPx == 0f) {
            return null
        }

        // Downward scroll: clear any partial upward progress and minimize crisply once threshold is crossed.
        if (deltaPx > 0f) {
            accumulatedUpPx = 0f
            clearUpwardSamples()
            accumulatedDownPx += deltaPx
            if (accumulatedDownPx > minimizeDistanceThresholdPx) {
                accumulatedDownPx = 0f
                return true
            }
            return null
        }

        // Upward scroll (`deltaPx < 0f`)
        val upPx = -deltaPx
        accumulatedDownPx = 0f

        if (!allowUpwardExpand) {
            resetAccumulators()
            return null
        }

        // Rule 1: Actively scrolling upward into the very top of the list always expands cleanly.
        if (index == 0 && offset < topExpandThresholdPx) {
            resetAccumulators()
            return false
        }

        accumulatedUpPx += upPx

        // Rule 2: Substantial continuous upward scroll distance expands cleanly.
        if (accumulatedUpPx >= expandDistanceThresholdPx) {
            resetAccumulators()
            return false
        }

        // Rule 3: Brisk deliberate upward fling/swipe velocity over a minimum travel distance.
        val velocityPxPerSec = recordUpwardSampleAndComputeVelocity(
            prevEventMs = prevEventMs,
            nowMs = nowMs,
            upPx = upPx,
        )
        if (velocityPxPerSec >= expandVelocityThresholdPxPerSec) {
            resetAccumulators()
            return false
        }

        return null
    }

    private fun resolveScrollDeltaPx(
        index: Int,
        offset: Int,
        explicitDeltaPx: Float?,
    ): Float {
        if (explicitDeltaPx != null && explicitDeltaPx.isFinite() && explicitDeltaPx != 0f) {
            return explicitDeltaPx
        }
        if (index == prevIndex) {
            return (offset - prevOffset).toFloat()
        }
        return if (index > prevIndex) {
            val indexDiff = index - prevIndex
            (indexDiff * fallbackBoundaryStepPx + (offset - prevOffset))
                .coerceAtLeast(fallbackBoundaryStepPx * 0.6f)
        } else {
            val indexDiff = prevIndex - index
            -((indexDiff * fallbackBoundaryStepPx + (prevOffset - offset))
                .coerceAtLeast(fallbackBoundaryStepPx * 0.6f))
        }
    }

    private fun recordUpwardSampleAndComputeVelocity(
        prevEventMs: Long,
        nowMs: Long,
        upPx: Float,
    ): Float {
        val dtMs = nowMs - prevEventMs
        if (dtMs > VELOCITY_GAP_RESET_MS) {
            // Fresh gesture after an idle pause: we do not know how long ago the finger started
            // moving before this first frame, so start the clock cleanly from `nowMs`.
            clearUpwardSamples()
            return 0f
        }
        if (dtMs <= 0L) {
            // Same-millisecond burst: merge distance into the latest interval if one exists.
            if (sampleCount > 0) {
                val tailIdx = (sampleHead + sampleCount - 1) % VELOCITY_BUFFER_CAPACITY
                sampleDeltaPx[tailIdx] += upPx
            }
        } else {
            appendSample(startMs = prevEventMs, endMs = nowMs, deltaPx = upPx)
        }

        pruneExpiredSamples(cutoffMs = nowMs - VELOCITY_WINDOW_MS)
        if (sampleCount == 0) return 0f

        var windowDistancePx = 0f
        for (i in 0 until sampleCount) {
            val idx = (sampleHead + i) % VELOCITY_BUFFER_CAPACITY
            windowDistancePx += sampleDeltaPx[idx]
        }
        if (windowDistancePx < expandVelocityMinDistancePx) {
            return 0f
        }

        val oldestStartMs = sampleStartMs[sampleHead]
        val elapsedMs = nowMs - oldestStartMs
        if (elapsedMs < MIN_VELOCITY_SAMPLE_MS) {
            return 0f
        }
        return windowDistancePx * 1000f / elapsedMs.toFloat()
    }

    private fun appendSample(startMs: Long, endMs: Long, deltaPx: Float) {
        if (sampleCount == VELOCITY_BUFFER_CAPACITY) {
            sampleHead = (sampleHead + 1) % VELOCITY_BUFFER_CAPACITY
            sampleCount -= 1
        }
        val tailIdx = (sampleHead + sampleCount) % VELOCITY_BUFFER_CAPACITY
        sampleStartMs[tailIdx] = startMs
        sampleEndMs[tailIdx] = endMs
        sampleDeltaPx[tailIdx] = deltaPx
        sampleCount += 1
    }

    private fun pruneExpiredSamples(cutoffMs: Long) {
        while (sampleCount > 0 && sampleEndMs[sampleHead] <= cutoffMs) {
            sampleHead = (sampleHead + 1) % VELOCITY_BUFFER_CAPACITY
            sampleCount -= 1
        }
    }

    private fun clearUpwardSamples() {
        sampleHead = 0
        sampleCount = 0
    }

    private fun resetAccumulators() {
        accumulatedDownPx = 0f
        accumulatedUpPx = 0f
        clearUpwardSamples()
    }

    companion object {
        const val DEFAULT_TOP_EXPAND_THRESHOLD_PX: Int = 20
        const val DEFAULT_MINIMIZE_DISTANCE_THRESHOLD_PX: Float = 90f
        const val DEFAULT_EXPAND_DISTANCE_THRESHOLD_PX: Float = 880f
        const val DEFAULT_EXPAND_VELOCITY_THRESHOLD_PX_PER_SEC: Float = 5000f
        const val DEFAULT_EXPAND_VELOCITY_MIN_DISTANCE_PX: Float = 160f
        const val DEFAULT_FALLBACK_BOUNDARY_STEP_PX: Float = 140f

        private const val VELOCITY_BUFFER_CAPACITY: Int = 24
        private const val VELOCITY_WINDOW_MS: Long = 120L
        private const val VELOCITY_GAP_RESET_MS: Long = 140L
        private const val MIN_VELOCITY_SAMPLE_MS: Long = 12L
    }
}

/**
 * Allocation-free anchor tracker that computes pixel-accurate vertical scroll deltas across
 * variable-height list items and multi-column grid rows without allocating per-frame maps.
 */
internal class VisibleItemDeltaAnchor {
    private var prevFirstIndex: Int = -1
    private var prevFirstScrollOffset: Int = 0
    private var anchor0Index: Int = -1
    private var anchor0OffsetY: Int = 0
    private var anchor1Index: Int = -1
    private var anchor1OffsetY: Int = 0
    private var anchor2Index: Int = -1
    private var anchor2OffsetY: Int = 0

    fun computeListDelta(
        firstIndex: Int,
        firstScrollOffset: Int,
        visibleItems: List<LazyListItemInfo>,
    ): Float? {
        val delta = computeDeltaInternal(
            firstIndex = firstIndex,
            firstScrollOffset = firstScrollOffset,
            itemCount = visibleItems.size,
            indexAt = { visibleItems[it].index },
            offsetYAt = { visibleItems[it].offset },
        )
        return delta
    }

    fun computeGridDelta(
        firstIndex: Int,
        firstScrollOffset: Int,
        visibleItems: List<LazyGridItemInfo>,
    ): Float? {
        return computeDeltaInternal(
            firstIndex = firstIndex,
            firstScrollOffset = firstScrollOffset,
            itemCount = visibleItems.size,
            indexAt = { visibleItems[it].index },
            offsetYAt = { visibleItems[it].offset.y },
        )
    }

    internal inline fun computeDeltaInternal(
        firstIndex: Int,
        firstScrollOffset: Int,
        itemCount: Int,
        indexAt: (Int) -> Int,
        offsetYAt: (Int) -> Int,
    ): Float? {
        val delta: Float? = when {
            prevFirstIndex < 0 -> null
            firstIndex == prevFirstIndex -> (firstScrollOffset - prevFirstScrollOffset).toFloat()
            else -> findSharedAnchorDelta(itemCount, indexAt, offsetYAt)
        }

        prevFirstIndex = firstIndex
        prevFirstScrollOffset = firstScrollOffset
        if (itemCount > 0) {
            val mid = itemCount / 2
            val last = itemCount - 1
            anchor0Index = indexAt(0)
            anchor0OffsetY = offsetYAt(0)
            anchor1Index = indexAt(mid)
            anchor1OffsetY = offsetYAt(mid)
            anchor2Index = indexAt(last)
            anchor2OffsetY = offsetYAt(last)
        } else {
            anchor0Index = -1
            anchor1Index = -1
            anchor2Index = -1
        }
        return delta
    }

    private inline fun findSharedAnchorDelta(
        itemCount: Int,
        indexAt: (Int) -> Int,
        offsetYAt: (Int) -> Int,
    ): Float? {
        for (i in 0 until itemCount) {
            val idx = indexAt(i)
            val y = offsetYAt(i)
            when (idx) {
                anchor0Index -> return (anchor0OffsetY - y).toFloat()
                anchor1Index -> return (anchor1OffsetY - y).toFloat()
                anchor2Index -> return (anchor2OffsetY - y).toFloat()
            }
        }
        return null
    }
}

/**
 * Connects a vertical [LazyListState] to [LocalAmDockBackdropScrollSignal] so behind-dock GPU
 * luminance sampling pauses during active scroll and runs one debounced settle sample on stop.
 */
@Composable
fun BindDockBackdropScrollState(listState: LazyListState) {
    val scrollSignal = LocalAmDockBackdropScrollSignal.current
    DisposableEffect(scrollSignal, listState) {
        onDispose { scrollSignal?.clearSource(listState) }
    }
    LaunchedEffect(scrollSignal, listState) {
        if (scrollSignal == null) return@LaunchedEffect
        try {
            snapshotFlow { listState.isScrollInProgress }
                .collect { scrolling ->
                    scrollSignal.setSourceScrolling(listState, scrolling)
                }
        } finally {
            scrollSignal.clearSource(listState)
        }
    }
}

/**
 * Connects a vertical [LazyGridState] to [LocalAmDockBackdropScrollSignal] so behind-dock GPU
 * luminance sampling pauses during active scroll and runs one debounced settle sample on stop.
 */
@Composable
fun BindDockBackdropScrollState(gridState: LazyGridState) {
    val scrollSignal = LocalAmDockBackdropScrollSignal.current
    DisposableEffect(scrollSignal, gridState) {
        onDispose { scrollSignal?.clearSource(gridState) }
    }
    LaunchedEffect(scrollSignal, gridState) {
        if (scrollSignal == null) return@LaunchedEffect
        try {
            snapshotFlow { gridState.isScrollInProgress }
                .collect { scrolling ->
                    scrollSignal.setSourceScrolling(gridState, scrolling)
                }
        } finally {
            scrollSignal.clearSource(gridState)
        }
    }
}

/**
 * Requests a single confirming settled behind-dock luminance sample whenever in-page content keys
 * (such as sort order, filter tab, folder location, or search query mode) change without a route
 * stack entry change. Skips the initial composition so route entry sampling is never duplicated.
 */
@Composable
fun RequestDockBackdropResampleOnChange(vararg keys: Any?) {
    val scrollSignal = LocalAmDockBackdropScrollSignal.current
    val initialized = remember { BooleanArray(1) }
    LaunchedEffect(scrollSignal, *keys) {
        if (!initialized[0]) {
            initialized[0] = true
            return@LaunchedEffect
        }
        scrollSignal?.requestSettledSample()
    }
}

/**
 * Binds a [LazyListState] to the bottom dock/MiniPlayer scroll-minimization callback.
 */
@Composable
fun BindDockScrollMinimization(
    listState: LazyListState,
    onScrollMinimizedChanged: (Boolean) -> Unit,
    allowUpwardExpand: Boolean = true,
    suppressMinimizationProvider: () -> Boolean = { false },
) {
    val latestCallback by rememberUpdatedState(onScrollMinimizedChanged)
    val latestSuppressMinimization by rememberUpdatedState(suppressMinimizationProvider)
    val density = LocalDensity.current
    val minimizeDistancePx = with(density) { 32.dp.toPx() }
    val expandDistancePx = with(density) { 320.dp.toPx() }
    val expandVelocityPxPerSec = with(density) { 1850.dp.toPx() }
    val expandVelocityMinDistancePx = with(density) { 56.dp.toPx() }

    BindDockBackdropScrollState(listState)

    LaunchedEffect(
        listState,
        minimizeDistancePx,
        expandDistancePx,
        expandVelocityPxPerSec,
        expandVelocityMinDistancePx,
        allowUpwardExpand,
    ) {
        val tracker = DockScrollMinimizeTracker(
            initialIndex = listState.firstVisibleItemIndex,
            initialOffset = listState.firstVisibleItemScrollOffset,
            topExpandThresholdPx = DockScrollMinimizeTracker.DEFAULT_TOP_EXPAND_THRESHOLD_PX,
            minimizeDistanceThresholdPx = minimizeDistancePx,
            expandDistanceThresholdPx = expandDistancePx,
            expandVelocityThresholdPxPerSec = expandVelocityPxPerSec,
            expandVelocityMinDistancePx = expandVelocityMinDistancePx,
            allowUpwardExpand = allowUpwardExpand,
            clockMs = { SystemClock.uptimeMillis() },
        )
        val deltaAnchor = VisibleItemDeltaAnchor()
        deltaAnchor.computeListDelta(
            firstIndex = listState.firstVisibleItemIndex,
            firstScrollOffset = listState.firstVisibleItemScrollOffset,
            visibleItems = listState.layoutInfo.visibleItemsInfo,
        )
        snapshotFlow {
            packScrollPosition(
                index = listState.firstVisibleItemIndex,
                offset = listState.firstVisibleItemScrollOffset,
            )
        }
            .collect { packed ->
                val index = unpackScrollIndex(packed)
                val offset = unpackScrollOffset(packed)
                val exactDeltaPx = deltaAnchor.computeListDelta(
                    firstIndex = index,
                    firstScrollOffset = offset,
                    visibleItems = listState.layoutInfo.visibleItemsInfo,
                )
                val decision = tracker.onScrollPosition(
                    index = index,
                    offset = offset,
                    scrollDeltaPx = exactDeltaPx,
                )
                if (decision != null && !(decision && latestSuppressMinimization())) {
                    latestCallback(decision)
                }
            }
    }
}

/**
 * Binds a [LazyGridState] to the bottom dock/MiniPlayer scroll-minimization callback.
 */
@Composable
fun BindDockScrollMinimization(
    gridState: LazyGridState,
    onScrollMinimizedChanged: (Boolean) -> Unit,
    allowUpwardExpand: Boolean = true,
    suppressMinimizationProvider: () -> Boolean = { false },
) {
    val latestCallback by rememberUpdatedState(onScrollMinimizedChanged)
    val latestSuppressMinimization by rememberUpdatedState(suppressMinimizationProvider)
    val density = LocalDensity.current
    val minimizeDistancePx = with(density) { 32.dp.toPx() }
    val expandDistancePx = with(density) { 320.dp.toPx() }
    val expandVelocityPxPerSec = with(density) { 1850.dp.toPx() }
    val expandVelocityMinDistancePx = with(density) { 56.dp.toPx() }

    BindDockBackdropScrollState(gridState)

    LaunchedEffect(
        gridState,
        minimizeDistancePx,
        expandDistancePx,
        expandVelocityPxPerSec,
        expandVelocityMinDistancePx,
        allowUpwardExpand,
    ) {
        val tracker = DockScrollMinimizeTracker(
            initialIndex = gridState.firstVisibleItemIndex,
            initialOffset = gridState.firstVisibleItemScrollOffset,
            topExpandThresholdPx = DockScrollMinimizeTracker.DEFAULT_TOP_EXPAND_THRESHOLD_PX,
            minimizeDistanceThresholdPx = minimizeDistancePx,
            expandDistanceThresholdPx = expandDistancePx,
            expandVelocityThresholdPxPerSec = expandVelocityPxPerSec,
            expandVelocityMinDistancePx = expandVelocityMinDistancePx,
            allowUpwardExpand = allowUpwardExpand,
            clockMs = { SystemClock.uptimeMillis() },
        )
        val deltaAnchor = VisibleItemDeltaAnchor()
        deltaAnchor.computeGridDelta(
            firstIndex = gridState.firstVisibleItemIndex,
            firstScrollOffset = gridState.firstVisibleItemScrollOffset,
            visibleItems = gridState.layoutInfo.visibleItemsInfo,
        )
        snapshotFlow {
            packScrollPosition(
                index = gridState.firstVisibleItemIndex,
                offset = gridState.firstVisibleItemScrollOffset,
            )
        }
            .collect { packed ->
                val index = unpackScrollIndex(packed)
                val offset = unpackScrollOffset(packed)
                val exactDeltaPx = deltaAnchor.computeGridDelta(
                    firstIndex = index,
                    firstScrollOffset = offset,
                    visibleItems = gridState.layoutInfo.visibleItemsInfo,
                )
                val decision = tracker.onScrollPosition(
                    index = index,
                    offset = offset,
                    scrollDeltaPx = exactDeltaPx,
                )
                if (decision != null && !(decision && latestSuppressMinimization())) {
                    latestCallback(decision)
                }
            }
    }
}

private fun packScrollPosition(index: Int, offset: Int): Long =
    (index.toLong() shl 32) or (offset.toLong() and 0xFFFF_FFFFL)

private fun unpackScrollIndex(packed: Long): Int = (packed ushr 32).toInt()

private fun unpackScrollOffset(packed: Long): Int = packed.toInt()

/**
 * Pure frame-rate-independent velocity-filtered math for smooth, zero-teleport, zero-flicker
 * scroll-to-top animations across variable-height `LazyColumn` feeds.
 */
internal object SmoothScrollToTopMath {
    private const val ACCEL_TAU_SEC: Float = 0.042f
    private const val DECEL_TAU_SEC: Float = 0.095f
    private const val LANDING_MAX_STEP_TAU_SEC: Float = 0.058f
    private const val MIN_FINISH_SPEED_PX_PER_SEC: Float = 220f
    private const val MIN_DT_SEC: Float = 1f / 240f
    private const val MAX_DT_SEC: Float = 1f / 30f
    private const val LANDING_SNAP_PX: Float = 1.5f
    private const val LANDING_CAP_MIN_REMAINING_PX: Float = 12f

    data class StepResult(
        val nextVelocityPxPerSec: Float,
        val stepPx: Float,
        val reachedTop: Boolean,
    )

    fun estimateRemainingPx(
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffset: Int,
        averageItemStepPx: Float,
    ): Float {
        val safeOffset = firstVisibleItemScrollOffset.coerceAtLeast(0).toFloat()
        if (firstVisibleItemIndex <= 0) return safeOffset
        val safeAvgStep = if (averageItemStepPx.isFinite() && averageItemStepPx > 1f) {
            averageItemStepPx
        } else {
            480f
        }
        return firstVisibleItemIndex * safeAvgStep + safeOffset
    }

    fun computeNextStep(
        remainingPx: Float,
        isFirstItemVisible: Boolean,
        currentVelocityPxPerSec: Float,
        dtSec: Float,
        viewportHeightPx: Float,
    ): StepResult {
        if (!remainingPx.isFinite() || remainingPx <= 0f) {
            return StepResult(0f, 0f, reachedTop = true)
        }
        if (isFirstItemVisible && remainingPx <= LANDING_SNAP_PX) {
            return StepResult(0f, remainingPx, reachedTop = true)
        }
        val safeDt = if (dtSec.isFinite()) dtSec.coerceIn(MIN_DT_SEC, MAX_DT_SEC) else 1f / 60f
        val safeViewport = if (viewportHeightPx.isFinite()) viewportHeightPx.coerceAtLeast(600f) else 2000f
        val maxSpeed = max(safeViewport * 8.5f, remainingPx * 2.6f)
            .coerceAtMost(safeViewport * 26f)
        val targetSpeed = (remainingPx / DECEL_TAU_SEC)
            .coerceIn(MIN_FINISH_SPEED_PX_PER_SEC, maxSpeed)
        val currentVel = if (currentVelocityPxPerSec.isFinite()) {
            currentVelocityPxPerSec.coerceAtLeast(0f)
        } else {
            0f
        }
        val accelBlend = 1f - exp((-safeDt / ACCEL_TAU_SEC).toDouble()).toFloat()
        var nextVel = currentVel + (targetSpeed - currentVel) * accelBlend
        var stepPx = nextVel * safeDt

        if (isFirstItemVisible) {
            // Cap per-frame fraction on item 0 so transitioning from a tall section (e.g. 370dp
            // Hero card) into the compact 80dp Large Title header always eases in smoothly without
            // an abrupt final-frame snap.
            if (remainingPx > LANDING_CAP_MIN_REMAINING_PX) {
                val maxLandingFraction = 1f - exp((-safeDt / LANDING_MAX_STEP_TAU_SEC).toDouble()).toFloat()
                val maxLandingStep = (remainingPx * maxLandingFraction).coerceAtLeast(MIN_FINISH_SPEED_PX_PER_SEC * safeDt)
                if (stepPx > maxLandingStep) {
                    stepPx = maxLandingStep
                    nextVel = stepPx / safeDt
                }
            }
            if (stepPx >= remainingPx - LANDING_SNAP_PX) {
                return StepResult(
                    nextVelocityPxPerSec = 0f,
                    stepPx = remainingPx,
                    reachedTop = true,
                )
            }
        }

        stepPx = stepPx.coerceAtLeast(0.5f)
        return StepResult(
            nextVelocityPxPerSec = nextVel,
            stepPx = stepPx,
            reachedTop = false,
        )
    }
}

/**
 * Smoothly glides this [LazyListState] back to item `0`, offset `0` with C1 ease-in and
 * exponential deceleration tail, avoiding `animateScrollToItem`'s teleport snaps and mid-flight
 * restart hitches on variable-height feeds. Yields immediately if the user touches the list.
 */
internal suspend fun LazyListState.smoothScrollToTop(
    viewportHeightFallbackPx: Float = 2000f,
) {
    if (isScrollPositionAtTop(firstVisibleItemIndex, firstVisibleItemScrollOffset)) {
        if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset > 0) {
            scroll(MutatePriority.Default) {
                scrollBy(-firstVisibleItemScrollOffset.toFloat())
            }
        }
        return
    }
    scroll(MutatePriority.Default) {
        var velocityPxPerSec = 0f
        var prevFrameNanos = 0L
        var stalledFrames = 0
        var smoothedAvgStepPx = 0f
        while (true) {
            val frameNanos = withFrameNanos { it }
            val dtSec = if (prevFrameNanos == 0L) {
                1f / 120f
            } else {
                (frameNanos - prevFrameNanos) / 1_000_000_000f
            }
            prevFrameNanos = frameNanos

            val firstIndex = firstVisibleItemIndex
            val firstOffset = firstVisibleItemScrollOffset
            if (firstIndex == 0 && firstOffset <= 0) break

            val layout = layoutInfo
            val visibleItems = layout.visibleItemsInfo
            val rawAvgStepPx = if (visibleItems.isNotEmpty()) {
                var sum = 0
                for (i in visibleItems.indices) {
                    sum += visibleItems[i].size + layout.mainAxisItemSpacing
                }
                (sum.toFloat() / visibleItems.size.toFloat()).coerceAtLeast(48f)
            } else {
                480f
            }
            smoothedAvgStepPx = if (smoothedAvgStepPx <= 0f) {
                rawAvgStepPx
            } else {
                smoothedAvgStepPx + (rawAvgStepPx - smoothedAvgStepPx) * 0.2f
            }

            val viewportHeight = (layout.viewportEndOffset - layout.viewportStartOffset)
                .toFloat()
                .takeIf { it > 100f } ?: viewportHeightFallbackPx

            val remainingPx = SmoothScrollToTopMath.estimateRemainingPx(
                firstVisibleItemIndex = firstIndex,
                firstVisibleItemScrollOffset = firstOffset,
                averageItemStepPx = smoothedAvgStepPx,
            )
            val step = SmoothScrollToTopMath.computeNextStep(
                remainingPx = remainingPx,
                isFirstItemVisible = firstIndex == 0,
                currentVelocityPxPerSec = velocityPxPerSec,
                dtSec = dtSec,
                viewportHeightPx = viewportHeight,
            )
            if (step.stepPx <= 0f) break

            val scrollDelta = if (step.reachedTop && firstIndex == 0) {
                -(step.stepPx + 1f)
            } else {
                -step.stepPx
            }
            val consumed = scrollBy(scrollDelta)
            velocityPxPerSec = step.nextVelocityPxPerSec
            if (step.reachedTop && firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) {
                break
            }
            if (abs(consumed) < 0.05f) {
                stalledFrames += 1
                if (stalledFrames >= 2) break
            } else {
                stalledFrames = 0
            }
        }
    }
}
