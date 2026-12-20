package com.amplayer.navidrome.ui.downloads

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import android.content.Context
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDownloadButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiProgressBar
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.ui.LibrarySubPageMetrics
import com.amplayer.navidrome.ui.ServerConfirmation
import com.amplayer.navidrome.ui.ServerConfirmationHost
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LibraryTitleZoomKey
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.LocalLibraryTitleZoomRegistry
import com.amplayer.navidrome.ui.navigation.libraryTitleZoomTargetTitle
import com.amplayer.navidrome.ui.rememberTopChromeBackdropMaxRecordHeightPxProvider
import com.amplayer.navidrome.ui.settings.SettingsSubPageFloatingHeader
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.computeSettingsSubPageTopClearance
import com.amplayer.navidrome.ui.shouldEnableLibrarySubPageTopBarBackdrop
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDownloadState
import ui.feice.mochi.basic.MochiLinearGauge
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.MochiCounterText
import ui.feice.mochi.effect.content.mochiBlurReveal
import ui.feice.mochi.list.LocalMochiListItemSpacing
import ui.feice.mochi.list.MochiSwipeAction
import ui.feice.mochi.list.MochiSwipeRow
import ui.feice.mochi.list.mochiListSection
import ui.feice.mochi.list.rows

private val CacheQuotaPresetsMb = listOf(0, 512, 2048, 5120, 10240)
private val DownloadsListItemSpacing = 16.dp

/**
 * Computes the top content clearance for [DownloadsScreen]:
 * - Embedded root bottom-bar tab ([isEmbeddedTab] = true): aligns directly at
 *   `statusBarTop + AmTopChromeMetrics.TopOffset` (`+6.dp`), matching `ListenNowScreen` and
 *   `LibraryRootScreen`.
 * - Standalone/pushed screen ([isEmbeddedTab] = false): clears the floating back-button header via
 *   [computeSettingsSubPageTopClearance] (`statusBarTop + 60.dp`), preserving `LibraryTitleZoom`.
 */
internal fun computeDownloadsTopContentPadding(
    statusBarTop: Dp,
    isEmbeddedTab: Boolean,
): Dp = if (isEmbeddedTab) {
    statusBarTop + AmTopChromeMetrics.TopOffset
} else {
    computeSettingsSubPageTopClearance(statusBarTop)
}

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
    isEmbeddedTab: Boolean = false,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
) {
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    val backdrop = rememberLiquidBackdrop()
    val topBarBackdrop = rememberLiquidBackdrop()
    val dialogBackdropTracker = rememberModalBackdropDemandTracker()
    val isNavTransitioning = LocalIsNavTransitioning.current
    val context = LocalContext.current
    if (isEmbeddedTab) {
        BindDockScrollMinimization(
            listState = listState,
            onScrollMinimizedChanged = onScrollMinimizedChanged,
            allowUpwardExpand = true,
        )
    }
    val collapseState = rememberLargeTitleCollapseState(listState)
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val topBarScrimAlphaState = animateFloatAsState(
        targetValue = if (isEmbeddedTab && !collapseState.isPinned) 0f else 1f,
        animationSpec = AmMotion.SoftFadeSpring,
        label = "downloads_top_scrim_alpha",
    )
    val isTopBarScrimVisible by remember(topBarScrimAlphaState) {
        derivedStateOf {
            topBarScrimAlphaState.value > LibrarySubPageMetrics.TopScrimVisibilityThreshold
        }
    }
    val topBarBackdropEnabled = if (isEmbeddedTab) {
        shouldEnableLibrarySubPageTopBarBackdrop(
            isRootTab = true,
            hasTrailingAction = false,
            isPinned = collapseState.isPinned,
            isScrimVisible = isTopBarScrimVisible,
            isOccludedByAlbumZoom = false,
            browseBackdropAllowed = browseBackdropAllowed(),
        )
    } else {
        true
    }
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val embeddedBottomClearance = LocalAmBottomChromePadding.current
    val topContentClearance = computeDownloadsTopContentPadding(
        statusBarTop = statusBarTop,
        isEmbeddedTab = isEmbeddedTab,
    )
    var pendingClearAllServerId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingClearTarget = activeServerId?.takeIf {
        pendingClearAllServerId == it.value && downloads.isNotEmpty()
    }
    LaunchedEffect(downloads.isEmpty(), activeServerId) {
        if (downloads.isEmpty() || activeServerId?.value != pendingClearAllServerId) {
            pendingClearAllServerId = null
        }
    }

    BackHandler(enabled = !isEmbeddedTab && pendingClearTarget == null, onBack = onBack)

    CompositionLocalProvider(
        LocalLiquidBackdrop provides backdrop,
        LocalModalBackdropDemandTracker provides dialogBackdropTracker,
    ) {
        ProvideWeiloMochiBackdrop(backdrop) {
            val clearAllTitle = stringResource(R.string.downloads_clear_all_dialog_title)
            val clearAllBody = stringResource(R.string.downloads_clear_all_dialog_body, downloads.size)
            val clearAllConfirmLabel = stringResource(R.string.downloads_clear_all_confirm)
            val clearAllCancelLabel = stringResource(R.string.downloads_clear_all_cancel)
            ServerConfirmationHost(
                modifier = modifier.fillMaxSize(),
                confirmation = pendingClearTarget?.let {
                    ServerConfirmation.text(
                        title = clearAllTitle,
                        body = clearAllBody,
                        actionLabel = clearAllConfirmLabel,
                        cancelLabel = clearAllCancelLabel,
                        holdToConfirm = true,
                    )
                },
                backdrop = backdrop,
                isSubmitting = isClearingAllDownloads,
                onDismiss = { pendingClearAllServerId = null },
                onConfirm = {
                    val target = pendingClearTarget
                    if (target == null || isClearingAllDownloads) return@ServerConfirmationHost
                    val clearedCount = downloads.size
                    pendingClearAllServerId = null
                    onDeleteAllDownloads(target)
                    toastController.showSuccess(
                        title = context.getString(R.string.downloads_cleared_all_toast_title),
                        subtitle = context.getString(R.string.downloads_cleared_all_toast_subtitle, clearedCount),
                    )
                },
            ) { confirmationVisible ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .liquidGlassSource(backdrop, enabled = confirmationVisible || dialogBackdropTracker.isActive)
                        .testTag("downloads_screen")
                        .background(colors.bgGroupedPrimary),
                ) {
                    val downloadsListColors = weiloMochiListColors()
                    val completedCount = remember(downloads) {
                        downloads.count { it.record.status == DownloadStatus.COMPLETED }
                    }
                    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
                    CompositionLocalProvider(LocalMochiListItemSpacing provides DownloadsListItemSpacing) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .liquidGlassSource(
                                backdrop = topBarBackdrop,
                                enabled = topBarBackdropEnabled,
                                freezeRecording = {
                                    confirmationVisible || dialogBackdropTracker.isActive || isNavTransitioning
                                },
                                maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                            )
                            .testTag("downloads_list"),
                contentPadding = PaddingValues(
                    start = SettingsSubPageMetrics.HorizontalPadding,
                    end = SettingsSubPageMetrics.HorizontalPadding,
                    top = topContentClearance,
                    bottom = if (isEmbeddedTab) {
                        embeddedBottomClearance + 16.dp
                    } else {
                        navBottom + SettingsSubPageMetrics.BottomClearanceExtra
                    },
                ),
                verticalArrangement = Arrangement.spacedBy(DownloadsListItemSpacing),
            ) {
                item(key = "downloads_large_title") {
                    val downloadsTitle = stringResource(R.string.downloads_title)
                    if (isEmbeddedTab) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = AmTopChromeMetrics.ControlRowHeight),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                text = downloadsTitle,
                                style = AmTheme.typography.largeTitle,
                                color = colors.labelPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                minFontScale = 0.85f,
                                modifier = Modifier.mochiBlurReveal(
                                    visible = collapseState.largeTitleAlpha,
                                    blur = 3.dp,
                                    rise = 4.dp,
                                ),
                            )
                        }
                    } else {
                        Text(
                            text = downloadsTitle,
                            style = AmTheme.typography.largeTitle,
                            color = colors.labelPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .libraryTitleZoomTargetTitle(
                                    label = downloadsTitle,
                                    textStyle = AmTheme.typography.largeTitle,
                                    textColor = colors.labelPrimary,
                                    isInline = false,
                                    alphaProvider = collapseState.largeTitleAlpha,
                                    explicitKey = LibraryTitleZoomKey.Downloads,
                                )
                                .graphicsLayer {
                                    alpha = collapseState.largeTitleAlpha().coerceIn(0f, 1f)
                                },
                        )
                    }
                }

                // Pure Offline Mode Card
                item(key = "offline_mode_card") {
                    val offlineRowInteraction = remember { MutableInteractionSource() }
                    WeiloMochiListCard(animateHeight = false) {
                        WeiloMochiListRow(
                            title = stringResource(R.string.downloads_pure_offline_title),
                            subtitle = stringResource(R.string.downloads_pure_offline_subtitle),
                            trailing = {
                                WeiloMochiSwitch(
                                    checked = playbackSettings.offlineMode,
                                    onCheckedChange = onSetOfflineMode,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            },
                            modifier = Modifier
                                .testTag("downloads_offline_mode_switch")
                                .toggleable(
                                    value = playbackSettings.offlineMode,
                                    interactionSource = offlineRowInteraction,
                                    indication = null,
                                    role = Role.Switch,
                                    onValueChange = onSetOfflineMode,
                                ),
                        )
                    }
                }

                // Offline Quality & Wi-Fi Only Card
                item(key = "download_prefs_card") {
                    WeiloMochiListSection(
                        header = stringResource(R.string.downloads_policy_section_header),
                        footer = stringResource(R.string.downloads_policy_section_footer),
                        animateHeight = false,
                    ) {
                        WeiloMochiChipGroup(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            contentPadding = PaddingValues(0.dp),
                            spacing = 8.dp,
                        ) {
                            DownloadPill(
                                label = stringResource(R.string.downloads_quality_raw),
                                selected = playbackSettings.offlineDownloadQuality == OfflineDownloadQuality.ORIGINAL_LOSSLESS,
                                testTag = "offline_quality_raw",
                                onClick = { onSetOfflineQuality(OfflineDownloadQuality.ORIGINAL_LOSSLESS) },
                            )
                            DownloadPill(
                                label = stringResource(R.string.downloads_quality_opus160),
                                selected = playbackSettings.offlineDownloadQuality == OfflineDownloadQuality.OPUS_SPACE_SAVER,
                                testTag = "offline_quality_opus",
                                onClick = { onSetOfflineQuality(OfflineDownloadQuality.OPUS_SPACE_SAVER) },
                            )
                        }
                        val wifiRowInteraction = remember { MutableInteractionSource() }
                        WeiloMochiListRow(
                            title = stringResource(R.string.downloads_wifi_only_title),
                            subtitle = stringResource(R.string.downloads_wifi_only_subtitle),
                            trailing = {
                                WeiloMochiSwitch(
                                    checked = playbackSettings.wifiOnlyDownloads,
                                    onCheckedChange = onSetWifiOnlyDownloads,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            },
                            modifier = Modifier
                                .testTag("downloads_wifi_only_switch")
                                .toggleable(
                                    value = playbackSettings.wifiOnlyDownloads,
                                    interactionSource = wifiRowInteraction,
                                    indication = null,
                                    role = Role.Switch,
                                    onValueChange = onSetWifiOnlyDownloads,
                                ),
                        )
                    }
                }

                // Stream Cache Quota Card
                item(key = "stream_cache_card") {
                    val cacheOffLabel = stringResource(R.string.downloads_cache_off)
                    WeiloMochiListSection(
                        header = stringResource(R.string.downloads_stream_cache_header),
                        animateHeight = false,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = stringResource(R.string.downloads_stream_cache_label),
                                        style = AmTheme.typography.caption1,
                                        color = colors.labelSecondary,
                                    )
                                    MochiCounterText(
                                        value = bytesToTenthsOfMb(storageStats.streamCacheBytes),
                                        color = colors.labelSecondary,
                                        style = AmTheme.typography.caption1,
                                        format = ::formatTenthsOfMegabytes,
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = stringResource(R.string.downloads_permanent_offline_label),
                                        style = AmTheme.typography.caption1,
                                        color = colors.brandText,
                                    )
                                    MochiCounterText(
                                        value = bytesToTenthsOfMb(storageStats.offlineDownloadsBytes),
                                        color = colors.brandText,
                                        style = AmTheme.typography.caption1,
                                        format = ::formatTenthsOfMegabytes,
                                    )
                                }
                            }
                            if (playbackSettings.cacheSizeLimitMb > 0) {
                                val limitMb = playbackSettings.cacheSizeLimitMb.toFloat()
                                val usedMb = (storageStats.streamCacheBytes.coerceAtLeast(0L) / (1024.0 * 1024.0))
                                    .toFloat()
                                    .coerceIn(0f, limitMb)
                                val gaugeColor = if (usedMb >= limitMb * 0.9f) colors.destructive else colors.brandPrimary
                                val limitLabel = if (playbackSettings.cacheSizeLimitMb % 1024 == 0) {
                                    "${playbackSettings.cacheSizeLimitMb / 1024} GB"
                                } else {
                                    "${playbackSettings.cacheSizeLimitMb} MB"
                                }
                                MochiLinearGauge(
                                    value = usedMb,
                                    range = 0f..limitMb,
                                    minLabel = "0",
                                    maxLabel = limitLabel,
                                    color = gaugeColor,
                                    trackColor = gaugeColor.copy(alpha = 0.18f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("downloads_stream_cache_gauge"),
                                )
                            }
                            WeiloMochiChipGroup(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(0.dp),
                                spacing = 6.dp,
                            ) {
                                CacheQuotaPresetsMb.forEach { mb ->
                                    val label = when (mb) {
                                        0 -> cacheOffLabel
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
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            WeiloMochiButton(
                                onClick = {
                                    onClearStreamCache()
                                    toastController.showInfo(
                                        context.getString(R.string.downloads_stream_cache_cleared_toast),
                                    )
                                },
                                style = MochiButtonStyle.Text,
                                minHeight = 36.dp,
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                                yieldToScroll = true,
                                modifier = Modifier.testTag("clear_stream_cache_button"),
                            ) {
                                Text(
                                    text = stringResource(R.string.downloads_clear_stream_cache_button),
                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.brandText,
                                )
                            }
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
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = stringResource(R.string.downloads_queue_header_prefix),
                                    style = AmTheme.typography.title3,
                                    color = colors.labelPrimary,
                                )
                                MochiCounterText(
                                    value = downloads.size.toLong(),
                                    color = colors.labelPrimary,
                                    style = AmTheme.typography.title3,
                                )
                                Text(
                                    text = ")",
                                    style = AmTheme.typography.title3,
                                    color = colors.labelPrimary,
                                )
                            }
                            if (downloads.isNotEmpty()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.downloads_status_offline),
                                        style = AmTheme.typography.caption1,
                                        color = colors.labelSecondary,
                                    )
                                    MochiCounterText(
                                        value = completedCount.toLong(),
                                        color = colors.brandText,
                                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                    )
                                    Text(
                                        text = stringResource(R.string.downloads_queue_total_tracks, downloads.size),
                                        style = AmTheme.typography.caption1.tabularNumbers,
                                        color = colors.labelSecondary,
                                    )
                                }
                            }
                        }
                        if (downloads.isNotEmpty() && activeServerId != null) {
                            WeiloMochiButton(
                                onClick = { pendingClearAllServerId = activeServerId.value },
                                enabled = !isClearingAllDownloads,
                                style = MochiButtonStyle.Text,
                                destructive = true,
                                minHeight = 48.dp,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                yieldToScroll = true,
                                modifier = Modifier.testTag("downloads_clear_all_button"),
                            ) {
                                Text(
                                    text = stringResource(R.string.downloads_clear_all_action),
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
                            text = stringResource(R.string.downloads_empty_hint),
                            style = AmTheme.typography.subhead,
                            color = colors.labelSecondary,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                } else {
                    mochiListSection(
                        key = "downloads_records",
                        colors = downloadsListColors,
                    ) {
                        rows(
                            items = downloads,
                            key = { "${it.record.serverId.value}_${it.record.songId}" },
                            contentType = { "download_record_row" },
                        ) { item ->
                            DownloadRecordRow(
                                item = item,
                                rowBackground = downloadsListColors.container,
                                onPauseDownload = onPauseDownload,
                                onResumeDownload = onResumeDownload,
                                onRetryDownload = onRetryDownload,
                                onDeleteDownload = onDeleteDownload,
                                onCompletedTapTitle = { title ->
                                    toastController.showInfo(
                                        context.getString(R.string.downloads_track_saved_toast),
                                        title,
                                    )
                                },
                            )
                        }
                    }
                }
            }
            }

            val titleZoomRegistry = LocalLibraryTitleZoomRegistry.current
            val downloadsHeaderTitle = stringResource(R.string.downloads_title)
            SettingsSubPageFloatingHeader(
                title = downloadsHeaderTitle,
                onBack = onBack,
                backTestTag = "downloads_back",
                topBarBackdrop = topBarBackdrop,
                showBackButton = !isEmbeddedTab,
                showInlineTitle = !isEmbeddedTab,
                enableProgressiveBlur = topBarBackdropEnabled,
                scrimAlphaProvider = if (isEmbeddedTab) {
                    { topBarScrimAlphaState.value }
                } else {
                    { 1f }
                },
                canSampleBackdrop = { topBarBackdropEnabled && !isNavTransitioning },
                inlineTitleModifier = if (!isEmbeddedTab) {
                    Modifier.libraryTitleZoomTargetTitle(
                        label = downloadsHeaderTitle,
                        textStyle = AmTheme.typography.navInlineTitle,
                        textColor = colors.labelPrimary,
                        isInline = true,
                        explicitKey = LibraryTitleZoomKey.Downloads,
                    )
                } else {
                    Modifier
                },
                titleAlphaProvider = {
                    if (!isEmbeddedTab && titleZoomRegistry?.shouldHideTargetTitle(LibraryTitleZoomKey.Downloads, isInline = true) == true) {
                        0f
                    } else {
                        (1f - collapseState.largeTitleAlpha()).coerceIn(0f, 1f)
                    }
                },
            )
        }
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

internal fun resolveDownloadRowPresentation(
    record: OfflineDownloadRecord,
    context: Context? = null,
): DownloadRowPresentation {
    val errorText = record.errorMessage?.trim()?.takeIf { it.isNotEmpty() }
    val deleteLabel = context?.getString(R.string.downloads_action_delete) ?: "Delete"
    return when (record.status) {
        DownloadStatus.QUEUED -> DownloadRowPresentation(
            statusText = context?.getString(R.string.downloads_state_queued) ?: "Queued",
            statusTone = DownloadStatusTone.NEUTRAL,
            primaryAction = DownloadPrimaryAction.PAUSE,
            deleteLabel = deleteLabel,
            showProgressBar = false,
        )
        DownloadStatus.DOWNLOADING -> DownloadRowPresentation(
            statusText = context?.getString(R.string.downloads_state_downloading) ?: "Downloading",
            statusTone = DownloadStatusTone.NEUTRAL,
            primaryAction = DownloadPrimaryAction.PAUSE,
            deleteLabel = deleteLabel,
            showProgressBar = record.totalBytes > 0L,
        )
        DownloadStatus.PUBLISHING -> DownloadRowPresentation(
            statusText = context?.getString(R.string.downloads_state_saving) ?: "Saving",
            statusTone = DownloadStatusTone.NEUTRAL,
            primaryAction = DownloadPrimaryAction.NONE,
            deleteLabel = deleteLabel,
            showProgressBar = false,
        )
        DownloadStatus.PAUSED -> DownloadRowPresentation(
            statusText = context?.getString(R.string.downloads_state_paused) ?: "Paused",
            statusTone = DownloadStatusTone.NEUTRAL,
            primaryAction = DownloadPrimaryAction.RESUME,
            deleteLabel = deleteLabel,
            showProgressBar = false,
        )
        DownloadStatus.COMPLETED -> DownloadRowPresentation(
            statusText = context?.getString(R.string.downloads_status_offline) ?: "Offline",
            statusTone = DownloadStatusTone.COMPLETED,
            primaryAction = DownloadPrimaryAction.NONE,
            deleteLabel = deleteLabel,
            showProgressBar = false,
        )
        DownloadStatus.DELETING -> DownloadRowPresentation(
            statusText = errorText ?: context?.getString(R.string.downloads_state_deleting) ?: "Deleting",
            statusTone = if (errorText != null) DownloadStatusTone.DESTRUCTIVE else DownloadStatusTone.NEUTRAL,
            primaryAction = DownloadPrimaryAction.NONE,
            deleteLabel = if (errorText != null) {
                context?.getString(R.string.downloads_action_retry_delete) ?: "Retry Delete"
            } else {
                deleteLabel
            },
            showProgressBar = false,
        )
        DownloadStatus.FAILED -> DownloadRowPresentation(
            statusText = errorText ?: context?.getString(R.string.downloads_state_failed) ?: "Download failed",
            statusTone = DownloadStatusTone.NEUTRAL,
            primaryAction = DownloadPrimaryAction.RETRY_DOWNLOAD,
            deleteLabel = deleteLabel,
            showProgressBar = false,
        )
    }
}

private data class DownloadButtonSpec(
    val state: MochiDownloadState,
    val label: String,
    val doneLabel: String,
    val enabled: Boolean,
    val contentDescription: String,
    val primaryAction: DownloadPrimaryAction,
)

private fun resolveDownloadButtonSpec(
    record: OfflineDownloadRecord,
    context: Context,
): DownloadButtonSpec? {
    val doneLabel = context.getString(R.string.downloads_status_offline)
    return when (record.status) {
        DownloadStatus.QUEUED -> DownloadButtonSpec(
            state = MochiDownloadState.Waiting,
            label = context.getString(R.string.downloads_action_pause),
            doneLabel = doneLabel,
            enabled = true,
            contentDescription = context.getString(R.string.downloads_cd_pause_queued),
            primaryAction = DownloadPrimaryAction.PAUSE,
        )
        DownloadStatus.DOWNLOADING -> {
            val state = if (record.totalBytes > 0L) {
                val progress = (record.bytesDownloaded.toFloat() / record.totalBytes.toFloat()).coerceIn(0f, 1f)
                MochiDownloadState.Loading(progress)
            } else {
                MochiDownloadState.Waiting
            }
            DownloadButtonSpec(
                state = state,
                label = context.getString(R.string.downloads_action_pause),
                doneLabel = doneLabel,
                enabled = true,
                contentDescription = context.getString(R.string.downloads_cd_pause),
                primaryAction = DownloadPrimaryAction.PAUSE,
            )
        }
        DownloadStatus.PUBLISHING -> DownloadButtonSpec(
            state = MochiDownloadState.Waiting,
            label = context.getString(R.string.downloads_action_save),
            doneLabel = doneLabel,
            enabled = false,
            contentDescription = context.getString(R.string.downloads_cd_saving),
            primaryAction = DownloadPrimaryAction.NONE,
        )
        DownloadStatus.PAUSED -> DownloadButtonSpec(
            state = MochiDownloadState.Idle,
            label = context.getString(R.string.downloads_action_resume),
            doneLabel = doneLabel,
            enabled = true,
            contentDescription = context.getString(R.string.downloads_cd_resume),
            primaryAction = DownloadPrimaryAction.RESUME,
        )
        DownloadStatus.FAILED -> DownloadButtonSpec(
            state = MochiDownloadState.Idle,
            label = context.getString(R.string.downloads_action_retry),
            doneLabel = doneLabel,
            enabled = true,
            contentDescription = context.getString(R.string.downloads_cd_retry),
            primaryAction = DownloadPrimaryAction.RETRY_DOWNLOAD,
        )
        DownloadStatus.COMPLETED -> DownloadButtonSpec(
            state = MochiDownloadState.Done,
            label = context.getString(R.string.downloads_action_download),
            doneLabel = doneLabel,
            enabled = true,
            contentDescription = context.getString(R.string.downloads_cd_saved_offline),
            primaryAction = DownloadPrimaryAction.NONE,
        )
        DownloadStatus.DELETING -> null
    }
}

@Composable
private fun DownloadRecordRow(
    item: DownloadItemUi,
    rowBackground: Color,
    onPauseDownload: (ServerId, String) -> Unit,
    onResumeDownload: (ServerId, String) -> Unit,
    onRetryDownload: (ServerId, String) -> Unit,
    onDeleteDownload: (ServerId, String) -> Unit,
    onCompletedTapTitle: (String) -> Unit,
) {
    val context = LocalContext.current
    val record = item.record
    val colors = AmTheme.colors
    val presentation = resolveDownloadRowPresentation(record, context)
    val buttonSpec = resolveDownloadButtonSpec(record, context)
    val statusColor = when (presentation.statusTone) {
        DownloadStatusTone.COMPLETED -> colors.brandText
        DownloadStatusTone.DESTRUCTIVE -> colors.destructive
        DownloadStatusTone.NEUTRAL -> colors.labelSecondary
    }
    val showInlineRetryDelete = record.status == DownloadStatus.DELETING &&
        !record.errorMessage.isNullOrBlank()
    val onDelete = remember(record.serverId, record.songId, onDeleteDownload) {
        { onDeleteDownload(record.serverId, record.songId) }
    }
    val swipeActions = remember(presentation.deleteLabel, record.status, colors.destructive, onDelete) {
        listOf(
            MochiSwipeAction(
                label = presentation.deleteLabel,
                color = colors.destructive,
                contentColor = Color.White,
                removesRow = record.status != DownloadStatus.DELETING,
                icon = { tint ->
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.Trash,
                        tint = tint,
                        size = 18.dp,
                    )
                },
                onClick = onDelete,
            ),
        )
    }

    MochiSwipeRow(
        actions = swipeActions,
        leadingActions = emptyList(),
        fullSwipe = record.status != DownloadStatus.DELETING,
        fullSwipeFraction = 0.6f,
        dividerInset = 16.dp,
        background = rowBackground,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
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
                if (buttonSpec != null) {
                    val onButtonClick = remember(
                        buttonSpec.primaryAction,
                        record.status,
                        record.serverId,
                        record.songId,
                        item.title,
                        onPauseDownload,
                        onResumeDownload,
                        onRetryDownload,
                        onCompletedTapTitle,
                    ) {
                        {
                            when (buttonSpec.primaryAction) {
                                DownloadPrimaryAction.PAUSE -> onPauseDownload(record.serverId, record.songId)
                                DownloadPrimaryAction.RESUME -> onResumeDownload(record.serverId, record.songId)
                                DownloadPrimaryAction.RETRY_DOWNLOAD -> onRetryDownload(record.serverId, record.songId)
                                DownloadPrimaryAction.NONE -> {
                                    if (record.status == DownloadStatus.COMPLETED) {
                                        onCompletedTapTitle(item.title)
                                    }
                                }
                            }
                        }
                    }
                    WeiloMochiDownloadButton(
                        state = buttonSpec.state,
                        label = buttonSpec.label,
                        doneLabel = buttonSpec.doneLabel,
                        enabled = buttonSpec.enabled,
                        contentDescription = buttonSpec.contentDescription,
                        onClick = onButtonClick,
                    )
                } else if (showInlineRetryDelete) {
                    ActionLink(presentation.deleteLabel, colors.destructive, onDelete, destructive = true)
                }
            }
            if (presentation.showProgressBar) {
                val progress = (record.bytesDownloaded.toFloat() / record.totalBytes.toFloat()).coerceIn(0f, 1f)
                WeiloMochiProgressBar(
                    progress = progress,
                    color = colors.brandPrimary,
                    trackColor = colors.surfaceElevated,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun ActionLink(
    label: String,
    color: Color,
    onClick: () -> Unit,
    destructive: Boolean = false,
) {
    WeiloMochiButton(
        onClick = onClick,
        style = MochiButtonStyle.Text,
        destructive = destructive,
        minHeight = 32.dp,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        yieldToScroll = true,
    ) {
        Text(
            text = label,
            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
            color = color,
        )
    }
}

@Composable
private fun DownloadPill(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    WeiloMochiChip(
        label = label,
        selected = selected,
        onClick = onClick,
        modifier = Modifier.testTag(testTag),
    )
}

private fun bytesToTenthsOfMb(bytes: Long): Long =
    ((bytes.coerceAtLeast(0L) * 10.0) / (1024.0 * 1024.0)).roundToLong()

private fun formatTenthsOfMegabytes(tenths: Long): String =
    String.format(Locale.US, "%.1f MB", tenths.coerceAtLeast(0L) / 10.0)

private fun formatMegabytes(bytes: Long): String {
    val mb = bytes.coerceAtLeast(0L) / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}
