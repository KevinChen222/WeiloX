package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.effectiveLiquidStiffness
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val ReusableBloomClipPath: ThreadLocal<Path> = object : ThreadLocal<Path>() {
    override fun initialValue(): Path = Path()
}

/**
 * Pure decision outcome for [LiquidMenuTriggerGesturePolicy].
 */
internal enum class TriggerGestureDecision {
    /** Pointer stayed stationary or within drag threshold — keep pressed bloom while waiting. */
    KEEP_HOLDING,

    /** Quick tap UP (< 380ms within touchSlop) — open menu and keep it open. */
    QUICK_TAP_OPEN,

    /** Stationary hold reached long-press threshold — auto-open menu while keeping pointer session alive. */
    HOLD_AUTO_OPEN,

    /** Press + drag crossed threshold — immediately open menu and stream drag-select coordinates. */
    DRAG_OPEN,

    /** Gesture cancelled, yielded to list scroll, or lifted after invalid hold. */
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
 * Pure, unit-testable gesture decision policy for [Modifier.liquidMenuTrigger]:
 * - Quick tap UP (`heldDurationMs < 380ms` within `touchSlop`, unconsumed) opens the menu.
 * - Stationary hold reaching [HOLD_AUTO_OPEN_DELAY_MS] (`280ms` non-scrollable) or
 *   [SCROLLABLE_HOLD_AUTO_OPEN_DELAY_MS] (`320ms` inside scrollable lists) within `touchSlop`
 *   auto-opens the menu with haptic feedback while keeping the pointer session alive (so the user
 *   can either lift in place to browse or slide directly onto an option and release to commit).
 * - Non-scrollable triggers also open immediately on press+drag (`>= 10.dp` in any direction).
 * - Scrollable triggers yield immediate movement (`< 110ms`) cleanly to parent list scrolling;
 *   once pressed stationary for `>= 110ms`, dragging `>= 8.dp` in any direction opens the menu
 *   and enters continuous zero-lift drag-select.
 */
internal object LiquidMenuTriggerGesturePolicy {
    const val QUICK_TAP_MAX_DURATION_MS: Long = 380L
    const val SCROLLABLE_SCROLL_YIELD_MS: Long = 110L
    const val HOLD_AUTO_OPEN_DELAY_MS: Long = 280L
    const val SCROLLABLE_HOLD_AUTO_OPEN_DELAY_MS: Long = 320L
    const val DIRECT_DRAG_OPEN_DP: Float = 10f
    const val SCROLLABLE_DRAG_OPEN_DP: Float = 8f
    const val HOLD_POST_OPEN_WIDE_DRAG_DP: Float = 14f

    fun resolveHoldAutoOpenDelayMs(isInScrollableContainer: Boolean): Long =
        if (isInScrollableContainer) SCROLLABLE_HOLD_AUTO_OPEN_DELAY_MS else HOLD_AUTO_OPEN_DELAY_MS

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
        isInScrollableContainer: Boolean,
        pastScrollYieldWindow: Boolean,
        movedDistancePx: Float,
        touchSlopPx: Float,
        isConsumed: Boolean,
        directDragOpenPx: Float,
        scrollableDragOpenPx: Float,
    ): TriggerGestureDecision {
        if (!movedDistancePx.isFinite()) return TriggerGestureDecision.CANCEL
        if (isInScrollableContainer && !pastScrollYieldWindow) {
            return if (isConsumed || movedDistancePx > touchSlopPx.coerceAtLeast(0f)) {
                TriggerGestureDecision.CANCEL
            } else {
                TriggerGestureDecision.KEEP_HOLDING
            }
        }
        val dragThreshold = if (isInScrollableContainer) {
            scrollableDragOpenPx.coerceAtLeast(1f)
        } else {
            directDragOpenPx.coerceAtLeast(1f)
        }
        return if (movedDistancePx >= dragThreshold) {
            TriggerGestureDecision.DRAG_OPEN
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
 * Tracks a Liquid Menu trigger button's tactile press glass bloom and lift state:
 * - [pressProgress]: smooth scale lift (`0f..1f`) on touch down.
 * - [glowProgress]: fast translucent radial glass diffusion (`~100ms` attack, `~400ms` decay).
 * - [dissipationProgress]: expands the bloom radius gently as it fades on release.
 * - [freezeForOpen]: freezes the lifted bloom briefly during the trigger-to-droplet handoff.
 */
@Stable
class LiquidMenuTriggerBloomState(
    private val scope: CoroutineScope,
    private val timeScaleProvider: () -> Float = { JellyTimeScale.DEFAULT_TIME_SCALE },
) {
    private val pressAnim = Animatable(0f)
    private val glowAnim = Animatable(0f)
    private val dissipationAnim = Animatable(0f)

    var touchLocalOffset: Offset by mutableStateOf(Offset.Unspecified)
        private set

    var isFrozenForOpen: Boolean by mutableStateOf(false)
        private set

    private var pressJob: Job? = null
    private var glowJob: Job? = null
    private var dissipationJob: Job? = null
    private var autoUnfreezeJob: Job? = null

    val pressProgress: Float
        get() = pressAnim.value.coerceIn(0f, 1.15f)

    val glowProgress: Float
        get() = glowAnim.value.coerceIn(0f, 1f)

    val dissipationProgress: Float
        get() = dissipationAnim.value.coerceIn(0f, 1f)

    fun onPressDown(localOffset: Offset) {
        autoUnfreezeJob?.cancel()
        isFrozenForOpen = false
        touchLocalOffset = localOffset

        val scale = timeScaleProvider()
        pressJob?.cancel()
        pressJob = scope.launch {
            pressAnim.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.62f,
                    stiffness = effectiveLiquidStiffness(480f, scale),
                ),
            )
        }

        glowJob?.cancel()
        glowJob = scope.launch {
            glowAnim.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 1f,
                    stiffness = effectiveLiquidStiffness(GLOW_ATTACK_STIFFNESS, scale),
                ),
            )
        }

        dissipationJob?.cancel()
        dissipationJob = scope.launch {
            dissipationAnim.snapTo(0f)
        }
    }

    fun updateTouchOffset(localOffset: Offset) {
        if (localOffset.x.isFinite() && localOffset.y.isFinite()) {
            touchLocalOffset = localOffset
        }
    }

    /**
     * Freezes the lifted bloom peak at the moment the menu begins expanding so the glass droplet
     * launches directly from the pressed trigger. When [autoReleaseAfterMs] > 0, smoothly
     * dissipates once the droplet has emerged (used for quick tap opens) — or snaps immediately to
     * rest if [isHiddenProvider] reports the overlay is already hiding this trigger so invisible
     * triggers never animate or dirty ancestor `LiquidBackdrop` captures.
     */
    fun freezeForOpen(
        autoReleaseAfterMs: Long = 0L,
        isHiddenProvider: () -> Boolean = { false },
    ) {
        autoUnfreezeJob?.cancel()
        isFrozenForOpen = true

        val scale = timeScaleProvider()
        pressJob?.cancel()
        pressJob = scope.launch {
            pressAnim.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.85f,
                    stiffness = effectiveLiquidStiffness(900f, scale),
                ),
            )
        }
        glowJob?.cancel()
        glowJob = scope.launch {
            glowAnim.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 1f,
                    stiffness = effectiveLiquidStiffness(GLOW_ATTACK_STIFFNESS, scale),
                ),
            )
        }
        dissipationJob?.cancel()
        dissipationJob = scope.launch {
            dissipationAnim.snapTo(0f)
        }

        if (autoReleaseAfterMs > 0L) {
            val scaledDelay = JellyTimeScale.scaleDurationMs(
                baseDurationMs = autoReleaseAfterMs.toInt(),
                timeScale = scale,
                minMs = 40,
                maxMs = 1500,
            ).toLong()
            autoUnfreezeJob = scope.launch {
                delay(scaledDelay)
                if (isHiddenProvider()) {
                    snapReset()
                } else {
                    releaseFreeze()
                }
            }
        }
    }

    /**
     * Immediately stops all running bloom springs and snaps back to rest (`0f`).
     * Used when the overlay already hides this trigger (`alpha = 0f`) so hidden triggers never
     * run 400ms release springs or dirty ancestor `LiquidBackdrop` captures during menu expansion.
     */
    fun snapReset() {
        autoUnfreezeJob?.cancel()
        pressJob?.cancel()
        glowJob?.cancel()
        dissipationJob?.cancel()
        isFrozenForOpen = false
        pressJob = scope.launch { pressAnim.snapTo(0f) }
        glowJob = scope.launch { glowAnim.snapTo(0f) }
        dissipationJob = scope.launch { dissipationAnim.snapTo(0f) }
    }

    /**
     * Releases a previously frozen bloom, gently expanding and fading out.
     */
    fun releaseFreeze() {
        autoUnfreezeJob?.cancel()
        if (!isFrozenForOpen && pressAnim.value <= 0.001f && glowAnim.value <= 0.001f) return
        isFrozenForOpen = false
        animateRelease()
    }

    fun onPressCancel() {
        autoUnfreezeJob?.cancel()
        isFrozenForOpen = false
        animateRelease()
    }

    private fun animateRelease() {
        val scale = timeScaleProvider()
        pressJob?.cancel()
        pressJob = scope.launch {
            pressAnim.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = 0.56f,
                    stiffness = effectiveLiquidStiffness(280f, scale),
                ),
            )
        }

        glowJob?.cancel()
        glowJob = scope.launch {
            glowAnim.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = 1f,
                    stiffness = effectiveLiquidStiffness(GLOW_RELEASE_STIFFNESS, scale),
                ),
            )
        }

        dissipationJob?.cancel()
        dissipationJob = scope.launch {
            dissipationAnim.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 1f,
                    stiffness = effectiveLiquidStiffness(GLOW_RELEASE_STIFFNESS, scale),
                ),
            )
        }
    }

    companion object {
        /** Critical spring `response = 0.10s` (`(2*pi/0.10)^2`). */
        private const val GLOW_ATTACK_STIFFNESS: Float = 3947.84f

        /** Critical spring `response = 0.40s` (`(2*pi/0.40)^2`). */
        private const val GLOW_RELEASE_STIFFNESS: Float = 246.74f
    }
}

@Composable
fun rememberLiquidMenuTriggerBloomState(): LiquidMenuTriggerBloomState {
    val scope = rememberCoroutineScope()
    val timeScale by rememberUpdatedState(LocalJellyTimeScale.current)
    return remember(scope) {
        LiquidMenuTriggerBloomState(
            scope = scope,
            timeScaleProvider = { timeScale },
        )
    }
}

/**
 * Resolved scale & alpha visuals for a [Modifier.liquidMenuTrigger] frame.
 */
@Immutable
internal data class LiquidMenuTriggerPressVisuals(
    val scale: Float,
    val alpha: Float,
)

/**
 * Pure, unit-testable press visual math supporting both lifted glass-button triggers
 * (`bloomLiftScale > 1f`, `pressedAlpha = 1f`) and borderless text-only triggers
 * (`drawBuiltInBloom = false`, subtle press-down scale `< 1f` and soft opacity dim).
 */
internal object LiquidMenuTriggerPressVisualsMath {
    const val MIN_PRESSED_SCALE: Float = 0.85f
    const val MAX_PRESSED_SCALE: Float = 1.35f
    const val MIN_PRESSED_ALPHA: Float = 0.20f

    fun resolve(
        pressProgress: Float,
        bloomLiftScale: Float,
        pressedAlpha: Float,
        hiddenByOverlay: Boolean,
    ): LiquidMenuTriggerPressVisuals {
        if (hiddenByOverlay) {
            return LiquidMenuTriggerPressVisuals(scale = 1f, alpha = 0f)
        }
        val safeProgress = if (pressProgress.isFinite()) pressProgress.coerceIn(0f, 1.15f) else 0f
        val safeScale = if (bloomLiftScale.isFinite()) {
            bloomLiftScale.coerceIn(MIN_PRESSED_SCALE, MAX_PRESSED_SCALE)
        } else {
            1f
        }
        val safeAlpha = if (pressedAlpha.isFinite()) {
            pressedAlpha.coerceIn(MIN_PRESSED_ALPHA, 1f)
        } else {
            1f
        }
        val unitProgress = safeProgress.coerceIn(0f, 1f)
        val scaleProgress = if (safeScale < 1f) unitProgress else safeProgress
        return LiquidMenuTriggerPressVisuals(
            scale = lerp(1f, safeScale, scaleProgress),
            alpha = lerp(1f, safeAlpha, unitProgress).coerceIn(0f, 1f),
        )
    }
}

/**
 * Attaches calibrated Liquid Menu press feedback, source-trigger handoff hiding, and quick-tap /
 * press-hold-open / press-drag-select interaction to any trigger composable (circular icon button,
 * unified toolbar capsule, row menu button, or borderless text Go-To trigger).
 *
 * Behavior:
 * - **Quick tap UP** (`< 380ms` within `touchSlop`): holds brief pressed settle and calls [onOpen].
 * - **Stationary hold**: reaching [LiquidMenuTriggerGesturePolicy.HOLD_AUTO_OPEN_DELAY_MS]
 *   (`280ms` non-scrollable) or [LiquidMenuTriggerGesturePolicy.SCROLLABLE_HOLD_AUTO_OPEN_DELAY_MS]
 *   (`320ms` inside scrollable lists) within `touchSlop` triggers haptic feedback and opens the
 *   menu while keeping the gesture alive. Lifting in place keeps the menu open; dragging onto a
 *   menu option enters continuous drag-select and commits on release.
 * - **Press + Drag**:
 *   - Non-scrollable (`isInScrollableContainer = false`): consumes down & early moves, opening
 *     immediately once pointer moves `>= 10.dp` in any direction and streaming root-space
 *     coordinates into [session] / [LocalLiquidMenuDragSession].
 *   - Scrollable (`isInScrollableContainer = true`): yields immediate drags (`< 110ms`) to parent
 *     list scroll; once held stationary for `>= 110ms`, dragging `>= 8.dp` claims the pointer,
 *     opens the menu immediately, and enters continuous drag-select.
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

    val directDragOpenPx = with(density) { LiquidMenuTriggerGesturePolicy.DIRECT_DRAG_OPEN_DP.dp.toPx() }
    val scrollableDragOpenPx = with(density) { LiquidMenuTriggerGesturePolicy.SCROLLABLE_DRAG_OPEN_DP.dp.toPx() }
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
            if (hiddenByOverlay) {
                // Avoid reading bloom Animatables while hidden so this node never invalidates
                // ancestor LiquidBackdrop sources during the 120Hz menu expansion animation.
                transformOrigin = TransformOrigin.Center
                scaleX = 1f
                scaleY = 1f
                alpha = 0f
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
        .pointerInput(enabled, isInScrollableContainer, directDragOpenPx, scrollableDragOpenPx) {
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

                // For non-scrollable triggers (Now Playing "...", Album top-right "[Share | ...]"),
                // consume ACTION_DOWN before Main pass so ancestor vertical-drag sheets never hijack
                // drags starting on this button.
                if (!currentInScrollable) {
                    down.consume()
                }

                resolvedBloomState.onPressDown(downLocal)

                var bloomHandled = false
                try {
                    var lastLocal = downLocal
                    var lastRoot = downRoot
                    var decision = TriggerGestureDecision.CANCEL

                    if (currentInScrollable) {
                        // Phase 1 (0..110ms): yield immediate drags to parent LazyColumn scroll.
                        val yieldResult = withTimeoutOrNull<TriggerGestureDecision>(
                            LiquidMenuTriggerGesturePolicy.SCROLLABLE_SCROLL_YIELD_MS,
                        ) {
                            var earlyOutcome = TriggerGestureDecision.CANCEL
                            while (true) {
                                val event = awaitPointerEvent(pass = PointerEventPass.Final)
                                val activePressed = event.changes.count { it.pressed }
                                val change = event.changes.firstOrNull { it.id == pointerId }
                                if (change == null || activePressed > 1) {
                                    earlyOutcome = TriggerGestureDecision.CANCEL
                                    break
                                }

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
                                    earlyOutcome = upDecision
                                    break
                                }

                                val moveDecision = LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                                    isInScrollableContainer = true,
                                    pastScrollYieldWindow = false,
                                    movedDistancePx = moved,
                                    touchSlopPx = touchSlop,
                                    isConsumed = change.isConsumed,
                                    directDragOpenPx = directDragOpenPx,
                                    scrollableDragOpenPx = scrollableDragOpenPx,
                                )
                                if (moveDecision == TriggerGestureDecision.CANCEL) {
                                    earlyOutcome = TriggerGestureDecision.CANCEL
                                    break
                                }
                            }
                            earlyOutcome
                        }

                        if (yieldResult != null) {
                            decision = yieldResult
                        } else {
                            // Phase 2 (110ms..320ms): claim pointer in Initial so LazyColumn cannot
                            // steal post-110ms drags; open on drag >= 8.dp, quick-tap UP, or
                            // stationary hold reaching SCROLLABLE_HOLD_AUTO_OPEN_DELAY_MS (320ms).
                            val remainingHoldMs = (
                                LiquidMenuTriggerGesturePolicy.resolveHoldAutoOpenDelayMs(isInScrollableContainer = true) -
                                    LiquidMenuTriggerGesturePolicy.SCROLLABLE_SCROLL_YIELD_MS
                                ).coerceAtLeast(1L)
                            val holdResult = withTimeoutOrNull<TriggerGestureDecision>(remainingHoldMs) {
                                var outcome = TriggerGestureDecision.CANCEL
                                while (true) {
                                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                    val activePressed = event.changes.count { it.pressed }
                                    val change = event.changes.firstOrNull { it.id == pointerId }
                                    if (change == null || activePressed > 1) {
                                        outcome = TriggerGestureDecision.CANCEL
                                        break
                                    }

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

                                    // Claim pointer in Initial so LazyColumn cannot steal post-110ms drag.
                                    change.consume()
                                    val moveDecision = LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                                        isInScrollableContainer = true,
                                        pastScrollYieldWindow = true,
                                        movedDistancePx = moved,
                                        touchSlopPx = touchSlop,
                                        isConsumed = false,
                                        directDragOpenPx = directDragOpenPx,
                                        scrollableDragOpenPx = scrollableDragOpenPx,
                                    )
                                    if (moveDecision == TriggerGestureDecision.DRAG_OPEN) {
                                        outcome = TriggerGestureDecision.DRAG_OPEN
                                        break
                                    }
                                }
                                outcome
                            }
                            decision = holdResult ?: LiquidMenuTriggerGesturePolicy.evaluateHoldTimeout(
                                movedDistancePx = LiquidMenuTapPolicy.rootDistance(lastRoot, downRoot),
                                touchSlopPx = touchSlop,
                                isConsumed = false,
                            )
                        }
                    } else {
                        // Non-scrollable trigger: open on quick-tap UP, drag >= 10.dp, or
                        // stationary hold reaching HOLD_AUTO_OPEN_DELAY_MS (280ms).
                        val holdDelayMs = LiquidMenuTriggerGesturePolicy.resolveHoldAutoOpenDelayMs(
                            isInScrollableContainer = false,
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

                                change.consume()
                                val moveDecision = LiquidMenuTriggerGesturePolicy.evaluatePointerMove(
                                    isInScrollableContainer = false,
                                    pastScrollYieldWindow = true,
                                    movedDistancePx = moved,
                                    touchSlopPx = touchSlop,
                                    isConsumed = false,
                                    directDragOpenPx = directDragOpenPx,
                                    scrollableDragOpenPx = scrollableDragOpenPx,
                                )
                                if (moveDecision == TriggerGestureDecision.DRAG_OPEN) {
                                    outcome = TriggerGestureDecision.DRAG_OPEN
                                    break
                                }
                            }
                            outcome
                        }
                        decision = holdResult ?: LiquidMenuTriggerGesturePolicy.evaluateHoldTimeout(
                            movedDistancePx = LiquidMenuTapPolicy.rootDistance(lastRoot, downRoot),
                            touchSlopPx = touchSlop,
                            isConsumed = false,
                        )
                    }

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

                        TriggerGestureDecision.HOLD_AUTO_OPEN,
                        TriggerGestureDecision.DRAG_OPEN,
                        -> {
                            val isHoldAutoOpen = decision == TriggerGestureDecision.HOLD_AUTO_OPEN
                            if (isHoldAutoOpen) {
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                            val anchorBounds = resolveAnchorBounds()
                            val buttonBounds = coordsHolder.currentBoundsInRoot()
                            val originInRoot = downRoot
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
                            var hasEnteredDragSelect = !isHoldAutoOpen
                            if (hasEnteredDragSelect) {
                                activeSession?.beginDrag(
                                    token = dragToken,
                                    originInRoot = originInRoot,
                                    initialPositionInRoot = holdAnchorRoot,
                                    movedBeyondThreshold = true,
                                    panelInitiated = false,
                                )
                            }
                            currentOnOpen(anchorBounds, coordsHolder.currentRootHeightPx())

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
        onOpenMenu: (anchorBoundsInRoot: Rect, rootHeightPx: Int) -> Unit,
    ) {
        val pointerConfigChanged = this.enabled != enabled ||
            this.isInScrollableContainer != isInScrollableContainer
        val placementConfigChanged = this.session != session ||
            this.anchorId != anchorId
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
        this.onOpenMenu = onOpenMenu

        if (placementConfigChanged) {
            invalidatePlacement()
        }
        if (semanticsChanged) {
            invalidateSemantics()
        }
        if (pointerConfigChanged) {
            pointerInputNode.resetPointerInputHandler()
        }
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

                var lastRoot = downRoot
                var lastConsumed = false
                val holdDelayMs = LiquidMenuTriggerGesturePolicy.resolveHoldAutoOpenDelayMs(
                    isInScrollableContainer = isInScrollableContainer,
                )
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
                            if (moved <= touchSlop) {
                                if (onTap != null) {
                                    change.consume()
                                    outcome = TriggerGestureDecision.QUICK_TAP_OPEN
                                } else {
                                    outcome = TriggerGestureDecision.CANCEL
                                }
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

                val decision = holdResult ?: LiquidMenuTriggerGesturePolicy.evaluateHoldTimeout(
                    movedDistancePx = LiquidMenuTapPolicy.rootDistance(lastRoot, downRoot),
                    touchSlopPx = touchSlop,
                    isConsumed = lastConsumed,
                )

                when (decision) {
                    TriggerGestureDecision.QUICK_TAP_OPEN -> {
                        onTap?.invoke()
                    }

                    TriggerGestureDecision.HOLD_AUTO_OPEN -> {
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

                        activeSession?.notifyTriggerOpening(
                            triggerToken = triggerToken,
                            anchorId = anchorId,
                            anchorBoundsInRoot = anchorBounds,
                            triggerButtonBoundsInRoot = anchorBounds,
                        )
                        onOpenMenu(anchorBounds, coordsHolder.currentRootHeightPx())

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
                                            triggerButtonBoundsInRoot = anchorBounds,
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
                        }
                    }

                    else -> Unit
                }
            }
        },
    )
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
): Modifier = composed {
    val density = LocalDensity.current
    val dragHysteresisPx = with(density) { 6.dp.toPx() }
    val currentEnabled by rememberUpdatedState(enabled)
    val currentVisible by rememberUpdatedState(isVisible)
    val currentOriginProvider by rememberUpdatedState(panelOriginInRootProvider)
    val currentCommitQuickTap by rememberUpdatedState(commitQuickTapViaSession)
    val currentAnchorBoundsProvider by rememberUpdatedState(anchorBoundsInRootProvider)
    val currentOnDismissAtAnchor by rememberUpdatedState(onDismissAtAnchor)

    this.pointerInput(session, dragHysteresisPx) {
        awaitEachGesture {
            val down = awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial,
            )
            val pointerId = down.id
            val downLocal = down.position

            // While collapsing (!isVisible), absorb any pointer touches on the shrinking droplet so
            // rows never accidentally fire mid-close and repeat taps cannot reopen the anchor.
            if (!currentVisible) {
                down.consume()
                session.extendReopenSuppression()
                try {
                    while (true) {
                        val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        change.consume()
                        if (!change.pressed) break
                    }
                } finally {
                    session.extendReopenSuppression()
                }
                return@awaitEachGesture
            }

            if (session.isDragging) return@awaitEachGesture

            val downRoot = currentOriginProvider() + downLocal
            val anchorBounds = currentAnchorBoundsProvider()
            val startedInAnchor = LiquidMenuTapPolicy.isPointInsideRect(downRoot, anchorBounds)

            // Reserve the small original trigger button rect strictly for tap-to-dismiss in Initial
            // pass so child row/tile `.clickable` modifiers underneath never fire on a repeat tap
            // of the original trigger position (e.g. Now Playing `...` over "分享歌词"), while
            // still allowing press+drag >= 6dp from that spot to scrub-select menu items seamlessly.
            if (startedInAnchor) {
                down.consume()
                val touchSlop = viewConfiguration.touchSlop
                val lifecycle = LiquidMenuPanelDragLifecycle(session)
                try {
                    while (true) {
                        val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        change.consume()
                        val rootPos = currentOriginProvider() + change.position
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
                                    isMenuReadyForScrub = session.isMenuReadyForScrub,
                                    hitTargetId = null,
                                    commitQuickTapViaSession = false,
                                    anchorSlopPx = touchSlop,
                                )
                                if (action == PanelQuickTapAction.DISMISS_AT_ANCHOR) {
                                    currentOnDismissAtAnchor?.invoke()
                                }
                            }
                            break
                        }

                        if (!lifecycle.hasClaimedDrag) {
                            if (
                                currentEnabled &&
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

            if (!currentEnabled) return@awaitEachGesture

            val lifecycle = LiquidMenuPanelDragLifecycle(session)
            lifecycle.previewHover(downRoot)

            try {
                while (true) {
                    val pass = if (lifecycle.hasClaimedDrag) PointerEventPass.Initial else PointerEventPass.Final
                    val event = awaitPointerEvent(pass = pass)
                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break

                    val rootPos = currentOriginProvider() + change.position

                    if (!change.pressed) {
                        if (lifecycle.hasClaimedDrag) {
                            change.consume()
                            lifecycle.finishDrag(rootPos)
                        } else if (!change.isConsumed) {
                            val hitId = session.targetRegistry?.hitTestInRoot(rootPos)?.id
                            val quickTapAction = LiquidMenuTapPolicy.evaluatePanelQuickTap(
                                downInRoot = downRoot,
                                upInRoot = rootPos,
                                anchorBoundsInRoot = currentAnchorBoundsProvider(),
                                isMenuReadyForScrub = session.isMenuReadyForScrub,
                                hitTargetId = hitId,
                                commitQuickTapViaSession = currentCommitQuickTap,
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
                                    currentOnDismissAtAnchor?.invoke()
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
    }
}

private class TriggerCoordsHolder {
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

/**
 * Calibrated translucent trigger glass bloom routed through [LiquidPressHighlightTuning.scaledAlpha].
 * Uses normal [BlendMode.SrcOver] and soft [BlendMode.Screen] passes (never stacked `BlendMode.Plus`)
 * with tight halo bounds so the `...` glyph stays 100% crisp and never collides with adjacent labels.
 */
private fun DrawScope.drawTriggerGlassBloom(
    shape: Shape,
    glowProgress: Float,
    dissipationProgress: Float,
    touchOffset: Offset,
    isDarkSurface: Boolean,
    tuning: LiquidPressHighlightTuning,
) {
    if (size.width <= 1f || size.height <= 1f) return
    val clampedGlow = glowProgress.coerceIn(0f, 1f)
    if (clampedGlow <= 0.004f) return

    val center = if (touchOffset != Offset.Unspecified &&
        touchOffset.x.isFinite() &&
        touchOffset.y.isFinite()
    ) {
        Offset(
            x = touchOffset.x.coerceIn(0f, size.width),
            y = touchOffset.y.coerceIn(0f, size.height),
        )
    } else {
        Offset(size.width * 0.5f, size.height * 0.5f)
    }

    val dissipation = dissipationProgress.coerceIn(0f, 1f)
    // Keep outer halo tight so track-row "..." never collides with adjacent duration text.
    val haloRadius = minOf(size.minDimension * 0.60f, 34.dp.toPx()).coerceAtLeast(16.dp.toPx()) *
        (1f + 0.55f * dissipation)
    val coreRadius = minOf(size.minDimension * 0.72f, 52.dp.toPx()).coerceAtLeast(18.dp.toPx()) *
        (1f + 1.50f * dissipation)

    val outerHaloAlpha = tuning.scaledAlpha(
        (if (isDarkSurface) BLOOM_HALO_DARK_ALPHA else BLOOM_HALO_LIGHT_ALPHA) * clampedGlow,
    )
    if (outerHaloAlpha > 0.002f) {
        drawCircle(
            brush = Brush.radialGradient(
                0.0f to Color.White.copy(alpha = outerHaloAlpha),
                0.60f to Color.White.copy(alpha = outerHaloAlpha * 0.35f),
                1.0f to Color.Transparent,
                center = center,
                radius = haloRadius,
            ),
            radius = haloRadius,
            center = center,
            blendMode = BlendMode.SrcOver,
        )
    }

    val outline = shape.createOutline(size, layoutDirection, this)
    fun DrawScope.drawClippedBloom() {
        // 1. Subtle translucent surface lift
        val liftAlpha = tuning.scaledAlpha(
            (if (isDarkSurface) BLOOM_LIFT_DARK_ALPHA else BLOOM_LIFT_LIGHT_ALPHA) * clampedGlow,
        )
        if (liftAlpha > 0.002f) {
            drawRect(
                color = Color.White.copy(alpha = liftAlpha),
                blendMode = BlendMode.SrcOver,
            )
        }

        // 2. Soft touch-centered radial glass diffusion (Screen prevents whiteout over glyphs)
        val coreAlpha = tuning.scaledAlpha(
            (if (isDarkSurface) BLOOM_CORE_DARK_ALPHA else BLOOM_CORE_LIGHT_ALPHA) * clampedGlow,
        )
        if (coreAlpha > 0.002f) {
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to Color.White.copy(alpha = coreAlpha),
                    0.48f to Color(0xFFEAF3FF).copy(alpha = coreAlpha * 0.42f),
                    1.0f to Color.Transparent,
                    center = center,
                    radius = coreRadius,
                ),
                radius = coreRadius,
                center = center,
                blendMode = BlendMode.Screen,
            )
        }

        // 3. Refined specular perimeter rim glint
        val rimAlpha = tuning.scaledAlpha(
            (if (isDarkSurface) BLOOM_RIM_DARK_ALPHA else BLOOM_RIM_LIGHT_ALPHA) * clampedGlow,
        )
        if (rimAlpha > 0.002f) {
            drawOutline(
                outline = outline,
                color = Color.White.copy(alpha = rimAlpha),
                style = Stroke(width = 0.9.dp.toPx()),
                blendMode = BlendMode.Screen,
            )
        }
    }

    when (outline) {
        is Outline.Rectangle -> {
            clipRect(
                left = outline.rect.left,
                top = outline.rect.top,
                right = outline.rect.right,
                bottom = outline.rect.bottom,
            ) {
                drawClippedBloom()
            }
        }

        else -> {
            val path = (ReusableBloomClipPath.get() ?: Path()).apply {
                rewind()
                addOutline(outline)
            }
            clipPath(path) {
                drawClippedBloom()
            }
        }
    }
}

private const val TAP_BLOOM_HOLD_MS: Long = 70L
internal const val BLOOM_HALO_DARK_ALPHA: Float = 0.05f
internal const val BLOOM_HALO_LIGHT_ALPHA: Float = 0.04f
internal const val BLOOM_LIFT_DARK_ALPHA: Float = 0.06f
internal const val BLOOM_LIFT_LIGHT_ALPHA: Float = 0.05f
internal const val BLOOM_CORE_DARK_ALPHA: Float = 0.20f
internal const val BLOOM_CORE_LIGHT_ALPHA: Float = 0.16f
internal const val BLOOM_RIM_DARK_ALPHA: Float = 0.24f
internal const val BLOOM_RIM_LIGHT_ALPHA: Float = 0.24f
