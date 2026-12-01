package com.amplayer.navidrome.core.subsonic.network

import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer
import com.amplayer.navidrome.core.subsonic.auth.SubsonicAuthGenerator
import com.amplayer.navidrome.core.subsonic.dto.SubsonicEnvelopeDto
import com.amplayer.navidrome.core.subsonic.dto.SubsonicMappers
import com.amplayer.navidrome.core.subsonic.dto.SubsonicResponseDto
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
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
) : IOException(message)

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
                if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build()
                else response
            }
            .build()
    }

    fun preferredBaseUrl(server: ServerConfig): String = endpointResolver.resolvePreferredBaseUrl(server)

    /**
     * Unauthenticated `GET /rest/getOpenSubsonicExtensions`.
     */
    suspend fun probeOpenSubsonicExtensions(
        baseUrl: String,
        fallbackUrl: String? = null,
        allowInsecureHttp: Boolean = false,
        pinnedCertSha256: String? = null,
        serverId: ServerId? = null,
        gracefulOnLegacyServer: Boolean = false,
    ): OpenSubsonicCapabilities {
        val normalizedPrimary = SubsonicUrlNormalizer.normalizeBaseUrl(baseUrl, allowInsecureHttp)
        val normalizedFallback = fallbackUrl?.takeIf { it.isNotBlank() }
            ?.let { SubsonicUrlNormalizer.normalizeBaseUrl(it, allowInsecureHttp) }

        val urls = listOfNotNull(normalizedPrimary, normalizedFallback)
        val executeProbe: suspend () -> OpenSubsonicCapabilities = {
            val response = executeWithFailover(
                serverId = serverId,
                primaryUrl = normalizedPrimary,
                fallbackUrl = normalizedFallback,
                allowInsecureHttp = allowInsecureHttp,
                endpoint = "getOpenSubsonicExtensions",
                useFormPost = false,
                paramsProvider = { SubsonicAuthGenerator.buildUnauthenticatedParams() },
            )
            SubsonicMappers.toCapabilities(response)
        }

        return try {
            if (serverId == null) {
                certificateRegistry.withTemporaryPin(urls, pinnedCertSha256, executeProbe)
            } else {
                executeProbe()
            }
        } catch (e: SubsonicHttpStatusException) {
            if (gracefulOnLegacyServer && e.statusCode == 404) {
                OpenSubsonicCapabilities()
            } else {
                throw e
            }
        } catch (e: SubsonicApiException) {
            if (gracefulOnLegacyServer) {
                OpenSubsonicCapabilities()
            } else {
                throw e
            }
        }
    }

    suspend fun ping(
        server: ServerConfig,
        secret: String,
        useTemporaryPin: Boolean = false,
        syncServerPin: Boolean = !useTemporaryPin,
    ): PingResult {
        val runPing: suspend () -> PingResult = {
            val response = executeAuthenticated(
                server = server,
                secret = secret,
                endpoint = "ping",
                endpointParams = emptyList(),
                syncServerPin = syncServerPin,
            )
            SubsonicMappers.toPingResult(response)
        }

        return if (useTemporaryPin) {
            val urls = listOfNotNull(server.primaryUrl, server.fallbackUrl)
            certificateRegistry.withTemporaryPin(urls, server.pinnedCertSha256, runPing)
        } else {
            runPing()
        }
    }

    suspend fun executeScrobble(server: ServerConfig, secret: String, endpointParams: List<Pair<String, String>>) {
        certificateRegistry.updateServer(server)
        val route = endpointResolver.resolveScrobbleRoute(server)
        val request = buildRequest(
            baseUrl = route?.baseUrl ?: server.primaryUrl,
            allowInsecureHttp = server.allowInsecureHttp,
            endpoint = "scrobble",
            useFormPost = server.capabilities.supportsFormPost,
            params = authenticatedParams(server, secret) + endpointParams,
        )
        // A lost response can hide a successful submission. Only update the route for a later call.
        try {
            val body = executeHttpCall(singleAttemptClient, request, limitOnlineSync = true, preserveErrorStatus = true)
            parseSubsonicResponse(body)
        } catch (e: Exception) {
            if (route != null && canRotateScrobbleRoute(e)) {
                endpointResolver.recordScrobbleResult(server.id, route, succeeded = false)
            }
            throw e
        }
        if (route != null) endpointResolver.recordScrobbleResult(server.id, route, succeeded = true)
    }

    private fun canRotateScrobbleRoute(error: Exception): Boolean = when (error) {
        is SubsonicApiException -> error.httpStatusCode?.let { it in 502..504 } == true &&
            !error.isAuthenticationError && !error.isAuthorizationError &&
            error.code != SubsonicApiException.ERROR_TOKEN_AUTH_NOT_SUPPORTED
        is IOException -> generateSequence<Throwable>(error) { it.cause }.none { it is SSLException } &&
            isFailoverAllowed(error)
        else -> false
    }

    suspend fun executeAuthenticated(
        server: ServerConfig,
        secret: String,
        endpoint: String,
        endpointParams: List<Pair<String, String>> = emptyList(),
        syncServerPin: Boolean = true,
        singleAttemptBaseUrl: String? = null,
    ): SubsonicResponseDto {
        if (syncServerPin) {
            certificateRegistry.updateServer(server)
        }
        return executeWithFailover(
            serverId = server.id,
            primaryUrl = server.primaryUrl,
            fallbackUrl = server.fallbackUrl,
            allowInsecureHttp = server.allowInsecureHttp,
            endpoint = endpoint,
            useFormPost = server.capabilities.supportsFormPost,
            singleAttemptBaseUrl = singleAttemptBaseUrl,
            paramsProvider = { authenticatedParams(server, secret) + endpointParams },
        )
    }

    private fun authenticatedParams(server: ServerConfig, secret: String): List<Pair<String, String>> =
        SubsonicAuthGenerator.buildAuthenticatedParams(
            username = server.username,
            secret = secret,
            authMode = server.authMode,
        )

    private suspend fun executeWithFailover(
        serverId: ServerId?,
        primaryUrl: String,
        fallbackUrl: String?,
        allowInsecureHttp: Boolean,
        endpoint: String,
        useFormPost: Boolean,
        singleAttemptBaseUrl: String? = null,
        paramsProvider: () -> List<Pair<String, String>>,
    ): SubsonicResponseDto {
        val candidates = singleAttemptBaseUrl?.let(::listOf) ?: endpointResolver.orderedCandidateUrls(
            serverId = serverId,
            primaryUrl = primaryUrl,
            fallbackUrl = fallbackUrl,
        )
        val client = if (singleAttemptBaseUrl == null) okHttpClient else singleAttemptClient
        var lastError: Throwable? = null

        for ((index, candidateBaseUrl) in candidates.withIndex()) {
            try {
                val request = buildRequest(
                    baseUrl = candidateBaseUrl,
                    allowInsecureHttp = allowInsecureHttp,
                    endpoint = endpoint,
                    useFormPost = useFormPost,
                    params = paramsProvider(),
                )
                val bodyText = executeHttpCall(client, request, limitOnlineSync = endpoint !in INDEPENDENT_ENDPOINTS)
                val parsed = parseSubsonicResponse(bodyText)
                endpointResolver.markSuccess(
                    serverId = serverId,
                    primaryUrl = primaryUrl,
                    fallbackUrl = fallbackUrl,
                    succeededUrl = candidateBaseUrl,
                )
                return parsed
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                val hasNextCandidate = index < candidates.lastIndex
                val canFailover = hasNextCandidate && isFailoverAllowed(e)
                if (!canFailover) {
                    throw e
                }
            }
        }
        throw lastError ?: IOException("No reachable server URL for endpoint '$endpoint'")
    }

    private fun isFailoverAllowed(throwable: Throwable): Boolean {
        if (throwable is SubsonicHttpStatusException) {
            return throwable.statusCode in 502..504
        }
        return endpointResolver.isFailoverEligible(throwable)
    }

    private fun buildRequest(
        baseUrl: String,
        allowInsecureHttp: Boolean,
        endpoint: String,
        useFormPost: Boolean,
        params: List<Pair<String, String>>,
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
                .build()
        } else {
            val urlBuilder = endpointUrl.newBuilder()
            params.forEach { (key, value) -> urlBuilder.addQueryParameter(key, value) }
            Request.Builder()
                .url(urlBuilder.build())
                .get()
                .header("Accept", "application/json")
                .build()
        }
    }

    private suspend fun executeHttpCall(
        client: OkHttpClient,
        request: Request,
        limitOnlineSync: Boolean,
        preserveErrorStatus: Boolean = false,
    ): String {
        val permits = onlineSyncPermits.takeIf { limitOnlineSync }
        permits?.acquire()
        return suspendCancellableCoroutine { continuation ->
            val completed = AtomicBoolean(false)
            fun complete(result: Result<String>) {
                if (completed.compareAndSet(false, true)) {
                    permits?.release()
                    continuation.resumeWith(result)
                }
            }

            try {
                val call = client.newCall(request)
                // Cancellation can resume the caller before OkHttp finishes closing the exchange.
                // A submitted call keeps its permit until onFailure or until onResponse closes the body.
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
                            complete(runCatching { response.use { readResponseBody(it, preserveErrorStatus) } })
                        }
                    },
                )
            } catch (e: Throwable) {
                complete(Result.failure(e))
            }
        }
    }

    private fun readResponseBody(response: Response, preserveErrorStatus: Boolean): String {
        val body = try {
            response.body.string()
        } catch (e: IOException) {
            if (!preserveErrorStatus || response.isSuccessful || response.code in 502..504) throw e
            // A truncated error body must not turn an HTTP rejection into a reachability failure.
            throw response.toStatusException().apply { initCause(e) }
        }
        if (response.isSuccessful) return body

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
            )
        }
        if (response.code == 403) {
            throw SubsonicApiException(
                code = SubsonicApiException.ERROR_NOT_AUTHORIZED,
                message = "HTTP 403 Forbidden",
                httpStatusCode = response.code,
            )
        }
        throw response.toStatusException()
    }

    private fun Response.toStatusException() = SubsonicHttpStatusException(
        statusCode = code,
        message = "HTTP $code $message".trim(),
    )

    private fun parseSubsonicResponse(bodyText: String): SubsonicResponseDto {
        val envelope = json.decodeFromString<SubsonicEnvelopeDto>(bodyText)
        val payload = envelope.response
        if (!payload.status.equals("ok", ignoreCase = true) || payload.error != null) {
            val errorCode = payload.error?.code ?: SubsonicApiException.ERROR_GENERIC
            val errorMessage = payload.error?.message?.takeIf { it.isNotBlank() }
                ?: "Subsonic request failed (status=${payload.status})"
            throw SubsonicApiException(code = errorCode, message = errorMessage)
        }
        return payload
    }

    private companion object {
        // Catalog fetches and mutation replay share four slots across servers, routes and executors.
        val onlineSyncPermits = Semaphore(4)

        // Connection checks and playback lyrics have their own lifecycles.
        // Stream/download/cover requests use their own paths outside this JSON executor.
        val INDEPENDENT_ENDPOINTS = setOf("getOpenSubsonicExtensions", "ping", "getLyrics", "getLyricsBySongId")
    }
}
