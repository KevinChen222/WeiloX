package com.amplayer.navidrome.ui.player

import android.provider.Settings
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.lyrics.share.CoverBitmapProvider
import com.amplayer.navidrome.core.lyrics.share.LyricsShareCardSheet
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.ui.SongDownloadActionOutcome
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.NativeArtworkViewerOverlay
import com.amplayer.navidrome.ui.common.NowPlayingRatingPopover
import com.amplayer.navidrome.ui.formatLyricsControlsSubtitle
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.prewarmAmbientArtwork
import com.amplayer.navidrome.ui.resolveSongDownloadActionOutcome
import com.amplayer.navidrome.ui.showNotice
import com.amplayer.navidrome.ui.showSongMenu
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal const val OPAQUE_NOW_PLAYING_EXPAND_THRESHOLD: Float = 0.95f
internal const val GO_TO_UNDERNEATH_FRAME_FALLBACK_MS: Long = 48L

internal enum class GoToCollapseStrategy {
    IMMEDIATE_COMMIT_AND_COLLAPSE,
    COMMIT_UNDERNEATH_WAIT_FRAME_THEN_COLLAPSE,
    COLLAPSE_THEN_FLUSH_ON_SETTLE,
}

internal fun resolveGoToCollapseStrategy(
    commitImmediately: Boolean,
    expandProgress: Float,
): GoToCollapseStrategy = when {
    commitImmediately -> GoToCollapseStrategy.IMMEDIATE_COMMIT_AND_COLLAPSE
    expandProgress.isFinite() && expandProgress >= OPAQUE_NOW_PLAYING_EXPAND_THRESHOLD ->
        GoToCollapseStrategy.COMMIT_UNDERNEATH_WAIT_FRAME_THEN_COLLAPSE
    else -> GoToCollapseStrategy.COLLAPSE_THEN_FLUSH_ON_SETTLE
}

internal fun executeGoToCollapseTransition(
    scope: CoroutineScope,
    gate: GoToTransitionGate,
    targetServerId: ServerId,
    latestActiveServerId: () -> ServerId?,
    expandProgress: () -> Float,
    plan: GoToTransitionPlan,
    prepareDestination: () -> Unit,
    commitDestination: () -> Unit,
    onCollapse: () -> Unit,
    awaitMountedFrame: suspend () -> Unit = {
        withTimeoutOrNull(GO_TO_UNDERNEATH_FRAME_FALLBACK_MS) {
            withFrameNanos { }
        }
    },
    onBeforeAsyncCollapse: () -> Unit = {},
): Job? {
    val token = gate.schedule(
        targetServerId = targetServerId,
        prepare = prepareDestination,
        commit = commitDestination,
    )
    return when (resolveGoToCollapseStrategy(plan.commitImmediately, expandProgress())) {
        GoToCollapseStrategy.IMMEDIATE_COMMIT_AND_COLLAPSE -> {
            gate.commitIfPending(
                token = token,
                activeServerId = targetServerId,
            )
            onCollapse()
            null
        }
        GoToCollapseStrategy.COMMIT_UNDERNEATH_WAIT_FRAME_THEN_COLLAPSE -> {
            onBeforeAsyncCollapse()
            gate.commitIfPending(
                token = token,
                activeServerId = targetServerId,
            )
            scope.launch {
                awaitMountedFrame()
                onCollapse()
            }
        }
        GoToCollapseStrategy.COLLAPSE_THEN_FLUSH_ON_SETTLE -> {
            onBeforeAsyncCollapse()
            onCollapse()
            scope.launch {
                val safetyTimeoutMs = (plan.routePushDelayMs + 480L).coerceIn(680L, 1800L)
                delay(safetyTimeoutMs)
                if (expandProgress() <= 0.02f) {
                    gate.commitIfPending(
                        token = token,
                        activeServerId = latestActiveServerId(),
                    )
                }
            }
        }
    }
}

internal class NowPlayingMenuHandlers(
    val navigateAndCollapseGracefully: (ServerId, () -> Unit, () -> Unit) -> Unit,
    val openCurrentSongMenu: (Rect, String) -> Unit,
    val openGoToMenu: (Rect?, Boolean, String) -> Unit,
    val openGoToSheet: (Boolean) -> Unit,
)

@Composable
internal fun rememberNowPlayingMenuHandlers(
    contextState: NowPlayingMenuContextState,
    goToState: NowPlayingGoToOverlayState,
    expandProgress: () -> Float,
    nowPlayingMenuBackdrop: LiquidBackdrop,
    queueActions: NowPlayingQueueActions,
    navigationActions: NowPlayingNavigationActions,
    callbacks: NowPlayingMenuCallbacks,
): NowPlayingMenuHandlers {
    val context = LocalContext.current
    val view = LocalView.current
    val colors = AmTheme.colors
    val motionConfig = LocalAmMotionConfig.current
    val contextMenu = LocalAmContextMenuState.current
    val toastController = LocalWeiloToastController.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current

    val navigationCollapseScope = rememberCoroutineScope()
    val goToTransitionGate = remember { GoToTransitionGate() }
    var pendingGoToJob by remember { mutableStateOf<Job?>(null) }
    val latestSongServerId by rememberUpdatedState(contextState.currentSong?.serverId)
    DisposableEffect(Unit) {
        onDispose {
            pendingGoToJob?.cancel()
            pendingGoToJob = null
            goToTransitionGate.flushOnCollapseComplete(activeServerId = latestSongServerId)
        }
    }

    // Single-handoff Go-To transition:
    // 1. When full-screen Now Playing is opaque over Layer 0 (normal expanded state), prepare AND
    //    commit the destination route silently underneath first (no horizontal slide-in; reuses
    //    identical already-open album), wait 1 frame for Frame-0 mount, then collapse once so the
    //    collapse reveals the target screen directly with zero Home-screen flash.
    // 2. When reduceMotion / animatorScale=0 is active, commit & collapse immediately.
    // 3. Fallback (partially collapsed sheet): collapse first and flush via DisposableEffect / safety timer.
    val navigateAndCollapseGracefully: (ServerId, () -> Unit, () -> Unit) -> Unit =
        { targetServerId, prepareDestination, commitDestination ->
            contextMenu?.dismissImmediately()
            callbacks.onNavigatingGoToCollapseChanged(true)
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
            val prewarmCoverId = contextState.currentSong?.coverArtId
            val isOled = colors.isOled
            val isDark = colors.isDark
            pendingGoToJob = executeGoToCollapseTransition(
                scope = navigationCollapseScope,
                gate = goToTransitionGate,
                targetServerId = targetServerId,
                latestActiveServerId = { latestSongServerId },
                expandProgress = expandProgress,
                plan = plan,
                prepareDestination = prepareDestination,
                commitDestination = commitDestination,
                onCollapse = callbacks.onCollapse,
                onBeforeAsyncCollapse = {
                    // Pre-warm destination ambient bitmap, HCT palette, and DETAIL_640 cover on
                    // background threads while the destination mounts and player sheet collapses.
                    navigationCollapseScope.launch {
                        prewarmAmbientArtwork(
                            context = context,
                            serverId = targetServerId,
                            coverArtId = prewarmCoverId,
                            isOledMode = isOled,
                            isDarkTheme = isDark,
                        )
                    }
                },
            )
        }

    val openCurrentSongMenu: (Rect, String) -> Unit = { anchorBounds, anchorId ->
        contextState.currentSong?.let { song ->
            val hasShareableLyrics = contextState.lyricsState.track?.let { !it.isEmpty } == true
            val isSongDownloaded = song.id in contextState.downloadedSongIds
            val rootHeight = view.height.coerceAtLeast(1).toFloat()
            val anchorY = (anchorBounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
            contextMenu?.showSongMenu(
                song = song,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = anchorBounds,
                anchorId = anchorId,
                isDarkSurface = true,
                ambientPalette = contextState.ambient.palette,
                backdrop = nowPlayingMenuBackdrop,
                context = context,
                toastController = toastController,
                isDownloaded = isSongDownloaded,
                accentColor = colors.brandPrimary,
                onPlayNext = queueActions.onPlayNextSong,
                onPlayLater = queueActions.onPlayLaterSong,
                onToggleStar = queueActions.onToggleFavoriteSong,
                onDownload = if (song.serverId.isLocalFolderId) null else { target ->
                    val outcome = resolveSongDownloadActionOutcome(
                        isLocalFolder = target.serverId.isLocalFolderId,
                        isDownloaded = target.id in contextState.downloadedSongIds,
                        canDownload = navigationActions.onDownloadSong != null,
                    )
                    if (outcome == SongDownloadActionOutcome.START_DOWNLOAD) {
                        navigationActions.onDownloadSong?.invoke(target)
                    }
                    outcome.showNotice(toastController)
                },
                onShare = if (song.serverId.isLocalFolderId) null else { target ->
                    songActions.shareSong(target)
                },
                onAddToPlaylist = { playlistActions.add(listOf(it)) },
                onGoToAlbum = { srv, id ->
                    val fallbackSummary = buildFallbackAlbumSummary(song, srv, id)
                    navigateAndCollapseGracefully(
                        srv,
                        { navigationActions.onPrepareGoToAlbum?.invoke(srv, id, fallbackSummary) },
                        { navigationActions.onGoToAlbum(srv, id) },
                    )
                },
                onGoToPodcast = navigationActions.onGoToPodcast?.let { goToPodcast ->
                    { srv, podcastId, explicitFallback ->
                        val fallbackSummary = explicitFallback ?: buildFallbackPodcastSummary(song, srv, podcastId)
                        navigateAndCollapseGracefully(
                            srv,
                            { navigationActions.onPrepareGoToPodcast?.invoke(srv, podcastId, fallbackSummary) },
                            { goToPodcast(srv, podcastId, fallbackSummary) },
                        )
                    }
                },
                onGoToArtists = { srv, refs ->
                    navigateAndCollapseGracefully(
                        srv,
                        { navigationActions.onPrepareGoToArtists?.invoke(srv, refs) },
                        { navigationActions.onGoToArtists(srv, refs) },
                    )
                },
                onShowMediaInfo = navigationActions.onShowMediaInfo,
                mediaInfoLabel = context.getString(R.string.player_media_info_label),
                saveOfflineLabel = context.getString(R.string.player_menu_cache_offline),
                showLyricsControls = contextState.isLyricsMode,
                lyricsControlsSubtitle = if (contextState.isLyricsMode) {
                    formatLyricsControlsSubtitle(contextState.lyricsState)
                } else {
                    null
                },
                onOpenLyricsControls = {
                    handoffContextMenuToLyricsControlsSheet(contextMenu, callbacks.onLyricsControlsInteraction, callbacks.onOpenLyricsControlsSheet)
                },
                onRateSong = if (callbacks.canRateSong(song)) callbacks.onOpenRatingPopover else null,
                onShareLyrics = {
                    if (hasShareableLyrics) {
                        callbacks.onLyricsControlsInteraction()
                        callbacks.onOpenShareSheet(contextState.activeLyricsLineIndex.takeIf { it >= 0 })
                    } else {
                        toastController.showInfo(context.getString(R.string.player_lyrics_share_unavailable))
                    }
                },
            )
        }
    }

    val openGoToMenu: (Rect?, Boolean, String) -> Unit = { explicitBounds, fromCompactHeader, anchorId ->
        if (contextMenu?.currentRequest?.anchorId == anchorId) {
            callbacks.onLyricsControlsInteraction()
            contextMenu.dismiss()
        } else if (goToState.showGoToSheet && goToState.openedFromCompactHeader == fromCompactHeader) {
            callbacks.onLyricsControlsInteraction()
            callbacks.onDismissGoToSheet()
        } else {
            val song = contextState.currentSong
            if (song != null && resolveGoToTargets(song).hasAnyTarget) {
                callbacks.onLyricsControlsInteraction()
                val activeAnchor = resolveNowPlayingGoToAnchorRect(
                    state = goToState.copy(openedFromCompactHeader = fromCompactHeader),
                    explicitBounds = explicitBounds,
                )
                val rootHeight = view.height.coerceAtLeast(1).toFloat()
                val anchorY = activeAnchor?.let { (it.center.y / rootHeight).coerceIn(0.05f, 0.95f) }
                    ?: if (fromCompactHeader) 0.12f else 0.65f
                val shownInHost = contextMenu?.showNowPlayingGoToMenu(
                    song = song,
                    anchorBoundsInRoot = activeAnchor,
                    anchorYFraction = anchorY,
                    anchorId = anchorId,
                    ambientPalette = contextState.ambient.palette,
                    backdrop = nowPlayingMenuBackdrop,
                    context = context,
                    onGoToAlbum = { srv, albumId ->
                        val fallbackSummary = buildFallbackAlbumSummary(song, srv, albumId)
                        navigateAndCollapseGracefully(
                            srv,
                            { navigationActions.onPrepareGoToAlbum?.invoke(srv, albumId, fallbackSummary) },
                            { navigationActions.onGoToAlbum(srv, albumId) },
                        )
                    },
                    onGoToArtist = { srv, artistRef ->
                        val refs = persistentListOf(artistRef)
                        navigateAndCollapseGracefully(
                            srv,
                            { navigationActions.onPrepareGoToArtists?.invoke(srv, refs) },
                            { navigationActions.onGoToArtists(srv, refs) },
                        )
                    },
                    onGoToPodcast = navigationActions.onGoToPodcast?.let { goToPodcast ->
                        { srv, podcastId ->
                            val fallbackSummary = buildFallbackPodcastSummary(song, srv, podcastId)
                            navigateAndCollapseGracefully(
                                srv,
                                { navigationActions.onPrepareGoToPodcast?.invoke(srv, podcastId, fallbackSummary) },
                                { goToPodcast(srv, podcastId, fallbackSummary) },
                            )
                        }
                    },
                ) ?: false
                if (!shownInHost) {
                    callbacks.onShowGoToSheetFallback(activeAnchor, fromCompactHeader)
                }
            }
        }
    }

    val openGoToSheet: (Boolean) -> Unit = { fromCompactHeader ->
        openGoToMenu(null, fromCompactHeader, resolveNowPlayingGoToAnchorId(fromCompactHeader))
    }

    return NowPlayingMenuHandlers(
        navigateAndCollapseGracefully = navigateAndCollapseGracefully,
        openCurrentSongMenu = openCurrentSongMenu,
        openGoToMenu = openGoToMenu,
        openGoToSheet = openGoToSheet,
    )
}

/**
 * In-window sibling overlays rendered outside `liquidGlassSource(nowPlayingMenuBackdrop)` so live
 * backdrop blur/refraction samples the full Now Playing stage with zero recursion and zero
 * cross-Window dialog flicker.
 */
@Composable
internal fun NowPlayingModalOverlays(
    mediaState: NowPlayingStageMediaState,
    isExpanded: Boolean,
    sleepTimerSource: SleepTimerSource?,
    nowPlayingMenuBackdrop: LiquidBackdrop,
    audioActions: NowPlayingAudioActions,
    navigationActions: NowPlayingNavigationActions,
    goTo: NowPlayingGoToOverlay,
    quality: NowPlayingQualityOverlay,
    extras: NowPlayingExtrasOverlay,
    share: NowPlayingShareOverlay,
    artworkViewer: NowPlayingArtworkViewerOverlay,
    rating: NowPlayingRatingOverlay = NowPlayingRatingOverlay(),
) {
    val contextMenu = LocalAmContextMenuState.current
    var shareSession by remember { mutableStateOf(ShareOverlaySessionState()) }
    var ratingSession by remember { mutableStateOf(RatingOverlaySessionState()) }
    val (currentSong, playbackState, playbackSettings, lyricsState, mediaInfo, ambient) = mediaState

    if (goTo.state.showGoToSheet && currentSong != null) {
        val activeGoToAnchor = resolveNowPlayingGoToAnchorRect(goTo.state)
        val anchorId = resolveNowPlayingGoToAnchorId(goTo.state.openedFromCompactHeader)
        NowPlayingGoToSheet(
            song = currentSong,
            anchorBoundsInRoot = activeGoToAnchor,
            onGoToAlbum = { srv, albumId ->
                val fallbackSummary = buildFallbackAlbumSummary(currentSong, srv, albumId)
                goTo.actions.navigateAndCollapseGracefully(
                    srv,
                    { navigationActions.onPrepareGoToAlbum?.invoke(srv, albumId, fallbackSummary) },
                    { navigationActions.onGoToAlbum(srv, albumId) },
                )
            },
            onGoToArtist = { srv, artistRef ->
                val refs = persistentListOf(artistRef)
                goTo.actions.navigateAndCollapseGracefully(
                    srv,
                    { navigationActions.onPrepareGoToArtists?.invoke(srv, refs) },
                    { navigationActions.onGoToArtists(srv, refs) },
                )
            },
            onGoToPodcast = navigationActions.onGoToPodcast?.let { goToPodcast ->
                { srv, podcastId ->
                    val fallbackSummary = buildFallbackPodcastSummary(currentSong, srv, podcastId)
                    goTo.actions.navigateAndCollapseGracefully(
                        srv,
                        { navigationActions.onPrepareGoToPodcast?.invoke(srv, podcastId, fallbackSummary) },
                        { goToPodcast(srv, podcastId, fallbackSummary) },
                    )
                }
            },
            onDismiss = goTo.actions.onDismissGoToSheet,
            backdrop = nowPlayingMenuBackdrop,
            ambientPalette = ambient.palette,
            anchorId = anchorId,
            modifier = Modifier.fillMaxSize(),
        )
    }

    androidx.compose.runtime.CompositionLocalProvider(
        LocalSignalPathUsbActions provides remember(audioActions) {
            SignalPathUsbActions(audioActions.onRetryUsbDeviceConnection, audioActions.onUpdateDsdOutputMode) { audioActions.onReleaseUsbDevice(false) }
        },
    ) {
        NowPlayingMediaInfoDialog(
            mediaInfo = mediaInfo, playbackState = playbackState, onDismiss = quality.actions.onDismiss,
            badgeMode = quality.state.badgeMode, onSelectBadgeMode = audioActions.onSetNowPlayingBadgeMode,
            playbackSettings = playbackSettings, onUpdateStreamingQualityCeiling = audioActions.onUpdateStreamingQualityCeiling,
            onUpdateWifiProfile = audioActions.onUpdateWifiProfile, onUpdateCellularProfile = audioActions.onUpdateCellularProfile,
            visible = resolveNowPlayingQualityDialogVisible(isExpanded, quality.state.showDialog, currentSong != null),
            anchorBoundsInRoot = quality.state.anchorRect, backdrop = nowPlayingMenuBackdrop,
            interceptBack = isExpanded && contextMenu?.isVisible != true, onMountedChanged = quality.actions.onMountedChanged,
        )
    }

    val ratingStep = resolveNowPlayingRatingOverlayStep(
        session = ratingSession,
        isExpanded = isExpanded,
        showPopover = rating.state.showPopover,
        isOverlayMounted = rating.state.isOverlayMounted,
        currentSong = currentSong,
    )
    SideEffect { if (ratingSession != ratingStep.nextSession) ratingSession = ratingStep.nextSession }
    NowPlayingRatingPopover(
        song = ratingStep.displaySong,
        visible = ratingStep.visible,
        anchorBoundsInRoot = rating.state.anchorRect,
        backdrop = nowPlayingMenuBackdrop,
        interceptBack = isExpanded && contextMenu?.isVisible != true,
        onSelectRating = { song, stars ->
            if (ratingStep.canSubmitRating && song.serverId == currentSong?.serverId && song.id == currentSong.id) {
                rating.actions.onSelectRating(song, stars)
            }
        },
        onDismiss = rating.actions.onDismiss,
        onMountedChanged = rating.actions.onMountedChanged,
    )

    PlayerExtrasSheet(
        sleepTimerState = extras.state.sleepTimerState,
        sleepTimerSource = sleepTimerSource,
        playbackSpeed = playbackState.playbackSpeed,
        lockPitch = playbackState.lockPitch,
        eqState = extras.state.eqState,
        isPodcastEpisode = currentSong?.isPodcastEpisode == true,
        isPodcastOnlySpeedEnabled = playbackState.isPodcastOnlySpeedEnabled,
        onSetPodcastOnlyPlaybackSpeedEnabled = audioActions.onSetPodcastOnlyPlaybackSpeedEnabled,
        crossfadeDurationSec = playbackSettings.crossfadeDurationSec,
        crossfadeMode = playbackSettings.effectiveCrossfadeMode,
        directBypass = playbackSettings.directBypass,
        onOpenHifiDsp = extras.actions.onOpenHifiDsp,
        onUpdateCrossfadeDurationSec = audioActions.onUpdateCrossfadeDurationSec,
        onUpdateCrossfadeMode = audioActions.onUpdateCrossfadeMode,
        onStartSleepTimer = audioActions.onStartSleepTimer,
        onStartSleepTimerEndOfTrack = audioActions.onStartSleepTimerEndOfTrack,
        onCancelSleepTimer = audioActions.onCancelSleepTimer,
        onSetPlaybackSpeed = audioActions.onSetPlaybackSpeed,
        onSetLockPitch = audioActions.onSetLockPitch,
        onSetEqEnabled = audioActions.onSetEqEnabled,
        onSelectEqPreset = audioActions.onSelectEqPreset,
        onSetEqBandLevel = audioActions.onSetEqBandLevel,
        onCreateSystemEqIntent = audioActions.onCreateSystemEqIntent,
        onDismiss = extras.actions.onDismissExtrasSheet,
        visible = resolveNowPlayingSheetVisible(
            isExpanded = isExpanded,
            showSheet = extras.state.showExtrasSheet,
        ),
        anchorBoundsInRoot = extras.state.anchorRect,
        backdrop = nowPlayingMenuBackdrop,
        interceptBack = isExpanded && contextMenu?.isVisible != true,
        onMountedChanged = extras.actions.onExtrasOverlayMountedChanged,
    )

    val guardedDspUpdater = rememberDirectDsdConflictGuardedDspUpdater(
        currentDsp = playbackSettings.dspSettings,
        onUpdateDspSettings = audioActions.onUpdateDspSettings,
        onSwitchDsdToPcm = { audioActions.onUpdateDsdOutputMode(com.amplayer.navidrome.core.model.DsdOutputMode.ALWAYS_PCM) },
    )
    HifiDspSheet(
        dspSettings = playbackSettings.dspSettings,
        directBypass = playbackSettings.directBypass,
        perDeviceProfilesEnabled = playbackSettings.perDeviceProfilesEnabled,
        perDeviceProfiles = playbackSettings.perDeviceProfiles,
        activeDeviceCategory = playbackState.activeDeviceCategory,
        onUpdateDspSettings = guardedDspUpdater,
        onSetPerDeviceProfilesEnabled = audioActions.onSetPerDeviceProfilesEnabled,
        onUpdatePerDeviceProfile = audioActions.onUpdatePerDeviceProfile,
        onDismiss = extras.actions.onDismissHifiDspSheet,
        visible = resolveNowPlayingSheetVisible(
            isExpanded = isExpanded,
            showSheet = extras.state.showHifiDspSheet,
        ),
        anchorBoundsInRoot = extras.state.anchorRect,
        backdrop = nowPlayingMenuBackdrop,
        interceptBack = isExpanded && contextMenu?.isVisible != true,
        onMountedChanged = extras.actions.onHifiDspOverlayMountedChanged,
    )

    // Full-screen Lyrics Share Card editor overlay with unified Jelly bloom/retract motion
    val shareTrack = lyricsState.track
    val candidateSharePayload = if (share.state.showShareSheet && shareTrack != null && !shareTrack.isEmpty && currentSong != null) {
        buildShareSheetOverlayPayload(
            song = currentSong,
            track = shareTrack,
            ambient = ambient,
            initialLineIndex = share.state.initialLineIndex,
        )
    } else {
        null
    }
    val shareStep = resolveNowPlayingShareOverlayStep(
        session = shareSession,
        isExpanded = isExpanded,
        showShareSheet = share.state.showShareSheet,
        isOverlayMounted = share.state.isOverlayMounted,
        currentSong = currentSong,
        candidatePayload = candidateSharePayload,
    )
    SideEffect { if (shareSession != shareStep.nextSession) shareSession = shareStep.nextSession }
    val latestOnDismissShare by rememberUpdatedState(share.actions.onDismiss)
    LaunchedEffect(shareStep.shouldDismiss) { if (shareStep.shouldDismiss) latestOnDismissShare() }
    val effectiveSharePayload = shareStep.nextSession.retainedPayload
    val shareActionsEnabled = canStartShareSheetExport(shareStep)
    NowPlayingFullScreenAnimatedOverlay(
        visible = shareStep.visible,
        onDismiss = share.actions.onDismiss,
        interceptBack = isExpanded && contextMenu?.isVisible != true,
        onMountedChanged = share.actions.onMountedChanged,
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
                coverBitmapProvider = CoverBitmapProvider { payload.coverBitmap?.bitmap?.takeIf { !it.isRecycled } },
                actionsEnabled = shareActionsEnabled,
                onDismiss = share.actions.onDismiss,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    resolveNowPlayingArtworkViewerTarget(
        isExpanded = isExpanded,
        showViewer = artworkViewer.showViewer,
        currentSong = currentSong,
    )?.let { target ->
        NativeArtworkViewerOverlay(
            target = target,
            onDismiss = artworkViewer.onDismiss,
        )
    }
}
