package com.amplayer.navidrome.core.designsystem.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmNowPlayingArtworkTest {

    @Test
    fun `resolveNaturalArtworkAspectRatio preserves real aspect ratios and rejects invalid bounds`() {
        assertNull(resolveNaturalArtworkAspectRatio(0, 600))
        assertNull(resolveNaturalArtworkAspectRatio(600, 0))
        assertNull(resolveNaturalArtworkAspectRatio(-100, 600))

        assertEquals(1.0f, resolveNaturalArtworkAspectRatio(640, 640)!!, 1e-5f)
        assertEquals(16f / 9f, resolveNaturalArtworkAspectRatio(1920, 1080)!!, 1e-4f)
        assertEquals(3f / 4f, resolveNaturalArtworkAspectRatio(900, 1200)!!, 1e-4f)

        // Degenerate ultra-thin strips clamp safely so the artwork never collapses to 0px
        assertEquals(0.25f, resolveNaturalArtworkAspectRatio(50, 1000)!!, 1e-5f)
        assertEquals(4.0f, resolveNaturalArtworkAspectRatio(2000, 100)!!, 1e-5f)
    }

    @Test
    fun `computeFittedArtworkSize fits wide, tall, and square covers without stretching`() {
        // 1:1 square cover inside 360x360 box fills exact 360x360
        val square = computeFittedArtworkSize(maxWidth = 360f, maxHeight = 360f, aspectRatio = 1.0f)
        assertEquals(360f, square.width, 1e-4f)
        assertEquals(360f, square.height, 1e-4f)

        // 16:9 wide cover fits full width and shrinks height proportionally
        val wide = computeFittedArtworkSize(maxWidth = 360f, maxHeight = 360f, aspectRatio = 16f / 9f)
        assertEquals(360f, wide.width, 1e-4f)
        assertEquals(202.5f, wide.height, 1e-3f)
        assertEquals(16f / 9f, wide.width / wide.height, 1e-4f)

        // 2:3 tall cover fits full height and shrinks width proportionally
        val tall = computeFittedArtworkSize(maxWidth = 360f, maxHeight = 360f, aspectRatio = 2f / 3f)
        assertEquals(240f, tall.width, 1e-4f)
        assertEquals(360f, tall.height, 1e-4f)
        assertEquals(2f / 3f, tall.width / tall.height, 1e-4f)

        // Non-finite or non-positive containers return zero safely
        val invalid = computeFittedArtworkSize(maxWidth = 0f, maxHeight = 360f, aspectRatio = 1f)
        assertEquals(0f, invalid.width, 1e-5f)
        assertEquals(0f, invalid.height, 1e-5f)
        val nanAspect = computeFittedArtworkSize(maxWidth = 300f, maxHeight = 300f, aspectRatio = Float.NaN)
        assertEquals(300f, nanAspect.width, 1e-4f)
        assertEquals(300f, nanAspect.height, 1e-4f)
    }

    @Test
    fun `computeAmbientShadowAlpha ramps smoothly across expand window`() {
        assertEquals(0f, computeAmbientShadowAlpha(breathFraction = 1f, expandProgress = 0.45f), 1e-5f)
        val mid = computeAmbientShadowAlpha(breathFraction = 1f, expandProgress = 0.70f)
        val full = computeAmbientShadowAlpha(breathFraction = 1f, expandProgress = 0.95f)
        assertTrue("Shadow alpha should ramp smoothly ($mid < $full)", mid > 0f && mid < full)
        assertEquals(0.22f, full, 1e-5f)
    }

    @Test
    fun `computeArtworkDropShadowParams distinguishes paused and playing states and ramps with expandProgress`() {
        val hidden = computeArtworkDropShadowParams(breathFraction = 1f, expandProgress = 0.45f)
        assertEquals(0f, hidden.alpha, 1e-5f)

        val paused = computeArtworkDropShadowParams(breathFraction = 0f, expandProgress = 1f)
        assertEquals(0.26f, paused.alpha, 1e-5f)
        assertEquals(6f, paused.offsetYDp, 1e-4f)
        assertEquals(14f, paused.spreadDp, 1e-4f)

        val playing = computeArtworkDropShadowParams(breathFraction = 1f, expandProgress = 1f)
        assertEquals(0.42f, playing.alpha, 1e-5f)
        assertEquals(10f, playing.offsetYDp, 1e-4f)
        assertEquals(22f, playing.spreadDp, 1e-4f)

        // Settled before the p = 0.990f MiniPlayer handoff so flying -> hero swap has zero shadow pop
        val atHandoff = computeArtworkDropShadowParams(breathFraction = 1f, expandProgress = 0.990f)
        assertEquals(playing, atHandoff)

        val halfRestore = computeArtworkDropShadowParams(breathFraction = 1f, expandProgress = 1f, shadowStrength = 0.5f)
        assertEquals(0.21f, halfRestore.alpha, 1e-5f)
        assertEquals(5f, halfRestore.offsetYDp, 1e-4f)
        assertEquals(11f, halfRestore.spreadDp, 1e-4f)

        val gathered = computeArtworkDropShadowParams(breathFraction = 1f, expandProgress = 1f, shadowStrength = 0f)
        assertEquals(0f, gathered.alpha, 1e-5f)
        assertEquals(0f, gathered.offsetYDp, 1e-4f)
        assertEquals(0f, gathered.spreadDp, 1e-4f)

        assertTrue("Playing shadow must be deeper and wider than paused", playing.alpha > paused.alpha && playing.spreadDp > paused.spreadDp)
    }

    @Test
    fun `shouldSnapArtworkAspectRatio snaps cold initial or hidden decode and animates track crossfades`() {
        // Cold initial cover decode snaps immediately regardless of expandProgress
        assertTrue(
            shouldSnapArtworkAspectRatio(
                hasSettledInitialAspect = false,
                isCrossfadingTracks = false,
                expandProgress = 1.0f,
            ),
        )
        // Refinement while hidden during expand snaps immediately so heroArtworkBounds doesn't drift
        assertTrue(
            shouldSnapArtworkAspectRatio(
                hasSettledInitialAspect = true,
                isCrossfadingTracks = false,
                expandProgress = 0.50f,
            ),
        )
        // Track-to-track crossfade while settled expanded animates smoothly
        assertFalse(
            shouldSnapArtworkAspectRatio(
                hasSettledInitialAspect = true,
                isCrossfadingTracks = true,
                expandProgress = 1.0f,
            ),
        )
        // Settled expanded without crossfade does not snap unexpectedly
        assertFalse(
            shouldSnapArtworkAspectRatio(
                hasSettledInitialAspect = true,
                isCrossfadingTracks = false,
                expandProgress = 1.0f,
            ),
        )
    }
}
