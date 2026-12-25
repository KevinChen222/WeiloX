package com.amplayer.navidrome.core.playback.autoplay

import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.playback.sync.MapSourceRegistry
import com.amplayer.navidrome.core.playback.sync.StubMusicSource
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import com.amplayer.navidrome.core.source.SourceCapabilities
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoplayRadioControllerTest {

    private val serverId = ServerId.forPlugin("weilox.navidrome@home")
    private val localServerId = ServerId("${ServerId.LOCAL_PREFIX}music")

    private fun song(id: String, genre: String? = "Electronic", server: ServerId = serverId): Song = Song(
        id = id,
        serverId = server,
        title = "Track $id",
        displayArtist = "Artist",
        genres = if (genre != null) persistentListOf(genre) else persistentListOf(),
        durationMs = 200_000L,
    )

    private fun snapshotWith(
        songs: List<Song>,
        currentIndex: Int,
        isAutoplayEnabled: Boolean = true,
        repeatMode: RepeatMode = RepeatMode.OFF,
    ): PlaybackQueueSnapshot = PlaybackQueueSnapshot(
        items = songs.mapIndexed { idx, s ->
            PlaybackQueueItem(
                queueItemId = "q-$idx",
                song = s,
                section = when {
                    idx < currentIndex -> QueueSection.HISTORY
                    idx == currentIndex -> QueueSection.CURRENT
                    else -> QueueSection.CONTINUATION
                },
                originalIndex = idx,
            )
        }.toImmutableList(),
        currentIndex = currentIndex,
        repeatMode = repeatMode,
        isAutoplayEnabled = isAutoplayEnabled,
    )

    private class FakeRadioSource(
        serverId: ServerId,
        capabilities: SourceCapabilities = StubMusicSource.NAVIDROME_LIKE_CAPABILITIES,
        private val similarHandler: (Song, Int) -> ImmutableList<Song> = { _, _ -> persistentListOf() },
        private val randomHandler: (PluginRandomSongsRequest) -> ImmutableList<Song> = { persistentListOf() },
    ) : StubMusicSource(serverId = serverId, capabilities = capabilities) {
        var similarCalls: Int = 0
        var randomCalls: Int = 0

        override suspend fun getSimilarSongs(song: Song, count: Int): Result<ImmutableList<Song>> {
            similarCalls++
            return Result.success(similarHandler(song, count))
        }

        override suspend fun getRandomSongs(request: PluginRandomSongsRequest): Result<ImmutableList<Song>> {
            randomCalls++
            return Result.success(randomHandler(request))
        }
    }

    @Test
    fun shouldFetchMore_respectsAutoplayFlagRepeatAllAndRemainingThreshold() {
        val source = FakeRadioSource(serverId)
        val controller = AutoplayRadioController(MapSourceRegistry(mapOf(serverId to source)))
        val fiveSongs = (1..5).map { song("s$it") }

        assertFalse(controller.shouldFetchMore(snapshotWith(fiveSongs, currentIndex = 0)))
        assertTrue(controller.shouldFetchMore(snapshotWith(fiveSongs, currentIndex = 2)))
        assertFalse(controller.shouldFetchMore(snapshotWith(fiveSongs, currentIndex = 4, repeatMode = RepeatMode.ALL)))
        assertFalse(controller.shouldFetchMore(snapshotWith(fiveSongs, currentIndex = 4, isAutoplayEnabled = false)))
    }

    @Test
    fun fetchNextAutoplayTracks_deduplicatesQueueAndRecentHistory() = runTest {
        val source = FakeRadioSource(
            serverId = serverId,
            similarHandler = { _, _ ->
                persistentListOf(
                    song("s1"),
                    song("s2"),
                    song("recent-1"),
                    song("sim-A"),
                    song("sim-A"),
                    song("sim-B"),
                )
            },
        )
        val controller = AutoplayRadioController(MapSourceRegistry(mapOf(serverId to source)))
        controller.recordPlayedSong("recent-1")

        val snap = snapshotWith(listOf(song("s1"), song("s2")), currentIndex = 1)
        val fetched = controller.fetchNextAutoplayTracks(snap, count = 20)

        assertEquals(listOf("sim-A", "sim-B"), fetched.map { it.id })
        assertEquals(1, source.similarCalls)
        assertEquals(0, source.randomCalls)
    }

    @Test
    fun emptySimilarSongs_degradesGracefullyToGetRandomSongsByGenreThenGlobal() = runTest {
        val requestedGenres = mutableListOf<String?>()
        val source = FakeRadioSource(
            serverId = serverId,
            similarHandler = { _, _ -> persistentListOf() },
            randomHandler = { req ->
                requestedGenres += req.genre
                if (req.genre == "Ambient") {
                    persistentListOf(song("s1"), song("rand-ambient-1"), song("rand-ambient-2"))
                } else {
                    persistentListOf(song("rand-global"))
                }
            },
        )
        val controller = AutoplayRadioController(MapSourceRegistry(mapOf(serverId to source)))
        val snap = snapshotWith(listOf(song("s1", genre = "Ambient")), currentIndex = 0)

        val fetched = controller.fetchNextAutoplayTracks(snap, count = 20)
        assertEquals(listOf("rand-ambient-1", "rand-ambient-2"), fetched.map { it.id })
        assertEquals(listOf("Ambient"), requestedGenres)
    }

    @Test
    fun failingSimilarSongsAndEmptyGenreRandom_degradesToGlobalRandomSongs() = runTest {
        val requestedGenres = mutableListOf<String?>()
        val source = FakeRadioSource(
            serverId = serverId,
            similarHandler = { _, _ -> error("Simulated server error") },
            randomHandler = { req ->
                requestedGenres += req.genre
                if (req.genre != null) persistentListOf() else persistentListOf(song("global-1"))
            },
        )
        val controller = AutoplayRadioController(MapSourceRegistry(mapOf(serverId to source)))
        val snap = snapshotWith(listOf(song("s1", genre = "RareGenre")), currentIndex = 0)

        val fetched = controller.fetchNextAutoplayTracks(snap, count = 20)
        assertEquals(listOf("global-1"), fetched.map { it.id })
        assertEquals(listOf("RareGenre", null), requestedGenres)
    }

    @Test
    fun emptySeedCoolsDownWhileDifferentSeedCanFetch() = runTest {
        val source = FakeRadioSource(serverId)
        val radio = AutoplayRadioController(MapSourceRegistry(mapOf(serverId to source)))
        val seed = snapshotWith(listOf(song("first")), 0)
        repeat(3) { assertTrue(radio.fetchNextAutoplayTracks(seed).isEmpty()) }
        assertEquals(1, source.similarCalls)
        assertEquals(2, source.randomCalls)
        radio.fetchNextAutoplayTracks(snapshotWith(listOf(song("second")), 0))
        assertEquals(2, source.similarCalls)
    }

    @Test
    fun localFolderLibrary_fallsBackToRoomSameGenreThenRandomSongs() = runTest {
        val localSongs = persistentListOf(
            song("l1", genre = "Jazz", server = localServerId),
            song("l2", genre = "Jazz", server = localServerId),
            song("l3", genre = "Rock", server = localServerId),
        )
        val libraryRepo = StubLocalSongsLibraryRepository(localSongs)
        val radio = AutoplayRadioController(sourceRegistry = null, libraryRepository = libraryRepo)
        assertTrue(radio.supportsAutoplay(localServerId))

        val sameGenreResult = radio.fetchNextAutoplayTracks(
            snapshotWith(listOf(song("l1", genre = "Jazz", server = localServerId)), currentIndex = 0),
        )
        assertEquals(listOf("l2"), sameGenreResult.map { it.id })

        val otherGenreResult = radio.fetchNextAutoplayTracks(
            snapshotWith(listOf(song("l1", genre = "Jazz", server = localServerId), song("l2", genre = "Jazz", server = localServerId)), currentIndex = 1),
        )
        assertEquals(listOf("l3"), otherGenreResult.map { it.id })
    }

    @Test
    fun unsupportedPluginCapabilities_skipRemoteCallsAndReportUnsupported() = runTest {
        val basicId = ServerId.forPlugin("basic_source")
        val basicSource = FakeRadioSource(
            serverId = basicId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsSimilarSongs = false,
                supportsRandomSongs = false,
                supportsFullCatalogSync = false,
            ),
            similarHandler = { _, _ -> persistentListOf(song("should-not-run", server = basicId)) },
        )
        val radio = AutoplayRadioController(MapSourceRegistry(mapOf(basicId to basicSource)))
        assertFalse(radio.supportsAutoplay(basicId))
        val result = radio.fetchNextAutoplayTracks(snapshotWith(listOf(song("s1", server = basicId)), 0))
        assertTrue(result.isEmpty())
        assertEquals(0, basicSource.similarCalls)
        assertEquals(0, basicSource.randomCalls)
    }

    private class StubLocalSongsLibraryRepository(
        private val songs: ImmutableList<Song>,
    ) : LibraryRepository {
        override fun observeAllSongs(serverId: ServerId, sortOrder: LibrarySongSortOrder): Flow<ImmutableList<Song>> =
            flowOf(songs.filter { it.serverId == serverId }.toImmutableList())

        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> = emptyFlow()
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> = emptyFlow()
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> = Result.failure(UnsupportedOperationException())
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(persistentListOf())
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> = flowOf(null)
        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observeStarred(serverId: ServerId): Flow<StarredItems> = flowOf(StarredItems())
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> = emptyFlow()
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(serverId: ServerId, songs: List<Song>, albums: List<Album>, artists: List<Artist>, genres: List<Genre>, playlists: List<PlaylistWithSongs>) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }
}
