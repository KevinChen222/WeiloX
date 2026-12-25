package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.uiAutomationTarget
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.SettingsToggleRow
import kotlinx.coroutines.flow.MutableStateFlow

@Composable
internal fun AdbPreAuthPermissionsSubPage(
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    val entryPoint = rememberAdbTestSessionEntryPoint()
    val sessionManager = entryPoint?.adbAutomationSessionManager()
    val preAuthStore = entryPoint?.adbPreAuthStore()
    val preAuthSessionController = entryPoint?.adbPreAuthSessionController()
    val fallbackFlow = remember { MutableStateFlow(AdbSessionSnapshot()) }
    val snapshot by (sessionManager?.sessionState ?: fallbackFlow).collectAsStateWithLifecycle()
    val onToggleScope: (AdbAutomationScope, Boolean) -> Unit = { scope, enabled ->
        sessionManager?.setScopeEnabled(scope, enabled)
        DebugEventRecorder.log("SETTINGS", "ADB scope ${scope.wireName} -> $enabled")
    }
    val title = stringResource(R.string.settings_adb_preauth_permissions_title)

    SettingsSubPageScaffold(
        title = title,
        pageId = SettingsSubPage.ADB_PREAUTH_PERMISSIONS.automationPageId,
        pageTestTag = "settings_adb_preauth_permissions_page",
        listTestTag = "settings_adb_preauth_permissions_list",
        backTestTag = "adb_preauth_permissions_back_button",
        doneTestTag = "adb_preauth_permissions_done_button",
        backContentDescription = stringResource(R.string.settings_adb_session_back_desc),
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
        modifier = Modifier.uiAutomationTarget(
            targetId = SettingsSubPage.ADB_PREAUTH_PERMISSIONS.automationPageId,
            role = "region",
            label = title,
            interactive = false,
        ),
    ) {
        item(key = "adb_preauth_section") {
            AdbPreAuthSettingsSection(
                preAuthStore = preAuthStore,
                preAuthSessionController = preAuthSessionController,
                sessionActive = snapshot.isActive,
            )
        }
        item(key = "adb_session_core_scopes") {
            WeiloMochiListSection(
                header = stringResource(R.string.settings_adb_scopes_core_header),
                footer = stringResource(R.string.settings_adb_scopes_core_footer),
            ) {
                AdbScopeToggleRows(ADB_CORE_SCOPE_SPECS, snapshot, onToggleScope)
            }
        }
    }
}

@Composable
internal fun AdbPluginTestScopeSubPage(
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    val entryPoint = rememberAdbTestSessionEntryPoint()
    val sessionManager = entryPoint?.adbAutomationSessionManager()
    val fallbackFlow = remember { MutableStateFlow(AdbSessionSnapshot()) }
    val snapshot by (sessionManager?.sessionState ?: fallbackFlow).collectAsStateWithLifecycle()
    val title = stringResource(R.string.settings_adb_plugin_test_scope_title)

    SettingsSubPageScaffold(
        title = title,
        pageId = SettingsSubPage.ADB_PLUGIN_TEST_SCOPE.automationPageId,
        pageTestTag = "settings_adb_plugin_test_scope_page",
        listTestTag = "settings_adb_plugin_test_scope_list",
        backTestTag = "adb_plugin_test_scope_back_button",
        doneTestTag = "adb_plugin_test_scope_done_button",
        backContentDescription = stringResource(R.string.settings_adb_session_back_desc),
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
        modifier = Modifier.uiAutomationTarget(
            targetId = SettingsSubPage.ADB_PLUGIN_TEST_SCOPE.automationPageId,
            role = "region",
            label = title,
            interactive = false,
        ),
    ) {
        item(key = "adb_session_plugin_test_scopes") {
            AdbPluginTestScopeSection(entryPoint, snapshot)
        }
    }
}

@Composable
internal fun AdbMcpBridgeSubPage(
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    val entryPoint = rememberAdbTestSessionEntryPoint()
    val sessionManager = entryPoint?.adbAutomationSessionManager()
    val fallbackFlow = remember { MutableStateFlow(AdbSessionSnapshot()) }
    val snapshot by (sessionManager?.sessionState ?: fallbackFlow).collectAsStateWithLifecycle()
    val title = stringResource(R.string.settings_adb_mcp_bridge_title)

    SettingsSubPageScaffold(
        title = title,
        pageId = SettingsSubPage.ADB_MCP_BRIDGE.automationPageId,
        pageTestTag = "settings_adb_mcp_bridge_page",
        listTestTag = "settings_adb_mcp_bridge_list",
        backTestTag = "adb_mcp_bridge_back_button",
        doneTestTag = "adb_mcp_bridge_done_button",
        backContentDescription = stringResource(R.string.settings_adb_session_back_desc),
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
        modifier = Modifier.uiAutomationTarget(
            targetId = SettingsSubPage.ADB_MCP_BRIDGE.automationPageId,
            role = "region",
            label = title,
            interactive = false,
        ),
    ) {
        item(key = "adb_session_mcp_toggle") {
            WeiloMochiListSection(
                header = stringResource(R.string.settings_adb_mcp_bridge_title),
            ) {
                SettingsToggleRow(
                    title = stringResource(R.string.settings_adb_scope_mcp_loopback_title),
                    subtitle = stringResource(R.string.settings_adb_scope_mcp_loopback_subtitle),
                    checked = snapshot.isActive && snapshot.mcpBridgeEnabled,
                    enabled = snapshot.isActive,
                    testTag = "settings_adb_scope_mcp_loopback",
                    onCheckedChange = { enabled ->
                        sessionManager?.setMcpBridgeEnabled(enabled)
                        DebugEventRecorder.log("SETTINGS", "ADB scope mcp_loopback -> $enabled")
                    },
                )
            }
        }
        item(key = "adb_session_mcp_bridge") {
            AdbMcpBridgeCard(sessionManager, entryPoint?.loopbackMcpServer(), snapshot)
        }
    }
}

@Composable
internal fun AdbPlaylistGrantsSubPage(
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    val entryPoint = rememberAdbTestSessionEntryPoint()
    val sessionManager = entryPoint?.adbAutomationSessionManager()
    val fallbackFlow = remember { MutableStateFlow(AdbSessionSnapshot()) }
    val snapshot by (sessionManager?.sessionState ?: fallbackFlow).collectAsStateWithLifecycle()
    val onToggleScope: (AdbAutomationScope, Boolean) -> Unit = { scope, enabled ->
        sessionManager?.setScopeEnabled(scope, enabled)
        DebugEventRecorder.log("SETTINGS", "ADB scope ${scope.wireName} -> $enabled")
    }
    val title = stringResource(R.string.settings_adb_playlist_grants_title)

    SettingsSubPageScaffold(
        title = title,
        pageId = SettingsSubPage.ADB_PLAYLIST_GRANTS.automationPageId,
        pageTestTag = "settings_adb_playlist_grants_page",
        listTestTag = "settings_adb_playlist_grants_list",
        backTestTag = "adb_playlist_grants_back_button",
        doneTestTag = "adb_playlist_grants_done_button",
        backContentDescription = stringResource(R.string.settings_adb_session_back_desc),
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
        modifier = Modifier.uiAutomationTarget(
            targetId = SettingsSubPage.ADB_PLAYLIST_GRANTS.automationPageId,
            role = "region",
            label = title,
            interactive = false,
        ),
    ) {
        item(key = "adb_session_playlist_scopes") {
            WeiloMochiListSection(
                header = stringResource(R.string.settings_adb_scopes_playlist_bridge_header),
                footer = stringResource(R.string.settings_adb_scopes_playlist_bridge_footer),
            ) {
                AdbScopeToggleRows(ADB_PLAYLIST_SCOPE_SPECS, snapshot, onToggleScope)
            }
        }
        item(key = "adb_session_playlist_grants") {
            AdbPlaylistGrantsCard(
                sessionManager = sessionManager,
                pluginManager = entryPoint?.optionalPluginManager()?.orElse(null),
                serverRepository = entryPoint?.serverRepository(),
                sessionCoordinator = entryPoint?.serverSessionCoordinator(),
                snapshot = snapshot,
            )
        }
    }
}
