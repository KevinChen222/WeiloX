package com.amplayer.navidrome.core.playback.cache

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.ResolvedMediaUrl
import com.amplayer.navidrome.core.subsonic.network.SubsonicTraffic
import com.amplayer.navidrome.core.subsonic.network.newSubsonicCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.IdentityHashMap
import javax.net.ssl.SSLException

/**
 * Dynamically resolves logical `amplayer://stream` URIs into freshly authenticated Subsonic
 * `/rest/stream` URLs at open time (cache miss) across ordered server endpoints while sharing
 * the application-wide `@StreamingOkHttpClient` connection pool, 4-slot request budget, and
 * per-endpoint TOFU TLS routing.
 */
@UnstableApi
class SubsonicResolvingDataSourceFactory internal constructor(
    private val upstreamFactory: DataSource.Factory,
    private val coverArtUrlProvider: CoverArtUrlProvider,
) : DataSource.Factory {

    constructor(
        okHttpClient: OkHttpClient,
        coverArtUrlProvider: CoverArtUrlProvider,
    ) : this(
        upstreamFactory = OkHttpDataSource.Factory(
            Call.Factory { request ->
                okHttpClient.newSubsonicCall(
                    request.newBuilder()
                        .tag(SubsonicTraffic::class.java, SubsonicTraffic.PLAYBACK)
                        .build(),
                )
            },
        ),
        coverArtUrlProvider = coverArtUrlProvider,
    )

    override fun createDataSource(): DataSource = FailoverResolvingDataSource()

    internal fun <T> executeOpenWithFailover(
        request: PlaybackStreamRequest,
        candidates: List<ResolvedMediaUrl>,
        attemptOpen: (ResolvedMediaUrl) -> T,
    ): T {
        if (candidates.isEmpty()) {
            throw IOException(
                "Unable to resolve Subsonic stream URL for song=${request.songId} server=${request.serverId.value}",
            )
        }
        var lastError: Throwable? = null
        for ((index, candidate) in candidates.withIndex()) {
            val startNs = System.nanoTime()
            try {
                val result = attemptOpen(candidate)
                val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                coverArtUrlProvider.reportPlaybackEndpoint(request.serverId, candidate.endpointId)
                coverArtUrlProvider.reportEndpointSuccess(request.serverId, candidate.endpointId, latencyMs)
                return result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                if (e is InterruptedIOException && e !is SocketTimeoutException && Thread.currentThread().isInterrupted) {
                    throw e
                }
                coverArtUrlProvider.reportEndpointFailure(request.serverId, candidate.endpointId, e)
                val hasNext = index < candidates.lastIndex
                if (!canFailoverStream(e, candidate, hasNext)) {
                    throw e
                }
            }
        }
        throw lastError ?: IOException(
            "All Subsonic stream endpoints failed for song=${request.songId} server=${request.serverId.value}",
        )
    }

    private fun canFailoverStream(
        error: Throwable,
        candidate: ResolvedMediaUrl,
        hasNext: Boolean,
    ): Boolean {
        if (!hasNext) return false
        if (candidate.routeMode == EndpointRouteMode.LOCK_PINNED) return false
        if (containsSslFailure(error)) return false
        if (error is HttpDataSource.InvalidResponseCodeException) {
            return isRetryableHttpStatus(error.responseCode, error.headerFields)
        }
        return coverArtUrlProvider.isFailoverEligible(error)
    }

    internal companion object {
        fun isRetryableHttpStatus(
            responseCode: Int,
            headerFields: Map<String, List<String>> = emptyMap(),
        ): Boolean {
            val hasRetryAfter = headerFields.entries.any { (key, values) ->
                key.equals("Retry-After", ignoreCase = true) && values.any { it.isNotBlank() }
            }
            return !hasRetryAfter && responseCode in 502..504
        }
    }

    private fun containsSslFailure(root: Throwable): Boolean {
        val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        val queue = ArrayDeque<Throwable>()
        if (visited.add(root)) queue.addLast(root)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (current is SSLException) return true
            current.cause?.let { if (visited.add(it)) queue.addLast(it) }
            current.suppressed.forEach { if (visited.add(it)) queue.addLast(it) }
        }
        return false
    }

    private inner class FailoverResolvingDataSource : DataSource {
        private val transferListeners = ArrayList<TransferListener>(2)
        private var activeSource: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            transferListeners.add(transferListener)
            activeSource?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            close()
            val rawUri = dataSpec.uri.toString()
            val request = PlaybackStreamUri.decode(rawUri)
            if (request == null) {
                val source = newUpstreamSource()
                return try {
                    val length = source.open(dataSpec)
                    activeSource = source
                    length
                } catch (e: Throwable) {
                    runCatching { source.close() }
                    throw e
                }
            }

            val candidates = runBlocking {
                coverArtUrlProvider.buildStreamCandidates(
                    serverId = request.serverId,
                    songId = request.songId,
                    transcodeProfile = request.transcodeProfile,
                    timeOffsetSec = request.timeOffsetSec,
                    estimateContentLength = request.estimateContentLength,
                )
            }

            return executeOpenWithFailover(request, candidates) { candidate ->
                val attemptSpec = buildAttemptSpec(dataSpec, request, candidate.url)
                val source = newUpstreamSource()
                try {
                    val length = source.open(attemptSpec)
                    activeSource = source
                    length
                } catch (e: Throwable) {
                    runCatching { source.close() }
                    throw e
                }
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            activeSource?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

        override fun getUri(): Uri? = activeSource?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            activeSource?.responseHeaders.orEmpty()

        override fun close() {
            val current = activeSource ?: return
            activeSource = null
            current.close()
        }

        private fun newUpstreamSource(): DataSource = upstreamFactory.createDataSource().apply {
            for (listener in transferListeners) {
                addTransferListener(listener)
            }
        }

        private fun buildAttemptSpec(
            original: DataSpec,
            request: PlaybackStreamRequest,
            resolvedUrl: String,
        ): DataSpec {
            val builder = original.buildUpon().setUri(Uri.parse(resolvedUrl))
            if (request.isOffsetStream) {
                builder.setKey(null)
            } else if (original.key.isNullOrBlank()) {
                builder.setKey(request.cacheKey)
            }
            return builder.build()
        }
    }
}
