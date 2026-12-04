package com.amplayer.navidrome.ui.downloads

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.ui.DetailCornerBackButton
import com.amplayer.navidrome.ui.DetailCornerTopBar
import com.amplayer.navidrome.ui.ServerConfirmation
import com.amplayer.navidrome.ui.ServerConfirmationHost
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec
import com.kyant.capsule.ContinuousRoundedRectangle
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList

private val CacheQuotaPresetsMb = listOf(0, 512, 2048, 5120, 10240)

/**
 * M6.1 ~ M6.3 Offline Downloads, Pure Offline Mode & Dual-Tier Cache Management Screen.
 */
@Composable
fun DownloadsScreen(
    activeServerId: ServerId?,
    downloads: ImmutableList<DownloadItemUi>,
    storageStats: StorageStatsSnapshot,
    playbackSettings: PlaybackSettings,
    onBack: () -> Unit,
    onSetOfflineMode: (Boolean) -> Unit,
    onSetWifiOnlyDownloads: (Boolean) -> Unit,
    onSetOfflineQuality: (OfflineDownloadQuality) -> Unit,
    onUpdateCacheQuotaMb: (Int) -> Unit,
    onClearStreamCache: () -> Unit,
    onPauseDownload: (ServerId, String) -> Unit,
    onResumeDownload: (ServerId, String) -> Unit,
    onRetryDownload: (ServerId, String) -> Unit,
    onDeleteDownload: (ServerId, String) -> Unit,
    onDeleteAllDownloads: (ServerId) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
    isClearingAllDownloads: Boolean = false,
) {
    val colors = AmTheme.colors
    val cardShape = ContinuousRoundedRectangle(16.dp)
    val backdrop = rememberLiquidBackdrop()
    val topBarBackdrop = rememberLiquidBackdrop()
    val collapseState = rememberLargeTitleCollapseState(listState)
    val cornerGlassSpec = remember(colors.isDark) {
        resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
    }
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topChromeClearance = statusBarTop + AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight
    var pendingClearAllServerId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingClearTarget = activeServerId?.takeIf {
        pendingClearAllServerId == it.value && downloads.isNotEmpty()
    }
    LaunchedEffect(downloads.isEmpty(), activeServerId) {
        if (downloads.isEmpty() || activeServerId?.value != pendingClearAllServerId) {
            pendingClearAllServerId = null
        }
    }

    BackHandler(enabled = pendingClearTarget == null, onBack = onBack)

    ServerConfirmationHost(
        modifier = modifier.fillMaxSize(),
        confirmation = pendingClearTarget?.let {
            ServerConfirmation.text(
                title = "清空全部离线下载？",
                body = "将从此设备删除全部 ${downloads.size} 首永久离线文件，此操作不可恢复。仅删除本机离线文件，不会影响服务器上的原始文件。",
                actionLabel = "确认清空",
                cancelLabel = "取消",
            )
        },
        backdrop = backdrop,
        isSubmitting = isClearingAllDownloads,
        onDismiss = { pendingClearAllServerId = null },
        onConfirm = {
            val target = pendingClearTarget
            if (target == null || isClearingAllDownloads) return@ServerConfirmationHost
            pendingClearAllServerId = null
            onDeleteAllDownloads(target)
        },
    ) { confirmationVisible ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(backdrop, enabled = confirmationVisible)
                .testTag("downloads_screen")
                .background(colors.bgGroupedPrimary),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .liquidGlassSource(topBarBackdrop, enabled = !confirmationVisible)
                    .testTag("downloads_list"),
                contentPadding = PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = topChromeClearance + 10.dp,
                    bottom = navBottom + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "downloads_large_title") {
                    Text(
                        text = "离线下载与缓存",
                        style = AmTheme.typography.largeTitle,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.graphicsLayer {
                            alpha = collapseState.largeTitleAlpha().coerceIn(0f, 1f)
                        },
                    )
                }

                // Pure Offline Mode Card
                item(key = "offline_mode_card") {
                    AmCard(shape = cardShape, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("downloads_offline_mode_switch")
                                .toggleable(
                                    value = playbackSettings.offlineMode,
                                    role = Role.Switch,
                                    onValueChange = onSetOfflineMode,
                                )
                                .heightIn(min = 48.dp)
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = "纯离线模式",
                                    style = AmTheme.typography.headline,
                                    color = colors.labelPrimary,
                                )
                                Text(
                                    text = "完全跳过网络探测，毫秒级秒开本地已下载/已缓存曲目",
                                    style = AmTheme.typography.caption1,
                                    color = colors.labelSecondary,
                                )
                            }
                            Switch(
                                checked = playbackSettings.offlineMode,
                                onCheckedChange = null,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = colors.brandPrimary,
                                ),
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                    }
                }

                // Offline Quality & Wi-Fi Only Card
                item(key = "download_prefs_card") {
                    AmCard(shape = cardShape, modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = "下载策略（filesDir/offline_downloads 独立隔离）",
                                style = AmTheme.typography.headline,
                                color = colors.labelPrimary,
                            )
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                DownloadPill(
                                    label = "原画无损 (RAW)",
                                    selected = playbackSettings.offlineDownloadQuality == OfflineDownloadQuality.ORIGINAL_LOSSLESS,
                                    testTag = "offline_quality_raw",
                                    onClick = { onSetOfflineQuality(OfflineDownloadQuality.ORIGINAL_LOSSLESS) },
                                )
                                DownloadPill(
                                    label = "省流 Opus 160k",
                                    selected = playbackSettings.offlineDownloadQuality == OfflineDownloadQuality.OPUS_SPACE_SAVER,
                                    testTag = "offline_quality_opus",
                                    onClick = { onSetOfflineQuality(OfflineDownloadQuality.OPUS_SPACE_SAVER) },
                                )
                            }
                            AmHairlineDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("downloads_wifi_only_switch")
                                    .toggleable(
                                        value = playbackSettings.wifiOnlyDownloads,
                                        role = Role.Switch,
                                        onValueChange = onSetWifiOnlyDownloads,
                                    )
                                    .heightIn(min = 48.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text("仅在 Wi-Fi 下下载", style = AmTheme.typography.body, color = colors.labelPrimary)
                                    Text("切换移动网络时自动暂停离线任务", style = AmTheme.typography.caption1, color = colors.labelSecondary)
                                }
                                Switch(
                                    checked = playbackSettings.wifiOnlyDownloads,
                                    onCheckedChange = null,
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = colors.brandPrimary,
                                    ),
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                        }
                    }
                }

                // Stream Cache Quota Card
                item(key = "stream_cache_card") {
                    AmCard(shape = cardShape, modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "边听边存缓存（SimpleCache LRU）",
                                style = AmTheme.typography.headline,
                                color = colors.labelPrimary,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "边听缓存：${formatMegabytes(storageStats.streamCacheBytes)}",
                                    style = AmTheme.typography.caption1.tabularNumbers,
                                    color = colors.labelSecondary,
                                )
                                Text(
                                    text = "永久离线：${formatMegabytes(storageStats.offlineDownloadsBytes)}",
                                    style = AmTheme.typography.caption1.tabularNumbers,
                                    color = colors.brandText,
                                )
                            }
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                CacheQuotaPresetsMb.forEach { mb ->
                                    val label = when (mb) {
                                        0 -> "关闭"
                                        512 -> "512MB"
                                        else -> "${mb / 1024}GB"
                                    }
                                    DownloadPill(
                                        label = label,
                                        selected = playbackSettings.cacheSizeLimitMb == mb,
                                        testTag = "cache_quota_$mb",
                                        onClick = { onUpdateCacheQuotaMb(mb) },
                                    )
                                }
                            }
                            AmHairlineDivider()
                            Text(
                                text = "一键清理边听缓存（不删除永久下载曲目）",
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.brandText,
                                modifier = Modifier
                                    .testTag("clear_stream_cache_button")
                                    .clickable(onClick = onClearStreamCache)
                                    .padding(vertical = 4.dp),
                            )
                        }
                    }
                }

                // Active & Completed Downloads Header
                item(key = "downloads_queue_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "下载队列与已离线 (${downloads.size})",
                            style = AmTheme.typography.title3,
                            color = colors.labelPrimary,
                        )
                        if (downloads.isNotEmpty() && activeServerId != null) {
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("downloads_clear_all_button")
                                    .clip(AmShapes.Pill)
                                    .clickable(
                                        enabled = !isClearingAllDownloads,
                                        role = Role.Button,
                                        onClick = { pendingClearAllServerId = activeServerId.value },
                                    )
                                    .padding(horizontal = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "清空全部",
                                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (!isClearingAllDownloads) colors.destructive else colors.labelTertiary,
                                )
                            }
                        }
                    }
                }

                if (downloads.isEmpty()) {
                    item(key = "downloads_empty") {
                        Text(
                            text = "暂无离线下载记录。可在任意专辑详情页点击「+」或曲目菜单将整张专辑或单曲下载至本地。",
                            style = AmTheme.typography.subhead,
                            color = colors.labelSecondary,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                } else {
                    items(
                        items = downloads,
                        key = { "${it.record.serverId.value}_${it.record.songId}" },
                    ) { item ->
                        val record = item.record
                        DownloadRecordRow(
                            item = item,
                            onPause = { onPauseDownload(record.serverId, record.songId) },
                            onResume = { onResumeDownload(record.serverId, record.songId) },
                            onRetry = { onRetryDownload(record.serverId, record.songId) },
                            onDelete = { onDeleteDownload(record.serverId, record.songId) },
                        )
                    }
                }
            }

            AmTopProgressiveScrim(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(topChromeClearance + 18.dp),
                baseColor = colors.bgGroupedPrimary,
                backdrop = topBarBackdrop,
                enableProgressiveBlur = !confirmationVisible,
            )

            DetailCornerTopBar(
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                DetailCornerBackButton(
                    onClick = onBack,
                    spec = cornerGlassSpec,
                    iconTint = colors.labelPrimary,
                    backdrop = topBarBackdrop,
                    canSampleBackdrop = { !confirmationVisible },
                    testTag = "downloads_back",
                    modifier = Modifier.align(Alignment.CenterStart),
                )
                Text(
                    text = "离线下载与缓存",
                    style = AmTheme.typography.navInlineTitle,
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .graphicsLayer {
                            alpha = (1f - collapseState.largeTitleAlpha()).coerceIn(0f, 1f)
                        },
                )
            }
        }
    }
}

internal enum class DownloadPrimaryAction {
    NONE,
    PAUSE,
    RESUME,
    RETRY_DOWNLOAD,
}

internal enum class DownloadStatusTone {
    NEUTRAL,
    COMPLETED,
    DESTRUCTIVE,
}

internal data class DownloadRowPresentation(
    val statusText: String,
    val statusTone: DownloadStatusTone,
    val primaryAction: DownloadPrimaryAction,
    val deleteLabel: String,
    val showProgressBar: Boolean,
)

internal fun resolveDownloadRowPresentation(record: OfflineDownloadRecord): DownloadRowPresentation {
    val errorText = record.errorMessage?.trim()?.takeIf { it.isNotEmpty() }
    return when (record.status) {
        DownloadStatus.QUEUED -> DownloadRowPresentation(
            statusText = "排队中",
            statusTone = DownloadStatusTone.NEUTRAL,
            primaryAction = DownloadPrimaryAction.PAUSE,
            deleteLabel = "删除",
            showProgressBar = false,
        )
        DownloadStatus.DOWNLOADING -> DownloadRowPresentation(
            statusText = "下载中",
            statusTone = DownloadStatusTone.NEUTRAL,
            primaryAction = DownloadPrimaryAction.PAUSE,
            deleteLabel = "删除",
            showProgressBar = record.totalBytes > 0L,
        )
        DownloadStatus.PUBLISHING -> DownloadRowPresentation(
            statusText = "正在保存",
            statusTone = DownloadStatusTone.NEUTRAL,
            primaryAction = DownloadPrimaryAction.NONE,
            deleteLabel = "删除",
            showProgressBar = false,
        )
        DownloadStatus.PAUSED -> DownloadRowPresentation(
            statusText = "已暂停",
            statusTone = DownloadStatusTone.NEUTRAL,
            primaryAction = DownloadPrimaryAction.RESUME,
            deleteLabel = "删除",
            showProgressBar = false,
        )
        DownloadStatus.COMPLETED -> DownloadRowPresentation(
            statusText = "已离线",
            statusTone = DownloadStatusTone.COMPLETED,
            primaryAction = DownloadPrimaryAction.NONE,
            deleteLabel = "删除",
            showProgressBar = false,
        )
        DownloadStatus.DELETING -> DownloadRowPresentation(
            statusText = errorText ?: "正在删除",
            statusTone = if (errorText != null) DownloadStatusTone.DESTRUCTIVE else DownloadStatusTone.NEUTRAL,
            primaryAction = DownloadPrimaryAction.NONE,
            deleteLabel = if (errorText != null) "重试删除" else "删除",
            showProgressBar = false,
        )
        DownloadStatus.FAILED -> DownloadRowPresentation(
            statusText = errorText ?: "下载失败",
            statusTone = DownloadStatusTone.NEUTRAL,
            primaryAction = DownloadPrimaryAction.RETRY_DOWNLOAD,
            deleteLabel = "删除",
            showProgressBar = false,
        )
    }
}

@Composable
private fun DownloadRecordRow(
    item: DownloadItemUi,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    val record = item.record
    val colors = AmTheme.colors
    val cardShape = ContinuousRoundedRectangle(14.dp)
    val presentation = resolveDownloadRowPresentation(record)
    val statusColor = when (presentation.statusTone) {
        DownloadStatusTone.COMPLETED -> colors.brandText
        DownloadStatusTone.DESTRUCTIVE -> colors.destructive
        DownloadStatusTone.NEUTRAL -> colors.labelSecondary
    }

    AmCard(shape = cardShape, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = AmTheme.typography.headline,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!item.artistName.isNullOrBlank()) {
                        val subtitle = if (!item.albumTitle.isNullOrBlank()) {
                            "${item.artistName} · ${item.albumTitle}"
                        } else {
                            item.artistName
                        }
                        Text(
                            text = subtitle,
                            style = AmTheme.typography.caption1,
                            color = colors.labelSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = "${presentation.statusText} · ${record.format.uppercase()} · ${formatMegabytes(record.bytesDownloaded)}",
                        style = AmTheme.typography.caption1.tabularNumbers,
                        color = statusColor,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (presentation.primaryAction) {
                        DownloadPrimaryAction.PAUSE -> ActionLink("暂停", colors.labelPrimary, onPause)
                        DownloadPrimaryAction.RESUME -> ActionLink("继续", colors.brandText, onResume)
                        DownloadPrimaryAction.RETRY_DOWNLOAD -> ActionLink("重试", colors.brandText, onRetry)
                        DownloadPrimaryAction.NONE -> Unit
                    }
                    ActionLink(presentation.deleteLabel, colors.destructive, onDelete)
                }
            }
            if (presentation.showProgressBar) {
                val progress = (record.bytesDownloaded.toFloat() / record.totalBytes.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { progress },
                    color = colors.brandPrimary,
                    trackColor = colors.surfaceElevated,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun ActionLink(label: String, color: Color, onClick: () -> Unit) {
    Text(
        text = label,
        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
        color = color,
        modifier = Modifier
            .clip(AmShapes.Pill)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
    )
}

@Composable
private fun DownloadPill(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = AmTheme.colors
    Text(
        text = label,
        style = AmTheme.typography.caption1.copy(
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        ),
        color = if (selected) Color.White else colors.labelPrimary,
        modifier = Modifier
            .testTag(testTag)
            .clip(AmShapes.Pill)
            .background(
                if (selected) colors.brandPrimary else colors.surfaceElevated,
                AmShapes.Pill,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 7.dp),
    )
}

private fun formatMegabytes(bytes: Long): String {
    val mb = bytes.coerceAtLeast(0L) / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}
