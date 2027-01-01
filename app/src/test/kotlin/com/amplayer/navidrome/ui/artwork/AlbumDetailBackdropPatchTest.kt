package com.amplayer.navidrome.ui.artwork

import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionState
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumDetailBackdropPatchTest {

    @Test
    fun `computeAlbumDetailBackdropPatchEpoch returns 0 when unsuppressed and stable non-zero epoch when suppressed`() {
        assertEquals(0, computeAlbumDetailBackdropPatchEpoch(isDynamicBackingSuppressed = false, activeDynamicFrameIdentity = 12345))
        assertEquals(0, computeAlbumDetailBackdropPatchEpoch(isDynamicBackingSuppressed = false, activeDynamicFrameIdentity = 0))
        assertEquals(0, computeAlbumDetailBackdropPatchEpoch(isDynamicBackingSuppressed = false, activeDynamicFrameIdentity = Int.MIN_VALUE))

        // Suppressed with null/zero frame identity still returns non-zero sentinel so opaque backdropColor records
        val nullFrameEpoch = computeAlbumDetailBackdropPatchEpoch(isDynamicBackingSuppressed = true, activeDynamicFrameIdentity = 0)
        assertTrue("Suppressed epoch must be strictly positive (got $nullFrameEpoch)", nullFrameEpoch > 0)

        // Suppressed with Int.MIN_VALUE never collides with 0 or Int.MIN_VALUE
        val minIntEpoch = computeAlbumDetailBackdropPatchEpoch(isDynamicBackingSuppressed = true, activeDynamicFrameIdentity = Int.MIN_VALUE)
        assertTrue("Int.MIN_VALUE identity must map to positive non-zero epoch (got $minIntEpoch)", minIntEpoch > 0)

        // Deterministic & changes when frame identity or theme backdrop color changes
        val frameA = computeAlbumDetailBackdropPatchEpoch(true, activeDynamicFrameIdentity = 1001, backdropColorArgb = 0xFF1F1F1F.toInt())
        val frameASame = computeAlbumDetailBackdropPatchEpoch(true, activeDynamicFrameIdentity = 1001, backdropColorArgb = 0xFF1F1F1F.toInt())
        val frameB = computeAlbumDetailBackdropPatchEpoch(true, activeDynamicFrameIdentity = 1002, backdropColorArgb = 0xFF1F1F1F.toInt())
        val frameALight = computeAlbumDetailBackdropPatchEpoch(true, activeDynamicFrameIdentity = 1001, backdropColorArgb = 0xFFF2ECEB.toInt())
        assertEquals(frameA, frameASame)
        assertNotEquals("New frozen bitmap identity must change patch epoch", frameA, frameB)
        assertNotEquals("Theme/backdrop color change must change patch epoch", frameA, frameALight)
    }

    @Test
    fun `computeSuppressedDynamicBackdropFramePlacement matches AlbumDetailAnimatedArtworkBackdropLayer geometry and trims`() {
        val viewportW = 1080f
        val viewportH = 2340f
        val margins = VideoEdgeMargins(trimTopFraction = 0.04f, trimBottomFraction = 0.02f)
        val placement = computeSuppressedDynamicBackdropFramePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            bitmapWidth = 384,
            bitmapHeight = 512,
            videoAspectRatio = 0.75f,
            edgeMargins = margins,
            scrollOffsetPx = 0f,
        )
        assertNotNull(placement)
        val p = placement!!

        val expectedFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(0.75f, viewportW / viewportH, isNowPlaying = false)
        val expectedStageH = viewportH * expectedFraction
        val expectedTrim = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(
            viewWidth = 1080,
            viewHeight = expectedStageH.toInt(),
            videoAspectRatio = 0.75f,
            margins = margins,
        )
        assertEquals(expectedStageH, p.stageHeightPx, 1f)
        assertEquals(expectedStageH, p.stageVisibleBottomPx, 1f)
        assertEquals(viewportW * expectedTrim.scaleX, p.dstWidthPx, 1f)
        assertEquals(expectedStageH * expectedTrim.scaleY, p.dstHeightPx, 1f)
        assertTrue("Top trim must shift bitmap top <= 0 to crop out top border", p.dstTopPx <= 0f)
        assertTrue("Bitmap must cover entire horizontal top bar width", p.dstLeftPx <= 0f && p.dstLeftPx + p.dstWidthPx >= viewportW - 0.5f)
        assertTrue("Bitmap must cover entire top band (y = 0..250px)", p.dstTopPx + p.dstHeightPx >= 250f)

        // Scroll shifts stage upward 1:1 until stage clears off-screen
        val scrolled = computeSuppressedDynamicBackdropFramePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            bitmapWidth = 384,
            bitmapHeight = 512,
            videoAspectRatio = 0.75f,
            edgeMargins = VideoEdgeMargins(),
            scrollOffsetPx = 120f,
        )!!
        assertEquals(expectedStageH - 120f, scrolled.stageVisibleBottomPx, 1f)

        // Fully scrolled off-screen returns null (only opaque backdropColor paints)
        assertNull(
            computeSuppressedDynamicBackdropFramePlacement(
                viewportWidthPx = viewportW,
                viewportHeightPx = viewportH,
                bitmapWidth = 384,
                bitmapHeight = 512,
                videoAspectRatio = 0.75f,
                edgeMargins = VideoEdgeMargins(),
                scrollOffsetPx = expectedStageH + 20f,
            ),
        )

        // Invalid dimensions safely return null
        assertNull(computeSuppressedDynamicBackdropFramePlacement(0f, viewportH, 384, 512, 0.75f, VideoEdgeMargins()))
        assertNull(computeSuppressedDynamicBackdropFramePlacement(viewportW, Float.NaN, 384, 512, 0.75f, VideoEdgeMargins()))
        assertNull(computeSuppressedDynamicBackdropFramePlacement(viewportW, viewportH, 0, 512, 0.75f, VideoEdgeMargins()))
    }

    @Test
    fun `shouldAllowAlbumDetailIdleDynamicFreeze blocks while tracks are loading or scrolling and allows settled idle dynamic at top`() {
        fun eval(
            hasZoomController: Boolean = true,
            zoomPhase: JellyZoomPhase? = JellyZoomPhase.SETTLED,
            settledHandoffLatched: Boolean = true,
            isHandingOffToNavPush: Boolean = false,
            isScrollInProgress: Boolean = false,
            isListSettledAtTop: Boolean = true,
            isBackdropCrossfading: Boolean = false,
            isNavTransitioning: Boolean = false,
            showArtworkViewer: Boolean = false,
            isLoading: Boolean = false,
            isLoadingMoreSongs: Boolean = false,
            isDecoderActivelyDecoding: Boolean = true,
            handoffProgress: Float = 1f,
        ): Boolean = shouldAllowAlbumDetailIdleDynamicFreeze(
            hasZoomController = hasZoomController,
            zoomPhase = zoomPhase,
            settledHandoffLatched = settledHandoffLatched,
            isHandingOffToNavPush = isHandingOffToNavPush,
            isScrollInProgress = isScrollInProgress,
            isListSettledAtTop = isListSettledAtTop,
            isBackdropCrossfading = isBackdropCrossfading,
            isNavTransitioning = isNavTransitioning,
            showArtworkViewer = showArtworkViewer,
            isLoading = isLoading,
            isLoadingMoreSongs = isLoadingMoreSongs,
            isDecoderActivelyDecoding = isDecoderActivelyDecoding,
            handoffProgress = handoffProgress,
        )

        assertTrue(eval())
        assertTrue(eval(handoffProgress = 0.99f))
        assertFalse("Must NOT freeze Layer 0 while plugin album tracks are still loading", eval(isLoading = true))
        assertFalse("Must NOT freeze Layer 0 while paginating more tracks", eval(isLoadingMoreSongs = true))
        assertFalse(eval(isScrollInProgress = true))
        assertFalse(eval(isListSettledAtTop = false))
        assertFalse(eval(isBackdropCrossfading = true))
        assertFalse(eval(isNavTransitioning = true))
        assertFalse(eval(showArtworkViewer = true))
        assertFalse(eval(isDecoderActivelyDecoding = false))
        assertFalse(eval(handoffProgress = 0.98f))
        assertFalse(eval(handoffProgress = Float.NaN))
        assertFalse(eval(hasZoomController = false))
        assertFalse(eval(zoomPhase = JellyZoomPhase.CLOSING))
        assertFalse(eval(settledHandoffLatched = false))
        assertFalse(eval(isHandingOffToNavPush = true))

        // Finding 2: Predictive-back pre-capture pauses the ALBUM decoder mid-swipe; treating
        // (isDecoderActivelyDecoding || hasPredictiveBackPreCapturedFrame) keeps Layer 0 & top bar frozen.
        val hasPredictivePreCapture = true
        assertTrue(eval(isDecoderActivelyDecoding = false || hasPredictivePreCapture))
        assertFalse(eval(isDecoderActivelyDecoding = false || hasPredictivePreCapture, isScrollInProgress = true))
        assertFalse(eval(isDecoderActivelyDecoding = false || hasPredictivePreCapture, isListSettledAtTop = false))
    }

    @Test
    fun `isAlbumDetailIdleDynamicSignalActive keeps idle freeze latched across Now Playing occlusion and releases post-collapse`() {
        val pausedUnoccluded = AnimatedArtworkPageState(
            transition = AnimatedArtworkTransitionState(),
            spec = null, edgeSample = null, albumMeltSpec = null, nowPlayingMeltSpec = null, videoAspectRatio = null,
            isDecoderActivelyDecoding = false,
            gateDecision = AnimatedArtworkPlaybackGateDecision(
                shouldDecodeNow = false, pauseReason = AnimatedArtworkPlaybackGate.REASON_TRANSITION_SCALING,
                playStartMode = AnimatedArtworkPlayStartMode.RESUME_IN_PLACE,
                displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            ),
        )
        val occludedByGate = pausedUnoccluded.copy(
            gateDecision = pausedUnoccluded.gateDecision.copy(
                pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING,
            ),
        )
        val activelyDecoding = pausedUnoccluded.copy(isDecoderActivelyDecoding = true)

        assertTrue(isAlbumDetailIdleDynamicSignalActive(activelyDecoding, hasPredictiveBackPreCapturedFrame = false))
        assertTrue(isAlbumDetailIdleDynamicSignalActive(pausedUnoccluded, hasPredictiveBackPreCapturedFrame = true))
        assertTrue(
            "Frame-0 synchronous nowPlayingExpanded must keep AlbumDetail backdrops frozen before gate recomposes",
            isAlbumDetailIdleDynamicSignalActive(pausedUnoccluded, hasPredictiveBackPreCapturedFrame = false, runtimeNowPlayingExpanded = true),
        )
        assertTrue(
            "Gate REASON_OCCLUDED_BY_NOW_PLAYING must keep AlbumDetail backdrops frozen through expand/settled/collapse",
            isAlbumDetailIdleDynamicSignalActive(occludedByGate, hasPredictiveBackPreCapturedFrame = false),
        )
        assertFalse(
            "Post-collapse (nowPlayingExpanded=false, decoder not yet resumed) releases freeze for 1 clean refresh frame",
            isAlbumDetailIdleDynamicSignalActive(pausedUnoccluded, hasPredictiveBackPreCapturedFrame = false, runtimeNowPlayingExpanded = false),
        )
    }
}
