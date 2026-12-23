package com.amplayer.navidrome.ui.navigation

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged

@Immutable
data class ScrollPositionSnapshot(
    val firstVisibleItemIndex: Int,
    val firstVisibleItemScrollOffset: Int,
)

/**
 * Pure scroll-position checkpoint that preserves exact `(firstVisibleItemIndex, scrollOffset)`
 * across detail navigation, route remounts, and transient Paging / async reloads without ever
 * fighting intentional user scrolls, sort changes, or tab scroll-to-top actions.
 */
@Stable
class BrowseScrollAnchor {
    var savedPosition: ScrollPositionSnapshot? = null
        private set

    var pendingRestore: ScrollPositionSnapshot? = null
        private set

    var isExplicitPositioningActive: Boolean = false
        private set

    // Must be paired with commitExplicitPositioning (typically in try/finally) so transient-reset
    // restoration resumes once programmatic positioning settles.
    fun beginExplicitPositioning(
        targetIndex: Int,
        targetOffsetPx: Int,
    ) {
        isExplicitPositioningActive = true
        pendingRestore = null
        savedPosition = ScrollPositionSnapshot(
            firstVisibleItemIndex = targetIndex.coerceAtLeast(0),
            firstVisibleItemScrollOffset = targetOffsetPx.coerceAtLeast(0),
        )
    }

    fun commitExplicitPositioning(
        actualIndex: Int,
        actualOffsetPx: Int,
    ) {
        isExplicitPositioningActive = false
        pendingRestore = null
        savedPosition = ScrollPositionSnapshot(
            firstVisibleItemIndex = actualIndex.coerceAtLeast(0),
            firstVisibleItemScrollOffset = actualOffsetPx.coerceAtLeast(0),
        )
    }

    fun recordObservedPosition(
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffset: Int,
        totalItemsCount: Int,
        isScrollInProgress: Boolean,
    ) {
        if (isExplicitPositioningActive) return
        if (totalItemsCount <= 0) return
        val safeIndex = firstVisibleItemIndex.coerceAtLeast(0)
        val safeOffset = firstVisibleItemScrollOffset.coerceAtLeast(0)
        val pending = pendingRestore
        if (pending != null) {
            if (isScrollInProgress) {
                pendingRestore = null
                savedPosition = ScrollPositionSnapshot(safeIndex, safeOffset)
            }
            return
        }
        val previous = savedPosition
        if (
            previous != null &&
            (previous.firstVisibleItemIndex > 0 || previous.firstVisibleItemScrollOffset > 0) &&
            safeIndex == 0 &&
            safeOffset == 0 &&
            !isScrollInProgress
        ) {
            pendingRestore = previous
            return
        }
        savedPosition = ScrollPositionSnapshot(safeIndex, safeOffset)
    }

    fun captureBeforeNavigation(
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffset: Int,
    ) {
        isExplicitPositioningActive = false
        val snapshot = ScrollPositionSnapshot(
            firstVisibleItemIndex = firstVisibleItemIndex.coerceAtLeast(0),
            firstVisibleItemScrollOffset = firstVisibleItemScrollOffset.coerceAtLeast(0),
        )
        savedPosition = snapshot
        pendingRestore = snapshot.takeIf { it.firstVisibleItemIndex > 0 || it.firstVisibleItemScrollOffset > 0 }
    }

    fun clear() {
        isExplicitPositioningActive = false
        savedPosition = null
        pendingRestore = null
    }

    fun resolvePendingRestore(
        currentIndex: Int,
        currentOffset: Int,
        totalItemsCount: Int,
        isScrollInProgress: Boolean,
    ): ScrollPositionSnapshot? {
        if (isExplicitPositioningActive) return null
        if (isScrollInProgress) {
            pendingRestore = null
            return null
        }
        val target = pendingRestore ?: return null
        if (totalItemsCount <= target.firstVisibleItemIndex) {
            return null
        }
        if (currentIndex == target.firstVisibleItemIndex && currentOffset == target.firstVisibleItemScrollOffset) {
            pendingRestore = null
            return null
        }
        return target
    }

    fun markRestored(target: ScrollPositionSnapshot) {
        if (pendingRestore == target) {
            pendingRestore = null
        }
        savedPosition = target
    }
}

@Composable
fun rememberBrowseScrollAnchor(): BrowseScrollAnchor = remember { BrowseScrollAnchor() }

@Composable
internal fun BindBrowseScrollAnchor(
    listState: LazyListState,
    anchor: BrowseScrollAnchor,
    itemCountHint: Int,
) {
    LaunchedEffect(listState, anchor) {
        snapshotFlow {
            ScrollObservation(
                index = listState.firstVisibleItemIndex,
                offset = listState.firstVisibleItemScrollOffset,
                totalItems = listState.layoutInfo.totalItemsCount,
                scrolling = listState.isScrollInProgress,
            )
        }.distinctUntilChanged().collect { obs ->
            if (anchor.isExplicitPositioningActive) return@collect
            anchor.recordObservedPosition(
                firstVisibleItemIndex = obs.index,
                firstVisibleItemScrollOffset = obs.offset,
                totalItemsCount = obs.totalItems,
                isScrollInProgress = obs.scrolling,
            )
            val restoreTarget = anchor.resolvePendingRestore(
                currentIndex = obs.index,
                currentOffset = obs.offset,
                totalItemsCount = obs.totalItems,
                isScrollInProgress = obs.scrolling,
            )
            if (restoreTarget != null) {
                listState.scrollToItem(
                    index = restoreTarget.firstVisibleItemIndex,
                    scrollOffset = restoreTarget.firstVisibleItemScrollOffset,
                )
                anchor.markRestored(restoreTarget)
            }
        }
    }
    LaunchedEffect(listState, anchor, itemCountHint) {
        if (anchor.isExplicitPositioningActive) return@LaunchedEffect
        val total = maxOf(listState.layoutInfo.totalItemsCount, itemCountHint)
        val restoreTarget = anchor.resolvePendingRestore(
            currentIndex = listState.firstVisibleItemIndex,
            currentOffset = listState.firstVisibleItemScrollOffset,
            totalItemsCount = total,
            isScrollInProgress = listState.isScrollInProgress,
        )
        if (restoreTarget != null && listState.layoutInfo.totalItemsCount > restoreTarget.firstVisibleItemIndex) {
            listState.scrollToItem(
                index = restoreTarget.firstVisibleItemIndex,
                scrollOffset = restoreTarget.firstVisibleItemScrollOffset,
            )
            anchor.markRestored(restoreTarget)
        }
    }
}

@Composable
internal fun BindBrowseScrollAnchor(
    gridState: LazyGridState,
    anchor: BrowseScrollAnchor,
    itemCountHint: Int,
) {
    LaunchedEffect(gridState, anchor) {
        snapshotFlow {
            ScrollObservation(
                index = gridState.firstVisibleItemIndex,
                offset = gridState.firstVisibleItemScrollOffset,
                totalItems = gridState.layoutInfo.totalItemsCount,
                scrolling = gridState.isScrollInProgress,
            )
        }.distinctUntilChanged().collect { obs ->
            if (anchor.isExplicitPositioningActive) return@collect
            anchor.recordObservedPosition(
                firstVisibleItemIndex = obs.index,
                firstVisibleItemScrollOffset = obs.offset,
                totalItemsCount = obs.totalItems,
                isScrollInProgress = obs.scrolling,
            )
            val restoreTarget = anchor.resolvePendingRestore(
                currentIndex = obs.index,
                currentOffset = obs.offset,
                totalItemsCount = obs.totalItems,
                isScrollInProgress = obs.scrolling,
            )
            if (restoreTarget != null) {
                gridState.scrollToItem(
                    index = restoreTarget.firstVisibleItemIndex,
                    scrollOffset = restoreTarget.firstVisibleItemScrollOffset,
                )
                anchor.markRestored(restoreTarget)
            }
        }
    }
    LaunchedEffect(gridState, anchor, itemCountHint) {
        if (anchor.isExplicitPositioningActive) return@LaunchedEffect
        val total = maxOf(gridState.layoutInfo.totalItemsCount, itemCountHint)
        val restoreTarget = anchor.resolvePendingRestore(
            currentIndex = gridState.firstVisibleItemIndex,
            currentOffset = gridState.firstVisibleItemScrollOffset,
            totalItemsCount = total,
            isScrollInProgress = gridState.isScrollInProgress,
        )
        if (restoreTarget != null && gridState.layoutInfo.totalItemsCount > restoreTarget.firstVisibleItemIndex) {
            gridState.scrollToItem(
                index = restoreTarget.firstVisibleItemIndex,
                scrollOffset = restoreTarget.firstVisibleItemScrollOffset,
            )
            anchor.markRestored(restoreTarget)
        }
    }
}

private data class ScrollObservation(
    val index: Int,
    val offset: Int,
    val totalItems: Int,
    val scrolling: Boolean,
)
