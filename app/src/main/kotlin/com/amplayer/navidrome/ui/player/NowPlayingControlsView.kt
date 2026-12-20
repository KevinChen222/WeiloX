package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as colorLerp
import androidx.compose.ui.graphics.luminance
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmElasticSlider
import com.amplayer.navidrome.core.designsystem.components.AmFadingMarqueeText
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingArtwork
import com.amplayer.navidrome.core.designsystem.components.AmVolumeHighIcon
import com.amplayer.navidrome.core.designsystem.components.AmVolumeLowIcon
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerContentRevealProvider
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerHeroArtworkVisibleProvider
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.ui.PlayerSheetMotionMath
import ui.feice.mochi.effect.content.MochiBlurCrossfade
import ui.feice.mochi.effect.content.MochiBlurTransitions
import ui.feice.mochi.effect.content.mochiBounce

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
    val qualityBadgeAlpha: Float,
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
    val qualityBadgeAlpha = lerp(0.72f, 0.78f, brightT)
    val volumeLowAlpha = lerp(0.66f, 0.78f, brightT)
    val volumeHighAlpha = lerp(0.76f, 0.86f, brightT)
    return NowPlayingVibrantColors(
        artist = vibrantTint.copy(alpha = artistAlpha),
        timestampBase = vibrantTint,
        timestampRestAlpha = timestampRestAlpha,
        timestampScrubAlpha = 0.92f,
        qualityBadgeAlpha = qualityBadgeAlpha,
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
    onLongPressFavorite: ((Rect?) -> Unit)? = null,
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
                    onLongPressFavorite = onLongPressFavorite,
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
                onLongPressFavorite = onLongPressFavorite,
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
    onLongPressFavorite: ((Rect?) -> Unit)?,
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
            var favoriteButtonRect by remember { mutableStateOf<Rect?>(null) }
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
                    onLongPress = onLongPressFavorite?.let { openRating ->
                        {
                            haptics.longPress()
                            favoriteBounceTick += 1
                            openRating(favoriteButtonRect)
                        }
                    },
                    onBoundsChanged = if (onLongPressFavorite != null) {
                        { rect -> favoriteButtonRect = rect }
                    } else {
                        null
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
        AmVolumeLowIcon(
            volumeProvider = { volumeLevel },
            tint = vibrantColors.volumeLow,
            contentDescription = stringResource(R.string.player_a11y_volume_down),
            modifier = Modifier.size(width = 14.dp, height = 18.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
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
        AmVolumeHighIcon(
            volumeProvider = { volumeLevel },
            tint = vibrantColors.volumeHigh,
            contentDescription = stringResource(R.string.player_a11y_volume_up),
            modifier = Modifier.size(width = 24.dp, height = 18.dp),
        )
    }
}
