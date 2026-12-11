package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.AppBrand
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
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
 * - Preserves plugin-supplied `User-Agent`, `Referer`, `Cookie`, and custom headers on the initial
 *   origin while stripping `Cookie`, `Authorization`, and `Proxy-Authorization` whenever an HTTP
 *   redirect (`301`/`302`/`303`/`307`/`308`) crosses hosts, ports, or downgrades HTTPS -> HTTP.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class PluginOkHttpClient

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
    ): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = MAX_REQUESTS
            maxRequestsPerHost = MAX_REQUESTS_PER_HOST
        }
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(writeTimeoutSeconds, TimeUnit.SECONDS)
            .addInterceptor(FallbackUserAgentInterceptor(appVersionName))
            .addInterceptor(RedirectOriginTagInterceptor())
            .addNetworkInterceptor(CrossHostRedirectHeaderStripInterceptor())
            .build()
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
