package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.dp

/**
 * Pure decision outcome for [LiquidMenuTriggerGesturePolicy].
 */
internal enum class TriggerGestureDecision {
    /** Pointer stayed stationary within touchSlop — keep pressed bloom while waiting. */
    KEEP_HOLDING,

    /** Quick tap UP (< 380ms within touchSlop, unconsumed) — open menu and keep it open. */
    QUICK_TAP_OPEN,

    /** Stationary hold reached long-press threshold — auto-open menu while keeping pointer session alive. */
    HOLD_AUTO_OPEN,

    /** Gesture cancelled, yielded to list scroll / sheet drag, or lifted outside touchSlop. */
    CANCEL,
}

/**
 * Decision when a pointer touches down on a [Modifier.liquidMenuTrigger].
 */
internal enum class TriggerDownAction {
    /** Proceed with normal press-bloom / quick-tap-open / press-drag-open. */
    ALLOW_OPEN,

    /** This trigger owns the currently open menu — tapping it dismisses instead of re-opening. */
    DISMISS_OPEN_MENU,

    /** This trigger was just dismissed within the reopen-suppression window — swallow tap. */
    SUPPRESS_REOPEN,
}

/**
 * Decision when a quick tap (without dragging) completes inside an open Liquid Menu panel.
 */
internal enum class PanelQuickTapAction {
    /** Let the enabled menu row / quick-action tile handle the tap. */
    TARGET_HANDLES_TAP,

    /** Commit the hit target via [LiquidMenuDragSession] (when caller opts into session commits). */
    COMMIT_TARGET_VIA_SESSION,

    /** Tap landed on the original trigger rect (either pre-ready launch or non-target padding/header) -> dismiss. */
    DISMISS_AT_ANCHOR,

    /** Ignore tap cleanly without dismissing or firing any action. */
    IGNORE,
}

/**
 * Pure, unit-testable tap-to-dismiss and no-reopen policy shared by [Modifier.liquidMenuTrigger]
 * and [Modifier.liquidMenuPanelDrag].
 */
internal object LiquidMenuTapPolicy {

    fun evaluateTriggerDown(
        isAnchorCurrentlyOpen: Boolean,
        isReopenSuppressed: Boolean,
    ): TriggerDownAction = when {
        isAnchorCurrentlyOpen -> TriggerDownAction.DISMISS_OPEN_MENU
        isReopenSuppressed -> TriggerDownAction.SUPPRESS_REOPEN
        else -> TriggerDownAction.ALLOW_OPEN
    }

    fun isPointInsideRect(point: Offset, rect: Rect?, slopPx: Float = 0f): Boolean {
        if (rect == null || rect.isEmpty) return false
        if (!point.x.isFinite() || !point.y.isFinite()) return false
        val safeSlop = if (slopPx.isFinite()) slopPx.coerceAtLeast(0f) else 0f
        return point.x >= rect.left - safeSlop &&
            point.x <= rect.right + safeSlop &&
            point.y >= rect.top - safeSlop &&
            point.y <= rect.bottom + safeSlop
    }

    fun rootDistance(a: Offset, b: Offset): Float =
        if (a.x.isFinite() && a.y.isFinite() && b.x.isFinite() && b.y.isFinite()) {
            (a - b).getDistance()
        } else {
            Float.POSITIVE_INFINITY
        }

    private const val MAX_RESERVED_ANCHOR_PANEL_WIDTH_FRACTION: Float = 0.85f

    /**
     * Filters a candidate trigger dismiss rect before reserving it inside an overlapping panel.
     * Compact buttons (`...`, sort, toolbar capsule slots) stay reserved for tap-to-dismiss even
     * when the menu opens flush over them; full-width list rows spanning almost the entire panel
     * width are not reserved inside the panel so they never block tapping the top row/quick-actions
     * (tapping the exposed portion outside the panel still dismisses via the full-screen scrim).
     */
    fun resolveEffectivePanelDismissZone(
        dismissZoneInRoot: Rect?,
        panelWidthPx: Float,
    ): Rect? {
        if (dismissZoneInRoot == null || dismissZoneInRoot.isEmpty) return null
        if (panelWidthPx.isFinite() &&
            panelWidthPx > 0f &&
            dismissZoneInRoot.width >= panelWidthPx * MAX_RESERVED_ANCHOR_PANEL_WIDTH_FRACTION
        ) {
            return null
        }
        return dismissZoneInRoot
    }

    fun evaluatePanelQuickTap(
        downInRoot: Offset,
        upInRoot: Offset,
        anchorBoundsInRoot: Rect?,
        isMenuReadyForScrub: Boolean,
        hitTargetId: String?,
        commitQuickTapViaSession: Boolean,
        anchorSlopPx: Float = 0f,
    ): PanelQuickTapAction {
        val safeAnchorSlop = if (anchorSlopPx.isFinite()) anchorSlopPx.coerceAtLeast(0f) else 0f
        val downInAnchor = isPointInsideRect(downInRoot, anchorBoundsInRoot)
        val upInAnchor = isPointInsideRect(upInRoot, anchorBoundsInRoot, slopPx = safeAnchorSlop) ||
            (safeAnchorSlop > 0f && rootDistance(downInRoot, upInRoot) <= safeAnchorSlop)
        val tappedAnchor = downInAnchor && upInAnchor

        // Reserve the small original trigger button rect strictly for tap-to-dismiss even when
        // the menu opens flush over its trigger (e.g. Now Playing `...` overlapping the right edge
        // of "分享歌词"), so re-tapping the same button position cleanly closes the menu without
        // accidentally firing an overlapping menu option.
        if (tappedAnchor) {
            return PanelQuickTapAction.DISMISS_AT_ANCHOR
        }

        if (!isMenuReadyForScrub) {
            return PanelQuickTapAction.IGNORE
        }

        if (hitTargetId != null) {
            return if (commitQuickTapViaSession) {
                PanelQuickTapAction.COMMIT_TARGET_VIA_SESSION
            } else {
                PanelQuickTapAction.TARGET_HANDLES_TAP
            }
        }

        return PanelQuickTapAction.IGNORE
    }

    /**
     * Determines whether a pointer gesture that started inside the reserved original trigger button
     * rect should transition into active menu drag-scrubbing.
     *
     * Requires the finger to exceed both [dragHysteresisPx] and Android's [touchSlopPx] AND leave
     * [anchorBoundsInRoot], preventing micro-jitter (`6dp..touchSlop` inside the `...` button)
     * from accidentally claiming a drag and committing an overlapping menu item on finger lift.
     */
    fun shouldClaimDragFromReservedAnchor(
        movedPx: Float,
        dragHysteresisPx: Float,
        touchSlopPx: Float,
        currentPosInRoot: Offset,
        anchorBoundsInRoot: Rect?,
    ): Boolean {
        if (!movedPx.isFinite()) return false
        val threshold = maxOf(
            if (dragHysteresisPx.isFinite()) dragHysteresisPx.coerceAtLeast(0f) else 0f,
            if (touchSlopPx.isFinite()) touchSlopPx.coerceAtLeast(0f) else 0f,
        )
        return movedPx >= threshold && !isPointInsideRect(currentPosInRoot, anchorBoundsInRoot)
    }
}

/**
 * Pure, unit-testable gesture decision policy for [Modifier.liquidMenuTrigger] and
 * [Modifier.liquidMenuLongPressTrigger]:
 * - Quick tap UP (`heldDurationMs < 380ms` within `touchSlop`, unconsumed) opens the menu.
 * - Any pre-hold movement exceeding `touchSlop` (or consumed by a parent scroll container,
 *   vertical sheet dismiss, or horizontal swipe) cancels press bloom immediately without
 *   consuming the pointer so scrolling/swiping over a trigger never accidentally opens a menu.
 * - Stationary hold reaching [HOLD_AUTO_OPEN_DELAY_MS] (`280ms` non-scrollable),
 *   [SCROLLABLE_BUTTON_HOLD_AUTO_OPEN_DELAY_MS] (`300ms` scrollable button trigger), or
 *   [SCROLLABLE_HOLD_AUTO_OPEN_DELAY_MS] (`320ms` scrollable row/card long-press trigger)
 *   within `touchSlop` auto-opens the menu with haptic feedback while keeping the pointer
 *   session alive in `Initial` pass so the user can lift in place to browse or slide directly
 *   onto an option and release to commit.
 */
internal object LiquidMenuTriggerGesturePolicy {
    const val QUICK_TAP_MAX_DURATION_MS: Long = 380L
    const val HOLD_AUTO_OPEN_DELAY_MS: Long = 280L
    const val SCROLLABLE_BUTTON_HOLD_AUTO_OPEN_DELAY_MS: Long = 300L
    const val SCROLLABLE_HOLD_AUTO_OPEN_DELAY_MS: Long = 320L
    const val HOLD_POST_OPEN_WIDE_DRAG_DP: Float = 14f

    fun resolveHoldAutoOpenDelayMs(isInScrollableContainer: Boolean): Long =
        if (isInScrollableContainer) SCROLLABLE_HOLD_AUTO_OPEN_DELAY_MS else HOLD_AUTO_OPEN_DELAY_MS

    fun resolveButtonHoldAutoOpenDelayMs(isInScrollableContainer: Boolean): Long =
        if (isInScrollableContainer) {
            SCROLLABLE_BUTTON_HOLD_AUTO_OPEN_DELAY_MS
        } else {
            HOLD_AUTO_OPEN_DELAY_MS
        }

    /**
     * Determines whether finger movement after [TriggerGestureDecision.HOLD_AUTO_OPEN] should
     * transition from stationary hold-open (lift in place keeps menu open) into active drag-select
     * (lift commits hovered item).
     *
     * Requires movement from the post-hold anchor point to exceed both [dragThresholdPx] and
     * [touchSlopPx], and if the finger is still inside [triggerButtonBoundsInRoot], requires
     * crossing [wideDragPx] so minor thumb roll while lifting in place never accidentally commits
     * an overlapping menu row.
     */
    fun shouldEnterDragSelectAfterHoldOpen(
        movedSinceHoldPx: Float,
        dragThresholdPx: Float,
        touchSlopPx: Float,
        currentPosInRoot: Offset,
        triggerButtonBoundsInRoot: Rect?,
        wideDragPx: Float,
    ): Boolean {
        if (!movedSinceHoldPx.isFinite()) return false
        val baseThreshold = maxOf(
            if (dragThresholdPx.isFinite()) dragThresholdPx.coerceAtLeast(0f) else 0f,
            if (touchSlopPx.isFinite()) touchSlopPx.coerceAtLeast(0f) else 0f,
        )
        if (movedSinceHoldPx < baseThreshold) return false
        val stillInsideTrigger = LiquidMenuTapPolicy.isPointInsideRect(
            point = currentPosInRoot,
            rect = triggerButtonBoundsInRoot,
        )
        if (!stillInsideTrigger) return true
        val safeWideThreshold = if (wideDragPx.isFinite()) maxOf(baseThreshold, wideDragPx) else baseThreshold
        return movedSinceHoldPx >= safeWideThreshold
    }

    fun evaluateHoldTimeout(
        movedDistancePx: Float,
        touchSlopPx: Float,
        isConsumed: Boolean,
    ): TriggerGestureDecision {
        if (isConsumed) return TriggerGestureDecision.CANCEL
        if (!movedDistancePx.isFinite() || !touchSlopPx.isFinite()) return TriggerGestureDecision.CANCEL
        return if (movedDistancePx <= touchSlopPx.coerceAtLeast(0f)) {
            TriggerGestureDecision.HOLD_AUTO_OPEN
        } else {
            TriggerGestureDecision.CANCEL
        }
    }

    fun evaluatePointerUp(
        heldDurationMs: Long,
        movedDistancePx: Float,
        touchSlopPx: Float,
        isConsumed: Boolean,
    ): TriggerGestureDecision {
        if (isConsumed) return TriggerGestureDecision.CANCEL
        if (!movedDistancePx.isFinite() || !touchSlopPx.isFinite()) return TriggerGestureDecision.CANCEL
        val withinSlop = movedDistancePx <= touchSlopPx.coerceAtLeast(0f)
        val withinQuickTapWindow = heldDurationMs in 0L until QUICK_TAP_MAX_DURATION_MS
        return if (withinSlop && withinQuickTapWindow) {
            TriggerGestureDecision.QUICK_TAP_OPEN
        } else {
            TriggerGestureDecision.CANCEL
        }
    }

    fun evaluatePointerMove(
        movedDistancePx: Float,
        touchSlopPx: Float,
        isConsumed: Boolean,
    ): TriggerGestureDecision {
        if (isConsumed) return TriggerGestureDecision.CANCEL
        if (!movedDistancePx.isFinite() || !touchSlopPx.isFinite()) return TriggerGestureDecision.CANCEL
        return if (movedDistancePx > touchSlopPx.coerceAtLeast(0f)) {
            TriggerGestureDecision.CANCEL
        } else {
            TriggerGestureDecision.KEEP_HOLDING
        }
    }
}

/**
 * Outcome of invoking quick-tap activation on a [Modifier.liquidMenuTrigger] (shared by touch
 * [TriggerGestureDecision.QUICK_TAP_OPEN] and TalkBack / accessibility `SemanticsActions.OnClick`).
 */
internal enum class TriggerQuickTapActivationOutcome {
    /** Trigger is currently disabled — no menu opened or dismissed. */
    DISABLED,

    /** Trigger opened the menu once and recorded its anchor / bloom handoff. */
    OPENED,

    /** Trigger owned the already-open menu and dismissed it instead of reopening. */
    DISMISSED_OPEN_MENU,

    /** Trigger was just dismissed within the reopen-suppression window — activation ignored. */
    SUPPRESSED_REOPEN,
}

/**
 * Single activation entry point shared by touch [TriggerGestureDecision.QUICK_TAP_OPEN] and
 * accessibility `SemanticsActions.OnClick` so both paths obey identical enablement, anchor
 * bounds, reopen suppression, tap-to-dismiss, and trigger-handoff rules without double-firing.
 */
internal fun performQuickTapActivation(
    enabled: Boolean,
    session: LiquidMenuDragSession?,
    triggerToken: Any,
    anchorId: String?,
    resolveAnchorBounds: () -> Rect,
    resolveButtonBounds: () -> Rect,
    onFreezeBloomForOpen: (isHiddenProvider: () -> Boolean) -> Unit,
    onOpen: (Rect) -> Unit,
): TriggerQuickTapActivationOutcome {
    if (!enabled) return TriggerQuickTapActivationOutcome.DISABLED

    val anchorBounds = resolveAnchorBounds()
    val triggerDownAction = LiquidMenuTapPolicy.evaluateTriggerDown(
        isAnchorCurrentlyOpen = session?.isAnchorCurrentlyOpen(
            anchorId = anchorId,
            triggerToken = triggerToken,
            triggerBoundsInRoot = anchorBounds,
        ) == true,
        isReopenSuppressed = session?.isReopenSuppressed(
            anchorId = anchorId,
            triggerToken = triggerToken,
            triggerBoundsInRoot = anchorBounds,
        ) == true,
    )

    return when (triggerDownAction) {
        TriggerDownAction.DISMISS_OPEN_MENU -> {
            session?.dismissActiveMenu(
                anchorId = anchorId,
                anchorBoundsInRoot = anchorBounds,
                invokeCallback = true,
            )
            TriggerQuickTapActivationOutcome.DISMISSED_OPEN_MENU
        }

        TriggerDownAction.SUPPRESS_REOPEN -> {
            TriggerQuickTapActivationOutcome.SUPPRESSED_REOPEN
        }

        TriggerDownAction.ALLOW_OPEN -> {
            val buttonBounds = resolveButtonBounds()
            session?.notifyTriggerOpening(
                triggerToken = triggerToken,
                anchorId = anchorId,
                anchorBoundsInRoot = anchorBounds,
                triggerButtonBoundsInRoot = buttonBounds,
            )
            onFreezeBloomForOpen {
                session?.isTriggerHidden(
                    anchorId = anchorId,
                    triggerToken = triggerToken,
                    triggerBoundsInRoot = resolveAnchorBounds(),
                ) == true
            }
            onOpen(anchorBounds)
            TriggerQuickTapActivationOutcome.OPENED
        }
    }
}

/**
 * Unified token-scoped lifecycle controller shared by both the reserved-anchor (`Initial` pass)
 * and regular-panel (`Final` -> `Initial` pass) gesture branches of [Modifier.liquidMenuPanelDrag].
 *
 * Guarantees a single owner token across hover preview, drag claim, updates, finish/commit, and
 * `finally`-block cancellation without conflating the two branches' pointer consumption rules.
 */
internal class LiquidMenuPanelDragLifecycle(
    private val session: LiquidMenuDragSession,
    val token: Any = Any(),
) {
    var hasClaimedDrag: Boolean = false
        private set

    var isFinished: Boolean = false
        private set

    fun previewHover(positionInRoot: Offset) {
        if (isFinished || hasClaimedDrag) return
        session.previewHover(token, positionInRoot)
    }

    fun claimDrag(
        originInRoot: Offset,
        initialPositionInRoot: Offset,
    ) {
        if (isFinished || hasClaimedDrag) return
        hasClaimedDrag = true
        session.beginDrag(
            token = token,
            originInRoot = originInRoot,
            initialPositionInRoot = initialPositionInRoot,
            movedBeyondThreshold = true,
            panelInitiated = true,
        )
    }

    fun updateDrag(
        positionInRoot: Offset,
        dragThresholdPx: Float,
    ) {
        if (isFinished || !hasClaimedDrag) return
        session.updateDrag(
            token = token,
            positionInRoot = positionInRoot,
            dragThresholdPx = dragThresholdPx,
        )
    }

    fun finishDrag(finalPositionInRoot: Offset): LiquidMenuDragOutcome {
        if (isFinished) return LiquidMenuDragOutcome.Ignored
        isFinished = true
        return session.finishDrag(token, finalPositionInRoot)
    }

    fun commitQuickTap(
        originInRoot: Offset,
        finalPositionInRoot: Offset,
    ): LiquidMenuDragOutcome {
        if (isFinished) return LiquidMenuDragOutcome.Ignored
        isFinished = true
        session.beginDrag(
            token = token,
            originInRoot = originInRoot,
            initialPositionInRoot = finalPositionInRoot,
            movedBeyondThreshold = true,
            panelInitiated = true,
        )
        return session.finishDrag(token, finalPositionInRoot)
    }

    fun completeWithoutDrag() {
        if (isFinished) return
        isFinished = true
        session.clearPreview(token)
    }

    fun cancelIfUnfinished() {
        if (isFinished) return
        isFinished = true
        session.cancelDrag(token)
    }
}

/**
 * Enables touch-and-drag scrubbing + container rubberband stretch directly on an already-open
 * Liquid Menu panel (e.g. opened via a single tap).
 *
 * Uses a `6.dp` drag hysteresis before claiming events so quick row taps work instantaneously
 * without double-firing, while dragging smoothly glides the highlight pill across rows and
 * stretches the panel when pulling past its bounds.
 */
fun Modifier.liquidMenuPanelDrag(
    session: LiquidMenuDragSession,
    panelOriginInRootProvider: () -> Offset,
    enabled: Boolean = true,
    commitQuickTapViaSession: Boolean = false,
    isVisible: Boolean = true,
    anchorBoundsInRootProvider: () -> Rect? = { null },
    onDismissAtAnchor: (() -> Unit)? = null,
): Modifier = this then LiquidMenuPanelDragElement(
    session = session,
    panelOriginInRootProvider = panelOriginInRootProvider,
    enabled = enabled,
    commitQuickTapViaSession = commitQuickTapViaSession,
    isVisible = isVisible,
    anchorBoundsInRootProvider = anchorBoundsInRootProvider,
    onDismissAtAnchor = onDismissAtAnchor,
)

private data class LiquidMenuPanelDragElement(
    val session: LiquidMenuDragSession,
    val panelOriginInRootProvider: () -> Offset,
    val enabled: Boolean,
    val commitQuickTapViaSession: Boolean,
    val isVisible: Boolean,
    val anchorBoundsInRootProvider: () -> Rect?,
    val onDismissAtAnchor: (() -> Unit)?,
) : ModifierNodeElement<LiquidMenuPanelDragNode>() {
    override fun create(): LiquidMenuPanelDragNode = LiquidMenuPanelDragNode(
        session = session,
        panelOriginInRootProvider = panelOriginInRootProvider,
        enabled = enabled,
        commitQuickTapViaSession = commitQuickTapViaSession,
        isVisible = isVisible,
        anchorBoundsInRootProvider = anchorBoundsInRootProvider,
        onDismissAtAnchor = onDismissAtAnchor,
    )

    override fun update(node: LiquidMenuPanelDragNode) {
        node.update(
            session = session,
            panelOriginInRootProvider = panelOriginInRootProvider,
            enabled = enabled,
            commitQuickTapViaSession = commitQuickTapViaSession,
            isVisible = isVisible,
            anchorBoundsInRootProvider = anchorBoundsInRootProvider,
            onDismissAtAnchor = onDismissAtAnchor,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidMenuPanelDrag"
        properties["enabled"] = enabled
        properties["isVisible"] = isVisible
    }
}

private class LiquidMenuPanelDragNode(
    private var session: LiquidMenuDragSession,
    private var panelOriginInRootProvider: () -> Offset,
    private var enabled: Boolean,
    private var commitQuickTapViaSession: Boolean,
    private var isVisible: Boolean,
    private var anchorBoundsInRootProvider: () -> Rect?,
    private var onDismissAtAnchor: (() -> Unit)?,
) : DelegatingNode() {

    fun update(
        session: LiquidMenuDragSession,
        panelOriginInRootProvider: () -> Offset,
        enabled: Boolean,
        commitQuickTapViaSession: Boolean,
        isVisible: Boolean,
        anchorBoundsInRootProvider: () -> Rect?,
        onDismissAtAnchor: (() -> Unit)?,
    ) {
        val sessionChanged = this.session !== session
        this.session = session
        this.panelOriginInRootProvider = panelOriginInRootProvider
        this.enabled = enabled
        this.commitQuickTapViaSession = commitQuickTapViaSession
        this.isVisible = isVisible
        this.anchorBoundsInRootProvider = anchorBoundsInRootProvider
        this.onDismissAtAnchor = onDismissAtAnchor
        if (sessionChanged) {
            pointerInputNode.resetPointerInputHandler()
        }
    }

    private val pointerInputNode = delegate(
        SuspendingPointerInputModifierNode {
            awaitEachGesture {
                val dragHysteresisPx = 6.dp.toPx()
                val activeSession = session
                val down = awaitFirstDown(
                    requireUnconsumed = false,
                    pass = PointerEventPass.Initial,
                )
                val pointerId = down.id
                val downLocal = down.position

                // While collapsing (!isVisible), absorb any pointer touches on the shrinking droplet so
                // rows never accidentally fire mid-close and repeat taps cannot reopen the anchor.
                if (!isVisible) {
                    down.consume()
                    activeSession.extendReopenSuppression()
                    try {
                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            change.consume()
                            if (!change.pressed) break
                        }
                    } finally {
                        activeSession.extendReopenSuppression()
                    }
                    return@awaitEachGesture
                }

                if (activeSession.isDragging) return@awaitEachGesture

                val downRoot = panelOriginInRootProvider() + downLocal
                val anchorBounds = anchorBoundsInRootProvider()
                val startedInAnchor = LiquidMenuTapPolicy.isPointInsideRect(downRoot, anchorBounds)

                // Reserve the small original trigger button rect strictly for tap-to-dismiss in Initial
                // pass so child row/tile `.clickable` modifiers underneath never fire on a repeat tap
                // of the original trigger position (e.g. Now Playing `...` over "分享歌词"), while
                // still allowing press+drag >= 6dp from that spot to scrub-select menu items seamlessly.
                if (startedInAnchor) {
                    down.consume()
                    val touchSlop = viewConfiguration.touchSlop
                    val lifecycle = LiquidMenuPanelDragLifecycle(activeSession)
                    try {
                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            change.consume()
                            val rootPos = panelOriginInRootProvider() + change.position
                            val moved = LiquidMenuTapPolicy.rootDistance(rootPos, downRoot)

                            if (!change.pressed) {
                                if (lifecycle.hasClaimedDrag) {
                                    lifecycle.finishDrag(rootPos)
                                } else {
                                    lifecycle.completeWithoutDrag()
                                    val action = LiquidMenuTapPolicy.evaluatePanelQuickTap(
                                        downInRoot = downRoot,
                                        upInRoot = rootPos,
                                        anchorBoundsInRoot = anchorBounds,
                                        isMenuReadyForScrub = activeSession.isMenuReadyForScrub,
                                        hitTargetId = null,
                                        commitQuickTapViaSession = false,
                                        anchorSlopPx = touchSlop,
                                    )
                                    if (action == PanelQuickTapAction.DISMISS_AT_ANCHOR) {
                                        onDismissAtAnchor?.invoke()
                                    }
                                }
                                break
                            }

                            if (!lifecycle.hasClaimedDrag) {
                                if (
                                    enabled &&
                                    LiquidMenuTapPolicy.shouldClaimDragFromReservedAnchor(
                                        movedPx = moved,
                                        dragHysteresisPx = dragHysteresisPx,
                                        touchSlopPx = touchSlop,
                                        currentPosInRoot = rootPos,
                                        anchorBoundsInRoot = anchorBounds,
                                    )
                                ) {
                                    lifecycle.claimDrag(
                                        originInRoot = downRoot,
                                        initialPositionInRoot = rootPos,
                                    )
                                }
                            } else {
                                lifecycle.updateDrag(
                                    positionInRoot = rootPos,
                                    dragThresholdPx = dragHysteresisPx,
                                )
                            }
                        }
                    } finally {
                        lifecycle.cancelIfUnfinished()
                    }
                    return@awaitEachGesture
                }

                if (!enabled) return@awaitEachGesture

                val lifecycle = LiquidMenuPanelDragLifecycle(activeSession)
                lifecycle.previewHover(downRoot)

                try {
                    while (true) {
                        val pass = if (lifecycle.hasClaimedDrag) PointerEventPass.Initial else PointerEventPass.Final
                        val event = awaitPointerEvent(pass = pass)
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break

                        val rootPos = panelOriginInRootProvider() + change.position

                        if (!change.pressed) {
                            if (lifecycle.hasClaimedDrag) {
                                change.consume()
                                lifecycle.finishDrag(rootPos)
                            } else if (!change.isConsumed) {
                                val hitId = activeSession.targetRegistry?.hitTestInRoot(rootPos)?.id
                                val quickTapAction = LiquidMenuTapPolicy.evaluatePanelQuickTap(
                                    downInRoot = downRoot,
                                    upInRoot = rootPos,
                                    anchorBoundsInRoot = anchorBoundsInRootProvider(),
                                    isMenuReadyForScrub = activeSession.isMenuReadyForScrub,
                                    hitTargetId = hitId,
                                    commitQuickTapViaSession = commitQuickTapViaSession,
                                )
                                when (quickTapAction) {
                                    PanelQuickTapAction.COMMIT_TARGET_VIA_SESSION -> {
                                        lifecycle.commitQuickTap(
                                            originInRoot = downRoot,
                                            finalPositionInRoot = rootPos,
                                        )
                                    }

                                    PanelQuickTapAction.DISMISS_AT_ANCHOR -> {
                                        change.consume()
                                        lifecycle.completeWithoutDrag()
                                        onDismissAtAnchor?.invoke()
                                    }

                                    PanelQuickTapAction.TARGET_HANDLES_TAP,
                                    PanelQuickTapAction.IGNORE,
                                    -> {
                                        lifecycle.completeWithoutDrag()
                                    }
                                }
                            } else {
                                lifecycle.completeWithoutDrag()
                            }
                            break
                        }

                        if (!lifecycle.hasClaimedDrag) {
                            val moved = LiquidMenuTapPolicy.rootDistance(rootPos, downRoot)
                            if (moved >= dragHysteresisPx) {
                                change.consume()
                                lifecycle.claimDrag(
                                    originInRoot = downRoot,
                                    initialPositionInRoot = rootPos,
                                )
                            } else {
                                lifecycle.previewHover(rootPos)
                            }
                        } else {
                            change.consume()
                            lifecycle.updateDrag(
                                positionInRoot = rootPos,
                                dragThresholdPx = dragHysteresisPx,
                            )
                        }
                    }
                } finally {
                    lifecycle.cancelIfUnfinished()
                }
            }
        },
    )
}

internal class TriggerCoordsHolder {
    var coordinates: LayoutCoordinates? = null
    var boundsInRoot: Rect = Rect.Zero

    fun currentBoundsInRoot(): Rect {
        val coords = coordinates
        return if (coords != null && coords.isAttached) {
            coords.boundsInRoot().also { boundsInRoot = it }
        } else {
            boundsInRoot
        }
    }

    fun localToRoot(local: Offset): Offset {
        val coords = coordinates
        return if (coords != null && coords.isAttached) {
            coords.localToRoot(local)
        } else {
            boundsInRoot.topLeft + local
        }
    }

    fun currentRootHeightPx(): Int {
        val coords = coordinates
        return if (coords != null && coords.isAttached) {
            coords.findRootCoordinates().size.height.coerceAtLeast(1)
        } else {
            1
        }
    }
}
