package com.amplayer.navidrome.core.pluginruntime.sandbox

import com.amplayer.navidrome.core.pluginruntime.bridge.PluginCheerioBridge
import com.amplayer.navidrome.core.pluginruntime.bridge.PluginCryptoBridge
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.http.PluginTrafficPriority
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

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

internal class QuickJsEvalSettlement {
    val settled = AtomicBoolean(false)
    val resultJson = AtomicReference<String?>(null)
    val errorMessage = AtomicReference<String?>(null)
    val errorCode = AtomicReference<String?>(null)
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
        envInitJson: String,
        runnerConfigJson: String,
        httpBridge: SandboxHttpBridge,
        cheerioBridge: PluginCheerioBridge,
        activeHostIo: AtomicInteger,
        jsTurnStartNanos: AtomicLong,
        activeRequestIds: MutableSet<String>,
        isCancelled: () -> Boolean,
        settlement: QuickJsEvalSettlement,
    ) {
        qjs.function("__hostGetEnvInit") { envInitJson }
        qjs.function("__hostGetRunnerConfig") { runnerConfigJson }

        qjs.asyncFunction("__hostHttpRequest") { args ->
            if (isCancelled()) throw CancellationException("Sandbox evaluation cancelled")
            val rawReqJson = args.getOrNull(0)?.toString().orEmpty()
            val parsedReq = json.decodeFromString(PluginHttpRequest.serializer(), rawReqJson)
                .copy(pluginId = pluginId, evalId = evalId, priority = priority)
            val reqId = parsedReq.requestId
            if (reqId.isNotEmpty()) activeRequestIds.add(reqId)
            activeHostIo.incrementAndGet()
            try {
                val resp = httpBridge.executeHttp(parsedReq)
                if (isCancelled()) throw CancellationException("Sandbox evaluation cancelled")
                json.encodeToString(PluginHttpResponse.serializer(), resp)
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
            }
            Unit
        }
    }

    internal fun parseConsoleLogsJson(raw: String?): List<String> {
        if (raw.isNullOrBlank() || raw == "null") return emptyList()
        return runCatching { json.decodeFromString(stringListSerializer, raw) }.getOrDefault(emptyList())
    }
}
