package com.amplayer.navidrome.core.automation.diagnostics

import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Zero-allocation frame telemetry sink passed to [DiagnosticsFrameSourceSampler] while a
 * diagnostics session is active.
 */
interface DiagnosticsFrameSampleSink {
    fun registerMetricKey(name: String): Int

    fun beginFrame(
        monoNanos: Long,
        stepIndex: Int = -1,
        frameDurationMs: Float = 0f,
        janky: Boolean = false,
    ): Boolean

    fun putMetric(keyId: Int, value: Float)

    fun commitFrame()

    fun recordMetricsCallbackDropped(count: Int = 1)
}

/**
 * Cross-module SPI bound via `@IntoSet` from host UI modules to stream frame-level telemetry
 * into [DiagnosticsFrameSampleSink] strictly while a diagnostics session is active.
 */
interface DiagnosticsFrameSourceSampler {
    val samplerId: String
    val requiredGateBits: Long

    fun start(sink: DiagnosticsFrameSampleSink)

    fun stop()

    fun sampleNow(
        sink: DiagnosticsFrameSampleSink,
        monoNanos: Long,
        stepIndex: Int = -1,
    ) {}
}

/**
 * Pre-allocated fixed-capacity ring buffer for UI-thread frame telemetry.
 *
 * Producer paths (`beginFrame` / `putMetric` / `commitFrame` and `pushFrame`) copy only
 * primitives into pre-allocated arrays so 120Hz UI sampling performs zero JSON or String
 * allocations.
 */
class DiagnosticsFrameRingBuffer(
    val capacity: Int = DEFAULT_CAPACITY,
    val maxMetricsPerFrame: Int = DEFAULT_MAX_METRICS_PER_FRAME,
) : DiagnosticsFrameSampleSink {

    init {
        require(capacity >= 2) { "Ring buffer capacity must be >= 2" }
        require(maxMetricsPerFrame >= 1) { "maxMetricsPerFrame must be >= 1" }
    }

    internal class FrameSlot(maxMetrics: Int) {
        var seq: Long = 0L
        var monoNanos: Long = 0L
        var stepIndex: Int = -1
        var frameDurationMs: Float = 0f
        var janky: Boolean = false
        var metricCount: Int = 0
        val keyIds: IntArray = IntArray(maxMetrics)
        val values: FloatArray = FloatArray(maxMetrics)

        fun reset(monoNanos: Long, stepIndex: Int, frameDurationMs: Float, janky: Boolean) {
            this.monoNanos = monoNanos
            this.stepIndex = stepIndex
            this.frameDurationMs = frameDurationMs
            this.janky = janky
            this.metricCount = 0
        }

        fun copyFrom(other: FrameSlot) {
            seq = other.seq
            monoNanos = other.monoNanos
            stepIndex = other.stepIndex
            frameDurationMs = other.frameDurationMs
            janky = other.janky
            val count = other.metricCount
            metricCount = count
            if (count > 0) {
                System.arraycopy(other.keyIds, 0, keyIds, 0, count)
                System.arraycopy(other.values, 0, values, 0, count)
            }
        }
    }

    private val ringLock = Any()
    private val stagingLock = Any()
    private val keyLock = Any()

    private val slots: Array<FrameSlot> = Array(capacity) { FrameSlot(maxMetricsPerFrame) }
    private val stagingSlot: FrameSlot = FrameSlot(maxMetricsPerFrame)
    private val drainScratch: FrameSlot = FrameSlot(maxMetricsPerFrame)
    private var stagingActive: Boolean = false

    private val keyNameToId = HashMap<String, Int>(64)
    private var keyIdToName: Array<String> = emptyArray()

    private var writeSeq: Long = 0L
    private var oldestAvailableSeq: Long = 0L
    private var consumerNextSeq: Long = 0L
    private var totalDroppedFrames: Long = 0L
    private val metricsCallbacksDropped = AtomicInteger(0)

    override fun registerMetricKey(name: String): Int {
        require(name.isNotBlank()) { "Metric key name must not be blank" }
        synchronized(keyLock) {
            keyNameToId[name]?.let { return it }
            val nextId = keyIdToName.size
            val grown = Array(nextId + 1) { idx -> if (idx < nextId) keyIdToName[idx] else name }
            keyIdToName = grown
            keyNameToId[name] = nextId
            return nextId
        }
    }

    fun resolveKeyName(keyId: Int): String? {
        val table = keyIdToName
        return if (keyId in table.indices) table[keyId] else null
    }

    override fun beginFrame(
        monoNanos: Long,
        stepIndex: Int,
        frameDurationMs: Float,
        janky: Boolean,
    ): Boolean = synchronized(stagingLock) {
        if (stagingActive) return false
        stagingActive = true
        stagingSlot.reset(monoNanos, stepIndex, frameDurationMs, janky)
        true
    }

    override fun putMetric(keyId: Int, value: Float) {
        if (keyId < 0 || value.isNaN()) return
        synchronized(stagingLock) {
            if (!stagingActive) return
            val count = stagingSlot.metricCount
            if (count >= maxMetricsPerFrame) return
            stagingSlot.keyIds[count] = keyId
            stagingSlot.values[count] = value
            stagingSlot.metricCount = count + 1
        }
    }

    override fun commitFrame() {
        synchronized(stagingLock) {
            if (!stagingActive) return
            commitSlotLocked(stagingSlot)
            stagingActive = false
        }
    }

    fun pushFrame(
        monoNanos: Long,
        stepIndex: Int = -1,
        frameDurationMs: Float = 0f,
        janky: Boolean = false,
        keyIds: IntArray = EMPTY_INT_ARRAY,
        values: FloatArray = EMPTY_FLOAT_ARRAY,
        metricCount: Int = minOf(keyIds.size, values.size),
    ) {
        val safeCount = metricCount.coerceIn(0, minOf(maxMetricsPerFrame, keyIds.size, values.size))
        synchronized(ringLock) {
            val slot = reserveNextWriteSlotLocked()
            slot.monoNanos = monoNanos
            slot.stepIndex = stepIndex
            slot.frameDurationMs = frameDurationMs
            slot.janky = janky
            slot.metricCount = safeCount
            if (safeCount > 0) {
                System.arraycopy(keyIds, 0, slot.keyIds, 0, safeCount)
                System.arraycopy(values, 0, slot.values, 0, safeCount)
            }
        }
    }

    override fun recordMetricsCallbackDropped(count: Int) {
        if (count > 0) metricsCallbacksDropped.addAndGet(count)
    }

    fun totalDroppedFrames(): Int = totalDroppedFrames.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    fun metricsCallbacksDroppedCount(): Int = metricsCallbacksDropped.get()

    internal fun drainNext(
        onGap: (droppedFrames: Int, nextMonoNanos: Long) -> Unit,
        onFrame: (FrameSlot) -> Unit,
    ): Boolean {
        var gapCount = 0
        var hasFrame = false
        synchronized(ringLock) {
            if (consumerNextSeq < oldestAvailableSeq) {
                gapCount = (oldestAvailableSeq - consumerNextSeq).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                consumerNextSeq = oldestAvailableSeq
            }
            if (consumerNextSeq < writeSeq) {
                val idx = (consumerNextSeq % capacity).toInt()
                drainScratch.copyFrom(slots[idx])
                consumerNextSeq++
                hasFrame = true
            }
        }
        if (gapCount > 0) {
            onGap(gapCount, if (hasFrame) drainScratch.monoNanos else 0L)
        }
        if (hasFrame) {
            onFrame(drainScratch)
        }
        return hasFrame
    }

    fun drainAll(
        encoder: DiagnosticsFrameDeltaEncoder,
        onRecord: (DiagnosticsFrameDeltaRecord) -> Unit,
    ): Int {
        var count = 0
        while (
            drainNext(
                onGap = { dropped, nextMono ->
                    onRecord(encoder.emitGap(droppedFrames = dropped, monoNanos = nextMono))
                    count++
                },
                onFrame = { slot ->
                    onRecord(encoder.encodeFrame(slot, this))
                    count++
                },
            )
        ) {
            // Drain continues until consumer catches up with writeSeq.
        }
        return count
    }

    private fun commitSlotLocked(source: FrameSlot) {
        synchronized(ringLock) {
            val target = reserveNextWriteSlotLocked()
            val assignedSeq = target.seq
            target.copyFrom(source)
            target.seq = assignedSeq
        }
    }

    private fun reserveNextWriteSlotLocked(): FrameSlot {
        if (writeSeq - oldestAvailableSeq >= capacity) {
            val nextOldest = writeSeq - capacity + 1L
            val previousUnreadFloor = maxOf(oldestAvailableSeq, consumerNextSeq)
            if (nextOldest > previousUnreadFloor) {
                totalDroppedFrames += (nextOldest - previousUnreadFloor)
            }
            oldestAvailableSeq = nextOldest
        }
        val assignedSeq = writeSeq
        val slot = slots[(assignedSeq % capacity).toInt()]
        slot.seq = assignedSeq
        writeSeq++
        return slot
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 2_048
        const val DEFAULT_MAX_METRICS_PER_FRAME: Int = 32
        private val EMPTY_INT_ARRAY: IntArray = IntArray(0)
        private val EMPTY_FLOAT_ARRAY: FloatArray = FloatArray(0)
    }
}

/**
 * IO-thread field-level delta encoder consuming [DiagnosticsFrameRingBuffer] slots.
 *
 * Emits only modified fields on intermediate frames, emits explicit overflow gap records
 * (`{"gap":true,"droppedFrames":N}`), and inserts self-healing keyframes every
 * [keyframeInterval] frames and immediately after any gap.
 */
class DiagnosticsFrameDeltaEncoder(
    private val t0MonoNanos: Long,
    private val keyframeInterval: Int = DEFAULT_KEYFRAME_INTERVAL,
    private val floatEpsilon: Float = DEFAULT_FLOAT_EPSILON,
) {
    init {
        require(keyframeInterval >= 1) { "keyframeInterval must be >= 1" }
        require(floatEpsilon >= 0f) { "floatEpsilon must be >= 0" }
    }

    private val lastState = LinkedHashMap<String, Float>()
    private val currentState = LinkedHashMap<String, Float>()
    private var outputSeq: Long = 0L
    private var framesSinceKeyframe: Int = 0
    private var forceKeyframeNext: Boolean = true

    fun emitGap(droppedFrames: Int, monoNanos: Long = t0MonoNanos): DiagnosticsFrameDeltaRecord {
        lastState.clear()
        framesSinceKeyframe = 0
        forceKeyframeNext = true
        val tMs = if (monoNanos > 0L) (monoNanos - t0MonoNanos) / DiagnosticsClockAnchor.NANOS_PER_MILLISECOND else 0L
        return DiagnosticsFrameDeltaRecord(
            seq = outputSeq++,
            tMs = tMs,
            gap = true,
            droppedFrames = droppedFrames.coerceAtLeast(1),
        )
    }

    internal fun encodeFrame(
        slot: DiagnosticsFrameRingBuffer.FrameSlot,
        ringBuffer: DiagnosticsFrameRingBuffer,
    ): DiagnosticsFrameDeltaRecord {
        currentState.clear()
        for (i in 0 until slot.metricCount) {
            val name = ringBuffer.resolveKeyName(slot.keyIds[i]) ?: continue
            currentState[name] = slot.values[i]
        }

        val isKeyframe = forceKeyframeNext || framesSinceKeyframe >= keyframeInterval
        val changed = LinkedHashMap<String, Float>()
        val removed = mutableListOf<String>()

        if (isKeyframe) {
            changed.putAll(currentState)
            lastState.clear()
            lastState.putAll(currentState)
            framesSinceKeyframe = 1
            forceKeyframeNext = false
        } else {
            for ((key, value) in currentState) {
                val prev = lastState[key]
                if (prev == null || abs(value - prev) > floatEpsilon) {
                    changed[key] = value
                }
            }
            val iter = lastState.keys.iterator()
            while (iter.hasNext()) {
                val prevKey = iter.next()
                if (prevKey !in currentState) {
                    removed += prevKey
                    iter.remove()
                }
            }
            lastState.putAll(changed)
            framesSinceKeyframe++
        }

        val tMs = (slot.monoNanos - t0MonoNanos) / DiagnosticsClockAnchor.NANOS_PER_MILLISECOND
        return DiagnosticsFrameDeltaRecord(
            seq = outputSeq++,
            tMs = tMs,
            keyframe = isKeyframe,
            stepIndex = slot.stepIndex.takeIf { it >= 0 },
            janky = slot.janky,
            frameDurationMs = slot.frameDurationMs.takeIf { it > 0f },
            changed = changed,
            removed = removed,
        )
    }

    companion object {
        const val DEFAULT_KEYFRAME_INTERVAL: Int = 60
        const val DEFAULT_FLOAT_EPSILON: Float = 1e-4f
    }
}
