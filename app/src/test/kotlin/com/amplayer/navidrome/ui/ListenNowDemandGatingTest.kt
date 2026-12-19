package com.amplayer.navidrome.ui

import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.ui.browse.resolveNewlyEnabledHomeSections
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenNowDemandGatingTest {

    private val serverId = ServerId("srv-demand")

    private fun album(id: String) = Album(
        id = id,
        serverId = serverId,
        title = "Album $id",
        displayArtist = "Artist",
        coverArtId = "cov-$id",
    )

    private fun song(id: String) = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        displayArtist = "Artist",
        coverArtId = "cov-s-$id",
    )

    private fun artist(id: String, coverArtId: String? = "ar-$id") = Artist(
        id = id,
        serverId = serverId,
        name = "Artist $id",
        coverArtId = coverArtId,
    )

    @Test
    fun `refreshMetadataAndListenNow strictly fetches only enabled sections`() = runTest {
        val repo = RecordingLibraryRepository(
            randomArtistsResult = persistentListOf(artist("ra1")),
            randomSongsResult = persistentListOf(song("local-rs1")),
            starredArtistsResult = persistentListOf(artist("star-ar1")),
        )
        val api = RecordingSubsonicApiClient(
            randomSongsResult = persistentListOf(song("net-rs1")),
        )
        val session = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        val epoch = session.activateServerSession(serverId, isLocalFolder = false, onSameServerRefreshReset = {})
        val loader = ListenNowLoader(
            libraryRepository = repo,
            subsonicApiClient = api,
            sessionCoordinator = session,
        )

        var state = ListenNowSectionsState()
        loader.refreshMetadataAndListenNow(
            serverId = serverId,
            musicFolderId = null,
            epoch = epoch,
            force = false,
            enabledSections = setOf(HomeSectionKey.NEWEST, HomeSectionKey.RANDOM_ARTISTS),
            isOfflineMode = false,
            currentSections = { state },
            updateSections = { transform -> state = transform(state) },
            onRefreshingChanged = {},
        )

        // Only NEWEST was queried among album lists
        assertEquals(listOf(AlbumListType.NEWEST), repo.requestedCachedAlbumTypes)
        assertEquals(listOf(AlbumListType.NEWEST), repo.requestedStaleAlbumTypes)
        // RANDOM_ARTISTS queried Room (0 extra network); RANDOM_SONGS and ARTIST_RADIO were NOT queried
        assertEquals(1, repo.randomArtistsCalls)
        assertEquals(0, repo.randomSongsCalls)
        assertEquals(0, api.getRandomSongsCalls)
        assertEquals(0, repo.starredArtistsCalls)
        assertEquals(listOf("ra1"), state.randomArtists.map { it.id })
        assertTrue(state.randomSongs.isEmpty())
        assertTrue(state.artistRadioSeeds.isEmpty())
    }

    @Test
    fun `cold-start persisted non-default enabled sections trigger incremental load after initial default load`() = runTest {
        val persistedEnabled = HomeSectionKey.DefaultEnabled + setOf(
            HomeSectionKey.RANDOM_SONGS,
            HomeSectionKey.RANDOM_ARTISTS,
            HomeSectionKey.ARTIST_RADIO,
        )
        // Cold start (prev == null) must diff against DefaultEnabled, not skip incremental load
        assertEquals(
            setOf(HomeSectionKey.RANDOM_SONGS, HomeSectionKey.RANDOM_ARTISTS, HomeSectionKey.ARTIST_RADIO),
            resolveNewlyEnabledHomeSections(previousEnabled = null, nextEnabled = persistedEnabled),
        )
        // Default-only cold start must not trigger a redundant incremental load
        assertTrue(
            resolveNewlyEnabledHomeSections(
                previousEnabled = null,
                nextEnabled = HomeSectionKey.DefaultEnabled,
            ).isEmpty(),
        )
        // Subsequent toggle OFF does not trigger load; toggle ON triggers only the new key
        assertTrue(
            resolveNewlyEnabledHomeSections(
                previousEnabled = persistedEnabled,
                nextEnabled = HomeSectionKey.DefaultEnabled,
            ).isEmpty(),
        )
        assertEquals(
            setOf(HomeSectionKey.RANDOM_SONGS),
            resolveNewlyEnabledHomeSections(
                previousEnabled = HomeSectionKey.DefaultEnabled,
                nextEnabled = HomeSectionKey.DefaultEnabled + HomeSectionKey.RANDOM_SONGS,
            ),
        )

        val repo = RecordingLibraryRepository(
            randomArtistsResult = persistentListOf(artist("ra-cold")),
            randomSongsResult = persistentListOf(song("rs-cold")),
            starredArtistsResult = persistentListOf(artist("star-cold")),
        )
        val api = RecordingSubsonicApiClient()
        val session = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        val localServerId = ServerId("local:cold-test")
        val epoch = session.activateServerSession(localServerId, isLocalFolder = true, onSameServerRefreshReset = {})
        val loader = ListenNowLoader(
            libraryRepository = repo,
            subsonicApiClient = api,
            sessionCoordinator = session,
        )

        var state = ListenNowSectionsState()
        // 1. Simulate initial cold-start load occurring before DataStore emits persisted prefs
        loader.loadLocalSections(
            serverId = localServerId,
            epoch = epoch,
            enabledSections = HomeSectionKey.DefaultEnabled,
            updateSections = { transform -> state = transform(state) },
        )
        assertTrue(state.randomSongs.isEmpty())
        assertTrue(state.randomArtists.isEmpty())
        assertTrue(state.artistRadioSeeds.isEmpty())

        // 2. DataStore first emission arrives with extra persisted sections -> incremental load runs
        val newlyEnabled = resolveNewlyEnabledHomeSections(previousEnabled = null, nextEnabled = persistedEnabled)
        assertTrue(newlyEnabled.isNotEmpty())
        loader.loadMissingEnabledSections(
            serverId = localServerId,
            musicFolderId = null,
            isLocalFolder = true,
            isOfflineMode = false,
            epoch = epoch,
            enabledSections = persistedEnabled,
            currentSections = { state },
            updateSections = { transform -> state = transform(state) },
        )
        assertEquals(listOf("rs-cold"), state.randomSongs.map { it.id })
        assertEquals(listOf("ra-cold"), state.randomArtists.map { it.id })
        assertEquals(listOf("star-cold", "ra-cold"), state.artistRadioSeeds.map { it.id })
    }

    @Test
    fun `loadMissingEnabledSections fetches RANDOM_SONGS online and falls back to Room when offline`() = runTest {
        val repo = RecordingLibraryRepository(
            randomSongsResult = persistentListOf(song("room-s1")),
            randomArtistsResult = persistentListOf(artist("a-no-cover", coverArtId = null), artist("a-cover", coverArtId = "cov-a")),
            starredArtistsResult = persistentListOf(artist("star-1", coverArtId = "cov-star")),
        )
        val api = RecordingSubsonicApiClient(
            randomSongsResult = persistentListOf(song("remote-s1")),
        )
        val session = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        val epoch = session.activateServerSession(serverId, isLocalFolder = false, onSameServerRefreshReset = {})
        val loader = ListenNowLoader(
            libraryRepository = repo,
            subsonicApiClient = api,
            sessionCoordinator = session,
        )

        var state = ListenNowSectionsState()
        loader.loadMissingEnabledSections(
            serverId = serverId,
            musicFolderId = null,
            isLocalFolder = false,
            isOfflineMode = false,
            epoch = epoch,
            enabledSections = setOf(HomeSectionKey.RANDOM_SONGS, HomeSectionKey.ARTIST_RADIO),
            currentSections = { state },
            updateSections = { transform -> state = transform(state) },
        )

        assertEquals(1, api.getRandomSongsCalls)
        assertEquals(listOf("remote-s1"), state.randomSongs.map { it.id })
        // Starred with cover first, then random with cover, then without cover
        assertEquals(listOf("star-1", "a-cover", "a-no-cover"), state.artistRadioSeeds.map { it.id })

        // Offline mode skips network and uses Room random songs
        var offlineState = ListenNowSectionsState()
        loader.loadMissingEnabledSections(
            serverId = serverId,
            musicFolderId = null,
            isLocalFolder = false,
            isOfflineMode = true,
            epoch = epoch,
            enabledSections = setOf(HomeSectionKey.RANDOM_SONGS),
            currentSections = { offlineState },
            updateSections = { transform -> offlineState = transform(offlineState) },
        )
        assertEquals(1, api.getRandomSongsCalls)
        assertEquals(1, repo.randomSongsCalls)
        assertEquals(listOf("room-s1"), offlineState.randomSongs.map { it.id })
    }

    @Test
    fun `buildArtistRadioSeeds deduplicates artists and prefers non-blank coverArtId`() {
        val starred = listOf(
            artist("a1", coverArtId = null),
            artist("a2", coverArtId = "cov-2"),
        )
        val random = listOf(
            artist("a2", coverArtId = "cov-2"),
            artist("a3", coverArtId = "cov-3"),
            artist("a4", coverArtId = ""),
        )
        val seeds = ListenNowLoader.buildArtistRadioSeeds(starred, random, limit = 12)
        assertEquals(listOf("a2", "a3", "a1", "a4"), seeds.map { it.id })
    }

    private inner class RecordingLibraryRepository(
        private val randomArtistsResult: ImmutableList<Artist> = persistentListOf(),
        private val randomSongsResult: ImmutableList<Song> = persistentListOf(),
        private val starredArtistsResult: ImmutableList<Artist> = persistentListOf(),
    ) : LibraryRepository {
        val requestedCachedAlbumTypes = mutableListOf<AlbumListType>()
        val requestedStaleAlbumTypes = mutableListOf<AlbumListType>()
        var randomArtistsCalls = 0
        var randomSongsCalls = 0
        var starredArtistsCalls = 0

        override suspend fun loadCachedHomeAlbums(
            serverId: ServerId,
            type: AlbumListType,
            musicFolderId: String?,
            limit: Int,
        ): ImmutableList<Album> {
            requestedCachedAlbumTypes += type
            return persistentListOf(album("cached-${type.name}"))
        }

        override suspend fun loadHomeAlbumsIfStale(
            serverId: ServerId,
            type: AlbumListType,
            musicFolderId: String?,
            limit: Int,
            force: Boolean,
        ): Result<ImmutableList<Album>> {
            requestedStaleAlbumTypes += type
            return Result.success(persistentListOf(album("fresh-${type.name}")))
        }

        override suspend fun getRandomArtists(serverId: ServerId, limit: Int): ImmutableList<Artist> {
            randomArtistsCalls += 1
            return randomArtistsResult.take(limit).toImmutableList()
        }

        override suspend fun getRandomSongs(serverId: ServerId, limit: Int): ImmutableList<Song> {
            randomSongsCalls += 1
            return randomSongsResult.take(limit).toImmutableList()
        }

        override fun observeStarredArtists(serverId: ServerId): Flow<ImmutableList<Artist>> {
            starredArtistsCalls += 1
            return flowOf(starredArtistsResult)
        }

        override suspend fun refreshDirectoryIfStale(
            serverId: ServerId,
            section: LibraryDirectorySection,
            musicFolderId: String?,
        ): Result<Unit> = Result.success(Unit)

        override suspend fun reconcileStarred(
            serverId: ServerId,
            musicFolderId: String?,
            afterQueueDrain: Boolean,
        ): Result<Unit> = Result.success(Unit)

        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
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
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> = flowOf(SearchUiResult(query = ""))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(serverId: ServerId, songs: List<Song>, albums: List<Album>, artists: List<Artist>, genres: List<Genre>, playlists: List<PlaylistWithSongs>) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }

    private class RecordingSubsonicApiClient(
        private val randomSongsResult: ImmutableList<Song> = persistentListOf(),
    ) : SubsonicApiClient {
        var getRandomSongsCalls = 0

        override suspend fun getRandomSongs(
            serverId: ServerId,
            size: Int,
            genre: String?,
            musicFolderId: String?,
        ): ImmutableList<Song> {
            getRandomSongsCalls += 1
            return randomSongsResult.take(size).toImmutableList()
        }

        override suspend fun getOpenSubsonicExtensions(baseUrl: String, fallbackUrl: String?, allowInsecureHttp: Boolean, pinnedCertSha256: String?) = OpenSubsonicCapabilities()
        override suspend fun ping(server: ServerConfig, secret: String) = PingResult()
        override suspend fun ping(serverId: ServerId) = PingResult()
        override suspend fun getAlbumList2(serverId: ServerId, type: AlbumListType, size: Int, offset: Int, genre: String?, musicFolderId: String?, fromYear: Int?, toYear: Int?): ImmutableList<Album> = persistentListOf()
        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = error("unused")
        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> = persistentListOf()
        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
        override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> = persistentListOf()
        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
        override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = persistentListOf()
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?): StarredItems = StarredItems()
        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?) = IndexesResult()
        override suspend fun search3(serverId: ServerId, query: String, artistCount: Int, artistOffset: Int, albumCount: Int, albumOffset: Int, songCount: Int, songOffset: Int, musicFolderId: String?) = SearchResults()
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }
}
