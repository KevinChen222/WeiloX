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
        if (zoom != null && shouldDismissZoomOnPush(zoom, route)) {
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
     * Navigates to an album from an overlay/player context.
     *
     * When the same `(serverId, albumId)` is already open in the active zoomed album overlay
     * (not closing/handing off), reuses it in place without dismissing or rebuilding. Otherwise
     * dismisses any different zoom overlay, reuses pre-warmed route state via
     * [LibraryBrowseViewModel.ensureAlbumPrepared], and pushes onto [navState] (defaulting to
     * [silentTransition] = `true` so commits underneath an opaque full-screen player mount with
     * zero horizontal slide-in animation; identical stack-top routes are deduplicated in place).
     */
    fun openPreparedAlbum(
        serverId: ServerId,
        albumId: String,
        silentTransition: Boolean = true,
    ) {
        if (isSameActiveZoomedAlbum(albumZoomController, serverId, albumId)) {
            libraryBrowseViewModel.ensureAlbumPrepared(serverId, albumId)
            return
        }
        albumZoomController?.dismissImmediately()
        libraryBrowseViewModel.ensureAlbumPrepared(serverId, albumId)
        navState.pushRoute(
            route = BrowseRoute.AlbumDetail(serverId, albumId),
            onSyncRoute = syncRoute,
            silent = silentTransition,
        )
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

    fun openPreparedArtists(
        serverId: ServerId,
        refs: ImmutableList<ArtistRef>,
        silentTransition: Boolean = true,
    ) {
        when {
            refs.size == 1 -> {
                val ref = refs.first()
                albumZoomController?.dismissImmediately()
                libraryBrowseViewModel.ensureArtistPrepared(serverId, ref)
                navState.pushRoute(
                    route = BrowseRoute.ArtistDetail(serverId, ref.id, ref.name),
                    onSyncRoute = syncRoute,
                    silent = silentTransition,
                )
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

    fun openPreparedPodcast(
        serverId: ServerId,
        podcastId: String,
        fallbackPodcast: Podcast? = null,
        silentTransition: Boolean = true,
    ) {
        if (isSameActiveZoomedPodcast(albumZoomController, serverId, podcastId)) {
            libraryBrowseViewModel.ensurePodcastPrepared(serverId, podcastId, fallbackPodcast)
            return
        }
        albumZoomController?.dismissImmediately()
        libraryBrowseViewModel.ensurePodcastPrepared(serverId, podcastId, fallbackPodcast)
        navState.pushRoute(
            route = BrowseRoute.PodcastDetail(serverId, podcastId),
            onSyncRoute = syncRoute,
            silent = silentTransition,
        )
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

internal fun isSameActiveZoomedAlbum(
    zoomController: AlbumZoomController?,
    serverId: ServerId,
    albumId: String,
): Boolean {
    val zoom = zoomController ?: return false
    if (!zoom.isBlockingBackNavigation) return false
    val active = zoom.activeAlbum ?: return false
    return active.serverId == serverId && active.id == albumId
}

internal fun isSameActiveZoomedPodcast(
    zoomController: AlbumZoomController?,
    serverId: ServerId,
    podcastId: String,
): Boolean {
    val zoom = zoomController ?: return false
    if (!zoom.isBlockingBackNavigation) return false
    val active = zoom.activePodcast ?: return false
    return active.serverId == serverId && active.id == podcastId
}

internal fun shouldDismissZoomOnPush(
    zoom: AlbumZoomController,
    route: BrowseRoute,
): Boolean {
    if (zoom.phase == JellyZoomPhase.CLOSING || zoom.isHandingOffToNavPush) return true
    if (!zoom.isBlockingBackNavigation) return false
    return when (route) {
        is BrowseRoute.AlbumDetail -> !isSameActiveZoomedAlbum(zoom, route.serverId, route.albumId)
        is BrowseRoute.PodcastDetail -> !isSameActiveZoomedPodcast(zoom, route.serverId, route.podcastId)
        else -> true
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
