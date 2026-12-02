package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.navigateToArtistPreservingZoom
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.resume

/**
 * Deterministic frame-stepped JVM unit tests verifying:
 * - Task #7: Navigating from ANY zoomed album (Home, Library, LibrarySub, ArtistDetail) to an
 *   artist hands off directly over the live album with zero flash back to the previous page,
 *   proper back-stack promotion, same-artist zoom-back, and mid-flight Back reversal.
 * - Task #8: Interruptible `CLOSING` allows immediate underlying scrolling (with live anchor
 *   tracking and off-screen/recycled dissolve), immediate opening of another album with zero
 *   stale-progress flash, seamless same-album mid-close reversal, and strictly synchronized
 *   `hiddenSourceKey` / `isSessionActive` draw guards.
 */
class AlbumZoomControllerTransitionTest {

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

    private val srv = ServerId("srv-1")

    private fun testAlbum(id: String): Album = Album(
        id = id,
        serverId = srv,
        title = "Album $id",
        displayArtist = "Artist $id",
        coverArtId = "cov-$id",
    )

    private fun testAnchor(
        key: String,
        top: Float = 800f,
        left: Float = 60f,
        size: Float = 420f,
    ): AlbumZoomAnchor = AlbumZoomAnchor(
        sourceKey = key,
        boundsInRoot = Rect(left, top, left + size, top + size),
        cornerRadiusDp = 12f,
    )

    private fun createController(clock: ManualFrameClock): Pair<AlbumZoomController, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        val controller = AlbumZoomController(
            scope = scope,
            timeScale = 1f,
            awaitNextFrame = { clock.withFrameNanos { } },
        ).apply {
            hostViewportSize = Size(1080f, 2400f)
            hostOriginInRoot = Offset.Zero
            screenCornerRadiusPx = 108f
            heroVisibleTopBoundaryPx = 267f
        }
        return controller to scope
    }

    // --- Task #7: Zoomed Album -> Artist zero-flash parallax handoff ---

    @Test
    fun `navigating from zoomed album over Home promotes album, enters parallax push handoff without flashing Home, and restores album on Back`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            var nowMs = 1_000L
            val nav = AppShellNavigationState(
                uptimeMsProvider = { nowMs },
                eventLogger = { _, _ -> },
            )
            val preparedAlbums = mutableListOf<String>()
            val openedArtists = mutableListOf<String>()

            val albumA = testAlbum("alb-A")
            val anchorA = testAnchor("home_alb_A")
            zoom.open(albumA, anchorA)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertTrue(zoom.isActive)
            assertTrue(zoom.isBlockingBackNavigation)
            assertEquals("home_alb_A", zoom.hiddenSourceKey)

            // Tap artist name inside zoomed Album A
            val artistY = ArtistRef("art-Y", "Artist Y")
            navigateToArtistPreservingZoom(
                serverId = srv,
                ref = artistY,
                navState = nav,
                albumZoomController = zoom,
                onEnsureAlbumPrepared = { _, id -> preparedAlbums.add(id) },
                onOpenArtistByRef = { _, ref -> openedArtists.add(ref.id) },
                onSyncRoute = {},
            )

            // 1. Back stack promoted Album A directly under Artist Y
            assertEquals(
                listOf(
                    BrowseRoute.TabRoot,
                    BrowseRoute.AlbumDetail(srv, "alb-A"),
                    BrowseRoute.ArtistDetail(srv, "art-Y", "Artist Y"),
                ),
                nav.backStack.map { it.route },
            )
            assertEquals(listOf("alb-A"), preparedAlbums)
            assertEquals(listOf("art-Y"), openedArtists)
            assertTrue(nav.lastNavForward)
            assertFalse(nav.lastNavWasRootSwitch)

            // 2. Zoom overlay stays alive in push-handoff mode (never unmounts prematurely to reveal Home!)
            assertTrue(zoom.isActive)
            assertTrue(zoom.isHandingOffToNavPush)
            assertFalse(zoom.isBlockingBackNavigation)
            assertNull(zoom.hiddenSourceKey)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertEquals(1f, zoom.progress, 1e-4f)

            // 3. Pending outgoing override targets Artist Y with promoted Album A as outgoing sheet
            val override = nav.pendingOutgoingOverride
            assertNotNull(override)
            assertEquals(nav.currentEntry.id, override!!.targetEntryId)
            assertEquals(BrowseRoute.AlbumDetail(srv, "alb-A"), override.promotedOutgoingEntry.route)
            assertEquals(nav.currentEntry.id, zoom.navPushHandoffTargetEntryId)

            // 4. IosNavTransitionState receives promoted Album A (NOT TabRoot!) and suppresses duplicate render
            val iosState = IosNavTransitionState(
                initialState = nav.backStack.first(),
                initialKey = "tab_LISTEN_NOW",
            )
            val started = iosState.onTargetChanged(
                nextState = nav.currentEntry,
                nextKey = "entry_${nav.currentEntry.id}_${nav.currentRoute}",
                isRootSwitch = nav.lastNavWasRootSwitch,
                isForward = nav.lastNavForward,
                currentProgress = 1f,
                outgoingOverrideState = override.promotedOutgoingEntry,
                outgoingOverrideKey = "entry_${override.promotedOutgoingEntry.id}_${override.promotedOutgoingEntry.route}",
                suppressOutgoing = zoom.isHandingOffToNavPush,
            )
            assertTrue(started)
            assertTrue(iosState.isSuppressingOutgoing)
            assertEquals(NavTransitionMode.PUSH, iosState.mode)
            assertEquals(BrowseRoute.AlbumDetail(srv, "alb-A"), iosState.outgoingState?.route)
            assertEquals(BrowseRoute.ArtistDetail(srv, "art-Y", "Artist Y"), iosState.activeState.route)

            // 5. Simulated 120Hz progress provider drives live outgoing album shift in lockstep
            var navP = 0.42f
            zoom.navPushProgressProvider = { navP }
            assertEquals(0.42f, zoom.readNavPushProgress(), 1e-4f)

            // 6. Push transition finishes -> clears zoom overlay cleanly, leaving Artist Y on top of Album A
            iosState.onTransitionFinished(iosState.transitionVersion)
            nav.clearPendingOutgoingOverride(zoom.navPushHandoffTargetEntryId)
            zoom.completeNavPushHandoff(zoom.navPushHandoffTargetEntryId)
            assertFalse(zoom.isActive)
            assertFalse(zoom.isHandingOffToNavPush)
            assertNull(nav.pendingOutgoingOverride)

            // 7. Back from Artist Y returns cleanly to Album A, and second Back returns to TabRoot
            assertTrue(nav.popRoute())
            assertEquals(BrowseRoute.AlbumDetail(srv, "alb-A"), nav.currentRoute)
            assertTrue(nav.popRoute())
            assertEquals(BrowseRoute.TabRoot, nav.currentRoute)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `navigating from zoomed album over LibrarySub or different Artist preserves continuity while same Artist zooms back`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            var nowMs = 1_000L
            val nav = AppShellNavigationState(
                uptimeMsProvider = { nowMs },
                eventLogger = { _, _ -> },
            )

            // Case A: LibrarySub(ALL_ALBUMS) -> zoomed Album -> Artist X
            nav.pushRoute(BrowseRoute.LibrarySub(LibrarySubPage.ALL_ALBUMS))
            zoom.open(testAlbum("alb-1"), testAnchor("lib_alb_1"))
            clock.advanceFrames(120)

            navigateToArtistPreservingZoom(
                serverId = srv,
                ref = ArtistRef("art-X", "Artist X"),
                navState = nav,
                albumZoomController = zoom,
                onEnsureAlbumPrepared = { _, _ -> },
                onOpenArtistByRef = { _, _ -> },
                onSyncRoute = {},
            )
            assertTrue(zoom.isHandingOffToNavPush)
            assertEquals(
                listOf(
                    BrowseRoute.TabRoot,
                    BrowseRoute.LibrarySub(LibrarySubPage.ALL_ALBUMS),
                    BrowseRoute.AlbumDetail(srv, "alb-1"),
                    BrowseRoute.ArtistDetail(srv, "art-X", "Artist X"),
                ),
                nav.backStack.map { it.route },
            )
            zoom.completeNavPushHandoff()
            nav.clearPendingOutgoingOverride()

            // Case B: Already on Artist X -> open Album 2 via zoom -> tap SAME Artist X -> zooms back!
            nowMs += 400L
            zoom.open(testAlbum("alb-2"), testAnchor("artist_alb_2"))
            clock.advanceFrames(120)
            val depthBefore = nav.backStack.size

            navigateToArtistPreservingZoom(
                serverId = srv,
                ref = ArtistRef("art-X", "Artist X"),
                navState = nav,
                albumZoomController = zoom,
                onEnsureAlbumPrepared = { _, _ -> },
                onOpenArtistByRef = { _, _ -> },
                onSyncRoute = {},
            )
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse(zoom.isHandingOffToNavPush)
            assertEquals(depthBefore, nav.backStack.size)
            assertEquals(BrowseRoute.ArtistDetail(srv, "art-X", "Artist X"), nav.currentRoute)
            zoom.dismissImmediately()

            // Case C: On Artist X -> open Album 2 via zoom -> tap DIFFERENT collaborating Artist Y -> hands off over Album 2
            nowMs += 400L
            zoom.open(testAlbum("alb-2"), testAnchor("artist_alb_2"))
            clock.advanceFrames(10) // Even while still mid-OPENING!
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)

            navigateToArtistPreservingZoom(
                serverId = srv,
                ref = ArtistRef("art-Y", "Artist Y"),
                navState = nav,
                albumZoomController = zoom,
                onEnsureAlbumPrepared = { _, _ -> },
                onOpenArtistByRef = { _, _ -> },
                onSyncRoute = {},
            )
            assertTrue(zoom.isHandingOffToNavPush)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertEquals(1f, zoom.progress, 1e-4f)
            assertEquals(BrowseRoute.AlbumDetail(srv, "alb-2"), nav.pendingOutgoingOverride?.promotedOutgoingEntry?.route)
            assertEquals(BrowseRoute.ArtistDetail(srv, "art-Y", "Artist Y"), nav.currentRoute)
        } finally {
            scope.cancel()
        }
    }

    // --- Task #8: Interruptible CLOSING, live scroll tracking, offscreen dissolve, rapid album switching ---

    @Test
    fun `closing releases underlying touches immediately, tracks moving anchor during scroll, and lands with zero premature flash`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val albumA = testAlbum("alb-A")
            val anchorA = testAnchor("grid_alb_A", top = 1000f)
            zoom.open(albumA, anchorA)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            val sessionA = zoom.openSessionId
            zoom.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse("Closing must never block underlying touches", zoom.shouldBlockUnderlyingTouchesWhileClosing)
            assertFalse("Closing must not swallow subsequent Back presses", zoom.isBlockingBackNavigation)
            assertTrue(zoom.isClosingDetailFadeActive)
            assertTrue(zoom.isSessionActive(sessionA))
            assertEquals("grid_alb_A", zoom.hiddenSourceKey)

            // User immediately scrolls Layer 0 upward while cover is still mid-flight!
            clock.advanceFrames(10) // ~80ms into close
            val scrolledRect1 = Rect(60f, 720f, 480f, 1140f)
            zoom.updateLiveSourceBounds("grid_alb_A", scrolledRect1, scrolledRect1)
            assertTrue("Must keep closing smoothly instead of abruptly teleporting", zoom.isActive)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertEquals(scrolledRect1, zoom.resolvedAnchorBoundsInRoot(anchorA))
            assertEquals("grid_alb_A", zoom.hiddenSourceKey)
            assertFalse(zoom.isOffscreenDissolving)

            // Continue scrolling past detail fade threshold -> detail unmounts cleanly while cover still tracks
            clock.advanceFrames(20) // ~240ms total (p < 0.24)
            assertFalse("Detail screen should unmount once detailContentAlpha reaches 0", zoom.isClosingDetailFadeActive)
            val scrolledRect2 = Rect(60f, 480f, 480f, 900f)
            zoom.updateLiveSourceBounds("grid_alb_A", scrolledRect2, scrolledRect2)
            assertTrue(zoom.isActive)
            assertEquals(scrolledRect2, zoom.resolvedAnchorBoundsInRoot(anchorA))
            assertEquals("grid_alb_A", zoom.hiddenSourceKey)

            // Finish settling into moved slot -> atomic cleanup
            clock.advanceFrames(120)
            assertFalse(zoom.isActive)
            assertFalse(zoom.isSessionActive(sessionA))
            assertNull(zoom.hiddenSourceKey)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `scrolling source anchor off-screen or recycling it during CLOSING dissolves smoothly instead of freezing over another card`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val albumA = testAlbum("alb-A")
            val anchorA = testAnchor("grid_alb_A", top = 600f)
            zoom.open(albumA, anchorA)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)

            zoom.dismissWithSpring()
            clock.advanceFrames(8)
            assertTrue(zoom.isActive)
            assertFalse(zoom.isOffscreenDissolving)

            // Fast scroll pushes Card A completely above top edge of viewport (bottom = -40 <= 0)
            val offscreenBounds = Rect(60f, -460f, 480f, -40f)
            zoom.updateLiveSourceBounds("grid_alb_A", offscreenBounds, null)
            assertTrue("Offscreen anchor must start smooth dissolve", zoom.isOffscreenDissolving)
            assertNull("Offscreen dissolve must release hiddenSourceKey", zoom.hiddenSourceKey)
            assertFalse("Offscreen dissolve unmounts detail layer cleanly", zoom.isClosingDetailFadeActive)
            assertEquals(
                "Offscreen bounds continue gliding off-edge instead of freezing in-viewport",
                offscreenBounds,
                zoom.resolvedAnchorBoundsInRoot(anchorA),
            )

            // Advance dissolve frames -> dissolveAlpha drops smoothly and clears cleanly
            clock.advanceFrames(4)
            assertTrue("Dissolve alpha should decrease monotonically", zoom.dissolveAlpha < 1f)
            clock.advanceFrames(20)
            assertFalse("Overlay must dismiss cleanly after offscreen dissolve", zoom.isActive)
            assertNull(zoom.hiddenSourceKey)

            // Also verify Lazy recycling (`onSourceArtworkDisposed`) triggers the same clean dissolve
            zoom.open(albumA, anchorA)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            zoom.dismissWithSpring()
            clock.advanceFrames(6)
            zoom.onSourceArtworkDisposed("grid_alb_A")
            assertTrue(zoom.isOffscreenDissolving)
            assertNull(zoom.hiddenSourceKey)
            clock.advanceFrames(25)
            assertFalse(zoom.isActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `tapping another album mid-CLOSING cancels prior album cleanly with zero stale progress flash and atomic hiddenSourceKey handoff`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val albumA = testAlbum("alb-A")
            val anchorA = testAnchor("grid_alb_A", top = 800f)
            val albumB = testAlbum("alb-B")
            val anchorB = testAnchor("grid_alb_B", top = 1300f)

            zoom.open(albumA, anchorA)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)

            val sessionA = zoom.openSessionId
            zoom.dismissWithSpring()
            clock.advanceFrames(6) // Mid-flight close (p ~ 0.75!)
            val midCloseP = zoom.progress
            assertTrue("Expected mid-flight closing progress > 0.3, got $midCloseP", midCloseP > 0.3f)

            // User immediately taps Album B while Album A is still shrinking!
            zoom.open(albumB, anchorB)
            val sessionB = zoom.openSessionId

            assertNotEquals("New album must allocate fresh openSessionId", sessionA, sessionB)
            assertFalse("Old session guard must immediately fail on Frame 0", zoom.isSessionActive(sessionA))
            assertTrue(zoom.isSessionActive(sessionB))
            assertEquals("alb-B", zoom.activeAlbum?.id)
            assertEquals("grid_alb_B", zoom.hiddenSourceKey)
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            assertEquals("Frame 0 of Album B MUST be exactly 0f (no stale mid-close flash!)", 0f, zoom.progress, 1e-5f)
            assertEquals(Offset.Zero, zoom.offsetPx)
            assertFalse(zoom.reversingFromTightClose)
            assertFalse(zoom.isOffscreenDissolving)

            // Settles cleanly into Album B
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertEquals(1f, zoom.progress, 1e-4f)
            assertEquals("alb-B", zoom.activeAlbum?.id)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `re-tapping the same album mid-CLOSING reverses smoothly in place without progress jump or flash`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val albumA = testAlbum("alb-A")
            val anchorA = testAnchor("grid_alb_A", top = 900f)
            zoom.open(albumA, anchorA)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)

            // 1. Re-tap while detail layer is still mounted (p ~ 0.55) after slight scroll -> keeps
            // exact session, reverses from p, and refreshes resolved bounds to the freshly tapped anchor!
            val session1 = zoom.openSessionId
            zoom.dismissWithSpring()
            clock.advanceFrames(12) // ~96ms -> p ~ 0.52
            val staleLiveRect = Rect(60f, 820f, 480f, 1240f)
            zoom.updateLiveSourceBounds("grid_alb_A", staleLiveRect, staleLiveRect)
            val pBeforeReopen = zoom.progress
            assertTrue("Expected p in (0.30, 0.85), got $pBeforeReopen", pBeforeReopen in 0.30f..0.85f)
            assertTrue(zoom.isClosingDetailFadeActive)

            val freshAnchorA = testAnchor("grid_alb_A", top = 760f)
            zoom.open(albumA, freshAnchorA)
            assertEquals("Keeping mounted detail avoids remount flash", session1, zoom.openSessionId)
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            assertTrue(zoom.reversingFromTightClose)
            assertEquals("Reversal must start at exact live progress (0px jump)", pBeforeReopen, zoom.progress, 1e-4f)
            assertEquals("Freshly tapped anchor bounds must supersede prior live bounds", freshAnchorA.boundsInRoot, zoom.resolvedAnchorBoundsInRoot(freshAnchorA))
            assertEquals("grid_alb_A", zoom.hiddenSourceKey)

            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertFalse(zoom.reversingFromTightClose)
            assertEquals(1f, zoom.progress, 1e-4f)

            // 2. Re-tap later during close after detail unmounted (p ~ 0.14) -> fresh session, still reverses from p!
            zoom.dismissWithSpring()
            clock.advanceFrames(30) // ~240ms -> p < 0.24
            val pLate = zoom.progress
            assertTrue("Expected late close p in (0.04, 0.24), got $pLate", pLate in 0.04f..0.24f)
            assertFalse(zoom.isClosingDetailFadeActive)

            zoom.open(albumA, anchorA)
            assertNotEquals("Unmounted detail allocates clean session on reopen", session1, zoom.openSessionId)
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            assertTrue(zoom.reversingFromTightClose)
            assertEquals(pLate, zoom.progress, 1e-4f)

            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertEquals(1f, zoom.progress, 1e-4f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `dismissImmediately atomically invalidates session guard and hiddenSourceKey together`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            zoom.open(testAlbum("alb-A"), testAnchor("card_A"))
            clock.advanceFrames(20)
            val session = zoom.openSessionId
            assertTrue(zoom.isSessionActive(session))
            assertEquals("card_A", zoom.hiddenSourceKey)

            zoom.dismissImmediately()
            assertFalse(zoom.isActive)
            assertFalse(zoom.isSessionActive(session))
            assertNull(zoom.hiddenSourceKey)
            assertEquals(0f, zoom.progress, 1e-5f)
            assertEquals(Offset.Zero, zoom.offsetPx)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `source scrolling back on-screen during offscreen dissolve and rapid multi-album browsing leave zero orphaned state`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val albumA = testAlbum("alb-A")
            val albumB = testAlbum("alb-B")
            val albumC = testAlbum("alb-C")
            val anchorA = testAnchor("card_A", top = 300f)
            val anchorB = testAnchor("card_B", top = 800f)
            val anchorC = testAnchor("card_C", top = 1300f)

            // 1. Open A -> close -> scroll A offscreen (starts dissolve) -> scroll A back on-screen -> dismisses cleanly
            zoom.open(albumA, anchorA)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            zoom.dismissWithSpring()
            clock.advanceFrames(6)
            zoom.updateLiveSourceBounds("card_A", Rect(60f, -500f, 480f, -80f), null)
            assertTrue(zoom.isOffscreenDissolving)
            assertNull(zoom.hiddenSourceKey)
            clock.advanceFrames(2)
            zoom.updateLiveSourceBounds("card_A", Rect(60f, 100f, 480f, 520f), Rect(60f, 100f, 480f, 520f))
            assertFalse("Re-entering viewport during dissolve hands off immediately to real card", zoom.isActive)
            assertNull(zoom.hiddenSourceKey)

            // 2. Rapid browsing chain: Open A -> close -> immediately scroll & open B -> close -> open C -> close -> settle
            zoom.open(albumA, anchorA)
            clock.advanceFrames(30)
            zoom.dismissWithSpring()
            clock.advanceFrames(5)
            zoom.updateLiveSourceBounds("card_A", Rect(60f, 200f, 480f, 620f), Rect(60f, 200f, 480f, 620f))
            zoom.open(albumB, anchorB)
            assertEquals("alb-B", zoom.activeAlbum?.id)
            assertEquals("card_B", zoom.hiddenSourceKey)
            assertEquals(0f, zoom.progress, 1e-5f)

            clock.advanceFrames(25)
            zoom.dismissWithSpring()
            clock.advanceFrames(4)
            zoom.open(albumC, anchorC)
            assertEquals("alb-C", zoom.activeAlbum?.id)
            assertEquals("card_C", zoom.hiddenSourceKey)
            assertEquals(0f, zoom.progress, 1e-5f)

            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            zoom.dismissWithSpring()
            clock.advanceFrames(150)
            assertFalse(zoom.isActive)
            assertNull(zoom.hiddenSourceKey)
        } finally {
            scope.cancel()
        }
    }
}
