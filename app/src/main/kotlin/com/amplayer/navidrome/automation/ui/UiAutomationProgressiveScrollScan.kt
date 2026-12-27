package com.amplayer.navidrome.automation.ui

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.automation.navigation.UiAlignMode
import com.amplayer.navidrome.core.automation.navigation.UiViewportAligner
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlinx.coroutines.ensureActive

internal data class ProgressiveScrollScanOutcome(
    val found: Boolean,
    val aligned: Boolean,
    val actualAlignErrorDp: Float? = null,
    val stepsTaken: Int = 0,
    val wrappedToTop: Boolean = false,
)

/**
 * Resolves the registered scroll container owning [targetId]: exact ID match -> longest dot-prefix
 * ancestor match -> active [currentPage] container.
 */
internal fun resolveOwningScrollContainer(
    targetId: String,
    currentPage: String,
    containers: Map<String, RegisteredScrollContainer>,
): RegisteredScrollContainer? {
    containers[targetId]?.let { return it }
    var cursor = targetId
    while (true) {
        val dot = cursor.lastIndexOf('.')
        if (dot <= 0) break
        cursor = cursor.substring(0, dot)
        containers[cursor]?.let { return it }
        containers["$cursor.list"]?.let { return it }
        containers["$cursor.scroll"]?.let { return it }
    }
    return containers[currentPage]
        ?: containers["$currentPage.list"]
        ?: containers["$currentPage.scroll"]
}

/**
 * Generic bounded progressive scroll-scan over any scrollable container.
 * Returns immediately if the target is already visible and no explicit alignment was requested;
 * otherwise scrolls forward in overlapping viewport steps (and wraps once to top if started
 * mid-list), checking coroutine cancellation on every step, then aligns per [align]/[offsetPx].
 */
internal suspend fun progressiveScrollScanForTarget(
    findTargetBoundsPx: () -> Rect?,
    viewportHeightPx: Float,
    topInsetPx: Float,
    bottomInsetPx: Float,
    imeInsetPx: Float,
    density: Float,
    align: UiAlignMode?,
    offsetPx: Float,
    canScrollForward: () -> Boolean,
    isAtTop: () -> Boolean,
    scrollByPx: suspend (Float) -> Float,
    scrollToTop: suspend () -> Unit,
    awaitFrame: suspend () -> Unit,
    maxSteps: Int = DEFAULT_MAX_PROGRESSIVE_SCAN_STEPS,
): ProgressiveScrollScanOutcome {
    val safeDensity = if (density.isFinite() && density > 0f) density else 1f
    val stepPx = if (viewportHeightPx > 0f) {
        (viewportHeightPx * SCAN_VIEWPORT_STEP_FRACTION).coerceAtLeast(MIN_SCAN_STEP_DP * safeDensity)
    } else {
        DEFAULT_SCAN_STEP_DP * safeDensity
    }
    fun isRectVisible(rect: Rect?): Boolean =
        rect != null && !rect.isEmpty && (viewportHeightPx <= 0f || (rect.bottom > 0f && rect.top < viewportHeightPx))

    val initialBounds = findTargetBoundsPx()
    val hasExplicitAlign = align != null || offsetPx != 0f
    if (isRectVisible(initialBounds) && !hasExplicitAlign) {
        return ProgressiveScrollScanOutcome(found = true, aligned = false, stepsTaken = 0)
    }

    var steps = 0
    var wrappedToTop = false
    val startedMidList = !isAtTop()

    suspend fun scanForwardUntilFound() {
        while (steps < maxSteps && findTargetBoundsPx() == null) {
            coroutineContext.ensureActive()
            if (!canScrollForward()) break
            val consumed = scrollByPx(stepPx)
            steps += 1
            awaitFrame()
            if (abs(consumed) < MIN_CONSUMED_PX && !canScrollForward()) break
        }
    }

    if (initialBounds == null) {
        scanForwardUntilFound()
        if (findTargetBoundsPx() == null && startedMidList && steps < maxSteps) {
            coroutineContext.ensureActive()
            wrappedToTop = true
            scrollToTop()
            awaitFrame()
            scanForwardUntilFound()
        }
    }

    var foundBounds = findTargetBoundsPx()
    if (foundBounds == null) {
        coroutineContext.ensureActive()
        awaitFrame()
        foundBounds = findTargetBoundsPx()
    }
    if (foundBounds == null) {
        return ProgressiveScrollScanOutcome(found = false, aligned = false, stepsTaken = steps, wrappedToTop = wrappedToTop)
    }

    val effectiveAlign = align ?: UiAlignMode.CENTER
    val itemHeightPx = (foundBounds.bottom - foundBounds.top).coerceAtLeast(0f)
    val desiredTop = UiViewportAligner.computeDesiredItemTopPx(
        viewportHeightPx = viewportHeightPx,
        topInsetPx = topInsetPx,
        bottomInsetPx = bottomInsetPx,
        imeInsetPx = imeInsetPx,
        itemHeightPx = itemHeightPx,
        align = effectiveAlign,
        offsetPx = offsetPx,
        currentItemTopPx = foundBounds.top,
    )
    val deltaPx = foundBounds.top - desiredTop
    val shouldAlign = hasExplicitAlign || !isRectVisible(foundBounds) || abs(deltaPx) >= 1f
    if (!shouldAlign || !deltaPx.isFinite()) {
        return ProgressiveScrollScanOutcome(
            found = true,
            aligned = false,
            actualAlignErrorDp = 0f,
            stepsTaken = steps,
            wrappedToTop = wrappedToTop,
        )
    }
    coroutineContext.ensureActive()
    scrollByPx(deltaPx)
    awaitFrame()
    val afterBounds = findTargetBoundsPx()
    val actualTop = afterBounds?.top ?: desiredTop
    val alignErr = UiViewportAligner.computeClampedAlignErrorDp(desiredTop, actualTop, safeDensity)
    return ProgressiveScrollScanOutcome(
        found = true,
        aligned = true,
        actualAlignErrorDp = alignErr,
        stepsTaken = steps,
        wrappedToTop = wrappedToTop,
    )
}

internal const val DEFAULT_MAX_PROGRESSIVE_SCAN_STEPS: Int = 40
private const val SCAN_VIEWPORT_STEP_FRACTION: Float = 0.75f
private const val MIN_SCAN_STEP_DP: Float = 160f
private const val DEFAULT_SCAN_STEP_DP: Float = 420f
private const val MIN_CONSUMED_PX: Float = 1f
