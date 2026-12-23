package com.amplayer.navidrome.core.automation

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.AdbSessionControlResult
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.session.PlaylistScopeOperation
import com.amplayer.navidrome.core.automation.session.PreAuthExpiryPreset
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AdbPreAuthSessionControllerTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private class FakeMonotonicClock(var nowMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    private class Fixture(
        rootDir: File,
        var wallMs: Long = 1_000_000L,
    ) {
        val monoClock = FakeMonotonicClock()
        val store = AdbPreAuthStore(
            storageFile = File(rootDir, AdbPreAuthStore.FILE_NAME),
            wallClockMs = { wallMs },
        )
        val sessionManager = AdbAutomationSessionManager(monoClock)
        val lifecycleGuard = AutomationLifecycleGuard(sessionManager, monoClock)
        val controller = AdbPreAuthSessionController.createForTesting(
            preAuthStore = store,
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            wallClockMs = { wallMs },
        )

        fun setForegroundUnlocked() {
            lifecycleGuard.onForegroundChanged(true)
            lifecycleGuard.onWindowFocusChanged(true)
            lifecycleGuard.onKeyguardLockedChanged(false)
            lifecycleGuard.onInteractiveChanged(true)
        }
    }

    @Test
    fun `startSessionViaAdb enforces preauth enabled expiry device lock foreground and scope bounds`() {
        val fx = Fixture(tempFolder.root)
        fx.setForegroundUnlocked()

        // 1. Pre-auth disabled.
        val disabled = fx.controller.startSessionViaAdb()
        assertTrue(disabled is AdbSessionControlResult.Denied)
        assertEquals(AutomationErrorCodes.PREAUTH_DISABLED, (disabled as AdbSessionControlResult.Denied).errorCode)

        // 2. Pre-auth expired.
        fx.store.setExpiryPreset(PreAuthExpiryPreset.ONE_DAY)
        fx.store.setEnabled(true)
        fx.wallMs += 24L * 60L * 60_000L + 1L
        val expiredStatus = fx.controller.sessionStatus()
        assertTrue(expiredStatus.preAuthEnabled)
        assertTrue(expiredStatus.preAuthExpired)
        assertFalse(expiredStatus.preAuthEffective)

        val expired = fx.controller.startSessionViaAdb()
        assertTrue(expired is AdbSessionControlResult.Denied)
        assertEquals(AutomationErrorCodes.PREAUTH_EXPIRED, (expired as AdbSessionControlResult.Denied).errorCode)

        // Reset pre-auth active window.
        fx.store.setEnabled(true)

        // 3. Keyguard locked or non-interactive -> device_locked.
        fx.lifecycleGuard.onKeyguardLockedChanged(true)
        val locked = fx.controller.startSessionViaAdb()
        assertEquals(AutomationErrorCodes.DEVICE_LOCKED, (locked as AdbSessionControlResult.Denied).errorCode)
        fx.lifecycleGuard.onKeyguardLockedChanged(false)

        fx.lifecycleGuard.onInteractiveChanged(false)
        val nonInteractive = fx.controller.startSessionViaAdb()
        assertEquals(AutomationErrorCodes.DEVICE_LOCKED, (nonInteractive as AdbSessionControlResult.Denied).errorCode)
        fx.lifecycleGuard.onInteractiveChanged(true)

        // 4. Backgrounded -> app_not_in_foreground.
        fx.lifecycleGuard.onForegroundChanged(false)
        val backgrounded = fx.controller.startSessionViaAdb()
        assertEquals(AutomationErrorCodes.APP_NOT_IN_FOREGROUND, (backgrounded as AdbSessionControlResult.Denied).errorCode)
        fx.lifecycleGuard.onForegroundChanged(true)

        // 5. Forbidden scopes -> self_elevation_forbidden.
        for (forbidden in listOf(
            AdbAutomationScope.PLAYLIST_WRITE,
            AdbAutomationScope.PLAYLIST_NAV,
            AdbAutomationScope.MCP_LOOPBACK,
        )) {
            val res = fx.controller.startSessionViaAdb(requestedScopes = setOf(forbidden))
            assertEquals(
                AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                (res as AdbSessionControlResult.Denied).errorCode,
            )
        }

        // 6. Scope not in preAuth.allowedScopes -> scope_not_preauthorized.
        val unapproved = fx.controller.startSessionViaAdb(
            requestedScopes = setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.UI_ACT),
        )
        assertEquals(
            AutomationErrorCodes.SCOPE_NOT_PREAUTHORIZED,
            (unapproved as AdbSessionControlResult.Denied).errorCode,
        )
    }

    @Test
    fun `startSessionViaAdb clamps duration syncs plugin and playlist read allowlists and supports stop and restart`() {
        val fx = Fixture(tempFolder.root)
        fx.setForegroundUnlocked()
        fx.store.setSessionDurationMinutes(30)
        fx.store.setAllowedScopes(
            setOf(
                AdbAutomationScope.UI_READ_NAV,
                AdbAutomationScope.DIAGNOSTICS,
                AdbAutomationScope.PLUGIN_INSTALL,
                AdbAutomationScope.PLAYLIST_READ,
            ),
        )
        fx.store.addAllowedPluginId("com.example.devplugin")
        fx.store.setAllowedPlaylistReadAccounts(setOf("srv-1|acct-a"))
        fx.store.setEnabled(true)

        // Request 90 min -> clamped to pre-auth max 30 min.
        val started = fx.controller.startSessionViaAdb(requestedDurationMin = 90)
        assertTrue(started is AdbSessionControlResult.Success)
        val status = (started as AdbSessionControlResult.Success).status
        assertTrue(status.sessionActive)
        assertEquals(30L * 60_000L, status.remainingDurationMs)
        assertEquals(1, status.allowedPluginIdsCount)
        assertFalse(fx.sessionManager.currentSnapshot().mcpBridgeEnabled)

        // Persistent plugin allowlist synced into live session allowlist.
        assertTrue(fx.sessionManager.isPluginDevAutoUpdateAllowed("com.example.devplugin"))
        assertTrue(fx.controller.isPluginAutoUpdatePreAuthorized("com.example.devplugin"))
        assertFalse(fx.controller.isPluginAutoUpdatePreAuthorized("com.example.other"))

        // Persistent playlist read account synced read-only (write remains forbidden).
        assertTrue(
            fx.sessionManager.isPlaylistOperationAllowed("srv-1", "acct-a", PlaylistScopeOperation.READ, "pl-1"),
        )
        assertFalse(
            fx.sessionManager.isPlaylistOperationAllowed("srv-1", "acct-a", PlaylistScopeOperation.WRITE, "pl-1"),
        )

        // stopSessionViaAdb revokes live session ONLY; pre-auth remains enabled for restart.
        val stopped = fx.controller.stopSessionViaAdb("test_complete")
        assertTrue(stopped is AdbSessionControlResult.Success)
        assertFalse(fx.sessionManager.isSessionActive())
        assertTrue(fx.store.isEffective(fx.wallMs))
        assertFalse(fx.controller.isPluginAutoUpdatePreAuthorized("com.example.devplugin"))

        // Restart with a narrower scope subset and shorter duration (5 min).
        val restarted = fx.controller.startSessionViaAdb(
            requestedDurationMin = 5,
            requestedScopes = setOf(AdbAutomationScope.DIAGNOSTICS),
        )
        assertTrue(restarted is AdbSessionControlResult.Success)
        val restartStatus = (restarted as AdbSessionControlResult.Success).status
        assertEquals(5L * 60_000L, restartStatus.remainingDurationMs)
        assertEquals(listOf("diagnostics"), restartStatus.grantedScopes)
        assertFalse(fx.controller.isPluginAutoUpdatePreAuthorized("com.example.devplugin"))
    }

    @Test
    fun `renewSessionViaAdb requires active session allowAutoRenew unlocked foreground and extends clamped duration`() {
        val fx = Fixture(tempFolder.root)
        fx.setForegroundUnlocked()
        fx.store.setSessionDurationMinutes(30)
        fx.store.setEnabled(true)

        // Inactive session -> session_inactive.
        val inactiveRenew = fx.controller.renewSessionViaAdb()
        assertEquals(AutomationErrorCodes.SESSION_INACTIVE, (inactiveRenew as AdbSessionControlResult.Denied).errorCode)

        // Start session with 10 min; auto-renew still disabled -> auto_renew_disabled.
        assertTrue(fx.controller.startSessionViaAdb(requestedDurationMin = 10) is AdbSessionControlResult.Success)
        val disabledRenew = fx.controller.renewSessionViaAdb()
        assertEquals(
            AutomationErrorCodes.AUTO_RENEW_DISABLED,
            (disabledRenew as AdbSessionControlResult.Denied).errorCode,
        )

        // Enable auto-renew -> foreground & unlocked check still enforced.
        fx.store.setAllowAutoRenew(true)
        fx.lifecycleGuard.onForegroundChanged(false)
        val bgRenew = fx.controller.renewSessionViaAdb()
        assertEquals(
            AutomationErrorCodes.APP_NOT_IN_FOREGROUND,
            (bgRenew as AdbSessionControlResult.Denied).errorCode,
        )
        fx.lifecycleGuard.onForegroundChanged(true)

        // Renew by 60 min -> clamped to pre-auth max 30 min -> total 10 + 30 = 40 min remaining.
        val renewed = fx.controller.renewSessionViaAdb(requestedDurationMin = 60)
        assertTrue(renewed is AdbSessionControlResult.Success)
        assertEquals(40L * 60_000L, (renewed as AdbSessionControlResult.Success).status.remainingDurationMs)
    }

    @Test
    fun `revokeAutoStartAuthorization revokes live session and clears persistent preauth`() {
        val fx = Fixture(tempFolder.root)
        fx.setForegroundUnlocked()
        fx.store.setAllowedScopes(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.PLUGIN_INSTALL))
        fx.store.addAllowedPluginId("com.example.devplugin")
        fx.store.setAllowAutoRenew(true)
        fx.store.setEnabled(true)
        assertTrue(fx.controller.startSessionViaAdb() is AdbSessionControlResult.Success)
        assertTrue(fx.controller.isPluginAutoUpdatePreAuthorized("com.example.devplugin"))

        val afterRevoke = fx.controller.revokeAutoStartAuthorization()
        assertFalse(afterRevoke.sessionActive)
        assertFalse(afterRevoke.preAuthEnabled)
        assertFalse(afterRevoke.preAuthEffective)
        assertEquals(0, afterRevoke.allowedPluginIdsCount)
        assertFalse(fx.controller.isPluginAutoUpdatePreAuthorized("com.example.devplugin"))

        val restartDenied = fx.controller.startSessionViaAdb()
        assertEquals(
            AutomationErrorCodes.PREAUTH_DISABLED,
            (restartDenied as AdbSessionControlResult.Denied).errorCode,
        )
    }

    @Test
    fun `isPluginAutoUpdatePreAuthorized honors session-scoped allowlist even without preauth`() {
        val fx = Fixture(tempFolder.root)
        fx.sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_INSTALL), ttlMs = 120_000L)
        fx.sessionManager.setPluginDevAutoUpdateAllowed("com.example.manual", true)

        assertFalse(fx.store.currentConfig().enabled)
        assertTrue(fx.controller.isPluginAutoUpdatePreAuthorized("com.example.manual"))
        assertFalse(fx.controller.isPluginAutoUpdatePreAuthorized("com.example.other"))
    }

    @Test
    fun `preauth forbids plugin_test_playback and bounds plugin_test_read to allowedPluginTestIds`() {
        val fx = Fixture(tempFolder.root)
        fx.setForegroundUnlocked()
        fx.store.setAllowedScopes(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.PLUGIN_TEST_READ))
        fx.controller.addPreAuthorizedPluginTestId("mf_allowed")
        fx.store.setEnabled(true)

        val playbackDenied = fx.controller.startSessionViaAdb(
            requestedScopes = setOf(AdbAutomationScope.PLUGIN_TEST_PLAYBACK),
        )
        assertEquals(
            AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
            (playbackDenied as AdbSessionControlResult.Denied).errorCode,
        )

        val started = fx.controller.startSessionViaAdb(
            requestedScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
        )
        assertTrue(started is AdbSessionControlResult.Success)
        assertEquals(1, (started as AdbSessionControlResult.Success).status.allowedPluginTestIdsCount)
        assertTrue(fx.controller.isPluginTestReadAuthorized("mf_allowed"))
        assertFalse(fx.controller.isPluginTestReadAuthorized("mf_other"))

        // Live removal takes effect immediately.
        fx.controller.removePreAuthorizedPluginTestId("mf_allowed")
        assertFalse(fx.controller.isPluginTestReadAuthorized("mf_allowed"))

        // Manual human session in Settings is not bounded by pre-auth plugin allowlist.
        fx.sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)
        assertTrue(fx.controller.isPluginTestReadAuthorized("mf_any_plugin"))
    }
}
