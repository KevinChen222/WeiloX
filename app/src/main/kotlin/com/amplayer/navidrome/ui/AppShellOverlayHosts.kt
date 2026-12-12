package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import com.amplayer.navidrome.ui.settings.CustomAvatarSettingsSection
import com.amplayer.navidrome.ui.settings.CustomFontSettingsSection
import com.amplayer.navidrome.ui.settings.rememberBackupImportTrigger
import kotlinx.collections.immutable.persistentListOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmDockSearchConfig
import com.amplayer.navidrome.core.designsystem.components.AmSplitGlassBottomDock
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.computeDockSearchImeLiftPx
import com.amplayer.navidrome.core.designsystem.components.resolveEffectiveDockNavigationBarBottom
import com.amplayer.navidrome.core.designsystem.components.resolveEffectiveDockNavigationBarBottomPx
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.rememberScaledMochiSpring
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidmenu.LocalLiquidMenuDragSession
import com.amplayer.navidrome.core.lyrics.ui.PositionProvider
import com.amplayer.navidrome.core.miniplayer.MiniPlayerBar
import com.amplayer.navidrome.core.miniplayer.MiniPlayerLongPressMenuCallbacks
import com.amplayer.navidrome.core.miniplayer.MiniPlayerMorphDirection
import com.amplayer.navidrome.core.miniplayer.MiniPlayerUiData
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.shortcuts.AmAppShortcuts
import com.amplayer.navidrome.ui.downloads.DownloadsScreen
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.local.ConfirmedLocalFolderRemoval
import com.amplayer.navidrome.ui.lyrics.LyricsViewModel
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.navigation.PlayerMorphAnchorState
import com.amplayer.navidrome.ui.navigation.TabTapAction
import com.amplayer.navidrome.ui.navigation.rememberBrowseNavigator
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.player.NowPlayingAudioActions
import com.amplayer.navidrome.ui.player.NowPlayingFullScreen
import com.amplayer.navidrome.ui.player.NowPlayingLyricsActions
import com.amplayer.navidrome.ui.player.NowPlayingMorphCallbacks
import com.amplayer.navidrome.ui.player.NowPlayingNavigationActions
import com.amplayer.navidrome.ui.player.NowPlayingQueueActions
import com.amplayer.navidrome.ui.player.NowPlayingTransportActions
import com.amplayer.navidrome.ui.player.PlaybackPositionSource
import com.amplayer.navidrome.ui.player.SleepTimerSource
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel

internal fun MiniPlayerSnapshot.toMiniPlayerUiData(): MiniPlayerUiData = MiniPlayerUiData(
    title = title,
    artist = displayArtist,
    coverRequest = coverArtId?.takeUnless(String::isBlank)?.let {
        SubsonicCoverRequest(
            serverId = serverId,
            coverArtId = it,
            tier = CoverArtTier.THUMBNAIL_240,
            album = coverAlbum,
        )
    },
    isPlaying = isPlaying,
    isBuffering = isBuffering,
    hasNext = hasNext,
)

/**
 * Isolates system bar light/dark contrast reads (`playerSheetState.isExpanded`, `modalOverlay`,
 * `currentRoute`) away from the root `AppleMusicAppShell`.
 */
@Composable
internal fun AppShellSystemBarEffect(
    isDark: Boolean,
    isSignedIn: Boolean,
    navState: AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController? = null,
    onDarkModeResolved: (Boolean) -> Unit,
) {
    val isZoomControllingStatusBar = albumZoomController?.isActive == true &&
        albumZoomController.phase != JellyZoomPhase.CLOSING
    val effectiveDarkSystemBars = isDark || playerSheetState.isExpanded ||
        (isSignedIn && !navState.isModalOpen &&
            (isZoomControllingStatusBar ||
                navState.currentRoute is BrowseRoute.AlbumDetail))

    DisposableEffect(effectiveDarkSystemBars) {
        onDarkModeResolved(effectiveDarkSystemBars)
        onDispose {}
    }
}

/**
 * Isolates lifecycle foreground rescans, server-switch navigation reset, Glance widget updates,
 * and App Shortcut routing away from the root `AppleMusicAppShell`.
 */
@Composable
internal fun AppShellLifecycleAndEffectsHost(
    activeServerId: ServerId?,
    initialShortcutAction: String?,
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navState: AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController? = null,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val isSessionReady by serverSessionViewModel.isSessionReady.collectAsStateWithLifecycle()

    // Re-check watched local folder incrementally whenever returning to foreground
    DisposableEffect(lifecycleOwner, libraryBrowseViewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                libraryBrowseViewModel.onAppForegrounded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Reset navigation and collapse sheet ONLY on an actual server switch or sign-out
    // (never on cold start, screen rotation, or DataStore warmup after process death).
    var lastObservedServerIdValue by rememberSaveable { mutableStateOf(activeServerId?.value) }
    LaunchedEffect(activeServerId, isSessionReady) {
        if (!isSessionReady) return@LaunchedEffect
        val nextId = activeServerId?.value
        val previousId = lastObservedServerIdValue
        if (previousId != null && previousId != nextId) {
            albumZoomController?.dismissImmediately()
            navState.resetForServerSwitch(
                nextServerId = activeServerId,
                onCollapseSheet = {
                    if (playerSheetState.isExpanded) {
                        playerSheetState.collapse()
                    }
                },
            )
        }
        lastObservedServerIdValue = nextId
    }

    // Handle App Shortcut launch actions at most once per launch (persisted across rotation / server switches)
    var handledShortcutAction by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(initialShortcutAction, activeServerId) {
        if (
            activeServerId != null &&
            initialShortcutAction != null &&
            handledShortcutAction != initialShortcutAction
        ) {
            handledShortcutAction = initialShortcutAction
            when (initialShortcutAction) {
                AmAppShortcuts.ACTION_SEARCH -> {
                    albumZoomController?.dismissImmediately()
                    navState.openSearchFromShortcut(
                        onClearSearchQuery = { libraryBrowseViewModel.updateSearchQuery("") },
                    )
                }
                AmAppShortcuts.ACTION_SHUFFLE_FAVORITES -> {
                    libraryBrowseViewModel.shuffleFavoriteSongs(activeServerId)
                }
                AmAppShortcuts.ACTION_RESUME -> {
                    val playback = libraryBrowseViewModel.playbackState.value
                    if (playback.currentSong != null && !playback.isPlaying) {
                        libraryBrowseViewModel.togglePlayPause()
                    }
                }
            }
        }
    }
}

/**
 * Layer 1 Split Liquid Glass Dynamic Bottom Dock host.
 *
 * Isolates `WindowInsets.ime` keyboard animations, dock scroll-minimization state, and
 * `positionMs`-free [MiniPlayerSnapshot] updates from the root shell and browse stage.
 */
@Composable
internal fun rememberMiniPlayerLongPressMenuCallbacks(
    activeServerId: ServerId?,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController?,
    morphAnchors: PlayerMorphAnchorState,
    backdrop: LiquidBackdrop?,
): MiniPlayerLongPressMenuCallbacks {
    val context = LocalContext.current
    val view = LocalView.current
    val viewConfig = LocalViewConfiguration.current
    val amColors = AmTheme.colors
    val contextMenu = LocalAmContextMenuState.current
    val dragSession = LocalLiquidMenuDragSession.current
    val dragToken = remember { Any() }
    val navigator = rememberBrowseNavigator(
        libraryBrowseViewModel = libraryBrowseViewModel,
        navState = navState,
        albumZoomController = albumZoomController,
    )
    val dragThresholdPx = (viewConfig.touchSlop * 0.65f).coerceAtLeast(8f)

    return remember(
        activeServerId,
        libraryBrowseViewModel,
        uiSettingsViewModel,
        downloadsViewModel,
        navState,
        navigator,
        playerSheetState,
        albumZoomController,
        morphAnchors,
        backdrop,
        context,
        view,
        amColors.isDark,
        amColors.brandPrimary,
        contextMenu,
        dragSession,
        dragThresholdPx,
    ) {
        MiniPlayerLongPressMenuCallbacks(
            onLongPressStart = { anchorBoundsInRoot, pointerInRoot ->
                val song = libraryBrowseViewModel.nowPlayingPlaybackState.value.currentSong ?: return@MiniPlayerLongPressMenuCallbacks
                val statusBarLyricsEnabled = uiSettingsViewModel.playbackSettings.value.statusBarLyricsEnabled
                val rootHeight = view.height.coerceAtLeast(1).toFloat()
                val anchorYFraction = (anchorBoundsInRoot.center.y / rootHeight).coerceIn(0.08f, 0.92f)
                contextMenu?.showMiniPlayerQuickMenu(
                    song = song,
                    statusBarLyricsEnabled = statusBarLyricsEnabled,
                    activeTint = amColors.brandPrimary,
                    anchorYFraction = anchorYFraction,
                    anchorBoundsInRoot = anchorBoundsInRoot,
                    isDarkSurface = amColors.isDark,
                    ambientPalette = null,
                    backdrop = backdrop,
                    onToggleFavorite = { libraryBrowseViewModel.toggleFavoriteCurrent() },
                    onShare = { target ->
                        val shareText = context.getString(
                            R.string.bm_share_listening_text,
                            target.title,
                            target.displayArtist,
                        )
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, shareText)
                        }
                        runCatching {
                            context.startActivity(
                                Intent.createChooser(sendIntent, context.getString(R.string.bm_share_song_chooser)),
                            )
                        }
                    },
                    onToggleStatusBarLyrics = { enabled ->
                        DebugEventRecorder.log("SETTINGS", "MiniPlayerQuickMenu StatusBarLyrics -> $enabled")
                        downloadsViewModel.setStatusBarLyricsEnabled(enabled)
                    },
                    onGoToAlbum = if (activeServerId != null) {
                        { srv, albumId ->
                            if (activeServerId == srv) {
                                navigator.openPreparedAlbum(srv, albumId)
                            }
                        }
                    } else {
                        null
                    },
                    onGoToPodcast = if (activeServerId != null) {
                        { srv, podcastId, fallbackPodcast ->
                            if (activeServerId == srv) {
                                navigator.openPreparedPodcast(srv, podcastId, fallbackPodcast)
                            }
                        }
                    } else {
                        null
                    },
                    onOpenQueue = {
                        morphAnchors.openQueueRequestEpoch += 1
                        playerSheetState.expand()
                    },
                )
                dragSession?.beginDrag(
                    token = dragToken,
                    originInRoot = pointerInRoot,
                    initialPositionInRoot = pointerInRoot,
                )
            },
            onDragMove = { pointerInRoot ->
                dragSession?.updateDrag(
                    token = dragToken,
                    positionInRoot = pointerInRoot,
                    dragThresholdPx = dragThresholdPx,
                )
            },
            onDragEnd = { pointerInRoot ->
                dragSession?.finishDrag(
                    token = dragToken,
                    finalPositionInRoot = pointerInRoot,
                )
            },
            onDragCancel = {
                dragSession?.cancelDrag(token = dragToken)
            },
        )
    }
}

@Composable
internal fun BoxScope.AppShellBottomDockHost(
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navState: AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController? = null,
    morphAnchors: PlayerMorphAnchorState,
    glassTier: LiquidGlassTier,
    liquidBackdrop: LiquidBackdrop,
    onBackdropDarknessProviderChanged: ((() -> Float) -> Unit)? = null,
    miniPlayerLongPressMenuCallbacks: MiniPlayerLongPressMenuCallbacks? = null,
    isOccludedByModal: Boolean = false,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val miniSnapshot by libraryBrowseViewModel.miniPlayerSnapshot.collectAsStateWithLifecycle()
    val searchQuery by libraryBrowseViewModel.searchQuery.collectAsStateWithLifecycle()
    val currentMiniPlayerData = remember(miniSnapshot) { miniSnapshot?.toMiniPlayerUiData() }

    val sheetDragTravelPx = remember(context) {
        (context.resources.displayMetrics.heightPixels * 0.76f).coerceAtLeast(1f)
    }
    val sheetSettleVelocityPx = with(density) { 580.dp.toPx() }

    val isSearchDockMode = navState.selectedTab == AmTabDestination.SEARCH &&
        navState.currentRoute == BrowseRoute.TabRoot &&
        !navState.isModalOpen
    val imeInsets = WindowInsets.ime
    val navBarInsets = WindowInsets.navigationBars
    val imeThresholdPx = with(density) { 48.dp.toPx() }
    val imeGapPx = with(density) { 6.dp.roundToPx() }
    val isSearchImeOpen by remember(navState, density, imeInsets, imeThresholdPx) {
        derivedStateOf {
            navState.selectedTab == AmTabDestination.SEARCH &&
                navState.currentRoute == BrowseRoute.TabRoot &&
                navState.isSearchActive &&
                !navState.isModalOpen &&
                imeInsets.getBottom(density) > imeThresholdPx
        }
    }

    // Clear TextField focus cleanly when the user dismisses IME externally (Back / keyboard chevron),
    // or when opening a modal / expanding Now Playing so the cursor does not linger in State D.
    var wasSearchImeOpen by remember { mutableStateOf(false) }
    LaunchedEffect(isSearchImeOpen) {
        if (wasSearchImeOpen && !isSearchImeOpen) {
            focusManager.clearFocus(force = false)
        }
        wasSearchImeOpen = isSearchImeOpen
    }
    LaunchedEffect(navState.isModalOpen, playerSheetState.isExpanded, isSearchDockMode) {
        if (navState.isModalOpen || playerSheetState.isExpanded || !isSearchDockMode) {
            focusManager.clearFocus(force = false)
            keyboardController?.hide()
        }
    }

    val rawNavBarBottom = navBarInsets.asPaddingValues().calculateBottomPadding()
    val effectiveNavBarBottom = resolveEffectiveDockNavigationBarBottom(rawNavBarBottom)

    val imeLiftPxProvider: () -> Int = {
        if (isSearchDockMode && navState.isSearchActive) {
            val effectiveNavBarBottomPx = resolveEffectiveDockNavigationBarBottomPx(
                rawNavigationBarBottomPx = navBarInsets.getBottom(density),
                density = density.density,
            )
            computeDockSearchImeLiftPx(
                imeBottomPx = imeInsets.getBottom(density),
                navBarBottomPx = effectiveNavBarBottomPx,
                extraGapPx = imeGapPx,
            )
        } else {
            0
        }
    }

    val searchConfig = AmDockSearchConfig(
        isSearchMode = isSearchDockMode,
        isSearchActive = navState.isSearchActive,
        isImeOpen = isSearchImeOpen,
        previousPrimaryTab = navState.lastPrimaryTab,
        query = searchQuery,
        focusRequestToken = navState.searchAutoFocusToken,
        imeLiftPxProvider = imeLiftPxProvider,
        onQueryChange = { nextQuery ->
            navState.onSearchQueryEdited()
            libraryBrowseViewModel.updateSearchQuery(nextQuery)
        },
        onCommitSearch = { committed ->
            if (committed.isNotBlank()) {
                navState.commitDockSearch()
            }
            focusManager.clearFocus(force = false)
            keyboardController?.hide()
        },
        onActivateSearchInput = {
            navState.activateSearchInput()
        },
        onCloseSearchInput = {
            focusManager.clearFocus(force = false)
            keyboardController?.hide()
            navState.exitSearchInput(
                onClearSearchQuery = { libraryBrowseViewModel.updateSearchQuery("") },
            )
        },
        onFocusChanged = { focused ->
            if (focused && isSearchDockMode && !navState.isSearchActive) {
                navState.activateSearchInput()
            }
        },
    )

    val isDockVisuallyMinimized = navState.isDockMinimized &&
        currentMiniPlayerData != null &&
        !isSearchDockMode
    val syncRoute = remember(libraryBrowseViewModel) {
        { route: BrowseRoute -> syncBrowseViewModelToRoute(libraryBrowseViewModel, route) }
    }

    AmSplitGlassBottomDock(
        selectedTab = navState.selectedTab,
        onSelectTab = { tab ->
            val hadCanPopBrowseRoute = navState.canPopBrowseRoute
            val hasActiveZoomOverlay = albumZoomController?.isActive == true &&
                albumZoomController.phase != JellyZoomPhase.CLOSING
            val action = navState.handleTabTap(
                tab = tab,
                isDockVisuallyMinimized = isDockVisuallyMinimized,
                hasActiveZoomOverlay = hasActiveZoomOverlay,
                onClearSearchQuery = { libraryBrowseViewModel.updateSearchQuery("") },
                onSyncRoute = syncRoute,
            )
            when (action) {
                TabTapAction.EXPAND_MINIMIZED_DOCK -> Unit
                TabTapAction.SWITCH_TAB -> {
                    focusManager.clearFocus(force = false)
                    keyboardController?.hide()
                    albumZoomController?.dismissImmediately()
                }
                TabTapAction.POP_TO_TAB_ROOT -> {
                    focusManager.clearFocus(force = false)
                    keyboardController?.hide()
                    if (hadCanPopBrowseRoute) {
                        albumZoomController?.dismissImmediately()
                    } else if (hasActiveZoomOverlay) {
                        albumZoomController?.dismissWithSpring()
                    }
                }
                TabTapAction.RESELECT_TAB_ROOT,
                TabTapAction.NO_OP,
                -> {
                    focusManager.clearFocus(force = false)
                    keyboardController?.hide()
                }
            }
        },
        searchConfig = searchConfig,
        miniPlayerSlot = currentMiniPlayerData?.let { data ->
            { compactMode, slotModifier ->
                SideEffect {
                    if (morphAnchors.isMiniPlayerCompact != compactMode) {
                        morphAnchors.isMiniPlayerCompact = compactMode
                    }
                }
                MiniPlayerBar(
                    state = data,
                    onPlayPauseClick = {
                        DebugEventRecorder.log("PLAYBACK", "MiniPlayer togglePlayPause")
                        libraryBrowseViewModel.togglePlayPause()
                    },
                    onNextClick = {
                        DebugEventRecorder.log("PLAYBACK", "MiniPlayer skipNext")
                        libraryBrowseViewModel.skipToNext()
                    },
                    onPreviousClick = {
                        DebugEventRecorder.log("PLAYBACK", "MiniPlayer skipPrevious")
                        libraryBrowseViewModel.skipToPrevious()
                    },
                    onClick = { playerSheetState.expand() },
                    onDragStart = {
                        playerSheetState.beginInteractiveDrag(fromExpanded = false)
                    },
                    onDragDelta = { deltaY ->
                        playerSheetState.dragBy(
                            deltaYPx = deltaY,
                            travelDistancePx = sheetDragTravelPx,
                        )
                    },
                    onDragEnd = { velocityY ->
                        playerSheetState.settleInteractiveDrag(
                            velocityYPxPerSec = velocityY,
                            velocityThresholdPxPerSec = sheetSettleVelocityPx,
                        )
                    },
                    blurEnabled = true,
                    glassTier = glassTier,
                    backdrop = liquidBackdrop,
                    compactMode = compactMode,
                    sheetExpandProgress = { playerSheetState.progress },
                    hideMiniArtworkForSharedTransition = playerSheetState.hideRestingMiniPlayer,
                    hideMiniPlayerForUnifiedMorph = { playerSheetState.hideRestingMiniPlayer },
                    marqueeResetKey = playerSheetState.marqueeResetEpoch,
                    onMiniArtworkBoundsChanged = { morphAnchors.miniArtworkBounds = it },
                    onMiniContainerBoundsChanged = { morphAnchors.miniContainerBounds = it },
                    longPressMenuCallbacks = miniPlayerLongPressMenuCallbacks,
                    isOccludedByModal = isOccludedByModal,
                    modifier = slotModifier,
                )
            }
        },
        isMinimizedOnScroll = navState.isDockMinimized,
        onExpandFromMinimized = { navState.expandDockFromMinimized() },
        isDragging = false,
        glassTier = glassTier,
        backdrop = liquidBackdrop,
        sheetExpandProgress = { playerSheetState.progress },
        onBackdropDarknessProviderChanged = onBackdropDarknessProviderChanged,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .windowInsetsPadding(navBarInsets.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp)
            .padding(bottom = effectiveNavBarBottom + 4.dp)
            .offset { IntOffset(0, -imeLiftPxProvider()) },
    )
}

/**
 * Layer 1.5 GPU-cheap modal overlay host (Settings / Downloads / Servers / Licenses).
 *
 * Stays mounted so list scroll states survive modal dismissal/re-entry pixel-for-pixel, while
 * keeping all Settings/Downloads/Servers ViewModel subscriptions strictly inside their own modal
 * child hosts so background download progress ticks never recompose the browse tree.
 */
@Composable
internal fun AppShellModalOverlayHost(
    isSignedIn: Boolean,
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    lyricsViewModel: LyricsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    onSettledModalOcclusionChanged: (Boolean) -> Unit = {},
) {
    // Remembered outside the conditional branch so closing & reopening Settings/Downloads/Servers
    // preserves exact scroll offset.
    val settingsListState = rememberLazyListState()
    val serverListState = rememberLazyListState()
    val downloadsListState = rememberLazyListState()
    val licensesListState = rememberLazyListState()
    val modalProgress = remember { Animatable(0f) }
    val modalPresentSpring = rememberScaledMochiSpring(AmMotion.Present)
    val modalDismissSpring = rememberScaledMochiSpring(AmMotion.Settle)
    var settingsDragProgress by remember { mutableFloatStateOf(0f) }
    val amColors = AmTheme.colors

    LaunchedEffect(navState.modalOverlay) {
        settingsDragProgress = 0f
        if (navState.modalOverlay != AppShellModalOverlay.NONE) {
            val wasClosed = navState.renderedModalOverlay == AppShellModalOverlay.NONE
            navState.renderedModalOverlay = navState.modalOverlay
            if (wasClosed) {
                // Allow 1 frame for initial Settings/Downloads layout measurement before starting
                // the GPU translationY/alpha glide so opening never drops frame 0.
                withFrameNanos { }
            }
            modalProgress.animateTo(
                targetValue = 1f,
                animationSpec = modalPresentSpring,
            )
        } else if (navState.renderedModalOverlay != AppShellModalOverlay.NONE) {
            modalProgress.animateTo(
                targetValue = 0f,
                animationSpec = modalDismissSpring,
            )
            navState.renderedModalOverlay = AppShellModalOverlay.NONE
        }
    }

    var lastConfirmedFolderRemoval by remember { mutableStateOf<ConfirmedLocalFolderRemoval?>(null) }
    var nextFolderRemovalId by remember { mutableLongStateOf(0L) }
    val modalBackdrop = rememberLiquidBackdrop()
    val modalBackdropTracker = rememberModalBackdropDemandTracker()
    val hasRenderedModal = navState.renderedModalOverlay != AppShellModalOverlay.NONE
    val isSettledModalOccluding by remember(navState, modalProgress) {
        derivedStateOf {
            navState.modalOverlay != AppShellModalOverlay.NONE &&
                navState.renderedModalOverlay != AppShellModalOverlay.NONE &&
                !modalProgress.isRunning &&
                modalProgress.value >= 0.999f &&
                settingsDragProgress <= 0.001f
        }
    }
    LaunchedEffect(isSettledModalOccluding) {
        onSettledModalOcclusionChanged(isSettledModalOccluding)
    }
    DisposableEffect(Unit) {
        onDispose { onSettledModalOcclusionChanged(false) }
    }

    CompositionLocalProvider(LocalModalBackdropDemandTracker provides modalBackdropTracker) {
    ServerRemovalOverlayHost(
        serverSessionViewModel = serverSessionViewModel,
        navState = navState,
        backdrop = if (hasRenderedModal) modalBackdrop else LocalLiquidBackdrop.current,
        onFolderRemovalConfirmed = { folderUri ->
            nextFolderRemovalId += 1L
            lastConfirmedFolderRemoval = ConfirmedLocalFolderRemoval(
                uri = folderUri,
                requestId = nextFolderRemovalId,
            )
        },
    ) { confirmationVisible ->
        if (!hasRenderedModal) return@ServerRemovalOverlayHost

        val activeModalToRender = if (navState.modalOverlay != AppShellModalOverlay.NONE) {
            navState.modalOverlay
        } else {
            navState.renderedModalOverlay
        }
        val modalDismissPointerGuard = if (navState.modalOverlay == AppShellModalOverlay.NONE) {
            Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach { it.consume() }
                    }
                }
            }
        } else {
            Modifier
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = modalBackdrop,
                    enabled = confirmationVisible || modalBackdropTracker.isActive,
                ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val baseScrim = if (amColors.isDark) 0.52f else 0.34f
                        val dragFade = 1f - settingsDragProgress.coerceIn(0f, 1f) * 0.75f
                        alpha = (modalProgress.value.coerceIn(0f, 1f) * baseScrim * dragFade)
                            .coerceIn(0f, 1f)
                    }
                    .background(Color.Black),
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = modalProgress.value.coerceIn(0f, 1f)
                        translationY = lerp(size.height * 0.065f, 0f, p)
                        alpha = (p * 1.6f).coerceIn(0f, 1f)
                    }
                    .then(modalDismissPointerGuard),
            ) {
                CompositionLocalProvider(LocalLiquidBackdrop provides modalBackdrop) {
                    ProvideWeiloMochiBackdrop(modalBackdrop) {
                        IosParallaxNavHost(
                            targetState = activeModalToRender,
                            isRootSwitch = false,
                            isForward = navState.modalNavForward,
                            contentKey = { it.name },
                            containerColor = Color.Transparent,
                        ) { modalScreen ->
                            when (modalScreen) {
                                AppShellModalOverlay.SETTINGS -> {
                                    SettingsModalHost(
                                        serverSessionViewModel = serverSessionViewModel,
                                        libraryBrowseViewModel = libraryBrowseViewModel,
                                        uiSettingsViewModel = uiSettingsViewModel,
                                        lyricsViewModel = lyricsViewModel,
                                        downloadsViewModel = downloadsViewModel,
                                        navState = navState,
                                        listState = settingsListState,
                                        confirmedLocalFolderRemoval = lastConfirmedFolderRemoval,
                                        onDismissDragProgress = { settingsDragProgress = it },
                                    )
                                }

                                AppShellModalOverlay.DOWNLOADS -> {
                                    DownloadsModalHost(
                                        serverSessionViewModel = serverSessionViewModel,
                                        uiSettingsViewModel = uiSettingsViewModel,
                                        downloadsViewModel = downloadsViewModel,
                                        navState = navState,
                                        listState = downloadsListState,
                                    )
                                }

                                AppShellModalOverlay.SERVERS -> {
                                    ServersModalHost(
                                        serverSessionViewModel = serverSessionViewModel,
                                        libraryBrowseViewModel = libraryBrowseViewModel,
                                        navState = navState,
                                        listState = serverListState,
                                        confirmedLocalFolderRemoval = lastConfirmedFolderRemoval,
                                    )
                                }

                                AppShellModalOverlay.LICENSES -> {
                                    OpenSourceLicensesScreen(
                                        onBack = {
                                            val backTarget = if (isSignedIn) {
                                                AppShellModalOverlay.SETTINGS
                                            } else {
                                                AppShellModalOverlay.NONE
                                            }
                                            navState.openModal(backTarget, forward = false)
                                        },
                                        listState = licensesListState,
                                    )
                                }

                                AppShellModalOverlay.NONE -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun ServerRemovalOverlayHost(
    serverSessionViewModel: ServerSessionViewModel,
    navState: AppShellNavigationState,
    backdrop: LiquidBackdrop?,
    onFolderRemovalConfirmed: (String) -> Unit,
    content: @Composable (confirmationVisible: Boolean) -> Unit,
) {
    val pending by serverSessionViewModel.pendingRemoval.collectAsStateWithLifecycle()
    val formState by serverSessionViewModel.formState.collectAsStateWithLifecycle()
    val confirmation = pending?.let { request ->
        if (request.folderUri == null) {
            ServerConfirmation.deleteLibraryWithImpact(request.name, request.impact)
        } else {
            ServerConfirmation(
                R.string.server_settings_delete_folder_title,
                R.string.server_settings_delete_folder_body,
                request.name,
            )
        }
    }
    ServerConfirmationHost(
        confirmation = confirmation,
        onDismiss = serverSessionViewModel::dismissPendingRemoval,
        onConfirm = {
            pending?.let { request ->
                val confirmedFolderUri = request.folderUri
                serverSessionViewModel.confirmPendingRemoval(request)
                if (confirmedFolderUri != null) {
                    onFolderRemovalConfirmed(confirmedFolderUri)
                } else if (navState.modalOverlay == AppShellModalOverlay.SETTINGS) {
                    navState.closeModal()
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
        backdrop = backdrop,
        isSubmitting = formState.isSubmitting,
        content = content,
    )
}

@Composable
private fun SettingsModalHost(
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    lyricsViewModel: LyricsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    listState: LazyListState,
    confirmedLocalFolderRemoval: ConfirmedLocalFolderRemoval?,
    onDismissDragProgress: (Float) -> Unit = {},
) {
    val activeServer by serverSessionViewModel.activeServer.collectAsStateWithLifecycle()
    val servers by serverSessionViewModel.servers.collectAsStateWithLifecycle()
    val routeRuntimeStates by serverSessionViewModel.routeRuntimeStates.collectAsStateWithLifecycle()
    val localFolders by serverSessionViewModel.activeLocalFolders.collectAsStateWithLifecycle()
    val isRefreshing by libraryBrowseViewModel.isRefreshing.collectAsStateWithLifecycle()
    val uiPrefs by uiSettingsViewModel.uiPrefs.collectAsStateWithLifecycle()
    val themeMode by uiSettingsViewModel.themeMode.collectAsStateWithLifecycle()
    val glassTier by uiSettingsViewModel.glassTier.collectAsStateWithLifecycle()
    val playbackSettings by uiSettingsViewModel.playbackSettings.collectAsStateWithLifecycle()
    val lyricsPreferences by lyricsViewModel.preferences.collectAsStateWithLifecycle()
    val storageStats by downloadsViewModel.storageStats.collectAsStateWithLifecycle()

    LaunchedEffect(downloadsViewModel) {
        downloadsViewModel.clearStorageFeedback()
        downloadsViewModel.refreshStorageStats()
    }
    SettingsCenterScreen(
        onRefreshStorageStats = downloadsViewModel::refreshStorageStats,
        activeServer = activeServer,
        serverCount = servers.size,
        themeMode = themeMode,
        glassTier = glassTier,
        avatarSection = { CustomAvatarSettingsSection(viewModel = uiSettingsViewModel) },
        fontSection = { CustomFontSettingsSection(viewModel = uiSettingsViewModel) },
        playbackSettings = playbackSettings,
        lyricsPreferences = lyricsPreferences,
        storageStats = storageStats,
        otherCacheLimitMb = uiPrefs.otherCacheLimitMb,
        cacheRefreshPreset = uiPrefs.cacheRefreshPreset,
        onBack = {
            navState.closeModal()
            libraryBrowseViewModel.ensureListenNowLoaded()
        },
        onSelectThemeMode = uiSettingsViewModel::setThemeMode,
        onSelectGlassTier = uiSettingsViewModel::setGlassTier,
        onUpdateWifiProfile = uiSettingsViewModel::updateWifiProfile,
        onUpdateCellularProfile = uiSettingsViewModel::updateCellularProfile,
        onUpdateStreamingQualityCeiling = uiSettingsViewModel::updateStreamingQualityCeiling,
        onUpdateReplayGainMode = uiSettingsViewModel::updateReplayGainMode,
        onUpdateReplayGainPreAmpDb = uiSettingsViewModel::updateReplayGainPreAmpDb,
        onUpdateCrossfadeDurationSec = uiSettingsViewModel::updateCrossfadeDurationSec,
        onDirectBypass = uiSettingsViewModel::setDirectBypass,
        onSetLyricsShowTranslation = lyricsViewModel::setShowTranslation,
        onSetLyricsShowRomanization = lyricsViewModel::setShowRomanization,
        onSetLyricsEnableLrcLib = lyricsViewModel::setEnableLrcLib,
        onSetLyricsEnableAmllTtmlDb = lyricsViewModel::setEnableAmllTtmlDb,
        onSetOfflineMode = downloadsViewModel::setOfflineMode,
        onSetStatusBarLyricsEnabled = downloadsViewModel::setStatusBarLyricsEnabled,
        onSetLockscreenLyricsEnabled = downloadsViewModel::setLockscreenLyricsEnabled,
        onUpdateStreamCacheQuotaMb = downloadsViewModel::updateStreamCacheQuotaMb,
        onClearStreamCache = downloadsViewModel::clearStreamCache,
        onUpdateOtherCacheQuotaMb = downloadsViewModel::updateOtherCacheQuotaMb,
        onClearOtherCache = downloadsViewModel::clearOtherCache,
        onSelectCacheRefreshPreset = uiSettingsViewModel::setCacheRefreshPreset,
        onOpenDownloads = {
            navState.openDownloadsFrom(
                returnTarget = AppShellModalOverlay.SETTINGS,
                onRefreshStorageStats = downloadsViewModel::refreshStorageStats,
            )
        },
        localFolders = localFolders,
        isLocalScanning = isRefreshing,
        onAddLocalFolder = { folderUri -> serverSessionViewModel.appendLocalFolder(folderUri) },
        onToggleLocalFolderEnabled = serverSessionViewModel::setLocalFolderEnabled,
        onRemoveLocalFolder = serverSessionViewModel::removeLocalFolder,
        onRescanActiveLocalFolder = libraryBrowseViewModel::rescanActiveLocalFolder,
        onOpenServerManager = { navState.openServersFrom(AppShellModalOverlay.SETTINGS) },
        onOpenLicenses = { navState.openModal(AppShellModalOverlay.LICENSES, forward = true) },
        onSignOut = serverSessionViewModel::signOutActiveServer,
        listState = listState,
        confirmedLocalFolderRemoval = confirmedLocalFolderRemoval,
        activeRouteRuntime = activeServer?.let { routeRuntimeStates[it.id] },
        onUpdateOutputBackendPreference = uiSettingsViewModel::updateOutputBackendPreference,
        onUpdateBufferProfile = uiSettingsViewModel::updateBufferProfile,
        onUpdateDsdOutputMode = uiSettingsViewModel::updateDsdOutputMode,
        onUpdateDspSettings = uiSettingsViewModel::updateDspSettings,
        onSetPerDeviceProfilesEnabled = uiSettingsViewModel::setPerDeviceProfilesEnabled,
        onUpdatePerDeviceProfile = uiSettingsViewModel::updatePerDeviceProfile,
        onSetBackgroundCatalogSyncEnabled = serverSessionViewModel::setBackgroundCatalogSyncEnabled,
        onRebuildCatalogIndex = libraryBrowseViewModel::rebuildActiveServerCatalogIndex,
        showBackdropScrim = false,
        onDismissDragProgress = onDismissDragProgress,
    )
}

@Composable
private fun DownloadsModalHost(
    serverSessionViewModel: ServerSessionViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    listState: LazyListState,
) {
    val activeServerId by serverSessionViewModel.activeServerId.collectAsStateWithLifecycle()
    val downloads by downloadsViewModel.downloads.collectAsStateWithLifecycle()
    val storageStats by downloadsViewModel.storageStats.collectAsStateWithLifecycle()
    val playbackSettings by uiSettingsViewModel.playbackSettings.collectAsStateWithLifecycle()

    DownloadsScreen(
        activeServerId = activeServerId,
        downloads = downloads,
        storageStats = storageStats,
        playbackSettings = playbackSettings,
        onBack = {
            navState.openModal(
                target = navState.downloadsReturnTarget,
                forward = false,
                onRefreshStorageStats = downloadsViewModel::refreshStorageStats,
            )
        },
        onSetOfflineMode = downloadsViewModel::setOfflineMode,
        onSetWifiOnlyDownloads = downloadsViewModel::setWifiOnlyDownloads,
        onSetOfflineQuality = downloadsViewModel::setOfflineDownloadQuality,
        onUpdateCacheQuotaMb = downloadsViewModel::updateStreamCacheQuotaMb,
        onClearStreamCache = downloadsViewModel::clearStreamCache,
        onPauseDownload = downloadsViewModel::pauseDownload,
        onResumeDownload = downloadsViewModel::resumeDownload,
        onRetryDownload = downloadsViewModel::retryDownload,
        onDeleteDownload = downloadsViewModel::deleteDownload,
        onDeleteAllDownloads = downloadsViewModel::deleteAllDownloads,
        listState = listState,
    )
}

@Composable
private fun ServersModalHost(
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navState: AppShellNavigationState,
    listState: LazyListState,
    confirmedLocalFolderRemoval: ConfirmedLocalFolderRemoval?,
) {
    val servers by serverSessionViewModel.servers.collectAsStateWithLifecycle()
    val activeServerId by serverSessionViewModel.activeServerId.collectAsStateWithLifecycle()
    val formState by serverSessionViewModel.formState.collectAsStateWithLifecycle()
    val routeRuntimeStates by serverSessionViewModel.routeRuntimeStates.collectAsStateWithLifecycle()
    val probingServerIds by serverSessionViewModel.probingServerIds.collectAsStateWithLifecycle()
    val isRefreshing by libraryBrowseViewModel.isRefreshing.collectAsStateWithLifecycle()
    val pluginViewModel: PluginSourceViewModel = viewModel()
    val (triggerBackupImport, backupStatusContent) = rememberBackupImportTrigger()

    val handleSaveOutcome: (ServerSaveOutcome, () -> Unit) -> Unit = { outcome, onDoneInScreen ->
        if (outcome.needsLibraryRefresh) {
            libraryBrowseViewModel.refreshActiveLibrary()
        }
        if (outcome.shouldCloseModal) {
            navState.closeModal()
        } else {
            onDoneInScreen()
        }
    }

    ServerManagementScreen(
        servers = servers,
        activeServerId = activeServerId,
        formState = formState,
        onBack = {
            navState.openModal(
                target = navState.serversReturnTarget,
                forward = false,
            )
        },
        onSubmitDraft = { draft, musicFolder, activateImmediately, onDoneInScreen ->
            serverSessionViewModel.submitServerDraft(
                draft = draft,
                musicFolder = musicFolder,
                activateImmediately = activateImmediately,
            ) { outcome ->
                handleSaveOutcome(outcome, onDoneInScreen)
            }
        },
        onConfirmTofuCert = { onDoneInScreen ->
            serverSessionViewModel.confirmPendingTofuCert { outcome ->
                handleSaveOutcome(outcome, onDoneInScreen)
            }
        },
        onDismissTofuCert = serverSessionViewModel::dismissPendingTofuCert,
        onTestDraft = serverSessionViewModel::testServerDraft,
        onClearForm = serverSessionViewModel::clearServerForm,
        onFormInputChanged = serverSessionViewModel::onServerFormInputChanged,
        onLoadMusicFolders = serverSessionViewModel::loadServerMusicFolders,
        onSelectServer = { serverId ->
            serverSessionViewModel.selectServer(serverId)
            navState.closeModal()
        },
        onDeleteServer = serverSessionViewModel::deleteServer,
        onSelectLocalFolder = { folderUri, existingId ->
            serverSessionViewModel.addOrUpdateLocalFolder(
                folderUri = folderUri,
                existingId = existingId,
            ) {
                navState.closeModal()
            }
        },
        onAppendLocalFolder = { folderUri, targetId ->
            serverSessionViewModel.appendLocalFolder(
                folderUri = folderUri,
                targetServerId = targetId,
            )
        },
        onRescanLocalFolder = { server ->
            libraryBrowseViewModel.rescanLocalFolder(server)
        },
        listState = listState,
        routeRuntimeStates = routeRuntimeStates,
        probingServerIds = probingServerIds,
        onUpdateRouteSelection = serverSessionViewModel::updateServerRouteSelection,
        onProbeServerEndpoints = serverSessionViewModel::probeServerEndpoints,
        onProbeDraftEndpoints = serverSessionViewModel::probeDraftEndpoints,
        onPromptEndpointTofu = serverSessionViewModel::promptEndpointTofuConfirmation,
        onRequestServerRemoval = serverSessionViewModel::requestServerRemoval,
        localFoldersProvider = { targetId ->
            val flow = remember(serverSessionViewModel, targetId) {
                serverSessionViewModel.observeLocalFolders(targetId)
            }
            flow.collectAsStateWithLifecycle(initialValue = persistentListOf()).value
        },
        isLocalScanning = isRefreshing,
        onToggleLocalFolderEnabled = { targetId, uri, enabled ->
            serverSessionViewModel.setLocalFolderEnabled(uri, enabled, targetServerId = targetId)
        },
        onRemoveLocalFolder = { targetId, uri ->
            serverSessionViewModel.removeLocalFolder(uri, targetServerId = targetId)
        },
        confirmedLocalFolderRemoval = confirmedLocalFolderRemoval,
        onImportBackup = triggerBackupImport,
        backupStatusContent = backupStatusContent,
        onSetBackgroundCatalogSyncEnabled = serverSessionViewModel::setBackgroundCatalogSyncEnabled,
        pluginViewModel = pluginViewModel,
        onPluginAuthChanged = { pluginServerId ->
            if (pluginServerId == activeServerId) {
                libraryBrowseViewModel.refreshActiveLibrary()
            }
        },
    )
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
) {
    val amColors = AmTheme.colors
    val contextMenu = LocalAmContextMenuState.current
    val miniSnapshot by libraryBrowseViewModel.miniPlayerSnapshot.collectAsStateWithLifecycle()
    val currentMiniPlayerData = remember(miniSnapshot) { miniSnapshot?.toMiniPlayerUiData() }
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

    PlayerSheetOverlay(
        sheetState = playerSheetState,
        enabled = activeServerId != null && miniSnapshot != null,
        sharedCoverRequest = miniSnapshot?.let { snap ->
            snap.coverArtId?.takeUnless(String::isBlank)?.let { coverId ->
                SubsonicCoverRequest(snap.serverId, coverId, CoverArtTier.ORIGINAL, snap.coverAlbum)
            }
        },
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
        )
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
) {
    val playbackState by libraryBrowseViewModel.nowPlayingPlaybackState.collectAsStateWithLifecycle()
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

    val transportActions = remember(libraryBrowseViewModel) {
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
            onDismissError = libraryBrowseViewModel::clearPlaybackError,
        )
    }
    val queueActions = remember(libraryBrowseViewModel, songActions) {
        NowPlayingQueueActions(
            onToggleFavoriteSong = songActions::toggleStar,
            onPlayNextSong = songActions::playNext,
            onPlayLaterSong = songActions::playLater,
            onSkipToQueueIndex = libraryBrowseViewModel::skipToQueueIndex,
            onRemoveQueueItem = libraryBrowseViewModel::removeQueueItem,
            onMoveQueueItem = libraryBrowseViewModel::moveQueueItem,
            onPlayHistorySong = { song ->
                if (libraryBrowseViewModel.nowPlayingPlaybackState.value.queueSnapshot.items.isNotEmpty()) {
                    libraryBrowseViewModel.playNext(song)
                    libraryBrowseViewModel.skipToNext()
                } else {
                    libraryBrowseViewModel.playSongs(listOf(song), startIndex = 0)
                }
            },
        )
    }
    val lyricsActions = remember(lyricsViewModel) {
        NowPlayingLyricsActions(
            onToggleTranslation = lyricsViewModel::toggleTranslation,
            onToggleRomanization = lyricsViewModel::toggleRomanization,
            onAdjustOffsetMs = lyricsViewModel::adjustOffsetMs,
            onResetOffsetMs = lyricsViewModel::resetOffsetMs,
            onRetryFetch = lyricsViewModel::refreshLyrics,
            onPanelVisibleChanged = lyricsViewModel::setLyricsPanelVisible,
        )
    }
    val audioActions = remember(uiSettingsViewModel, downloadsViewModel) {
        NowPlayingAudioActions(
            onUpdateCrossfadeDurationSec = uiSettingsViewModel::updateCrossfadeDurationSec,
            onStartSleepTimer = downloadsViewModel::startSleepTimer,
            onStartSleepTimerEndOfTrack = downloadsViewModel::startSleepTimerEndOfTrack,
            onCancelSleepTimer = downloadsViewModel::cancelSleepTimer,
            onSetPlaybackSpeed = downloadsViewModel::setPlaybackSpeed,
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
        )
    }
    val navigationActions = remember(activeServerId, libraryBrowseViewModel, navigator, songActions) {
        NowPlayingNavigationActions(
            onGoToAlbum = { srv, albumId ->
                if (activeServerId == srv) {
                    navigator.openPreparedAlbum(srv, albumId)
                }
            },
            onGoToArtists = { srv, refs ->
                if (activeServerId == srv) {
                    navigator.openPreparedArtists(srv, refs)
                }
            },
            onGoToPodcast = { srv, podcastId, fallbackPodcast ->
                if (activeServerId == srv) {
                    navigator.openPreparedPodcast(srv, podcastId, fallbackPodcast)
                }
            },
            onPrepareGoToAlbum = { srv, albumId, fallbackSummary ->
                if (activeServerId == srv) {
                    libraryBrowseViewModel.prepareAlbumById(
                        serverId = srv,
                        albumId = albumId,
                        fallbackSummary = fallbackSummary,
                    )
                }
            },
            onPrepareGoToArtists = { srv, refs ->
                if (activeServerId == srv && refs.size == 1) {
                    libraryBrowseViewModel.prepareArtistByRef(srv, refs.first())
                }
            },
            onPrepareGoToPodcast = { srv, podcastId, fallbackPodcast ->
                if (activeServerId == srv) {
                    libraryBrowseViewModel.preparePodcastById(
                        serverId = srv,
                        podcastId = podcastId,
                        fallbackPodcast = fallbackPodcast,
                    )
                }
            },
            onShowMediaInfo = songActions::showMediaInfo,
            onDownloadSong = songActions::downloadSong,
        )
    }
    val morphCallbacks = remember(libraryBrowseViewModel, morphAnchors) {
        NowPlayingMorphCallbacks(
            onHeroArtworkBoundsChanged = { bounds ->
                val currentCover = libraryBrowseViewModel.nowPlayingPlaybackState.value.currentSong?.let { song ->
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

    NowPlayingFullScreen(
        playbackState = playbackState,
        playbackSettings = playbackSettings,
        lyricsState = lyricsState,
        positionProvider = positionProvider,
        positionSource = positionSource,
        recentHistory = recentHistory,
        ambient = nowPlayingAmbient,
        downloadedSongIds = downloadedSongIds,
        expandProgress = expandProgress,
        isExpanded = isExpanded,
        isMorphSettled = playerSheetState.isSettledExpanded,
        isWideLayout = isWideLayout,
        onCollapse = {
            contextMenu?.dismissImmediately()
            playerSheetState.collapse()
        },
        transportActions = transportActions,
        queueActions = queueActions,
        lyricsActions = lyricsActions,
        audioActions = audioActions,
        navigationActions = navigationActions,
        morphCallbacks = morphCallbacks,
        openQueueRequestEpoch = morphAnchors.openQueueRequestEpoch,
        hasActiveSleepTimer = hasActiveSleepTimer,
        sleepTimerSource = sleepTimerSource,
        eqState = eqState,
        nowPlayingBadgeMode = nowPlayingBadgeMode,
    )
}

/**
 * Isolates global MediaInfo and MultiArtistPicker dialog subscriptions away from the root shell.
 */
@Composable
internal fun AppShellGlobalDialogsHost(
    activeServerId: ServerId?,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navState: AppShellNavigationState,
    albumZoomController: AlbumZoomController? = null,
) {
    val mediaInfoSong by libraryBrowseViewModel.mediaInfoSong.collectAsStateWithLifecycle()
    val artistPickerTargets by libraryBrowseViewModel.artistPickerTargets.collectAsStateWithLifecycle()

    var lastMediaInfoSong by remember { mutableStateOf<com.amplayer.navidrome.core.model.Song?>(null) }
    if (mediaInfoSong != null) {
        lastMediaInfoSong = mediaInfoSong
    }
    lastMediaInfoSong?.let { song ->
        MediaInfoDialog(
            song = song,
            visible = mediaInfoSong != null,
            onDismiss = libraryBrowseViewModel::dismissMediaInfo,
        )
    }

    val showArtistPicker = artistPickerTargets.isNotEmpty() && activeServerId != null
    var lastArtistPickerTargets by remember {
        mutableStateOf<kotlinx.collections.immutable.ImmutableList<com.amplayer.navidrome.core.model.ArtistRef>>(
            persistentListOf(),
        )
    }
    var lastArtistPickerServerId by remember { mutableStateOf<ServerId?>(null) }
    if (showArtistPicker) {
        lastArtistPickerTargets = artistPickerTargets
        lastArtistPickerServerId = activeServerId
    }
    val pickerServerId = lastArtistPickerServerId
    if (lastArtistPickerTargets.isNotEmpty() && pickerServerId != null) {
        val syncRoute = remember(libraryBrowseViewModel) {
            { route: BrowseRoute -> syncBrowseViewModelToRoute(libraryBrowseViewModel, route) }
        }
        MultiArtistPickerDialog(
            artists = lastArtistPickerTargets,
            visible = showArtistPicker,
            onSelectArtist = { ref ->
                navigateToArtistPreservingZoom(
                    serverId = pickerServerId,
                    ref = ref,
                    navState = navState,
                    albumZoomController = albumZoomController,
                    onEnsureAlbumPrepared = libraryBrowseViewModel::ensureAlbumPrepared,
                    onOpenArtistByRef = libraryBrowseViewModel::openArtistByRef,
                    onSyncRoute = syncRoute,
                )
            },
            onDismiss = libraryBrowseViewModel::dismissArtistPicker,
        )
    }
}

/**
 * Isolates Context Menu back-button handling so opening/closing any context menu never
 * recomposes the root `AppleMusicAppShell`, while registering last for top BackHandler priority.
 */
@Composable
internal fun AppShellContextMenuBackHandler(
    contextMenuState: AmContextMenuState,
) {
    BackHandler(enabled = contextMenuState.isVisible) {
        contextMenuState.dismiss()
    }
}
