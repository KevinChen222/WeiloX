package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import com.amplayer.navidrome.core.lyrics.physics.LyricsPhysicsMath
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin staggered vertical spring controller for Apple-Music-style lyrics float-up waves.
 *
 * When `LazyColumn` commits an instant `scrollBy(deltaPx)`, [onScrollShift] adds `+deltaPx` to
 * each row's GPU `translationY` counter-offset in the same frame (preventing any visual jump),
 * then lets a single frame-clock loop integrate each row smoothly back to `0f` using a critically
 * damped spring with the `+50ms` per-row top-to-bottom cascade delay (`d <= -1 -> 0ms`,
 * `d = 0 -> 50ms`, ... capped at `400ms`).
 *
 * All motion happens through [Modifier.lyricsWaveOffset]'s `placeWithLayer { translationY = ... }`
 * so RenderNode translations update on the GPU without triggering `LookaheadScope` re-measurement.
 */
@Stable
class LyricsWaveSpringChain {

    internal class RowSpringSlot(val rowIndex: Int) {
        val offsetState: MutableFloatState = mutableFloatStateOf(0f)
        var velocityPxPerSec: Float = 0f
        var delayRemainingSec: Float = 0f
        var stiffness: Float = LyricsPhysicsMath.SPRING_PLACEMENT_BASE_STIFFNESS
        var dampingRatio: Float = LyricsPhysicsMath.SPRING_PLACEMENT_DAMPING_RATIO
        var attachedCount: Int = 0

        val isSettled: Boolean
            get() = delayRemainingSec <= 0f &&
                abs(offsetState.floatValue) <= SETTLE_OFFSET_PX &&
                abs(velocityPxPerSec) <= SETTLE_VELOCITY_PX

        fun resetMotion() {
            offsetState.floatValue = 0f
            velocityPxPerSec = 0f
            delayRemainingSec = 0f
        }
    }

    private val slots = HashMap<Int, RowSpringSlot>(32)
    private val activeScratch = ArrayList<RowSpringSlot>(32)

    var isActive: Boolean by mutableStateOf(false)
        private set

    internal fun attachRow(rowIndex: Int): RowSpringSlot {
        val slot = slots.getOrPut(rowIndex) { RowSpringSlot(rowIndex) }
        slot.attachedCount += 1
        return slot
    }

    internal fun detachRow(rowIndex: Int) {
        val slot = slots[rowIndex] ?: return
        slot.attachedCount = (slot.attachedCount - 1).coerceAtLeast(0)
        if (slot.attachedCount == 0 && slot.isSettled) {
            slots.remove(rowIndex)
        }
    }

    fun offsetForRow(rowIndex: Int): Float = slots[rowIndex]?.offsetState?.floatValue ?: 0f

    fun delayRemainingMsForRow(rowIndex: Int): Long =
        ((slots[rowIndex]?.delayRemainingSec ?: 0f) * 1000f).toLong().coerceAtLeast(0L)

    /**
     * Records a layout scroll displacement of [deltaPx] (`LazyColumn.scrollBy(deltaPx)`) and primes
     * the staggered top-to-bottom spring wave around `[focusStartIndex..focusEndIndex]`.
     */
    fun onScrollShift(
        deltaPx: Float,
        focusStartIndex: Int,
        focusEndIndex: Int,
        isAutoAdvance: Boolean,
        stiffness: Float = LyricsPhysicsMath.SPRING_PLACEMENT_BASE_STIFFNESS,
        dampingRatio: Float = LyricsPhysicsMath.SPRING_PLACEMENT_DAMPING_RATIO,
        animationsDisabled: Boolean = false,
        minTrackedIndex: Int = focusStartIndex - DEFAULT_BEFORE_WINDOW,
        maxTrackedIndex: Int = focusEndIndex + DEFAULT_AFTER_WINDOW,
    ) {
        if (animationsDisabled) {
            reset()
            return
        }
        if (!deltaPx.isFinite() || abs(deltaPx) <= MIN_SCROLL_DELTA_PX) return

        val safeStiffness = stiffness.coerceAtLeast(1f)
        val safeDamping = dampingRatio.coerceIn(0.05f, 0.999f)
        val lo = minOf(minTrackedIndex, focusStartIndex)
        val hi = maxOf(maxTrackedIndex, focusEndIndex)

        // Prune far offscreen detached rows before inserting the new wave window.
        val iterator = slots.entries.iterator()
        while (iterator.hasNext()) {
            val slot = iterator.next().value
            if (slot.attachedCount == 0 && (slot.rowIndex < lo - 4 || slot.rowIndex > hi + 4)) {
                iterator.remove()
            }
        }

        // Ensure rows inside the tracked window exist even before LazyColumn places new ones.
        for (idx in lo..hi) {
            if (idx >= 0 && !slots.containsKey(idx)) {
                slots[idx] = RowSpringSlot(idx)
            }
        }

        var anyMotion = false
        for (slot in slots.values) {
            val rowIndex = slot.rowIndex
            if (slot.attachedCount == 0 && (rowIndex < lo || rowIndex > hi)) continue

            val signedDistance = when {
                focusStartIndex < 0 || focusEndIndex < 0 -> 0
                rowIndex < focusStartIndex -> rowIndex - focusStartIndex
                rowIndex > focusEndIndex -> rowIndex - focusEndIndex
                else -> 0
            }
            val delaySec = LyricsPhysicsMath.waveCascadeDelayMs(
                signedDistance = signedDistance,
                isAutoAdvance = isAutoAdvance,
            ) / 1000f

            val currentOffset = slot.offsetState.floatValue
            val wasStill = abs(currentOffset) <= SETTLE_OFFSET_PX &&
                abs(slot.velocityPxPerSec) <= SETTLE_VELOCITY_PX

            slot.offsetState.floatValue = currentOffset + deltaPx
            slot.stiffness = safeStiffness
            slot.dampingRatio = safeDamping

            slot.delayRemainingSec = when {
                !isAutoAdvance -> 0f
                wasStill -> delaySec
                slot.delayRemainingSec > 0f -> minOf(slot.delayRemainingSec, delaySec)
                // Already gliding from an earlier shift: keep moving with no mid-air stall.
                else -> 0f
            }
            if (!slot.isSettled) {
                anyMotion = true
            }
        }
        isActive = anyMotion
    }

    /**
     * Immediately settles all offsets and pending delays on manual drag, seek snap, or track change.
     */
    fun reset() {
        val iterator = slots.entries.iterator()
        while (iterator.hasNext()) {
            val slot = iterator.next().value
            slot.resetMotion()
            if (slot.attachedCount == 0) {
                iterator.remove()
            }
        }
        isActive = false
    }

    /**
     * Advances all active springs by [deltaSeconds] using exact underdamped analytical integration.
     * Returns `true` while any row remains above the settle threshold or waiting on its cascade delay.
     */
    fun advance(deltaSeconds: Float): Boolean {
        if (!isActive) return false
        val rawDt = if (deltaSeconds.isFinite()) {
            deltaSeconds.coerceIn(0f, MAX_STEP_SECONDS)
        } else {
            0f
        }
        if (rawDt <= 0f) return isActive

        activeScratch.clear()
        for (slot in slots.values) {
            activeScratch.add(slot)
        }

        var anyRemaining = false
        for (i in 0 until activeScratch.size) {
            val slot = activeScratch[i]
            if (slot.isSettled) {
                if (slot.offsetState.floatValue != 0f || slot.velocityPxPerSec != 0f) {
                    slot.resetMotion()
                }
                if (slot.attachedCount == 0) {
                    slots.remove(slot.rowIndex)
                }
                continue
            }

            val stepDt: Float
            if (slot.delayRemainingSec > 0f) {
                if (rawDt <= slot.delayRemainingSec) {
                    slot.delayRemainingSec -= rawDt
                    anyRemaining = true
                    continue
                }
                stepDt = rawDt - slot.delayRemainingSec
                slot.delayRemainingSec = 0f
            } else {
                stepDt = rawDt
            }

            if (stepDt <= 0f) {
                anyRemaining = true
                continue
            }

            integrateUnderdampedSpring(slot, stepDt)
            if (slot.isSettled) {
                slot.resetMotion()
                if (slot.attachedCount == 0) {
                    slots.remove(slot.rowIndex)
                }
            } else {
                anyRemaining = true
            }
        }
        activeScratch.clear()
        isActive = anyRemaining
        return anyRemaining
    }

    private fun integrateUnderdampedSpring(slot: RowSpringSlot, dt: Float) {
        val x0 = slot.offsetState.floatValue
        val v0 = slot.velocityPxPerSec
        val wn = sqrt(slot.stiffness)
        val zeta = slot.dampingRatio
        val wd = wn * sqrt((1f - zeta * zeta).coerceAtLeast(1e-4f))
        val decayRate = zeta * wn
        val decay = exp(-decayRate * dt)

        val c1 = x0
        val c2 = (v0 + decayRate * x0) / wd
        val angle = wd * dt
        val cosA = cos(angle)
        val sinA = sin(angle)

        val newOffset = decay * (c1 * cosA + c2 * sinA)
        val newVelocity = decay * (
            (c2 * wd - c1 * decayRate) * cosA -
                (c1 * wd + c2 * decayRate) * sinA
            )
        slot.offsetState.floatValue = newOffset
        slot.velocityPxPerSec = newVelocity
    }

    internal companion object {
        const val SETTLE_OFFSET_PX: Float = 0.25f
        const val SETTLE_VELOCITY_PX: Float = 1.0f
        const val MIN_SCROLL_DELTA_PX: Float = 0.5f
        const val MAX_STEP_SECONDS: Float = 0.05f
        const val DEFAULT_BEFORE_WINDOW: Int = 6
        const val DEFAULT_AFTER_WINDOW: Int = 20
    }
}

/**
 * Applies the GPU-only vertical wave offset managed by [chain] for [rowIndex] via `placeWithLayer`
 * so RenderNode `translationY` animates at 120Hz with zero relayout or DisplayList re-recording.
 */
internal fun Modifier.lyricsWaveOffset(
    chain: LyricsWaveSpringChain,
    rowIndex: Int,
): Modifier = this then LyricsWaveOffsetElement(
    chain = chain,
    rowIndex = rowIndex,
)

private data class LyricsWaveOffsetElement(
    val chain: LyricsWaveSpringChain,
    val rowIndex: Int,
) : ModifierNodeElement<LyricsWaveOffsetNode>() {

    override fun create(): LyricsWaveOffsetNode = LyricsWaveOffsetNode(
        chain = chain,
        rowIndex = rowIndex,
    )

    override fun update(node: LyricsWaveOffsetNode) {
        node.updateBinding(chain = chain, rowIndex = rowIndex)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "lyricsWaveOffset"
        properties["rowIndex"] = rowIndex
    }
}

private class LyricsWaveOffsetNode(
    private var chain: LyricsWaveSpringChain,
    private var rowIndex: Int,
) : Modifier.Node(), LayoutModifierNode {

    private var slot: LyricsWaveSpringChain.RowSpringSlot? = null

    override fun onAttach() {
        slot = chain.attachRow(rowIndex)
    }

    override fun onDetach() {
        chain.detachRow(rowIndex)
        slot = null
    }

    fun updateBinding(chain: LyricsWaveSpringChain, rowIndex: Int) {
        if (this.chain === chain && this.rowIndex == rowIndex) return
        if (isAttached) {
            this.chain.detachRow(this.rowIndex)
        }
        this.chain = chain
        this.rowIndex = rowIndex
        slot = if (isAttached) chain.attachRow(rowIndex) else null
        invalidatePlacement()
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                translationY = slot?.offsetState?.floatValue ?: 0f
            }
        }
    }
}
