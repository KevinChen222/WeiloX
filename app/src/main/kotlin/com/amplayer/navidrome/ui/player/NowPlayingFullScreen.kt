package com.amplayer.navidrome.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.fluid.FluidArtworkBackground
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.toLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.components.onArtworkGlassPill
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.backdropEpoch
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.lyrics.ui.LyricsControlsAutoHideEffect
import com.amplayer.navidrome.core.lyrics.ui.LyricsControlsAutoHideMath
import com.amplayer.navidrome.core.lyrics.ui.LyricsControlsSheet
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.lyrics.ui.NowPlayingLyricsSlot
import com.amplayer.navidrome.core.lyrics.ui.PositionProvider
import com.amplayer.navidrome.core.lyrics.ui.ProvideNowPlayingLyricsSessionCache
import com.amplayer.navidrome.core.lyrics.ui.appleMusicLyricsControlsFadeSpring
import com.amplayer.navidrome.core.lyrics.ui.rememberLyricsControlsAutoHideState
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerContentRevealProvider
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerDynamicMorphBackdropAlphaProvider
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.sync.RemotePlayQueuePrompt
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.data.NowPlayingBadgeMode
import com.amplayer.navidrome.ui.AmbientArtworkState
import com.amplayer.navidrome.ui.PlayerSheetMotionMath
import com.amplayer.navidrome.ui.PrewarmQueueArtwork
import com.amplayer.navidrome.ui.artwork.LocalNowPlayingAnimatedHandoffProgress
import com.amplayer.navidrome.ui.artwork.LocalNowPlayingSheetMotionState
import com.amplayer.navidrome.ui.artwork.NowPlayingAnimatedArtworkBackdropLayer
import com.amplayer.navidrome.ui.artwork.NowPlayingAnimatedSubViewMorphOverlay
import com.amplayer.navidrome.ui.artwork.rememberNowPlayingAnimatedArtworkState
import com.amplayer.navidrome.ui.plugin.resolvePluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toRemediationActionLabelRes
import com.amplayer.navidrome.ui.rememberHighRefreshBurstController
import com.amplayer.navidrome.ui.rememberSystemVolumeController
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentSetOf
import ui.feice.mochi.basic.Text

internal fun resolveLyricsPanelVisible(
    isExpanded: Boolean,
    isLyricsMode: Boolean,
    isHostStarted: Boolean,
): Boolean = isExpanded && isLyricsMode && isHostStarted

/**
 * Forces dark optical glass polarity inside the immersive [NowPlayingFullScreen] stage even when
 * the app theme is Light, so backdrop-sampled controls, overlays, and press blooms never apply
 * light-surface white lift over the dark fluid artwork backdrop.
 */
internal fun resolveNowPlayingLiquidGlassEnvironment(
    base: LiquidGlassEnvironment,
): LiquidGlassEnvironment = if (base.isDark) {
    base
} else {
    base.copy(
        isDark = true,
        defaultSurfaceTint = AmDarkColors.glassTintBar,
        defaultBorderHighlight = AmDarkColors.glassBorderHighlight,
    )
}

/**
 * Thin coordinator for the full-screen Apple Music Now Playing experience:
 * owns the shared [FluidArtworkBackground], portrait/wide adaptive routing, and sub-view
 * transitions between [NowPlayingControlsView], [NowPlayingQueueView], and [NowPlayingLyricsSlot].
 */
@Composable
fun NowPlayingFullScreen(
    playbackState: PlaybackUiState,
    playbackSettings: PlaybackSettings,
    lyricsState: LyricsUiState,
    positionProvider: PositionProvider,
    recentHistory: ImmutableList<Song>,
    ambient: AmbientArtworkState,
    expandProgress: () -> Float,
    isExpanded: Boolean,
    isMorphSettled: Boolean = isExpanded,
    isWideLayout: Boolean,
    onCollapse: () -> Unit,
    transportActions: NowPlayingTransportActions,
    queueActions: NowPlayingQueueActions,
    lyricsActions: NowPlayingLyricsActions,
    audioActions: NowPlayingAudioActions,
    navigationActions: NowPlayingNavigationActions,
    morphCallbacks: NowPlayingMorphCallbacks = NowPlayingMorphCallbacks(),
    sleepTimerState: SleepTimerState = SleepTimerState(),
    hasActiveSleepTimer: Boolean = sleepTimerState.isActive,
    sleepTimerSource: SleepTimerSource? = null, eqState: EqualizerState = EqualizerState(),
    downloadedSongIds: ImmutableSet<String> = persistentSetOf(), positionSource: PlaybackPositionSource? = null,
    openQueueRequestEpoch: Int = 0, nowPlayingBadgeMode: NowPlayingBadgeMode = NowPlayingBadgeMode.Default,
    canSyncRemotePlayQueue: Boolean = false, isSyncingRemotePlayQueue: Boolean = false,
    remotePlayQueuePrompt: RemotePlayQueuePrompt? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val motionConfig = LocalAmMotionConfig.current
    val contextMenu = LocalAmContextMenuState.current
    val toastController = LocalWeiloToastController.current
    val revealProvider = LocalMiniPlayerContentRevealProvider.current
    val dynamicMorphBackdropAlphaProvider = LocalMiniPlayerDynamicMorphBackdropAlphaProvider.current
    val volumeController = rememberSystemVolumeController()
    val highRefreshBurstController = rememberHighRefreshBurstController()
    var isLyricsHighRefreshBurstActive by remember { mutableStateOf(false) }
    val onLyricsHighRefreshMotionChanged: (Boolean) -> Unit = remember(highRefreshBurstController) {
        { active ->
            isLyricsHighRefreshBurstActive = active
            highRefreshBurstController.setBurstActive(active)
        }
    }
    val nowPlayingBackdrop = rememberLiquidBackdrop()
    // Keep the Liquid Glass backdrop source reference stable across expand/collapse so glass
    // pills never pop mid-expand when progress crosses 0.5f.
    val activeNowPlayingBackdrop = nowPlayingBackdrop
    // Separate backdrop capturing the full Now Playing content (fluid background + album artwork +
    // controls) exclusively for floating Liquid Glass context menus rendered in AmContextMenuHost,
    // while internal controls continue sampling activeNowPlayingBackdrop with zero self-recursion.
    val nowPlayingMenuBackdrop = rememberLiquidBackdrop()

    val uiController = LocalNowPlayingUiController.current ?: rememberNowPlayingUiController()
    val detailProgress = remember { Animatable(if (uiController.subView == NowPlayingSubView.CONTROLS) 0f else 1f) }
    // Continuous panel switch progress between Live Lyrics (`0f`) and Queue (`1f`)
    val detailPanelProgress = remember {
        Animatable(NowPlayingDetailSwitchMath.targetProgressFor(uiController.lastDetailSubView.toDetailPanel()))
    }
    var fullScreenRootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var compactHeaderArtRect by remember { mutableStateOf<Rect?>(null) }
    var controlsGoToAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var compactGoToAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var qualityBadgeAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var extrasAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var ratingAnchorRect by remember { mutableStateOf<Rect?>(null) }
    val widePanelProgress = remember {
        Animatable(NowPlayingDetailSwitchMath.targetProgressFor(uiController.wideRightPanel.toDetailPanel()))
    }
    LaunchedEffect(openQueueRequestEpoch) {
        if (openQueueRequestEpoch > 0) {
            uiController.openQueue()
        }
    }
    val currentSong = playbackState.currentSong
    val currentSongKey = currentSong?.let { "${it.serverId.value}:${it.id}" }
    LaunchedEffect(currentSongKey) {
        uiController.syncSongKey(currentSongKey)
    }

    val queueSongs = remember(playbackState.queueSnapshot.items) {
        playbackState.queueSnapshot.items.map { it.song }
    }
    PrewarmQueueArtwork(
        songs = queueSongs,
        currentIndex = playbackState.queueSnapshot.currentIndex,
        isOledMode = colors.isOled,
        isDarkTheme = colors.isDark,
        enabled = isMorphSettled,
    )

    val lyricsControlsState = rememberLyricsControlsAutoHideState(initialControlsVisible = true)
    var lyricsControlsInteractionEpoch by remember { mutableIntStateOf(0) }
    var activeLyricsLineIndex by remember(playbackState.currentSong?.id) { mutableIntStateOf(-1) }

    val activeDetailSubView = uiController.activeDetailSubView
    val isPortraitSubViewActive = !isWideLayout && uiController.subView != NowPlayingSubView.CONTROLS
    val isLyricsMode = uiController.isLyricsMode(isWideLayout)
    val lifecycleOwner = LocalLifecycleOwner.current
    var isHostStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    var lyricsBackdropWakeState by remember(lifecycleOwner) {
        mutableStateOf(LyricsBackdropWakeState())
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            isHostStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            lyricsBackdropWakeState = reduceLyricsBackdropWakeState(lyricsBackdropWakeState, event)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        isHostStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val mediaInfo = rememberPlayerMediaInfo(
        song = currentSong,
        playbackState = playbackState,
        shouldProbeSource = isExpanded && uiController.showQualityDialog && isHostStarted,
        includeDetails = NowPlayingGlassOverlayMath.shouldIncludeSignalPathDetails(
            isExpanded = isExpanded,
            showQualityDialog = uiController.showQualityDialog,
            isQualityOverlayMounted = uiController.isQualityOverlayMounted,
            isHostStarted = isHostStarted,
        ),
        badgeMode = nowPlayingBadgeMode,
    )
    val isLyricsPanelVisible = resolveLyricsPanelVisible(
        isExpanded = isExpanded,
        isLyricsMode = isLyricsMode,
        isHostStarted = isHostStarted,
    )
    val currentOnLyricsPanelVisibleChanged by rememberUpdatedState(lyricsActions.onPanelVisibleChanged)
    val hasAnyModalOverlayOpen = uiController.hasAnyModalOverlayOpen
    val isSubViewActiveForSheet = isPortraitSubViewActive || hasAnyModalOverlayOpen
    val isPortraitLyricsActive = !isWideLayout && uiController.subView == NowPlayingSubView.LYRICS
    val isLyricsAutoHideBlocked = uiController.showGoToSheet ||
        uiController.showRatingPopover ||
        uiController.showHifiDspSheet ||
        uiController.showArtworkViewer ||
        LyricsControlsAutoHideMath.isAutoHideBlocked(
            showQualityDialog = uiController.showQualityDialog,
            showExtrasSheet = uiController.showExtrasSheet,
            showShareSheet = uiController.showLyricsShareSheet,
            isContextMenuVisible = contextMenu?.isOverlayActive == true,
            showLyricsControlsSheet = uiController.showLyricsControlsSheet,
        )
    val lyricsControlsShown = !isPortraitLyricsActive || lyricsControlsState.controlsVisible
    NowPlayingAutomationStateSync(
        uiController = uiController, lyricsState = lyricsState, lyricsControlsState = lyricsControlsState,
        isWideLayout = isWideLayout, isPortraitLyricsActive = isPortraitLyricsActive,
        lyricsControlsShown = lyricsControlsShown, detailProgress = detailProgress,
        detailPanelProgress = detailPanelProgress, widePanelProgress = widePanelProgress,
        onLyricsControlsInteraction = { lyricsControlsInteractionEpoch += 1 },
    )
    val controlsFadeShiftState = animateFloatAsState(
        targetValue = if (lyricsControlsShown) LyricsControlsAutoHideMath.CONTROLS_FADE_SHIFT_SHOWN else LyricsControlsAutoHideMath.CONTROLS_FADE_SHIFT_HIDDEN,
        animationSpec = appleMusicLyricsControlsFadeSpring(controlsVisible = lyricsControlsShown, motionConfig = motionConfig),
        label = "lyrics_controls_fade_shift",
    )

    LaunchedEffect(isSubViewActiveForSheet) { morphCallbacks.onSubViewActiveChanged?.invoke(isSubViewActiveForSheet) }

    LaunchedEffect(isPortraitSubViewActive) {
        morphCallbacks.onCompactArtworkAnchorActiveChanged?.invoke(isPortraitSubViewActive)
        if (!isPortraitSubViewActive) {
            morphCallbacks.onCompactArtworkBoundsChanged?.invoke(null)
        } else {
            compactHeaderArtRect?.let { morphCallbacks.onCompactArtworkBoundsChanged?.invoke(it) }
        }
    }

    LaunchedEffect(isLyricsPanelVisible, isMorphSettled) {
        if (!isLyricsPanelVisible || isMorphSettled) currentOnLyricsPanelVisibleChanged?.invoke(isLyricsPanelVisible)
    }

    DisposableEffect(Unit) {
        onDispose {
            currentOnLyricsPanelVisibleChanged?.invoke(false)
            morphCallbacks.onSubViewActiveChanged?.invoke(false)
            morphCallbacks.onCompactArtworkAnchorActiveChanged?.invoke(false)
            morphCallbacks.onCompactArtworkBoundsChanged?.invoke(null)
        }
    }

    LaunchedEffect(uiController.subView, isExpanded) {
        if (uiController.subView == NowPlayingSubView.LYRICS || !isExpanded) lyricsControlsState.onEnterLyrics()
        if (!isExpanded) {
            uiController.dismissSubOverlays()
        }
    }

    LaunchedEffect(isExpanded, isLyricsMode) {
        if (!isExpanded || !isLyricsMode) {
            uiController.dismissLyricsControlsSheet()
        }
    }

    LaunchedEffect(uiController.showLyricsControlsSheet) {
        if (shouldDismissContextMenuForLyricsControlsSheet(uiController.showLyricsControlsSheet, contextMenu?.isOverlayActive == true)) {
            contextMenu?.dismissImmediately()
        }
    }

    LaunchedEffect(uiController.showGoToSheet) {
        if (!uiController.showGoToSheet) {
            uiController.isNavigatingGoToCollapse = false
        }
    }

    BackHandler(
        enabled = isExpanded &&
            !isWideLayout &&
            uiController.subView != NowPlayingSubView.CONTROLS &&
            !hasAnyModalOverlayOpen &&
            contextMenu?.isVisible != true,
    ) {
        uiController.openControls()
    }

    BackHandler(
        enabled = isExpanded &&
            uiController.showGoToSheet &&
            !uiController.showQualityDialog &&
            !uiController.showRatingPopover &&
            !uiController.showExtrasSheet &&
            !uiController.showHifiDspSheet &&
            !uiController.showLyricsShareSheet &&
            !uiController.showLyricsControlsSheet &&
            !uiController.showArtworkViewer &&
            contextMenu?.isVisible != true,
    ) {
        uiController.dismissGoToSheet()
    }

    BackHandler(
        enabled = isExpanded &&
            uiController.showLyricsControlsSheet &&
            !uiController.showLyricsShareSheet &&
            !uiController.showQualityDialog &&
            !uiController.showRatingPopover &&
            !uiController.showExtrasSheet &&
            !uiController.showHifiDspSheet &&
            !uiController.showArtworkViewer &&
            contextMenu?.isVisible != true,
    ) {
        uiController.dismissLyricsControlsSheet()
    }

    LyricsControlsAutoHideEffect(
        state = lyricsControlsState,
        isExpanded = isExpanded,
        isLyricsActive = isPortraitLyricsActive && isMorphSettled,
        isPlaying = playbackState.isPlaying,
        isAutoHideBlocked = isLyricsAutoHideBlocked,
        interactionResetKey = lyricsControlsInteractionEpoch,
    )

    val activeDetailTargetPanel = activeDetailSubView.toDetailPanel()
    val wideTargetPanel = uiController.wideRightPanel.toDetailPanel()

    LaunchedEffect(activeDetailTargetPanel, motionConfig) {
        val targetPanel = NowPlayingDetailSwitchMath.targetProgressFor(activeDetailTargetPanel)
        if (detailProgress.value > 0.08f) {
            detailPanelProgress.animateTo(
                targetValue = targetPanel,
                animationSpec = spring(
                    dampingRatio = NowPlayingDetailSwitchMath.SWITCH_SPRING_DAMPING,
                    stiffness = motionConfig.effectiveStiffness(
                        NowPlayingDetailSwitchMath.SWITCH_SPRING_STIFFNESS,
                    ),
                    visibilityThreshold = 0.0005f,
                ),
            )
        } else {
            detailPanelProgress.snapTo(targetPanel)
        }
    }

    LaunchedEffect(uiController.subView, motionConfig) {
        val isClosing = uiController.subView == NowPlayingSubView.CONTROLS
        val stiffness = if (isClosing) SUBVIEW_TRANSITION_CLOSE_STIFFNESS else SUBVIEW_TRANSITION_OPEN_STIFFNESS
        detailProgress.animateTo(
            targetValue = if (isClosing) 0f else 1f,
            animationSpec = spring(
                dampingRatio = SUBVIEW_TRANSITION_DAMPING,
                stiffness = motionConfig.effectiveStiffness(stiffness),
                visibilityThreshold = NowPlayingSubViewCoverShadowMath.SUBVIEW_TRANSITION_VISIBILITY_THRESHOLD,
            ),
        )
    }

    LaunchedEffect(wideTargetPanel, motionConfig) {
        val targetPanel = NowPlayingDetailSwitchMath.targetProgressFor(wideTargetPanel)
        widePanelProgress.animateTo(
            targetValue = targetPanel,
            animationSpec = spring(
                dampingRatio = NowPlayingDetailSwitchMath.SWITCH_SPRING_DAMPING,
                stiffness = motionConfig.effectiveStiffness(
                    NowPlayingDetailSwitchMath.SWITCH_SPRING_STIFFNESS,
                ),
                visibilityThreshold = 0.0005f,
            ),
        )
    }

    val canRateCurrentSong = currentSong != null && transportActions.canRateSong(currentSong)
    val openFavoriteLongPressRating: ((Rect?) -> Unit)? = if (canRateCurrentSong) {
        { anchor ->
            ratingAnchorRect = anchor
            lyricsControlsInteractionEpoch += 1
            uiController.openRatingPopover()
        }
    } else {
        null
    }

    val goToOverlayState = NowPlayingGoToOverlayState(
        showGoToSheet = uiController.showGoToSheet,
        openedFromCompactHeader = uiController.goToOpenedFromCompactHeader,
        controlsAnchorRect = controlsGoToAnchorRect,
        compactAnchorRect = compactGoToAnchorRect,
    )
    val menuHandlers = rememberNowPlayingMenuHandlers(
        contextState = NowPlayingMenuContextState(
            currentSong = currentSong,
            lyricsState = lyricsState,
            ambient = ambient,
            downloadedSongIds = downloadedSongIds,
            isLyricsMode = isLyricsMode,
            activeLyricsLineIndex = activeLyricsLineIndex,
        ),
        goToState = goToOverlayState,
        expandProgress = expandProgress,
        nowPlayingMenuBackdrop = nowPlayingMenuBackdrop,
        queueActions = queueActions,
        navigationActions = navigationActions,
        callbacks = NowPlayingMenuCallbacks(
            onCollapse = onCollapse,
            onNavigatingGoToCollapseChanged = { uiController.isNavigatingGoToCollapse = it },
            onLyricsControlsInteraction = { lyricsControlsInteractionEpoch += 1 },
            onOpenLyricsControlsSheet = uiController::openLyricsControlsSheet,
            onOpenShareSheet = uiController::openLyricsShareSheet,
            onDismissGoToSheet = uiController::dismissGoToSheet,
            onShowGoToSheetFallback = { activeAnchor, fromCompactHeader ->
                if (activeAnchor != null) {
                    if (fromCompactHeader) compactGoToAnchorRect = activeAnchor else controlsGoToAnchorRect = activeAnchor
                }
                uiController.openGoToSheet(fromCompactHeader)
            },
            canRateSong = transportActions.canRateSong,
            onOpenRatingPopover = {
                ratingAnchorRect = null
                lyricsControlsInteractionEpoch += 1
                uiController.openRatingPopover()
            },
        ),
    )

    val glassPalette = remember(ambient.palette) { ambient.palette.toLiquidGlassPalette() }
    val isAnchoredOverlayMounted = uiController.isAnchoredOverlayMounted
    val isMenuBackdropActive = NowPlayingGlassOverlayMath.shouldKeepMenuBackdropActive(
        isContextMenuActive = contextMenu?.isOverlayActive == true, showGoToSheet = uiController.showGoToSheet,
        showQualityDialog = uiController.showQualityDialog, isQualityOverlayMounted = uiController.isQualityOverlayMounted,
        showExtrasSheet = uiController.showExtrasSheet, isExtrasOverlayMounted = uiController.isExtrasOverlayMounted,
        showHifiDspSheet = uiController.showHifiDspSheet, isHifiDspOverlayMounted = uiController.isHifiDspOverlayMounted,
        showRatingPopover = uiController.showRatingPopover, isRatingOverlayMounted = uiController.isRatingOverlayMounted,
        showLyricsControlsSheet = uiController.showLyricsControlsSheet, isLyricsControlsOverlayMounted = uiController.isLyricsControlsOverlayMounted,
    )
    val shouldFreezeMenuBackdrop = NowPlayingGlassOverlayMath.shouldFreezeAnchoredOverlayBackdrop(
        isContextMenuActive = contextMenu?.isOverlayActive == true, showGoToSheet = uiController.showGoToSheet,
        isAnchoredOverlayMounted = isAnchoredOverlayMounted,
        showLyricsControlsSheet = uiController.showLyricsControlsSheet, isLyricsControlsOverlayMounted = uiController.isLyricsControlsOverlayMounted,
    )
    val allowLyricsBackdropThrottleStatic = isExpanded && isMorphSettled && !isWideLayout &&
        uiController.subView == NowPlayingSubView.LYRICS && !uiController.showLyricsControlsSheet &&
        !uiController.isLyricsControlsOverlayMounted && !isLyricsAutoHideBlocked && !isAnchoredOverlayMounted &&
        playbackState.errorMessage == null && lyricsState.track?.isEmpty != true
    val isPortraitLyricsFocusFrozen = allowLyricsBackdropThrottleStatic && !lyricsControlsShown
    val lyricsBackdropEpochTracker = remember { LyricsBackdropEpochTracker() }
    val lyricsBackdropInvalidationEpoch = lyricsBackdropEpochTracker.sync(
        LyricsBackdropRefreshKey(
            songKey = currentSongKey, coverArtId = currentSong?.coverArtId,
            palette = ambient.palette, bitmap = ambient.bitmap,
            isDark = colors.isDark, isOled = colors.isOled,
            subView = uiController.subView, allowThrottleStatic = allowLyricsBackdropThrottleStatic,
            lyricsControlsShown = lyricsControlsShown, isHostStarted = isHostStarted,
            lifecycleResumeEpoch = lyricsBackdropWakeState.resumeEpoch,
        ),
    )
    val baseGlassEnv = LocalLiquidGlassEnvironment.current
    val nowPlayingGlassEnv = remember(baseGlassEnv) { resolveNowPlayingLiquidGlassEnvironment(baseGlassEnv) }
    val sheetMotion = LocalNowPlayingSheetMotionState.current
    val isDynamicSubViewBlocking = rememberDynamicSubViewPauseBlocking(isPortraitSubViewActive, detailProgress)
    val animatedArtwork = rememberNowPlayingAnimatedArtworkState(
        currentSong = currentSong, staticBitmap = ambient.bitmap?.bitmap, isExpanded = isExpanded,
        isMorphSettled = isMorphSettled, isAudioPlaying = playbackState.isPlaying, isSubViewBlocking = isDynamicSubViewBlocking,
        isWideLayout = isWideLayout, detailProgress = detailProgress, isSheetDragging = sheetMotion.isDragging,
        lastExpandOriginWasDragCancel = sheetMotion.lastExpandOriginWasDragCancel, isSheetCollapsing = sheetMotion.isCollapsing,
    )
    val isInternalBackdropNeeded = rememberInternalBackdropEnabled(
        isMorphSettled, isWideLayout, playbackState.errorMessage != null,
        uiController.subView == NowPlayingSubView.CONTROLS, detailProgress,
        remember(animatedArtwork.pageState.handoffProgressProvider) { { animatedArtwork.pageState.handoffProgressProvider() > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD } },
    )
    val mountStaticFluidBackdrop = rememberNowPlayingStaticFluidBackdropMounted(
        isMorphSettled, animatedArtwork.pageState.isVisualDynamicActive, isWideLayout,
        playbackState.errorMessage != null, uiController.subView == NowPlayingSubView.CONTROLS, detailProgress,
    )
    val stageMediaState = NowPlayingStageMediaState(currentSong, playbackState, playbackSettings, lyricsState, mediaInfo, ambient)
    ProvideNowPlayingLyricsSessionCache(currentSongKey) {
        CompositionLocalProvider(
            LocalLiquidGlassEnvironment provides nowPlayingGlassEnv, LocalLiquidGlassPalette provides glassPalette,
            LocalNowPlayingAnimatedHandoffProgress provides animatedArtwork.pageState.handoffProgressProvider,
        ) {
        ProvideWeiloMochiBackdrop(nowPlayingMenuBackdrop) {
            Box(modifier = modifier.fillMaxSize().onGloballyPositioned { fullScreenRootCoords = it }.testTag("now_playing_console")) {
                Box(
                    modifier = Modifier.fillMaxSize().liquidGlassSource(
                        backdrop = nowPlayingMenuBackdrop, enabled = isMenuBackdropActive,
                        freezeRecording = { shouldFreezeMenuBackdrop },
                    ),
                ) {
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = dynamicMorphBackdropAlphaProvider().coerceIn(0f, 1f) }) {
                        NowPlayingBackdropLayer(
                            ambient = ambient, coverArtId = currentSong?.coverArtId ?: "default",
                            isPlaying = playbackState.isPlaying, isExpanded = isExpanded && isMorphSettled,
                            isDarkTheme = colors.isDark, isOledMode = colors.isOled, isWideLayout = isWideLayout,
                            detailProgressProvider = { detailProgress.value },
                            isPausedByModal = isLyricsAutoHideBlocked || isAnchoredOverlayMounted,
                            cacheFramesAcrossHighRefresh = isLyricsHighRefreshBurstActive, mountFluidCanvas = mountStaticFluidBackdrop,
                            modifier = Modifier.fillMaxSize().liquidGlassSource(
                                backdrop = activeNowPlayingBackdrop, enabled = isInternalBackdropNeeded,
                                invalidationEpoch = lyricsBackdropInvalidationEpoch, syncStandaloneConsumers = true,
                                onDrawOverlay = rememberLyricsBackdropRemainderOverlay(detailProgress, isWideLayout, uiController.subView != NowPlayingSubView.CONTROLS),
                                freezeRecording = {
                                    shouldFreezeLyricsBackdropRecording(
                                        isPortraitLyricsFocusFrozen, allowLyricsBackdropThrottleStatic,
                                        detailProgress.isRunning, detailProgress.value, System.nanoTime() - lyricsBackdropEpochTracker.epochNanos,
                                        hasRecordedBackdrop = activeNowPlayingBackdrop.backdropEpoch() > 0L,
                                    )
                                },
                            ).testTag("fluid_artwork_background"),
                        )
                        NowPlayingAnimatedArtworkBackdropLayer(
                            animatedArtwork, isWideLayout, playbackState.isPlaying, isDynamicSubViewBlocking,
                            { detailProgress.value }, { compactHeaderArtRect != null }, Modifier.fillMaxSize(),
                            isMorphSettled, sheetMotion.isDragging, sheetMotion.isCollapsing,
                        )
                    }
                    // Z3 behind Column(.statusBarsPadding()) so drag handle, controls, compact
                    // header text, lyrics/queue, scrubber, transport, volume, and dock stay in front.
                    NowPlayingAnimatedSubViewMorphOverlay(
                        binding = animatedArtwork, currentSong = currentSong,
                        isTargetControls = uiController.subView == NowPlayingSubView.CONTROLS,
                        isWideLayout = isWideLayout, detailProgress = detailProgress,
                        expandProgress = expandProgress, rootCoordinatesProvider = { fullScreenRootCoords },
                        compactHeaderArtRect = compactHeaderArtRect, isMorphSettled = isMorphSettled,
                    )

                    CompositionLocalProvider(LocalLiquidBackdrop provides activeNowPlayingBackdrop) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer()
                                .statusBarsPadding(),
                        ) {
                            // Top sheet drag handle bar + collapse target
                            val collapseLabel = stringResource(R.string.player_close)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        val t1 = computeRevealStage1(revealProvider())
                                        alpha = PlayerSheetMotionMath.smoothstep(t1)
                                        translationY = (1f - PlayerSheetMotionMath.easeOutCubic(t1)) * 14.dp.toPx()
                                    }
                                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onCollapse)
                                    .testTag("now_playing_back")
                                    .automationTarget("player.collapse", AutomationTargetType.BUTTON, label = collapseLabel, enabled = isExpanded, onClick = onCollapse)
                                    .padding(top = 8.dp, bottom = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(modifier = Modifier.width(54.dp).height(5.dp).clip(AmShapes.Pill).background(Color.White.copy(alpha = 0.40f)))
                            }

                            playbackState.errorMessage?.let { error ->
                                val currentServerId = playbackState.currentSong?.serverId
                                val remediationCode = playbackState.errorPluginCode
                                    ?.takeIf { code ->
                                        currentServerId?.isPluginId == true &&
                                            resolvePluginErrorRemediation(code) != null
                                    }
                                val remediationLabelRes = remediationCode.toRemediationActionLabelRes()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .graphicsLayer {
                                            val t1 = computeRevealStage1(revealProvider())
                                            alpha = PlayerSheetMotionMath.smoothstep(t1)
                                            translationY = (1f - PlayerSheetMotionMath.easeOutCubic(t1)) * 14.dp.toPx()
                                        }
                                        .padding(horizontal = 24.dp, vertical = 4.dp)
                                        .onArtworkGlassPill(
                                            shape = AmShapes.SearchField,
                                            tintColor = Color(0xCC991B1B),
                                        )
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = formatPlaybackErrorMessage(error),
                                        style = AmTheme.typography.caption1,
                                        color = Color.White,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (remediationCode != null &&
                                        remediationLabelRes != null &&
                                        currentServerId != null &&
                                        transportActions.onRemediatePluginError != null
                                    ) {
                                        Text(
                                            text = stringResource(remediationLabelRes),
                                            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                            color = Color.White,
                                            modifier = Modifier
                                                .clickable {
                                                    transportActions.onRemediatePluginError.invoke(
                                                        currentServerId,
                                                        remediationCode,
                                                    )
                                                }
                                                .testTag("now_playing_error_remediate")
                                                .padding(start = 10.dp),
                                        )
                                    }
                                    Text(
                                        text = stringResource(R.string.player_retry),
                                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                        color = Color.White,
                                        modifier = Modifier
                                            .clickable(onClick = transportActions.onRetryPlayback)
                                            .testTag("now_playing_error_retry")
                                            .padding(start = 10.dp),
                                    )
                                    Text(
                                        text = stringResource(R.string.player_close),
                                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                        color = Color.White.copy(alpha = 0.85f),
                                        modifier = Modifier
                                            .clickable(onClick = transportActions.onDismissError)
                                            .testTag("now_playing_error_dismiss")
                                            .padding(start = 12.dp),
                                    )
                                }
                            }

                            val renderQueuePanel: @Composable (Modifier, Dp) -> Unit = { queueModifier, queueHorizontalPadding ->
                                NowPlayingQueueView(
                                    playbackState = playbackState,
                                    recentHistory = recentHistory,
                                    showHistorySection = uiController.showHistorySection,
                                    onToggleHistory = uiController::toggleHistorySection,
                                    onToggleShuffle = transportActions.onToggleShuffle,
                                    onCycleRepeatMode = transportActions.onCycleRepeatMode,
                                    onToggleAutoplay = transportActions.onToggleAutoplay,
                                    onSkipToQueueIndex = queueActions.onSkipToQueueIndex,
                                    onRemoveQueueItem = queueActions.onRemoveQueueItem,
                                    onMoveQueueItem = queueActions.onMoveQueueItem,
                                    onPlayHistorySong = queueActions.onPlayHistorySong,
                                    remoteSync = QueueRemoteSyncConfig(
                                        canSync = canSyncRemotePlayQueue, isSyncing = isSyncingRemotePlayQueue,
                                        prompt = remotePlayQueuePrompt, onSyncNow = queueActions.onSyncRemotePlayQueueNow,
                                        onAdoptPrompt = queueActions.onAdoptRemotePlayQueue, onDismissPrompt = queueActions.onDismissRemotePlayQueuePrompt,
                                    ),
                                    horizontalPadding = queueHorizontalPadding, modifier = queueModifier,
                                )
                            }

                            if (isWideLayout) {
                                NowPlayingLandscapeLayout(
                                    mediaState = stageMediaState,
                                    chromeState = NowPlayingLandscapeChromeState(
                                        isExpanded = isExpanded,
                                        isMorphSettled = isMorphSettled,
                                        isMenuBackdropActive = isMenuBackdropActive,
                                        volumeLevel = volumeController.volumeFraction,
                                        wideRightPanel = uiController.wideRightPanel,
                                        wideTargetPanel = wideTargetPanel,
                                        preferredHighRefreshRateHz = highRefreshBurstController.targetHighRefreshRateHz,
                                    ),
                                    positionProvider = positionProvider,
                                    positionSource = positionSource,
                                    expandProgress = expandProgress,
                                    widePanelProgressProvider = { widePanelProgress.value },
                                    rootCoordinatesProvider = { fullScreenRootCoords },
                                    transportActions = transportActions,
                                    lyricsActions = lyricsActions,
                                    landscapeActions = NowPlayingLandscapeActions(
                                        onSelectWideRightPanel = uiController::selectWideRightPanel,
                                        onVolumeChange = volumeController::setVolumeFraction,
                                        onQualityBadgeClick = uiController::openQualityDialog,
                                        onQualityBadgeBoundsChanged = { qualityBadgeAnchorRect = it },
                                        onOpenMoreMenu = menuHandlers.openCurrentSongMenu,
                                        onLongPressFavorite = openFavoriteLongPressRating,
                                        onOpenGoToMenu = menuHandlers.openGoToMenu,
                                        onOpenGoToSheet = menuHandlers.openGoToSheet,
                                        onHeroArtworkBoundsChanged = { animatedArtwork.frameHolder.heroArtworkRect = it; morphCallbacks.onHeroArtworkBoundsChanged?.invoke(it) },
                                        onGoToAnchorBoundsChanged = { controlsGoToAnchorRect = it },
                                        onArtworkClick = {
                                            if (isMorphSettled && !currentSong?.coverArtId.isNullOrBlank()) {
                                                uiController.openArtworkViewer()
                                            }
                                        },
                                        onOpenShareSheet = uiController::openLyricsShareSheet,
                                        onLyricsHighRefreshMotionChanged = onLyricsHighRefreshMotionChanged,
                                    ),
                                    renderQueuePanel = renderQueuePanel,
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                NowPlayingPortraitStage(
                                    mediaState = stageMediaState,
                                    chromeState = NowPlayingPortraitChromeState(
                                        isExpanded = isExpanded,
                                        isMorphSettled = isMorphSettled,
                                        isMenuBackdropActive = isMenuBackdropActive,
                                        volumeLevel = volumeController.volumeFraction,
                                        eqState = eqState,
                                        hasActiveSleepTimer = hasActiveSleepTimer,
                                        showExtrasSheet = uiController.showExtrasSheet,
                                        showHifiDspSheet = uiController.showHifiDspSheet,
                                        subView = uiController.subView,
                                        activeDetailTargetPanel = activeDetailTargetPanel,
                                        lyricsControlsShown = lyricsControlsShown,
                                        compactHeaderArtRect = compactHeaderArtRect,
                                        preferredHighRefreshRateHz = highRefreshBurstController.targetHighRefreshRateHz,
                                    ),
                                    positionProvider = positionProvider,
                                    positionSource = positionSource,
                                    expandProgress = expandProgress,
                                    detailProgress = detailProgress,
                                    detailPanelProgressProvider = { detailPanelProgress.value },
                                    controlsFadeShiftProvider = { controlsFadeShiftState.value },
                                    lyricsControlsState = lyricsControlsState,
                                    rootCoordinatesProvider = { fullScreenRootCoords },
                                    transportActions = transportActions,
                                    lyricsActions = lyricsActions,
                                    stageActions = NowPlayingPortraitStageActions(
                                        onSubViewChange = uiController::openSubView,
                                        onHeroArtworkBoundsChanged = { animatedArtwork.frameHolder.heroArtworkRect = it; morphCallbacks.onHeroArtworkBoundsChanged?.invoke(it) },
                                        onCompactArtworkBoundsChanged = morphCallbacks.onCompactArtworkBoundsChanged,
                                        onCompactHeaderArtRectChanged = { compactHeaderArtRect = it },
                                        onControlsGoToAnchorRectChanged = { controlsGoToAnchorRect = it },
                                        onCompactGoToAnchorRectChanged = { compactGoToAnchorRect = it },
                                        onQualityBadgeAnchorRectChanged = { qualityBadgeAnchorRect = it },
                                        onExtrasAnchorRectChanged = { extrasAnchorRect = it },
                                        onVolumeChange = volumeController::setVolumeFraction,
                                        onOpenQualityDialog = uiController::openQualityDialog,
                                        onOpenExtrasSheet = uiController::openExtrasSheet,
                                        onOpenArtworkViewer = {
                                            if (isMorphSettled && !currentSong?.coverArtId.isNullOrBlank()) {
                                                uiController.openArtworkViewer()
                                            }
                                        },
                                        onOpenMoreMenu = menuHandlers.openCurrentSongMenu,
                                        onLongPressFavorite = openFavoriteLongPressRating,
                                        onOpenGoToMenu = menuHandlers.openGoToMenu,
                                        onOpenGoToSheet = menuHandlers.openGoToSheet,
                                        onLyricsControlsInteraction = { lyricsControlsInteractionEpoch += 1 },
                                        onActiveLyricsLineIndexChanged = { activeLyricsLineIndex = it },
                                        onOpenShareSheet = uiController::openLyricsShareSheet,
                                        onLyricsHighRefreshMotionChanged = onLyricsHighRefreshMotionChanged,
                                    ),
                                    renderQueuePanel = renderQueuePanel,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                // Mounted as a sibling outside nowPlayingMenuBackdrop so live glass samples and blurs
                // both FluidArtworkBackground and foreground lyrics without self-recording recursion.
                CompositionLocalProvider(LocalLiquidBackdrop provides nowPlayingMenuBackdrop) {
                    LyricsControlsSheet(
                        visible = isExpanded && isLyricsMode && uiController.showLyricsControlsSheet,
                        uiState = lyricsState,
                        onDismiss = { lyricsControlsInteractionEpoch += 1; uiController.dismissLyricsControlsSheet() },
                        onToggleInactiveLineBlur = { lyricsControlsInteractionEpoch += 1; lyricsActions.onToggleInactiveLineBlur() },
                        onToggleKeepScreenOn = { lyricsControlsInteractionEpoch += 1; lyricsActions.onToggleKeepScreenOn() },
                        onAdjustOffsetMs = { deltaMs -> lyricsControlsInteractionEpoch += 1; lyricsActions.onAdjustOffsetMs(deltaMs) },
                        onResetOffsetMs = { lyricsControlsInteractionEpoch += 1; lyricsActions.onResetOffsetMs() },
                        onShareLyrics = {
                            lyricsControlsInteractionEpoch += 1
                            uiController.dismissLyricsControlsSheet()
                            val hasShareableLyrics = lyricsState.track?.let { !it.isEmpty } == true
                            if (hasShareableLyrics) {
                                uiController.openLyricsShareSheet(activeLyricsLineIndex.takeIf { it >= 0 })
                            } else {
                                toastController.showInfo(context.getString(R.string.player_lyrics_share_unavailable))
                            }
                        },
                        onRetryFetch = { lyricsControlsInteractionEpoch += 1; lyricsActions.onRetryFetch() },
                        modifier = Modifier.fillMaxSize(),
                        onMountedChanged = { uiController.isLyricsControlsOverlayMounted = it },
                    )
                }

                NowPlayingModalOverlays(
                    mediaState = stageMediaState,
                    isExpanded = isExpanded,
                    sleepTimerSource = sleepTimerSource,
                    nowPlayingMenuBackdrop = nowPlayingMenuBackdrop,
                    audioActions = audioActions,
                    navigationActions = navigationActions,
                    goTo = NowPlayingGoToOverlay(
                        state = goToOverlayState,
                        actions = NowPlayingGoToOverlayActions(
                            navigateAndCollapseGracefully = menuHandlers.navigateAndCollapseGracefully,
                            onDismissGoToSheet = uiController::dismissGoToSheet,
                        ),
                    ),
                    quality = NowPlayingQualityOverlay(
                        state = NowPlayingQualityOverlayState(showDialog = uiController.showQualityDialog, anchorRect = qualityBadgeAnchorRect, badgeMode = nowPlayingBadgeMode),
                        actions = NowPlayingQualityOverlayActions(onDismiss = uiController::dismissQualityDialog, onMountedChanged = { uiController.isQualityOverlayMounted = it }),
                    ),
                    extras = NowPlayingExtrasOverlay(
                        state = NowPlayingExtrasOverlayState(
                            showExtrasSheet = uiController.showExtrasSheet, showHifiDspSheet = uiController.showHifiDspSheet,
                            anchorRect = extrasAnchorRect, sleepTimerState = sleepTimerState, eqState = eqState,
                        ),
                        actions = NowPlayingExtrasOverlayActions(
                            onOpenHifiDsp = uiController::openHifiDspSheet,
                            onDismissExtrasSheet = uiController::dismissExtrasSheet, onExtrasOverlayMountedChanged = { uiController.isExtrasOverlayMounted = it },
                            onDismissHifiDspSheet = uiController::dismissHifiDspSheet, onHifiDspOverlayMountedChanged = { uiController.isHifiDspOverlayMounted = it },
                        ),
                    ),
                    share = NowPlayingShareOverlay(
                        state = NowPlayingShareOverlayState(showShareSheet = uiController.showLyricsShareSheet, initialLineIndex = uiController.shareSheetInitialLine, isOverlayMounted = uiController.isShareOverlayMounted),
                        actions = NowPlayingShareOverlayActions(onDismiss = uiController::dismissLyricsShareSheet, onMountedChanged = { uiController.isShareOverlayMounted = it }),
                    ),
                    artworkViewer = NowPlayingArtworkViewerOverlay(showViewer = uiController.showArtworkViewer, onDismiss = uiController::dismissArtworkViewer),
                    rating = NowPlayingRatingOverlay(
                        state = NowPlayingRatingOverlayState(showPopover = uiController.showRatingPopover, isOverlayMounted = uiController.isRatingOverlayMounted, anchorRect = ratingAnchorRect),
                        actions = NowPlayingRatingOverlayActions(
                            onSelectRating = transportActions.onRateSong,
                            onDismiss = uiController::dismissRatingPopover,
                            onMountedChanged = { uiController.isRatingOverlayMounted = it },
                        ),
                    ),
                )
            }
        }
        }
    }
}

@Composable
private fun NowPlayingBackdropLayer(
    ambient: AmbientArtworkState, coverArtId: String, isPlaying: Boolean, isExpanded: Boolean,
    isDarkTheme: Boolean, isOledMode: Boolean, isWideLayout: Boolean,
    detailProgressProvider: () -> Float, isPausedByModal: Boolean,
    cacheFramesAcrossHighRefresh: Boolean = false, mountFluidCanvas: Boolean = true, modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        if (mountFluidCanvas) {
            FluidArtworkBackground(
                palette = ambient.palette, coverArtId = coverArtId, isPlaying = isPlaying, isExpanded = isExpanded,
                isDarkTheme = isDarkTheme, isOledMode = isOledMode, darkenBoost = if (isWideLayout) 0.14f else 0f,
                isPausedByModal = isPausedByModal, artworkBitmap = ambient.bitmap,
                cacheFramesAcrossHighRefresh = cacheFramesAcrossHighRefresh, modifier = Modifier.fillMaxSize(),
            )
        } else {
            val fallback = ambient.palette.fluidAnchors.firstOrNull() ?: if (isDarkTheme || isOledMode) Color(0xFF141418) else Color(0xFF5D6570)
            Box(Modifier.fillMaxSize().background(fallback))
        }
        if (!isWideLayout) {
            Box(Modifier.fillMaxSize().drawBehind {
                val p = detailProgressProvider()
                val alpha = if (p.isFinite()) 0.25f * p.coerceIn(0f, 1f) else 0f
                if (alpha > 0.002f) drawRect(Color.Black.copy(alpha = alpha))
            })
        }
    }
}

internal const val SUBVIEW_TRANSITION_DAMPING: Float = 0.92f
internal const val SUBVIEW_TRANSITION_OPEN_STIFFNESS: Float = 480f
internal const val SUBVIEW_TRANSITION_CLOSE_STIFFNESS: Float = 560f
