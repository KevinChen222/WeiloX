package com.amplayer.navidrome.ui.browse

import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.SearchResults
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.ui.LibraryCountsState
import com.amplayer.navidrome.ui.LibraryOverviewState
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot
import com.amplayer.navidrome.ui.library.resolveLibraryCategoryCountLabelMatrix
import com.amplayer.navidrome.ui.library.resolveLibraryDisplayedCategoriesMatrix
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.settings.PerSourceStorageUiState
import com.amplayer.navidrome.ui.settings.SettingsStorageClearFeedbackSnapshot
import com.amplayer.navidrome.ui.settings.resolveSettingsStorageDisplayState
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogCapabilityGatingTest {

    private val localServer = ServerConfig(
        id = ServerId("${ServerId.LOCAL_PREFIX}music"),
        name = "Local Music",
        primaryUrl = "content://local",
        username = "local",
        kind = ServerKind.LOCAL_FOLDER,
    )
    private val subsonicServer = ServerConfig(
        id = ServerId("srv-subsonic"),
        name = "Legacy Subsonic",
        primaryUrl = "https://subsonic.example.com",
        username = "listener",
        kind = ServerKind.SUBSONIC,
    )
    private val navidromePluginId = ServerId.forPluginInstance("weilox.navidrome", "home")
    private val navidromePluginServer = ServerConfig(
        id = navidromePluginId,
        name = "Navidrome Plugin",
        primaryUrl = "",
        kind = ServerKind.PLUGIN,
        isActive = true,
    )
    private val streamingPluginId = ServerId.forPlugin("cloud_stream")
    private val streamingPluginServer = ServerConfig(
        id = streamingPluginId,
        name = "Cloud Stream",
        primaryUrl = "",
        kind = ServerKind.PLUGIN,
        isActive = true,
    )

    private val navidromeCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
        supportsFullCatalogSync = true,
        supportsDownload = true,
        supportsMusicFolders = true,
        supportsGenres = true,
        supportsUserPlaylists = true,
        supportsUserLikedSongs = true,
    )
    private val streamingOnlyCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
        supportsFullCatalogSync = false,
        supportsDownload = false,
        supportsUserPlaylists = true,
        supportsUserLikedSongs = true,
    )

    @Test
    fun `capability gate helpers distinguish local, subsonic, full-sync plugin, and streaming-only plugin`() {
        val registry = MultiPluginSourceRegistry(
            listOf(
                FakePluginMusicSource(navidromePluginId, navidromeCaps),
                FakePluginMusicSource(streamingPluginId, streamingOnlyCaps),
            ),
        )

        assertTrue(localServer.usesRoomCatalogMirror(registry))
        assertFalse(localServer.supportsRemoteFullCatalogSync(registry))
        assertFalse(localServer.supportsOfflineDownload(registry))

        assertTrue(subsonicServer.usesRoomCatalogMirror(registry))
        assertTrue(subsonicServer.supportsRemoteFullCatalogSync(registry))
        assertTrue(subsonicServer.supportsOfflineDownload(registry))

        assertTrue(navidromePluginServer.usesRoomCatalogMirror(registry))
        assertTrue(navidromePluginServer.supportsRemoteFullCatalogSync(registry))
        assertTrue(navidromePluginServer.supportsOfflineDownload(registry))

        assertFalse(streamingPluginServer.usesRoomCatalogMirror(registry))
        assertFalse(streamingPluginServer.supportsRemoteFullCatalogSync(registry))
        assertFalse(streamingPluginServer.supportsOfflineDownload(registry))
    }

    @Test
    fun `CatalogBrowseFlows observes Room for full-sync plugin and stays strictly empty for streaming-only plugin`() =
        runTest(StandardTestDispatcher()) {
            val registry = MultiPluginSourceRegistry(
                listOf(
                    FakePluginMusicSource(navidromePluginId, navidromeCaps),
                    FakePluginMusicSource(streamingPluginId, streamingOnlyCaps),
                ),
            )
            val observedServers = CopyOnWriteArrayList<ServerId>()
            val libraryRepo = RecordingLibraryRepository(
                albumCountByServer = mapOf(
                    navidromePluginId to 128,
                    streamingPluginId to 999,
                ),
                onObserveAlbumCount = { observedServers += it },
            )
            val activeServer = MutableStateFlow<ServerConfig?>(streamingPluginServer)
            val pluginState = MutableStateFlow(
                PluginLibraryState(serverId = streamingPluginId, capabilities = streamingOnlyCaps),
            )

            val flows = CatalogBrowseFlows(
                scope = backgroundScope,
                activeServer = activeServer,
                playbackState = MutableStateFlow(PlaybackUiState()),
                pluginLibraryState = pluginState,
                selectedAlbumSortOrder = MutableStateFlow(LibraryAlbumSortOrder.RECENTLY_ADDED),
                selectedSongSortOrder = MutableStateFlow(LibrarySongSortOrder.TITLE_ASC),
                selectedGenre = MutableStateFlow(null),
                libraryRepository = libraryRepo,
                playbackPersistenceRepository = NoOpPlaybackPersistenceRepo(),
                sourceRegistry = registry,
            )
            advanceUntilIdle()

            // Streaming plugin (supportsFullCatalogSync == false): 0 Room album observations, count == 0.
            assertFalse(flows.activeSupportsFullCatalogSync.value)
            assertEquals(0, flows.realAlbumCount.first())
            assertTrue("Streaming-only plugin must never observe Room album count", streamingPluginId !in observedServers)

            // Switch to full-catalog sync plugin: Room flows activate and emit exact Room album count.
            activeServer.value = navidromePluginServer
            pluginState.value = PluginLibraryState(serverId = navidromePluginId, capabilities = navidromeCaps)
            advanceUntilIdle()

            assertTrue(
                "Expected activeSupportsFullCatalogSync=true for ${activeServer.value?.id}, regCaps=${registry.capabilitiesFor(navidromePluginId)?.supportsFullCatalogSync}, sources=${registry.sources.value.map { it.serverId to it.capabilities.supportsFullCatalogSync }}",
                flows.activeSupportsFullCatalogSync.first { it },
            )
            assertEquals(128, flows.realAlbumCount.first { it == 128 })
            assertTrue(navidromePluginId in observedServers)
        }

    @Test
    fun `syncRemoteCatalogDirectoryMetadata syncs all directory scopes and honors cancellation guard`() = runTest {
        val called = CopyOnWriteArrayList<String>()
        val repo = RecordingLibraryRepository(
            onRefreshMusicFolders = { called += "folders" },
            onRefreshGenres = { called += "genres" },
            onRefreshPlaylists = { called += "playlists" },
            onReconcileStarred = { called += "starred" },
            onRefreshArtists = { called += "artists" },
        )

        syncRemoteCatalogDirectoryMetadata(
            libraryRepository = repo,
            serverId = navidromePluginId,
            musicFolderId = "1",
            force = true,
            isCurrent = { true },
        )
        assertEquals(listOf("folders", "genres", "playlists", "starred", "artists"), called.toList())

        called.clear()
        syncRemoteCatalogDirectoryMetadata(
            libraryRepository = repo,
            serverId = navidromePluginId,
            musicFolderId = "1",
            force = true,
            isCurrent = { false },
        )
        assertTrue("Stale epoch must abort directory metadata sync with 0 Room writes", called.isEmpty())
    }

    @Test
    fun `LibraryCategoryMatrix and SettingsStorageDisplayState respect supportsFullCatalogSync`() {
        val counts = LibraryCountsState(
            playlistCount = 7,
            artistCount = 42,
            albumCount = 80,
            songCount = 650,
            genreCount = 12,
            starredCount = 19,
            musicFolderCount = 2,
        )
        val navPluginState = PluginLibraryState(
            serverId = navidromePluginId,
            capabilities = navidromeCaps,
            isLoggedIn = true,
        )
        val streamPluginState = PluginLibraryState(
            serverId = streamingPluginId,
            capabilities = streamingOnlyCaps,
            isLoggedIn = true,
        )

        // Full-sync plugin reads Room counts for albums, songs, genres, music folders.
        assertEquals(
            "80",
            resolveLibraryCategoryCountLabelMatrix(
                category = LibraryCategoryKey.ALBUMS,
                counts = counts,
                overview = LibraryOverviewState(),
                realAlbumCount = 80,
                downloadedCount = 0,
                activeServer = navidromePluginServer,
                pluginLibrary = navPluginState,
            ),
        )
        assertEquals(
            "12",
            resolveLibraryCategoryCountLabelMatrix(
                category = LibraryCategoryKey.GENRES,
                counts = counts,
                overview = LibraryOverviewState(),
                realAlbumCount = 80,
                downloadedCount = 0,
                activeServer = navidromePluginServer,
                pluginLibrary = navPluginState,
            ),
        )
        // Streaming-only plugin ignores Room counts for genres / albums.
        assertEquals(
            "",
            resolveLibraryCategoryCountLabelMatrix(
                category = LibraryCategoryKey.GENRES,
                counts = counts,
                overview = LibraryOverviewState(),
                realAlbumCount = 80,
                downloadedCount = 0,
                activeServer = streamingPluginServer,
                pluginLibrary = streamPluginState,
            ),
        )

        val navDisplayed = resolveLibraryDisplayedCategoriesMatrix(
            normalizedOrder = LibraryCategoryKey.entries,
            workingOrder = LibraryCategoryKey.entries,
            pendingCommittedOrder = null,
            hiddenCategories = emptySet(),
            editMode = false,
            showDownloads = true,
            isPluginSource = true,
            pluginCapabilities = navidromeCaps,
        )
        assertTrue(LibraryCategoryKey.GENRES in navDisplayed)
        assertTrue(LibraryCategoryKey.MUSIC_FOLDERS in navDisplayed)

        val streamDisplayed = resolveLibraryDisplayedCategoriesMatrix(
            normalizedOrder = LibraryCategoryKey.entries,
            workingOrder = LibraryCategoryKey.entries,
            pendingCommittedOrder = null,
            hiddenCategories = emptySet(),
            editMode = false,
            showDownloads = true,
            isPluginSource = true,
            pluginCapabilities = streamingOnlyCaps,
        )
        assertFalse(LibraryCategoryKey.GENRES in streamDisplayed)
        assertFalse(LibraryCategoryKey.MUSIC_FOLDERS in streamDisplayed)

        // Settings storage display enables Rebuild Catalog Index for full-sync plugin and disables for streaming-only.
        val navStorage = resolveSettingsStorageDisplayState(
            activeServer = navidromePluginServer,
            activeServerDisplayName = navidromePluginServer.name,
            serverCount = 1,
            playbackSettings = PlaybackSettings(),
            storageStats = StorageStatsSnapshot(),
            perSourceStats = PerSourceStorageUiState(),
            clearFeedback = SettingsStorageClearFeedbackSnapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
            activeServerSupportsFullCatalogSync = true,
        )
        assertTrue(navStorage.supportsCatalogIndexRebuild)

        val streamStorage = resolveSettingsStorageDisplayState(
            activeServer = streamingPluginServer,
            activeServerDisplayName = streamingPluginServer.name,
            serverCount = 1,
            playbackSettings = PlaybackSettings(),
            storageStats = StorageStatsSnapshot(),
            perSourceStats = PerSourceStorageUiState(),
            clearFeedback = SettingsStorageClearFeedbackSnapshot(),
            otherCacheLimitMb = 512,
            cacheRefreshPreset = CacheRefreshPreset.STANDARD,
            activeServerSupportsFullCatalogSync = false,
        )
        assertFalse(streamStorage.supportsCatalogIndexRebuild)
    }

    @Test
    fun `refreshAllSongs still runs when Room has starred songs but full song sync is not complete, and skips once complete`() =
        runTest {
            val vmScope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler),
            )
            try {
                var syncComplete = false
                val refreshSongCalls = CopyOnWriteArrayList<Pair<ServerId, Boolean>>()
                val repo = RecordingLibraryRepository(
                    songCountByServer = mapOf(navidromePluginId to 3),
                    isSongSyncComplete = { syncComplete },
                    onRefreshAllSongs = { serverId, reset ->
                        refreshSongCalls += serverId to reset
                        syncComplete = true
                    },
                )
                val navWithAutoOff = navidromePluginServer.copy(backgroundCatalogSyncEnabled = false)
                val registry = MultiPluginSourceRegistry(listOf(FakePluginMusicSource(navidromePluginId, navidromeCaps)))
                val activeServer = MutableStateFlow<ServerConfig?>(navWithAutoOff)
                val serverRepo = object : com.amplayer.navidrome.core.network.ServerRepository {
                    override val servers: Flow<ImmutableList<ServerConfig>> = flowOf(persistentListOf(navWithAutoOff))
                    override val activeServer: Flow<ServerConfig?> = activeServer
                    override suspend fun testAndSaveServer(draft: com.amplayer.navidrome.core.network.ServerDraft) = error("unused")
                    override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?) = error("unused")
                    override suspend fun setActiveServer(serverId: ServerId) = Unit
                    override suspend fun deleteServer(serverId: ServerId) = Unit
                    override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
                    override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
                }
                val sessionCoordinator = com.amplayer.navidrome.ui.ServerSessionCoordinator(
                    disconnectAllConnections = {},
                    stopLocalWatching = {},
                    currentPlaybackServerId = { null },
                    stopAndClearPlaybackQueue = {},
                )
                val playback = java.lang.reflect.Proxy.newProxyInstance(
                    com.amplayer.navidrome.core.playback.PlaybackController::class.java.classLoader,
                    arrayOf(com.amplayer.navidrome.core.playback.PlaybackController::class.java),
                ) { _, method, _ ->
                    when (method.name) {
                        "getPlaybackState" -> MutableStateFlow(PlaybackUiState())
                        "getSleepTimerState" -> MutableStateFlow(com.amplayer.navidrome.core.playback.timer.SleepTimerState())
                        "getEqState" -> MutableStateFlow(com.amplayer.navidrome.core.playback.dsp.EqualizerState())
                        "getPodcastResumeCheckpoints" -> kotlinx.coroutines.flow.emptyFlow<Any>()
                        "observeDownloadedSongIds" -> flowOf(emptySet<String>())
                        else -> Unit
                    }
                } as com.amplayer.navidrome.core.playback.PlaybackController
                val vm = com.amplayer.navidrome.ui.LibraryBrowseViewModel(
                    serverRepository = serverRepo,
                    libraryRepository = repo,
                    playbackPersistenceRepository = NoOpPlaybackPersistenceRepo(),
                    playbackController = playback,
                    localFolderLibraryManager = object : com.amplayer.navidrome.ui.LocalFolderSessionBridge {
                        override fun observeFolderStats(serverId: ServerId) = flowOf(emptyList<com.amplayer.navidrome.local.LocalFolderStats>())
                        override suspend fun scanFolder(server: ServerConfig, force: Boolean) = Result.success(com.amplayer.navidrome.local.LocalFolderScanSummary(0, 0, 0, false))
                        override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (com.amplayer.navidrome.local.LocalFolderScanSummary) -> Unit) = Unit
                        override fun stopWatching() = Unit
                        override fun clearServerCache(serverId: ServerId) = Unit
                        override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
                        override fun releaseSingleFolderPermission(folderUri: String) = Unit
                    },
                    sessionCoordinator = sessionCoordinator,
                    scopeOverride = vmScope,
                    sourceRegistry = registry,
                    fullCatalogSyncStartupDelayMs = 0L,
                )
                advanceUntilIdle()

                // 3 starred songs exist in Room, but full song sync is NOT complete -> must trigger refreshAllSongs!
                vm.refreshAllSongs(force = false)
                advanceUntilIdle()
                assertEquals(listOf(navidromePluginId to false), refreshSongCalls.toList())

                // Now full song sync IS complete -> subsequent non-forced call must skip cleanly.
                vm.refreshAllSongs(force = false)
                advanceUntilIdle()
                assertEquals(1, refreshSongCalls.size)
            } finally {
                vmScope.cancel()
            }
        }

    private class RecordingLibraryRepository(
        private val albumCountByServer: Map<ServerId, Int> = emptyMap(),
        private val songCountByServer: Map<ServerId, Int> = emptyMap(),
        private val isSongSyncComplete: () -> Boolean = { true },
        private val onObserveAlbumCount: (ServerId) -> Unit = {},
        private val onRefreshMusicFolders: () -> Unit = {},
        private val onRefreshGenres: () -> Unit = {},
        private val onRefreshPlaylists: () -> Unit = {},
        private val onReconcileStarred: () -> Unit = {},
        private val onRefreshArtists: () -> Unit = {},
        private val onRefreshAllSongs: (ServerId, Boolean) -> Unit = { _, _ -> },
    ) : LibraryRepository {
        override fun observeAlbumCount(serverId: ServerId, musicFolderId: String?): Flow<Int> {
            onObserveAlbumCount(serverId)
            return flowOf(albumCountByServer[serverId] ?: 0)
        }
        override fun observeSongCount(serverId: ServerId): Flow<Int> = flowOf(songCountByServer[serverId] ?: 0)
        override suspend fun isFullSongSyncComplete(serverId: ServerId, musicFolderId: String?): Boolean = isSongSyncComplete()
        override suspend fun refreshAllSongs(serverId: ServerId, musicFolderId: String?, maxSongs: Int, resetProgress: Boolean): Result<Int> {
            onRefreshAllSongs(serverId, resetProgress)
            return Result.success(songCountByServer[serverId] ?: 0)
        }
        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> { onRefreshMusicFolders(); return Result.success(Unit) }
        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> { onRefreshGenres(); return Result.success(Unit) }
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> { onRefreshPlaylists(); return Result.success(Unit) }
        override suspend fun reconcileStarred(serverId: ServerId, musicFolderId: String?, afterQueueDrain: Boolean): Result<Unit> { onReconcileStarred(); return Result.success(Unit) }
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> { onRefreshArtists(); return Result.success(Unit) }
        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> = Result.failure(UnsupportedOperationException())
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(persistentListOf())
        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> = flowOf(null)
        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override fun observeStarred(serverId: ServerId): Flow<StarredItems> = flowOf(StarredItems())
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> =
            flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(serverId: ServerId, songs: List<Song>, albums: List<Album>, artists: List<Artist>, genres: List<Genre>, playlists: List<PlaylistWithSongs>) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }

    private class NoOpPlaybackPersistenceRepo : PlaybackPersistenceRepository {
        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = flowOf(persistentListOf())
        override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
    }
}
