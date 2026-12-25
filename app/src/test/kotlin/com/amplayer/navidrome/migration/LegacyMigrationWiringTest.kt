package com.amplayer.navidrome.migration

import com.amplayer.navidrome.AmPlayerApp
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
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
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LegacyMigrationWiringTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `CoordinatorLegacyMigrationUiBridge exposes reactive state and migrates all pending legacy servers`() = runTest {
        val storageDirs = OfflineStorageDirs(
            offlineDownloadsDir = tempFolder.newFolder("offline_downloads"),
            streamCacheDir = tempFolder.newFolder("stream_cache"),
        )
        val legacy = ServerConfig(
            id = ServerId("legacy-home"),
            name = "Home NAS",
            primaryUrl = "https://nas.example.invalid:4533",
            username = "alice",
            authMode = AuthMode.SUBSONIC_TOKEN_SALT,
            kind = ServerKind.SUBSONIC,
            isActive = true,
        )
        val serverRepo = InMemoryServerRepo(listOf(legacy to "secret-pw"))
        val pluginManager = InMemoryPluginManager(navidromeInstalled = false)
        val remappedCalls = mutableListOf<Pair<ServerId, ServerId>>()
        val remapper = object : LegacyDatabaseRemapper {
            override suspend fun remapServerId(
                oldServerId: ServerId,
                newServerId: ServerId,
                oldOfflineDirPrefix: String,
                newOfflineDirPrefix: String,
            ): Result<Unit> {
                remappedCalls += oldServerId to newServerId
                return Result.success(Unit)
            }

            override suspend fun markOfflineFilesRelocated(oldServerId: ServerId, completedAtEpochMs: Long) = Unit
            override suspend fun listPendingOfflineRelocations(): List<PendingOfflineRelocation> = emptyList()
        }

        val coordinator = LegacySubsonicMigrationCoordinator(
            serverRepository = serverRepo,
            pluginManager = pluginManager,
            tofuCertificateRegistry = TofuCertificateRegistry(),
            offlineStorageDirs = storageDirs,
            databaseRemapper = remapper,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val bridge = CoordinatorLegacyMigrationUiBridge(
            coordinator = coordinator,
            externalScope = backgroundScope,
        )

        testScheduler.runCurrent()
        assertEquals(1, bridge.pendingLegacyCount.value)
        assertFalse(bridge.isNavidromePluginInstalled.value)

        // Attempting migration without Navidrome plugin installed fails safely without deleting legacy server.
        val missingPluginResult = bridge.migrateAll()
        assertTrue(missingPluginResult.isFailure)
        assertEquals(1, bridge.pendingLegacyCount.value)
        assertTrue(remappedCalls.isEmpty())

        // Installing Navidrome plugin flips bridge state and enables migration to succeed.
        pluginManager.installNavidrome()
        testScheduler.runCurrent()
        assertTrue(bridge.isNavidromePluginInstalled.value)

        val migratedResult = bridge.migrateAll()
        assertEquals(Result.success(1), migratedResult)
        testScheduler.runCurrent()
        assertEquals(0, bridge.pendingLegacyCount.value)
        assertEquals(
            listOf(ServerId("legacy-home") to ServerId("plugin:weilox.navidrome@legacy-home")),
            remappedCalls,
        )
    }

    @Test
    fun `AmPlayerApp exposes LegacySubsonicMigrationCoordinator through EntryPointAccessors`() {
        val method = AmPlayerApp.AppEntryPoint::class.java.getMethod("legacySubsonicMigrationCoordinator")
        assertEquals(LegacySubsonicMigrationCoordinator::class.java, method.returnType)
    }

    private class InMemoryServerRepo(
        initial: List<Pair<ServerConfig, String?>>,
    ) : ServerRepository {
        private val listFlow = MutableStateFlow(initial.map { it.first }.toImmutableList())
        private val activeFlow = MutableStateFlow(initial.firstOrNull { it.first.isActive }?.first)
        private val secrets = initial.mapNotNull { (cfg, s) -> s?.let { cfg.id to it } }.toMap(mutableMapOf())

        override val servers: Flow<ImmutableList<ServerConfig>> = listFlow
        override val activeServer: Flow<ServerConfig?> = activeFlow

        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> =
            Result.failure(UnsupportedOperationException())

        override suspend fun saveLocalFolderServer(
            name: String,
            folderUri: String,
            existingId: ServerId?,
        ): Result<ServerConfig> = Result.failure(UnsupportedOperationException())

        override suspend fun savePluginServer(
            serverId: ServerId,
            name: String,
            activateImmediately: Boolean,
        ): Result<ServerConfig> {
            val saved = ServerConfig(
                id = serverId,
                name = name,
                primaryUrl = "",
                username = "",
                kind = ServerKind.PLUGIN,
                isActive = activateImmediately,
            )
            listFlow.value = (listFlow.value.filterNot { it.id == serverId } + saved).toImmutableList()
            if (activateImmediately) activeFlow.value = saved
            return Result.success(saved)
        }

        override suspend fun setActiveServer(serverId: ServerId) {
            listFlow.value = listFlow.value.map { it.copy(isActive = it.id == serverId) }.toImmutableList()
            activeFlow.value = listFlow.value.firstOrNull { it.id == serverId }
        }

        override suspend fun deleteServer(serverId: ServerId) {
            listFlow.value = listFlow.value.filterNot { it.id == serverId }.toImmutableList()
            secrets.remove(serverId)
            activeFlow.value = listFlow.value.firstOrNull { it.isActive } ?: listFlow.value.firstOrNull()
        }

        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = secrets[serverId]
    }

    private class InMemoryPluginManager(navidromeInstalled: Boolean) : PluginManager {
        private val packagesFlow = MutableStateFlow<ImmutableList<InstalledPluginPackage>>(
            if (navidromeInstalled) persistentListOf(navidromePackage()) else persistentListOf(),
        )
        private val pluginsFlow = MutableStateFlow<ImmutableList<InstalledPlugin>>(persistentListOf())

        override val installedPackages: StateFlow<ImmutableList<InstalledPluginPackage>> = packagesFlow
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = pluginsFlow

        fun installNavidrome() {
            packagesFlow.value = persistentListOf(navidromePackage())
        }

        override suspend fun createInstance(
            packageId: String,
            instanceName: String,
            instanceId: String?,
            initialUserVariables: Map<String, String>,
        ): Result<InstalledPlugin> {
            val resolvedId = instanceId ?: "inst"
            val scopeKey = ServerId.forPluginInstance(packageId, resolvedId).pluginScopeKeyOrNull!!
            val installed = InstalledPlugin(
                pluginId = scopeKey,
                serverId = ServerId.forPluginInstance(packageId, resolvedId),
                name = instanceName,
                packageId = packageId,
                instanceId = resolvedId,
                supportsMultiInstance = true,
            )
            pluginsFlow.value = (pluginsFlow.value.filterNot { it.pluginId == scopeKey } + installed).toImmutableList()
            return Result.success(installed)
        }

        override suspend fun getUserVariables(pluginId: String): Map<String, String> = emptyMap()
        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> =
            Result.success(PluginAuthState(loggedIn = true))
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> = error("unused")
        override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> = error("unused")
        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> = error("unused")
        override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> = error("unused")
        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = error("unused")
        override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = error("unused")
        override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = error("unused")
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

        private fun navidromePackage(): InstalledPluginPackage = InstalledPluginPackage(
            packageId = NAVIDROME_PACKAGE_ID,
            name = "Navidrome",
            version = "1.0.0",
            supportsMultiInstance = true,
        )
    }
}
