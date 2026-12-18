package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedCookieJar
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticRedactor
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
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

/**
 * Production [PluginHttpProxy] backed by an isolated [OkHttpClient] connection pool, delegating
 * concurrency/pacing/429 backoff to [PluginTrafficController] and SSRF/redirect/origin isolation
 * to [PluginRedirectAndSsrfGuard].
 */
class OkHttpPluginHttpProxy(
    private val cookieJarRegistry: PluginCookieJarRegistry,
    private val baseClient: OkHttpClient = createDefaultPluginOkHttpClient(),
    clockMs: () -> Long = System::currentTimeMillis,
    delayFn: suspend (Long) -> Unit = { delay(it) },
    maxRetryAfterMs: Long = PluginRequestPolicy.DEFAULT_MAX_RETRY_AFTER_MS,
    allowLoopbackForTests: Boolean = false,
    dns: Dns = baseClient.dns,
    private val proxySelectorProvider: () -> ProxySelector? = ProxySelector::getDefault,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
) : PluginHttpProxy {

    private val trafficController = PluginTrafficController(
        clockMs = clockMs,
        delayFn = delayFn,
        maxRetryAfterMs = maxRetryAfterMs,
        diagnosticLogger = diagnosticLogger,
    )
    private val redirectAndSsrfGuard = PluginRedirectAndSsrfGuard(
        baseDns = dns,
        allowLoopbackForTests = allowLoopbackForTests,
    )

    override fun updatePluginPolicy(pluginId: String, policy: PluginRequestPolicy) {
        trafficController.updatePolicy(pluginId, policy)
    }

    override fun removePluginPolicy(pluginId: String) {
        trafficController.removePolicy(pluginId)
        redirectAndSsrfGuard.removeNetworkPolicy(pluginId)
    }

    override fun updatePluginNetworkPolicy(pluginId: String, policy: PluginNetworkPolicy) {
        redirectAndSsrfGuard.updateNetworkPolicy(pluginId, policy)
    }

    override fun removePluginNetworkPolicy(pluginId: String) {
        redirectAndSsrfGuard.removeNetworkPolicy(pluginId)
    }

    override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse = withContext(Dispatchers.IO) {
        val parsedUrl = request.url.trim().toHttpUrlOrNull()
            ?: run {
                diagnosticLogger.log(
                    level = PluginLogLevel.WARN,
                    category = PluginLogCategory.HTTP,
                    pluginId = request.pluginId,
                    event = "http_blocked",
                    message = "Invalid HTTP URL: ${PluginDiagnosticRedactor.redactUrl(request.url)}",
                )
                return@withContext PluginHttpResponse(
                    status = 0,
                    error = "Invalid HTTP URL: ${request.url}",
                )
            }
        if (parsedUrl.scheme != "http" && parsedUrl.scheme != "https") {
            diagnosticLogger.log(
                level = PluginLogLevel.WARN,
                category = PluginLogCategory.HTTP,
                pluginId = request.pluginId,
                event = "http_blocked",
                message = "Blocked non-HTTP(S) scheme '${parsedUrl.scheme}'",
            )
            return@withContext PluginHttpResponse(
                status = 0,
                error = "Blocked non-HTTP(S) scheme: ${parsedUrl.scheme}",
            )
        }

        trafficController.withPermitAndPacing(request.pluginId, request.priority) { gate ->
            executeGuarded(request, parsedUrl, gate)
        }
    }

    private suspend fun executeGuarded(
        request: PluginHttpRequest,
        parsedUrl: HttpUrl,
        gate: PluginTrafficController.PluginTrafficGate,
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

        val effectiveCookieJar: CookieJar = when {
            !effectiveSendCookies && !effectiveSaveResponseCookies -> CookieJar.NO_COOKIES
            !effectiveSendCookies || hasExplicitNonEmptyCookie -> object : CookieJar {
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                    if (effectiveSaveResponseCookies) {
                        cookieJar.saveFromResponse(url, cookies)
                        if (activeExplicitCookies != null) {
                            for (cookie in cookies) {
                                activeExplicitCookies.remove(cookie.name)
                            }
                        }
                    }
                }

                override fun loadForRequest(url: HttpUrl): List<Cookie> = emptyList()
            }
            else -> cookieJar
        }

        val networkPolicy = redirectAndSsrfGuard.networkPolicyFor(request.pluginId)
        val effectiveTimeoutMs = request.timeoutMs.coerceIn(
            PluginHttpRequest.MIN_TIMEOUT_MS,
            PluginHttpRequest.MAX_TIMEOUT_MS,
        )

        val isInitialLoopback = HostAllowlistMatcher.isLoopbackHost(parsedUrl.host)
        val selectedProxyHosts = AtomicReference<Set<String>>(emptySet())
        val initialClient = baseClient.newBuilder()
            .dns(
                redirectAndSsrfGuard.createGuardedDns(networkPolicy) { hostname ->
                    val normalized = HostAllowlistMatcher.normalizeHost(hostname) ?: return@createGuardedDns false
                    normalized in selectedProxyHosts.get()
                },
            )
            .proxySelector(
                createLoopbackBypassProxySelector(
                    delegateProvider = proxySelectorProvider,
                    onProxiesSelected = selectedProxyHosts::set,
                ),
            )
            .retryOnConnectionFailure(!isInitialLoopback)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(effectiveTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(effectiveTimeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(effectiveTimeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(effectiveTimeoutMs + 2_000L, TimeUnit.MILLISECONDS)
            .cookieJar(effectiveCookieJar)
            .build()

        val crossHostClient by lazy(LazyThreadSafetyMode.NONE) {
            if (effectiveCookieJar === CookieJar.NO_COOKIES) {
                initialClient
            } else {
                initialClient.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()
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
        val startNanos = System.nanoTime()

        try {
            var redirectCount = 0
            while (true) {
                redirectAndSsrfGuard.validateTargetUrl(currentUrl, networkPolicy)?.let { blockedError ->
                    diagnosticLogger.log(
                        level = PluginLogLevel.WARN,
                        category = PluginLogCategory.HTTP,
                        pluginId = request.pluginId,
                        event = "http_blocked",
                        message = "$normalizedMethod ${PluginDiagnosticRedactor.redactUrl(currentUrl.toString())} blocked",
                        detail = blockedError,
                    )
                    return PluginHttpResponse(
                        status = 0,
                        url = currentUrl.toString(),
                        error = blockedError,
                    )
                }

                val hopClient = if (crossedOrigin) crossHostClient else initialClient
                val response = hopClient.newCall(currentRequest).awaitResponse()

                if (request.followRedirects && redirectAndSsrfGuard.isRedirectStatus(response.code)) {
                    val location = response.header("Location")?.trim()
                    if (!location.isNullOrEmpty()) {
                        val nextUrl = currentUrl.resolve(location)
                        val redirectCode = response.code
                        response.close()

                        if (nextUrl == null) {
                            diagnosticLogger.log(
                                level = PluginLogLevel.WARN,
                                category = PluginLogCategory.HTTP,
                                pluginId = request.pluginId,
                                event = "http_redirect_blocked",
                                message = "$normalizedMethod ${PluginDiagnosticRedactor.redactUrl(currentUrl.toString())} -> $redirectCode invalid Location",
                            )
                            return PluginHttpResponse(
                                status = 0,
                                url = currentUrl.toString(),
                                error = "Invalid redirect Location: $location",
                            )
                        }
                        if (nextUrl.scheme != "http" && nextUrl.scheme != "https") {
                            diagnosticLogger.log(
                                level = PluginLogLevel.WARN,
                                category = PluginLogCategory.HTTP,
                                pluginId = request.pluginId,
                                event = "http_redirect_blocked",
                                message = "$normalizedMethod redirect blocked: non-HTTP(S) scheme '${nextUrl.scheme}'",
                            )
                            return PluginHttpResponse(
                                status = 0,
                                url = nextUrl.toString(),
                                error = "Blocked redirect to non-HTTP(S) scheme: ${nextUrl.scheme}",
                            )
                        }
                        if (redirectCount >= PluginRedirectAndSsrfGuard.MAX_REDIRECTS) {
                            diagnosticLogger.log(
                                level = PluginLogLevel.WARN,
                                category = PluginLogCategory.HTTP,
                                pluginId = request.pluginId,
                                event = "http_redirect_blocked",
                                message = "$normalizedMethod ${PluginDiagnosticRedactor.redactUrl(nextUrl.toString())} exceeded max redirects (${PluginRedirectAndSsrfGuard.MAX_REDIRECTS})",
                            )
                            return PluginHttpResponse(
                                status = 0,
                                url = nextUrl.toString(),
                                error = "Too many redirects (exceeded ${PluginRedirectAndSsrfGuard.MAX_REDIRECTS} hops)",
                            )
                        }
                        redirectAndSsrfGuard.validateTargetUrl(nextUrl, networkPolicy)?.let { blockedError ->
                            diagnosticLogger.log(
                                level = PluginLogLevel.WARN,
                                category = PluginLogCategory.HTTP,
                                pluginId = request.pluginId,
                                event = "http_redirect_blocked",
                                message = "$normalizedMethod redirect to ${PluginDiagnosticRedactor.redactUrl(nextUrl.toString())} blocked",
                                detail = blockedError,
                            )
                            return PluginHttpResponse(
                                status = 0,
                                url = nextUrl.toString(),
                                error = blockedError,
                            )
                        }

                        if (redirectAndSsrfGuard.didHopCrossOrigin(currentUrl, nextUrl)) {
                            crossedOrigin = true
                        }
                        val shouldRefreshMergedCookie =
                            !crossedOrigin && activeExplicitCookies != null && !replaceCookieHeader
                        val refreshedCookieHeader = if (shouldRefreshMergedCookie) {
                            buildMergedCookieHeader(
                                targetUrl = nextUrl,
                                cookieJar = cookieJar,
                                explicitOverrides = activeExplicitCookies,
                            )
                        } else {
                            null
                        }
                        currentRequest = redirectAndSsrfGuard.buildRedirectRequest(
                            previous = currentRequest,
                            nextUrl = nextUrl,
                            statusCode = redirectCode,
                            stripSensitiveHeaders = crossedOrigin,
                            refreshedCookieHeader = refreshedCookieHeader,
                            refreshCookie = shouldRefreshMergedCookie,
                        )
                        currentUrl = nextUrl
                        redirectCount++
                        continue
                    }
                }

                return response.use { res ->
                    trafficController.recordRetryAfterIfApplicable(
                        pluginId = request.pluginId,
                        gate = gate,
                        statusCode = res.code,
                        retryAfterHeader = res.header("Retry-After"),
                    )

                    val rawBytes = readBoundedResponseBytes(res)
                    val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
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

                    val contentTypeShort = singleMap["content-type"]?.substringBefore(';')?.trim().orEmpty()
                    val finalRedactedUrl = PluginDiagnosticRedactor.redactUrl(res.request.url.toString())
                    diagnosticLogger.log(
                        level = if (res.code >= 400) PluginLogLevel.WARN else PluginLogLevel.INFO,
                        category = PluginLogCategory.HTTP,
                        pluginId = request.pluginId,
                        event = "http_response",
                        message = "$normalizedMethod $finalRedactedUrl -> ${res.code} (${durationMs}ms)",
                        detail = "contentType=${contentTypeShort.ifEmpty { "unknown" }} bytes=${rawBytes.size} redirects=$redirectCount",
                    )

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
            if (t is CancellationException) throw t
            val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
            val isLoopback = HostAllowlistMatcher.isLoopbackHost(currentUrl.host)
            val safeUrl = if (isLoopback) {
                "${currentUrl.scheme}://${currentUrl.host}:${currentUrl.port}"
            } else {
                currentUrl.toString()
            }
            val safeError = if (isLoopback && hasConnectException(t)) {
                PluginLocalHelperUnavailableException.localizedMessage()
            } else if (isLoopback) {
                t::class.java.simpleName
            } else {
                t.message ?: t::class.java.simpleName
            }
            diagnosticLogger.log(
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.HTTP,
                pluginId = request.pluginId,
                event = "http_error",
                message = "$normalizedMethod ${PluginDiagnosticRedactor.redactUrl(safeUrl)} failed (${durationMs}ms): ${t::class.java.simpleName}",
                detail = safeError,
            )
            return PluginHttpResponse(
                status = 0,
                url = safeUrl,
                error = safeError,
            )
        }
    }

    override fun cancelRequest(requestId: String) {
        if (requestId.isBlank()) return
        cancelMatching { tag -> tag.requestId == requestId }
    }

    override fun cancelEval(evalId: String) {
        if (evalId.isBlank()) return
        cancelMatching { tag -> tag.evalId == evalId }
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
            if (tag != null && predicate(tag)) call.cancel()
        }
        for (call in dispatcher.runningCalls()) {
            val tag = call.request().tag(PluginHttpCallTag::class.java)
            if (tag != null && predicate(tag)) call.cancel()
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
            .tag(
                PluginHttpCallTag::class.java,
                PluginHttpCallTag(request.pluginId, request.requestId, request.evalId),
            )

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
                "cookie" -> explicitCookie = value
                "content-length", "host", "accept-encoding", HEADER_REPLACE_COOKIE_LOWER -> Unit
                else -> builder.header(key, value)
            }
        }

        if (!explicitUserAgent) {
            builder.header("User-Agent", DEFAULT_USER_AGENT)
        }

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
            request.bodyBase64 != null ->
                Base64.getDecoder().decode(request.bodyBase64).toRequestBody(mediaType)
            request.bodyText != null ->
                request.bodyText.toRequestBody(mediaType)
            method in METHODS_REQUIRING_BODY ->
                ByteArray(0).toRequestBody(mediaType)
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
                    if (cont.isActive) cont.resume(response) else response.close()
                }
            },
        )
    }

    companion object {
        private const val HEADER_REPLACE_COOKIE: String = "X-WeiloX-Replace-Cookie"
        private const val HEADER_REPLACE_COOKIE_LOWER: String = "x-weilox-replace-cookie"
        private const val MAX_RESPONSE_BYTES: Long = 8L * 1024L * 1024L
        private const val DEFAULT_USER_AGENT: String =
            "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private val METHODS_REQUIRING_BODY = setOf("POST", "PUT", "PATCH")
        private val TEXT_MANIFEST_CONTENT_TYPES = setOf(
            "application/vnd.apple.mpegurl",
            "application/x-mpegurl",
            "audio/mpegurl",
            "audio/x-mpegurl",
            "application/dash+xml",
        )

        internal fun isBinaryContentType(rawContentType: String?): Boolean {
            val ct = rawContentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotEmpty() } ?: return false
            if (ct.startsWith("text/")) return false
            if (ct == "application/json" || ct.endsWith("+json")) return false
            if (ct == "application/xml" || ct.endsWith("+xml")) return false
            if (ct == "application/javascript" || ct == "application/x-javascript") return false
            if (ct == "application/x-www-form-urlencoded") return false
            if (ct in TEXT_MANIFEST_CONTENT_TYPES) return false
            return true
        }

        internal fun parseRetryAfterMs(headerValue: String?, nowMs: Long): Long =
            PluginTrafficController.parseRetryAfterMs(headerValue, nowMs)

        private fun hasConnectException(error: Throwable): Boolean {
            var cur: Throwable? = error
            var depth = 0
            while (cur != null && depth < 12) {
                if (cur is ConnectException) return true
                cur = cur.cause
                depth++
            }
            return false
        }

        internal fun createLoopbackBypassProxySelector(
            delegateProvider: () -> ProxySelector? = ProxySelector::getDefault,
        ): ProxySelector = createLoopbackBypassProxySelector(
            delegateProvider = delegateProvider,
            onProxiesSelected = {},
        )

        internal fun createLoopbackBypassProxySelector(
            delegateProvider: () -> ProxySelector?,
            onProxiesSelected: (Set<String>) -> Unit,
        ): ProxySelector = object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> {
                val host = uri?.host
                if (host != null && HostAllowlistMatcher.isLoopbackHost(host)) {
                    onProxiesSelected(emptySet())
                    return listOf(Proxy.NO_PROXY)
                }
                val selected = runCatching { delegateProvider()?.select(uri) }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?: listOf(Proxy.NO_PROXY)
                var proxyHosts: MutableSet<String>? = null
                for (proxy in selected) {
                    if (proxy.type() == Proxy.Type.DIRECT) continue
                    val addr = proxy.address() as? InetSocketAddress ?: continue
                    val normalized = HostAllowlistMatcher.normalizeHost(addr.hostString) ?: continue
                    if (proxyHosts == null) proxyHosts = HashSet(2)
                    proxyHosts.add(normalized)
                }
                onProxiesSelected(proxyHosts ?: emptySet())
                return selected
            }

            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
                val host = uri?.host
                if (host != null && HostAllowlistMatcher.isLoopbackHost(host)) return
                runCatching { delegateProvider()?.connectFailed(uri, sa, ioe) }
            }
        }

        fun createDefaultPluginOkHttpClient(): OkHttpClient {
            val dispatcher = Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 8
            }
            return OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(ConnectionPool(8, 3, TimeUnit.MINUTES))
                .proxySelector(createLoopbackBypassProxySelector())
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}
