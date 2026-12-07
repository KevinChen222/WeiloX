package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import ui.feice.mochi.basic.MochiButtonStyle
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.launch
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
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
    onSetLockscreenLyricsEnabled: (Boolean) -> Unit = {},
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
    onSetBackgroundCatalogSyncEnabled: (ServerId, Boolean) -> Unit = { _, _ -> },
    onRebuildCatalogIndex: () -> Unit = {},
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val colors = AmTheme.colors
    val cardShape = AmShapes.ContextMenu
    val sheetShape = remember {
        ContinuousRoundedRectangle(
            topStart = 26.dp,
            topEnd = 26.dp,
            bottomEnd = 0.dp,
            bottomStart = 0.dp,
        )
    }
    val backup = backupSection ?: rememberSettingsBackupSection()
    var showHifiDspSheet by remember { mutableStateOf(false) }
    var showRebuildIndexConfirm by remember { mutableStateOf(false) }
    val settingsContextMenuState = rememberAmContextMenuState()
    val settingsMenuBackdrop = rememberLiquidBackdrop()
    val sheetHeaderBackdrop = rememberLiquidBackdrop()
    val dragOffsetPx = remember { Animatable(0f) }
    val dragScope = rememberCoroutineScope()
    val dismissThresholdPx = with(density) { 110.dp.toPx() }
    val maxScrimFadePx = with(density) { 320.dp.toPx() }.coerceAtLeast(1f)
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val sheetRimColor = if (colors.isDark) {
        Color.White.copy(alpha = 0.14f)
    } else {
        Color.White.copy(alpha = 0.72f)
    }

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
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val dragProgress = (dragOffsetPx.value / maxScrimFadePx).coerceIn(0f, 1f)
                        val scrimAlpha = (if (colors.isDark) 0.56f else 0.36f) * (1f - dragProgress * 0.75f)
                        drawRect(Color.Black.copy(alpha = scrimAlpha))
                    },
            ) {
                // Tapping the top revealed scrim band dismisses the sheet.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .height(16.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onBack,
                        ),
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .padding(top = 12.dp)
                        .graphicsLayer {
                            translationY = dragOffsetPx.value.coerceAtLeast(0f)
                        }
                        .clip(sheetShape)
                        .background(colors.bgGroupedPrimary, sheetShape)
                        .border(width = 0.6.dp, color = sheetRimColor, shape = sheetShape)
                        .liquidGlassSource(
                            backdrop = settingsMenuBackdrop,
                            enabled = settingsContextMenuState.isOverlayActive,
                        )
                        .testTag("settings_center_screen"),
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .liquidGlassSource(
                                backdrop = sheetHeaderBackdrop,
                                enabled = true,
                            )
                            .testTag("settings_center_list"),
                        contentPadding = PaddingValues(
                            start = 20.dp,
                            end = 20.dp,
                            top = 74.dp,
                            bottom = navBottomPadding + 28.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
            item(key = "settings_account") {
                SettingsMusicSources(
                    activeServer = activeServer,
                    activeRouteRuntime = activeRouteRuntime,
                    serverCount = serverCount,
                    onOpenServerManager = onOpenServerManager,
                    onSetBackgroundCatalogSyncEnabled = onSetBackgroundCatalogSyncEnabled,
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
                                subtitle = "ColorOS 流体云展开卡片原生歌词与第三方状态栏歌词接口",
                                checked = playbackSettings.statusBarLyricsEnabled,
                                testTag = "settings_statusbar_lyrics_switch",
                                onCheckedChange = {
                                    DebugEventRecorder.log("SETTINGS", "StatusBarLyrics -> $it")
                                    onSetStatusBarLyricsEnabled(it)
                                },
                            )
                            AmHairlineDivider()
                            SettingsToggleRow(
                                title = "锁屏歌词",
                                subtitle = "锁屏亮屏播放时在系统锁屏媒体卡片副标题显示实时歌词，解锁或息屏自动恢复歌手名",
                                checked = playbackSettings.lockscreenLyricsEnabled,
                                testTag = "settings_lockscreen_lyrics_switch",
                                onCheckedChange = {
                                    DebugEventRecorder.log("SETTINGS", "LockscreenLyrics -> $it")
                                    onSetLockscreenLyricsEnabled(it)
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
                                usageSummarySuffix = "远程封面、远程歌词与音轨规格探测（清理不会删除已同步的曲库索引、离线下载与本地曲库）",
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
                            if (activeServer != null && !activeServer.isLocalFolder) {
                                AmHairlineDivider()
                                SettingsNavigationRow(
                                    title = "重建当前服务器曲库索引",
                                    titleColor = colors.labelPrimary,
                                    testTag = "settings_rebuild_catalog_index",
                                    onClick = { showRebuildIndexConfirm = true },
                                )
                            }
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

                    // Top edge-free progressive scrim + iOS sheet grabber + floating Liquid Glass close button
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .pointerInput(Unit) {
                                detectVerticalDragGestures(
                                    onDragEnd = {
                                        if (dragOffsetPx.value >= dismissThresholdPx) {
                                            onBack()
                                        } else {
                                            dragScope.launch {
                                                dragOffsetPx.animateTo(0f, AmMotion.SoftFadeSpring)
                                            }
                                        }
                                    },
                                    onDragCancel = {
                                        dragScope.launch {
                                            dragOffsetPx.animateTo(0f, AmMotion.SoftFadeSpring)
                                        }
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        val next = (dragOffsetPx.value + dragAmount).coerceAtLeast(0f)
                                        if (next > 0f || dragOffsetPx.value > 0f) {
                                            change.consume()
                                            dragScope.launch { dragOffsetPx.snapTo(next) }
                                        }
                                    },
                                )
                            },
                    ) {
                        AmTopProgressiveScrim(
                            modifier = Modifier.matchParentSize(),
                            baseColor = colors.bgGroupedPrimary,
                            backdrop = sheetHeaderBackdrop,
                            enableProgressiveBlur = !settingsContextMenuState.isOverlayActive,
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp, bottom = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(36.dp)
                                    .height(4.5.dp)
                                    .clip(AmShapes.Pill)
                                    .background(colors.labelTertiary.copy(alpha = 0.45f), AmShapes.Pill),
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(40.dp)
                                    .padding(horizontal = 16.dp),
                            ) {
                                Text(
                                    text = "设置",
                                    style = AmTheme.typography.navInlineTitle,
                                    color = colors.labelPrimary,
                                    modifier = Modifier.align(Alignment.Center),
                                )
                                LiquidGlassCircleButton(
                                    onClick = onBack,
                                    contentDescription = "完成",
                                    size = 36.dp,
                                    style = LiquidGlassStyle.CLEAR,
                                    backdrop = sheetHeaderBackdrop,
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .testTag("settings_done_button"),
                                ) {
                                    Image(
                                        painter = rememberVectorPainter(AmIcons.Close),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(colors.labelPrimary),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRebuildIndexConfirm && activeServer != null && !activeServer.isLocalFolder) {
        AlertDialog(
            onDismissRequest = { showRebuildIndexConfirm = false },
            containerColor = colors.surfaceElevated,
            titleContentColor = colors.labelPrimary,
            textContentColor = colors.labelSecondary,
            title = {
                Text(
                    text = "重建曲库索引",
                    style = AmTheme.typography.headline,
                )
            },
            text = {
                Text(
                    text = "将清除「${activeServer.name}」的本地曲库索引并重新从服务器同步，不会删除离线下载、收藏、设备歌单与本地曲库。",
                    style = AmTheme.typography.subhead,
                )
            },
            confirmButton = {
                WeiloMochiButton(
                    modifier = Modifier.testTag("settings_rebuild_catalog_confirm"),
                    style = MochiButtonStyle.Text,
                    minHeight = 40.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    yieldToScroll = true,
                    onClick = {
                        showRebuildIndexConfirm = false
                        DebugEventRecorder.log("SETTINGS", "RebuildCatalogIndex -> ${activeServer.id.value}")
                        onRebuildCatalogIndex()
                        Toast.makeText(context, "正在重建曲库索引…", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text(text = "重建", style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = colors.brandText)
                }
            },
            dismissButton = {
                WeiloMochiButton(
                    modifier = Modifier.testTag("settings_rebuild_catalog_cancel"),
                    style = MochiButtonStyle.Text,
                    minHeight = 40.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    yieldToScroll = true,
                    onClick = { showRebuildIndexConfirm = false },
                ) {
                    Text(text = "取消", style = AmTheme.typography.subhead, color = colors.labelSecondary)
                }
            },
        )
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
    onSetBackgroundCatalogSyncEnabled: (ServerId, Boolean) -> Unit,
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
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_manage_servers")
                        .clickable(onClick = onOpenServerManager)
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
                if (activeServer != null && !activeServer.isLocalFolder) {
                    AmHairlineDivider(startIndent = 16.dp, endIndent = 16.dp)
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        SettingsToggleRow(
                            title = "后台曲库同步",
                            subtitle = "登录后温和分页补全曲库与专辑总数；限流严格的共享服可关闭改用按需拉取",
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
            Image(
                painter = rememberVectorPainter(WeiloMochiIcons.chevronForward()),
                contentDescription = null,
                colorFilter = ColorFilter.tint(AmTheme.colors.labelTertiary),
                modifier = Modifier.size(15.dp),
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
        WeiloMochiSwitch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.clearAndSetSemantics {},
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
    WeiloMochiChip(
        label = label,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
    )
}
