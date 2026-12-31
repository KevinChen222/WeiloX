package com.amplayer.navidrome.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumZoomDynamicHandoffMathTest {

    @Test
    fun `CLOSING keeps C2 opaque so alphaTotal is 1_000 everywhere, clears meltOverlay by 0_48, and fades dynamicFrame monotonically across 0_76 to 0_26`() {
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

            // Dark melt tail clears early over [0.92, 0.48]
            if (p >= DYNAMIC_CLOSE_MELT_OUT_START_OPEN_PROGRESS) {
                assertEquals("meltOverlayAlpha must be 1f for p >= 0.92 (p=$p)", 1f, alphas.meltOverlayAlpha, 1e-5f)
            }
            if (p <= DYNAMIC_CLOSE_MELT_OUT_END_OPEN_PROGRESS) {
                assertEquals("meltOverlayAlpha must hit 0f by p=0.48 (p=$p)", 0f, alphas.meltOverlayAlpha, 1e-5f)
            }

            // Frozen dynamic frame fades over wide window [0.76, 0.26]; p < 0.26 is 100% pure 1:1 static card
            if (p >= DYNAMIC_CLOSE_FRAME_OUT_START_OPEN_PROGRESS) {
                assertEquals("dynamicFrameAlpha must be 1f for p >= 0.76 (p=$p)", 1f, alphas.dynamicFrameAlpha, 1e-5f)
            }
            if (p <= DYNAMIC_CLOSE_FRAME_OUT_END_OPEN_PROGRESS) {
                assertEquals("dynamicFrameAlpha must be 0f for p <= 0.26 (p=$p)", 0f, alphas.dynamicFrameAlpha, 1e-5f)
                assertEquals("meltOverlayAlpha must also be 0f for p <= 0.26 (p=$p)", 0f, alphas.meltOverlayAlpha, 1e-5f)
            }
        }

        // Strict interior monotonicity & midpoint checks (smoothstep(0.5) == 0.5)
        val meltMid = evaluateAlbumZoomDynamicHandoff(0.70f, 1f, false, false, true)
        assertEquals(0.5f, meltMid.meltOverlayAlpha, 1e-4f)
        assertEquals(1f, meltMid.sharedCoverAlpha, 1e-6f)

        val frameMid = evaluateAlbumZoomDynamicHandoff(0.51f, 1f, false, false, true)
        assertEquals(0.5f, frameMid.dynamicFrameAlpha, 1e-4f)
        assertTrue(
            "dynamicFrameAlpha must strictly decrease inside (0.26, 0.76)",
            computeAlbumZoomDynamicTallCardAlpha(0.65f, 1f, false, false, true) >
                computeAlbumZoomDynamicTallCardAlpha(0.51f, 1f, false, false, true) &&
                computeAlbumZoomDynamicTallCardAlpha(0.51f, 1f, false, false, true) >
                computeAlbumZoomDynamicTallCardAlpha(0.35f, 1f, false, false, true),
        )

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
}
