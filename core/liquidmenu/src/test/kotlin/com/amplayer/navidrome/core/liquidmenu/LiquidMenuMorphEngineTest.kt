package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LiquidMenuMorphEngineTest {

    private val dt120Hz = 1f / 120f
    private val density = 3f

    private fun buildTopRightAnchorAndTarget(): Pair<Rect, Rect> {
        // Album Detail top-right [Share | ...] capsule (88dp x 42dp)
        val anchor = Rect(
            left = 291f * density,
            top = 60f * density,
            right = 379f * density,
            bottom = 102f * density,
        )
        // Flush-aligned 236dp x 340dp menu overlapping trigger top & right
        val target = Rect(
            left = 143f * density,
            top = 60f * density,
            right = 379f * density,
            bottom = 400f * density,
        )
        return anchor to target
    }

    private fun buildLowerRightOrbAnchorAndTarget(): Pair<Rect, Rect> {
        // Now Playing circular 36dp "..." button (expands to >= 40dp droplet)
        val anchor = Rect(
            left = 335f * density,
            top = 560f * density,
            right = 371f * density,
            bottom = 596f * density,
        )
        // Flush-aligned 236dp x 380dp menu opening upward overlapping trigger bottom & right
        val target = Rect(
            left = 135f * density,
            top = 216f * density,
            right = 371f * density,
            bottom = 596f * density,
        )
        return anchor to target
    }

    @Test
    fun openExpandsPhysicalBoundsFromTriggerWithPeakLensBoostThenTightensAndSettles() {
        val (anchor, target) = buildTopRightAnchorAndTarget()
        val engine = LiquidMenuMorphEngine(
            targetCornerRadiusDp = 34f,
            opensAbove = false,
            anchorOriginXFraction = 0.85f,
            density = density,
            anchorBoundsInHost = anchor,
            targetBoundsInHost = target,
            startExpanded = false,
        )

        // Start droplet matches capsule width/height >= 40dp centered on anchor
        val startRect = engine.startDropletRect()
        assertEquals(anchor.width, startRect.width, 0.5f)
        assertEquals(anchor.height, startRect.height, 0.5f)
        assertEquals(anchor.center.x, startRect.center.x, 0.5f)
        assertEquals(anchor.center.y, startRect.center.y, 0.5f)

        engine.retarget(expanded = true)

        // Frame 0 launch: full glass opacity & peak refraction boost (no 0->1 ghost ramp!)
        val launchFrame = engine.currentFrame()
        assertEquals(1f, launchFrame.panelAlpha, 1e-4f)
        assertEquals(1f, launchFrame.opticsWeight, 1e-4f)
        assertTrue(
            "Launch edgeLensBoost should start at peak (> 1.5x), got ${launchFrame.edgeLensBoost}",
            launchFrame.edgeLensBoost >= 1.50f,
        )

        // Early launch (~50ms, < 0.07s): plump overrounded egg, transient content blur, peak refraction
        var earlyFrame = launchFrame
        repeat(6) {
            earlyFrame = engine.step(dt120Hz)
        }
        val expectedHalfMinDp = (minOf(earlyFrame.widthPx, earlyFrame.heightPx) * 0.5f) / density
        assertTrue(
            "Early droplet should stay overrounded near half-min-dim ($expectedHalfMinDp), got ${earlyFrame.cornerRadiusDp}",
            earlyFrame.cornerRadiusDp >= expectedHalfMinDp - 2f,
        )
        assertTrue(
            "Early launch should have transient internal content blur, got ${earlyFrame.contentBlurDp}",
            earlyFrame.contentBlurDp > 1.0f,
        )
        assertTrue(
            "Early launch should maintain peak edgeLensBoost (> 1.4x), got ${earlyFrame.edgeLensBoost}",
            earlyFrame.edgeLensBoost > 1.4f,
        )
        assertTrue(
            "Early launch should hide live trigger source",
            earlyFrame.isTriggerHidden,
        )
        assertTrue(
            "Downward open should produce positive downward kick translation",
            earlyFrame.translationYDp > 0.3f,
        )

        // Mid-open (~280ms): physical bounds near resting target, corner tightening underway
        var frameAt280ms = earlyFrame
        repeat(28) {
            frameAt280ms = engine.step(dt120Hz)
        }
        assertTrue(
            "Live widthPx at 280ms should be near target (${target.width}), got ${frameAt280ms.widthPx}",
            frameAt280ms.widthPx > target.width * 0.90f,
        )
        assertTrue(
            "Live heightPx at 280ms should be near target (${target.height}), got ${frameAt280ms.heightPx}",
            frameAt280ms.heightPx > target.height * 0.90f,
        )
        assertTrue(
            "edgeLensBoost at 280ms should be settling down toward 1.0x (< ${earlyFrame.edgeLensBoost}), got ${frameAt280ms.edgeLensBoost}",
            frameAt280ms.edgeLensBoost < earlyFrame.edgeLensBoost - 0.25f,
        )

        // Step until fully settled
        var finalFrame = frameAt280ms
        repeat(300) {
            finalFrame = engine.step(dt120Hz)
        }
        assertTrue("Open morph must settle cleanly", finalFrame.isSettled)
        assertFalse(finalFrame.isVisuallyCollapsed)
        assertTrue(finalFrame.isTriggerHidden)
        assertEquals(target.left, finalFrame.leftPx, 1f)
        assertEquals(target.top, finalFrame.topPx, 1f)
        assertEquals(target.width, finalFrame.widthPx, 1f)
        assertEquals(target.height, finalFrame.heightPx, 1f)
        assertEquals(34f, finalFrame.cornerRadiusDp, 0.25f)
        assertEquals(1f, finalFrame.panelAlpha, 0.005f)
        assertEquals(1f, finalFrame.contentAlpha, 0.005f)
        assertEquals(0f, finalFrame.contentBlurDp, 0.01f)
        assertEquals(1f, finalFrame.contentZoom, 0.005f)
        assertEquals(1f, finalFrame.edgeLensBoost, 0.005f)
        assertEquals(1f, finalFrame.opticsWeight, 0.005f)
    }

    @Test
    fun closeContractsWidthAndHeightSymmetricallyIntoPlumpTriggerDroplet() {
        val (anchor, target) = buildLowerRightOrbAnchorAndTarget()
        val engine = LiquidMenuMorphEngine(
            targetCornerRadiusDp = 34f,
            opensAbove = true,
            anchorOriginXFraction = 0.92f,
            density = density,
            anchorBoundsInHost = anchor,
            targetBoundsInHost = target,
            startExpanded = true,
        )

        val startDroplet = engine.startDropletRect()
        // 36dp circular button is bumped to plump 40dp x 40dp orb centered on trigger
        assertEquals(40f * density, startDroplet.width, 0.5f)
        assertEquals(40f * density, startDroplet.height, 0.5f)
        assertEquals(anchor.center.x, startDroplet.center.x, 0.5f)
        assertEquals(anchor.center.y, startDroplet.center.y, 0.5f)

        engine.retarget(expanded = false)

        var collapsedAtMs = -1f
        var sawPlumpMidClose = false
        var sawLateFade = false
        var frame = engine.currentFrame()

        for (i in 1..240) {
            frame = engine.step(dt120Hz)

            val wProgress = ((frame.widthPx - startDroplet.width) / (target.width - startDroplet.width))
                .coerceIn(0f, 1.2f)
            val hProgress = ((frame.heightPx - startDroplet.height) / (target.height - startDroplet.height))
                .coerceIn(0f, 1.2f)

            // CRITICAL ANTI-REGRESSION ASSERTION:
            // Close MUST contract width and height together symmetrically — NEVER squash width while
            // keeping height at 90% like a skinny gray pillar!
            assertTrue(
                "Frame $i: widthProgress ($wProgress) and heightProgress ($hProgress) must contract together!",
                abs(wProgress - hProgress) < 0.05f,
            )

            // During active mid-contraction (openProgress ~ 0.30..0.60):
            // panelAlpha must stay 1f (no premature ghost dissolve!) and corners must re-round plumply.
            if (frame.openProgress in 0.30f..0.60f) {
                sawPlumpMidClose = true
                assertEquals(
                    "Panel must stay full opacity (1f) during mid-close contraction (openProgress=${frame.openProgress})",
                    1f,
                    frame.panelAlpha,
                    0.01f,
                )
                assertTrue(
                    "Mid-close corner radius should re-round above resting 34dp, got ${frame.cornerRadiusDp}",
                    frame.cornerRadiusDp > 38f,
                )
            }

            // Final 15% merge fade: panelAlpha smoothly tapers toward 0f as droplet lands on trigger
            if (frame.openProgress in 0.03f..0.12f) {
                sawLateFade = true
                assertTrue(
                    "Panel alpha should fade smoothly in final 15% (got ${frame.panelAlpha})",
                    frame.panelAlpha in 0.05f..0.90f,
                )
            }

            if (collapsedAtMs < 0f && frame.isVisuallyCollapsed) {
                collapsedAtMs = i * dt120Hz * 1000f
                // At collapse instant, physical rect must have converged right back to trigger droplet!
                assertTrue(
                    "Collapsed width (${frame.widthPx}) must be near trigger droplet (${startDroplet.width})",
                    abs(frame.widthPx - startDroplet.width) < 12f * density,
                )
                assertTrue(
                    "Collapsed height (${frame.heightPx}) must be near trigger droplet (${startDroplet.height})",
                    abs(frame.heightPx - startDroplet.height) < 12f * density,
                )
                assertFalse("Collapsed frame must restore live trigger visibility", frame.isTriggerHidden)
            }
        }

        assertTrue("Must observe full-opacity plump mid-close frames", sawPlumpMidClose)
        assertTrue("Must observe final 15% merge fade", sawLateFade)
        assertTrue("Close must reach visually collapsed state (collapsedAtMs=$collapsedAtMs)", collapsedAtMs > 0f)
        assertTrue("Close should collapse promptly (< 450ms, was ${collapsedAtMs}ms)", collapsedAtMs < 450f)
        assertTrue("Close morph must settle cleanly", frame.isSettled)
        assertEquals(0f, frame.panelAlpha, 0.01f)
    }

    @Test
    fun midFlightReversalPreservesC0AndC1Continuity() {
        val (anchor, target) = buildTopRightAnchorAndTarget()
        val engine = LiquidMenuMorphEngine(
            density = density,
            anchorBoundsInHost = anchor,
            targetBoundsInHost = target,
            startExpanded = false,
        )
        engine.retarget(expanded = true)

        var beforeRetarget = engine.currentFrame()
        repeat(10) {
            beforeRetarget = engine.step(dt120Hz)
        }
        val velBefore = engine.heightVelocityPxPerSec()
        assertTrue("Height velocity during opening must be positive, got $velBefore", velBefore > 100f)

        // Reverse mid-flight to close
        engine.retarget(expanded = false)
        val immediatelyAfterRetarget = engine.currentFrame()
        val velAfter = engine.heightVelocityPxPerSec()

        // Exact C0 (position/size) and C1 (velocity) preservation at retarget instant
        assertEquals(beforeRetarget.widthPx, immediatelyAfterRetarget.widthPx, 1e-3f)
        assertEquals(beforeRetarget.heightPx, immediatelyAfterRetarget.heightPx, 1e-3f)
        assertEquals(beforeRetarget.cornerRadiusDp, immediatelyAfterRetarget.cornerRadiusDp, 1e-3f)
        assertEquals(velBefore, velAfter, 1e-3f)

        // Single 120Hz step after reversal moves smoothly without discontinuity
        val nextStep = engine.step(dt120Hz)
        assertTrue(
            "Single 120Hz step after reversal should have smooth height delta",
            abs(nextStep.scaleY - beforeRetarget.scaleY) < 0.08f,
        )

        // Reverse AGAIN back to open mid-collapse and confirm clean settle at target
        repeat(6) { engine.step(dt120Hz) }
        engine.retarget(expanded = true)
        var finalFrame = engine.currentFrame()
        repeat(320) { finalFrame = engine.step(dt120Hz) }
        assertTrue(finalFrame.isSettled)
        assertEquals(target.width, finalFrame.widthPx, 1f)
        assertEquals(target.height, finalFrame.heightPx, 1f)
    }

    @Test
    fun jellyTimeScaleStretchesPhysicalMorphProportionally() {
        val (anchor, target) = buildTopRightAnchorAndTarget()
        val normalEngine = LiquidMenuMorphEngine(
            density = density,
            anchorBoundsInHost = anchor,
            targetBoundsInHost = target,
            startExpanded = false,
        )
        val slowEngine = LiquidMenuMorphEngine(
            density = density,
            anchorBoundsInHost = anchor,
            targetBoundsInHost = target,
            startExpanded = false,
        )

        normalEngine.retarget(expanded = true)
        slowEngine.retarget(expanded = true)

        var normalFrame = normalEngine.currentFrame()
        repeat(12) { normalFrame = normalEngine.step(dt120Hz, timeScale = 1.0f) }

        var slowFrame = slowEngine.currentFrame()
        repeat(24) { slowFrame = slowEngine.step(dt120Hz, timeScale = 0.5f) }

        assertEquals(normalFrame.widthPx, slowFrame.widthPx, 2f)
        assertEquals(normalFrame.heightPx, slowFrame.heightPx, 2f)
        assertEquals(normalFrame.cornerRadiusDp, slowFrame.cornerRadiusDp, 0.5f)
        assertEquals(normalFrame.contentProgress, slowFrame.contentProgress, 0.01f)
        assertEquals(normalFrame.edgeLensBoost, slowFrame.edgeLensBoost, 0.01f)
    }

    @Test
    fun analyticalSpringChannelConvergesAcrossAllDampingRegimes() {
        val specs = listOf(
            LiquidMenuSpringSpec(dampingRatio = 0.50f, responseSeconds = 0.25f), // underdamped
            LiquidMenuSpringSpec(dampingRatio = 1.00f, responseSeconds = 0.25f), // critically damped
            LiquidMenuSpringSpec(dampingRatio = 1.40f, responseSeconds = 0.25f), // overdamped
        )

        for (spec in specs) {
            val channel = LiquidMenuSpringChannel(initialValue = 0f, initialSpec = spec)
            channel.retarget(1f, spec)
            repeat(360) { channel.step(dt120Hz) }
            assertTrue("Spec $spec failed to settle (v=${channel.value}, vel=${channel.velocity})", channel.isSettled)
            assertEquals(1f, channel.value, 0.002f)
        }
    }

    @Test
    fun resetCollapsedAndDirectionSwitchLaunchesFromNewTriggerBounds() {
        val (lowerAnchor, lowerTarget) = buildLowerRightOrbAnchorAndTarget()
        val (upperAnchor, upperTarget) = buildTopRightAnchorAndTarget()

        val engine = LiquidMenuMorphEngine(
            targetCornerRadiusDp = 34f,
            opensAbove = true,
            anchorOriginXFraction = 0.90f,
            density = density,
            anchorBoundsInHost = lowerAnchor,
            targetBoundsInHost = lowerTarget,
            startExpanded = false,
        )

        // Open Menu 1 (opensAbove = true -> upward negative kick), then collapse and unmount reset
        engine.retarget(expanded = true)
        repeat(6) { engine.step(dt120Hz) }
        assertTrue("Menu 1 opening upward must have negative kickY", engine.currentFrame().translationYDp < 0f)

        engine.retarget(expanded = false)
        repeat(180) { engine.step(dt120Hz) }
        engine.resetCollapsed()

        val collapsed = engine.currentFrame()
        assertEquals(0f, collapsed.panelAlpha, 1e-4f)
        assertEquals(0f, collapsed.contentAlpha, 1e-4f)
        assertEquals(0f, collapsed.translationYDp, 1e-4f)

        // Switch to Menu 2 (top-right capsule, opensAbove = false) while collapsed
        engine.updateGeometry(
            targetBoundsInHost = upperTarget,
            anchorBoundsInHost = upperAnchor,
            targetCornerRadiusDp = 34f,
            opensAbove = false,
            anchorOriginXFraction = 0.85f,
            density = density,
        )
        val snappedStart = engine.currentFrame()
        assertEquals(upperAnchor.width, snappedStart.widthPx, 1f)
        assertEquals(upperAnchor.height, snappedStart.heightPx, 1f)
        assertEquals(upperAnchor.top, snappedStart.topPx, 1f)

        engine.retarget(expanded = true)
        val firstFrames = (1..5).map { engine.step(dt120Hz) }
        assertTrue(
            "Menu 2 opening downward after reset must immediately kick downward (> 0)",
            firstFrames.last().translationYDp > 0.3f,
        )
    }

    @Test
    fun fasterJellyBloomReachesTargetSnappilyWithElasticOvershootAndSettlesCleanly() {
        assertEquals(0.30f, LiquidMenuSpringSpec.EjectSpring.responseSeconds, 1e-4f)
        assertEquals(0.80f, LiquidMenuSpringSpec.EjectSpring.dampingRatio, 1e-4f)
        assertEquals(438.65f, LiquidMenuSpringSpec.EjectSpring.stiffness, 0.1f)
        assertEquals(0.10f, LiquidMenuSpringSpec.ContentCloseSpring.responseSeconds, 1e-4f)
        assertEquals(32f, LiquidMenuAnchor.DEFAULT_CORNER_RADIUS_DP, 1e-4f)
        assertEquals(22f, LiquidMenuAnchor.DEFAULT_CONCENTRIC_INNER_CORNER_RADIUS_DP, 1e-4f)
        assertEquals(10f, LiquidMenuAnchor.DEFAULT_INNER_INSET_DP, 1e-4f)
        assertTrue(
            "Progress-coupled reveal threshold should match Ios27Menu contentAt (~0.14f), got ${LiquidMenuMorphEngine.CONTENT_REVEAL_PROGRESS_THRESHOLD}",
            LiquidMenuMorphEngine.CONTENT_REVEAL_PROGRESS_THRESHOLD in 0.12f..0.16f,
        )

        val (anchor, target) = buildTopRightAnchorAndTarget()
        val engine = LiquidMenuMorphEngine(
            targetCornerRadiusDp = LiquidMenuAnchor.DEFAULT_CORNER_RADIUS_DP,
            opensAbove = false,
            anchorOriginXFraction = 0.85f,
            density = density,
            anchorBoundsInHost = anchor,
            targetBoundsInHost = target,
            startExpanded = false,
        )
        engine.retarget(expanded = true)

        // Frame 0: content stays hidden until openProgress crosses CONTENT_REVEAL_PROGRESS_THRESHOLD
        assertEquals(0f, engine.currentFrame().contentAlpha, 1e-4f)

        var maxWidthRatio = 0f
        var maxHeightRatio = 0f
        var frameAt200ms = engine.currentFrame()

        for (step in 1..48) { // 400ms @ 120Hz
            val frame = engine.step(dt120Hz)
            maxWidthRatio = maxOf(maxWidthRatio, frame.widthPx / target.width)
            maxHeightRatio = maxOf(maxHeightRatio, frame.heightPx / target.height)
            if (step == 24) { // ~200ms
                frameAt200ms = frame
            }
        }

        assertTrue(
            "Ios27Menu bloom should reach >= 95% target width by ~200ms, got ${frameAt200ms.widthPx / target.width}",
            frameAt200ms.widthPx >= target.width * 0.95f,
        )
        assertTrue(
            "Ios27Menu bloom should reach >= 95% target height by ~200ms, got ${frameAt200ms.heightPx / target.height}",
            frameAt200ms.heightPx >= target.height * 0.95f,
        )
        assertTrue(
            "Underdamped Ios27Menu bloom (zeta=0.80, ~1.5% delta overshoot) should exhibit subtle elastic overshoot, got w=$maxWidthRatio h=$maxHeightRatio",
            maxWidthRatio > 1.005f && maxHeightRatio > 1.01f,
        )
    }

    @Test
    fun wideAnchorSuchAsTitleArtistPillLaunchesFromPlumpCompactDroplet() {
        // Now Playing title/artist block (250dp wide) anchoring a 224dp x 132dp Go-To popover above
        val wideAnchor = Rect(
            left = 24f * density,
            top = 520f * density,
            right = 274f * density,
            bottom = 568f * density,
        )
        val target = Rect(
            left = 24f * density,
            top = 380f * density,
            right = 248f * density,
            bottom = 512f * density,
        )
        val engine = LiquidMenuMorphEngine(
            targetCornerRadiusDp = 28f,
            opensAbove = true,
            anchorOriginXFraction = 0.25f,
            density = density,
            anchorBoundsInHost = wideAnchor,
            targetBoundsInHost = target,
            startExpanded = false,
        )

        val droplet = engine.startDropletRect()
        assertTrue(
            "Wide anchor start droplet should be narrower than panel width for 2D jelly bloom (got ${droplet.width} vs ${target.width})",
            droplet.width < target.width * 0.65f,
        )
        assertEquals(
            "Left-aligned wide anchor droplet should anchor flush to target left edge",
            target.left,
            droplet.left,
            1f,
        )
        assertEquals(wideAnchor.center.y, droplet.center.y, 1f)
    }

    @Test
    fun computeLiquidMenuLocalCornerRadiusDp_compensatesScaleAndGuardsInvalidInputs() {
        // Resting 1:1 scale returns exact target corner radius
        val restRadius = computeLiquidMenuLocalCornerRadiusDp(
            liveWidthPx = 900f,
            liveHeightPx = 1350f,
            restWidthPx = 900f,
            restHeightPx = 1350f,
            targetCornerRadiusDp = 34f,
            densityPx = 3.75f,
        )
        assertEquals(34f, restRadius, 0.01f)

        // Shrunk droplet scales corner radius up cleanly and clamps to half resting min dimension
        val midDroplet = computeLiquidMenuLocalCornerRadiusDp(
            liveWidthPx = 450f,
            liveHeightPx = 675f,
            restWidthPx = 900f,
            restHeightPx = 1350f,
            targetCornerRadiusDp = 34f,
            densityPx = 3.75f,
        )
        assertEquals(68f, midDroplet, 0.01f)

        val tinyDroplet = computeLiquidMenuLocalCornerRadiusDp(
            liveWidthPx = 100f,
            liveHeightPx = 100f,
            restWidthPx = 900f,
            restHeightPx = 1350f,
            targetCornerRadiusDp = 40f,
            densityPx = 3.75f,
        )
        assertEquals(120f, tinyDroplet, 0.01f)

        // Edge cases: zero, negative, NaN, and Infinity never produce NaN or < 1dp
        val invalid = computeLiquidMenuLocalCornerRadiusDp(
            liveWidthPx = Float.NaN,
            liveHeightPx = -50f,
            restWidthPx = 0f,
            restHeightPx = Float.POSITIVE_INFINITY,
            targetCornerRadiusDp = Float.NaN,
            densityPx = 0f,
        )
        assertTrue("Result must be finite and >= 1dp, got $invalid", invalid.isFinite() && invalid >= 1f)
    }

    @Test
    fun largeCardAndNullAnchorCollapseScalesProportionallyWithoutCircleDistortion() {
        val albumCardAnchor = Rect(
            left = 16f * density,
            top = 140f * density,
            right = 190f * density,
            bottom = 350f * density,
        )
        val target = Rect(
            left = 16f * density,
            top = 358f * density,
            right = 260f * density,
            bottom = 658f * density,
        )
        val engine = LiquidMenuMorphEngine(
            targetCornerRadiusDp = 34f,
            opensAbove = false,
            anchorOriginXFraction = 0.35f,
            density = density,
            anchorBoundsInHost = albumCardAnchor,
            targetBoundsInHost = target,
            startExpanded = true,
        )

        val collapsedTarget = engine.startDropletRect()
        assertEquals(target.width * LiquidMenuMorphEngine.CARD_COLLAPSE_SCALE, collapsedTarget.width, 0.5f)
        assertEquals(target.height * LiquidMenuMorphEngine.CARD_COLLAPSE_SCALE, collapsedTarget.height, 0.5f)

        engine.retarget(expanded = false)

        var sawMidSmoothFade = false
        var prevScaleX = 1f
        var prevScaleY = 1f
        var prevAlpha = 1f
        for (i in 1..180) {
            val frame = engine.step(dt120Hz)
            // Must NEVER push corner radius toward circle (halfMinDimDp > 90dp)
            assertTrue(
                "Frame $i: card collapse cornerRadiusDp must stay near 34dp (not circle), got ${frame.cornerRadiusDp}",
                frame.cornerRadiusDp <= 34.5f,
            )
            // Strictly monotonic contraction with zero rebound
            assertTrue("Frame $i: scaleX must decrease monotonically ($prevScaleX -> ${frame.scaleX})", frame.scaleX <= prevScaleX + 1e-4f)
            assertTrue("Frame $i: scaleY must decrease monotonically ($prevScaleY -> ${frame.scaleY})", frame.scaleY <= prevScaleY + 1e-4f)
            assertTrue("Frame $i: panelAlpha must decrease monotonically ($prevAlpha -> ${frame.panelAlpha})", frame.panelAlpha <= prevAlpha + 1e-4f)
            // Scale stays in [0.82, 1.0]
            assertTrue("Frame $i: card collapse scaleX stays >= 0.81, got ${frame.scaleX}", frame.scaleX >= 0.81f)
            assertTrue("Frame $i: card collapse scaleY stays >= 0.81, got ${frame.scaleY}", frame.scaleY >= 0.81f)

            if (frame.openProgress in 0.35f..0.65f) {
                sawMidSmoothFade = true
                assertTrue(
                    "Card collapse must fade smoothly with openProgress (not stuck at 1f), alpha=${frame.panelAlpha}",
                    frame.panelAlpha < 0.75f && frame.panelAlpha > 0.25f,
                )
            }
            prevScaleX = frame.scaleX
            prevScaleY = frame.scaleY
            prevAlpha = frame.panelAlpha
        }
        assertTrue("Must observe smooth mid-close alpha fade on card collapse", sawMidSmoothFade)
    }

    @Test
    fun closingSpringIsCriticallyDampedWithZeroOvershootAndZeroRebound() {
        assertEquals(1.0f, LiquidMenuSpringSpec.CollapseSpring.dampingRatio, 1e-4f)
        assertTrue(
            "CollapseSpring responseSeconds must be in 0.20..0.22s, got ${LiquidMenuSpringSpec.CollapseSpring.responseSeconds}",
            LiquidMenuSpringSpec.CollapseSpring.responseSeconds in 0.20f..0.22f,
        )
        assertEquals(1.0f, LiquidMenuSpringSpec.AbsorbSpring.dampingRatio, 1e-4f)

        val (anchor, target) = buildLowerRightOrbAnchorAndTarget()
        val engine = LiquidMenuMorphEngine(
            targetCornerRadiusDp = 34f,
            opensAbove = true,
            anchorOriginXFraction = 0.92f,
            density = density,
            anchorBoundsInHost = anchor,
            targetBoundsInHost = target,
            startExpanded = true,
        )

        engine.retarget(expanded = false)

        var prevScaleX = engine.currentFrame().scaleX
        var prevScaleY = engine.currentFrame().scaleY
        var collapsedAlpha = -1f
        for (i in 1..240) {
            val frame = engine.step(dt120Hz)
            assertTrue(
                "Frame $i: close scaleX must be monotonically non-increasing (prev=$prevScaleX, curr=${frame.scaleX})",
                frame.scaleX <= prevScaleX + 1e-4f,
            )
            assertTrue(
                "Frame $i: close scaleY must be monotonically non-increasing (prev=$prevScaleY, curr=${frame.scaleY})",
                frame.scaleY <= prevScaleY + 1e-4f,
            )
            assertEquals("Close must not inject kick translationX", 0f, frame.translationXDp, 1e-4f)
            assertEquals("Close must not inject kick translationY", 0f, frame.translationYDp, 1e-4f)
            if (collapsedAlpha < 0f && frame.isVisuallyCollapsed) {
                collapsedAlpha = frame.panelAlpha
            }
            prevScaleX = frame.scaleX
            prevScaleY = frame.scaleY
        }
        assertTrue(
            "Unmount must wait until panelAlpha <= 0.01f (got $collapsedAlpha)",
            collapsedAlpha in 0f..LiquidMenuMorphEngine.COLLAPSE_UNMOUNT_ALPHA_THRESHOLD + 1e-4f,
        )
    }

    @Test
    fun closeFadesContentRapidlyBeforeGlassShrinksPastHalfway() {
        val (anchor, target) = buildTopRightAnchorAndTarget()
        val engine = LiquidMenuMorphEngine(
            targetCornerRadiusDp = 34f,
            opensAbove = false,
            anchorOriginXFraction = 0.85f,
            density = density,
            anchorBoundsInHost = anchor,
            targetBoundsInHost = target,
            startExpanded = true,
        )

        engine.retarget(expanded = false)

        // At ~58ms (7 steps @ 120Hz), glass shell is still near/above half open while content has
        // already faded rapidly below 0.25f to avoid squished text/icons.
        var frame = engine.currentFrame()
        repeat(7) { frame = engine.step(dt120Hz) }

        assertTrue(
            "Glass shell at ~58ms should still be >= 45% open (got ${frame.openProgress})",
            frame.openProgress >= 0.45f,
        )
        assertTrue(
            "Menu content at ~58ms must fade rapidly (< 0.25f) before glass shrinks further (got ${frame.contentAlpha})",
            frame.contentAlpha < 0.25f,
        )
    }
}
