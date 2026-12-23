package com.amplayer.navidrome.ui.settings

import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthConfig
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.automation.session.PREAUTH_FORBIDDEN_SCOPES
import com.amplayer.navidrome.core.source.InstalledPlugin
import java.util.Locale

internal const val ADB_PLUGIN_TEST_REGION_TARGET_ID: String =
    "settings.adb_test_session.plugin_test_preauth"
internal const val ADB_PLUGIN_TEST_ALLOWLIST_TARGET_ID: String =
    "settings.adb_test_session.plugin_test_allowlist"
internal const val ADB_PLUGIN_TEST_READ_LIVE_TAG: String =
    "settings_adb_test_session_plugin_test_read"
internal const val ADB_PLUGIN_TEST_PLAYBACK_LIVE_TAG: String =
    "settings_adb_test_session_plugin_test_playback"
internal const val ADB_PLUGIN_TEST_READ_PREAUTH_TAG: String =
    "settings_adb_preauth_scope_plugin_test_read"
internal const val ADB_PLUGIN_TEST_ALLOWLIST_BLOCK_TAG: String =
    "settings_adb_preauth_plugin_test_allowlist"
internal const val ADB_PLUGIN_TEST_LIVE_ONLY_NOTICE_TAG: String =
    "settings_adb_preauth_plugin_test_live_only_row"

internal fun adbPluginTestAllowedChipTag(pluginId: String): String =
    "settings_adb_preauth_plugin_test_chip_$pluginId"

internal fun adbPluginTestAddChipTag(pluginId: String): String =
    "settings_adb_preauth_plugin_test_add_$pluginId"

/**
 * Snapshot of an installed plugin shown as a candidate for per-plugin test pre-authorization.
 */
internal data class InstalledPluginTestCandidate(
    val pluginId: String,
    val displayName: String,
    val enabled: Boolean,
    val isLxEnhancer: Boolean,
    val isPreAuthorized: Boolean,
) {
    fun formatChipLabel(): String =
        if (displayName.equals(pluginId, ignoreCase = true)) {
            pluginId
        } else {
            "$displayName ($pluginId)"
        }
}

/**
 * Immutable UI state for the ADB plugin testing scope and pre-authorization settings section.
 */
internal data class AdbPluginTestScopeUiState(
    val sessionActive: Boolean = false,
    val liveReadEnabled: Boolean = false,
    val livePlaybackEnabled: Boolean = false,
    val preAuthAvailable: Boolean = false,
    val preAuthMasterEnabled: Boolean = false,
    val preAuthReadEnabled: Boolean = false,
    val allowedPluginTestIds: List<String> = emptyList(),
    val installedCandidates: List<InstalledPluginTestCandidate> = emptyList(),
    val addableCandidates: List<InstalledPluginTestCandidate> = emptyList(),
) {
    val showPluginTestAllowlist: Boolean
        get() = preAuthReadEnabled || allowedPluginTestIds.isNotEmpty() || preAuthMasterEnabled

    fun resolveAllowedChipLabel(pluginId: String): String {
        val candidate = installedCandidates.firstOrNull { it.pluginId == pluginId }
        return candidate?.formatChipLabel() ?: pluginId
    }

    companion object {
        val LIVE_ONLY_SCOPES: Set<AdbAutomationScope> = setOf(
            AdbAutomationScope.PLUGIN_TEST_PLAYBACK,
            AdbAutomationScope.PLAYLIST_WRITE,
            AdbAutomationScope.PLAYLIST_NAV,
            AdbAutomationScope.MCP_LOOPBACK,
        )

        val PREAUTH_ALLOWED_PLUGIN_TEST_SCOPES: Set<AdbAutomationScope> = setOf(
            AdbAutomationScope.PLUGIN_TEST_READ,
        )

        fun build(
            snapshot: AdbSessionSnapshot,
            preAuthConfig: AdbPreAuthConfig,
            preAuthAvailable: Boolean,
            installedPlugins: List<InstalledPlugin>,
        ): AdbPluginTestScopeUiState {
            val sanitizedPreAuth = preAuthConfig.sanitized()
            val allowedPreAuthScopes = sanitizedPreAuth.resolvedAllowedScopes()
            val allowlistSet = sanitizedPreAuth.allowedPluginTestIds
            val candidates = installedPlugins
                .sortedWith(
                    compareBy<InstalledPlugin>(
                        { it.name.lowercase(Locale.ROOT) },
                        { it.pluginId },
                    ),
                )
                .map { plugin ->
                    InstalledPluginTestCandidate(
                        pluginId = plugin.pluginId,
                        displayName = plugin.name,
                        enabled = plugin.enabled,
                        isLxEnhancer = plugin.isLxEnhancer,
                        isPreAuthorized = plugin.pluginId in allowlistSet,
                    )
                }
            return AdbPluginTestScopeUiState(
                sessionActive = snapshot.isActive,
                liveReadEnabled = snapshot.isActive &&
                    AdbAutomationScope.PLUGIN_TEST_READ in snapshot.grantedScopes,
                livePlaybackEnabled = snapshot.isActive &&
                    AdbAutomationScope.PLUGIN_TEST_PLAYBACK in snapshot.grantedScopes,
                preAuthAvailable = preAuthAvailable,
                preAuthMasterEnabled = sanitizedPreAuth.enabled,
                preAuthReadEnabled = AdbAutomationScope.PLUGIN_TEST_READ in allowedPreAuthScopes,
                allowedPluginTestIds = allowlistSet.sorted(),
                installedCandidates = candidates,
                addableCandidates = candidates.filterNot { it.isPreAuthorized },
            )
        }
    }
}

/**
 * Pure UI state controller enforcing live-only vs pre-authorizable plugin test scope boundaries.
 *
 * Security invariant: only non-destructive [AdbAutomationScope.PLUGIN_TEST_READ] and per-plugin
 * `allowedPluginTestIds` can be pre-authorized. [AdbAutomationScope.PLUGIN_TEST_PLAYBACK] and all
 * write scopes are strictly live-session-only and are rejected for pre-authorization.
 */
internal class AdbPluginTestScopeController(
    private val sessionManager: AdbAutomationSessionManager?,
    private val preAuthStore: AdbPreAuthStore?,
    private val preAuthSessionController: AdbPreAuthSessionController?,
) {
    fun buildState(
        snapshot: AdbSessionSnapshot,
        preAuthConfig: AdbPreAuthConfig,
        installedPlugins: List<InstalledPlugin>,
    ): AdbPluginTestScopeUiState = AdbPluginTestScopeUiState.build(
        snapshot = snapshot,
        preAuthConfig = preAuthConfig,
        preAuthAvailable = preAuthStore != null,
        installedPlugins = installedPlugins,
    )

    fun setLiveScopeEnabled(scope: AdbAutomationScope, enabled: Boolean): Boolean {
        if (
            scope != AdbAutomationScope.PLUGIN_TEST_READ &&
            scope != AdbAutomationScope.PLUGIN_TEST_PLAYBACK
        ) {
            return false
        }
        val manager = sessionManager ?: return false
        if (!manager.isSessionActive()) return false
        manager.setScopeEnabled(scope, enabled)
        return true
    }

    fun isScopeAllowedForPreAuth(scope: AdbAutomationScope): Boolean =
        scope !in PREAUTH_FORBIDDEN_SCOPES &&
            scope !in AdbPluginTestScopeUiState.LIVE_ONLY_SCOPES &&
            scope in AdbPluginTestScopeUiState.PREAUTH_ALLOWED_PLUGIN_TEST_SCOPES

    fun setPreAuthScopeEnabled(scope: AdbAutomationScope, enabled: Boolean): Boolean {
        if (!isScopeAllowedForPreAuth(scope)) return false
        val store = preAuthStore ?: return false
        val current = store.currentConfig().resolvedAllowedScopes() - PREAUTH_FORBIDDEN_SCOPES
        val next = if (enabled) current + scope else current - scope
        store.setAllowedScopes(next)
        return true
    }

    fun addPreAuthorizedPluginTestId(pluginId: String): Boolean {
        val normalizedId = pluginId.trim()
        if (normalizedId.isEmpty()) return false
        if (preAuthSessionController != null) {
            preAuthSessionController.addPreAuthorizedPluginTestId(normalizedId)
            return true
        }
        val store = preAuthStore ?: return false
        store.addAllowedPluginTestId(normalizedId)
        return true
    }

    fun removePreAuthorizedPluginTestId(pluginId: String): Boolean {
        val normalizedId = pluginId.trim()
        if (normalizedId.isEmpty()) return false
        if (preAuthSessionController != null) {
            preAuthSessionController.removePreAuthorizedPluginTestId(normalizedId)
            return true
        }
        val store = preAuthStore ?: return false
        store.removeAllowedPluginTestId(normalizedId)
        return true
    }

    fun revokeAutoStartAuthorization(): Boolean {
        if (preAuthSessionController != null) {
            preAuthSessionController.revokeAutoStartAuthorization()
            return true
        }
        val store = preAuthStore ?: return false
        store.revokeAll()
        return true
    }
}
