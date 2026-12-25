package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.BuildConfig
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.ui.server.displayName
import com.amplayer.navidrome.ui.server.extractReadableHost
import com.amplayer.navidrome.ui.server.resolveActiveEndpoint
import com.amplayer.navidrome.update.UpdateCheckStatus
import kotlinx.coroutines.flow.MutableStateFlow
import ui.feice.mochi.list.MochiListStatusChip

private val TileBlue = Color(0xFF007AFF)
private val TileIndigo = Color(0xFF5856D6)
private val TilePurple = Color(0xFFAF52DE)
private val TilePink = Color(0xFFFF2D55)
private val TileOrange = Color(0xFFFF9500)
private val TileTeal = Color(0xFF30B0C7)
private val TileGreen = Color(0xFF34C759)
private val TileSlate = Color(0xFF8E8E93)

internal fun LazyListScope.settingsHomeItems(
    sourceState: SettingsSourceState,
    appearanceState: SettingsAppearanceState,
    playbackSettings: PlaybackSettings,
    lyricsPreferences: LyricsPreferences,
    storageDisplayState: SettingsStorageDisplayState,
    pluginDiagnosticsAvailable: Boolean,
    allPluginLogCount: Int,
    updateCheckStatus: UpdateCheckStatus,
    onOpenServerManager: () -> Unit,
    onOpenSubPage: (SettingsSubPage) -> Unit,
) {
    item(key = "settings_home_sources_data") {
        SettingsHomeSourcesDataGroup(
            sourceState = sourceState,
            onOpenServerManager = onOpenServerManager,
            onOpenSubPage = onOpenSubPage,
        )
    }
    item(key = "settings_home_experience") {
        SettingsHomeExperienceGroup(
            appearanceState = appearanceState,
            playbackSettings = playbackSettings,
            lyricsPreferences = lyricsPreferences,
            storageDisplayState = storageDisplayState,
            onOpenSubPage = onOpenSubPage,
        )
    }
    item(key = "settings_home_system") {
        SettingsHomeSystemGroup(
            pluginDiagnosticsAvailable = pluginDiagnosticsAvailable,
            allPluginLogCount = allPluginLogCount,
            onOpenSubPage = onOpenSubPage,
        )
    }
    item(key = "settings_home_about") {
        SettingsHomeAboutGroup(
            updateCheckStatus = updateCheckStatus,
            onOpenSubPage = onOpenSubPage,
        )
    }
}

@Composable
private fun SettingsHomeSourcesDataGroup(
    sourceState: SettingsSourceState,
    onOpenServerManager: () -> Unit,
    onOpenSubPage: (SettingsSubPage) -> Unit,
) {
    val colors = AmTheme.colors
    val activeServer = sourceState.activeServer
    val sourceSummary = resolveActiveSourceSummary(
        activeServer = activeServer,
        activeRouteRuntime = sourceState.activeRouteRuntime,
        serverCount = sourceState.serverCount,
    )
    val tileBgAlpha = if (colors.isDark) 0.22f else 0.12f

    WeiloMochiListSection(header = stringResource(R.string.settings_home_group_sources_data)) {
        SettingsCategoryEntryRow(
            title = stringResource(R.string.settings_sources_manage_title),
            subtitle = sourceSummary,
            iconVector = AmIcons.Library,
            iconTint = colors.brandPrimary,
            iconContainerColor = colors.brandContainer,
            testTag = "settings_manage_servers",
            automationTargetId = "servers",
            onClick = onOpenServerManager,
        )
        if (activeServer != null && activeServer.isLocalFolder) {
            SettingsCategoryEntryRow(
                title = stringResource(R.string.settings_home_local_scanner_title),
                iconSpec = WeiloMochiIcons.Folder,
                iconTint = TileTeal,
                iconContainerColor = TileTeal.copy(alpha = tileBgAlpha),
                testTag = "settings_open_local_scanner",
                automationTargetId = "settings.local_scanner",
                onClick = { onOpenSubPage(SettingsSubPage.LOCAL_SCANNER) },
            )
        }
        SettingsCategoryEntryRow(
            title = stringResource(R.string.settings_home_backup_title),
            iconSpec = WeiloMochiIcons.CloudDownload,
            iconTint = TileBlue,
            iconContainerColor = TileBlue.copy(alpha = tileBgAlpha),
            testTag = "settings_open_backup",
            automationTargetId = "settings.backup",
            onClick = { onOpenSubPage(SettingsSubPage.BACKUP_RESTORE) },
        )
    }
}

@Composable
private fun SettingsHomeExperienceGroup(
    appearanceState: SettingsAppearanceState,
    playbackSettings: PlaybackSettings,
    lyricsPreferences: LyricsPreferences,
    storageDisplayState: SettingsStorageDisplayState,
    onOpenSubPage: (SettingsSubPage) -> Unit,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val tileBgAlpha = if (colors.isDark) 0.22f else 0.12f
    val themeSummary = when (appearanceState.themeMode) {
        AmThemeMode.SYSTEM -> stringResource(R.string.settings_theme_mode_system)
        AmThemeMode.LIGHT -> stringResource(R.string.settings_theme_mode_light)
        AmThemeMode.DARK -> stringResource(R.string.settings_theme_mode_dark)
        AmThemeMode.OLED_BLACK -> stringResource(R.string.settings_theme_mode_oled)
    }
    val originalQualityLabel = stringResource(R.string.settings_audio_original_quality)
    val playbackSummary = remember(playbackSettings, originalQualityLabel, context) {
        if (playbackSettings.directBypass) {
            context.getString(R.string.settings_dsp_status_direct_bypass)
        } else {
            localizedProfileLabel(playbackSettings.wifiProfile, originalQualityLabel)
        }
    }
    val onlineLyricsCount = (if (lyricsPreferences.enableLrcLib) 1 else 0) +
        (if (lyricsPreferences.enableAmllTtmlDb) 1 else 0)
    val lyricsSummary = if (onlineLyricsCount > 0) {
        stringResource(R.string.settings_lyrics_summary_sources_count, onlineLyricsCount)
    } else {
        stringResource(R.string.settings_lyrics_summary_local_only)
    }
    val totalStorageBytes = storageDisplayState.offlineDownloadsBytes +
        storageDisplayState.displayStreamBytes +
        storageDisplayState.displayOtherBytes
    val storageValue = if (playbackSettings.offlineMode) null else cacheUsageLabel(totalStorageBytes)
    val storageTrailing: (@Composable () -> Unit)? = if (playbackSettings.offlineMode) {
        {
            MochiListStatusChip(
                text = stringResource(R.string.settings_home_offline_mode_badge),
                containerColor = TileOrange.copy(alpha = tileBgAlpha),
                contentColor = TileOrange,
                modifier = Modifier.testTag("settings_home_offline_chip"),
            )
        }
    } else {
        null
    }

    WeiloMochiListSection(header = stringResource(R.string.settings_home_group_experience)) {
        SettingsCategoryEntryRow(
            title = stringResource(R.string.settings_home_appearance_title),
            value = themeSummary,
            iconSpec = WeiloMochiIcons.Palette,
            iconTint = TilePurple,
            iconContainerColor = TilePurple.copy(alpha = tileBgAlpha),
            testTag = "settings_open_appearance",
            automationTargetId = "settings.appearance",
            onClick = { onOpenSubPage(SettingsSubPage.APPEARANCE) },
        )
        SettingsCategoryEntryRow(
            title = stringResource(R.string.settings_home_playback_audio_title),
            value = playbackSummary,
            iconSpec = WeiloMochiIcons.MusicalNotes,
            iconTint = TilePink,
            iconContainerColor = TilePink.copy(alpha = tileBgAlpha),
            testTag = "settings_open_playback_audio",
            automationTargetId = "settings.playback_audio",
            onClick = { onOpenSubPage(SettingsSubPage.PLAYBACK_AUDIO) },
        )
        SettingsCategoryEntryRow(
            title = stringResource(R.string.settings_home_lyrics_title),
            value = lyricsSummary,
            iconVector = AmIcons.LyricsBubble,
            iconTint = TileIndigo,
            iconContainerColor = TileIndigo.copy(alpha = tileBgAlpha),
            testTag = "settings_open_lyrics",
            automationTargetId = "settings.lyrics",
            onClick = { onOpenSubPage(SettingsSubPage.LYRICS) },
        )
        SettingsCategoryEntryRow(
            title = stringResource(R.string.settings_home_storage_title),
            value = storageValue,
            trailing = storageTrailing,
            iconSpec = WeiloMochiIcons.Download,
            iconTint = TileOrange,
            iconContainerColor = TileOrange.copy(alpha = tileBgAlpha),
            testTag = "settings_open_storage",
            automationTargetId = "settings.storage",
            onClick = { onOpenSubPage(SettingsSubPage.OFFLINE_STORAGE) },
        )
    }
}

@Composable
private fun SettingsHomeSystemGroup(
    pluginDiagnosticsAvailable: Boolean,
    allPluginLogCount: Int,
    onOpenSubPage: (SettingsSubPage) -> Unit,
) {
    val colors = AmTheme.colors
    val tileBgAlpha = if (colors.isDark) 0.22f else 0.12f
    val sessionManager = rememberAdbAutomationSessionManager()
    val fallbackFlow = remember { MutableStateFlow(AdbSessionSnapshot()) }
    val adbSnapshot by (sessionManager?.sessionState ?: fallbackFlow).collectAsStateWithLifecycle()

    LaunchedEffect(sessionManager) {
        sessionManager?.refreshExpiryIfNeeded()
    }

    val systemValue = if (pluginDiagnosticsAvailable && allPluginLogCount > 0) {
        stringResource(R.string.plugin_diag_entries_count, allPluginLogCount)
    } else {
        null
    }
    val adbTrailing: (@Composable () -> Unit)? = if (adbSnapshot.isActive) {
        {
            MochiListStatusChip(
                text = stringResource(R.string.settings_adb_session_status_active),
                containerColor = TileGreen.copy(alpha = tileBgAlpha),
                contentColor = TileGreen,
                modifier = Modifier.testTag("settings_home_adb_active_chip"),
            )
        }
    } else {
        null
    }

    WeiloMochiListSection(header = stringResource(R.string.settings_home_group_system)) {
        SettingsCategoryEntryRow(
            title = stringResource(R.string.settings_home_system_compat_title),
            value = systemValue,
            iconSpec = WeiloMochiIcons.Settings,
            iconTint = TileSlate,
            iconContainerColor = TileSlate.copy(alpha = tileBgAlpha),
            testTag = "settings_open_system",
            automationTargetId = "settings.system",
            onClick = { onOpenSubPage(SettingsSubPage.SYSTEM_COMPAT) },
        )
        SettingsCategoryEntryRow(
            title = stringResource(R.string.settings_adb_session_row_title),
            value = if (adbSnapshot.isActive) null else stringResource(R.string.settings_adb_session_status_off),
            trailing = adbTrailing,
            iconSpec = WeiloMochiIcons.CodeSlash,
            iconTint = TileGreen,
            iconContainerColor = TileGreen.copy(alpha = tileBgAlpha),
            testTag = "settings_adb_test_session",
            automationTargetId = "settings.adb_test_session",
            protectedFromMutation = true,
            onClick = {
                DebugEventRecorder.log("SETTINGS", "Open ADB Test Session")
                onOpenSubPage(SettingsSubPage.ADB_TEST_SESSION)
            },
        )
    }
}

@Composable
private fun SettingsHomeAboutGroup(
    updateCheckStatus: UpdateCheckStatus,
    onOpenSubPage: (SettingsSubPage) -> Unit,
) {
    val colors = AmTheme.colors
    val tileBgAlpha = if (colors.isDark) 0.22f else 0.12f
    val valueText = when (updateCheckStatus) {
        UpdateCheckStatus.Checking,
        is UpdateCheckStatus.UpdateAvailable,
        -> null
        else -> "v${BuildConfig.VERSION_NAME}"
    }
    val trailing: (@Composable () -> Unit)? = when (updateCheckStatus) {
        UpdateCheckStatus.Checking -> {
            {
                WeiloMochiActivityIndicator(size = 16.dp, color = colors.brandPrimary)
            }
        }
        is UpdateCheckStatus.UpdateAvailable -> {
            {
                MochiListStatusChip(
                    text = "v${updateCheckStatus.release.version.rawNormalized}",
                    containerColor = colors.brandPrimary.copy(alpha = tileBgAlpha),
                    contentColor = colors.brandPrimary,
                    modifier = Modifier.testTag("settings_home_update_badge"),
                )
            }
        }
        else -> null
    }

    WeiloMochiListSection(header = stringResource(R.string.settings_home_group_about)) {
        SettingsCategoryEntryRow(
            title = stringResource(R.string.settings_home_about_title),
            value = valueText,
            trailing = trailing,
            iconSpec = WeiloMochiIcons.InfoCircle,
            iconTint = TileBlue,
            iconContainerColor = TileBlue.copy(alpha = tileBgAlpha),
            testTag = "settings_open_about",
            automationTargetId = "settings.about",
            onClick = { onOpenSubPage(SettingsSubPage.ABOUT_UPDATES) },
        )
    }
}

@Composable
private fun resolveActiveSourceSummary(
    activeServer: ServerConfig?,
    activeRouteRuntime: ServerRouteRuntimeState?,
    serverCount: Int,
): String {
    val countSuffix = if (serverCount > 1) {
        stringResource(R.string.settings_sources_count_suffix, serverCount)
    } else {
        ""
    }
    return when {
        activeServer == null -> stringResource(R.string.settings_sources_none_selected)
        activeServer.isLocalFolder -> {
            val count = LocalFolderManifestCodec.decode(activeServer.primaryUrl).size
            pluralStringResource(R.plurals.settings_sources_local_summary, count, activeServer.displayName(), count)
        }
        activeServer.isPlugin -> {
            stringResource(R.string.settings_sources_plugin_summary, activeServer.displayName(), countSuffix)
        }
        else -> {
            val activeEp = resolveActiveEndpoint(activeServer, activeRouteRuntime)
            val epLabel = activeEp?.effectiveLabel?.ifBlank { extractReadableHost(activeServer.primaryUrl) }
                ?: extractReadableHost(activeServer.primaryUrl)
            val latency = activeEp?.let { activeRouteRuntime?.endpointHealth?.get(it.id) }
                ?.takeIf { it.status == EndpointProbeStatus.REACHABLE }
                ?.latencyMs
            val routeSuffix = if (latency != null) "$epLabel (${latency}ms)" else epLabel
            stringResource(R.string.settings_sources_remote_summary, activeServer.displayName(), routeSuffix, countSuffix)
        }
    }
}
