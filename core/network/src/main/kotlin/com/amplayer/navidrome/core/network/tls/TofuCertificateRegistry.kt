package com.amplayer.navidrome.core.network.tls

import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.ConflictingCertificatePinException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.X509TrustManager

/**
 * SHA-256 certificate fingerprint formatting and normalization helpers.
 */
object CertificateFingerprint {
    fun sha256ColonHex(certificate: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        return digest.joinToString(":") { byte ->
            "%02X".format(byte.toInt() and 0xFF)
        }
    }

    fun normalize(fingerprint: String): String =
        fingerprint
            .trim()
            .removePrefix("sha256/")
            .removePrefix("SHA256:")
            .removePrefix("sha256:")
            .replace(":", "")
            .replace(" ", "")
            .uppercase()

    fun formatColonHex(normalizedHex: String): String {
        val clean = normalize(normalizedHex)
        if (clean.length % 2 != 0) return clean
        return clean.chunked(2).joinToString(":")
    }
}

data class HostPort(
    val host: String,
    val port: Int,
)

/**
 * Thread-safe per-server Trust-On-First-Use (TOFU) SHA-256 certificate pin registry shared by
 * the single `@SharedOkHttpClient` instance across REST, Coil 3, and Media3 requests.
 */
class TofuCertificateRegistry {
    private data class TransientOverride(
        val token: Long,
        val normalizedPin: String?,
    )

    private val serverPins = ConcurrentHashMap<ServerId, Map<HostPort, String>>()
    private val transientOverrides = ConcurrentHashMap<HostPort, TransientOverride>()
    private val tokenGenerator = AtomicLong(1L)
    private val threadLocalTarget = ThreadLocal<HostPort?>()

    @Volatile
    private var connectionEvictor: (() -> Unit)? = null

    @Volatile
    private var syncConnectionEvictor: (() -> Unit)? = null

    @Volatile
    private var attachedSystemTrustManager: X509TrustManager? = null

    fun attachConnectionEvictor(
        evictor: () -> Unit,
        syncEvictor: (() -> Unit)? = null,
    ) {
        connectionEvictor = evictor
        syncConnectionEvictor = syncEvictor
    }

    internal fun attachSystemTrustManager(trustManager: X509TrustManager) {
        attachedSystemTrustManager = trustManager
    }

    fun systemTrustManagerOrDefault(): X509TrustManager =
        attachedSystemTrustManager ?: TofuTrustManager.defaultSystemTrustManager()

    fun syncServers(configs: Collection<ServerConfig>) {
        val remoteConfigs = configs.filter { it.isSubsonic }
        val activeIds = remoteConfigs.map { it.id }.toSet()
        var changed = false
        serverPins.keys.filter { it !in activeIds }.forEach { removed ->
            if (serverPins.remove(removed) != null) changed = true
        }
        remoteConfigs.forEach { config ->
            if (applyServerPinInternal(config)) changed = true
        }
        if (changed) {
            connectionEvictor?.invoke()
        }
    }

    fun updateServer(config: ServerConfig) {
        if (!config.isSubsonic) return
        if (applyServerPinInternal(config)) {
            connectionEvictor?.invoke()
        }
    }

    fun removeServer(serverId: ServerId) {
        if (serverPins.remove(serverId) != null) {
            connectionEvictor?.invoke()
        }
    }

    /**
     * Executes [block] with a temporary pin override (including `null` to test unpinned TOFU)
     * scoped to the hosts parsed from [urls].
     */
    suspend fun <T> withTemporaryPin(
        urls: List<String>,
        pinnedCertSha256: String?,
        block: suspend () -> T,
    ): T {
        val hostPorts = urls.mapNotNull(::extractHostPort).distinct()
        val normalizedPin = pinnedCertSha256?.takeIf { it.isNotBlank() }?.let(CertificateFingerprint::normalize)
        val token = tokenGenerator.getAndIncrement()
        val previous = LinkedHashMap<HostPort, TransientOverride?>()

        hostPorts.forEach { hp ->
            previous[hp] = transientOverrides.put(hp, TransientOverride(token, normalizedPin))
        }
        // Evict pooled idle TLS connections on Dispatchers.IO so the new pin policy is evaluated
        // on a fresh handshake without ever closing sockets on the Android main thread.
        withContext(Dispatchers.IO) {
            (syncConnectionEvictor ?: connectionEvictor)?.invoke()
        }

        return try {
            block()
        } finally {
            hostPorts.forEach { hp ->
                val prev = previous[hp]
                val current = transientOverrides[hp]
                if (current?.token == token) {
                    if (prev == null) {
                        transientOverrides.remove(hp, current)
                    } else {
                        transientOverrides.replace(hp, current, prev)
                    }
                }
            }
            withContext(NonCancellable + Dispatchers.IO) {
                (syncConnectionEvictor ?: connectionEvictor)?.invoke()
            }
        }
    }

    /**
     * Executes [block] with a temporary pin override scoped to a single HTTPS endpoint [url].
     *
     * Avoids mutating or evicting active server pins on conflicting hosts; callers performing
     * concurrent endpoint probes should prefer [SharedOkHttpClientFactory.createIsolatedClientForEndpoints]
     * so shared connection pools remain untouched.
     */
    suspend fun <T> withTemporaryEndpointPin(
        url: String,
        pinnedCertSha256: String?,
        block: suspend () -> T,
    ): T {
        val hostPort = extractHttpsHostPort(url) ?: return block()
        val normalizedPin = pinnedCertSha256?.takeIf { it.isNotBlank() }?.let(CertificateFingerprint::normalize)
        val persistedPin = resolvePersistedPin(hostPort)
        if (persistedPin != null && persistedPin == normalizedPin) {
            return block()
        }
        if (persistedPin != null && persistedPin != normalizedPin) {
            throw ConflictingCertificatePinException(
                hostPort = "${hostPort.host}:${hostPort.port}",
                message = "Temporary pin conflicts with an active pinned endpoint for ${hostPort.host}:${hostPort.port}",
            )
        }
        val token = tokenGenerator.getAndIncrement()
        val previous = transientOverrides.put(hostPort, TransientOverride(token, normalizedPin))
        return try {
            block()
        } finally {
            val current = transientOverrides[hostPort]
            if (current?.token == token) {
                if (previous == null) {
                    transientOverrides.remove(hostPort, current)
                } else {
                    transientOverrides.replace(hostPort, current, previous)
                }
            }
        }
    }

    internal fun registerEndpointPins(endpoints: Collection<ServerEndpoint>) {
        val entries = buildHttpsPinMap(endpoints, includeDisabled = true)
        if (entries.isEmpty()) {
            serverPins.remove(ISOLATED_PROBE_SERVER_ID)
        } else {
            serverPins[ISOLATED_PROBE_SERVER_ID] = entries
        }
    }

    internal fun setThreadLocalTarget(host: String, port: Int) {
        threadLocalTarget.set(HostPort(host.lowercase(), port))
    }

    internal fun clearThreadLocalTarget() {
        threadLocalTarget.remove()
    }

    internal fun getThreadLocalTarget(): HostPort? = threadLocalTarget.get()

    fun resolveExpectedPin(host: String?, port: Int): String? {
        val candidates = buildList {
            if (!host.isNullOrBlank()) {
                add(HostPort(host.lowercase(), port))
            }
            val tl = threadLocalTarget.get()
            if (tl != null && (host.isNullOrBlank() || tl.port == port)) {
                add(tl)
            }
        }

        for (candidate in candidates) {
            val override = transientOverrides[candidate]
            if (override != null) {
                return override.normalizedPin
            }
        }
        for (candidate in candidates) {
            val pin = resolvePersistedPin(candidate)
            if (pin != null) return pin
        }
        return null
    }

    private fun resolvePersistedPin(hostPort: HostPort): String? {
        for (pinsByHost in serverPins.values) {
            val pin = pinsByHost[hostPort]
            if (pin != null) return pin
        }
        return null
    }

    private fun applyServerPinInternal(config: ServerConfig): Boolean {
        if (!config.isSubsonic) {
            return serverPins.remove(config.id) != null
        }
        val entries = buildHttpsPinMap(config.resolvedEndpoints(), includeDisabled = false)
        if (entries.isEmpty()) {
            return serverPins.remove(config.id) != null
        }
        val previous = serverPins.put(config.id, entries)
        return previous != entries
    }

    private fun buildHttpsPinMap(
        endpoints: Collection<ServerEndpoint>,
        includeDisabled: Boolean,
    ): Map<HostPort, String> {
        val entries = LinkedHashMap<HostPort, String>()
        for (endpoint in endpoints) {
            if (!includeDisabled && !endpoint.enabled) continue
            if (endpoint.tlsMode != EndpointTlsMode.PINNED_SHA256) continue
            val normalizedPin = endpoint.pinnedCertSha256
                ?.takeIf { it.isNotBlank() }
                ?.let(CertificateFingerprint::normalize)
                ?: continue
            val hostPort = extractHttpsHostPort(endpoint.url) ?: continue
            entries[hostPort] = normalizedPin
        }
        return entries
    }

    private fun extractHostPort(rawUrl: String): HostPort? {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return null
        return HostPort(parsed.host.lowercase(), parsed.port)
    }

    companion object {
        private val ISOLATED_PROBE_SERVER_ID = ServerId("__isolated_probe__")

        internal fun extractHttpsHostPort(rawUrl: String): HostPort? {
            val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return null
            if (!parsed.isHttps) return null
            return HostPort(parsed.host.lowercase(), parsed.port)
        }

        /**
         * Validates that no two HTTPS endpoints within the same server assign incompatible TLS
         * pinning policies to the same `host:port`.
         */
        fun validateServerEndpointPinConflicts(endpoints: Collection<ServerEndpoint>) {
            val anyPinsByHost = LinkedHashMap<HostPort, String>()
            val enabledPolicyByHost = LinkedHashMap<HostPort, String?>()
            for (endpoint in endpoints) {
                val hostPort = extractHttpsHostPort(endpoint.url) ?: continue
                val normalizedPin = if (endpoint.tlsMode == EndpointTlsMode.PINNED_SHA256) {
                    endpoint.pinnedCertSha256?.takeIf { it.isNotBlank() }?.let(CertificateFingerprint::normalize)
                } else {
                    null
                }
                if (normalizedPin != null) {
                    val existingPin = anyPinsByHost[hostPort]
                    if (existingPin != null && existingPin != normalizedPin) {
                        throw ConflictingCertificatePinException(
                            hostPort = formatHostPort(hostPort),
                            message = "Conflicting certificate pins configured for ${formatHostPort(hostPort)}",
                        )
                    }
                    anyPinsByHost[hostPort] = normalizedPin
                }
                if (endpoint.enabled) {
                    if (enabledPolicyByHost.containsKey(hostPort) && enabledPolicyByHost[hostPort] != normalizedPin) {
                        throw ConflictingCertificatePinException(
                            hostPort = formatHostPort(hostPort),
                            message = "Conflicting TLS pinning policies configured for ${formatHostPort(hostPort)}",
                        )
                    }
                    enabledPolicyByHost[hostPort] = normalizedPin
                }
            }
        }

        /**
         * Validates that [candidate] has no internal TLS pin conflicts and does not conflict with
         * any enabled HTTPS endpoint on another remote server in [otherServers].
         */
        fun validateCrossServerPinConflicts(
            candidate: ServerConfig,
            otherServers: Collection<ServerConfig>,
        ) {
            if (!candidate.isSubsonic) return
            val candidateEndpoints = candidate.resolvedEndpoints()
            validateServerEndpointPinConflicts(candidateEndpoints)
            val candidatePolicyByHost = enabledHttpsPolicies(candidateEndpoints)
            if (candidatePolicyByHost.isEmpty()) return

            for (other in otherServers) {
                if (other.id == candidate.id || !other.isSubsonic) continue
                val otherPolicies = enabledHttpsPolicies(other.resolvedEndpoints())
                for ((hostPort, candidatePolicy) in candidatePolicyByHost) {
                    if (otherPolicies.containsKey(hostPort) && otherPolicies[hostPort] != candidatePolicy) {
                        throw ConflictingCertificatePinException(
                            hostPort = formatHostPort(hostPort),
                            message = "Certificate pin for ${formatHostPort(hostPort)} conflicts with server '${other.name}'",
                        )
                    }
                }
            }
        }

        /**
         * Validates internal and cross-server TLS pin consistency across a batch of servers.
         */
        fun validateBatchPinConflicts(servers: Collection<ServerConfig>) {
            val seenPolicyByHost = LinkedHashMap<HostPort, Pair<String, String?>>()
            for (server in servers) {
                if (!server.isSubsonic) continue
                val endpoints = server.resolvedEndpoints()
                validateServerEndpointPinConflicts(endpoints)
                for ((hostPort, policy) in enabledHttpsPolicies(endpoints)) {
                    val existing = seenPolicyByHost[hostPort]
                    if (existing != null && existing.second != policy) {
                        throw ConflictingCertificatePinException(
                            hostPort = formatHostPort(hostPort),
                            message = "Certificate pin for ${formatHostPort(hostPort)} conflicts between '${existing.first}' and '${server.name}'",
                        )
                    }
                    seenPolicyByHost[hostPort] = server.name to policy
                }
            }
        }

        private fun enabledHttpsPolicies(endpoints: Collection<ServerEndpoint>): Map<HostPort, String?> {
            val policies = LinkedHashMap<HostPort, String?>()
            for (endpoint in endpoints) {
                if (!endpoint.enabled) continue
                val hostPort = extractHttpsHostPort(endpoint.url) ?: continue
                val normalizedPin = if (endpoint.tlsMode == EndpointTlsMode.PINNED_SHA256) {
                    endpoint.pinnedCertSha256?.takeIf { it.isNotBlank() }?.let(CertificateFingerprint::normalize)
                } else {
                    null
                }
                policies[hostPort] = normalizedPin
            }
            return policies
        }

        private fun formatHostPort(hostPort: HostPort): String {
            val host = if (':' in hostPort.host) "[${hostPort.host}]" else hostPort.host
            return "$host:${hostPort.port}"
        }
    }
}
