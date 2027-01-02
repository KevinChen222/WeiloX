package com.amplayer.navidrome.ui.common

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import com.amplayer.navidrome.ui.ALBUM_LOAD_MORE_PREFETCH_THRESHOLD
import com.amplayer.navidrome.ui.PLAYLIST_LOAD_MORE_PREFETCH_THRESHOLD
import com.amplayer.navidrome.ui.PODCAST_LOAD_MORE_PREFETCH_THRESHOLD
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DetailListPrefetchPolicyTest {

    @Test
    fun `exact threshold boundaries for total 100 across Album Playlist and Podcast`() {
        assertEquals(15, ALBUM_LOAD_MORE_PREFETCH_THRESHOLD)
        assertEquals(18, PLAYLIST_LOAD_MORE_PREFETCH_THRESHOLD)
        assertEquals(10, PODCAST_LOAD_MORE_PREFETCH_THRESHOLD)

        // Album (threshold 15): 84 -> false, 85 -> true
        assertFalse(shouldTriggerListPrefetch(lastVisibleIndex = 84, totalItemsCount = 100, threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD))
        assertTrue(shouldTriggerListPrefetch(lastVisibleIndex = 85, totalItemsCount = 100, threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD))

        // Playlist (threshold 18): 81 -> false, 82 -> true
        assertFalse(shouldTriggerListPrefetch(lastVisibleIndex = 81, totalItemsCount = 100, threshold = PLAYLIST_LOAD_MORE_PREFETCH_THRESHOLD))
        assertTrue(shouldTriggerListPrefetch(lastVisibleIndex = 82, totalItemsCount = 100, threshold = PLAYLIST_LOAD_MORE_PREFETCH_THRESHOLD))

        // Podcast (threshold 10): 89 -> false, 90 -> true
        assertFalse(shouldTriggerListPrefetch(lastVisibleIndex = 89, totalItemsCount = 100, threshold = PODCAST_LOAD_MORE_PREFETCH_THRESHOLD))
        assertTrue(shouldTriggerListPrefetch(lastVisibleIndex = 90, totalItemsCount = 100, threshold = PODCAST_LOAD_MORE_PREFETCH_THRESHOLD))
    }

    @Test
    fun `shifting any detail threshold by 1 fails its boundary contract`() {
        fun matchesExactBoundary(threshold: Int, total: Int, justBelow: Int, atBoundary: Int): Boolean =
            !shouldTriggerListPrefetch(lastVisibleIndex = justBelow, totalItemsCount = total, threshold = threshold) &&
                shouldTriggerListPrefetch(lastVisibleIndex = atBoundary, totalItemsCount = total, threshold = threshold)

        // Album 15 -> boundary 84/85
        assertTrue(matchesExactBoundary(ALBUM_LOAD_MORE_PREFETCH_THRESHOLD, total = 100, justBelow = 84, atBoundary = 85))
        assertFalse(matchesExactBoundary(ALBUM_LOAD_MORE_PREFETCH_THRESHOLD - 1, total = 100, justBelow = 84, atBoundary = 85))
        assertFalse(matchesExactBoundary(ALBUM_LOAD_MORE_PREFETCH_THRESHOLD + 1, total = 100, justBelow = 84, atBoundary = 85))

        // Playlist 18 -> boundary 81/82
        assertTrue(matchesExactBoundary(PLAYLIST_LOAD_MORE_PREFETCH_THRESHOLD, total = 100, justBelow = 81, atBoundary = 82))
        assertFalse(matchesExactBoundary(PLAYLIST_LOAD_MORE_PREFETCH_THRESHOLD - 1, total = 100, justBelow = 81, atBoundary = 82))
        assertFalse(matchesExactBoundary(PLAYLIST_LOAD_MORE_PREFETCH_THRESHOLD + 1, total = 100, justBelow = 81, atBoundary = 82))

        // Podcast 10 -> boundary 89/90
        assertTrue(matchesExactBoundary(PODCAST_LOAD_MORE_PREFETCH_THRESHOLD, total = 100, justBelow = 89, atBoundary = 90))
        assertFalse(matchesExactBoundary(PODCAST_LOAD_MORE_PREFETCH_THRESHOLD - 1, total = 100, justBelow = 89, atBoundary = 90))
        assertFalse(matchesExactBoundary(PODCAST_LOAD_MORE_PREFETCH_THRESHOLD + 1, total = 100, justBelow = 89, atBoundary = 90))
    }

    @Test
    fun `empty visible items defaults to -1 and strictly preserves -1 ge total minus threshold`() = runTest {
        val emptySmallLayout = FakeLazyListLayoutInfo(visibleIndices = emptyList(), totalItemsCount = 5)
        assertEquals(-1 to 5, extractLazyListPrefetchProgress(emptySmallLayout))
        assertTrue(shouldTriggerListPrefetch(lastVisibleIndex = -1, totalItemsCount = 5, threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD))

        // Boundary around -1 with threshold 15: total 14 -> -1 >= -1 (true), total 15 -> -1 >= 0 (false)
        assertTrue(shouldTriggerListPrefetch(lastVisibleIndex = -1, totalItemsCount = 14, threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD))
        assertFalse(shouldTriggerListPrefetch(lastVisibleIndex = -1, totalItemsCount = 15, threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD))
        assertFalse(shouldTriggerListPrefetch(lastVisibleIndex = -1, totalItemsCount = 20, threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD))

        val layoutState = mutableStateOf<LazyListLayoutInfo>(emptySmallLayout)
        var calls = 0
        val job = launch {
            collectDetailListPrefetch(
                readProgress = { extractLazyListPrefetchProgress(layoutState.value) },
                threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD,
                hasMore = true,
                isLoadingMore = false,
                loadMoreError = null,
                onLoadMore = { calls += 1 },
            )
        }
        try {
            runCurrent()
            assertEquals(1, calls)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `total 0 and guard states never trigger prefetch and keep manual retry functional`() = runTest {
        assertFalse(shouldTriggerListPrefetch(lastVisibleIndex = -1, totalItemsCount = 0, threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD))
        assertFalse(shouldTriggerListPrefetch(lastVisibleIndex = 0, totalItemsCount = 0, threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD))

        val emptyTotalLayout = mutableStateOf<LazyListLayoutInfo>(
            FakeLazyListLayoutInfo(visibleIndices = emptyList(), totalItemsCount = 0),
        )
        var calls = 0
        val totalZeroJob = launch {
            collectDetailListPrefetch(
                readProgress = { extractLazyListPrefetchProgress(emptyTotalLayout.value) },
                threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD,
                hasMore = true,
                isLoadingMore = false,
                loadMoreError = null,
                onLoadMore = { calls += 1 },
            )
        }
        try {
            runCurrent()
            assertEquals(0, calls)
        } finally {
            totalZeroJob.cancelAndJoin()
        }

        // Guarded states return immediately without firing automatic prefetch
        val nearBottom = { 90 to 100 }
        var manualRetryCount = 0
        val retryAction = { manualRetryCount += 1 }

        collectDetailListPrefetch(
            readProgress = nearBottom,
            threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD,
            hasMore = false,
            isLoadingMore = false,
            loadMoreError = null,
            onLoadMore = { calls += 1 },
        )
        collectDetailListPrefetch(
            readProgress = nearBottom,
            threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD,
            hasMore = true,
            isLoadingMore = true,
            loadMoreError = null,
            onLoadMore = { calls += 1 },
        )
        collectDetailListPrefetch(
            readProgress = nearBottom,
            threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD,
            hasMore = true,
            isLoadingMore = false,
            loadMoreError = "Network timeout",
            onLoadMore = retryAction,
        )
        collectDetailListPrefetch(
            readProgress = nearBottom,
            threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD,
            hasMore = true,
            isLoadingMore = false,
            loadMoreError = null,
            onLoadMore = null,
        )
        assertEquals(0, calls)
        assertEquals(0, manualRetryCount)

        // Manual retry remains completely unaffected while error blocks automatic scroll prefetch
        retryAction()
        assertEquals(1, manualRetryCount)
    }

    @Test
    fun `same lastVisible index reacts when total items count changes`() = runTest {
        val lastVisible = mutableIntStateOf(85)
        val total = mutableIntStateOf(110)
        var calls = 0

        val job = launch {
            collectDetailListPrefetch(
                readProgress = { lastVisible.intValue to total.intValue },
                threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD,
                hasMore = true,
                isLoadingMore = false,
                loadMoreError = null,
                onLoadMore = { calls += 1 },
            )
        }
        try {
            runCurrent()
            // 85 < 110 - 15 (95) -> no trigger
            assertEquals(0, calls)

            // Same lastVisible (85), total changes 110 -> 100 (85 >= 85) -> triggers
            total.intValue = 100
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(1, calls)

            // Same lastVisible (85), total grows to 120 (85 < 105) -> does not trigger
            total.intValue = 120
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(1, calls)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `repeated scroll emissions at same lastVisible and total are deduplicated by distinctUntilChanged`() = runTest {
        val scrollOffsetPx = mutableIntStateOf(0)
        val lastVisible = mutableIntStateOf(85)
        val total = mutableIntStateOf(100)
        var snapshotReads = 0
        var calls = 0

        val job = launch {
            collectDetailListPrefetch(
                readProgress = {
                    // Reading scrollOffsetPx mimics reading listState.layoutInfo on every scroll frame.
                    scrollOffsetPx.intValue
                    snapshotReads += 1
                    lastVisible.intValue to total.intValue
                },
                threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD,
                hasMore = true,
                isLoadingMore = false,
                loadMoreError = null,
                onLoadMore = { calls += 1 },
            )
        }
        try {
            runCurrent()
            assertEquals(1, calls)
            val readsAfterInitial = snapshotReads

            // Simulate multiple 120Hz scroll frames within the same last visible item
            repeat(5) { step ->
                scrollOffsetPx.intValue = (step + 1) * 16
                Snapshot.sendApplyNotifications()
                runCurrent()
            }
            assertTrue("Snapshot block must re-evaluate on scroll offset changes", snapshotReads > readsAfterInitial)
            assertEquals("Identical (lastVisible, total) pairs must not re-trigger prefetch", 1, calls)

            // Advancing to the next visible item inside the threshold emits a new distinct pair
            lastVisible.intValue = 86
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(2, calls)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `short list after load still below one viewport retriggers when itemCount updates`() = runTest {
        val listState = LazyListState()
        val layout = mutableStateOf<LazyListLayoutInfo>(
            FakeLazyListLayoutInfo(visibleIndices = (0..4).toList(), totalItemsCount = 5),
        )
        var calls = 0
        val driver = PrefetchEffectKeyDriver(
            scope = this,
            readProgress = { extractLazyListPrefetchProgress(layout.value) },
            threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD,
        )
        try {
            // Page 1 loaded with 5 items (still < 1 viewport and < threshold 15) -> triggers page 2
            driver.recompose(
                listState = listState,
                itemCount = 5,
                hasMore = true,
                isLoadingMore = false,
                loadMoreError = null,
                onLoadMore = { calls += 1 },
            )
            runCurrent()
            assertEquals(1, calls)

            // In-flight page 2 loading -> key changes, cancels collector
            driver.recompose(
                listState = listState,
                itemCount = 5,
                hasMore = true,
                isLoadingMore = true,
                loadMoreError = null,
                onLoadMore = { calls += 1 },
            )
            runCurrent()
            assertEquals(1, calls)

            // Page 2 finishes with 3 more items (8 total, still < 1 viewport) -> restarts & triggers page 3
            layout.value = FakeLazyListLayoutInfo(visibleIndices = (0..7).toList(), totalItemsCount = 8)
            Snapshot.sendApplyNotifications()
            driver.recompose(
                listState = listState,
                itemCount = 8,
                hasMore = true,
                isLoadingMore = false,
                loadMoreError = null,
                onLoadMore = { calls += 1 },
            )
            runCurrent()
            assertEquals(2, calls)

            // Even if itemCount changes without toggling isLoadingMore, itemCount key restarts observer
            layout.value = FakeLazyListLayoutInfo(visibleIndices = (0..9).toList(), totalItemsCount = 10)
            Snapshot.sendApplyNotifications()
            driver.recompose(
                listState = listState,
                itemCount = 10,
                hasMore = true,
                isLoadingMore = false,
                loadMoreError = null,
                onLoadMore = { calls += 1 },
            )
            runCurrent()
            assertEquals(3, calls)
        } finally {
            driver.dispose()
        }
    }

    @Test
    fun `error A to error B to null restarts effect and resumes automatic prefetch`() = runTest {
        val listState = LazyListState()
        val lastVisible = mutableIntStateOf(86)
        val total = mutableIntStateOf(100)
        var calls = 0
        val driver = PrefetchEffectKeyDriver(
            scope = this,
            readProgress = { lastVisible.intValue to total.intValue },
            threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD,
        )
        try {
            // Error A blocks automatic prefetch
            driver.recompose(
                listState = listState,
                itemCount = 100,
                hasMore = true,
                isLoadingMore = false,
                loadMoreError = "Timeout",
                onLoadMore = { calls += 1 },
            )
            runCurrent()
            assertEquals(1, driver.launchCount)
            assertEquals(0, calls)

            // Error A -> Error B restarts effect due to loadMoreError key change, still blocked
            driver.recompose(
                listState = listState,
                itemCount = 100,
                hasMore = true,
                isLoadingMore = false,
                loadMoreError = "HTTP 503",
                onLoadMore = { calls += 1 },
            )
            runCurrent()
            assertEquals(2, driver.launchCount)
            assertEquals(0, calls)

            // Error B -> null restarts effect and immediately triggers because viewport is past threshold
            driver.recompose(
                listState = listState,
                itemCount = 100,
                hasMore = true,
                isLoadingMore = false,
                loadMoreError = null,
                onLoadMore = { calls += 1 },
            )
            runCurrent()
            assertEquals(3, driver.launchCount)
            assertEquals(1, calls)
        } finally {
            driver.dispose()
        }
    }

    @Test
    fun `onLoadMore and guard flags updated mid-flight use latest rememberUpdatedState values`() = runTest {
        val lastVisible = mutableIntStateOf(40)
        val total = mutableIntStateOf(100)
        var firstCallbackCalls = 0
        var secondCallbackCalls = 0
        var latestHasMore = true
        var latestIsLoadingMore = false
        var latestLoadMoreError: String? = null
        var latestCallback: (() -> Unit)? = { firstCallbackCalls += 1 }

        val job = launch {
            collectDetailListPrefetch(
                readProgress = { lastVisible.intValue to total.intValue },
                threshold = ALBUM_LOAD_MORE_PREFETCH_THRESHOLD,
                hasMore = true,
                isLoadingMore = false,
                loadMoreError = null,
                onLoadMore = { firstCallbackCalls += 1 },
                readLatestHasMore = { latestHasMore },
                readLatestIsLoadingMore = { latestIsLoadingMore },
                readLatestLoadMoreError = { latestLoadMoreError },
                readLatestOnLoadMore = { latestCallback },
            )
        }
        try {
            runCurrent()
            assertEquals(0, firstCallbackCalls)
            assertEquals(0, secondCallbackCalls)

            // Update callback mid-flight without restarting collector
            latestCallback = { secondCallbackCalls += 1 }
            lastVisible.intValue = 85
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(0, firstCallbackCalls)
            assertEquals(1, secondCallbackCalls)

            // Mid-flight latestIsLoadingMore = true suppresses subsequent trigger
            latestIsLoadingMore = true
            lastVisible.intValue = 86
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(1, secondCallbackCalls)

            // Mid-flight latestLoadMoreError != null suppresses subsequent trigger
            latestIsLoadingMore = false
            latestLoadMoreError = "Rate limited"
            lastVisible.intValue = 87
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(1, secondCallbackCalls)

            // Mid-flight latestHasMore = false suppresses subsequent trigger
            latestLoadMoreError = null
            latestHasMore = false
            lastVisible.intValue = 88
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(1, secondCallbackCalls)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `stops collecting immediately upon leaving composition`() = runTest {
        val lastVisible = mutableIntStateOf(40)
        val total = mutableIntStateOf(100)
        var calls = 0

        val compositionJob = launch {
            collectDetailListPrefetch(
                readProgress = { lastVisible.intValue to total.intValue },
                threshold = PLAYLIST_LOAD_MORE_PREFETCH_THRESHOLD,
                hasMore = true,
                isLoadingMore = false,
                loadMoreError = null,
                onLoadMore = { calls += 1 },
            )
        }
        runCurrent()
        assertEquals(0, calls)

        // Leave composition
        compositionJob.cancelAndJoin()

        // Scrolling past threshold after leaving composition must never invoke onLoadMore
        lastVisible.intValue = 95
        Snapshot.sendApplyNotifications()
        runCurrent()
        assertEquals(0, calls)
    }

    @Test
    fun `source switch and zero-plugin local mode emit zero calls`() = runTest {
        val pluginListState = LazyListState()
        val localListState = LazyListState()
        val lastVisible = mutableIntStateOf(30)
        val total = mutableIntStateOf(100)
        var pluginCalls = 0
        var localCalls = 0

        val driver = PrefetchEffectKeyDriver(
            scope = this,
            readProgress = { lastVisible.intValue to total.intValue },
            threshold = PODCAST_LOAD_MORE_PREFETCH_THRESHOLD,
        )
        try {
            // Active remote plugin detail session below threshold
            driver.recompose(
                listState = pluginListState,
                itemCount = 100,
                hasMore = true,
                isLoadingMore = false,
                loadMoreError = null,
                onLoadMore = { pluginCalls += 1 },
            )
            runCurrent()
            assertEquals(0, pluginCalls)

            // Switch source to zero-plugin local mode (hasMore = false, onLoadMore = null, new listState)
            driver.recompose(
                listState = localListState,
                itemCount = 100,
                hasMore = false,
                isLoadingMore = false,
                loadMoreError = null,
                onLoadMore = null,
            )
            runCurrent()

            // Scrolling all the way to the end emits zero calls to either old plugin or local mode
            lastVisible.intValue = 99
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(0, pluginCalls)
            assertEquals(0, localCalls)

            // Even if a non-null callback is wired in local mode with hasMore = false, zero calls fire
            driver.recompose(
                listState = LazyListState(),
                itemCount = 100,
                hasMore = false,
                isLoadingMore = false,
                loadMoreError = null,
                onLoadMore = { localCalls += 1 },
            )
            runCurrent()
            assertEquals(0, pluginCalls)
            assertEquals(0, localCalls)
        } finally {
            driver.dispose()
        }
    }

    @Test
    fun `detail screens delegate exclusively to DetailLazyListPrefetchEffect with exact keyset and thresholds`() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val helperSource = readStrippedSource(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/common/LazyListPrefetchEffect.kt",
        )
        val detailEffectSource = helperSource
            .substringAfter("fun DetailLazyListPrefetchEffect(")
            .substringBefore("internal fun LibraryLazyListPrefetchEffect(")
        assertTrue(
            "DetailLazyListPrefetchEffect must preserve exact 5-key LaunchedEffect",
            detailEffectSource.contains("LaunchedEffect(listState, hasMore, isLoadingMore, loadMoreError, itemCount)"),
        )
        assertEquals(
            "DetailLazyListPrefetchEffect must preserve all 4 rememberUpdatedState reads",
            4,
            Regex("\\brememberUpdatedState\\s*\\(").findAll(detailEffectSource).count(),
        )

        val screens = listOf(
            ScreenContract(
                relPath = "app/src/main/kotlin/com/amplayer/navidrome/ui/AlbumDetailScreen.kt",
                thresholdConst = "ALBUM_LOAD_MORE_PREFETCH_THRESHOLD",
                allowOtherSnapshotFlow = true, // Album hero artwork deferOriginalLoad uses snapshotFlow
            ),
            ScreenContract(
                relPath = "app/src/main/kotlin/com/amplayer/navidrome/ui/PlaylistDetailScreen.kt",
                thresholdConst = "PLAYLIST_LOAD_MORE_PREFETCH_THRESHOLD",
                allowOtherSnapshotFlow = false,
            ),
            ScreenContract(
                relPath = "app/src/main/kotlin/com/amplayer/navidrome/ui/PodcastDetailScreen.kt",
                thresholdConst = "PODCAST_LOAD_MORE_PREFETCH_THRESHOLD",
                allowOtherSnapshotFlow = false,
            ),
        )

        for (screen in screens) {
            val stripped = readStrippedSource(repoRoot, screen.relPath)
            assertEquals(
                "${screen.relPath} must call DetailLazyListPrefetchEffect exactly once",
                1,
                Regex("\\bDetailLazyListPrefetchEffect\\s*\\(").findAll(stripped).count(),
            )
            assertTrue(
                "${screen.relPath} must pass ${screen.thresholdConst} to DetailLazyListPrefetchEffect",
                stripped.contains("threshold = ${screen.thresholdConst}"),
            )
            assertEquals(
                "${screen.relPath} must not retain duplicate distinctUntilChanged prefetch collectors",
                0,
                Regex("\\bdistinctUntilChanged\\s*\\(").findAll(stripped).count(),
            )
            if (!screen.allowOtherSnapshotFlow) {
                assertEquals(
                    "${screen.relPath} must not retain raw snapshotFlow prefetch collectors",
                    0,
                    Regex("\\bsnapshotFlow\\s*\\{").findAll(stripped).count(),
                )
            }
        }
    }

    private data class ScreenContract(
        val relPath: String,
        val thresholdConst: String,
        val allowOtherSnapshotFlow: Boolean,
    )

    private fun readStrippedSource(repoRoot: File, relPath: String): String {
        val file = File(repoRoot, relPath)
        assertTrue("Expected source file to exist: $relPath", file.isFile)
        return KotlinHygieneScanner.stripCommentsAndStrings(file.readText())
    }

    /**
     * Mirrors Compose's `LaunchedEffect(listState, hasMore, isLoadingMore, loadMoreError, itemCount)`
     * key-equality lifecycle plus `rememberUpdatedState` reads on pure JVM without Android Trace stubs.
     */
    private class PrefetchEffectKeyDriver(
        private val scope: CoroutineScope,
        private val readProgress: () -> Pair<Int, Int>,
        private val threshold: Int,
    ) {
        private var activeKeys: List<Any?>? = null
        private var activeJob: Job? = null
        private var latestHasMore: Boolean = false
        private var latestIsLoadingMore: Boolean = false
        private var latestLoadMoreError: String? = null
        private var latestOnLoadMore: (() -> Unit)? = null

        var launchCount: Int = 0
            private set

        fun recompose(
            listState: LazyListState,
            itemCount: Int,
            hasMore: Boolean,
            isLoadingMore: Boolean,
            loadMoreError: String?,
            onLoadMore: (() -> Unit)?,
        ) {
            latestHasMore = hasMore
            latestIsLoadingMore = isLoadingMore
            latestLoadMoreError = loadMoreError
            latestOnLoadMore = onLoadMore

            val keys = listOf<Any?>(listState, hasMore, isLoadingMore, loadMoreError, itemCount)
            if (keys == activeKeys) return

            activeJob?.cancel()
            activeKeys = keys
            launchCount += 1
            activeJob = scope.launch {
                collectDetailListPrefetch(
                    readProgress = readProgress,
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

        suspend fun dispose() {
            activeJob?.cancelAndJoin()
            activeJob = null
            activeKeys = null
        }
    }

    private class FakeLazyListItemInfo(
        override val index: Int,
        override val key: Any = index,
        override val offset: Int = index * 52,
        override val size: Int = 52,
    ) : LazyListItemInfo

    private class FakeLazyListLayoutInfo(
        visibleIndices: List<Int>,
        override val totalItemsCount: Int,
        override val viewportStartOffset: Int = 0,
        override val viewportEndOffset: Int = 1000,
    ) : LazyListLayoutInfo {
        override val visibleItemsInfo: List<LazyListItemInfo> =
            visibleIndices.map { FakeLazyListItemInfo(index = it) }
    }
}
