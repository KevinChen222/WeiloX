package com.amplayer.navidrome.core.playback.cache

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.network.NetworkRouteInfo
import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.budget.SourceTrafficPriority
import com.amplayer.navidrome.core.source.ResolvedStreamCandidate
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamNetworkType
import com.amplayer.navidrome.core.source.StreamTranscodeHint
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.IdentityHashMap
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import okhttp3.Call
import okhttp3.OkHttpClient

internal fun NetworkRouteInfo?.toStreamNetworkType(): StreamNetworkType = when (this?.type) {
    NetworkRouteInfo.TYPE_WIFI -> StreamNetworkType.WIFI
    NetworkRouteInfo.TYPE_CELLULAR -> StreamNetworkType.CELLULAR
    NetworkRouteInfo.TYPE_VPN -> StreamNetworkType.VPN
    NetworkRouteInfo.TYPE_ETHERNET -> StreamNetworkType.ETHERNET
    else -> StreamNetworkType.UNKNOWN
}

internal fun TranscodeProfile.toStreamTranscodeHint(): StreamTranscodeHint {
    val wireFormat = format.apiFormatParam.ifEmpty { "raw" }
    return StreamTranscodeHint(
        format = wireFormat,
        maxBitRateKbps = maxBitRateKbps.coerceAtLeast(0),
        isOriginalStream = isOriginalStream,
    )
}

internal fun ResolvedStreamMedia.allCandidates(): List<ResolvedStreamCandidate> {
    val primary = ResolvedStreamCandidate(
        uri = uri,
        endpointId = endpointId,
        headers = headers,
    )
    if (fallbackCandidates.isEmpty()) return listOf(primary)
    return buildList(1 + fallbackCandidates.size) {
        add(primary)
        fallbackCandidates.forEach { candidate ->
            if (candidate.uri.isNotBlank() && candidate.uri != primary.uri) {
                add(candidate)
            }
        }
    }
}

@UnstableApi
internal fun buildTaggedOkHttpDataSourceFactory(
    okHttpClient: OkHttpClient,
    priority: SourceTrafficPriority,
): DataSource.Factory = OkHttpDataSource.Factory(
    Call.Factory { request ->
        val tagged = request.newBuilder()
            .tag(SourceTrafficPriority::class.java, priority)
            .build()
        okHttpClient.newCall(tagged)
    },
)

@UnstableApi
internal fun isStreamFailoverEligible(error: Throwable): Boolean {
    if (error is InterruptedIOException && error !is SocketTimeoutException && Thread.currentThread().isInterrupted) {
        return false
    }
    if (containsCause(error) { it is SSLException }) return false
    val httpCode = extractInvalidHttpStatus(error)
    if (httpCode != null) {
        return httpCode in 502..504
    }
    return error is IOException
}

@UnstableApi
internal fun extractInvalidHttpStatus(root: Throwable): Int? {
    val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    val queue = ArrayDeque<Throwable>()
    if (visited.add(root)) queue.addLast(root)
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        if (current is HttpDataSource.InvalidResponseCodeException) {
            return current.responseCode
        }
        current.cause?.let { if (visited.add(it)) queue.addLast(it) }
        current.suppressed.forEach { if (visited.add(it)) queue.addLast(it) }
    }
    return null
}

internal fun extractEndpointProbeStatus(error: Throwable): EndpointProbeStatus =
    if (containsCause(error) { it is SSLException }) {
        EndpointProbeStatus.CERT_UNTRUSTED
    } else {
        EndpointProbeStatus.UNREACHABLE
    }

internal fun ServerId.isRemoteStreamSource(): Boolean = isPluginId

@UnstableApi
internal fun <T> attemptStreamCandidatesWithFailover(
    serverId: ServerId,
    songId: String,
    resolved: ResolvedStreamMedia,
    existingHeaders: Map<String, String>,
    reportEndpointMetrics: Boolean,
    endpointResolver: ServerEndpointResolver?,
    isReResolvable: (Throwable) -> Boolean,
    attemptOpen: (resolved: ResolvedStreamMedia, mergedHeaders: Map<String, String>) -> T,
): T {
    val candidates = resolved.allCandidates()
    var lastError: Throwable? = null
    for ((index, candidate) in candidates.withIndex()) {
        val candidateMedia = if (index == 0) {
            resolved
        } else {
            resolved.copy(
                uri = candidate.uri,
                endpointId = candidate.endpointId,
                headers = candidate.headers.ifEmpty { resolved.headers },
                fallbackCandidates = emptyList(),
            )
        }
        val startNs = System.nanoTime()
        try {
            val result = attemptOpen(
                candidateMedia,
                StreamResolvingDataSourceFactory.mergeHttpHeaders(existingHeaders, candidateMedia.headers),
            )
            recordStreamEndpointOutcome(serverId, candidate, reportEndpointMetrics, endpointResolver, startNs, null)
            return result
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            lastError = error
            if (isReResolvable(error)) throw error
            recordStreamEndpointOutcome(serverId, candidate, reportEndpointMetrics, endpointResolver, startNs, error)
            if (index >= candidates.lastIndex || !isStreamFailoverEligible(error)) throw error
        }
    }
    throw lastError ?: IOException("All stream candidates failed for song=$songId")
}

private fun recordStreamEndpointOutcome(
    serverId: ServerId,
    candidate: ResolvedStreamCandidate,
    reportEndpointMetrics: Boolean,
    endpointResolver: ServerEndpointResolver?,
    startNs: Long,
    error: Throwable?,
) {
    if (!reportEndpointMetrics) return
    val endpointId = candidate.endpointId?.takeIf { it.isNotBlank() } ?: return
    val resolver = endpointResolver ?: return
    if (error == null) {
        val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        resolver.recordPlaybackEndpoint(serverId, endpointId)
        resolver.markEndpointSuccess(serverId, endpointId, latencyMs)
    } else {
        resolver.markEndpointFailure(
            serverId = serverId,
            endpointId = endpointId,
            status = extractEndpointProbeStatus(error),
            errorDetail = error.message,
        )
    }
}

private fun containsCause(root: Throwable, predicate: (Throwable) -> Boolean): Boolean {
    val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    val queue = ArrayDeque<Throwable>()
    if (visited.add(root)) queue.addLast(root)
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        if (predicate(current)) return true
        current.cause?.let { if (visited.add(it)) queue.addLast(it) }
        current.suppressed.forEach { if (visited.add(it)) queue.addLast(it) }
    }
    return false
}
