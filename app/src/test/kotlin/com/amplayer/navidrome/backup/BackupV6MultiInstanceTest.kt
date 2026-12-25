package com.amplayer.navidrome.backup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.recommendations.RecommendationListenEvent
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.network.ServerBackupEntry
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.migration.NAVIDROME_PACKAGE_ID
import java.io.File
import java.lang.reflect.Proxy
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupV6MultiInstanceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `v6 deduplicates localPackageBase64 across sibling instances and strips all secrets by default`() = runBlocking {
        val zipBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00, 0x07, 0x08)
        val zipBase64 = Base64.getEncoder().encodeToString(zipBytes)
        val homePassword = "HOME_SUPER_SECRET_PASSWORD"
        val officeApiKey = "OFFICE_SUPER_SECRET_API_KEY"
        val thirdPartyCookie = "THIRD_PARTY_SECRET_COOKIE_VAL"
        val thirdPartyToken = "THIRD_PARTY_TOKEN_VAL"
        val pin = List(32) { "CC" }.joinToString(":")
        val homeEndpointJson = PluginEndpointListCodec.encode(
            PluginEndpointListConfig(
                routeMode = EndpointRouteMode.PREFER_PINNED,
                preferredEndpointId = "ep-1",
                endpoints = listOf(
                    ServerEndpoint(
                        id = "ep-1",
                        label = "Home",
                        url = "https://home.example.com:4533",
                        tlsMode = EndpointTlsMode.PINNED_SHA256,
                        pinnedCertSha256 = pin,
                        networkScope = EndpointNetworkScope.WIFI_OR_LAN,
                    ),
                ),
            ),
        )
        val officeEndpointJson = PluginEndpointListCodec.encode(
            PluginEndpointListConfig(
                endpoints = listOf(ServerEndpoint(id = "ep-o", label = "Office", url = "https://office.example.com")),
            ),
        )

        val navidromeAuthSpec = PluginAuthSpec(
            userVariables = persistentListOf(
                PluginUserVariableSpec(key = "endpoints", name = "Endpoints", type = PluginVariableType.ENDPOINT_LIST),
                PluginUserVariableSpec(key = "authMode", name = "Auth Mode", type = PluginVariableType.SELECT),
                PluginUserVariableSpec(key = "username", name = "Username", type = PluginVariableType.TEXT),
                PluginUserVariableSpec(key = "password", name = "Password", type = PluginVariableType.PASSWORD, secret = true),
                PluginUserVariableSpec(key = "apiKey", name = "API Key", type = PluginVariableType.PASSWORD, secret = true),
                PluginUserVariableSpec(key = "musicFolderId", name = "Folder", type = PluginVariableType.TEXT),
                PluginUserVariableSpec(key = "sessionCookie", name = "Cookie", type = PluginVariableType.PASSWORD, secret = true),
            ),
        )
        val thirdPartyAuthSpec = PluginAuthSpec(
            userVariables = persistentListOf(
                PluginUserVariableSpec(key = "cookie", name = "Cookie", type = PluginVariableType.PASSWORD, secret = true),
                PluginUserVariableSpec(key = "password", name = "Password", type = PluginVariableType.PASSWORD, secret = true),
            ),
        )

        val homeInst = InstalledPlugin(
            pluginId = "weilox.navidrome@home",
            name = "Home NAS",
            packageId = NAVIDROME_PACKAGE_ID,
            instanceId = "home",
            supportsMultiInstance = true,
            authSpec = navidromeAuthSpec,
        )
        val officeInst = InstalledPlugin(
            pluginId = "weilox.navidrome@office",
            name = "Office NAS",
            packageId = NAVIDROME_PACKAGE_ID,
            instanceId = "office",
            supportsMultiInstance = true,
            authSpec = navidromeAuthSpec,
        )
        val thirdParty = InstalledPlugin(
            pluginId = "thirdparty.stream",
            name = "Third Party",
            authSpec = thirdPartyAuthSpec,
        )

        val pluginManager = FakeV6PluginManager(
            plugins = listOf(homeInst, officeInst, thirdParty),
            manifest = listOf(
                PluginBackupEntry(
                    pluginId = homeInst.pluginId,
                    name = homeInst.name,
                    packageId = NAVIDROME_PACKAGE_ID,
                    instanceId = "home",
                    instanceName = "Home NAS",
                    supportsMultiInstance = true,
                    localPackageBase64 = zipBase64,
                ),
                PluginBackupEntry(
                    pluginId = officeInst.pluginId,
                    name = officeInst.name,
                    packageId = NAVIDROME_PACKAGE_ID,
                    instanceId = "office",
                    instanceName = "Office NAS",
                    supportsMultiInstance = true,
                    localPackageBase64 = zipBase64,
                ),
                PluginBackupEntry(
                    pluginId = thirdParty.pluginId,
                    name = thirdParty.name,
                ),
            ),
            varsByScope = mapOf(
                homeInst.pluginId to mapOf(
                    "endpoints" to homeEndpointJson,
                    "authMode" to "token_salt",
                    "username" to "alice",
                    "password" to homePassword,
                    "musicFolderId" to "f-1",
                    "sessionCookie" to thirdPartyCookie,
                ),
                officeInst.pluginId to mapOf(
                    "endpoints" to officeEndpointJson,
                    "authMode" to "api_key",
                    "username" to "bob",
                    "apiKey" to officeApiKey,
                ),
                thirdParty.pluginId to mapOf(
                    "cookie" to thirdPartyCookie,
                    "password" to thirdPartyToken,
                ),
            ),
        )

        withTempUiPrefs("export_v6") { uiPrefs ->
            val transfer = BackupTransfer(
                uiPreferences = uiPrefs,
                playback = InMemoryPlaybackSettingsRepository(),
                lyrics = InMemoryLyricsPreferencesRepository(),
                servers = FakeServerRepository(),
                pluginManager = pluginManager,
            )

            val counts = transfer.inspectExportCounts()
            assertEquals(2, counts.selfHostedPluginCount)
            assertTrue(counts.hasSelfHostedPlugins)

            // 1. Default export: ZERO secrets, ZERO cookies, deduplicated localPackageBase64
            val defaultPayload = transfer.snapshot(
                BackupSectionSelection.All.copy(includeLocalPluginScripts = true),
            )
            assertEquals(AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION, defaultPayload.schemaVersion)
            assertEquals(6, defaultPayload.schemaVersion)
            val defaultJson = BackupManager.encode(defaultPayload)
            assertFalse("Default export must never contain password", defaultJson.contains(homePassword))
            assertFalse("Default export must never contain apiKey", defaultJson.contains(officeApiKey))
            assertFalse("Default export must never contain cookie", defaultJson.contains(thirdPartyCookie))
            assertFalse("Default export must never contain third-party token", defaultJson.contains(thirdPartyToken))

            val navEntries = defaultPayload.plugins.filter { it.packageId == NAVIDROME_PACKAGE_ID }
            assertEquals(2, navEntries.size)
            assertEquals(zipBase64, navEntries[0].localPackageBase64)
            assertNull("Sibling instance must NOT duplicate localPackageBase64", navEntries[1].localPackageBase64)

            val homeCfg = defaultPayload.pluginInstanceConfigs.single { it.pluginId == homeInst.pluginId }
            assertTrue(homeCfg.selfHostedCredentials.isEmpty())
            assertEquals("token_salt", homeCfg.nonSecretVariables["authMode"])
            assertEquals("alice", homeCfg.nonSecretVariables["username"])
            assertEquals("f-1", homeCfg.nonSecretVariables["musicFolderId"])
            assertNotNull(homeCfg.endpointListJson)
            assertTrue(defaultPayload.pluginInstanceConfigs.none { it.pluginId == thirdParty.pluginId })

            // 2. Explicit opt-in exports ONLY self-hosted password/apiKey — NEVER cookies or third-party secrets
            val optInPayload = transfer.snapshot(
                selection = BackupSectionSelection.All.copy(
                    includeLocalPluginScripts = true,
                    includeSelfHostedPluginCredentials = true,
                ),
            )
            val optInJson = BackupManager.encode(optInPayload)
            assertTrue(optInJson.contains(homePassword))
            assertTrue(optInJson.contains(officeApiKey))
            assertFalse("Cookies must NEVER export even with opt-in", optInJson.contains(thirdPartyCookie))
            assertFalse("Third-party secrets must NEVER export even with opt-in", optInJson.contains(thirdPartyToken))
            assertFalse(optInPayload.toString().contains(homePassword))

            // 3. Round-trip decode validates v6 cleanly & v2 downgrade strips pluginInstanceConfigs
            val decodedOptIn = BackupManager.decode(optInJson).getOrThrow()
            assertEquals(2, decodedOptIn.pluginInstanceConfigs.size)
            val v2 = (BackupManager.assessV2Export(decodedOptIn) as V2ExportAssessment.Lossless).payload
            assertTrue(v2.pluginInstanceConfigs.isEmpty())
        }
    }

    @Test
    fun `v6 rejects disallowed secret keys smuggled into nonSecretVariables or selfHostedCredentials`() {
        val validEndpointJson = PluginEndpointListCodec.encode(
            PluginEndpointListConfig(endpoints = listOf(ServerEndpoint(id = "e1", url = "https://nas.example.com"))),
        )
        val badNonSecret = AmPlayerBackupPayload(
            schemaVersion = 6,
            pluginInstanceConfigs = listOf(
                BackupPluginInstanceConfig(
                    pluginId = "weilox.navidrome@home",
                    packageId = NAVIDROME_PACKAGE_ID,
                    endpointListJson = validEndpointJson,
                    nonSecretVariables = mapOf("sessionCookie" to "evil"),
                ),
            ),
        )
        assertTrue(BackupManager.decode(BackupManager.encode(badNonSecret)).isFailure)

        val badCredKey = AmPlayerBackupPayload(
            schemaVersion = 6,
            pluginInstanceConfigs = listOf(
                BackupPluginInstanceConfig(
                    pluginId = "weilox.navidrome@home",
                    packageId = NAVIDROME_PACKAGE_ID,
                    endpointListJson = validEndpointJson,
                    selfHostedCredentials = mapOf("cookie" to "evil"),
                ),
            ),
        )
        assertTrue(BackupManager.decode(BackupManager.encode(badCredKey)).isFailure)

        val credWithoutEndpoints = AmPlayerBackupPayload(
            schemaVersion = 6,
            pluginInstanceConfigs = listOf(
                BackupPluginInstanceConfig(
                    pluginId = "weilox.navidrome@home",
                    packageId = NAVIDROME_PACKAGE_ID,
                    selfHostedCredentials = mapOf("password" to "pw"),
                ),
            ),
        )
        assertTrue(BackupManager.decode(BackupManager.encode(credWithoutEndpoints)).isFailure)
    }

    @Test
    fun `restoring v5 legacy SUBSONIC backup migrates directly when Navidrome plugin is installed`() = runBlocking {
        val pin = List(32) { "DD" }.joinToString(":")
        val v5Json = """
            {
              "schemaVersion": 5,
              "exportedAtEpochMs": 1735500000000,
              "themeModeName": "OLED_BLACK",
              "servers": [{
                "id": "legacy-nas-v5",
                "name": "Legacy NAS",
                "primaryUrl": "https://legacy.example.com:4533",
                "username": "alice",
                "authModeName": "SUBSONIC_TOKEN_SALT",
                "isActive": true,
                "credential": "migrated-pass",
                "routeModeName": "LOCK_PINNED",
                "preferredEndpointId": "ep-main",
                "endpoints": [{
                  "id": "ep-main",
                  "label": "Main",
                  "url": "https://legacy.example.com:4533",
                  "enabled": true,
                  "allowInsecureHttp": false,
                  "tlsModeName": "PINNED_SHA256",
                  "pinnedCertSha256": "$pin",
                  "networkScopeName": "ANY"
                }]
              }],
              "listeningProfiles": [{
                "serverId": "legacy-nas-v5",
                "serverName": "Legacy NAS",
                "serverKindName": "SUBSONIC",
                "events": [{
                  "id": "ev-legacy-1",
                  "songId": "s-10",
                  "at": 1735500000000,
                  "heardMs": 180000,
                  "outcome": "${DailyRecommendationListenEventEntity.COMPLETED}"
                }]
              }],
              "plugins": [{
                "pluginId": "helper.plugin",
                "name": "Helper",
                "srcUrl": "https://plugins.example.com/helper.js",
                "enabled": true,
                "kind": "PRIMARY"
              }]
            }
        """.trimIndent()

        val decoded = BackupManager.decode(v5Json).getOrThrow()
        assertEquals(5, decoded.schemaVersion)
        assertEquals("v5 plugins must still decode cleanly under v6", 1, decoded.plugins.size)

        val pluginManager = FakeV6PluginManager(
            packages = listOf(
                InstalledPluginPackage(
                    packageId = NAVIDROME_PACKAGE_ID,
                    name = "Navidrome",
                    version = "1.0.0",
                    supportsMultiInstance = true,
                ),
            ),
        )
        val serverRepo = FakeServerRepository()
        val listeningStore = RecordingListeningStore()
        val tofu = TofuCertificateRegistry()

        withTempUiPrefs("restore_migrated") { uiPrefs ->
            val transfer = BackupTransfer(
                uiPreferences = uiPrefs,
                playback = InMemoryPlaybackSettingsRepository(),
                lyrics = InMemoryLyricsPreferencesRepository(),
                servers = serverRepo,
                listeningStore = listeningStore,
                pluginManager = pluginManager,
                tofuCertificateRegistry = tofu,
            )

            val summary = transfer.restore(decoded)
            val expectedPluginServerId = ServerId.forPluginInstance(NAVIDROME_PACKAGE_ID, "legacy-nas-v5")
            assertEquals(1, summary.migratedLegacySubsonicServerCount)
            assertEquals(listOf("Legacy NAS"), summary.migratedLegacySubsonicServerNames)
            assertEquals(0, summary.deferredLegacySubsonicServerCount)
            assertFalse(summary.hasDeferredLegacySubsonicServers)
            assertEquals(1, summary.restoredListeningEventCount)

            assertEquals("OLED_BLACK", uiPrefs.preferences.first().themeModeName)
            assertEquals(expectedPluginServerId, serverRepo.activeServer.first()?.id)
            assertTrue(tofu.hasPinForAuthority("legacy.example.com", 4533))
            assertEquals(
                listOf("ev-legacy-1"),
                listeningStore.eventsByServer[expectedPluginServerId].orEmpty().map { it.eventId },
            )
            assertEquals("migrated-pass", pluginManager.varsByScope["weilox.navidrome@legacy-nas-v5"]?.get("password"))
        }
    }

    @Test
    fun `restoring v5 legacy SUBSONIC backup defers legacy servers cleanly when Navidrome plugin is missing`() = runBlocking {
        val v5Json = """
            {
              "schemaVersion": 5,
              "exportedAtEpochMs": 1735500000000,
              "themeModeName": "LIGHT",
              "servers": [
                {
                  "id": "legacy-one",
                  "name": "Home NAS",
                  "primaryUrl": "https://one.example.com",
                  "username": "alice",
                  "authModeName": "SUBSONIC_TOKEN_SALT",
                  "isActive": true,
                  "credential": "pw-1"
                },
                {
                  "id": "local:music",
                  "name": "Local Music",
                  "primaryUrl": "content://com.android.externalstorage.documents/tree/primary%3AMusic",
                  "username": "Local",
                  "authModeName": "SUBSONIC_TOKEN_SALT",
                  "kindName": "LOCAL_FOLDER",
                  "isActive": false
                }
              ],
              "plugins": [{
                "pluginId": "other.plugin",
                "name": "Other Plugin",
                "srcUrl": "https://plugins.example.com/other.js",
                "enabled": true,
                "kind": "PRIMARY"
              }]
            }
        """.trimIndent()

        val decoded = BackupManager.decode(v5Json).getOrThrow()
        val pluginManager = FakeV6PluginManager()
        val serverRepo = FakeServerRepository()

        withTempUiPrefs("restore_deferred") { uiPrefs ->
            val transfer = BackupTransfer(
                uiPreferences = uiPrefs,
                playback = InMemoryPlaybackSettingsRepository(),
                lyrics = InMemoryLyricsPreferencesRepository(),
                servers = serverRepo,
                pluginManager = pluginManager,
            )

            val summary = transfer.restore(decoded)
            assertEquals(0, summary.migratedLegacySubsonicServerCount)
            assertEquals(1, summary.deferredLegacySubsonicServerCount)
            assertEquals(listOf("Home NAS"), summary.deferredLegacySubsonicServerNames)
            assertTrue(summary.hasDeferredLegacySubsonicServers)
            assertEquals(1, summary.restoredLocalFolderCount)
            assertEquals(1, summary.restoredPluginCount)

            assertEquals("LIGHT", uiPrefs.preferences.first().themeModeName)
            assertTrue(serverRepo.currentServers().none { it.isSubsonic })
            assertTrue(serverRepo.currentServers().any { it.id == ServerId("local:music") })
            assertTrue(serverRepo.currentServers().any { it.id == ServerId.forPlugin("other.plugin") })
        }
    }

    private suspend fun withTempUiPrefs(name: String, block: suspend (AppUiPreferencesRepository) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = File(tempFolder.root, "$name.preferences_pb")
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
            block(AppUiPreferencesRepository(dataStore = dataStore, context = null))
        } finally {
            scope.cancel()
        }
    }

    private class RecordingListeningStore : ListeningProfileBackupStore {
        val eventsByServer = LinkedHashMap<ServerId, MutableList<RecommendationListenEvent>>()

        override suspend fun exportListeningEvents(serverId: ServerId, nowMs: Long): List<RecommendationListenEvent> =
            eventsByServer[serverId].orEmpty()

        override suspend fun importListeningEvents(serverId: ServerId, events: List<RecommendationListenEvent>): Int {
            val list = eventsByServer.getOrPut(serverId) { mutableListOf() }
            list.addAll(events)
            return events.size
        }
    }

    private class InMemoryPlaybackSettingsRepository : PlaybackSettingsRepository by unusedProxy() {
        private val state = MutableStateFlow(PlaybackSettings())
        override val settings: Flow<PlaybackSettings> = state
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
            state.value = transform(state.value)
        }
        override suspend fun updateCacheSizeLimitMb(limitMb: Int) {
            state.value = state.value.copy(cacheSizeLimitMb = limitMb)
        }
    }

    private class InMemoryLyricsPreferencesRepository : LyricsPreferencesRepository by unusedProxy() {
        private var prefs = LyricsPreferences()
        override suspend fun currentPreferences(): LyricsPreferences = prefs
        override suspend fun setShowTranslation(show: Boolean) { prefs = prefs.copy(showTranslation = show) }
        override suspend fun setShowRomanization(show: Boolean) { prefs = prefs.copy(showRomanization = show) }
        override suspend fun setEnableLrcLib(enabled: Boolean) { prefs = prefs.copy(enableLrcLib = enabled) }
        override suspend fun setEnableAmllTtmlDb(enabled: Boolean) { prefs = prefs.copy(enableAmllTtmlDb = enabled) }
    }

    private class FakeServerRepository : ServerRepository {
        private val byId = LinkedHashMap<ServerId, ServerBackupEntry>()
        private val _servers = MutableStateFlow<ImmutableList<ServerConfig>>(persistentListOf())
        private val _active = MutableStateFlow<ServerConfig?>(null)

        override val servers: Flow<ImmutableList<ServerConfig>> = _servers
        override val activeServer: Flow<ServerConfig?> = _active

        fun currentServers(): List<ServerConfig> = byId.values.map { it.config }

        override suspend fun exportBackupServers(): List<ServerBackupEntry> = byId.values.toList()

        override suspend fun restoreBackupServers(entries: List<ServerBackupEntry>) {
            entries.forEach { byId[it.config.id] = it }
            publish()
        }

        override suspend fun savePluginServer(
            serverId: ServerId,
            name: String,
            activateImmediately: Boolean,
        ): Result<ServerConfig> {
            val cfg = ServerConfig(
                id = serverId,
                name = name,
                kind = ServerKind.PLUGIN,
                isActive = activateImmediately || byId.isEmpty(),
                backgroundCatalogSyncEnabled = false,
            )
            byId[serverId] = ServerBackupEntry(cfg, null)
            if (activateImmediately) setActiveServer(serverId) else publish()
            return Result.success(cfg)
        }

        override suspend fun setActiveServer(serverId: ServerId) {
            byId.entries.forEach { (id, entry) ->
                byId[id] = entry.copy(config = entry.config.copy(isActive = id == serverId))
            }
            publish()
        }

        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = error("unused")
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = error("unused")
        override suspend fun deleteServer(serverId: ServerId) = error("unused")
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = error("unused")
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = byId[serverId]?.credential

        private fun publish() {
            val configs = byId.values.map { it.config }.toImmutableList()
            _servers.value = configs
            _active.value = configs.firstOrNull { it.isActive }
        }
    }

    private class FakeV6PluginManager(
        plugins: List<InstalledPlugin> = emptyList(),
        packages: List<InstalledPluginPackage> = emptyList(),
        private val manifest: List<PluginBackupEntry> = emptyList(),
        varsByScope: Map<String, Map<String, String>> = emptyMap(),
    ) : PluginManager {
        private val _installedPlugins = MutableStateFlow(plugins.toImmutableList())
        private val _installedPackages = MutableStateFlow(packages.toImmutableList())
        val varsByScope = LinkedHashMap<String, Map<String, String>>(varsByScope)

        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = _installedPlugins
        override val installedPackages: StateFlow<ImmutableList<InstalledPluginPackage>> = _installedPackages

        override suspend fun createInstance(
            packageId: String,
            instanceName: String,
            instanceId: String?,
            initialUserVariables: Map<String, String>,
        ): Result<InstalledPlugin> {
            val resolvedInst = instanceId ?: "inst_1"
            val scopeKey = "$packageId@$resolvedInst"
            val created = InstalledPlugin(
                pluginId = scopeKey,
                serverId = ServerId.forPluginInstance(packageId, resolvedInst),
                name = instanceName,
                packageId = packageId,
                instanceId = resolvedInst,
                supportsMultiInstance = true,
            )
            _installedPlugins.value = (_installedPlugins.value + created).toImmutableList()
            varsByScope[scopeKey] = initialUserVariables.toMap()
            return Result.success(created)
        }

        override suspend fun getUserVariables(pluginId: String): Map<String, String> =
            varsByScope[pluginId].orEmpty()

        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> {
            varsByScope[pluginId] = values.toMap()
            return Result.success(PluginAuthState(loggedIn = true))
        }

        override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> =
            manifest.map { entry ->
                if (includeLocalScripts) entry else entry.copy(localScriptSource = null, localPackageBase64 = null)
            }

        override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> {
            val added = entries.map { entry ->
                InstalledPlugin(
                    pluginId = entry.pluginId,
                    serverId = ServerId.forPlugin(entry.pluginId),
                    name = entry.name.ifBlank { entry.pluginId },
                    srcUrl = entry.srcUrl,
                    version = entry.version,
                    kind = entry.kind,
                    enabled = entry.enabled,
                )
            }
            _installedPlugins.value = (_installedPlugins.value + added).toImmutableList()
            return Result.success(added.size)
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
    }

    companion object {
        private inline fun <reified T : Any> unusedProxy(): T = Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java),
        ) { _, method, _ ->
            error("Unexpected call to ${T::class.simpleName}.${method.name}")
        } as T
    }
}
