package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.local.LocalFolderNavLocation
import com.amplayer.navidrome.ui.syncBrowseViewModelToRoute
import kotlinx.collections.immutable.ImmutableList

/**
 * Stable navigation facade that pairs [LibraryBrowseViewModel] detail preparation with
 * [AppShellNavigationState] route pushing so browse and overlay hosts share one canonical path.
 */
@Stable
internal class BrowseNavigator(
    private val libraryBrowseViewModel: LibraryBrowseViewModel,
    private val navState: AppShellNavigationState,
    private val albumZoomController: AlbumZoomController? = null,
) {
    private val syncRoute: (BrowseRoute) -> Unit = { route ->
        syncBrowseViewModelToRoute(libraryBrowseViewModel, route)
    }

    fun pushRoute(route: BrowseRoute) {
        val zoom = albumZoomController
        if (zoom != null && (zoom.phase == JellyZoomPhase.CLOSING || zoom.isHandingOffToNavPush)) {
            zoom.dismissImmediately()
        }
        navState.pushRoute(route, onSyncRoute = syncRoute)
    }

    fun popRoute() {
        val zoom = albumZoomController
        if (zoom != null && (zoom.phase == JellyZoomPhase.CLOSING || zoom.isHandingOffToNavPush)) {
            zoom.dismissImmediately()
        }
        navState.popRoute(onSyncRoute = syncRoute)
    }

    fun openAlbum(album: Album) {
        libraryBrowseViewModel.openAlbum(album)
        pushRoute(BrowseRoute.AlbumDetail(album.serverId, album.id))
    }

    fun openAlbumById(serverId: ServerId, albumId: String) {
        libraryBrowseViewModel.openAlbumById(serverId, albumId)
        pushRoute(BrowseRoute.AlbumDetail(serverId, albumId))
    }

    /**
     * Navigates to an album from an overlay/player context, dismissing any active zoom overlay
     * and reusing pre-warmed route state via [LibraryBrowseViewModel.ensureAlbumPrepared].
     */
    fun openPreparedAlbum(serverId: ServerId, albumId: String) {
        albumZoomController?.dismissImmediately()
        libraryBrowseViewModel.ensureAlbumPrepared(serverId, albumId)
        navState.pushRoute(BrowseRoute.AlbumDetail(serverId, albumId), onSyncRoute = syncRoute)
    }

    fun openArtist(artist: Artist) {
        libraryBrowseViewModel.openArtist(artist)
        pushRoute(BrowseRoute.ArtistDetail(artist.serverId, artist.id, artist.name))
    }

    fun openArtistByRef(serverId: ServerId, ref: ArtistRef) {
        libraryBrowseViewModel.openArtistByRef(serverId, ref)
        pushRoute(BrowseRoute.ArtistDetail(serverId, ref.id, ref.name))
    }

    fun openArtists(serverId: ServerId, refs: ImmutableList<ArtistRef>) {
        when {
            refs.size == 1 -> openArtistByRef(serverId, refs.first())
            refs.size > 1 -> libraryBrowseViewModel.showArtistPicker(refs)
        }
    }

    fun openPreparedArtists(serverId: ServerId, refs: ImmutableList<ArtistRef>) {
        when {
            refs.size == 1 -> {
                val ref = refs.first()
                albumZoomController?.dismissImmediately()
                libraryBrowseViewModel.ensureArtistPrepared(serverId, ref)
                navState.pushRoute(BrowseRoute.ArtistDetail(serverId, ref.id, ref.name), onSyncRoute = syncRoute)
            }
            refs.size > 1 -> libraryBrowseViewModel.showArtistPicker(refs)
        }
    }

    fun openPlaylist(playlist: Playlist) {
        libraryBrowseViewModel.openPlaylist(playlist)
        pushRoute(BrowseRoute.PlaylistDetail(playlist.serverId, playlist.id))
    }

    fun openPodcast(podcast: Podcast) {
        val serverId = podcast.serverId ?: libraryBrowseViewModel.activeServerId ?: return
        libraryBrowseViewModel.openPodcast(podcast.copy(serverId = serverId))
        pushRoute(BrowseRoute.PodcastDetail(serverId, podcast.id))
    }

    fun openPodcastById(serverId: ServerId, podcastId: String, fallbackPodcast: Podcast? = null) {
        libraryBrowseViewModel.openPodcastById(serverId, podcastId, fallbackPodcast)
        pushRoute(BrowseRoute.PodcastDetail(serverId, podcastId))
    }

    fun openPreparedPodcast(serverId: ServerId, podcastId: String, fallbackPodcast: Podcast? = null) {
        albumZoomController?.dismissImmediately()
        libraryBrowseViewModel.ensurePodcastPrepared(serverId, podcastId, fallbackPodcast)
        navState.pushRoute(BrowseRoute.PodcastDetail(serverId, podcastId), onSyncRoute = syncRoute)
    }

    fun openGenre(genreName: String) {
        libraryBrowseViewModel.selectGenre(genreName)
        pushRoute(BrowseRoute.LibrarySub(LibrarySubPage.GENRE_DETAIL(genreName)))
    }

    fun openLocalFolder(
        rootId: String,
        relativePath: String,
        displayTitle: String,
    ) {
        libraryBrowseViewModel.selectLocalFolderLocation(
            LocalFolderNavLocation(rootId = rootId, relativePath = relativePath),
        )
        pushRoute(
            BrowseRoute.LibrarySub(
                LibrarySubPage.LOCAL_FOLDER(
                    rootId = rootId,
                    relativePath = relativePath,
                    displayTitle = displayTitle,
                ),
            ),
        )
    }

    fun openLibrarySub(subPage: LibrarySubPage) {
        pushRoute(BrowseRoute.LibrarySub(subPage))
    }
}

@Composable
internal fun rememberBrowseNavigator(
    libraryBrowseViewModel: LibraryBrowseViewModel,
    navState: AppShellNavigationState,
    albumZoomController: AlbumZoomController? = null,
): BrowseNavigator = remember(libraryBrowseViewModel, navState, albumZoomController) {
    BrowseNavigator(
        libraryBrowseViewModel = libraryBrowseViewModel,
        navState = navState,
        albumZoomController = albumZoomController,
    )
}
