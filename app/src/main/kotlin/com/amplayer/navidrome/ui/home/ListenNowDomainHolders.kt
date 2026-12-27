package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.stringResource
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreviewStyle
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginSectionAttribution
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.HomeSectionSpec
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.ListenNowSectionIds
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.isNewestAddedCustomSection
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.common.fromPodcast
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.PluginUiError
import com.amplayer.navidrome.ui.showAlbumMenu
import com.amplayer.navidrome.ui.showPlaylistMenu
import com.amplayer.navidrome.ui.showPodcastMenu
import com.amplayer.navidrome.ui.showSongMenu
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf

@Immutable
data class ListenNowContentState(
    val sections: ListenNowSectionsState = ListenNowSectionsState(),
    val recentRecordedItems: ImmutableList<HomeShelfItem> = persistentListOf(),
    val offlineMode: Boolean = false,
    val homeSectionOrder: ImmutableList<HomeSectionKey> = HomeSectionKey.DefaultOrder,
    val hiddenHomeSections: ImmutableSet<HomeSectionKey> = HomeSectionKey.DefaultHidden,
    val homePlaylists: ImmutableList<Playlist> = persistentListOf(),
    val homeGenres: ImmutableList<Genre> = persistentListOf(),
    val genreCoverArtIds: ImmutableMap<String, String> = persistentMapOf(),
    val homeStarredSongs: ImmutableList<Song> = persistentListOf(),
)

@Immutable
data class ListenNowPluginState(
    val homeError: PluginUiError? = null,
    val sectionOrder: ImmutableList<String> = persistentListOf(),
    val needsConfiguration: Boolean = false,
    val needsSignIn: Boolean = false,
)

@Immutable
data class ListenNowActions(
    val onOpenAlbum: (Album) -> Unit = {},
    val onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    val onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit = { _, _ -> },
    val onPlaySong: (Song) -> Unit = {},
    val onOpenPlaylist: (Playlist) -> Unit = {},
    val onPlayPlaylistQuick: (Playlist) -> Unit = {},
    val onShufflePlaylistQuick: (Playlist) -> Unit = onPlayPlaylistQuick,
    val onPlayPlaylistNext: ((Playlist) -> Unit)? = null,
    val onPlayPlaylistLater: ((Playlist) -> Unit)? = null,
    val canToggleSubscribePlaylist: (Playlist) -> Boolean = { false },
    val isPlaylistSubscribed: (Playlist) -> Boolean = { false },
    val onToggleSubscribePlaylist: ((Playlist) -> Unit)? = null,
    val onOpenPodcast: (Podcast) -> Unit = {},
    val onPlayPodcastLatest: (Podcast) -> Unit = {},
    val canToggleSubscribePodcast: (Podcast) -> Boolean = { false },
    val isPodcastSubscribed: (Podcast) -> Boolean = { it.subscribed },
    val onToggleSubscribePodcast: ((Podcast) -> Unit)? = null,
    val onPlayPodcastEpisode: (Song) -> Unit = onPlaySong,
    val onOpenArtist: (Artist) -> Unit = {},
    val onOpenGenre: (String) -> Unit = {},
    val onPlayArtistRadio: (Artist) -> Unit = {},
    val onOpenDownloads: (() -> Unit)? = null,
    val onOpenCustomizeHome: (() -> Unit)? = null,
    val onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
    val onOpenSettings: (() -> Unit)? = null,
    val canOpenSectionSeeAll: (HomeSectionSpec) -> Boolean = { false },
    val onOpenSectionSeeAll: ((HomeSectionSpec) -> Unit)? = null,
    val onOpenSectionAttribution: ((PluginSectionAttribution) -> Unit)? = null,
)

internal fun bindListenNowActions(
    activeServer: ServerConfig,
    scopedPluginLibrary: PluginLibraryState?,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navigator: BrowseNavigator,
    onOpenAlbumWithAnchor: (Album, AlbumZoomAnchor) -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenCustomizeHome: () -> Unit,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)?,
    onOpenSettings: (() -> Unit)? = null,
): ListenNowActions = ListenNowActions(
    onOpenAlbum = navigator::openAlbum,
    onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
    onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
    onPlaySong = { song -> libraryBrowseViewModel.playSongWithContinuation(song, entryPoint = "home") },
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
    onOpenGenre = navigator::openGenre,
    onPlayArtistRadio = { artist -> libraryBrowseViewModel.playArtistRadio(artist) },
    onOpenDownloads = onOpenDownloads,
    onOpenCustomizeHome = onOpenCustomizeHome,
    onOpenPluginAuth = onOpenPluginAuth,
    onOpenSettings = onOpenSettings,
    canOpenSectionSeeAll = { section ->
        resolveHomeSectionSeeAllSubPage(section, activeServer, scopedPluginLibrary) != null
    },
    onOpenSectionSeeAll = { section ->
        resolveHomeSectionSeeAllSubPage(section, activeServer, scopedPluginLibrary)?.let { subPage ->
            if (subPage == LibrarySubPage.ALL_ALBUMS &&
                (section.id == ListenNowSectionIds.NEWEST || isNewestAddedCustomSection(section, newestTitle = ""))
            ) {
                libraryBrowseViewModel.selectAlbumSortOrder(LibraryAlbumSortOrder.RECENTLY_ADDED)
            }
            navigator.openLibrarySub(subPage)
        }
    },
    onOpenSectionAttribution = { attribution ->
        navigateHomeSectionAttribution(attribution, activeServer.id, navigator)
    },
)

/**
 * Bundled resting and pre-launch lifted bounds passed from Home card long-press triggers into the
 * floating preview host so opening starts at the lifted scale while closing returns to resting slot.
 */
@Immutable
internal data class HomePreviewTriggerBounds(
    val anchorY: Float,
    val restingAnchorBounds: Rect,
    val restingArtworkBounds: Rect,
    val liftedArtworkBounds: Rect,
    val liftedScale: Float,
)

@Immutable
internal data class ListenNowContextMenuHandlers(
    val openCarouselAlbumMenu: (Album, String, HomePreviewTriggerBounds, (Rect) -> Boolean) -> Unit,
    val openPlaylistMenu: (
        Playlist,
        String,
        String,
        HomePreviewTriggerBounds,
        CoverArtTier,
        Float,
        AmContextMenuAlbumPreviewStyle,
        (@Composable BoxScope.(Painter?, () -> Float, () -> Float) -> Unit)?,
    ) -> Unit,
    val openCarouselPlaylistMenu: (Playlist, String, String, HomePreviewTriggerBounds) -> Unit,
    val openPodcastMenu: (
        Podcast,
        String,
        String,
        HomePreviewTriggerBounds,
        CoverArtTier,
        Float,
        AmContextMenuAlbumPreviewStyle,
        (Podcast) -> Unit,
        (Rect) -> Boolean,
        (@Composable BoxScope.(Painter?, () -> Float, () -> Float) -> Unit)?,
    ) -> Unit,
    val openCarouselPodcastMenu: (
        Podcast,
        String,
        String,
        HomePreviewTriggerBounds,
        (Podcast) -> Unit,
        (Rect) -> Boolean,
    ) -> Unit,
    val openSongMenu: (Song, Float, Rect) -> Unit,
)

@Composable
internal fun rememberListenNowContextMenuHandlers(
    actions: ListenNowActions,
    contextMenu: AmContextMenuState?,
    playlistActions: PlaylistActions,
    songActions: SongActions,
): ListenNowContextMenuHandlers {
    val colors = AmTheme.colors
    val customArtworkState = LocalCustomArtworkState.current
    val subscribePlaylistLabel = stringResource(R.string.plugin_playlist_action_subscribe)
    val unsubscribePlaylistLabel = stringResource(R.string.plugin_playlist_action_unsubscribe)

    val openCarouselAlbumMenu: (Album, String, HomePreviewTriggerBounds, (Rect) -> Boolean) -> Unit = remember(
        contextMenu,
        actions.onPlayAlbumQuick,
        actions.onOpenAlbum,
        playlistActions,
        songActions,
    ) {
        { album, sourceKey, bounds, onPreviewClick ->
            contextMenu?.showAlbumMenu(
                album = album,
                anchorYFraction = bounds.anchorY,
                anchorBoundsInRoot = bounds.restingAnchorBounds,
                anchorId = sourceKey,
                previewCard = AmContextMenuAlbumPreview(
                    title = album.title,
                    subtitle = album.displayArtist,
                    coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                    sourceArtworkBoundsInRoot = bounds.restingArtworkBounds,
                    liftedSourceBoundsInRoot = bounds.liftedArtworkBounds,
                    sourceCornerRadiusDp = HomeResponsiveMetrics.SQUARE_CORNER_RADIUS_DP,
                    style = AmContextMenuAlbumPreviewStyle.HOME_PROMINENT_SQUARE,
                    openStartPressScale = bounds.liftedScale,
                    onPreviewClick = onPreviewClick,
                ),
                onPlayNext = { actions.onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                onPlayLater = { actions.onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                onOpenDetail = actions.onOpenAlbum,
                onToggleFavorite = songActions::toggleStarAlbum,
                onShare = songActions::shareAlbum,
                onAddToPlaylist = playlistActions::addAlbum,
                onGoToArtists = songActions::goToArtists,
            )
        }
    }
    val openPlaylistMenu: (
        Playlist,
        String,
        String,
        HomePreviewTriggerBounds,
        CoverArtTier,
        Float,
        AmContextMenuAlbumPreviewStyle,
        (@Composable BoxScope.(Painter?, () -> Float, () -> Float) -> Unit)?,
    ) -> Unit = remember(
        contextMenu,
        colors.isDark,
        colors.brandPrimary,
        customArtworkState,
        subscribePlaylistLabel,
        unsubscribePlaylistLabel,
        actions.onPlayPlaylistQuick,
        actions.onShufflePlaylistQuick,
        actions.onPlayPlaylistNext,
        actions.onPlayPlaylistLater,
        actions.onOpenPlaylist,
        actions.canToggleSubscribePlaylist,
        actions.isPlaylistSubscribed,
        actions.onToggleSubscribePlaylist,
        songActions,
    ) {
        { playlist, sourceKey, previewSubtitle, bounds, coverArtTier, sourceCornerRadiusDp, previewStyle, heroOverlay ->
            val supportsSubscribe = actions.canToggleSubscribePlaylist(playlist) && actions.onToggleSubscribePlaylist != null
            val isPortrait = previewStyle == AmContextMenuAlbumPreviewStyle.FULL_BLEED_HERO
            contextMenu?.showPlaylistMenu(
                playlist = playlist,
                anchorYFraction = bounds.anchorY,
                anchorBoundsInRoot = bounds.restingAnchorBounds,
                anchorId = sourceKey,
                isDarkSurface = colors.isDark,
                accentColor = colors.brandPrimary,
                previewCard = AmContextMenuAlbumPreview(
                    title = playlist.name,
                    subtitle = previewSubtitle,
                    coverRequest = SubsonicCoverRequest.from(playlist, coverArtTier),
                    customCoverFilePath = customArtworkState.playlistCoverPath(playlist.serverId, playlist.id),
                    sourceArtworkBoundsInRoot = bounds.restingArtworkBounds,
                    liftedSourceBoundsInRoot = bounds.liftedArtworkBounds,
                    sourceCornerRadiusDp = sourceCornerRadiusDp,
                    style = previewStyle,
                    artworkAspectRatio = if (isPortrait) HomeResponsiveMetrics.PORTRAIT_ASPECT_RATIO else 1f,
                    openStartPressScale = bounds.liftedScale,
                    heroOverlayContent = heroOverlay,
                    onPreviewClick = { _ ->
                        actions.onOpenPlaylist(playlist)
                        false
                    },
                ),
                onPlayNow = actions.onPlayPlaylistQuick,
                onShuffle = actions.onShufflePlaylistQuick,
                onPlayNext = actions.onPlayPlaylistNext,
                onPlayLater = actions.onPlayPlaylistLater,
                onOpenDetail = actions.onOpenPlaylist,
                onShare = songActions::sharePlaylist,
                canToggleSubscribe = supportsSubscribe,
                isSubscribed = if (supportsSubscribe) actions.isPlaylistSubscribed(playlist) else false,
                subscribeLabel = subscribePlaylistLabel,
                unsubscribeLabel = unsubscribePlaylistLabel,
                onToggleSubscribe = actions.onToggleSubscribePlaylist,
            )
        }
    }
    val openCarouselPlaylistMenu: (Playlist, String, String, HomePreviewTriggerBounds) -> Unit = remember(openPlaylistMenu) {
        { playlist, sourceKey, previewSubtitle, bounds ->
            openPlaylistMenu(
                playlist,
                sourceKey,
                previewSubtitle,
                bounds,
                CoverArtTier.GRID_400,
                HomeResponsiveMetrics.SQUARE_CORNER_RADIUS_DP,
                AmContextMenuAlbumPreviewStyle.HOME_PROMINENT_SQUARE,
                null,
            )
        }
    }
    val openPodcastMenu: (
        Podcast,
        String,
        String,
        HomePreviewTriggerBounds,
        CoverArtTier,
        Float,
        AmContextMenuAlbumPreviewStyle,
        (Podcast) -> Unit,
        (Rect) -> Boolean,
        (@Composable BoxScope.(Painter?, () -> Float, () -> Float) -> Unit)?,
    ) -> Unit = remember(
        contextMenu,
        colors.isDark,
        colors.brandPrimary,
        actions.onPlayPodcastLatest,
        actions.canToggleSubscribePodcast,
        actions.isPodcastSubscribed,
        actions.onToggleSubscribePodcast,
    ) {
        { podcast, sourceKey, previewSubtitle, bounds, coverArtTier, sourceCornerRadiusDp, previewStyle, onOpenDetail, onPreviewClick, heroOverlay ->
            val supportsSubscribe = actions.canToggleSubscribePodcast(podcast) && actions.onToggleSubscribePodcast != null
            val isPortrait = previewStyle == AmContextMenuAlbumPreviewStyle.FULL_BLEED_HERO
            contextMenu?.showPodcastMenu(
                podcast = podcast,
                anchorYFraction = bounds.anchorY,
                anchorBoundsInRoot = bounds.restingAnchorBounds,
                anchorId = sourceKey,
                isDarkSurface = colors.isDark,
                accentColor = colors.brandPrimary,
                previewCard = AmContextMenuAlbumPreview(
                    title = podcast.title,
                    subtitle = previewSubtitle,
                    coverRequest = SubsonicCoverRequest.fromPodcast(podcast, coverArtTier),
                    sourceArtworkBoundsInRoot = bounds.restingArtworkBounds,
                    liftedSourceBoundsInRoot = bounds.liftedArtworkBounds,
                    sourceCornerRadiusDp = sourceCornerRadiusDp,
                    style = previewStyle,
                    artworkAspectRatio = if (isPortrait) HomeResponsiveMetrics.PORTRAIT_ASPECT_RATIO else 1f,
                    openStartPressScale = bounds.liftedScale,
                    heroOverlayContent = heroOverlay,
                    onPreviewClick = onPreviewClick,
                ),
                onPlayLatest = actions.onPlayPodcastLatest,
                onOpenDetail = onOpenDetail,
                canToggleSubscribe = supportsSubscribe,
                isSubscribed = if (supportsSubscribe) actions.isPodcastSubscribed(podcast) else false,
                onToggleSubscribe = actions.onToggleSubscribePodcast,
            )
        }
    }
    val openCarouselPodcastMenu: (
        Podcast,
        String,
        String,
        HomePreviewTriggerBounds,
        (Podcast) -> Unit,
        (Rect) -> Boolean,
    ) -> Unit = remember(openPodcastMenu) {
        { podcast, sourceKey, previewSubtitle, bounds, onOpenDetail, onPreviewClick ->
            openPodcastMenu(
                podcast,
                sourceKey,
                previewSubtitle,
                bounds,
                CoverArtTier.GRID_400,
                HomeResponsiveMetrics.SQUARE_CORNER_RADIUS_DP,
                AmContextMenuAlbumPreviewStyle.HOME_PROMINENT_SQUARE,
                onOpenDetail,
                onPreviewClick,
                null,
            )
        }
    }
    val openSongMenu: (Song, Float, Rect) -> Unit = remember(contextMenu, songActions, playlistActions) {
        { song, anchorY, anchorBounds ->
            contextMenu?.showSongMenu(
                song = song,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = anchorBounds,
                onPlayNext = songActions::playNext,
                onPlayLater = songActions::playLater,
                showQueueActions = true,
                onToggleStar = songActions::toggleStar,
                onShare = songActions::shareSong,
                onAddToPlaylist = { playlistActions.add(listOf(it)) },
                onGoToAlbum = songActions::goToAlbum,
                onGoToPodcast = songActions::goToPodcast,
                onGoToArtists = songActions::goToArtists,
                onShowMediaInfo = songActions::showMediaInfo,
                onRateSong = songActions.rateSongCallbackFor(song),
            )
        }
    }
    return remember(
        openCarouselAlbumMenu,
        openPlaylistMenu,
        openCarouselPlaylistMenu,
        openPodcastMenu,
        openCarouselPodcastMenu,
        openSongMenu,
    ) {
        ListenNowContextMenuHandlers(
            openCarouselAlbumMenu = openCarouselAlbumMenu,
            openPlaylistMenu = openPlaylistMenu,
            openCarouselPlaylistMenu = openCarouselPlaylistMenu,
            openPodcastMenu = openPodcastMenu,
            openCarouselPodcastMenu = openCarouselPodcastMenu,
            openSongMenu = openSongMenu,
        )
    }
}
