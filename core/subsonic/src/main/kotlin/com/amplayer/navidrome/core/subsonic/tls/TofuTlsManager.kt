package com.amplayer.navidrome.core.subsonic.tls

import com.amplayer.navidrome.core.model.AppBrand
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.CertificatePinMismatchException
import com.amplayer.navidrome.core.subsonic.ConflictingCertificatePinException
import com.amplayer.navidrome.core.subsonic.SelfSignedCertException
import com.amplayer.navidrome.core.subsonic.network.SubsonicRequestBudget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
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

    internal fun systemTrustManagerOrDefault(): X509TrustManager =
        attachedSystemTrustManager ?: TofuTrustManager.defaultSystemTrustManager()

    fun syncServers(configs: Collection<ServerConfig>) {
        val remoteConfigs = configs.filterNot { it.isLocalFolder }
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
        if (config.isLocalFolder) return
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

    internal fun resolveExpectedPin(host: String?, port: Int): String? {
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
        if (config.isLocalFolder) {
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
            if (candidate.isLocalFolder) return
            val candidateEndpoints = candidate.resolvedEndpoints()
            validateServerEndpointPinConflicts(candidateEndpoints)
            val candidatePolicyByHost = enabledHttpsPolicies(candidateEndpoints)
            if (candidatePolicyByHost.isEmpty()) return

            for (other in otherServers) {
                if (other.id == candidate.id || other.isLocalFolder) continue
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
                if (server.isLocalFolder) continue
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

internal class TofuUntrustedCertificateException(
    val selfSignedCertException: SelfSignedCertException,
) : CertificateException(selfSignedCertException.message, selfSignedCertException)

internal class TofuPinMismatchCertificateException(
    val mismatchException: CertificatePinMismatchException,
) : CertificateException(mismatchException.message, mismatchException)

/**
 * [X509ExtendedTrustManager] implementing per-server Trust-On-First-Use (TOFU) certificate pinning.
 */
internal class TofuTrustManager(
    private val systemTrustManager: X509TrustManager,
    private val registry: TofuCertificateRegistry,
) : X509ExtendedTrustManager() {

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        systemTrustManager.checkClientTrusted(chain, authType)
    }

    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        socket: Socket?,
    ) {
        systemTrustManager.checkClientTrusted(chain, authType)
    }

    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        engine: SSLEngine?,
    ) {
        systemTrustManager.checkClientTrusted(chain, authType)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val target = registry.getThreadLocalTarget()
        verifyServerChain(
            chain = chain,
            authType = authType,
            host = target?.host,
            port = target?.port ?: 443,
            socket = null,
            engine = null,
        )
    }

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        socket: Socket?,
    ) {
        val sslSocket = socket as? SSLSocket
        val host = sslSocket?.handshakeSession?.peerHost
            ?: socket?.inetAddress?.hostName
            ?: registry.getThreadLocalTarget()?.host
        val port = sslSocket?.handshakeSession?.peerPort?.takeIf { it > 0 }
            ?: socket?.port?.takeIf { it > 0 }
            ?: registry.getThreadLocalTarget()?.port
            ?: 443
        verifyServerChain(
            chain = chain,
            authType = authType,
            host = host,
            port = port,
            socket = socket,
            engine = null,
        )
    }

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
        engine: SSLEngine?,
    ) {
        val host = engine?.peerHost ?: registry.getThreadLocalTarget()?.host
        val port = engine?.peerPort?.takeIf { it > 0 }
            ?: registry.getThreadLocalTarget()?.port
            ?: 443
        verifyServerChain(
            chain = chain,
            authType = authType,
            host = host,
            port = port,
            socket = null,
            engine = engine,
        )
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = systemTrustManager.acceptedIssuers

    private fun verifyServerChain(
        chain: Array<out X509Certificate>?,
        authType: String?,
        host: String?,
        port: Int,
        socket: Socket?,
        engine: SSLEngine?,
    ) {
        if (chain.isNullOrEmpty()) {
            throw CertificateException("Empty server certificate chain")
        }

        val leaf = chain[0]
        val actualColonHex = CertificateFingerprint.sha256ColonHex(leaf)
        val actualNormalized = CertificateFingerprint.normalize(actualColonHex)
        val expectedNormalized = registry.resolveExpectedPin(host, port)

        val systemFailure = try {
            val extended = systemTrustManager as? X509ExtendedTrustManager
            when {
                extended != null && socket != null -> extended.checkServerTrusted(chain, authType, socket)
                extended != null && engine != null -> extended.checkServerTrusted(chain, authType, engine)
                else -> systemTrustManager.checkServerTrusted(chain, authType)
            }
            null
        } catch (e: CertificateException) {
            e
        }

        if (expectedNormalized != null) {
            if (actualNormalized == expectedNormalized) {
                return
            }
            throw TofuPinMismatchCertificateException(
                CertificatePinMismatchException(
                    expectedSha256Fingerprint = CertificateFingerprint.formatColonHex(expectedNormalized),
                    actualSha256Fingerprint = actualColonHex,
                    subject = leaf.subjectX500Principal.name,
                    cause = systemFailure,
                ),
            )
        }

        if (systemFailure == null) {
            return
        }

        throw TofuUntrustedCertificateException(
            SelfSignedCertException(
                sha256Fingerprint = actualColonHex,
                subject = leaf.subjectX500Principal.name,
                issuer = leaf.issuerX500Principal.name,
                cause = systemFailure,
            ),
        )
    }

    companion object {
        fun defaultSystemTrustManager(): X509TrustManager {
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            factory.init(null as KeyStore?)
            return factory.trustManagers
                .filterIsInstance<X509TrustManager>()
                .firstOrNull()
                ?: error("No default X509TrustManager available on platform")
        }
    }
}

/**
 * [HostnameVerifier] that delegates standard verification to OkHttp's default verifier, while
 * allowing explicitly TOFU-pinned leaf certificates (e.g. LAN IP NAS self-signed certs without IP SAN).
 */
internal class TofuHostnameVerifier(
    private val defaultVerifier: HostnameVerifier,
    private val registry: TofuCertificateRegistry,
) : HostnameVerifier {
    override fun verify(hostname: String, session: SSLSession): Boolean {
        val port = session.peerPort.takeIf { it > 0 }
            ?: registry.getThreadLocalTarget()?.port
            ?: 443
        val expectedPin = registry.resolveExpectedPin(hostname, port)
        if (expectedPin != null) {
            val leaf = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }
                .getOrNull() ?: return false
            val actualNormalized = CertificateFingerprint.normalize(
                CertificateFingerprint.sha256ColonHex(leaf),
            )
            return actualNormalized == expectedPin
        }
        return defaultVerifier.verify(hostname, session)
    }
}

/**
 * Tracks the active target host/port for the current call and unwraps TOFU certificate exceptions
 * nested inside JSSE `SSLHandshakeException` chains so callers receive [SelfSignedCertException]
 * or [CertificatePinMismatchException] directly.
 */
internal class TofuExceptionUnwrappingInterceptor(
    private val registry: TofuCertificateRegistry,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        registry.setThreadLocalTarget(request.url.host, request.url.port)
        return try {
            chain.proceed(request)
        } catch (e: IOException) {
            unwrapTofuException(e)?.let { throw it }
            throw e
        } finally {
            registry.clearThreadLocalTarget()
        }
    }

    companion object {
        fun unwrapTofuException(throwable: Throwable): IOException? {
            // Walk both cause and suppressed graphs: OkHttp's FastFallbackExchangeFinder attaches
            // subsequent route TLS failures (e.g. IPv4 self-signed cert after IPv6 ECONNREFUSED)
            // as suppressed exceptions on the first IOException.
            val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
            val queue = ArrayDeque<Throwable>()
            if (visited.add(throwable)) {
                queue.addLast(throwable)
            }
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                when (current) {
                    is SelfSignedCertException -> return current
                    is CertificatePinMismatchException -> return current
                    is TofuUntrustedCertificateException -> return current.selfSignedCertException
                    is TofuPinMismatchCertificateException -> return current.mismatchException
                }
                current.cause?.let { cause ->
                    if (visited.add(cause)) {
                        queue.addLast(cause)
                    }
                }
                current.suppressed.forEach { suppressed ->
                    if (visited.add(suppressed)) {
                        queue.addLast(suppressed)
                    }
                }
            }
            return null
        }
    }
}

private class ClientIdentityInterceptor(appVersionName: String) : Interceptor {
    private val userAgent = "${AppBrand.NAME}/$appVersionName (Android)"

    init {
        require(appVersionName.isNotBlank()) { "Application versionName must not be blank" }
    }

    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(
        chain.request().newBuilder()
            .header("User-Agent", userAgent)
            .header("X-Client", AppBrand.NAME)
            .build(),
    )
}

/**
 * Factory creating the single application-wide shared [OkHttpClient] with TOFU TLS support.
 */
object SharedOkHttpClientFactory {
    const val STREAMING_CONNECT_TIMEOUT_SECONDS: Long = 15L
    const val STREAMING_READ_TIMEOUT_SECONDS: Long = 25L
    const val STREAMING_WRITE_TIMEOUT_SECONDS: Long = 30L
    const val PROBE_CONNECT_TIMEOUT_MILLIS: Int = 5_000
    const val PROBE_READ_TIMEOUT_MILLIS: Int = 5_000

    private val defaultHostnameVerifier: HostnameVerifier by lazy { OkHttpClient().hostnameVerifier }

    fun create(
        registry: TofuCertificateRegistry,
        appVersionName: String,
        systemTrustManager: X509TrustManager = TofuTrustManager.defaultSystemTrustManager(),
        connectTimeoutSeconds: Long = 10L,
        readTimeoutSeconds: Long = 30L,
        writeTimeoutSeconds: Long = 30L,
    ): OkHttpClient {
        registry.attachSystemTrustManager(systemTrustManager)
        val trustManager = TofuTrustManager(
            systemTrustManager = systemTrustManager,
            registry = registry,
        )
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), null)
        }
        val connectionPool = ConnectionPool(5, 5, TimeUnit.MINUTES)
        val budget = SubsonicRequestBudget()
        val client = OkHttpClient.Builder()
            .dispatcher(newBudgetedDispatcher())
            .connectionPool(connectionPool)
            .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(writeTimeoutSeconds, TimeUnit.SECONDS)
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier(TofuHostnameVerifier(defaultHostnameVerifier, registry))
            .addInterceptor(ClientIdentityInterceptor(appVersionName))
            .addInterceptor(TofuExceptionUnwrappingInterceptor(registry))
            .addInterceptor(budget)
            .addNetworkInterceptor(budget.followupBudget)
            .build()

        registry.attachConnectionEvictor(
            evictor = {
                // Non-blocking off-main-thread eviction prevents NetworkOnMainThreadException
                // whenever syncServers/updateServer/removeServer runs on the main thread.
                runCatching {
                    client.dispatcher.executorService.execute {
                        client.connectionPool.evictAll()
                    }
                }
            },
            syncEvictor = {
                client.connectionPool.evictAll()
            },
        )
        return client
    }

    /**
     * Derives an isolated [OkHttpClient] scoped to [endpoints] that shares [baseClient]'s
     * [SubsonicRequestBudget], identity headers, DNS, and dispatcher while using an independent
     * TOFU certificate registry and an unpooled connection pool so probing or testing draft
     * configurations never mutates or evicts active playback TLS connections.
     */
    internal fun createIsolatedClientForEndpoints(
        baseClient: OkHttpClient,
        endpoints: Collection<ServerEndpoint>,
        systemTrustManager: X509TrustManager = TofuTrustManager.defaultSystemTrustManager(),
        singleAttempt: Boolean = true,
        connectTimeoutMillis: Int? = null,
        readTimeoutMillis: Int? = null,
        writeTimeoutMillis: Int? = null,
    ): OkHttpClient {
        val isolatedRegistry = TofuCertificateRegistry().apply {
            attachSystemTrustManager(systemTrustManager)
            registerEndpointPins(endpoints)
        }
        val trustManager = TofuTrustManager(
            systemTrustManager = systemTrustManager,
            registry = isolatedRegistry,
        )
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), null)
        }
        val builder = baseClient.newBuilder()
        val existingInterceptors = builder.interceptors().toList()
        builder.interceptors().clear()
        var replacedUnwrapper = false
        for (interceptor in existingInterceptors) {
            if (interceptor is TofuExceptionUnwrappingInterceptor) {
                builder.addInterceptor(TofuExceptionUnwrappingInterceptor(isolatedRegistry))
                replacedUnwrapper = true
            } else {
                builder.addInterceptor(interceptor)
            }
        }
        if (!replacedUnwrapper) {
            builder.addInterceptor(TofuExceptionUnwrappingInterceptor(isolatedRegistry))
        }

        builder
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier(TofuHostnameVerifier(defaultHostnameVerifier, isolatedRegistry))
            .cache(null)

        if (singleAttempt) {
            builder
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE)
                .addNetworkInterceptor { chain ->
                    val response = chain.proceed(chain.request())
                    if (response.code == 503 && response.header("Retry-After")?.toLongOrNull() == 0L) {
                        response.newBuilder().removeHeader("Retry-After").build()
                    } else {
                        response
                    }
                }
        }
        if (connectTimeoutMillis != null) {
            builder.connectTimeout(connectTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        }
        if (readTimeoutMillis != null) {
            builder.readTimeout(readTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        }
        if (writeTimeoutMillis != null) {
            builder.writeTimeout(writeTimeoutMillis.toLong(), TimeUnit.MILLISECONDS)
        }
        return builder.build()
    }

    /**
     * Derives a streaming-optimized [OkHttpClient] from [sharedClient] that shares the exact same
     * [ConnectionPool], request budget, and TOFU TLS configuration, with an independent
     * dispatcher for Media3 playback.
     */
    fun createStreamingClient(
        sharedClient: OkHttpClient,
        connectTimeoutSeconds: Long = STREAMING_CONNECT_TIMEOUT_SECONDS,
        readTimeoutSeconds: Long = STREAMING_READ_TIMEOUT_SECONDS,
        writeTimeoutSeconds: Long = STREAMING_WRITE_TIMEOUT_SECONDS,
    ): OkHttpClient = sharedClient.newBuilder()
        .dispatcher(newBudgetedDispatcher())
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .writeTimeout(writeTimeoutSeconds, TimeUnit.SECONDS)
        .build()

    private fun newBudgetedDispatcher() = Dispatcher().apply {
        // Admitted calls already have per-authority limits. OkHttp's hostname-only and global
        // queues would couple unrelated server budgets, including servers on different ports.
        maxRequests = Int.MAX_VALUE
        maxRequestsPerHost = Int.MAX_VALUE
    }
}
