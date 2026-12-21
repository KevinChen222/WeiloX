package com.amplayer.navidrome.core.subsonic.network

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.CertificatePinMismatchException
import com.amplayer.navidrome.core.subsonic.SelfSignedCertException
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.SubsonicRouteResult
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer
import com.amplayer.navidrome.core.subsonic.httpRetryAfterMillis
import com.amplayer.navidrome.core.subsonic.auth.SubsonicAuthGenerator
import com.amplayer.navidrome.core.subsonic.dto.SubsonicEnvelopeDto
import com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers
import com.amplayer.navidrome.core.subsonic.dto.SubsonicResponseDto
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.subsonic.tls.TofuExceptionUnwrappingInterceptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException

class SubsonicHttpStatusException internal constructor(
    val statusCode: Int,
    message: String,
) : IOException(message) {
    var retryAfterMs: Long? = null
        internal set

    /** Actual responding endpoint for a routed read; absent when not attributable. */
    var routeId: String? = null
        internal set
}

/**
 * Low-level Subsonic / OpenSubsonic REST executor decoupled from [com.amplayer.navidrome.core.subsonic.ServerRepository]
 * so both `ServerRepository` (onboarding/testing) and `SubsonicApiClient` share identical auth,
 * `formPost`, TOFU TLS, failover, and error parsing logic without cyclic DI dependencies.
 */
internal class SubsonicHttpExecutor(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val certificateRegistry: TofuCertificateRegistry,
    private val endpointResolver: ServerEndpointResolver,
) {

    private val singleAttemptClient by lazy {
        okHttpClient.newBuilder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .cache(null)
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                // OkHttp 5.3.2 can replay 503 Retry-After: 0 even with retries disabled.
                // The shared TOFU hostname verifier also disables HTTP/2 cross-host coalescing.
                if (response.code == 503 && response.header("Retry-After")?.toLongOrNull() == 0L) {
                    response.newBuilder().apply {
                        if (chain.request().tag(SubsonicTraffic::class.java) == SubsonicTraffic.BACKGROUND) {
                            // Preserve the zero-delay signal as an expired HTTP date, which OkHttp won't replay.
                            header("Retry-After", "Thu, 01 Jan 1970 00:00:00 GMT")
                        } else {
                            removeHeader("Retry-After")
                        }
                    }.build()
                } else response
            }
            .build()
    }

    fun preferredBaseUrl(server: ServerConfig): String = endpointResolver.resolvePreferredBaseUrl(server)

    fun preferredEndpoint(server: ServerConfig): ResolvedServerEndpoint =
        endpointResolver.resolvePreferredEndpoint(server)
            ?: throw IOException("No enabled server endpoint available for '${server.name}'")

    fun createIsolatedHandshakeClient(endpoints: Collection<ServerEndpoint>): OkHttpClient =
        SharedOkHttpClientFactory.createIsolatedClientForEndpoints(
            baseClient = okHttpClient,
            endpoints = endpoints,
            systemTrustManager = certificateRegistry.systemTrustManagerOrDefault(),
            singleAttempt = false,
        )

    /** Unauthenticated `GET /rest/getOpenSubsonicExtensions` using legacy URL arguments. */
    suspend fun probeOpenSubsonicExtensions(
        baseUrl: String,
        fallbackUrls: List<String> = emptyList(),
        allowInsecureHttp: Boolean = false,
        pinnedCertSha256: String? = null,
        serverId: ServerId? = null,
        gracefulOnLegacyServer: Boolean = false,
        useTemporaryPin: Boolean = serverId == null,
    ): OpenSubsonicCapabilities {
        val normalizedPrimary = SubsonicUrlNormalizer.normalizeBaseUrl(baseUrl, allowInsecureHttp)
        val normalizedFallbacks = fallbackUrls.map { SubsonicUrlNormalizer.normalizeBaseUrl(it, allowInsecureHttp) }
        val syntheticConfig = ServerConfig(
            id = serverId ?: ServerId("__probe_extensions__"),
            name = "Probe",
            primaryUrl = normalizedPrimary,
            fallbackUrl = normalizedFallbacks.firstOrNull(),
            fallbackUrls = normalizedFallbacks,
            username = "probe",
            allowInsecureHttp = allowInsecureHttp,
            pinnedCertSha256 = pinnedCertSha256?.takeIf { it.isNotBlank() },
        )
        return if (useTemporaryPin) {
            val isolatedClient = createIsolatedHandshakeClient(syntheticConfig.resolvedEndpoints())
            try {
                probeOpenSubsonicExtensions(
                    server = syntheticConfig,
                    gracefulOnLegacyServer = gracefulOnLegacyServer,
                    clientOverride = isolatedClient,
                    routeServerId = serverId,
                )
            } finally {
                runSuspendCatching { isolatedClient.connectionPool.evictAll() }
            }
        } else {
            probeOpenSubsonicExtensions(
                server = syntheticConfig,
                gracefulOnLegacyServer = gracefulOnLegacyServer,
                clientOverride = null,
                routeServerId = serverId,
            )
        }
    }

    /**
     * Unauthenticated `GET /rest/getOpenSubsonicExtensions` respecting [server]'s multi-endpoint
     * policy, per-endpoint HTTP setting, and optional isolated TLS [clientOverride].
     */
    suspend fun probeOpenSubsonicExtensions(
        server: ServerConfig,
        gracefulOnLegacyServer: Boolean = false,
        clientOverride: OkHttpClient? = null,
        routeServerId: ServerId? = server.id,
    ): OpenSubsonicCapabilities {
        return try {
            val response = executeWithFailover(
                server = server,
                routeServerId = routeServerId,
                endpoint = "getOpenSubsonicExtensions",
                useFormPost = false,
                clientOverride = clientOverride,
                paramsProvider = { SubsonicAuthGenerator.buildUnauthenticatedParams() },
            )
            SubsonicMappers.toCapabilities(response.value)
        } catch (e: SubsonicHttpStatusException) {
            if (gracefulOnLegacyServer && e.statusCode == 404) OpenSubsonicCapabilities() else throw e
        } catch (e: SubsonicApiException) {
            if (gracefulOnLegacyServer) OpenSubsonicCapabilities() else throw e
        }
    }

    suspend fun ping(
        server: ServerConfig,
        secret: String,
        useTemporaryPin: Boolean = false,
        syncServerPin: Boolean = !useTemporaryPin,
        routeServerId: ServerId? = server.id,
        clientOverride: OkHttpClient? = null,
    ): PingResult {
        if (useTemporaryPin && clientOverride == null) {
            val isolatedClient = createIsolatedHandshakeClient(server.resolvedEndpoints())
            return try {
                val response = executeAuthenticated(
                    server = server,
                    secret = secret,
                    endpoint = "ping",
                    endpointParams = emptyList(),
                    syncServerPin = false,
                    routeServerId = routeServerId,
                    clientOverride = isolatedClient,
                )
                SubsonicMappers.toPingResult(response)
            } finally {
                runSuspendCatching { isolatedClient.connectionPool.evictAll() }
            }
        }
        val response = executeAuthenticated(
            server = server,
            secret = secret,
            endpoint = "ping",
            endpointParams = emptyList(),
            syncServerPin = syncServerPin && clientOverride == null,
            routeServerId = routeServerId,
            clientOverride = clientOverride,
        )
        return SubsonicMappers.toPingResult(response)
    }

    /**
     * Probes a SINGLE endpoint with authenticated `ping` strictly locked to [endpoint.url]
     * (zero candidate failover), isolated TLS verification, monotonic latency timing, and
     * participation in the shared per-server 4-slot request budget.
     */
    suspend fun probeSingleEndpoint(
        endpoint: ServerEndpoint,
        username: String,
        secret: String,
        authMode: AuthMode,
        capabilities: OpenSubsonicCapabilities = OpenSubsonicCapabilities(),
        allServerUrls: Collection<String> = listOf(endpoint.url),
    ): EndpointHealthSnapshot {
        val networkLabel = endpointResolver.currentNetworkTypeLabel()
        val normalizedUrl = try {
            SubsonicUrlNormalizer.normalizeBaseUrl(endpoint.url, allowInsecureHttp = endpoint.allowInsecureHttp)
        } catch (e: IllegalArgumentException) {
            return EndpointHealthSnapshot(
                endpointId = endpoint.id,
                status = EndpointProbeStatus.UNREACHABLE,
                latencyMs = null,
                checkedAtEpochMs = System.currentTimeMillis(),
                networkTypeLabel = networkLabel,
                errorDetail = e.message ?: "Invalid endpoint URL",
            )
        }

        okHttpClient.shareSubsonicRouteBudget(allServerUrls + normalizedUrl)
        val probeEndpoint = endpoint.copy(
            url = normalizedUrl,
            enabled = true,
            tlsMode = if (normalizedUrl.startsWith("https://", ignoreCase = true)) {
                endpoint.tlsMode
            } else {
                EndpointTlsMode.SYSTEM_DEFAULT
            },
            pinnedCertSha256 = if (normalizedUrl.startsWith("https://", ignoreCase = true) &&
                endpoint.tlsMode == EndpointTlsMode.PINNED_SHA256
            ) {
                endpoint.pinnedCertSha256
            } else {
                null
            },
        )
        val probeClient = SharedOkHttpClientFactory.createIsolatedClientForEndpoints(
            baseClient = okHttpClient,
            endpoints = listOf(probeEndpoint),
            systemTrustManager = certificateRegistry.systemTrustManagerOrDefault(),
            singleAttempt = true,
            connectTimeoutMillis = minOf(
                okHttpClient.connectTimeoutMillis,
                SharedOkHttpClientFactory.PROBE_CONNECT_TIMEOUT_MILLIS,
            ),
            readTimeoutMillis = minOf(
                okHttpClient.readTimeoutMillis,
                SharedOkHttpClientFactory.PROBE_READ_TIMEOUT_MILLIS,
            ),
        )

        val request = buildRequest(
            baseUrl = normalizedUrl,
            allowInsecureHttp = endpoint.allowInsecureHttp,
            endpoint = "ping",
            useFormPost = capabilities.supportsFormPost,
            params = SubsonicAuthGenerator.buildAuthenticatedParams(
                username = username,
                secret = secret,
                authMode = authMode,
            ),
        )

        val startNs = System.nanoTime()
        return try {
            val body = executeHttpCall(probeClient, request, preserveErrorStatus = true)
            parseSubsonicResponse(body.text)
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
            EndpointHealthSnapshot(
                endpointId = endpoint.id,
                status = EndpointProbeStatus.REACHABLE,
                latencyMs = elapsedMs,
                checkedAtEpochMs = System.currentTimeMillis(),
                networkTypeLabel = networkLabel,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            classifyProbeFailure(
                endpointId = endpoint.id,
                throwable = e,
                networkTypeLabel = networkLabel,
            )
        } finally {
            runSuspendCatching { probeClient.connectionPool.evictAll() }
        }
    }

    suspend fun executeScrobble(server: ServerConfig, secret: String, endpointParams: List<Pair<String, String>>) {
        okHttpClient.shareSubsonicRouteBudget(server.resolvedEndpoints().map { it.url })
        certificateRegistry.updateServer(server)
        val route = endpointResolver.resolveScrobbleRoute(server)
        val target = route?.endpoint ?: preferredEndpoint(server)
        val request = buildRequest(
            baseUrl = target.baseUrl,
            allowInsecureHttp = target.allowInsecureHttp,
            endpoint = "scrobble",
            useFormPost = server.capabilities.supportsFormPost,
            params = authenticatedParams(server, secret) + endpointParams,
        )
        // A lost response can hide a successful submission. Only update the route for a later call.
        try {
            val body = executeHttpCall(singleAttemptClient, request, preserveErrorStatus = true)
            parseSubsonicResponse(body.text)
        } catch (e: Exception) {
            if (route != null && canRotateScrobbleRoute(e)) {
                endpointResolver.recordScrobbleResult(server.id, route, succeeded = false)
            }
            throw e
        }
        if (route != null) endpointResolver.recordScrobbleResult(server.id, route, succeeded = true)
    }

    private fun canRotateScrobbleRoute(error: Exception): Boolean = when (error) {
        is SubsonicApiException -> error.retryAfterMs == null && error.httpStatusCode?.let { it in 502..504 } == true &&
            !error.isAuthenticationError && !error.isAuthorizationError &&
            error.code != SubsonicApiException.ERROR_TOKEN_AUTH_NOT_SUPPORTED
        is IOException -> isFailoverAllowed(error)
        else -> false
    }

    suspend fun executeAuthenticated(
        server: ServerConfig,
        secret: String,
        endpoint: String,
        endpointParams: List<Pair<String, String>> = emptyList(),
        syncServerPin: Boolean = true,
        singleAttemptBaseUrl: String? = null,
        singleAttemptEndpoint: ResolvedServerEndpoint? = null,
        routeServerId: ServerId? = server.id,
        clientOverride: OkHttpClient? = null,
        traffic: SubsonicTraffic = SubsonicTraffic.INTERACTIVE,
    ): SubsonicResponseDto {
        if (syncServerPin && clientOverride == null) {
            certificateRegistry.updateServer(server)
        }
        val lockedSingleEndpoint = singleAttemptEndpoint ?: singleAttemptBaseUrl?.let { rawBaseUrl ->
            val matched = server.resolvedEndpoints().firstOrNull { it.url == rawBaseUrl }
            ResolvedServerEndpoint(
                endpointId = matched?.id ?: ServerConfig.PRIMARY_ENDPOINT_ID,
                baseUrl = rawBaseUrl,
                allowInsecureHttp = matched?.allowInsecureHttp ?: server.allowInsecureHttp,
                label = matched?.effectiveLabel ?: "",
            )
        }
        return executeWithFailover(
            server = server,
            routeServerId = routeServerId,
            endpoint = endpoint,
            useFormPost = server.capabilities.supportsFormPost,
            singleAttemptEndpoint = lockedSingleEndpoint,
            clientOverride = clientOverride,
            paramsProvider = { authenticatedParams(server, secret) + endpointParams },
            traffic = traffic,
        ).value
    }

    suspend fun executeRecommendation(
        server: ServerConfig,
        secret: String,
        endpoint: String,
        endpointParams: List<Pair<String, String>>,
    ): SubsonicRouteResult<SubsonicResponseDto> {
        certificateRegistry.updateServer(server)
        return executeWithFailover(
            server = server,
            routeServerId = server.id,
            endpoint = endpoint,
            useFormPost = server.capabilities.supportsFormPost,
            paramsProvider = { authenticatedParams(server, secret) + endpointParams },
            traffic = SubsonicTraffic.BACKGROUND,
            recommendation = true,
        )
    }

    private fun authenticatedParams(server: ServerConfig, secret: String): List<Pair<String, String>> =
        SubsonicAuthGenerator.buildAuthenticatedParams(
            username = server.username,
            secret = secret,
            authMode = server.authMode,
        )

    private suspend fun executeWithFailover(
        server: ServerConfig,
        routeServerId: ServerId?,
        endpoint: String,
        useFormPost: Boolean,
        singleAttemptEndpoint: ResolvedServerEndpoint? = null,
        clientOverride: OkHttpClient? = null,
        traffic: SubsonicTraffic = SubsonicTraffic.INTERACTIVE,
        recommendation: Boolean = false,
        paramsProvider: () -> List<Pair<String, String>>,
    ): SubsonicRouteResult<SubsonicResponseDto> {
        val activeClient = clientOverride ?: okHttpClient
        val allUrls = server.resolvedEndpoints().map { it.url }
        activeClient.shareSubsonicRouteBudget(allUrls)
        val candidates = singleAttemptEndpoint?.let(::listOf)
            ?: endpointResolver.orderedCandidateEndpoints(server, recordServerState = routeServerId != null)
        if (candidates.isEmpty()) {
            throw IOException("No enabled server endpoint available for '${server.name}'")
        }
        val client = when {
            clientOverride != null -> clientOverride
            recommendation || singleAttemptEndpoint != null -> singleAttemptClient
            else -> okHttpClient
        }
        var lastError: Throwable? = null

        for ((index, candidate) in candidates.withIndex()) {
            val startNs = System.nanoTime()
            try {
                val request = buildRequest(
                    baseUrl = candidate.baseUrl,
                    allowInsecureHttp = candidate.allowInsecureHttp,
                    endpoint = endpoint,
                    useFormPost = useFormPost,
                    params = paramsProvider(),
                    traffic = traffic,
                )
                // A recommendation attempt cannot redirect to another responder. The loop still
                // permits explicit configured failover for eligible reachability failures.
                val body = executeHttpCall(client, request, recommendation = recommendation)
                val parsed = try {
                    parseSubsonicResponse(body.text, retryAfterMs = body.retryAfterMs)
                } catch (e: SerializationException) {
                    if (body.retryAfterMs == null) throw e
                    throw SubsonicHttpStatusException(body.statusCode, "Invalid Subsonic response with Retry-After").apply {
                        retryAfterMs = body.retryAfterMs
                        initCause(e)
                    }
                }
                if (recommendation) currentCoroutineContext().ensureActive()
                if (routeServerId != null) {
                    val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                    val routedConfig = if (server.id == routeServerId) server else server.copy(id = routeServerId)
                    endpointResolver.markEndpointSuccess(routedConfig, candidate.endpointId, latencyMs)
                }
                return SubsonicRouteResult(parsed, candidate.endpointId.takeIf { recommendation }, body.retryAfterMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (recommendation) {
                    currentCoroutineContext().ensureActive()
                    when (e) {
                        is SubsonicHttpStatusException -> e.routeId = candidate.endpointId
                        is SubsonicApiException -> e.routeId = candidate.endpointId
                    }
                }
                lastError = e
                if (routeServerId != null && singleAttemptEndpoint == null && shouldRecordRuntimeFailure(e)) {
                    val routedConfig = if (server.id == routeServerId) server else server.copy(id = routeServerId)
                    recordRuntimeFailure(routedConfig, candidate.endpointId, e)
                }
                val hasNextCandidate = index < candidates.lastIndex
                val canFailover = hasNextCandidate && isFailoverAllowed(e)
                if (!canFailover) {
                    throw e
                }
            }
        }
        throw lastError ?: IOException("No reachable server URL for endpoint '$endpoint'")
    }

    private fun shouldRecordRuntimeFailure(throwable: Throwable): Boolean {
        if (isFailoverAllowed(throwable)) return true
        val unwrapped = TofuExceptionUnwrappingInterceptor.unwrapTofuException(throwable) ?: throwable
        return when (unwrapped) {
            is SelfSignedCertException,
            is CertificatePinMismatchException,
            -> true
            is SubsonicApiException ->
                unwrapped.isAuthenticationError ||
                    unwrapped.retryAfterMs != null ||
                    unwrapped.httpStatusCode == 401 ||
                    unwrapped.httpStatusCode == 429
            is SubsonicHttpStatusException ->
                unwrapped.statusCode == 401 ||
                    unwrapped.statusCode == 429 ||
                    unwrapped.retryAfterMs != null
            else -> generateSequence<Throwable>(unwrapped) { it.cause }.any { it is SSLException }
        }
    }

    private fun recordRuntimeFailure(server: ServerConfig, endpointId: String, throwable: Throwable) {
        val snapshot = classifyProbeFailure(
            endpointId = endpointId,
            throwable = throwable,
            networkTypeLabel = endpointResolver.currentNetworkTypeLabel(),
        )
        endpointResolver.markEndpointFailure(
            server = server,
            endpointId = endpointId,
            status = snapshot.status,
            errorDetail = snapshot.errorDetail,
            untrustedCertFingerprint = snapshot.untrustedCertFingerprint,
            untrustedCertSubject = snapshot.untrustedCertSubject,
            untrustedCertIssuer = snapshot.untrustedCertIssuer,
        )
    }

    private fun isFailoverAllowed(throwable: Throwable): Boolean {
        if (throwable is SubsonicHttpStatusException) {
            return throwable.retryAfterMs == null && throwable.statusCode in 502..504
        }
        if (throwable is SubsonicApiException && throwable.retryAfterMs != null) return false
        return endpointResolver.isFailoverEligible(throwable)
    }

    private fun buildRequest(
        baseUrl: String,
        allowInsecureHttp: Boolean,
        endpoint: String,
        useFormPost: Boolean,
        params: List<Pair<String, String>>,
        traffic: SubsonicTraffic = SubsonicTraffic.INTERACTIVE,
    ): Request {
        val endpointUrl = SubsonicUrlNormalizer.buildEndpointUrl(
            baseUrl = baseUrl,
            endpoint = endpoint,
            allowInsecureHttp = allowInsecureHttp,
        )
        return if (useFormPost) {
            val formBuilder = FormBody.Builder()
            params.forEach { (key, value) -> formBuilder.add(key, value) }
            Request.Builder()
                .url(endpointUrl)
                .post(formBuilder.build())
                .header("Accept", "application/json")
                .tag(SubsonicTraffic::class.java, traffic)
                .build()
        } else {
            val urlBuilder = endpointUrl.newBuilder()
            params.forEach { (key, value) -> urlBuilder.addQueryParameter(key, value) }
            Request.Builder()
                .url(urlBuilder.build())
                .get()
                .header("Accept", "application/json")
                .tag(SubsonicTraffic::class.java, traffic)
                .build()
        }
    }

    private data class HttpPayload(val text: String, val statusCode: Int, val retryAfterMs: Long?)

    private suspend fun executeHttpCall(
        client: OkHttpClient,
        request: Request,
        preserveErrorStatus: Boolean = false,
        recommendation: Boolean = false,
    ): HttpPayload {
        return suspendCancellableCoroutine { continuation ->
            val completed = AtomicBoolean(false)
            fun complete(result: Result<HttpPayload>) {
                if (completed.compareAndSet(false, true)) continuation.resumeWith(result)
            }

            try {
                val call = client.newSubsonicCall(request)
                // The shared client keeps the slot until the exchange fails or the body closes.
                continuation.invokeOnCancellation { call.cancel() }
                if (!continuation.isActive) {
                    complete(Result.failure(CancellationException("Subsonic call cancelled before enqueue")))
                    return@suspendCancellableCoroutine
                }

                call.enqueue(
                    object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            complete(Result.failure(e))
                        }

                        override fun onResponse(call: Call, response: Response) {
                            complete(runCatching { response.use { readResponseBody(it, preserveErrorStatus, recommendation) } })
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                complete(Result.failure(e))
            }
        }
    }

    private fun readResponseBody(response: Response, preserveErrorStatus: Boolean, recommendation: Boolean): HttpPayload {
        val retryAfter = response.header("Retry-After")
        val retryAfterMs = httpRetryAfterMillis(retryAfter)
            ?: 0L.takeIf { recommendation && (retryAfter != null || response.code == 429) }
        val body = try {
            response.body.string()
        } catch (e: IOException) {
            val preserveStatus = if (response.isSuccessful) {
                recommendation && retryAfterMs != null
            } else {
                retryAfterMs != null || ((preserveErrorStatus || recommendation) && response.code !in 502..504)
            }
            if (!preserveStatus) throw e
            // A truncated body must not turn a rejection/backoff signal into a reachability failure.
            throw response.toStatusException(retryAfterMs).apply { initCause(e) }
        }
        if (response.isSuccessful) return HttpPayload(body, response.code, retryAfterMs.takeIf { recommendation })

        // Some OpenSubsonic servers return structured JSON errors even on HTTP 4xx.
        val subsonicError = runCatching {
            json.decodeFromString<SubsonicEnvelopeDto>(body).response.error
        }.getOrNull()
        if (subsonicError != null) {
            throw SubsonicApiException(
                code = subsonicError.code,
                message = subsonicError.message?.takeIf { it.isNotBlank() }
                    ?: "Subsonic error ${subsonicError.code}",
                httpStatusCode = response.code,
                retryAfterMs = retryAfterMs,
            )
        }
        if (response.code == 403) {
            throw SubsonicApiException(
                code = SubsonicApiException.ERROR_NOT_AUTHORIZED,
                message = "HTTP 403 Forbidden",
                httpStatusCode = response.code,
                retryAfterMs = retryAfterMs,
            )
        }
        throw response.toStatusException(retryAfterMs)
    }

    private fun Response.toStatusException(delayMs: Long?) = SubsonicHttpStatusException(
        statusCode = code,
        message = "HTTP $code $message".trim(),
    ).apply { retryAfterMs = delayMs }

    private fun parseSubsonicResponse(bodyText: String, retryAfterMs: Long? = null): SubsonicResponseDto {
        val envelope = json.decodeFromString<SubsonicEnvelopeDto>(bodyText)
        val payload = envelope.response
        if (!payload.status.equals("ok", ignoreCase = true) || payload.error != null) {
            val errorCode = payload.error?.code ?: SubsonicApiException.ERROR_GENERIC
            val errorMessage = payload.error?.message?.takeIf { it.isNotBlank() }
                ?: "Subsonic request failed (status=${payload.status})"
            throw SubsonicApiException(code = errorCode, message = errorMessage, httpStatusCode = null, retryAfterMs = retryAfterMs)
        }
        return payload
    }

    internal companion object {
        fun classifyProbeFailure(
            endpointId: String,
            throwable: Throwable,
            networkTypeLabel: String?,
            nowEpochMs: Long = System.currentTimeMillis(),
        ): EndpointHealthSnapshot {
            val unwrapped = TofuExceptionUnwrappingInterceptor.unwrapTofuException(throwable) ?: throwable
            return when (unwrapped) {
                is SelfSignedCertException -> EndpointHealthSnapshot(
                    endpointId = endpointId,
                    status = EndpointProbeStatus.CERT_UNTRUSTED,
                    latencyMs = null,
                    checkedAtEpochMs = nowEpochMs,
                    networkTypeLabel = networkTypeLabel,
                    errorDetail = unwrapped.message,
                    untrustedCertFingerprint = unwrapped.sha256Fingerprint,
                    untrustedCertSubject = unwrapped.subject,
                    untrustedCertIssuer = unwrapped.issuer,
                )

                is CertificatePinMismatchException -> EndpointHealthSnapshot(
                    endpointId = endpointId,
                    status = EndpointProbeStatus.CERT_UNTRUSTED,
                    latencyMs = null,
                    checkedAtEpochMs = nowEpochMs,
                    networkTypeLabel = networkTypeLabel,
                    errorDetail = unwrapped.message,
                    untrustedCertFingerprint = unwrapped.actualSha256Fingerprint,
                    untrustedCertSubject = unwrapped.subject,
                    untrustedCertIssuer = null,
                )

                is SubsonicApiException -> {
                    val status = when {
                        unwrapped.retryAfterMs != null || unwrapped.httpStatusCode == 429 ->
                            EndpointProbeStatus.RATE_LIMITED
                        unwrapped.isAuthenticationError ||
                            unwrapped.isAuthorizationError ||
                            unwrapped.httpStatusCode == 401 ||
                            unwrapped.httpStatusCode == 403 ||
                            unwrapped.code == SubsonicApiException.ERROR_TOKEN_AUTH_NOT_SUPPORTED ->
                            EndpointProbeStatus.AUTH_FAILED
                        else -> EndpointProbeStatus.UNREACHABLE
                    }
                    EndpointHealthSnapshot(
                        endpointId = endpointId,
                        status = status,
                        latencyMs = null,
                        checkedAtEpochMs = nowEpochMs,
                        networkTypeLabel = networkTypeLabel,
                        errorDetail = unwrapped.message,
                    )
                }

                is SubsonicHttpStatusException -> {
                    val status = when {
                        unwrapped.statusCode == 429 || unwrapped.retryAfterMs != null ->
                            EndpointProbeStatus.RATE_LIMITED
                        unwrapped.statusCode == 401 || unwrapped.statusCode == 403 ->
                            EndpointProbeStatus.AUTH_FAILED
                        else -> EndpointProbeStatus.UNREACHABLE
                    }
                    EndpointHealthSnapshot(
                        endpointId = endpointId,
                        status = status,
                        latencyMs = null,
                        checkedAtEpochMs = nowEpochMs,
                        networkTypeLabel = networkTypeLabel,
                        errorDetail = unwrapped.message,
                    )
                }

                else -> {
                    val hasSsl = generateSequence<Throwable>(unwrapped) { it.cause }.any { it is SSLException }
                    EndpointHealthSnapshot(
                        endpointId = endpointId,
                        status = if (hasSsl) EndpointProbeStatus.CERT_UNTRUSTED else EndpointProbeStatus.UNREACHABLE,
                        latencyMs = null,
                        checkedAtEpochMs = nowEpochMs,
                        networkTypeLabel = networkTypeLabel,
                        errorDetail = unwrapped.message ?: unwrapped.javaClass.simpleName,
                    )
                }
            }
        }
    }
}
