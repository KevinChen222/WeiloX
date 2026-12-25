package com.amplayer.navidrome.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.AmElasticSlider
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.cachedMochiRoundedRectangle
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.liquidInteractiveGlass
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackUiState
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.MochiBlurCrossfade
import ui.feice.mochi.effect.content.MochiBlurTransitions
import ui.feice.mochi.effect.content.MochiCounterText

/**
 * Reference-stable Compose wrapper around the high-frequency playback position stream so
 * intermediate Now Playing composables remain skippable and only the scrubber / timestamp leaf
 * subscribes to position ticks.
 */
@Immutable
data class PlaybackPositionSource(
    val positionMsFlow: StateFlow<Long>,
)

@Immutable
internal data class DisplayedTimeSeconds(
    val elapsedSeconds: Long,
    val remainingSeconds: Long,
)

internal const val PENDING_SCRUB_SEEK_TIMEOUT_MS: Long = 400L
private const val PENDING_SEEK_PRE_COMMIT_TICK_WINDOW_MS: Long = 1_000L
private const val PENDING_SEEK_TARGET_ARRIVAL_TOLERANCE_MS: Long = 1_500L

/**
 * Optimistic committed-seek hold captured on finger release so the scrubber bar and timestamps
 * never flash back to the pre-seek position while async `PlaybackEngine.seekTo` or 150ms remote
 * transcode seek coalescing completes.
 */
@Immutable
internal data class PendingScrubberSeek(
    val fraction: Float,
    val baselinePositionMs: Long,
    val targetPositionMs: Long,
    val epoch: Int,
)

internal fun shouldKeepPendingScrubberSeek(
    pendingSeek: PendingScrubberSeek?,
    positionMs: Long,
): Boolean {
    if (pendingSeek == null) return false
    if (positionMs == pendingSeek.baselinePositionMs) return true
    val movedSlightlyForwardFromBaseline =
        positionMs > pendingSeek.baselinePositionMs &&
            (positionMs - pendingSeek.baselinePositionMs) <= PENDING_SEEK_PRE_COMMIT_TICK_WINDOW_MS
    val farFromTarget =
        abs(positionMs - pendingSeek.targetPositionMs) > PENDING_SEEK_TARGET_ARRIVAL_TOLERANCE_MS
    return movedSlightlyForwardFromBaseline && farFromTarget
}

internal fun resolveEffectiveScrubberOverrideFraction(
    isScrubbing: Boolean,
    scrubFraction: Float,
    pendingSeek: PendingScrubberSeek?,
    positionMs: Long,
): Float? {
    if (isScrubbing) {
        return if (scrubFraction.isFinite()) scrubFraction.coerceIn(0f, 1f) else 0f
    }
    if (shouldKeepPendingScrubberSeek(pendingSeek, positionMs)) {
        val pendingFraction = pendingSeek!!.fraction
        return if (pendingFraction.isFinite()) pendingFraction.coerceIn(0f, 1f) else 0f
    }
    return null
}

internal fun computeScrubberFraction(
    durationMs: Long,
    positionMs: Long,
    isScrubbing: Boolean,
    scrubFraction: Float,
    pendingSeek: PendingScrubberSeek? = null,
): Float {
    resolveEffectiveScrubberOverrideFraction(
        isScrubbing = isScrubbing,
        scrubFraction = scrubFraction,
        pendingSeek = pendingSeek,
        positionMs = positionMs,
    )?.let { return it }
    if (durationMs <= 0L) return 0f
    return (positionMs.coerceAtLeast(0L).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
}

internal fun computeDisplayedTimeSeconds(
    durationMs: Long,
    positionMs: Long,
    isScrubbing: Boolean,
    scrubFraction: Float,
    pendingSeek: PendingScrubberSeek? = null,
): DisplayedTimeSeconds {
    val safeDurationMs = durationMs.coerceAtLeast(0L)
    val overrideFraction = resolveEffectiveScrubberOverrideFraction(
        isScrubbing = isScrubbing,
        scrubFraction = scrubFraction,
        pendingSeek = pendingSeek,
        positionMs = positionMs,
    )
    val displayedPositionMs = if (overrideFraction != null && safeDurationMs > 0L) {
        (overrideFraction * safeDurationMs).roundToLong()
    } else {
        positionMs.coerceAtLeast(0L)
    }
    val remainingMs = (safeDurationMs - displayedPositionMs).coerceAtLeast(0L)
    return DisplayedTimeSeconds(
        elapsedSeconds = displayedPositionMs / 1_000L,
        remainingSeconds = remainingMs / 1_000L,
    )
}

/**
 * Reusable progress scrubber + synchronized scaling timestamps + compact lossless waveform pill,
 * shared between Controls, Lyrics, and Queue.
 *
 * Isolates high-frequency `positionMs` ticks strictly to:
 * - [AmElasticSlider]'s draw/semantics lambda (0 recompositions on ticks), and
 * - [NowPlayingTimestampRow]'s second-quantized `derivedStateOf` leaf (at most 1 Hz recomposition
 *   of the two tiny timestamp `Text` nodes, zero recompositions of ancestor Now Playing subtrees).
 */
@Composable
internal fun NowPlayingProgressSection(
    currentSong: Song?,
    playbackState: PlaybackUiState,
    mediaInfo: PlayerMediaInfo,
    positionSource: PlaybackPositionSource?,
    onSeekTo: (Long) -> Unit,
    onScrubInteraction: () -> Unit = {},
    onQualityBadgeClick: () -> Unit,
    testTagPrefix: String,
    modifier: Modifier = Modifier,
    vibrantColors: NowPlayingVibrantColors = remember {
        resolveNowPlayingVibrantColors(Color(0xFF1D1E22))
    },
    onQualityBadgeBoundsChanged: ((Rect) -> Unit)? = null,
) {
    val haptics = rememberAmHaptics()
    val durationMs = playbackState.durationMs
    val canScrub = isProgressScrubEnabled(
        durationMs = durationMs,
        isCurrentItemSeekable = playbackState.isCurrentItemSeekable,
    )
    val isPreviewStream = playbackState.currentAudioTelemetry()?.isPreview == true
    val positionMsState: State<Long> = positionSource?.positionMsFlow?.collectAsStateWithLifecycle()
        ?: rememberUpdatedState(playbackState.positionMs)
    val isScrubbingState = remember(currentSong?.id) { mutableStateOf(false) }
    val scrubFractionState = remember(currentSong?.id) { mutableFloatStateOf(0f) }
    val pendingSeekState = remember(currentSong?.id) { mutableStateOf<PendingScrubberSeek?>(null) }
    val pendingSeekEpochState = remember(currentSong?.id) { mutableIntStateOf(0) }

    LaunchedEffect(canScrub) {
        if (!canScrub) {
            isScrubbingState.value = false
            pendingSeekState.value = null
        }
    }

    val activePendingSeek = pendingSeekState.value
    LaunchedEffect(currentSong?.id, activePendingSeek?.epoch) {
        if (activePendingSeek != null) {
            withTimeoutOrNull(PENDING_SCRUB_SEEK_TIMEOUT_MS) {
                snapshotFlow { positionMsState.value }
                    .first { posMs -> !shouldKeepPendingScrubberSeek(activePendingSeek, posMs) }
            }
            if (pendingSeekState.value?.epoch == activePendingSeek.epoch) {
                pendingSeekState.value = null
            }
        }
    }

    var scrubberActive by remember { mutableStateOf(false) }
    val timeScaleState = animateFloatAsState(
        targetValue = if (scrubberActive && canScrub) 1.045f else 1f,
        animationSpec = spring(dampingRatio = 0.60f, stiffness = 220f),
        label = "np_time_scale",
    )
    val timeAlphaState = animateFloatAsState(
        targetValue = if (scrubberActive && canScrub) {
            vibrantColors.timestampScrubAlpha
        } else {
            vibrantColors.timestampRestAlpha
        },
        animationSpec = spring(dampingRatio = 0.60f, stiffness = 220f),
        label = "np_time_alpha",
    )
    val badgeShape = cachedMochiRoundedRectangle(QUALITY_BADGE_CORNER_RADIUS_DP.dp)

    Column(modifier = modifier.fillMaxWidth()) {
        AmElasticSlider(
            value = {
                computeScrubberFraction(
                    durationMs = durationMs,
                    positionMs = positionMsState.value,
                    isScrubbing = isScrubbingState.value,
                    scrubFraction = scrubFractionState.floatValue,
                    pendingSeek = pendingSeekState.value,
                )
            },
            onValueChange = { frac ->
                if (!canScrub) return@AmElasticSlider
                onScrubInteraction()
                pendingSeekState.value = null
                isScrubbingState.value = true
                scrubFractionState.floatValue = frac
            },
            onValueChangeFinished = { frac ->
                if (!canScrub) {
                    isScrubbingState.value = false
                    return@AmElasticSlider
                }
                onScrubInteraction()
                isScrubbingState.value = false
                if (durationMs > 0L) {
                    val clamped = frac.coerceIn(0f, 1f)
                    val targetMs = (clamped * durationMs).roundToLong()
                    val nextEpoch = pendingSeekEpochState.intValue + 1
                    pendingSeekEpochState.intValue = nextEpoch
                    pendingSeekState.value = PendingScrubberSeek(
                        fraction = clamped,
                        baselinePositionMs = positionMsState.value,
                        targetPositionMs = targetMs,
                        epoch = nextEpoch,
                    )
                    onSeekTo(targetMs)
                }
            },
            enabled = canScrub,
            inactiveTrackHeight = 7.dp,
            activeTrackHeight = 13.dp,
            touchTargetHeight = 26.dp,
            onActiveStateChanged = { active ->
                scrubberActive = active && canScrub
                if (!active || !canScrub) {
                    isScrubbingState.value = false
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("${testTagPrefix}_scrubber")
                .automationTarget("player.seek_bar", AutomationTargetType.SLIDER, enabled = canScrub, value = positionMsState.value.toString(), onSetSlider = { f -> if (canScrub && durationMs > 0L) onSeekTo((f.coerceIn(0f, 1f) * durationMs).roundToLong()) }),
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            NowPlayingTimestampRow(
                durationMs = durationMs,
                positionMsState = positionMsState,
                isScrubbingState = isScrubbingState,
                scrubFractionState = scrubFractionState,
                pendingSeekState = pendingSeekState,
                timeScale = { timeScaleState.value },
                timeAlpha = { timeAlphaState.value },
                timestampColor = vibrantColors.timestampBase,
                testTagPrefix = testTagPrefix,
            )

            if (currentSong != null) {
                val previewBadgeLabel = stringResource(R.string.player_preview_badge)
                val badgeSnapshot = remember(
                    mediaInfo.isAtmos,
                    mediaInfo.isLosslessBadge,
                    mediaInfo.badgeLabel,
                    isPreviewStream,
                    previewBadgeLabel,
                ) {
                    QualityBadgeSnapshot(
                        isAtmos = mediaInfo.isAtmos && !isPreviewStream,
                        isLossless = mediaInfo.isLosslessBadge && !isPreviewStream,
                        label = formatPreviewQualityBadgeLabel(
                            baseLabel = buildQualityBadgeLabel(mediaInfo),
                            isPreview = isPreviewStream,
                            previewLabel = previewBadgeLabel,
                        ),
                    )
                }
                val badgeModifier = Modifier.fillMaxWidth(0.64f).wrapContentWidth().heightIn(min = 20.dp)
                    .onGloballyPositioned { coords -> if (coords.isAttached && coords.size.width > 0 && coords.size.height > 0) onQualityBadgeBoundsChanged?.invoke(coords.boundsInRoot()) }
                    .testTag("${testTagPrefix}_quality_badge")
                    .automationTarget("player.signal_path", AutomationTargetType.BUTTON, label = badgeSnapshot.label.text, onClick = onQualityBadgeClick)
                    .liquidInteractiveGlass(
                        onClick = { haptics.tick(); onQualityBadgeClick() }, shape = badgeShape,
                        allowVerticalScrollYield = false, role = Role.Button, highlightColor = Color.White, isLightSurface = false,
                    )
                Box(
                    modifier = badgeModifier,
                    contentAlignment = Alignment.Center,
                ) {
                    val baseBadgeStyle = AmTheme.typography.badgeMicro
                    MochiBlurCrossfade(
                        targetState = badgeSnapshot,
                        transition = MochiBlurTransitions.Subtle,
                        contentAlignment = Alignment.Center,
                    ) { snapshot ->
                        when {
                            snapshot.isAtmos -> {
                                val fontScale = LocalDensity.current.fontScale
                                val atmosMetrics = remember(fontScale) {
                                    NowPlayingIcons.computeDolbyAtmosWordmarkMetrics(
                                        referenceFontSizeSp = 11.5f,
                                        fontScale = fontScale,
                                        heightToFontRatio = 1.09f,
                                        extraBaselineBiasFraction = -0.024f,
                                    )
                                }
                                // Borderless Dolby Atmos emblem shares timestamp ink and deferred alpha.
                                Image(
                                    painter = rememberVectorPainter(NowPlayingIcons.DolbyAtmosWordmark),
                                    contentDescription = snapshot.label.text,
                                    colorFilter = ColorFilter.tint(vibrantColors.timestampBase),
                                    modifier = Modifier
                                        .padding(horizontal = 4.dp)
                                        .size(
                                            width = atmosMetrics.widthDp.dp,
                                            height = atmosMetrics.heightDp.dp,
                                        )
                                        .offset(y = atmosMetrics.verticalOffsetDp.dp)
                                        .graphicsLayer { alpha = timeAlphaState.value },
                                )
                            }
                            else -> {
                                val pillTint = vibrantColors.timestampBase.copy(
                                    alpha = vibrantColors.qualityBadgeAlpha,
                                )
                                val badgeTextStyle = remember(baseBadgeStyle, pillTint) {
                                    baseBadgeStyle.copy(
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        lineHeight = 12.sp,
                                        letterSpacing = 0.1.sp,
                                        color = pillTint,
                                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                                    )
                                }
                                val pillModifier = Modifier
                                    .height(QUALITY_BADGE_PILL_HEIGHT_DP.dp)
                                    .clip(badgeShape)
                                    .background(Color.White.copy(alpha = QUALITY_BADGE_BG_ALPHA), badgeShape)
                                    .padding(horizontal = QUALITY_BADGE_HORIZONTAL_PADDING_DP.dp)
                                if (snapshot.isLossless) {
                                    Row(
                                        modifier = pillModifier,
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Image(
                                            painter = rememberVectorPainter(NowPlayingIcons.Lossless),
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(pillTint),
                                            modifier = Modifier.size(
                                                width = QUALITY_BADGE_WAVE_WIDTH_DP.dp,
                                                height = QUALITY_BADGE_WAVE_HEIGHT_DP.dp,
                                            ),
                                        )
                                        BasicText(
                                            text = snapshot.label,
                                            style = badgeTextStyle,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                } else {
                                    Box(
                                        modifier = pillModifier,
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        BasicText(
                                            text = snapshot.label,
                                            style = badgeTextStyle,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal const val QUALITY_BADGE_PILL_HEIGHT_DP: Float = 18f
internal const val QUALITY_BADGE_CORNER_RADIUS_DP: Float = 3.5f
internal const val QUALITY_BADGE_HORIZONTAL_PADDING_DP: Float = 6.5f
internal const val QUALITY_BADGE_WAVE_WIDTH_DP: Float = 14.8f
internal const val QUALITY_BADGE_WAVE_HEIGHT_DP: Float = 7.8f
internal const val QUALITY_BADGE_BG_ALPHA: Float = 0.12f

@Immutable
private data class QualityBadgeSnapshot(
    val isAtmos: Boolean,
    val isLossless: Boolean,
    val label: AnnotatedString,
)

internal fun isProgressScrubEnabled(
    durationMs: Long,
    isCurrentItemSeekable: Boolean,
): Boolean = durationMs > 0L && isCurrentItemSeekable

internal fun formatPreviewQualityBadgeLabel(
    baseLabel: AnnotatedString,
    isPreview: Boolean,
    previewLabel: String = "Preview",
): AnnotatedString {
    if (!isPreview) return baseLabel
    val raw = baseLabel.text.trim()
    if (raw.isEmpty() || raw.equals(DEFAULT_QUALITY_BADGE_LABEL, ignoreCase = true)) {
        return AnnotatedString(previewLabel)
    }
    if (raw.contains(previewLabel, ignoreCase = true) || raw.contains("Preview", ignoreCase = true)) {
        return baseLabel
    }
    return AnnotatedString("$previewLabel · $raw")
}

private val ElapsedTimestampFormatter: (Long) -> String = { sec ->
    formatPlayerTime(sec * 1_000L)
}

private val RemainingTimestampFormatter: (Long) -> String = { sec ->
    "-${formatPlayerTime(sec * 1_000L)}"
}

/**
 * Uses the rolling [MochiCounterText] digit wheel only while the user is actively dragging the
 * progress scrubber; regular playback uses static tabular [Text] so 1 Hz ticks never animate.
 */
internal fun shouldUseRollingTimestampCounter(isScrubbing: Boolean): Boolean = isScrubbing

@Composable
private fun NowPlayingTimestampRow(
    durationMs: Long,
    positionMsState: State<Long>,
    isScrubbingState: State<Boolean>,
    scrubFractionState: State<Float>,
    pendingSeekState: State<PendingScrubberSeek?>,
    timeScale: () -> Float,
    timeAlpha: () -> Float,
    timestampColor: Color = Color.White,
    testTagPrefix: String,
) {
    val displayedSeconds by remember(durationMs, positionMsState, isScrubbingState, scrubFractionState, pendingSeekState) {
        derivedStateOf {
            computeDisplayedTimeSeconds(
                durationMs = durationMs,
                positionMs = positionMsState.value,
                isScrubbing = isScrubbingState.value,
                scrubFraction = scrubFractionState.value,
                pendingSeek = pendingSeekState.value,
            )
        }
    }
    val useRollingCounter = shouldUseRollingTimestampCounter(isScrubbing = isScrubbingState.value)
    val baseCaptionStyle = AmTheme.typography.caption1
    val timestampStyle = remember(baseCaptionStyle) {
        baseCaptionStyle.tabularNumbers.copy(
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                val scale = timeScale()
                scaleX = scale
                scaleY = scale
                alpha = timeAlpha()
            },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (useRollingCounter) {
            MochiCounterText(
                value = displayedSeconds.elapsedSeconds,
                format = ElapsedTimestampFormatter,
                style = timestampStyle,
                color = timestampColor,
                modifier = Modifier.testTag("${testTagPrefix}_position"),
            )
            MochiCounterText(
                value = displayedSeconds.remainingSeconds,
                format = RemainingTimestampFormatter,
                style = timestampStyle,
                color = timestampColor,
                modifier = Modifier.testTag("${testTagPrefix}_remaining"),
            )
        } else {
            Text(
                text = ElapsedTimestampFormatter(displayedSeconds.elapsedSeconds),
                style = timestampStyle,
                color = timestampColor,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.testTag("${testTagPrefix}_position"),
            )
            Text(
                text = RemainingTimestampFormatter(displayedSeconds.remainingSeconds),
                style = timestampStyle,
                color = timestampColor,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.testTag("${testTagPrefix}_remaining"),
            )
        }
    }
}
