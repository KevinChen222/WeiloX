package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginRateLimitSnapshot
import com.amplayer.navidrome.core.source.RetryAfterResolution
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Process-wide plugin rate-limit ledger, per-(pluginId, accountScopeKey) Agent serial lock,
 * and short-TTL single-flight read coalescer.
 *
 * Full server `Retry-After` cooldown windows are preserved without truncation so outbound
 * traffic stays halted for the entire server-mandated window regardless of individual task
 * wait limits.
 */
class PluginRateLimitStateStore(
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val readCoalesceTtlMs: Long = DEFAULT_READ_COALESCE_TTL_MS,
) : PluginRateLimitInspector {

    private data class CooldownEntry(
        val cooldownUntilMs: Long = 0L,
        val unknownRecovery: Boolean = false,
        val reason: String? = null,
        val recordedAtMs: Long = 0L,
    )

    private data class CachedReadEntry(
        val response: PluginHttpResponse,
        val expiresAtMs: Long,
    )

    private val pluginCooldowns = ConcurrentHashMap<String, CooldownEntry>()
    private val endpointCooldowns = ConcurrentHashMap<String, CooldownEntry>()
    private val agentSerialMutexes = ConcurrentHashMap<String, Mutex>()
    private val inFlightReads = ConcurrentHashMap<String, CompletableDeferred<PluginHttpResponse>>()
    private val shortTtlReads = ConcurrentHashMap<String, CachedReadEntry>()

    override fun isCoolingDown(pluginId: String, endpointKey: String?): Boolean =
        rateLimitSnapshot(pluginId, endpointKey).isCoolingDown

    override fun rateLimitSnapshot(pluginId: String, endpointKey: String?): PluginRateLimitSnapshot {
        val pluginKey = normalizePluginId(pluginId)
        val nowMs = clockMs()
        val pluginEntry = activeEntryOrNull(pluginCooldowns[pluginKey], nowMs)
        val normalizedEndpoint = endpointKey?.trim()?.takeIf { it.isNotEmpty() }
        val endpointEntry = if (normalizedEndpoint != null) {
            activeEntryOrNull(endpointCooldowns["$pluginKey|$normalizedEndpoint"], nowMs)
        } else {
            null
        }
        val pluginRemaining = pluginEntry?.let { (it.cooldownUntilMs - nowMs).coerceAtLeast(0L) } ?: 0L
        val endpointRemaining = endpointEntry?.let { (it.cooldownUntilMs - nowMs).coerceAtLeast(0L) } ?: 0L
        val remaining = maxOf(pluginRemaining, endpointRemaining)
        val unknown = (pluginEntry?.unknownRecovery == true) || (endpointEntry?.unknownRecovery == true)
        val reason = endpointEntry?.reason ?: pluginEntry?.reason
        return PluginRateLimitSnapshot(
            pluginId = pluginKey,
            isCoolingDown = unknown || remaining > 0L,
            remainingCooldownMs = remaining,
            unknownRecovery = unknown,
            reason = reason,
        )
    }

    fun recordRateLimited(
        pluginId: String,
        endpointKey: String? = null,
        resolution: RetryAfterResolution = RetryAfterResolution.Unknown,
        reason: String? = null,
    ): PluginRateLimitSnapshot {
        val pluginKey = normalizePluginId(pluginId)
        val nowMs = clockMs()
        pluginCooldowns.compute(pluginKey) { _, existing ->
            mergeEntry(existing, nowMs, resolution, reason)
        }
        val normalizedEndpoint = endpointKey?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedEndpoint != null) {
            endpointCooldowns.compute("$pluginKey|$normalizedEndpoint") { _, existing ->
                mergeEntry(existing, nowMs, resolution, reason)
            }
        }
        return rateLimitSnapshot(pluginKey, normalizedEndpoint)
    }

    fun clearPlugin(pluginId: String) {
        val pluginKey = normalizePluginId(pluginId)
        val prefix = "$pluginKey|"
        pluginCooldowns.remove(pluginKey)
        endpointCooldowns.keys.removeIf { it.startsWith(prefix) }
        agentSerialMutexes.keys.removeIf { it.startsWith(prefix) }
        shortTtlReads.keys.removeIf { it.startsWith(prefix) }
    }

    suspend fun <T> withAgentSerialLock(
        pluginId: String,
        accountScopeKey: String?,
        block: suspend () -> T,
    ): T {
        val mutexKey = "${normalizePluginId(pluginId)}|${accountScopeKey?.trim().orEmpty()}"
        val mutex = agentSerialMutexes.computeIfAbsent(mutexKey) { Mutex() }
        return mutex.withLock { block() }
    }

    suspend fun coalesceRead(
        coalesceKey: String,
        fetcher: suspend () -> PluginHttpResponse,
    ): PluginHttpResponse {
        val nowMs = clockMs()
        shortTtlReads[coalesceKey]?.let { cached ->
            if (cached.expiresAtMs > nowMs) {
                return cached.response
            }
            shortTtlReads.remove(coalesceKey, cached)
        }

        val candidate = CompletableDeferred<PluginHttpResponse>()
        val existing = inFlightReads.putIfAbsent(coalesceKey, candidate)
        if (existing != null) {
            return existing.await()
        }

        return try {
            val response = fetcher()
            if (readCoalesceTtlMs > 0L && response.error == null && response.status in 200..299) {
                trimShortTtlCacheIfNeeded(clockMs())
                shortTtlReads[coalesceKey] = CachedReadEntry(
                    response = response,
                    expiresAtMs = addDurationSafely(clockMs(), readCoalesceTtlMs),
                )
            }
            candidate.complete(response)
            response
        } catch (t: Throwable) {
            candidate.completeExceptionally(t)
            if (t is CancellationException) throw t
            throw t
        } finally {
            inFlightReads.remove(coalesceKey, candidate)
        }
    }

    private fun trimShortTtlCacheIfNeeded(nowMs: Long) {
        if (shortTtlReads.size < MAX_SHORT_TTL_CACHE_ENTRIES) return
        shortTtlReads.entries.removeIf { it.value.expiresAtMs <= nowMs }
        if (shortTtlReads.size >= MAX_SHORT_TTL_CACHE_ENTRIES) {
            val toDrop = shortTtlReads.entries
                .sortedBy { it.value.expiresAtMs }
                .take(shortTtlReads.size - MAX_SHORT_TTL_CACHE_ENTRIES + 1)
            for (entry in toDrop) {
                shortTtlReads.remove(entry.key, entry.value)
            }
        }
    }

    private fun activeEntryOrNull(entry: CooldownEntry?, nowMs: Long): CooldownEntry? {
        if (entry == null) return null
        return if (entry.unknownRecovery || entry.cooldownUntilMs > nowMs) entry else null
    }

    private fun mergeEntry(
        existing: CooldownEntry?,
        nowMs: Long,
        resolution: RetryAfterResolution,
        reason: String?,
    ): CooldownEntry {
        val prevUntil = existing?.cooldownUntilMs?.takeIf { it > nowMs } ?: 0L
        return when (resolution) {
            is RetryAfterResolution.Known -> {
                val nextUntil = addDurationSafely(nowMs, resolution.durationMs)
                CooldownEntry(
                    cooldownUntilMs = maxOf(prevUntil, nextUntil),
                    unknownRecovery = false,
                    reason = reason ?: existing?.reason,
                    recordedAtMs = nowMs,
                )
            }
            RetryAfterResolution.Unknown -> {
                if (prevUntil > nowMs && existing?.unknownRecovery == false) {
                    // Preserve an already-armed authoritative Known cooldown if a downstream script
                    // re-throws RATE_LIMITED without forwarding the server's Retry-After duration.
                    existing.copy(reason = reason ?: existing.reason)
                } else {
                    CooldownEntry(
                        cooldownUntilMs = prevUntil,
                        unknownRecovery = true,
                        reason = reason ?: existing?.reason ?: DEFAULT_UNKNOWN_REASON,
                        recordedAtMs = nowMs,
                    )
                }
            }
        }
    }

    companion object {
        const val DEFAULT_READ_COALESCE_TTL_MS: Long = 2_000L
        private const val MAX_SHORT_TTL_CACHE_ENTRIES: Int = 64
        private const val DEFAULT_UNKNOWN_REASON: String =
            "Rate limited without a valid Retry-After recovery window"
        private val NUMERIC_SEGMENT_REGEX = Regex("^\\d+$")
        private val HEX_OR_UUID_SEGMENT_REGEX = Regex("^[0-9a-fA-F-]{12,}$")

        fun normalizePluginId(pluginId: String): String =
            pluginId.trim().ifEmpty { "_default" }

        fun parseRetryAfter(headerValue: String?, nowMs: Long): RetryAfterResolution {
            val raw = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return RetryAfterResolution.Unknown
            raw.toLongOrNull()?.let { seconds ->
                if (seconds < 0L) return RetryAfterResolution.Unknown
                val durationMs = if (seconds >= Long.MAX_VALUE / 1_000L) {
                    Long.MAX_VALUE
                } else {
                    seconds * 1_000L
                }
                return RetryAfterResolution.Known(durationMs)
            }
            return try {
                val targetMs = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant()
                    .toEpochMilli()
                RetryAfterResolution.Known((targetMs - nowMs).coerceAtLeast(0L))
            } catch (_: DateTimeParseException) {
                RetryAfterResolution.Unknown
            }
        }

        fun buildEndpointKey(
            accountScopeKey: String?,
            host: String?,
            encodedPath: String?,
            endpointTag: String? = null,
        ): String? {
            val accountPart = accountScopeKey?.trim().orEmpty()
            val cleanHost = host?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            if (cleanHost != null) {
                val bucket = normalizePathBucket(encodedPath)
                return "$accountPart|$cleanHost$bucket"
            }
            val cleanTag = endpointTag?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
                ?: return null
            return "$accountPart|tag:$cleanTag"
        }

        fun buildReadCoalesceKey(
            pluginId: String,
            accountScopeKey: String?,
            method: String,
            url: String,
            headers: Map<String, String>,
        ): String {
            val sortedHeaders = if (headers.isEmpty()) {
                ""
            } else {
                headers.entries
                    .map { (k, v) -> "${k.trim().lowercase(Locale.ROOT)}=${v.trim()}" }
                    .sorted()
                    .joinToString("&")
            }
            return "${normalizePluginId(pluginId)}|${accountScopeKey?.trim().orEmpty()}|$method|$url|$sortedHeaders"
        }

        internal fun normalizePathBucket(encodedPath: String?): String {
            val raw = encodedPath?.trim().orEmpty()
            if (raw.isEmpty() || raw == "/") return "/"
            val normalized = raw.split('/')
                .filter { it.isNotEmpty() }
                .take(3)
                .map { segment ->
                    when {
                        NUMERIC_SEGMENT_REGEX.matches(segment) -> ":id"
                        HEX_OR_UUID_SEGMENT_REGEX.matches(segment) -> ":id"
                        else -> segment.lowercase(Locale.ROOT)
                    }
                }
            return if (normalized.isEmpty()) "/" else "/" + normalized.joinToString("/")
        }

        private fun addDurationSafely(baseMs: Long, durationMs: Long): Long =
            if (durationMs >= Long.MAX_VALUE - baseMs) Long.MAX_VALUE else baseMs + durationMs
    }
}
