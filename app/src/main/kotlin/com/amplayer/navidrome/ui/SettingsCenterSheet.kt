package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmSegmentedControl
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.downloads.StorageStatsSnapshot
import com.amplayer.navidrome.ui.local.LocalFolderManagerCard
import com.amplayer.navidrome.ui.local.LocalScannerSettingsSection
import android.widget.Toast
import com.amplayer.navidrome.ui.settings.SettingsSlider
import com.amplayer.navidrome.ui.settings.NetworkQualitySection
import com.amplayer.navidrome.ui.settings.PlaybackSettingsSection
import com.amplayer.navidrome.ui.settings.SettingsCacheQuotaBlock
import com.amplayer.navidrome.ui.settings.audioCachePresets
import com.amplayer.navidrome.ui.settings.imageCachePresets
import com.amplayer.navidrome.ui.settings.rememberSettingsBackupSection
import com.amplayer.navidrome.ui.settings.AppLauncherIconSelector
import com.amplayer.navidrome.ui.settings.ColorOsKeepAliveHelper
import com.amplayer.navidrome.ui.settings.LauncherIconSwitcher
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

private val SettingsThemeLabels: ImmutableList<String> = persistentListOf(
    "跟随系统",
    "浅色",
    "深色",
    "OLED 黑",
)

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
    bottomBarBlurRadiusDp: Float = AppUiPrefsSnapshot.DEFAULT_BOTTOM_BAR_BLUR_RADIUS_DP,
    fontSection: @Composable () -> Unit,
    onSetBottomBarBlurRadiusDp: (Float) -> Unit = {},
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
    imageCacheLimitMb: Int = AppUiPrefsSnapshot.DEFAULT_IMAGE_CACHE_LIMIT_MB,
    onUpdateStreamCacheQuotaMb: (Int) -> Unit = {},
    onClearStreamCache: () -> Unit = {},
    onUpdateImageCacheQuotaMb: (Int) -> Unit = {},
    onClearImageCache: () -> Unit = {},
    onBuildBackupPayload: () -> AmPlayerBackupPayload = { AmPlayerBackupPayload() },
    onRestoreBackupPayload: (AmPlayerBackupPayload) -> Unit = {},
    localFolders: ImmutableList<LocalFolderStats> = persistentListOf(),
    isLocalScanning: Boolean = false,
    onAddLocalFolder: (folderUri: String) -> Unit = {},
    onToggleLocalFolderEnabled: (folderUri: String, enabled: Boolean) -> Unit = { _, _ -> },
    onRemoveLocalFolder: (folderUri: String) -> Unit = {},
    onRescanActiveLocalFolder: () -> Unit = {},
    onOpenServerManager: () -> Unit,
    onOpenLicenses: () -> Unit,
    onSignOut: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
    onRefreshStorageStats: () -> Unit = {},
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val colors = AmTheme.colors
    val cardShape = ContinuousRoundedRectangle(18.dp)
    val backup = rememberSettingsBackupSection(onBuildBackupPayload, onRestoreBackupPayload)
    var confirmRemoval by rememberSaveable(activeServer?.id?.value) { mutableStateOf(false) }
    if (confirmRemoval && activeServer != null) {
        AlertDialog(
            onDismissRequest = { confirmRemoval = false },
            title = { Text("移除当前音乐来源？") },
            text = { Text("将从此设备移除「${activeServer.name}」的连接和曲库记录。原始音乐文件会保留。") },
            dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("取消") } },
            confirmButton = {
                TextButton(onClick = { confirmRemoval = false; onSignOut() }) { Text("移除", color = colors.destructive) }
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("settings_center_screen")
            .background(colors.bgGroupedPrimary)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Inline iOS modal sheet top bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .background(colors.surfaceCard)
                .padding(horizontal = 16.dp),
        ) {
            Text(
                text = "设置",
                style = AmTheme.typography.navInlineTitle,
                color = colors.labelPrimary,
                modifier = Modifier.align(Alignment.Center),
            )
            Text(
                text = "完成",
                style = AmTheme.typography.headline,
                color = colors.brandPrimary,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .testTag("settings_done_button")
                    .clip(AmShapes.SearchField)
                    .clickable(onClick = onBack)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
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
            // Account & Server Card
            if (activeServer != null) {
                item(key = "settings_account") {
                    AmCard(shape = cardShape, modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(colors.brandPrimary),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = activeServer.username.take(1).uppercase(),
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = activeServer.name,
                                        style = AmTheme.typography.headline,
                                        color = colors.labelPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = if (activeServer.isLocalFolder) {
                                            "本地文件夹 · ${LocalFolderLibraryManager.formatFolderSubtitle(activeServer.primaryUrl)}"
                                        } else {
                                            "${activeServer.username} · ${activeServer.primaryUrl}"
                                        },
                                        style = AmTheme.typography.caption1,
                                        color = colors.labelSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            AmHairlineDivider()
                            SettingsNavigationRow(
                                title = "管理服务器与本地音乐 ($serverCount)",
                                titleColor = colors.brandPrimary,
                                testTag = "settings_manage_servers",
                                onClick = onOpenServerManager,
                            )
                        }
                    }
                }

                if (activeServer.isLocalFolder) {
                    item(key = "settings_local_folders_${activeServer.id.value}") {
                        val mergedFolders = remember(activeServer.primaryUrl, localFolders) {
                            LocalFolderManifestCodec.mergeWithStats(
                                rawPrimaryUrl = activeServer.primaryUrl,
                                scannedStats = localFolders,
                            ).toImmutableList()
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SettingsSectionHeader("本地音乐文件夹")
                            LocalFolderManagerCard(
                                folders = mergedFolders,
                                isScanning = isLocalScanning,
                                onAddFolder = onAddLocalFolder,
                                onToggleFolderEnabled = onToggleLocalFolderEnabled,
                                onRemoveFolder = onRemoveLocalFolder,
                                onRescan = onRescanActiveLocalFolder,
                            )
                        }
                    }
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
            }

            // Appearance: Theme Mode & Bottom Bar Blur
            item(key = "settings_appearance") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader("外观")
                    AmCard(shape = cardShape, modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "主题模式",
                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                                    color = colors.labelPrimary,
                                    modifier = Modifier.testTag("settings_theme_status"),
                                )
                                AmSegmentedControl(
                                    options = SettingsThemeLabels,
                                    selectedIndex = AmThemeMode.entries.indexOf(themeMode),
                                    onSelectIndex = { idx ->
                                        val next = AmThemeMode.entries[idx]
                                        DebugEventRecorder.log("SETTINGS", "ThemeMode -> ${next.name}")
                                        onSelectThemeMode(next)
                                    },
                                    modifier = Modifier.testTag("theme_mode_segmented"),
                                )
                            }

                            AmHairlineDivider()

                            SettingsSlider(
                                title = "底栏模糊程度",
                                value = AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(bottomBarBlurRadiusDp),
                                range = AppUiPrefsSnapshot.MIN_BOTTOM_BAR_BLUR_RADIUS_DP..AppUiPrefsSnapshot.MAX_BOTTOM_BAR_BLUR_RADIUS_DP,
                                step = 1f,
                                format = { "${it.roundToInt()} dp" },
                                onCommit = { onSetBottomBarBlurRadiusDp(it.roundToInt().toFloat()) },
                                tag = "setting_bottom_bar_blur",
                                default = AppUiPrefsSnapshot.DEFAULT_BOTTOM_BAR_BLUR_RADIUS_DP,
                            )

                            AmHairlineDivider()

                            var activeLauncherIcon by remember(context) {
                                mutableStateOf(LauncherIconSwitcher.currentIcon(context))
                            }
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

            // Custom Font (TTF / OTF with system fallback for missing glyphs)
            item(key = "settings_custom_font") {
                fontSection()
            }

            item(key = "settings_network_quality") {
                NetworkQualitySection(playbackSettings, onUpdateWifiProfile, onUpdateCellularProfile)
            }
            item(key = "settings_audio_engine") {
                PlaybackSettingsSection(playbackSettings, onUpdateReplayGainMode, onUpdateReplayGainPreAmpDb, onUpdateCrossfadeDurationSec)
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
                                subtitle = "仅使用本地文件、已下载的音乐和播放缓存",
                                checked = playbackSettings.offlineMode,
                                testTag = "settings_offline_mode_switch",
                                onCheckedChange = {
                                    DebugEventRecorder.log("SETTINGS", "OfflineMode -> $it")
                                    onSetOfflineMode(it)
                                },
                            )
                            AmHairlineDivider()
                            Text("清理缓存会保留已下载的音乐。", style = AmTheme.typography.caption1, color = colors.labelSecondary, modifier = Modifier.padding(top = 10.dp))
                            SettingsCacheQuotaBlock(
                                title = "歌曲缓存上限",
                                usedBytes = storageStats.streamCacheBytes,
                                selectedQuotaMb = playbackSettings.cacheSizeLimitMb,
                                presets = audioCachePresets,
                                onRefresh = onRefreshStorageStats,
                                blockTestTag = "setting_audio_cache_quota",
                                clearTestTag = "setting_audio_cache_clear",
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
                                title = "图片缓存上限",
                                usedBytes = storageStats.imageCacheBytes,
                                selectedQuotaMb = imageCacheLimitMb,
                                presets = imageCachePresets,
                                onRefresh = onRefreshStorageStats,
                                blockTestTag = "setting_image_cache_quota",
                                clearTestTag = "setting_image_cache_clear",
                                onSelectQuotaMb = { quotaMb ->
                                    DebugEventRecorder.log("SETTINGS", "ImageCacheQuotaMb -> $quotaMb")
                                    onUpdateImageCacheQuotaMb(quotaMb)
                                },
                                onClear = {
                                    DebugEventRecorder.log("SETTINGS", "ClearImageCache")
                                    onClearImageCache()
                                },
                            )
                            AmHairlineDivider()
                            SettingsNavigationRow(
                                title = "管理下载的音乐",
                                titleColor = colors.brandPrimary,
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

            item(key = "settings_backup") { backup() }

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

            // Destructive Sign Out
            if (activeServer != null) {
                item(key = "settings_sign_out") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_logout_button")
                            .clip(cardShape)
                            .background(colors.surfaceCard, cardShape)
                            .border(0.5.dp, colors.glassBorderHighlight, cardShape)
                            .clickable { confirmRemoval = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "移除当前音乐来源",
                            style = AmTheme.typography.headline,
                            color = colors.destructive,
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
        )
        Text(
            text = "›",
            style = AmTheme.typography.headline,
            color = AmTheme.colors.labelTertiary,
        )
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
