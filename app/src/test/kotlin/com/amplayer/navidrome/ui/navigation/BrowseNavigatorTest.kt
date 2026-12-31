package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseNavigatorTest {

    private val srv1 = ServerId("srv-1")
    private val srv2 = ServerId("srv-2")
    private val anchor = AlbumZoomAnchor(
        sourceKey = "src-1",
        boundsInRoot = Rect(0f, 0f, 200f, 200f),
    )

    @Test
    fun `isSameActiveZoomedAlbum reuses active same server+album and rejects different, closing, or dismissed overlays`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val zoom = AlbumZoomController(
                scope = scope,
                awaitNextFrame = { CompletableDeferred<Unit>().await() },
            )
            assertFalse(isSameActiveZoomedAlbum(null, srv1, "alb-1"))
            assertFalse(isSameActiveZoomedAlbum(zoom, srv1, "alb-1"))

            zoom.open(
                album = Album(
                    id = "alb-1",
                    serverId = srv1,
                    title = "Album 1",
                    displayArtist = "Artist 1",
                ),
                anchor = anchor,
            )

            assertTrue(isSameActiveZoomedAlbum(zoom, srv1, "alb-1"))
            assertFalse(isSameActiveZoomedAlbum(zoom, srv1, "alb-2"))
            assertFalse(isSameActiveZoomedAlbum(zoom, srv2, "alb-1"))

            zoom.dismissImmediately()
            assertFalse(isSameActiveZoomedAlbum(zoom, srv1, "alb-1"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `isSameActiveZoomedPodcast reuses active same server+podcast and rejects different or dismissed overlays`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val zoom = AlbumZoomController(
                scope = scope,
                awaitNextFrame = { CompletableDeferred<Unit>().await() },
            )
            assertFalse(isSameActiveZoomedPodcast(null, srv1, "pod-1"))
            assertFalse(isSameActiveZoomedPodcast(zoom, srv1, "pod-1"))

            zoom.openPodcast(
                podcast = Podcast(
                    id = "pod-1",
                    serverId = srv1,
                    title = "Podcast 1",
                ),
                anchor = anchor,
            )

            assertTrue(isSameActiveZoomedPodcast(zoom, srv1, "pod-1"))
            assertFalse(isSameActiveZoomedPodcast(zoom, srv1, "pod-2"))
            assertFalse(isSameActiveZoomedPodcast(zoom, srv2, "pod-1"))

            zoom.dismissImmediately()
            assertFalse(isSameActiveZoomedPodcast(zoom, srv1, "pod-1"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `shouldDismissZoomOnPush dismisses active zoom for non-same-source routes and keeps same detail`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val zoom = AlbumZoomController(
                scope = scope,
                awaitNextFrame = { CompletableDeferred<Unit>().await() },
            )
            assertFalse(shouldDismissZoomOnPush(zoom, BrowseRoute.LibrarySub(com.amplayer.navidrome.ui.LibrarySubPage.ALL_ALBUMS)))

            zoom.open(
                album = Album(id = "alb-1", serverId = srv1, title = "Album 1", displayArtist = "Artist 1"),
                anchor = anchor,
            )

            assertFalse(shouldDismissZoomOnPush(zoom, BrowseRoute.AlbumDetail(srv1, "alb-1")))
            assertTrue(shouldDismissZoomOnPush(zoom, BrowseRoute.AlbumDetail(srv1, "alb-2")))
            assertTrue(shouldDismissZoomOnPush(zoom, BrowseRoute.LibrarySub(com.amplayer.navidrome.ui.LibrarySubPage.ALL_ALBUMS)))
            assertTrue(shouldDismissZoomOnPush(zoom, BrowseRoute.ArtistDetail(srv1, "art-1", "Artist 1")))
            assertTrue(shouldDismissZoomOnPush(zoom, BrowseRoute.TabRoot))
        } finally {
            scope.cancel()
        }
    }
}
