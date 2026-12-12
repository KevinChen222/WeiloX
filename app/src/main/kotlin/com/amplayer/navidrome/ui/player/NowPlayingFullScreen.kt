package com.amplayer.navidrome.ui.player

import android.content.Intent
import android.provider.Settings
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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import ui.feice.mochi.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.fluid.FluidArtworkBackground
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.toLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.components.onArtworkGlassPill
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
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
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerHeroArtworkVisibleProvider
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.data.NowPlayingBadgeMode
import com.amplayer.navidrome.ui.AmbientArtworkState
import com.amplayer.navidrome.ui.PlayerSheetMotionMath
import com.amplayer.navidrome.ui.PrewarmQueueArtwork
import com.amplayer.navidrome.ui.SongDownloadActionOutcome
import com.amplayer.navidrome.ui.formatLyricsControlsSubtitle
import com.amplayer.navidrome.ui.prewarmAmbientArtwork
import com.amplayer.navidrome.ui.resolveSongDownloadActionOutcome
import com.amplayer.navidrome.ui.common.NativeArtworkViewerOverlay
import com.amplayer.navidrome.ui.common.PluginAndPodcastIcons
import com.amplayer.navidrome.ui.common.formatEpisodeMetaLine
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import com.amplayer.navidrome.ui.common.NativeArtworkViewerTarget
import com.amplayer.navidrome.ui.common.ShareMediaHelper
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.rememberSystemVolumeController
import com.amplayer.navidrome.ui.showSongMenu
import com.amplayer.navidrome.ui.showNotice
import kotlin.math.abs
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

@Immutable
private data class ShareSheetOverlayPayload(
    val track: LyricsTrack,
    val songTitle: String,
    val artistName: String,
    val albumTitle: String?,
    val palette: ArtworkPalette,
    val coverRequest: SubsonicCoverRequest?,
    val initialLineIndex: Int?,
)

private fun NowPlayingSubView.toDetailPanel(): NowPlayingDetailSwitchMath.Panel =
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
    modifier: Modifier = Modifier,
) {
    val onTogglePlayPause = transportActions.onTogglePlayPause
    val onSkipPrevious = transportActions.onSkipPrevious
    val onSkipNext = transportActions.onSkipNext
    val onSeekTo = transportActions.onSeekTo
    val onSeekBy = transportActions.onSeekBy
    val onToggleShuffle = transportActions.onToggleShuffle
    val onCycleRepeatMode = transportActions.onCycleRepeatMode
    val onToggleAutoplay = transportActions.onToggleAutoplay
    val onToggleFavoriteCurrent = transportActions.onToggleFavoriteCurrent
    val onDismissError = transportActions.onDismissError

    val onToggleFavoriteSong = queueActions.onToggleFavoriteSong
    val onPlayNextSong = queueActions.onPlayNextSong
    val onPlayLaterSong = queueActions.onPlayLaterSong
    val onSkipToQueueIndex = queueActions.onSkipToQueueIndex
    val onRemoveQueueItem = queueActions.onRemoveQueueItem
    val onMoveQueueItem = queueActions.onMoveQueueItem
    val onPlayHistorySong = queueActions.onPlayHistorySong

    val onToggleLyricsTranslation = lyricsActions.onToggleTranslation
    val onToggleLyricsRomanization = lyricsActions.onToggleRomanization
    val onAdjustLyricsOffsetMs = lyricsActions.onAdjustOffsetMs
    val onResetLyricsOffsetMs = lyricsActions.onResetOffsetMs
    val onRetryLyricsFetch = lyricsActions.onRetryFetch
    val onLyricsPanelVisibleChanged = lyricsActions.onPanelVisibleChanged

    val onUpdateCrossfadeDurationSec = audioActions.onUpdateCrossfadeDurationSec
    val onStartSleepTimer = audioActions.onStartSleepTimer
    val onStartSleepTimerEndOfTrack = audioActions.onStartSleepTimerEndOfTrack
    val onCancelSleepTimer = audioActions.onCancelSleepTimer
    val onSetPlaybackSpeed = audioActions.onSetPlaybackSpeed
    val onSetLockPitch = audioActions.onSetLockPitch
    val onSetEqEnabled = audioActions.onSetEqEnabled
    val onSelectEqPreset = audioActions.onSelectEqPreset
    val onSetEqBandLevel = audioActions.onSetEqBandLevel
    val onCreateSystemEqIntent = audioActions.onCreateSystemEqIntent
    val onUpdateDspSettings = audioActions.onUpdateDspSettings
    val onSetPerDeviceProfilesEnabled = audioActions.onSetPerDeviceProfilesEnabled
    val onUpdatePerDeviceProfile = audioActions.onUpdatePerDeviceProfile

    val onGoToAlbum = navigationActions.onGoToAlbum
    val onGoToArtists = navigationActions.onGoToArtists
    val onGoToPodcast = navigationActions.onGoToPodcast
    val onPrepareGoToAlbum = navigationActions.onPrepareGoToAlbum
    val onPrepareGoToArtists = navigationActions.onPrepareGoToArtists
    val onPrepareGoToPodcast = navigationActions.onPrepareGoToPodcast
    val onShowMediaInfo = navigationActions.onShowMediaInfo
    val onDownloadSong = navigationActions.onDownloadSong

    val onHeroArtworkBoundsChanged = morphCallbacks.onHeroArtworkBoundsChanged
    val onCompactArtworkBoundsChanged = morphCallbacks.onCompactArtworkBoundsChanged
    val onSubViewActiveChanged = morphCallbacks.onSubViewActiveChanged
    val onCompactArtworkAnchorActiveChanged = morphCallbacks.onCompactArtworkAnchorActiveChanged

    val context = LocalContext.current
    val view = LocalView.current
    val colors = AmTheme.colors
    val motionConfig = LocalAmMotionConfig.current
    val density = LocalDensity.current
    val haptics = rememberAmHaptics()
    val contextMenu = LocalAmContextMenuState.current
    val toastController = LocalWeiloToastController.current
    val playlistActions = LocalPlaylistActions.current
    val revealProvider = LocalMiniPlayerContentRevealProvider.current
    val heroArtworkVisibleProvider = LocalMiniPlayerHeroArtworkVisibleProvider.current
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
        Animatable(NowPlayingDetailSwitchMath.targetProgressFor(lastDetailSubView.toDetailPanel()))
    }
    var fullScreenRootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var controlsHeroRect by remember { mutableStateOf<Rect?>(null) }
    var compactHeaderArtRect by remember { mutableStateOf<Rect?>(null) }
    var controlsGoToAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var compactGoToAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var qualityBadgeAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var extrasAnchorRect by remember { mutableStateOf<Rect?>(null) }
    var goToOpenedFromCompactHeader by rememberSaveable { mutableStateOf(false) }
    var stageOriginInRoot by remember { mutableStateOf(Offset.Zero) }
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
    var showExtrasSheet by rememberSaveable { mutableStateOf(false) }
    var showHifiDspSheet by rememberSaveable { mutableStateOf(false) }
    var showGoToSheet by rememberSaveable { mutableStateOf(false) }
    var isNavigatingGoToCollapse by remember { mutableStateOf(false) }
    var showHistorySection by rememberSaveable { mutableStateOf(false) }
    var shareSheetInitialLine by remember { mutableStateOf<Int?>(null) }
    var showShareSheet by rememberSaveable { mutableStateOf(false) }
    var showLyricsControlsSheet by rememberSaveable { mutableStateOf(false) }
    var isQualityOverlayMounted by remember { mutableStateOf(false) }
    var isExtrasOverlayMounted by remember { mutableStateOf(false) }
    var isHifiDspOverlayMounted by remember { mutableStateOf(false) }
    var isShareOverlayMounted by remember { mutableStateOf(false) }
    var retainedSharePayload by remember { mutableStateOf<ShareSheetOverlayPayload?>(null) }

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
    val currentOnLyricsPanelVisibleChanged by rememberUpdatedState(onLyricsPanelVisibleChanged)
    val hasAnyModalOverlayOpen = (showGoToSheet && !isNavigatingGoToCollapse) ||
        showQualityDialog ||
        showExtrasSheet ||
        showHifiDspSheet ||
        showShareSheet ||
        showLyricsControlsSheet ||
        showArtworkViewer
    val isSubViewActiveForSheet = isPortraitSubViewActive || hasAnyModalOverlayOpen
    val isPortraitLyricsActive = !isWideLayout && subView == NowPlayingSubView.LYRICS
    val isLyricsAutoHideBlocked = showGoToSheet ||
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
                toastController = toastController,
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
                    outcome.showNotice(toastController)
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
                onGoToPodcast = onGoToPodcast?.let { goToPodcast ->
                    { srv, podcastId, explicitFallback ->
                        val fallbackSummary = explicitFallback ?: buildFallbackPodcastSummary(song, srv, podcastId)
                        navigateAndCollapseGracefully(
                            srv,
                            { onPrepareGoToPodcast?.invoke(srv, podcastId, fallbackSummary) },
                            { goToPodcast(srv, podcastId, fallbackSummary) },
                        )
                    }
                },
                onGoToArtists = { srv, refs ->
                    navigateAndCollapseGracefully(
                        srv,
                        { onPrepareGoToArtists?.invoke(srv, refs) },
                        { onGoToArtists(srv, refs) },
                    )
                },
                onShowMediaInfo = onShowMediaInfo,
                mediaInfoLabel = context.getString(R.string.player_media_info_label),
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
                        toastController.showInfo(context.getString(R.string.player_lyrics_share_unavailable))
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
                    context = context,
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
                    onGoToPodcast = onGoToPodcast?.let { goToPodcast ->
                        { srv, podcastId ->
                            val fallbackSummary = buildFallbackPodcastSummary(song, srv, podcastId)
                            navigateAndCollapseGracefully(
                                srv,
                                { onPrepareGoToPodcast?.invoke(srv, podcastId, fallbackSummary) },
                                { goToPodcast(srv, podcastId, fallbackSummary) },
                            )
                        }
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
    val isAnchoredOverlayMounted = isQualityOverlayMounted ||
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
    val lyricsBackdropEpochNanos = remember(
        ambient.palette,
        ambient.bitmap,
        colors.isDark,
        colors.isOled,
        subView,
        allowLyricsBackdropThrottleStatic,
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
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = activeNowPlayingBackdrop,
                    enabled = isInternalBackdropNeeded,
                    freezeRecording = {
                        if (!allowLyricsBackdropThrottleStatic ||
                            detailProgress.isRunning ||
                            detailProgress.value < 0.995f
                        ) {
                            false
                        } else {
                            val elapsedNanos = (System.nanoTime() - lyricsBackdropEpochNanos).coerceAtLeast(0L)
                            elapsedNanos >= 1_100_000_000L &&
                                (elapsedNanos % 200_000_000L) >= 34_000_000L
                        }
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
                        text = stringResource(R.string.player_close),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        modifier = Modifier
                            .clickable(onClick = onDismissError)
                            .padding(start = 10.dp),
                    )
                }
            }

            val renderQueuePanel: @Composable (Modifier) -> Unit = { queueModifier ->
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
                    modifier = queueModifier,
                )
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
                        ambientColor = ambient.palette.fluidAnchors.firstOrNull()
                            ?: ambient.palette.artworkShadowColor,
                        expandProgress = expandProgress,
                        positionSource = positionSource,
                        volumeLevel = volumeController.volumeFraction,
                        onSeekTo = onSeekTo,
                        onVolumeChange = volumeController::setVolumeFraction,
                        onQualityBadgeClick = { showQualityDialog = true },
                        onQualityBadgeBoundsChanged = { qualityBadgeAnchorRect = it },
                        onTogglePlayPause = onTogglePlayPause,
                        onSkipPrevious = onSkipPrevious,
                        onSkipNext = onSkipNext,
                        onSeekBy = onSeekBy,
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
                        loadOriginalArtwork = isMorphSettled,
                        marqueeEnabled = isMorphSettled && !isMenuBackdropActive,
                        onArtworkClick = {
                            if (isMorphSettled && !currentSong?.coverArtId.isNullOrBlank()) {
                                showArtworkViewer = true
                            }
                        },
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
                                wideRightPanel = if (idx == 1) {
                                    NowPlayingSubView.LYRICS
                                } else {
                                    NowPlayingSubView.QUEUE
                                }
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
                            detailProgressProvider = { widePanelProgress.value },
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
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            },
                        )
                    }
                }
            } else {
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
                            ambientColor = ambient.palette.fluidAnchors.firstOrNull()
                                ?: ambient.palette.artworkShadowColor,
                            expandProgress = expandProgress,
                            positionSource = positionSource,
                            volumeLevel = volumeController.volumeFraction,
                            onSeekTo = onSeekTo,
                            onVolumeChange = volumeController::setVolumeFraction,
                            onQualityBadgeClick = { showQualityDialog = true },
                            onTogglePlayPause = onTogglePlayPause,
                            onSkipPrevious = onSkipPrevious,
                            onSkipNext = onSkipNext,
                            onSeekBy = onSeekBy,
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
                            hideArtworkForSubViewMorphProvider = isMorphingArtworkProvider,
                            loadOriginalArtwork = isMorphSettled && subView == NowPlayingSubView.CONTROLS,
                            marqueeEnabled = isMorphSettled && !isMenuBackdropActive,
                            artworkHorizontalPadding = NOW_PLAYING_ARTWORK_HORIZONTAL_PADDING,
                            controlsHorizontalPadding = NOW_PLAYING_HORIZONTAL_PADDING,
                            onArtworkClick = {
                                if (isMorphSettled && !currentSong?.coverArtId.isNullOrBlank()) {
                                    showArtworkViewer = true
                                }
                            },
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

                            NowPlayingDetailPanelStack(
                                targetPanel = activeDetailTargetPanel,
                                detailProgressProvider = { detailPanelProgress.value },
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
                                                    shift = controlsFadeShiftState.value,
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
                                    onQualityBadgeBoundsChanged = { qualityBadgeAnchorRect = it },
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
                                    onSeekBy = { deltaMs ->
                                        lyricsControlsInteractionEpoch += 1
                                        onSeekBy(deltaMs)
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
                                        playbackSettings.crossfadeDurationSec > 0
                                    )),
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
                                onExtrasAnchorBoundsChanged = { extrasAnchorRect = it },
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
                    toastController.showInfo(context.getString(R.string.player_lyrics_share_unavailable))
                }
            },
            onRetryFetch = {
                lyricsControlsInteractionEpoch += 1
                onRetryLyricsFetch()
            },
            modifier = Modifier.fillMaxSize(),
        )
        }
        }

        // In-window sibling overlays rendered outside liquidGlassSource(nowPlayingMenuBackdrop)
        // so live backdrop blur/refraction samples the full Now Playing stage with zero recursion
        // and zero cross-Window dialog flicker.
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
                onGoToPodcast = onGoToPodcast?.let { goToPodcast ->
                    { srv, podcastId ->
                        val fallbackSummary = buildFallbackPodcastSummary(currentSong, srv, podcastId)
                        navigateAndCollapseGracefully(
                            srv,
                            { onPrepareGoToPodcast?.invoke(srv, podcastId, fallbackSummary) },
                            { goToPodcast(srv, podcastId, fallbackSummary) },
                        )
                    }
                },
                onDismiss = { showGoToSheet = false },
                backdrop = nowPlayingMenuBackdrop,
                ambientPalette = ambient.palette,
                anchorId = anchorId,
                modifier = Modifier.fillMaxSize(),
            )
        }

        NowPlayingMediaInfoDialog(
            mediaInfo = mediaInfo,
            playbackState = playbackState,
            onDismiss = { showQualityDialog = false },
            badgeMode = nowPlayingBadgeMode,
            onSelectBadgeMode = audioActions.onSetNowPlayingBadgeMode,
            playbackSettings = playbackSettings,
            onUpdateStreamingQualityCeiling = audioActions.onUpdateStreamingQualityCeiling,
            onUpdateWifiProfile = audioActions.onUpdateWifiProfile,
            onUpdateCellularProfile = audioActions.onUpdateCellularProfile,
            visible = isExpanded && showQualityDialog && currentSong != null,
            anchorBoundsInRoot = qualityBadgeAnchorRect,
            backdrop = nowPlayingMenuBackdrop,
            interceptBack = isExpanded && contextMenu?.isVisible != true,
            onMountedChanged = { isQualityOverlayMounted = it },
        )

        PlayerExtrasSheet(
            sleepTimerState = sleepTimerState,
            sleepTimerSource = sleepTimerSource,
            playbackSpeed = playbackState.playbackSpeed,
            lockPitch = playbackState.lockPitch,
            eqState = eqState,
            crossfadeDurationSec = playbackSettings.crossfadeDurationSec,
            directBypass = playbackSettings.directBypass,
            onOpenHifiDsp = { showHifiDspSheet = true },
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
            visible = isExpanded && showExtrasSheet,
            anchorBoundsInRoot = extrasAnchorRect,
            backdrop = nowPlayingMenuBackdrop,
            interceptBack = isExpanded && contextMenu?.isVisible != true,
            onMountedChanged = { isExtrasOverlayMounted = it },
        )

        HifiDspSheet(
            dspSettings = playbackSettings.dspSettings,
            directBypass = playbackSettings.directBypass,
            perDeviceProfilesEnabled = playbackSettings.perDeviceProfilesEnabled,
            perDeviceProfiles = playbackSettings.perDeviceProfiles,
            activeDeviceCategory = playbackState.activeDeviceCategory,
            onUpdateDspSettings = onUpdateDspSettings,
            onSetPerDeviceProfilesEnabled = onSetPerDeviceProfilesEnabled,
            onUpdatePerDeviceProfile = onUpdatePerDeviceProfile,
            onDismiss = { showHifiDspSheet = false },
            visible = isExpanded && showHifiDspSheet,
            anchorBoundsInRoot = extrasAnchorRect,
            backdrop = nowPlayingMenuBackdrop,
            interceptBack = isExpanded && contextMenu?.isVisible != true,
            onMountedChanged = { isHifiDspOverlayMounted = it },
        )

        // M5.7 Full-screen Lyrics Share Card editor overlay with unified Jelly bloom/retract motion
        val shareTrack = lyricsState.track
        val activeSharePayload = if (showShareSheet && shareTrack != null && !shareTrack.isEmpty && currentSong != null) {
            ShareSheetOverlayPayload(
                track = shareTrack,
                songTitle = currentSong.title,
                artistName = currentSong.displayArtist,
                albumTitle = currentSong.albumTitle,
                palette = ambient.palette,
                coverRequest = SubsonicCoverRequest.from(currentSong, CoverArtTier.THUMBNAIL_240),
                initialLineIndex = shareSheetInitialLine,
            )
        } else {
            null
        }
        if (activeSharePayload != null) {
            retainedSharePayload = activeSharePayload
        } else if (!isShareOverlayMounted) {
            retainedSharePayload = null
        }
        val effectiveSharePayload = activeSharePayload ?: retainedSharePayload
        NowPlayingFullScreenAnimatedOverlay(
            visible = isExpanded && activeSharePayload != null,
            onDismiss = { showShareSheet = false },
            interceptBack = isExpanded && contextMenu?.isVisible != true,
            onMountedChanged = { isShareOverlayMounted = it },
            modifier = Modifier.fillMaxSize(),
        ) {
            effectiveSharePayload?.let { payload ->
                LyricsShareCardSheet(
                    track = payload.track,
                    songTitle = payload.songTitle,
                    artistName = payload.artistName,
                    albumTitle = payload.albumTitle,
                    palette = payload.palette,
                    coverRequest = payload.coverRequest,
                    initialLineIndex = payload.initialLineIndex,
                    coverBitmapProvider = CoverBitmapProvider { ambient.bitmap?.bitmap },
                    onDismiss = { showShareSheet = false },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        if (isExpanded && showArtworkViewer && currentSong?.coverArtId != null) {
            NativeArtworkViewerOverlay(
                target = NativeArtworkViewerTarget(
                    serverId = currentSong.serverId,
                    coverArtId = currentSong.coverArtId!!,
                    title = currentSong.title,
                    subtitle = currentSong.displayArtist,
                ),
                onDismiss = { showArtworkViewer = false },
            )
        }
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
        modifier = modifier,
    )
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

internal const val SUBVIEW_TRANSITION_DAMPING: Float = 0.94f
internal const val SUBVIEW_TRANSITION_STIFFNESS: Float = 210f

internal fun shouldShowPodcastShowNotes(
    song: Song?,
    lyricsState: LyricsUiState,
): Boolean {
    if (song == null || !song.isPodcastEpisode) return false
    if (lyricsState.isLoading) return false
    return lyricsState.track == null || lyricsState.track!!.isEmpty
}

internal data class ShowNotesControlsFadeBand(
    val fadeStartPx: Float,
    val fadeEndPx: Float,
    val clearFromPx: Float,
)

/**
 * Resolves the vertical alpha-dissolve gradient and transparent clear region for portrait podcast
 * Show Notes so text reaches `alpha = 0f` strictly above the bottom playback console while
 * smoothly releasing to full-viewport scrolling when controls auto-hide.
 */
internal fun resolveShowNotesControlsFadeBand(
    rawRange: ClosedFloatingPointRange<Float>?,
    viewportHeightPx: Float,
    fadeBandPx: Float,
    clearancePx: Float,
): ShowNotesControlsFadeBand? {
    if (rawRange == null || !viewportHeightPx.isFinite() || viewportHeightPx <= 0f) return null
    if (!rawRange.start.isFinite() || !rawRange.endInclusive.isFinite()) return null
    if (rawRange.start >= viewportHeightPx || rawRange.endInclusive <= rawRange.start) return null
    val controlsVisibility = ((viewportHeightPx - rawRange.start) / (viewportHeightPx * 0.25f).coerceAtLeast(1f))
        .coerceIn(0f, 1f)
    val safeClearance = clearancePx.coerceAtLeast(0f) * controlsVisibility
    val safeBand = fadeBandPx.coerceAtLeast(0f)
    val fadeEnd = (rawRange.endInclusive - safeClearance).coerceIn(0f, viewportHeightPx)
    val fadeStart = (fadeEnd - safeBand).coerceIn(0f, fadeEnd)
    return ShowNotesControlsFadeBand(
        fadeStartPx = fadeStart,
        fadeEndPx = fadeEnd,
        clearFromPx = fadeEnd,
    )
}

@Composable
private fun NowPlayingPodcastShowNotesView(
    song: Song,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    topPadding: Dp = 18.dp,
    topFadeHeight: Dp = 0.dp,
    bottomFadeHeight: Dp = 0.dp,
    controlsFadeRange: ((viewportHeightPx: Float) -> ClosedFloatingPointRange<Float>?)? = null,
    onLowerHalfTap: (() -> Unit)? = null,
    onUserVerticalPreScroll: ((availableY: Float) -> Unit)? = null,
) {
    val meta = song.podcastEpisodeMeta
    val scrollState = rememberScrollState()
    val overscroll = rememberMochiOverscrollEffect()
    val latestControlsFadeRange by rememberUpdatedState(controlsFadeRange)
    val latestOnLowerHalfTap by rememberUpdatedState(onLowerHalfTap)
    val latestOnUserVerticalPreScroll by rememberUpdatedState(onUserVerticalPreScroll)
    val context = LocalContext.current
    val metaLine = remember(song, context) {
        buildList {
            meta?.podcastTitle?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            val baseMeta = formatEpisodeMetaLine(song, includePodcastTitle = false, context = context)
            if (baseMeta.isNotEmpty()) add(baseMeta)
        }.joinToString(" · ")
    }
    val description = meta?.episodeDescription?.trim().orEmpty()

    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    latestOnUserVerticalPreScroll?.invoke(available.y)
                }
                return Offset.Zero
            }
        }
    }

    val lowerHalfTapModifier = if (onLowerHalfTap != null) {
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(
                    requireUnconsumed = false,
                    pass = PointerEventPass.Initial,
                )
                val isLowerHalf = down.position.y >= size.height / 2f
                var moved = false
                var released = false
                var pressed = true
                while (pressed && !released) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                        moved = true
                    }
                    if (change.changedToUpIgnoreConsumed()) {
                        released = true
                        if (isLowerHalf && !moved) {
                            change.consume()
                            latestOnLowerHalfTap?.invoke()
                        }
                    }
                    pressed = event.changes.any { it.pressed }
                }
            }
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .clipToBounds()
            .nestedScroll(nestedScrollConnection)
            .then(lowerHalfTapModifier),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                }
                .drawWithCache {
                    val topFadePx = topFadeHeight.toPx().coerceIn(0f, size.height * 0.35f)
                    val baseBottomFadePx = bottomFadeHeight.toPx().coerceIn(0f, (size.height - topFadePx).coerceAtLeast(0f))
                    val controlsClearancePx = 8.dp.toPx()
                    val topFadeBrush = if (topFadePx > 0.5f) {
                        Brush.verticalGradient(
                            0.00f to Color.Transparent,
                            0.35f to Color.Black.copy(alpha = 0.28f),
                            0.72f to Color.Black.copy(alpha = 0.78f),
                            1.00f to Color.Black,
                            startY = 0f,
                            endY = topFadePx,
                        )
                    } else {
                        null
                    }
                    val baseBottomFadeStartY = (size.height - baseBottomFadePx).coerceAtLeast(topFadePx)
                    val baseBottomFadeBrush = if (baseBottomFadePx > 0.5f) {
                        Brush.verticalGradient(
                            0.00f to Color.Black,
                            0.25f to Color.Black.copy(alpha = 0.80f),
                            0.55f to Color.Black.copy(alpha = 0.36f),
                            0.82f to Color.Black.copy(alpha = 0.08f),
                            1.00f to Color.Transparent,
                            startY = baseBottomFadeStartY,
                            endY = size.height,
                        )
                    } else {
                        null
                    }
                    var cachedControlsStops = Offset.Unspecified
                    var cachedControlsBrush: Brush? = null
                    onDrawWithContent {
                        if (size.width <= 0f || size.height <= 0f) return@onDrawWithContent
                        clipRect {
                            this@onDrawWithContent.drawContent()
                            if (topFadeBrush != null) {
                                drawRect(
                                    brush = topFadeBrush,
                                    topLeft = Offset.Zero,
                                    size = Size(size.width, topFadePx),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                            val rawRange = latestControlsFadeRange?.invoke(size.height)
                            val controlsBand = resolveShowNotesControlsFadeBand(
                                rawRange = rawRange,
                                viewportHeightPx = size.height,
                                fadeBandPx = baseBottomFadePx.coerceAtLeast(48.dp.toPx()),
                                clearancePx = controlsClearancePx,
                            )
                            if (controlsBand != null) {
                                val fadeHeight = (controlsBand.fadeEndPx - controlsBand.fadeStartPx).coerceAtLeast(0f)
                                if (fadeHeight > 0.5f) {
                                    val stops = Offset(controlsBand.fadeStartPx, controlsBand.fadeEndPx)
                                    if (cachedControlsStops != stops) {
                                        cachedControlsStops = stops
                                        cachedControlsBrush = Brush.verticalGradient(
                                            0.00f to Color.Black,
                                            0.25f to Color.Black.copy(alpha = 0.80f),
                                            0.55f to Color.Black.copy(alpha = 0.36f),
                                            0.82f to Color.Black.copy(alpha = 0.08f),
                                            1.00f to Color.Transparent,
                                            startY = controlsBand.fadeStartPx,
                                            endY = controlsBand.fadeEndPx,
                                        )
                                    }
                                    cachedControlsBrush?.let { brush ->
                                        drawRect(
                                            brush = brush,
                                            topLeft = Offset(0f, controlsBand.fadeStartPx),
                                            size = Size(size.width, fadeHeight),
                                            blendMode = BlendMode.DstIn,
                                        )
                                    }
                                }
                                val clearHeight = (size.height - controlsBand.clearFromPx).coerceAtLeast(0f)
                                if (clearHeight > 0.5f) {
                                    drawRect(
                                        color = Color.Transparent,
                                        topLeft = Offset(0f, controlsBand.clearFromPx),
                                        size = Size(size.width, clearHeight),
                                        blendMode = BlendMode.Clear,
                                    )
                                }
                            } else if (baseBottomFadeBrush != null) {
                                drawRect(
                                    brush = baseBottomFadeBrush,
                                    topLeft = Offset(0f, baseBottomFadeStartY),
                                    size = Size(size.width, (size.height - baseBottomFadeStartY).coerceAtLeast(0f)),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        }
                    }
                }
                .verticalScroll(scrollState, overscrollEffect = overscroll)
                .padding(
                    start = NOW_PLAYING_HORIZONTAL_PADDING,
                    end = NOW_PLAYING_HORIZONTAL_PADDING,
                    top = topPadding,
                    bottom = bottomPadding,
                )
                .testTag("now_playing_podcast_show_notes"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                WeiloMochiIcon(
                    spec = PluginAndPodcastIcons.Podcast,
                    selected = false,
                    size = 16.dp,
                    tint = Color.White.copy(alpha = 0.72f),
                )
                Text(
                    text = stringResource(R.string.podcast_show_notes_title),
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White.copy(alpha = 0.72f),
                )
            }

            Text(
                text = song.title,
                style = AmTheme.typography.title2.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
            )

            if (metaLine.isNotEmpty()) {
                Text(
                    text = metaLine,
                    style = AmTheme.typography.subhead,
                    color = Color.White.copy(alpha = 0.76f),
                )
            }

            AmHairlineDivider(color = Color(0x28FFFFFF))

            if (description.isNotEmpty()) {
                Text(
                    text = description,
                    style = AmTheme.typography.body.copy(lineHeight = 25.sp),
                    color = Color.White.copy(alpha = 0.88f),
                )
            } else {
                Text(
                    text = stringResource(R.string.podcast_show_notes_empty),
                    style = AmTheme.typography.subhead,
                    color = Color.White.copy(alpha = 0.62f),
                )
            }
        }
    }
}
