package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListDisclosure
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiLinearGauge
import ui.feice.mochi.effect.content.MochiCounterText
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.OtherCacheCategory
import com.amplayer.navidrome.core.model.OtherCacheUsageBreakdown
import com.amplayer.navidrome.core.model.formatCacheTtlDuration
import java.util.Locale

internal val audioCachePresets = listOf(256, 512, 1024, 2048)
internal val otherCachePresets = listOf(128, 256, 512, 1024, 2048)
internal val imageCachePresets = otherCachePresets

internal fun quotaLabel(mb: Int): String = when {
    mb == 0 -> "关闭"
    mb % 1024 == 0 -> "${mb / 1024} GB"
    else -> "$mb MB"
}

internal fun cacheUsageLabel(bytes: Long): String = when {
    bytes <= 0L -> "0 B"
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

internal fun formatCacheQuotaStatusText(
    usedBytes: Long,
    isClearing: Boolean,
    lastFreedBytes: Long?,
    usageSummarySuffix: String? = null,
): String = when {
    isClearing -> "清理中…"
    lastFreedBytes != null && lastFreedBytes > 0L ->
        if (usedBytes > 0L) {
            "已释放 ${cacheUsageLabel(lastFreedBytes)} · 剩余 ${cacheUsageLabel(usedBytes)}"
        } else {
            "已释放 ${cacheUsageLabel(lastFreedBytes)}"
        }
    lastFreedBytes != null -> "已清理 · 已用 ${cacheUsageLabel(usedBytes)}"
    !usageSummarySuffix.isNullOrBlank() -> "已用 ${cacheUsageLabel(usedBytes)} · $usageSummarySuffix"
    else -> "已用 ${cacheUsageLabel(usedBytes)}"
}

internal fun formatProtectedStorageNote(offlineDownloadsBytes: Long): String =
    "已同步的曲库索引、永久离线下载（已用 ${cacheUsageLabel(offlineDownloadsBytes)}）、本地曲库、设备歌单与歌词手调偏移不受清理影响"

@Composable
internal fun SettingsCacheQuotaBlock(
    title: String,
    usedBytes: Long,
    selectedQuotaMb: Int,
    presets: List<Int>,
    blockTestTag: String,
    clearTestTag: String,
    onSelectQuotaMb: (Int) -> Unit,
    onClear: () -> Unit,
    isClearing: Boolean = false,
    lastFreedBytes: Long? = null,
    usageSummarySuffix: String? = null,
    extraContent: (@Composable () -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    var clearRequested by remember { mutableStateOf(false) }
    LaunchedEffect(isClearing, lastFreedBytes, clearRequested) {
        if (clearRequested && !isClearing && lastFreedBytes != null) {
            clearRequested = false
            val cacheLabel = title.removeSuffix("上限")
            if (lastFreedBytes > 0L) {
                toastController.showSuccess(
                    title = "已清理$cacheLabel",
                    subtitle = "释放 ${cacheUsageLabel(lastFreedBytes)}",
                )
            } else {
                toastController.showInfo("已清理$cacheLabel")
            }
        }
    }
    val status = formatCacheQuotaStatusText(
        usedBytes = usedBytes,
        isClearing = isClearing,
        lastFreedBytes = lastFreedBytes,
        usageSummarySuffix = usageSummarySuffix,
    )
    Column(Modifier.fillMaxWidth().testTag(blockTestTag).padding(horizontal = 16.dp, vertical = 4.dp)) {
        SettingsLiquidOptionMenuRow(
            title = title,
            options = includingCurrent(presets, selectedQuotaMb),
            current = selectedQuotaMb,
            label = ::quotaLabel,
            onSelect = onSelectQuotaMb,
            triggerTestTag = "${blockTestTag}_trigger",
            optionTestTag = { "${blockTestTag}_$it" },
            anchorId = blockTestTag,
            enabled = !isClearing,
        )
        val statusStyle = AmTheme.typography.caption1.tabularNumbers
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
                    .testTag("${blockTestTag}_status")
                    .semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = status
                    },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                when {
                    isClearing -> {
                        Text(
                            text = "清理中…",
                            style = statusStyle,
                            color = colors.labelSecondary,
                        )
                    }
                    lastFreedBytes != null && lastFreedBytes > 0L -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "已释放 ",
                                style = statusStyle,
                                color = colors.labelSecondary,
                            )
                            MochiCounterText(
                                value = lastFreedBytes,
                                color = colors.labelSecondary,
                                style = statusStyle,
                                format = ::cacheUsageLabel,
                            )
                            if (usedBytes > 0L) {
                                Text(
                                    text = " · 剩余 ",
                                    style = statusStyle,
                                    color = colors.labelSecondary,
                                )
                                MochiCounterText(
                                    value = usedBytes,
                                    color = colors.labelSecondary,
                                    style = statusStyle,
                                    format = ::cacheUsageLabel,
                                )
                            }
                        }
                    }
                    lastFreedBytes != null -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "已清理 · 已用 ",
                                style = statusStyle,
                                color = colors.labelSecondary,
                            )
                            MochiCounterText(
                                value = usedBytes,
                                color = colors.labelSecondary,
                                style = statusStyle,
                                format = ::cacheUsageLabel,
                            )
                        }
                    }
                    else -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "已用 ",
                                style = statusStyle,
                                color = colors.labelSecondary,
                            )
                            MochiCounterText(
                                value = usedBytes,
                                color = colors.labelSecondary,
                                style = statusStyle,
                                format = ::cacheUsageLabel,
                            )
                        }
                        if (!usageSummarySuffix.isNullOrBlank()) {
                            Text(
                                text = usageSummarySuffix,
                                style = statusStyle,
                                color = colors.labelSecondary,
                            )
                        }
                    }
                }
            }
            WeiloMochiButton(
                enabled = usedBytes > 0L && !isClearing,
                style = MochiButtonStyle.Text,
                minHeight = 36.dp,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                yieldToScroll = true,
                modifier = Modifier.testTag(clearTestTag),
                onClick = {
                    if (!isClearing) {
                        clearRequested = true
                        onClear()
                    }
                },
            ) {
                Text(
                    text = "清理",
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                    color = if (usedBytes > 0L && !isClearing) colors.brandText else colors.labelTertiary,
                )
            }
        }
        if (selectedQuotaMb > 0) {
            val limitMb = selectedQuotaMb.toFloat()
            val usedMb = (usedBytes.coerceAtLeast(0L) / (1024.0 * 1024.0))
                .toFloat()
                .coerceIn(0f, limitMb)
            val gaugeColor = if (usedMb >= limitMb * 0.9f) colors.destructive else colors.brandPrimary
            MochiLinearGauge(
                value = usedMb,
                range = 0f..limitMb,
                minLabel = "0",
                maxLabel = quotaLabel(selectedQuotaMb),
                color = gaugeColor,
                trackColor = gaugeColor.copy(alpha = 0.18f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 4.dp)
                    .testTag("${blockTestTag}_gauge"),
            )
        }
        if (extraContent != null) {
            extraContent()
        }
    }
}

@Composable
internal fun OtherCacheBreakdownExpandable(
    breakdown: OtherCacheUsageBreakdown,
    offlineDownloadsBytes: Long,
) {
    val colors = AmTheme.colors
    var expanded by rememberSaveable { mutableStateOf(false) }

    WeiloMochiListDisclosure(
        title = "查看占用明细",
        expanded = expanded,
        onExpandedChange = { expanded = it },
        trailingLabel = if (expanded) "收起" else "展开",
        modifier = Modifier
            .testTag("setting_other_cache_breakdown_toggle")
            .semantics { stateDescription = if (expanded) "已展开" else "已折叠" },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .clip(AmShapes.SearchField)
                .background(colors.surfaceElevated, AmShapes.SearchField)
                .testTag("setting_other_cache_breakdown_panel")
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OtherCacheBreakdownRow(
                label = OtherCacheCategory.ARTWORK.displayName,
                bytes = breakdown.remoteArtworkBytes,
            )
            OtherCacheBreakdownRow(
                label = "刷新校验记录",
                bytes = breakdown.metadataBytes,
            )
            OtherCacheBreakdownRow(
                label = OtherCacheCategory.LYRICS.displayName,
                bytes = breakdown.lyricsBytes,
            )
            OtherCacheBreakdownRow(
                label = OtherCacheCategory.PROBE.displayName,
                bytes = breakdown.probeBytes,
            )
            AmHairlineDivider()
            Text(
                text = formatProtectedStorageNote(offlineDownloadsBytes),
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Normal),
                color = colors.labelSecondary,
                modifier = Modifier.testTag("setting_other_cache_protected_note"),
            )
        }
    }
}

@Composable
private fun OtherCacheBreakdownRow(
    label: String,
    bytes: Long,
) {
    val colors = AmTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = AmTheme.typography.caption1,
            color = colors.labelPrimary,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        MochiCounterText(
            value = bytes,
            color = colors.labelSecondary,
            style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.Medium),
            format = ::cacheUsageLabel,
        )
    }
}

@Composable
internal fun SettingsCacheRefreshPolicyBlock(
    selectedPreset: CacheRefreshPreset,
    onSelectPreset: (CacheRefreshPreset) -> Unit,
) {
    val colors = AmTheme.colors
    var expanded by rememberSaveable { mutableStateOf(false) }

    SettingsLiquidOptionMenuRow(
        title = "刷新策略",
        options = CacheRefreshPreset.entries,
        current = selectedPreset,
        label = { it.displayName },
        onSelect = onSelectPreset,
        rowTestTag = "setting_cache_refresh_policy",
        triggerTestTag = "setting_cache_refresh_policy_trigger",
        optionTestTag = { "setting_cache_refresh_preset_${it.name.lowercase(Locale.US)}" },
        anchorId = "setting_cache_refresh_policy",
        modifier = Modifier.padding(horizontal = 16.dp),
    )

    WeiloMochiListDisclosure(
        title = "查看各类数据最长刷新周期",
        expanded = expanded,
        onExpandedChange = { expanded = it },
        trailingLabel = if (expanded) "收起" else "展开",
        modifier = Modifier
            .testTag("setting_cache_refresh_table_toggle")
            .semantics { stateDescription = if (expanded) "已展开" else "已折叠" },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .clip(AmShapes.SearchField)
                .background(colors.surfaceElevated, AmShapes.SearchField)
                .testTag("setting_cache_refresh_table_panel")
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val kinds = CacheResourceKind.settingsVisibleKinds
            kinds.forEachIndexed { index, kind ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("setting_cache_ttl_${kind.name.lowercase(Locale.US)}"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = kind.displayName,
                            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                            color = colors.labelPrimary,
                        )
                        Text(
                            text = kind.triggerDescription,
                            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Normal),
                            color = colors.labelSecondary,
                        )
                    }
                    MochiCounterText(
                        value = kind.ttlMs(selectedPreset),
                        color = colors.brandText,
                        style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                        format = ::formatCacheTtlDuration,
                    )
                }
                if (index < kinds.lastIndex) {
                    AmHairlineDivider()
                }
            }
        }
    }
}
