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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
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
 * Conflict detected when an HTTPS `PINNED_SHA256` endpoint proposes a different fingerprint
 * for a canonical `<host>:<port>` authority already pinned by another [ServerId].
 */
data class EndpointPinConflict(
    val authority: String,
    val conflictingServerId: ServerId,
    val existingFingerprint: String,
    val proposedFingerprint: String,
)

/**
 * Thread-safe per-server Trust-On-First-Use (TOFU) SHA-256 certificate pin registry shared across
 * `@SharedOkHttpClient`, `@PluginOkHttpClient`, and `OkHttpPluginHttpProxy`.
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
    private val asyncEvictors = CopyOnWriteArrayList<() -> Unit>()
    private val syncEvictors = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var attachedSystemTrustManager: X509TrustManager? = null

    /**
     * Registers connection pool evictors for an [okhttp3.OkHttpClient] sharing this registry.
     * [asyncEvictor] MUST dispatch socket closure off the Android main thread.
     */
    fun registerConnectionEvictors(
        asyncEvictor: () -> Unit,
        syncEvictor: () -> Unit = asyncEvictor,
    ) {
        asyncEvictors.addIfAbsent(asyncEvictor)
        syncEvictors.addIfAbsent(syncEvictor)
    }

    fun attachConnectionEvictor(
        evictor: () -> Unit,
        syncEvictor: (() -> Unit)? = null,
    ) {
        registerConnectionEvictors(
            asyncEvictor = evictor,
            syncEvictor = syncEvictor ?: evictor,
        )
    }

    internal fun attachSystemTrustManager(trustManager: X509TrustManager) {
        attachedSystemTrustManager = trustManager
    }

    fun systemTrustManagerOrDefault(): X509TrustManager =
        attachedSystemTrustManager ?: TofuTrustManager.defaultSystemTrustManager()

    /** Generic pin registration for any [ServerId] (plugin instances or legacy servers). */
    fun updateEndpointPins(serverId: ServerId, endpoints: List<ServerEndpoint>) {
        if (serverId.isLocalFolderId) {
            removeEndpointPins(serverId)
            return
        }
        if (applyEndpointPinsInternal(serverId, endpoints)) {
            evictAsyncAll()
        }
    }

    /** Removes all TLS pins owned by [serverId] and evicts idle pools across all registered clients. */
    fun removeEndpointPins(serverId: ServerId) {
        if (serverPins.remove(serverId) != null) {
            evictAsyncAll()
        }
    }

    /**
     * Checks whether any HTTPS `PINNED_SHA256` endpoint in [endpoints] conflicts with an existing
     * pin owned by a different [ServerId] for the same canonical `<host>:<port>` authority.
     */
    fun validateEndpointPinConflicts(
        serverId: ServerId,
        endpoints: List<ServerEndpoint>,
    ): List<EndpointPinConflict> {
        val proposed = buildHttpsPinMap(endpoints, includeDisabled = true)
        if (proposed.isEmpty()) return emptyList()
        val conflicts = ArrayList<EndpointPinConflict>()
        for ((hostPort, proposedNorm) in proposed) {
            for ((otherId, otherPins) in serverPins) {
                if (otherId == serverId || otherId == ISOLATED_PROBE_SERVER_ID) continue
                val existingNorm = otherPins[hostPort] ?: continue
                if (existingNorm != proposedNorm) {
                    conflicts.add(
                        EndpointPinConflict(
                            authority = formatHostPort(hostPort),
                            conflictingServerId = otherId,
                            existingFingerprint = CertificateFingerprint.formatColonHex(existingNorm),
                            proposedFingerprint = CertificateFingerprint.formatColonHex(proposedNorm),
                        ),
                    )
                }
            }
        }
        return conflicts
    }

    /** Returns `true` when any active pin or transient pin exists for [host]:[port]. */
    fun hasPinForAuthority(host: String, port: Int): Boolean {
        val normalizedHost = host.trim().trimStart('[').trimEnd(']').lowercase(Locale.ROOT)
        if (normalizedHost.isEmpty() || port !in 1..65_535) return false
        val hp = HostPort(normalizedHost, port)
        val override = transientOverrides[hp]
        if (override != null) {
            return override.normalizedPin != null
        }
        return resolvePersistedPin(hp) != null
    }

    fun syncServers(configs: Collection<ServerConfig>) {
        val remoteConfigs = configs.filterNot { it.isLocalFolder }
        val activeIds = remoteConfigs.map { it.id }.toSet()
        val hasPluginConfigs = remoteConfigs.any { it.isPlugin }
        var changed = false
        serverPins.keys.filter { id ->
            id !in activeIds &&
                id != ISOLATED_PROBE_SERVER_ID &&
                (hasPluginConfigs || !id.isPluginId)
        }.forEach { removed ->
            if (serverPins.remove(removed) != null) changed = true
        }
        remoteConfigs.forEach { config ->
            if (applyEndpointPinsInternal(config.id, config.resolvedEndpoints())) changed = true
        }
        if (changed) {
            evictAsyncAll()
        }
    }

    fun updateServer(config: ServerConfig) {
        if (config.isLocalFolder) {
            removeEndpointPins(config.id)
            return
        }
        updateEndpointPins(config.id, config.resolvedEndpoints())
    }

    fun removeServer(serverId: ServerId) {
        removeEndpointPins(serverId)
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
            evictSyncAll()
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
                evictSyncAll()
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

    private fun applyEndpointPinsInternal(
        serverId: ServerId,
        endpoints: Collection<ServerEndpoint>,
    ): Boolean {
        val entries = buildHttpsPinMap(endpoints, includeDisabled = false)
        if (entries.isEmpty()) {
            return serverPins.remove(serverId) != null
        }
        val previous = serverPins.put(serverId, entries)
        return previous != entries
    }

    private fun evictAsyncAll() {
        asyncEvictors.forEach { evictor -> runCatching { evictor() } }
    }

    private fun evictSyncAll() {
        val targets = if (syncEvictors.isNotEmpty()) syncEvictors else asyncEvictors
        targets.forEach { evictor -> runCatching { evictor() } }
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
        fun validateServerEndpointPinConflicts(endpoints: Collection<ServerEndpoint>) =
            TofuPinConflictValidator.validateServerEndpointPinConflicts(endpoints)

        /**
         * Validates that [candidate] has no internal TLS pin conflicts and does not conflict with
         * any enabled HTTPS endpoint on another remote server in [otherServers].
         */
        fun validateCrossServerPinConflicts(
            candidate: ServerConfig,
            otherServers: Collection<ServerConfig>,
        ) = TofuPinConflictValidator.validateCrossServerPinConflicts(candidate, otherServers)

        /**
         * Validates internal and cross-server TLS pin consistency across a batch of servers.
         */
        fun validateBatchPinConflicts(servers: Collection<ServerConfig>) =
            TofuPinConflictValidator.validateBatchPinConflicts(servers)

        private fun formatHostPort(hostPort: HostPort): String =
            TofuPinConflictValidator.formatHostPort(hostPort)
    }
}
