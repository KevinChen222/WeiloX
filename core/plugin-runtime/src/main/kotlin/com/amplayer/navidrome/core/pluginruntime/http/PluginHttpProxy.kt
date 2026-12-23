package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedCookieJar
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.RetryAfterResolution
import kotlinx.serialization.Serializable

typealias PluginTrafficPriority = com.amplayer.navidrome.core.source.PluginTrafficPriority

@Serializable
data class PluginHttpRequest(
    val pluginId: String = "",
    val requestId: String = "",
    val evalId: String = "",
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
    val priority: PluginTrafficPriority = PluginTrafficPriority.NORMAL,
    val accountScopeKey: String? = null,
    val endpointTag: String? = null,
    val isAgentRequest: Boolean = false,
    val maxTotalWaitMs: Long? = null,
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
    val errorCode: String? = null,
    val retryAfterMs: Long? = null,
    val unknownRecovery: Boolean = false,
)

/**
 * Host-side HTTP proxy invoked by sandboxed plugin scripts (`axios`, `fetch`, and `lx.request`).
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
    fun updatePluginSessionIdentity(pluginId: String, userAgent: String? = null, acceptLanguage: String? = null) {}
    fun resolveClientUserAgent(pluginId: String): String = OkHttpPluginHttpProxy.DEFAULT_USER_AGENT
    fun resolveClientAcceptLanguage(pluginId: String): String = OkHttpPluginHttpProxy.DEFAULT_ACCEPT_LANGUAGE
    fun getCookiesForUrl(pluginId: String, url: String): Map<String, String> = emptyMap()
    fun recordPluginRateLimited(
        pluginId: String,
        endpointKey: String? = null,
        resolution: RetryAfterResolution = RetryAfterResolution.Unknown,
        reason: String? = null,
    ) {}
    fun cancelRequest(requestId: String)
    fun cancelEval(evalId: String) {}
    fun cancelPlugin(pluginId: String)
    fun cancelAll()
}

internal data class PluginHttpCallTag(
    val pluginId: String,
    val requestId: String,
    val evalId: String = "",
)
