package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.playback.PlaybackOutputDevice
import com.amplayer.navidrome.core.playback.PlaybackOutputRoutes
import com.amplayer.navidrome.core.playback.PlaybackPcmChanges
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.data.NowPlayingBadgeMode
import kotlinx.coroutines.flow.Flow
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.mask.mochiScrollFadeMask
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.theme.MochiTheme

private val SignalEmerald = Color(0xFF30D158)
private val SignalSkyBlue = Color(0xFF64D2FF)
private val SignalAmber = Color(0xFFFF9F0A)
private val SignalNeutral = Color(0xB8FFFFFF)
private val SignalBadgeShape: Shape = RoundedCornerShape(6.dp)
private val SignalOverviewShape: Shape = RoundedCornerShape(16.dp)

private val PipelineShortNameResIds = listOf(
    R.string.signal_flow_source,
    R.string.signal_flow_decoder,
    R.string.signal_flow_dsp,
    R.string.signal_flow_output,
    R.string.signal_flow_route,
)

internal fun buildDolbyAtmosBadgeLabel(): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("Dolby") }
    append(' ')
    withStyle(SpanStyle(fontWeight = FontWeight.Light)) { append("Atmos") }
}

internal fun buildQualityBadgeLabel(mediaInfo: PlayerMediaInfo): AnnotatedString =
    if (mediaInfo.isAtmos) {
        buildDolbyAtmosBadgeLabel()
    } else {
        AnnotatedString(mediaInfo.badgeLabel.takeIf { it.isNotBlank() } ?: DEFAULT_QUALITY_BADGE_LABEL)
    }

private fun SignalPathTone.accentColor(): Color = when (this) {
    SignalPathTone.BIT_PERFECT -> SignalEmerald
    SignalPathTone.ENHANCED -> SignalSkyBlue
    SignalPathTone.WARNING -> SignalAmber
    SignalPathTone.NEUTRAL -> SignalNeutral
}

private fun SignalPathTone.chipContainerColor(): Color = when (this) {
    SignalPathTone.BIT_PERFECT -> SignalEmerald.copy(alpha = 0.20f)
    SignalPathTone.ENHANCED -> SignalSkyBlue.copy(alpha = 0.18f)
    SignalPathTone.WARNING -> SignalAmber.copy(alpha = 0.22f)
    SignalPathTone.NEUTRAL -> Color.White.copy(alpha = 0.13f)
}

private fun SignalPathTone.chipContentColor(): Color = when (this) {
    SignalPathTone.BIT_PERFECT -> Color(0xFF5EE87F)
    SignalPathTone.ENHANCED -> Color(0xFF8BE0FF)
    SignalPathTone.WARNING -> Color(0xFFFFB84D)
    SignalPathTone.NEUTRAL -> Color.White.copy(alpha = 0.86f)
}

@Composable
internal fun NowPlayingMediaInfoDialog(
    mediaInfo: PlayerMediaInfo,
    playbackState: PlaybackUiState,
    onDismiss: () -> Unit,
    badgeMode: NowPlayingBadgeMode = NowPlayingBadgeMode.Default,
    onSelectBadgeMode: (NowPlayingBadgeMode) -> Unit = {},
    devices: Flow<PlaybackOutputDevice?> = PlaybackOutputRoutes.devices,
    visible: Boolean = true,
    anchorBoundsInRoot: Rect? = null,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    interceptBack: Boolean = true,
    onMountedChanged: ((Boolean) -> Unit)? = null,
) {
    NowPlayingAnchoredGlassOverlay(
        visible = visible,
        onDismiss = onDismiss,
        anchorBoundsInRoot = anchorBoundsInRoot,
        backdrop = backdrop,
        interceptBack = interceptBack,
        dismissOnCardTap = false,
        onMountedChanged = onMountedChanged,
    ) {
        val device = rememberSignalPathDevice(devices)
        val telemetry = playbackState.currentAudioTelemetry()
        val output = telemetry?.output
        val changes = PlaybackPcmChanges.between(telemetry?.decodedPcm, output)
        val appliedGain = playbackState.activeStreamSpec?.appliedReplayGainDb.takeIf { output?.pcmEncoding != null }
        val overallStatus = remember(mediaInfo, playbackState, appliedGain, output, changes, device, telemetry) {
            resolveSignalPathOverallStatus(
                mediaInfo = mediaInfo,
                playbackState = playbackState,
                appliedGainDb = appliedGain,
                output = output,
                changes = changes,
                device = device,
                telemetry = telemetry,
            )
        }
        val badgeLabel = remember(mediaInfo.isAtmos, mediaInfo.badgeLabel) {
            buildQualityBadgeLabel(mediaInfo)
        }
        val badgeTint = if (mediaInfo.isAtmos) {
            Color.White.copy(alpha = 0.92f)
        } else {
            Color.White.copy(alpha = 0.88f)
        }

        NowPlayingGlassOverlayHeader(
            title = stringResource(R.string.signal_title),
            doneLabel = stringResource(R.string.signal_done),
            onDismiss = onDismiss,
            titleTestTag = "audio_quality_dialog",
            subtitleContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val badgeContainerModifier = if (mediaInfo.isAtmos) {
                        Modifier
                            .wrapContentWidth()
                            .height(22.dp)
                    } else {
                        Modifier
                            .wrapContentWidth()
                            .height(22.dp)
                            .clip(SignalBadgeShape)
                            .background(Color.White.copy(alpha = 0.14f), SignalBadgeShape)
                            .padding(horizontal = 8.dp)
                    }
                    Row(
                        modifier = badgeContainerModifier,
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (mediaInfo.isAtmos) {
                            Image(
                                painter = rememberVectorPainter(NowPlayingIcons.DolbyAtmosWordmark),
                                contentDescription = badgeLabel.text,
                                colorFilter = ColorFilter.tint(badgeTint),
                                modifier = Modifier
                                    .size(width = 92.dp, height = 13.dp)
                                    .offset(y = 1.dp),
                            )
                        } else {
                            if (mediaInfo.isLosslessBadge) {
                                Image(
                                    painter = rememberVectorPainter(NowPlayingIcons.Lossless),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(badgeTint),
                                    modifier = Modifier.size(width = 17.dp, height = 9.dp),
                                )
                            }
                            BasicText(
                                text = badgeLabel,
                                style = AmTheme.typography.badgeMicro.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    lineHeight = 14.sp,
                                    color = badgeTint,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    MochiListStatusChip(
                        text = overallStatus.label.resolve(),
                        containerColor = overallStatus.tone.chipContainerColor(),
                        contentColor = overallStatus.tone.chipContentColor(),
                        icon = { tint ->
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(tint, CircleShape),
                            )
                        },
                    )
                }
            },
        )

        AmHairlineDivider(color = Color(0x22FFFFFF))

        val scrollState = rememberScrollState()
        val overscroll = rememberMochiOverscrollEffect()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 500.dp)
                .mochiScrollFadeMask(scrollState, extent = 16.dp)
                .verticalScroll(scrollState, overscrollEffect = overscroll)
                .padding(top = 12.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SignalFlowOverviewBar(stageTones = overallStatus.stageTones)

            SignalPathBadgeModeCard(
                badgeMode = badgeMode,
                onSelectBadgeMode = onSelectBadgeMode,
            )

            SignalPathStageSection(
                stageIndex = 0,
                title = R.string.signal_stage_source,
                evidence = mediaInfo.sourceEvidence,
                rows = mediaInfo.sourceRows,
                tone = overallStatus.stageTones[0],
                statusBadge = overallStatus.stageStatusLabels[0],
            )
            SignalPathStageConnector(
                fromTone = overallStatus.stageTones[0],
                toTone = overallStatus.stageTones[1],
            )
            SignalPathStageSection(
                stageIndex = 1,
                title = R.string.signal_stage_decoder,
                evidence = listOf(R.string.signal_runtime),
                rows = mediaInfo.decoderRows,
                tone = overallStatus.stageTones[1],
                statusBadge = overallStatus.stageStatusLabels[1],
            )
            SignalPathStageConnector(
                fromTone = overallStatus.stageTones[1],
                toTone = overallStatus.stageTones[2],
            )
            SignalPathStageSection(
                stageIndex = 2,
                title = R.string.signal_stage_dsp,
                evidence = listOf(R.string.signal_settings, R.string.signal_runtime),
                rows = signalPathProcessingRows(playbackState, appliedGain, changes),
                tone = overallStatus.stageTones[2],
                statusBadge = overallStatus.stageStatusLabels[2],
            )
            SignalPathStageConnector(
                fromTone = overallStatus.stageTones[2],
                toTone = overallStatus.stageTones[3],
            )
            SignalPathStageSection(
                stageIndex = 3,
                title = R.string.signal_stage_track,
                evidence = listOf(R.string.signal_runtime),
                rows = signalPathOutputRows(output, changes, device, telemetry),
                tone = overallStatus.stageTones[3],
                statusBadge = overallStatus.stageStatusLabels[3],
            )
            SignalPathStageConnector(
                fromTone = overallStatus.stageTones[3],
                toTone = overallStatus.stageTones[4],
            )
            SignalPathStageSection(
                stageIndex = 4,
                title = R.string.signal_stage_route,
                evidence = listOf(R.string.signal_runtime),
                rows = signalPathRouteRows(device, telemetry),
                tone = overallStatus.stageTones[4],
                statusBadge = overallStatus.stageStatusLabels[4],
            )
        }
    }
}

@Composable
private fun SignalPathBadgeModeCard(
    badgeMode: NowPlayingBadgeMode,
    onSelectBadgeMode: (NowPlayingBadgeMode) -> Unit,
) {
    val qualityLabel = stringResource(R.string.signal_badge_mode_quality)
    val codecLabel = stringResource(R.string.signal_badge_mode_codec)
    val modeItems = remember(qualityLabel, codecLabel) {
        listOf(qualityLabel, codecLabel)
    }
    val selectedIndex = if (badgeMode == NowPlayingBadgeMode.QUALITY_LABEL) 0 else 1

    WeiloMochiListCard(
        onDarkGlass = true,
        animateHeight = false,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.signal_badge_display_mode),
                style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.Medium),
                color = Color.White.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            WeiloMochiSegmentedControl(
                items = modeItems,
                selectedIndex = selectedIndex,
                onSelect = { index ->
                    val nextMode = if (index == 0) {
                        NowPlayingBadgeMode.QUALITY_LABEL
                    } else {
                        NowPlayingBadgeMode.CODEC_FORMAT
                    }
                    if (nextMode != badgeMode) {
                        onSelectBadgeMode(nextMode)
                    }
                },
                onDarkGlass = true,
                height = 34.dp,
                optionTestTag = { index ->
                    if (index == 0) "signal_badge_mode_quality" else "signal_badge_mode_codec"
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SignalFlowOverviewBar(
    stageTones: List<SignalPathTone>,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SignalOverviewShape)
            .background(Color.White.copy(alpha = 0.08f), SignalOverviewShape)
            .border(0.6.dp, Color.White.copy(alpha = 0.12f), SignalOverviewShape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        PipelineShortNameResIds.forEachIndexed { index, shortNameRes ->
            val tone = stageTones.getOrElse(index) { SignalPathTone.NEUTRAL }
            val dotColor = tone.accentColor()
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(dotColor.copy(alpha = 0.22f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor, CircleShape),
                    )
                }
                Text(
                    text = stringResource(shortNameRes),
                    style = MochiTheme.textStyles.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1,
                )
            }
            if (index < PipelineShortNameResIds.lastIndex) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp)
                        .padding(bottom = 14.dp)
                        .height(1.5.dp)
                        .clip(CircleShape)
                        .background(dotColor.copy(alpha = 0.34f), CircleShape),
                )
            }
        }
    }
}

@Composable
private fun SignalPathStageConnector(
    fromTone: SignalPathTone,
    toTone: SignalPathTone,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = if (fromTone == SignalPathTone.WARNING || toTone == SignalPathTone.WARNING) {
            SignalAmber.copy(alpha = 0.48f)
        } else if (fromTone == SignalPathTone.BIT_PERFECT && toTone == SignalPathTone.BIT_PERFECT) {
            SignalEmerald.copy(alpha = 0.45f)
        } else {
            Color.White.copy(alpha = 0.20f)
        }
        Box(
            modifier = Modifier
                .width(2.dp)
                .height(8.dp)
                .clip(CircleShape)
                .background(color, CircleShape),
        )
    }
}

@Composable
private fun SignalPathStageSection(
    stageIndex: Int,
    title: Int,
    evidence: List<Int>,
    rows: List<SignalPathRow>,
    tone: SignalPathTone,
    statusBadge: SignalPathText?,
) {
    val secondaryColor = Color.White.copy(alpha = 0.60f)
    val accent = tone.accentColor()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.22f), CircleShape)
                    .border(0.75.dp, accent.copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "${stageIndex + 1}",
                    style = MochiTheme.textStyles.labelSmall.tabularNumbers.copy(fontWeight = FontWeight.Bold),
                    color = accent,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = stringResource(title),
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (evidence.isNotEmpty()) {
                    Text(
                        text = evidence.map { stringResource(it) }.joinToString(" · "),
                        style = MochiTheme.textStyles.labelSmall,
                        color = secondaryColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val resolvedBadge = statusBadge?.resolve()?.takeIf { it.isNotBlank() }
            if (resolvedBadge != null) {
                MochiListStatusChip(
                    text = resolvedBadge,
                    containerColor = tone.chipContainerColor(),
                    contentColor = tone.chipContentColor(),
                )
            }
        }

        WeiloMochiListCard(
            onDarkGlass = true,
            animateHeight = false,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (rows.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.signal_unobserved),
                        style = AmTheme.typography.caption1,
                        color = secondaryColor,
                    )
                }
            } else {
                rows.forEach { (label, value) ->
                    SignalPathMetricRow(label = label, value = value)
                }
            }
        }
    }
}

@Composable
private fun SignalPathMetricRow(
    label: Int,
    value: SignalPathText,
) {
    val valueText = value.resolve()
    val valueTone = remember(label, value.resource, value.literal) {
        resolveMetricValueTone(label = label, value = value)
    }
    val valueColor = when (valueTone) {
        SignalPathTone.BIT_PERFECT -> Color(0xFF5EE87F)
        SignalPathTone.ENHANCED -> Color(0xFF8BE0FF)
        SignalPathTone.WARNING -> Color(0xFFFFB84D)
        SignalPathTone.NEUTRAL -> Color.White.copy(alpha = 0.94f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(label),
            modifier = Modifier.weight(0.42f),
            style = MochiTheme.textStyles.footnote,
            color = Color.White.copy(alpha = 0.64f),
        )
        Box(
            modifier = Modifier.weight(0.58f),
            contentAlignment = Alignment.CenterEnd,
        ) {
            val valueStyle = MochiTheme.textStyles.footnote.tabularNumbers.copy(
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
            )
            if (label == R.string.signal_source_quality) {
                Box(
                    modifier = Modifier
                        .clip(SignalBadgeShape)
                        .background(valueTone.chipContainerColor(), SignalBadgeShape)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = valueText,
                        style = valueStyle,
                        color = valueColor,
                    )
                }
            } else {
                Text(
                    text = valueText,
                    style = valueStyle,
                    color = valueColor,
                )
            }
        }
    }
}

private fun resolveMetricValueTone(
    label: Int,
    value: SignalPathText,
): SignalPathTone = when {
    value.resource == R.string.signal_mixer_bit_perfect ||
        value.resource == R.string.signal_dsd_delivery_dop ||
        value.resource == R.string.signal_dac_bit_perfect_yes ||
        value.resource == R.string.signal_hi_res ||
        value.resource == R.string.signal_direct_bypassed_all ||
        value.resource == R.string.signal_rate_same ||
        value.resource == R.string.signal_backend_aaudio_mmap_exclusive -> SignalPathTone.BIT_PERFECT

    value.resource == R.string.signal_rate_changed ||
        value.resource == R.string.signal_precision_reduced ||
        value.resource == R.string.signal_channels_reduced ||
        value.resource == R.string.signal_transcoded ||
        label == R.string.signal_dsd_dop_fallback ||
        (label == R.string.signal_xrun_count && (value.literal.toIntOrNull() ?: 0) > 0) -> SignalPathTone.WARNING

    value.resource == R.string.signal_mixer_native_rate ||
        value.resource == R.string.signal_peq_active_bands ||
        value.resource == R.string.signal_limiter_active_db -> SignalPathTone.ENHANCED

    else -> SignalPathTone.NEUTRAL
}
