package com.amplayer.navidrome.ui.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.ActiveTrackIndicator
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.LibraryCountsState
import com.amplayer.navidrome.ui.LibrarySongsScreen
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.LibrarySubPageScrollStates
import com.amplayer.navidrome.ui.LocalLibrarySubPageIsRootTab
import com.amplayer.navidrome.ui.ServerSessionViewModel
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.library.LibraryAlbumsScreen
import com.amplayer.navidrome.ui.library.LibraryArtistsScreen
import com.amplayer.navidrome.ui.library.LibraryGenreAlbumsScreen
import com.amplayer.navidrome.ui.library.LibraryGenresScreen
import com.amplayer.navidrome.ui.library.LibraryMusicFoldersScreen
import com.amplayer.navidrome.ui.library.LibraryPlaylistsScreen
import com.amplayer.navidrome.ui.library.LibraryStarredScreen
import com.amplayer.navidrome.ui.local.LocalFolderNavLocation
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.ui.navigation.BrowseRoute
import com.amplayer.navidrome.ui.navigation.LocalLibraryTitleZoomActiveDestinationKey
import com.amplayer.navidrome.ui.navigation.LocalLibraryTitleZoomParentRoute
import com.amplayer.navidrome.ui.navigation.libraryTitleZoomKeyForBrowseRoute
import com.amplayer.navidrome.ui.plugin.LibraryPodcastsScreen
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginCustomLibrarySectionScreen
import com.amplayer.navidrome.ui.plugin.PluginCustomLibrarySectionState
import com.amplayer.navidrome.ui.plugin.withPluginLikedOverlay
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableMap

@Composable
internal fun LibrarySubRouteHost(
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
    entryId: Long? = null,
    onBackOverride: (() -> Unit)? = null,
) {
    val handleBack = onBackOverride ?: navigator::popRoute
    val pluginLibraryState = if (activeServer.isPlugin) {
        libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val scopedPluginLibrary = pluginLibraryState?.takeIf { it.serverId == activeServer.id }
    val pluginAuthLauncher = LocalPluginAuthLauncher.current
    val openPluginAuth: (() -> Unit)? = if (activeServer.isPlugin) {
        { pluginAuthLauncher?.open(serverId = activeServer.id) }
    } else {
        null
    }

    val isRootTab = LocalLibrarySubPageIsRootTab.current
    val currentRoute = if (isRootTab) BrowseRoute.TabRoot else BrowseRoute.LibrarySub(subPage)
    val activeDestinationZoomKey = remember(currentRoute, isRootTab) {
        if (isRootTab) null else libraryTitleZoomKeyForBrowseRoute(currentRoute)
    }

    CompositionLocalProvider(
        LocalLibraryTitleZoomActiveDestinationKey provides activeDestinationZoomKey,
        LocalLibraryTitleZoomParentRoute provides currentRoute,
    ) {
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
                listState = entryId?.let(scrollStates::listStateForEntry) ?: scrollStates.songsListState,
                pluginSongs = if (activeServer.isPlugin) {
                    scopedPluginLibrary?.likedSongs ?: persistentListOf()
                } else {
                    null
                },
                pluginShowSignInPrompt = scopedPluginLibrary?.showSignInPrompt == true,
                pluginHasMore = scopedPluginLibrary?.let { it.isLoggedIn && !it.likedSongsEnd } == true,
                pluginErrorMessage = scopedPluginLibrary?.likedSongsError,
                pluginErrorRemediation = scopedPluginLibrary?.likedSongsRemediation,
                onRetryPluginSongs = { libraryBrowseViewModel.ensurePluginLikedSongsLoaded(force = true) },
                onOpenPluginAuth = openPluginAuth,
                onOpenPluginAuthWithTab = if (activeServer.isPlugin) {
                    { tab ->
                        pluginAuthLauncher?.open(
                            initialTab = tab,
                            serverId = activeServer.id,
                            onAuthChanged = { libraryBrowseViewModel.ensurePluginLikedSongsLoaded(force = true) },
                        )
                    }
                } else {
                    null
                },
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
                gridStateOverride = entryId?.let(scrollStates::gridStateForEntry),
                scrollAnchorOverride = entryId?.let(scrollStates::scrollAnchorForEntry),
                pluginLibrary = scopedPluginLibrary,
                onOpenPluginAuth = openPluginAuth,
                onOpenPluginAuthWithTab = if (activeServer.isPlugin) {
                    { tab ->
                        pluginAuthLauncher?.open(
                            initialTab = tab,
                            serverId = activeServer.id,
                            onAuthChanged = { libraryBrowseViewModel.ensurePluginSavedAlbumsLoaded(force = true) },
                        )
                    }
                } else {
                    null
                },
                onRetryPluginAlbums = { libraryBrowseViewModel.ensurePluginSavedAlbumsLoaded(force = true) },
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
                gridStateOverride = entryId?.let(scrollStates::gridStateForEntry),
                scrollAnchorOverride = entryId?.let(scrollStates::scrollAnchorForEntry),
            )
        }

        is LibrarySubPage.GENRE_DETAIL -> {
            LaunchedEffect(subPage.genreName) {
                libraryBrowseViewModel.selectGenre(subPage.genreName)
            }
            val pagedGenreAlbums = libraryBrowseViewModel.pagedGenreAlbums.collectAsLazyPagingItems()

            LibraryGenreAlbumsScreen(
                selectedGenreName = subPage.genreName,
                pagedGenreAlbums = pagedGenreAlbums,
                onBack = navigator::popRoute,
                onOpenAlbum = navigator::openAlbum,
                onOpenAlbumWithAnchor = onOpenAlbumWithZoom,
                onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
                onScrollMinimizedChanged = navState::updateDockMinimized,
                handleSystemBack = false,
                scrollStates = scrollStates,
                gridStateOverride = entryId?.let(scrollStates::gridStateForEntry),
                scrollAnchorOverride = entryId?.let(scrollStates::scrollAnchorForEntry),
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
                    listState = entryId?.let(scrollStates::listStateForEntry) ?: scrollStates.artistsListState,
                    isPluginSource = true,
                    showPluginSignInPrompt = scopedPluginLibrary?.showSignInPrompt == true,
                    isLoadingPluginArtists = scopedPluginLibrary?.isLoadingArtists == true,
                    hasMorePluginArtists = scopedPluginLibrary?.let { it.isLoggedIn && !it.artistsEnd } == true,
                    canUnfollowPluginArtist = scopedPluginLibrary?.capabilities?.supportsCollectionSaveMutation == true,
                    pluginErrorMessage = scopedPluginLibrary?.followedArtistsError,
                    pluginErrorRemediation = scopedPluginLibrary?.followedArtistsRemediation,
                    onRetryPluginArtists = { libraryBrowseViewModel.ensurePluginFollowedArtistsLoaded(force = true) },
                    onOpenPluginAuth = openPluginAuth,
                    onOpenPluginAuthWithTab = { tab ->
                        pluginAuthLauncher?.open(
                            initialTab = tab,
                            serverId = activeServer.id,
                            onAuthChanged = { libraryBrowseViewModel.ensurePluginFollowedArtistsLoaded(force = true) },
                        )
                    },
                    onLoadMorePluginArtists = libraryBrowseViewModel::loadMorePluginFollowedArtists,
                    onToggleFavoriteArtist = libraryBrowseViewModel::toggleFavoriteArtist,
                )
            } else {
                val artistsState by libraryBrowseViewModel.libraryArtists.collectAsStateWithLifecycle()

                LibraryArtistsScreen(
                    artists = artistsState.artists,
                    sortedArtists = artistsState.sortedArtists,
                    artistLetterIndexMap = artistsState.artistLetterIndexMap,
                    onBack = navigator::popRoute,
                    onOpenArtist = navigator::openArtist,
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    listState = entryId?.let(scrollStates::listStateForEntry) ?: scrollStates.artistsListState,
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
                    listState = entryId?.let(scrollStates::listStateForEntry) ?: scrollStates.playlistsListState,
                    pluginLibrary = scopedPluginLibrary,
                    onOpenPluginAuth = openPluginAuth,
                    onOpenPluginAuthWithTab = { tab ->
                        pluginAuthLauncher?.open(
                            initialTab = tab,
                            serverId = activeServer.id,
                            onAuthChanged = { libraryBrowseViewModel.ensurePluginPlaylistsLoaded(force = true) },
                        )
                    },
                    onRetryPluginPlaylists = { libraryBrowseViewModel.ensurePluginPlaylistsLoaded(force = true) },
                    onLoadMorePluginPlaylists = libraryBrowseViewModel::loadMorePluginPlaylists,
                    onUnsubscribePluginPlaylist = libraryBrowseViewModel::toggleSubscribePluginPlaylist,
                    onRenamePluginPlaylist = libraryBrowseViewModel::renamePluginPlaylist,
                    onDeletePluginPlaylist = libraryBrowseViewModel::deletePluginPlaylist,
                )
            } else {
                val playlists by libraryBrowseViewModel.libraryPlaylists.collectAsStateWithLifecycle()

                LibraryPlaylistsScreen(
                    activeServer = activeServer,
                    playlists = playlists,
                    onBack = navigator::popRoute,
                    onOpenPlaylist = navigator::openPlaylist,
                    onPlayPlaylistQuick = libraryBrowseViewModel::playPlaylistByFetch,
                    onPlayPlaylistNext = libraryBrowseViewModel::playPlaylistNextByFetch,
                    onPlayPlaylistLater = libraryBrowseViewModel::playPlaylistLaterByFetch,
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    listState = entryId?.let(scrollStates::listStateForEntry) ?: scrollStates.playlistsListState,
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
                listState = entryId?.let(scrollStates::listStateForEntry) ?: scrollStates.genresListState,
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

                val overlaidCustomSectionStates = remember(
                    scopedPluginLibrary?.customSections,
                    scopedPluginLibrary?.likedSongIds,
                ) {
                    val map = scopedPluginLibrary?.customSections ?: return@remember persistentMapOf()
                    val likedIds = scopedPluginLibrary.likedSongIds
                    if (map.isEmpty()) {
                        map
                    } else {
                        map.mapValues { (_, state) -> state.withPluginLikedOverlay(likedIds) }.toImmutableMap()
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
                    gridState = entryId?.let(scrollStates::gridStateForEntry) ?: scrollStates.starredGridState,
                    showPluginSignInPrompt = scopedPluginLibrary?.showSignInPrompt == true,
                    onOpenPluginAuth = openPluginAuth,
                    isPluginSource = true,
                    starredSongsTotalCount = scopedPluginLibrary?.effectiveLikedSongCount ?: 0,
                    hasMorePluginSongs = scopedPluginLibrary?.let { it.isLoggedIn && !it.likedSongsEnd } == true,
                    isLoadingPluginSongs = scopedPluginLibrary?.isLoadingLikedSongs == true,
                    pluginSongsError = scopedPluginLibrary?.likedSongsError,
                    pluginSongsRemediation = scopedPluginLibrary?.likedSongsRemediation,
                    onRetryPluginSongs = { libraryBrowseViewModel.ensurePluginLikedSongsLoaded(force = true) },
                    onLoadMorePluginSongs = libraryBrowseViewModel::loadMorePluginLikedSongs,
                    hasMorePluginAlbums = scopedPluginLibrary?.let { it.isLoggedIn && !it.albumsEnd } == true,
                    isLoadingPluginAlbums = scopedPluginLibrary?.isLoadingAlbums == true,
                    pluginAlbumsError = scopedPluginLibrary?.savedAlbumsError,
                    pluginAlbumsRemediation = scopedPluginLibrary?.savedAlbumsRemediation,
                    onRetryPluginAlbums = { libraryBrowseViewModel.ensurePluginSavedAlbumsLoaded(force = true) },
                    onLoadMorePluginAlbums = libraryBrowseViewModel::loadMorePluginSavedAlbums,
                    hasMorePluginArtists = scopedPluginLibrary?.let { it.isLoggedIn && !it.artistsEnd } == true,
                    isLoadingPluginArtists = scopedPluginLibrary?.isLoadingArtists == true,
                    pluginArtistsError = scopedPluginLibrary?.followedArtistsError,
                    pluginArtistsRemediation = scopedPluginLibrary?.followedArtistsRemediation,
                    onRetryPluginArtists = { libraryBrowseViewModel.ensurePluginFollowedArtistsLoaded(force = true) },
                    onLoadMorePluginArtists = libraryBrowseViewModel::loadMorePluginFollowedArtists,
                    subscribedPodcasts = scopedPluginLibrary?.subscribedPodcasts ?: persistentListOf(),
                    supportsPodcasts = scopedPluginLibrary?.supportsPodcastFeature == true,
                    hasMorePluginPodcasts = scopedPluginLibrary?.let { it.isLoggedIn && !it.subscribedPodcastsEnd } == true,
                    isLoadingPluginPodcasts = scopedPluginLibrary?.isLoadingSubscribedPodcasts == true,
                    pluginPodcastsError = scopedPluginLibrary?.subscribedPodcastsError,
                    pluginPodcastsRemediation = scopedPluginLibrary?.subscribedPodcastsRemediation,
                    onRetryPluginPodcasts = { libraryBrowseViewModel.ensurePluginSubscribedPodcastsLoaded(force = true) },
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
                    customSectionStates = overlaidCustomSectionStates,
                    onEnsureCustomSectionLoaded = { section, force ->
                        libraryBrowseViewModel.ensurePluginCustomSectionLoaded(section, force = force)
                    },
                    onLoadMoreCustomSection = libraryBrowseViewModel::loadMorePluginCustomSection,
                    onPlayPodcastEpisode = libraryBrowseViewModel::playPodcastEpisode,
                    onOpenPlaylist = navigator::openPlaylist,
                    onPlayPlaylistQuick = libraryBrowseViewModel::playPlaylistByFetch,
                    onPlayPlaylistNext = libraryBrowseViewModel::playPlaylistNextByFetch,
                    onPlayPlaylistLater = libraryBrowseViewModel::playPlaylistLaterByFetch,
                    onOpenPluginAuthWithTab = { tab: PluginAuthTab? ->
                        pluginAuthLauncher?.open(
                            initialTab = tab,
                            serverId = activeServer.id,
                            onAuthChanged = {
                                libraryBrowseViewModel.ensurePluginLibraryRootLoaded(force = true)
                                libraryBrowseViewModel.ensurePluginLikedSongsLoaded(force = true)
                                scopedPluginLibrary?.favoriteCustomSections?.forEach { section ->
                                    libraryBrowseViewModel.ensurePluginCustomSectionLoaded(section, force = true)
                                }
                            },
                        )
                    },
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
                    gridState = entryId?.let(scrollStates::gridStateForEntry) ?: scrollStates.starredGridState,
                )
            }
        }

        LibrarySubPage.MUSIC_FOLDERS -> {
            if (activeServer.isLocalFolder) {
                val routeLocation = remember { LocalFolderNavLocation() }
                val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()
                val localFolders by serverSessionViewModel.activeLocalFolders.collectAsStateWithLifecycle()
                val listingFlow = remember(activeServer.id, routeLocation) {
                    libraryBrowseViewModel.observeLocalDirectoryListingFor(activeServer.id, routeLocation)
                }
                val localDirectoryListing by listingFlow.collectAsStateWithLifecycle()
                val localDirectorySortMode by libraryBrowseViewModel.localDirectorySortMode.collectAsStateWithLifecycle()

                LibraryMusicFoldersScreen(
                    activeServer = activeServer,
                    currentPlayingSongId = trackIndicator.songId,
                    isPlaying = trackIndicator.isPlaying,
                    onBack = handleBack,
                    localFolders = localFolders,
                    localDirectoryListing = localDirectoryListing,
                    localFolderLocation = routeLocation,
                    localDirectorySortMode = localDirectorySortMode,
                    onSelectLocalFolderLocation = { loc ->
                        navigateToLocalFolderBreadcrumb(
                            activeServer = activeServer,
                            localFolders = localFolders,
                            location = loc,
                            libraryBrowseViewModel = libraryBrowseViewModel,
                            navState = navState,
                            navigator = navigator,
                        )
                    },
                    onEnterLocalFolder = { node ->
                        navigator.openLocalFolder(
                            rootId = node.rootId,
                            relativePath = node.relativePath,
                            displayTitle = node.name,
                        )
                    },
                    onSetLocalDirectorySortMode = libraryBrowseViewModel::setLocalDirectorySortMode,
                    onLocateCurrentPlayingInLocalFolders = {
                        libraryBrowseViewModel.locateCurrentPlayingInLocalFolders { loc ->
                            navigateToLocalFolderBreadcrumb(
                                activeServer = activeServer,
                                localFolders = localFolders,
                                location = loc,
                                libraryBrowseViewModel = libraryBrowseViewModel,
                                navState = navState,
                                navigator = navigator,
                            )
                        }
                    },
                    onPlayLocalDirectory = { recursive ->
                        libraryBrowseViewModel.playLocalDirectory(
                            includeSubdirectories = recursive,
                            location = routeLocation,
                        )
                    },
                    onPlayLocalSongsAtIndex = { songs, idx -> libraryBrowseViewModel.playSongs(songs, startIndex = idx) },
                    onOpenLocalSourceManagement = { navState.openServersFrom(AppShellModalOverlay.NONE) },
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    listState = entryId?.let(scrollStates::listStateForEntry)
                        ?: scrollStates.listStateForLocalFolder(rootId = null, relativePath = ""),
                )
            } else {
                val musicFolders by libraryBrowseViewModel.libraryMusicFolders.collectAsStateWithLifecycle()

                LibraryMusicFoldersScreen(
                    activeServer = activeServer,
                    musicFolders = musicFolders,
                    onBack = navigator::popRoute,
                    onSelectMusicFolder = serverSessionViewModel::selectMusicFolder,
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    listState = entryId?.let(scrollStates::listStateForEntry) ?: scrollStates.foldersListState,
                )
            }
        }

        is LibrarySubPage.LOCAL_FOLDER -> {
            if (!activeServer.isLocalFolder) {
                LaunchedEffect(activeServer.id, subPage.rootId, subPage.relativePath) {
                    navigator.popRoute()
                }
            } else {
                val routeLocation = remember(subPage.rootId, subPage.relativePath) {
                    LocalFolderNavLocation(
                        rootId = subPage.rootId,
                        relativePath = subPage.relativePath,
                    )
                }
                val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()
                val localFolders by serverSessionViewModel.activeLocalFolders.collectAsStateWithLifecycle()
                val listingFlow = remember(activeServer.id, routeLocation) {
                    libraryBrowseViewModel.observeLocalDirectoryListingFor(activeServer.id, routeLocation)
                }
                val localDirectoryListing by listingFlow.collectAsStateWithLifecycle()
                val localDirectorySortMode by libraryBrowseViewModel.localDirectorySortMode.collectAsStateWithLifecycle()

                LibraryMusicFoldersScreen(
                    activeServer = activeServer,
                    currentPlayingSongId = trackIndicator.songId,
                    isPlaying = trackIndicator.isPlaying,
                    onBack = navigator::popRoute,
                    localFolders = localFolders,
                    localDirectoryListing = localDirectoryListing,
                    localFolderLocation = routeLocation,
                    localDirectorySortMode = localDirectorySortMode,
                    onSelectLocalFolderLocation = { loc ->
                        navigateToLocalFolderBreadcrumb(
                            activeServer = activeServer,
                            localFolders = localFolders,
                            location = loc,
                            libraryBrowseViewModel = libraryBrowseViewModel,
                            navState = navState,
                            navigator = navigator,
                        )
                    },
                    onEnterLocalFolder = { node ->
                        navigator.openLocalFolder(
                            rootId = node.rootId,
                            relativePath = node.relativePath,
                            displayTitle = node.name,
                        )
                    },
                    onSetLocalDirectorySortMode = libraryBrowseViewModel::setLocalDirectorySortMode,
                    onLocateCurrentPlayingInLocalFolders = {
                        libraryBrowseViewModel.locateCurrentPlayingInLocalFolders { loc ->
                            navigateToLocalFolderBreadcrumb(
                                activeServer = activeServer,
                                localFolders = localFolders,
                                location = loc,
                                libraryBrowseViewModel = libraryBrowseViewModel,
                                navState = navState,
                                navigator = navigator,
                            )
                        }
                    },
                    onPlayLocalDirectory = { recursive ->
                        libraryBrowseViewModel.playLocalDirectory(
                            includeSubdirectories = recursive,
                            location = routeLocation,
                        )
                    },
                    onPlayLocalSongsAtIndex = { songs, idx -> libraryBrowseViewModel.playSongs(songs, startIndex = idx) },
                    onOpenLocalSourceManagement = { navState.openServersFrom(AppShellModalOverlay.NONE) },
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    pageTitle = subPage.displayTitle,
                    listState = entryId?.let(scrollStates::listStateForEntry)
                        ?: scrollStates.listStateForLocalFolder(
                            rootId = subPage.rootId,
                            relativePath = subPage.relativePath,
                        ),
                )
            }
        }

        LibrarySubPage.ALL_PODCASTS -> {
            val refreshPodcasts = {
                if (scopedPluginLibrary?.capabilities?.supportsUserSubscribedPodcasts == true &&
                    scopedPluginLibrary.isLoggedIn
                ) {
                    libraryBrowseViewModel.ensurePluginSubscribedPodcastsLoaded(force = true)
                }
                if (scopedPluginLibrary?.capabilities?.supportsRecommendPodcasts == true) {
                    libraryBrowseViewModel.ensurePluginRecommendPodcastsLoaded(force = true)
                }
            }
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
                onRefresh = refreshPodcasts,
                subscribedErrorMessage = scopedPluginLibrary?.subscribedPodcastsError,
                subscribedErrorRemediation = scopedPluginLibrary?.subscribedPodcastsRemediation,
                recommendErrorMessage = scopedPluginLibrary?.recommendPodcastsError,
                recommendErrorRemediation = scopedPluginLibrary?.recommendPodcastsRemediation,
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
                onOpenPluginAuthWithTab = if (activeServer.isPlugin) {
                    { tab ->
                        pluginAuthLauncher?.open(
                            initialTab = tab,
                            serverId = activeServer.id,
                            onAuthChanged = refreshPodcasts,
                        )
                    }
                } else {
                    null
                },
                onBack = navigator::popRoute,
                onScrollMinimizedChanged = navState::updateDockMinimized,
                handleSystemBack = false,
                gridState = entryId?.let(scrollStates::gridStateForEntry) ?: scrollStates.podcastsGridState,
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
                val rawSectionState = scopedPluginLibrary.customSections[sectionSpec.id]
                    ?: PluginCustomLibrarySectionState()
                val sectionState = remember(rawSectionState, scopedPluginLibrary.likedSongIds) {
                    rawSectionState.withPluginLikedOverlay(scopedPluginLibrary.likedSongIds)
                }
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
                    onOpenPluginAuth = { tab ->
                        pluginAuthLauncher?.open(
                            initialTab = tab,
                            serverId = activeServer.id,
                            onAuthChanged = {
                                libraryBrowseViewModel.ensurePluginCustomSectionLoaded(sectionSpec, force = true)
                            },
                        )
                    },
                    onBack = navigator::popRoute,
                    onScrollMinimizedChanged = navState::updateDockMinimized,
                    handleSystemBack = false,
                    gridState = entryId?.let(scrollStates::gridStateForEntry)
                        ?: scrollStates.gridStateForCustomSection(sectionSpec.id),
                )
            }
        }
    }
    }
}

private fun navigateToLocalFolderBreadcrumb(
    activeServer: ServerConfig,
    localFolders: List<LocalFolderStats>,
    location: LocalFolderNavLocation,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navState: AppShellNavigationState,
    navigator: BrowseNavigator,
) {
    val rootId = location.rootId
    if (rootId == null && location.relativePath.isEmpty()) {
        libraryBrowseViewModel.selectLocalFolderLocation(LocalFolderNavLocation())
        if (navState.selectedTab == AmTabDestination.MUSIC_FOLDERS) {
            navigator.pushRoute(BrowseRoute.TabRoot)
        } else {
            navigator.openLibrarySub(LibrarySubPage.MUSIC_FOLDERS)
        }
        return
    }
    if (rootId == null) return
    val displayTitle = location.relativePath.substringAfterLast('/').ifBlank {
        localFolders.firstOrNull { it.rootId == rootId || it.uri == rootId }?.displayName
            ?: LocalFolderManifestCodec.decode(activeServer.primaryUrl)
                .firstOrNull { it.rootId == rootId || it.uri == rootId }
                ?.displayName
            ?: rootId.substringAfterLast('/').ifBlank { rootId }
    }
    navigator.openLocalFolder(
        rootId = rootId,
        relativePath = location.relativePath,
        displayTitle = displayTitle,
    )
}
