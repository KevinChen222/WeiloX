package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.ui.unit.dp
import kotlin.math.PI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeiloXMotionPolishTest {

    // -------------------------------------------------------------------------
    // AmSkipRibbonMath
    // -------------------------------------------------------------------------

    @Test
    fun `AmSkipRibbonMath matches exact boundary keyframes at 0f and 1f`() {
        val start = AmSkipRibbonMath.sample(0f)
        assertPoseEquals(AmSkipTrianglePose(-0.50f, 0.00f, 0.00f), start.entering)
        assertPoseEquals(AmSkipTrianglePose(0.00f, 1.00f, 1.00f), start.moving)
        assertPoseEquals(AmSkipTrianglePose(1.00f, 1.00f, 1.00f), start.exiting)

        val end = AmSkipRibbonMath.sample(1f)
        assertPoseEquals(AmSkipTrianglePose(0.00f, 1.00f, 1.00f), end.entering)
        assertPoseEquals(AmSkipTrianglePose(1.00f, 1.00f, 1.00f), end.moving)
        assertPoseEquals(AmSkipTrianglePose(1.36f, 0.00f, 0.00f), end.exiting)
    }

    @Test
    fun `AmSkipRibbonMath produces smooth bounded mid-motion samples at 0_15f, 0_5f, and 0_75f`() {
        val early = AmSkipRibbonMath.sample(0.15f) // 78ms (between 40ms and 80ms)
        assertTrue(early.entering.position in -0.42f..-0.22f)
        assertTrue(early.entering.scale in 0.22f..0.46f)
        assertTrue(early.entering.alpha in 0.44f..0.78f)
        assertTrue(early.moving.position in 0.20f..0.48f)
        assertEquals(1.00f, early.moving.alpha, 1e-4f)
        assertTrue(early.exiting.position in 1.13f..1.32f)
        assertTrue(early.exiting.scale in 0.12f..0.46f)
        assertTrue(early.exiting.alpha in 0.14f..0.42f)

        val mid = AmSkipRibbonMath.sample(0.50f) // 260ms (between 190ms and 290ms)
        assertTrue(mid.entering.position in 0.03f..0.068f)
        assertTrue(mid.entering.scale in 0.84f..1.00f)
        assertTrue(mid.entering.alpha in 0.98f..1.00f)
        assertTrue(mid.moving.position in 0.90f..1.042f)
        assertTrue(mid.moving.scale in 0.90f..0.96f)
        assertEquals(1.00f, mid.moving.alpha, 1e-4f)
        assertPoseEquals(AmSkipTrianglePose(1.36f, 0.00f, 0.00f), mid.exiting)

        val late = AmSkipRibbonMath.sample(0.75f) // 390ms (between 290ms and 410ms)
        assertTrue(late.entering.position in 0.016f..0.068f)
        assertEquals(1.00f, late.entering.scale, 1e-4f)
        assertEquals(1.00f, late.entering.alpha, 1e-4f)
        assertTrue(late.moving.position in 1.024f..1.042f)
        assertTrue(late.moving.scale in 0.96f..1.00f)
        assertEquals(1.00f, late.moving.alpha, 1e-4f)
        assertPoseEquals(AmSkipTrianglePose(1.36f, 0.00f, 0.00f), late.exiting)

        // Verify all sampled values across the full 0..1 sweep are finite and within valid opacity/scale ranges.
        for (step in 0..100) {
            val f = step / 100f
            val frame = AmSkipRibbonMath.sample(f)
            listOf(frame.entering, frame.moving, frame.exiting).forEach { pose ->
                assertTrue("position must be finite at $f", pose.position.isFinite())
                assertTrue("scale must be in [0, 1] at $f", pose.scale in 0f..1f)
                assertTrue("alpha must be in [0, 1] at $f", pose.alpha in 0f..1f)
            }
        }
    }

    @Test
    fun `AmSkipRibbonMath clamps out-of-range and non-finite fractions safely`() {
        val start = AmSkipRibbonMath.sample(0f)
        val end = AmSkipRibbonMath.sample(1f)

        assertEquals(start, AmSkipRibbonMath.sample(-1f))
        assertEquals(end, AmSkipRibbonMath.sample(2f))
        assertEquals(start, AmSkipRibbonMath.sample(Float.NaN))
        assertEquals(start, AmSkipRibbonMath.sample(Float.NEGATIVE_INFINITY))
        assertEquals(start, AmSkipRibbonMath.sample(Float.POSITIVE_INFINITY))
    }

    @Test
    fun `AmSkipRibbonMath fades exiting triangle to zero well before animation end`() {
        val fadeCutoffFraction = 110f / AmSkipRibbonMath.DURATION_MILLIS.toFloat()
        val atCutoff = AmSkipRibbonMath.sample(fadeCutoffFraction)
        assertEquals(0f, atCutoff.exiting.alpha, 1e-4f)
        assertEquals(0f, atCutoff.exiting.scale, 1e-4f)

        // Remains completely invisible through the rest of the ribbon exchange.
        listOf(0.25f, 0.40f, 0.60f, 0.85f, 1.0f).forEach { fraction ->
            val frame = AmSkipRibbonMath.sample(fraction)
            assertEquals("exiting alpha at $fraction", 0f, frame.exiting.alpha, 1e-4f)
            assertEquals("exiting scale at $fraction", 0f, frame.exiting.scale, 1e-4f)
        }
    }

    // -------------------------------------------------------------------------
    // AmMiniPlayerChromeMath.planTransition
    // -------------------------------------------------------------------------

    @Test
    fun `planTransition collapse leads X width with 60ms delay and calibrated springs`() {
        val current = AmMiniChromeFrame(horizontalProgress = 0f, verticalProgress = 0f)
        val plan = AmMiniPlayerChromeMath.planTransition(
            compact = true,
            currentModel = current,
            verticalTravelDp = 64.dp,
        )

        assertEquals(AmMiniChromeFrame(horizontalProgress = 1f, verticalProgress = 0f), plan.intermediate)
        assertEquals(AmResponseSpring(dampingRatio = 0.72f, responseSec = 0.42f), plan.intermediateSpring)
        assertEquals(AmResponseSpring(dampingRatio = 0.76f, responseSec = 0.49f), plan.finalSpring)
        assertEquals(60L, plan.finalDelayMillis)
    }

    @Test
    fun `planTransition expand leads Y height with 60ms delay and calibrated springs`() {
        val current = AmMiniChromeFrame(horizontalProgress = 1f, verticalProgress = 1f)
        val plan = AmMiniPlayerChromeMath.planTransition(
            compact = false,
            currentModel = current,
            verticalTravelDp = 64.dp,
        )

        assertEquals(AmMiniChromeFrame(horizontalProgress = 1f, verticalProgress = 0f), plan.intermediate)
        assertEquals(AmResponseSpring(dampingRatio = 0.72f, responseSec = 0.35f), plan.intermediateSpring)
        assertEquals(AmResponseSpring(dampingRatio = 0.72f, responseSec = 0.42f), plan.finalSpring)
        assertEquals(60L, plan.finalDelayMillis)
    }

    @Test
    fun `planTransition preserves non-leading axis progress on mid-flight reversal`() {
        val collapsePlan = AmMiniPlayerChromeMath.planTransition(
            compact = true,
            currentModel = AmMiniChromeFrame(horizontalProgress = 0.25f, verticalProgress = 0.40f),
            verticalTravelDp = 64.dp,
        )
        assertEquals(1f, collapsePlan.intermediate.horizontalProgress, 1e-4f)
        assertEquals(0.40f, collapsePlan.intermediate.verticalProgress, 1e-4f)
        assertEquals(60L, collapsePlan.finalDelayMillis)

        val expandPlan = AmMiniPlayerChromeMath.planTransition(
            compact = false,
            currentModel = AmMiniChromeFrame(horizontalProgress = 0.70f, verticalProgress = 0.60f),
            verticalTravelDp = 64.dp,
        )
        assertEquals(0.70f, expandPlan.intermediate.horizontalProgress, 1e-4f)
        assertEquals(0f, expandPlan.intermediate.verticalProgress, 1e-4f)
        assertEquals(60L, expandPlan.finalDelayMillis)
    }

    @Test
    fun `planTransition short travel at or under 15dp uses single critical spring with zero delay`() {
        val expectedSpring = AmResponseSpring(dampingRatio = 1.0f, responseSec = 0.35f)

        val exactBoundary = AmMiniPlayerChromeMath.planTransition(
            compact = true,
            currentModel = AmMiniChromeFrame(0f, 0f),
            verticalTravelDp = 15.dp,
        )
        assertEquals(AmMiniChromeFrame(1f, 1f), exactBoundary.intermediate)
        assertEquals(expectedSpring, exactBoundary.intermediateSpring)
        assertEquals(expectedSpring, exactBoundary.finalSpring)
        assertEquals(0L, exactBoundary.finalDelayMillis)

        val tinyTravel = AmMiniPlayerChromeMath.planTransition(
            compact = false,
            currentModel = AmMiniChromeFrame(1f, 1f),
            verticalTravelDp = 8.dp,
        )
        assertEquals(AmMiniChromeFrame(0f, 0f), tinyTravel.intermediate)
        assertEquals(expectedSpring, tinyTravel.intermediateSpring)
        assertEquals(expectedSpring, tinyTravel.finalSpring)
        assertEquals(0L, tinyTravel.finalDelayMillis)

        // Remaining vertical travel = |1 - 0.8| * 64 = 12.8dp <= 15dp
        val nearlySettled = AmMiniPlayerChromeMath.planTransition(
            compact = true,
            currentModel = AmMiniChromeFrame(0.9f, 0.8f),
            verticalTravelDp = 64.dp,
        )
        assertEquals(AmMiniChromeFrame(1f, 1f), nearlySettled.intermediate)
        assertEquals(expectedSpring, nearlySettled.intermediateSpring)
        assertEquals(expectedSpring, nearlySettled.finalSpring)
        assertEquals(0L, nearlySettled.finalDelayMillis)

        // Just above 15dp should still use the two-stage delayed plan.
        val justAboveBoundary = AmMiniPlayerChromeMath.planTransition(
            compact = true,
            currentModel = AmMiniChromeFrame(0f, 0f),
            verticalTravelDp = 15.1.dp,
        )
        assertEquals(60L, justAboveBoundary.finalDelayMillis)
    }

    // -------------------------------------------------------------------------
    // AmMiniPlayerChromeMath.resolveSwipeDirection
    // -------------------------------------------------------------------------

    @Test
    fun `resolveSwipeDirection commits on velocity threshold`() {
        assertEquals(1, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = -20f, widthPx = 800f, velocityXPxPerSec = -600f))
        assertEquals(-1, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = 20f, widthPx = 800f, velocityXPxPerSec = 600f))
        assertEquals(1, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = 0f, widthPx = 800f, velocityXPxPerSec = -520f))
        assertEquals(-1, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = 0f, widthPx = 800f, velocityXPxPerSec = 520f))
    }

    @Test
    fun `resolveSwipeDirection commits when drag distance reaches 42 percent of width`() {
        assertEquals(1, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = -420f, widthPx = 1000f, velocityXPxPerSec = 0f))
        assertEquals(-1, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = 420f, widthPx = 1000f, velocityXPxPerSec = 0f))
        assertEquals(1, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = -500f, widthPx = 1000f, velocityXPxPerSec = -100f))
        assertEquals(-1, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = 500f, widthPx = 1000f, velocityXPxPerSec = 100f))
    }

    @Test
    fun `resolveSwipeDirection snaps back on small drags below distance and velocity thresholds`() {
        assertEquals(0, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = -419f, widthPx = 1000f, velocityXPxPerSec = -519f))
        assertEquals(0, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = 419f, widthPx = 1000f, velocityXPxPerSec = 519f))
        assertEquals(0, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = -100f, widthPx = 1000f, velocityXPxPerSec = -200f))
        assertEquals(0, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = 0f, widthPx = 1000f, velocityXPxPerSec = 0f))
    }

    @Test
    fun `resolveSwipeDirection returns zero for degenerate widths and non-finite inputs`() {
        assertEquals(0, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = -500f, widthPx = 0f, velocityXPxPerSec = -800f))
        assertEquals(0, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = -500f, widthPx = 1f, velocityXPxPerSec = -800f))
        assertEquals(0, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = -500f, widthPx = -200f, velocityXPxPerSec = -800f))
        assertEquals(0, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = Float.NaN, widthPx = 800f, velocityXPxPerSec = -800f))
        assertEquals(0, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = -500f, widthPx = 800f, velocityXPxPerSec = Float.NaN))
        assertEquals(0, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = Float.POSITIVE_INFINITY, widthPx = 800f, velocityXPxPerSec = 0f))
        assertEquals(0, AmMiniPlayerChromeMath.resolveSwipeDirection(offsetPx = 0f, widthPx = 800f, velocityXPxPerSec = Float.NEGATIVE_INFINITY))
    }

    // -------------------------------------------------------------------------
    // AmResponseSpring.toSpringSpec
    // -------------------------------------------------------------------------

    @Test
    fun `AmResponseSpring toSpringSpec scales stiffness quadratically with slowMotionFactor and preserves damping`() {
        val springDef = AmResponseSpring(dampingRatio = 0.72f, responseSec = 0.36f)
        val normal = springDef.toSpringSpec(slowMotionFactor = 1.0f)
        val halfSpeed = springDef.toSpringSpec(slowMotionFactor = 0.5f)
        val quarterSpeed = springDef.toSpringSpec(slowMotionFactor = 0.25f)
        val doubleSpeed = springDef.toSpringSpec(slowMotionFactor = 2.0f)

        val expectedOmega = (2.0 * PI / 0.36).toFloat()
        val expectedBaseStiffness = expectedOmega * expectedOmega

        assertEquals(0.72f, normal.dampingRatio, 1e-5f)
        assertEquals(expectedBaseStiffness, normal.stiffness, 1e-2f)
        assertEquals(0.0005f, normal.visibilityThreshold ?: -1f, 1e-6f)

        assertEquals(normal.dampingRatio, halfSpeed.dampingRatio, 1e-5f)
        assertEquals(normal.stiffness * 0.25f, halfSpeed.stiffness, 1e-2f)

        assertEquals(normal.dampingRatio, quarterSpeed.dampingRatio, 1e-5f)
        assertEquals(normal.stiffness * 0.0625f, quarterSpeed.stiffness, 1e-2f)

        assertEquals(normal.dampingRatio, doubleSpeed.dampingRatio, 1e-5f)
        assertEquals(normal.stiffness * 4.0f, doubleSpeed.stiffness, 1e-1f)
    }

    @Test
    fun `AmResponseSpring toSpringSpec clamps extreme inputs safely`() {
        val clamped = AmResponseSpring(dampingRatio = 5.0f, responseSec = 0.001f).toSpringSpec(slowMotionFactor = 0.001f)
        assertEquals(2.0f, clamped.dampingRatio, 1e-5f)
        assertTrue(clamped.stiffness >= 0.5f)
        assertTrue(clamped.stiffness.isFinite())

        val lowDamp = AmResponseSpring(dampingRatio = 0.01f, responseSec = 10.0f).toSpringSpec(slowMotionFactor = 0.05f)
        assertEquals(0.2f, lowDamp.dampingRatio, 1e-5f)
        assertTrue(lowDamp.stiffness >= 0.5f)
    }

    private fun assertPoseEquals(expected: AmSkipTrianglePose, actual: AmSkipTrianglePose, delta: Float = 1e-4f) {
        assertEquals("position", expected.position, actual.position, delta)
        assertEquals("scale", expected.scale, actual.scale, delta)
        assertEquals("alpha", expected.alpha, actual.alpha, delta)
    }

    // -------------------------------------------------------------------------
    // computeSplitDockSearchRowGeometry & computeDockSearchImeLiftPx
    // -------------------------------------------------------------------------

    @Test
    fun `computeSplitDockSearchRowGeometry matches all 4 states and keeps constant 7dp gap during A to B morph`() {
        val width = 360f
        val circle = 54f
        val gap = 7f

        // State A (regular tab bar): wide left tab capsule + 7dp gap + 54dp search circle
        val stateA = computeSplitDockSearchRowGeometry(
            contentWidthDp = width,
            circleSizeDp = circle,
            gapDp = gap,
            compactBlend = 0f,
            searchBarExpand = 0f,
            searchCloseExpand = 0f,
            searchLeftHide = 0f,
        )
        assertEquals(width - circle - gap, stateA.leftCapsuleWidthDp, 1e-4f)
        assertEquals(1f, stateA.leftCapsuleAlpha, 1e-4f)
        assertEquals(width - circle, stateA.searchCapsuleStartDp, 1e-4f)
        assertEquals(circle, stateA.searchCapsuleWidthDp, 1e-4f)
        assertEquals(0f, stateA.searchContentAlpha, 1e-4f)
        assertEquals(0f, stateA.closeButtonAlpha, 1e-4f)

        // Mid-flight A <-> B morph: gap between left capsule right edge and search capsule left edge
        // must remain strictly constant at 7dp with zero overlap across every sample in [0f..1f].
        for (i in 0..40) {
            val t = i / 40f
            val frame = computeSplitDockSearchRowGeometry(
                contentWidthDp = width,
                circleSizeDp = circle,
                gapDp = gap,
                compactBlend = 0f,
                searchBarExpand = t,
                searchCloseExpand = 0f,
                searchLeftHide = 0f,
            )
            assertEquals("gap at t=$t", gap, frame.searchCapsuleStartDp - frame.leftCapsuleWidthDp, 1e-3f)
            assertEquals("right edge pinned at t=$t", width, frame.searchCapsuleStartDp + frame.searchCapsuleWidthDp, 1e-3f)
            assertTrue("search width >= circle at t=$t", frame.searchCapsuleWidthDp >= circle - 1e-3f)
        }

        // State B (Search Browse): 54dp left previous-tab circle + 7dp gap + wide search bar
        val stateB = computeSplitDockSearchRowGeometry(
            contentWidthDp = width,
            circleSizeDp = circle,
            gapDp = gap,
            compactBlend = 0f,
            searchBarExpand = 1f,
            searchCloseExpand = 0f,
            searchLeftHide = 0f,
        )
        assertEquals(circle, stateB.leftCapsuleWidthDp, 1e-4f)
        assertEquals(1f, stateB.leftCapsuleAlpha, 1e-4f)
        assertEquals(circle + gap, stateB.searchCapsuleStartDp, 1e-4f)
        assertEquals(width - circle - gap, stateB.searchCapsuleWidthDp, 1e-4f)
        assertEquals(1f, stateB.searchContentAlpha, 1e-4f)
        assertEquals(0f, stateB.closeButtonAlpha, 1e-4f)

        // State C (Search Active + Keyboard Open): left circle hidden, search bar starts at 0 + 7dp + close X circle
        val stateC = computeSplitDockSearchRowGeometry(
            contentWidthDp = width,
            circleSizeDp = circle,
            gapDp = gap,
            compactBlend = 0f,
            searchBarExpand = 1f,
            searchCloseExpand = 1f,
            searchLeftHide = 1f,
        )
        assertEquals(0f, stateC.leftCapsuleAlpha, 1e-4f)
        assertEquals(0f, stateC.searchCapsuleStartDp, 1e-4f)
        assertEquals(width - circle - gap, stateC.searchCapsuleWidthDp, 1e-4f)
        assertEquals(width - circle, stateC.closeButtonStartDp, 1e-4f)
        assertEquals(1f, stateC.closeButtonAlpha, 1e-4f)
        assertEquals(1f, stateC.closeButtonScale, 1e-4f)

        // State D (Search Active + Keyboard Closed): [left circle] + 7dp + [search bar] + 7dp + [X circle]
        val stateD = computeSplitDockSearchRowGeometry(
            contentWidthDp = width,
            circleSizeDp = circle,
            gapDp = gap,
            compactBlend = 0f,
            searchBarExpand = 1f,
            searchCloseExpand = 1f,
            searchLeftHide = 0f,
        )
        assertEquals(circle, stateD.leftCapsuleWidthDp, 1e-4f)
        assertEquals(1f, stateD.leftCapsuleAlpha, 1e-4f)
        assertEquals(circle + gap, stateD.searchCapsuleStartDp, 1e-4f)
        assertEquals(width - 2f * circle - 2f * gap, stateD.searchCapsuleWidthDp, 1e-4f)
        assertEquals(width - circle, stateD.closeButtonStartDp, 1e-4f)
        assertEquals(1f, stateD.closeButtonAlpha, 1e-4f)
    }

    @Test
    fun `computeDockSearchImeLiftPx is zero below navbar and increases smoothly above navbar`() {
        assertEquals(0, computeDockSearchImeLiftPx(imeBottomPx = 0, navBarBottomPx = 64, extraGapPx = 18))
        assertEquals(0, computeDockSearchImeLiftPx(imeBottomPx = 64, navBarBottomPx = 64, extraGapPx = 18))

        val tiny = computeDockSearchImeLiftPx(imeBottomPx = 66, navBarBottomPx = 64, extraGapPx = 18)
        val medium = computeDockSearchImeLiftPx(imeBottomPx = 264, navBarBottomPx = 64, extraGapPx = 18)
        val full = computeDockSearchImeLiftPx(imeBottomPx = 864, navBarBottomPx = 64, extraGapPx = 18)

        assertTrue("tiny lift stays close to excess without jump", tiny in 2..4)
        assertTrue("medium lift exceeds excess", medium > 200 && medium < 218)
        assertTrue("full keyboard lift approaches excess + extraGap", full in 815..818)
        assertTrue("strictly monotonic", tiny < medium && medium < full)
    }
}
