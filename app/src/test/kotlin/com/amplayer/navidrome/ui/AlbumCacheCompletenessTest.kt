package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.queue.DualTierQueueManager
import com.amplayer.navidrome.core.playback.sync.PodcastResumeCheckpoint
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.model.AlbumWithSongs
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumCacheCompletenessTest {
    private val remoteServer = ServerId("remote-a")
    private val localServer = ServerId("${ServerId.LOCAL_PREFIX}music")

    private fun song(id: String, serverId: ServerId = remoteServer) = Song(
        id = id,
        serverId = serverId,
        title = "Track $id",
        displayArtist = "Artist",
    )

    private fun album(
        id: String = "album-1",
        serverId: ServerId = remoteServer,
        songCount: Int = 12,
    ) = Album(
        id = id,
        serverId = serverId,
        title = "Album $id",
        displayArtist = "Artist",
        songCount = songCount,
    )

    @Test
    fun classify_partialRemoteCache_returnsPartialWithExpectedCount() {
        val summary = album(songCount = 12)
        val cachedSong = song("s1")
        val cachedWithSameCount = AlbumWithSongs(summary, listOf(cachedSong).toImmutableList())
        val cachedWithZeroCount = AlbumWithSongs(summary.copy(songCount = 0), listOf(cachedSong).toImmutableList())

        assertEquals(
            AlbumCacheCompleteness.Partial(listOf(cachedSong), expectedCount = 12),
            classifyAlbumCacheCompleteness(summary, cachedWithSameCount),
        )
        assertEquals(
            AlbumCacheCompleteness.Partial(listOf(cachedSong), expectedCount = 12),
            classifyAlbumCacheCompleteness(summary, cachedWithZeroCount),
        )
    }

    @Test
    fun classify_localAlbum_isAlwaysCompleteWhenNonEmpty() {
        val localSummary = album(serverId = localServer, songCount = 12)
        val localSongs = listOf(song("l1", localServer))
        val cached = AlbumWithSongs(localSummary, localSongs.toImmutableList())

        assertEquals(
            AlbumCacheCompleteness.Complete(localSongs),
            classifyAlbumCacheCompleteness(localSummary, cached),
        )
    }

    @Test
    fun classify_remoteAlbumWithUnknownSongCount_returnsUnknownCompleteness() {
        val summary = album(songCount = 0)
        val cachedSongs = listOf(song("s1"), song("s2"))
        val cached = AlbumWithSongs(summary, cachedSongs.toImmutableList())

        assertEquals(
            AlbumCacheCompleteness.UnknownCompleteness(cachedSongs),
            classifyAlbumCacheCompleteness(summary, cached),
        )
    }

    @Test
    fun classify_staleSummaryWithFresherCompleteCache_returnsComplete() {
        val summary = album(songCount = 12)
        val thirteenSongs = (1..13).map { song("s$it") }
        val cached = AlbumWithSongs(summary.copy(songCount = 13), thirteenSongs.toImmutableList())

        assertEquals(
            AlbumCacheCompleteness.Complete(thirteenSongs),
            classifyAlbumCacheCompleteness(summary, cached),
        )
    }

    @Test
    fun classify_nullOrEmptyCache_returnsEmpty() {
        val summary = album(songCount = 12)
        assertEquals(AlbumCacheCompleteness.Empty, classifyAlbumCacheCompleteness(summary, null))
        assertEquals(
            AlbumCacheCompleteness.Empty,
            classifyAlbumCacheCompleteness(summary, AlbumWithSongs(summary, emptyList<Song>().toImmutableList())),
        )
    }

    @Test
    fun resolveAlbumQuickPlay_prefersNonEmptyRefreshedTracksOverAnyCacheWithoutNotice() {
        val summary = album(songCount = 12)
        val refreshedSongs = listOf(song("r1"), song("r2"))
        val partialCached = AlbumWithSongs(summary, listOf(song("c1")).toImmutableList())

        val resolution = resolveAlbumQuickPlay(
            summaryAlbum = summary,
            refreshed = AlbumWithSongs(summary, refreshedSongs.toImmutableList()),
            cached = partialCached,
        )

        assertEquals(AlbumQuickPlayResolution(songs = refreshedSongs, notice = null), resolution)
    }

    @Test
    fun resolveAlbumQuickPlay_emptyOrNullRefreshedFallsBackByCacheCompleteness() {
        val summary = album(songCount = 3)
        val emptyRefreshed = AlbumWithSongs(summary, emptyList<Song>().toImmutableList())
        val allThree = listOf(song("s1"), song("s2"), song("s3"))

        // Complete cache -> plays silently
        assertEquals(
            AlbumQuickPlayResolution(songs = allThree, notice = null),
            resolveAlbumQuickPlay(
                summaryAlbum = summary,
                refreshed = emptyRefreshed,
                cached = AlbumWithSongs(summary, allThree.toImmutableList()),
            ),
        )

        // Unknown completeness (songCount == 0) -> plays silently
        val unknownSummary = album(songCount = 0)
        val twoSongs = listOf(song("s1"), song("s2"))
        assertEquals(
            AlbumQuickPlayResolution(songs = twoSongs, notice = null),
            resolveAlbumQuickPlay(
                summaryAlbum = unknownSummary,
                refreshed = null,
                cached = AlbumWithSongs(unknownSummary, twoSongs.toImmutableList()),
            ),
        )

        // Partial cache -> plays cached tracks + PartialCacheFallback notice
        assertEquals(
            AlbumQuickPlayResolution(
                songs = twoSongs,
                notice = AlbumPlaybackNotice.PartialCacheFallback(cachedCount = 2, expectedCount = 3),
            ),
            resolveAlbumQuickPlay(
                summaryAlbum = summary,
                refreshed = null,
                cached = AlbumWithSongs(summary, twoSongs.toImmutableList()),
            ),
        )

        // Empty cache -> returns empty songs + LoadFailed notice
        assertEquals(
            AlbumQuickPlayResolution(songs = emptyList(), notice = AlbumPlaybackNotice.LoadFailed),
            resolveAlbumQuickPlay(
                summaryAlbum = summary,
                refreshed = emptyRefreshed,
                cached = null,
            ),
        )
    }

    @Test
    fun playAlbumByFetch_partialCacheAndRefreshFails_playsCachedTrackAndEmitsPartialNotice() {
        val harness = QuickPlayHarness(activeServerId = remoteServer)
        try {
            val summary = album(songCount = 12)
            val cachedSong = song("s1")
            harness.library.cached = AlbumWithSongs(summary, listOf(cachedSong).toImmutableList())
            harness.library.refreshResult = Result.failure(IOException("offline"))

            harness.viewModel.playAlbumByFetch(summary, AlbumQuickPlayMode.SHUFFLE)

            assertEquals(1, harness.playback.playAlbumCalls.size)
            assertEquals(listOf(cachedSong), harness.playback.playAlbumCalls.single().songs)
            assertTrue(harness.playback.playAlbumCalls.single().shuffle)
            assertTrue(harness.playback.playNextCalls.isEmpty())
            assertTrue(harness.playback.playLaterCalls.isEmpty())
            assertEquals(
                listOf(AlbumPlaybackNotice.PartialCacheFallback(cachedCount = 1, expectedCount = 12)),
                harness.collectedNotices,
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun playAlbumByFetch_localAlbum_playsWithoutPartialNotice() {
        val harness = QuickPlayHarness(activeServerId = localServer)
        try {
            val summary = album(serverId = localServer, songCount = 12)
            val cachedSongs = listOf(song("l1", localServer), song("l2", localServer))
            harness.library.cached = AlbumWithSongs(summary, cachedSongs.toImmutableList())
            harness.library.refreshResult = Result.failure(IOException("local unavailable"))

            harness.viewModel.playAlbumByFetch(summary)

            assertEquals(1, harness.playback.playAlbumCalls.size)
            assertEquals(cachedSongs, harness.playback.playAlbumCalls.single().songs)
            assertTrue(harness.collectedNotices.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun playAlbumByFetch_unknownSongCountAndRefreshFails_playsCachedWithoutNotice() {
        val harness = QuickPlayHarness(activeServerId = remoteServer)
        try {
            val summary = album(songCount = 0)
            val cachedSongs = listOf(song("s1"), song("s2"))
            harness.library.cached = AlbumWithSongs(summary, cachedSongs.toImmutableList())
            harness.library.refreshResult = Result.failure(IOException("offline"))

            harness.viewModel.playAlbumByFetch(summary)

            assertEquals(1, harness.playback.playAlbumCalls.size)
            assertEquals(cachedSongs, harness.playback.playAlbumCalls.single().songs)
            assertTrue(harness.collectedNotices.isEmpty())
        } finally {
            harness.close()
        }
    }

    @Test
    fun playAlbumByFetch_playNextOnlyOnPartialFallback_queuesNextAndEmitsPartialNotice() {
        val harness = QuickPlayHarness(activeServerId = remoteServer)
        try {
            val summary = album(songCount = 12)
            val cachedSong = song("s1")
            harness.library.cached = AlbumWithSongs(summary, listOf(cachedSong).toImmutableList())
            harness.library.refreshResult = Result.failure(IOException("offline"))

            harness.viewModel.playAlbumByFetch(summary, AlbumQuickPlayMode.PLAY_NEXT)

            assertTrue(harness.playback.playAlbumCalls.isEmpty())
            assertEquals(listOf(listOf(cachedSong)), harness.playback.playNextCalls)
            assertTrue(harness.playback.playLaterCalls.isEmpty())
            assertEquals(
                listOf(AlbumPlaybackNotice.PartialCacheFallback(cachedCount = 1, expectedCount = 12)),
                harness.collectedNotices,
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun playAlbumByFetch_playLaterOnPartialFallback_queuesLaterAndEmitsPartialNotice() {
        val harness = QuickPlayHarness(activeServerId = remoteServer)
        try {
            val summary = album(songCount = 12)
            val cachedSong = song("s1")
            harness.library.cached = AlbumWithSongs(summary, listOf(cachedSong).toImmutableList())
            harness.library.refreshResult = Result.failure(IOException("offline"))

            harness.viewModel.playAlbumByFetch(summary, AlbumQuickPlayMode.PLAY_LATER)

            assertTrue(harness.playback.playAlbumCalls.isEmpty())
            assertTrue(harness.playback.playNextCalls.isEmpty())
            assertEquals(listOf(listOf(cachedSong)), harness.playback.playLaterCalls)
            assertEquals(
                listOf(AlbumPlaybackNotice.PartialCacheFallback(cachedCount = 1, expectedCount = 12)),
                harness.collectedNotices,
            )
        } finally {
            harness.close()
        }
    }

    @Test
    fun playAlbumByFetch_playLaterOnEmptyCacheAndRefreshFails_doesNotQueueAndEmitsLoadFailed() {
        val harness = QuickPlayHarness(activeServerId = remoteServer)
        try {
            val summary = album(songCount = 12)
            harness.library.cached = null
            harness.library.refreshResult = Result.failure(IOException("offline"))

            harness.viewModel.playAlbumByFetch(summary, AlbumQuickPlayMode.PLAY_LATER)

            assertTrue(harness.playback.playAlbumCalls.isEmpty())
            assertTrue(harness.playback.playNextCalls.isEmpty())
            assertTrue(harness.playback.playLaterCalls.isEmpty())
            assertEquals(listOf(AlbumPlaybackNotice.LoadFailed), harness.collectedNotices)
        } finally {
            harness.close()
        }
    }

    @Test
    fun playAlbumByFetch_dualTierQueue_playNextAndPlayLaterProduceExactDistinctOrders() {
        val songA = song("A")
        val songB = song("B")
        val songC = song("C")
        val albumDE = album(id = "album-de", songCount = 2)
        val songsDE = listOf(song("D"), song("E"))

        // Verify PLAY_NEXT via LibraryBrowseViewModel.playAlbumByFetch: [A(cur), B(prio), C(cont)] -> [A, D, E, B, C]
        val nextHarness = QuickPlayHarness(activeServerId = remoteServer)
        try {
            nextHarness.queue.setQueue(listOf(songA, songC), startIndex = 0)
            nextHarness.queue.playNext(listOf(songB))
            nextHarness.library.refreshResult = Result.success(AlbumWithSongs(albumDE, songsDE.toImmutableList()))

            nextHarness.viewModel.playAlbumByFetch(albumDE, AlbumQuickPlayMode.PLAY_NEXT)

            val snapshot = nextHarness.queue.currentSnapshot
            assertEquals(listOf("A", "D", "E", "B", "C"), snapshot.items.map { it.song.id })
            assertEquals(0, snapshot.currentIndex)
            assertEquals(
                listOf(
                    QueueSection.CURRENT,
                    QueueSection.UP_NEXT_PRIORITY,
                    QueueSection.UP_NEXT_PRIORITY,
                    QueueSection.UP_NEXT_PRIORITY,
                    QueueSection.CONTINUATION,
                ),
                snapshot.items.map { it.section },
            )
            assertEquals(listOf(songsDE), nextHarness.playback.playNextCalls)
            assertTrue(nextHarness.playback.playLaterCalls.isEmpty())
            assertTrue(nextHarness.collectedNotices.isEmpty())
        } finally {
            nextHarness.close()
        }

        // Verify PLAY_LATER via LibraryBrowseViewModel.playAlbumByFetch: [A(cur), B(prio), C(cont)] -> [A, B, D, E, C]
        val laterHarness = QuickPlayHarness(activeServerId = remoteServer)
        try {
            laterHarness.queue.setQueue(listOf(songA, songC), startIndex = 0)
            laterHarness.queue.playNext(listOf(songB))
            laterHarness.library.refreshResult = Result.success(AlbumWithSongs(albumDE, songsDE.toImmutableList()))

            laterHarness.viewModel.playAlbumByFetch(albumDE, AlbumQuickPlayMode.PLAY_LATER)

            val snapshot = laterHarness.queue.currentSnapshot
            assertEquals(listOf("A", "B", "D", "E", "C"), snapshot.items.map { it.song.id })
            assertEquals(0, snapshot.currentIndex)
            assertEquals(
                listOf(
                    QueueSection.CURRENT,
                    QueueSection.UP_NEXT_PRIORITY,
                    QueueSection.UP_NEXT_PRIORITY,
                    QueueSection.UP_NEXT_PRIORITY,
                    QueueSection.CONTINUATION,
                ),
                snapshot.items.map { it.section },
            )
            assertTrue(laterHarness.playback.playNextCalls.isEmpty())
            assertEquals(listOf(songsDE), laterHarness.playback.playLaterCalls)
            assertTrue(laterHarness.collectedNotices.isEmpty())
        } finally {
            laterHarness.close()
        }
    }

    @Test
    fun playAlbumByFetch_emptyCacheAndRefreshFails_doesNotPlayAndEmitsLoadFailed() {
        val harness = QuickPlayHarness(activeServerId = remoteServer)
        try {
            val summary = album(songCount = 12)
            harness.library.cached = null
            harness.library.refreshResult = Result.failure(IOException("offline"))

            harness.viewModel.playAlbumByFetch(summary)

            assertTrue(harness.playback.playAlbumCalls.isEmpty())
            assertTrue(harness.playback.playNextCalls.isEmpty())
            assertEquals(listOf(AlbumPlaybackNotice.LoadFailed), harness.collectedNotices)
        } finally {
            harness.close()
        }
    }

    @Test
    fun playAlbumByFetch_staleSummaryWithFresherCompleteCache_playsAllWithoutNotice() {
        val harness = QuickPlayHarness(activeServerId = remoteServer)
        try {
            val summary = album(songCount = 12)
            val thirteenSongs = (1..13).map { song("s$it") }
            harness.library.cached = AlbumWithSongs(summary.copy(songCount = 13), thirteenSongs.toImmutableList())
            harness.library.refreshResult = Result.failure(IOException("offline"))

            harness.viewModel.playAlbumByFetch(summary)

            assertEquals(1, harness.playback.playAlbumCalls.size)
            assertEquals(thirteenSongs, harness.playback.playAlbumCalls.single().songs)
            assertNull(harness.collectedNotices.firstOrNull())
        } finally {
            harness.close()
        }
    }

    private data class PlayAlbumCall(
        val album: Album,
        val songs: List<Song>,
        val startIndex: Int,
        val shuffle: Boolean,
    )

    private class RecordingLibraryRepository : LibraryRepository by unusedProxy() {
        var cached: AlbumWithSongs? = null
        var refreshResult: Result<AlbumWithSongs> = Result.failure(IOException("not configured"))

        override fun observeAlbumDetail(serverId: ServerId, albumId: String) = flowOf(cached)

        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> =
            refreshResult
    }

    private class RecordingPlaybackController(
        private val queue: DualTierQueueManager,
    ) : PlaybackController by unusedProxy() {
        override val playbackState: StateFlow<PlaybackUiState> = MutableStateFlow(PlaybackUiState())
        override val podcastResumeCheckpoints: Flow<PodcastResumeCheckpoint> = emptyFlow()
        val playAlbumCalls = mutableListOf<PlayAlbumCall>()
        val playNextCalls = mutableListOf<List<Song>>()
        val playLaterCalls = mutableListOf<List<Song>>()

        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) {
            playAlbumCalls += PlayAlbumCall(album, songs, startIndex, shuffle)
            queue.setQueue(songs = songs, startIndex = startIndex, shuffle = shuffle)
        }

        override fun playNext(songs: List<Song>) {
            playNextCalls += songs
            queue.playNext(songs)
        }

        override fun playLater(songs: List<Song>) {
            playLaterCalls += songs
            queue.playLater(songs)
        }

        override fun stopAndClearQueue() {
            queue.clear()
        }
    }

    private class StubServerRepository : ServerRepository by unusedProxy() {
        override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(persistentListOf())
        override val activeServer: StateFlow<ServerConfig?> = MutableStateFlow(null)
        override fun disconnectAllConnections() = Unit
    }

    private class QuickPlayHarness(activeServerId: ServerId) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val queue = DualTierQueueManager()
        val library = RecordingLibraryRepository()
        val playback = RecordingPlaybackController(queue)
        val collectedNotices = mutableListOf<AlbumPlaybackNotice>()
        private val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = playback::stopAndClearQueue,
        )
        val viewModel = LibraryBrowseViewModel(
            serverRepository = StubServerRepository(),
            libraryRepository = library,
            playbackPersistenceRepository = unusedProxy<PlaybackPersistenceRepository>(),
            playbackController = playback,
            localFolderLibraryManager = unusedProxy<LocalFolderSessionBridge>(),
            sessionCoordinator = coordinator,
            scopeOverride = scope,
        )

        init {
            coordinator.activateServerSession(
                nextServerId = activeServerId,
                isLocalFolder = activeServerId.isLocalFolderId,
                onSameServerRefreshReset = {},
            )
            scope.launch {
                viewModel.albumPlaybackNotices.collect { collectedNotices += it }
            }
        }

        fun close() {
            scope.cancel()
        }
    }

    companion object {
        private inline fun <reified T : Any> unusedProxy(): T = Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java),
        ) { _, method, _ ->
            error("Unexpected call to ${T::class.simpleName}.${method.name}")
        } as T
    }
}
