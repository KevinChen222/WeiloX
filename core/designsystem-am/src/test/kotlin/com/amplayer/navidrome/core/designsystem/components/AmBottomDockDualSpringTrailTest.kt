package com.amplayer.navidrome.core.designsystem.components

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.effect.elastic.rubberBand

class AmBottomDockDualSpringTrailTest {

    private val dt120Hz = 1f / 120f

    @Test
    fun `dual-spring trail lags primary indicator, stretches capsule, thins cross-axis within 16 percent, and settles cleanly`() {
        val state = AmTabDualSpringState(initialPos = 0f)
        var maxSpan = 0f
        var minHeightThinning = 1f
        var maxPos = 0f
        var sawTailLag = false

        var snap = state.step(target = 1f, dtSeconds = dt120Hz, held = false)
        for (i in 1..240) {
            snap = state.step(target = 1f, dtSeconds = dt120Hz, held = false)
            maxPos = maxOf(maxPos, snap.pos)
            if (snap.pos > 0.20f && snap.pos < 0.85f && snap.tail < snap.pos - 0.04f) {
                sawTailLag = true
            }
            val geom = AmTabLensMath.computeTrailIndicatorGeometry(
                headPos = snap.pos,
                tailPos = snap.tail,
                trailFactor = AmTabLensMath.TAB_TRAIL_FRACTION,
            )
            maxSpan = maxOf(maxSpan, geom.trailSpan)
            minHeightThinning = minOf(minHeightThinning, geom.heightThinningScale)
            assertTrue(
                "Cross-axis thinning must never exceed 16% (got ${geom.heightThinningScale})",
                geom.heightThinningScale >= 1f - AmTabLensMath.TAB_MAX_CROSS_AXIS_THINNING - 1e-5f,
            )
            assertTrue("Width multiplier stays >= 1f", geom.widthMultiplier >= 1f)
        }

        assertTrue("Trailing ghost spring must lag behind primary head during tab switch", sawTailLag)
        assertTrue("Dual-spring motion should elongate indicator (maxSpan=$maxSpan)", maxSpan > 0.05f)
        assertTrue("Elongation should thin cross-axis gently (minHeight=$minHeightThinning)", minHeightThinning < 1f)
        assertTrue("Primary 0.42s/0.72 spring exhibits subtle organic overshoot (> 1.01)", maxPos > 1.01f)
        assertTrue("Dual-spring state must converge cleanly to rest", snap.isAtRest)
        assertEquals(1f, snap.pos, 1e-4f)
        assertEquals(1f, snap.tail, 1e-4f)
        assertEquals(0f, snap.velocity, 1e-4f)

        val restGeom = AmTabLensMath.computeTrailIndicatorGeometry(snap.pos, snap.tail)
        assertEquals(1f, restGeom.centerProgress, 1e-4f)
        assertEquals(1f, restGeom.widthMultiplier, 1e-4f)
        assertEquals(1f, restGeom.heightThinningScale, 1e-4f)
        assertEquals(0f, restGeom.trailSpan, 1e-4f)
    }

    @Test
    fun `held dual-spring tracks tighter than released spring and respects JellyTimeScale and reduceMotion`() {
        val heldState = AmTabDualSpringState(initialPos = 0f)
        val releasedState = AmTabDualSpringState(initialPos = 0f)

        var heldSnap = AmTabDualSpringSnapshot(0f, 0f, 0f, true)
        var releasedSnap = AmTabDualSpringSnapshot(0f, 0f, 0f, true)
        repeat(12) { // 100ms @ 120Hz
            heldSnap = heldState.step(target = 1f, dtSeconds = dt120Hz, held = true)
            releasedSnap = releasedState.step(target = 1f, dtSeconds = dt120Hz, held = false)
        }
        assertTrue(
            "Held spring (0.22s/0.86) must track faster than released spring (0.42s/0.72): held=${heldSnap.pos}, released=${releasedSnap.pos}",
            heldSnap.pos > releasedSnap.pos + 0.10f,
        )

        // JellyTimeScale 0.5x stretches motion cleanly by 2x
        val normalSpeed = AmTabDualSpringState(initialPos = 0f)
        val halfSpeed = AmTabDualSpringState(initialPos = 0f)
        var normalSnap = AmTabDualSpringSnapshot(0f, 0f, 0f, true)
        var halfSnap = AmTabDualSpringSnapshot(0f, 0f, 0f, true)
        repeat(15) { normalSnap = normalSpeed.step(1f, dt120Hz, held = false, timeScale = 1.0f) }
        repeat(30) { halfSnap = halfSpeed.step(1f, dt120Hz, held = false, timeScale = 0.5f) }
        assertEquals(normalSnap.pos, halfSnap.pos, 0.02f)
        assertEquals(normalSnap.tail, halfSnap.tail, 0.02f)

        // ReduceMotion snaps immediately with zero trail and zero overshoot
        val reducedState = AmTabDualSpringState(initialPos = 0f)
        val reducedSnap = reducedState.step(target = 1f, dtSeconds = dt120Hz, held = false, reduceMotion = true)
        assertEquals(1f, reducedSnap.pos, 1e-5f)
        assertEquals(1f, reducedSnap.tail, 1e-5f)
        assertEquals(0f, reducedSnap.velocity, 1e-5f)
        assertTrue(reducedSnap.isAtRest)
    }

    @Test
    fun `endpoint rubberBand matches Mochi rubberBand 0_35f and bounds subtle track follow within 4dp by 2dp`() {
        val width = 420f
        val pad = 10f // usable 400f -> 2 slots of 200f; centers at 110f and 310f

        assertEquals(0f, AmTabLensMath.computeRubberBandDragProgress(110f, width, 2, pad), 1e-4f)
        assertEquals(0.5f, AmTabLensMath.computeRubberBandDragProgress(210f, width, 2, pad), 1e-4f)
        assertEquals(1f, AmTabLensMath.computeRubberBandDragProgress(310f, width, 2, pad), 1e-4f)

        val expectedLeft = rubberBand(-1.5f, 1f, AmTabLensMath.TAB_ENDPOINT_RUBBERBAND_MAX)
        val actualLeft = AmTabLensMath.applyEndpointRubberBand(-1.5f, tabCount = 2)
        assertEquals(expectedLeft, actualLeft, 1e-5f)
        assertTrue(actualLeft < 0f && actualLeft > -AmTabLensMath.TAB_ENDPOINT_RUBBERBAND_MAX)

        val extremeRight = AmTabLensMath.computeRubberBandDragProgress(20_000f, width, 2, pad)
        assertTrue(
            "Extreme right drag must stay strictly bounded below 1 + 0.35 (got $extremeRight)",
            extremeRight > 1f && extremeRight < 1f + AmTabLensMath.TAB_ENDPOINT_RUBBERBAND_MAX,
        )

        // Track follow strictly bounded inside <= 4dp x 2dp (12px x 6px @ 3x)
        val density = 3f
        val maxX = AmTabLensMath.TAB_TRACK_MAX_FOLLOW_X_DP * density
        val maxY = AmTabLensMath.TAB_TRACK_MAX_FOLLOW_Y_DP * density
        assertEquals(4f, AmTabLensMath.TAB_TRACK_MAX_FOLLOW_X_DP, 1e-4f)
        assertEquals(2f, AmTabLensMath.TAB_TRACK_MAX_FOLLOW_Y_DP, 1e-4f)

        val followRightDown = AmTabLensMath.computeSubtleTrackFollow(
            dragDxPx = 5_000f,
            dragDyPx = 5_000f,
            containerWidthPx = 600f,
            containerHeightPx = 162f,
            maxFollowXPx = maxX,
            maxFollowYPx = maxY,
        )
        val followLeftUp = AmTabLensMath.computeSubtleTrackFollow(
            dragDxPx = -5_000f,
            dragDyPx = -5_000f,
            containerWidthPx = 600f,
            containerHeightPx = 162f,
            maxFollowXPx = maxX,
            maxFollowYPx = maxY,
        )
        assertTrue(followRightDown.x > 0f && followRightDown.x < maxX)
        assertTrue(followRightDown.y > 0f && followRightDown.y < maxY)
        assertEquals(-followRightDown.x, followLeftUp.x, 1e-4f)
        assertEquals(-followRightDown.y, followLeftUp.y, 1e-4f)

        // Label crossfade weight transitions smoothly 0..1 across tabs
        assertEquals(1f, AmTabLensMath.computeTabLabelSelectionWeight(0f, 0), 1e-4f)
        assertEquals(0f, AmTabLensMath.computeTabLabelSelectionWeight(0f, 1), 1e-4f)
        assertEquals(0.5f, AmTabLensMath.computeTabLabelSelectionWeight(0.5f, 0), 1e-4f)
        assertEquals(0.5f, AmTabLensMath.computeTabLabelSelectionWeight(0.5f, 1), 1e-4f)
        assertEquals(0f, AmTabLensMath.computeTabLabelSelectionWeight(1f, 0), 1e-4f)
        assertEquals(1f, AmTabLensMath.computeTabLabelSelectionWeight(1f, 1), 1e-4f)
        assertFalse(abs(AmTabLensMath.computeTabLabelSelectionWeight(Float.NaN, 0)) > 0f)
    }
}
