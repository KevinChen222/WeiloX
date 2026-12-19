package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.node.invalidateSemantics
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import kotlinx.coroutines.withTimeoutOrNull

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
 * open time using a zero-`composed {}` [ModifierNodeElement] (`LayoutAwareModifierNode` +
 * `LayoutModifierNode` + `DrawModifierNode` + `SemanticsModifierNode` + `ObserverModifierNode` +
 * delegated `SuspendingPointerInputModifierNode`):
 * - Zero `composed {}` subcomposition, zero `onGloballyPositioned` scroll callbacks, zero idle
 *   `graphicsLayer` RenderNodes, and zero idle `Animatable`/`LaunchedEffect` allocations per row.
 * - Mounts `placeWithLayer` synchronously on Frame 0 of press or overlay source-hiding via
 *   transition-only `derivedStateOf` (`isPressActive`), and drops back to `place(0, 0)` at rest.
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
): Modifier = this then LiquidMenuAnchorTriggerElement(
    enabled = enabled,
    isInScrollableContainer = isInScrollableContainer,
    bloomShape = bloomShape,
    bloomLiftScale = bloomLiftScale,
    onOpen = onOpen,
    session = session,
    bloomState = bloomState,
    drawBuiltInBloom = drawBuiltInBloom,
    anchorId = anchorId,
    customAnchorBoundsProvider = customAnchorBoundsProvider,
    pressedAlpha = pressedAlpha,
    pressTransformOrigin = pressTransformOrigin,
    accessibilityActionLabel = accessibilityActionLabel,
)

private data class LiquidMenuAnchorTriggerElement(
    val enabled: Boolean,
    val isInScrollableContainer: Boolean,
    val bloomShape: Shape,
    val bloomLiftScale: Float,
    val onOpen: (anchorBoundsInRoot: Rect, rootHeightPx: Int) -> Unit,
    val session: LiquidMenuDragSession?,
    val bloomState: LiquidMenuTriggerBloomState?,
    val drawBuiltInBloom: Boolean,
    val anchorId: String?,
    val customAnchorBoundsProvider: (() -> Rect?)?,
    val pressedAlpha: Float,
    val pressTransformOrigin: TransformOrigin,
    val accessibilityActionLabel: String?,
) : ModifierNodeElement<LiquidMenuAnchorTriggerNode>() {
    override fun create(): LiquidMenuAnchorTriggerNode = LiquidMenuAnchorTriggerNode(
        enabled = enabled,
        isInScrollableContainer = isInScrollableContainer,
        bloomShape = bloomShape,
        bloomLiftScale = bloomLiftScale,
        onOpen = onOpen,
        session = session,
        externalBloomState = bloomState,
        drawBuiltInBloom = drawBuiltInBloom,
        anchorId = anchorId,
        customAnchorBoundsProvider = customAnchorBoundsProvider,
        pressedAlpha = pressedAlpha,
        pressTransformOrigin = pressTransformOrigin,
        accessibilityActionLabel = accessibilityActionLabel,
    )

    override fun update(node: LiquidMenuAnchorTriggerNode) {
        node.update(
            enabled = enabled,
            isInScrollableContainer = isInScrollableContainer,
            bloomShape = bloomShape,
            bloomLiftScale = bloomLiftScale,
            onOpen = onOpen,
            session = session,
            externalBloomState = bloomState,
            drawBuiltInBloom = drawBuiltInBloom,
            anchorId = anchorId,
            customAnchorBoundsProvider = customAnchorBoundsProvider,
            pressedAlpha = pressedAlpha,
            pressTransformOrigin = pressTransformOrigin,
            accessibilityActionLabel = accessibilityActionLabel,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidMenuTriggerWithRootHeight"
        properties["enabled"] = enabled
        properties["isInScrollableContainer"] = isInScrollableContainer
        properties["bloomLiftScale"] = bloomLiftScale
        properties["drawBuiltInBloom"] = drawBuiltInBloom
        properties["anchorId"] = anchorId
    }
}

private class LiquidMenuAnchorTriggerNode(
    private var enabled: Boolean,
    private var isInScrollableContainer: Boolean,
    private var bloomShape: Shape,
    private var bloomLiftScale: Float,
    private var onOpen: (anchorBoundsInRoot: Rect, rootHeightPx: Int) -> Unit,
    private var session: LiquidMenuDragSession?,
    private var externalBloomState: LiquidMenuTriggerBloomState?,
    private var drawBuiltInBloom: Boolean,
    private var anchorId: String?,
    private var customAnchorBoundsProvider: (() -> Rect?)?,
    private var pressedAlpha: Float,
    private var pressTransformOrigin: TransformOrigin,
    private var accessibilityActionLabel: String?,
) : DelegatingNode(),
    CompositionLocalConsumerModifierNode,
    LayoutAwareModifierNode,
    LayoutModifierNode,
    DrawModifierNode,
    SemanticsModifierNode,
    ObserverModifierNode {

    private val triggerToken = Any()
    private val coordsHolder = TriggerCoordsHolder()
    private var lazyBloomState: LiquidMenuTriggerBloomState? = null
    private var hasInternalBloomState by mutableStateOf(false)
    private var bloomOutlineCache: TriggerBloomOutlineCache? = null

    private var observedSession: LiquidMenuDragSession? = null
    private var lastObservedDismissEpoch: Long = 0L

    private fun activeDragSession(): LiquidMenuDragSession? =
        session ?: if (isAttached) currentValueOf(LocalLiquidMenuDragSession) else null

    private fun currentBloomStateOrNull(): LiquidMenuTriggerBloomState? =
        externalBloomState ?: if (hasInternalBloomState) lazyBloomState else null

    private fun obtainBloomState(): LiquidMenuTriggerBloomState {
        externalBloomState?.let { return it }
        lazyBloomState?.let { return it }
        return LiquidMenuTriggerBloomState(
            scope = coroutineScope,
            timeScaleProvider = {
                if (isAttached) currentValueOf(LocalJellyTimeScale) else JellyTimeScale.DEFAULT_TIME_SCALE
            },
        ).also { created ->
            lazyBloomState = created
            hasInternalBloomState = true
        }
    }

    private fun obtainBloomOutlineCache(): TriggerBloomOutlineCache =
        bloomOutlineCache ?: TriggerBloomOutlineCache().also { bloomOutlineCache = it }

    private fun resolveAnchorBounds(): Rect =
        customAnchorBoundsProvider?.invoke()?.takeIf { !it.isEmpty }
            ?: coordsHolder.currentBoundsInRoot()

    private fun resolveHiddenTriggerBounds(): Rect =
        customAnchorBoundsProvider?.invoke() ?: coordsHolder.currentBoundsInRoot()

    private fun isCurrentlyHiddenByOverlay(activeSession: LiquidMenuDragSession?): Boolean =
        activeSession?.isOverlayHidingSource == true &&
            activeSession.isTriggerHidden(
                anchorId = anchorId,
                triggerToken = triggerToken,
                triggerBoundsInRoot = resolveHiddenTriggerBounds(),
            )

    private fun performTriggerQuickTapActivation(): TriggerQuickTapActivationOutcome =
        performQuickTapActivation(
            enabled = enabled,
            session = activeDragSession(),
            triggerToken = triggerToken,
            anchorId = anchorId,
            resolveAnchorBounds = ::resolveAnchorBounds,
            resolveButtonBounds = { coordsHolder.currentBoundsInRoot() },
            onFreezeBloomForOpen = { isHiddenProvider ->
                obtainBloomState().freezeForOpen(
                    autoReleaseAfterMs = TAP_BLOOM_HOLD_MS,
                    isHiddenProvider = isHiddenProvider,
                )
            },
            onOpen = { anchorBounds -> onOpen(anchorBounds, coordsHolder.currentRootHeightPx()) },
        )

    private fun observeDismissEpoch() {
        if (!isAttached) return
        val s = activeDragSession()
        val epoch = s?.immediateDismissEpoch ?: 0L
        if (s !== observedSession) {
            observedSession = s
            lastObservedDismissEpoch = epoch
        } else if (epoch != lastObservedDismissEpoch) {
            lastObservedDismissEpoch = epoch
            (externalBloomState ?: lazyBloomState)?.snapReset()
        }
    }

    override fun onAttach() {
        observeReads { observeDismissEpoch() }
    }

    override fun onObservedReadsChanged() {
        observeReads { observeDismissEpoch() }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            coordsHolder.coordinates = coordinates
        }
    }

    override fun onDetach() {
        coordsHolder.coordinates = null
        observedSession = null
        lazyBloomState?.cancelJobsOnDetach()
    }

    fun update(
        enabled: Boolean,
        isInScrollableContainer: Boolean,
        bloomShape: Shape,
        bloomLiftScale: Float,
        onOpen: (anchorBoundsInRoot: Rect, rootHeightPx: Int) -> Unit,
        session: LiquidMenuDragSession?,
        externalBloomState: LiquidMenuTriggerBloomState?,
        drawBuiltInBloom: Boolean,
        anchorId: String?,
        customAnchorBoundsProvider: (() -> Rect?)?,
        pressedAlpha: Float,
        pressTransformOrigin: TransformOrigin,
        accessibilityActionLabel: String?,
    ) {
        val enabledChanged = this.enabled != enabled
        val semanticsChanged = enabledChanged || this.accessibilityActionLabel != accessibilityActionLabel
        val drawChanged = this.bloomShape != bloomShape || this.drawBuiltInBloom != drawBuiltInBloom
        val placementOrLayerChanged = this.bloomLiftScale != bloomLiftScale ||
            this.pressedAlpha != pressedAlpha ||
            this.pressTransformOrigin != pressTransformOrigin ||
            this.session !== session ||
            this.externalBloomState !== externalBloomState ||
            this.anchorId != anchorId ||
            this.customAnchorBoundsProvider !== customAnchorBoundsProvider
        val sessionOrBloomChanged = this.session !== session || this.externalBloomState !== externalBloomState

        this.enabled = enabled
        this.isInScrollableContainer = isInScrollableContainer
        this.bloomShape = bloomShape
        this.bloomLiftScale = bloomLiftScale
        this.onOpen = onOpen
        this.session = session
        this.externalBloomState = externalBloomState
        this.drawBuiltInBloom = drawBuiltInBloom
        this.anchorId = anchorId
        this.customAnchorBoundsProvider = customAnchorBoundsProvider
        this.pressedAlpha = pressedAlpha
        this.pressTransformOrigin = pressTransformOrigin
        this.accessibilityActionLabel = accessibilityActionLabel

        if (enabledChanged && !enabled) {
            lazyBloomState?.onPressCancel()
            pointerInputNode.resetPointerInputHandler()
        }
        if (sessionOrBloomChanged && isAttached) {
            observeReads { observeDismissEpoch() }
        }
        if (semanticsChanged) {
            invalidateSemantics()
        }
        if (placementOrLayerChanged) {
            invalidatePlacement()
        }
        if (drawChanged) {
            invalidateDraw()
        }
    }

    private val layerBlock: GraphicsLayerScope.() -> Unit = {
        val activeSession = activeDragSession()
        val hiddenByOverlay = isCurrentlyHiddenByOverlay(activeSession)
        if (hiddenByOverlay) {
            // Avoid reading bloom Animatables while hidden so this node never invalidates
            // ancestor LiquidBackdrop sources during the 120Hz menu expansion animation.
            transformOrigin = TransformOrigin.Center
            scaleX = 1f
            scaleY = 1f
            alpha = activeSession?.sourceVisibilityAlpha?.coerceIn(0f, 1f) ?: 0f
        } else {
            val progress = currentBloomStateOrNull()?.pressProgress ?: 0f
            val visuals = LiquidMenuTriggerPressVisualsMath.resolve(
                pressProgress = progress,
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

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            val activeSession = activeDragSession()
            val hiddenByOverlay = isCurrentlyHiddenByOverlay(activeSession)
            val pressActive = !hiddenByOverlay && currentBloomStateOrNull()?.isPressActive == true
            if (!hiddenByOverlay && !pressActive) {
                placeable.place(0, 0)
            } else {
                placeable.placeWithLayer(0, 0, layerBlock = layerBlock)
            }
        }
    }

    override fun ContentDrawScope.draw() {
        if (!drawBuiltInBloom) {
            drawContent()
            return
        }
        val bloom = currentBloomStateOrNull()
        if (bloom == null) {
            drawContent()
            return
        }
        val glow = bloom.glowProgress
        if (glow <= 0.004f) {
            drawContent()
            return
        }
        val hiddenByOverlay = isCurrentlyHiddenByOverlay(activeDragSession())
        drawContent()
        if (!hiddenByOverlay) {
            drawTriggerGlassBloom(
                shape = bloomShape,
                glowProgress = glow,
                dissipationProgress = bloom.dissipationProgress,
                touchOffset = bloom.touchLocalOffset,
                isDarkSurface = currentValueOf(LocalLiquidGlassEnvironment).isDark,
                tuning = currentValueOf(LocalLiquidGlassTuning).pressHighlight,
                outlineCache = obtainBloomOutlineCache(),
            )
        }
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        if (enabled) {
            onClick(label = accessibilityActionLabel) {
                performTriggerQuickTapActivation() != TriggerQuickTapActivationOutcome.DISABLED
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

                val dragCommitThresholdPx = 6.dp.toPx()
                val holdPostOpenWideDragPx = LiquidMenuTriggerGesturePolicy.HOLD_POST_OPEN_WIDE_DRAG_DP.dp.toPx()
                val pointerId = down.id
                val downLocal = down.position
                val downRoot = coordsHolder.localToRoot(downLocal)
                val downUptimeMs = down.uptimeMillis
                val touchSlop = viewConfiguration.touchSlop

                val currentSession = activeDragSession()
                val anchorBoundsAtDown = resolveAnchorBounds()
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
                        activeDragSession()?.extendReopenSuppression()
                    }
                    return@awaitEachGesture
                }

                if (down.isConsumed) return@awaitEachGesture

                val resolvedBloomState = obtainBloomState()
                resolvedBloomState.onPressDown(downLocal)
                val openEpochAtDown = currentSession?.triggerOpenEpoch ?: 0L

                var bloomHandled = false
                try {
                    var lastLocal = downLocal
                    var lastRoot = downRoot
                    var lastConsumed = false
                    val holdDelayMs = LiquidMenuTriggerGesturePolicy.resolveButtonHoldAutoOpenDelayMs(
                        isInScrollableContainer = isInScrollableContainer,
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
                    val latestSession = activeDragSession()
                    val anotherTriggerOpened = (latestSession?.triggerOpenEpoch ?: 0L) != openEpochAtDown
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
                            currentValueOf(LocalHapticFeedback)
                                .performHapticFeedback(HapticFeedbackType.LongPress)
                            val anchorBounds = resolveAnchorBounds()
                            val buttonBounds = coordsHolder.currentBoundsInRoot()
                            val holdAnchorRoot = lastRoot
                            val dragToken = Any()
                            val activeSession = activeDragSession()
                            val dismissEpochAtDragStart = activeSession?.immediateDismissEpoch ?: 0L

                            activeSession?.notifyTriggerOpening(
                                triggerToken = triggerToken,
                                anchorId = anchorId,
                                anchorBoundsInRoot = anchorBounds,
                                triggerButtonBoundsInRoot = buttonBounds,
                            )
                            resolvedBloomState.freezeForOpen(autoReleaseAfterMs = 0L)
                            onOpen(anchorBounds, coordsHolder.currentRootHeightPx())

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
                                    anchorId = anchorId,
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
        },
    )
}

private const val TAP_BLOOM_HOLD_MS: Long = 70L
