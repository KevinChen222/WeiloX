package com.amplayer.navidrome.automation.streaming

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.BackupSectionSelection
import com.amplayer.navidrome.backup.BackupTransfer
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.network.ServerBackupEntry
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.network.normalizeAndValidateServerBackup
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AdbBackupStreamingExporterTest {

    @Test
    fun exportEnforcesSessionAndDiagnosticsScope() = withTestFixture { fixture ->
        // 1. Inactive session rejected
        try {
            fixture.exporter.exportBackupJson(emptyMap())
            fail("Expected SecurityException for inactive session")
        } catch (e: SecurityException) {
            assertTrue(e.message.orEmpty().contains("session_inactive"))
        }

        // 2. ui_read_nav-only session rejected
        fixture.sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV))
        try {
            fixture.exporter.exportBackupJson(emptyMap())
            fail("Expected SecurityException for missing diagnostics scope")
        } catch (e: SecurityException) {
            assertTrue(e.message.orEmpty().contains("scope_denied"))
        }

        // 3. Session with diagnostics scope succeeds
        fixture.sessionManager.startSession(
            setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.DIAGNOSTICS),
        )
        val json = fixture.exporter.exportBackupJson(emptyMap())
        assertTrue(BackupManager.decode(json).isSuccess)
    }

    @Test
    fun exportRespectsSectionFilteringIncludeLocalScriptsAndIgnoresLegacyListeningSection() = withTestFixture { fixture ->
        fixture.sessionManager.startSession(setOf(AdbAutomationScope.DIAGNOSTICS))

        // 1. Plugins only with include_local_scripts=false (default) + legacy `listening` ignored cleanly
        val noScriptsJson = fixture.exporter.exportBackupJson(
            mapOf(
                "sections" to "plugins,listening",
                "include_local_scripts" to "false",
            ),
        )
        val noScriptsPayload = BackupManager.decode(noScriptsJson).getOrThrow()
        assertEquals(setOf(BackupSectionSelection.SECTION_PLUGINS), noScriptsPayload.includedSections)
        assertEquals(2, noScriptsPayload.plugins.size)
        assertTrue(noScriptsPayload.plugins.all { it.localScriptSource == null && it.localPackageBase64 == null })
        assertZeroSecretsInJson(noScriptsJson, fixture.secrets)

        // 2. Plugins only with include_local_scripts=true embeds local script & zip bodies, STILL zero secrets
        val withScriptsJson = fixture.exporter.exportBackupJson(
            mapOf(
                "sections" to "plugins,listening_profiles",
                "include_local_scripts" to "true",
            ),
        )
        val withScriptsPayload = BackupManager.decode(withScriptsJson).getOrThrow()
        val exportedZipPlugin = withScriptsPayload.plugins.single { it.pluginId == "weilox.navidrome@home" }
        val exportedJsPlugin = withScriptsPayload.plugins.single { it.pluginId == "local.custom" }
        assertNotNull(exportedZipPlugin.localPackageBase64)
        assertNotNull(exportedJsPlugin.localScriptSource)
        assertTrue(PluginZipExtractor.isZipBytes(Base64.getDecoder().decode(exportedZipPlugin.localPackageBase64)))
        assertZeroSecretsInJson(withScriptsJson, fixture.secrets)

        // 3. Self-hosted plugin non-secret endpoint config & username preserved, selfHostedCredentials stripped
        val instanceCfg = withScriptsPayload.pluginInstanceConfigs.single()
        assertEquals("weilox.navidrome@home", instanceCfg.pluginId)
        assertTrue(instanceCfg.selfHostedCredentials.isEmpty())
        assertEquals("alice", instanceCfg.nonSecretVariables["username"])
        assertEquals("token", instanceCfg.nonSecretVariables["authMode"])
        assertNotNull(instanceCfg.endpointListJson)

        // 4. Streaming via OutputStream writes identical bytes
        val options = fixture.exporter.validateExportRequest(mapOf("sections" to "appearance_and_prefs,audio_and_hifi"))
        val baos = ByteArrayOutputStream()
        val byteCount = fixture.exporter.streamBackupJson(options, baos)
        assertEquals(baos.size(), byteCount)
        val streamedPayload = BackupManager.decode(baos.toString(Charsets.UTF_8.name())).getOrThrow()
        assertEquals("OLED_BLACK", streamedPayload.themeModeName)
        assertEquals(ReplayGainMode.ALBUM.name, streamedPayload.replayGainModeName)
        assertTrue(streamedPayload.plugins.isEmpty())
        assertZeroSecretsInJson(baos.toString(Charsets.UTF_8.name()), fixture.secrets)
    }

    @Test
    fun exportWithAllOrServersNeverCallsSubsonicCredentialExportAndLeaksZeroSecrets() = withTestFixture { fixture ->
        fixture.sessionManager.startSession(setOf(AdbAutomationScope.DIAGNOSTICS))

        val allJson = fixture.exporter.exportBackupJson(mapOf("sections" to "all", "include_local_scripts" to "true"))
        assertZeroSecretsInJson(allJson, fixture.secrets)
        assertEquals("Subsonic credential store must never be read during ADB export", 0, fixture.serverRepo.exportBackupCalls)
        val decodedAll = BackupManager.decode(allJson).getOrThrow()
        assertTrue(decodedAll.servers.none { it.kindName == ServerKind.SUBSONIC.name })
        assertTrue(decodedAll.servers.any { it.id == "local:flac" })

        val serversOnlyJson = fixture.exporter.exportBackupJson(mapOf("sections" to "servers"))
        assertZeroSecretsInJson(serversOnlyJson, fixture.secrets)
        assertEquals(0, fixture.serverRepo.exportBackupCalls)
        val decodedServersOnly = BackupManager.decode(serversOnlyJson).getOrThrow()
        assertTrue(decodedServersOnly.servers.isEmpty())
    }

    @Test
    fun sectionParserRejectsUnknownSectionsAndListeningOnly() = withTestFixture { fixture ->
        fixture.sessionManager.startSession(setOf(AdbAutomationScope.DIAGNOSTICS))
        try {
            fixture.exporter.validateExportRequest(mapOf("sections" to "bogus_section"))
            fail("Expected IllegalArgumentException for unknown section")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("invalid_backup_section"))
        }

        try {
            fixture.exporter.validateExportRequest(mapOf("sections" to "listening"))
            fail("Expected IllegalArgumentException for listening-only section")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("no_active_backup_sections"))
        }
    }

    private fun assertZeroSecretsInJson(json: String, secrets: List<String>) {
        for (secret in secrets) {
            assertFalse("Secret '$secret' leaked into exported backup JSON", json.contains(secret))
        }
        assertNull("Credential JSON key must not hold a value", Regex("\"credential\"\\s*:\\s*\"[^\"]+\"").find(json))
    }

    private data class ExportTestFixture(
        val sessionManager: AdbAutomationSessionManager,
        val serverRepo: FakeServerRepo,
        val exporter: AdbBackupStreamingExporter,
        val secrets: List<String>,
    )

    private fun withTestFixture(block: suspend (ExportTestFixture) -> Unit) = runBlocking {
        val tempFile = File.createTempFile("adb-backup-export-test-", ".preferences_pb")
        tempFile.delete()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) { tempFile }
            val uiPrefs = AppUiPreferencesRepository(dataStore = dataStore, context = null)
            uiPrefs.setThemeModeName("OLED_BLACK")

            val playbackRepo = FakePlaybackRepo(
                PlaybackSettings(
                    wifiProfile = TranscodeProfile(AudioFormat.FLAC, 0),
                    replayGainMode = ReplayGainMode.ALBUM,
                    crossfadeDurationSec = 4,
                ),
            )
            val lyricsRepo = FakeLyricsRepo()

            val subsonicPassword = "SUBSONIC_TOP_SECRET_PASSWORD_12345"
            val pluginPassword = "NAVIDROME_PLUGIN_PASSWORD_67890"
            val pluginApiKey = "NAVIDROME_PLUGIN_APIKEY_ABCDE"
            val pluginCookie = "SESSION_COOKIE_SECRET_XYZ987"
            val pluginToken = "REFRESH_TOKEN_SECRET_LMN654"
            val envStorageSecret = "ENV_STORAGE_SECRET_QWE321"

            val serverRepo = FakeServerRepo(
                listOf(
                    ServerBackupEntry(
                        config = ServerConfig(
                            id = ServerId("legacy-nas"),
                            name = "Legacy Subsonic",
                            primaryUrl = "https://nas.example.com:4533",
                            username = "alice",
                            kind = ServerKind.SUBSONIC,
                            isActive = true,
                        ),
                        credential = subsonicPassword,
                    ),
                    ServerBackupEntry(
                        config = ServerConfig(
                            id = ServerId("local:flac"),
                            name = "Local FLAC",
                            primaryUrl = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
                            username = "local",
                            kind = ServerKind.LOCAL_FOLDER,
                            isActive = false,
                        ),
                        credential = null,
                    ),
                ),
            )

            val navidromeZipBytes = PluginZipExtractor.packPackageFilesToZipBytes(
                manifestRawJson = """{"schemaVersion":1,"id":"weilox.navidrome","name":"Navidrome","version":"1.0.0","entry":"index.js","supportsMultiInstance":true}""",
                modules = mapOf("index.js" to "module.exports = { platform: 'Navidrome', version: '1.0.0' };"),
                locales = emptyMap(),
            )
            val endpointJson = PluginEndpointListCodec.encode(
                PluginEndpointListConfig(
                    routeMode = EndpointRouteMode.AUTO,
                    endpoints = listOf(
                        ServerEndpoint(
                            id = "ep-lan",
                            label = "LAN",
                            url = "https://navidrome.example.com:4533",
                            enabled = true,
                            tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                        ),
                    ),
                ),
            )

            val pluginManager = FakePluginManagerForExport(
                plugins = listOf(
                    InstalledPlugin(
                        pluginId = "weilox.navidrome@home",
                        packageId = "weilox.navidrome",
                        instanceId = "home",
                        supportsMultiInstance = true,
                        name = "Home Navidrome",
                        version = "1.0.0",
                        packageFormat = PluginPackageFormat.ZIP_PACKAGE,
                        authSpec = PluginAuthSpec(
                            userVariables = persistentListOf(
                                PluginUserVariableSpec(key = "endpoints", name = "Endpoints", type = PluginVariableType.ENDPOINT_LIST),
                                PluginUserVariableSpec(key = "username", name = "Username", type = PluginVariableType.TEXT),
                                PluginUserVariableSpec(key = "authMode", name = "Auth Mode", type = PluginVariableType.TEXT),
                                PluginUserVariableSpec(key = "password", name = "Password", type = PluginVariableType.PASSWORD, secret = true),
                                PluginUserVariableSpec(key = "apiKey", name = "API Key", type = PluginVariableType.PASSWORD, secret = true),
                                PluginUserVariableSpec(key = "cookie", name = "Cookie", type = PluginVariableType.TEXT, secret = false),
                                PluginUserVariableSpec(key = "accessToken", name = "Token", type = PluginVariableType.TEXT, secret = false),
                                PluginUserVariableSpec(key = "env.storage", name = "Env Storage", type = PluginVariableType.TEXT, secret = false),
                            ),
                        ),
                    ),
                    InstalledPlugin(
                        pluginId = "local.custom",
                        packageId = "local.custom",
                        name = "Local Custom JS",
                        version = "0.2.0",
                        packageFormat = PluginPackageFormat.SINGLE_JS,
                    ),
                ),
                userVarsByPlugin = mapOf(
                    "weilox.navidrome@home" to mapOf(
                        "endpoints" to endpointJson,
                        "username" to "alice",
                        "authMode" to "token",
                        "password" to pluginPassword,
                        "apiKey" to pluginApiKey,
                        "cookie" to pluginCookie,
                        "accessToken" to pluginToken,
                        "env.storage" to envStorageSecret,
                    ),
                ),
                zipBase64ByPlugin = mapOf(
                    "weilox.navidrome@home" to Base64.getEncoder().encodeToString(navidromeZipBytes),
                ),
                jsSourceByPlugin = mapOf(
                    "local.custom" to "module.exports = { platform: 'local-custom', version: '0.2.0' };",
                ),
            )

            val transfer = BackupTransfer(
                uiPreferences = uiPrefs,
                playback = playbackRepo,
                lyrics = lyricsRepo,
                servers = serverRepo,
                nowMsProvider = { 1_750_000_000_000L },
                pluginManager = pluginManager,
            )

            var clockMs = 10_000L
            val sessionManager = AdbAutomationSessionManager(MonotonicClock { clockMs })
            val exporter = AdbBackupStreamingExporter(
                backupTransfer = transfer,
                sessionManager = sessionManager,
            )

            block(
                ExportTestFixture(
                    sessionManager = sessionManager,
                    serverRepo = serverRepo,
                    exporter = exporter,
                    secrets = listOf(
                        subsonicPassword,
                        pluginPassword,
                        pluginApiKey,
                        pluginCookie,
                        pluginToken,
                        envStorageSecret,
                    ),
                ),
            )
        } finally {
            scope.cancel()
            tempFile.delete()
        }
    }

    internal class FakePlaybackRepo(initial: PlaybackSettings = PlaybackSettings()) : PlaybackSettingsRepository {
        private val state = MutableStateFlow(initial)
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

    internal class FakeLyricsRepo(initial: LyricsPreferences = LyricsPreferences()) : LyricsPreferencesRepository {
        private val state = MutableStateFlow(initial)
        override val preferences: Flow<LyricsPreferences> = state
        override suspend fun currentPreferences(): LyricsPreferences = state.value
        override suspend fun setEnableLrcLib(enabled: Boolean) = state.update { it.copy(enableLrcLib = enabled) }
        override suspend fun setEnableAmllTtmlDb(enabled: Boolean) = state.update { it.copy(enableAmllTtmlDb = enabled) }
        override suspend fun setShowTranslation(show: Boolean) = state.update { it.copy(showTranslation = show) }
        override suspend fun setShowRomanization(show: Boolean) = state.update { it.copy(showRomanization = show) }
        override suspend fun setInactiveLineBlurEnabled(enabled: Boolean) = state.update { it.copy(inactiveLineBlurEnabled = enabled) }
        override suspend fun setKeepScreenOn(enabled: Boolean) = state.update { it.copy(keepScreenOn = enabled) }
    }

    internal class FakeServerRepo(initial: List<ServerBackupEntry> = emptyList()) : ServerRepository {
        private val entries = LinkedHashMap<ServerId, ServerBackupEntry>().apply {
            initial.forEach { put(it.config.id, it) }
        }
        var exportBackupCalls: Int = 0
            private set
        private val _servers = MutableStateFlow(entries.values.map { it.config }.toImmutableList())
        private val _active = MutableStateFlow(entries.values.firstOrNull { it.config.isActive }?.config)
        override val servers: Flow<ImmutableList<ServerConfig>> = _servers
        override val activeServer: Flow<ServerConfig?> = _active
        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = error("unused")
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = error("unused")
        override suspend fun savePluginServer(serverId: ServerId, name: String, activateImmediately: Boolean): Result<ServerConfig> {
            val cfg = ServerConfig(id = serverId, name = name, primaryUrl = "", username = "", kind = ServerKind.PLUGIN, isActive = activateImmediately)
            entries[serverId] = ServerBackupEntry(cfg, null)
            publish()
            return Result.success(cfg)
        }
        override suspend fun setActiveServer(serverId: ServerId) {
            entries.replaceAll { id, entry -> entry.copy(config = entry.config.copy(isActive = id == serverId)) }
            publish()
        }
        override suspend fun deleteServer(serverId: ServerId) {
            entries.remove(serverId)
            publish()
        }
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = entries[serverId]?.credential
        override suspend fun exportBackupServers(): List<ServerBackupEntry> {
            exportBackupCalls++
            return entries.values.toList()
        }
        override suspend fun restoreBackupServers(entries: List<ServerBackupEntry>) {
            val validated = normalizeAndValidateServerBackup(entries)
            for (entry in validated) {
                this.entries[entry.config.id] = entry
            }
            publish()
        }
        private fun publish() {
            val list = entries.values.map { it.config }.toImmutableList()
            _servers.value = list
            _active.value = list.firstOrNull { it.isActive }
        }
    }

    internal open class FakePluginManagerForExport(
        plugins: List<InstalledPlugin>,
        private val userVarsByPlugin: Map<String, Map<String, String>> = emptyMap(),
        private val zipBase64ByPlugin: Map<String, String> = emptyMap(),
        private val jsSourceByPlugin: Map<String, String> = emptyMap(),
    ) : PluginManager {
        private val _installed = MutableStateFlow<ImmutableList<InstalledPlugin>>(plugins.toImmutableList())
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = _installed
        override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> = error("unused")
        override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> = error("unused")
        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> = error("unused")
        override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> = error("unused")
        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = Result.success(Unit)
        override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = Result.success(Unit)
        override suspend fun getUserVariables(pluginId: String): Map<String, String> = userVarsByPlugin[pluginId].orEmpty()
        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> = Result.success(PluginAuthState())
        override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> = error("unused")
        override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> = error("unused")
        override suspend fun submitWebAuthCookies(pluginId: String, cookiesByDomain: Map<String, Map<String, String>>, rawCookieHeader: String?): Result<PluginAuthState> = Result.success(PluginAuthState())
        override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> = Result.success(PluginAuthState())
        override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = Result.success(PluginAuthState())
        override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> =
            _installed.value.map { plugin ->
                PluginBackupEntry(
                    pluginId = plugin.pluginId,
                    name = plugin.name,
                    srcUrl = plugin.srcUrl,
                    version = plugin.version,
                    enabled = plugin.enabled,
                    kind = plugin.kind,
                    packageId = plugin.packageId.takeIf { plugin.isMultiInstance },
                    instanceId = plugin.instanceId,
                    instanceName = plugin.name.takeIf { plugin.instanceId != null },
                    supportsMultiInstance = plugin.supportsMultiInstance,
                    localPackageBase64 = if (includeLocalScripts) zipBase64ByPlugin[plugin.pluginId] else null,
                    localScriptSource = if (includeLocalScripts) jsSourceByPlugin[plugin.pluginId] else null,
                )
            }
        override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = Result.success(entries.size)
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }
}
