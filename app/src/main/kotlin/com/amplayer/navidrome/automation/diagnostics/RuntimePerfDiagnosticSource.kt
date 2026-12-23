package com.amplayer.navidrome.automation.diagnostics

import android.os.Debug
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSampleSink
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

internal data class RuntimePerfRawSample(
    val pssTotalKb: Int,
    val dalvikKb: Int,
    val nativeKb: Int,
    val graphicsKb: Int,
    val gcCountTotal: Long,
    val gcTimeMsTotal: Long,
    val blockingGcCountTotal: Long,
)

internal fun interface RuntimePerfProbe {
    fun capture(): RuntimePerfRawSample
}

private object AndroidRuntimePerfProbe : RuntimePerfProbe {
    override fun capture(): RuntimePerfRawSample {
        val memInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(memInfo)
        val graphicsKb = memInfo.getMemoryStat(STAT_SUMMARY_GRAPHICS)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val dalvikKb = memInfo.getMemoryStat(STAT_SUMMARY_JAVA_HEAP)?.toIntOrNull()?.coerceAtLeast(0)
            ?: memInfo.dalvikPss.coerceAtLeast(0)
        val nativeKb = memInfo.getMemoryStat(STAT_SUMMARY_NATIVE_HEAP)?.toIntOrNull()?.coerceAtLeast(0)
            ?: memInfo.nativePss.coerceAtLeast(0)
        val pssTotalKb = memInfo.totalPss.coerceAtLeast(0)
        val gcCount = Debug.getRuntimeStat(STAT_GC_COUNT)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val gcTimeMs = Debug.getRuntimeStat(STAT_GC_TIME)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val blockingGcCount = Debug.getRuntimeStat(STAT_BLOCKING_GC_COUNT)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        return RuntimePerfRawSample(
            pssTotalKb = pssTotalKb,
            dalvikKb = dalvikKb,
            nativeKb = nativeKb,
            graphicsKb = graphicsKb,
            gcCountTotal = gcCount,
            gcTimeMsTotal = gcTimeMs,
            blockingGcCountTotal = blockingGcCount,
        )
    }

    private const val STAT_SUMMARY_GRAPHICS: String = "summary.graphics"
    private const val STAT_SUMMARY_JAVA_HEAP: String = "summary.java-heap"
    private const val STAT_SUMMARY_NATIVE_HEAP: String = "summary.native-heap"
    private const val STAT_GC_COUNT: String = "art.gc.gc-count"
    private const val STAT_GC_TIME: String = "art.gc.gc-time"
    private const val STAT_BLOCKING_GC_COUNT: String = "art.gc.blocking-gc-count"
}

@Serializable
private data class RuntimePerfSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val sampleCount: Int = 0,
    val pssTotalKb: Int = 0,
    val dalvikKb: Int = 0,
    val nativeKb: Int = 0,
    val graphicsKb: Int = 0,
    val gcCountDelta: Long = 0L,
    val gcTimeMsDelta: Long = 0L,
    val blockingGcCountDelta: Long = 0L,
    val sessionGcCountDelta: Long = 0L,
    val sessionGcTimeMsDelta: Long = 0L,
    val sessionBlockingGcCountDelta: Long = 0L,
    val collectorOverheadUs: Long = 0L,
)

/**
 * Samples process memory (`Debug.MemoryInfo`) and ART GC runtime stat deltas strictly at step
 * boundaries inside [sampleNow] — never registers a Choreographer or UI-thread loop because
 * `Debug.getMemoryInfo` reads `/proc` and would stall 120Hz frame pacing.
 */
@Singleton
class RuntimePerfDiagnosticSource internal constructor(
    private val probe: RuntimePerfProbe = AndroidRuntimePerfProbe,
    private val nanoTimeProvider: () -> Long = System::nanoTime,
) : DiagnosticsSource, DiagnosticsFrameSourceSampler {

    @Inject
    constructor() : this(
        probe = AndroidRuntimePerfProbe,
        nanoTimeProvider = System::nanoTime,
    )

    private class RegisteredMetricKeys(
        val pssTotalKb: Int,
        val dalvikKb: Int,
        val nativeKb: Int,
        val graphicsKb: Int,
        val gcCountDelta: Int,
        val gcTimeMsDelta: Int,
        val blockingGcCountDelta: Int,
        val collectorOverheadUs: Int,
    )

    private class ActiveSamplingSession(
        val sink: DiagnosticsFrameSampleSink,
        val keys: RegisteredMetricKeys,
    )

    private data class RecordedPerfSample(
        val sampleCount: Int,
        val raw: RuntimePerfRawSample,
        val gcCountDelta: Long,
        val gcTimeMsDelta: Long,
        val blockingGcCountDelta: Long,
        val sessionGcCountDelta: Long,
        val sessionGcTimeMsDelta: Long,
        val sessionBlockingGcCountDelta: Long,
        val collectorOverheadUs: Long,
    )

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_PERF_RUNTIME,
        summary = "Step-boundary Debug.MemoryInfo PSS breakdown, ART GC stat deltas, and collector overhead " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override val samplerId: String = SOURCE_ID

    override val requiredGateBits: Long = DiagnosticsGate.BIT_PERF_RUNTIME

    private val lock = Any()

    @Volatile
    private var activeSession: ActiveSamplingSession? = null

    private var firstSampleInSession: RuntimePerfRawSample? = null
    private var previousSample: RuntimePerfRawSample? = null
    private var latestRecorded: RecordedPerfSample? = null

    override fun start(sink: DiagnosticsFrameSampleSink) {
        val session = ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        synchronized(lock) {
            activeSession = session
            firstSampleInSession = null
            previousSample = null
            latestRecorded = null
        }
    }

    override fun stop() {
        synchronized(lock) {
            activeSession = null
        }
    }

    override fun sampleNow(
        sink: DiagnosticsFrameSampleSink,
        monoNanos: Long,
        stepIndex: Int,
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PERF_RUNTIME)) return
        val session = activeSession?.takeIf { it.sink === sink }
            ?: ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        val startedNs = nanoTimeProvider()
        val raw = probe.capture()
        val collectorOverheadUs = ((nanoTimeProvider() - startedNs) / NANOS_PER_MICROSECOND).coerceAtLeast(0L)

        val recorded = synchronized(lock) {
            val baseline = firstSampleInSession ?: raw.also { firstSampleInSession = it }
            val prev = previousSample
            val gcCountDelta = if (prev != null) (raw.gcCountTotal - prev.gcCountTotal).coerceAtLeast(0L) else 0L
            val gcTimeMsDelta = if (prev != null) (raw.gcTimeMsTotal - prev.gcTimeMsTotal).coerceAtLeast(0L) else 0L
            val blockingDelta = if (prev != null) {
                (raw.blockingGcCountTotal - prev.blockingGcCountTotal).coerceAtLeast(0L)
            } else {
                0L
            }
            val nextCount = (latestRecorded?.sampleCount ?: 0) + 1
            previousSample = raw
            RecordedPerfSample(
                sampleCount = nextCount,
                raw = raw,
                gcCountDelta = gcCountDelta,
                gcTimeMsDelta = gcTimeMsDelta,
                blockingGcCountDelta = blockingDelta,
                sessionGcCountDelta = (raw.gcCountTotal - baseline.gcCountTotal).coerceAtLeast(0L),
                sessionGcTimeMsDelta = (raw.gcTimeMsTotal - baseline.gcTimeMsTotal).coerceAtLeast(0L),
                sessionBlockingGcCountDelta = (raw.blockingGcCountTotal - baseline.blockingGcCountTotal).coerceAtLeast(0L),
                collectorOverheadUs = collectorOverheadUs,
            ).also { latestRecorded = it }
        }

        if (!sink.beginFrame(monoNanos = monoNanos, stepIndex = stepIndex)) return
        val k = session.keys
        sink.putMetric(k.pssTotalKb, recorded.raw.pssTotalKb.toFloat())
        sink.putMetric(k.dalvikKb, recorded.raw.dalvikKb.toFloat())
        sink.putMetric(k.nativeKb, recorded.raw.nativeKb.toFloat())
        sink.putMetric(k.graphicsKb, recorded.raw.graphicsKb.toFloat())
        sink.putMetric(k.gcCountDelta, recorded.gcCountDelta.toFloat())
        sink.putMetric(k.gcTimeMsDelta, recorded.gcTimeMsDelta.toFloat())
        sink.putMetric(k.blockingGcCountDelta, recorded.blockingGcCountDelta.toFloat())
        sink.putMetric(k.collectorOverheadUs, recorded.collectorOverheadUs.toFloat())
        sink.commitFrame()
    }

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val active = isActive()
        val snap = if (active) synchronized(lock) { latestRecorded } else null
        val dto = RuntimePerfSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = active,
            correlationId = correlationId,
            sampleCount = snap?.sampleCount ?: 0,
            pssTotalKb = snap?.raw?.pssTotalKb ?: 0,
            dalvikKb = snap?.raw?.dalvikKb ?: 0,
            nativeKb = snap?.raw?.nativeKb ?: 0,
            graphicsKb = snap?.raw?.graphicsKb ?: 0,
            gcCountDelta = snap?.gcCountDelta ?: 0L,
            gcTimeMsDelta = snap?.gcTimeMsDelta ?: 0L,
            blockingGcCountDelta = snap?.blockingGcCountDelta ?: 0L,
            sessionGcCountDelta = snap?.sessionGcCountDelta ?: 0L,
            sessionGcTimeMsDelta = snap?.sessionGcTimeMsDelta ?: 0L,
            sessionBlockingGcCountDelta = snap?.sessionBlockingGcCountDelta ?: 0L,
            collectorOverheadUs = snap?.collectorOverheadUs ?: 0L,
        )
        return AutomationJson.encodeToString(dto)
    }

    private fun registerKeys(sink: DiagnosticsFrameSampleSink): RegisteredMetricKeys =
        RegisteredMetricKeys(
            pssTotalKb = sink.registerMetricKey(METRIC_PSS_TOTAL_KB),
            dalvikKb = sink.registerMetricKey(METRIC_DALVIK_KB),
            nativeKb = sink.registerMetricKey(METRIC_NATIVE_KB),
            graphicsKb = sink.registerMetricKey(METRIC_GRAPHICS_KB),
            gcCountDelta = sink.registerMetricKey(METRIC_GC_COUNT_DELTA),
            gcTimeMsDelta = sink.registerMetricKey(METRIC_GC_TIME_MS_DELTA),
            blockingGcCountDelta = sink.registerMetricKey(METRIC_BLOCKING_GC_COUNT_DELTA),
            collectorOverheadUs = sink.registerMetricKey(METRIC_COLLECTOR_OVERHEAD_US),
        )

    companion object {
        const val SOURCE_ID: String = "perf.runtime"
        const val DOMAIN: String = "performance"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "kb/ms/us/count"
        val SUPPORTED_MODES: List<String> = listOf("trace", "shots", "video")
        const val COST_TIER: String = "medium"
        const val SENSITIVITY_LEVEL: String = "none"

        const val METRIC_PSS_TOTAL_KB: String = "perf.runtime.pss_total.kb"
        const val METRIC_DALVIK_KB: String = "perf.runtime.dalvik.kb"
        const val METRIC_NATIVE_KB: String = "perf.runtime.native.kb"
        const val METRIC_GRAPHICS_KB: String = "perf.runtime.graphics.kb"
        const val METRIC_GC_COUNT_DELTA: String = "perf.runtime.gc_count.delta"
        const val METRIC_GC_TIME_MS_DELTA: String = "perf.runtime.gc_time.ms.delta"
        const val METRIC_BLOCKING_GC_COUNT_DELTA: String = "perf.runtime.blocking_gc_count.delta"
        const val METRIC_COLLECTOR_OVERHEAD_US: String = "perf.runtime.collector_overhead.us"

        private const val NANOS_PER_MICROSECOND: Long = 1_000L
    }
}
