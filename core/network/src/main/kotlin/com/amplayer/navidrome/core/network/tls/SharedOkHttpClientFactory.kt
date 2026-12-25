package com.amplayer.navidrome.core.network.tls

import com.amplayer.navidrome.core.model.AppBrand
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.network.CertificatePinMismatchException
import com.amplayer.navidrome.core.network.SelfSignedCertException
import com.amplayer.navidrome.core.network.SubsonicRequestBudget
import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

class TofuUntrustedCertificateException(
    val selfSignedCertException: SelfSignedCertException,
) : CertificateException(selfSignedCertException.message, selfSignedCertException)

class TofuPinMismatchCertificateException(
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
class TofuExceptionUnwrappingInterceptor internal constructor(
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

        registerClientEvictor(client, registry, sslContext)
        return client
    }

    /**
     * Configures [builder] with [registry]'s TOFU [X509ExtendedTrustManager], [HostnameVerifier],
     * and [TofuExceptionUnwrappingInterceptor] so multiple [OkHttpClient] instances share one
     * authoritative pin table. Returns the configured [SSLContext] so callers can pass it to
     * [registerClientEvictor] for TLS session cache invalidation on pin changes.
     */
    fun applyTofuTls(
        builder: OkHttpClient.Builder,
        registry: TofuCertificateRegistry,
        systemTrustManager: X509TrustManager = registry.systemTrustManagerOrDefault(),
    ): SSLContext {
        val trustManager = TofuTrustManager(
            systemTrustManager = systemTrustManager,
            registry = registry,
        )
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), null)
        }
        builder
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier(TofuHostnameVerifier(defaultHostnameVerifier, registry))
        if (builder.interceptors().none { it is TofuExceptionUnwrappingInterceptor }) {
            builder.addInterceptor(TofuExceptionUnwrappingInterceptor(registry))
        }
        return sslContext
    }

    /**
     * Registers [client]'s connection pool and TLS session cache with [registry] using non-blocking
     * off-main-thread eviction for pin updates so socket closure never runs on the Android main thread.
     */
    fun registerClientEvictor(
        client: OkHttpClient,
        registry: TofuCertificateRegistry,
        sslContext: SSLContext? = null,
    ) {
        registry.registerConnectionEvictors(
            asyncEvictor = {
                invalidateClientSslSessions(sslContext)
                runCatching {
                    client.dispatcher.executorService.execute {
                        client.connectionPool.evictAll()
                    }
                }
            },
            syncEvictor = {
                invalidateClientSslSessions(sslContext)
                client.connectionPool.evictAll()
            },
        )
    }

    private fun invalidateClientSslSessions(sslContext: SSLContext?) {
        val sessionContext = sslContext?.clientSessionContext ?: return
        runCatching {
            val ids = sessionContext.ids
            while (ids.hasMoreElements()) {
                sessionContext.getSession(ids.nextElement())?.invalidate()
            }
        }
    }

    /**
     * Derives an isolated [OkHttpClient] scoped to [endpoints] that shares [baseClient]'s
     * request budget, identity headers, DNS, and dispatcher while using an independent
     * TOFU certificate registry and an unpooled connection pool so probing or testing draft
     * configurations never mutates or evicts active playback TLS connections.
     */
    fun createIsolatedClientForEndpoints(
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
