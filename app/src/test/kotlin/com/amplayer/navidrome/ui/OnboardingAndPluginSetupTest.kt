package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginInstallOptions
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrAuthSpec
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.ui.home.PluginHomeEmptyDisplayKind
import com.amplayer.navidrome.ui.home.resolvePluginHomeEmptyDisplayKind
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginImportOutcome
import com.amplayer.navidrome.ui.plugin.PluginServerSyncBridge
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.plugin.PluginUiError
import com.amplayer.navidrome.ui.plugin.preferredSetupTab
import com.amplayer.navidrome.ui.plugin.requiresConfiguration
import com.amplayer.navidrome.ui.plugin.requiresMandatorySetupBeforeActivation
import com.amplayer.navidrome.ui.server.ServersAndOnboardingAutomationContributor
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingAndPluginSetupTest {

    @Test
    fun `shell session stage prevents cold-start onboarding flash before DataStore settles`() {
        assertEquals(
            ShellSessionStage.LOADING,
            resolveShellSessionStage(isSessionReady = false, activeServerId = null),
        )
        assertEquals(
            ShellSessionStage.ONBOARDING,
            resolveShellSessionStage(isSessionReady = true, activeServerId = null),
        )
        assertEquals(
            ShellSessionStage.SIGNED_IN,
            resolveShellSessionStage(isSessionReady = false, activeServerId = ServerId("local:music")),
        )
        assertEquals(
            ShellSessionStage.SIGNED_IN,
            resolveShellSessionStage(isSessionReady = true, activeServerId = ServerId.forPlugin("weilox.navidrome@home")),
        )
    }

    @Test
    fun `plugin setup requirements distinguish self-hosted config plugins from guest-capable online plugins`() {
        val navidrome = InstalledPlugin(
            pluginId = "weilox.navidrome@inst_1234",
            name = "Home NAS",
            packageId = "weilox.navidrome",
            instanceId = "inst_1234",
            supportsMultiInstance = true,
            authSpec = PluginAuthSpec(
                userVariables = persistentListOf(
                    PluginUserVariableSpec(key = "endpoints", name = "Endpoints", type = PluginVariableType.ENDPOINT_LIST),
                ),
            ),
            authState = PluginAuthState(loggedIn = false),
        )
        assertTrue(navidrome.requiresConfiguration())
        assertTrue(navidrome.requiresMandatorySetupBeforeActivation())
        assertEquals(PluginAuthTab.VARIABLES, navidrome.preferredSetupTab())

        val tokenOnlyPlugin = InstalledPlugin(
            pluginId = "custom.token",
            name = "Token Source",
            authSpec = PluginAuthSpec(
                userVariables = persistentListOf(
                    PluginUserVariableSpec(key = "token", name = "API Token", secret = true),
                ),
            ),
            authState = PluginAuthState(loggedIn = false),
        )
        assertTrue(tokenOnlyPlugin.requiresConfiguration())
        assertTrue(tokenOnlyPlugin.requiresMandatorySetupBeforeActivation())
        assertEquals(PluginAuthTab.VARIABLES, tokenOnlyPlugin.preferredSetupTab())

        val guestCapableOnline = InstalledPlugin(
            pluginId = "online.stream",
            name = "Online Stream",
            authSpec = PluginAuthSpec(qrAuth = PluginQrAuthSpec()),
            authState = PluginAuthState(loggedIn = false),
        )
        assertFalse(guestCapableOnline.requiresConfiguration())
        assertFalse(guestCapableOnline.requiresMandatorySetupBeforeActivation())
    }

    @Test
    fun `plugin home empty state shows configure CTA for unconfigured or logged-out plugins instead of Ready to Explore`() {
        assertEquals(
            PluginHomeEmptyDisplayKind.SETUP_OR_SIGN_IN,
            resolvePluginHomeEmptyDisplayKind(
                homeError = null,
                needsConfiguration = true,
                needsSignIn = false,
                canOpenPluginAuth = true,
            ),
        )
        assertEquals(
            PluginHomeEmptyDisplayKind.SETUP_OR_SIGN_IN,
            resolvePluginHomeEmptyDisplayKind(
                homeError = null,
                needsConfiguration = false,
                needsSignIn = true,
                canOpenPluginAuth = true,
            ),
        )
        assertEquals(
            PluginHomeEmptyDisplayKind.READY_EMPTY,
            resolvePluginHomeEmptyDisplayKind(
                homeError = null,
                needsConfiguration = false,
                needsSignIn = false,
                canOpenPluginAuth = true,
            ),
        )
        assertEquals(
            PluginHomeEmptyDisplayKind.ERROR,
            resolvePluginHomeEmptyDisplayKind(
                homeError = PluginUiError("Network failed"),
                needsConfiguration = true,
                needsSignIn = true,
                canOpenPluginAuth = true,
            ),
        )
    }

    @Test
    fun `automation contributor registers onboarding settings, home configure, switcher manage, and legacy upgrade targets`() {
        val targets = TargetRegistry.createForTesting(setOf(ServersAndOnboardingAutomationContributor()))

        val newTargets = listOf(
            "onboarding.open_settings",
            "home.plugin.configure",
            "servers.quick_switcher.manage",
            "servers.legacy_upgrade.banner",
            "servers.legacy_upgrade.backup",
            "servers.legacy_upgrade.clear",
        )
        for (id in newTargets) {
            assertTrue("Missing automation target '$id'", targets.isKnownTarget(id))
        }
        assertTrue(
            "Destructive clear action must be protectedFromMutation",
            targets.findTarget("servers.legacy_upgrade.clear")!!.protectedFromMutation,
        )
        assertFalse(
            "Onboarding settings button must be actionable",
            targets.findTarget("onboarding.open_settings")!!.protectedFromMutation,
        )
    }

    @Test
    fun `confirmPendingImport does not activate unconfigured multi-instance ghost and emits package for instance dialog`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val ghost = InstalledPlugin(
                pluginId = "weilox.navidrome@inst_abcd1234",
                name = "Navidrome / OpenSubsonic",
                version = "1.0.0",
                packageId = "weilox.navidrome",
                instanceId = "inst_abcd1234",
                supportsMultiInstance = true,
                authSpec = PluginAuthSpec(
                    userVariables = persistentListOf(
                        PluginUserVariableSpec(key = "endpoints", name = "Endpoints", type = PluginVariableType.ENDPOINT_LIST),
                    ),
                ),
                authState = PluginAuthState(loggedIn = false),
            )
            val pkg = InstalledPluginPackage(
                packageId = "weilox.navidrome",
                name = "Navidrome / OpenSubsonic",
                version = "1.0.0",
                supportsMultiInstance = true,
                kind = PluginKind.PRIMARY,
            )
            val preview = PluginPreviewInfo(
                pluginId = "weilox.navidrome",
                name = "Navidrome / OpenSubsonic",
                version = "1.0.0",
                kind = PluginKind.PRIMARY,
                authSpec = ghost.authSpec,
                sourceCode = "module.exports = {};",
                sha256Digest = "sha",
                supportsMultiInstance = true,
            )
            val fakeManager = FakeOnboardingPluginManager(preview = preview, installedOnConfirm = ghost, installedPkg = pkg)
            val savedServerCalls = mutableListOf<Pair<ServerId, Boolean>>()
            val serversFlow = MutableStateFlow<ImmutableList<ServerConfig>>(persistentListOf())
            val activeServerFlow = MutableStateFlow<ServerConfig?>(null)
            val fakeServerRepo = createFakeServerRepo(serversFlow, activeServerFlow, savedServerCalls)
            val vm = createPluginViewModel(fakeManager, fakeServerRepo, dispatcher)

            vm.previewLocalPluginBytes(readBytes = { Result.success("bytes".toByteArray()) })
            advanceUntilIdle()
            assertNotNull(vm.importState.value.pendingPreview)

            var outcome: PluginImportOutcome? = null
            vm.confirmPendingImport(activateIfFirstSource = true, onImportOutcome = { outcome = it })
            advanceUntilIdle()

            val resolvedOutcome = outcome
            assertNotNull(resolvedOutcome)
            assertEquals("weilox.navidrome", resolvedOutcome!!.multiInstancePackage?.packageId)
            assertTrue(resolvedOutcome.requiresSetup)
            assertEquals(listOf("weilox.navidrome@inst_abcd1234"), fakeManager.deletedInstances)
            assertTrue("Must never save/activate blank ghost multi-instance placeholder", savedServerCalls.isEmpty())
            assertNull(activeServerFlow.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `confirmPendingImport defers activation for single-instance mandatory-config plugins until configured`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val authSpec = PluginAuthSpec(
                userVariables = persistentListOf(
                    PluginUserVariableSpec(key = "apiKey", name = "API Key", secret = true),
                ),
            )
            val installed = InstalledPlugin(
                pluginId = "selfhosted.single",
                name = "Self-Hosted Single",
                version = "1.0.0",
                authSpec = authSpec,
                authState = PluginAuthState(loggedIn = false),
            )
            val preview = PluginPreviewInfo(
                pluginId = "selfhosted.single",
                name = "Self-Hosted Single",
                version = "1.0.0",
                kind = PluginKind.PRIMARY,
                authSpec = authSpec,
                sourceCode = "module.exports = {};",
                sha256Digest = "sha2",
                supportsMultiInstance = false,
            )
            val fakeManager = FakeOnboardingPluginManager(preview = preview, installedOnConfirm = installed, installedPkg = null)
            val savedServerCalls = mutableListOf<Pair<ServerId, Boolean>>()
            val serversFlow = MutableStateFlow<ImmutableList<ServerConfig>>(persistentListOf())
            val activeServerFlow = MutableStateFlow<ServerConfig?>(null)
            val fakeServerRepo = createFakeServerRepo(serversFlow, activeServerFlow, savedServerCalls)
            val vm = createPluginViewModel(fakeManager, fakeServerRepo, dispatcher)

            vm.previewLocalPluginBytes(readBytes = { Result.success("bytes".toByteArray()) })
            advanceUntilIdle()
            var outcome: PluginImportOutcome? = null
            vm.confirmPendingImport(activateIfFirstSource = true, onImportOutcome = { outcome = it })
            advanceUntilIdle()

            val resolvedOutcome = outcome
            assertNotNull(resolvedOutcome)
            assertNull(resolvedOutcome!!.multiInstancePackage)
            assertTrue(resolvedOutcome.requiresSetup)
            assertEquals(PluginAuthTab.VARIABLES, resolvedOutcome.preferredSetupTab)
            assertEquals(listOf(installed.serverId to false), savedServerCalls)
            assertNull("Must not activate unconfigured plugin before setup", activeServerFlow.value)

            // Once user completes setup, activatePluginServer activates cleanly
            vm.activatePluginServer(installed)
            advanceUntilIdle()
            assertEquals(installed.serverId, activeServerFlow.value?.id)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `confirmPendingImport returns multiInstancePackage even when package-only placeholder has enabled=false and createdInstance=false`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val authSpec = PluginAuthSpec(
                userVariables = persistentListOf(
                    PluginUserVariableSpec(key = "endpoints", name = "Endpoints", type = PluginVariableType.ENDPOINT_LIST),
                ),
            )
            val packageOnlyPlaceholder = InstalledPlugin(
                pluginId = "weilox.navidrome",
                name = "Navidrome / OpenSubsonic",
                version = "1.0.0",
                enabled = false,
                packageId = "weilox.navidrome",
                instanceId = null,
                supportsMultiInstance = true,
                authSpec = authSpec,
                authState = PluginAuthState(loggedIn = false),
            )
            val pkg = InstalledPluginPackage(
                packageId = "weilox.navidrome",
                name = "Navidrome / OpenSubsonic",
                version = "1.0.0",
                supportsMultiInstance = true,
                kind = PluginKind.PRIMARY,
                authSpec = authSpec,
            )
            val preview = PluginPreviewInfo(
                pluginId = "weilox.navidrome",
                name = "Navidrome / OpenSubsonic",
                version = "1.0.0",
                kind = PluginKind.PRIMARY,
                authSpec = authSpec,
                sourceCode = "module.exports = {};",
                sha256Digest = "sha-pkg-only",
                supportsMultiInstance = true,
            )
            val fakeManager = FakeOnboardingPluginManager(
                preview = preview,
                installedOnConfirm = packageOnlyPlaceholder,
                installedPkg = pkg,
                createdInstanceOnConfirm = false,
            )
            val savedServerCalls = mutableListOf<Pair<ServerId, Boolean>>()
            val serversFlow = MutableStateFlow<ImmutableList<ServerConfig>>(persistentListOf())
            val activeServerFlow = MutableStateFlow<ServerConfig?>(null)
            val fakeServerRepo = createFakeServerRepo(serversFlow, activeServerFlow, savedServerCalls)
            val vm = createPluginViewModel(fakeManager, fakeServerRepo, dispatcher)

            vm.previewLocalPluginBytes(readBytes = { Result.success("bytes".toByteArray()) })
            advanceUntilIdle()

            var outcome: PluginImportOutcome? = null
            vm.confirmPendingImport(activateIfFirstSource = true, onImportOutcome = { outcome = it })
            advanceUntilIdle()

            val resolved = outcome
            assertNotNull("Multi-instance package-only import must emit outcome", resolved)
            assertEquals("weilox.navidrome", resolved!!.multiInstancePackage?.packageId)
            assertTrue("Multi-instance import must require setup", resolved.requiresSetup)
            assertEquals(PluginAuthTab.VARIABLES, resolved.preferredSetupTab)
            assertTrue("Package-only install creates 0 instances so deleteInstance must not run", fakeManager.deletedInstances.isEmpty())
            assertTrue("Must not register placeholder in ServerRepository", savedServerCalls.isEmpty())
            assertNull("Onboarding must remain active (activeServer == null)", activeServerFlow.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `createPluginInstance from onboarding with activateIfFirstSource=false keeps activeServer null until activatePluginServer`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val authSpec = PluginAuthSpec(
                userVariables = persistentListOf(
                    PluginUserVariableSpec(key = "endpoints", name = "Endpoints", type = PluginVariableType.ENDPOINT_LIST),
                ),
            )
            val pkg = InstalledPluginPackage(
                packageId = "weilox.navidrome",
                name = "Navidrome / OpenSubsonic",
                version = "1.0.0",
                supportsMultiInstance = true,
                kind = PluginKind.PRIMARY,
                authSpec = authSpec,
            )
            val preview = PluginPreviewInfo(
                pluginId = "weilox.navidrome",
                name = "Navidrome / OpenSubsonic",
                version = "1.0.0",
                kind = PluginKind.PRIMARY,
                authSpec = authSpec,
                sourceCode = "module.exports = {};",
                sha256Digest = "sha-inst",
                supportsMultiInstance = true,
            )
            val placeholder = InstalledPlugin(
                pluginId = "weilox.navidrome",
                name = "Navidrome / OpenSubsonic",
                enabled = false,
                packageId = "weilox.navidrome",
                supportsMultiInstance = true,
                authSpec = authSpec,
            )
            val fakeManager = FakeOnboardingPluginManager(
                preview = preview,
                installedOnConfirm = placeholder,
                installedPkg = pkg,
                createdInstanceOnConfirm = false,
            )
            val savedServerCalls = mutableListOf<Pair<ServerId, Boolean>>()
            val serversFlow = MutableStateFlow<ImmutableList<ServerConfig>>(persistentListOf())
            val activeServerFlow = MutableStateFlow<ServerConfig?>(null)
            val fakeServerRepo = createFakeServerRepo(serversFlow, activeServerFlow, savedServerCalls)
            val vm = createPluginViewModel(fakeManager, fakeServerRepo, dispatcher)
            val syncBridge = PluginServerSyncBridge(
                pluginManager = fakeManager,
                serverRepository = fakeServerRepo,
                sessionCoordinator = ServerSessionCoordinator(
                    disconnectAllConnections = {},
                    stopLocalWatching = {},
                    currentPlaybackServerId = { null },
                    stopAndClearPlaybackQueue = {},
                ),
            )

            var createdPlugin: InstalledPlugin? = null
            vm.createPluginInstance(
                packageId = "weilox.navidrome",
                instanceName = "Home Lab",
                activateIfFirstSource = false,
                onCreated = { createdPlugin = it },
            )
            advanceUntilIdle()

            val created = createdPlugin
            assertNotNull(created)
            assertEquals("Home Lab", created!!.name)
            // Even when PluginServerSyncBridge reconciles the newly created instance immediately,
            // activeServer must stay null so Onboarding stays mounted while PluginAuthSheet opens.
            syncBridge.reconcile(fakeManager.installedPlugins.value)
            assertEquals(1, serversFlow.value.size)
            assertFalse(serversFlow.value.single().isActive)
            assertNull("Onboarding must not unmount before PluginAuthSheet setup completes", activeServerFlow.value)

            // Once user finishes configuring in PluginAuthSheet, activatePluginServer activates and enters Home.
            vm.activatePluginServer(created)
            advanceUntilIdle()
            assertEquals(created.serverId, activeServerFlow.value?.id)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun createFakeServerRepo(
        serversFlow: MutableStateFlow<ImmutableList<ServerConfig>>,
        activeServerFlow: MutableStateFlow<ServerConfig?>,
        savedCalls: MutableList<Pair<ServerId, Boolean>>,
    ): ServerRepository = Proxy.newProxyInstance(
        ServerRepository::class.java.classLoader,
        arrayOf(ServerRepository::class.java),
    ) { _, method, args ->
        when {
            method.name == "getServers" -> serversFlow
            method.name == "getActiveServer" -> activeServerFlow
            method.name.startsWith("savePluginServer") -> {
                val id = when (val raw = args[0]) {
                    is ServerId -> raw
                    is String -> ServerId(raw)
                    else -> error("Unexpected serverId arg: $raw")
                }
                val name = args[1] as String
                val activate = args[2] as Boolean
                savedCalls += id to activate
                val cfg = ServerConfig(id = id, name = name, primaryUrl = "", username = "", kind = ServerKind.PLUGIN, isActive = activate)
                serversFlow.value = persistentListOf(cfg)
                if (activate) activeServerFlow.value = cfg
                cfg
            }
            else -> null
        }
    } as ServerRepository

    private fun createPluginViewModel(
        manager: PluginManager,
        serverRepo: ServerRepository,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): PluginSourceViewModel {
        val fakeLibRepo = Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader,
            arrayOf(LibraryRepository::class.java),
        ) { _, _, _ -> null } as LibraryRepository
        return PluginSourceViewModel(
            pluginManager = manager,
            serverRepository = serverRepo,
            libraryRepository = fakeLibRepo,
            sessionCoordinator = ServerSessionCoordinator(
                disconnectAllConnections = {},
                stopLocalWatching = {},
                currentPlaybackServerId = { null },
                stopAndClearPlaybackQueue = {},
            ),
            readUriBytes = { Result.success(ByteArray(0)) },
            getString = { id, _ -> id.toString() },
            ioDispatcher = dispatcher,
        )
    }

    private class FakeOnboardingPluginManager(
        private val preview: PluginPreviewInfo,
        private val installedOnConfirm: InstalledPlugin,
        private val installedPkg: InstalledPluginPackage?,
        private val createdInstanceOnConfirm: Boolean = true,
    ) : PluginManager {
        private val plugins = MutableStateFlow<ImmutableList<InstalledPlugin>>(persistentListOf())
        private val packages = MutableStateFlow<ImmutableList<InstalledPluginPackage>>(persistentListOf())
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = plugins
        override val installedPackages: StateFlow<ImmutableList<InstalledPluginPackage>> = packages

        val deletedInstances = mutableListOf<String>()

        override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> =
            Result.success(preview)

        override suspend fun previewPluginFromBytes(bytes: ByteArray, fileName: String?, srcUrl: String?): Result<PluginPreviewInfo> =
            Result.success(preview)

        override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> =
            Result.success(preview)

        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> =
            confirmInstallPlugin(preview, PluginInstallOptions())

        override suspend fun confirmInstallPlugin(
            preview: PluginPreviewInfo,
            options: PluginInstallOptions,
        ): Result<PluginImportResult> {
            installedPkg?.let { packages.value = persistentListOf(it) }
            if (createdInstanceOnConfirm) {
                plugins.value = persistentListOf(installedOnConfirm)
            }
            return Result.success(
                PluginImportResult(
                    plugin = installedOnConfirm,
                    replacedExisting = false,
                    installedPackage = installedPkg,
                    createdInstance = createdInstanceOnConfirm,
                ),
            )
        }

        override suspend fun createInstance(
            packageId: String,
            instanceName: String,
            instanceId: String?,
            initialUserVariables: Map<String, String>,
        ): Result<InstalledPlugin> {
            val resolvedInstanceId = instanceId ?: "inst_homelab"
            val scopeKey = "$packageId@$resolvedInstanceId"
            val created = InstalledPlugin(
                pluginId = scopeKey,
                serverId = ServerId.forPlugin(scopeKey),
                name = instanceName,
                version = installedPkg?.version ?: "1.0.0",
                enabled = true,
                packageId = packageId,
                instanceId = resolvedInstanceId,
                supportsMultiInstance = true,
                authSpec = installedPkg?.authSpec ?: preview.authSpec,
                authState = PluginAuthState(loggedIn = false),
            )
            plugins.value = persistentListOf(created)
            return Result.success(created)
        }

        override suspend fun deleteInstance(instanceScopeKey: String): Result<Unit> {
            deletedInstances += instanceScopeKey
            plugins.value = persistentListOf()
            return Result.success(Unit)
        }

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
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }
}
