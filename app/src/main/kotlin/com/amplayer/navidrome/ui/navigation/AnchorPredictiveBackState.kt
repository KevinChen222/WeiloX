package com.amplayer.navidrome.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.SpringSpec
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Gesture-scoped state for the ColorOS-style predictive back floating card.
 *
 * The card is driven directly by [Animatable] so drag updates never schedule a full recomposition
 * of the navigation host. Commit-start geometry is latched at release and consumed exactly once by
 * the incoming [NavTransitionMode.ANCHOR_COLLAPSE] flight, providing C0 continuity.
 */
@Stable
class AnchorPredictiveBackState<T> {
    data class PredictiveCommitStart(
        val key: AnchorCardKey,
        val startRect: Rect,
        val startCornerDp: Float,
        val startUnderlayExpand: Float,
    )

    var isActive: Boolean by mutableStateOf(false)
    var isDragging: Boolean by mutableStateOf(false)
    var previewUnderlayState: T? by mutableStateOf(null)
    var activeAnchorKey: AnchorCardKey? by mutableStateOf(null)
    var progressAnim: Animatable<Float, AnimationVector1D> by mutableStateOf(Animatable(0f))
        private set
    var liveDragProgress: Float by mutableFloatStateOf(0f)
        private set
    var swipeEdge: Int by mutableIntStateOf(0)
    var dragOffsetYPx: Float by mutableFloatStateOf(0f)

    val currentProgress: Float
        get() = if (isDragging) liveDragProgress else progressAnim.value

    private var gestureEpoch: Int = 0
    private var pendingCommitStart: PredictiveCommitStart? = null
    private var cancelJob: Job? = null

    private fun resetProgressAnimIfNeeded() {
        if (progressAnim.value != 0f || progressAnim.isRunning) {
            progressAnim = Animatable(0f)
        }
    }

    fun latchCommitStart(start: PredictiveCommitStart) {
        pendingCommitStart = start
    }

    fun clearPendingCommitStart() {
        pendingCommitStart = null
    }

    fun consumeCommitStart(key: AnchorCardKey): PredictiveCommitStart? {
        val current = pendingCommitStart
        pendingCommitStart = null
        return if (current != null && current.key == key) current else null
    }

    fun beginGesture(underlayState: T, anchorKey: AnchorCardKey): Int {
        gestureEpoch += 1
        cancelJob?.cancel()
        cancelJob = null
        resetProgressAnimIfNeeded()
        liveDragProgress = 0f
        isDragging = true
        isActive = true
        previewUnderlayState = underlayState
        activeAnchorKey = anchorKey
        dragOffsetYPx = 0f
        return gestureEpoch
    }

    fun updateGesture(progress: Float, swipeEdge: Int, dragOffsetYPx: Float) {
        this.swipeEdge = swipeEdge
        this.dragOffsetYPx = dragOffsetYPx
        this.liveDragProgress = progress.coerceIn(0f, 1f)
    }

    fun finishCommit(epoch: Int) {
        if (gestureEpoch == epoch) {
            cancelJob?.cancel()
            cancelJob = null
            resetProgressAnimIfNeeded()
            isDragging = false
            isActive = false
            previewUnderlayState = null
            activeAnchorKey = null
            liveDragProgress = 0f
            dragOffsetYPx = 0f
        }
    }

    fun scheduleCancelWithSpring(
        scope: CoroutineScope,
        epoch: Int,
        slowMotionFactor: Float = 1f,
    ) {
        if (gestureEpoch != epoch) return
        cancelJob?.cancel()
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            cancelWithSpring(epoch = epoch, slowMotionFactor = slowMotionFactor)
        }
        cancelJob = job
        job.invokeOnCompletion {
            if (cancelJob === job) {
                cancelJob = null
            }
        }
    }

    suspend fun cancelWithSpring(epoch: Int, slowMotionFactor: Float = 1f) {
        if (gestureEpoch != epoch) return
        val anim = progressAnim
        val startProgress = if (isDragging) liveDragProgress else anim.value
        anim.snapTo(startProgress)
        if (gestureEpoch != epoch) return
        isDragging = false
        anim.animateTo(
            targetValue = 0f,
            animationSpec = SpringSpec(
                dampingRatio = AnchorCardTransitionSpec.PREDICTIVE_CANCEL_DAMPING_RATIO,
                stiffness = scaledStiffness(
                    baseStiffness = AnchorCardTransitionSpec.PREDICTIVE_CANCEL_STIFFNESS,
                    slowMotionFactor = slowMotionFactor,
                ),
                visibilityThreshold = 0.002f,
            ),
        )
        if (gestureEpoch == epoch) {
            anim.snapTo(0f)
            isActive = false
            previewUnderlayState = null
            activeAnchorKey = null
            liveDragProgress = 0f
            dragOffsetYPx = 0f
        }
    }

    fun clearImmediately() {
        gestureEpoch += 1
        cancelJob?.cancel()
        cancelJob = null
        resetProgressAnimIfNeeded()
        liveDragProgress = 0f
        isDragging = false
        isActive = false
        previewUnderlayState = null
        activeAnchorKey = null
        dragOffsetYPx = 0f
        pendingCommitStart = null
    }
}
