package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.budget.PerSourceTrafficBudget
import com.amplayer.navidrome.core.network.budget.SourceBudgetPolicy
import com.amplayer.navidrome.core.network.budget.SourceTrafficPriority
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginTrafficBudgetTracker
import com.amplayer.navidrome.core.source.PluginTrafficContext
import com.amplayer.navidrome.core.source.RetryAfterResolution
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import okhttp3.HttpUrl

internal class PluginTrafficBudgetExceededException(
    message: String,
) : PluginSourceException(
    code = PluginErrorCode.RATE_LIMITED,
    message = message,
)

internal data class TrafficExecutionSpec(
    val priority: PluginTrafficPriority = PluginTrafficPriority.NORMAL,
    val accountScopeKey: String? = null,
    val endpointKey: String? = null,
    val endpointTag: String? = null,
    val isAgentRequest: Boolean = false,
    val maxTotalWaitMs: Long? = null,
    val budget: PluginTrafficBudgetTracker? = null,
)

/**
 * Per-plugin priority concurrency gate (delegating to cross-channel [PerSourceTrafficBudget] when
 * provided), lock-free pacing, and process-wide `Retry-After` cooldown enforcer for [OkHttpPluginHttpProxy].
 */
internal class PluginTrafficController(
    private val clockMs: () -> Long,
    private val delayFn: suspend (Long) -> Unit,
    private val maxRetryAfterMs: Long,
    internal val rateLimitStore: PluginRateLimitStateStore = PluginRateLimitStateStore(clockMs = clockMs),
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    private val perSourceTrafficBudget: PerSourceTrafficBudget? = null,
) {
    internal class PluginTrafficGate(
        @Volatile var policy: PluginRequestPolicy,
    ) {
        val permitGate: PriorityPermitGate = PriorityPermitGate(
            maxTotalPermits = policy.effectiveMaxConcurrentRequests,
            reserveHighSlot = true,
        )
        val pacingLock = Any()
        var nextAllowedDispatchMs: Long = 0L
        var nextAllowedAgentDispatchMs: Long = 0L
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
                PluginTrafficGate(normalized)
            }
        }
        perSourceTrafficBudget?.configure(
            serverId = budgetServerIdFor(key),
            policy = SourceBudgetPolicy(maxConcurrent = normalized.effectiveMaxConcurrentRequests),
        )
    }

    fun removePolicy(pluginId: String) {
        val key = pluginId.trim()
        if (key.isNotEmpty()) {
            trafficGates.remove(key)
            rateLimitStore.clearPlugin(key)
            perSourceTrafficBudget?.remove(budgetServerIdFor(key))
        }
    }

    suspend fun executeWithTrafficControl(
        request: PluginHttpRequest,
        parsedUrl: HttpUrl,
        context: PluginTrafficContext?,
        executeGuarded: suspend (PluginTrafficGate, TrafficExecutionSpec) -> PluginHttpResponse,
    ): PluginHttpResponse {
        val endpointKey = PluginRateLimitStateStore.buildEndpointKey(
            accountScopeKey = request.accountScopeKey ?: context?.accountScopeKey,
            host = parsedUrl.host,
            encodedPath = parsedUrl.encodedPath,
            endpointTag = request.endpointTag ?: context?.endpointTag,
        )
        val spec = resolveTrafficSpec(request, context, endpointKey)
        val normalizedMethod = request.method.trim().uppercase(Locale.ROOT).ifEmpty { "GET" }
        val executeOnce: suspend () -> PluginHttpResponse = {
            withPermitAndPacing(request.pluginId, spec) { gate ->
                executeGuarded(gate, spec)
            }
        }
        val canCoalesce = spec.isAgentRequest &&
            normalizedMethod == "GET" &&
            request.bodyText == null &&
            request.bodyBase64 == null &&
            !rateLimitStore.isCoolingDown(request.pluginId, endpointKey)
        return if (canCoalesce) {
            val key = PluginRateLimitStateStore.buildReadCoalesceKey(
                request.pluginId,
                spec.accountScopeKey,
                normalizedMethod,
                parsedUrl.toString(),
                request.headers,
            )
            rateLimitStore.coalesceRead(key, executeOnce)
        } else {
            executeOnce()
        }
    }

    fun resolveTrafficSpec(
        request: PluginHttpRequest,
        context: PluginTrafficContext?,
        endpointKey: String?,
    ): TrafficExecutionSpec {
        val effectivePriority = when {
            request.priority != PluginTrafficPriority.NORMAL -> request.priority
            context != null -> context.priority
            else -> PluginTrafficPriority.NORMAL
        }
        val effectiveIsAgent = request.isAgentRequest || (context?.isAgentRequest == true)
        val effectiveAccountScope = request.accountScopeKey ?: context?.accountScopeKey
        val effectiveBudget = context?.budget
        val effectiveMaxWait = request.maxTotalWaitMs
            ?: context?.maxTotalWaitMs
            ?: effectiveBudget?.maxTotalWaitMs
        return TrafficExecutionSpec(
            priority = effectivePriority,
            accountScopeKey = effectiveAccountScope,
            endpointKey = endpointKey,
            endpointTag = request.endpointTag ?: context?.endpointTag,
            isAgentRequest = effectiveIsAgent,
            maxTotalWaitMs = effectiveMaxWait,
            budget = effectiveBudget,
        )
    }

    suspend fun <T> withPermitAndPacing(
        pluginId: String,
        spec: TrafficExecutionSpec = TrafficExecutionSpec(),
        block: suspend (PluginTrafficGate) -> T,
    ): T {
        val gate = gateFor(pluginId)
        val runBlock: suspend () -> T = {
            executeWithPermitAndPacing(pluginId, gate, spec, block)
        }
        return if (spec.isAgentRequest && spec.priority == PluginTrafficPriority.LOW) {
            failFastIfCooldownExceedsLimit(pluginId, gate, spec)
            rateLimitStore.withAgentSerialLock(pluginId, spec.accountScopeKey) {
                runBlock()
            }
        } else {
            runBlock()
        }
    }

    fun assertNotCoolingDownBeforeSend(
        pluginId: String,
        endpointKey: String?,
        gate: PluginTrafficGate,
        spec: TrafficExecutionSpec,
    ) {
        if (!shouldEnforceCooldown(gate, spec)) return
        val snapshot = rateLimitStore.rateLimitSnapshot(pluginId, endpointKey ?: spec.endpointKey)
        if (!snapshot.isCoolingDown) return
        throw PluginSourceException(
            code = PluginErrorCode.RATE_LIMITED,
            message = snapshot.reason
                ?: "Plugin '$pluginId' is cooling down (${snapshot.remainingCooldownMs}ms remaining)",
            httpStatus = HTTP_TOO_MANY_REQUESTS,
            retryAfterMs = if (snapshot.unknownRecovery) null else snapshot.remainingCooldownMs,
            unknownRecovery = snapshot.unknownRecovery,
        )
    }

    fun consumeBudgetBeforeSend(spec: TrafficExecutionSpec) {
        val budget = spec.budget ?: return
        if (!budget.tryConsumeHttpRequest()) {
            throw PluginTrafficBudgetExceededException(
                "Plugin HTTP request budget exhausted (${budget.maxHttpRequests})",
            )
        }
    }

    fun recordRetryAfterIfApplicable(
        pluginId: String,
        endpointKey: String?,
        gate: PluginTrafficGate,
        statusCode: Int,
        retryAfterHeader: String?,
        isAgentRequest: Boolean = false,
    ) {
        if (statusCode != HTTP_TOO_MANY_REQUESTS) return
        val resolution = PluginRateLimitStateStore.parseRetryAfter(retryAfterHeader, clockMs())
        val reason = when (resolution) {
            is RetryAfterResolution.Known -> "HTTP 429 Retry-After (${resolution.durationMs}ms)"
            RetryAfterResolution.Unknown -> "HTTP 429 without valid Retry-After recovery window"
        }
        rateLimitStore.recordRateLimited(
            pluginId = pluginId,
            endpointKey = endpointKey,
            resolution = resolution,
            reason = reason,
        )
        if (isAgentRequest || gate.policy.respectRetryAfter) {
            diagnosticLogger.log(
                level = PluginLogLevel.WARN,
                category = PluginLogCategory.HTTP,
                pluginId = pluginId,
                event = "http_rate_limited",
                message = when (resolution) {
                    is RetryAfterResolution.Known ->
                        "HTTP 429 Retry-After cooldown armed (${resolution.durationMs}ms)"
                    RetryAfterResolution.Unknown ->
                        "HTTP 429 unknown-recovery circuit breaker latched"
                },
                detail = "retryAfter=${retryAfterHeader?.trim() ?: "missing"}",
            )
        }
    }

    fun recordPluginRateLimited(
        pluginId: String,
        endpointKey: String?,
        resolution: RetryAfterResolution,
        reason: String?,
    ) {
        val snapshot = rateLimitStore.recordRateLimited(
            pluginId = pluginId,
            endpointKey = endpointKey,
            resolution = resolution,
            reason = reason,
        )
        diagnosticLogger.log(
            level = PluginLogLevel.WARN,
            category = PluginLogCategory.HTTP,
            pluginId = pluginId,
            event = "plugin_rate_limited",
            message = if (snapshot.unknownRecovery) {
                "Plugin rate-limit unknown-recovery circuit breaker latched"
            } else {
                "Plugin rate-limit cooldown armed (${snapshot.remainingCooldownMs}ms)"
            },
            detail = reason,
        )
    }

    private suspend fun <T> executeWithPermitAndPacing(
        pluginId: String,
        gate: PluginTrafficGate,
        spec: TrafficExecutionSpec,
        block: suspend (PluginTrafficGate) -> T,
    ): T {
        val sharedBudget = perSourceTrafficBudget
        val serverId = if (sharedBudget != null) budgetServerIdFor(pluginId) else null
        val mappedPriority = if (sharedBudget != null) {
            mapToSourceTrafficPriority(spec.priority, spec.endpointTag)
        } else {
            null
        }
        while (true) {
            awaitOrFailFastCooldown(pluginId, gate, spec)
            val permit = if (sharedBudget != null && serverId != null && mappedPriority != null) {
                sharedBudget.acquire(serverId = serverId, priority = mappedPriority)
            } else {
                gate.permitGate.acquire(spec.priority)
                null
            }
            var retryAfterCooldown = false
            try {
                // Re-check after waking from wait queue; release permit before sleeping or failing.
                if (shouldEnforceCooldown(gate, spec) &&
                    rateLimitStore.isCoolingDown(pluginId, spec.endpointKey)
                ) {
                    retryAfterCooldown = true
                } else {
                    awaitPolicyPacingWithoutHoldingLock(gate, spec)
                    if (shouldEnforceCooldown(gate, spec) &&
                        rateLimitStore.isCoolingDown(pluginId, spec.endpointKey)
                    ) {
                        retryAfterCooldown = true
                    } else {
                        return block(gate)
                    }
                }
            } finally {
                if (permit != null) {
                    permit.release()
                } else {
                    gate.permitGate.release(spec.priority)
                }
            }
            if (!retryAfterCooldown) break
        }
        error("Unreachable traffic execution exit")
    }

    private fun failFastIfCooldownExceedsLimit(
        pluginId: String,
        gate: PluginTrafficGate,
        spec: TrafficExecutionSpec,
    ) {
        if (!shouldEnforceCooldown(gate, spec)) return
        val snapshot = rateLimitStore.rateLimitSnapshot(pluginId, spec.endpointKey)
        if (!snapshot.isCoolingDown) return
        if (snapshot.unknownRecovery) {
            throw PluginSourceException(
                code = PluginErrorCode.RATE_LIMITED,
                message = snapshot.reason ?: "Plugin '$pluginId' rate limited with unknown recovery window",
                httpStatus = HTTP_TOO_MANY_REQUESTS,
                retryAfterMs = null,
                unknownRecovery = true,
            )
        }
        val maxWaitMs = resolveEffectiveMaxWaitMs(spec)
        if (snapshot.remainingCooldownMs > maxWaitMs) {
            throw PluginSourceException(
                code = PluginErrorCode.RATE_LIMITED,
                message = "Plugin '$pluginId' cooling down for ${snapshot.remainingCooldownMs}ms (limit ${maxWaitMs}ms)",
                httpStatus = HTTP_TOO_MANY_REQUESTS,
                retryAfterMs = snapshot.remainingCooldownMs,
                unknownRecovery = false,
            )
        }
    }

    private suspend fun awaitOrFailFastCooldown(
        pluginId: String,
        gate: PluginTrafficGate,
        spec: TrafficExecutionSpec,
    ) {
        while (shouldEnforceCooldown(gate, spec)) {
            val snapshot = rateLimitStore.rateLimitSnapshot(pluginId, spec.endpointKey)
            if (!snapshot.isCoolingDown) return
            failFastIfCooldownExceedsLimit(pluginId, gate, spec)
            val waitMs = snapshot.remainingCooldownMs
            if (waitMs <= 0L) return
            if (spec.budget != null && !spec.budget.tryConsumeWaitMs(waitMs)) {
                throw PluginSourceException(
                    code = PluginErrorCode.RATE_LIMITED,
                    message = "Plugin '$pluginId' wait budget exhausted during cooldown (${waitMs}ms)",
                    httpStatus = HTTP_TOO_MANY_REQUESTS,
                    retryAfterMs = waitMs,
                    unknownRecovery = false,
                )
            }
            val beforeMs = clockMs()
            delayFn(waitMs)
            if (clockMs() <= beforeMs) break
        }
    }

    private suspend fun awaitPolicyPacingWithoutHoldingLock(
        gate: PluginTrafficGate,
        spec: TrafficExecutionSpec,
    ) {
        while (true) {
            val waitMs = synchronized(gate.pacingLock) {
                val policy = gate.policy
                val now = clockMs()
                val pluginIntervalMs = policy.effectiveStrictMinRequestIntervalMs
                val pluginRemaining = if (pluginIntervalMs > 0L) {
                    (gate.nextAllowedDispatchMs - now).coerceAtLeast(0L)
                } else {
                    0L
                }
                val agentIntervalMs = if (spec.isAgentRequest) {
                    policy.effectiveAgentMinRequestIntervalMs
                } else {
                    0L
                }
                val agentRemaining = if (spec.isAgentRequest && agentIntervalMs > 0L) {
                    (gate.nextAllowedAgentDispatchMs - now).coerceAtLeast(0L)
                } else {
                    0L
                }
                val needed = maxOf(pluginRemaining, agentRemaining)
                if (needed == 0L) {
                    if (pluginIntervalMs > 0L) {
                        gate.nextAllowedDispatchMs = now + pluginIntervalMs
                    }
                    if (spec.isAgentRequest && agentIntervalMs > 0L) {
                        gate.nextAllowedAgentDispatchMs = now + agentIntervalMs
                    }
                }
                needed
            }
            if (waitMs <= 0L) return
            val maxWaitMs = resolveEffectiveMaxWaitMs(spec)
            if (spec.isAgentRequest && waitMs > maxWaitMs) {
                throw PluginSourceException(
                    code = PluginErrorCode.RATE_LIMITED,
                    message = "Plugin pacing interval ${waitMs}ms exceeds task wait limit ${maxWaitMs}ms",
                    retryAfterMs = waitMs,
                )
            }
            if (spec.budget != null && !spec.budget.tryConsumeWaitMs(waitMs)) {
                throw PluginSourceException(
                    code = PluginErrorCode.RATE_LIMITED,
                    message = "Plugin wait budget exhausted during request pacing (${waitMs}ms)",
                    retryAfterMs = waitMs,
                )
            }
            val beforeMs = clockMs()
            delayFn(waitMs)
            if (clockMs() <= beforeMs) return
        }
    }

    private fun shouldEnforceCooldown(
        gate: PluginTrafficGate,
        spec: TrafficExecutionSpec,
    ): Boolean = spec.isAgentRequest || gate.policy.respectRetryAfter

    private fun resolveEffectiveMaxWaitMs(spec: TrafficExecutionSpec): Long {
        val baseLimit = when {
            spec.maxTotalWaitMs != null -> spec.maxTotalWaitMs
            spec.budget != null -> spec.budget.maxTotalWaitMs
            spec.isAgentRequest -> PluginTrafficContext.DEFAULT_AGENT_MAX_TOTAL_WAIT_MS
            else -> maxRetryAfterMs
        }
        val budgetRemaining = spec.budget?.remainingWaitBudgetMs()
        return if (budgetRemaining != null) minOf(baseLimit, budgetRemaining) else baseLimit
    }

    private fun gateFor(pluginId: String): PluginTrafficGate {
        val key = PluginRateLimitStateStore.normalizePluginId(pluginId)
        return trafficGates.computeIfAbsent(key) { PluginTrafficGate(PluginRequestPolicy.DEFAULT) }
    }

    private fun budgetServerIdFor(pluginId: String): ServerId {
        val key = PluginRateLimitStateStore.normalizePluginId(pluginId)
        return runCatching { ServerId.forPlugin(key) }.getOrElse { DEFAULT_BUDGET_SERVER_ID }
    }

    companion object {
        private const val HTTP_TOO_MANY_REQUESTS: Int = 429
        private val DEFAULT_BUDGET_SERVER_ID: ServerId = ServerId.forPlugin("_default")
        private val PLAYBACK_ENDPOINT_TAGS: Set<String> = setOf("getMediaSource", "acquireDrmLicense")

        internal fun mapToSourceTrafficPriority(
            priority: PluginTrafficPriority,
            endpointTag: String?,
        ): SourceTrafficPriority = when (priority) {
            PluginTrafficPriority.HIGH -> if (endpointTag.isNullOrBlank() || endpointTag in PLAYBACK_ENDPOINT_TAGS) {
                SourceTrafficPriority.PLAYBACK
            } else {
                SourceTrafficPriority.INTERACTIVE
            }
            PluginTrafficPriority.NORMAL -> SourceTrafficPriority.INTERACTIVE
            PluginTrafficPriority.LOW -> SourceTrafficPriority.BACKGROUND
        }

        internal fun parseRetryAfter(headerValue: String?, nowMs: Long): RetryAfterResolution =
            PluginRateLimitStateStore.parseRetryAfter(headerValue, nowMs)
    }
}
