package com.amplayer.navidrome.core.source

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.Serializable

/**
 * Canonical traffic lane priority shared across plugin HTTP execution, sandbox evaluations, and
 * background automation.
 */
@Serializable
enum class PluginTrafficPriority {
    /** Interactive playback and auth operations (e.g. `getMediaSource`, DRM license). */
    HIGH,

    /** Standard catalog browsing, lyrics, and foreground user actions. */
    NORMAL,

    /** Background automation and bulk tasks that must yield to interactive traffic. */
    LOW,
}

/**
 * Parsed recovery window from a server `Retry-After` header or plugin rate-limit signal.
 */
sealed interface RetryAfterResolution {
    /** Server supplied an explicit wait duration in milliseconds (never truncated by the host). */
    data class Known(val durationMs: Long) : RetryAfterResolution {
        init {
            require(durationMs >= 0L) { "Retry-After duration must be >= 0ms" }
        }
    }

    /** Server omitted or returned an unparseable `Retry-After` value; automatic retries must halt. */
    data object Unknown : RetryAfterResolution
}

/**
 * Point-in-time rate-limit state for a plugin (and optional endpoint scope).
 */
data class PluginRateLimitSnapshot(
    val pluginId: String,
    val isCoolingDown: Boolean,
    val remainingCooldownMs: Long,
    val unknownRecovery: Boolean,
    val reason: String? = null,
)

/**
 * Read-only view over the process-wide plugin rate-limit ledger so callers can inspect active
 * cooldowns without depending on internal HTTP runtime implementation classes.
 */
interface PluginRateLimitInspector {
    fun isCoolingDown(pluginId: String, endpointKey: String? = null): Boolean

    fun rateLimitSnapshot(pluginId: String, endpointKey: String? = null): PluginRateLimitSnapshot
}

/**
 * No-op [PluginRateLimitInspector] for pure unit tests and default fallbacks.
 */
object NoOpPluginRateLimitInspector : PluginRateLimitInspector {
    override fun isCoolingDown(pluginId: String, endpointKey: String?): Boolean = false

    override fun rateLimitSnapshot(pluginId: String, endpointKey: String?): PluginRateLimitSnapshot =
        PluginRateLimitSnapshot(
            pluginId = pluginId,
            isCoolingDown = false,
            remainingCooldownMs = 0L,
            unknownRecovery = false,
            reason = null,
        )
}

/**
 * Thread-safe per-task HTTP request and wait-time budget tracker carried inside [PluginTrafficContext].
 */
class PluginTrafficBudgetTracker(
    val maxHttpRequests: Int,
    val maxTotalWaitMs: Long = PluginTrafficContext.DEFAULT_AGENT_MAX_TOTAL_WAIT_MS,
) {
    init {
        require(maxHttpRequests >= 0) { "maxHttpRequests must be >= 0" }
        require(maxTotalWaitMs >= 0L) { "maxTotalWaitMs must be >= 0ms" }
    }

    private val usedHttpRequests = AtomicInteger(0)
    private val usedWaitMs = AtomicLong(0L)

    fun httpRequestsUsed(): Int = usedHttpRequests.get()

    fun remainingHttpRequests(): Int = (maxHttpRequests - usedHttpRequests.get()).coerceAtLeast(0)

    /**
     * Atomically reserves one outbound HTTP attempt slot. Returns `false` once [maxHttpRequests]
     * has been reached so callers can abort before sending another network request.
     */
    fun tryConsumeHttpRequest(): Boolean {
        while (true) {
            val current = usedHttpRequests.get()
            if (current >= maxHttpRequests) return false
            if (usedHttpRequests.compareAndSet(current, current + 1)) return true
        }
    }

    fun totalWaitMsUsed(): Long = usedWaitMs.get()

    fun remainingWaitBudgetMs(): Long = (maxTotalWaitMs - usedWaitMs.get()).coerceAtLeast(0L)

    /**
     * Atomically reserves [durationMs] against [maxTotalWaitMs]. Returns `false` if waiting would
     * exceed the task's wait budget.
     */
    fun tryConsumeWaitMs(durationMs: Long): Boolean {
        if (durationMs <= 0L) return true
        while (true) {
            val current = usedWaitMs.get()
            if (durationMs > maxTotalWaitMs - current) return false
            if (usedWaitMs.compareAndSet(current, current + durationMs)) return true
        }
    }
}

/**
 * Coroutine-scoped traffic classification and budget metadata propagated across plugin adapters,
 * sandbox evaluations, and the host HTTP proxy.
 */
data class PluginTrafficContext(
    val priority: PluginTrafficPriority = PluginTrafficPriority.NORMAL,
    val accountScopeKey: String? = null,
    val endpointTag: String? = null,
    val isAgentRequest: Boolean = false,
    val budget: PluginTrafficBudgetTracker? = null,
    val maxTotalWaitMs: Long = budget?.maxTotalWaitMs ?: DEFAULT_AGENT_MAX_TOTAL_WAIT_MS,
) : AbstractCoroutineContextElement(Key) {
    init {
        require(maxTotalWaitMs >= 0L) { "maxTotalWaitMs must be >= 0ms" }
    }

    companion object Key : CoroutineContext.Key<PluginTrafficContext> {
        const val DEFAULT_AGENT_MAX_TOTAL_WAIT_MS: Long = 30_000L
    }
}

/**
 * Returns the active [PluginTrafficContext] attached to this [CoroutineContext], if any.
 */
fun CoroutineContext.pluginTrafficContext(): PluginTrafficContext? = this[PluginTrafficContext]
