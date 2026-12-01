package com.amplayer.navidrome.core.subsonic.network

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer
import com.amplayer.navidrome.core.subsonic.auth.SubsonicAuthGenerator
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl

internal class DefaultCoverArtUrlProvider(
    private val serverRepository: ServerRepository,
    private val endpointResolver: ServerEndpointResolver,
    private val certificateRegistry: TofuCertificateRegistry,
) : CoverArtUrlProvider {

    override suspend fun buildCoverArtUrl(
        serverId: ServerId,
        coverArtId: String,
        sizePx: Int?,
    ): String? {
        if (serverId.isLocalFolderId || coverArtId.isBlank()) return null
        val urlBuilder = buildAuthenticatedEndpointBuilder(serverId, "getCoverArt") ?: return null
        urlBuilder.addQueryParameter("id", coverArtId)
        if (sizePx != null && sizePx > 0) {
            urlBuilder.addQueryParameter("size", sizePx.toString())
        }
        return urlBuilder.build().toString()
    }

    override suspend fun buildStreamUrl(
        serverId: ServerId,
        songId: String,
        transcodeProfile: TranscodeProfile,
        timeOffsetSec: Int?,
        estimateContentLength: Boolean,
    ): String? {
        if (serverId.isLocalFolderId || songId.isBlank()) return null
        val urlBuilder = buildAuthenticatedEndpointBuilder(serverId, "stream") ?: return null
        urlBuilder.addQueryParameter("id", songId)

        if (transcodeProfile.isOriginalStream) {
            urlBuilder.addQueryParameter("format", "raw")
            urlBuilder.addQueryParameter("maxBitRate", "0")
        } else {
            val apiFormat = transcodeProfile.format.apiFormatParam
            if (apiFormat.isNotEmpty()) {
                urlBuilder.addQueryParameter("format", apiFormat)
            }
            if (transcodeProfile.maxBitRateKbps > 0) {
                urlBuilder.addQueryParameter("maxBitRate", transcodeProfile.maxBitRateKbps.toString())
            }
        }
        if (estimateContentLength) {
            urlBuilder.addQueryParameter("estimateContentLength", "true")
        }
        if (timeOffsetSec != null && timeOffsetSec > 0) {
            urlBuilder.addQueryParameter("timeOffset", timeOffsetSec.toString())
        }
        return urlBuilder.build().toString()
    }

    override suspend fun buildDownloadUrl(
        serverId: ServerId,
        songId: String,
    ): String? {
        if (serverId.isLocalFolderId || songId.isBlank()) return null
        val urlBuilder = buildAuthenticatedEndpointBuilder(serverId, "download") ?: return null
        urlBuilder.addQueryParameter("id", songId)
        return urlBuilder.build().toString()
    }

    private suspend fun buildAuthenticatedEndpointBuilder(
        serverId: ServerId,
        endpoint: String,
    ): HttpUrl.Builder? {
        if (serverId.isLocalFolderId) return null
        val server = serverRepository.servers.first().firstOrNull { it.id == serverId } ?: return null
        if (server.isLocalFolder) return null
        val secret = serverRepository.getDecryptedSecret(serverId) ?: return null
        certificateRegistry.updateServer(server)

        val baseUrl = endpointResolver.resolvePreferredBaseUrl(server)
        val urlBuilder = SubsonicUrlNormalizer.buildEndpointUrl(
            baseUrl = baseUrl,
            endpoint = endpoint,
            allowInsecureHttp = server.allowInsecureHttp,
        ).newBuilder()

        SubsonicAuthGenerator.buildAuthenticatedParams(
            username = server.username,
            secret = secret,
            authMode = server.authMode,
        ).forEach { (key, value) ->
            urlBuilder.addQueryParameter(key, value)
        }
        return urlBuilder
    }
}
