package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumZoomSafeViewportFallbackTest {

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

        fun advanceFrames(count: Int, deltaMs: Long = 8L) {
            repeat(count) {
                frameTimeNanos += deltaMs * 1_000_000L
                val batch = ArrayList(waiters)
                waiters.clear()
                for ((cont, cb) in batch) {
                    if (cont.isActive) cont.resume(cb(frameTimeNanos))
                }
            }
        }
    }

    @Test
    fun safeViewportRejectsAnchorPushedBehindMiniPlayerAndBottomDock() {
        val origin = Offset.Zero
        val viewport = Size(1080f, 2400f)
        val bottomChromePx = 360f // ~137dp (MiniPlayer + Bottom Dock + navBar) at 2.625 density
        val density = 2.625f

        // Card normally visible above MiniPlayer
        val visibleCard = Rect(60f, 1200f, 480f, 1620f)
        assertTrue(
            isAlbumZoomAnchorInSafeViewport(
                boundsInRoot = visibleCard,
                visibleBoundsInRoot = visibleCard,
                hostOriginInRoot = origin,
                hostViewportSize = viewport,
                bottomChromeExclusionPx = bottomChromePx,
                densityPxPerDp = density,
            ),
        )

        // Card pushed behind MiniPlayer + Bottom Dock after Home inserts "Recently Played"
        val behindDockCard = Rect(60f, 2060f, 480f, 2480f)
        assertFalse(
            isAlbumZoomAnchorInSafeViewport(
                boundsInRoot = behindDockCard,
                visibleBoundsInRoot = Rect(60f, 2060f, 480f, 2400f),
                hostOriginInRoot = origin,
                hostViewportSize = viewport,
                bottomChromeExclusionPx = bottomChromePx,
                densityPxPerDp = density,
            ),
        )

        // Card mostly buried behind bottom dock (center below safeBottom = 2040)
        val mostlyOccludedCard = Rect(60f, 1980f, 480f, 2400f)
        assertFalse(
            isAlbumZoomAnchorInSafeViewport(
                boundsInRoot = mostlyOccludedCard,
                visibleBoundsInRoot = mostlyOccludedCard,
                hostOriginInRoot = origin,
                hostViewportSize = viewport,
                bottomChromeExclusionPx = bottomChromePx,
                densityPxPerDp = density,
            ),
        )
    }

    @Test
    fun centeredFallbackAnchorStaysStrictlyAboveBottomDockZone() {
        val origin = Offset.Zero
        val viewport = Size(1080f, 2400f)
        val bottomChromePx = 360f
        val safeBottom = viewport.height - bottomChromePx
        val heroRect = Rect(174f, 300f, 906f, 1032f)
        val pushedCard = Rect(60f, 2100f, 480f, 2520f)

        val fallback = computeCenteredFallbackCloseAnchorRect(
            hostOriginInRoot = origin,
            hostViewportSize = viewport,
            heroRectInHost = heroRect,
            bottomChromeExclusionPx = bottomChromePx,
            fallbackSourceBoundsInRoot = pushedCard,
        )

        assertEquals(viewport.width * 0.5f, fallback.center.x, 0.5f)
        assertTrue("Fallback target must stay above bottom dock (bottom=${fallback.bottom} <= $safeBottom)", fallback.bottom <= safeBottom)
        assertTrue("Fallback target must stay inside top viewport", fallback.top >= 0f)
        assertTrue("Fallback target must scale down cleanly from hero", fallback.width < heroRect.width)
    }

    @Test
    fun dismissReResolvesLiveBoundsAndFallsBackToCenteredDissolveWhenAnchorPushedBehindDock() {
        val clock = ManualFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        try {
            val controller = AlbumZoomController(
                scope = scope,
                timeScale = 1f,
                awaitNextFrame = { clock.withFrameNanos { } },
            ).apply {
                hostViewportSize = Size(1080f, 2400f)
                hostOriginInRoot = Offset.Zero
                screenCornerRadiusPx = 96f
                heroVisibleTopBoundaryPx = 220f
                bottomChromeExclusionPx = 360f
                densityPxPerDp = 2.625f
                heroArtworkBoundsInRoot = Rect(174f, 300f, 906f, 1032f)
            }
            val album = Album(
                id = "alb-guts",
                serverId = ServerId("srv-1"),
                title = "GUTS",
                displayArtist = "Olivia Rodrigo",
                coverArtId = "cov-guts",
            )
            val initialBounds = Rect(60f, 1200f, 480f, 1620f)
            val anchor = AlbumZoomAnchor(
                sourceKey = "home_alb_guts",
                boundsInRoot = initialBounds,
                cornerRadiusDp = 12f,
            )

            // Simulate Home shifting the original card down behind the MiniPlayer & Bottom Dock while open
            var liveBounds = initialBounds
            val resolver: () -> AlbumZoomLiveAnchorSnapshot? = {
                AlbumZoomLiveAnchorSnapshot(boundsInRoot = liveBounds, visibleBoundsInRoot = liveBounds)
            }
            controller.registerSourceLiveBoundsResolver(anchor.sourceKey, resolver)
            controller.open(album, anchor)
            clock.advanceFrames(100)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)

            // Home inserts "Recently Played" above -> original card moves behind the bottom dock
            liveBounds = Rect(60f, 2090f, 480f, 2510f)
            controller.dismissWithSpring()

            assertEquals(JellyZoomPhase.CLOSING, controller.phase)
            assertTrue("Pushed-behind-dock anchor must trigger centered dissolve fallback", controller.isOffscreenDissolving)
            assertNull("Original card must not stay blanked during fallback dissolve", controller.hiddenSourceKey)

            val resolvedTarget = controller.resolvedAnchorBoundsInRoot(anchor)
            assertEquals(540f, resolvedTarget.center.x, 1f)
            assertTrue(
                "Close target must NOT fly down into the bottom dock (bottom=${resolvedTarget.bottom})",
                resolvedTarget.bottom <= 2400f - 360f,
            )
        } finally {
            scope.cancel()
        }
    }
}
