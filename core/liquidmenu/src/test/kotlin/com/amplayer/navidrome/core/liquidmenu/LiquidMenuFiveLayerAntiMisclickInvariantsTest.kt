package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Explicit regression test suite covering all 5 Cover-mode Liquid Menu Anchor Anti-Misclick &
 * Tap-to-Close invariants:
 * 1. Compact anchor (`•••` / circle / pill button) in Cover mode: tapping inside
 *    `activeTriggerButtonBoundsInRoot` dismisses menu and NEVER triggers top item.
 * 2. Wide trigger (`>= 0.85f * panelWidthPx`, e.g., full track row) returns `null` dismiss zone so
 *    top item remains clickable.
 * 3. Micro-jitter inside reserved anchor without exiting anchor bounds + lifting dismisses cleanly
 *    (does NOT hijack into drag-select).
 * 4. Dragging `>= max(6.dp, touchSlop)` AND physically exiting `activeTriggerButtonBoundsInRoot`
 *    claims drag for seamless slide-to-select.
 * 5. `REOPEN_SUPPRESSION_MS = 280L` suppresses accidental instant reopen on rapid tap within
 *    `max(24px, maxDim * 0.6f)`.
 */
class LiquidMenuFiveLayerAntiMisclickInvariantsTest {

    private val density = 3f
    private val dragHysteresisPx = 6f * density // 18px (6.dp)
    private val touchSlopPx = 8f * density // 24px (8.dp)
    private val panelWidthPx = 244f * density // 732px

    @Test
    fun invariant1_compactAnchorCoverModeTapDismissesAndNeverTriggersTopItem() {
        val registry = LiquidMenuTargetRegistry().apply {
            updatePanelFrame(originInRoot = Offset(400f, 180f), widthPx = panelWidthPx, heightPx = 900f)
            // Top item ("share_lyrics") overlaps the compact `•••` button at top-right of panel
            register(LiquidMenuTarget(id = "share_lyrics", boundsInContainer = Rect(30f, 30f, 702f, 168f), cornerRadiusPx = 66f))
            register(LiquidMenuTarget(id = "view_album", boundsInContainer = Rect(30f, 180f, 702f, 318f), cornerRadiusPx = 66f))
        }
        val compactMoreButton = Rect(left = 980f, top = 180f, right = 1100f, bottom = 300f) // 40dp x 40dp
        val outerToolbarCapsule = Rect(left = 840f, top = 180f, right = 1100f, bottom = 300f) // wider [Share | •••]
        val session = LiquidMenuDragSession().apply {
            targetRegistry = registry
            notifyTriggerOpening(
                triggerToken = Any(),
                anchorId = "detail_more",
                anchorBoundsInRoot = outerToolbarCapsule,
                triggerButtonBoundsInRoot = compactMoreButton,
            )
            updateOverlayVisibility(
                visible = true,
                anchorId = "detail_more",
                anchorBoundsInRoot = outerToolbarCapsule,
            )
            updateMenuReadyForScrub(true)
        }

        // Physical trigger rect is strictly the narrow `•••` button, never the wide enclosing capsule
        val effectiveZone = LiquidMenuTapPolicy.resolveEffectivePanelDismissZone(
            dismissZoneInRoot = session.resolveDismissZoneBoundsInRoot(outerToolbarCapsule, "detail_more"),
            panelWidthPx = panelWidthPx,
        )
        assertEquals(compactMoreButton, effectiveZone)

        val tapInsideMoreOverTopItem = Offset(1040f, 240f)
        assertEquals("share_lyrics", registry.hitTestInRoot(tapInsideMoreOverTopItem)?.id)

        // Preview hover is suppressed inside activeTriggerButtonBoundsInRoot
        session.previewHover(Any(), tapInsideMoreOverTopItem)
        assertNull("Hover must be suppressed on compact anchor button", session.hoveredTargetId)

        // Tap inside activeTriggerButtonBoundsInRoot MUST resolve to DISMISS_AT_ANCHOR (never trigger top item)
        val tapAction = LiquidMenuTapPolicy.evaluatePanelQuickTap(
            downInRoot = tapInsideMoreOverTopItem,
            upInRoot = tapInsideMoreOverTopItem + Offset(2f, -2f),
            anchorBoundsInRoot = effectiveZone,
            isMenuReadyForScrub = true,
            hitTargetId = "share_lyrics",
            commitQuickTapViaSession = true,
            anchorSlopPx = touchSlopPx,
        )
        assertEquals(PanelQuickTapAction.DISMISS_AT_ANCHOR, tapAction)

        // Meanwhile tapping the same top row OUTSIDE the narrow `•••` button still works cleanly
        val tapOutsideMoreOnTopItem = Offset(600f, 240f)
        assertEquals(
            PanelQuickTapAction.TARGET_HANDLES_TAP,
            LiquidMenuTapPolicy.evaluatePanelQuickTap(
                downInRoot = tapOutsideMoreOnTopItem,
                upInRoot = tapOutsideMoreOnTopItem,
                anchorBoundsInRoot = effectiveZone,
                isMenuReadyForScrub = true,
                hitTargetId = "share_lyrics",
                commitQuickTapViaSession = false,
                anchorSlopPx = touchSlopPx,
            ),
        )
    }

    @Test
    fun invariant2_wideTriggerAtOrAbove85PercentPanelWidthReturnsNullDismissZoneSoTopItemStaysClickable() {
        val thresholdWidth = panelWidthPx * 0.85f
        val justBelowThreshold = Rect(left = 40f, top = 600f, right = 40f + thresholdWidth - 2f, bottom = 744f)
        val exactAtThreshold = Rect(left = 40f, top = 600f, right = 40f + thresholdWidth, bottom = 744f)
        val fullTrackRow = Rect(left = 0f, top = 600f, right = 1080f, bottom = 768f)

        assertNotNull(
            "Trigger narrower than 0.85x panelWidth remains reserved",
            LiquidMenuTapPolicy.resolveEffectivePanelDismissZone(justBelowThreshold, panelWidthPx),
        )
        assertNull(
            "Trigger at exactly 0.85x panelWidth must return null dismiss zone",
            LiquidMenuTapPolicy.resolveEffectivePanelDismissZone(exactAtThreshold, panelWidthPx),
        )
        assertNull(
            "Full-width track row must return null dismiss zone",
            LiquidMenuTapPolicy.resolveEffectivePanelDismissZone(fullTrackRow, panelWidthPx),
        )

        // With null dismiss zone, tapping the top menu row fires the target cleanly
        val topItemTap = LiquidMenuTapPolicy.evaluatePanelQuickTap(
            downInRoot = Offset(500f, 650f),
            upInRoot = Offset(500f, 650f),
            anchorBoundsInRoot = LiquidMenuTapPolicy.resolveEffectivePanelDismissZone(fullTrackRow, panelWidthPx),
            isMenuReadyForScrub = true,
            hitTargetId = "top_action",
            commitQuickTapViaSession = false,
            anchorSlopPx = touchSlopPx,
        )
        assertEquals(PanelQuickTapAction.TARGET_HANDLES_TAP, topItemTap)
    }

    @Test
    fun invariant3_microJitterInsideReservedAnchorWithoutExitingDoesNotClaimDragAndDismissesOnLift() {
        val reservedAnchor = Rect(left = 980f, top = 180f, right = 1100f, bottom = 300f) // 120x120px

        // Even if finger jitters >= 6dp or >= touchSlop while STILL inside reservedAnchor, drag is NOT claimed
        assertFalse(
            "6dp..touchSlop jitter inside reserved anchor must not claim drag",
            LiquidMenuTapPolicy.shouldClaimDragFromReservedAnchor(
                movedPx = 20f,
                dragHysteresisPx = dragHysteresisPx,
                touchSlopPx = touchSlopPx,
                currentPosInRoot = Offset(1040f, 250f),
                anchorBoundsInRoot = reservedAnchor,
            ),
        )
        assertFalse(
            "Jitter exceeding touchSlop but staying inside reserved anchor must not claim drag",
            LiquidMenuTapPolicy.shouldClaimDragFromReservedAnchor(
                movedPx = 36f,
                dragHysteresisPx = dragHysteresisPx,
                touchSlopPx = touchSlopPx,
                currentPosInRoot = Offset(1065f, 275f),
                anchorBoundsInRoot = reservedAnchor,
            ),
        )

        // Lifting inside reserved anchor dismisses cleanly instead of firing overlapped item
        assertEquals(
            PanelQuickTapAction.DISMISS_AT_ANCHOR,
            LiquidMenuTapPolicy.evaluatePanelQuickTap(
                downInRoot = Offset(1030f, 230f),
                upInRoot = Offset(1065f, 265f),
                anchorBoundsInRoot = reservedAnchor,
                isMenuReadyForScrub = true,
                hitTargetId = "top_overlapped_item",
                commitQuickTapViaSession = true,
                anchorSlopPx = touchSlopPx,
            ),
        )
    }

    @Test
    fun invariant4_draggingPastMax6dpOrTouchSlopAndExitingAnchorClaimsDragForSeamlessSlideToSelect() {
        val reservedAnchor = Rect(left = 980f, top = 180f, right = 1100f, bottom = 300f)
        val requiredThreshold = maxOf(dragHysteresisPx, touchSlopPx) // 24px

        // Exited anchor rect, but distance < max(6dp, touchSlop) -> still does NOT claim drag
        assertFalse(
            "Exiting anchor before reaching max(6dp, touchSlop) must not claim drag",
            LiquidMenuTapPolicy.shouldClaimDragFromReservedAnchor(
                movedPx = requiredThreshold - 1f,
                dragHysteresisPx = dragHysteresisPx,
                touchSlopPx = touchSlopPx,
                currentPosInRoot = Offset(1040f, 310f),
                anchorBoundsInRoot = reservedAnchor,
            ),
        )

        // Moved >= max(6dp, touchSlop) AND physically exited reservedAnchor -> claims drag!
        assertTrue(
            "Dragging >= max(6dp, touchSlop) and physically exiting anchor must claim drag",
            LiquidMenuTapPolicy.shouldClaimDragFromReservedAnchor(
                movedPx = requiredThreshold,
                dragHysteresisPx = dragHysteresisPx,
                touchSlopPx = touchSlopPx,
                currentPosInRoot = Offset(1040f, 330f),
                anchorBoundsInRoot = reservedAnchor,
            ),
        )

        // End-to-end slide-to-select commit after claiming drag out of reserved anchor
        val registry = LiquidMenuTargetRegistry().apply {
            updatePanelFrame(originInRoot = Offset(400f, 180f), widthPx = panelWidthPx, heightPx = 900f)
            register(LiquidMenuTarget(id = "top_item", boundsInContainer = Rect(30f, 30f, 702f, 168f), cornerRadiusPx = 66f))
            register(LiquidMenuTarget(id = "second_item", boundsInContainer = Rect(30f, 190f, 702f, 328f), cornerRadiusPx = 66f))
        }
        val session = LiquidMenuDragSession().apply {
            targetRegistry = registry
            updateMenuReadyForScrub(true)
        }
        val commits = mutableListOf<String>()
        session.onCommitHovered = { commits += it }

        val lifecycle = LiquidMenuPanelDragLifecycle(session)
        val startInAnchor = Offset(1040f, 240f)
        val secondItemPoint = Offset(750f, 430f) // panel local (350, 250) -> second_item
        lifecycle.claimDrag(originInRoot = startInAnchor, initialPositionInRoot = secondItemPoint)
        assertEquals("second_item", session.hoveredTargetId)
        assertEquals(
            LiquidMenuDragOutcome.Committed("second_item"),
            lifecycle.finishDrag(secondItemPoint),
        )
        assertEquals(listOf("second_item"), commits)
    }

    @Test
    fun invariant5_reopenSuppression280msBlocksRapidTapWithinGeometricProximityRadius() {
        assertEquals(280L, LiquidMenuDragSession.REOPEN_SUPPRESSION_MS)

        var nowMs = 50_000L
        val session = LiquidMenuDragSession(uptimeMsProvider = { nowMs })
        val compactButton = Rect(left = 980f, top = 180f, right = 1100f, bottom = 300f) // maxDim = 120px -> radius = max(24, 72) = 72px

        session.notifyTriggerOpening(
            triggerToken = Any(),
            anchorId = null,
            anchorBoundsInRoot = compactButton,
            triggerButtonBoundsInRoot = compactButton,
        )
        session.updateOverlayVisibility(visible = true, anchorId = null, anchorBoundsInRoot = compactButton)
        session.dismissActiveMenu(anchorId = null, anchorBoundsInRoot = compactButton, invokeCallback = false)

        // Rapid tap 100ms later at a shifted bounds within max(24px, maxDim * 0.6f) = 72px -> SUPPRESSED
        nowMs += 100L
        val nearbyRect = compactButton.translate(50f, 0f) // center distance = 50px <= 72px
        assertTrue(
            "Tap within 280ms and geometric proximity radius must be suppressed",
            session.isReopenSuppressed(anchorId = null, triggerToken = Any(), triggerBoundsInRoot = nearbyRect),
        )
        assertEquals(
            TriggerDownAction.SUPPRESS_REOPEN,
            LiquidMenuTapPolicy.evaluateTriggerDown(
                isAnchorCurrentlyOpen = false,
                isReopenSuppressed = session.isReopenSuppressed(null, Any(), nearbyRect),
            ),
        )

        // Tap at exact 280ms boundary -> still suppressed
        nowMs = 50_000L + LiquidMenuDragSession.REOPEN_SUPPRESSION_MS
        assertTrue(
            "Tap at exact 280ms boundary remains suppressed",
            session.isReopenSuppressed(anchorId = null, triggerToken = Any(), triggerBoundsInRoot = nearbyRect),
        )

        // Tap on a distant button outside max(24px, maxDim * 0.6f) -> NOT suppressed even inside 280ms
        val distantButton = Rect(left = 100f, top = 180f, right = 220f, bottom = 300f)
        assertFalse(
            "Distant button outside geometric radius must not be suppressed",
            session.isReopenSuppressed(anchorId = null, triggerToken = Any(), triggerBoundsInRoot = distantButton),
        )

        // Tiny button (< 40px) enforces minimum 24px geometric proximity floor
        val tinySession = LiquidMenuDragSession(uptimeMsProvider = { nowMs })
        val tinyButton = Rect(left = 500f, top = 500f, right = 520f, bottom = 520f) // maxDim = 20 -> 0.6*20 = 12 < 24 -> floor 24px
        tinySession.dismissActiveMenu(anchorId = null, anchorBoundsInRoot = tinyButton, invokeCallback = false)
        assertTrue(
            "Tiny button enforces 24px minimum proximity radius (distance 20px <= 24px)",
            tinySession.isReopenSuppressed(null, Any(), tinyButton.translate(20f, 0f)),
        )
        assertFalse(
            "Tiny button allows tap beyond 24px proximity radius (distance 30px > 24px)",
            tinySession.isReopenSuppressed(null, Any(), tinyButton.translate(30f, 0f)),
        )

        // After 280ms expires -> original button can reopen cleanly
        nowMs = 50_000L + LiquidMenuDragSession.REOPEN_SUPPRESSION_MS + 1L
        assertFalse(
            "Reopen suppression expires after 280ms",
            session.isReopenSuppressed(anchorId = null, triggerToken = Any(), triggerBoundsInRoot = nearbyRect),
        )
    }
}
