package com.amplayer.navidrome.core.subsonic.network

import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException

/**
 * Tries configured endpoints in order, preferring the last successful alternate until its TTL
 * expires to avoid repeated connection timeouts.
 */
class ServerEndpointResolver(
    private val fallbackTtlMs: Long = DEFAULT_FALLBACK_TTL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private data class CachedFailover(
        val urls: List<String>,
        val baseUrl: String,
        val expiresAtMs: Long,
    )

    private val activeFallbacks = ConcurrentHashMap<ServerId, CachedFailover>()

    // Scrobble routing is independent of reads and other writes. A failure hint survives
    // worker backoff; an endpoint confirmed by scrobble gets the normal preference TTL.
    internal data class ScrobbleRoute(
        val urls: List<String>,
        val baseUrl: String,
        val expiresAtMs: Long?,
        val generation: Any = Any(),
    )

    private val scrobbleRoutes = ConcurrentHashMap<ServerId, ScrobbleRoute>()

    fun orderedCandidateUrls(server: ServerConfig): List<String> =
        orderedCandidateUrls(server.id, server.primaryUrl, server.fallbackUrls)

    fun orderedCandidateUrls(serverId: ServerId?, primaryUrl: String, fallbackUrl: String?): List<String> =
        orderedCandidateUrls(serverId, primaryUrl, listOfNotNull(fallbackUrl))

    internal fun orderedCandidateUrls(
        serverId: ServerId?,
        primaryUrl: String,
        fallbackUrls: List<String>,
    ): List<String> {
        val urls = configuredUrls(primaryUrl, fallbackUrls)
        if (serverId == null) return urls
        val cached = activeFallbacks[serverId] ?: return urls
        if (cached.urls == urls && clockMs() < cached.expiresAtMs) {
            return listOf(cached.baseUrl) + urls.filterNot { it == cached.baseUrl }
        }
        activeFallbacks.remove(serverId, cached)
        return urls
    }

    fun resolvePreferredBaseUrl(server: ServerConfig): String = orderedCandidateUrls(server).first()

    fun markSuccess(serverId: ServerId?, primaryUrl: String, fallbackUrl: String?, succeededUrl: String) =
        markSuccess(serverId, primaryUrl, listOfNotNull(fallbackUrl), succeededUrl)

    internal fun markSuccess(serverId: ServerId?, primaryUrl: String, fallbackUrls: List<String>, succeededUrl: String) {
        if (serverId == null) return
        if (succeededUrl == primaryUrl) {
            activeFallbacks.remove(serverId)
        } else if (succeededUrl in fallbackUrls) {
            activeFallbacks[serverId] = CachedFailover(
                urls = configuredUrls(primaryUrl, fallbackUrls),
                baseUrl = succeededUrl,
                expiresAtMs = clockMs() + fallbackTtlMs,
            )
        }
    }

    private fun configuredUrls(primaryUrl: String, fallbackUrls: List<String>): List<String> =
        (listOf(primaryUrl) + fallbackUrls.filter { it.isNotBlank() }).distinct()

    internal fun resolveScrobbleRoute(server: ServerConfig): ScrobbleRoute? {
        val urls = configuredUrls(server.primaryUrl, server.fallbackUrls)
        if (urls.size == 1) {
            scrobbleRoutes.remove(server.id)
            return null
        }
        return scrobbleRoutes.compute(server.id) { _, route ->
            val now = clockMs()
            if (route != null && route.urls == urls && (route.expiresAtMs == null || now < route.expiresAtMs)) {
                route
            } else {
                ScrobbleRoute(urls, resolvePreferredBaseUrl(server), now + fallbackTtlMs)
            }
        }
    }

    internal fun recordScrobbleResult(serverId: ServerId, route: ScrobbleRoute, succeeded: Boolean) {
        scrobbleRoutes.computeIfPresent(serverId) { _, current ->
            if (current.generation !== route.generation) return@computeIfPresent current
            if (succeeded) {
                current.copy(expiresAtMs = clockMs() + fallbackTtlMs)
            } else {
                val nextIndex = (current.urls.indexOf(current.baseUrl) + 1) % current.urls.size
                current.copy(baseUrl = current.urls[nextIndex], expiresAtMs = null, generation = Any())
            }
        }
    }

    fun invalidate(serverId: ServerId) {
        activeFallbacks.remove(serverId)
        scrobbleRoutes.remove(serverId)
    }

    /**
     * Returns true when [throwable] represents a network/reachability IO failure eligible for
     * endpoint failover. TLS and certificate trust failures stop the request.
     */
    fun isFailoverEligible(throwable: Throwable): Boolean = throwable is IOException &&
        generateSequence<Throwable>(throwable) { it.cause }.none { it is SSLException }

    companion object {
        const val DEFAULT_FALLBACK_TTL_MS = 60_000L
    }
}
