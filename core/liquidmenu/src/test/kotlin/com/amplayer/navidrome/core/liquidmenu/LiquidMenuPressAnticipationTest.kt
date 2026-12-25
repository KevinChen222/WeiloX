package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidMenuPressAnticipationTest {

    @Test
    fun `wash peaks around 32 percent hold progress and recovers toward crisp before launch`() {
        for (isDark in listOf(false, true)) {
            val rest = computeLiquidMenuAnticipationVisualState(0f, isDarkSurface = isDark)
            val early = computeLiquidMenuAnticipationVisualState(0.16f, isDarkSurface = isDark)
            val peak = computeLiquidMenuAnticipationVisualState(
                LIQUID_MENU_ANTICIPATION_WASH_PEAK_PROGRESS,
                isDarkSurface = isDark,
            )
            val recovering = computeLiquidMenuAnticipationVisualState(0.65f, isDarkSurface = isDark)
            val launch = computeLiquidMenuAnticipationVisualState(1f, isDarkSurface = isDark)

            assertEquals(0f, rest.highlightWashAlpha, 1e-4f)
            assertTrue(peak.highlightWashAlpha > early.highlightWashAlpha)
            assertTrue(peak.highlightWashAlpha > recovering.highlightWashAlpha)
            assertTrue(recovering.highlightWashAlpha > launch.highlightWashAlpha)
            assertTrue(launch.highlightWashAlpha < peak.highlightWashAlpha * 0.25f)
        }
    }

    @Test
    fun `scale expands monotonically from 1_00 to 1_059 without inward shrink and eases out near launch`() {
        val samplePoints = listOf(0f, 0.05f, 0.16f, 0.32f, 0.50f, 0.68f, 0.85f, 1f)
        val states = samplePoints.map { computeLiquidMenuAnticipationVisualState(it) }

        assertEquals(1f, states.first().scale, 1e-4f)
        assertEquals(LIQUID_MENU_ANTICIPATION_MAX_SCALE, states.last().scale, 1e-4f)
        assertEquals(180f / 170f, states.last().scale, 1e-4f)

        for (i in 1 until states.size) {
            assertTrue(
                "Scale must never shrink: p=${samplePoints[i]} had ${states[i].scale} < ${states[i - 1].scale}",
                states[i].scale >= states[i - 1].scale,
            )
            assertTrue(states[i].scale >= 1f)
        }

        // Mid-section expansion rate exceeds final tail rate (ease-out tail before launch).
        val midSlope = computeLiquidMenuAnticipationVisualState(0.55f).scale -
            computeLiquidMenuAnticipationVisualState(0.35f).scale
        val tailSlope = computeLiquidMenuAnticipationVisualState(1.00f).scale -
            computeLiquidMenuAnticipationVisualState(0.80f).scale
        assertTrue("Expected ease-out tail ($tailSlope < $midSlope)", tailSlope < midSlope)
    }

    @Test
    fun `exterior shadow deepens early and holds steady before launch`() {
        val rest = computeLiquidMenuAnticipationVisualState(0f)
        val mid = computeLiquidMenuAnticipationVisualState(0.35f)
        val settled = computeLiquidMenuAnticipationVisualState(0.72f)
        val launch = computeLiquidMenuAnticipationVisualState(1f)

        assertEquals(0f, rest.shadowStrength, 1e-4f)
        assertTrue(mid.shadowStrength > 0.35f)
        assertEquals(1f, settled.shadowStrength, 1e-4f)
        assertEquals(1f, launch.shadowStrength, 1e-4f)
        assertEquals(settled.shadowRadiusDp, launch.shadowRadiusDp, 1e-4f)
    }

    @Test
    fun `lifted bounds project outward from center pivot matching 170 to 180 square`() {
        val resting = Rect(left = 20f, top = 593f, right = 190f, bottom = 763f)
        val lifted = computeAnticipationLiftedBounds(resting, LIQUID_MENU_ANTICIPATION_MAX_SCALE)

        assertEquals(15f, lifted.left, 0.05f)
        assertEquals(195f, lifted.right, 0.05f)
        assertEquals(180f, lifted.width, 0.05f)
        assertEquals(180f, lifted.height, 0.05f)
        assertEquals(resting.center.x, lifted.center.x, 1e-3f)
        assertEquals(resting.center.y, lifted.center.y, 1e-3f)
    }

    @Test
    fun `state freeze snapReset and stopAnimation restore clean resting state`() = runBlocking {
        val state = LiquidMenuPressAnticipationState()
        assertEquals(0f, state.progress, 1e-4f)
        assertEquals(1f, state.currentScale, 1e-4f)

        state.freezeForOpen()
        assertTrue(state.isFrozenForOpen)

        state.stopAnimation()
        assertFalse(state.isFrozenForOpen)

        state.snapReset(this)
        assertFalse(state.isFrozenForOpen)
        assertEquals(0f, state.progress, 1e-4f)
        assertEquals(1f, state.currentScale, 1e-4f)
    }
}
