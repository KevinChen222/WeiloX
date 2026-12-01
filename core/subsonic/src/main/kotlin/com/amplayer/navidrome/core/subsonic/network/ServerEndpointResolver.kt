package com.amplayer.navidrome.core.subsonic.network

import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.CertificatePinMismatchException
import com.amplayer.navidrome.core.subsonic.SelfSignedCertException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException

/**
 * Routes requests between `primaryUrl` (e.g. LAN) and optional `fallbackUrl` (e.g. WAN / Tailscale),
 * caching active fallback decisions for a short TTL so subsequent requests skip repeated primary
 * connection timeouts until the TTL expires.
 */
class ServerEndpointResolver(
    private val fallbackTtlMs: Long = DEFAULT_FALLBACK_TTL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private data class CachedFailover(
        val primaryUrl: String,
        val fallbackUrl: String,
        val expiresAtMs: Long,
    )

    private val activeFallbacks = ConcurrentHashMap<ServerId, CachedFailover>()

    // Scrobble routing is independent of reads and other writes. A failure hint survives
    // worker backoff; an endpoint confirmed by scrobble gets the normal preference TTL.
    internal data class ScrobbleRoute(
        val primaryUrl: String,
        val fallbackUrl: String,
        val baseUrl: String,
        val expiresAtMs: Long?,
        val generation: Any = Any(),
    )

    private val scrobbleRoutes = ConcurrentHashMap<ServerId, ScrobbleRoute>()

    fun orderedCandidateUrls(server: ServerConfig): List<String> =
        orderedCandidateUrls(
            serverId = server.id,
            primaryUrl = server.primaryUrl,
            fallbackUrl = server.fallbackUrl,
        )

    fun orderedCandidateUrls(
        serverId: ServerId?,
        primaryUrl: String,
        fallbackUrl: String?,
    ): List<String> {
        if (fallbackUrl.isNullOrBlank() || fallbackUrl == primaryUrl) {
            return listOf(primaryUrl)
        }
        if (serverId == null) {
            return listOf(primaryUrl, fallbackUrl)
        }
        val cached = activeFallbacks[serverId]
        val now = clockMs()
        val useFallbackFirst = cached != null &&
            cached.primaryUrl == primaryUrl &&
            cached.fallbackUrl == fallbackUrl &&
            now < cached.expiresAtMs

        if (cached != null && !useFallbackFirst) {
            activeFallbacks.remove(serverId, cached)
        }

        return if (useFallbackFirst) {
            listOf(fallbackUrl, primaryUrl)
        } else {
            listOf(primaryUrl, fallbackUrl)
        }
    }

    fun resolvePreferredBaseUrl(server: ServerConfig): String =
        orderedCandidateUrls(server).first()

    fun markSuccess(
        serverId: ServerId?,
        primaryUrl: String,
        fallbackUrl: String?,
        succeededUrl: String,
    ) {
        if (serverId == null) return
        if (fallbackUrl != null && succeededUrl == fallbackUrl) {
            activeFallbacks[serverId] = CachedFailover(
                primaryUrl = primaryUrl,
                fallbackUrl = fallbackUrl,
                expiresAtMs = clockMs() + fallbackTtlMs,
            )
        } else if (succeededUrl == primaryUrl) {
            activeFallbacks.remove(serverId)
        }
    }

    internal fun resolveScrobbleRoute(server: ServerConfig): ScrobbleRoute? {
        val fallbackUrl = server.fallbackUrl
        if (fallbackUrl.isNullOrBlank() || fallbackUrl == server.primaryUrl) {
            scrobbleRoutes.remove(server.id)
            return null
        }
        return scrobbleRoutes.compute(server.id) { _, route ->
            val now = clockMs()
            if (route != null && route.primaryUrl == server.primaryUrl && route.fallbackUrl == fallbackUrl &&
                (route.expiresAtMs == null || now < route.expiresAtMs)
            ) {
                route
            } else {
                ScrobbleRoute(server.primaryUrl, fallbackUrl, resolvePreferredBaseUrl(server), now + fallbackTtlMs)
            }
        }
    }

    internal fun recordScrobbleResult(serverId: ServerId, route: ScrobbleRoute, succeeded: Boolean) {
        scrobbleRoutes.computeIfPresent(serverId) { _, current ->
            if (current.generation !== route.generation) return@computeIfPresent current
            if (succeeded) {
                current.copy(expiresAtMs = clockMs() + fallbackTtlMs)
            } else {
                val nextUrl = if (current.baseUrl == current.primaryUrl) current.fallbackUrl else current.primaryUrl
                current.copy(baseUrl = nextUrl, expiresAtMs = null, generation = Any())
            }
        }
    }

    fun invalidate(serverId: ServerId) {
        activeFallbacks.remove(serverId)
        scrobbleRoutes.remove(serverId)
    }

    /**
     * Returns true when [throwable] represents a network/reachability IO failure eligible for
     * `primaryUrl -> fallbackUrl` failover (excluding TLS/certificate trust failures).
     */
    fun isFailoverEligible(throwable: Throwable): Boolean {
        if (throwable is SelfSignedCertException || throwable is CertificatePinMismatchException) {
            return false
        }
        if (throwable is SSLException) {
            return false
        }
        return throwable is IOException
    }

    companion object {
        const val DEFAULT_FALLBACK_TTL_MS = 60_000L
    }
}
