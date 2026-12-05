package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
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
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.playback.PlaybackOutputDevice
import com.amplayer.navidrome.core.playback.PlaybackOutputRoutes
import com.amplayer.navidrome.core.playback.PlaybackPcmChanges
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.flow.Flow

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

@Composable
internal fun NowPlayingMediaInfoDialog(
    mediaInfo: PlayerMediaInfo,
    playbackState: PlaybackUiState,
    onDismiss: () -> Unit,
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
        dismissOnCardTap = true,
        onMountedChanged = onMountedChanged,
    ) {
        val device = rememberSignalPathDevice(devices)
        val telemetry = playbackState.currentAudioTelemetry()
        val output = telemetry?.output
        val changes = PlaybackPcmChanges.between(telemetry?.decodedPcm, output)
        val appliedGain = playbackState.activeStreamSpec?.appliedReplayGainDb.takeIf { output?.pcmEncoding != null }
        val badgeShape = remember { ContinuousRoundedRectangle(5.dp) }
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
                val badgeContainerModifier = if (mediaInfo.isAtmos) {
                    // Apple Music-style borderless Dolby Atmos emblem without enclosing pill/frame.
                    Modifier
                        .wrapContentWidth()
                        .height(22.dp)
                } else {
                    Modifier
                        .wrapContentWidth()
                        .height(22.dp)
                        .clip(badgeShape)
                        .background(Color.White.copy(alpha = 0.14f), badgeShape)
                        .padding(horizontal = 8.dp)
                }
                Row(
                    modifier = badgeContainerModifier,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (mediaInfo.isAtmos) {
                        Image(
                            painter = rememberVectorPainter(NowPlayingIcons.DolbyDoubleD),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(badgeTint),
                            modifier = Modifier.size(width = 13.5.dp, height = 9.6.dp),
                        )
                    }
                    Text(
                        text = badgeLabel,
                        style = AmTheme.typography.badgeMicro.copy(
                            fontSize = if (mediaInfo.isAtmos) 12.sp else 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 14.sp,
                        ),
                        color = badgeTint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
        )

        AmHairlineDivider(color = Color(0x22FFFFFF))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 480.dp)
                .verticalScroll(rememberScrollState())
                .padding(top = 14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            MediaInfoSection(R.string.signal_stage_source, mediaInfo.sourceEvidence, mediaInfo.sourceRows, badgeShape)
            MediaInfoSection(R.string.signal_stage_decoder, listOf(R.string.signal_runtime), mediaInfo.decoderRows, badgeShape)
            MediaInfoSection(
                R.string.signal_stage_dsp,
                listOf(R.string.signal_settings, R.string.signal_runtime),
                signalPathProcessingRows(playbackState, appliedGain, changes),
                badgeShape,
            )
            MediaInfoSection(R.string.signal_stage_track, listOf(R.string.signal_runtime), signalPathOutputRows(output, changes, device, telemetry), badgeShape)
            MediaInfoSection(R.string.signal_stage_route, listOf(R.string.signal_runtime), signalPathRouteRows(device, telemetry), badgeShape)
        }
    }
}

@Composable
private fun MediaInfoSection(
    title: Int,
    evidence: List<Int>,
    rows: List<SignalPathRow>,
    badgeShape: Shape,
) {
    val secondaryColor = Color.White.copy(alpha = 0.62f)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(title),
                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
            )
            if (evidence.isNotEmpty()) {
                Text(
                    text = evidence.map { stringResource(it) }.joinToString(" · "),
                    style = AmTheme.typography.caption1,
                    color = secondaryColor,
                )
            }
        }
        if (rows.isEmpty()) {
            Text(text = stringResource(R.string.signal_unobserved), style = AmTheme.typography.caption1, color = secondaryColor)
        }
        for ((label, value) in rows) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(label),
                    modifier = Modifier.weight(0.4f),
                    style = AmTheme.typography.caption1,
                    color = secondaryColor,
                )
                Box(modifier = Modifier.weight(0.6f), contentAlignment = Alignment.CenterEnd) {
                    val valueModifier = if (label == R.string.signal_source_quality) {
                        Modifier.background(Color.White.copy(alpha = 0.14f), badgeShape)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    } else {
                        Modifier
                    }
                    Text(
                        text = value.resolve(),
                        modifier = valueModifier,
                        style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
    }
}
