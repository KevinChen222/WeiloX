package com.amplayer.navidrome.automation.diagnostics

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSampleSink
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.diagnostics.PlaybackDiagnosticSnapshot
import com.amplayer.navidrome.core.playback.diagnostics.PlaybackDiagnosticsBridge
import com.amplayer.navidrome.core.source.NoOpPluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginDiagnosticCorrelationScope
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
private data class PlaybackCoreSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val queueItemId: String? = null,
    val queueIndex: Int = -1,
    val queueSize: Int = 0,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val decoderMode: String? = null,
    val xRunCount: Int = 0,
    val resolvedQualityTier: String? = null,
    val errorCode: String? = null,
    val hasError: Boolean = false,
)

@Serializable
private data class PluginCooldownEntryDto(
    val pluginId: String,
    val remainingCooldownMs: Long,
    val unknownRecovery: Boolean = false,
    val reason: String? = null,
)

@Serializable
private data class PluginRuntimeSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val stepId: String? = null,
    val pluginRuntimeBound: Boolean = false,
    val installedCount: Int = 0,
    val enabledCount: Int = 0,
    val coolingDownCount: Int = 0,
    val maxRemainingCooldownMs: Long = 0L,
    val authRevision: Long = 0L,
    val activeCooldowns: List<PluginCooldownEntryDto> = emptyList(),
)

@Singleton
class PlaybackCoreDiagnosticSource internal constructor(
    private val playbackStateProvider: () -> PlaybackUiState,
    private val bridgeSnapshotProvider: () -> PlaybackDiagnosticSnapshot = PlaybackDiagnosticsBridge::snapshot,
) : DiagnosticsSource, DiagnosticsFrameSourceSampler {

    @Inject
    constructor(
        playbackController: PlaybackController,
    ) : this(
        playbackStateProvider = { playbackController.playbackState.value },
        bridgeSnapshotProvider = PlaybackDiagnosticsBridge::snapshot,
    )

    private class RegisteredMetricKeys(
        val queueIndex: Int,
        val queueSize: Int,
        val isPlaying: Int,
        val isBuffering: Int,
        val xRunCount: Int,
        val hasError: Int,
    )

    private class ActiveSamplingSession(
        val sink: DiagnosticsFrameSampleSink,
        val keys: RegisteredMetricKeys,
    )

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_PLAYBACK,
        summary = "Playback queue position, play/buffering flags, decoder/quality tier, xRun count, and error codes " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override val samplerId: String = SOURCE_ID

    override val requiredGateBits: Long = DiagnosticsGate.BIT_PLAYBACK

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
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)) return
        val session = activeSession?.takeIf { it.sink === sink }
            ?: ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        val snap = resolveMergedSnapshot()
        if (!sink.beginFrame(monoNanos = monoNanos, stepIndex = stepIndex)) return
        val k = session.keys
        sink.putMetric(k.queueIndex, snap.queueIndex.toFloat())
        sink.putMetric(k.queueSize, snap.queueSize.toFloat())
        sink.putMetric(k.isPlaying, if (snap.isPlaying) 1f else 0f)
        sink.putMetric(k.isBuffering, if (snap.isBuffering) 1f else 0f)
        sink.putMetric(k.xRunCount, (snap.xRunCount ?: 0).toFloat())
        sink.putMetric(k.hasError, if (snap.errorCode != null) 1f else 0f)
        sink.commitFrame()
    }

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val active = isActive()
        val snap = if (active) resolveMergedSnapshot() else null
        val dto = PlaybackCoreSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = active,
            correlationId = correlationId,
            queueItemId = snap?.queueItemId,
            queueIndex = snap?.queueIndex ?: -1,
            queueSize = snap?.queueSize ?: 0,
            isPlaying = snap?.isPlaying ?: false,
            isBuffering = snap?.isBuffering ?: false,
            decoderMode = snap?.decoderMode,
            xRunCount = snap?.xRunCount ?: 0,
            resolvedQualityTier = snap?.resolvedQualityTier,
            errorCode = snap?.errorCode,
            hasError = snap?.errorCode != null,
        )
        return AutomationJson.encodeToString(dto)
    }

    private fun resolveMergedSnapshot(): PlaybackDiagnosticSnapshot {
        val live = PlaybackDiagnosticsBridge.extractSnapshot(playbackStateProvider())
        val recorded = bridgeSnapshotProvider()
        val useRecordedQueue = live.queueSize == 0 && live.queueItemId == null && recorded.updatedMonoNanos > 0L
        return PlaybackDiagnosticSnapshot(
            queueItemId = live.queueItemId ?: recorded.queueItemId,
            queueIndex = if (useRecordedQueue) recorded.queueIndex else live.queueIndex,
            queueSize = if (useRecordedQueue) recorded.queueSize else live.queueSize,
            isPlaying = if (useRecordedQueue) recorded.isPlaying else live.isPlaying,
            isBuffering = if (useRecordedQueue) recorded.isBuffering else live.isBuffering,
            decoderMode = live.decoderMode ?: recorded.decoderMode,
            xRunCount = live.xRunCount ?: recorded.xRunCount,
            resolvedQualityTier = live.resolvedQualityTier ?: recorded.resolvedQualityTier,
            errorCode = live.errorCode ?: recorded.errorCode,
            updatedMonoNanos = maxOf(live.updatedMonoNanos, recorded.updatedMonoNanos),
        )
    }

    private fun registerKeys(sink: DiagnosticsFrameSampleSink): RegisteredMetricKeys =
        RegisteredMetricKeys(
            queueIndex = sink.registerMetricKey(METRIC_QUEUE_INDEX),
            queueSize = sink.registerMetricKey(METRIC_QUEUE_SIZE),
            isPlaying = sink.registerMetricKey(METRIC_IS_PLAYING),
            isBuffering = sink.registerMetricKey(METRIC_IS_BUFFERING),
            xRunCount = sink.registerMetricKey(METRIC_XRUN_COUNT),
            hasError = sink.registerMetricKey(METRIC_HAS_ERROR),
        )

    companion object {
        const val SOURCE_ID: String = "playback.core"
        const val DOMAIN: String = "playback"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "index/count/flag"
        val SUPPORTED_MODES: List<String> = listOf("trace", "shots", "video")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "none"

        const val METRIC_QUEUE_INDEX: String = "playback.core.queue_index"
        const val METRIC_QUEUE_SIZE: String = "playback.core.queue_size"
        const val METRIC_IS_PLAYING: String = "playback.core.is_playing"
        const val METRIC_IS_BUFFERING: String = "playback.core.is_buffering"
        const val METRIC_XRUN_COUNT: String = "playback.core.xrun_count"
        const val METRIC_HAS_ERROR: String = "playback.core.has_error"
    }
}

@Singleton
class PluginRuntimeDiagnosticSource internal constructor(
    private val pluginManager: PluginManager?,
    private val rateLimitInspector: PluginRateLimitInspector,
    private val stepIdProvider: () -> String? = { PluginDiagnosticCorrelationScope.current()?.stepId },
) : DiagnosticsSource, DiagnosticsFrameSourceSampler {

    @Inject
    constructor(
        optionalPluginManager: Optional<PluginManager>,
        optionalRateLimitInspector: Optional<PluginRateLimitInspector>,
    ) : this(
        pluginManager = optionalPluginManager.orElse(null),
        rateLimitInspector = optionalRateLimitInspector.orElse(NoOpPluginRateLimitInspector),
    )

    private class RegisteredMetricKeys(
        val installedCount: Int,
        val enabledCount: Int,
        val coolingDownCount: Int,
        val maxRemainingCooldownMs: Int,
        val authRevision: Int,
    )

    private class ActiveSamplingSession(
        val sink: DiagnosticsFrameSampleSink,
        val keys: RegisteredMetricKeys,
    )

    private data class PluginRuntimeSample(
        val installedCount: Int,
        val enabledCount: Int,
        val coolingDownCount: Int,
        val maxRemainingCooldownMs: Long,
        val authRevision: Long,
        val activeCooldowns: List<PluginCooldownEntryDto>,
        val stepId: String?,
    )

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_PLUGIN_SANDBOX,
        summary = "Installed plugin counts, auth revision, and active rate-limit cooldowns correlated by stepId " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override val samplerId: String = SOURCE_ID

    override val requiredGateBits: Long = DiagnosticsGate.BIT_PLUGIN_SANDBOX

    private val lock = Any()

    @Volatile
    private var activeSession: ActiveSamplingSession? = null

    @Volatile
    private var lastObservedStepId: String? = null

    override fun start(sink: DiagnosticsFrameSampleSink) {
        val session = ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        synchronized(lock) {
            activeSession = session
            lastObservedStepId = null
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
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLUGIN_SANDBOX)) return
        val session = activeSession?.takeIf { it.sink === sink }
            ?: ActiveSamplingSession(sink = sink, keys = registerKeys(sink))
        val effectiveStepId = stepIdProvider() ?: stepIndex.takeIf { it >= 0 }?.let { "step-$it" }
        if (effectiveStepId != null) {
            lastObservedStepId = effectiveStepId
        }
        val sample = captureSample(effectiveStepId)
        if (!sink.beginFrame(monoNanos = monoNanos, stepIndex = stepIndex)) return
        val k = session.keys
        sink.putMetric(k.installedCount, sample.installedCount.toFloat())
        sink.putMetric(k.enabledCount, sample.enabledCount.toFloat())
        sink.putMetric(k.coolingDownCount, sample.coolingDownCount.toFloat())
        sink.putMetric(k.maxRemainingCooldownMs, sample.maxRemainingCooldownMs.toFloat())
        sink.putMetric(k.authRevision, sample.authRevision.toFloat())
        sink.commitFrame()
    }

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val active = isActive()
        val effectiveStepId = stepIdProvider() ?: lastObservedStepId
        val sample = if (active) captureSample(effectiveStepId) else null
        val dto = PluginRuntimeSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = active,
            correlationId = correlationId ?: PluginDiagnosticCorrelationScope.current()?.requestId,
            stepId = sample?.stepId,
            pluginRuntimeBound = pluginManager != null,
            installedCount = sample?.installedCount ?: 0,
            enabledCount = sample?.enabledCount ?: 0,
            coolingDownCount = sample?.coolingDownCount ?: 0,
            maxRemainingCooldownMs = sample?.maxRemainingCooldownMs ?: 0L,
            authRevision = sample?.authRevision ?: 0L,
            activeCooldowns = sample?.activeCooldowns.orEmpty(),
        )
        return AutomationJson.encodeToString(dto)
    }

    private fun captureSample(stepId: String?): PluginRuntimeSample {
        val installed = pluginManager?.installedPlugins?.value.orEmpty()
        val authRevision = pluginManager?.authRevision?.value ?: 0L
        var enabledCount = 0
        var maxCooldownMs = 0L
        val cooldowns = ArrayList<PluginCooldownEntryDto>()
        for (plugin in installed) {
            if (plugin.enabled) enabledCount++
            val rateSnap = rateLimitInspector.rateLimitSnapshot(plugin.pluginId)
            if (rateSnap.isCoolingDown) {
                val remaining = rateSnap.remainingCooldownMs.coerceAtLeast(0L)
                if (remaining > maxCooldownMs) maxCooldownMs = remaining
                cooldowns += PluginCooldownEntryDto(
                    pluginId = plugin.pluginId,
                    remainingCooldownMs = remaining,
                    unknownRecovery = rateSnap.unknownRecovery,
                    reason = rateSnap.reason,
                )
            }
        }
        return PluginRuntimeSample(
            installedCount = installed.size,
            enabledCount = enabledCount,
            coolingDownCount = cooldowns.size,
            maxRemainingCooldownMs = maxCooldownMs,
            authRevision = authRevision,
            activeCooldowns = cooldowns,
            stepId = stepId,
        )
    }

    private fun registerKeys(sink: DiagnosticsFrameSampleSink): RegisteredMetricKeys =
        RegisteredMetricKeys(
            installedCount = sink.registerMetricKey(METRIC_INSTALLED_COUNT),
            enabledCount = sink.registerMetricKey(METRIC_ENABLED_COUNT),
            coolingDownCount = sink.registerMetricKey(METRIC_COOLING_DOWN_COUNT),
            maxRemainingCooldownMs = sink.registerMetricKey(METRIC_MAX_COOLDOWN_MS),
            authRevision = sink.registerMetricKey(METRIC_AUTH_REVISION),
        )

    companion object {
        const val SOURCE_ID: String = "plugin.runtime"
        const val DOMAIN: String = "plugin"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "count/ms/revision"
        val SUPPORTED_MODES: List<String> = listOf("trace", "shots", "video")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "redacted"

        const val METRIC_INSTALLED_COUNT: String = "plugin.runtime.installed_count"
        const val METRIC_ENABLED_COUNT: String = "plugin.runtime.enabled_count"
        const val METRIC_COOLING_DOWN_COUNT: String = "plugin.runtime.cooling_down_count"
        const val METRIC_MAX_COOLDOWN_MS: String = "plugin.runtime.max_cooldown.ms"
        const val METRIC_AUTH_REVISION: String = "plugin.runtime.auth_revision"
    }
}
