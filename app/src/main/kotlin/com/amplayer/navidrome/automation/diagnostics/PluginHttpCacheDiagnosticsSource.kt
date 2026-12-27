package com.amplayer.navidrome.automation.diagnostics

import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpCacheTelemetrySnapshot
import com.amplayer.navidrome.core.pluginruntime.http.PluginReadOnlyHttpCacheManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
private data class PluginHttpCacheScopeDto(
    val pluginId: String,
    val accountScopeHash: String,
    val hitCount: Long = 0L,
    val revalidatedCount: Long = 0L,
    val missCount: Long = 0L,
    val bypassCount: Long = 0L,
    val bytesUsed: Long = 0L,
)

@Serializable
private data class PluginHttpCacheDiagnosticsSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val totalHitCount: Long = 0L,
    val totalRevalidatedCount: Long = 0L,
    val totalMissCount: Long = 0L,
    val totalBypassCount: Long = 0L,
    val hitRatio: Double = 0.0,
    val totalBytesUsed: Long = 0L,
    val maxBytesPerScope: Long = 0L,
    val maxTotalBytes: Long = 0L,
    val openScopeCount: Int = 0,
    val scopes: List<PluginHttpCacheScopeDto> = emptyList(),
)

/**
 * Redacted L2 diagnostics source for isolated read-only plugin HTTP disk caching (`plugin.http_cache`).
 *
 * Gated by [DiagnosticsGate.BIT_PLUGIN_SANDBOX] with zero disk scans when gated off. Reports only
 * per-`(pluginId, accountScopeHash)` aggregate hit/revalidated/miss/bypass counts and byte usage —
 * NEVER URLs, tokens, cookies, file paths, or raw account identifiers.
 */
@Singleton
class PluginHttpCacheDiagnosticsSource internal constructor(
    private val snapshotProvider: () -> PluginHttpCacheTelemetrySnapshot,
) : DiagnosticsSource {

    @Inject
    constructor(
        httpCacheManager: PluginReadOnlyHttpCacheManager,
    ) : this(snapshotProvider = httpCacheManager::telemetrySnapshot)

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_PLUGIN_SANDBOX,
        summary = "Redacted plugin read-only HTTP cache per-(pluginId, accountScopeHash) hit/revalidated/miss/bypass counts and byte usage " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val active = DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLUGIN_SANDBOX)
        val snap = if (active) snapshotProvider() else PluginHttpCacheTelemetrySnapshot()
        val dto = PluginHttpCacheDiagnosticsSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = active,
            correlationId = correlationId,
            totalHitCount = if (active) snap.totalHitCount else 0L,
            totalRevalidatedCount = if (active) snap.totalRevalidatedCount else 0L,
            totalMissCount = if (active) snap.totalMissCount else 0L,
            totalBypassCount = if (active) snap.totalBypassCount else 0L,
            hitRatio = if (active) snap.hitRatio else 0.0,
            totalBytesUsed = if (active) snap.totalBytesUsed else 0L,
            maxBytesPerScope = if (active) snap.maxBytesPerScope else 0L,
            maxTotalBytes = if (active) snap.maxTotalBytes else 0L,
            openScopeCount = if (active) snap.openScopeCount else 0,
            scopes = if (active) {
                snap.scopes.map { row ->
                    PluginHttpCacheScopeDto(
                        pluginId = row.pluginId,
                        accountScopeHash = row.accountScopeHash,
                        hitCount = row.hitCount,
                        revalidatedCount = row.revalidatedCount,
                        missCount = row.missCount,
                        bypassCount = row.bypassCount,
                        bytesUsed = row.bytesUsed,
                    )
                }
            } else {
                emptyList()
            },
        )
        return AutomationJson.encodeToString(dto)
    }

    companion object {
        const val SOURCE_ID: String = "plugin.http_cache"
        const val DOMAIN: String = "plugin"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "count,bytes,ratio,hash"
        val SUPPORTED_MODES: List<String> = listOf("snapshot")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "redacted"
    }
}
