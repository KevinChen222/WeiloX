package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.lyrics.ui.NowPlayingLyricsSlot
import com.amplayer.navidrome.core.lyrics.ui.PositionProvider
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerContentRevealProvider
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.ui.AmbientArtworkState
import com.amplayer.navidrome.ui.PlayerSheetMotionMath

/**
 * Wide / landscape split-pane Now Playing stage: left artwork + embedded playback console paired
 * with a right segmented Queue / Live Lyrics (or Podcast Show Notes) detail stack.
 */
@Composable
internal fun NowPlayingLandscapeLayout(
    currentSong: Song?,
    playbackState: PlaybackUiState,
    lyricsState: LyricsUiState,
    mediaInfo: PlayerMediaInfo,
    ambient: AmbientArtworkState,
    positionProvider: PositionProvider,
    positionSource: PlaybackPositionSource?,
    expandProgress: () -> Float,
    isExpanded: Boolean,
    isMorphSettled: Boolean,
    isMenuBackdropActive: Boolean,
    volumeLevel: Float,
    wideRightPanel: NowPlayingSubView,
    wideTargetPanel: NowPlayingDetailSwitchMath.Panel,
    widePanelProgressProvider: () -> Float,
    onSelectWideRightPanel: (NowPlayingSubView) -> Unit,
    transportActions: NowPlayingTransportActions,
    lyricsActions: NowPlayingLyricsActions,
    onVolumeChange: (Float) -> Unit,
    onQualityBadgeClick: () -> Unit,
    onQualityBadgeBoundsChanged: (Rect) -> Unit,
    onOpenMoreMenu: (Rect, String) -> Unit,
    onLongPressFavorite: ((Rect?) -> Unit)? = null,
    onOpenGoToMenu: (Rect?, Boolean, String) -> Unit,
    onOpenGoToSheet: (Boolean) -> Unit,
    onHeroArtworkBoundsChanged: ((Rect) -> Unit)?,
    rootCoordinatesProvider: () -> LayoutCoordinates?,
    onGoToAnchorBoundsChanged: (Rect) -> Unit,
    onArtworkClick: () -> Unit,
    onOpenShareSheet: (Int?) -> Unit,
    renderQueuePanel: @Composable (Modifier) -> Unit,
    preferredHighRefreshRateHz: Float = 120f,
    onLyricsHighRefreshMotionChanged: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberAmHaptics()
    val revealProvider = LocalMiniPlayerContentRevealProvider.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 28.dp, end = 28.dp, top = 8.dp, bottom = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(28.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NowPlayingControlsView(
            currentSong = currentSong,
            playbackState = playbackState,
            mediaInfo = mediaInfo,
            expandProgress = expandProgress,
            positionSource = positionSource,
            volumeLevel = volumeLevel,
            config = NowPlayingControlsConfig(
                shadowColor = ambient.palette.artworkShadowColor,
                ambientColor = ambient.palette.fluidAnchors.firstOrNull()
                    ?: ambient.palette.artworkShadowColor,
                compactSpacing = true,
                showEmbeddedPlaybackConsole = true,
                moreMenuAnchorId = "now_playing_more_wide",
                marqueeEnabled = isMorphSettled && !isMenuBackdropActive,
                loadOriginalArtwork = isMorphSettled,
            ),
            consoleActions = NowPlayingConsoleActions(
                onSeekTo = transportActions.onSeekTo,
                onVolumeChange = onVolumeChange,
                onQualityBadgeClick = onQualityBadgeClick,
                onQualityBadgeBoundsChanged = onQualityBadgeBoundsChanged,
                onTogglePlayPause = transportActions.onTogglePlayPause,
                onSkipPrevious = transportActions.onSkipPrevious,
                onSkipNext = transportActions.onSkipNext,
                onSeekBy = transportActions.onSeekBy,
            ),
            chromeActions = NowPlayingControlsChromeActions(
                onToggleFavoriteCurrent = transportActions.onToggleFavoriteCurrent,
                onLongPressFavorite = onLongPressFavorite,
                onOpenMoreMenu = onOpenMoreMenu,
                onOpenGoToMenu = { bounds, anchorId -> onOpenGoToMenu(bounds, false, anchorId) },
                onArtistClick = { onOpenGoToSheet(false) },
                onHeroArtworkBoundsChanged = onHeroArtworkBoundsChanged,
                onGoToAnchorBoundsChanged = onGoToAnchorBoundsChanged,
                onArtworkClick = onArtworkClick,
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
            val showNotesActive = shouldShowPodcastShowNotes(currentSong, lyricsState)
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
            WeiloMochiSegmentedControl(
                items = widePanelTabLabels,
                selectedIndex = if (wideRightPanel == NowPlayingSubView.LYRICS) 1 else 0,
                onSelect = { idx ->
                    haptics.tick()
                    onSelectWideRightPanel(
                        if (idx == 1) {
                            NowPlayingSubView.LYRICS
                        } else {
                            NowPlayingSubView.QUEUE
                        },
                    )
                },
                onDarkGlass = true,
                height = 36.dp,
                optionTestTag = { idx ->
                    if (idx == 1) "now_playing_lyrics_btn" else "now_playing_queue_btn"
                },
                modifier = Modifier.width(220.dp),
            )

            NowPlayingDetailPanelStack(
                targetPanel = wideTargetPanel,
                detailProgressProvider = widePanelProgressProvider,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                queueContent = {
                    renderQueuePanel(Modifier.fillMaxSize())
                },
                lyricsContent = {
                    if (currentSong != null && shouldShowPodcastShowNotes(currentSong, lyricsState)) {
                        NowPlayingPodcastShowNotesView(
                            song = currentSong,
                            topPadding = 14.dp,
                            bottomPadding = 24.dp,
                            topFadeHeight = 12.dp,
                            bottomFadeHeight = 28.dp,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        NowPlayingLyricsSlot(
                            lyricsState = lyricsState,
                            isPlaying = playbackState.isPlaying,
                            positionProvider = positionProvider,
                            isExpandedLayout = true,
                            showInternalBottomControls = false,
                            isActive = isExpanded &&
                                wideTargetPanel == NowPlayingDetailSwitchMath.Panel.LYRICS,
                            onSeekTo = transportActions.onSeekTo,
                            onToggleTranslation = lyricsActions.onToggleTranslation,
                            onToggleRomanization = lyricsActions.onToggleRomanization,
                            onAdjustOffsetMs = lyricsActions.onAdjustOffsetMs,
                            onResetOffsetMs = lyricsActions.onResetOffsetMs,
                            onRetryFetch = lyricsActions.onRetryFetch,
                            onOpenShareSheet = onOpenShareSheet,
                            preferredHighRefreshRateHz = preferredHighRefreshRateHz,
                            onHighRefreshMotionChanged = onLyricsHighRefreshMotionChanged,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                },
            )
        }
    }
}
