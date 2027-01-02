package com.amplayer.navidrome.automation

import com.amplayer.navidrome.automation.plugintest.AppPluginIntegrationTestSpi
import com.amplayer.navidrome.automation.plugintest.AppPluginSelfHostedIntegrationChecks
import com.amplayer.navidrome.automation.plugintest.AppPluginTestRuntimeSpi
import com.amplayer.navidrome.core.automation.capture.DiagnosticsSessionCoordinator
import com.amplayer.navidrome.core.automation.capture.StreamingDiagnosticsZipPackager
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.plugintest.PluginIntegrationCheckRequest
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.registry.NavigationRegistry
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.EmptyAutomationHostStateProvider
import java.nio.file.Files
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.NoOpPluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalScanMode
import com.amplayer.navidrome.ui.browse.LocalScanTelemetrySnapshot
import com.amplayer.navidrome.ui.browse.LocalScanTelemetryStore
import com.amplayer.navidrome.ui.server.ServersAndOnboardingAutomationContributor
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFirstStateAndContributorTest {

    @Test
    fun `AppAutomationStateProvider exposes Local-First and multi-instance extras`() {
        var activeId: ServerId? = null
        var pluginCount = 0
        var pendingMigration = false
        var fullCatalogSync = false
        val provider = AppAutomationStateProvider(
            activeServerIdProvider = { activeId },
            sessionEpochProvider = { 3L },
            playbackStateProvider = { PlaybackUiState() },
            currentRouteProvider = { "onboarding" },
            installedPluginCountProvider = { pluginCount },
            hasPendingLegacyMigrationProvider = { pendingMigration },
            supportsFullCatalogSyncProvider = { fullCatalogSync },
        )

        val noneSnap = provider.currentHostState()
        assertEquals(AppAutomationStateProvider.SERVER_KIND_NONE, noneSnap.extras[AppAutomationStateProvider.EXTRA_SERVER_KIND])
        assertEquals("0", noneSnap.extras[AppAutomationStateProvider.EXTRA_INSTALLED_PLUGIN_COUNT])
        assertEquals("false", noneSnap.extras[AppAutomationStateProvider.EXTRA_HAS_PENDING_LEGACY_MIGRATION])
        assertEquals("false", noneSnap.extras[AppAutomationStateProvider.EXTRA_SUPPORTS_FULL_CATALOG_SYNC])
        assertNull(noneSnap.extras[AppAutomationStateProvider.EXTRA_PLUGIN_PACKAGE_ID])
        assertNull(noneSnap.extras[AppAutomationStateProvider.EXTRA_PLUGIN_INSTANCE_ID])

        activeId = ServerId.forPlugin("weilox.navidrome@home")
        pluginCount = 2
        pendingMigration = true
        fullCatalogSync = true
        val multiSnap = provider.currentHostState()
        assertEquals(AppAutomationStateProvider.SERVER_KIND_PLUGIN, multiSnap.extras[AppAutomationStateProvider.EXTRA_SERVER_KIND])
        assertEquals("weilox.navidrome", multiSnap.extras[AppAutomationStateProvider.EXTRA_PLUGIN_PACKAGE_ID])
        assertEquals("home", multiSnap.extras[AppAutomationStateProvider.EXTRA_PLUGIN_INSTANCE_ID])
        assertEquals("2", multiSnap.extras[AppAutomationStateProvider.EXTRA_INSTALLED_PLUGIN_COUNT])
        assertEquals("true", multiSnap.extras[AppAutomationStateProvider.EXTRA_HAS_PENDING_LEGACY_MIGRATION])
        assertEquals("true", multiSnap.extras[AppAutomationStateProvider.EXTRA_SUPPORTS_FULL_CATALOG_SYNC])

        activeId = ServerId("legacy-srv-1")
        val legacySnap = provider.currentHostState()
        assertEquals("legacy_subsonic", legacySnap.extras[AppAutomationStateProvider.EXTRA_SERVER_KIND])

        // Default supportsFullCatalogSyncProvider must report false for legacy_subsonic and true for local_folder.
        val defaultProvider = AppAutomationStateProvider(
            activeServerIdProvider = { activeId },
            sessionEpochProvider = { 4L },
            playbackStateProvider = { PlaybackUiState() },
            currentRouteProvider = { "home" },
        )
        assertEquals("false", defaultProvider.currentHostState().extras[AppAutomationStateProvider.EXTRA_SUPPORTS_FULL_CATALOG_SYNC])
        activeId = ServerId("local:music")
        assertEquals("true", defaultProvider.currentHostState().extras[AppAutomationStateProvider.EXTRA_SUPPORTS_FULL_CATALOG_SYNC])

        // Local scan telemetry extras expose initial defaults and updated scan metrics
        LocalScanTelemetryStore.resetForTesting()
        val emptyTelemetry = defaultProvider.currentHostState().extras
        assertEquals(LocalScanTelemetrySnapshot.MODE_NONE, emptyTelemetry[AppAutomationStateProvider.EXTRA_LAST_LOCAL_SCAN_MODE])
        assertEquals("0", emptyTelemetry[AppAutomationStateProvider.EXTRA_LAST_LOCAL_SCAN_DURATION_MS])
        assertEquals("0", emptyTelemetry[AppAutomationStateProvider.EXTRA_LAST_LOCAL_SCAN_PARSED_FILES])
        assertEquals("0", emptyTelemetry[AppAutomationStateProvider.EXTRA_LAST_LOCAL_SCAN_SKIPPED_FILES])
        assertEquals("0", emptyTelemetry[AppAutomationStateProvider.EXTRA_LAST_LOCAL_SCAN_REMOVED_FILES])

        LocalScanTelemetryStore.record(
            LocalFolderScanSummary(
                songCount = 120,
                albumCount = 12,
                artistCount = 8,
                changed = true,
                mode = LocalScanMode.INCREMENTAL,
                durationMs = 42L,
                parsedFiles = 3,
                skippedFiles = 117,
                removedFiles = 1,
            ),
        )
        val recorded = defaultProvider.currentHostState().extras
        assertEquals("incremental", recorded[AppAutomationStateProvider.EXTRA_LAST_LOCAL_SCAN_MODE])
        assertEquals("42", recorded[AppAutomationStateProvider.EXTRA_LAST_LOCAL_SCAN_DURATION_MS])
        assertEquals("3", recorded[AppAutomationStateProvider.EXTRA_LAST_LOCAL_SCAN_PARSED_FILES])
        assertEquals("117", recorded[AppAutomationStateProvider.EXTRA_LAST_LOCAL_SCAN_SKIPPED_FILES])
        assertEquals("1", recorded[AppAutomationStateProvider.EXTRA_LAST_LOCAL_SCAN_REMOVED_FILES])
        LocalScanTelemetryStore.resetForTesting()
    }

    @Test
    fun `ServersAndOnboardingAutomationContributor registers all Local-First targets edges and mutation protections`() {
        val contributor = ServersAndOnboardingAutomationContributor()
        val targets = TargetRegistry.createForTesting(setOf(contributor))
        val nav = NavigationRegistry.createForTesting(setOf(contributor))

        val requiredTargets = listOf(
            "onboarding.root",
            "onboarding.local_folder",
            "onboarding.import_plugin",
            "onboarding.add_plugin_instance",
            "servers.manage.list",
            "servers.manage.shares",
            "servers.legacy_migration.banner",
            "servers.legacy_migration.action",
            "servers.add_chooser.local_folder",
            "servers.add_chooser.plugin_instance",
            "servers.endpoints.section",
            "servers.plugin.add_instance",
            "servers.plugin.instance_create.dialog",
            "servers.plugin.detail.rename_instance",
            "servers.plugin.detail.delete_instance",
            "servers.plugin.variables.endpoints",
            "servers.plugin.auth.sheet",
            "servers.plugin.auth.qr.pane",
            "servers.plugin.auth.web.pane",
            "servers.shares.sheet",
            "servers.local.folders.card",
            "servers.local.folders.rescan",
            "servers.local.folders.full_rescan",
            "servers.quick_switcher.trigger",
        )
        for (id in requiredTargets) {
            assertTrue("Expected target '$id'", targets.isKnownTarget(id))
        }

        val settingsContributor = SettingsAutomationContributor()
        val settingsTargets = TargetRegistry.createForTesting(setOf(settingsContributor))
        val settingsNav = NavigationRegistry.createForTesting(setOf(settingsContributor))
        assertTrue(settingsTargets.isKnownTarget(SettingsAutomationContributor.TARGET_LOCAL_SCANNER_INCREMENTAL_RESCAN))
        assertTrue(settingsTargets.isKnownTarget(SettingsAutomationContributor.TARGET_LOCAL_SCANNER_FULL_RESCAN))
        assertTrue(settingsNav.hasEdge(SettingsAutomationContributor.TARGET_LOCAL_SCANNER_INCREMENTAL_RESCAN))
        assertTrue(settingsNav.hasEdge(SettingsAutomationContributor.TARGET_LOCAL_SCANNER_FULL_RESCAN))

        val protectedTargets = listOf(
            "servers.legacy_migration.action",
            "servers.legacy.delete",
            "servers.plugin.detail.auth",
            "servers.plugin.detail.delete_instance",
            "servers.plugin.detail.uninstall",
            "servers.plugin.auth.sheet",
            "servers.plugin.auth.qr.pane",
            "servers.plugin.auth.web.pane",
            "servers.plugin.variables.secret_field",
            "servers.plugin.variables.save",
        )
        for (id in protectedTargets) {
            assertTrue("Target '$id' must be protectedFromMutation", targets.findTarget(id)!!.protectedFromMutation)
        }

        assertTrue(nav.hasEdge("servers.manage.list"))
        assertTrue(nav.hasEdge("servers.shares.sheet"))
        assertTrue(nav.hasEdge("servers.plugin.detail.screen"))
    }

    @Test
    fun `AppPluginTestRuntimeSpi and AppPluginIntegrationTestSpi support multi-instance scopeKey and self-hosted checks`() = runTest {
        val homePlugin = InstalledPlugin(
            pluginId = "weilox.navidrome@home",
            serverId = ServerId.forPlugin("weilox.navidrome@home"),
            name = "Home Navidrome",
            version = "1.0.0",
            packageId = "weilox.navidrome",
            instanceId = "home",
            supportsMultiInstance = true,
            networkPolicy = PluginNetworkPolicy(allowPrivateNetwork = true),
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsFullCatalogSync = true,
                supportsScrobble = true,
            ),
        )
        val officePlugin = homePlugin.copy(
            pluginId = "weilox.navidrome@office",
            serverId = ServerId.forPlugin("weilox.navidrome@office"),
            name = "Office Navidrome",
            instanceId = "office",
        )
        val installedFlow = MutableStateFlow(persistentListOf(homePlugin, officePlugin))
        val authRevisionFlow = MutableStateFlow(1L)
        val fakeManager = Proxy.newProxyInstance(
            PluginManager::class.java.classLoader,
            arrayOf(PluginManager::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getInstalledPlugins" -> installedFlow
                "getAuthRevision" -> authRevisionFlow
                "getUserVariables" -> emptyMap<String, String>()
                else -> null
            }
        } as PluginManager

        val clock = MonotonicClock { 5_000L }
        val runtimeSpi = AppPluginTestRuntimeSpi(
            pluginManager = fakeManager,
            sourceRegistry = null,
            streamUrlResolver = null,
            lyricsResolver = null,
            drmLicenseResolver = null,
            rateLimitInspector = NoOpPluginRateLimitInspector,
            diagnosticLogger = NoOpPluginDiagnosticLogger,
            runtimeBridge = null,
            clock = clock,
        )

        val list = runtimeSpi.listInstalledPlugins()
        assertEquals(2, list.size)
        assertEquals("weilox.navidrome", list[0].packageId)
        assertEquals("home", list[0].instanceId)
        assertTrue(list[0].supportsMultiInstance)

        // Lookup by both scopeKey and canonical serverId
        val byScope = runtimeSpi.inspectPlugin("weilox.navidrome@home")
        val byServerId = runtimeSpi.inspectPlugin("plugin:weilox.navidrome@office")
        assertNotNull(byScope)
        assertNotNull(byServerId)
        assertEquals("home", byScope!!.instanceId)
        assertTrue(byScope.supportsFullCatalogSync)
        assertTrue(byScope.supportsScrobble)
        assertTrue(byScope.allowPrivateNetwork)
        assertEquals("office", byServerId!!.instanceId)

        // Self-hosted integration checks run cleanly without UI browse scopes
        val sm = AdbAutomationSessionManager(clock)
        val guard = AutomationLifecycleGuard(sm, clock)
        val reg = AutomationRequestRegistry.createForTesting(clock, sm)
        val engine = UiAutomationEngine.createForTesting(sm, guard, reg, null, clock)
        val diagDir = Files.createTempDirectory("local-first-diag").toFile()
        val diag = DiagnosticsSessionCoordinator.createForTesting(
            sessionManager = sm,
            lifecycleGuard = guard,
            requestRegistry = reg,
            uiEngine = engine,
            zipPackager = StreamingDiagnosticsZipPackager.createForTesting(diagDir, clock),
            clock = clock,
        )
        val playback = Proxy.newProxyInstance(
            PlaybackController::class.java.classLoader,
            arrayOf(PlaybackController::class.java),
        ) { _, method, _ ->
            if (method.name == "getPlaybackState") MutableStateFlow(PlaybackUiState()) else null
        } as PlaybackController

        val integrationSpi = AppPluginIntegrationTestSpi(
            uiAutomationEngine = engine,
            diagnosticsCoordinator = diag,
            hostStateProvider = EmptyAutomationHostStateProvider,
            playbackController = playback,
            clock = clock,
            pluginManager = fakeManager,
            sourceRegistry = null,
        )

        val isoRes = integrationSpi.runIntegrationCheck(
            PluginIntegrationCheckRequest(
                requestId = "r1",
                runId = "run1",
                stepId = "s1",
                pluginId = "weilox.navidrome@home",
                serverId = "plugin:weilox.navidrome@home",
                checkKind = AppPluginSelfHostedIntegrationChecks.CHECK_MULTI_INSTANCE_ISOLATION,
            ),
        )
        assertTrue(isoRes.ok)
        assertTrue(isoRes.uiConsistent)

        val tofuRes = integrationSpi.runIntegrationCheck(
            PluginIntegrationCheckRequest(
                requestId = "r2",
                runId = "run1",
                stepId = "s2",
                pluginId = "weilox.navidrome@home",
                serverId = "plugin:weilox.navidrome@home",
                checkKind = AppPluginSelfHostedIntegrationChecks.CHECK_TOFU_PIN_ENFORCEMENT,
            ),
        )
        assertTrue(tofuRes.ok)

        val privacyRes = integrationSpi.runIntegrationCheck(
            PluginIntegrationCheckRequest(
                requestId = "r3",
                runId = "run1",
                stepId = "s3",
                pluginId = "weilox.navidrome@home",
                serverId = "plugin:weilox.navidrome@home",
                checkKind = AppPluginSelfHostedIntegrationChecks.CHECK_PLAYLIST_PRIVACY_LOCK,
            ),
        )
        assertTrue(privacyRes.ok)
        assertFalse(isoRes.observations.isEmpty())
        diagDir.deleteRecursively()
    }
}
