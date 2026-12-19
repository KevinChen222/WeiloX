package com.amplayer.navidrome.core.jelly

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JellyPhysicsAndBloomTest {

    @Test
    fun timeScale_scalesStiffnessQuadraticallyAndClampsNonFinite() {
        assertEquals(100f, JellyTimeScale.effectiveSpringStiffness(100f, 1.0f), 0.001f)
        assertEquals(25f, JellyTimeScale.effectiveSpringStiffness(100f, 0.5f), 0.001f)
        assertEquals(6.25f, JellyTimeScale.effectiveSpringStiffness(100f, 0.25f), 0.001f)
        assertEquals(100f, JellyTimeScale.effectiveSpringStiffness(100f, Float.NaN), 0.001f)
        assertEquals(JellyTimeScale.MIN_BASE_STIFFNESS, JellyTimeScale.effectiveSpringStiffness(Float.NaN, 1.0f), 0.001f)
        assertTrue(JellyTimeScale.effectiveSpringStiffness(1f, 0.05f) >= JellyTimeScale.MIN_EFFECTIVE_STIFFNESS)
    }

    @Test
    fun timeScale_scalesDurationInverselyWithBounds() {
        assertEquals(250, JellyTimeScale.scaleDurationMs(250, 1.0f))
        assertEquals(500, JellyTimeScale.scaleDurationMs(250, 0.5f))
        assertEquals(1000, JellyTimeScale.scaleDurationMs(250, 0.25f))
        assertEquals(250, JellyTimeScale.scaleDurationMs(250, Float.POSITIVE_INFINITY))
        assertEquals(1400, JellyTimeScale.scaleDurationMs(250, 0.05f, minMs = 90, maxMs = 1400))
    }

    @Test
    fun rubberBand_isMonotonicBoundedAndHandlesInvalidInputs() {
        assertEquals(0f, JellyPhysics.rubberBand(0f, 0.09f), 0.0001f)
        assertEquals(0f, JellyPhysics.rubberBand(-5f, 0.09f), 0.0001f)
        assertEquals(0f, JellyPhysics.rubberBand(Float.NaN, 0.09f), 0.0001f)
        val a = JellyPhysics.rubberBand(0.1f, 0.09f)
        val b = JellyPhysics.rubberBand(0.5f, 0.09f)
        val c = JellyPhysics.rubberBand(50f, 0.09f)
        assertTrue(a > 0f && a < b && b < c && c <= 0.09f)
    }

    @Test
    fun overshootDecompositionAndBoundaryJelly_preserveContainmentAndVolume() {
        val rest = JellyPhysics.decomposeOvershoot(0.5f)
        assertEquals(0.5f, rest.clamped, 0.0001f)
        assertEquals(0f, rest.upperBreach, 0.0001f)
        assertEquals(0f, rest.lowerBreach, 0.0001f)

        val upper = JellyPhysics.decomposeOvershoot(1.08f)
        assertEquals(1f, upper.clamped, 0.0001f)
        assertEquals(0.08f, upper.upperBreach, 0.0001f)
        val expandJelly = JellyPhysics.computeExpandBoundaryJelly(upper.upperBreach)
        assertTrue(expandJelly.translationYDp < 0f)
        assertTrue(expandJelly.scaleY > 1f && expandJelly.scaleX > 1f)

        val lower = JellyPhysics.decomposeOvershoot(-0.08f)
        assertEquals(0f, lower.clamped, 0.0001f)
        assertEquals(0.08f, lower.lowerBreach, 0.0001f)
        val collapseJelly = JellyPhysics.computeCollapseBoundaryJelly(lower.lowerBreach)
        assertTrue(collapseJelly.translationYDp > 0f)
        assertTrue(collapseJelly.scaleX > 1f && collapseJelly.scaleY < 1f)
    }

    @Test
    fun quadraticBezierAndSimulator_convergeCleanlyAt120Hz() {
        val mid = JellyPhysics.quadraticBezier2D(Offset(0f, 0f), Offset(0f, 100f), Offset(100f, 100f), 0.5f)
        assertEquals(25f, mid.x, 0.001f)
        assertEquals(75f, mid.y, 0.001f)

        val openTraj = JellyPhysics.simulateSpringTrajectory(
            start = 0f,
            target = 1f,
            profile = JellyPhysics.ElasticBloomOpenProfile,
            durationSeconds = 0.8f,
            fps = 120,
        )
        assertTrue("Underdamped elastic bloom should exhibit subtle overshoot > 1.0", openTraj.max() > 1.02f)
        assertTrue("Overshoot should remain controlled < 1.15", openTraj.max() < 1.15f)
        assertEquals(1f, openTraj.last(), 0.005f)
    }

    @Test
    fun bloomTransition_openingHasAsymmetricLeadOvershootAndSynchronizedGlassWeight() {
        val atZero = JellyBloomMath.computeFrame(
            rawProgress = 0f,
            phase = JellyTransitionPhase.OPENING,
            pivotX = 0.85f,
            pivotY = 0.08f,
            flipUpward = false,
        )
        assertEquals(0f, atZero.containerAlpha, 0.001f)
        assertEquals(0f, atZero.contentRevealAlpha, 0.001f)
        assertEquals(0f, atZero.glassOpticsWeight, 0.001f)
        assertTrue(atZero.scaleX < 0.7f && atZero.scaleY < atZero.scaleX)

        val mid = JellyBloomMath.computeFrame(
            rawProgress = 0.45f,
            phase = JellyTransitionPhase.OPENING,
            pivotX = 0.85f,
            pivotY = 0.08f,
            flipUpward = false,
        )
        assertTrue("Container should already be visible mid-bloom", mid.containerAlpha > 0.9f)
        assertTrue("Glass optics should ramp in smoothly", mid.glassOpticsWeight in 0.5f..1.0f)
        assertTrue("X should lead Y slightly during opening", mid.scaleX > mid.scaleY)

        val overshoot = JellyBloomMath.computeFrame(
            rawProgress = 1.06f,
            phase = JellyTransitionPhase.OPENING,
            pivotX = 0.85f,
            pivotY = 0.08f,
            flipUpward = false,
        )
        assertTrue("Overshoot should gently expand scale past 1.0", overshoot.scaleX > 1.0f && overshoot.scaleY > 1.0f)
        assertEquals(1f, overshoot.containerAlpha, 0.001f)
        assertEquals(1f, overshoot.contentRevealAlpha, 0.001f)
        assertEquals(1f, overshoot.glassOpticsWeight, 0.001f)

        val settled = JellyBloomMath.computeFrame(
            rawProgress = 1f,
            phase = JellyTransitionPhase.OPENING,
            pivotX = 0.85f,
            pivotY = 0.08f,
            flipUpward = false,
        )
        assertEquals(1f, settled.scaleX, 0.0001f)
        assertEquals(1f, settled.scaleY, 0.0001f)
        assertEquals(0f, settled.translationXDp, 0.0001f)
        assertEquals(0f, settled.translationYDp, 0.0001f)
    }

    @Test
    fun bloomTransition_midFlightReversalIsContinuousAndNormalCloseNeverOvershootsPastOne() {
        // Normal close trajectory from settled 1.0 -> 0.0 must never rise above 1.0
        val closeTraj = JellyPhysics.simulateSpringTrajectory(
            start = 1f,
            target = 0f,
            profile = JellyPhysics.ElasticBloomCloseProfile,
            durationSeconds = 0.7f,
            fps = 120,
        )
        assertTrue("Normal close trajectory must never exceed 1.0", closeTraj.max() <= 1.0001f)
        assertEquals(0f, closeTraj.last(), 0.005f)
        for (p in closeTraj) {
            val frame = JellyBloomMath.computeFrame(
                rawProgress = p,
                phase = JellyTransitionPhase.CLOSING,
                pivotX = 0.5f,
                pivotY = 1.0f,
                flipUpward = true,
            )
            assertTrue("Normal close must not expand past 1.0", frame.scaleX <= 1.0001f && frame.scaleY <= 1.0001f)
        }

        // Mid-flight reversal (including mid-overshoot 1.06f) must have zero 1-frame discontinuity
        for (probe in listOf(0.0f, 0.25f, 0.5f, 0.78f, 1.0f, 1.06f)) {
            val openFrame = JellyBloomMath.computeFrame(
                rawProgress = probe,
                phase = JellyTransitionPhase.OPENING,
                pivotX = 0.85f,
                pivotY = 0.1f,
                flipUpward = false,
            )
            val closeFrame = JellyBloomMath.computeFrame(
                rawProgress = probe,
                phase = JellyTransitionPhase.CLOSING,
                pivotX = 0.85f,
                pivotY = 0.1f,
                flipUpward = false,
            )
            assertEquals("scaleX continuous at p=$probe", openFrame.scaleX, closeFrame.scaleX, 0.0001f)
            assertEquals("scaleY continuous at p=$probe", openFrame.scaleY, closeFrame.scaleY, 0.0001f)
            assertEquals("containerAlpha continuous at p=$probe", openFrame.containerAlpha, closeFrame.containerAlpha, 0.0001f)
            assertEquals("contentRevealAlpha continuous at p=$probe", openFrame.contentRevealAlpha, closeFrame.contentRevealAlpha, 0.0001f)
            assertEquals("glassOpticsWeight continuous at p=$probe", openFrame.glassOpticsWeight, closeFrame.glassOpticsWeight, 0.0001f)
        }

        val reduced = JellyBloomMath.computeFrame(
            rawProgress = 0f,
            phase = JellyTransitionPhase.OPENING,
            pivotX = Float.NaN,
            pivotY = Float.POSITIVE_INFINITY,
            flipUpward = true,
            reducedMotion = true,
        )
        assertTrue("Reduced motion starts near 1.0 scale", reduced.scaleX > 0.80f && reduced.scaleY > 0.80f)
        assertEquals(0.5f, reduced.pivotX, 0.001f)
        assertEquals(1.0f, reduced.pivotY, 0.001f)
    }

    @Test
    fun jellyBloomOverlayTransition_scalesSpringStiffnessWithTimeScale() {
        val transition: JellyOverlayTransition = JellyBloomOverlayTransition()
        val realTimeSpec = transition.openAnimationSpec(timeScale = 1.0f) as androidx.compose.animation.core.SpringSpec<Float>
        val slowMoSpec = transition.openAnimationSpec(timeScale = 0.25f) as androidx.compose.animation.core.SpringSpec<Float>
        assertEquals(realTimeSpec.dampingRatio, slowMoSpec.dampingRatio, 0.0001f)
        assertEquals(realTimeSpec.stiffness * 0.0625f, slowMoSpec.stiffness, 0.01f)

        val frame = transition.computeFrame(
            JellyOverlayTransitionContext(
                rawProgress = 0.5f,
                phase = JellyTransitionPhase.OPENING,
                isAnchored = true,
                flipUpward = false,
                defaultPivotX = 0.85f,
                defaultPivotY = 0.1f,
                densityPxPerDp = 3f,
                reducedMotion = false,
            ),
        )
        assertTrue(frame.scaleX > frame.scaleY)
        assertTrue(frame.glassOpticsWeight in 0.5f..1.0f)
        assertTrue(frame.backdropRecedeScale in 0.96f..1.0f)
    }

    @Test
    fun restSingletonsAndDefaultSpringSpec_areReusedWithoutAllocation() {
        assertSame(JellyOvershoot.Zero, JellyPhysics.decomposeOvershoot(0f))
        assertSame(JellyOvershoot.Zero, JellyPhysics.decomposeOvershoot(Float.NaN))
        assertSame(JellyOvershoot.One, JellyPhysics.decomposeOvershoot(1f))
        assertSame(JellyDeformation.Rest, JellyPhysics.computeExpandBoundaryJelly(0f))
        assertSame(JellyDeformation.Rest, JellyPhysics.computeCollapseBoundaryJelly(0f))
        assertSame(JellyDeformation.Rest, JellyPhysics.computeSympathyJelly(0f))
        assertSame(JellyDeformation.Rest, JellyPhysics.computeSympathyJelly(0.05f, intensity = 0f))
        assertSame(
            JellyPhysics.ContainerExpandProfile.toSpringSpec(),
            JellyPhysics.ContainerExpandProfile.toSpringSpec(JellyTimeScale.DEFAULT_TIME_SCALE),
        )
    }
}
