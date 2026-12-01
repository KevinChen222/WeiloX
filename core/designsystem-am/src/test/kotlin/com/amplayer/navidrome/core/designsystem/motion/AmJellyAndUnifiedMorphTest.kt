package com.amplayer.navidrome.core.designsystem.motion

import androidx.compose.ui.geometry.Offset
import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the `:core:designsystem-am` [AmJellyPhysics] facade over `:core:jelly`:
 * 120Hz spring trajectories, boundary jelly deformations, overshoot decomposition,
 * nonlinear curves, rubber-band damping, and [AmMotionConfig] slow-motion scaling.
 */
class AmJellyAndUnifiedMorphTest {

    @Test
    fun expandSpringTrajectory_reachesTargetWithSubtleBoundaryJelly_andHorizontalLeadStaysMonotonic() {
        val rawSeries = AmJellyPhysics.simulateSpringTrajectory(
            start = 0f,
            target = 1f,
            profile = AmJellyPhysics.ContainerExpandProfile,
            durationSeconds = 0.9f,
            fps = 120,
        )
        val hxSeries = AmJellyPhysics.simulateSpringTrajectory(
            start = 0f,
            target = 1f,
            profile = AmJellyPhysics.ExpandHorizontalLeadProfile,
            durationSeconds = 0.9f,
            fps = 120,
        )

        var sawContainerExpandJelly = false
        var maxUpperBreach = 0f
        var prevHx = -1f

        for (i in rawSeries.indices) {
            val overshoot = AmJellyPhysics.decomposeOvershoot(rawSeries[i])
            assertTrue("clamped progress must stay in [0, 1]", overshoot.clamped in 0f..1f)
            assertTrue("upper breach must stay bounded", overshoot.upperBreach <= AmJellyPhysics.MAX_SPRING_BREACH + 1e-5f)
            assertEquals("expand should not produce lower breach", 0f, overshoot.lowerBreach, 1e-5f)

            val jelly = AmJellyPhysics.computeExpandBoundaryJelly(overshoot.upperBreach)
            if (jelly.scaleY > 1.0005f) {
                sawContainerExpandJelly = true
            }
            if (overshoot.upperBreach > maxUpperBreach) {
                maxUpperBreach = overshoot.upperBreach
            }

            // ExpandHorizontalLeadProfile is nearly critically damped -> no visible overshoot/jitter
            assertTrue(
                "Expand horizontal lead frame $i regressed noticeably ($prevHx -> ${hxSeries[i]})",
                hxSeries[i] >= prevHx - 0.002f,
            )
            assertTrue("Expand horizontal lead must not overshoot visibly", hxSeries[i] <= 1.005f)
            prevHx = hxSeries[i]
        }

        assertTrue("Container expand spring should exhibit subtle upper boundary jelly", sawContainerExpandJelly)
        assertTrue("Container expand spring should overshoot 1f slightly", maxUpperBreach > 0.002f)
        assertEquals(1f, rawSeries.last(), 0.01f)
        assertEquals(1f, hxSeries.last(), 0.01f)
    }

    @Test
    fun collapseSpringTrajectory_producesLowerBreachCushion_andHorizontalTrailLagsMonotonically() {
        val rawSeries = AmJellyPhysics.simulateSpringTrajectory(
            start = 1f,
            target = 0f,
            profile = AmJellyPhysics.ContainerCollapseProfile,
            durationSeconds = 1.0f,
            fps = 120,
        )
        val hxSeries = AmJellyPhysics.simulateSpringTrajectory(
            start = 1f,
            target = 0f,
            profile = AmJellyPhysics.CollapseHorizontalTrailProfile,
            durationSeconds = 1.0f,
            fps = 120,
        )

        var maxLowerBreach = 0f
        var sawCollapseScaleSquash = false
        var sawSympathyDockShift = false
        var sawHorizontalLagBehindVertical = false
        var prevHx = Float.POSITIVE_INFINITY

        for (i in rawSeries.indices) {
            val overshoot = AmJellyPhysics.decomposeOvershoot(rawSeries[i])
            assertTrue("clamped progress must stay in [0, 1]", overshoot.clamped in 0f..1f)
            assertTrue("lower breach must stay bounded", overshoot.lowerBreach <= AmJellyPhysics.MAX_SPRING_BREACH + 1e-5f)

            if (overshoot.lowerBreach > maxLowerBreach) {
                maxLowerBreach = overshoot.lowerBreach
            }

            val collapseJelly = AmJellyPhysics.computeCollapseBoundaryJelly(overshoot.lowerBreach)
            if (collapseJelly.scaleX > 1.001f && collapseJelly.scaleY < 0.999f && collapseJelly.translationYDp > 0.5f) {
                sawCollapseScaleSquash = true
            }

            val sympathy = AmJellyPhysics.computeSympathyJelly(overshoot.lowerBreach)
            if (sympathy.translationYDp > 0.2f && sympathy.scaleX > 1.0005f) {
                sawSympathyDockShift = true
            }

            // Horizontal trail lags smoothly behind vertical descent with zero rightward jitter
            assertTrue(
                "Collapse horizontal trail frame $i jerked upward ($prevHx -> ${hxSeries[i]})",
                hxSeries[i] <= prevHx + 0.002f,
            )
            if (rawSeries[i] in 0.2f..0.7f && hxSeries[i] > rawSeries[i] + 0.08f) {
                sawHorizontalLagBehindVertical = true
            }
            prevHx = hxSeries[i]
        }

        assertTrue("Collapse spring must breach below 0f for landing cushion", maxLowerBreach > 0.005f)
        assertTrue("Collapse boundary jelly must widen X, squash Y, and shift down", sawCollapseScaleSquash)
        assertTrue("Dock sympathy jelly must respond to lower breach", sawSympathyDockShift)
        assertTrue("Horizontal trail must lag behind vertical collapse in mid-flight", sawHorizontalLagBehindVertical)
        assertEquals(0f, rawSeries.last(), 0.01f)
        assertEquals(0f, hxSeries.last(), 0.02f)
    }

    @Test
    fun miniPlayerProfiles_andMotionConfigSlowMotionScaling_followQuadraticStiffnessLaw() {
        val defaultExpand = AmJellyPhysics.MiniPlayerExpandProfile.toSpringSpec(AmMotionConfig.Default)
        val halfSpeedExpand = AmJellyPhysics.MiniPlayerExpandProfile.toSpringSpec(
            AmMotionConfig(slowMotionFactor = 0.5f),
        )
        assertEquals(AmJellyPhysics.MiniPlayerExpandProfile.dampingRatio, defaultExpand.dampingRatio, 1e-5f)
        assertEquals(AmJellyPhysics.MiniPlayerExpandProfile.stiffness, defaultExpand.stiffness, 1e-3f)
        assertEquals(defaultExpand.stiffness * 0.25f, halfSpeedExpand.stiffness, 1e-3f)

        val quickSeries = AmJellyPhysics.simulateSpringTrajectory(
            start = 0.25f,
            target = 0f,
            profile = AmJellyPhysics.MiniPlayerQuickSettleProfile,
            durationSeconds = 0.45f,
            fps = 120,
        )
        assertEquals(0f, quickSeries.last(), 0.005f)
        assertTrue(
            "Quick-settle profile must stay crisp with minimal undershoot",
            quickSeries.min() >= -0.02f,
        )
    }

    @Test
    fun nonlinearCurves_andRubberBandDamping_preserveBoundaryAndContinuityInvariants() {
        assertEquals(0f, AmJellyPhysics.smoothstep(-0.5f), 1e-5f)
        assertEquals(0.5f, AmJellyPhysics.smoothstep(0.5f), 1e-5f)
        assertEquals(1f, AmJellyPhysics.smoothstep(1.5f), 1e-5f)

        assertEquals(0f, AmJellyPhysics.smootherstep(-0.2f), 1e-5f)
        assertEquals(0.5f, AmJellyPhysics.smootherstep(0.5f), 1e-5f)
        assertEquals(1f, AmJellyPhysics.smootherstep(1.2f), 1e-5f)

        assertEquals(0f, AmJellyPhysics.cubicBezier1D(0f, 0.56f, 0.94f), 1e-5f)
        assertEquals(1f, AmJellyPhysics.cubicBezier1D(1f, 0.56f, 0.94f), 1e-5f)
        assertTrue(AmJellyPhysics.cubicBezier1D(0.5f, 0.56f, 0.94f) > 0.5f)

        val qMid = AmJellyPhysics.quadraticBezier2D(
            p0 = Offset(0f, 0f),
            control = Offset(0f, 100f),
            p2 = Offset(100f, 100f),
            t = 0.5f,
        )
        assertEquals(25f, qMid.x, 1e-4f)
        assertEquals(75f, qMid.y, 1e-4f)

        assertEquals(0f, AmJellyPhysics.rubberBand(0f, maxBreach = 0.1f), 1e-5f)
        val damped = AmJellyPhysics.rubberBand(10f, maxBreach = 0.1f)
        assertTrue("Rubber band must stay strictly below maxBreach", damped in 0.05f..0.1f)

        assertEquals(0.42f, AmJellyPhysics.applyNormalizedDragRubberBand(0.42f), 1e-5f)
        val topDamped = AmJellyPhysics.applyNormalizedDragRubberBand(1.8f)
        assertTrue(topDamped > 1f && topDamped <= 1f + AmJellyPhysics.MAX_DRAG_BREACH)
        val bottomDamped = AmJellyPhysics.applyNormalizedDragRubberBand(-0.8f)
        assertTrue(bottomDamped < 0f && bottomDamped >= -AmJellyPhysics.MAX_DRAG_BREACH)
    }
}
