package com.amplayer.navidrome.ui.plugin

import android.net.Uri
import androidx.compose.runtime.Immutable
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * One-shot deep-link request forwarded from `MainActivity` to `AppleMusicAppShell` with a
 * monotonic [token] so repeated intents for the same link are still handled once each.
 */
@Immutable
data class PendingPluginDeepLink(
    val rawUri: String,
    val token: Long,
)

/**
 * Pure-JVM validator and extractor for `weilox://install-plugin?url=<https-url>` deep links.
 *
 * Strictly enforces:
 * - Scheme must be `weilox` (case-insensitive)
 * - Host must be `install-plugin` (case-insensitive)
 * - Query parameter `url` must be present and parse to an `https://` URL with a non-blank host
 *   (plain `http://`, `file://`, `javascript:`, `content://`, and malformed URIs are rejected).
 */
internal object PluginDeepLinkParser {
    const val SCHEME: String = "weilox"
    const val HOST_INSTALL_PLUGIN: String = "install-plugin"
    const val QUERY_PARAM_URL: String = "url"

    fun isPluginInstallDeepLink(uri: Uri?): Boolean = isPluginInstallDeepLink(uri?.toString())

    fun isPluginInstallDeepLink(rawUri: String?): Boolean {
        val parsed = parseUriSafely(rawUri) ?: return false
        return parsed.scheme.equals(SCHEME, ignoreCase = true) &&
            parsed.host.equals(HOST_INSTALL_PLUGIN, ignoreCase = true)
    }

    fun extractPluginScriptUrl(uri: Uri?): String? = extractPluginScriptUrl(uri?.toString())

    fun extractPluginScriptUrl(rawUri: String?): String? {
        val parsed = parseUriSafely(rawUri) ?: return null
        if (!parsed.scheme.equals(SCHEME, ignoreCase = true)) return null
        if (!parsed.host.equals(HOST_INSTALL_PLUGIN, ignoreCase = true)) return null

        val rawQuery = parsed.rawQuery ?: return null
        val targetParam = extractQueryParameter(rawQuery, QUERY_PARAM_URL)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null

        return validateHttpsScriptUrl(targetParam)
    }

    fun validateHttpsScriptUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return null
        val targetUri = parseUriSafely(trimmed) ?: return null
        if (!targetUri.scheme.equals("https", ignoreCase = true)) return null
        val host = targetUri.host?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (host.startsWith('.') || host.endsWith('.')) return null
        return trimmed
    }

    private fun parseUriSafely(raw: String?): URI? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { URI(trimmed) }.getOrNull()
    }

    private fun extractQueryParameter(rawQuery: String, key: String): String? {
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eqIdx = pair.indexOf('=')
            val rawKey = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val decodedKey = decodeComponent(rawKey) ?: continue
            if (decodedKey == key) {
                val rawValue = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
                return decodeComponent(rawValue)
            }
        }
        return null
    }

    private fun decodeComponent(value: String): String? = runCatching {
        URLDecoder.decode(value, StandardCharsets.UTF_8.name())
    }.getOrNull()
}
