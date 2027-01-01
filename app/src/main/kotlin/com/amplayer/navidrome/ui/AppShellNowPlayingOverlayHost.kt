package com.amplayer.navidrome.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.LocalNowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.cover.NowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.rememberLiveNowPlayingCoverPainter
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHit
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.lyrics.ui.PositionProvider
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerDynamicArtworkActiveProvider
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerDynamicArtworkIntentSnapshotProvider
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerDynamicArtworkSnapshotProvider
import com.amplayer.navidrome.core.miniplayer.MiniPlayerDynamicArtworkSnapshot
import com.amplayer.navidrome.core.miniplayer.MiniPlayerDynamicMorphIntent
import com.amplayer.navidrome.core.miniplayer.MiniPlayerLongPressMenuCallbacks
import com.amplayer.navidrome.core.miniplayer.MiniPlayerMorphDirection
import com.amplayer.navidrome.core.miniplayer.MiniPlayerMorphEngine
import com.amplayer.navidrome.core.miniplayer.resolveMiniPlayerDynamicMorphIntent
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.sync.RemotePlayQueuePrompt
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.ui.artwork.AnimatedArtworkPlaybackGate
import com.amplayer.navidrome.ui.artwork.LocalNowPlayingSheetMotionState
import com.amplayer.navidrome.ui.artwork.NowPlayingSheetMotionState
import com.amplayer.navidrome.ui.artwork.hasActiveDynamicArtworkForSongSync
import com.amplayer.navidrome.ui.artwork.peekActiveDynamicSnapshotForSongSync
import com.amplayer.navidrome.ui.artwork.rememberAnimatedArtworkRuntime
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.lyrics.LyricsViewModel
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.PlayerMorphAnchorState
import com.amplayer.navidrome.ui.navigation.rememberBrowseNavigator
import com.amplayer.navidrome.ui.player.NowPlayingAudioActions
import com.amplayer.navidrome.ui.player.NowPlayingFullScreen
import com.amplayer.navidrome.ui.player.NowPlayingLyricsActions
import com.amplayer.navidrome.ui.player.NowPlayingMorphCallbacks
import com.amplayer.navidrome.ui.player.NowPlayingNavigationActions
import com.amplayer.navidrome.ui.player.NowPlayingQueueActions
import com.amplayer.navidrome.ui.player.NowPlayingTransportActions
import com.amplayer.navidrome.ui.player.PlaybackPositionSource
import com.amplayer.navidrome.ui.player.SleepTimerSource
import ui.feice.mochi.anim.mochiReduceMotion

private const val AMBIENT_FALLBACK_PAINTER_PRIORITY: Int = 0

/** Verifies [syncSong] matches [miniSnapshot] by song & server id; mismatches degrade to static. */
internal fun resolveVerifiedDynamicArtworkSong(syncSong: Song?, miniSnapshot: MiniPlayerSnapshot?): Song? =
    if (syncSong == null || miniSnapshot == null) null
    else syncSong.takeIf { it.id == miniSnapshot.songId && it.serverId == miniSnapshot.serverId }

/** Reconciles Frame-0 [NowPlayingFullScreenHost] state so re-mounting never flashes a stale track. */
internal fun reconcileNowPlayingFrame0PlaybackState(collected: PlaybackUiState, syncSnapshot: PlaybackUiState): PlaybackUiState {
    val sameSong = collected.currentSong?.id == syncSnapshot.currentSong?.id &&
        collected.currentSong?.serverId == syncSnapshot.currentSong?.serverId
    return if (sameSong && collected.isPlaying == syncSnapshot.isPlaying) collected else syncSnapshot
}

/** True while Now Playing is expanding or expanded over browse screens, requiring immediate ALBUM pause. */
internal fun shouldClaimNowPlayingArtworkOcclusion(
    isVisible: Boolean, isExpanded: Boolean, morphDirection: MiniPlayerMorphDirection,
): Boolean = isVisible && (isExpanded || morphDirection == MiniPlayerMorphDirection.EXPANDING)

/** Resolves full-window pixel aspect ratio (including system bars) matching fullscreen NowPlaying. */
internal fun resolveFullWindowViewportAspect(
    rootViewWidthPx: Int, rootViewHeightPx: Int,
    displayWidthPx: Int, displayHeightPx: Int,
    fallbackScreenWidthDp: Int, fallbackScreenHeightDp: Int,
): Float = when {
    rootViewWidthPx > 0 && rootViewHeightPx > 0 -> rootViewWidthPx.toFloat() / rootViewHeightPx.toFloat()
    displayWidthPx > 0 && displayHeightPx > 0 -> displayWidthPx.toFloat() / displayHeightPx.toFloat()
    fallbackScreenWidthDp > 0 && fallbackScreenHeightDp > 0 -> fallbackScreenWidthDp.toFloat() / fallbackScreenHeightDp.toFloat()
    else -> 0.45f
}

/**
 * Layer 2 Full-Screen Fluid Now Playing Sheet host.
 *
 * Pre-warms [rememberAmbientArtwork] using only the `positionMs`-free [MiniPlayerSnapshot],
 * while deferring high-frequency subscriptions (`playbackState`, `lyricsState`, `sleepTimerState`,
 * `eqState`) into [NowPlayingFullScreenHost] inside [PlayerSheetOverlay]'s content lambda.
 */
@Composable
internal fun AppShellPlayerOverlayHost(
    activeServerId: ServerId?,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    lyricsViewModel: LyricsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController? = null,
    morphAnchors: PlayerMorphAnchorState,
    isWideLayout: Boolean,
    backdropDarknessProvider: () -> Float? = { null },
    miniPlayerLongPressMenuCallbacks: MiniPlayerLongPressMenuCallbacks? = null,
    isOccludedByModal: Boolean = false,
    onRemediatePluginPlaybackError: ((ServerId, PluginErrorCode) -> Unit)? = null,
    canSyncRemotePlayQueue: Boolean = false,
    isSyncingRemotePlayQueue: Boolean = false,
    remotePlayQueuePrompt: RemotePlayQueuePrompt? = null,
    onSyncRemotePlayQueueNow: (() -> Unit)? = null,
    onAdoptRemotePlayQueue: ((RemotePlayQueuePrompt) -> Unit)? = null,
    onDismissRemotePlayQueuePrompt: (() -> Unit)? = null,
) {
    val amColors = AmTheme.colors
    val context = LocalContext.current
    val contextMenu = LocalAmContextMenuState.current
    val liveCoverHolder = LocalNowPlayingLiveCoverPainterHolder.current
    val miniSnapshot by libraryBrowseViewModel.miniPlayerSnapshot.collectAsStateWithLifecycle()
    val currentMiniPlayerData = remember(miniSnapshot) { miniSnapshot?.toMiniPlayerUiData() }
    val sharedCoverRequest = remember(miniSnapshot) {
        miniSnapshot?.let { snap ->
            snap.coverArtId?.takeUnless(String::isBlank)?.let { coverId ->
                SubsonicCoverRequest(snap.serverId, coverId, CoverArtTier.ORIGINAL, snap.coverAlbum)
            }
        }
    }
    val activeHeroCoverKey = miniSnapshot?.let { snap ->
        "${snap.serverId.value}:${snap.coverArtId.orEmpty()}"
    }

    // Clear stale hero artwork bounds from a previous song (which may have had a different natural
    // aspect ratio) while the sheet is collapsed so the next expand or interactive drag starts with
    // aspect-matched fallback geometry instead of inheriting the prior track's proportions.
    LaunchedEffect(activeHeroCoverKey, playerSheetState.isVisible) {
        if (!playerSheetState.isVisible && morphAnchors.heroArtworkCoverKey != activeHeroCoverKey) {
            morphAnchors.heroArtworkBounds = null
            morphAnchors.heroArtworkCoverKey = activeHeroCoverKey
        }
    }

    // If Now Playing transitions into an active collapse (e.g. swipe-down or predictive back while
    // a menu was already closing), tear down any active context menu overlay immediately so no
    // orphaned droplet/capsule lingers over the revealed Homepage at stale Now Playing coordinates.
    LaunchedEffect(playerSheetState.isVisible, playerSheetState.morphDirection) {
        if (playerSheetState.isVisible &&
            playerSheetState.morphDirection == MiniPlayerMorphDirection.COLLAPSING
        ) {
            contextMenu?.dismissImmediately()
        }
    }

    // Pre-warm ambient palette + 64px bitmap + 48x48 Light/Dark fluid texture before MiniPlayer expands
    val nowPlayingAmbient = rememberAmbientArtwork(
        serverId = miniSnapshot?.serverId,
        coverArtId = miniSnapshot?.coverArtId,
        isOledMode = amColors.isOled,
        isDarkTheme = amColors.isDark,
    )
    val animatedArtworkRuntime = rememberAnimatedArtworkRuntime()
    val shouldOccludeAlbumArtwork = shouldClaimNowPlayingArtworkOcclusion(
        playerSheetState.isVisible, playerSheetState.isExpanded, playerSheetState.morphDirection,
    )
    LaunchedEffect(animatedArtworkRuntime, shouldOccludeAlbumArtwork) {
        animatedArtworkRuntime?.setNowPlayingOverlayOccluding(shouldOccludeAlbumArtwork)
    }
    DisposableEffect(animatedArtworkRuntime) {
        onDispose { animatedArtworkRuntime?.setNowPlayingOverlayOccluding(false) }
    }

    // Pre-seed LocalNowPlayingLiveCoverPainterHolder with Coil's cached thumbnail/hero or pre-warmed
    // ambient bitmap (priority 0 < PRIORITY_THUMBNAIL) for zero blank-backdrop static expand.
    val thumbCoverRequest = remember(sharedCoverRequest) { MiniPlayerMorphEngine.resolveMiniPlayerCoverRequest(sharedCoverRequest) }
    val syncCoverCacheHit = remember(context, sharedCoverRequest, thumbCoverRequest) {
        sharedCoverRequest?.resolveMemoryCacheHit(context) ?: thumbCoverRequest?.resolveMemoryCacheHit(context)
    }
    rememberLiveNowPlayingCoverPainter(
        context = context, coverRequest = sharedCoverRequest, preview = syncCoverCacheHit?.image, holder = liveCoverHolder,
        previewPriority = if (syncCoverCacheHit?.isExactTier == true) NowPlayingLiveCoverPainterHolder.PRIORITY_PREVIEW
        else NowPlayingLiveCoverPainterHolder.PRIORITY_THUMBNAIL,
    )
    val ambientFallbackPainter = remember(nowPlayingAmbient.bitmap) {
        nowPlayingAmbient.bitmap?.bitmap?.takeUnless { it.isRecycled }?.let { bmp ->
            runCatching { BitmapPainter(bmp.asImageBitmap()) }.getOrNull()
        }
    }
    if (syncCoverCacheHit == null && ambientFallbackPainter != null && liveCoverHolder != null && sharedCoverRequest != null) {
        SideEffect {
            liveCoverHolder.publish(sharedCoverRequest.artworkIdentityKey, ambientFallbackPainter, AMBIENT_FALLBACK_PAINTER_PRIORITY, null)
        }
    }

    val reduceMotion = mochiReduceMotion()
    val configuration = LocalConfiguration.current
    val view = LocalView.current
    val latestAmbientBitmap by rememberUpdatedState(nowPlayingAmbient.bitmap?.bitmap)
    val latestView by rememberUpdatedState(view)
    val latestContext by rememberUpdatedState(context)
    val latestConfig by rememberUpdatedState(configuration)
    val latestMiniSnapshot by rememberUpdatedState(miniSnapshot)
    val dynamicArtworkActiveProvider: () -> Boolean = remember(animatedArtworkRuntime, libraryBrowseViewModel, reduceMotion) {
        {
            if (reduceMotion || animatedArtworkRuntime == null) false
            else animatedArtworkRuntime.hasActiveDynamicArtworkForSongSync(
                resolveVerifiedDynamicArtworkSong(libraryBrowseViewModel.currentPlaybackSongSync(), latestMiniSnapshot),
            )
        }
    }
    val dynamicArtworkIntentSnapshotProvider: (MiniPlayerDynamicMorphIntent) -> MiniPlayerDynamicArtworkSnapshot? =
        remember(animatedArtworkRuntime, libraryBrowseViewModel, playerSheetState, reduceMotion) {
            { intent ->
                if (reduceMotion || animatedArtworkRuntime == null) null
                else {
                    val root = latestView.rootView
                    val dm = latestContext.resources.displayMetrics
                    val viewportAspect = resolveFullWindowViewportAspect(
                        rootViewWidthPx = root.width, rootViewHeightPx = root.height,
                        displayWidthPx = dm.widthPixels, displayHeightPx = dm.heightPixels,
                        fallbackScreenWidthDp = latestConfig.screenWidthDp, fallbackScreenHeightDp = latestConfig.screenHeightDp,
                    )
                    val pauseReason = if (playerSheetState.isDragging) AnimatedArtworkPlaybackGate.REASON_TRANSITION_DRAGGING
                    else AnimatedArtworkPlaybackGate.REASON_TRANSITION_SCALING
                    animatedArtworkRuntime.peekActiveDynamicSnapshotForSongSync(
                        song = resolveVerifiedDynamicArtworkSong(libraryBrowseViewModel.currentPlaybackSongSync(), latestMiniSnapshot),
                        fallbackStaticBitmap = latestAmbientBitmap, viewportAspectRatio = viewportAspect,
                        intent = intent, pauseReason = pauseReason,
                    )
                }
            }
        }
    val dynamicArtworkSnapshotProvider: () -> MiniPlayerDynamicArtworkSnapshot? =
        remember(dynamicArtworkIntentSnapshotProvider, playerSheetState) {
            {
                dynamicArtworkIntentSnapshotProvider(
                    resolveMiniPlayerDynamicMorphIntent(
                        playerSheetState.morphDirection, playerSheetState.isDragging, playerSheetState.lastExpandOriginWasDragCancel,
                    ),
                )
            }
        }

    CompositionLocalProvider(
        LocalMiniPlayerDynamicArtworkActiveProvider provides dynamicArtworkActiveProvider,
        LocalMiniPlayerDynamicArtworkSnapshotProvider provides dynamicArtworkSnapshotProvider,
        LocalMiniPlayerDynamicArtworkIntentSnapshotProvider provides dynamicArtworkIntentSnapshotProvider,
    ) {
        PlayerSheetOverlay(
            sheetState = playerSheetState,
            enabled = activeServerId != null && miniSnapshot != null,
            sharedCoverRequest = sharedCoverRequest,
            sharedCoverTitle = miniSnapshot?.title,
            miniPlayerArtworkBounds = morphAnchors.miniArtworkBounds,
            miniContainerBounds = morphAnchors.miniContainerBounds,
            miniPlayerArtist = miniSnapshot?.displayArtist,
            ambientPalette = nowPlayingAmbient.palette,
            heroArtworkBounds = morphAnchors.heroArtworkBounds,
            isPlaying = miniSnapshot?.isPlaying ?: false,
            compactArtworkBounds = morphAnchors.compactArtworkBounds,
            useCompactArtworkAnchor = morphAnchors.isNowPlayingCompactArtworkActive,
            interceptBackForSubView = morphAnchors.isNowPlayingSubViewActive,
            miniPlayerData = currentMiniPlayerData,
            compactMode = morphAnchors.isMiniPlayerCompact,
            backdropDarknessProvider = backdropDarknessProvider,
            longPressMenuCallbacks = miniPlayerLongPressMenuCallbacks,
            isOccludedByModal = isOccludedByModal,
        ) { expandProgress, isExpanded ->
            NowPlayingFullScreenHost(
                activeServerId = activeServerId,
                libraryBrowseViewModel = libraryBrowseViewModel,
                uiSettingsViewModel = uiSettingsViewModel,
                lyricsViewModel = lyricsViewModel,
                downloadsViewModel = downloadsViewModel,
                navState = navState,
                playerSheetState = playerSheetState,
                albumZoomController = albumZoomController,
                morphAnchors = morphAnchors,
                nowPlayingAmbient = nowPlayingAmbient,
                expandProgress = expandProgress,
                isExpanded = isExpanded,
                isWideLayout = isWideLayout,
                onRemediatePluginPlaybackError = onRemediatePluginPlaybackError,
                canSyncRemotePlayQueue = canSyncRemotePlayQueue,
                isSyncingRemotePlayQueue = isSyncingRemotePlayQueue,
                remotePlayQueuePrompt = remotePlayQueuePrompt,
                onSyncRemotePlayQueueNow = onSyncRemotePlayQueueNow,
                onAdoptRemotePlayQueue = onAdoptRemotePlayQueue,
                onDismissRemotePlayQueuePrompt = onDismissRemotePlayQueuePrompt,
            )
        }
    }
}

@Composable
private fun NowPlayingFullScreenHost(
    activeServerId: ServerId?,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    lyricsViewModel: LyricsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController? = null,
    morphAnchors: PlayerMorphAnchorState,
    nowPlayingAmbient: AmbientArtworkState,
    expandProgress: () -> Float,
    isExpanded: Boolean,
    isWideLayout: Boolean,
    onRemediatePluginPlaybackError: ((ServerId, PluginErrorCode) -> Unit)? = null,
    canSyncRemotePlayQueue: Boolean = false,
    isSyncingRemotePlayQueue: Boolean = false,
    remotePlayQueuePrompt: RemotePlayQueuePrompt? = null,
    onSyncRemotePlayQueueNow: (() -> Unit)? = null,
    onAdoptRemotePlayQueue: ((RemotePlayQueuePrompt) -> Unit)? = null,
    onDismissRemotePlayQueuePrompt: (() -> Unit)? = null,
) {
    val collectedPlaybackState by libraryBrowseViewModel.nowPlayingPlaybackState.collectAsStateWithLifecycle()
    val playbackState = reconcileNowPlayingFrame0PlaybackState(
        collected = collectedPlaybackState,
        syncSnapshot = libraryBrowseViewModel.currentNowPlayingPlaybackStateSync(),
    )
    val positionSource = remember(libraryBrowseViewModel) {
        PlaybackPositionSource(libraryBrowseViewModel.playbackPositionMs)
    }
    val playbackSettings by uiSettingsViewModel.playbackSettings.collectAsStateWithLifecycle()
    val nowPlayingBadgeMode by uiSettingsViewModel.nowPlayingBadgeMode.collectAsStateWithLifecycle()
    val lyricsState by lyricsViewModel.lyricsState.collectAsStateWithLifecycle()
    val positionProvider: PositionProvider = remember(lyricsViewModel) { lyricsViewModel::currentPositionMs }
    val recentHistory by libraryBrowseViewModel.recentHistory.collectAsStateWithLifecycle()
    val downloadedSongIds by downloadsViewModel.downloadedSongIds.collectAsStateWithLifecycle()
    val hasActiveSleepTimer by downloadsViewModel.hasActiveSleepTimer.collectAsStateWithLifecycle()
    val sleepTimerSource = remember(downloadsViewModel) {
        SleepTimerSource(downloadsViewModel.sleepTimerState)
    }
    val eqState by downloadsViewModel.eqState.collectAsStateWithLifecycle()

    val contextMenu = LocalAmContextMenuState.current
    val songActions = LocalSongActions.current
    val navigator = rememberBrowseNavigator(
        libraryBrowseViewModel = libraryBrowseViewModel,
        navState = navState,
        albumZoomController = albumZoomController,
    )

    val transportActions = remember(libraryBrowseViewModel, onRemediatePluginPlaybackError) {
        NowPlayingTransportActions(
            onTogglePlayPause = libraryBrowseViewModel::togglePlayPause,
            onSkipPrevious = libraryBrowseViewModel::skipToPrevious,
            onSkipNext = libraryBrowseViewModel::skipToNext,
            onSeekTo = libraryBrowseViewModel::seekTo,
            onSeekBy = libraryBrowseViewModel::seekBy,
            onToggleShuffle = libraryBrowseViewModel::toggleShuffle,
            onCycleRepeatMode = libraryBrowseViewModel::cycleRepeatMode,
            onToggleAutoplay = libraryBrowseViewModel::toggleAutoplay,
            onToggleFavoriteCurrent = libraryBrowseViewModel::toggleFavoriteCurrent,
            canRateSong = libraryBrowseViewModel::canRateSong,
            onRateSong = libraryBrowseViewModel::setSongRating,
            onDismissError = libraryBrowseViewModel::clearPlaybackError,
            onRetryPlayback = libraryBrowseViewModel::retryPlayback,
            onRemediatePluginError = onRemediatePluginPlaybackError,
        )
    }
    val queueActions = remember(
        libraryBrowseViewModel,
        songActions,
        onSyncRemotePlayQueueNow,
        onAdoptRemotePlayQueue,
        onDismissRemotePlayQueuePrompt,
    ) {
        NowPlayingQueueActions(
            onToggleFavoriteSong = songActions::toggleStar,
            onPlayNextSong = songActions::playNext,
            onPlayLaterSong = songActions::playLater,
            onSkipToQueueIndex = libraryBrowseViewModel::skipToQueueIndex,
            onRemoveQueueItem = libraryBrowseViewModel::removeQueueItem,
            onMoveQueueItem = libraryBrowseViewModel::moveQueueItem,
            onPlayHistorySong = { song ->
                if (libraryBrowseViewModel.playbackState.value.queueSnapshot.items.isNotEmpty()) {
                    libraryBrowseViewModel.playNext(song)
                    libraryBrowseViewModel.skipToNext()
                } else {
                    libraryBrowseViewModel.playSongs(listOf(song), startIndex = 0)
                }
            },
            onSyncRemotePlayQueueNow = onSyncRemotePlayQueueNow,
            onAdoptRemotePlayQueue = onAdoptRemotePlayQueue,
            onDismissRemotePlayQueuePrompt = onDismissRemotePlayQueuePrompt,
        )
    }
    val lyricsActions = remember(lyricsViewModel) {
        NowPlayingLyricsActions(
            onToggleTranslation = lyricsViewModel::toggleTranslation,
            onToggleRomanization = lyricsViewModel::toggleRomanization,
            onToggleInactiveLineBlur = lyricsViewModel::toggleInactiveLineBlur,
            onToggleKeepScreenOn = lyricsViewModel::toggleKeepScreenOn,
            onAdjustOffsetMs = lyricsViewModel::adjustOffsetMs,
            onResetOffsetMs = lyricsViewModel::resetOffsetMs,
            onRetryFetch = lyricsViewModel::refreshLyrics,
            onPanelVisibleChanged = lyricsViewModel::setLyricsPanelVisible,
        )
    }
    val audioActions = remember(uiSettingsViewModel, downloadsViewModel) {
        NowPlayingAudioActions(
            onUpdateCrossfadeDurationSec = uiSettingsViewModel::updateCrossfadeDurationSec,
            onUpdateCrossfadeMode = uiSettingsViewModel::updateCrossfadeMode,
            onStartSleepTimer = downloadsViewModel::startSleepTimer,
            onStartSleepTimerEndOfTrack = downloadsViewModel::startSleepTimerEndOfTrack,
            onCancelSleepTimer = downloadsViewModel::cancelSleepTimer,
            onSetPlaybackSpeed = downloadsViewModel::setPlaybackSpeed,
            onSetPodcastOnlyPlaybackSpeedEnabled = downloadsViewModel::setPodcastOnlyPlaybackSpeedEnabled,
            onSetLockPitch = downloadsViewModel::setLockPitch,
            onSetEqEnabled = downloadsViewModel::setEqEnabled,
            onSelectEqPreset = downloadsViewModel::selectEqPreset,
            onSetEqBandLevel = downloadsViewModel::setEqBandLevel,
            onCreateSystemEqIntent = downloadsViewModel::createSystemEqualizerIntent,
            onUpdateDspSettings = uiSettingsViewModel::updateDspSettings,
            onSetPerDeviceProfilesEnabled = uiSettingsViewModel::setPerDeviceProfilesEnabled,
            onUpdatePerDeviceProfile = uiSettingsViewModel::updatePerDeviceProfile,
            onSetNowPlayingBadgeMode = uiSettingsViewModel::setNowPlayingBadgeMode,
            onUpdateStreamingQualityCeiling = uiSettingsViewModel::updateStreamingQualityCeiling,
            onUpdateWifiProfile = uiSettingsViewModel::updateWifiProfile,
            onUpdateCellularProfile = uiSettingsViewModel::updateCellularProfile,
            onUpdateDsdOutputMode = uiSettingsViewModel::updateDsdOutputMode,
            onRetryUsbDeviceConnection = uiSettingsViewModel::retryUsbDeviceConnection,
            onReleaseUsbDevice = uiSettingsViewModel::releaseUsbDevice,
        )
    }
    val navigationActions = remember(activeServerId, libraryBrowseViewModel, navigator, songActions) {
        NowPlayingNavigationActions(
            onGoToAlbum = { srv, albumId -> if (activeServerId == srv) navigator.openPreparedAlbum(srv, albumId) },
            onGoToArtists = { srv, refs -> if (activeServerId == srv) navigator.openPreparedArtists(srv, refs) },
            onGoToPodcast = { srv, podcastId, fallback -> if (activeServerId == srv) navigator.openPreparedPodcast(srv, podcastId, fallback) },
            onPrepareGoToAlbum = { srv, albumId, fallback ->
                if (activeServerId == srv) libraryBrowseViewModel.prepareAlbumById(srv, albumId, fallback)
            },
            onPrepareGoToArtists = { srv, refs ->
                if (activeServerId == srv && refs.size == 1) libraryBrowseViewModel.prepareArtistByRef(srv, refs.first())
            },
            onPrepareGoToPodcast = { srv, podcastId, fallback ->
                if (activeServerId == srv) libraryBrowseViewModel.preparePodcastById(srv, podcastId, fallback)
            },
            onShowMediaInfo = songActions::showMediaInfo,
            onDownloadSong = songActions::downloadSong,
        )
    }
    val morphCallbacks = remember(libraryBrowseViewModel, morphAnchors) {
        NowPlayingMorphCallbacks(
            onHeroArtworkBoundsChanged = { bounds ->
                val currentCover = libraryBrowseViewModel.currentPlaybackSongSync()?.let { song ->
                    "${song.serverId.value}:${song.coverArtId.orEmpty()}"
                }
                morphAnchors.heroArtworkCoverKey = currentCover
                morphAnchors.heroArtworkBounds = bounds
            },
            onCompactArtworkBoundsChanged = { morphAnchors.compactArtworkBounds = it },
            onSubViewActiveChanged = { morphAnchors.isNowPlayingSubViewActive = it },
            onCompactArtworkAnchorActiveChanged = { morphAnchors.isNowPlayingCompactArtworkActive = it },
        )
    }

    CompositionLocalProvider(
        LocalNowPlayingSheetMotionState provides NowPlayingSheetMotionState(
            isDragging = playerSheetState.isDragging,
            isCollapsing = playerSheetState.morphDirection == MiniPlayerMorphDirection.COLLAPSING && !playerSheetState.isSettledExpanded,
            lastExpandOriginWasDragCancel = playerSheetState.lastExpandOriginWasDragCancel,
        ),
    ) {
        NowPlayingFullScreen(
            playbackState = playbackState, playbackSettings = playbackSettings, lyricsState = lyricsState,
            positionProvider = positionProvider, positionSource = positionSource, recentHistory = recentHistory,
            ambient = nowPlayingAmbient, downloadedSongIds = downloadedSongIds,
            expandProgress = expandProgress, isExpanded = isExpanded,
            isMorphSettled = playerSheetState.isSettledExpanded, isWideLayout = isWideLayout,
            onCollapse = { contextMenu?.dismissImmediately(); playerSheetState.collapse() },
            transportActions = transportActions, queueActions = queueActions, lyricsActions = lyricsActions,
            audioActions = audioActions, navigationActions = navigationActions, morphCallbacks = morphCallbacks,
            openQueueRequestEpoch = morphAnchors.openQueueRequestEpoch, hasActiveSleepTimer = hasActiveSleepTimer,
            sleepTimerSource = sleepTimerSource, eqState = eqState, nowPlayingBadgeMode = nowPlayingBadgeMode,
            canSyncRemotePlayQueue = canSyncRemotePlayQueue, isSyncingRemotePlayQueue = isSyncingRemotePlayQueue,
            remotePlayQueuePrompt = remotePlayQueuePrompt,
        )
    }
}
