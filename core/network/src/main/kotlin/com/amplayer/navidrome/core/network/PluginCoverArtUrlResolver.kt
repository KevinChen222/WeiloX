package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Resolves `plugin:*` cover art URLs and custom headers via [ArtworkUrlResolver] or direct
 * HTTP(S) cover IDs, attaching the internal plugin server ID header for `@PluginOkHttpClient`
 * outbound guard enforcement.
 */
object PluginCoverArtUrlResolver {
    const val PLUGIN_ARTWORK_ENDPOINT_ID: String = "plugin-artwork"

    suspend fun resolveCandidates(
        serverId: ServerId,
        coverArtId: String,
        sizePx: Int?,
        artworkUrlResolver: ArtworkUrlResolver?,
    ): List<ResolvedMediaUrl> {
        val resolvedCandidates = artworkUrlResolver
            ?.takeIf { it.supports(serverId) }
            ?.resolveArtworkCandidates(serverId = serverId, coverArtId = coverArtId, sizePx = sizePx)
            .orEmpty()
        if (resolvedCandidates.isNotEmpty()) {
            val mapped = resolvedCandidates.mapIndexedNotNull { index, resolved ->
                val url = PluginCoverKeyNormalizer.substituteSizeTemplate(resolved.url.trim(), sizePx)
                if (!isSupportedPluginArtworkUrl(url)) return@mapIndexedNotNull null
                val epId = resolved.endpointId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: if (index == 0) PLUGIN_ARTWORK_ENDPOINT_ID else "$PLUGIN_ARTWORK_ENDPOINT_ID-$index"
                ResolvedMediaUrl(
                    endpointId = epId,
                    baseUrl = url,
                    url = url,
                    headers = PluginOutboundUrlGuard.attachInternalServerIdHeader(resolved.headers, serverId),
                )
            }
            return mapped
        }
        val directUrl = PluginCoverKeyNormalizer.substituteSizeTemplate(coverArtId.trim(), sizePx)
        if (isSupportedPluginArtworkUrl(directUrl)) {
            return listOf(
                ResolvedMediaUrl(
                    endpointId = PLUGIN_ARTWORK_ENDPOINT_ID,
                    baseUrl = directUrl,
                    url = directUrl,
                    headers = PluginOutboundUrlGuard.attachInternalServerIdHeader(emptyMap(), serverId),
                ),
            )
        }
        return emptyList()
    }

    private fun isSupportedPluginArtworkUrl(rawUrl: String): Boolean {
        val parsed = rawUrl.toHttpUrlOrNull() ?: return false
        return parsed.scheme.equals("https", ignoreCase = true) ||
            parsed.scheme.equals("http", ignoreCase = true)
    }
}
