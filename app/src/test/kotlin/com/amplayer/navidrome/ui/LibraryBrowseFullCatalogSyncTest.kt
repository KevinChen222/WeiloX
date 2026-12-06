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
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class LibraryBrowseFullCatalogSyncTest {

    private val onlineServer = ServerConfig(
        id = ServerId("srv-online"),
        name = "Navidrome",
        primaryUrl = "https://music.example.com",
        username = "listener",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        musicFolderId = "folder-1",
        isActive = true,
    )

    private val localServer = ServerConfig(
        id = ServerId("local:folder"),
        name = "Local Music",
        primaryUrl = "content://local",
        username = "local",
        kind = ServerKind.LOCAL_FOLDER,
        isActive = false,
    )

    @Test
    fun `online session runs album sync then song sync sequentially, preserves sync on Other Cache clear, and rebuilds on explicit rebuildActiveServerCatalogIndex`(): Unit = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val albumSyncStarted = CompletableDeferred<Unit>()
            val releaseAlbumSync = CompletableDeferred<Unit>()
            val songSyncStarted = CompletableDeferred<Unit>()
            val songSyncCancelled = CompletableDeferred<Unit>()
            val holdSongSync = CompletableDeferred<Unit>()
            val rebuildCalled = CompletableDeferred<ServerId>()

            val order = CopyOnWriteArrayList<String>()
            val songCalls = CopyOnWriteArrayList<Triple<ServerId, Int, Boolean>>()
            val albumCalls = CopyOnWriteArrayList<Triple<ServerId, String?, Int>>()
            val albumCounts = MutableStateFlow<Map<Pair<ServerId, String?>, Int>>(
                mapOf(
                    (onlineServer.id to "folder-1") to 0,
                    (localServer.id to null) to 88,
                ),
            )

            val repo = SyncTrackingLibraryRepository(
                albumCounts = albumCounts,
                onRefreshAllSongs = { serverId, _, maxSongs, resetProgress ->
                    order += "songs"
                    songCalls += Triple(serverId, maxSongs, resetProgress)
                    songSyncStarted.complete(Unit)
                    try {
                        holdSongSync.await()
                    } catch (ce: CancellationException) {
                        songSyncCancelled.complete(Unit)
                        throw ce
                    }
                    Result.success(0)
                },
                onRefreshAllAlbums = { serverId, folder, maxAlbums ->
                    order += "albums"
                    albumCalls += Triple(serverId, folder, maxAlbums)
                    albumSyncStarted.complete(Unit)
                    releaseAlbumSync.await()
                    Result.success(412)
                },
                onRebuildCatalogIndex = { serverId ->
                    rebuildCalled.complete(serverId)
                    Result.success(Unit)
                },
            )
            val otherCache = FakeOtherCacheRepository()
            val serverRepo = MutableServerRepository(onlineServer, listOf(onlineServer, localServer))
            val vm = createViewModel(vmScope, serverRepo, repo, otherCache)

            val countCollector = vmScope.launch(start = CoroutineStart.UNDISPATCHED) {
                vm.realAlbumCount.collect {}
            }
            try {
                // 1. Online server activation runs albums FIRST, and songs waits until albums completes
                withTimeout(3_000L) { albumSyncStarted.await() }
                assertTrue("Songs must wait for album sync to finish first", !songSyncStarted.isCompleted)
                assertEquals(listOf(Triple(onlineServer.id, "folder-1", Int.MAX_VALUE)), albumCalls.toList())

                releaseAlbumSync.complete(Unit)
                withTimeout(3_000L) { songSyncStarted.await() }
                assertEquals(listOf("albums", "songs"), order.toList())
                assertEquals(listOf(Triple(onlineServer.id, Int.MAX_VALUE, false)), songCalls.toList())

                // 2. realAlbumCount updates reactively when album count changes
                assertEquals(0, vm.realAlbumCount.value)
                albumCounts.value = albumCounts.value + ((onlineServer.id to "folder-1") to 412)
                withTimeout(3_000L) { vm.realAlbumCount.first { it == 412 } }

                // 3. Routine "Clear Other Cache" MUST NOT cancel in-flight background catalog sync!
                otherCache.clearRemoteOtherCache(null)
                kotlinx.coroutines.delay(50L)
                assertFalse("Routine Other Cache clear must preserve running catalog sync", songSyncCancelled.isCompleted)

                // 4. Explicit rebuildActiveServerCatalogIndex cancels running sync and invokes repository rebuild
                vm.rebuildActiveServerCatalogIndex()
                withTimeout(3_000L) {
                    songSyncCancelled.await()
                    assertEquals(onlineServer.id, rebuildCalled.await())
                }

                // 5. Switching to local server updates realAlbumCount to local count without calling online full sync
                val songCallCountBeforeLocal = songCalls.size
                val albumCallCountBeforeLocal = albumCalls.size
                serverRepo.setActive(localServer)
                withTimeout(3_000L) { vm.realAlbumCount.first { it == 88 } }
                assertEquals(songCallCountBeforeLocal, songCalls.size)
                assertEquals(albumCallCountBeforeLocal, albumCalls.size)
            } finally {
                countCollector.cancel()
            }
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `backgroundCatalogSyncEnabled false skips auto sync, and toggling dynamically starts or cancels sync without resetting session`(): Unit = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val disabledServer = onlineServer.copy(backgroundCatalogSyncEnabled = false)
            val albumStarted = CompletableDeferred<Unit>()
            val albumCancelled = CompletableDeferred<Unit>()
            val holdAlbum = CompletableDeferred<Unit>()
            val albumCalls = CopyOnWriteArrayList<ServerId>()
            val songCalls = CopyOnWriteArrayList<ServerId>()

            val repo = SyncTrackingLibraryRepository(
                albumCounts = MutableStateFlow(emptyMap()),
                onRefreshAllSongs = { serverId, _, _, _ ->
                    songCalls += serverId
                    Result.success(0)
                },
                onRefreshAllAlbums = { serverId, _, _ ->
                    albumCalls += serverId
                    albumStarted.complete(Unit)
                    try {
                        holdAlbum.await()
                    } catch (ce: CancellationException) {
                        albumCancelled.complete(Unit)
                        throw ce
                    }
                    Result.success(0)
                },
            )
            val serverRepo = MutableServerRepository(disabledServer, listOf(disabledServer))
            val localBridge = NoOpLocalBridge()
            val playback = NoOpPlaybackController()
            val coordinator = ServerSessionCoordinator(
                disconnectAllConnections = serverRepo::disconnectAllConnections,
                stopLocalWatching = localBridge::stopWatching,
                currentPlaybackServerId = { null },
                stopAndClearPlaybackQueue = playback::stopAndClearQueue,
            )
            val vm = LibraryBrowseViewModel(
                serverRepository = serverRepo,
                subsonicApiClient = NoOpSubsonicApiClient(),
                libraryRepository = repo,
                playbackPersistenceRepository = NoOpPlaybackPersistence(),
                playbackController = playback,
                localFolderLibraryManager = localBridge,
                sessionCoordinator = coordinator,
                scopeOverride = vmScope,
                otherCacheRepository = FakeOtherCacheRepository(),
                fullCatalogSyncStartupDelayMs = 0L,
            )

            // Wait for session activation
            withTimeout(3_000L) {
                while (!coordinator.isActiveServer(disabledServer.id)) kotlinx.coroutines.delay(10L)
                vm.awaitActiveHomeRefresh()
            }
            kotlinx.coroutines.delay(50L)

            // 1. Disabled on startup -> zero background sync calls, realAlbumCount remains 0
            assertTrue("Background album sync must not start when disabled", albumCalls.isEmpty())
            assertTrue("Background song sync must not start when disabled", songCalls.isEmpty())
            assertEquals(0, vm.realAlbumCount.value)
            val epochBeforeToggle = coordinator.currentEpoch()

            // 2. Toggle false -> true: starts background sync immediately WITHOUT advancing session epoch!
            serverRepo.setActive(disabledServer.copy(backgroundCatalogSyncEnabled = true))
            withTimeout(3_000L) { albumStarted.await() }
            assertEquals(listOf(disabledServer.id), albumCalls.toList())
            assertEquals("Toggling background sync must not reset session epoch", epochBeforeToggle, coordinator.currentEpoch())

            // 3. Toggle true -> false: cancels in-flight sync immediately WITHOUT advancing session epoch!
            serverRepo.setActive(disabledServer.copy(backgroundCatalogSyncEnabled = false))
            withTimeout(3_000L) { albumCancelled.await() }
            assertEquals("Disabling background sync must not reset session epoch", epochBeforeToggle, coordinator.currentEpoch())
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `forced refreshAllSongs cancels background song sync without cancelling album sync and passes Int MAX_VALUE`(): Unit = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val bgSongStarted = CompletableDeferred<Unit>()
            val bgSongCancelled = CompletableDeferred<Unit>()
            val bgAlbumStarted = CompletableDeferred<Unit>()
            val forcedSongDone = CompletableDeferred<Unit>()
            var albumCancelled = false
            val holdAlbum = CompletableDeferred<Unit>()
            val recordedSongCalls = CopyOnWriteArrayList<Pair<Int, Boolean>>()

            val repo = SyncTrackingLibraryRepository(
                albumCounts = MutableStateFlow(emptyMap()),
                onRefreshAllSongs = { _, _, maxSongs, resetProgress ->
                    recordedSongCalls += maxSongs to resetProgress
                    if (!resetProgress) {
                        bgSongStarted.complete(Unit)
                        try {
                            CompletableDeferred<Unit>().await()
                        } catch (ce: CancellationException) {
                            bgSongCancelled.complete(Unit)
                            throw ce
                        }
                    } else {
                        forcedSongDone.complete(Unit)
                    }
                    Result.success(10)
                },
                onRefreshAllAlbums = { _, _, _ ->
                    bgAlbumStarted.complete(Unit)
                    try {
                        holdAlbum.await()
                    } catch (ce: CancellationException) {
                        albumCancelled = true
                        throw ce
                    }
                    Result.success(5)
                },
            )
            val serverRepo = MutableServerRepository(onlineServer, listOf(onlineServer))
            val vm = createViewModel(vmScope, serverRepo, repo, FakeOtherCacheRepository())

            // Album sync starts first while song sync is waiting on albumJob.join()
            withTimeout(3_000L) { bgAlbumStarted.await() }

            // Forced song refresh cancels background song sync without cancelling album sync!
            vm.refreshAllSongs(force = true)
            withTimeout(3_000L) { forcedSongDone.await() }

            assertTrue(recordedSongCalls.contains(Int.MAX_VALUE to true))
            assertTrue("Album sync must stay running during forced song refresh", !albumCancelled)
            holdAlbum.complete(Unit)
            // Background song sync was cancelled so it must not start after album sync finishes
            assertTrue(!bgSongStarted.isCompleted)
        } finally {
            vmScope.cancel()
        }
    }

    private fun createViewModel(
        vmScope: CoroutineScope,
        serverRepo: ServerRepository,
        libraryRepo: LibraryRepository,
        otherCache: OtherCacheRepository,
    ): LibraryBrowseViewModel {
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
            libraryRepository = libraryRepo,
            playbackPersistenceRepository = NoOpPlaybackPersistence(),
            playbackController = playback,
            localFolderLibraryManager = localBridge,
            sessionCoordinator = coordinator,
            scopeOverride = vmScope,
            otherCacheRepository = otherCache,
            fullCatalogSyncStartupDelayMs = 0L,
        )
    }

    private class SyncTrackingLibraryRepository(
        private val albumCounts: MutableStateFlow<Map<Pair<ServerId, String?>, Int>>,
        private val onRefreshAllSongs: suspend (ServerId, String?, Int, Boolean) -> Result<Int>,
        private val onRefreshAllAlbums: suspend (ServerId, String?, Int) -> Result<Int>,
        private val onRebuildCatalogIndex: suspend (ServerId) -> Result<Unit> = { Result.success(Unit) },
    ) : LibraryRepository {
        override suspend fun rebuildServerCatalogIndex(serverId: ServerId): Result<Unit> =
            onRebuildCatalogIndex(serverId)
        override fun observeAlbumCount(serverId: ServerId, musicFolderId: String?): Flow<Int> =
            albumCounts.map { it[serverId to musicFolderId] ?: 0 }

        override suspend fun refreshAllSongs(
            serverId: ServerId,
            musicFolderId: String?,
            maxSongs: Int,
            resetProgress: Boolean,
        ): Result<Int> = onRefreshAllSongs(serverId, musicFolderId, maxSongs, resetProgress)

        override suspend fun refreshAllAlbums(
            serverId: ServerId,
            musicFolderId: String?,
            maxAlbums: Int,
        ): Result<Int> = onRefreshAllAlbums(serverId, musicFolderId, maxAlbums)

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
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> = flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(serverId: ServerId, songs: List<Song>, albums: List<Album>, artists: List<Artist>, genres: List<Genre>, playlists: List<PlaylistWithSongs>) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }

    private class FakeOtherCacheRepository : OtherCacheRepository {
        private val _clearGeneration = MutableStateFlow(0L)
        override val clearGeneration: StateFlow<Long> = _clearGeneration.asStateFlow()
        override fun currentGeneration(): Long = _clearGeneration.value
        override suspend fun isFresh(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = false
        override suspend fun markValidated(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, completeness: CacheCompleteness, etag: String?, approxBytes: Long, expectedGeneration: Long?) = Unit
        override suspend fun markAttemptFailed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, retryAfterMs: Long) = Unit
        override suspend fun touchAccessed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = Unit
        override suspend fun invalidate(serverId: ServerId, kind: CacheResourceKind?, resourceId: String?) = Unit
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?) = DatabaseOtherCacheBytes()
        override suspend fun clearRemoteOtherCache(serverId: ServerId?): Long {
            _clearGeneration.value += 1L
            return 0L
        }
        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation): Long = 0L
    }

    private class MutableServerRepository(
        initial: ServerConfig,
        all: List<ServerConfig>,
    ) : ServerRepository {
        private val active = MutableStateFlow<ServerConfig?>(initial)
        override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(persistentListOf(*all.toTypedArray()))
        override val activeServer: Flow<ServerConfig?> = active
        fun setActive(server: ServerConfig?) { active.value = server }
        override suspend fun testAndSaveServer(draft: ServerDraft) = Result.failure<ServerConfig>(UnsupportedOperationException())
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?) = Result.failure<ServerConfig>(UnsupportedOperationException())
        override suspend fun setActiveServer(serverId: ServerId) = Unit
        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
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
