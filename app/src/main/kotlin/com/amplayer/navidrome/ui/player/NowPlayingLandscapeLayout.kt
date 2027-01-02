package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.lyrics.ui.NowPlayingLyricsSlot
import com.amplayer.navidrome.core.lyrics.ui.PositionProvider
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerContentRevealProvider
import com.amplayer.navidrome.ui.PlayerSheetMotionMath
import com.amplayer.navidrome.ui.artwork.LocalNowPlayingAnimatedHandoffProgress

/**
 * Wide / landscape split-pane Now Playing stage: left artwork + embedded playback console paired
 * with a right segmented Queue / Live Lyrics (or Podcast Show Notes) detail stack.
 */
@Composable
internal fun NowPlayingLandscapeLayout(
    mediaState: NowPlayingStageMediaState,
    chromeState: NowPlayingLandscapeChromeState,
    positionProvider: PositionProvider,
    positionSource: PlaybackPositionSource?,
    expandProgress: () -> Float,
    widePanelProgressProvider: () -> Float,
    rootCoordinatesProvider: () -> LayoutCoordinates?,
    transportActions: NowPlayingTransportActions,
    lyricsActions: NowPlayingLyricsActions,
    landscapeActions: NowPlayingLandscapeActions,
    renderQueuePanel: @Composable (Modifier, Dp) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberAmHaptics()
    val revealProvider = LocalMiniPlayerContentRevealProvider.current
    val animatedHandoffProvider = LocalNowPlayingAnimatedHandoffProgress.current
    val backdropLuminance = remember(mediaState.ambient.palette) {
        val anchorLum = mediaState.ambient.palette.fluidAnchors.firstOrNull()?.luminance() ?: 0f
        maxOf(mediaState.ambient.palette.artworkShadowColor.luminance(), anchorLum)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                val handoffProgress = animatedHandoffProvider?.invoke() ?: 0f
                val profile = NowPlayingLandscapeScrimMath.resolveProfile(
                    backdropLuminance = backdropLuminance,
                    handoffProgress = handoffProgress,
                )
                if (!profile.isActive) return@drawBehind
                drawRect(
                    brush = Brush.verticalGradient(
                        *NowPlayingLandscapeScrimMath.buildVerticalScrimStops(profile),
                        startY = 0f,
                        endY = size.height,
                    ),
                )
                drawRect(
                    brush = Brush.horizontalGradient(
                        *NowPlayingLandscapeScrimMath.buildHorizontalScrimStops(profile),
                        startX = 0f,
                        endX = size.width,
                    ),
                )
            }
            .padding(
                start = NOW_PLAYING_HORIZONTAL_PADDING,
                end = NOW_PLAYING_LANDSCAPE_OUTER_END_PADDING,
                top = 8.dp,
                bottom = 20.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(NOW_PLAYING_LANDSCAPE_OUTER_END_PADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NowPlayingControlsView(
            currentSong = mediaState.currentSong,
            playbackState = mediaState.playbackState,
            mediaInfo = mediaState.mediaInfo,
            expandProgress = expandProgress,
            positionSource = positionSource,
            volumeLevel = chromeState.volumeLevel,
            config = NowPlayingControlsConfig(
                shadowColor = mediaState.ambient.palette.artworkShadowColor,
                ambientColor = mediaState.ambient.palette.fluidAnchors.firstOrNull()
                    ?: mediaState.ambient.palette.artworkShadowColor,
                compactSpacing = true,
                showEmbeddedPlaybackConsole = true,
                moreMenuAnchorId = "now_playing_more_wide",
                marqueeEnabled = chromeState.isMorphSettled && !chromeState.isMenuBackdropActive,
                loadOriginalArtwork = chromeState.isMorphSettled,
            ),
            consoleActions = NowPlayingConsoleActions(
                onSeekTo = transportActions.onSeekTo,
                onVolumeChange = landscapeActions.onVolumeChange,
                onQualityBadgeClick = landscapeActions.onQualityBadgeClick,
                onQualityBadgeBoundsChanged = landscapeActions.onQualityBadgeBoundsChanged,
                onTogglePlayPause = transportActions.onTogglePlayPause,
                onSkipPrevious = transportActions.onSkipPrevious,
                onSkipNext = transportActions.onSkipNext,
                onSeekBy = transportActions.onSeekBy,
            ),
            chromeActions = NowPlayingControlsChromeActions(
                onToggleFavoriteCurrent = transportActions.onToggleFavoriteCurrent,
                onLongPressFavorite = landscapeActions.onLongPressFavorite,
                onOpenMoreMenu = landscapeActions.onOpenMoreMenu,
                onOpenGoToMenu = { bounds, anchorId -> landscapeActions.onOpenGoToMenu(bounds, false, anchorId) },
                onArtistClick = { landscapeActions.onOpenGoToSheet(false) },
                onHeroArtworkBoundsChanged = landscapeActions.onHeroArtworkBoundsChanged,
                onGoToAnchorBoundsChanged = landscapeActions.onGoToAnchorBoundsChanged,
                onArtworkClick = landscapeActions.onArtworkClick,
            ),
            rootCoordinatesProvider = rootCoordinatesProvider,
            modifier = Modifier
                .weight(0.46f)
                .fillMaxHeight(),
        )

        Column(
            modifier = Modifier
                .weight(0.54f)
                .fillMaxHeight()
                .graphicsLayer {
                    val t2 = computeRevealStage2(revealProvider())
                    alpha = PlayerSheetMotionMath.smoothstep(t2)
                    translationY = (1f - PlayerSheetMotionMath.easeOutCubic(t2)) * 20.dp.toPx()
                },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val showNotesActive = shouldShowPodcastShowNotes(mediaState.currentSong, mediaState.lyricsState)
            val queueTabLabel = stringResource(R.string.player_wide_tab_queue)
            val liveLyricsTabLabel = stringResource(R.string.player_wide_tab_lyrics)
            val showNotesTabLabel = stringResource(R.string.podcast_show_notes_title)
            val widePanelTabLabels = remember(
                showNotesActive,
                queueTabLabel,
                liveLyricsTabLabel,
                showNotesTabLabel,
            ) {
                listOf(queueTabLabel, if (showNotesActive) showNotesTabLabel else liveLyricsTabLabel)
            }
            val lyricsSegmentLabel = if (showNotesActive) showNotesTabLabel else liveLyricsTabLabel
            Box(
                modifier = Modifier
                    .padding(horizontal = NOW_PLAYING_LANDSCAPE_QUEUE_HORIZONTAL_PADDING)
                    .width(220.dp),
            ) {
                WeiloMochiSegmentedControl(
                    items = widePanelTabLabels,
                    selectedIndex = if (chromeState.wideRightPanel == NowPlayingSubView.LYRICS) 1 else 0,
                    onSelect = { idx ->
                        haptics.tick()
                        landscapeActions.onSelectWideRightPanel(
                            if (idx == 1) NowPlayingSubView.LYRICS else NowPlayingSubView.QUEUE,
                        )
                    },
                    onDarkGlass = true,
                    height = 36.dp,
                    optionTestTag = { idx ->
                        if (idx == 1) "now_playing_lyrics_btn" else "now_playing_queue_btn"
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(modifier = Modifier.matchParentSize()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .automationTarget(
                                id = "player.queue_button",
                                type = AutomationTargetType.BUTTON,
                                label = queueTabLabel,
                                enabled = chromeState.isExpanded,
                                selected = chromeState.wideRightPanel == NowPlayingSubView.QUEUE,
                                onClick = {
                                    haptics.tick()
                                    landscapeActions.onSelectWideRightPanel(NowPlayingSubView.QUEUE)
                                },
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .automationTarget(
                                id = "player.lyrics_button",
                                type = AutomationTargetType.BUTTON,
                                label = lyricsSegmentLabel,
                                enabled = chromeState.isExpanded,
                                selected = chromeState.wideRightPanel == NowPlayingSubView.LYRICS,
                                onClick = {
                                    haptics.tick()
                                    landscapeActions.onSelectWideRightPanel(NowPlayingSubView.LYRICS)
                                },
                            ),
                    )
                }
            }

            NowPlayingDetailPanelStack(
                targetPanel = chromeState.wideTargetPanel,
                detailProgressProvider = widePanelProgressProvider,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                queueContent = {
                    renderQueuePanel(
                        Modifier.fillMaxSize(),
                        NOW_PLAYING_LANDSCAPE_QUEUE_HORIZONTAL_PADDING,
                    )
                },
                lyricsContent = {
                    val currentSong = mediaState.currentSong
                    if (currentSong != null && shouldShowPodcastShowNotes(currentSong, mediaState.lyricsState)) {
                        NowPlayingPodcastShowNotesView(
                            song = currentSong,
                            topPadding = 14.dp,
                            bottomPadding = 24.dp,
                            topFadeHeight = 12.dp,
                            bottomFadeHeight = 28.dp,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = NOW_PLAYING_LANDSCAPE_QUEUE_HORIZONTAL_PADDING),
                        )
                    } else {
                        val density = LocalDensity.current
                        val landscapeControlsFadeRange = remember(density) {
                            val fadeStartInsetPx = with(density) { 96.dp.toPx() }
                            val fadeEndInsetPx = with(density) { 52.dp.toPx() }
                            val rangeProvider: (Float) -> ClosedFloatingPointRange<Float> = { viewportHeightPx ->
                                val fadeEndPx = (viewportHeightPx - fadeEndInsetPx).coerceAtLeast(0f)
                                val fadeStartPx = (viewportHeightPx - fadeStartInsetPx).coerceIn(0f, fadeEndPx)
                                fadeStartPx..fadeEndPx
                            }
                            rangeProvider
                        }
                        NowPlayingLyricsSlot(
                            lyricsState = mediaState.lyricsState,
                            isPlaying = mediaState.playbackState.isPlaying,
                            positionProvider = positionProvider,
                            isExpandedLayout = true,
                            showInternalBottomControls = false,
                            isActive = chromeState.isExpanded &&
                                chromeState.wideTargetPanel == NowPlayingDetailSwitchMath.Panel.LYRICS,
                            bottomFadeHeight = 64.dp,
                            controlsFadeRange = landscapeControlsFadeRange,
                            floatingActionBottomPadding = 8.dp,
                            floatingActionHorizontalPadding = 4.dp,
                            onSeekTo = transportActions.onSeekTo,
                            onToggleTranslation = lyricsActions.onToggleTranslation,
                            onToggleRomanization = lyricsActions.onToggleRomanization,
                            onAdjustOffsetMs = lyricsActions.onAdjustOffsetMs,
                            onResetOffsetMs = lyricsActions.onResetOffsetMs,
                            onRetryFetch = lyricsActions.onRetryFetch,
                            onOpenShareSheet = landscapeActions.onOpenShareSheet,
                            preferredHighRefreshRateHz = chromeState.preferredHighRefreshRateHz,
                            onHighRefreshMotionChanged = landscapeActions.onLyricsHighRefreshMotionChanged,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = NOW_PLAYING_LANDSCAPE_QUEUE_HORIZONTAL_PADDING),
                        )
                    }
                },
            )
        }
    }
}
