package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.AppBrand
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier

/**
 * Qualifier for the dedicated plugin media [OkHttpClient] used for plugin audio streaming,
 * plugin offline downloads, and plugin artwork fetches.
 *
 * Strictly isolated from `@SharedOkHttpClient` / `@StreamingOkHttpClient`:
 * - Uses standard system TLS (zero Subsonic TOFU certificate pinning).
 * - Uses its own [ConnectionPool] and [Dispatcher] (bypassing Subsonic's 4-slot request budget).
 * - Preserves plugin-supplied `User-Agent`, `Referer`, `Cookie`, and custom headers verbatim.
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
