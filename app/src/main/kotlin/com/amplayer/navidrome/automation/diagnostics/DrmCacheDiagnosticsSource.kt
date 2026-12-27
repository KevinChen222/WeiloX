package com.amplayer.navidrome.automation.diagnostics

import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import com.amplayer.navidrome.core.playback.cache.EncryptedSegmentCacheInspector
import com.amplayer.navidrome.core.playback.cache.EncryptedSegmentCacheStats
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
private data class DrmCacheDiagnosticsSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val cacheEnabled: Boolean = false,
    val prewarmAttemptCount: Long = 0L,
    val prewarmHitCount: Long = 0L,
    val prewarmDiskSkipCount: Long = 0L,
    val drmPrewarmSuccessCount: Long = 0L,
    val drmPrewarmReleaseCount: Long = 0L,
    val segmentHitCount: Long = 0L,
    val segmentMissCount: Long = 0L,
    val segmentBypassCount: Long = 0L,
    val hitRatio: Double = 0.0,
    val bytesUsed: Long = 0L,
    val quotaBytes: Long = 0L,
    val entryCount: Int = 0,
)

/**
 * Redacted L2 diagnostics source for DRM next-track prewarm and isolated encrypted HLS segment
 * caching (`playback.drm_cache`).
 *
 * Gated by [DiagnosticsGate.BIT_PLAYBACK] with zero idle overhead. Emits strictly aggregate
 * numeric counters, hit ratio, and byte usage/quota — NEVER URLs, song titles, song IDs, account
 * identifiers, tokens, cookies, or PII.
 */
@Singleton
class DrmCacheDiagnosticsSource internal constructor(
    private val statsProvider: () -> EncryptedSegmentCacheStats,
) : DiagnosticsSource {

    @Inject
    constructor(
        inspector: EncryptedSegmentCacheInspector,
    ) : this(statsProvider = inspector::stats)

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_PLAYBACK,
        summary = "Redacted DRM next-track prewarm and encrypted HLS segment cache hit/miss/bypass counts and byte usage/quota " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val active = DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)
        val snap = if (active) statsProvider() else EncryptedSegmentCacheStats()
        val dto = DrmCacheDiagnosticsSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = active,
            correlationId = correlationId,
            cacheEnabled = active && snap.isCacheEnabled,
            prewarmAttemptCount = snap.prewarmAttemptCount,
            prewarmHitCount = snap.prewarmHitCount,
            prewarmDiskSkipCount = snap.prewarmDiskSkipCount,
            drmPrewarmSuccessCount = snap.drmPrewarmSuccessCount,
            drmPrewarmReleaseCount = snap.drmPrewarmReleaseCount,
            segmentHitCount = snap.hitCount,
            segmentMissCount = snap.missCount,
            segmentBypassCount = snap.bypassCount,
            hitRatio = snap.hitRatio,
            bytesUsed = snap.bytesUsed,
            quotaBytes = snap.quotaBytes,
            entryCount = snap.entryCount,
        )
        return AutomationJson.encodeToString(dto)
    }

    companion object {
        const val SOURCE_ID: String = "playback.drm_cache"
        const val DOMAIN: String = "playback"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "count,bytes,ratio,flag"
        val SUPPORTED_MODES: List<String> = listOf("snapshot")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "redacted"
    }
}
