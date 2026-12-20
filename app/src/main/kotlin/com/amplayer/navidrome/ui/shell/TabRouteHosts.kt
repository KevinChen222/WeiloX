package com.amplayer.navidrome.ui.shell

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.compose.LazyPagingItems
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.ui.DailyRecommendationsHeroCard
import com.amplayer.navidrome.ui.DailyRecommendationsUiState
import com.amplayer.navidrome.ui.DailyRecommendationsViewModel
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.LibraryRootScreen
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.ListenNowDisplaySection
import com.amplayer.navidrome.ui.ListenNowScreen
import com.amplayer.navidrome.ui.ListenNowScrollStates
import com.amplayer.navidrome.ui.SearchScreen
import com.amplayer.navidrome.ui.ServerSessionViewModel
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.dailyRecommendationsHeroSubtitle
import com.amplayer.navidrome.ui.dailyRecommendationsRoute
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.forScope
import com.amplayer.navidrome.ui.home.HomeSectionEditorSheet
import com.amplayer.navidrome.ui.home.PluginHomeSectionEditorSheet
import com.amplayer.navidrome.ui.home.PluginHomeSectionItem
import com.amplayer.navidrome.ui.isFor
import com.amplayer.navidrome.ui.resolveEffectiveRecentShelfItems
import com.amplayer.navidrome.ui.resolveListenNowDisplaySections
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.BrowseScrollAnchor
import com.amplayer.navidrome.ui.navigation.rememberBrowseScrollAnchor
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.plugin.withPluginLikedOverlay
import com.amplayer.navidrome.ui.pluginDailyRecommendationsHeroSubtitle
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Single hoisted controller for the active plugin's Auth & Variables sheet across the signed-in
 * browse shell, replacing per-route duplicate sheet hosts while preserving route-specific
 * [initialTab] (`SETUP_REQUIRED -> VARIABLES`) and [onAuthChanged] reload callbacks.
 */
@Stable
internal class PluginAuthLauncher(
    private val defaultServerId: ServerId,
) {
    var visible by mutableStateOf(false)
        private set
    var targetServerId by mutableStateOf(defaultServerId)
        private set
    var initialTab by mutableStateOf<PluginAuthTab?>(null)
        private set
    private var onAuthChangedCallback: (() -> Unit)? = null

    fun open(
        initialTab: PluginAuthTab? = null,
        serverId: ServerId = defaultServerId,
        onAuthChanged: (() -> Unit)? = null,
    ) {
        this.targetServerId = serverId
        this.initialTab = initialTab
        this.onAuthChangedCallback = onAuthChanged
        this.visible = true
    }

    fun dismiss() {
        visible = false
        initialTab = null
        onAuthChangedCallback = null
    }

    fun notifyAuthChanged() {
        onAuthChangedCallback?.invoke()
    }
}

internal val LocalPluginAuthLauncher = staticCompositionLocalOf<PluginAuthLauncher?> { null }

@Composable
internal fun ListenNowTabHost(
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
    val homeSectionOrder by uiSettingsViewModel.homeSectionOrder.collectAsStateWithLifecycle()
    val hiddenHomeSections by uiSettingsViewModel.hiddenHomeSections.collectAsStateWithLifecycle()
    val pluginHomeSectionOrders by uiSettingsViewModel.pluginHomeSectionOrders.collectAsStateWithLifecycle()
    val activePluginHomeSectionOrder = remember(activeServer.id, activeServer.isPlugin, pluginHomeSectionOrders) {
        if (activeServer.isPlugin) {
            pluginHomeSectionOrders[activeServer.id.value] ?: persistentListOf()
        } else {
            persistentListOf()
        }
    }
    val showPlaylistsShelf = !activeServer.isPlugin && HomeSectionKey.PLAYLISTS !in hiddenHomeSections
    val showGenresShelf = !activeServer.isPlugin && HomeSectionKey.GENRES !in hiddenHomeSections
    val showStarredSongsShelf = !activeServer.isPlugin && HomeSectionKey.STARRED_SONGS !in hiddenHomeSections
    val homePlaylists = if (showPlaylistsShelf) {
        libraryBrowseViewModel.libraryPlaylists.collectAsStateWithLifecycle().value
    } else {
        persistentListOf()
    }
    val homeGenres = if (showGenresShelf) {
        libraryBrowseViewModel.libraryGenres.collectAsStateWithLifecycle().value
    } else {
        persistentListOf()
    }
    val genreCoverArtIds = if (showGenresShelf) {
        libraryBrowseViewModel.genreCoverArtIds.collectAsStateWithLifecycle().value
    } else {
        persistentMapOf()
    }
    val homeStarredSongs = if (showStarredSongsShelf) {
        libraryBrowseViewModel.starredItems.collectAsStateWithLifecycle().value.songs
    } else {
        persistentListOf()
    }
    var showHomeSectionEditor by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(activeServer.id) {
        showHomeSectionEditor = false
    }

    LaunchedEffect(activeServer.id, showGenresShelf, homeGenres) {
        if (showGenresShelf && homeGenres.isNotEmpty()) {
            libraryBrowseViewModel.ensureGenreCovers(homeGenres.map { it.name })
        }
    }

    val servers by serverSessionViewModel.servers.collectAsStateWithLifecycle()
    val routeRuntimeStates by serverSessionViewModel.routeRuntimeStates.collectAsStateWithLifecycle()
    val pluginAuthLauncher = LocalPluginAuthLauncher.current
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
    val effectiveListenNow = remember(
        activeServer.isPlugin,
        listenNowSections,
        scopedPluginLibrary?.likedSongIds,
    ) {
        if (activeServer.isPlugin && scopedPluginLibrary != null) {
            listenNowSections.withPluginLikedOverlay(scopedPluginLibrary.likedSongIds)
        } else {
            listenNowSections
        }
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
    val dailyHeroLeadSong = when {
        activeServer.isPlugin && showPluginDailyHero && scopedPluginLibrary != null ->
            scopedPluginLibrary.dailySongs?.songs?.firstOrNull()
        activeServer.isPlugin -> null
        else -> scopedDailyState.songs.firstOrNull()
    }
    val recentAccountPlaylists = remember(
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
    }
    val recentRecordedItems = remember(
        activeServer.isPlugin,
        scopedPluginLibrary?.recentlyPlayedItems,
    ) {
        if (activeServer.isPlugin && scopedPluginLibrary != null) {
            scopedPluginLibrary.recentlyPlayedItems
        } else {
            persistentListOf()
        }
    }

    ListenNowScreen(
        activeServer = activeServer,
        listenNow = effectiveListenNow,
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
        recentAccountPlaylists = recentAccountPlaylists,
        recentRecordedItems = recentRecordedItems,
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
        dailyRecommendationsLeadAlbumId = dailyHeroLeadSong?.albumId,
        dailyRecommendationsLeadCoverArtId = dailyHeroLeadSong?.coverArtId,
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
                pluginAuthLauncher?.open(
                    initialTab = tab,
                    serverId = activeServer.id,
                    onAuthChanged = libraryBrowseViewModel::refreshActiveLibrary,
                )
            }
        } else {
            null
        },
        homeSectionOrder = homeSectionOrder,
        hiddenHomeSections = hiddenHomeSections,
        pluginHomeSectionOrder = activePluginHomeSectionOrder,
        homePlaylists = homePlaylists,
        homeGenres = homeGenres,
        genreCoverArtIds = genreCoverArtIds,
        homeStarredSongs = homeStarredSongs,
        onOpenGenre = navigator::openGenre,
        onPlayArtistRadio = { artist -> libraryBrowseViewModel.playArtistRadio(artist) },
        onOpenCustomizeHome = { showHomeSectionEditor = true },
    )

    if (!activeServer.isPlugin) {
        HomeSectionEditorSheet(
            visible = showHomeSectionEditor,
            sectionOrder = homeSectionOrder,
            hiddenSections = hiddenHomeSections,
            onToggleSection = uiSettingsViewModel::toggleHomeSection,
            onReorderSections = uiSettingsViewModel::setHomeSectionOrder,
            onResetToDefault = uiSettingsViewModel::resetHomeSectionsToDefault,
            onDismiss = { showHomeSectionEditor = false },
        )
    } else {
        val recentTitle = stringResource(R.string.bm_home_shelf_recent)
        val newestTitle = stringResource(R.string.bm_home_shelf_newest)
        val frequentTitle = stringResource(R.string.bm_home_shelf_frequent)
        val favoritesTitle = stringResource(R.string.favorites_title)
        val randomTitle = stringResource(R.string.bm_home_shelf_random)
        val pluginDefaultSections = remember(
            effectiveListenNow,
            recentRecordedItems,
            effectiveRecentHistory,
            recentAccountPlaylists,
            recentTitle,
            newestTitle,
            frequentTitle,
            favoritesTitle,
            randomTitle,
        ) {
            val recentShelfItems = resolveEffectiveRecentShelfItems(
                recentRecordedItems = recentRecordedItems,
                listenNowRecentItems = effectiveListenNow.recentItems,
                listenNowRecentAlbums = effectiveListenNow.recentAlbums,
                recentHistory = effectiveRecentHistory,
                recentAccountPlaylists = recentAccountPlaylists,
            )
            resolveListenNowDisplaySections(
                listenNow = effectiveListenNow,
                effectiveNewest = persistentListOf(),
                favoritesTitle = favoritesTitle,
                recentShelfItemsOverride = recentShelfItems,
                recentTitle = recentTitle,
                newestTitle = newestTitle,
                frequentTitle = frequentTitle,
                randomTitle = randomTitle,
                applySectionCustomization = false,
                pluginSectionOrder = emptyList(),
            ).filterIsInstance<ListenNowDisplaySection.Shelf>()
                .map { PluginHomeSectionItem(id = it.spec.id, title = it.spec.title) }
                .toImmutableList()
        }
        PluginHomeSectionEditorSheet(
            visible = showHomeSectionEditor,
            sourceKey = activeServer.id.value,
            defaultSections = pluginDefaultSections,
            savedOrder = activePluginHomeSectionOrder,
            onReorderSections = { orderedIds ->
                uiSettingsViewModel.setPluginHomeSectionOrder(activeServer.id, orderedIds)
            },
            onResetToDefault = {
                uiSettingsViewModel.resetPluginHomeSectionOrder(activeServer.id)
            },
            onDismiss = { showHomeSectionEditor = false },
        )
    }
}

@Composable
internal fun LibraryTabHost(
    activeServer: ServerConfig,
    pagedAlbums: LazyPagingItems<Album>?,
    listState: LazyListState,
    scrollAnchor: BrowseScrollAnchor = rememberBrowseScrollAnchor(),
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
    val installedPlugins = if (activeServer.isPlugin) {
        val pluginViewModel: PluginSourceViewModel = viewModel()
        pluginViewModel.installedPlugins.collectAsStateWithLifecycle().value
    } else {
        persistentListOf()
    }
    val pluginLibrary by libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle()
    val pluginAuthLauncher = LocalPluginAuthLauncher.current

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
            { pluginAuthLauncher?.open(serverId = activeServer.id) }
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
        scrollAnchor = scrollAnchor,
    )
}

@Composable
internal fun SearchTabHost(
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
    val pluginAuthLauncher = LocalPluginAuthLauncher.current
    val effectivePluginSearchState = remember(
        activeServer.id,
        activeServer.isPlugin,
        pluginSearchState,
        pluginLibrary.serverId,
        pluginLibrary.likedSongIds,
    ) {
        if (activeServer.isPlugin && pluginLibrary.serverId == activeServer.id) {
            pluginSearchState.withPluginLikedOverlay(pluginLibrary.likedSongIds)
        } else {
            pluginSearchState
        }
    }
    val recentSearches by uiSettingsViewModel.recentSearches.collectAsStateWithLifecycle()
    val libraryGenres by libraryBrowseViewModel.libraryGenres.collectAsStateWithLifecycle()
    val genreCoverArtIds by libraryBrowseViewModel.genreCoverArtIds.collectAsStateWithLifecycle()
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
        genreCoverArtIds = genreCoverArtIds,
        onEnsureGenreCovers = libraryBrowseViewModel::ensureGenreCovers,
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
                pluginAuthLauncher?.open(
                    initialTab = tab,
                    serverId = activeServer.id,
                    onAuthChanged = libraryBrowseViewModel::refreshSearch,
                )
            }
        } else {
            null
        },
    )
}
