package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.LibrarySubPage
import com.amplayer.navidrome.ui.artwork.computeColdBloomClipMetrics
import com.amplayer.navidrome.ui.navigateToArtistPreservingZoom
import com.amplayer.navidrome.ui.resolveAlbumBackdropFallback
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.resume
import kotlin.math.hypot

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

    @Test
    fun `interrupting drag-dismiss CLOSING or canceling drag always resets offset, progress, and corner state to full SETTLED`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val album = testAlbum("alb-stevie")
            val anchor = testAnchor("card_stevie", top = 640f)
            zoom.open(album, anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            // 1. Short drag -> cancel return -> must settle cleanly at (1f, Offset.Zero)
            zoom.beginCoverDrag()
            zoom.updateCoverDrag(Offset(32f, 48f), 1080f, 2400f)
            assertEquals(JellyZoomPhase.DRAGGING, zoom.phase)
            assertTrue(zoom.progress < 1f)
            zoom.endCoverDrag(Offset(32f, 48f), Offset.Zero, 3f)
            assertEquals(JellyZoomPhase.CANCELING, zoom.phase)
            // Stale drag update after release must be ignored
            zoom.updateCoverDrag(Offset(140f, 220f), 1080f, 2400f)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertTrue(zoom.settledHandoffLatched)
            assertEquals(1f, zoom.progress, 1e-4f)
            assertEquals(Offset.Zero, zoom.offsetPx)
            assertNull(zoom.closingOriginRect)

            // 2. Drag-dismiss fling -> mid-CLOSING beginCoverDrag must be rejected; re-opening same album must fully reset
            zoom.beginCoverDrag()
            zoom.updateCoverDrag(Offset(-60f, 340f), 1080f, 2400f)
            zoom.endCoverDrag(Offset(-60f, 340f), Offset(-180f, 2400f), 3f)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            clock.advanceFrames(4)
            zoom.beginCoverDrag()
            assertEquals("CLOSING must never re-enter DRAGGING", JellyZoomPhase.CLOSING, zoom.phase)

            // Re-tap same album mid-flight -> must open cleanly to full-screen SETTLED with zero residual offset
            zoom.open(album, anchor)
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            assertEquals(Offset.Zero, zoom.offsetPx)
            assertNull(zoom.closingOriginRect)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertTrue(zoom.settledHandoffLatched)
            assertEquals(1f, zoom.progress, 1e-4f)
            assertEquals(Offset.Zero, zoom.offsetPx)
            assertNull(zoom.closingOriginRect)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `taking over cover drag mid-OPENING tracks live drag updates without freezing and settles cleanly on cancel or dismiss`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val album = testAlbum("alb-justice")
            val anchor = testAnchor("card_justice", top = 920f, left = 540f, size = 460f)

            // 1. Very early OPENING (< 0.35f) must reject accidental drag takeover so open() completes
            zoom.open(album, anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            assertTrue(zoom.progress < AlbumZoomController.MIN_OPENING_DRAG_TAKEOVER_PROGRESS)
            assertFalse(zoom.beginCoverDrag())
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)

            // Advance into late OPENING (~0.75..0.95, still before SETTLED)
            var guard = 0
            while (zoom.phase == JellyZoomPhase.OPENING && zoom.progress < 0.80f && guard < 120) {
                clock.advanceFrame(8L)
                guard++
            }
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            assertTrue("Expected late OPENING progress >= 0.80f, was ${zoom.progress}", zoom.progress >= 0.80f)

            // 2. Immediate drag takeover during OPENING -> updateCoverDrag must smoothly track live values
            // and never freeze when dragSnapJob cancels beginCoverDrag's snap job
            assertTrue(zoom.beginCoverDrag())
            assertEquals(JellyZoomPhase.DRAGGING, zoom.phase)
            zoom.updateCoverDrag(Offset(-24f, 60f), 1080f, 2400f)
            val p1 = zoom.progress
            val o1 = zoom.offsetPx
            assertTrue(p1 < 1f)
            assertTrue(o1.y > 0f)

            zoom.updateCoverDrag(Offset(-48f, 280f), 1080f, 2400f)
            val p2 = zoom.progress
            val o2 = zoom.offsetPx
            assertTrue("Drag progress must shrink further as finger moves down ($p2 < $p1)", p2 < p1)
            assertTrue("Drag offsetY must follow finger downward ($o2 > $o1)", o2.y > o1.y)

            // Abnormal gesture cancellation fallback (0, 0) must rebound cleanly to SETTLED(1f, 0f, 0f)
            zoom.endCoverDrag(Offset.Zero, Offset.Zero, 3f)
            assertEquals(JellyZoomPhase.CANCELING, zoom.phase)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertTrue(zoom.settledHandoffLatched)
            assertEquals(1f, zoom.progress, 1e-4f)
            assertEquals(Offset.Zero, zoom.offsetPx)

            // 3. Mid-OPENING drag takeover followed by full dismiss must close cleanly
            zoom.dismissImmediately()
            zoom.open(album, anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            guard = 0
            while (zoom.phase == JellyZoomPhase.OPENING && zoom.progress < 0.80f && guard < 120) {
                clock.advanceFrame(8L)
                guard++
            }
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            assertTrue(zoom.beginCoverDrag())
            zoom.updateCoverDrag(Offset(-40f, 360f), 1080f, 2400f)
            zoom.endCoverDrag(Offset(-40f, 360f), Offset(-120f, 1800f), 3f)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            clock.advanceFrames(150)
            assertFalse("Mid-OPENING drag dismiss must complete cleanly", zoom.isActive)
            assertNull(zoom.hiddenSourceKey)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `computeAlbumHeroShadowStrength ramps monotonically from 0_18 to 1_0 and clamps invalid inputs`() {
        assertEquals(0f, computeAlbumHeroShadowStrength(Float.NaN), 1e-6f)
        assertEquals(0f, computeAlbumHeroShadowStrength(-0.2f), 1e-6f)
        assertEquals(0f, computeAlbumHeroShadowStrength(0.18f), 1e-6f)
        assertEquals(0.5f, computeAlbumHeroShadowStrength(0.59f), 1e-4f)
        assertEquals(1f, computeAlbumHeroShadowStrength(1f), 1e-6f)
        assertEquals(1f, computeAlbumHeroShadowStrength(1.25f), 1e-6f)

        var prev = computeAlbumHeroShadowStrength(0.18f)
        for (step in 1..20) {
            val p = 0.18f + 0.82f * (step / 20f)
            val cur = computeAlbumHeroShadowStrength(p)
            assertTrue("Shadow strength must increase monotonically ($cur >= $prev at p=$p)", cur >= prev)
            prev = cur
        }
    }

    @Test
    fun `refined top chrome, content fade, portrait drag-dismiss shell, and light backdrop fallback behave smoothly`() {
        // 1. Light-mode cold backdrop fallback must never flash dark/black
        val coldLight = resolveAlbumBackdropFallback(
            palette = ArtworkPalette.defaultFor(isDarkTheme = false, isOledMode = false),
            isDarkTheme = false,
            lightFallbackColor = Color(0xFFF6F6F8),
        )
        assertTrue("Cold fallback in light mode must stay light", coldLight.isLightBackdrop)

        // 2. Top chrome smoothly fades in on OPENING [0.55..0.92] and fades out on DRAGGING [0.96..0.72]
        assertEquals(0f, computeAlbumTopChromeAlpha(JellyZoomPhase.OPENING, 0.50f, false, false), 1e-4f)
        assertTrue(computeAlbumTopChromeAlpha(JellyZoomPhase.OPENING, 0.75f, false, false) in 0.4f..0.7f)
        assertEquals(1f, computeAlbumTopChromeAlpha(JellyZoomPhase.OPENING, 0.95f, false, false), 1e-4f)
        assertEquals(1f, computeAlbumTopChromeAlpha(JellyZoomPhase.DRAGGING, 0.96f, false, false), 1e-4f)
        assertTrue(computeAlbumTopChromeAlpha(JellyZoomPhase.DRAGGING, 0.84f, false, false) in 0.4f..0.6f)
        assertEquals(0f, computeAlbumTopChromeAlpha(JellyZoomPhase.DRAGGING, 0.72f, false, false), 1e-4f)

        // 3. Detail content fades early during DRAGGING/CLOSING [0.94..0.58]
        assertEquals(1f, computeAlbumDetailContentAlpha(JellyZoomPhase.DRAGGING, 0.95f, false, false, 1f), 1e-4f)
        assertTrue(computeAlbumDetailContentAlpha(JellyZoomPhase.DRAGGING, 0.76f, false, false, 1f) in 0.4f..0.6f)
        assertEquals(0f, computeAlbumDetailContentAlpha(JellyZoomPhase.CLOSING, 0.58f, false, false, 1f), 1e-4f)

        // 4. Portrait HeroAlbumCard drag-dismiss closing hugs artwork tightly by p <= 0.30 and
        // converges seamlessly onto portrait sourceRect aspect ratio with smooth overlay fade-in
        val portraitSource = Rect(540f, 300f, 540f + 544f, 300f + 640f)
        val fullRect = Rect(0f, 0f, 1080f, 2400f)
        val heroRect = Rect(175f, 330f, 906f, 1061f)
        val originRect = Rect(120f, 420f, 120f + 756f, 420f + 1680f)
        val baseAt030 = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0.30f,
            offsetPx = Offset(10f, 40f),
            phase = JellyZoomPhase.CLOSING,
            sourceArtworkRect = portraitSource,
            fullViewportRect = fullRect,
            targetHeroArtworkRect = heroRect,
            sourceCornerDp = 16f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = 3f,
            closingOriginRect = originRect,
            closingOriginCornerPx = 96f,
        )
        val refinedAt030 = refineZoomFrameForHost(
            baseFrame = baseAt030,
            phase = JellyZoomPhase.CLOSING,
            rawProgress = 0.30f,
            offsetPx = Offset(10f, 40f),
            sourceRect = portraitSource,
            heroRect = heroRect,
            fullRect = fullRect,
            closingOriginRect = originRect,
            closingOriginCornerPx = 96f,
            sourceCornerDp = 16f,
            targetHeroCornerDp = 12f,
            densityPxPerDp = 3f,
            settledHandoffLatched = false,
            isHandingOffToNavPush = false,
        )
        assertEquals(refinedAt030.artworkRect.width, refinedAt030.containerRect.width, 0.5f)
        assertEquals(refinedAt030.artworkRect.height, refinedAt030.containerRect.height, 0.5f)
        assertTrue(
            "Closing at p=0.30 should already be smoothly fading in the bottom editorial blur",
            refinedAt030.sourceOverlayAlpha in 0.15f..0.35f,
        )

        val baseAt000 = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.CLOSING,
            sourceArtworkRect = portraitSource,
            fullViewportRect = fullRect,
            targetHeroArtworkRect = heroRect,
            sourceCornerDp = 16f,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = 3f,
            closingOriginRect = originRect,
            closingOriginCornerPx = 96f,
        )
        val refinedAt000 = refineZoomFrameForHost(
            baseFrame = baseAt000,
            phase = JellyZoomPhase.CLOSING,
            rawProgress = 0f,
            offsetPx = Offset.Zero,
            sourceRect = portraitSource,
            heroRect = heroRect,
            fullRect = fullRect,
            closingOriginRect = originRect,
            closingOriginCornerPx = 96f,
            sourceCornerDp = 16f,
            targetHeroCornerDp = 12f,
            densityPxPerDp = 3f,
            settledHandoffLatched = false,
            isHandingOffToNavPush = false,
        )
        assertEquals(portraitSource.width, refinedAt000.artworkRect.width, 0.5f)
        assertEquals(portraitSource.height, refinedAt000.artworkRect.height, 0.5f)
        assertEquals(1f, refinedAt000.sourceOverlayAlpha, 1e-4f)
    }

    @Test
    fun `hero shadow and shared cover shadow are strictly mutually exclusive across OPENING handoff overlap window`() {
        val source = Rect(60f, 800f, 480f, 1220f)
        val full = Rect(0f, 0f, 1080f, 2400f)
        val hero = Rect(175f, 330f, 906f, 1061f)

        // Probe across late OPENING including the exact overlap window [0.993, 0.997) where both
        // isHeroArtworkVisible and isSharedArtworkVisible are simultaneously true, plus SETTLED.
        val probeProgresses = listOf(0.50f, 0.94f, 0.96f, 0.993f, 0.995f, 0.997f, 1.0f)
        var verifiedOverlapFrame = false
        for (p in probeProgresses) {
            val latched = p >= 0.997f
            val frame = JellyZoomTransitionMath.computeFrame(
                rawProgress = p,
                offsetPx = Offset.Zero,
                phase = if (latched) JellyZoomPhase.SETTLED else JellyZoomPhase.OPENING,
                sourceArtworkRect = source,
                fullViewportRect = full,
                targetHeroArtworkRect = hero,
                sourceCornerDp = 12f,
                screenCornerRadiusPx = 108f,
                densityPxPerDp = 3f,
                settledHandoffLatched = latched,
            )
            val sharedDrawsShadow = frame.isSharedArtworkVisible
            val hideHeroShadow = shouldHideAlbumHeroShadow(
                isSessionActive = true,
                isHandingOffToNavPush = false,
                isSharedArtworkVisible = frame.isSharedArtworkVisible,
            )
            val heroDrawsShadow = frame.isHeroArtworkVisible && !hideHeroShadow

            if (frame.isHeroArtworkVisible && frame.isSharedArtworkVisible) {
                verifiedOverlapFrame = true
                assertTrue("Hero shadow must be hidden during overlap window at p=$p", hideHeroShadow)
                assertTrue("Shared cover owns the sole 1x shadow during overlap at p=$p", sharedDrawsShadow)
                assertFalse("Hero shadow must NOT double-draw during overlap at p=$p", heroDrawsShadow)
            }
            assertTrue(
                "Exactly one shadow painter must be active at p=$p (shared=$sharedDrawsShadow, hero=$heroDrawsShadow)",
                sharedDrawsShadow xor heroDrawsShadow,
            )
        }
        assertTrue("Test must exercise at least one overlap frame where both artworks are visible", verifiedOverlapFrame)
    }

    @Test
    fun `computeHeroBottomBlurStripLayout aligns full cover 1_to_1 and preserves at least 2x blur seam margin`() {
        val densityPxPerDp = 3f
        val fullHeightPx = (320f * densityPxPerDp).toInt()
        val blurRadiusPx = HERO_EDITORIAL_BLUR_RADIUS_DP.value * densityPxPerDp
        val layout = computeHeroBottomBlurStripLayout(fullHeightPx = fullHeightPx)

        assertEquals(10f, HERO_EDITORIAL_BLUR_RADIUS_DP.value, 1e-4f)
        assertEquals(fullHeightPx, layout.stripTopPx + layout.stripHeightPx)
        assertEquals(0, layout.stripTopPx + layout.childOffsetYPx)
        assertTrue(
            "Mask onset margin (${layout.maskOnsetMarginPx}px) must be >= 2x blur radius (${2f * blurRadiusPx}px) to prevent clamp seam",
            layout.maskOnsetMarginPx >= 2f * blurRadiusPx,
        )
    }

    @Test
    fun `computeHeroSourceOverlayAlpha fades smoothly on open and close with zero reversal jump and exact 1 at rest`() {
        // Exact 1.0f at p = 0 and 0.0f by HERO_SOURCE_OVERLAY_FADE_END_PROGRESS (0.44f)
        assertEquals(
            1f,
            computeHeroSourceOverlayAlpha(
                phase = JellyZoomPhase.OPENING,
                progress = 0f,
                settledHandoffLatched = false,
                sharedArtworkAlpha = 1f,
                baseSourceOverlayAlpha = 1f,
            ),
            1e-4f,
        )
        assertEquals(
            1f,
            computeHeroSourceOverlayAlpha(
                phase = JellyZoomPhase.CLOSING,
                progress = 0f,
                settledHandoffLatched = false,
                sharedArtworkAlpha = 1f,
                baseSourceOverlayAlpha = 1f,
            ),
            1e-4f,
        )
        assertEquals(
            0f,
            computeHeroSourceOverlayAlpha(
                phase = JellyZoomPhase.OPENING,
                progress = HERO_SOURCE_OVERLAY_FADE_END_PROGRESS,
                settledHandoffLatched = false,
                sharedArtworkAlpha = 1f,
                baseSourceOverlayAlpha = 0f,
            ),
            1e-4f,
        )
        assertEquals(
            0f,
            computeHeroSourceOverlayAlpha(
                phase = JellyZoomPhase.CLOSING,
                progress = HERO_SOURCE_OVERLAY_FADE_END_PROGRESS,
                settledHandoffLatched = false,
                sharedArtworkAlpha = 1f,
                baseSourceOverlayAlpha = 0f,
            ),
            1e-4f,
        )

        // Monotonic decrease on OPENING (0 -> 0.44) and exact zero-jump symmetry on CLOSING <-> OPENING reversal
        val probes = listOf(0.0f, 0.08f, 0.16f, 0.22f, 0.32f, 0.40f, 0.44f, 0.60f)
        var prevOpen = Float.POSITIVE_INFINITY
        for (p in probes) {
            val openAlpha = computeHeroSourceOverlayAlpha(
                phase = JellyZoomPhase.OPENING,
                progress = p,
                settledHandoffLatched = false,
                sharedArtworkAlpha = 1f,
                baseSourceOverlayAlpha = 0f,
            )
            val closeAlpha = computeHeroSourceOverlayAlpha(
                phase = JellyZoomPhase.CLOSING,
                progress = p,
                settledHandoffLatched = false,
                sharedArtworkAlpha = 1f,
                baseSourceOverlayAlpha = 0f,
            )
            assertTrue("OPENING alpha must decrease monotonically at p=$p ($openAlpha <= $prevOpen)", openAlpha <= prevOpen)
            assertEquals("CLOSING <-> OPENING reversal must have 0 alpha jump at p=$p", closeAlpha, openAlpha, 1e-5f)
            prevOpen = openAlpha
        }

        // Strictly hidden during DRAGGING, CANCELING, and SETTLED
        for (hiddenPhase in listOf(JellyZoomPhase.DRAGGING, JellyZoomPhase.CANCELING, JellyZoomPhase.SETTLED)) {
            assertEquals(
                0f,
                computeHeroSourceOverlayAlpha(
                    phase = hiddenPhase,
                    progress = 0.20f,
                    settledHandoffLatched = hiddenPhase == JellyZoomPhase.SETTLED,
                    sharedArtworkAlpha = 1f,
                    baseSourceOverlayAlpha = 0.5f,
                ),
                1e-4f,
            )
        }
    }

    @Test
    fun `resolvePreferredMemoryCacheKey matches non-empty Coil extras and prefers tier priority then largest area`() {
        data class FakeCacheKey(
            val key: String,
            val extras: Map<String, String>,
            val area: Long,
        )

        val keys = listOf(
            FakeCacheKey("cover:s1:a1:400", mapOf("coil#size" to "400x400"), 400L * 400L),
            FakeCacheKey("cover:s1:a1:640", mapOf("coil#size" to "320x320"), 320L * 320L),
            FakeCacheKey("cover:s1:a1:640", mapOf("coil#size" to "640x640"), 640L * 640L),
        )

        // Prefers DETAIL_640 over GRID_400 even with non-empty extras, and picks largest pixel area
        val matchedDetail = resolvePreferredMemoryCacheKey(
            candidateKeys = listOf("cover:s1:a1:640", "cover:s1:a1:400", "cover:s1:a1:240"),
            availableKeys = keys,
            keyNameOf = { it.key },
            isExactEmptyExtras = { it.extras.isEmpty() },
            pixelAreaOf = { it.area },
        )
        assertEquals(640L * 640L, matchedDetail?.area)
        assertEquals("cover:s1:a1:640", matchedDetail?.key)

        // Falls back cleanly to GRID_400 when DETAIL_640 is absent
        val matchedGrid = resolvePreferredMemoryCacheKey(
            candidateKeys = listOf("cover:s1:a1:640", "cover:s1:a1:400"),
            availableKeys = listOf(keys.first()),
            keyNameOf = { it.key },
            isExactEmptyExtras = { it.extras.isEmpty() },
            pixelAreaOf = { it.area },
        )
        assertEquals("cover:s1:a1:400", matchedGrid?.key)

        // Returns null when no candidate key exists
        val missing = resolvePreferredMemoryCacheKey(
            candidateKeys = listOf("cover:s1:other:640"),
            availableKeys = keys,
            keyNameOf = { it.key },
            isExactEmptyExtras = { it.extras.isEmpty() },
            pixelAreaOf = { it.area },
        )
        assertEquals(null, missing)
    }

    @Test
    fun `computeZoomSourceTopChromeAlpha crossfades smoothly without colliding with AlbumDetail top chrome`() {
        // Exact 1.0f at p = 0 on both Open Frame 0 and Close Landing for 0-delta handoff
        assertEquals(
            1f,
            computeZoomSourceTopChromeAlpha(
                phase = JellyZoomPhase.OPENING,
                progress = 0f,
                settledHandoffLatched = false,
                isHandingOffToNavPush = false,
            ),
            1e-5f,
        )
        assertEquals(
            1f,
            computeZoomSourceTopChromeAlpha(
                phase = JellyZoomPhase.CLOSING,
                progress = 0f,
                settledHandoffLatched = false,
                isHandingOffToNavPush = false,
            ),
            1e-5f,
        )

        // Smooth monotonic fade (1 -> 0 across 0..0.44), 0 jump on reversal & drag->close/cancel
        val probes = listOf(0.0f, 0.08f, 0.16f, 0.22f, 0.34f, 0.44f, 0.55f, 0.72f, 0.85f, 1.0f)
        var prevOpen = Float.POSITIVE_INFINITY
        for (p in probes) {
            val openA = computeZoomSourceTopChromeAlpha(
                phase = JellyZoomPhase.OPENING,
                progress = p,
                settledHandoffLatched = false,
                isHandingOffToNavPush = false,
            )
            val closeA = computeZoomSourceTopChromeAlpha(
                phase = JellyZoomPhase.CLOSING,
                progress = p,
                settledHandoffLatched = false,
                isHandingOffToNavPush = false,
            )
            val dragA = computeZoomSourceTopChromeAlpha(
                phase = JellyZoomPhase.DRAGGING,
                progress = p,
                settledHandoffLatched = false,
                isHandingOffToNavPush = false,
            )
            val cancelA = computeZoomSourceTopChromeAlpha(
                phase = JellyZoomPhase.CANCELING,
                progress = p,
                settledHandoffLatched = false,
                isHandingOffToNavPush = false,
            )
            assertTrue("Source top chrome alpha must decrease monotonically at p=$p", openA <= prevOpen)
            assertEquals("CLOSING <-> OPENING reversal must have 0 jump at p=$p", closeA, openA, 1e-5f)
            assertEquals("DRAGGING -> CLOSING must have 0 jump at p=$p", dragA, closeA, 1e-5f)
            assertEquals("DRAGGING -> CANCELING must have 0 jump at p=$p", cancelA, dragA, 1e-5f)
            if (p >= SOURCE_TOP_CHROME_FADE_END_PROGRESS) {
                assertEquals("Source top chrome must be 0f for p >= 0.44 (p=$p)", 0f, openA, 1e-5f)
            }

            // Strictly disjoint from AlbumDetailScreen's own top chrome across every phase & progress
            for (phase in listOf(JellyZoomPhase.OPENING, JellyZoomPhase.CLOSING, JellyZoomPhase.DRAGGING, JellyZoomPhase.CANCELING)) {
                val srcAlpha = computeZoomSourceTopChromeAlpha(
                    phase = phase,
                    progress = p,
                    settledHandoffLatched = false,
                    isHandingOffToNavPush = false,
                )
                val dstAlpha = computeAlbumTopChromeAlpha(
                    phase = phase,
                    progress = p,
                    settledHandoffLatched = false,
                    isHandingOffToNavPush = false,
                )
                assertTrue(
                    "Source ($srcAlpha) and AlbumDetail ($dstAlpha) top chrome must never overlap at phase=$phase p=$p",
                    srcAlpha <= 0.001f || dstAlpha <= 0.001f,
                )
            }
            prevOpen = openA
        }

        // Strictly 0f when SETTLED or handing off to Artist parallax push
        assertEquals(
            0f,
            computeZoomSourceTopChromeAlpha(
                phase = JellyZoomPhase.SETTLED,
                progress = 1f,
                settledHandoffLatched = true,
                isHandingOffToNavPush = false,
            ),
            1e-5f,
        )
        assertEquals(
            0f,
            computeZoomSourceTopChromeAlpha(
                phase = JellyZoomPhase.CLOSING,
                progress = 0f,
                settledHandoffLatched = false,
                isHandingOffToNavPush = true,
                isOffscreenDissolving = true,
                dissolveAlpha = 0f,
            ),
            1e-5f,
        )

        // Offscreen dissolve smoothly recovers source top chrome to 1f as dissolveAlpha falls 1 -> 0
        val d100 = computeZoomSourceTopChromeAlpha(
            phase = JellyZoomPhase.CLOSING,
            progress = 0.65f,
            settledHandoffLatched = false,
            isHandingOffToNavPush = false,
            isOffscreenDissolving = true,
            dissolveAlpha = 1f,
        )
        val d50 = computeZoomSourceTopChromeAlpha(
            phase = JellyZoomPhase.CLOSING,
            progress = 0.65f,
            settledHandoffLatched = false,
            isHandingOffToNavPush = false,
            isOffscreenDissolving = true,
            dissolveAlpha = 0.5f,
        )
        val d0 = computeZoomSourceTopChromeAlpha(
            phase = JellyZoomPhase.CLOSING,
            progress = 0.65f,
            settledHandoffLatched = false,
            isHandingOffToNavPush = false,
            isOffscreenDissolving = true,
            dissolveAlpha = 0f,
        )
        assertEquals(0f, d100, 1e-5f)
        assertEquals(0.5f, d50, 1e-5f)
        assertEquals(1f, d0, 1e-5f)
    }

    @Test
    fun `shouldProxySourceTopChrome scopes strictly to active source screen and clears on handoff or dismiss`() {
        val clock = ManualFrameClock()
        val (controller, scope) = createController(clock)
        try {
            val libraryKey = AlbumZoomTopChromeKey()
            val otherScreenKey = AlbumZoomTopChromeKey()
            val album = testAlbum("alb-chrome")
            val anchor = AlbumZoomAnchor(
                sourceKey = "library_all_alb-chrome",
                boundsInRoot = Rect(665f, 0f, 1210f, 466f),
                topChromeKey = libraryKey,
            )

            // Idle: never proxies
            assertFalse(controller.shouldProxySourceTopChrome(libraryKey))

            // Host not mounted: never proxies (defensive guard)
            controller.open(album, anchor)
            assertFalse(controller.shouldProxySourceTopChrome(libraryKey))

            // Host mounted: proxies ONLY matching screen key, Frame 0 alpha = 1.0f
            controller.isHostComposed = true
            assertTrue(controller.shouldProxySourceTopChrome(libraryKey))
            assertFalse(controller.shouldProxySourceTopChrome(otherScreenKey))
            assertEquals(1f, controller.currentSourceTopChromeAlpha(), 1e-4f)

            // Settles cleanly -> alpha = 0f while settled
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)
            assertEquals(0f, controller.currentSourceTopChromeAlpha(), 1e-4f)

            // Parallax push handoff (Album -> Artist): stops proxying immediately
            controller.beginNavPushHandoff(targetEntryId = 42L)
            assertFalse(controller.shouldProxySourceTopChrome(libraryKey))
            assertEquals(0f, controller.currentSourceTopChromeAlpha(), 1e-4f)
            controller.completeNavPushHandoff(targetEntryId = 42L)
            assertFalse(controller.shouldProxySourceTopChrome(libraryKey))

            // Re-open, settle, dismiss -> proxy stays active through landing and clears cleanly
            controller.open(album, anchor)
            assertTrue(controller.shouldProxySourceTopChrome(libraryKey))
            controller.dismissImmediately()
            assertFalse(controller.shouldProxySourceTopChrome(libraryKey))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `shouldReRecordProxiedTopChrome freezes pristine snapshot unless cold resized scrolled or actively transitioning`() {
        val barSize = IntSize(1440, 270)
        // Settled/idle without Layer 0 scroll -> stays frozen when not transitioning
        assertFalse(
            shouldReRecordProxiedTopChrome(
                hasRecorded = true,
                recordedSize = barSize,
                currentSize = barSize,
                hasScrolledSource = false,
                isTransitioning = false,
            ),
        )
        // Active zoom transition while proxied chrome is visible -> must re-record live blur
        assertTrue(
            shouldReRecordProxiedTopChrome(
                hasRecorded = true,
                recordedSize = barSize,
                currentSize = barSize,
                hasScrolledSource = false,
                isTransitioning = true,
            ),
        )
        // Cold (never recorded yet) -> must record
        assertTrue(
            shouldReRecordProxiedTopChrome(
                hasRecorded = false,
                recordedSize = IntSize.Zero,
                currentSize = barSize,
                hasScrolledSource = false,
            ),
        )
        // Viewport resized -> must re-record
        assertTrue(
            shouldReRecordProxiedTopChrome(
                hasRecorded = true,
                recordedSize = barSize,
                currentSize = IntSize(1080, 240),
                hasScrolledSource = false,
            ),
        )
        // User scrolled Layer 0 underneath during CLOSING -> must re-record live glass
        assertTrue(
            shouldReRecordProxiedTopChrome(
                hasRecorded = true,
                recordedSize = barSize,
                currentSize = barSize,
                hasScrolledSource = true,
            ),
        )
        // Zero size guard -> never records empty layer even while transitioning or scrolled
        assertFalse(
            shouldReRecordProxiedTopChrome(
                hasRecorded = false,
                recordedSize = IntSize.Zero,
                currentSize = IntSize(0, 270),
                hasScrolledSource = true,
                isTransitioning = true,
            ),
        )

        // Scroll drift threshold (> 2px)
        val initial = Rect(665f, 100f, 1210f, 566f)
        assertFalse(hasSourceAnchorScrolled(initial, Rect(665f, 101.5f, 1210f, 567.5f)))
        assertTrue(hasSourceAnchorScrolled(initial, Rect(665f, 103.5f, 1210f, 569.5f)))
        assertTrue(hasSourceAnchorScrolled(initial, Rect(661f, 100f, 1206f, 566f)))
        assertFalse(hasSourceAnchorScrolled(initial, null))
    }

    @Test
    fun `shouldFreezeSourceTopChromeBackdrop freezes while un-scrolled and thaws on scroll handoff or dismiss`() {
        val clock = ManualFrameClock()
        val (controller, scope) = createController(clock)
        try {
            val libraryKey = AlbumZoomTopChromeKey()
            val otherKey = AlbumZoomTopChromeKey()
            val album = testAlbum("alb-freeze")
            val initialRect = Rect(665f, 0f, 1210f, 466f)
            val anchor = AlbumZoomAnchor(
                sourceKey = "library_all_alb-freeze",
                boundsInRoot = initialRect,
                topChromeKey = libraryKey,
            )
            controller.isHostComposed = true

            // Idle -> not frozen
            assertFalse(controller.shouldFreezeSourceTopChromeBackdrop(libraryKey))

            // Open Frame 0 & Settled & un-scrolled Closing -> frozen ONLY for matching screen key
            controller.open(album, anchor)
            assertTrue(controller.shouldFreezeSourceTopChromeBackdrop(libraryKey))
            assertFalse(controller.shouldFreezeSourceTopChromeBackdrop(otherKey))

            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)
            assertTrue(controller.shouldFreezeSourceTopChromeBackdrop(libraryKey))

            controller.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, controller.phase)
            assertTrue(controller.shouldFreezeSourceTopChromeBackdrop(libraryKey))

            // User scrolls Layer 0 > 2px during CLOSING -> thaws immediately so glass updates live
            controller.updateLiveSourceBounds(
                sourceKey = anchor.sourceKey,
                boundsInRoot = Rect(665f, 48f, 1210f, 514f),
            )
            assertFalse(controller.shouldFreezeSourceTopChromeBackdrop(libraryKey))

            // Dismiss immediately -> thawed
            controller.dismissImmediately()
            assertFalse(controller.shouldFreezeSourceTopChromeBackdrop(libraryKey))

            // Re-open -> frozen again, then navPushHandoff -> thawed
            controller.open(album, anchor)
            assertTrue(controller.shouldFreezeSourceTopChromeBackdrop(libraryKey))
            controller.beginNavPushHandoff(targetEntryId = 99L)
            assertFalse(controller.shouldFreezeSourceTopChromeBackdrop(libraryKey))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `shouldPatchSourceTopChromeBackdrop patches blanked slot during active top chrome fade and stays off when settled or dismissed`() {
        val clock = ManualFrameClock()
        val (controller, scope) = createController(clock)
        try {
            val libraryKey = AlbumZoomTopChromeKey()
            val otherKey = AlbumZoomTopChromeKey()
            val album = testAlbum("alb-patch")
            val anchor = AlbumZoomAnchor(
                sourceKey = "library_all_alb-patch",
                boundsInRoot = Rect(665f, 0f, 1210f, 466f),
                topChromeKey = libraryKey,
            )
            controller.isHostComposed = true

            // Idle -> off
            assertFalse(controller.shouldPatchSourceTopChromeBackdrop(libraryKey))

            // Open Frame 0 (p = 0, alpha = 1.0, hiddenSourceKey != null) -> patches matching screen only
            controller.open(album, anchor)
            assertTrue(controller.shouldPatchSourceTopChromeBackdrop(libraryKey))
            assertFalse(controller.shouldPatchSourceTopChromeBackdrop(otherKey))

            // Settled (alpha = 0f) -> off (0 GPU cost while settled)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)
            assertFalse(controller.shouldPatchSourceTopChromeBackdrop(libraryKey))

            // Closing: off while p >= 0.44, automatically ON once p < 0.44 even if user scrolled Layer 0
            controller.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, controller.phase)
            assertFalse(controller.shouldPatchSourceTopChromeBackdrop(libraryKey))
            var patchedDuringCloseFadeIn = false
            repeat(60) {
                clock.advanceFrame()
                if (controller.isActive && controller.progress < SOURCE_TOP_CHROME_FADE_END_PROGRESS - 0.02f) {
                    if (controller.shouldPatchSourceTopChromeBackdrop(libraryKey)) {
                        patchedDuringCloseFadeIn = true
                    }
                }
            }
            assertTrue("Backdrop patch must be active during Close fade-in (p < 0.44)", patchedDuringCloseFadeIn)

            // Finish close -> clearState turns patch off
            clock.advanceFrames(120)
            assertFalse(controller.isActive)
            assertFalse(controller.shouldPatchSourceTopChromeBackdrop(libraryKey))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `resolveBackdropPatchPlacement tracks live flying frame during CLOSING instead of pre-loading static top blur slot`() {
        val clock = ManualFrameClock()
        val (controller, scope) = createController(clock)
        try {
            val libraryKey = AlbumZoomTopChromeKey()
            val album = testAlbum("alb-top-blur-live")
            val halfBehindBlurRect = Rect(40f, 60f, 520f, 540f)
            val anchor = AlbumZoomAnchor(
                sourceKey = "library_all_alb-top-blur-live",
                boundsInRoot = halfBehindBlurRect,
                visibleBoundsInRoot = halfBehindBlurRect,
                topChromeKey = libraryKey,
            )
            val fullViewportSize = Size(1080f, 2400f)
            val topBlurBandSize = Size(1080f, 180f)
            val heroRect = Rect(175f, 460f, 906f, 1191f)
            controller.isHostComposed = true
            controller.hostViewportSize = fullViewportSize
            controller.densityPxPerDp = 3f
            controller.defaultHeroBoundsInHost = heroRect

            // Open Frame 0: frame.artworkRect starts on source slot behind top blur
            controller.open(album, anchor)
            controller.setHeroArtworkComposed(true)
            controller.heroArtworkBoundsInRoot = heroRect
            val openFrame0 = controller.resolveCurrentFrame()!!
            val openPatch0 = resolveBackdropPatchPlacement(
                frame = openFrame0,
                hostOriginInRoot = Offset.Zero,
                backdropOriginInRoot = Offset.Zero,
                backdropSize = topBlurBandSize,
                dissolveAlpha = controller.dissolveAlpha,
            )
            assertNotNull(openPatch0)
            assertEquals(halfBehindBlurRect.top, openPatch0!!.artworkBoundsInBackdrop.top, 0.5f)

            // Settle -> patch turns off
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)
            assertFalse(controller.shouldPatchSourceTopChromeBackdrop(libraryKey))

            // Close: once p < 0.44, while flying cover is still below topBlurBandSize, top blur must NOT pre-load cover!
            controller.dismissWithSpring()
            var sawMidAirNoPreloadInTopBlur = false
            var sawLiveEntryIntoTopBlur = false
            repeat(120) {
                clock.advanceFrame()
                if (!controller.isActive) return@repeat
                if (controller.shouldPatchSourceTopChromeBackdrop(libraryKey)) {
                    val frame = controller.resolveCurrentFrame()!!
                    val fullPatch = resolveBackdropPatchPlacement(
                        frame = frame,
                        hostOriginInRoot = Offset.Zero,
                        backdropOriginInRoot = Offset.Zero,
                        backdropSize = fullViewportSize,
                        dissolveAlpha = controller.dissolveAlpha,
                    )
                    assertNotNull(fullPatch)
                    assertEquals(frame.artworkRect.top, fullPatch!!.artworkBoundsInBackdrop.top, 0.1f)
                    assertEquals(frame.artworkRect.left, fullPatch.artworkBoundsInBackdrop.left, 0.1f)

                    val topBandPatch = resolveBackdropPatchPlacement(
                        frame = frame,
                        hostOriginInRoot = Offset.Zero,
                        backdropOriginInRoot = Offset.Zero,
                        backdropSize = topBlurBandSize,
                        dissolveAlpha = controller.dissolveAlpha,
                    )
                    if (frame.artworkRect.top >= topBlurBandSize.height) {
                        assertNull(
                            "Cover still below top blur band must NOT pre-load inside top blur",
                            topBandPatch,
                        )
                        assertTrue(frame.artworkRect.top > halfBehindBlurRect.top + 80f)
                        sawMidAirNoPreloadInTopBlur = true
                    } else if (frame.artworkRect.top > halfBehindBlurRect.top + 20f) {
                        assertNotNull(
                            "Live ascending cover entering top blur band must patch at flying rect",
                            topBandPatch,
                        )
                        assertEquals(frame.artworkRect.top, topBandPatch!!.artworkBoundsInBackdrop.top, 0.1f)
                        sawLiveEntryIntoTopBlur = true
                    }
                }
            }
            assertTrue("Expected frames with p < 0.44 while cover was still below top blur", sawMidAirNoPreloadInTopBlur)
            assertTrue("Expected frames tracking live cover entry into top blur", sawLiveEntryIntoTopBlur)
            clock.advanceFrames(60)
            assertFalse(controller.isActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `resolveBackdropPatchPlacement tracks fling-return offsetPx tail after progress settles near zero and applies viewportClip`() {
        val clock = ManualFrameClock()
        val (controller, scope) = createController(clock)
        try {
            val libraryKey = AlbumZoomTopChromeKey()
            val album = testAlbum("alb-fling-top-blur")
            val halfBehindBlurRect = Rect(40f, -40f, 520f, 440f)
            val clippedLeftVisible = Rect(64f, -40f, 520f, 440f)
            val anchor = AlbumZoomAnchor(
                sourceKey = "home_shelf_alb-fling-top-blur",
                boundsInRoot = halfBehindBlurRect,
                visibleBoundsInRoot = clippedLeftVisible,
                topChromeKey = libraryKey,
            )
            val fullViewportSize = Size(1080f, 2400f)
            val topBlurBandSize = Size(1080f, 260f)
            val heroRect = Rect(175f, 330f, 906f, 1061f)
            controller.isHostComposed = true
            controller.hostViewportSize = fullViewportSize
            controller.densityPxPerDp = 3f
            controller.defaultHeroBoundsInHost = heroRect

            controller.open(album, anchor)
            controller.setHeroArtworkComposed(true)
            controller.heroArtworkBoundsInRoot = heroRect
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, controller.phase)

            assertTrue(controller.beginCoverDrag())
            controller.updateCoverDrag(Offset(80f, 360f), 1080f, 2400f)
            controller.endCoverDrag(Offset(80f, 360f), Offset(600f, 2200f), 3f)
            assertEquals(JellyZoomPhase.CLOSING, controller.phase)

            var sawFlingOffsetTailWithLowProgress = false
            var sawClippedReentry = false
            repeat(180) {
                clock.advanceFrame()
                if (!controller.isActive) return@repeat
                val offDist = hypot(controller.offsetPx.x, controller.offsetPx.y)
                if (controller.progress < 0.08f && offDist > 40f) {
                    sawFlingOffsetTailWithLowProgress = true
                    assertTrue(controller.isTransitioning)
                    assertTrue(controller.shouldPatchSourceTopChromeBackdrop(libraryKey))
                    assertTrue(
                        shouldReRecordProxiedTopChrome(
                            hasRecorded = true,
                            recordedSize = IntSize(1080, 260),
                            currentSize = IntSize(1080, 260),
                            hasScrolledSource = false,
                            isTransitioning = controller.isTransitioning,
                        ),
                    )
                    val frame = checkNotNull(controller.resolveCurrentFrame())
                    val centerDisplacement = hypot(
                        frame.artworkRect.center.x - halfBehindBlurRect.center.x,
                        frame.artworkRect.center.y - halfBehindBlurRect.center.y,
                    )
                    assertTrue(
                        "Fling-return cover must stay displaced instead of snapping to resting slot (disp=$centerDisplacement, p=${controller.progress}, off=${controller.offsetPx})",
                        centerDisplacement > 25f,
                    )
                    val fullPatch = resolveBackdropPatchPlacement(
                        frame = frame,
                        hostOriginInRoot = Offset.Zero,
                        backdropOriginInRoot = Offset.Zero,
                        backdropSize = fullViewportSize,
                        dissolveAlpha = controller.dissolveAlpha,
                    )
                    val patch = checkNotNull(fullPatch)
                    assertEquals(frame.artworkRect.top, patch.artworkBoundsInBackdrop.top, 0.1f)
                    assertEquals(frame.artworkRect.left, patch.artworkBoundsInBackdrop.left, 0.1f)
                    val expectedClip = frame.viewportClipRect
                    val actualClip = patch.viewportClipInBackdrop
                    if (expectedClip != null && actualClip != null) {
                        assertEquals(expectedClip.left, actualClip.left, 0.1f)
                        sawClippedReentry = true
                    }
                    if (frame.artworkRect.top >= topBlurBandSize.height) {
                        val topPatch = resolveBackdropPatchPlacement(
                            frame = frame,
                            hostOriginInRoot = Offset.Zero,
                            backdropOriginInRoot = Offset.Zero,
                            backdropSize = topBlurBandSize,
                            dissolveAlpha = controller.dissolveAlpha,
                        )
                        assertNull(topPatch)
                    }
                }
            }
            assertTrue("Expected slow FlingReturnOffsetProfile tail while progress < 0.08", sawFlingOffsetTailWithLowProgress)
            assertTrue("Expected viewportClipRect propagation during low-progress reentry", sawClippedReentry)
            clock.advanceFrames(120)
            assertFalse(controller.isActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `isAlbumListSettledAtTop requires exact top item, zero offset, and no active Mochi rebound`() {
        assertTrue(isAlbumListSettledAtTop(0, 0, 0f))
        assertTrue(isAlbumListSettledAtTop(0, 0, 0.4f))
        assertTrue(isAlbumListSettledAtTop(0, 0, -0.4f))

        // Scrolled down (index > 0 or offset > 0) -> must NOT count as settled at top
        assertFalse(isAlbumListSettledAtTop(0, 1, 0f))
        assertFalse(isAlbumListSettledAtTop(1, 0, 0f))
        assertFalse(isAlbumListSettledAtTop(3, 120, 0f))

        // Mid-Mochi overscroll bounce at top -> must NOT count as settled at top
        assertFalse(isAlbumListSettledAtTop(0, 0, 1.0f))
        assertFalse(isAlbumListSettledAtTop(0, 0, 48f))
        assertFalse(isAlbumListSettledAtTop(0, 0, -24f))
        assertFalse(isAlbumListSettledAtTop(0, 0, Float.NaN))
    }

    @Test
    fun `evaluateAlbumPagePullDismissLock preserves Mochi bounce, scrolling, horizontal swipe, and menus while locking vertical downward pull at top`() {
        val slop = 18f

        // 1. Pre-slop movement on both axes -> UNDECIDED (zero tap/long-press interference)
        assertEquals(
            AlbumPagePullDismissDecision.UNDECIDED,
            evaluateAlbumPagePullDismissLock(
                isAtTopAtDown = true,
                isCurrentlyAtTop = true,
                isBlocked = false,
                totalDxPx = 6f,
                totalDyPx = 18f,
                touchSlopPx = slop,
            ),
        )

        // 2. Vertical downward pull past touchSlop at top -> LOCK_DISMISS
        assertEquals(
            AlbumPagePullDismissDecision.LOCK_DISMISS,
            evaluateAlbumPagePullDismissLock(
                isAtTopAtDown = true,
                isCurrentlyAtTop = true,
                isBlocked = false,
                totalDxPx = 0f,
                totalDyPx = 19f,
                touchSlopPx = slop,
            ),
        )
        // Slight horizontal drift within vertical dominance ratio (dy > |dx| * 1.2f) -> LOCK_DISMISS
        assertEquals(
            AlbumPagePullDismissDecision.LOCK_DISMISS,
            evaluateAlbumPagePullDismissLock(
                isAtTopAtDown = true,
                isCurrentlyAtTop = true,
                isBlocked = false,
                totalDxPx = -15f,
                totalDyPx = 20f,
                touchSlopPx = slop,
            ),
        )

        // 3. Touch started while scrolled down (isAtTopAtDown = false) reaching top mid-gesture -> YIELD (preserves Mochi bounce!)
        assertEquals(
            AlbumPagePullDismissDecision.YIELD,
            evaluateAlbumPagePullDismissLock(
                isAtTopAtDown = false,
                isCurrentlyAtTop = true,
                isBlocked = false,
                totalDxPx = 0f,
                totalDyPx = 80f,
                touchSlopPx = slop,
            ),
        )

        // 4. List no longer at top when crossing slop -> YIELD
        assertEquals(
            AlbumPagePullDismissDecision.YIELD,
            evaluateAlbumPagePullDismissLock(
                isAtTopAtDown = true,
                isCurrentlyAtTop = false,
                isBlocked = false,
                totalDxPx = 0f,
                totalDyPx = 40f,
                touchSlopPx = slop,
            ),
        )

        // 5. Upward scroll from top (dy < -slop) -> immediate YIELD (0 delay for tracklist scrolling)
        assertEquals(
            AlbumPagePullDismissDecision.YIELD,
            evaluateAlbumPagePullDismissLock(
                isAtTopAtDown = true,
                isCurrentlyAtTop = true,
                isBlocked = false,
                totalDxPx = 2f,
                totalDyPx = -19f,
                touchSlopPx = slop,
            ),
        )

        // 6. Horizontal swipe on TrackSwipeActionRow while at top -> YIELD
        assertEquals(
            AlbumPagePullDismissDecision.YIELD,
            evaluateAlbumPagePullDismissLock(
                isAtTopAtDown = true,
                isCurrentlyAtTop = true,
                isBlocked = false,
                totalDxPx = 22f,
                totalDyPx = 4f,
                touchSlopPx = slop,
            ),
        )
        assertEquals(
            AlbumPagePullDismissDecision.YIELD,
            evaluateAlbumPagePullDismissLock(
                isAtTopAtDown = true,
                isCurrentlyAtTop = true,
                isBlocked = false,
                totalDxPx = -24f,
                totalDyPx = 12f,
                touchSlopPx = slop,
            ),
        )

        // 7. Shallow 45-degree diagonal (dy <= |dx| * 1.2f) -> YIELD
        assertEquals(
            AlbumPagePullDismissDecision.YIELD,
            evaluateAlbumPagePullDismissLock(
                isAtTopAtDown = true,
                isCurrentlyAtTop = true,
                isBlocked = false,
                totalDxPx = 20f,
                totalDyPx = 20f,
                touchSlopPx = slop,
            ),
        )

        // 8. Blocked by hold-opened Liquid Menu / track long-press context menu / artwork viewer -> YIELD
        assertEquals(
            AlbumPagePullDismissDecision.YIELD,
            evaluateAlbumPagePullDismissLock(
                isAtTopAtDown = true,
                isCurrentlyAtTop = true,
                isBlocked = true,
                totalDxPx = 0f,
                totalDyPx = 60f,
                touchSlopPx = slop,
            ),
        )
    }

    @Test
    fun `canBeginCoverDrag enforces mutual exclusion while already DRAGGING and allows catching CANCELING rebound`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val album = testAlbum("alb-pull-mutex")
            val anchor = testAnchor("card_pull_mutex", top = 700f)
            zoom.open(album, anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            // First modifier acquires DRAGGING -> second concurrent beginCoverDrag must be rejected
            assertTrue(zoom.beginCoverDrag())
            assertEquals(JellyZoomPhase.DRAGGING, zoom.phase)
            assertFalse("Second concurrent drag must not hijack active DRAGGING", zoom.canBeginCoverDrag())
            assertFalse(zoom.beginCoverDrag())

            // Releasing softly enters CANCELING -> catching the returning card mid-rebound succeeds
            zoom.updateCoverDrag(Offset(0f, 36f), 1080f, 2400f)
            zoom.endCoverDrag(Offset(0f, 36f), Offset.Zero, 3f)
            assertEquals(JellyZoomPhase.CANCELING, zoom.phase)
            assertTrue("Catching a CANCELING card mid-return should remain allowed", zoom.canBeginCoverDrag())
            assertTrue(zoom.beginCoverDrag())
            assertEquals(JellyZoomPhase.DRAGGING, zoom.phase)

            // Releasing with downward fling commits CLOSING cleanly
            zoom.updateCoverDrag(Offset(0f, 320f), 1080f, 2400f)
            zoom.endCoverDrag(Offset(0f, 320f), Offset(0f, 1900f), 3f)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse(zoom.canBeginCoverDrag())
            clock.advanceFrames(150)
            assertFalse(zoom.isActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `tapping another album mid-CLOSING retires prior album in parallel and keeps both sources hidden`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val albumA = testAlbum("alb-A")
            val anchorA = testAnchor("grid_alb_A", top = 800f)
            val albumB = testAlbum("alb-B")
            val anchorB = testAnchor("grid_alb_B", top = 1300f)

            zoom.open(albumA, anchorA)
            clock.advanceFrames(120)
            zoom.dismissWithSpring()
            clock.advanceFrames(6)

            zoom.open(albumB, anchorB)
            assertEquals(1, zoom.retiringFlights.size)
            assertEquals("grid_alb_A", zoom.retiringFlights.first().anchor.sourceKey)
            assertTrue(zoom.isSourceHidden("grid_alb_A"))
            assertTrue(zoom.isSourceHidden("grid_alb_B"))
            assertTrue(zoom.maxRetiringUnderlayFactor > 0.25f)

            clock.advanceFrames(120)
            assertTrue(zoom.retiringFlights.isEmpty())
            assertFalse(zoom.isSourceHidden("grid_alb_A"))
            assertTrue(zoom.isSourceHidden("grid_alb_B"))
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `rapid A-B-A ping-pong picks up retiring A smoothly from mid-air progress`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val albumA = testAlbum("alb-A")
            val anchorA = testAnchor("grid_alb_A", top = 800f)
            val albumB = testAlbum("alb-B")
            val anchorB = testAnchor("grid_alb_B", top = 1300f)

            zoom.open(albumA, anchorA)
            clock.advanceFrames(120)
            zoom.dismissWithSpring()
            clock.advanceFrames(6)

            zoom.open(albumB, anchorB)
            clock.advanceFrames(2)
            zoom.dismissWithSpring()
            clock.advanceFrames(2)

            zoom.open(albumA, anchorA)
            assertEquals("alb-A", zoom.activeAlbum?.id)
            assertTrue("Expected mid-air A progress > 0.05f, got ${zoom.progress}", zoom.progress > 0.05f)
            assertTrue(zoom.retiringFlights.none { it.anchor.sourceKey == "grid_alb_A" })

            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertEquals(1f, zoom.progress, 1e-4f)
            assertTrue(zoom.retiringFlights.isEmpty())
            assertEquals("alb-A", zoom.activeAlbum?.id)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `rapid multi-album interruptions cap retiring flights at 3`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val albumIds = listOf("A", "B", "C", "D", "E")
            for ((index, id) in albumIds.withIndex()) {
                val album = testAlbum("alb-$id")
                val anchor = testAnchor("grid_alb_$id", top = 600f + index * 320f)
                zoom.open(album, anchor)
                clock.advanceFrames(if (index == 0) 120 else 6)
                zoom.dismissWithSpring()
                clock.advanceFrames(6)
            }

            assertTrue(
                "Retiring flights must be capped at 3, was ${zoom.retiringFlights.size}",
                zoom.retiringFlights.size <= 3,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `dismissImmediately clears both active and retiring flights`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val albumA = testAlbum("alb-A")
            val anchorA = testAnchor("grid_alb_A", top = 800f)
            val albumB = testAlbum("alb-B")
            val anchorB = testAnchor("grid_alb_B", top = 1300f)

            zoom.open(albumA, anchorA)
            clock.advanceFrames(120)
            zoom.dismissWithSpring()
            clock.advanceFrames(6)
            zoom.open(albumB, anchorB)
            assertTrue(zoom.retiringFlights.isNotEmpty())

            zoom.dismissImmediately()
            assertTrue(zoom.retiringFlights.isEmpty())
            assertFalse(zoom.isActive)
            assertFalse(zoom.isSourceHidden("grid_alb_A"))
            assertFalse(zoom.isSourceHidden("grid_alb_B"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `shouldProxySourceTopChrome gates host composition, matching key, preview opening, and nav push handoff`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val libraryKey = AlbumZoomTopChromeKey()
            val otherKey = AlbumZoomTopChromeKey()
            val anchor = testAnchor("grid_alb_A", top = 800f).copy(topChromeKey = libraryKey)

            zoom.isHostComposed = false
            zoom.open(testAlbum("alb-A"), anchor)
            assertFalse("Uncomposed host must not proxy top chrome", zoom.shouldProxySourceTopChrome(libraryKey))

            zoom.isHostComposed = true
            assertTrue("Active composed host must proxy matching topChromeKey", zoom.shouldProxySourceTopChrome(libraryKey))
            assertFalse("Mismatched topChromeKey must never proxy", zoom.shouldProxySourceTopChrome(otherKey))

            zoom.beginNavPushHandoff(targetEntryId = 99L)
            assertFalse("Nav push handoff must disable Layer D proxy", zoom.shouldProxySourceTopChrome(libraryKey))

            val previewAnchor = anchor.copy(openingBoundsInRoot = Rect(120f, 300f, 480f, 660f))
            zoom.open(testAlbum("alb-B"), previewAnchor)
            assertFalse("Opening from floating preview must not proxy Layer D", zoom.shouldProxySourceTopChrome(libraryKey))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `shouldFreezeBrowseBackdropDuringCloseTail freezes quiet close tail and unfreezes immediately on scroll or dock overlap`() {
        val viewportH = 3120f
        val dockExclusionH = 660f // 176dp at 3.75x density -> dock top at 2460px
        val aboveDockBottom = 1400f
        val behindDockBottom = 2650f

        // 1. Not closing -> never freeze even at 0 progress
        assertFalse(
            shouldFreezeBrowseBackdropDuringCloseTail(
                isClosing = false,
                closeProgress = 0.0f,
                isUserScrolling = false,
                targetBottomInHostPx = aboveDockBottom,
                viewportHeightPx = viewportH,
                dockExclusionHeightPx = dockExclusionH,
            ),
        )

        // 2. Active user scroll -> immediately unfreezes even in final sub-pixel tail
        assertFalse(
            shouldFreezeBrowseBackdropDuringCloseTail(
                isClosing = true,
                closeProgress = 0.01f,
                isUserScrolling = true,
                targetBottomInHostPx = aboveDockBottom,
                viewportHeightPx = viewportH,
                dockExclusionHeightPx = dockExclusionH,
            ),
        )

        // 3. Early closing (> 0.22f) -> never freeze even when target is well above dock
        assertFalse(
            shouldFreezeBrowseBackdropDuringCloseTail(
                isClosing = true,
                closeProgress = 0.23f,
                isUserScrolling = false,
                targetBottomInHostPx = aboveDockBottom,
                viewportHeightPx = viewportH,
                dockExclusionHeightPx = dockExclusionH,
            ),
        )

        // 4. Mid close tail (0.06f < p <= 0.22f) -> freezes iff target sits strictly above dock
        assertTrue(
            shouldFreezeBrowseBackdropDuringCloseTail(
                isClosing = true,
                closeProgress = 0.22f,
                isUserScrolling = false,
                targetBottomInHostPx = aboveDockBottom,
                viewportHeightPx = viewportH,
                dockExclusionHeightPx = dockExclusionH,
            ),
        )
        assertFalse(
            shouldFreezeBrowseBackdropDuringCloseTail(
                isClosing = true,
                closeProgress = 0.15f,
                isUserScrolling = false,
                targetBottomInHostPx = behindDockBottom,
                viewportHeightPx = viewportH,
                dockExclusionHeightPx = dockExclusionH,
            ),
        )
        assertFalse(
            shouldFreezeBrowseBackdropDuringCloseTail(
                isClosing = true,
                closeProgress = 0.15f,
                isUserScrolling = false,
                targetBottomInHostPx = Float.NaN,
                viewportHeightPx = viewportH,
                dockExclusionHeightPx = dockExclusionH,
            ),
        )
        assertFalse(
            shouldFreezeBrowseBackdropDuringCloseTail(
                isClosing = true,
                closeProgress = 0.15f,
                isUserScrolling = false,
                targetBottomInHostPx = aboveDockBottom,
                viewportHeightPx = 0f,
                dockExclusionHeightPx = dockExclusionH,
            ),
        )

        // 5. Final sub-pixel landing window (<= 0.06f) -> freezes even when card overlaps dock
        assertTrue(
            shouldFreezeBrowseBackdropDuringCloseTail(
                isClosing = true,
                closeProgress = 0.06f,
                isUserScrolling = false,
                targetBottomInHostPx = behindDockBottom,
                viewportHeightPx = viewportH,
                dockExclusionHeightPx = dockExclusionH,
            ),
        )
        assertTrue(
            shouldFreezeBrowseBackdropDuringCloseTail(
                isClosing = true,
                closeProgress = 0.02f,
                isUserScrolling = false,
                targetBottomInHostPx = Float.NaN,
                viewportHeightPx = viewportH,
                dockExclusionHeightPx = dockExclusionH,
            ),
        )

        // 6. Non-finite progress -> never freeze
        assertFalse(
            shouldFreezeBrowseBackdropDuringCloseTail(
                isClosing = true,
                closeProgress = Float.NaN,
                isUserScrolling = false,
                targetBottomInHostPx = aboveDockBottom,
                viewportHeightPx = viewportH,
                dockExclusionHeightPx = dockExclusionH,
            ),
        )
        assertFalse(
            shouldFreezeBrowseBackdropDuringCloseTail(
                isClosing = true,
                closeProgress = Float.NEGATIVE_INFINITY,
                isUserScrolling = false,
                targetBottomInHostPx = aboveDockBottom,
                viewportHeightPx = viewportH,
                dockExclusionHeightPx = dockExclusionH,
            ),
        )
    }

    @Test
    fun `drag-dismiss finger lift preserves C0 continuity for effectiveVisualProgress, detail alpha, chrome alpha, shadow, underlay, and retiring flights`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        zoom.densityPxPerDp = 3f
        try {
            val albumA = testAlbum("alb-A")
            val anchorA = testAnchor("grid_alb_A", top = 800f)
            val albumB = testAlbum("alb-B")
            val anchorB = testAnchor("grid_alb_B", top = 1300f)

            // 1. Moderate drag (~0.845 scale) where detail UI & top chrome are still visible
            zoom.open(albumA, anchorA)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            assertTrue(zoom.beginCoverDrag())
            assertEquals(JellyZoomPhase.DRAGGING, zoom.phase)
            val dragFrame0 = zoom.resolveCurrentFrame()
            assertNotNull(dragFrame0)
            assertEquals(
                "Drag-lock Frame 0 at p=1f, offset=0 must start with 0px outer corner to avoid bezel wedges",
                0f,
                dragFrame0!!.containerCornerRadiusPx,
                1e-4f,
            )

            zoom.updateCoverDrag(Offset(0f, 450f), 1080f, 2400f)
            val dragFrame = zoom.resolveCurrentFrame()!!
            val dragEffectiveP = zoom.effectiveVisualProgress
            assertTrue("Expected moderate drag scale in (0.76, 0.90), got $dragEffectiveP", dragEffectiveP in 0.76f..0.90f)
            assertTrue("Detail content must still be visibly fading before lift", dragFrame.detailContentAlpha > 0.5f)
            assertTrue("Top chrome must still be visibly fading before lift", dragFrame.topChromeAlpha > 0.2f)

            val dragShadow = computeAlbumHeroShadowStrength(dragEffectiveP)
            val dragUnderlayBlur = computeAlbumZoomUnderlayBlurDp(
                isActive = true,
                phase = zoom.phase,
                isHandingOffToNavPush = false,
                progress = dragEffectiveP,
                dissolveAlpha = zoom.dissolveAlpha,
                reduceMotion = false,
            )
            val dragUnderlayScale = computeAlbumZoomUnderlayScale(
                isActive = true,
                phase = zoom.phase,
                isHandingOffToNavPush = false,
                progress = dragEffectiveP,
                dissolveAlpha = zoom.dissolveAlpha,
                reduceMotion = false,
            )

            zoom.endCoverDrag(
                totalDragDeltaPx = Offset(0f, 480f),
                velocityPxPerSec = Offset(0f, 1600f),
                densityPxPerDp = 3f,
            )
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertTrue("Moderate drag-dismiss must keep detail layer mounted for smooth fade", zoom.isClosingDetailFadeActive)
            assertEquals(
                "Finger lift must NOT teleport effectiveVisualProgress back up to 1.0f",
                dragEffectiveP,
                zoom.effectiveVisualProgress,
                1e-4f,
            )
            val closeFrame0 = zoom.resolveCurrentFrame()!!
            assertEquals("Zero detailContentAlpha jump on finger lift", dragFrame.detailContentAlpha, closeFrame0.detailContentAlpha, 1e-4f)
            assertEquals("Zero topChromeAlpha jump on finger lift", dragFrame.topChromeAlpha, closeFrame0.topChromeAlpha, 1e-4f)
            assertEquals("Zero containerCornerRadiusPx jump on finger lift", dragFrame.containerCornerRadiusPx, closeFrame0.containerCornerRadiusPx, 0.5f)
            assertEquals("Zero hero shadow puff on finger lift", dragShadow, computeAlbumHeroShadowStrength(zoom.effectiveVisualProgress), 1e-4f)
            assertEquals(
                "Zero Layer-0 underlay blur reverse-jolt on finger lift",
                dragUnderlayBlur,
                computeAlbumZoomUnderlayBlurDp(
                    isActive = true,
                    phase = zoom.phase,
                    isHandingOffToNavPush = false,
                    progress = zoom.effectiveVisualProgress,
                    dissolveAlpha = zoom.dissolveAlpha,
                    reduceMotion = false,
                ),
                1e-4f,
            )
            assertEquals(
                "Zero Layer-0 underlay scale reverse-jolt on finger lift",
                dragUnderlayScale,
                computeAlbumZoomUnderlayScale(
                    isActive = true,
                    phase = zoom.phase,
                    isHandingOffToNavPush = false,
                    progress = zoom.effectiveVisualProgress,
                    dissolveAlpha = zoom.dissolveAlpha,
                    reduceMotion = false,
                ),
                1e-4f,
            )

            // Verify monotonic decay during CLOSING and clean detail unmount once effectiveVisualProgress <= 0.58f
            var prevEffP = zoom.effectiveVisualProgress
            var prevDetailAlpha = closeFrame0.detailContentAlpha
            var unmountedDetail = false
            repeat(40) {
                clock.advanceFrame()
                if (!zoom.isActive) return@repeat
                val curEffP = zoom.effectiveVisualProgress
                val curFrame = zoom.resolveCurrentFrame()!!
                assertTrue("effectiveVisualProgress must not jump upward ($curEffP <= $prevEffP)", curEffP <= prevEffP + 1e-4f)
                assertTrue("detailContentAlpha must fade monotonically (${curFrame.detailContentAlpha} <= $prevDetailAlpha)", curFrame.detailContentAlpha <= prevDetailAlpha + 1e-4f)
                if (curEffP <= 0.58f) {
                    assertFalse("Detail fade must unmount once effectiveVisualProgress <= 0.58f", zoom.isClosingDetailFadeActive)
                    unmountedDetail = true
                }
                prevEffP = curEffP
                prevDetailAlpha = curFrame.detailContentAlpha
            }
            assertTrue("Expected drag-dismiss detail layer to unmount cleanly mid-flight", unmountedDetail)
            clock.advanceFrames(120)
            assertFalse(zoom.isActive)

            // 2. Deep drag past detailContentAlpha == 0f (releaseP < 0.58f) + retiring flight demotion
            zoom.open(albumA, anchorA)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)

            assertTrue(zoom.beginCoverDrag())
            zoom.updateCoverDrag(Offset(0f, 5000f), 1080f, 2400f)
            val deepDragEffectiveP = zoom.effectiveVisualProgress
            assertTrue("Expected deep drag scale < 0.58f, got $deepDragEffectiveP", deepDragEffectiveP < 0.58f)
            assertEquals(0f, zoom.resolveCurrentFrame()!!.detailContentAlpha, 1e-5f)

            zoom.endCoverDrag(
                totalDragDeltaPx = Offset(0f, 5000f),
                velocityPxPerSec = Offset(0f, 1800f),
                densityPxPerDp = 3f,
            )
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse(
                "Deep drag already at detailContentAlpha=0 must unmount detail immediately on Frame 0",
                zoom.isClosingDetailFadeActive,
            )
            assertEquals(deepDragEffectiveP, zoom.effectiveVisualProgress, 1e-4f)
            assertEquals(0f, zoom.resolveCurrentFrame()!!.detailContentAlpha, 1e-5f)

            // Demoting a drag-dismiss closing flight into a retiring flight keeps retiring effective progress bounded
            clock.advanceFrames(2)
            val preDemoteEffectiveP = zoom.effectiveVisualProgress
            zoom.open(albumB, anchorB)
            assertTrue(
                "Retiring drag-dismiss flight must preserve effectiveVisualProgress (${zoom.maxRetiringEffectiveVisualProgress} <= $preDemoteEffectiveP)",
                zoom.maxRetiringEffectiveVisualProgress <= preDemoteEffectiveP + 1e-4f,
            )
            assertEquals(zoom.maxRetiringEffectiveVisualProgress, zoom.maxRetiringUnderlayFactor, 1e-5f)
            clock.advanceFrames(140)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `computeDragStartCornerRadiusPx ramps smoothly from 0px at rest and hands off without jump on short flicks`() {
        val densityPx = 3f
        val baseCornerPx = 108f

        // 1. At full-screen rest (p=1, offset=0), DRAGGING & CANCELING stay strictly at 0px
        assertEquals(
            0f,
            computeDragStartCornerRadiusPx(JellyZoomPhase.DRAGGING, 1f, Offset.Zero, baseCornerPx, densityPx),
            1e-5f,
        )
        assertEquals(
            0f,
            computeDragStartCornerRadiusPx(JellyZoomPhase.CANCELING, 1f, Offset.Zero, baseCornerPx, densityPx),
            1e-5f,
        )
        // Non-drag phases pass through baseCornerPx untouched
        assertEquals(
            baseCornerPx,
            computeDragStartCornerRadiusPx(JellyZoomPhase.OPENING, 1f, Offset.Zero, baseCornerPx, densityPx),
            1e-5f,
        )
        assertEquals(
            baseCornerPx,
            computeDragStartCornerRadiusPx(JellyZoomPhase.CLOSING, 1f, Offset.Zero, baseCornerPx, densityPx),
            1e-5f,
        )

        // 2. Monotonic smooth ramp from 0px -> baseCornerPx as card detaches from screen edges
        var prev = 0f
        for (step in 1..20) {
            val dy = step * 5f
            val p = 1f - step * 0.002f
            val cur = computeDragStartCornerRadiusPx(JellyZoomPhase.DRAGGING, p, Offset(0f, dy), baseCornerPx, densityPx)
            assertTrue("Corner ramp must be monotonic ($cur >= $prev at step=$step)", cur >= prev - 1e-5f)
            prev = cur
        }
        assertEquals(baseCornerPx, prev, 1e-4f)

        // 3. Short fast flick where ramped corner < artwork corner (36px) still hands off C0-continuously into CLOSING
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        zoom.densityPxPerDp = densityPx
        try {
            zoom.open(testAlbum("alb-flick"), testAnchor("grid_alb_flick", top = 800f))
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)

            assertTrue(zoom.beginCoverDrag())
            zoom.updateCoverDrag(Offset(0f, 30f), 1080f, 2400f)
            val dragCornerPx = zoom.resolveCurrentFrame()!!.containerCornerRadiusPx
            assertTrue("Short flick corner ($dragCornerPx) should be partially ramped in (0, 36)", dragCornerPx in 1f..36f)

            zoom.endCoverDrag(
                totalDragDeltaPx = Offset(0f, 45f),
                velocityPxPerSec = Offset(0f, 2400f),
                densityPxPerDp = densityPx,
            )
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            val closeFrame0 = zoom.resolveCurrentFrame()!!
            assertEquals(
                "Short flick must hand off corner radius into CLOSING with 0px pop",
                dragCornerPx,
                closeFrame0.containerCornerRadiusPx,
                0.5f,
            )
            clock.advanceFrames(140)
            assertFalse(zoom.isActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `dynamic artwork album suppresses Layer C static card during DRAGGING and cleans dynamic state on close settle`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        zoom.densityPxPerDp = 3f
        try {
            zoom.open(testAlbum("alb-dyn"), testAnchor("grid_alb_dyn", top = 800f))
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            // Simulate active dynamic artwork playing on Album Detail
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicBackdropColor = Color(0xFF1F2430)
            zoom.activeDynamicEdgeMargins = VideoEdgeMargins(trimTopFraction = 0.04f, trimBottomFraction = 0f)

            // Starting drag (1px movement) suppresses Layer C static cover completely while keeping tall card opaque
            assertTrue(zoom.beginCoverDrag())
            assertEquals(JellyZoomPhase.DRAGGING, zoom.phase)
            zoom.updateCoverDrag(Offset(0f, 12f), 1080f, 2400f)
            assertEquals(0f, zoom.dynamicSharedCoverAlpha(), 1e-4f)
            assertEquals(1f, zoom.dynamicTallCardAlpha(), 1e-4f)

            // Canceling drag also keeps static cover suppressed until landing
            zoom.endCoverDrag(Offset(0f, 12f), Offset.Zero, 3f)
            assertEquals(JellyZoomPhase.CANCELING, zoom.phase)
            assertEquals(0f, zoom.dynamicSharedCoverAlpha(), 1e-4f)
            assertEquals(1f, zoom.dynamicTallCardAlpha(), 1e-4f)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            // Drag-dismiss CLOSING holds opaque 1:1 C2 base while dissolving tall dynamic frame across raw progress [0.86, 0.38], then clears all dynamic state
            assertTrue(zoom.beginCoverDrag())
            zoom.updateCoverDrag(Offset(0f, 320f), 1080f, 2400f)
            zoom.endCoverDrag(
                totalDragDeltaPx = Offset(0f, 320f),
                velocityPxPerSec = Offset(0f, 1800f),
                densityPxPerDp = 3f,
            )
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertEquals(1f, zoom.progress, 1e-4f)
            assertEquals(1f, zoom.dynamicSharedCoverAlpha(), 1e-4f)
            assertEquals(1f, zoom.dynamicTallCardAlpha(), 1e-4f)

            var sawFastCloseDissolve = false
            var sawPureStaticLanding = false
            repeat(100) {
                clock.advanceFrame()
                if (!zoom.isActive) return@repeat
                val rawP = zoom.progress
                val sqA = zoom.dynamicSharedCoverAlpha()
                val tallA = zoom.dynamicTallCardAlpha()
                val combined = tallA + sqA * (1f - tallA)
                assertEquals("Opaque C2 base guarantees alphaTotal == 1.0f during CLOSING at rawP=$rawP", 1f, combined, 1e-4f)
                assertEquals("C2 must stay 1.0f opaque during CLOSING at rawP=$rawP", 1f, sqA, 1e-4f)
                if (rawP in 0.39f..0.85f && tallA in 0.01f..0.99f) {
                    sawFastCloseDissolve = true
                }
                if (rawP <= 0.38f) {
                    assertEquals("Pure 1:1 static landing below 0.38 at rawP=$rawP", 0f, tallA, 1e-4f)
                    sawPureStaticLanding = true
                }
            }
            assertTrue("Expected smooth tall-card dissolve window across (0.38, 0.86)", sawFastCloseDissolve)
            assertTrue("Expected pure 1:1 static landing below 0.38", sawPureStaticLanding)

            clock.advanceFrames(140)
            assertFalse(zoom.isActive)
            assertEquals(0f, zoom.activeDynamicArtworkProgress, 1e-4f)
            assertNull(zoom.activeDynamicBackdropColor)
            assertNull(zoom.activeDynamicFrameBitmap)
            assertFalse(zoom.activeDynamicEdgeMargins.hasTrim)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `cached dynamic OPENING morphs 1-to-1 tile into tall card while uncached OPENING stays purely static and Back Exit reverses cleanly`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        zoom.densityPxPerDp = 3f
        try {
            val anchor = testAnchor("grid_alb_cached", top = 820f, left = 60f, size = 420f)

            // 1. Uncached OPENING (activeDynamicArtworkProgress == 0f): strictly static square tile
            zoom.open(testAlbum("alb-cold"), anchor)
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            repeat(30) {
                clock.advanceFrame()
                assertEquals(1f, zoom.dynamicSharedCoverAlpha(), 1e-5f)
                assertEquals(0f, zoom.dynamicTallCardAlpha(), 1e-5f)
                val frame = zoom.resolveCurrentFrame()!!
                assertEquals(
                    frame.artworkRect,
                    resolveAlbumZoomDynamicMorphCoverRect(frame, zoom.effectiveVisualProgress, 0f, zoom.phase, 2400f),
                )
            }
            zoom.dismissImmediately()

            // 2. Cached OPENING (Frame-0 dynamicBlend == 1f): flush 3-edge morph over [0.06, 0.58] & C0 enter over [0.08, 0.54]
            zoom.open(testAlbum("alb-warm"), anchor)
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicFrameBitmap = fakeDynamicFrameBitmap()
            zoom.activeDynamicBackdropColor = Color(0xFF1A222E)
            zoom.activeDynamicEdgeMargins = VideoEdgeMargins(trimTopFraction = 0.038f, trimBottomFraction = 0f)
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            assertEquals(1f, zoom.dynamicSharedCoverAlpha(), 1e-4f)
            assertEquals(0f, zoom.dynamicTallCardAlpha(), 1e-4f)

            var sawOpenFadeIn = false
            var sawFullTallCardInOpening = false
            repeat(60) {
                clock.advanceFrame()
                if (zoom.phase != JellyZoomPhase.OPENING) return@repeat
                val p = zoom.effectiveVisualProgress
                val sqA = zoom.dynamicSharedCoverAlpha()
                val tallA = zoom.dynamicTallCardAlpha()
                val combined = tallA + sqA * (1f - tallA)
                assertEquals("Opaque C2 base guarantees alphaTotal == 1.0f during cached OPENING at p=$p", 1f, combined, 1e-4f)
                assertEquals("C2 stays 1.0f opaque under C0 during cached OPENING at p=$p", 1f, sqA, 1e-4f)
                val frame = zoom.resolveCurrentFrame()!!
                val morphRect = resolveAlbumZoomDynamicMorphCoverRect(frame, p, 1f, zoom.phase, 2400f, sourceBoundsInRoot = anchor.boundsInRoot)
                val morphCorner = resolveAlbumZoomDynamicMorphCornerPx(frame, p, 3f, 1f, zoom.phase)
                assertEquals("Dynamic OPENING stage flush with containerRect.left", frame.containerRect.left, morphRect.left, 1e-3f)
                assertEquals("Dynamic OPENING stage flush with containerRect.top", frame.containerRect.top, morphRect.top, 1e-3f)
                assertEquals("Dynamic OPENING stage spans full containerRect width", frame.containerRect.width, morphRect.width, 1e-3f)
                assertEquals("Dynamic OPENING corner tracks containerCorner continuously", frame.containerCornerRadiusPx, morphCorner, 1e-3f)
                if (p <= DYNAMIC_OPEN_FRAME_IN_START_OPEN_PROGRESS) {
                    assertEquals(0f, tallA, 1e-4f)
                }
                if (p in 0.09f..0.53f && tallA in 0.01f..0.99f) {
                    sawOpenFadeIn = true
                }
                if (p >= DYNAMIC_OPEN_FRAME_IN_END_OPEN_PROGRESS) {
                    assertEquals(1f, tallA, 1e-4f)
                    sawFullTallCardInOpening = true
                }
            }
            assertTrue("Expected cached OPENING tall-frame fade-in window across (0.08, 0.54)", sawOpenFadeIn)
            assertTrue("Expected cached OPENING to reach full tall card before settle", sawFullTallCardInOpening)

            clock.advanceFrames(100)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            // 3. Back Exit (dismissWithSpring) hands off across [0.86, 0.38] and stays flush with full-bleed containerRect
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            zoom.dismissWithSpring()
            assertTrue("Frame 0 enters pendingDynamicCloseDismiss stagger before flipping CLOSING", zoom.pendingDynamicCloseDismiss)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            clock.advanceFrame()
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse(zoom.pendingDynamicCloseDismiss)
            assertEquals(1f, zoom.dynamicSharedCoverAlpha(), 1e-4f)
            assertEquals(1f, zoom.dynamicTallCardAlpha(), 1e-4f)

            var sawBackCloseDissolve = false
            var sawBackClosePureStatic = false
            repeat(110) {
                clock.advanceFrame()
                if (!zoom.isActive) return@repeat
                val p = zoom.progress
                val sqA = zoom.dynamicSharedCoverAlpha()
                val tallA = zoom.dynamicTallCardAlpha()
                val combined = tallA + sqA * (1f - tallA)
                assertEquals("Opaque C2 base guarantees alphaTotal == 1.0f on Back Exit at p=$p", 1f, combined, 1e-4f)
                if (p in 0.39f..0.85f && tallA in 0.01f..0.99f) {
                    sawBackCloseDissolve = true
                }
                if (p <= 0.38f) {
                    assertEquals(0f, tallA, 1e-4f)
                    val frame = zoom.resolveCurrentFrame()!!
                    val morph = resolveAlbumZoomDynamicMorphCoverRect(frame, p, 1f, zoom.phase, 2400f, sourceBoundsInRoot = anchor.boundsInRoot)
                    assertEquals("Dynamic Back Exit morph stays flush with containerRect.left", frame.containerRect.left, morph.left, 1e-3f)
                    assertEquals("Dynamic Back Exit morph stays flush with containerRect.top", frame.containerRect.top, morph.top, 1e-3f)
                    assertEquals("Dynamic Back Exit morph stays flush with containerRect.right", frame.containerRect.right, morph.right, 1e-3f)
                    sawBackClosePureStatic = true
                }
            }
            assertTrue("Expected Back Exit tall-card dissolve window across (0.38, 0.86)", sawBackCloseDissolve)
            assertTrue("Expected Back Exit pure 1:1 C2 below 0.38", sawBackClosePureStatic)
            clock.advanceFrames(120)
            assertFalse(zoom.isActive)
            assertEquals(0f, zoom.activeDynamicArtworkProgress, 1e-4f)
            assertFalse(zoom.activeDynamicEdgeMargins.hasTrim)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `computeColdBloomClipMetrics skips clip on cached or settled frames and expands flush tall card on cold bloom`() {
        val cached = computeColdBloomClipMetrics(isCachedHit = true, handoffProgress = 0.5f, stageHeightPx = 1440f, viewportHeightPx = 2400f, densityPxPerDp = 3f)
        assertFalse(cached.shouldClip)

        val coldStart = computeColdBloomClipMetrics(isCachedHit = false, handoffProgress = 0f, stageHeightPx = 1440f, viewportHeightPx = 2400f, densityPxPerDp = 3f)
        assertFalse(coldStart.shouldClip)

        val coldDone = computeColdBloomClipMetrics(isCachedHit = false, handoffProgress = 1f, stageHeightPx = 1440f, viewportHeightPx = 2400f, densityPxPerDp = 3f)
        assertFalse(coldDone.shouldClip)

        val early = computeColdBloomClipMetrics(isCachedHit = false, handoffProgress = 0.25f, stageHeightPx = 1440f, viewportHeightPx = 2400f, densityPxPerDp = 3f)
        val late = computeColdBloomClipMetrics(isCachedHit = false, handoffProgress = 0.75f, stageHeightPx = 1440f, viewportHeightPx = 2400f, densityPxPerDp = 3f)
        assertTrue(early.shouldClip && late.shouldClip)
        assertTrue("Cold bloom must cover full video stage from start", early.bottomPx >= 1440f)
        assertTrue("Cold bloom bottom must grow monotonically", late.bottomPx > early.bottomPx && late.bottomPx < 2400f)
        assertTrue("Bottom corner radius must tighten toward 0px", early.bottomCornerRadiusPx > late.bottomCornerRadiusPx && late.bottomCornerRadiusPx > 0f)
    }

    @Test
    fun `UI-02 dynamic CLOSING handoff keeps C2 opaque (alphaTotal == 1), fades C0 across 0_86 to 0_38, clears melt (0_46 to 0_20), preserves static C1 cadence, and aligns closing viewportClipRect top`() {
        // C0 frozen dynamic frame fades smoothly across 0.86 -> 0.38 (pure 1:1 C2 below 0.38)
        assertEquals(1f, computeAlbumZoomDynamicTallCardAlpha(0.86f, 1f, false, false, true), 1e-4f)
        assertEquals(0.5f, computeAlbumZoomDynamicTallCardAlpha(0.62f, 1f, false, false, true), 1e-4f)
        assertEquals(0f, computeAlbumZoomDynamicTallCardAlpha(0.38f, 1f, false, false, true), 1e-4f)
        assertEquals(0f, computeAlbumZoomDynamicTallCardAlpha(0.10f, 1f, false, false, true), 1e-4f)

        // C0 melt tail clears across 0.46 -> 0.20
        assertEquals(1f, computeAlbumZoomDynamicMeltOverlayAlpha(0.46f, 1f, false, false, true), 1e-4f)
        assertEquals(0.5f, computeAlbumZoomDynamicMeltOverlayAlpha(0.33f, 1f, false, false, true), 1e-4f)
        assertEquals(0f, computeAlbumZoomDynamicMeltOverlayAlpha(0.20f, 1f, false, false, true), 1e-4f)

        // Bottom C2 1:1 static cover stays 1.0f opaque throughout CLOSING -> zero see-through cutout anywhere
        for (i in 0..100) {
            val p = i / 100f
            val alphas = evaluateAlbumZoomDynamicHandoff(p, 1f, false, false, true)
            assertEquals("C2 must stay 1.0f opaque at p=$p", 1f, alphas.sharedCoverAlpha, 1e-5f)
            assertEquals("Combined SrcOver opacity must stay 1.0f at p=$p", 1f, alphas.combinedCoverOpacity, 1e-5f)
            if (p <= 0.20f) assertEquals("Melt overlay must be 0 at p=$p", 0f, alphas.meltOverlayAlpha, 1e-4f)
            if (p <= 0.38f) assertEquals("Dynamic frame must be 0 at p=$p", 0f, alphas.dynamicFrameAlpha, 1e-4f)
        }

        // C1 directly reuses static album detailContentAlpha cadence (no early 0.96 -> 0.78 truncation)
        assertEquals(0.8f, computeAlbumZoomDynamicClosingDetailAlpha(0.70f, 0f, 0.8f), 1e-4f)
        assertEquals(0.5f, computeAlbumZoomDynamicClosingDetailAlpha(0.78f, 1f, 0.5f), 1e-4f)
        assertEquals(1f, computeAlbumZoomDynamicClosingDetailAlpha(0.96f, 1f, 1f), 1e-4f)
        assertEquals(0.8f, computeAlbumZoomDynamicClosingDetailAlpha(0.87f, 1f, 0.8f), 1e-4f)

        // Closing viewportClipRect strictly locks top to target grid viewport top for p <= 0.40
        val fullRect = Rect(0f, 0f, 1080f, 2400f)
        val sourceBounds = Rect(60f, 200f, 480f, 620f)
        val sourceVisible = Rect(60f, 280f, 480f, 620f) // clipped at top by "最近播放" header at y=280
        val interpolatedBaseClip = Rect(0f, 120f, 1080f, 2400f)
        val lockedClip = resolveAlbumZoomClosingViewportClipRect(
            baseViewportClipRect = interpolatedBaseClip,
            sourceBoundsInHost = sourceBounds,
            sourceVisibleBoundsInHost = sourceVisible,
            fullViewportRect = fullRect,
            effectiveVisualProgress = 0.25f,
        )
        assertNotNull(lockedClip)
        assertEquals(280f, lockedClip!!.top, 1e-3f)

        // Even when baseViewportClipRect is null at p=0.39, top clip stays locked at y=280
        val lockedFromNull = resolveAlbumZoomClosingViewportClipRect(
            baseViewportClipRect = null,
            sourceBoundsInHost = sourceBounds,
            sourceVisibleBoundsInHost = sourceVisible,
            fullViewportRect = fullRect,
            effectiveVisualProgress = 0.39f,
        )
        assertNotNull(lockedFromNull)
        assertEquals(280f, lockedFromNull!!.top, 1e-3f)

        // Above 0.60 (full-screen start of close), no abrupt top clip is forced
        val highProgressClip = resolveAlbumZoomClosingViewportClipRect(
            baseViewportClipRect = null,
            sourceBoundsInHost = sourceBounds,
            sourceVisibleBoundsInHost = sourceVisible,
            fullViewportRect = fullRect,
            effectiveVisualProgress = 0.80f,
        )
        assertNull(highProgressClip)
    }

    private fun fakeDynamicFrameBitmap(): ImageBitmap = object : ImageBitmap {
        override val width: Int = 16
        override val height: Int = 24
        override val config = ImageBitmapConfig.Argb8888
        override val colorSpace = ColorSpaces.Srgb
        override val hasAlpha: Boolean = true
        override fun readPixels(
            buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int,
        ) = Unit
        override fun prepareToDraw() = Unit
    }

    @Test
    fun `BUG-01 static back-close and drag-release keep C1 strictly behind C2 with zero cover alpha dip`() {
        assertTrue(resolveAlbumZoomClosingDetailZIndex(hasDynamicClosingCard = false) < 1f)
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        zoom.densityPxPerDp = 3f
        try {
            val album = testAlbum("alb-static")
            val anchor = testAnchor("grid_static", top = 1200f, left = 60f, size = 420f)
            zoom.open(album, anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)

            // 1. Static back-close: sharedArtworkAlpha and dynamicSharedCoverAlpha stay 1.0f on every frame
            zoom.dismissWithSpring()
            repeat(60) {
                if (!zoom.isActive) return@repeat
                val f = zoom.resolveCurrentFrame()!!
                assertTrue(f.isSharedArtworkVisible)
                assertEquals("Static back-close C2 alpha must stay 1.0f", 1f, f.sharedArtworkAlpha * zoom.dynamicSharedCoverAlpha(), 1e-5f)
                clock.advanceFrame()
            }
            clock.advanceFrames(100)
            assertFalse(zoom.isActive)

            // 2. Static drag-release: zero cover alpha dip on release frame and throughout flight
            zoom.open(album, anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            assertTrue(zoom.beginCoverDrag())
            zoom.updateCoverDrag(Offset(40f, 360f), 1080f, 2400f)
            zoom.endCoverDrag(Offset(40f, 360f), Offset(0f, 1800f), 3f)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertNotNull(zoom.closingOriginRect)
            repeat(60) {
                if (!zoom.isActive) return@repeat
                val f = zoom.resolveCurrentFrame()!!
                assertTrue(f.isSharedArtworkVisible)
                assertEquals("Static drag-release C2 alpha must stay 1.0f", 1f, f.sharedArtworkAlpha * zoom.dynamicSharedCoverAlpha(), 1e-5f)
                clock.advanceFrame()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `BUG-A dynamic back-close via AlbumZoomController uses monotonic full-bleed shell with zero left-card right jump and clean backing tail`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        zoom.densityPxPerDp = 2.625f
        try {
            val anchor = testAnchor("grid_dyn_back", top = 1560f, left = 54f, size = 450f)
            zoom.open(testAlbum("alb-dyn-back"), anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)

            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicFrameBitmap = fakeDynamicFrameBitmap()
            zoom.dismissWithSpring()

            var checkedSolidMidFlightBacking = false
            var checkedZeroChinTail = false
            var prevLeft = -Float.MAX_VALUE
            repeat(130) {
                clock.advanceFrame()
                if (!zoom.isActive) return@repeat
                val p = zoom.progress
                val frame = zoom.resolveCurrentFrame()!!
                val morph = resolveAlbumZoomDynamicMorphCoverRect(
                    frame = frame, openProgress = p, dynamicBlend = 1f, phase = zoom.phase,
                    fullViewportHeightPx = 2400f, sourceBoundsInRoot = anchor.boundsInRoot,
                )
                assertEquals("Dynamic close morph left flush with containerRect", frame.containerRect.left, morph.left, 1e-3f)
                assertTrue("Left-column card never overshoots right of src.left (${frame.containerRect.left} <= ${anchor.boundsInRoot.left})", frame.containerRect.left <= anchor.boundsInRoot.left + 0.05f)
                assertTrue("Left edge progresses monotonically toward src.left", frame.containerRect.left >= prevLeft - 0.05f)
                prevLeft = frame.containerRect.left

                val backingAlpha = computeAlbumZoomDynamicBackingAlpha(p, 1f, false, false, true)
                if (p in 0.30f..0.70f) {
                    assertEquals("Shell stays solid down to p=0.28 (p=$p)", 1f, backingAlpha, 1e-5f)
                    checkedSolidMidFlightBacking = true
                }
                if (p <= 0.08f) {
                    assertEquals("Zero dark chin on landing tail p=$p <= 0.08", 0f, backingAlpha, 1e-5f)
                    assertEquals("cardBackgroundAlpha cleared for p=$p <= 0.08", 0f, frame.cardBackgroundAlpha, 1e-5f)
                    checkedZeroChinTail = true
                }
            }
            assertTrue("Expected solid mid-flight backing through p=0.28", checkedSolidMidFlightBacking)
            assertTrue("Expected zero-chin backing clear for p <= 0.08", checkedZeroChinTail)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `BUG-A and BUG-03 deep dynamic drag-dismiss preserves exact 1_0f alpha and 0px full-bleed container continuity on finger lift`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        zoom.densityPxPerDp = 3f
        try {
            val anchor = testAnchor("grid_dyn_drag", top = 1200f, left = 60f, size = 420f)
            zoom.open(testAlbum("alb-lover"), anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)

            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicFrameBitmap = fakeDynamicFrameBitmap()
            assertTrue(zoom.beginCoverDrag())
            // Deep pull so releaseScale (< 0.58) is well below old 0.76 / 0.92 thresholds
            zoom.updateCoverDrag(Offset(0f, 5000f), 1080f, 2400f)
            val dragFrame = zoom.resolveCurrentFrame()!!
            val dragScale = zoom.effectiveVisualProgress
            assertTrue("Expected deep drag scale <= 0.65f, got $dragScale", dragScale <= 0.65f)
            val dragHandoff = evaluateAlbumZoomDynamicHandoff(dragScale, 1f, false, true, false)
            assertEquals(1f, dragHandoff.dynamicFrameAlpha, 1e-5f)
            assertEquals(1f, dragHandoff.meltOverlayAlpha, 1e-5f)

            // Finger release -> CLOSING starts at raw progress = 1.0f with 0px container jump (no static 67.7% hero tighten!)
            zoom.endCoverDrag(Offset(0f, 5000f), Offset(0f, 1600f), 3f)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertEquals(1f, zoom.progress, 1e-4f)
            assertEquals(dragScale, zoom.effectiveVisualProgress, 1e-4f)
            val releaseFrame = zoom.resolveCurrentFrame()!!
            assertEquals("Zero container left jump on dynamic drag release", dragFrame.containerRect.left, releaseFrame.containerRect.left, 0.5f)
            assertEquals("Zero container top jump on dynamic drag release", dragFrame.containerRect.top, releaseFrame.containerRect.top, 0.5f)
            assertEquals("Zero container width jump on dynamic drag release", dragFrame.containerRect.width, releaseFrame.containerRect.width, 0.5f)
            assertEquals("Zero container height jump on dynamic drag release", dragFrame.containerRect.height, releaseFrame.containerRect.height, 0.5f)

            val releaseHandoff = evaluateAlbumZoomDynamicHandoff(zoom.progress, 1f, false, false, true, isDragDismissClosing = true)
            assertEquals("Zero dynamicFrameAlpha jump on deep drag release", 1f, releaseHandoff.dynamicFrameAlpha, 1e-5f)
            assertEquals("Zero meltOverlayAlpha saturation flash on deep drag release", 1f, releaseHandoff.meltOverlayAlpha, 1e-5f)
            assertEquals("C2 opaque base active on release", 1f, releaseHandoff.sharedCoverAlpha, 1e-5f)
            assertEquals(1f, zoom.dynamicTallCardAlpha(), 1e-5f)
            assertEquals(0.75f, zoom.dynamicClosingDetailAlpha(0.75f), 1e-5f)
            assertEquals("Zero blur at release frame", 0f, computeDynamicCrossfadeBlurDp(releaseHandoff.dynamicFrameAlpha), 1e-5f)

            var sawBlurPeak = false
            var sawSharpPureStatic = false
            repeat(120) {
                clock.advanceFrame()
                if (!zoom.isActive) return@repeat
                val rawP = zoom.progress
                val handoff = evaluateAlbumZoomDynamicHandoff(rawP, 1f, false, false, true, isDragDismissClosing = true)
                val blurDp = computeDynamicCrossfadeBlurDp(handoff.dynamicFrameAlpha)
                assertEquals(1f, handoff.combinedCoverOpacity, 1e-5f)
                if (rawP in 0.45f..0.80f && blurDp > 1.5f) sawBlurPeak = true
                if (rawP <= 0.38f) {
                    assertEquals(0f, handoff.dynamicFrameAlpha, 1e-5f)
                    assertEquals(0f, blurDp, 1e-5f)
                    sawSharpPureStatic = true
                }
                if (rawP <= 0.08f) {
                    assertEquals(0f, handoff.meltOverlayAlpha, 1e-5f)
                    assertEquals(
                        "Dynamic drag-close backing alpha must be 0f for p=$rawP <= 0.08",
                        0f,
                        computeAlbumZoomDynamicBackingAlpha(rawP, 1f, false, false, true, isDragDismissClosing = true),
                        1e-5f,
                    )
                }
            }
            assertTrue("Expected crossfade blur (<= 3.5dp) to mask mid-flight C0->C2 swap", sawBlurPeak)
            assertTrue("Expected razor-sharp pure 1:1 C2 below 0.38", sawSharpPureStatic)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Issue 4 activeDynamicLiveFrameCapture updates activeDynamicFrameBitmap synchronously before phase flips on drag and back-close`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        zoom.densityPxPerDp = 2.8125f
        try {
            val frame0Poster = fakeDynamicFrameBitmap()
            val midPlayDragFrame = fakeDynamicFrameBitmap()
            val midPlayBackFrame = fakeDynamicFrameBitmap()

            zoom.open(testAlbum("alb-lover-live"), testAnchor("grid_lover_live", top = 800f))
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicFrameBitmap = frame0Poster

            val captureLog = mutableListOf<Pair<Boolean, JellyZoomPhase>>()
            zoom.activeDynamicLiveFrameCapture = { isDragging ->
                captureLog += isDragging to zoom.phase
                if (isDragging) midPlayDragFrame else midPlayBackFrame
            }

            // 1. beginCoverDrag invokes capture BEFORE phase transitions to DRAGGING
            assertTrue(zoom.beginCoverDrag())
            assertEquals(JellyZoomPhase.DRAGGING, zoom.phase)
            assertEquals(listOf(true to JellyZoomPhase.SETTLED), captureLog)
            assertTrue("Frame 0 of DRAGGING must already carry mid-play capture", zoom.activeDynamicFrameBitmap === midPlayDragFrame)

            // Return to SETTLED via cancel
            zoom.endCoverDrag(Offset(0f, 120f), Offset.Zero, 2.8125f)
            clock.advanceFrames(80)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            // 2. Null capture (e.g., MTK failure) preserves existing fallback bitmap instead of blanking
            zoom.activeDynamicFrameBitmap = midPlayDragFrame
            zoom.activeDynamicLiveFrameCapture = { null }
            assertTrue(zoom.beginCoverDrag())
            assertTrue("Null capture must NOT clobber existing fallback frame", zoom.activeDynamicFrameBitmap === midPlayDragFrame)
            zoom.endCoverDrag(Offset(0f, 120f), Offset.Zero, 2.8125f)
            clock.advanceFrames(80)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            // 3. dismissWithSpring invokes capture(isDragging=false) on Frame 0 BEFORE flipping phase to CLOSING on Frame 1
            captureLog.clear()
            zoom.activeDynamicFrameBitmap = frame0Poster
            zoom.activeDynamicLiveFrameCapture = { isDragging ->
                captureLog += isDragging to zoom.phase
                midPlayBackFrame
            }
            zoom.dismissWithSpring()
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertTrue(zoom.pendingDynamicCloseDismiss)
            assertEquals(listOf(false to JellyZoomPhase.SETTLED), captureLog)
            assertTrue("Frame 0 must already latch mid-play capture before Frame 1 CLOSING flip", zoom.activeDynamicFrameBitmap === midPlayBackFrame)
            clock.advanceFrame()
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse(zoom.pendingDynamicCloseDismiss)
            assertTrue("Frame 1 CLOSING must have hasActiveDynamicClosingCard latched for single record", zoom.hasActiveDynamicClosingCard)

            // Closing settle clears activeDynamicLiveFrameCapture cleanly
            clock.advanceFrames(140)
            assertFalse(zoom.isActive)
            assertNull(zoom.activeDynamicLiveFrameCapture)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Issue 1 CANCELING settles into SETTLED within 480ms from 250px drag offset without 600ms tail stall`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        zoom.hostViewportSize = Size(1080f, 2340f)
        zoom.densityPxPerDp = 2.8125f
        try {
            zoom.open(testAlbum("alb-sour-cancel"), testAnchor("grid_sour_cancel", top = 800f))
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            assertTrue(zoom.beginCoverDrag())
            // Simulate ~285px pull -> ~250px visual offset
            zoom.updateCoverDrag(Offset(0f, 285f), 1080f, 2340f)
            assertTrue("Expected substantial drag offset >= 200px", zoom.offsetPx.y >= 200f)

            // Zero-velocity release below 28% threshold rebounds via CANCELING
            zoom.endCoverDrag(Offset(0f, 285f), Offset.Zero, 2.8125f)
            assertEquals(JellyZoomPhase.CANCELING, zoom.phase)

            var settledAtMs = -1L
            for (frameIdx in 1..75) { // up to 600ms @ 8ms/frame
                clock.advanceFrame(8L)
                if (zoom.phase == JellyZoomPhase.SETTLED && zoom.settledHandoffLatched) {
                    settledAtMs = frameIdx * 8L
                    break
                }
            }
            assertTrue(
                "CANCELING must settle within <= 480ms (eliminating ~600ms tail stall), settledAtMs=$settledAtMs",
                settledAtMs in 1L..480L,
            )
            assertEquals(1f, zoom.progress, 1e-4f)
            assertEquals(Offset.Zero, zoom.offsetPx)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `Issue 5a S24+ zero-velocity drag releases at 11pct and 24pct height rebound while 36pct or fast flick dismiss`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        zoom.hostViewportSize = Size(1080f, 2340f)
        zoom.densityPxPerDp = 2.8125f
        try {
            zoom.open(testAlbum("alb-rebound"), testAnchor("grid_rebound", top = 900f))
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)

            // 11% height (257px) zero-velocity hold -> rebounds
            assertTrue(zoom.beginCoverDrag())
            zoom.updateCoverDrag(Offset(0f, 257f), 1080f, 2340f)
            zoom.endCoverDrag(Offset(0f, 257f), Offset.Zero, 2.8125f)
            assertEquals(JellyZoomPhase.CANCELING, zoom.phase)
            clock.advanceFrames(70)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            // 24% height (538px post-slop) zero-velocity hold -> rebounds
            assertTrue(zoom.beginCoverDrag())
            zoom.updateCoverDrag(Offset(0f, 538f), 1080f, 2340f)
            zoom.endCoverDrag(Offset(0f, 538f), Offset.Zero, 2.8125f)
            assertEquals(JellyZoomPhase.CANCELING, zoom.phase)
            clock.advanceFrames(70)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            // 36% height (819px) zero-velocity -> dismisses
            assertTrue(zoom.beginCoverDrag())
            zoom.updateCoverDrag(Offset(0f, 819f), 1080f, 2340f)
            zoom.endCoverDrag(Offset(0f, 819f), Offset.Zero, 2.8125f)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            clock.advanceFrames(140)
            assertFalse(zoom.isActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `WP-3b dismissWithSpring staggers 1 frame on dynamic close, stays immediate on static close, and handles mid-stagger interruption safely`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        zoom.densityPxPerDp = 3f
        try {
            val anchorA = testAnchor("grid_stagger_A", top = 1200f, left = 60f, size = 420f)
            val anchorB = testAnchor("grid_stagger_B", top = 1200f, left = 540f, size = 420f)

            // 1. Dynamic settled dismissWithSpring: Frame 0 captures & freezes decoder with pendingDynamicCloseDismiss guard,
            //    blocking duplicate dismiss & cover drag; Frame 1 flips phase=CLOSING with hasActiveDynamicClosingCard already latched
            zoom.open(testAlbum("alb-dyn-stagger"), anchorA)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            var captureCalls = 0
            val capturedFrame = fakeDynamicFrameBitmap()
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicFrameBitmap = fakeDynamicFrameBitmap()
            zoom.activeDetailIdleDynamicAtTop = true
            zoom.activeDynamicLiveFrameCapture = {
                captureCalls++
                capturedFrame
            }
            zoom.dismissWithSpring()
            assertEquals("Frame 0 keeps SETTLED while capture/freeze completes", JellyZoomPhase.SETTLED, zoom.phase)
            assertTrue("Frame 0 sets pendingDynamicCloseDismiss re-entry guard", zoom.pendingDynamicCloseDismiss)
            assertTrue("Frame 0 pending close must report isTransitioning=true for Automation settled gate", zoom.isTransitioning)
            assertFalse("Pending close does not swallow subsequent Back", zoom.isBlockingBackNavigation)
            assertFalse("Pending close blocks new cover drag during Frame 0", zoom.canBeginCoverDrag())
            assertTrue("Frame 0 keeps idle Layer-0 freeze latched during capture", zoom.activeDetailIdleDynamicAtTop)
            assertEquals(1, captureCalls)
            assertTrue(zoom.activeDynamicFrameBitmap === capturedFrame)
            // Duplicate dismissWithSpring during Frame 0 is cleanly ignored
            zoom.dismissWithSpring()
            assertEquals("Duplicate dismissWithSpring must not re-capture", 1, captureCalls)
            assertEquals("Frame 0 holds p=1.0f during capture", 1f, zoom.progress, 1e-5f)

            // First vsync resumes awaitNextFrame() and flips phase=CLOSING with p=1.0f & hasActiveDynamicClosingCard latched
            clock.advanceFrame(8L)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse(zoom.pendingDynamicCloseDismiss)
            assertFalse("Frame 1 clears activeDetailIdleDynamicAtTop upon leaving SETTLED", zoom.activeDetailIdleDynamicAtTop)
            assertTrue("Frame 1 CLOSING has dynamic closing card already latched", zoom.hasActiveDynamicClosingCard)
            assertEquals("After 1st frame awaitNextFrame stagger, spring starts cleanly at p=1.0f", 1f, zoom.progress, 1e-5f)

            // Subsequent frames advance CloseProfile smoothly to completion
            clock.advanceFrames(6, deltaMs = 8L)
            assertTrue("CloseProfile advances after stagger frame (p=${zoom.progress})", zoom.progress < 0.99f)
            clock.advanceFrames(150)
            assertFalse(zoom.isActive)

            // 2. Interruption during Frame 0 stagger (opening another album) cancels pendingDynamicCloseDismiss cleanly with zero race
            zoom.open(testAlbum("alb-dyn-stagger"), anchorA)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicFrameBitmap = fakeDynamicFrameBitmap()
            zoom.activeDetailIdleDynamicAtTop = true
            zoom.dismissWithSpring()
            assertTrue(zoom.pendingDynamicCloseDismiss)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            zoom.open(testAlbum("alb-next"), anchorB)
            assertFalse("open() must clear pendingDynamicCloseDismiss", zoom.pendingDynamicCloseDismiss)
            assertFalse("open() must clear activeDetailIdleDynamicAtTop", zoom.activeDetailIdleDynamicAtTop)
            assertEquals("alb-next", zoom.activeAlbum?.id)
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            assertEquals(0f, zoom.progress, 1e-5f)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertEquals("alb-next", zoom.activeAlbum?.id)
            assertEquals(1f, zoom.progress, 1e-4f)

            // 2b. Interruption during Frame 0 stagger via dismissImmediately() clears pendingDynamicCloseDismiss cleanly
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicFrameBitmap = fakeDynamicFrameBitmap()
            zoom.activeDetailIdleDynamicAtTop = true
            zoom.dismissWithSpring()
            assertTrue(zoom.pendingDynamicCloseDismiss)
            assertTrue(zoom.isTransitioning)
            zoom.dismissImmediately()
            assertFalse(zoom.pendingDynamicCloseDismiss)
            assertFalse(zoom.isTransitioning)
            assertFalse(zoom.activeDetailIdleDynamicAtTop)
            assertFalse(zoom.isActive)
            clock.advanceFrames(10)
            assertFalse("Stale Frame-0 coroutine must stay cancelled after dismissImmediately()", zoom.isActive)

            // 3. Static settled dismissWithSpring (activeDynamicArtworkProgress == 0f): flips CLOSING immediately without stagger
            zoom.open(testAlbum("alb-static-nostagger"), anchorA)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            zoom.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse(zoom.pendingDynamicCloseDismiss)
            clock.advanceFrames(2, deltaMs = 8L)
            assertTrue("Static close starts moving immediately without stagger (p=${zoom.progress})", zoom.progress < 1f)
            clock.advanceFrames(140)
            assertFalse(zoom.isActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `WP-2 resolveCurrentFrame isDynamicFullBleedOverride and refineZoomFrameForHost dynamic drag-dismiss skip static hero tightening`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        zoom.densityPxPerDp = 2.625f
        try {
            // 1. Hot-cache OPENING Frame 0: isDynamicFullBleedOverride=true activates full-bleed geometry before SideEffect publishes bitmap
            val leftAnchor = testAnchor("grid_hot_open", top = 1500f, left = 81f, size = 440f)
            zoom.open(testAlbum("alb-hot"), leftAnchor)
            clock.advanceFrames(5) // mid-OPENING, activeDynamicArtworkProgress still 0f
            val staticOpen = zoom.resolveCurrentFrame(isDynamicFullBleedOverride = false)!!
            val dynamicOpen = zoom.resolveCurrentFrame(isDynamicFullBleedOverride = true)!!
            assertTrue(
                "Dynamic override uses 0.45+0.55*p height curve (smaller early height than 0.58+0.42*p static)",
                dynamicOpen.containerRect.height < staticOpen.containerRect.height,
            )

            // 2. refineZoomFrameForHost with isDynamicFullBleed=true skips static 67.7% releaseHeroRect container rewrite
            val fullRect = Rect(0f, 0f, 1080f, 2340f)
            val heroRect = Rect(175f, 330f, 906f, 1061f)
            val originRect = Rect(97f, 210f, 983f, 2129f)
            val baseDragClose = JellyZoomTransitionMath.computeFrame(
                rawProgress = 0.70f, offsetPx = Offset(120f, -180f), phase = JellyZoomPhase.CLOSING,
                sourceArtworkRect = leftAnchor.boundsInRoot, fullViewportRect = fullRect, targetHeroArtworkRect = heroRect,
                sourceCornerDp = 12f, screenCornerRadiusPx = 108f, densityPxPerDp = 2.625f,
                closingOriginRect = originRect, closingOriginCornerPx = 96f, isDynamicFullBleed = true,
            )
            val dynamicRefined = refineZoomFrameForHost(
                baseFrame = baseDragClose, phase = JellyZoomPhase.CLOSING, rawProgress = 0.70f, offsetPx = Offset(120f, -180f),
                sourceRect = leftAnchor.boundsInRoot, heroRect = heroRect, fullRect = fullRect,
                closingOriginRect = originRect, closingOriginCornerPx = 96f, sourceCornerDp = 12f, targetHeroCornerDp = 12f,
                densityPxPerDp = 2.625f, settledHandoffLatched = false, isHandingOffToNavPush = false, isDynamicFullBleed = true,
            )
            val staticRefined = refineZoomFrameForHost(
                baseFrame = baseDragClose, phase = JellyZoomPhase.CLOSING, rawProgress = 0.70f, offsetPx = Offset(120f, -180f),
                sourceRect = leftAnchor.boundsInRoot, heroRect = heroRect, fullRect = fullRect,
                closingOriginRect = originRect, closingOriginCornerPx = 96f, sourceCornerDp = 12f, targetHeroCornerDp = 12f,
                densityPxPerDp = 2.625f, settledHandoffLatched = false, isHandingOffToNavPush = false, isDynamicFullBleed = false,
            )
            assertEquals("Dynamic drag-dismiss preserves full-bleed containerRect", baseDragClose.containerRect, dynamicRefined.containerRect)
            assertEquals("Dynamic drag-dismiss preserves smooth containerCornerRadiusPx", baseDragClose.containerCornerRadiusPx, dynamicRefined.containerCornerRadiusPx, 1e-4f)
            assertTrue("Static drag-dismiss still tightens containerRect around releaseHeroRect", staticRefined.containerRect != baseDragClose.containerRect)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `B2-a predictive back pre-captures once, skips duplicate capture and 1-frame stagger on commit, resumes on repeated cancel, and keeps button-back stagger`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        zoom.densityPxPerDp = 3f
        try {
            val anchor = testAnchor("grid_pred_back", top = 1200f, left = 60f, size = 420f)
            zoom.open(testAlbum("alb-pred-back"), anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            var captureCalls = 0
            var resumeCalls = 0
            val captured1 = fakeDynamicFrameBitmap()
            val captured2 = fakeDynamicFrameBitmap()
            val captured3 = fakeDynamicFrameBitmap()
            val frames = ArrayDeque(listOf(captured1, captured2, captured3))
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicFrameBitmap = fakeDynamicFrameBitmap()
            zoom.activeDetailIdleDynamicAtTop = true
            zoom.activeDynamicLiveFrameCapture = { isDragging ->
                assertFalse("Predictive back pre-capture must pass isDragging=false", isDragging)
                captureCalls++
                frames.removeFirstOrNull()
            }
            zoom.activeDynamicResumeAfterPredictiveBackCancel = { resumeCalls++ }

            // 1. First predictive back gesture -> pre-captures once; repeated calls while latched are no-ops
            //    and snapshot observers see hasPredictiveBackPreCapturedFrame flip true while Layer 0 stays frozen!
            var observedSnapshotRead = false
            val readObserver = Snapshot.takeSnapshot(readObserver = { observedSnapshotRead = true })
            try {
                assertFalse(readObserver.enter { zoom.hasPredictiveBackPreCapturedFrame })
            } finally {
                readObserver.dispose()
            }
            assertTrue("hasPredictiveBackPreCapturedFrame must be Snapshot-backed for Compose draw/freeze observers", observedSnapshotRead)

            zoom.prepareDynamicFrameForPredictiveBack()
            zoom.prepareDynamicFrameForPredictiveBack()
            assertTrue(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(1, captureCalls)
            assertTrue(zoom.activeDynamicFrameBitmap === captured1)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            // Finding 2: Even if activeDetailIdleDynamicAtTop were false when decoder pauses mid-swipe,
            // pendingDynamicCloseDismiss || hasPredictiveBackPreCapturedFrame keeps Layer 0 frozen!
            assertTrue(
                "Layer 0 must stay frozen during predictive-back lead-in after decoder pauses",
                shouldFreezeBrowseBackdropForAlbumZoom(
                    phase = zoom.phase, hasRetiringFlights = false, isHandingOffToNavPush = false,
                    activeDetailIdleDynamicAtTop = false,
                    pendingDynamicCloseDismiss = zoom.pendingDynamicCloseDismiss || zoom.hasPredictiveBackPreCapturedFrame,
                    hasDynamicClosingCard = zoom.hasActiveDynamicClosingCard, isOffscreenDissolving = false,
                    closeProgress = zoom.effectiveVisualProgress, isUserScrolling = false,
                    targetBottomInHostPx = Float.NaN, viewportHeightPx = 2400f, dockExclusionHeightPx = 528f,
                ),
            )

            // 2. Cancel gesture -> clears flag & invokes resume callback; duplicate cancel is a no-op
            zoom.cancelPredictiveBackPreCapture()
            zoom.cancelPredictiveBackPreCapture()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(1, resumeCalls)

            // 3. Second predictive back gesture -> captures fresh frame 2 -> cancel resumes again
            zoom.prepareDynamicFrameForPredictiveBack()
            assertTrue(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(2, captureCalls)
            assertTrue(zoom.activeDynamicFrameBitmap === captured2)
            zoom.cancelPredictiveBackPreCapture()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(2, resumeCalls)

            // 4. Third predictive back gesture -> commits via dismissWithSpring():
            //    0 duplicate captures, skips 1-frame stagger, immediately enters CLOSING with Layer 0 frozen through flight!
            zoom.prepareDynamicFrameForPredictiveBack()
            assertTrue(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(3, captureCalls)
            assertTrue(zoom.activeDynamicFrameBitmap === captured3)

            zoom.dismissWithSpring()
            assertFalse("Commit must consume hasPredictiveBackPreCapturedFrame", zoom.hasPredictiveBackPreCapturedFrame)
            assertFalse("Predictive back commit must skip 1-frame stagger", zoom.pendingDynamicCloseDismiss)
            assertEquals("Commit must NOT call captureLiveDynamicFrameBeforeTransition again", 3, captureCalls)
            assertEquals("Commit must NOT invoke cancel resume callback", 2, resumeCalls)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertTrue(zoom.hasActiveDynamicClosingCard)

            // Full-flight Layer 0 freeze stays true throughout CLOSING, then unfreezes cleanly after clearState()
            var checkedMidCloseFreeze = false
            repeat(140) {
                if (zoom.isActive && zoom.phase == JellyZoomPhase.CLOSING) {
                    val frozen = shouldFreezeBrowseBackdropForAlbumZoom(
                        phase = zoom.phase, hasRetiringFlights = zoom.retiringFlights.isNotEmpty(),
                        isHandingOffToNavPush = zoom.isHandingOffToNavPush,
                        activeDetailIdleDynamicAtTop = zoom.activeDetailIdleDynamicAtTop,
                        pendingDynamicCloseDismiss = zoom.pendingDynamicCloseDismiss,
                        hasDynamicClosingCard = zoom.hasActiveDynamicClosingCard,
                        isOffscreenDissolving = zoom.isOffscreenDissolving,
                        closeProgress = zoom.effectiveVisualProgress, isUserScrolling = false,
                        targetBottomInHostPx = 2100f, viewportHeightPx = 2400f, dockExclusionHeightPx = 528f,
                    )
                    assertTrue("Layer 0 must stay frozen during dynamic CLOSING at p=${zoom.effectiveVisualProgress}", frozen)
                    if (zoom.effectiveVisualProgress in 0.15f..0.75f) checkedMidCloseFreeze = true
                }
                clock.advanceFrame()
            }
            assertTrue(checkedMidCloseFreeze)
            assertFalse(zoom.isActive)
            assertNull(zoom.activeDynamicResumeAfterPredictiveBackCancel)
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            assertFalse(
                "Layer 0 must unfreeze cleanly once CLOSING finishes and clearState() runs",
                shouldFreezeBrowseBackdropForAlbumZoom(
                    phase = zoom.phase, hasRetiringFlights = false, isHandingOffToNavPush = false,
                    activeDetailIdleDynamicAtTop = zoom.activeDetailIdleDynamicAtTop,
                    pendingDynamicCloseDismiss = zoom.pendingDynamicCloseDismiss,
                    hasDynamicClosingCard = zoom.hasActiveDynamicClosingCard,
                    isOffscreenDissolving = zoom.isOffscreenDissolving,
                    closeProgress = zoom.effectiveVisualProgress, isUserScrolling = false,
                    targetBottomInHostPx = Float.NaN, viewportHeightPx = 2400f, dockExclusionHeightPx = 528f,
                ),
            )

            // 5. Null capture failure leaves flag false; beginCoverDrag / open / dismissImmediately reset flag cleanly
            zoom.open(testAlbum("alb-pred-reset"), anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicLiveFrameCapture = { null }
            zoom.prepareDynamicFrameForPredictiveBack()
            assertFalse("Failed capture must not latch hasPredictiveBackPreCapturedFrame", zoom.hasPredictiveBackPreCapturedFrame)

            zoom.activeDynamicLiveFrameCapture = { captured1 }
            zoom.prepareDynamicFrameForPredictiveBack()
            assertTrue(zoom.hasPredictiveBackPreCapturedFrame)
            assertTrue(zoom.beginCoverDrag())
            assertFalse("beginCoverDrag must clear hasPredictiveBackPreCapturedFrame", zoom.hasPredictiveBackPreCapturedFrame)
            zoom.endCoverDrag(Offset(0f, 80f), Offset.Zero, 3f)
            clock.advanceFrames(90)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            zoom.prepareDynamicFrameForPredictiveBack()
            assertTrue(zoom.hasPredictiveBackPreCapturedFrame)
            zoom.dismissImmediately()
            assertFalse("dismissImmediately must clear hasPredictiveBackPreCapturedFrame", zoom.hasPredictiveBackPreCapturedFrame)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `B2-a handleAlbumZoomPredictiveBackProgress triggers pre-capture past 0_01, commits on completion, and cancels cleanly`() = runBlocking {
        // 1. Standard predictive swipe commit: pre-captures once at first progress > 0.01f, then commits
        var prepares = 0; var commits = 0; var cancels = 0
        handleAlbumZoomPredictiveBackProgress(
            progressEvents = flowOf(Float.NaN, -0.1f, 0f, 0.01f, 0.02f, 0.25f, 0.60f),
            onPreparePreCapture = { prepares++ },
            onCommitDismiss = { commits++ },
            onCancelPreCapture = { cancels++ },
        )
        assertEquals(1, prepares); assertEquals(1, commits); assertEquals(0, cancels)

        // 2. Cancelled swipe after pre-capture: runs cancel callback once and rethrows CancellationException
        prepares = 0; commits = 0; cancels = 0
        var caughtCancel = false
        try {
            handleAlbumZoomPredictiveBackProgress(
                progressEvents = flow { emit(0.005f); emit(0.05f); emit(0.12f); throw CancellationException("user cancelled") },
                onPreparePreCapture = { prepares++ },
                onCommitDismiss = { commits++ },
                onCancelPreCapture = { cancels++ },
            )
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue(caughtCancel)
        assertEquals(1, prepares); assertEquals(0, commits); assertEquals(1, cancels)

        // 3. Cancelled swipe before reaching 0.01f threshold: neither prepares nor cancels
        prepares = 0; commits = 0; cancels = 0
        caughtCancel = false
        try {
            handleAlbumZoomPredictiveBackProgress(
                progressEvents = flow { emit(0.005f); throw CancellationException("tiny edge touch") },
                onPreparePreCapture = { prepares++ },
                onCommitDismiss = { commits++ },
                onCancelPreCapture = { cancels++ },
            )
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue(caughtCancel)
        assertEquals(0, prepares); assertEquals(0, commits); assertEquals(0, cancels)

        // 4. Zero-event completion (API < 34 or 3-button / key back): commits directly without pre-capture
        prepares = 0; commits = 0; cancels = 0
        handleAlbumZoomPredictiveBackProgress(
            progressEvents = emptyFlow(),
            onPreparePreCapture = { prepares++ },
            onCommitDismiss = { commits++ },
            onCancelPreCapture = { cancels++ },
        )
        assertEquals(0, prepares); assertEquals(1, commits); assertEquals(0, cancels)
    }

    @Test
    fun `R3 Fix 2 and Fix 3 top-chrome freeze skips re-record, high-refresh burst stays warm on predictive back, 0_5x closing detail and cached 1_4x underlay blur behave safely`() {
        val barSize = IntSize(1080, 260)
        // Fix 2: Warm chromeLayer stays frozen during CLOSING when top-bar backdrop is frozen and un-scrolled
        assertFalse(
            "Frozen top-bar backdrop must reuse warm chromeLayer during CLOSING (eliminates +454ms GPU spike)",
            shouldReRecordProxiedTopChrome(
                hasRecorded = true, recordedSize = barSize, currentSize = barSize,
                hasScrolledSource = false, isTransitioning = true, isBackdropFrozen = true,
            ),
        )
        // Live scroll or resize or cold layer still re-records immediately even if isBackdropFrozen=true
        assertTrue(
            shouldReRecordProxiedTopChrome(
                hasRecorded = true, recordedSize = barSize, currentSize = barSize,
                hasScrolledSource = true, isTransitioning = true, isBackdropFrozen = true,
            ),
        )
        assertTrue(
            shouldReRecordProxiedTopChrome(
                hasRecorded = false, recordedSize = IntSize.Zero, currentSize = barSize,
                hasScrolledSource = false, isTransitioning = true, isBackdropFrozen = true,
            ),
        )
        assertTrue(
            shouldReRecordProxiedTopChrome(
                hasRecorded = true, recordedSize = barSize, currentSize = IntSize(1080, 280),
                hasScrolledSource = false, isTransitioning = true, isBackdropFrozen = true,
            ),
        )
        // Unfrozen backdrop preserves live transition re-recording
        assertTrue(
            shouldReRecordProxiedTopChrome(
                hasRecorded = true, recordedSize = barSize, currentSize = barSize,
                hasScrolledSource = false, isTransitioning = true, isBackdropFrozen = false,
            ),
        )

        // Fix 3a: High-refresh burst stays armed across predictive-back lead-in and clears on cancel
        assertFalse(shouldActivateAlbumZoomHighRefreshBurst(isZoomTransitioning = false, hasPredictiveBackPreCapturedFrame = false))
        assertTrue(shouldActivateAlbumZoomHighRefreshBurst(isZoomTransitioning = false, hasPredictiveBackPreCapturedFrame = true))
        assertTrue(shouldActivateAlbumZoomHighRefreshBurst(isZoomTransitioning = true, hasPredictiveBackPreCapturedFrame = false))
        assertTrue(shouldActivateAlbumZoomHighRefreshBurst(isZoomTransitioning = true, hasPredictiveBackPreCapturedFrame = true))

        // Fix 3b: 0.5x closingDetailLayer record sizing (4x fewer pixels on 1080x2340, safe odd/zero handling)
        assertEquals(IntSize(540, 1170), resolveAlbumZoomClosingDetailRecordSize(IntSize(1080, 2340)))
        assertEquals(IntSize(541, 1171), resolveAlbumZoomClosingDetailRecordSize(IntSize(1081, 2341)))
        assertEquals(IntSize.Zero, resolveAlbumZoomClosingDetailRecordSize(IntSize(0, 2340)))
        assertEquals(IntSize(1080, 2340), resolveAlbumZoomClosingDetailRecordSize(IntSize(1080, 2340), Float.NaN))

        // Fix 3c: 1/4x cached underlay blur low-radius math, smooth alpha crossfade, single-capture caching, and Frame 0 occluded hide
        val lowS24 = computeAlbumZoomUnderlayBlurLowRadiusPx(densityPxPerDp = 2.625f)
        assertTrue("S24+ 7dp @ 1/4x low radius should land in 3.5..4.5px, got $lowS24", lowS24 in 3.5f..4.5f)
        assertEquals(0f, computeAlbumZoomUnderlayBlurOverlayAlpha(effectiveBlurDp = 0f, isUserScrolling = false), 1e-5f)
        assertEquals(0f, computeAlbumZoomUnderlayBlurOverlayAlpha(effectiveBlurDp = 7f, isUserScrolling = true), 1e-5f)
        assertEquals(1f, computeAlbumZoomUnderlayBlurOverlayAlpha(effectiveBlurDp = 7f, isUserScrolling = false), 1e-5f)
        assertEquals(0.5f, computeAlbumZoomUnderlayBlurOverlayAlpha(effectiveBlurDp = 3.5f, isUserScrolling = false), 1e-4f)

        val vp = IntSize(1080, 2340)
        assertTrue(shouldRecordAlbumZoomUnderlayBlurSnapshot(true, true, vp, false, IntSize.Zero, null, "k1"))
        assertFalse("Already recorded snapshot with matching size and key must NOT re-record on Frames 2..65", shouldRecordAlbumZoomUnderlayBlurSnapshot(true, true, vp, true, vp, "k1", "k1"))
        assertTrue("Theme/route/session key change must re-record snapshot", shouldRecordAlbumZoomUnderlayBlurSnapshot(true, true, vp, true, vp, "k1", "k2"))
        assertTrue("Viewport resize must re-record snapshot", shouldRecordAlbumZoomUnderlayBlurSnapshot(true, true, IntSize(1080, 2400), true, vp, "k1", "k1"))
        assertFalse(shouldRecordAlbumZoomUnderlayBlurSnapshot(false, true, vp, false, IntSize.Zero, null, "k1"))

        assertTrue(
            "Dynamic CLOSING Frame 0 (p=1.0, offset=0) hides 100%-occluded Layer 0 browse grid",
            shouldHideOccludedBrowseUnderlayOnCloseLaunch(
                isActive = true, phase = JellyZoomPhase.CLOSING, hasActiveDynamicClosingCard = true,
                isHandingOffToNavPush = false, isOffscreenDissolving = false, isUserScrolling = false,
                progress = 1f, dissolveAlpha = 1f, retiringUnderlayFactor = 0f, offsetPx = Offset.Zero,
            ),
        )
        assertFalse(
            "Below p=0.995 (edges uncovering) Layer 0 MUST be visible",
            shouldHideOccludedBrowseUnderlayOnCloseLaunch(
                isActive = true, phase = JellyZoomPhase.CLOSING, hasActiveDynamicClosingCard = true,
                isHandingOffToNavPush = false, isOffscreenDissolving = false, isUserScrolling = false,
                progress = 0.99f, dissolveAlpha = 1f, retiringUnderlayFactor = 0f, offsetPx = Offset.Zero,
            ),
        )
        assertFalse(
            "User scrolling must never hide Layer 0 (prevents liquidBackdrop blank capture)",
            shouldHideOccludedBrowseUnderlayOnCloseLaunch(
                isActive = true, phase = JellyZoomPhase.CLOSING, hasActiveDynamicClosingCard = true,
                isHandingOffToNavPush = false, isOffscreenDissolving = false, isUserScrolling = true,
                progress = 1f, dissolveAlpha = 1f, retiringUnderlayFactor = 0f, offsetPx = Offset.Zero,
            ),
        )
        assertFalse(
            "Static album closing does not hide Layer 0",
            shouldHideOccludedBrowseUnderlayOnCloseLaunch(
                isActive = true, phase = JellyZoomPhase.CLOSING, hasActiveDynamicClosingCard = false,
                isHandingOffToNavPush = false, isOffscreenDissolving = false, isUserScrolling = false,
                progress = 1f, dissolveAlpha = 1f, retiringUnderlayFactor = 0f, offsetPx = Offset.Zero,
            ),
        )
    }

    @Test
    fun `R4 Commit Frame 0-1 guards hold detail topChromeAlpha on CLOSING, pre-warm and retain underlay blur, and freeze non-proxied source top chrome`() {
        // 1. Detail topChromeAlpha stays 1f throughout CLOSING (prevents 968x124 offscreen alloc + 540x1170 re-dirty)
        assertEquals(0f, resolveAlbumZoomDetailTopChromeAlpha(false, false, false, 0.7f), 1e-5f)
        assertEquals(1f, resolveAlbumZoomDetailTopChromeAlpha(true, true, false, 0.2f), 1e-5f)
        assertEquals(1f, resolveAlbumZoomDetailTopChromeAlpha(true, false, true, 0.35f), 1e-5f)
        assertEquals(0.42f, resolveAlbumZoomDetailTopChromeAlpha(true, false, false, 0.42f), 1e-5f)

        // 2. Underlay blur pre-warms strictly during settled predictive-back lead-in and retains across Frame 0 -> Frame 1
        assertTrue(
            shouldPreWarmAlbumZoomUnderlayBlur(
                supportsBlur = true, isActive = true, phase = JellyZoomPhase.SETTLED,
                hasPredictiveBackPreCapturedFrame = true, isHandingOffToNavPush = false,
                isOffscreenDissolving = false, isUserScrolling = false, progress = 1f, dissolveAlpha = 1f,
            ),
        )
        assertFalse(
            shouldPreWarmAlbumZoomUnderlayBlur(
                supportsBlur = false, isActive = true, phase = JellyZoomPhase.SETTLED,
                hasPredictiveBackPreCapturedFrame = true, isHandingOffToNavPush = false,
                isOffscreenDissolving = false, isUserScrolling = false, progress = 1f, dissolveAlpha = 1f,
            ),
        )
        assertFalse(
            shouldPreWarmAlbumZoomUnderlayBlur(
                supportsBlur = true, isActive = true, phase = JellyZoomPhase.SETTLED,
                hasPredictiveBackPreCapturedFrame = false, isHandingOffToNavPush = false,
                isOffscreenDissolving = false, isUserScrolling = false, progress = 1f, dissolveAlpha = 1f,
            ),
        )
        assertFalse(
            shouldPreWarmAlbumZoomUnderlayBlur(
                supportsBlur = true, isActive = true, phase = JellyZoomPhase.CLOSING,
                hasPredictiveBackPreCapturedFrame = true, isHandingOffToNavPush = false,
                isOffscreenDissolving = false, isUserScrolling = false, progress = 1f, dissolveAlpha = 1f,
            ),
        )
        // Retain across Commit Frame 0 (p = 0.985 >= 0.90, isBlurActive = false, isPreWarm = false)
        assertTrue(
            shouldRetainAlbumZoomUnderlayBlurSnapshot(
                isBlurActive = false, isPreWarm = false, supportsBlur = true, isActive = true,
                phase = JellyZoomPhase.CLOSING, isUserScrolling = false, progress = 0.985f,
            ),
        )
        // Release immediately on predictive-back cancel (SETTLED, isPreWarm = false) or user scroll or close tail
        assertFalse(
            shouldRetainAlbumZoomUnderlayBlurSnapshot(
                isBlurActive = false, isPreWarm = false, supportsBlur = true, isActive = true,
                phase = JellyZoomPhase.SETTLED, isUserScrolling = false, progress = 1f,
            ),
        )
        assertFalse(
            shouldRetainAlbumZoomUnderlayBlurSnapshot(
                isBlurActive = false, isPreWarm = false, supportsBlur = true, isActive = true,
                phase = JellyZoomPhase.CLOSING, isUserScrolling = true, progress = 0.985f,
            ),
        )
        assertFalse(
            shouldRetainAlbumZoomUnderlayBlurSnapshot(
                isBlurActive = false, isPreWarm = false, supportsBlur = true, isActive = true,
                phase = JellyZoomPhase.CLOSING, isUserScrolling = false, progress = 0.15f,
            ),
        )

        // 3. shouldFreezeSourceTopChromeBackdrop also freezes when tapped card sits BELOW top bar (non-proxied)
        val clock = ManualFrameClock()
        val (controller, scope) = createController(clock)
        try {
            val libraryKey = AlbumZoomTopChromeKey()
            val album = testAlbum("alb-below-bar")
            val belowBarRect = Rect(40f, 520f, 500f, 980f)
            val anchor = AlbumZoomAnchor(
                sourceKey = "library_all_alb-below-bar",
                boundsInRoot = belowBarRect,
                topChromeKey = libraryKey,
            )
            controller.isHostComposed = true
            controller.open(album, anchor)
            assertTrue(controller.shouldFreezeSourceTopChromeBackdrop(libraryKey))
            clock.advanceFrames(120)
            controller.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, controller.phase)
            assertTrue(controller.shouldFreezeSourceTopChromeBackdrop(libraryKey))
            controller.updateLiveSourceBounds(anchor.sourceKey, Rect(40f, 560f, 500f, 1020f))
            assertFalse(controller.shouldFreezeSourceTopChromeBackdrop(libraryKey))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `shouldResetClosingDetailLayerCapture and shouldRecordClosingDetailLayer preserve transparent predictive-back pre-warm across Commit Frame 0 and clear on cancel`() {
        // 1. Reset gate preserves capture across predictive-back lead-in & CLOSING, clears on cancel/idle/open
        assertFalse(shouldResetClosingDetailLayerCapture(isClosing = false, isPredictiveBackPreWarm = true))
        assertFalse(shouldResetClosingDetailLayerCapture(isClosing = true, isPredictiveBackPreWarm = false))
        assertTrue(
            "Canceling predictive back (SETTLED, !isPredictiveBackPreWarm) must clear capture immediately",
            shouldResetClosingDetailLayerCapture(isClosing = false, isPredictiveBackPreWarm = false),
        )

        val vp = IntSize(1080, 2340)
        // 2. Predictive-back lead-in pre-warm captures once (recordedWithSuppressedBacking = true)
        assertTrue(
            shouldRecordClosingDetailLayer(
                widthPx = 1080, heightPx = 2340, hasRecorded = false,
                recordedSize = IntSize.Zero, currentSize = vp,
                recordedWithSuppressedBacking = false, suppressNow = true,
            ),
        )
        // 3. Commit Frame 0 dynamic close (suppressNow = true) reuses warm capture with ZERO second record!
        assertFalse(
            "Commit Frame 0 must skip duplicate closingDetailLayer.record() when predictive-back pre-warm matched size and suppressed backing",
            shouldRecordClosingDetailLayer(
                widthPx = 1080, heightPx = 2340, hasRecorded = true,
                recordedSize = vp, currentSize = vp,
                recordedWithSuppressedBacking = true, suppressNow = true,
            ),
        )
        // 4. Scrolled-hero close (suppressNow = false) detects mismatch with transparent pre-warm and re-records opaque backing
        assertTrue(
            shouldRecordClosingDetailLayer(
                widthPx = 1080, heightPx = 2340, hasRecorded = true,
                recordedSize = vp, currentSize = vp,
                recordedWithSuppressedBacking = true, suppressNow = false,
            ),
        )
        // 5. Viewport resize or non-predictive `<` close (hasRecorded = false) records normally; zero size skips safely
        assertTrue(
            shouldRecordClosingDetailLayer(
                widthPx = 1080, heightPx = 2400, hasRecorded = true,
                recordedSize = vp, currentSize = IntSize(1080, 2400),
                recordedWithSuppressedBacking = true, suppressNow = true,
            ),
        )
        assertTrue(
            shouldRecordClosingDetailLayer(
                widthPx = 1080, heightPx = 2340, hasRecorded = false,
                recordedSize = IntSize.Zero, currentSize = vp,
                recordedWithSuppressedBacking = false, suppressNow = false,
            ),
        )
        assertFalse(
            shouldRecordClosingDetailLayer(
                widthPx = 0, heightPx = 2340, hasRecorded = false,
                recordedSize = IntSize.Zero, currentSize = IntSize(0, 2340),
                recordedWithSuppressedBacking = false, suppressNow = true,
            ),
        )
    }
}
