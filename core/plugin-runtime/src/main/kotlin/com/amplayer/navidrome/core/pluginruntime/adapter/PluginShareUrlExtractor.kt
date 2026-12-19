package com.amplayer.navidrome.core.pluginruntime.adapter

import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Pure JVM helper that safely extracts and validates an external HTTP(S) share URL from a
 * plugin entity's preserved `sourcePayloadJson` (`shareUrl` / `webUrl` / `externalUrl` / `shareLink`)
 * or raw plugin hook return value.
 *
 * Strictly permits only `http://` and `https://` URLs with a non-empty host, rejecting dangerous
 * schemes such as `javascript:`, `file:`, `data:`, `content:`, or `intent:`.
 */
object PluginShareUrlExtractor {

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val SHARE_URL_KEYS: List<String> = listOf(
        "shareUrl",
        "webUrl",
        "externalUrl",
        "shareLink",
    )

    /**
     * Extracts the first valid `http://` or `https://` share URL from [sourcePayloadJson],
     * checking `shareUrl`, `webUrl`, `externalUrl`, and `shareLink` in priority order.
     */
    fun extractShareUrl(sourcePayloadJson: String?): String? {
        val rawJson = sourcePayloadJson?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val obj = runCatching { lenientJson.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: return null
        for (key in SHARE_URL_KEYS) {
            val candidate = obj.str(key) ?: continue
            val valid = normalizeValidHttpShareUrl(candidate)
            if (valid != null) return valid
        }
        return null
    }

    /**
     * Validates that [raw] is a well-formed `http://` or `https://` URL with a non-empty host
     * and no control characters or whitespace. Returns the trimmed URL or `null` if invalid.
     */
    fun normalizeValidHttpShareUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        if (host.any { it.isISOControl() || it.isWhitespace() }) return null
        return trimmed
    }
}
