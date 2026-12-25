package com.amplayer.navidrome.ui.browse

import android.content.Intent
import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.playback.download.OfflineStorageDirs
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.data.RecentlyPlayedContainerStore
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.migration.LegacyDatabaseRemapper
import com.amplayer.navidrome.migration.LegacySubsonicMigrationCoordinator
import com.amplayer.navidrome.migration.PendingOfflineRelocation
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.LocalFolderSessionBridge
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.ServerSessionViewModel
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class RecentlyPlayedCleanupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleAlbumItem(serverId: ServerId, id: String) = HomeShelfItem.Album(
        Album(id = id, serverId = serverId, title = "Album $id", displayArtist = "Artist"),
    )

    @Test
    fun `RecentlyPlayedHistoryRecorder evictServer clears active shelf and in-memory cache without disturbing other servers`() =
        runTest(StandardTestDispatcher()) {
            val serverAId = ServerId("srv-a")
            val serverBId = ServerId("srv-b")
            val serverA = ServerConfig(id = serverAId, name = "Server A", primaryUrl = "https://a.example.com", username = "alice", kind = ServerKind.SUBSONIC, isActive = true)
            val serverB = ServerConfig(id = serverBId, name = "Server B", primaryUrl = "https://b.example.com", username = "bob", kind = ServerKind.SUBSONIC, isActive = false)

            val h = createPluginCoordinatorHarness(sources = emptyList(), initialServer = serverA, startObservers = false)
            val recorder = RecentlyPlayedHistoryRecorder(
                scope = h.coordinatorScope,
                activeServer = h.activeServer,
                sessionCoordinator = h.sessionCoordinator,
                listenNowSections = h.listenNowSections,
                pluginCoordinator = h.coordinator,
                snapshotStorage = h.snapshotStorage,
            )
            try {
                recorder.recordAlbum(Album(id = "a1", serverId = serverAId, title = "A1", displayArtist = "Artist"))
                recorder.recordAlbum(Album(id = "b1", serverId = serverBId, title = "B1", displayArtist = "Artist"))
                assertEquals(listOf("album:a1"), h.listenNowSections.value.recentItems.map { it.stableKey })

                // Evicting active server A clears both active shelf and in-memory history.
                recorder.evictServer(serverAId)
                assertTrue(h.listenNowSections.value.recentItems.isEmpty())
                recorder.restoreForServer(serverAId)
                assertTrue(h.listenNowSections.value.recentItems.isEmpty())

                // Server B history stays untouched.
                h.activeServer.value = serverB
                h.listenNowSections.value = ListenNowSectionsState()
                recorder.restoreForServer(serverBId)
                assertEquals(listOf("album:b1"), h.listenNowSections.value.recentItems.map { it.stableKey })
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `ServerSessionViewModel deleteServer clears RecentlyPlayedContainerStore for deleted server only`() =
        runTest {
            val vmScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            try {
                val storeDir = tempFolder.newFolder("vm-rp-store")
                val store = RecentlyPlayedContainerStore(rootDir = storeDir, ioDispatcher = Dispatchers.Unconfined)
                val deletedServer = ServerConfig(
                    id = ServerId("srv-delete"),
                    name = "Delete Me",
                    primaryUrl = "https://delete.example.com",
                    username = "alice",
                    kind = ServerKind.SUBSONIC,
                    isActive = true,
                )
                val keptServer = ServerConfig(
                    id = ServerId("${ServerId.LOCAL_PREFIX}keep"),
                    name = "Local Keep",
                    primaryUrl = "content://local",
                    username = "local",
                    kind = ServerKind.LOCAL_FOLDER,
                    isActive = false,
                )
                store.save(deletedServer.id, listOf(sampleAlbumItem(deletedServer.id, "al-del")))
                store.save(keptServer.id, listOf(sampleAlbumItem(keptServer.id, "al-keep")))

                val serverRepo = InMemoryServerRepository(listOf(deletedServer, keptServer))
                val coordinator = ServerSessionCoordinator(
                    disconnectAllConnections = serverRepo::disconnectAllConnections,
                    stopLocalWatching = {},
                    currentPlaybackServerId = { null },
                    stopAndClearPlaybackQueue = {},
                )
                val vm = ServerSessionViewModel(
                    serverRepository = serverRepo,
                    libraryRepository = NoOpLibraryRepository(),
                    localFolderLibraryManager = NoOpLocalBridge(),
                    sessionCoordinator = coordinator,
                    scopeOverride = vmScope,
                    recentlyPlayedContainerStore = store,
                )

                vm.deleteServer(deletedServer.id)
                advanceUntilIdle()

                assertEquals(listOf(keptServer.id), serverRepo.servers.value.map { it.id })
                assertTrue("Deleted server recently played store must be cleared", store.load(deletedServer.id).isEmpty())
                assertEquals(listOf("album:al-keep"), store.load(keptServer.id).map { it.stableKey })
            } finally {
                vmScope.cancel()
            }
        }

    @Test
    fun `LegacySubsonicMigrationCoordinator clearLegacyServers clears RecentlyPlayedContainerStore for removed legacy servers`() =
        runTest {
            val storeDir = tempFolder.newFolder("mig-rp-store")
            val store = RecentlyPlayedContainerStore(rootDir = storeDir, ioDispatcher = Dispatchers.Unconfined)
            val legacy = ServerConfig(
                id = ServerId("srv-legacy-1"),
                name = "Legacy NAS",
                primaryUrl = "https://legacy.example.com",
                username = "alice",
                authMode = AuthMode.SUBSONIC_TOKEN_SALT,
                kind = ServerKind.SUBSONIC,
                isActive = true,
            )
            val local = ServerConfig(
                id = ServerId("${ServerId.LOCAL_PREFIX}music"),
                name = "Local Music",
                primaryUrl = "content://local",
                username = "local",
                kind = ServerKind.LOCAL_FOLDER,
                isActive = false,
            )
            store.save(legacy.id, listOf(sampleAlbumItem(legacy.id, "al-legacy")))
            store.save(local.id, listOf(sampleAlbumItem(local.id, "al-local")))

            val serverRepo = InMemoryServerRepository(listOf(legacy, local))
            val coordinator = LegacySubsonicMigrationCoordinator(
                serverRepository = serverRepo,
                pluginManager = noOpPluginManager(),
                tofuCertificateRegistry = TofuCertificateRegistry(),
                offlineStorageDirs = OfflineStorageDirs(
                    offlineDownloadsDir = tempFolder.newFolder("offline"),
                    streamCacheDir = tempFolder.newFolder("stream"),
                ),
                databaseRemapper = NoOpDatabaseRemapper(),
                recentlyPlayedContainerStore = store,
            )

            assertEquals(1, coordinator.clearLegacyServers().getOrThrow())
            assertTrue("Cleared legacy server recently played must be purged", store.load(legacy.id).isEmpty())
            assertEquals(listOf("album:al-local"), store.load(local.id).map { it.stableKey })
        }

    private class NoOpLibraryRepository : LibraryRepository {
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
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> =
            flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(serverId: ServerId, songs: List<Song>, albums: List<Album>, artists: List<Artist>, genres: List<Genre>, playlists: List<PlaylistWithSongs>) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }

    private fun noOpPluginManager(): PluginManager = Proxy.newProxyInstance(
        PluginManager::class.java.classLoader,
        arrayOf(PluginManager::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getInstalledPackages" -> MutableStateFlow<List<InstalledPluginPackage>>(emptyList())
            "getInstalledPlugins" -> MutableStateFlow<List<InstalledPlugin>>(emptyList())
            "toString" -> "NoOpPluginManager"
            "hashCode" -> 0
            "equals" -> false
            else -> null
        }
    } as PluginManager

    private class NoOpLocalBridge : LocalFolderSessionBridge {
        override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> = flowOf(emptyList())
        override suspend fun scanFolder(server: ServerConfig, force: Boolean): Result<LocalFolderScanSummary> =
            Result.success(LocalFolderScanSummary(0, 0, 0, changed = false))
        override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) = Unit
        override fun stopWatching() = Unit
        override fun clearServerCache(serverId: ServerId) = Unit
        override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
        override fun releaseSingleFolderPermission(folderUri: String) = Unit
    }

    private class NoOpDatabaseRemapper : LegacyDatabaseRemapper {
        override suspend fun remapServerId(
            oldServerId: ServerId,
            newServerId: ServerId,
            oldOfflineDirPrefix: String,
            newOfflineDirPrefix: String,
        ): Result<Unit> = Result.success(Unit)
        override suspend fun markOfflineFilesRelocated(oldServerId: ServerId, completedAtEpochMs: Long) = Unit
        override suspend fun listPendingOfflineRelocations(): List<PendingOfflineRelocation> = emptyList()
    }

    private class InMemoryServerRepository(initial: List<ServerConfig>) : ServerRepository {
        private val listFlow = MutableStateFlow(initial.toImmutableList())
        private val activeFlow = MutableStateFlow(initial.firstOrNull { it.isActive } ?: initial.firstOrNull())
        override val servers: StateFlow<ImmutableList<ServerConfig>> = listFlow
        override val activeServer: Flow<ServerConfig?> = activeFlow
        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = error("unused")
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = error("unused")
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun setActiveServer(serverId: ServerId) {
            listFlow.value = listFlow.value.map { it.copy(isActive = it.id == serverId) }.toImmutableList()
            activeFlow.value = listFlow.value.firstOrNull { it.id == serverId }
        }
        override suspend fun deleteServer(serverId: ServerId) {
            listFlow.value = listFlow.value.filterNot { it.id == serverId }.toImmutableList()
            if (activeFlow.value?.id == serverId) {
                activeFlow.value = listFlow.value.firstOrNull()
            }
        }
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        override fun disconnectAllConnections() = Unit
    }
}
