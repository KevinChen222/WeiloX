package com.amplayer.navidrome.ui.common

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import java.io.File
import java.lang.reflect.Proxy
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
class LibraryListPrefetchPolicyTest {

    @Test
    fun `empty visible items defaults to 0 for library lists and grids contrasting with -1 for detail lists`() {
        val emptyList4 = FakeLazyListLayoutInfo(visibleIndices = emptyList(), totalItemsCount = 4)
        val emptyGrid4 = fakeLazyGridLayoutInfo(visibleIndices = emptyList(), totalItemsCount = 4)

        // Library progress extractor strictly falls back to 0 (not -1), including real LazyGridState().layoutInfo
        assertEquals(0 to 0, extractLibraryLazyGridPrefetchProgress(LazyGridState().layoutInfo))
        assertEquals(0 to 4, extractLibraryLazyListPrefetchProgress(emptyList4))
        assertEquals(0 to 4, extractLibraryLazyGridPrefetchProgress(emptyGrid4))
        // Detail progress extractor strictly falls back to -1
        assertEquals(-1 to 4, extractLazyListPrefetchProgress(emptyList4))

        // Counterexample at total == threshold (Albums threshold 4, Artists/Playlists threshold 8, Songs threshold 16):
        // With ?: 0 -> 0 >= 0 (TRUE). With ?: -1 -> -1 >= 0 (FALSE).
        for (threshold in listOf(4, 8, 16)) {
            val libraryFallback = extractLibraryLazyListPrefetchProgress(
                FakeLazyListLayoutInfo(visibleIndices = emptyList(), totalItemsCount = threshold),
            )
            val detailFallback = extractLazyListPrefetchProgress(
                FakeLazyListLayoutInfo(visibleIndices = emptyList(), totalItemsCount = threshold),
            )
            assertTrue(
                "Library empty fallback (0) must trigger when total == threshold ($threshold)",
                shouldTriggerListPrefetch(libraryFallback.first, libraryFallback.second, threshold),
            )
            assertFalse(
                "Detail empty fallback (-1) must NOT trigger when total == threshold ($threshold)",
                shouldTriggerListPrefetch(detailFallback.first, detailFallback.second, threshold),
            )
        }

        // total == 0 never triggers even with ?: 0 fallback
        assertFalse(shouldTriggerListPrefetch(lastVisibleIndex = 0, totalItemsCount = 0, threshold = 4))
    }

    @Test
    fun `library screen thresholds match exact boundaries and fail when shifted by 1`() {
        fun matchesExactBoundary(threshold: Int, total: Int, justBelow: Int, atBoundary: Int): Boolean =
            !shouldTriggerListPrefetch(lastVisibleIndex = justBelow, totalItemsCount = total, threshold = threshold) &&
                shouldTriggerListPrefetch(lastVisibleIndex = atBoundary, totalItemsCount = total, threshold = threshold)

        // LibrarySongs (16): 83 -> false, 84 -> true
        assertTrue(matchesExactBoundary(threshold = 16, total = 100, justBelow = 83, atBoundary = 84))
        assertFalse(matchesExactBoundary(threshold = 15, total = 100, justBelow = 83, atBoundary = 84))
        assertFalse(matchesExactBoundary(threshold = 17, total = 100, justBelow = 83, atBoundary = 84))

        // LibraryAlbums (4): 95 -> false, 96 -> true
        assertTrue(matchesExactBoundary(threshold = 4, total = 100, justBelow = 95, atBoundary = 96))
        assertFalse(matchesExactBoundary(threshold = 3, total = 100, justBelow = 95, atBoundary = 96))
        assertFalse(matchesExactBoundary(threshold = 5, total = 100, justBelow = 95, atBoundary = 96))

        // LibraryArtists & LibraryPlaylists (8): 91 -> false, 92 -> true
        assertTrue(matchesExactBoundary(threshold = 8, total = 100, justBelow = 91, atBoundary = 92))
        assertFalse(matchesExactBoundary(threshold = 7, total = 100, justBelow = 91, atBoundary = 92))
        assertFalse(matchesExactBoundary(threshold = 9, total = 100, justBelow = 91, atBoundary = 92))
    }

    @Test
    fun `grid prefetch observes LazyGridLayoutInfo empty fallback and scroll boundary transitions`() = runTest {
        val gridLayout = mutableStateOf(
            fakeLazyGridLayoutInfo(visibleIndices = emptyList(), totalItemsCount = 4),
        )
        var calls = 0

        val job = launch {
            collectLibraryListPrefetch(
                readProgress = { extractLibraryLazyGridPrefetchProgress(gridLayout.value) },
                enabled = true,
                threshold = 4,
                readLatestOnLoadMore = { { calls += 1 } },
            )
        }
        try {
            // Empty visible items on a 4-item grid falls back to index 0 -> 0 >= 4 - 4 triggers once
            runCurrent()
            assertEquals(1, calls)

            // Grid grows to 20 items with visible items 0..5 -> 5 < 16, no trigger
            gridLayout.value = fakeLazyGridLayoutInfo(visibleIndices = (0..5).toList(), totalItemsCount = 20)
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(1, calls)

            // Scroll to last visible index 15 (15 < 20 - 4 = 16) -> still no trigger
            gridLayout.value = fakeLazyGridLayoutInfo(visibleIndices = (10..15).toList(), totalItemsCount = 20)
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(1, calls)

            // Scroll to last visible index 16 (16 >= 16) -> triggers
            gridLayout.value = fakeLazyGridLayoutInfo(visibleIndices = (11..16).toList(), totalItemsCount = 20)
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(2, calls)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `triggerKey restart re-evaluates short lists and dual playlist counts`() = runTest {
        val listState = LazyListState()
        val layout = mutableStateOf<LazyListLayoutInfo>(
            FakeLazyListLayoutInfo(visibleIndices = (0..3).toList(), totalItemsCount = 4),
        )
        var calls = 0
        val driver = LibraryPrefetchKeyDriver(
            scope = this,
            readProgress = { extractLibraryLazyListPrefetchProgress(layout.value) },
            threshold = 8,
        )
        try {
            // Short list (< 1 viewport) triggers initial load more
            driver.recompose(
                scrollStateKey = listState,
                enabled = true,
                triggerKey = 2 to 2,
                onLoadMore = { calls += 1 },
            )
            runCurrent()
            assertEquals(1, calls)
            assertEquals(1, driver.launchCount)

            // Loading in-flight disables effect
            driver.recompose(
                scrollStateKey = listState,
                enabled = false,
                triggerKey = 2 to 2,
                onLoadMore = { calls += 1 },
            )
            runCurrent()
            assertEquals(1, calls)

            // Short list grows to 6 items (still < threshold 8) -> restarts and triggers next page
            layout.value = FakeLazyListLayoutInfo(visibleIndices = (0..5).toList(), totalItemsCount = 6)
            Snapshot.sendApplyNotifications()
            driver.recompose(
                scrollStateKey = listState,
                enabled = true,
                triggerKey = 3 to 3,
                onLoadMore = { calls += 1 },
            )
            runCurrent()
            assertEquals(2, calls)

            // Dual count Pair(created, subscribed) changing from (3, 3) to (4, 2) with identical sum restarts effect
            driver.recompose(
                scrollStateKey = listState,
                enabled = true,
                triggerKey = 4 to 2,
                onLoadMore = { calls += 1 },
            )
            runCurrent()
            assertEquals(3, calls)
        } finally {
            driver.dispose()
        }
    }

    @Test
    fun `repeated scroll ticks deduplicate via distinctUntilChanged and mid-flight onLoadMore uses latest callback`() = runTest {
        val scrollOffsetPx = mutableIntStateOf(0)
        val lastVisible = mutableIntStateOf(84)
        val total = mutableIntStateOf(100)
        var snapshotReads = 0
        var firstCalls = 0
        var secondCalls = 0
        var latestCallback: () -> Unit = { firstCalls += 1 }

        val job = launch {
            collectLibraryListPrefetch(
                readProgress = {
                    scrollOffsetPx.intValue
                    snapshotReads += 1
                    lastVisible.intValue to total.intValue
                },
                enabled = true,
                threshold = 16,
                readLatestOnLoadMore = { latestCallback },
            )
        }
        try {
            runCurrent()
            assertEquals(1, firstCalls)
            val readsAfterInitial = snapshotReads

            // Repeated 120Hz scroll ticks within the same lastVisible index must not re-fire
            repeat(5) { step ->
                scrollOffsetPx.intValue = (step + 1) * 12
                Snapshot.sendApplyNotifications()
                runCurrent()
            }
            assertTrue(snapshotReads > readsAfterInitial)
            assertEquals(1, firstCalls)

            // Updating callback mid-flight invokes the latest callback on next distinct scroll emission
            latestCallback = { secondCalls += 1 }
            lastVisible.intValue = 85
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(1, firstCalls)
            assertEquals(1, secondCalls)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `zero-plugin local mode and leaving composition emit zero calls`() = runTest {
        val gridState = LazyGridState()
        val lastVisible = mutableIntStateOf(99)
        val total = mutableIntStateOf(100)
        var calls = 0

        val driver = LibraryPrefetchKeyDriver(
            scope = this,
            readProgress = { lastVisible.intValue to total.intValue },
            threshold = 4,
        )
        try {
            // Zero-plugin local mode (enabled = false) never triggers even at bottom of list
            driver.recompose(
                scrollStateKey = gridState,
                enabled = false,
                triggerKey = 100,
                onLoadMore = { calls += 1 },
            )
            runCurrent()
            assertEquals(0, calls)

            // Enable below threshold, then leave composition before scrolling to bottom
            lastVisible.intValue = 10
            Snapshot.sendApplyNotifications()
            driver.recompose(
                scrollStateKey = gridState,
                enabled = true,
                triggerKey = 100,
                onLoadMore = { calls += 1 },
            )
            runCurrent()
            assertEquals(0, calls)

            driver.dispose()
            lastVisible.intValue = 99
            Snapshot.sendApplyNotifications()
            runCurrent()
            assertEquals(0, calls)
        } finally {
            driver.dispose()
        }
    }

    @Test
    fun `library and special screens follow exact prefetch delegation contracts`() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()

        val libraryListScreens = listOf(
            "app/src/main/kotlin/com/amplayer/navidrome/ui/LibrarySongsScreen.kt" to "threshold = 16",
            "app/src/main/kotlin/com/amplayer/navidrome/ui/library/LibraryArtistsScreen.kt" to "threshold = 8",
            "app/src/main/kotlin/com/amplayer/navidrome/ui/library/LibraryPlaylistsScreen.kt" to "threshold = 8",
        )
        for ((relPath, expectedThreshold) in libraryListScreens) {
            val stripped = readStrippedSource(repoRoot, relPath)
            assertEquals(
                "$relPath must delegate to LibraryLazyListPrefetchEffect exactly once",
                1,
                Regex("\\bLibraryLazyListPrefetchEffect\\s*\\(").findAll(stripped).count(),
            )
            assertTrue("$relPath must preserve $expectedThreshold", stripped.contains(expectedThreshold))
            assertEquals(
                "$relPath must not retain duplicate distinctUntilChanged prefetch collectors",
                0,
                Regex("\\bdistinctUntilChanged\\s*\\(").findAll(stripped).count(),
            )
        }

        val albumsSource = readStrippedSource(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/library/LibraryAlbumsScreen.kt",
        )
        assertEquals(1, Regex("\\bLibraryLazyGridPrefetchEffect\\s*\\(").findAll(albumsSource).count())
        assertTrue(albumsSource.contains("threshold = 4"))
        assertEquals(0, Regex("\\bdistinctUntilChanged\\s*\\(").findAll(albumsSource).count())

        // Special screens reuse pure shouldTriggerListPrefetch without forcing a shared Compose effect
        val specialScreens = listOf(
            "app/src/main/kotlin/com/amplayer/navidrome/ui/SearchScreen.kt",
            "app/src/main/kotlin/com/amplayer/navidrome/ui/library/LibraryStarredScreen.kt",
            "app/src/main/kotlin/com/amplayer/navidrome/ui/plugin/LibraryPodcastsScreen.kt",
            "app/src/main/kotlin/com/amplayer/navidrome/ui/plugin/PluginCustomLibrarySectionScreen.kt",
        )
        for (relPath in specialScreens) {
            val stripped = readStrippedSource(repoRoot, relPath)
            assertEquals(
                "$relPath must reuse pure shouldTriggerListPrefetch exactly once",
                1,
                Regex("\\bshouldTriggerListPrefetch\\s*\\(").findAll(stripped).count(),
            )
            assertEquals(
                "$relPath must NOT be forced into DetailLazyListPrefetchEffect/LibraryLazy*PrefetchEffect",
                0,
                Regex("\\b(DetailLazyListPrefetchEffect|LibraryLazyListPrefetchEffect|LibraryLazyGridPrefetchEffect)\\s*\\(")
                    .findAll(stripped).count(),
            )
        }
    }

    private fun readStrippedSource(repoRoot: File, relPath: String): String {
        val file = File(repoRoot, relPath)
        assertTrue("Expected source file to exist: $relPath", file.isFile)
        return KotlinHygieneScanner.stripCommentsAndStrings(file.readText())
    }

    private class LibraryPrefetchKeyDriver(
        private val scope: CoroutineScope,
        private val readProgress: () -> Pair<Int, Int>,
        private val threshold: Int,
    ) {
        private var activeKeys: List<Any?>? = null
        private var activeJob: Job? = null
        private var latestOnLoadMore: () -> Unit = {}

        var launchCount: Int = 0
            private set

        fun recompose(
            scrollStateKey: Any,
            enabled: Boolean,
            triggerKey: Any?,
            onLoadMore: () -> Unit,
        ) {
            latestOnLoadMore = onLoadMore
            val keys = listOf<Any?>(scrollStateKey, enabled, triggerKey)
            if (keys == activeKeys) return

            activeJob?.cancel()
            activeKeys = keys
            launchCount += 1
            activeJob = scope.launch {
                collectLibraryListPrefetch(
                    readProgress = readProgress,
                    enabled = enabled,
                    threshold = threshold,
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

    private fun fakeLazyGridItemInfo(index: Int): LazyGridItemInfo =
        Proxy.newProxyInstance(
            LazyGridItemInfo::class.java.classLoader,
            arrayOf(LazyGridItemInfo::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "getIndex" -> index
                "getKey" -> index
                "getRow" -> index / 2
                "getColumn" -> index % 2
                "getSpan" -> 1
                "getContentType" -> null
                "toString" -> "FakeLazyGridItemInfo(index=$index)"
                "hashCode" -> index
                "equals" -> proxy === args?.firstOrNull()
                else -> 0L
            }
        } as LazyGridItemInfo

    private fun fakeLazyGridLayoutInfo(
        visibleIndices: List<Int>,
        totalItemsCount: Int,
    ): LazyGridLayoutInfo {
        val items = visibleIndices.map(::fakeLazyGridItemInfo)
        return Proxy.newProxyInstance(
            LazyGridLayoutInfo::class.java.classLoader,
            arrayOf(LazyGridLayoutInfo::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "getVisibleItemsInfo" -> items
                "getTotalItemsCount" -> totalItemsCount
                "getViewportStartOffset" -> 0
                "getViewportEndOffset" -> 1000
                "getOrientation" -> Orientation.Vertical
                "getReverseLayout" -> false
                "getBeforeContentPadding" -> 0
                "getAfterContentPadding" -> 0
                "getMainAxisItemSpacing" -> 0
                "getMaxSpan" -> 2
                "toString" -> "FakeLazyGridLayoutInfo(visible=$visibleIndices, total=$totalItemsCount)"
                "hashCode" -> items.hashCode() * 31 + totalItemsCount
                "equals" -> proxy === args?.firstOrNull()
                else -> 0L
            }
        } as LazyGridLayoutInfo
    }
}
