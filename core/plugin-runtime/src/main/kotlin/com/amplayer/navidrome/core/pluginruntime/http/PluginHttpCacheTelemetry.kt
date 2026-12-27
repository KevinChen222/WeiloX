package com.amplayer.navidrome.core.pluginruntime.http

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Redacted cache outcome classification recorded for plugin HTTP requests.
 */
enum class PluginHttpCacheOutcome(val wireName: String) {
    HIT("hit"),
    REVALIDATED("revalidated"),
    MISS("miss"),
    BYPASS("bypass"),
}

/**
 * Redacted aggregate HTTP cache counters and disk byte usage for a single
 * `(pluginId, accountScopeHash)` partition. Never includes URLs, paths, tokens, cookies, or raw account IDs.
 */
data class PluginHttpCacheScopeMetrics(
    val pluginId: String,
    val accountScopeHash: String,
    val hitCount: Long = 0L,
    val revalidatedCount: Long = 0L,
    val missCount: Long = 0L,
    val bypassCount: Long = 0L,
    val bytesUsed: Long = 0L,
)

/**
 * Redacted process-wide telemetry snapshot for [PluginReadOnlyHttpCacheManager].
 */
data class PluginHttpCacheTelemetrySnapshot(
    val totalHitCount: Long = 0L,
    val totalRevalidatedCount: Long = 0L,
    val totalMissCount: Long = 0L,
    val totalBypassCount: Long = 0L,
    val totalBytesUsed: Long = 0L,
    val maxBytesPerScope: Long = PluginReadOnlyHttpCacheManager.DEFAULT_MAX_BYTES_PER_SCOPE,
    val maxTotalBytes: Long = PluginReadOnlyHttpCacheManager.DEFAULT_MAX_TOTAL_BYTES,
    val openScopeCount: Int = 0,
    val scopes: List<PluginHttpCacheScopeMetrics> = emptyList(),
) {
    val hitRatio: Double
        get() {
            val cacheableTotal = totalHitCount + totalRevalidatedCount + totalMissCount
            return if (cacheableTotal > 0L) {
                (totalHitCount + totalRevalidatedCount).toDouble() / cacheableTotal.toDouble()
            } else {
                0.0
            }
        }
}

internal class PluginHttpCacheTelemetryStore {

    private data class ScopeKey(val pluginId: String, val accountScopeHash: String)

    private class ScopeCounters {
        val hit = AtomicLong(0L)
        val revalidated = AtomicLong(0L)
        val miss = AtomicLong(0L)
        val bypass = AtomicLong(0L)
    }

    private val perScope = ConcurrentHashMap<ScopeKey, ScopeCounters>()

    fun record(pluginId: String, accountScopeHash: String, outcome: PluginHttpCacheOutcome) {
        val key = ScopeKey(pluginId, accountScopeHash)
        val counters = perScope[key] ?: run {
            if (perScope.size >= MAX_TRACKED_SCOPES) return
            perScope.computeIfAbsent(key) { ScopeCounters() }
        }
        when (outcome) {
            PluginHttpCacheOutcome.HIT -> counters.hit.incrementAndGet()
            PluginHttpCacheOutcome.REVALIDATED -> counters.revalidated.incrementAndGet()
            PluginHttpCacheOutcome.MISS -> counters.miss.incrementAndGet()
            PluginHttpCacheOutcome.BYPASS -> counters.bypass.incrementAndGet()
        }
    }

    fun clearScope(pluginId: String, accountScopeHash: String) {
        perScope.remove(ScopeKey(pluginId, accountScopeHash))
    }

    fun clearPlugin(pluginId: String) {
        perScope.keys.removeIf { it.pluginId == pluginId }
    }

    fun clearAll() {
        perScope.clear()
    }

    fun snapshot(
        openScopeCount: Int,
        maxBytesPerScope: Long,
        maxTotalBytes: Long,
        totalBytesUsed: Long,
        scopeBytesLookup: (pluginId: String, accountScopeHash: String) -> Long,
    ): PluginHttpCacheTelemetrySnapshot {
        var totalHit = 0L
        var totalRevalidated = 0L
        var totalMiss = 0L
        var totalBypass = 0L
        val rows = perScope.entries
            .sortedWith(compareBy<Map.Entry<ScopeKey, ScopeCounters>>({ it.key.pluginId }, { it.key.accountScopeHash }))
            .map { (key, counters) ->
                val hit = counters.hit.get()
                val revalidated = counters.revalidated.get()
                val miss = counters.miss.get()
                val bypass = counters.bypass.get()
                totalHit += hit
                totalRevalidated += revalidated
                totalMiss += miss
                totalBypass += bypass
                PluginHttpCacheScopeMetrics(
                    pluginId = key.pluginId,
                    accountScopeHash = key.accountScopeHash,
                    hitCount = hit,
                    revalidatedCount = revalidated,
                    missCount = miss,
                    bypassCount = bypass,
                    bytesUsed = scopeBytesLookup(key.pluginId, key.accountScopeHash),
                )
            }
        return PluginHttpCacheTelemetrySnapshot(
            totalHitCount = totalHit,
            totalRevalidatedCount = totalRevalidated,
            totalMissCount = totalMiss,
            totalBypassCount = totalBypass,
            totalBytesUsed = totalBytesUsed,
            maxBytesPerScope = maxBytesPerScope,
            maxTotalBytes = maxTotalBytes,
            openScopeCount = openScopeCount,
            scopes = rows,
        )
    }

    companion object {
        private const val MAX_TRACKED_SCOPES: Int = 128
    }
}
