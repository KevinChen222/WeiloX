package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidMenuAnchorTriggerPolicyTest {

    private val density = 3f
    private val touchSlopPx = 8f * density // 24px
    private val dragThresholdPx = 6f * density // 18px
    private val wideDragPx = LiquidMenuTriggerGesturePolicy.HOLD_POST_OPEN_WIDE_DRAG_DP * density // 42px

    @Test
    fun holdAutoOpenDelaysStayWithinSpecAndGuardScrollableLists() {
        val directDelay = LiquidMenuTriggerGesturePolicy.resolveHoldAutoOpenDelayMs(isInScrollableContainer = false)
        val scrollableButtonDelay = LiquidMenuTriggerGesturePolicy.resolveButtonHoldAutoOpenDelayMs(isInScrollableContainer = true)
        val scrollableRowDelay = LiquidMenuTriggerGesturePolicy.resolveHoldAutoOpenDelayMs(isInScrollableContainer = true)

        assertTrue("Non-scrollable hold delay must be in 280..320ms, got $directDelay", directDelay in 280L..320L)
        assertTrue("Scrollable button hold delay must be in 280..320ms, got $scrollableButtonDelay", scrollableButtonDelay in 280L..320L)
        assertTrue("Scrollable row hold delay must be in 280..320ms, got $scrollableRowDelay", scrollableRowDelay in 280L..320L)
        assertTrue("Scrollable button delay must be >= non-scrollable delay", scrollableButtonDelay >= directDelay)
        assertTrue(
            "Scrollable row hold delay must exceed nested button hold delay so child `...` opens before parent row",
            scrollableRowDelay > scrollableButtonDelay,
        )
    }

    @Test
    fun stationaryHoldTimeoutOpensMenuWhileMovedOrConsumedCancels() {
        assertEquals(
            TriggerGestureDecision.HOLD_AUTO_OPEN,
            LiquidMenuTriggerGesturePolicy.evaluateHoldTimeout(
                movedDistancePx = 0f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            TriggerGestureDecision.HOLD_AUTO_OPEN,
            LiquidMenuTriggerGesturePolicy.evaluateHoldTimeout(
                movedDistancePx = touchSlopPx,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            TriggerGestureDecision.CANCEL,
            LiquidMenuTriggerGesturePolicy.evaluateHoldTimeout(
                movedDistancePx = touchSlopPx + 1f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            TriggerGestureDecision.CANCEL,
            LiquidMenuTriggerGesturePolicy.evaluateHoldTimeout(
                movedDistancePx = 0f,
                touchSlopPx = touchSlopPx,
                isConsumed = true,
            ),
        )
    }

    @Test
    fun quickTapHoldOpenAndAntiMisfireScrollYieldCoexistCleanly() {
        // Quick tap opens menu
        assertEquals(
            TriggerGestureDecision.QUICK_TAP_OPEN,
            LiquidMenuTriggerGesturePolicy.evaluatePointerUp(
                heldDurationMs = 120L,
                movedDistancePx = 3f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )

        // Sub-slop tremor stays KEEP_HOLDING while waiting for tap-up or hold timeout
        assertEquals(
            TriggerGestureDecision.KEEP_HOLDING,
            LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                movedDistancePx = touchSlopPx,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )

        // Any pre-hold movement past touchSlop cancels cleanly (never drag-opens during scroll/swipe!)
        assertEquals(
            TriggerGestureDecision.CANCEL,
            LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                movedDistancePx = touchSlopPx + 2f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )

        // Consumed pointer (e.g. parent scroll / sheet dismiss) cancels cleanly
        assertEquals(
            TriggerGestureDecision.CANCEL,
            LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                movedDistancePx = 4f,
                touchSlopPx = touchSlopPx,
                isConsumed = true,
            ),
        )

        // Child trigger opening synchronously bumps triggerOpenEpoch so enclosing row hold cancels
        val session = LiquidMenuDragSession()
        val epochAtDown = session.triggerOpenEpoch
        session.notifyTriggerOpening(
            triggerToken = Any(),
            anchorId = "track_more",
            anchorBoundsInRoot = Rect(960f, 400f, 1104f, 544f),
        )
        assertTrue("notifyTriggerOpening must increment triggerOpenEpoch", session.triggerOpenEpoch > epochAtDown)
        assertEquals(
            TriggerGestureDecision.CANCEL,
            LiquidMenuTriggerGesturePolicy.evaluateHoldTimeout(
                movedDistancePx = 0f,
                touchSlopPx = touchSlopPx,
                isConsumed = session.triggerOpenEpoch != epochAtDown,
            ),
        )
    }

    @Test
    fun holdOpenLiftInPlaceStaysOpenWhilePostHoldDragSelectsAndCommits() {
        val compactButton = Rect(left = 980f, top = 180f, right = 1100f, bottom = 300f)
        val wideRow = Rect(left = 40f, top = 600f, right = 1040f, bottom = 768f)

        // Minor post-hold jitter under touchSlop or staying inside compact button does NOT engage drag-select,
        // ensuring lifting in place keeps the opened menu visible.
        assertFalse(
            LiquidMenuTriggerGesturePolicy.shouldEnterDragSelectAfterHoldOpen(
                movedSinceHoldPx = 18f,
                dragThresholdPx = dragThresholdPx,
                touchSlopPx = touchSlopPx,
                currentPosInRoot = Offset(1040f, 258f),
                triggerButtonBoundsInRoot = compactButton,
                wideDragPx = wideDragPx,
            ),
        )
        assertFalse(
            LiquidMenuTriggerGesturePolicy.shouldEnterDragSelectAfterHoldOpen(
                movedSinceHoldPx = 28f,
                dragThresholdPx = dragThresholdPx,
                touchSlopPx = touchSlopPx,
                currentPosInRoot = Offset(1040f, 268f),
                triggerButtonBoundsInRoot = compactButton,
                wideDragPx = wideDragPx,
            ),
        )

        // Deliberate drag leaving compact trigger beyond touchSlop immediately engages drag-select
        assertTrue(
            LiquidMenuTriggerGesturePolicy.shouldEnterDragSelectAfterHoldOpen(
                movedSinceHoldPx = 30f,
                dragThresholdPx = dragThresholdPx,
                touchSlopPx = touchSlopPx,
                currentPosInRoot = Offset(1040f, 340f),
                triggerButtonBoundsInRoot = compactButton,
                wideDragPx = wideDragPx,
            ),
        )

        // Deliberate drag >= 14dp inside a wide song row engages drag-select even before exiting row edges
        assertTrue(
            LiquidMenuTriggerGesturePolicy.shouldEnterDragSelectAfterHoldOpen(
                movedSinceHoldPx = wideDragPx,
                dragThresholdPx = dragThresholdPx,
                touchSlopPx = touchSlopPx,
                currentPosInRoot = Offset(500f, 700f),
                triggerButtonBoundsInRoot = wideRow,
                wideDragPx = wideDragPx,
            ),
        )

        // End-to-end session commit on hold + drag + lift
        val registry = LiquidMenuTargetRegistry().apply {
            updatePanelFrame(originInRoot = Offset(360f, 324f), widthPx = 740f, heightPx = 400f)
            register(LiquidMenuTarget(id = "sort_year", boundsInContainer = Rect(24f, 24f, 716f, 160f), cornerRadiusPx = 68f))
            register(LiquidMenuTarget(id = "sort_title", boundsInContainer = Rect(24f, 180f, 716f, 316f), cornerRadiusPx = 68f))
        }
        val session = LiquidMenuDragSession().apply {
            targetRegistry = registry
            updateMenuReadyForScrub(true)
        }
        var committedId: String? = null
        session.onCommitHovered = { committedId = it }

        val dragToken = Any()
        val holdOrigin = Offset(1040f, 240f)
        val targetPoint = Offset(360f + 350f, 324f + 240f) // sort_title
        session.beginDrag(
            token = dragToken,
            originInRoot = holdOrigin,
            initialPositionInRoot = targetPoint,
            movedBeyondThreshold = true,
            panelInitiated = false,
        )
        assertEquals("sort_title", session.hoveredTargetId)

        val outcome = session.finishDrag(dragToken, targetPoint)
        assertEquals(LiquidMenuDragOutcome.Committed("sort_title"), outcome)
        assertEquals("sort_title", committedId)
    }

    @Test
    fun tapOriginalTriggerWhileOpenDismissesWithoutReopeningForBothHideTriggerModes() {
        for (hideTriggerSource in listOf(true, false)) {
            var nowMs = 10_000L
            val session = LiquidMenuDragSession(uptimeMsProvider = { nowMs })
            val triggerToken = Any()
            val anchorBounds = Rect(left = 753f, top = 180f, right = 1137f, bottom = 294f)
            var openCount = 0
            var dismissCount = 0
            session.onRequestDismiss = { dismissCount += 1 }

            // 1. Open menu via trigger (even without explicit anchorId — token matching must survive!)
            val openOutcome = performQuickTapActivation(
                enabled = true,
                session = session,
                triggerToken = triggerToken,
                anchorId = null,
                resolveAnchorBounds = { anchorBounds },
                resolveButtonBounds = { anchorBounds },
                onFreezeBloomForOpen = {},
                onOpen = {
                    openCount += 1
                    session.updateOverlayVisibility(
                        visible = true,
                        anchorId = null,
                        anchorBoundsInRoot = anchorBounds,
                    )
                    session.updateMountedAnchor(
                        anchorId = null,
                        anchorBoundsInRoot = anchorBounds,
                        hidden = hideTriggerSource,
                    )
                },
            )
            assertEquals(TriggerQuickTapActivationOutcome.OPENED, openOutcome)
            assertEquals(1, openCount)
            assertTrue(
                "Anchor must report currently open regardless of hideTriggerSource=$hideTriggerSource",
                session.isAnchorCurrentlyOpen(anchorId = null, triggerToken = triggerToken, triggerBoundsInRoot = anchorBounds),
            )

            // 2. Re-tapping original trigger while open -> dismisses once, never reopens
            val dismissOutcome = performQuickTapActivation(
                enabled = true,
                session = session,
                triggerToken = triggerToken,
                anchorId = null,
                resolveAnchorBounds = { anchorBounds },
                resolveButtonBounds = { anchorBounds },
                onFreezeBloomForOpen = {},
                onOpen = { openCount += 1 },
            )
            assertEquals(TriggerQuickTapActivationOutcome.DISMISSED_OPEN_MENU, dismissOutcome)
            assertEquals(1, dismissCount)
            assertEquals(1, openCount)

            // 3. Simulating pointer UP 120ms after pointer DOWN dismiss -> extendReopenSuppression keeps reopen blocked
            nowMs += 120L
            session.extendReopenSuppression()
            nowMs += 200L // 320ms after DOWN, 200ms after UP -> still inside 280ms post-UP window!
            val suppressedOutcome = performQuickTapActivation(
                enabled = true,
                session = session,
                triggerToken = triggerToken,
                anchorId = null,
                resolveAnchorBounds = { anchorBounds },
                resolveButtonBounds = { anchorBounds },
                onFreezeBloomForOpen = {},
                onOpen = { openCount += 1 },
            )
            assertEquals(TriggerQuickTapActivationOutcome.SUPPRESSED_REOPEN, suppressedOutcome)
            assertEquals(1, openCount)

            // 4. After post-UP suppression window expires, trigger opens cleanly again
            nowMs += LiquidMenuDragSession.REOPEN_SUPPRESSION_MS + 1L
            val reopenOutcome = performQuickTapActivation(
                enabled = true,
                session = session,
                triggerToken = triggerToken,
                anchorId = null,
                resolveAnchorBounds = { anchorBounds },
                resolveButtonBounds = { anchorBounds },
                onFreezeBloomForOpen = {},
                onOpen = { openCount += 1 },
            )
            assertEquals(TriggerQuickTapActivationOutcome.OPENED, reopenOutcome)
            assertEquals(2, openCount)
        }
    }

    @Test
    fun tapOutsideAreaDismissesMenuAndExtendsSuppressionWithoutClobberingAnchor() {
        var nowMs = 20_000L
        val session = LiquidMenuDragSession(uptimeMsProvider = { nowMs })
        val triggerToken = Any()
        val anchorBounds = Rect(left = 980f, top = 180f, right = 1100f, bottom = 300f)

        session.notifyTriggerOpening(
            triggerToken = triggerToken,
            anchorId = "album_sort",
            anchorBoundsInRoot = anchorBounds,
            triggerButtonBoundsInRoot = anchorBounds,
        )
        session.updateOverlayVisibility(
            visible = true,
            anchorId = "album_sort",
            anchorBoundsInRoot = anchorBounds,
        )
        session.updateMountedAnchor(
            anchorId = "album_sort",
            anchorBoundsInRoot = anchorBounds,
            hidden = false,
        )

        // Outside scrim dismisses on DOWN, host sets visibility false, then pointer UP extends suppression
        session.dismissActiveMenu(
            anchorId = "album_sort",
            anchorBoundsInRoot = anchorBounds,
            invokeCallback = false,
        )
        session.updateOverlayVisibility(visible = false)
        assertFalse(session.isOverlayVisible)

        nowMs += 150L
        session.extendReopenSuppression()

        // Even 250ms after DOWN (100ms after UP), original anchor remains suppressed against stray pass-through
        nowMs += 100L
        assertTrue(
            session.isReopenSuppressed(
                anchorId = "album_sort",
                triggerToken = triggerToken,
                triggerBoundsInRoot = anchorBounds,
            ),
        )
    }

    @Test
    fun panelDismissZoneAllowsSmallLiftDriftOnCompactButtonAndSkipsFullWidthRows() {
        val compactButton = Rect(left = 980f, top = 180f, right = 1100f, bottom = 300f) // 120px wide
        val wideSongRow = Rect(left = 40f, top = 600f, right = 1040f, bottom = 768f) // 1000px wide
        val panelWidthPx = 732f

        // Compact button remains reserved; full-width row does not block tapping the menu's first row
        assertEquals(
            compactButton,
            LiquidMenuTapPolicy.resolveEffectivePanelDismissZone(compactButton, panelWidthPx),
        )
        assertNull(
            LiquidMenuTapPolicy.resolveEffectivePanelDismissZone(wideSongRow, panelWidthPx),
        )

        // Tap starting near edge of compact button and lifting 10px outside edge (within 24px touchSlop)
        // must still resolve to DISMISS_AT_ANCHOR rather than silently ignoring the tap.
        val action = LiquidMenuTapPolicy.evaluatePanelQuickTap(
            downInRoot = Offset(986f, 294f),
            upInRoot = Offset(978f, 304f),
            anchorBoundsInRoot = compactButton,
            isMenuReadyForScrub = true,
            hitTargetId = "grid_view",
            commitQuickTapViaSession = false,
            anchorSlopPx = touchSlopPx,
        )
        assertEquals(PanelQuickTapAction.DISMISS_AT_ANCHOR, action)
    }
}
