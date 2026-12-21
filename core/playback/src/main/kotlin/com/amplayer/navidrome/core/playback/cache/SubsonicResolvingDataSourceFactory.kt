package com.amplayer.navidrome.core.playback.cache

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.ResolvedMediaUrl
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicUrlNormalizer
import com.amplayer.navidrome.core.subsonic.auth.SubsonicAuthGenerator
import com.amplayer.navidrome.core.subsonic.network.SubsonicTraffic
import com.amplayer.navidrome.core.subsonic.network.newSubsonicCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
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
    private val serverRepository: ServerRepository? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val uriParser: (String) -> Uri = Uri::parse,
) : DataSource.Factory, Closeable {

    private data class CachedServerAuth(
        val server: ServerConfig,
        val secret: String,
    )

    private val serverAuthCache = ConcurrentHashMap<ServerId, CachedServerAuth>()
    private val refreshJobs = ConcurrentHashMap<ServerId, Job>()
    private val syncJob: Job? = serverRepository?.let { repo ->
        scope.launch {
            repo.servers.collectLatest { servers ->
                syncServerAuthCache(servers)
            }
        }
    }

    override fun close() {
        syncJob?.cancel()
        refreshJobs.values.forEach { it.cancel() }
        refreshJobs.clear()
    }

    constructor(
        okHttpClient: OkHttpClient,
        coverArtUrlProvider: CoverArtUrlProvider,
        serverRepository: ServerRepository? = null,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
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
        serverRepository = serverRepository,
        scope = scope,
    )

    override fun createDataSource(): DataSource = FailoverResolvingDataSource(
        dataSourceFactory = upstreamFactory,
        reportEndpointMetrics = true,
    )

    /**
     * Creates a [DataSource.Factory] sharing this factory's non-blocking auth cache and endpoint
     * ordering, tagged as [SubsonicTraffic.BACKGROUND] so speculative preloads never occupy the
     * reserved playback slot or report endpoint failures that could mark a server down.
     */
    fun createBackgroundPreloadFactory(
        okHttpClient: OkHttpClient,
    ): DataSource.Factory = createCustomFactory(
        customUpstreamFactory = OkHttpDataSource.Factory(
            Call.Factory { request ->
                okHttpClient.newSubsonicCall(
                    request.newBuilder()
                        .tag(SubsonicTraffic::class.java, SubsonicTraffic.BACKGROUND)
                        .build(),
                )
            },
        ),
        reportEndpointMetrics = false,
    )

    internal fun createCustomFactory(
        customUpstreamFactory: DataSource.Factory,
        reportEndpointMetrics: Boolean = false,
    ): DataSource.Factory = DataSource.Factory {
        FailoverResolvingDataSource(
            dataSourceFactory = customUpstreamFactory,
            reportEndpointMetrics = reportEndpointMetrics,
        )
    }

    private suspend fun syncServerAuthCache(servers: List<ServerConfig>) {
        val repo = serverRepository ?: return
        val remoteServers = servers.filter { it.isSubsonic && it.id.isSubsonicServerId }
        val activeIds = remoteServers.mapTo(HashSet(remoteServers.size)) { it.id }
        serverAuthCache.keys.removeIf { it !in activeIds }
        for (server in remoteServers) {
            val secret = runSuspendCatching { repo.getDecryptedSecret(server.id) }.getOrNull()
            if (!secret.isNullOrBlank()) {
                serverAuthCache[server.id] = CachedServerAuth(server = server, secret = secret)
            } else {
                serverAuthCache.remove(server.id)
            }
        }
    }

    private fun triggerBackgroundRefresh(serverId: ServerId) {
        val repo = serverRepository ?: return
        if (!serverId.isSubsonicServerId) return
        if (refreshJobs[serverId]?.isActive == true) return
        val job = scope.launch {
            val server = runSuspendCatching {
                repo.servers.first().firstOrNull { it.id == serverId && it.isSubsonic }
            }.getOrNull()
            if (server == null) {
                serverAuthCache.remove(serverId)
                return@launch
            }
            val secret = runSuspendCatching { repo.getDecryptedSecret(serverId) }.getOrNull()
            if (!secret.isNullOrBlank()) {
                serverAuthCache[serverId] = CachedServerAuth(server = server, secret = secret)
            } else {
                serverAuthCache.remove(serverId)
            }
        }
        refreshJobs[serverId] = job
        job.invokeOnCompletion { refreshJobs.remove(serverId, job) }
    }

    internal fun resolveCandidatesNonBlocking(request: PlaybackStreamRequest): List<ResolvedMediaUrl> {
        if (!request.serverId.isSubsonicServerId || request.songId.isBlank()) return emptyList()
        val cached = serverAuthCache[request.serverId]
        if (cached == null) {
            triggerBackgroundRefresh(request.serverId)
            return emptyList()
        }
        val server = cached.server
        if (!server.isSubsonic) return emptyList()
        val runtimeState = serverRepository?.routeRuntimeStates?.value?.get(request.serverId)
        val orderedEndpoints = orderCandidateEndpoints(server, runtimeState)
        if (orderedEndpoints.isEmpty()) return emptyList()

        return orderedEndpoints.mapNotNull { endpoint ->
            runCatching {
                val urlBuilder = SubsonicUrlNormalizer.buildEndpointUrl(
                    baseUrl = endpoint.url,
                    endpoint = "stream",
                    allowInsecureHttp = endpoint.allowInsecureHttp,
                ).newBuilder()
                SubsonicAuthGenerator.buildAuthenticatedParams(
                    username = server.username,
                    secret = cached.secret,
                    authMode = server.authMode,
                ).forEach { (key, value) ->
                    urlBuilder.addQueryParameter(key, value)
                }
                urlBuilder.addQueryParameter("id", request.songId)
                if (request.transcodeProfile.isOriginalStream) {
                    urlBuilder.addQueryParameter("format", "raw")
                    urlBuilder.addQueryParameter("maxBitRate", "0")
                } else {
                    val apiFormat = request.transcodeProfile.format.apiFormatParam
                    if (apiFormat.isNotEmpty()) {
                        urlBuilder.addQueryParameter("format", apiFormat)
                    }
                    if (request.transcodeProfile.maxBitRateKbps > 0) {
                        urlBuilder.addQueryParameter("maxBitRate", request.transcodeProfile.maxBitRateKbps.toString())
                    }
                }
                if (request.estimateContentLength) {
                    urlBuilder.addQueryParameter("estimateContentLength", "true")
                }
                val offset = request.timeOffsetSec
                if (offset != null && offset > 0) {
                    urlBuilder.addQueryParameter("timeOffset", offset.toString())
                }
                ResolvedMediaUrl(
                    endpointId = endpoint.id,
                    baseUrl = endpoint.url,
                    url = urlBuilder.build().toString(),
                    routeMode = server.routeMode,
                )
            }.getOrNull()
        }
    }

    private fun orderCandidateEndpoints(
        server: ServerConfig,
        runtimeState: ServerRouteRuntimeState?,
    ): List<ServerEndpoint> {
        val enabled = server.resolvedEndpoints().filter { it.enabled }
        if (enabled.isEmpty()) return emptyList()
        return when (server.routeMode) {
            EndpointRouteMode.LOCK_PINNED -> {
                val targetId = server.preferredEndpointId ?: enabled.first().id
                enabled.firstOrNull { it.id == targetId }?.let(::listOf).orEmpty()
            }
            EndpointRouteMode.PREFER_PINNED -> {
                val preferred = enabled.firstOrNull { it.id == server.preferredEndpointId }
                val baseOrder = if (preferred != null) {
                    listOf(preferred) + enabled.filterNot { it.id == preferred.id }
                } else {
                    enabled
                }
                promoteActiveEndpoint(baseOrder, runtimeState?.activeEndpointId)
            }
            EndpointRouteMode.AUTO -> {
                promoteActiveEndpoint(enabled, runtimeState?.activeEndpointId)
            }
        }
    }

    private fun promoteActiveEndpoint(
        endpoints: List<ServerEndpoint>,
        activeEndpointId: String?,
    ): List<ServerEndpoint> {
        if (activeEndpointId.isNullOrBlank()) return endpoints
        val active = endpoints.firstOrNull { it.id == activeEndpointId } ?: return endpoints
        return if (endpoints.firstOrNull()?.id == active.id) {
            endpoints
        } else {
            listOf(active) + endpoints.filterNot { it.id == active.id }
        }
    }

    internal fun <T> executeOpenWithFailover(
        request: PlaybackStreamRequest,
        candidates: List<ResolvedMediaUrl>,
        reportEndpointMetrics: Boolean = true,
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
                if (reportEndpointMetrics) {
                    val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                    coverArtUrlProvider.reportPlaybackEndpoint(request.serverId, candidate.endpointId)
                    coverArtUrlProvider.reportEndpointSuccess(request.serverId, candidate.endpointId, latencyMs)
                }
                return result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                if (e is InterruptedIOException && e !is SocketTimeoutException && Thread.currentThread().isInterrupted) {
                    throw e
                }
                if (e is HttpDataSource.InvalidResponseCodeException &&
                    (e.responseCode == 401 || e.responseCode == 403)
                ) {
                    triggerBackgroundRefresh(request.serverId)
                }
                if (reportEndpointMetrics) {
                    coverArtUrlProvider.reportEndpointFailure(request.serverId, candidate.endpointId, e)
                }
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

    private inner class FailoverResolvingDataSource(
        private val dataSourceFactory: DataSource.Factory,
        private val reportEndpointMetrics: Boolean,
    ) : DataSource {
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

            val candidates = resolveCandidatesNonBlocking(request)

            return executeOpenWithFailover(
                request = request,
                candidates = candidates,
                reportEndpointMetrics = reportEndpointMetrics,
            ) { candidate ->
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

        private fun newUpstreamSource(): DataSource = dataSourceFactory.createDataSource().apply {
            for (listener in transferListeners) {
                addTransferListener(listener)
            }
        }

        private fun buildAttemptSpec(
            original: DataSpec,
            request: PlaybackStreamRequest,
            resolvedUrl: String,
        ): DataSpec {
            val builder = original.buildUpon().setUri(uriParser(resolvedUrl))
            if (request.isOffsetStream) {
                builder.setKey(null)
            } else if (original.key.isNullOrBlank()) {
                builder.setKey(request.cacheKey)
            }
            return builder.build()
        }
    }
}
