package com.amplayer.navidrome.core.subsonic.network

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.PluginCoverArtUrlResolver
import com.amplayer.navidrome.core.network.ResolvedMediaUrl
import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.network.shareSubsonicRouteBudget
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer
import com.amplayer.navidrome.core.subsonic.auth.SubsonicAuthGenerator
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

internal class DefaultCoverArtUrlProvider(
    private val serverRepository: ServerRepository,
    private val endpointResolver: ServerEndpointResolver,
    private val certificateRegistry: TofuCertificateRegistry,
    private val sharedOkHttpClient: OkHttpClient? = null,
    private val artworkUrlResolver: ArtworkUrlResolver? = null,
) : CoverArtUrlProvider {

    override suspend fun buildCoverArtUrl(
        serverId: ServerId,
        coverArtId: String,
        sizePx: Int?,
    ): String? = buildCoverArtCandidates(serverId, coverArtId, sizePx).firstOrNull()?.url

    override suspend fun buildCoverArtCandidates(
        serverId: ServerId,
        coverArtId: String,
        sizePx: Int?,
    ): List<ResolvedMediaUrl> {
        if (coverArtId.isBlank()) return emptyList()
        if (serverId.isPluginId) {
            return PluginCoverArtUrlResolver.resolveCandidates(
                serverId = serverId,
                coverArtId = coverArtId,
                sizePx = sizePx,
                artworkUrlResolver = artworkUrlResolver,
            )
        }
        if (!serverId.isSubsonicServerId) return emptyList()
        return buildAuthenticatedEndpointCandidates(serverId, "getCoverArt") { urlBuilder ->
            urlBuilder.addQueryParameter("id", coverArtId)
            if (sizePx != null && sizePx > 0) {
                urlBuilder.addQueryParameter("size", sizePx.toString())
            }
        }
    }

    override suspend fun buildStreamUrl(
        serverId: ServerId,
        songId: String,
        transcodeProfile: TranscodeProfile,
        timeOffsetSec: Int?,
        estimateContentLength: Boolean,
    ): String? = buildStreamCandidates(
        serverId = serverId,
        songId = songId,
        transcodeProfile = transcodeProfile,
        timeOffsetSec = timeOffsetSec,
        estimateContentLength = estimateContentLength,
    ).firstOrNull()?.url

    override suspend fun buildStreamCandidates(
        serverId: ServerId,
        songId: String,
        transcodeProfile: TranscodeProfile,
        timeOffsetSec: Int?,
        estimateContentLength: Boolean,
    ): List<ResolvedMediaUrl> {
        if (!serverId.isSubsonicServerId || songId.isBlank()) return emptyList()
        return buildAuthenticatedEndpointCandidates(serverId, "stream") { urlBuilder ->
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
        }
    }

    override suspend fun buildDownloadUrl(
        serverId: ServerId,
        songId: String,
    ): String? = buildDownloadCandidates(serverId, songId).firstOrNull()?.url

    override suspend fun buildDownloadCandidates(
        serverId: ServerId,
        songId: String,
    ): List<ResolvedMediaUrl> {
        if (!serverId.isSubsonicServerId || songId.isBlank()) return emptyList()
        return buildAuthenticatedEndpointCandidates(serverId, "download") { urlBuilder ->
            urlBuilder.addQueryParameter("id", songId)
        }
    }

    override fun reportPlaybackEndpoint(serverId: ServerId, endpointId: String) {
        if (serverId.isLocalFolderId) return
        endpointResolver.recordPlaybackEndpoint(serverId, endpointId)
    }

    override fun reportEndpointSuccess(serverId: ServerId, endpointId: String, latencyMs: Long?) {
        if (serverId.isLocalFolderId) return
        endpointResolver.markEndpointSuccess(serverId, endpointId, latencyMs)
    }

    override fun reportEndpointFailure(serverId: ServerId, endpointId: String, throwable: Throwable) {
        if (serverId.isLocalFolderId) return
        val snapshot = SubsonicHttpExecutor.classifyProbeFailure(
            endpointId = endpointId,
            throwable = throwable,
            networkTypeLabel = endpointResolver.currentNetworkTypeLabel(),
        )
        endpointResolver.markEndpointFailure(
            serverId = serverId,
            endpointId = endpointId,
            status = snapshot.status,
            errorDetail = snapshot.errorDetail,
            untrustedCertFingerprint = snapshot.untrustedCertFingerprint,
            untrustedCertSubject = snapshot.untrustedCertSubject,
            untrustedCertIssuer = snapshot.untrustedCertIssuer,
        )
    }

    override fun isFailoverEligible(throwable: Throwable): Boolean =
        endpointResolver.isFailoverEligible(throwable)

    private suspend fun buildAuthenticatedEndpointCandidates(
        serverId: ServerId,
        endpoint: String,
        configureParams: (HttpUrl.Builder) -> Unit,
    ): List<ResolvedMediaUrl> {
        if (!serverId.isSubsonicServerId) return emptyList()
        val server = serverRepository.servers.first().firstOrNull { it.id == serverId } ?: return emptyList()
        if (!server.isSubsonic) return emptyList()
        val secret = serverRepository.getDecryptedSecret(serverId) ?: return emptyList()
        certificateRegistry.updateServer(server)
        sharedOkHttpClient?.shareSubsonicRouteBudget(server.resolvedEndpoints().map { it.url })

        val candidates = endpointResolver.orderedCandidateEndpoints(server)
        if (candidates.isEmpty()) return emptyList()

        return candidates.mapNotNull { resolved ->
            runSuspendCatching {
                val urlBuilder = SubsonicUrlNormalizer.buildEndpointUrl(
                    baseUrl = resolved.baseUrl,
                    endpoint = endpoint,
                    allowInsecureHttp = resolved.allowInsecureHttp,
                ).newBuilder()
                SubsonicAuthGenerator.buildAuthenticatedParams(
                    username = server.username,
                    secret = secret,
                    authMode = server.authMode,
                ).forEach { (key, value) ->
                    urlBuilder.addQueryParameter(key, value)
                }
                configureParams(urlBuilder)
                ResolvedMediaUrl(
                    endpointId = resolved.endpointId,
                    baseUrl = resolved.baseUrl,
                    url = urlBuilder.build().toString(),
                    routeMode = server.routeMode,
                )
            }.getOrNull()
        }
    }
}
