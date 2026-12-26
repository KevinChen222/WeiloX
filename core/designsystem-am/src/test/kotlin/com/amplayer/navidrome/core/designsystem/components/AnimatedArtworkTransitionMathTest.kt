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

    @Test
    fun `single-eased handoff curve avoids compressed early pop and dissolves static card cleanly`() {
        assertEquals(520, AnimatedArtworkTransitionMath.HANDOFF_FORWARD_DURATION_MS)
        assertEquals(360, AnimatedArtworkTransitionMath.HANDOFF_ROLLBACK_DURATION_MS)

        val quarter = AnimatedArtworkTransitionMath.evaluateHandoff(0.25f)
        // With LinearEasing in host + single smoothstep here, 25% elapsed time must not already slam to near-1f.
        assertTrue("dynamicArtworkAlpha at 25% ($quarter) should ramp gently", quarter.dynamicArtworkAlpha in 0.15f..0.35f)
        assertTrue("staticArtworkAlpha at 25% ($quarter) should be mid-dissolve", quarter.staticArtworkAlpha in 0.35f..0.65f)
        assertTrue("staticCardChromeAlpha dissolves ahead of staticArtworkAlpha", quarter.staticCardChromeAlpha < quarter.staticArtworkAlpha)

        val postMid = AnimatedArtworkTransitionMath.evaluateHandoff(0.55f)
        assertEquals("Static square card must finish dissolving by 0.52 to prevent ghosting", 0f, postMid.staticArtworkAlpha, 1e-4f)
        assertEquals("Static card border/shadow must be fully dissolved by 0.42", 0f, postMid.staticCardChromeAlpha, 1e-4f)
        assertTrue("Dynamic artwork should be strongly visible past midpoint", postMid.dynamicArtworkAlpha > 0.75f)

        val nearEnd = AnimatedArtworkTransitionMath.evaluateHandoff(0.80f)
        assertEquals(1f, nearEnd.dynamicArtworkAlpha, 1e-4f)
        assertEquals("Static card must remain 0f after dissolving", 0f, nearEnd.staticArtworkAlpha, 1e-4f)
    }

    @Test
    fun `drag or closing with preserveActivePlayback keeps PLAYING handoff while OPENING still gates LOADING`() {
        // 1. OPENING (LOADING phase) stays strictly static even if preserveActivePlayback = true
        var opening = AnimatedArtworkTransitionMath.beginRequest(
            previous = AnimatedArtworkTransitionState(),
            requestKey = "plugin:alb_open:album",
            isEligible = true,
            pageTransitionSettled = false,
        )
        val gen = opening.requestGeneration
        opening = AnimatedArtworkTransitionMath.onAssetResolved(opening, gen, hasAsset = true)
        opening = AnimatedArtworkTransitionMath.onFirstFrameRendered(opening, gen, rendered = true)
        opening = AnimatedArtworkTransitionMath.onEdgeGradientReady(opening, gen, ready = true)
        opening = AnimatedArtworkTransitionMath.onPageTransitionSettled(opening, settled = false, preserveActivePlayback = true)
        assertEquals(AnimatedArtworkTransitionPhase.LOADING, opening.phase)
        assertEquals(0f, opening.targetHandoffProgress, 1e-4f)

        // 2. Once settled and PLAYING, starting drag-to-dismiss preserves PLAYING & targetHandoffProgress = 1f
        var playing = AnimatedArtworkTransitionMath.onPageTransitionSettled(opening, settled = true)
        playing = AnimatedArtworkTransitionMath.onProgressUpdated(playing, 1f)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, playing.phase)

        val dragging = AnimatedArtworkTransitionMath.onPageTransitionSettled(
            state = playing,
            settled = false,
            preserveActivePlayback = true,
        )
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, dragging.phase)
        assertEquals(1f, dragging.targetHandoffProgress, 1e-4f)
        assertTrue(dragging.firstFrameRendered)
    }

    @Test
    fun `occlusion pause with preserveVisualState retains firstFrameRendered and avoids static flash on resume`() {
        var state = AnimatedArtworkTransitionMath.beginRequest(
            previous = AnimatedArtworkTransitionState(),
            requestKey = "plugin:alb_occ:album",
            isEligible = true,
            pageTransitionSettled = true,
        )
        val gen = state.requestGeneration
        state = AnimatedArtworkTransitionMath.onAssetResolved(state, gen, true)
        state = AnimatedArtworkTransitionMath.onEdgeGradientReady(state, gen, true)
        state = AnimatedArtworkTransitionMath.onFirstFrameRendered(state, gen, true)
        state = AnimatedArtworkTransitionMath.onProgressUpdated(state, 1f)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, state.phase)

        // Occluded by Now Playing or modal sheet -> decoder pauses, visual state stays at 1f
        val occluded = AnimatedArtworkTransitionMath.onEligibilityChanged(
            state = state,
            isEligible = false,
            preserveVisualState = true,
        )
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, occluded.phase)
        assertEquals(1f, occluded.targetHandoffProgress, 1e-4f)
        assertTrue(occluded.firstFrameRendered)
        assertTrue(occluded.holdLastRenderedFrame)

        // Returning from overlay immediately stays PLAYING without replaying static -> dynamic handoff
        val resumed = AnimatedArtworkTransitionMath.onEligibilityChanged(
            state = occluded,
            isEligible = true,
            preserveVisualState = false,
        )
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, resumed.phase)
        assertEquals(1f, resumed.targetHandoffProgress, 1e-4f)
        assertTrue(resumed.firstFrameRendered)

        // If setting is disabled or Reduce Motion turns ON while already occluded, must still roll back!
        val disabledWhileOccluded = AnimatedArtworkTransitionMath.onEligibilityChanged(
            state = occluded,
            isEligible = false,
            preserveVisualState = false,
        )
        assertEquals(AnimatedArtworkTransitionPhase.PAUSED_FALLBACK, disabledWhileOccluded.phase)
        assertEquals(0f, disabledWhileOccluded.targetHandoffProgress, 1e-4f)
        assertFalse(disabledWhileOccluded.firstFrameRendered)
    }

    @Test
    fun `dynamic dismiss cover suppression and frame-to-static crossfade behave continuously`() {
        // Static album (dynamicBlend = 0f) keeps Layer C shared cover untouched
        assertEquals(
            1f,
            AnimatedArtworkTransitionMath.computeDynamicDismissSharedCoverAlpha(
                zoomProgress = 0.9f,
                dynamicBlend = 0f,
                isDraggingOrCanceling = true,
                isClosing = false,
            ),
            1e-4f,
        )

        // Dynamic album during DRAGGING suppresses Layer C static card completely
        assertEquals(
            0f,
            AnimatedArtworkTransitionMath.computeDynamicDismissSharedCoverAlpha(
                zoomProgress = 0.85f,
                dynamicBlend = 1f,
                isDraggingOrCanceling = true,
                isClosing = false,
            ),
            1e-4f,
        )

        // Dynamic album during CLOSING smoothly reveals Layer C as card shrinks toward list tile
        val closeStart = AnimatedArtworkTransitionMath.computeDynamicDismissSharedCoverAlpha(0.90f, 1f, false, true)
        val closeMid = AnimatedArtworkTransitionMath.computeDynamicDismissSharedCoverAlpha(0.63f, 1f, false, true)
        val closeEnd = AnimatedArtworkTransitionMath.computeDynamicDismissSharedCoverAlpha(0.35f, 1f, false, true)
        assertEquals(0f, closeStart, 1e-4f)
        assertTrue("Mid-close reveal ($closeMid) should interpolate smoothly", closeMid in 0.35f..0.65f)
        assertEquals(1f, closeEnd, 1e-4f)

        // Captured video frame crossfades smoothly into static cover across [0.68 -> 0.18]
        assertEquals(1f, AnimatedArtworkTransitionMath.computeDynamicFrameToStaticCrossfade(0.75f, 1f), 1e-4f)
        val midCrossfade = AnimatedArtworkTransitionMath.computeDynamicFrameToStaticCrossfade(0.43f, 1f)
        assertTrue("Mid crossfade ($midCrossfade) should be ~0.5", midCrossfade in 0.35f..0.65f)
        assertEquals(0f, AnimatedArtworkTransitionMath.computeDynamicFrameToStaticCrossfade(0.15f, 1f), 1e-4f)
    }
}
