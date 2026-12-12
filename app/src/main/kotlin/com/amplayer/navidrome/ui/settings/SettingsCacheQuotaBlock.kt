package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import android.content.Context
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListDisclosure
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.OtherCacheCategory
import com.amplayer.navidrome.core.model.OtherCacheUsageBreakdown
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.common.formatLocalizedCacheTtlDuration
import com.amplayer.navidrome.ui.common.labelRes
import com.amplayer.navidrome.ui.common.triggerDescriptionRes
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiLinearGauge
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.MochiCounterText
import ui.feice.mochi.effect.glow.mochiPressGlow
import ui.feice.mochi.effect.glow.rememberMochiGlowState
import ui.feice.mochi.shape.MochiCapsule

internal val audioCachePresets = listOf(256, 512, 1024, 2048)
internal val otherCachePresets = listOf(128, 256, 512, 1024, 2048)
internal val imageCachePresets = otherCachePresets

internal const val CLEAR_ACTION_CURRENT_SOURCE = "clear_current_source"
internal const val CLEAR_ACTION_ALL_SOURCES = "clear_all_sources"

@Immutable
data class SourceCacheUsageItem(
    val serverId: ServerId,
    val displayName: String,
    val isActive: Boolean,
    val isPlugin: Boolean,
    val bytes: Long,
)

@Immutable
data class PerSourceStorageUiState(
    val streamUsageBySource: ImmutableList<SourceCacheUsageItem> = persistentListOf(),
    val otherUsageBySource: ImmutableList<SourceCacheUsageItem> = persistentListOf(),
    val totalStreamCacheBytes: Long = 0L,
    val totalPluginSnapshotBytes: Long = 0L,
    val activeSourceId: ServerId? = null,
    val activeSourceName: String? = null,
    val totalConfiguredSourceCount: Int = 0,
    val isClearingStreamForSource: Boolean = false,
    val isClearingOtherForSource: Boolean = false,
    val lastScopedStreamFreedBytes: Long? = null,
    val lastScopedStreamSourceName: String? = null,
    val lastScopedOtherFreedBytes: Long? = null,
    val lastScopedOtherSourceName: String? = null,
    val generation: Long = 0L,
) {
    fun activeStreamBytes(): Long =
        streamUsageBySource.firstOrNull { it.serverId == activeSourceId }?.bytes ?: 0L

    fun activeOtherBytes(): Long =
        otherUsageBySource.firstOrNull { it.serverId == activeSourceId }?.bytes ?: 0L
}

internal fun shouldShowScopedClearMenu(
    activeSourceName: String?,
    activeSourceUsedBytes: Long,
    totalSourceCount: Int,
    sourcesWithCacheCount: Int,
): Boolean = !activeSourceName.isNullOrBlank() &&
    (totalSourceCount > 1 || sourcesWithCacheCount > 1 || activeSourceUsedBytes > 0L)

internal fun buildScopedCacheClearMenuActions(
    clearCurrentLabel: String,
    clearCurrentSubtitle: String,
    clearAllLabel: String,
    clearAllSubtitle: String,
    clearTestTag: String,
    trashIcon: ImageVector? = null,
): ImmutableList<AmContextMenuAction> = persistentListOf(
    AmContextMenuAction(
        id = CLEAR_ACTION_CURRENT_SOURCE,
        label = clearCurrentLabel,
        subtitle = clearCurrentSubtitle,
        icon = trashIcon,
        groupId = 0,
        testTag = "${clearTestTag}_current_source",
    ),
    AmContextMenuAction(
        id = CLEAR_ACTION_ALL_SOURCES,
        label = clearAllLabel,
        subtitle = clearAllSubtitle,
        icon = trashIcon,
        isDestructive = true,
        groupId = 1,
        testTag = "${clearTestTag}_all_sources",
    ),
)

internal fun quotaLabel(mb: Int, offLabel: String = "Off"): String = when {
    mb == 0 -> offLabel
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
    context: Context? = null,
): String = when {
    isClearing -> context?.getString(R.string.settings_cache_status_clearing) ?: "Clearing…"
    lastFreedBytes != null && lastFreedBytes > 0L ->
        if (usedBytes > 0L) {
            context?.getString(
                R.string.settings_cache_status_freed_remaining,
                cacheUsageLabel(lastFreedBytes),
                cacheUsageLabel(usedBytes),
            ) ?: "Freed ${cacheUsageLabel(lastFreedBytes)} · Remaining ${cacheUsageLabel(usedBytes)}"
        } else {
            context?.getString(R.string.settings_cache_status_freed, cacheUsageLabel(lastFreedBytes))
                ?: "Freed ${cacheUsageLabel(lastFreedBytes)}"
        }
    lastFreedBytes != null ->
        context?.getString(R.string.settings_cache_status_cleared_used, cacheUsageLabel(usedBytes))
            ?: "Cleared · Used ${cacheUsageLabel(usedBytes)}"
    !usageSummarySuffix.isNullOrBlank() ->
        context?.getString(
            R.string.settings_cache_status_used_with_suffix,
            cacheUsageLabel(usedBytes),
            usageSummarySuffix,
        ) ?: "Used ${cacheUsageLabel(usedBytes)} · $usageSummarySuffix"
    else ->
        context?.getString(R.string.settings_cache_status_used, cacheUsageLabel(usedBytes))
            ?: "Used ${cacheUsageLabel(usedBytes)}"
}

internal fun formatProtectedStorageNote(
    offlineDownloadsBytes: Long,
    context: Context? = null,
): String = context?.getString(
    R.string.settings_cache_protected_note,
    cacheUsageLabel(offlineDownloadsBytes),
) ?: "Synced library index, permanent offline downloads (used ${cacheUsageLabel(offlineDownloadsBytes)}), local library, device playlists, and manual lyric offsets are unaffected by cache cleanup."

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
    lastFreedScopeLabel: String? = null,
    usageSummarySuffix: String? = null,
    activeSourceName: String? = null,
    activeSourceUsedBytes: Long = 0L,
    totalSourceCount: Int = 0,
    sourcesWithCacheCount: Int = 0,
    onClearCurrentSource: (() -> Unit)? = null,
    extraContent: (@Composable () -> Unit)? = null,
    cacheDisplayName: String = title,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    val contextMenu = LocalAmContextMenuState.current
    val backdrop = LocalLiquidBackdrop.current
    val view = LocalView.current
    val reduceMotion = mochiReduceMotion()
    var clearRequested by remember { mutableStateOf(false) }
    val quotaOffLabel = stringResource(R.string.settings_cache_quota_off)

    LaunchedEffect(isClearing, lastFreedBytes, lastFreedScopeLabel, clearRequested, cacheDisplayName) {
        if (clearRequested && !isClearing && lastFreedBytes != null) {
            clearRequested = false
            val toastTitle = if (!lastFreedScopeLabel.isNullOrBlank()) {
                context.getString(R.string.settings_cache_cleared_scoped_toast, cacheDisplayName, lastFreedScopeLabel)
            } else {
                context.getString(R.string.settings_cache_cleared_toast, cacheDisplayName)
            }
            if (lastFreedBytes > 0L) {
                toastController.showSuccess(
                    title = toastTitle,
                    subtitle = context.getString(R.string.settings_cache_freed_subtitle, cacheUsageLabel(lastFreedBytes)),
                )
            } else {
                toastController.showInfo(toastTitle)
            }
        }
    }

    val status = formatCacheQuotaStatusText(
        usedBytes = usedBytes,
        isClearing = isClearing,
        lastFreedBytes = lastFreedBytes,
        usageSummarySuffix = usageSummarySuffix,
        context = context,
    )
    val scopedClearEligible = shouldShowScopedClearMenu(
        activeSourceName = activeSourceName,
        activeSourceUsedBytes = activeSourceUsedBytes,
        totalSourceCount = totalSourceCount,
        sourcesWithCacheCount = sourcesWithCacheCount,
    )
    val clearActionLabel = stringResource(R.string.settings_cache_clear_action)
    val clearActionCd = stringResource(R.string.settings_cache_clear_content_desc, title)

    Column(Modifier.fillMaxWidth().testTag(blockTestTag).padding(horizontal = 16.dp, vertical = 4.dp)) {
        SettingsLiquidOptionMenuRow(
            title = title,
            options = includingCurrent(presets, selectedQuotaMb),
            current = selectedQuotaMb,
            label = { quotaLabel(it, quotaOffLabel) },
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
                            text = stringResource(R.string.settings_cache_status_clearing),
                            style = statusStyle,
                            color = colors.labelSecondary,
                        )
                    }
                    lastFreedBytes != null && lastFreedBytes > 0L -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(R.string.settings_cache_prefix_freed),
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
                                    text = stringResource(R.string.settings_cache_prefix_remaining),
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
                                text = stringResource(R.string.settings_cache_prefix_cleared_used),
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
                                text = stringResource(R.string.settings_cache_prefix_used),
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

            val canClear = usedBytes > 0L && !isClearing
            if (scopedClearEligible && activeSourceName != null && onClearCurrentSource != null && contextMenu != null) {
                val trashIcon = WeiloMochiIcons.trash()
                val clearCurrentLabel = stringResource(R.string.storage_clear_menu_current_source, activeSourceName)
                val clearCurrentSubtitle = if (activeSourceUsedBytes > 0L) {
                    stringResource(R.string.storage_clear_menu_current_subtitle, cacheUsageLabel(activeSourceUsedBytes))
                } else {
                    stringResource(R.string.storage_clear_menu_current_empty_subtitle)
                }
                val clearAllLabel = stringResource(R.string.storage_clear_menu_all_sources)
                val clearAllSubtitle = stringResource(R.string.storage_clear_menu_all_subtitle, cacheUsageLabel(usedBytes))
                val clearMenuActions = remember(
                    clearCurrentLabel,
                    clearCurrentSubtitle,
                    clearAllLabel,
                    clearAllSubtitle,
                    clearTestTag,
                    trashIcon,
                ) {
                    buildScopedCacheClearMenuActions(
                        clearCurrentLabel = clearCurrentLabel,
                        clearCurrentSubtitle = clearCurrentSubtitle,
                        clearAllLabel = clearAllLabel,
                        clearAllSubtitle = clearAllSubtitle,
                        clearTestTag = clearTestTag,
                        trashIcon = trashIcon,
                    )
                }
                val glowState = rememberMochiGlowState()
                val anchorId = "${blockTestTag}_clear_menu"

                Box(
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .testTag(clearTestTag)
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = clearActionCd
                        }
                        .liquidMenuTrigger(
                            enabled = canClear,
                            isInScrollableContainer = true,
                            bloomShape = MochiCapsule,
                            bloomLiftScale = 1.06f,
                            anchorId = anchorId,
                            accessibilityActionLabel = clearActionCd,
                            onOpen = { bounds ->
                                val rootHeight = view.height.coerceAtLeast(1).toFloat()
                                val anchorYFraction = if (bounds.isEmpty || !bounds.center.y.isFinite()) {
                                    0.5f
                                } else {
                                    (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                                }
                                contextMenu.show(
                                    actions = clearMenuActions,
                                    anchorYFraction = anchorYFraction,
                                    anchorBoundsInRoot = bounds,
                                    anchorId = anchorId,
                                    backdrop = backdrop,
                                    preferredWidthDp = 276f,
                                    panelTestTag = "${clearTestTag}_menu_panel",
                                    onAction = { action ->
                                        if (!isClearing) {
                                            when (action.id) {
                                                CLEAR_ACTION_CURRENT_SOURCE -> {
                                                    clearRequested = true
                                                    onClearCurrentSource()
                                                }
                                                CLEAR_ACTION_ALL_SOURCES -> {
                                                    clearRequested = true
                                                    onClear()
                                                }
                                            }
                                        }
                                    },
                                )
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 32.dp)
                            .clip(MochiCapsule)
                            .background(
                                color = if (canClear) colors.brandPrimary.copy(alpha = 0.10f) else colors.surfaceElevated.copy(alpha = 0.55f),
                                shape = MochiCapsule,
                            )
                            .then(
                                if (canClear && !reduceMotion) {
                                    Modifier.mochiPressGlow(state = glowState, shape = MochiCapsule)
                                } else {
                                    Modifier
                                },
                            )
                            .border(
                                width = 0.5.dp,
                                color = if (canClear) colors.brandPrimary.copy(alpha = 0.22f) else colors.glassBorderHighlight,
                                shape = MochiCapsule,
                            )
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = clearActionLabel,
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                            color = if (canClear) colors.brandText else colors.labelTertiary,
                            maxLines = 1,
                        )
                    }
                }
            } else {
                WeiloMochiButton(
                    enabled = canClear,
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
                        text = clearActionLabel,
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                        color = if (canClear) colors.brandText else colors.labelTertiary,
                    )
                }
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
                maxLabel = quotaLabel(selectedQuotaMb, quotaOffLabel),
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
internal fun AudioCacheBreakdownExpandable(
    perSourceUsage: ImmutableList<SourceCacheUsageItem>,
) {
    val colors = AmTheme.colors
    var expanded by rememberSaveable { mutableStateOf(false) }
    val collapseLabel = stringResource(R.string.settings_disclosure_collapse)
    val expandLabel = stringResource(R.string.settings_disclosure_expand)
    val expandedDesc = stringResource(R.string.settings_disclosure_expanded)
    val collapsedDesc = stringResource(R.string.settings_disclosure_collapsed)

    WeiloMochiListDisclosure(
        title = stringResource(R.string.storage_audio_breakdown_toggle),
        expanded = expanded,
        onExpandedChange = { expanded = it },
        trailingLabel = if (expanded) collapseLabel else expandLabel,
        modifier = Modifier
            .testTag("setting_audio_cache_breakdown_toggle")
            .semantics { stateDescription = if (expanded) expandedDesc else collapsedDesc },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .clip(AmShapes.SearchField)
                .background(colors.surfaceElevated, AmShapes.SearchField)
                .testTag("setting_audio_cache_breakdown_panel")
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (perSourceUsage.isEmpty()) {
                Text(
                    text = stringResource(R.string.storage_audio_breakdown_empty),
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                )
            } else {
                perSourceUsage.forEach { item ->
                    PerSourceCacheUsageRow(item = item)
                }
            }
            AmHairlineDivider()
            Text(
                text = stringResource(R.string.storage_audio_shared_lru_note),
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Normal),
                color = colors.labelSecondary,
                modifier = Modifier.testTag("setting_audio_cache_shared_lru_note"),
            )
        }
    }
}

@Composable
internal fun OtherCacheBreakdownExpandable(
    breakdown: OtherCacheUsageBreakdown,
    offlineDownloadsBytes: Long,
    pluginSnapshotBytes: Long = 0L,
    perSourceUsage: ImmutableList<SourceCacheUsageItem> = persistentListOf(),
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    var expanded by rememberSaveable { mutableStateOf(false) }
    val collapseLabel = stringResource(R.string.settings_disclosure_collapse)
    val expandLabel = stringResource(R.string.settings_disclosure_expand)
    val expandedDesc = stringResource(R.string.settings_disclosure_expanded)
    val collapsedDesc = stringResource(R.string.settings_disclosure_collapsed)

    WeiloMochiListDisclosure(
        title = stringResource(R.string.settings_cache_other_breakdown_toggle),
        expanded = expanded,
        onExpandedChange = { expanded = it },
        trailingLabel = if (expanded) collapseLabel else expandLabel,
        modifier = Modifier
            .testTag("setting_other_cache_breakdown_toggle")
            .semantics { stateDescription = if (expanded) expandedDesc else collapsedDesc },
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
                label = stringResource(OtherCacheCategory.ARTWORK.labelRes()),
                bytes = breakdown.remoteArtworkBytes,
            )
            if (pluginSnapshotBytes > 0L || perSourceUsage.any { it.isPlugin }) {
                OtherCacheBreakdownRow(
                    label = stringResource(R.string.storage_other_plugin_snapshots_label),
                    bytes = pluginSnapshotBytes,
                )
            }
            OtherCacheBreakdownRow(
                label = stringResource(R.string.settings_cache_validation_records),
                bytes = breakdown.metadataBytes,
            )
            OtherCacheBreakdownRow(
                label = stringResource(OtherCacheCategory.LYRICS.labelRes()),
                bytes = breakdown.lyricsBytes,
            )
            OtherCacheBreakdownRow(
                label = stringResource(OtherCacheCategory.PROBE.labelRes()),
                bytes = breakdown.probeBytes,
            )
            if (perSourceUsage.isNotEmpty()) {
                AmHairlineDivider()
                Text(
                    text = stringResource(R.string.storage_per_source_section_title),
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.labelSecondary,
                )
                perSourceUsage.forEach { item ->
                    PerSourceCacheUsageRow(item = item)
                }
            }
            AmHairlineDivider()
            Text(
                text = formatProtectedStorageNote(offlineDownloadsBytes, context),
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Normal),
                color = colors.labelSecondary,
                modifier = Modifier.testTag("setting_other_cache_protected_note"),
            )
        }
    }
}

@Composable
private fun PerSourceCacheUsageRow(
    item: SourceCacheUsageItem,
) {
    val colors = AmTheme.colors
    val activeBadge = stringResource(R.string.storage_source_active_badge)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("setting_cache_source_${item.serverId.value}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = item.displayName,
                style = AmTheme.typography.caption1,
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (item.isActive) {
                Text(
                    text = activeBadge,
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.brandText,
                    maxLines = 1,
                )
            }
        }
        MochiCounterText(
            value = item.bytes,
            color = colors.labelSecondary,
            style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.Medium),
            format = ::cacheUsageLabel,
        )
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
    val context = LocalContext.current
    val colors = AmTheme.colors
    var expanded by rememberSaveable { mutableStateOf(false) }
    val collapseLabel = stringResource(R.string.settings_disclosure_collapse)
    val expandLabel = stringResource(R.string.settings_disclosure_expand)
    val expandedDesc = stringResource(R.string.settings_disclosure_expanded)
    val collapsedDesc = stringResource(R.string.settings_disclosure_collapsed)
    val ttlFormatter: (Long) -> String = remember(context) {
        { durationMs -> formatLocalizedCacheTtlDuration(context, durationMs) }
    }

    SettingsLiquidOptionMenuRow(
        title = stringResource(R.string.settings_cache_refresh_policy_title),
        options = CacheRefreshPreset.entries,
        current = selectedPreset,
        label = { context.getString(it.labelRes()) },
        onSelect = onSelectPreset,
        rowTestTag = "setting_cache_refresh_policy",
        triggerTestTag = "setting_cache_refresh_policy_trigger",
        optionTestTag = { "setting_cache_refresh_preset_${it.name.lowercase(Locale.US)}" },
        anchorId = "setting_cache_refresh_policy",
        modifier = Modifier.padding(horizontal = 16.dp),
    )

    WeiloMochiListDisclosure(
        title = stringResource(R.string.settings_cache_refresh_table_toggle),
        expanded = expanded,
        onExpandedChange = { expanded = it },
        trailingLabel = if (expanded) collapseLabel else expandLabel,
        modifier = Modifier
            .testTag("setting_cache_refresh_table_toggle")
            .semantics { stateDescription = if (expanded) expandedDesc else collapsedDesc },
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
            kinds.forEachIndexed { _, kind ->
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
                            text = stringResource(kind.labelRes()),
                            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                            color = colors.labelPrimary,
                        )
                        Text(
                            text = stringResource(kind.triggerDescriptionRes()),
                            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Normal),
                            color = colors.labelSecondary,
                        )
                    }
                    MochiCounterText(
                        value = kind.ttlMs(selectedPreset),
                        color = colors.brandText,
                        style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                        format = ttlFormatter,
                    )
                }
                AmHairlineDivider()
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("setting_cache_ttl_plugin_snapshots"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.storage_refresh_plugin_snapshot_title),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                        color = colors.labelPrimary,
                    )
                    Text(
                        text = stringResource(R.string.storage_refresh_plugin_snapshot_desc),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Normal),
                        color = colors.labelSecondary,
                    )
                }
                MochiCounterText(
                    value = CacheResourceKind.HOME_DYNAMIC_FEED.ttlMs(selectedPreset),
                    color = colors.brandText,
                    style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                    format = ttlFormatter,
                )
            }
        }
    }
}
