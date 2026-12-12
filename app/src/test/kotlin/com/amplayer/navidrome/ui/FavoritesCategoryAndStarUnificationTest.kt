package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FavoritesCategoryAndStarUnificationTest {

    private val onlineServer = ServerConfig(
        id = ServerId("srv-fav"),
        name = "Navidrome",
        primaryUrl = "https://music.example.com",
        username = "listener",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        isActive = true,
    )

    private val localServer = ServerConfig(
        id = ServerId("local:fav"),
        name = "Local",
        primaryUrl = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
        username = "local",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        kind = ServerKind.LOCAL_FOLDER,
        isActive = true,
    )

    @Test
    fun `LibraryCategoryKey STARRED uses unified Favorites label and FavoritesCategory covers Songs Albums Artists Podcasts`() {
        assertEquals("Favorites", LibraryCategoryKey.STARRED.label)
        assertEquals(com.amplayer.navidrome.R.string.library_category_starred, LibraryCategoryKey.STARRED.labelRes)
        assertFalse(LibraryCategoryKey.STARRED.label.contains("红心"))
        assertFalse(LibraryCategoryKey.STARRED.label.contains("挚爱"))

        assertEquals(
            listOf(
                FavoritesCategory.SONGS,
                FavoritesCategory.ALBUMS,
                FavoritesCategory.ARTISTS,
                FavoritesCategory.PODCASTS,
            ),
            FavoritesCategory.entries,
        )
        assertEquals(
            listOf("songs", "albums", "artists", "podcasts"),
            FavoritesCategory.entries.map { it.testTagSuffix },
        )
    }

    @Test
    fun `LibraryBrowseViewModel switches FavoritesCategory, exposes starred songs albums artists, and reconciles online starred`() = runBlocking {
        val starredFlow = MutableStateFlow(
            StarredItems(
                songs = persistentListOf(
                    Song(id = "s-1", serverId = onlineServer.id, title = "Track 1", displayArtist = "Artist 1", isStarred = true),
                ),
                albums = persistentListOf(
                    Album(id = "al-1", serverId = onlineServer.id, title = "Album 1", displayArtist = "Artist 1", isStarred = true),
                ),
                artists = persistentListOf(
                    Artist(id = "ar-1", serverId = onlineServer.id, name = "Artist 1", albumCount = 4, isStarred = true),
                ),
            ),
        )
        val repo = FakeFavoritesLibraryRepository(starredFlow)
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (vm, coordinator) = createViewModel(vmScope, onlineServer, repo)
            withTimeout(3_000L) {
                while (!coordinator.isActiveServer(onlineServer.id)) {
                    delay(10L)
                }
            }

            assertEquals(FavoritesCategory.SONGS, vm.selectedFavoritesCategory.value)
            vm.selectFavoritesCategory(FavoritesCategory.ALBUMS)
            assertEquals(FavoritesCategory.ALBUMS, vm.selectedFavoritesCategory.value)
            vm.selectFavoritesCategory(FavoritesCategory.ARTISTS)
            assertEquals(FavoritesCategory.ARTISTS, vm.selectedFavoritesCategory.value)
            vm.selectFavoritesCategory(FavoritesCategory.SONGS)
            assertEquals(FavoritesCategory.SONGS, vm.selectedFavoritesCategory.value)

            val observed = vm.starredItems.first { it.songs.isNotEmpty() }
            assertEquals(listOf("s-1"), observed.songs.map { it.id })
            assertEquals(listOf("al-1"), observed.albums.map { it.id })
            assertEquals(listOf("ar-1"), observed.artists.map { it.id })

            val beforeCalls = repo.reconcileStarredCalls.get()
            vm.ensureStarredFresh(force = false)
            withTimeout(2_000L) {
                while (repo.reconcileStarredCalls.get() <= beforeCalls) {
                    delay(10L)
                }
            }
            assertEquals(beforeCalls + 1, repo.reconcileStarredCalls.get())
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `ensureStarredFresh skips network reconciliation for local folder servers`() = runBlocking {
        val repo = FakeFavoritesLibraryRepository(MutableStateFlow(StarredItems()))
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (vm, coordinator) = createViewModel(vmScope, localServer, repo)
            withTimeout(3_000L) {
                while (!coordinator.isActiveServer(localServer.id)) {
                    delay(10L)
                }
            }
            val beforeCalls = repo.reconcileStarredCalls.get()
            vm.ensureStarredFresh(force = true)
            delay(50L)
            assertEquals(beforeCalls, repo.reconcileStarredCalls.get())
        } finally {
            vmScope.cancel()
        }
    }

    private fun createViewModel(
        vmScope: CoroutineScope,
        server: ServerConfig,
        repo: LibraryRepository,
    ): Pair<LibraryBrowseViewModel, ServerSessionCoordinator> {
        val serverRepo = object : ServerRepository {
            override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(persistentListOf(server))
            override val activeServer: Flow<ServerConfig?> = MutableStateFlow(server)
            override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
            override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
            override suspend fun setActiveServer(serverId: ServerId) = Unit
            override suspend fun deleteServer(serverId: ServerId) = Unit
            override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
            override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        }
        val localBridge = object : LocalFolderSessionBridge {
            override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> = flowOf(emptyList())
            override suspend fun scanFolder(server: ServerConfig, force: Boolean): Result<LocalFolderScanSummary> =
                Result.success(LocalFolderScanSummary(0, 0, 0, changed = false))
            override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) = Unit
            override fun stopWatching() = Unit
            override fun clearServerCache(serverId: ServerId) = Unit
            override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
            override fun releaseSingleFolderPermission(folderUri: String) = Unit
        }
        val playback = NoOpPlaybackController()
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = serverRepo::disconnectAllConnections,
            stopLocalWatching = localBridge::stopWatching,
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = playback::stopAndClearQueue,
        )
        return LibraryBrowseViewModel(
            serverRepository = serverRepo,
            subsonicApiClient = NoOpSubsonicApiClient(),
            libraryRepository = repo,
            playbackPersistenceRepository = NoOpPlaybackPersistence(),
            playbackController = playback,
            localFolderLibraryManager = localBridge,
            sessionCoordinator = coordinator,
            scopeOverride = vmScope,
            otherCacheRepository = NoOpOtherCacheRepository(),
        ) to coordinator
    }

    private class FakeFavoritesLibraryRepository(
        private val starredFlow: MutableStateFlow<StarredItems>,
    ) : LibraryRepository {
        val reconcileStarredCalls = AtomicInteger(0)

        override fun observeStarred(serverId: ServerId): Flow<StarredItems> = starredFlow
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override suspend fun reconcileStarred(serverId: ServerId, musicFolderId: String?, afterQueueDrain: Boolean): Result<Unit> {
            reconcileStarredCalls.incrementAndGet()
            return Result.success(Unit)
        }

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
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> =
            flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(serverId: ServerId, songs: List<Song>, albums: List<Album>, artists: List<Artist>, genres: List<Genre>, playlists: List<PlaylistWithSongs>) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }

    private class NoOpSubsonicApiClient : SubsonicApiClient {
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
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?) = StarredItems()
        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?) = IndexesResult()
        override suspend fun search3(serverId: ServerId, query: String, artistCount: Int, artistOffset: Int, albumCount: Int, albumOffset: Int, songCount: Int, songOffset: Int, musicFolderId: String?) = SearchResults()
        override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?): ImmutableList<Song> = persistentListOf()
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }

    private class NoOpOtherCacheRepository : OtherCacheRepository {
        private val _clearGeneration = MutableStateFlow(0L)
        override val clearGeneration: StateFlow<Long> = _clearGeneration.asStateFlow()
        override fun currentGeneration(): Long = _clearGeneration.value
        override suspend fun isFresh(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = false
        override suspend fun markValidated(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, completeness: CacheCompleteness, etag: String?, approxBytes: Long, expectedGeneration: Long?) = Unit
        override suspend fun markAttemptFailed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, retryAfterMs: Long) = Unit
        override suspend fun touchAccessed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = Unit
        override suspend fun invalidate(serverId: ServerId, kind: CacheResourceKind?, resourceId: String?) = Unit
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?) = DatabaseOtherCacheBytes()
        override suspend fun clearRemoteOtherCache(serverId: ServerId?) = 0L
        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation) = 0L
    }

    private class NoOpPlaybackPersistence : PlaybackPersistenceRepository {
        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = flowOf(persistentListOf())
        override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
    }

    private class NoOpPlaybackController : PlaybackController {
        override val playbackState: StateFlow<PlaybackUiState> = MutableStateFlow(PlaybackUiState())
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) = Unit
        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) = Unit
        override fun playNext(song: Song) = Unit
        override fun playNext(songs: List<Song>) = Unit
        override fun playLater(song: Song) = Unit
        override fun playLater(songs: List<Song>) = Unit
        override fun removeQueueItem(queueItemId: String) = Unit
        override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
        override fun skipToQueueIndex(index: Int) = Unit
        override fun togglePlayPause() = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun stopAndClearQueue() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun skipToNext() = Unit
        override fun skipToPrevious() = Unit
        override fun toggleShuffle() = Unit
        override fun cycleRepeatMode() = Unit
        override fun toggleAutoplay() = Unit
        override fun toggleFavoriteCurrent() = Unit
        override fun toggleFavorite(song: Song) = Unit
        override fun toggleFavoriteAlbum(album: Album) = Unit
        override fun toggleFavoriteArtist(artist: Artist) = Unit
        override fun clearError() = Unit
        override fun startSleepTimer(minutes: Int) = Unit
        override fun startSleepTimerEndOfTrack() = Unit
        override fun cancelSleepTimer() = Unit
        override fun setPlaybackSpeed(speed: Float) = Unit
        override fun setLockPitch(lockPitch: Boolean) = Unit
        override fun setEqEnabled(enabled: Boolean) = Unit
        override fun selectEqPreset(preset: EqPreset) = Unit
        override fun setEqBandLevel(bandIndex: Int, levelMb: Int) = Unit
        override fun createSystemEqualizerIntent(): Intent = Intent()
        override fun setOfflineMode(enabled: Boolean) = Unit
        override fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> = flowOf(persistentListOf())
        override fun observeDownloadedSongIds(serverId: ServerId): Flow<Set<String>> = flowOf(emptySet())
        override fun downloadSong(song: Song, quality: OfflineDownloadQuality?) = Unit
        override fun downloadAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun downloadPlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun pauseDownload(serverId: ServerId, songId: String) = Unit
        override fun resumeDownload(serverId: ServerId, songId: String) = Unit
        override fun retryDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteAllDownloads(serverId: ServerId) = Unit
        override fun getStreamCacheUsedBytes(): Long = 0L
        override fun getOfflineDownloadsUsedBytes(): Long = 0L
        override fun clearStreamCache() = Unit
        override fun updateStreamCacheQuotaMb(limitMb: Int) = Unit
        override fun triggerOfflineSync() = Unit
        override fun setStatusBarLyricsEnabled(enabled: Boolean) = Unit
        override fun updateLiveLyricLine(text: String?) = Unit
    }
}
