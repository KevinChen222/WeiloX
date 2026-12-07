package com.amplayer.navidrome.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import ui.feice.mochi.basic.MochiButtonStyle
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledMochiSpring
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.OtherCacheCategory
import com.amplayer.navidrome.core.model.OtherCacheUsageBreakdown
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
    val status = formatCacheQuotaStatusText(
        usedBytes = usedBytes,
        isClearing = isClearing,
        lastFreedBytes = lastFreedBytes,
        usageSummarySuffix = usageSummarySuffix,
    )
    Column(Modifier.fillMaxWidth().testTag(blockTestTag).padding(vertical = 4.dp)) {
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = status,
                modifier = Modifier
                    .weight(1f)
                    .testTag("${blockTestTag}_status")
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = AmTheme.typography.caption1.tabularNumbers,
                color = colors.labelSecondary,
            )
            WeiloMochiButton(
                enabled = usedBytes > 0L && !isClearing,
                style = MochiButtonStyle.Text,
                minHeight = 36.dp,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                yieldToScroll = true,
                modifier = Modifier.testTag(clearTestTag),
                onClick = {
                    if (!isClearing) {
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

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(AmShapes.SearchField)
                .testTag("setting_other_cache_breakdown_toggle")
                .semantics { stateDescription = if (expanded) "已展开" else "已折叠" }
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "查看占用明细",
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                color = colors.brandText,
            )
            val chevronRotation by animateFloatAsState(
                targetValue = if (expanded) 180f else 0f,
                animationSpec = rememberScaledMochiSpring(AmMotion.Settle),
                label = "other_cache_breakdown_chevron",
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = if (expanded) "收起" else "展开",
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                )
                Image(
                    painter = rememberVectorPainter(WeiloMochiIcons.chevronDown()),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelSecondary),
                    modifier = Modifier
                        .size(12.dp)
                        .graphicsLayer { rotationZ = chevronRotation },
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 4.dp)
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
        Text(
            text = cacheUsageLabel(bytes),
            style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.Medium),
            color = colors.labelSecondary,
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

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("setting_cache_refresh_policy")
            .padding(vertical = 4.dp),
    ) {
        SettingsLiquidOptionMenuRow(
            title = "刷新策略",
            options = CacheRefreshPreset.entries,
            current = selectedPreset,
            label = { it.displayName },
            onSelect = onSelectPreset,
            triggerTestTag = "setting_cache_refresh_policy_trigger",
            optionTestTag = { "setting_cache_refresh_preset_${it.name.lowercase(Locale.US)}" },
            anchorId = "setting_cache_refresh_policy",
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(AmShapes.SearchField)
                .testTag("setting_cache_refresh_table_toggle")
                .semantics { stateDescription = if (expanded) "已展开" else "已折叠" }
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "查看各类数据最长刷新周期",
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                color = colors.brandText,
            )
            val chevronRotation by animateFloatAsState(
                targetValue = if (expanded) 180f else 0f,
                animationSpec = rememberScaledMochiSpring(AmMotion.Settle),
                label = "other_cache_breakdown_chevron",
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = if (expanded) "收起" else "展开",
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                )
                Image(
                    painter = rememberVectorPainter(WeiloMochiIcons.chevronDown()),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelSecondary),
                    modifier = Modifier
                        .size(12.dp)
                        .graphicsLayer { rotationZ = chevronRotation },
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 4.dp)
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
                        Text(
                            text = kind.formattedTtl(selectedPreset),
                            style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.brandText,
                        )
                    }
                    if (index < kinds.lastIndex) {
                        AmHairlineDivider()
                    }
                }
            }
        }
    }
}
