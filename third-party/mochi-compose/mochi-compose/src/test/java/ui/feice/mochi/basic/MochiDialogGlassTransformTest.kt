// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.basic

import androidx.activity.BackEventCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.effect.glass.engine.shouldDrawGlassBackdrop
import ui.feice.mochi.effect.glass.engine.shouldUseLiveScreenSpaceGlass

class MochiDialogGlassTransformTest {
    @Test
    fun openingAndClosingDialogTransformsStayContinuousAndFinite() {
        assertEquals(1.12f, computeMochiDialogScale(presence = 0f, closing = false, backProgress = 0f), 1e-4f)
        assertEquals(0f, computeMochiDialogAlpha(presence = 0f, closing = false), 1e-4f)
        assertEquals(0f, computeMochiDialogTranslationXPx(backProgress = 0f, edge = BackEventCompat.EDGE_LEFT, densityPx = 3f), 1e-4f)

        assertEquals(1.09f, computeMochiDialogScale(presence = 0.25f, closing = false, backProgress = 0f), 1e-4f)
        val openMidAlpha = computeMochiDialogAlpha(presence = 0.25f, closing = false)
        assertTrue(openMidAlpha in 0.1f..0.99f)

        assertEquals(1f, computeMochiDialogScale(presence = 1f, closing = false, backProgress = 0f), 1e-4f)
        assertEquals(1f, computeMochiDialogAlpha(presence = 1f, closing = false), 1e-4f)

        assertEquals(0.94f, computeMochiDialogScale(presence = 0f, closing = true, backProgress = 0f), 1e-4f)
        assertEquals(0f, computeMochiDialogAlpha(presence = 0f, closing = true), 1e-4f)
    }

    @Test
    fun predictiveBackAppliesDirectionAndClampsNonFiniteInputs() {
        assertEquals(0.95f, computeMochiDialogScale(presence = 1f, closing = false, backProgress = 0.5f), 1e-4f)
        assertEquals(
            -18f,
            computeMochiDialogTranslationXPx(backProgress = 0.5f, edge = BackEventCompat.EDGE_RIGHT, densityPx = 3f),
            1e-4f,
        )
        assertEquals(
            18f,
            computeMochiDialogTranslationXPx(backProgress = 0.5f, edge = BackEventCompat.EDGE_LEFT, densityPx = 3f),
            1e-4f,
        )

        val nanScale = computeMochiDialogScale(presence = Float.NaN, closing = false, backProgress = Float.POSITIVE_INFINITY)
        val nanAlpha = computeMochiDialogAlpha(presence = Float.NaN, closing = false)
        val nanTx = computeMochiDialogTranslationXPx(
            backProgress = Float.POSITIVE_INFINITY,
            edge = BackEventCompat.EDGE_LEFT,
            densityPx = Float.NaN,
        )
        assertTrue(nanScale.isFinite() && nanScale >= 0.05f)
        assertTrue(nanAlpha.isFinite() && nanAlpha in 0f..1f)
        assertTrue(nanTx.isFinite())
    }

    @Test
    fun dialogGlassWithoutFreezeOrLiveRectRoutesToDrawBackdropForInverseLayerTransform() {
        assertFalse(
            "MochiDialog passes scaleX/scaleY/translationX/alpha directly into drawBackdrop " +
                "without liveRect/freezeBackdrop so 1.12x open scale is never ROI-clipped and " +
                "backdrop sampling inverts the live transform in 1:1 screen space",
            shouldUseLiveScreenSpaceGlass(
                hasLiveRect = false,
                hasFreezeBackdrop = false,
                hasMerge = false,
                hasGlow = false,
                hasDynamicThickness = false,
                isTransformAnimated = true,
            ),
        )
    }

    @Test
    fun drawBackdropSkipsInvisibleSuppressedOrDegenerateFrames() {
        assertFalse(shouldDrawGlassBackdrop(alpha = 0f, suppressionDepth = 0, widthPx = 300f, heightPx = 400f))
        assertFalse(shouldDrawGlassBackdrop(alpha = 0.001f, suppressionDepth = 0, widthPx = 300f, heightPx = 400f))
        assertFalse(shouldDrawGlassBackdrop(alpha = Float.NaN, suppressionDepth = 0, widthPx = 300f, heightPx = 400f))
        assertFalse(shouldDrawGlassBackdrop(alpha = 1f, suppressionDepth = 1, widthPx = 300f, heightPx = 400f))
        assertFalse(shouldDrawGlassBackdrop(alpha = 1f, suppressionDepth = 0, widthPx = 0.5f, heightPx = 400f))
        assertTrue(shouldDrawGlassBackdrop(alpha = 0.05f, suppressionDepth = 0, widthPx = 300f, heightPx = 400f))
        assertTrue(shouldDrawGlassBackdrop(alpha = 1f, suppressionDepth = 0, widthPx = 300f, heightPx = 400f))
    }
}
