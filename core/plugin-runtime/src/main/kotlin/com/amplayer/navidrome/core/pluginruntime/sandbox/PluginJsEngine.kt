package com.amplayer.navidrome.core.pluginruntime.sandbox

import com.amplayer.navidrome.core.pluginruntime.http.PluginTrafficPriority
import kotlinx.serialization.Serializable

/**
 * Resource and watchdog limits enforced on every QuickJS sandbox evaluation.
 */
@Serializable
data class PluginWatchdogLimits(
    /** Maximum wall-clock time for a single synchronous JS execution turn (not awaiting host HTTP). */
    val singleCallTimeoutMs: Long = DEFAULT_SINGLE_CALL_TIMEOUT_MS,
    /** Maximum total wall-clock time for an entire plugin invocation (including multi-hop HTTP). */
    val totalTimeoutMs: Long = DEFAULT_TOTAL_TIMEOUT_MS,
    /** Maximum QuickJS runtime heap allocation in bytes (default 32 MiB). */
    val memoryLimitBytes: Long = DEFAULT_MEMORY_LIMIT_BYTES,
    /** Maximum QuickJS JS call stack size in bytes (default 1 MiB). */
    val maxStackSizeBytes: Long = DEFAULT_MAX_STACK_SIZE_BYTES,
) {
    init {
        require(singleCallTimeoutMs >= 50L) { "singleCallTimeoutMs must be >= 50ms" }
        require(totalTimeoutMs >= singleCallTimeoutMs) { "totalTimeoutMs must be >= singleCallTimeoutMs" }
        require(memoryLimitBytes >= 2L * 1024L * 1024L) { "memoryLimitBytes must be >= 2 MiB" }
        require(maxStackSizeBytes >= 64L * 1024L) { "maxStackSizeBytes must be >= 64 KiB" }
    }

    companion object {
        const val DEFAULT_SINGLE_CALL_TIMEOUT_MS: Long = 3_000L
        const val DEFAULT_TOTAL_TIMEOUT_MS: Long = 20_000L
        const val DEFAULT_MEMORY_LIMIT_BYTES: Long = 32L * 1024L * 1024L
        const val DEFAULT_MAX_STACK_SIZE_BYTES: Long = 1L * 1024L * 1024L
    }
}

@Serializable
enum class PluginEvalMode {
    INSPECT_PLUGIN,
    CALL_MUSICFREE_METHOD,
    CALL_LX_REQUEST,
    EVAL_RAW,
}

@Serializable
data class PluginJsEvalRequest(
    val pluginId: String,
    val mode: PluginEvalMode,
    val scriptCode: String,
    val methodPath: String? = null,
    /** JSON-encoded array of positional arguments for [PluginEvalMode.CALL_MUSICFREE_METHOD]. */
    val argsJson: String = "[]",
    /** JSON-encoded map of per-plugin user variables exposed via `env.getUserVariables()`. */
    val userVariablesJson: String = "{}",
    /** JSON-encoded per-plugin encrypted KV storage snapshot exposed via `env.storage`. */
    val storageJson: String = "{}",
    /** Active host UI language tag (`zh-CN`, `en`, etc.) exposed via `env.language` and `env.t()`. */
    val language: String = "en",
    /** LX source platform key (e.g. `wy`, `kg`, `tx`, `kw`, `mg`, `local`). */
    val lxSourceKey: String? = null,
    /** LX action name (e.g. `musicUrl`, `lyric`, `pic`). */
    val lxAction: String? = null,
    /** JSON-encoded LX `info` payload passed to `lx.on(request)`. */
    val lxInfoJson: String? = null,
    /** JSON-encoded `lx.currentScriptInfo` metadata object. */
    val lxScriptInfoJson: String? = null,
    /** Normalized POSIX relative path of the entry module for multi-file packages (e.g. `src/index.js`). */
    val entryModulePath: String? = null,
    /** Normalized POSIX relative path -> UTF-8 source/JSON content map for multi-file packages. */
    val packageModules: Map<String, String> = emptyMap(),
    /** Optional JSON-encoded locale catalog (`{"zh-CN":{...},"en":{...}}`) merged from `locales/<lang>.json`. */
    val packageLocalesJson: String? = null,
    val limits: PluginWatchdogLimits = PluginWatchdogLimits(),
    /** Per-evaluation identifier used for targeted cancellation across Binder (`cancelEval`). */
    val evalId: String = "",
    /** Content-addressed SHA-256 digest of the plugin script or multi-file package bundle. */
    val codeSha256: String? = null,
    /** When true, `scriptCode` and `packageModules` are omitted over IPC and hydrated from sandbox cache. */
    val omitCodePayload: Boolean = false,
    /** Host HTTP proxy traffic lane priority for outbound calls issued during this evaluation. */
    val priority: PluginTrafficPriority = PluginTrafficPriority.NORMAL,
    /** Effective host HTTP `User-Agent` exposed read-only via `env.userAgent`. */
    val clientUserAgent: String? = null,
    /** Effective host HTTP `Accept-Language` exposed read-only via `env.acceptLanguage`. */
    val clientAcceptLanguage: String? = null,
    /** Optional account scope key propagated from [PluginTrafficContext]. */
    val accountScopeKey: String? = null,
    /** Optional logical endpoint tag propagated from [PluginTrafficContext]. */
    val endpointTag: String? = null,
    /** Marks automated Agent evaluations for strict rate-limit and pacing enforcement. */
    val isAgentRequest: Boolean = false,
    /** Optional per-task maximum wait duration in milliseconds before failing fast. */
    val maxTotalWaitMs: Long? = null,
    /** Base package ID without any `@<instanceId>` suffix, exposed read-only via `env.packageId`. */
    val packageId: String = pluginId.substringBefore('@'),
    /** Optional instance ID suffix for multi-instance plugins, exposed read-only via `env.instanceId`. */
    val instanceId: String? = pluginId.substringAfter('@', "").takeIf { it.isNotEmpty() },
    /** Host-ordered JSON array of [SandboxEndpointInfo] (secret-free), exposed read-only via `env.endpoints`. */
    val endpointsJson: String? = null,
    /** Host-observed JSON [SandboxNetworkInfo], exposed read-only via `env.network`. */
    val networkStateJson: String? = null,
)

/**
 * Callback invoked when sandboxed plugin JS reports a non-TLS endpoint reachability outcome via
 * `env.reportEndpointOutcome(endpointId, result)`.
 */
fun interface SandboxEndpointOutcomeReporter {
    fun reportOutcome(
        pluginId: String,
        endpointId: String,
        ok: Boolean,
        latencyMs: Long,
        statusCode: Int,
        errorCode: String?,
    )

    companion object {
        val NO_OP: SandboxEndpointOutcomeReporter = SandboxEndpointOutcomeReporter { _, _, _, _, _, _ -> }
    }
}

/**
 * Optional provider supplying per-plugin `endpointsJson` and `networkStateJson` snapshots when a
 * [PluginJsEvalRequest] leaves them unset.
 */
interface SandboxEndpointContextProvider {
    fun endpointsJsonFor(pluginId: String): String? = null
    fun networkStateJson(): String? = null

    companion object {
        val NO_OP: SandboxEndpointContextProvider = object : SandboxEndpointContextProvider {}
    }
}

@Serializable
data class PluginJsEvalResult(
    val ok: Boolean,
    val resultJson: String? = null,
    val errorMessage: String? = null,
    val errorCode: String? = null,
    /** Optional JSON patch (`{"set":{...},"remove":[...]}`) emitted by `env.storage` mutations. */
    val storagePatchJson: String? = null,
    /** Bounded diagnostic `console.*` lines captured during evaluation (max 64 entries). */
    val consoleLogs: List<String> = emptyList(),
    /** Optional HTTP status code propagated from JS error objects. */
    val errorHttpStatus: Int? = null,
    /** Optional retry-after duration in milliseconds propagated from JS error objects. */
    val errorRetryAfterMs: Long? = null,
    /** Optional raw `Retry-After` header propagated from JS error objects. */
    val errorRetryAfterHeader: String? = null,
    /** True when the failure indicates a rate limit without a known recovery window. */
    val errorUnknownRecovery: Boolean = false,
) {
    companion object {
        const val ERROR_BUNDLE_CACHE_MISS: String = "BUNDLE_CACHE_MISS"
        const val ERROR_SANDBOX_PEER_RESET: String = "SANDBOX_PEER_RESET"
        const val ERROR_EVAL_CANCELLED: String = "EVAL_CANCELLED"
        const val ERROR_WATCHDOG_SINGLE_CALL: String = "WATCHDOG_SINGLE_CALL_TIMEOUT"
        const val ERROR_WATCHDOG_TOTAL: String = "WATCHDOG_TOTAL_TIMEOUT"
        const val ERROR_BUDGET_EXHAUSTED: String = "BUDGET_EXHAUSTED"
    }
}

open class PluginScriptException(
    message: String,
    val errorCode: String? = null,
    cause: Throwable? = null,
    val consoleLogs: List<String> = emptyList(),
) : RuntimeException(message, cause)

class PluginWatchdogTimeoutException(
    message: String,
    val isSingleCallLimit: Boolean,
    cause: Throwable? = null,
) : PluginScriptException(
    message = message,
    errorCode = if (isSingleCallLimit) {
        PluginJsEvalResult.ERROR_WATCHDOG_SINGLE_CALL
    } else {
        PluginJsEvalResult.ERROR_WATCHDOG_TOTAL
    },
    cause = cause,
)

/**
 * Unified abstraction over JavaScript plugin execution.
 *
 * Production Android builds use [IsolatedSandboxPluginJsEngine] backed by
 * [QuickJsSandboxService] (`android:isolatedProcess="true"`, `:source_sandbox`);
 * JVM unit tests use [InProcessQuickJsEngine] running the exact same QuickJS engine and shims.
 */
interface PluginJsEngine {
    suspend fun evaluate(request: PluginJsEvalRequest): PluginJsEvalResult
    fun cancelPluginTasks(pluginId: String)
    fun cancelAll()
    fun close()
}
