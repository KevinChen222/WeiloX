package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.animation.core.DeferredTargetAnimation
import androidx.compose.animation.core.ExperimentalAnimatableApi
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.ApproachLayoutModifierNode
import androidx.compose.ui.layout.ApproachMeasureScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.round
import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Per-line independent spring vertical placement modifier with top-to-bottom staggered wave delay:
 *
 * - Uses [LookaheadScope] + [DeferredTargetAnimation] with near-critically damped asymptotic settle
 *   (`dampingRatio = 0.90f`, `stiffness = 165f`).
 * - Applies exact `+50ms` per-row top-to-bottom [waveDelayMs] on upward auto-advance transitions
 *   (creating the elastic vertical stretch gap between consecutive rows) while cancelling/bypassing
 *   any pending delay immediately on manual scroll, reduced motion, or snap jumps ([isSnapMode]).
 */
internal fun Modifier.lyricsSpringPlacement(
    lookaheadScope: LookaheadScope,
    itemKey: Any,
    isSnapMode: Boolean,
    stiffness: Float,
    waveDelayMs: Long = 0L,
): Modifier = this then LyricsSpringPlacementElement(
    lookaheadScope = lookaheadScope,
    itemKey = itemKey,
    isSnapMode = isSnapMode,
    stiffness = stiffness,
    waveDelayMs = waveDelayMs,
)

private data class LyricsSpringPlacementElement(
    val lookaheadScope: LookaheadScope,
    val itemKey: Any,
    val isSnapMode: Boolean,
    val stiffness: Float,
    val waveDelayMs: Long,
) : ModifierNodeElement<LyricsSpringPlacementNode>() {
    override fun create(): LyricsSpringPlacementNode = LyricsSpringPlacementNode(
        lookaheadScope = lookaheadScope,
        itemKey = itemKey,
        isSnapMode = isSnapMode,
        stiffness = stiffness,
        waveDelayMs = waveDelayMs,
    )

    override fun update(node: LyricsSpringPlacementNode) {
        node.updateState(
            newScope = lookaheadScope,
            newKey = itemKey,
            newSnapMode = isSnapMode,
            newStiffness = stiffness,
            newWaveDelayMs = waveDelayMs,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "lyricsSpringPlacement"
        properties["itemKey"] = itemKey
        properties["isSnapMode"] = isSnapMode
        properties["stiffness"] = stiffness
        properties["waveDelayMs"] = waveDelayMs
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalAnimatableApi::class)
private class LyricsSpringPlacementNode(
    private var lookaheadScope: LookaheadScope,
    private var itemKey: Any,
    private var isSnapMode: Boolean,
    private var stiffness: Float,
    private var waveDelayMs: Long,
) : Modifier.Node(), ApproachLayoutModifierNode {

    private var offsetAnimation = DeferredTargetAnimation(IntOffset.VectorConverter)
    private var hasInitialized = false
    private var pendingTarget: IntOffset = IntOffset.Zero
    private var activeTarget: IntOffset = IntOffset.Zero
    private var isDelayPending: Boolean = false
    private var delayJob: Job? = null

    fun updateState(
        newScope: LookaheadScope,
        newKey: Any,
        newSnapMode: Boolean,
        newStiffness: Float,
        newWaveDelayMs: Long,
    ) {
        lookaheadScope = newScope
        val wasSnapMode = isSnapMode
        isSnapMode = newSnapMode
        stiffness = newStiffness
        waveDelayMs = newWaveDelayMs.coerceAtLeast(0L)

        if (itemKey != newKey) {
            itemKey = newKey
            cancelPendingDelay()
            offsetAnimation = DeferredTargetAnimation(IntOffset.VectorConverter)
            hasInitialized = false
            return
        }

        if (newSnapMode && !wasSnapMode && isDelayPending) {
            cancelPendingDelay()
            activeTarget = pendingTarget
            invalidatePlacement()
        }
    }

    override fun onDetach() {
        cancelPendingDelay()
    }

    private fun cancelPendingDelay() {
        delayJob?.cancel()
        delayJob = null
        isDelayPending = false
    }

    private fun placementSpec() = if (!hasInitialized || isSnapMode) {
        snap()
    } else {
        spring<IntOffset>(
            dampingRatio = LyricsPhysicsMath.SPRING_PLACEMENT_DAMPING_RATIO,
            stiffness = stiffness,
        )
    }

    private fun updateTargetWithWaveDelay(target: IntOffset): IntOffset {
        if (!hasInitialized || isSnapMode) {
            cancelPendingDelay()
            pendingTarget = target
            activeTarget = target
            val result = offsetAnimation.updateTarget(
                target = target,
                coroutineScope = coroutineScope,
                animationSpec = snap(),
            )
            hasInitialized = true
            return result
        }

        if (target != pendingTarget) {
            val deltaY = target.y - pendingTarget.y
            pendingTarget = target

            if (isDelayPending) {
                // Keep the in-flight wave timer running and absorb incremental layout shifts
                // (e.g. expanding background vocals on the newly active row above).
            } else if (waveDelayMs > 0L && deltaY < -MIN_WAVE_DELTA_PX) {
                isDelayPending = true
                val delayToWait = waveDelayMs
                delayJob = coroutineScope.launch {
                    delay(delayToWait)
                    isDelayPending = false
                    delayJob = null
                    activeTarget = pendingTarget
                    offsetAnimation.updateTarget(
                        target = activeTarget,
                        coroutineScope = coroutineScope,
                        animationSpec = placementSpec(),
                    )
                    invalidatePlacement()
                }
            } else {
                activeTarget = target
            }
        }

        return offsetAnimation.updateTarget(
            target = activeTarget,
            coroutineScope = coroutineScope,
            animationSpec = placementSpec(),
        )
    }

    override fun isMeasurementApproachInProgress(lookaheadSize: IntSize): Boolean = false

    override fun Placeable.PlacementScope.isPlacementApproachInProgress(
        lookaheadCoordinates: LayoutCoordinates,
    ): Boolean {
        val target = with(lookaheadScope) {
            lookaheadScopeCoordinates.localLookaheadPositionOf(lookaheadCoordinates).round()
        }
        updateTargetWithWaveDelay(target)
        return isDelayPending || !offsetAnimation.isIdle
    }

    override fun ApproachMeasureScope.approachMeasure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            val coords = coordinates
            if (coords != null) {
                val target = with(lookaheadScope) {
                    lookaheadScopeCoordinates.localLookaheadPositionOf(coords).round()
                }
                val animatedOffset = updateTargetWithWaveDelay(target)
                val current = with(lookaheadScope) {
                    lookaheadScopeCoordinates.localPositionOf(coords, Offset.Zero).round()
                }
                val delta = animatedOffset - current
                placeable.place(delta.x, delta.y)
            } else {
                placeable.place(0, 0)
            }
        }
    }

    private companion object {
        const val MIN_WAVE_DELTA_PX: Int = 2
    }
}
