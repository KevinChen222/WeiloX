package com.amplayer.navidrome.core.designsystem.components

import com.amplayer.navidrome.core.designsystem.theme.convertCaSpring
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmPlaybackAndEqualizerMotionTest {

    private val expectedBarHeights = arrayOf(
        floatArrayOf(0.490f, 0.510f, 0.429f, 0.789f, 0.655f, 0.310f, 0.473f, 0.510f, 0.532f, 0.688f, 0.709f, 0.490f),
        floatArrayOf(0.770f, 0.480f, 0.770f, 0.552f, 0.451f, 0.461f, 0.881f, 0.700f, 0.907f, 0.534f, 0.519f, 0.770f),
        floatArrayOf(0.600f, 0.680f, 0.580f, 0.829f, 0.680f, 0.790f, 0.614f, 0.880f, 0.571f, 0.829f, 0.620f, 0.600f),
        floatArrayOf(0.330f, 0.589f, 0.680f, 0.469f, 0.937f, 0.599f, 0.717f, 0.520f, 0.688f, 0.440f, 0.730f, 0.330f),
        floatArrayOf(0.400f, 0.240f, 0.489f, 0.570f, 0.421f, 0.339f, 0.250f, 0.720f, 0.290f, 0.588f, 0.501f, 0.400f),
    )

    @Test
    fun `convertCaSpring matches Music app calibrated constants`() {
        val standardSlide = convertCaSpring(mass = 2f, stiffness = 300f, damping = 30f)
        assertEquals(0.6124f, standardSlide.dampingRatio, 1e-4f)
        assertEquals(150f, standardSlide.stiffness, 1e-4f)

        val snapIn = convertCaSpring(mass = 1f, stiffness = 845.74f, damping = 58.1632f)
        assertEquals(1.0f, snapIn.dampingRatio, 1e-4f)
        assertEquals(845.74f, snapIn.stiffness, 1e-4f)
    }

    @Test
    fun `BouncyBars tables are closed loops with twelve frames per bar`() {
        assertEquals(12, BOUNCY_BARS_KEY_TIMES.size)
        assertEquals(5, BOUNCY_BARS_BAR_HEIGHTS.size)
        assertEquals(5, expectedBarHeights.size)

        BOUNCY_BARS_BAR_HEIGHTS.forEachIndexed { barIndex, heights ->
            assertEquals(12, heights.size)
            assertEquals("bar $barIndex must close its loop", heights.first(), heights.last(), 1e-6f)
        }
    }

    @Test
    fun `sampleBouncyBarHeight hits exact keyframes and wraps cleanly over 2_66 seconds`() {
        for (barIndex in 0..4) {
            assertEquals(
                "bar $barIndex start/end",
                sampleBouncyBarHeight(barIndex, 0f),
                sampleBouncyBarHeight(barIndex, BOUNCY_BARS_DURATION_SEC),
                1e-6f,
            )
            assertEquals(
                "bar $barIndex negative period",
                sampleBouncyBarHeight(barIndex, 0f),
                sampleBouncyBarHeight(barIndex, -BOUNCY_BARS_DURATION_SEC),
                1e-6f,
            )

            BOUNCY_BARS_KEY_TIMES.forEachIndexed { keyIndex, keyTime ->
                val phase = keyTime * BOUNCY_BARS_DURATION_SEC
                assertEquals(
                    "bar $barIndex key $keyIndex at $phase",
                    expectedBarHeights[barIndex][keyIndex],
                    sampleBouncyBarHeight(barIndex, phase),
                    5e-4f,
                )
            }
        }
    }

    @Test
    fun `sampleBouncyBarHeight stays finite, bounded, and safe for invalid phases`() {
        val invalidPhases = listOf(
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            -1f,
            -BOUNCY_BARS_DURATION_SEC * 2f,
        )
        for (barIndex in 0..4) {
            for (step in 0..200) {
                val phase = step / 200f * BOUNCY_BARS_DURATION_SEC
                val height = sampleBouncyBarHeight(barIndex, phase)
                assertTrue("bar $barIndex finite at $phase", height.isFinite())
                assertTrue("bar $barIndex bounded at $phase", height in 0.17f..1f)
            }
            invalidPhases.forEach { phase ->
                val height = sampleBouncyBarHeight(barIndex, phase)
                assertTrue("bar $barIndex finite for $phase", height.isFinite())
                assertTrue("bar $barIndex bounded for $phase", height in 0.17f..1f)
            }
        }
    }

    @Test
    fun `all five bars follow distinct trajectories`() {
        for (barIndex in 0..4) {
            assertEquals(expectedBarHeights[barIndex][0], sampleBouncyBarHeight(barIndex, 0f), 5e-4f)
        }

        for (left in 0..4) {
            for (right in (left + 1)..4) {
                val hasDistinctSample = (0..80).any { step ->
                    val phase = step / 80f * BOUNCY_BARS_DURATION_SEC
                    abs(
                        sampleBouncyBarHeight(left, phase) -
                            sampleBouncyBarHeight(right, phase),
                    ) > 1e-4f
                }
                assertTrue("bars $left and $right must differ", hasDistinctSample)
            }
        }
    }
}
