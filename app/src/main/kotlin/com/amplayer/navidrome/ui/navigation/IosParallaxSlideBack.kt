package com.amplayer.navidrome.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.SpringSpec
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import ui.feice.mochi.navigation.LocalMochiPredictiveBack

internal const val SLIDE_BACK_PARALLAX_FACTOR: Float = 0.24f
internal const val SLIDE_BACK_MAX_UNDERLAY_SCRIM_ALPHA: Float = 0.16f
internal const val SLIDE_BACK_HORIZONTAL_ANGLE_RATIO: Float = 1.2f
internal const val SLIDE_BACK_COMMIT_DISTANCE_THRESHOLD: Float = 0.38f
internal val SLIDE_BACK_COMMIT_VELOCITY_DP_PER_SEC = 280.dp
internal val SLIDE_BACK_CANCEL_VELOCITY_DP_PER_SEC = 280.dp

/**
 * Optional configuration for nested [IosParallaxNavHost] instances that retain a root route
 * underneath pushed children, expose draw-phase slide-cover progress to hoisted shared chrome,
 * and support interactive full-screen right-swipe + system predictive back on the same layers.
 */
@Immutable
data class IosParallaxSlideConfig<T>(
    val retainKey: Any? = null,
    val retainState: T? = null,
    val onTransitioningChanged: ((Boolean) -> Unit)? = null,
    val onSlideCoverProviderReady: (((() -> Float)?) -> Unit)? = null,
    val enableInteractiveSlideBack: Boolean = false,
    val enablePredictiveBack: Boolean = enableInteractiveSlideBack,
    val onInteractiveSlideBackPop: (() -> Unit)? = null,
)

/**
 * Draw-phase state for interactive horizontal slide-back (both full-screen right-swipe and system
 * predictive back). Updates [liveDragFraction] synchronously during pointer drag and hands off
 * the exact progress + release velocity into [IosNavTransitionState] on commit for C0 continuity.
 */
@Stable
internal class IosInteractiveSlideBackState {
    internal data class CommitSeed(
        val startProgress: Float,
        val initialVelocity: Float,
    )

    var isActive: Boolean by mutableStateOf(false)
        private set

    var isDragging: Boolean by mutableStateOf(false)
        private set

    var isPredictiveBack: Boolean by mutableStateOf(false)
        private set

    var liveDragFraction: Float by mutableFloatStateOf(0f)
        private set

    var dragAnim: Animatable<Float, AnimationVector1D> by mutableStateOf(Animatable(0f))
        private set

    val currentDragFraction: Float
        get() = (if (isDragging) liveDragFraction else dragAnim.value).coerceIn(0f, 1f)

    private var gestureEpoch: Int = 0
    private var cancelJob: Job? = null
    private var pendingCommitSeed: CommitSeed? = null

    private fun resetDragAnimIfNeeded() {
        if (dragAnim.value != 0f || dragAnim.isRunning) {
            dragAnim = Animatable(0f)
        }
    }

    fun latchCommit(startProgress: Float, initialVelocity: Float = 0f) {
        val safeProgress = if (startProgress.isFinite()) startProgress.coerceIn(0f, 1f) else 0f
        val safeVelocity = if (initialVelocity.isFinite()) initialVelocity.coerceAtLeast(0f) else 0f
        pendingCommitSeed = CommitSeed(startProgress = safeProgress, initialVelocity = safeVelocity)
    }

    fun consumeCommitSeed(): CommitSeed? {
        val seed = pendingCommitSeed
        pendingCommitSeed = null
        return seed
    }

    fun clearPendingCommitSeed() {
        pendingCommitSeed = null
    }

    fun beginDrag(predictive: Boolean): Int {
        gestureEpoch += 1
        cancelJob?.cancel()
        cancelJob = null
        val resumeFrom = if (isActive) currentDragFraction else 0f
        resetDragAnimIfNeeded()
        liveDragFraction = resumeFrom
        isDragging = true
        isPredictiveBack = predictive
        isActive = true
        return gestureEpoch
    }

    fun updateDrag(epoch: Int, fraction: Float) {
        if (gestureEpoch != epoch || !isDragging) return
        liveDragFraction = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    }

    private fun resetActiveState() {
        cancelJob?.cancel()
        cancelJob = null
        resetDragAnimIfNeeded()
        isDragging = false
        isPredictiveBack = false
        isActive = false
        liveDragFraction = 0f
    }

    fun finishCommit(epoch: Int) {
        if (gestureEpoch == epoch) resetActiveState()
    }

    fun scheduleCancel(
        scope: CoroutineScope,
        epoch: Int,
        initialVelocity: Float,
        springSpec: SpringSpec<Float>,
    ) {
        if (gestureEpoch != epoch) return
        cancelJob?.cancel()
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            cancelWithSpring(epoch = epoch, initialVelocity = initialVelocity, springSpec = springSpec)
        }
        cancelJob = job
        job.invokeOnCompletion { if (cancelJob === job) cancelJob = null }
    }

    suspend fun cancelWithSpring(
        epoch: Int,
        initialVelocity: Float,
        springSpec: SpringSpec<Float>,
    ) {
        if (gestureEpoch != epoch) return
        val anim = dragAnim
        val start = if (isDragging) liveDragFraction else anim.value
        val safeStart = if (start.isFinite()) start.coerceIn(0f, 1f) else 0f
        val safeVel = if (initialVelocity.isFinite()) initialVelocity else 0f
        anim.snapTo(safeStart)
        if (gestureEpoch != epoch) return
        isDragging = false
        isPredictiveBack = false
        if (safeStart > 0.001f) {
            anim.animateTo(targetValue = 0f, animationSpec = springSpec, initialVelocity = safeVel)
        }
        if (gestureEpoch == epoch) {
            anim.snapTo(0f)
            isActive = false
            liveDragFraction = 0f
        }
    }

    fun clearImmediately() {
        gestureEpoch += 1
        resetActiveState()
    }
}

/**
 * Computes continuous `0f..1f` cover progress of any pushed child above [retainKey]:
 * `0f` = settled on retained root, `p` during PUSH, `1f - p` during POP, `1f` settled on child,
 * and `1f - interactiveDragFraction` while interactively swiping/predictively backing toward root.
 */
internal fun computeIosParallaxSlideCover(
    retainKey: Any?,
    activeKey: Any,
    outgoingKey: Any?,
    mode: NavTransitionMode,
    isTransitioning: Boolean,
    transitionProgress: Float,
    isInteractiveSlideBackActive: Boolean,
    interactiveDragFraction: Float,
): Float {
    if (retainKey == null) return 0f
    if (isInteractiveSlideBackActive && !isTransitioning && activeKey != retainKey) {
        val d = if (interactiveDragFraction.isFinite()) interactiveDragFraction.coerceIn(0f, 1f) else 0f
        return (1f - d).coerceIn(0f, 1f)
    }
    if (isTransitioning) {
        val p = if (transitionProgress.isFinite()) transitionProgress.coerceIn(0f, 1f) else 1f
        return when (mode) {
            NavTransitionMode.PUSH -> when {
                activeKey != retainKey && outgoingKey == retainKey -> p
                activeKey != retainKey -> 1f
                else -> 0f
            }
            NavTransitionMode.POP -> when {
                activeKey == retainKey && outgoingKey != null && outgoingKey != retainKey -> (1f - p).coerceIn(0f, 1f)
                activeKey != retainKey -> 1f
                else -> 0f
            }
            else -> if (activeKey == retainKey) 0f else 1f
        }
    }
    return if (activeKey == retainKey) 0f else 1f
}

internal fun shouldCommitInteractiveSlideBack(
    dragFraction: Float,
    velocityPxPerSec: Float,
    commitVelocityThresholdPxPerSec: Float,
    cancelVelocityThresholdPxPerSec: Float,
    distanceThreshold: Float = SLIDE_BACK_COMMIT_DISTANCE_THRESHOLD,
): Boolean {
    if (!dragFraction.isFinite() || dragFraction <= 0.001f) return false
    val safeVel = if (velocityPxPerSec.isFinite()) velocityPxPerSec else 0f
    if (safeVel <= -cancelVelocityThresholdPxPerSec) return false
    return dragFraction >= distanceThreshold || safeVel >= commitVelocityThresholdPxPerSec
}

internal fun computeInteractiveSlideTopTranslationX(widthPx: Float, dragFraction: Float): Float {
    val w = if (widthPx.isFinite()) widthPx.coerceAtLeast(0f) else 0f
    val d = if (dragFraction.isFinite()) dragFraction.coerceIn(0f, 1f) else 0f
    return w * d
}

internal fun computeInteractiveSlideUnderlayTranslationX(widthPx: Float, dragFraction: Float): Float {
    val w = if (widthPx.isFinite()) widthPx.coerceAtLeast(0f) else 0f
    val d = if (dragFraction.isFinite()) dragFraction.coerceIn(0f, 1f) else 0f
    return -(w * SLIDE_BACK_PARALLAX_FACTOR) * (1f - d)
}

internal fun computeInteractiveSlideUnderlayScrimAlpha(dragFraction: Float): Float {
    val d = if (dragFraction.isFinite()) dragFraction.coerceIn(0f, 1f) else 0f
    return ((1f - d) * SLIDE_BACK_MAX_UNDERLAY_SCRIM_ALPHA).coerceIn(0f, SLIDE_BACK_MAX_UNDERLAY_SCRIM_ALPHA)
}

internal fun computeInteractiveSlideEdgeShadowAlpha(dragFraction: Float): Float {
    val d = if (dragFraction.isFinite()) dragFraction.coerceIn(0f, 1f) else 0f
    return (1f - d).coerceIn(0f, 1f)
}

/**
 * Skips the 1-frame POP defer when returning to a retained root that is already composed in the
 * tree, giving 0ms POP latency while preserving the 2-frame PUSH settle wait for new destinations.
 */
internal fun shouldDeferFirstFrameForRetainedPop(
    mode: NavTransitionMode,
    startProgress: Float,
    retainKey: Any?,
    activeKey: Any,
): Boolean {
    if (mode == NavTransitionMode.POP && retainKey != null && activeKey == retainKey) {
        return false
    }
    return shouldDeferFirstFrameForPush(mode = mode, startProgress = startProgress)
}

internal suspend fun PointerInputScope.detectInteractiveSlideBackGesture(
    slideBackState: IosInteractiveSlideBackState,
    scope: CoroutineScope,
    canStart: () -> Boolean,
    cancelSpringSpec: () -> SpringSpec<Float>,
    onCommitPop: () -> Unit,
    leftEdgeExclusionPx: () -> Float = { 0f },
) {
    val tracker = VelocityTracker()
    val commitVelocityPxPerSec = SLIDE_BACK_COMMIT_VELOCITY_DP_PER_SEC.toPx()
    val cancelVelocityPxPerSec = SLIDE_BACK_CANCEL_VELOCITY_DP_PER_SEC.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
        if (!canStart()) return@awaitEachGesture
        val exclusionPx = leftEdgeExclusionPx()
        if (exclusionPx > 0f && down.position.x < exclusionPx) return@awaitEachGesture
        val slop = viewConfiguration.touchSlop
        val widthPx = size.width.toFloat().coerceAtLeast(1f)
        tracker.resetTracking()
        tracker.addPosition(down.uptimeMillis, down.position)
        var dx = 0f
        var dy = 0f
        var claimed = false
        var epoch = 0
        var baseFraction = 0f
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                if (!claimed) {
                    if (change.isConsumed || !canStart()) return@awaitEachGesture
                    dx += change.position.x - change.previousPosition.x
                    dy += change.position.y - change.previousPosition.y
                    if (abs(dy) > slop && abs(dy) >= abs(dx)) return@awaitEachGesture
                    if (dx < -slop) return@awaitEachGesture
                    if (dx > slop && dx > abs(dy) * SLIDE_BACK_HORIZONTAL_ANGLE_RATIO) {
                        change.consume()
                        claimed = true
                        epoch = slideBackState.beginDrag(predictive = false)
                        baseFraction = slideBackState.currentDragFraction
                        dx = 0f
                        dy = 0f
                        tracker.resetTracking()
                        tracker.addPointerInputChange(change)
                    }
                } else {
                    tracker.addPointerInputChange(change)
                    change.consume()
                    dx += change.position.x - change.previousPosition.x
                    val nextFraction = (baseFraction + dx.coerceAtLeast(0f) / widthPx).coerceIn(0f, 1f)
                    slideBackState.updateDrag(epoch = epoch, fraction = nextFraction)
                }
            }
            if (!claimed) return@awaitEachGesture
            val velocityPxPerSec = tracker.calculateVelocity().x
            val finalFraction = slideBackState.currentDragFraction
            val velocityFractionPerSec = velocityPxPerSec / widthPx
            val commit = canStart() && shouldCommitInteractiveSlideBack(
                dragFraction = finalFraction,
                velocityPxPerSec = velocityPxPerSec,
                commitVelocityThresholdPxPerSec = commitVelocityPxPerSec,
                cancelVelocityThresholdPxPerSec = cancelVelocityPxPerSec,
            )
            if (commit) {
                slideBackState.latchCommit(
                    startProgress = finalFraction,
                    initialVelocity = velocityFractionPerSec.coerceAtLeast(0f),
                )
                slideBackState.finishCommit(epoch)
                onCommitPop()
            } else {
                slideBackState.scheduleCancel(
                    scope = scope,
                    epoch = epoch,
                    initialVelocity = velocityFractionPerSec,
                    springSpec = cancelSpringSpec(),
                )
            }
        } catch (e: CancellationException) {
            if (claimed) {
                slideBackState.scheduleCancel(
                    scope = scope,
                    epoch = epoch,
                    initialVelocity = 0f,
                    springSpec = cancelSpringSpec(),
                )
            }
            throw e
        }
    }
}

internal fun shouldUseIosParallaxPredictiveBackHandler(
    enabled: Boolean,
    predictiveBackEnabled: Boolean,
    reduceMotion: Boolean,
): Boolean = enabled && predictiveBackEnabled && !reduceMotion

internal fun shouldUseIosParallaxPlainBackHandler(
    enabled: Boolean,
    predictiveBackEnabled: Boolean,
    reduceMotion: Boolean,
): Boolean = enabled && !shouldUseIosParallaxPredictiveBackHandler(enabled, predictiveBackEnabled, reduceMotion)

internal suspend fun handleIosParallaxPredictiveBackEvents(
    events: Flow<Float>,
    reduceMotion: Boolean,
    slideBackState: IosInteractiveSlideBackState,
    cancelScope: CoroutineScope,
    cancelSpringSpec: () -> SpringSpec<Float>,
    onCommitPop: () -> Unit,
) {
    var epoch = -1
    var maxProgress = 0f
    try {
        events.collect { rawProgress ->
            val p = if (rawProgress.isFinite()) rawProgress.coerceIn(0f, 1f) else 0f
            maxProgress = maxOf(maxProgress, p)
            if (!reduceMotion) {
                if (epoch < 0) epoch = slideBackState.beginDrag(predictive = true)
                slideBackState.updateDrag(epoch = epoch, fraction = p)
            }
        }
        if (epoch >= 0) {
            val finalFraction = slideBackState.currentDragFraction
            if (maxProgress > 0.001f && finalFraction > 0.001f) {
                slideBackState.latchCommit(startProgress = finalFraction, initialVelocity = 0f)
            } else {
                slideBackState.clearPendingCommitSeed()
            }
            slideBackState.finishCommit(epoch)
        } else {
            slideBackState.clearPendingCommitSeed()
            slideBackState.clearImmediately()
        }
        onCommitPop()
    } catch (e: CancellationException) {
        if (epoch >= 0) {
            slideBackState.scheduleCancel(cancelScope, epoch, initialVelocity = 0f, springSpec = cancelSpringSpec())
        }
        throw e
    }
}

@Composable
internal fun rememberIosParallaxFullSwipeModifier(
    enabled: Boolean,
    canStart: Boolean,
    slideBackState: IosInteractiveSlideBackState,
    scope: CoroutineScope,
    cancelSpringSpec: () -> SpringSpec<Float>,
    onCommitPop: () -> Unit,
): Modifier {
    if (!enabled) return Modifier
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val currentCanStart by rememberUpdatedState(canStart)
    val currentCancelSpring by rememberUpdatedState(cancelSpringSpec)
    val currentOnCommitPop by rememberUpdatedState(onCommitPop)
    val currentLeftExclusionPx by rememberUpdatedState(
        WindowInsets.systemGestures.getLeft(density, layoutDirection).toFloat(),
    )
    return Modifier.pointerInput(slideBackState) {
        detectInteractiveSlideBackGesture(
            slideBackState = slideBackState,
            scope = scope,
            canStart = { currentCanStart },
            cancelSpringSpec = { currentCancelSpring() },
            onCommitPop = { currentOnCommitPop() },
            leftEdgeExclusionPx = { currentLeftExclusionPx },
        )
    }
}

@Composable
internal fun IosParallaxPredictiveSlideBackHandler(
    enabled: Boolean,
    reduceMotion: Boolean,
    slideBackState: IosInteractiveSlideBackState,
    cancelSpringSpec: () -> SpringSpec<Float>,
    onCommitPop: () -> Unit,
    predictiveBackEnabled: Boolean = LocalMochiPredictiveBack.current,
) {
    val scope = rememberCoroutineScope()
    val currentReduceMotion by rememberUpdatedState(reduceMotion)
    val currentCancelSpringSpec by rememberUpdatedState(cancelSpringSpec)
    val currentOnCommitPop by rememberUpdatedState(onCommitPop)
    val usePredictive = shouldUseIosParallaxPredictiveBackHandler(enabled, predictiveBackEnabled, reduceMotion)
    val usePlainBack = shouldUseIosParallaxPlainBackHandler(enabled, predictiveBackEnabled, reduceMotion)

    LaunchedEffect(enabled, usePredictive) {
        if ((!enabled || !usePredictive) && slideBackState.isPredictiveBack) {
            slideBackState.clearImmediately()
        }
    }

    BackHandler(enabled = usePlainBack) {
        slideBackState.clearPendingCommitSeed()
        slideBackState.clearImmediately()
        currentOnCommitPop()
    }

    PredictiveBackHandler(enabled = usePredictive) { events ->
        handleIosParallaxPredictiveBackEvents(
            events = events.map { it.progress },
            reduceMotion = currentReduceMotion,
            slideBackState = slideBackState,
            cancelScope = scope,
            cancelSpringSpec = { currentCancelSpringSpec() },
            onCommitPop = { currentOnCommitPop() },
        )
    }
}
