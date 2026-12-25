package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.ServerId
import java.io.IOException
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Thrown when a loopback (`127.0.0.1` / `localhost` / `::1`) connection to a user's local playback
 * helper is actively refused (`ECONNREFUSED`). Must never be retried in a loop, silently downgraded
 * to preview, or misreported as subscription/auth expiration.
 */
class PluginLocalHelperUnavailableException(
    val host: String,
    val port: Int? = null,
    message: String = localizedMessage(Locale.getDefault().language),
    cause: Throwable? = null,
) : IOException(message, cause) {
    companion object {
        const val MESSAGE_ZH: String = "连接不到本机播放助手，请打开助手或检查配对码"
        const val MESSAGE_EN: String =
            "Cannot connect to the local playback helper. Open the helper app or check the pairing code."

        fun localizedMessage(languageTag: String? = Locale.getDefault().language): String =
            if (languageTag?.startsWith("zh", ignoreCase = true) == true) MESSAGE_ZH else MESSAGE_EN
    }
}

/**
 * Host-internal HTTP request header used to propagate the originating plugin [ServerId] across
 * artwork, streaming, and offline-download call sites into `@PluginOkHttpClient`.
 *
 * `@PluginOkHttpClient`'s outermost application interceptor extracts this header into a request
 * tag and immediately removes it so it is never transmitted over the network.
 */
const val INTERNAL_PLUGIN_SERVER_ID_HEADER: String = "X-WeiloX-Internal-Server-Id"

/**
 * Pure-JVM outbound URL and DNS-resolution guard enforced by `@PluginOkHttpClient` across plugin
 * cover art fetches, audio streaming, and offline downloads.
 */
interface PluginOutboundUrlGuard {

    /**
     * Resolves the active [PluginNetworkPolicy] for [serverId], falling back to
     * [PluginNetworkPolicy.UNRESTRICTED] (public hosts allowed, private/loopback/link-local
     * networks blocked) when [serverId] is null or unregistered.
     */
    fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy = PluginNetworkPolicy.UNRESTRICTED

    /**
     * Resolves the per-instance [PluginEffectiveNetworkPolicy] for [serverId], including any
     * host-derived `ENDPOINT_LIST` hosts registered for the plugin scope key.
     */
    fun effectiveNetworkPolicyFor(serverId: ServerId?): PluginEffectiveNetworkPolicy =
        networkPolicyFor(serverId).resolveEffectiveForInstance(emptySet())

    /** Registers or updates the resolved [PluginEffectiveNetworkPolicy] for plugin [pluginId] (scope key). */
    fun updatePluginEffectiveNetworkPolicy(
        pluginId: String,
        policy: PluginEffectiveNetworkPolicy,
    ) {}

    /** Removes any registered [PluginEffectiveNetworkPolicy] override for plugin [pluginId] (scope key). */
    fun removePluginEffectiveNetworkPolicy(pluginId: String) {}

    /**
     * Validates an outbound HTTP(S) target `(scheme, host, port)` against an explicit
     * [PluginEffectiveNetworkPolicy].
     */
    fun checkUrlAccess(
        policy: PluginEffectiveNetworkPolicy,
        scheme: String,
        host: String,
        port: Int,
    ): HostAccessDecision {
        val normalizedScheme = scheme.trim().lowercase(Locale.ROOT)
        if (normalizedScheme != "http" && normalizedScheme != "https") {
            return HostAccessDecision.INVALID_HOST
        }
        if (port !in 1..65_535) {
            return HostAccessDecision.INVALID_HOST
        }
        return policy.checkHostAccess(host = host)
    }

    /**
     * Validates an outbound HTTP(S) target `(scheme, host, port)` before opening a connection or
     * following a redirect hop.
     */
    fun checkUrlAccess(
        serverId: ServerId?,
        scheme: String,
        host: String,
        port: Int,
    ): HostAccessDecision = checkUrlAccess(
        policy = effectiveNetworkPolicyFor(serverId),
        scheme = scheme,
        host = host,
        port = port,
    )

    /**
     * Validates DNS-resolved [addresses] for [host] against an explicit
     * [PluginEffectiveNetworkPolicy].
     */
    fun checkResolvedAddresses(
        policy: PluginEffectiveNetworkPolicy,
        host: String,
        addresses: Collection<InetAddress>,
    ): HostAccessDecision {
        if (addresses.isEmpty()) {
            return HostAccessDecision.INVALID_HOST
        }
        return policy.checkHostAccess(
            host = host,
            resolvedAddresses = addresses,
        )
    }

    /**
     * Validates DNS-resolved [addresses] for [host] against [serverId]'s effective policy,
     * blocking private/loopback/link-local/CGNAT DNS-rebinding answers unless allowed for [host]
     * (while preserving RFC 2544 TUN Fake-IP compatibility for public domain names).
     */
    fun checkResolvedAddresses(
        serverId: ServerId?,
        host: String,
        addresses: Collection<InetAddress>,
    ): HostAccessDecision = checkResolvedAddresses(
        policy = effectiveNetworkPolicyFor(serverId),
        host = host,
        addresses = addresses,
    )

    /**
     * Resolves host-allowed declarative `requestHeaders` (`kinds` containing [kind]) for
     * [targetUrl] under [serverId]. Used by adaptive/SABR playback to regenerate domain-scoped
     * headers after a redirect without forwarding credentials from the previous origin.
     */
    fun resolveDeclarativeHeaders(
        serverId: ServerId?,
        targetUrl: String,
        kind: PluginRequestHeaderKind = PluginRequestHeaderKind.AUDIO,
    ): Map<String, String> = emptyMap()

    companion object {
        /** Default SSRF-enforcing guard with [PluginNetworkPolicy.UNRESTRICTED] for all requests. */
        val DEFAULT: PluginOutboundUrlGuard = object : PluginOutboundUrlGuard {}

        /**
         * Returns a copy of [headers] with any untrusted case-insensitive
         * [INTERNAL_PLUGIN_SERVER_ID_HEADER] entries removed and replaced by the authoritative
         * host [serverId] value when [serverId] represents a plugin source.
         */
        fun attachInternalServerIdHeader(
            headers: Map<String, String>,
            serverId: ServerId,
        ): Map<String, String> {
            if (!serverId.isPluginId) return headers
            val sanitized = LinkedHashMap<String, String>(headers.size + 1)
            for ((name, value) in headers) {
                if (!name.equals(INTERNAL_PLUGIN_SERVER_ID_HEADER, ignoreCase = true)) {
                    sanitized[name] = value
                }
            }
            sanitized[INTERNAL_PLUGIN_SERVER_ID_HEADER] = serverId.value
            return sanitized
        }
    }
}

/**
 * Thread-safe per-scopeKey registry storing host-derived [PluginEffectiveNetworkPolicy] overrides
 * so `@PluginOkHttpClient` enforces per-instance endpoint allowlists lock-free.
 */
class PluginEffectiveNetworkPolicyRegistry {
    private val effectivePolicies = ConcurrentHashMap<String, PluginEffectiveNetworkPolicy>()

    fun update(scopeKey: String, policy: PluginEffectiveNetworkPolicy) {
        val key = scopeKey.trim()
        if (key.isNotEmpty()) {
            effectivePolicies[key] = policy
        }
    }

    fun remove(scopeKey: String) {
        val key = scopeKey.trim()
        if (key.isNotEmpty()) {
            effectivePolicies.remove(key)
        }
    }

    fun get(scopeKey: String): PluginEffectiveNetworkPolicy? {
        val key = scopeKey.trim()
        if (key.isEmpty()) return null
        return effectivePolicies[key]
    }

    fun wrap(delegate: PluginOutboundUrlGuard): PluginOutboundUrlGuard = object : PluginOutboundUrlGuard {
        override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
            delegate.networkPolicyFor(serverId)

        override fun effectiveNetworkPolicyFor(serverId: ServerId?): PluginEffectiveNetworkPolicy {
            val scopeKey = serverId?.pluginIdOrNull
            if (scopeKey != null) {
                effectivePolicies[scopeKey]?.let { return it }
            }
            return delegate.effectiveNetworkPolicyFor(serverId)
        }

        override fun updatePluginEffectiveNetworkPolicy(
            pluginId: String,
            policy: PluginEffectiveNetworkPolicy,
        ) {
            update(pluginId, policy)
            delegate.updatePluginEffectiveNetworkPolicy(pluginId, policy)
        }

        override fun removePluginEffectiveNetworkPolicy(pluginId: String) {
            remove(pluginId)
            delegate.removePluginEffectiveNetworkPolicy(pluginId)
        }

        override fun resolveDeclarativeHeaders(
            serverId: ServerId?,
            targetUrl: String,
            kind: PluginRequestHeaderKind,
        ): Map<String, String> = delegate.resolveDeclarativeHeaders(serverId, targetUrl, kind)
    }
}
