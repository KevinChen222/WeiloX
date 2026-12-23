package com.amplayer.navidrome.core.automation

import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationInterruptCategory
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.session.PlaylistScopeGrantKey
import com.amplayer.navidrome.core.automation.session.PlaylistScopeOperation
import com.amplayer.navidrome.core.automation.session.PlaylistScopePermissions
import com.amplayer.navidrome.core.automation.session.SessionRevocationEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbAutomationSessionManagerTest {

    private class FakeClock(var nowMs: Long = 1_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    @Test
    fun `initial state is inactive and all ten scopes have unique wire names`() {
        val manager = AdbAutomationSessionManager(FakeClock())
        val snapshot = manager.currentSnapshot()
        assertFalse(snapshot.isActive)
        assertNull(snapshot.sessionId)
        assertTrue(snapshot.grantedScopes.isEmpty())
        assertFalse(snapshot.mcpBridgeEnabled)
        assertFalse(snapshot.hasMcpBearerToken)
        assertNull(manager.readMcpBearerTokenForLocalUi())

        val expectedWireNames = setOf(
            "ui_read_nav",
            "ui_act",
            "diagnostics",
            "screenshots",
            "screenrecord",
            "plugin_install",
            "playlist_read",
            "playlist_write",
            "playlist_nav",
            "mcp_loopback",
            "plugin_test_read",
            "plugin_test_playback",
        )
        assertEquals(12, AdbAutomationScope.entries.size)
        assertEquals(expectedWireNames, AdbAutomationScope.entries.map { it.wireName }.toSet())
        for (wire in expectedWireNames) {
            assertNotNull(AdbAutomationScope.fromWireName(wire))
        }
        assertFalse(manager.isScopeGranted(AdbAutomationScope.PLUGIN_TEST_READ))
        assertFalse(manager.isScopeGranted(AdbAutomationScope.PLUGIN_TEST_PLAYBACK))
    }

    @Test
    fun `independent scopes and expiry lifecycle trigger revocation listeners`() {
        val clock = FakeClock(nowMs = 10_000L)
        val manager = AdbAutomationSessionManager(clock)
        val revokedEvents = mutableListOf<SessionRevocationEvent>()
        val unsubscribe = manager.addRevocationListener { revokedEvents += it }

        val started = manager.startSession(
            scopes = setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.SCREENSHOTS),
            ttlMs = 120_000L,
        )
        assertTrue(started.isActive)
        assertTrue(manager.isScopeGranted(AdbAutomationScope.UI_READ_NAV))
        assertTrue(manager.isScopeGranted(AdbAutomationScope.SCREENSHOTS))
        assertFalse(manager.isScopeGranted(AdbAutomationScope.UI_ACT))
        assertFalse(manager.isScopeGranted(AdbAutomationScope.SCREENRECORD))
        assertEquals(120_000L, started.remainingDurationMs)

        manager.setScopeEnabled(AdbAutomationScope.UI_ACT, true)
        assertTrue(manager.isScopeGranted(AdbAutomationScope.UI_ACT))
        manager.setScopeEnabled(AdbAutomationScope.SCREENSHOTS, false)
        assertFalse(manager.isScopeGranted(AdbAutomationScope.SCREENSHOTS))

        // Advance past expiry and verify automatic expiration & listener broadcast.
        clock.nowMs = 130_000L
        assertFalse(manager.isSessionActive())
        assertFalse(manager.isScopeGranted(AdbAutomationScope.UI_READ_NAV))
        assertFalse(manager.hasScope(AdbAutomationScope.UI_ACT))
        assertEquals(1, revokedEvents.size)
        assertEquals(AdbAutomationSessionManager.REVOCATION_REASON_EXPIRED, revokedEvents.single().reason)
        assertEquals(AutomationInterruptCategory.SESSION_REVOKED, revokedEvents.single().category)

        unsubscribe()
        manager.startSession(setOf(AdbAutomationScope.UI_READ_NAV), ttlMs = 60_000L)
        manager.revokeSession("manual_stop")
        assertEquals(1, revokedEvents.size)
    }

    @Test
    fun `extendSession caps expiry at MAX_TTL_MS from current time`() {
        val clock = FakeClock(nowMs = 5_000L)
        val manager = AdbAutomationSessionManager(clock)
        manager.startSession(setOf(AdbAutomationScope.UI_READ_NAV), ttlMs = 60_000L)

        val extended = manager.extendSession(AdbAutomationSessionManager.MAX_TTL_MS * 2)
        assertEquals(5_000L + AdbAutomationSessionManager.MAX_TTL_MS, extended.expiresAtElapsedMs)
        assertEquals(AdbAutomationSessionManager.MAX_TTL_MS, extended.remainingDurationMs)
    }

    @Test
    fun `playlist grants enforce three independent toggles per server and account and invalidate on account change`() {
        val clock = FakeClock()
        val manager = AdbAutomationSessionManager(clock)
        manager.startSession(
            scopes = setOf(
                AdbAutomationScope.PLAYLIST_READ,
                AdbAutomationScope.PLAYLIST_WRITE,
            ),
            ttlMs = 120_000L,
        )

        val keyServerAUser1 = PlaylistScopeGrantKey(serverId = "srv-a", accountRef = "acct-1")
        val keyServerBUser1 = PlaylistScopeGrantKey(serverId = "srv-b", accountRef = "acct-1")
        manager.grantPlaylistScope(
            key = keyServerAUser1,
            permissions = PlaylistScopePermissions(
                canRead = true,
                canWrite = true,
                canNavigateAfterWrite = true,
                allowedPlaylistIds = setOf("pl-100"),
            ),
        )
        manager.grantPlaylistScope(
            key = keyServerBUser1,
            permissions = PlaylistScopePermissions(canRead = true),
        )

        assertTrue(manager.isPlaylistOperationAllowed("srv-a", "acct-1", PlaylistScopeOperation.READ, "pl-100"))
        assertTrue(manager.isPlaylistOperationAllowed("srv-a", "acct-1", PlaylistScopeOperation.WRITE, "pl-100"))
        // PLAYLIST_NAV scope is not granted yet even though per-account toggle canNavigateAfterWrite is true.
        assertFalse(
            manager.isPlaylistOperationAllowed(
                "srv-a",
                "acct-1",
                PlaylistScopeOperation.NAVIGATE_AFTER_WRITE,
                "pl-100",
            ),
        )
        manager.setScopeEnabled(AdbAutomationScope.PLAYLIST_NAV, true)
        assertTrue(
            manager.isPlaylistOperationAllowed(
                "srv-a",
                "acct-1",
                PlaylistScopeOperation.NAVIGATE_AFTER_WRITE,
                "pl-100",
            ),
        )
        assertFalse(manager.isPlaylistOperationAllowed("srv-a", "acct-1", PlaylistScopeOperation.WRITE, "pl-999"))
        assertFalse(manager.isPlaylistOperationAllowed("srv-a", "acct-2", PlaylistScopeOperation.READ, "pl-100"))

        // Account change on srv-a invalidates acct-1 grant while preserving srv-b grant.
        val removed = manager.onServerAccountChanged("srv-a", "acct-2")
        assertEquals(1, removed)
        assertFalse(manager.isPlaylistOperationAllowed("srv-a", "acct-1", PlaylistScopeOperation.READ, "pl-100"))
        assertTrue(manager.isPlaylistOperationAllowed("srv-b", "acct-1", PlaylistScopeOperation.READ, "pl-any"))

        // Disabling all playlist scopes clears remaining grants.
        manager.setScopeEnabled(AdbAutomationScope.PLAYLIST_READ, false)
        manager.setScopeEnabled(AdbAutomationScope.PLAYLIST_WRITE, false)
        manager.setScopeEnabled(AdbAutomationScope.PLAYLIST_NAV, false)
        assertTrue(manager.currentSnapshot().playlistGrants.isEmpty())
    }

    @Test
    fun `plugin dev auto-update allowlist requires PLUGIN_INSTALL scope and explicit pluginId`() {
        val manager = AdbAutomationSessionManager(FakeClock())
        manager.startSession(setOf(AdbAutomationScope.UI_READ_NAV), ttlMs = 120_000L)
        manager.setPluginDevAutoUpdateAllowed("com.example.demo", true)
        assertFalse(manager.isPluginDevAutoUpdateAllowed("com.example.demo"))

        manager.setScopeEnabled(AdbAutomationScope.PLUGIN_INSTALL, true)
        assertTrue(manager.isPluginDevAutoUpdateAllowed("com.example.demo"))
        assertFalse(manager.isPluginDevAutoUpdateAllowed("com.example.other"))

        manager.setPluginDevAutoUpdateAllowed("com.example.demo", false)
        assertFalse(manager.isPluginDevAutoUpdateAllowed("com.example.demo"))
    }

    @Test
    fun `mcp bearer token has 256-bit entropy verifies in constant time rotates and is redacted in toString`() {
        val manager = AdbAutomationSessionManager(FakeClock())
        val started = manager.startSession(
            scopes = setOf(AdbAutomationScope.UI_READ_NAV),
            ttlMs = 120_000L,
            enableMcpBridge = true,
        )
        assertTrue(started.mcpBridgeEnabled)
        assertTrue(started.hasMcpBearerToken)
        assertNotNull(started.mcpTokenFingerprint)
        assertTrue(AdbAutomationScope.MCP_LOOPBACK in started.grantedScopes)

        val token1 = manager.readMcpBearerTokenForLocalUi()
        assertNotNull(token1)
        assertEquals(AdbAutomationSessionManager.MCP_TOKEN_ENTROPY_BYTES * 2, token1!!.length)
        assertTrue(manager.verifyMcpBearerToken(token1))
        val tamperedToken = token1.dropLast(1) + if (token1.last() == '0') '1' else '0'
        assertFalse(manager.verifyMcpBearerToken(tamperedToken))
        assertFalse(manager.verifyMcpBearerToken(""))
        assertFalse(manager.verifyMcpBearerToken(null))

        val rendered = started.toString()
        assertFalse("Snapshot toString must never contain raw MCP bearer token", rendered.contains(token1))
        assertFalse("Snapshot toString must redact full sessionId", rendered.contains(started.sessionId!!))

        val token2 = manager.rotateMcpBearerToken()
        assertNotNull(token2)
        assertNotEquals(token1, token2)
        assertFalse(manager.verifyMcpBearerToken(token1))
        assertTrue(manager.verifyMcpBearerToken(token2))

        manager.revokeSession("done")
        assertFalse(manager.verifyMcpBearerToken(token2))
        assertNull(manager.readMcpBearerTokenForLocalUi())
    }
}
