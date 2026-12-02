package com.amplayer.navidrome.ui.player

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.fluid.FluidArtworkBackground
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.toLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.components.onArtworkGlassPill
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.lyrics.share.CoverBitmapProvider
import com.amplayer.navidrome.core.lyrics.share.LyricsShareCardSheet
import com.amplayer.navidrome.core.lyrics.ui.LyricsControlsAutoHideEffect
import com.amplayer.navidrome.core.lyrics.ui.LyricsControlsAutoHideMath
import com.amplayer.navidrome.core.lyrics.ui.LyricsControlsSheet
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.lyrics.ui.NowPlayingLyricsSlot
import com.amplayer.navidrome.core.lyrics.ui.PositionProvider
import com.amplayer.navidrome.core.lyrics.ui.appleMusicLyricsControlsFadeSpring
import com.amplayer.navidrome.core.lyrics.ui.rememberLyricsControlsAutoHideState
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerContentRevealProvider
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.ui.AmbientArtworkState
import com.amplayer.navidrome.ui.PlayerSheetMotionMath
import com.amplayer.navidrome.ui.PrewarmQueueArtwork
import com.amplayer.navidrome.ui.SongDownloadActionOutcome
import com.amplayer.navidrome.ui.formatLyricsControlsSubtitle
import com.amplayer.navidrome.ui.prewarmAmbientArtwork
import com.amplayer.navidrome.ui.resolveSongDownloadActionOutcome
import com.amplayer.navidrome.ui.common.ShareMediaHelper
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.rememberSystemVolumeController
import com.amplayer.navidrome.ui.showSongMenu
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class NowPlayingSubView {
    CONTROLS,
    QUEUE,
    LYRICS,
}

internal fun resolveLyricsPanelVisible(
    isExpanded: Boolean,
    isLyricsMode: Boolean,
    isHostStarted: Boolean,
): Boolean = isExpanded && isLyricsMode && isHostStarted

/**
 * Thin coordinator for the full-screen Apple Music Now Playing experience (`M4` + `M5`):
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
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeatMode: () -> Unit,
    onToggleAutoplay: () -> Unit,
    onToggleFavoriteCurrent: () -> Unit,
    onToggleFavoriteSong: (Song) -> Unit,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
    onSkipToQueueIndex: (Int) -> Unit,
    onRemoveQueueItem: (String) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onPlayHistorySong: ((Song) -> Unit)? = null,
    onUpdateCrossfadeDurationSec: (Int) -> Unit,
    onToggleLyricsTranslation: () -> Unit,
    onToggleLyricsRomanization: () -> Unit,
    onAdjustLyricsOffsetMs: (Long) -> Unit,
    onResetLyricsOffsetMs: () -> Unit,
    onRetryLyricsFetch: () -> Unit,
    onGoToAlbum: (ServerId, String) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onPrepareGoToAlbum: ((ServerId, String, Album?) -> Unit)? = null,
    onPrepareGoToArtists: ((ServerId, ImmutableList<ArtistRef>) -> Unit)? = null,
    onShowMediaInfo: (Song) -> Unit,
    onDismissError: () -> Unit,
    sleepTimerState: SleepTimerState = SleepTimerState(),
    hasActiveSleepTimer: Boolean = sleepTimerState.isActive,
    sleepTimerSource: SleepTimerSource? = null,
    eqState: EqualizerState = EqualizerState(),
    onStartSleepTimer: (Int) -> Unit = {},
    onStartSleepTimerEndOfTrack: () -> Unit = {},
    onCancelSleepTimer: () -> Unit = {},
    onSetPlaybackSpeed: (Float) -> Unit = {},
    onSetLockPitch: (Boolean) -> Unit = {},
    onSetEqEnabled: (Boolean) -> Unit = {},
    onSelectEqPreset: (EqPreset) -> Unit = {},
    onSetEqBandLevel: (Int, Int) -> Unit = { _, _ -> },
    onCreateSystemEqIntent: () -> Intent = { Intent() },
    onHeroArtworkBoundsChanged: ((Rect) -> Unit)? = null,
    downloadedSongIds: ImmutableSet<String> = persistentSetOf(),
    onDownloadSong: ((Song) -> Unit)? = null,
    onCompactArtworkBoundsChanged: ((Rect?) -> Unit)? = null,
    onSubViewActiveChanged: ((Boolean) -> Unit)? = null,
    onCompactArtworkAnchorActiveChanged: ((Boolean) -> Unit)? = null,
    onLyricsPanelVisibleChanged: ((Boolean) -> Unit)? = null,
    positionSource: PlaybackPositionSource? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val colors = AmTheme.colors
    val motionConfig = LocalAmMotionConfig.current
    val density = LocalDensity.current
    val haptics = rememberAmHaptics()
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
    val revealProvider = LocalMiniPlayerContentRevealProvider.current
    val volumeController = rememberSystemVolumeController()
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
        Animatable(if (lastDetailSubView == NowPlayingSubView.QUEUE) 1f else 0f)
    }
    var fullScreenRootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var controlsHeroRect by remember { mutableStateOf<Rect?>(null) }
    var compactHeaderArtRect by remember { mutableStateOf<Rect?>(null) }
    var controlsGoToAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var compactGoToAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var goToOpenedFromCompactHeader by rememberSaveable { mutableStateOf(false) }
    var stageOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var wideRightPanel by rememberSaveable { mutableStateOf(NowPlayingSubView.QUEUE) }
    val widePanelProgress = remember {
        Animatable(if (wideRightPanel == NowPlayingSubView.QUEUE) 1f else 0f)
    }
    val currentSong = playbackState.currentSong
    var showQualityDialog by remember(currentSong?.serverId, currentSong?.id) { mutableStateOf(false) }
    val mediaInfo = rememberPlayerMediaInfo(
        song = currentSong,
        playbackState = playbackState,
        shouldProbeSource = isExpanded && showQualityDialog,
    )
    var showExtrasSheet by rememberSaveable { mutableStateOf(false) }
    var showGoToSheet by rememberSaveable { mutableStateOf(false) }
    var isNavigatingGoToCollapse by remember { mutableStateOf(false) }
    var showHistorySection by rememberSaveable { mutableStateOf(false) }
    var shareSheetInitialLine by remember { mutableStateOf<Int?>(null) }
    var showShareSheet by rememberSaveable { mutableStateOf(false) }
    var showLyricsControlsSheet by rememberSaveable { mutableStateOf(false) }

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
    var lyricsViewportTopInRoot by remember { mutableStateOf<Float?>(null) }
    var lastMeasuredLyricsScrubberTopInRoot by remember { mutableStateOf<Float?>(null) }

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
    val isLyricsPanelVisible = resolveLyricsPanelVisible(
        isExpanded = isExpanded,
        isLyricsMode = isLyricsMode,
        isHostStarted = isHostStarted,
    )
    val currentOnLyricsPanelVisibleChanged by rememberUpdatedState(onLyricsPanelVisibleChanged)
    val isSubViewActiveForSheet = isPortraitSubViewActive ||
        (showGoToSheet && !isNavigatingGoToCollapse) ||
        showShareSheet ||
        showLyricsControlsSheet
    val isPortraitLyricsActive = !isWideLayout && subView == NowPlayingSubView.LYRICS
    val isLyricsAutoHideBlocked = showGoToSheet ||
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
        onSubViewActiveChanged?.invoke(isSubViewActiveForSheet)
    }

    LaunchedEffect(isPortraitSubViewActive) {
        onCompactArtworkAnchorActiveChanged?.invoke(isPortraitSubViewActive)
        if (!isPortraitSubViewActive) {
            onCompactArtworkBoundsChanged?.invoke(null)
        } else {
            compactHeaderArtRect?.let { onCompactArtworkBoundsChanged?.invoke(it) }
        }
    }

    LaunchedEffect(isLyricsPanelVisible) {
        currentOnLyricsPanelVisibleChanged?.invoke(isLyricsPanelVisible)
    }

    DisposableEffect(Unit) {
        onDispose {
            currentOnLyricsPanelVisibleChanged?.invoke(false)
            onSubViewActiveChanged?.invoke(false)
            onCompactArtworkAnchorActiveChanged?.invoke(false)
            onCompactArtworkBoundsChanged?.invoke(null)
        }
    }

    LaunchedEffect(subView, isExpanded) {
        if (subView == NowPlayingSubView.LYRICS || !isExpanded) {
            lyricsControlsState.onEnterLyrics()
        }
        if (!isExpanded) {
            showQualityDialog = false
            showGoToSheet = false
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
        enabled = isExpanded && showGoToSheet && contextMenu?.isVisible != true,
    ) {
        showGoToSheet = false
    }

    BackHandler(
        enabled = isExpanded &&
            !isWideLayout &&
            subView != NowPlayingSubView.CONTROLS &&
            !showGoToSheet &&
            !showQualityDialog &&
            !showExtrasSheet &&
            !showShareSheet &&
            !showLyricsControlsSheet &&
            contextMenu?.isVisible != true,
    ) {
        subView = NowPlayingSubView.CONTROLS
    }

    BackHandler(
        enabled = isExpanded &&
            showLyricsControlsSheet &&
            !showShareSheet &&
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

    LaunchedEffect(activeDetailSubView, motionConfig) {
        val targetPanel = if (activeDetailSubView == NowPlayingSubView.QUEUE) 1f else 0f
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
                visibilityThreshold = 0.0001f,
            ),
        )
    }

    LaunchedEffect(wideRightPanel, motionConfig) {
        val targetPanel = if (wideRightPanel == NowPlayingSubView.QUEUE) 1f else 0f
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

    val darkenBoost = when {
        isWideLayout -> 0.14f
        else -> 0.25f * detailProgress.value.coerceIn(0f, 1f)
    }

    val navigationCollapseScope = rememberCoroutineScope()
    val goToTransitionGate = remember { GoToTransitionGate() }
    var pendingGoToJob by remember { mutableStateOf<Job?>(null) }
    val latestSongServerId by rememberUpdatedState(currentSong?.serverId)
    DisposableEffect(Unit) {
        onDispose {
            pendingGoToJob?.cancel()
            pendingGoToJob = null
            goToTransitionGate.flushOnCollapseComplete(activeServerId = latestSongServerId)
        }
    }

    // Two-phase Go-To transition:
    // 1. At t=0ms, warm ONLY the destination route's isolated detail cache (never mutating the
    //    outgoing Album/Artist screen underneath) and start collapsing Now Playing immediately.
    // 2. After the collapse overlap delay (or on collapse unmount if earlier), commit the single
    //    route push so IosParallaxNavHost slides cleanly once from outgoing -> prewarmed target.
    val navigateAndCollapseGracefully: (ServerId, () -> Unit, () -> Unit) -> Unit =
        { targetServerId, prepareDestination, commitDestination ->
            contextMenu?.dismissImmediately()
            isNavigatingGoToCollapse = true
            pendingGoToJob?.cancel()
            pendingGoToJob = null
            val motionScale = navigationCollapseScope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
            val sysAnimScale = runCatching {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f,
                )
            }.getOrDefault(1f)
            val plan = GoToPopoverMath.computeTransitionPlan(
                motionDurationScale = motionScale,
                systemAnimatorScale = sysAnimScale,
                slowMotionFactor = motionConfig.slowMotionFactor,
            )
            val token = goToTransitionGate.schedule(
                targetServerId = targetServerId,
                prepare = prepareDestination,
                commit = commitDestination,
            )
            if (plan.commitImmediately) {
                goToTransitionGate.commitIfPending(
                    token = token,
                    activeServerId = targetServerId,
                )
                onCollapse()
            } else {
                // Pre-warm destination ambient bitmap, HCT palette, and DETAIL_640 cover on
                // background threads while the player sheet collapses cleanly without contention.
                val prewarmCoverId = currentSong?.coverArtId
                val isOled = colors.isOled
                val isDark = colors.isDark
                navigationCollapseScope.launch {
                    prewarmAmbientArtwork(
                        context = context,
                        serverId = targetServerId,
                        coverArtId = prewarmCoverId,
                        isOledMode = isOled,
                        isDarkTheme = isDark,
                    )
                }
                onCollapse()
                pendingGoToJob = navigationCollapseScope.launch {
                    // Normal path: DisposableEffect.onDispose fires at the exact frame
                    // UnifiedMiniPlayerHost completes finalizeCollapseHandoff() (after the cushion
                    // rebound!) and flushes goToTransitionGate with zero contention.
                    // Safety fallback only fires if the sheet stayed mounted after settling collapsed
                    // (never firing if the user caught & re-expanded the sheet mid-collapse).
                    val safetyTimeoutMs = (plan.routePushDelayMs + 480L).coerceIn(680L, 1800L)
                    delay(safetyTimeoutMs)
                    if (expandProgress() <= 0.02f) {
                        goToTransitionGate.commitIfPending(
                            token = token,
                            activeServerId = latestSongServerId,
                        )
                    }
                }
            }
        }

    val openCurrentSongMenu: (Rect, String) -> Unit = { anchorBounds, anchorId ->
        currentSong?.let { song ->
            val hasShareableLyrics = lyricsState.track?.let { !it.isEmpty } == true
            val isSongDownloaded = song.id in downloadedSongIds
            val rootHeight = view.height.coerceAtLeast(1).toFloat()
            val anchorY = (anchorBounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
            contextMenu?.showSongMenu(
                song = song,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = anchorBounds,
                anchorId = anchorId,
                isDarkSurface = true,
                ambientPalette = ambient.palette,
                backdrop = nowPlayingMenuBackdrop,
                context = context,
                isDownloaded = isSongDownloaded,
                accentColor = colors.brandPrimary,
                onPlayNext = onPlayNextSong,
                onPlayLater = onPlayLaterSong,
                onToggleStar = onToggleFavoriteSong,
                onDownload = { target ->
                    val outcome = resolveSongDownloadActionOutcome(
                        isLocalFolder = target.serverId.isLocalFolderId,
                        isDownloaded = target.id in downloadedSongIds,
                        canDownload = onDownloadSong != null,
                    )
                    if (outcome == SongDownloadActionOutcome.START_DOWNLOAD) {
                        onDownloadSong?.invoke(target)
                    }
                    Toast.makeText(context, outcome.toastMessage, Toast.LENGTH_SHORT).show()
                },
                onShare = { target ->
                    ShareMediaHelper.shareSong(context, target)
                },
                onAddToPlaylist = { playlistActions.add(listOf(it)) },
                onGoToAlbum = { srv, id ->
                    val fallbackSummary = buildFallbackAlbumSummary(song, srv, id)
                    navigateAndCollapseGracefully(
                        srv,
                        { onPrepareGoToAlbum?.invoke(srv, id, fallbackSummary) },
                        { onGoToAlbum(srv, id) },
                    )
                },
                onGoToArtists = { srv, refs ->
                    navigateAndCollapseGracefully(
                        srv,
                        { onPrepareGoToArtists?.invoke(srv, refs) },
                        { onGoToArtists(srv, refs) },
                    )
                },
                onShowMediaInfo = onShowMediaInfo,
                mediaInfoLabel = "查看媒体信息",
                showLyricsControls = isLyricsMode,
                lyricsControlsSubtitle = if (isLyricsMode) {
                    formatLyricsControlsSubtitle(lyricsState)
                } else {
                    null
                },
                onOpenLyricsControls = {
                    lyricsControlsInteractionEpoch += 1
                    showLyricsControlsSheet = true
                },
                onShareLyrics = {
                    if (hasShareableLyrics) {
                        lyricsControlsInteractionEpoch += 1
                        shareSheetInitialLine = activeLyricsLineIndex.takeIf { it >= 0 }
                        showShareSheet = true
                    } else {
                        Toast.makeText(context, "当前歌曲暂无可分享歌词", Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
    }

    val openGoToMenu: (Rect?, Boolean, String) -> Unit = { explicitBounds, fromCompactHeader, anchorId ->
        if (contextMenu?.currentRequest?.anchorId == anchorId) {
            lyricsControlsInteractionEpoch += 1
            contextMenu.dismiss()
        } else if (showGoToSheet && goToOpenedFromCompactHeader == fromCompactHeader) {
            lyricsControlsInteractionEpoch += 1
            showGoToSheet = false
        } else {
            val song = currentSong
            if (song != null && resolveGoToTargets(song).hasAnyTarget) {
                lyricsControlsInteractionEpoch += 1
                val activeAnchor = explicitBounds?.takeIf { !it.isEmpty }
                    ?: if (fromCompactHeader) {
                        compactGoToAnchorRect ?: controlsGoToAnchorRect
                    } else {
                        controlsGoToAnchorRect
                    }
                val rootHeight = view.height.coerceAtLeast(1).toFloat()
                val anchorY = activeAnchor?.let { (it.center.y / rootHeight).coerceIn(0.05f, 0.95f) }
                    ?: if (fromCompactHeader) 0.12f else 0.65f
                val shownInHost = contextMenu?.showNowPlayingGoToMenu(
                    song = song,
                    anchorBoundsInRoot = activeAnchor,
                    anchorYFraction = anchorY,
                    anchorId = anchorId,
                    ambientPalette = ambient.palette,
                    backdrop = nowPlayingMenuBackdrop,
                    onGoToAlbum = { srv, albumId ->
                        val fallbackSummary = buildFallbackAlbumSummary(song, srv, albumId)
                        navigateAndCollapseGracefully(
                            srv,
                            { onPrepareGoToAlbum?.invoke(srv, albumId, fallbackSummary) },
                            { onGoToAlbum(srv, albumId) },
                        )
                    },
                    onGoToArtist = { srv, artistRef ->
                        val refs = persistentListOf(artistRef)
                        navigateAndCollapseGracefully(
                            srv,
                            { onPrepareGoToArtists?.invoke(srv, refs) },
                            { onGoToArtists(srv, refs) },
                        )
                    },
                ) ?: false
                if (!shownInHost) {
                    if (activeAnchor != null) {
                        if (fromCompactHeader) {
                            compactGoToAnchorRect = activeAnchor
                        } else {
                            controlsGoToAnchorRect = activeAnchor
                        }
                    }
                    goToOpenedFromCompactHeader = fromCompactHeader
                    showGoToSheet = true
                }
            }
        }
    }
    val openGoToSheet: (Boolean) -> Unit = { fromCompactHeader ->
        val anchorId = if (fromCompactHeader) {
            NOW_PLAYING_COMPACT_GOTO_ANCHOR_ID
        } else {
            NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID
        }
        openGoToMenu(null, fromCompactHeader, anchorId)
    }

    val glassPalette = remember(ambient.palette) { ambient.palette.toLiquidGlassPalette() }
    val isMenuBackdropActive = contextMenu?.isOverlayActive == true || showGoToSheet
    val isInternalBackdropNeeded = isMorphSettled &&
        (subView != NowPlayingSubView.CONTROLS || isWideLayout || playbackState.errorMessage != null)
    CompositionLocalProvider(LocalLiquidGlassPalette provides glassPalette) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .liquidGlassSource(nowPlayingMenuBackdrop, enabled = isMenuBackdropActive)
            .onGloballyPositioned { coords ->
                fullScreenRootCoords = coords
            }
            .testTag("now_playing_console"),
    ) {
        FluidArtworkBackground(
            palette = ambient.palette,
            coverArtId = currentSong?.coverArtId ?: "default",
            isPlaying = playbackState.isPlaying,
            isExpanded = isExpanded && isMorphSettled,
            isDarkTheme = colors.isDark,
            isOledMode = colors.isOled,
            darkenBoost = darkenBoost,
            isPausedByModal = isLyricsAutoHideBlocked,
            artworkBitmap = ambient.bitmap,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = activeNowPlayingBackdrop,
                    enabled = isInternalBackdropNeeded,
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
                    Text(
                        text = "关闭",
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        modifier = Modifier
                            .clickable(onClick = onDismissError)
                            .padding(start = 10.dp),
                    )
                }
            }

            if (isWideLayout) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(start = 28.dp, end = 28.dp, top = 8.dp, bottom = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NowPlayingControlsView(
                        currentSong = currentSong,
                        playbackState = playbackState,
                        mediaInfo = mediaInfo,
                        shadowColor = ambient.palette.artworkShadowColor,
                        expandProgress = expandProgress,
                        positionSource = positionSource,
                        volumeLevel = volumeController.volumeFraction,
                        onSeekTo = onSeekTo,
                        onVolumeChange = volumeController::setVolumeFraction,
                        onQualityBadgeClick = { showQualityDialog = true },
                        onTogglePlayPause = onTogglePlayPause,
                        onSkipPrevious = onSkipPrevious,
                        onSkipNext = onSkipNext,
                        onToggleFavoriteCurrent = onToggleFavoriteCurrent,
                        onOpenMoreMenu = openCurrentSongMenu,
                        onOpenGoToMenu = { bounds, anchorId -> openGoToMenu(bounds, false, anchorId) },
                        goToMenuAnchorId = NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID,
                        onArtistClick = { openGoToSheet(false) },
                        compactSpacing = true,
                        showEmbeddedPlaybackConsole = true,
                        moreMenuAnchorId = "now_playing_more_wide",
                        onHeroArtworkBoundsChanged = onHeroArtworkBoundsChanged,
                        rootCoordinatesProvider = { fullScreenRootCoords },
                        onGoToAnchorBoundsChanged = { controlsGoToAnchorRect = it },
                        marqueeEnabled = isMorphSettled && !isMenuBackdropActive,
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
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WidePanelPill(
                                label = "待播清单",
                                selected = wideRightPanel == NowPlayingSubView.QUEUE,
                                testTag = "now_playing_queue_btn",
                                onClick = {
                                    haptics.tick()
                                    wideRightPanel = NowPlayingSubView.QUEUE
                                },
                            )
                            WidePanelPill(
                                label = "实时歌词",
                                selected = wideRightPanel == NowPlayingSubView.LYRICS,
                                testTag = "now_playing_lyrics_btn",
                                onClick = {
                                    haptics.tick()
                                    wideRightPanel = NowPlayingSubView.LYRICS
                                },
                            )
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                            val isWideQueueProgressMounted by remember {
                                derivedStateOf { widePanelProgress.value > 0.004f }
                            }
                            val isWideLyricsProgressMounted by remember {
                                derivedStateOf { widePanelProgress.value < 0.996f }
                            }
                            val isWideQueueTarget = wideRightPanel == NowPlayingSubView.QUEUE
                            val isWideLyricsTarget = wideRightPanel == NowPlayingSubView.LYRICS
                            val showWideQueue = isWideQueueProgressMounted || isWideQueueTarget
                            val showWideLyrics = isWideLyricsProgressMounted || isWideLyricsTarget

                            if (showWideQueue) {
                                NowPlayingQueueView(
                                    playbackState = playbackState,
                                    recentHistory = recentHistory,
                                    showHistorySection = showHistorySection,
                                    onToggleHistory = { showHistorySection = !showHistorySection },
                                    onToggleShuffle = onToggleShuffle,
                                    onCycleRepeatMode = onCycleRepeatMode,
                                    onToggleAutoplay = onToggleAutoplay,
                                    onSkipToQueueIndex = onSkipToQueueIndex,
                                    onRemoveQueueItem = onRemoveQueueItem,
                                    onMoveQueueItem = onMoveQueueItem,
                                    onPlayHistorySong = onPlayHistorySong,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .zIndex(if (isWideQueueTarget) 1f else 0f)
                                        .blockPointersWhenOutgoing(isOutgoing = !isWideQueueTarget)
                                        .graphicsLayer {
                                            val f = NowPlayingDetailSwitchMath.computeFrame(widePanelProgress.value)
                                            alpha = f.queueAlpha
                                            translationX = f.queueOffsetDp.dp.toPx()
                                            scaleX = f.queueScale
                                            scaleY = f.queueScale
                                        },
                                )
                            }
                            if (showWideLyrics) {
                                NowPlayingLyricsSlot(
                                    lyricsState = lyricsState,
                                    isPlaying = playbackState.isPlaying,
                                    positionProvider = positionProvider,
                                    isExpandedLayout = true,
                                    showInternalBottomControls = false,
                                    isActive = isExpanded && isWideLyricsTarget,
                                    onSeekTo = onSeekTo,
                                    onToggleTranslation = onToggleLyricsTranslation,
                                    onToggleRomanization = onToggleLyricsRomanization,
                                    onAdjustOffsetMs = onAdjustLyricsOffsetMs,
                                    onResetOffsetMs = onResetLyricsOffsetMs,
                                    onRetryFetch = onRetryLyricsFetch,
                                    onOpenShareSheet = { lineIndex ->
                                        shareSheetInitialLine = lineIndex
                                        showShareSheet = true
                                    },
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .zIndex(if (isWideLyricsTarget) 1f else 0f)
                                        .blockPointersWhenOutgoing(isOutgoing = !isWideLyricsTarget)
                                        .graphicsLayer {
                                            val f = NowPlayingDetailSwitchMath.computeFrame(widePanelProgress.value)
                                            alpha = f.lyricsAlpha
                                            translationX = f.lyricsOffsetDp.dp.toPx()
                                            scaleX = f.lyricsScale
                                            scaleY = f.lyricsScale
                                        },
                                )
                            }
                        }
                    }
                }
            } else {
                val p = detailProgress.value.coerceIn(0f, 1f)
                val canMorphArtwork = controlsHeroRect != null && compactHeaderArtRect != null
                val isMorphingArtwork = p in 0.005f..0.995f && canMorphArtwork
                val showControlsLayer = p < 0.998f || subView == NowPlayingSubView.CONTROLS
                val showDetailLayer = p > 0.002f || subView != NowPlayingSubView.CONTROLS

                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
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
                            expandProgress = expandProgress,
                            positionSource = positionSource,
                            volumeLevel = volumeController.volumeFraction,
                            onSeekTo = onSeekTo,
                            onVolumeChange = volumeController::setVolumeFraction,
                            onQualityBadgeClick = { showQualityDialog = true },
                            onTogglePlayPause = onTogglePlayPause,
                            onSkipPrevious = onSkipPrevious,
                            onSkipNext = onSkipNext,
                            onToggleFavoriteCurrent = onToggleFavoriteCurrent,
                            onOpenMoreMenu = openCurrentSongMenu,
                            onOpenGoToMenu = { bounds, anchorId -> openGoToMenu(bounds, false, anchorId) },
                            goToMenuAnchorId = NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID,
                            onArtistClick = { openGoToSheet(false) },
                            compactSpacing = false,
                            showEmbeddedPlaybackConsole = false,
                            consoleMetrics = consoleMetrics,
                            moreMenuAnchorId = "now_playing_more_portrait",
                            onHeroArtworkBoundsChanged = { rect ->
                                controlsHeroRect = rect
                                onHeroArtworkBoundsChanged?.invoke(rect)
                            },
                            rootCoordinatesProvider = { fullScreenRootCoords },
                            onGoToAnchorBoundsChanged = { controlsGoToAnchorRect = it },
                            hideArtworkForSubViewMorph = isMorphingArtwork,
                            marqueeEnabled = isMorphSettled && !isMenuBackdropActive,
                            artworkHorizontalPadding = NOW_PLAYING_ARTWORK_HORIZONTAL_PADDING,
                            controlsHorizontalPadding = NOW_PLAYING_HORIZONTAL_PADDING,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = consoleMetrics.reservedHeight)
                                .graphicsLayer {
                                    alpha = (1f - detailProgress.value).coerceIn(0f, 1f)
                                },
                        )
                    }

                    if (showDetailLayer) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            NowPlayingCompactHeader(
                                currentSong = currentSong,
                                isStarred = playbackState.isCurrentSongStarred,
                                onReturnToControls = {
                                    haptics.tick()
                                    subView = NowPlayingSubView.CONTROLS
                                },
                                onToggleFavorite = onToggleFavoriteCurrent,
                                onOpenMore = openCurrentSongMenu,
                                onOpenGoToSheet = { openGoToSheet(true) },
                                onOpenGoToMenu = { bounds, anchorId -> openGoToMenu(bounds, true, anchorId) },
                                goToMenuAnchorId = NOW_PLAYING_COMPACT_GOTO_ANCHOR_ID,
                                onGoToAnchorBoundsChanged = { compactGoToAnchorRect = it },
                                hideArtworkForMorph = isMorphingArtwork,
                                expandProgress = expandProgress,
                                rootCoordinatesProvider = { fullScreenRootCoords },
                                onArtworkBoundsChanged = { rect ->
                                    compactHeaderArtRect = rect
                                    onCompactArtworkBoundsChanged?.invoke(rect)
                                },
                                modifier = Modifier
                                    .padding(horizontal = NOW_PLAYING_HORIZONTAL_PADDING)
                                    .graphicsLayer {
                                        alpha = ((detailProgress.value - 0.08f) / 0.82f).coerceIn(0f, 1f)
                                    },
                            )

                            Spacer(modifier = Modifier.height(10.dp))

                            Box(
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
                            ) {
                                val isQueueProgressMounted by remember {
                                    derivedStateOf { detailPanelProgress.value > 0.004f }
                                }
                                val isLyricsProgressMounted by remember {
                                    derivedStateOf { detailPanelProgress.value < 0.996f }
                                }
                                val isQueueTarget = activeDetailSubView == NowPlayingSubView.QUEUE
                                val isLyricsTarget = activeDetailSubView == NowPlayingSubView.LYRICS
                                val showQueuePanel = isQueueProgressMounted || isQueueTarget
                                val showLyricsPanel = isLyricsProgressMounted || isLyricsTarget

                                if (showQueuePanel) {
                                    NowPlayingQueueView(
                                        playbackState = playbackState,
                                        recentHistory = recentHistory,
                                        showHistorySection = showHistorySection,
                                        onToggleHistory = { showHistorySection = !showHistorySection },
                                        onToggleShuffle = onToggleShuffle,
                                        onCycleRepeatMode = onCycleRepeatMode,
                                        onToggleAutoplay = onToggleAutoplay,
                                        onSkipToQueueIndex = onSkipToQueueIndex,
                                        onRemoveQueueItem = onRemoveQueueItem,
                                        onMoveQueueItem = onMoveQueueItem,
                                        onPlayHistorySong = onPlayHistorySong,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .zIndex(if (isQueueTarget) 1f else 0f)
                                            .blockPointersWhenOutgoing(isOutgoing = !isQueueTarget)
                                            .graphicsLayer {
                                                val f = NowPlayingDetailSwitchMath.computeFrame(detailPanelProgress.value)
                                                alpha = f.queueAlpha
                                                translationX = f.queueOffsetDp.dp.toPx()
                                                scaleX = f.queueScale
                                                scaleY = f.queueScale
                                            }
                                            .padding(horizontal = NOW_PLAYING_HORIZONTAL_PADDING)
                                            .padding(bottom = consoleMetrics.reservedHeight),
                                    )
                                }
                                if (showLyricsPanel) {
                                    // Full-height Lyrics viewport behind the bottom controls overlay so
                                    // hiding/revealing controls never shifts the active lyric line's Y.
                                    // Use pointerInput (not clickable) so child semantics/testTags
                                    // inside AppleMusicLyricsView are never merged or hidden.
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .zIndex(if (isLyricsTarget) 1f else 0f)
                                            .blockPointersWhenOutgoing(isOutgoing = !isLyricsTarget)
                                            .graphicsLayer {
                                                val f = NowPlayingDetailSwitchMath.computeFrame(detailPanelProgress.value)
                                                alpha = f.lyricsAlpha
                                                translationX = f.lyricsOffsetDp.dp.toPx()
                                                scaleX = f.lyricsScale
                                                scaleY = f.lyricsScale
                                            }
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
                                            controlsFadeRange = { viewportHeightPx ->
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
                                                    shift = controlsFadeShiftState.value,
                                                    translationY = entryTranslationYPx,
                                                    controlsTop = measuredTopPx,
                                                )
                                            },
                                            onLowerHalfTap = { lyricsControlsState.onLowerHalfTap() },
                                            onUserVerticalPreScroll = { deltaY ->
                                                lyricsControlsState.onUserVerticalPreScroll(deltaY)
                                            },
                                            onActiveLineIndexChanged = { idx ->
                                                activeLyricsLineIndex = idx
                                            },
                                            showFloatingActionButtons = true,
                                            floatingActionBottomPadding = consoleMetrics.reservedHeight + 18.dp,
                                            floatingActionHorizontalPadding = NOW_PLAYING_HORIZONTAL_PADDING,
                                            floatingControlsAlphaProvider = {
                                                LyricsControlsAutoHideMath.resolveFloatingControlsAlpha(
                                                    controlsFadeShiftState.value,
                                                )
                                            },
                                            onSeekTo = onSeekTo,
                                            onToggleTranslation = {
                                                lyricsControlsInteractionEpoch += 1
                                                onToggleLyricsTranslation()
                                            },
                                            onToggleRomanization = {
                                                lyricsControlsInteractionEpoch += 1
                                                onToggleLyricsRomanization()
                                            },
                                            onAdjustOffsetMs = onAdjustLyricsOffsetMs,
                                            onResetOffsetMs = onResetLyricsOffsetMs,
                                            onRetryFetch = onRetryLyricsFetch,
                                            onOpenShareSheet = { lineIndex ->
                                                shareSheetInitialLine = lineIndex
                                                showShareSheet = true
                                            },
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (isMorphingArtwork) {
                        val heroRect = controlsHeroRect!!
                        val compactRect = compactHeaderArtRect!!
                        val heroVisualScale = if (playbackState.isPlaying) 1.0f else 0.78f
                        val startWidthPx = heroRect.width * heroVisualScale
                        val startHeightPx = heroRect.height * heroVisualScale
                        val startLeftPx = heroRect.center.x - startWidthPx * 0.5f
                        val startTopPx = heroRect.center.y - startHeightPx * 0.5f

                        val currentLeftPx = lerp(startLeftPx, compactRect.left, p) - stageOriginInRoot.x
                        val currentTopPx = lerp(startTopPx, compactRect.top, p) - stageOriginInRoot.y
                        val currentWidthPx = lerp(startWidthPx, compactRect.width, p).coerceAtLeast(1f)
                        val currentHeightPx = lerp(startHeightPx, compactRect.height, p).coerceAtLeast(1f)
                        val currentWidthDp = with(density) { currentWidthPx.toDp() }
                        val currentHeightDp = with(density) { currentHeightPx.toDp() }
                        val cornerDp = lerp(12f * heroVisualScale, 8f, p).dp

                        AmCoverArtwork(
                            request = currentSong?.coverArtId?.let {
                                SubsonicCoverRequest(currentSong.serverId, it, CoverArtTier.DETAIL_640)
                            },
                            contentDescription = null,
                            cornerRadius = cornerDp,
                            borderColor = Color.White.copy(alpha = 0.14f),
                            enforceSquare = false,
                            modifier = Modifier
                                .offset {
                                    IntOffset(currentLeftPx.roundToInt(), currentTopPx.roundToInt())
                                }
                                .size(width = currentWidthDp, height = currentHeightDp),
                        )
                    }

                    // Unified persistent bottom playback console + bottom dock across Controls,
                    // Lyrics, and Queue: stays mounted in place with identical geometry/spacing
                    // across all three states, and only auto-hides in Lyrics Focus Mode.
                    androidx.compose.animation.AnimatedVisibility(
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
                            .fillMaxWidth(),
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
                                    volumeLevel = volumeController.volumeFraction,
                                    onSeekTo = onSeekTo,
                                    onScrubInteraction = {
                                        lyricsControlsInteractionEpoch += 1
                                    },
                                    onVolumeChange = { level ->
                                        lyricsControlsInteractionEpoch += 1
                                        volumeController.setVolumeFraction(level)
                                    },
                                    onQualityBadgeClick = {
                                        lyricsControlsInteractionEpoch += 1
                                        showQualityDialog = true
                                    },
                                    onTogglePlayPause = {
                                        lyricsControlsInteractionEpoch += 1
                                        onTogglePlayPause()
                                    },
                                    onSkipPrevious = {
                                        lyricsControlsInteractionEpoch += 1
                                        onSkipPrevious()
                                    },
                                    onSkipNext = {
                                        lyricsControlsInteractionEpoch += 1
                                        onSkipNext()
                                    },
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
                                showExtrasSheet = showExtrasSheet,
                                hasActiveExtras = hasActiveSleepTimer ||
                                    eqState.isEnabled ||
                                    abs(playbackState.playbackSpeed - 1.0f) > 0.02f ||
                                    playbackSettings.crossfadeDurationSec > 0,
                                bottomPadding = consoleMetrics.dockBottomPadding,
                                onToggleLyrics = {
                                    haptics.tick()
                                    lyricsControlsInteractionEpoch += 1
                                    subView = if (subView == NowPlayingSubView.LYRICS) {
                                        NowPlayingSubView.CONTROLS
                                    } else {
                                        NowPlayingSubView.LYRICS
                                    }
                                },
                                onOpenExtras = {
                                    haptics.tick()
                                    lyricsControlsInteractionEpoch += 1
                                    showExtrasSheet = true
                                },
                                onToggleQueue = {
                                    haptics.tick()
                                    lyricsControlsInteractionEpoch += 1
                                    subView = if (subView == NowPlayingSubView.QUEUE) {
                                        NowPlayingSubView.CONTROLS
                                    } else {
                                        NowPlayingSubView.QUEUE
                                    }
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
        }
        if (showGoToSheet && currentSong != null) {
            val activeGoToAnchor = if (goToOpenedFromCompactHeader) {
                compactGoToAnchorRect ?: controlsGoToAnchorRect
            } else {
                controlsGoToAnchorRect
            }
            val anchorId = if (goToOpenedFromCompactHeader) {
                NOW_PLAYING_COMPACT_GOTO_ANCHOR_ID
            } else {
                NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID
            }
            NowPlayingGoToSheet(
                song = currentSong,
                anchorBoundsInRoot = activeGoToAnchor,
                onGoToAlbum = { srv, albumId ->
                    val fallbackSummary = buildFallbackAlbumSummary(currentSong, srv, albumId)
                    navigateAndCollapseGracefully(
                        srv,
                        { onPrepareGoToAlbum?.invoke(srv, albumId, fallbackSummary) },
                        { onGoToAlbum(srv, albumId) },
                    )
                },
                onGoToArtist = { srv, artistRef ->
                    val refs = persistentListOf(artistRef)
                    navigateAndCollapseGracefully(
                        srv,
                        { onPrepareGoToArtists?.invoke(srv, refs) },
                        { onGoToArtists(srv, refs) },
                    )
                },
                onDismiss = { showGoToSheet = false },
                backdrop = nowPlayingMenuBackdrop,
                ambientPalette = ambient.palette,
                anchorId = anchorId,
                modifier = Modifier.fillMaxSize(),
            )
        }

        LyricsControlsSheet(
            visible = isExpanded && isLyricsMode && showLyricsControlsSheet,
            uiState = lyricsState,
            onDismiss = {
                lyricsControlsInteractionEpoch += 1
                showLyricsControlsSheet = false
            },
            onAdjustOffsetMs = { deltaMs ->
                lyricsControlsInteractionEpoch += 1
                onAdjustLyricsOffsetMs(deltaMs)
            },
            onResetOffsetMs = {
                lyricsControlsInteractionEpoch += 1
                onResetLyricsOffsetMs()
            },
            onShareLyrics = {
                lyricsControlsInteractionEpoch += 1
                showLyricsControlsSheet = false
                val hasShareableLyrics = lyricsState.track?.let { !it.isEmpty } == true
                if (hasShareableLyrics) {
                    shareSheetInitialLine = activeLyricsLineIndex.takeIf { it >= 0 }
                    showShareSheet = true
                } else {
                    Toast.makeText(context, "当前歌曲暂无可分享歌词", Toast.LENGTH_SHORT).show()
                }
            },
            onRetryFetch = {
                lyricsControlsInteractionEpoch += 1
                onRetryLyricsFetch()
            },
            modifier = Modifier.fillMaxSize(),
        )

        // M5.7 Full-screen Lyrics Share Card editor overlay
        BackHandler(enabled = showShareSheet) {
            showShareSheet = false
        }
        val shareTrack = lyricsState.track
        if (showShareSheet && shareTrack != null && !shareTrack.isEmpty && currentSong != null) {
            LyricsShareCardSheet(
                track = shareTrack,
                songTitle = currentSong.title,
                artistName = currentSong.displayArtist,
                albumTitle = currentSong.albumTitle,
                palette = ambient.palette,
                coverRequest = currentSong.coverArtId?.let {
                    SubsonicCoverRequest(currentSong.serverId, it, CoverArtTier.THUMBNAIL_240)
                },
                initialLineIndex = shareSheetInitialLine,
                coverBitmapProvider = CoverBitmapProvider { ambient.bitmap?.bitmap },
                onDismiss = { showShareSheet = false },
                modifier = Modifier.fillMaxSize(),
            )
        }
        }
    }
    }

    if (isExpanded && showQualityDialog && currentSong != null) {
        NowPlayingMediaInfoDialog(
            mediaInfo = mediaInfo,
            onDismiss = { showQualityDialog = false },
        )
    }

    if (showExtrasSheet) {
        PlayerExtrasSheet(
            sleepTimerState = sleepTimerState,
            sleepTimerSource = sleepTimerSource,
            playbackSpeed = playbackState.playbackSpeed,
            lockPitch = playbackState.lockPitch,
            eqState = eqState,
            crossfadeDurationSec = playbackSettings.crossfadeDurationSec,
            onUpdateCrossfadeDurationSec = onUpdateCrossfadeDurationSec,
            onStartSleepTimer = onStartSleepTimer,
            onStartSleepTimerEndOfTrack = onStartSleepTimerEndOfTrack,
            onCancelSleepTimer = onCancelSleepTimer,
            onSetPlaybackSpeed = onSetPlaybackSpeed,
            onSetLockPitch = onSetLockPitch,
            onSetEqEnabled = onSetEqEnabled,
            onSelectEqPreset = onSelectEqPreset,
            onSetEqBandLevel = onSetEqBandLevel,
            onCreateSystemEqIntent = onCreateSystemEqIntent,
            onDismiss = { showExtrasSheet = false },
        )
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
            contentDescription = "播放设备与音效",
            active = showExtrasSheet || hasActiveExtras,
            testTag = "now_playing_extras_btn",
            onClick = onOpenExtras,
        )

        BottomDockIconButton(
            icon = NowPlayingIcons.QueueList,
            contentDescription = "待播清单",
            active = subView == NowPlayingSubView.QUEUE,
            testTag = "now_playing_queue_btn",
            onClick = onToggleQueue,
        )
    }
}

internal const val SUBVIEW_TRANSITION_DAMPING: Float = 0.94f
internal const val SUBVIEW_TRANSITION_STIFFNESS: Float = 210f

/**
 * Prevents accidental taps or drags from hitting an outgoing panel while it is fading out
 * behind the newly selected Lyrics or Queue panel.
 */
private fun Modifier.blockPointersWhenOutgoing(isOutgoing: Boolean): Modifier =
    if (!isOutgoing) {
        this
    } else {
        pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                }
            }
        }
    }
