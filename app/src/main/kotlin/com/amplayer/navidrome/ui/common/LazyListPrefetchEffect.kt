package com.amplayer.navidrome.ui.common

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Pure boundary predicate shared by detail and library list/grid scroll-prefetch observers.
 *
 * Preserves the exact `-1` fallback for detail lists when [LazyListLayoutInfo.visibleItemsInfo]
 * is empty (for example, `lastVisibleIndex = -1`, `totalItemsCount = 5`, `threshold = 15` yields `true`),
 * and the `0` fallback for library lists/grids when `visibleItemsInfo` is empty.
 */
internal fun shouldTriggerListPrefetch(
    lastVisibleIndex: Int,
    totalItemsCount: Int,
    threshold: Int,
): Boolean = totalItemsCount > 0 && lastVisibleIndex >= totalItemsCount - threshold

internal fun extractLazyListPrefetchProgress(
    layoutInfo: LazyListLayoutInfo,
): Pair<Int, Int> {
    val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
    return lastVisible to layoutInfo.totalItemsCount
}

internal fun extractLibraryLazyListPrefetchProgress(
    layoutInfo: LazyListLayoutInfo,
): Pair<Int, Int> {
    val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
    return lastVisible to layoutInfo.totalItemsCount
}

internal fun extractLibraryLazyGridPrefetchProgress(
    layoutInfo: LazyGridLayoutInfo,
): Pair<Int, Int> {
    val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
    return lastVisible to layoutInfo.totalItemsCount
}

internal suspend fun collectDetailListPrefetch(
    readProgress: () -> Pair<Int, Int>,
    threshold: Int,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    loadMoreError: String?,
    onLoadMore: (() -> Unit)?,
    readLatestHasMore: () -> Boolean = { hasMore },
    readLatestIsLoadingMore: () -> Boolean = { isLoadingMore },
    readLatestLoadMoreError: () -> String? = { loadMoreError },
    readLatestOnLoadMore: () -> (() -> Unit)? = { onLoadMore },
) {
    if (!hasMore || isLoadingMore || loadMoreError != null || onLoadMore == null) {
        return
    }
    snapshotFlow(readProgress)
        .distinctUntilChanged()
        .collect { (lastVisible, total) ->
            if (
                shouldTriggerListPrefetch(
                    lastVisibleIndex = lastVisible,
                    totalItemsCount = total,
                    threshold = threshold,
                ) &&
                readLatestHasMore() &&
                !readLatestIsLoadingMore() &&
                readLatestLoadMoreError() == null
            ) {
                readLatestOnLoadMore()?.invoke()
            }
        }
}

internal suspend fun collectLibraryListPrefetch(
    readProgress: () -> Pair<Int, Int>,
    enabled: Boolean,
    threshold: Int,
    readLatestOnLoadMore: () -> () -> Unit,
) {
    if (!enabled) {
        return
    }
    snapshotFlow(readProgress)
        .distinctUntilChanged()
        .collect { (lastVisible, total) ->
            if (
                shouldTriggerListPrefetch(
                    lastVisibleIndex = lastVisible,
                    totalItemsCount = total,
                    threshold = threshold,
                )
            ) {
                readLatestOnLoadMore().invoke()
            }
        }
}

/**
 * Ultra-thin Compose scroll-prefetch observer shared by Album, Playlist, and Podcast detail lists.
 *
 * Keeps the exact `LaunchedEffect(listState, hasMore, isLoadingMore, loadMoreError, itemCount)`
 * restart keyset, four [rememberUpdatedState] guards, `-1` empty-visible fallback, and
 * [distinctUntilChanged] deduplication so 120Hz scrolling triggers zero redundant recompositions.
 */
@Composable
internal fun DetailLazyListPrefetchEffect(
    listState: LazyListState,
    itemCount: Int,
    threshold: Int,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    loadMoreError: String?,
    onLoadMore: (() -> Unit)?,
) {
    val latestOnLoadMore by rememberUpdatedState(onLoadMore)
    val latestHasMore by rememberUpdatedState(hasMore)
    val latestIsLoadingMore by rememberUpdatedState(isLoadingMore)
    val latestLoadMoreError by rememberUpdatedState(loadMoreError)
    LaunchedEffect(listState, hasMore, isLoadingMore, loadMoreError, itemCount) {
        collectDetailListPrefetch(
            readProgress = { extractLazyListPrefetchProgress(listState.layoutInfo) },
            threshold = threshold,
            hasMore = hasMore,
            isLoadingMore = isLoadingMore,
            loadMoreError = loadMoreError,
            onLoadMore = onLoadMore,
            readLatestHasMore = { latestHasMore },
            readLatestIsLoadingMore = { latestIsLoadingMore },
            readLatestLoadMoreError = { latestLoadMoreError },
            readLatestOnLoadMore = { latestOnLoadMore },
        )
    }
}

/**
 * Thin Compose scroll-prefetch observer for library LazyColumn screens (Songs, Artists, Playlists).
 *
 * Strictly preserves the `0` fallback when `visibleItemsInfo` is empty and restarts whenever
 * `(listState, enabled, triggerKey)` changes.
 */
@Composable
internal fun LibraryLazyListPrefetchEffect(
    listState: LazyListState,
    enabled: Boolean,
    triggerKey: Any?,
    threshold: Int,
    onLoadMore: () -> Unit,
) {
    val latestOnLoadMore by rememberUpdatedState(onLoadMore)
    LaunchedEffect(listState, enabled, triggerKey) {
        collectLibraryListPrefetch(
            readProgress = { extractLibraryLazyListPrefetchProgress(listState.layoutInfo) },
            enabled = enabled,
            threshold = threshold,
            readLatestOnLoadMore = { latestOnLoadMore },
        )
    }
}

/**
 * Thin Compose scroll-prefetch observer for library LazyVerticalGrid screens (Albums).
 *
 * Strictly preserves the `0` fallback when `visibleItemsInfo` is empty and restarts whenever
 * `(gridState, enabled, triggerKey)` changes.
 */
@Composable
internal fun LibraryLazyGridPrefetchEffect(
    gridState: LazyGridState,
    enabled: Boolean,
    triggerKey: Any?,
    threshold: Int,
    onLoadMore: () -> Unit,
) {
    val latestOnLoadMore by rememberUpdatedState(onLoadMore)
    LaunchedEffect(gridState, enabled, triggerKey) {
        collectLibraryListPrefetch(
            readProgress = { extractLibraryLazyGridPrefetchProgress(gridState.layoutInfo) },
            enabled = enabled,
            threshold = threshold,
            readLatestOnLoadMore = { latestOnLoadMore },
        )
    }
}
