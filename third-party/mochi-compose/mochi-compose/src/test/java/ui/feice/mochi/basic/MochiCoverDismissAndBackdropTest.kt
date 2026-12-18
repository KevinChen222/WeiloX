// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.basic

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import com.kyant.backdrop.Backdrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.basic.menu.MochiCoverDismissPolicy
import ui.feice.mochi.basic.menu.MochiReopenSuppressionGuard
import ui.feice.mochi.effect.glass.mochiBackdropFromRaw

class MochiCoverDismissAndBackdropTest {

    @Test
    fun coverDismissPolicy_reservesCompactAnchorAndIgnoresWideOrDetachAnchors() {
        val compactButton = Rect(left = 900f, top = 120f, right = 1020f, bottom = 240f) // 120px wide
        val panelWidth = 732f // 244dp @ 3x

        // Cover mode + compact anchor (< 85% of panel width) -> reserved
        val reserved = MochiCoverDismissPolicy.resolveReservedAnchorRect(
            cover = true,
            anchorRect = compactButton,
            panelWidthPx = panelWidth,
        )
        assertEquals(compactButton, reserved)

        // Detach mode -> never reserves anchor inside panel
        assertNull(
            MochiCoverDismissPolicy.resolveReservedAnchorRect(
                cover = false,
                anchorRect = compactButton,
                panelWidthPx = panelWidth,
            ),
        )

        // Wide anchor (>= 85% of panel width, e.g. full-width song row) -> never blocks top items
        val wideRow = Rect(left = 48f, top = 300f, right = 1032f, bottom = 468f) // 984px >= 732 * 0.85
        assertNull(
            MochiCoverDismissPolicy.resolveReservedAnchorRect(
                cover = true,
                anchorRect = wideRow,
                panelWidthPx = panelWidth,
            ),
        )

        // Exact boundary at 0.85f -> does NOT block
        val exactBoundary = Rect(left = 0f, top = 0f, right = panelWidth * 0.85f, bottom = 100f)
        assertNull(
            MochiCoverDismissPolicy.resolveReservedAnchorRect(
                cover = true,
                anchorRect = exactBoundary,
                panelWidthPx = panelWidth,
            ),
        )
    }

    @Test
    fun coverDismissPolicy_tapInsideCompactAnchorDismissesAndDragOutSelects() {
        val anchor = Rect(left = 900f, top = 120f, right = 1020f, bottom = 240f)
        val down = Offset(960f, 180f)
        val upSameSpot = Offset(964f, 182f)
        val touchSlop = 24f
        val dragHysteresis = 18f

        // Quick tap inside anchor dismisses
        assertTrue(
            MochiCoverDismissPolicy.shouldDismissTapAtReservedAnchor(
                downPos = down,
                upPos = upSameSpot,
                reservedAnchorRect = anchor,
                slopPx = touchSlop,
            ),
        )

        // Micro-movement still inside anchor does NOT claim drag even if moved >= threshold
        assertFalse(
            MochiCoverDismissPolicy.shouldClaimDragFromReservedAnchor(
                movedPx = 30f,
                dragHysteresisPx = dragHysteresis,
                touchSlopPx = touchSlop,
                currentPos = Offset(990f, 180f),
                reservedAnchorRect = anchor,
            ),
        )

        // Moving outside anchor below max(hysteresis, touchSlop) does NOT claim drag
        assertFalse(
            MochiCoverDismissPolicy.shouldClaimDragFromReservedAnchor(
                movedPx = 20f,
                dragHysteresisPx = dragHysteresis,
                touchSlopPx = touchSlop,
                currentPos = Offset(960f, 260f),
                reservedAnchorRect = anchor,
            ),
        )

        // Dragging past max(hysteresis, touchSlop) AND leaving anchor transitions into slide-to-select
        assertTrue(
            MochiCoverDismissPolicy.shouldClaimDragFromReservedAnchor(
                movedPx = 80f,
                dragHysteresisPx = dragHysteresis,
                touchSlopPx = touchSlop,
                currentPos = Offset(960f, 260f),
                reservedAnchorRect = anchor,
            ),
        )
    }

    @Test
    fun reopenSuppressionGuard_suppressesWithin280msAndExpiresCleanly() {
        var nowMs = 1_000L
        val guard = MochiReopenSuppressionGuard(uptimeMsProvider = { nowMs })
        val anchor = Rect(left = 900f, top = 120f, right = 1020f, bottom = 240f)
        val distantAnchor = Rect(left = 40f, top = 900f, right = 160f, bottom = 1020f)

        assertFalse(guard.isSuppressed(anchor))

        guard.recordDismiss(anchor)
        assertTrue(guard.isSuppressed(anchor))
        assertFalse("Unrelated distant trigger must not be suppressed", guard.isSuppressed(distantAnchor))

        nowMs = 1_280L
        assertTrue("Still suppressed at exact 280ms boundary", guard.isSuppressed(anchor))

        nowMs = 1_281L
        assertFalse("Expired after 280ms reopen-suppression window", guard.isSuppressed(anchor))
    }

    @Test
    fun mochiBackdropFromRaw_returnsNullForNullInput() {
        assertNull(mochiBackdropFromRaw(null))
    }

    @Test
    fun mochiBackdropFromRaw_wrapsBackdropWithoutDuplicateLayerAndRejectsInvalidValues() {
        // kyant0:backdrop:1.0.6 ships classfile version 65 (JVM 21); skip Backdrop instantiation on JVM 17.
        val jvmMajor = System.getProperty("java.specification.version")?.substringBefore('.')?.toIntOrNull() ?: 0
        org.junit.Assume.assumeTrue(
            "Requires JVM 21+ to load com.kyant.backdrop.Backdrop (class file version 65.0)",
            jvmMajor >= 21,
        )
        assertNull(mochiBackdropFromRaw("not-a-backdrop"))
        assertNull(mochiBackdropFromRaw(42))

        val rawBackdrop = object : Backdrop {
            override val isCoordinatesDependent: Boolean = true
            override fun DrawScope.drawBackdrop(
                density: Density,
                coordinates: LayoutCoordinates?,
                layerBlock: (GraphicsLayerScope.() -> Unit)?,
            ) = Unit
        }

        val wrapped = mochiBackdropFromRaw(rawBackdrop)
        assertNotNull(wrapped)
        assertSame(rawBackdrop, wrapped!!.layer)
        assertSame(rawBackdrop, wrapped.face)
        assertSame(rawBackdrop, wrapped.source.layer)
        assertSame(wrapped, mochiBackdropFromRaw(wrapped))
    }

    @Test
    fun anchoredMenuPlacement_respectsCoverDetachAndPreferAbove() {
        val container = Size(1080f, 2400f)
        val anchor = Rect(left = 900f, top = 400f, right = 1020f, bottom = 520f)

        // Cover mode opens flush over anchor
        val coverPlacement = computeAnchoredMenuPlacement(
            anchor = anchor,
            container = container,
            panelWidthPx = 732f,
            contentHeightPx = 600f,
            maxHeightPx = 1200f,
            openMode = MochiOpenMode.Cover,
            align = MochiAlign.End,
            anchorGapPx = 24f,
            preferAbove = false,
            marginPx = 36f,
            safeTopPx = 100f,
            safeBottomPx = 100f,
        )
        assertFalse(coverPlacement.upward)
        assertEquals(anchor.top, coverPlacement.rect.top, 0.5f)
        assertEquals(anchor.right, coverPlacement.rect.right, 0.5f)

        // Detach mode never overlaps anchor
        val detachPlacement = computeAnchoredMenuPlacement(
            anchor = anchor,
            container = container,
            panelWidthPx = 732f,
            contentHeightPx = 600f,
            maxHeightPx = 1200f,
            openMode = MochiOpenMode.Detach,
            align = MochiAlign.End,
            anchorGapPx = 24f,
            preferAbove = false,
            marginPx = 36f,
            safeTopPx = 100f,
            safeBottomPx = 100f,
        )
        assertFalse(detachPlacement.upward)
        assertEquals(anchor.bottom + 24f, detachPlacement.rect.top, 0.5f)
        assertFalse(detachPlacement.rect.overlaps(anchor))

        // preferAbove opens upward when room permits
        val lowerAnchor = Rect(left = 200f, top = 1600f, right = 600f, bottom = 1720f)
        val abovePlacement = computeAnchoredMenuPlacement(
            anchor = lowerAnchor,
            container = container,
            panelWidthPx = 660f,
            contentHeightPx = 400f,
            maxHeightPx = 1000f,
            openMode = MochiOpenMode.Detach,
            align = MochiAlign.Start,
            anchorGapPx = 18f,
            preferAbove = true,
            marginPx = 36f,
            safeTopPx = 100f,
            safeBottomPx = 100f,
        )
        assertTrue(abovePlacement.upward)
        assertEquals(lowerAnchor.top - 18f, abovePlacement.rect.bottom, 0.5f)
    }

    @Test
    fun anchoredMenuController_externalDragCommitsHoveredTargetOnlyAfterMoving() {
        val controller = MochiAnchoredMenuController()
        controller.isMenuReadyForScrub = true
        var committedKey: String? = null
        controller.onEvaluateExternalPointer = { pos, moved ->
            if (moved && pos.y >= 300f) "item:play_next" else null
        }
        controller.onCommitExternalTarget = { committedKey = it }

        // Lifting without moving beyond threshold keeps menu open without committing
        controller.startExternalDrag(Offset(500f, 150f), movedBeyondThreshold = false)
        assertFalse(controller.finishExternalDrag(Offset(502f, 151f)))
        assertNull(committedKey)

        // Dragging onto target and releasing commits cleanly
        controller.startExternalDrag(Offset(500f, 150f), movedBeyondThreshold = false)
        controller.updateExternalDrag(Offset(500f, 340f), dragThresholdPx = 24f)
        assertEquals("item:play_next", controller.hoveredTargetKey)
        assertTrue(controller.finishExternalDrag(Offset(500f, 340f)))
        assertEquals("item:play_next", committedKey)
        assertFalse(controller.isExternalDragging)
        assertNull(controller.hoveredTargetKey)
    }

    @Test
    fun scrollableCustomMenu_doesNotYieldToClickableInitialDown_andClaimsVerticalScroll() {
        // Plain `.clickable` child consumes initial DOWN in Main pass: must NOT yield scroll ownership.
        assertFalse(
            shouldYieldAnchoredMenuToCustomChild(
                isCustomContent = true,
                changeConsumed = true,
                isPressed = true,
                isInitialDownEvent = true,
                canScrollVertically = true,
                dxFromDownPx = 0f,
                dyFromDownPx = 0f,
                touchSlopPx = 18f,
            ),
        )
        // Vertical drag beyond slop claims scrolling.
        assertTrue(
            shouldClaimAnchoredMenuVerticalScroll(
                canScrollVertically = true,
                dxFromDownPx = 4f,
                dyFromDownPx = -28f,
                touchSlopPx = 18f,
            ),
        )
        // Horizontal drag consumed by custom child (e.g. slider) yields cleanly instead of scrolling.
        assertFalse(
            shouldClaimAnchoredMenuVerticalScroll(
                canScrollVertically = true,
                dxFromDownPx = 36f,
                dyFromDownPx = 6f,
                touchSlopPx = 18f,
            ),
        )
        assertTrue(
            shouldYieldAnchoredMenuToCustomChild(
                isCustomContent = true,
                changeConsumed = true,
                isPressed = true,
                isInitialDownEvent = false,
                canScrollVertically = true,
                dxFromDownPx = 36f,
                dyFromDownPx = 6f,
                touchSlopPx = 18f,
            ),
        )
    }
}
