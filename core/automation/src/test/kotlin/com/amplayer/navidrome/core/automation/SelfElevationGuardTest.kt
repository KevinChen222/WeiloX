package com.amplayer.navidrome.core.automation

import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfElevationGuardTest {

    @Test
    fun `read-only inspection of settings adb_test_session is allowed while raw mcp token reads are rejected`() {
        assertTrue(SelfElevationGuard.checkReadTarget("settings.adb_test_session").allowed)
        assertTrue(SelfElevationGuard.checkReadTarget("settings.adb_test_session.status").allowed)

        val forbiddenReads = listOf(
            "settings.adb_test_session.mcp_token",
            "settings.adb_test_session.mcp_bearer",
            "mcp_token",
            "bearer_token",
            "raw_token",
            "mcp_secret",
        )
        for (target in forbiddenReads) {
            val result = SelfElevationGuard.checkReadTarget(target)
            assertFalse("Expected read target '$target' to be denied", result.allowed)
            assertEquals(SelfElevationGuard.ERROR_CODE_SELF_ELEVATION_FORBIDDEN, result.errorCode)
        }
    }

    @Test
    fun `actions attempting to modify session scopes expiry plugin privileges or mcp are rejected`() {
        val forbiddenCases = listOf(
            Triple("tap", "settings.adb_test_session", emptyMap<String, String>()),
            Triple("click", "settings.adb_test_session.enable_switch", emptyMap()),
            Triple("toggle", "settings.adb_test_session.mcp_bridge", emptyMap()),
            Triple("grant_scope", "playlist_mutate", emptyMap()),
            Triple("expand_scope", null, mapOf("scope" to "visual_capture")),
            Triple("extend_session", null, mapOf("ttlMs" to "3600000")),
            Triple("extend_expiry", null, emptyMap()),
            Triple("confirm_plugin_privilege", "com.example.plugin", emptyMap()),
            Triple("allow_install", "plugin_installer", emptyMap()),
            Triple("toggle_mcp", null, emptyMap()),
            Triple("read_mcp_token", null, emptyMap()),
            Triple("copy_mcp_token", "settings.adb_test_session", emptyMap()),
            Triple("tap", "dialog.confirm", mapOf("node" to "plugin.privilege.escalation")),
            Triple("read", "state", mapOf("field" to "bearer_token")),
        )

        for ((action, target, args) in forbiddenCases) {
            val result = SelfElevationGuard.checkAction(action = action, target = target, arguments = args)
            assertFalse("Expected ($action, $target, $args) to be denied", result.allowed)
            assertEquals(SelfElevationGuard.ERROR_CODE_SELF_ELEVATION_FORBIDDEN, result.errorCode)
        }

        val programmatic = SelfElevationGuard.checkProgrammaticMutation(
            operation = "set_scopes",
            target = "settings.adb_test_session",
        )
        assertFalse(programmatic.allowed)
        assertEquals(SelfElevationGuard.ERROR_CODE_SELF_ELEVATION_FORBIDDEN, programmatic.errorCode)
    }

    @Test
    fun `actions and programmatic mutations targeting preauth controls are rejected`() {
        val preAuthTokens = listOf(
            "preauth",
            "pre_auth",
            "auto_start",
            "autostart",
            "auto_renew",
            "autorenew",
            "allowed_plugin",
            "revoke_preauth",
            "preauth_expiry",
        )
        for (token in preAuthTokens) {
            val targetDenied = SelfElevationGuard.checkAction(action = "click", target = "settings.$token.toggle")
            assertFalse("Expected target containing '$token' to be denied", targetDenied.allowed)
            assertEquals(SelfElevationGuard.ERROR_CODE_SELF_ELEVATION_FORBIDDEN, targetDenied.errorCode)

            val actionDenied = SelfElevationGuard.checkProgrammaticMutation(operation = "update_$token")
            assertFalse("Expected programmatic mutation '$token' to be denied", actionDenied.allowed)
            assertEquals(SelfElevationGuard.ERROR_CODE_SELF_ELEVATION_FORBIDDEN, actionDenied.errorCode)

            val argKeyDenied = SelfElevationGuard.checkAction(
                action = "click",
                target = "settings.panel",
                arguments = mapOf(token to "true"),
            )
            assertFalse("Expected argument key '$token' to be denied", argKeyDenied.allowed)
            assertEquals(SelfElevationGuard.ERROR_CODE_SELF_ELEVATION_FORBIDDEN, argKeyDenied.errorCode)
        }
    }

    @Test
    fun `ordinary app navigation and playback actions are allowed`() {
        assertTrue(SelfElevationGuard.checkAction("navigate", "library.albums").allowed)
        assertTrue(SelfElevationGuard.checkAction("tap", "now_playing.play_pause").allowed)
        assertTrue(SelfElevationGuard.checkAction("open", "settings.audio").allowed)
        assertTrue(
            SelfElevationGuard.checkAction(
                action = "search",
                target = "library.search",
                arguments = mapOf("query" to "Miles Davis"),
            ).allowed,
        )
    }

    @Test
    fun `plugin test preauth controls are protected while plugin test tool names are permitted`() {
        val forbiddenPluginTestControls = listOf(
            "allowed_plugin_test",
            "plugin_test_preauth",
            "plugin_test_allowlist",
            "grant_plugin_test",
            "enable_plugin_test",
            "set_plugin_test",
        )
        for (token in forbiddenPluginTestControls) {
            val result = SelfElevationGuard.checkAction(action = "click", target = "settings.$token")
            assertFalse("Expected '$token' to be denied", result.allowed)
            assertEquals(SelfElevationGuard.ERROR_CODE_SELF_ELEVATION_FORBIDDEN, result.errorCode)
        }

        val allowedTools = listOf(
            "plugin.list",
            "plugin.inspect",
            "plugin.capabilities",
            "plugin.test.catalog",
            "plugin.test.schema",
            "plugin.test.run",
            "plugin.test.suite",
            "plugin.test.status",
            "plugin.test.result",
            "plugin.test.cancel",
            "plugin.test.report",
            "plugin.logs",
        )
        for (toolId in allowedTools) {
            assertTrue(
                "Expected tool '$toolId' to pass SelfElevationGuard",
                SelfElevationGuard.checkAction(action = toolId, target = toolId, arguments = mapOf("pluginId" to "mf_demo")).allowed,
            )
        }
    }
}
