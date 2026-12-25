package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.PluginPayloadCodec
import com.amplayer.navidrome.core.pluginruntime.http.PluginRequestHeadersMatcher
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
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
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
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
    val authGeneration: Long,
    val accountScopeKey: String,
    val songId: String,
    val qualityTier: AudioQualityTier,
    val excludeCodecs: List<String> = emptyList(),
    val preferCompatibleAudio: Boolean = false,
    val sabrVersion: Int? = null,
    val sabrAudioContainers: List<String> = emptyList(),
)

private data class StreamFlightKey(
    val serverId: ServerId,
    val authGeneration: Long,
    val accountScopeKey: String,
    val songId: String,
    val qualityTier: AudioQualityTier,
    val forceRefresh: Boolean,
    val excludeCodecs: List<String> = emptyList(),
    val preferCompatibleAudio: Boolean = false,
    val sabrVersion: Int? = null,
    val sabrAudioContainers: List<String> = emptyList(),
    val sabrPositionMs: Long? = null,
    val sabrReloadContextDigest: String? = null,
    val sabrReloadTokenDigest: String? = null,
    val sabrSessionCorrelationId: String? = null,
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
    private val authGenerationProvider: () -> Long = { 0L },
    private val accountScopeProvider: (ServerId) -> String = { "anon" },
    private val userVariablesProvider: (String) -> Map<String, String> = { emptyMap() },
    private val storageLookup: (String, String) -> String? = { _, _ -> null },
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
    private val coverArtCache = PluginCoverArtCache(clockMs = clockMs)
    private val streamFlights = ConcurrentHashMap<StreamFlightKey, RefCountedFlight<ResolvedStreamMedia?>>()
    private val lyricsFlights = ConcurrentHashMap<LyricsFlightKey, RefCountedFlight<PluginRawLyrics?>>()

    override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy {
        val pluginId = serverId?.pluginIdOrNull ?: return PluginNetworkPolicy.UNRESTRICTED
        return pluginRecordLookup(pluginId)?.networkPolicy ?: PluginNetworkPolicy.UNRESTRICTED
    }

    override fun resolveDeclarativeHeaders(
        serverId: ServerId?,
        targetUrl: String,
        kind: PluginRequestHeaderKind,
    ): Map<String, String> {
        val pluginId = serverId?.pluginIdOrNull ?: return emptyMap()
        val plugin = pluginRecordLookup(pluginId) ?: return emptyMap()
        if (plugin.requestHeaders.isEmpty()) return emptyMap()
        return PluginRequestHeadersMatcher.resolveHeaders(
            url = targetUrl,
            kind = kind,
            rules = plugin.requestHeaders,
            userVariables = userVariablesProvider(pluginId),
            storageLookup = { key -> storageLookup(pluginId, key) },
        )
    }

    override fun supports(serverId: ServerId): Boolean =
        serverId.isPluginId && sourceLookup(serverId) != null

    override suspend fun acquireDrmLicense(
        serverId: ServerId,
        request: PluginDrmLicenseRequest,
    ): Result<ByteArray> {
        val pluginId = serverId.pluginIdOrNull
        val managedSource = sourceLookup(serverId) as? ManagedPluginMusicSource ?: run {
            val msg = "Plugin source '${serverId.value}' is unavailable for DRM license acquisition"
            diagnosticLogger.log(PluginLogLevel.ERROR, PluginLogCategory.DRM, pluginId, "drm_license_hook_unavailable", msg)
            return Result.failure(PluginSourceException(code = PluginErrorCode.UNAVAILABLE, message = msg))
        }
        val licenseHost = (request.licenseUrl ?: request.defaultUrl ?: request.keyServerUrl)
            ?.let { HostAllowlistMatcher.extractHost(it) } ?: "none"
        diagnosticLogger.log(
            PluginLogLevel.INFO, PluginLogCategory.DRM, pluginId, "drm_license_hook_start",
            "acquireDrmLicense scheme=${request.scheme.wireKey} type=${request.requestType}",
            "licenseHost=$licenseHost keyIds=${request.keyIds.size}",
        )
        val startNanos = System.nanoTime()
        val result = managedSource.acquireDrmLicense(request)
        val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
        result.onSuccess { bytes ->
            diagnosticLogger.log(PluginLogLevel.INFO, PluginLogCategory.DRM, pluginId, "drm_license_hook_ok", "acquireDrmLicense succeeded (${durationMs}ms, bytes=${bytes.size})")
        }.onFailure { err ->
            diagnosticLogger.log(PluginLogLevel.ERROR, PluginLogCategory.DRM, pluginId, "drm_license_hook_failed", "acquireDrmLicense failed (${durationMs}ms): ${err.javaClass.simpleName}: ${err.message.orEmpty()}")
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
        val sabrHints = hints.sabr
        val isSabrReload = sabrHints?.isReloadRequest == true
        val effectiveForceRefresh = hints.forceRefresh || isSabrReload
        val normalizedSabrContainers = sabrHints?.normalizedAudioContainers().orEmpty()
        val effectiveHints = hints.copy(
            forceRefresh = effectiveForceRefresh,
            deviceAudioCapabilities = hints.deviceAudioCapabilities ?: deviceAudioCapabilitiesProvider(),
            excludeCodecs = normalizedExcludeCodecs,
        )
        val authGeneration = authGenerationProvider()
        val accountScopeKey = accountScopeProvider(song.serverId)
        val cacheKey = StreamCacheKey(
            serverId = song.serverId,
            authGeneration = authGeneration,
            accountScopeKey = accountScopeKey,
            songId = song.id,
            qualityTier = qualityTier,
            excludeCodecs = normalizedExcludeCodecs,
            preferCompatibleAudio = effectiveHints.preferCompatibleAudio,
            sabrVersion = sabrHints?.version,
            sabrAudioContainers = normalizedSabrContainers,
        )
        val pluginId = song.serverId.pluginIdOrNull
        if (!effectiveForceRefresh) {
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
            authGeneration = authGeneration,
            accountScopeKey = accountScopeKey,
            songId = song.id,
            qualityTier = qualityTier,
            forceRefresh = effectiveForceRefresh,
            excludeCodecs = normalizedExcludeCodecs,
            preferCompatibleAudio = effectiveHints.preferCompatibleAudio,
            sabrVersion = sabrHints?.version,
            sabrAudioContainers = normalizedSabrContainers,
            sabrPositionMs = sabrHints?.positionMs,
            sabrReloadContextDigest = sabrHints?.reloadContextBase64?.takeIf { it.isNotBlank() }
                ?.let(PluginPayloadCodec::sha256Hex),
            sabrReloadTokenDigest = sabrHints?.reloadToken?.takeIf { it.isNotBlank() }
                ?.let(PluginPayloadCodec::sha256Hex),
            sabrSessionCorrelationId = sabrHints?.sessionCorrelationId?.takeIf { it.isNotBlank() },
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
                        detail = "forceRefresh=$effectiveForceRefresh sabr=${sabrHints != null} reload=$isSabrReload excludeCodecs=[${normalizedExcludeCodecs.joinToString(",")}]",
                    )
                }
                throw t
            }
            val durationMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
            if (resolved != null) {
                if (!resolved.isSabr &&
                    resolved.allowUrlCache &&
                    authGenerationProvider() == authGeneration &&
                    accountScopeProvider(song.serverId) == accountScopeKey
                ) {
                    putCachedStream(cacheKey, resolved)
                }
                val headerKeys = resolved.headers.keys.sorted().joinToString(",")
                if (resolved.isSabr) {
                    val sabr = resolved.sabr
                    val sabrHost = HostAllowlistMatcher.extractHost(resolved.uri) ?: "unknown"
                    val codecSummary = sabr?.audioFormats.orEmpty()
                        .mapNotNull { fmt ->
                            fmt.codecs.takeIf { it.isNotBlank() }
                                ?: fmt.mimeType.substringBefore(';').trim().takeIf { it.isNotBlank() }
                        }
                        .distinct()
                        .take(6)
                        .joinToString(",")
                    val ttlSec = resolved.expiresAtMs?.let { ((it - clockMs()) / 1000L).coerceAtLeast(0L) }
                    val corrId = sabrHints?.sessionCorrelationId?.takeIf { it.isNotBlank() } ?: "none"
                    diagnosticLogger.log(
                        level = PluginLogLevel.INFO,
                        category = PluginLogCategory.STREAM,
                        pluginId = pluginId,
                        event = "stream_resolved",
                        message = "Resolved song=${song.id} format=${resolved.effectiveStreamFormat.wireKey} quality=${resolved.actualQuality.wireKey} mime=${resolved.mimeType ?: "unknown"} preview=${resolved.isPreview} (${durationMs}ms)",
                        detail = "host=$sabrHost sabrVersion=${sabr?.version ?: 0} audioFormats=${sabr?.audioFormats?.size ?: 0} codecs=[$codecSummary] ttlSec=${ttlSec ?: -1} correlationId=$corrId headerKeys=[$headerKeys] preferChunkedRange=${resolved.effectivePreferChunkedRange}",
                    )
                } else {
                    val drm = resolved.drm
                    val drmDetail = if (drm != null) {
                        val licenseHost = drm.licenseUrl
                            ?.let { HostAllowlistMatcher.extractHost(it) }
                            ?: "none"
                        val licHeaderKeys = drm.licenseHeaders.keys.sorted().joinToString(",")
                        "drm=${drm.scheme.wireKey}(hook=${drm.usePluginLicenseHook},licenseHost=$licenseHost,multiSession=${drm.multiSession},headerKeys=[$licHeaderKeys])"
                    } else {
                        "drm=none"
                    }
                    diagnosticLogger.log(
                        level = PluginLogLevel.INFO,
                        category = PluginLogCategory.STREAM,
                        pluginId = pluginId,
                        event = "stream_resolved",
                        message = "Resolved song=${song.id} format=${resolved.effectiveStreamFormat.wireKey} quality=${resolved.actualQuality.wireKey} mime=${resolved.mimeType ?: "unknown"} preview=${resolved.isPreview} (${durationMs}ms)",
                        detail = "url=${PluginDiagnosticRedactor.redactUrlHostAndPath(resolved.uri)} headerKeys=[$headerKeys] preferChunkedRange=${resolved.preferChunkedRange} $drmDetail",
                    )
                }
            } else {
                diagnosticLogger.log(
                    level = PluginLogLevel.WARN,
                    category = PluginLogCategory.STREAM,
                    pluginId = pluginId,
                    event = "stream_resolve_empty",
                    message = "resolveStream returned null for song=${song.id} tier=${qualityTier.wireKey} (${durationMs}ms)",
                    detail = "forceRefresh=$effectiveForceRefresh sabr=${sabrHints != null} preferCompatible=${effectiveHints.preferCompatibleAudio}",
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
    ): ResolvedArtworkMedia? = resolveArtworkCandidates(serverId, coverArtId, sizePx).firstOrNull()

    override suspend fun resolveArtworkCandidates(
        serverId: ServerId,
        coverArtId: String,
        sizePx: Int?,
    ): List<ResolvedArtworkMedia> {
        coverArtCache.get(serverId, coverArtId, sizePx)?.let { return it }
        val source = sourceLookup(serverId)
        val candidates = when {
            source != null && source.capabilities.supportsCoverArtResolution -> {
                source.resolveCoverArtCandidates(coverArtId, sizePx).getOrNull().orEmpty()
                    .ifEmpty { listOfNotNull(source.resolveArtwork(coverArtId, sizePx)) }
            }
            source != null -> listOfNotNull(source.resolveArtwork(coverArtId, sizePx))
            else -> listOfNotNull(musicFreeAdapter.resolveArtwork(coverArtId, sizePx = sizePx))
        }
        if (candidates.isNotEmpty()) {
            coverArtCache.put(serverId, coverArtId, sizePx, candidates)
        }
        return candidates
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

    fun invalidateCoverArtForServer(serverId: ServerId) {
        coverArtCache.invalidateForServer(serverId)
    }

    fun invalidateStreamsForServer(serverId: ServerId) {
        synchronized(streamCacheLock) {
            streamCache.keys.removeIf { it.serverId == serverId }
        }
        coverArtCache.invalidateForServer(serverId)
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
            if (cached.isSabr || !cached.allowUrlCache || cached.isExpiredAt(now)) {
                streamCache.remove(cacheKey)
                null
            } else {
                cached
            }
        }
    }

    private fun putCachedStream(cacheKey: StreamCacheKey, resolved: ResolvedStreamMedia) {
        if (resolved.isSabr || !resolved.allowUrlCache) return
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
