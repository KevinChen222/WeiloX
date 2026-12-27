package com.amplayer.navidrome.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.settings.AudioCacheBreakdownExpandable
import com.amplayer.navidrome.ui.settings.EncryptedSegmentCacheSettingsBlock
import com.amplayer.navidrome.ui.settings.OtherCacheBreakdownExpandable
import com.amplayer.navidrome.ui.settings.SettingsCacheQuotaBlock
import com.amplayer.navidrome.ui.settings.SettingsCacheRefreshPolicyBlock
import com.amplayer.navidrome.ui.settings.SettingsLyricsActions
import com.amplayer.navidrome.ui.settings.SettingsStorageActions
import com.amplayer.navidrome.ui.settings.SettingsStorageClearFeedbackState
import com.amplayer.navidrome.ui.settings.SettingsStorageDisplayState
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.audioCachePresets
import com.amplayer.navidrome.ui.settings.cacheUsageLabel
import com.amplayer.navidrome.ui.settings.otherCachePresets
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.list.MochiListColors
import ui.feice.mochi.list.MochiListSectionHeader

@Composable
internal fun SettingsLyricsSection(
    lyricsPreferences: LyricsPreferences,
    statusBarLyricsEnabled: Boolean,
    lockscreenLyricsEnabled: Boolean,
    actions: SettingsLyricsActions,
) {
    Column(verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing)) {
        WeiloMochiListSection(header = stringResource(R.string.settings_lyrics_group_display)) {
            SettingsToggleRow(
                title = stringResource(R.string.settings_lyrics_translation),
                checked = lyricsPreferences.showTranslation,
                testTag = "settings_lyrics_show_translation",
                onCheckedChange = actions.setShowTranslation,
            )
            SettingsToggleRow(
                title = stringResource(R.string.settings_lyrics_romanization),
                checked = lyricsPreferences.showRomanization,
                testTag = "settings_lyrics_show_romanization",
                onCheckedChange = actions.setShowRomanization,
            )
            SettingsToggleRow(
                title = stringResource(R.string.settings_lyrics_inactive_blur_title),
                subtitle = stringResource(R.string.settings_lyrics_inactive_blur_subtitle),
                checked = lyricsPreferences.inactiveLineBlurEnabled,
                testTag = "settings_lyrics_inactive_blur",
                onCheckedChange = actions.setInactiveLineBlurEnabled,
            )
            SettingsToggleRow(
                title = stringResource(R.string.settings_lyrics_keep_screen_on_title),
                subtitle = stringResource(R.string.settings_lyrics_keep_screen_on_subtitle),
                checked = lyricsPreferences.keepScreenOn,
                testTag = "settings_lyrics_keep_screen_on",
                onCheckedChange = actions.setKeepScreenOn,
            )
        }
        WeiloMochiListSection(header = stringResource(R.string.settings_lyrics_group_system)) {
            SettingsToggleRow(
                title = stringResource(R.string.settings_lyrics_statusbar_title),
                subtitle = stringResource(R.string.settings_lyrics_statusbar_subtitle),
                checked = statusBarLyricsEnabled,
                testTag = "settings_statusbar_lyrics_switch",
                onCheckedChange = {
                    DebugEventRecorder.log("SETTINGS", "StatusBarLyrics -> $it")
                    actions.setStatusBarLyricsEnabled(it)
                },
            )
            SettingsToggleRow(
                title = stringResource(R.string.settings_lyrics_lockscreen_title),
                subtitle = stringResource(R.string.settings_lyrics_lockscreen_subtitle),
                checked = lockscreenLyricsEnabled,
                testTag = "settings_lockscreen_lyrics_switch",
                onCheckedChange = {
                    DebugEventRecorder.log("SETTINGS", "LockscreenLyrics -> $it")
                    actions.setLockscreenLyricsEnabled(it)
                },
            )
        }
        WeiloMochiListSection(header = stringResource(R.string.settings_lyrics_group_online)) {
            SettingsToggleRow(
                title = stringResource(R.string.settings_lyrics_lrclib),
                checked = lyricsPreferences.enableLrcLib,
                testTag = "settings_lyrics_enable_lrclib",
                onCheckedChange = actions.setEnableLrcLib,
            )
            SettingsToggleRow(
                title = stringResource(R.string.settings_lyrics_amll),
                checked = lyricsPreferences.enableAmllTtmlDb,
                testTag = "settings_lyrics_enable_amll",
                onCheckedChange = actions.setEnableAmllTtmlDb,
            )
        }
    }
}

@Composable
internal fun SettingsStorageAndCacheSection(
    displayState: SettingsStorageDisplayState,
    clearFeedbackState: SettingsStorageClearFeedbackState,
    actions: SettingsStorageActions,
) {
    val colors = AmTheme.colors
    val activeSourceId = displayState.activeSourceId
    val activeSourceName = displayState.activeSourceName
    val offlineSubtitle = if (displayState.isActiveSourcePlugin) {
        stringResource(R.string.storage_offline_subtitle_plugin)
    } else {
        stringResource(R.string.storage_offline_subtitle_default)
    }
    val otherSummarySuffix = stringResource(R.string.storage_other_summary_suffix)

    WeiloMochiListSection(
        header = stringResource(R.string.settings_section_storage_cache),
        animateHeight = false,
    ) {
        SettingsToggleRow(
            title = stringResource(R.string.settings_storage_offline_mode),
            subtitle = offlineSubtitle,
            checked = displayState.offlineMode,
            testTag = "settings_offline_mode_switch",
            onCheckedChange = {
                DebugEventRecorder.log("SETTINGS", "OfflineMode -> $it")
                actions.setOfflineMode(it)
            },
        )
        SettingsCacheQuotaBlock(
            title = stringResource(R.string.settings_storage_audio_cache_limit),
            cacheDisplayName = stringResource(R.string.settings_storage_audio_cache_label),
            usedBytes = displayState.displayStreamBytes,
            selectedQuotaMb = displayState.streamCacheQuotaMb,
            presets = audioCachePresets,
            blockTestTag = "setting_audio_cache_quota",
            clearTestTag = "setting_audio_cache_clear",
            isClearing = displayState.isClearingStreamCache,
            lastFreedBytes = displayState.lastStreamFreedBytes,
            lastFreedScopeLabel = displayState.lastStreamFreedScopeLabel,
            activeSourceName = activeSourceName,
            activeSourceUsedBytes = displayState.activeStreamBytes,
            totalSourceCount = displayState.effectiveSourceCount,
            sourcesWithCacheCount = displayState.streamSourcesWithCacheCount,
            onSelectQuotaMb = { quotaMb ->
                DebugEventRecorder.log("SETTINGS", "AudioCacheQuotaMb -> $quotaMb")
                actions.setCacheSizeLimitMb(quotaMb)
            },
            onClearCurrentSource = if (activeSourceId != null && actions.canClearScopedStreamCache) {
                {
                    DebugEventRecorder.log("SETTINGS", "ClearAudioCacheForServer(${activeSourceId.value})")
                    clearFeedbackState.recordScopedStreamClear(activeSourceId)
                    actions.clearStreamCacheForServer(activeSourceId, activeSourceName)
                }
            } else {
                null
            },
            onClear = {
                DebugEventRecorder.log("SETTINGS", "ClearAudioCache")
                clearFeedbackState.recordGlobalStreamClear()
                actions.clearGlobalStreamCache()
            },
        )
        AudioCacheBreakdownExpandable(
            perSourceUsage = displayState.streamUsageBySource,
        )
        EncryptedSegmentCacheSettingsBlock(
            usedBytes = displayState.displayEncryptedSegmentBytes,
            selectedQuotaMb = displayState.encryptedSegmentCacheQuotaMb,
            isClearing = displayState.isClearingEncryptedSegmentCache,
            lastFreedBytes = displayState.lastEncryptedSegmentFreedBytes,
            onSelectQuotaMb = { quotaMb ->
                DebugEventRecorder.log("SETTINGS", "EncryptedSegmentCacheQuotaMb -> $quotaMb")
                actions.setEncryptedSegmentCacheQuotaMb(quotaMb)
            },
            onClear = {
                DebugEventRecorder.log("SETTINGS", "ClearEncryptedSegmentCache")
                actions.clearEncryptedSegmentCache()
            },
        )
        SettingsCacheQuotaBlock(
            title = stringResource(R.string.settings_storage_other_cache_limit),
            cacheDisplayName = stringResource(R.string.settings_storage_other_cache_label),
            usedBytes = displayState.displayOtherBytes,
            selectedQuotaMb = displayState.otherCacheLimitMb,
            presets = otherCachePresets,
            blockTestTag = "setting_other_cache_quota",
            clearTestTag = "setting_other_cache_clear",
            isClearing = displayState.isClearingOtherCache,
            lastFreedBytes = displayState.lastOtherFreedBytes,
            lastFreedScopeLabel = displayState.lastOtherFreedScopeLabel,
            usageSummarySuffix = otherSummarySuffix,
            activeSourceName = activeSourceName,
            activeSourceUsedBytes = displayState.activeOtherBytes,
            totalSourceCount = displayState.effectiveSourceCount,
            sourcesWithCacheCount = displayState.otherSourcesWithCacheCount,
            onSelectQuotaMb = { quotaMb ->
                DebugEventRecorder.log("SETTINGS", "OtherCacheQuotaMb -> $quotaMb")
                actions.setOtherCacheLimitMb(quotaMb)
            },
            onClearCurrentSource = if (activeSourceId != null && actions.canClearScopedOtherCache) {
                {
                    DebugEventRecorder.log("SETTINGS", "ClearOtherCacheForServer(${activeSourceId.value})")
                    clearFeedbackState.recordScopedOtherClear(activeSourceId)
                    actions.clearOtherCacheForServer(activeSourceId, activeSourceName)
                }
            } else {
                null
            },
            onClear = {
                DebugEventRecorder.log("SETTINGS", "ClearOtherCache")
                clearFeedbackState.recordGlobalOtherClear(displayState.pluginSnapshotBytes)
                actions.clearAllPluginSnapshotCache()
                actions.clearGlobalOtherCache()
            },
        )
        OtherCacheBreakdownExpandable(
            breakdown = displayState.otherCacheBreakdown,
            offlineDownloadsBytes = displayState.offlineDownloadsBytes,
            pluginSnapshotBytes = displayState.pluginSnapshotBytes,
            perSourceUsage = displayState.otherUsageBySource,
        )
        SettingsCacheRefreshPolicyBlock(
            selectedPreset = displayState.cacheRefreshPreset,
            onSelectPreset = { preset ->
                DebugEventRecorder.log("SETTINGS", "CacheRefreshPreset -> ${preset.name}")
                actions.setCacheRefreshPreset(preset)
            },
        )
        SettingsNavigationRow(
            title = stringResource(R.string.settings_storage_manage_downloads),
            titleColor = colors.brandText,
            trailingText = stringResource(
                R.string.settings_storage_used_value,
                cacheUsageLabel(displayState.offlineDownloadsBytes),
            ),
            testTag = "settings_open_downloads",
            onClick = actions.openDownloads,
        )
        if (displayState.supportsCatalogIndexRebuild) {
            SettingsNavigationRow(
                title = stringResource(R.string.settings_storage_rebuild_index_title),
                titleColor = colors.labelPrimary,
                testTag = "settings_rebuild_catalog_index",
                onClick = actions.requestRebuildIndex,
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
    canRebuildCatalogIndex: Boolean = activeServer != null && activeServer.isSubsonic,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    val rebuildDialogVisible = showRebuildIndexConfirm && activeServer != null && canRebuildCatalogIndex
    var lastRebuildServer by remember { mutableStateOf<ServerConfig?>(null) }
    if (rebuildDialogVisible) {
        lastRebuildServer = activeServer
    }
    val rebuildTarget = activeServer?.takeIf { canRebuildCatalogIndex } ?: lastRebuildServer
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
    automationTargetId: String? = null,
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
    val autoMod = if (automationTargetId != null) {
        Modifier.automationTarget(
            id = automationTargetId,
            type = AutomationTargetType.BUTTON,
            label = title,
            enabled = enabled,
            value = trailingText,
            onClick = onClick,
        )
    } else {
        Modifier
    }
    WeiloMochiListRow(
        title = title,
        value = trailingText?.takeIf { it.isNotBlank() },
        chevron = true,
        enabled = enabled,
        colors = resolvedColors,
        onClick = onClick,
        modifier = autoMod.testTag(testTag),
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
    automationTargetId: String? = null,
) {
    val rowInteractionSource = remember { MutableInteractionSource() }
    val targetModifier = if (automationTargetId != null) {
        Modifier.automationTarget(
            id = automationTargetId, type = AutomationTargetType.SWITCH, label = title,
            enabled = enabled, checked = checked, onClick = { onCheckedChange(!checked) },
        )
    } else {
        Modifier
    }
    WeiloMochiListRow(
        title = title, subtitle = subtitle?.takeIf { it.isNotBlank() }, enabled = enabled,
        trailing = {
            WeiloMochiSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled, modifier = Modifier.clearAndSetSemantics {})
        },
        modifier = Modifier.then(targetModifier).testTag(testTag).toggleable(
            value = checked, enabled = enabled, interactionSource = rowInteractionSource,
            indication = null, role = Role.Switch, onValueChange = onCheckedChange,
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
