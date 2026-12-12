package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.source.PluginRequestPolicy
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * Per-plugin concurrency semaphore, `minRequestIntervalMs` dispatch pacing, and capped HTTP 429
 * `Retry-After` cooldown controller for [OkHttpPluginHttpProxy].
 */
internal class PluginTrafficController(
    private val clockMs: () -> Long,
    private val delayFn: suspend (Long) -> Unit,
    private val maxRetryAfterMs: Long,
) {
    internal class PluginTrafficGate(
        @Volatile var policy: PluginRequestPolicy,
    ) {
        val semaphore: Semaphore = Semaphore(policy.effectiveMaxConcurrentRequests)
        val pacingMutex: Mutex = Mutex()
        var nextAllowedDispatchMs: Long = 0L

        @Volatile
        var cooldownUntilMs: Long = 0L
    }

    private val trafficGates = ConcurrentHashMap<String, PluginTrafficGate>()

    fun updatePolicy(pluginId: String, policy: PluginRequestPolicy) {
        val key = pluginId.trim()
        if (key.isEmpty()) return
        val normalized = policy.normalized()
        trafficGates.compute(key) { _, existing ->
            if (existing != null &&
                existing.policy.effectiveMaxConcurrentRequests == normalized.effectiveMaxConcurrentRequests
            ) {
                existing.policy = normalized
                existing
            } else {
                PluginTrafficGate(normalized).also { fresh ->
                    if (existing != null) {
                        fresh.cooldownUntilMs = existing.cooldownUntilMs
                    }
                }
            }
        }
    }

    fun removePolicy(pluginId: String) {
        val key = pluginId.trim()
        if (key.isNotEmpty()) {
            trafficGates.remove(key)
        }
    }

    suspend fun <T> withPermitAndPacing(
        pluginId: String,
        block: suspend (PluginTrafficGate) -> T,
    ): T {
        val gate = gateFor(pluginId)
        return gate.semaphore.withPermit {
            awaitPolicyPacingAndCooldown(gate)
            block(gate)
        }
    }

    fun recordRetryAfterIfApplicable(
        gate: PluginTrafficGate,
        statusCode: Int,
        retryAfterHeader: String?,
    ) {
        if (statusCode == HTTP_TOO_MANY_REQUESTS && gate.policy.respectRetryAfter) {
            val cooldownMs = parseRetryAfterMs(retryAfterHeader, clockMs())
                .coerceIn(0L, maxRetryAfterMs)
            val untilMs = clockMs() + cooldownMs
            if (untilMs > gate.cooldownUntilMs) {
                gate.cooldownUntilMs = untilMs
            }
        }
    }

    private fun gateFor(pluginId: String): PluginTrafficGate {
        val key = pluginId.trim().ifEmpty { "_default" }
        return trafficGates.computeIfAbsent(key) { PluginTrafficGate(PluginRequestPolicy.DEFAULT) }
    }

    private suspend fun awaitPolicyPacingAndCooldown(gate: PluginTrafficGate) {
        gate.pacingMutex.withLock {
            val policy = gate.policy
            val now = clockMs()
            val cooldownRemaining = if (policy.respectRetryAfter) {
                (gate.cooldownUntilMs - now).coerceAtLeast(0L)
            } else {
                0L
            }
            val pacingRemaining = (gate.nextAllowedDispatchMs - now).coerceAtLeast(0L)
            val waitMs = maxOf(cooldownRemaining, pacingRemaining)
            if (waitMs > 0L) {
                delayFn(waitMs)
            }
            val intervalMs = policy.effectiveMinRequestIntervalMs
            if (intervalMs > 0L) {
                gate.nextAllowedDispatchMs = clockMs() + intervalMs
            }
        }
    }

    companion object {
        private const val HTTP_TOO_MANY_REQUESTS: Int = 429
        private const val DEFAULT_429_FALLBACK_COOLDOWN_MS: Long = 1_000L

        internal fun parseRetryAfterMs(headerValue: String?, nowMs: Long): Long {
            val raw = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return DEFAULT_429_FALLBACK_COOLDOWN_MS
            raw.toLongOrNull()?.let { seconds ->
                return (seconds.coerceAtLeast(0L) * 1_000L)
            }
            return runCatching {
                val targetMs = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant()
                    .toEpochMilli()
                (targetMs - nowMs).coerceAtLeast(0L)
            }.getOrDefault(DEFAULT_429_FALLBACK_COOLDOWN_MS)
        }
    }
}
