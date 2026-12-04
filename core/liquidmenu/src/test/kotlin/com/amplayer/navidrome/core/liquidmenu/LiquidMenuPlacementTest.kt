package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidMenuPlacementTest {

    private val density = 3f
    private val viewportW = 393f * density // 1179px
    private val viewportH = 852f * density // 2556px
    private val statusBarPx = 54f * density
    private val navBarPx = 34f * density

    @Test
    fun defaultAnchorGapIsZeroAndDetachedGapPreventsTriggerOverlap() {
        assertEquals(0f, LiquidMenuAnchor.DEFAULT_ANCHOR_GAP_DP, 1e-4f)
        assertEquals(0f, LiquidMenuAnchor().anchorGapDp, 1e-4f)
        assertEquals(8f, LiquidMenuPlacementMath.DEFAULT_DETACHED_ANCHOR_GAP_DP, 1e-4f)
    }

    @Test
    fun topRightTriggerOpensBelowTriggerWithoutOverlappingIt() {
        // Album detail top-right [Share | ...] capsule flush with < back button
        val triggerRect = Rect(
            left = 291f * density,
            top = 60f * density,
            right = 379f * density,
            bottom = 102f * density,
        )
        val anchor = LiquidMenuAnchor(
            anchorBoundsInRoot = triggerRect,
            preferredWidthDp = 236f,
            horizontalMarginDp = 14f,
            anchorId = "album_more_capsule",
        )

        val placement = LiquidMenuPlacementMath.computePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            panelHeightPx = 320f * density,
            anchor = anchor,
            density = density,
            topInsetPx = statusBarPx,
            bottomInsetPx = navBarPx,
        )

        assertFalse("Top-right trigger should open downward", placement.opensAbove)
        assertEquals(0f, placement.anchorOriginYFraction, 1e-4f)
        assertEquals(triggerRect.right, placement.rightPx, 0.5f)
        assertEquals(
            "Top-right menu must open cleanly below trigger button without overlapping it",
            triggerRect.bottom + LiquidMenuPlacementMath.DEFAULT_DETACHED_ANCHOR_GAP_DP * density,
            placement.topPx,
            0.5f,
        )
        assertFalse(
            "Menu panel must not overlap original trigger button when room below exists",
            placement.boundsInRoot.overlaps(triggerRect),
        )
        assertTrue(
            "Origin X should be near the right side of the panel (${placement.anchorOriginXFraction})",
            placement.anchorOriginXFraction in 0.70f..0.95f,
        )
    }

    @Test
    fun lowerHalfTriggerFlipsAboveTriggerWithoutOverlappingIt() {
        // Now Playing lower-right "..." trigger
        val triggerRect = Rect(
            left = 335f * density,
            top = 560f * density,
            right = 371f * density,
            bottom = 596f * density,
        )
        val anchor = LiquidMenuAnchor(
            anchorBoundsInRoot = triggerRect,
            preferredWidthDp = 236f,
            horizontalMarginDp = 14f,
            anchorId = "now_playing_more",
        )
        val panelHeightPx = 380f * density

        val placement = LiquidMenuPlacementMath.computePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            panelHeightPx = panelHeightPx,
            anchor = anchor,
            density = density,
            topInsetPx = statusBarPx,
            bottomInsetPx = navBarPx,
        )

        assertTrue("Lower-half trigger with insufficient room below should flip above", placement.opensAbove)
        assertEquals(1f, placement.anchorOriginYFraction, 1e-4f)
        assertEquals(triggerRect.right, placement.rightPx, 0.5f)
        assertEquals(
            "Upward menu must open cleanly above trigger button without overlapping it",
            triggerRect.top - LiquidMenuPlacementMath.DEFAULT_DETACHED_ANCHOR_GAP_DP * density,
            placement.bottomPx,
            0.5f,
        )
        assertFalse(
            "Upward menu panel must not overlap original trigger button when room above exists",
            placement.boundsInRoot.overlaps(triggerRect),
        )
        assertTrue(placement.topPx >= statusBarPx + anchor.verticalEdgeInsetDp * density)
    }

    @Test
    fun topBarSortPillNeverGetsCoveredByMenuInBothHideTriggerModes() {
        // Top-right "排序 · 名称 A-Z" pill (~128dp x 38dp) in Library Albums page
        val sortPill = Rect(
            left = 251f * density,
            top = 60f * density,
            right = 379f * density,
            bottom = 98f * density,
        )
        for (hideSource in listOf(true, false)) {
            val placement = LiquidMenuPlacementMath.computePlacement(
                viewportWidthPx = viewportW,
                viewportHeightPx = viewportH,
                panelHeightPx = 420f * density,
                anchor = LiquidMenuAnchor(
                    anchorBoundsInRoot = sortPill,
                    preferredWidthDp = 244f,
                    horizontalMarginDp = 14f,
                    anchorGapDp = 0f,
                    hideTriggerSource = hideSource,
                    anchorId = "library_album_sort",
                ),
                density = density,
                topInsetPx = statusBarPx,
                bottomInsetPx = navBarPx,
            )

            assertFalse("Sort menu must open below top-bar pill (hideTriggerSource=$hideSource)", placement.opensAbove)
            assertEquals(
                sortPill.bottom + LiquidMenuPlacementMath.DEFAULT_DETACHED_ANCHOR_GAP_DP * density,
                placement.topPx,
                0.5f,
            )
            assertFalse(
                "Sort menu must never cover original trigger pill so re-tap cleanly dismisses",
                placement.boundsInRoot.overlaps(sortPill),
            )
        }
    }

    @Test
    fun explicitPositiveAnchorGapStillDetachesBelowAndAboveTrigger() {
        val triggerRect = Rect(
            left = 340f * density,
            top = 60f * density,
            right = 379f * density,
            bottom = 100f * density,
        )
        val anchor = LiquidMenuAnchor(
            anchorBoundsInRoot = triggerRect,
            preferredWidthDp = 236f,
            horizontalMarginDp = 14f,
            anchorGapDp = 6f,
        )

        val placement = LiquidMenuPlacementMath.computePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            panelHeightPx = 320f * density,
            anchor = anchor,
            density = density,
            topInsetPx = statusBarPx,
            bottomInsetPx = navBarPx,
        )

        assertFalse(placement.opensAbove)
        assertEquals(triggerRect.right, placement.rightPx, 0.5f)
        assertEquals(triggerRect.bottom + 6f * density, placement.topPx, 0.5f)
    }

    @Test
    fun leftSideTriggerAlignsPanelLeftEdgeFlushWithTrigger() {
        val triggerRect = Rect(
            left = 24f * density,
            top = 120f * density,
            right = 64f * density,
            bottom = 160f * density,
        )
        val anchor = LiquidMenuAnchor(
            anchorBoundsInRoot = triggerRect,
            preferredWidthDp = 236f,
            horizontalMarginDp = 14f,
        )

        val placement = LiquidMenuPlacementMath.computePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            panelHeightPx = 280f * density,
            anchor = anchor,
            density = density,
            topInsetPx = statusBarPx,
            bottomInsetPx = navBarPx,
        )

        assertFalse(placement.opensAbove)
        assertEquals(triggerRect.left, placement.leftPx, 0.5f)
        assertEquals(
            triggerRect.bottom + LiquidMenuPlacementMath.DEFAULT_DETACHED_ANCHOR_GAP_DP * density,
            placement.topPx,
            0.5f,
        )
        assertFalse(placement.boundsInRoot.overlaps(triggerRect))
        assertTrue(
            "Origin X should align toward left trigger (${placement.anchorOriginXFraction})",
            placement.anchorOriginXFraction in 0.05f..0.25f,
        )
    }

    @Test
    fun viewportClampsExtremeEdgeAnchorsWithinSafeMargins() {
        val nearEdgeTrigger = Rect(
            left = 2f * density,
            top = 790f * density,
            right = 32f * density,
            bottom = 820f * density,
        )
        val anchor = LiquidMenuAnchor(
            anchorBoundsInRoot = nearEdgeTrigger,
            preferredWidthDp = 236f,
            horizontalMarginDp = 14f,
            verticalEdgeInsetDp = 16f,
        )

        val placement = LiquidMenuPlacementMath.computePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            panelHeightPx = 900f * density,
            anchor = anchor,
            density = density,
            topInsetPx = statusBarPx,
            bottomInsetPx = navBarPx,
        )

        val expectedMinLeft = 14f * density
        val expectedSafeTop = statusBarPx + 16f * density
        val expectedSafeBottom = viewportH - navBarPx - 16f * density

        assertEquals(expectedMinLeft, placement.leftPx, 0.5f)
        assertTrue(placement.topPx >= expectedSafeTop - 0.5f)
        assertTrue(placement.bottomPx <= expectedSafeBottom + 0.5f)
        assertTrue(placement.rightPx <= viewportW - expectedMinLeft + 0.5f)
    }

    @Test
    fun nullAnchorBoundsUsesAnchorYFractionThresholdToFlipAbove() {
        val upperAnchor = LiquidMenuAnchor(anchorBoundsInRoot = null, anchorYFraction = 0.25f)
        val lowerAnchor = LiquidMenuAnchor(anchorBoundsInRoot = null, anchorYFraction = 0.72f)

        val upperPlacement = LiquidMenuPlacementMath.computePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            panelHeightPx = 300f * density,
            anchor = upperAnchor,
            density = density,
            topInsetPx = statusBarPx,
            bottomInsetPx = navBarPx,
        )
        val lowerPlacement = LiquidMenuPlacementMath.computePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            panelHeightPx = 300f * density,
            anchor = lowerAnchor,
            density = density,
            topInsetPx = statusBarPx,
            bottomInsetPx = navBarPx,
        )

        assertFalse(upperPlacement.opensAbove)
        assertEquals(0f, upperPlacement.anchorOriginYFraction, 1e-4f)
        assertTrue(lowerPlacement.opensAbove)
        assertEquals(1f, lowerPlacement.anchorOriginYFraction, 1e-4f)
    }

    @Test
    fun nonRootHostTranslatesAnchorBoundsAndTopInsetWithoutDoubleOffset() {
        val hostOrigin = Offset(24f * density, 60f * density)
        val hostW = 345f * density
        val hostH = 740f * density
        val triggerInRoot = Rect(
            left = 300f * density,
            top = 110f * density,
            right = 340f * density,
            bottom = 150f * density,
        )
        val anchor = LiquidMenuAnchor(
            anchorBoundsInRoot = triggerInRoot,
            preferredWidthDp = 236f,
            horizontalMarginDp = 14f,
            anchorGapDp = 0f,
        )

        val localPlacement = LiquidMenuPlacementMath.computePlacementInHost(
            hostWidthPx = hostW,
            hostHeightPx = hostH,
            hostOriginInRoot = hostOrigin,
            panelHeightPx = 300f * density,
            anchor = anchor,
            density = density,
            windowTopInsetPx = statusBarPx,
            windowBottomInsetPx = navBarPx,
        )

        val panelRightInRoot = hostOrigin.x + localPlacement.rightPx
        val panelTopInRoot = hostOrigin.y + localPlacement.topPx
        assertFalse(localPlacement.opensAbove)
        assertEquals(triggerInRoot.right, panelRightInRoot, 0.5f)
        assertEquals(
            triggerInRoot.bottom + LiquidMenuPlacementMath.DEFAULT_DETACHED_ANCHOR_GAP_DP * density,
            panelTopInRoot,
            0.5f,
        )
    }

    @Test
    fun estimateInitialPlacementSwitchesDirectionBetweenLowerAndUpperAnchors() {
        val lowerAnchor = LiquidMenuAnchor(
            anchorBoundsInRoot = Rect(335f * density, 560f * density, 365f * density, 590f * density),
        )
        val upperAnchor = LiquidMenuAnchor(
            anchorBoundsInRoot = Rect(340f * density, 60f * density, 379f * density, 100f * density),
        )

        val menu1Estimate = LiquidMenuPlacementMath.estimateInitialPlacement(
            anchor = lowerAnchor,
            hostWidthPx = viewportW,
            hostHeightPx = viewportH,
            hostOriginInRoot = Offset.Zero,
            density = density,
            windowTopInsetPx = statusBarPx,
            windowBottomInsetPx = navBarPx,
        )
        val menu2Estimate = LiquidMenuPlacementMath.estimateInitialPlacement(
            anchor = upperAnchor,
            hostWidthPx = viewportW,
            hostHeightPx = viewportH,
            hostOriginInRoot = Offset.Zero,
            density = density,
            windowTopInsetPx = statusBarPx,
            windowBottomInsetPx = navBarPx,
        )

        assertTrue("Lower Now Playing trigger must estimate opensAbove=true on frame 0", menu1Estimate.opensAbove)
        assertFalse("Top-right Album trigger must estimate opensAbove=false on frame 0", menu2Estimate.opensAbove)
    }

    @Test
    fun preferAboveOpensAboveMidScreenTitlePillAndFlipsBelowCompactHeader() {
        val controlsTitlePill = Rect(
            left = 24f * density,
            top = 510f * density,
            right = 270f * density,
            bottom = 556f * density,
        )
        val compactHeaderTitlePill = Rect(
            left = 94f * density,
            top = 62f * density,
            right = 270f * density,
            bottom = 110f * density,
        )
        val popoverHeightPx = 132f * density

        val controlsPlacement = LiquidMenuPlacementMath.computePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            panelHeightPx = popoverHeightPx,
            anchor = LiquidMenuAnchor(
                anchorBoundsInRoot = controlsTitlePill,
                preferredWidthDp = 224f,
                cornerRadiusDp = 28f,
                anchorGapDp = 8f,
                verticalPreference = LiquidMenuVerticalPreference.PREFER_ABOVE,
                hideTriggerSource = false,
            ),
            density = density,
            topInsetPx = statusBarPx,
            bottomInsetPx = navBarPx,
        )

        assertTrue("PREFER_ABOVE must open above mid-screen title pill even when room below exists", controlsPlacement.opensAbove)
        assertEquals(controlsTitlePill.left, controlsPlacement.leftPx, 0.5f)
        assertEquals(controlsTitlePill.top - 8f * density, controlsPlacement.bottomPx, 0.5f)

        val compactPlacement = LiquidMenuPlacementMath.computePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            panelHeightPx = popoverHeightPx,
            anchor = LiquidMenuAnchor(
                anchorBoundsInRoot = compactHeaderTitlePill,
                preferredWidthDp = 224f,
                cornerRadiusDp = 28f,
                anchorGapDp = 8f,
                verticalPreference = LiquidMenuVerticalPreference.PREFER_ABOVE,
                hideTriggerSource = false,
            ),
            density = density,
            topInsetPx = statusBarPx,
            bottomInsetPx = navBarPx,
        )

        assertFalse("PREFER_ABOVE must flip below compact header when room above is insufficient", compactPlacement.opensAbove)
        assertEquals(compactHeaderTitlePill.left, compactPlacement.leftPx, 0.5f)
        assertEquals(compactHeaderTitlePill.bottom + 8f * density, compactPlacement.topPx, 0.5f)
    }

    @Test
    fun wideAlbumCardsFollowLeftCenterRightAlignmentWithDefaultGap() {
        val panelWidthDp = 244f
        val panelHeightPx = 300f * density

        // 1. Left-column album card (174dp x 210dp) -> aligns left edge with card, opens below with 8dp gap
        val leftCard = Rect(
            left = 16f * density,
            top = 140f * density,
            right = 190f * density,
            bottom = 350f * density,
        )
        val leftPlacement = LiquidMenuPlacementMath.computePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            panelHeightPx = panelHeightPx,
            anchor = LiquidMenuAnchor(
                anchorBoundsInRoot = leftCard,
                preferredWidthDp = panelWidthDp,
                horizontalMarginDp = 14f,
            ),
            density = density,
            topInsetPx = statusBarPx,
            bottomInsetPx = navBarPx,
        )
        assertFalse("Upper-left card should open below", leftPlacement.opensAbove)
        assertEquals("Left card menu must align flush to card left edge", leftCard.left, leftPlacement.leftPx, 0.5f)
        assertEquals(
            "Wide card menu must detach with 8dp gap below card",
            leftCard.bottom + 8f * density,
            leftPlacement.topPx,
            0.5f,
        )

        // 2. Right-column album card (175dp x 210dp) -> aligns right edge with card
        val rightCard = Rect(
            left = 202f * density,
            top = 140f * density,
            right = 377f * density,
            bottom = 350f * density,
        )
        val rightPlacement = LiquidMenuPlacementMath.computePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            panelHeightPx = panelHeightPx,
            anchor = LiquidMenuAnchor(
                anchorBoundsInRoot = rightCard,
                preferredWidthDp = panelWidthDp,
                horizontalMarginDp = 14f,
            ),
            density = density,
            topInsetPx = statusBarPx,
            bottomInsetPx = navBarPx,
        )
        assertFalse("Upper-right card should open below", rightPlacement.opensAbove)
        assertEquals("Right card menu must align flush to card right edge", rightCard.right, rightPlacement.rightPx, 0.5f)
        assertEquals(rightCard.bottom + 8f * density, rightPlacement.topPx, 0.5f)

        // 3. Centered card (160dp x 200dp) -> centers horizontally relative to card and flips above when lower
        val centeredLowerCard = Rect(
            left = 116.5f * density,
            top = 560f * density,
            right = 276.5f * density,
            bottom = 760f * density,
        )
        val centerPlacement = LiquidMenuPlacementMath.computePlacement(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            panelHeightPx = panelHeightPx,
            anchor = LiquidMenuAnchor(
                anchorBoundsInRoot = centeredLowerCard,
                preferredWidthDp = panelWidthDp,
                horizontalMarginDp = 14f,
            ),
            density = density,
            topInsetPx = statusBarPx,
            bottomInsetPx = navBarPx,
        )
        assertTrue("Lower centered card should flip above", centerPlacement.opensAbove)
        val expectedCenteredLeft = centeredLowerCard.center.x - panelWidthDp * density * 0.5f
        assertEquals("Centered card menu must center horizontally on card", expectedCenteredLeft, centerPlacement.leftPx, 0.5f)
        assertEquals(
            "Upward card menu must detach with 8dp gap above card",
            centeredLowerCard.top - 8f * density,
            centerPlacement.bottomPx,
            0.5f,
        )
    }
}
