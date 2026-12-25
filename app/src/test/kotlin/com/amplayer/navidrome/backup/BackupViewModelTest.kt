package com.amplayer.navidrome.ui.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.R
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupSectionSelection
import com.amplayer.navidrome.backup.BackupTransfer
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.network.ServerBackupEntry
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import com.amplayer.navidrome.core.source.PluginImportResult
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class BackupViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUpMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDownMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun `dismiss during PickingFile preserves export selection including local scripts and self-hosted credentials`() =
        runBlocking {
            val zipBase64 = Base64.getEncoder().encodeToString(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00))
            val endpointJson = PluginEndpointListCodec.encode(
                PluginEndpointListConfig(
                    endpoints = listOf(ServerEndpoint(id = "ep-1", label = "Home", url = "https://nas.example.com")),
                ),
            )
            val navidromePlugin = InstalledPlugin(
                pluginId = "weilox.navidrome@home",
                name = "Home NAS",
                packageId = NAVIDROME_PACKAGE_ID,
                instanceId = "home",
                supportsMultiInstance = true,
                authSpec = PluginAuthSpec(
                    userVariables = persistentListOf(
                        PluginUserVariableSpec(key = "endpoints", name = "Endpoints", type = PluginVariableType.ENDPOINT_LIST),
                        PluginUserVariableSpec(key = "username", name = "Username", type = PluginVariableType.TEXT),
                        PluginUserVariableSpec(key = "password", name = "Password", type = PluginVariableType.PASSWORD, secret = true),
                    ),
                ),
            )
            val pluginManager = FakePluginManager(
                plugins = listOf(navidromePlugin),
                manifest = listOf(
                    PluginBackupEntry(
                        pluginId = navidromePlugin.pluginId,
                        name = navidromePlugin.name,
                        packageId = NAVIDROME_PACKAGE_ID,
                        instanceId = "home",
                        instanceName = "Home NAS",
                        supportsMultiInstance = true,
                        localPackageBase64 = zipBase64,
                    ),
                ),
                varsByScope = mapOf(
                    navidromePlugin.pluginId to mapOf(
                        "endpoints" to endpointJson,
                        "username" to "alice",
                        "password" to "self_hosted_pw_123",
                    ),
                ),
            )
            val legacyServer = ServerConfig(
                id = ServerId("legacy-srv"),
                name = "Legacy NAS",
                primaryUrl = "https://legacy.example.com",
                username = "olduser",
                kind = ServerKind.SUBSONIC,
                isActive = true,
            )
            val servers = FakeServerRepository(listOf(ServerBackupEntry(legacyServer, "legacy_secret_pw")))

            withTempUiPrefs("vm_dismiss_preserves") { uiPrefs ->
                val transfer = BackupTransfer(
                    uiPreferences = uiPrefs,
                    playback = InMemoryPlaybackSettingsRepository(),
                    lyrics = InMemoryLyricsPreferencesRepository(),
                    servers = servers,
                    pluginManager = pluginManager,
                )
                val vm = BackupViewModel(
                    context = null,
                    transfer = transfer,
                    writePayloadToUri = { _, _ -> Result.success(Unit) },
                    readPayloadFromUri = { Result.failure(UnsupportedOperationException("unused")) },
                    stringProvider = { resId, args ->
                        when (resId) {
                            R.string.backup_export_notice_with_credentials -> "exported_with_creds:${args.firstOrNull()}"
                            R.string.backup_export_notice_without_credentials -> "exported_without_creds:${args.firstOrNull()}"
                            else -> "str_$resId"
                        }
                    },
                )

                vm.openExportOptions()
                val selecting = withTimeout(5_000L) {
                    vm.state.first { it is BackupState.SelectingExport } as BackupState.SelectingExport
                }
                assertTrue(selecting.counts.hasLocalOnlyPlugins)
                assertTrue(selecting.counts.hasSelfHostedPlugins)

                // User unchecks servers & localFolders, opts into BOTH local scripts AND self-hosted credentials.
                vm.updateExportSelection(
                    BackupSectionSelection(
                        appearanceAndPrefs = false,
                        audioAndHiFi = false,
                        servers = false,
                        localFolders = false,
                        plugins = true,
                        includeLocalPluginScripts = true,
                        listeningProfiles = false,
                        includeSelfHostedPluginCredentials = true,
                    ),
                )

                var suggestedName: String? = null
                vm.confirmExportSelection { suggestedName = it }
                assertEquals(BackupViewModel.DEFAULT_EXPORT_FILE_NAME, suggestedName)
                assertEquals("WeiloX_backup_v6.json", suggestedName)
                assertTrue(vm.state.value is BackupState.PickingFile)

                // Simulates WeiloMochiSheet(visible = false) hide animation firing onDismiss = model::dismiss.
                vm.dismiss()
                assertTrue(
                    "dismiss() during PickingFile must NOT cancel PickingFile or wipe pendingExportSelection",
                    vm.state.value is BackupState.PickingFile,
                )

                var writtenPayload: AmPlayerBackupPayload? = null
                vm.exportWithWriter { payload ->
                    writtenPayload = payload
                    Result.success(Unit)
                }
                val notice = withTimeout(5_000L) {
                    vm.state.first { it is BackupState.Notice } as BackupState.Notice
                }
                assertFalse(notice.isError)
                assertEquals("exported_with_creds:v6", notice.message)

                val exported = requireNotNull(writtenPayload)
                assertEquals(6, exported.schemaVersion)
                assertEquals(setOf(BackupSectionSelection.SECTION_PLUGINS), exported.includedSections)
                assertTrue("Unchecked servers must NOT be exported", exported.servers.isEmpty())
                assertEquals(zipBase64, exported.plugins.single().localPackageBase64)
                val cfg = exported.pluginInstanceConfigs.single()
                assertEquals("self_hosted_pw_123", cfg.selfHostedCredentials["password"])
                assertNotNull(cfg.endpointListJson)
            }
        }

    @Test
    fun `cancelFilePicker via null uri resets PickingFile and updateExportSelection clamps self-hosted flag`() =
        runBlocking {
            withTempUiPrefs("vm_cancel_picker") { uiPrefs ->
                val transfer = BackupTransfer(
                    uiPreferences = uiPrefs,
                    playback = InMemoryPlaybackSettingsRepository(),
                    lyrics = InMemoryLyricsPreferencesRepository(),
                    servers = FakeServerRepository(emptyList()),
                    pluginManager = FakePluginManager(),
                )
                val vm = BackupViewModel(
                    context = null,
                    transfer = transfer,
                    writePayloadToUri = { _, _ -> Result.success(Unit) },
                    readPayloadFromUri = { Result.failure(UnsupportedOperationException("unused")) },
                    stringProvider = { resId, _ -> "str_$resId" },
                )

                vm.openExportOptions()
                val selecting = withTimeout(5_000L) {
                    vm.state.first { it is BackupState.SelectingExport } as BackupState.SelectingExport
                }
                assertFalse(selecting.counts.hasSelfHostedPlugins)

                // Attempting to enable includeSelfHostedPluginCredentials when hasSelfHostedPlugins == false is clamped to false.
                vm.updateExportSelection(selecting.selection.copy(includeSelfHostedPluginCredentials = true))
                val clamped = vm.state.value as BackupState.SelectingExport
                assertFalse(clamped.selection.includeSelfHostedPluginCredentials)

                vm.confirmExportSelection { }
                assertTrue(vm.state.value is BackupState.PickingFile)

                // Null URI from cancelled SAF picker resets PickingFile -> Idle cleanly.
                vm.exportTo(null)
                assertTrue(vm.state.value is BackupState.Idle)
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

    private class InMemoryPlaybackSettingsRepository : PlaybackSettingsRepository by unusedProxy() {
        private val state = MutableStateFlow(PlaybackSettings())
        override val settings: Flow<PlaybackSettings> = state
    }

    private class InMemoryLyricsPreferencesRepository : LyricsPreferencesRepository by unusedProxy() {
        override suspend fun currentPreferences(): LyricsPreferences = LyricsPreferences()
    }

    private class FakeServerRepository(
        entries: List<ServerBackupEntry>,
    ) : ServerRepository {
        private val byId = LinkedHashMap<ServerId, ServerBackupEntry>().apply {
            entries.forEach { put(it.config.id, it) }
        }
        override val servers: Flow<ImmutableList<ServerConfig>> =
            MutableStateFlow(byId.values.map { it.config }.toImmutableList())
        override val activeServer: Flow<ServerConfig?> =
            MutableStateFlow(byId.values.firstOrNull { it.config.isActive }?.config)

        override suspend fun exportBackupServers(): List<ServerBackupEntry> = byId.values.toList()
        override suspend fun restoreBackupServers(entries: List<ServerBackupEntry>) = Unit
        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = error("unused")
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = error("unused")
        override suspend fun setActiveServer(serverId: ServerId) = Unit
        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = byId[serverId]?.credential
    }

    private class FakePluginManager(
        plugins: List<InstalledPlugin> = emptyList(),
        private val manifest: List<PluginBackupEntry> = emptyList(),
        private val varsByScope: Map<String, Map<String, String>> = emptyMap(),
    ) : PluginManager {
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> =
            MutableStateFlow(plugins.toImmutableList())

        override suspend fun getUserVariables(pluginId: String): Map<String, String> =
            varsByScope[pluginId].orEmpty()

        override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> =
            manifest.map { if (includeLocalScripts) it else it.copy(localScriptSource = null, localPackageBase64 = null) }

        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> = error("unused")
        override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> = error("unused")
        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> = error("unused")
        override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> = error("unused")
        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = error("unused")
        override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = error("unused")
        override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = error("unused")
        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> = error("unused")
        override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> = error("unused")
        override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> = error("unused")
        override suspend fun submitWebAuthCookies(pluginId: String, cookiesByDomain: Map<String, Map<String, String>>, rawCookieHeader: String?): Result<PluginAuthState> = error("unused")
        override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> = error("unused")
        override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = error("unused")
        override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = Result.success(0)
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
