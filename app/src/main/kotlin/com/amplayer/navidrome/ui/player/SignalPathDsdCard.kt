package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiTheme

private val DsdReasonBannerShape = MochiRoundedRectangle(10.dp)
private val DsdAmberAccent = Color(0xFFFFB84D)
private val DsdEmeraldAccent = Color(0xFF5EE87F)

@Composable
internal fun SignalPathDsdCard(
    summary: DsdSignalPathSummary,
    modifier: Modifier = Modifier,
) {
    val usbActions = LocalSignalPathUsbActions.current
    val processingColor = when {
        summary.deliveryMode == DsdDeliveryMode.NATIVE_DSD || summary.deliveryMode == DsdDeliveryMode.DOP -> DsdEmeraldAccent
        summary.isServerTranscoded || summary.deliveryMode == DsdDeliveryMode.DSD_TO_PCM -> DsdAmberAccent
        else -> Color.White.copy(alpha = 0.92f)
    }
    val downstreamColor = if (summary.downstreamMixerUnknown) {
        DsdAmberAccent
    } else {
        DsdEmeraldAccent
    }

    WeiloMochiListCard(
        onDarkGlass = true,
        animateHeight = false,
        modifier = modifier
            .fillMaxWidth()
            .testTag("player.signal_path.dsd_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.signal_dsd_card_title),
                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
            )

            DsdSummaryStageRow(
                label = stringResource(R.string.signal_dsd_stage_source),
                value = summary.sourceFormat.resolve(),
                valueColor = DsdEmeraldAccent,
            )
            DsdSummaryStageRow(
                label = stringResource(R.string.signal_dsd_stage_processing),
                value = summary.processing.resolve(),
                valueColor = processingColor,
            )
            DsdSummaryStageRow(
                label = stringResource(R.string.signal_dsd_stage_backend),
                value = summary.outputBackend.resolve(),
                valueColor = Color.White.copy(alpha = 0.94f),
            )
            DsdSummaryStageRow(
                label = stringResource(R.string.signal_dsd_downstream_row),
                value = summary.downstreamStatus.resolve(),
                valueColor = downstreamColor,
            )

            summary.fallbackReason?.let { reason ->
                val reasonLabel = stringResource(R.string.signal_dsd_stage_reason)
                val reasonValue = reason.resolve()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(DsdReasonBannerShape)
                        .background(Color(0xFFFF9F0A).copy(alpha = 0.14f), DsdReasonBannerShape)
                        .border(0.6.dp, Color(0xFFFF9F0A).copy(alpha = 0.34f), DsdReasonBannerShape)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("player.signal_path.dsd_fallback_reason")
                        .automationTarget(
                            id = "player.signal_path.dsd_fallback_reason",
                            type = AutomationTargetType.CUSTOM,
                            label = reasonLabel,
                            value = reasonValue,
                            interactive = false,
                        ),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = reasonLabel,
                        style = MochiTheme.textStyles.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = DsdAmberAccent,
                    )
                    Text(
                        text = reasonValue,
                        style = MochiTheme.textStyles.footnote,
                        color = Color.White.copy(alpha = 0.88f),
                    )
                }
            }

            if (summary.showUsbQuickActions &&
                (usbActions.onRetryUsb != null || usbActions.onCycleDsdMode != null || usbActions.onReleaseUsb != null)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    usbActions.onRetryUsb?.let { onRetry ->
                        SignalPathUsbActionPill(
                            label = stringResource(R.string.signal_usb_action_retry),
                            testTag = "player.signal_path.usb_retry",
                            onClick = onRetry,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    usbActions.onCycleDsdMode?.let { onCycle ->
                        val nextMode = nextDsdMode(summary.currentDsdOutputMode)
                        SignalPathUsbActionPill(
                            label = stringResource(R.string.signal_usb_action_switch_mode),
                            testTag = "player.signal_path.usb_switch_mode",
                            onClick = { onCycle(nextMode) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    usbActions.onReleaseUsb?.let { onRelease ->
                        SignalPathUsbActionPill(
                            label = stringResource(R.string.signal_usb_action_release),
                            testTag = "player.signal_path.usb_release",
                            onClick = onRelease,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SignalPathUsbActionPill(
    label: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(DsdReasonBannerShape)
            .background(Color.White.copy(alpha = 0.12f), DsdReasonBannerShape)
            .border(0.6.dp, Color.White.copy(alpha = 0.24f), DsdReasonBannerShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MochiTheme.textStyles.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
            maxLines = 1,
        )
    }
}

private fun nextDsdMode(current: DsdOutputMode): DsdOutputMode {
    val list = DsdOutputMode.entries
    return list[(list.indexOf(current) + 1) % list.size]
}

@Composable
private fun DsdSummaryStageRow(
    label: String,
    value: String,
    valueColor: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(0.40f),
            style = MochiTheme.textStyles.footnote,
            color = Color.White.copy(alpha = 0.64f),
        )
        Box(
            modifier = Modifier.weight(0.60f),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Text(
                text = value,
                style = MochiTheme.textStyles.footnote.tabularNumbers.copy(
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.End,
                ),
                color = valueColor,
            )
        }
    }
}
