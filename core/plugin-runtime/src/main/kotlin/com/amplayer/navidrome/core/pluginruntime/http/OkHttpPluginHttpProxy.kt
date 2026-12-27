package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.budget.DefaultPerSourceTrafficBudget
import com.amplayer.navidrome.core.network.budget.PerSourceTrafficBudget
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedCookieJar
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticRedactor
import com.amplayer.navidrome.core.source.PluginEffectiveNetworkPolicy
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.RetryAfterResolution
import com.amplayer.navidrome.core.source.pluginTrafficContext
import java.io.IOException
import java.net.ProxySelector
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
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
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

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
    private val defaultUserAgentProvider: () -> String = { DEFAULT_USER_AGENT },
    private val defaultAcceptLanguageProvider: () -> String = { DEFAULT_ACCEPT_LANGUAGE },
    private val rateLimitStateStore: PluginRateLimitStateStore = PluginRateLimitStateStore(clockMs = clockMs),
    private val certificateRegistry: TofuCertificateRegistry? = null,
    private val endpointResolver: ServerEndpointResolver? = null,
    private val perSourceTrafficBudget: PerSourceTrafficBudget = DefaultPerSourceTrafficBudget(),
    private val httpCacheManager: PluginReadOnlyHttpCacheManager? = null,
) : PluginHttpProxy, PluginRateLimitInspector by rateLimitStateStore {

    private data class PluginSessionIdentity(
        val userAgent: String? = null,
        val acceptLanguage: String? = null,
    )

    private val effectiveBaseClient: OkHttpClient = if (certificateRegistry != null) {
        val builder = baseClient.newBuilder()
        val sslContext = SharedOkHttpClientFactory.applyTofuTls(builder, certificateRegistry)
        val tofuClient = builder.build()
        SharedOkHttpClientFactory.registerClientEvictor(tofuClient, certificateRegistry, sslContext)
        tofuClient
    } else {
        baseClient
    }

    private val sessionIdentities = ConcurrentHashMap<String, PluginSessionIdentity>()

    private val trafficController = PluginTrafficController(
        clockMs = clockMs,
        delayFn = delayFn,
        maxRetryAfterMs = maxRetryAfterMs,
        rateLimitStore = rateLimitStateStore,
        diagnosticLogger = diagnosticLogger,
        perSourceTrafficBudget = perSourceTrafficBudget,
    )
    private val redirectAndSsrfGuard = PluginRedirectAndSsrfGuard(
        baseDns = dns,
        allowLoopbackForTests = allowLoopbackForTests,
    )

    override fun recordPluginRateLimited(
        pluginId: String,
        endpointKey: String?,
        resolution: RetryAfterResolution,
        reason: String?,
    ) {
        trafficController.recordPluginRateLimited(pluginId, endpointKey, resolution, reason)
    }

    override fun updatePluginPolicy(pluginId: String, policy: PluginRequestPolicy) {
        trafficController.updatePolicy(pluginId, policy)
    }

    override fun removePluginPolicy(pluginId: String) {
        trafficController.removePolicy(pluginId)
        redirectAndSsrfGuard.removeNetworkPolicy(pluginId)
        val key = pluginId.trim()
        if (key.isNotEmpty()) {
            sessionIdentities.remove(key)
            httpCacheManager?.clearPlugin(key)
        }
    }

    override fun updatePluginNetworkPolicy(pluginId: String, policy: PluginNetworkPolicy) {
        redirectAndSsrfGuard.updateNetworkPolicy(pluginId, policy)
    }

    override fun removePluginNetworkPolicy(pluginId: String) {
        redirectAndSsrfGuard.removeNetworkPolicy(pluginId)
    }

    override fun updatePluginEffectiveNetworkPolicy(pluginId: String, policy: PluginEffectiveNetworkPolicy) {
        redirectAndSsrfGuard.updateEffectiveNetworkPolicy(pluginId, policy)
    }

    override fun removePluginEffectiveNetworkPolicy(pluginId: String) {
        redirectAndSsrfGuard.removeEffectiveNetworkPolicy(pluginId)
    }

    override fun updatePluginSessionIdentity(
        pluginId: String,
        userAgent: String?,
        acceptLanguage: String?,
    ) {
        val key = pluginId.trim()
        if (key.isEmpty()) return
        val cleanUa = sanitizeHeaderValue(userAgent)
        val cleanLang = sanitizeHeaderValue(acceptLanguage)
        if (cleanUa == null && cleanLang == null) {
            sessionIdentities.remove(key)
        } else {
            sessionIdentities[key] = PluginSessionIdentity(
                userAgent = cleanUa,
                acceptLanguage = cleanLang,
            )
        }
    }

    override fun resolveClientUserAgent(pluginId: String): String {
        val sessionUa = pluginId.trim().takeIf { it.isNotEmpty() }
            ?.let { sessionIdentities[it]?.userAgent }
        if (!sessionUa.isNullOrBlank()) return sessionUa
        return sanitizeHeaderValue(defaultUserAgentProvider()) ?: DEFAULT_USER_AGENT
    }

    override fun resolveClientAcceptLanguage(pluginId: String): String {
        val sessionLang = pluginId.trim().takeIf { it.isNotEmpty() }
            ?.let { sessionIdentities[it]?.acceptLanguage }
        if (!sessionLang.isNullOrBlank()) return sessionLang
        return sanitizeHeaderValue(defaultAcceptLanguageProvider()) ?: DEFAULT_ACCEPT_LANGUAGE
    }

    override fun getCookiesForUrl(pluginId: String, url: String): Map<String, String> {
        val cleanPluginId = pluginId.trim()
        val rawUrl = url.trim()
        if (cleanPluginId.isEmpty() || rawUrl.isEmpty()) return emptyMap()
        val candidateUrl = if (rawUrl.startsWith("http://", ignoreCase = true) ||
            rawUrl.startsWith("https://", ignoreCase = true)
        ) {
            rawUrl
        } else {
            val cleanedHost = rawUrl.trimStart('.')
            if (cleanedHost.isEmpty()) return emptyMap()
            "https://$cleanedHost/"
        }
        val parsedUrl = candidateUrl.toHttpUrlOrNull() ?: return emptyMap()
        if (parsedUrl.scheme != "http" && parsedUrl.scheme != "https") return emptyMap()
        val policy = redirectAndSsrfGuard.effectiveNetworkPolicyFor(cleanPluginId)
        if (redirectAndSsrfGuard.validateTargetUrl(parsedUrl, policy) != null) {
            return emptyMap()
        }
        val cookies = cookieJarRegistry.cookieJarFor(cleanPluginId).loadForRequest(parsedUrl)
        if (cookies.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>(cookies.size)
        for (cookie in cookies) {
            out[cookie.name] = cookie.value
        }
        return out
    }

    override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse = withContext(Dispatchers.IO) {
        val parsedUrl = request.url.trim().toHttpUrlOrNull()
            ?: run {
                logHttpWarn(request.pluginId, "http_blocked", "Invalid HTTP URL: ${PluginDiagnosticRedactor.redactUrl(request.url)}")
                return@withContext PluginHttpResponse(status = 0, error = "Invalid HTTP URL: ${request.url}")
            }
        if (parsedUrl.scheme != "http" && parsedUrl.scheme != "https") {
            logHttpWarn(request.pluginId, "http_blocked", "Blocked non-HTTP(S) scheme '${parsedUrl.scheme}'")
            return@withContext PluginHttpResponse(status = 0, error = "Blocked non-HTTP(S) scheme: ${parsedUrl.scheme}")
        }

        trafficController.executeWithTrafficControl(
            request = request,
            parsedUrl = parsedUrl,
            context = coroutineContext.pluginTrafficContext(),
        ) { gate, spec ->
            executeGuarded(request, parsedUrl, gate, spec)
        }
    }

    private suspend fun executeGuarded(
        request: PluginHttpRequest,
        parsedUrl: HttpUrl,
        gate: PluginTrafficController.PluginTrafficGate,
        spec: TrafficExecutionSpec,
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

        val networkPolicy = redirectAndSsrfGuard.effectiveNetworkPolicyFor(request.pluginId)
        val effectiveTimeoutMs = request.timeoutMs.coerceIn(
            PluginHttpRequest.MIN_TIMEOUT_MS,
            PluginHttpRequest.MAX_TIMEOUT_MS,
        )

        val isInitialLoopback = HostAllowlistMatcher.isLoopbackHost(parsedUrl.host)
        val selectedProxyHosts = AtomicReference<Set<String>>(emptySet())
        val initialClient = effectiveBaseClient.newBuilder()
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
        val effectiveCacheScope = httpCacheManager?.resolveEffectiveAccountScope(
            pluginId = request.pluginId,
            explicitScopeKey = spec.accountScopeKey,
            effectiveSendCookies = effectiveSendCookies,
        )
        val cacheLease = if (httpCacheManager != null && !hasExplicitNonEmptyCookie &&
            httpCacheManager.isRequestEligible(normalizedMethod, parsedUrl, request, spec)
        ) {
            httpCacheManager.acquireScopeCache(request.pluginId, effectiveCacheScope)
        } else {
            null
        }
        val cachedInitialClient by lazy(LazyThreadSafetyMode.NONE) {
            initialClient.newBuilder()
                .cache(cacheLease!!.cache)
                .addNetworkInterceptor(PluginReadOnlyHttpCacheManager.responseSafetyInterceptor)
                .build()
        }
        val cachedCrossHostClient by lazy(LazyThreadSafetyMode.NONE) {
            crossHostClient.newBuilder()
                .cache(cacheLease!!.cache)
                .addNetworkInterceptor(PluginReadOnlyHttpCacheManager.responseSafetyInterceptor)
                .build()
        }

        var currentUrl = parsedUrl
        var crossedOrigin = false
        val startNanos = System.nanoTime()

        try {
            var currentRequest = buildOkHttpRequest(
                parsedUrl = parsedUrl,
                method = normalizedMethod,
                request = request,
                cookieJar = cookieJar,
                effectiveSendCookies = effectiveSendCookies,
                replaceCookieHeader = replaceCookieHeader,
            )
            var redirectCount = 0
            while (true) {
                redirectAndSsrfGuard.validateTargetUrl(currentUrl, networkPolicy)?.let { blockedError ->
                    logHttpWarn(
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

                val hopEndpointKey = PluginRateLimitStateStore.buildEndpointKey(
                    spec.accountScopeKey, currentUrl.host, currentUrl.encodedPath, request.endpointTag,
                )
                trafficController.assertNotCoolingDownBeforeSend(request.pluginId, hopEndpointKey, gate, spec)
                trafficController.consumeBudgetBeforeSend(spec)
                val hopUseCache = cacheLease != null && httpCacheManager!!.isHopEligible(currentRequest, currentUrl, request, spec)
                val hopClient = when {
                    crossedOrigin && hopUseCache -> cachedCrossHostClient
                    crossedOrigin -> crossHostClient
                    hopUseCache -> cachedInitialClient
                    else -> initialClient
                }
                val response = hopClient.newCall(currentRequest).awaitResponse()
                if (!crossedOrigin && effectiveSaveResponseCookies) {
                    val setCookies = response.headers("Set-Cookie")
                    if (setCookies.isNotEmpty()) {
                        cookieJar.recordSameSiteAttributes(response.request.url, setCookies)
                    }
                }

                if (request.followRedirects && redirectAndSsrfGuard.isRedirectStatus(response.code)) {
                    val location = response.header("Location")?.trim()
                    if (!location.isNullOrEmpty()) {
                        val nextUrl = currentUrl.resolve(location)
                        val redirectCode = response.code
                        response.close()

                        if (nextUrl == null) {
                            logHttpWarn(
                                request.pluginId, "http_redirect_blocked",
                                "$normalizedMethod ${PluginDiagnosticRedactor.redactUrl(currentUrl.toString())} -> $redirectCode invalid Location",
                            )
                            return PluginHttpResponse(status = 0, url = currentUrl.toString(), error = "Invalid redirect Location: $location")
                        }
                        if (nextUrl.scheme != "http" && nextUrl.scheme != "https") {
                            logHttpWarn(
                                request.pluginId, "http_redirect_blocked",
                                "$normalizedMethod redirect blocked: non-HTTP(S) scheme '${nextUrl.scheme}'",
                            )
                            return PluginHttpResponse(status = 0, url = nextUrl.toString(), error = "Blocked redirect to non-HTTP(S) scheme: ${nextUrl.scheme}")
                        }
                        if (redirectCount >= PluginRedirectAndSsrfGuard.MAX_REDIRECTS) {
                            logHttpWarn(
                                request.pluginId, "http_redirect_blocked",
                                "$normalizedMethod ${PluginDiagnosticRedactor.redactUrl(nextUrl.toString())} exceeded max redirects (${PluginRedirectAndSsrfGuard.MAX_REDIRECTS})",
                            )
                            return PluginHttpResponse(
                                status = 0, url = nextUrl.toString(),
                                error = "Too many redirects (exceeded ${PluginRedirectAndSsrfGuard.MAX_REDIRECTS} hops)",
                            )
                        }
                        redirectAndSsrfGuard.validateTargetUrl(nextUrl, networkPolicy)?.let { blockedError ->
                            logHttpWarn(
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
                            PluginHttpProxySupport.buildMergedCookieHeader(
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
                    val responseEndpointKey = PluginRateLimitStateStore.buildEndpointKey(
                        spec.accountScopeKey, res.request.url.host, res.request.url.encodedPath, request.endpointTag,
                    )
                    trafficController.recordRetryAfterIfApplicable(
                        pluginId = request.pluginId,
                        endpointKey = responseEndpointKey,
                        gate = gate,
                        statusCode = res.code,
                        retryAfterHeader = res.header("Retry-After"),
                        isAgentRequest = spec.isAgentRequest,
                    )

                    val rawBytes = PluginHttpProxySupport.readBoundedResponseBytes(res)
                    val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
                    val (singleMap, multiMap) = PluginHttpProxySupport.buildResponseHeaders(res)

                    val contentTypeShort = singleMap["content-type"]?.substringBefore(';')?.trim().orEmpty()
                    val finalRedactedUrl = PluginDiagnosticRedactor.redactUrl(res.request.url.toString())
                    val cacheOutcome = when {
                        res.cacheResponse != null && res.networkResponse == null -> PluginHttpCacheOutcome.HIT
                        res.cacheResponse != null && res.networkResponse?.code == 304 -> PluginHttpCacheOutcome.REVALIDATED
                        hopUseCache -> PluginHttpCacheOutcome.MISS
                        else -> PluginHttpCacheOutcome.BYPASS
                    }
                    httpCacheManager?.recordOutcome(request.pluginId, effectiveCacheScope, cacheOutcome)
                    diagnosticLogger.log(
                        level = if (res.code >= 400) PluginLogLevel.WARN else PluginLogLevel.INFO,
                        category = PluginLogCategory.HTTP,
                        pluginId = request.pluginId,
                        event = "http_response",
                        message = "$normalizedMethod $finalRedactedUrl -> ${res.code} (${durationMs}ms)",
                        detail = "contentType=${contentTypeShort.ifEmpty { "unknown" }} bytes=${rawBytes.size} redirects=$redirectCount cache=${cacheOutcome.wireName}",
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: PluginSourceException) {
            throw e
        } catch (t: Exception) {
            val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
            PluginHttpProxySupport.resolveTofuFailureResponse(
                pluginId = request.pluginId,
                targetUrl = currentUrl,
                throwable = t,
                endpointResolver = endpointResolver,
            )?.let { tofuResponse ->
                logHttpWarn(
                    request.pluginId, "http_cert_untrusted",
                    "$normalizedMethod ${PluginDiagnosticRedactor.redactUrl(currentUrl.toString())} untrusted certificate (${durationMs}ms)",
                    tofuResponse.certFingerprint,
                )
                return tofuResponse
            }
            val isLoopback = HostAllowlistMatcher.isLoopbackHost(currentUrl.host)
            val safeUrl = if (isLoopback) "${currentUrl.scheme}://${currentUrl.host}:${currentUrl.port}" else currentUrl.toString()
            val safeError = if (isLoopback && PluginHttpProxySupport.hasConnectException(t)) {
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
            return PluginHttpResponse(status = 0, url = safeUrl, error = safeError)
        } finally {
            cacheLease?.close()
        }
    }

    private fun logHttpWarn(pluginId: String, event: String, message: String, detail: String? = null) {
        diagnosticLogger.log(PluginLogLevel.WARN, PluginLogCategory.HTTP, pluginId, event, message, detail)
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
        effectiveBaseClient.dispatcher.cancelAll()
    }

    private fun cancelMatching(predicate: (PluginHttpCallTag) -> Boolean) {
        val dispatcher = effectiveBaseClient.dispatcher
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
        var explicitAcceptLanguage = false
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
                "accept-language" -> {
                    explicitAcceptLanguage = true
                    builder.header(key, value)
                }
                "accept-encoding" -> {
                    if (value.trim().equals("identity", ignoreCase = true)) {
                        builder.header(key, "identity")
                    }
                }
                "cookie" -> explicitCookie = value
                "content-length", "host", HEADER_REPLACE_COOKIE_LOWER -> Unit
                else -> if (!PluginReadOnlyHttpCacheManager.isInternalCacheDirectiveHeader(key.lowercase(Locale.ROOT))) {
                    builder.header(key, value)
                }
            }
        }

        if (!explicitUserAgent) {
            builder.header("User-Agent", resolveClientUserAgent(request.pluginId))
        }
        if (!explicitAcceptLanguage) {
            val defaultLang = resolveClientAcceptLanguage(request.pluginId)
            if (defaultLang.isNotBlank()) {
                builder.header("Accept-Language", defaultLang)
            }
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
                val mergedHeader = PluginHttpProxySupport.buildMergedCookieHeader(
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
                PluginHttpProxySupport.decodeBase64Flexible(request.bodyBase64).toRequestBody(mediaType)
            request.bodyText != null ->
                request.bodyText.toRequestBody(mediaType)
            method in METHODS_REQUIRING_BODY ->
                ByteArray(0).toRequestBody(mediaType)
            else -> null
        }

        builder.method(method, requestBody)
        return builder.build()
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
        internal const val DEFAULT_USER_AGENT: String =
            "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36"
        internal const val DEFAULT_ACCEPT_LANGUAGE: String = "en-US,en;q=0.9"
        private val METHODS_REQUIRING_BODY = setOf("POST", "PUT", "PATCH")

        internal fun sanitizeHeaderValue(raw: String?): String? =
            PluginHttpProxySupport.sanitizeHeaderValue(raw)

        internal fun formatAcceptLanguageHeader(languageTag: String): String =
            PluginHttpProxySupport.formatAcceptLanguageHeader(languageTag, DEFAULT_ACCEPT_LANGUAGE)

        internal fun stripWebViewMarkerFromUserAgent(rawUa: String): String =
            PluginHttpProxySupport.stripWebViewMarkerFromUserAgent(rawUa)

        internal fun isBinaryContentType(rawContentType: String?): Boolean =
            PluginHttpProxySupport.isBinaryContentType(rawContentType)

        internal fun parseRetryAfter(headerValue: String?, nowMs: Long): RetryAfterResolution =
            PluginTrafficController.parseRetryAfter(headerValue, nowMs)

        internal fun createLoopbackBypassProxySelector(
            delegateProvider: () -> ProxySelector? = ProxySelector::getDefault,
        ): ProxySelector = createLoopbackBypassProxySelector(
            delegateProvider = delegateProvider,
            onProxiesSelected = {},
        )

        internal fun createLoopbackBypassProxySelector(
            delegateProvider: () -> ProxySelector?,
            onProxiesSelected: (Set<String>) -> Unit,
        ): ProxySelector = PluginHttpProxySupport.createLoopbackBypassProxySelector(
            delegateProvider = delegateProvider,
            onProxiesSelected = onProxiesSelected,
        )

        fun createDefaultPluginOkHttpClient(): OkHttpClient =
            PluginHttpProxySupport.createDefaultPluginOkHttpClient()
    }
}
