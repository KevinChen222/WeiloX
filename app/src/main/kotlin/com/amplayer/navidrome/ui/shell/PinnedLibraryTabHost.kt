package com.amplayer.navidrome.ui.shell

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.amTabDestinationIcon
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.LibrarySubPageLargeTitle
import com.amplayer.navidrome.ui.LibrarySubPageScaffold
import com.amplayer.navidrome.ui.LibrarySubPageScrollStates
import com.amplayer.navidrome.ui.LocalLibrarySubPageIsRootTab
import com.amplayer.navidrome.ui.ServerSessionViewModel
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.downloads.DownloadsScreen
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.ui.navigation.RootTabReselectOutcome
import com.amplayer.navidrome.ui.navigation.resolveRootTabReselectOutcome
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.Text

/**
 * Pure JVM mapping from a user-pinned bottom-bar [AmTabDestination] to its corresponding
 * [LibrarySubPage], or `null` for non-subpage destinations ([AmTabDestination.DOWNLOADS],
 * [AmTabDestination.LISTEN_NOW], [AmTabDestination.LIBRARY], [AmTabDestination.SEARCH]).
 */
internal fun pinnedTabToLibrarySubPage(tab: AmTabDestination): LibrarySubPage? = when (tab) {
    AmTabDestination.PLAYLISTS -> LibrarySubPage.ALL_PLAYLISTS
    AmTabDestination.ARTISTS -> LibrarySubPage.ALL_ARTISTS
    AmTabDestination.ALBUMS -> LibrarySubPage.ALL_ALBUMS
    AmTabDestination.SONGS -> LibrarySubPage.ALL_SONGS
    AmTabDestination.STARRED -> LibrarySubPage.STARRED
    AmTabDestination.GENRES -> LibrarySubPage.ALL_GENRES
    AmTabDestination.MUSIC_FOLDERS -> LibrarySubPage.MUSIC_FOLDERS
    AmTabDestination.PODCASTS -> LibrarySubPage.ALL_PODCASTS
    AmTabDestination.DOWNLOADS,
    AmTabDestination.LISTEN_NOW,
    AmTabDestination.LIBRARY,
    AmTabDestination.SEARCH,
    -> null
}

/**
 * Identifies the minimal plugin library slice a pinned Library tab should prefetch on entry so
 * switching to a single-category pinned tab (e.g. Playlists, Albums) does not fan out every
 * plugin root account endpoint.
 */
internal enum class PinnedPluginPrefetchSlice {
    PLAYLISTS,
    SAVED_ALBUMS,
    FOLLOWED_ARTISTS,
    LIKED_SONGS,
    PODCASTS,
    STARRED_ROOT,
    NONE,
}

internal fun resolvePinnedPluginPrefetchSlice(subPage: LibrarySubPage): PinnedPluginPrefetchSlice = when (subPage) {
    LibrarySubPage.ALL_PLAYLISTS -> PinnedPluginPrefetchSlice.PLAYLISTS
    LibrarySubPage.ALL_ALBUMS -> PinnedPluginPrefetchSlice.SAVED_ALBUMS
    LibrarySubPage.ALL_ARTISTS -> PinnedPluginPrefetchSlice.FOLLOWED_ARTISTS
    LibrarySubPage.ALL_SONGS -> PinnedPluginPrefetchSlice.LIKED_SONGS
    LibrarySubPage.ALL_PODCASTS -> PinnedPluginPrefetchSlice.PODCASTS
    LibrarySubPage.STARRED -> PinnedPluginPrefetchSlice.STARRED_ROOT
    else -> PinnedPluginPrefetchSlice.NONE
}

/**
 * Pure JVM capability check determining whether a user-pinned bottom-bar tab is supported by the
 * active [serverKind] and optional [pluginCapabilities], so switching between Navidrome, Local,
 * and Plugin sources degrades cleanly to an informative empty state instead of blank/broken UI.
 */
internal fun isPinnedTabSupportedForSource(
    tab: AmTabDestination,
    serverKind: ServerKind,
    supportsPodcasts: Boolean = false,
    pluginCapabilities: SourceCapabilities? = null,
    hasFavoriteCustomSections: Boolean = false,
): Boolean {
    if (!tab.isPinnableExtra) return true
    if (tab == AmTabDestination.DOWNLOADS) return true
    return when (serverKind) {
        ServerKind.SUBSONIC,
        ServerKind.LOCAL_FOLDER,
        -> tab != AmTabDestination.PODCASTS

        ServerKind.PLUGIN -> when (tab) {
            AmTabDestination.GENRES,
            AmTabDestination.MUSIC_FOLDERS,
            -> false

            AmTabDestination.PLAYLISTS -> true

            AmTabDestination.PODCASTS -> supportsPodcasts || (
                pluginCapabilities != null && (
                    pluginCapabilities.supportsPodcasts ||
                        pluginCapabilities.supportsUserSubscribedPodcasts ||
                        pluginCapabilities.supportsRecommendPodcasts
                    )
                )

            AmTabDestination.SONGS -> pluginCapabilities?.supportsUserLikedSongs != false
            AmTabDestination.ALBUMS -> pluginCapabilities?.supportsUserSavedAlbums != false
            AmTabDestination.ARTISTS -> pluginCapabilities?.supportsUserFollowedArtists != false
            AmTabDestination.STARRED -> pluginCapabilities == null ||
                pluginCapabilities.supportsUserLikedSongs ||
                pluginCapabilities.supportsUserSavedAlbums ||
                pluginCapabilities.supportsUserFollowedArtists ||
                pluginCapabilities.supportsUserSubscribedPodcasts ||
                hasFavoriteCustomSections

            else -> true
        }
    }
}

/**
 * Top-level tab host for user-pinned Library categories (Playlists, Artists, Albums, Songs,
 * Favorites, Genres, Downloads, Folders, Podcasts). Preserves per-category scroll states,
 * suppresses root back buttons, handles tap-to-scroll-to-top reselects, and degrades gracefully
 * when switching between Navidrome, Local, and Plugin sources.
 */
@Composable
internal fun PinnedLibraryTabHost(
    tab: AmTabDestination,
    activeServer: ServerConfig,
    pagedAlbums: LazyPagingItems<Album>?,
    scrollStates: LibrarySubPageScrollStates,
    downloadsListState: LazyListState,
    serverSessionViewModel: ServerSessionViewModel,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    downloadsViewModel: DownloadsViewModel,
    navState: AppShellNavigationState,
    navigator: BrowseNavigator,
    onOpenAlbumWithZoom: (Album, AlbumZoomAnchor) -> Unit,
) {
    if (tab == AmTabDestination.DOWNLOADS) {
        val downloads by downloadsViewModel.downloads.collectAsStateWithLifecycle()
        val storageStats by downloadsViewModel.storageStats.collectAsStateWithLifecycle()
        val playbackSettings by uiSettingsViewModel.playbackSettings.collectAsStateWithLifecycle()

        LaunchedEffect(activeServer.id) {
            downloadsViewModel.refreshStorageStats()
        }
        LaunchedEffect(navState, downloadsListState, tab) {
            navState.tabReselectEvents.collect { reselected ->
                if (reselected != tab) return@collect
                val outcome = resolveRootTabReselectOutcome(
                    tab = reselected,
                    firstVisibleItemIndex = downloadsListState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = downloadsListState.firstVisibleItemScrollOffset,
                    isScrollToTopInProgress = false,
                    isHomeRefreshing = false,
                )
                if (outcome == RootTabReselectOutcome.SCROLL_TO_TOP) {
                    launch { downloadsListState.animateScrollToItem(0) }
                }
            }
        }

        DownloadsScreen(
            activeServerId = activeServer.id,
            downloads = downloads,
            storageStats = storageStats,
            playbackSettings = playbackSettings,
            onBack = { navState.selectTab(AmTabDestination.LIBRARY) {} },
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
            listState = downloadsListState,
            isEmbeddedTab = true,
            onScrollMinimizedChanged = navState::updateDockMinimized,
        )
        return
    }

    val subPage = pinnedTabToLibrarySubPage(tab) ?: return
    val supportsRoomCatalog by libraryBrowseViewModel.activeSupportsFullCatalogSync.collectAsStateWithLifecycle()
    val pluginLibrary = if (activeServer.isPlugin) {
        libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle().value
            .takeIf { it.serverId == activeServer.id }
    } else {
        null
    }

    val supported = remember(
        tab,
        activeServer.kind,
        pluginLibrary?.supportsPodcastFeature,
        pluginLibrary?.capabilities,
        pluginLibrary?.favoriteCustomSections,
    ) {
        isPinnedTabSupportedForSource(
            tab = tab,
            serverKind = activeServer.kind,
            supportsPodcasts = pluginLibrary?.supportsPodcastFeature == true,
            pluginCapabilities = pluginLibrary?.capabilities,
            hasFavoriteCustomSections = pluginLibrary?.favoriteCustomSections?.isNotEmpty() == true,
        )
    }

    LaunchedEffect(
        activeServer.id,
        subPage,
        supported,
        supportsRoomCatalog,
        pluginLibrary?.isLoggedIn,
        pluginLibrary?.authRevision,
    ) {
        if (!activeServer.isPlugin || !supported || pluginLibrary?.isLoggedIn != true) return@LaunchedEffect
        when (resolvePinnedPluginPrefetchSlice(subPage)) {
            PinnedPluginPrefetchSlice.PLAYLISTS -> libraryBrowseViewModel.ensurePluginPlaylistsLoaded()
            PinnedPluginPrefetchSlice.SAVED_ALBUMS -> {
                if (!supportsRoomCatalog) libraryBrowseViewModel.ensurePluginSavedAlbumsLoaded()
            }
            PinnedPluginPrefetchSlice.FOLLOWED_ARTISTS -> {
                if (!supportsRoomCatalog) libraryBrowseViewModel.ensurePluginFollowedArtistsLoaded()
            }
            PinnedPluginPrefetchSlice.LIKED_SONGS -> {
                if (!supportsRoomCatalog) libraryBrowseViewModel.ensurePluginLikedSongsLoaded()
            }
            PinnedPluginPrefetchSlice.PODCASTS -> {
                if (pluginLibrary.capabilities.supportsUserSubscribedPodcasts) {
                    libraryBrowseViewModel.ensurePluginSubscribedPodcastsLoaded()
                }
                if (pluginLibrary.capabilities.supportsRecommendPodcasts) {
                    libraryBrowseViewModel.ensurePluginRecommendPodcastsLoaded()
                }
            }
            PinnedPluginPrefetchSlice.STARRED_ROOT -> {
                libraryBrowseViewModel.ensurePluginLibraryRootLoaded()
                libraryBrowseViewModel.ensurePluginLikedSongsLoaded()
            }
            PinnedPluginPrefetchSlice.NONE -> Unit
        }
    }

    if (!supported) {
        CompositionLocalProvider(LocalLibrarySubPageIsRootTab provides true) {
            PinnedTabUnavailableScreen(
                tab = tab,
                onOpenLibrary = { navState.selectTab(AmTabDestination.LIBRARY) {} },
            )
        }
        return
    }

    // Support tap-active-tab scroll-to-top for every pinned Library tab.
    LaunchedEffect(navState, scrollStates, tab, activeServer.isLocalFolder) {
        navState.tabReselectEvents.collect { reselected ->
            if (reselected != tab) return@collect
            when (tab) {
                AmTabDestination.PLAYLISTS -> {
                    if (resolveRootTabReselectOutcome(
                            tab = reselected,
                            firstVisibleItemIndex = scrollStates.playlistsListState.firstVisibleItemIndex,
                            firstVisibleItemScrollOffset = scrollStates.playlistsListState.firstVisibleItemScrollOffset,
                            isScrollToTopInProgress = false,
                            isHomeRefreshing = false,
                        ) == RootTabReselectOutcome.SCROLL_TO_TOP
                    ) {
                        launch { scrollStates.playlistsListState.animateScrollToItem(0) }
                    }
                }
                AmTabDestination.ARTISTS -> {
                    if (resolveRootTabReselectOutcome(
                            tab = reselected,
                            firstVisibleItemIndex = scrollStates.artistsListState.firstVisibleItemIndex,
                            firstVisibleItemScrollOffset = scrollStates.artistsListState.firstVisibleItemScrollOffset,
                            isScrollToTopInProgress = false,
                            isHomeRefreshing = false,
                        ) == RootTabReselectOutcome.SCROLL_TO_TOP
                    ) {
                        launch { scrollStates.artistsListState.animateScrollToItem(0) }
                    }
                }
                AmTabDestination.ALBUMS -> {
                    if (resolveRootTabReselectOutcome(
                            tab = reselected,
                            firstVisibleItemIndex = scrollStates.albumsGridState.firstVisibleItemIndex,
                            firstVisibleItemScrollOffset = scrollStates.albumsGridState.firstVisibleItemScrollOffset,
                            isScrollToTopInProgress = false,
                            isHomeRefreshing = false,
                        ) == RootTabReselectOutcome.SCROLL_TO_TOP
                    ) {
                        launch { scrollStates.albumsGridState.animateScrollToItem(0) }
                    }
                }
                AmTabDestination.SONGS -> {
                    if (resolveRootTabReselectOutcome(
                            tab = reselected,
                            firstVisibleItemIndex = scrollStates.songsListState.firstVisibleItemIndex,
                            firstVisibleItemScrollOffset = scrollStates.songsListState.firstVisibleItemScrollOffset,
                            isScrollToTopInProgress = false,
                            isHomeRefreshing = false,
                        ) == RootTabReselectOutcome.SCROLL_TO_TOP
                    ) {
                        launch { scrollStates.songsListState.animateScrollToItem(0) }
                    }
                }
                AmTabDestination.STARRED -> {
                    if (resolveRootTabReselectOutcome(
                            tab = reselected,
                            firstVisibleItemIndex = scrollStates.starredGridState.firstVisibleItemIndex,
                            firstVisibleItemScrollOffset = scrollStates.starredGridState.firstVisibleItemScrollOffset,
                            isScrollToTopInProgress = false,
                            isHomeRefreshing = false,
                        ) == RootTabReselectOutcome.SCROLL_TO_TOP
                    ) {
                        launch { scrollStates.starredGridState.animateScrollToItem(0) }
                    }
                }
                AmTabDestination.GENRES -> {
                    if (resolveRootTabReselectOutcome(
                            tab = reselected,
                            firstVisibleItemIndex = scrollStates.genresListState.firstVisibleItemIndex,
                            firstVisibleItemScrollOffset = scrollStates.genresListState.firstVisibleItemScrollOffset,
                            isScrollToTopInProgress = false,
                            isHomeRefreshing = false,
                        ) == RootTabReselectOutcome.SCROLL_TO_TOP
                    ) {
                        launch { scrollStates.genresListState.animateScrollToItem(0) }
                    }
                }
                AmTabDestination.MUSIC_FOLDERS -> {
                    val folderListState = if (activeServer.isLocalFolder) {
                        scrollStates.listStateForLocalFolder(rootId = null, relativePath = "")
                    } else {
                        scrollStates.foldersListState
                    }
                    if (resolveRootTabReselectOutcome(
                            tab = reselected,
                            firstVisibleItemIndex = folderListState.firstVisibleItemIndex,
                            firstVisibleItemScrollOffset = folderListState.firstVisibleItemScrollOffset,
                            isScrollToTopInProgress = false,
                            isHomeRefreshing = false,
                        ) == RootTabReselectOutcome.SCROLL_TO_TOP
                    ) {
                        launch { folderListState.animateScrollToItem(0) }
                    }
                }
                AmTabDestination.PODCASTS -> {
                    if (resolveRootTabReselectOutcome(
                            tab = reselected,
                            firstVisibleItemIndex = scrollStates.podcastsGridState.firstVisibleItemIndex,
                            firstVisibleItemScrollOffset = scrollStates.podcastsGridState.firstVisibleItemScrollOffset,
                            isScrollToTopInProgress = false,
                            isHomeRefreshing = false,
                        ) == RootTabReselectOutcome.SCROLL_TO_TOP
                    ) {
                        launch { scrollStates.podcastsGridState.animateScrollToItem(0) }
                    }
                }
                else -> Unit
            }
        }
    }

    CompositionLocalProvider(
        LocalLibrarySubPageIsRootTab provides true,
    ) {
        LibrarySubRouteHost(
            subPage = subPage,
            activeServer = activeServer,
            pagedAlbums = pagedAlbums,
            scrollStates = scrollStates,
            serverSessionViewModel = serverSessionViewModel,
            libraryBrowseViewModel = libraryBrowseViewModel,
            uiSettingsViewModel = uiSettingsViewModel,
            navState = navState,
            navigator = navigator,
            onOpenAlbumWithZoom = onOpenAlbumWithZoom,
        )
    }
}

@Composable
private fun PinnedTabUnavailableScreen(
    tab: AmTabDestination,
    onOpenLibrary: () -> Unit,
) {
    val colors = AmTheme.colors
    val listState = rememberLazyListState()
    val collapseState = rememberLargeTitleCollapseState(listState)
    val tabLabel = stringResource(tab.labelRes)
    val tabIcon = amTabDestinationIcon(tab, selected = false)

    LibrarySubPageScaffold(
        pageTitle = tabLabel,
        testTag = "pinned_tab_unavailable_${tab.wireKey}",
        collapseState = collapseState,
        onBack = onOpenLibrary,
        handleSystemBack = false,
    ) { contentPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "subpage_large_title") {
                LibrarySubPageLargeTitle(
                    title = tabLabel,
                    collapseState = collapseState,
                    bottomPadding = 8.dp,
                )
            }
            item(key = "unavailable_empty_state") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        MochiEmptyState(
                            title = stringResource(R.string.bottom_bar_tab_unavailable_title, tabLabel),
                            message = stringResource(R.string.bottom_bar_tab_unavailable_message, tabLabel),
                            icon = {
                                Image(
                                    painter = rememberVectorPainter(tabIcon),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                                    modifier = Modifier.size(40.dp),
                                )
                            },
                        )
                        WeiloMochiButton(
                            onClick = onOpenLibrary,
                            style = MochiButtonStyle.Tonal,
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            modifier = Modifier.testTag("pinned_tab_unavailable_open_library"),
                        ) {
                            Text(
                                text = stringResource(R.string.bottom_bar_tab_unavailable_open_library),
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.brandText,
                            )
                        }
                    }
                }
            }
        }
    }
}
