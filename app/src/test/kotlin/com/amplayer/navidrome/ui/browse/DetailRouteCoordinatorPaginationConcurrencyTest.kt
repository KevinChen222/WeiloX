package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.unusedProxy
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DetailRouteCoordinatorPaginationConcurrencyTest {

    private val serverA = ServerId("plugin:test.a")
    private val serverB = ServerId("plugin:test.b")

    private lateinit var originalPreset: CacheRefreshPreset

    @Before
    fun setUp() {
        originalPreset = CacheRuntimePolicy.refreshPreset
        CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.STANDARD
    }

    @After
    fun tearDown() {
        CacheRuntimePolicy.refreshPreset = originalPreset
    }

    @Test
    fun `source switch A to B to A isolates all five pagination entry points from stale A and B responses`() =
        runTest(StandardTestDispatcher()) {
            val aEpoch1Gates = FivePaginationGates()
            val aEpoch3Gates = FivePaginationGates()
            val bEpoch2Gates = FivePaginationGates()
            val aPhase = AtomicInteger(1)

            val sourceA = ConfigurablePaginationSource(serverA).apply {
                onArtistDetail = { artist, _ ->
                    val prefix = if (aPhase.get() == 1) "a1" else "a3"
                    artistDetailPage1(serverA, artist, prefix)
                }
                onPlaylistDetail = { playlist, _ ->
                    val prefix = if (aPhase.get() == 1) "a1" else "a3"
                    playlistDetailPage1(serverA, playlist, prefix)
                }
                onAlbumDetail = { album, _ ->
                    val prefix = if (aPhase.get() == 1) "a1" else "a3"
                    albumDetailPage1(serverA, album, prefix)
                }
                onPodcastDetail = { podcast, _, _ ->
                    val prefix = if (aPhase.get() == 1) "a1" else "a3"
                    podcastDetailPage1(serverA, podcast, prefix)
                }
                onArtistAlbums = { _, _ ->
                    if (aPhase.get() == 1) aEpoch1Gates.awaitArtistAlbums(nonCancellable = true)
                    else aEpoch3Gates.awaitArtistAlbums(nonCancellable = false)
                }
                onArtistSongs = { _, _ ->
                    if (aPhase.get() == 1) aEpoch1Gates.awaitArtistSongs(nonCancellable = true)
                    else aEpoch3Gates.awaitArtistSongs(nonCancellable = false)
                }
                onPlaylistSongs = { _, _ ->
                    if (aPhase.get() == 1) aEpoch1Gates.awaitPlaylistSongs(nonCancellable = true)
                    else aEpoch3Gates.awaitPlaylistSongs(nonCancellable = false)
                }
                onAlbumSongs = { _, _ ->
                    if (aPhase.get() == 1) aEpoch1Gates.awaitAlbumSongs(nonCancellable = true)
                    else aEpoch3Gates.awaitAlbumSongs(nonCancellable = false)
                }
                onPodcastEpisodes = { _, _, _ ->
                    if (aPhase.get() == 1) aEpoch1Gates.awaitPodcastEpisodes(nonCancellable = true)
                    else aEpoch3Gates.awaitPodcastEpisodes(nonCancellable = false)
                }
            }

            val sourceB = ConfigurablePaginationSource(serverB).apply {
                onArtistDetail = { artist, _ -> artistDetailPage1(serverB, artist, "b2") }
                onPlaylistDetail = { playlist, _ -> playlistDetailPage1(serverB, playlist, "b2") }
                onAlbumDetail = { album, _ -> albumDetailPage1(serverB, album, "b2") }
                onPodcastDetail = { podcast, _, _ -> podcastDetailPage1(serverB, podcast, "b2") }
                onArtistAlbums = { _, _ -> bEpoch2Gates.awaitArtistAlbums(nonCancellable = true) }
                onArtistSongs = { _, _ -> bEpoch2Gates.awaitArtistSongs(nonCancellable = true) }
                onPlaylistSongs = { _, _ -> bEpoch2Gates.awaitPlaylistSongs(nonCancellable = true) }
                onAlbumSongs = { _, _ -> bEpoch2Gates.awaitAlbumSongs(nonCancellable = true) }
                onPodcastEpisodes = { _, _, _ -> bEpoch2Gates.awaitPodcastEpisodes(nonCancellable = true) }
            }

            val h = createHarness(sources = listOf(sourceA, sourceB), wireSessionIsolation = true)
            try {
                // Phase 1: serverA (epoch 1) opens identical IDs and launches all 5 loadMore flights.
                h.openAllDetails(serverA)
                advanceUntilIdle()
                h.triggerAllLoadMore(serverA)
                runCurrent()
                aEpoch1Gates.awaitAllStarted()
                h.assertAllLoadingMore(serverA, expected = true)

                // Phase 2: switch A -> B (epoch 2), open identical IDs on B, launch all 5 loadMore flights.
                h.switchServer(serverB)
                h.openAllDetails(serverB)
                advanceUntilIdle()
                h.triggerAllLoadMore(serverB)
                runCurrent()
                bEpoch2Gates.awaitAllStarted()
                h.assertAllLoadingMore(serverB, expected = true)

                // Phase 3: switch B -> A (epoch 3), open identical IDs on A, launch fresh loadMore flights.
                aPhase.set(3)
                h.switchServer(serverA)
                h.openAllDetails(serverA)
                advanceUntilIdle()
                h.playlistCountSyncEvents.clear()
                h.triggerAllLoadMore(serverA)
                runCurrent()
                aEpoch3Gates.awaitAllStarted()
                h.assertAllLoadingMore(serverA, expected = true)

                // Release late responses from BOTH old epoch-1 A and epoch-2 B while epoch-3 A is active.
                aEpoch1Gates.completeAllSuccess(serverA, prefix = "a1-stale")
                bEpoch2Gates.completeAllSuccess(serverB, prefix = "b2-stale")
                runCurrent()

                // Epoch-3 A must keep active loading flags and remain unpolluted by stale A1/B2 items.
                h.assertAllLoadingMore(serverA, expected = true)
                h.assertAllLoadMoreErrorsNull(serverA)
                assertEquals(listOf("a3-ar-al-1"), h.artistAlbumIds(serverA))
                assertEquals(listOf("a3-ar-song-1"), h.artistSongIds(serverA))
                assertEquals(listOf("a3-pl-song-1"), h.playlistSongIds(serverA))
                assertEquals(listOf("a3-al-song-1"), h.albumSongIds(serverA))
                assertEquals(listOf("a3-pod-ep-1"), h.podcastEpisodeIds(serverA))

                // Evicted serverB caches and pagination maps must NOT be repopulated by stale B2 results.
                assertNull(h.artistDetail(serverB))
                assertNull(h.playlistDetail(serverB))
                assertNull(h.albumDetail(serverB))
                assertNull(h.podcastDetail(serverB))
                assertTrue(h.artistSongIds(serverB).isEmpty())
                assertTrue(h.playlistCountSyncEvents.isEmpty())

                // Completing epoch-3 A merges cleanly for all 5 entry points.
                aEpoch3Gates.completeAllSuccess(serverA, prefix = "a3-p2")
                advanceUntilIdle()

                h.assertAllLoadingMore(serverA, expected = false)
                h.assertAllLoadMoreErrorsNull(serverA)
                h.assertAllPaginationEnded(serverA)
                assertEquals(listOf("a3-ar-al-1", "a3-p2-ar-al-2"), h.artistAlbumIds(serverA))
                assertEquals(listOf("a3-ar-song-1", "a3-p2-ar-song-2"), h.artistSongIds(serverA))
                assertEquals(listOf("a3-pl-song-1", "a3-p2-pl-song-2"), h.playlistSongIds(serverA))
                assertEquals(listOf("a3-al-song-1", "a3-p2-al-song-2"), h.albumSongIds(serverA))
                assertEquals(listOf("a3-pod-ep-1", "a3-p2-pod-ep-2"), h.podcastEpisodeIds(serverA))
            } finally {
                h.dispose()
            }
        }

    @Test
    fun `same source re-authentication rejects stale authRevision responses and protects new loading across all five entry points`() =
        runTest(StandardTestDispatcher()) {
            val rev1Gates = FivePaginationGates()
            val rev2Gates = FivePaginationGates()
            val activeRev = AtomicLong(1L)

            val sourceA = ConfigurablePaginationSource(serverA).apply {
                onArtistDetail = { artist, _ -> artistDetailPage1(serverA, artist, "rev${activeRev.get()}") }
                onPlaylistDetail = { playlist, _ -> playlistDetailPage1(serverA, playlist, "rev${activeRev.get()}") }
                onAlbumDetail = { album, _ -> albumDetailPage1(serverA, album, "rev${activeRev.get()}") }
                onPodcastDetail = { podcast, _, _ -> podcastDetailPage1(serverA, podcast, "rev${activeRev.get()}") }
                onArtistAlbums = { _, _ ->
                    if (activeRev.get() == 1L) rev1Gates.awaitArtistAlbums(nonCancellable = true)
                    else rev2Gates.awaitArtistAlbums(nonCancellable = false)
                }
                onArtistSongs = { _, _ ->
                    if (activeRev.get() == 1L) rev1Gates.awaitArtistSongs(nonCancellable = true)
                    else rev2Gates.awaitArtistSongs(nonCancellable = false)
                }
                onPlaylistSongs = { _, _ ->
                    if (activeRev.get() == 1L) rev1Gates.awaitPlaylistSongs(nonCancellable = true)
                    else rev2Gates.awaitPlaylistSongs(nonCancellable = false)
                }
                onAlbumSongs = { _, _ ->
                    if (activeRev.get() == 1L) rev1Gates.awaitAlbumSongs(nonCancellable = true)
                    else rev2Gates.awaitAlbumSongs(nonCancellable = false)
                }
                onPodcastEpisodes = { _, _, _ ->
                    if (activeRev.get() == 1L) rev1Gates.awaitPodcastEpisodes(nonCancellable = true)
                    else rev2Gates.awaitPodcastEpisodes(nonCancellable = false)
                }
            }

            val h = createHarness(sources = listOf(sourceA), wireSessionIsolation = true)
            try {
                // Auth revision 1: open all 4 entities and start all 5 loadMore flights.
                h.openAllDetails(serverA)
                advanceUntilIdle()
                h.triggerAllLoadMore(serverA)
                runCurrent()
                rev1Gates.awaitAllStarted()
                h.assertAllLoadingMore(serverA, expected = true)

                // Re-authenticate on the SAME source without changing server or session epoch.
                activeRev.set(2L)
                h.updateAuthState(serverA, authRevision = 2L, isLoggedIn = true)
                h.coordinator.onPluginAuthStateChanged(serverA)

                // Re-open identical IDs under auth revision 2 and launch new loadMore flights.
                h.openAllDetails(serverA)
                advanceUntilIdle()
                h.playlistCountSyncEvents.clear()
                h.triggerAllLoadMore(serverA)
                runCurrent()
                rev2Gates.awaitAllStarted()
                h.assertAllLoadingMore(serverA, expected = true)

                // Late rev-1 responses arrive while rev-2 loadMore flights are in progress.
                rev1Gates.completeAllSuccess(serverA, prefix = "rev1-stale")
                runCurrent()

                // Rev-2 loading flags must stay active and caches must remain free of rev-1 items.
                h.assertAllLoadingMore(serverA, expected = true)
                h.assertAllLoadMoreErrorsNull(serverA)
                assertEquals(listOf("rev2-ar-al-1"), h.artistAlbumIds(serverA))
                assertEquals(listOf("rev2-ar-song-1"), h.artistSongIds(serverA))
                assertEquals(listOf("rev2-pl-song-1"), h.playlistSongIds(serverA))
                assertEquals(listOf("rev2-al-song-1"), h.albumSongIds(serverA))
                assertEquals(listOf("rev2-pod-ep-1"), h.podcastEpisodeIds(serverA))
                assertTrue(
                    "Stale rev-1 playlist pagination must not invoke song-count sync",
                    h.playlistCountSyncEvents.isEmpty(),
                )

                // Completing rev-2 finishes cleanly across all 5 entry points.
                rev2Gates.completeAllSuccess(serverA, prefix = "rev2-p2")
                advanceUntilIdle()

                h.assertAllLoadingMore(serverA, expected = false)
                h.assertAllLoadMoreErrorsNull(serverA)
                h.assertAllPaginationEnded(serverA)
                assertEquals(listOf("rev2-ar-al-1", "rev2-p2-ar-al-2"), h.artistAlbumIds(serverA))
                assertEquals(listOf("rev2-ar-song-1", "rev2-p2-ar-song-2"), h.artistSongIds(serverA))
                assertEquals(listOf("rev2-pl-song-1", "rev2-p2-pl-song-2"), h.playlistSongIds(serverA))
                assertEquals(listOf("rev2-al-song-1", "rev2-p2-al-song-2"), h.albumSongIds(serverA))
                assertEquals(listOf("rev2-pod-ep-1", "rev2-p2-pod-ep-2"), h.podcastEpisodeIds(serverA))
                assertEquals(listOf(2L), h.playlistCountSyncEvents.map { it.expectedAuthRevision })
            } finally {
                h.dispose()
            }
        }

    @Test
    fun `authRevision increment before onPluginAuthStateChanged rejects stale commits and clears loading across all five entry points`() =
        runTest(StandardTestDispatcher()) {
            val rev1Gates = FivePaginationGates()
            val sourceA = ConfigurablePaginationSource(serverA).apply {
                onArtistDetail = { artist, _ -> artistDetailPage1(serverA, artist, "rev1") }
                onPlaylistDetail = { playlist, _ -> playlistDetailPage1(serverA, playlist, "rev1") }
                onAlbumDetail = { album, _ -> albumDetailPage1(serverA, album, "rev1") }
                onPodcastDetail = { podcast, _, _ -> podcastDetailPage1(serverA, podcast, "rev1") }
                onArtistAlbums = { _, _ -> rev1Gates.awaitArtistAlbums(nonCancellable = false) }
                onArtistSongs = { _, _ -> rev1Gates.awaitArtistSongs(nonCancellable = false) }
                onPlaylistSongs = { _, _ -> rev1Gates.awaitPlaylistSongs(nonCancellable = false) }
                onAlbumSongs = { _, _ -> rev1Gates.awaitAlbumSongs(nonCancellable = false) }
                onPodcastEpisodes = { _, _, _ -> rev1Gates.awaitPodcastEpisodes(nonCancellable = false) }
            }

            val h = createHarness(sources = listOf(sourceA), wireSessionIsolation = false)
            try {
                h.openAllDetails(serverA)
                advanceUntilIdle()
                h.playlistCountSyncEvents.clear()
                h.triggerAllLoadMore(serverA)
                runCurrent()
                rev1Gates.awaitAllStarted()
                h.assertAllLoadingMore(serverA, expected = true)

                // Simulate authRevision changing in PluginLibraryState right before onPluginAuthStateChanged runs.
                h.updateAuthState(serverA, authRevision = 2L, isLoggedIn = true)
                rev1Gates.completeAllSuccess(serverA, prefix = "rev1-stale")
                advanceUntilIdle()

                h.assertAllLoadingMore(serverA, expected = false)
                h.assertAllLoadMoreErrorsNull(serverA)
                assertEquals(listOf("rev1-ar-al-1"), h.artistAlbumIds(serverA))
                assertEquals(listOf("rev1-ar-song-1"), h.artistSongIds(serverA))
                assertEquals(listOf("rev1-pl-song-1"), h.playlistSongIds(serverA))
                assertEquals(listOf("rev1-al-song-1"), h.albumSongIds(serverA))
                assertEquals(listOf("rev1-pod-ep-1"), h.podcastEpisodeIds(serverA))
                assertTrue(h.playlistCountSyncEvents.isEmpty())
            } finally {
                h.dispose()
            }
        }

    @Test
    fun `clearCatalogCachesOnly resets isLoadingMore and allows retry to succeed across all five entry points`() =
        runTest(StandardTestDispatcher()) {
            val attempt1Gates = FivePaginationGates()
            val artistAlbumCalls = AtomicInteger(0)
            val artistSongCalls = AtomicInteger(0)
            val playlistSongCalls = AtomicInteger(0)
            val albumSongCalls = AtomicInteger(0)
            val podcastEpisodeCalls = AtomicInteger(0)

            val sourceA = ConfigurablePaginationSource(serverA).apply {
                onArtistDetail = { artist, _ -> artistDetailPage1(serverA, artist, "init") }
                onPlaylistDetail = { playlist, _ -> playlistDetailPage1(serverA, playlist, "init") }
                onAlbumDetail = { album, _ -> albumDetailPage1(serverA, album, "init") }
                onPodcastDetail = { podcast, _, _ -> podcastDetailPage1(serverA, podcast, "init") }
                onArtistAlbums = { _, page ->
                    if (artistAlbumCalls.incrementAndGet() == 1) {
                        attempt1Gates.awaitArtistAlbums(nonCancellable = false)
                    } else {
                        Result.success(PluginCatalogPage(items = persistentListOf(makeAlbum("retry-ar-al-2", serverA)), page = page, isEnd = true))
                    }
                }
                onArtistSongs = { _, page ->
                    if (artistSongCalls.incrementAndGet() == 1) {
                        attempt1Gates.awaitArtistSongs(nonCancellable = false)
                    } else {
                        Result.success(PluginCatalogPage(items = persistentListOf(makeSong("retry-ar-song-2", serverA)), page = page, isEnd = true))
                    }
                }
                onPlaylistSongs = { _, page ->
                    if (playlistSongCalls.incrementAndGet() == 1) {
                        attempt1Gates.awaitPlaylistSongs(nonCancellable = false)
                    } else {
                        Result.success(PluginCatalogPage(items = persistentListOf(makeSong("retry-pl-song-2", serverA)), page = page, isEnd = true))
                    }
                }
                onAlbumSongs = { _, page ->
                    if (albumSongCalls.incrementAndGet() == 1) {
                        attempt1Gates.awaitAlbumSongs(nonCancellable = false)
                    } else {
                        Result.success(PluginCatalogPage(items = persistentListOf(makeSong("retry-al-song-2", serverA)), page = page, isEnd = true))
                    }
                }
                onPodcastEpisodes = { _, page, _ ->
                    if (podcastEpisodeCalls.incrementAndGet() == 1) {
                        attempt1Gates.awaitPodcastEpisodes(nonCancellable = false)
                    } else {
                        Result.success(PluginCatalogPage(items = persistentListOf(makeSong("retry-pod-ep-2", serverA)), page = page, isEnd = true))
                    }
                }
            }

            val h = createHarness(sources = listOf(sourceA), wireSessionIsolation = false)
            try {
                h.openAllDetails(serverA)
                advanceUntilIdle()

                // Launch all 5 loadMore flights and confirm they are active.
                h.triggerAllLoadMore(serverA)
                runCurrent()
                attempt1Gates.awaitAllStarted()
                h.assertAllLoadingMore(serverA, expected = true)

                // Clearing catalog caches cancels all 5 in-flight jobs; loading flags must reset immediately.
                h.coordinator.clearCatalogCachesOnly()
                advanceUntilIdle()
                h.assertAllLoadingMore(serverA, expected = false)

                // Retrying all 5 loadMore entry points must NOT deadlock and must fetch page 2 cleanly.
                h.triggerAllLoadMore(serverA)
                advanceUntilIdle()

                assertEquals(2, artistAlbumCalls.get())
                assertEquals(2, artistSongCalls.get())
                assertEquals(2, playlistSongCalls.get())
                assertEquals(2, albumSongCalls.get())
                assertEquals(2, podcastEpisodeCalls.get())

                h.assertAllLoadingMore(serverA, expected = false)
                h.assertAllLoadMoreErrorsNull(serverA)
                h.assertAllPaginationEnded(serverA)
                assertTrue(h.artistAlbumIds(serverA).contains("retry-ar-al-2"))
                assertTrue(h.artistSongIds(serverA).contains("retry-ar-song-2"))
                assertTrue(h.playlistSongIds(serverA).contains("retry-pl-song-2"))
                assertTrue(h.albumSongIds(serverA).contains("retry-al-song-2"))
                assertTrue(h.podcastEpisodeIds(serverA).contains("retry-pod-ep-2"))
            } finally {
                h.dispose()
            }
        }

    @Test
    fun `duplicate loadMore triggers are gated while cancel and restart isolates active loading from stale jobs across all five entry points`() =
        runTest(StandardTestDispatcher()) {
            val attempt1Gates = FivePaginationGates()
            val attempt2Gates = FivePaginationGates()
            val artistAlbumCalls = AtomicInteger(0)
            val artistSongCalls = AtomicInteger(0)
            val playlistSongCalls = AtomicInteger(0)
            val albumSongCalls = AtomicInteger(0)
            val podcastEpisodeCalls = AtomicInteger(0)

            val sourceA = ConfigurablePaginationSource(serverA).apply {
                onArtistDetail = { artist, _ -> artistDetailPage1(serverA, artist, "init") }
                onPlaylistDetail = { playlist, _ -> playlistDetailPage1(serverA, playlist, "init") }
                onAlbumDetail = { album, _ -> albumDetailPage1(serverA, album, "init") }
                onPodcastDetail = { podcast, _, _ -> podcastDetailPage1(serverA, podcast, "init") }
                onArtistAlbums = { _, _ ->
                    if (artistAlbumCalls.incrementAndGet() == 1) attempt1Gates.awaitArtistAlbums(nonCancellable = true)
                    else attempt2Gates.awaitArtistAlbums(nonCancellable = false)
                }
                onArtistSongs = { _, _ ->
                    if (artistSongCalls.incrementAndGet() == 1) attempt1Gates.awaitArtistSongs(nonCancellable = true)
                    else attempt2Gates.awaitArtistSongs(nonCancellable = false)
                }
                onPlaylistSongs = { _, _ ->
                    if (playlistSongCalls.incrementAndGet() == 1) attempt1Gates.awaitPlaylistSongs(nonCancellable = true)
                    else attempt2Gates.awaitPlaylistSongs(nonCancellable = false)
                }
                onAlbumSongs = { _, _ ->
                    if (albumSongCalls.incrementAndGet() == 1) attempt1Gates.awaitAlbumSongs(nonCancellable = true)
                    else attempt2Gates.awaitAlbumSongs(nonCancellable = false)
                }
                onPodcastEpisodes = { _, _, _ ->
                    if (podcastEpisodeCalls.incrementAndGet() == 1) attempt1Gates.awaitPodcastEpisodes(nonCancellable = true)
                    else attempt2Gates.awaitPodcastEpisodes(nonCancellable = false)
                }
            }

            val h = createHarness(sources = listOf(sourceA), wireSessionIsolation = false)
            try {
                h.openAllDetails(serverA)
                advanceUntilIdle()

                // Duplicate rapid clicks on the same key must coalesce into a single in-flight request.
                repeat(3) { h.triggerAllLoadMore(serverA) }
                runCurrent()
                attempt1Gates.awaitAllStarted()
                assertEquals(1, artistAlbumCalls.get())
                assertEquals(1, artistSongCalls.get())
                assertEquals(1, playlistSongCalls.get())
                assertEquals(1, albumSongCalls.get())
                assertEquals(1, podcastEpisodeCalls.get())
                h.assertAllLoadingMore(serverA, expected = true)

                // Cancel all in-flight loadMore jobs and immediately restart fresh loadMore flights.
                h.coordinator.cancelDetailRefreshJobs()
                h.assertAllLoadingMore(serverA, expected = false)

                h.triggerAllLoadMore(serverA)
                runCurrent()
                attempt2Gates.awaitAllStarted()
                assertEquals(2, artistAlbumCalls.get())
                assertEquals(2, artistSongCalls.get())
                assertEquals(2, playlistSongCalls.get())
                assertEquals(2, albumSongCalls.get())
                assertEquals(2, podcastEpisodeCalls.get())
                h.assertAllLoadingMore(serverA, expected = true)

                // Late completion from cancelled attempt 1 must NOT clear attempt 2 loading or commit stale items.
                attempt1Gates.completeAllSuccess(serverA, prefix = "stale-1")
                runCurrent()
                h.assertAllLoadingMore(serverA, expected = true)
                h.assertAllLoadMoreErrorsNull(serverA)
                assertEquals(listOf("init-ar-al-1"), h.artistAlbumIds(serverA))
                assertEquals(listOf("init-ar-song-1"), h.artistSongIds(serverA))
                assertEquals(listOf("init-pl-song-1"), h.playlistSongIds(serverA))
                assertEquals(listOf("init-al-song-1"), h.albumSongIds(serverA))
                assertEquals(listOf("init-pod-ep-1"), h.podcastEpisodeIds(serverA))

                // Completing attempt 2 commits fresh page 2 cleanly.
                attempt2Gates.completeAllSuccess(serverA, prefix = "fresh-2")
                advanceUntilIdle()
                h.assertAllLoadingMore(serverA, expected = false)
                h.assertAllLoadMoreErrorsNull(serverA)
                h.assertAllPaginationEnded(serverA)
                assertEquals(listOf("init-ar-al-1", "fresh-2-ar-al-2"), h.artistAlbumIds(serverA))
                assertEquals(listOf("init-ar-song-1", "fresh-2-ar-song-2"), h.artistSongIds(serverA))
                assertEquals(listOf("init-pl-song-1", "fresh-2-pl-song-2"), h.playlistSongIds(serverA))
                assertEquals(listOf("init-al-song-1", "fresh-2-al-song-2"), h.albumSongIds(serverA))
                assertEquals(listOf("init-pod-ep-1", "fresh-2-pod-ep-2"), h.podcastEpisodeIds(serverA))
            } finally {
                h.dispose()
            }
        }

    @Test
    fun `targeted playlist and album loadMore cancellation resets loading and shields restarted flights from stale completions`() =
        runTest(StandardTestDispatcher()) {
            val plCalls = AtomicInteger(0)
            val alCalls = AtomicInteger(0)
            val pl1Started = CompletableDeferred<Unit>()
            val pl1Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val pl2Started = CompletableDeferred<Unit>()
            val pl2Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val al1Started = CompletableDeferred<Unit>()
            val al1Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val al2Started = CompletableDeferred<Unit>()
            val al2Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()

            val sourceA = ConfigurablePaginationSource(serverA).apply {
                onPlaylistDetail = { playlist, _ -> playlistDetailPage1(serverA, playlist, "init") }
                onAlbumDetail = { album, _ -> albumDetailPage1(serverA, album, "init") }
                onPlaylistSongs = { _, _ ->
                    if (plCalls.incrementAndGet() == 1) {
                        pl1Started.complete(Unit)
                        withContext(NonCancellable) { pl1Gate.await() }
                    } else {
                        pl2Started.complete(Unit)
                        pl2Gate.await()
                    }
                }
                onAlbumSongs = { _, _ ->
                    if (alCalls.incrementAndGet() == 1) {
                        al1Started.complete(Unit)
                        withContext(NonCancellable) { al1Gate.await() }
                    } else {
                        al2Started.complete(Unit)
                        al2Gate.await()
                    }
                }
            }

            val h = createHarness(sources = listOf(sourceA), wireSessionIsolation = false)
            try {
                h.coordinator.openPlaylist(makePlaylist(PLAYLIST_ID, serverA))
                h.coordinator.openAlbum(makeAlbum(ALBUM_ID, serverA))
                advanceUntilIdle()

                h.coordinator.loadMorePluginPlaylistSongs(serverA, PLAYLIST_ID)
                h.coordinator.loadMorePluginAlbumSongs(serverA, ALBUM_ID)
                runCurrent()
                pl1Started.await()
                al1Started.await()
                assertTrue(h.coordinator.observePluginPlaylistPaginationState(serverA, PLAYLIST_ID).value.isLoadingMoreSongs)
                assertTrue(h.coordinator.observePluginAlbumPaginationState(serverA, ALBUM_ID).value.isLoadingMoreSongs)

                // Targeted cancel must clear loading flags immediately so retry is never deadlocked.
                h.coordinator.cancelPlaylistSongsLoadMore(DetailRouteKey(serverA, PLAYLIST_ID))
                h.coordinator.cancelAlbumSongsLoadMore(DetailRouteKey(serverA, ALBUM_ID))
                assertFalse(h.coordinator.observePluginPlaylistPaginationState(serverA, PLAYLIST_ID).value.isLoadingMoreSongs)
                assertFalse(h.coordinator.observePluginAlbumPaginationState(serverA, ALBUM_ID).value.isLoadingMoreSongs)

                // Restart both flights.
                h.coordinator.loadMorePluginPlaylistSongs(serverA, PLAYLIST_ID)
                h.coordinator.loadMorePluginAlbumSongs(serverA, ALBUM_ID)
                runCurrent()
                pl2Started.await()
                al2Started.await()
                assertTrue(h.coordinator.observePluginPlaylistPaginationState(serverA, PLAYLIST_ID).value.isLoadingMoreSongs)
                assertTrue(h.coordinator.observePluginAlbumPaginationState(serverA, ALBUM_ID).value.isLoadingMoreSongs)

                // Late attempt-1 results must not clear attempt-2 loading or overwrite songs.
                pl1Gate.complete(Result.success(PluginCatalogPage(items = persistentListOf(makeSong("stale-pl-2", serverA)), page = 2, isEnd = true)))
                al1Gate.complete(Result.success(PluginCatalogPage(items = persistentListOf(makeSong("stale-al-2", serverA)), page = 2, isEnd = true)))
                runCurrent()
                assertTrue(h.coordinator.observePluginPlaylistPaginationState(serverA, PLAYLIST_ID).value.isLoadingMoreSongs)
                assertTrue(h.coordinator.observePluginAlbumPaginationState(serverA, ALBUM_ID).value.isLoadingMoreSongs)
                assertEquals(listOf("init-pl-song-1"), h.playlistSongIds(serverA))
                assertEquals(listOf("init-al-song-1"), h.albumSongIds(serverA))

                // Complete attempt 2 cleanly.
                pl2Gate.complete(Result.success(PluginCatalogPage(items = persistentListOf(makeSong("fresh-pl-2", serverA)), page = 2, isEnd = true)))
                al2Gate.complete(Result.success(PluginCatalogPage(items = persistentListOf(makeSong("fresh-al-2", serverA)), page = 2, isEnd = true)))
                advanceUntilIdle()
                assertFalse(h.coordinator.observePluginPlaylistPaginationState(serverA, PLAYLIST_ID).value.isLoadingMoreSongs)
                assertFalse(h.coordinator.observePluginAlbumPaginationState(serverA, ALBUM_ID).value.isLoadingMoreSongs)
                assertEquals(listOf("init-pl-song-1", "fresh-pl-2"), h.playlistSongIds(serverA))
                assertEquals(listOf("init-al-song-1", "fresh-al-2"), h.albumSongIds(serverA))
            } finally {
                h.dispose()
            }
        }

    @Test
    fun `pre-body cancellation before first suspension resets isLoadingMore and allows retry across all five entry points`() =
        runTest(StandardTestDispatcher()) {
            val artistAlbumCalls = AtomicInteger(0)
            val artistSongCalls = AtomicInteger(0)
            val playlistSongCalls = AtomicInteger(0)
            val albumSongCalls = AtomicInteger(0)
            val podcastEpisodeCalls = AtomicInteger(0)

            val sourceA = ConfigurablePaginationSource(serverA).apply {
                onArtistDetail = { artist, _ -> artistDetailPage1(serverA, artist, "init") }
                onPlaylistDetail = { playlist, _ -> playlistDetailPage1(serverA, playlist, "init") }
                onAlbumDetail = { album, _ -> albumDetailPage1(serverA, album, "init") }
                onPodcastDetail = { podcast, _, _ -> podcastDetailPage1(serverA, podcast, "init") }
                onArtistAlbums = { _, page ->
                    artistAlbumCalls.incrementAndGet()
                    Result.success(PluginCatalogPage(items = persistentListOf(makeAlbum("after-cancel-ar-al-2", serverA)), page = page, isEnd = true))
                }
                onArtistSongs = { _, page ->
                    artistSongCalls.incrementAndGet()
                    Result.success(PluginCatalogPage(items = persistentListOf(makeSong("after-cancel-ar-song-2", serverA)), page = page, isEnd = true))
                }
                onPlaylistSongs = { _, page ->
                    playlistSongCalls.incrementAndGet()
                    Result.success(PluginCatalogPage(items = persistentListOf(makeSong("after-cancel-pl-song-2", serverA)), page = page, isEnd = true))
                }
                onAlbumSongs = { _, page ->
                    albumSongCalls.incrementAndGet()
                    Result.success(PluginCatalogPage(items = persistentListOf(makeSong("after-cancel-al-song-2", serverA)), page = page, isEnd = true))
                }
                onPodcastEpisodes = { _, page, _ ->
                    podcastEpisodeCalls.incrementAndGet()
                    Result.success(PluginCatalogPage(items = persistentListOf(makeSong("after-cancel-pod-ep-2", serverA)), page = page, isEnd = true))
                }
            }

            val h = createHarness(sources = listOf(sourceA), wireSessionIsolation = false)
            try {
                h.openAllDetails(serverA)
                advanceUntilIdle()

                // Enqueue all 5 loadMore coroutines on StandardTestDispatcher WITHOUT calling runCurrent().
                h.triggerAllLoadMore(serverA)
                h.assertAllLoadingMore(serverA, expected = true)
                assertEquals(0, artistAlbumCalls.get())
                assertEquals(0, artistSongCalls.get())
                assertEquals(0, playlistSongCalls.get())
                assertEquals(0, albumSongCalls.get())
                assertEquals(0, podcastEpisodeCalls.get())

                // Cancel queued child jobs before any coroutine body or finally block runs.
                h.coordinatorScope.coroutineContext[Job]!!.cancelChildren()
                advanceUntilIdle()

                assertEquals(0, artistAlbumCalls.get())
                assertEquals(0, artistSongCalls.get())
                assertEquals(0, playlistSongCalls.get())
                assertEquals(0, albumSongCalls.get())
                assertEquals(0, podcastEpisodeCalls.get())
                h.assertAllLoadingMore(serverA, expected = false)
                h.assertAllLoadMoreErrorsNull(serverA)

                // Subsequent retry after pre-body cancellation must succeed across all 5 entry points.
                h.triggerAllLoadMore(serverA)
                advanceUntilIdle()

                assertEquals(1, artistAlbumCalls.get())
                assertEquals(1, artistSongCalls.get())
                assertEquals(1, playlistSongCalls.get())
                assertEquals(1, albumSongCalls.get())
                assertEquals(1, podcastEpisodeCalls.get())
                h.assertAllLoadingMore(serverA, expected = false)
                h.assertAllLoadMoreErrorsNull(serverA)
                h.assertAllPaginationEnded(serverA)
                assertEquals(listOf("init-ar-al-1", "after-cancel-ar-al-2"), h.artistAlbumIds(serverA))
                assertEquals(listOf("init-ar-song-1", "after-cancel-ar-song-2"), h.artistSongIds(serverA))
                assertEquals(listOf("init-pl-song-1", "after-cancel-pl-song-2"), h.playlistSongIds(serverA))
                assertEquals(listOf("init-al-song-1", "after-cancel-al-song-2"), h.albumSongIds(serverA))
                assertEquals(listOf("init-pod-ep-1", "after-cancel-pod-ep-2"), h.podcastEpisodeIds(serverA))
            } finally {
                h.dispose()
            }
        }

    @Test
    fun `stale failure arriving after newer success does not regress error or drop merged data across all five entry points`() =
        runTest(StandardTestDispatcher()) {
            val staleFailGates = FivePaginationGates()
            val artistAlbumCalls = AtomicInteger(0)
            val artistSongCalls = AtomicInteger(0)
            val playlistSongCalls = AtomicInteger(0)
            val albumSongCalls = AtomicInteger(0)
            val podcastEpisodeCalls = AtomicInteger(0)

            val sourceA = ConfigurablePaginationSource(serverA).apply {
                onArtistDetail = { artist, _ -> artistDetailPage1(serverA, artist, "init") }
                onPlaylistDetail = { playlist, _ -> playlistDetailPage1(serverA, playlist, "init") }
                onAlbumDetail = { album, _ -> albumDetailPage1(serverA, album, "init") }
                onPodcastDetail = { podcast, _, _ -> podcastDetailPage1(serverA, podcast, "init") }
                onArtistAlbums = { _, page ->
                    if (artistAlbumCalls.incrementAndGet() == 1) {
                        staleFailGates.awaitArtistAlbums(nonCancellable = true)
                    } else {
                        Result.success(PluginCatalogPage(items = persistentListOf(makeAlbum("winner-ar-al-2", serverA)), page = page, isEnd = true))
                    }
                }
                onArtistSongs = { _, page ->
                    if (artistSongCalls.incrementAndGet() == 1) {
                        staleFailGates.awaitArtistSongs(nonCancellable = true)
                    } else {
                        Result.success(PluginCatalogPage(items = persistentListOf(makeSong("winner-ar-song-2", serverA)), page = page, isEnd = true))
                    }
                }
                onPlaylistSongs = { _, page ->
                    if (playlistSongCalls.incrementAndGet() == 1) {
                        staleFailGates.awaitPlaylistSongs(nonCancellable = true)
                    } else {
                        Result.success(PluginCatalogPage(items = persistentListOf(makeSong("winner-pl-song-2", serverA)), page = page, isEnd = true))
                    }
                }
                onAlbumSongs = { _, page ->
                    if (albumSongCalls.incrementAndGet() == 1) {
                        staleFailGates.awaitAlbumSongs(nonCancellable = true)
                    } else {
                        Result.success(PluginCatalogPage(items = persistentListOf(makeSong("winner-al-song-2", serverA)), page = page, isEnd = true))
                    }
                }
                onPodcastEpisodes = { _, page, _ ->
                    if (podcastEpisodeCalls.incrementAndGet() == 1) {
                        staleFailGates.awaitPodcastEpisodes(nonCancellable = true)
                    } else {
                        Result.success(PluginCatalogPage(items = persistentListOf(makeSong("winner-pod-ep-2", serverA)), page = page, isEnd = true))
                    }
                }
            }

            val h = createHarness(sources = listOf(sourceA), wireSessionIsolation = false)
            try {
                h.openAllDetails(serverA)
                advanceUntilIdle()

                // Launch attempt 1 (will fail late after being superseded).
                h.triggerAllLoadMore(serverA)
                runCurrent()
                staleFailGates.awaitAllStarted()

                // Supersede attempt 1 and let attempt 2 succeed cleanly across all 5 entry points.
                h.coordinator.cancelDetailRefreshJobs()
                h.triggerAllLoadMore(serverA)
                advanceUntilIdle()

                h.assertAllLoadingMore(serverA, expected = false)
                h.assertAllLoadMoreErrorsNull(serverA)
                h.assertAllPaginationEnded(serverA)
                assertEquals(listOf("init-ar-al-1", "winner-ar-al-2"), h.artistAlbumIds(serverA))
                assertEquals(listOf("init-ar-song-1", "winner-ar-song-2"), h.artistSongIds(serverA))
                assertEquals(listOf("init-pl-song-1", "winner-pl-song-2"), h.playlistSongIds(serverA))
                assertEquals(listOf("init-al-song-1", "winner-al-song-2"), h.albumSongIds(serverA))
                assertEquals(listOf("init-pod-ep-1", "winner-pod-ep-2"), h.podcastEpisodeIds(serverA))

                // Now deliver late failures from superseded attempt 1.
                staleFailGates.completeAllFailure(IOException("stale-page-failure"))
                advanceUntilIdle()

                // Must NOT regress into stale error or drop merged winner data.
                h.assertAllLoadingMore(serverA, expected = false)
                h.assertAllLoadMoreErrorsNull(serverA)
                h.assertAllPaginationEnded(serverA)
                assertEquals(listOf("init-ar-al-1", "winner-ar-al-2"), h.artistAlbumIds(serverA))
                assertEquals(listOf("init-ar-song-1", "winner-ar-song-2"), h.artistSongIds(serverA))
                assertEquals(listOf("init-pl-song-1", "winner-pl-song-2"), h.playlistSongIds(serverA))
                assertEquals(listOf("init-al-song-1", "winner-al-song-2"), h.albumSongIds(serverA))
                assertEquals(listOf("init-pod-ep-1", "winner-pod-ep-2"), h.podcastEpisodeIds(serverA))
            } finally {
                h.dispose()
            }
        }

    @Test
    fun `loadMorePluginPodcastEpisodes is entry-gated when serverId is not the active session`() =
        runTest(StandardTestDispatcher()) {
            val podcastEpisodeCalls = AtomicInteger(0)
            val sourceA = ConfigurablePaginationSource(serverA).apply {
                onPodcastDetail = { podcast, _, _ -> podcastDetailPage1(serverA, podcast, "a1") }
                onPodcastEpisodes = { _, page, _ ->
                    podcastEpisodeCalls.incrementAndGet()
                    Result.success(PluginCatalogPage(items = persistentListOf(makeSong("a-ep-2", serverA)), page = page, isEnd = true))
                }
            }
            val sourceB = ConfigurablePaginationSource(serverB)

            // Do not wire resetSessionState so serverA's pagination map still holds page-1 state
            // when the active session switches to serverB (simulating a late UI callback race).
            val h = createHarness(sources = listOf(sourceA, sourceB), wireSessionIsolation = false)
            try {
                h.coordinator.openPodcast(makePodcast(PODCAST_ID, serverA))
                advanceUntilIdle()
                assertTrue(h.coordinator.observePluginPodcastPaginationState(serverA, PODCAST_ID).value.hasMoreSongs)

                // Switch active session to serverB.
                h.switchServer(serverB)

                // Calling loadMore for inactive serverA must be entry-gated: 0 network calls and no stuck loading.
                h.coordinator.loadMorePluginPodcastEpisodes(serverA, PODCAST_ID)
                advanceUntilIdle()

                assertEquals(
                    "Inactive session serverA must not issue getPodcastEpisodes",
                    0,
                    podcastEpisodeCalls.get(),
                )
                val pagination = h.coordinator.observePluginPodcastPaginationState(serverA, PODCAST_ID).value
                assertFalse(
                    "Entry-gated loadMorePluginPodcastEpisodes must not leave isLoadingMoreSongs stuck true",
                    pagination.isLoadingMoreSongs,
                )
                assertNull(pagination.songsLoadMoreError)
                assertEquals(listOf("a1-pod-ep-1"), h.podcastEpisodeIds(serverA))
            } finally {
                h.dispose()
            }
        }

    @Test
    fun `setPodcastSortOrder prevents in-flight old-sort-order episodes from merging into new sort order`() =
        runTest(StandardTestDispatcher()) {
            val newestPage2Started = CompletableDeferred<Unit>()
            val newestPage2Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val oldestRefreshStarted = CompletableDeferred<Unit>()
            val oldestRefreshGate = CompletableDeferred<Result<PluginPodcastDetail>>()
            val oldestPage2Started = CompletableDeferred<Unit>()
            val oldestPage2Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()

            val sourceA = ConfigurablePaginationSource(serverA).apply {
                onPodcastDetail = { podcast, page, sortOrder ->
                    when (sortOrder) {
                        PodcastEpisodeSortOrder.NEWEST_FIRST -> Result.success(
                            PluginPodcastDetail(
                                podcast = podcast,
                                episodes = persistentListOf(makeSong("ep-newest-1", serverA)),
                                isEnd = false,
                                page = page,
                                nextPage = 2,
                            ),
                        )
                        PodcastEpisodeSortOrder.OLDEST_FIRST -> {
                            oldestRefreshStarted.complete(Unit)
                            oldestRefreshGate.await()
                        }
                    }
                }
                onPodcastEpisodes = { _, _, sortOrder ->
                    when (sortOrder) {
                        PodcastEpisodeSortOrder.NEWEST_FIRST -> {
                            newestPage2Started.complete(Unit)
                            withContext(NonCancellable) { newestPage2Gate.await() }
                        }
                        PodcastEpisodeSortOrder.OLDEST_FIRST -> {
                            oldestPage2Started.complete(Unit)
                            oldestPage2Gate.await()
                        }
                    }
                }
            }

            val h = createHarness(sources = listOf(sourceA), wireSessionIsolation = false)
            try {
                // 1. Open podcast with default NEWEST_FIRST sort order and start page-2 loadMore.
                h.coordinator.openPodcast(makePodcast(PODCAST_ID, serverA))
                advanceUntilIdle()
                assertEquals(PodcastEpisodeSortOrder.NEWEST_FIRST, h.coordinator.podcastSortOrderSnapshot(DetailRouteKey(serverA, PODCAST_ID)))
                assertEquals(listOf("ep-newest-1"), h.podcastEpisodeIds(serverA))

                h.coordinator.loadMorePluginPodcastEpisodes(serverA, PODCAST_ID)
                runCurrent()
                newestPage2Started.await()
                assertTrue(h.coordinator.observePluginPodcastPaginationState(serverA, PODCAST_ID).value.isLoadingMoreSongs)

                // 2. Switch sort order to OLDEST_FIRST while NEWEST_FIRST page 2 is still in flight.
                h.coordinator.setPodcastSortOrder(serverA, PODCAST_ID, PodcastEpisodeSortOrder.OLDEST_FIRST)
                runCurrent()
                oldestRefreshStarted.await()
                assertEquals(PodcastEpisodeSortOrder.OLDEST_FIRST, h.coordinator.podcastSortOrderSnapshot(DetailRouteKey(serverA, PODCAST_ID)))
                assertFalse(
                    "Switching podcast sort order must clear in-flight loading state from cancelled old-order pagination",
                    h.coordinator.observePluginPodcastPaginationState(serverA, PODCAST_ID).value.isLoadingMoreSongs,
                )

                // 3. Complete OLDEST_FIRST page-1 refresh and start OLDEST_FIRST page-2 loadMore.
                oldestRefreshGate.complete(
                    Result.success(
                        PluginPodcastDetail(
                            podcast = makePodcast(PODCAST_ID, serverA),
                            episodes = persistentListOf(makeSong("ep-oldest-1", serverA)),
                            isEnd = false,
                            page = 1,
                            nextPage = 2,
                        ),
                    ),
                )
                advanceUntilIdle()
                assertEquals(listOf("ep-oldest-1"), h.podcastEpisodeIds(serverA))

                h.coordinator.loadMorePluginPodcastEpisodes(serverA, PODCAST_ID)
                runCurrent()
                oldestPage2Started.await()
                assertTrue(h.coordinator.observePluginPodcastPaginationState(serverA, PODCAST_ID).value.isLoadingMoreSongs)

                // 4. Late NEWEST_FIRST page 2 returns: must NOT merge into OLDEST_FIRST or clear active loading.
                newestPage2Gate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(makeSong("ep-newest-2-stale", serverA)),
                            page = 2,
                            isEnd = true,
                        ),
                    ),
                )
                runCurrent()

                val paginationMidFlight = h.coordinator.observePluginPodcastPaginationState(serverA, PODCAST_ID).value
                assertTrue(
                    "Stale NEWEST_FIRST response must not clear active OLDEST_FIRST loading state",
                    paginationMidFlight.isLoadingMoreSongs,
                )
                assertFalse(paginationMidFlight.songsIsEnd)
                assertEquals(1, paginationMidFlight.songsPage)
                assertNull(paginationMidFlight.songsLoadMoreError)
                assertEquals(listOf("ep-oldest-1"), h.podcastEpisodeIds(serverA))

                // 5. Complete OLDEST_FIRST page 2 -> only OLDEST_FIRST episodes are present.
                oldestPage2Gate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(makeSong("ep-oldest-2", serverA)),
                            page = 2,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                val finalPagination = h.coordinator.observePluginPodcastPaginationState(serverA, PODCAST_ID).value
                assertFalse(finalPagination.isLoadingMoreSongs)
                assertTrue(finalPagination.songsIsEnd)
                assertNull(finalPagination.songsLoadMoreError)
                assertEquals(listOf("ep-oldest-1", "ep-oldest-2"), h.podcastEpisodeIds(serverA))
            } finally {
                h.dispose()
            }
        }

    // -------------------------------------------------------------------------
    // Harness & Test Fixtures
    // -------------------------------------------------------------------------

    private data class PlaylistCountSyncEvent(
        val serverId: ServerId,
        val playlistId: String,
        val songCount: Int,
        val isComplete: Boolean,
        val expectedAuthRevision: Long?,
    )

    private class FivePaginationGates {
        private val artistAlbumsStarted = CompletableDeferred<Unit>()
        private val artistAlbumsGate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()
        private val artistSongsStarted = CompletableDeferred<Unit>()
        private val artistSongsGate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
        private val playlistSongsStarted = CompletableDeferred<Unit>()
        private val playlistSongsGate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
        private val albumSongsStarted = CompletableDeferred<Unit>()
        private val albumSongsGate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
        private val podcastEpisodesStarted = CompletableDeferred<Unit>()
        private val podcastEpisodesGate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()

        suspend fun awaitArtistAlbums(nonCancellable: Boolean): Result<PluginCatalogPage<Album>> {
            artistAlbumsStarted.complete(Unit)
            return if (nonCancellable) withContext(NonCancellable) { artistAlbumsGate.await() } else artistAlbumsGate.await()
        }

        suspend fun awaitArtistSongs(nonCancellable: Boolean): Result<PluginCatalogPage<Song>> {
            artistSongsStarted.complete(Unit)
            return if (nonCancellable) withContext(NonCancellable) { artistSongsGate.await() } else artistSongsGate.await()
        }

        suspend fun awaitPlaylistSongs(nonCancellable: Boolean): Result<PluginCatalogPage<Song>> {
            playlistSongsStarted.complete(Unit)
            return if (nonCancellable) withContext(NonCancellable) { playlistSongsGate.await() } else playlistSongsGate.await()
        }

        suspend fun awaitAlbumSongs(nonCancellable: Boolean): Result<PluginCatalogPage<Song>> {
            albumSongsStarted.complete(Unit)
            return if (nonCancellable) withContext(NonCancellable) { albumSongsGate.await() } else albumSongsGate.await()
        }

        suspend fun awaitPodcastEpisodes(nonCancellable: Boolean): Result<PluginCatalogPage<Song>> {
            podcastEpisodesStarted.complete(Unit)
            return if (nonCancellable) withContext(NonCancellable) { podcastEpisodesGate.await() } else podcastEpisodesGate.await()
        }

        suspend fun awaitAllStarted() {
            artistAlbumsStarted.await()
            artistSongsStarted.await()
            playlistSongsStarted.await()
            albumSongsStarted.await()
            podcastEpisodesStarted.await()
        }

        fun completeAllSuccess(serverId: ServerId, prefix: String, page: Int = 2, isEnd: Boolean = true) {
            artistAlbumsGate.complete(
                Result.success(PluginCatalogPage(items = persistentListOf(makeAlbum("$prefix-ar-al-$page", serverId)), page = page, isEnd = isEnd)),
            )
            artistSongsGate.complete(
                Result.success(PluginCatalogPage(items = persistentListOf(makeSong("$prefix-ar-song-$page", serverId)), page = page, isEnd = isEnd)),
            )
            playlistSongsGate.complete(
                Result.success(PluginCatalogPage(items = persistentListOf(makeSong("$prefix-pl-song-$page", serverId)), page = page, isEnd = isEnd)),
            )
            albumSongsGate.complete(
                Result.success(PluginCatalogPage(items = persistentListOf(makeSong("$prefix-al-song-$page", serverId)), page = page, isEnd = isEnd)),
            )
            podcastEpisodesGate.complete(
                Result.success(PluginCatalogPage(items = persistentListOf(makeSong("$prefix-pod-ep-$page", serverId)), page = page, isEnd = isEnd)),
            )
        }

        fun completeAllFailure(error: Throwable) {
            artistAlbumsGate.complete(Result.failure(error))
            artistSongsGate.complete(Result.failure(error))
            playlistSongsGate.complete(Result.failure(error))
            albumSongsGate.complete(Result.failure(error))
            podcastEpisodesGate.complete(Result.failure(error))
        }
    }

    private class ConfigurablePaginationSource(
        serverId: ServerId,
        capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsFullCatalogSync = false,
            supportsCollectionSaveMutation = false,
            supportsPodcasts = true,
            supportsUserAuth = true,
        ),
    ) : FakePluginMusicSource(serverId = serverId, capabilities = capabilities) {
        var onArtistDetail: suspend (Artist, Int) -> Result<PluginArtistDetail> = { artist, _ ->
            artistDetailPage1(serverId, artist, "default")
        }
        var onArtistAlbums: suspend (Artist, Int) -> Result<PluginCatalogPage<Album>> = { _, page ->
            Result.success(PluginCatalogPage(page = page, isEnd = true))
        }
        var onArtistSongs: suspend (Artist, Int) -> Result<PluginCatalogPage<Song>> = { _, page ->
            Result.success(PluginCatalogPage(page = page, isEnd = true))
        }
        var onPlaylistDetail: suspend (Playlist, Int) -> Result<PluginPlaylistDetail> = { playlist, _ ->
            playlistDetailPage1(serverId, playlist, "default")
        }
        var onPlaylistSongs: suspend (Playlist, Int) -> Result<PluginCatalogPage<Song>> = { _, page ->
            Result.success(PluginCatalogPage(page = page, isEnd = true))
        }
        var onAlbumDetail: suspend (Album, Int) -> Result<PluginAlbumDetail> = { album, _ ->
            albumDetailPage1(serverId, album, "default")
        }
        var onAlbumSongs: suspend (Album, Int) -> Result<PluginCatalogPage<Song>> = { _, page ->
            Result.success(PluginCatalogPage(page = page, isEnd = true))
        }
        var onPodcastDetail: suspend (Podcast, Int, PodcastEpisodeSortOrder) -> Result<PluginPodcastDetail> = { podcast, _, _ ->
            podcastDetailPage1(serverId, podcast, "default")
        }
        var onPodcastEpisodes: suspend (Podcast, Int, PodcastEpisodeSortOrder) -> Result<PluginCatalogPage<Song>> = { _, page, _ ->
            Result.success(PluginCatalogPage(page = page, isEnd = true))
        }

        override suspend fun getArtistDetail(artist: Artist, page: Int): Result<PluginArtistDetail> =
            onArtistDetail(artist, page)

        override suspend fun getArtistAlbums(artist: Artist, page: Int): Result<PluginCatalogPage<Album>> =
            onArtistAlbums(artist, page)

        override suspend fun getArtistSongs(artist: Artist, page: Int): Result<PluginCatalogPage<Song>> =
            onArtistSongs(artist, page)

        override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> =
            onPlaylistDetail(playlist, page)

        override suspend fun getPlaylistSongs(playlist: Playlist, page: Int): Result<PluginCatalogPage<Song>> =
            onPlaylistSongs(playlist, page)

        override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> =
            onAlbumDetail(album, page)

        override suspend fun getAlbumSongs(album: Album, page: Int): Result<PluginCatalogPage<Song>> =
            onAlbumSongs(album, page)

        override suspend fun getPodcastDetail(
            podcast: Podcast,
            page: Int,
            sortOrder: PodcastEpisodeSortOrder,
        ): Result<PluginPodcastDetail> = onPodcastDetail(podcast, page, sortOrder)

        override suspend fun getPodcastEpisodes(
            podcast: Podcast,
            page: Int,
            sortOrder: PodcastEpisodeSortOrder,
        ): Result<PluginCatalogPage<Song>> = onPodcastEpisodes(podcast, page, sortOrder)
    }

    private inner class CoordinatorHarness(
        val coordinator: DetailRouteCoordinator,
        val coordinatorScope: CoroutineScope,
        val sessionCoordinator: ServerSessionCoordinator,
        val activeServer: MutableStateFlow<ServerConfig?>,
        val playlistCountSyncEvents: CopyOnWriteArrayList<PlaylistCountSyncEvent>,
        private val setLibraryState: (PluginLibraryState) -> Unit,
        private val getLibraryState: () -> PluginLibraryState,
        private val unregisterIsolation: (() -> Unit)?,
    ) {
        fun switchServer(nextServerId: ServerId, authRevision: Long = 1L) {
            sessionCoordinator.prepareSwitch(nextServerId)
            activeServer.value = serverConfig(nextServerId)
            setLibraryState(
                getLibraryState().copy(
                    serverId = nextServerId,
                    authRevision = authRevision,
                    isLoggedIn = true,
                ),
            )
        }

        fun updateAuthState(serverId: ServerId, authRevision: Long, isLoggedIn: Boolean) {
            setLibraryState(
                getLibraryState().copy(
                    serverId = serverId,
                    authRevision = authRevision,
                    isLoggedIn = isLoggedIn,
                ),
            )
        }

        fun openAllDetails(serverId: ServerId) {
            coordinator.openArtist(makeArtist(ARTIST_ID, serverId))
            coordinator.openPlaylist(makePlaylist(PLAYLIST_ID, serverId))
            coordinator.openAlbum(makeAlbum(ALBUM_ID, serverId))
            coordinator.openPodcast(makePodcast(PODCAST_ID, serverId))
        }

        fun triggerAllLoadMore(serverId: ServerId) {
            coordinator.loadMorePluginArtistAlbums(serverId, ARTIST_ID)
            coordinator.loadMorePluginArtistSongs(serverId, ARTIST_ID)
            coordinator.loadMorePluginPlaylistSongs(serverId, PLAYLIST_ID)
            coordinator.loadMorePluginAlbumSongs(serverId, ALBUM_ID)
            coordinator.loadMorePluginPodcastEpisodes(serverId, PODCAST_ID)
        }

        fun assertAllLoadingMore(serverId: ServerId, expected: Boolean) {
            val artistPag = coordinator.observePluginArtistPaginationState(serverId, ARTIST_ID).value
            val playlistPag = coordinator.observePluginPlaylistPaginationState(serverId, PLAYLIST_ID).value
            val albumPag = coordinator.observePluginAlbumPaginationState(serverId, ALBUM_ID).value
            val podcastPag = coordinator.observePluginPodcastPaginationState(serverId, PODCAST_ID).value
            assertEquals("artistAlbums isLoadingMoreAlbums ($serverId)", expected, artistPag.isLoadingMoreAlbums)
            assertEquals("artistSongs isLoadingMoreSongs ($serverId)", expected, artistPag.isLoadingMoreSongs)
            assertEquals("playlistSongs isLoadingMoreSongs ($serverId)", expected, playlistPag.isLoadingMoreSongs)
            assertEquals("albumSongs isLoadingMoreSongs ($serverId)", expected, albumPag.isLoadingMoreSongs)
            assertEquals("podcastEpisodes isLoadingMoreSongs ($serverId)", expected, podcastPag.isLoadingMoreSongs)
        }

        fun assertAllLoadMoreErrorsNull(serverId: ServerId) {
            val artistPag = coordinator.observePluginArtistPaginationState(serverId, ARTIST_ID).value
            val playlistPag = coordinator.observePluginPlaylistPaginationState(serverId, PLAYLIST_ID).value
            val albumPag = coordinator.observePluginAlbumPaginationState(serverId, ALBUM_ID).value
            val podcastPag = coordinator.observePluginPodcastPaginationState(serverId, PODCAST_ID).value
            assertNull("artistAlbums error ($serverId)", artistPag.albumsLoadMoreError)
            assertNull("artistSongs error ($serverId)", artistPag.songsLoadMoreError)
            assertNull("playlistSongs error ($serverId)", playlistPag.songsLoadMoreError)
            assertNull("albumSongs error ($serverId)", albumPag.songsLoadMoreError)
            assertNull("podcastEpisodes error ($serverId)", podcastPag.songsLoadMoreError)
        }

        fun assertAllPaginationEnded(serverId: ServerId) {
            val artistPag = coordinator.observePluginArtistPaginationState(serverId, ARTIST_ID).value
            val playlistPag = coordinator.observePluginPlaylistPaginationState(serverId, PLAYLIST_ID).value
            val albumPag = coordinator.observePluginAlbumPaginationState(serverId, ALBUM_ID).value
            val podcastPag = coordinator.observePluginPodcastPaginationState(serverId, PODCAST_ID).value
            assertTrue("artistAlbums albumsIsEnd ($serverId)", artistPag.albumsIsEnd)
            assertTrue("artistSongs songsIsEnd ($serverId)", artistPag.songsIsEnd)
            assertTrue("playlistSongs songsIsEnd ($serverId)", playlistPag.songsIsEnd)
            assertTrue("albumSongs songsIsEnd ($serverId)", albumPag.songsIsEnd)
            assertTrue("podcastEpisodes songsIsEnd ($serverId)", podcastPag.songsIsEnd)
        }

        fun artistDetail(serverId: ServerId): ArtistWithAlbums? =
            coordinator.artistDetailCache.snapshot(DetailRouteKey(serverId, ARTIST_ID), ArtistWithAlbums::artist).detail

        fun playlistDetail(serverId: ServerId): PlaylistWithSongs? =
            coordinator.playlistDetailCache.snapshot(DetailRouteKey(serverId, PLAYLIST_ID), PlaylistWithSongs::playlist).detail

        fun albumDetail(serverId: ServerId): AlbumWithSongs? =
            coordinator.albumDetailCache.snapshot(DetailRouteKey(serverId, ALBUM_ID), AlbumWithSongs::album).detail

        fun podcastDetail(serverId: ServerId): PluginPodcastDetail? =
            coordinator.podcastDetailCache.snapshot(DetailRouteKey(serverId, PODCAST_ID), PluginPodcastDetail::podcast).detail

        fun artistAlbumIds(serverId: ServerId): List<String> =
            artistDetail(serverId)?.albums?.map(Album::id).orEmpty()

        fun artistSongIds(serverId: ServerId): List<String> =
            coordinator.observePluginArtistPaginationState(serverId, ARTIST_ID).value.songs.map(Song::id)

        fun playlistSongIds(serverId: ServerId): List<String> =
            playlistDetail(serverId)?.songs?.map(Song::id).orEmpty()

        fun albumSongIds(serverId: ServerId): List<String> =
            albumDetail(serverId)?.songs?.map(Song::id).orEmpty()

        fun podcastEpisodeIds(serverId: ServerId): List<String> =
            podcastDetail(serverId)?.episodes?.map(Song::id).orEmpty()

        fun dispose() {
            unregisterIsolation?.invoke()
            coordinatorScope.coroutineContext[Job]?.cancelChildren()
        }
    }

    private fun TestScope.createHarness(
        sources: List<ConfigurablePaginationSource>,
        initialServerId: ServerId = serverA,
        wireSessionIsolation: Boolean,
    ): CoordinatorHarness {
        val nowMs = AtomicLong(10_000L)
        val activeServer = MutableStateFlow<ServerConfig?>(serverConfig(initialServerId))
        val sessionCoordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        sessionCoordinator.activateServerSession(
            nextServerId = initialServerId,
            isLocalFolder = false,
            onSameServerRefreshReset = {},
        )
        val initialCaps = sources.firstOrNull { it.serverId == initialServerId }?.capabilities
            ?: SourceCapabilities.PLUGIN_DEFAULT
        var libraryState = PluginLibraryState(
            serverId = initialServerId,
            isLoggedIn = true,
            authRevision = 1L,
            supportsUserAuth = true,
            capabilities = initialCaps,
        )
        val syncEvents = CopyOnWriteArrayList<PlaylistCountSyncEvent>()
        val coordinatorScope = CoroutineScope(coroutineContext + SupervisorJob())
        val coordinator = DetailRouteCoordinator(
            scope = coordinatorScope,
            activeServer = activeServer,
            libraryRepository = unusedProxy<LibraryRepository>(),
            sessionCoordinator = sessionCoordinator,
            sourceRegistry = MultiPluginSourceRegistry(sources),
            isOfflineMode = { false },
            getString = { resId, args -> "error:$resId:${args.joinToString(",")}" },
            currentPluginLibraryState = { libraryState },
            updatePluginLibraryState = { transform -> libraryState = transform(libraryState) },
            onPluginPlaylistSongCountSynced = { sid, plId, count, isComplete, expectedAuthRev ->
                syncEvents.add(PlaylistCountSyncEvent(sid, plId, count, isComplete, expectedAuthRev))
                libraryState = libraryState.withPlaylistSongCountSynced(
                    targetServerId = sid,
                    playlistId = plId,
                    resolvedSongCount = count,
                    isComplete = isComplete,
                    expectedAuthRevision = expectedAuthRev,
                )
            },
            clockMs = { nowMs.get() },
        )
        val unregister = if (wireSessionIsolation) {
            sessionCoordinator.registerIsolationListener {
                coordinator.resetSessionState()
            }
        } else {
            null
        }
        return CoordinatorHarness(
            coordinator = coordinator,
            coordinatorScope = coordinatorScope,
            sessionCoordinator = sessionCoordinator,
            activeServer = activeServer,
            playlistCountSyncEvents = syncEvents,
            setLibraryState = { libraryState = it },
            getLibraryState = { libraryState },
            unregisterIsolation = unregister,
        )
    }

    private companion object {
        const val ARTIST_ID = "shared-artist-1"
        const val PLAYLIST_ID = "shared-playlist-1"
        const val ALBUM_ID = "shared-album-1"
        const val PODCAST_ID = "shared-podcast-1"

        fun serverConfig(serverId: ServerId): ServerConfig = ServerConfig(
            id = serverId,
            name = "Plugin ${serverId.value}",
            primaryUrl = "plugin://${serverId.pluginIdOrNull ?: serverId.value}",
            kind = ServerKind.PLUGIN,
            isActive = true,
        )

        fun makeArtist(id: String, serverId: ServerId): Artist = Artist(
            id = id,
            serverId = serverId,
            name = "Artist $id",
        )

        fun makeAlbum(id: String, serverId: ServerId, songCount: Int = 20): Album = Album(
            id = id,
            serverId = serverId,
            title = "Album $id",
            displayArtist = "Artist",
            songCount = songCount,
        )

        fun makePlaylist(id: String, serverId: ServerId, songCount: Int = 20): Playlist = Playlist(
            id = id,
            serverId = serverId,
            name = "Playlist $id",
            songCount = songCount,
        )

        fun makePodcast(id: String, serverId: ServerId): Podcast = Podcast(
            id = id,
            title = "Podcast $id",
            serverId = serverId,
        )

        fun makeSong(id: String, serverId: ServerId): Song = Song(
            id = id,
            serverId = serverId,
            title = "Track $id",
            displayArtist = "Artist",
            durationMs = 180_000L,
        )

        fun artistDetailPage1(serverId: ServerId, artist: Artist, prefix: String): Result<PluginArtistDetail> =
            Result.success(
                PluginArtistDetail(
                    artist = artist,
                    albums = PluginCatalogPage(items = persistentListOf(makeAlbum("$prefix-ar-al-1", serverId)), page = 1, isEnd = false),
                    songs = PluginCatalogPage(items = persistentListOf(makeSong("$prefix-ar-song-1", serverId)), page = 1, isEnd = false),
                    albumsIsEnd = false,
                    songsIsEnd = false,
                    albumsNextPage = 2,
                    songsNextPage = 2,
                ),
            )

        fun playlistDetailPage1(serverId: ServerId, playlist: Playlist, prefix: String): Result<PluginPlaylistDetail> =
            Result.success(
                PluginPlaylistDetail(
                    playlist = playlist,
                    page = PluginCatalogPage(items = persistentListOf(makeSong("$prefix-pl-song-1", serverId)), page = 1, isEnd = false),
                    songsIsEnd = false,
                    songsNextPage = 2,
                ),
            )

        fun albumDetailPage1(serverId: ServerId, album: Album, prefix: String): Result<PluginAlbumDetail> =
            Result.success(
                PluginAlbumDetail(
                    album = album,
                    page = PluginCatalogPage(items = persistentListOf(makeSong("$prefix-al-song-1", serverId)), page = 1, isEnd = false),
                    songsIsEnd = false,
                    songsNextPage = 2,
                ),
            )

        fun podcastDetailPage1(serverId: ServerId, podcast: Podcast, prefix: String): Result<PluginPodcastDetail> =
            Result.success(
                PluginPodcastDetail(
                    podcast = podcast,
                    episodes = persistentListOf(makeSong("$prefix-pod-ep-1", serverId)),
                    isEnd = false,
                    page = 1,
                    nextPage = 2,
                ),
            )
    }
}
