package com.amplayer.navidrome.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.AppShellAutomationHost
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHost
import com.amplayer.navidrome.core.contextmenu.rememberAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.components.amBottomChromeHeight
import com.amplayer.navidrome.core.designsystem.components.resolveEffectiveDockNavigationBarBottom
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.LocalPreviewChromeOccluders
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.PreviewChromeOccluderRegistry
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiToastHost
import com.amplayer.navidrome.core.designsystem.mochi.WeiloThemeRevealHost
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.rememberWeiloThemeRevealState
import com.amplayer.navidrome.core.designsystem.mochi.rememberWeiloToastController
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.effect.hdr.MochiEdgeGlow
import ui.feice.mochi.effect.hdr.MochiHdrPalette
import ui.feice.mochi.effect.overscroll.MochiOverscrollSpec
import ui.feice.mochi.effect.overscroll.ProvideMochiOverscroll
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.amplayer.navidrome.core.liquidglass.tuning.resolveLiquidGlassTuning
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.data.rememberCustomFontFamily
import com.amplayer.navidrome.debug.DebugPerfHudOverlay
import com.amplayer.navidrome.ui.common.CustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.LocalTrackSwipeConfig
import com.amplayer.navidrome.ui.common.LocalWritablePlaylistIdsObserver
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.common.TrackSwipeConfig
import com.amplayer.navidrome.ui.common.toStringRes
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.lyrics.LyricsViewModel
import com.amplayer.navidrome.ui.navigation.AlbumDockBackdropCoordinator
import com.amplayer.navidrome.ui.navigation.AlbumDockBackdropSnapshot
import com.amplayer.navidrome.ui.library.OfflinePlaybackErrorNoticeHost
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.DockBackdropTransitionSink
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.MochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.rememberAlbumZoomController
import com.amplayer.navidrome.ui.navigation.rememberAppShellNavigationState
import com.amplayer.navidrome.ui.navigation.rememberBrowseNavigator
import com.amplayer.navidrome.ui.navigation.rememberPlayerMorphAnchorState
import com.amplayer.navidrome.ui.navigation.resolveEffectiveDarkNavigationBar
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.playlists.PlaylistEditorHost
import com.amplayer.navidrome.ui.playlists.PlaylistEditorViewModel
import com.amplayer.navidrome.ui.player.CloudQueueSyncBanner
import com.amplayer.navidrome.ui.player.CloudQueueSyncViewModel
import com.amplayer.navidrome.ui.player.currentAudioTelemetry
import ui.feice.mochi.navigation.LocalMochiPredictiveBack
import com.amplayer.navidrome.ui.plugin.PendingPluginDeepLink
import com.amplayer.navidrome.ui.plugin.PluginActiveAuthSheetHost
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginDeepLinkImportHost
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.plugin.toPreferredAuthTab
import com.amplayer.navidrome.ui.update.AppShellUpdateHost
import kotlinx.collections.immutable.ImmutableList

/**
 * Root rollback switch for global iOS 26 Cresto [ProvideMochiOverscroll] physics.
 */
private const val ENABLE_MOCHI_OVERSCROLL: Boolean = true

private val RootMochiOverscrollSpec = MochiOverscrollSpec(
    rubberBand = 0.65f,
    stiffness = 150f,
    dampingRatio = 1f,
)

/**
 * Thin top-level WeiloX application shell.
 *
 * Subscribes only to ultra-low-frequency root theme/session/chrome-presence signals while pushing
 * all Tab, Route Detail, Bottom Dock, Modal, Player, and Dialog subscriptions down into dedicated
 * child container hosts ([AppShellBrowseHost], [AppShellBottomDockHost],
 * [AppShellModalOverlayHost], [AppShellPlayerOverlayHost], [AppShellGlobalDialogsHost]).
 */
@Composable
fun AppleMusicAppShell(
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    playlistEditorViewModel: PlaylistEditorViewModel,
    lyricsViewModel: LyricsViewModel,
    downloadsViewModel: DownloadsViewModel,
    onDarkModeResolved: (Boolean) -> Unit,
    onSystemBarStylesResolved: ((darkStatusBar: Boolean, darkNavigationBar: Boolean) -> Unit)? = null,
    initialShortcutAction: String? = null,
    pendingPluginDeepLink: PendingPluginDeepLink? = null,
    onConsumePluginDeepLink: (Long) -> Unit = {},
    isWideLayout: Boolean = false,
) {
    val themeMode by uiSettingsViewModel.themeMode.collectAsStateWithLifecycle()
    val glassTier by uiSettingsViewModel.glassTier.collectAsStateWithLifecycle()
    val glassBlurStrength by uiSettingsViewModel.glassBlurStrength.collectAsStateWithLifecycle()
    val customFontPath by uiSettingsViewModel.customFontPath.collectAsStateWithLifecycle()
    val activeServerId by serverSessionViewModel.activeServerId.collectAsStateWithLifecycle()
    val hasCurrentSong by libraryBrowseViewModel.hasCurrentSong.collectAsStateWithLifecycle()
    val cloudQueueSyncViewModel: CloudQueueSyncViewModel = viewModel()

    val navState = rememberAppShellNavigationState()
    val playerSheetState = rememberPlayerSheetState()
    val albumZoomController = rememberAlbumZoomController()
    val morphAnchors = rememberPlayerMorphAnchorState()
    val dockBackdropScrollSignal = remember { AmDockBackdropScrollSignal() }
    val dockBackdropDarkness = remember { mutableStateOf<(() -> Float)?>(null) }
    val onDockBackdropProviderChanged: (() -> Float) -> Unit = remember {
        { dockBackdropDarkness.value = it }
    }
    val dockBackdropDarknessProvider: () -> Float? = remember {
        { dockBackdropDarkness.value?.invoke() }
    }
    val isBrowseBackdropAllowed: () -> Boolean = remember(playerSheetState, navState) {
        { !playerSheetState.isSettledExpanded && !navState.isModalOpen }
    }
    val albumBackdropPolarityRegistry = remember { AlbumBackdropPolarityRegistry() }
    val previewChromeOccluders = remember { PreviewChromeOccluderRegistry() }

    val isSignedIn = activeServerId != null
    val systemDark = isSystemInDarkTheme()
    val isDark = when (themeMode) {
        AmThemeMode.SYSTEM -> systemDark
        AmThemeMode.LIGHT -> false
        AmThemeMode.DARK, AmThemeMode.OLED_BLACK -> true
    }
    val themeRevealState = rememberWeiloThemeRevealState()
    val resolvedGlassTuning = remember(glassTier, glassBlurStrength) {
        resolveLiquidGlassTuning(tier = glassTier, blurStrength = glassBlurStrength)
    }

    AppShellLifecycleAndEffectsHost(
        activeServerId = activeServerId,
        initialShortcutAction = initialShortcutAction,
        serverSessionViewModel = serverSessionViewModel,
        libraryBrowseViewModel = libraryBrowseViewModel,
        navState = navState,
        playerSheetState = playerSheetState,
        albumZoomController = albumZoomController,
    )

    AppShellCloudQueueSyncEffect(
        activeServerId = activeServerId,
        uiSettingsViewModel = uiSettingsViewModel,
        cloudQueueSyncViewModel = cloudQueueSyncViewModel,
    )

    AdaptiveAppShellSystemBarEffect(
        isDark = isDark,
        isSignedIn = isSignedIn,
        isThemeRevealing = themeRevealState.isRevealing,
        navState = navState,
        playerSheetState = playerSheetState,
        albumZoomController = albumZoomController,
        albumBackdropPolarityRegistry = albumBackdropPolarityRegistry,
        dockBackdropDarknessProvider = dockBackdropDarknessProvider,
        onDarkModeResolved = onDarkModeResolved,
        onSystemBarStylesResolved = onSystemBarStylesResolved,
    )

    AppShellDockBackdropSignalEffect(
        isSignedIn = isSignedIn,
        activeServerId = activeServerId,
        navState = navState,
        albumZoomController = albumZoomController,
        albumBackdropPolarityRegistry = albumBackdropPolarityRegistry,
        signal = dockBackdropScrollSignal,
    )

    val customFontFamily = rememberCustomFontFamily(filePath = customFontPath)

    WeiloThemeRevealHost(
        state = themeRevealState,
        modifier = Modifier.fillMaxSize(),
    ) {
        val themedShellContent: @Composable () -> Unit = {
            CompositionLocalProvider(
                LocalLiquidGlassTier provides glassTier,
                LocalLiquidGlassTuning provides resolvedGlassTuning,
            ) {
            AppleMusicTheme(
                themeMode = themeMode,
                customFontFamily = customFontFamily,
            ) {
        val shellContext = LocalContext.current
        val amColors = AmTheme.colors
        val toastController = rememberWeiloToastController()
        val celebrationEdgeGlowController = remember { CelebrationEdgeGlowController() }
        val mochiCardExpandRegistry = remember { MochiCardExpandRegistry() }
        DisposableEffect(shellContext) {
            AppContextMenuLocaleBridge.currentContext = shellContext
            onDispose {
                if (AppContextMenuLocaleBridge.currentContext === shellContext) {
                    AppContextMenuLocaleBridge.currentContext = null
                }
            }
        }
        DisposableEffect(toastController) {
            AppToastBridge.current = toastController
            onDispose {
                if (AppToastBridge.current === toastController) {
                    AppToastBridge.current = null
                }
            }
        }
        DisposableEffect(shellContext, toastController, libraryBrowseViewModel) {
            val shareHandler = object : AppShareHandler {
                override fun shareSong(
                    context: android.content.Context,
                    song: Song,
                    toastController: WeiloToastController?,
                ) = libraryBrowseViewModel.shareSong(context, song, toastController)

                override fun shareAlbum(
                    context: android.content.Context,
                    album: Album,
                    toastController: WeiloToastController?,
                ) = libraryBrowseViewModel.shareAlbum(context, album, toastController)

                override fun sharePlaylist(
                    context: android.content.Context,
                    playlist: Playlist,
                    toastController: WeiloToastController?,
                ) = libraryBrowseViewModel.sharePlaylist(context, playlist, toastController)
            }
            AppShareBridge.handler = shareHandler
            onDispose {
                if (AppShareBridge.handler === shareHandler) {
                    AppShareBridge.handler = null
                }
            }
        }

        val contextMenuState = rememberAmContextMenuState()
        val liquidBackdrop = rememberLiquidBackdrop()
        val globalOverlayBackdrop = rememberLiquidBackdrop()
        val globalOverlayTracker = rememberModalBackdropDemandTracker()
        var isSettledModalOccludingBrowse by remember { mutableStateOf(false) }
        var playerPluginAuthVisible by remember { mutableStateOf(false) }
        var playerPluginAuthTargetServerId by remember { mutableStateOf<ServerId?>(null) }
        var playerPluginAuthInitialTab by remember { mutableStateOf<PluginAuthTab?>(null) }

        val rawNavBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val effectiveNavBarBottom = resolveEffectiveDockNavigationBarBottom(rawNavBarBottom)
        val bottomChromeClearance = amBottomChromeHeight(
            showMiniPlayer = isSignedIn && hasCurrentSong,
            navigationBarBottom = effectiveNavBarBottom,
            tabBarHeight = AmTheme.spacing.tabBarHeight,
            miniPlayerHeight = AmTheme.spacing.miniPlayerHeight,
            gap = AmTheme.spacing.bottomChromeGap,
            bottomMargin = 4.dp,
        )

        val customArtworkController = remember(uiSettingsViewModel) {
            object : CustomArtworkController {
                override fun importPlaylistCover(serverId: ServerId, playlistId: String, uri: Uri) =
                    uiSettingsViewModel.importPlaylistCover(serverId, playlistId, uri)

                override fun resetPlaylistCover(serverId: ServerId, playlistId: String) =
                    uiSettingsViewModel.resetPlaylistCover(serverId, playlistId)

                override fun importArtistImage(serverId: ServerId, artistId: String, uri: Uri) =
                    uiSettingsViewModel.importArtistImage(serverId, artistId, uri)

                override fun resetArtistImage(serverId: ServerId, artistId: String) =
                    uiSettingsViewModel.resetArtistImage(serverId, artistId)
            }
        }
        val writablePlaylistIdsObserver = remember(playlistEditorViewModel) {
            playlistEditorViewModel::writablePlaylistIds
        }
        val shellNavigator = rememberBrowseNavigator(
            libraryBrowseViewModel = libraryBrowseViewModel,
            navState = navState,
            albumZoomController = albumZoomController,
        )
        val songActions = remember(libraryBrowseViewModel, downloadsViewModel, shellNavigator, shellContext, toastController) {
            object : SongActions {
                override fun playNext(song: Song) = libraryBrowseViewModel.playNext(song)
                override fun playLater(song: Song) = libraryBrowseViewModel.playLater(song)
                override fun playSingleSongOnly(song: Song) = libraryBrowseViewModel.playSingleSongOnly(song)
                override fun toggleStar(song: Song) = libraryBrowseViewModel.toggleFavorite(song)
                override fun toggleStarAlbum(album: Album) = libraryBrowseViewModel.toggleFavoriteAlbum(album)
                override fun toggleStarArtist(artist: Artist) = libraryBrowseViewModel.toggleFavoriteArtist(artist)
                override fun showMediaInfo(song: Song) = libraryBrowseViewModel.showMediaInfo(song)
                override fun goToAlbum(serverId: ServerId, albumId: String) =
                    shellNavigator.openAlbumById(serverId, albumId)
                override fun goToPodcast(serverId: ServerId, podcastId: String, fallbackPodcast: Podcast?) =
                    shellNavigator.openPodcastById(serverId, podcastId, fallbackPodcast)
                override fun goToArtists(serverId: ServerId, artists: ImmutableList<ArtistRef>) =
                    shellNavigator.openArtists(serverId, artists)
                override fun downloadSong(song: Song) = downloadsViewModel.downloadSong(song)
                override fun shareSong(song: Song) =
                    libraryBrowseViewModel.shareSong(shellContext, song, toastController)
                override fun shareAlbum(album: Album) =
                    libraryBrowseViewModel.shareAlbum(shellContext, album, toastController)
                override fun sharePlaylist(playlist: Playlist) =
                    libraryBrowseViewModel.sharePlaylist(shellContext, playlist, toastController)
                override fun rateSong(song: Song, rating: Int) =
                    libraryBrowseViewModel.setSongRating(song, rating)
                override fun canRateSong(song: Song): Boolean =
                    libraryBrowseViewModel.canRateSong(song)
                override fun requestRateSong(song: Song) =
                    libraryBrowseViewModel.requestRateSong(song)
            }
        }

        val swipeRightAction by uiSettingsViewModel.swipeRightAction.collectAsStateWithLifecycle()
        val swipeLeftAction by uiSettingsViewModel.swipeLeftAction.collectAsStateWithLifecycle()
        val predictiveBackEnabled by uiSettingsViewModel.predictiveBackEnabled.collectAsStateWithLifecycle()
        val trackSwipeConfig = remember(swipeRightAction, swipeLeftAction) {
            TrackSwipeConfig(rightAction = swipeRightAction, leftAction = swipeLeftAction)
        }

        CompositionLocalProvider(
            LocalMochiPredictiveBack provides predictiveBackEnabled,
            LocalCustomAvatarPath provides uiSettingsViewModel.customAvatarPath.collectAsStateWithLifecycle().value,
            LocalCustomArtworkState provides uiSettingsViewModel.customArtworkState.collectAsStateWithLifecycle().value,
            LocalCustomArtworkController provides customArtworkController,
            LocalWritablePlaylistIdsObserver provides writablePlaylistIdsObserver,
            LocalWeiloToastController provides toastController,
            LocalCelebrationEdgeGlow provides celebrationEdgeGlowController,
            LocalPlaylistActions provides playlistEditorViewModel.editor,
            LocalSongActions provides songActions,
            LocalTrackSwipeConfig provides trackSwipeConfig,
            LocalAmBottomChromePadding provides bottomChromeClearance,
            LocalAmBrowseBackdropAllowed provides isBrowseBackdropAllowed,
            LocalAmDockBackdropScrollSignal provides dockBackdropScrollSignal,
            LocalLiquidBackdrop provides liquidBackdrop,
            LocalAlbumZoomController provides albumZoomController,
            LocalMochiCardExpandRegistry provides mochiCardExpandRegistry,
            LocalAlbumBackdropPolarityRegistry provides albumBackdropPolarityRegistry,
            LocalPreviewChromeOccluders provides previewChromeOccluders,
        ) {
            AppShellAutomationHost(
                navState, playerSheetState, contextMenuState, shellNavigator, libraryBrowseViewModel, serverSessionViewModel,
                uiSettingsViewModel, downloadsViewModel, isWideLayout, { !navState.isModalOpen || isSettledModalOccludingBrowse },
            ) {
            ProvideWeiloMochiBackdrop(liquidBackdrop) {
            AmContextMenuHost(state = contextMenuState) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(amColors.bgCanvas),
                ) {
                    // Encapsulate Layer 0 + Layer 1 + Layer 1.5 + Layer 2 as a shared source solely
                    // when a global overlay dialog/sheet mounts, so it always samples the topmost
                    // visible layer instead of a stale or occluded Browse backdrop.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .liquidGlassSource(
                                backdrop = globalOverlayBackdrop,
                                enabled = globalOverlayTracker.isActive,
                            )
                            .background(amColors.bgCanvas),
                    ) {
                        val miniPlayerLongPressCallbacks = rememberMiniPlayerLongPressMenuCallbacks(
                            activeServerId = activeServerId,
                            libraryBrowseViewModel = libraryBrowseViewModel,
                            uiSettingsViewModel = uiSettingsViewModel,
                            downloadsViewModel = downloadsViewModel,
                            navState = navState,
                            playerSheetState = playerSheetState,
                            albumZoomController = albumZoomController,
                            morphAnchors = morphAnchors,
                            backdrop = liquidBackdrop,
                        )

                        // Base Stage (Main Content Tree + Bottom Dock) stays mounted without scaling
                        // so LiquidBackdrop sources are never re-recorded per frame during modals.
                        Box(modifier = Modifier.fillMaxSize()) {
                            AppShellBrowseHost(
                                activeServerId = activeServerId,
                                serverSessionViewModel = serverSessionViewModel,
                                libraryBrowseViewModel = libraryBrowseViewModel,
                                uiSettingsViewModel = uiSettingsViewModel,
                                downloadsViewModel = downloadsViewModel,
                                navState = navState,
                                playerSheetState = playerSheetState,
                                albumZoomController = albumZoomController,
                                contextMenuState = contextMenuState,
                                liquidBackdrop = liquidBackdrop,
                                isOccludedByModal = isSettledModalOccludingBrowse,
                            )

                            if (isSignedIn) {
                                AppShellBottomDockHost(
                                    libraryBrowseViewModel = libraryBrowseViewModel,
                                    uiSettingsViewModel = uiSettingsViewModel,
                                    navState = navState,
                                    playerSheetState = playerSheetState,
                                    albumZoomController = albumZoomController,
                                    morphAnchors = morphAnchors,
                                    glassTier = glassTier,
                                    liquidBackdrop = liquidBackdrop,
                                    onBackdropDarknessProviderChanged = onDockBackdropProviderChanged,
                                    miniPlayerLongPressMenuCallbacks = miniPlayerLongPressCallbacks,
                                    isOccludedByModal = isSettledModalOccludingBrowse,
                                )

                                AppShellCloudQueueBannerHost(
                                    cloudQueueSyncViewModel = cloudQueueSyncViewModel,
                                    playerSheetState = playerSheetState,
                                    modifier = Modifier.align(Alignment.TopCenter),
                                )
                            }
                        }

                        // Layer 1.5: GPU-cheap modal overlay for Settings / Downloads / Servers / Licenses
                        AppShellModalOverlayHost(
                            isSignedIn = isSignedIn,
                            serverSessionViewModel = serverSessionViewModel,
                            libraryBrowseViewModel = libraryBrowseViewModel,
                            uiSettingsViewModel = uiSettingsViewModel,
                            lyricsViewModel = lyricsViewModel,
                            downloadsViewModel = downloadsViewModel,
                            navState = navState,
                            onSettledModalOcclusionChanged = { isSettledModalOccludingBrowse = it },
                        )

                        // Layer 2: Persistent Full-Screen Fluid Now Playing Sheet Overlay
                        AppShellCloudQueuePlayerOverlayHost(
                            activeServerId = activeServerId,
                            libraryBrowseViewModel = libraryBrowseViewModel,
                            uiSettingsViewModel = uiSettingsViewModel,
                            cloudQueueSyncViewModel = cloudQueueSyncViewModel,
                            lyricsViewModel = lyricsViewModel,
                            downloadsViewModel = downloadsViewModel,
                            navState = navState,
                            playerSheetState = playerSheetState,
                            albumZoomController = albumZoomController,
                            morphAnchors = morphAnchors,
                            isWideLayout = isWideLayout,
                            backdropDarknessProvider = dockBackdropDarknessProvider,
                            miniPlayerLongPressMenuCallbacks = miniPlayerLongPressCallbacks,
                            isOccludedByModal = isSettledModalOccludingBrowse,
                            onRemediatePluginPlaybackError = { pluginServerId, errorCode ->
                                playerPluginAuthTargetServerId = pluginServerId
                                playerPluginAuthInitialTab = errorCode.toPreferredAuthTab()
                                playerPluginAuthVisible = true
                            },
                        )
                    }

                    // Layer 3: Debug-only floating performance HUD (eliminated in Release)
                    DebugPerfHudOverlay()

                    CompositionLocalProvider(
                        LocalLiquidBackdrop provides globalOverlayBackdrop,
                        LocalModalBackdropDemandTracker provides globalOverlayTracker,
                    ) {
                        ProvideWeiloMochiBackdrop(globalOverlayBackdrop) {
                            PlaylistEditorHost(playlistEditorViewModel, activeServerId, libraryBrowseViewModel)
                            CustomArtworkFeedbackHost(uiSettingsViewModel)
                            AlbumPlaybackNoticeHost(libraryBrowseViewModel)
                            PluginMutationNoticeHost(libraryBrowseViewModel)
                            OfflinePlaybackErrorNoticeHost(libraryBrowseViewModel) { playerSheetState.isExpanded }
                            PluginDeepLinkImportHost(pendingDeepLink = pendingPluginDeepLink,
                                onConsumeDeepLink = onConsumePluginDeepLink)
                            playerPluginAuthTargetServerId?.let { targetPluginServerId ->
                                val playerPluginViewModel: PluginSourceViewModel = viewModel()
                                LaunchedEffect(navState.isModalOpen) { if (navState.isModalOpen && playerPluginAuthVisible) playerPluginAuthVisible = false }
                                PluginActiveAuthSheetHost(
                                    visible = playerPluginAuthVisible && !navState.isModalOpen,
                                    activeServerId = targetPluginServerId,
                                    pluginViewModel = playerPluginViewModel,
                                    initialTab = playerPluginAuthInitialTab,
                                    onDismissRequest = { playerPluginAuthVisible = false },
                                    onAuthChanged = {
                                        libraryBrowseViewModel.clearPlaybackError(); libraryBrowseViewModel.retryPlayback()
                                        if (targetPluginServerId == activeServerId) libraryBrowseViewModel.refreshActiveLibrary()
                                    },
                                    occludedTargetPrefix = "player",
                                )
                            }

                            // Global dialogs
                            AppShellGlobalDialogsHost(
                                activeServerId = activeServerId,
                                libraryBrowseViewModel = libraryBrowseViewModel,
                                navState = navState,
                                albumZoomController = albumZoomController,
                            )
                            AppShellUpdateHost()
                        }
                    }

                    // Registered LAST so Back dismisses any open Context Menu before Modals or
                    // Now Playing, and isolated so menu open/close never recomposes root shell.
                    AppShellContextMenuBackHandler(contextMenuState = contextMenuState)

                    // Non-interactive brief (~1.2s) album-accent celebration edge glow for discrete
                    // positive milestones (USB DAC Bit-Perfect handshake, manual Daily Refresh).
                    // Settles to 0 idle frames when inactive and intercepts 0 touch events.
                    AppShellCelebrationEdgeGlowHost(
                        controller = celebrationEdgeGlowController,
                        libraryBrowseViewModel = libraryBrowseViewModel,
                    )

                    // Topmost non-blocking iOS 26 Dynamic Island notice host (above browse, dock,
                    // modals, player sheet, and global dialogs).
                    WeiloMochiToastHost(controller = toastController)
                }
            }
            }
            }
        }
            }
            }
        }

        if (ENABLE_MOCHI_OVERSCROLL) {
            ProvideMochiOverscroll(
                spec = RootMochiOverscrollSpec,
                content = themedShellContent,
            )
        } else {
            themedShellContent()
        }
    }
}

/**
 * Isolated observer that coordinates zero-GPU-readback AlbumDetail enter/exit transition previews
 * and triggers settled behind-dock luminance samples on discrete tab, route, modal, or album-zoom
 * changes without recomposing [AppleMusicAppShell].
 * Deliberately excludes `isDockMinimized` so scroll-driven dock collapse/expand never triggers
 * GPU readbacks mid-scroll.
 */
@Composable
private fun AppShellDockBackdropSignalEffect(
    isSignedIn: Boolean,
    activeServerId: ServerId?,
    navState: com.amplayer.navidrome.ui.navigation.AppShellNavigationState,
    albumZoomController: AlbumZoomController,
    albumBackdropPolarityRegistry: AlbumBackdropPolarityRegistry,
    signal: AmDockBackdropScrollSignal,
) {
    val zoomInFlight = albumZoomController.isTransitioning
    // Keep the pending route sample until Layer 0 contains the settled destination.
    DisposableEffect(signal, albumZoomController, zoomInFlight) {
        signal.setSourceScrolling(albumZoomController, zoomInFlight)
        onDispose { signal.clearSource(albumZoomController) }
    }

    val coordinator = remember { AlbumDockBackdropCoordinator() }
    val sink = remember(signal) {
        object : DockBackdropTransitionSink {
            override fun snapshotParentBackdrop() = signal.snapshotParentBackdrop()
            override fun previewSolidBackdropColor(color: Color) = signal.previewSolidBackdropColor(color)
            override fun restoreParentBackdropPreview() = signal.restoreParentBackdropPreview()
            override fun clearParentBackdropSnapshot() = signal.clearParentBackdropSnapshot()
            override fun requestSettledSample() = signal.requestSettledSample()
        }
    }
    val isZoomControllingBackdrop = albumZoomController.isActive &&
        albumZoomController.phase != JellyZoomPhase.CLOSING &&
        !albumZoomController.isHandingOffToNavPush
    val isNavAlbumRoute = navState.currentRoute is BrowseRoute.AlbumDetail
    val isNavArtistRoute = navState.currentRoute is BrowseRoute.ArtistDetail
    val preferArtistBackdrop = !isZoomControllingBackdrop && isNavArtistRoute
    val snapshot = AlbumDockBackdropSnapshot(
        isSignedIn = isSignedIn,
        isModalOpen = navState.isModalOpen,
        selectedTab = navState.selectedTab,
        currentEntryId = navState.currentEntry.id,
        isNavAlbumRoute = isNavAlbumRoute,
        isForwardNav = navState.lastNavForward,
        isZoomActive = albumZoomController.isActive,
        zoomSessionId = albumZoomController.openSessionId,
        zoomPhase = albumZoomController.phase,
        isZoomHandingOffToNavPush = albumZoomController.isHandingOffToNavPush,
        extractedAlbumColor = albumBackdropPolarityRegistry.currentExtractedBackgroundColorFor(
            isArtist = preferArtistBackdrop,
        ),
        isNavArtistRoute = isNavArtistRoute,
        activeServerId = activeServerId,
        isSearchActive = navState.isSearchActive,
    )

    LaunchedEffect(snapshot, sink) {
        coordinator.onStateChanged(snapshot, sink)
    }
}

@Immutable
internal data class AlbumBackdropRegistryEntry(
    val token: Any,
    val isLight: Boolean,
    val backgroundColor: Color? = null,
    val hasExtractedBackdrop: Boolean = false,
    val isArtist: Boolean = false,
)

/**
 * Stack-safe registry tracking the currently visible [AlbumDetailScreen] and [ArtistDetailScreen]
 * solid backdrop polarity (`isLight`: `true` -> dark status bar icons, `false` -> light icons) and
 * extracted solid [Color] (non-null only once real artwork palette extraction completes, never
 * temporary fallback canvases).
 *
 * Keyed by per-screen tokens and route kind (`isArtist`) so overlapping parallax or zoom
 * transitions between Album Detail and Artist Detail never clobber or bleed into each other.
 */
@Stable
internal class AlbumBackdropPolarityRegistry {
    private val entries = mutableStateListOf<AlbumBackdropRegistryEntry>()

    val currentIsLight: Boolean?
        get() = entries.lastOrNull()?.isLight

    val currentExtractedBackgroundColor: Color?
        get() = entries.lastOrNull()?.takeIf { it.hasExtractedBackdrop }?.backgroundColor

    fun currentIsLightFor(isArtist: Boolean): Boolean? =
        entries.lastOrNull { it.isArtist == isArtist }?.isLight

    fun currentExtractedBackgroundColorFor(isArtist: Boolean): Color? =
        entries.lastOrNull { it.isArtist == isArtist }
            ?.takeIf { it.hasExtractedBackdrop }
            ?.backgroundColor

    fun update(
        token: Any,
        isLight: Boolean,
        backgroundColor: Color? = null,
        hasExtractedBackdrop: Boolean = false,
        isArtist: Boolean = false,
    ) {
        val next = AlbumBackdropRegistryEntry(
            token = token,
            isLight = isLight,
            backgroundColor = backgroundColor,
            hasExtractedBackdrop = hasExtractedBackdrop,
            isArtist = isArtist,
        )
        val existingIdx = entries.indexOfFirst { it.token === token }
        if (existingIdx >= 0) {
            if (entries[existingIdx] != next) {
                entries[existingIdx] = next
            }
        } else {
            entries.add(next)
        }
    }

    fun clear(token: Any) {
        val existingIdx = entries.indexOfFirst { it.token === token }
        if (existingIdx >= 0) {
            entries.removeAt(existingIdx)
        }
    }
}

internal val LocalAlbumBackdropPolarityRegistry:
    ProvidableCompositionLocal<AlbumBackdropPolarityRegistry?> =
    staticCompositionLocalOf { null }

/**
 * Isolated system-bar contrast controller that adapts:
 * - Top status bar icons: light on Now Playing expanded, artwork-driven on active Album Detail
 *   and Artist Detail (always light on Artist Detail's dark-clamped extracted backdrop), and
 *   global app theme (`isDark`) elsewhere.
 * - Bottom navigation bar (gesture pill): light on Now Playing expanded, global app theme on
 *   onboarding/modals, and synchronized to the bottom dock's animated darkness midpoint (`>= 0.5f`)
 *   elsewhere so it transitions in harmony with the dock rather than snapping at `t = 0ms`.
 */
@Composable
private fun AdaptiveAppShellSystemBarEffect(
    isDark: Boolean,
    isSignedIn: Boolean,
    isThemeRevealing: Boolean,
    navState: com.amplayer.navidrome.ui.navigation.AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController?,
    albumBackdropPolarityRegistry: AlbumBackdropPolarityRegistry,
    dockBackdropDarknessProvider: () -> Float?,
    onDarkModeResolved: (Boolean) -> Unit,
    onSystemBarStylesResolved: ((darkStatusBar: Boolean, darkNavigationBar: Boolean) -> Unit)? = null,
) {
    val isPlayerExpanded = playerSheetState.isExpanded
    val isZoomControllingStatusBar = albumZoomController?.isActive == true &&
        albumZoomController.phase != JellyZoomPhase.CLOSING &&
        !albumZoomController.isHandingOffToNavPush
    val isNavAlbumRoute = navState.currentRoute is BrowseRoute.AlbumDetail
    val isNavArtistRoute = navState.currentRoute is BrowseRoute.ArtistDetail
    val isImmersiveBackdropActive = isSignedIn && !navState.isModalOpen &&
        (isZoomControllingStatusBar || isNavAlbumRoute || isNavArtistRoute)
    val preferArtistBackdrop = !isZoomControllingStatusBar && isNavArtistRoute
    val backdropIsLight = albumBackdropPolarityRegistry.currentIsLightFor(isArtist = preferArtistBackdrop)

    val effectiveDarkStatusBar = when {
        isPlayerExpanded -> true
        isImmersiveBackdropActive && preferArtistBackdrop -> !(backdropIsLight ?: false)
        isImmersiveBackdropActive && backdropIsLight != null -> !backdropIsLight
        else -> isDark
    }

    var isDockBackdropDark by remember(isDark) { mutableStateOf(isDark) }
    val currentDarknessProvider by rememberUpdatedState(dockBackdropDarknessProvider)
    LaunchedEffect(isDark) {
        snapshotFlow {
            val darkness = currentDarknessProvider()
            if (darkness != null && darkness.isFinite()) darkness >= 0.5f else isDark
        }
            .distinctUntilChanged()
            .collect { dark ->
                isDockBackdropDark = dark
            }
    }

    val effectiveDarkNavBar = resolveEffectiveDarkNavigationBar(
        isDarkTheme = isDark,
        isSignedIn = isSignedIn,
        isModalOpen = navState.isModalOpen,
        isPlayerExpanded = isPlayerExpanded,
        isDockBackdropDark = isDockBackdropDark,
    )

    val currentOnDarkModeResolved by rememberUpdatedState(onDarkModeResolved)
    val currentOnSystemBarStylesResolved by rememberUpdatedState(onSystemBarStylesResolved)
    val applySystemBarStyles = {
        val splitCallback = currentOnSystemBarStylesResolved
        if (splitCallback != null) {
            splitCallback(effectiveDarkStatusBar, effectiveDarkNavBar)
        } else {
            currentOnDarkModeResolved(effectiveDarkStatusBar)
        }
    }
    // During an active theme reveal, commit polarity on frame 2 after the window capture has
    // landed so status/nav bar icons never flash ahead of the circular reveal hole.
    if (isThemeRevealing) {
        LaunchedEffect(effectiveDarkStatusBar, effectiveDarkNavBar, isThemeRevealing) {
            withFrameNanos { }
            applySystemBarStyles()
        }
    } else {
        DisposableEffect(effectiveDarkStatusBar, effectiveDarkNavBar) {
            applySystemBarStyles()
            onDispose {}
        }
    }
}

/**
 * Main-thread bridge allowing non-composable action helpers (such as context menu callbacks) to
 * post notices to the active root [WeiloToastController] when no explicit controller is threaded.
 */
internal object AppToastBridge {
    var current: WeiloToastController? = null
}

@Composable
private fun CustomArtworkFeedbackHost(uiSettingsViewModel: UiSettingsViewModel) {
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    LaunchedEffect(uiSettingsViewModel, context, toastController) {
        uiSettingsViewModel.customArtworkEvents.collect { event ->
            val message = context.getString(event.message.toStringRes())
            if (event.isError) {
                toastController.showError(message)
            } else {
                toastController.showSuccess(message)
            }
        }
    }
}

@Composable
private fun AlbumPlaybackNoticeHost(libraryBrowseViewModel: LibraryBrowseViewModel) {
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    LaunchedEffect(libraryBrowseViewModel, context, toastController) {
        libraryBrowseViewModel.albumPlaybackNotices.collect { notice ->
            when (notice) {
                is AlbumPlaybackNotice.PartialCacheFallback -> {
                    val message = context.getString(
                        R.string.album_quick_play_partial_cache_notice,
                        notice.cachedCount,
                        notice.expectedCount,
                    )
                    toastController.showInfo(message)
                }
                AlbumPlaybackNotice.LoadFailed -> {
                    toastController.showError(
                        context.getString(R.string.album_quick_play_load_failed),
                    )
                }
            }
        }
    }
}

@Composable
private fun PluginMutationNoticeHost(libraryBrowseViewModel: LibraryBrowseViewModel) {
    val toastController = LocalWeiloToastController.current
    LaunchedEffect(libraryBrowseViewModel, toastController) {
        libraryBrowseViewModel.pluginMutationNotices.collect { notice ->
            if (notice.isError) {
                toastController.showError(notice.message)
            } else {
                toastController.showInfo(notice.message)
            }
        }
    }
}

internal const val CELEBRATION_EDGE_GLOW_DURATION_MS: Long = 1_200L

@Stable
internal class CelebrationEdgeGlowController {
    var pulseEpoch by mutableIntStateOf(0)
        private set

    fun trigger() {
        pulseEpoch += 1
    }
}

internal val LocalCelebrationEdgeGlow:
    ProvidableCompositionLocal<CelebrationEdgeGlowController?> =
    staticCompositionLocalOf { null }

/**
 * Tri-state USB DAC Bit-Perfect / exclusive handshake signal:
 * - `true`: active Bit-Perfect negotiation or exclusive AAudio MMAP USB DAC output.
 * - `false`: confirmed inactive (non-exclusive telemetry, no active track, or non-USB route).
 * - `null`: transient window while `USB_DAC` remains routed with a song loaded and fresh telemetry
 *   has not yet arrived (e.g. track skip / buffering); callers preserve prior active state.
 */
internal fun resolveUsbDacExclusiveHandshakeSignal(state: PlaybackUiState): Boolean? {
    val telemetry = state.currentAudioTelemetry()
    if (telemetry != null) {
        if (telemetry.mixerStatus == MixerNegotiationStatus.BIT_PERFECT_ACTIVE ||
            (telemetry.backendKind == OutputBackendKind.USB_EXCLUSIVE && telemetry.usbBitPerfect != false)
        ) return true
        return telemetry.backendKind == OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE &&
            state.activeDeviceCategory == AudioDeviceCategory.USB_DAC
    }
    return if (state.activeDeviceCategory != AudioDeviceCategory.USB_DAC || state.currentSong == null) {
        false
    } else {
        null
    }
}

internal class UsbDacHandshakeTransitionTracker {
    private var initialized = false
    private var wasActive = false

    fun onSignal(signal: Boolean?): Boolean {
        if (signal == null) return false
        if (!initialized) {
            initialized = true
            wasActive = signal
            return false
        }
        val shouldPulse = !wasActive && signal
        wasActive = signal
        return shouldPulse
    }

    fun onState(state: PlaybackUiState): Boolean =
        onSignal(resolveUsbDacExclusiveHandshakeSignal(state))
}

/**
 * Builds a restrained multi-stop [MochiHdrPalette] anchored on [accentColor] (plus optional
 * secondary album tone) so brief edge-glow pulses feel cohesive with the active artwork/theme.
 */
internal fun buildCelebrationEdgeGlowPalette(
    accentColor: Color,
    secondaryAccent: Color? = null,
): MochiHdrPalette {
    val brightHighlight = lerp(accentColor, Color.White, 0.36f)
    val deepCompanion = secondaryAccent ?: lerp(accentColor, Color(0xFF7B61FF), 0.28f)
    val warmCompanion = lerp(accentColor, brightHighlight, 0.55f)
    return MochiHdrPalette(
        listOf(
            accentColor,
            brightHighlight,
            deepCompanion,
            warmCompanion,
        ),
    )
}

@Composable
private fun AppShellCelebrationEdgeGlowHost(
    controller: CelebrationEdgeGlowController,
    libraryBrowseViewModel: LibraryBrowseViewModel,
) {
    val amColors = AmTheme.colors
    val reduceMotion = mochiReduceMotion()
    var pulseActive by remember { mutableStateOf(false) }
    var activePalette by remember {
        mutableStateOf(buildCelebrationEdgeGlowPalette(amColors.brandPrimary))
    }

    // Only pulse on an observed inactive -> active transition after initial subscription; never
    // fire spuriously on cold app launch or across transient null telemetry during track skips.
    LaunchedEffect(libraryBrowseViewModel, controller) {
        val tracker = UsbDacHandshakeTransitionTracker()
        libraryBrowseViewModel.playbackState
            .map(::resolveUsbDacExclusiveHandshakeSignal)
            .distinctUntilChanged()
            .collect { signal ->
                if (tracker.onSignal(signal)) {
                    controller.trigger()
                }
            }
    }

    val epoch = controller.pulseEpoch
    LaunchedEffect(epoch, reduceMotion) {
        if (epoch <= 0 || reduceMotion) {
            pulseActive = false
            return@LaunchedEffect
        }
        val currentSong = libraryBrowseViewModel.playbackState.value.currentSong
        val cachedPalette = currentSong?.coverArtId?.takeIf { it.isNotBlank() }?.let { coverId ->
            peekCachedArtworkPalette(
                serverId = currentSong.serverId,
                coverArtId = coverId,
                isOledMode = amColors.isOled,
                isDarkTheme = amColors.isDark,
            )
        }
        val primaryAccent = cachedPalette
            ?.takeUnless { it.isAchromatic }
            ?.detailAccentColor(isDark = amColors.isDark)
            ?: amColors.brandPrimary
        val secondaryAccent = cachedPalette
            ?.takeUnless { it.isAchromatic }
            ?.fluidAnchors
            ?.getOrNull(1)
            ?.let { lerp(it, Color.White, 0.25f) }
        activePalette = buildCelebrationEdgeGlowPalette(
            accentColor = primaryAccent,
            secondaryAccent = secondaryAccent,
        )
        pulseActive = true
        try {
            delay(CELEBRATION_EDGE_GLOW_DURATION_MS)
        } finally {
            pulseActive = false
        }
    }

    MochiEdgeGlow(
        active = pulseActive,
        modifier = Modifier.fillMaxSize(),
        palette = activePalette,
        width = 18.dp,
        line = 2.5.dp,
        speed = 1.0f,
        intensity = 0.72f,
    )
}

/**
 * Isolated observer bridging Personalization cloud-queue sync preferences and Android lifecycle
 * foreground/background transitions into [CloudQueueSyncViewModel] without recomposing the root shell.
 */
@Composable
private fun AppShellCloudQueueSyncEffect(
    activeServerId: ServerId?,
    uiSettingsViewModel: UiSettingsViewModel,
    cloudQueueSyncViewModel: CloudQueueSyncViewModel,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val cloudQueueSyncEnabled by uiSettingsViewModel.cloudQueueSyncEnabled.collectAsStateWithLifecycle()
    val cloudQueueAutoResumeEnabled by uiSettingsViewModel.cloudQueueAutoResumeEnabled.collectAsStateWithLifecycle()
    val currentActiveServerId by rememberUpdatedState(activeServerId)

    LaunchedEffect(cloudQueueSyncEnabled, cloudQueueAutoResumeEnabled) {
        cloudQueueSyncViewModel.setCloudQueueSyncConfig(
            enabled = cloudQueueSyncEnabled,
            autoResumeOnPause = cloudQueueAutoResumeEnabled,
        )
    }

    DisposableEffect(lifecycleOwner, cloudQueueSyncViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START,
                Lifecycle.Event.ON_RESUME,
                -> currentActiveServerId?.let(cloudQueueSyncViewModel::onAppForegrounded)
                Lifecycle.Event.ON_STOP -> cloudQueueSyncViewModel.onAppBackgrounded()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(activeServerId, cloudQueueSyncEnabled) {
        val serverId = activeServerId ?: return@LaunchedEffect
        if (cloudQueueSyncEnabled) {
            cloudQueueSyncViewModel.onAppForegrounded(serverId)
        }
    }
}

/**
 * Isolated top-of-shell cloud play queue prompt overlay. Renders nothing (zero layout/draw cost)
 * when no prompt is pending or while the full-screen Now Playing sheet is visible.
 */
@Composable
private fun AppShellCloudQueueBannerHost(
    cloudQueueSyncViewModel: CloudQueueSyncViewModel,
    playerSheetState: PlayerSheetState,
    modifier: Modifier = Modifier,
) {
    val remotePlayQueuePrompt by cloudQueueSyncViewModel.remotePlayQueuePrompt.collectAsStateWithLifecycle()
    val prompt = remotePlayQueuePrompt
    if (prompt != null && !playerSheetState.isVisible) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            CloudQueueSyncBanner(
                prompt = prompt,
                onResume = { cloudQueueSyncViewModel.adoptRemotePlayQueue(prompt) },
                onDismiss = cloudQueueSyncViewModel::dismissRemotePlayQueuePrompt,
                onArtworkGlass = false,
            )
        }
    }
}

/**
 * Isolated wrapper subscribing to cloud queue sync state for [AppShellPlayerOverlayHost] so
 * sync indicator toggles never recompose the browse tree or bottom dock.
 */
@Composable
private fun AppShellCloudQueuePlayerOverlayHost(
    activeServerId: ServerId?,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    cloudQueueSyncViewModel: CloudQueueSyncViewModel,
    lyricsViewModel: LyricsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: com.amplayer.navidrome.ui.navigation.AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController?,
    morphAnchors: com.amplayer.navidrome.ui.navigation.PlayerMorphAnchorState,
    isWideLayout: Boolean,
    backdropDarknessProvider: () -> Float?,
    miniPlayerLongPressMenuCallbacks: com.amplayer.navidrome.core.miniplayer.MiniPlayerLongPressMenuCallbacks?,
    isOccludedByModal: Boolean,
    onRemediatePluginPlaybackError: (ServerId, com.amplayer.navidrome.core.source.PluginErrorCode) -> Unit,
) {
    val isOfflineMode by uiSettingsViewModel.offlineMode.collectAsStateWithLifecycle()
    val remotePlayQueuePrompt by cloudQueueSyncViewModel.remotePlayQueuePrompt.collectAsStateWithLifecycle()
    val isSyncingRemotePlayQueue by cloudQueueSyncViewModel.isSyncingRemotePlayQueue.collectAsStateWithLifecycle()
    val canSyncRemotePlayQueue = remember(activeServerId, isOfflineMode, cloudQueueSyncViewModel) {
        cloudQueueSyncViewModel.canSyncRemotePlayQueue(
            serverId = activeServerId,
            isOfflineMode = isOfflineMode,
        )
    }

    AppShellPlayerOverlayHost(
        activeServerId = activeServerId,
        libraryBrowseViewModel = libraryBrowseViewModel,
        uiSettingsViewModel = uiSettingsViewModel,
        lyricsViewModel = lyricsViewModel,
        downloadsViewModel = downloadsViewModel,
        navState = navState,
        playerSheetState = playerSheetState,
        albumZoomController = albumZoomController,
        morphAnchors = morphAnchors,
        isWideLayout = isWideLayout,
        backdropDarknessProvider = backdropDarknessProvider,
        miniPlayerLongPressMenuCallbacks = miniPlayerLongPressMenuCallbacks,
        isOccludedByModal = isOccludedByModal,
        onRemediatePluginPlaybackError = onRemediatePluginPlaybackError,
        canSyncRemotePlayQueue = canSyncRemotePlayQueue,
        isSyncingRemotePlayQueue = isSyncingRemotePlayQueue,
        remotePlayQueuePrompt = remotePlayQueuePrompt,
        onSyncRemotePlayQueueNow = cloudQueueSyncViewModel::syncRemotePlayQueueNow,
        onAdoptRemotePlayQueue = cloudQueueSyncViewModel::adoptRemotePlayQueue,
        onDismissRemotePlayQueuePrompt = cloudQueueSyncViewModel::dismissRemotePlayQueuePrompt,
    )
}
