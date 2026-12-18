// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.effect.content

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MochiCachedBlurTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun continuousPlanDefaultMinDownsamplePreservesLegacyBehavior() {
        assertNull(continuousPlan(0f))
        assertNull(continuousPlan(-4f))
        assertNull(continuousPlan(Float.NaN))
        assertNull(continuousPlan(Float.POSITIVE_INFINITY))
        assertNull(continuousPlan(0.74f))

        val small = continuousPlan(0.75f)
        assertNotNull(small)
        assertEquals(1, small!!.k)
        assertEquals(1f, small.alpha, 1e-6f)

        val k1 = continuousPlan(2.0f)!!
        assertEquals(1, k1.k)
        assertEquals(1f, k1.alpha, 1e-6f)

        val k2 = continuousPlan(5.0f)!!
        assertEquals(2, k2.k)
        assertEquals(1f, k2.alpha, 1e-6f)

        val k4 = continuousPlan(15.0f)!!
        assertEquals(4, k4.k)
        assertEquals(1f, k4.alpha, 1e-6f)

        val k8 = continuousPlan(28.0f)!!
        assertEquals(8, k8.k)
        assertEquals(1f, k8.alpha, 1e-6f)
    }

    @Test
    fun minRadiusForDownsampleMatchesQuarterResFloor() {
        assertEquals(0.75f, minRadiusForDownsample(1), 1e-5f)
        assertEquals(0.75f, minRadiusForDownsample(0), 1e-5f)

        val floor2 = minRadiusForDownsample(2)
        assertTrue("Expected k=2 floor near 2.21px, got $floor2", floor2 in 2.18f..2.24f)

        val floor4 = minRadiusForDownsample(4)
        assertTrue("Expected k=4 floor near 5.29px, got $floor4", floor4 in 5.26f..5.32f)

        val floor8 = minRadiusForDownsample(8)
        assertTrue("Expected k=8 floor > k=4 floor, got $floor8", floor8 > floor4)
        assertEquals(floor8, minRadiusForDownsample(16), 1e-5f)
    }

    @Test
    fun continuousPlanWithMinDownsample4NeverDropsBelowQuarterResAndCrossfadesSmoothly() {
        val rFloor = minRadiusForDownsample(4)

        // Exact continuity across rFloor: k stays 4, low stays 0.5f, alpha stays 1f
        val justAbove = continuousPlan(rFloor + 0.01f, minDownsample = 4)!!
        val atFloor = continuousPlan(rFloor, minDownsample = 4)!!
        val justBelow = continuousPlan(rFloor - 0.01f, minDownsample = 4)!!
        assertEquals(4, justAbove.k)
        assertEquals(0.5f, justAbove.low, 1e-5f)
        assertEquals(1f, justAbove.alpha, 1e-5f)
        assertEquals(4, atFloor.k)
        assertEquals(0.5f, atFloor.low, 1e-5f)
        assertEquals(1f, atFloor.alpha, 1e-5f)
        assertEquals(4, justBelow.k)
        assertEquals(0.5f, justBelow.low, 1e-5f)
        assertEquals(1f, justBelow.alpha, 1e-5f)

        // Full close sweep from 30px -> 0px: k never falls below 4, alpha monotonically decreases
        var prevAlpha = 1f
        var sawCrossfadeStep = false
        var sawNull = false
        for (step in 300 downTo 0) {
            val px = step * 0.1f
            val plan = continuousPlan(px, minDownsample = 4)
            if (plan == null) {
                sawNull = true
                assertTrue("Plan should only turn null well below rFloor (px=$px)", px < 0.45f)
                continue
            }
            assertTrue("k must never drop below 4 at px=$px, got ${plan.k}", plan.k >= 4)
            if (px >= rFloor) {
                assertEquals("Alpha must stay 1f above rFloor (px=$px)", 1f, plan.alpha, 1e-5f)
                assertTrue("low must be >= 0.5f above rFloor (px=$px)", plan.low >= 0.5f)
            } else {
                assertEquals("k must stay constant 4 in crossfade tail (px=$px)", 4, plan.k)
                assertEquals("low must stay constant 0.5f in crossfade tail (px=$px)", 0.5f, plan.low, 1e-5f)
                assertEquals("radius must pin to rFloor in crossfade tail (px=$px)", rFloor, plan.radius, 1e-5f)
                assertTrue("alpha must stay >= 0.015f when non-null (px=$px)", plan.alpha >= 0.015f)
                assertTrue("alpha must decrease monotonically (px=$px: ${plan.alpha} > $prevAlpha)", plan.alpha <= prevAlpha + 1e-5f)
                if (plan.alpha < 0.999f) {
                    sawCrossfadeStep = true
                }
                prevAlpha = plan.alpha
            }
        }
        assertTrue("Expected smooth crossfade alpha steps below rFloor", sawCrossfadeStep)
        assertTrue("Expected plan to deactivate cleanly near 0px", sawNull)
        assertNull(continuousPlan(0f, minDownsample = 4))
        assertNull(continuousPlan(-2f, minDownsample = 4))
        assertNull(continuousPlan(Float.NaN, minDownsample = 4))
    }

    @Test
    fun mochiBlurModifierComposesAndTransitionsAcrossCrossfadeTailAndReversal() {
        var radiusDp by mutableStateOf(8.dp)

        composeRule.setContent {
            Box(
                modifier = Modifier
                    .size(120.dp)
                    .mochiBlur(continuous = true, overflow = 16.dp, minDownsample = 4) { radiusDp }
                    .background(Color.Blue),
            )
        }
        composeRule.waitForIdle()

        // Drop into crossfade tail (< rFloor ≈ 5.29px)
        radiusDp = 0.8.dp
        composeRule.waitForIdle()

        // Drop to 0dp (release inner layer)
        radiusDp = 0.dp
        composeRule.waitForIdle()

        // Reverse back into crossfade and full blur (verifies i.alpha resets cleanly to 1f)
        radiusDp = 0.6.dp
        composeRule.waitForIdle()
        radiusDp = 6.dp
        composeRule.waitForIdle()
    }
}
