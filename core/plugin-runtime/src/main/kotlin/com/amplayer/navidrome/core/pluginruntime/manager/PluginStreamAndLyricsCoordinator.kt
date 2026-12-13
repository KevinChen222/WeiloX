package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginErrorCode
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
) : StreamUrlResolver,
    ArtworkUrlResolver,
    PluginLyricsResolver,
    PluginOutboundUrlGuard,
    PluginDrmLicenseResolver {

    private val streamCacheLock = Any()
    private val streamCache = object : LinkedHashMap<StreamCacheKey, ResolvedStreamMedia>(32, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<StreamCacheKey, ResolvedStreamMedia>?,
        ): Boolean = size > MAX_STREAM_URL_CACHE_ENTRIES
    }
    private val streamFlights = ConcurrentHashMap<StreamFlightKey, Deferred<ResolvedStreamMedia?>>()
    private val lyricsFlights = ConcurrentHashMap<LyricsFlightKey, Deferred<PluginRawLyrics?>>()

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
        val managedSource = sourceLookup(serverId) as? ManagedPluginMusicSource
            ?: return Result.failure(
                PluginSourceException(
                    code = PluginErrorCode.UNAVAILABLE,
                    message = "Plugin source '${serverId.value}' is unavailable for DRM license acquisition",
                ),
            )
        return managedSource.acquireDrmLicense(request)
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
        if (!effectiveHints.forceRefresh) {
            val cached = getCachedStream(cacheKey)
            if (cached != null) {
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
        var createdFlight: Deferred<ResolvedStreamMedia?>? = null
        val flight = streamFlights.compute(flightKey) { _, existing ->
            if (existing != null && !existing.isCompleted && !existing.isCancelled) {
                existing
            } else {
                lateinit var self: Deferred<ResolvedStreamMedia?>
                self = flightScope.async(start = CoroutineStart.LAZY) {
                    try {
                        val resolved = source.resolveStream(
                            song = song,
                            qualityTier = qualityTier,
                            hints = effectiveHints,
                        )
                        if (resolved != null && resolved.allowUrlCache) {
                            putCachedStream(cacheKey, resolved)
                        }
                        resolved
                    } finally {
                        streamFlights.remove(flightKey, self)
                    }
                }
                createdFlight = self
                self
            }
        }!!
        createdFlight?.start()
        return flight.await()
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
        var createdFlight: Deferred<PluginRawLyrics?>? = null
        val flight = lyricsFlights.compute(flightKey) { _, existing ->
            if (existing != null && !existing.isCompleted && !existing.isCancelled) {
                existing
            } else {
                lateinit var self: Deferred<PluginRawLyrics?>
                self = flightScope.async(start = CoroutineStart.LAZY) {
                    try {
                        source.fetchRawLyrics(song)
                    } finally {
                        lyricsFlights.remove(flightKey, self)
                    }
                }
                createdFlight = self
                self
            }
        }!!
        createdFlight?.start()
        return flight.await()
    }

    fun invalidateStreamsForServer(serverId: ServerId) {
        synchronized(streamCacheLock) {
            streamCache.keys.removeIf { it.serverId == serverId }
        }
    }

    fun cancelFlightsForServer(serverId: ServerId) {
        for ((key, deferred) in streamFlights.entries.toList()) {
            if (key.serverId == serverId) {
                streamFlights.remove(key, deferred)
                deferred.cancel()
            }
        }
        for ((key, deferred) in lyricsFlights.entries.toList()) {
            if (key.serverId == serverId) {
                lyricsFlights.remove(key, deferred)
                deferred.cancel()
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
