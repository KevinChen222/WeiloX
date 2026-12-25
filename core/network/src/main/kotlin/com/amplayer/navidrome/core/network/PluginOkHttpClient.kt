package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.budget.PerSourceTrafficBudget
import com.amplayer.navidrome.core.network.budget.PerSourceTrafficBudgetInterceptor
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.source.HostAccessDecision
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import java.io.IOException
import java.net.ProxySelector
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.net.ssl.X509TrustManager
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient

/**
 * Qualifier for the dedicated plugin media [OkHttpClient] used for plugin audio streaming,
 * plugin offline downloads, and plugin artwork fetches.
 *
 * Strictly isolated from `@SharedOkHttpClient` / `@StreamingOkHttpClient`:
 * - Shares [TofuCertificateRegistry] when wired so self-hosted plugin instances with user-pinned
 *   TLS certificates authenticate media streaming, cover art, and offline downloads seamlessly.
 * - Uses its own [ConnectionPool] and [Dispatcher], coordinating per-source concurrency via
 *   [PerSourceTrafficBudget] when wired.
 * - Enforces per-plugin [PluginOutboundUrlGuard] (`allowedHosts` + SSRF/DNS-rebinding block) across
 *   initial requests, DNS lookups, 30x redirects, and pooled connections while stripping the
 *   internal `X-WeiloX-Internal-Server-Id` header before wire transmission.
 * - Routes host-local loopback requests (`127.0.0.1` / `::1` / `localhost`) with [java.net.Proxy.NO_PROXY]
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
        delegateProxySelectorProvider: () -> ProxySelector? = ProxySelector::getDefault,
        certificateRegistry: TofuCertificateRegistry? = null,
        trafficBudget: PerSourceTrafficBudget? = null,
        systemTrustManager: X509TrustManager? = null,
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
        var tofuSslContext: javax.net.ssl.SSLContext? = null
        val builder = OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .dns(effectiveDns)
            .proxySelector(LoopbackBypassProxySelector(delegateProvider = delegateProxySelectorProvider))
            .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(writeTimeoutSeconds, TimeUnit.SECONDS)
            .addInterceptor(InternalServerIdTagAndGuardInterceptor(outboundUrlGuard))
            .apply {
                if (trafficBudget != null) {
                    addInterceptor(PerSourceTrafficBudgetInterceptor(trafficBudget))
                }
            }
            .addInterceptor(FallbackUserAgentInterceptor(appVersionName))
            .addInterceptor(RedirectOriginTagInterceptor())
            .apply {
                if (certificateRegistry != null) {
                    tofuSslContext = SharedOkHttpClientFactory.applyTofuTls(
                        builder = this,
                        registry = certificateRegistry,
                        systemTrustManager = systemTrustManager ?: certificateRegistry.systemTrustManagerOrDefault(),
                    )
                }
                if (outboundUrlGuard != null) {
                    addNetworkInterceptor(OutboundGuardNetworkInterceptor(outboundUrlGuard))
                }
            }
            .addNetworkInterceptor(CrossHostRedirectHeaderStripInterceptor())

        val client = builder.build()
        if (certificateRegistry != null) {
            SharedOkHttpClientFactory.registerClientEvictor(client, certificateRegistry, tofuSslContext)
        }
        return client
    }

    /**
     * Derives a bounded [OkHttpClient] for DRM provisioning / license calls via
     * [OkHttpClient.newBuilder], preserving all outbound guards, DNS checks, proxy selector,
     * standard system TLS, connection pool, and dispatcher.
     */
    fun createDrmClient(
        baseClient: OkHttpClient,
        connectTimeoutMs: Long,
        readTimeoutMs: Long,
        writeTimeoutMs: Long,
        callTimeoutMs: Long,
        retryOnConnectionFailure: Boolean = true,
        eventListenerFactory: EventListener.Factory? = null,
    ): OkHttpClient {
        require(connectTimeoutMs > 0L) { "connectTimeoutMs must be > 0" }
        require(readTimeoutMs > 0L) { "readTimeoutMs must be > 0" }
        require(writeTimeoutMs > 0L) { "writeTimeoutMs must be > 0" }
        require(callTimeoutMs > 0L) { "callTimeoutMs must be > 0" }
        return baseClient.newBuilder()
            .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(writeTimeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(retryOnConnectionFailure)
            .apply {
                if (eventListenerFactory != null) {
                    eventListenerFactory(eventListenerFactory)
                }
            }
            .build()
    }

    /**
     * Derives a streaming [OkHttpClient] for SABR UMP POST requests via [OkHttpClient.newBuilder],
     * sharing `@PluginOkHttpClient`'s HTTP/2 connection pool, dispatcher, DNS/SSRF/allowlist
     * guards, and loopback proxy selector while letting the SABR session controller manage
     * bounded redirects and domain-scoped header regeneration when [followRedirects] is `false`.
     */
    fun createSabrClient(
        baseClient: OkHttpClient,
        connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_SECONDS * 1_000L,
        readTimeoutMs: Long = DEFAULT_READ_TIMEOUT_SECONDS * 1_000L,
        writeTimeoutMs: Long = DEFAULT_WRITE_TIMEOUT_SECONDS * 1_000L,
        callTimeoutMs: Long = 0L,
        followRedirects: Boolean = false,
        retryOnConnectionFailure: Boolean = false,
    ): OkHttpClient {
        require(connectTimeoutMs > 0L) { "connectTimeoutMs must be > 0" }
        require(readTimeoutMs > 0L) { "readTimeoutMs must be > 0" }
        require(writeTimeoutMs > 0L) { "writeTimeoutMs must be > 0" }
        require(callTimeoutMs >= 0L) { "callTimeoutMs must be >= 0" }
        return baseClient.newBuilder()
            .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(writeTimeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
            .followRedirects(followRedirects)
            .followSslRedirects(followRedirects)
            .retryOnConnectionFailure(retryOnConnectionFailure)
            .build()
    }
}
