package com.amplayer.navidrome.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import ui.feice.mochi.basic.Text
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as colorLerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmElasticSlider
import com.amplayer.navidrome.core.designsystem.components.AmFadingMarqueeText
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingArtwork
import com.amplayer.navidrome.core.designsystem.components.AmPlayPauseMorphIcon
import com.amplayer.navidrome.core.designsystem.components.AmSkipRibbonIcon
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.liquidInteractiveGlass
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerContentRevealProvider
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerHeroArtworkVisibleProvider
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.ui.PlayerSheetMotionMath
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import ui.feice.mochi.effect.content.MochiBlurCrossfade
import ui.feice.mochi.effect.content.MochiBlurTransitions
import ui.feice.mochi.effect.content.MochiCounterText
import ui.feice.mochi.effect.content.mochiBounce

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

internal val NOW_PLAYING_ARTIST_FONT_WEIGHT: FontWeight = FontWeight.Medium
internal const val NOW_PLAYING_ARTIST_BASE_ALPHA: Float = 0.66f
internal const val NOW_PLAYING_ARTIST_BRIGHT_MAX_ALPHA: Float = 0.74f

/**
 * Resolves the artist subtitle alpha on the Now Playing screen: uses a balanced `0.66f` over
 * standard dark/saturated fluid backdrops to pair cleanly with [NOW_PLAYING_ARTIST_FONT_WEIGHT]
 * while gently lifting up to `0.74f` on high-luminance backdrops to preserve minimum legibility.
 */
internal fun resolveNowPlayingArtistAlpha(backdropShadowLuminance: Float): Float {
    if (!backdropShadowLuminance.isFinite()) return NOW_PLAYING_ARTIST_BASE_ALPHA
    val liftT = ((backdropShadowLuminance - 0.35f) / 0.30f).coerceIn(0f, 1f)
    return lerp(NOW_PLAYING_ARTIST_BASE_ALPHA, NOW_PLAYING_ARTIST_BRIGHT_MAX_ALPHA, liftT)
}

/**
 * Pure-color secondary ink palette for the Now Playing stage inspired by iOS CoreMaterial
 * `platformStrokeDark` vibrancy (chroma lift + luminance compression blended back toward white
 * as backdrop luminance rises). Keeps artist subtitles, timestamps, and volume glyphs luminous
 * and legible over saturated or bright fluid artwork backdrops without backdrop readback.
 */
@Immutable
internal data class NowPlayingVibrantColors(
    val artist: Color,
    val timestampBase: Color,
    val timestampRestAlpha: Float,
    val timestampScrubAlpha: Float,
    val volumeLow: Color,
    val volumeHigh: Color,
)

internal fun resolveNowPlayingVibrantColors(
    ambientColor: Color,
    backdropShadowLuminance: Float = ambientColor.luminance(),
): NowPlayingVibrantColors {
    val safeLum = if (backdropShadowLuminance.isFinite()) {
        backdropShadowLuminance.coerceIn(0f, 1f)
    } else {
        0f
    }
    val brightT = ((safeLum - 0.35f) / 0.30f).coerceIn(0f, 1f)
    val channelSpread = maxOf(ambientColor.red, ambientColor.green, ambientColor.blue) -
        minOf(ambientColor.red, ambientColor.green, ambientColor.blue)
    val vibrantTint = if (channelSpread < 0.04f) {
        Color.White
    } else {
        val r = (1.1735f * ambientColor.red - 0.6417f * ambientColor.green - 0.1238f * ambientColor.blue + 0.556f)
            .coerceIn(0f, 1f)
        val g = (-0.3263f * ambientColor.red + 0.8590f * ambientColor.green - 0.1247f * ambientColor.blue + 0.556f)
            .coerceIn(0f, 1f)
        val b = (-0.3272f * ambientColor.red - 0.6403f * ambientColor.green + 1.3755f * ambientColor.blue + 0.556f)
            .coerceIn(0f, 1f)
        val whiteBias = lerp(0.62f, 0.82f, brightT)
        colorLerp(Color(r, g, b, 1f), Color.White, whiteBias)
    }
    val artistAlpha = resolveNowPlayingArtistAlpha(safeLum)
    val timestampRestAlpha = lerp(0.62f, 0.74f, brightT)
    val volumeLowAlpha = lerp(0.66f, 0.78f, brightT)
    val volumeHighAlpha = lerp(0.76f, 0.86f, brightT)
    return NowPlayingVibrantColors(
        artist = vibrantTint.copy(alpha = artistAlpha),
        timestampBase = vibrantTint,
        timestampRestAlpha = timestampRestAlpha,
        timestampScrubAlpha = 0.92f,
        volumeLow = vibrantTint.copy(alpha = volumeLowAlpha),
        volumeHigh = vibrantTint.copy(alpha = volumeHighAlpha),
    )
}

/**
 * Calibrated vertical spacing metrics for the persistent portrait playback console + bottom dock.
 * Shared across Controls, Lyrics, and Queue so sub-view switches exhibit zero vertical jump while
 * compact devices gracefully compress spacing without clipping.
 */
@Immutable
internal data class NowPlayingConsoleMetrics(
    val progressToTransportGap: Dp,
    val transportToVolumeGap: Dp,
    val volumeToDockGap: Dp,
    val dockBottomPadding: Dp,
    val reservedHeight: Dp,
    val trackInfoBottomGap: Dp,
) {
    companion object {
        /**
         * Fixed distance from the bottom of the 44dp dock row to the screen bottom edge,
         * independent of system gesture navigation bar insets so portrait bottom chrome keeps
         * an invariant ~66dp icon-center height from screen bottom.
         */
        val FIXED_DOCK_BOTTOM_PADDING: Dp = 44.dp

        val Standard = NowPlayingConsoleMetrics(
            progressToTransportGap = 26.dp,
            transportToVolumeGap = 30.dp,
            volumeToDockGap = 10.dp,
            dockBottomPadding = FIXED_DOCK_BOTTOM_PADDING,
            reservedHeight = 296.dp,
            trackInfoBottomGap = 30.dp,
        )

        val Compact = NowPlayingConsoleMetrics(
            progressToTransportGap = 14.dp,
            transportToVolumeGap = 20.dp,
            volumeToDockGap = 6.dp,
            dockBottomPadding = FIXED_DOCK_BOTTOM_PADDING,
            reservedHeight = 270.dp,
            trackInfoBottomGap = 14.dp,
        )

        val Wide = NowPlayingConsoleMetrics(
            progressToTransportGap = 14.dp,
            transportToVolumeGap = 16.dp,
            volumeToDockGap = 0.dp,
            dockBottomPadding = 0.dp,
            reservedHeight = 172.dp,
            trackInfoBottomGap = 12.dp,
        )

        /**
         * Computes portrait console metrics from available stage height (excluding only the status
         * bar and top drag handle; bottom gesture-bar insets are intentionally not applied).
         * Standard modern phones (`>= 760dp` stage height) receive full reference spacing while
         * shorter displays compress inter-row gaps without changing the fixed bottom dock offset.
         */
        fun forPortraitStageHeight(stageHeight: Dp): NowPlayingConsoleMetrics {
            val t = ((stageHeight.value - 620f) / (760f - 620f)).coerceIn(0f, 1f)
            val progressToTransport = lerp(Compact.progressToTransportGap.value, Standard.progressToTransportGap.value, t)
            val transportToVolume = lerp(Compact.transportToVolumeGap.value, Standard.transportToVolumeGap.value, t)
            val volumeToDock = lerp(Compact.volumeToDockGap.value, Standard.volumeToDockGap.value, t)
            val dockBottom = FIXED_DOCK_BOTTOM_PADDING.value
            val trackInfoBottom = lerp(Compact.trackInfoBottomGap.value, Standard.trackInfoBottomGap.value, t)
            // Exact sum of mounted console heights:
            // Progress (26 + 20 = 46) + gap + Transport (68) + gap + Volume (28) + gap + Dock (44 + dockBottom)
            val totalHeight = 46f + progressToTransport + 68f + transportToVolume + 28f + volumeToDock + 44f + dockBottom
            return NowPlayingConsoleMetrics(
                progressToTransportGap = progressToTransport.dp,
                transportToVolumeGap = transportToVolume.dp,
                volumeToDockGap = volumeToDock.dp,
                dockBottomPadding = FIXED_DOCK_BOTTOM_PADDING,
                reservedHeight = totalHeight.dp,
                trackInfoBottomGap = trackInfoBottom.dp,
            )
        }
    }
}

internal fun computeRevealStage1(reveal: Float): Float =
    ((reveal.coerceIn(0f, 1f) - 0.0f) / 0.78f).coerceIn(0f, 1f)

internal fun computeRevealStage2(reveal: Float): Float =
    ((reveal.coerceIn(0f, 1f) - 0.14f) / 0.86f).coerceIn(0f, 1f)

/**
 * Computes the untransformed steady-state bounds of [targetCoords] in root coordinates even while
 * the ancestor `PlayerSheetOverlay` container is translating/scaling (`expandProgress < 1f`).
 * This eliminates first-expand hero cover target mismatch and completion flash.
 */
internal fun computeSteadyStateBoundsInRoot(
    targetCoords: LayoutCoordinates,
    containerRootCoords: LayoutCoordinates?,
    expandProgress: Float,
): Rect? {
    if (!targetCoords.isAttached || targetCoords.size.width <= 0 || targetCoords.size.height <= 0) {
        return null
    }
    if (expandProgress >= 0.999f) {
        return targetCoords.boundsInRoot()
    }
    val root = containerRootCoords?.takeIf { it.isAttached }
    if (root != null) {
        val localRect = root.localBoundingBoxOf(targetCoords, clipBounds = false)
        if (localRect.width > 0f && localRect.height > 0f) {
            // root's parent is the animated graphicsLayer Box in PlayerSheetOverlay;
            // its grandparent is the untransformed overlay BoxWithConstraints root.
            val overlayRoot = root.parentLayoutCoordinates?.parentLayoutCoordinates
            val overlayOrigin = if (overlayRoot != null && overlayRoot.isAttached) {
                overlayRoot.positionInRoot()
            } else {
                Offset.Zero
            }
            return localRect.translate(overlayOrigin)
        }
    }
    return if (expandProgress >= PlayerSheetMotionMath.HERO_ARTWORK_REVEAL_PROGRESS) {
        targetCoords.boundsInRoot()
    } else {
        null
    }
}

/**
 * Primary MeiloX-calibrated Now Playing artwork + fading-edge marquee metadata + elastic
 * flat-clipped progress & volume sliders + morphing transport controls (`M4.2`–`M4.6`).
 */
@Composable
internal fun NowPlayingControlsView(
    currentSong: Song?,
    playbackState: PlaybackUiState,
    mediaInfo: PlayerMediaInfo,
    shadowColor: Color,
    ambientColor: Color = shadowColor,
    expandProgress: () -> Float,
    positionSource: PlaybackPositionSource?,
    volumeLevel: Float,
    onSeekTo: (Long) -> Unit,
    onScrubInteraction: () -> Unit = {},
    onVolumeChange: (Float) -> Unit,
    onQualityBadgeClick: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeekBy: (Long) -> Unit = {},
    onToggleFavoriteCurrent: () -> Unit,
    onOpenMoreMenu: (Rect, String) -> Unit,
    onArtistClick: () -> Unit,
    compactSpacing: Boolean,
    showEmbeddedPlaybackConsole: Boolean = true,
    consoleMetrics: NowPlayingConsoleMetrics = if (compactSpacing) {
        NowPlayingConsoleMetrics.Wide
    } else {
        NowPlayingConsoleMetrics.Standard
    },
    moreMenuAnchorId: String = "now_playing_more_portrait",
    onOpenGoToMenu: ((Rect, String) -> Unit)? = null,
    goToMenuAnchorId: String = NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID,
    onHeroArtworkBoundsChanged: ((Rect) -> Unit)? = null,
    rootCoordinatesProvider: (() -> LayoutCoordinates?)? = null,
    onGoToAnchorBoundsChanged: ((Rect) -> Unit)? = null,
    hideArtworkForSubViewMorph: Boolean = false,
    hideArtworkForSubViewMorphProvider: (() -> Boolean)? = null,
    marqueeEnabled: Boolean = true,
    artworkHorizontalPadding: Dp = 0.dp,
    controlsHorizontalPadding: Dp = 0.dp,
    onArtworkClick: (() -> Unit)? = null,
    onQualityBadgeBoundsChanged: ((Rect) -> Unit)? = null,
    artworkShadowStrengthProvider: () -> Float = { 1f },
    loadOriginalArtwork: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val revealProvider = LocalMiniPlayerContentRevealProvider.current
    val heroArtworkVisibleProvider = LocalMiniPlayerHeroArtworkVisibleProvider.current
    val vibrantColors = remember(ambientColor, shadowColor) {
        resolveNowPlayingVibrantColors(
            ambientColor = ambientColor,
            backdropShadowLuminance = shadowColor.luminance(),
        )
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(if (compactSpacing) 4.dp else 16.dp))

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = artworkHorizontalPadding),
            contentAlignment = if (compactSpacing) Alignment.Center else Alignment.TopCenter,
        ) {
            val widthCap = if (compactSpacing) {
                minOf(maxWidth * 0.78f, 340.dp)
            } else {
                minOf(maxWidth, 440.dp)
            }
            val artworkSide = minOf(widthCap, maxHeight).coerceAtLeast(120.dp)
            val verticalSlack = (maxHeight - artworkSide).coerceAtLeast(0.dp)
            // Keep portrait artwork anchored cleanly below the top handle while extending visually
            // into the upper half of the screen and leaving balanced breathing room above title/artist.
            val topOffset = if (compactSpacing) {
                0.dp
            } else {
                (verticalSlack * 0.34f).coerceAtMost(26.dp)
            }

            val latestOnArtworkClick by rememberUpdatedState(onArtworkClick)
            val latestArtworkCoverId by rememberUpdatedState(currentSong?.coverArtId)
            AmNowPlayingArtwork(
                coverRequest = currentSong?.let { SubsonicCoverRequest.from(it, CoverArtTier.ORIGINAL) },
                loadPrimaryArtwork = loadOriginalArtwork,
                contentDescription = currentSong?.title,
                isPlaying = playbackState.isPlaying,
                shadowColor = shadowColor,
                expandProgress = expandProgress,
                shadowStrengthProvider = artworkShadowStrengthProvider,
                artworkFrameAlpha = {
                    // Overlap handoff strictly on the clipped artwork frame (NOT on the outer ambient
                    // shadow container) so the diffuse shadow ramps smoothly across expand [0.45..0.95]
                    // while the cover itself reveals underneath the shared morph layer on expand and
                    // hides atomically on collapse/drag to prevent double-cover ghosting.
                    val visibleForSheet = heroArtworkVisibleProvider?.invoke()
                        ?: PlayerSheetMotionMath.isHeroArtworkVisible(
                            progress = expandProgress(),
                            hideForSubViewMorph = false,
                        )
                    val hideForSubView = hideArtworkForSubViewMorphProvider?.invoke()
                        ?: hideArtworkForSubViewMorph
                    if (visibleForSheet && !hideForSubView) 1f else 0f
                },
                onArtworkFramePositioned = { coords ->
                    val steadyRect = computeSteadyStateBoundsInRoot(
                        targetCoords = coords,
                        containerRootCoords = rootCoordinatesProvider?.invoke(),
                        expandProgress = expandProgress(),
                    )
                    if (steadyRect != null) {
                        onHeroArtworkBoundsChanged?.invoke(steadyRect)
                    }
                },
                modifier = Modifier
                    .padding(top = topOffset)
                    .size(artworkSide)
                    .then(
                        if (onArtworkClick != null && !currentSong?.coverArtId.isNullOrBlank()) {
                            Modifier.pointerInput(currentSong.serverId, currentSong.id, currentSong.coverArtId) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        if (!latestArtworkCoverId.isNullOrBlank()) {
                                            latestOnArtworkClick?.invoke()
                                        }
                                    },
                                )
                            }
                        } else {
                            Modifier
                        },
                    )
                    .testTag("now_playing_artwork"),
            )
        }

        Spacer(modifier = Modifier.height(if (compactSpacing) 10.dp else 12.dp))

        if (showEmbeddedPlaybackConsole) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = controlsHorizontalPadding),
                verticalArrangement = Arrangement.spacedBy(consoleMetrics.trackInfoBottomGap),
            ) {
                NowPlayingTrackInfoRow(
                    currentSong = currentSong,
                    isStarred = playbackState.isCurrentSongStarred,
                    onToggleFavoriteCurrent = onToggleFavoriteCurrent,
                    onOpenMoreMenu = onOpenMoreMenu,
                    moreMenuAnchorId = moreMenuAnchorId,
                    onOpenGoToMenu = onOpenGoToMenu,
                    goToMenuAnchorId = goToMenuAnchorId,
                    onArtistClick = onArtistClick,
                    onGoToAnchorBoundsChanged = onGoToAnchorBoundsChanged,
                    artistColor = vibrantColors.artist,
                    marqueeEnabled = marqueeEnabled,
                    modifier = Modifier.graphicsLayer {
                        val t1 = computeRevealStage1(revealProvider())
                        alpha = PlayerSheetMotionMath.smoothstep(t1)
                        translationY = (1f - PlayerSheetMotionMath.easeOutCubic(t1)) * 14.dp.toPx()
                    },
                )

                NowPlayingPlaybackConsole(
                    currentSong = currentSong,
                    playbackState = playbackState,
                    mediaInfo = mediaInfo,
                    positionSource = positionSource,
                    volumeLevel = volumeLevel,
                    onSeekTo = onSeekTo,
                    onScrubInteraction = onScrubInteraction,
                    onVolumeChange = onVolumeChange,
                    onQualityBadgeClick = onQualityBadgeClick,
                    onQualityBadgeBoundsChanged = onQualityBadgeBoundsChanged,
                    onTogglePlayPause = onTogglePlayPause,
                    onSkipPrevious = onSkipPrevious,
                    onSkipNext = onSkipNext,
                    onSeekBy = onSeekBy,
                    ambientColor = ambientColor,
                    backdropShadowLuminance = shadowColor.luminance(),
                    metrics = consoleMetrics,
                    testTagPrefix = "now_playing",
                    modifier = Modifier.graphicsLayer {
                        val t2 = computeRevealStage2(revealProvider())
                        alpha = PlayerSheetMotionMath.smoothstep(t2)
                        translationY = (1f - PlayerSheetMotionMath.easeOutCubic(t2)) * 20.dp.toPx()
                    },
                )
            }
        } else {
            NowPlayingTrackInfoRow(
                currentSong = currentSong,
                isStarred = playbackState.isCurrentSongStarred,
                onToggleFavoriteCurrent = onToggleFavoriteCurrent,
                onOpenMoreMenu = onOpenMoreMenu,
                moreMenuAnchorId = moreMenuAnchorId,
                onOpenGoToMenu = onOpenGoToMenu,
                goToMenuAnchorId = goToMenuAnchorId,
                onArtistClick = onArtistClick,
                onGoToAnchorBoundsChanged = onGoToAnchorBoundsChanged,
                artistColor = vibrantColors.artist,
                marqueeEnabled = marqueeEnabled,
                modifier = Modifier
                    .padding(horizontal = controlsHorizontalPadding)
                    .padding(bottom = consoleMetrics.trackInfoBottomGap)
                    .graphicsLayer {
                        val t1 = computeRevealStage1(revealProvider())
                        alpha = PlayerSheetMotionMath.smoothstep(t1)
                        translationY = (1f - PlayerSheetMotionMath.easeOutCubic(t1)) * 14.dp.toPx()
                    },
            )
        }
    }
}

@Composable
private fun NowPlayingTrackInfoRow(
    currentSong: Song?,
    isStarred: Boolean,
    onToggleFavoriteCurrent: () -> Unit,
    onOpenMoreMenu: (Rect, String) -> Unit,
    moreMenuAnchorId: String,
    onOpenGoToMenu: ((Rect, String) -> Unit)?,
    goToMenuAnchorId: String,
    onArtistClick: () -> Unit,
    onGoToAnchorBoundsChanged: ((Rect) -> Unit)?,
    artistColor: Color = Color.White.copy(alpha = NOW_PLAYING_ARTIST_BASE_ALPHA),
    marqueeEnabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberAmHaptics()
    var favoriteBounceTick by remember { mutableIntStateOf(0) }
    val hasGoToTargets = remember(currentSong) {
        resolveGoToTargets(currentSong).hasAnyTarget
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Unified press+slide & quick-tap Liquid Menu trigger covering both song title and artist
        // name with borderless text-only press feedback (no capsule bloom or halo).
        val goToDesc = stringResource(R.string.player_a11y_go_to_album_or_artist)
        val notPlayingTitle = stringResource(R.string.player_not_playing)
        val selectSongHint = stringResource(R.string.player_select_song_hint)
        Column(
            modifier = Modifier
                .weight(1f)
                .onGloballyPositioned { coords ->
                    if (coords.isAttached && coords.size.width > 0 && coords.size.height > 0) {
                        onGoToAnchorBoundsChanged?.invoke(coords.boundsInRoot())
                    }
                }
                .semantics {
                    role = Role.Button
                    contentDescription = goToDesc
                }
                .liquidMenuTrigger(
                    enabled = hasGoToTargets,
                    isInScrollableContainer = false,
                    drawBuiltInBloom = false,
                    bloomLiftScale = NOW_PLAYING_GOTO_TEXT_PRESSED_SCALE,
                    pressedAlpha = NOW_PLAYING_GOTO_TEXT_PRESSED_ALPHA,
                    pressTransformOrigin = TransformOrigin(0f, 0.5f),
                    anchorId = goToMenuAnchorId,
                    onOpen = { bounds ->
                        if (onOpenGoToMenu != null) {
                            onOpenGoToMenu(bounds, goToMenuAnchorId)
                        } else {
                            onArtistClick()
                        }
                    },
                ),
        ) {
            val titleText = currentSong?.title ?: notPlayingTitle
            val artistText = currentSong?.displayArtist ?: selectSongHint
            MochiBlurCrossfade(
                targetState = titleText,
                transition = MochiBlurTransitions.Subtle,
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier.fillMaxWidth(),
            ) { animatedTitle ->
                val isCurrent = animatedTitle == titleText
                AmFadingMarqueeText(
                    text = animatedTitle,
                    style = AmTheme.typography.title2.copy(
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = Color.White,
                    edgeFadeWidth = 12.dp,
                    enabled = marqueeEnabled && isCurrent,
                    modifier = if (isCurrent) Modifier.testTag("now_playing_title") else Modifier,
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            MochiBlurCrossfade(
                targetState = artistText,
                transition = MochiBlurTransitions.Subtle,
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier.fillMaxWidth(),
            ) { animatedArtist ->
                val isCurrent = animatedArtist == artistText
                AmFadingMarqueeText(
                    text = animatedArtist,
                    style = AmTheme.typography.body.copy(
                        fontSize = 17.sp,
                        fontWeight = NOW_PLAYING_ARTIST_FONT_WEIGHT,
                    ),
                    color = artistColor,
                    edgeFadeWidth = 12.dp,
                    enabled = marqueeEnabled && isCurrent,
                    modifier = if (isCurrent) Modifier.testTag("now_playing_artist") else Modifier,
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NOW_PLAYING_CIRCLE_BUTTON_GAP),
        ) {
            Box(
                modifier = Modifier.mochiBounce(
                    trigger = favoriteBounceTick,
                    depth = 0.18f,
                ),
            ) {
                CircularArtworkPillButton(
                    icon = WeiloMochiIcons.star(selected = isStarred),
                    contentDescription = stringResource(
                        if (isStarred) R.string.player_a11y_unfavorite else R.string.player_a11y_favorite,
                    ),
                    tint = if (isStarred) Color.White else Color.White.copy(alpha = 0.92f),
                    activeBg = isStarred,
                    testTag = "now_playing_favorite",
                    onClick = {
                        haptics.tick()
                        favoriteBounceTick += 1
                        onToggleFavoriteCurrent()
                    },
                )
            }

            CircularArtworkMenuTriggerButton(
                contentDescription = stringResource(R.string.player_a11y_more_actions),
                testTag = "now_playing_more",
                anchorId = moreMenuAnchorId,
                enabled = currentSong != null,
                onOpenMenu = onOpenMoreMenu,
            )
        }
    }
}

/**
 * Unified playback console shared across portrait Controls / Lyrics / Queue sub-views and
 * wide-layout left pane: progress scrubber, transport controls, and system volume slider with
 * identical spacing and icon geometry across all states.
 */
@Composable
internal fun NowPlayingPlaybackConsole(
    currentSong: Song?,
    playbackState: PlaybackUiState,
    mediaInfo: PlayerMediaInfo,
    positionSource: PlaybackPositionSource?,
    volumeLevel: Float,
    onSeekTo: (Long) -> Unit,
    onScrubInteraction: () -> Unit = {},
    onVolumeChange: (Float) -> Unit,
    onQualityBadgeClick: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    modifier: Modifier = Modifier,
    onSeekBy: (Long) -> Unit = {},
    ambientColor: Color = Color(0xFF1D1E22),
    backdropShadowLuminance: Float = ambientColor.luminance(),
    metrics: NowPlayingConsoleMetrics = NowPlayingConsoleMetrics.Standard,
    testTagPrefix: String = "now_playing",
    onQualityBadgeBoundsChanged: ((Rect) -> Unit)? = null,
) {
    val vibrantColors = remember(ambientColor, backdropShadowLuminance) {
        resolveNowPlayingVibrantColors(
            ambientColor = ambientColor,
            backdropShadowLuminance = backdropShadowLuminance,
        )
    }
    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        NowPlayingProgressSection(
            currentSong = currentSong,
            playbackState = playbackState,
            mediaInfo = mediaInfo,
            positionSource = positionSource,
            onSeekTo = onSeekTo,
            onScrubInteraction = onScrubInteraction,
            onQualityBadgeClick = onQualityBadgeClick,
            onQualityBadgeBoundsChanged = onQualityBadgeBoundsChanged,
            vibrantColors = vibrantColors,
            testTagPrefix = testTagPrefix,
        )

        Spacer(modifier = Modifier.height(metrics.progressToTransportGap))

        NowPlayingTransportRow(
            isPlaying = playbackState.isPlaying,
            isPodcastEpisode = currentSong?.isPodcastEpisode == true,
            onSkipPrevious = onSkipPrevious,
            onTogglePlayPause = onTogglePlayPause,
            onSkipNext = onSkipNext,
            onSeekBy = onSeekBy,
            testTagPrefix = testTagPrefix,
        )

        Spacer(modifier = Modifier.height(metrics.transportToVolumeGap))

        NowPlayingVolumeRow(
            volumeLevel = volumeLevel,
            onVolumeChange = onVolumeChange,
            vibrantColors = vibrantColors,
            testTag = "${testTagPrefix}_volume_slider",
        )
    }
}

/**
 * Unified elastic volume slider row with flush-aligned compact low speaker and 3-wave high
 * speaker matching the reference Apple Music Now Playing layout.
 */
@Composable
internal fun NowPlayingVolumeRow(
    volumeLevel: Float,
    onVolumeChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    vibrantColors: NowPlayingVibrantColors = remember {
        resolveNowPlayingVibrantColors(Color(0xFF1D1E22))
    },
    testTag: String = "now_playing_volume_slider",
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(28.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = rememberVectorPainter(NowPlayingIcons.VolumeLow),
            contentDescription = stringResource(R.string.player_a11y_volume_down),
            colorFilter = ColorFilter.tint(vibrantColors.volumeLow),
            modifier = Modifier.size(width = 11.dp, height = 15.dp),
        )
        Spacer(modifier = Modifier.width(13.dp))
        AmElasticSlider(
            value = { volumeLevel },
            onValueChange = onVolumeChange,
            inactiveTrackHeight = 7.dp,
            activeTrackHeight = 12.dp,
            touchTargetHeight = 28.dp,
            modifier = Modifier
                .weight(1f)
                .testTag(testTag),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Image(
            painter = rememberVectorPainter(NowPlayingIcons.VolumeHigh),
            contentDescription = stringResource(R.string.player_a11y_volume_up),
            colorFilter = ColorFilter.tint(vibrantColors.volumeHigh),
            modifier = Modifier.size(width = 21.dp, height = 15.dp),
        )
    }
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
    val badgeShape = AmHardwareShapes.Badge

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
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${testTagPrefix}_scrubber"),
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(20.dp),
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
                val badgeModifier = Modifier
                    .fillMaxWidth(0.64f)
                    .wrapContentWidth()
                    .height(20.dp)
                    .onGloballyPositioned { coords ->
                        if (coords.isAttached && coords.size.width > 0 && coords.size.height > 0) {
                            onQualityBadgeBoundsChanged?.invoke(coords.boundsInRoot())
                        }
                    }
                    .testTag("${testTagPrefix}_quality_badge")
                    .liquidInteractiveGlass(
                        onClick = {
                            haptics.tick()
                            onQualityBadgeClick()
                        },
                        shape = badgeShape,
                        allowVerticalScrollYield = false,
                        role = Role.Button,
                        highlightColor = Color.White,
                        isLightSurface = false,
                    )
                    .then(
                        if (badgeSnapshot.isAtmos) {
                            // Apple Music-style borderless Dolby Atmos emblem without enclosing pill/frame.
                            Modifier.padding(horizontal = 4.dp)
                        } else {
                            Modifier
                                .clip(badgeShape)
                                .background(Color.White.copy(alpha = 0.13f), badgeShape)
                                .padding(horizontal = 7.dp)
                        },
                    )
                Box(
                    modifier = badgeModifier,
                    contentAlignment = Alignment.Center,
                ) {
                    MochiBlurCrossfade(
                        targetState = badgeSnapshot,
                        transition = MochiBlurTransitions.Subtle,
                        contentAlignment = Alignment.Center,
                    ) { snapshot ->
                        val snapshotTint = if (snapshot.isAtmos) {
                            Color.White.copy(alpha = 0.88f)
                        } else {
                            Color.White.copy(alpha = 0.78f)
                        }
                        when {
                            snapshot.isAtmos -> {
                                Image(
                                    painter = rememberVectorPainter(NowPlayingIcons.DolbyAtmosWordmark),
                                    contentDescription = snapshot.label.text,
                                    colorFilter = ColorFilter.tint(snapshotTint),
                                    modifier = Modifier
                                        .size(width = 88.5.dp, height = 12.5.dp)
                                        .offset(y = 1.dp),
                                )
                            }
                            snapshot.isLossless -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Image(
                                        painter = rememberVectorPainter(NowPlayingIcons.Lossless),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(snapshotTint),
                                        modifier = Modifier.size(width = 16.2.dp, height = 8.5.dp),
                                    )
                                    BasicText(
                                        text = snapshot.label,
                                        style = AmTheme.typography.badgeMicro.copy(
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            lineHeight = 13.sp,
                                            color = snapshotTint,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            else -> {
                                BasicText(
                                    text = snapshot.label,
                                    style = AmTheme.typography.badgeMicro.copy(
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        lineHeight = 13.sp,
                                        color = snapshotTint,
                                    ),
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

internal val NOW_PLAYING_TRANSPORT_BUTTON_SIZE: Dp = 68.dp
internal val NOW_PLAYING_TRANSPORT_SKIP_ICON_SIZE: Dp = 42.dp
internal val NOW_PLAYING_TRANSPORT_PLAY_PAUSE_ICON_SIZE: Dp = 48.dp

internal const val PODCAST_SKIP_BACK_MS: Long = -15_000L
internal const val PODCAST_SKIP_FORWARD_MS: Long = 30_000L

/**
 * Reusable transport bar with 3-triangle ribbon skip icons and reversible play/pause morph.
 * For podcast episodes (`isPodcastEpisode = true`), switches the side transport buttons to
 * Apple Podcasts-style `-15s` / `+30s` skip controls on tap while retaining long-press to skip
 * previous/next episode.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NowPlayingTransportRow(
    isPlaying: Boolean,
    onSkipPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    modifier: Modifier = Modifier,
    isPodcastEpisode: Boolean = false,
    onSeekBy: (Long) -> Unit = {},
    testTagPrefix: String = "now_playing",
) {
    val haptics = rememberAmHaptics()
    var prevClicks by remember { mutableIntStateOf(0) }
    var nextClicks by remember { mutableIntStateOf(0) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(NOW_PLAYING_TRANSPORT_BUTTON_SIZE),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isPodcastEpisode) {
            PodcastSkipTransportButton(
                seconds = 15,
                forward = false,
                contentDescription = stringResource(R.string.player_a11y_skip_back_15_podcast),
                testTag = "${testTagPrefix}_skip_back_15",
                onClick = {
                    haptics.tick()
                    onSeekBy(PODCAST_SKIP_BACK_MS)
                },
                onLongClick = {
                    haptics.tick()
                    onSkipPrevious()
                },
            )
        } else {
            TransportSpringContainer(
                contentDescription = stringResource(R.string.player_a11y_previous_track),
                testTag = "${testTagPrefix}_prev",
                onClick = {
                    haptics.tick()
                    prevClicks += 1
                    onSkipPrevious()
                },
            ) {
                AmSkipRibbonIcon(
                    forward = false,
                    triggerCount = prevClicks,
                    size = NOW_PLAYING_TRANSPORT_SKIP_ICON_SIZE,
                    tint = Color.White,
                    contentDescription = null,
                    triangleIcon = NowPlayingIcons.SkipTriangle,
                    spacingFraction = NowPlayingIcons.SKIP_RIBBON_SPACING_FRACTION,
                )
            }
        }

        TransportSpringContainer(
            contentDescription = stringResource(
                if (isPlaying) R.string.player_a11y_pause else R.string.player_a11y_play,
            ),
            testTag = "${testTagPrefix}_play_pause",
            onClick = {
                haptics.tick()
                onTogglePlayPause()
            },
        ) {
            AmPlayPauseMorphIcon(
                isPlaying = isPlaying,
                size = NOW_PLAYING_TRANSPORT_PLAY_PAUSE_ICON_SIZE,
                tint = Color.White,
                contentDescription = null,
                playIcon = NowPlayingIcons.Play,
                pauseIcon = NowPlayingIcons.Pause,
            )
        }

        if (isPodcastEpisode) {
            PodcastSkipTransportButton(
                seconds = 30,
                forward = true,
                contentDescription = stringResource(R.string.player_a11y_skip_forward_30_podcast),
                testTag = "${testTagPrefix}_skip_forward_30",
                onClick = {
                    haptics.tick()
                    onSeekBy(PODCAST_SKIP_FORWARD_MS)
                },
                onLongClick = {
                    haptics.tick()
                    onSkipNext()
                },
            )
        } else {
            TransportSpringContainer(
                contentDescription = stringResource(R.string.player_a11y_next_track),
                testTag = "${testTagPrefix}_next",
                onClick = {
                    haptics.tick()
                    nextClicks += 1
                    onSkipNext()
                },
            ) {
                AmSkipRibbonIcon(
                    forward = true,
                    triggerCount = nextClicks,
                    size = NOW_PLAYING_TRANSPORT_SKIP_ICON_SIZE,
                    tint = Color.White,
                    contentDescription = null,
                    triangleIcon = NowPlayingIcons.SkipTriangle,
                    spacingFraction = NowPlayingIcons.SKIP_RIBBON_SPACING_FRACTION,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PodcastSkipTransportButton(
    seconds: Int,
    forward: Boolean,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .size(NOW_PLAYING_TRANSPORT_BUTTON_SIZE)
            .testTag(testTag)
            .semantics {
                this.role = Role.Button
                this.contentDescription = contentDescription
            }
            .clip(CircleShape)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(38.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(
                    if (forward) {
                        NowPlayingIcons.SkipForwardCircularArrow
                    } else {
                        NowPlayingIcons.SkipBackCircularArrow
                    },
                ),
                contentDescription = null,
                colorFilter = ColorFilter.tint(Color.White),
                modifier = Modifier.size(36.dp),
            )
            Text(
                text = seconds.toString(),
                style = AmTheme.typography.badgeMicro.tabularNumbers.copy(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = Color.White,
                modifier = Modifier.offset(y = 2.dp),
            )
        }
    }
}

@Composable
private fun TransportSpringContainer(
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(NOW_PLAYING_TRANSPORT_BUTTON_SIZE)
            .testTag(testTag)
            .liquidInteractiveGlass(
                onClick = onClick,
                shape = CircleShape,
                allowVerticalScrollYield = false,
                role = Role.Button,
                highlightColor = Color.White,
                isLightSurface = false,
                contentDescription = contentDescription,
            )
            .clip(CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}
