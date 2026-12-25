package com.amplayer.navidrome.migration

import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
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
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import java.io.File
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LegacySubsonicMigrationCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun deterministicIdMapperPreservesValidIdsAndHashesInvalidOrLongIds() {
        assertEquals("home-nas_1.0", LegacyMigrationIdMapper.deterministicInstanceId(ServerId("home-nas_1.0")))
        assertEquals(
            ServerId("plugin:weilox.navidrome@home-nas_1.0"),
            LegacyMigrationIdMapper.targetServerId(ServerId("home-nas_1.0")),
        )

        val longId = ServerId("legacy_server_identifier_exceeding_thirty_two_characters")
        val hashedLong = LegacyMigrationIdMapper.deterministicInstanceId(longId)
        assertTrue(hashedLong.startsWith("mig_"))
        assertEquals(20, hashedLong.length)
        assertTrue(ServerId.isValidPluginInstanceId(hashedLong))
        assertEquals(hashedLong, LegacyMigrationIdMapper.deterministicInstanceId(longId))

        val badCharsId = ServerId("legacy:server@weird/name")
        val hashedBad = LegacyMigrationIdMapper.deterministicInstanceId(badCharsId)
        assertTrue(hashedBad.startsWith("mig_"))
        assertTrue(ServerId.isValidPluginInstanceId(hashedBad))
        assertNotEquals(hashedLong, hashedBad)
    }

    @Test
    fun neverDeletesLegacyServerWhenNavidromePluginIsNotInstalled() = runTest {
        val storageDirs = createStorageDirs()
        val legacy = sampleMultiEndpointServer(id = "srv-1", isActive = true)
        val offlineFile = writeOfflineFile(storageDirs, legacy.id, "track-1", "flac-data")
        val serverRepo = FakeServerRepository(listOf(legacy to "secret-pw"))
        val pluginManager = FakePluginManager(navidromeInstalled = false)
        val tofu = TofuCertificateRegistry().apply { updateEndpointPins(legacy.id, legacy.resolvedEndpoints()) }
        val remapper = RecordingRemapper()

        val coordinator = LegacySubsonicMigrationCoordinator(
            serverRepository = serverRepo,
            pluginManager = pluginManager,
            tofuCertificateRegistry = tofu,
            offlineStorageDirs = storageDirs,
            databaseRemapper = remapper,
        )

        val state = coordinator.uiState.first()
        assertFalse(state.isNavidromePluginInstalled)
        assertEquals(1, state.candidates.size)
        assertEquals(LegacyMigrationCandidateStatus.PLUGIN_REQUIRED, state.candidates.single().status)

        val outcome = coordinator.migrateServer(legacy.id)
        assertTrue(outcome is LegacyMigrationOutcome.PluginNotInstalled)
        assertEquals(1, serverRepo.currentServers().size)
        assertEquals(legacy.id, serverRepo.currentServers().single().id)
        assertTrue(offlineFile.exists())
        assertTrue(remapper.remapCalls.isEmpty())
        assertTrue(tofu.hasPinForAuthority("nas.example.com", 4533))
    }

    @Test
    fun migratesMultiEndpointConfigCredentialsTofuPinsDbRowsAndOfflineFilesLosslessly() = runTest {
        val storageDirs = createStorageDirs()
        val secret = "SUPER_SECRET_MIGRATION_PASSWORD_42"
        val legacy = sampleMultiEndpointServer(id = "home-nas-uuid", isActive = true)
        val oldFile = writeOfflineFile(storageDirs, legacy.id, "song-99", "audio-bytes-99")
        val serverRepo = FakeServerRepository(listOf(legacy to secret))
        val pluginManager = FakePluginManager(navidromeInstalled = true)
        val tofu = TofuCertificateRegistry().apply { updateEndpointPins(legacy.id, legacy.resolvedEndpoints()) }
        val remapper = RecordingRemapper()

        val coordinator = LegacySubsonicMigrationCoordinator(
            serverRepository = serverRepo,
            pluginManager = pluginManager,
            tofuCertificateRegistry = tofu,
            offlineStorageDirs = storageDirs,
            databaseRemapper = remapper,
            clockMs = { 1_735_999_000_000L },
        )

        val outcome = coordinator.migrateServer(legacy.id)
        assertTrue(outcome is LegacyMigrationOutcome.Migrated)
        val migrated = outcome as LegacyMigrationOutcome.Migrated
        val expectedNewId = ServerId.forPluginInstance(NAVIDROME_PACKAGE_ID, "home-nas-uuid")
        assertEquals(expectedNewId, migrated.newServerId)
        assertFalse(migrated.reusedExistingInstance)
        assertEquals(1, migrated.relocatedOfflineFileCount)

        // Verify payload transferred strictly in memory with full multi-endpoint & TOFU metadata
        val savedVars = pluginManager.varsByScope["weilox.navidrome@home-nas-uuid"]
        assertNotNull(savedVars)
        assertEquals("token_salt", savedVars!!["authMode"])
        assertEquals("alice", savedVars["username"])
        assertEquals(secret, savedVars["password"])
        assertNull(savedVars["apiKey"])
        assertEquals("folder-7", savedVars["musicFolderId"])
        val decodedEndpoints = PluginEndpointListCodec.decodeOrNull(savedVars["endpoints"])
        assertNotNull(decodedEndpoints)
        assertEquals(EndpointRouteMode.PREFER_PINNED, decodedEndpoints!!.routeMode)
        assertEquals("ep-vpn", decodedEndpoints.preferredEndpointId)
        assertEquals(legacy.resolvedEndpoints(), decodedEndpoints.endpoints)

        // BuiltPayload.toString() must redact credentials
        val builtDebug = LegacySubsonicMigrationPayloadBuilder.build(legacy, secret).toString()
        assertFalse(builtDebug.contains(secret))

        // Verify DB remapper received exact OfflineStorageDirs .by-id/<utf16Sha256>/ prefixes
        val remapCall = remapper.remapCalls.single()
        assertEquals(legacy.id, remapCall.oldServerId)
        assertEquals(expectedNewId, remapCall.newServerId)
        assertEquals(
            LegacyOfflineDirectoryRelocator.canonicalDirPrefix(storageDirs.offlineDownloadsDir, legacy.id),
            remapCall.oldOfflineDirPrefix,
        )
        assertEquals(
            LegacyOfflineDirectoryRelocator.canonicalDirPrefix(storageDirs.offlineDownloadsDir, expectedNewId),
            remapCall.newOfflineDirPrefix,
        )
        assertEquals(listOf(legacy.id to 1_735_999_000_000L), remapper.markedCompleted)

        // Verify offline file moved atomically to target directory and old file removed
        val expectedNewDir = LegacyOfflineDirectoryRelocator.serverDir(storageDirs.offlineDownloadsDir, expectedNewId)
        val movedFile = File(expectedNewDir, oldFile.name)
        assertTrue(movedFile.exists())
        assertEquals("audio-bytes-99", movedFile.readText())
        assertFalse(oldFile.exists())

        // Verify TOFU pins transferred to newServerId and oldServerId removed
        assertTrue(tofu.hasPinForAuthority("nas.example.com", 4533))
        assertTrue(tofu.validateEndpointPinConflicts(expectedNewId, legacy.resolvedEndpoints()).isEmpty())

        // Verify legacy server removed and active server switched to new plugin server
        assertEquals(listOf(expectedNewId), serverRepo.currentServers().map { it.id })
        assertEquals(expectedNewId, serverRepo.activeServer.first()?.id)
        assertEquals(listOf(NAVIDROME_PACKAGE_ID), pluginManager.prunedPackages)
    }

    @Test
    fun clearLegacyServersDeletesOnlySubsonicServersAndSwitchesToFallback() = runTest {
        val storageDirs = createStorageDirs()
        val legacy1 = sampleMultiEndpointServer(id = "legacy-1", isActive = true)
        val legacy2 = sampleMultiEndpointServer(id = "legacy-2", isActive = false)
        val local = ServerConfig(
            id = ServerId("local:music"),
            name = "Local Music",
            primaryUrl = "content://tree/Music",
            username = "Local",
            kind = ServerKind.LOCAL_FOLDER,
            isActive = false,
        )
        val serverRepo = FakeServerRepository(listOf(legacy1 to "pw1", legacy2 to "pw2", local to null))
        val pluginManager = FakePluginManager(navidromeInstalled = false)
        val tofu = TofuCertificateRegistry().apply { updateEndpointPins(legacy1.id, legacy1.resolvedEndpoints()) }
        val remapper = RecordingRemapper()

        val coordinator = LegacySubsonicMigrationCoordinator(
            serverRepository = serverRepo,
            pluginManager = pluginManager,
            tofuCertificateRegistry = tofu,
            offlineStorageDirs = storageDirs,
            databaseRemapper = remapper,
        )

        val cleared = coordinator.clearLegacyServers().getOrThrow()
        assertEquals(2, cleared)
        assertEquals(listOf(local.id), serverRepo.currentServers().map { it.id })
        assertEquals(local.id, serverRepo.activeServer.first()?.id)
        assertFalse(tofu.hasPinForAuthority("nas.example.com", 4533))
        assertTrue(remapper.remapCalls.isEmpty())

        // Calling again when no legacy servers remain returns 0 cleanly.
        assertEquals(0, coordinator.clearLegacyServers().getOrThrow())
    }

    @Test
    fun migratesApiKeyModeAndReusesExistingInstanceIdempotently() = runTest {
        val storageDirs = createStorageDirs()
        val apiKey = "os_api_key_example_123456"
        val legacy = sampleMultiEndpointServer(
            id = "api-srv",
            isActive = false,
            authMode = AuthMode.OPEN_SUBSONIC_API_KEY,
        )
        val serverRepo = FakeServerRepository(listOf(legacy to apiKey))
        val pluginManager = FakePluginManager(navidromeInstalled = true)
        val scopeKey = "weilox.navidrome@api-srv"
        // Pre-seed existing instance to simulate retry/re-run idempotency
        pluginManager.createInstance(NAVIDROME_PACKAGE_ID, "Old Name", "api-srv", emptyMap())

        val coordinator = LegacySubsonicMigrationCoordinator(
            serverRepository = serverRepo,
            pluginManager = pluginManager,
            tofuCertificateRegistry = TofuCertificateRegistry(),
            offlineStorageDirs = storageDirs,
            databaseRemapper = RecordingRemapper(),
        )

        val outcome = coordinator.migrateServer(legacy.id)
        assertTrue(outcome is LegacyMigrationOutcome.Migrated)
        assertTrue((outcome as LegacyMigrationOutcome.Migrated).reusedExistingInstance)
        val vars = pluginManager.varsByScope[scopeKey]!!
        assertEquals("api_key", vars["authMode"])
        assertEquals(apiKey, vars["apiKey"])
        assertNull(vars["password"])
    }

    @Test
    fun mergesOfflineDirectoryWhenTargetAlreadyExistsAndRecoversPendingRelocations() = runTest {
        val storageDirs = createStorageDirs()
        val legacy = sampleMultiEndpointServer(id = "crash-srv", isActive = true)
        val newId = LegacyMigrationIdMapper.targetServerId(legacy.id)
        val oldTrack1 = writeOfflineFile(storageDirs, legacy.id, "t1", "old-track-1-bytes")
        val oldTrack2 = writeOfflineFile(storageDirs, legacy.id, "t2", "new-track-2-bytes")
        // Pre-create target directory with track 1 already verified + stale .migtmp
        val targetTrack1 = writeOfflineFile(storageDirs, newId, "t1", "old-track-1-bytes")
        val staleTemp = File(targetTrack1.parentFile, "orphan.flac.migtmp").apply { writeText("partial") }
        val serverRepo = FakeServerRepository(listOf(legacy to "pw"))
        val pluginManager = FakePluginManager(navidromeInstalled = true)
        pluginManager.createInstance(NAVIDROME_PACKAGE_ID, legacy.name, "crash-srv", emptyMap())
        val remapper = RecordingRemapper(
            pending = mutableListOf(PendingOfflineRelocation(legacy.id, newId, startedAtEpochMs = 100L)),
        )

        val coordinator = LegacySubsonicMigrationCoordinator(
            serverRepository = serverRepo,
            pluginManager = pluginManager,
            tofuCertificateRegistry = TofuCertificateRegistry(),
            offlineStorageDirs = storageDirs,
            databaseRemapper = remapper,
            clockMs = { 500L },
        )

        val recovered = coordinator.recoverPendingOfflineRelocations()
        assertEquals(1, recovered)
        assertEquals(listOf(legacy.id to 500L), remapper.markedCompleted)
        assertTrue(remapper.pending.isEmpty())
        assertTrue(targetTrack1.exists())
        assertEquals("old-track-1-bytes", targetTrack1.readText())
        val migratedTrack2 = File(targetTrack1.parentFile, oldTrack2.name)
        assertTrue(migratedTrack2.exists())
        assertEquals("new-track-2-bytes", migratedTrack2.readText())
        assertFalse(oldTrack1.exists())
        assertFalse(oldTrack2.exists())
        assertTrue(staleTemp.exists()) // unrelated temp in target untouched
        // Lingering legacy server cleaned up after crash recovery
        assertEquals(listOf(newId), serverRepo.currentServers().map { it.id })
        assertEquals(newId, serverRepo.activeServer.first()?.id)
    }

    @Test
    fun keepsLegacyServerAndOfflineFilesIntactWhenDatabaseRemapFails() = runTest {
        val storageDirs = createStorageDirs()
        val legacy = sampleMultiEndpointServer(id = "db-fail-srv", isActive = true)
        val offlineFile = writeOfflineFile(storageDirs, legacy.id, "t-fail", "keep-me")
        val serverRepo = FakeServerRepository(listOf(legacy to "pw"))
        val pluginManager = FakePluginManager(navidromeInstalled = true)
        val remapper = RecordingRemapper(failRemap = true)

        val coordinator = LegacySubsonicMigrationCoordinator(
            serverRepository = serverRepo,
            pluginManager = pluginManager,
            tofuCertificateRegistry = TofuCertificateRegistry(),
            offlineStorageDirs = storageDirs,
            databaseRemapper = remapper,
        )

        val outcome = coordinator.migrateServer(legacy.id)
        assertTrue(outcome is LegacyMigrationOutcome.Failed)
        assertEquals(LegacyMigrationStage.DATABASE_REMAP, (outcome as LegacyMigrationOutcome.Failed).stage)
        assertTrue(offlineFile.exists())
        assertEquals(listOf(legacy.id), serverRepo.currentServers().map { it.id })
        assertTrue(remapper.markedCompleted.isEmpty())
    }

    @Test
    fun offlineDirectoryDigestMatchesOfflineStorageDirsByteForByte() {
        val storageDirs = createStorageDirs()
        val serverIds = listOf(
            ServerId("simple-uuid"),
            ServerId("plugin:weilox.navidrome@home"),
            ServerId("unicode-\u4e2d\u6587-id"),
        )
        for (id in serverIds) {
            val expected = storageDirs.targetFileFor(id, "song", "flac").parentFile!!.canonicalPath
            val actual = LegacyOfflineDirectoryRelocator.serverDir(storageDirs.offlineDownloadsDir, id).canonicalPath
            assertEquals("Directory hash mismatch for $id", expected, actual)
        }
    }

    private fun createStorageDirs(): OfflineStorageDirs = OfflineStorageDirs(
        offlineDownloadsDir = tempFolder.newFolder("offline_downloads"),
        streamCacheDir = tempFolder.newFolder("stream_cache"),
    ).apply { ensureDirectoriesExist() }

    private fun writeOfflineFile(
        storageDirs: OfflineStorageDirs,
        serverId: ServerId,
        songId: String,
        content: String,
    ): File = storageDirs.targetFileFor(serverId, songId, "flac").apply {
        writeText(content)
    }

    private fun sampleMultiEndpointServer(
        id: String,
        isActive: Boolean,
        authMode: AuthMode = AuthMode.SUBSONIC_TOKEN_SALT,
    ): ServerConfig {
        val pin = List(32) { "AB" }.joinToString(":")
        val endpoints = listOf(
            ServerEndpoint(
                id = "ep-lan",
                label = "LAN",
                url = "http://192.168.1.10:4533",
                enabled = true,
                allowInsecureHttp = true,
                tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                networkScope = EndpointNetworkScope.WIFI_OR_LAN,
            ),
            ServerEndpoint(
                id = "ep-vpn",
                label = "VPN",
                url = "https://nas.example.com:4533",
                enabled = true,
                allowInsecureHttp = false,
                tlsMode = EndpointTlsMode.PINNED_SHA256,
                pinnedCertSha256 = pin,
                networkScope = EndpointNetworkScope.VPN,
            ),
        )
        return ServerConfig(
            id = ServerId(id),
            name = "Home Navidrome",
            primaryUrl = endpoints.first().url,
            fallbackUrls = listOf(endpoints[1].url),
            username = "alice",
            authMode = authMode,
            isActive = isActive,
            allowInsecureHttp = true,
            musicFolderId = "folder-7",
            endpoints = endpoints,
            routeMode = EndpointRouteMode.PREFER_PINNED,
            preferredEndpointId = "ep-vpn",
        )
    }

    private data class RemapInvocation(
        val oldServerId: ServerId,
        val newServerId: ServerId,
        val oldOfflineDirPrefix: String,
        val newOfflineDirPrefix: String,
    )

    private class RecordingRemapper(
        private val failRemap: Boolean = false,
        val pending: MutableList<PendingOfflineRelocation> = mutableListOf(),
    ) : LegacyDatabaseRemapper {
        val remapCalls = mutableListOf<RemapInvocation>()
        val markedCompleted = mutableListOf<Pair<ServerId, Long>>()

        override suspend fun remapServerId(
            oldServerId: ServerId,
            newServerId: ServerId,
            oldOfflineDirPrefix: String,
            newOfflineDirPrefix: String,
        ): Result<Unit> {
            remapCalls += RemapInvocation(oldServerId, newServerId, oldOfflineDirPrefix, newOfflineDirPrefix)
            if (failRemap) return Result.failure(IllegalStateException("Simulated DB failure"))
            return Result.success(Unit)
        }

        override suspend fun markOfflineFilesRelocated(oldServerId: ServerId, completedAtEpochMs: Long) {
            markedCompleted += oldServerId to completedAtEpochMs
            pending.removeAll { it.oldServerId == oldServerId }
        }

        override suspend fun listPendingOfflineRelocations(): List<PendingOfflineRelocation> = pending.toList()
    }

    private class FakeServerRepository(
        initial: List<Pair<ServerConfig, String?>>,
    ) : ServerRepository {
        private val configsById = LinkedHashMap<ServerId, ServerConfig>().apply {
            initial.forEach { (cfg, _) -> put(cfg.id, cfg) }
        }
        private val secretsById = LinkedHashMap<ServerId, String?>().apply {
            initial.forEach { (cfg, secret) -> put(cfg.id, secret) }
        }
        private val _servers = MutableStateFlow(configsById.values.toImmutableList())
        private val _active = MutableStateFlow(configsById.values.firstOrNull { it.isActive })

        override val servers: Flow<ImmutableList<ServerConfig>> = _servers
        override val activeServer: Flow<ServerConfig?> = _active

        fun currentServers(): List<ServerConfig> = configsById.values.toList()

        override suspend fun getDecryptedSecret(serverId: ServerId): String? = secretsById[serverId]

        override suspend fun savePluginServer(
            serverId: ServerId,
            name: String,
            activateImmediately: Boolean,
        ): Result<ServerConfig> {
            val cfg = ServerConfig(
                id = serverId,
                name = name,
                kind = ServerKind.PLUGIN,
                isActive = activateImmediately || configsById.isEmpty(),
                backgroundCatalogSyncEnabled = false,
            )
            configsById[serverId] = cfg
            if (activateImmediately) {
                setActiveServer(serverId)
            } else {
                publish()
            }
            return Result.success(cfg)
        }

        override suspend fun setActiveServer(serverId: ServerId) {
            configsById.entries.forEach { (id, cfg) ->
                configsById[id] = cfg.copy(isActive = id == serverId)
            }
            publish()
        }

        override suspend fun deleteServer(serverId: ServerId) {
            configsById.remove(serverId)
            secretsById.remove(serverId)
            publish()
        }

        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = error("unused")
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = error("unused")
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = error("unused")

        private fun publish() {
            val list = configsById.values.toImmutableList()
            _servers.value = list
            _active.value = list.firstOrNull { it.isActive }
        }
    }

    private class FakePluginManager(
        navidromeInstalled: Boolean,
    ) : PluginManager {
        private val _installedPackages = MutableStateFlow<ImmutableList<InstalledPluginPackage>>(
            if (navidromeInstalled) {
                persistentListOf(
                    InstalledPluginPackage(
                        packageId = NAVIDROME_PACKAGE_ID,
                        name = "Navidrome",
                        version = "1.0.0",
                        supportsMultiInstance = true,
                    ),
                )
            } else {
                persistentListOf()
            },
        )
        private val _installedPlugins = MutableStateFlow<ImmutableList<InstalledPlugin>>(persistentListOf())
        val varsByScope = LinkedHashMap<String, Map<String, String>>()
        val prunedPackages = mutableListOf<String>()

        override val installedPackages: StateFlow<ImmutableList<InstalledPluginPackage>> = _installedPackages
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = _installedPlugins

        override suspend fun pruneUnconfiguredGhostInstances(packageId: String): Int {
            prunedPackages += packageId
            return 0
        }

        override suspend fun createInstance(
            packageId: String,
            instanceName: String,
            instanceId: String?,
            initialUserVariables: Map<String, String>,
        ): Result<InstalledPlugin> {
            val resolvedInst = instanceId ?: "inst_1"
            val scopeKey = "$packageId@$resolvedInst"
            val plugin = InstalledPlugin(
                pluginId = scopeKey,
                serverId = ServerId.forPluginInstance(packageId, resolvedInst),
                name = instanceName,
                packageId = packageId,
                instanceId = resolvedInst,
                supportsMultiInstance = true,
            )
            _installedPlugins.value = (_installedPlugins.value + plugin).toImmutableList()
            varsByScope[scopeKey] = initialUserVariables.toMap()
            return Result.success(plugin)
        }

        override suspend fun getUserVariables(pluginId: String): Map<String, String> =
            varsByScope[pluginId].orEmpty()

        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> {
            varsByScope[pluginId] = values.toMap()
            return Result.success(PluginAuthState(loggedIn = true))
        }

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
        override suspend fun submitWebAuthCookies(pluginId: String, cookiesByDomain: Map<String, Map<String, String>>, rawCookieHeader: String?): Result<PluginAuthState> = error("unused")
        override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> = error("unused")
        override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = error("unused")
        override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> = emptyList()
        override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = Result.success(0)
    }
}
