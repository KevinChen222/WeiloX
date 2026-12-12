package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.AppBrand
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.HostAccessDecision
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import com.amplayer.navidrome.core.source.INTERNAL_PLUGIN_SERVER_ID_HEADER
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * Qualifier for the dedicated plugin media [OkHttpClient] used for plugin audio streaming,
 * plugin offline downloads, and plugin artwork fetches.
 *
 * Strictly isolated from `@SharedOkHttpClient` / `@StreamingOkHttpClient`:
 * - Uses standard system TLS (zero Subsonic TOFU certificate pinning).
 * - Uses its own [ConnectionPool] and [Dispatcher] (bypassing Subsonic's 4-slot request budget).
 * - Enforces per-plugin [PluginOutboundUrlGuard] (`allowedHosts` + SSRF/DNS-rebinding block) across
 *   initial requests, DNS lookups, 30x redirects, and pooled connections while stripping the
 *   internal `X-WeiloX-Internal-Server-Id` header before wire transmission.
 * - Routes host-local loopback requests (`127.0.0.1` / `::1` / `localhost`) with [Proxy.NO_PROXY]
 *   so external HTTP proxies never intercept local helper tickets.
 * - Preserves plugin-supplied `User-Agent`, `Referer`, `Cookie`, and custom headers on the initial
 *   origin while stripping `Cookie`, `Authorization`, and `Proxy-Authorization` whenever an HTTP
 *   redirect (`301`/`302`/`303`/`307`/`308`) crosses hosts, ports, or downgrades HTTPS -> HTTP.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class PluginOkHttpClient

/**
 * Thrown when `@PluginOkHttpClient` blocks an outbound plugin media/artwork request due to host
 * allowlist violation, private/loopback/link-local SSRF rules, or DNS rebinding.
 */
class PluginOutboundBlockedException(
    val serverId: ServerId?,
    val decision: HostAccessDecision,
    message: String,
) : IOException(message)

/**
 * [ProxySelector] that forces [Proxy.NO_PROXY] for loopback addresses (`127.0.0.1`, `::1`,
 * `localhost`) while preserving system proxy selection for public internet hosts.
 */
internal class LoopbackBypassProxySelector(
    private val delegateProvider: () -> ProxySelector? = ProxySelector::getDefault,
) : ProxySelector() {
    override fun select(uri: URI?): List<Proxy> {
        val host = uri?.host
        if (host != null && HostAllowlistMatcher.isLoopbackHost(host)) {
            return listOf(Proxy.NO_PROXY)
        }
        return runCatching { delegateProvider()?.select(uri) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(Proxy.NO_PROXY)
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
        val host = uri?.host
        if (host != null && HostAllowlistMatcher.isLoopbackHost(host)) return
        runCatching { delegateProvider()?.connectFailed(uri, sa, ioe) }
    }
}

/**
 * Factory creating dedicated [OkHttpClient] instances for plugin artwork & media streaming.
 */
object PluginOkHttpClientFactory {
    const val DEFAULT_CONNECT_TIMEOUT_SECONDS: Long = 15L
    const val DEFAULT_READ_TIMEOUT_SECONDS: Long = 25L
    const val DEFAULT_WRITE_TIMEOUT_SECONDS: Long = 30L
    const val MAX_REQUESTS: Int = 32
    const val MAX_REQUESTS_PER_HOST: Int = 8

    fun create(
        appVersionName: String,
        connectTimeoutSeconds: Long = DEFAULT_CONNECT_TIMEOUT_SECONDS,
        readTimeoutSeconds: Long = DEFAULT_READ_TIMEOUT_SECONDS,
        writeTimeoutSeconds: Long = DEFAULT_WRITE_TIMEOUT_SECONDS,
        outboundUrlGuard: PluginOutboundUrlGuard? = null,
        dns: Dns = Dns.SYSTEM,
    ): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = MAX_REQUESTS
            maxRequestsPerHost = MAX_REQUESTS_PER_HOST
        }
        val effectiveDns = if (outboundUrlGuard != null) {
            GuardedPluginDns(delegate = dns, guard = outboundUrlGuard)
        } else {
            dns
        }
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .dns(effectiveDns)
            .proxySelector(LoopbackBypassProxySelector())
            .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(writeTimeoutSeconds, TimeUnit.SECONDS)
            .addInterceptor(InternalServerIdTagAndGuardInterceptor(outboundUrlGuard))
            .addInterceptor(FallbackUserAgentInterceptor(appVersionName))
            .addInterceptor(RedirectOriginTagInterceptor())
            .apply {
                if (outboundUrlGuard != null) {
                    addNetworkInterceptor(OutboundGuardNetworkInterceptor(outboundUrlGuard))
                }
            }
            .addNetworkInterceptor(CrossHostRedirectHeaderStripInterceptor())
            .build()
    }
}

/**
 * Thread-local call scope stack allowing [GuardedPluginDns] to associate every synchronous
 * `Dns.lookup(hostname)` inside `ConnectInterceptor` (initial + redirect hops) with the current
 * call's originating plugin [ServerId].
 */
private object ActivePluginCallScope {
    private val stackThreadLocal = ThreadLocal<ArrayDeque<OptionalServerId>>()

    data class OptionalServerId(val serverId: ServerId?)

    inline fun <T> withServerId(serverId: ServerId?, block: () -> T): T {
        val stack = stackThreadLocal.get() ?: ArrayDeque<OptionalServerId>().also(stackThreadLocal::set)
        stack.push(OptionalServerId(serverId))
        return try {
            block()
        } finally {
            stack.pollFirst()
            if (stack.isEmpty()) {
                stackThreadLocal.remove()
            }
        }
    }

    fun currentServerId(): ServerId? = stackThreadLocal.get()?.peekFirst()?.serverId
}

/**
 * Outermost application interceptor on `@PluginOkHttpClient`:
 * 1. Extracts [INTERNAL_PLUGIN_SERVER_ID_HEADER] into a [ServerId] request tag.
 * 2. Unconditionally strips [INTERNAL_PLUGIN_SERVER_ID_HEADER] before any further processing.
 * 3. Validates the initial URL against [guard] and binds [ActivePluginCallScope] for DNS checks.
 * 4. Maps loopback `ConnectException` (`ECONNREFUSED`) into [PluginLocalHelperUnavailableException]
 *    without leaking ticket paths or headers.
 */
private class InternalServerIdTagAndGuardInterceptor(
    private val guard: PluginOutboundUrlGuard?,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val headerValues = original.headers(INTERNAL_PLUGIN_SERVER_ID_HEADER)
        val parsedFromHeader = headerValues
            .lastOrNull { it.isNotBlank() }
            ?.trim()
            ?.let { raw -> runCatching { ServerId(raw) }.getOrNull() }
        val serverId = parsedFromHeader ?: original.tag(ServerId::class.java)

        val sanitizedRequest = if (headerValues.isNotEmpty() || serverId != null) {
            original.newBuilder()
                .removeHeader(INTERNAL_PLUGIN_SERVER_ID_HEADER)
                .apply {
                    if (serverId != null) {
                        tag(ServerId::class.java, serverId)
                    }
                }
                .build()
        } else {
            original
        }

        if (guard != null) {
            enforceUrlAccess(guard, serverId, sanitizedRequest.url)
        }

        return ActivePluginCallScope.withServerId(serverId) {
            try {
                chain.proceed(sanitizedRequest)
            } catch (e: IOException) {
                val targetUrl = sanitizedRequest.url
                if (HostAllowlistMatcher.isLoopbackHost(targetUrl.host) && hasConnectExceptionCause(e)) {
                    throw PluginLocalHelperUnavailableException(
                        host = targetUrl.host,
                        port = targetUrl.port,
                        cause = e,
                    )
                }
                throw e
            }
        }
    }

    private fun hasConnectExceptionCause(error: Throwable): Boolean {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur is ConnectException) return true
            cur = cur.cause
            depth++
        }
        return false
    }
}

/**
 * Guarded [Dns] enforcing host allowlists and SSRF/DNS-rebinding checks on the exact
 * [InetAddress] list returned to OkHttp's `ConnectInterceptor` before any TCP socket connects.
 */
private class GuardedPluginDns(
    private val delegate: Dns,
    private val guard: PluginOutboundUrlGuard,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val serverId = ActivePluginCallScope.currentServerId()
        val preLookupDecision = guard.checkUrlAccess(
            serverId = serverId,
            scheme = "https",
            host = hostname,
            port = 443,
        )
        if (preLookupDecision != HostAccessDecision.ALLOWED) {
            throw UnknownHostException(
                "Blocked outbound plugin host '$hostname' for ${serverId?.value ?: "unknown"} ($preLookupDecision)",
            ).apply {
                initCause(
                    PluginOutboundBlockedException(
                        serverId = serverId,
                        decision = preLookupDecision,
                        message = "Outbound host '$hostname' blocked ($preLookupDecision)",
                    ),
                )
            }
        }

        val resolved = delegate.lookup(hostname)
        val dnsDecision = guard.checkResolvedAddresses(
            serverId = serverId,
            host = hostname,
            addresses = resolved,
        )
        if (dnsDecision != HostAccessDecision.ALLOWED) {
            throw UnknownHostException(
                "Blocked resolved address for plugin host '$hostname' (${serverId?.value ?: "unknown"}: $dnsDecision)",
            ).apply {
                initCause(
                    PluginOutboundBlockedException(
                        serverId = serverId,
                        decision = dnsDecision,
                        message = "Outbound DNS resolution for '$hostname' blocked ($dnsDecision)",
                    ),
                )
            }
        }
        return resolved
    }
}

/**
 * Network-layer guard executed on every wire hop (initial + 30x redirects, including pooled
 * keep-alive sockets that skipped fresh DNS lookup) before any HTTP request bytes are written.
 */
private class OutboundGuardNetworkInterceptor(
    private val guard: PluginOutboundUrlGuard,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val serverId = request.tag(ServerId::class.java) ?: ActivePluginCallScope.currentServerId()
        enforceUrlAccess(guard, serverId, request.url)

        val peerAddress = chain.connection()?.route()?.socketAddress?.address
            ?: chain.connection()?.socket()?.inetAddress
        if (peerAddress != null) {
            val peerDecision = guard.checkResolvedAddresses(
                serverId = serverId,
                host = request.url.host,
                addresses = listOf(peerAddress),
            )
            if (peerDecision != HostAccessDecision.ALLOWED) {
                throw PluginOutboundBlockedException(
                    serverId = serverId,
                    decision = peerDecision,
                    message = "Outbound peer address blocked for '${request.url.host}' ($peerDecision)",
                )
            }
        }

        val cleanedRequest = if (request.headers(INTERNAL_PLUGIN_SERVER_ID_HEADER).isNotEmpty()) {
            request.newBuilder().removeHeader(INTERNAL_PLUGIN_SERVER_ID_HEADER).build()
        } else {
            request
        }
        return chain.proceed(cleanedRequest)
    }
}

private fun enforceUrlAccess(
    guard: PluginOutboundUrlGuard,
    serverId: ServerId?,
    url: HttpUrl,
) {
    val decision = guard.checkUrlAccess(
        serverId = serverId,
        scheme = url.scheme,
        host = url.host,
        port = url.port,
    )
    if (decision != HostAccessDecision.ALLOWED) {
        throw PluginOutboundBlockedException(
            serverId = serverId,
            decision = decision,
            message = "Outbound URL '${url.scheme}://${url.host}:${url.port}' blocked ($decision)",
        )
    }
}

private class FallbackUserAgentInterceptor(appVersionName: String) : Interceptor {
    private val defaultUserAgent = "${AppBrand.NAME}/${appVersionName.ifBlank { "1.0" }} (Android)"

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.header("User-Agent") != null) {
            return chain.proceed(request)
        }
        return chain.proceed(
            request.newBuilder()
                .header("User-Agent", defaultUserAgent)
                .build(),
        )
    }
}

/**
 * Records the initial request origin per call so [CrossHostRedirectHeaderStripInterceptor] can
 * detect any cross-host / cross-port / HTTPS-downgrade redirect hop (including bounce redirects).
 */
private class RedirectOrigin(
    val host: String,
    val scheme: String,
    val port: Int,
) {
    @Volatile
    var crossedBoundary: Boolean = false

    fun isSameCredentialBoundary(target: HttpUrl): Boolean {
        if (crossedBoundary) return false
        val targetHost = target.host.lowercase(Locale.ROOT)
        if (targetHost != host) return false
        val targetScheme = target.scheme.lowercase(Locale.ROOT)
        if (scheme == "https" && targetScheme != "https") return false
        // Allow standard HTTP:80 -> HTTPS:443 upgrade on the exact same host.
        if (scheme == "http" && targetScheme == "https" && port == 80 && target.port == 443) {
            return true
        }
        return targetScheme == scheme && target.port == port
    }
}

private class RedirectOriginTagInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        val origin = RedirectOrigin(
            host = url.host.lowercase(Locale.ROOT),
            scheme = url.scheme.lowercase(Locale.ROOT),
            port = url.port,
        )
        return chain.proceed(
            request.newBuilder()
                .tag(RedirectOrigin::class.java, origin)
                .build(),
        )
    }
}

/**
 * Network-layer guard executed on every wire hop (including `301/302/303/307/308` follow-ups)
 * ensuring `Cookie`, `Authorization`, and `Proxy-Authorization` are never forwarded to another
 * host, another port, or across an HTTPS -> HTTP downgrade.
 */
private class CrossHostRedirectHeaderStripInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val origin = request.tag(RedirectOrigin::class.java)
            ?: return chain.proceed(request)
        if (origin.isSameCredentialBoundary(request.url)) {
            return chain.proceed(request)
        }
        origin.crossedBoundary = true
        val builder = request.newBuilder()
        var stripped = false
        for (headerName in SENSITIVE_REDIRECT_HEADERS) {
            if (request.headers(headerName).isNotEmpty()) {
                builder.removeHeader(headerName)
                stripped = true
            }
        }
        return chain.proceed(if (stripped) builder.build() else request)
    }

    private companion object {
        val SENSITIVE_REDIRECT_HEADERS = listOf(
            "Cookie",
            "Authorization",
            "Proxy-Authorization",
        )
    }
}
