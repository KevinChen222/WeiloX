package com.amplayer.navidrome.automation

import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import com.amplayer.navidrome.core.automation.plugins.AdbPluginInstallCoordinator
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginInstallOptions
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSourceActivationAndPluginDevRouteTest {

    private class FakeServerRepository(initial: List<ServerConfig>) : ServerRepository {
        private val state = MutableStateFlow(initial.toImmutableList())
        var setActiveCalls: Int = 0
        var savePluginCalls: Int = 0

        override val servers: Flow<ImmutableList<ServerConfig>> = state
        override val activeServer: Flow<ServerConfig?> = state.map { list -> list.firstOrNull { it.isActive } }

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
            savePluginCalls += 1
            val entry = ServerConfig(
                id = serverId,
                name = name,
                primaryUrl = "",
                username = "",
                kind = ServerKind.PLUGIN,
                isActive = activateImmediately,
            )
            state.value = (state.value.filterNot { it.id == serverId } + entry).toImmutableList()
            return Result.success(entry)
        }

        override suspend fun setActiveServer(serverId: ServerId) {
            setActiveCalls += 1
            state.value = state.value.map { it.copy(isActive = it.id == serverId) }.toImmutableList()
        }

        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
    }

    private class FakePluginManager(initial: List<InstalledPlugin> = emptyList()) : PluginManager {
        private val _installed = MutableStateFlow<ImmutableList<InstalledPlugin>>(initial.toImmutableList())
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = _installed.asStateFlow()
        private val _pkgs = MutableStateFlow<ImmutableList<InstalledPluginPackage>>(persistentListOf())
        override val installedPackages: StateFlow<ImmutableList<InstalledPluginPackage>> = _pkgs.asStateFlow()

        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> =
            Result.failure(UnsupportedOperationException())
        override suspend fun previewPluginFromBytes(bytes: ByteArray, fileName: String?, srcUrl: String?): Result<PluginPreviewInfo> =
            Result.failure(UnsupportedOperationException())
        override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> =
            Result.failure(UnsupportedOperationException())
        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo, options: PluginInstallOptions): Result<PluginImportResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = Result.success(Unit)
        override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = Result.success(Unit)
        override suspend fun getUserVariables(pluginId: String): Map<String, String> = emptyMap()
        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> =
            Result.failure(UnsupportedOperationException())
        override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> =
            Result.failure(UnsupportedOperationException())
        override suspend fun submitWebAuthCookies(
            pluginId: String,
            cookiesByDomain: Map<String, Map<String, String>>,
            rawCookieHeader: String?,
        ): Result<PluginAuthState> = Result.success(PluginAuthState())
        override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> = Result.success(PluginAuthState())
        override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = Result.success(PluginAuthState())
        override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> = emptyList()
        override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = Result.success(0)
    }

    private class FakeUiBridge(var snapshot: UiHostSnapshot) : UiAutomationHostBridge {
        override fun currentSnapshot(): UiHostSnapshot = snapshot
        override fun listVisibleElements(): List<UiVisibleElement> = emptyList()
        override suspend fun listChildren(parentId: String, params: Map<String, String>): UiChildrenPage = UiChildrenPage()
        override suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome = UiStepExecutionOutcome(ok = true)
        override suspend fun waitForSettled(timeoutMs: Long): Boolean = true
        override suspend fun inspectTarget(targetId: String, params: Map<String, String>): UiTargetInspection = UiTargetInspection()
        override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>): UiActionExecutionOutcome =
            UiActionExecutionOutcome(ok = true)
    }

    @Test
    fun `PluginDevUriRoute parses canonical and plugins-prefixed install preview and pending routes`() {
        assertEquals(PluginDevUriRoute.Upload("req-1", false), PluginDevUriRoute.parse("/v1/install/req-1"))
        assertEquals(PluginDevUriRoute.Result("req-1", false), PluginDevUriRoute.parse("/v1/install/req-1/result"))
        assertEquals(PluginDevUriRoute.Upload("req-1", false), PluginDevUriRoute.parse("/v1/plugins/install/req-1"))
        assertEquals(PluginDevUriRoute.Result("req-1", false), PluginDevUriRoute.parse("/v1/plugins/install/req-1/result"))

        assertEquals(PluginDevUriRoute.Upload("req-2", true), PluginDevUriRoute.parse("/v1/preview/req-2"))
        assertEquals(PluginDevUriRoute.Result("req-2", true), PluginDevUriRoute.parse("/v1/preview/req-2/result"))
        assertEquals(PluginDevUriRoute.Upload("req-2", true), PluginDevUriRoute.parse("/v1/plugins/preview/req-2"))
        assertEquals(PluginDevUriRoute.Result("req-2", true), PluginDevUriRoute.parse("/v1/plugins/preview/req-2/result"))

        assertEquals(PluginDevUriRoute.PendingList, PluginDevUriRoute.parse("/v1/install/pending"))
        assertEquals(PluginDevUriRoute.PendingList, PluginDevUriRoute.parse("/v1/install/pending/"))
        assertEquals(PluginDevUriRoute.PendingList, PluginDevUriRoute.parse("/v1/plugins/install/pending"))
        assertEquals(PluginDevUriRoute.PluginExport, PluginDevUriRoute.parse("/v1/plugins/export"))

        assertNull(PluginDevUriRoute.parse("/v1/plugins/install/req-1/unknown"))
        assertNull(PluginDevUriRoute.parse("/v1/plugins/other/req-1"))
        assertNull(PluginDevUriRoute.parse("/v2/install/req-1"))
    }

    @Test
    fun `resolveWaitOrTimeoutMs honors waitMs=0 precedence and clamps bounds`() {
        assertEquals(0L, WeiloPluginDevContentProvider.resolveWaitOrTimeoutMs("0", "5000"))
        assertEquals(0L, WeiloPluginDevContentProvider.resolveWaitOrTimeoutMs("-10", null))
        assertEquals(1500L, WeiloPluginDevContentProvider.resolveWaitOrTimeoutMs("1500", null))
        assertEquals(4200L, WeiloPluginDevContentProvider.resolveWaitOrTimeoutMs(null, "4200"))
        assertEquals(
            AdbPluginInstallCoordinator.MAX_AWAIT_RESULT_TIMEOUT_MS,
            WeiloPluginDevContentProvider.resolveWaitOrTimeoutMs("999999", null),
        )
        assertEquals(
            AdbPluginInstallCoordinator.DEFAULT_AWAIT_RESULT_TIMEOUT_MS,
            WeiloPluginDevContentProvider.resolveWaitOrTimeoutMs(null, null),
        )
    }

    @Test
    fun `AppSourceActivationSpi switches sources reconciles installed plugins and respects silent mode`() = runTest {
        val localId = ServerId("local_folder:music")
        val pluginAId = ServerId("plugin:demo.alpha")
        val pluginBId = ServerId("plugin:demo.beta")
        val disabledId = ServerId("plugin:demo.disabled")

        val fakeRepo = FakeServerRepository(
            listOf(
                ServerConfig(id = localId, name = "Local", primaryUrl = "content://local/music", username = "local", kind = ServerKind.LOCAL_FOLDER, isActive = true),
                ServerConfig(id = pluginAId, name = "Alpha", primaryUrl = "", username = "", kind = ServerKind.PLUGIN, isActive = false),
            ),
        )
        val fakePlugins = FakePluginManager(
            listOf(
                InstalledPlugin(pluginId = "demo.beta", serverId = pluginBId, name = "Beta", kind = PluginKind.PRIMARY, enabled = true),
                InstalledPlugin(pluginId = "demo.disabled", serverId = disabledId, name = "Disabled", kind = PluginKind.PRIMARY, enabled = false),
            ),
        )
        var disconnectCalls = 0
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = { disconnectCalls += 1 },
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        coordinator.prepareSwitch(localId)
        val bridge = FakeUiBridge(UiHostSnapshot(revision = 5L, activeSourceId = localId.value))
        val spi = AppSourceActivationSpi(
            serverRepository = fakeRepo,
            sessionCoordinator = coordinator,
            pluginManager = fakePlugins,
            hostBridge = bridge,
            settlePollAttempts = 2,
            settlePollIntervalMs = 1L,
        )

        // Already active -> idempotent no-op.
        val same = spi.activateSource(localId.value, silent = false)
        assertTrue(same.ok)
        assertTrue(same.alreadyActive)
        assertFalse(same.switched)
        assertEquals(0, fakeRepo.setActiveCalls)

        // Switch to pluginA with silent=true: succeeds immediately even though UI bridge still shows localId.
        val silentSwitch = spi.activateSource(pluginAId.value, silent = true)
        assertTrue(silentSwitch.ok)
        assertTrue(silentSwitch.switched)
        assertTrue(silentSwitch.silent)
        assertTrue(silentSwitch.settled)
        assertEquals(localId.value, silentSwitch.previousServerId)
        assertEquals(pluginAId.value, silentSwitch.activeServerId)
        assertEquals(AppAutomationStateProvider.SERVER_KIND_PLUGIN, silentSwitch.serverKind)
        assertEquals(1, fakeRepo.setActiveCalls)
        assertTrue(disconnectCalls >= 2)

        // Switch to newly installed enabled primary pluginB (not yet in ServerRepository) -> reconciles & switches.
        val reconciledSwitch = spi.activateSource(pluginBId.value, silent = false)
        assertTrue(reconciledSwitch.ok)
        assertTrue(reconciledSwitch.switched)
        assertFalse(reconciledSwitch.settled) // UI bridge never updated, bounded wait ended cleanly without stall.
        assertEquals(1, fakeRepo.savePluginCalls)
        assertEquals(pluginBId.value, reconciledSwitch.activeServerId)

        // Disabled plugin -> NOT_FOUND.
        val disabled = spi.activateSource(disabledId.value, silent = true)
        assertFalse(disabled.ok)
        assertEquals(AutomationErrorCodes.NOT_FOUND, disabled.errorCode)

        // Unknown serverId -> NOT_FOUND.
        val unknown = spi.activateSource("plugin:nonexistent", silent = true)
        assertFalse(unknown.ok)
        assertEquals(AutomationErrorCodes.NOT_FOUND, unknown.errorCode)
    }
}
