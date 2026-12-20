package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.common.resolvePlaylistCoverSignature
import com.amplayer.navidrome.ui.navigateToArtistPreservingZoom
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastAlbumZoomTransitionTest {

    private class ManualFrameClock : MonotonicFrameClock {
        private var frameTimeNanos: Long = 1_000_000_000L
        private val waiters = ArrayDeque<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
            suspendCancellableCoroutine { cont ->
                @Suppress("UNCHECKED_CAST")
                val entry = (cont as CancellableContinuation<Any?>) to (onFrame as (Long) -> Any?)
                waiters.addLast(entry)
                cont.invokeOnCancellation { waiters.remove(entry) }
            }

        fun advanceFrame(deltaMs: Long = 8L) {
            frameTimeNanos += deltaMs * 1_000_000L
            val batch = ArrayList<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>(waiters.size)
            while (waiters.isNotEmpty()) {
                batch.add(waiters.removeFirst())
            }
            for ((cont, cb) in batch) {
                if (cont.isActive) {
                    cont.resume(cb(frameTimeNanos))
                }
            }
        }

        fun advanceFrames(count: Int, deltaMs: Long = 8L) {
            repeat(count) { advanceFrame(deltaMs) }
        }
    }

    private val pluginServer = ServerId("plugin:demo-podcast")

    private fun testPodcast(
        id: String,
        serverId: ServerId? = pluginServer,
        coverArt: String? = "https://cdn.example.com/podcast/$id.jpg?param=400y400",
    ): Podcast = Podcast(
        id = id,
        title = "Podcast $id",
        host = "Host $id",
        coverArt = coverArt,
        serverId = serverId,
    )

    private fun testAnchor(
        sourceKey: String,
        left: Float = 60f,
        top: Float = 720f,
        size: Float = 440f,
    ): AlbumZoomAnchor = AlbumZoomAnchor(
        sourceKey = sourceKey,
        boundsInRoot = Rect(left, top, left + size, top + size),
        cornerRadiusDp = 10f,
    )

    private fun createController(clock: ManualFrameClock): Pair<AlbumZoomController, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        val controller = AlbumZoomController(
            scope = scope,
            awaitNextFrame = { clock.withFrameNanos { } },
        ).apply {
            hostViewportSize = Size(1080f, 2340f)
            densityPxPerDp = 3f
            screenCornerRadiusPx = 108f
        }
        return controller to scope
    }

    @Test
    fun `PodcastTarget resolves fallback serverId and cover request across tiers`() {
        val podcastWithoutServer = testPodcast(id = "pc-1", serverId = null, coverArt = "  https://cdn.example.com/p1.jpg  ")
        val target = AlbumZoomTarget.PodcastTarget(podcastWithoutServer, fallbackServerId = pluginServer)

        assertEquals(pluginServer, target.serverId)
        assertEquals("podcast:plugin:demo-podcast:pc-1", target.targetKey)
        assertEquals("https://cdn.example.com/p1.jpg", target.coverArtId)
        val detailReq = requireNotNull(target.toCoverRequest(CoverArtTier.DETAIL_640))
        assertEquals(pluginServer, detailReq.serverId)
        assertEquals(CoverArtTier.DETAIL_640, detailReq.tier)

        val blankCoverTarget = AlbumZoomTarget.PodcastTarget(testPodcast(id = "pc-2", coverArt = "  "))
        assertNull(blankCoverTarget.toCoverRequest(CoverArtTier.GRID_400))
    }

    @Test
    fun `shouldFetchZoomDetailUpgrade skips redundant 640px fetch when ORIGINAL or DETAIL_640 is cached`() {
        val orig = "cover:srv-1:a1:original"
        val detail = "cover:srv-1:a1:640"
        val grid = "cover:srv-1:a1:400"
        val thumb = "cover:srv-1:a1:240"

        assertFalse(shouldFetchZoomDetailUpgrade(matchedCacheKeyName = orig, originalCacheKey = orig, detailCacheKey = detail))
        assertFalse(shouldFetchZoomDetailUpgrade(matchedCacheKeyName = detail, originalCacheKey = orig, detailCacheKey = detail))
        assertTrue(shouldFetchZoomDetailUpgrade(matchedCacheKeyName = grid, originalCacheKey = orig, detailCacheKey = detail))
        assertTrue(shouldFetchZoomDetailUpgrade(matchedCacheKeyName = thumb, originalCacheKey = orig, detailCacheKey = detail))
        assertTrue(shouldFetchZoomDetailUpgrade(matchedCacheKeyName = null, originalCacheKey = orig, detailCacheKey = detail))
        assertFalse(shouldFetchZoomDetailUpgrade(matchedCacheKeyName = grid, originalCacheKey = orig, detailCacheKey = null))
    }

    @Test
    fun `normal tap opens PodcastDetail via AlbumZoom and closes back to originating card`() {
        val clock = ManualFrameClock()
        val (controller, scope) = createController(clock)
        try {
            val podcast = testPodcast("pc-normal")
            val sourceKey = "library_sub_podcast_pc-normal"
            val anchor = testAnchor(sourceKey)

            controller.openPodcast(podcast, anchor)
            assertTrue(controller.isActive)
            assertEquals(JellyZoomPhase.OPENING, controller.phase)
            assertEquals(podcast, controller.activePodcast)
            assertNull(controller.activeAlbum)
            assertEquals(sourceKey, controller.hiddenSourceKey)
            assertTrue(controller.isSourceHidden(sourceKey))
            assertFalse(controller.isOpeningFromFloatingPreview)

            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)
            assertTrue(controller.settledHandoffLatched)

            controller.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, controller.phase)
            assertTrue(controller.isSourceHidden(sourceKey))

            clock.advanceFrames(120)
            assertFalse(controller.isActive)
            assertNull(controller.activePodcast)
            assertNull(controller.activeTarget)
            assertNull(controller.hiddenSourceKey)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `long-press preview tap opens from preview bounds and closes back to original podcast card`() {
        val clock = ManualFrameClock()
        val (controller, scope) = createController(clock)
        try {
            val podcast = testPodcast("pc-preview")
            val sourceKey = "library_rec_podcast_pc-preview"
            val cardBounds = Rect(560f, 1200f, 1000f, 1640f)
            val previewBounds = Rect(140f, 300f, 940f, 1100f)
            val anchor = AlbumZoomAnchor(
                sourceKey = sourceKey,
                boundsInRoot = cardBounds,
                cornerRadiusDp = 10f,
            ).withFloatingPreviewOpening(
                liveArtworkBoundsInRoot = previewBounds,
                cornerRadiusDp = 10f,
                scrimAlpha = 0.42f,
            )

            controller.openPodcast(podcast, anchor)
            assertTrue(controller.isActive)
            assertTrue(controller.isOpeningFromFloatingPreview)

            // Frame 0 opening artwork rect starts from the enlarged preview position, not the grid slot.
            val openStartFrame = requireNotNull(controller.resolveCurrentFrame())
            assertEquals(previewBounds.center.x, openStartFrame.artworkRect.center.x, 1.5f)
            assertEquals(previewBounds.center.y, openStartFrame.artworkRect.center.y, 1.5f)

            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)
            assertFalse(controller.isOpeningFromFloatingPreview)

            // Closing returns strictly to the originating grid card bounds, not the preview bounds.
            controller.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, controller.phase)
            assertEquals(cardBounds, controller.resolvedAnchorBoundsInRoot(anchor))

            clock.advanceFrames(120)
            assertFalse(controller.isActive)
            assertNull(controller.hiddenSourceKey)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `duplicate podcast cards across sections isolate hiding and live bounds tracking by sourceKey`() {
        val clock = ManualFrameClock()
        val (controller, scope) = createController(clock)
        try {
            val podcast = testPodcast("shared-pc")
            val subKey = "library_sub_podcast_shared-pc"
            val recKey = "library_rec_podcast_shared-pc"
            val recInitial = Rect(560f, 1100f, 1000f, 1540f)
            val recScrolled = Rect(560f, 920f, 1000f, 1360f)
            val subBounds = Rect(60f, 400f, 500f, 840f)

            val recAnchor = AlbumZoomAnchor(sourceKey = recKey, boundsInRoot = recInitial, cornerRadiusDp = 10f)
            controller.openPodcast(podcast, recAnchor)

            assertTrue(controller.isSourceHidden(recKey))
            assertFalse(controller.isSourceHidden(subKey))
            assertTrue(controller.isTrackingSourceBounds(recKey))
            assertFalse(controller.isTrackingSourceBounds(subKey))

            // Updates from the other duplicate card must be ignored.
            controller.updateLiveSourceBounds(subKey, subBounds)
            assertEquals(recInitial, controller.resolvedAnchorBoundsInRoot(recAnchor))

            // Updates from the originating card update the live close destination.
            controller.updateLiveSourceBounds(recKey, recScrolled)
            assertEquals(recScrolled, controller.resolvedAnchorBoundsInRoot(recAnchor))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `interruptible podcast close demotes previous podcast flight and supports same-card reversal`() {
        val clock = ManualFrameClock()
        val (controller, scope) = createController(clock)
        try {
            val podcastA = testPodcast("pc-a")
            val podcastB = testPodcast("pc-b")
            val anchorA = testAnchor("library_sub_podcast_pc-a", left = 60f, top = 720f)
            val anchorB = testAnchor("library_sub_podcast_pc-b", left = 560f, top = 720f)

            controller.openPodcast(podcastA, anchorA)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)

            // Begin closing A, then immediately open B mid-close -> A retires in parallel.
            controller.dismissWithSpring()
            clock.advanceFrames(6)
            assertEquals(JellyZoomPhase.CLOSING, controller.phase)

            controller.openPodcast(podcastB, anchorB)
            assertEquals(podcastB, controller.activePodcast)
            assertEquals(JellyZoomPhase.OPENING, controller.phase)
            assertEquals(1, controller.retiringFlights.size)
            assertEquals(anchorA.sourceKey, controller.retiringFlights.first().anchor.sourceKey)
            assertTrue(controller.isSourceHidden(anchorA.sourceKey))
            assertTrue(controller.isSourceHidden(anchorB.sourceKey))

            // Settle B and retiring A, then close B and reverse B mid-close.
            controller.setHeroArtworkComposed(true)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)
            assertTrue(controller.retiringFlights.isEmpty())

            controller.dismissWithSpring()
            clock.advanceFrames(6)
            val midCloseProgress = controller.progress
            assertTrue("Expected mid-close progress in (0.02, 0.98) but was $midCloseProgress", midCloseProgress in 0.02f..0.98f)

            controller.openPodcast(podcastB, anchorB)
            assertEquals(JellyZoomPhase.OPENING, controller.phase)
            assertTrue(controller.reversingFromTightClose)
            assertEquals(midCloseProgress, controller.progress, 0.02f)

            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `navigateToArtistPreservingZoom promotes zoomed PodcastDetail onto back stack`() {
        val clock = ManualFrameClock()
        val (controller, scope) = createController(clock)
        try {
            val navState = AppShellNavigationState(
                uptimeMsProvider = { 1_000L },
                eventLogger = { _, _ -> },
            )
            val podcast = testPodcast("pc-artist-jump")
            controller.openPodcast(podcast, testAnchor("library_sub_podcast_pc-artist-jump"))
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)

            var preparedPodcastId: String? = null
            var openedArtistId: String? = null
            navigateToArtistPreservingZoom(
                serverId = pluginServer,
                ref = ArtistRef(id = "ar-7", name = "Host Artist"),
                navState = navState,
                albumZoomController = controller,
                onEnsureAlbumPrepared = { _, _ -> },
                onEnsurePodcastPrepared = { _, id, _ -> preparedPodcastId = id },
                onOpenArtistByRef = { _, ref -> openedArtistId = ref.id },
                onSyncRoute = {},
            )

            assertEquals("pc-artist-jump", preparedPodcastId)
            assertEquals("ar-7", openedArtistId)
            assertTrue(controller.isHandingOffToNavPush)
            assertNotNull(controller.navPushHandoffTargetEntryId)
            val routes = navState.backStack.map { it.route }
            assertEquals(BrowseRoute.PodcastDetail(pluginServer, "pc-artist-jump"), routes[routes.lastIndex - 1])
            assertEquals(BrowseRoute.ArtistDetail(pluginServer, "ar-7", "Host Artist"), routes.last())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `resolvePlaylistCoverSignature normalizes unsigned plugin CDN resize variants`() {
        val summary = Playlist(
            id = "pl-1",
            serverId = pluginServer,
            name = "Mix",
            coverArtId = "http://cdn.example.com/pl/cover.jpg?param=200y200",
        )
        val detail = summary.copy(
            coverArtId = "https://cdn.example.com/pl/cover.jpg?param=600y600",
        )
        assertEquals(
            resolvePlaylistCoverSignature(summary, customCoverPath = null),
            resolvePlaylistCoverSignature(detail, customCoverPath = null),
        )
    }
}
