package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.painter.ColorPainter
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.artwork.AnimatedArtworkDisplayFrameRole
import com.amplayer.navidrome.ui.artwork.DRAG_DEFER_MIN_DECODER_POSITION_MS
import com.amplayer.navidrome.ui.artwork.resolveAlbumDetailFrozenFrameState
import com.amplayer.navidrome.ui.artwork.resolvePublishedDynamicArtworkBlend
import com.amplayer.navidrome.ui.artwork.shouldCaptureCurrentFrameOnFreeze
import com.amplayer.navidrome.ui.artwork.shouldDisableAlbumDetailStageRenderEffect
import com.amplayer.navidrome.ui.artwork.shouldMountAlbumDetailLiveTextureStage
import com.amplayer.navidrome.ui.artwork.shouldPauseAlbumDecoderOnPreTransitionCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic frame-stepped JVM timing moat locking animated-artwork handoff contracts across
 * [AlbumZoomController], [AlbumDetailAnimatedArtworkBackdropLayer] policies, and
 * [AlbumZoomTransitionHost] pre-warm/disposal invariants.
 */
class AlbumZoomDynamicHandoffTimingTest {

    private val server = ServerId("srv-1")

    private fun testAlbum(id: String): Album = Album(
        id = id,
        serverId = server,
        title = "Album $id",
        displayArtist = "Artist $id",
        coverArtId = "cov-$id",
    )

    private fun testAnchor(
        key: String,
        left: Float = 60f,
        top: Float = 960f,
        size: Float = 420f,
    ): AlbumZoomAnchor = AlbumZoomAnchor(
        sourceKey = key,
        boundsInRoot = Rect(left, top, left + size, top + size),
        cornerRadiusDp = 12f,
    )

    private fun fakeFrameBitmap(width: Int = 16, height: Int = 24): ImageBitmap = object : ImageBitmap {
        override val width: Int = width
        override val height: Int = height
        override val config = ImageBitmapConfig.Argb8888
        override val colorSpace = ColorSpaces.Srgb
        override val hasAlpha: Boolean = true
        override fun readPixels(
            buffer: IntArray,
            startX: Int,
            startY: Int,
            width: Int,
            height: Int,
            bufferOffset: Int,
            stride: Int,
        ) = Unit
        override fun prepareToDraw() = Unit
    }

    private fun createController(clock: ManualFrameClock): Pair<AlbumZoomController, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        val controller = AlbumZoomController(
            scope = scope,
            timeScale = 1f,
            awaitNextFrame = { clock.withFrameNanos { } },
        ).apply {
            hostViewportSize = Size(1080f, 2400f)
            hostOriginInRoot = Offset.Zero
            densityPxPerDp = 3f
            screenCornerRadiusPx = 108f
            heroVisibleTopBoundaryPx = 267f
        }
        return controller to scope
    }

    private fun openAndSettle(
        zoom: AlbumZoomController,
        clock: ManualFrameClock,
        album: Album,
        anchor: AlbumZoomAnchor,
    ) {
        zoom.open(album, anchor)
        zoom.setHeroArtworkComposed(true)
        zoom.heroArtworkBoundsInRoot = Rect(175f, 330f, 906f, 1061f)
        clock.advanceFrames(120)
        assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
    }

    // --- 1. Predictive-back static vs dynamic pause/resume separation & phase guards ---

    @Test
    fun predictiveBackPreCaptureSeparatesStaticAndDynamicPauseResumeAndEnforcesPhaseGuards() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val album = testAlbum("alb-pred-sep")
            val anchor = testAnchor("grid_pred_sep")
            openAndSettle(zoom, clock, album, anchor)

            var captureCalls = 0
            var resumeCalls = 0
            val captured = fakeFrameBitmap()
            zoom.activeDynamicLiveFrameCapture = { isDragging ->
                assertFalse("Predictive-back pre-capture must pass isDragging=false", isDragging)
                captureCalls++
                captured
            }
            zoom.activeDynamicResumeAfterPredictiveBackCancel = { resumeCalls++ }

            // Exact threshold boundary (<= VISIBLE_THRESHOLD) follows static pre-warm path:
            // latches hasPredictiveBackPreCapturedFrame without invoking capture or resume on cancel.
            for (staticBlend in listOf(0f, AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD)) {
                zoom.activeDynamicArtworkProgress = staticBlend
                zoom.prepareDynamicFrameForPredictiveBack()
                assertTrue(
                    "Static predictive back (blend=$staticBlend) must latch pre-warm flag",
                    zoom.hasPredictiveBackPreCapturedFrame,
                )
                assertTrue(
                    "High-refresh burst must arm during static predictive-back lead-in",
                    shouldActivateAlbumZoomHighRefreshBurst(
                        isZoomTransitioning = false,
                        hasPredictiveBackPreCapturedFrame = zoom.hasPredictiveBackPreCapturedFrame,
                    ),
                )
                assertEquals(0, captureCalls)
                assertNull(zoom.activeDynamicFrameBitmap)

                zoom.cancelPredictiveBackPreCapture()
                assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
                assertEquals(
                    "Static predictive-back cancel must NEVER invoke dynamic resume callback",
                    0,
                    resumeCalls,
                )
            }

            // Counterexample contrast: just above VISIBLE_THRESHOLD invokes dynamic capture & cancel resume.
            zoom.activeDynamicArtworkProgress = AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD + 0.0001f
            zoom.prepareDynamicFrameForPredictiveBack()
            assertTrue(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(1, captureCalls)
            assertSame(captured, zoom.activeDynamicFrameBitmap)
            zoom.cancelPredictiveBackPreCapture()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(1, resumeCalls)

            // Counterexample: failed dynamic capture (null) must NOT latch flag or trigger resume on cancel.
            zoom.activeDynamicLiveFrameCapture = {
                captureCalls++
                null
            }
            zoom.prepareDynamicFrameForPredictiveBack()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(2, captureCalls)
            zoom.cancelPredictiveBackPreCapture()
            assertEquals(
                "Cancel after failed null pre-capture must not invoke dynamic resume",
                1,
                resumeCalls,
            )

            // Phase & handoff guards: non-SETTLED, pendingDynamicCloseDismiss, and navPush reject pre-capture.
            zoom.activeDynamicLiveFrameCapture = {
                captureCalls++
                captured
            }
            zoom.activeDynamicArtworkProgress = 1f

            // Pending 1-frame dynamic close rejects predictive back pre-capture.
            zoom.dismissWithSpring()
            assertTrue(zoom.pendingDynamicCloseDismiss)
            val capturesAfterDismiss = captureCalls
            zoom.prepareDynamicFrameForPredictiveBack()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(capturesAfterDismiss, captureCalls)

            // Active CLOSING rejects predictive back pre-capture.
            clock.advanceFrame(8L)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            zoom.prepareDynamicFrameForPredictiveBack()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(capturesAfterDismiss, captureCalls)

            // OPENING rejects predictive back pre-capture.
            zoom.open(album, anchor)
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicLiveFrameCapture = {
                captureCalls++
                captured
            }
            zoom.prepareDynamicFrameForPredictiveBack()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(capturesAfterDismiss, captureCalls)

            // Settle, then verify DRAGGING, CANCELING, and nav-push handoff reject pre-capture.
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertTrue(zoom.beginCoverDrag())
            val capturesAfterDrag = captureCalls
            zoom.prepareDynamicFrameForPredictiveBack()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(capturesAfterDrag, captureCalls)

            zoom.updateCoverDrag(Offset(0f, 120f), 1080f, 2400f)
            zoom.endCoverDrag(Offset(0f, 120f), Offset.Zero, 3f)
            assertEquals(JellyZoomPhase.CANCELING, zoom.phase)
            zoom.prepareDynamicFrameForPredictiveBack()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(capturesAfterDrag, captureCalls)

            clock.advanceFrames(90)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            zoom.beginNavPushHandoff(targetEntryId = 77L)
            zoom.prepareDynamicFrameForPredictiveBack()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(capturesAfterDrag, captureCalls)

            // Exhaustive truth table for pre-transition decoder pause & static pre-warm gates.
            assertTrue(shouldPauseAlbumDecoderOnPreTransitionCapture(canCaptureLive = true, hasResolvedFrame = true))
            assertFalse(shouldPauseAlbumDecoderOnPreTransitionCapture(canCaptureLive = true, hasResolvedFrame = false))
            assertFalse(shouldPauseAlbumDecoderOnPreTransitionCapture(canCaptureLive = false, hasResolvedFrame = true))
            assertFalse(shouldPauseAlbumDecoderOnPreTransitionCapture(canCaptureLive = false, hasResolvedFrame = false))

            assertTrue(
                shouldPreWarmStaticClosingDetailHeroHandoff(
                    isStaticPredictiveBackPreWarm = true,
                    wouldUseScrolledHeroClose = false,
                    hasMeasuredHeroBounds = true,
                    hasReadySharedCoverPainter = true,
                ),
            )
            assertFalse(
                shouldPreWarmStaticClosingDetailHeroHandoff(
                    isStaticPredictiveBackPreWarm = true,
                    wouldUseScrolledHeroClose = true,
                    hasMeasuredHeroBounds = true,
                    hasReadySharedCoverPainter = true,
                ),
            )
            assertTrue(
                shouldPreWarmClosingDetailLayer(
                    isDynamicPredictiveBackPreWarm = false,
                    isStaticPredictiveBackPreWarm = true,
                    wouldUseScrolledHeroClose = true,
                    canHandOffStaticHero = false,
                ),
            )
            assertFalse(
                shouldPreWarmClosingDetailLayer(
                    isDynamicPredictiveBackPreWarm = false,
                    isStaticPredictiveBackPreWarm = true,
                    wouldUseScrolledHeroClose = false,
                    canHandOffStaticHero = false,
                ),
            )
        } finally {
            scope.cancel()
        }
    }

    // --- 2. 1-frame dynamic close stagger, Frame-1 re-evaluation, and mid-stagger interruption ---

    @Test
    fun dynamicCloseOneFrameStaggerReevaluatesScrolledHeroAndOffscreenAtFrame1AndSurvivesNavPushInterruption() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val album = testAlbum("alb-stagger")
            val anchor = testAnchor("grid_stagger", top = 960f)

            // 1. Exact threshold boundary: VISIBLE_THRESHOLD (0.002f) closes immediately without stagger.
            openAndSettle(zoom, clock, album, anchor)
            var captureCalls = 0
            zoom.activeDynamicArtworkProgress = AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD
            zoom.activeDynamicLiveFrameCapture = {
                captureCalls++
                fakeFrameBitmap()
            }
            zoom.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse(zoom.pendingDynamicCloseDismiss)
            assertEquals(0, captureCalls)
            clock.advanceFrames(140)
            assertFalse(zoom.isActive)

            // 2. Just above threshold: Frame 0 staggers, Frame 1 re-evaluates scrolled hero -> disables dynamic card.
            openAndSettle(zoom, clock, album, anchor)
            val captured = fakeFrameBitmap()
            zoom.activeDynamicArtworkProgress = AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD + 0.0001f
            zoom.activeDynamicLiveFrameCapture = {
                captureCalls++
                captured
            }
            zoom.dismissWithSpring()
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertTrue(zoom.pendingDynamicCloseDismiss)
            assertEquals(1, captureCalls)
            assertSame(captured, zoom.activeDynamicFrameBitmap)

            // Hero scrolls above visibleTopBoundaryPx (267f) during Frame 0 before Frame 1 flips phase.
            zoom.heroArtworkBoundsInRoot = Rect(175f, -400f, 906f, 331f)
            clock.advanceFrame(8L)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse(zoom.pendingDynamicCloseDismiss)
            assertTrue("Frame 1 must detect scrolled hero", zoom.closingFromScrolledHero)
            assertFalse(
                "Scrolled-hero close must disable dynamic full-bleed closing card",
                zoom.hasActiveDynamicClosingCard,
            )
            assertTrue(
                shouldDisableAlbumDetailStageRenderEffect(
                    isClosing = true,
                    isBackingSuppressed = false,
                    hasClosingControllerFrame = true,
                    stageClearedOffScreen = true,
                ),
            )
            clock.advanceFrames(140)
            assertFalse(zoom.isActive)

            // 3. Frame 0 -> Frame 1 offscreen anchor move activates offscreen dissolve on Frame 1.
            openAndSettle(zoom, clock, album, anchor)
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicLiveFrameCapture = { captured }
            zoom.dismissWithSpring()
            assertTrue(zoom.pendingDynamicCloseDismiss)
            assertFalse(zoom.isOffscreenDissolving)
            zoom.updateLiveSourceBounds(anchor.sourceKey, Rect(60f, -500f, 480f, -80f), null)
            assertFalse("Offscreen dissolve must not trigger while still SETTLED", zoom.isOffscreenDissolving)

            clock.advanceFrame(8L)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertTrue("Frame 1 must start offscreen dissolve for moved anchor", zoom.isOffscreenDissolving)
            clock.advanceFrames(30)
            assertFalse("Offscreen dissolve must clear session cleanly", zoom.isActive)

            // 4. Counterexample guard: mid-stagger beginNavPushHandoff cancels pending close across 20 frames.
            openAndSettle(zoom, clock, album, anchor)
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicLiveFrameCapture = { captured }
            zoom.dismissWithSpring()
            assertTrue(zoom.pendingDynamicCloseDismiss)

            zoom.beginNavPushHandoff(targetEntryId = 42L)
            assertFalse(zoom.pendingDynamicCloseDismiss)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertTrue(zoom.isHandingOffToNavPush)
            assertEquals(42L, zoom.navPushHandoffTargetEntryId)

            clock.advanceFrames(20, deltaMs = 8L)
            assertTrue("Stale stagger coroutine must not clear active nav-push handoff", zoom.isActive)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertTrue(zoom.isHandingOffToNavPush)
            assertEquals(42L, zoom.navPushHandoffTargetEntryId)
            zoom.completeNavPushHandoff(targetEntryId = 42L)
            assertFalse(zoom.isActive)

            // 5. CANCELING dynamic dismiss skips stagger but STILL captures synchronously; OPENING skips capture.
            openAndSettle(zoom, clock, album, anchor)
            captureCalls = 0
            val dragFrame = fakeFrameBitmap()
            val cancelCloseFrame = fakeFrameBitmap()
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicLiveFrameCapture = { isDragging ->
                captureCalls++
                if (isDragging) dragFrame else cancelCloseFrame
            }
            assertTrue(zoom.beginCoverDrag())
            assertEquals(1, captureCalls)
            zoom.updateCoverDrag(Offset(0f, 160f), 1080f, 2400f)
            zoom.endCoverDrag(Offset(0f, 160f), Offset.Zero, 3f)
            assertEquals(JellyZoomPhase.CANCELING, zoom.phase)
            clock.advanceFrames(2)

            zoom.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse("CANCELING dismiss must not use 1-frame SETTLED stagger", zoom.pendingDynamicCloseDismiss)
            assertEquals("CANCELING dynamic dismiss must synchronously capture close frame", 2, captureCalls)
            assertSame(cancelCloseFrame, zoom.activeDynamicFrameBitmap)
            clock.advanceFrames(140)
            assertFalse(zoom.isActive)

            // Mid-OPENING dismiss skips capture (0 calls) and marks closingFromMidOpen.
            captureCalls = 0
            zoom.open(album, anchor)
            clock.advanceFrames(8)
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicLiveFrameCapture = {
                captureCalls++
                captured
            }
            zoom.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertTrue(zoom.closingFromMidOpen)
            assertEquals("Mid-OPENING dismiss must never invoke live frame capture", 0, captureCalls)
        } finally {
            scope.cancel()
        }
    }

    // --- 3. Same-target mid-close reversal: early mounted preservation vs late unmounted teardown ---

    @Test
    fun sameTargetMidCloseReversalPreservesMountedDynamicHooksOnEarlyReopenAndClearsStaleHooksAfterUnmount() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val album = testAlbum("alb-rev")
            val anchor = testAnchor("grid_rev", top = 900f)
            openAndSettle(zoom, clock, album, anchor)

            var captureCalls = 0
            var resumeCalls = 0
            val initialFrame = fakeFrameBitmap()
            val refreshedFrame = fakeFrameBitmap()
            val customMargins = VideoEdgeMargins(trimTopFraction = 0.04f, trimBottomFraction = 0.06f)
            val customColor = Color(0xFF1A2B3C)
            val captureHook: (Boolean) -> ImageBitmap? = {
                captureCalls++
                refreshedFrame
            }
            val resumeHook: () -> Unit = { resumeCalls++ }

            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicBackdropColor = customColor
            zoom.activeDynamicFrameBitmap = initialFrame
            zoom.activeDynamicEdgeMargins = customMargins
            zoom.activeDynamicLiveFrameCapture = captureHook
            zoom.activeDynamicResumeAfterPredictiveBackCancel = resumeHook

            val sessionEarly = zoom.openSessionId
            zoom.dismissWithSpring()
            clock.advanceFrame(8L) // Frame 1 -> CLOSING
            clock.advanceFrames(8, deltaMs = 8L)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertTrue("Expected detail still mounted during early close", zoom.isClosingDetailFadeActive)
            val pEarly = zoom.progress
            assertTrue("Expected mid-close progress in 0.25..0.90, got $pEarly", pEarly in 0.25f..0.90f)

            // Early reversal: preserves openSessionId, all 6 dynamic fields/callbacks, and starts immediately (no 1-frame wait).
            val freshAnchor = testAnchor("grid_rev", top = 780f)
            zoom.open(album, freshAnchor)
            assertEquals("Early reversal must preserve openSessionId (zero remount)", sessionEarly, zoom.openSessionId)
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            assertTrue(zoom.reversingFromTightClose)
            assertEquals(1f, zoom.activeDynamicArtworkProgress, 1e-5f)
            assertEquals(customColor, zoom.activeDynamicBackdropColor)
            assertSame(refreshedFrame, zoom.activeDynamicFrameBitmap)
            assertEquals(customMargins, zoom.activeDynamicEdgeMargins)
            assertSame(captureHook, zoom.activeDynamicLiveFrameCapture)
            assertSame(resumeHook, zoom.activeDynamicResumeAfterPredictiveBackCancel)

            // Early reversal skips awaitNextFrame() mount stagger: Frame 1 records Animatable startTimeNanos,
            // and Frame 2 immediately advances progress above pEarly.
            clock.advanceFrames(2, deltaMs = 8L)
            assertTrue(
                "Early reversal must advance by Frame 2 without 1-frame mount stagger (${zoom.progress} > $pEarly)",
                zoom.progress > pEarly,
            )

            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)

            // Preserved hooks remain callable after early reversal settles.
            val capturesBeforePred = captureCalls
            zoom.prepareDynamicFrameForPredictiveBack()
            assertEquals(capturesBeforePred + 1, captureCalls)
            zoom.cancelPredictiveBackPreCapture()
            assertEquals(1, resumeCalls)

            // Late reversal after detail unmounts (isClosingDetailFadeActive == false):
            // increments openSessionId, nulls stale capture/resume callbacks, and awaits 1 frame before spring starts.
            zoom.dismissWithSpring()
            clock.advanceFrame(8L) // Frame 1 -> CLOSING
            var guard = 0
            while (zoom.isClosingDetailFadeActive && guard < 80) {
                clock.advanceFrame(8L)
                guard++
            }
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse("Expected detail unmounted during late close", zoom.isClosingDetailFadeActive)
            val pLate = zoom.progress
            assertTrue("Expected late-close progress in 0.02..0.40, got $pLate", pLate in 0.02f..0.40f)

            val capturesBeforeLateReopen = captureCalls
            zoom.open(album, anchor)
            assertNotEquals("Late reversal must allocate fresh openSessionId", sessionEarly, zoom.openSessionId)
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            assertTrue(zoom.reversingFromTightClose)
            assertFalse(zoom.isHeroArtworkComposed)
            assertNull(
                "Late reversal after unmount must clear stale activeDynamicLiveFrameCapture",
                zoom.activeDynamicLiveFrameCapture,
            )
            assertNull(
                "Late reversal after unmount must clear stale activeDynamicResumeAfterPredictiveBackCancel",
                zoom.activeDynamicResumeAfterPredictiveBackCancel,
            )
            assertEquals(pLate, zoom.progress, 1e-4f)

            // Late reversal inserts 1 awaitNextFrame() mount stagger: Frame 1 resumes awaitNextFrame(),
            // Frame 2 records Animatable startTimeNanos (still pLate), and Frame 3 advances progress.
            clock.advanceFrames(2, deltaMs = 8L)
            assertEquals("Late reversal still holds pLate through Frame 2 mount stagger", pLate, zoom.progress, 1e-4f)
            clock.advanceFrame(8L)
            assertTrue("Late reversal spring advances on Frame 3 (${zoom.progress} > $pLate)", zoom.progress > pLate)

            // Counterexample check: after settling without new composable registration, old callbacks NEVER fire.
            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            zoom.prepareDynamicFrameForPredictiveBack()
            assertFalse(zoom.hasPredictiveBackPreCapturedFrame)
            zoom.cancelPredictiveBackPreCapture()
            assertEquals(capturesBeforeLateReopen, captureCalls)
            assertEquals(1, resumeCalls)
        } finally {
            scope.cancel()
        }
    }

    // --- 4. Retiring flight demotion & pickedRetiring reopen isolate all 6 dynamic fields ---

    @Test
    fun retiringFlightDemotionAndPickedRetiringReopenIsolateAllSixDynamicFieldsAcrossAlbums() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val albumA = testAlbum("alb-ret-A")
            val albumB = testAlbum("alb-ret-B")
            val anchorA = testAnchor("grid_ret_A", left = 60f, top = 800f)
            val anchorB = testAnchor("grid_ret_B", left = 540f, top = 800f)
            val painterA = ColorPainter(Color.Red)
            val frameA = fakeFrameBitmap()
            val frameB = fakeFrameBitmap()

            // Part 1: Fresh-open path — Dynamic A closes -> open static B -> zero dynamic bleed from A into B.
            openAndSettle(zoom, clock, albumA, anchorA)
            var captureACalls = 0
            var resumeACalls = 0
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicBackdropColor = Color.Blue
            zoom.activeDynamicFrameBitmap = frameA
            zoom.activeDynamicEdgeMargins = VideoEdgeMargins(trimTopFraction = 0.05f, trimBottomFraction = 0.07f)
            zoom.activeDynamicLiveFrameCapture = {
                captureACalls++
                frameA
            }
            zoom.activeDynamicResumeAfterPredictiveBackCancel = { resumeACalls++ }
            zoom.activeDetailIdleDynamicAtTop = true

            zoom.dismissWithSpring()
            clock.advanceFrame(8L) // Frame 1 -> CLOSING
            clock.advanceFrames(5, deltaMs = 8L)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)

            zoom.open(albumB, anchorB)
            assertEquals(1, zoom.retiringFlights.size)
            assertEquals(anchorA.sourceKey, zoom.retiringFlights.single().anchor.sourceKey)
            assertEquals(0f, zoom.activeDynamicArtworkProgress, 1e-6f)
            assertNull(zoom.activeDynamicBackdropColor)
            assertNull(zoom.activeDynamicFrameBitmap)
            assertEquals(VideoEdgeMargins(), zoom.activeDynamicEdgeMargins)
            assertNull(zoom.activeDynamicLiveFrameCapture)
            assertNull(zoom.activeDynamicResumeAfterPredictiveBackCancel)
            assertFalse(zoom.activeDetailIdleDynamicAtTop)
            assertFalse(zoom.hasActiveDynamicClosingCard)

            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            assertTrue(zoom.retiringFlights.isEmpty())

            // Drag + static close on B must not invoke A's callbacks or stagger 1 frame.
            val capturesBeforeB = captureACalls
            assertTrue(zoom.beginCoverDrag())
            zoom.endCoverDrag(Offset(0f, 80f), Offset.Zero, 3f)
            clock.advanceFrames(80)
            zoom.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertFalse(zoom.pendingDynamicCloseDismiss)
            assertEquals(capturesBeforeB, captureACalls)
            assertEquals(0, resumeACalls)
            clock.advanceFrames(140)
            assertFalse(zoom.isActive)

            // Part 2: Picked-retiring path — Static A demotes while Dynamic B opens, then re-tapping A
            // restores A's coverPainter & cardBackingColor while atomically wiping all 6 of B's dynamic fields.
            openAndSettle(zoom, clock, albumA, anchorA)
            zoom.activeCoverPainter = painterA
            zoom.activeCardBackingColor = Color.Cyan
            zoom.activeCardIsLightBackdrop = true
            zoom.dismissWithSpring()
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            clock.advanceFrames(4, deltaMs = 8L)

            // Open dynamic B mid-close so static A demotes into retiringFlights.
            zoom.open(albumB, anchorB)
            assertEquals(1, zoom.retiringFlights.size)
            assertEquals(anchorA.sourceKey, zoom.retiringFlights.single().anchor.sourceKey)
            clock.advanceFrames(6, deltaMs = 8L)
            assertTrue("Retiring flight A must still be live", zoom.retiringFlights.any { it.anchor.sourceKey == anchorA.sourceKey })

            // Populate all 6 dynamic fields on active B (counterexample payload).
            var captureBCalls = 0
            var resumeBCalls = 0
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicBackdropColor = Color.Magenta
            zoom.activeDynamicFrameBitmap = frameB
            zoom.activeDynamicEdgeMargins = VideoEdgeMargins(trimTopFraction = 0.08f, trimBottomFraction = 0.12f)
            zoom.activeDynamicLiveFrameCapture = {
                captureBCalls++
                frameB
            }
            zoom.activeDynamicResumeAfterPredictiveBackCancel = { resumeBCalls++ }
            zoom.activeDetailIdleDynamicAtTop = true

            // Immediately re-tap retiring static A -> enters pickedRetiring branch (restores painterA, wipes B dynamic).
            zoom.open(albumA, anchorA)
            assertEquals("Picked retiring A must become active target", albumA.id, zoom.activeAlbum?.id)
            assertSame(
                "Picked retiring branch must restore A's coverPainter (proves pickedRetiring path ran)",
                painterA,
                zoom.activeCoverPainter,
            )
            assertEquals(Color.Cyan, zoom.activeCardBackingColor)
            assertTrue(zoom.activeCardIsLightBackdrop)
            assertEquals(0f, zoom.activeDynamicArtworkProgress, 1e-6f)
            assertNull(zoom.activeDynamicBackdropColor)
            assertNull(zoom.activeDynamicFrameBitmap)
            assertEquals(VideoEdgeMargins(), zoom.activeDynamicEdgeMargins)
            assertNull(zoom.activeDynamicLiveFrameCapture)
            assertNull(zoom.activeDynamicResumeAfterPredictiveBackCancel)
            assertFalse(zoom.activeDetailIdleDynamicAtTop)
            assertFalse(zoom.hasActiveDynamicClosingCard)

            clock.advanceFrames(120)
            assertEquals(JellyZoomPhase.SETTLED, zoom.phase)
            zoom.prepareDynamicFrameForPredictiveBack()
            zoom.cancelPredictiveBackPreCapture()
            assertEquals("B's capture callback must never fire on picked retiring A", 0, captureBCalls)
            assertEquals("B's resume callback must never fire on picked retiring A", 0, resumeBCalls)
        } finally {
            scope.cancel()
        }
    }

    // --- 5. Token-guarded callback disposal, off-screen clear policies, & clearState() completeness ---

    @Test
    fun tokenGuardedCallbackDisposalOffscreenClearAndAllClearStatePathsLeaveZeroDanglingHooks() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val albumA = testAlbum("alb-tok-A")
            val albumB = testAlbum("alb-tok-B")
            val anchorA = testAnchor("grid_tok_A", left = 60f)
            val anchorB = testAnchor("grid_tok_B", left = 540f)
            val frameA = fakeFrameBitmap()
            val frameB = fakeFrameBitmap()

            // 1. Out-of-order token-guarded disposal protects Session B's live callbacks.
            openAndSettle(zoom, clock, albumA, anchorA)
            var captureBCalls = 0
            var resumeBCalls = 0
            val tokenCaptureA: (Boolean) -> ImageBitmap? = { frameA }
            val tokenResumeA: () -> Unit = {}
            val tokenCaptureB: (Boolean) -> ImageBitmap? = {
                captureBCalls++
                frameB
            }
            val tokenResumeB: () -> Unit = { resumeBCalls++ }

            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicLiveFrameCapture = tokenCaptureA
            zoom.activeDynamicResumeAfterPredictiveBackCancel = tokenResumeA

            // Session B opens and registers its own tokens before Session A's DisposableEffect.onDispose runs.
            openAndSettle(zoom, clock, albumB, anchorB)
            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicLiveFrameCapture = tokenCaptureB
            zoom.activeDynamicResumeAfterPredictiveBackCancel = tokenResumeB

            // Token-guarded disposal of A (mirrors AlbumDetailAnimatedArtworkLayer reference-identity check).
            if (zoom.activeDynamicLiveFrameCapture === tokenCaptureA) zoom.activeDynamicLiveFrameCapture = null
            if (zoom.activeDynamicResumeAfterPredictiveBackCancel === tokenResumeA) zoom.activeDynamicResumeAfterPredictiveBackCancel = null

            assertSame("Token-guarded dispose of A must preserve B's capture hook", tokenCaptureB, zoom.activeDynamicLiveFrameCapture)
            assertSame("Token-guarded dispose of A must preserve B's resume hook", tokenResumeB, zoom.activeDynamicResumeAfterPredictiveBackCancel)
            zoom.prepareDynamicFrameForPredictiveBack()
            assertTrue(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(1, captureBCalls)
            zoom.cancelPredictiveBackPreCapture()
            assertEquals(1, resumeBCalls)

            // Counterexample: unguarded disposal of A wipes B's live hook and breaks predictive-back pre-capture.
            zoom.activeDynamicLiveFrameCapture = null
            zoom.prepareDynamicFrameForPredictiveBack()
            assertFalse("Without token guard, B's pre-capture silently fails", zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(1, captureBCalls)

            // Restore B and verify matching token-guarded disposal clears both hooks cleanly.
            zoom.activeDynamicLiveFrameCapture = tokenCaptureB
            if (zoom.activeDynamicLiveFrameCapture === tokenCaptureB) zoom.activeDynamicLiveFrameCapture = null
            if (zoom.activeDynamicResumeAfterPredictiveBackCancel === tokenResumeB) zoom.activeDynamicResumeAfterPredictiveBackCancel = null
            assertNull(zoom.activeDynamicLiveFrameCapture)
            assertNull(zoom.activeDynamicResumeAfterPredictiveBackCancel)

            // 2. Offscreen blend, deferred live texture mount, and close RenderEffect policies.
            assertEquals(
                "Cleared off-screen stage must publish 0f dynamic blend even for warm cache hit",
                0f,
                resolvePublishedDynamicArtworkBlend(
                    stageClearedOffScreen = true,
                    isCachedHit = true,
                    hasRenderableDynamicFrame = true,
                    isOpening = false,
                    backgroundBlendProgress = 1f,
                ),
                1e-6f,
            )
            assertEquals(
                1f,
                resolvePublishedDynamicArtworkBlend(
                    stageClearedOffScreen = false,
                    isCachedHit = true,
                    hasRenderableDynamicFrame = true,
                    isOpening = true,
                    backgroundBlendProgress = 0.2f,
                ),
                1e-6f,
            )
            assertEquals(
                0f,
                resolvePublishedDynamicArtworkBlend(
                    stageClearedOffScreen = false,
                    isCachedHit = false,
                    hasRenderableDynamicFrame = false,
                    isOpening = true,
                    backgroundBlendProgress = 0.8f,
                ),
                1e-6f,
            )
            assertEquals(
                0f,
                resolvePublishedDynamicArtworkBlend(
                    stageClearedOffScreen = false,
                    isCachedHit = false,
                    hasRenderableDynamicFrame = true,
                    isOpening = false,
                    backgroundBlendProgress = Float.NaN,
                ),
                1e-6f,
            )

            assertFalse(shouldMountAlbumDetailLiveTextureStage(hasMountedLiveTexture = false, isOpening = true, isDragging = false, isClosing = false))
            assertFalse(shouldMountAlbumDetailLiveTextureStage(hasMountedLiveTexture = false, isOpening = false, isDragging = true, isClosing = false))
            assertFalse(shouldMountAlbumDetailLiveTextureStage(hasMountedLiveTexture = false, isOpening = false, isDragging = false, isClosing = true))
            assertTrue(shouldMountAlbumDetailLiveTextureStage(hasMountedLiveTexture = false, isOpening = false, isDragging = false, isClosing = false))
            assertTrue(shouldMountAlbumDetailLiveTextureStage(hasMountedLiveTexture = true, isOpening = false, isDragging = true, isClosing = false))
            assertTrue(shouldMountAlbumDetailLiveTextureStage(hasMountedLiveTexture = true, isOpening = false, isDragging = false, isClosing = true))

            assertFalse(shouldDisableAlbumDetailStageRenderEffect(isClosing = false, isBackingSuppressed = true, hasClosingControllerFrame = true, stageClearedOffScreen = true))
            assertFalse(shouldDisableAlbumDetailStageRenderEffect(isClosing = true, isBackingSuppressed = false, hasClosingControllerFrame = false, stageClearedOffScreen = false))
            assertTrue(shouldDisableAlbumDetailStageRenderEffect(isClosing = true, isBackingSuppressed = true, hasClosingControllerFrame = false, stageClearedOffScreen = false))
            assertTrue(shouldDisableAlbumDetailStageRenderEffect(isClosing = true, isBackingSuppressed = false, hasClosingControllerFrame = true, stageClearedOffScreen = false))
            assertTrue(shouldDisableAlbumDetailStageRenderEffect(isClosing = true, isBackingSuppressed = false, hasClosingControllerFrame = false, stageClearedOffScreen = true))

            // 3. Exhaustive clearState() audit across all 3 termination paths.
            fun populateAllDynamicFields() {
                zoom.activeCoverPainter = ColorPainter(Color.Green)
                zoom.activeCardBackingColor = Color.DarkGray
                zoom.activeCardIsLightBackdrop = true
                zoom.activeDynamicArtworkProgress = 0.85f
                zoom.activeDynamicBackdropColor = Color.Yellow
                zoom.activeDynamicFrameBitmap = frameA
                zoom.activeDynamicEdgeMargins = VideoEdgeMargins(trimTopFraction = 0.05f, trimBottomFraction = 0.09f)
                zoom.activeDynamicLiveFrameCapture = { frameA }
                zoom.activeDynamicResumeAfterPredictiveBackCancel = {}
                zoom.activeDetailIdleDynamicAtTop = true
            }

            fun assertAllDynamicFieldsCleared(context: String) {
                assertFalse("$context: isActive", zoom.isActive)
                assertNull("$context: activeCoverPainter", zoom.activeCoverPainter)
                assertEquals("$context: activeCardBackingColor", Color.Transparent, zoom.activeCardBackingColor)
                assertFalse("$context: activeCardIsLightBackdrop", zoom.activeCardIsLightBackdrop)
                assertEquals("$context: activeDynamicArtworkProgress", 0f, zoom.activeDynamicArtworkProgress, 1e-6f)
                assertNull("$context: activeDynamicBackdropColor", zoom.activeDynamicBackdropColor)
                assertNull("$context: activeDynamicFrameBitmap", zoom.activeDynamicFrameBitmap)
                assertEquals("$context: activeDynamicEdgeMargins", VideoEdgeMargins(), zoom.activeDynamicEdgeMargins)
                assertNull("$context: activeDynamicLiveFrameCapture", zoom.activeDynamicLiveFrameCapture)
                assertNull("$context: activeDynamicResumeAfterPredictiveBackCancel", zoom.activeDynamicResumeAfterPredictiveBackCancel)
                assertFalse("$context: activeDetailIdleDynamicAtTop", zoom.activeDetailIdleDynamicAtTop)
                assertFalse("$context: pendingDynamicCloseDismiss", zoom.pendingDynamicCloseDismiss)
                assertFalse("$context: hasPredictiveBackPreCapturedFrame", zoom.hasPredictiveBackPreCapturedFrame)
                assertFalse("$context: hasActiveDynamicClosingCard", zoom.hasActiveDynamicClosingCard)
            }

            // Path A: Normal dynamic close settle.
            openAndSettle(zoom, clock, albumA, anchorA)
            populateAllDynamicFields()
            zoom.dismissWithSpring()
            clock.advanceFrames(150)
            assertAllDynamicFieldsCleared("normal close settle")

            // Path B: Immediate dismiss (e.g. tab/source switch).
            openAndSettle(zoom, clock, albumA, anchorA)
            populateAllDynamicFields()
            zoom.prepareDynamicFrameForPredictiveBack()
            zoom.dismissImmediately()
            assertAllDynamicFieldsCleared("dismissImmediately")

            // Path C: Nav-push handoff completion.
            openAndSettle(zoom, clock, albumA, anchorA)
            populateAllDynamicFields()
            zoom.beginNavPushHandoff(targetEntryId = 99L)
            zoom.completeNavPushHandoff(targetEntryId = 99L)
            assertAllDynamicFieldsCleared("completeNavPushHandoff")
        } finally {
            scope.cancel()
        }
    }

    // --- 6. Multi-step dynamic drag/cancel/re-grab/dismiss & frozen-frame fallback contract ---

    @Test
    fun multiStepDynamicDragCancelRegrabDismissAndFrozenFrameFallbackEnforceContinuityAndZeroDuplicateCapture() {
        val clock = ManualFrameClock()
        val (zoom, scope) = createController(clock)
        try {
            val album = testAlbum("alb-drag-seq")
            val anchor = testAnchor("grid_drag_seq", top = 1100f)
            openAndSettle(zoom, clock, album, anchor)

            val frame0 = fakeFrameBitmap()
            val predFrame = fakeFrameBitmap()
            val dragFrame1 = fakeFrameBitmap()
            val dragFrame2 = fakeFrameBitmap()
            val queuedCaptures = ArrayDeque(listOf(predFrame, dragFrame1, dragFrame2))
            val captureLog = mutableListOf<Pair<Boolean, JellyZoomPhase>>()

            zoom.activeDynamicArtworkProgress = 1f
            zoom.activeDynamicFrameBitmap = frame0
            zoom.activeDetailIdleDynamicAtTop = true
            zoom.activeDynamicLiveFrameCapture = { isDragging ->
                captureLog += isDragging to zoom.phase
                queuedCaptures.removeFirstOrNull()
            }

            // 1. Predictive back pre-capture -> immediately taken over by cover drag.
            zoom.prepareDynamicFrameForPredictiveBack()
            assertTrue(zoom.hasPredictiveBackPreCapturedFrame)
            assertEquals(listOf(false to JellyZoomPhase.SETTLED), captureLog)
            assertSame(predFrame, zoom.activeDynamicFrameBitmap)

            assertTrue(zoom.beginCoverDrag())
            assertFalse("beginCoverDrag must clear predictive-back pre-capture latch", zoom.hasPredictiveBackPreCapturedFrame)
            assertFalse("beginCoverDrag must clear activeDetailIdleDynamicAtTop", zoom.activeDetailIdleDynamicAtTop)
            assertEquals(JellyZoomPhase.DRAGGING, zoom.phase)
            assertFalse("Already DRAGGING must reject nested beginCoverDrag", zoom.canBeginCoverDrag())
            assertEquals(
                listOf(false to JellyZoomPhase.SETTLED, true to JellyZoomPhase.SETTLED),
                captureLog,
            )
            assertSame(dragFrame1, zoom.activeDynamicFrameBitmap)

            // 2. Short drag -> CANCELING -> mid-rebound re-grab captures synchronously before DRAGGING.
            zoom.updateCoverDrag(Offset(0f, 180f), 1080f, 2400f)
            zoom.endCoverDrag(Offset(0f, 180f), Offset.Zero, 3f)
            assertEquals(JellyZoomPhase.CANCELING, zoom.phase)
            clock.advanceFrames(2, deltaMs = 8L)
            assertTrue("Mid-CANCELING rebound must allow immediate re-grab", zoom.canBeginCoverDrag())

            assertTrue(zoom.beginCoverDrag())
            assertEquals(JellyZoomPhase.DRAGGING, zoom.phase)
            assertEquals(
                listOf(
                    false to JellyZoomPhase.SETTLED,
                    true to JellyZoomPhase.SETTLED,
                    true to JellyZoomPhase.CANCELING,
                ),
                captureLog,
            )
            assertSame(dragFrame2, zoom.activeDynamicFrameBitmap)

            // 3. Deep fling dismiss -> CLOSING with closingOriginRect != null and ZERO duplicate capture on release.
            zoom.updateCoverDrag(Offset(0f, 900f), 1080f, 2400f)
            zoom.endCoverDrag(Offset(0f, 900f), Offset(0f, 1800f), 3f)
            assertEquals(JellyZoomPhase.CLOSING, zoom.phase)
            assertNotNull(zoom.closingOriginRect)
            assertTrue(zoom.hasActiveDynamicClosingCard)
            assertSame(dragFrame2, zoom.activeDynamicFrameBitmap)
            assertEquals("Finger lift on drag-dismiss must NOT trigger duplicate capture", 3, captureLog.size)
            assertFalse("CLOSING must reject beginCoverDrag", zoom.canBeginCoverDrag())

            // 4. Re-tapping same album during drag-dismiss CLOSING (closingOriginRect != null) takes fresh-open path.
            clock.advanceFrames(4, deltaMs = 8L)
            val sessionBeforeReopen = zoom.openSessionId
            zoom.open(album, anchor)
            assertNotEquals("Drag-dismiss close must not take tight-reversal path", sessionBeforeReopen, zoom.openSessionId)
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            assertEquals(0f, zoom.progress, 1e-5f)
            assertEquals(Offset.Zero, zoom.offsetPx)
            assertNull(zoom.closingOriginRect)
            assertFalse(zoom.reversingFromTightClose)
            assertEquals(0f, zoom.activeDynamicArtworkProgress, 1e-6f)
            assertNull(zoom.activeDynamicFrameBitmap)

            // Counterexample: early OPENING (< 0.35f) blocks drag takeover, late OPENING (>= 0.35f) allows it.
            assertFalse("Early OPENING (< 0.35f) must reject beginCoverDrag", zoom.canBeginCoverDrag())
            var guard = 0
            while (zoom.phase == JellyZoomPhase.OPENING && zoom.progress < AlbumZoomController.MIN_OPENING_DRAG_TAKEOVER_PROGRESS && guard < 120) {
                clock.advanceFrame(8L)
                guard++
            }
            assertEquals(JellyZoomPhase.OPENING, zoom.phase)
            assertTrue("Late OPENING (>= 0.35f) must allow beginCoverDrag", zoom.canBeginCoverDrag())

            // 5. 3-tier frozen-frame drag fallback & freeze-capture deduplication policy.
            val deferredDrag = resolveAlbumDetailFrozenFrameState(
                displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
                isClosing = false,
                isDragging = true,
                shouldRenderDynamicLayer = true,
                isDecoderFirstFrameLive = true,
                shouldDecodeNow = false,
                hasFreshPausedFrame = false,
                immediateCaptured = null,
                closingControllerFrame = "controller_frame",
                cachedHandoffFrame = "cached_frame",
                pausedCurrentFrame = "old_paused",
                firstFramePoster = "poster",
                hasCommittedLiveFrame = true,
                dragCaptureExhausted = false,
                decoderCurrentPositionMs = DRAG_DEFER_MIN_DECODER_POSITION_MS + 130L,
                staticCoverFallback = "static_cover",
            )
            assertNull("Active mid-playback drag defers frozen overlay until 1-frame capture settles", deferredDrag.activeFrozenFrame)
            assertFalse(deferredDrag.shouldShowFrozenFrame)

            val earlyPosDrag = resolveAlbumDetailFrozenFrameState(
                displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
                isClosing = false,
                isDragging = true,
                shouldRenderDynamicLayer = true,
                isDecoderFirstFrameLive = true,
                shouldDecodeNow = false,
                hasFreshPausedFrame = false,
                immediateCaptured = null,
                closingControllerFrame = null,
                cachedHandoffFrame = null,
                pausedCurrentFrame = null,
                firstFramePoster = "poster",
                hasCommittedLiveFrame = true,
                dragCaptureExhausted = false,
                decoderCurrentPositionMs = DRAG_DEFER_MIN_DECODER_POSITION_MS,
                staticCoverFallback = "static_cover",
            )
            assertEquals("Early decoder position <= 120ms shows poster immediately", "poster", earlyPosDrag.activeFrozenFrame)
            assertTrue(earlyPosDrag.shouldShowFrozenFrame)

            val exhaustedFallback = resolveAlbumDetailFrozenFrameState(
                displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
                isClosing = false,
                isDragging = true,
                shouldRenderDynamicLayer = true,
                isDecoderFirstFrameLive = true,
                shouldDecodeNow = false,
                hasFreshPausedFrame = false,
                immediateCaptured = null,
                closingControllerFrame = null,
                cachedHandoffFrame = null,
                pausedCurrentFrame = null,
                firstFramePoster = null,
                hasCommittedLiveFrame = true,
                dragCaptureExhausted = true,
                decoderCurrentPositionMs = 500L,
                staticCoverFallback = "static_cover",
            )
            assertEquals("Exhausted drag capture must fall back to staticCoverFallback (zero blank)", "static_cover", exhaustedFallback.activeFrozenFrame)
            assertTrue(exhaustedFallback.shouldShowFrozenFrame)

            // Counterexample: hasFreshPausedFrame=true suppresses duplicate sync GPU readback on freeze.
            assertTrue(
                shouldCaptureCurrentFrameOnFreeze(
                    shouldRenderDynamicLayer = true,
                    isLayerHiddenOrOffScreen = false,
                    isDecoderLiveOrJustPaused = true,
                    enteringFreezeTransition = true,
                    justLostLiveDecoder = false,
                    hasFreshPausedFrame = false,
                ),
            )
            assertFalse(
                "Freshly pre-captured paused frame must skip redundant sync freeze capture",
                shouldCaptureCurrentFrameOnFreeze(
                    shouldRenderDynamicLayer = true,
                    isLayerHiddenOrOffScreen = false,
                    isDecoderLiveOrJustPaused = true,
                    enteringFreezeTransition = true,
                    justLostLiveDecoder = false,
                    hasFreshPausedFrame = true,
                ),
            )
            assertFalse(
                "Off-screen layer must never trigger sync freeze capture",
                shouldCaptureCurrentFrameOnFreeze(
                    shouldRenderDynamicLayer = true,
                    isLayerHiddenOrOffScreen = true,
                    isDecoderLiveOrJustPaused = true,
                    enteringFreezeTransition = true,
                    justLostLiveDecoder = false,
                    hasFreshPausedFrame = false,
                ),
            )
        } finally {
            scope.cancel()
        }
    }
}
