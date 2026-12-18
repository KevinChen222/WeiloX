package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticRedactor
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamResolutionHints
import com.amplayer.navidrome.core.source.StreamUrlResolver
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

private data class StreamCacheKey(
    val serverId: ServerId,
    val songId: String,
    val qualityTier: AudioQualityTier,
    val excludeCodecs: List<String> = emptyList(),
    val preferCompatibleAudio: Boolean = false,
)

private data class StreamFlightKey(
    val serverId: ServerId,
    val songId: String,
    val qualityTier: AudioQualityTier,
    val forceRefresh: Boolean,
    val excludeCodecs: List<String> = emptyList(),
    val preferCompatibleAudio: Boolean = false,
)

private data class LyricsFlightKey(
    val serverId: ServerId,
    val songId: String,
)

/**
 * Coordinates single-flight stream/lyrics deduplication, bounded 256-entry `allowUrlCache` stream
 * URL caching, DRM license acquisition hook dispatch, artwork fallback resolution, and
 * [PluginOutboundUrlGuard] policy lookup.
 */
internal class PluginStreamAndLyricsCoordinator(
    private val sourceLookup: (ServerId) -> MusicSource?,
    private val pluginRecordLookup: (String) -> InstalledPlugin?,
    private val musicFreeAdapter: MusicFreePluginAdapter,
    private val flightScope: CoroutineScope,
    private val clockMs: () -> Long,
    private val deviceAudioCapabilitiesProvider: () -> DeviceAudioCapabilities = { DeviceAudioCapabilities() },
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
) : StreamUrlResolver,
    ArtworkUrlResolver,
    PluginLyricsResolver,
    PluginOutboundUrlGuard,
    PluginDrmLicenseResolver {

    private class RefCountedFlight<T>(
        val deferred: Deferred<T>,
    ) {
        // Guarded by ConcurrentHashMap per-key compute synchronization.
        var waiters: Int = 0
        var cancelledByZeroWaiters: Boolean = false
    }

    private val streamCacheLock = Any()
    private val streamCache = object : LinkedHashMap<StreamCacheKey, ResolvedStreamMedia>(32, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<StreamCacheKey, ResolvedStreamMedia>?,
        ): Boolean = size > MAX_STREAM_URL_CACHE_ENTRIES
    }
    private val streamFlights = ConcurrentHashMap<StreamFlightKey, RefCountedFlight<ResolvedStreamMedia?>>()
    private val lyricsFlights = ConcurrentHashMap<LyricsFlightKey, RefCountedFlight<PluginRawLyrics?>>()

    override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy {
        val pluginId = serverId?.pluginIdOrNull ?: return PluginNetworkPolicy.UNRESTRICTED
        return pluginRecordLookup(pluginId)?.networkPolicy ?: PluginNetworkPolicy.UNRESTRICTED
    }

    override fun supports(serverId: ServerId): Boolean =
        serverId.isPluginId && sourceLookup(serverId) != null

    override suspend fun acquireDrmLicense(
        serverId: ServerId,
        request: PluginDrmLicenseRequest,
    ): Result<ByteArray> {
        val pluginId = serverId.pluginIdOrNull
        val managedSource = sourceLookup(serverId) as? ManagedPluginMusicSource
            ?: run {
                diagnosticLogger.log(
                    level = PluginLogLevel.ERROR,
                    category = PluginLogCategory.DRM,
                    pluginId = pluginId,
                    event = "drm_license_hook_unavailable",
                    message = "Plugin source '${serverId.value}' is unavailable for DRM license acquisition",
                )
                return Result.failure(
                    PluginSourceException(
                        code = PluginErrorCode.UNAVAILABLE,
                        message = "Plugin source '${serverId.value}' is unavailable for DRM license acquisition",
                    ),
                )
            }
        val licenseHost = (request.licenseUrl ?: request.defaultUrl ?: request.keyServerUrl)
            ?.let { com.amplayer.navidrome.core.source.HostAllowlistMatcher.extractHost(it) }
            ?: "none"
        diagnosticLogger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.DRM,
            pluginId = pluginId,
            event = "drm_license_hook_start",
            message = "acquireDrmLicense scheme=${request.scheme.wireKey} type=${request.requestType}",
            detail = "licenseHost=$licenseHost keyIds=${request.keyIds.size}",
        )
        val startNanos = System.nanoTime()
        val result = managedSource.acquireDrmLicense(request)
        val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
        result.onSuccess { bytes ->
            diagnosticLogger.log(
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.DRM,
                pluginId = pluginId,
                event = "drm_license_hook_ok",
                message = "acquireDrmLicense succeeded (${durationMs}ms, bytes=${bytes.size})",
            )
        }.onFailure { err ->
            diagnosticLogger.log(
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.DRM,
                pluginId = pluginId,
                event = "drm_license_hook_failed",
                message = "acquireDrmLicense failed (${durationMs}ms): ${err.javaClass.simpleName}: ${err.message.orEmpty()}",
            )
        }
        return result
    }

    override suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier,
        forceRefresh: Boolean,
    ): ResolvedStreamMedia? = resolveStream(
        song = song,
        qualityTier = qualityTier,
        hints = StreamResolutionHints(forceRefresh = forceRefresh),
    )

    override suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier,
        hints: StreamResolutionHints,
    ): ResolvedStreamMedia? {
        val source = sourceLookup(song.serverId) ?: return null
        val normalizedExcludeCodecs = hints.normalizedExcludeCodecs()
        val effectiveHints = hints.copy(
            deviceAudioCapabilities = hints.deviceAudioCapabilities ?: deviceAudioCapabilitiesProvider(),
            excludeCodecs = normalizedExcludeCodecs,
        )
        val cacheKey = StreamCacheKey(
            serverId = song.serverId,
            songId = song.id,
            qualityTier = qualityTier,
            excludeCodecs = normalizedExcludeCodecs,
            preferCompatibleAudio = effectiveHints.preferCompatibleAudio,
        )
        val pluginId = song.serverId.pluginIdOrNull
        if (!effectiveHints.forceRefresh) {
            val cached = getCachedStream(cacheKey)
            if (cached != null) {
                diagnosticLogger.log(
                    level = PluginLogLevel.DEBUG,
                    category = PluginLogCategory.STREAM,
                    pluginId = pluginId,
                    event = "stream_cache_hit",
                    message = "Reused cached stream URL for song=${song.id} tier=${qualityTier.wireKey}",
                )
                return cached
            }
        } else {
            removeCachedStream(cacheKey)
        }

        val flightKey = StreamFlightKey(
            serverId = song.serverId,
            songId = song.id,
            qualityTier = qualityTier,
            forceRefresh = effectiveHints.forceRefresh,
            excludeCodecs = normalizedExcludeCodecs,
            preferCompatibleAudio = effectiveHints.preferCompatibleAudio,
        )
        return awaitSharedFlight(streamFlights, flightKey) {
            val startNanos = System.nanoTime()
            val resolved = try {
                source.resolveStream(
                    song = song,
                    qualityTier = qualityTier,
                    hints = effectiveHints,
                )
            } catch (t: Throwable) {
                if (t !is kotlinx.coroutines.CancellationException) {
                    val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
                    diagnosticLogger.log(
                        level = PluginLogLevel.ERROR,
                        category = PluginLogCategory.STREAM,
                        pluginId = pluginId,
                        event = "stream_resolve_error",
                        message = "resolveStream failed for song=${song.id} tier=${qualityTier.wireKey} (${durationMs}ms): ${t.javaClass.simpleName}: ${t.message.orEmpty()}",
                        detail = "forceRefresh=${effectiveHints.forceRefresh} excludeCodecs=[${normalizedExcludeCodecs.joinToString(",")}]",
                    )
                }
                throw t
            }
            val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
            if (resolved != null) {
                if (resolved.allowUrlCache) {
                    putCachedStream(cacheKey, resolved)
                }
                val drm = resolved.drm
                val drmDetail = if (drm != null) {
                    val licenseHost = drm.licenseUrl
                        ?.let { com.amplayer.navidrome.core.source.HostAllowlistMatcher.extractHost(it) }
                        ?: "none"
                    val licHeaderKeys = drm.licenseHeaders.keys.sorted().joinToString(",")
                    "drm=${drm.scheme.wireKey}(hook=${drm.usePluginLicenseHook},licenseHost=$licenseHost,multiSession=${drm.multiSession},headerKeys=[$licHeaderKeys])"
                } else {
                    "drm=none"
                }
                val headerKeys = resolved.headers.keys.sorted().joinToString(",")
                diagnosticLogger.log(
                    level = PluginLogLevel.INFO,
                    category = PluginLogCategory.STREAM,
                    pluginId = pluginId,
                    event = "stream_resolved",
                    message = "Resolved song=${song.id} format=${resolved.effectiveStreamFormat.wireKey} quality=${resolved.actualQuality.wireKey} mime=${resolved.mimeType ?: "unknown"} preview=${resolved.isPreview} (${durationMs}ms)",
                    detail = "url=${PluginDiagnosticRedactor.redactUrlHostAndPath(resolved.uri)} headerKeys=[$headerKeys] preferChunkedRange=${resolved.preferChunkedRange} $drmDetail",
                )
            } else {
                diagnosticLogger.log(
                    level = PluginLogLevel.WARN,
                    category = PluginLogCategory.STREAM,
                    pluginId = pluginId,
                    event = "stream_resolve_empty",
                    message = "resolveStream returned null for song=${song.id} tier=${qualityTier.wireKey} (${durationMs}ms)",
                    detail = "forceRefresh=${effectiveHints.forceRefresh} preferCompatible=${effectiveHints.preferCompatibleAudio}",
                )
            }
            resolved
        }
    }

    override fun invalidateCachedStream(serverId: ServerId, songId: String) {
        synchronized(streamCacheLock) {
            streamCache.keys.removeIf { it.serverId == serverId && it.songId == songId }
        }
    }

    override suspend fun resolveArtwork(
        serverId: ServerId,
        coverArtId: String,
        sizePx: Int?,
    ): ResolvedArtworkMedia? {
        val source = sourceLookup(serverId)
        if (source != null) {
            return source.resolveArtwork(coverArtId, sizePx)
        }
        return musicFreeAdapter.resolveArtwork(coverArtId, sizePx = sizePx)
    }

    override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics? {
        if (!song.serverId.isPluginId) return null
        val source = sourceLookup(song.serverId) ?: return null
        val flightKey = LyricsFlightKey(song.serverId, song.id)
        return awaitSharedFlight(lyricsFlights, flightKey) {
            source.fetchRawLyrics(song)
        }
    }

    private suspend fun <K : Any, T> awaitSharedFlight(
        flights: ConcurrentHashMap<K, RefCountedFlight<T>>,
        key: K,
        block: suspend () -> T,
    ): T {
        var createdFlight: RefCountedFlight<T>? = null
        val entry = flights.compute(key) { _, existing ->
            if (existing != null &&
                !existing.cancelledByZeroWaiters &&
                !existing.deferred.isCompleted &&
                !existing.deferred.isCancelled
            ) {
                existing.waiters += 1
                existing
            } else {
                lateinit var fresh: RefCountedFlight<T>
                val deferred = flightScope.async(start = CoroutineStart.LAZY) {
                    try {
                        block()
                    } finally {
                        flights.remove(key, fresh)
                    }
                }
                fresh = RefCountedFlight(deferred).also { it.waiters = 1 }
                createdFlight = fresh
                fresh
            }
        }!!
        createdFlight?.deferred?.start()
        return try {
            entry.deferred.await()
        } finally {
            var shouldCancel = false
            flights.compute(key) { _, current ->
                if (current === entry) {
                    current.waiters -= 1
                    if (current.waiters <= 0 && !current.deferred.isCompleted) {
                        current.cancelledByZeroWaiters = true
                        shouldCancel = true
                        null
                    } else {
                        current
                    }
                } else {
                    current
                }
            }
            if (shouldCancel) {
                entry.deferred.cancel()
            }
        }
    }

    fun invalidateStreamsForServer(serverId: ServerId) {
        synchronized(streamCacheLock) {
            streamCache.keys.removeIf { it.serverId == serverId }
        }
    }

    fun cancelFlightsForServer(serverId: ServerId) {
        for ((key, entry) in streamFlights.entries.toList()) {
            if (key.serverId == serverId) {
                streamFlights.remove(key, entry)
                entry.deferred.cancel()
            }
        }
        for ((key, entry) in lyricsFlights.entries.toList()) {
            if (key.serverId == serverId) {
                lyricsFlights.remove(key, entry)
                entry.deferred.cancel()
            }
        }
    }

    private fun getCachedStream(cacheKey: StreamCacheKey): ResolvedStreamMedia? {
        val now = clockMs()
        return synchronized(streamCacheLock) {
            val cached = streamCache[cacheKey] ?: return@synchronized null
            if (!cached.allowUrlCache || cached.isExpiredAt(now)) {
                streamCache.remove(cacheKey)
                null
            } else {
                cached
            }
        }
    }

    private fun putCachedStream(cacheKey: StreamCacheKey, resolved: ResolvedStreamMedia) {
        if (!resolved.allowUrlCache) return
        synchronized(streamCacheLock) {
            streamCache[cacheKey] = resolved
        }
    }

    private fun removeCachedStream(cacheKey: StreamCacheKey) {
        synchronized(streamCacheLock) {
            streamCache.remove(cacheKey)
        }
    }

    companion object {
        const val MAX_STREAM_URL_CACHE_ENTRIES: Int = 256
    }
}
