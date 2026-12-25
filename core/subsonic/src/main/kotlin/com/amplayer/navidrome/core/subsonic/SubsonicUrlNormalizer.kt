package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.ServerUrlNormalizer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Normalizes Navidrome / OpenSubsonic base URLs while strictly preserving reverse proxy subpaths
 * (e.g. `https://nas.example.com:4533/navidrome/` -> `/navidrome/rest/<endpoint>`).
 */
object SubsonicUrlNormalizer {

    fun normalizeBaseUrl(
        rawUrl: String,
        allowInsecureHttp: Boolean = true,
    ): String = ServerUrlNormalizer.normalizeBaseUrl(rawUrl, allowInsecureHttp)

    fun canonicalEndpointKey(
        rawUrl: String,
        allowInsecureHttp: Boolean = true,
    ): String = ServerUrlNormalizer.canonicalEndpointKey(rawUrl, allowInsecureHttp)

    fun httpsAuthorityOrNull(rawUrl: String): String? =
        ServerUrlNormalizer.httpsAuthorityOrNull(rawUrl)

    /**
     * Builds a Subsonic REST endpoint [HttpUrl] under `<normalizedBaseUrl>/rest/<endpoint>`
     * without ever losing a reverse proxy subpath prefix.
     */
    fun buildEndpointUrl(
        baseUrl: String,
        endpoint: String,
        allowInsecureHttp: Boolean = true,
    ): HttpUrl {
        val normalizedBase = normalizeBaseUrl(baseUrl, allowInsecureHttp = allowInsecureHttp)
        val cleanedEndpoint = endpoint
            .trim()
            .trim('/')
            .removePrefix("rest/")
            .trim('/')
        require(cleanedEndpoint.isNotEmpty()) { "Subsonic endpoint must not be blank" }

        val builder = requireNotNull(normalizedBase.toHttpUrlOrNull()) {
            "Failed to parse normalized base URL: $normalizedBase"
        }.newBuilder()
        builder.addPathSegment("rest")
        cleanedEndpoint.split('/')
            .filter { it.isNotEmpty() }
            .forEach { segment -> builder.addPathSegment(segment) }
        return builder.build()
    }
}
