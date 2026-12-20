package com.amplayer.navidrome.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.lyrics.ui.LyricsControlsAutoHideMath
import com.amplayer.navidrome.core.lyrics.ui.LyricsControlsAutoHideState
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.lyrics.ui.NowPlayingLyricsSlot
import com.amplayer.navidrome.core.lyrics.ui.PositionProvider
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerContentRevealProvider
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerHeroArtworkVisibleProvider
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.ui.AmbientArtworkState
import com.amplayer.navidrome.ui.PlayerSheetMotionMath
import kotlin.math.abs

/**
 * Portrait Now Playing stage hosting the shared-element artwork morph between Controls and
 * Compact Header + Detail Panel Stack (Queue / Live Lyrics / Podcast Show Notes), plus the
 * unified persistent bottom playback console and bottom dock.
 */
@Composable
internal fun NowPlayingPortraitStage(
    currentSong: Song?,
    playbackState: PlaybackUiState,
    playbackSettings: PlaybackSettings,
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
    eqState: EqualizerState,
    hasActiveSleepTimer: Boolean,
    showExtrasSheet: Boolean,
    showHifiDspSheet: Boolean,
    subView: NowPlayingSubView,
    activeDetailTargetPanel: NowPlayingDetailSwitchMath.Panel,
    detailProgress: Animatable<Float, AnimationVector1D>,
    detailPanelProgressProvider: () -> Float,
    controlsFadeShiftProvider: () -> Float,
    lyricsControlsState: LyricsControlsAutoHideState,
    lyricsControlsShown: Boolean,
    compactHeaderArtRect: Rect?,
    rootCoordinatesProvider: () -> LayoutCoordinates?,
    transportActions: NowPlayingTransportActions,
    lyricsActions: NowPlayingLyricsActions,
    morphCallbacks: NowPlayingMorphCallbacks,
    onSubViewChange: (NowPlayingSubView) -> Unit,
    onCompactHeaderArtRectChanged: (Rect) -> Unit,
    onControlsGoToAnchorRectChanged: (Rect) -> Unit,
    onCompactGoToAnchorRectChanged: (Rect) -> Unit,
    onQualityBadgeAnchorRectChanged: (Rect) -> Unit,
    onExtrasAnchorRectChanged: (Rect) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onOpenQualityDialog: () -> Unit,
    onOpenExtrasSheet: () -> Unit,
    onOpenArtworkViewer: () -> Unit,
    onOpenMoreMenu: (Rect, String) -> Unit,
    onLongPressFavorite: ((Rect?) -> Unit)? = null,
    onOpenGoToMenu: (Rect?, Boolean, String) -> Unit,
    onOpenGoToSheet: (Boolean) -> Unit,
    onLyricsControlsInteraction: () -> Unit,
    onActiveLyricsLineIndexChanged: (Int) -> Unit,
    onOpenShareSheet: (Int?) -> Unit,
    renderQueuePanel: @Composable (Modifier) -> Unit,
    preferredHighRefreshRateHz: Float = 120f,
    onLyricsHighRefreshMotionChanged: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val motionConfig = LocalAmMotionConfig.current
    val density = LocalDensity.current
    val haptics = rememberAmHaptics()
    val revealProvider = LocalMiniPlayerContentRevealProvider.current
    val heroArtworkVisibleProvider = LocalMiniPlayerHeroArtworkVisibleProvider.current

    var controlsHeroRect by remember { mutableStateOf<Rect?>(null) }
    var stageOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var lyricsViewportTopInRoot by remember { mutableStateOf<Float?>(null) }
    var lastMeasuredLyricsScrubberTopInRoot by remember { mutableStateOf<Float?>(null) }

    val canMorphArtwork = controlsHeroRect != null && compactHeaderArtRect != null
    val isMorphingArtworkProvider: () -> Boolean = remember(detailProgress, canMorphArtwork) {
        {
            canMorphArtwork &&
                NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(detailProgress.value)
        }
    }
    val isMorphingArtwork by remember(isMorphingArtworkProvider) {
        derivedStateOf { isMorphingArtworkProvider() }
    }
    val isMorphMounted by remember(detailProgress, canMorphArtwork, subView) {
        derivedStateOf {
            canMorphArtwork &&
                NowPlayingSubViewCoverShadowMath.shouldMountMorphLayers(
                    detailProgress = detailProgress.value,
                    isTargetControls = subView == NowPlayingSubView.CONTROLS,
                    isAnimating = detailProgress.isRunning,
                )
        }
    }
    val showControlsLayer by remember(detailProgress, subView) {
        derivedStateOf {
            detailProgress.value < 0.99998f || subView == NowPlayingSubView.CONTROLS
        }
    }
    val showDetailLayer by remember(detailProgress, subView) {
        derivedStateOf {
            detailProgress.value > 0.00002f || subView != NowPlayingSubView.CONTROLS
        }
    }
    val isClosingDetailToControls = subView == NowPlayingSubView.CONTROLS
    val coverProgressProvider: () -> Float = remember(detailProgress) {
        { NowPlayingSubViewCoverShadowMath.coverProgressFromDetailProgress(detailProgress.value) }
    }
    val visibleForSheetProvider: () -> Boolean = remember(heroArtworkVisibleProvider, expandProgress) {
        {
            heroArtworkVisibleProvider?.invoke()
                ?: PlayerSheetMotionMath.isHeroArtworkVisible(
                    progress = expandProgress(),
                    hideForSubViewMorph = false,
                )
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                stageOriginInRoot = coords.positionInRoot()
            },
    ) {
        val consoleMetrics = remember(maxHeight) {
            NowPlayingConsoleMetrics.forPortraitStageHeight(maxHeight)
        }
        if (showControlsLayer) {
            NowPlayingControlsView(
                currentSong = currentSong,
                playbackState = playbackState,
                mediaInfo = mediaInfo,
                shadowColor = ambient.palette.artworkShadowColor,
                ambientColor = ambient.palette.fluidAnchors.firstOrNull()
                    ?: ambient.palette.artworkShadowColor,
                expandProgress = expandProgress,
                positionSource = positionSource,
                volumeLevel = volumeLevel,
                onSeekTo = transportActions.onSeekTo,
                onVolumeChange = onVolumeChange,
                onQualityBadgeClick = onOpenQualityDialog,
                onTogglePlayPause = transportActions.onTogglePlayPause,
                onSkipPrevious = transportActions.onSkipPrevious,
                onSkipNext = transportActions.onSkipNext,
                onSeekBy = transportActions.onSeekBy,
                onToggleFavoriteCurrent = transportActions.onToggleFavoriteCurrent,
                onLongPressFavorite = onLongPressFavorite,
                onOpenMoreMenu = onOpenMoreMenu,
                onOpenGoToMenu = { bounds, anchorId -> onOpenGoToMenu(bounds, false, anchorId) },
                goToMenuAnchorId = NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID,
                onArtistClick = { onOpenGoToSheet(false) },
                compactSpacing = false,
                showEmbeddedPlaybackConsole = false,
                consoleMetrics = consoleMetrics,
                moreMenuAnchorId = "now_playing_more_portrait",
                onHeroArtworkBoundsChanged = { rect ->
                    controlsHeroRect = rect
                    morphCallbacks.onHeroArtworkBoundsChanged?.invoke(rect)
                },
                rootCoordinatesProvider = rootCoordinatesProvider,
                onGoToAnchorBoundsChanged = onControlsGoToAnchorRectChanged,
                hideArtworkForSubViewMorphProvider = isMorphingArtworkProvider,
                loadOriginalArtwork = isMorphSettled && subView == NowPlayingSubView.CONTROLS,
                marqueeEnabled = isMorphSettled && !isMenuBackdropActive,
                artworkHorizontalPadding = NOW_PLAYING_ARTWORK_HORIZONTAL_PADDING,
                controlsHorizontalPadding = NOW_PLAYING_HORIZONTAL_PADDING,
                onArtworkClick = onOpenArtworkViewer,
                artworkShadowStrengthProvider = {
                    NowPlayingSubViewCoverShadowMath.computeShadowProgress(coverProgressProvider())
                },
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(if (isClosingDetailToControls) 2f else 1f)
                    .padding(bottom = consoleMetrics.reservedHeight)
                    .graphicsLayer {
                        alpha = NowPlayingSubViewCoverShadowMath.computeControlsChromeAlpha(
                            coverProgressProvider(),
                        )
                    },
            )
        }

        if (showDetailLayer) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(if (isClosingDetailToControls) 0f else 2f),
            ) {
                NowPlayingCompactHeader(
                    currentSong = currentSong,
                    isStarred = playbackState.isCurrentSongStarred,
                    onReturnToControls = {
                        haptics.tick()
                        onSubViewChange(NowPlayingSubView.CONTROLS)
                    },
                    onToggleFavorite = transportActions.onToggleFavoriteCurrent,
                    onLongPressFavorite = onLongPressFavorite,
                    onOpenMore = onOpenMoreMenu,
                    onOpenGoToSheet = { onOpenGoToSheet(true) },
                    onOpenGoToMenu = { bounds, anchorId -> onOpenGoToMenu(bounds, true, anchorId) },
                    goToMenuAnchorId = NOW_PLAYING_COMPACT_GOTO_ANCHOR_ID,
                    onGoToAnchorBoundsChanged = onCompactGoToAnchorRectChanged,
                    hideArtworkForMorph = isMorphingArtwork,
                    expandProgress = expandProgress,
                    rootCoordinatesProvider = rootCoordinatesProvider,
                    onArtworkBoundsChanged = { rect ->
                        onCompactHeaderArtRectChanged(rect)
                        morphCallbacks.onCompactArtworkBoundsChanged?.invoke(rect)
                    },
                    modifier = Modifier
                        .padding(horizontal = NOW_PLAYING_HORIZONTAL_PADDING)
                        .graphicsLayer {
                            alpha = ((detailProgress.value - 0.08f) / 0.82f).coerceIn(0f, 1f)
                        },
                )

                Spacer(modifier = Modifier.height(10.dp))

                NowPlayingDetailPanelStack(
                    targetPanel = activeDetailTargetPanel,
                    detailProgressProvider = detailPanelProgressProvider,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .graphicsLayer {
                            val progress = detailProgress.value.coerceIn(0f, 1f)
                            val detailAlpha = ((progress - 0.08f) / 0.82f).coerceIn(0f, 1f)
                            val t1 = computeRevealStage1(revealProvider())
                            alpha = detailAlpha * PlayerSheetMotionMath.smoothstep(t1)
                            translationY = (1f - progress) * 72.dp.toPx() +
                                (1f - PlayerSheetMotionMath.easeOutCubic(t1)) * 14.dp.toPx()
                        },
                    queueContent = {
                        renderQueuePanel(
                            Modifier
                                .fillMaxSize()
                                .padding(horizontal = NOW_PLAYING_HORIZONTAL_PADDING)
                                .padding(bottom = consoleMetrics.reservedHeight),
                        )
                    },
                    lyricsContent = {
                        // Full-height Lyrics viewport behind the bottom controls overlay so
                        // hiding/revealing controls never shifts the active lyric line's Y.
                        // Use pointerInput (not clickable) so child semantics/testTags
                        // inside AppleMusicLyricsView are never merged or hidden.
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .onGloballyPositioned { coords ->
                                    lyricsViewportTopInRoot = coords.positionInRoot().y
                                }
                                .pointerInput(lyricsControlsState) {
                                    detectTapGestures(
                                        onTap = {
                                            if (!lyricsControlsState.controlsVisible) {
                                                lyricsControlsState.show()
                                            }
                                        },
                                    )
                                },
                        ) {
                            val portraitControlsFadeRange: (Float) -> ClosedFloatingPointRange<Float> =
                                { viewportHeightPx ->
                                    val fallbackTopPx = (viewportHeightPx - with(density) { consoleMetrics.reservedHeight.toPx() })
                                        .coerceAtLeast(0f)
                                    val measuredTopPx =
                                        if (lyricsViewportTopInRoot != null && lastMeasuredLyricsScrubberTopInRoot != null) {
                                            (lastMeasuredLyricsScrubberTopInRoot!! - lyricsViewportTopInRoot!!)
                                                .coerceIn(0f, viewportHeightPx)
                                        } else {
                                            fallbackTopPx
                                        }
                                    val entryTranslationYPx =
                                        (1f - detailProgress.value.coerceIn(0f, 1f)) *
                                            with(density) { 72.dp.toPx() }
                                    LyricsControlsAutoHideMath.appleMusicLyricsControlsFadeRange(
                                        viewportHeight = viewportHeightPx,
                                        shift = controlsFadeShiftProvider(),
                                        translationY = entryTranslationYPx,
                                        controlsTop = measuredTopPx,
                                    )
                                }
                            if (currentSong != null && shouldShowPodcastShowNotes(currentSong, lyricsState)) {
                                NowPlayingPodcastShowNotesView(
                                    song = currentSong,
                                    topPadding = 22.dp,
                                    bottomPadding = consoleMetrics.reservedHeight + 56.dp,
                                    topFadeHeight = 20.dp,
                                    bottomFadeHeight = 48.dp,
                                    controlsFadeRange = portraitControlsFadeRange,
                                    onLowerHalfTap = { lyricsControlsState.onLowerHalfTap() },
                                    onUserVerticalPreScroll = { deltaY ->
                                        lyricsControlsState.onUserVerticalPreScroll(deltaY)
                                    },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                NowPlayingLyricsSlot(
                                    lyricsState = lyricsState,
                                    isPlaying = playbackState.isPlaying,
                                    positionProvider = positionProvider,
                                    isExpandedLayout = false,
                                    showInternalBottomControls = false,
                                    isActive = isExpanded && subView == NowPlayingSubView.LYRICS,
                                    lyricTopOffset = 102.dp,
                                    topFadeHeight = 72.dp,
                                    bottomFadeHeight = 48.dp,
                                    controlsFadeRange = portraitControlsFadeRange,
                                    onLowerHalfTap = { lyricsControlsState.onLowerHalfTap() },
                                    onUserVerticalPreScroll = { deltaY ->
                                        lyricsControlsState.onUserVerticalPreScroll(deltaY)
                                    },
                                    onActiveLineIndexChanged = onActiveLyricsLineIndexChanged,
                                    showFloatingActionButtons = true,
                                    floatingActionBottomPadding = consoleMetrics.reservedHeight + 18.dp,
                                    floatingActionHorizontalPadding = NOW_PLAYING_HORIZONTAL_PADDING,
                                    emptyPlaceholderBottomPadding = consoleMetrics.reservedHeight,
                                    floatingControlsAlphaProvider = {
                                        LyricsControlsAutoHideMath.resolveFloatingControlsAlpha(
                                            controlsFadeShiftProvider(),
                                        )
                                    },
                                    onSeekTo = transportActions.onSeekTo,
                                    onToggleTranslation = {
                                        onLyricsControlsInteraction()
                                        lyricsActions.onToggleTranslation()
                                    },
                                    onToggleRomanization = {
                                        onLyricsControlsInteraction()
                                        lyricsActions.onToggleRomanization()
                                    },
                                    onAdjustOffsetMs = lyricsActions.onAdjustOffsetMs,
                                    onResetOffsetMs = lyricsActions.onResetOffsetMs,
                                    onRetryFetch = lyricsActions.onRetryFetch,
                                    onOpenShareSheet = onOpenShareSheet,
                                    preferredHighRefreshRateHz = preferredHighRefreshRateHz,
                                    onHighRefreshMotionChanged = onLyricsHighRefreshMotionChanged,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    },
                )
            }
        }

        if (isMorphMounted) {
            val heroRect = controlsHeroRect!!
            val compactRect = compactHeaderArtRect!!
            NowPlayingSubViewArtworkShadowLayer(
                coverProgressProvider = coverProgressProvider,
                expandProgressProvider = expandProgress,
                visibleForSheetProvider = visibleForSheetProvider,
                heroRect = heroRect,
                compactRect = compactRect,
                stageOriginInRoot = stageOriginInRoot,
                isPlaying = playbackState.isPlaying,
                shadowColor = ambient.palette.artworkShadowColor,
                isMorphingProvider = isMorphingArtworkProvider,
                modifier = Modifier.zIndex(if (isClosingDetailToControls) 1f else 0f),
            )
            NowPlayingSubViewArtworkCoverLayer(
                currentSong = currentSong,
                coverProgressProvider = coverProgressProvider,
                visibleForSheetProvider = visibleForSheetProvider,
                heroRect = heroRect,
                compactRect = compactRect,
                stageOriginInRoot = stageOriginInRoot,
                isPlaying = playbackState.isPlaying,
                isMorphingProvider = isMorphingArtworkProvider,
                modifier = Modifier.zIndex(3f),
            )
        }

        // Unified persistent bottom playback console + bottom dock across Controls,
        // Lyrics, and Queue: stays mounted in place with identical geometry/spacing
        // across all three states, and only auto-hides in Lyrics Focus Mode.
        AnimatedVisibility(
            visible = lyricsControlsShown,
            enter = slideInVertically(
                animationSpec = spring(
                    dampingRatio = 1f,
                    stiffness = motionConfig.effectiveStiffness(
                        LyricsControlsAutoHideMath.CONTROLS_FADE_SPRING_STIFFNESS_SHOW,
                    ),
                ),
            ) { it } + fadeIn(
                animationSpec = spring(
                    dampingRatio = 1f,
                    stiffness = motionConfig.effectiveStiffness(
                        LyricsControlsAutoHideMath.CONTROLS_FADE_SPRING_STIFFNESS_SHOW,
                    ),
                ),
            ),
            exit = slideOutVertically(
                animationSpec = spring(
                    dampingRatio = 1f,
                    stiffness = motionConfig.effectiveStiffness(220f),
                ),
            ) { it } + fadeOut(
                animationSpec = spring(
                    dampingRatio = 1f,
                    stiffness = motionConfig.effectiveStiffness(260f),
                ),
            ),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .zIndex(4f),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { coords ->
                            lastMeasuredLyricsScrubberTopInRoot = coords.positionInRoot().y
                        },
                ) {
                    NowPlayingPlaybackConsole(
                        currentSong = currentSong,
                        playbackState = playbackState,
                        mediaInfo = mediaInfo,
                        positionSource = positionSource,
                        volumeLevel = volumeLevel,
                        onSeekTo = transportActions.onSeekTo,
                        onScrubInteraction = onLyricsControlsInteraction,
                        onVolumeChange = { level ->
                            onLyricsControlsInteraction()
                            onVolumeChange(level)
                        },
                        onQualityBadgeClick = {
                            onLyricsControlsInteraction()
                            onOpenQualityDialog()
                        },
                        onQualityBadgeBoundsChanged = onQualityBadgeAnchorRectChanged,
                        onTogglePlayPause = {
                            onLyricsControlsInteraction()
                            transportActions.onTogglePlayPause()
                        },
                        onSkipPrevious = {
                            onLyricsControlsInteraction()
                            transportActions.onSkipPrevious()
                        },
                        onSkipNext = {
                            onLyricsControlsInteraction()
                            transportActions.onSkipNext()
                        },
                        onSeekBy = { deltaMs ->
                            onLyricsControlsInteraction()
                            transportActions.onSeekBy(deltaMs)
                        },
                        ambientColor = ambient.palette.fluidAnchors.firstOrNull()
                            ?: ambient.palette.artworkShadowColor,
                        backdropShadowLuminance = ambient.palette.artworkShadowColor.luminance(),
                        metrics = consoleMetrics,
                        testTagPrefix = "now_playing",
                        modifier = Modifier
                            .graphicsLayer {
                                val t2 = computeRevealStage2(revealProvider())
                                alpha = PlayerSheetMotionMath.smoothstep(t2)
                                translationY = (1f - PlayerSheetMotionMath.easeOutCubic(t2)) *
                                    20.dp.toPx()
                            }
                            .padding(horizontal = NOW_PLAYING_HORIZONTAL_PADDING),
                    )
                }

                Spacer(modifier = Modifier.height(consoleMetrics.volumeToDockGap))

                NowPlayingBottomDock(
                    subView = subView,
                    showExtrasSheet = showExtrasSheet || showHifiDspSheet,
                    hasActiveExtras = hasActiveSleepTimer || (!playbackSettings.directBypass && (
                        eqState.isEnabled ||
                            (playbackSettings.dspSettings.parametricEq.enabled &&
                                playbackSettings.dspSettings.parametricEq.bands.isNotEmpty()) ||
                            playbackSettings.dspSettings.crossfeed > 0.001f ||
                            abs(playbackSettings.dspSettings.balance) > 0.001f ||
                            playbackSettings.dspSettings.mono ||
                            playbackSettings.dspSettings.limiter.enabled ||
                            playbackSettings.dspSettings.dither == DitherMode.TPDF ||
                            abs(playbackState.playbackSpeed - 1.0f) > 0.02f ||
                            playbackSettings.isCrossfadeOrAutomixEnabled
                        )),
                    bottomPadding = consoleMetrics.dockBottomPadding,
                    onToggleLyrics = {
                        haptics.tick()
                        onLyricsControlsInteraction()
                        onSubViewChange(
                            if (subView == NowPlayingSubView.LYRICS) {
                                NowPlayingSubView.CONTROLS
                            } else {
                                NowPlayingSubView.LYRICS
                            },
                        )
                    },
                    onOpenExtras = {
                        haptics.tick()
                        onLyricsControlsInteraction()
                        onOpenExtrasSheet()
                    },
                    onExtrasAnchorBoundsChanged = onExtrasAnchorRectChanged,
                    onToggleQueue = {
                        haptics.tick()
                        onLyricsControlsInteraction()
                        onSubViewChange(
                            if (subView == NowPlayingSubView.QUEUE) {
                                NowPlayingSubView.CONTROLS
                            } else {
                                NowPlayingSubView.QUEUE
                            },
                        )
                    },
                    modifier = Modifier.graphicsLayer {
                        val t2 = computeRevealStage2(revealProvider())
                        alpha = PlayerSheetMotionMath.smoothstep(t2)
                        translationY = (1f - PlayerSheetMotionMath.easeOutCubic(t2)) * 20.dp.toPx()
                    },
                )
            }
        }
    }
}

@Composable
private fun NowPlayingBottomDock(
    subView: NowPlayingSubView,
    showExtrasSheet: Boolean,
    hasActiveExtras: Boolean,
    bottomPadding: Dp,
    onToggleLyrics: () -> Unit,
    onOpenExtras: () -> Unit,
    onToggleQueue: () -> Unit,
    onExtrasAnchorBoundsChanged: ((Rect) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 38.dp, end = 38.dp, bottom = bottomPadding),
        horizontalArrangement = Arrangement.SpaceAround,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LyricsBottomDockButton(
            active = subView == NowPlayingSubView.LYRICS,
            testTag = "now_playing_lyrics_btn",
            onClick = onToggleLyrics,
        )

        BottomDockIconButton(
            icon = NowPlayingIcons.AirPlayOutput,
            contentDescription = stringResource(R.string.player_a11y_output_and_audio_effects),
            active = showExtrasSheet || hasActiveExtras,
            testTag = "now_playing_extras_btn",
            onClick = onOpenExtras,
            modifier = Modifier.onGloballyPositioned { coords ->
                if (coords.isAttached && coords.size.width > 0 && coords.size.height > 0) {
                    onExtrasAnchorBoundsChanged?.invoke(coords.boundsInRoot())
                }
            },
        )

        BottomDockIconButton(
            icon = NowPlayingIcons.QueueList,
            contentDescription = stringResource(R.string.player_a11y_up_next_queue),
            active = subView == NowPlayingSubView.QUEUE,
            testTag = "now_playing_queue_btn",
            onClick = onToggleQueue,
        )
    }
}
