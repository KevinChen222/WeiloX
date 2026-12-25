package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginRateLimitStateStore
import com.amplayer.navidrome.core.pluginruntime.http.PluginTrafficPriority
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginBundleDigest
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalResult
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginScriptException
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.RetryAfterResolution
import com.amplayer.navidrome.core.source.pluginTrafficContext
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Executes MusicFree JavaScript methods via [PluginJsEngine], automatically tagging requests with
 * content-addressed [PluginJsEvalRequest.codeSha256] digests, persisting `env.storage` mutations,
 * and mapping structured [PluginErrorCode] failures.
 */
internal class PluginMethodInvoker(
    private val jsEngine: PluginJsEngine,
    private val limits: PluginWatchdogLimits,
    private val encryptedStorage: PluginEncryptedStorage?,
    private val languageProvider: () -> String,
    val json: Json,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    private val httpProxy: PluginHttpProxy? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    fun currentLanguage(): String = languageProvider()

    suspend fun callMethod(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        methodPath: String,
        args: JsonArray,
        codeBundle: PluginCodeBundle? = null,
    ): JsonElement {
        val varsJson = if (userVariables.isEmpty()) "{}" else json.encodeToString(userVariables)
        val storageJson = encryptedStorage?.getSnapshotJson(pluginId) ?: "{}"
        val effectiveScriptCode = codeBundle?.entryCode ?: scriptCode
        val codeSha256 = codeBundle?.effectiveCodeSha256
            ?: PluginBundleDigest.compute(
                scriptCode = effectiveScriptCode,
                entryModulePath = null,
                packageModules = emptyMap(),
            )
        val trafficCtx = coroutineContext.pluginTrafficContext()
        val defaultPriority = if (methodPath in HIGH_PRIORITY_METHODS) {
            PluginTrafficPriority.HIGH
        } else {
            PluginTrafficPriority.NORMAL
        }
        val priority = when {
            trafficCtx?.isAgentRequest == true -> trafficCtx.priority
            trafficCtx != null && trafficCtx.priority != PluginTrafficPriority.NORMAL -> trafficCtx.priority
            else -> defaultPriority
        }
        val effectiveEndpointTag = trafficCtx?.endpointTag ?: methodPath
        val effectiveLimits = resolveWatchdogLimits(methodPath)
        val startNanos = System.nanoTime()
        val eval = try {
            jsEngine.evaluate(
                PluginJsEvalRequest(
                    pluginId = pluginId,
                    mode = PluginEvalMode.CALL_MUSICFREE_METHOD,
                    scriptCode = effectiveScriptCode,
                    methodPath = methodPath,
                    argsJson = json.encodeToString(JsonArray.serializer(), args),
                    userVariablesJson = varsJson,
                    storageJson = storageJson,
                    language = languageProvider(),
                    entryModulePath = codeBundle?.entryModulePath,
                    packageModules = codeBundle?.packageModules.orEmpty(),
                    packageLocalesJson = codeBundle?.packageLocalesJson,
                    limits = effectiveLimits,
                    codeSha256 = codeSha256,
                    priority = priority,
                    accountScopeKey = trafficCtx?.accountScopeKey,
                    endpointTag = effectiveEndpointTag,
                    isAgentRequest = trafficCtx?.isAgentRequest == true,
                    maxTotalWaitMs = trafficCtx?.maxTotalWaitMs,
                ),
            )
        } catch (t: Throwable) {
            val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
            if (t !is kotlinx.coroutines.CancellationException) {
                diagnosticLogger.log(
                    level = PluginLogLevel.ERROR,
                    category = PluginLogCategory.SANDBOX,
                    pluginId = pluginId,
                    event = "method_exception",
                    message = "$methodPath threw ${t.javaClass.simpleName} (${durationMs}ms): ${t.message.orEmpty()}",
                )
            }
            throw t
        }
        val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
        if (!eval.storagePatchJson.isNullOrBlank()) {
            try {
                encryptedStorage?.applyPatchJson(pluginId, eval.storagePatchJson)
            } catch (quotaErr: IllegalArgumentException) {
                diagnosticLogger.log(
                    level = PluginLogLevel.WARN,
                    category = PluginLogCategory.STORAGE,
                    pluginId = pluginId,
                    event = "storage_quota_exceeded",
                    message = "env.storage quota exceeded during $methodPath: ${quotaErr.message.orEmpty()}",
                )
                if (eval.ok) {
                    throw PluginScriptException(
                        message = quotaErr.message ?: "Plugin storage quota exceeded",
                        errorCode = "STORAGE_QUOTA_EXCEEDED",
                        cause = quotaErr,
                        consoleLogs = eval.consoleLogs,
                    )
                }
            }
        }
        if (!eval.ok) {
            val msg = eval.errorMessage ?: "Plugin method '$methodPath' failed"
            val stackSnippet = eval.consoleLogs.lastOrNull { it.contains("[stack]") }
            diagnosticLogger.log(
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.SANDBOX,
                pluginId = pluginId,
                event = "method_failed",
                message = "$methodPath failed (${durationMs}ms): $msg",
                detail = buildString {
                    append("code=${eval.errorCode ?: "JS_ERROR"}")
                    if (!stackSnippet.isNullOrBlank()) {
                        append(" stack=$stackSnippet")
                    }
                },
            )
            if (eval.errorCode == PluginJsEvalResult.ERROR_BUDGET_EXHAUSTED) {
                throw PluginSourceException(
                    code = PluginErrorCode.RATE_LIMITED,
                    message = msg,
                    httpStatus = eval.errorHttpStatus,
                    retryAfterMs = eval.errorRetryAfterMs,
                    unknownRecovery = false,
                )
            }
            val structuredCode = PluginErrorCode.fromWireKey(eval.errorCode)
            if (structuredCode != null) {
                var resolvedRetryAfterMs = eval.errorRetryAfterMs
                var resolvedUnknownRecovery = eval.errorUnknownRecovery
                if (structuredCode == PluginErrorCode.RATE_LIMITED) {
                    val resolution = when {
                        resolvedRetryAfterMs != null -> RetryAfterResolution.Known(resolvedRetryAfterMs.coerceAtLeast(0L))
                        !eval.errorRetryAfterHeader.isNullOrBlank() ->
                            PluginRateLimitStateStore.parseRetryAfter(eval.errorRetryAfterHeader, clockMs())
                        else -> RetryAfterResolution.Unknown
                    }
                    val endpointKey = PluginRateLimitStateStore.buildEndpointKey(
                        accountScopeKey = trafficCtx?.accountScopeKey,
                        host = null,
                        encodedPath = null,
                        endpointTag = effectiveEndpointTag,
                    )
                    httpProxy?.recordPluginRateLimited(
                        pluginId = pluginId,
                        endpointKey = endpointKey,
                        resolution = resolution,
                        reason = msg,
                    )
                    val snapshot = (httpProxy as? PluginRateLimitInspector)?.rateLimitSnapshot(pluginId, endpointKey)
                    when {
                        resolution is RetryAfterResolution.Known -> {
                            resolvedRetryAfterMs = resolution.durationMs
                            resolvedUnknownRecovery = false
                        }
                        snapshot != null && snapshot.isCoolingDown && !snapshot.unknownRecovery && snapshot.remainingCooldownMs > 0L -> {
                            resolvedRetryAfterMs = snapshot.remainingCooldownMs
                            resolvedUnknownRecovery = false
                        }
                        else -> {
                            resolvedRetryAfterMs = null
                            resolvedUnknownRecovery = true
                        }
                    }
                }
                throw PluginSourceException(
                    code = structuredCode,
                    message = msg,
                    httpStatus = eval.errorHttpStatus,
                    retryAfterMs = resolvedRetryAfterMs,
                    unknownRecovery = resolvedUnknownRecovery,
                )
            }
            throw PluginScriptException(
                message = msg,
                errorCode = eval.errorCode,
                consoleLogs = eval.consoleLogs,
            )
        }
        val isNotableMethod = methodPath in NOTABLE_METHODS || durationMs >= SLOW_METHOD_THRESHOLD_MS
        diagnosticLogger.log(
            level = if (isNotableMethod) PluginLogLevel.INFO else PluginLogLevel.DEBUG,
            category = PluginLogCategory.SANDBOX,
            pluginId = pluginId,
            event = "method_ok",
            message = "$methodPath completed (${durationMs}ms)",
            detail = if (durationMs >= SLOW_METHOD_THRESHOLD_MS) "slow=true priority=${priority.name}" else null,
        )
        val rawText = eval.resultJson?.takeIf { it.isNotBlank() } ?: return JsonNull
        return runSuspendCatching { json.parseToJsonElement(rawText) }.getOrDefault(JsonNull)
    }

    fun extractArrayAndIsEnd(raw: JsonElement): Pair<JsonArray, Boolean> = when (raw) {
        is JsonArray -> raw to true
        is JsonObject -> {
            val arr = (raw["data"] as? JsonArray)
                ?: (raw["episodes"] as? JsonArray)
                ?: (raw["podcasts"] as? JsonArray)
                ?: (raw["musicList"] as? JsonArray)
                ?: (raw["items"] as? JsonArray)
                ?: (raw["list"] as? JsonArray)
                ?: JsonArray(emptyList())
            val isEnd = raw.bool("isEnd") ?: true
            arr to isEnd
        }
        else -> JsonArray(emptyList()) to true
    }

    fun parseMutationBooleanResult(
        raw: JsonElement,
        defaultValue: Boolean,
        methodName: String,
        valueKey: String,
    ): Boolean = when (raw) {
        is JsonPrimitive -> raw.booleanOrNull ?: defaultValue
        is JsonObject -> {
            if (raw.bool("ok") == false) {
                throw PluginScriptException(raw.str("message") ?: "$methodName failed")
            }
            raw.bool(valueKey)
                ?: if (valueKey == "saved") {
                    raw.bool("subscribed") ?: raw.bool("subed") ?: raw.bool("followed")
                } else {
                    null
                }
                ?: defaultValue
        }
        else -> defaultValue
    }

    fun assertMutationSucceeded(raw: JsonElement, methodName: String) {
        when (raw) {
            is JsonPrimitive -> {
                if (raw.booleanOrNull == false) {
                    throw PluginScriptException("$methodName returned false")
                }
            }
            is JsonObject -> {
                if (raw.bool("ok") == false) {
                    throw PluginScriptException(raw.str("message") ?: "$methodName failed")
                }
            }
            else -> Unit
        }
    }

    internal fun resolveWatchdogLimits(methodPath: String): PluginWatchdogLimits {
        if (methodPath != PluginHookRegistry.SYNC_CATALOG_PAGE) return limits
        val expandedTotalMs = maxOf(limits.totalTimeoutMs, SYNC_CATALOG_TOTAL_TIMEOUT_MS)
        val expandedSingleMs = maxOf(limits.singleCallTimeoutMs, SYNC_CATALOG_SINGLE_CALL_TIMEOUT_MS)
            .coerceAtMost(expandedTotalMs)
        return limits.copy(
            singleCallTimeoutMs = expandedSingleMs,
            totalTimeoutMs = expandedTotalMs,
        )
    }

    private companion object {
        const val SLOW_METHOD_THRESHOLD_MS: Long = 500L
        const val SYNC_CATALOG_SINGLE_CALL_TIMEOUT_MS: Long = 15_000L
        const val SYNC_CATALOG_TOTAL_TIMEOUT_MS: Long = 20_000L
        val HIGH_PRIORITY_METHODS: Set<String> = setOf(
            PluginHookRegistry.GET_MEDIA_SOURCE,
            PluginHookRegistry.ACQUIRE_DRM_LICENSE,
            PluginHookRegistry.GET_AUTH_STATUS,
            PluginHookRegistry.LOGOUT,
            "qrAuth.createQr",
            "qrAuth.pollQr",
        )
        val NOTABLE_METHODS: Set<String> = HIGH_PRIORITY_METHODS
    }
}
