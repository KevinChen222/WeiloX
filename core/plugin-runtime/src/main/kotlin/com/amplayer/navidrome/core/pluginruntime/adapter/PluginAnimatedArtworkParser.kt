package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.pluginruntime.http.PluginRequestHeadersMatcher
import com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Pure JSON parser for the optional `getAnimatedArtwork(albumItem)` plugin hook result.
 * Enforces `http(s)://` URL safety, merges declarative `requestHeaders`, and degrades gracefully
 * to `null` when a plugin returns empty/unsupported data.
 */
internal object PluginAnimatedArtworkParser {

    fun parse(
        raw: JsonElement?,
        requestHeaders: List<PluginRequestHeaderRule>,
        userVariables: Map<String, String>,
        storageLookup: (String) -> String?,
    ): PluginAnimatedArtworkSpec? {
        if (raw == null || raw is JsonNull) return null
        return when (raw) {
            is JsonPrimitive -> {
                if (!raw.isString) return null
                val url = PluginPayloadCodec.normalizeHttpUrl(raw.contentOrNull) ?: return null
                PluginAnimatedArtworkSpec(
                    squareVideoUrl = url,
                    mimeType = PluginAnimatedArtworkSpec.inferMimeTypeFromUrl(url),
                    headers = resolveHeadersForUrl(url, emptyMap(), requestHeaders, userVariables, storageLookup),
                    sourceKind = AnimatedArtworkSourceKind.NATIVE_SERVER,
                )
            }
            is JsonObject -> {
                val squareUrl = PluginPayloadCodec.normalizeHttpUrl(
                    raw.str("squareVideoUrl")
                        ?: raw.str("squareUrl")
                        ?: raw.str("url")
                        ?: raw.str("uri"),
                )
                val tallUrl = PluginPayloadCodec.normalizeHttpUrl(
                    raw.str("tallVideoUrl")
                        ?: raw.str("tallUrl")
                        ?: raw.str("portraitVideoUrl"),
                )
                if (squareUrl == null && tallUrl == null) return null

                val primaryUrl = tallUrl ?: squareUrl ?: return null
                val previewUrl = PluginPayloadCodec.normalizeHttpUrl(
                    raw.str("previewFrameUrl") ?: raw.str("previewUrl") ?: raw.str("posterUrl"),
                )
                val explicitHeaders = PluginPayloadCodec.parseStringMap(raw["headers"] as? JsonObject)
                val mergedHeaders = resolveHeadersForUrl(
                    url = primaryUrl,
                    explicitHeaders = explicitHeaders,
                    requestHeaders = requestHeaders,
                    userVariables = userVariables,
                    storageLookup = storageLookup,
                )
                val aspectRatio = (raw["aspectRatio"] as? JsonPrimitive)
                    ?.doubleOrNull
                    ?.toFloat()
                    ?.takeIf {
                        it.isFinite() &&
                            it in PluginAnimatedArtworkSpec.MIN_ASPECT_RATIO..PluginAnimatedArtworkSpec.MAX_ASPECT_RATIO
                    }
                val mimeType = raw.str("mimeType")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: PluginAnimatedArtworkSpec.inferMimeTypeFromUrl(primaryUrl)
                val cacheControl = raw.str("cacheControl")?.trim()?.takeIf { it.isNotEmpty() }
                val sourceKind = AnimatedArtworkSourceKind.fromWireKey(raw.str("sourceKind"))
                    ?: AnimatedArtworkSourceKind.NATIVE_SERVER

                PluginAnimatedArtworkSpec(
                    squareVideoUrl = squareUrl,
                    tallVideoUrl = tallUrl,
                    aspectRatio = aspectRatio,
                    mimeType = mimeType,
                    headers = mergedHeaders,
                    previewFrameUrl = previewUrl,
                    cacheControl = cacheControl,
                    sourceKind = sourceKind,
                )
            }
            else -> null
        }
    }

    private fun resolveHeadersForUrl(
        url: String,
        explicitHeaders: Map<String, String>,
        requestHeaders: List<PluginRequestHeaderRule>,
        userVariables: Map<String, String>,
        storageLookup: (String) -> String?,
    ): Map<String, String> {
        val declarativeHeaders = PluginRequestHeadersMatcher.resolveHeaders(
            url = url,
            kind = PluginRequestHeaderKind.IMAGE,
            rules = requestHeaders,
            userVariables = userVariables,
            storageLookup = storageLookup,
        )
        if (explicitHeaders.isEmpty()) return declarativeHeaders
        return LinkedHashMap<String, String>(declarativeHeaders.size + explicitHeaders.size).apply {
            putAll(declarativeHeaders)
            putAll(explicitHeaders)
        }
    }
}
