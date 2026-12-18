package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Per-plugin priority-aware concurrency gate, `minRequestIntervalMs` dispatch pacing, and capped
 * HTTP 429 `Retry-After` cooldown controller for [OkHttpPluginHttpProxy].
 *
 * When a plugin allows `>= 2` concurrent requests, one slot is reserved for [PluginTrafficPriority.HIGH]
 * (playback stream resolution / DRM) so background lyrics or catalog calls cannot starve playback.
 * When all slots are occupied (including `maxConcurrentRequests == 1`), queued `HIGH` requests are
 * always woken ahead of queued `NORMAL` requests.
 */
internal class PluginTrafficController(
    private val clockMs: () -> Long,
    private val delayFn: suspend (Long) -> Unit,
    private val maxRetryAfterMs: Long,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
) {
    internal class PriorityPermitGate(
        private val maxTotalPermits: Int,
        reserveHighSlot: Boolean,
    ) {
        private val maxNormalPermits: Int = if (reserveHighSlot && maxTotalPermits >= 2) {
            maxTotalPermits - 1
        } else {
            maxTotalPermits.coerceAtLeast(1)
        }
        private val lock = Any()
        private var activeTotal: Int = 0
        private var activeNormal: Int = 0
        private val highWaiters = ArrayDeque<Waiter>()
        private val normalWaiters = ArrayDeque<Waiter>()

        private class Waiter(
            val priority: PluginTrafficPriority,
            val cont: CancellableContinuation<Unit>,
            var granted: Boolean = false,
        )

        @OptIn(ExperimentalCoroutinesApi::class)
        suspend fun acquire(priority: PluginTrafficPriority) {
            val acquiredImmediately = synchronized(lock) {
                if (canGrantLocked(priority)) {
                    grantLocked(priority)
                    true
                } else {
                    false
                }
            }
            if (acquiredImmediately) return

            suspendCancellableCoroutine<Unit> { cont ->
                val waiter = Waiter(priority, cont)
                var grantNow = false
                synchronized(lock) {
                    if (canGrantLocked(priority)) {
                        grantLocked(priority)
                        waiter.granted = true
                        grantNow = true
                    } else if (priority == PluginTrafficPriority.HIGH) {
                        highWaiters.addLast(waiter)
                    } else {
                        normalWaiters.addLast(waiter)
                    }
                }
                if (grantNow) {
                    cont.resume(Unit) { release(priority) }
                    return@suspendCancellableCoroutine
                }
                cont.invokeOnCancellation {
                    val toWake = synchronized(lock) {
                        if (waiter.granted) {
                            emptyList()
                        } else {
                            if (priority == PluginTrafficPriority.HIGH) {
                                highWaiters.remove(waiter)
                            } else {
                                normalWaiters.remove(waiter)
                            }
                            pollGrantableWaitersLocked()
                        }
                    }
                    toWake.forEach { next ->
                        next.cont.resume(Unit) { release(next.priority) }
                    }
                }
            }
        }

        @OptIn(ExperimentalCoroutinesApi::class)
        fun release(priority: PluginTrafficPriority) {
            val toWake = synchronized(lock) {
                activeTotal = (activeTotal - 1).coerceAtLeast(0)
                if (priority == PluginTrafficPriority.NORMAL) {
                    activeNormal = (activeNormal - 1).coerceAtLeast(0)
                }
                pollGrantableWaitersLocked()
            }
            toWake.forEach { next ->
                next.cont.resume(Unit) { release(next.priority) }
            }
        }

        private fun canGrantLocked(priority: PluginTrafficPriority): Boolean {
            if (activeTotal >= maxTotalPermits) return false
            return if (priority == PluginTrafficPriority.HIGH) {
                true
            } else {
                highWaiters.isEmpty() && activeNormal < maxNormalPermits
            }
        }

        private fun grantLocked(priority: PluginTrafficPriority) {
            activeTotal += 1
            if (priority == PluginTrafficPriority.NORMAL) {
                activeNormal += 1
            }
        }

        private fun pollGrantableWaitersLocked(): List<Waiter> {
            var woken: MutableList<Waiter>? = null
            while (true) {
                val next = pollNextGrantableWaiterLocked() ?: break
                if (woken == null) woken = ArrayList(2)
                woken.add(next)
            }
            return woken ?: emptyList()
        }

        private fun pollNextGrantableWaiterLocked(): Waiter? {
            while (highWaiters.isNotEmpty() && activeTotal < maxTotalPermits) {
                val candidate = highWaiters.removeFirst()
                if (candidate.cont.isActive) {
                    grantLocked(PluginTrafficPriority.HIGH)
                    candidate.granted = true
                    return candidate
                }
            }
            if (highWaiters.isEmpty()) {
                while (normalWaiters.isNotEmpty() && activeTotal < maxTotalPermits && activeNormal < maxNormalPermits) {
                    val candidate = normalWaiters.removeFirst()
                    if (candidate.cont.isActive) {
                        grantLocked(PluginTrafficPriority.NORMAL)
                        candidate.granted = true
                        return candidate
                    }
                }
            }
            return null
        }
    }

    internal class PluginTrafficGate(
        @Volatile var policy: PluginRequestPolicy,
    ) {
        val permitGate: PriorityPermitGate = PriorityPermitGate(
            maxTotalPermits = policy.effectiveMaxConcurrentRequests,
            reserveHighSlot = true,
        )
        val pacingGate: PriorityPermitGate = PriorityPermitGate(
            maxTotalPermits = 1,
            reserveHighSlot = false,
        )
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
        priority: PluginTrafficPriority = PluginTrafficPriority.NORMAL,
        block: suspend (PluginTrafficGate) -> T,
    ): T {
        val gate = gateFor(pluginId)
        gate.permitGate.acquire(priority)
        return try {
            awaitPolicyPacingAndCooldown(gate, priority)
            block(gate)
        } finally {
            gate.permitGate.release(priority)
        }
    }

    fun recordRetryAfterIfApplicable(
        pluginId: String,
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
            diagnosticLogger.log(
                level = PluginLogLevel.WARN,
                category = PluginLogCategory.HTTP,
                pluginId = pluginId,
                event = "http_rate_limited",
                message = "HTTP 429 Retry-After cooldown armed (${cooldownMs}ms)",
                detail = "retryAfter=${retryAfterHeader?.trim() ?: "default"}",
            )
        }
    }

    private fun gateFor(pluginId: String): PluginTrafficGate {
        val key = pluginId.trim().ifEmpty { "_default" }
        return trafficGates.computeIfAbsent(key) { PluginTrafficGate(PluginRequestPolicy.DEFAULT) }
    }

    private suspend fun awaitPolicyPacingAndCooldown(
        gate: PluginTrafficGate,
        priority: PluginTrafficPriority,
    ) {
        gate.pacingGate.acquire(priority)
        try {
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
        } finally {
            gate.pacingGate.release(priority)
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
