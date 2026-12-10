package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidMenuTriggerGestureAndCalibrationTest {

    private val density = 3f
    private val touchSlopPx = 8f * density // 24px
    private val directDragOpenPx = LiquidMenuTriggerGesturePolicy.DIRECT_DRAG_OPEN_DP * density // 30px
    private val scrollableDragOpenPx = LiquidMenuTriggerGesturePolicy.SCROLLABLE_DRAG_OPEN_DP * density // 24px

    @Test
    fun holdingStillNeverAutoOpensAndLongStationaryLiftCancelsWithoutOpening() {
        // Non-scrollable trigger: stationary move with 0..6dp jitter keeps holding indefinitely
        assertEquals(
            TriggerGestureDecision.KEEP_HOLDING,
            LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                isInScrollableContainer = false,
                pastScrollYieldWindow = true,
                movedDistancePx = 0f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
                directDragOpenPx = directDragOpenPx,
                scrollableDragOpenPx = scrollableDragOpenPx,
            ),
        )
        assertEquals(
            TriggerGestureDecision.KEEP_HOLDING,
            LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                isInScrollableContainer = false,
                pastScrollYieldWindow = true,
                movedDistancePx = 6f * density,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
                directDragOpenPx = directDragOpenPx,
                scrollableDragOpenPx = scrollableDragOpenPx,
            ),
        )

        // Scrollable trigger after 110ms yield window: still KEEP_HOLDING when stationary!
        assertEquals(
            TriggerGestureDecision.KEEP_HOLDING,
            LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                isInScrollableContainer = true,
                pastScrollYieldWindow = true,
                movedDistancePx = 3f * density,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
                directDragOpenPx = directDragOpenPx,
                scrollableDragOpenPx = scrollableDragOpenPx,
            ),
        )

        // Lifting after >= 380ms stationary hold WITHOUT dragging cancels (does NOT open!)
        assertEquals(
            TriggerGestureDecision.CANCEL,
            LiquidMenuTriggerGesturePolicy.evaluatePointerUp(
                heldDurationMs = 380L,
                movedDistancePx = 2f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            TriggerGestureDecision.CANCEL,
            LiquidMenuTriggerGesturePolicy.evaluatePointerUp(
                heldDurationMs = 900L,
                movedDistancePx = 0f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
    }

    @Test
    fun quickTapWithin380msAndTouchSlopOpensMenu() {
        assertEquals(
            TriggerGestureDecision.QUICK_TAP_OPEN,
            LiquidMenuTriggerGesturePolicy.evaluatePointerUp(
                heldDurationMs = 85L,
                movedDistancePx = 4f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        assertEquals(
            TriggerGestureDecision.QUICK_TAP_OPEN,
            LiquidMenuTriggerGesturePolicy.evaluatePointerUp(
                heldDurationMs = 379L,
                movedDistancePx = touchSlopPx,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
        // Consumed UP (e.g. cancelled gesture) or moved outside touchSlop never opens
        assertEquals(
            TriggerGestureDecision.CANCEL,
            LiquidMenuTriggerGesturePolicy.evaluatePointerUp(
                heldDurationMs = 85L,
                movedDistancePx = 4f,
                touchSlopPx = touchSlopPx,
                isConsumed = true,
            ),
        )
        assertEquals(
            TriggerGestureDecision.CANCEL,
            LiquidMenuTriggerGesturePolicy.evaluatePointerUp(
                heldDurationMs = 85L,
                movedDistancePx = touchSlopPx + 2f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
            ),
        )
    }

    @Test
    fun pressPlusDragOpensImmediatelyOnNonScrollableAndAfterYieldOnScrollable() {
        // Non-scrollable trigger opens as soon as drag >= 10dp
        assertEquals(
            TriggerGestureDecision.DRAG_OPEN,
            LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                isInScrollableContainer = false,
                pastScrollYieldWindow = true,
                movedDistancePx = directDragOpenPx,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
                directDragOpenPx = directDragOpenPx,
                scrollableDragOpenPx = scrollableDragOpenPx,
            ),
        )

        // Scrollable trigger BEFORE 110ms yields immediately to LazyColumn scroll on movement > slop or consumed
        assertEquals(
            TriggerGestureDecision.CANCEL,
            LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                isInScrollableContainer = true,
                pastScrollYieldWindow = false,
                movedDistancePx = touchSlopPx + 1f,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
                directDragOpenPx = directDragOpenPx,
                scrollableDragOpenPx = scrollableDragOpenPx,
            ),
        )
        assertEquals(
            TriggerGestureDecision.CANCEL,
            LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                isInScrollableContainer = true,
                pastScrollYieldWindow = false,
                movedDistancePx = 2f,
                touchSlopPx = touchSlopPx,
                isConsumed = true,
                directDragOpenPx = directDragOpenPx,
                scrollableDragOpenPx = scrollableDragOpenPx,
            ),
        )

        // Scrollable trigger AFTER 110ms stationary press opens as soon as user drags >= 8dp
        assertEquals(
            TriggerGestureDecision.DRAG_OPEN,
            LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                isInScrollableContainer = true,
                pastScrollYieldWindow = true,
                movedDistancePx = scrollableDragOpenPx,
                touchSlopPx = touchSlopPx,
                isConsumed = false,
                directDragOpenPx = directDragOpenPx,
                scrollableDragOpenPx = scrollableDragOpenPx,
            ),
        )
    }

    @Test
    fun dragSessionMountedAnchorHandoffHidesAndRestoresSourceTriggerCleanly() {
        val session = LiquidMenuDragSession()
        val triggerTokenA = Any()
        val triggerTokenB = Any()
        val capsuleBounds = Rect(870f, 180f, 1134f, 306f)

        assertNull(session.mountedAnchorId)
        assertFalse(session.isAnchorHidden("album_more_capsule"))
        assertEquals(1f, session.triggerVisibilityAlpha("album_more_capsule"), 1e-4f)

        // Trigger A opens overlay -> mountedAnchorId & token hide only trigger A
        session.notifyTriggerOpening(triggerTokenA, "album_more_capsule", capsuleBounds)
        session.updateMountedAnchor(
            anchorId = "album_more_capsule",
            anchorBoundsInRoot = capsuleBounds,
            hidden = true,
        )

        assertEquals("album_more_capsule", session.mountedAnchorId)
        assertTrue(session.isAnchorHidden("album_more_capsule"))
        assertFalse(session.isAnchorHidden("other_trigger"))
        assertEquals(0f, session.triggerVisibilityAlpha("album_more_capsule"), 1e-4f)
        assertTrue(session.isTriggerHidden("album_more_capsule", triggerTokenA, capsuleBounds))
        assertFalse(session.isTriggerHidden("other_trigger", triggerTokenB, Rect(0f, 0f, 40f, 40f)))

        // Also works automatically by token when caller omits explicit anchorId
        session.updateMountedAnchor(
            anchorId = null,
            anchorBoundsInRoot = capsuleBounds,
            hidden = true,
        )
        assertTrue(session.isTriggerHidden(null, triggerTokenA, capsuleBounds))
        assertFalse(session.isTriggerHidden(null, triggerTokenB, Rect(0f, 0f, 40f, 40f)))

        // Collapse clears handoff cleanly and restores live trigger visibility
        session.updateMountedAnchor(anchorId = null, anchorBoundsInRoot = null, hidden = false)
        assertNull(session.mountedAnchorId)
        assertFalse(session.isAnchorHidden("album_more_capsule"))
        assertFalse(session.isTriggerHidden("album_more_capsule", triggerTokenA, capsuleBounds))
        assertEquals(1f, session.triggerVisibilityAlpha("album_more_capsule"), 1e-4f)
    }

    @Test
    fun surfaceAndBloomCalibrationStayWithinRefinedTranslucentBounds() {
        val darkColors = LiquidMenuSurfaceColors.resolve(isDarkSurface = true, palette = null)
        assertEquals(0.44f, darkColors.topFill.alpha, 0.005f)
        assertEquals(0.48f, darkColors.bottomFill.alpha, 0.005f)
        assertTrue(
            "Dark live fill alphas must stay within 0.42..0.48",
            darkColors.topFill.alpha in 0.42f..0.48f && darkColors.bottomFill.alpha in 0.42f..0.48f,
        )
        assertEquals(0.86f, darkColors.fallbackTopFill.alpha, 0.005f)
        assertEquals(0.86f, darkColors.fallbackBottomFill.alpha, 0.005f)
        assertEquals(0.48f, darkColors.shadowColor.alpha, 0.01f)
        assertTrue("Rim hairline must stay <= 0.12f", darkColors.borderSpecTopLeft.alpha <= 0.125f)

        val lightColors = LiquidMenuSurfaceColors.resolve(isDarkSurface = false, palette = null)
        assertEquals(0.58f, lightColors.topFill.alpha, 0.005f)
        assertEquals(0.54f, lightColors.bottomFill.alpha, 0.005f)
        assertTrue(
            "Light live fill alphas must stay within 0.54..0.60",
            lightColors.topFill.alpha in 0.54f..0.60f && lightColors.bottomFill.alpha in 0.54f..0.60f,
        )
        assertEquals(0.86f, lightColors.fallbackTopFill.alpha, 0.005f)
        assertEquals(0.84f, lightColors.fallbackBottomFill.alpha, 0.005f)

        // Sliding pill high-contrast alphas for Light & Dark modes
        assertEquals(0.28f, LiquidMenuSlidingPillState.DARK_PILL_ALPHA, 0.005f)
        assertEquals(0.22f, LiquidMenuSlidingPillState.LIGHT_PILL_ALPHA, 0.005f)

        // Trigger bloom base alphas stay subtle and scale with LiquidPressHighlightTuning
        assertTrue(BLOOM_HALO_DARK_ALPHA <= 0.05f)
        assertTrue(BLOOM_LIFT_DARK_ALPHA <= 0.06f)
        assertTrue(BLOOM_CORE_DARK_ALPHA <= 0.20f)
        assertTrue(BLOOM_RIM_DARK_ALPHA <= 0.24f)

        val dimmed = LiquidPressHighlightTuning(masterBrightnessScale = 0.45f)
        assertEquals(0.09f, dimmed.scaledAlpha(BLOOM_CORE_DARK_ALPHA), 0.005f)
        assertEquals(0.108f, dimmed.scaledAlpha(BLOOM_RIM_DARK_ALPHA), 0.005f)
    }

    @Test
    fun tapOnOpenTriggerDismissesMenuAndSuppressesImmediateReopenWithoutBlockingOtherAnchors() {
        var nowMs = 1_000L
        val session = LiquidMenuDragSession(uptimeMsProvider = { nowMs })
        val triggerTokenA = Any()
        val triggerTokenB = Any()
        val goToBounds = Rect(72f, 1500f, 810f, 1640f)
        val moreBounds = Rect(1005f, 1500f, 1113f, 1608f)

        var dismissCount = 0
        session.onRequestDismiss = { dismissCount++ }

        // Open Go-To menu (hideTriggerSource = false: trigger remains visible, overlay is active)
        session.notifyTriggerOpening(triggerTokenA, "now_playing_controls_goto", goToBounds)
        session.updateOverlayVisibility(
            visible = true,
            anchorId = "now_playing_controls_goto",
            anchorBoundsInRoot = goToBounds,
        )
        session.updateMountedAnchor(
            anchorId = "now_playing_controls_goto",
            anchorBoundsInRoot = goToBounds,
            hidden = false,
        )

        assertFalse("GoTo trigger should stay visible when hideTriggerSource=false", session.isAnchorHidden("now_playing_controls_goto"))
        assertTrue(
            "Open anchor must be detected as currently open",
            session.isAnchorCurrentlyOpen("now_playing_controls_goto", triggerTokenA, goToBounds),
        )
        assertFalse(
            "Different anchor must not match open anchor",
            session.isAnchorCurrentlyOpen("now_playing_more", triggerTokenB, moreBounds),
        )

        // Tapping the open trigger again evaluates to DISMISS_OPEN_MENU (never ALLOW_OPEN!)
        assertEquals(
            TriggerDownAction.DISMISS_OPEN_MENU,
            LiquidMenuTapPolicy.evaluateTriggerDown(
                isAnchorCurrentlyOpen = session.isAnchorCurrentlyOpen("now_playing_controls_goto", triggerTokenA, goToBounds),
                isReopenSuppressed = session.isReopenSuppressed("now_playing_controls_goto", triggerTokenA, goToBounds),
            ),
        )

        // Execute dismiss -> invokes callback once, clears open state, enables reopen suppression
        session.dismissActiveMenu(
            anchorId = "now_playing_controls_goto",
            anchorBoundsInRoot = goToBounds,
            invokeCallback = true,
        )
        assertEquals(1, dismissCount)
        assertFalse(session.isOverlayVisible)
        assertTrue(
            "Same anchor must be reopen-suppressed immediately after dismiss",
            session.isReopenSuppressed("now_playing_controls_goto", triggerTokenA, goToBounds),
        )
        assertEquals(
            TriggerDownAction.SUPPRESS_REOPEN,
            LiquidMenuTapPolicy.evaluateTriggerDown(
                isAnchorCurrentlyOpen = false,
                isReopenSuppressed = session.isReopenSuppressed("now_playing_controls_goto", triggerTokenA, goToBounds),
            ),
        )
        assertFalse(
            "Different trigger must NOT be suppressed",
            session.isReopenSuppressed("now_playing_more", triggerTokenB, moreBounds),
        )

        // After REOPEN_SUPPRESSION_MS expires, tapping the original trigger can open cleanly again
        nowMs += LiquidMenuDragSession.REOPEN_SUPPRESSION_MS + 1L
        assertFalse(session.isReopenSuppressed("now_playing_controls_goto", triggerTokenA, goToBounds))
        assertEquals(
            TriggerDownAction.ALLOW_OPEN,
            LiquidMenuTapPolicy.evaluateTriggerDown(
                isAnchorCurrentlyOpen = false,
                isReopenSuppressed = session.isReopenSuppressed("now_playing_controls_goto", triggerTokenA, goToBounds),
            ),
        )
    }

    @Test
    fun overlappingAnchorPanelQuickTapPolicyReservesOriginalButtonZoneForDismissWhilePreservingNonOverlappingTargets() {
        // Small `...` button at bottom-right overlapping the right edge of the "分享歌词" row
        val triggerButtonRect = Rect(left = 990f, top = 1480f, right = 1098f, bottom = 1588f)
        val pointInsideTriggerOverRow = Offset(1044f, 1534f) // right on original `...` button
        val pointOnRowOutsideTrigger = Offset(720f, 1534f) // on "分享歌词" text/icon left of `...`
        val pointOutsideAnchorNonTarget = Offset(600f, 700f)

        // 1. Rapid second tap on overlapping trigger during early bloom (!isMenuReadyForScrub)
        //    -> DISMISS_AT_ANCHOR
        assertEquals(
            PanelQuickTapAction.DISMISS_AT_ANCHOR,
            LiquidMenuTapPolicy.evaluatePanelQuickTap(
                downInRoot = pointInsideTriggerOverRow,
                upInRoot = pointInsideTriggerOverRow,
                anchorBoundsInRoot = triggerButtonRect,
                isMenuReadyForScrub = false,
                hitTargetId = null,
                commitQuickTapViaSession = false,
            ),
        )

        // 2. Open menu (isMenuReadyForScrub = true), repeat tap on the original trigger button rect
        //    even when an option ("share_lyrics") overlaps that corner -> DISMISS_AT_ANCHOR (no mis-click!)
        assertEquals(
            PanelQuickTapAction.DISMISS_AT_ANCHOR,
            LiquidMenuTapPolicy.evaluatePanelQuickTap(
                downInRoot = pointInsideTriggerOverRow,
                upInRoot = pointInsideTriggerOverRow,
                anchorBoundsInRoot = triggerButtonRect,
                isMenuReadyForScrub = true,
                hitTargetId = "share_lyrics",
                commitQuickTapViaSession = false,
            ),
        )

        // 3. Open menu, tap on the SAME row ("share_lyrics") outside the small trigger button rect
        //    -> TARGET_HANDLES_TAP (row still works cleanly!)
        assertEquals(
            PanelQuickTapAction.TARGET_HANDLES_TAP,
            LiquidMenuTapPolicy.evaluatePanelQuickTap(
                downInRoot = pointOnRowOutsideTrigger,
                upInRoot = pointOnRowOutsideTrigger,
                anchorBoundsInRoot = triggerButtonRect,
                isMenuReadyForScrub = true,
                hitTargetId = "share_lyrics",
                commitQuickTapViaSession = false,
            ),
        )

        // 4. Open menu, tap on non-target panel margin outside trigger rect -> IGNORE
        assertEquals(
            PanelQuickTapAction.IGNORE,
            LiquidMenuTapPolicy.evaluatePanelQuickTap(
                downInRoot = pointOutsideAnchorNonTarget,
                upInRoot = pointOutsideAnchorNonTarget,
                anchorBoundsInRoot = triggerButtonRect,
                isMenuReadyForScrub = true,
                hitTargetId = null,
                commitQuickTapViaSession = false,
            ),
        )

        // 5. Session resolves narrow physical button bounds over wider enclosing capsule anchor
        val session = LiquidMenuDragSession()
        val wideCapsule = Rect(left = 870f, top = 180f, right = 1134f, bottom = 306f)
        val narrowMoreButton = Rect(left = 1002f, top = 180f, right = 1134f, bottom = 306f)
        session.notifyTriggerOpening(
            triggerToken = Any(),
            anchorId = "album_more",
            anchorBoundsInRoot = wideCapsule,
            triggerButtonBoundsInRoot = narrowMoreButton,
        )
        assertEquals(narrowMoreButton, session.resolveDismissZoneBoundsInRoot(wideCapsule, anchorId = "album_more"))

        // 5b. Direct switch to a different anchor/bounds must NOT inherit stale button rect from prior menu
        val otherAnchorRect = Rect(left = 40f, top = 600f, right = 136f, bottom = 696f)
        assertEquals(
            otherAnchorRect,
            session.resolveDismissZoneBoundsInRoot(otherAnchorRect, anchorId = "track_more"),
        )

        // 5c. Micro-jitter (6.5dp > 6dp hysteresis, < 8dp touchSlop) or staying inside trigger button
        // must NEVER claim a drag that would commit an overlapping menu item (e.g. "分享歌词")
        val dragHysteresisPx = 18f // 6dp @ 3x
        val androidTouchSlopPx = 24f // 8dp @ 3x
        assertFalse(
            "6.5dp micro-jitter inside trigger button must not claim drag",
            LiquidMenuTapPolicy.shouldClaimDragFromReservedAnchor(
                movedPx = 19.5f,
                dragHysteresisPx = dragHysteresisPx,
                touchSlopPx = androidTouchSlopPx,
                currentPosInRoot = Offset(1044f, 1553f),
                anchorBoundsInRoot = triggerButtonRect,
            ),
        )
        assertFalse(
            "Movement exceeding touchSlop while still inside trigger button must not claim drag",
            LiquidMenuTapPolicy.shouldClaimDragFromReservedAnchor(
                movedPx = 28f,
                dragHysteresisPx = dragHysteresisPx,
                touchSlopPx = androidTouchSlopPx,
                currentPosInRoot = Offset(1044f, 1562f),
                anchorBoundsInRoot = triggerButtonRect,
            ),
        )
        assertTrue(
            "Deliberate drag out of trigger button beyond touchSlop must engage scrub-drag",
            LiquidMenuTapPolicy.shouldClaimDragFromReservedAnchor(
                movedPx = 64f,
                dragHysteresisPx = dragHysteresisPx,
                touchSlopPx = androidTouchSlopPx,
                currentPosInRoot = Offset(1044f, 1450f),
                anchorBoundsInRoot = triggerButtonRect,
            ),
        )

        // 6. Stationary finger in root space stays under touchSlop even when panel origin shifts 220px during bloom
        val originAtDown = Offset(900f, 520f)
        val originAtUp = Offset(700f, 300f)
        val fingerRootDown = Offset(1044f, 1534f)
        val fingerRootUp = Offset(1046f, 1535f)
        val localDown = fingerRootDown - originAtDown
        val localUp = fingerRootUp - originAtUp
        val movedRoot = LiquidMenuTapPolicy.rootDistance(originAtUp + localUp, originAtDown + localDown)
        assertTrue("Root-space drift for stationary finger must stay within touchSlop ($touchSlopPx), got $movedRoot", movedRoot <= touchSlopPx)
        assertTrue("Local-space drift would have falsely exceeded touchSlop", (localUp - localDown).getDistance() > touchSlopPx)
    }

    @Test
    fun liquidMenuShadowMathTransitionsSmoothlyWithoutPostSettlePop() {
        // At droplet launch (openProgress = 0), offset shadow starts cleanly at 0 and backdrop shadow is gentle
        assertEquals(0f, LiquidMenuShadowMath.computeOffsetShadowWeight(0f, 1f), 1e-5f)
        assertEquals(
            LiquidMenuShadowMath.BACKDROP_SHADOW_LAUNCH_FLOOR,
            LiquidMenuShadowMath.computeBackdropShadowAlpha(0f, 1f),
            1e-5f,
        )

        // Smooth monotonic C2 ramp across openProgress [0..1] with zero sudden jump near settle (0.94 -> 1.0)
        var prevOffset = 0f
        var prevBackdrop = 0f
        var maxOffsetStep = 0f
        val steps = 200
        for (i in 0..steps) {
            val p = i / steps.toFloat()
            val offsetW = LiquidMenuShadowMath.computeOffsetShadowWeight(p, 1f)
            val backdropA = LiquidMenuShadowMath.computeBackdropShadowAlpha(p, 1f)
            assertTrue("Offset shadow must rise monotonically at p=$p", offsetW >= prevOffset - 1e-5f)
            assertTrue("Backdrop shadow must rise monotonically at p=$p", backdropA >= prevBackdrop - 1e-5f)
            if (i > 0) {
                maxOffsetStep = maxOf(maxOffsetStep, offsetW - prevOffset)
            }
            prevOffset = offsetW
            prevBackdrop = backdropA
        }
        assertTrue("Offset shadow per-step jump must remain smooth (actual=$maxOffsetStep)", maxOffsetStep <= 0.02f)
        assertEquals(1f, LiquidMenuShadowMath.computeOffsetShadowWeight(0.96f, 1f), 1e-5f)
        assertEquals(1f, LiquidMenuShadowMath.computeOffsetShadowWeight(1f, 1f), 1e-5f)
        assertEquals(1f, LiquidMenuShadowMath.computeBackdropShadowAlpha(1f, 1f), 1e-5f)

        // When panel optics fade to 0 on final close absorption, both shadows reach 0 cleanly
        assertEquals(0f, LiquidMenuShadowMath.computeOffsetShadowWeight(0.5f, 0f), 1e-5f)
        assertEquals(0f, LiquidMenuShadowMath.computeBackdropShadowAlpha(0.5f, 0f), 1e-5f)
    }

    @Test
    fun pressVisualsMathPreservesButtonLiftAndSupportsSubtleTextPressFeedback() {
        // 1. Default button lift trigger: scales up (including gentle overshoot) while keeping full alpha
        val buttonRest = LiquidMenuTriggerPressVisualsMath.resolve(
            pressProgress = 0f,
            bloomLiftScale = 1.15f,
            pressedAlpha = 1f,
            hiddenByOverlay = false,
        )
        assertEquals(1f, buttonRest.scale, 1e-5f)
        assertEquals(1f, buttonRest.alpha, 1e-5f)

        val buttonPressed = LiquidMenuTriggerPressVisualsMath.resolve(
            pressProgress = 1f,
            bloomLiftScale = 1.15f,
            pressedAlpha = 1f,
            hiddenByOverlay = false,
        )
        assertEquals(1.15f, buttonPressed.scale, 1e-5f)
        assertEquals(1f, buttonPressed.alpha, 1e-5f)

        val buttonOvershoot = LiquidMenuTriggerPressVisualsMath.resolve(
            pressProgress = 1.10f,
            bloomLiftScale = 1.15f,
            pressedAlpha = 1f,
            hiddenByOverlay = false,
        )
        assertEquals(1.165f, buttonOvershoot.scale, 1e-5f)
        assertEquals(1f, buttonOvershoot.alpha, 1e-5f)

        // 2. Borderless text-only trigger: soft opacity dim + subtle inward press scale, clamped on overshoot
        val textHalf = LiquidMenuTriggerPressVisualsMath.resolve(
            pressProgress = 0.5f,
            bloomLiftScale = 0.98f,
            pressedAlpha = 0.55f,
            hiddenByOverlay = false,
        )
        assertEquals(0.99f, textHalf.scale, 1e-5f)
        assertEquals(0.775f, textHalf.alpha, 1e-5f)

        val textFull = LiquidMenuTriggerPressVisualsMath.resolve(
            pressProgress = 1f,
            bloomLiftScale = 0.98f,
            pressedAlpha = 0.55f,
            hiddenByOverlay = false,
        )
        assertEquals(0.98f, textFull.scale, 1e-5f)
        assertEquals(0.55f, textFull.alpha, 1e-5f)

        val textOvershoot = LiquidMenuTriggerPressVisualsMath.resolve(
            pressProgress = 1.12f,
            bloomLiftScale = 0.98f,
            pressedAlpha = 0.55f,
            hiddenByOverlay = false,
        )
        assertEquals(0.98f, textOvershoot.scale, 1e-5f)
        assertEquals(0.55f, textOvershoot.alpha, 1e-5f)

        // 3. Overlay handoff hiding always produces alpha = 0f and scale = 1f
        val hidden = LiquidMenuTriggerPressVisualsMath.resolve(
            pressProgress = 1f,
            bloomLiftScale = 1.15f,
            pressedAlpha = 0.55f,
            hiddenByOverlay = true,
        )
        assertEquals(1f, hidden.scale, 1e-5f)
        assertEquals(0f, hidden.alpha, 1e-5f)

        // 4. Non-finite and out-of-range inputs clamp safely
        val nanVisuals = LiquidMenuTriggerPressVisualsMath.resolve(
            pressProgress = Float.NaN,
            bloomLiftScale = Float.POSITIVE_INFINITY,
            pressedAlpha = Float.NaN,
            hiddenByOverlay = false,
        )
        assertEquals(1f, nanVisuals.scale, 1e-5f)
        assertEquals(1f, nanVisuals.alpha, 1e-5f)

        val extremeClamped = LiquidMenuTriggerPressVisualsMath.resolve(
            pressProgress = 1f,
            bloomLiftScale = 0.1f,
            pressedAlpha = 0.01f,
            hiddenByOverlay = false,
        )
        assertEquals(LiquidMenuTriggerPressVisualsMath.MIN_PRESSED_SCALE, extremeClamped.scale, 1e-5f)
        assertEquals(LiquidMenuTriggerPressVisualsMath.MIN_PRESSED_ALPHA, extremeClamped.alpha, 1e-5f)
    }

    @Test
    fun performQuickTapActivationOpensOnceRecordsAnchorAndSharesHandoffPolicy() {
        val session = LiquidMenuDragSession()
        val triggerToken = Any()
        val anchorBounds = Rect(left = 870f, top = 180f, right = 1134f, bottom = 306f)
        val buttonBounds = Rect(left = 1002f, top = 180f, right = 1134f, bottom = 306f)
        val openedBounds = mutableListOf<Rect>()
        var freezeCalls = 0
        var capturedIsHidden: (() -> Boolean)? = null

        val outcome = performQuickTapActivation(
            enabled = true,
            session = session,
            triggerToken = triggerToken,
            anchorId = "track_menu_sg-1",
            resolveAnchorBounds = { anchorBounds },
            resolveButtonBounds = { buttonBounds },
            onFreezeBloomForOpen = { isHiddenProvider ->
                freezeCalls += 1
                capturedIsHidden = isHiddenProvider
            },
            onOpen = { bounds -> openedBounds += bounds },
        )

        assertEquals(TriggerQuickTapActivationOutcome.OPENED, outcome)
        assertEquals(listOf(anchorBounds), openedBounds)
        assertEquals(1, freezeCalls)
        assertEquals(
            buttonBounds,
            session.resolveDismissZoneBoundsInRoot(anchorBounds, anchorId = "track_menu_sg-1"),
        )
        assertFalse(capturedIsHidden!!.invoke())

        session.updateMountedAnchor(
            anchorId = "track_menu_sg-1",
            anchorBoundsInRoot = anchorBounds,
            hidden = true,
        )
        assertTrue(capturedIsHidden!!.invoke())

        session.updateMountedAnchor(
            anchorId = null,
            anchorBoundsInRoot = null,
            hidden = false,
        )
        assertFalse(capturedIsHidden!!.invoke())
    }

    @Test
    fun performQuickTapActivationRespectsDisabledDismissOpenAndReopenSuppression() {
        var nowMs = 5_000L
        val session = LiquidMenuDragSession(uptimeMsProvider = { nowMs })
        val triggerToken = Any()
        val anchorBounds = Rect(left = 960f, top = 620f, right = 1104f, bottom = 764f)
        var openCount = 0
        var freezeCount = 0
        var dismissCount = 0
        session.onRequestDismiss = { dismissCount += 1 }

        // 1. Disabled trigger performs zero side effects
        val disabledOutcome = performQuickTapActivation(
            enabled = false,
            session = session,
            triggerToken = triggerToken,
            anchorId = "playlist_track_menu_0_sg-1",
            resolveAnchorBounds = { anchorBounds },
            resolveButtonBounds = { anchorBounds },
            onFreezeBloomForOpen = { freezeCount += 1 },
            onOpen = { openCount += 1 },
        )
        assertEquals(TriggerQuickTapActivationOutcome.DISABLED, disabledOutcome)
        assertEquals(0, openCount)
        assertEquals(0, freezeCount)
        assertEquals(0, dismissCount)

        // 2. Enabled trigger opens once and marks overlay visible
        val openOutcome = performQuickTapActivation(
            enabled = true,
            session = session,
            triggerToken = triggerToken,
            anchorId = "playlist_track_menu_0_sg-1",
            resolveAnchorBounds = { anchorBounds },
            resolveButtonBounds = { anchorBounds },
            onFreezeBloomForOpen = { freezeCount += 1 },
            onOpen = {
                openCount += 1
                session.updateOverlayVisibility(
                    visible = true,
                    anchorId = "playlist_track_menu_0_sg-1",
                    anchorBoundsInRoot = anchorBounds,
                )
            },
        )
        assertEquals(TriggerQuickTapActivationOutcome.OPENED, openOutcome)
        assertEquals(1, openCount)
        assertEquals(1, freezeCount)

        // 3. Re-activating the already-open anchor dismisses instead of opening a second time
        val dismissOutcome = performQuickTapActivation(
            enabled = true,
            session = session,
            triggerToken = triggerToken,
            anchorId = "playlist_track_menu_0_sg-1",
            resolveAnchorBounds = { anchorBounds },
            resolveButtonBounds = { anchorBounds },
            onFreezeBloomForOpen = { freezeCount += 1 },
            onOpen = { openCount += 1 },
        )
        assertEquals(TriggerQuickTapActivationOutcome.DISMISSED_OPEN_MENU, dismissOutcome)
        assertEquals(1, openCount)
        assertEquals(1, freezeCount)
        assertEquals(1, dismissCount)

        // 4. Immediate activation inside reopen-suppression window is suppressed
        val suppressedOutcome = performQuickTapActivation(
            enabled = true,
            session = session,
            triggerToken = triggerToken,
            anchorId = "playlist_track_menu_0_sg-1",
            resolveAnchorBounds = { anchorBounds },
            resolveButtonBounds = { anchorBounds },
            onFreezeBloomForOpen = { freezeCount += 1 },
            onOpen = { openCount += 1 },
        )
        assertEquals(TriggerQuickTapActivationOutcome.SUPPRESSED_REOPEN, suppressedOutcome)
        assertEquals(1, openCount)
        assertEquals(1, dismissCount)

        // 5. After suppression expires, activation cleanly opens once again
        nowMs += LiquidMenuDragSession.REOPEN_SUPPRESSION_MS + 1L
        val reopenOutcome = performQuickTapActivation(
            enabled = true,
            session = session,
            triggerToken = triggerToken,
            anchorId = "playlist_track_menu_0_sg-1",
            resolveAnchorBounds = { anchorBounds },
            resolveButtonBounds = { anchorBounds },
            onFreezeBloomForOpen = { freezeCount += 1 },
            onOpen = { openCount += 1 },
        )
        assertEquals(TriggerQuickTapActivationOutcome.OPENED, reopenOutcome)
        assertEquals(2, openCount)
        assertEquals(2, freezeCount)
    }

    @Test
    fun menuRimSpecAndShapeCacheStayContinuousWithoutSettleSnap() {
        val tuning = LiquidPressHighlightTuning.Default
        val darkColors = LiquidMenuSurfaceColors.resolve(isDarkSurface = true, palette = null)
        val lightColors = LiquidMenuSurfaceColors.resolve(isDarkSurface = false, palette = null)

        // Dark / OLED rim: subtle white specular bevel, zero outer black contact hairline, constant width
        val darkRest = LiquidMenuRimSpec.resolve(
            colors = darkColors,
            isDarkSurface = true,
            opticsWeight = 1f,
            stretchEdgeGlowIntensity = 0f,
            pressTuning = tuning,
        )
        assertEquals(LiquidMenuRimSpec.SPECULAR_STROKE_WIDTH_DP, darkRest.specularStrokeWidthDp, 1e-5f)
        assertEquals(0f, darkRest.outerContactAlpha, 1e-5f)
        assertTrue("Dark TL specular should stay refined (0.14..0.26)", darkRest.specularTopLeftAlpha in 0.14f..0.26f)
        assertTrue("Dark mid specular should stay subtle (0.03..0.10)", darkRest.specularMidAlpha in 0.03f..0.10f)
        assertTrue("Dark BR specular should stay softer than TL", darkRest.specularBottomRightAlpha in 0.10f..darkRest.specularTopLeftAlpha)
        assertEquals(0f, darkRest.stretchGlintAlpha, 1e-5f)

        // Light rim: crisp outer contact hairline + pure white specular bevel across all stops
        val lightRest = LiquidMenuRimSpec.resolve(
            colors = lightColors,
            isDarkSurface = false,
            opticsWeight = 1f,
            stretchEdgeGlowIntensity = 0f,
            pressTuning = tuning,
        )
        assertEquals(LiquidMenuRimSpec.SPECULAR_STROKE_WIDTH_DP, lightRest.specularStrokeWidthDp, 1e-5f)
        assertEquals(LiquidMenuRimSpec.LIGHT_OUTER_CONTACT_ALPHA, lightRest.outerContactAlpha, 1e-5f)
        assertTrue("Light TL specular should stay crisp (0.28..0.46)", lightRest.specularTopLeftAlpha in 0.28f..0.46f)
        assertTrue("Light mid specular should stay soft (0.06..0.14)", lightRest.specularMidAlpha in 0.06f..0.14f)
        assertTrue("Light BR specular should stay softer than TL", lightRest.specularBottomRightAlpha in 0.16f..lightRest.specularTopLeftAlpha)

        // Monotonic fade with opticsWeight (collapse) and NaN/Infinity safety
        val halfDark = LiquidMenuRimSpec.resolve(
            colors = darkColors,
            isDarkSurface = true,
            opticsWeight = 0.5f,
            stretchEdgeGlowIntensity = 0f,
            pressTuning = tuning,
        )
        assertEquals(darkRest.specularTopLeftAlpha * 0.5f, halfDark.specularTopLeftAlpha, 1e-4f)
        assertEquals(darkRest.innerVignetteAlpha * 0.5f, halfDark.innerVignetteAlpha, 1e-4f)

        val invalid = LiquidMenuRimSpec.resolve(
            colors = darkColors,
            isDarkSurface = true,
            opticsWeight = Float.NaN,
            stretchEdgeGlowIntensity = Float.POSITIVE_INFINITY,
            pressTuning = tuning,
        )
        assertEquals(0f, invalid.specularTopLeftAlpha, 1e-5f)
        assertEquals(0f, invalid.innerVignetteAlpha, 1e-5f)
        assertEquals(0f, invalid.stretchGlintAlpha, 1e-5f)

        // Shape holder stays RoundedCornerShape continuously and reuses instances at settled radius
        val holder = CachedMenuShapeHolder()
        val shapeDuringMorph = holder.get(32f)
        val shapeAtRest = holder.get(32f)
        assertTrue(
            "CachedMenuShapeHolder must reuse identical RoundedCornerShape instance at resting radius",
            shapeDuringMorph === shapeAtRest,
        )
        val clamped = holder.get(Float.NaN)
        assertTrue(clamped === holder.get(LiquidMenuAnchor.DEFAULT_CORNER_RADIUS_DP))
    }

    @Test
    fun hidingLongPressedAlbumCardNeverHidesAdjacentOrViewportClippedNeighborCards() {
        var nowMs = 10_000L
        val session = LiquidMenuDragSession(uptimeMsProvider = { nowMs })

        // Exact Samsung S24+ WQHD+ geometry (1440px viewport width):
        // - Wonder (left clipped): [0, 1000]..[540, 1794]
        // - Oasis (long-pressed center card): [593, 1000]..[1178, 1794] (width=585, height=794)
        // - Ding Shiguang (right viewport-clipped neighbor): [1231, 1000]..[1440, 1794] (center.x=1335.5, dx=450 < 794*0.6=476.4!)
        // - Left severely clipped neighbor: [0, 1000]..[180, 1794]
        // - Neighbor below in next section: [593, 1884]..[1178, 2678]
        val wonderBounds = Rect(0f, 1000f, 540f, 1794f)
        val oasisBounds = Rect(593f, 1000f, 1178f, 1794f)
        val dingShiguangClippedBounds = Rect(1231f, 1000f, 1440f, 1794f)
        val farLeftClippedBounds = Rect(0f, 1000f, 180f, 1794f)
        val belowRowBounds = Rect(593f, 1884f, 1178f, 2678f)

        val tokenWonder = Any()
        val tokenOasis = Any()
        val tokenDing = Any()
        val tokenLeftClipped = Any()
        val tokenBelow = Any()

        // 1. Live trigger token path (anchorId = null, matching ListenNow / Library / ArtistDetail cards)
        session.notifyTriggerOpening(
            triggerToken = tokenOasis,
            anchorId = null,
            anchorBoundsInRoot = oasisBounds,
            triggerButtonBoundsInRoot = oasisBounds,
        )
        session.updateOverlayVisibility(
            visible = true,
            anchorId = null,
            anchorBoundsInRoot = oasisBounds,
        )
        session.updateMountedAnchor(
            anchorId = null,
            anchorBoundsInRoot = oasisBounds,
            hidden = true,
            sourceAlpha = 0f,
        )

        assertTrue("Active Oasis card must be hidden", session.isTriggerHidden(null, tokenOasis, oasisBounds))
        assertFalse(
            "Right viewport-clipped Ding Shiguang card must NEVER be hidden",
            session.isTriggerHidden(null, tokenDing, dingShiguangClippedBounds),
        )
        assertFalse(
            "Left clipped Wonder card must NEVER be hidden",
            session.isTriggerHidden(null, tokenWonder, wonderBounds),
        )
        assertFalse(
            "Severely clipped left card must NEVER be hidden",
            session.isTriggerHidden(null, tokenLeftClipped, farLeftClippedBounds),
        )
        assertFalse(
            "Card below in another section must NEVER be hidden",
            session.isTriggerHidden(null, tokenBelow, belowRowBounds),
        )

        // Open-anchor check also strictly isolates Oasis from all neighbors
        assertTrue(session.isAnchorCurrentlyOpen(null, tokenOasis, oasisBounds))
        assertFalse(session.isAnchorCurrentlyOpen(null, tokenDing, dingShiguangClippedBounds))
        assertFalse(session.isAnchorCurrentlyOpen(null, tokenWonder, wonderBounds))
        assertFalse(session.isAnchorCurrentlyOpen(null, tokenBelow, belowRowBounds))

        // 2. Programmatic bounds-only fallback (no triggerToken, anchorId = null): disjoint clipped neighbors still never hide!
        val programmaticSession = LiquidMenuDragSession(uptimeMsProvider = { nowMs })
        programmaticSession.updateOverlayVisibility(
            visible = true,
            anchorId = null,
            anchorBoundsInRoot = oasisBounds,
        )
        programmaticSession.updateMountedAnchor(
            anchorId = null,
            anchorBoundsInRoot = oasisBounds,
            hidden = true,
            sourceAlpha = 0f,
        )
        assertTrue(programmaticSession.isTriggerHidden(null, null, oasisBounds))
        assertFalse(
            "Bounds-only fallback must never hide disjoint right clipped neighbor",
            programmaticSession.isTriggerHidden(null, null, dingShiguangClippedBounds),
        )
        assertFalse(
            "Bounds-only fallback must never hide disjoint left neighbor",
            programmaticSession.isTriggerHidden(null, null, wonderBounds),
        )
        assertFalse(
            "Bounds-only fallback must never hide disjoint card below",
            programmaticSession.isTriggerHidden(null, null, belowRowBounds),
        )

        // 3. Reopen suppression after dismissing Oasis must NOT swallow immediate taps on Ding Shiguang or adjacent track rows
        session.dismissActiveMenu(anchorId = null, anchorBoundsInRoot = oasisBounds, invokeCallback = false)
        nowMs += 50L
        assertTrue(
            "Oasis itself stays reopen-suppressed within 280ms",
            session.isReopenSuppressed(null, tokenOasis, oasisBounds),
        )
        assertFalse(
            "Right viewport-clipped neighbor must NOT be reopen-suppressed after dismissing Oasis",
            session.isReopenSuppressed(null, tokenDing, dingShiguangClippedBounds),
        )

        // Stacked full-width song rows (1360x180): dismissing row 1 must not suppress row 2 immediately below
        val rowSession = LiquidMenuDragSession(uptimeMsProvider = { nowMs })
        val row1 = Rect(40f, 600f, 1400f, 780f)
        val row2 = Rect(40f, 780f, 1400f, 960f)
        val tokenRow1 = Any()
        val tokenRow2 = Any()
        rowSession.notifyTriggerOpening(tokenRow1, null, row1)
        rowSession.updateOverlayVisibility(true, null, row1)
        rowSession.dismissActiveMenu(null, row1, invokeCallback = false)
        nowMs += 40L
        assertTrue(rowSession.isReopenSuppressed(null, tokenRow1, row1))
        assertFalse(
            "Adjacent full-width song row below must NOT be suppressed",
            rowSession.isReopenSuppressed(null, tokenRow2, row2),
        )

        // 4. Synchronously replacing overlay with a programmatic disjoint anchor clears stale triggerToken
        val swapSession = LiquidMenuDragSession(uptimeMsProvider = { nowMs })
        swapSession.notifyTriggerOpening(tokenOasis, null, oasisBounds)
        swapSession.updateOverlayVisibility(true, null, oasisBounds)
        swapSession.updateOverlayVisibility(true, null, belowRowBounds)
        swapSession.updateMountedAnchor(null, belowRowBounds, hidden = true, sourceAlpha = 0f)
        assertFalse(
            "Stale triggerToken from prior anchor must not hide old Oasis card after disjoint replacement",
            swapSession.isTriggerHidden(null, tokenOasis, oasisBounds),
        )
        assertTrue(
            "New programmatic anchor still hides via strict overlap match",
            swapSession.isTriggerHidden(null, tokenBelow, belowRowBounds),
        )
    }
}
