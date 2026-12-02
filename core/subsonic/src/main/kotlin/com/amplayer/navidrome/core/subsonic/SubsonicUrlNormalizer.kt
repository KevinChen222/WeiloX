package com.amplayer.navidrome.core.subsonic

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Normalizes Navidrome / OpenSubsonic base URLs while strictly preserving reverse proxy subpaths
 * (e.g. `https://nas.example.com:4533/navidrome/` -> `/navidrome/rest/<endpoint>`).
 */
object SubsonicUrlNormalizer {

    /**
     * Validates and normalizes a user-provided server base URL:
     * - Trims whitespace and removes query/fragment components.
     * - Enforces `http`/`https` scheme and [allowInsecureHttp] policy.
     * - Collapses duplicate slashes in path segments and strips trailing slashes.
     * - Preserves reverse proxy subpath segments (stripping an accidental trailing `/rest`).
     */
    fun normalizeBaseUrl(
        rawUrl: String,
        allowInsecureHttp: Boolean = true,
    ): String {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotBlank()) { "Server URL must not be blank" }

        val parsed = trimmed.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid server URL: $trimmed")

        require(parsed.username.isEmpty() && parsed.password.isEmpty()) {
            "Server URL must not contain credentials"
        }

        val scheme = parsed.scheme.lowercase()
        require(scheme == "https" || scheme == "http") {
            "Unsupported server URL scheme '$scheme': $trimmed"
        }
        if (scheme == "http" && !allowInsecureHttp) {
            throw InsecureHttpNotAllowedException(trimmed)
        }

        val cleanedSegments = parsed.pathSegments
            .filter { it.isNotEmpty() }
            .toMutableList()
        if (cleanedSegments.lastOrNull() == "rest") {
            cleanedSegments.removeAt(cleanedSegments.lastIndex)
        }

        val normalizedBuilder = HttpUrl.Builder()
            .scheme(scheme)
            .host(parsed.host)
            .port(parsed.port)
        cleanedSegments.forEach { segment ->
            normalizedBuilder.addPathSegment(segment)
        }

        return normalizedBuilder.build().toString().trimEnd('/')
    }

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
