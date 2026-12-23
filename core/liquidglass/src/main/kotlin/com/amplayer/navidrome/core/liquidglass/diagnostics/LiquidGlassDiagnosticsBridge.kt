package com.amplayer.navidrome.core.liquidglass.diagnostics

import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Immutable per-backdrop snapshot of Layer-0 recording, shared blur baking, freeze transitions,
 * and adaptive luminance sampling.
 */
data class LiquidBackdropDiagnosticEntry(
    val backdropId: String,
    val layer0DrawEpoch: Long = 0L,
    val lastBakedDrawEpoch: Long = 0L,
    val isFrozen: Boolean = false,
    val freezeCount: Long = 0L,
    val lastFreezeDurationMs: Long = 0L,
    val blurRadiusPx: Float = 0f,
    val samplingScale: Float = 1f,
    val luminanceTrigger: String? = null,
    val luminanceTone: String? = null,
    val updatedMonoNanos: Long = 0L,
)

/**
 * Immutable aggregate snapshot across all observed Liquid Glass backdrops.
 */
data class LiquidGlassDiagnosticSnapshot(
    val backdrops: Map<String, LiquidBackdropDiagnosticEntry> = emptyMap(),
    val totalFreezeCount: Long = 0L,
    val updatedMonoNanos: Long = 0L,
)

/**
 * Lock-free diagnostics bridge for Liquid Glass backdrops, shared blur bakes, and luminance probes.
 *
 * Every recording method checks [DiagnosticsGate.BIT_GLASS_BACKDROP] on its first line so inactive
 * paths incur zero map lookups, zero locks, zero allocations, and zero extra Compose draws.
 */
object LiquidGlassDiagnosticsBridge {

    private const val MAX_TRACKED_BACKDROPS: Int = 32

    private class MutableBackdropRecord(
        val backdropId: String,
    ) {
        @Volatile
        var layer0DrawEpoch: Long = 0L

        @Volatile
        var lastBakedDrawEpoch: Long = 0L

        @Volatile
        var isFrozen: Boolean = false

        @Volatile
        var freezeCount: Long = 0L

        @Volatile
        var freezeStartedMonoNanos: Long = 0L

        @Volatile
        var lastFreezeDurationMs: Long = 0L

        @Volatile
        var blurRadiusPx: Float = 0f

        @Volatile
        var samplingScale: Float = 1f

        @Volatile
        var luminanceTrigger: String? = null

        @Volatile
        var luminanceTone: String? = null

        @Volatile
        var updatedMonoNanos: Long = 0L

        fun toImmutable(): LiquidBackdropDiagnosticEntry = LiquidBackdropDiagnosticEntry(
            backdropId = backdropId,
            layer0DrawEpoch = layer0DrawEpoch,
            lastBakedDrawEpoch = lastBakedDrawEpoch,
            isFrozen = isFrozen,
            freezeCount = freezeCount,
            lastFreezeDurationMs = lastFreezeDurationMs,
            blurRadiusPx = blurRadiusPx,
            samplingScale = samplingScale,
            luminanceTrigger = luminanceTrigger,
            luminanceTone = luminanceTone,
            updatedMonoNanos = updatedMonoNanos,
        )
    }

    private val records = ConcurrentHashMap<String, MutableBackdropRecord>()
    private val totalFreezeCounter = AtomicLong(0L)

    @Volatile
    private var lastUpdatedMonoNanos: Long = 0L

    /**
     * Derives a stable process-local identifier for a backdrop recording token without retaining
     * any reference to the token or its underlying `GraphicsLayer`.
     */
    fun backdropIdFor(recordingToken: Any): String =
        "backdrop-${System.identityHashCode(recordingToken).toUInt().toString(16)}"

    /**
     * Records a Layer-0 offscreen draw epoch update for [backdropId].
     */
    fun recordLayer0Draw(
        backdropId: String,
        layer0DrawEpoch: Long,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GLASS_BACKDROP)) return
        val record = getOrCreateRecord(backdropId) ?: return
        record.layer0DrawEpoch = layer0DrawEpoch
        record.updatedMonoNanos = nowMonoNanos
        lastUpdatedMonoNanos = nowMonoNanos
    }

    /**
     * Records a freeze state transition for [backdropId], counting freeze entries and measuring
     * the elapsed freeze duration on unfreeze.
     */
    fun recordFreezeState(
        backdropId: String,
        isFrozen: Boolean,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GLASS_BACKDROP)) return
        val record = getOrCreateRecord(backdropId) ?: return
        val previous = record.isFrozen
        if (!previous && isFrozen) {
            record.isFrozen = true
            record.freezeCount += 1L
            record.freezeStartedMonoNanos = nowMonoNanos
            totalFreezeCounter.incrementAndGet()
        } else if (previous && !isFrozen) {
            record.isFrozen = false
            val started = record.freezeStartedMonoNanos
            if (started > 0L) {
                record.lastFreezeDurationMs = ((nowMonoNanos - started) / 1_000_000L).coerceAtLeast(0L)
            }
            record.freezeStartedMonoNanos = 0L
        }
        record.updatedMonoNanos = nowMonoNanos
        lastUpdatedMonoNanos = nowMonoNanos
    }

    /**
     * Records a shared blurred strip bake for [backdropId].
     */
    fun recordSharedBake(
        backdropId: String,
        lastBakedDrawEpoch: Long,
        blurRadiusPx: Float,
        samplingScale: Float,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GLASS_BACKDROP)) return
        val record = getOrCreateRecord(backdropId) ?: return
        record.lastBakedDrawEpoch = lastBakedDrawEpoch
        if (blurRadiusPx.isFinite()) {
            record.blurRadiusPx = blurRadiusPx.coerceAtLeast(0f)
        }
        if (samplingScale.isFinite() && samplingScale > 0f) {
            record.samplingScale = samplingScale
        }
        record.updatedMonoNanos = nowMonoNanos
        lastUpdatedMonoNanos = nowMonoNanos
    }

    /**
     * Records a settled behind-dock luminance observation for [backdropId].
     */
    fun recordLuminanceSample(
        backdropId: String,
        luminanceTrigger: String?,
        luminanceTone: String,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GLASS_BACKDROP)) return
        val record = getOrCreateRecord(backdropId) ?: return
        record.luminanceTrigger = luminanceTrigger
        record.luminanceTone = luminanceTone
        record.updatedMonoNanos = nowMonoNanos
        lastUpdatedMonoNanos = nowMonoNanos
    }

    fun snapshot(): LiquidGlassDiagnosticSnapshot {
        if (records.isEmpty()) {
            return LiquidGlassDiagnosticSnapshot(
                backdrops = emptyMap(),
                totalFreezeCount = totalFreezeCounter.get(),
                updatedMonoNanos = lastUpdatedMonoNanos,
            )
        }
        val ordered = LinkedHashMap<String, LiquidBackdropDiagnosticEntry>(records.size)
        for (key in records.keys.sorted()) {
            records[key]?.let { ordered[key] = it.toImmutable() }
        }
        return LiquidGlassDiagnosticSnapshot(
            backdrops = ordered,
            totalFreezeCount = totalFreezeCounter.get(),
            updatedMonoNanos = lastUpdatedMonoNanos,
        )
    }

    fun reset() {
        records.clear()
        totalFreezeCounter.set(0L)
        lastUpdatedMonoNanos = 0L
    }

    private fun getOrCreateRecord(backdropId: String): MutableBackdropRecord? {
        if (backdropId.isBlank()) return null
        records[backdropId]?.let { return it }
        if (records.size >= MAX_TRACKED_BACKDROPS) {
            val oldestKey = records.entries.minByOrNull { it.value.updatedMonoNanos }?.key
            if (oldestKey != null) {
                records.remove(oldestKey)
            }
        }
        return records.computeIfAbsent(backdropId) { MutableBackdropRecord(it) }
    }
}
