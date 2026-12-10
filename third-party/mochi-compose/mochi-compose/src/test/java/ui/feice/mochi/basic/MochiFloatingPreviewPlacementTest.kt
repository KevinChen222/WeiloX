// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.basic

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MochiFloatingPreviewPlacementTest {

    private val density = 3f
    private val containerW = 1080f
    private val containerH = 2400f
    private val safeTop = 120f
    private val safeBottom = 90f
    private val horizMargin = 16f * density
    private val vertMargin = 12f * density
    private val gap = 10f * density
    private val preferredWidthPx = 220f * density
    private val footerHeightPx = 92f * density
    private val menuWidthPx = 244f * density
    private val measuredMenuHeightPx = 300f * density
    private val menuMaxHeightPx = 520f * density

    @Test
    fun allNineScreenPositions_stackPreviewAboveMenuWithinSafeViewportAndAlignHorizontally() {
        val ceilY = safeTop + vertMargin
        val floorY = containerH - safeBottom - vertMargin

        val xColumns = listOf(
            Triple("left", Rect(48f, 0f, 510f, 540f), MochiAlign.Start),
            Triple("center", Rect(300f, 0f, 780f, 540f), MochiAlign.Center),
            Triple("right", Rect(570f, 0f, 1032f, 540f), MochiAlign.End),
        )
        val yRows = listOf(
            "top" to 180f,
            "mid" to 960f,
            "bottom" to 1760f,
        )

        for ((rowName, topY) in yRows) {
            for ((colName, xTemplate, expectedAlign) in xColumns) {
                val source = Rect(
                    left = xTemplate.left,
                    top = topY,
                    right = xTemplate.right,
                    bottom = topY + 540f,
                )
                val placement = computeAnchoredFloatingPreviewPlacement(
                    containerW = containerW,
                    containerH = containerH,
                    safeTop = safeTop,
                    safeBottom = safeBottom,
                    horizMargin = horizMargin,
                    gap = gap,
                    sourceBoundsInWindow = source,
                    preferredWidthPx = preferredWidthPx,
                    footerHeightPx = footerHeightPx,
                    menuWidthPx = menuWidthPx,
                    measuredMenuHeightPx = measuredMenuHeightPx,
                    menuMaxHeightPx = menuMaxHeightPx,
                    density = density,
                )

                val label = "$rowName-$colName"
                assertEquals("Align mismatch for $label", expectedAlign, placement.align)

                // Vertical stacking: preview ON TOP, menu BELOW, both within safe viewport
                assertTrue("$label preview top below ceilY", placement.previewRect.top >= ceilY - 0.5f)
                assertTrue("$label menu bottom above floorY", placement.menuRect.bottom <= floorY + 0.5f)
                assertEquals(
                    "$label menu should sit exactly gap below preview",
                    placement.previewRect.bottom + gap,
                    placement.menuRect.top,
                    0.5f,
                )

                // Horizontal viewport bounds
                assertTrue("$label preview left >= margin", placement.previewRect.left >= horizMargin - 0.5f)
                assertTrue(
                    "$label preview right <= containerW - margin",
                    placement.previewRect.right <= containerW - horizMargin + 0.5f,
                )
                assertTrue("$label menu left >= margin", placement.menuRect.left >= horizMargin - 0.5f)
                assertTrue(
                    "$label menu right <= containerW - margin",
                    placement.menuRect.right <= containerW - horizMargin + 0.5f,
                )

                // Horizontal edge alignment between preview and menu
                when (expectedAlign) {
                    MochiAlign.Start -> assertEquals(
                        "$label Start align matches left edge",
                        placement.previewRect.left,
                        placement.menuRect.left,
                        0.5f,
                    )

                    MochiAlign.End -> assertEquals(
                        "$label End align matches right edge",
                        placement.previewRect.right,
                        placement.menuRect.right,
                        0.5f,
                    )

                    MochiAlign.Center -> assertEquals(
                        "$label Center align matches center X",
                        placement.previewRect.center.x,
                        placement.menuRect.center.x,
                        0.5f,
                    )
                }

                // Menu bloom seed sits along preview bottom edge and aligns horizontally to menu
                assertEquals("$label seed left", placement.menuRect.left, placement.menuSeedRect.left, 0.5f)
                assertEquals("$label seed right", placement.menuRect.right, placement.menuSeedRect.right, 0.5f)
                assertEquals("$label seed bottom", placement.previewRect.bottom, placement.menuSeedRect.bottom, 0.5f)
                assertEquals("$label seed height", 28f * density, placement.menuSeedRect.height, 0.5f)
            }
        }
    }

    @Test
    fun extremeBottomCard_glidesUpAboveNavBarSoPreviewAndMenuBothFit() {
        val ceilY = safeTop + vertMargin
        val floorY = containerH - safeBottom - vertMargin
        val bottomCard = Rect(left = 570f, top = 2040f, right = 1032f, bottom = 2520f)

        val placement = computeAnchoredFloatingPreviewPlacement(
            containerW = containerW,
            containerH = containerH,
            safeTop = safeTop,
            safeBottom = safeBottom,
            horizMargin = horizMargin,
            gap = gap,
            sourceBoundsInWindow = bottomCard,
            preferredWidthPx = preferredWidthPx,
            footerHeightPx = footerHeightPx,
            menuWidthPx = menuWidthPx,
            measuredMenuHeightPx = measuredMenuHeightPx,
            menuMaxHeightPx = menuMaxHeightPx,
            density = density,
        )

        assertEquals(MochiAlign.End, placement.align)
        assertTrue("Bottom card must glide up from source top", placement.previewRect.top < bottomCard.top)
        assertTrue("Preview stays below ceilY", placement.previewRect.top >= ceilY - 0.5f)
        assertEquals("Menu sits below preview", placement.previewRect.bottom + gap, placement.menuRect.top, 0.5f)
        assertEquals("Menu bottom aligns cleanly to floorY", floorY, placement.menuRect.bottom, 0.5f)
        assertEquals("Full menu height preserved", measuredMenuHeightPx, placement.menuRect.height, 0.5f)
    }

    @Test
    fun topCardUnderStatusBar_clampsCleanlyBelowCeilY() {
        val ceilY = safeTop + vertMargin
        val topCard = Rect(left = 10f, top = 24f, right = 480f, bottom = 520f)

        val placement = computeAnchoredFloatingPreviewPlacement(
            containerW = containerW,
            containerH = containerH,
            safeTop = safeTop,
            safeBottom = safeBottom,
            horizMargin = horizMargin,
            gap = gap,
            sourceBoundsInWindow = topCard,
            preferredWidthPx = preferredWidthPx,
            footerHeightPx = footerHeightPx,
            menuWidthPx = menuWidthPx,
            measuredMenuHeightPx = measuredMenuHeightPx,
            menuMaxHeightPx = menuMaxHeightPx,
            density = density,
        )

        assertEquals(MochiAlign.Start, placement.align)
        assertEquals("Top card clamps down to ceilY", ceilY, placement.previewRect.top, 0.5f)
        assertEquals("Left edge clamps inward to horizMargin", horizMargin, placement.previewRect.left, 0.5f)
        assertEquals(horizMargin, placement.menuRect.left, 0.5f)
        assertEquals(placement.previewRect.bottom + gap, placement.menuRect.top, 0.5f)
    }

    @Test
    fun wideListRow_centersPreviewAndMenuHorizontally() {
        // top = 360f sits comfortably within [ceilY=156f, maxPreviewTop=408f] so the preview lifts in place.
        val wideRow = Rect(left = 48f, top = 360f, right = 1032f, bottom = 576f)

        val placement = computeAnchoredFloatingPreviewPlacement(
            containerW = containerW,
            containerH = containerH,
            safeTop = safeTop,
            safeBottom = safeBottom,
            horizMargin = horizMargin,
            gap = gap,
            sourceBoundsInWindow = wideRow,
            preferredWidthPx = preferredWidthPx,
            footerHeightPx = footerHeightPx,
            menuWidthPx = menuWidthPx,
            measuredMenuHeightPx = measuredMenuHeightPx,
            menuMaxHeightPx = menuMaxHeightPx,
            density = density,
        )

        assertEquals(MochiAlign.Center, placement.align)
        assertEquals(containerW * 0.5f, placement.previewRect.center.x, 0.5f)
        assertEquals(containerW * 0.5f, placement.menuRect.center.x, 0.5f)
        assertEquals(wideRow.top, placement.previewRect.top, 0.5f)
    }

    @Test
    fun shortLandscapeViewport_proportionallyShrinksPreviewAndPreservesMenuBudget() {
        val landW = 2400f
        val landH = 1080f
        val landSafeTop = 0f
        val landSafeBottom = 48f
        val ceilY = landSafeTop + vertMargin
        val floorY = landH - landSafeBottom - vertMargin
        val availH = floorY - ceilY
        val source = Rect(left = 900f, top = 300f, right = 1400f, bottom = 800f)

        val placement = computeAnchoredFloatingPreviewPlacement(
            containerW = landW,
            containerH = landH,
            safeTop = landSafeTop,
            safeBottom = landSafeBottom,
            horizMargin = horizMargin,
            gap = gap,
            sourceBoundsInWindow = source,
            preferredWidthPx = preferredWidthPx,
            footerHeightPx = footerHeightPx,
            menuWidthPx = menuWidthPx,
            measuredMenuHeightPx = 960f,
            menuMaxHeightPx = menuMaxHeightPx,
            density = density,
        )

        val maxAllowedPreviewH = (availH - gap) * 0.56f
        assertTrue(
            "Preview width must shrink on short landscape viewport",
            placement.previewRect.width < preferredWidthPx,
        )
        assertTrue(
            "Preview height must respect 56% cap",
            placement.previewRect.height <= maxAllowedPreviewH + 0.5f,
        )
        assertEquals(
            "Square artwork + footer height invariant preserved",
            placement.previewRect.width + footerHeightPx,
            placement.previewRect.height,
            0.5f,
        )
        assertTrue(
            "Menu retains at least 120dp height budget",
            placement.menuRect.height >= 120f * density - 0.5f,
        )
        assertTrue("Preview stays below ceilY", placement.previewRect.top >= ceilY - 0.5f)
        assertTrue("Menu stays above floorY", placement.menuRect.bottom <= floorY + 0.5f)
        assertEquals(
            "No overlap between shrunk preview and menu",
            placement.previewRect.bottom + gap,
            placement.menuRect.top,
            0.5f,
        )
    }

    @Test
    fun flightProgressAndTransform_smoothlyOpensAndGlidesAllTheWayBackWithoutFlicker() {
        val source = Rect(left = 570f, top = 1900f, right = 1032f, bottom = 2440f)
        val target = Rect(left = 372f, top = 460f, right = 1032f, bottom = 1324f)
        val expectedStartScale = (source.width / target.width).coerceIn(0.45f, 1.35f)

        // Open start: sits directly on source card with alpha = 1f
        val openStartFlight = computeFloatingPreviewFlightProgress(
            linearProgress = 0f,
            closeFrom = null,
            reduceMotion = false,
        )
        assertEquals(0f, openStartFlight, 1e-4f)
        val openStartTransform = computeFloatingPreviewTransform(source, target, openStartFlight)
        assertEquals(1f, openStartTransform.alpha, 1e-4f)
        assertEquals(expectedStartScale, openStartTransform.scale, 1e-4f)
        assertEquals(source.center.x - target.center.x, openStartTransform.translationX, 0.5f)
        assertEquals(source.center.y - target.center.y, openStartTransform.translationY, 0.5f)

        // Open settled: sits pixel-exact at target with scale = 1f
        val openEndFlight = computeFloatingPreviewFlightProgress(
            linearProgress = 1f,
            closeFrom = null,
            reduceMotion = false,
        )
        assertEquals(1f, openEndFlight, 1e-4f)
        val openEndTransform = computeFloatingPreviewTransform(source, target, openEndFlight)
        assertEquals(1f, openEndTransform.alpha, 1e-4f)
        assertEquals(1f, openEndTransform.scale, 1e-4f)
        assertEquals(0f, openEndTransform.translationX, 1e-4f)
        assertEquals(0f, openEndTransform.translationY, 1e-4f)

        // Mid-close & late-close: smoothly gliding back without stalling motionless before unmount
        val midCloseFlight = computeFloatingPreviewFlightProgress(
            linearProgress = 0.5f,
            closeFrom = 1f,
            reduceMotion = false,
        )
        assertTrue("Mid-close flight must stay strictly between 0.08 and 0.90", midCloseFlight in 0.08f..0.90f)
        val lateCloseFlight = computeFloatingPreviewFlightProgress(
            linearProgress = 0.25f,
            closeFrom = 1f,
            reduceMotion = false,
        )
        assertTrue("Late-close flight must still be actively settling", lateCloseFlight in 0.01f..midCloseFlight)
        val midCloseTransform = computeFloatingPreviewTransform(source, target, midCloseFlight)
        assertEquals(1f, midCloseTransform.alpha, 1e-4f)
        assertTrue(midCloseTransform.scale > expectedStartScale && midCloseTransform.scale < 1f)

        // Close end: lands all the way back at exact source bounds & startScale
        val closeEndFlight = computeFloatingPreviewFlightProgress(
            linearProgress = 0f,
            closeFrom = 1f,
            reduceMotion = false,
        )
        assertEquals(0f, closeEndFlight, 1e-4f)
        val closeEndTransform = computeFloatingPreviewTransform(source, target, closeEndFlight)
        assertEquals(1f, closeEndTransform.alpha, 1e-4f)
        assertEquals(expectedStartScale, closeEndTransform.scale, 1e-4f)
        assertEquals(source.center.x - target.center.x, closeEndTransform.translationX, 0.5f)
        assertEquals(source.center.y - target.center.y, closeEndTransform.translationY, 0.5f)

        // Mid-open interruption close starts continuously from exact open spring position
        val openAt04 = computeFloatingPreviewFlightProgress(0.4f, closeFrom = null, reduceMotion = false)
        val closeStartAt04 = computeFloatingPreviewFlightProgress(0.4f, closeFrom = 0.4f, reduceMotion = false)
        assertEquals("No position jump when closing mid-open", openAt04, closeStartAt04, 1e-4f)

        // Empty/invalid source gracefully fades in place
        val invalidStart = computeFloatingPreviewTransform(Rect.Zero, target, 0f)
        assertEquals(0f, invalidStart.alpha, 1e-4f)
        assertEquals(0f, invalidStart.translationX, 1e-4f)
        assertEquals(0f, invalidStart.translationY, 1e-4f)

        // Public API spec defaults
        val spec = MochiFloatingPreviewSpec(
            sourceBoundsInWindow = source,
            preferredWidthDp = 220.dp,
        )
        assertEquals(92.dp, spec.footerHeightDp)
        assertNull(spec.onPreviewClick)
    }
}
