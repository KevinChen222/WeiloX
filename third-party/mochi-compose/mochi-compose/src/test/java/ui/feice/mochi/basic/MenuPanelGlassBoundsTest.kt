// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.basic

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.basic.menu.FastRectClipShape
import ui.feice.mochi.basic.menu.PanelClipShapeCache
import ui.feice.mochi.basic.menu.computeCompensatedCornerRadiusPx
import ui.feice.mochi.effect.glass.engine.computeClampedLensParams
import ui.feice.mochi.shape.G2RectClipShape

class MenuPanelGlassBoundsTest {
    @Test
    fun compensatedCornerRadiusHandlesTinyAndUnmeasuredPanelBoundsWithoutThrowing() {
        val tinyDims = listOf(-4f, 0f, 0.5f, 1f, 1.5f, 2f)
        for (restH in tinyDims) {
            val radius = computeCompensatedCornerRadiusPx(
                liveWidthPx = 828f,
                liveHeightPx = restH.coerceAtLeast(0f),
                restWidthPx = 828f,
                restHeightPx = restH,
                targetRadiusPx = 78f,
            )
            assertTrue("Radius must be finite for restH=$restH, got $radius", radius.isFinite())
            val expectedMax = restH.coerceAtLeast(1f) * 0.5f
            assertTrue("Radius $radius must be in 0..$expectedMax", radius in 0f..expectedMax)
        }

        for (dim in tinyDims) {
            val radius = computeCompensatedCornerRadiusPx(
                liveWidthPx = dim,
                liveHeightPx = dim,
                restWidthPx = dim,
                restHeightPx = dim,
                targetRadiusPx = 48f,
            )
            assertTrue("Square radius must be finite for dim=$dim", radius.isFinite())
            val expectedMax = dim.coerceAtLeast(1f) * 0.5f
            assertTrue("Square radius $radius must be in 0..$expectedMax", radius in 0f..expectedMax)
        }
    }

    @Test
    fun compensatedCornerRadiusHandlesExactBoundaryValuesAndNonFiniteInputs() {
        assertEquals(
            0.5f,
            computeCompensatedCornerRadiusPx(
                liveWidthPx = 828f,
                liveHeightPx = 0f,
                restWidthPx = 828f,
                restHeightPx = 0f,
                targetRadiusPx = 78f,
            ),
            1e-4f,
        )
        assertEquals(
            0.5f,
            computeCompensatedCornerRadiusPx(
                liveWidthPx = 828f,
                liveHeightPx = 1f,
                restWidthPx = 828f,
                restHeightPx = 1f,
                targetRadiusPx = 78f,
            ),
            1e-4f,
        )
        assertEquals(
            0.75f,
            computeCompensatedCornerRadiusPx(
                liveWidthPx = 828f,
                liveHeightPx = 1.5f,
                restWidthPx = 828f,
                restHeightPx = 1.5f,
                targetRadiusPx = 78f,
            ),
            1e-4f,
        )
        assertEquals(
            1f,
            computeCompensatedCornerRadiusPx(
                liveWidthPx = 828f,
                liveHeightPx = 2f,
                restWidthPx = 828f,
                restHeightPx = 2f,
                targetRadiusPx = 78f,
            ),
            1e-4f,
        )
        // Normal resting panel keeps scale-compensated radius intact.
        assertEquals(
            120f,
            computeCompensatedCornerRadiusPx(
                liveWidthPx = 400f,
                liveHeightPx = 200f,
                restWidthPx = 800f,
                restHeightPx = 400f,
                targetRadiusPx = 60f,
            ),
            1e-4f,
        )
        // Non-finite inputs never throw or leak NaN/Infinity.
        val nonFinite = computeCompensatedCornerRadiusPx(
            liveWidthPx = Float.NaN,
            liveHeightPx = Float.POSITIVE_INFINITY,
            restWidthPx = Float.NaN,
            restHeightPx = Float.NEGATIVE_INFINITY,
            targetRadiusPx = Float.POSITIVE_INFINITY,
        )
        assertTrue(nonFinite.isFinite())
        assertTrue(nonFinite >= 0f)
    }

    @Test
    fun fastRectClipShapeHandlesTinyAndInvertedBounds() {
        val density = Density(3f)
        val rects = listOf(
            Rect(0f, 0f, 0f, 0f),
            Rect(0f, 0f, 1f, 1f),
            Rect(0f, 0f, 1.5f, 1.5f),
            Rect(0f, 0f, 2f, 2f),
            Rect(10f, 10f, 5f, 5f), // inverted
        )
        for (rect in rects) {
            val outline = FastRectClipShape(rect, radiusPx = 40f).createOutline(
                size = Size(100f, 100f),
                layoutDirection = LayoutDirection.Ltr,
                density = density,
            )
            assertTrue(outline is Outline.Rounded)
            val rr = (outline as Outline.Rounded).roundRect
            assertTrue(rr.topLeftCornerRadius.x.isFinite())
            assertTrue(rr.topLeftCornerRadius.x >= 0f)
        }

        val nanOutline = FastRectClipShape(Rect(0f, 0f, 20f, 20f), radiusPx = Float.NaN).createOutline(
            size = Size(100f, 100f),
            layoutDirection = LayoutDirection.Ltr,
            density = density,
        ) as Outline.Rounded
        assertEquals(0f, nanOutline.roundRect.topLeftCornerRadius.x, 1e-4f)
    }

    @Test
    fun clampedLensParamsSuppressesTinyBoundsAndClampsNormalBounds() {
        for (dim in listOf(-1f, 0f, 1f, 1.5f, 2f, 7.99f)) {
            assertNull(
                "Lens optics must be disabled for tiny dim=$dim",
                computeClampedLensParams(
                    widthPx = 800f,
                    heightPx = dim,
                    desiredRefractionHeightPx = 36f,
                    desiredRefractionAmountPx = 48f,
                ),
            )
        }
        assertNull(
            computeClampedLensParams(
                widthPx = Float.NaN,
                heightPx = 200f,
                desiredRefractionHeightPx = 36f,
                desiredRefractionAmountPx = 48f,
            ),
        )

        val smallValid = computeClampedLensParams(
            widthPx = 800f,
            heightPx = 8f,
            desiredRefractionHeightPx = 36f,
            desiredRefractionAmountPx = 48f,
        )
        assertNotNull(smallValid)
        assertEquals(3.6f, smallValid!!.refractionHeightPx, 1e-4f)
        assertEquals(3.6f, smallValid.refractionAmountPx, 1e-4f)

        val normal = computeClampedLensParams(
            widthPx = 800f,
            heightPx = 400f,
            desiredRefractionHeightPx = 36f,
            desiredRefractionAmountPx = 48f,
        )
        assertNotNull(normal)
        assertEquals(36f, normal!!.refractionHeightPx, 1e-4f)
        assertEquals(48f, normal.refractionAmountPx, 1e-4f)
    }

    @Test
    fun panelClipShapeCacheUsesHardwareRoundedShapeDuringMorphAndG2AtRest() {
        val cache = PanelClipShapeCache()
        val rect = Rect(100f, 200f, 800f, 1200f)

        val morphShape = cache.get(rect = rect, radiusPx = 96f, smoothing = 1f, fast = true)
        assertTrue("Active morph must use hardware FastRectClipShape", morphShape is FastRectClipShape)
        assertTrue(
            "Identical morph frame reuses cached shape",
            cache.get(rect = rect, radiusPx = 96f, smoothing = 1f, fast = true) === morphShape,
        )

        val restShape = cache.get(rect = rect, radiusPx = 96f, smoothing = 1f, fast = false)
        assertTrue("Settled panel must restore exact G2RectClipShape", restShape is G2RectClipShape)
        assertTrue(
            "Identical settled frame reuses cached G2 shape",
            cache.get(rect = rect, radiusPx = 96f, smoothing = 1f, fast = false) === restShape,
        )
    }
}
