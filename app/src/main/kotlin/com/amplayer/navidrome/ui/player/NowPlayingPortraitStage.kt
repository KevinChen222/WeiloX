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
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.lyrics.ui.LocalLyricsDeferBackgroundPrewarm
import com.amplayer.navidrome.core.lyrics.ui.LyricsControlsAutoHideMath
import com.amplayer.navidrome.core.lyrics.ui.LyricsControlsAutoHideState
import com.amplayer.navidrome.core.lyrics.ui.NowPlayingLyricsSlot
import com.amplayer.navidrome.core.lyrics.ui.PositionProvider
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerContentRevealProvider
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerHeroArtworkVisibleProvider
import com.amplayer.navidrome.ui.PlayerSheetMotionMath
import com.amplayer.navidrome.ui.artwork.LocalNowPlayingAnimatedHandoffProgress
import com.amplayer.navidrome.ui.artwork.computeControlsDynamicChromeAlpha

/**
 * Portrait Now Playing stage hosting the shared-element artwork morph between Controls and
 * Compact Header + Detail Panel Stack (Queue / Live Lyrics / Podcast Show Notes), plus the
 * unified persistent bottom playback console and bottom dock.
 */
@Composable
internal fun NowPlayingPortraitStage(
    mediaState: NowPlayingStageMediaState,
    chromeState: NowPlayingPortraitChromeState,
    positionProvider: PositionProvider,
    positionSource: PlaybackPositionSource?,
    expandProgress: () -> Float,
    detailProgress: Animatable<Float, AnimationVector1D>,
    detailPanelProgressProvider: () -> Float,
    controlsFadeShiftProvider: () -> Float,
    lyricsControlsState: LyricsControlsAutoHideState,
    rootCoordinatesProvider: () -> LayoutCoordinates?,
    transportActions: NowPlayingTransportActions,
    lyricsActions: NowPlayingLyricsActions,
    stageActions: NowPlayingPortraitStageActions,
    renderQueuePanel: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    val motionConfig = LocalAmMotionConfig.current
    val density = LocalDensity.current
    val haptics = rememberAmHaptics()
    val revealProvider = LocalMiniPlayerContentRevealProvider.current
    val heroArtworkVisibleProvider = LocalMiniPlayerHeroArtworkVisibleProvider.current
    val animatedHandoffProvider = LocalNowPlayingAnimatedHandoffProgress.current

    var controlsHeroRect by remember { mutableStateOf<Rect?>(null) }
    var stageOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var lyricsViewportTopInRoot by remember { mutableStateOf<Float?>(null) }
    var lastMeasuredLyricsScrubberTopInRoot by remember { mutableStateOf<Float?>(null) }

    val canMorphArtwork = controlsHeroRect != null && chromeState.compactHeaderArtRect != null
    val hasDynamicArtworkProvider: () -> Boolean = remember(animatedHandoffProvider) {
        { (animatedHandoffProvider?.invoke() ?: 0f) > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD }
    }
    val isMorphingArtworkProvider: () -> Boolean = remember(detailProgress, canMorphArtwork) {
        { canMorphArtwork && NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(detailProgress.value) }
    }
    val hideCompactArtworkForMorphProvider: () -> Boolean = remember(detailProgress, canMorphArtwork, chromeState.compactHeaderArtRect, hasDynamicArtworkProvider) {
        { (canMorphArtwork || (hasDynamicArtworkProvider() && chromeState.compactHeaderArtRect != null)) && NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(detailProgress.value) }
    }
    val isMorphMounted by remember(detailProgress, canMorphArtwork, chromeState.subView, hasDynamicArtworkProvider) {
        derivedStateOf {
            NowPlayingSubViewStagingPolicy.shouldMountStaticMorphLayers(
                canMorphArtwork, hasDynamicArtworkProvider(), detailProgress.value, chromeState.subView == NowPlayingSubView.CONTROLS, detailProgress.isRunning,
            )
        }
    }
    val showControlsLayer by remember(detailProgress, chromeState.subView) { derivedStateOf { detailProgress.value < 0.99998f || chromeState.subView == NowPlayingSubView.CONTROLS } }
    val showDetailLayer by remember(detailProgress, chromeState.subView) { derivedStateOf { detailProgress.value > 0.00002f || chromeState.subView != NowPlayingSubView.CONTROLS } }
    val isLyricsBackgroundPrewarmDeferred by remember(detailProgress, chromeState.isMorphSettled) { derivedStateOf { isPortraitLyricsBackgroundPrewarmDeferred(chromeState.isMorphSettled, detailProgress.value) } }
    val isClosingDetailToControls = chromeState.subView == NowPlayingSubView.CONTROLS
    val isDetailPanelMounted = rememberPortraitDetailPanelMounted(showDetailLayer, isClosingDetailToControls, detailProgress, hasDynamicArtworkProvider)
    val coverProgressProvider: () -> Float = remember(detailProgress) {
        { NowPlayingSubViewCoverShadowMath.coverProgressFromDetailProgress(detailProgress.value) }
    }
    val visibleForSheetProvider: () -> Boolean = remember(heroArtworkVisibleProvider, expandProgress) {
        { heroArtworkVisibleProvider?.invoke() ?: PlayerSheetMotionMath.isHeroArtworkVisible(expandProgress(), false) }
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
        val stageAmbientColor = mediaState.ambient.palette.fluidAnchors.firstOrNull()
            ?: mediaState.ambient.palette.artworkShadowColor
        if (showControlsLayer) {
            NowPlayingControlsView(
                currentSong = mediaState.currentSong,
                playbackState = mediaState.playbackState,
                mediaInfo = mediaState.mediaInfo,
                expandProgress = expandProgress,
                positionSource = positionSource,
                volumeLevel = chromeState.volumeLevel,
                config = NowPlayingControlsConfig(
                    shadowColor = mediaState.ambient.palette.artworkShadowColor,
                    ambientColor = stageAmbientColor,
                    compactSpacing = false,
                    showEmbeddedPlaybackConsole = false,
                    consoleMetrics = consoleMetrics,
                    marqueeEnabled = chromeState.isMorphSettled && !chromeState.isMenuBackdropActive,
                    artworkHorizontalPadding = NOW_PLAYING_ARTWORK_HORIZONTAL_PADDING,
                    controlsHorizontalPadding = NOW_PLAYING_HORIZONTAL_PADDING,
                    loadOriginalArtwork = chromeState.isMorphSettled && chromeState.subView == NowPlayingSubView.CONTROLS,
                ),
                consoleActions = NowPlayingConsoleActions(
                    onSeekTo = transportActions.onSeekTo,
                    onVolumeChange = stageActions.onVolumeChange,
                    onQualityBadgeClick = stageActions.onOpenQualityDialog,
                    onTogglePlayPause = transportActions.onTogglePlayPause,
                    onSkipPrevious = transportActions.onSkipPrevious,
                    onSkipNext = transportActions.onSkipNext,
                    onSeekBy = transportActions.onSeekBy,
                ),
                chromeActions = NowPlayingControlsChromeActions(
                    onToggleFavoriteCurrent = transportActions.onToggleFavoriteCurrent,
                    onLongPressFavorite = stageActions.onLongPressFavorite,
                    onOpenMoreMenu = stageActions.onOpenMoreMenu,
                    onOpenGoToMenu = { bounds, anchorId -> stageActions.onOpenGoToMenu(bounds, false, anchorId) },
                    onArtistClick = { stageActions.onOpenGoToSheet(false) },
                    onHeroArtworkBoundsChanged = { rect ->
                        controlsHeroRect = rect
                        stageActions.onHeroArtworkBoundsChanged?.invoke(rect)
                    },
                    onGoToAnchorBoundsChanged = stageActions.onControlsGoToAnchorRectChanged,
                    onArtworkClick = stageActions.onOpenArtworkViewer,
                ),
                rootCoordinatesProvider = rootCoordinatesProvider,
                hideArtworkForSubViewMorphProvider = isMorphingArtworkProvider,
                artworkShadowStrengthProvider = {
                    NowPlayingSubViewCoverShadowMath.computeShadowProgress(coverProgressProvider())
                },
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(if (isClosingDetailToControls) 2f else 1f)
                    .padding(bottom = consoleMetrics.reservedHeight)
                    .graphicsLayer {
                        val staticAlpha = NowPlayingSubViewCoverShadowMath.computeControlsChromeAlpha(coverProgressProvider())
                        val dynamicBlend = animatedHandoffProvider?.invoke() ?: 0f
                        if (dynamicBlend > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD) {
                            val blendT = AnimatedArtworkTransitionMath.smoothstep(dynamicBlend)
                            val dynamicAlpha = computeControlsDynamicChromeAlpha(detailProgress.value, isClosingDetailToControls)
                            alpha = lerp(staticAlpha, dynamicAlpha, blendT)
                            translationY = (1f - dynamicAlpha) * blendT *
                                (if (isClosingDetailToControls) 14.dp.toPx() else -12.dp.toPx())
                        } else {
                            alpha = staticAlpha
                            translationY = 0f
                        }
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
                    currentSong = mediaState.currentSong,
                    isStarred = mediaState.playbackState.isCurrentSongStarred,
                    onReturnToControls = {
                        haptics.tick()
                        stageActions.onSubViewChange(NowPlayingSubView.CONTROLS)
                    },
                    onToggleFavorite = transportActions.onToggleFavoriteCurrent,
                    onLongPressFavorite = stageActions.onLongPressFavorite,
                    onOpenMore = stageActions.onOpenMoreMenu,
                    onOpenGoToSheet = { stageActions.onOpenGoToSheet(true) },
                    onOpenGoToMenu = { bounds, anchorId -> stageActions.onOpenGoToMenu(bounds, true, anchorId) },
                    goToMenuAnchorId = NOW_PLAYING_COMPACT_GOTO_ANCHOR_ID,
                    onGoToAnchorBoundsChanged = stageActions.onCompactGoToAnchorRectChanged,
                    hideArtworkForMorphProvider = hideCompactArtworkForMorphProvider,
                    expandProgress = expandProgress,
                    rootCoordinatesProvider = rootCoordinatesProvider,
                    onArtworkBoundsChanged = { rect ->
                        stageActions.onCompactHeaderArtRectChanged(rect)
                        stageActions.onCompactArtworkBoundsChanged?.invoke(rect)
                    },
                    modifier = Modifier
                        .padding(horizontal = NOW_PLAYING_HORIZONTAL_PADDING)
                        .graphicsLayer {
                            alpha = computeDetailPanelContentAlpha(detailProgress.value, animatedHandoffProvider?.invoke() ?: 0f, isClosingDetailToControls)
                        },
                )

                Spacer(modifier = Modifier.height(10.dp))

                if (isDetailPanelMounted) {
                    NowPlayingDetailPanelStack(
                        targetPanel = chromeState.activeDetailTargetPanel,
                        detailProgressProvider = detailPanelProgressProvider,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .graphicsLayer {
                                val progress = detailProgress.value.coerceIn(0f, 1f)
                                val detailAlpha = computeDetailPanelContentAlpha(progress, animatedHandoffProvider?.invoke() ?: 0f, isClosingDetailToControls)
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
                                val currentSong = mediaState.currentSong
                                if (currentSong != null && shouldShowPodcastShowNotes(currentSong, mediaState.lyricsState)) {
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
                                    CompositionLocalProvider(LocalLyricsDeferBackgroundPrewarm provides isLyricsBackgroundPrewarmDeferred) {
                                        NowPlayingLyricsSlot(
                                            lyricsState = resolvePortraitMorphLyricsState(mediaState.lyricsState, chromeState.isMorphSettled, isLyricsBackgroundPrewarmDeferred),
                                            isPlaying = mediaState.playbackState.isPlaying,
                                            positionProvider = positionProvider,
                                            isExpandedLayout = false,
                                            showInternalBottomControls = false,
                                            isActive = resolvePortraitLyricsSlotActive(chromeState.isExpanded, chromeState.isMorphSettled, chromeState.subView),
                                            lyricTopOffset = 102.dp,
                                            topFadeHeight = 72.dp,
                                            bottomFadeHeight = 48.dp,
                                            controlsFadeRange = portraitControlsFadeRange,
                                            onLowerHalfTap = { lyricsControlsState.onLowerHalfTap() },
                                            onUserVerticalPreScroll = { deltaY -> lyricsControlsState.onUserVerticalPreScroll(deltaY) },
                                            onActiveLineIndexChanged = stageActions.onActiveLyricsLineIndexChanged,
                                            showFloatingActionButtons = true,
                                            floatingActionBottomPadding = consoleMetrics.reservedHeight + 18.dp,
                                            floatingActionHorizontalPadding = NOW_PLAYING_HORIZONTAL_PADDING,
                                            emptyPlaceholderBottomPadding = consoleMetrics.reservedHeight,
                                            floatingControlsAlphaProvider = { LyricsControlsAutoHideMath.resolveFloatingControlsAlpha(controlsFadeShiftProvider()) },
                                            onSeekTo = transportActions.onSeekTo,
                                            onToggleTranslation = { lyricsControlsState.show(); stageActions.onLyricsControlsInteraction(); lyricsActions.onToggleTranslation() },
                                            onToggleRomanization = {
                                                lyricsControlsState.show(); stageActions.onLyricsControlsInteraction(); lyricsActions.onToggleRomanization()
                                            },
                                            onAdjustOffsetMs = lyricsActions.onAdjustOffsetMs,
                                            onResetOffsetMs = lyricsActions.onResetOffsetMs,
                                            onRetryFetch = lyricsActions.onRetryFetch,
                                            onOpenShareSheet = stageActions.onOpenShareSheet,
                                            preferredHighRefreshRateHz = chromeState.preferredHighRefreshRateHz,
                                            onHighRefreshMotionChanged = stageActions.onLyricsHighRefreshMotionChanged,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                }
                            }
                        },
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f).fillMaxWidth())
                }
            }
        }

        if (isMorphMounted) {
            val heroRect = controlsHeroRect!!
            val compactRect = chromeState.compactHeaderArtRect!!
            NowPlayingSubViewArtworkShadowLayer(
                coverProgressProvider = coverProgressProvider,
                expandProgressProvider = expandProgress,
                visibleForSheetProvider = visibleForSheetProvider,
                heroRect = heroRect,
                compactRect = compactRect,
                stageOriginInRoot = stageOriginInRoot,
                isPlaying = mediaState.playbackState.isPlaying,
                shadowColor = mediaState.ambient.palette.artworkShadowColor,
                isMorphingProvider = isMorphingArtworkProvider,
                modifier = Modifier.zIndex(if (isClosingDetailToControls) 1f else 0f),
            )
            NowPlayingSubViewArtworkCoverLayer(
                currentSong = mediaState.currentSong,
                coverProgressProvider = coverProgressProvider,
                visibleForSheetProvider = visibleForSheetProvider,
                heroRect = heroRect,
                compactRect = compactRect,
                stageOriginInRoot = stageOriginInRoot,
                isPlaying = mediaState.playbackState.isPlaying,
                isMorphingProvider = isMorphingArtworkProvider,
                modifier = Modifier.zIndex(3f),
            )
        }

        // Unified persistent bottom playback console + bottom dock across Controls,
        // Lyrics, and Queue: stays mounted in place with identical geometry/spacing
        // across all three states, and only auto-hides in Lyrics Focus Mode.
        val showStiffness = motionConfig.effectiveStiffness(LyricsControlsAutoHideMath.CONTROLS_FADE_SPRING_STIFFNESS_SHOW)
        AnimatedVisibility(
            visible = chromeState.lyricsControlsShown,
            enter = slideInVertically(spring(dampingRatio = 1f, stiffness = showStiffness)) { it } +
                fadeIn(spring(dampingRatio = 1f, stiffness = showStiffness)),
            exit = slideOutVertically(spring(dampingRatio = 1f, stiffness = motionConfig.effectiveStiffness(220f))) { it } +
                fadeOut(spring(dampingRatio = 1f, stiffness = motionConfig.effectiveStiffness(260f))),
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
                        currentSong = mediaState.currentSong,
                        playbackState = mediaState.playbackState,
                        mediaInfo = mediaState.mediaInfo,
                        positionSource = positionSource,
                        volumeLevel = chromeState.volumeLevel,
                        appearance = NowPlayingConsoleAppearance(
                            ambientColor = stageAmbientColor,
                            backdropShadowLuminance = mediaState.ambient.palette.artworkShadowColor.luminance(),
                            metrics = consoleMetrics,
                        ),
                        actions = NowPlayingConsoleActions(
                            onSeekTo = transportActions.onSeekTo,
                            onScrubInteraction = stageActions.onLyricsControlsInteraction,
                            onVolumeChange = { level -> stageActions.onLyricsControlsInteraction(); stageActions.onVolumeChange(level) },
                            onQualityBadgeClick = { stageActions.onLyricsControlsInteraction(); stageActions.onOpenQualityDialog() },
                            onQualityBadgeBoundsChanged = stageActions.onQualityBadgeAnchorRectChanged,
                            onTogglePlayPause = { stageActions.onLyricsControlsInteraction(); transportActions.onTogglePlayPause() },
                            onSkipPrevious = { stageActions.onLyricsControlsInteraction(); transportActions.onSkipPrevious() },
                            onSkipNext = { stageActions.onLyricsControlsInteraction(); transportActions.onSkipNext() },
                            onSeekBy = { deltaMs -> stageActions.onLyricsControlsInteraction(); transportActions.onSeekBy(deltaMs) },
                        ),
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
                    subView = chromeState.subView,
                    showExtrasSheet = chromeState.showExtrasSheet || chromeState.showHifiDspSheet,
                    hasActiveExtras = resolveNowPlayingHasActiveExtras(
                        hasActiveSleepTimer = chromeState.hasActiveSleepTimer,
                        playbackSettings = mediaState.playbackSettings,
                        eqState = chromeState.eqState,
                        playbackSpeed = mediaState.playbackState.playbackSpeed,
                    ),
                    bottomPadding = consoleMetrics.dockBottomPadding,
                    enabled = chromeState.lyricsControlsShown,
                    onToggleLyrics = {
                        haptics.tick()
                        stageActions.onLyricsControlsInteraction()
                        stageActions.onSubViewChange(
                            if (chromeState.subView == NowPlayingSubView.LYRICS) {
                                NowPlayingSubView.CONTROLS
                            } else {
                                NowPlayingSubView.LYRICS
                            },
                        )
                    },
                    onOpenExtras = {
                        haptics.tick()
                        stageActions.onLyricsControlsInteraction()
                        stageActions.onOpenExtrasSheet()
                    },
                    onExtrasAnchorBoundsChanged = stageActions.onExtrasAnchorRectChanged,
                    onToggleQueue = {
                        haptics.tick()
                        stageActions.onLyricsControlsInteraction()
                        stageActions.onSubViewChange(
                            if (chromeState.subView == NowPlayingSubView.QUEUE) {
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
    enabled: Boolean,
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
        LyricsBottomDockButton(active = subView == NowPlayingSubView.LYRICS, testTag = "now_playing_lyrics_btn", enabled = enabled, onClick = onToggleLyrics)

        BottomDockIconButton(
            icon = NowPlayingIcons.AirPlayOutput,
            contentDescription = stringResource(R.string.player_a11y_output_and_audio_effects),
            active = showExtrasSheet || hasActiveExtras,
            testTag = "now_playing_extras_btn",
            enabled = enabled,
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
            enabled = enabled,
            onClick = onToggleQueue,
        )
    }
}
