package com.amplayer.navidrome.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloThemeRevealState
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.triggerWeiloThemeChange
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.data.AppLanguagePreference
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot
import com.amplayer.navidrome.ui.server.displayName
import com.amplayer.navidrome.ui.server.extractReadableHost
import com.amplayer.navidrome.ui.server.resolveActiveEndpoint
import com.amplayer.navidrome.ui.settings.AppLauncherIconSelector
import com.amplayer.navidrome.ui.settings.AudioCacheBreakdownExpandable
import com.amplayer.navidrome.ui.settings.LauncherIconSwitcher
import com.amplayer.navidrome.ui.settings.OtherCacheBreakdownExpandable
import com.amplayer.navidrome.ui.settings.PerSourceStorageUiState
import com.amplayer.navidrome.ui.settings.SettingsCacheQuotaBlock
import com.amplayer.navidrome.ui.settings.SettingsCacheRefreshPolicyBlock
import com.amplayer.navidrome.ui.settings.SettingsLiquidOptionMenuRow
import com.amplayer.navidrome.ui.settings.SettingsSlider
import com.amplayer.navidrome.ui.settings.ThemeModeMiniatureSelector
import com.amplayer.navidrome.ui.settings.audioCachePresets
import com.amplayer.navidrome.ui.settings.cacheUsageLabel
import com.amplayer.navidrome.ui.settings.otherCachePresets
import kotlin.math.roundToInt
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.list.MochiListColors
import ui.feice.mochi.list.MochiListSectionHeader
import ui.feice.mochi.shape.MochiRoundedRectangle

internal class SettingsStorageClearFeedbackState {
    var lastStreamClearWasScoped by mutableStateOf(false)
    var lastOtherClearWasScoped by mutableStateOf(false)
    var lastGlobalOtherSnapshotFreedBytes by mutableLongStateOf(0L)
}

@Composable
internal fun SettingsMusicSources(
    activeServer: ServerConfig?,
    activeRouteRuntime: ServerRouteRuntimeState?,
    serverCount: Int,
    onOpenServerManager: () -> Unit,
    onSetBackgroundCatalogSyncEnabled: (ServerId, Boolean) -> Unit,
) {
    val colors = AmTheme.colors
    val countSuffix = if (serverCount > 1) {
        stringResource(R.string.settings_sources_count_suffix, serverCount)
    } else {
        ""
    }
    val sourceSummary = when {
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

    val leadingTileShape = remember { MochiRoundedRectangle(6.25.dp) }
    WeiloMochiListSection(header = stringResource(R.string.settings_section_sources)) {
        WeiloMochiListRow(
            title = stringResource(R.string.settings_sources_manage_title),
            subtitle = sourceSummary,
            chevron = true,
            leading = {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .background(colors.brandContainer, leadingTileShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.Library),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.brandPrimary),
                        modifier = Modifier.size(16.dp),
                    )
                }
            },
            onClick = onOpenServerManager,
            modifier = Modifier.testTag("settings_manage_servers"),
        )
        if (activeServer != null && activeServer.isSubsonic) {
            SettingsToggleRow(
                title = stringResource(R.string.settings_background_catalog_sync_title),
                subtitle = stringResource(R.string.settings_background_catalog_sync_subtitle),
                checked = activeServer.backgroundCatalogSyncEnabled,
                testTag = "settings_background_catalog_sync_switch",
                onCheckedChange = { enabled ->
                    DebugEventRecorder.log(
                        "SETTINGS",
                        "BackgroundCatalogSync(${activeServer.id.value}) -> $enabled",
                    )
                    onSetBackgroundCatalogSyncEnabled(activeServer.id, enabled)
                },
            )
        }
    }
}

@Composable
internal fun SettingsAppearanceSection(
    themeMode: AmThemeMode,
    onSelectThemeMode: (AmThemeMode) -> Unit,
    resolvedAppLanguage: AppLanguagePreference,
    onSelectAppLanguage: (AppLanguagePreference) -> Unit,
    glassTier: LiquidGlassTier = LiquidGlassTier.Default,
    onSelectGlassTier: (LiquidGlassTier) -> Unit = {},
    glassBlurStrength: Float = AppUiPrefsSnapshot.DEFAULT_GLASS_BLUR_STRENGTH,
    onSetGlassBlurStrength: (Float) -> Unit = {},
    onOpenPersonalization: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val themeRevealState = LocalWeiloThemeRevealState.current
    val systemInDarkTheme = isSystemInDarkTheme()
    val reduceMotion = mochiReduceMotion()
    val followSystemLanguageLabel = stringResource(R.string.settings_language_follow_system)
    val zhCnLanguageLabel = stringResource(R.string.settings_language_zh_cn)
    val enLanguageLabel = stringResource(R.string.settings_language_en)
    val glassTintedLabel = stringResource(R.string.settings_glass_style_tinted)
    val glassClearLabel = stringResource(R.string.settings_glass_style_clear)

    WeiloMochiListSection(header = stringResource(R.string.settings_section_appearance)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_theme_status")
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            ThemeModeMiniatureSelector(
                selectedMode = themeMode,
                onSelectMode = { next, origin ->
                    DebugEventRecorder.log("SETTINGS", "ThemeMode -> ${next.name}")
                    triggerWeiloThemeChange(
                        revealState = themeRevealState,
                        fromMode = themeMode,
                        toMode = next,
                        systemIsDark = systemInDarkTheme,
                        reduceMotion = reduceMotion,
                        origin = origin,
                    ) {
                        onSelectThemeMode(next)
                    }
                },
            )
        }

        var activeLauncherIcon by remember(context) {
            mutableStateOf(LauncherIconSwitcher.currentIcon(context))
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            AppLauncherIconSelector(
                selectedIcon = activeLauncherIcon,
                onSelectIcon = { nextIcon ->
                    if (LauncherIconSwitcher.applyIcon(context, nextIcon)) {
                        activeLauncherIcon = nextIcon
                        DebugEventRecorder.log("SETTINGS", "LauncherIcon -> ${nextIcon.name}")
                        toastController.showSuccess(
                            title = context.getString(
                                R.string.settings_app_icon_switched_title,
                                nextIcon.displayLabel,
                            ),
                            subtitle = context.getString(R.string.settings_app_icon_switched_subtitle),
                        )
                    } else {
                        toastController.showError(
                            context.getString(R.string.settings_app_icon_switch_failed),
                        )
                    }
                },
            )
        }

        SettingsLiquidOptionMenuRow(
            title = stringResource(R.string.settings_language_title),
            options = AppLanguagePreference.entries,
            current = resolvedAppLanguage,
            label = { pref ->
                when (pref) {
                    AppLanguagePreference.SYSTEM -> followSystemLanguageLabel
                    AppLanguagePreference.ZH_CN -> zhCnLanguageLabel
                    AppLanguagePreference.EN -> enLanguageLabel
                }
            },
            onSelect = onSelectAppLanguage,
            rowTestTag = "settings_app_language",
            triggerTestTag = "settings_app_language_trigger",
            optionTestTag = { "settings_app_language_${it.wireKey}" },
            anchorId = "settings_app_language",
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        SettingsLiquidOptionMenuRow(
            title = stringResource(R.string.settings_glass_style_title),
            options = listOf(LiquidGlassTier.BALANCED_HAZE, LiquidGlassTier.ULTRA_LIQUID_GLASS),
            current = glassTier.normalizedMode(),
            label = { tier ->
                if (tier.normalizedMode() == LiquidGlassTier.BALANCED_HAZE) glassTintedLabel else glassClearLabel
            },
            onSelect = onSelectGlassTier,
            rowTestTag = "settings_glass_style",
            triggerTestTag = "settings_glass_style_trigger",
            optionTestTag = { "settings_glass_style_${it.name.lowercase()}" },
            anchorId = "settings_glass_style",
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        SettingsSlider(
            title = stringResource(R.string.settings_glass_blur_strength_title),
            value = glassBlurStrength,
            range = AppUiPrefsSnapshot.MIN_GLASS_BLUR_STRENGTH..AppUiPrefsSnapshot.MAX_GLASS_BLUR_STRENGTH,
            step = 0.1f,
            default = AppUiPrefsSnapshot.DEFAULT_GLASS_BLUR_STRENGTH,
            detents = listOf(0.5f, 1.0f, 1.5f),
            format = { "${(it * 100f).roundToInt()}%" },
            onCommit = onSetGlassBlurStrength,
            tag = "settings_glass_blur_strength",
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        if (onOpenPersonalization != null) {
            SettingsNavigationRow(
                title = stringResource(R.string.settings_personalization_title),
                titleColor = AmTheme.colors.labelPrimary,
                testTag = "settings_open_personalization",
                onClick = onOpenPersonalization,
            )
        }
    }
}

@Composable
internal fun SettingsLyricsSection(
    lyricsPreferences: LyricsPreferences,
    statusBarLyricsEnabled: Boolean,
    lockscreenLyricsEnabled: Boolean,
    onSetLyricsShowTranslation: (Boolean) -> Unit,
    onSetLyricsShowRomanization: (Boolean) -> Unit,
    onSetLyricsInactiveLineBlurEnabled: (Boolean) -> Unit,
    onSetLyricsKeepScreenOn: (Boolean) -> Unit,
    onSetStatusBarLyricsEnabled: (Boolean) -> Unit,
    onSetLockscreenLyricsEnabled: (Boolean) -> Unit,
    onSetLyricsEnableLrcLib: (Boolean) -> Unit,
    onSetLyricsEnableAmllTtmlDb: (Boolean) -> Unit,
) {
    WeiloMochiListSection(header = stringResource(R.string.settings_section_lyrics)) {
        SettingsToggleRow(
            title = stringResource(R.string.settings_lyrics_translation),
            checked = lyricsPreferences.showTranslation,
            testTag = "settings_lyrics_show_translation",
            onCheckedChange = onSetLyricsShowTranslation,
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_lyrics_romanization),
            checked = lyricsPreferences.showRomanization,
            testTag = "settings_lyrics_show_romanization",
            onCheckedChange = onSetLyricsShowRomanization,
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_lyrics_inactive_blur_title),
            subtitle = stringResource(R.string.settings_lyrics_inactive_blur_subtitle),
            checked = lyricsPreferences.inactiveLineBlurEnabled,
            testTag = "settings_lyrics_inactive_blur",
            onCheckedChange = onSetLyricsInactiveLineBlurEnabled,
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_lyrics_keep_screen_on_title),
            subtitle = stringResource(R.string.settings_lyrics_keep_screen_on_subtitle),
            checked = lyricsPreferences.keepScreenOn,
            testTag = "settings_lyrics_keep_screen_on",
            onCheckedChange = onSetLyricsKeepScreenOn,
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_lyrics_statusbar_title),
            subtitle = stringResource(R.string.settings_lyrics_statusbar_subtitle),
            checked = statusBarLyricsEnabled,
            testTag = "settings_statusbar_lyrics_switch",
            onCheckedChange = {
                DebugEventRecorder.log("SETTINGS", "StatusBarLyrics -> $it")
                onSetStatusBarLyricsEnabled(it)
            },
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_lyrics_lockscreen_title),
            subtitle = stringResource(R.string.settings_lyrics_lockscreen_subtitle),
            checked = lockscreenLyricsEnabled,
            testTag = "settings_lockscreen_lyrics_switch",
            onCheckedChange = {
                DebugEventRecorder.log("SETTINGS", "LockscreenLyrics -> $it")
                onSetLockscreenLyricsEnabled(it)
            },
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_lyrics_lrclib),
            checked = lyricsPreferences.enableLrcLib,
            testTag = "settings_lyrics_enable_lrclib",
            onCheckedChange = onSetLyricsEnableLrcLib,
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_lyrics_amll),
            checked = lyricsPreferences.enableAmllTtmlDb,
            testTag = "settings_lyrics_enable_amll",
            onCheckedChange = onSetLyricsEnableAmllTtmlDb,
        )
    }
}

@Composable
internal fun SettingsStorageAndCacheSection(
    activeServer: ServerConfig?,
    serverCount: Int,
    playbackSettings: PlaybackSettings,
    storageStats: StorageStatsSnapshot,
    perSourceStats: PerSourceStorageUiState,
    perSourceStorageViewModel: UiSettingsViewModel?,
    clearFeedbackState: SettingsStorageClearFeedbackState,
    otherCacheLimitMb: Int,
    cacheRefreshPreset: CacheRefreshPreset,
    onSetOfflineMode: (Boolean) -> Unit,
    onUpdateStreamCacheQuotaMb: (Int) -> Unit,
    onClearStreamCache: () -> Unit,
    onUpdateOtherCacheQuotaMb: (Int) -> Unit,
    onClearOtherCache: () -> Unit,
    onSelectCacheRefreshPreset: (CacheRefreshPreset) -> Unit,
    onRefreshStorageStats: () -> Unit,
    onOpenDownloads: () -> Unit,
    onRequestRebuildIndex: () -> Unit,
) {
    val colors = AmTheme.colors
    val effectiveSourceCount = maxOf(serverCount, perSourceStats.totalConfiguredSourceCount)
    val activeSourceName = activeServer?.displayName()?.takeIf { it.isNotBlank() } ?: perSourceStats.activeSourceName
    val activeSourceId = activeServer?.id ?: perSourceStats.activeSourceId
    val displayStreamBytes = if (perSourceStats.generation > 0L) {
        perSourceStats.totalStreamCacheBytes
    } else {
        storageStats.streamCacheBytes
    }
    val displayOtherBytes = storageStats.otherCacheBytes + perSourceStats.totalPluginSnapshotBytes
    val offlineSubtitle = if (activeServer?.isPlugin == true) {
        stringResource(R.string.storage_offline_subtitle_plugin)
    } else {
        stringResource(R.string.storage_offline_subtitle_default)
    }
    val otherSummarySuffix = stringResource(R.string.storage_other_summary_suffix)
    val activeStreamBytes = if (activeSourceId != null) {
        perSourceStats.streamUsageBySource.firstOrNull { it.serverId == activeSourceId }?.bytes ?: 0L
    } else {
        0L
    }
    val activeOtherBytes = if (activeSourceId != null) {
        perSourceStats.otherUsageBySource.firstOrNull { it.serverId == activeSourceId }?.bytes ?: 0L
    } else {
        0L
    }

    WeiloMochiListSection(
        header = stringResource(R.string.settings_section_storage_cache),
        animateHeight = false,
    ) {
        SettingsToggleRow(
            title = stringResource(R.string.settings_storage_offline_mode),
            subtitle = offlineSubtitle,
            checked = playbackSettings.offlineMode,
            testTag = "settings_offline_mode_switch",
            onCheckedChange = {
                DebugEventRecorder.log("SETTINGS", "OfflineMode -> $it")
                onSetOfflineMode(it)
            },
        )
        SettingsCacheQuotaBlock(
            title = stringResource(R.string.settings_storage_audio_cache_limit),
            cacheDisplayName = stringResource(R.string.settings_storage_audio_cache_label),
            usedBytes = displayStreamBytes,
            selectedQuotaMb = playbackSettings.cacheSizeLimitMb,
            presets = audioCachePresets,
            blockTestTag = "setting_audio_cache_quota",
            clearTestTag = "setting_audio_cache_clear",
            isClearing = storageStats.isClearingStreamCache || perSourceStats.isClearingStreamForSource,
            lastFreedBytes = if (clearFeedbackState.lastStreamClearWasScoped) {
                perSourceStats.lastScopedStreamFreedBytes
            } else {
                storageStats.lastStreamCacheFreedBytes
            },
            lastFreedScopeLabel = if (clearFeedbackState.lastStreamClearWasScoped) {
                perSourceStats.lastScopedStreamSourceName
            } else {
                null
            },
            activeSourceName = activeSourceName,
            activeSourceUsedBytes = activeStreamBytes,
            totalSourceCount = effectiveSourceCount,
            sourcesWithCacheCount = perSourceStats.streamUsageBySource.size,
            onSelectQuotaMb = { quotaMb ->
                DebugEventRecorder.log("SETTINGS", "AudioCacheQuotaMb -> $quotaMb")
                onUpdateStreamCacheQuotaMb(quotaMb)
            },
            onClearCurrentSource = if (activeSourceId != null && perSourceStorageViewModel != null) {
                {
                    DebugEventRecorder.log("SETTINGS", "ClearAudioCacheForServer(${activeSourceId.value})")
                    clearFeedbackState.lastStreamClearWasScoped = true
                    perSourceStorageViewModel.clearStreamCacheForServer(
                        serverId = activeSourceId,
                        displayName = activeSourceName,
                        onCompleted = onRefreshStorageStats,
                    )
                }
            } else {
                null
            },
            onClear = {
                DebugEventRecorder.log("SETTINGS", "ClearAudioCache")
                clearFeedbackState.lastStreamClearWasScoped = false
                onClearStreamCache()
            },
        )
        AudioCacheBreakdownExpandable(
            perSourceUsage = perSourceStats.streamUsageBySource,
        )
        SettingsCacheQuotaBlock(
            title = stringResource(R.string.settings_storage_other_cache_limit),
            cacheDisplayName = stringResource(R.string.settings_storage_other_cache_label),
            usedBytes = displayOtherBytes,
            selectedQuotaMb = otherCacheLimitMb,
            presets = otherCachePresets,
            blockTestTag = "setting_other_cache_quota",
            clearTestTag = "setting_other_cache_clear",
            isClearing = storageStats.isClearingOtherCache || perSourceStats.isClearingOtherForSource,
            lastFreedBytes = if (clearFeedbackState.lastOtherClearWasScoped) {
                perSourceStats.lastScopedOtherFreedBytes
            } else {
                storageStats.lastOtherCacheFreedBytes?.let {
                    it + clearFeedbackState.lastGlobalOtherSnapshotFreedBytes
                }
            },
            lastFreedScopeLabel = if (clearFeedbackState.lastOtherClearWasScoped) {
                perSourceStats.lastScopedOtherSourceName
            } else {
                null
            },
            usageSummarySuffix = otherSummarySuffix,
            activeSourceName = activeSourceName,
            activeSourceUsedBytes = activeOtherBytes,
            totalSourceCount = effectiveSourceCount,
            sourcesWithCacheCount = perSourceStats.otherUsageBySource.size,
            onSelectQuotaMb = { quotaMb ->
                DebugEventRecorder.log("SETTINGS", "OtherCacheQuotaMb -> $quotaMb")
                onUpdateOtherCacheQuotaMb(quotaMb)
            },
            onClearCurrentSource = if (activeSourceId != null && perSourceStorageViewModel != null) {
                {
                    DebugEventRecorder.log("SETTINGS", "ClearOtherCacheForServer(${activeSourceId.value})")
                    clearFeedbackState.lastOtherClearWasScoped = true
                    perSourceStorageViewModel.clearOtherCacheForServer(
                        serverId = activeSourceId,
                        displayName = activeSourceName,
                        onCompleted = onRefreshStorageStats,
                    )
                }
            } else {
                null
            },
            onClear = {
                DebugEventRecorder.log("SETTINGS", "ClearOtherCache")
                clearFeedbackState.lastOtherClearWasScoped = false
                clearFeedbackState.lastGlobalOtherSnapshotFreedBytes = perSourceStats.totalPluginSnapshotBytes
                perSourceStorageViewModel?.clearAllPluginSnapshotCache()
                onClearOtherCache()
            },
        )
        OtherCacheBreakdownExpandable(
            breakdown = storageStats.otherCacheBreakdown,
            offlineDownloadsBytes = storageStats.offlineDownloadsBytes,
            pluginSnapshotBytes = perSourceStats.totalPluginSnapshotBytes,
            perSourceUsage = perSourceStats.otherUsageBySource,
        )
        SettingsCacheRefreshPolicyBlock(
            selectedPreset = cacheRefreshPreset,
            onSelectPreset = { preset ->
                DebugEventRecorder.log("SETTINGS", "CacheRefreshPreset -> ${preset.name}")
                onSelectCacheRefreshPreset(preset)
            },
        )
        SettingsNavigationRow(
            title = stringResource(R.string.settings_storage_manage_downloads),
            titleColor = colors.brandText,
            trailingText = stringResource(
                R.string.settings_storage_used_value,
                cacheUsageLabel(storageStats.offlineDownloadsBytes),
            ),
            testTag = "settings_open_downloads",
            onClick = onOpenDownloads,
        )
        if (activeServer != null && activeServer.isSubsonic) {
            SettingsNavigationRow(
                title = stringResource(R.string.settings_storage_rebuild_index_title),
                titleColor = colors.labelPrimary,
                testTag = "settings_rebuild_catalog_index",
                onClick = onRequestRebuildIndex,
            )
        }
    }
}

@Composable
internal fun SettingsRebuildCatalogIndexDialog(
    showRebuildIndexConfirm: Boolean,
    activeServer: ServerConfig?,
    onDismiss: () -> Unit,
    onRebuildCatalogIndex: () -> Unit,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    val rebuildDialogVisible = showRebuildIndexConfirm && activeServer != null && activeServer.isSubsonic
    var lastRebuildServer by remember { mutableStateOf<ServerConfig?>(null) }
    if (rebuildDialogVisible) {
        lastRebuildServer = activeServer
    }
    val rebuildTarget = activeServer?.takeIf { it.isSubsonic } ?: lastRebuildServer
    if (rebuildTarget != null) {
        WeiloMochiDialog(
            visible = rebuildDialogVisible,
            onDismissRequest = onDismiss,
            title = stringResource(R.string.settings_storage_rebuild_index_dialog_title),
            message = stringResource(
                R.string.settings_storage_rebuild_index_dialog_message,
                rebuildTarget.name,
            ),
            icon = {
                WeiloMochiIcon(
                    spec = WeiloMochiIcons.Refresh,
                    tint = colors.brandPrimary,
                    size = 28.dp,
                )
            },
            actions = listOf(
                weiloDialogAction(
                    label = stringResource(R.string.settings_cancel),
                    role = MochiDialogActionRole.Cancel,
                ),
                weiloDialogAction(
                    label = stringResource(R.string.settings_storage_rebuild_index_confirm),
                    role = MochiDialogActionRole.Destructive,
                    onClick = {
                        DebugEventRecorder.log("SETTINGS", "RebuildCatalogIndex -> ${rebuildTarget.id.value}")
                        onRebuildCatalogIndex()
                        toastController.showInfo(
                            context.getString(R.string.settings_storage_rebuild_index_progress),
                        )
                    },
                ),
            ),
        )
    }
}

@Composable
internal fun SettingsSectionHeader(title: String) {
    MochiListSectionHeader(
        text = title,
        color = AmTheme.colors.labelSecondary,
    )
}

@Composable
internal fun SettingsNavigationRow(
    title: String,
    titleColor: Color,
    testTag: String,
    enabled: Boolean = true,
    trailingText: String? = null,
    onClick: () -> Unit,
) {
    val baseColors = weiloMochiListColors()
    val resolvedColors = remember(baseColors, titleColor) {
        if (titleColor == baseColors.content) {
            baseColors
        } else {
            MochiListColors(
                container = baseColors.container,
                content = titleColor,
                secondary = baseColors.secondary,
                divider = baseColors.divider,
                highlight = baseColors.highlight,
                accent = baseColors.accent,
                destructive = baseColors.destructive,
                chevron = baseColors.chevron,
            )
        }
    }
    WeiloMochiListRow(
        title = title,
        value = trailingText?.takeIf { it.isNotBlank() },
        chevron = true,
        enabled = enabled,
        colors = resolvedColors,
        onClick = onClick,
        modifier = Modifier.testTag(testTag),
    )
}

@Composable
internal fun SettingsToggleRow(
    title: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    val rowInteractionSource = remember { MutableInteractionSource() }
    WeiloMochiListRow(
        title = title,
        subtitle = subtitle?.takeIf { it.isNotBlank() },
        enabled = enabled,
        trailing = {
            WeiloMochiSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
                modifier = Modifier.clearAndSetSemantics {},
            )
        },
        modifier = Modifier
            .testTag(testTag)
            .toggleable(
                value = checked,
                enabled = enabled,
                interactionSource = rowInteractionSource,
                indication = null,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
    )
}

@Composable
internal fun SettingsChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    WeiloMochiChip(
        label = label,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
    )
}
