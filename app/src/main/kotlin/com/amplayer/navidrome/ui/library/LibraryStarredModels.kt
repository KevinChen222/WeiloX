package com.amplayer.navidrome.ui.library

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.FavoritesCategory
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.BrowseNavigator
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginCustomLibrarySectionState
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.PluginPaginatedSlice
import com.amplayer.navidrome.ui.plugin.withPluginLikedOverlay
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableMap

@Immutable
internal data class StarredLibraryContent(
    val songs: ImmutableList<Song> = persistentListOf(),
    val albums: ImmutableList<Album> = persistentListOf(),
    val artists: ImmutableList<Artist> = persistentListOf(),
    val selectedCategory: FavoritesCategory = FavoritesCategory.SONGS,
    val currentPlayingSongId: String? = null,
    val isPlaying: Boolean = false,
)

@Immutable
internal data class StarredLibraryActions(
    val onSelectCategory: (FavoritesCategory) -> Unit = {},
    val onBack: () -> Unit = {},
    val onPlaySongsAtIndex: (songs: List<Song>, startIndex: Int, shuffle: Boolean) -> Unit = { _, _, _ -> },
    val onOpenAlbum: (Album) -> Unit = {},
    val onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    val onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit = { _, _ -> },
    val onOpenArtist: (Artist) -> Unit = {},
    val onToggleFavoriteAlbum: (Album) -> Unit = {},
    val onToggleFavoriteArtist: (Artist) -> Unit = {},
    val onEnsureFresh: () -> Unit = {},
)

@Immutable
internal data class StarredPluginState(
    val isLoggedIn: Boolean = false,
    val showSignInPrompt: Boolean = false,
    val effectiveLikedSongCount: Int = 0,
    val supportsPodcasts: Boolean = false,
    val songsSlice: PluginPaginatedSlice<Song> = PluginPaginatedSlice(),
    val albumsSlice: PluginPaginatedSlice<Album> = PluginPaginatedSlice(),
    val artistsSlice: PluginPaginatedSlice<Artist> = PluginPaginatedSlice(),
    val podcastsSlice: PluginPaginatedSlice<Podcast> = PluginPaginatedSlice(),
    val favoriteCustomSections: ImmutableList<PluginLibrarySectionSpec> = persistentListOf(),
    val customSectionStates: ImmutableMap<String, PluginCustomLibrarySectionState> = persistentMapOf(),
) {
    val showPodcastsTab: Boolean
        get() = supportsPodcasts || podcastsSlice.items.isNotEmpty()
}

@Immutable
internal data class StarredPluginActions(
    val onOpenPluginAuth: (() -> Unit)? = null,
    val onOpenPluginAuthWithTab: ((PluginAuthTab?) -> Unit)? = onOpenPluginAuth?.let { fn -> { _ -> fn() } },
    val onRetrySongs: (() -> Unit)? = null,
    val onLoadMoreSongs: () -> Unit = {},
    val onRetryAlbums: (() -> Unit)? = null,
    val onLoadMoreAlbums: () -> Unit = {},
    val onRetryArtists: (() -> Unit)? = null,
    val onLoadMoreArtists: () -> Unit = {},
    val onRetryPodcasts: (() -> Unit)? = null,
    val onLoadMorePodcasts: () -> Unit = {},
    val onOpenPodcast: (Podcast) -> Unit = {},
    val onPlayPodcastLatest: (Podcast) -> Unit = {},
    val canToggleSubscribePodcast: (Podcast) -> Boolean = { false },
    val isPodcastSubscribed: (Podcast) -> Boolean = { it.subscribed },
    val onToggleSubscribePodcast: ((Podcast) -> Unit)? = null,
    val onEnsureCustomSectionLoaded: (PluginLibrarySectionSpec, Boolean) -> Unit = { _, _ -> },
    val onLoadMoreCustomSection: (PluginLibrarySectionSpec) -> Unit = {},
    val onPlayPodcastEpisode: (Song) -> Unit = {},
    val onOpenPlaylist: (Playlist) -> Unit = {},
    val onPlayPlaylistQuick: (Playlist, Boolean) -> Unit = { _, _ -> },
    val onPlayPlaylistNext: ((Playlist) -> Unit)? = null,
    val onPlayPlaylistLater: ((Playlist) -> Unit)? = null,
)

internal enum class StarredLoadMoreTarget {
    NONE,
    CUSTOM_SECTION,
    SONGS,
    ALBUMS,
    ARTISTS,
    PODCASTS,
}

internal data class StarredPaginationSpec(
    val target: StarredLoadMoreTarget,
    val threshold: Int = 0,
) {
    val canLoadMore: Boolean
        get() = target != StarredLoadMoreTarget.NONE

    fun shouldTrigger(lastVisibleIndex: Int, totalItemsCount: Int): Boolean =
        canLoadMore && totalItemsCount > 0 && lastVisibleIndex >= totalItemsCount - threshold
}

internal fun resolveVisibleStarredCategories(
    showPodcastsTab: Boolean,
): List<FavoritesCategory> = if (showPodcastsTab) {
    listOf(
        FavoritesCategory.SONGS,
        FavoritesCategory.ALBUMS,
        FavoritesCategory.ARTISTS,
        FavoritesCategory.PODCASTS,
    )
} else {
    listOf(
        FavoritesCategory.SONGS,
        FavoritesCategory.ALBUMS,
        FavoritesCategory.ARTISTS,
    )
}

internal fun resolveEffectiveStarredCategory(
    selectedCategory: FavoritesCategory,
    showPodcastsTab: Boolean,
): FavoritesCategory = if (!showPodcastsTab && selectedCategory == FavoritesCategory.PODCASTS) {
    FavoritesCategory.SONGS
} else {
    selectedCategory
}

internal fun resolveStarredPaginationSpec(
    pluginState: StarredPluginState?,
    effectiveCategory: FavoritesCategory,
    activeCustomSection: PluginLibrarySectionSpec?,
): StarredPaginationSpec {
    if (pluginState == null || pluginState.showSignInPrompt) {
        return StarredPaginationSpec(StarredLoadMoreTarget.NONE)
    }
    if (activeCustomSection != null) {
        val secState = pluginState.customSectionStates[activeCustomSection.id]
            ?: PluginCustomLibrarySectionState()
        return if (!secState.isEnd && !secState.isLoading && secState.page > 0) {
            StarredPaginationSpec(StarredLoadMoreTarget.CUSTOM_SECTION, threshold = 6)
        } else {
            StarredPaginationSpec(StarredLoadMoreTarget.NONE)
        }
    }
    if (!pluginState.isLoggedIn) {
        return StarredPaginationSpec(StarredLoadMoreTarget.NONE)
    }
    return when (effectiveCategory) {
        FavoritesCategory.SONGS -> if (pluginState.songsSlice.hasMore && !pluginState.songsSlice.isLoading) {
            StarredPaginationSpec(StarredLoadMoreTarget.SONGS, threshold = 12)
        } else {
            StarredPaginationSpec(StarredLoadMoreTarget.NONE)
        }
        FavoritesCategory.ALBUMS -> if (pluginState.albumsSlice.hasMore && !pluginState.albumsSlice.isLoading) {
            StarredPaginationSpec(StarredLoadMoreTarget.ALBUMS, threshold = 4)
        } else {
            StarredPaginationSpec(StarredLoadMoreTarget.NONE)
        }
        FavoritesCategory.ARTISTS -> if (pluginState.artistsSlice.hasMore && !pluginState.artistsSlice.isLoading) {
            StarredPaginationSpec(StarredLoadMoreTarget.ARTISTS, threshold = 6)
        } else {
            StarredPaginationSpec(StarredLoadMoreTarget.NONE)
        }
        FavoritesCategory.PODCASTS -> if (pluginState.podcastsSlice.hasMore && !pluginState.podcastsSlice.isLoading) {
            StarredPaginationSpec(StarredLoadMoreTarget.PODCASTS, threshold = 4)
        } else {
            StarredPaginationSpec(StarredLoadMoreTarget.NONE)
        }
    }
}

internal fun projectNonPluginStarredContent(
    starred: StarredItems,
    selectedCategory: FavoritesCategory,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
): StarredLibraryContent = StarredLibraryContent(
    songs = starred.songs,
    albums = starred.albums,
    artists = starred.artists,
    selectedCategory = selectedCategory,
    currentPlayingSongId = currentPlayingSongId,
    isPlaying = isPlaying,
)

internal fun projectPluginStarredContent(
    scopedPluginLibrary: PluginLibraryState?,
    selectedCategory: FavoritesCategory,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
): StarredLibraryContent = StarredLibraryContent(
    songs = scopedPluginLibrary?.likedSongs ?: persistentListOf(),
    albums = scopedPluginLibrary?.savedAlbums ?: persistentListOf(),
    artists = scopedPluginLibrary?.followedArtists ?: persistentListOf(),
    selectedCategory = selectedCategory,
    currentPlayingSongId = currentPlayingSongId,
    isPlaying = isPlaying,
)

internal fun projectStarredPluginState(
    scopedPluginLibrary: PluginLibraryState?,
    overlaidCustomSectionStates: ImmutableMap<String, PluginCustomLibrarySectionState>,
): StarredPluginState {
    if (scopedPluginLibrary == null) return StarredPluginState()
    return StarredPluginState(
        isLoggedIn = scopedPluginLibrary.isLoggedIn,
        showSignInPrompt = scopedPluginLibrary.showSignInPrompt,
        effectiveLikedSongCount = scopedPluginLibrary.effectiveLikedSongCount,
        supportsPodcasts = scopedPluginLibrary.supportsPodcastFeature,
        songsSlice = scopedPluginLibrary.likedSongsSlice,
        albumsSlice = scopedPluginLibrary.savedAlbumsSlice,
        artistsSlice = scopedPluginLibrary.followedArtistsSlice,
        podcastsSlice = scopedPluginLibrary.subscribedPodcastsSlice,
        favoriteCustomSections = scopedPluginLibrary.favoriteCustomSections,
        customSectionStates = overlaidCustomSectionStates,
    )
}

internal fun overlayPluginCustomSectionsWithLikedIds(
    scopedPluginLibrary: PluginLibraryState?,
): ImmutableMap<String, PluginCustomLibrarySectionState> {
    val map = scopedPluginLibrary?.customSections ?: return persistentMapOf()
    if (map.isEmpty()) return map
    val likedIds = scopedPluginLibrary.likedSongIds
    return map.mapValues { (_, state) -> state.withPluginLikedOverlay(likedIds) }.toImmutableMap()
}

internal fun bindNonPluginStarredActions(
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navigator: BrowseNavigator,
    onOpenAlbumWithAnchor: (Album, AlbumZoomAnchor) -> Unit,
): StarredLibraryActions = StarredLibraryActions(
    onSelectCategory = libraryBrowseViewModel::selectFavoritesCategory,
    onBack = navigator::popRoute,
    onPlaySongsAtIndex = { songs, startIndex, shuffle ->
        libraryBrowseViewModel.playSongs(songs, startIndex = startIndex, shuffle = shuffle)
    },
    onOpenAlbum = navigator::openAlbum,
    onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
    onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
    onOpenArtist = navigator::openArtist,
    onToggleFavoriteAlbum = libraryBrowseViewModel::toggleFavoriteAlbum,
    onToggleFavoriteArtist = libraryBrowseViewModel::toggleFavoriteArtist,
    onEnsureFresh = { libraryBrowseViewModel.ensureStarredFresh(force = false) },
)

internal fun bindPluginStarredLibraryActions(
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navigator: BrowseNavigator,
    onOpenAlbumWithAnchor: (Album, AlbumZoomAnchor) -> Unit,
): StarredLibraryActions = StarredLibraryActions(
    onSelectCategory = libraryBrowseViewModel::selectFavoritesCategory,
    onBack = navigator::popRoute,
    onPlaySongsAtIndex = { songs, startIndex, shuffle ->
        libraryBrowseViewModel.playPluginLikedSongs(
            songs = songs,
            startIndex = startIndex,
            shuffle = shuffle,
        )
    },
    onOpenAlbum = navigator::openAlbum,
    onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
    onPlayAlbumQuick = libraryBrowseViewModel::playAlbumByFetch,
    onOpenArtist = navigator::openArtist,
    onToggleFavoriteAlbum = libraryBrowseViewModel::toggleFavoriteAlbum,
    onToggleFavoriteArtist = libraryBrowseViewModel::toggleFavoriteArtist,
    onEnsureFresh = {
        libraryBrowseViewModel.ensurePluginLibraryRootLoaded()
        libraryBrowseViewModel.ensurePluginLikedSongsLoaded()
    },
)

internal fun bindStarredPluginActions(
    serverId: ServerId,
    scopedPluginLibrary: PluginLibraryState?,
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navigator: BrowseNavigator,
    onOpenPluginAuth: (() -> Unit)?,
    openPluginAuthSheet: ((PluginAuthTab?, ServerId, () -> Unit) -> Unit)?,
): StarredPluginActions = StarredPluginActions(
    onOpenPluginAuth = onOpenPluginAuth,
    onOpenPluginAuthWithTab = { tab ->
        openPluginAuthSheet?.invoke(tab, serverId) {
            libraryBrowseViewModel.ensurePluginLibraryRootLoaded(force = true)
            libraryBrowseViewModel.ensurePluginLikedSongsLoaded(force = true)
            scopedPluginLibrary?.favoriteCustomSections?.forEach { section ->
                libraryBrowseViewModel.ensurePluginCustomSectionLoaded(section, force = true)
            }
        }
    },
    onRetrySongs = { libraryBrowseViewModel.ensurePluginLikedSongsLoaded(force = true) },
    onLoadMoreSongs = libraryBrowseViewModel::loadMorePluginLikedSongs,
    onRetryAlbums = { libraryBrowseViewModel.ensurePluginSavedAlbumsLoaded(force = true) },
    onLoadMoreAlbums = libraryBrowseViewModel::loadMorePluginSavedAlbums,
    onRetryArtists = { libraryBrowseViewModel.ensurePluginFollowedArtistsLoaded(force = true) },
    onLoadMoreArtists = libraryBrowseViewModel::loadMorePluginFollowedArtists,
    onRetryPodcasts = { libraryBrowseViewModel.ensurePluginSubscribedPodcastsLoaded(force = true) },
    onLoadMorePodcasts = libraryBrowseViewModel::loadMorePluginSubscribedPodcasts,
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
