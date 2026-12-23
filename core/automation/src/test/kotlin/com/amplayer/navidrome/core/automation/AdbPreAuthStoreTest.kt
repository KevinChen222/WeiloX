package com.amplayer.navidrome.core.automation

import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbPreAuthConfig
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.PREAUTH_FORBIDDEN_SCOPES
import com.amplayer.navidrome.core.automation.session.PreAuthDurationPreset
import com.amplayer.navidrome.core.automation.session.PreAuthExpiryPreset
import com.amplayer.navidrome.core.automation.session.formatPlaylistReadAccountKey
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AdbPreAuthStoreTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    @Test
    fun `default config is disabled with basic test scopes and seven day expiry preset`() {
        val file = File(tempFolder.root, AdbPreAuthStore.FILE_NAME)
        val store = AdbPreAuthStore(storageFile = file, wallClockMs = { 1_000_000L })

        val cfg = store.currentConfig()
        assertFalse(cfg.enabled)
        assertFalse(store.isEffective(1_000_000L))
        assertEquals(30, cfg.sessionDurationMinutes)
        assertEquals(PreAuthExpiryPreset.SEVEN_DAYS, cfg.expiryPreset)
        assertNull(cfg.expiresAtEpochMs)
        assertFalse(cfg.allowAutoRenew)
        assertEquals(
            setOf("ui_read_nav", "diagnostics", "screenshots"),
            cfg.allowedScopes,
        )
        assertTrue(cfg.allowedPluginIds.isEmpty())
        assertTrue(cfg.allowedPlaylistReadAccounts.isEmpty())
    }

    @Test
    fun `sanitized strips forbidden scopes clamps duration and normalizes allowlists`() {
        val raw = AdbPreAuthConfig(
            enabled = true,
            sessionDurationMinutes = 999,
            expiryPreset = PreAuthExpiryPreset.PERMANENT,
            expiresAtEpochMs = 123_456L,
            allowedScopes = setOf(
                "ui_read_nav",
                "PLAYLIST_WRITE",
                "playlist_nav",
                "mcp_loopback",
                "plugin_install",
                "unknown_scope",
            ),
            allowedPluginIds = setOf("  com.example.dev  ", "", "   "),
            allowedPlaylistReadAccounts = setOf("srv-1|acct-1", "invalid-entry", "|missing-server", "srv|"),
        )

        val sanitized = raw.sanitized()
        assertEquals(120, sanitized.sessionDurationMinutes)
        assertNull(sanitized.expiresAtEpochMs)
        assertEquals(setOf("plugin_install", "ui_read_nav"), sanitized.allowedScopes)
        assertTrue(sanitized.resolvedAllowedScopes().intersect(PREAUTH_FORBIDDEN_SCOPES).isEmpty())
        assertEquals(setOf("com.example.dev"), sanitized.allowedPluginIds)
        assertEquals(setOf("srv-1|acct-1"), sanitized.allowedPlaylistReadAccounts)

        assertEquals(15, PreAuthDurationPreset.clampMinutes(1))
        assertEquals(15, PreAuthDurationPreset.clampMinutes(15))
        assertEquals(30, PreAuthDurationPreset.clampMinutes(30))
        assertEquals(30, PreAuthDurationPreset.clampMinutes(45))
        assertEquals(60, PreAuthDurationPreset.clampMinutes(60))
        assertEquals(60, PreAuthDurationPreset.clampMinutes(90))
        assertEquals(120, PreAuthDurationPreset.clampMinutes(120))
        assertEquals(120, PreAuthDurationPreset.clampMinutes(500))
    }

    @Test
    fun `persists atomically across restarts and strips tampered forbidden scopes on reload`() {
        val nowMs = 10_000_000L
        val file = File(tempFolder.root, AdbPreAuthStore.FILE_NAME)
        val store = AdbPreAuthStore(storageFile = file, wallClockMs = { nowMs })

        store.setExpiryPreset(PreAuthExpiryPreset.ONE_DAY)
        store.setSessionDurationMinutes(60)
        store.setAllowAutoRenew(true)
        store.setAllowedScopes(
            setOf(
                AdbAutomationScope.UI_READ_NAV,
                AdbAutomationScope.PLUGIN_INSTALL,
                AdbAutomationScope.PLAYLIST_WRITE,
                AdbAutomationScope.PLAYLIST_NAV,
                AdbAutomationScope.MCP_LOOPBACK,
            ),
        )
        store.addAllowedPluginId("com.example.plugin")
        store.setAllowedPlaylistReadAccounts(setOf(formatPlaylistReadAccountKey("srv-a", "user-1")))
        store.setEnabled(true)

        assertTrue(file.isFile)
        assertFalse(File(tempFolder.root, "${AdbPreAuthStore.FILE_NAME}.tmp").exists())
        assertTrue(store.isEffective(nowMs))

        // Reload in a fresh store instance (simulating app process restart).
        val reloaded = AdbPreAuthStore(storageFile = file, wallClockMs = { nowMs })
        val cfg = reloaded.currentConfig()
        assertTrue(cfg.enabled)
        assertEquals(60, cfg.sessionDurationMinutes)
        assertEquals(PreAuthExpiryPreset.ONE_DAY, cfg.expiryPreset)
        assertEquals(nowMs + 24L * 60L * 60_000L, cfg.expiresAtEpochMs)
        assertTrue(cfg.allowAutoRenew)
        assertEquals(setOf("plugin_install", "ui_read_nav"), cfg.allowedScopes)
        assertEquals(setOf("com.example.plugin"), cfg.allowedPluginIds)
        assertEquals(setOf("srv-a|user-1"), cfg.allowedPlaylistReadAccounts)

        // Expiry boundary check.
        assertTrue(reloaded.isEffective(cfg.expiresAtEpochMs!! - 1L))
        assertFalse(reloaded.isEffective(cfg.expiresAtEpochMs!!))

        // Tamper JSON directly on disk with forbidden scopes and out-of-range duration.
        file.writeText(
            """
            {
              "enabled": true,
              "sessionDurationMinutes": 360,
              "expiryPreset": "permanent",
              "allowedScopes": ["ui_read_nav", "playlist_write", "playlist_nav", "mcp_loopback"]
            }
            """.trimIndent(),
        )
        val sanitizedReload = AdbPreAuthStore(storageFile = file, wallClockMs = { nowMs }).currentConfig()
        assertEquals(120, sanitizedReload.sessionDurationMinutes)
        assertEquals(setOf("ui_read_nav"), sanitizedReload.allowedScopes)
        assertTrue(sanitizedReload.isEffective(nowMs + 999_999_999L))
    }

    @Test
    fun `corrupt disk file fails closed to disabled defaults`() {
        val file = File(tempFolder.root, AdbPreAuthStore.FILE_NAME)
        file.writeText("{not-valid-json")

        val store = AdbPreAuthStore(storageFile = file, wallClockMs = { 5_000L })
        assertFalse(store.currentConfig().enabled)
        assertFalse(store.isEffective(5_000L))
    }

    @Test
    fun `revokeAll disables preauth clears expiry plugin and playlist read allowlists and persists`() {
        val nowMs = 50_000L
        val file = File(tempFolder.root, AdbPreAuthStore.FILE_NAME)
        val store = AdbPreAuthStore(storageFile = file, wallClockMs = { nowMs })

        store.setEnabled(true)
        store.addAllowedPluginId("com.example.one")
        store.addAllowedPluginId("com.example.two")
        store.removeAllowedPluginId("com.example.one")
        store.setAllowedPlaylistReadAccounts(setOf("srv-1|acct-1"))
        assertNotNull(store.currentConfig().expiresAtEpochMs)
        assertEquals(setOf("com.example.two"), store.currentConfig().allowedPluginIds)

        val revoked = store.revokeAll()
        assertFalse(revoked.enabled)
        assertNull(revoked.expiresAtEpochMs)
        assertTrue(revoked.allowedPluginIds.isEmpty())
        assertTrue(revoked.allowedPlaylistReadAccounts.isEmpty())
        assertFalse(store.isEffective(nowMs))

        val reloaded = AdbPreAuthStore(storageFile = file, wallClockMs = { nowMs }).currentConfig()
        assertFalse(reloaded.enabled)
        assertNull(reloaded.expiresAtEpochMs)
        assertTrue(reloaded.allowedPluginIds.isEmpty())
        assertTrue(reloaded.allowedPluginTestIds.isEmpty())
        assertTrue(reloaded.allowedPlaylistReadAccounts.isEmpty())
    }

    @Test
    fun `plugin_test_read is allowed with allowedPluginTestIds while plugin_test_playback is always stripped`() {
        val nowMs = 80_000L
        val file = File(tempFolder.root, AdbPreAuthStore.FILE_NAME)
        val store = AdbPreAuthStore(storageFile = file, wallClockMs = { nowMs })

        assertTrue(AdbAutomationScope.PLUGIN_TEST_PLAYBACK in PREAUTH_FORBIDDEN_SCOPES)
        assertFalse(AdbAutomationScope.PLUGIN_TEST_READ in PREAUTH_FORBIDDEN_SCOPES)
        assertFalse(AdbAutomationScope.PLUGIN_TEST_READ.wireName in store.currentConfig().allowedScopes)

        store.setAllowedScopes(
            setOf(
                AdbAutomationScope.UI_READ_NAV,
                AdbAutomationScope.PLUGIN_TEST_READ,
                AdbAutomationScope.PLUGIN_TEST_PLAYBACK,
            ),
        )
        store.addAllowedPluginTestId("  mf_demo  ")
        store.addAllowedPluginTestId("mf_second")
        store.removeAllowedPluginTestId("mf_second")
        store.setEnabled(true)

        val reloaded = AdbPreAuthStore(storageFile = file, wallClockMs = { nowMs }).currentConfig()
        assertEquals(setOf("plugin_test_read", "ui_read_nav"), reloaded.allowedScopes)
        assertEquals(setOf("mf_demo"), reloaded.allowedPluginTestIds)

        val revoked = store.revokeAll()
        assertTrue(revoked.allowedPluginTestIds.isEmpty())
    }
}
