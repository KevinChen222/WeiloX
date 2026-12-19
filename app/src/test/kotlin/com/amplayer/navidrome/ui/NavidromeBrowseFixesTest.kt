package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.ui.album.resolveAlbumTrackArtistSubtitle
import com.amplayer.navidrome.ui.browse.SearchBrowseCoordinator
import com.amplayer.navidrome.ui.browse.collectArtistSongsAcrossAlbums
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavidromeBrowseFixesTest {

    private val remoteServerId = ServerId("srv-nav-1")
    private val localServerId = ServerId("local:folder-1")

    private fun album(
        id: String,
        serverId: ServerId = remoteServerId,
        coverArtId: String? = "cov-$id",
        genres: List<String> = emptyList(),
        songCount: Int = 2,
    ): Album = Album(
        id = id,
        serverId = serverId,
        title = "Album $id",
        displayArtist = "Artist A",
        coverArtId = coverArtId,
        genres = genres.toImmutableList(),
        songCount = songCount,
    )

    private fun song(
        id: String,
        albumId: String,
        serverId: ServerId = remoteServerId,
    ): Song = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        albumId = albumId,
        albumTitle = "Album $albumId",
        displayArtist = "Artist A",
        durationMs = 180_000L,
    )

    // --- 1. Artist multi-album shuffle aggregation ---

    @Test
    fun collectArtistSongsAcrossAlbums_aggregatesAllAlbumsWithBoundedConcurrencyAndDedup() = runBlocking {
        val alb1 = album("alb-1", songCount = 2) // already fully cached in Room
        val alb2 = album("alb-2", songCount = 2) // missing from Room -> fetched remotely
        val alb3 = album("alb-3", songCount = 2) // partial in Room (1/2) -> fetched remotely
        val alb4 = album("alb-4", songCount = 2) // remote fails -> falls back to cached song

        val activeFetches = AtomicInteger(0)
        val peakConcurrency = AtomicInteger(0)
        val refreshedIds = CopyOnWriteArrayList<String>()

        val repo = object : LibraryRepository by unusedProxy() {
            override suspend fun getCachedSongsByAlbumIds(
                serverId: ServerId,
                albumIds: List<String>,
            ): Map<String, ImmutableList<Song>> = mapOf(
                "alb-1" to persistentListOf(song("s1", "alb-1"), song("s2", "alb-1")),
                "alb-3" to persistentListOf(song("s5", "alb-3")),
                "alb-4" to persistentListOf(song("s7", "alb-4")),
            )

            override suspend fun refreshAlbumDetail(
                serverId: ServerId,
                albumId: String,
            ): Result<AlbumWithSongs> {
                val now = activeFetches.incrementAndGet()
                peakConcurrency.accumulateAndGet(now, ::maxOf)
                refreshedIds += albumId
                try {
                    delay(40L)
                    return when (albumId) {
                        "alb-2" -> Result.success(
                            AlbumWithSongs(
                                album = alb2,
                                // s2 duplicates alb-1's track id to verify deduplication.
                                songs = persistentListOf(song("s3", "alb-2"), song("s4", "alb-2"), song("s2", "alb-2")),
                            ),
                        )
                        "alb-3" -> Result.success(
                            AlbumWithSongs(
                                album = alb3,
                                songs = persistentListOf(song("s5", "alb-3"), song("s6", "alb-3")),
                            ),
                        )
                        "alb-4" -> Result.failure(IOException("transient network error"))
                        else -> Result.failure(IllegalArgumentException(albumId))
                    }
                } finally {
                    activeFetches.decrementAndGet()
                }
            }
        }

        val result = collectArtistSongsAcrossAlbums(
            serverId = remoteServerId,
            artistId = "ar-1",
            albums = listOf(alb1, alb2, alb3, alb4),
            libraryRepository = repo,
            isSessionCurrent = { true },
            maxConcurrency = 2,
        )

        // All 4 albums represented, zero duplicates, and already-cached alb-1 was NOT refetched.
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5", "s6", "s7"), result.map { it.id })
        assertTrue("alb-1 should stay Room-only", "alb-1" !in refreshedIds)
        assertEquals(setOf("alb-2", "alb-3", "alb-4"), refreshedIds.toSet())
        assertTrue("Expected concurrency <= 2, peak was ${peakConcurrency.get()}", peakConcurrency.get() <= 2)
    }

    @Test
    fun collectArtistSongsAcrossAlbums_localServerNeverCallsRemoteRefresh() = runBlocking {
        val alb1 = album("l-1", serverId = localServerId, songCount = 2)
        val alb2 = album("l-2", serverId = localServerId, songCount = 2)
        val remoteCalls = AtomicInteger(0)

        val repo = object : LibraryRepository by unusedProxy() {
            override suspend fun getCachedSongsByAlbumIds(
                serverId: ServerId,
                albumIds: List<String>,
            ): Map<String, ImmutableList<Song>> = mapOf(
                "l-1" to persistentListOf(song("ls1", "l-1", serverId = localServerId)),
                "l-2" to persistentListOf(song("ls2", "l-2", serverId = localServerId)),
            )

            override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> {
                remoteCalls.incrementAndGet()
                return Result.failure(AssertionError("Local server must not call refreshAlbumDetail"))
            }
        }

        val songs = collectArtistSongsAcrossAlbums(
            serverId = localServerId,
            artistId = "ar-local",
            albums = listOf(alb1, alb2),
            libraryRepository = repo,
            isSessionCurrent = { true },
        )

        assertEquals(listOf("ls1", "ls2"), songs.map { it.id })
        assertEquals(0, remoteCalls.get())
    }

    // --- 2. Search page genre cover mismatch ---

    @Test
    fun buildGenreCoverLookup_neverFallsBackToUnrelatedAlbums() {
        val newestRockAlbum = album("al-rock", coverArtId = "cov-rock", genres = listOf("Rock"))
        val lookup = buildGenreCoverLookup(
            activeServerId = remoteServerId,
            genreCoverArtIds = mapOf("jazz" to "cov-jazz"),
            sampleAlbums = listOf(newestRockAlbum),
            tier = CoverArtTier.THUMBNAIL_240,
        )

        assertEquals("cov-jazz", lookup["jazz"]?.coverArtId)
        assertEquals("cov-rock", lookup["rock"]?.coverArtId)
        assertNull("Unmatched genre must not receive an unrelated album cover", lookup["classical"])
    }

    @Test
    fun searchBrowseCoordinator_resolvesRoomGenreCoversFirstThenLazilyCachesMissingRemoteGenres() = runBlocking {
        val server = ServerConfig(
            id = remoteServerId,
            name = "Navidrome",
            primaryUrl = "https://music.example.com",
            username = "tester",
            kind = ServerKind.SUBSONIC,
        )
        val activeServer = MutableStateFlow<ServerConfig?>(server)
        val sessionCoordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        sessionCoordinator.activateServerSession(
            nextServerId = remoteServerId,
            isLocalFolder = false,
            onSameServerRefreshReset = {},
        )

        val remoteFetchCounts = ConcurrentHashMap<String, AtomicInteger>()
        val activeRemote = AtomicInteger(0)
        val peakRemote = AtomicInteger(0)

        val repo = object : LibraryRepository by unusedProxy() {
            override suspend fun getCachedGenreCoverArtIds(
                serverId: ServerId,
                musicFolderId: String?,
            ): Map<String, String> = mapOf("rock" to "room-rock-cover")

            override suspend fun fetchRemoteGenreCoverArtId(
                serverId: ServerId,
                genre: String,
                musicFolderId: String?,
            ): String? {
                val key = genre.trim().lowercase()
                remoteFetchCounts.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
                val cur = activeRemote.incrementAndGet()
                peakRemote.accumulateAndGet(cur, ::maxOf)
                try {
                    delay(25L)
                    return when (key) {
                        "jazz" -> "remote-jazz-cover"
                        "ambient" -> "remote-ambient-cover"
                        "emptygenre" -> null
                        else -> null
                    }
                } finally {
                    activeRemote.decrementAndGet()
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coordinator = SearchBrowseCoordinator(
                scope = scope,
                activeServer = activeServer,
                libraryRepository = repo,
                sessionCoordinator = sessionCoordinator,
                sourceRegistry = null,
                getString = { id, _ -> id.toString() },
            )
            coordinator.startObservers()

            coordinator.ensureGenreCovers(listOf("Rock", "Jazz", "Ambient", "EmptyGenre"))

            withTimeout(3_000L) {
                while (
                    coordinator.genreCoverArtIds.value.size < 3 ||
                    (remoteFetchCounts["emptygenre"]?.get() ?: 0) < 1
                ) {
                    delay(15L)
                }
            }

            val covers = coordinator.genreCoverArtIds.value
            assertEquals("room-rock-cover", covers["rock"])
            assertEquals("remote-jazz-cover", covers["jazz"])
            assertEquals("remote-ambient-cover", covers["ambient"])
            assertNull(covers["emptygenre"])

            // Rock was resolved from Room so remote API must not be called for it.
            assertEquals(0, remoteFetchCounts["rock"]?.get() ?: 0)
            assertEquals(1, remoteFetchCounts["jazz"]?.get() ?: 0)
            assertEquals(1, remoteFetchCounts["ambient"]?.get() ?: 0)
            assertTrue("Expected remote concurrency <= 2, got ${peakRemote.get()}", peakRemote.get() <= 2)

            // Calling ensureGenreCovers again for the same genres (including EmptyGenre) must be cached.
            coordinator.ensureGenreCovers(listOf("Rock", "Jazz", "Ambient", "EmptyGenre"))
            delay(80L)
            assertEquals(1, remoteFetchCounts["jazz"]?.get() ?: 0)
            assertEquals(1, remoteFetchCounts["emptygenre"]?.get() ?: 0)

            // Resetting session clears genre cover cache cleanly.
            coordinator.resetSessionState()
            assertTrue(coordinator.genreCoverArtIds.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    // --- 3. Album detail track artist subtitle ---

    @Test
    fun resolveAlbumTrackArtistSubtitle_showsOnlyWhenNonBlankAndDifferentFromAlbumArtist() {
        // Exact match -> hidden
        assertNull(resolveAlbumTrackArtistSubtitle("Daft Punk", "Daft Punk"))
        // Case-insensitive + surrounding whitespace match -> hidden
        assertNull(resolveAlbumTrackArtistSubtitle("  daft punk ", "Daft Punk"))
        // Blank track artist -> hidden
        assertNull(resolveAlbumTrackArtistSubtitle("   ", "Daft Punk"))
        assertNull(resolveAlbumTrackArtistSubtitle(null, "Daft Punk"))
        // Featuring track -> shown (trimmed)
        assertEquals(
            "Daft Punk feat. Pharrell Williams",
            resolveAlbumTrackArtistSubtitle("  Daft Punk feat. Pharrell Williams ", "Daft Punk"),
        )
        // Compilation album ("Various Artists") -> shown
        assertEquals(
            "Radiohead",
            resolveAlbumTrackArtistSubtitle("Radiohead", "Various Artists"),
        )
        // Blank album artist with non-blank track artist -> shown
        assertEquals(
            "Solo Guest",
            resolveAlbumTrackArtistSubtitle("Solo Guest", "  "),
        )
    }

    private inline fun <reified T : Any> unusedProxy(): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, _ ->
        throw UnsupportedOperationException("Unexpected call to ${T::class.simpleName}.${method.name}")
    } as T
}
