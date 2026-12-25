package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp

/**
 * Attaches dual-action tap + press-hold-open / press-hold-drag-select interaction to list rows
 * and media cards (where a quick tap executes [onTap] while holding still opens the Liquid Menu
 * with seamless drag-to-select handoff into [LocalLiquidMenuDragSession]).
 *
 * Behavior:
 * - **Quick tap UP** (`<= touchSlop` before hold threshold): invokes [onTap] if non-null.
 * - **Early drag** (`> touchSlop` before hold threshold): yields cleanly to parent scroll containers.
 * - **Stationary hold**: reaching [LiquidMenuTriggerGesturePolicy.resolveHoldAutoOpenDelayMs] triggers
 *   haptic feedback and opens the menu while keeping the pointer stream alive in `Initial` pass:
 *   lifting in place keeps the menu open; dragging onto a menu option highlights and commits on lift.
 * - **Open-menu / reopen-suppression guard**: touching the trigger while its menu is open consumes
 *   the full `down..up` stream and dismisses cleanly without firing [onTap] or reopening.
 */
fun Modifier.liquidMenuLongPressTrigger(
    onTap: (() -> Unit)? = null,
    enabled: Boolean = true,
    isInScrollableContainer: Boolean = true,
    session: LiquidMenuDragSession? = null,
    anchorId: String? = null,
    onTapLabel: String? = null,
    onOpenMenuLabel: String? = null,
    onOpenMenu: (anchorBoundsInRoot: Rect) -> Unit,
): Modifier = liquidMenuLongPressTriggerWithRootHeight(
    onTap = onTap,
    enabled = enabled,
    isInScrollableContainer = isInScrollableContainer,
    session = session,
    anchorId = anchorId,
    onTapLabel = onTapLabel,
    onOpenMenuLabel = onOpenMenuLabel,
    onOpenMenu = { bounds, _ -> onOpenMenu(bounds) },
)

/**
 * Variant of [liquidMenuLongPressTrigger] that also supplies the root layout height (`px`) lazily
 * at open time using a zero-`composed {}` [ModifierNodeElement] (`LayoutAwareModifierNode` +
 * `SemanticsModifierNode` + delegated `SuspendingPointerInputModifierNode`) so scrolling cards
 * and list rows incur zero `composed {}` materialization and zero per-item `MutableState` slots.
 */
fun Modifier.liquidMenuLongPressTriggerWithRootHeight(
    onTap: (() -> Unit)? = null,
    enabled: Boolean = true,
    isInScrollableContainer: Boolean = true,
    session: LiquidMenuDragSession? = null,
    anchorId: String? = null,
    onTapLabel: String? = null,
    onOpenMenuLabel: String? = null,
    mergeDescendants: Boolean = false,
    anticipationState: LiquidMenuPressAnticipationState? = null,
    onOpenMenu: (anchorBoundsInRoot: Rect, rootHeightPx: Int) -> Unit,
): Modifier = this then LiquidMenuLongPressTriggerElement(
    onTap = onTap,
    enabled = enabled,
    isInScrollableContainer = isInScrollableContainer,
    session = session,
    anchorId = anchorId,
    onTapLabel = onTapLabel,
    onOpenMenuLabel = onOpenMenuLabel,
    mergeDescendants = mergeDescendants,
    anticipationState = anticipationState,
    onOpenMenu = onOpenMenu,
)

private data class LiquidMenuLongPressTriggerElement(
    val onTap: (() -> Unit)?,
    val enabled: Boolean,
    val isInScrollableContainer: Boolean,
    val session: LiquidMenuDragSession?,
    val anchorId: String?,
    val onTapLabel: String?,
    val onOpenMenuLabel: String?,
    val mergeDescendants: Boolean,
    val anticipationState: LiquidMenuPressAnticipationState?,
    val onOpenMenu: (anchorBoundsInRoot: Rect, rootHeightPx: Int) -> Unit,
) : ModifierNodeElement<LiquidMenuLongPressTriggerNode>() {
    override fun create(): LiquidMenuLongPressTriggerNode = LiquidMenuLongPressTriggerNode(
        onTap = onTap,
        enabled = enabled,
        isInScrollableContainer = isInScrollableContainer,
        session = session,
        anchorId = anchorId,
        onTapLabel = onTapLabel,
        onOpenMenuLabel = onOpenMenuLabel,
        mergeDescendants = mergeDescendants,
        anticipationState = anticipationState,
        onOpenMenu = onOpenMenu,
    )

    override fun update(node: LiquidMenuLongPressTriggerNode) {
        node.update(
            onTap = onTap,
            enabled = enabled,
            isInScrollableContainer = isInScrollableContainer,
            session = session,
            anchorId = anchorId,
            onTapLabel = onTapLabel,
            onOpenMenuLabel = onOpenMenuLabel,
            mergeDescendants = mergeDescendants,
            anticipationState = anticipationState,
            onOpenMenu = onOpenMenu,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidMenuLongPressTriggerWithRootHeight"
        properties["enabled"] = enabled
        properties["isInScrollableContainer"] = isInScrollableContainer
        properties["anchorId"] = anchorId
        properties["mergeDescendants"] = mergeDescendants
    }
}

private class LiquidMenuLongPressTriggerNode(
    private var onTap: (() -> Unit)?,
    private var enabled: Boolean,
    private var isInScrollableContainer: Boolean,
    private var session: LiquidMenuDragSession?,
    private var anchorId: String?,
    private var onTapLabel: String?,
    private var onOpenMenuLabel: String?,
    private var mergeDescendants: Boolean,
    private var anticipationState: LiquidMenuPressAnticipationState?,
    private var onOpenMenu: (anchorBoundsInRoot: Rect, rootHeightPx: Int) -> Unit,
) : DelegatingNode(),
    CompositionLocalConsumerModifierNode,
    LayoutAwareModifierNode,
    LayoutModifierNode,
    SemanticsModifierNode {

    private val triggerToken = Any()
    private val coordsHolder = TriggerCoordsHolder()

    override val shouldMergeDescendantSemantics: Boolean
        get() = mergeDescendants

    private fun activeDragSession(): LiquidMenuDragSession? =
        session ?: currentValueOf(LocalLiquidMenuDragSession)

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            val activeSession = if (isAttached) activeDragSession() else session
            if (activeSession?.isOverlayHidingSource != true) {
                placeable.place(0, 0)
            } else {
                val hidden = activeSession.isTriggerHidden(
                    anchorId = anchorId,
                    triggerToken = triggerToken,
                    triggerBoundsInRoot = coordsHolder.currentBoundsInRoot(),
                )
                if (hidden) {
                    if (isAttached && anticipationState?.isFrozenForOpen == true && activeSession.sourceVisibilityAlpha <= 0.01f) {
                        anticipationState?.snapReset(coroutineScope)
                    }
                    placeable.placeWithLayer(0, 0) {
                        alpha = activeSession.sourceVisibilityAlpha
                    }
                } else {
                    placeable.place(0, 0)
                }
            }
        }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            coordsHolder.coordinates = coordinates
        }
    }

    override fun onDetach() {
        coordsHolder.coordinates = null
        anticipationState?.stopAnimation()
    }

    fun update(
        onTap: (() -> Unit)?,
        enabled: Boolean,
        isInScrollableContainer: Boolean,
        session: LiquidMenuDragSession?,
        anchorId: String?,
        onTapLabel: String?,
        onOpenMenuLabel: String?,
        mergeDescendants: Boolean,
        anticipationState: LiquidMenuPressAnticipationState?,
        onOpenMenu: (anchorBoundsInRoot: Rect, rootHeightPx: Int) -> Unit,
    ) {
        val pointerConfigChanged = this.enabled != enabled || this.isInScrollableContainer != isInScrollableContainer
        val placementConfigChanged = this.session != session || this.anchorId != anchorId || this.anticipationState !== anticipationState
        val semanticsChanged = this.enabled != enabled ||
            (this.onTap == null) != (onTap == null) ||
            this.onTapLabel != onTapLabel ||
            this.onOpenMenuLabel != onOpenMenuLabel ||
            this.mergeDescendants != mergeDescendants

        this.onTap = onTap
        this.enabled = enabled
        this.isInScrollableContainer = isInScrollableContainer
        this.session = session
        this.anchorId = anchorId
        this.onTapLabel = onTapLabel
        this.onOpenMenuLabel = onOpenMenuLabel
        this.mergeDescendants = mergeDescendants
        this.anticipationState = anticipationState
        this.onOpenMenu = onOpenMenu

        if (placementConfigChanged) invalidatePlacement()
        if (semanticsChanged) invalidateSemantics()
        if (pointerConfigChanged) pointerInputNode.resetPointerInputHandler()
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        if (enabled) {
            if (onTap != null) {
                onClick(label = onTapLabel) {
                    val currentSession = activeDragSession()
                    val bounds = coordsHolder.currentBoundsInRoot()
                    val downAction = LiquidMenuTapPolicy.evaluateTriggerDown(
                        isAnchorCurrentlyOpen = currentSession?.isAnchorCurrentlyOpen(
                            anchorId = anchorId,
                            triggerToken = triggerToken,
                            triggerBoundsInRoot = bounds,
                        ) == true,
                        isReopenSuppressed = currentSession?.isReopenSuppressed(
                            anchorId = anchorId,
                            triggerToken = triggerToken,
                            triggerBoundsInRoot = bounds,
                        ) == true,
                    )
                    when (downAction) {
                        TriggerDownAction.DISMISS_OPEN_MENU -> {
                            currentSession?.dismissActiveMenu(
                                anchorId = anchorId,
                                anchorBoundsInRoot = bounds,
                                invokeCallback = true,
                            )
                        }

                        TriggerDownAction.SUPPRESS_REOPEN -> Unit
                        TriggerDownAction.ALLOW_OPEN -> onTap?.invoke()
                    }
                    true
                }
            }
            onLongClick(label = onOpenMenuLabel) {
                val currentSession = activeDragSession()
                val bounds = coordsHolder.currentBoundsInRoot()
                val downAction = LiquidMenuTapPolicy.evaluateTriggerDown(
                    isAnchorCurrentlyOpen = currentSession?.isAnchorCurrentlyOpen(
                        anchorId = anchorId,
                        triggerToken = triggerToken,
                        triggerBoundsInRoot = bounds,
                    ) == true,
                    isReopenSuppressed = currentSession?.isReopenSuppressed(
                        anchorId = anchorId,
                        triggerToken = triggerToken,
                        triggerBoundsInRoot = bounds,
                    ) == true,
                )
                when (downAction) {
                    TriggerDownAction.DISMISS_OPEN_MENU -> {
                        currentSession?.dismissActiveMenu(
                            anchorId = anchorId,
                            anchorBoundsInRoot = bounds,
                            invokeCallback = true,
                        )
                    }

                    TriggerDownAction.SUPPRESS_REOPEN -> Unit
                    TriggerDownAction.ALLOW_OPEN -> {
                        currentSession?.notifyTriggerOpening(
                            triggerToken = triggerToken,
                            anchorId = anchorId,
                            anchorBoundsInRoot = bounds,
                            triggerButtonBoundsInRoot = bounds,
                        )
                        onOpenMenu(bounds, coordsHolder.currentRootHeightPx())
                    }
                }
                true
            }
        } else {
            disabled()
        }
    }

    private val pointerInputNode = delegate(
        SuspendingPointerInputModifierNode {
            if (!enabled) return@SuspendingPointerInputModifierNode

            awaitEachGesture {
                val down = awaitFirstDown(
                    requireUnconsumed = false,
                    pass = PointerEventPass.Initial,
                )
                if (!enabled) return@awaitEachGesture

                val pointerId = down.id
                val downLocal = down.position
                val downRoot = coordsHolder.localToRoot(downLocal)
                val touchSlop = viewConfiguration.touchSlop
                val anchorBoundsAtDown = coordsHolder.currentBoundsInRoot()
                val currentSession = activeDragSession()

                val triggerDownAction = LiquidMenuTapPolicy.evaluateTriggerDown(
                    isAnchorCurrentlyOpen = currentSession?.isAnchorCurrentlyOpen(
                        anchorId = anchorId,
                        triggerToken = triggerToken,
                        triggerBoundsInRoot = anchorBoundsAtDown,
                    ) == true,
                    isReopenSuppressed = currentSession?.isReopenSuppressed(
                        anchorId = anchorId,
                        triggerToken = triggerToken,
                        triggerBoundsInRoot = anchorBoundsAtDown,
                    ) == true,
                )

                if (triggerDownAction != TriggerDownAction.ALLOW_OPEN) {
                    down.consume()
                    if (triggerDownAction == TriggerDownAction.DISMISS_OPEN_MENU) {
                        currentSession?.dismissActiveMenu(
                            anchorId = anchorId,
                            anchorBoundsInRoot = anchorBoundsAtDown,
                            invokeCallback = true,
                        )
                    } else {
                        currentSession?.extendReopenSuppression()
                    }
                    try {
                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            change.consume()
                            if (!change.pressed) break
                        }
                    } finally {
                        currentSession?.extendReopenSuppression()
                    }
                    return@awaitEachGesture
                }

                if (down.isConsumed) return@awaitEachGesture

                var lastRoot = downRoot
                var lastConsumed = false
                val openEpochAtDown = currentSession?.triggerOpenEpoch ?: 0L
                val holdDelayMs = LiquidMenuTriggerGesturePolicy.resolveHoldAutoOpenDelayMs(isInScrollableContainer)
                val activeAnticipation = anticipationState
                activeAnticipation?.beginHold(coroutineScope, holdDelayMs)
                var anticipationHandled = false
                try {
                    val holdResult = withTimeoutOrNull<TriggerGestureDecision>(holdDelayMs) {
                        var outcome = TriggerGestureDecision.CANCEL
                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Main)
                            val activePressed = event.changes.count { it.pressed }
                            val change = event.changes.firstOrNull { it.id == pointerId }
                            if (change == null || activePressed > 1 || change.isConsumed) {
                                lastConsumed = change?.isConsumed == true
                                outcome = TriggerGestureDecision.CANCEL
                                break
                            }
                            lastRoot = coordsHolder.localToRoot(change.position)
                            val moved = LiquidMenuTapPolicy.rootDistance(lastRoot, downRoot)
                            if (!change.pressed) {
                                if (moved <= touchSlop && onTap != null) {
                                    change.consume()
                                    outcome = TriggerGestureDecision.QUICK_TAP_OPEN
                                } else {
                                    outcome = TriggerGestureDecision.CANCEL
                                }
                                break
                            }
                            if (moved > touchSlop) {
                                outcome = TriggerGestureDecision.CANCEL
                                break
                            }
                        }
                        outcome
                    }

                    val anotherTriggerOpened = (activeDragSession()?.triggerOpenEpoch ?: 0L) != openEpochAtDown
                    val decision = holdResult ?: LiquidMenuTriggerGesturePolicy.evaluateHoldTimeout(
                        movedDistancePx = LiquidMenuTapPolicy.rootDistance(lastRoot, downRoot),
                        touchSlopPx = touchSlop,
                        isConsumed = lastConsumed || anotherTriggerOpened,
                    )

                    when (decision) {
                        TriggerGestureDecision.QUICK_TAP_OPEN -> {
                            activeAnticipation?.cancel(coroutineScope)
                            anticipationHandled = true
                            onTap?.invoke()
                        }

                        TriggerGestureDecision.HOLD_AUTO_OPEN -> {
                            activeAnticipation?.freezeForOpen()
                            anticipationHandled = true
                            currentValueOf(LocalHapticFeedback).performHapticFeedback(HapticFeedbackType.LongPress)
                            val anchorBounds = coordsHolder.currentBoundsInRoot()
                            val holdAnchorRoot = lastRoot
                            val dragToken = Any()
                            val activeSession = activeDragSession()
                            val density = requireDensity()
                            val dragCommitThresholdPx = with(density) { 6.dp.toPx() }
                            val holdPostOpenWideDragPx = with(density) {
                                LiquidMenuTriggerGesturePolicy.HOLD_POST_OPEN_WIDE_DRAG_DP.dp.toPx()
                            }

                            activeSession?.notifyTriggerOpening(triggerToken, anchorId, anchorBounds, anchorBounds)
                            onOpenMenu(anchorBounds, coordsHolder.currentRootHeightPx())

                            var hasEnteredDragSelect = false
                            var completedNormally = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == pointerId }
                                    if (change == null) {
                                        if (hasEnteredDragSelect) activeSession?.cancelDrag(dragToken)
                                        break
                                    }
                                    change.consume()
                                    val rootPos = coordsHolder.localToRoot(change.position)
                                    if (!change.pressed) {
                                        if (hasEnteredDragSelect) {
                                            activeSession?.finishDrag(dragToken, rootPos)
                                            completedNormally = true
                                        }
                                        break
                                    } else if (!hasEnteredDragSelect) {
                                        val movedSinceHold = LiquidMenuTapPolicy.rootDistance(rootPos, holdAnchorRoot)
                                        if (
                                            LiquidMenuTriggerGesturePolicy.shouldEnterDragSelectAfterHoldOpen(
                                                movedSinceHoldPx = movedSinceHold,
                                                dragThresholdPx = dragCommitThresholdPx,
                                                touchSlopPx = touchSlop,
                                                currentPosInRoot = rootPos,
                                                triggerButtonBoundsInRoot = anchorBounds,
                                                wideDragPx = holdPostOpenWideDragPx,
                                            )
                                        ) {
                                            hasEnteredDragSelect = true
                                            activeSession?.beginDrag(
                                                dragToken, holdAnchorRoot,
                                                rootPos,
                                                movedBeyondThreshold = true, panelInitiated = false,
                                            )
                                        }
                                    } else {
                                        activeSession?.updateDrag(dragToken, rootPos, dragCommitThresholdPx)
                                    }
                                }
                            } finally {
                                if (hasEnteredDragSelect && !completedNormally) activeSession?.cancelDrag(dragToken)
                                val isHidden = activeSession?.isTriggerHidden(anchorId, triggerToken, coordsHolder.currentBoundsInRoot()) == true
                                if (isHidden) {
                                    activeAnticipation?.snapReset(coroutineScope)
                                } else {
                                    activeAnticipation?.cancel(coroutineScope)
                                }
                            }
                        }

                        else -> {
                            activeAnticipation?.cancel(coroutineScope)
                            anticipationHandled = true
                        }
                    }
                } finally {
                    if (!anticipationHandled) {
                        activeAnticipation?.cancel(coroutineScope)
                    }
                }
            }
        },
    )
}
