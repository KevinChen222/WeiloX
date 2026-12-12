package com.amplayer.navidrome.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import kotlinx.collections.immutable.persistentListOf
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.ui.navigation.rememberBrowseNavigator
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.AlbumZoomTransitionHost
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseDetailScrollStates
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.IosParallaxNavHost
import com.amplayer.navidrome.ui.navigation.rememberBrowseDetailScrollStates
import com.amplayer.navidrome.ui.player.PlayerSourceProbeViewModel
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.LibraryPodcastsScreen
import com.amplayer.navidrome.ui.plugin.PluginActiveAuthSheetHost
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginCustomLibrarySectionScreen
import com.amplayer.navidrome.ui.plugin.PluginCustomLibrarySectionState
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.plugin.withPluginLikedOverlay
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentMapOf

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

    val browseNestedScrollConnection = remember(scrollSignal, browseScope, nestedScrollKey) {
        var idleWatcherJob: Job? = null
        var lastScrollNanos = 0L
        var markedActive = false
        val idleTimeoutNanos = 80_000_000L
        fun markScrollingActive() {
            if (scrollSignal == null) return
            lastScrollNanos = System.nanoTime()
            if (!markedActive) {
                markedActive = true
                scrollSignal.setSourceScrolling(nestedScrollKey, true)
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
                    scrollSignal.setSourceScrolling(nestedScrollKey, false)
                    idleWatcherJob = null
                }
            }
        }
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y != 0f) {
                    markScrollingActive()
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (consumed.y != 0f || available.y != 0f) {
                    markScrollingActive()
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                idleWatcherJob?.cancel()
                idleWatcherJob = null
                if (markedActive) {
                    markedActive = false
                    scrollSignal?.setSourceScrolling(nestedScrollKey, false)
                }
                return Velocity.Zero
            }
        }
    }

    DisposableEffect(scrollSignal, nestedScrollKey) {
        onDispose { scrollSignal?.clearSource(nestedScrollKey) }
    }

    val freezeBrowseBackdrop = remember(contextMenuState) {
        { contextMenuState.isOverlayActive }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(browseNestedScrollConnection)
            // Pause full-screen Layer-0 backdrop capture while opaque Now Playing or a settled
            // Layer-1.5 modal fully occludes the browse stage; freeze offscreen recording while a
            // context menu overlay is active so source-card hiding/revealing never re-records
            // Layer 0 or re-bakes the dock blur.
            .liquidGlassSource(
                backdrop = liquidBackdrop,
                enabled = !playerSheetState.isSettledExpanded && !isOccludedByModal,
                freezeRecording = freezeBrowseBackdrop,
            )
            .background(AmTheme.colors.bgCanvas),
    ) {
        if (activeServerId == null) {
            OnboardingServerHost(
                serverSessionViewModel = serverSessionViewModel,
                navState = navState,
            )
        } else {
            key(activeServerId) {
                SignedInBrowseHost(
                    serverSessionViewModel = serverSessionViewModel,
                    libraryBrowseViewModel = libraryBrowseViewModel,
                    uiSettingsViewModel = uiSettingsViewModel,
                    downloadsViewModel = downloadsViewModel,
                    navState = navState,
                    playerSheetState = playerSheetState,
                    albumZoomController = albumZoomController,
                    contextMenuState = contextMenuState,
                )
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
        onSubmitDraft = { draft ->
            serverSessionViewModel.submitServerDraft(draft, activateImmediately = true) {}
        },
        onConfirmTofuCert = {
            serverSessionViewModel.confirmPendingTofuCert {}
        },
        onDismissTofuCert = serverSessionViewModel::dismissPendingTofuCert,
        onSelectSavedServer = serverSessionViewModel::selectServer,
        onOpenLicenses = { navState.openModal(AppShellModalOverlay.LICENSES, forward = true) },
        onSelectLocalFolder = { folderUri ->
            serverSessionViewModel.addOrUpdateLocalFolder(folderUri = folderUri)
        },
        onInputChanged = serverSessionViewModel::onServerFormInputChanged,
        onProbeDraftEndpoints = serverSessionViewModel::probeDraftEndpoints,
        onPromptEndpointTofu = serverSessionViewModel::promptEndpointTofuConfirmation,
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
) {
    val signedInServer = serverSessionViewModel.activeServer.collectAsStateWithLifecycle().value ?: return
    val dailyRecommendationsViewModel: DailyRecommendationsViewModel = viewModel()
    val celebrationEdgeGlow = LocalCelebrationEdgeGlow.current
    LaunchedEffect(dailyRecommendationsViewModel, celebrationEdgeGlow) {
        if (celebrationEdgeGlow == null) return@LaunchedEffect
        dailyRecommendationsViewModel.manualRefreshCompleted.collect {
            celebrationEdgeGlow.trigger()
        }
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
    val librarySubScrollStates = rememberLibrarySubPageScrollStates()
    val searchListState = rememberLazyListState()
    val detailScrollStates = rememberBrowseDetailScrollStates()
    val pagedRecentlyAddedAlbums = if (signedInServer.isPlugin) {
        null
    } else {
        libraryBrowseViewModel.pagedRecentlyAddedAlbums.collectAsLazyPagingItems()
    }
    val pagedAlbums = if (signedInServer.isPlugin) {
        null
    } else {
        libraryBrowseViewModel.pagedAlbums.collectAsLazyPagingItems()
    }

    val activeBackStackIds = navState.backStack.mapTo(HashSet()) { it.id }
    val previousEntryIdRef = remember { mutableStateOf<Long?>(null) }
    val currentEntryId = navState.currentEntry.id
    LaunchedEffect(activeBackStackIds, currentEntryId) {
        detailScrollStates.retainEntries(
            activeEntryIds = activeBackStackIds,
            protectedEntryId = previousEntryIdRef.value,
        )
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

    SignedInBrowseBackHandler(
        navState = navState,
        contextMenuState = contextMenuState,
        playerSheetState = playerSheetState,
        albumZoomController = albumZoomController,
        onPopRoute = {
            val isLocalFolders = navState.currentRoute == BrowseRoute.LibrarySub(LibrarySubPage.MUSIC_FOLDERS) &&
                signedInServer.isLocalFolder
            if (!isLocalFolders || !libraryBrowseViewModel.navigateLocalFolderUp()) {
                navigator.popRoute()
            }
        },
        onClearSearchQuery = { libraryBrowseViewModel.updateSearchQuery("") },
    )

    fun discardDailyRoute(validScope: BrowseRoute.DailyRecommendations?) {
        if (navState.discardDailyRecommendations(validScope, onSyncRoute = syncViewModelToRoute)) {
            // Invalidation is a cut, not a pop: do not retain the old route as a parallax layer.
            dailyNavigationReset++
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
    var browseStageOriginInRoot by remember { mutableStateOf(Offset.Zero) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    browseStageOriginInRoot = coords.positionInRoot()
                }
            },
    ) {
        // Layer 0 navigation host:
        // - Normally at zIndex = 0f (above closing AlbumDetail parked at -1f and its -0.5f sibling
        //   hit-stop so active Layer 0 scrolls are never cancelled when the closing overlay finishes).
        // - During zoomed Album -> Artist push handoff: elevates to zIndex = 2f with transparent
        //   outer background so incoming ArtistDetail slides directly over the live AlbumDetail.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(if (isZoomPushHandoff) 2f else 0f),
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
                        LibraryTabHost(
                            activeServer = signedInServer,
                            pagedAlbums = pagedRecentlyAddedAlbums,
                            listState = libraryListState,
                            serverSessionViewModel = serverSessionViewModel,
                            libraryBrowseViewModel = libraryBrowseViewModel,
                            uiSettingsViewModel = uiSettingsViewModel,
                            downloadsViewModel = downloadsViewModel,
                            navState = navState,
                            navigator = navigator,
                            onOpenAlbumWithZoom = openAlbumWithZoom,
                        )
                    }

                    AmTabDestination.SEARCH -> {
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
            }

            is BrowseRoute.LibrarySub -> {
                LibrarySubRouteHost(
                    subPage = route.page,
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

            is BrowseRoute.ArtistDetail -> {
                ArtistDetailRouteHost(
                    entryId = entry.id,
                    serverId = route.serverId,
                    artistId = route.artistId,
                    detailScrollStates = detailScrollStates,
                    libraryBrowseViewModel = libraryBrowseViewModel,
                    navState = navState,
                    navigator = navigator,
                    onOpenAlbumWithZoom = openAlbumWithZoom,
                )
            }

            is BrowseRoute.PlaylistDetail -> {
                PlaylistDetailRouteHost(
                    entryId = entry.id,
                    serverId = route.serverId,
                    playlistId = route.playlistId,
                    detailScrollStates = detailScrollStates,
                    libraryBrowseViewModel = libraryBrowseViewModel,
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

        // Shared-element Album Zoom sibling layers mounted directly inside this BoxWithConstraints
        // (and beneath AppShellBottomDockHost) so underlying Home/Artist screens stay alive and
        // immediately interactive during CLOSING, and ArtistDetail can slide over live AlbumDetail.
        AlbumZoomTransitionHost(
            controller = albumZoomController,
            hostOriginInRoot = browseStageOriginInRoot,
        ) { zoomedAlbum, isZoomTransitioning, hideHeroArtworkProvider, hideHeroShadowProvider, topChromeAlphaProvider, onHeroLocalBounds ->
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
    }
}

@Composable
private fun ListenNowTabHost(
    activeServer: ServerConfig,
    pagedAlbums: LazyPagingItems<Album>?,
    scrollStates: ListenNowScrollStates,
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    navigator: BrowseNavigator,
    onOpenAlbumWithZoom: (Album, AlbumZoomAnchor) -> Unit,
    dailyRecommendationsViewModel: DailyRecommendationsViewModel,
    dailyCardExposed: Boolean,
    dailyScopeChanging: Boolean,
) {
    val listenNowSections by libraryBrowseViewModel.listenNowSections.collectAsStateWithLifecycle()
    val recentHistory by libraryBrowseViewModel.recentHistory.collectAsStateWithLifecycle()
    val pluginLibrary by libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle()
    val pluginHomeError by libraryBrowseViewModel.pluginHomeError.collectAsStateWithLifecycle()
    val isRefreshing by libraryBrowseViewModel.isRefreshing.collectAsStateWithLifecycle()
    val offlineMode by uiSettingsViewModel.offlineMode.collectAsStateWithLifecycle()
    val servers by serverSessionViewModel.servers.collectAsStateWithLifecycle()
    val routeRuntimeStates by serverSessionViewModel.routeRuntimeStates.collectAsStateWithLifecycle()
    val pluginViewModel: PluginSourceViewModel = viewModel()
    val installedPlugins by pluginViewModel.installedPlugins.collectAsStateWithLifecycle()
    var showPluginAuthSheet by rememberSaveable(activeServer.id.value) { mutableStateOf(false) }
    var pluginAuthInitialTab by remember(activeServer.id.value) { mutableStateOf<PluginAuthTab?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val dailyScope = activeServer.dailyRecommendationsRoute()
    val localManifest = activeServer.primaryUrl.takeIf { activeServer.isLocalFolder }
    val dailyState by dailyRecommendationsViewModel.state.collectAsStateWithLifecycle()
    val scopedDailyState = if (dailyScopeChanging) {
        DailyRecommendationsUiState()
    } else {
        dailyState.forScope(dailyScope, dailyRecommendationsViewModel.state.value.sessionGeneration)
    }
    val heroRecommendedAlbums = if (scopedDailyState.isFor(dailyScope)) {
        scopedDailyState.recommendedAlbums
    } else {
        persistentListOf()
    }
    val scopedPluginLibrary = if (activeServer.isPlugin && pluginLibrary.serverId == activeServer.id) {
        pluginLibrary
    } else {
        null
    }
    val effectiveRecentHistory = remember(
        activeServer.isPlugin,
        scopedPluginLibrary?.recentSongs,
        scopedPluginLibrary?.likedSongIds,
        recentHistory,
    ) {
        if (activeServer.isPlugin && scopedPluginLibrary != null) {
            val base = if (scopedPluginLibrary.recentSongs.isNotEmpty()) {
                scopedPluginLibrary.recentSongs
            } else {
                recentHistory
            }
            base.withPluginLikedOverlay(scopedPluginLibrary.likedSongIds)
        } else {
            recentHistory
        }
    }
    val showPluginDailyHero = activeServer.isPlugin &&
        scopedPluginLibrary != null &&
        scopedPluginLibrary.isLoggedIn &&
        scopedPluginLibrary.capabilities.supportsDailyRecommendSongs &&
        (!scopedPluginLibrary.hasLoadedDailySongs || scopedPluginLibrary.dailySongs?.isEmpty == false)

    ListenNowScreen(
        activeServer = activeServer,
        listenNow = listenNowSections,
        pagedAlbums = pagedAlbums,
        recentHistory = effectiveRecentHistory,
        onScrollMinimizedChanged = navState::updateDockMinimized,
        onOpenSettings = {
            navState.openModal(
                target = AppShellModalOverlay.SETTINGS,
                forward = true,
                onRefreshStorageStats = downloadsViewModel::refreshStorageStats,
            )
        },
        onOpenAlbum = navigator::openAlbum,
        onOpenAlbumWithAnchor = onOpenAlbumWithZoom,
        onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
        onOpenPlaylist = navigator::openPlaylist,
        onPlayPlaylistQuick = { playlist -> libraryBrowseViewModel.playPlaylistByFetch(playlist, shuffle = false) },
        onShufflePlaylistQuick = { playlist -> libraryBrowseViewModel.playPlaylistByFetch(playlist, shuffle = true) },
        onPlayPlaylistNext = libraryBrowseViewModel::playPlaylistNextByFetch,
        onPlayPlaylistLater = libraryBrowseViewModel::playPlaylistLaterByFetch,
        canToggleSubscribePlaylist = { playlist ->
            activeServer.isPlugin &&
                scopedPluginLibrary != null &&
                scopedPluginLibrary.isLoggedIn &&
                scopedPluginLibrary.capabilities.supportsCollectionSaveMutation &&
                !scopedPluginLibrary.isPlaylistOwned(playlist.id)
        },
        isPlaylistSubscribed = { playlist ->
            scopedPluginLibrary?.isPlaylistSubscribed(playlist.id) == true
        },
        onToggleSubscribePlaylist = if (activeServer.isPlugin) {
            libraryBrowseViewModel::toggleSubscribePluginPlaylist
        } else {
            null
        },
        onOpenPodcast = navigator::openPodcast,
        onPlayPodcastLatest = libraryBrowseViewModel::playPodcastLatestByFetch,
        canToggleSubscribePodcast = { _ ->
            activeServer.isPlugin &&
                scopedPluginLibrary != null &&
                scopedPluginLibrary.isLoggedIn &&
                scopedPluginLibrary.capabilities.supportsCollectionSaveMutation
        },
        isPodcastSubscribed = { podcast ->
            scopedPluginLibrary?.isPodcastSubscribed(podcast) ?: podcast.subscribed
        },
        onToggleSubscribePodcast = if (activeServer.isPlugin) {
            libraryBrowseViewModel::toggleSubscribePluginPodcast
        } else {
            null
        },
        onPlayPodcastEpisode = libraryBrowseViewModel::playPodcastEpisode,
        onOpenArtist = navigator::openArtist,
        recentAccountPlaylists = remember(
            activeServer.isPlugin,
            scopedPluginLibrary?.createdPlaylists,
            scopedPluginLibrary?.subscribedPlaylists,
            scopedPluginLibrary?.likedPlaylist,
        ) {
            if (activeServer.isPlugin && scopedPluginLibrary != null) {
                scopedPluginLibrary.recentAccountPlaylists
            } else {
                persistentListOf()
            }
        },
        recentRecordedItems = remember(
            activeServer.isPlugin,
            scopedPluginLibrary?.recentlyPlayedItems,
        ) {
            if (activeServer.isPlugin && scopedPluginLibrary != null) {
                scopedPluginLibrary.recentlyPlayedItems
            } else {
                persistentListOf()
            }
        },
        onPlaySong = { song -> libraryBrowseViewModel.playSongs(listOf(song)) },
        offlineMode = offlineMode,
        onOpenDownloads = {
            navState.openDownloadsFrom(
                returnTarget = AppShellModalOverlay.NONE,
                onRefreshStorageStats = downloadsViewModel::refreshStorageStats,
            )
        },
        isRefreshing = isRefreshing,
        onRefresh = {
            libraryBrowseViewModel.refreshActiveLibrary()
            if (!activeServer.isPlugin && dailyCardExposed && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                navState.selectedTab == AmTabDestination.LISTEN_NOW && navState.currentRoute == BrowseRoute.TabRoot &&
                dailyRecommendationsViewModel.state.value.isFor(dailyScope)
            ) {
                dailyRecommendationsViewModel.ensureToday()
            }
        },
        dailyRecommendationsHeroCard = when {
            activeServer.isPlugin && showPluginDailyHero && scopedPluginLibrary != null -> {
                { bottomBlurEffect, placeholderIcon ->
                    val dailySongs = scopedPluginLibrary.dailySongs
                    DailyRecommendationsHeroCard(
                        leadSong = dailySongs?.songs?.firstOrNull(),
                        eyebrow = stringResource(R.string.plugin_daily_hero_eyebrow),
                        title = stringResource(R.string.daily_recommendations_queue_title),
                        subtitle = pluginDailyRecommendationsHeroSubtitle(
                            daily = dailySongs,
                            isLoading = scopedPluginLibrary.isLoadingDailySongs,
                        ),
                        bottomBlurEffect = bottomBlurEffect,
                        placeholderIcon = placeholderIcon,
                        enabled = true,
                        onOpen = {
                            navigator.pushRoute(dailyScope)
                        },
                        onPlayClick = {
                            val songs = dailySongs?.songs.orEmpty()
                            if (songs.isNotEmpty()) {
                                libraryBrowseViewModel.playSongs(
                                    songs = songs,
                                    startIndex = 0,
                                    shuffle = false,
                                )
                            } else {
                                navigator.pushRoute(dailyScope)
                            }
                        },
                    )
                }
            }
            activeServer.isPlugin -> null
            else -> {
                { bottomBlurEffect, placeholderIcon ->
                    key(dailyScope, localManifest) {
                        val canActOnDailyHero = {
                            val currentServer = serverSessionViewModel.activeServer.value
                            val current = dailyRecommendationsViewModel.state.value
                            dailyCardExposed && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                                navState.selectedTab == AmTabDestination.LISTEN_NOW &&
                                navState.currentRoute == BrowseRoute.TabRoot && !navState.isModalOpen &&
                                currentServer != null && currentServer.dailyRecommendationsRoute() == dailyScope &&
                                currentServer.primaryUrl.takeIf { currentServer.isLocalFolder } == localManifest &&
                                current.isFor(dailyScope) && current.sessionGeneration == scopedDailyState.sessionGeneration
                        }
                        DailyRecommendationsHeroCard(
                            leadSong = scopedDailyState.songs.firstOrNull(),
                            eyebrow = stringResource(R.string.daily_recommendations_hero_eyebrow),
                            title = stringResource(R.string.daily_recommendations_queue_title),
                            subtitle = dailyRecommendationsHeroSubtitle(scopedDailyState),
                            bottomBlurEffect = bottomBlurEffect,
                            placeholderIcon = placeholderIcon,
                            enabled = dailyCardExposed && scopedDailyState.isFor(dailyScope),
                            onOpen = {
                                if (canActOnDailyHero()) {
                                    navigator.pushRoute(dailyScope)
                                }
                            },
                            onPlayClick = {
                                if (canActOnDailyHero()) {
                                    dailyRecommendationsViewModel.play(scopedDailyState, libraryBrowseViewModel)
                                }
                            },
                        )
                    }
                }
            }
        },
        recommendedHeroAlbums = heroRecommendedAlbums,
        scrollStates = scrollStates,
        servers = servers,
        routeRuntimeStates = routeRuntimeStates,
        onSelectServer = serverSessionViewModel::selectServer,
        onAddLocalFolder = { folderUri -> serverSessionViewModel.addOrUpdateLocalFolder(folderUri = folderUri) },
        onOpenServerManager = { navState.openServersFrom(AppShellModalOverlay.NONE) },
        reselectEvents = navState.tabReselectEvents,
        pluginHomeError = if (activeServer.isPlugin) pluginHomeError else null,
        onOpenPluginAuth = if (activeServer.isPlugin) {
            { tab ->
                pluginAuthInitialTab = tab
                showPluginAuthSheet = true
            }
        } else {
            null
        },
    )

    if (activeServer.isPlugin) {
        PluginActiveAuthSheetHost(
            visible = showPluginAuthSheet,
            activeServerId = activeServer.id,
            pluginViewModel = pluginViewModel,
            initialTab = pluginAuthInitialTab,
            onDismissRequest = {
                showPluginAuthSheet = false
                pluginAuthInitialTab = null
            },
            onAuthChanged = libraryBrowseViewModel::refreshActiveLibrary,
        )
    }
}

@Composable
private fun LibraryTabHost(
    activeServer: ServerConfig,
    pagedAlbums: LazyPagingItems<Album>?,
    listState: LazyListState,
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    navigator: BrowseNavigator,
    onOpenAlbumWithZoom: (Album, AlbumZoomAnchor) -> Unit,
) {
    val libraryCounts by libraryBrowseViewModel.libraryCounts.collectAsStateWithLifecycle()
    val realAlbumCount = if (activeServer.isPlugin) {
        0
    } else {
        libraryBrowseViewModel.realAlbumCount.collectAsStateWithLifecycle().value
    }
    val hiddenCategories by uiSettingsViewModel.hiddenLibraryCategories.collectAsStateWithLifecycle()
    val categoryOrder by uiSettingsViewModel.libraryCategoryOrder.collectAsStateWithLifecycle()
    val offlineMode by uiSettingsViewModel.offlineMode.collectAsStateWithLifecycle()
    val downloadedSongIds by downloadsViewModel.downloadedSongIds.collectAsStateWithLifecycle()
    val servers by serverSessionViewModel.servers.collectAsStateWithLifecycle()
    val routeRuntimeStates by serverSessionViewModel.routeRuntimeStates.collectAsStateWithLifecycle()
    val pluginViewModel: PluginSourceViewModel = viewModel()
    val installedPlugins by pluginViewModel.installedPlugins.collectAsStateWithLifecycle()
    val pluginLibrary by libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle()
    var showPluginAuthSheet by rememberSaveable(activeServer.id.value) { mutableStateOf(false) }

    LaunchedEffect(activeServer.id, pluginLibrary.isLoggedIn, pluginLibrary.authRevision) {
        if (activeServer.isPlugin && pluginLibrary.serverId == activeServer.id && pluginLibrary.isLoggedIn) {
            libraryBrowseViewModel.ensurePluginLibraryRootLoaded()
        }
    }

    LibraryRootScreen(
        activeServer = activeServer,
        counts = libraryCounts,
        pagedAlbums = pagedAlbums,
        realAlbumCount = realAlbumCount,
        hiddenCategories = hiddenCategories,
        categoryOrder = categoryOrder,
        onReorderCategories = uiSettingsViewModel::setLibraryCategoryOrder,
        onScrollMinimizedChanged = navState::updateDockMinimized,
        onOpenSettings = {
            navState.openModal(
                target = AppShellModalOverlay.SETTINGS,
                forward = true,
                onRefreshStorageStats = downloadsViewModel::refreshStorageStats,
            )
        },
        onToggleCategoryVisible = uiSettingsViewModel::toggleLibraryCategory,
        onOpenCategory = { key ->
            val sub = when (key) {
                LibraryCategoryKey.DOWNLOADS -> null
                LibraryCategoryKey.PLAYLISTS -> LibrarySubPage.ALL_PLAYLISTS
                LibraryCategoryKey.ARTISTS -> LibrarySubPage.ALL_ARTISTS
                LibraryCategoryKey.ALBUMS -> LibrarySubPage.ALL_ALBUMS
                LibraryCategoryKey.SONGS -> LibrarySubPage.ALL_SONGS
                LibraryCategoryKey.GENRES -> LibrarySubPage.ALL_GENRES
                LibraryCategoryKey.STARRED -> LibrarySubPage.STARRED
                LibraryCategoryKey.MUSIC_FOLDERS -> LibrarySubPage.MUSIC_FOLDERS
                LibraryCategoryKey.PODCASTS -> LibrarySubPage.ALL_PODCASTS
            }
            if (sub != null) {
                navigator.openLibrarySub(sub)
            }
        },
        onOpenAlbum = navigator::openAlbum,
        onOpenAlbumWithAnchor = onOpenAlbumWithZoom,
        onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
        onGoToArtists = navigator::openArtists,
        onOpenServers = { navState.openServersFrom(AppShellModalOverlay.NONE) },
        offlineMode = offlineMode,
        downloadedCount = downloadedSongIds.size,
        onOpenDownloads = {
            navState.openDownloadsFrom(
                returnTarget = AppShellModalOverlay.NONE,
                onRefreshStorageStats = downloadsViewModel::refreshStorageStats,
            )
        },
        listState = listState,
        servers = servers,
        routeRuntimeStates = routeRuntimeStates,
        onSelectServer = serverSessionViewModel::selectServer,
        onAddLocalFolder = { folderUri -> serverSessionViewModel.addOrUpdateLocalFolder(folderUri = folderUri) },
        reselectEvents = navState.tabReselectEvents,
        installedPlugins = installedPlugins,
        pluginLibrary = if (activeServer.isPlugin) pluginLibrary else null,
        onOpenPluginAuth = if (activeServer.isPlugin) {
            { showPluginAuthSheet = true }
        } else {
            null
        },
        onOpenCustomLibrarySection = { section ->
            navigator.openLibrarySub(LibrarySubPage.CUSTOM_SECTION(section.id))
        },
        onOpenPodcast = navigator::openPodcast,
        onPlayPodcastLatest = libraryBrowseViewModel::playPodcastLatestByFetch,
        canToggleSubscribePodcast = { _ ->
            activeServer.isPlugin &&
                pluginLibrary.serverId == activeServer.id &&
                pluginLibrary.isLoggedIn &&
                pluginLibrary.capabilities.supportsCollectionSaveMutation
        },
        isPodcastSubscribed = { podcast ->
            pluginLibrary.takeIf { it.serverId == activeServer.id }
                ?.isPodcastSubscribed(podcast) ?: podcast.subscribed
        },
        onToggleSubscribePodcast = if (activeServer.isPlugin) {
            libraryBrowseViewModel::toggleSubscribePluginPodcast
        } else {
            null
        },
    )

    if (activeServer.isPlugin) {
        PluginActiveAuthSheetHost(
            visible = showPluginAuthSheet,
            activeServerId = activeServer.id,
            pluginViewModel = pluginViewModel,
            onDismissRequest = { showPluginAuthSheet = false },
        )
    }
}

@Composable
private fun SearchTabHost(
    activeServer: ServerConfig,
    listState: LazyListState,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    navigator: BrowseNavigator,
) {
    val searchQuery by libraryBrowseViewModel.searchQuery.collectAsStateWithLifecycle()
    val searchState by libraryBrowseViewModel.searchState.collectAsStateWithLifecycle()
    val pluginSearchState by libraryBrowseViewModel.pluginSearchState.collectAsStateWithLifecycle()
    val pluginLibrary by libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle()
    val pluginViewModel: PluginSourceViewModel? = if (activeServer.isPlugin) viewModel() else null
    var showPluginAuthSheet by rememberSaveable(activeServer.id.value) { mutableStateOf(false) }
    var pluginAuthInitialTab by remember(activeServer.id.value) { mutableStateOf<PluginAuthTab?>(null) }
    val effectivePluginSearchState = remember(
        activeServer.id,
        activeServer.isPlugin,
        pluginSearchState,
        pluginLibrary.serverId,
        pluginLibrary.likedSongIds,
    ) {
        if (activeServer.isPlugin &&
            pluginLibrary.serverId == activeServer.id &&
            pluginSearchState.songs.isNotEmpty()
        ) {
            pluginSearchState.copy(
                songs = pluginSearchState.songs.withPluginLikedOverlay(pluginLibrary.likedSongIds),
            )
        } else {
            pluginSearchState
        }
    }
    val recentSearches by uiSettingsViewModel.recentSearches.collectAsStateWithLifecycle()
    val libraryGenres by libraryBrowseViewModel.libraryGenres.collectAsStateWithLifecycle()
    val listenNowSections by libraryBrowseViewModel.listenNowSections.collectAsStateWithLifecycle()
    val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()

    LaunchedEffect(navState.searchCommitToken) {
        if (navState.searchCommitToken > 0 && searchQuery.isNotBlank()) {
            uiSettingsViewModel.recordRecentSearch(searchQuery)
        }
    }

    SearchScreen(
        activeServer = activeServer,
        searchQuery = searchQuery,
        isSearchActive = navState.isSearchActive,
        onSearchQueryChange = { nextQuery ->
            navState.onSearchQueryEdited()
            libraryBrowseViewModel.updateSearchQuery(nextQuery)
        },
        onCommitSearch = uiSettingsViewModel::recordRecentSearch,
        recentSearches = recentSearches,
        onClearRecentSearches = uiSettingsViewModel::clearRecentSearches,
        searchState = searchState,
        genres = libraryGenres,
        sampleAlbums = listenNowSections.newestAlbums,
        currentPlayingSongId = trackIndicator.songId,
        isPlaying = trackIndicator.isPlaying,
        onOpenSettings = {
            navState.openModal(
                target = AppShellModalOverlay.SETTINGS,
                forward = true,
                onRefreshStorageStats = downloadsViewModel::refreshStorageStats,
            )
        },
        onOpenGenre = navigator::openGenre,
        onOpenAlbum = navigator::openAlbum,
        onOpenArtist = navigator::openArtist,
        onPlaySong = { song ->
            navState.markClearSearchOnNextOpen()
            libraryBrowseViewModel.playSongs(listOf(song))
        },
        onPlayAlbumQuick = { album, mode ->
            navState.markClearSearchOnNextOpen()
            libraryBrowseViewModel.playAlbumByFetch(album, mode)
        },
        onPlayNextSong = { song ->
            navState.markClearSearchOnNextOpen()
            libraryBrowseViewModel.playNext(song)
        },
        onPlayLaterSong = { song ->
            navState.markClearSearchOnNextOpen()
            libraryBrowseViewModel.playLater(song)
        },
        listState = listState,
        pluginSearchState = effectivePluginSearchState,
        onSelectPluginSearchType = libraryBrowseViewModel::selectPluginSearchType,
        onSelectPluginCustomSearchTab = libraryBrowseViewModel::selectPluginCustomSearchTab,
        onLoadMorePluginSearch = libraryBrowseViewModel::loadMorePluginSearch,
        onOpenPlaylist = navigator::openPlaylist,
        onOpenPodcast = navigator::openPodcast,
        onPlayPodcastEpisode = { episode ->
            navState.markClearSearchOnNextOpen()
            libraryBrowseViewModel.playPodcastEpisode(episode)
        },
        onPlayPodcastLatest = { podcast ->
            navState.markClearSearchOnNextOpen()
            libraryBrowseViewModel.playPodcastLatestByFetch(podcast)
        },
        canToggleSubscribePodcast = { _ ->
            activeServer.isPlugin &&
                pluginLibrary.serverId == activeServer.id &&
                pluginLibrary.isLoggedIn &&
                pluginLibrary.capabilities.supportsCollectionSaveMutation
        },
        isPodcastSubscribed = { podcast ->
            pluginLibrary.takeIf { it.serverId == activeServer.id }
                ?.isPodcastSubscribed(podcast) ?: podcast.subscribed
        },
        onToggleSubscribePodcast = if (activeServer.isPlugin) {
            libraryBrowseViewModel::toggleSubscribePluginPodcast
        } else {
            null
        },
        onOpenPluginAuth = if (activeServer.isPlugin) {
            { tab ->
                pluginAuthInitialTab = tab
                showPluginAuthSheet = true
            }
        } else {
            null
        },
    )

    if (activeServer.isPlugin && pluginViewModel != null) {
        PluginActiveAuthSheetHost(
            visible = showPluginAuthSheet,
            activeServerId = activeServer.id,
            pluginViewModel = pluginViewModel,
            initialTab = pluginAuthInitialTab,
            onDismissRequest = {
                showPluginAuthSheet = false
                pluginAuthInitialTab = null
            },
            onAuthChanged = libraryBrowseViewModel::refreshSearch,
        )
    }
}

@Composable
private fun LibrarySubRouteHost(
    subPage: LibrarySubPage,
    activeServer: ServerConfig,
    pagedAlbums: LazyPagingItems<Album>?,
    scrollStates: LibrarySubPageScrollStates,
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    navState: AppShellNavigationState,
    navigator: BrowseNavigator,
    onOpenAlbumWithZoom: (Album, AlbumZoomAnchor) -> Unit,
) {
    val pluginLibraryState = if (activeServer.isPlugin) {
        libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val scopedPluginLibrary = pluginLibraryState?.takeIf { it.serverId == activeServer.id }
    val pluginViewModel: PluginSourceViewModel? = if (activeServer.isPlugin) viewModel() else null
    var showPluginAuthSheet by rememberSaveable(activeServer.id.value, subPage.name) { mutableStateOf(false) }
    val openPluginAuth: (() -> Unit)? = if (activeServer.isPlugin) {
        { showPluginAuthSheet = true }
    } else {
        null
    }

    when (subPage) {
        LibrarySubPage.ALL_SONGS -> {
            val pagedSongs = if (activeServer.isPlugin) {
                null
            } else {
                libraryBrowseViewModel.pagedAllSongs.collectAsLazyPagingItems()
            }
            val libraryCounts = if (activeServer.isPlugin) {
                LibraryCountsState()
            } else {
                libraryBrowseViewModel.libraryCounts.collectAsStateWithLifecycle().value
            }
            val selectedSongSortOrder by libraryBrowseViewModel.selectedSongSortOrder.collectAsStateWithLifecycle()
            val isRefreshingSongs by libraryBrowseViewModel.isRefreshingSongs.collectAsStateWithLifecycle()
            val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()

            LaunchedEffect(
                activeServer.id,
                scopedPluginLibrary?.isLoggedIn,
                scopedPluginLibrary?.authRevision,
            ) {
                when {
                    activeServer.isPlugin && scopedPluginLibrary?.isLoggedIn == true -> {
                        libraryBrowseViewModel.ensurePluginLikedSongsLoaded()
                    }
                    activeServer.isSubsonic -> {
                        libraryBrowseViewModel.refreshAllSongs(force = false)
                    }
                }
            }

            LibrarySongsScreen(
                activeServer = activeServer,
                pagedSongs = pagedSongs,
                totalSongCount = if (activeServer.isPlugin) {
                    scopedPluginLibrary?.effectiveLikedSongCount ?: 0
                } else {
                    libraryCounts.songCount
                },
                selectedSortOrder = selectedSongSortOrder,
                isRefreshing = if (activeServer.isPlugin) {
                    scopedPluginLibrary?.isLoadingLikedSongs == true
                } else {
                    isRefreshingSongs
                },
                currentPlayingSongId = trackIndicator.songId,
                isPlaying = trackIndicator.isPlaying,
                onBack = navigator::popRoute,
                onSelectSortOrder = libraryBrowseViewModel::selectSongSortOrder,
                onRefreshSongs = {
                    if (activeServer.isPlugin) {
                        libraryBrowseViewModel.ensurePluginLikedSongsLoaded(force = true)
                    } else {
                        libraryBrowseViewModel.refreshAllSongs(force = true)
                    }
                },
                onPlaySongsAtIndex = { songs, startIndex, shuffle ->
                    if (activeServer.isPlugin) {
                        libraryBrowseViewModel.playPluginLikedSongs(
                            songs = songs,
                            startIndex = startIndex,
                            shuffle = shuffle,
                        )
                    } else {
                        libraryBrowseViewModel.playSongs(
                            songs = songs,
                            startIndex = startIndex,
                            shuffle = shuffle,
                        )
                    }
                },
                onFindSongIndexForInitial = libraryBrowseViewModel::findSongIndexOffsetForInitial,
                onScrollMinimizedChanged = navState::updateDockMinimized,
                handleSystemBack = false,
                listState = scrollStates.songsListState,
                pluginSongs = if (activeServer.isPlugin) {
                    scopedPluginLibrary?.likedSongs ?: persistentListOf()
                } else {
                    null
                },
                pluginShowSignInPrompt = scopedPluginLibrary?.showSignInPrompt == true,
                pluginHasMore = scopedPluginLibrary?.let { it.isLoggedIn && !it.likedSongsEnd } == true,
                onOpenPluginAuth = openPluginAuth,
                onLoadMorePluginSongs = libraryBrowseViewModel::loadMorePluginLikedSongs,
            )
        }

        LibrarySubPage.ALL_ALBUMS -> {
            val selectedAlbumSortOrder by libraryBrowseViewModel.selectedAlbumSortOrder.collectAsStateWithLifecycle()
            val albumViewMode by uiSettingsViewModel.libraryAlbumViewMode.collectAsStateWithLifecycle()
            val trackIndicator = if (activeServer.isLocalFolder) {
                libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle().value
            } else {
                ActiveTrackIndicator()
            }
            val localTechFilter = if (activeServer.isLocalFolder) {
                libraryBrowseViewModel.localTechFilter.collectAsStateWithLifecycle().value
            } else {
                LibraryTechFilter()
            }
            val localTechFacets = if (activeServer.isLocalFolder) {
                libraryBrowseViewModel.availableLocalTechFacets.collectAsStateWithLifecycle().value
            } else {
                LocalTechFacets()
            }
            val filteredLocalSongs = if (activeServer.isLocalFolder) {
                libraryBrowseViewModel.filteredLocalSongs.collectAsStateWithLifecycle().value
            } else {
                persistentListOf()
            }

            LaunchedEffect(
                activeServer.id,
                scopedPluginLibrary?.isLoggedIn,
                scopedPluginLibrary?.authRevision,
            ) {
                if (activeServer.isPlugin && scopedPluginLibrary?.isLoggedIn == true) {
                    libraryBrowseViewModel.ensurePluginSavedAlbumsLoaded()
                }
            }

            LibraryAlbumsScreen(
                activeServer = activeServer,
                pagedAlbums = pagedAlbums,
                selectedAlbumSortOrder = selectedAlbumSortOrder,
                onSelectAlbumSortOrder = libraryBrowseViewModel::selectAlbumSortOrder,
                albumViewMode = albumViewMode,
                onSelectAlbumViewMode = uiSettingsViewModel::setLibraryAlbumViewMode,
                onBack = navigator::popRoute,
                onOpenAlbum = navigator::openAlbum,
                onOpenAlbumWithAnchor = onOpenAlbumWithZoom,
                onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
                currentPlayingSongId = trackIndicator.songId,
                isPlaying = trackIndicator.isPlaying,
                localTechFilter = localTechFilter,
                localTechFacets = localTechFacets,
                filteredLocalSongs = filteredLocalSongs,
                onUpdateLocalTechFilter = libraryBrowseViewModel::updateLocalTechFilter,
                onPlayLocalSongsAtIndex = { songs, idx -> libraryBrowseViewModel.playSongs(songs, startIndex = idx) },
                onScrollMinimizedChanged = navState::updateDockMinimized,
                handleSystemBack = false,
                scrollStates = scrollStates,
                pluginLibrary = scopedPluginLibrary,
                onOpenPluginAuth = openPluginAuth,
                onLoadMorePluginAlbums = libraryBrowseViewModel::loadMorePluginSavedAlbums,
            )
        }

        LibrarySubPage.GENRE_ALBUMS -> {
            val selectedGenre by libraryBrowseViewModel.selectedGenre.collectAsStateWithLifecycle()
            val pagedGenreAlbums = libraryBrowseViewModel.pagedGenreAlbums.collectAsLazyPagingItems()

            LibraryGenreAlbumsScreen(
                selectedGenreName = selectedGenre,
                pagedGenreAlbums = pagedGenreAlbums,
                onBack = navigator::popRoute,
                onOpenAlbum = navigator::openAlbum,
                onOpenAlbumWithAnchor = onOpenAlbumWithZoom,
                onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
                onScrollMinimizedChanged = navState::updateDockMinimized,
                handleSystemBack = false,
                scrollStates = scrollStates,
            )
        }

        LibrarySubPage.ALL_ARTISTS -> {
            if (activeServer.isPlugin) {
                LaunchedEffect(
                    activeServer.id,
                    scopedPluginLibrary?.isLoggedIn,
                    scopedPluginLibrary?.authRevision,
                ) {
                    if (scopedPluginLibrary?.isLoggedIn == true) {
                        libraryBrowseViewModel.ensurePluginFollowedArtistsLoaded()
                    }
                }

                LibraryArtistsScreen(
                    artists = scopedPluginLibrary?.followedArtists ?: persistentListOf(),
                    sortedArtists = scopedPluginLibrary?.sortedFollowedArtists ?: persistentListOf(),
                    artistLetterIndexMap = scopedPluginLibrary?.followedArtistLetterMap ?: persistentMapOf(),
                    onBack = navigator::popRoute,
                    onOpenArtist = navigator::openArtist,
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    listState = scrollStates.artistsListState,
                    isPluginSource = true,
                    showPluginSignInPrompt = scopedPluginLibrary?.showSignInPrompt == true,
                    isLoadingPluginArtists = scopedPluginLibrary?.isLoadingArtists == true,
                    hasMorePluginArtists = scopedPluginLibrary?.let { it.isLoggedIn && !it.artistsEnd } == true,
                    canUnfollowPluginArtist = scopedPluginLibrary?.capabilities?.supportsCollectionSaveMutation == true,
                    onOpenPluginAuth = openPluginAuth,
                    onLoadMorePluginArtists = libraryBrowseViewModel::loadMorePluginFollowedArtists,
                    onToggleFavoriteArtist = libraryBrowseViewModel::toggleFavoriteArtist,
                )
            } else {
                val overview by libraryBrowseViewModel.libraryOverview.collectAsStateWithLifecycle()

                LibraryArtistsScreen(
                    artists = overview.artists,
                    sortedArtists = overview.sortedArtists,
                    artistLetterIndexMap = overview.artistLetterIndexMap,
                    onBack = navigator::popRoute,
                    onOpenArtist = navigator::openArtist,
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    listState = scrollStates.artistsListState,
                )
            }
        }

        LibrarySubPage.ALL_PLAYLISTS -> {
            if (activeServer.isPlugin) {
                val devicePlaylists by libraryBrowseViewModel.devicePlaylists.collectAsStateWithLifecycle()
                LaunchedEffect(
                    activeServer.id,
                    scopedPluginLibrary?.isLoggedIn,
                    scopedPluginLibrary?.authRevision,
                ) {
                    if (scopedPluginLibrary?.isLoggedIn == true) {
                        libraryBrowseViewModel.ensurePluginPlaylistsLoaded()
                    }
                }

                LibraryPlaylistsScreen(
                    activeServer = activeServer,
                    playlists = devicePlaylists,
                    onBack = navigator::popRoute,
                    onOpenPlaylist = navigator::openPlaylist,
                    onPlayPlaylistQuick = libraryBrowseViewModel::playPlaylistByFetch,
                    onPlayPlaylistNext = libraryBrowseViewModel::playPlaylistNextByFetch,
                    onPlayPlaylistLater = libraryBrowseViewModel::playPlaylistLaterByFetch,
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    listState = scrollStates.playlistsListState,
                    pluginLibrary = scopedPluginLibrary,
                    onOpenPluginAuth = openPluginAuth,
                    onLoadMorePluginPlaylists = libraryBrowseViewModel::loadMorePluginPlaylists,
                    onUnsubscribePluginPlaylist = libraryBrowseViewModel::toggleSubscribePluginPlaylist,
                    onRenamePluginPlaylist = libraryBrowseViewModel::renamePluginPlaylist,
                    onDeletePluginPlaylist = libraryBrowseViewModel::deletePluginPlaylist,
                )
            } else {
                val overview by libraryBrowseViewModel.libraryOverview.collectAsStateWithLifecycle()

                LibraryPlaylistsScreen(
                    activeServer = activeServer,
                    playlists = overview.playlists,
                    onBack = navigator::popRoute,
                    onOpenPlaylist = navigator::openPlaylist,
                    onPlayPlaylistQuick = libraryBrowseViewModel::playPlaylistByFetch,
                    onPlayPlaylistNext = libraryBrowseViewModel::playPlaylistNextByFetch,
                    onPlayPlaylistLater = libraryBrowseViewModel::playPlaylistLaterByFetch,
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    listState = scrollStates.playlistsListState,
                )
            }
        }

        LibrarySubPage.ALL_GENRES -> {
            val genres by libraryBrowseViewModel.libraryGenres.collectAsStateWithLifecycle()

            LibraryGenresScreen(
                genres = genres,
                onBack = navigator::popRoute,
                onOpenGenre = navigator::openGenre,
                onScrollMinimizedChanged = navState::updateDockMinimized,
                handleSystemBack = false,
                listState = scrollStates.genresListState,
            )
        }

        LibrarySubPage.STARRED -> {
            val selectedCategory by libraryBrowseViewModel.selectedFavoritesCategory.collectAsStateWithLifecycle()
            val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()

            if (activeServer.isPlugin) {
                LaunchedEffect(
                    activeServer.id,
                    scopedPluginLibrary?.isLoggedIn,
                    scopedPluginLibrary?.authRevision,
                ) {
                    if (scopedPluginLibrary?.isLoggedIn == true) {
                        libraryBrowseViewModel.ensurePluginLibraryRootLoaded()
                        libraryBrowseViewModel.ensurePluginLikedSongsLoaded()
                    }
                }

                LibraryStarredScreen(
                    starredSongs = scopedPluginLibrary?.likedSongs ?: persistentListOf(),
                    starredAlbums = scopedPluginLibrary?.savedAlbums ?: persistentListOf(),
                    starredArtists = scopedPluginLibrary?.followedArtists ?: persistentListOf(),
                    selectedCategory = selectedCategory,
                    onSelectCategory = libraryBrowseViewModel::selectFavoritesCategory,
                    currentPlayingSongId = trackIndicator.songId,
                    isPlaying = trackIndicator.isPlaying,
                    onBack = navigator::popRoute,
                    onPlaySongsAtIndex = { songs, startIndex, shuffle ->
                        libraryBrowseViewModel.playPluginLikedSongs(
                            songs = songs,
                            startIndex = startIndex,
                            shuffle = shuffle,
                        )
                    },
                    onOpenAlbum = navigator::openAlbum,
                    onOpenAlbumWithAnchor = onOpenAlbumWithZoom,
                    onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
                    onOpenArtist = navigator::openArtist,
                    onToggleFavoriteAlbum = libraryBrowseViewModel::toggleFavoriteAlbum,
                    onToggleFavoriteArtist = libraryBrowseViewModel::toggleFavoriteArtist,
                    onEnsureFresh = {
                        libraryBrowseViewModel.ensurePluginLibraryRootLoaded()
                        libraryBrowseViewModel.ensurePluginLikedSongsLoaded()
                    },
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    gridState = scrollStates.starredGridState,
                    showPluginSignInPrompt = scopedPluginLibrary?.showSignInPrompt == true,
                    onOpenPluginAuth = openPluginAuth,
                    isPluginSource = true,
                    starredSongsTotalCount = scopedPluginLibrary?.effectiveLikedSongCount ?: 0,
                    hasMorePluginSongs = scopedPluginLibrary?.let { it.isLoggedIn && !it.likedSongsEnd } == true,
                    isLoadingPluginSongs = scopedPluginLibrary?.isLoadingLikedSongs == true,
                    onLoadMorePluginSongs = libraryBrowseViewModel::loadMorePluginLikedSongs,
                    hasMorePluginAlbums = scopedPluginLibrary?.let { it.isLoggedIn && !it.albumsEnd } == true,
                    isLoadingPluginAlbums = scopedPluginLibrary?.isLoadingAlbums == true,
                    onLoadMorePluginAlbums = libraryBrowseViewModel::loadMorePluginSavedAlbums,
                    hasMorePluginArtists = scopedPluginLibrary?.let { it.isLoggedIn && !it.artistsEnd } == true,
                    isLoadingPluginArtists = scopedPluginLibrary?.isLoadingArtists == true,
                    onLoadMorePluginArtists = libraryBrowseViewModel::loadMorePluginFollowedArtists,
                    subscribedPodcasts = scopedPluginLibrary?.subscribedPodcasts ?: persistentListOf(),
                    supportsPodcasts = scopedPluginLibrary?.supportsPodcastFeature == true,
                    hasMorePluginPodcasts = scopedPluginLibrary?.let { it.isLoggedIn && !it.subscribedPodcastsEnd } == true,
                    isLoadingPluginPodcasts = scopedPluginLibrary?.isLoadingSubscribedPodcasts == true,
                    onLoadMorePluginPodcasts = libraryBrowseViewModel::loadMorePluginSubscribedPodcasts,
                    onOpenPodcast = navigator::openPodcast,
                    onPlayPodcastLatest = libraryBrowseViewModel::playPodcastLatestByFetch,
                    canToggleSubscribePodcast = { _ ->
                        scopedPluginLibrary?.isLoggedIn == true &&
                            scopedPluginLibrary.capabilities.supportsCollectionSaveMutation
                    },
                    isPodcastSubscribed = { podcast ->
                        scopedPluginLibrary?.isPodcastSubscribed(podcast) ?: podcast.subscribed
                    },
                    onToggleSubscribePodcast = libraryBrowseViewModel::toggleSubscribePluginPodcast,
                    favoriteCustomSections = scopedPluginLibrary?.favoriteCustomSections ?: persistentListOf(),
                    customSectionStates = scopedPluginLibrary?.customSections ?: persistentMapOf(),
                    onEnsureCustomSectionLoaded = { section, force ->
                        libraryBrowseViewModel.ensurePluginCustomSectionLoaded(section, force = force)
                    },
                    onLoadMoreCustomSection = libraryBrowseViewModel::loadMorePluginCustomSection,
                    onPlayPodcastEpisode = libraryBrowseViewModel::playPodcastEpisode,
                    onOpenPlaylist = navigator::openPlaylist,
                    onPlayPlaylistQuick = libraryBrowseViewModel::playPlaylistByFetch,
                    onPlayPlaylistNext = libraryBrowseViewModel::playPlaylistNextByFetch,
                    onPlayPlaylistLater = libraryBrowseViewModel::playPlaylistLaterByFetch,
                )
            } else {
                val starred by libraryBrowseViewModel.starredItems.collectAsStateWithLifecycle()

                LibraryStarredScreen(
                    starredSongs = starred.songs,
                    starredAlbums = starred.albums,
                    starredArtists = starred.artists,
                    selectedCategory = selectedCategory,
                    onSelectCategory = libraryBrowseViewModel::selectFavoritesCategory,
                    currentPlayingSongId = trackIndicator.songId,
                    isPlaying = trackIndicator.isPlaying,
                    onBack = navigator::popRoute,
                    onPlaySongsAtIndex = { songs, startIndex, shuffle ->
                        libraryBrowseViewModel.playSongs(songs, startIndex = startIndex, shuffle = shuffle)
                    },
                    onOpenAlbum = navigator::openAlbum,
                    onOpenAlbumWithAnchor = onOpenAlbumWithZoom,
                    onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
                    onOpenArtist = navigator::openArtist,
                    onToggleFavoriteAlbum = libraryBrowseViewModel::toggleFavoriteAlbum,
                    onToggleFavoriteArtist = libraryBrowseViewModel::toggleFavoriteArtist,
                    onEnsureFresh = { libraryBrowseViewModel.ensureStarredFresh(force = false) },
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    gridState = scrollStates.starredGridState,
                )
            }
        }

        LibrarySubPage.MUSIC_FOLDERS -> {
            if (activeServer.isLocalFolder) {
                val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()
                val localFolders by serverSessionViewModel.activeLocalFolders.collectAsStateWithLifecycle()
                val localDirectoryListing by libraryBrowseViewModel.localDirectoryListing.collectAsStateWithLifecycle()
                val localFolderLocation by libraryBrowseViewModel.localFolderLocation.collectAsStateWithLifecycle()
                val localDirectorySortMode by libraryBrowseViewModel.localDirectorySortMode.collectAsStateWithLifecycle()

                LibraryMusicFoldersScreen(
                    activeServer = activeServer,
                    currentPlayingSongId = trackIndicator.songId,
                    isPlaying = trackIndicator.isPlaying,
                    onBack = navigator::popRoute,
                    localFolders = localFolders,
                    localDirectoryListing = localDirectoryListing,
                    localFolderLocation = localFolderLocation,
                    localDirectorySortMode = localDirectorySortMode,
                    onSelectLocalFolderLocation = libraryBrowseViewModel::selectLocalFolderLocation,
                    onSetLocalDirectorySortMode = libraryBrowseViewModel::setLocalDirectorySortMode,
                    onLocateCurrentPlayingInLocalFolders = libraryBrowseViewModel::locateCurrentPlayingInLocalFolders,
                    onPlayLocalDirectory = { recursive -> libraryBrowseViewModel.playLocalDirectory(includeSubdirectories = recursive) },
                    onPlayLocalSongsAtIndex = { songs, idx -> libraryBrowseViewModel.playSongs(songs, startIndex = idx) },
                    onOpenLocalSourceManagement = { navState.openServersFrom(AppShellModalOverlay.NONE) },
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    listState = scrollStates.foldersListState,
                )
            } else {
                val overview by libraryBrowseViewModel.libraryOverview.collectAsStateWithLifecycle()

                LibraryMusicFoldersScreen(
                    activeServer = activeServer,
                    musicFolders = overview.musicFolders,
                    onBack = navigator::popRoute,
                    onSelectMusicFolder = serverSessionViewModel::selectMusicFolder,
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    listState = scrollStates.foldersListState,
                )
            }
        }

        LibrarySubPage.ALL_PODCASTS -> {
            LibraryPodcastsScreen(
                subscribedPodcasts = scopedPluginLibrary?.subscribedPodcasts ?: persistentListOf(),
                recommendPodcasts = scopedPluginLibrary?.recommendPodcasts ?: persistentListOf(),
                supportsSubscribedPodcasts = scopedPluginLibrary?.capabilities?.supportsUserSubscribedPodcasts == true,
                supportsRecommendPodcasts = scopedPluginLibrary?.capabilities?.supportsRecommendPodcasts == true,
                showPluginSignInPrompt = scopedPluginLibrary?.showSignInPrompt == true,
                isLoadingSubscribed = scopedPluginLibrary?.isLoadingSubscribedPodcasts == true,
                hasMoreSubscribed = scopedPluginLibrary?.let { it.isLoggedIn && !it.subscribedPodcastsEnd } == true,
                isLoadingRecommend = scopedPluginLibrary?.isLoadingRecommendPodcasts == true,
                hasMoreRecommend = scopedPluginLibrary?.let { !it.recommendPodcastsEnd } == true,
                canToggleSubscribe = scopedPluginLibrary?.isLoggedIn == true &&
                    scopedPluginLibrary.capabilities.supportsCollectionSaveMutation,
                isPodcastSubscribed = { podcast ->
                    scopedPluginLibrary?.isPodcastSubscribed(podcast) ?: podcast.subscribed
                },
                onEnsureLoaded = {
                    if (scopedPluginLibrary?.capabilities?.supportsUserSubscribedPodcasts == true &&
                        scopedPluginLibrary.isLoggedIn
                    ) {
                        libraryBrowseViewModel.ensurePluginSubscribedPodcastsLoaded()
                    }
                    if (scopedPluginLibrary?.capabilities?.supportsRecommendPodcasts == true) {
                        libraryBrowseViewModel.ensurePluginRecommendPodcastsLoaded()
                    }
                },
                onLoadMoreSubscribed = libraryBrowseViewModel::loadMorePluginSubscribedPodcasts,
                onLoadMoreRecommend = libraryBrowseViewModel::loadMorePluginRecommendPodcasts,
                onOpenPodcast = navigator::openPodcast,
                onPlayPodcastLatest = libraryBrowseViewModel::playPodcastLatestByFetch,
                onToggleSubscribe = if (activeServer.isPlugin) {
                    libraryBrowseViewModel::toggleSubscribePluginPodcast
                } else {
                    null
                },
                onOpenPluginAuth = openPluginAuth,
                onBack = navigator::popRoute,
                onScrollMinimizedChanged = navState::updateDockMinimized,
                handleSystemBack = false,
                gridState = scrollStates.podcastsGridState,
            )
        }

        is LibrarySubPage.CUSTOM_SECTION -> {
            val sectionSpec = scopedPluginLibrary?.librarySections
                ?.firstOrNull { it.id == subPage.sectionId }
            if (sectionSpec == null) {
                LaunchedEffect(subPage.sectionId) {
                    navigator.popRoute()
                }
            } else {
                val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()
                val sectionState = scopedPluginLibrary.customSections[sectionSpec.id]
                    ?: PluginCustomLibrarySectionState()
                PluginCustomLibrarySectionScreen(
                    section = sectionSpec,
                    sectionState = sectionState,
                    showPluginSignInPrompt = scopedPluginLibrary.showSignInPrompt,
                    currentPlayingSongId = trackIndicator.songId,
                    isPlaying = trackIndicator.isPlaying,
                    canToggleSubscribePodcast = { _ ->
                        scopedPluginLibrary.isLoggedIn &&
                            scopedPluginLibrary.capabilities.supportsCollectionSaveMutation
                    },
                    isPodcastSubscribed = { podcast ->
                        scopedPluginLibrary.isPodcastSubscribed(podcast)
                    },
                    onEnsureLoaded = { force ->
                        libraryBrowseViewModel.ensurePluginCustomSectionLoaded(sectionSpec, force = force)
                    },
                    onLoadMore = {
                        libraryBrowseViewModel.loadMorePluginCustomSection(sectionSpec)
                    },
                    onPlaySongsAtIndex = { songs, startIndex, shuffle ->
                        libraryBrowseViewModel.playSongs(songs, startIndex = startIndex, shuffle = shuffle)
                    },
                    onPlayPodcastEpisode = libraryBrowseViewModel::playPodcastEpisode,
                    onOpenAlbum = navigator::openAlbum,
                    onOpenAlbumWithAnchor = onOpenAlbumWithZoom,
                    onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
                    onOpenArtist = navigator::openArtist,
                    onOpenPlaylist = navigator::openPlaylist,
                    onPlayPlaylistQuick = libraryBrowseViewModel::playPlaylistByFetch,
                    onPlayPlaylistNext = libraryBrowseViewModel::playPlaylistNextByFetch,
                    onPlayPlaylistLater = libraryBrowseViewModel::playPlaylistLaterByFetch,
                    onOpenPodcast = navigator::openPodcast,
                    onPlayPodcastLatest = libraryBrowseViewModel::playPodcastLatestByFetch,
                    onToggleSubscribePodcast = libraryBrowseViewModel::toggleSubscribePluginPodcast,
                    onOpenPluginAuth = openPluginAuth?.let { fn -> { _ -> fn() } },
                    onBack = navigator::popRoute,
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    gridState = scrollStates.gridStateForCustomSection(sectionSpec.id),
                )
            }
        }
    }

    if (activeServer.isPlugin && pluginViewModel != null) {
        PluginActiveAuthSheetHost(
            visible = showPluginAuthSheet,
            activeServerId = activeServer.id,
            pluginViewModel = pluginViewModel,
            onDismissRequest = { showPluginAuthSheet = false },
        )
    }
}

@Composable
private fun AlbumDetailRouteHost(
    serverId: ServerId,
    albumId: String,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    onBack: () -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    isZoomTransitioning: Boolean = false,
    hideHeroArtworkProvider: (() -> Boolean)? = null,
    hideHeroShadowProvider: (() -> Boolean)? = null,
    topChromeAlphaProvider: (() -> Float)? = null,
    onHeroArtworkLocalBoundsChanged: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    zoomController: AlbumZoomController? = null,
) {
    val albumStateFlow = remember(libraryBrowseViewModel, serverId, albumId) {
        libraryBrowseViewModel.observeAlbumRouteState(serverId, albumId)
    }
    val albumRouteState by albumStateFlow.collectAsStateWithLifecycle()
    val albumPaginationFlow = remember(libraryBrowseViewModel, serverId, albumId) {
        libraryBrowseViewModel.observePluginAlbumPaginationState(serverId, albumId)
    }
    val albumPagination by albumPaginationFlow.collectAsStateWithLifecycle()
    val pluginLibrary = if (serverId.isPluginId) {
        libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val pluginViewModel: PluginSourceViewModel? = if (serverId.isPluginId) viewModel() else null
    var showPluginAuthSheet by rememberSaveable(serverId.value, albumId) { mutableStateOf(false) }
    var pluginAuthInitialTab by remember(serverId.value, albumId) { mutableStateOf<PluginAuthTab?>(null) }
    val scopedPluginLibrary = pluginLibrary?.takeIf { it.serverId == serverId }
    val effectiveAlbumDetail = remember(albumRouteState.detail, scopedPluginLibrary?.likedSongIds) {
        val detail = albumRouteState.detail ?: return@remember null
        val likedIds = scopedPluginLibrary?.likedSongIds ?: return@remember detail
        detail.copy(songs = detail.songs.withPluginLikedOverlay(likedIds))
    }
    val canFavoriteAlbum = !serverId.isPluginId ||
        (scopedPluginLibrary?.isLoggedIn == true && scopedPluginLibrary.capabilities.supportsCollectionSaveMutation)
    val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()
    val offlineMode by uiSettingsViewModel.offlineMode.collectAsStateWithLifecycle()
    val downloadedSongIds by downloadsViewModel.downloadedSongIds.collectAsStateWithLifecycle()
    val sourceProbe: PlayerSourceProbeViewModel = viewModel()
    val albumQualityBadge = rememberAlbumQualityBadge(
        songs = effectiveAlbumDetail?.songs.orEmpty(),
        offlineMode = offlineMode,
        isZoomTransitioning = isZoomTransitioning,
        cachedTracks = sourceProbe::cachedTracks,
        probeTracks = sourceProbe::tracks,
    )

    AlbumDetailScreen(
        albumSummary = albumRouteState.summary,
        albumDetail = effectiveAlbumDetail,
        isLoading = albumRouteState.isLoading,
        errorMessage = albumRouteState.errorMessage,
        errorRemediation = albumRouteState.errorRemediation,
        onRetry = { libraryBrowseViewModel.refreshAlbumRoute(serverId, albumId) },
        onOpenPluginAuth = if (serverId.isPluginId) {
            { tab ->
                pluginAuthInitialTab = tab
                showPluginAuthSheet = true
            }
        } else {
            null
        },
        hasMoreSongs = serverId.isPluginId && albumPagination.hasMoreSongs,
        isLoadingMoreSongs = serverId.isPluginId && albumPagination.isLoadingMoreSongs,
        loadMoreSongsError = if (serverId.isPluginId) albumPagination.songsLoadMoreError else null,
        onLoadMoreSongs = if (serverId.isPluginId) {
            { libraryBrowseViewModel.loadMorePluginAlbumSongs(serverId, albumId) }
        } else {
            null
        },
        currentPlayingSongId = trackIndicator.songId,
        isPlaying = trackIndicator.isPlaying,
        onBack = onBack,
        onPlayAlbum = libraryBrowseViewModel::playAlbum,
        onGoToArtists = onGoToArtists,
        offlineMode = offlineMode,
        downloadedSongIds = downloadedSongIds,
        onDownloadAlbum = downloadsViewModel::downloadAlbum,
        onToggleFavoriteAlbum = if (canFavoriteAlbum) libraryBrowseViewModel::toggleFavoriteAlbum else null,
        onPlayAlbumNext = libraryBrowseViewModel::playAlbumNext,
        onPlayAlbumLater = libraryBrowseViewModel::playAlbumLater,
        handleSystemBack = false,
        onScrollMinimizedChanged = navState::updateDockMinimized,
        albumQualityBadge = albumQualityBadge,
        isZoomTransitioning = isZoomTransitioning,
        hideHeroArtworkProvider = hideHeroArtworkProvider,
        hideHeroShadowProvider = hideHeroShadowProvider,
        topChromeAlphaProvider = topChromeAlphaProvider,
        onHeroArtworkLocalBoundsChanged = onHeroArtworkLocalBoundsChanged,
        zoomController = zoomController,
    )

    if (serverId.isPluginId && pluginViewModel != null) {
        PluginActiveAuthSheetHost(
            visible = showPluginAuthSheet,
            activeServerId = serverId,
            pluginViewModel = pluginViewModel,
            initialTab = pluginAuthInitialTab,
            onDismissRequest = {
                showPluginAuthSheet = false
                pluginAuthInitialTab = null
            },
            onAuthChanged = { libraryBrowseViewModel.refreshAlbumRoute(serverId, albumId) },
        )
    }
}

@Composable
private fun ArtistDetailRouteHost(
    entryId: Long,
    serverId: ServerId,
    artistId: String,
    detailScrollStates: BrowseDetailScrollStates,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navState: AppShellNavigationState,
    navigator: BrowseNavigator,
    onOpenAlbumWithZoom: (Album, AlbumZoomAnchor) -> Unit,
) {
    val artistStateFlow = remember(libraryBrowseViewModel, serverId, artistId) {
        libraryBrowseViewModel.observeArtistRouteState(serverId, artistId)
    }
    val artistRouteState by artistStateFlow.collectAsStateWithLifecycle()
    val artistPaginationFlow = remember(libraryBrowseViewModel, serverId, artistId) {
        libraryBrowseViewModel.observePluginArtistPaginationState(serverId, artistId)
    }
    val artistPagination by artistPaginationFlow.collectAsStateWithLifecycle()
    val pluginLibrary = if (serverId.isPluginId) {
        libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val pluginViewModel: PluginSourceViewModel? = if (serverId.isPluginId) viewModel() else null
    var showPluginAuthSheet by rememberSaveable(serverId.value, artistId) { mutableStateOf(false) }
    var pluginAuthInitialTab by remember(serverId.value, artistId) { mutableStateOf<PluginAuthTab?>(null) }
    val scopedPluginLibrary = pluginLibrary?.takeIf { it.serverId == serverId }
    val canFavoriteArtist = !serverId.isPluginId ||
        (scopedPluginLibrary?.isLoggedIn == true && scopedPluginLibrary.capabilities.supportsCollectionSaveMutation)
    val listState = remember(entryId) { detailScrollStates.listStateFor(entryId) }
    val persistedSortOrder by libraryBrowseViewModel.selectedArtistAlbumSortOrder.collectAsStateWithLifecycle()

    DisposableEffect(entryId) {
        onDispose {
            if (navState.backStack.none { it.id == entryId }) {
                detailScrollStates.remove(entryId)
            }
        }
    }

    ArtistDetailScreen(
        artistSummary = artistRouteState.summary,
        artistDetail = artistRouteState.detail,
        isLoading = artistRouteState.isLoading,
        onBack = navigator::popRoute,
        onOpenAlbum = navigator::openAlbum,
        onOpenAlbumWithAnchor = onOpenAlbumWithZoom,
        onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
        onGoToArtists = navigator::openArtists,
        onToggleFavoriteArtist = if (canFavoriteArtist) libraryBrowseViewModel::toggleFavoriteArtist else null,
        onScrollMinimizedChanged = navState::updateDockMinimized,
        handleSystemBack = false,
        listState = listState,
        selectedSortOrderOverride = persistedSortOrder,
        onSelectedSortOrderChange = { nextOrder ->
            detailScrollStates.updateArtistSortOrder(entryId, nextOrder)
            libraryBrowseViewModel.selectArtistAlbumSortOrder(nextOrder)
        },
        hasMoreAlbums = serverId.isPluginId && artistPagination.hasMoreAlbums,
        isLoadingMoreAlbums = serverId.isPluginId && artistPagination.isLoadingMoreAlbums,
        loadMoreAlbumsError = if (serverId.isPluginId) artistPagination.albumsLoadMoreError else null,
        onLoadMoreAlbums = if (serverId.isPluginId) {
            { libraryBrowseViewModel.loadMorePluginArtistAlbums(serverId, artistId) }
        } else {
            null
        },
        errorMessage = artistRouteState.errorMessage,
        errorRemediation = artistRouteState.errorRemediation,
        onRetry = { libraryBrowseViewModel.refreshArtistRoute(serverId, artistId) },
        onOpenPluginAuth = if (serverId.isPluginId) {
            { tab ->
                pluginAuthInitialTab = tab
                showPluginAuthSheet = true
            }
        } else {
            null
        },
    )

    if (serverId.isPluginId && pluginViewModel != null) {
        PluginActiveAuthSheetHost(
            visible = showPluginAuthSheet,
            activeServerId = serverId,
            pluginViewModel = pluginViewModel,
            initialTab = pluginAuthInitialTab,
            onDismissRequest = {
                showPluginAuthSheet = false
                pluginAuthInitialTab = null
            },
            onAuthChanged = { libraryBrowseViewModel.refreshArtistRoute(serverId, artistId) },
        )
    }
}

@Composable
private fun PlaylistDetailRouteHost(
    entryId: Long,
    serverId: ServerId,
    playlistId: String,
    detailScrollStates: BrowseDetailScrollStates,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navState: AppShellNavigationState,
    navigator: BrowseNavigator,
) {
    val playlistStateFlow = remember(libraryBrowseViewModel, serverId, playlistId) {
        libraryBrowseViewModel.observePlaylistRouteState(serverId, playlistId)
    }
    val playlistRouteState by playlistStateFlow.collectAsStateWithLifecycle()
    val playlistPaginationFlow = remember(libraryBrowseViewModel, serverId, playlistId) {
        libraryBrowseViewModel.observePluginPlaylistPaginationState(serverId, playlistId)
    }
    val playlistPagination by playlistPaginationFlow.collectAsStateWithLifecycle()
    val listState = remember(entryId) { detailScrollStates.listStateFor(entryId) }
    DisposableEffect(entryId) {
        onDispose {
            if (navState.backStack.none { it.id == entryId }) {
                detailScrollStates.remove(entryId)
            }
        }
    }
    val pluginLibrary = if (serverId.isPluginId) {
        libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val pluginViewModel: PluginSourceViewModel? = if (serverId.isPluginId) viewModel() else null
    var showPluginAuthSheet by rememberSaveable(serverId.value, playlistId) { mutableStateOf(false) }
    var pluginAuthInitialTab by remember(serverId.value, playlistId) { mutableStateOf<PluginAuthTab?>(null) }
    val isDeviceOnlyPlaylist = playlistRouteState.summary?.isDevicePlaylist == true ||
        playlistRouteState.detail?.playlist?.isDevicePlaylist == true ||
        (playlistId.isNotBlank() && Playlist(id = playlistId, serverId = serverId, name = "_").isDevicePlaylist)
    val isRemotePluginPlaylist = serverId.isPluginId && !isDeviceOnlyPlaylist
    val scopedPluginLibrary = pluginLibrary?.takeIf { it.serverId == serverId }
    LaunchedEffect(serverId, playlistId, isRemotePluginPlaylist, scopedPluginLibrary?.isLoggedIn, scopedPluginLibrary?.authRevision) {
        if (isRemotePluginPlaylist && scopedPluginLibrary?.isLoggedIn == true) {
            libraryBrowseViewModel.checkPluginPlaylistSaved(serverId, playlistId)
        }
    }
    val effectivePlaylistDetail = remember(playlistRouteState.detail, scopedPluginLibrary?.likedSongIds) {
        val detail = playlistRouteState.detail ?: return@remember null
        val likedIds = scopedPluginLibrary?.likedSongIds ?: return@remember detail
        detail.copy(songs = detail.songs.withPluginLikedOverlay(likedIds))
    }
    val isOwnedPluginPlaylist = isRemotePluginPlaylist && scopedPluginLibrary?.isPlaylistOwned(playlistId) == true
    val isLikedPluginPlaylist = isRemotePluginPlaylist && scopedPluginLibrary?.likedPlaylist?.id == playlistId
    val isWritablePluginPlaylist = isRemotePluginPlaylist && !isLikedPluginPlaylist && (
        isOwnedPluginPlaylist ||
            playlistRouteState.summary?.isReadOnly == false ||
            playlistRouteState.detail?.playlist?.isReadOnly == false
        )
    val canEditPluginTracks = isRemotePluginPlaylist &&
        scopedPluginLibrary?.isLoggedIn == true &&
        scopedPluginLibrary.capabilities.supportsPlaylistEditTracks &&
        isWritablePluginPlaylist
    val showPluginSubscribeAction = isRemotePluginPlaylist &&
        scopedPluginLibrary?.isLoggedIn == true &&
        scopedPluginLibrary.capabilities.supportsCollectionSaveMutation &&
        !isOwnedPluginPlaylist
    val isPluginPlaylistSubscribed = isRemotePluginPlaylist &&
        scopedPluginLibrary?.isPlaylistSubscribed(playlistId) == true
    val canDeletePluginPlaylist = isRemotePluginPlaylist &&
        scopedPluginLibrary?.isLoggedIn == true &&
        scopedPluginLibrary.capabilities.supportsPlaylistDelete &&
        isOwnedPluginPlaylist &&
        !isLikedPluginPlaylist
    val canRenamePluginPlaylist = isRemotePluginPlaylist &&
        scopedPluginLibrary?.isLoggedIn == true &&
        scopedPluginLibrary.capabilities.supportsPlaylistRename &&
        isOwnedPluginPlaylist &&
        !isLikedPluginPlaylist
    val canReorderPluginPlaylistTracks = isRemotePluginPlaylist &&
        scopedPluginLibrary?.isLoggedIn == true &&
        scopedPluginLibrary.capabilities.supportsPlaylistReorder &&
        isWritablePluginPlaylist
    val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()
    val playlistActions = LocalPlaylistActions.current

    PlaylistDetailScreen(
        playlistSummary = playlistRouteState.summary,
        playlistDetail = effectivePlaylistDetail,
        isLoading = playlistRouteState.isLoading,
        currentPlayingSongId = trackIndicator.songId,
        isPlaying = trackIndicator.isPlaying,
        onBack = navigator::popRoute,
        onPlayPlaylist = libraryBrowseViewModel::playPlaylist,
        onRemoveSongFromPlaylist = playlistActions::removeFromPlaylist,
        canEditPluginPlaylistTracks = canEditPluginTracks,
        showPluginSubscribeAction = showPluginSubscribeAction,
        isPluginPlaylistSubscribed = isPluginPlaylistSubscribed,
        onToggleSubscribePluginPlaylist = if (showPluginSubscribeAction) {
            libraryBrowseViewModel::toggleSubscribePluginPlaylist
        } else {
            null
        },
        canDeletePluginPlaylist = canDeletePluginPlaylist,
        onDeletePluginPlaylist = if (canDeletePluginPlaylist) {
            { target ->
                libraryBrowseViewModel.deletePluginPlaylist(target)
                navigator.popRoute()
            }
        } else {
            null
        },
        canRenamePluginPlaylist = canRenamePluginPlaylist,
        onRenamePluginPlaylist = if (canRenamePluginPlaylist) {
            libraryBrowseViewModel::renamePluginPlaylist
        } else {
            null
        },
        canReorderPluginPlaylistTracks = canReorderPluginPlaylistTracks,
        onReorderPluginPlaylistTrack = if (canReorderPluginPlaylistTracks) {
            libraryBrowseViewModel::reorderPluginPlaylistTrack
        } else {
            null
        },
        errorMessage = playlistRouteState.errorMessage,
        errorRemediation = playlistRouteState.errorRemediation,
        onRetry = { libraryBrowseViewModel.refreshPlaylistRoute(serverId, playlistId) },
        onOpenPluginAuth = if (serverId.isPluginId) {
            { tab ->
                pluginAuthInitialTab = tab
                showPluginAuthSheet = true
            }
        } else {
            null
        },
        onScrollMinimizedChanged = navState::updateDockMinimized,
        handleSystemBack = false,
        listState = listState,
        hasMoreSongs = isRemotePluginPlaylist && playlistPagination.hasMoreSongs,
        isLoadingMoreSongs = isRemotePluginPlaylist && playlistPagination.isLoadingMoreSongs,
        loadMoreSongsError = if (isRemotePluginPlaylist) playlistPagination.songsLoadMoreError else null,
        onLoadMoreSongs = if (isRemotePluginPlaylist) {
            { libraryBrowseViewModel.loadMorePluginPlaylistSongs(serverId, playlistId) }
        } else {
            null
        },
    )

    if (serverId.isPluginId && pluginViewModel != null) {
        PluginActiveAuthSheetHost(
            visible = showPluginAuthSheet,
            activeServerId = serverId,
            pluginViewModel = pluginViewModel,
            initialTab = pluginAuthInitialTab,
            onDismissRequest = {
                showPluginAuthSheet = false
                pluginAuthInitialTab = null
            },
            onAuthChanged = { libraryBrowseViewModel.refreshPlaylistRoute(serverId, playlistId) },
        )
    }
}

@Composable
private fun PodcastDetailRouteHost(
    entryId: Long,
    serverId: ServerId,
    podcastId: String,
    detailScrollStates: BrowseDetailScrollStates,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navState: AppShellNavigationState,
    navigator: BrowseNavigator,
) {
    val podcastStateFlow = remember(libraryBrowseViewModel, serverId, podcastId) {
        libraryBrowseViewModel.observePodcastRouteState(serverId, podcastId)
    }
    val podcastRouteState by podcastStateFlow.collectAsStateWithLifecycle()
    val podcastPaginationFlow = remember(libraryBrowseViewModel, serverId, podcastId) {
        libraryBrowseViewModel.observePluginPodcastPaginationState(serverId, podcastId)
    }
    val podcastPagination by podcastPaginationFlow.collectAsStateWithLifecycle()
    val sortOrderFlow = remember(libraryBrowseViewModel, serverId, podcastId) {
        libraryBrowseViewModel.observePodcastSortOrder(serverId, podcastId)
    }
    val sortOrder by sortOrderFlow.collectAsStateWithLifecycle()
    val listState = remember(entryId) { detailScrollStates.listStateFor(entryId) }
    DisposableEffect(entryId) {
        onDispose {
            if (navState.backStack.none { it.id == entryId }) {
                detailScrollStates.remove(entryId)
            }
        }
    }
    val pluginLibrary by libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle()
    val pluginViewModel: PluginSourceViewModel? = if (serverId.isPluginId) viewModel() else null
    var showPluginAuthSheet by rememberSaveable(serverId.value, podcastId) { mutableStateOf(false) }
    var pluginAuthInitialTab by remember(serverId.value, podcastId) { mutableStateOf<PluginAuthTab?>(null) }
    val scopedPluginLibrary = pluginLibrary.takeIf { it.serverId == serverId }
    val resolvedPodcast = podcastRouteState.detail?.podcast ?: podcastRouteState.summary
    LaunchedEffect(serverId, podcastId, resolvedPodcast?.id, scopedPluginLibrary?.isLoggedIn, scopedPluginLibrary?.authRevision) {
        if (serverId.isPluginId && scopedPluginLibrary?.isLoggedIn == true && resolvedPodcast != null) {
            libraryBrowseViewModel.checkPluginPodcastSubscribed(resolvedPodcast)
        }
    }
    val showSubscribeAction = serverId.isPluginId &&
        scopedPluginLibrary?.isLoggedIn == true &&
        scopedPluginLibrary.capabilities.supportsCollectionSaveMutation
    val isSubscribed = if (resolvedPodcast != null && scopedPluginLibrary != null) {
        scopedPluginLibrary.isPodcastSubscribed(resolvedPodcast)
    } else {
        resolvedPodcast?.subscribed == true
    }
    val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()

    PodcastDetailScreen(
        podcastSummary = podcastRouteState.summary,
        podcastDetail = podcastRouteState.detail,
        isLoading = podcastRouteState.isLoading,
        sortOrder = sortOrder,
        onSelectSortOrder = { nextOrder ->
            libraryBrowseViewModel.setPodcastSortOrder(serverId, podcastId, nextOrder)
        },
        episodeResumeMap = scopedPluginLibrary?.episodeResumeMap ?: persistentMapOf(),
        currentPlayingSongId = trackIndicator.songId,
        isPlaying = trackIndicator.isPlaying,
        onBack = navigator::popRoute,
        onPlayEpisodes = libraryBrowseViewModel::playPodcastEpisodes,
        showSubscribeAction = showSubscribeAction,
        isSubscribed = isSubscribed,
        onToggleSubscribe = if (showSubscribeAction) {
            libraryBrowseViewModel::toggleSubscribePluginPodcast
        } else {
            null
        },
        onScrollMinimizedChanged = navState::updateDockMinimized,
        handleSystemBack = false,
        listState = listState,
        hasMoreEpisodes = serverId.isPluginId && podcastPagination.hasMoreSongs,
        isLoadingMoreEpisodes = serverId.isPluginId && podcastPagination.isLoadingMoreSongs,
        loadMoreEpisodesError = if (serverId.isPluginId) podcastPagination.songsLoadMoreError else null,
        onLoadMoreEpisodes = if (serverId.isPluginId) {
            { libraryBrowseViewModel.loadMorePluginPodcastEpisodes(serverId, podcastId) }
        } else {
            null
        },
        errorMessage = podcastRouteState.errorMessage,
        errorRemediation = podcastRouteState.errorRemediation,
        onRetry = { libraryBrowseViewModel.refreshPodcastRoute(serverId, podcastId) },
        onOpenPluginAuth = if (serverId.isPluginId) {
            { tab ->
                pluginAuthInitialTab = tab
                showPluginAuthSheet = true
            }
        } else {
            null
        },
    )

    if (serverId.isPluginId && pluginViewModel != null) {
        PluginActiveAuthSheetHost(
            visible = showPluginAuthSheet,
            activeServerId = serverId,
            pluginViewModel = pluginViewModel,
            initialTab = pluginAuthInitialTab,
            onDismissRequest = {
                showPluginAuthSheet = false
                pluginAuthInitialTab = null
            },
            onAuthChanged = { libraryBrowseViewModel.refreshPodcastRoute(serverId, podcastId) },
        )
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
) {
    val isSearchRoot = navState.selectedTab == AmTabDestination.SEARCH && !navState.canPopBrowseRoute
    BackHandler(
        enabled = (albumZoomController.isBlockingBackNavigation || navState.canPopBrowseRoute || isSearchRoot) &&
            !navState.isModalOpen &&
            !contextMenuState.isVisible &&
            !playerSheetState.isExpanded,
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
) {
    val zoomedAlbum = albumZoomController?.activeAlbum
    val isInteractiveZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase != JellyZoomPhase.CLOSING &&
        !albumZoomController.isHandingOffToNavPush &&
        zoomedAlbum != null

    if (isInteractiveZoom) {
        val currentRoute = navState.currentRoute
        if (
            currentRoute is BrowseRoute.ArtistDetail &&
            currentRoute.serverId == serverId &&
            currentRoute.artistId == ref.id
        ) {
            // Already sitting directly over this exact artist page -> zoom back smoothly!
            albumZoomController.dismissWithSpring()
            return
        }

        onEnsureAlbumPrepared(zoomedAlbum.serverId, zoomedAlbum.id)
        onOpenArtistByRef(serverId, ref)
        val outcome = navState.pushRoutePromotingParent(
            promotedRoute = BrowseRoute.AlbumDetail(zoomedAlbum.serverId, zoomedAlbum.id),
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
        is BrowseRoute.LibrarySub,
        is BrowseRoute.DailyRecommendations,
        BrowseRoute.TabRoot,
        -> Unit
    }
}
