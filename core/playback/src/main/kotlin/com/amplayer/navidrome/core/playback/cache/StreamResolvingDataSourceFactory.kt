package com.amplayer.navidrome.core.playback.cache

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.budget.SourceTrafficPriority
import com.amplayer.navidrome.core.playback.stream.sabr.SabrErrorKind
import com.amplayer.navidrome.core.playback.stream.sabr.SabrSessionController
import com.amplayer.navidrome.core.playback.stream.sabr.SabrSessionException
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SabrResolutionHints
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamMediaFormat
import com.amplayer.navidrome.core.source.StreamNetworkType
import com.amplayer.navidrome.core.source.StreamPurpose
import com.amplayer.navidrome.core.source.StreamResolutionHints
import com.amplayer.navidrome.core.source.StreamUrlResolver
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient

/**
 * Unified [DataSource.Factory] for logical `amplayer://stream` URIs:
 * resolves all remote sources via `:core:source`'s [StreamUrlResolver] with short-TTL caching,
 * `StreamResolutionHints`, multi-candidate endpoint failover, single re-resolution on HTTP
 * 403/410, custom header propagation, and `PerSourceTrafficBudget` priority tagging.
 */
@UnstableApi
class StreamResolvingDataSourceFactory internal constructor(
    private val pluginUpstreamFactory: DataSource.Factory,
    private val streamUrlResolver: StreamUrlResolver? = null,
    private val sourceCapabilitiesLookup: (ServerId) -> SourceCapabilities? = { null },
    songLookup: suspend (ServerId, String) -> Song? = { _, _ -> null },
    nowMs: () -> Long = { System.currentTimeMillis() },
    defaultShortTtlMs: Long = DEFAULT_SHORT_TTL_MS,
    maxShortTtlMs: Long = MAX_SHORT_TTL_MS,
    noStoreUrlHandoffTtlMs: Long = DEFAULT_NO_STORE_URL_HANDOFF_TTL_MS,
    private val resolveTimeoutMs: Long = DEFAULT_RESOLVE_TIMEOUT_MS,
    private val uriParser: (String) -> Uri = Uri::parse,
    private val adaptivePrefetchCache: InMemoryAdaptivePrefetchCache? = null,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    private val endpointResolver: ServerEndpointResolver? = null,
    private val networkTypeProvider: () -> StreamNetworkType = {
        endpointResolver?.currentNetworkTypeInfo().toStreamNetworkType()
    },
) : DataSource.Factory, Closeable {

    constructor(
        pluginOkHttpClient: OkHttpClient,
        streamUrlResolver: StreamUrlResolver? = null,
        sourceCapabilitiesLookup: (ServerId) -> SourceCapabilities? = { null },
        songLookup: suspend (ServerId, String) -> Song? = { _, _ -> null },
        adaptivePrefetchCache: InMemoryAdaptivePrefetchCache? = null,
        diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
        endpointResolver: ServerEndpointResolver? = null,
    ) : this(
        pluginUpstreamFactory = buildTaggedOkHttpDataSourceFactory(
            okHttpClient = pluginOkHttpClient,
            priority = SourceTrafficPriority.PLAYBACK,
        ),
        streamUrlResolver = streamUrlResolver,
        sourceCapabilitiesLookup = sourceCapabilitiesLookup,
        songLookup = songLookup,
        adaptivePrefetchCache = adaptivePrefetchCache,
        diagnosticLogger = diagnosticLogger,
        endpointResolver = endpointResolver,
    )

    private val resolutionCache = PluginStreamResolutionCache(
        songLookup = songLookup,
        nowMs = nowMs,
        defaultShortTtlMs = defaultShortTtlMs,
        maxShortTtlMs = maxShortTtlMs,
        noStoreUrlHandoffTtlMs = noStoreUrlHandoffTtlMs,
    )

    private data class PendingCompatibleFallback(
        val excludeCodecs: List<String>,
        val qualityOverride: AudioQualityTier? = null,
    )

    private val pendingForceRefreshKeys = ConcurrentHashMap.newKeySet<Pair<ServerId, String>>()
    private val pendingCompatibleFallbacks = ConcurrentHashMap<Pair<ServerId, String>, PendingCompatibleFallback>()
    private val chunkedRangeUnsupportedLock = Any()
    private val chunkedRangeUnsupportedUris = object : LinkedHashMap<String, Boolean>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > MAX_CHUNKED_UNSUPPORTED_URIS
    }

    /** Records a plugin [Song] in a bounded hot map before Media3 opens `amplayer://stream`. */
    fun registerSong(song: Song) = resolutionCache.registerSong(song)

    /** Invalidates cached short-TTL stream URLs for [serverId], or all sources if `null`. */
    fun invalidateCachedStreams(serverId: ServerId? = null) {
        if (serverId == null) {
            pendingForceRefreshKeys.clear()
            pendingCompatibleFallbacks.clear()
        } else {
            pendingForceRefreshKeys.removeIf { it.first == serverId }
            pendingCompatibleFallbacks.keys.removeIf { it.first == serverId }
        }
        adaptivePrefetchCache?.invalidateServer(serverId)
        val invalidatedPairs = resolutionCache.invalidateServer(serverId)
        val resolver = streamUrlResolver ?: return
        invalidatedPairs.forEach { (sid, songId) ->
            resolver.invalidateCachedStream(sid, songId)
        }
    }

    fun invalidateCachedStream(serverId: ServerId, songId: String) {
        val key = serverId to songId
        pendingForceRefreshKeys.remove(key)
        pendingCompatibleFallbacks.remove(key)
        adaptivePrefetchCache?.invalidateSong(serverId, songId)
        resolutionCache.invalidateSong(serverId, songId)
        streamUrlResolver?.invalidateCachedStream(serverId, songId)
    }

    /** Forces the next [resolvePluginStream] call for `(serverId, songId)` to bypass caches. */
    fun requestForceRefreshNext(serverId: ServerId, songId: String) {
        if (!serverId.isPluginId || songId.isBlank()) return
        val key = serverId to songId
        pendingCompatibleFallbacks.remove(key)
        adaptivePrefetchCache?.invalidateSong(serverId, songId)
        resolutionCache.invalidateSong(serverId, songId)
        streamUrlResolver?.invalidateCachedStream(serverId, songId)
        pendingForceRefreshKeys.add(key)
    }

    /** Schedules a one-shot compatible-audio resolution hint for the next stream resolve. */
    fun requestCompatibleFallbackNext(
        serverId: ServerId,
        songId: String,
        excludeCodecs: List<String>,
        qualityOverride: AudioQualityTier? = null,
    ) {
        if (!serverId.isPluginId || songId.isBlank()) return
        val key = serverId to songId
        val normalizedExclusions = excludeCodecs
            .asSequence()
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        pendingForceRefreshKeys.remove(key)
        adaptivePrefetchCache?.invalidateSong(serverId, songId)
        resolutionCache.invalidateSong(serverId, songId)
        streamUrlResolver?.invalidateCachedStream(serverId, songId)
        pendingCompatibleFallbacks[key] = PendingCompatibleFallback(
            excludeCodecs = normalizedExclusions,
            qualityOverride = qualityOverride,
        )
    }

    /** Retains a pre-warmed adaptive/DRM [ResolvedStreamMedia] strictly in RAM. */
    fun retainPrewarmedAdaptiveStream(request: PlaybackStreamRequest, media: ResolvedStreamMedia) {
        if (!request.serverId.isPluginId || request.songId.isBlank()) return
        resolutionCache.recordPrewarmedAdaptiveResolution(request, media)
    }

    internal fun peekFreshPluginStream(request: PlaybackStreamRequest): ResolvedStreamMedia? {
        if (!request.serverId.isPluginId || request.songId.isBlank()) return null
        return resolutionCache.peekFreshStream(request)
    }

    /** Returns non-sensitive audio telemetry from the last stream resolution for [request]. */
    fun peekResolvedStreamTelemetry(request: PlaybackStreamRequest): ResolvedPluginStreamTelemetry? {
        if (!request.serverId.isPluginId || request.songId.isBlank()) return null
        return resolutionCache.peekTelemetry(request)
    }

    override fun close() {
        pendingForceRefreshKeys.clear()
        pendingCompatibleFallbacks.clear()
        synchronized(chunkedRangeUnsupportedLock) {
            chunkedRangeUnsupportedUris.clear()
        }
        adaptivePrefetchCache?.clear()
        resolutionCache.clear()
    }

    override fun createDataSource(): DataSource = CompositeResolvingDataSource(
        upstreamDataSourceFactory = pluginUpstreamFactory,
        reportEndpointMetrics = true,
    )

    /**
     * Creates a background preload [DataSource.Factory] tagged with
     * [SourceTrafficPriority.BACKGROUND] and without endpoint health reporting so speculative
     * preloads never starve active playback or mark healthy endpoints down.
     */
    fun createBackgroundPreloadFactory(okHttpClient: OkHttpClient): DataSource.Factory {
        val backgroundUpstream = buildTaggedOkHttpDataSourceFactory(
            okHttpClient = okHttpClient,
            priority = SourceTrafficPriority.BACKGROUND,
        )
        return DataSource.Factory {
            CompositeResolvingDataSource(
                upstreamDataSourceFactory = backgroundUpstream,
                reportEndpointMetrics = false,
            )
        }
    }

    /** Non-blocking check to bypass `SimpleCache` for non-cacheable or delegated DRM sources. */
    fun shouldBypassStreamCache(request: PlaybackStreamRequest): Boolean {
        if (!request.serverId.isPluginId) return false
        val capabilities = sourceCapabilitiesLookup(request.serverId)
        if (capabilities == null || !capabilities.supportsStreamCache || capabilities.isDelegatedDrm) {
            return true
        }
        return resolutionCache.hasCacheBypassingStream(request)
    }

    internal data class ResolvedPluginStreamOutcome(
        val media: ResolvedStreamMedia,
        val effectiveQualityTier: AudioQualityTier,
        val excludeCodecs: List<String> = emptyList(),
        val preferCompatibleAudio: Boolean = false,
    )

    suspend fun resolvePluginStream(
        request: PlaybackStreamRequest,
        forceRefresh: Boolean = false,
    ): ResolvedStreamMedia? = resolvePluginStreamWithContext(
        request = request,
        forceRefresh = forceRefresh,
        sabrHints = null,
    )?.media

    internal suspend fun resolvePluginStreamWithContext(
        request: PlaybackStreamRequest,
        forceRefresh: Boolean = false,
        sabrHints: SabrResolutionHints? = null,
    ): ResolvedPluginStreamOutcome? {
        if (!request.serverId.isPluginId || request.songId.isBlank()) return null

        val key = request.serverId to request.songId
        val isSabrReload = sabrHints?.isReloadRequest == true
        val pendingFallback = if (isSabrReload) null else pendingCompatibleFallbacks.remove(key)
        val consumedPendingRefresh = if (isSabrReload) false else pendingForceRefreshKeys.remove(key)
        val effectiveForceRefresh = forceRefresh || isSabrReload || consumedPendingRefresh || pendingFallback != null
        val effectiveQuality = pendingFallback?.qualityOverride ?: request.effectiveQualityTier
        val effectiveExcludeCodecs = pendingFallback?.excludeCodecs.orEmpty()
        val effectivePreferCompatible = pendingFallback != null

        if (!effectiveForceRefresh) {
            resolutionCache.peekFreshStream(request)?.let { cached ->
                if (!cached.isSabr) {
                    return ResolvedPluginStreamOutcome(
                        media = cached,
                        effectiveQualityTier = effectiveQuality,
                        excludeCodecs = effectiveExcludeCodecs,
                        preferCompatibleAudio = effectivePreferCompatible,
                    )
                }
            }
        } else {
            resolutionCache.removeStream(request)
        }

        val resolver = streamUrlResolver?.takeIf { it.supports(request.serverId) } ?: return null
        val song = resolutionCache.resolveSong(request.serverId, request.songId)
        val hints = StreamResolutionHints(
            forceRefresh = effectiveForceRefresh,
            excludeCodecs = effectiveExcludeCodecs,
            preferCompatibleAudio = effectivePreferCompatible,
            sabr = sabrHints,
            purpose = StreamPurpose.PLAY,
            networkType = networkTypeProvider(),
            transcodeProfile = request.transcodeProfile.toStreamTranscodeHint(),
            timeOffsetSec = request.timeOffsetSec,
            estimateContentLength = request.estimateContentLength,
        )
        val resolved = resolver.resolveStream(
            song = song,
            qualityTier = effectiveQuality,
            hints = hints,
        ) ?: return null

        resolutionCache.recordResolution(request, resolved)
        return ResolvedPluginStreamOutcome(
            media = resolved,
            effectiveQualityTier = effectiveQuality,
            excludeCodecs = effectiveExcludeCodecs,
            preferCompatibleAudio = effectivePreferCompatible,
        )
    }

    internal fun resolvePluginStreamBlocking(
        request: PlaybackStreamRequest,
        forceRefresh: Boolean = false,
    ): ResolvedStreamMedia? = try {
        runBlocking {
            withTimeout(resolveTimeoutMs) {
                resolvePluginStream(request = request, forceRefresh = forceRefresh)
            }
        }
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException(
            "Interrupted while resolving stream for server=${request.serverId.value}",
        ).apply { initCause(interrupted) }
    } catch (timeout: TimeoutCancellationException) {
        diagnosticLogger.log(
            level = PluginLogLevel.ERROR,
            category = PluginLogCategory.STREAM,
            pluginId = request.serverId.pluginIdOrNull,
            event = "stream_resolve_timeout",
            message = "Timed out resolving plugin stream for song=${request.songId} (${resolveTimeoutMs}ms)",
        )
        throw IOException(
            "Timed out resolving stream for server=${request.serverId.value}",
            timeout,
        )
    } catch (cancel: CancellationException) {
        throw InterruptedIOException(
            "Canceled while resolving stream for server=${request.serverId.value}",
        ).apply { initCause(cancel) }
    }

    internal fun resolveAllowsDiskCacheBlocking(request: PlaybackStreamRequest): Boolean {
        if (!request.serverId.isPluginId) return true
        if (shouldBypassStreamCache(request)) return false
        val resolved = resolvePluginStreamBlocking(request, forceRefresh = false) ?: return false
        return resolved.allowAudioByteCache &&
            resolved.drm == null &&
            resolved.effectiveStreamFormat == StreamMediaFormat.PROGRESSIVE
    }

    internal fun <T> executePluginOpenWithReResolve(
        request: PlaybackStreamRequest,
        existingHeaders: Map<String, String> = emptyMap(),
        reportEndpointMetrics: Boolean = true,
        attemptOpen: (resolved: ResolvedStreamMedia, mergedHeaders: Map<String, String>) -> T,
    ): T {
        val initial = resolvePluginStreamBlocking(request, forceRefresh = false)
            ?: throw IOException(
                "Unable to resolve stream for song=${request.songId} server=${request.serverId.value}",
            )

        return try {
            attemptStreamCandidatesWithFailover(
                serverId = request.serverId,
                songId = request.songId,
                resolved = initial,
                existingHeaders = existingHeaders,
                reportEndpointMetrics = reportEndpointMetrics,
                endpointResolver = endpointResolver,
                isReResolvable = { extractReResolvableHttpStatus(it) != null },
                attemptOpen = attemptOpen,
            )
        } catch (error: Throwable) {
            val statusCode = extractReResolvableHttpStatus(error) ?: throw error
            val pluginId = request.serverId.pluginIdOrNull
            diagnosticLogger.log(
                level = PluginLogLevel.WARN,
                category = PluginLogCategory.PLAYBACK,
                pluginId = pluginId,
                event = "stream_reresolve_retry",
                message = "Stream open returned HTTP $statusCode for song=${request.songId}; forcing single re-resolve",
            )
            resolutionCache.removeStream(request)
            streamUrlResolver?.invalidateCachedStream(request.serverId, request.songId)

            val refreshed = try {
                resolvePluginStreamBlocking(request, forceRefresh = true)
            } catch (refreshErr: Throwable) {
                diagnosticLogger.log(
                    level = PluginLogLevel.ERROR,
                    category = PluginLogCategory.PLAYBACK,
                    pluginId = pluginId,
                    event = "stream_reresolve_failed",
                    message = "Forced re-resolve failed for song=${request.songId}: ${refreshErr.javaClass.simpleName}: ${refreshErr.message.orEmpty()}",
                )
                null
            } ?: throw error

            attemptStreamCandidatesWithFailover(
                serverId = request.serverId,
                songId = request.songId,
                resolved = refreshed,
                existingHeaders = existingHeaders,
                reportEndpointMetrics = reportEndpointMetrics,
                endpointResolver = endpointResolver,
                isReResolvable = { extractReResolvableHttpStatus(it) != null },
                attemptOpen = attemptOpen,
            )
        }
    }

    private inner class CompositeResolvingDataSource(
        private val upstreamDataSourceFactory: DataSource.Factory,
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
            val request = PlaybackStreamUri.decode(dataSpec.uri.toString())
            if (request == null || !request.serverId.isPluginId) {
                if (request != null) {
                    throw IOException("Unsupported non-plugin stream source: server=${request.serverId.value}")
                }
                return openDelegate(upstreamDataSourceFactory, dataSpec)
            }
            return executePluginOpenWithReResolve(
                request = request,
                existingHeaders = dataSpec.httpRequestHeaders,
                reportEndpointMetrics = reportEndpointMetrics,
            ) { resolved, mergedHeaders ->
                if (resolved.isSabr) {
                    throw SabrSessionException(
                        kind = SabrErrorKind.INVALID_CONFIG,
                        correlationId = SabrSessionController.newCorrelationId(),
                        stage = "progressive_guard",
                        detail = "SABR streams must not be routed through progressive DataSource",
                    )
                }
                val attemptSpec = buildPluginAttemptSpec(dataSpec, request, resolved, mergedHeaders)
                val targetFactory = selectPluginDataSourceFactory(resolved)
                openDelegate(targetFactory, attemptSpec)
            }
        }

        private fun selectPluginDataSourceFactory(resolved: ResolvedStreamMedia): DataSource.Factory {
            val useChunkedRange = resolved.effectivePreferChunkedRange &&
                isHttpOrHttpsUrl(resolved.uri) &&
                !isChunkedRangeKnownUnsupported(resolved.uri)
            if (!useChunkedRange) return upstreamDataSourceFactory
            val chunkBytes = resolved.effectiveChunkSizeBytes
            return DataSource.Factory {
                ChunkedRangeDataSource(
                    delegateFactory = upstreamDataSourceFactory,
                    chunkSizeBytes = chunkBytes,
                    onChunkingUnsupported = { markChunkedRangeUnsupported(resolved.uri) },
                )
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

        private fun openDelegate(factory: DataSource.Factory, spec: DataSpec): Long {
            val source = factory.createDataSource().apply {
                transferListeners.forEach(::addTransferListener)
            }
            return try {
                val length = source.open(spec)
                activeSource = source
                length
            } catch (e: Throwable) {
                runCatching { source.close() }
                throw e
            }
        }

        private fun buildPluginAttemptSpec(
            original: DataSpec,
            request: PlaybackStreamRequest,
            resolved: ResolvedStreamMedia,
            mergedHeaders: Map<String, String>,
        ): DataSpec {
            val requestHeaders = PluginOutboundUrlGuard.attachInternalServerIdHeader(mergedHeaders, request.serverId)
            val builder = original.buildUpon()
                .setUri(uriParser(resolved.uri))
                .setHttpRequestHeaders(requestHeaders)
            if (request.isOffsetStream || !resolved.allowAudioByteCache) {
                builder.setKey(null)
            } else if (original.key.isNullOrBlank()) {
                builder.setKey(request.cacheKey)
            }
            return builder.build()
        }
    }

    private fun isChunkedRangeKnownUnsupported(rawUri: String): Boolean =
        synchronized(chunkedRangeUnsupportedLock) { chunkedRangeUnsupportedUris.containsKey(rawUri) }

    private fun markChunkedRangeUnsupported(rawUri: String) {
        synchronized(chunkedRangeUnsupportedLock) {
            chunkedRangeUnsupportedUris[rawUri] = true
        }
    }

    companion object {
        const val DEFAULT_SHORT_TTL_MS: Long = 2 * 60_000L
        const val MAX_SHORT_TTL_MS: Long = 15 * 60_000L
        const val DEFAULT_NO_STORE_URL_HANDOFF_TTL_MS: Long = 30_000L
        const val DEFAULT_RESOLVE_TIMEOUT_MS: Long = 20_000L
        private const val MAX_CHUNKED_UNSUPPORTED_URIS: Int = 64

        private fun isHttpOrHttpsUrl(rawUri: String): Boolean =
            rawUri.startsWith("http://", ignoreCase = true) ||
                rawUri.startsWith("https://", ignoreCase = true)

        internal fun mergeHttpHeaders(
            existingHeaders: Map<String, String>,
            resolvedHeaders: Map<String, String>,
        ): Map<String, String> {
            if (existingHeaders.isEmpty() && resolvedHeaders.isEmpty()) return emptyMap()
            val merged = LinkedHashMap<String, String>(existingHeaders.size + resolvedHeaders.size)
            existingHeaders.forEach { (key, value) -> if (key.isNotBlank()) merged[key] = value }
            resolvedHeaders.forEach { (key, value) -> if (key.isNotBlank()) merged[key] = value }
            return merged
        }

        internal fun isReResolvableHttpStatus(root: Throwable): Boolean =
            extractReResolvableHttpStatus(root) != null

        internal fun extractReResolvableHttpStatus(root: Throwable): Int? {
            val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
            val queue = ArrayDeque<Throwable>()
            if (visited.add(root)) queue.addLast(root)
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                if (current is HttpDataSource.InvalidResponseCodeException &&
                    (current.responseCode == 403 || current.responseCode == 410)
                ) {
                    return current.responseCode
                }
                current.cause?.let { if (visited.add(it)) queue.addLast(it) }
                current.suppressed.forEach { if (visited.add(it)) queue.addLast(it) }
            }
            return null
        }
    }
}
