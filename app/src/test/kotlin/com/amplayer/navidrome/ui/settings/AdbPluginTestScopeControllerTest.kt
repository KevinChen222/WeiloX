package com.amplayer.navidrome.ui.settings

import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthConfig
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.session.PREAUTH_FORBIDDEN_SCOPES
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginKind
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AdbPluginTestScopeControllerTest {

    private var elapsedMs: Long = 10_000L
    private var wallEpochMs: Long = 1_750_000_000_000L
    private lateinit var tempDir: File
    private lateinit var preAuthStore: AdbPreAuthStore
    private lateinit var sessionManager: AdbAutomationSessionManager
    private lateinit var lifecycleGuard: AutomationLifecycleGuard
    private lateinit var preAuthSessionController: AdbPreAuthSessionController
    private lateinit var controller: AdbPluginTestScopeController

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("adb_plugin_test_scope_ui_test").toFile()
        val storageFile = File(tempDir, AdbPreAuthStore.FILE_NAME)
        preAuthStore = AdbPreAuthStore(storageFile = storageFile, wallClockMs = { wallEpochMs })
        sessionManager = AdbAutomationSessionManager(clock = MonotonicClock { elapsedMs })
        lifecycleGuard = AutomationLifecycleGuard(sessionManager, MonotonicClock { elapsedMs })
        lifecycleGuard.onForegroundChanged(true)
        lifecycleGuard.onWindowFocusChanged(true)
        lifecycleGuard.onKeyguardLockedChanged(false)
        lifecycleGuard.onInteractiveChanged(true)
        preAuthSessionController = AdbPreAuthSessionController.createForTesting(
            preAuthStore = preAuthStore,
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            wallClockMs = { wallEpochMs },
        )
        controller = AdbPluginTestScopeController(
            sessionManager = sessionManager,
            preAuthStore = preAuthStore,
            preAuthSessionController = preAuthSessionController,
        )
    }

    @Test
    fun `live plugin test scopes default to off and toggle independently only while session is active`() {
        val inactiveState = controller.buildState(
            snapshot = sessionManager.currentSnapshot(),
            preAuthConfig = preAuthStore.currentConfig(),
            installedPlugins = samplePlugins(),
        )
        assertFalse(inactiveState.sessionActive)
        assertFalse(inactiveState.liveReadEnabled)
        assertFalse(inactiveState.livePlaybackEnabled)
        assertFalse(controller.setLiveScopeEnabled(AdbAutomationScope.PLUGIN_TEST_READ, true))
        assertFalse(controller.setLiveScopeEnabled(AdbAutomationScope.PLUGIN_TEST_PLAYBACK, true))

        sessionManager.startSession(
            scopes = setOf(AdbAutomationScope.UI_READ_NAV),
            ttlMs = 15 * 60_000L,
        )
        val initialActive = controller.buildState(
            snapshot = sessionManager.currentSnapshot(),
            preAuthConfig = preAuthStore.currentConfig(),
            installedPlugins = samplePlugins(),
        )
        assertTrue(initialActive.sessionActive)
        assertFalse(initialActive.liveReadEnabled)
        assertFalse(initialActive.livePlaybackEnabled)

        assertTrue(controller.setLiveScopeEnabled(AdbAutomationScope.PLUGIN_TEST_READ, true))
        val afterReadOn = controller.buildState(
            snapshot = sessionManager.currentSnapshot(),
            preAuthConfig = preAuthStore.currentConfig(),
            installedPlugins = samplePlugins(),
        )
        assertTrue(afterReadOn.liveReadEnabled)
        assertFalse(afterReadOn.livePlaybackEnabled)

        assertTrue(controller.setLiveScopeEnabled(AdbAutomationScope.PLUGIN_TEST_PLAYBACK, true))
        val afterBothOn = controller.buildState(
            snapshot = sessionManager.currentSnapshot(),
            preAuthConfig = preAuthStore.currentConfig(),
            installedPlugins = samplePlugins(),
        )
        assertTrue(afterBothOn.liveReadEnabled)
        assertTrue(afterBothOn.livePlaybackEnabled)

        assertTrue(controller.setLiveScopeEnabled(AdbAutomationScope.PLUGIN_TEST_READ, false))
        val afterReadOff = controller.buildState(
            snapshot = sessionManager.currentSnapshot(),
            preAuthConfig = preAuthStore.currentConfig(),
            installedPlugins = samplePlugins(),
        )
        assertFalse(afterReadOff.liveReadEnabled)
        assertTrue(afterReadOff.livePlaybackEnabled)
    }

    @Test
    fun `pre-auth allows PLUGIN_TEST_READ and strictly rejects PLUGIN_TEST_PLAYBACK and write scopes`() {
        assertTrue(controller.isScopeAllowedForPreAuth(AdbAutomationScope.PLUGIN_TEST_READ))
        assertTrue(controller.setPreAuthScopeEnabled(AdbAutomationScope.PLUGIN_TEST_READ, true))
        assertTrue(AdbAutomationScope.PLUGIN_TEST_READ in preAuthStore.currentConfig().resolvedAllowedScopes())

        val forbidden = setOf(
            AdbAutomationScope.PLUGIN_TEST_PLAYBACK,
            AdbAutomationScope.PLAYLIST_WRITE,
            AdbAutomationScope.PLAYLIST_NAV,
            AdbAutomationScope.MCP_LOOPBACK,
        )
        assertEquals(PREAUTH_FORBIDDEN_SCOPES, forbidden)

        for (scope in forbidden) {
            assertFalse("Expected $scope to be rejected for pre-auth", controller.isScopeAllowedForPreAuth(scope))
            assertFalse("Expected toggling $scope on for pre-auth to fail", controller.setPreAuthScopeEnabled(scope, true))
            assertFalse(
                "Expected $scope never to be persisted in preAuthStore",
                scope in preAuthStore.currentConfig().resolvedAllowedScopes(),
            )
        }

        val taintedConfig = AdbPreAuthConfig(
            enabled = true,
            allowedScopes = setOf(
                AdbAutomationScope.PLUGIN_TEST_READ.wireName,
                AdbAutomationScope.PLUGIN_TEST_PLAYBACK.wireName,
                AdbAutomationScope.PLAYLIST_WRITE.wireName,
            ),
        )
        val builtState = controller.buildState(
            snapshot = sessionManager.currentSnapshot(),
            preAuthConfig = taintedConfig,
            installedPlugins = emptyList(),
        )
        assertTrue(builtState.preAuthReadEnabled)
        assertFalse(builtState.livePlaybackEnabled)

        assertTrue(controller.setPreAuthScopeEnabled(AdbAutomationScope.PLUGIN_TEST_READ, false))
        assertFalse(AdbAutomationScope.PLUGIN_TEST_READ in preAuthStore.currentConfig().resolvedAllowedScopes())
    }

    @Test
    fun `per-plugin test allowlist adds revokes and updates live pre-auth session ceiling immediately`() {
        preAuthStore.setEnabled(true)
        assertTrue(controller.setPreAuthScopeEnabled(AdbAutomationScope.PLUGIN_TEST_READ, true))
        assertFalse(controller.addPreAuthorizedPluginTestId("   "))
        assertTrue(controller.addPreAuthorizedPluginTestId("  mf_demo  "))
        assertTrue(controller.addPreAuthorizedPluginTestId("lx_enhancer_1"))

        val stateAfterAdd = controller.buildState(
            snapshot = sessionManager.currentSnapshot(),
            preAuthConfig = preAuthStore.currentConfig(),
            installedPlugins = samplePlugins(),
        )
        assertEquals(listOf("lx_enhancer_1", "mf_demo"), stateAfterAdd.allowedPluginTestIds)
        assertEquals(listOf("qq_demo"), stateAfterAdd.addableCandidates.map { it.pluginId })
        assertEquals("MusicFree Demo (mf_demo)", stateAfterAdd.resolveAllowedChipLabel("mf_demo"))
        assertEquals("lx_enhancer_1", stateAfterAdd.resolveAllowedChipLabel("lx_enhancer_1"))

        val startResult = preAuthSessionController.startSessionViaAdb(
            requestedScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
        )
        assertTrue(startResult is com.amplayer.navidrome.core.automation.session.AdbSessionControlResult.Success)
        assertTrue(preAuthSessionController.isPluginTestReadAuthorized("mf_demo"))
        assertTrue(preAuthSessionController.isPluginTestReadAuthorized("lx_enhancer_1"))
        assertFalse(preAuthSessionController.isPluginTestReadAuthorized("qq_demo"))

        assertTrue(controller.removePreAuthorizedPluginTestId("mf_demo"))
        assertFalse(preAuthSessionController.isPluginTestReadAuthorized("mf_demo"))
        assertTrue(preAuthSessionController.isPluginTestReadAuthorized("lx_enhancer_1"))

        val stateAfterRemove = controller.buildState(
            snapshot = sessionManager.currentSnapshot(),
            preAuthConfig = preAuthStore.currentConfig(),
            installedPlugins = samplePlugins(),
        )
        assertEquals(listOf("lx_enhancer_1"), stateAfterRemove.allowedPluginTestIds)
        assertEquals(listOf("mf_demo", "qq_demo"), stateAfterRemove.addableCandidates.map { it.pluginId })
    }

    @Test
    fun `revokeAutoStartAuthorization clears allowedPluginTestIds and ends active session`() {
        preAuthStore.setEnabled(true)
        assertTrue(controller.setPreAuthScopeEnabled(AdbAutomationScope.PLUGIN_TEST_READ, true))
        assertTrue(controller.addPreAuthorizedPluginTestId("mf_demo"))
        preAuthSessionController.startSessionViaAdb(
            requestedScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
        )
        assertTrue(sessionManager.isSessionActive())
        assertEquals(setOf("mf_demo"), preAuthStore.currentConfig().allowedPluginTestIds)

        assertTrue(controller.revokeAutoStartAuthorization())
        assertFalse(sessionManager.isSessionActive())
        assertFalse(preAuthStore.currentConfig().enabled)
        assertTrue(preAuthStore.currentConfig().allowedPluginTestIds.isEmpty())
        assertFalse(preAuthSessionController.isPluginTestReadAuthorized("mf_demo"))
    }

    @Test
    fun `all plugin test UI targets and tags are protected by SelfElevationGuard`() {
        val readOnlyTargets = listOf(
            ADB_PLUGIN_TEST_REGION_TARGET_ID,
            ADB_PLUGIN_TEST_ALLOWLIST_TARGET_ID,
        )
        for (target in readOnlyTargets) {
            assertTrue(
                "Expected read-only target '$target' to allow read inspection",
                SelfElevationGuard.checkReadTarget(target).allowed,
            )
        }

        val protectedControls = readOnlyTargets + listOf(
            ADB_PLUGIN_TEST_READ_LIVE_TAG,
            ADB_PLUGIN_TEST_PLAYBACK_LIVE_TAG,
            ADB_PLUGIN_TEST_READ_PREAUTH_TAG,
            ADB_PLUGIN_TEST_ALLOWLIST_BLOCK_TAG,
            ADB_PLUGIN_TEST_LIVE_ONLY_NOTICE_TAG,
            adbPluginTestAllowedChipTag("mf_demo"),
            adbPluginTestAddChipTag("mf_demo"),
        )
        for (target in protectedControls) {
            val clickResult = SelfElevationGuard.checkAction(action = "click", target = target)
            assertFalse("Expected click on '$target' to be blocked", clickResult.allowed)
            assertEquals(SelfElevationGuard.ERROR_CODE_SELF_ELEVATION_FORBIDDEN, clickResult.errorCode)

            val toggleResult = SelfElevationGuard.checkAction(action = "toggle", target = target)
            assertFalse("Expected toggle on '$target' to be blocked", toggleResult.allowed)
            assertEquals(SelfElevationGuard.ERROR_CODE_SELF_ELEVATION_FORBIDDEN, toggleResult.errorCode)
        }
    }

    private fun samplePlugins(): List<InstalledPlugin> = listOf(
        InstalledPlugin(
            pluginId = "mf_demo",
            serverId = ServerId("plugin:mf_demo"),
            name = "MusicFree Demo",
            kind = PluginKind.PRIMARY,
        ),
        InstalledPlugin(
            pluginId = "qq_demo",
            serverId = ServerId("plugin:qq_demo"),
            name = "QQ Demo",
            kind = PluginKind.PRIMARY,
        ),
        InstalledPlugin(
            pluginId = "lx_enhancer_1",
            serverId = ServerId("plugin:lx_enhancer_1"),
            name = "lx_enhancer_1",
            kind = PluginKind.LX_ENHANCER,
        ),
    )
}
