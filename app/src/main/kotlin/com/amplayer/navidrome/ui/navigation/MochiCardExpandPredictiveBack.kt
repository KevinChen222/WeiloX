package com.amplayer.navidrome.ui.navigation

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import ui.feice.mochi.anim.MochiSprings
import ui.feice.mochi.navigation.MochiNavSpec
import ui.feice.mochi.navigation.MochiScreenCorners

/** Bundled Mochi wide-card expand hooks passed into [IosParallaxNavHost]. */
@Immutable
data class MochiCardExpandHostConfig<T>(
    val resolveSource: (outgoing: T, incoming: T, isForward: Boolean) -> MochiCardExpandSourceHostGeometry?,
    val predictiveBackState: MochiCardPredictiveBackState<T>? = null,
    val flightMemory: MochiCardExpandFlightMemory? = null,
)

/**
 * Flight memory bridging mid-flight reversals and predictive-back release seeds into
 * [NavTransitionMode.MOCHI_CARD_COLLAPSE] for C0 continuity.
 */
@Stable
class MochiCardExpandFlightMemory {
    data class PredictiveCommitSeed(
        val key: MochiCardExpandKey,
        val back: Float,
        val backEdge: Int,
        val backDy: Float,
    )

    var fadeClosing: Boolean by mutableStateOf(false)
    var fadeFromCover: Float by mutableFloatStateOf(0f)
    var fadeFromCard: Float by mutableFloatStateOf(0f)
    var fadeFromOccluder: Float by mutableFloatStateOf(0f)
    var turnProgressVelocity: Float = 0f
    var turnMoveVelocity: Float = 0f
    var pendingCommitSeed: PredictiveCommitSeed? = null

    fun latchCommitSeed(seed: PredictiveCommitSeed) {
        pendingCommitSeed = seed
    }

    fun consumeCommitSeed(key: MochiCardExpandKey): PredictiveCommitSeed? {
        val current = pendingCommitSeed
        pendingCommitSeed = null
        return if (current != null && current.key == key) current else null
    }

    fun clearCommitSeed() {
        pendingCommitSeed = null
    }

    fun resetFadeForFreshOpen() {
        fadeClosing = false
        fadeFromCover = 0f
        fadeFromCard = 0f
        fadeFromOccluder = 0f
    }

    fun latchFadeTurn(
        closing: Boolean,
        currentCover: Float,
        currentCard: Float,
        currentOccluder: Float,
    ) {
        fadeClosing = closing
        fadeFromCover = currentCover.coerceIn(0f, 1f)
        fadeFromCard = currentCard.coerceIn(0f, 1f)
        fadeFromOccluder = currentOccluder.coerceIn(0f, 1f)
    }
}

/**
 * Gesture-scoped predictive back state for Mochi vertical-list card-expand routes.
 * Mirrors Mochi's `gestureRect` (`backScale = 0.86`, `±3%` horizontal drift, `4%` clamped vertical
 * follow) while keeping the underlying list stationary and smoothly brightening on drag.
 */
@Stable
class MochiCardPredictiveBackState<T> {
    var isActive: Boolean by mutableStateOf(false)
    var isDragging: Boolean by mutableStateOf(false)
    var previewUnderlayState: T? by mutableStateOf(null)
    var activeKey: MochiCardExpandKey? by mutableStateOf(null)
    var backAnim: Animatable<Float, AnimationVector1D> by mutableStateOf(Animatable(0f))
        private set
    var liveBackProgress: Float by mutableFloatStateOf(0f)
        private set
    var swipeEdge: Int by mutableIntStateOf(0)
    var dragOffsetYPx: Float by mutableFloatStateOf(0f)

    val currentBackProgress: Float
        get() = (if (isDragging) liveBackProgress else backAnim.value).coerceIn(0f, 1f)

    private var epoch: Int = 0
    private var cancelJob: Job? = null

    private fun resetAnim() {
        if (backAnim.value != 0f || backAnim.isRunning) {
            backAnim = Animatable(0f)
        }
    }

    fun beginGesture(underlayState: T, key: MochiCardExpandKey): Int {
        epoch += 1
        cancelJob?.cancel()
        cancelJob = null
        resetAnim()
        liveBackProgress = 0f
        swipeEdge = 0
        dragOffsetYPx = 0f
        isDragging = true
        isActive = true
        previewUnderlayState = underlayState
        activeKey = key
        return epoch
    }

    fun updateGesture(progress: Float, swipeEdge: Int, dragOffsetYPx: Float) {
        this.swipeEdge = swipeEdge
        this.dragOffsetYPx = dragOffsetYPx
        this.liveBackProgress = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    }

    fun finishCommit(gestureEpoch: Int) {
        if (epoch == gestureEpoch) {
            cancelJob?.cancel()
            cancelJob = null
            resetAnim()
            isDragging = false
            isActive = false
            previewUnderlayState = null
            activeKey = null
            liveBackProgress = 0f
            dragOffsetYPx = 0f
        }
    }

    fun scheduleCancel(
        scope: CoroutineScope,
        gestureEpoch: Int,
        cancelSpec: AnimationSpec<Float>,
    ) {
        if (epoch != gestureEpoch) return
        cancelJob?.cancel()
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (epoch != gestureEpoch) return@launch
            val anim = backAnim
            anim.snapTo(currentBackProgress)
            if (epoch != gestureEpoch) return@launch
            isDragging = false
            anim.animateTo(targetValue = 0f, animationSpec = cancelSpec)
            if (epoch == gestureEpoch) {
                anim.snapTo(0f)
                isActive = false
                previewUnderlayState = null
                activeKey = null
                liveBackProgress = 0f
                dragOffsetYPx = 0f
            }
        }
        cancelJob = job
        job.invokeOnCompletion { if (cancelJob === job) cancelJob = null }
    }

    fun clearImmediately() {
        epoch += 1
        cancelJob?.cancel()
        cancelJob = null
        resetAnim()
        isDragging = false
        isActive = false
        previewUnderlayState = null
        activeKey = null
        liveBackProgress = 0f
        dragOffsetYPx = 0f
    }
}

internal fun computeMochiPredictiveCardFrame(
    backProgress: Float,
    swipeEdge: Int,
    dragOffsetYPx: Float,
    hostSize: Size,
    screenCorners: MochiScreenCorners,
    predictiveFallbackCornerPx: Float,
    isDarkTheme: Boolean,
    spec: MochiNavSpec,
): MochiCardExpandFrame = MochiCardExpandMath.computeFrame(
    progress = 1f,
    move = 1f,
    fadeClock = 1f,
    fadeClosing = false,
    fadeFromCover = 0f,
    fadeFromCard = 0f,
    fadeFromOccluder = 0f,
    back = backProgress,
    backEdge = swipeEdge,
    backDy = dragOffsetYPx,
    dissolveAlpha = 1f,
    hostSize = hostSize,
    sourceRect = null,
    sourceCornerPx = 0f,
    sourceColor = Color.Transparent,
    destinationBgColor = Color.Transparent,
    screenCorners = screenCorners,
    predictiveFallbackCornerPx = predictiveFallbackCornerPx,
    isDarkTheme = isDarkTheme,
    spec = spec,
)

/**
 * Shared dual-spring Mochi card-expand flight driver reused by [IosParallaxNavHost] and
 * Layer-1.5 `Library -> Downloads` expansion.
 */
@Stable
internal class MochiCardExpandDriverState(
    val flightMemory: MochiCardExpandFlightMemory,
) {
    val progress: Animatable<Float, AnimationVector1D> = Animatable(1f)
    val move: Animatable<Float, AnimationVector1D> = Animatable(1f)
    val fade: Animatable<Float, AnimationVector1D> = Animatable(1f)
    val back: Animatable<Float, AnimationVector1D> = Animatable(0f)
    var animatedVersion: Int by mutableIntStateOf(0)
    var pendingStartProgress: Float by mutableFloatStateOf(1f)
    var pendingStartMove: Float by mutableFloatStateOf(1f)
    var pendingStartFade: Float by mutableFloatStateOf(1f)
    var pendingStartBack: Float by mutableFloatStateOf(0f)
    var activeBackEdge: Int by mutableIntStateOf(0)
    var activeBackDy: Float by mutableFloatStateOf(0f)

    fun readProgress(version: Int): Float =
        if (animatedVersion == version) progress.value else pendingStartProgress

    fun readMove(version: Int): Float =
        if (animatedVersion == version) move.value else pendingStartMove

    fun readFade(version: Int): Float =
        (if (animatedVersion == version) fade.value else pendingStartFade).coerceIn(0f, 1f)

    fun readBack(version: Int): Float =
        (if (animatedVersion == version) back.value else pendingStartBack).coerceIn(0f, 1f)

    fun computeFrame(
        version: Int,
        hostSize: Size,
        source: MochiCardExpandSourceHostGeometry?,
        sourceCornerPx: Float,
        sourceColor: Color,
        destinationBgColor: Color,
        screenCorners: MochiScreenCorners,
        predictiveFallbackCornerPx: Float,
        isDarkTheme: Boolean,
        spec: MochiNavSpec,
        dissolveAlpha: Float = 1f,
        hasActiveSharedFlight: Boolean = true,
    ): MochiCardExpandFrame = MochiCardExpandMath.computeFrame(
        progress = readProgress(version),
        move = readMove(version),
        fadeClock = readFade(version),
        fadeClosing = flightMemory.fadeClosing,
        fadeFromCover = flightMemory.fadeFromCover,
        fadeFromCard = flightMemory.fadeFromCard,
        fadeFromOccluder = flightMemory.fadeFromOccluder,
        back = readBack(version),
        backEdge = activeBackEdge,
        backDy = activeBackDy,
        dissolveAlpha = dissolveAlpha,
        hostSize = hostSize,
        sourceRect = source?.rowRectInHost,
        sourceCornerPx = sourceCornerPx,
        sourceColor = sourceColor,
        destinationBgColor = destinationBgColor,
        screenCorners = screenCorners,
        predictiveFallbackCornerPx = predictiveFallbackCornerPx,
        isDarkTheme = isDarkTheme,
        spec = spec,
        hasActiveSharedFlight = hasActiveSharedFlight,
    )

    fun prepareStart(
        isClosing: Boolean,
        isReversal: Boolean,
        curP: Float,
        curM: Float,
        curF: Float,
        curB: Float,
        reversalSampleFrame: MochiCardExpandFrame?,
        sourceKey: MochiCardExpandKey,
    ) {
        if (isReversal && reversalSampleFrame != null) {
            flightMemory.latchFadeTurn(
                closing = isClosing,
                currentCover = reversalSampleFrame.coverAlpha,
                currentCard = reversalSampleFrame.wideCardAlpha,
                currentOccluder = reversalSampleFrame.occluderAlpha,
            )
            pendingStartProgress = curP
            pendingStartMove = curM
            pendingStartFade = 0f
            pendingStartBack = curB
        } else if (isClosing) {
            val seed = flightMemory.consumeCommitSeed(sourceKey)
            flightMemory.latchFadeTurn(
                closing = true,
                currentCover = 0f,
                currentCard = 0f,
                currentOccluder = 0f,
            )
            flightMemory.turnProgressVelocity = 0f
            flightMemory.turnMoveVelocity = 0f
            pendingStartProgress = 1f
            pendingStartMove = 1f
            pendingStartFade = 0f
            pendingStartBack = seed?.back ?: 0f
            activeBackEdge = seed?.backEdge ?: 0
            activeBackDy = seed?.backDy ?: 0f
        } else {
            flightMemory.clearCommitSeed()
            flightMemory.resetFadeForFreshOpen()
            flightMemory.turnProgressVelocity = 0f
            flightMemory.turnMoveVelocity = 0f
            pendingStartProgress = 0f
            pendingStartMove = 0f
            pendingStartFade = 1f
            pendingStartBack = 0f
            activeBackEdge = 0
            activeBackDy = 0f
        }
    }

    suspend fun runFlight(
        version: Int,
        isClosing: Boolean,
        wasExactReversal: Boolean,
        slowMotionFactor: Float,
        framePeriodNanos: Long,
    ) {
        val targetVal = if (isClosing) 0f else 1f
        val startP = pendingStartProgress
        val startM = pendingStartMove
        val startF = pendingStartFade
        val startB = pendingStartBack
        val velP = flightMemory.turnProgressVelocity
        val velM = flightMemory.turnMoveVelocity
        progress.snapTo(startP)
        move.snapTo(startM)
        fade.snapTo(startF)
        back.snapTo(startB)
        animatedVersion = version
        if (!isClosing && startP <= 0.001f && startB <= 0.001f && !wasExactReversal) {
            awaitMochiCardFrameSettle(framePeriodNanos)
        }
        val sizeSpec = MochiCardExpandMath.sizeSpringSpec(slowMotionFactor)
        val moveSpec = MochiCardExpandMath.moveSpringSpec(slowMotionFactor)
        val fadeSpec = MochiCardExpandMath.fadeClockSpec(slowMotionFactor)
        coroutineScope {
            val sizeJob = launch {
                progress.animateMochiSteady(targetVal, sizeSpec, velP, framePeriodNanos) {
                    flightMemory.turnProgressVelocity = it
                }
            }
            val moveJob = launch {
                move.animateMochiSteady(targetVal, moveSpec, velM, framePeriodNanos) {
                    flightMemory.turnMoveVelocity = it
                }
            }
            val fadeJob = if (startF < 0.999f) {
                launch { fade.animateTo(1f, animationSpec = fadeSpec) }
            } else {
                null
            }
            val backJob = if (startB > 0.001f) {
                launch { back.animateTo(0f, animationSpec = moveSpec) }
            } else {
                null
            }
            sizeJob.join()
            moveJob.join()
            fadeJob?.join()
            backJob?.join()
        }
        flightMemory.turnProgressVelocity = 0f
        flightMemory.turnMoveVelocity = 0f
    }
}

/**
 * Predictive-back gesture bridge for Mochi card-expand browse routes: previews the shrinking
 * floating page over the stationary dimmed source list and seeds C0 collapse continuity on commit.
 */
@Composable
internal fun <T> MochiCardPredictiveBackHandler(
    enabled: Boolean,
    predictiveBackState: MochiCardPredictiveBackState<T>,
    flightMemory: MochiCardExpandFlightMemory,
    scope: CoroutineScope,
    slowMotionFactor: Float,
    resolveGestureTarget: () -> Pair<T, MochiCardExpandKey>?,
    isCurrentKeyMatching: (MochiCardExpandKey) -> Boolean,
    onCommitPop: () -> Unit,
) {
    PredictiveBackHandler(enabled = enabled) { events ->
        val resolved = resolveGestureTarget()
        if (resolved == null) {
            events.collect { }
            return@PredictiveBackHandler
        }
        val (underlayState, key) = resolved
        val epoch = predictiveBackState.beginGesture(underlayState = underlayState, key = key)
        var startTouchY = Float.NaN
        var maxProgress = 0f
        var latestEdge = 0
        var latestDy = 0f
        try {
            events.collect { ev ->
                if (startTouchY.isNaN()) startTouchY = ev.touchY
                val p = ev.progress.coerceIn(0f, 1f)
                maxProgress = maxOf(maxProgress, p)
                latestEdge = ev.swipeEdge
                latestDy = ev.touchY - startTouchY
                predictiveBackState.updateGesture(progress = p, swipeEdge = latestEdge, dragOffsetYPx = latestDy)
            }
            if (!isCurrentKeyMatching(key)) {
                predictiveBackState.finishCommit(epoch)
                return@PredictiveBackHandler
            }
            if (maxProgress > 0.005f) {
                flightMemory.latchCommitSeed(
                    MochiCardExpandFlightMemory.PredictiveCommitSeed(
                        key = key,
                        back = predictiveBackState.currentBackProgress,
                        backEdge = latestEdge,
                        backDy = latestDy,
                    ),
                )
            }
            predictiveBackState.finishCommit(epoch)
            onCommitPop()
        } catch (e: CancellationException) {
            val baseCancel = MochiSprings.smooth<Float>(durationMillis = 350, visibilityThreshold = 0.0005f)
            val cancelSpec = androidx.compose.animation.core.SpringSpec(
                dampingRatio = baseCancel.dampingRatio,
                stiffness = scaledStiffness(baseCancel.stiffness, slowMotionFactor),
                visibilityThreshold = 0.0005f,
            )
            predictiveBackState.scheduleCancel(scope = scope, gestureEpoch = epoch, cancelSpec = cancelSpec)
            throw e
        }
    }
}
