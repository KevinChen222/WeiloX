package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import java.io.IOException
import javax.net.ssl.SSLException

/**
 * An authenticated binary media URL paired with the resolved server endpoint metadata.
 */
data class ResolvedMediaUrl(
    val endpointId: String,
    val baseUrl: String,
    val url: String,
    val routeMode: EndpointRouteMode = EndpointRouteMode.AUTO,
    val headers: Map<String, String> = emptyMap(),
)

/**
 * Generates freshly authenticated URLs for Subsonic binary endpoints (`getCoverArt`, `stream`,
 * `download`) using the server's unified multi-endpoint routing policy (respecting `AUTO`,
 * `PREFER_PINNED`, `LOCK_PINNED`, per-endpoint HTTP policy, and reverse-proxy subpaths).
 */
interface CoverArtUrlProvider {
    suspend fun buildCoverArtUrl(
        serverId: ServerId,
        coverArtId: String,
        sizePx: Int? = null,
    ): String?

    suspend fun buildCoverArtCandidates(
        serverId: ServerId,
        coverArtId: String,
        sizePx: Int? = null,
    ): List<ResolvedMediaUrl> = buildCoverArtUrl(serverId, coverArtId, sizePx)?.let { url ->
        listOf(ResolvedMediaUrl(endpointId = ServerConfig.PRIMARY_ENDPOINT_ID, baseUrl = url, url = url))
    }.orEmpty()

    suspend fun buildStreamUrl(
        serverId: ServerId,
        songId: String,
        transcodeProfile: TranscodeProfile = TranscodeProfile.WiFiDefault,
        timeOffsetSec: Int? = null,
        estimateContentLength: Boolean = transcodeProfile.estimateContentLength,
    ): String?

    suspend fun buildStreamCandidates(
        serverId: ServerId,
        songId: String,
        transcodeProfile: TranscodeProfile = TranscodeProfile.WiFiDefault,
        timeOffsetSec: Int? = null,
        estimateContentLength: Boolean = transcodeProfile.estimateContentLength,
    ): List<ResolvedMediaUrl> = buildStreamUrl(
        serverId = serverId,
        songId = songId,
        transcodeProfile = transcodeProfile,
        timeOffsetSec = timeOffsetSec,
        estimateContentLength = estimateContentLength,
    )?.let { url ->
        listOf(ResolvedMediaUrl(endpointId = ServerConfig.PRIMARY_ENDPOINT_ID, baseUrl = url, url = url))
    }.orEmpty()

    suspend fun buildDownloadUrl(
        serverId: ServerId,
        songId: String,
    ): String? = null

    suspend fun buildDownloadCandidates(
        serverId: ServerId,
        songId: String,
    ): List<ResolvedMediaUrl> = buildDownloadUrl(serverId, songId)?.let { url ->
        listOf(ResolvedMediaUrl(endpointId = ServerConfig.PRIMARY_ENDPOINT_ID, baseUrl = url, url = url))
    }.orEmpty()

    fun reportPlaybackEndpoint(serverId: ServerId, endpointId: String) = Unit

    fun reportEndpointSuccess(serverId: ServerId, endpointId: String, latencyMs: Long? = null) = Unit

    fun reportEndpointFailure(serverId: ServerId, endpointId: String, throwable: Throwable) = Unit

    fun isFailoverEligible(throwable: Throwable): Boolean =
        throwable is IOException &&
            generateSequence<Throwable>(throwable) { it.cause }.none { it is SSLException }
}
