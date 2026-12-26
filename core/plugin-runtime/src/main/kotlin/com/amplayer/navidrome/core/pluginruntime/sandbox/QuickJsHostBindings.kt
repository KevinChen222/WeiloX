package com.amplayer.navidrome.core.pluginruntime.sandbox

import com.amplayer.navidrome.core.pluginruntime.bridge.PluginCheerioBridge
import com.amplayer.navidrome.core.pluginruntime.bridge.PluginCryptoBridge
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.http.PluginTrafficBudgetExceededException
import com.amplayer.navidrome.core.pluginruntime.http.PluginTrafficPriority
import com.amplayer.navidrome.core.source.PluginSourceException
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

@Serializable
data class SandboxEndpointInfo(
    val id: String,
    val label: String = "",
    val url: String,
    val networkScope: String = "ANY",
    val allowInsecureHttp: Boolean = false,
    val hasPinnedCert: Boolean = false,
    val isPreferred: Boolean = false,
    val isActive: Boolean = false,
    val status: String = "UNTESTED",
    val latencyMs: Long? = null,
)

@Serializable
data class SandboxNetworkInfo(
    val type: String = "unknown",
    val isMetered: Boolean = false,
    val label: String = "",
)

@Serializable
internal data class SandboxEnvInitPayload(
    val language: String? = null,
    val packageLocalesJson: String? = null,
    val userVariablesJson: String? = null,
    val storageJson: String? = null,
    val lxScriptInfoJson: String? = null,
    val lxFallbackRawScript: String? = null,
    val packageJsonModulesJson: String? = null,
    val registerQueuePaths: List<String> = emptyList(),
    val clientUserAgent: String? = null,
    val clientAcceptLanguage: String? = null,
    val packageId: String = "",
    val instanceId: String? = null,
    val endpoints: List<SandboxEndpointInfo> = emptyList(),
    val network: SandboxNetworkInfo = SandboxNetworkInfo(),
)

@Serializable
internal data class SandboxRunnerConfigPayload(
    val mode: String,
    val multiFile: Boolean,
    val entryModulePath: String? = null,
    val methodPath: String? = null,
    val argsJson: String = "[]",
    val lxSourceKey: String? = null,
    val lxAction: String? = null,
    val lxInfoJson: String? = null,
)

@Serializable
internal data class JsErrorMetaPayload(
    val httpStatus: Int? = null,
    val retryAfterMs: Long? = null,
    val retryAfterHeader: String? = null,
    val unknownRecovery: Boolean = false,
)

@Serializable
private data class JsHttpResponseEnvelope(
    val status: Int,
    val statusText: String = "",
    val url: String = "",
    val headers: Map<String, String> = emptyMap(),
    val multiHeaders: Map<String, List<String>> = emptyMap(),
    val bodyText: String? = null,
    val bodyBase64: String? = null,
    val bodyTextHandle: String? = null,
    val bodyBase64Handle: String? = null,
    val error: String? = null,
    val errorCode: String? = null,
    val retryAfterMs: Long? = null,
    val unknownRecovery: Boolean = false,
    val certFingerprint: String? = null,
    val certSubject: String? = null,
    val certIssuer: String? = null,
)

internal fun PluginSourceException.toPluginHttpErrorResponse(): PluginHttpResponse = PluginHttpResponse(
    status = httpStatus ?: 0,
    error = message ?: code.name,
    errorCode = if (this is PluginTrafficBudgetExceededException) {
        PluginJsEvalResult.ERROR_BUDGET_EXHAUSTED
    } else {
        code.name
    },
    retryAfterMs = retryAfterMs,
    unknownRecovery = unknownRecovery,
)

internal class QuickJsEvalSettlement {
    val settled = AtomicBoolean(false)
    val resultJson = AtomicReference<String?>(null)
    val errorMessage = AtomicReference<String?>(null)
    val errorCode = AtomicReference<String?>(null)
    val errorHttpStatus = AtomicReference<Int?>(null)
    val errorRetryAfterMs = AtomicReference<Long?>(null)
    val errorRetryAfterHeader = AtomicReference<String?>(null)
    val errorUnknownRecovery = AtomicBoolean(false)
    val storagePatchJson = AtomicReference<String?>(null)
    val consoleLogs = AtomicReference<List<String>>(emptyList())
}

/**
 * Attaches host I/O, JCA crypto, Jsoup DOM, timer, and evaluation-settlement bindings to a fresh
 * [QuickJs] VM instance.
 */
internal class QuickJsHostBindings(
    private val json: Json,
    private val cryptoBridge: PluginCryptoBridge,
) {
    private val stringListSerializer = ListSerializer(String.serializer())
    private val stringMapSerializer = MapSerializer(String.serializer(), String.serializer())

    fun bind(
        qjs: QuickJs,
        pluginId: String,
        evalId: String = "",
        priority: PluginTrafficPriority = PluginTrafficPriority.NORMAL,
        accountScopeKey: String? = null,
        endpointTag: String? = null,
        isAgentRequest: Boolean = false,
        maxTotalWaitMs: Long? = null,
        envInitJson: String,
        runnerConfigJson: String,
        httpBridge: SandboxHttpBridge,
        httpBodyStore: ConcurrentHashMap<String, String> = ConcurrentHashMap(),
        cheerioBridge: PluginCheerioBridge,
        activeHostIo: AtomicInteger,
        jsTurnStartNanos: AtomicLong,
        activeRequestIds: MutableSet<String>,
        isCancelled: () -> Boolean,
        settlement: QuickJsEvalSettlement,
    ) {
        val bodyHandleSeq = AtomicLong(0L)
        qjs.function("__hostGetEnvInit") { envInitJson }
        qjs.function("__hostGetRunnerConfig") { runnerConfigJson }

        // Take-once raw body retrieval avoids double-JSON-escaping multi-MB payloads across JNI.
        qjs.function("__hostTakeHttpBody") { args ->
            val handle = args.getOrNull(0)?.toString().orEmpty()
            if (handle.isEmpty()) "" else httpBodyStore.remove(handle) ?: ""
        }

        qjs.asyncFunction("__hostHttpRequest") { args ->
            if (isCancelled()) throw CancellationException("Sandbox evaluation cancelled")
            val rawReqJson = args.getOrNull(0)?.toString().orEmpty()
            val parsedReq = json.decodeFromString(PluginHttpRequest.serializer(), rawReqJson).copy(
                pluginId = pluginId,
                evalId = evalId,
                priority = priority,
                accountScopeKey = accountScopeKey,
                endpointTag = endpointTag,
                isAgentRequest = isAgentRequest,
                maxTotalWaitMs = maxTotalWaitMs,
            )
            val reqId = parsedReq.requestId
            if (reqId.isNotEmpty()) activeRequestIds.add(reqId)
            activeHostIo.incrementAndGet()
            try {
                val resp = try {
                    httpBridge.executeHttp(parsedReq)
                } catch (ex: PluginSourceException) {
                    ex.toPluginHttpErrorResponse()
                }
                if (isCancelled()) throw CancellationException("Sandbox evaluation cancelled")
                val bodyTextHandle = resp.bodyText
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { body ->
                        val handle = "bt_${bodyHandleSeq.incrementAndGet()}"
                        httpBodyStore[handle] = body
                        handle
                    }
                val bodyBase64Handle = resp.bodyBase64
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { body ->
                        val handle = "b64_${bodyHandleSeq.incrementAndGet()}"
                        httpBodyStore[handle] = body
                        handle
                    }
                val envelope = JsHttpResponseEnvelope(
                    status = resp.status,
                    statusText = resp.statusText,
                    url = resp.url,
                    headers = resp.headers,
                    multiHeaders = resp.multiHeaders,
                    bodyText = if (bodyTextHandle != null) null else resp.bodyText,
                    bodyBase64 = if (bodyBase64Handle != null) null else resp.bodyBase64,
                    bodyTextHandle = bodyTextHandle,
                    bodyBase64Handle = bodyBase64Handle,
                    error = resp.error,
                    errorCode = resp.errorCode,
                    retryAfterMs = resp.retryAfterMs,
                    unknownRecovery = resp.unknownRecovery,
                    certFingerprint = resp.certFingerprint,
                    certSubject = resp.certSubject,
                    certIssuer = resp.certIssuer,
                )
                json.encodeToString(JsHttpResponseEnvelope.serializer(), envelope)
            } finally {
                if (reqId.isNotEmpty()) activeRequestIds.remove(reqId)
                jsTurnStartNanos.set(System.nanoTime())
                activeHostIo.decrementAndGet()
            }
        }

        qjs.function("__hostHttpCancel") { args ->
            val reqId = args.getOrNull(0)?.toString().orEmpty()
            if (reqId.isNotEmpty()) {
                httpBridge.cancelHttp(reqId)
            }
            Unit
        }

        qjs.function("__hostGetCookies") { args ->
            val targetUrl = args.getOrNull(0)?.toString().orEmpty()
            if (targetUrl.isBlank()) {
                "{}"
            } else {
                val cookies = runCatching {
                    httpBridge.getCookiesForUrl(pluginId = pluginId, url = targetUrl)
                }.getOrDefault(emptyMap())
                if (cookies.isEmpty()) "{}" else json.encodeToString(stringMapSerializer, cookies)
            }
        }

        // Security invariant: JS may only report non-TLS reachability outcomes; CERT_UNTRUSTED is host-only.
        qjs.function("__hostReportEndpointOutcome") { args ->
            val endpointId = args.getOrNull(0)?.toString()?.trim().orEmpty()
            if (endpointId.isNotEmpty()) {
                val ok = (args.getOrNull(1) as? Boolean) ?: false
                val latencyMs = (args.getOrNull(2) as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
                val statusCode = (args.getOrNull(3) as? Number)?.toInt()?.coerceAtLeast(0) ?: 0
                val rawErrCode = args.getOrNull(4)?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
                val safeErrCode = rawErrCode?.takeUnless { it.equals("CERT_UNTRUSTED", ignoreCase = true) }
                runCatching {
                    httpBridge.reportEndpointOutcome(
                        pluginId = pluginId,
                        endpointId = endpointId,
                        ok = ok,
                        latencyMs = latencyMs,
                        statusCode = statusCode,
                        errorCode = safeErrCode,
                    )
                }
            }
            Unit
        }

        qjs.asyncFunction("__hostDelay") { args ->
            if (isCancelled()) throw CancellationException("Sandbox evaluation cancelled")
            val ms = (args.getOrNull(0) as? Number)?.toLong()?.coerceIn(0L, 5_000L) ?: 0L
            activeHostIo.incrementAndGet()
            try {
                delay(ms)
                true
            } finally {
                jsTurnStartNanos.set(System.nanoTime())
                activeHostIo.decrementAndGet()
            }
        }

        qjs.function("__hostCryptoHash") { args ->
            cryptoBridge.hashBase64(
                algorithm = args.getOrNull(0)?.toString().orEmpty(),
                dataBase64 = args.getOrNull(1)?.toString().orEmpty(),
            )
        }

        qjs.function("__hostCryptoHmac") { args ->
            cryptoBridge.hmacBase64(
                algorithm = args.getOrNull(0)?.toString().orEmpty(),
                dataBase64 = args.getOrNull(1)?.toString().orEmpty(),
                keyBase64 = args.getOrNull(2)?.toString().orEmpty(),
            )
        }

        qjs.function("__hostCryptoPbkdf2") { args ->
            cryptoBridge.pbkdf2Base64(
                passwordBase64 = args.getOrNull(0)?.toString().orEmpty(),
                saltBase64 = args.getOrNull(1)?.toString().orEmpty(),
                iterations = (args.getOrNull(2) as? Number)?.toInt() ?: 1,
                keyLengthBytes = (args.getOrNull(3) as? Number)?.toInt() ?: 16,
                hashAlgorithm = args.getOrNull(4)?.toString() ?: "SHA1",
            )
        }

        qjs.function("__hostCryptoAes") { args ->
            cryptoBridge.aesCryptBase64(
                encrypt = (args.getOrNull(0) as? Boolean) ?: true,
                dataBase64 = args.getOrNull(1)?.toString().orEmpty(),
                keyBase64 = args.getOrNull(2)?.toString().orEmpty(),
                ivBase64 = args.getOrNull(3)?.toString()?.takeIf { it.isNotEmpty() },
                mode = args.getOrNull(4)?.toString() ?: "CBC",
                padding = args.getOrNull(5)?.toString() ?: "PKCS7",
            )
        }

        qjs.function("__hostCryptoRsa") { args ->
            cryptoBridge.rsaPublicEncryptBase64(
                dataBase64 = args.getOrNull(0)?.toString().orEmpty(),
                publicKeyPem = args.getOrNull(1)?.toString().orEmpty(),
                padding = args.getOrNull(2)?.toString() ?: "NOPADDING",
            )
        }

        qjs.function("__hostCryptoRandomBytes") { args ->
            cryptoBridge.randomBytesBase64((args.getOrNull(0) as? Number)?.toInt() ?: 16)
        }

        qjs.function("__hostZlibInflate") { args ->
            cryptoBridge.zlibInflateBase64(args.getOrNull(0)?.toString().orEmpty())
        }

        qjs.function("__hostZlibDeflate") { args ->
            cryptoBridge.zlibDeflateBase64(args.getOrNull(0)?.toString().orEmpty())
        }

        qjs.function("__hostCheerio") { args ->
            cheerioBridge.executeJson(args.getOrNull(0)?.toString().orEmpty())
        }

        qjs.function("__hostResolveResult") { args ->
            if (settlement.settled.compareAndSet(false, true)) {
                settlement.resultJson.set(args.getOrNull(0)?.toString() ?: "null")
                settlement.storagePatchJson.set(
                    args.getOrNull(1)?.toString()?.takeIf { it.isNotBlank() && it != "null" },
                )
                settlement.consoleLogs.set(parseConsoleLogsJson(args.getOrNull(2)?.toString()))
            }
            Unit
        }

        qjs.function("__hostRejectResult") { args ->
            if (settlement.settled.compareAndSet(false, true)) {
                settlement.errorMessage.set(args.getOrNull(0)?.toString() ?: "Unknown JavaScript error")
                settlement.errorCode.set(args.getOrNull(1)?.toString()?.trim()?.takeIf { it.isNotEmpty() })
                settlement.storagePatchJson.set(
                    args.getOrNull(2)?.toString()?.takeIf { it.isNotBlank() && it != "null" },
                )
                settlement.consoleLogs.set(parseConsoleLogsJson(args.getOrNull(3)?.toString()))
                parseErrorMetaJson(args.getOrNull(4)?.toString())?.let { meta ->
                    settlement.errorHttpStatus.set(meta.httpStatus)
                    settlement.errorRetryAfterMs.set(meta.retryAfterMs)
                    settlement.errorRetryAfterHeader.set(meta.retryAfterHeader?.trim()?.takeIf { it.isNotEmpty() })
                    settlement.errorUnknownRecovery.set(meta.unknownRecovery)
                }
            }
            Unit
        }
    }

    private fun parseErrorMetaJson(raw: String?): JsErrorMetaPayload? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return try {
            json.decodeFromString(JsErrorMetaPayload.serializer(), raw)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    internal fun parseConsoleLogsJson(raw: String?): List<String> {
        if (raw.isNullOrBlank() || raw == "null") return emptyList()
        return runCatching { json.decodeFromString(stringListSerializer, raw) }.getOrDefault(emptyList())
    }
}
