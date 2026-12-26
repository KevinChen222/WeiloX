package com.amplayer.navidrome.core.designsystem.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedArtworkTransitionMathTest {

    @Test
    fun `entry stays strictly static even on hot cache until page transition settles`() {
        var state = AnimatedArtworkTransitionMath.beginRequest(
            previous = AnimatedArtworkTransitionState(),
            requestKey = "local:alb_1:album",
            isEligible = true,
            pageTransitionSettled = false,
        )
        val gen = state.requestGeneration
        state = AnimatedArtworkTransitionMath.onAssetResolved(state, gen, hasAsset = true)
        state = AnimatedArtworkTransitionMath.onFirstFrameRendered(state, gen, rendered = true)
        state = AnimatedArtworkTransitionMath.onEdgeGradientReady(state, gen, ready = true)

        // Even with hot-cached first frame & gradient ready, unsettled page entry MUST remain static!
        assertFalse(state.canStartHandoff)
        assertEquals(AnimatedArtworkTransitionPhase.LOADING, state.phase)
        assertEquals(0f, state.targetHandoffProgress, 1e-4f)

        // Once page transition settles, handoff begins immediately with zero artificial delay.
        state = AnimatedArtworkTransitionMath.onPageTransitionSettled(state, settled = true)
        assertTrue(state.canStartHandoff)
        assertEquals(AnimatedArtworkTransitionPhase.HANDOFF, state.phase)
        assertEquals(1f, state.targetHandoffProgress, 1e-4f)
    }

    @Test
    fun `handoff waits strictly for pageTransitionSettled AND firstFrameRendered AND edgeGradientReady`() {
        var state = AnimatedArtworkTransitionMath.beginRequest(
            previous = AnimatedArtworkTransitionState(),
            requestKey = "plugin:alb_2:player",
            isEligible = true,
            pageTransitionSettled = true,
        )
        val gen = state.requestGeneration
        state = AnimatedArtworkTransitionMath.onAssetResolved(state, gen, hasAsset = true)
        assertFalse(state.canStartHandoff)
        assertEquals(AnimatedArtworkTransitionPhase.LOADING, state.phase)

        // Edge gradient ready without first frame rendered -> still waiting (no black frame!)
        state = AnimatedArtworkTransitionMath.onEdgeGradientReady(state, gen, ready = true)
        assertFalse(state.canStartHandoff)
        assertEquals(AnimatedArtworkTransitionPhase.LOADING, state.phase)

        // First frame rendered -> enters HANDOFF
        state = AnimatedArtworkTransitionMath.onFirstFrameRendered(state, gen, rendered = true)
        assertTrue(state.canStartHandoff)
        assertEquals(AnimatedArtworkTransitionPhase.HANDOFF, state.phase)

        // Reaching t = 1.0 promotes to PLAYING
        state = AnimatedArtworkTransitionMath.onProgressUpdated(state, 1f)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, state.phase)
    }

    @Test
    fun `single continuous handoff interpolates viewport chrome background and ink polarity in lockstep`() {
        val start = AnimatedArtworkTransitionMath.evaluateHandoff(0f)
        assertFalse(start.shouldRenderDynamicLayer)
        assertTrue(start.shouldKeepStaticProtectionLayer)
        assertEquals(1f, start.staticCardCornerFactor, 1e-4f)
        assertEquals(1f, start.staticCardChromeAlpha, 1e-4f)
        assertEquals(1f, start.staticArtworkAlpha, 1e-4f)
        assertEquals(0f, start.backgroundBlendProgress, 1e-4f)
        assertEquals(0f, start.inkPolarityBlendProgress, 1e-4f)

        val mid = AnimatedArtworkTransitionMath.evaluateHandoff(0.5f)
        assertTrue(mid.shouldRenderDynamicLayer)
        assertTrue("Static protection layer must remain underneath during mid-handoff", mid.shouldKeepStaticProtectionLayer)
        assertEquals(mid.viewportExpandProgress, mid.backgroundBlendProgress, 1e-4f)
        assertEquals(mid.viewportExpandProgress, mid.inkPolarityBlendProgress, 1e-4f)
        assertTrue(mid.staticCardChromeAlpha < 0.5f)
        assertTrue(mid.dynamicArtworkAlpha > 0.5f)

        val end = AnimatedArtworkTransitionMath.evaluateHandoff(1f)
        assertTrue(end.shouldRenderDynamicLayer)
        assertFalse("Static layer removed only after animated layer reaches full coverage", end.shouldKeepStaticProtectionLayer)
        assertEquals(0f, end.staticCardCornerFactor, 1e-4f)
        assertEquals(0f, end.staticCardChromeAlpha, 1e-4f)
        assertEquals(0f, end.staticArtworkAlpha, 1e-4f)
        assertEquals(1f, end.dynamicArtworkAlpha, 1e-4f)
        assertEquals(1f, end.backgroundBlendProgress, 1e-4f)
        assertEquals(1f, end.inkPolarityBlendProgress, 1e-4f)
    }

    @Test
    fun `pause or error mid-handoff rolls back smoothly while holding last rendered frame`() {
        var state = AnimatedArtworkTransitionMath.beginRequest(
            previous = AnimatedArtworkTransitionState(),
            requestKey = "local:alb_3:player",
            isEligible = true,
            pageTransitionSettled = true,
        )
        val gen = state.requestGeneration
        state = AnimatedArtworkTransitionMath.onAssetResolved(state, gen, true)
        state = AnimatedArtworkTransitionMath.onEdgeGradientReady(state, gen, true)
        state = AnimatedArtworkTransitionMath.onFirstFrameRendered(state, gen, true)
        state = AnimatedArtworkTransitionMath.onProgressUpdated(state, 0.65f)

        // Pause mid-handoff
        val paused = AnimatedArtworkTransitionMath.onEligibilityChanged(state, isEligible = false)
        assertEquals(AnimatedArtworkTransitionPhase.PAUSED_FALLBACK, paused.phase)
        assertEquals(0f, paused.targetHandoffProgress, 1e-4f)
        assertTrue("Must hold last rendered frame during rollback to prevent black flash", paused.holdLastRenderedFrame)
        assertFalse("Resume must require fresh firstFrameRendered", paused.firstFrameRendered)

        // Error mid-handoff
        val errored = AnimatedArtworkTransitionMath.onError(state, gen)
        assertEquals(AnimatedArtworkTransitionPhase.ERROR, errored.phase)
        assertEquals(0f, errored.targetHandoffProgress, 1e-4f)
        assertTrue(errored.holdLastRenderedFrame)
    }

    @Test
    fun `stale request generation callbacks are strictly ignored after fast skip or album switch`() {
        val first = AnimatedArtworkTransitionMath.beginRequest(
            previous = AnimatedArtworkTransitionState(),
            requestKey = "plugin:alb_old:player",
            isEligible = true,
            pageTransitionSettled = true,
        )
        val oldGen = first.requestGeneration

        // User fast-skips to a static album before old request resolves
        var current = AnimatedArtworkTransitionMath.beginRequest(
            previous = first,
            requestKey = "plugin:alb_new:player",
            isEligible = true,
            pageTransitionSettled = true,
        )
        assertTrue(current.requestGeneration > oldGen)

        // Late callbacks from oldGen MUST NOT touch current state!
        current = AnimatedArtworkTransitionMath.onAssetResolved(current, oldGen, hasAsset = true)
        current = AnimatedArtworkTransitionMath.onFirstFrameRendered(current, oldGen, rendered = true)
        current = AnimatedArtworkTransitionMath.onEdgeGradientReady(current, oldGen, ready = true)
        current = AnimatedArtworkTransitionMath.onError(current, oldGen)

        assertFalse(current.hasAsset)
        assertFalse(current.firstFrameRendered)
        assertFalse(current.edgeGradientReady)
        assertEquals(AnimatedArtworkTransitionPhase.LOADING, current.phase)
    }
}
