package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.source.HostAccessDecision
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import com.amplayer.navidrome.core.source.PluginDiagnosticRedactor
import com.amplayer.navidrome.core.source.PluginEffectiveNetworkPolicy
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.Request

/**
 * Enforces per-plugin [PluginNetworkPolicy] host allowlists, DNS-resolution SSRF protection against
 * private/loopback/link-local addresses, and cross-origin redirect credential stripping (across
 * host changes, port changes, or HTTPS -> HTTP scheme downgrades).
 */
internal class PluginRedirectAndSsrfGuard(
    private val baseDns: Dns,
    private val allowLoopbackForTests: Boolean,
) {
    private val networkPolicies = ConcurrentHashMap<String, PluginNetworkPolicy>()
    private val effectiveNetworkPolicies = ConcurrentHashMap<String, PluginEffectiveNetworkPolicy>()

    fun updateNetworkPolicy(pluginId: String, policy: PluginNetworkPolicy) {
        val key = pluginId.trim()
        if (key.isEmpty()) return
        networkPolicies[key] = policy.normalized()
    }

    fun removeNetworkPolicy(pluginId: String) {
        val key = pluginId.trim()
        if (key.isNotEmpty()) {
            networkPolicies.remove(key)
            effectiveNetworkPolicies.remove(key)
        }
    }

    fun updateEffectiveNetworkPolicy(pluginId: String, policy: PluginEffectiveNetworkPolicy) {
        val key = pluginId.trim()
        if (key.isEmpty()) return
        effectiveNetworkPolicies[key] = policy
    }

    fun removeEffectiveNetworkPolicy(pluginId: String) {
        val key = pluginId.trim()
        if (key.isNotEmpty()) {
            effectiveNetworkPolicies.remove(key)
        }
    }

    fun networkPolicyFor(pluginId: String): PluginNetworkPolicy {
        val key = pluginId.trim()
        if (key.isEmpty()) return PluginNetworkPolicy.UNRESTRICTED
        return networkPolicies[key] ?: PluginNetworkPolicy.UNRESTRICTED
    }

    fun effectiveNetworkPolicyFor(pluginId: String): PluginEffectiveNetworkPolicy {
        val key = pluginId.trim()
        if (key.isEmpty()) return PluginEffectiveNetworkPolicy.UNRESTRICTED
        return effectiveNetworkPolicies[key]
            ?: networkPolicyFor(key).resolveEffectiveForInstance(emptySet())
    }

    fun createGuardedDns(
        policy: PluginNetworkPolicy,
        isSelectedProxyHost: (String) -> Boolean = { false },
    ): Dns = createGuardedDns(policy.resolveEffectiveForInstance(emptySet()), isSelectedProxyHost)

    fun createGuardedDns(
        policy: PluginEffectiveNetworkPolicy,
        isSelectedProxyHost: (String) -> Boolean = { false },
    ): Dns = Dns { hostname ->
        val addresses = baseDns.lookup(hostname)
        if (isSelectedProxyHost(hostname)) {
            return@Dns addresses
        }
        validateResolvedAddresses(hostname, addresses, policy)?.let { err ->
            throw IOException(err)
        }
        addresses
    }

    fun validateTargetUrl(url: HttpUrl, policy: PluginNetworkPolicy): String? =
        validateTargetUrl(url, policy.resolveEffectiveForInstance(emptySet()))

    fun validateTargetUrl(url: HttpUrl, policy: PluginEffectiveNetworkPolicy): String? {
        val host = url.host
        val effectivePolicy = if (allowLoopbackForTests && isLoopbackHostLiteral(host)) {
            policy.copy(allowPrivateNetworkForStaticHosts = true)
        } else {
            policy
        }
        return when (effectivePolicy.checkHostAccess(host)) {
            HostAccessDecision.ALLOWED -> null
            HostAccessDecision.BLOCKED_PRIVATE_NETWORK ->
                "Blocked outbound request to private/local host '$host' (SSRF protection)"
            HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST ->
                "Blocked outbound request to '$host' (not permitted by plugin networkPolicy.allowedHosts)"
            HostAccessDecision.INVALID_HOST ->
                "Blocked outbound request to invalid host '$host'"
        }
    }

    fun validateResolvedAddresses(
        hostname: String,
        addresses: List<InetAddress>,
        policy: PluginNetworkPolicy,
    ): String? = validateResolvedAddresses(hostname, addresses, policy.resolveEffectiveForInstance(emptySet()))

    fun validateResolvedAddresses(
        hostname: String,
        addresses: List<InetAddress>,
        policy: PluginEffectiveNetworkPolicy,
    ): String? {
        if (policy.isPrivateNetworkAllowedForHost(hostname)) return null
        for (addr in addresses) {
            if (allowLoopbackForTests && addr.isLoopbackAddress) continue
            if (HostAllowlistMatcher.isBlockedResolvedAddress(hostname, addr)) {
                return "Blocked DNS resolution of '$hostname' to private/reserved address '${addr.hostAddress}' (SSRF protection)"
            }
        }
        return null
    }

    fun didHopCrossOrigin(currentUrl: HttpUrl, nextUrl: HttpUrl): Boolean {
        val hopCrossedHost = !currentUrl.host.equals(nextUrl.host, ignoreCase = true)
        val portChanged = currentUrl.port != nextUrl.port
        val schemeDowngraded = currentUrl.isHttps && !nextUrl.isHttps
        return hopCrossedHost || portChanged || schemeDowngraded
    }

    fun isRedirectStatus(code: Int): Boolean = code in REDIRECT_STATUS_CODES

    fun buildRedirectRequest(
        previous: Request,
        nextUrl: HttpUrl,
        statusCode: Int,
        stripSensitiveHeaders: Boolean,
        refreshedCookieHeader: String? = null,
        refreshCookie: Boolean = false,
    ): Request {
        val builder = previous.newBuilder().url(nextUrl)
        if (stripSensitiveHeaders) {
            for (headerName in previous.headers.names()) {
                if (PluginDiagnosticRedactor.isSensitiveHeader(headerName)) {
                    builder.removeHeader(headerName)
                }
            }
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

    companion object {
        const val MAX_REDIRECTS: Int = 10
        private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)

        private fun isLoopbackHostLiteral(host: String): Boolean {
            val norm = HostAllowlistMatcher.normalizeHost(host) ?: return false
            if (norm == "localhost" || norm == "ip6-localhost" || norm == "ip6-loopback" || norm == "::1") {
                return true
            }
            return norm.startsWith("127.") && norm.split('.').size == 4
        }
    }
}
