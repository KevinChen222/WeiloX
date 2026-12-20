package com.amplayer.navidrome.ui.player

import android.provider.Settings
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.lyrics.share.CoverBitmapProvider
import com.amplayer.navidrome.core.lyrics.share.LyricsShareCardSheet
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.data.NowPlayingBadgeMode
import com.amplayer.navidrome.ui.AmbientArtworkState
import com.amplayer.navidrome.ui.SongDownloadActionOutcome
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.NativeArtworkViewerOverlay
import com.amplayer.navidrome.ui.common.NativeArtworkViewerTarget
import com.amplayer.navidrome.ui.common.NowPlayingRatingPopover
import com.amplayer.navidrome.ui.formatLyricsControlsSubtitle
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.prewarmAmbientArtwork
import com.amplayer.navidrome.ui.resolveSongDownloadActionOutcome
import com.amplayer.navidrome.ui.showNotice
import com.amplayer.navidrome.ui.showSongMenu
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

internal class NowPlayingMenuHandlers(
    val navigateAndCollapseGracefully: (ServerId, () -> Unit, () -> Unit) -> Unit,
    val openCurrentSongMenu: (Rect, String) -> Unit,
    val openGoToMenu: (Rect?, Boolean, String) -> Unit,
    val openGoToSheet: (Boolean) -> Unit,
)

@Composable
internal fun rememberNowPlayingMenuHandlers(
    currentSong: Song?,
    lyricsState: LyricsUiState,
    ambient: AmbientArtworkState,
    downloadedSongIds: ImmutableSet<String>,
    expandProgress: () -> Float,
    isLyricsMode: Boolean,
    activeLyricsLineIndex: Int,
    showGoToSheet: Boolean,
    goToOpenedFromCompactHeader: Boolean,
    controlsGoToAnchorRect: Rect?,
    compactGoToAnchorRect: Rect?,
    nowPlayingMenuBackdrop: LiquidBackdrop,
    onCollapse: () -> Unit,
    queueActions: NowPlayingQueueActions,
    navigationActions: NowPlayingNavigationActions,
    onNavigatingGoToCollapseChanged: (Boolean) -> Unit,
    onLyricsControlsInteraction: () -> Unit,
    onOpenLyricsControlsSheet: () -> Unit,
    onOpenShareSheet: (Int?) -> Unit,
    onDismissGoToSheet: () -> Unit,
    onShowGoToSheetFallback: (Rect?, Boolean) -> Unit,
    canRateSong: (Song) -> Boolean = { false },
    onOpenRatingPopover: ((Song) -> Unit)? = null,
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
            onNavigatingGoToCollapseChanged(true)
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
                onPlayNext = queueActions.onPlayNextSong,
                onPlayLater = queueActions.onPlayLaterSong,
                onToggleStar = queueActions.onToggleFavoriteSong,
                onDownload = { target ->
                    val outcome = resolveSongDownloadActionOutcome(
                        isLocalFolder = target.serverId.isLocalFolderId,
                        isDownloaded = target.id in downloadedSongIds,
                        canDownload = navigationActions.onDownloadSong != null,
                    )
                    if (outcome == SongDownloadActionOutcome.START_DOWNLOAD) {
                        navigationActions.onDownloadSong?.invoke(target)
                    }
                    outcome.showNotice(toastController)
                },
                onShare = { target ->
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
                showLyricsControls = isLyricsMode,
                lyricsControlsSubtitle = if (isLyricsMode) {
                    formatLyricsControlsSubtitle(lyricsState)
                } else {
                    null
                },
                onOpenLyricsControls = {
                    onLyricsControlsInteraction()
                    onOpenLyricsControlsSheet()
                },
                onRateSong = if (canRateSong(song)) onOpenRatingPopover else null,
                onShareLyrics = {
                    if (hasShareableLyrics) {
                        onLyricsControlsInteraction()
                        onOpenShareSheet(activeLyricsLineIndex.takeIf { it >= 0 })
                    } else {
                        toastController.showInfo(context.getString(R.string.player_lyrics_share_unavailable))
                    }
                },
            )
        }
    }

    val openGoToMenu: (Rect?, Boolean, String) -> Unit = { explicitBounds, fromCompactHeader, anchorId ->
        if (contextMenu?.currentRequest?.anchorId == anchorId) {
            onLyricsControlsInteraction()
            contextMenu.dismiss()
        } else if (showGoToSheet && goToOpenedFromCompactHeader == fromCompactHeader) {
            onLyricsControlsInteraction()
            onDismissGoToSheet()
        } else {
            val song = currentSong
            if (song != null && resolveGoToTargets(song).hasAnyTarget) {
                onLyricsControlsInteraction()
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
                    onShowGoToSheetFallback(activeAnchor, fromCompactHeader)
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
    currentSong: Song?,
    playbackState: PlaybackUiState,
    playbackSettings: PlaybackSettings,
    lyricsState: LyricsUiState,
    mediaInfo: PlayerMediaInfo,
    ambient: AmbientArtworkState,
    isExpanded: Boolean,
    sleepTimerState: SleepTimerState,
    sleepTimerSource: SleepTimerSource?,
    eqState: EqualizerState,
    nowPlayingBadgeMode: NowPlayingBadgeMode,
    nowPlayingMenuBackdrop: LiquidBackdrop,
    audioActions: NowPlayingAudioActions,
    navigationActions: NowPlayingNavigationActions,
    navigateAndCollapseGracefully: (ServerId, () -> Unit, () -> Unit) -> Unit,
    showGoToSheet: Boolean,
    goToOpenedFromCompactHeader: Boolean,
    controlsGoToAnchorRect: Rect?,
    compactGoToAnchorRect: Rect?,
    onDismissGoToSheet: () -> Unit,
    showQualityDialog: Boolean,
    qualityBadgeAnchorRect: Rect?,
    onDismissQualityDialog: () -> Unit,
    onQualityOverlayMountedChanged: (Boolean) -> Unit,
    showExtrasSheet: Boolean,
    extrasAnchorRect: Rect?,
    onOpenHifiDsp: () -> Unit,
    onDismissExtrasSheet: () -> Unit,
    onExtrasOverlayMountedChanged: (Boolean) -> Unit,
    showHifiDspSheet: Boolean,
    onDismissHifiDspSheet: () -> Unit,
    onHifiDspOverlayMountedChanged: (Boolean) -> Unit,
    showShareSheet: Boolean,
    shareSheetInitialLine: Int?,
    isShareOverlayMounted: Boolean,
    onDismissShareSheet: () -> Unit,
    onShareOverlayMountedChanged: (Boolean) -> Unit,
    showArtworkViewer: Boolean,
    onDismissArtworkViewer: () -> Unit,
    showRatingPopover: Boolean = false,
    ratingAnchorRect: Rect? = null,
    onSelectSongRating: (Song, Int) -> Unit = { _, _ -> },
    onDismissRatingPopover: () -> Unit = {},
    onRatingOverlayMountedChanged: (Boolean) -> Unit = {},
) {
    val contextMenu = LocalAmContextMenuState.current
    var retainedSharePayload by remember { mutableStateOf<ShareSheetOverlayPayload?>(null) }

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
                    val fallbackSummary = buildFallbackPodcastSummary(currentSong, srv, podcastId)
                    navigateAndCollapseGracefully(
                        srv,
                        { navigationActions.onPrepareGoToPodcast?.invoke(srv, podcastId, fallbackSummary) },
                        { goToPodcast(srv, podcastId, fallbackSummary) },
                    )
                }
            },
            onDismiss = onDismissGoToSheet,
            backdrop = nowPlayingMenuBackdrop,
            ambientPalette = ambient.palette,
            anchorId = anchorId,
            modifier = Modifier.fillMaxSize(),
        )
    }

    NowPlayingMediaInfoDialog(
        mediaInfo = mediaInfo,
        playbackState = playbackState,
        onDismiss = onDismissQualityDialog,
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
        onMountedChanged = onQualityOverlayMountedChanged,
    )

    NowPlayingRatingPopover(
        song = currentSong,
        visible = isExpanded && showRatingPopover && currentSong != null,
        anchorBoundsInRoot = ratingAnchorRect,
        backdrop = nowPlayingMenuBackdrop,
        interceptBack = isExpanded && contextMenu?.isVisible != true,
        onSelectRating = onSelectSongRating,
        onDismiss = onDismissRatingPopover,
        onMountedChanged = onRatingOverlayMountedChanged,
    )

    PlayerExtrasSheet(
        sleepTimerState = sleepTimerState,
        sleepTimerSource = sleepTimerSource,
        playbackSpeed = playbackState.playbackSpeed,
        lockPitch = playbackState.lockPitch,
        eqState = eqState,
        isPodcastEpisode = currentSong?.isPodcastEpisode == true,
        isPodcastOnlySpeedEnabled = playbackState.isPodcastOnlySpeedEnabled,
        onSetPodcastOnlyPlaybackSpeedEnabled = audioActions.onSetPodcastOnlyPlaybackSpeedEnabled,
        crossfadeDurationSec = playbackSettings.crossfadeDurationSec,
        crossfadeMode = playbackSettings.effectiveCrossfadeMode,
        directBypass = playbackSettings.directBypass,
        onOpenHifiDsp = onOpenHifiDsp,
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
        onDismiss = onDismissExtrasSheet,
        visible = isExpanded && showExtrasSheet,
        anchorBoundsInRoot = extrasAnchorRect,
        backdrop = nowPlayingMenuBackdrop,
        interceptBack = isExpanded && contextMenu?.isVisible != true,
        onMountedChanged = onExtrasOverlayMountedChanged,
    )

    HifiDspSheet(
        dspSettings = playbackSettings.dspSettings,
        directBypass = playbackSettings.directBypass,
        perDeviceProfilesEnabled = playbackSettings.perDeviceProfilesEnabled,
        perDeviceProfiles = playbackSettings.perDeviceProfiles,
        activeDeviceCategory = playbackState.activeDeviceCategory,
        onUpdateDspSettings = audioActions.onUpdateDspSettings,
        onSetPerDeviceProfilesEnabled = audioActions.onSetPerDeviceProfilesEnabled,
        onUpdatePerDeviceProfile = audioActions.onUpdatePerDeviceProfile,
        onDismiss = onDismissHifiDspSheet,
        visible = isExpanded && showHifiDspSheet,
        anchorBoundsInRoot = extrasAnchorRect,
        backdrop = nowPlayingMenuBackdrop,
        interceptBack = isExpanded && contextMenu?.isVisible != true,
        onMountedChanged = onHifiDspOverlayMountedChanged,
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
        onDismiss = onDismissShareSheet,
        interceptBack = isExpanded && contextMenu?.isVisible != true,
        onMountedChanged = onShareOverlayMountedChanged,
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
                onDismiss = onDismissShareSheet,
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
            onDismiss = onDismissArtworkViewer,
        )
    }
}
