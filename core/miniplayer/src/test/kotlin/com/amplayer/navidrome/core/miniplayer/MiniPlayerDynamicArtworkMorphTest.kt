package com.amplayer.navidrome.core.miniplayer

import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTallCardMorphMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerDynamicArtworkMorphTest {

    @Test
    fun `static-only songs and compact lyrics or queue anchors keep 100 percent static square flight untouched`() {
        assertFalse(shouldSuppressMiniPlayerHeroShadow(dynamicArtworkActive = false, useCompactArtworkAnchor = false))
        assertFalse(shouldSuppressMiniPlayerHeroShadow(dynamicArtworkActive = false, useCompactArtworkAnchor = true))
        assertFalse(shouldSuppressMiniPlayerHeroShadow(dynamicArtworkActive = true, useCompactArtworkAnchor = true))
        assertTrue(shouldSuppressMiniPlayerHeroShadow(dynamicArtworkActive = true, useCompactArtworkAnchor = false))

        for (dir in MiniPlayerMorphDirection.entries) {
            for (step in 0..20) {
                val p = step / 20f
                assertEquals(
                    "Static track must stay 1f at p=$p dir=$dir",
                    1f,
                    computeMiniPlayerDynamicArtworkAlpha(p, dir, dynamicArtworkActive = false, useCompactArtworkAnchor = false),
                    1e-6f,
                )
                assertEquals(
                    "Compact anchor must stay 1f at p=$p dir=$dir",
                    1f,
                    computeMiniPlayerDynamicArtworkAlpha(p, dir, dynamicArtworkActive = true, useCompactArtworkAnchor = true),
                    1e-6f,
                )
            }
        }
    }

    @Test
    fun `dynamic expanding crossfades MiniPlayer square thumb out into expanding tall rounded card`() {
        // Launch band p in [0.00, 0.20]: resting 30dp thumb stays 100% solid
        assertEquals(1f, computeMiniPlayerDynamicArtworkAlpha(0.00f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)
        assertEquals(1f, computeMiniPlayerDynamicArtworkAlpha(0.20f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)

        // Upper expand band p in [0.58, 1.00]: static square hero fully suppressed
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(0.58f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(0.85f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(1.00f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)

        // Monotonic fade-out matching AnimatedArtworkTallCardMorphMath exactly
        var prev = 1f
        for (step in 0..100) {
            val p = step / 100f
            val alpha = computeMiniPlayerDynamicArtworkAlpha(p, MiniPlayerMorphDirection.EXPANDING, true, false)
            val expected = AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(
                openProgress = p, dynamicBlend = 1f, isOpening = true, isDraggingOrCanceling = false, isClosing = false,
            )
            assertEquals("Parity with AnimatedArtworkTallCardMorphMath at p=$p", expected, alpha, 1e-6f)
            assertTrue("Must be monotonically non-increasing at p=$p", alpha <= prev + 1e-6f)
            prev = alpha
        }
    }

    @Test
    fun `dynamic collapsing keeps static square suppressed through tall-card shrink then reveals thumb cleanly`() {
        // Upper/mid collapse p in [0.30, 1.00]: static square stays 0f so shrinking tall card owns containerRect
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(1.00f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(0.65f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(0.30f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)

        // Landing band p in [0.00, 0.04]: 30dp thumb reaches solid 1f before resting MiniPlayerBar handoff
        assertEquals(1f, computeMiniPlayerDynamicArtworkAlpha(0.04f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)
        assertEquals(1f, computeMiniPlayerDynamicArtworkAlpha(0.00f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)

        // Monotonic reveal as p decreases from 1f -> 0f, matching AnimatedArtworkTallCardMorphMath
        var prev = 0f
        for (step in 100 downTo 0) {
            val p = step / 100f
            val alpha = computeMiniPlayerDynamicArtworkAlpha(p, MiniPlayerMorphDirection.COLLAPSING, true, false)
            val expected = AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(
                openProgress = p, dynamicBlend = 1f, isOpening = false, isDraggingOrCanceling = false, isClosing = true,
            )
            assertEquals("Parity with AnimatedArtworkTallCardMorphMath at p=$p", expected, alpha, 1e-6f)
            assertTrue("Must be monotonically non-decreasing as p -> 0 at p=$p", alpha >= prev - 1e-6f)
            prev = alpha
        }
    }

    @Test
    fun `non-finite and out-of-range progress values clamp safely`() {
        for (dir in MiniPlayerMorphDirection.entries) {
            for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -0.5f, 1.5f)) {
                val value = computeMiniPlayerDynamicArtworkAlpha(bad, dir, dynamicArtworkActive = true, useCompactArtworkAnchor = false)
                assertTrue("Result for $bad ($dir) must be finite in [0, 1], got $value", value.isFinite() && value in 0f..1f)
            }
        }
    }
}
