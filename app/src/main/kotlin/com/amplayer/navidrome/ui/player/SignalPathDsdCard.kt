package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
    val processingColor = when {
        summary.deliveryMode == DsdDeliveryMode.DOP -> DsdEmeraldAccent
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
        }
    }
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
