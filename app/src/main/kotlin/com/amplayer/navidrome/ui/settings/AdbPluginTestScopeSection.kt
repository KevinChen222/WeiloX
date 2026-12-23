package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.uiAutomationTarget
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthConfig
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.SettingsToggleRow
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme

@Composable
internal fun AdbPluginTestScopeSection(
    entryPoint: AdbTestSessionEntryPoint?,
    snapshot: AdbSessionSnapshot,
) {
    AdbPluginTestScopeSection(
        sessionManager = entryPoint?.adbAutomationSessionManager(),
        preAuthStore = entryPoint?.adbPreAuthStore(),
        preAuthSessionController = entryPoint?.adbPreAuthSessionController(),
        pluginManager = entryPoint?.optionalPluginManager()?.orElse(null),
        snapshot = snapshot,
    )
}

@Composable
internal fun AdbPluginTestScopeSection(
    sessionManager: AdbAutomationSessionManager?,
    preAuthStore: AdbPreAuthStore?,
    preAuthSessionController: AdbPreAuthSessionController?,
    pluginManager: PluginManager?,
    snapshot: AdbSessionSnapshot,
) {
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val fallbackPreAuth = remember { MutableStateFlow(AdbPreAuthConfig()) }
    val preAuthConfig by (preAuthStore?.configState ?: fallbackPreAuth).collectAsStateWithLifecycle()
    val fallbackPlugins = remember {
        MutableStateFlow<ImmutableList<InstalledPlugin>>(persistentListOf())
    }
    val installedPlugins by (pluginManager?.installedPlugins ?: fallbackPlugins)
        .collectAsStateWithLifecycle()
    val controller = remember(sessionManager, preAuthStore, preAuthSessionController) {
        AdbPluginTestScopeController(
            sessionManager = sessionManager,
            preAuthStore = preAuthStore,
            preAuthSessionController = preAuthSessionController,
        )
    }
    val uiState = remember(snapshot, preAuthConfig, installedPlugins, preAuthStore) {
        controller.buildState(
            snapshot = snapshot,
            preAuthConfig = preAuthConfig,
            installedPlugins = installedPlugins,
        )
    }
    val regionLabel = stringResource(R.string.settings_adb_plugin_test_section_header)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .uiAutomationTarget(
                targetId = ADB_PLUGIN_TEST_REGION_TARGET_ID,
                role = "region",
                label = regionLabel,
                interactive = false,
            )
            .testTag("settings_adb_plugin_test_section"),
        verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
    ) {
        AdbPluginTestLiveScopesCard(
            uiState = uiState,
            onToggleLiveScope = { scope, enabled ->
                if (controller.setLiveScopeEnabled(scope, enabled)) {
                    DebugEventRecorder.log("SETTINGS", "ADB scope ${scope.wireName} -> $enabled")
                }
            },
        )
        AdbPluginTestPreAuthCard(
            uiState = uiState,
            onTogglePreAuthRead = { enabled ->
                if (controller.setPreAuthScopeEnabled(AdbAutomationScope.PLUGIN_TEST_READ, enabled)) {
                    DebugEventRecorder.log(
                        "SETTINGS",
                        "ADB pre-auth scope ${AdbAutomationScope.PLUGIN_TEST_READ.wireName} -> $enabled",
                    )
                }
            },
            onAddPluginTestId = { pluginId ->
                if (controller.addPreAuthorizedPluginTestId(pluginId)) {
                    DebugEventRecorder.log(
                        "SETTINGS",
                        "ADB pre-auth plugin test allowlist added: $pluginId",
                    )
                    toastController.showSuccess(
                        context.getString(
                            R.string.settings_adb_preauth_plugin_test_added_toast,
                            pluginId,
                        ),
                    )
                }
            },
            onRemovePluginTestId = { pluginId ->
                if (controller.removePreAuthorizedPluginTestId(pluginId)) {
                    DebugEventRecorder.log(
                        "SETTINGS",
                        "ADB pre-auth plugin test allowlist removed: $pluginId",
                    )
                    toastController.showInfo(
                        context.getString(
                            R.string.settings_adb_preauth_plugin_test_removed_toast,
                            pluginId,
                        ),
                    )
                }
            },
        )
    }
}

@Composable
private fun AdbPluginTestLiveScopesCard(
    uiState: AdbPluginTestScopeUiState,
    onToggleLiveScope: (AdbAutomationScope, Boolean) -> Unit,
) {
    WeiloMochiListSection(
        header = stringResource(R.string.settings_adb_plugin_test_section_header),
        footer = stringResource(R.string.settings_adb_plugin_test_section_footer),
    ) {
        SettingsToggleRow(
            title = stringResource(R.string.settings_adb_scope_plugin_test_read_title),
            subtitle = stringResource(R.string.settings_adb_scope_plugin_test_read_subtitle),
            checked = uiState.liveReadEnabled,
            enabled = uiState.sessionActive,
            testTag = ADB_PLUGIN_TEST_READ_LIVE_TAG,
            onCheckedChange = { enabled ->
                onToggleLiveScope(AdbAutomationScope.PLUGIN_TEST_READ, enabled)
            },
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_adb_scope_plugin_test_playback_title),
            subtitle = stringResource(R.string.settings_adb_scope_plugin_test_playback_subtitle),
            checked = uiState.livePlaybackEnabled,
            enabled = uiState.sessionActive,
            testTag = ADB_PLUGIN_TEST_PLAYBACK_LIVE_TAG,
            onCheckedChange = { enabled ->
                onToggleLiveScope(AdbAutomationScope.PLUGIN_TEST_PLAYBACK, enabled)
            },
        )
    }
}

@Composable
private fun AdbPluginTestPreAuthCard(
    uiState: AdbPluginTestScopeUiState,
    onTogglePreAuthRead: (Boolean) -> Unit,
    onAddPluginTestId: (String) -> Unit,
    onRemovePluginTestId: (String) -> Unit,
) {
    val preAuthSubtitle = if (uiState.allowedPluginTestIds.isEmpty()) {
        stringResource(R.string.settings_adb_preauth_scope_plugin_test_read_subtitle)
    } else {
        stringResource(
            R.string.settings_adb_preauth_scope_plugin_test_read_count,
            uiState.allowedPluginTestIds.size,
        )
    }

    WeiloMochiListSection(
        header = stringResource(R.string.settings_adb_plugin_test_preauth_header),
        footer = stringResource(R.string.settings_adb_plugin_test_preauth_footer),
    ) {
        SettingsToggleRow(
            title = stringResource(R.string.settings_adb_preauth_scope_plugin_test_read_title),
            subtitle = preAuthSubtitle,
            checked = uiState.preAuthReadEnabled,
            enabled = uiState.preAuthAvailable,
            testTag = ADB_PLUGIN_TEST_READ_PREAUTH_TAG,
            onCheckedChange = onTogglePreAuthRead,
        )
        if (uiState.showPluginTestAllowlist) {
            AdbPluginTestAllowlistBlock(
                uiState = uiState,
                onAddPluginTestId = onAddPluginTestId,
                onRemovePluginTestId = onRemovePluginTestId,
            )
        }
        WeiloMochiListRow(
            title = stringResource(R.string.settings_adb_preauth_plugin_test_live_only_title),
            subtitle = stringResource(R.string.settings_adb_preauth_plugin_test_live_only_subtitle),
            modifier = Modifier.testTag(ADB_PLUGIN_TEST_LIVE_ONLY_NOTICE_TAG),
        )
    }
}

@Composable
private fun AdbPluginTestAllowlistBlock(
    uiState: AdbPluginTestScopeUiState,
    onAddPluginTestId: (String) -> Unit,
    onRemovePluginTestId: (String) -> Unit,
) {
    val colors = AmTheme.colors
    val allowlistLabel = stringResource(
        R.string.settings_adb_preauth_plugin_test_allowlist_title,
        uiState.allowedPluginTestIds.size,
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .uiAutomationTarget(
                targetId = ADB_PLUGIN_TEST_ALLOWLIST_TARGET_ID,
                role = "region",
                label = allowlistLabel,
                interactive = false,
            )
            .testTag(ADB_PLUGIN_TEST_ALLOWLIST_BLOCK_TAG),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = allowlistLabel,
            style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.Medium),
            color = colors.labelSecondary,
        )
        if (uiState.allowedPluginTestIds.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_adb_preauth_plugin_test_allowlist_empty),
                style = MochiTheme.textStyles.footnote,
                color = colors.labelTertiary,
            )
        } else {
            Text(
                text = stringResource(R.string.settings_adb_preauth_plugin_test_allowlist_hint),
                style = MochiTheme.textStyles.footnote,
                color = colors.labelSecondary,
            )
            WeiloMochiChipGroup(
                wrap = true,
                contentPadding = PaddingValues(0.dp),
                spacing = 8.dp,
            ) {
                for (pluginId in uiState.allowedPluginTestIds) {
                    WeiloMochiChip(
                        label = uiState.resolveAllowedChipLabel(pluginId),
                        selected = true,
                        enabled = uiState.preAuthAvailable,
                        onClick = { onRemovePluginTestId(pluginId) },
                        leadingIcon = {
                            Image(
                                painter = rememberVectorPainter(AmIcons.Close),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.brandPrimary),
                                modifier = Modifier.size(12.dp),
                            )
                        },
                        modifier = Modifier.testTag(adbPluginTestAllowedChipTag(pluginId)),
                    )
                }
            }
        }
        if (uiState.installedCandidates.isEmpty() && uiState.allowedPluginTestIds.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_adb_preauth_plugin_test_no_installed),
                style = MochiTheme.textStyles.footnote,
                color = colors.labelTertiary,
            )
        } else if (uiState.addableCandidates.isNotEmpty()) {
            Text(
                text = stringResource(R.string.settings_adb_preauth_plugin_test_add_title),
                style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.Medium),
                color = colors.labelSecondary,
            )
            Text(
                text = stringResource(R.string.settings_adb_preauth_plugin_test_add_hint),
                style = MochiTheme.textStyles.footnote,
                color = colors.labelSecondary,
            )
            WeiloMochiChipGroup(
                wrap = true,
                contentPadding = PaddingValues(0.dp),
                spacing = 8.dp,
            ) {
                for (candidate in uiState.addableCandidates) {
                    WeiloMochiChip(
                        label = candidate.formatChipLabel(),
                        selected = false,
                        enabled = uiState.preAuthAvailable,
                        onClick = { onAddPluginTestId(candidate.pluginId) },
                        modifier = Modifier.testTag(adbPluginTestAddChipTag(candidate.pluginId)),
                    )
                }
            }
        }
    }
}
