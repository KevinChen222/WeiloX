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
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression tests for the Room-contention album detail loading bug (`#116`) and lightweight
 * `libraryCounts` / `libraryGenres` / `pagedAllSongs` ViewModel slices (`#120`).
 */
class AlbumDetailRefreshContentionTest {

    private val onlineServer = ServerConfig(
        id = ServerId("srv-big"),
        name = "Big Navidrome",
        primaryUrl = "https://music.example.com",
        username = "listener",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        backgroundCatalogSyncEnabled = false,
        isActive = true,
    )

    private val sampleAlbum = Album(
        id = "alb-no-name",
        serverId = onlineServer.id,
        title = "No Name - Single",
        displayArtist = "NF",
        songCount = 1,
    )

    private val sampleTrack = Song(
        id = "trk-1",
        serverId = onlineServer.id,
        title = "No Name",
        albumId = sampleAlbum.id,
        albumTitle = sampleAlbum.title,
        displayArtist = "NF",
        trackNumber = 1,
        durationMs = 195_000L,
    )

    @Test
    fun `openAlbum marks loading synchronously before Room read and forced retry bypasses stalled Room read`(): Unit = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val roomReadEntered = CompletableDeferred<Unit>()
            val releaseRoomRead = CompletableDeferred<AlbumWithSongs?>()
            val networkRefreshCalls = AtomicInteger(0)

            val repo = ContentionTestLibraryRepository(
                onGetAlbumDetail = { _, _ ->
                    roomReadEntered.complete(Unit)
                    releaseRoomRead.await()
                },
                onRefreshAlbumDetail = { _, _ ->
                    networkRefreshCalls.incrementAndGet()
                    Result.success(
                        AlbumWithSongs(
                            album = sampleAlbum,
                            songs = persistentListOf(sampleTrack),
                        ),
                    )
                },
            )
            val vm = createViewModel(vmScope, repo)
            awaitSessionAttached(vm, onlineServer.id)

            // 1. Opening an uncached album while Room is stalled MUST synchronously seed isLoading=true
            //    so AlbumDetailRouteHost's Frame-0 snapshot NEVER flashes or stalls on "该专辑暂无曲目".
            vm.openAlbum(sampleAlbum)
            val routeFlow = vm.observeAlbumRouteState(onlineServer.id, sampleAlbum.id)
            val immediateState = routeFlow.value
            assertTrue("Expected synchronous isLoading=true before Room returns", immediateState.isLoading)
            assertNull(immediateState.errorMessage)
            withTimeout(2_000L) { roomReadEntered.await() }
            assertEquals(0, networkRefreshCalls.get())

            // 2. Tapping "重新拉取" (force=true) while the first attempt is wedged in Room MUST NOT
            //    block on Room or lane.mutex — it fires refreshAlbumDetail immediately and loads tracks!
            vm.refreshAlbumRoute(onlineServer.id, sampleAlbum.id)
            val loadedState = withTimeout(2_000L) {
                routeFlow.first { !it.isLoading && it.detail?.songs?.size == 1 }
            }
            assertEquals(1, networkRefreshCalls.get())
            assertEquals("trk-1", loadedState.detail?.songs?.single()?.id)
            assertNull(loadedState.errorMessage)

            // 3. Even when the old stalled Room read eventually unblocks with 0 tracks, it MUST NOT
            //    overwrite the fresh tracks loaded by the newer forced retry.
            releaseRoomRead.complete(AlbumWithSongs(album = sampleAlbum, songs = persistentListOf()))
            delay(100L)
            assertEquals(1, routeFlow.value.detail?.songs?.size)
            assertFalse(routeFlow.value.isLoading)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `libraryCounts uses lightweight COUNT observers without touching heavy observeArtists or observeStarred`(): Unit = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val heavyArtistsCalls = AtomicInteger(0)
            val heavyStarredCalls = AtomicInteger(0)
            val refreshAllSongsCalls = AtomicInteger(0)

            val repo = ContentionTestLibraryRepository(
                artistCount = 12_644,
                playlistCount = 18,
                albumCount = 72_974,
                songCount = 399_091,
                genreCount = 95,
                starredCount = 312,
                musicFolderCount = 2,
                onHeavyObserveArtists = { heavyArtistsCalls.incrementAndGet() },
                onHeavyObserveStarred = { heavyStarredCalls.incrementAndGet() },
                onRefreshAllSongs = {
                    refreshAllSongsCalls.incrementAndGet()
                    Result.success(399_091)
                },
            )
            val vm = createViewModel(vmScope, repo)
            awaitSessionAttached(vm, onlineServer.id)

            val counts = withTimeout(2_000L) {
                vm.libraryCounts.first { it.albumCount == 72_974 && it.songCount == 399_091 }
            }
            assertEquals(18, counts.playlistCount)
            assertEquals(12_644, counts.artistCount)
            assertEquals(72_974, counts.albumCount)
            assertEquals(399_091, counts.songCount)
            assertEquals(95, counts.genreCount)
            assertEquals(312, counts.starredCount)
            assertEquals(2, counts.musicFolderCount)

            assertEquals("libraryCounts must never collect heavy observeArtists", 0, heavyArtistsCalls.get())
            assertEquals("libraryCounts must never collect heavy observeStarred", 0, heavyStarredCalls.get())

            // refreshAllSongs(force=false) must skip full resync when Room already reports songCount > 0,
            // even though unbounded allSongs has no collector.
            vm.refreshAllSongs(force = false)
            delay(100L)
            assertEquals(0, refreshAllSongsCalls.get())
        } finally {
            vmScope.cancel()
        }
    }

    private suspend fun awaitSessionAttached(vm: LibraryBrowseViewModel, serverId: ServerId) {
        withTimeout(2_000L) {
            while (!vm.isSessionCurrentForTest(serverId)) {
                delay(10L)
            }
        }
    }

    private fun LibraryBrowseViewModel.isSessionCurrentForTest(serverId: ServerId): Boolean {
        val field = LibraryBrowseViewModel::class.java.getDeclaredField("sessionCoordinator")
        field.isAccessible = true
        val coordinator = field.get(this) as ServerSessionCoordinator
        return coordinator.isActiveServer(serverId)
    }

    private fun createViewModel(
        vmScope: CoroutineScope,
        repo: LibraryRepository,
    ): LibraryBrowseViewModel {
        val serverRepo = SingleServerRepository(onlineServer)
        val localBridge = NoOpLocalBridge()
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
            fullCatalogSyncStartupDelayMs = 0L,
        )
    }

    private class ContentionTestLibraryRepository(
        private val artistCount: Int = 0,
        private val playlistCount: Int = 0,
        private val albumCount: Int = 0,
        private val songCount: Int = 0,
        private val genreCount: Int = 0,
        private val starredCount: Int = 0,
        private val musicFolderCount: Int = 0,
        private val onGetAlbumDetail: suspend (ServerId, String) -> AlbumWithSongs? = { _, _ -> null },
        private val onRefreshAlbumDetail: suspend (ServerId, String) -> Result<AlbumWithSongs> = { _, _ ->
            Result.failure(UnsupportedOperationException())
        },
        private val onHeavyObserveArtists: () -> Unit = {},
        private val onHeavyObserveStarred: () -> Unit = {},
        private val onRefreshAllSongs: suspend () -> Result<Int> = { Result.success(0) },
    ) : LibraryRepository {
        override suspend fun getAlbumDetail(serverId: ServerId, albumId: String): AlbumWithSongs? =
            onGetAlbumDetail(serverId, albumId)

        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> =
            onRefreshAlbumDetail(serverId, albumId)

        override fun observeAlbumCount(serverId: ServerId, musicFolderId: String?): Flow<Int> = flowOf(albumCount)
        override fun observeSongCount(serverId: ServerId): Flow<Int> = flowOf(songCount)
        override fun observeArtistCount(serverId: ServerId): Flow<Int> = flowOf(artistCount)
        override fun observePlaylistCount(serverId: ServerId): Flow<Int> = flowOf(playlistCount)
        override fun observeGenreCount(serverId: ServerId): Flow<Int> = flowOf(genreCount)
        override fun observeStarredCount(serverId: ServerId): Flow<Int> = flowOf(starredCount)
        override fun observeMusicFolderCount(serverId: ServerId): Flow<Int> = flowOf(musicFolderCount)

        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> {
            onHeavyObserveArtists()
            return flowOf(persistentListOf())
        }

        override fun observeStarred(serverId: ServerId): Flow<StarredItems> {
            onHeavyObserveStarred()
            return flowOf(StarredItems())
        }

        override suspend fun refreshAllSongs(
            serverId: ServerId,
            musicFolderId: String?,
            maxSongs: Int,
            resetProgress: Boolean,
        ): Result<Int> = onRefreshAllSongs()

        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> = Result.failure(UnsupportedOperationException())
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(persistentListOf())
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> = flowOf(null)
        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> = flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(serverId: ServerId, songs: List<Song>, albums: List<Album>, artists: List<Artist>, genres: List<Genre>, playlists: List<PlaylistWithSongs>) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }

    private class SingleServerRepository(server: ServerConfig) : ServerRepository {
        override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(persistentListOf(server))
        override val activeServer: Flow<ServerConfig?> = MutableStateFlow(server)
        override suspend fun testAndSaveServer(draft: ServerDraft) = Result.failure<ServerConfig>(UnsupportedOperationException())
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?) = Result.failure<ServerConfig>(UnsupportedOperationException())
        override suspend fun setActiveServer(serverId: ServerId) = Unit
        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
    }

    private class NoOpOtherCacheRepository : OtherCacheRepository {
        override val clearGeneration: StateFlow<Long> = MutableStateFlow(0L).asStateFlow()
        override fun currentGeneration(): Long = 0L
        override suspend fun isFresh(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = false
        override suspend fun markValidated(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, completeness: CacheCompleteness, etag: String?, approxBytes: Long, expectedGeneration: Long?) = Unit
        override suspend fun markAttemptFailed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, retryAfterMs: Long) = Unit
        override suspend fun touchAccessed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = Unit
        override suspend fun invalidate(serverId: ServerId, kind: CacheResourceKind?, resourceId: String?) = Unit
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?) = DatabaseOtherCacheBytes()
        override suspend fun clearRemoteOtherCache(serverId: ServerId?): Long = 0L
        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation): Long = 0L
    }

    private class NoOpSubsonicApiClient : SubsonicApiClient {
        override suspend fun getOpenSubsonicExtensions(baseUrl: String, fallbackUrl: String?, allowInsecureHttp: Boolean, pinnedCertSha256: String?) = OpenSubsonicCapabilities()
        override suspend fun ping(server: ServerConfig, secret: String) = PingResult()
        override suspend fun ping(serverId: ServerId) = PingResult()
        override suspend fun getAlbumList2(serverId: ServerId, type: AlbumListType, size: Int, offset: Int, genre: String?, musicFolderId: String?, fromYear: Int?, toYear: Int?) = persistentListOf<Album>()
        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = error("unused")
        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?) = persistentListOf<Artist>()
        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
        override suspend fun getPlaylists(serverId: ServerId, username: String?) = persistentListOf<Playlist>()
        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
        override suspend fun getGenres(serverId: ServerId) = persistentListOf<Genre>()
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?) = StarredItems()
        override suspend fun getMusicFolders(serverId: ServerId) = persistentListOf<MusicFolder>()
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?) = IndexesResult()
        override suspend fun search3(serverId: ServerId, query: String, artistCount: Int, artistOffset: Int, albumCount: Int, albumOffset: Int, songCount: Int, songOffset: Int, musicFolderId: String?) = SearchResults()
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int) = persistentListOf<Song>()
        override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?) = persistentListOf<Song>()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }

    private class NoOpPlaybackPersistence : PlaybackPersistenceRepository {
        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = flowOf(persistentListOf())
        override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
    }

    private class NoOpLocalBridge : LocalFolderSessionBridge {
        override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> = flowOf(emptyList())
        override suspend fun scanFolder(server: ServerConfig, force: Boolean) = Result.success(LocalFolderScanSummary(0, 0, 0, changed = false))
        override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) = Unit
        override fun stopWatching() = Unit
        override fun clearServerCache(serverId: ServerId) = Unit
        override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
        override fun releaseSingleFolderPermission(folderUri: String) = Unit
    }

    private class NoOpPlaybackController : PlaybackController {
        override val playbackState: StateFlow<PlaybackUiState> = MutableStateFlow(PlaybackUiState()).asStateFlow()
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState()).asStateFlow()
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState()).asStateFlow()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) = Unit
        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) = Unit
        override fun playSingleSongOnly(song: Song) = Unit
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
