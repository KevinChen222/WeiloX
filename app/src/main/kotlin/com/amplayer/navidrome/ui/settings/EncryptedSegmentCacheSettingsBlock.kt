package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiLinearGauge
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.MochiCounterText

internal val encryptedSegmentCachePresets: List<Int> = listOf(0, 256, 512, 1024, 2048)

@Composable
internal fun EncryptedSegmentCacheSettingsBlock(
    usedBytes: Long,
    selectedQuotaMb: Int,
    isClearing: Boolean,
    lastFreedBytes: Long?,
    onSelectQuotaMb: (Int) -> Unit,
    onClear: () -> Unit,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    var clearRequested by remember { mutableStateOf(false) }

    val title = stringResource(R.string.settings_storage_encrypted_cache_limit)
    val displayName = stringResource(R.string.settings_storage_encrypted_cache_label)
    val quotaOffLabel = stringResource(R.string.settings_cache_quota_off)
    val clearActionLabel = stringResource(R.string.settings_cache_clear_action)
    val noteText = stringResource(R.string.settings_storage_encrypted_cache_note)

    LaunchedEffect(isClearing, lastFreedBytes, clearRequested, displayName) {
        if (clearRequested && !isClearing && lastFreedBytes != null) {
            clearRequested = false
            val toastTitle = context.getString(R.string.settings_cache_cleared_toast, displayName)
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
        context = context,
    )
    val statusStyle = AmTheme.typography.caption1.tabularNumbers
    val canClear = usedBytes > 0L && !isClearing

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("setting_encrypted_segment_cache_quota")
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        SettingsLiquidOptionMenuRow(
            title = title,
            options = includingCurrent(encryptedSegmentCachePresets, selectedQuotaMb),
            current = selectedQuotaMb,
            label = { quotaLabel(it, quotaOffLabel) },
            onSelect = onSelectQuotaMb,
            triggerTestTag = "setting_encrypted_segment_cache_quota_trigger",
            optionTestTag = { "setting_encrypted_segment_cache_quota_$it" },
            anchorId = "setting_encrypted_segment_cache_quota",
            enabled = !isClearing,
            modifier = Modifier.automationTarget(
                id = SettingsAutomationContributor.TARGET_ENCRYPTED_SEGMENT_CACHE_QUOTA,
                type = AutomationTargetType.BUTTON,
                label = title,
                enabled = !isClearing,
                value = selectedQuotaMb.toString(),
            ),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
                    .automationTarget(
                        id = SettingsAutomationContributor.TARGET_ENCRYPTED_SEGMENT_CACHE_USAGE,
                        type = AutomationTargetType.CUSTOM,
                        label = displayName,
                        value = usedBytes.toString(),
                        interactive = false,
                    )
                    .testTag("setting_encrypted_segment_cache_quota_status")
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
                    }
                }
            }

            val performClear: () -> Unit = {
                if (!isClearing) {
                    clearRequested = true
                    onClear()
                }
            }
            WeiloMochiButton(
                enabled = canClear,
                style = MochiButtonStyle.Text,
                minHeight = 36.dp,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                yieldToScroll = true,
                modifier = Modifier
                    .automationTarget(
                        id = SettingsAutomationContributor.TARGET_ENCRYPTED_SEGMENT_CACHE_CLEAR,
                        type = AutomationTargetType.BUTTON,
                        label = clearActionLabel,
                        enabled = canClear,
                        value = cacheUsageLabel(usedBytes),
                        onClick = performClear,
                    )
                    .testTag("setting_encrypted_segment_cache_clear"),
                onClick = performClear,
            ) {
                Text(
                    text = clearActionLabel,
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                    color = if (canClear) colors.brandText else colors.labelTertiary,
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
                maxLabel = quotaLabel(selectedQuotaMb, quotaOffLabel),
                color = gaugeColor,
                trackColor = gaugeColor.copy(alpha = 0.18f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 4.dp)
                    .testTag("setting_encrypted_segment_cache_quota_gauge"),
            )
        }
        Text(
            text = noteText,
            style = AmTheme.typography.caption1,
            color = colors.labelSecondary,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp, bottom = 6.dp)
                .testTag("setting_encrypted_segment_cache_note"),
        )
    }
}
