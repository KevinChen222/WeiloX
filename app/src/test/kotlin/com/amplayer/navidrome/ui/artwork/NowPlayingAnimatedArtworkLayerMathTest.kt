package com.amplayer.navidrome.ui.artwork

import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.miniplayer.MiniPlayerMorphDirection
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDecoderState
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy
import com.amplayer.navidrome.ui.resolveFullWindowViewportAspect
import com.amplayer.navidrome.ui.shouldClaimNowPlayingArtworkOcclusion
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingAnimatedArtworkLayerMathTest {

    @Test
    fun `shouldCaptureLiveTextureSynchronously strictly forbids sync GPU readback on sub-view entry and flight`() {
        // Sub-view entry must NEVER trigger synchronous TextureView.getBitmap(), even with live decoder & no retained frame.
        assertFalse(
            shouldCaptureLiveTextureSynchronously(
                isMorphSettled = true,
                shouldRenderDynamicLayer = true,
                enteringPause = false,
                enteringSubView = true,
                isSubViewBlocking = true,
                justLostLiveDecoder = false,
                isDecoderFirstFrameLive = true,
                wasDecoderLive = true,
                hasRetainedFrame = false,
            ),
        )
        assertFalse(
            shouldCaptureLiveTextureSynchronously(
                isMorphSettled = true,
                shouldRenderDynamicLayer = true,
                enteringPause = false,
                enteringSubView = false,
                isSubViewBlocking = true,
                justLostLiveDecoder = true,
                isDecoderFirstFrameLive = false,
                wasDecoderLive = true,
                hasRetainedFrame = false,
            ),
        )
        assertFalse(
            shouldCaptureLiveTextureSynchronously(
                isMorphSettled = true,
                shouldRenderDynamicLayer = true,
                enteringPause = true,
                enteringSubView = true,
                isSubViewBlocking = true,
                justLostLiveDecoder = true,
                isDecoderFirstFrameLive = true,
                wasDecoderLive = true,
                hasRetainedFrame = false,
            ),
        )

        // Pause in resting Controls still captures the live frame when settled and visible.
        assertTrue(
            shouldCaptureLiveTextureSynchronously(
                isMorphSettled = true,
                shouldRenderDynamicLayer = true,
                enteringPause = true,
                enteringSubView = false,
                isSubViewBlocking = false,
                justLostLiveDecoder = false,
                isDecoderFirstFrameLive = true,
                wasDecoderLive = true,
                hasRetainedFrame = true,
            ),
        )

        // Unsettled expand morph or hidden dynamic layer never runs sync capture.
        assertFalse(
            shouldCaptureLiveTextureSynchronously(
                isMorphSettled = false,
                shouldRenderDynamicLayer = true,
                enteringPause = true,
                enteringSubView = false,
                isSubViewBlocking = false,
                justLostLiveDecoder = true,
                isDecoderFirstFrameLive = true,
                wasDecoderLive = true,
                hasRetainedFrame = false,
            ),
        )
        assertFalse(
            shouldCaptureLiveTextureSynchronously(
                isMorphSettled = true,
                shouldRenderDynamicLayer = false,
                enteringPause = true,
                enteringSubView = false,
                isSubViewBlocking = false,
                justLostLiveDecoder = true,
                isDecoderFirstFrameLive = true,
                wasDecoderLive = true,
                hasRetainedFrame = false,
            ),
        )

        // Unexpected decoder loss in resting Controls captures only when no frame is retained.
        assertTrue(
            shouldCaptureLiveTextureSynchronously(
                isMorphSettled = true,
                shouldRenderDynamicLayer = true,
                enteringPause = false,
                enteringSubView = false,
                isSubViewBlocking = false,
                justLostLiveDecoder = true,
                isDecoderFirstFrameLive = false,
                wasDecoderLive = true,
                hasRetainedFrame = false,
            ),
        )
        assertFalse(
            shouldCaptureLiveTextureSynchronously(
                isMorphSettled = true,
                shouldRenderDynamicLayer = true,
                enteringPause = false,
                enteringSubView = false,
                isSubViewBlocking = false,
                justLostLiveDecoder = true,
                isDecoderFirstFrameLive = false,
                wasDecoderLive = true,
                hasRetainedFrame = true,
            ),
        )
    }

    @Test
    fun `computeFrozenToLiveOverlayAlpha supports 90ms D4_2 cross-dissolve without transparency dip`() {
        assertEquals(90, FROZEN_TO_LIVE_DISSOLVE_DURATION_MS)

        // While frozen fallback is active, overlay stays at full dynamicArtworkAlpha regardless of dissolveProgress.
        assertEquals(1f, computeFrozenToLiveOverlayAlpha(true, 0f, 1f, false), 1e-5f)
        assertEquals(0.6f, computeFrozenToLiveOverlayAlpha(true, 0f, 0.6f, false), 1e-5f)

        // Once live TextureView takes over underneath, frozen overlay dissolves smoothly 1 -> 0.
        assertEquals(1f, computeFrozenToLiveOverlayAlpha(false, 1f, 1f, false), 1e-5f)
        assertEquals(0.5f, computeFrozenToLiveOverlayAlpha(false, 0.5f, 1f, false), 1e-5f)
        assertEquals(0f, computeFrozenToLiveOverlayAlpha(false, 0f, 1f, false), 1e-5f)

        // Sub-view morph hides resting frozen overlay atomically.
        assertEquals(0f, computeFrozenToLiveOverlayAlpha(true, 1f, 1f, true), 1e-5f)
        assertEquals(0f, computeFrozenToLiveOverlayAlpha(false, 0.5f, 1f, true), 1e-5f)

        // Non-finite inputs are safely sanitized.
        assertEquals(0f, computeFrozenToLiveOverlayAlpha(false, Float.NaN, 1f, false), 1e-5f)
        assertEquals(0f, computeFrozenToLiveOverlayAlpha(true, 1f, Float.NaN, false), 1e-5f)
    }

    @Test
    fun `feathered frozen frame shader matrix is algebraically identical to FeatheredAnimatedArtworkView center-crop`() {
        data class Case(
            val viewW: Int,
            val viewH: Int,
            val bmpW: Int,
            val bmpH: Int,
            val videoAspectRatio: Float,
            val margins: VideoEdgeMargins,
        )

        val cases = listOf(
            // Galaxy S24+ NowPlaying 3:4 stage with rounded 404x540 poster bitmap + asymmetric baked bars
            Case(1080, 1498, 404, 540, 0.75f, VideoEdgeMargins(trimTopFraction = 0.04f, trimBottomFraction = 0.02f)),
            // 1:1 square animated cover with top Polaroid strip
            Case(1080, 1498, 540, 540, 1.0f, VideoEdgeMargins(trimTopFraction = 0.0395f, trimBottomFraction = 0f)),
            // 9:16 tall cover filling 0.72 stageFraction with zero baked margins
            Case(1080, 1685, 304, 540, 0.5625f, VideoEdgeMargins()),
        )

        val sampleUv = listOf(
            0f to 0f,
            0.5f to 0.5f,
            1f to 1f,
            0.25f to 0.75f,
        )

        for (c in cases) {
            val w = c.viewW.toFloat()
            val h = c.viewH.toFloat()
            // FeatheredAnimatedArtworkView.applyCenterCropTransform:
            // setScale(trim.scaleX, trim.scaleY, W/2, H/2) + postTranslate(0, trim.translateYPx)
            val tvTrim = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(
                viewWidth = c.viewW,
                viewHeight = c.viewH,
                videoAspectRatio = c.videoAspectRatio,
                margins = c.margins,
            )
            // AnimatedArtworkFeatheredFrozenFrame ComposeShader BitmapShader localMatrix:
            // setScale(W / bmpW, H / bmpH) -> postScale(trim.scaleX, trim.scaleY, W/2, H/2) -> postTranslate(0, trim.translateYPx)
            val shaderScaleX = (w / c.bmpW.toFloat()) * tvTrim.scaleX
            val shaderScaleY = (h / c.bmpH.toFloat()) * tvTrim.scaleY
            val shaderTx = w * 0.5f * (1f - tvTrim.scaleX)
            val shaderTy = h * 0.5f * (1f - tvTrim.scaleY) + tvTrim.translateYPx

            val probePoints = sampleUv + listOf(
                0f to c.margins.sanitizedTop,
                1f to (1f - c.margins.sanitizedBottom),
            )
            for ((u, v) in probePoints) {
                // TextureView maps normalized surface coord (u*W, v*H)
                val tvX = (u * w - w * 0.5f) * tvTrim.scaleX + w * 0.5f
                val tvY = (v * h - h * 0.5f) * tvTrim.scaleY + h * 0.5f + tvTrim.translateYPx
                // BitmapShader maps bitmap pixel coord (u*bmpW, v*bmpH)
                val ffX = (u * c.bmpW.toFloat()) * shaderScaleX + shaderTx
                val ffY = (v * c.bmpH.toFloat()) * shaderScaleY + shaderTy
                assertEquals("X must match to <1e-3px for $c at ($u,$v)", tvX, ffX, 1e-3f)
                assertEquals("Y must match to <1e-3px for $c at ($u,$v)", tvY, ffY, 1e-3f)
            }

            // Trimmed content edges must strictly cover the viewport (0 exposed baked bars)
            val topEdgeY = (c.margins.sanitizedTop * c.bmpH.toFloat()) * shaderScaleY + shaderTy
            val bottomEdgeY = ((1f - c.margins.sanitizedBottom) * c.bmpH.toFloat()) * shaderScaleY + shaderTy
            assertTrue("Top trimmed edge ($topEdgeY) must sit at/above y=0", topEdgeY <= 1e-3f)
            assertTrue("Bottom trimmed edge ($bottomEdgeY) must sit at/below H=$h", bottomEdgeY >= h - 1e-3f)
        }

        // Verify explicit videoAspectRatio avoids integer-rounded poster bmpRatio drift (404/540 vs 0.75)
        val exactTrim = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(1080, 1498, 0.75f, VideoEdgeMargins())
        val driftedTrim = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(1080, 1498, 404f / 540f, VideoEdgeMargins())
        assertTrue(
            "Explicit videoAspectRatio must avoid rounded poster ratio drift",
            abs(exactTrim.scaleX - driftedTrim.scaleX) > 1e-3f,
        )
        assertEquals(exactTrim.scaleX to exactTrim.scaleY, FeatheredAnimatedArtworkView.computeCenterCropScale(1080, 1498, 0.75f))
    }

    @Test
    fun `resolveFullWindowViewportAspect prefers full window pixels including system bars over screenDp`() {
        // Galaxy S24+ edge-to-edge full window (1080x2340) vs system-bar-excluded config (360x728dp)
        val fullWindow = resolveFullWindowViewportAspect(
            rootViewWidthPx = 1080,
            rootViewHeightPx = 2340,
            displayWidthPx = 1080,
            displayHeightPx = 2340,
            fallbackScreenWidthDp = 360,
            fallbackScreenHeightDp = 728,
        )
        assertEquals(1080f / 2340f, fullWindow, 1e-5f)

        // Pre-layout (rootView == 0x0) falls back to displayMetrics pixels before configuration dp
        val fromDisplayMetrics = resolveFullWindowViewportAspect(
            rootViewWidthPx = 0,
            rootViewHeightPx = 0,
            displayWidthPx = 1080,
            displayHeightPx = 2340,
            fallbackScreenWidthDp = 360,
            fallbackScreenHeightDp = 728,
        )
        assertEquals(1080f / 2340f, fromDisplayMetrics, 1e-5f)

        // Split-screen small window uses exact rootView bounds (not full displayMetrics)
        val splitWindow = resolveFullWindowViewportAspect(
            rootViewWidthPx = 1080,
            rootViewHeightPx = 1100,
            displayWidthPx = 1080,
            displayHeightPx = 2340,
            fallbackScreenWidthDp = 360,
            fallbackScreenHeightDp = 360,
        )
        assertEquals(1080f / 1100f, splitWindow, 1e-5f)

        // Degenerate zero dimensions fall back to safe default 0.45f
        assertEquals(0.45f, resolveFullWindowViewportAspect(0, 0, 0, 0, 0, 0), 1e-5f)
    }

    @Test
    fun `shouldRecordNowPlayingWarmArtwork backfills legacy cache missing videoAspectRatio and decoder ratio enriches matching album only`() {
        // Legacy warm hit with poster + edgeSample but missing videoAspectRatio must backfill when live decoded ratio arrives
        assertTrue(
            shouldRecordNowPlayingWarmArtwork(
                warmRecordedForKey = false,
                isCachedHit = true,
                hasCachedPoster = true,
                hasEdgeSample = true,
                warmVideoAspectRatio = null,
                liveVideoAspectRatio = 0.75f,
            ),
        )
        // Already has persisted videoAspectRatio -> no redundant warm write
        assertFalse(
            shouldRecordNowPlayingWarmArtwork(
                warmRecordedForKey = false,
                isCachedHit = true,
                hasCachedPoster = true,
                hasEdgeSample = true,
                warmVideoAspectRatio = 0.75f,
                liveVideoAspectRatio = 0.75f,
            ),
        )
        // Already recorded for this key -> never repeats
        assertFalse(
            shouldRecordNowPlayingWarmArtwork(
                warmRecordedForKey = true,
                isCachedHit = false,
                hasCachedPoster = false,
                hasEdgeSample = false,
                warmVideoAspectRatio = null,
                liveVideoAspectRatio = 0.75f,
            ),
        )

        // Decoder ratio matches exact :player or :album requestKey only, rejects errors & other albums
        val albumKey = "plugin:demo@1:alb_42"
        assertEquals(
            0.7481f,
            resolveDecoderVideoAspectRatioForAlbum(
                AnimatedArtworkDecoderState(
                    owner = AnimatedArtworkOwner.PLAYER,
                    requestKey = "$albumKey:player",
                    videoAspectRatio = 0.7481f,
                ),
                albumKey,
            )!!,
            1e-5f,
        )
        assertEquals(
            0.75f,
            resolveDecoderVideoAspectRatioForAlbum(
                AnimatedArtworkDecoderState(
                    owner = AnimatedArtworkOwner.ALBUM,
                    requestKey = "$albumKey:album",
                    videoAspectRatio = 0.75f,
                ),
                albumKey,
            )!!,
            1e-5f,
        )
        assertNull(
            resolveDecoderVideoAspectRatioForAlbum(
                AnimatedArtworkDecoderState(
                    owner = AnimatedArtworkOwner.PLAYER,
                    requestKey = "$albumKey:player",
                    videoAspectRatio = 0.75f,
                    hasError = true,
                ),
                albumKey,
            ),
        )
        assertNull(
            resolveDecoderVideoAspectRatioForAlbum(
                AnimatedArtworkDecoderState(
                    owner = AnimatedArtworkOwner.PLAYER,
                    requestKey = "plugin:demo@1:alb_420:player",
                    videoAspectRatio = 0.75f,
                ),
                albumKey,
            ),
        )
        assertNull(
            resolveDecoderVideoAspectRatioForAlbum(
                AnimatedArtworkDecoderState(
                    owner = AnimatedArtworkOwner.PLAYER,
                    requestKey = "$albumKey:player",
                    videoAspectRatio = Float.NaN,
                ),
                albumKey,
            ),
        )
    }

    @Test
    fun `shouldClaimNowPlayingArtworkOcclusion holds true across full collapse flight past p = 0_50f until landing`() {
        // Frame 0 expand, active expand, settled rest, collapse start, and mid-collapse past p = 0.50f
        // all hold occlusion while isVisible == true so videoPool.releaseOwner(PLAYER) never blocks mid-flight.
        assertTrue(shouldClaimNowPlayingArtworkOcclusion(isVisible = true))
        assertTrue(
            shouldClaimNowPlayingArtworkOcclusion(
                isVisible = true,
                isExpanded = false,
                morphDirection = MiniPlayerMorphDirection.EXPANDING,
            ),
        )
        assertTrue(
            shouldClaimNowPlayingArtworkOcclusion(
                isVisible = true,
                isExpanded = true,
                morphDirection = MiniPlayerMorphDirection.COLLAPSING,
            ),
        )
        assertTrue(
            shouldClaimNowPlayingArtworkOcclusion(
                isVisible = true,
                isExpanded = false,
                morphDirection = MiniPlayerMorphDirection.COLLAPSING,
            ),
        )
        // Releases strictly once finalizeCollapseHandoff() sets isVisible = false.
        assertFalse(shouldClaimNowPlayingArtworkOcclusion(isVisible = false))
        assertFalse(
            shouldClaimNowPlayingArtworkOcclusion(
                isVisible = false,
                isExpanded = false,
                morphDirection = MiniPlayerMorphDirection.COLLAPSING,
            ),
        )
        assertFalse(
            shouldClaimNowPlayingArtworkOcclusion(
                isVisible = false,
                isExpanded = true,
                morphDirection = MiniPlayerMorphDirection.EXPANDING,
            ),
        )
    }

    @Test
    fun `resolveNowPlayingAnimatedArtworkLifecycle pauses non-blockingly on collapse start and stays invariant across p = 0_50f`() {
        // 1. Frame 0 of programmatic expand: claims overlay occlusion without prematurely decoding before expand spring commits
        val frame0Expand = resolveNowPlayingAnimatedArtworkLifecycle(
            isExpanded = false,
            isMorphSettled = false,
            isSheetVisible = true,
            morphDirection = MiniPlayerMorphDirection.EXPANDING,
        )
        assertTrue(frame0Expand.claimNowPlayingExpanded)
        assertFalse(frame0Expand.isArtworkSurfaceVisible)
        assertFalse(frame0Expand.isCollapsing)
        assertFalse(frame0Expand.pageTransitionSettled)

        // 2. Settled expanded resting Controls: active decoding, not collapsing
        val settled = resolveNowPlayingAnimatedArtworkLifecycle(
            isExpanded = true,
            isMorphSettled = true,
            isSheetVisible = true,
            morphDirection = MiniPlayerMorphDirection.EXPANDING,
        )
        assertTrue(settled.claimNowPlayingExpanded)
        assertTrue(settled.isArtworkSurfaceVisible)
        assertFalse(settled.isCollapsing)
        assertTrue(settled.pageTransitionSettled)
        assertTrue(settled.preserveActivePlaybackDuringTransition)

        // 3. Collapse start (p = 0.99, isExpanded still true, isMorphSettled = false, COLLAPSING):
        //    marks isCollapsing = true (routes isExiting = true -> lightweight videoPool.pauseOwner)
        //    while keeping claimNowPlayingExpanded & isArtworkSurfaceVisible = true.
        val collapseStart = resolveNowPlayingAnimatedArtworkLifecycle(
            isExpanded = true,
            isMorphSettled = false,
            isSheetVisible = true,
            morphDirection = MiniPlayerMorphDirection.COLLAPSING,
        )
        assertTrue(collapseStart.claimNowPlayingExpanded)
        assertTrue(collapseStart.isArtworkSurfaceVisible)
        assertTrue(collapseStart.isCollapsing)
        assertFalse(collapseStart.pageTransitionSettled)
        assertTrue(collapseStart.preserveActivePlaybackDuringTransition)

        // 4. Mid-collapse crossing p = 0.50f (isExpanded flips true -> false while still COLLAPSING):
        //    policy MUST remain bit-for-bit identical so zero LaunchedEffects / releaseOwner fire mid-flight!
        val midCollapseBelowHalf = resolveNowPlayingAnimatedArtworkLifecycle(
            isExpanded = false,
            isMorphSettled = false,
            isSheetVisible = true,
            morphDirection = MiniPlayerMorphDirection.COLLAPSING,
        )
        assertEquals(collapseStart, midCollapseBelowHalf)

        // 5. Interactive drag-down cancelled and flung back up (morphDirection flips COLLAPSING -> EXPANDING):
        //    clears isCollapsing immediately so warm decoder resumes in < 1ms without cold re-prepare.
        val dragCancelReExpand = resolveNowPlayingAnimatedArtworkLifecycle(
            isExpanded = true,
            isMorphSettled = false,
            isSheetVisible = true,
            morphDirection = MiniPlayerMorphDirection.EXPANDING,
        )
        assertTrue(dragCancelReExpand.claimNowPlayingExpanded)
        assertTrue(dragCancelReExpand.isArtworkSurfaceVisible)
        assertFalse(dragCancelReExpand.isCollapsing)
        assertFalse(dragCancelReExpand.pageTransitionSettled)
        assertTrue(dragCancelReExpand.preserveActivePlaybackDuringTransition)

        // 6. Collapse landed (isSheetVisible = false): releases ownership cleanly.
        val landed = resolveNowPlayingAnimatedArtworkLifecycle(
            isExpanded = false,
            isMorphSettled = false,
            isSheetVisible = false,
            morphDirection = MiniPlayerMorphDirection.COLLAPSING,
        )
        assertFalse(landed.claimNowPlayingExpanded)
        assertFalse(landed.isArtworkSurfaceVisible)
        assertFalse(landed.isCollapsing)
        assertFalse(landed.pageTransitionSettled)
        assertFalse(landed.preserveActivePlaybackDuringTransition)

        // 7. Portrait sub-view morphing gates pageTransitionSettled in portrait, not wide layout.
        val portraitMorphing = resolveNowPlayingAnimatedArtworkLifecycle(
            isExpanded = true,
            isMorphSettled = true,
            isSheetVisible = true,
            morphDirection = MiniPlayerMorphDirection.EXPANDING,
            isWideLayout = false,
            isPortraitSubViewMorphing = true,
        )
        assertFalse(portraitMorphing.pageTransitionSettled)
        val wideMorphing = resolveNowPlayingAnimatedArtworkLifecycle(
            isExpanded = true,
            isMorphSettled = true,
            isSheetVisible = true,
            morphDirection = MiniPlayerMorphDirection.EXPANDING,
            isWideLayout = true,
            isPortraitSubViewMorphing = true,
        )
        assertTrue(wideMorphing.pageTransitionSettled)

        // 8. Confirm lightweight collapse pause preserves visual state & never triggers synchronous decoder teardown.
        assertFalse(AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderOnPause("ineligible"))
        assertTrue(
            shouldPreserveAnimatedVisualOnPause(
                owner = AnimatedArtworkOwner.PLAYER,
                prefsEnabled = true,
                reduceMotion = false,
                hasPlayableAsset = true,
                hasCurrentDecoderError = false,
                pauseReason = null,
            ),
        )
    }
}
