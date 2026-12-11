package com.amplayer.navidrome.ui.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.ui.PerSourceStorageDataSource
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.buildSourceCacheUsageItems
import com.amplayer.navidrome.ui.mergeOtherCacheUsageByServer
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PerSourceStorageAndPluginUninstallTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `mergeOtherCacheUsageByServer and buildSourceCacheUsageItems map friendly names and sort descending`() {
        val nasId = ServerId("srv-nas")
        val pluginId = ServerId.forPlugin("sample_cloud")
        val orphanPluginId = ServerId.forPlugin("removed_src")

        val merged = mergeOtherCacheUsageByServer(
            coverByServer = mapOf(
                nasId to 8_000_000L,
                pluginId to 5_000_000L,
                orphanPluginId to 1_000_000L,
            ),
            dbOtherByServerKey = mapOf(
                nasId.value to 2_000_000L,
                pluginId.value to 3_000_000L,
            ),
            snapshotByServer = mapOf(
                pluginId to 4_000_000L,
            ),
        )

        assertEquals(10_000_000L, merged[nasId])
        assertEquals(12_000_000L, merged[pluginId])
        assertEquals(1_000_000L, merged[orphanPluginId])

        val items = buildSourceCacheUsageItems(
            bytesByServer = merged,
            servers = listOf(
                ServerConfig(
                    id = nasId,
                    name = "Home NAS",
                    primaryUrl = "https://nas.example.com",
                    username = "alice",
                    kind = ServerKind.SUBSONIC,
                ),
            ),
            plugins = listOf(
                InstalledPlugin(
                    pluginId = "sample_cloud",
                    serverId = pluginId,
                    name = "Sample Cloud",
                    kind = PluginKind.PRIMARY,
                ),
            ),
            activeServerId = pluginId,
        )

        assertEquals(3, items.size)
        assertEquals(pluginId, items[0].serverId)
        assertEquals("Sample Cloud", items[0].displayName)
        assertTrue(items[0].isActive)
        assertTrue(items[0].isPlugin)
        assertEquals(12_000_000L, items[0].bytes)

        assertEquals(nasId, items[1].serverId)
        assertEquals("Home NAS", items[1].displayName)
        assertFalse(items[1].isActive)
        assertFalse(items[1].isPlugin)
        assertEquals(10_000_000L, items[1].bytes)

        assertEquals(orphanPluginId, items[2].serverId)
        assertTrue(items[2].displayName.contains("removed_src"))
        assertEquals(1_000_000L, items[2].bytes)
    }

    @Test
    fun `scoped clear menu visibility and action builder cover single vs multi source cases`() {
        assertFalse(shouldShowScopedClearMenu(null, 1024L, 2, 2))
        assertFalse(shouldShowScopedClearMenu("Home NAS", 0L, 1, 0))
        assertTrue(shouldShowScopedClearMenu("Home NAS", 4096L, 1, 1))
        assertTrue(shouldShowScopedClearMenu("Home NAS", 0L, 2, 1))
        assertTrue(shouldShowScopedClearMenu("Home NAS", 0L, 1, 2))

        val actions = buildScopedCacheClearMenuActions(
            clearCurrentLabel = "仅清理当前音源缓存（Sample Cloud）",
            clearCurrentSubtitle = "可释放 12.0 MB",
            clearAllLabel = "清理全部音源缓存",
            clearAllSubtitle = "释放全部 22.0 MB",
            clearTestTag = "setting_audio_cache_clear",
        )
        assertEquals(2, actions.size)
        assertEquals(CLEAR_ACTION_CURRENT_SOURCE, actions[0].id)
        assertFalse(actions[0].isDestructive)
        assertEquals("setting_audio_cache_clear_current_source", actions[0].testTag)
        assertEquals(CLEAR_ACTION_ALL_SOURCES, actions[1].id)
        assertTrue(actions[1].isDestructive)
        assertEquals("setting_audio_cache_clear_all_sources", actions[1].testTag)
    }

    @Test
    fun `UiSettingsViewModel refreshes per-source breakdown and clears only selected source leaving others intact`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val prefsFile = File(tempFolder.root, "per_source_storage_test.preferences_pb")
            val dataStore = PreferenceDataStoreFactory.create(scope = vmScope) { prefsFile }
            val uiPrefs = AppUiPreferencesRepository(dataStore = dataStore, context = null)

            val nasId = ServerId("srv-nas")
            val pluginId = ServerId.forPlugin("demo_src")
            val fakeDataSource = FakePerSourceStorageDataSource(
                servers = listOf(
                    ServerConfig(id = nasId, name = "Home NAS", primaryUrl = "https://nas.example.com", username = "a", isActive = false),
                    ServerConfig(id = pluginId, name = "Demo Plugin", primaryUrl = "", username = "", kind = ServerKind.PLUGIN, isActive = true),
                ),
                plugins = listOf(
                    InstalledPlugin(pluginId = "demo_src", serverId = pluginId, name = "Demo Plugin"),
                ),
                streamBytes = mutableMapOf(
                    nasId to 30_000_000L,
                    pluginId to 20_000_000L,
                ),
                coverBytes = mutableMapOf(
                    nasId to 6_000_000L,
                    pluginId to 4_000_000L,
                ),
                dbOtherBytes = mutableMapOf(
                    nasId.value to 2_000_000L,
                    pluginId.value to 1_500_000L,
                ),
                snapshotBytes = mutableMapOf(
                    pluginId to 2_500_000L,
                ),
            )

            val vm = UiSettingsViewModel(
                uiPreferencesRepository = uiPrefs,
                playbackSettingsRepository = InMemoryPlaybackSettingsRepo(),
                scopeOverride = vmScope,
                storageDataSource = fakeDataSource,
                ioDispatcher = Dispatchers.Default,
            )

            vm.refreshPerSourceStorageStats()
            val initial = withTimeout(3_000L) {
                vm.perSourceStorageStats.first { it.generation > 0L }
            }
            assertEquals(50_000_000L, initial.totalStreamCacheBytes)
            assertEquals(2_500_000L, initial.totalPluginSnapshotBytes)
            assertEquals(pluginId, initial.activeSourceId)
            assertEquals("Demo Plugin", initial.activeSourceName)
            assertEquals(2, initial.streamUsageBySource.size)
            assertEquals(20_000_000L, initial.activeStreamBytes())
            assertEquals(8_000_000L, initial.activeOtherBytes())

            // Scoped audio cache clear for Demo Plugin ONLY -> Home NAS stream cache stays untouched!
            val streamClearDone = CompletableDeferred<Unit>()
            vm.clearStreamCacheForServer(pluginId, "Demo Plugin") { streamClearDone.complete(Unit) }
            withTimeout(3_000L) { streamClearDone.await() }
            val afterStreamClear = withTimeout(3_000L) {
                vm.perSourceStorageStats.first { !it.isClearingStreamForSource && it.lastScopedStreamFreedBytes != null }
            }
            assertEquals(20_000_000L, afterStreamClear.lastScopedStreamFreedBytes)
            assertEquals("Demo Plugin", afterStreamClear.lastScopedStreamSourceName)
            assertEquals(30_000_000L, afterStreamClear.totalStreamCacheBytes)
            assertEquals(listOf(nasId), afterStreamClear.streamUsageBySource.map { it.serverId })
            assertEquals(30_000_000L, fakeDataSource.streamBytes[nasId])

            // Scoped other cache clear for Demo Plugin ONLY -> Home NAS covers & DB other cache stay untouched!
            val otherClearDone = CompletableDeferred<Unit>()
            vm.clearOtherCacheForServer(pluginId, "Demo Plugin") { otherClearDone.complete(Unit) }
            withTimeout(3_000L) { otherClearDone.await() }
            val afterOtherClear = withTimeout(3_000L) {
                vm.perSourceStorageStats.first { !it.isClearingOtherForSource && it.lastScopedOtherFreedBytes != null }
            }
            assertEquals(8_000_000L, afterOtherClear.lastScopedOtherFreedBytes)
            assertEquals("Demo Plugin", afterOtherClear.lastScopedOtherSourceName)
            assertEquals(0L, afterOtherClear.totalPluginSnapshotBytes)
            assertEquals(listOf(nasId), afterOtherClear.otherUsageBySource.map { it.serverId })
            assertEquals(6_000_000L, fakeDataSource.coverBytes[nasId])
            assertEquals(2_000_000L, fakeDataSource.dbOtherBytes[nasId.value])
            assertEquals(1, fakeDataSource.memoryCacheClearCalls.get())
        } finally {
            vmScope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `PluginSourceViewModel uninstallPlugin purges stream cover Room other and snapshot caches for that plugin only`() = runBlocking {
        val mainDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        try {
            val targetPluginId = "demo_uninstall"
            val targetServerId = ServerId.forPlugin(targetPluginId)
            val clearedStreamServers = mutableListOf<ServerId>()
            val clearedCoverServers = mutableListOf<ServerId>()
            val clearedOtherServers = mutableListOf<ServerId>()
            val clearedLibraryServers = mutableListOf<ServerId>()
            var memoryCacheCleared = 0

            val fakePluginManager = FakeUninstallPluginManager(
                installed = listOf(
                    InstalledPlugin(
                        pluginId = targetPluginId,
                        serverId = targetServerId,
                        name = "Demo Uninstall",
                        kind = PluginKind.PRIMARY,
                    ),
                ),
            )
            val fakeServerRepo = FakeMinimalServerRepo(
                initial = listOf(
                    ServerConfig(
                        id = targetServerId,
                        name = "Demo Uninstall",
                        primaryUrl = "",
                        username = "",
                        kind = ServerKind.PLUGIN,
                        isActive = true,
                    ),
                ),
            )
            val fakeLibraryRepo = Proxy.newProxyInstance(
                LibraryRepository::class.java.classLoader,
                arrayOf(LibraryRepository::class.java),
            ) { _, method, args ->
                if (method.name.startsWith("clearServerData") && args != null && args.isNotEmpty()) {
                    val raw = args[0]
                    clearedLibraryServers += when (raw) {
                        is ServerId -> raw
                        is String -> ServerId(raw)
                        else -> error("Unexpected serverId arg: $raw")
                    }
                }
                Unit
            } as LibraryRepository

            val vm = PluginSourceViewModel(
                pluginManager = fakePluginManager,
                serverRepository = fakeServerRepo,
                libraryRepository = fakeLibraryRepo,
                sessionCoordinator = ServerSessionCoordinator(
                    disconnectAllConnections = {},
                    stopLocalWatching = {},
                    currentPlaybackServerId = { null },
                    stopAndClearPlaybackQueue = {},
                ),
                readUriBytes = { Result.failure(UnsupportedOperationException()) },
                getString = { _, _ -> "" },
                clearStreamCacheForServer = { id ->
                    clearedStreamServers += id
                    12_345L
                },
                clearCoverCacheForServer = { id ->
                    clearedCoverServers += id
                    4_567L
                },
                clearOtherCacheForServer = { id ->
                    clearedOtherServers += id
                    789L
                },
                clearImageMemoryCache = { memoryCacheCleared++ },
            )

            val done = CompletableDeferred<Unit>()
            vm.uninstallPlugin(
                pluginId = targetPluginId,
                onCompleted = { done.complete(Unit) },
            )
            withTimeout(3_000L) { done.await() }

            assertEquals(listOf(targetPluginId), fakePluginManager.uninstalledIds)
            assertEquals(listOf(targetServerId), clearedLibraryServers)
            assertEquals(listOf(targetServerId), clearedStreamServers)
            assertEquals(listOf(targetServerId), clearedCoverServers)
            assertEquals(listOf(targetServerId), clearedOtherServers)
            assertEquals(listOf(targetServerId), fakePluginManager.clearedSnapshotServers)
            assertEquals(1, memoryCacheCleared)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private class FakePerSourceStorageDataSource(
        private val servers: List<ServerConfig>,
        private val plugins: List<InstalledPlugin>,
        val streamBytes: MutableMap<ServerId, Long>,
        val coverBytes: MutableMap<ServerId, Long>,
        val dbOtherBytes: MutableMap<String, Long>,
        val snapshotBytes: MutableMap<ServerId, Long>,
    ) : PerSourceStorageDataSource {
        val memoryCacheClearCalls = AtomicInteger(0)

        override suspend fun listServers(): List<ServerConfig> = servers
        override suspend fun activeServer(): ServerConfig? = servers.firstOrNull { it.isActive }
        override fun installedPlugins(): List<InstalledPlugin> = plugins
        override fun getTotalStreamCacheBytes(): Long = streamBytes.values.sum()
        override fun getStreamCacheUsageByServer(): Map<ServerId, Long> = streamBytes.toMap()
        override suspend fun clearStreamCacheForServer(serverId: ServerId): Long = streamBytes.remove(serverId) ?: 0L
        override fun getCoverCacheUsageByServer(): Map<ServerId, Long> = coverBytes.toMap()
        override fun clearCoverCacheForServer(serverId: ServerId): Long = coverBytes.remove(serverId) ?: 0L
        override suspend fun getDatabaseOtherCacheUsageByServer(): Map<String, Long> = dbOtherBytes.toMap()
        override suspend fun clearDatabaseOtherCache(serverId: ServerId?): Long =
            if (serverId == null) {
                val sum = dbOtherBytes.values.sum()
                dbOtherBytes.clear()
                sum
            } else {
                dbOtherBytes.remove(serverId.value) ?: 0L
            }
        override suspend fun getSnapshotCacheUsageByServer(): Map<ServerId, Long> = snapshotBytes.toMap()
        override suspend fun clearSnapshotCache(serverId: ServerId?): Long =
            if (serverId == null) {
                val sum = snapshotBytes.values.sum()
                snapshotBytes.clear()
                sum
            } else {
                snapshotBytes.remove(serverId) ?: 0L
            }
        override fun clearImageMemoryCache() {
            memoryCacheClearCalls.incrementAndGet()
        }
    }

    private class InMemoryPlaybackSettingsRepo : PlaybackSettingsRepository {
        private val state = MutableStateFlow(PlaybackSettings())
        override val settings: Flow<PlaybackSettings> = state
        override suspend fun updateWifiProfile(profile: TranscodeProfile) = state.update { it.copy(wifiProfile = profile) }
        override suspend fun updateCellularProfile(profile: TranscodeProfile) = state.update { it.copy(cellularProfile = profile) }
        override suspend fun updateReplayGainMode(mode: ReplayGainMode) = state.update { it.copy(replayGainMode = mode) }
        override suspend fun updateReplayGainPreAmpDb(preAmpDb: Double) = state.update { it.copy(replayGainPreAmpDb = preAmpDb) }
        override suspend fun updateCrossfadeDurationSec(seconds: Int) = state.update { it.copy(crossfadeDurationSec = seconds) }
        override suspend fun updateCacheSizeLimitMb(limitMb: Int) = state.update { it.copy(cacheSizeLimitMb = limitMb) }
        override suspend fun updateOfflineMode(enabled: Boolean) = state.update { it.copy(offlineMode = enabled) }
        override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) = state.update { it.copy(wifiOnlyDownloads = wifiOnly) }
        override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) = state.update { it.copy(offlineDownloadQuality = quality) }
        override suspend fun updatePlaybackSpeed(speed: Float) = state.update { it.copy(playbackSpeed = speed) }
        override suspend fun updateLockPitch(lockPitch: Boolean) = state.update { it.copy(lockPitch = lockPitch) }
        override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) = state.update { it.copy(statusBarLyricsEnabled = enabled) }
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) = state.update(transform)
    }

    private class FakeUninstallPluginManager(
        installed: List<InstalledPlugin>,
    ) : PluginManager {
        private val _installed = MutableStateFlow(installed.toImmutableList())
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = _installed
        val uninstalledIds = mutableListOf<String>()
        val clearedSnapshotServers = mutableListOf<ServerId?>()

        override suspend fun uninstallPlugin(pluginId: String): Result<Unit> {
            uninstalledIds += pluginId
            _installed.update { list -> list.filterNot { it.pluginId == pluginId }.toImmutableList() }
            return Result.success(Unit)
        }

        override suspend fun clearSnapshotCache(serverId: ServerId?): Long {
            clearedSnapshotServers += serverId
            return 2_048L
        }

        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> = error("unused")
        override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> = error("unused")
        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> = error("unused")
        override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> = error("unused")
        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = error("unused")
        override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = error("unused")
        override suspend fun getUserVariables(pluginId: String): Map<String, String> = emptyMap()
        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> = error("unused")
        override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> = error("unused")
        override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> = error("unused")
        override suspend fun submitWebAuthCookies(
            pluginId: String,
            cookiesByDomain: Map<String, Map<String, String>>,
            rawCookieHeader: String?,
        ): Result<PluginAuthState> = error("unused")
        override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> = error("unused")
        override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = error("unused")
        override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> = emptyList()
        override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = Result.success(0)
    }

    private class FakeMinimalServerRepo(initial: List<ServerConfig>) : ServerRepository {
        private val list = MutableStateFlow(initial.toImmutableList())
        override val servers: Flow<ImmutableList<ServerConfig>> = list
        override val activeServer: Flow<ServerConfig?> = MutableStateFlow(initial.firstOrNull { it.isActive })
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = error("unused")
        override suspend fun savePluginServer(serverId: ServerId, name: String, activateImmediately: Boolean): Result<ServerConfig> =
            Result.success(ServerConfig(id = serverId, name = name, primaryUrl = "", username = "", kind = ServerKind.PLUGIN))
        override suspend fun setActiveServer(serverId: ServerId) = Unit
        override suspend fun deleteServer(serverId: ServerId) {
            list.update { cur -> cur.filterNot { it.id == serverId }.toImmutableList() }
        }
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
    }
}
