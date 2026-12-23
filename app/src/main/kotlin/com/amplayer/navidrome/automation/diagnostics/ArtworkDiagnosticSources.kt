package com.amplayer.navidrome.automation.diagnostics

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSampleSink
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import com.amplayer.navidrome.core.designsystem.diagnostics.ArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.designsystem.diagnostics.CoverArtworkDiagnosticSnapshot
import com.amplayer.navidrome.core.designsystem.diagnostics.FluidArtworkDiagnosticSnapshot
import com.amplayer.navidrome.core.subsonic.diagnostics.CoverCacheDiagnosticSnapshot
import com.amplayer.navidrome.core.subsonic.diagnostics.CoverCacheDiagnosticsHook
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
private data class ArtworkCoverSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val requestGen: Long = 0L,
    val tier: String = CoverCacheDiagnosticsHook.TIER_UNKNOWN,
    val cacheHit: String = CoverCacheDiagnosticsHook.CACHE_HIT_NONE,
    val decodeMs: Long = -1L,
    val firstPaintedMs: Long = -1L,
    val hitCount: Long = 0L,
    val missCount: Long = 0L,
    val deferColdLoad: Boolean = false,
    val deferredLoadCount: Long = 0L,
    val animatedVideoCoverStatus: String = ArtworkDiagnosticsBridge.ANIMATED_VIDEO_COVER_UNAVAILABLE,
    val activeCoverKey: String? = null,
)

@Serializable
private data class ArtworkFluidSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val activeSlot: Int = 0,
    val incomingProgress: Float = 1f,
    val paletteRevision: Long = 0L,
    val seedArgb: Int = 0,
    val pipeline: String = ArtworkDiagnosticsBridge.PIPELINE_UNKNOWN,
    val coverArtId: String? = null,
    val isAchromatic: Boolean = false,
)

@Singleton
class ArtworkCoverDiagnosticSource internal constructor(
    private val cacheSnapshotProvider: () -> CoverCacheDiagnosticSnapshot = CoverCacheDiagnosticsHook::snapshot,
    private val coverStateSnapshotProvider: () -> CoverArtworkDiagnosticSnapshot = ArtworkDiagnosticsBridge::snapshotCover,
) : DiagnosticsSource, DiagnosticsFrameSourceSampler {

    @Inject
    constructor() : this(
        cacheSnapshotProvider = CoverCacheDiagnosticsHook::snapshot,
        coverStateSnapshotProvider = ArtworkDiagnosticsBridge::snapshotCover,
    )

    private class RegisteredMetricKeys(
        val requestGen: Int,
        val decodeMs: Int,
        val firstPaintedMs: Int,
        val hitCount: Int,
        val missCount: Int,
        val deferColdLoad: Int,
        val deferredLoadCount: Int,
    )

    private class ActiveSamplingSession(
        val sink: DiagnosticsFrameSampleSink,
        val keys: RegisteredMetricKeys,
    )

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_ARTWORK_COVER,
        summary = "Cover artwork cache hits, decode/first-paint latency, cold-load deferral, and animated cover status " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override val samplerId: String = SOURCE_ID

    override val requiredGateBits: Long = DiagnosticsGate.BIT_ARTWORK_COVER

    private val lock = Any()

    @Volatile
    private var activeSession: ActiveSamplingSession? = null

    override fun start(sink: DiagnosticsFrameSampleSink) {
        val session = ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        synchronized(lock) {
            activeSession = session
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
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER)) return
        val session = activeSession?.takeIf { it.sink === sink }
            ?: ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        val cache = cacheSnapshotProvider()
        val cover = coverStateSnapshotProvider()
        if (!sink.beginFrame(monoNanos = monoNanos, stepIndex = stepIndex)) return
        val k = session.keys
        sink.putMetric(k.requestGen, cache.requestGen.toFloat())
        if (cache.decodeMs >= 0L) sink.putMetric(k.decodeMs, cache.decodeMs.toFloat())
        if (cache.firstPaintedMs >= 0L) sink.putMetric(k.firstPaintedMs, cache.firstPaintedMs.toFloat())
        sink.putMetric(k.hitCount, cache.hitCount.toFloat())
        sink.putMetric(k.missCount, cache.missCount.toFloat())
        sink.putMetric(k.deferColdLoad, if (cover.deferColdLoad) 1f else 0f)
        sink.putMetric(k.deferredLoadCount, cover.deferredLoadCount.toFloat())
        sink.commitFrame()
    }

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val active = isActive()
        val cache = if (active) cacheSnapshotProvider() else null
        val cover = if (active) coverStateSnapshotProvider() else null
        val dto = ArtworkCoverSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = active,
            correlationId = correlationId,
            requestGen = cache?.requestGen ?: 0L,
            tier = cache?.tier ?: cover?.activeTier ?: CoverCacheDiagnosticsHook.TIER_UNKNOWN,
            cacheHit = cache?.cacheHit ?: CoverCacheDiagnosticsHook.CACHE_HIT_NONE,
            decodeMs = cache?.decodeMs ?: -1L,
            firstPaintedMs = cache?.firstPaintedMs ?: -1L,
            hitCount = cache?.hitCount ?: 0L,
            missCount = cache?.missCount ?: 0L,
            deferColdLoad = cover?.deferColdLoad ?: false,
            deferredLoadCount = cover?.deferredLoadCount ?: 0L,
            animatedVideoCoverStatus = cover?.animatedVideoCoverStatus
                ?: ArtworkDiagnosticsBridge.ANIMATED_VIDEO_COVER_UNAVAILABLE,
            activeCoverKey = cover?.activeCoverKey ?: cache?.lastCoverKey,
        )
        return AutomationJson.encodeToString(dto)
    }

    private fun registerKeys(sink: DiagnosticsFrameSampleSink): RegisteredMetricKeys =
        RegisteredMetricKeys(
            requestGen = sink.registerMetricKey(METRIC_REQUEST_GEN),
            decodeMs = sink.registerMetricKey(METRIC_DECODE_MS),
            firstPaintedMs = sink.registerMetricKey(METRIC_FIRST_PAINTED_MS),
            hitCount = sink.registerMetricKey(METRIC_HIT_COUNT),
            missCount = sink.registerMetricKey(METRIC_MISS_COUNT),
            deferColdLoad = sink.registerMetricKey(METRIC_DEFER_COLD_LOAD),
            deferredLoadCount = sink.registerMetricKey(METRIC_DEFERRED_LOAD_COUNT),
        )

    companion object {
        const val SOURCE_ID: String = "artwork.cover"
        const val DOMAIN: String = "artwork"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "ms/count/flag"
        val SUPPORTED_MODES: List<String> = listOf("trace", "shots", "video")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "none"

        const val METRIC_REQUEST_GEN: String = "artwork.cover.request_gen"
        const val METRIC_DECODE_MS: String = "artwork.cover.decode.ms"
        const val METRIC_FIRST_PAINTED_MS: String = "artwork.cover.first_painted.ms"
        const val METRIC_HIT_COUNT: String = "artwork.cover.hit_count"
        const val METRIC_MISS_COUNT: String = "artwork.cover.miss_count"
        const val METRIC_DEFER_COLD_LOAD: String = "artwork.cover.defer_cold_load"
        const val METRIC_DEFERRED_LOAD_COUNT: String = "artwork.cover.deferred_load_count"
    }
}

@Singleton
class ArtworkFluidDiagnosticSource internal constructor(
    private val fluidSnapshotProvider: () -> FluidArtworkDiagnosticSnapshot = ArtworkDiagnosticsBridge::snapshotFluid,
) : DiagnosticsSource, DiagnosticsFrameSourceSampler {

    @Inject
    constructor() : this(
        fluidSnapshotProvider = ArtworkDiagnosticsBridge::snapshotFluid,
    )

    private class RegisteredMetricKeys(
        val activeSlot: Int,
        val incomingProgress: Int,
        val paletteRevision: Int,
        val isAchromatic: Int,
    )

    private class ActiveSamplingSession(
        val sink: DiagnosticsFrameSampleSink,
        val keys: RegisteredMetricKeys,
    )

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_ARTWORK_FLUID,
        summary = "Fluid artwork ping-pong crossfade slot, progress, palette revision, and seed color telemetry " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override val samplerId: String = SOURCE_ID

    override val requiredGateBits: Long = DiagnosticsGate.BIT_ARTWORK_FLUID

    private val lock = Any()

    @Volatile
    private var activeSession: ActiveSamplingSession? = null

    override fun start(sink: DiagnosticsFrameSampleSink) {
        val session = ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        synchronized(lock) {
            activeSession = session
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
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_FLUID)) return
        val session = activeSession?.takeIf { it.sink === sink }
            ?: ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        val snap = fluidSnapshotProvider()
        if (!sink.beginFrame(monoNanos = monoNanos, stepIndex = stepIndex)) return
        val k = session.keys
        sink.putMetric(k.activeSlot, snap.activeSlot.toFloat())
        sink.putMetric(k.incomingProgress, snap.incomingProgress)
        sink.putMetric(k.paletteRevision, snap.paletteRevision.toFloat())
        sink.putMetric(k.isAchromatic, if (snap.isAchromatic) 1f else 0f)
        sink.commitFrame()
    }

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val active = isActive()
        val snap = if (active) fluidSnapshotProvider() else null
        val dto = ArtworkFluidSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = active,
            correlationId = correlationId,
            activeSlot = snap?.activeSlot ?: 0,
            incomingProgress = snap?.incomingProgress ?: 1f,
            paletteRevision = snap?.paletteRevision ?: 0L,
            seedArgb = snap?.seedArgb ?: 0,
            pipeline = snap?.pipeline ?: ArtworkDiagnosticsBridge.PIPELINE_UNKNOWN,
            coverArtId = snap?.coverArtId,
            isAchromatic = snap?.isAchromatic ?: false,
        )
        return AutomationJson.encodeToString(dto)
    }

    private fun registerKeys(sink: DiagnosticsFrameSampleSink): RegisteredMetricKeys =
        RegisteredMetricKeys(
            activeSlot = sink.registerMetricKey(METRIC_ACTIVE_SLOT),
            incomingProgress = sink.registerMetricKey(METRIC_INCOMING_PROGRESS),
            paletteRevision = sink.registerMetricKey(METRIC_PALETTE_REVISION),
            isAchromatic = sink.registerMetricKey(METRIC_IS_ACHROMATIC),
        )

    companion object {
        const val SOURCE_ID: String = "artwork.fluid"
        const val DOMAIN: String = "artwork"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "slot/progress/revision"
        val SUPPORTED_MODES: List<String> = listOf("trace", "shots", "video")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "none"

        const val METRIC_ACTIVE_SLOT: String = "artwork.fluid.active_slot"
        const val METRIC_INCOMING_PROGRESS: String = "artwork.fluid.incoming_progress"
        const val METRIC_PALETTE_REVISION: String = "artwork.fluid.palette_revision"
        const val METRIC_IS_ACHROMATIC: String = "artwork.fluid.is_achromatic"
    }
}
