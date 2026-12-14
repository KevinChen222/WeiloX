package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning

/**
 * Attaches calibrated Liquid Menu press feedback, source-trigger handoff hiding, and quick-tap /
 * press-hold-open / press-drag-select interaction to any trigger composable (circular icon button,
 * unified toolbar capsule, row menu button, or borderless text Go-To trigger).
 *
 * Behavior:
 * - **Quick tap UP** (`< 380ms` within `touchSlop`, unconsumed): holds brief pressed settle and
 *   calls [onOpen] while consuming `UP` in `Main` pass so enclosing row clicks do not double-fire.
 * - **Pre-hold drag / scroll**: never consumes `ACTION_DOWN` or pre-hold moves; moving past
 *   `touchSlop` (or receiving a consumed event) cancels press bloom immediately so list scrolling,
 *   pull-to-dismiss sheets, and swipe actions never accidentally open a menu.
 * - **Stationary hold**: reaching [LiquidMenuTriggerGesturePolicy.HOLD_AUTO_OPEN_DELAY_MS]
 *   (`280ms` non-scrollable) or [LiquidMenuTriggerGesturePolicy.SCROLLABLE_BUTTON_HOLD_AUTO_OPEN_DELAY_MS]
 *   (`300ms` inside scrollable lists) within `touchSlop` triggers haptic feedback and opens the
 *   menu while keeping the gesture alive in `Initial` pass. Lifting in place keeps the menu open;
 *   dragging onto a menu option enters continuous drag-select and commits on release.
 * - **Tap open trigger to dismiss**: touching a trigger whose menu is currently open consumes the
 *   full `down..up` stream and dismisses cleanly with reopen suppression.
 * - **Automatic source handoff**: hides this live trigger (`alpha = 0f`) while the overlay owns
 *   its slot during morph open, open state, and contraction.
 */
fun Modifier.liquidMenuTrigger(
    enabled: Boolean = true,
    isInScrollableContainer: Boolean = false,
    bloomShape: Shape = RectangleShape,
    bloomLiftScale: Float = 1.08f,
    onOpen: (anchorBoundsInRoot: Rect) -> Unit,
    session: LiquidMenuDragSession? = null,
    bloomState: LiquidMenuTriggerBloomState? = null,
    drawBuiltInBloom: Boolean = true,
    anchorId: String? = null,
    customAnchorBoundsProvider: (() -> Rect?)? = null,
    pressedAlpha: Float = 1f,
    pressTransformOrigin: TransformOrigin = TransformOrigin.Center,
    accessibilityActionLabel: String? = null,
): Modifier = liquidMenuTriggerWithRootHeight(
    enabled = enabled,
    isInScrollableContainer = isInScrollableContainer,
    bloomShape = bloomShape,
    bloomLiftScale = bloomLiftScale,
    onOpen = { bounds, _ -> onOpen(bounds) },
    session = session,
    bloomState = bloomState,
    drawBuiltInBloom = drawBuiltInBloom,
    anchorId = anchorId,
    customAnchorBoundsProvider = customAnchorBoundsProvider,
    pressedAlpha = pressedAlpha,
    pressTransformOrigin = pressTransformOrigin,
    accessibilityActionLabel = accessibilityActionLabel,
)

/**
 * Variant of [liquidMenuTrigger] that also supplies the root layout height (`px`) lazily at
 * open time, allowing adapters to compute vertical screen fractions without an outer `composed {}`.
 */
fun Modifier.liquidMenuTriggerWithRootHeight(
    enabled: Boolean = true,
    isInScrollableContainer: Boolean = false,
    bloomShape: Shape = RectangleShape,
    bloomLiftScale: Float = 1.08f,
    onOpen: (anchorBoundsInRoot: Rect, rootHeightPx: Int) -> Unit,
    session: LiquidMenuDragSession? = null,
    bloomState: LiquidMenuTriggerBloomState? = null,
    drawBuiltInBloom: Boolean = true,
    anchorId: String? = null,
    customAnchorBoundsProvider: (() -> Rect?)? = null,
    pressedAlpha: Float = 1f,
    pressTransformOrigin: TransformOrigin = TransformOrigin.Center,
    accessibilityActionLabel: String? = null,
): Modifier = composed {
    val resolvedSession = session ?: LocalLiquidMenuDragSession.current
    val resolvedBloomState = bloomState ?: rememberLiquidMenuTriggerBloomState()
    val density = LocalDensity.current
    val hapticFeedback = LocalHapticFeedback.current
    val tuning = LocalLiquidGlassTuning.current.pressHighlight
    val isDark = LocalLiquidGlassEnvironment.current.isDark

    val currentOnOpen by rememberUpdatedState(onOpen)
    val currentSession by rememberUpdatedState(resolvedSession)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentInScrollable by rememberUpdatedState(isInScrollableContainer)
    val currentAnchorId by rememberUpdatedState(anchorId)
    val currentCustomAnchorProvider by rememberUpdatedState(customAnchorBoundsProvider)

    val triggerToken = remember { Any() }
    val coordsHolder = remember { TriggerCoordsHolder() }

    val sessionImmediateDismissEpoch = resolvedSession?.immediateDismissEpoch ?: 0L
    var lastObservedDismissEpoch by remember(resolvedSession) {
        mutableLongStateOf(sessionImmediateDismissEpoch)
    }
    LaunchedEffect(resolvedSession, sessionImmediateDismissEpoch) {
        if (sessionImmediateDismissEpoch != lastObservedDismissEpoch) {
            lastObservedDismissEpoch = sessionImmediateDismissEpoch
            resolvedBloomState.snapReset()
        }
    }

    val dragCommitThresholdPx = with(density) { 6.dp.toPx() }
    val holdPostOpenWideDragPx = with(density) { LiquidMenuTriggerGesturePolicy.HOLD_POST_OPEN_WIDE_DRAG_DP.dp.toPx() }

    fun resolveAnchorBounds(): Rect =
        currentCustomAnchorProvider?.invoke()?.takeIf { !it.isEmpty }
            ?: coordsHolder.currentBoundsInRoot()

    fun performTriggerQuickTapActivation(): TriggerQuickTapActivationOutcome =
        performQuickTapActivation(
            enabled = currentEnabled,
            session = currentSession,
            triggerToken = triggerToken,
            anchorId = currentAnchorId,
            resolveAnchorBounds = ::resolveAnchorBounds,
            resolveButtonBounds = { coordsHolder.currentBoundsInRoot() },
            onFreezeBloomForOpen = { isHiddenProvider ->
                resolvedBloomState.freezeForOpen(
                    autoReleaseAfterMs = TAP_BLOOM_HOLD_MS,
                    isHiddenProvider = isHiddenProvider,
                )
            },
            onOpen = { anchorBounds -> currentOnOpen(anchorBounds, coordsHolder.currentRootHeightPx()) },
        )

    this
        .onGloballyPositioned { coords ->
            if (coords.isAttached) {
                coordsHolder.coordinates = coords
                coordsHolder.boundsInRoot = coords.boundsInRoot()
            }
        }
        .semantics {
            if (currentEnabled) {
                onClick(label = accessibilityActionLabel) {
                    performTriggerQuickTapActivation() != TriggerQuickTapActivationOutcome.DISABLED
                }
            } else {
                disabled()
            }
        }
        .graphicsLayer {
            val hiddenByOverlay = currentSession?.isTriggerHidden(
                anchorId = currentAnchorId,
                triggerToken = triggerToken,
                triggerBoundsInRoot = currentCustomAnchorProvider?.invoke() ?: coordsHolder.boundsInRoot,
            ) == true
            val sourceAlpha = if (hiddenByOverlay) {
                currentSession?.sourceVisibilityAlpha?.coerceIn(0f, 1f) ?: 0f
            } else {
                1f
            }
            if (hiddenByOverlay) {
                // Avoid reading bloom Animatables while hidden so this node never invalidates
                // ancestor LiquidBackdrop sources during the 120Hz menu expansion animation.
                transformOrigin = TransformOrigin.Center
                scaleX = 1f
                scaleY = 1f
                alpha = sourceAlpha
            } else {
                val visuals = LiquidMenuTriggerPressVisualsMath.resolve(
                    pressProgress = resolvedBloomState.pressProgress,
                    bloomLiftScale = bloomLiftScale,
                    pressedAlpha = pressedAlpha,
                    hiddenByOverlay = false,
                )
                transformOrigin = pressTransformOrigin
                scaleX = visuals.scale
                scaleY = visuals.scale
                alpha = visuals.alpha
            }
        }
        .then(
            if (drawBuiltInBloom) {
                Modifier.drawWithContent {
                    val hiddenByOverlay = currentSession?.isTriggerHidden(
                        anchorId = currentAnchorId,
                        triggerToken = triggerToken,
                        triggerBoundsInRoot = currentCustomAnchorProvider?.invoke() ?: coordsHolder.boundsInRoot,
                    ) == true
                    drawContent()
                    if (!hiddenByOverlay) {
                        val glow = resolvedBloomState.glowProgress
                        if (glow > 0.004f) {
                            drawTriggerGlassBloom(
                                shape = bloomShape,
                                glowProgress = glow,
                                dissipationProgress = resolvedBloomState.dissipationProgress,
                                touchOffset = resolvedBloomState.touchLocalOffset,
                                isDarkSurface = isDark,
                                tuning = tuning,
                            )
                        }
                    }
                }
            } else {
                Modifier
            },
        )
        .pointerInput(enabled, isInScrollableContainer) {
            if (!enabled) return@pointerInput

            awaitEachGesture {
                val down = awaitFirstDown(
                    requireUnconsumed = false,
                    pass = PointerEventPass.Initial,
                )
                if (!currentEnabled) return@awaitEachGesture

                val pointerId = down.id
                val downLocal = down.position
                val downRoot = coordsHolder.localToRoot(downLocal)
                val downUptimeMs = down.uptimeMillis
                val touchSlop = viewConfiguration.touchSlop

                val anchorBoundsAtDown = resolveAnchorBounds()
                val triggerDownAction = LiquidMenuTapPolicy.evaluateTriggerDown(
                    isAnchorCurrentlyOpen = currentSession?.isAnchorCurrentlyOpen(
                        anchorId = currentAnchorId,
                        triggerToken = triggerToken,
                        triggerBoundsInRoot = anchorBoundsAtDown,
                    ) == true,
                    isReopenSuppressed = currentSession?.isReopenSuppressed(
                        anchorId = currentAnchorId,
                        triggerToken = triggerToken,
                        triggerBoundsInRoot = anchorBoundsAtDown,
                    ) == true,
                )

                if (triggerDownAction != TriggerDownAction.ALLOW_OPEN) {
                    down.consume()
                    if (triggerDownAction == TriggerDownAction.DISMISS_OPEN_MENU) {
                        currentSession?.dismissActiveMenu(
                            anchorId = currentAnchorId,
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

                resolvedBloomState.onPressDown(downLocal)
                val openEpochAtDown = currentSession?.triggerOpenEpoch ?: 0L

                var bloomHandled = false
                try {
                    var lastLocal = downLocal
                    var lastRoot = downRoot
                    var lastConsumed = false
                    val holdDelayMs = LiquidMenuTriggerGesturePolicy.resolveButtonHoldAutoOpenDelayMs(
                        isInScrollableContainer = currentInScrollable,
                    )
                    val holdResult = withTimeoutOrNull<TriggerGestureDecision>(holdDelayMs) {
                        var outcome = TriggerGestureDecision.CANCEL
                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Main)
                            val activePressed = event.changes.count { it.pressed }
                            val change = event.changes.firstOrNull { it.id == pointerId }
                            if (change == null || activePressed > 1) {
                                outcome = TriggerGestureDecision.CANCEL
                                break
                            }

                            lastConsumed = change.isConsumed
                            lastLocal = change.position
                            lastRoot = coordsHolder.localToRoot(lastLocal)
                            resolvedBloomState.updateTouchOffset(lastLocal)
                            val moved = LiquidMenuTapPolicy.rootDistance(lastRoot, downRoot)

                            if (!change.pressed) {
                                val upDecision = LiquidMenuTriggerGesturePolicy.evaluatePointerUp(
                                    heldDurationMs = change.uptimeMillis - downUptimeMs,
                                    movedDistancePx = moved,
                                    touchSlopPx = touchSlop,
                                    isConsumed = change.isConsumed,
                                )
                                if (upDecision == TriggerGestureDecision.QUICK_TAP_OPEN) {
                                    change.consume()
                                }
                                outcome = upDecision
                                break
                            }

                            val moveDecision = LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                                movedDistancePx = moved,
                                touchSlopPx = touchSlop,
                                isConsumed = change.isConsumed,
                            )
                            if (moveDecision == TriggerGestureDecision.CANCEL) {
                                outcome = TriggerGestureDecision.CANCEL
                                break
                            }
                        }
                        outcome
                    }
                    val anotherTriggerOpened = (currentSession?.triggerOpenEpoch ?: 0L) != openEpochAtDown
                    val decision = holdResult ?: LiquidMenuTriggerGesturePolicy.evaluateHoldTimeout(
                        movedDistancePx = LiquidMenuTapPolicy.rootDistance(lastRoot, downRoot),
                        touchSlopPx = touchSlop,
                        isConsumed = lastConsumed || anotherTriggerOpened,
                    )

                    when (decision) {
                        TriggerGestureDecision.CANCEL,
                        TriggerGestureDecision.KEEP_HOLDING,
                        -> {
                            resolvedBloomState.onPressCancel()
                            bloomHandled = true
                            return@awaitEachGesture
                        }

                        TriggerGestureDecision.QUICK_TAP_OPEN -> {
                            val outcome = performTriggerQuickTapActivation()
                            if (outcome == TriggerQuickTapActivationOutcome.OPENED) {
                                bloomHandled = true
                            }
                            return@awaitEachGesture
                        }

                        TriggerGestureDecision.HOLD_AUTO_OPEN -> {
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                            val anchorBounds = resolveAnchorBounds()
                            val buttonBounds = coordsHolder.currentBoundsInRoot()
                            val holdAnchorRoot = lastRoot
                            val dragToken = Any()
                            val activeSession = currentSession
                            val dismissEpochAtDragStart = activeSession?.immediateDismissEpoch ?: 0L

                            activeSession?.notifyTriggerOpening(
                                triggerToken = triggerToken,
                                anchorId = currentAnchorId,
                                anchorBoundsInRoot = anchorBounds,
                                triggerButtonBoundsInRoot = buttonBounds,
                            )
                            resolvedBloomState.freezeForOpen(autoReleaseAfterMs = 0L)
                            currentOnOpen(anchorBounds, coordsHolder.currentRootHeightPx())

                            var hasEnteredDragSelect = false
                            var completedNormally = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == pointerId }
                                    if (change == null) {
                                        if (hasEnteredDragSelect) {
                                            activeSession?.cancelDrag(dragToken)
                                        }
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
                                                triggerButtonBoundsInRoot = buttonBounds,
                                                wideDragPx = holdPostOpenWideDragPx,
                                            )
                                        ) {
                                            hasEnteredDragSelect = true
                                            activeSession?.beginDrag(
                                                token = dragToken,
                                                originInRoot = holdAnchorRoot,
                                                initialPositionInRoot = rootPos,
                                                movedBeyondThreshold = true,
                                                panelInitiated = false,
                                            )
                                        }
                                    } else {
                                        activeSession?.updateDrag(
                                            token = dragToken,
                                            positionInRoot = rootPos,
                                            dragThresholdPx = dragCommitThresholdPx,
                                        )
                                    }
                                }
                            } finally {
                                if (hasEnteredDragSelect && !completedNormally) {
                                    activeSession?.cancelDrag(dragToken)
                                }
                                val isHidden = activeSession?.isTriggerHidden(
                                    anchorId = currentAnchorId,
                                    triggerToken = triggerToken,
                                    triggerBoundsInRoot = resolveAnchorBounds(),
                                ) == true
                                val dismissedImmediately =
                                    (activeSession?.immediateDismissEpoch ?: 0L) != dismissEpochAtDragStart
                                if (isHidden || dismissedImmediately) {
                                    resolvedBloomState.snapReset()
                                } else {
                                    resolvedBloomState.releaseFreeze()
                                }
                                bloomHandled = true
                            }
                        }
                    }
                } finally {
                    if (!bloomHandled) {
                        resolvedBloomState.onPressCancel()
                    }
                }
            }
        }
}

private const val TAP_BLOOM_HOLD_MS: Long = 70L
