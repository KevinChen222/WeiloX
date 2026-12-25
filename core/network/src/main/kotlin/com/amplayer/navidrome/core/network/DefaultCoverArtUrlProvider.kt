package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.network.tls.TofuExceptionUnwrappingInterceptor
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import java.net.URI
import javax.net.ssl.SSLException

/**
 * Pure-host [CoverArtUrlProvider] resolving `plugin:*` cover candidates via
 * [PluginCoverArtUrlResolver] and `local:*` sidecar image URIs while reporting endpoint
 * health telemetry back to [ServerEndpointResolver].
 */
class DefaultCoverArtUrlProvider(
    private val endpointResolver: ServerEndpointResolver,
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
        if (serverId.isLocalFolderId) {
            val localUri = resolveLocalImageUri(coverArtId) ?: return emptyList()
            return listOf(
                ResolvedMediaUrl(
                    endpointId = LOCAL_ARTWORK_ENDPOINT_ID,
                    baseUrl = localUri,
                    url = localUri,
                ),
            )
        }
        return emptyList()
    }

    override suspend fun buildStreamUrl(
        serverId: ServerId,
        songId: String,
        transcodeProfile: TranscodeProfile,
        timeOffsetSec: Int?,
        estimateContentLength: Boolean,
    ): String? = null

    override suspend fun buildStreamCandidates(
        serverId: ServerId,
        songId: String,
        transcodeProfile: TranscodeProfile,
        timeOffsetSec: Int?,
        estimateContentLength: Boolean,
    ): List<ResolvedMediaUrl> = emptyList()

    override suspend fun buildDownloadUrl(
        serverId: ServerId,
        songId: String,
    ): String? = null

    override suspend fun buildDownloadCandidates(
        serverId: ServerId,
        songId: String,
    ): List<ResolvedMediaUrl> = emptyList()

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
        val unwrapped = TofuExceptionUnwrappingInterceptor.unwrapTofuException(throwable) ?: throwable
        when (unwrapped) {
            is SelfSignedCertException -> endpointResolver.markEndpointFailure(
                serverId = serverId,
                endpointId = endpointId,
                status = EndpointProbeStatus.CERT_UNTRUSTED,
                errorDetail = unwrapped.message,
                untrustedCertFingerprint = unwrapped.sha256Fingerprint,
                untrustedCertSubject = unwrapped.subject,
                untrustedCertIssuer = unwrapped.issuer,
            )

            is CertificatePinMismatchException -> endpointResolver.markEndpointFailure(
                serverId = serverId,
                endpointId = endpointId,
                status = EndpointProbeStatus.CERT_UNTRUSTED,
                errorDetail = unwrapped.message,
                untrustedCertFingerprint = unwrapped.actualSha256Fingerprint,
                untrustedCertSubject = unwrapped.subject,
                untrustedCertIssuer = null,
            )

            else -> {
                val hasSsl = generateSequence<Throwable>(unwrapped) { it.cause }.any { it is SSLException }
                endpointResolver.markEndpointFailure(
                    serverId = serverId,
                    endpointId = endpointId,
                    status = if (hasSsl) EndpointProbeStatus.CERT_UNTRUSTED else EndpointProbeStatus.UNREACHABLE,
                    errorDetail = unwrapped.message ?: unwrapped.javaClass.simpleName,
                )
            }
        }
    }

    override fun isFailoverEligible(throwable: Throwable): Boolean =
        endpointResolver.isFailoverEligible(throwable)

    companion object {
        const val LOCAL_ARTWORK_ENDPOINT_ID: String = "local-artwork"
        private const val LOCAL_IMAGE_ART_PREFIX: String = "local-art:img:"

        internal fun resolveLocalImageUri(coverArtId: String): String? {
            val trimmed = coverArtId.trim()
            if (trimmed.isEmpty()) return null
            val candidate = when {
                trimmed.startsWith(LOCAL_IMAGE_ART_PREFIX) -> trimmed.removePrefix(LOCAL_IMAGE_ART_PREFIX).trim()
                trimmed.startsWith("content:", ignoreCase = true) ||
                    trimmed.startsWith("file:", ignoreCase = true) -> trimmed
                else -> return null
            }
            if (candidate.isEmpty()) return null
            return when {
                candidate.startsWith("content:", ignoreCase = true) ||
                    candidate.startsWith("file:", ignoreCase = true) -> candidate
                candidate.startsWith("/") -> runCatching {
                    URI("file", "", candidate, null).toASCIIString()
                }.getOrNull()
                else -> null
            }
        }
    }
}
