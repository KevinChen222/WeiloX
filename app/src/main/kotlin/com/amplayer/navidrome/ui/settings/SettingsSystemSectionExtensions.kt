package com.amplayer.navidrome.ui.settings

import androidx.annotation.StringRes
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import java.util.Locale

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
