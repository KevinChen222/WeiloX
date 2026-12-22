package com.amplayer.navidrome.ui.shell

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.AlbumDetailScreen
import com.amplayer.navidrome.ui.ArtistDetailScreen
import com.amplayer.navidrome.ui.artist.*
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.PlaylistDetailScreen
import com.amplayer.navidrome.ui.PodcastDetailScreen
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseDetailScrollStates
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.ui.player.PlayerSourceProbeViewModel
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.withPluginLikedOverlay
import com.amplayer.navidrome.ui.rememberAlbumQualityBadge
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf

@Composable
internal fun AlbumDetailRouteHost(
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
    onHeroArtworkLocalBoundsChanged: ((Rect) -> Unit)? = null,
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
    val pluginAuthLauncher = LocalPluginAuthLauncher.current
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
                pluginAuthLauncher?.open(
                    initialTab = tab,
                    serverId = serverId,
                    onAuthChanged = { libraryBrowseViewModel.refreshAlbumRoute(serverId, albumId) },
                )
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
}

@Composable
internal fun ArtistDetailRouteHost(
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
    val artistExtrasFlow = remember(libraryBrowseViewModel, serverId, artistId) {
        libraryBrowseViewModel.observeArtistExtras(serverId, artistId)
    }
    val artistExtras by artistExtrasFlow.collectAsStateWithLifecycle()
    val appearsOnAlbumsFlow = remember(libraryBrowseViewModel, serverId, artistId) {
        libraryBrowseViewModel.observeArtistAppearsOnAlbums(serverId, artistId)
    }
    val appearsOnAlbums by appearsOnAlbumsFlow.collectAsStateWithLifecycle(initialValue = persistentListOf())
    val resolvedArtist = artistRouteState.detail?.artist ?: artistRouteState.summary
    LaunchedEffect(serverId, artistId, resolvedArtist?.name) {
        libraryBrowseViewModel.ensureArtistExtrasLoaded(
            serverId = serverId,
            artistId = artistId,
            artistName = resolvedArtist?.name,
            artistSeed = resolvedArtist,
        )
    }
    val pluginLibrary = if (serverId.isPluginId) {
        libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val pluginAuthLauncher = LocalPluginAuthLauncher.current
    val scopedPluginLibrary = pluginLibrary?.takeIf { it.serverId == serverId }
    val effectiveArtistSongs = remember(
        serverId.isPluginId,
        artistPagination.songs,
        scopedPluginLibrary?.likedSongIds,
    ) {
        if (!serverId.isPluginId || artistPagination.songs.isEmpty()) {
            persistentListOf()
        } else {
            val likedIds = scopedPluginLibrary?.likedSongIds
            if (likedIds != null) {
                artistPagination.songs.withPluginLikedOverlay(likedIds)
            } else {
                artistPagination.songs
            }
        }
    }
    val canFavoriteArtist = !serverId.isPluginId ||
        (scopedPluginLibrary?.isLoggedIn == true && scopedPluginLibrary.capabilities.supportsCollectionSaveMutation)
    val listState = remember(entryId) { detailScrollStates.listStateFor(entryId) }
    val persistedSortOrder by libraryBrowseViewModel.selectedArtistAlbumSortOrder.collectAsStateWithLifecycle()
    val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()

    DisposableEffect(entryId) {
        onDispose {
            if (navState.backStack.none { it.id == entryId }) {
                detailScrollStates.remove(entryId)
            }
        }
    }

    ArtistDetailScreen(
        contentState = ArtistDetailContentState(
            artistSummary = artistRouteState.summary,
            artistDetail = artistRouteState.detail,
            isLoading = artistRouteState.isLoading,
            appearsOnAlbums = appearsOnAlbums,
            similarArtists = artistExtras.similarArtists,
            biography = artistExtras.biography,
            errorMessage = artistRouteState.errorMessage,
            errorRemediation = artistRouteState.errorRemediation,
        ),
        songsState = ArtistDetailSongsState(
            pluginSongs = effectiveArtistSongs,
            topSongs = if (serverId.isPluginId) persistentListOf() else artistExtras.topSongs,
            hasMoreSongs = serverId.isPluginId && artistPagination.hasMoreSongs,
            isLoadingMoreSongs = serverId.isPluginId && artistPagination.isLoadingMoreSongs,
            loadMoreSongsError = if (serverId.isPluginId) artistPagination.songsLoadMoreError else null,
            currentPlayingSongId = trackIndicator.songId,
            isPlaying = trackIndicator.isPlaying,
        ),
        albumsPaginationState = ArtistDetailAlbumsPaginationState(
            hasMoreAlbums = serverId.isPluginId && artistPagination.hasMoreAlbums,
            isLoadingMoreAlbums = serverId.isPluginId && artistPagination.isLoadingMoreAlbums,
            loadMoreAlbumsError = if (serverId.isPluginId) artistPagination.albumsLoadMoreError else null,
            selectedSortOrderOverride = persistedSortOrder,
        ),
        actions = ArtistDetailActions(
            onBack = navigator::popRoute,
            onOpenAlbum = navigator::openAlbum,
            onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
            onShuffleArtist = libraryBrowseViewModel::shuffleArtistAlbums,
            onGoToArtists = navigator::openArtists,
            onOpenAlbumWithAnchor = onOpenAlbumWithZoom,
            onToggleFavoriteArtist = if (canFavoriteArtist) libraryBrowseViewModel::toggleFavoriteArtist else null,
            onOpenSimilarArtist = navigator::openArtist,
            onPlayArtistSongs = { songs, startIndex ->
                val artistName = resolvedArtist?.name?.trim()?.takeIf { it.isNotEmpty() }
                libraryBrowseViewModel.playSongs(
                    songs = songs, startIndex = startIndex,
                    sourceContext = artistName?.let {
                        QueueSourceContext(title = it, type = QueueSourceType.ARTIST, sourceId = artistId)
                    },
                )
            },
            onSelectedSortOrderChange = { nextOrder ->
                detailScrollStates.updateArtistSortOrder(entryId, nextOrder)
                libraryBrowseViewModel.selectArtistAlbumSortOrder(nextOrder)
            },
            onLoadMoreAlbums = if (serverId.isPluginId) {
                { libraryBrowseViewModel.loadMorePluginArtistAlbums(serverId, artistId) }
            } else null,
            onLoadMoreSongs = if (serverId.isPluginId) {
                { libraryBrowseViewModel.loadMorePluginArtistSongs(serverId, artistId) }
            } else null,
            onRetry = { libraryBrowseViewModel.refreshArtistRoute(serverId, artistId) },
            onOpenPluginAuth = if (serverId.isPluginId) {
                { tab ->
                    pluginAuthLauncher?.open(
                        initialTab = tab, serverId = serverId,
                        onAuthChanged = { libraryBrowseViewModel.refreshArtistRoute(serverId, artistId) },
                    )
                }
            } else null,
            onScrollMinimizedChanged = navState::updateDockMinimized,
        ),
        listState = listState,
        handleSystemBack = false,
    )
}

@Composable
internal fun PlaylistDetailRouteHost(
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
    val pluginAuthLauncher = LocalPluginAuthLauncher.current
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
                pluginAuthLauncher?.open(
                    initialTab = tab,
                    serverId = serverId,
                    onAuthChanged = { libraryBrowseViewModel.refreshPlaylistRoute(serverId, playlistId) },
                )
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
}

@Composable
internal fun PodcastDetailRouteHost(
    serverId: ServerId,
    podcastId: String,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navState: AppShellNavigationState,
    navigator: BrowseNavigator,
    entryId: Long? = null,
    detailScrollStates: BrowseDetailScrollStates? = null,
    onBack: () -> Unit = navigator::popRoute,
    onGoToArtists: ((ServerId, ImmutableList<ArtistRef>) -> Unit)? = null,
    isZoomTransitioning: Boolean = false,
    hideHeroArtworkProvider: (() -> Boolean)? = null,
    topChromeAlphaProvider: (() -> Float)? = null,
    onHeroArtworkLocalBoundsChanged: ((Rect) -> Unit)? = null,
    zoomController: AlbumZoomController? = null,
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
    val listState = if (entryId != null && detailScrollStates != null) {
        remember(entryId) { detailScrollStates.listStateFor(entryId) }
    } else {
        rememberLazyListState()
    }
    if (entryId != null && detailScrollStates != null) {
        DisposableEffect(entryId) {
            onDispose {
                if (navState.backStack.none { it.id == entryId }) {
                    detailScrollStates.remove(entryId)
                }
            }
        }
    }
    val pluginLibrary by libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle()
    val pluginAuthLauncher = LocalPluginAuthLauncher.current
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
        onBack = onBack,
        onPlayEpisodes = libraryBrowseViewModel::playPodcastEpisodes,
        onPlayLatestEpisode = libraryBrowseViewModel::playPodcastLatestByFetch,
        showSubscribeAction = showSubscribeAction,
        isSubscribed = isSubscribed,
        onToggleSubscribe = if (showSubscribeAction) {
            libraryBrowseViewModel::toggleSubscribePluginPodcast
        } else {
            null
        },
        onGoToArtists = onGoToArtists ?: navigator::openArtists,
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
                pluginAuthLauncher?.open(
                    initialTab = tab,
                    serverId = serverId,
                    onAuthChanged = { libraryBrowseViewModel.refreshPodcastRoute(serverId, podcastId) },
                )
            }
        } else {
            null
        },
        isZoomTransitioning = isZoomTransitioning,
        hideHeroArtworkProvider = hideHeroArtworkProvider,
        topChromeAlphaProvider = topChromeAlphaProvider,
        onHeroArtworkLocalBoundsChanged = onHeroArtworkLocalBoundsChanged,
        zoomController = zoomController,
    )
}
