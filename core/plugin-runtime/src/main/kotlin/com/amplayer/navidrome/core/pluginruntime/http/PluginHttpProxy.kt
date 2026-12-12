package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedCookieJar
import com.amplayer.navidrome.core.source.HostAccessDecision
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import java.io.IOException
import java.net.InetAddress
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
import okhttp3.Dns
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
    fun updatePluginNetworkPolicy(pluginId: String, policy: PluginNetworkPolicy) {}
    fun removePluginNetworkPolicy(pluginId: String) {}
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
    private val allowLoopbackForTests: Boolean = false,
    private val dns: Dns = baseClient.dns,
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
    private val networkPolicies = ConcurrentHashMap<String, PluginNetworkPolicy>()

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
            networkPolicies.remove(key)
        }
    }

    override fun updatePluginNetworkPolicy(pluginId: String, policy: PluginNetworkPolicy) {
        val key = pluginId.trim()
        if (key.isEmpty()) return
        networkPolicies[key] = policy.normalized()
    }

    override fun removePluginNetworkPolicy(pluginId: String) {
        val key = pluginId.trim()
        if (key.isNotEmpty()) {
            networkPolicies.remove(key)
        }
    }

    private fun networkPolicyFor(pluginId: String): PluginNetworkPolicy {
        val key = pluginId.trim()
        if (key.isEmpty()) return PluginNetworkPolicy.UNRESTRICTED
        return networkPolicies[key] ?: PluginNetworkPolicy.UNRESTRICTED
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

        val activeExplicitCookies: LinkedHashMap<String, String>? =
            if (effectiveSendCookies && hasExplicitNonEmptyCookie) {
                LinkedHashMap(PluginEncryptedCookieJar.parseCookieHeaderPairs(explicitCookieEntry.value))
            } else {
                null
            }

        val effectiveCookieJar: okhttp3.CookieJar = when {
            !effectiveSendCookies && !effectiveSaveResponseCookies -> okhttp3.CookieJar.NO_COOKIES
            !effectiveSendCookies || hasExplicitNonEmptyCookie -> object : okhttp3.CookieJar {
                override fun saveFromResponse(url: HttpUrl, cookies: List<okhttp3.Cookie>) {
                    if (effectiveSaveResponseCookies) {
                        cookieJar.saveFromResponse(url, cookies)
                        if (activeExplicitCookies != null) {
                            for (cookie in cookies) {
                                activeExplicitCookies.remove(cookie.name)
                            }
                        }
                    }
                }

                override fun loadForRequest(url: HttpUrl): List<okhttp3.Cookie> = emptyList()
            }
            else -> cookieJar
        }
        val networkPolicy = networkPolicyFor(request.pluginId)
        val effectiveTimeoutMs = request.timeoutMs.coerceIn(
            PluginHttpRequest.MIN_TIMEOUT_MS,
            PluginHttpRequest.MAX_TIMEOUT_MS,
        )

        val guardedDns = Dns { hostname ->
            val addresses = dns.lookup(hostname)
            validateResolvedAddresses(hostname, addresses, networkPolicy)?.let { err ->
                throw IOException(err)
            }
            addresses
        }

        val baseCallBuilder = baseClient.newBuilder()
            .dns(guardedDns)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(effectiveTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(effectiveTimeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(effectiveTimeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(effectiveTimeoutMs + 2_000L, TimeUnit.MILLISECONDS)

        val initialClient = baseCallBuilder.cookieJar(effectiveCookieJar).build()
        val crossHostClient by lazy(LazyThreadSafetyMode.NONE) {
            if (effectiveCookieJar === okhttp3.CookieJar.NO_COOKIES) {
                initialClient
            } else {
                initialClient.newBuilder().cookieJar(okhttp3.CookieJar.NO_COOKIES).build()
            }
        }

        var currentUrl = parsedUrl
        var currentRequest = buildOkHttpRequest(
            parsedUrl = parsedUrl,
            method = normalizedMethod,
            request = request,
            cookieJar = cookieJar,
            effectiveSendCookies = effectiveSendCookies,
            replaceCookieHeader = replaceCookieHeader,
        )
        var crossedOrigin = false

        try {
            var redirectCount = 0
            while (true) {
                validateTargetUrl(currentUrl, networkPolicy)?.let { blockedError ->
                    return PluginHttpResponse(
                        status = 0,
                        url = currentUrl.toString(),
                        error = blockedError,
                    )
                }

                val hopClient = if (crossedOrigin) crossHostClient else initialClient
                val response = hopClient.newCall(currentRequest).awaitResponse()

                if (request.followRedirects && isRedirectStatus(response.code)) {
                    val location = response.header("Location")?.trim()
                    if (!location.isNullOrEmpty()) {
                        val nextUrl = currentUrl.resolve(location)
                        val redirectCode = response.code
                        response.close()

                        if (nextUrl == null) {
                            return PluginHttpResponse(
                                status = 0,
                                url = currentUrl.toString(),
                                error = "Invalid redirect Location: $location",
                            )
                        }
                        if (nextUrl.scheme != "http" && nextUrl.scheme != "https") {
                            return PluginHttpResponse(
                                status = 0,
                                url = nextUrl.toString(),
                                error = "Blocked redirect to non-HTTP(S) scheme: ${nextUrl.scheme}",
                            )
                        }
                        if (redirectCount >= MAX_REDIRECTS) {
                            return PluginHttpResponse(
                                status = 0,
                                url = nextUrl.toString(),
                                error = "Too many redirects (exceeded $MAX_REDIRECTS hops)",
                            )
                        }
                        validateTargetUrl(nextUrl, networkPolicy)?.let { blockedError ->
                            return PluginHttpResponse(
                                status = 0,
                                url = nextUrl.toString(),
                                error = blockedError,
                            )
                        }

                        val hopCrossedHost = !currentUrl.host.equals(nextUrl.host, ignoreCase = true)
                        val portChanged = currentUrl.port != nextUrl.port
                        val schemeDowngraded = currentUrl.isHttps && !nextUrl.isHttps
                        val hopCrossedOrigin = hopCrossedHost || portChanged || schemeDowngraded
                        if (hopCrossedOrigin) {
                            crossedOrigin = true
                        }
                        val refreshedSameOriginCookieHeader = if (
                            !crossedOrigin &&
                            activeExplicitCookies != null &&
                            !replaceCookieHeader
                        ) {
                            buildMergedCookieHeader(
                                targetUrl = nextUrl,
                                cookieJar = cookieJar,
                                explicitOverrides = activeExplicitCookies,
                            )
                        } else {
                            null
                        }
                        currentRequest = buildRedirectRequest(
                            previous = currentRequest,
                            nextUrl = nextUrl,
                            statusCode = redirectCode,
                            stripSensitiveHeaders = crossedOrigin,
                            refreshedCookieHeader = refreshedSameOriginCookieHeader,
                            refreshCookie = !crossedOrigin && activeExplicitCookies != null && !replaceCookieHeader,
                        )
                        currentUrl = nextUrl
                        redirectCount++
                        continue
                    }
                }

                return response.use { res ->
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

                    val encodeAsBinary = when {
                        request.responseType.equals("arraybuffer", ignoreCase = true) -> true
                        request.responseType.equals("auto", ignoreCase = true) ->
                            isBinaryContentType(singleMap["content-type"])
                        else -> false
                    }
                    PluginHttpResponse(
                        status = res.code,
                        statusText = res.message,
                        url = res.request.url.toString(),
                        headers = singleMap,
                        multiHeaders = multiMap,
                        bodyText = if (encodeAsBinary) null else rawBytes.toString(Charsets.UTF_8),
                        bodyBase64 = if (encodeAsBinary) Base64.getEncoder().encodeToString(rawBytes) else null,
                    )
                }
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            return PluginHttpResponse(
                status = 0,
                url = currentUrl.toString(),
                error = t.message ?: t::class.java.simpleName,
            )
        }
    }

    private fun validateTargetUrl(url: HttpUrl, policy: PluginNetworkPolicy): String? {
        val host = url.host
        val effectivePolicy = if (allowLoopbackForTests && isLoopbackHostLiteral(host)) {
            policy.copy(allowPrivateNetwork = true)
        } else {
            policy
        }
        return when (HostAllowlistMatcher.checkHostAccess(host, effectivePolicy)) {
            HostAccessDecision.ALLOWED -> null
            HostAccessDecision.BLOCKED_PRIVATE_NETWORK ->
                "Blocked outbound request to private/local host '$host' (SSRF protection)"
            HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST ->
                "Blocked outbound request to '$host' (not permitted by plugin networkPolicy.allowedHosts)"
            HostAccessDecision.INVALID_HOST ->
                "Blocked outbound request to invalid host '$host'"
        }
    }

    private fun validateResolvedAddresses(
        hostname: String,
        addresses: List<InetAddress>,
        policy: PluginNetworkPolicy,
    ): String? {
        if (policy.allowPrivateNetwork) return null
        for (addr in addresses) {
            if (allowLoopbackForTests && addr.isLoopbackAddress) continue
            if (HostAllowlistMatcher.isBlockedResolvedAddress(hostname, addr)) {
                return "Blocked DNS resolution of '$hostname' to private/reserved address '${addr.hostAddress}' (SSRF protection)"
            }
        }
        return null
    }

    private fun buildRedirectRequest(
        previous: Request,
        nextUrl: HttpUrl,
        statusCode: Int,
        stripSensitiveHeaders: Boolean,
        refreshedCookieHeader: String? = null,
        refreshCookie: Boolean = false,
    ): Request {
        val builder = previous.newBuilder().url(nextUrl)
        if (stripSensitiveHeaders) {
            builder.removeHeader("Authorization")
            builder.removeHeader("Proxy-Authorization")
            builder.removeHeader("Cookie")
        } else if (refreshCookie) {
            if (refreshedCookieHeader.isNullOrBlank()) {
                builder.removeHeader("Cookie")
            } else {
                builder.header("Cookie", refreshedCookieHeader)
            }
        }
        val prevMethod = previous.method
        val shouldSwitchToGet = when (statusCode) {
            303 -> prevMethod != "GET" && prevMethod != "HEAD"
            301, 302 -> prevMethod == "POST"
            else -> false
        }
        if (shouldSwitchToGet) {
            builder.removeHeader("Transfer-Encoding")
            builder.removeHeader("Content-Length")
            builder.removeHeader("Content-Type")
            builder.method("GET", null)
        }
        return builder.build()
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
                val mergedHeader = buildMergedCookieHeader(
                    targetUrl = parsedUrl,
                    cookieJar = cookieJar,
                    explicitOverrides = PluginEncryptedCookieJar.parseCookieHeaderPairs(explicitCookie),
                )
                if (!mergedHeader.isNullOrEmpty()) {
                    builder.header("Cookie", mergedHeader)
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

    private fun buildMergedCookieHeader(
        targetUrl: HttpUrl,
        cookieJar: PluginEncryptedCookieJar,
        explicitOverrides: Map<String, String>,
    ): String? {
        val jarCookies = cookieJar.loadForRequest(targetUrl)
        val merged = LinkedHashMap<String, String>()
        for (c in jarCookies) {
            merged[c.name] = c.value
        }
        for ((k, v) in explicitOverrides) {
            merged[k] = v
        }
        if (merged.isEmpty()) return null
        return merged.entries.joinToString("; ") { (k, v) -> "$k=$v" }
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
        private const val MAX_REDIRECTS: Int = 10
        private const val DEFAULT_USER_AGENT: String =
            "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private val METHODS_REQUIRING_BODY = setOf("POST", "PUT", "PATCH")
        private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)

        private fun isRedirectStatus(code: Int): Boolean = code in REDIRECT_STATUS_CODES

        private fun isLoopbackHostLiteral(host: String): Boolean {
            val norm = HostAllowlistMatcher.normalizeHost(host) ?: return false
            if (norm == "localhost" || norm == "ip6-localhost" || norm == "ip6-loopback" || norm == "::1") {
                return true
            }
            return norm.startsWith("127.") && norm.split('.').size == 4
        }

        private fun isBinaryContentType(rawContentType: String?): Boolean {
            val ct = rawContentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotEmpty() } ?: return false
            if (ct.startsWith("text/")) return false
            if (ct == "application/json" || ct.endsWith("+json")) return false
            if (ct == "application/xml" || ct.endsWith("+xml")) return false
            if (ct == "application/javascript" || ct == "application/x-javascript") return false
            if (ct == "application/x-www-form-urlencoded") return false
            return true
        }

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
