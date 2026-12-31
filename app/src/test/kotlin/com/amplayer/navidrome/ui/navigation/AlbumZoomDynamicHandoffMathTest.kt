package com.amplayer.navidrome.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumZoomDynamicHandoffMathTest {

    @Test
    fun `CLOSING keeps C2 opaque so alphaTotal is 1_000 everywhere, clears meltOverlay by 0_64, and fades dynamicFrame monotonically across 0_82 to 0_50`() {
        var prevFrame = Float.POSITIVE_INFINITY
        var prevMelt = Float.POSITIVE_INFINITY

        for (i in 1000 downTo 0) {
            val p = i / 1000f
            val alphas = evaluateAlbumZoomDynamicHandoff(
                openProgress = p,
                dynamicBlend = 1f,
                isOpening = false,
                isDraggingOrCanceling = false,
                isClosing = true,
            )

            // Bottom C2 is ALWAYS 1.0f opaque -> combined SrcOver opacity is identically 1.0f (zero 16% cutout)
            assertEquals("C2 sharedCoverAlpha must stay 1.0f at p=$p", 1f, alphas.sharedCoverAlpha, 1e-6f)
            assertEquals("Combined opacity alphaTotal must be 1.0f at p=$p", 1f, alphas.combinedCoverOpacity, 1e-6f)

            // Compatibility wrapper functions stay 100% identical to evaluateAlbumZoomDynamicHandoff
            assertEquals(alphas.dynamicFrameAlpha, computeAlbumZoomDynamicTallCardAlpha(p, 1f, false, false, true), 1e-6f)
            assertEquals(alphas.sharedCoverAlpha, computeAlbumZoomDynamicSharedCoverAlpha(p, 1f, false, false, true), 1e-6f)
            assertEquals(alphas.meltOverlayAlpha, computeAlbumZoomDynamicMeltOverlayAlpha(p, 1f, false, false, true), 1e-6f)

            // Monotonic decrease as p descends 1 -> 0
            assertTrue("dynamicFrameAlpha must be monotonically non-increasing on close at p=$p", alphas.dynamicFrameAlpha <= prevFrame + 1e-6f)
            assertTrue("meltOverlayAlpha must be monotonically non-increasing on close at p=$p", alphas.meltOverlayAlpha <= prevMelt + 1e-6f)
            prevFrame = alphas.dynamicFrameAlpha
            prevMelt = alphas.meltOverlayAlpha

            // Dark melt tail clears early over [0.96, 0.64]
            if (p >= DYNAMIC_CLOSE_MELT_OUT_START_OPEN_PROGRESS) {
                assertEquals("meltOverlayAlpha must be 1f for p >= 0.96 (p=$p)", 1f, alphas.meltOverlayAlpha, 1e-5f)
            }
            if (p <= DYNAMIC_CLOSE_MELT_OUT_END_OPEN_PROGRESS) {
                assertEquals("meltOverlayAlpha must hit 0f by p=0.64 (p=$p)", 0f, alphas.meltOverlayAlpha, 1e-5f)
            }

            // Frozen dynamic frame fades over fast-motion window [0.82, 0.50]; p <= 0.50 is 100% pure 1:1 static card
            if (p >= DYNAMIC_CLOSE_FRAME_OUT_START_OPEN_PROGRESS) {
                assertEquals("dynamicFrameAlpha must be 1f for p >= 0.82 (p=$p)", 1f, alphas.dynamicFrameAlpha, 1e-5f)
            }
            if (p <= DYNAMIC_CLOSE_FRAME_OUT_END_OPEN_PROGRESS) {
                assertEquals("dynamicFrameAlpha must be 0f for p <= 0.50 (p=$p)", 0f, alphas.dynamicFrameAlpha, 1e-5f)
                assertEquals("meltOverlayAlpha must also be 0f for p <= 0.50 (p=$p)", 0f, alphas.meltOverlayAlpha, 1e-5f)
            }
        }

        // Strict interior monotonicity & midpoint checks (smoothstep(0.5) == 0.5)
        val meltMid = evaluateAlbumZoomDynamicHandoff(0.80f, 1f, false, false, true)
        assertEquals(0.5f, meltMid.meltOverlayAlpha, 1e-4f)
        assertEquals(1f, meltMid.sharedCoverAlpha, 1e-6f)

        val frameMid = evaluateAlbumZoomDynamicHandoff(0.66f, 1f, false, false, true)
        assertEquals(0.5f, frameMid.dynamicFrameAlpha, 1e-4f)
        assertTrue(
            "dynamicFrameAlpha must strictly decrease inside (0.50, 0.82)",
            computeAlbumZoomDynamicTallCardAlpha(0.74f, 1f, false, false, true) >
                computeAlbumZoomDynamicTallCardAlpha(0.66f, 1f, false, false, true) &&
                computeAlbumZoomDynamicTallCardAlpha(0.66f, 1f, false, false, true) >
                computeAlbumZoomDynamicTallCardAlpha(0.58f, 1f, false, false, true),
        )

        // C1 detail clears over [0.96, 0.78] before C0 crossfade reaches midpoint (0.66)
        assertEquals(1f, computeAlbumZoomDynamicClosingDetailAlpha(0.96f, 1f, 1f), 1e-4f)
        assertEquals(0.5f, computeAlbumZoomDynamicClosingDetailAlpha(0.87f, 1f, 1f), 1e-4f)
        assertEquals(0f, computeAlbumZoomDynamicClosingDetailAlpha(0.78f, 1f, 1f), 1e-4f)

        // Partial dynamicBlend still keeps alphaTotal == 1.0f everywhere
        for (i in 0..100) {
            val p = i / 100f
            val partial = evaluateAlbumZoomDynamicHandoff(p, 0.5f, false, false, true)
            assertEquals(1f, partial.sharedCoverAlpha, 1e-6f)
            assertEquals(1f, partial.combinedCoverOpacity, 1e-6f)
        }
    }

    @Test
    fun `OPENING keeps C2 opaque with alphaTotal == 1_000 everywhere, fades frame over 0_08 to 0_46 and melt over 0_16 to 0_56`() {
        var prevFrame = -1f
        var prevMelt = -1f

        for (i in 0..1000) {
            val p = i / 1000f
            val alphas = evaluateAlbumZoomDynamicHandoff(
                openProgress = p,
                dynamicBlend = 1f,
                isOpening = true,
                isDraggingOrCanceling = false,
                isClosing = false,
            )

            assertEquals("C2 sharedCoverAlpha must stay 1.0f during OPENING at p=$p", 1f, alphas.sharedCoverAlpha, 1e-6f)
            assertEquals("Combined opacity alphaTotal must be 1.0f during OPENING at p=$p", 1f, alphas.combinedCoverOpacity, 1e-6f)

            assertTrue("dynamicFrameAlpha must be monotonically non-decreasing on open at p=$p", alphas.dynamicFrameAlpha >= prevFrame - 1e-6f)
            assertTrue("meltOverlayAlpha must be monotonically non-decreasing on open at p=$p", alphas.meltOverlayAlpha >= prevMelt - 1e-6f)
            prevFrame = alphas.dynamicFrameAlpha
            prevMelt = alphas.meltOverlayAlpha

            if (p <= DYNAMIC_OPEN_FRAME_IN_START_OPEN_PROGRESS) {
                assertEquals(0f, alphas.dynamicFrameAlpha, 1e-5f)
            }
            if (p >= DYNAMIC_OPEN_FRAME_IN_END_OPEN_PROGRESS) {
                assertEquals(1f, alphas.dynamicFrameAlpha, 1e-5f)
            }
            if (p <= DYNAMIC_OPEN_MELT_IN_START_OPEN_PROGRESS) {
                assertEquals(0f, alphas.meltOverlayAlpha, 1e-5f)
            }
            if (p >= DYNAMIC_OPEN_MELT_IN_END_OPEN_PROGRESS) {
                assertEquals(1f, alphas.meltOverlayAlpha, 1e-5f)
            }
        }

        // Midpoint checks
        assertEquals(0.5f, evaluateAlbumZoomDynamicHandoff(0.27f, 1f, true, false, false).dynamicFrameAlpha, 1e-4f)
        assertEquals(0.5f, evaluateAlbumZoomDynamicHandoff(0.36f, 1f, true, false, false).meltOverlayAlpha, 1e-4f)
    }

    @Test
    fun `DRAGGING-CANCELING, static blend, and non-finite inputs remain bounded and safe`() {
        val dragging = evaluateAlbumZoomDynamicHandoff(0.85f, 1f, false, true, false)
        assertEquals(0f, dragging.sharedCoverAlpha, 1e-6f)
        assertEquals(1f, dragging.dynamicFrameAlpha, 1e-6f)
        assertEquals(1f, dragging.meltOverlayAlpha, 1e-6f)
        assertEquals(1f, dragging.combinedCoverOpacity, 1e-6f)

        // Exact C0 continuity at DRAGGING -> CLOSING finger lift when rawProgress = 1.0f
        val closeRelease = evaluateAlbumZoomDynamicHandoff(1f, 1f, false, false, true)
        assertEquals(dragging.dynamicFrameAlpha, closeRelease.dynamicFrameAlpha, 1e-6f)
        assertEquals(dragging.meltOverlayAlpha, closeRelease.meltOverlayAlpha, 1e-6f)
        assertEquals(1f, closeRelease.sharedCoverAlpha, 1e-6f)
        assertEquals(1f, closeRelease.combinedCoverOpacity, 1e-6f)

        val staticClose = evaluateAlbumZoomDynamicHandoff(0.5f, 0f, false, false, true)
        assertEquals(1f, staticClose.sharedCoverAlpha, 1e-6f)
        assertEquals(0f, staticClose.dynamicFrameAlpha, 1e-6f)
        assertEquals(0f, staticClose.meltOverlayAlpha, 1e-6f)
        assertEquals(1f, staticClose.combinedCoverOpacity, 1e-6f)

        val nanClose = evaluateAlbumZoomDynamicHandoff(Float.NaN, Float.NaN, false, false, true)
        assertEquals(1f, nanClose.sharedCoverAlpha, 1e-6f)
        assertEquals(0f, nanClose.dynamicFrameAlpha, 1e-6f)
        assertEquals(0f, nanClose.meltOverlayAlpha, 1e-6f)

        val nanProgress = evaluateAlbumZoomDynamicHandoff(Float.NaN, 1f, false, false, true)
        assertEquals(1f, nanProgress.sharedCoverAlpha, 1e-6f)
        assertEquals(0f, nanProgress.dynamicFrameAlpha, 1e-6f)
        assertEquals(0f, nanProgress.meltOverlayAlpha, 1e-6f)
        assertEquals(1f, nanProgress.combinedCoverOpacity, 1e-6f)
    }

    @Test
    fun `BUG-01 resolveAlbumZoomClosingDetailZIndex places static C1 strictly behind C2 and dynamic C1 above C0`() {
        val staticZ = resolveAlbumZoomClosingDetailZIndex(hasDynamicClosingCard = false)
        val dynamicZ = resolveAlbumZoomClosingDetailZIndex(hasDynamicClosingCard = true)
        assertEquals(0.5f, staticZ, 1e-6f)
        assertEquals(3f, dynamicZ, 1e-6f)
        assertTrue("Static C1 ($staticZ) must sit strictly behind C2 (1f)", staticZ < 1f && staticZ > 0f)
        assertTrue("Dynamic C1 ($dynamicZ) must sit strictly above C0 (2f) and below C3 (4f)", dynamicZ > 2f && dynamicZ < 4f)
    }

    @Test
    fun `BUG-03 computeDynamicCloseCrossfadeBlurDp forms symmetric 5_5dp bell curve and zeroes at ends and under reduceMotion`() {
        // Endpoints & dead-zone are strictly 0dp (razor-sharp start & landing)
        assertEquals(0f, computeDynamicCloseCrossfadeBlurDp(0f), 1e-6f)
        assertEquals(0f, computeDynamicCloseCrossfadeBlurDp(0.04f), 1e-6f)
        assertEquals(0f, computeDynamicCloseCrossfadeBlurDp(0.96f), 1e-6f)
        assertEquals(0f, computeDynamicCloseCrossfadeBlurDp(1f), 1e-6f)
        assertEquals(0f, computeDynamicCloseCrossfadeBlurDp(-0.2f), 1e-6f)
        assertEquals(0f, computeDynamicCloseCrossfadeBlurDp(1.5f), 1e-6f)
        assertEquals(0f, computeDynamicCloseCrossfadeBlurDp(Float.NaN), 1e-6f)
        assertEquals(0f, computeDynamicCloseCrossfadeBlurDp(Float.POSITIVE_INFINITY), 1e-6f)

        // Peak at 0.5 == 5.5dp and symmetric around 0.5
        assertEquals(5.5f, computeDynamicCloseCrossfadeBlurDp(0.5f), 1e-5f)
        assertEquals(4.125f, computeDynamicCloseCrossfadeBlurDp(0.25f), 1e-5f)
        assertEquals(
            computeDynamicCloseCrossfadeBlurDp(0.25f),
            computeDynamicCloseCrossfadeBlurDp(0.75f),
            1e-5f,
        )
        assertTrue(computeDynamicCloseCrossfadeBlurDp(0.10f) in 1.5f..2.5f)
        assertTrue(computeDynamicCloseCrossfadeBlurDp(0.5f) > computeDynamicCloseCrossfadeBlurDp(0.3f))

        // Reduce motion disables crossfade blur completely across entire sweep
        for (i in 0..100) {
            assertEquals(0f, computeDynamicCloseCrossfadeBlurDp(i / 100f, reduceMotion = true), 1e-6f)
        }
    }
}
