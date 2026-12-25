package com.amplayer.navidrome.core.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Normalizes remote server base URLs while preserving reverse proxy subpaths and explicitly
 * entered default ports.
 */
object ServerUrlNormalizer {

    /**
     * Validates and normalizes a user-provided server base URL:
     * - Trims whitespace and rejects embedded credentials, `?query`, and `#fragment` components.
     * - Enforces `http`/`https` scheme and [allowInsecureHttp] policy.
     * - Preserves explicitly entered default ports (such as `:443` on `https://`).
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
        if (parsed.query != null || parsed.fragment != null) {
            throw InvalidServerUrlQueryOrFragmentException(trimmed)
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

        val built = normalizedBuilder.build()
        val normalized = built.toString().trimEnd('/')
        if (built.port == defaultPortForScheme(scheme) && hasExplicitPort(trimmed)) {
            val hostToken = formatHost(built.host)
            val originWithoutPort = "$scheme://$hostToken"
            val pathSuffix = normalized.removePrefix(originWithoutPort)
            return "$originWithoutPort:${built.port}$pathSuffix"
        }
        return normalized
    }

    private fun defaultPortForScheme(scheme: String): Int = when (scheme) {
        "https" -> 443
        "http" -> 80
        else -> -1
    }

    /**
     * Returns a port-canonical key for duplicate-route detection so `https://host/sub` and
     * `https://host:443/sub` resolve to the same endpoint key while [normalizeBaseUrl] preserves
     * an explicitly entered `:443`.
     */
    fun canonicalEndpointKey(
        rawUrl: String,
        allowInsecureHttp: Boolean = true,
    ): String {
        val normalized = normalizeBaseUrl(rawUrl, allowInsecureHttp = allowInsecureHttp)
        val parsed = requireNotNull(normalized.toHttpUrlOrNull()) {
            "Failed to parse normalized base URL: $normalized"
        }
        return parsed.toString().trimEnd('/')
    }

    /**
     * Returns the canonical `<host>:<port>` HTTPS authority for TOFU pin comparison (treating
     * omitted HTTPS ports as `:443`), or `null` when [rawUrl] is invalid or not `https://`.
     */
    fun httpsAuthorityOrNull(rawUrl: String): String? = runCatching {
        val normalized = normalizeBaseUrl(rawUrl, allowInsecureHttp = true)
        val parsed = normalized.toHttpUrlOrNull() ?: return null
        if (!parsed.isHttps) return null
        "${formatHost(parsed.host.lowercase())}:${parsed.port}"
    }.getOrNull()

    private fun formatHost(host: String): String =
        if (':' in host) "[$host]" else host

    private fun hasExplicitPort(trimmedUrl: String): Boolean {
        val schemeSeparator = trimmedUrl.indexOf("://")
        if (schemeSeparator < 0) return false
        val authorityStart = schemeSeparator + 3
        val authorityEnd = trimmedUrl.indexOfAny(charArrayOf('/', '\\', '?', '#'), startIndex = authorityStart)
            .let { if (it < 0) trimmedUrl.length else it }
        val authority = trimmedUrl.substring(authorityStart, authorityEnd)
        val hostAndPort = authority.substringAfterLast('@')
        val portPart = if (hostAndPort.startsWith('[')) {
            val closingBracket = hostAndPort.indexOf(']')
            if (closingBracket < 0 || closingBracket + 1 >= hostAndPort.length || hostAndPort[closingBracket + 1] != ':') {
                return false
            }
            hostAndPort.substring(closingBracket + 2)
        } else {
            val colonIndex = hostAndPort.indexOf(':')
            if (colonIndex < 0) return false
            hostAndPort.substring(colonIndex + 1)
        }
        return portPart.isNotEmpty() && portPart.all(Char::isDigit)
    }
}
