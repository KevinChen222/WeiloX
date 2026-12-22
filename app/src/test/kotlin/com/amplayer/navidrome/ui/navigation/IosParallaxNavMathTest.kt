package com.amplayer.navidrome.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IosParallaxNavMathTest {

    @Test
    fun shouldDeferFirstFrameForPushCoversAllModesAndProgressBoundaries() {
        val motionModes = listOf(
            NavTransitionMode.PUSH,
            NavTransitionMode.POP,
            NavTransitionMode.ANCHOR_EXPAND,
            NavTransitionMode.ANCHOR_COLLAPSE,
            NavTransitionMode.LIBRARY_TITLE_EXPAND,
            NavTransitionMode.LIBRARY_TITLE_COLLAPSE,
        )
        assertEquals(
            NavTransitionMode.entries.toSet(),
            (motionModes + NavTransitionMode.ROOT_FADE).toSet(),
        )

        for (progress in listOf(-0.1f, 0f, 0.001f, 0.0011f, 0.5f, 1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertFalse(
                "ROOT_FADE must never defer first frame (progress=$progress)",
                shouldDeferFirstFrameForPush(NavTransitionMode.ROOT_FADE, startProgress = progress),
            )
        }

        for (mode in motionModes) {
            assertTrue("$mode at 0f", shouldDeferFirstFrameForPush(mode, startProgress = 0f))
            assertTrue("$mode at 0.001f", shouldDeferFirstFrameForPush(mode, startProgress = 0.001f))
            assertTrue("$mode at negative finite -0.1f", shouldDeferFirstFrameForPush(mode, startProgress = -0.1f))

            assertFalse("$mode at 0.0011f", shouldDeferFirstFrameForPush(mode, startProgress = 0.0011f))
            assertFalse("$mode at 0.5f", shouldDeferFirstFrameForPush(mode, startProgress = 0.5f))
            assertFalse("$mode at 1f", shouldDeferFirstFrameForPush(mode, startProgress = 1f))

            assertFalse("$mode at NaN", shouldDeferFirstFrameForPush(mode, startProgress = Float.NaN))
            assertFalse("$mode at +Infinity", shouldDeferFirstFrameForPush(mode, startProgress = Float.POSITIVE_INFINITY))
            assertFalse("$mode at -Infinity", shouldDeferFirstFrameForPush(mode, startProgress = Float.NEGATIVE_INFINITY))
        }
    }

    @Test
    fun scaledStiffnessAppliesQuadraticTimeStretchClampingAndNonFiniteFallbacks() {
        assertEquals(310f, scaledStiffness(baseStiffness = 310f, slowMotionFactor = 1f), 1e-4f)
        assertEquals(77.5f, scaledStiffness(baseStiffness = 310f, slowMotionFactor = 0.5f), 1e-4f)
        assertEquals(1_240f, scaledStiffness(baseStiffness = 310f, slowMotionFactor = 2f), 1e-4f)

        // Slow-motion factor clamps to [0.05f, 4f] and final stiffness floors at 0.5f.
        assertEquals(2.5f, scaledStiffness(baseStiffness = 1_000f, slowMotionFactor = 0.01f), 1e-4f)
        assertEquals(2.5f, scaledStiffness(baseStiffness = 1_000f, slowMotionFactor = -2f), 1e-4f)
        assertEquals(0.5f, scaledStiffness(baseStiffness = 100f, slowMotionFactor = 0.05f), 1e-4f)
        assertEquals(4_960f, scaledStiffness(baseStiffness = 310f, slowMotionFactor = 4f), 1e-4f)
        assertEquals(4_960f, scaledStiffness(baseStiffness = 310f, slowMotionFactor = 10f), 1e-4f)

        // Base stiffness below 0.5f floors at 0.5f before quadratic scaling.
        assertEquals(0.5f, scaledStiffness(baseStiffness = 0.1f, slowMotionFactor = 1f), 1e-4f)
        assertEquals(0.5f, scaledStiffness(baseStiffness = -50f, slowMotionFactor = 1f), 1e-4f)
        assertEquals(2f, scaledStiffness(baseStiffness = 0.1f, slowMotionFactor = 2f), 1e-4f)

        // Non-finite base falls back to 0.5f; non-finite factor falls back to 1f.
        assertEquals(0.5f, scaledStiffness(baseStiffness = Float.NaN, slowMotionFactor = 1f), 1e-4f)
        assertEquals(0.5f, scaledStiffness(baseStiffness = Float.POSITIVE_INFINITY, slowMotionFactor = 1f), 1e-4f)
        assertEquals(0.5f, scaledStiffness(baseStiffness = Float.NEGATIVE_INFINITY, slowMotionFactor = 1f), 1e-4f)
        assertEquals(2f, scaledStiffness(baseStiffness = Float.NaN, slowMotionFactor = 2f), 1e-4f)
        assertEquals(310f, scaledStiffness(baseStiffness = 310f, slowMotionFactor = Float.NaN), 1e-4f)
        assertEquals(310f, scaledStiffness(baseStiffness = 310f, slowMotionFactor = Float.POSITIVE_INFINITY), 1e-4f)
        assertEquals(310f, scaledStiffness(baseStiffness = 310f, slowMotionFactor = Float.NEGATIVE_INFINITY), 1e-4f)
        assertEquals(0.5f, scaledStiffness(baseStiffness = Float.NaN, slowMotionFactor = Float.NaN), 1e-4f)
    }

    @Test
    fun popTransitionStiffnessPreservesScaleFloorAndNonFiniteFallbacks() {
        assertEquals(0.98f, POP_STIFFNESS_SCALE, 1e-4f)
        assertEquals(310f * 0.98f, popTransitionStiffness(310f), 1e-4f)
        assertEquals(420f * 0.98f, popTransitionStiffness(420f), 1e-4f)

        // Finite push stiffness below 1f floors to 1f * 0.98f.
        assertEquals(0.98f, popTransitionStiffness(1f), 1e-4f)
        assertEquals(0.98f, popTransitionStiffness(0.2f), 1e-4f)
        assertEquals(0.98f, popTransitionStiffness(0f), 1e-4f)
        assertEquals(0.98f, popTransitionStiffness(-100f), 1e-4f)

        // Non-finite push stiffness falls back to 310f * 0.98f.
        assertEquals(310f * 0.98f, popTransitionStiffness(Float.NaN), 1e-4f)
        assertEquals(310f * 0.98f, popTransitionStiffness(Float.POSITIVE_INFINITY), 1e-4f)
        assertEquals(310f * 0.98f, popTransitionStiffness(Float.NEGATIVE_INFINITY), 1e-4f)
    }

    @Test
    fun rootFadeLayerAlphaAndScaleClampActiveLayerAndKeepOutgoingConstant() {
        assertEquals(0.985f, ROOT_FADE_INCOMING_START_SCALE, 1e-4f)

        for (progress in listOf(-0.25f, 0f, 0.5f, 1f, 1.5f)) {
            assertEquals(
                "Outgoing layer alpha must stay 1f at progress=$progress",
                1f,
                rootFadeLayerAlpha(isActive = false, progress = progress),
                1e-4f,
            )
            assertEquals(
                "Outgoing layer scale must stay 1f at progress=$progress",
                1f,
                rootFadeLayerScale(isActive = false, progress = progress),
                1e-4f,
            )
        }

        assertEquals(0f, rootFadeLayerAlpha(isActive = true, progress = -0.25f), 1e-4f)
        assertEquals(0f, rootFadeLayerAlpha(isActive = true, progress = 0f), 1e-4f)
        assertEquals(0.5f, rootFadeLayerAlpha(isActive = true, progress = 0.5f), 1e-4f)
        assertEquals(1f, rootFadeLayerAlpha(isActive = true, progress = 1f), 1e-4f)
        assertEquals(1f, rootFadeLayerAlpha(isActive = true, progress = 1.5f), 1e-4f)

        assertEquals(0.985f, rootFadeLayerScale(isActive = true, progress = -0.25f), 1e-4f)
        assertEquals(0.985f, rootFadeLayerScale(isActive = true, progress = 0f), 1e-4f)
        assertEquals(0.9925f, rootFadeLayerScale(isActive = true, progress = 0.5f), 1e-4f)
        assertEquals(1f, rootFadeLayerScale(isActive = true, progress = 1f), 1e-4f)
        assertEquals(1f, rootFadeLayerScale(isActive = true, progress = 1.5f), 1e-4f)
    }

    @Test
    fun rootFadeDurationMillisScalesRemainingTravelAndRespectsFloorAndCeiling() {
        assertEquals(320, ROOT_FADE_DURATION_MS)
        assertEquals(75, ROOT_FADE_MIN_REVERSAL_DURATION_MS)

        assertEquals(320, rootFadeDurationMillis(startProgress = -0.5f))
        assertEquals(320, rootFadeDurationMillis(startProgress = 0f))
        assertEquals(240, rootFadeDurationMillis(startProgress = 0.25f))
        assertEquals(160, rootFadeDurationMillis(startProgress = 0.5f))
        assertEquals(80, rootFadeDurationMillis(startProgress = 0.75f))
        assertEquals(75, rootFadeDurationMillis(startProgress = 0.9f))
        assertEquals(75, rootFadeDurationMillis(startProgress = 1f))
        assertEquals(75, rootFadeDurationMillis(startProgress = 1.5f))
    }
}
