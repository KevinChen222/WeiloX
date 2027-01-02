package com.amplayer.navidrome.ui.shell

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginArtistFollowCapability
import com.amplayer.navidrome.ui.AlbumDetailScreen
import com.amplayer.navidrome.ui.ArtistDetailScreen
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.PlayerSheetState
import com.amplayer.navidrome.ui.PlaylistDetailScreen
import com.amplayer.navidrome.ui.PodcastDetailActions
import com.amplayer.navidrome.ui.PodcastDetailScreen
import com.amplayer.navidrome.ui.PodcastEpisodeDisplayState
import com.amplayer.navidrome.ui.PodcastSubscribeState
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.album.AlbumDetailCollectionActions
import com.amplayer.navidrome.ui.album.AlbumDownloadState
import com.amplayer.navidrome.ui.album.AlbumHeroPresentationState
import com.amplayer.navidrome.ui.artist.ArtistDetailActions
import com.amplayer.navidrome.ui.artist.ArtistDetailAlbumsPaginationState
import com.amplayer.navidrome.ui.artist.ArtistDetailContentState
import com.amplayer.navidrome.ui.artist.ArtistDetailSongsState
import com.amplayer.navidrome.ui.common.DetailPaginationState
import com.amplayer.navidrome.ui.common.DetailPlaybackState
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.AppShellNavigationState
import com.amplayer.navidrome.ui.navigation.BrowseDetailScrollStates
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.ui.navigation.DetailZoomTransitionState
import com.amplayer.navidrome.ui.player.PlayerSourceProbeViewModel
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.DetailLoadStatusState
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
    val canDownloadAlbum = !serverId.isLocalFolderId &&
        (!serverId.isPluginId || scopedPluginLibrary?.capabilities?.supportsDownload == true)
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
        albumSummary = albumRouteState.summary, albumDetail = effectiveAlbumDetail,
        loadStatus = DetailLoadStatusState(
            isLoading = albumRouteState.isLoading, errorMessage = albumRouteState.errorMessage, errorRemediation = albumRouteState.errorRemediation,
            onRetry = { libraryBrowseViewModel.refreshAlbumRoute(serverId, albumId) },
            onOpenPluginAuth = if (serverId.isPluginId) { { tab -> pluginAuthLauncher?.open(initialTab = tab, serverId = serverId, onAuthChanged = { libraryBrowseViewModel.refreshAlbumRoute(serverId, albumId) }) } } else null,
        ),
        pagination = DetailPaginationState(
            hasMore = serverId.isPluginId && albumPagination.hasMoreSongs, isLoadingMore = serverId.isPluginId && albumPagination.isLoadingMoreSongs,
            loadMoreError = if (serverId.isPluginId) albumPagination.songsLoadMoreError else null,
            onLoadMore = if (serverId.isPluginId) { { libraryBrowseViewModel.loadMorePluginAlbumSongs(serverId, albumId) } } else null,
        ),
        playbackState = DetailPlaybackState(currentPlayingSongId = trackIndicator.songId, isPlaying = trackIndicator.isPlaying),
        onBack = onBack,
        collectionActions = AlbumDetailCollectionActions(
            onPlayAlbum = libraryBrowseViewModel::playAlbum,
            onToggleFavoriteAlbum = if (canFavoriteAlbum) libraryBrowseViewModel::toggleFavoriteAlbum else null,
            onPlayAlbumNext = libraryBrowseViewModel::playAlbumNext, onPlayAlbumLater = libraryBrowseViewModel::playAlbumLater,
        ),
        onGoToArtists = onGoToArtists,
        downloadState = AlbumDownloadState(
            offlineMode = offlineMode, downloadedSongIds = downloadedSongIds,
            onDownloadAlbum = if (canDownloadAlbum) downloadsViewModel::downloadAlbum else null,
            onDownloadSong = if (canDownloadAlbum) downloadsViewModel::downloadSong else null,
        ),
        heroPresentation = AlbumHeroPresentationState(
            albumDescription = effectiveAlbumDetail?.album?.description ?: albumRouteState.summary?.description, albumQualityBadge = albumQualityBadge,
        ),
        zoomTransition = DetailZoomTransitionState(
            isZoomTransitioning = isZoomTransitioning, hideHeroArtworkProvider = hideHeroArtworkProvider, hideHeroShadowProvider = hideHeroShadowProvider,
            topChromeAlphaProvider = topChromeAlphaProvider, onHeroArtworkLocalBoundsChanged = onHeroArtworkLocalBoundsChanged, zoomController = zoomController,
        ),
        handleSystemBack = false, onScrollMinimizedChanged = navState::updateDockMinimized,
    )
}

@Composable
internal fun ArtistDetailRouteHost(
    entryId: Long,
    serverId: ServerId,
    artistId: String,
    detailScrollStates: BrowseDetailScrollStates,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    navState: AppShellNavigationState, playerSheetState: PlayerSheetState,
    navigator: BrowseNavigator,
    onOpenAlbumWithZoom: (Album, AlbumZoomAnchor) -> Unit,
) {
    val context = LocalContext.current
    val artistRouteState by remember(libraryBrowseViewModel, serverId, artistId) {
        libraryBrowseViewModel.observeArtistRouteState(serverId, artistId)
    }.collectAsStateWithLifecycle()
    val artistPagination by remember(libraryBrowseViewModel, serverId, artistId) {
        libraryBrowseViewModel.observePluginArtistPaginationState(serverId, artistId)
    }.collectAsStateWithLifecycle()
    val artistExtras by remember(libraryBrowseViewModel, serverId, artistId) {
        libraryBrowseViewModel.observeArtistExtras(serverId, artistId)
    }.collectAsStateWithLifecycle()
    val pluginSectionsState by remember(libraryBrowseViewModel, serverId, artistId) {
        libraryBrowseViewModel.observePluginArtistSections(serverId, artistId)
    }.collectAsStateWithLifecycle()
    val appearsOnAlbums by remember(libraryBrowseViewModel, serverId, artistId) {
        libraryBrowseViewModel.observeArtistAppearsOnAlbums(serverId, artistId)
    }.collectAsStateWithLifecycle(initialValue = persistentListOf())
    val artistPageStyle by uiSettingsViewModel.artistPageStyle.collectAsStateWithLifecycle()
    val resolvedArtist = artistRouteState.detail?.artist ?: artistRouteState.summary
    val artistSeed = resolvedArtist ?: Artist(id = artistId, serverId = serverId, name = artistId)
    val pluginLibrary = if (serverId.isPluginId) {
        libraryBrowseViewModel.pluginLibraryState.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val pluginAuthLauncher = LocalPluginAuthLauncher.current
    val scopedPluginLibrary = pluginLibrary?.takeIf { it.serverId == serverId }
    LaunchedEffect(serverId, artistId, resolvedArtist?.name, scopedPluginLibrary?.isLoggedIn, scopedPluginLibrary?.authRevision) {
        libraryBrowseViewModel.ensureArtistExtrasLoaded(serverId, artistId, resolvedArtist?.name, resolvedArtist)
        if (serverId.isPluginId) libraryBrowseViewModel.ensurePluginArtistSectionsLoaded(serverId, artistSeed)
    }
    val effectiveArtistSongs = remember(serverId.isPluginId, artistPagination.songs, scopedPluginLibrary?.likedSongIds) {
        if (!serverId.isPluginId || artistPagination.songs.isEmpty()) persistentListOf()
        else scopedPluginLibrary?.likedSongIds?.let { artistPagination.songs.withPluginLikedOverlay(it) } ?: artistPagination.songs
    }
    val followCap = artistExtras.actionCapabilities?.followCapability
    val allowFollowByInfo = followCap != PluginArtistFollowCapability.NONE && followCap != PluginArtistFollowCapability.READ_ONLY
    val canFavoriteArtist = allowFollowByInfo && (!serverId.isPluginId ||
        (scopedPluginLibrary?.isLoggedIn == true && scopedPluginLibrary.capabilities.supportsCollectionSaveMutation))
    val canShareArtist = resolvedArtist != null && artistExtras.actionCapabilities?.canShare != false
    val listState = remember(entryId) { detailScrollStates.listStateFor(entryId) }
    val persistedSortOrder by libraryBrowseViewModel.selectedArtistAlbumSortOrder.collectAsStateWithLifecycle()
    val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()
    val isOuterBackBlocked = remember(navState, playerSheetState, entryId) { { navState.currentEntry.id != entryId || navState.isModalOpen || playerSheetState.isExpanded } }
    DisposableEffect(entryId) { onDispose { if (navState.backStack.none { it.id == entryId }) detailScrollStates.remove(entryId) } }

    ArtistDetailScreen(
        contentState = ArtistDetailContentState(
            artistSummary = artistRouteState.summary, artistDetail = artistRouteState.detail,
            isLoading = artistRouteState.isLoading, appearsOnAlbums = appearsOnAlbums,
            similarArtists = artistExtras.similarArtists, biography = artistExtras.biography,
            origin = artistExtras.origin, birthDate = artistExtras.birthDate,
            aliases = artistExtras.aliases, region = artistExtras.region, genres = artistExtras.genres,
            externalUrl = artistExtras.externalUrl, heroImages = artistExtras.heroImages,
            latestRelease = artistExtras.latestRelease, featuredRelease = artistExtras.featuredRelease,
            actionCapabilities = artistExtras.actionCapabilities, artistPageStyle = artistPageStyle,
            pluginArtistSectionsState = pluginSectionsState,
            errorMessage = artistRouteState.errorMessage, errorRemediation = artistRouteState.errorRemediation,
        ),
        songsState = ArtistDetailSongsState(
            pluginSongs = effectiveArtistSongs,
            topSongs = if (serverId.isPluginId) artistExtras.pluginInfoTopSongs else artistExtras.topSongs,
            hasMoreSongs = serverId.isPluginId && artistPagination.hasMoreSongs,
            isLoadingMoreSongs = serverId.isPluginId && artistPagination.isLoadingMoreSongs,
            loadMoreSongsError = if (serverId.isPluginId) artistPagination.songsLoadMoreError else null,
            currentPlayingSongId = trackIndicator.songId, isPlaying = trackIndicator.isPlaying,
        ),
        albumsPaginationState = ArtistDetailAlbumsPaginationState(
            hasMoreAlbums = serverId.isPluginId && artistPagination.hasMoreAlbums,
            isLoadingMoreAlbums = serverId.isPluginId && artistPagination.isLoadingMoreAlbums,
            loadMoreAlbumsError = if (serverId.isPluginId) artistPagination.albumsLoadMoreError else null,
            selectedSortOrderOverride = persistedSortOrder,
        ),
        actions = ArtistDetailActions(
            onBack = navigator::popRoute, onOpenAlbum = navigator::openAlbum,
            onOpenAlbumWithAnchor = onOpenAlbumWithZoom, onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
            onShuffleArtist = libraryBrowseViewModel::shuffleArtistAlbums, onGoToArtists = navigator::openArtists,
            onToggleFavoriteArtist = if (canFavoriteArtist) libraryBrowseViewModel::toggleFavoriteArtist else null,
            onShareArtist = if (canShareArtist) {
                { libraryBrowseViewModel.shareArtist(context, resolvedArtist, artistExtras.externalUrl) }
            } else {
                null
            },
            onOpenSimilarArtist = navigator::openArtist, onPlaylistClick = navigator::openPlaylist,
            onSelectedSortOrderChange = { nextOrder ->
                detailScrollStates.updateArtistSortOrder(entryId, nextOrder)
                libraryBrowseViewModel.selectArtistAlbumSortOrder(nextOrder)
            },
            onLoadMoreAlbums = if (serverId.isPluginId) { { libraryBrowseViewModel.loadMorePluginArtistAlbums(serverId, artistId) } } else null,
            onLoadMoreSongs = if (serverId.isPluginId) { { libraryBrowseViewModel.loadMorePluginArtistSongs(serverId, artistId) } } else null,
            onLoadMorePluginSection = { sid -> libraryBrowseViewModel.loadMorePluginArtistSection(serverId, artistSeed, sid) },
            onRetryPluginSection = { sid -> libraryBrowseViewModel.retryPluginArtistSection(serverId, artistSeed, sid) },
            onRetryPluginSections = { libraryBrowseViewModel.ensurePluginArtistSectionsLoaded(serverId, artistSeed, force = true) },
            onPlayArtistSongs = { songs, startIndex ->
                val artistName = resolvedArtist?.name?.trim()?.takeIf { it.isNotEmpty() }
                libraryBrowseViewModel.playSongs(
                    songs = songs, startIndex = startIndex,
                    sourceContext = artistName?.let { QueueSourceContext(title = it, type = QueueSourceType.ARTIST, sourceId = artistId) },
                )
            },
            onRetry = { libraryBrowseViewModel.refreshArtistRoute(serverId, artistId) },
            onOpenPluginAuth = if (serverId.isPluginId) {
                { tab ->
                    pluginAuthLauncher?.open(
                        initialTab = tab, serverId = serverId,
                        onAuthChanged = { libraryBrowseViewModel.refreshArtistRoute(serverId, artistId) },
                    )
                }
            } else {
                null
            },
            onScrollMinimizedChanged = navState::updateDockMinimized,
        ),
        listState = listState, handleSystemBack = false, isOuterBackBlocked = isOuterBackBlocked,
    )
}

@Composable
internal fun PlaylistDetailRouteHost(
    entryId: Long,
    serverId: ServerId,
    playlistId: String,
    detailScrollStates: BrowseDetailScrollStates,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    uiSettingsViewModel: UiSettingsViewModel,
    downloadsViewModel: DownloadsViewModel,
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
    val pluginMutations = buildPlaylistPluginMutationState(
        playlistId = playlistId,
        isRemotePluginPlaylist = isRemotePluginPlaylist,
        summary = playlistRouteState.summary,
        detailPlaylist = playlistRouteState.detail?.playlist,
        scopedPluginLibrary = scopedPluginLibrary,
        libraryBrowseViewModel = libraryBrowseViewModel,
        navigator = navigator,
    )
    val trackIndicator by libraryBrowseViewModel.activeTrackIndicator.collectAsStateWithLifecycle()
    val offlineMode by uiSettingsViewModel.offlineMode.collectAsStateWithLifecycle()
    val downloadedSongIds by downloadsViewModel.downloadedSongIds.collectAsStateWithLifecycle()
    val trackDownloadState = buildPlaylistTrackDownloadState(
        serverId = serverId,
        offlineMode = offlineMode,
        scopedPluginLibrary = scopedPluginLibrary,
        downloadedSongIds = downloadedSongIds,
        onDownloadSong = downloadsViewModel::downloadSong,
    )
    val playlistActions = LocalPlaylistActions.current

    PlaylistDetailScreen(
        playlistSummary = playlistRouteState.summary, playlistDetail = effectivePlaylistDetail,
        loadStatus = DetailLoadStatusState(
            isLoading = playlistRouteState.isLoading, errorMessage = playlistRouteState.errorMessage, errorRemediation = playlistRouteState.errorRemediation,
            onRetry = { libraryBrowseViewModel.refreshPlaylistRoute(serverId, playlistId) },
            onOpenPluginAuth = if (serverId.isPluginId) { { tab -> pluginAuthLauncher?.open(initialTab = tab, serverId = serverId, onAuthChanged = { libraryBrowseViewModel.refreshPlaylistRoute(serverId, playlistId) }) } } else null,
        ),
        playbackState = DetailPlaybackState(currentPlayingSongId = trackIndicator.songId, isPlaying = trackIndicator.isPlaying),
        onBack = navigator::popRoute, onPlayPlaylist = libraryBrowseViewModel::playPlaylist,
        onRemoveSongFromPlaylist = playlistActions::removeFromPlaylist,
        pluginMutations = pluginMutations, trackDownloadState = trackDownloadState,
        onScrollMinimizedChanged = navState::updateDockMinimized, handleSystemBack = false, listState = listState,
        pagination = DetailPaginationState(
            hasMore = isRemotePluginPlaylist && playlistPagination.hasMoreSongs, isLoadingMore = isRemotePluginPlaylist && playlistPagination.isLoadingMoreSongs,
            loadMoreError = if (isRemotePluginPlaylist) playlistPagination.songsLoadMoreError else null,
            onLoadMore = if (isRemotePluginPlaylist) { { libraryBrowseViewModel.loadMorePluginPlaylistSongs(serverId, playlistId) } } else null,
        ),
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
        podcastSummary = podcastRouteState.summary, podcastDetail = podcastRouteState.detail,
        loadStatus = DetailLoadStatusState(
            isLoading = podcastRouteState.isLoading, errorMessage = podcastRouteState.errorMessage, errorRemediation = podcastRouteState.errorRemediation,
            onRetry = { libraryBrowseViewModel.refreshPodcastRoute(serverId, podcastId) },
            onOpenPluginAuth = if (serverId.isPluginId) { { tab -> pluginAuthLauncher?.open(initialTab = tab, serverId = serverId, onAuthChanged = { libraryBrowseViewModel.refreshPodcastRoute(serverId, podcastId) }) } } else null,
        ),
        episodeDisplay = PodcastEpisodeDisplayState(
            sortOrder = sortOrder,
            onSelectSortOrder = { nextOrder -> libraryBrowseViewModel.setPodcastSortOrder(serverId, podcastId, nextOrder) },
            episodeResumeMap = scopedPluginLibrary?.episodeResumeMap ?: persistentMapOf(),
        ),
        playbackState = DetailPlaybackState(currentPlayingSongId = trackIndicator.songId, isPlaying = trackIndicator.isPlaying),
        onBack = onBack,
        detailActions = PodcastDetailActions(
            onPlayEpisodes = libraryBrowseViewModel::playPodcastEpisodes, onPlayLatestEpisode = libraryBrowseViewModel::playPodcastLatestByFetch,
            onGoToArtists = onGoToArtists ?: navigator::openArtists,
        ),
        subscribeState = PodcastSubscribeState(
            showSubscribeAction = showSubscribeAction, isSubscribed = isSubscribed,
            onToggleSubscribe = if (showSubscribeAction) libraryBrowseViewModel::toggleSubscribePluginPodcast else null,
        ),
        onScrollMinimizedChanged = navState::updateDockMinimized, handleSystemBack = false, listState = listState,
        pagination = DetailPaginationState(
            hasMore = serverId.isPluginId && podcastPagination.hasMoreSongs, isLoadingMore = serverId.isPluginId && podcastPagination.isLoadingMoreSongs,
            loadMoreError = if (serverId.isPluginId) podcastPagination.songsLoadMoreError else null,
            onLoadMore = if (serverId.isPluginId) { { libraryBrowseViewModel.loadMorePluginPodcastEpisodes(serverId, podcastId) } } else null,
        ),
        zoomTransition = DetailZoomTransitionState(
            isZoomTransitioning = isZoomTransitioning, hideHeroArtworkProvider = hideHeroArtworkProvider,
            topChromeAlphaProvider = topChromeAlphaProvider, onHeroArtworkLocalBoundsChanged = onHeroArtworkLocalBoundsChanged, zoomController = zoomController,
        ),
    )
}
