package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.CompositingStrategy as GraphicsCompositingStrategy
import androidx.compose.ui.unit.IntSize
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.resume

class AlbumZoomStaticOptimizationTest {

    private class ManualFrameClock : MonotonicFrameClock {
        private var currentNanos = 0L
        private val pending = ArrayDeque<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

        override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R =
            suspendCancellableCoroutine { cont ->
                @Suppress("UNCHECKED_CAST")
                val entry = (cont as CancellableContinuation<Any?>) to (onFrame as (Long) -> Any?)
                pending.addLast(entry)
                cont.invokeOnCancellation { pending.remove(entry) }
            }

        fun advanceFrame(stepNanos: Long = 8_333_333L) {
            currentNanos += stepNanos
            val batch = ArrayList<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>(pending.size)
            while (pending.isNotEmpty()) batch.add(pending.removeFirst())
            for ((cont, callback) in batch) {
                if (cont.isActive) cont.resume(callback(currentNanos))
            }
        }

        fun advanceFrames(count: Int, stepNanos: Long = 8_333_333L) {
            repeat(count) { advanceFrame(stepNanos) }
        }
    }

    private fun createController(clock: ManualFrameClock): Pair<AlbumZoomController, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        val controller = AlbumZoomController(scope = scope) {
            clock.withFrameNanos { }
        }
        controller.hostViewportSize = Size(1080f, 2400f)
        controller.hostOriginInRoot = Offset.Zero
        controller.screenCornerRadiusPx = 108f
        controller.heroVisibleTopBoundaryPx = 220f
        controller.bottomChromeExclusionPx = 280f
        controller.densityPxPerDp = 3f
        controller.isHostComposed = true
        return controller to scope
    }

    private fun testAlbum(id: String): Album = Album(
        id = id,
        serverId = ServerId("srv-static-zoom"),
        title = "Static Album $id",
        displayArtist = "Artist",
        coverArtId = "cov-$id",
    )

    private fun testAnchor(
        sourceKey: String,
        top: Float = 1100f,
        left: Float = 60f,
        size: Float = 420f,
        topChromeKey: AlbumZoomTopChromeKey? = null,
    ): AlbumZoomAnchor = AlbumZoomAnchor(
        sourceKey = sourceKey,
        boundsInRoot = Rect(left, top, left + size, top + size),
        cornerRadiusDp = 12f,
        topChromeKey = topChromeKey,
    )

    @Test
    fun `2_1 Layer A backing uses ModulateAlpha strictly for static solid branch and keeps Auto for dynamic branch`() {
        assertEquals(
            GraphicsCompositingStrategy.ModulateAlpha,
            resolveAlbumZoomLayerABackingCompositingStrategy(hasDynamicLayerABacking = false),
        )
        assertEquals(
            GraphicsCompositingStrategy.Auto,
            resolveAlbumZoomLayerABackingCompositingStrategy(hasDynamicLayerABacking = true),
        )
    }

    @Test
    fun `2_2_1 static predictive back pre-warms, skips dynamic capture and cancel resume, and resets cleanly on cancel or interruption`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val anchor = testAnchor("artist_static_pred")
            zoom.open(testAlbum("static-1"), anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)

            // Cannot pre-warm during OPENING
            zoom.prepareDynamicFrameForPredictiveBack()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)

            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertEquals(0f, zoom.activeDynamicArtworkProgress, 1e-6f)

            var captureCalls = 0
            var resumeCalls = 0
            zoom.activeDynamicLiveFrameCapture = { captureCalls++; null }
            zoom.activeDynamicResumeAfterPredictiveBackCancel = { resumeCalls++ }

            // Snapshot-observable latch on static predictive-back start
            var observedSnapshotRead = false
            val readObserver = Snapshot.takeSnapshot(readObserver = { observedSnapshotRead = true })
            try {
                assertFalse(readObserver.enter { zoom.hasPredictiveBackPreCapturedFrame })
            } finally {
                readObserver.dispose()
            }
            assertTrue(observedSnapshotRead)

            zoom.prepareDynamicFrameForPredictiveBack()
            zoom.prepareDynamicFrameForPredictiveBack() // duplicate call is a no-op
            assertTrue("Static SETTLED album must arm predictive-back pre-warm", zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals("Static pre-warm must not invoke dynamic texture capture", 0, captureCalls)
            assertTrue(
                "1/4x underlay blur must pre-warm during static predictive-back lead-in",
                shouldPreWarmAlbumZoomUnderlayBlur(
                    supportsBlur = true, isActive = zoom.isActive, phase = zoom.phase,
                    hasPredictiveBackPreCapturedFrame = zoom.hasPredictiveBackPreCapturedFrame,
                    isHandingOffToNavPush = zoom.isHandingOffToNavPush, isOffscreenDissolving = zoom.isOffscreenDissolving,
                    isUserScrolling = false, progress = zoom.effectiveVisualProgress, dissolveAlpha = zoom.dissolveAlpha,
                ),
            )
            assertTrue(
                "120Hz burst must arm during static predictive-back lead-in",
                shouldActivateAlbumZoomHighRefreshBurst(isZoomTransitioning = false, hasPredictiveBackPreCapturedFrame = zoom.hasPredictiveBackPreCapturedFrame),
            )

            // Cancel clears latch cleanly and MUST NOT invoke dynamic decoder resume callback
            zoom.cancelPredictiveBackPreCapture()
            zoom.cancelPredictiveBackPreCapture()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals("Static cancel must NOT spuriously invoke dynamic resume callback", 0, resumeCalls)

            // Re-arm -> commit via dismissWithSpring(): consumes latch, skips 1-frame stagger, enters CLOSING immediately
            zoom.prepareDynamicFrameForPredictiveBack()
            assertTrue(zoom.hasPredictiveBackPreCapturedFrame)
            zoom.dismissWithSpring()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            assertFalse(zoom.pendingDynamicCloseDismiss)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse(zoom.hasActiveDynamicClosingCard)

            // Drain close back to IDLE
            clock.advanceFrames(140)
            assertFalse(zoom.isActive)
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)

            // Re-open -> pre-warm -> interrupted by drag & nav-push handoff clears latch cleanly
            zoom.open(testAlbum("static-2"), anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            zoom.prepareDynamicFrameForPredictiveBack()
            assertTrue(zoom.hasPredictiveBackPreCapturedFrame)
            assertTrue(zoom.beginCoverDrag())
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            zoom.endCoverDrag(Offset(0f, 40f), Offset.Zero, 3f)
            clock.advanceFrames(90)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            zoom.prepareDynamicFrameForPredictiveBack()
            assertTrue(zoom.hasPredictiveBackPreCapturedFrame)
            zoom.beginNavPushHandoff(targetEntryId = 42L)
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            zoom.prepareDynamicFrameForPredictiveBack()
            assertFalse("Nav push handoff must block predictive-back pre-warm", zoom.hasPredictiveBackPreCapturedFrame)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `2_2_1 static closingDetailLayer pre-warm hero handoff, Layer C alpha, and zero duplicate Commit Frame 0 record`() {
        // 1. Static top-of-page pre-warm hands off hero cover/shadow cleanly when hero bounds & painter are ready
        assertTrue(
            shouldPreWarmStaticClosingDetailHeroHandoff(
                isStaticPredictiveBackPreWarm = true, wouldUseScrolledHeroClose = false,
                hasMeasuredHeroBounds = true, hasReadySharedCoverPainter = true,
            ),
        )
        assertFalse(
            shouldPreWarmStaticClosingDetailHeroHandoff(
                isStaticPredictiveBackPreWarm = true, wouldUseScrolledHeroClose = true,
                hasMeasuredHeroBounds = true, hasReadySharedCoverPainter = true,
            ),
        )
        assertFalse(
            shouldPreWarmStaticClosingDetailHeroHandoff(
                isStaticPredictiveBackPreWarm = true, wouldUseScrolledHeroClose = false,
                hasMeasuredHeroBounds = false, hasReadySharedCoverPainter = true,
            ),
        )
        assertFalse(
            shouldPreWarmStaticClosingDetailHeroHandoff(
                isStaticPredictiveBackPreWarm = true, wouldUseScrolledHeroClose = false,
                hasMeasuredHeroBounds = true, hasReadySharedCoverPainter = false,
            ),
        )

        // 2. closingDetailLayer pre-warm eligibility covers dynamic, static top-of-page, and static scrolled-hero
        assertTrue(shouldPreWarmClosingDetailLayer(true, false, false, false))
        assertTrue(shouldPreWarmClosingDetailLayer(false, true, false, true))
        assertTrue(shouldPreWarmClosingDetailLayer(false, true, true, false))
        assertFalse(
            "Unready static top-of-page hero skips closingDetailLayer pre-warm cleanly",
            shouldPreWarmClosingDetailLayer(false, true, false, false),
        )

        // 3. Layer B hero artwork hiding & Layer C static artwork illumination stay mutually synchronized
        assertFalse(shouldHideAlbumDetailHeroArtwork(true, false, isHeroArtworkVisible = true, isStaticPredictiveBackHeroHandoff = false))
        assertTrue(shouldHideAlbumDetailHeroArtwork(true, false, isHeroArtworkVisible = true, isStaticPredictiveBackHeroHandoff = true))
        assertFalse(shouldHideAlbumDetailHeroArtwork(false, false, isHeroArtworkVisible = false, isStaticPredictiveBackHeroHandoff = true))
        assertFalse(shouldHideAlbumDetailHeroArtwork(true, true, isHeroArtworkVisible = false, isStaticPredictiveBackHeroHandoff = true))

        assertEquals(0f, resolveLayerCStaticArtworkAlpha(false, 0f, false, 1f, 1f), 1e-6f)
        assertEquals(1f, resolveLayerCStaticArtworkAlpha(false, 0f, true, 1f, 1f), 1e-6f)
        assertEquals(0.75f, resolveLayerCStaticArtworkAlpha(true, 0.75f, false, 1f, 1f), 1e-6f)
        assertEquals(0f, resolveLayerCStaticArtworkAlpha(true, Float.NaN, false, 1f, 1f), 1e-6f)

        // 4. Commit Frame 0 skips duplicate closingDetailLayer record when static pre-warm matches hidden-hero mode
        val vp = IntSize(1080, 2340)
        assertFalse(
            "Static top-of-page Commit Frame 0 reuses warm blanked-hero capture with 0 second record",
            shouldRecordClosingDetailLayer(
                1080, 2340, hasRecorded = true, recordedSize = vp, currentSize = vp,
                recordedWithSuppressedBacking = false, suppressNow = false,
                recordedWithHiddenHero = true, hideHeroNow = true,
            ),
        )
        assertFalse(
            "Static scrolled-hero Commit Frame 0 reuses warm unblanked-hero capture with 0 second record",
            shouldRecordClosingDetailLayer(
                1080, 2340, hasRecorded = true, recordedSize = vp, currentSize = vp,
                recordedWithSuppressedBacking = false, suppressNow = false,
                recordedWithHiddenHero = false, hideHeroNow = false,
            ),
        )
        assertTrue(
            "Static hidden-hero mismatch between pre-warm and commit forces safe fresh re-record",
            shouldRecordClosingDetailLayer(
                1080, 2340, hasRecorded = true, recordedSize = vp, currentSize = vp,
                recordedWithSuppressedBacking = false, suppressNow = false,
                recordedWithHiddenHero = true, hideHeroNow = false,
            ),
        )
        assertFalse(
            "Dynamic suppressed-backing Commit Frame 0 ignores static hideHeroNow delta",
            shouldRecordClosingDetailLayer(
                1080, 2340, hasRecorded = true, recordedSize = vp, currentSize = vp,
                recordedWithSuppressedBacking = true, suppressNow = true,
                recordedWithHiddenHero = false, hideHeroNow = true,
            ),
        )
    }

    @Test
    fun `2_2_2 static Close Frame 0 hides fully occluded Layer 0 and restores immediately below 0_995 or on scroll-dissolve-offset`() {
        assertTrue(
            shouldHideOccludedBrowseUnderlayOnCloseLaunch(
                isActive = true, phase = JellyZoomPhase.CLOSING,
                isHandingOffToNavPush = false, isOffscreenDissolving = false, isUserScrolling = false,
                progress = 1.0f, dissolveAlpha = 1.0f, retiringUnderlayFactor = 0f, offsetPx = Offset.Zero,
            ),
        )
        assertTrue(
            shouldHideOccludedBrowseUnderlayOnCloseLaunch(
                isActive = true, phase = JellyZoomPhase.CLOSING,
                isHandingOffToNavPush = false, isOffscreenDissolving = false, isUserScrolling = false,
                progress = ALBUM_ZOOM_HIDE_UNDERLAY_OCCLUSION_PROGRESS, dissolveAlpha = 1.0f, retiringUnderlayFactor = 0f, offsetPx = Offset.Zero,
            ),
        )
        // Below 0.995 edges uncover -> Layer 0 must stay visible (no canvas flash)
        for (p in listOf(0.994f, 0.98f, 0.94f, 0.50f, 0.0f)) {
            assertFalse(
                "Layer 0 must stay visible at p=$p",
                shouldHideOccludedBrowseUnderlayOnCloseLaunch(
                    isActive = true, phase = JellyZoomPhase.CLOSING,
                    isHandingOffToNavPush = false, isOffscreenDissolving = false, isUserScrolling = false,
                    progress = p, dissolveAlpha = 1.0f, retiringUnderlayFactor = 0f, offsetPx = Offset.Zero,
                ),
            )
        }
        // Any offset (drag-dismiss), retiring flight, dissolve, scroll, nav handoff, or non-CLOSING phase stays visible
        assertFalse(shouldHideOccludedBrowseUnderlayOnCloseLaunch(true, JellyZoomPhase.CLOSING, false, false, false, 1f, 1f, 0f, Offset(2f, 0f)))
        assertFalse(shouldHideOccludedBrowseUnderlayOnCloseLaunch(true, JellyZoomPhase.CLOSING, false, false, false, 1f, 1f, 0.2f, Offset.Zero))
        assertFalse(shouldHideOccludedBrowseUnderlayOnCloseLaunch(true, JellyZoomPhase.CLOSING, false, true, false, 1f, 1f, 0f, Offset.Zero))
        assertFalse(shouldHideOccludedBrowseUnderlayOnCloseLaunch(true, JellyZoomPhase.CLOSING, false, false, true, 1f, 1f, 0f, Offset.Zero))
        assertFalse(shouldHideOccludedBrowseUnderlayOnCloseLaunch(true, JellyZoomPhase.CLOSING, true, false, false, 1f, 1f, 0f, Offset.Zero))
        assertFalse(shouldHideOccludedBrowseUnderlayOnCloseLaunch(true, JellyZoomPhase.SETTLED, false, false, false, 1f, 1f, 0f, Offset.Zero))
        assertFalse(shouldHideOccludedBrowseUnderlayOnCloseLaunch(false, JellyZoomPhase.CLOSING, false, false, false, 1f, 1f, 0f, Offset.Zero))
    }

    @Test
    fun `2_2_3 static CLOSING freezes outer liquidBackdrop end-to-end and unfreezes immediately on source scroll or IDLE`() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val anchor = testAnchor("artist_static_freeze", top = 1600f)
            zoom.open(testAlbum("static-freeze"), anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)

            fun readFreeze(isLayer0Scrolling: Boolean = false): Boolean = !isLayer0Scrolling &&
                shouldFreezeBrowseBackdropForAlbumZoom(
                    phase = zoom.phase, hasRetiringFlights = zoom.retiringFlights.isNotEmpty(),
                    isHandingOffToNavPush = zoom.isHandingOffToNavPush,
                    activeDetailIdleDynamicAtTop = zoom.activeDetailIdleDynamicAtTop,
                    pendingDynamicCloseDismiss = zoom.pendingDynamicCloseDismiss || zoom.hasPredictiveBackPreCapturedFrame,
                    hasDynamicClosingCard = zoom.hasActiveDynamicClosingCard,
                    isOffscreenDissolving = zoom.isOffscreenDissolving,
                    closeProgress = zoom.effectiveVisualProgress,
                    isUserScrolling = zoom.hasActiveSourceScrolled(),
                    targetBottomInHostPx = 2020f, viewportHeightPx = 2400f, dockExclusionHeightPx = 528f,
                )

            // OPENING & SETTLED static do not freeze outer backdrop
            assertFalse("Static OPENING must not freeze outer liquidBackdrop", readFreeze())
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertFalse("Static SETTLED must not freeze outer liquidBackdrop", readFreeze())

            // Predictive-back lead-in freezes outer backdrop; cancel unfreezes immediately
            zoom.prepareDynamicFrameForPredictiveBack()
            assertTrue("Static predictive-back lead-in must freeze outer liquidBackdrop", readFreeze())
            zoom.cancelPredictiveBackPreCapture()
            assertFalse("Predictive-back cancel must immediately unfreeze outer liquidBackdrop", readFreeze())

            // Static CLOSING freezes across entire flight until clearState() returns to IDLE
            zoom.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse(zoom.hasActiveDynamicClosingCard)
            var checkedMidFlight = false
            repeat(150) {
                if (zoom.isActive && zoom.phase == JellyZoomPhase.CLOSING) {
                    assertTrue("Static CLOSING must stay frozen at p=${zoom.effectiveVisualProgress}", readFreeze())
                    if (zoom.effectiveVisualProgress in 0.25f..0.85f) checkedMidFlight = true
                }
                clock.advanceFrame()
            }
            assertTrue(checkedMidFlight)
            assertFalse("Flight must settle cleanly to IDLE", zoom.isActive)
            assertFalse("IDLE after static CLOSING must unfreeze outer liquidBackdrop", readFreeze())

            // User scrolling source page mid-CLOSING (via hasActiveSourceScrolled) IMMEDIATELY unfreezes!
            zoom.open(testAlbum("static-scroll-unfreeze"), anchor)
            zoom.setHeroArtworkComposed(true)
            zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
            clock.advanceFrames(120)
            zoom.dismissWithSpring()
            clock.advanceFrames(6)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertTrue("Un-scrolled static CLOSING is frozen", readFreeze())
            // Source card scrolls down 40px -> hasActiveSourceScrolled() flips true -> immediate unfreeze
            zoom.updateLiveSourceBounds(anchor.sourceKey, Rect(60f, 1640f, 480f, 2060f))
            assertTrue(zoom.hasActiveSourceScrolled())
            assertFalse("Source scroll mid-CLOSING must immediately unfreeze outer liquidBackdrop", readFreeze())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `2_3 source top-chrome occlusion and freeze policy align ListenNow, Library, and PlaylistDetail with ArtistDetail`() {
        // Pure gate: strictly SETTLED suppresses; CLOSING & all inactive states return false
        for (phase in JellyZoomPhase.entries) {
            assertFalse(shouldSuppressSourceTopChromeBackdropForAlbumZoom(isActive = false, phase = phase))
            assertEquals(
                phase == JellyZoomPhase.SETTLED,
                shouldSuppressSourceTopChromeBackdropForAlbumZoom(isActive = true, phase = phase),
            )
        }
        assertFalse(shouldSuppressSourceTopChromeBackdropForAlbumZoom(controller = null))

        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val homeKey = AlbumZoomTopChromeKey(stableId = "listen_now_root")
            val libraryKey = AlbumZoomTopChromeKey(stableId = "library_root")
            val playlistKey = AlbumZoomTopChromeKey(stableId = "playlist_detail")
            val anchor = testAnchor("home_card_1", top = 600f, topChromeKey = homeKey)

            // Idle: neither suppressed nor frozen
            assertFalse(shouldSuppressSourceTopChromeBackdropForAlbumZoom(zoom))
            assertFalse(shouldFreezeSourceTopChromeBackdropForTransitions(false, zoom.shouldFreezeSourceTopChromeBackdrop(homeKey)))

            // OPENING: NOT suppressed (keeps frozen warm glass visible), but FROZEN for homeKey (and NOT for other screens)
            zoom.open(testAlbum("home-1"), anchor)
            assertFalse(shouldSuppressSourceTopChromeBackdropForAlbumZoom(zoom))
            assertTrue(shouldFreezeSourceTopChromeBackdropForTransitions(false, zoom.shouldFreezeSourceTopChromeBackdrop(homeKey)))
            assertFalse(shouldFreezeSourceTopChromeBackdropForTransitions(false, zoom.shouldFreezeSourceTopChromeBackdrop(libraryKey)))
            assertFalse(shouldFreezeSourceTopChromeBackdropForTransitions(false, zoom.shouldFreezeSourceTopChromeBackdrop(playlistKey)))

            // SETTLED: suppressed & frozen
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertTrue(shouldSuppressSourceTopChromeBackdropForAlbumZoom(zoom))
            assertTrue(shouldFreezeSourceTopChromeBackdropForTransitions(false, zoom.shouldFreezeSourceTopChromeBackdrop(homeKey)))

            // Un-scrolled CLOSING: NOT suppressed (keeps topBarBackdropEnabled=true & frozen glass sampling active), still FROZEN!
            zoom.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse(zoom.hasActiveSourceScrolled())
            assertFalse(shouldSuppressSourceTopChromeBackdropForAlbumZoom(zoom))
            assertTrue(shouldFreezeSourceTopChromeBackdropForTransitions(false, zoom.shouldFreezeSourceTopChromeBackdrop(homeKey)))

            // User scrolls source page mid-CLOSING: stays NOT suppressed, and freeze lifts immediately!
            zoom.updateLiveSourceBounds(anchor.sourceKey, Rect(60f, 660f, 480f, 1080f))
            assertTrue(zoom.hasActiveSourceScrolled())
            assertFalse(shouldSuppressSourceTopChromeBackdropForAlbumZoom(zoom))
            assertFalse(shouldFreezeSourceTopChromeBackdropForTransitions(false, zoom.shouldFreezeSourceTopChromeBackdrop(homeKey)))

            // Outer nav transition freeze preserves AnchorCard / MochiCardExpand exclusions while AlbumZoom freeze overrides cleanly
            assertTrue(shouldFreezeSourceTopChromeBackdropForTransitions(isNavTransitioning = true, shouldFreezeForAlbumZoom = false))
            assertFalse(shouldFreezeSourceTopChromeBackdropForTransitions(isNavTransitioning = true, shouldFreezeForAlbumZoom = false, isAnchorCardFlightActiveForKey = true))
            assertFalse(shouldFreezeSourceTopChromeBackdropForTransitions(isNavTransitioning = true, shouldFreezeForAlbumZoom = false, isAnchorCardFlightClosing = true))
            assertFalse(shouldFreezeSourceTopChromeBackdropForTransitions(isNavTransitioning = true, shouldFreezeForAlbumZoom = false, isMochiCardFlightActiveForKey = true))
            assertFalse(shouldFreezeSourceTopChromeBackdropForTransitions(isNavTransitioning = true, shouldFreezeForAlbumZoom = false, isMochiCardFlightClosing = true))
            assertTrue(shouldFreezeSourceTopChromeBackdropForTransitions(isNavTransitioning = false, shouldFreezeForAlbumZoom = true, isAnchorCardFlightActiveForKey = true))
        } finally {
            scope.cancel()
        }
    }
}
