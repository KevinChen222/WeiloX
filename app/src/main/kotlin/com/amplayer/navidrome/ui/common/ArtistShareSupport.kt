package com.amplayer.navidrome.ui.common

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.pluginruntime.adapter.PluginShareUrlExtractor
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.SourceRegistry

/**
 * Pure JVM artist share-link resolver supporting plugin `getShareLink(ARTIST)`, entity payload
 * share URLs, external artist URLs (e.g. `externalUrl` / `lastFmUrl`), and plain-text fallback.
 */
internal object ArtistShareSupport {

    fun formatArtistShareText(artistName: String): String = artistName.trim()

    suspend fun resolveArtistShareDecision(
        artist: Artist,
        externalUrl: String?,
        isOfflineMode: Boolean,
        sourceRegistry: SourceRegistry,
    ): ShareResolutionDecision {
        val serverId = artist.serverId
        if (serverId.isLocalFolderId || isOfflineMode) {
            return ShareResolutionDecision.FallbackToText(
                if (isOfflineMode && !serverId.isLocalFolderId) {
                    ShareResolutionDecision.FallbackReason.OFFLINE_MODE
                } else {
                    ShareResolutionDecision.FallbackReason.DIRECT_TEXT
                },
            )
        }

        if (serverId.isPluginId) {
            val caps = sourceRegistry.capabilitiesFor(serverId)
            if (caps?.supportsShareLink == true) {
                val hookResult = runSuspendCatching {
                    sourceRegistry.getShareLink(
                        serverId = serverId,
                        targetType = PluginShareTargetType.ARTIST,
                        targetId = artist.id,
                        targetPayloadJson = artist.sourcePayloadJson,
                    ).getOrNull()
                }.getOrNull()
                val validHookUrl = PluginShareUrlExtractor.normalizeValidHttpShareUrl(hookResult?.url)
                if (validHookUrl != null) {
                    return ShareResolutionDecision.ShareLink(
                        url = validHookUrl,
                        title = hookResult?.title ?: artist.name,
                        text = hookResult?.text,
                        createdOnServer = false,
                    )
                }
            }
            val payloadUrl = PluginShareUrlExtractor.extractShareUrl(artist.sourcePayloadJson)
            if (payloadUrl != null) {
                return ShareResolutionDecision.ShareLink(
                    url = payloadUrl,
                    title = artist.name,
                    text = null,
                    createdOnServer = false,
                )
            }
        }

        val validExternalUrl = PluginShareUrlExtractor.normalizeValidHttpShareUrl(externalUrl)
        if (validExternalUrl != null) {
            return ShareResolutionDecision.ShareLink(
                url = validExternalUrl,
                title = artist.name,
                text = null,
                createdOnServer = false,
            )
        }

        return ShareResolutionDecision.FallbackToText(ShareResolutionDecision.FallbackReason.DIRECT_TEXT)
    }
}
