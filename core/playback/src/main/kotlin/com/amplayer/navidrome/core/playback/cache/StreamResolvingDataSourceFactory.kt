package com.amplayer.navidrome.core.playback.cache

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamUrlResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Secret-free audio metadata captured from a plugin's [ResolvedStreamMedia] for Signal Path
 * telemetry without retaining ephemeral stream URIs or HTTP request headers.
 */
data class ResolvedPluginStreamTelemetry(
    val actualQuality: AudioQualityTier,
    val mimeType: String? = null,
    val bitrateBps: Int? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val isPreview: Boolean = false,
)

/**
 * Composite [DataSource.Factory] for logical `amplayer://stream` URIs:
 * - Delegates Subsonic servers (`!serverId.isPluginId`) directly to [SubsonicResolvingDataSourceFactory]
 *   (preserving non-blocking auth cache, 4-slot request budget, multi-endpoint failover, and TOFU TLS).
 * - Lazily resolves plugin sources (`serverId.isPluginId`) via `:core:source`'s [StreamUrlResolver]
 *   with short-TTL caching, automatic single re-resolution on HTTP 403/410, custom HTTP header
 *   propagation via `DataSpec.setHttpRequestHeaders`, `NO_STORE` / preview cache bypass helpers,
 *   and an isolated `@PluginOkHttpClient` pool separate from Subsonic's 4-slot budget and TOFU TLS.
 */
@UnstableApi
class StreamResolvingDataSourceFactory internal constructor(
    private val subsonicFactory: SubsonicResolvingDataSourceFactory,
    private val pluginUpstreamFactory: DataSource.Factory,
    private val streamUrlResolver: StreamUrlResolver? = null,
    private val sourceCapabilitiesLookup: (ServerId) -> SourceCapabilities? = { null },
    private val songLookup: suspend (ServerId, String) -> Song? = { _, _ -> null },
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val defaultShortTtlMs: Long = DEFAULT_SHORT_TTL_MS,
    private val maxShortTtlMs: Long = MAX_SHORT_TTL_MS,
    private val noStoreUrlHandoffTtlMs: Long = DEFAULT_NO_STORE_URL_HANDOFF_TTL_MS,
    private val resolveTimeoutMs: Long = DEFAULT_RESOLVE_TIMEOUT_MS,
    private val uriParser: (String) -> Uri = Uri::parse,
) : DataSource.Factory, Closeable {

    constructor(
        subsonicFactory: SubsonicResolvingDataSourceFactory,
        pluginOkHttpClient: OkHttpClient,
        streamUrlResolver: StreamUrlResolver? = null,
        sourceCapabilitiesLookup: (ServerId) -> SourceCapabilities? = { null },
        songLookup: suspend (ServerId, String) -> Song? = { _, _ -> null },
    ) : this(
        subsonicFactory = subsonicFactory,
        pluginUpstreamFactory = OkHttpDataSource.Factory(
            Call.Factory { request -> pluginOkHttpClient.newCall(request) },
        ),
        streamUrlResolver = streamUrlResolver,
        sourceCapabilitiesLookup = sourceCapabilitiesLookup,
        songLookup = songLookup,
    )

    private data class SongKey(val serverId: ServerId, val songId: String)

    private data class StreamCacheKey(
        val serverId: ServerId,
        val songId: String,
        val qualityTier: AudioQualityTier,
    )

    private data class CachedPluginStream(
        val media: ResolvedStreamMedia,
        val effectiveExpiresAtMs: Long,
    ) {
        fun isExpiredAt(nowEpochMs: Long): Boolean =
            nowEpochMs >= effectiveExpiresAtMs || media.isExpiredAt(nowEpochMs)
    }

    private val songLock = Any()
    private val knownSongs = LinkedHashMap<SongKey, Song>(32, 0.75f, true)

    private val streamCacheLock = Any()
    private val resolvedStreams = LinkedHashMap<StreamCacheKey, CachedPluginStream>(32, 0.75f, true)
    private val lastResolvedTelemetry = LinkedHashMap<StreamCacheKey, ResolvedPluginStreamTelemetry>(32, 0.75f, true)

    /**
     * Records a plugin [Song] (preserving `sourcePayloadJson`) in a bounded hot map before
     * Media3 opens `amplayer://stream`, avoiding any race with asynchronous Room stub persistence.
     */
    fun registerSong(song: Song) {
        if (!song.serverId.isPluginId || song.id.isBlank()) return
        synchronized(songLock) {
            knownSongs[SongKey(song.serverId, song.id)] = song
            while (knownSongs.size > MAX_KNOWN_SONGS) {
                knownSongs.remove(knownSongs.keys.first())
            }
        }
    }

    /** Invalidates cached short-TTL plugin stream URLs for [serverId], or all plugins if `null`. */
    fun invalidateCachedStreams(serverId: ServerId? = null) {
        val invalidatedPairs = synchronized(streamCacheLock) {
            val pairs = (resolvedStreams.keys + lastResolvedTelemetry.keys)
                .filter { serverId == null || it.serverId == serverId }
                .map { it.serverId to it.songId }
                .distinct()
            if (serverId == null) {
                resolvedStreams.clear()
                lastResolvedTelemetry.clear()
            } else {
                resolvedStreams.keys.removeIf { it.serverId == serverId }
                lastResolvedTelemetry.keys.removeIf { it.serverId == serverId }
            }
            pairs
        }
        val resolver = streamUrlResolver ?: return
        invalidatedPairs.forEach { (sid, songId) ->
            resolver.invalidateCachedStream(sid, songId)
        }
    }

    fun invalidateCachedStream(serverId: ServerId, songId: String) {
        synchronized(streamCacheLock) {
            resolvedStreams.keys.removeIf { it.serverId == serverId && it.songId == songId }
            lastResolvedTelemetry.keys.removeIf { it.serverId == serverId && it.songId == songId }
        }
        streamUrlResolver?.invalidateCachedStream(serverId, songId)
    }

    /** Returns non-sensitive audio telemetry from the last plugin resolution for [request]. */
    fun peekResolvedStreamTelemetry(request: PlaybackStreamRequest): ResolvedPluginStreamTelemetry? {
        if (!request.serverId.isPluginId || request.songId.isBlank()) return null
        val key = StreamCacheKey(request.serverId, request.songId, request.effectiveQualityTier)
        return synchronized(streamCacheLock) { lastResolvedTelemetry[key] }
    }

    override fun close() {
        subsonicFactory.close()
        synchronized(streamCacheLock) {
            resolvedStreams.clear()
            lastResolvedTelemetry.clear()
        }
        synchronized(songLock) { knownSongs.clear() }
    }

    override fun createDataSource(): DataSource = CompositeResolvingDataSource(
        subsonicDataSourceFactory = subsonicFactory,
        pluginDataSourceFactory = pluginUpstreamFactory,
    )

    /**
     * Creates a background preload [DataSource.Factory]: Subsonic streams use
     * `SubsonicTraffic.BACKGROUND` without endpoint health reporting, while plugin streams
     * continue using the isolated plugin OkHttp pool.
     */
    fun createBackgroundPreloadFactory(
        subsonicStreamingOkHttpClient: OkHttpClient,
    ): DataSource.Factory {
        val subsonicBg = subsonicFactory.createBackgroundPreloadFactory(subsonicStreamingOkHttpClient)
        return DataSource.Factory {
            CompositeResolvingDataSource(
                subsonicDataSourceFactory = subsonicBg,
                pluginDataSourceFactory = pluginUpstreamFactory,
            )
        }
    }

    /**
     * Non-blocking check used during `UnifiedAudioDataSourceFactory.resolvePlan` to bypass
     * `SimpleCache` whenever a plugin source disables stream caching, uses delegated DRM, or
     * has a cached resolution marked `audioByteCachePolicy == NO_STORE` / preview.
     *
     * Note: Ephemeral stream URL `cachePolicy == NO_STORE` (plugin `cacheControl: "no-store"`)
     * does NOT disable `SimpleCache` audio byte caching as long as `audioByteCachePolicy == ALLOW`
     * and `isPreview == false`.
     */
    fun shouldBypassStreamCache(request: PlaybackStreamRequest): Boolean {
        if (!request.serverId.isPluginId) return false
        val capabilities = sourceCapabilitiesLookup(request.serverId)
        if (capabilities == null || !capabilities.supportsStreamCache || capabilities.isDelegatedDrm) {
            return true
        }
        val cached = peekFreshCachedStream(
            StreamCacheKey(request.serverId, request.songId, request.effectiveQualityTier),
        )
        return cached != null && (
            !cached.allowAudioByteCache ||
                cached.drm != null ||
                cached.effectiveStreamFormat != com.amplayer.navidrome.core.source.StreamMediaFormat.PROGRESSIVE
            )
    }

    /**
     * Resolves a plugin stream lazily (consulting short-TTL cache unless [forceRefresh] is true).
     */
    suspend fun resolvePluginStream(
        request: PlaybackStreamRequest,
        forceRefresh: Boolean = false,
    ): ResolvedStreamMedia? {
        if (!request.serverId.isPluginId || request.songId.isBlank()) return null

        val qualityTier = request.effectiveQualityTier
        val cacheKey = StreamCacheKey(request.serverId, request.songId, qualityTier)
        if (!forceRefresh) {
            peekFreshCachedStream(cacheKey)?.let { return it }
        } else {
            synchronized(streamCacheLock) { resolvedStreams.remove(cacheKey) }
        }

        val resolver = streamUrlResolver?.takeIf { it.supports(request.serverId) } ?: return null
        val song = findSong(request.serverId, request.songId)
        val resolved = resolver.resolveStream(
            song = song,
            qualityTier = qualityTier,
            forceRefresh = forceRefresh,
        ) ?: return null

        recordResolvedTelemetry(cacheKey, resolved)
        cacheResolvedStream(cacheKey, resolved)
        return resolved
    }

    /**
     * Loader-thread bridge for [resolvePluginStream]. Converts thread interruption cleanly into
     * [InterruptedIOException] and timeouts into [IOException] without leaking URLs or headers.
     */
    internal fun resolvePluginStreamBlocking(
        request: PlaybackStreamRequest,
        forceRefresh: Boolean = false,
    ): ResolvedStreamMedia? {
        return try {
            runBlocking {
                withTimeout(resolveTimeoutMs) {
                    resolvePluginStream(request = request, forceRefresh = forceRefresh)
                }
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException(
                "Interrupted while resolving plugin stream for server=${request.serverId.value}",
            ).apply { initCause(interrupted) }
        } catch (timeout: TimeoutCancellationException) {
            throw IOException(
                "Timed out resolving plugin stream for server=${request.serverId.value}",
                timeout,
            )
        } catch (cancel: CancellationException) {
            throw InterruptedIOException(
                "Canceled while resolving plugin stream for server=${request.serverId.value}",
            ).apply { initCause(cancel) }
        }
    }

    /**
     * Resolves the plugin stream (populating the short-TTL handoff cache so the immediately
     * following `open()` reuses it without a duplicate plugin call) and returns whether
     * `SimpleCache` audio-byte storage is allowed for this stream (`allowAudioByteCache`).
     */
    internal fun resolveAllowsDiskCacheBlocking(request: PlaybackStreamRequest): Boolean {
        if (!request.serverId.isPluginId) return true
        if (shouldBypassStreamCache(request)) return false
        val resolved = resolvePluginStreamBlocking(request, forceRefresh = false)
            ?: return false
        return resolved.allowAudioByteCache &&
            resolved.drm == null &&
            resolved.effectiveStreamFormat == com.amplayer.navidrome.core.source.StreamMediaFormat.PROGRESSIVE
    }

    /**
     * Pure-Kotlin execution core for plugin stream opening with HTTP 403/410 single re-resolve.
     */
    internal fun <T> executePluginOpenWithReResolve(
        request: PlaybackStreamRequest,
        existingHeaders: Map<String, String> = emptyMap(),
        attemptOpen: (resolved: ResolvedStreamMedia, mergedHeaders: Map<String, String>) -> T,
    ): T {
        val initial = resolvePluginStreamBlocking(request, forceRefresh = false)
            ?: throw IOException(
                "Unable to resolve plugin stream for song=${request.songId} server=${request.serverId.value}",
            )

        return try {
            attemptOpen(initial, mergeHttpHeaders(existingHeaders, initial.headers))
        } catch (error: Throwable) {
            if (!isReResolvableHttpStatus(error)) {
                throw error
            }
            val cacheKey = StreamCacheKey(request.serverId, request.songId, request.effectiveQualityTier)
            synchronized(streamCacheLock) { resolvedStreams.remove(cacheKey) }
            streamUrlResolver?.invalidateCachedStream(request.serverId, request.songId)

            val refreshed = try {
                resolvePluginStreamBlocking(request, forceRefresh = true)
            } catch (_: Throwable) {
                null
            } ?: throw error

            attemptOpen(refreshed, mergeHttpHeaders(existingHeaders, refreshed.headers))
        }
    }

    private suspend fun findSong(serverId: ServerId, songId: String): Song {
        synchronized(songLock) {
            knownSongs[SongKey(serverId, songId)]
        }?.let { return it }

        val fromStore = runCatching { songLookup(serverId, songId) }.getOrNull()
        if (fromStore != null) {
            registerSong(fromStore)
            return fromStore
        }

        return Song(
            id = songId,
            serverId = serverId,
            title = songId,
            displayArtist = "",
        )
    }

    private fun peekFreshCachedStream(key: StreamCacheKey): ResolvedStreamMedia? {
        val now = nowMs()
        synchronized(streamCacheLock) {
            val entry = resolvedStreams[key] ?: return null
            if (entry.isExpiredAt(now)) {
                resolvedStreams.remove(key)
                return null
            }
            return entry.media
        }
    }

    private fun recordResolvedTelemetry(key: StreamCacheKey, media: ResolvedStreamMedia) {
        val telemetry = ResolvedPluginStreamTelemetry(
            actualQuality = media.actualQuality,
            mimeType = media.mimeType?.trim()?.takeIf { it.isNotEmpty() },
            bitrateBps = media.bitrateBps?.takeIf { it > 0 },
            sampleRateHz = media.sampleRateHz?.takeIf { it > 0 },
            bitDepth = media.bitDepth?.takeIf { it > 0 },
            isPreview = media.isPreview,
        )
        synchronized(streamCacheLock) {
            lastResolvedTelemetry[key] = telemetry
            while (lastResolvedTelemetry.size > MAX_CACHED_STREAMS) {
                lastResolvedTelemetry.remove(lastResolvedTelemetry.keys.first())
            }
        }
    }

    private fun cacheResolvedStream(key: StreamCacheKey, media: ResolvedStreamMedia) {
        val now = nowMs()
        // Decouple ephemeral URL reuse (`cachePolicy`) from `SimpleCache` audio-byte caching:
        // URLs with `cachePolicy == NO_STORE` are held only for a brief single-open handoff so
        // `resolveEffectivePlan()` -> `open()` avoids duplicate JS calls without reusing stale URLs.
        val ttlCeilingMs = if (media.allowUrlCache) {
            maxShortTtlMs.coerceAtLeast(1_000L)
        } else {
            noStoreUrlHandoffTtlMs.coerceAtLeast(1_000L)
        }
        val maxExpiry = now + ttlCeilingMs
        val defaultExpiry = now + minOf(defaultShortTtlMs.coerceAtLeast(1_000L), ttlCeilingMs)
        val rawExpiry = media.expiresAtMs ?: defaultExpiry
        val effectiveExpiry = minOf(rawExpiry, maxExpiry)
        if (effectiveExpiry <= now || media.isExpiredAt(now)) return
        synchronized(streamCacheLock) {
            resolvedStreams[key] = CachedPluginStream(
                media = media,
                effectiveExpiresAtMs = effectiveExpiry,
            )
            while (resolvedStreams.size > MAX_CACHED_STREAMS) {
                resolvedStreams.remove(resolvedStreams.keys.first())
            }
        }
    }

    private inner class CompositeResolvingDataSource(
        private val subsonicDataSourceFactory: DataSource.Factory,
        private val pluginDataSourceFactory: DataSource.Factory,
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
            if (request == null || !request.serverId.isPluginId) {
                val delegate = subsonicDataSourceFactory.createDataSource().apply {
                    transferListeners.forEach(::addTransferListener)
                }
                return try {
                    val length = delegate.open(dataSpec)
                    activeSource = delegate
                    length
                } catch (e: Throwable) {
                    runCatching { delegate.close() }
                    throw e
                }
            }

            return executePluginOpenWithReResolve(
                request = request,
                existingHeaders = dataSpec.httpRequestHeaders,
            ) { resolved, mergedHeaders ->
                val attemptSpec = buildPluginAttemptSpec(
                    original = dataSpec,
                    request = request,
                    resolved = resolved,
                    mergedHeaders = mergedHeaders,
                )
                val source = pluginDataSourceFactory.createDataSource().apply {
                    transferListeners.forEach(::addTransferListener)
                }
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

        private fun buildPluginAttemptSpec(
            original: DataSpec,
            request: PlaybackStreamRequest,
            resolved: ResolvedStreamMedia,
            mergedHeaders: Map<String, String>,
        ): DataSpec {
            val requestHeaders = com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
                .attachInternalServerIdHeader(mergedHeaders, request.serverId)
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

    companion object {
        const val DEFAULT_SHORT_TTL_MS: Long = 2 * 60_000L
        const val MAX_SHORT_TTL_MS: Long = 15 * 60_000L
        const val DEFAULT_NO_STORE_URL_HANDOFF_TTL_MS: Long = 30_000L
        const val DEFAULT_RESOLVE_TIMEOUT_MS: Long = 20_000L
        private const val MAX_KNOWN_SONGS: Int = 512
        private const val MAX_CACHED_STREAMS: Int = 128

        internal fun mergeHttpHeaders(
            existingHeaders: Map<String, String>,
            resolvedHeaders: Map<String, String>,
        ): Map<String, String> {
            if (existingHeaders.isEmpty() && resolvedHeaders.isEmpty()) return emptyMap()
            val merged = LinkedHashMap<String, String>(existingHeaders.size + resolvedHeaders.size)
            existingHeaders.forEach { (key, value) ->
                if (key.isNotBlank()) merged[key] = value
            }
            resolvedHeaders.forEach { (key, value) ->
                if (key.isNotBlank()) merged[key] = value
            }
            return merged
        }

        internal fun isReResolvableHttpStatus(root: Throwable): Boolean {
            val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
            val queue = ArrayDeque<Throwable>()
            if (visited.add(root)) queue.addLast(root)
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                if (current is HttpDataSource.InvalidResponseCodeException &&
                    (current.responseCode == 403 || current.responseCode == 410)
                ) {
                    return true
                }
                current.cause?.let { if (visited.add(it)) queue.addLast(it) }
                current.suppressed.forEach { if (visited.add(it)) queue.addLast(it) }
            }
            return false
        }
    }
}
