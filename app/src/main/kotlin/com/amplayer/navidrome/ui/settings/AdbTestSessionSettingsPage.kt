package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.uiAutomationTarget
import com.amplayer.navidrome.core.automation.mcp.LoopbackMcpServer
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthConfig
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.SettingsChip
import com.amplayer.navidrome.ui.SettingsToggleRow
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.theme.MochiTheme

private const val DEFAULT_SESSION_MINUTES = 15
private const val MILLIS_PER_MINUTE = 60_000L
private const val COUNTDOWN_REFRESH_INTERVAL_MS = 1_000L

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface AdbTestSessionEntryPoint {
    fun adbAutomationSessionManager(): AdbAutomationSessionManager
    fun adbPreAuthStore(): AdbPreAuthStore
    fun adbPreAuthSessionController(): AdbPreAuthSessionController
    fun optionalPluginManager(): Optional<PluginManager>
    fun serverSessionCoordinator(): ServerSessionCoordinator
    fun loopbackMcpServer(): LoopbackMcpServer
}

@Composable
internal fun rememberAdbTestSessionEntryPoint(): AdbTestSessionEntryPoint? {
    val context = LocalContext.current
    return remember(context) {
        val appContext = context.applicationContext ?: context
        try {
            EntryPointAccessors.fromApplication(appContext, AdbTestSessionEntryPoint::class.java)
        } catch (_: IllegalStateException) {
            null
        }
    }
}

@Composable
internal fun rememberAdbAutomationSessionManager(): AdbAutomationSessionManager? =
    rememberAdbTestSessionEntryPoint()?.adbAutomationSessionManager()

@Composable
internal fun AdbTestSessionSettingsPage(
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
    onOpenChildPage: (SettingsSubPage) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    val entryPoint = rememberAdbTestSessionEntryPoint()
    val sessionManager = entryPoint?.adbAutomationSessionManager()
    val preAuthStore = entryPoint?.adbPreAuthStore()
    val fallbackFlow = remember { MutableStateFlow(AdbSessionSnapshot()) }
    val preAuthFallbackFlow = remember { MutableStateFlow(AdbPreAuthConfig()) }
    val snapshot by (sessionManager?.sessionState ?: fallbackFlow).collectAsStateWithLifecycle()
    val preAuthConfig by (preAuthStore?.configState ?: preAuthFallbackFlow).collectAsStateWithLifecycle()
    var selectedDurationMinutes by rememberSaveable { mutableIntStateOf(DEFAULT_SESSION_MINUTES) }

    LaunchedEffect(sessionManager, snapshot.isActive, snapshot.expiresAtElapsedMs) {
        if (sessionManager == null || !snapshot.isActive) return@LaunchedEffect
        while (true) {
            val updated = sessionManager.refreshExpiryIfNeeded()
            if (!updated.isActive) break
            delay(COUNTDOWN_REFRESH_INTERVAL_MS)
        }
    }

    val tileBgAlpha = if (colors.isDark) 0.22f else 0.12f
    val adbSessionTitle = stringResource(R.string.settings_adb_session_title)
    val enabledCoreScopesCount = if (snapshot.isActive) {
        ADB_CORE_SCOPE_SPECS.count { it.scope in snapshot.grantedScopes }
    } else {
        0
    }
    val preAuthSummary = if (preAuthConfig.enabled) {
        stringResource(R.string.settings_adb_summary_preauth_and_scopes, enabledCoreScopesCount, ADB_CORE_SCOPE_SPECS.size)
    } else {
        stringResource(R.string.settings_adb_summary_scopes_ratio, enabledCoreScopesCount, ADB_CORE_SCOPE_SPECS.size)
    }
    val pluginTestAllowedCount = preAuthConfig.allowedPluginTestIds.size
    val pluginTestSummary = if (pluginTestAllowedCount > 0) {
        stringResource(R.string.settings_adb_summary_plugins_count, pluginTestAllowedCount)
    } else {
        stringResource(R.string.settings_adb_summary_disabled)
    }
    val mcpSummary = if (snapshot.isActive && snapshot.mcpBridgeEnabled) {
        stringResource(R.string.settings_adb_summary_enabled)
    } else {
        stringResource(R.string.settings_adb_summary_disabled)
    }
    val activePlaylistGrants = snapshot.playlistGrants.values.count { it.hasAnyPermission }
    val activePlaylistScopes = if (snapshot.isActive) {
        ADB_PLAYLIST_SCOPE_SPECS.count { it.scope in snapshot.grantedScopes }
    } else {
        0
    }
    val playlistSummary = when {
        activePlaylistGrants > 0 -> stringResource(R.string.settings_adb_summary_grants_count, activePlaylistGrants)
        activePlaylistScopes > 0 -> stringResource(
            R.string.settings_adb_summary_scopes_ratio,
            activePlaylistScopes,
            ADB_PLAYLIST_SCOPE_SPECS.size,
        )
        else -> stringResource(R.string.settings_adb_summary_disabled)
    }

    SettingsSubPageScaffold(
        title = adbSessionTitle,
        pageId = SettingsSubPage.ADB_TEST_SESSION.automationPageId,
        pageTestTag = "settings_adb_test_session_page",
        listTestTag = "settings_adb_test_session_list",
        backTestTag = "adb_session_back_button",
        doneTestTag = "adb_session_done_button",
        backContentDescription = stringResource(R.string.settings_adb_session_back_desc),
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
        modifier = modifier.uiAutomationTarget(
            targetId = SettingsSubPage.ADB_TEST_SESSION.automationPageId,
            role = "region",
            label = adbSessionTitle,
            interactive = false,
        ),
    ) {
        item(key = "adb_session_control") {
            AdbSessionControlSection(
                snapshot = snapshot,
                selectedDurationMinutes = selectedDurationMinutes,
                onSelectDurationMinutes = { selectedDurationMinutes = it },
                onStartSession = {
                    sessionManager?.startSession(
                        scopes = setOf(AdbAutomationScope.UI_READ_NAV),
                        ttlMs = selectedDurationMinutes * MILLIS_PER_MINUTE,
                        enableMcpBridge = false,
                    )
                    DebugEventRecorder.log("SETTINGS", "ADB session started (${selectedDurationMinutes}m)")
                    toastController.showSuccess(
                        context.getString(R.string.settings_adb_session_started_toast, selectedDurationMinutes),
                    )
                },
                onRevokeSession = {
                    sessionManager?.revokeSession()
                    DebugEventRecorder.log("SETTINGS", "ADB session revoked by user")
                    toastController.showInfo(context.getString(R.string.settings_adb_session_revoked_toast))
                },
            )
        }

        item(key = "adb_session_config_entries") {
            WeiloMochiListSection(
                header = stringResource(R.string.settings_adb_config_section_header),
                footer = stringResource(R.string.settings_adb_config_section_footer),
            ) {
                SettingsCategoryEntryRow(
                    title = stringResource(R.string.settings_adb_preauth_permissions_title),
                    subtitle = stringResource(R.string.settings_adb_preauth_permissions_subtitle),
                    value = preAuthSummary,
                    iconSpec = WeiloMochiIcons.ShieldCheckmark,
                    iconTint = Color(0xFF007AFF),
                    iconContainerColor = Color(0xFF007AFF).copy(alpha = tileBgAlpha),
                    testTag = "settings_adb_open_preauth_permissions",
                    automationTargetId = SettingsSubPage.ADB_PREAUTH_PERMISSIONS.automationPageId,
                    protectedFromMutation = true,
                    onClick = { onOpenChildPage(SettingsSubPage.ADB_PREAUTH_PERMISSIONS) },
                )
                SettingsCategoryEntryRow(
                    title = stringResource(R.string.settings_adb_plugin_test_scope_title),
                    subtitle = stringResource(R.string.settings_adb_plugin_test_scope_subtitle),
                    value = pluginTestSummary,
                    iconSpec = WeiloMochiIcons.ExtensionPuzzle,
                    iconTint = Color(0xFFAF52DE),
                    iconContainerColor = Color(0xFFAF52DE).copy(alpha = tileBgAlpha),
                    testTag = "settings_adb_open_plugin_test_scope",
                    automationTargetId = SettingsSubPage.ADB_PLUGIN_TEST_SCOPE.automationPageId,
                    protectedFromMutation = true,
                    onClick = { onOpenChildPage(SettingsSubPage.ADB_PLUGIN_TEST_SCOPE) },
                )
                SettingsCategoryEntryRow(
                    title = stringResource(R.string.settings_adb_mcp_bridge_title),
                    subtitle = stringResource(R.string.settings_adb_mcp_bridge_subtitle),
                    value = mcpSummary,
                    iconSpec = WeiloMochiIcons.Link,
                    iconTint = Color(0xFF34C759),
                    iconContainerColor = Color(0xFF34C759).copy(alpha = tileBgAlpha),
                    testTag = "settings_adb_open_mcp_bridge",
                    automationTargetId = SettingsSubPage.ADB_MCP_BRIDGE.automationPageId,
                    protectedFromMutation = true,
                    onClick = { onOpenChildPage(SettingsSubPage.ADB_MCP_BRIDGE) },
                )
                SettingsCategoryEntryRow(
                    title = stringResource(R.string.settings_adb_playlist_grants_title),
                    subtitle = stringResource(R.string.settings_adb_playlist_grants_subtitle),
                    value = playlistSummary,
                    iconSpec = WeiloMochiIcons.ListView,
                    iconTint = Color(0xFFFF9500),
                    iconContainerColor = Color(0xFFFF9500).copy(alpha = tileBgAlpha),
                    testTag = "settings_adb_open_playlist_grants",
                    automationTargetId = SettingsSubPage.ADB_PLAYLIST_GRANTS.automationPageId,
                    protectedFromMutation = true,
                    onClick = { onOpenChildPage(SettingsSubPage.ADB_PLAYLIST_GRANTS) },
                )
            }
        }

        item(key = "adb_session_security_notice") {
            AdbSecurityNoticeSection()
        }
    }
}

@Composable
private fun AdbSessionControlSection(
    snapshot: AdbSessionSnapshot,
    selectedDurationMinutes: Int,
    onSelectDurationMinutes: (Int) -> Unit,
    onStartSession: () -> Unit,
    onRevokeSession: () -> Unit,
) {
    val colors = AmTheme.colors
    val statusText = if (snapshot.isActive) {
        stringResource(R.string.settings_adb_session_state_active)
    } else {
        stringResource(R.string.settings_adb_session_state_inactive)
    }
    val remainingValue = if (snapshot.isActive) {
        formatAdbSessionRemainingDuration(snapshot.remainingDurationMs)
    } else {
        stringResource(R.string.settings_adb_session_remaining_none)
    }

    WeiloMochiListSection(
        header = stringResource(R.string.settings_adb_session_control_header),
        footer = stringResource(R.string.settings_adb_session_control_footer),
    ) {
        WeiloMochiListRow(
            title = stringResource(R.string.settings_adb_session_state_title),
            trailing = {
                MochiListStatusChip(
                    text = statusText,
                    containerColor = if (snapshot.isActive) {
                        colors.brandPrimary.copy(alpha = if (colors.isDark) 0.24f else 0.14f)
                    } else {
                        colors.labelTertiary.copy(alpha = if (colors.isDark) 0.20f else 0.12f)
                    },
                    contentColor = if (snapshot.isActive) colors.brandPrimary else colors.labelSecondary,
                    modifier = Modifier.testTag("settings_adb_session_status_badge"),
                )
            },
        )
        WeiloMochiListRow(
            title = stringResource(R.string.settings_adb_session_remaining_title),
            value = remainingValue,
            modifier = Modifier.testTag("settings_adb_session_remaining_row"),
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_adb_session_duration_title),
                style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.Medium),
                color = colors.labelSecondary,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (preset in ADB_DURATION_PRESETS) {
                    SettingsChip(
                        label = stringResource(preset.labelRes),
                        selected = selectedDurationMinutes == preset.minutes,
                        onClick = { onSelectDurationMinutes(preset.minutes) },
                        modifier = Modifier.weight(1f).testTag(preset.testTag),
                    )
                }
            }
            WeiloMochiButton(
                onClick = onStartSession,
                style = if (snapshot.isActive) MochiButtonStyle.Tonal else MochiButtonStyle.Filled,
                hapticOnClick = true,
                modifier = Modifier.fillMaxWidth().testTag("settings_adb_session_start_button"),
            ) {
                Text(
                    text = stringResource(
                        if (snapshot.isActive) R.string.settings_adb_session_restart_button else R.string.settings_adb_session_start_button,
                    ),
                    style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                )
            }
            WeiloMochiButton(
                onClick = onRevokeSession,
                enabled = snapshot.isActive,
                style = if (snapshot.isActive) MochiButtonStyle.Filled else MochiButtonStyle.Tonal,
                destructive = true,
                hapticOnClick = true,
                modifier = Modifier.fillMaxWidth().testTag("settings_adb_session_revoke_button"),
            ) {
                Text(
                    text = stringResource(R.string.settings_adb_session_end_current_button),
                    style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                )
            }
            Text(
                text = stringResource(R.string.settings_adb_session_end_current_hint),
                style = MochiTheme.textStyles.footnote,
                color = colors.labelSecondary,
            )
        }
    }
}

@Composable
internal fun AdbScopeToggleRows(
    specs: List<AdbScopeToggleSpec>,
    snapshot: AdbSessionSnapshot,
    onToggleScope: (AdbAutomationScope, Boolean) -> Unit,
) {
    val active = snapshot.isActive
    for (spec in specs) {
        SettingsToggleRow(
            title = stringResource(spec.titleRes),
            subtitle = stringResource(spec.subtitleRes),
            checked = active && spec.scope in snapshot.grantedScopes,
            enabled = active,
            testTag = spec.testTag,
            onCheckedChange = { onToggleScope(spec.scope, it) },
        )
    }
}

@Composable
private fun AdbSecurityNoticeSection() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        WeiloMochiTipBanner(
            title = stringResource(R.string.settings_adb_security_banner_title),
            message = stringResource(R.string.settings_adb_security_banner_message),
            tone = WeiloTipBannerTone.Info,
            modifier = Modifier.testTag("settings_adb_security_banner"),
        )
        WeiloMochiListSection(header = stringResource(R.string.settings_adb_security_header)) {
            WeiloMochiListRow(
                title = stringResource(R.string.settings_adb_security_memory_title),
                subtitle = stringResource(R.string.settings_adb_security_memory_subtitle),
            )
            WeiloMochiListRow(
                title = stringResource(R.string.settings_adb_security_shell_title),
                subtitle = stringResource(R.string.settings_adb_security_shell_subtitle),
            )
        }
    }
}
