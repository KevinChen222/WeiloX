package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.BuildConfig
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHost
import com.amplayer.navidrome.core.contextmenu.rememberAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTintedPillButton
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot
import com.amplayer.navidrome.ui.local.ConfirmedLocalFolderRemoval
import com.amplayer.navidrome.ui.local.LocalScannerSettingsSection
import com.amplayer.navidrome.ui.server.extractReadableHost
import com.amplayer.navidrome.ui.server.resolveActiveEndpoint
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import android.widget.Toast
import com.amplayer.navidrome.ui.player.HifiDspSheet
import com.amplayer.navidrome.ui.settings.HifiOutputSection
import com.amplayer.navidrome.ui.settings.NetworkQualitySection
import com.amplayer.navidrome.ui.settings.OtherCacheBreakdownExpandable
import com.amplayer.navidrome.ui.settings.PlaybackSettingsSection
import com.amplayer.navidrome.ui.settings.SettingsCacheQuotaBlock
import com.amplayer.navidrome.ui.settings.SettingsCacheRefreshPolicyBlock
import com.amplayer.navidrome.ui.settings.SettingsLiquidOptionMenuRow
import com.amplayer.navidrome.ui.settings.audioCachePresets
import com.amplayer.navidrome.ui.settings.cacheUsageLabel
import com.amplayer.navidrome.ui.settings.otherCachePresets
import com.amplayer.navidrome.ui.settings.rememberSettingsBackupSection
import com.amplayer.navidrome.ui.settings.themeModeDisplayName
import com.amplayer.navidrome.ui.settings.AppLauncherIconSelector
import com.amplayer.navidrome.ui.settings.ColorOsKeepAliveHelper
import com.amplayer.navidrome.ui.settings.LauncherIconSwitcher
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

@Composable
@Suppress("UNUSED_PARAMETER")
fun SettingsCenterScreen(
    activeServer: ServerConfig?,
    serverCount: Int,
    themeMode: AmThemeMode,
    glassTier: LiquidGlassTier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
    playbackSettings: PlaybackSettings,
    lyricsPreferences: LyricsPreferences = LyricsPreferences(),
    onBack: () -> Unit,
    onSelectThemeMode: (AmThemeMode) -> Unit,
    onSelectGlassTier: (LiquidGlassTier) -> Unit = {},
    fontSection: @Composable () -> Unit,
    onUpdateWifiProfile: (TranscodeProfile) -> Unit,
    onUpdateCellularProfile: (TranscodeProfile) -> Unit,
    onUpdateReplayGainMode: (ReplayGainMode) -> Unit,
    onUpdateReplayGainPreAmpDb: (Double) -> Unit,
    onUpdateCrossfadeDurationSec: (Int) -> Unit,
    onSetLyricsShowTranslation: (Boolean) -> Unit = {},
    onSetLyricsShowRomanization: (Boolean) -> Unit = {},
    onSetLyricsEnableLrcLib: (Boolean) -> Unit = {},
    onSetLyricsEnableAmllTtmlDb: (Boolean) -> Unit = {},
    onSetOfflineMode: (Boolean) -> Unit = {},
    onSetStatusBarLyricsEnabled: (Boolean) -> Unit = {},
    onOpenDownloads: () -> Unit = {},
    storageStats: StorageStatsSnapshot = StorageStatsSnapshot(),
    otherCacheLimitMb: Int = AppUiPrefsSnapshot.DEFAULT_OTHER_CACHE_LIMIT_MB,
    cacheRefreshPreset: CacheRefreshPreset = CacheRefreshPreset.STANDARD,
    onUpdateStreamCacheQuotaMb: (Int) -> Unit = {},
    onClearStreamCache: () -> Unit = {},
    onUpdateOtherCacheQuotaMb: (Int) -> Unit = {},
    onClearOtherCache: () -> Unit = {},
    onSelectCacheRefreshPreset: (CacheRefreshPreset) -> Unit = {},
    localFolders: ImmutableList<LocalFolderStats> = persistentListOf(),
    isLocalScanning: Boolean = false,
    onAddLocalFolder: (folderUri: String) -> Unit = {},
    onToggleLocalFolderEnabled: (folderUri: String, enabled: Boolean) -> Unit = { _, _ -> },
    onRemoveLocalFolder: (folderUri: String) -> Unit = {},
    onRescanActiveLocalFolder: () -> Unit = {},
    onOpenServerManager: () -> Unit,
    onOpenLicenses: () -> Unit,
    onSignOut: () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
    onRefreshStorageStats: () -> Unit = {},
    avatarSection: @Composable () -> Unit = {},
    confirmedLocalFolderRemoval: ConfirmedLocalFolderRemoval? = null,
    backupSection: (@Composable () -> Unit)? = null,
    activeRouteRuntime: ServerRouteRuntimeState? = null,
    onDirectBypass: (Boolean) -> Unit = {},
    onUpdateOutputBackendPreference: (AudioOutputBackendPreference) -> Unit = {},
    onUpdateBufferProfile: (AudioBufferProfile) -> Unit = {},
    onUpdateDsdOutputMode: (DsdOutputMode) -> Unit = {},
    onUpdateDspSettings: (DspSettings) -> Unit = {},
    onSetPerDeviceProfilesEnabled: (Boolean) -> Unit = {},
    onUpdatePerDeviceProfile: (PerDeviceAudioProfile) -> Unit = {},
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val cardShape = AmShapes.ContextMenu
    val backup = backupSection ?: rememberSettingsBackupSection()
    var showHifiDspSheet by remember { mutableStateOf(false) }
    val settingsContextMenuState = rememberAmContextMenuState()
    val settingsMenuBackdrop = rememberLiquidBackdrop()

    DisposableEffect(settingsContextMenuState) {
        onDispose { settingsContextMenuState.dismissImmediately() }
    }

    BackHandler {
        if (settingsContextMenuState.isVisible) {
            settingsContextMenuState.dismiss()
        } else {
            onBack()
        }
    }

    CompositionLocalProvider(LocalLiquidBackdrop provides settingsMenuBackdrop) {
        AmContextMenuHost(
            state = settingsContextMenuState,
            modifier = modifier.fillMaxSize(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .liquidGlassSource(
                        backdrop = settingsMenuBackdrop,
                        enabled = settingsContextMenuState.isOverlayActive,
                    )
                    .testTag("settings_center_screen")
                    .background(colors.bgGroupedPrimary)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .background(colors.glassFallbackBar)
                .padding(horizontal = 16.dp),
        ) {
            Text(
                text = "设置",
                style = AmTheme.typography.navInlineTitle,
                color = colors.labelPrimary,
                modifier = Modifier.align(Alignment.Center),
            )
            AmTintedPillButton(
                text = "完成",
                onClick = onBack,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .testTag("settings_done_button"),
            )
        }
        AmHairlineDivider()

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .testTag("settings_center_list"),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(key = "settings_account") {
                SettingsMusicSources(
                    activeServer = activeServer,
                    activeRouteRuntime = activeRouteRuntime,
                    serverCount = serverCount,
                    onOpenServerManager = onOpenServerManager,
                )
            }
            item(key = "settings_backup") { backup() }

            if (activeServer != null && activeServer.isLocalFolder) {
                item(key = "settings_local_scanner_${activeServer.id.value}") {
                    val hasEnabledFolders = remember(activeServer.primaryUrl) {
                        LocalFolderManifestCodec.enabledFolders(activeServer.primaryUrl).isNotEmpty()
                    }
                    LocalScannerSettingsSection(
                        canRescan = hasEnabledFolders && !isLocalScanning,
                        onRescan = onRescanActiveLocalFolder,
                    )
                }
            }

            // Appearance: Theme Mode & App Launcher Icon
            item(key = "settings_appearance") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader("外观")
                    AmCard(shape = cardShape, modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        ) {
                            SettingsLiquidOptionMenuRow(
                                title = "主题模式",
                                options = AmThemeMode.entries,
                                current = themeMode,
                                label = ::themeModeDisplayName,
                                onSelect = { next ->
                                    DebugEventRecorder.log("SETTINGS", "ThemeMode -> ${next.name}")
                                    onSelectThemeMode(next)
                                },
                                rowTestTag = "settings_theme_status",
                                triggerTestTag = "theme_mode_segmented",
                                optionTestTag = { "settings_theme_mode_${it.name}" },
                                anchorId = "settings_theme_mode",
                            )

                            AmHairlineDivider()

                            var activeLauncherIcon by remember(context) {
                                mutableStateOf(LauncherIconSwitcher.currentIcon(context))
                            }
                            Box(modifier = Modifier.padding(vertical = 10.dp)) {
                                AppLauncherIconSelector(
                                    selectedIcon = activeLauncherIcon,
                                    onSelectIcon = { nextIcon ->
                                        if (LauncherIconSwitcher.applyIcon(context, nextIcon)) {
                                            activeLauncherIcon = nextIcon
                                            DebugEventRecorder.log("SETTINGS", "LauncherIcon -> ${nextIcon.name}")
                                            Toast.makeText(
                                                context,
                                                "已切换为${nextIcon.displayLabel}图标，桌面稍后刷新",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        } else {
                                            Toast.makeText(context, "图标切换失败，请重试", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "settings_custom_avatar") {
                avatarSection()
            }

            // Custom Font (TTF / OTF with system fallback for missing glyphs)
            item(key = "settings_custom_font") {
                fontSection()
            }

            item(key = "settings_network_quality") {
                NetworkQualitySection(playbackSettings, onUpdateWifiProfile, onUpdateCellularProfile)
            }
            item(key = "settings_hifi_output") {
                HifiOutputSection(
                    settings = playbackSettings,
                    onOutputBackend = onUpdateOutputBackendPreference,
                    onBufferProfile = onUpdateBufferProfile,
                    onDsdOutputMode = onUpdateDsdOutputMode,
                )
            }
            item(key = "settings_audio_engine") {
                PlaybackSettingsSection(
                    settings = playbackSettings,
                    onMode = onUpdateReplayGainMode,
                    onGain = onUpdateReplayGainPreAmpDb,
                    onCrossfade = onUpdateCrossfadeDurationSec,
                    onDirectBypass = onDirectBypass,
                    onOpenHifiDsp = { showHifiDspSheet = true },
                )
            }

            // Lyrics
            item(key = "settings_lyrics") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader("歌词")
                    AmCard(shape = cardShape, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            SettingsToggleRow(
                                title = "歌词翻译",
                                checked = lyricsPreferences.showTranslation,
                                testTag = "settings_lyrics_show_translation",
                                onCheckedChange = onSetLyricsShowTranslation,
                            )
                            AmHairlineDivider()
                            SettingsToggleRow(
                                title = "歌词音译",
                                checked = lyricsPreferences.showRomanization,
                                testTag = "settings_lyrics_show_romanization",
                                onCheckedChange = onSetLyricsShowRomanization,
                            )
                            AmHairlineDivider()
                            SettingsToggleRow(
                                title = "状态栏歌词",
                                checked = playbackSettings.statusBarLyricsEnabled,
                                testTag = "settings_statusbar_lyrics_switch",
                                onCheckedChange = {
                                    DebugEventRecorder.log("SETTINGS", "StatusBarLyrics -> $it")
                                    onSetStatusBarLyricsEnabled(it)
                                },
                            )
                            AmHairlineDivider()
                            SettingsToggleRow(
                                title = "LRCLIB 在线词库",
                                checked = lyricsPreferences.enableLrcLib,
                                testTag = "settings_lyrics_enable_lrclib",
                                onCheckedChange = onSetLyricsEnableLrcLib,
                            )
                            AmHairlineDivider()
                            SettingsToggleRow(
                                title = "AMLL 逐字词库",
                                checked = lyricsPreferences.enableAmllTtmlDb,
                                testTag = "settings_lyrics_enable_amll",
                                onCheckedChange = onSetLyricsEnableAmllTtmlDb,
                            )
                        }
                    }
                }
            }

            // Storage & Cache
            item(key = "settings_offline") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader("存储与缓存")
                    AmCard(shape = cardShape, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            SettingsToggleRow(
                                title = "离线播放",
                                checked = playbackSettings.offlineMode,
                                testTag = "settings_offline_mode_switch",
                                onCheckedChange = {
                                    DebugEventRecorder.log("SETTINGS", "OfflineMode -> $it")
                                    onSetOfflineMode(it)
                                },
                            )
                            AmHairlineDivider()
                            SettingsCacheQuotaBlock(
                                title = "歌曲缓存上限",
                                usedBytes = storageStats.streamCacheBytes,
                                selectedQuotaMb = playbackSettings.cacheSizeLimitMb,
                                presets = audioCachePresets,
                                blockTestTag = "setting_audio_cache_quota",
                                clearTestTag = "setting_audio_cache_clear",
                                isClearing = storageStats.isClearingStreamCache,
                                lastFreedBytes = storageStats.lastStreamCacheFreedBytes,
                                onSelectQuotaMb = { quotaMb ->
                                    DebugEventRecorder.log("SETTINGS", "AudioCacheQuotaMb -> $quotaMb")
                                    onUpdateStreamCacheQuotaMb(quotaMb)
                                },
                                onClear = {
                                    DebugEventRecorder.log("SETTINGS", "ClearAudioCache")
                                    onClearStreamCache()
                                },
                            )
                            AmHairlineDivider()
                            SettingsCacheQuotaBlock(
                                title = "其他缓存上限",
                                usedBytes = storageStats.otherCacheBytes,
                                selectedQuotaMb = otherCacheLimitMb,
                                presets = otherCachePresets,
                                blockTestTag = "setting_other_cache_quota",
                                clearTestTag = "setting_other_cache_clear",
                                isClearing = storageStats.isClearingOtherCache,
                                lastFreedBytes = storageStats.lastOtherCacheFreedBytes,
                                usageSummarySuffix = "含封面、目录、歌词与探测",
                                onSelectQuotaMb = { quotaMb ->
                                    DebugEventRecorder.log("SETTINGS", "OtherCacheQuotaMb -> $quotaMb")
                                    onUpdateOtherCacheQuotaMb(quotaMb)
                                },
                                onClear = {
                                    DebugEventRecorder.log("SETTINGS", "ClearOtherCache")
                                    onClearOtherCache()
                                },
                                extraContent = {
                                    OtherCacheBreakdownExpandable(
                                        breakdown = storageStats.otherCacheBreakdown,
                                        offlineDownloadsBytes = storageStats.offlineDownloadsBytes,
                                    )
                                },
                            )
                            AmHairlineDivider()
                            SettingsCacheRefreshPolicyBlock(
                                selectedPreset = cacheRefreshPreset,
                                onSelectPreset = { preset ->
                                    DebugEventRecorder.log("SETTINGS", "CacheRefreshPreset -> ${preset.name}")
                                    onSelectCacheRefreshPreset(preset)
                                },
                            )
                            AmHairlineDivider()
                            SettingsNavigationRow(
                                title = "管理下载的音乐",
                                titleColor = colors.brandText,
                                trailingText = "已用 ${cacheUsageLabel(storageStats.offlineDownloadsBytes)}",
                                testTag = "settings_open_downloads",
                                onClick = onOpenDownloads,
                            )
                        }
                    }
                }
            }

            // System Integration
            item(key = "settings_system_compat") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader("系统")
                    AmCard(shape = cardShape, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            SettingsNavigationRow(
                                title = "后台保活设置",
                                titleColor = colors.labelPrimary,
                                testTag = "settings_coloros_keepalive",
                                onClick = {
                                    DebugEventRecorder.log("SETTINGS", "Open ColorOS keep-alive guide")
                                    if (!ColorOsKeepAliveHelper.openBatteryKeepAliveSettings(context)) {
                                        Toast.makeText(context, "请在系统设置中打开应用的电池管理", Toast.LENGTH_SHORT).show()
                                    }
                                },
                            )
                        }
                    }
                }
            }

            // About
            item(key = "settings_about") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader("关于")
                    AmCard(shape = cardShape, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            SettingsNavigationRow(
                                title = "开源许可",
                                titleColor = colors.labelPrimary,
                                testTag = "settings_open_licenses",
                                onClick = onOpenLicenses,
                            )
                            AmHairlineDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 46.dp)
                                    .padding(vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "版本",
                                    style = AmTheme.typography.body,
                                    color = colors.labelPrimary,
                                )
                                Text(
                                    text = "v${BuildConfig.VERSION_NAME}",
                                    style = AmTheme.typography.subhead.tabularNumbers,
                                    color = colors.labelSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }
        }
        }
    }

    if (showHifiDspSheet) {
        HifiDspSheet(
            dspSettings = playbackSettings.dspSettings,
            directBypass = playbackSettings.directBypass,
            perDeviceProfilesEnabled = playbackSettings.perDeviceProfilesEnabled,
            perDeviceProfiles = playbackSettings.perDeviceProfiles,
            onUpdateDspSettings = onUpdateDspSettings,
            onSetPerDeviceProfilesEnabled = onSetPerDeviceProfilesEnabled,
            onUpdatePerDeviceProfile = onUpdatePerDeviceProfile,
            onDismiss = { showHifiDspSheet = false },
        )
    }
}

@Composable
private fun SettingsMusicSources(
    activeServer: ServerConfig?,
    activeRouteRuntime: ServerRouteRuntimeState?,
    serverCount: Int,
    onOpenServerManager: () -> Unit,
) {
    val colors = AmTheme.colors
    val sourceSummary = when {
        activeServer == null -> "尚未选择音乐来源"
        activeServer.isLocalFolder -> {
            val count = LocalFolderManifestCodec.decode(activeServer.primaryUrl).size
            "本机音乐 · ${activeServer.name} · 共 $count 个目录"
        }
        else -> {
            val activeEp = resolveActiveEndpoint(activeServer, activeRouteRuntime)
            val epLabel = activeEp?.effectiveLabel?.ifBlank { extractReadableHost(activeServer.primaryUrl) }
                ?: extractReadableHost(activeServer.primaryUrl)
            val latency = activeEp?.let { activeRouteRuntime?.endpointHealth?.get(it.id) }
                ?.takeIf { it.status == EndpointProbeStatus.REACHABLE }
                ?.latencyMs
            val routeSuffix = if (latency != null) "$epLabel (${latency}ms)" else epLabel
            val countSuffix = if (serverCount > 1) " · 共 $serverCount 个来源" else ""
            "${activeServer.name} · $routeSuffix$countSuffix"
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSectionHeader("音乐来源与线路")
        AmCard(
            shape = AmShapes.ContextMenu,
            onClick = onOpenServerManager,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_manage_servers"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .background(colors.brandContainer, AmShapes.SearchField),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = AmIcons.Library,
                        contentDescription = null,
                        tint = colors.brandPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "管理音乐来源与线路",
                        style = AmTheme.typography.headline,
                        color = colors.labelPrimary,
                    )
                    Text(
                        text = sourceSummary,
                        style = AmTheme.typography.caption1.tabularNumbers,
                        color = colors.labelSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = AmIcons.ChevronRight,
                    contentDescription = null,
                    tint = colors.labelTertiary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        style = AmTheme.typography.caption1.copy(
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.2.sp,
        ),
        color = AmTheme.colors.labelSecondary,
        modifier = Modifier.padding(horizontal = 8.dp),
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .testTag(testTag)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = AmTheme.typography.body,
            color = if (enabled) titleColor else AmTheme.colors.labelTertiary,
            modifier = Modifier.weight(1f, fill = false),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!trailingText.isNullOrBlank()) {
                Text(
                    text = trailingText,
                    style = AmTheme.typography.subhead.tabularNumbers,
                    color = AmTheme.colors.labelSecondary,
                )
            }
            Text(
                text = "›",
                style = AmTheme.typography.headline,
                color = AmTheme.colors.labelTertiary,
            )
        }
    }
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
    val colors = AmTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = AmTheme.typography.body,
                color = colors.labelPrimary,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = colors.brandPrimary,
            ),
        )
    }
}


@Composable
internal fun SettingsChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = AmTheme.colors
    Text(
        text = label,
        style = AmTheme.typography.caption1.copy(
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        ),
        color = when {
            !enabled -> colors.labelTertiary
            selected -> Color.White
            else -> colors.labelPrimary
        },
        modifier = modifier
            .clip(AmShapes.Pill)
            .background(
                if (selected && enabled) colors.brandPrimary else colors.surfaceElevated,
                AmShapes.Pill,
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 8.dp),
    )
}
