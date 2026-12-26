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

    @Test
    fun `nowPlaying subview math channels are monotonic bounded and no-op when dynamicBlend is 0f`() {
        // 1. Static cover (dynamicBlend = 0f): melt/frame/feather stay strictly 0f; corner & border stay linear static
        for (dp in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewMeltAlpha(dp, 0f), 1e-5f)
            assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewFrameAlpha(dp, 0f), 1e-5f)
            assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewFeatherStrength(dp, 0f), 1e-5f)
        }
        assertEquals(12f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicCornerDp(0f, 0f), 1e-4f)
        assertEquals(10f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicCornerDp(0.5f, 0f), 1e-4f)
        assertEquals(8f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicCornerDp(1f, 0f), 1e-4f)
        assertEquals(0.10f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicBorderAlpha(0f, 0f), 1e-5f)
        assertEquals(0.12f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicBorderAlpha(0.5f, 0f), 1e-5f)
        assertEquals(0.14f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicBorderAlpha(1f, 0f), 1e-5f)

        // 2. Full dynamic blend (dynamicBlend = 1f): exact boundary parity at 0f, midpoints, and 1f
        assertEquals(1f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewMeltAlpha(0f, 1f), 1e-5f)
        assertEquals(0.5f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewMeltAlpha(0.31f, 1f), 1e-4f)
        assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewMeltAlpha(0.62f, 1f), 1e-5f)
        assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewMeltAlpha(1f, 1f), 1e-5f)

        assertEquals(1f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewFrameAlpha(0f, 1f), 1e-5f)
        assertEquals(1f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewFrameAlpha(0.12f, 1f), 1e-5f)
        assertEquals(0.5f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewFrameAlpha(0.42f, 1f), 1e-4f)
        assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewFrameAlpha(0.72f, 1f), 1e-5f)
        assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewFrameAlpha(1f, 1f), 1e-5f)

        assertEquals(1f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewFeatherStrength(0f, 1f), 1e-5f)
        assertEquals(0.5f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewFeatherStrength(0.16f, 1f), 1e-4f)
        assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewFeatherStrength(0.32f, 1f), 1e-5f)
        assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewFeatherStrength(1f, 1f), 1e-5f)

        assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicCornerDp(0f, 1f), 1e-5f)
        assertEquals(4f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicCornerDp(0.5f, 1f), 1e-4f)
        assertEquals(8f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicCornerDp(1f, 1f), 1e-5f)

        assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicBorderAlpha(0f, 1f), 1e-5f)
        assertEquals(0.07f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicBorderAlpha(0.5f, 1f), 1e-4f)
        assertEquals(0.14f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicBorderAlpha(1f, 1f), 1e-5f)

        // 3. Monotonic continuity across 100 steps and NaN/out-of-range safety
        var prevMelt = 1f
        var prevFrame = 1f
        var prevFeather = 1f
        var prevCorner = 0f
        var prevBorder = 0f
        for (step in 0..100) {
            val dp = step / 100f
            val melt = AnimatedArtworkTransitionMath.computeNowPlayingSubViewMeltAlpha(dp, 1f)
            val frame = AnimatedArtworkTransitionMath.computeNowPlayingSubViewFrameAlpha(dp, 1f)
            val feather = AnimatedArtworkTransitionMath.computeNowPlayingSubViewFeatherStrength(dp, 1f)
            val corner = AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicCornerDp(dp, 1f)
            val border = AnimatedArtworkTransitionMath.computeNowPlayingSubViewDynamicBorderAlpha(dp, 1f)
            assertTrue(melt in 0f..1f && melt <= prevMelt + 1e-6f)
            assertTrue(frame in 0f..1f && frame <= prevFrame + 1e-6f)
            assertTrue(feather in 0f..1f && feather <= prevFeather + 1e-6f)
            assertTrue(corner in 0f..8f && corner >= prevCorner - 1e-5f)
            assertTrue(border in 0f..0.14f && border >= prevBorder - 1e-6f)
            prevMelt = melt
            prevFrame = frame
            prevFeather = feather
            prevCorner = corner
            prevBorder = border
        }
        assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewMeltAlpha(Float.NaN, Float.NaN), 1e-5f)
        assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewFrameAlpha(Float.NaN, Float.NaN), 1e-5f)
        assertEquals(0f, AnimatedArtworkTransitionMath.computeNowPlayingSubViewFeatherStrength(Float.NaN, Float.NaN), 1e-5f)
    }

    @Test
    fun `player pause resume preserves full-bleed while cold-open paused stays static and collapse rolls back`() {
        // 1. Cold-open while ALREADY paused -> stays static (0f) until Play
        var coldPaused = AnimatedArtworkTransitionMath.beginRequest(
            previous = AnimatedArtworkTransitionState(),
            requestKey = "local:alb_p1:player",
            isEligible = false,
            pageTransitionSettled = true,
        )
        val gen = coldPaused.requestGeneration
        coldPaused = AnimatedArtworkTransitionMath.onAssetResolved(coldPaused, gen, true)
        coldPaused = AnimatedArtworkTransitionMath.onEdgeGradientReady(coldPaused, gen, true)
        coldPaused = AnimatedArtworkTransitionMath.onEligibilityChanged(coldPaused, isEligible = false, preserveVisualState = true)
        assertEquals(AnimatedArtworkTransitionPhase.IDLE, coldPaused.phase)
        assertEquals(0f, coldPaused.targetHandoffProgress, 1e-4f)

        // Tap Play -> decodes & renders first frame -> blooms into full-bleed PLAYING
        var playing = AnimatedArtworkTransitionMath.onEligibilityChanged(coldPaused, isEligible = true, preserveVisualState = true)
        playing = AnimatedArtworkTransitionMath.onFirstFrameRendered(playing, gen, true)
        assertEquals(AnimatedArtworkTransitionPhase.HANDOFF, playing.phase)
        playing = AnimatedArtworkTransitionMath.onProgressUpdated(playing, 1f)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, playing.phase)

        // 2. Tap Pause while active -> visual state holds full-bleed (1f) with zero static rollback
        val paused = AnimatedArtworkTransitionMath.onEligibilityChanged(playing, isEligible = false, preserveVisualState = true)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, paused.phase)
        assertEquals(1f, paused.targetHandoffProgress, 1e-4f)
        assertTrue(paused.firstFrameRendered)
        assertTrue(paused.holdLastRenderedFrame)

        // 3. Tap Resume -> stays PLAYING at 1f directly (zero bouncing square replay)
        val resumed = AnimatedArtworkTransitionMath.onEligibilityChanged(paused, isEligible = true, preserveVisualState = true)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, resumed.phase)
        assertEquals(1f, resumed.targetHandoffProgress, 1e-4f)
        assertFalse(resumed.holdLastRenderedFrame)

        // 4. Pause mid-handoff -> finishes promoting to PLAYING while keeping holdLastRenderedFrame while paused
        var midHandoff = AnimatedArtworkTransitionMath.beginRequest(
            previous = AnimatedArtworkTransitionState(),
            requestKey = "local:alb_mid:player",
            isEligible = true,
            pageTransitionSettled = true,
        )
        val midGen = midHandoff.requestGeneration
        midHandoff = AnimatedArtworkTransitionMath.onAssetResolved(midHandoff, midGen, true)
        midHandoff = AnimatedArtworkTransitionMath.onEdgeGradientReady(midHandoff, midGen, true)
        midHandoff = AnimatedArtworkTransitionMath.onFirstFrameRendered(midHandoff, midGen, true)
        midHandoff = AnimatedArtworkTransitionMath.onProgressUpdated(midHandoff, 0.5f)
        val pausedMid = AnimatedArtworkTransitionMath.onEligibilityChanged(midHandoff, isEligible = false, preserveVisualState = true)
        assertEquals(AnimatedArtworkTransitionPhase.HANDOFF, pausedMid.phase)
        val settledPausedMid = AnimatedArtworkTransitionMath.onProgressUpdated(pausedMid, 1f)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, settledPausedMid.phase)
        assertTrue("Visual hold flag must remain true while still paused", settledPausedMid.holdLastRenderedFrame)

        // 5. Collapse to MiniPlayer while paused OR playing (preserveActivePlayback = false) -> rolls back to static
        val collapsedFromPaused = AnimatedArtworkTransitionMath.onPageTransitionSettled(
            state = paused,
            settled = false,
            preserveActivePlayback = false,
        )
        assertEquals(AnimatedArtworkTransitionPhase.PAUSED_FALLBACK, collapsedFromPaused.phase)
        assertEquals(0f, collapsedFromPaused.targetHandoffProgress, 1e-4f)

        // 6. Setting OFF / Reduce Motion ON / Wi-Fi-only block (preserveVisualState = false) -> rolls back cleanly
        val reduceMotionRollback = AnimatedArtworkTransitionMath.onEligibilityChanged(
            state = paused,
            isEligible = false,
            preserveVisualState = false,
        )
        assertEquals(AnimatedArtworkTransitionPhase.PAUSED_FALLBACK, reduceMotionRollback.phase)
        assertEquals(0f, reduceMotionRollback.targetHandoffProgress, 1e-4f)
        assertFalse(reduceMotionRollback.firstFrameRendered)
    }

    @Test
    fun `portrait subview close preserves warm full-bleed across playing and paused while gating cold track skips`() {
        // Set up warm PLAYING song on Controls
        var warm = AnimatedArtworkTransitionMath.beginRequest(
            previous = AnimatedArtworkTransitionState(),
            requestKey = "plugin:alb_warm:player",
            isEligible = true,
            pageTransitionSettled = true,
        )
        val warmGen = warm.requestGeneration
        warm = AnimatedArtworkTransitionMath.onAssetResolved(warm, warmGen, true)
        warm = AnimatedArtworkTransitionMath.onEdgeGradientReady(warm, warmGen, true)
        warm = AnimatedArtworkTransitionMath.onFirstFrameRendered(warm, warmGen, true)
        warm = AnimatedArtworkTransitionMath.onProgressUpdated(warm, 1f)

        // 1. Open Lyrics -> unsettled with preserveActivePlayback = true + ineligible with preserveVisualState = true
        var inLyrics = AnimatedArtworkTransitionMath.onPageTransitionSettled(warm, settled = false, preserveActivePlayback = true)
        inLyrics = AnimatedArtworkTransitionMath.onEligibilityChanged(inLyrics, isEligible = false, preserveVisualState = true)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, inLyrics.phase)
        assertEquals(1f, inLyrics.targetHandoffProgress, 1e-4f)

        // 2. Close Lyrics while playing -> eligibility flips true & decoder emits firstFrame BEFORE detailProgress settles to 0f!
        var closingPlaying = AnimatedArtworkTransitionMath.onEligibilityChanged(inLyrics, isEligible = true, preserveVisualState = true)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, closingPlaying.phase)
        assertEquals(1f, closingPlaying.targetHandoffProgress, 1e-4f)
        closingPlaying = AnimatedArtworkTransitionMath.onFirstFrameRendered(closingPlaying, warmGen, true)
        assertEquals("Decoder callback mid-close must not demote preserved PLAYING back to LOADING", AnimatedArtworkTransitionPhase.PLAYING, closingPlaying.phase)
        assertEquals(1f, closingPlaying.targetHandoffProgress, 1e-4f)
        val landedPlaying = AnimatedArtworkTransitionMath.onPageTransitionSettled(closingPlaying, settled = true, preserveActivePlayback = true)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, landedPlaying.phase)
        assertEquals(1f, landedPlaying.targetHandoffProgress, 1e-4f)

        // 3. Paused inside Lyrics -> Close to Controls while STILL PAUSED -> lands at full-bleed frozen frame (1f)
        val landedPaused = AnimatedArtworkTransitionMath.onPageTransitionSettled(inLyrics, settled = true, preserveActivePlayback = true)
        assertEquals("Settling Controls while paused must hold full-bleed frozen frame", AnimatedArtworkTransitionPhase.PLAYING, landedPaused.phase)
        assertEquals(1f, landedPaused.targetHandoffProgress, 1e-4f)
        assertTrue(landedPaused.holdLastRenderedFrame)
        val resumedAfterLand = AnimatedArtworkTransitionMath.onEligibilityChanged(landedPaused, isEligible = true, preserveVisualState = true)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, resumedAfterLand.phase)
        assertEquals(1f, resumedAfterLand.targetHandoffProgress, 1e-4f)

        // 4. Cold / track-skipped song inside Lyrics -> stays static during close flight, then triggers 520ms reveal on landing
        var skipped = AnimatedArtworkTransitionMath.beginRequest(
            previous = inLyrics,
            requestKey = "plugin:alb_cold_skip:player",
            isEligible = false,
            pageTransitionSettled = false,
        )
        val skipGen = skipped.requestGeneration
        skipped = AnimatedArtworkTransitionMath.onAssetResolved(skipped, skipGen, true)
        skipped = AnimatedArtworkTransitionMath.onEdgeGradientReady(skipped, skipGen, true)
        // Close starts: audio is playing -> ExoPlayer pre-decodes in background while detailProgress > 0
        skipped = AnimatedArtworkTransitionMath.onEligibilityChanged(skipped, isEligible = true, preserveVisualState = true)
        skipped = AnimatedArtworkTransitionMath.onFirstFrameRendered(skipped, skipGen, true)
        assertEquals("Cold skipped song must stay LOADING (0f) until detailProgress lands", AnimatedArtworkTransitionPhase.LOADING, skipped.phase)
        assertEquals(0f, skipped.targetHandoffProgress, 1e-4f)
        // Landing at detailProgress = 0f flips pageTransitionSettled = true -> triggers clean 520ms reveal!
        val revealed = AnimatedArtworkTransitionMath.onPageTransitionSettled(skipped, settled = true, preserveActivePlayback = true)
        assertEquals(AnimatedArtworkTransitionPhase.HANDOFF, revealed.phase)
        assertEquals(1f, revealed.targetHandoffProgress, 1e-4f)
    }

    @Test
    fun `beginCachedRequest starts at full-bleed 1f on Frame 0 and holds across pause and cached opening`() {
        // 1. Frame-0 cached hit while playing (even before pageTransitionSettled)
        var cachedPlaying = AnimatedArtworkTransitionMath.beginCachedRequest(
            previous = AnimatedArtworkTransitionState(requestGeneration = 4L),
            requestKey = "plugin:alb_cached:album",
            isEligible = true,
            pageTransitionSettled = false,
        )
        assertEquals(5L, cachedPlaying.requestGeneration)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, cachedPlaying.phase)
        assertEquals(1f, cachedPlaying.handoffProgress, 1e-4f)
        assertEquals(1f, cachedPlaying.targetHandoffProgress, 1e-4f)
        assertFalse(cachedPlaying.holdLastRenderedFrame)
        assertTrue(cachedPlaying.hasAsset && cachedPlaying.firstFrameRendered && cachedPlaying.edgeGradientReady)

        // Cached OPENING preserves PLAYING while pageTransitionSettled is false
        cachedPlaying = AnimatedArtworkTransitionMath.onPageTransitionSettled(
            state = cachedPlaying,
            settled = false,
            preserveActivePlayback = true,
        )
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, cachedPlaying.phase)
        assertEquals(1f, cachedPlaying.targetHandoffProgress, 1e-4f)

        // 2. Frame-0 cached hit opened while ALREADY paused -> holds full-bleed 1f with holdLastRenderedFrame = true
        var cachedPaused = AnimatedArtworkTransitionMath.beginCachedRequest(
            previous = cachedPlaying,
            requestKey = "plugin:alb_cached_paused:player",
            isEligible = false,
            pageTransitionSettled = true,
        )
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, cachedPaused.phase)
        assertEquals(1f, cachedPaused.handoffProgress, 1e-4f)
        assertEquals(1f, cachedPaused.targetHandoffProgress, 1e-4f)
        assertTrue(cachedPaused.holdLastRenderedFrame)

        // Staying paused with preserveVisualState = true NEVER reverts to static
        cachedPaused = AnimatedArtworkTransitionMath.onEligibilityChanged(cachedPaused, isEligible = false, preserveVisualState = true)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, cachedPaused.phase)
        assertEquals(1f, cachedPaused.targetHandoffProgress, 1e-4f)
        assertTrue(cachedPaused.holdLastRenderedFrame)

        // Resuming playback clears holdLastRenderedFrame while staying at 1f
        val resumed = AnimatedArtworkTransitionMath.onEligibilityChanged(cachedPaused, isEligible = true, preserveVisualState = true)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, resumed.phase)
        assertEquals(1f, resumed.targetHandoffProgress, 1e-4f)
        assertFalse(resumed.holdLastRenderedFrame)

        // Setting OFF / Reduce Motion (preserveVisualState = false) or decode error still rolls back cleanly
        val disabled = AnimatedArtworkTransitionMath.onEligibilityChanged(cachedPaused, isEligible = false, preserveVisualState = false)
        assertEquals(AnimatedArtworkTransitionPhase.PAUSED_FALLBACK, disabled.phase)
        assertEquals(0f, disabled.targetHandoffProgress, 1e-4f)

        val errored = AnimatedArtworkTransitionMath.onError(resumed, resumed.requestGeneration)
        assertEquals(AnimatedArtworkTransitionPhase.ERROR, errored.phase)
        assertEquals(0f, errored.targetHandoffProgress, 1e-4f)
    }

    @Test
    fun `collapse and re-expand while paused holds full-bleed 1f and restoreHeldVisualState recovers PAUSED_FALLBACK`() {
        // 1. Cached track paused in place -> collapse (settled=false, isVisible=false) -> re-expand while STILL paused
        var state = AnimatedArtworkTransitionMath.beginCachedRequest(
            previous = AnimatedArtworkTransitionState(requestGeneration = 10L),
            requestKey = "plugin:alb_pause_collapse:player",
            isEligible = false,
            pageTransitionSettled = true,
        )
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, state.phase)
        assertEquals(1f, state.handoffProgress, 1e-4f)
        assertTrue(state.holdLastRenderedFrame)

        // Collapse while paused with preserveVisualState = true and preserveActivePlayback = true
        state = AnimatedArtworkTransitionMath.onPageTransitionSettled(state, settled = false, preserveActivePlayback = true)
        state = AnimatedArtworkTransitionMath.onEligibilityChanged(state, isEligible = false, preserveVisualState = true)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, state.phase)
        assertEquals(1f, state.handoffProgress, 1e-4f)
        assertEquals(1f, state.targetHandoffProgress, 1e-4f)
        assertTrue(state.holdLastRenderedFrame)

        // Re-expand while STILL paused -> stays full-bleed 1f with zero static square pop
        state = AnimatedArtworkTransitionMath.onPageTransitionSettled(state, settled = true, preserveActivePlayback = true)
        state = AnimatedArtworkTransitionMath.onEligibilityChanged(state, isEligible = false, preserveVisualState = true)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, state.phase)
        assertEquals(1f, state.handoffProgress, 1e-4f)
        assertEquals(1f, state.targetHandoffProgress, 1e-4f)
        assertTrue(state.holdLastRenderedFrame)

        // 2. Even if state previously rolled into PAUSED_FALLBACK (e.g. transient block), restoreHeldVisualState snaps back to 1f held
        var rolledBack = AnimatedArtworkTransitionMath.onEligibilityChanged(state, isEligible = false, preserveVisualState = false)
        rolledBack = AnimatedArtworkTransitionMath.onProgressUpdated(rolledBack, 0f)
        assertEquals(AnimatedArtworkTransitionPhase.PAUSED_FALLBACK, rolledBack.phase)
        assertEquals(0f, rolledBack.handoffProgress, 1e-4f)

        val restored = AnimatedArtworkTransitionMath.restoreHeldVisualState(rolledBack, isEligible = false)
        assertEquals(AnimatedArtworkTransitionPhase.PLAYING, restored.phase)
        assertEquals(1f, restored.handoffProgress, 1e-4f)
        assertEquals(1f, restored.targetHandoffProgress, 1e-4f)
        assertTrue(restored.firstFrameRendered)
        assertTrue(restored.holdLastRenderedFrame)
        assertFalse(restored.isEligible)

        // Error or asset-less states must never be forced back to PLAYING
        val errored = AnimatedArtworkTransitionMath.onError(restored, restored.requestGeneration)
        assertEquals(AnimatedArtworkTransitionPhase.ERROR, AnimatedArtworkTransitionMath.restoreHeldVisualState(errored).phase)
        val noAsset = AnimatedArtworkTransitionState(requestKey = "k", hasAsset = false, phase = AnimatedArtworkTransitionPhase.IDLE)
        assertEquals(AnimatedArtworkTransitionPhase.IDLE, AnimatedArtworkTransitionMath.restoreHeldVisualState(noAsset).phase)
    }
}
