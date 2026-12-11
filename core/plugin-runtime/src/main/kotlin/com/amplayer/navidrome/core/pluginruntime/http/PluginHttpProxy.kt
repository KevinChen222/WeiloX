package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedCookieJar
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@Serializable
data class PluginHttpRequest(
    val pluginId: String = "",
    val requestId: String = "",
    val method: String = "GET",
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val bodyText: String? = null,
    val bodyBase64: String? = null,
    val responseType: String = "text",
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    val followRedirects: Boolean = true,
    val sendCookies: Boolean = true,
    val saveResponseCookies: Boolean? = null,
) {
    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 10_000L
        const val MIN_TIMEOUT_MS: Long = 500L
        const val MAX_TIMEOUT_MS: Long = 15_000L
    }
}

@Serializable
data class PluginHttpResponse(
    val status: Int,
    val statusText: String = "",
    val url: String = "",
    val headers: Map<String, String> = emptyMap(),
    val multiHeaders: Map<String, List<String>> = emptyMap(),
    val bodyText: String? = null,
    val bodyBase64: String? = null,
    val error: String? = null,
)

/**
 * Host-side HTTP proxy invoked by sandboxed plugin scripts (`axios` and `lx.request`).
 *
 * Uses a dedicated OkHttp connection pool isolated from Subsonic's 4-slot concurrency budget
 * and TOFU certificate pinning, paired with per-plugin encrypted [PluginEncryptedCookieJar].
 */
interface PluginHttpProxy {
    suspend fun execute(request: PluginHttpRequest): PluginHttpResponse
    fun updatePluginPolicy(pluginId: String, policy: PluginRequestPolicy) {}
    fun removePluginPolicy(pluginId: String) {}
    fun cancelRequest(requestId: String)
    fun cancelPlugin(pluginId: String)
    fun cancelAll()
}

internal data class PluginHttpCallTag(
    val pluginId: String,
    val requestId: String,
)

class OkHttpPluginHttpProxy(
    private val cookieJarRegistry: PluginCookieJarRegistry,
    private val baseClient: OkHttpClient = createDefaultPluginOkHttpClient(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val maxRetryAfterMs: Long = PluginRequestPolicy.DEFAULT_MAX_RETRY_AFTER_MS,
) : PluginHttpProxy {

    private class PluginTrafficGate(
        @Volatile var policy: PluginRequestPolicy,
    ) {
        val semaphore: Semaphore = Semaphore(policy.effectiveMaxConcurrentRequests)
        val pacingMutex: Mutex = Mutex()
        var nextAllowedDispatchMs: Long = 0L

        @Volatile
        var cooldownUntilMs: Long = 0L
    }

    private val trafficGates = ConcurrentHashMap<String, PluginTrafficGate>()

    override fun updatePluginPolicy(pluginId: String, policy: PluginRequestPolicy) {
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

    override fun removePluginPolicy(pluginId: String) {
        val key = pluginId.trim()
        if (key.isNotEmpty()) {
            trafficGates.remove(key)
        }
    }

    override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse = withContext(Dispatchers.IO) {
        val parsedUrl = request.url.trim().toHttpUrlOrNull()
            ?: return@withContext PluginHttpResponse(
                status = 0,
                error = "Invalid HTTP URL: ${request.url}",
            )
        if (parsedUrl.scheme != "http" && parsedUrl.scheme != "https") {
            return@withContext PluginHttpResponse(
                status = 0,
                error = "Blocked non-HTTP(S) scheme: ${parsedUrl.scheme}",
            )
        }

        val gate = gateFor(request.pluginId)
        gate.semaphore.withPermit {
            awaitPolicyPacingAndCooldown(gate)
            executeGuarded(request, parsedUrl, gate)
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

    private suspend fun executeGuarded(
        request: PluginHttpRequest,
        parsedUrl: HttpUrl,
        gate: PluginTrafficGate,
    ): PluginHttpResponse {
        val normalizedMethod = request.method.trim().uppercase(Locale.ROOT).ifEmpty { "GET" }
        val cookieJar = cookieJarRegistry.cookieJarFor(request.pluginId)
        val explicitCookieEntry = request.headers.entries.lastOrNull { (k, _) ->
            k.trim().equals("cookie", ignoreCase = true)
        }
        val hasExplicitEmptyCookie = explicitCookieEntry != null && explicitCookieEntry.value.isBlank()
        val hasExplicitNonEmptyCookie = explicitCookieEntry != null && explicitCookieEntry.value.isNotBlank()
        val replaceCookieHeader = request.headers.entries.any { (k, v) ->
            k.trim().equals(HEADER_REPLACE_COOKIE, ignoreCase = true) && v.trim().equals("true", ignoreCase = true)
        }
        val effectiveSendCookies = request.sendCookies && !hasExplicitEmptyCookie
        val effectiveSaveResponseCookies = request.saveResponseCookies ?: effectiveSendCookies

        val effectiveCookieJar: okhttp3.CookieJar = when {
            !effectiveSendCookies && !effectiveSaveResponseCookies -> okhttp3.CookieJar.NO_COOKIES
            !effectiveSendCookies || hasExplicitNonEmptyCookie -> object : okhttp3.CookieJar {
                override fun saveFromResponse(url: HttpUrl, cookies: List<okhttp3.Cookie>) {
                    if (effectiveSaveResponseCookies) {
                        cookieJar.saveFromResponse(url, cookies)
                    }
                }

                override fun loadForRequest(url: HttpUrl): List<okhttp3.Cookie> = emptyList()
            }
            else -> cookieJar
        }
        val effectiveTimeoutMs = request.timeoutMs.coerceIn(
            PluginHttpRequest.MIN_TIMEOUT_MS,
            PluginHttpRequest.MAX_TIMEOUT_MS,
        )

        val callClient = baseClient.newBuilder()
            .cookieJar(effectiveCookieJar)
            .followRedirects(request.followRedirects)
            .followSslRedirects(request.followRedirects)
            .connectTimeout(effectiveTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(effectiveTimeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(effectiveTimeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(effectiveTimeoutMs + 2_000L, TimeUnit.MILLISECONDS)
            .build()

        val okRequest = buildOkHttpRequest(
            parsedUrl = parsedUrl,
            method = normalizedMethod,
            request = request,
            cookieJar = cookieJar,
            effectiveSendCookies = effectiveSendCookies,
            replaceCookieHeader = replaceCookieHeader,
        )

        val call = callClient.newCall(okRequest)
        return try {
            val response = call.awaitResponse()
            response.use { res ->
                if (res.code == HTTP_TOO_MANY_REQUESTS && gate.policy.respectRetryAfter) {
                    val cooldownMs = parseRetryAfterMs(res.header("Retry-After"), clockMs())
                        .coerceIn(0L, maxRetryAfterMs)
                    val untilMs = clockMs() + cooldownMs
                    if (untilMs > gate.cooldownUntilMs) {
                        gate.cooldownUntilMs = untilMs
                    }
                }

                val rawBytes = readBoundedResponseBytes(res)
                val multiMap = LinkedHashMap<String, MutableList<String>>()
                val singleMap = LinkedHashMap<String, String>()
                for (i in 0 until res.headers.size) {
                    val key = res.headers.name(i).lowercase(Locale.ROOT)
                    val value = res.headers.value(i)
                    multiMap.getOrPut(key) { mutableListOf() }.add(value)
                }
                for ((k, values) in multiMap) {
                    singleMap[k] = if (k == "set-cookie") {
                        values.joinToString("\n")
                    } else {
                        values.joinToString(", ")
                    }
                }

                val isBinary = request.responseType.equals("arraybuffer", ignoreCase = true)
                PluginHttpResponse(
                    status = res.code,
                    statusText = res.message,
                    url = res.request.url.toString(),
                    headers = singleMap,
                    multiHeaders = multiMap,
                    bodyText = if (isBinary) null else rawBytes.toString(Charsets.UTF_8),
                    bodyBase64 = if (isBinary) Base64.getEncoder().encodeToString(rawBytes) else null,
                )
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            PluginHttpResponse(
                status = 0,
                url = parsedUrl.toString(),
                error = t.message ?: t::class.java.simpleName,
            )
        }
    }

    override fun cancelRequest(requestId: String) {
        if (requestId.isBlank()) return
        cancelMatching { tag -> tag.requestId == requestId }
    }

    override fun cancelPlugin(pluginId: String) {
        if (pluginId.isBlank()) return
        cancelMatching { tag -> tag.pluginId == pluginId }
    }

    override fun cancelAll() {
        baseClient.dispatcher.cancelAll()
    }

    private fun cancelMatching(predicate: (PluginHttpCallTag) -> Boolean) {
        val dispatcher = baseClient.dispatcher
        for (call in dispatcher.queuedCalls()) {
            val tag = call.request().tag(PluginHttpCallTag::class.java)
            if (tag != null && predicate(tag)) {
                call.cancel()
            }
        }
        for (call in dispatcher.runningCalls()) {
            val tag = call.request().tag(PluginHttpCallTag::class.java)
            if (tag != null && predicate(tag)) {
                call.cancel()
            }
        }
    }

    private fun buildOkHttpRequest(
        parsedUrl: HttpUrl,
        method: String,
        request: PluginHttpRequest,
        cookieJar: PluginEncryptedCookieJar,
        effectiveSendCookies: Boolean,
        replaceCookieHeader: Boolean,
    ): Request {
        val builder = Request.Builder()
            .url(parsedUrl)
            .tag(PluginHttpCallTag::class.java, PluginHttpCallTag(request.pluginId, request.requestId))

        var explicitContentType: String? = null
        var explicitUserAgent = false
        var explicitCookie: String? = null

        for ((rawKey, value) in request.headers) {
            val key = rawKey.trim()
            if (key.isEmpty()) continue
            when (key.lowercase(Locale.ROOT)) {
                "content-type" -> {
                    explicitContentType = value
                    builder.header(key, value)
                }
                "user-agent" -> {
                    explicitUserAgent = true
                    builder.header(key, value)
                }
                "cookie" -> {
                    explicitCookie = value
                }
                "content-length", "host", "accept-encoding", HEADER_REPLACE_COOKIE_LOWER -> {
                    // Managed safely by OkHttp or host proxy directives.
                }
                else -> builder.header(key, value)
            }
        }

        if (!explicitUserAgent) {
            builder.header("User-Agent", DEFAULT_USER_AGENT)
        }

        // Attach explicit plugin Cookie header; merge jar cookies only when credentials are enabled
        // and the caller did not request cookie replacement.
        if (!explicitCookie.isNullOrBlank()) {
            if (!effectiveSendCookies || replaceCookieHeader) {
                val explicitPairs = PluginEncryptedCookieJar.parseCookieHeaderPairs(explicitCookie)
                if (explicitPairs.isNotEmpty()) {
                    builder.header("Cookie", explicitPairs.entries.joinToString("; ") { (k, v) -> "$k=$v" })
                } else {
                    builder.header("Cookie", explicitCookie.trim())
                }
            } else {
                val jarCookies = cookieJar.loadForRequest(parsedUrl)
                val merged = LinkedHashMap<String, String>()
                for (c in jarCookies) {
                    merged[c.name] = c.value
                }
                for ((k, v) in PluginEncryptedCookieJar.parseCookieHeaderPairs(explicitCookie)) {
                    merged[k] = v
                }
                if (merged.isNotEmpty()) {
                    builder.header("Cookie", merged.entries.joinToString("; ") { (k, v) -> "$k=$v" })
                }
            }
        }

        val mediaType = explicitContentType?.toMediaTypeOrNull()
        val requestBody: RequestBody? = when {
            request.bodyBase64 != null -> {
                val bytes = Base64.getDecoder().decode(request.bodyBase64)
                bytes.toRequestBody(mediaType)
            }
            request.bodyText != null -> {
                request.bodyText.toRequestBody(mediaType)
            }
            method in METHODS_REQUIRING_BODY -> {
                ByteArray(0).toRequestBody(mediaType)
            }
            else -> null
        }

        builder.method(method, requestBody)
        return builder.build()
    }

    private fun readBoundedResponseBytes(response: Response): ByteArray {
        val source = response.body.source()
        val buffer = Buffer()
        var total = 0L
        while (true) {
            val read = source.read(buffer, 16_384L)
            if (read == -1L) break
            total += read
            if (total > MAX_RESPONSE_BYTES) {
                throw IOException("Plugin HTTP response exceeded ${MAX_RESPONSE_BYTES / (1024 * 1024)} MiB limit")
            }
        }
        return buffer.readByteArray()
    }

    private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        response.close()
                    }
                }
            },
        )
    }

    companion object {
        private const val HEADER_REPLACE_COOKIE: String = "X-WeiloX-Replace-Cookie"
        private const val HEADER_REPLACE_COOKIE_LOWER: String = "x-weilox-replace-cookie"
        private const val HTTP_TOO_MANY_REQUESTS: Int = 429
        private const val DEFAULT_429_FALLBACK_COOLDOWN_MS: Long = 1_000L
        private const val MAX_RESPONSE_BYTES: Long = 8L * 1024L * 1024L
        private const val DEFAULT_USER_AGENT: String =
            "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private val METHODS_REQUIRING_BODY = setOf("POST", "PUT", "PATCH")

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

        fun createDefaultPluginOkHttpClient(): OkHttpClient {
            val dispatcher = Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 8
            }
            return OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(ConnectionPool(8, 3, TimeUnit.MINUTES))
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}
