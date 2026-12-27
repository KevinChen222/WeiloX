// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.basic

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val source = Rect(left = 570f, top = 1900f, right = 1032f, bottom = 2362f)
        val target = Rect(left = 372f, top = 460f, right = 1032f, bottom = 1258f)
        val insetPx = 12f * density
        val localArtSize = target.width - 2f * insetPx
        val expectedStartScale = (source.width / localArtSize).coerceIn(0.10f, 1.80f)
        val expectedStartTx = (source.left - target.left) - insetPx * expectedStartScale
        val expectedStartTy = (source.top - target.top) - insetPx * expectedStartScale

        // Open start: inner artwork sits directly on source artwork with alpha = 1f
        val openStartFlight = computeFloatingPreviewFlightProgress(
            linearProgress = 0f,
            closeFrom = null,
            reduceMotion = false,
        )
        assertEquals(0f, openStartFlight, 1e-4f)
        val openStartTransform = computeFloatingPreviewTransform(source, target, openStartFlight, artworkInsetPx = insetPx)
        assertEquals(1f, openStartTransform.alpha, 1e-4f)
        assertEquals(expectedStartScale, openStartTransform.scale, 1e-4f)
        assertEquals(expectedStartTx, openStartTransform.translationX, 0.01f)
        assertEquals(expectedStartTy, openStartTransform.translationY, 0.01f)

        // Open settled: sits pixel-exact at target with scale = 1f
        val openEndFlight = computeFloatingPreviewFlightProgress(
            linearProgress = 1f,
            closeFrom = null,
            reduceMotion = false,
        )
        assertEquals(1f, openEndFlight, 1e-4f)
        val openEndTransform = computeFloatingPreviewTransform(source, target, openEndFlight, artworkInsetPx = insetPx)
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
        val midCloseTransform = computeFloatingPreviewTransform(source, target, midCloseFlight, artworkInsetPx = insetPx)
        assertEquals(1f, midCloseTransform.alpha, 1e-4f)
        assertTrue(midCloseTransform.scale > expectedStartScale && midCloseTransform.scale < 1f)

        // Close end: lands all the way back at exact source bounds & startScale
        val closeEndFlight = computeFloatingPreviewFlightProgress(
            linearProgress = 0f,
            closeFrom = 1f,
            reduceMotion = false,
        )
        assertEquals(0f, closeEndFlight, 1e-4f)
        val closeEndTransform = computeFloatingPreviewTransform(source, target, closeEndFlight, artworkInsetPx = insetPx)
        assertEquals(1f, closeEndTransform.alpha, 1e-4f)
        assertEquals(expectedStartScale, closeEndTransform.scale, 1e-4f)
        assertEquals(expectedStartTx, closeEndTransform.translationX, 0.01f)
        assertEquals(expectedStartTy, closeEndTransform.translationY, 0.01f)

        // Mid-open interruption close starts continuously from exact open spring position
        val openAt04 = computeFloatingPreviewFlightProgress(0.4f, closeFrom = null, reduceMotion = false)
        val closeStartAt04 = computeFloatingPreviewFlightProgress(0.4f, closeFrom = 0.4f, reduceMotion = false)
        assertEquals("No position jump when closing mid-open", openAt04, closeStartAt04, 1e-4f)

        // Small 46dp list thumbnail against 356dp prominent preview (324dp cover) starts at exact 46/324 scale
        val thumbSource = Rect(left = 60f, top = 420f, right = 60f + 46f * density, bottom = 420f + 46f * density)
        val prominentTarget = Rect(left = 96f, top = 420f, right = 96f + 356f * density, bottom = 420f + 429f * density)
        val thumbStart = computeFloatingPreviewTransform(
            sourceBoundsInOverlay = thumbSource,
            targetBoundsInOverlay = prominentTarget,
            flightProgress = 0f,
            artworkInsetPx = 16f * density,
        )
        assertEquals(46f / 324f, thumbStart.scale, 1e-4f)

        // Empty/invalid source gracefully fades in place
        val invalidStart = computeFloatingPreviewTransform(Rect.Zero, target, 0f, artworkInsetPx = insetPx)
        assertEquals(0f, invalidStart.alpha, 1e-4f)
        assertEquals(0f, invalidStart.translationX, 1e-4f)
        assertEquals(0f, invalidStart.translationY, 1e-4f)

        // Public API spec defaults
        val spec = MochiFloatingPreviewSpec(
            sourceBoundsInWindow = source,
            preferredWidthDp = 220.dp,
        )
        assertEquals(64.dp, spec.footerHeightDp)
        assertEquals(12.dp, spec.artworkInsetDp)
        assertTrue(spec.occlusion.isEmpty)
        assertNull(spec.onPreviewClick)
    }

    @Test
    fun artworkToArtworkTransform_landsInnerArtworkWithinSubPixelToleranceAcrossAllCardSizes() {
        val insetPx = 12f * density
        val cases = listOf(
            // (label, sourceArtworkBounds, previewCardWidthDp)
            Triple("search_thumb_46dp", Rect(60f, 520f, 60f + 46f * density, 520f + 46f * density), 216f),
            Triple("list_thumb_60dp", Rect(60f, 640f, 60f + 60f * density, 640f + 60f * density), 216f),
            Triple("carousel_156dp", Rect(60f, 920f, 60f + 156f * density, 920f + 156f * density), 216f),
            Triple("grid_178dp", Rect(560f, 1820f, 560f + 178f * density, 1820f + 178f * density), 216f),
            Triple("hero_272dp", Rect(60f, 340f, 60f + 272f * density, 340f + 320f * density), 272f),
        )

        for ((label, source, previewWDp) in cases) {
            val previewW = previewWDp * density
            val target = Rect(left = 180f, top = 420f, right = 180f + previewW, bottom = 420f + previewW + 58f * density)
            val transform = computeFloatingPreviewTransform(
                sourceBoundsInOverlay = source,
                targetBoundsInOverlay = target,
                flightProgress = 0f,
                artworkInsetPx = insetPx,
            )
            // With TransformOrigin(0f, 0f) on card at target.topLeft:
            // screenPt = target.topLeft + translation + localPt * scale
            val localArtSize = previewW - 2f * insetPx
            val landedLeft = target.left + transform.translationX + insetPx * transform.scale
            val landedTop = target.top + transform.translationY + insetPx * transform.scale
            val landedRight = target.left + transform.translationX + (insetPx + localArtSize) * transform.scale
            val landedBottom = target.top + transform.translationY + (insetPx + localArtSize) * transform.scale

            assertEquals("$label left error", source.left, landedLeft, 0.01f)
            assertEquals("$label top error", source.top, landedTop, 0.01f)
            assertEquals("$label right error", source.right, landedRight, 0.01f)
            assertEquals("$label bottom (square) error", source.top + source.width, landedBottom, 0.01f)
        }
    }

    @Test
    fun measuredPreviewHeight_producesCompactPortraitHeightAndStableLandscapeShrink() {
        val source = Rect(left = 60f, top = 720f, right = 594f, bottom = 1254f)
        // Compact 1-line title card: artwork (220 - 24 = 196dp) + 12dp top + 58dp footer = 266dp
        val compactMeasuredH = 266f * density
        val compactPlacement = computeAnchoredFloatingPreviewPlacement(
            containerW = containerW,
            containerH = containerH,
            safeTop = safeTop,
            safeBottom = safeBottom,
            horizMargin = horizMargin,
            gap = gap,
            sourceBoundsInWindow = source,
            preferredWidthPx = preferredWidthPx,
            footerHeightPx = 64f * density,
            menuWidthPx = menuWidthPx,
            measuredMenuHeightPx = measuredMenuHeightPx,
            menuMaxHeightPx = menuMaxHeightPx,
            density = density,
            measuredPreviewHeightPx = compactMeasuredH,
            measuredPreviewWidthPx = preferredWidthPx,
        )
        assertEquals("Portrait card preserves exact compact measured height", compactMeasuredH, compactPlacement.previewRect.height, 0.5f)
        assertEquals("Menu sits exactly gap below compact card", compactPlacement.previewRect.bottom + gap, compactPlacement.menuRect.top, 0.5f)

        // Short landscape viewport: shrinks proportionally and stays a fixed point on re-measure
        val landPass1 = computeAnchoredFloatingPreviewPlacement(
            containerW = 2400f,
            containerH = 1080f,
            safeTop = 0f,
            safeBottom = 48f,
            horizMargin = horizMargin,
            gap = gap,
            sourceBoundsInWindow = source,
            preferredWidthPx = preferredWidthPx,
            footerHeightPx = 64f * density,
            menuWidthPx = menuWidthPx,
            measuredMenuHeightPx = 900f,
            menuMaxHeightPx = menuMaxHeightPx,
            density = density,
            measuredPreviewHeightPx = compactMeasuredH,
            measuredPreviewWidthPx = preferredWidthPx,
        )
        val remeasuredFooterOffset = compactMeasuredH - preferredWidthPx
        val remeasuredH = landPass1.previewRect.width + remeasuredFooterOffset
        val landPass2 = computeAnchoredFloatingPreviewPlacement(
            containerW = 2400f,
            containerH = 1080f,
            safeTop = 0f,
            safeBottom = 48f,
            horizMargin = horizMargin,
            gap = gap,
            sourceBoundsInWindow = source,
            preferredWidthPx = preferredWidthPx,
            footerHeightPx = 64f * density,
            menuWidthPx = menuWidthPx,
            measuredMenuHeightPx = 900f,
            menuMaxHeightPx = menuMaxHeightPx,
            density = density,
            measuredPreviewHeightPx = remeasuredH,
            measuredPreviewWidthPx = landPass1.previewRect.width,
        )
        assertEquals("Landscape shrink width must be fixed-point stable", landPass1.previewRect.width, landPass2.previewRect.width, 0.5f)
        assertEquals("Landscape shrink height must be fixed-point stable", landPass1.previewRect.height, landPass2.previewRect.height, 0.5f)
    }

    @Test
    fun occluderOverlapDetection_andMaskAndSourceRevealCurves() {
        val miniPlayer = MochiRoundedOccluder(Rect(48f, 1980f, 1032f, 2112f), cornerRadiusPx = 66f)
        val topFeather = MochiTopFeatherOccluder(solidEndYPx = 96f, fadeEndYPx = 312f)
        val backButton = MochiRoundedOccluder(Rect(60f, 126f, 192f, 258f), cornerRadiusPx = 66f)

        val bottomCard = Rect(60f, 1680f, 540f, 2160f)
        val midCard = Rect(60f, 920f, 540f, 1400f)
        val topCard = Rect(60f, 160f, 540f, 640f)

        assertTrue(doesSourceOverlapBottomOccluders(bottomCard, listOf(miniPlayer)))
        assertFalse(doesSourceOverlapBottomOccluders(midCard, listOf(miniPlayer)))
        assertTrue(doesSourceOverlapTopOccluders(topCard, topFeather, listOf(backButton)))
        assertFalse(doesSourceOverlapTopOccluders(midCard, topFeather, listOf(backButton)))

        // Top mask strength curve: 1f at flight <= 0.18, smooth falloff to 0f at flight >= 0.78
        assertEquals(0f, computeFloatingPreviewTopMaskStrength(0.10f, sourceOverlapsTop = false), 1e-4f)
        assertEquals(1f, computeFloatingPreviewTopMaskStrength(0f, sourceOverlapsTop = true), 1e-4f)
        assertEquals(1f, computeFloatingPreviewTopMaskStrength(0.18f, sourceOverlapsTop = true), 1e-4f)
        val midTopMask = computeFloatingPreviewTopMaskStrength(0.48f, sourceOverlapsTop = true)
        assertTrue("Mid top mask should be smoothly attenuated", midTopMask in 0.40f..0.60f)
        assertEquals(0f, computeFloatingPreviewTopMaskStrength(0.78f, sourceOverlapsTop = true), 1e-4f)
        assertEquals(0f, computeFloatingPreviewTopMaskStrength(1f, sourceOverlapsTop = true), 1e-4f)

        // Source reveal curve: 1f before placed, 0f during open, 0f while high during close, smooth 0 -> 1 over [0.12 -> 0]
        assertEquals(1f, computeFloatingPreviewSourceRevealAlpha(0f, isClosing = false, previewPlaced = false), 1e-4f)
        assertEquals(0f, computeFloatingPreviewSourceRevealAlpha(0.05f, isClosing = false, previewPlaced = true), 1e-4f)
        assertEquals(0f, computeFloatingPreviewSourceRevealAlpha(0.20f, isClosing = true, previewPlaced = true), 1e-4f)
        assertEquals(0f, computeFloatingPreviewSourceRevealAlpha(0.12f, isClosing = true, previewPlaced = true), 1e-4f)
        val midReveal = computeFloatingPreviewSourceRevealAlpha(0.06f, isClosing = true, previewPlaced = true)
        assertEquals(0.5f, midReveal, 0.02f)
        assertEquals(1f, computeFloatingPreviewSourceRevealAlpha(0f, isClosing = true, previewPlaced = true), 1e-4f)

        // Post-close unmount regression: clearing closeFrom while visible=false or unmounted must NEVER slam back to 0f
        assertEquals(
            "Unmounting overlay with closeFrom cleared must keep source visible (1f)",
            1f,
            computeFloatingPreviewSourceRevealAlpha(
                flightProgress = 0f,
                isClosing = false,
                previewPlaced = true,
                isVisible = false,
                isOverlayMounted = true,
            ),
            1e-4f,
        )
        assertEquals(
            "Unmounted overlay must always keep source visible (1f)",
            1f,
            computeFloatingPreviewSourceRevealAlpha(
                flightProgress = 0f,
                isClosing = false,
                previewPlaced = true,
                isVisible = true,
                isOverlayMounted = false,
            ),
            1e-4f,
        )
    }

    @Test
    fun animatedPreviewBottomOcclusion_skipsMidScreenCardsAndReleasesBottomCardsOnceClear() {
        val miniPlayer = MochiRoundedOccluder(Rect(48f, 2880f, 1392f, 3050f), cornerRadiusPx = 66f)
        val insetPx = 12f * density

        // Mid-screen card (like Oasis on Samsung S24+) never touches the MiniPlayer at any flight progress
        val midSource = Rect(593f, 1000f, 1178f, 1585f)
        val midTarget = Rect(360f, 940f, 1178f, 1890f)
        for (p in listOf(0f, 0.1f, 0.35f, 0.65f, 0.95f, 1f)) {
            assertFalse(
                "Mid-screen card must skip bottom ClipOp.Difference at flight=$p",
                doesAnimatedPreviewOverlapOccluders(
                    sourceBoundsInOverlay = midSource,
                    targetBoundsInOverlay = midTarget,
                    flightProgress = p,
                    artworkInsetPx = insetPx,
                    occludersInOverlay = listOf(miniPlayer),
                ),
            )
        }

        // Bottom-row card starts behind MiniPlayer (flight = 0) and clears it well before landing at target
        val bottomSource = Rect(593f, 2500f, 1178f, 3085f)
        val bottomTarget = Rect(360f, 1100f, 1178f, 2050f)
        assertTrue(
            "Bottom card overlapping MiniPlayer at lift-off must enable bottom occlusion",
            doesAnimatedPreviewOverlapOccluders(
                sourceBoundsInOverlay = bottomSource,
                targetBoundsInOverlay = bottomTarget,
                flightProgress = 0f,
                artworkInsetPx = insetPx,
                occludersInOverlay = listOf(miniPlayer),
            ),
        )
        assertFalse(
            "Bottom card must disable bottom ClipOp.Difference once lifted clear of MiniPlayer",
            doesAnimatedPreviewOverlapOccluders(
                sourceBoundsInOverlay = bottomSource,
                targetBoundsInOverlay = bottomTarget,
                flightProgress = 0.65f,
                artworkInsetPx = insetPx,
                occludersInOverlay = listOf(miniPlayer),
            ),
        )
    }

    @Test
    fun liveArtworkBoundsInOverlay_tracksExactInnerArtworkAcrossFlightAndHandoffCurves() {
        val insetPx = 12f * density
        val source = Rect(left = 570f, top = 1900f, right = 1032f, bottom = 2362f)
        val previewW = 230f * density
        val target = Rect(left = 342f, top = 480f, right = 342f + previewW, bottom = 480f + previewW + 64f * density)
        val expectedSettledArtSize = previewW - 2f * insetPx

        // At flight = 0f: inner artwork aligns sub-pixel identically with the original source card
        val atStart = computeFloatingPreviewLiveArtworkBoundsInOverlay(
            sourceBoundsInOverlay = source,
            targetBoundsInOverlay = target,
            flightProgress = 0f,
            artworkInsetPx = insetPx,
        )
        assertEquals(source.left, atStart.left, 0.01f)
        assertEquals(source.top, atStart.top, 0.01f)
        assertEquals(source.right, atStart.right, 0.01f)
        assertEquals(source.top + source.width, atStart.bottom, 0.01f)

        // At flight = 1f (settled floating preview): matches inset square inside target card
        val atSettled = computeFloatingPreviewLiveArtworkBoundsInOverlay(
            sourceBoundsInOverlay = source,
            targetBoundsInOverlay = target,
            flightProgress = 1f,
            artworkInsetPx = insetPx,
        )
        assertEquals(target.left + insetPx, atSettled.left, 0.01f)
        assertEquals(target.top + insetPx, atSettled.top, 0.01f)
        assertEquals(target.right - insetPx, atSettled.right, 0.01f)
        assertEquals(target.top + insetPx + expectedSettledArtSize, atSettled.bottom, 0.01f)

        // At flight = 0.5f (mid-open tap): strictly between start and settled, square aspect preserved
        val atMid = computeFloatingPreviewLiveArtworkBoundsInOverlay(
            sourceBoundsInOverlay = source,
            targetBoundsInOverlay = target,
            flightProgress = 0.5f,
            artworkInsetPx = insetPx,
        )
        assertEquals("Mid-flight artwork stays square", atMid.width, atMid.height, 0.01f)
        assertTrue(atMid.top < atStart.top && atMid.top > atSettled.top)
        assertTrue(atMid.width > atStart.width && atMid.width < atSettled.width)

        // Handoff dissolve curves: start at 1f on Frame 0 (zero pop), fade monotonically to 0f,
        // with preview card chrome vanishing ahead of menu panel by remain <= 0.35f
        assertEquals(1f, computeFloatingPreviewHandoffMenuAlpha(1f), 1e-4f)
        assertEquals(0.25f, computeFloatingPreviewHandoffMenuAlpha(0.5f), 1e-4f)
        assertEquals(0f, computeFloatingPreviewHandoffMenuAlpha(0f), 1e-4f)

        assertEquals(1f, computeFloatingPreviewHandoffChromeAlpha(1f), 1e-4f)
        val chromeMid = computeFloatingPreviewHandoffChromeAlpha(0.675f)
        assertTrue("Chrome dissolves smoothly near mid-window", chromeMid in 0.45f..0.55f)
        assertEquals(0f, computeFloatingPreviewHandoffChromeAlpha(0.35f), 1e-4f)
        assertEquals(0f, computeFloatingPreviewHandoffChromeAlpha(0f), 1e-4f)

        // Handoff exit immediately releases source visibility alpha to 1f
        assertEquals(
            1f,
            computeFloatingPreviewSourceRevealAlpha(
                flightProgress = 1f,
                isClosing = true,
                previewPlaced = true,
                isVisible = false,
                isOverlayMounted = true,
                isHandoffExit = true,
            ),
            1e-4f,
        )

        // MochiFloatingPreviewSpec forwards live artwork rect and returns handoff boolean
        var receivedRect: Rect? = null
        val spec = MochiFloatingPreviewSpec(
            sourceBoundsInWindow = source,
            preferredWidthDp = 230.dp,
            onPreviewClick = { rect ->
                receivedRect = rect
                true
            },
        )
        assertEquals(true, spec.onPreviewClick?.invoke(atSettled))
        assertEquals(atSettled, receivedRect)
    }

    @Test
    fun fullBleedPortraitHero_preservesAspectRatio_liftsFromPressedScale_andLandsZeroPxOnAllFourEdges() {
        val heroAspect = 272f / 320f
        val heroW = 272f * density
        val heroH = 320f * density
        val source = Rect(left = 20f * density, top = 210f * density, right = 20f * density + heroW, bottom = 210f * density + heroH)
        val preferredLiftW = 280.16f * density

        val placement = computeAnchoredFloatingPreviewPlacement(
            containerW = containerW,
            containerH = containerH,
            safeTop = safeTop,
            safeBottom = safeBottom,
            horizMargin = horizMargin,
            gap = gap,
            sourceBoundsInWindow = source,
            preferredWidthPx = preferredLiftW,
            footerHeightPx = 0f,
            menuWidthPx = menuWidthPx,
            measuredMenuHeightPx = measuredMenuHeightPx,
            menuMaxHeightPx = menuMaxHeightPx,
            density = density,
            artworkAspectRatio = heroAspect,
        )
        val target = placement.previewRect
        assertEquals("Portrait hero preserves exact 272:320 aspect ratio", heroAspect, target.width / target.height, 1e-3f)
        assertEquals("Portrait hero lifts slightly wider than source", preferredLiftW, target.width, 0.5f)
        assertEquals("Menu sits exactly gap below portrait hero", target.bottom + gap, placement.menuRect.top, 0.5f)

        // Short landscape viewport shrinks proportionally while preserving 272:320 aspect ratio and fixed point
        val landPass1 = computeAnchoredFloatingPreviewPlacement(
            containerW = 2400f,
            containerH = 1080f,
            safeTop = 0f,
            safeBottom = 48f,
            horizMargin = horizMargin,
            gap = gap,
            sourceBoundsInWindow = source,
            preferredWidthPx = preferredLiftW,
            footerHeightPx = 0f,
            menuWidthPx = menuWidthPx,
            measuredMenuHeightPx = 900f,
            menuMaxHeightPx = menuMaxHeightPx,
            density = density,
            artworkAspectRatio = heroAspect,
        )
        assertTrue("Landscape shrinks hero width below preferred", landPass1.previewRect.width < preferredLiftW)
        assertEquals(
            "Landscape shrink preserves exact portrait aspect ratio",
            heroAspect,
            landPass1.previewRect.width / landPass1.previewRect.height,
            1e-3f,
        )
        val landPass2 = computeAnchoredFloatingPreviewPlacement(
            containerW = 2400f,
            containerH = 1080f,
            safeTop = 0f,
            safeBottom = 48f,
            horizMargin = horizMargin,
            gap = gap,
            sourceBoundsInWindow = source,
            preferredWidthPx = preferredLiftW,
            footerHeightPx = 0f,
            menuWidthPx = menuWidthPx,
            measuredMenuHeightPx = 900f,
            menuMaxHeightPx = menuMaxHeightPx,
            density = density,
            measuredPreviewHeightPx = landPass1.previewRect.height,
            measuredPreviewWidthPx = landPass1.previewRect.width,
            artworkAspectRatio = heroAspect,
        )
        assertEquals("Landscape portrait shrink is fixed-point stable", landPass1.previewRect, landPass2.previewRect)

        // Open Frame 0 with openStartPressScale = 0.96f matches the pressed Hero card centered inside source
        val pressScale = 0.96f
        val openStart = computeFloatingPreviewTransform(
            sourceBoundsInOverlay = source,
            targetBoundsInOverlay = target,
            flightProgress = 0f,
            artworkInsetPx = 0f,
            isOpening = true,
            openStartPressScale = pressScale,
        )
        val openStartLeft = target.left + openStart.translationX
        val openStartTop = target.top + openStart.translationY
        val openStartW = target.width * openStart.scale
        val openStartH = target.height * openStart.scale
        assertEquals("Open Frame 0 center X matches source center", source.center.x, openStartLeft + openStartW * 0.5f, 0.05f)
        assertEquals("Open Frame 0 center Y matches source center", source.center.y, openStartTop + openStartH * 0.5f, 0.05f)
        assertEquals("Open Frame 0 width matches 0.96x pressed card", source.width * pressScale, openStartW, 0.05f)
        assertEquals("Open Frame 0 height matches 0.96x pressed card", source.height * pressScale, openStartH, 0.05f)
        assertTrue("Open lifts outward (scale < 1f), never shrinking inward", openStart.scale < 1f)

        // By flight = 0.35f press compression has fully released so mid-open & close share identical geometry
        val openAt035 = computeFloatingPreviewTransform(
            sourceBoundsInOverlay = source,
            targetBoundsInOverlay = target,
            flightProgress = 0.35f,
            artworkInsetPx = 0f,
            isOpening = true,
            openStartPressScale = pressScale,
        )
        val closeAt035 = computeFloatingPreviewTransform(
            sourceBoundsInOverlay = source,
            targetBoundsInOverlay = target,
            flightProgress = 0.35f,
            artworkInsetPx = 0f,
            isOpening = false,
            openStartPressScale = pressScale,
        )
        assertEquals(closeAt035.scale, openAt035.scale, 1e-4f)
        assertEquals(closeAt035.translationX, openAt035.translationX, 0.01f)
        assertEquals(closeAt035.translationY, openAt035.translationY, 0.01f)

        // Close landing at flight = 0f hits all 4 edges of resting 272x320 Hero card within 0.01px
        val closeEnd = computeFloatingPreviewTransform(
            sourceBoundsInOverlay = source,
            targetBoundsInOverlay = target,
            flightProgress = 0f,
            artworkInsetPx = 0f,
            isOpening = false,
            openStartPressScale = pressScale,
        )
        val landedLeft = target.left + closeEnd.translationX
        val landedTop = target.top + closeEnd.translationY
        val landedRight = landedLeft + target.width * closeEnd.scale
        val landedBottom = landedTop + target.height * closeEnd.scale
        assertEquals("Hero close left error", source.left, landedLeft, 0.02f)
        assertEquals("Hero close top error", source.top, landedTop, 0.02f)
        assertEquals("Hero close right error", source.right, landedRight, 0.02f)
        assertEquals("Hero close bottom error", source.bottom, landedBottom, 0.02f)

        // Live artwork bounds at settled flight = 1f preserve exact portrait rect for preview-tap zoom handoff
        val settledLiveArt = computeFloatingPreviewLiveArtworkBoundsInOverlay(
            sourceBoundsInOverlay = source,
            targetBoundsInOverlay = target,
            flightProgress = 1f,
            artworkInsetPx = 0f,
            artworkAspectRatio = heroAspect,
            isOpening = true,
            openStartPressScale = pressScale,
        )
        assertEquals(target.left, settledLiveArt.left, 0.02f)
        assertEquals(target.top, settledLiveArt.top, 0.02f)
        assertEquals(target.right, settledLiveArt.right, 0.02f)
        assertEquals(target.bottom, settledLiveArt.bottom, 0.02f)
    }
}
