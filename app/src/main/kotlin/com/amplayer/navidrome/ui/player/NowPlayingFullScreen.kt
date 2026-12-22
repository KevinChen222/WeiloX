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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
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
import com.amplayer.navidrome.core.lyrics.ui.appleMusicLyricsControlsFadeSpring
import com.amplayer.navidrome.core.lyrics.ui.rememberLyricsControlsAutoHideState
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerContentRevealProvider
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
import com.amplayer.navidrome.ui.plugin.resolvePluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toRemediationActionLabelRes
import com.amplayer.navidrome.ui.rememberHighRefreshBurstController
import com.amplayer.navidrome.ui.rememberSystemVolumeController
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentSetOf
import ui.feice.mochi.basic.Text

internal enum class NowPlayingSubView {
    CONTROLS,
    QUEUE,
    LYRICS,
}

internal fun NowPlayingSubView.toDetailPanel(): NowPlayingDetailSwitchMath.Panel =
    if (this == NowPlayingSubView.QUEUE) {
        NowPlayingDetailSwitchMath.Panel.QUEUE
    } else {
        NowPlayingDetailSwitchMath.Panel.LYRICS
    }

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
    sleepTimerSource: SleepTimerSource? = null,
    eqState: EqualizerState = EqualizerState(),
    downloadedSongIds: ImmutableSet<String> = persistentSetOf(),
    positionSource: PlaybackPositionSource? = null,
    openQueueRequestEpoch: Int = 0,
    nowPlayingBadgeMode: NowPlayingBadgeMode = NowPlayingBadgeMode.Default,
    canSyncRemotePlayQueue: Boolean = false,
    isSyncingRemotePlayQueue: Boolean = false,
    remotePlayQueuePrompt: RemotePlayQueuePrompt? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val motionConfig = LocalAmMotionConfig.current
    val contextMenu = LocalAmContextMenuState.current
    val toastController = LocalWeiloToastController.current
    val revealProvider = LocalMiniPlayerContentRevealProvider.current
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

    var subView by rememberSaveable { mutableStateOf(NowPlayingSubView.CONTROLS) }
    var lastDetailSubView by rememberSaveable { mutableStateOf(NowPlayingSubView.QUEUE) }
    val detailProgress = remember { Animatable(if (subView == NowPlayingSubView.CONTROLS) 0f else 1f) }
    // Continuous panel switch progress between Live Lyrics (`0f`) and Queue (`1f`)
    val detailPanelProgress = remember {
        Animatable(NowPlayingDetailSwitchMath.targetProgressFor(lastDetailSubView.toDetailPanel()))
    }
    var fullScreenRootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var compactHeaderArtRect by remember { mutableStateOf<Rect?>(null) }
    var controlsGoToAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var compactGoToAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var qualityBadgeAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var extrasAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var goToOpenedFromCompactHeader by rememberSaveable { mutableStateOf(false) }
    var wideRightPanel by rememberSaveable { mutableStateOf(NowPlayingSubView.QUEUE) }
    val widePanelProgress = remember {
        Animatable(NowPlayingDetailSwitchMath.targetProgressFor(wideRightPanel.toDetailPanel()))
    }
    LaunchedEffect(openQueueRequestEpoch) {
        if (openQueueRequestEpoch > 0) {
            subView = NowPlayingSubView.QUEUE
            lastDetailSubView = NowPlayingSubView.QUEUE
            wideRightPanel = NowPlayingSubView.QUEUE
        }
    }
    val currentSong = playbackState.currentSong
    var showQualityDialog by remember(currentSong?.serverId, currentSong?.id) { mutableStateOf(false) }
    var showArtworkViewer by remember(currentSong?.serverId, currentSong?.id) { mutableStateOf(false) }
    var showRatingPopover by remember(currentSong?.serverId, currentSong?.id) { mutableStateOf(false) }
    var ratingAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var showExtrasSheet by rememberSaveable { mutableStateOf(false) }
    var showHifiDspSheet by rememberSaveable { mutableStateOf(false) }
    var showGoToSheet by rememberSaveable { mutableStateOf(false) }
    var isNavigatingGoToCollapse by remember { mutableStateOf(false) }
    var showHistorySection by rememberSaveable { mutableStateOf(false) }
    var shareSheetInitialLine by remember { mutableStateOf<Int?>(null) }
    var showShareSheet by rememberSaveable { mutableStateOf(false) }
    var showLyricsControlsSheet by rememberSaveable { mutableStateOf(false) }
    var isQualityOverlayMounted by remember { mutableStateOf(false) }
    var isRatingOverlayMounted by remember { mutableStateOf(false) }
    var isExtrasOverlayMounted by remember { mutableStateOf(false) }
    var isHifiDspOverlayMounted by remember { mutableStateOf(false) }
    var isShareOverlayMounted by remember { mutableStateOf(false) }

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

    val activeDetailSubView = if (subView != NowPlayingSubView.CONTROLS) subView else lastDetailSubView
    val isPortraitSubViewActive = !isWideLayout && subView != NowPlayingSubView.CONTROLS
    val isLyricsMode = if (isWideLayout) {
        wideRightPanel == NowPlayingSubView.LYRICS
    } else {
        subView == NowPlayingSubView.LYRICS
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    var isHostStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isHostStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        isHostStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val mediaInfo = rememberPlayerMediaInfo(
        song = currentSong,
        playbackState = playbackState,
        shouldProbeSource = isExpanded && showQualityDialog && isHostStarted,
        includeDetails = NowPlayingGlassOverlayMath.shouldIncludeSignalPathDetails(
            isExpanded = isExpanded,
            showQualityDialog = showQualityDialog,
            isQualityOverlayMounted = isQualityOverlayMounted,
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
    val hasAnyModalOverlayOpen = (showGoToSheet && !isNavigatingGoToCollapse) ||
        showQualityDialog ||
        showRatingPopover ||
        showExtrasSheet ||
        showHifiDspSheet ||
        showShareSheet ||
        showLyricsControlsSheet ||
        showArtworkViewer
    val isSubViewActiveForSheet = isPortraitSubViewActive || hasAnyModalOverlayOpen
    val isPortraitLyricsActive = !isWideLayout && subView == NowPlayingSubView.LYRICS
    val isLyricsAutoHideBlocked = showGoToSheet ||
        showRatingPopover ||
        showHifiDspSheet ||
        showArtworkViewer ||
        LyricsControlsAutoHideMath.isAutoHideBlocked(
            showQualityDialog = showQualityDialog,
            showExtrasSheet = showExtrasSheet,
            showShareSheet = showShareSheet,
            isContextMenuVisible = contextMenu?.isOverlayActive == true,
            showLyricsControlsSheet = showLyricsControlsSheet,
        )
    val lyricsControlsShown = !isPortraitLyricsActive || lyricsControlsState.controlsVisible
    val controlsFadeShiftState = animateFloatAsState(
        targetValue = if (lyricsControlsShown) {
            LyricsControlsAutoHideMath.CONTROLS_FADE_SHIFT_SHOWN
        } else {
            LyricsControlsAutoHideMath.CONTROLS_FADE_SHIFT_HIDDEN
        },
        animationSpec = appleMusicLyricsControlsFadeSpring(
            controlsVisible = lyricsControlsShown,
            motionConfig = motionConfig,
        ),
        label = "lyrics_controls_fade_shift",
    )

    LaunchedEffect(isSubViewActiveForSheet) {
        morphCallbacks.onSubViewActiveChanged?.invoke(isSubViewActiveForSheet)
    }

    LaunchedEffect(isPortraitSubViewActive) {
        morphCallbacks.onCompactArtworkAnchorActiveChanged?.invoke(isPortraitSubViewActive)
        if (!isPortraitSubViewActive) {
            morphCallbacks.onCompactArtworkBoundsChanged?.invoke(null)
        } else {
            compactHeaderArtRect?.let { morphCallbacks.onCompactArtworkBoundsChanged?.invoke(it) }
        }
    }

    LaunchedEffect(isLyricsPanelVisible) {
        currentOnLyricsPanelVisibleChanged?.invoke(isLyricsPanelVisible)
    }

    DisposableEffect(Unit) {
        onDispose {
            currentOnLyricsPanelVisibleChanged?.invoke(false)
            morphCallbacks.onSubViewActiveChanged?.invoke(false)
            morphCallbacks.onCompactArtworkAnchorActiveChanged?.invoke(false)
            morphCallbacks.onCompactArtworkBoundsChanged?.invoke(null)
        }
    }

    LaunchedEffect(subView, isExpanded) {
        if (subView == NowPlayingSubView.LYRICS || !isExpanded) {
            lyricsControlsState.onEnterLyrics()
        }
        if (!isExpanded) {
            showQualityDialog = false
            showRatingPopover = false
            showArtworkViewer = false
            showExtrasSheet = false
            showHifiDspSheet = false
            showGoToSheet = false
            showShareSheet = false
            showLyricsControlsSheet = false
            isNavigatingGoToCollapse = false
        }
    }

    LaunchedEffect(isExpanded, isLyricsMode) {
        if (!isExpanded || !isLyricsMode) {
            showLyricsControlsSheet = false
        }
    }

    LaunchedEffect(showGoToSheet) {
        if (!showGoToSheet) {
            isNavigatingGoToCollapse = false
        }
    }

    BackHandler(
        enabled = isExpanded &&
            !isWideLayout &&
            subView != NowPlayingSubView.CONTROLS &&
            !hasAnyModalOverlayOpen &&
            contextMenu?.isVisible != true,
    ) {
        subView = NowPlayingSubView.CONTROLS
    }

    BackHandler(
        enabled = isExpanded &&
            showGoToSheet &&
            !showQualityDialog &&
            !showRatingPopover &&
            !showExtrasSheet &&
            !showHifiDspSheet &&
            !showShareSheet &&
            !showLyricsControlsSheet &&
            !showArtworkViewer &&
            contextMenu?.isVisible != true,
    ) {
        showGoToSheet = false
    }

    BackHandler(
        enabled = isExpanded &&
            showLyricsControlsSheet &&
            !showShareSheet &&
            !showQualityDialog &&
            !showRatingPopover &&
            !showExtrasSheet &&
            !showHifiDspSheet &&
            !showArtworkViewer &&
            contextMenu?.isVisible != true,
    ) {
        showLyricsControlsSheet = false
    }

    LyricsControlsAutoHideEffect(
        state = lyricsControlsState,
        isExpanded = isExpanded,
        isLyricsActive = isPortraitLyricsActive,
        isPlaying = playbackState.isPlaying,
        isAutoHideBlocked = isLyricsAutoHideBlocked,
        interactionResetKey = lyricsControlsInteractionEpoch,
    )

    LaunchedEffect(subView) {
        if (subView != NowPlayingSubView.CONTROLS) {
            lastDetailSubView = subView
        }
    }

    val activeDetailTargetPanel = activeDetailSubView.toDetailPanel()
    val wideTargetPanel = wideRightPanel.toDetailPanel()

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

    LaunchedEffect(subView, motionConfig) {
        val target = if (subView == NowPlayingSubView.CONTROLS) 0f else 1f
        detailProgress.animateTo(
            targetValue = target,
            animationSpec = spring(
                dampingRatio = SUBVIEW_TRANSITION_DAMPING,
                stiffness = motionConfig.effectiveStiffness(SUBVIEW_TRANSITION_STIFFNESS),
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
            showRatingPopover = true
        }
    } else {
        null
    }

    val goToOverlayState = NowPlayingGoToOverlayState(
        showGoToSheet = showGoToSheet,
        openedFromCompactHeader = goToOpenedFromCompactHeader,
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
            onNavigatingGoToCollapseChanged = { isNavigatingGoToCollapse = it },
            onLyricsControlsInteraction = { lyricsControlsInteractionEpoch += 1 },
            onOpenLyricsControlsSheet = { showLyricsControlsSheet = true },
            onOpenShareSheet = { shareSheetInitialLine = it; showShareSheet = true },
            onDismissGoToSheet = { showGoToSheet = false },
            onShowGoToSheetFallback = { activeAnchor, fromCompactHeader ->
                if (activeAnchor != null) {
                    if (fromCompactHeader) compactGoToAnchorRect = activeAnchor else controlsGoToAnchorRect = activeAnchor
                }
                goToOpenedFromCompactHeader = fromCompactHeader
                showGoToSheet = true
            },
            canRateSong = transportActions.canRateSong,
            onOpenRatingPopover = {
                ratingAnchorRect = null
                lyricsControlsInteractionEpoch += 1
                showRatingPopover = true
            },
        ),
    )

    val glassPalette = remember(ambient.palette) { ambient.palette.toLiquidGlassPalette() }
    val isAnchoredOverlayMounted = isQualityOverlayMounted ||
        isRatingOverlayMounted ||
        isExtrasOverlayMounted ||
        isHifiDspOverlayMounted
    val isMenuBackdropActive = NowPlayingGlassOverlayMath.shouldKeepMenuBackdropActive(
        isContextMenuActive = contextMenu?.isOverlayActive == true,
        showGoToSheet = showGoToSheet,
        showQualityDialog = showQualityDialog,
        isQualityOverlayMounted = isQualityOverlayMounted,
        showExtrasSheet = showExtrasSheet,
        isExtrasOverlayMounted = isExtrasOverlayMounted,
        showHifiDspSheet = showHifiDspSheet,
        isHifiDspOverlayMounted = isHifiDspOverlayMounted,
        showRatingPopover = showRatingPopover,
        isRatingOverlayMounted = isRatingOverlayMounted,
    )
    val shouldFreezeMenuBackdrop = NowPlayingGlassOverlayMath.shouldFreezeAnchoredOverlayBackdrop(
        isContextMenuActive = contextMenu?.isOverlayActive == true,
        showGoToSheet = showGoToSheet,
        isAnchoredOverlayMounted = isAnchoredOverlayMounted,
    )
    val isInternalBackdropNeeded = isMorphSettled &&
        (subView != NowPlayingSubView.CONTROLS || isWideLayout || playbackState.errorMessage != null)
    val allowLyricsBackdropThrottleStatic = isExpanded &&
        isMorphSettled &&
        !isWideLayout &&
        subView == NowPlayingSubView.LYRICS &&
        !showLyricsControlsSheet &&
        !isLyricsAutoHideBlocked &&
        !isAnchoredOverlayMounted &&
        playbackState.errorMessage == null &&
        lyricsState.track?.isEmpty != true
    val isPortraitLyricsFocusFrozen = allowLyricsBackdropThrottleStatic && !lyricsControlsShown
    val lyricsBackdropEpochNanos = remember(
        ambient.palette,
        ambient.bitmap,
        colors.isDark,
        colors.isOled,
        subView,
        allowLyricsBackdropThrottleStatic,
        lyricsControlsShown,
    ) {
        System.nanoTime()
    }
    val baseGlassEnv = LocalLiquidGlassEnvironment.current
    val nowPlayingGlassEnv = remember(baseGlassEnv) {
        resolveNowPlayingLiquidGlassEnvironment(baseGlassEnv)
    }
    CompositionLocalProvider(
        LocalLiquidGlassEnvironment provides nowPlayingGlassEnv,
        LocalLiquidGlassPalette provides glassPalette,
    ) {
        ProvideWeiloMochiBackdrop(nowPlayingMenuBackdrop) {
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .onGloballyPositioned { coords ->
                        fullScreenRootCoords = coords
                    }
                    .testTag("now_playing_console"),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .liquidGlassSource(
                            backdrop = nowPlayingMenuBackdrop,
                            enabled = isMenuBackdropActive,
                            freezeRecording = { shouldFreezeMenuBackdrop },
                        ),
                ) {
                    NowPlayingBackdropLayer(
                        ambient = ambient,
                        coverArtId = currentSong?.coverArtId ?: "default",
                        isPlaying = playbackState.isPlaying,
                        isExpanded = isExpanded && isMorphSettled,
                        isDarkTheme = colors.isDark,
                        isOledMode = colors.isOled,
                        isWideLayout = isWideLayout,
                        detailProgressProvider = { detailProgress.value },
                        isPausedByModal = isLyricsAutoHideBlocked || isAnchoredOverlayMounted,
                        cacheFramesAcrossHighRefresh = isLyricsHighRefreshBurstActive,
                        modifier = Modifier
                            .fillMaxSize()
                            .liquidGlassSource(
                                backdrop = activeNowPlayingBackdrop,
                                enabled = isInternalBackdropNeeded,
                                freezeRecording = {
                                    shouldFreezeLyricsBackdropRecording(
                                        isPortraitLyricsFocusFrozen = isPortraitLyricsFocusFrozen,
                                        allowLyricsBackdropThrottleStatic = allowLyricsBackdropThrottleStatic,
                                        isDetailProgressRunning = detailProgress.isRunning,
                                        detailProgressValue = detailProgress.value,
                                        elapsedNanos = System.nanoTime() - lyricsBackdropEpochNanos,
                                    )
                                },
                            )
                            .testTag("fluid_artwork_background"),
                    )

                    CompositionLocalProvider(LocalLiquidBackdrop provides activeNowPlayingBackdrop) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding(),
                        ) {
                            // Top sheet drag handle bar + collapse target
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .graphicsLayer {
                                        val t1 = computeRevealStage1(revealProvider())
                                        alpha = PlayerSheetMotionMath.smoothstep(t1)
                                        translationY = (1f - PlayerSheetMotionMath.easeOutCubic(t1)) * 14.dp.toPx()
                                    }
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = onCollapse,
                                    )
                                    .testTag("now_playing_back")
                                    .padding(top = 8.dp, bottom = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(54.dp)
                                        .height(5.dp)
                                        .clip(AmShapes.Pill)
                                        .background(Color.White.copy(alpha = 0.40f)),
                                )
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
                                        text = error,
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

                            val renderQueuePanel: @Composable (Modifier) -> Unit = { queueModifier ->
                                NowPlayingQueueView(
                                    playbackState = playbackState,
                                    recentHistory = recentHistory,
                                    showHistorySection = showHistorySection,
                                    onToggleHistory = { showHistorySection = !showHistorySection },
                                    onToggleShuffle = transportActions.onToggleShuffle,
                                    onCycleRepeatMode = transportActions.onCycleRepeatMode,
                                    onToggleAutoplay = transportActions.onToggleAutoplay,
                                    onSkipToQueueIndex = queueActions.onSkipToQueueIndex,
                                    onRemoveQueueItem = queueActions.onRemoveQueueItem,
                                    onMoveQueueItem = queueActions.onMoveQueueItem,
                                    onPlayHistorySong = queueActions.onPlayHistorySong,
                                    canSyncRemotePlayQueue = canSyncRemotePlayQueue,
                                    isSyncingRemotePlayQueue = isSyncingRemotePlayQueue,
                                    remotePlayQueuePrompt = remotePlayQueuePrompt,
                                    onSyncRemotePlayQueueNow = queueActions.onSyncRemotePlayQueueNow,
                                    onAdoptRemotePlayQueue = queueActions.onAdoptRemotePlayQueue,
                                    onDismissRemotePlayQueuePrompt = queueActions.onDismissRemotePlayQueuePrompt,
                                    modifier = queueModifier,
                                )
                            }

                            val stageMediaState = NowPlayingStageMediaState(
                                currentSong = currentSong,
                                playbackState = playbackState,
                                playbackSettings = playbackSettings,
                                lyricsState = lyricsState,
                                mediaInfo = mediaInfo,
                                ambient = ambient,
                            )

                            if (isWideLayout) {
                                NowPlayingLandscapeLayout(
                                    mediaState = stageMediaState,
                                    chromeState = NowPlayingLandscapeChromeState(
                                        isExpanded = isExpanded,
                                        isMorphSettled = isMorphSettled,
                                        isMenuBackdropActive = isMenuBackdropActive,
                                        volumeLevel = volumeController.volumeFraction,
                                        wideRightPanel = wideRightPanel,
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
                                        onSelectWideRightPanel = { wideRightPanel = it },
                                        onVolumeChange = volumeController::setVolumeFraction,
                                        onQualityBadgeClick = { showQualityDialog = true },
                                        onQualityBadgeBoundsChanged = { qualityBadgeAnchorRect = it },
                                        onOpenMoreMenu = menuHandlers.openCurrentSongMenu,
                                        onLongPressFavorite = openFavoriteLongPressRating,
                                        onOpenGoToMenu = menuHandlers.openGoToMenu,
                                        onOpenGoToSheet = menuHandlers.openGoToSheet,
                                        onHeroArtworkBoundsChanged = morphCallbacks.onHeroArtworkBoundsChanged,
                                        onGoToAnchorBoundsChanged = { controlsGoToAnchorRect = it },
                                        onArtworkClick = { if (isMorphSettled && !currentSong?.coverArtId.isNullOrBlank()) showArtworkViewer = true },
                                        onOpenShareSheet = { shareSheetInitialLine = it; showShareSheet = true },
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
                                        showExtrasSheet = showExtrasSheet,
                                        showHifiDspSheet = showHifiDspSheet,
                                        subView = subView,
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
                                        onSubViewChange = { subView = it },
                                        onHeroArtworkBoundsChanged = morphCallbacks.onHeroArtworkBoundsChanged,
                                        onCompactArtworkBoundsChanged = morphCallbacks.onCompactArtworkBoundsChanged,
                                        onCompactHeaderArtRectChanged = { compactHeaderArtRect = it },
                                        onControlsGoToAnchorRectChanged = { controlsGoToAnchorRect = it },
                                        onCompactGoToAnchorRectChanged = { compactGoToAnchorRect = it },
                                        onQualityBadgeAnchorRectChanged = { qualityBadgeAnchorRect = it },
                                        onExtrasAnchorRectChanged = { extrasAnchorRect = it },
                                        onVolumeChange = volumeController::setVolumeFraction,
                                        onOpenQualityDialog = { showQualityDialog = true },
                                        onOpenExtrasSheet = { showExtrasSheet = true },
                                        onOpenArtworkViewer = { if (isMorphSettled && !currentSong?.coverArtId.isNullOrBlank()) showArtworkViewer = true },
                                        onOpenMoreMenu = menuHandlers.openCurrentSongMenu,
                                        onLongPressFavorite = openFavoriteLongPressRating,
                                        onOpenGoToMenu = menuHandlers.openGoToMenu,
                                        onOpenGoToSheet = menuHandlers.openGoToSheet,
                                        onLyricsControlsInteraction = { lyricsControlsInteractionEpoch += 1 },
                                        onActiveLyricsLineIndexChanged = { activeLyricsLineIndex = it },
                                        onOpenShareSheet = { shareSheetInitialLine = it; showShareSheet = true },
                                        onLyricsHighRefreshMotionChanged = onLyricsHighRefreshMotionChanged,
                                    ),
                                    renderQueuePanel = renderQueuePanel,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        LyricsControlsSheet(
                            visible = isExpanded && isLyricsMode && showLyricsControlsSheet,
                            uiState = lyricsState,
                            onDismiss = {
                                lyricsControlsInteractionEpoch += 1
                                showLyricsControlsSheet = false
                            },
                            onToggleInactiveLineBlur = {
                                lyricsControlsInteractionEpoch += 1
                                lyricsActions.onToggleInactiveLineBlur()
                            },
                            onToggleKeepScreenOn = {
                                lyricsControlsInteractionEpoch += 1
                                lyricsActions.onToggleKeepScreenOn()
                            },
                            onAdjustOffsetMs = { deltaMs ->
                                lyricsControlsInteractionEpoch += 1
                                lyricsActions.onAdjustOffsetMs(deltaMs)
                            },
                            onResetOffsetMs = {
                                lyricsControlsInteractionEpoch += 1
                                lyricsActions.onResetOffsetMs()
                            },
                            onShareLyrics = {
                                lyricsControlsInteractionEpoch += 1
                                showLyricsControlsSheet = false
                                val hasShareableLyrics = lyricsState.track?.let { !it.isEmpty } == true
                                if (hasShareableLyrics) {
                                    shareSheetInitialLine = activeLyricsLineIndex.takeIf { it >= 0 }
                                    showShareSheet = true
                                } else {
                                    toastController.showInfo(context.getString(R.string.player_lyrics_share_unavailable))
                                }
                            },
                            onRetryFetch = {
                                lyricsControlsInteractionEpoch += 1
                                lyricsActions.onRetryFetch()
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                NowPlayingModalOverlays(
                    currentSong = currentSong,
                    playbackState = playbackState,
                    playbackSettings = playbackSettings,
                    lyricsState = lyricsState,
                    mediaInfo = mediaInfo,
                    ambient = ambient,
                    isExpanded = isExpanded,
                    sleepTimerSource = sleepTimerSource,
                    nowPlayingMenuBackdrop = nowPlayingMenuBackdrop,
                    audioActions = audioActions,
                    navigationActions = navigationActions,
                    goToState = goToOverlayState,
                    goToActions = NowPlayingGoToOverlayActions(
                        navigateAndCollapseGracefully = menuHandlers.navigateAndCollapseGracefully,
                        onDismissGoToSheet = { showGoToSheet = false },
                    ),
                    qualityState = NowPlayingQualityOverlayState(showDialog = showQualityDialog, anchorRect = qualityBadgeAnchorRect, badgeMode = nowPlayingBadgeMode),
                    qualityActions = NowPlayingQualityOverlayActions(
                        onDismiss = { showQualityDialog = false },
                        onMountedChanged = { isQualityOverlayMounted = it },
                    ),
                    extrasState = NowPlayingExtrasOverlayState(
                        showExtrasSheet = showExtrasSheet, showHifiDspSheet = showHifiDspSheet,
                        anchorRect = extrasAnchorRect, sleepTimerState = sleepTimerState, eqState = eqState,
                    ),
                    extrasActions = NowPlayingExtrasOverlayActions(
                        onOpenHifiDsp = { showHifiDspSheet = true },
                        onDismissExtrasSheet = { showExtrasSheet = false }, onExtrasOverlayMountedChanged = { isExtrasOverlayMounted = it },
                        onDismissHifiDspSheet = { showHifiDspSheet = false }, onHifiDspOverlayMountedChanged = { isHifiDspOverlayMounted = it },
                    ),
                    shareState = NowPlayingShareOverlayState(showShareSheet = showShareSheet, initialLineIndex = shareSheetInitialLine, isOverlayMounted = isShareOverlayMounted),
                    shareActions = NowPlayingShareOverlayActions(
                        onDismiss = { showShareSheet = false },
                        onMountedChanged = { isShareOverlayMounted = it },
                    ),
                    artworkViewer = NowPlayingArtworkViewerOverlay(showViewer = showArtworkViewer, onDismiss = { showArtworkViewer = false }),
                    showRatingPopover = showRatingPopover,
                    ratingAnchorRect = ratingAnchorRect,
                    onSelectSongRating = transportActions.onRateSong,
                    onDismissRatingPopover = { showRatingPopover = false },
                    onRatingOverlayMountedChanged = { isRatingOverlayMounted = it },
                )
            }
        }
    }
}

@Composable
private fun NowPlayingBackdropLayer(
    ambient: AmbientArtworkState,
    coverArtId: String,
    isPlaying: Boolean,
    isExpanded: Boolean,
    isDarkTheme: Boolean,
    isOledMode: Boolean,
    isWideLayout: Boolean,
    detailProgressProvider: () -> Float,
    isPausedByModal: Boolean,
    cacheFramesAcrossHighRefresh: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val darkenBoost by remember(isWideLayout, detailProgressProvider) {
        derivedStateOf {
            if (isWideLayout) {
                0.14f
            } else {
                val raw = detailProgressProvider().coerceIn(0f, 1f)
                val snapped = when {
                    raw <= 0.005f -> 0f
                    raw >= 0.995f -> 1f
                    else -> (raw * 16f + 0.5f).toInt() / 16f
                }
                0.25f * snapped
            }
        }
    }
    FluidArtworkBackground(
        palette = ambient.palette,
        coverArtId = coverArtId,
        isPlaying = isPlaying,
        isExpanded = isExpanded,
        isDarkTheme = isDarkTheme,
        isOledMode = isOledMode,
        darkenBoost = darkenBoost,
        isPausedByModal = isPausedByModal,
        artworkBitmap = ambient.bitmap,
        cacheFramesAcrossHighRefresh = cacheFramesAcrossHighRefresh,
        modifier = modifier,
    )
}

internal const val SUBVIEW_TRANSITION_DAMPING: Float = 0.94f
internal const val SUBVIEW_TRANSITION_STIFFNESS: Float = 210f

internal const val LYRICS_BACKDROP_WARMUP_NANOS: Long = 1_100_000_000L
internal const val LYRICS_BACKDROP_THROTTLE_PERIOD_NANOS: Long = 400_000_000L
internal const val LYRICS_BACKDROP_CAPTURE_WINDOW_NANOS: Long = 34_000_000L

/**
 * Gates offscreen [activeNowPlayingBackdrop] recording on the Lyrics screen:
 * - Freezes completely in Portrait Lyrics Focus Mode (`!lyricsControlsShown`) when no glass console
 *   or modal needs live backdrop refraction.
 * - While controls are visible and settled on Lyrics, throttles full-screen backdrop capture to
 *   `2.5Hz` (`34ms` window every `400ms`) after the initial `1.1s` warmup so slow fluid drift stays
 *   smooth behind glass controls with minimal GPU bandwidth.
 */
internal fun shouldFreezeLyricsBackdropRecording(
    isPortraitLyricsFocusFrozen: Boolean,
    allowLyricsBackdropThrottleStatic: Boolean,
    isDetailProgressRunning: Boolean,
    detailProgressValue: Float,
    elapsedNanos: Long,
): Boolean {
    if (isDetailProgressRunning || detailProgressValue < 0.995f) return false
    if (isPortraitLyricsFocusFrozen) return true
    if (!allowLyricsBackdropThrottleStatic) return false
    val safeElapsed = elapsedNanos.coerceAtLeast(0L)
    if (safeElapsed < LYRICS_BACKDROP_WARMUP_NANOS) return false
    return ((safeElapsed - LYRICS_BACKDROP_WARMUP_NANOS) % LYRICS_BACKDROP_THROTTLE_PERIOD_NANOS) >=
        LYRICS_BACKDROP_CAPTURE_WINDOW_NANOS
}
