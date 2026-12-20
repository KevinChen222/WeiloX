package com.amplayer.navidrome.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmDockSearchConfig
import com.amplayer.navidrome.core.designsystem.components.AmSplitGlassBottomDock
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.components.computeDockSearchImeLiftPx
import com.amplayer.navidrome.core.designsystem.components.resolveEffectiveDockNavigationBarBottom
import com.amplayer.navidrome.core.designsystem.components.resolveEffectiveDockNavigationBarBottomPx
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidmenu.LocalLiquidMenuDragSession
import com.amplayer.navidrome.core.miniplayer.MiniPlayerBar
import com.amplayer.navidrome.core.miniplayer.MiniPlayerLongPressMenuCallbacks
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.PlayerMorphAnchorState
import com.amplayer.navidrome.ui.navigation.TabTapAction
import com.amplayer.navidrome.ui.navigation.rememberBrowseNavigator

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
    val toastController = LocalWeiloToastController.current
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
        toastController,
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
                        libraryBrowseViewModel.shareSong(context, target, toastController)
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
    uiSettingsViewModel: UiSettingsViewModel,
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
    val primaryTabs by uiSettingsViewModel.bottomBarPrimaryTabs.collectAsStateWithLifecycle()
    val currentMiniPlayerData = remember(miniSnapshot) { miniSnapshot?.toMiniPlayerUiData() }

    LaunchedEffect(primaryTabs) {
        navState.ensureValidSelectedTab(primaryTabs)
    }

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
    val dockBackdropScrollSignal = LocalAmDockBackdropScrollSignal.current
    var wasSearchImeOpen by remember { mutableStateOf(false) }
    LaunchedEffect(isSearchImeOpen, dockBackdropScrollSignal) {
        if (wasSearchImeOpen && !isSearchImeOpen) {
            focusManager.clearFocus(force = false)
            dockBackdropScrollSignal?.requestSettledSample()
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
        primaryTabs = primaryTabs,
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
