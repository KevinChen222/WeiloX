package com.amplayer.navidrome.ui.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.SettingsNavigationRow
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow

internal data class AdbScopeToggleSpec(
    val scope: AdbAutomationScope,
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int,
    val testTag: String,
)

internal data class AdbDurationPreset(
    val minutes: Int,
    @StringRes val labelRes: Int,
    val testTag: String,
)

internal val ADB_DURATION_PRESETS: List<AdbDurationPreset> = listOf(
    AdbDurationPreset(15, R.string.settings_adb_session_duration_15m, "settings_adb_duration_15m"),
    AdbDurationPreset(30, R.string.settings_adb_session_duration_30m, "settings_adb_duration_30m"),
    AdbDurationPreset(60, R.string.settings_adb_session_duration_60m, "settings_adb_duration_60m"),
)

internal val ADB_CORE_SCOPE_SPECS: List<AdbScopeToggleSpec> = listOf(
    AdbScopeToggleSpec(
        AdbAutomationScope.UI_READ_NAV,
        R.string.settings_adb_scope_ui_read_nav_title,
        R.string.settings_adb_scope_ui_read_nav_subtitle,
        "settings_adb_scope_ui_read_nav",
    ),
    AdbScopeToggleSpec(
        AdbAutomationScope.UI_ACT,
        R.string.settings_adb_scope_ui_act_title,
        R.string.settings_adb_scope_ui_act_subtitle,
        "settings_adb_scope_ui_act",
    ),
    AdbScopeToggleSpec(
        AdbAutomationScope.DIAGNOSTICS,
        R.string.settings_adb_scope_diagnostics_title,
        R.string.settings_adb_scope_diagnostics_subtitle,
        "settings_adb_scope_diagnostics",
    ),
    AdbScopeToggleSpec(
        AdbAutomationScope.SCREENSHOTS,
        R.string.settings_adb_scope_screenshots_title,
        R.string.settings_adb_scope_screenshots_subtitle,
        "settings_adb_scope_screenshots",
    ),
    AdbScopeToggleSpec(
        AdbAutomationScope.SCREENRECORD,
        R.string.settings_adb_scope_screenrecord_title,
        R.string.settings_adb_scope_screenrecord_subtitle,
        "settings_adb_scope_screenrecord",
    ),
    AdbScopeToggleSpec(
        AdbAutomationScope.PLUGIN_INSTALL,
        R.string.settings_adb_scope_plugin_install_title,
        R.string.settings_adb_scope_plugin_install_subtitle,
        "settings_adb_scope_plugin_install",
    ),
)

internal val ADB_PLAYLIST_SCOPE_SPECS: List<AdbScopeToggleSpec> = listOf(
    AdbScopeToggleSpec(
        AdbAutomationScope.PLAYLIST_READ,
        R.string.settings_adb_scope_playlist_read_title,
        R.string.settings_adb_scope_playlist_read_subtitle,
        "settings_adb_scope_playlist_read",
    ),
    AdbScopeToggleSpec(
        AdbAutomationScope.PLAYLIST_WRITE,
        R.string.settings_adb_scope_playlist_write_title,
        R.string.settings_adb_scope_playlist_write_subtitle,
        "settings_adb_scope_playlist_write",
    ),
    AdbScopeToggleSpec(
        AdbAutomationScope.PLAYLIST_NAV,
        R.string.settings_adb_scope_playlist_nav_title,
        R.string.settings_adb_scope_playlist_nav_subtitle,
        "settings_adb_scope_playlist_nav",
    ),
)

internal fun formatAdbSessionRemainingDuration(remainingMs: Long): String {
    val totalSeconds = (remainingMs.coerceAtLeast(0L) + 999L) / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

@Composable
internal fun SettingsSystemSection(
    pluginDiagnosticsAvailable: Boolean,
    allPluginLogCount: Int,
    onOpenPluginDiagnostics: () -> Unit,
    onOpenAdbTestSession: () -> Unit,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    val sessionManager = rememberAdbAutomationSessionManager()
    val fallbackFlow = remember { MutableStateFlow(AdbSessionSnapshot()) }
    val adbSnapshot by (sessionManager?.sessionState ?: fallbackFlow).collectAsStateWithLifecycle()

    LaunchedEffect(sessionManager) {
        sessionManager?.refreshExpiryIfNeeded()
    }

    WeiloMochiListSection(header = stringResource(R.string.settings_section_system)) {
        SettingsNavigationRow(
            title = stringResource(R.string.settings_system_keepalive_title),
            titleColor = colors.labelPrimary,
            testTag = "settings_coloros_keepalive",
            onClick = {
                DebugEventRecorder.log("SETTINGS", "Open ColorOS keep-alive guide")
                if (!ColorOsKeepAliveHelper.openBatteryKeepAliveSettings(context)) {
                    toastController.showInfo(
                        context.getString(R.string.settings_system_keepalive_fallback_toast),
                    )
                }
            },
        )
        if (pluginDiagnosticsAvailable) {
            WeiloMochiListRow(
                title = stringResource(R.string.plugin_diag_settings_row_title),
                subtitle = stringResource(R.string.plugin_diag_settings_row_subtitle),
                value = stringResource(R.string.plugin_diag_entries_count, allPluginLogCount),
                chevron = true,
                onClick = onOpenPluginDiagnostics,
                modifier = Modifier.testTag("settings_export_plugin_logs"),
            )
        }
        WeiloMochiListRow(
            title = stringResource(R.string.settings_adb_session_row_title),
            subtitle = stringResource(R.string.settings_adb_session_row_subtitle),
            value = if (adbSnapshot.isActive) {
                stringResource(R.string.settings_adb_session_status_active)
            } else {
                stringResource(R.string.settings_adb_session_status_off)
            },
            chevron = true,
            onClick = {
                DebugEventRecorder.log("SETTINGS", "Open ADB Test Session")
                onOpenAdbTestSession()
            },
            modifier = Modifier.testTag("settings_adb_test_session"),
        )
    }
}
