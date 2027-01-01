package com.amplayer.navidrome.ui.artwork

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedArtworkSingleFeatherStageTest {

    @Test
    fun `BUG-07 single feather stage eliminates bottom feather band double-alpha pulse flash across full dissolve`() {
        val featherSamples = FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS.toList() + listOf(0.5f, 0.25f, 0.75f)
        val dissolveSamples = listOf(1f, 0.95f, 0.75f, 0.5f, 0.25f, 0.05f, 0f)
        val stageAlphas = listOf(0f, 0.35f, 0.7f, 1f)

        for (stageAlpha in stageAlphas) {
            for (f in featherSamples) {
                val expected = f * stageAlpha
                // State 1: Fully frozen (live TextureView alpha = 0f, frozen overlay alpha = 1f)
                assertEquals(
                    "Frozen hold alpha must equal f*stageAlpha at f=$f, stage=$stageAlpha",
                    expected,
                    computeSingleFeatherStageEffectiveAlpha(
                        featherAlpha = f,
                        liveVisible = false,
                        frozenOverlayAlpha = 1f,
                        stageAlpha = stageAlpha,
                    ),
                    1e-6f,
                )
                // State 2: Dissolve (live TextureView alpha = 1f, frozen overlay alpha d: 1 -> 0)
                for (d in dissolveSamples) {
                    val actual = computeSingleFeatherStageEffectiveAlpha(
                        featherAlpha = f,
                        liveVisible = true,
                        frozenOverlayAlpha = d,
                        stageAlpha = stageAlpha,
                    )
                    assertEquals(
                        "Single-feather dissolve must remain strictly invariant at f=$f, d=$d, stage=$stageAlpha",
                        expected,
                        actual,
                        1e-6f,
                    )
                }
            }
        }

        // Contrast with legacy dual-feather SrcOver: f=0.5, d=1.0 spiked to 0.75 (+0.25 flash), now 0.50 (0.0 delta).
        val legacyDualFeatherMid = 0.5f + 1.0f * 0.5f * (1f - 0.5f)
        assertEquals(0.75f, legacyDualFeatherMid, 1e-6f)
        assertEquals(
            0.5f,
            computeSingleFeatherStageEffectiveAlpha(featherAlpha = 0.5f, liveVisible = true, frozenOverlayAlpha = 1f),
            1e-6f,
        )

        // Non-finite inputs sanitize safely to 0f.
        assertEquals(0f, computeSingleFeatherStageEffectiveAlpha(Float.NaN, true, 1f, 1f), 1e-6f)
        assertEquals(0f, computeSingleFeatherStageEffectiveAlpha(0.5f, true, Float.NaN, Float.NaN), 1e-6f)
    }

    @Test
    fun `BUG-07 computeFrozenOverlayDrawTransform matches TextureView trimmed center-crop matrix identically`() {
        data class Case(
            val viewW: Int,
            val viewH: Int,
            val bmpW: Int,
            val bmpH: Int,
            val videoAspectRatio: Float,
            val margins: VideoEdgeMargins,
        )

        val cases = listOf(
            Case(1080, 1498, 404, 540, 0.75f, VideoEdgeMargins(trimTopFraction = 0.04f, trimBottomFraction = 0.02f)),
            Case(1080, 1498, 540, 540, 1.0f, VideoEdgeMargins(trimTopFraction = 0.0395f, trimBottomFraction = 0f)),
            Case(1080, 1685, 304, 540, 0.5625f, VideoEdgeMargins()),
            Case(1080, 1280, 384, 384, 1.0f, VideoEdgeMargins(trimTopFraction = 0.015f, trimBottomFraction = 0.015f)),
        )
        val probeUv = listOf(0f to 0f, 0.5f to 0.5f, 1f to 1f, 0.25f to 0.75f)

        for (c in cases) {
            val w = c.viewW.toFloat()
            val h = c.viewH.toFloat()
            val tvTrim = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(
                viewWidth = c.viewW,
                viewHeight = c.viewH,
                videoAspectRatio = c.videoAspectRatio,
                margins = c.margins,
            )
            val overlay = computeFrozenOverlayDrawTransform(
                viewWidth = c.viewW,
                viewHeight = c.viewH,
                bitmapWidth = c.bmpW,
                bitmapHeight = c.bmpH,
                videoAspectRatio = c.videoAspectRatio,
                edgeMargins = c.margins,
            )
            assertEquals(tvTrim, overlay.trim)

            val points = probeUv + listOf(0f to c.margins.sanitizedTop, 1f to (1f - c.margins.sanitizedBottom))
            for ((u, v) in points) {
                val tvX = (u * w - w * 0.5f) * tvTrim.scaleX + w * 0.5f
                val tvY = (v * h - h * 0.5f) * tvTrim.scaleY + h * 0.5f + tvTrim.translateYPx
                val (ovX, ovY) = overlay.mapBitmapPoint(u * c.bmpW.toFloat(), v * c.bmpH.toFloat())
                assertEquals("X mismatch for $c at ($u,$v)", tvX, ovX, 1e-3f)
                assertEquals("Y mismatch for $c at ($u,$v)", tvY, ovY, 1e-3f)
            }
        }

        // Null videoAspectRatio falls back to bitmap aspect ratio (preserves 1:1 square inside tall stage).
        val nullRatioTransform = computeFrozenOverlayDrawTransform(
            viewWidth = 1080,
            viewHeight = 1440,
            bitmapWidth = 540,
            bitmapHeight = 540,
            videoAspectRatio = null,
        )
        assertEquals(nullRatioTransform.scaleX, nullRatioTransform.scaleY, 1e-4f)

        // Degenerate zero dimensions safely return identity.
        val zero = computeFrozenOverlayDrawTransform(0, 1440, 540, 540, 1f)
        assertEquals(1f, zero.scaleX, 1e-6f)
        assertEquals(1f, zero.scaleY, 1e-6f)
        assertEquals(0f, zero.translateX, 1e-6f)
        assertEquals(0f, zero.translateY, 1e-6f)
    }

    @Test
    fun `BUG-07 shouldInvalidateFrozenOverlayAlpha skips sub-threshold jitter and honors endpoints`() {
        assertFalse(shouldInvalidateFrozenOverlayAlpha(0f, 0f))
        assertFalse(shouldInvalidateFrozenOverlayAlpha(0.0005f, 0f))
        assertFalse(shouldInvalidateFrozenOverlayAlpha(1f, 1f))
        assertFalse(shouldInvalidateFrozenOverlayAlpha(0.500f, 0.5015f))
        assertFalse(shouldInvalidateFrozenOverlayAlpha(0.500f, 0.4985f))

        assertTrue(shouldInvalidateFrozenOverlayAlpha(0.500f, 0.5025f))
        assertTrue(shouldInvalidateFrozenOverlayAlpha(0.500f, 0.4975f))
        assertTrue(shouldInvalidateFrozenOverlayAlpha(0.0015f, 0f))
        assertTrue(shouldInvalidateFrozenOverlayAlpha(0f, 0.0015f))
        assertTrue(shouldInvalidateFrozenOverlayAlpha(0.999f, 1f))
        assertFalse(shouldInvalidateFrozenOverlayAlpha(Float.NaN, 0f))
    }

    @Test
    fun `BUG-05 resolveAlbumDetailFrozenFrameState isolates paused frame from Frame-0 poster during drag`() {
        // 1. Entering drag while live video plays, Frame-0 sync capture succeeds -> immediately shows exact paused frame.
        val dragSyncHit = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false,
            isDragging = true,
            shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true,
            shouldDecodeNow = false,
            hasFreshPausedFrame = false,
            immediateCaptured = "paused@5s",
            closingControllerFrame = "poster@0s",
            cachedHandoffFrame = null,
            pausedCurrentFrame = "stale@2s",
            firstFramePoster = "poster@0s",
        )
        assertEquals("paused@5s", dragSyncHit.activeFrozenFrame)
        assertTrue(dragSyncHit.shouldShowFrozenFrame)

        // 2. Safety fallback: drag starts while live TextureView is active, sync readback returned null ->
        //    MUST stay on paused live TextureView (shouldShowFrozenFrame == false), NEVER flash Frame-0 poster or stale capture!
        val dragSafetyFallback = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false,
            isDragging = true,
            shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true,
            shouldDecodeNow = false,
            hasFreshPausedFrame = false,
            immediateCaptured = null,
            closingControllerFrame = "poster@0s",
            cachedHandoffFrame = null,
            pausedCurrentFrame = "stale@2s",
            firstFramePoster = "poster@0s",
        )
        assertNull(dragSafetyFallback.activeFrozenFrame)
        assertFalse(dragSafetyFallback.shouldShowFrozenFrame)

        // 3. Subsequent drag frame once fresh paused capture has landed -> holds exact paused frame.
        val dragFreshHeld = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false,
            isDragging = true,
            shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true,
            shouldDecodeNow = false,
            hasFreshPausedFrame = true,
            immediateCaptured = null,
            closingControllerFrame = "paused@5s",
            cachedHandoffFrame = null,
            pausedCurrentFrame = "paused@5s",
            firstFramePoster = "poster@0s",
        )
        assertEquals("paused@5s", dragFreshHeld.activeFrozenFrame)
        assertTrue(dragFreshHeld.shouldShowFrozenFrame)

        // 4. Drag started before decoder ever rendered live -> falls back to firstFramePoster (no black flash).
        val dragBeforeLive = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false,
            isDragging = true,
            shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = false,
            shouldDecodeNow = false,
            hasFreshPausedFrame = false,
            immediateCaptured = null,
            closingControllerFrame = null,
            cachedHandoffFrame = null,
            pausedCurrentFrame = null,
            firstFramePoster = "poster@0s",
        )
        assertEquals("poster@0s", dragBeforeLive.activeFrozenFrame)
        assertTrue(dragBeforeLive.shouldShowFrozenFrame)

        // 5. Fresh OPENING keeps FIRST_FRAME poster priority.
        val freshOpening = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.FIRST_FRAME,
            isClosing = false,
            isDragging = false,
            shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = false,
            shouldDecodeNow = false,
            hasFreshPausedFrame = false,
            immediateCaptured = null,
            closingControllerFrame = null,
            cachedHandoffFrame = null,
            pausedCurrentFrame = "stale@2s",
            firstFramePoster = "poster@0s",
        )
        assertEquals("poster@0s", freshOpening.activeFrozenFrame)
        assertTrue(freshOpening.shouldShowFrozenFrame)
    }

    @Test
    fun `NEW-01 fast-open drag before TextureView commits a live frame forces non-blank poster fallback`() {
        // Decoder reported firstFrameRendered=true, but TextureView.onSurfaceTextureUpdated has not fired yet.
        val dragBeforeSurfaceCommit = resolveAlbumDetailFrozenFrameState(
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
            firstFramePoster = "poster@0s",
            hasCommittedLiveFrame = false,
            dragCaptureExhausted = false,
            decoderCurrentPositionMs = 500L,
        )
        assertEquals("poster@0s", dragBeforeSurfaceCommit.activeFrozenFrame)
        assertTrue(dragBeforeSurfaceCommit.shouldShowFrozenFrame)

        // Even while settled (not dragging), never reveal an uncommitted transparent TextureView.
        val settledBeforeSurfaceCommit = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.FIRST_FRAME,
            isClosing = false,
            isDragging = false,
            shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true,
            shouldDecodeNow = true,
            hasFreshPausedFrame = false,
            immediateCaptured = null,
            closingControllerFrame = null,
            cachedHandoffFrame = null,
            pausedCurrentFrame = null,
            firstFramePoster = "poster@0s",
            hasCommittedLiveFrame = false,
            dragCaptureExhausted = false,
            decoderCurrentPositionMs = 16L,
        )
        assertEquals("poster@0s", settledBeforeSurfaceCommit.activeFrozenFrame)
        assertTrue(settledBeforeSurfaceCommit.shouldShowFrozenFrame)
    }

    @Test
    fun `NEW-01 drag within 120ms of playback start falls back immediately while mid-playback allows bounded 1-frame defer`() {
        for (posMs in listOf(0L, 60L, DRAG_DEFER_MIN_DECODER_POSITION_MS)) {
            val earlyDrag = resolveAlbumDetailFrozenFrameState(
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
                firstFramePoster = "poster@0s",
                hasCommittedLiveFrame = true,
                dragCaptureExhausted = false,
                decoderCurrentPositionMs = posMs,
            )
            assertEquals("pos=$posMs must immediately show poster fallback", "poster@0s", earlyDrag.activeFrozenFrame)
            assertTrue("pos=$posMs must force shouldShowFrozenFrame=true", earlyDrag.shouldShowFrozenFrame)
        }

        // Above 120ms with a real committed live frame, allow Tier 2 (1-frame defer, zero Frame-0 flash).
        val midDragDefer = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false,
            isDragging = true,
            shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true,
            shouldDecodeNow = false,
            hasFreshPausedFrame = false,
            immediateCaptured = null,
            closingControllerFrame = "poster@0s",
            cachedHandoffFrame = null,
            pausedCurrentFrame = "stale@2s",
            firstFramePoster = "poster@0s",
            hasCommittedLiveFrame = true,
            dragCaptureExhausted = false,
            decoderCurrentPositionMs = DRAG_DEFER_MIN_DECODER_POSITION_MS + 1L,
        )
        assertNull(midDragDefer.activeFrozenFrame)
        assertFalse(midDragDefer.shouldShowFrozenFrame)
    }

    @Test
    fun `NEW-01 bounded 1-frame capture failure forces Tier 3 fallback priority chain and BUG-05 prefers live capture`() {
        // Tier 3 fallback priority once 1-frame async drag capture fails (dragCaptureExhausted == true):
        // pausedCurrentFrame ?: closingControllerFrame ?: cachedHandoffFrame ?: firstFramePoster
        val fallbackPaused = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false, isDragging = true, shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true, shouldDecodeNow = false, hasFreshPausedFrame = false,
            immediateCaptured = null, closingControllerFrame = "closing", cachedHandoffFrame = "handoff",
            pausedCurrentFrame = "paused", firstFramePoster = "poster@0s",
            hasCommittedLiveFrame = true, dragCaptureExhausted = true, decoderCurrentPositionMs = 4_200L,
        )
        assertEquals("paused", fallbackPaused.activeFrozenFrame)
        assertTrue(fallbackPaused.shouldShowFrozenFrame)

        val fallbackClosing = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false, isDragging = true, shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true, shouldDecodeNow = false, hasFreshPausedFrame = false,
            immediateCaptured = null, closingControllerFrame = "closing", cachedHandoffFrame = "handoff",
            pausedCurrentFrame = null, firstFramePoster = "poster@0s",
            hasCommittedLiveFrame = true, dragCaptureExhausted = true, decoderCurrentPositionMs = 4_200L,
        )
        assertEquals("closing", fallbackClosing.activeFrozenFrame)
        assertTrue(fallbackClosing.shouldShowFrozenFrame)

        val fallbackHandoff = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false, isDragging = true, shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true, shouldDecodeNow = false, hasFreshPausedFrame = false,
            immediateCaptured = null, closingControllerFrame = null, cachedHandoffFrame = "handoff",
            pausedCurrentFrame = null, firstFramePoster = "poster@0s",
            hasCommittedLiveFrame = true, dragCaptureExhausted = true, decoderCurrentPositionMs = 4_200L,
        )
        assertEquals("handoff", fallbackHandoff.activeFrozenFrame)
        assertTrue(fallbackHandoff.shouldShowFrozenFrame)

        val fallbackPoster = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false, isDragging = true, shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true, shouldDecodeNow = false, hasFreshPausedFrame = false,
            immediateCaptured = null, closingControllerFrame = null, cachedHandoffFrame = null,
            pausedCurrentFrame = null, firstFramePoster = "poster@0s",
            hasCommittedLiveFrame = true, dragCaptureExhausted = true, decoderCurrentPositionMs = 4_200L,
        )
        assertEquals("poster@0s", fallbackPoster.activeFrozenFrame)
        assertTrue(fallbackPoster.shouldShowFrozenFrame)

        // BUG-05 guard: Tier 1 live capture always beats poster even if dragCaptureExhausted was previously set.
        val tier1DirectCapture = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false, isDragging = true, shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true, shouldDecodeNow = false, hasFreshPausedFrame = false,
            immediateCaptured = "live@4.2s", closingControllerFrame = "poster@0s", cachedHandoffFrame = "handoff",
            pausedCurrentFrame = "stale@1s", firstFramePoster = "poster@0s",
            hasCommittedLiveFrame = true, dragCaptureExhausted = true, decoderCurrentPositionMs = 4_200L,
        )
        assertEquals("live@4.2s", tier1DirectCapture.activeFrozenFrame)
        assertTrue(tier1DirectCapture.shouldShowFrozenFrame)
    }

    @Test
    fun `NEW-01 multi-point live frame alpha validation rejects empty transparent buffers and accepts real video frames`() {
        assertFalse(FeatheredAnimatedArtworkView.hasNonTransparentFramePixels(384, 384) { _, _ -> 0 })
        assertFalse(
            FeatheredAnimatedArtworkView.hasNonTransparentFramePixels(384, 384) { _, _ ->
                FeatheredAnimatedArtworkView.MIN_LIVE_FRAME_SAMPLE_ALPHA - 1
            },
        )
        assertFalse(FeatheredAnimatedArtworkView.hasNonTransparentFramePixels(0, 384) { _, _ -> 255 })
        assertFalse(FeatheredAnimatedArtworkView.hasNonTransparentFramePixels(384, 0) { _, _ -> 255 })
        assertTrue(FeatheredAnimatedArtworkView.hasNonTransparentFramePixels(384, 384) { _, _ -> 255 })
        assertTrue(FeatheredAnimatedArtworkView.hasNonTransparentFramePixels(1, 1) { _, _ -> 255 })
        // Accepts frames where only center sample is opaque (e.g. letterboxed dark/translucent edge).
        assertTrue(
            FeatheredAnimatedArtworkView.hasNonTransparentFramePixels(100, 100) { x, y ->
                if (x in 45..55 && y in 45..55) 255 else 0
            },
        )

        // Detached FeatheredArtworkStageHandle defaults safely to uncommitted & null readback.
        val handle = FeatheredArtworkStageHandle()
        assertFalse(handle.hasCommittedLiveFrame)
        assertNull(handle.captureLiveFrameBitmap(MORPH_FROZEN_FRAME_MAX_DIM_PX))
    }

    @Test
    fun `BUG-02 resolveAlbumZoomSharedArtworkRect fills full containerRect on dynamic CLOSING while keeping OPENING unchanged`() {
        val containerRect = Rect(left = 100f, top = 120f, right = 900f, bottom = 1420f) // 800 x 1300 tall card
        val artworkRect = Rect(left = 200f, top = 260f, right = 800f, bottom = 860f) // 600 x 600 inner square
        val sourceBounds = Rect(left = 60f, top = 820f, right = 480f, bottom = 1240f) // 1:1 grid tile
        val frame = JellyZoomFrame(
            containerRect = containerRect,
            containerCornerRadiusPx = 48f,
            contentScale = 0.74f,
            artworkRect = artworkRect,
            artworkCornerDp = 16f,
            detailContentAlpha = 0.5f,
            topChromeAlpha = 0.5f,
            cardBackgroundAlpha = 1f,
            backdropScrimAlpha = 0.5f,
            isSharedArtworkVisible = true,
            isHeroArtworkVisible = false,
            clipContainer = true,
        )

        // Dynamic CLOSING at blend=1f must fill the FULL containerRect (zero bottom dark chin).
        val closingFull = resolveAlbumZoomSharedArtworkRect(frame, sourceBounds, 1f, JellyZoomPhase.CLOSING)
        assertEquals(containerRect, closingFull)

        // Dynamic CLOSING at blend=0.5f lerps smoothly from artworkRect -> full containerRect by smoothstep(0.5f)=0.5f.
        val closingHalf = resolveAlbumZoomSharedArtworkRect(frame, sourceBounds, 0.5f, JellyZoomPhase.CLOSING)
        val expectedHalfT = AnimatedArtworkTransitionMath.smoothstep(0.5f)
        assertEquals(artworkRect.left + (containerRect.left - artworkRect.left) * expectedHalfT, closingHalf.left, 1e-3f)
        assertEquals(artworkRect.top + (containerRect.top - artworkRect.top) * expectedHalfT, closingHalf.top, 1e-3f)
        assertEquals(artworkRect.right + (containerRect.right - artworkRect.right) * expectedHalfT, closingHalf.right, 1e-3f)
        assertEquals(artworkRect.bottom + (containerRect.bottom - artworkRect.bottom) * expectedHalfT, closingHalf.bottom, 1e-3f)

        // Dynamic OPENING stays unchanged: top-anchored square matching source aspect (800x800 at top of containerRect).
        val openingFull = resolveAlbumZoomSharedArtworkRect(frame, sourceBounds, 1f, JellyZoomPhase.OPENING)
        assertEquals(Rect(100f, 120f, 900f, 920f), openingFull)

        // Static / non-finite / non-OPENING-or-CLOSING phases return frame.artworkRect untouched.
        assertEquals(artworkRect, resolveAlbumZoomSharedArtworkRect(frame, sourceBounds, 0f, JellyZoomPhase.CLOSING))
        assertEquals(artworkRect, resolveAlbumZoomSharedArtworkRect(frame, sourceBounds, 0f, JellyZoomPhase.OPENING))
        assertEquals(artworkRect, resolveAlbumZoomSharedArtworkRect(frame, sourceBounds, Float.NaN, JellyZoomPhase.CLOSING))
        assertEquals(artworkRect, resolveAlbumZoomSharedArtworkRect(frame, sourceBounds, 1f, JellyZoomPhase.DRAGGING))
        assertEquals(artworkRect, resolveAlbumZoomSharedArtworkRect(frame, sourceBounds, 1f, JellyZoomPhase.CANCELING))
        assertEquals(artworkRect, resolveAlbumZoomSharedArtworkRect(frame, sourceBounds, 1f, JellyZoomPhase.SETTLED))
    }

    @Test
    fun `Issue 1 MTK worst-case staticCoverFallback prevents blank frame when capture exhausted and poster missing`() {
        // Cold-open MTK worst case: no firstFramePoster, no paused frame, 1-frame capture failed -> falls back to static cover (0 blank frames).
        val mtkFallback = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false, isDragging = true, shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true, shouldDecodeNow = false, hasFreshPausedFrame = false,
            immediateCaptured = null, closingControllerFrame = null, cachedHandoffFrame = null,
            pausedCurrentFrame = null, firstFramePoster = null,
            hasCommittedLiveFrame = true, dragCaptureExhausted = true, decoderCurrentPositionMs = 2_000L,
            staticCoverFallback = "static_cover",
        )
        assertEquals("static_cover", mtkFallback.activeFrozenFrame)
        assertTrue(mtkFallback.shouldShowFrozenFrame)

        // When firstFramePoster or immediateCaptured exists, staticCoverFallback is NEVER used.
        val posterBeatsStatic = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false, isDragging = true, shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true, shouldDecodeNow = false, hasFreshPausedFrame = false,
            immediateCaptured = null, closingControllerFrame = null, cachedHandoffFrame = null,
            pausedCurrentFrame = null, firstFramePoster = "poster@0s",
            hasCommittedLiveFrame = true, dragCaptureExhausted = true, decoderCurrentPositionMs = 2_000L,
            staticCoverFallback = "static_cover",
        )
        assertEquals("poster@0s", posterBeatsStatic.activeFrozenFrame)
        assertTrue(posterBeatsStatic.shouldShowFrozenFrame)

        val liveBeatsStatic = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false, isDragging = true, shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true, shouldDecodeNow = false, hasFreshPausedFrame = false,
            immediateCaptured = "live@3s", closingControllerFrame = null, cachedHandoffFrame = null,
            pausedCurrentFrame = null, firstFramePoster = null,
            hasCommittedLiveFrame = true, dragCaptureExhausted = true, decoderCurrentPositionMs = 3_000L,
            staticCoverFallback = "static_cover",
        )
        assertEquals("live@3s", liveBeatsStatic.activeFrozenFrame)
        assertTrue(liveBeatsStatic.shouldShowFrozenFrame)
    }

    @Test
    fun `Issue 4 isClosing prioritizes fresh pausedCurrentFrame over stale closingControllerFrame`() {
        val closingFresh = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = true, isDragging = false, shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true, shouldDecodeNow = false, hasFreshPausedFrame = true,
            immediateCaptured = null, closingControllerFrame = "stale_frame0_poster", cachedHandoffFrame = null,
            pausedCurrentFrame = "golden_butterfly@5s", firstFramePoster = "stale_frame0_poster",
            hasCommittedLiveFrame = true, dragCaptureExhausted = false, decoderCurrentPositionMs = 5_000L,
            staticCoverFallback = "static_cover",
        )
        assertEquals("golden_butterfly@5s", closingFresh.activeFrozenFrame)
        assertTrue(closingFresh.shouldShowFrozenFrame)
    }

    @Test
    fun `Issue 3 deferred live texture mount skips OPENING and fast-open drag then stays mounted after SETTLED`() {
        // OPENING and fast-open immediate drag/close before SETTLED never inflate AndroidView/TextureView.
        assertFalse(shouldMountAlbumDetailLiveTextureStage(hasMountedLiveTexture = false, isOpening = true, isDragging = false, isClosing = false))
        assertFalse(shouldMountAlbumDetailLiveTextureStage(hasMountedLiveTexture = false, isOpening = false, isDragging = true, isClosing = false))
        assertFalse(shouldMountAlbumDetailLiveTextureStage(hasMountedLiveTexture = false, isOpening = false, isDragging = false, isClosing = true))
        // SETTLED (or non-zoom entry) mounts live stage.
        assertTrue(shouldMountAlbumDetailLiveTextureStage(hasMountedLiveTexture = false, isOpening = false, isDragging = false, isClosing = false))
        // Once mounted, stays mounted across drag/cancel/close so SurfaceTexture stays warm.
        assertTrue(shouldMountAlbumDetailLiveTextureStage(hasMountedLiveTexture = true, isOpening = false, isDragging = true, isClosing = false))
        assertTrue(shouldMountAlbumDetailLiveTextureStage(hasMountedLiveTexture = true, isOpening = false, isDragging = false, isClosing = true))

        // Cold-open warm capture waits until handoff >= 0.25f while warm hits proceed immediately.
        assertTrue(shouldAttemptColdWarmPosterCapture(isCachedHit = true, handoffProgress = 0f))
        assertFalse(shouldAttemptColdWarmPosterCapture(isCachedHit = false, handoffProgress = 0f))
        assertFalse(shouldAttemptColdWarmPosterCapture(isCachedHit = false, handoffProgress = 0.24f))
        assertFalse(shouldAttemptColdWarmPosterCapture(isCachedHit = false, handoffProgress = Float.NaN))
        assertTrue(shouldAttemptColdWarmPosterCapture(isCachedHit = false, handoffProgress = COLD_WARM_CAPTURE_MIN_HANDOFF_PROGRESS))
        assertTrue(shouldAttemptColdWarmPosterCapture(isCachedHit = false, handoffProgress = 1f))
    }

    @Test
    fun `Issue 3 single-pass AGSL combined feather matches FEATHER_STOP_ALPHAS and guards TextureView visibility`() {
        val fracs = FeatheredAnimatedArtworkView.FEATHER_STOP_FRACTIONS
        val alphas = FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS
        for (i in fracs.indices) {
            assertEquals("Stop $i at u=${fracs[i]}", alphas[i], evalCombinedAgslFeatherAlpha(fracs[i]), 1e-4f)
            if (i + 1 < fracs.size) {
                val midU = (fracs[i] + fracs[i + 1]) * 0.5f
                val midExpected = (alphas[i] + alphas[i + 1]) * 0.5f
                assertEquals("Midpoint $i at u=$midU", midExpected, evalCombinedAgslFeatherAlpha(midU), 1e-4f)
            }
        }
        assertEquals(1f, evalCombinedAgslFeatherAlpha(-0.2f), 1e-6f)
        assertEquals(1f, evalCombinedAgslFeatherAlpha(Float.NaN), 1e-6f)
        assertEquals(0f, evalCombinedAgslFeatherAlpha(0.95f), 1e-6f)
        assertEquals(0f, evalCombinedAgslFeatherAlpha(1.2f), 1e-6f)

        // View-level anti-blank invariant: never hide TextureView unless FrozenOverlayView holds a valid bitmap.
        assertTrue(resolveEffectiveLiveTextureVisible(requestedLiveVisible = true, hasValidFrozenBitmap = false))
        assertTrue(resolveEffectiveLiveTextureVisible(requestedLiveVisible = true, hasValidFrozenBitmap = true))
        assertTrue(resolveEffectiveLiveTextureVisible(requestedLiveVisible = false, hasValidFrozenBitmap = false))
        assertFalse(resolveEffectiveLiveTextureVisible(requestedLiveVisible = false, hasValidFrozenBitmap = true))
    }

    @Test
    fun `WP-3a 5-tap rotated-cross AGSL kernel conserves energy with u-0_88 early-out and 6-20px max radius`() {
        // Max radius clamps (8f * density) into [6f, 20f] and sanitizes non-finite/non-positive density.
        assertEquals(6f, computeCombinedAgslMaxBlurRadiusPx(0.5f), 1e-4f)
        assertEquals(8f, computeCombinedAgslMaxBlurRadiusPx(1.0f), 1e-4f)
        assertEquals(16f, computeCombinedAgslMaxBlurRadiusPx(2.0f), 1e-4f)
        assertEquals(20f, computeCombinedAgslMaxBlurRadiusPx(3.0f), 1e-4f)
        assertEquals(20f, computeCombinedAgslMaxBlurRadiusPx(4.0f), 1e-4f)
        assertEquals(8f, computeCombinedAgslMaxBlurRadiusPx(0f), 1e-4f)
        assertEquals(8f, computeCombinedAgslMaxBlurRadiusPx(Float.NaN), 1e-4f)

        // Shader uses 5-tap rotated cross (0.36 center + 4 * 0.16 diagonals = 1.00) and early-outs at u >= 0.88.
        val agsl = PROGRESSIVE_BOTTOM_BLUR_AND_FEATHER_AGSL
        assertTrue("Shader must short-circuit blur taps at u >= 0.88", agsl.contains("u >= 0.88"))
        assertTrue("Shader must use 0.7071 rotated cross offset", agsl.contains("float d = r * 0.7071;"))
        assertTrue("Shader center tap weight must be 0.36", agsl.contains("content.eval(coord) * 0.36"))
        val diagWeightCount = Regex("""\* 0\.16;""").findAll(agsl).count()
        assertEquals("Shader must have exactly 4 diagonal taps weighted 0.16", 4, diagWeightCount)
        assertEquals(1.0f, 0.36f + 4 * 0.16f, 1e-6f)
        assertFalse("Legacy 9-tap center weight 0.20 must be removed", agsl.contains("* 0.20;"))
        assertFalse("Legacy 9-tap axial weight 0.12 must be removed", agsl.contains("* 0.12;"))
        assertFalse("Legacy 9-tap diagonal weight 0.08 must be removed", agsl.contains("* 0.08;"))
        // Feather alpha at u=0.88 stays continuous with the 8-stop curve (< 0.08, already >94% covered by melt).
        assertEquals(0.0714f, evalCombinedAgslFeatherAlpha(AGSL_BLUR_SKIP_FEATHER_U), 1e-4f)
    }

    @Test
    fun `BUG-B explicit update lambda refreshes frozenOverlayView across firstFramePoster to null to pausedCurrentFrame`() {
        // Lock the root cause of BUG-B: Kotlin local function references ignore captured locals in equals(),
        // whereas explicit inline update lambdas (capturing the current bitmap) never falsely compare equal.
        fun makeLocalRef(capturedBitmap: String?): (MutableList<String?>) -> Unit {
            fun bindView(sink: MutableList<String?>) {
                sink.add(capturedBitmap)
            }
            return ::bindView
        }
        fun makeExplicitUpdater(capturedBitmap: String?): (MutableList<String?>) -> Unit = { sink ->
            sink.add(capturedBitmap)
        }
        assertEquals(
            "Local ::bindView references falsely compare equal even with different captured bitmaps",
            makeLocalRef("firstFramePoster"),
            makeLocalRef("pausedCurrentFrame"),
        )
        val u1 = makeExplicitUpdater("firstFramePoster")
        val u2 = makeExplicitUpdater(null)
        val u3 = makeExplicitUpdater("pausedCurrentFrame")
        assertFalse(u1 == u2)
        assertFalse(u1 == u3)
        assertFalse(u2 == u3)

        // Simulate Compose AndroidView.update execution across full lifecycle:
        // firstFramePoster (OPENING/initial) -> null (SETTLED live) -> pausedCurrentFrame (DRAG/CANCEL rebound).
        val recordedBitmaps = mutableListOf<String?>()
        var lastUpdater: ((MutableList<String?>) -> Unit)? = null
        fun composeUpdateIfChanged(next: (MutableList<String?>) -> Unit) {
            if (lastUpdater != next) {
                lastUpdater = next
                next(recordedBitmaps)
            }
        }
        composeUpdateIfChanged(u1)
        composeUpdateIfChanged(u2)
        composeUpdateIfChanged(u3)
        assertEquals(listOf("firstFramePoster", null, "pausedCurrentFrame"), recordedBitmaps)

        // Stage binding snapshot mirrors factory + update across the exact BUG-B transition sequence.
        val isValid: (String) -> Boolean = { it.isNotEmpty() }
        val step1Poster = resolveFeatheredArtworkStageUpdate(
            frozenBitmap = "firstFramePoster", isFrozenBitmapValid = isValid,
            requestedLiveVisible = false, requestedFrozenOverlayAlpha = 1f, renderEffectEnabled = true,
        )
        assertEquals("firstFramePoster", step1Poster.frozenBitmap)
        assertFalse(step1Poster.liveTextureVisible)
        assertEquals(1f, step1Poster.frozenOverlayAlpha, 1e-6f)

        val step2LiveSettled = resolveFeatheredArtworkStageUpdate(
            frozenBitmap = null, isFrozenBitmapValid = isValid,
            requestedLiveVisible = true, requestedFrozenOverlayAlpha = 0f, renderEffectEnabled = true,
        )
        assertNull(step2LiveSettled.frozenBitmap)
        assertTrue(step2LiveSettled.liveTextureVisible)
        assertEquals(0f, step2LiveSettled.frozenOverlayAlpha, 1e-6f)

        val step3PausedDrag = resolveFeatheredArtworkStageUpdate(
            frozenBitmap = "pausedCurrentFrame", isFrozenBitmapValid = isValid,
            requestedLiveVisible = false, requestedFrozenOverlayAlpha = 1f, renderEffectEnabled = true,
        )
        assertEquals("pausedCurrentFrame", step3PausedDrag.frozenBitmap)
        assertFalse(step3PausedDrag.liveTextureVisible)
        assertEquals(1f, step3PausedDrag.frozenOverlayAlpha, 1e-6f)

        val step4ReboundDissolve = resolveFeatheredArtworkStageUpdate(
            frozenBitmap = "pausedCurrentFrame", isFrozenBitmapValid = isValid,
            requestedLiveVisible = true, requestedFrozenOverlayAlpha = 0.5f, renderEffectEnabled = true,
        )
        assertEquals("pausedCurrentFrame", step4ReboundDissolve.frozenBitmap)
        assertTrue(step4ReboundDissolve.liveTextureVisible)
        assertEquals(0.5f, step4ReboundDissolve.frozenOverlayAlpha, 1e-6f)

        val step5ClosingDetached = resolveFeatheredArtworkStageUpdate(
            frozenBitmap = "pausedCurrentFrame", isFrozenBitmapValid = isValid,
            requestedLiveVisible = false, requestedFrozenOverlayAlpha = 1f, renderEffectEnabled = false,
        )
        assertFalse(step5ClosingDetached.renderEffectEnabled)
        assertTrue(step5ClosingDetached.stageDrawSuppressed)
    }

    @Test
    fun `WP-3a Layer B detaches AGSL RenderEffect and skips draw only when CLOSING is owned by Layer C or off-screen`() {
        // Non-closing phases (OPENING / SETTLED / DRAGGING / CANCELING) never detach RenderEffect.
        assertFalse(shouldDisableAlbumDetailStageRenderEffect(isClosing = false, isBackingSuppressed = false, hasClosingControllerFrame = false, stageClearedOffScreen = false))
        assertFalse(shouldDisableAlbumDetailStageRenderEffect(isClosing = false, isBackingSuppressed = true, hasClosingControllerFrame = true, stageClearedOffScreen = true))

        // CLOSING with Layer C owning frozen frame or off-screen stage detaches RenderEffect + skips draw.
        assertTrue(shouldDisableAlbumDetailStageRenderEffect(isClosing = true, isBackingSuppressed = true, hasClosingControllerFrame = false, stageClearedOffScreen = false))
        assertTrue(shouldDisableAlbumDetailStageRenderEffect(isClosing = true, isBackingSuppressed = false, hasClosingControllerFrame = true, stageClearedOffScreen = false))
        assertTrue(shouldDisableAlbumDetailStageRenderEffect(isClosing = true, isBackingSuppressed = false, hasClosingControllerFrame = false, stageClearedOffScreen = true))

        // CLOSING where Layer B itself must remain visible (no Layer C frame, not suppressed, on-screen) preserves RenderEffect.
        assertFalse(shouldDisableAlbumDetailStageRenderEffect(isClosing = true, isBackingSuppressed = false, hasClosingControllerFrame = false, stageClearedOffScreen = false))
    }

    @Test
    fun `B1-a direct opaque stage detaches AGSL RenderEffect, sets opaque TextureView, skips saveLayer, and rebuilds gradient on theme or height changes`() {
        val backingArgb = 0xFF1E2F4A.toInt()
        val darkMode = resolveFeatheredStageRenderMode(
            directOpaqueBackingArgb = backingArgb, renderEffectEnabled = true,
            featherBottomFraction = FeatheredAnimatedArtworkView.DEFAULT_FEATHER_BOTTOM_FRACTION, supportsAgsl = true,
        )
        assertTrue(darkMode.directOpaque)
        assertTrue(darkMode.textureOpaque)
        assertFalse("AlbumDetail direct opaque stage must NOT attach full-stage AGSL RenderEffect", darkMode.attachAgslEffect)
        assertFalse("AlbumDetail direct opaque stage must use ZERO canvas.saveLayer", darkMode.useSaveLayerDstIn)
        assertTrue(darkMode.paintInverseFeatherOverlay)

        // Zero feather disables inverse overlay while staying direct opaque
        val noFeather = resolveFeatheredStageRenderMode(backingArgb, renderEffectEnabled = true, featherBottomFraction = 0f, supportsAgsl = true)
        assertTrue(noFeather.directOpaque && noFeather.textureOpaque)
        assertFalse(noFeather.paintInverseFeatherOverlay)

        // NowPlaying (directOpaqueBackingArgb == null) preserves AGSL RenderEffect + non-opaque TextureView
        val nowPlayingAgsl = resolveFeatheredStageRenderMode(
            directOpaqueBackingArgb = null, renderEffectEnabled = true,
            featherBottomFraction = 0.22f, supportsAgsl = true,
        )
        assertFalse(nowPlayingAgsl.directOpaque)
        assertFalse(nowPlayingAgsl.textureOpaque)
        assertTrue(nowPlayingAgsl.attachAgslEffect)
        assertFalse(nowPlayingAgsl.useSaveLayerDstIn)
        assertFalse(nowPlayingAgsl.paintInverseFeatherOverlay)

        // Pre-API-33 NowPlaying falls back cleanly to saveLayer DST_IN
        val nowPlayingLegacy = resolveFeatheredStageRenderMode(
            directOpaqueBackingArgb = null, renderEffectEnabled = true,
            featherBottomFraction = 0.22f, supportsAgsl = false,
        )
        assertFalse(nowPlayingLegacy.directOpaque || nowPlayingLegacy.attachAgslEffect)
        assertTrue(nowPlayingLegacy.useSaveLayerDstIn)

        // Cached inverse-feather LinearGradient invalidates on height, feather fraction, or backing color / theme changes
        val lightThemeBacking = 0xFF3E4A5C.toInt()
        assertFalse(shouldRebuildInverseFeatherShader(1404, 0.26f, backingArgb, 1404, 0.26f, backingArgb))
        assertTrue("Backing color / theme change must rebuild shader", shouldRebuildInverseFeatherShader(1404, 0.26f, backingArgb, 1404, 0.26f, lightThemeBacking))
        assertTrue("Initial null cached backing must build shader", shouldRebuildInverseFeatherShader(-1, -1f, null, 1404, 0.26f, backingArgb))
        assertTrue("Viewport height change must rebuild shader", shouldRebuildInverseFeatherShader(1404, 0.26f, backingArgb, 1480, 0.26f, backingArgb))
        assertTrue("Feather fraction change must rebuild shader", shouldRebuildInverseFeatherShader(1404, 0.26f, backingArgb, 1404, 0.22f, backingArgb))

        // Mathematical equivalence: SRC_OVER inverse-feather backing over opaque live video equals DST_IN feathered video over backing
        val stops = com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler.buildInverseFeatherBackingStopColors(backingArgb)
        val alphas = FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS
        val videoChannel = 200f
        val backingChannel = (backingArgb and 0xFF).toFloat()
        for (i in alphas.indices) {
            val invA = ((stops[i] ushr 24) and 0xFF) / 255f
            val directOpaqueOut = invA * backingChannel + (1f - invA) * videoChannel
            val dstInOut = alphas[i] * videoChannel + (1f - alphas[i]) * backingChannel
            assertEquals("Direct opaque SRC_OVER must match DST_IN over backing at stop $i", dstInOut, directOpaqueOut, 1.0f)
        }
    }

    @Test
    fun `Finding 3 shouldPauseAlbumDecoderOnPreTransitionCapture never pauses decoder when resolved frame is null`() {
        assertTrue(shouldPauseAlbumDecoderOnPreTransitionCapture(canCaptureLive = true, hasResolvedFrame = true))
        assertFalse(
            "Must NOT pause decoder when capture and all fallbacks are null (prevents stuck-paused decoder on cancel)",
            shouldPauseAlbumDecoderOnPreTransitionCapture(canCaptureLive = true, hasResolvedFrame = false),
        )
        assertFalse(shouldPauseAlbumDecoderOnPreTransitionCapture(canCaptureLive = false, hasResolvedFrame = true))
        assertFalse(shouldPauseAlbumDecoderOnPreTransitionCapture(canCaptureLive = false, hasResolvedFrame = false))
    }

    @Test
    fun `shouldSkipLiveTextureDrawForBackdropRecording skips TextureView only during backdrop recording in direct opaque AlbumDetail mode`() {
        val backingArgb = 0xFF1F2B3A.toInt()
        // AlbumDetail during activeGlassBackdrop recording -> skip AndroidView(TextureView) and draw static fallback
        assertTrue(shouldSkipLiveTextureDrawForBackdropRecording(isRecordingBackdrop = true, directOpaqueBackingArgb = backingArgb))
        // Normal screen rendering -> draw live 24fps TextureView untouched
        assertFalse(shouldSkipLiveTextureDrawForBackdropRecording(isRecordingBackdrop = false, directOpaqueBackingArgb = backingArgb))
        // NowPlaying (directOpaqueBackingArgb == null) -> 0 impact
        assertFalse(shouldSkipLiveTextureDrawForBackdropRecording(isRecordingBackdrop = true, directOpaqueBackingArgb = null))
        assertFalse(shouldSkipLiveTextureDrawForBackdropRecording(isRecordingBackdrop = false, directOpaqueBackingArgb = null))
    }

    @Test
    fun `AnimatedArtworkTextureLayer intercepts backdrop recording outside graphicsLayer and never blocks alpha=0 surface creation`() {
        val candidates = listOf(
            java.io.File("src/main/kotlin/com/amplayer/navidrome/ui/artwork/FeatheredAnimatedArtworkView.kt"),
            java.io.File("app/src/main/kotlin/com/amplayer/navidrome/ui/artwork/FeatheredAnimatedArtworkView.kt"),
        )
        val source = candidates.firstOrNull { it.isFile }?.readText()
            ?: error("Could not locate FeatheredAnimatedArtworkView.kt")
        val layerBody = source.substringAfter("internal fun AnimatedArtworkTextureLayer(")
            .substringBefore("internal fun AnimatedArtworkTopStatusBarScrim(")
        val interceptIdx = layerBody.indexOf(".then(backdropInterceptModifier)")
        val graphicsLayerIdx = layerBody.indexOf(".graphicsLayer { alpha = alphaProvider()")
        assertTrue("backdropInterceptModifier must sit BEFORE .graphicsLayer { alpha }", interceptIdx in 0 until graphicsLayerIdx)
        assertFalse("Must NOT skip drawContent() at alpha <= 0.001f (deadlocks TextureView surface creation)", layerBody.contains("a <= 0.001f"))
        assertFalse("Must NOT mutate host.alpha (ViewGroup skips TextureView.draw at alpha=0)", layerBody.contains("host.alpha"))
        val fallbackBody = source.substringAfter("private fun DrawScope.drawBackdropStaticArtworkFallback(")
            .substringBefore("internal fun AnimatedArtworkTextureLayer(")
        val translateIdx = fallbackBody.indexOf("translate(top = t.translateYPx)")
        val scaleIdx = fallbackBody.indexOf("scale(t.scaleX, t.scaleY")
        assertTrue("translate must precede scale in withTransform (T * S matching postTranslate)", translateIdx in 0 until scaleIdx)
    }
}
