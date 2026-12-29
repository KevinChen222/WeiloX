package com.amplayer.navidrome.ui.artwork

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
