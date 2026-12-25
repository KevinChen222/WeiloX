package com.amplayer.navidrome.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.compose.collectAsLazyPagingItems
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.local.LocalFolderNavLocation
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.AlbumZoomTarget
import com.amplayer.navidrome.ui.navigation.AlbumZoomTransitionHost
import com.amplayer.navidrome.ui.navigation.AnchorCardRegistry
import com.amplayer.navidrome.ui.navigation.AnchorCardTransitionSpec
import com.amplayer.navidrome.ui.navigation.AnchorPredictiveBackState
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomPodcastOpener
import com.amplayer.navidrome.ui.navigation.LocalAnchorCardRegistry
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandActiveDestinationKey
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandParentRoute
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.MochiCardExpandFlightMemory
import com.amplayer.navidrome.ui.navigation.MochiCardExpandHostConfig
import com.amplayer.navidrome.ui.navigation.MochiCardExpandKey
import com.amplayer.navidrome.ui.navigation.MochiCardPredictiveBackHandler
import com.amplayer.navidrome.ui.navigation.MochiCardPredictiveBackState
import com.amplayer.navidrome.ui.navigation.NavStackEntry
import com.amplayer.navidrome.ui.navigation.PredictiveBackPolicy
import com.amplayer.navidrome.ui.navigation.anchorCardKeyForBrowseRoute
import com.amplayer.navidrome.ui.navigation.computeAlbumZoomUnderlayBlurDp
import com.amplayer.navidrome.ui.navigation.computeAlbumZoomUnderlayScale
import com.amplayer.navidrome.ui.navigation.mochiCardExpandKeyForBrowseRoute
import com.amplayer.navidrome.ui.navigation.shouldFreezeBrowseBackdropDuringCloseTail
import com.amplayer.navidrome.ui.navigation.rememberBrowseDetailScrollStates
import com.amplayer.navidrome.ui.navigation.rememberBrowseNavigator
import com.amplayer.navidrome.ui.navigation.rememberBrowseScrollAnchor
import com.amplayer.navidrome.ui.plugin.PluginActiveAuthSheetHost
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.shell.AlbumDetailRouteHost
import com.amplayer.navidrome.ui.shell.ArtistDetailRouteHost
import com.amplayer.navidrome.ui.shell.LibrarySubRouteHost
import com.amplayer.navidrome.ui.shell.LibraryTabHost
import com.amplayer.navidrome.ui.shell.ListenNowTabHost
import com.amplayer.navidrome.ui.shell.LocalPluginAuthLauncher
import com.amplayer.navidrome.ui.shell.PinnedLibraryTabHost
import com.amplayer.navidrome.ui.shell.PlaylistDetailRouteHost
import com.amplayer.navidrome.ui.shell.PluginAuthLauncher
import com.amplayer.navidrome.ui.shell.PodcastDetailRouteHost
import com.amplayer.navidrome.ui.shell.SearchTabHost
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import kotlin.math.abs
import dagger.hilt.components.SingletonComponent
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.effect.content.mochiBlur
import ui.feice.mochi.navigation.LocalMochiPredictiveBack

private class BrowseAnchorRegistryHolder {
    var registry: AnchorCardRegistry? by mutableStateOf(null)
}

/**
 * Layer 0 main browse stage. Keeps onboarding vs signed-in route subscriptions strictly scoped
 * inside their respective child hosts so tab/route/search/download updates never recompose the
 * root `AppleMusicAppShell`, Bottom Dock, Modals, or Player Sheet.
 */
@Composable
internal fun AppShellBrowseHost(
    activeServerId: ServerId?,
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController,
    contextMenuState: AmContextMenuState,
    liquidBackdrop: LiquidBackdrop,
    isOccludedByModal: Boolean = false,
) {
    val scrollSignal = LocalAmDockBackdropScrollSignal.current
    val browseScope = rememberCoroutineScope()
    val nestedScrollKey = remember { Any() }
    val density = LocalDensity.current
    val anchorRegistryHolder = remember { BrowseAnchorRegistryHolder() }
    val mochiCardExpandRegistry = LocalMochiCardExpandRegistry.current
    val isSessionReady by serverSessionViewModel.isSessionReady.collectAsStateWithLifecycle()
    var isLayer0UserScrolling by remember { mutableStateOf(false) }

    val browseNestedScrollConnection = remember(scrollSignal, browseScope, nestedScrollKey) {
        var idleWatcherJob: Job? = null
        var lastScrollNanos = 0L
        var markedActive = false
        val idleTimeoutNanos = 80_000_000L
        fun markScrollingActive() {
            lastScrollNanos = System.nanoTime()
            if (!markedActive) {
                markedActive = true
                isLayer0UserScrolling = true
                scrollSignal?.setSourceScrolling(nestedScrollKey, true)
            }
            if (idleWatcherJob?.isActive != true) {
                idleWatcherJob = browseScope.launch {
                    while (true) {
                        val elapsedNanos = System.nanoTime() - lastScrollNanos
                        val remainingMs = (idleTimeoutNanos - elapsedNanos) / 1_000_000L
                        if (remainingMs <= 0L) break
                        delay(remainingMs.coerceAtLeast(16L))
                    }
                    markedActive = false
                    isLayer0UserScrolling = false
                    scrollSignal?.setSourceScrolling(nestedScrollKey, false)
                    idleWatcherJob = null
                }
            }
        }
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (isVerticalNestedScroll(consumed = Offset.Zero, available = available)) {
                    markScrollingActive()
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (isVerticalNestedScroll(consumed = consumed, available = available)) {
                    markScrollingActive()
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                idleWatcherJob?.cancel()
                idleWatcherJob = null
                if (markedActive) {
                    markedActive = false
                    isLayer0UserScrolling = false
                    scrollSignal?.setSourceScrolling(nestedScrollKey, false)
                }
                return Velocity.Zero
            }
        }
    }

    DisposableEffect(scrollSignal, nestedScrollKey) {
        onDispose {
            isLayer0UserScrolling = false
            scrollSignal?.clearSource(nestedScrollKey)
        }
    }

    val dockExclusionHeightPx = with(density) { 176.dp.toPx() }
    val freezeBrowseBackdrop = remember(
        contextMenuState,
        albumZoomController,
        anchorRegistryHolder,
        mochiCardExpandRegistry,
        dockExclusionHeightPx,
    ) {
        {
            if (contextMenuState.isOverlayActive) {
                true
            } else if (isLayer0UserScrolling) {
                false
            } else {
                val isAlbumClosing = albumZoomController.phase == JellyZoomPhase.CLOSING &&
                    albumZoomController.retiringFlights.isEmpty()
                val freezeForAlbum = if (isAlbumClosing) {
                    val anchor = albumZoomController.activeAnchor
                    val targetBottomInHostPx = if (anchor != null) {
                        albumZoomController.resolvedAnchorBoundsInRoot(anchor).bottom -
                            albumZoomController.hostOriginInRoot.y
                    } else {
                        Float.NaN
                    }
                    shouldFreezeBrowseBackdropDuringCloseTail(
                        isClosing = true,
                        closeProgress = albumZoomController.effectiveVisualProgress,
                        isUserScrolling = false,
                        targetBottomInHostPx = targetBottomInHostPx,
                        viewportHeightPx = albumZoomController.hostViewportSize.height,
                        dockExclusionHeightPx = dockExclusionHeightPx,
                    )
                } else {
                    false
                }
                if (freezeForAlbum) {
                    true
                } else {
                    val registry = anchorRegistryHolder.registry
                    if (registry != null && registry.isActiveFlightClosing && !registry.isOffscreenDissolving) {
                        shouldFreezeBrowseBackdropDuringCloseTail(
                            isClosing = true,
                            closeProgress = registry.observeTopChromeMotionFrame(),
                            isUserScrolling = registry.hasActiveSourceScrolled(),
                            targetBottomInHostPx = registry.liveActiveAnchorHostRect?.bottom ?: Float.NaN,
                            viewportHeightPx = registry.hostViewportSize.height,
                            dockExclusionHeightPx = dockExclusionHeightPx,
                        )
                    } else if (
                        mochiCardExpandRegistry != null &&
                        mochiCardExpandRegistry.isActiveFlightClosing &&
                        !mochiCardExpandRegistry.isOffscreenDissolving
                    ) {
                        shouldFreezeBrowseBackdropDuringCloseTail(
                            isClosing = true,
                            closeProgress = mochiCardExpandRegistry.observeFlightExpandFraction(),
                            isUserScrolling = mochiCardExpandRegistry.hasActiveSourceScrolled(),
                            targetBottomInHostPx =
                                mochiCardExpandRegistry.liveSourceGeometry?.rowRectInHost?.bottom
                                    ?: Float.NaN,
                            viewportHeightPx = mochiCardExpandRegistry.hostViewportSize.height,
                            dockExclusionHeightPx = dockExclusionHeightPx,
                        )
                    } else {
                        false
                    }
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(browseNestedScrollConnection)
            // Pause full-screen Layer-0 backdrop capture while opaque Now Playing or a settled
            // Layer-1.5 modal fully occludes the browse stage; freeze offscreen recording while a
            // context menu overlay is active or during a quiet close tail above the dock so
            // sub-pixel card landing never re-records Layer 0 or re-bakes the dock blur.
            .liquidGlassSource(
                backdrop = liquidBackdrop,
                enabled = !playerSheetState.isSettledExpanded && !isOccludedByModal,
                freezeRecording = freezeBrowseBackdrop,
            )
            .background(AmTheme.colors.bgCanvas),
    ) {
        when (resolveShellSessionStage(isSessionReady = isSessionReady, activeServerId = activeServerId)) {
            ShellSessionStage.LOADING -> Box(modifier = Modifier.fillMaxSize().background(AmTheme.colors.bgCanvas))
            ShellSessionStage.ONBOARDING -> OnboardingServerHost(serverSessionViewModel, navState)
            ShellSessionStage.SIGNED_IN -> activeServerId?.let { resolvedId ->
                key(resolvedId) {
                    SignedInBrowseHost(
                        serverSessionViewModel, libraryBrowseViewModel, uiSettingsViewModel, downloadsViewModel,
                        navState, playerSheetState, albumZoomController, contextMenuState, anchorRegistryHolder,
                    )
                }
            }
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = playerSheetState.progress.coerceIn(0f, 1f)
                        val frac = AmJellyPhysics.smoothstep(((p - 0.04f) / 0.68f).coerceIn(0f, 1f))
                        alpha = frac * 0.18f
                    }
                    .background(Color.Black),
            )
        }
    }
}

@Composable
private fun OnboardingServerHost(
    serverSessionViewModel: ServerSessionViewModel,
    navState: AppShellNavigationState,
) {
    val servers by serverSessionViewModel.servers.collectAsStateWithLifecycle()
    val formState by serverSessionViewModel.formState.collectAsStateWithLifecycle()
    val pluginViewModel: PluginSourceViewModel = viewModel()

    OnboardingServerScreen(
        savedServers = servers,
        formState = formState,
        onSelectSavedServer = serverSessionViewModel::selectServer,
        onOpenLicenses = { navState.openModal(AppShellModalOverlay.LICENSES, forward = true) },
        onSelectLocalFolder = { folderUri ->
            serverSessionViewModel.addOrUpdateLocalFolder(folderUri = folderUri)
        },
        onOpenSettings = { navState.openModal(AppShellModalOverlay.SETTINGS, forward = true) },
        pluginViewModel = pluginViewModel,
    )
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface DailyRecommendationsBrowseSessionEntryPoint {
    fun serverSessionCoordinator(): ServerSessionCoordinator
}

@Composable
private fun SignedInBrowseHost(
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController,
    contextMenuState: AmContextMenuState,
    anchorRegistryHolder: BrowseAnchorRegistryHolder,
) {
    val signedInServer = serverSessionViewModel.activeServer.collectAsStateWithLifecycle().value ?: return
    val pluginAuthLauncher = remember(signedInServer.id) { PluginAuthLauncher(signedInServer.id) }
    LaunchedEffect(navState.isModalOpen) { if (navState.isModalOpen && pluginAuthLauncher.visible) pluginAuthLauncher.dismiss() }
    val dailyRecommendationsViewModel: DailyRecommendationsViewModel = viewModel()
    val celebrationEdgeGlow = LocalCelebrationEdgeGlow.current
    LaunchedEffect(dailyRecommendationsViewModel, celebrationEdgeGlow) {
        if (celebrationEdgeGlow != null) dailyRecommendationsViewModel.manualRefreshCompleted.collect { celebrationEdgeGlow.trigger() }
    }
    val dailyScope = signedInServer.dailyRecommendationsRoute()
    val localManifest = signedInServer.primaryUrl.takeIf { signedInServer.isLocalFolder }
    var previousLocalManifest by remember { mutableStateOf(localManifest) }
    val localManifestChanged = previousLocalManifest != localManifest
    val appContext = LocalContext.current.applicationContext
    val serverSession = remember(appContext) {
        EntryPointAccessors.fromApplication(appContext, DailyRecommendationsBrowseSessionEntryPoint::class.java)
            .serverSessionCoordinator()
    }
    var dailySourceSelected by remember(signedInServer.id) {
        mutableStateOf(serverSession.currentServerId()?.let { it == signedInServer.id } ?: true)
    }
    var dailyNavigationReset by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val dailyBrowseExposed = dailySourceSelected && !localManifestChanged && !navState.isModalOpen &&
        !playerSheetState.isSettledExpanded && !albumZoomController.isBlockingBackNavigation
    val dailyRouteVisible = !signedInServer.isPlugin &&
        navState.selectedTab == AmTabDestination.LISTEN_NOW && dailyBrowseExposed &&
        (navState.currentRoute == BrowseRoute.TabRoot || navState.currentRoute == dailyScope)
    if (dailyRouteVisible) {
        // One owner for both the incoming and outgoing parallax surfaces.
        LifecycleStartEffect(dailyRecommendationsViewModel) {
            dailyRecommendationsViewModel.setVisible(true)
            onStopOrDispose { dailyRecommendationsViewModel.setVisible(false) }
        }
    }

    // Remembered at the signed-in browse stage so tab switches and detail push/pop preserve exact
    // scroll offsets and cached Paging 3 items without resetting lists to index 0.
    val homeScrollStates = rememberListenNowScrollStates()
    val libraryListState = rememberLazyListState()
    val libraryRootScrollAnchor = rememberBrowseScrollAnchor()
    val librarySubScrollStates = rememberLibrarySubPageScrollStates()
    val downloadsTabListState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    val detailScrollStates = rememberBrowseDetailScrollStates()
    var hasVisitedAllAlbums by remember(signedInServer.id) { mutableStateOf(false) }
    if (!hasVisitedAllAlbums &&
        !signedInServer.isPlugin &&
        (
            navState.selectedTab == AmTabDestination.ALBUMS ||
                navState.backStack.any { (it.route as? BrowseRoute.LibrarySub)?.page == LibrarySubPage.ALL_ALBUMS }
            )
    ) {
        hasVisitedAllAlbums = true
    }
    val pagedRecentlyAddedAlbums = if (signedInServer.isPlugin) {
        null
    } else {
        libraryBrowseViewModel.pagedRecentlyAddedAlbums.collectAsLazyPagingItems()
    }
    val pagedAlbums = if (signedInServer.isPlugin || !hasVisitedAllAlbums) {
        null
    } else {
        libraryBrowseViewModel.pagedAlbums.collectAsLazyPagingItems()
    }

    val mochiCardExpandRegistry = LocalMochiCardExpandRegistry.current
    DisposableEffect(mochiCardExpandRegistry, signedInServer.id) {
        onDispose {
            mochiCardExpandRegistry?.clearFlight(clearAllRetained = true)
        }
    }
    val activeBackStackIds = navState.backStack.mapTo(HashSet()) { it.id }
    val activeBackStackRoutes = navState.backStack.mapTo(HashSet()) { it.route }
    val previousEntryIdRef = remember { mutableStateOf<Long?>(null) }
    val currentEntryId = navState.currentEntry.id
    LaunchedEffect(activeBackStackIds, currentEntryId) {
        detailScrollStates.retainEntries(
            activeEntryIds = activeBackStackIds,
            protectedEntryId = previousEntryIdRef.value,
        )
        librarySubScrollStates.retainEntries(
            activeEntryIds = activeBackStackIds,
            protectedEntryId = previousEntryIdRef.value,
        )
        mochiCardExpandRegistry?.pruneRetainedOutsideRoutes(activeBackStackRoutes)
        previousEntryIdRef.value = currentEntryId
    }

    val syncViewModelToRoute = remember(libraryBrowseViewModel) {
        { route: BrowseRoute ->
            syncBrowseViewModelToRoute(libraryBrowseViewModel, route)
        }
    }
    val navigator = rememberBrowseNavigator(
        libraryBrowseViewModel = libraryBrowseViewModel,
        navState = navState,
        albumZoomController = albumZoomController,
    )

    val openAlbumWithZoom = remember(libraryBrowseViewModel, albumZoomController) {
        { album: Album, anchor: AlbumZoomAnchor ->
            libraryBrowseViewModel.openAlbum(album)
            albumZoomController.open(album = album, anchor = anchor)
        }
    }

    val openPodcastWithZoom = remember(libraryBrowseViewModel, albumZoomController, signedInServer.id) {
        { podcast: Podcast, anchor: AlbumZoomAnchor ->
            val resolvedServerId = podcast.serverId ?: signedInServer.id
            val normalizedPodcast = if (podcast.serverId == null) {
                podcast.copy(serverId = resolvedServerId)
            } else {
                podcast
            }
            libraryBrowseViewModel.openPodcast(normalizedPodcast)
            albumZoomController.openPodcast(
                podcast = normalizedPodcast,
                anchor = anchor,
                fallbackServerId = resolvedServerId,
            )
        }
    }

    val navigateToArtistsFromZoom = remember(navState, libraryBrowseViewModel, albumZoomController, syncViewModelToRoute) {
        { serverId: ServerId, refs: ImmutableList<ArtistRef> ->
            when {
                refs.size == 1 -> {
                    navigateToArtistPreservingZoom(
                        serverId = serverId,
                        ref = refs.first(),
                        navState = navState,
                        albumZoomController = albumZoomController,
                        onEnsureAlbumPrepared = libraryBrowseViewModel::ensureAlbumPrepared,
                        onEnsurePodcastPrepared = libraryBrowseViewModel::ensurePodcastPrepared,
                        onOpenArtistByRef = libraryBrowseViewModel::openArtistByRef,
                        onSyncRoute = syncViewModelToRoute,
                    )
                }
                refs.size > 1 -> libraryBrowseViewModel.showArtistPicker(refs)
            }
        }
    }

    LaunchedEffect(navState.isModalOpen) {
        if (navState.isModalOpen && albumZoomController.phase == JellyZoomPhase.CLOSING) {
            albumZoomController.dismissImmediately()
        }
    }

    var browseStageOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var browseStageSizePx by remember { mutableStateOf(IntSize.Zero) }
    val anchorCardRegistry = remember(signedInServer.id) { AnchorCardRegistry() }
    DisposableEffect(anchorRegistryHolder, anchorCardRegistry) {
        anchorRegistryHolder.registry = anchorCardRegistry
        onDispose {
            if (anchorRegistryHolder.registry === anchorCardRegistry) {
                anchorRegistryHolder.registry = null
            }
        }
    }
    val reduceMotion = mochiReduceMotion()
    val currentSlowMotionFactor by rememberUpdatedState(LocalAmMotionConfig.current.slowMotionFactor)
    val density = LocalDensity.current
    val predictiveBackState = remember(signedInServer.id) {
        AnchorPredictiveBackState<Pair<AmTabDestination, NavStackEntry>>()
    }
    val mochiPredictiveBackState = remember(signedInServer.id) {
        MochiCardPredictiveBackState<Pair<AmTabDestination, NavStackEntry>>()
    }
    val mochiFlightMemory = remember(signedInServer.id) { MochiCardExpandFlightMemory() }
    DisposableEffect(predictiveBackState, mochiPredictiveBackState) {
        onDispose {
            predictiveBackState.clearImmediately()
            mochiPredictiveBackState.clearImmediately()
        }
    }
    val predictiveBackScope = rememberCoroutineScope()
    val currentMochiKey = mochiCardExpandKeyForBrowseRoute(navState.currentRoute)
    val currentAnchorKey = anchorCardKeyForBrowseRoute(navState.currentRoute)
    val predictiveBackEnabled = LocalMochiPredictiveBack.current
    val predictiveUnderlayEntry = navState.backStack.getOrNull(navState.backStack.lastIndex - 1)
    val canPredictiveMochiCardBack = PredictiveBackPolicy.shouldEnableMochiCardPredictiveBack(
        predictiveBackEnabled, reduceMotion, currentMochiKey != null, navState.backStack.size,
        predictiveUnderlayEntry != null,
        currentMochiKey != null && predictiveUnderlayEntry != null &&
            mochiCardExpandRegistry?.hasSourceFor(currentMochiKey, predictiveUnderlayEntry.route) == true,
        navState.isModalOpen, contextMenuState.isVisible, playerSheetState.isExpanded, albumZoomController.isBlockingBackNavigation,
    )
    val canPredictiveAnchorBack = !canPredictiveMochiCardBack && PredictiveBackPolicy.shouldEnableAnchorPredictiveBack(
        predictiveBackEnabled, reduceMotion, currentAnchorKey != null, false, navState.backStack.size,
        predictiveUnderlayEntry != null, currentAnchorKey != null && anchorCardRegistry.hasAnchor(currentAnchorKey),
        navState.isModalOpen, contextMenuState.isVisible, playerSheetState.isExpanded, albumZoomController.isBlockingBackNavigation,
    )

    LaunchedEffect(predictiveBackEnabled, navState.isModalOpen, contextMenuState.isVisible, playerSheetState.isExpanded, albumZoomController.isActive, reduceMotion) {
        if (!predictiveBackEnabled || navState.isModalOpen || contextMenuState.isVisible ||
            playerSheetState.isExpanded || albumZoomController.isActive || reduceMotion
        ) {
            if (predictiveBackState.isActive) predictiveBackState.clearImmediately()
            if (mochiPredictiveBackState.isActive) mochiPredictiveBackState.clearImmediately()
        }
    }

    LaunchedEffect(navState.selectedTab, navState.currentEntry.id, navState.currentRoute, signedInServer.id) {
        if (predictiveBackState.isActive) predictiveBackState.clearImmediately()
        if (mochiPredictiveBackState.isActive) mochiPredictiveBackState.clearImmediately()
    }

    SignedInBrowseBackHandler(
        navState, contextMenuState, playerSheetState, albumZoomController,
        navigator::popRoute, { libraryBrowseViewModel.updateSearchQuery("") },
        excludePredictiveAnchorBack = canPredictiveAnchorBack || canPredictiveMochiCardBack,
    )

    MochiCardPredictiveBackHandler(
        enabled = canPredictiveMochiCardBack,
        predictiveBackState = mochiPredictiveBackState,
        flightMemory = mochiFlightMemory,
        scope = predictiveBackScope,
        slowMotionFactor = currentSlowMotionFactor,
        resolveGestureTarget = {
            val underlayEntry = navState.backStack.getOrNull(navState.backStack.size - 2)
            currentMochiKey?.takeIf { underlayEntry != null }?.let { (navState.selectedTab to underlayEntry!!) to it }
        },
        isCurrentKeyMatching = { expected -> mochiCardExpandKeyForBrowseRoute(navState.currentRoute) == expected },
        onCommitPop = navigator::popRoute,
    )

    PredictiveBackHandler(enabled = canPredictiveAnchorBack) { events ->
        val expectedStackSize = navState.backStack.size
        val underlayEntry = navState.backStack.getOrNull(expectedStackSize - 2)
        val anchorKey = currentAnchorKey
        if (underlayEntry == null || anchorKey == null) {
            events.collect { }
            return@PredictiveBackHandler
        }
        val epoch = predictiveBackState.beginGesture(
            underlayState = navState.selectedTab to underlayEntry,
            anchorKey = anchorKey,
        )
        var startTouchY = Float.NaN
        var maxProgress = 0f
        var latestEdge = 0
        var latestDy = 0f
        try {
            events.collect { ev ->
                if (startTouchY.isNaN()) {
                    startTouchY = ev.touchY
                }
                val p = ev.progress.coerceIn(0f, 1f)
                maxProgress = maxOf(maxProgress, p)
                latestEdge = ev.swipeEdge
                latestDy = ev.touchY - startTouchY
                predictiveBackState.updateGesture(
                    progress = p,
                    swipeEdge = latestEdge,
                    dragOffsetYPx = latestDy,
                )
            }

            if (
                navState.backStack.size != expectedStackSize ||
                anchorCardKeyForBrowseRoute(navState.currentRoute) != anchorKey
            ) {
                predictiveBackState.finishCommit(epoch)
                return@PredictiveBackHandler
            }

            if (
                maxProgress > AnchorCardTransitionSpec.PREDICTIVE_COMMIT_MIN_PROGRESS &&
                browseStageSizePx.width > 0 &&
                browseStageSizePx.height > 0
            ) {
                val finalP = predictiveBackState.currentProgress.coerceIn(0f, 1f)
                val startRect = AnchorCardTransitionSpec.predictiveFloatingCardRect(
                    fullWidth = browseStageSizePx.width.toFloat(),
                    fullHeight = browseStageSizePx.height.toFloat(),
                    progress = finalP,
                    swipeEdge = latestEdge,
                    dragOffsetYPx = latestDy,
                    densityPxPerDp = density.density,
                )
                val startCornerDp =
                    AnchorCardTransitionSpec.predictiveFloatingCardCornerDp(finalP)
                val startUnderlayExpand =
                    AnchorCardTransitionSpec.predictiveUnderlayExpandFraction(finalP)
                predictiveBackState.latchCommitStart(
                    AnchorPredictiveBackState.PredictiveCommitStart(
                        key = anchorKey,
                        startRect = startRect,
                        startCornerDp = startCornerDp,
                        startUnderlayExpand = startUnderlayExpand,
                    ),
                )
            }
            predictiveBackState.finishCommit(epoch)
            navigator.popRoute()
        } catch (e: CancellationException) {
            predictiveBackState.scheduleCancelWithSpring(
                scope = predictiveBackScope,
                epoch = epoch,
                slowMotionFactor = currentSlowMotionFactor,
            )
            throw e
        }
    }

    fun discardDailyRoute(validScope: BrowseRoute.DailyRecommendations?) {
        if (navState.discardDailyRecommendations(validScope, onSyncRoute = syncViewModelToRoute)) {
            // Invalidation is a cut, not a pop: do not retain the old route as a parallax layer.
            dailyNavigationReset++
            predictiveBackState.clearImmediately()
            mochiPredictiveBackState.clearImmediately()
            albumZoomController.dismissImmediately()
        }
    }
    DisposableEffect(serverSession, signedInServer.id, navState, albumZoomController) {
        val removeListener = serverSession.registerIsolationListener { nextServerId ->
            dailySourceSelected = nextServerId == signedInServer.id
            if (!dailySourceSelected) discardDailyRoute(validScope = null)
        }
        onDispose { removeListener() }
    }
    LaunchedEffect(dailyScope, localManifest) {
        discardDailyRoute(if (localManifestChanged) null else dailyScope)
        previousLocalManifest = localManifest
    }
    val navTransitionKey = navState.selectedTab to navState.currentEntry
    val pendingOverride = navState.pendingOutgoingOverride
    val outgoingOverrideKey = if (
        pendingOverride != null &&
        pendingOverride.targetEntryId == navState.currentEntry.id
    ) {
        navState.selectedTab to pendingOverride.promotedOutgoingEntry
    } else {
        null
    }
    val isZoomPushHandoff = albumZoomController.isHandingOffToNavPush

    CompositionLocalProvider(
        LocalPluginAuthLauncher provides pluginAuthLauncher,
        LocalAnchorCardRegistry provides anchorCardRegistry,
        LocalAlbumZoomPodcastOpener provides openPodcastWithZoom,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        val pos = coords.positionInRoot()
                        browseStageOriginInRoot = pos
                        browseStageSizePx = coords.size
                        albumZoomController.underlayPivotInRoot = Offset(
                            x = pos.x + coords.size.width * 0.5f,
                            y = pos.y + coords.size.height * 0.5f,
                        )
                    }
                }
                // Opaque canvas backing so the depth-scaled Layer 0 never reveals black edges.
                .background(AmTheme.colors.bgCanvas),
        ) {
            // Layer 0 navigation host:
            // - Normally at zIndex = 0f (above closing AlbumDetail parked at -1f and its -0.5f sibling
            //   hit-stop so active Layer 0 scrolls are never cancelled when the closing overlay finishes).
            // - During zoomed Album -> Artist push handoff: elevates to zIndex = 2f with transparent
            //   outer background so incoming ArtistDetail slides directly over the live AlbumDetail.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(if (isZoomPushHandoff) 2f else 0f)
                    .graphicsLayer {
                        val albumScale = computeAlbumZoomUnderlayScale(
                            isActive = albumZoomController.isActive,
                            phase = albumZoomController.phase,
                            isHandingOffToNavPush = albumZoomController.isHandingOffToNavPush,
                            progress = albumZoomController.effectiveVisualProgress,
                            dissolveAlpha = albumZoomController.dissolveAlpha,
                            reduceMotion = reduceMotion,
                            retiringUnderlayFactor = albumZoomController.maxRetiringUnderlayFactor,
                        )
                        albumZoomController.currentUnderlayScale = albumScale
                        scaleX = albumScale
                        scaleY = albumScale
                    }
                    .mochiBlur(continuous = true, overflow = 16.dp, minDownsample = 4) {
                        computeAlbumZoomUnderlayBlurDp(
                            isActive = albumZoomController.isActive,
                            phase = albumZoomController.phase,
                            isHandingOffToNavPush = albumZoomController.isHandingOffToNavPush,
                            progress = albumZoomController.effectiveVisualProgress,
                            dissolveAlpha = albumZoomController.dissolveAlpha,
                            reduceMotion = reduceMotion,
                            retiringUnderlayFactor = albumZoomController.maxRetiringUnderlayFactor,
                        ).dp
                    },
            ) {
                key(dailyNavigationReset) {
                    IosParallaxNavHost(
                        targetState = navTransitionKey,
                        isRootSwitch = navState.lastNavWasRootSwitch,
                        isForward = navState.lastNavForward,
                        contentKey = { (tab, entry) ->
                            if (entry.route == BrowseRoute.TabRoot) {
                                "tab_${tab.name}"
                            } else {
                                "entry_${entry.id}_${entry.route}"
                            }
                        },
                        outgoingOverrideState = outgoingOverrideKey,
                        suppressOutgoingForOverride = isZoomPushHandoff,
                        onProgressProviderReady = { provider ->
                            albumZoomController.navPushProgressProvider = provider
                        },
                        onSuppressedTransitionEnded = {
                            val targetId = albumZoomController.navPushHandoffTargetEntryId
                            navState.clearPendingOutgoingOverride(targetId)
                            albumZoomController.completeNavPushHandoff(targetId)
                        },
                        mochiCardExpandConfig = MochiCardExpandHostConfig(
                            resolveSource = { outgoing, incoming, isForward ->
                                val (outTab, outEntry) = outgoing
                                val (inTab, inEntry) = incoming
                                val registry = mochiCardExpandRegistry
                                if (
                                    registry != null &&
                                    outTab == inTab &&
                                    browseStageSizePx.width > 0 &&
                                    browseStageSizePx.height > 0
                                ) {
                                    val targetRoute = if (isForward) inEntry.route else outEntry.route
                                    val parentRoute = if (isForward) outEntry.route else inEntry.route
                                    mochiCardExpandKeyForBrowseRoute(targetRoute)?.let { resolvedKey ->
                                        registry.resolveSourceInHost(
                                            key = resolvedKey,
                                            expectedParentRoute = parentRoute,
                                            hostOriginInRoot = browseStageOriginInRoot,
                                            hostWidthPx = browseStageSizePx.width.toFloat(),
                                            hostHeightPx = browseStageSizePx.height.toFloat(),
                                        )
                                    }
                                } else {
                                    null
                                }
                            },
                            predictiveBackState = mochiPredictiveBackState,
                            flightMemory = mochiFlightMemory,
                        ),
                        resolveAnchorRect = { outgoing, incoming, isForward ->
                            val (outTab, outEntry) = outgoing
                            val (inTab, inEntry) = incoming
                            val targetRoute = when {
                                outTab != inTab -> null
                                isForward -> inEntry.route
                                else -> outEntry.route
                            }
                            val key = targetRoute?.let(::anchorCardKeyForBrowseRoute)
                            if (key != null && browseStageSizePx.width > 0 && browseStageSizePx.height > 0) {
                                anchorCardRegistry.resolveInHost(
                                    key = key,
                                    hostOriginInRoot = browseStageOriginInRoot,
                                    hostWidthPx = browseStageSizePx.width.toFloat(),
                                    hostHeightPx = browseStageSizePx.height.toFloat(),
                                )
                            } else {
                                null
                            }
                        },
                        predictiveBackState = predictiveBackState,
                    ) { (renderedTab, entry) ->
                        when (val route = entry.route) {
                            BrowseRoute.TabRoot -> {
                                when (renderedTab) {
                                    AmTabDestination.LISTEN_NOW -> {
                                        ListenNowTabHost(
                                            activeServer = signedInServer,
                                            pagedAlbums = pagedRecentlyAddedAlbums,
                                            scrollStates = homeScrollStates,
                                            serverSessionViewModel = serverSessionViewModel,
                                            libraryBrowseViewModel = libraryBrowseViewModel,
                                            uiSettingsViewModel = uiSettingsViewModel,
                                            downloadsViewModel = downloadsViewModel,
                                            navState = navState,
                                            navigator = navigator,
                                            onOpenAlbumWithZoom = openAlbumWithZoom,
                                            dailyRecommendationsViewModel = dailyRecommendationsViewModel,
                                            dailyCardExposed = dailyRouteVisible && navState.currentRoute == BrowseRoute.TabRoot,
                                            dailyScopeChanging = !dailySourceSelected || localManifestChanged,
                                        )
                                    }

                                    AmTabDestination.LIBRARY -> {
                                        CompositionLocalProvider(
                                            LocalMochiCardExpandParentRoute provides BrowseRoute.TabRoot,
                                        ) {
                                            LibraryTabHost(
                                                activeServer = signedInServer,
                                                pagedAlbums = pagedRecentlyAddedAlbums,
                                                listState = libraryListState,
                                                scrollAnchor = libraryRootScrollAnchor,
                                                serverSessionViewModel = serverSessionViewModel,
                                                libraryBrowseViewModel = libraryBrowseViewModel,
                                                uiSettingsViewModel = uiSettingsViewModel,
                                                downloadsViewModel = downloadsViewModel,
                                                navState = navState,
                                                navigator = navigator,
                                                onOpenAlbumWithZoom = openAlbumWithZoom,
                                            )
                                        }
                                    }

                                    AmTabDestination.SEARCH -> {
                                        CompositionLocalProvider(
                                            LocalMochiCardExpandParentRoute provides BrowseRoute.TabRoot,
                                        ) {
                                            SearchTabHost(
                                                activeServer = signedInServer,
                                                listState = searchListState,
                                                libraryBrowseViewModel = libraryBrowseViewModel,
                                                uiSettingsViewModel = uiSettingsViewModel,
                                                downloadsViewModel = downloadsViewModel,
                                                navState = navState,
                                                navigator = navigator,
                                            )
                                        }
                                    }

                                    else -> {
                                        CompositionLocalProvider(
                                            LocalMochiCardExpandParentRoute provides BrowseRoute.TabRoot,
                                        ) {
                                            PinnedLibraryTabHost(
                                                tab = renderedTab,
                                                activeServer = signedInServer,
                                                pagedAlbums = pagedAlbums,
                                                scrollStates = librarySubScrollStates,
                                                downloadsListState = downloadsTabListState,
                                                serverSessionViewModel = serverSessionViewModel,
                                                libraryBrowseViewModel = libraryBrowseViewModel,
                                                uiSettingsViewModel = uiSettingsViewModel,
                                                downloadsViewModel = downloadsViewModel,
                                                navState = navState,
                                                navigator = navigator,
                                                onOpenAlbumWithZoom = openAlbumWithZoom,
                                            )
                                        }
                                    }
                                }
                            }

                            is BrowseRoute.LibrarySub -> {
                                LibrarySubRouteHost(
                                    subPage = route.page,
                                    entryId = entry.id,
                                    activeServer = signedInServer,
                                    pagedAlbums = pagedAlbums,
                                    scrollStates = librarySubScrollStates,
                                    serverSessionViewModel = serverSessionViewModel,
                                    libraryBrowseViewModel = libraryBrowseViewModel,
                                    uiSettingsViewModel = uiSettingsViewModel,
                                    navState = navState,
                                    navigator = navigator,
                                    onOpenAlbumWithZoom = openAlbumWithZoom,
                                )
                            }

                            is BrowseRoute.DailyRecommendations -> {
                                if (route == dailyScope && dailySourceSelected && !localManifestChanged) {
                                    val isCurrentDetail = {
                                        dailySourceSelected && navState.currentEntry.id == entry.id &&
                                            navState.selectedTab == AmTabDestination.LISTEN_NOW && !navState.isModalOpen &&
                                            !playerSheetState.isSettledExpanded && !albumZoomController.isBlockingBackNavigation &&
                                            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                                            serverSessionViewModel.activeServer.value?.let { current ->
                                                current.dailyRecommendationsRoute() == route &&
                                                    current.primaryUrl.takeIf { current.isLocalFolder } == localManifest
                                            } == true
                                    }
                                    val openDailyAlbum: (ServerId, String, String?, AlbumZoomAnchor?) -> Unit = { serverId, albumId, coverArtId, anchor ->
                                        val album = if (anchor != null && coverArtId != null) {
                                            libraryBrowseViewModel.observeAlbumRouteState(serverId, albumId).value.summary
                                        } else null
                                        if (album != null && album.serverId == serverId && album.id == albumId &&
                                            album.coverArtId == coverArtId && anchor != null
                                        ) {
                                            openAlbumWithZoom(album, anchor)
                                        } else {
                                            navigator.openAlbumById(serverId, albumId)
                                        }
                                    }
                                    if (signedInServer.isPlugin) {
                                        val pluginLibrary by libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle()
                                        PluginDailyRecommendationsRouteHost(
                                            activeServer = signedInServer,
                                            pluginLibrary = pluginLibrary,
                                            libraryBrowseViewModel = libraryBrowseViewModel,
                                            listState = detailScrollStates.listStateFor(entry.id),
                                            isExposed = dailyBrowseExposed && navState.selectedTab == AmTabDestination.LISTEN_NOW &&
                                                navState.currentEntry.id == entry.id,
                                            onBack = { if (isCurrentDetail()) navigator.popRoute() },
                                            onOpenAlbum = openDailyAlbum,
                                            onScrollMinimizedChanged = navState::updateDockMinimized,
                                            onOpenPluginAuth = { tab ->
                                                pluginAuthLauncher.open(
                                                    initialTab = tab,
                                                    serverId = signedInServer.id,
                                                    onAuthChanged = libraryBrowseViewModel::refreshPluginDailyRecommendations,
                                                )
                                            },
                                        )
                                    } else {
                                        val offlineMode by uiSettingsViewModel.offlineMode.collectAsStateWithLifecycle()
                                        DailyRecommendationsRouteHost(
                                            activeServer = signedInServer,
                                            route = route,
                                            dailyViewModel = dailyRecommendationsViewModel,
                                            libraryBrowseViewModel = libraryBrowseViewModel,
                                            offlineMode = offlineMode,
                                            listState = detailScrollStates.listStateFor(entry.id),
                                            isCurrentDetail = isCurrentDetail,
                                            isExposed = dailyRouteVisible && navState.currentEntry.id == entry.id,
                                            onBack = { if (isCurrentDetail()) navigator.popRoute() },
                                            onOpenAlbum = openDailyAlbum,
                                            onScrollMinimizedChanged = navState::updateDockMinimized,
                                        )
                                    }
                                }
                            }

                            is BrowseRoute.AlbumDetail -> {
                                AlbumDetailRouteHost(
                                    serverId = route.serverId,
                                    albumId = route.albumId,
                                    libraryBrowseViewModel = libraryBrowseViewModel,
                                    uiSettingsViewModel = uiSettingsViewModel,
                                    downloadsViewModel = downloadsViewModel,
                                    navState = navState,
                                    onBack = navigator::popRoute,
                                    onGoToArtists = navigator::openArtists,
                                )
                            }

                            is BrowseRoute.ArtistDetail -> CompositionLocalProvider(
                                LocalMochiCardExpandActiveDestinationKey provides MochiCardExpandKey.ArtistRow(
                                    route.serverId,
                                    route.artistId,
                                ),
                            ) {
                                ArtistDetailRouteHost(
                                    entryId = entry.id,
                                    serverId = route.serverId,
                                    artistId = route.artistId,
                                    detailScrollStates = detailScrollStates,
                                    libraryBrowseViewModel = libraryBrowseViewModel,
                                    uiSettingsViewModel = uiSettingsViewModel,
                                    navState = navState, playerSheetState = playerSheetState,
                                    navigator = navigator,
                                    onOpenAlbumWithZoom = openAlbumWithZoom,
                                )
                            }

                            is BrowseRoute.PlaylistDetail -> CompositionLocalProvider(
                                LocalMochiCardExpandActiveDestinationKey provides MochiCardExpandKey.PlaylistRow(
                                    route.serverId,
                                    route.playlistId,
                                ),
                            ) {
                                PlaylistDetailRouteHost(
                                    entryId = entry.id,
                                    serverId = route.serverId,
                                    playlistId = route.playlistId,
                                    detailScrollStates = detailScrollStates,
                                    libraryBrowseViewModel = libraryBrowseViewModel,
                                    uiSettingsViewModel = uiSettingsViewModel,
                                    downloadsViewModel = downloadsViewModel,
                                    navState = navState,
                                    navigator = navigator,
                                )
                            }

                            is BrowseRoute.PodcastDetail -> {
                                PodcastDetailRouteHost(
                                    entryId = entry.id,
                                    serverId = route.serverId,
                                    podcastId = route.podcastId,
                                    detailScrollStates = detailScrollStates,
                                    libraryBrowseViewModel = libraryBrowseViewModel,
                                    navState = navState,
                                    navigator = navigator,
                                )
                            }
                        }
                    }
                }
            }

            // Shared-element Album Zoom layers mounted beneath AppShellBottomDockHost.
            AlbumZoomTransitionHost(
                controller = albumZoomController,
                hostOriginInRoot = browseStageOriginInRoot,
            ) { zoomedTarget, isZoomTransitioning, hideHeroArtworkProvider, hideHeroShadowProvider, topChromeAlphaProvider, onHeroLocalBounds ->
                when (zoomedTarget) {
                    is AlbumZoomTarget.AlbumTarget -> {
                        val zoomedAlbum = zoomedTarget.album
                        AlbumDetailRouteHost(
                            serverId = zoomedAlbum.serverId,
                            albumId = zoomedAlbum.id,
                            libraryBrowseViewModel = libraryBrowseViewModel,
                            uiSettingsViewModel = uiSettingsViewModel,
                            downloadsViewModel = downloadsViewModel,
                            navState = navState,
                            onBack = { albumZoomController.dismissWithSpring() },
                            onGoToArtists = navigateToArtistsFromZoom,
                            isZoomTransitioning = isZoomTransitioning,
                            hideHeroArtworkProvider = hideHeroArtworkProvider,
                            hideHeroShadowProvider = hideHeroShadowProvider,
                            topChromeAlphaProvider = topChromeAlphaProvider,
                            onHeroArtworkLocalBoundsChanged = onHeroLocalBounds,
                            zoomController = albumZoomController,
                        )
                    }

                    is AlbumZoomTarget.PodcastTarget -> {
                        val zoomedPodcast = zoomedTarget.podcast
                        val resolvedServerId = zoomedTarget.serverId ?: signedInServer.id
                        PodcastDetailRouteHost(
                            serverId = resolvedServerId,
                            podcastId = zoomedPodcast.id,
                            libraryBrowseViewModel = libraryBrowseViewModel,
                            navState = navState,
                            navigator = navigator,
                            onBack = { albumZoomController.dismissWithSpring() },
                            onGoToArtists = navigateToArtistsFromZoom,
                            isZoomTransitioning = isZoomTransitioning,
                            hideHeroArtworkProvider = hideHeroArtworkProvider,
                            topChromeAlphaProvider = topChromeAlphaProvider,
                            onHeroArtworkLocalBoundsChanged = onHeroLocalBounds,
                            zoomController = albumZoomController,
                        )
                    }
                }
            }
            BackHandler(enabled = albumZoomController.isBlockingBackNavigation && !navState.isModalOpen && !contextMenuState.isVisible && !playerSheetState.isExpanded) { albumZoomController.dismissWithSpring() }
        }

        if (signedInServer.isPlugin || pluginAuthLauncher.visible) {
            val rootPluginViewModel: PluginSourceViewModel = viewModel()
            PluginActiveAuthSheetHost(
                visible = pluginAuthLauncher.visible && !navState.isModalOpen,
                activeServerId = pluginAuthLauncher.targetServerId,
                pluginViewModel = rootPluginViewModel,
                initialTab = pluginAuthLauncher.initialTab,
                onDismissRequest = pluginAuthLauncher::dismiss,
                onAuthChanged = pluginAuthLauncher::notifyAuthChanged,
            )
        }
    }
}

@Composable
private fun SignedInBrowseBackHandler(
    navState: AppShellNavigationState,
    contextMenuState: AmContextMenuState,
    playerSheetState: PlayerSheetState,
    albumZoomController: AlbumZoomController,
    onPopRoute: () -> Unit,
    onClearSearchQuery: () -> Unit,
    excludePredictiveAnchorBack: Boolean = false,
) {
    val isSearchRoot = navState.selectedTab == AmTabDestination.SEARCH && !navState.canPopBrowseRoute
    BackHandler(
        enabled = (
            albumZoomController.isBlockingBackNavigation ||
                navState.canPopBrowseRoute ||
                isSearchRoot
            ) &&
            !navState.isModalOpen &&
            !contextMenuState.isVisible &&
            !playerSheetState.isExpanded &&
            !(
                excludePredictiveAnchorBack &&
                    navState.canPopBrowseRoute &&
                    !albumZoomController.isBlockingBackNavigation
                ),
        onBack = {
            when {
                albumZoomController.isBlockingBackNavigation -> albumZoomController.dismissWithSpring()
                navState.canPopBrowseRoute -> onPopRoute()
                navState.isSearchActive -> {
                    albumZoomController.dismissImmediately()
                    navState.exitSearchInput(onClearSearchQuery)
                }
                navState.selectedTab == AmTabDestination.SEARCH -> {
                    albumZoomController.dismissImmediately()
                    navState.exitSearchToPreviousTab()
                }
            }
        },
    )
}

/**
 * Navigates to an artist page from either a zoomed [AlbumDetailScreen] or a regular browse route.
 *
 * When triggered from an active zoomed album:
 * - If the underlying route is already that exact artist, zooms smoothly back into the artist's
 *   album grid (`dismissWithSpring`).
 * - Otherwise promotes the zoomed album onto the navigation stack beneath the incoming artist
 *   and starts a parallax push handoff so `ArtistDetail` slides directly over the live album
 *   with zero flash back to the previous page, and Back returns cleanly to the album.
 */
internal fun navigateToArtistPreservingZoom(
    serverId: ServerId,
    ref: ArtistRef,
    navState: AppShellNavigationState,
    albumZoomController: AlbumZoomController?,
    onEnsureAlbumPrepared: (ServerId, String) -> Unit,
    onOpenArtistByRef: (ServerId, ArtistRef) -> Unit,
    onSyncRoute: (BrowseRoute) -> Unit,
    onEnsurePodcastPrepared: ((ServerId, String, Podcast?) -> Unit)? = null,
) {
    val zoomedTarget = albumZoomController?.activeTarget
    val isInteractiveZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase != JellyZoomPhase.CLOSING &&
        !albumZoomController.isHandingOffToNavPush &&
        zoomedTarget != null

    if (isInteractiveZoom) {
        val currentRoute = navState.currentRoute
        if (
            currentRoute is BrowseRoute.ArtistDetail &&
            currentRoute.serverId == serverId &&
            currentRoute.artistId == ref.id
        ) {
            albumZoomController.dismissWithSpring()
            return
        }

        val promotedRoute = when (zoomedTarget) {
            is AlbumZoomTarget.AlbumTarget -> {
                onEnsureAlbumPrepared(zoomedTarget.album.serverId, zoomedTarget.album.id)
                BrowseRoute.AlbumDetail(zoomedTarget.album.serverId, zoomedTarget.album.id)
            }
            is AlbumZoomTarget.PodcastTarget -> {
                val podcastServerId = zoomedTarget.serverId ?: serverId
                onEnsurePodcastPrepared?.invoke(podcastServerId, zoomedTarget.podcast.id, zoomedTarget.podcast)
                BrowseRoute.PodcastDetail(podcastServerId, zoomedTarget.podcast.id)
            }
        }
        onOpenArtistByRef(serverId, ref)
        val outcome = navState.pushRoutePromotingParent(
            promotedRoute = promotedRoute,
            targetRoute = BrowseRoute.ArtistDetail(serverId, ref.id, ref.name),
            onSyncRoute = onSyncRoute,
        )
        val targetEntry = outcome?.targetEntry
        if (outcome != null && outcome.isForward && outcome.promotedOutgoingEntry != null && targetEntry != null) {
            albumZoomController.beginNavPushHandoff(targetEntryId = targetEntry.id)
        } else if (outcome != null) {
            albumZoomController.dismissImmediately()
        }
        return
    }

    if (albumZoomController != null && albumZoomController.isActive) {
        albumZoomController.dismissImmediately()
    }
    onOpenArtistByRef(serverId, ref)
    navState.pushRoute(
        route = BrowseRoute.ArtistDetail(serverId, ref.id, ref.name),
        onSyncRoute = onSyncRoute,
    )
}

internal fun isVerticalNestedScroll(
    consumed: Offset,
    available: Offset,
): Boolean {
    val totalX = abs(consumed.x) + abs(available.x)
    val totalY = abs(consumed.y) + abs(available.y)
    return totalY > 0.5f && totalY >= totalX
}

internal fun syncBrowseViewModelToRoute(
    libraryBrowseViewModel: LibraryBrowseViewModel,
    route: BrowseRoute,
) {
    when (route) {
        is BrowseRoute.AlbumDetail -> {
            libraryBrowseViewModel.ensureAlbumPrepared(route.serverId, route.albumId)
        }
        is BrowseRoute.ArtistDetail -> {
            libraryBrowseViewModel.ensureArtistPrepared(
                route.serverId,
                ArtistRef(
                    id = route.artistId,
                    name = route.artistName.ifBlank { route.artistId },
                ),
            )
        }
        is BrowseRoute.PlaylistDetail -> {
            libraryBrowseViewModel.ensurePlaylistPrepared(route.serverId, route.playlistId)
        }
        is BrowseRoute.PodcastDetail -> {
            libraryBrowseViewModel.ensurePodcastPrepared(route.serverId, route.podcastId)
        }
        is BrowseRoute.LibrarySub -> when (val page = route.page) {
            is LibrarySubPage.GENRE_DETAIL -> {
                libraryBrowseViewModel.selectGenre(page.genreName)
            }
            LibrarySubPage.MUSIC_FOLDERS -> {
                libraryBrowseViewModel.selectLocalFolderLocation(LocalFolderNavLocation())
            }
            is LibrarySubPage.LOCAL_FOLDER -> {
                libraryBrowseViewModel.selectLocalFolderLocation(
                    LocalFolderNavLocation(
                        rootId = page.rootId,
                        relativePath = page.relativePath,
                    ),
                )
            }
            else -> Unit
        }
        is BrowseRoute.DailyRecommendations,
        BrowseRoute.TabRoot,
        -> Unit
    }
}
