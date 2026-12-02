package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
    fun playAlbumByFetch_partialCacheAndRefreshFails_playsCachedTrackAndEmitsPartialNotice() {
        val harness = QuickPlayHarness(activeServerId = remoteServer)
        try {
            val summary = album(songCount = 12)
            val cachedSong = song("s1")
            harness.library.cached = AlbumWithSongs(summary, listOf(cachedSong).toImmutableList())
            harness.library.refreshResult = Result.failure(IOException("offline"))

            harness.viewModel.playAlbumByFetch(summary, shuffle = true, playNextOnly = false)

            assertEquals(1, harness.playback.playAlbumCalls.size)
            assertEquals(listOf(cachedSong), harness.playback.playAlbumCalls.single().songs)
            assertTrue(harness.playback.playAlbumCalls.single().shuffle)
            assertTrue(harness.playback.playNextCalls.isEmpty())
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

            harness.viewModel.playAlbumByFetch(summary, playNextOnly = true)

            assertTrue(harness.playback.playAlbumCalls.isEmpty())
            assertEquals(listOf(listOf(cachedSong)), harness.playback.playNextCalls)
            assertEquals(
                listOf(AlbumPlaybackNotice.PartialCacheFallback(cachedCount = 1, expectedCount = 12)),
                harness.collectedNotices,
            )
        } finally {
            harness.close()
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

    private class RecordingPlaybackController : PlaybackController by unusedProxy() {
        override val playbackState: StateFlow<PlaybackUiState> = MutableStateFlow(PlaybackUiState())
        val playAlbumCalls = mutableListOf<PlayAlbumCall>()
        val playNextCalls = mutableListOf<List<Song>>()

        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) {
            playAlbumCalls += PlayAlbumCall(album, songs, startIndex, shuffle)
        }

        override fun playNext(songs: List<Song>) {
            playNextCalls += songs
        }

        override fun stopAndClearQueue() = Unit
    }

    private class StubServerRepository : ServerRepository by unusedProxy() {
        override val activeServer: StateFlow<ServerConfig?> = MutableStateFlow(null)
        override fun disconnectAllConnections() = Unit
    }

    private class QuickPlayHarness(activeServerId: ServerId) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val library = RecordingLibraryRepository()
        val playback = RecordingPlaybackController()
        val collectedNotices = mutableListOf<AlbumPlaybackNotice>()
        private val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = playback::stopAndClearQueue,
        )
        val viewModel = LibraryBrowseViewModel(
            serverRepository = StubServerRepository(),
            subsonicApiClient = unusedProxy<SubsonicApiClient>(),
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
