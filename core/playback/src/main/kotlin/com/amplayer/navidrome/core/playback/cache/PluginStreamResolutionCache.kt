package com.amplayer.navidrome.core.playback.cache

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamMediaFormat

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
    val supportsTranscodeOffsetSeek: Boolean = false,
    val isServerTranscoded: Boolean? = null,
    val sourceFormat: String? = null,
)

/**
 * Bounded LRU cache for plugin song snapshots (`sourcePayloadJson`), short-TTL resolved stream
 * URLs (including the 30s `no-store` single-open handoff window with expiry safety check), and
 * non-sensitive Signal Path telemetry.
 */
internal class PluginStreamResolutionCache(
    private val songLookup: suspend (ServerId, String) -> Song?,
    private val nowMs: () -> Long,
    private val defaultShortTtlMs: Long,
    private val maxShortTtlMs: Long,
    private val noStoreUrlHandoffTtlMs: Long,
    private val prewarmAdaptiveMaxTtlMs: Long = DEFAULT_PREWARM_ADAPTIVE_MAX_TTL_MS,
    private val maxKnownSongs: Int = DEFAULT_MAX_KNOWN_SONGS,
    private val maxCachedStreams: Int = DEFAULT_MAX_CACHED_STREAMS,
) {
    private data class SongKey(val serverId: ServerId, val songId: String)

    private data class StreamCacheKey(
        val serverId: ServerId,
        val songId: String,
        val qualityTier: AudioQualityTier,
        val transcodeProfileKey: String,
        val timeOffsetSec: Int?,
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

    fun registerSong(song: Song) {
        if (!song.serverId.isPluginId || song.id.isBlank()) return
        synchronized(songLock) {
            knownSongs[SongKey(song.serverId, song.id)] = song
            while (knownSongs.size > maxKnownSongs) {
                knownSongs.remove(knownSongs.keys.first())
            }
        }
    }

    suspend fun resolveSong(serverId: ServerId, songId: String): Song {
        synchronized(songLock) {
            knownSongs[SongKey(serverId, songId)]
        }?.let { return it }

        val fromStore = runSuspendCatching { songLookup(serverId, songId) }.getOrNull()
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

    fun invalidateServer(serverId: ServerId? = null): List<Pair<ServerId, String>> =
        synchronized(streamCacheLock) {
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

    fun invalidateSong(serverId: ServerId, songId: String) {
        synchronized(streamCacheLock) {
            resolvedStreams.keys.removeIf { it.serverId == serverId && it.songId == songId }
            lastResolvedTelemetry.keys.removeIf { it.serverId == serverId && it.songId == songId }
        }
    }

    fun removeStream(request: PlaybackStreamRequest) {
        val key = request.toCacheKey()
        synchronized(streamCacheLock) {
            resolvedStreams.remove(key)
        }
    }

    fun peekFreshStream(request: PlaybackStreamRequest): ResolvedStreamMedia? {
        val key = request.toCacheKey()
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

    fun hasCacheBypassingStream(request: PlaybackStreamRequest): Boolean {
        val cached = peekFreshStream(request) ?: return false
        return !cached.allowAudioByteCache ||
            cached.drm != null ||
            cached.effectiveStreamFormat != StreamMediaFormat.PROGRESSIVE
    }

    fun peekTelemetry(request: PlaybackStreamRequest): ResolvedPluginStreamTelemetry? {
        val key = request.toCacheKey()
        return synchronized(streamCacheLock) { lastResolvedTelemetry[key] }
    }

    fun recordResolution(request: PlaybackStreamRequest, media: ResolvedStreamMedia) {
        val key = request.toCacheKey()
        recordResolvedTelemetry(key, media)
        cacheResolvedStream(key, media)
    }

    /**
     * Retains a pre-warmed adaptive (`HLS` / `DASH`) or DRM stream descriptor strictly in RAM
     * for up to `min(media.expiresAtMs ?: (now + 180s), now + 180s)` so transitioning to the
     * pre-warmed next track skips redundant stream resolution while still obeying all invalidation
     * hooks (auth change, logout, uninstall, force refresh, clear).
     */
    fun recordPrewarmedAdaptiveResolution(request: PlaybackStreamRequest, media: ResolvedStreamMedia) {
        if (media.isPreview || media.isSabr) return
        val isAdaptiveOrDrm = media.effectiveStreamFormat != StreamMediaFormat.PROGRESSIVE || media.drm != null
        if (!isAdaptiveOrDrm) return
        val key = request.toCacheKey()
        recordResolvedTelemetry(key, media)
        val now = nowMs()
        val ceiling = prewarmAdaptiveMaxTtlMs.coerceAtLeast(1_000L)
        val maxExpiry = now + ceiling
        val rawExpiry = media.expiresAtMs ?: maxExpiry
        val effectiveExpiry = minOf(rawExpiry, maxExpiry)
        if (effectiveExpiry <= now || media.isExpiredAt(now)) return
        synchronized(streamCacheLock) {
            resolvedStreams[key] = CachedPluginStream(
                media = media,
                effectiveExpiresAtMs = effectiveExpiry,
            )
            while (resolvedStreams.size > maxCachedStreams) {
                resolvedStreams.remove(resolvedStreams.keys.first())
            }
        }
    }

    fun clear() {
        synchronized(streamCacheLock) {
            resolvedStreams.clear()
            lastResolvedTelemetry.clear()
        }
        synchronized(songLock) {
            knownSongs.clear()
        }
    }

    private fun PlaybackStreamRequest.toCacheKey(): StreamCacheKey =
        StreamCacheKey(
            serverId = serverId,
            songId = songId,
            qualityTier = effectiveQualityTier,
            transcodeProfileKey = transcodeProfile.cacheKeySegment,
            timeOffsetSec = timeOffsetSec,
        )

    private fun recordResolvedTelemetry(key: StreamCacheKey, media: ResolvedStreamMedia) {
        val telemetry = ResolvedPluginStreamTelemetry(
            actualQuality = media.actualQuality,
            mimeType = media.mimeType?.trim()?.takeIf { it.isNotEmpty() },
            bitrateBps = media.bitrateBps?.takeIf { it > 0 },
            sampleRateHz = media.sampleRateHz?.takeIf { it > 0 },
            bitDepth = media.bitDepth?.takeIf { it > 0 },
            isPreview = media.isPreview,
            supportsTranscodeOffsetSeek = media.supportsTranscodeOffsetSeek,
            isServerTranscoded = media.isServerTranscoded,
            sourceFormat = media.sourceFormat?.trim()?.takeIf { it.isNotEmpty() },
        )
        synchronized(streamCacheLock) {
            lastResolvedTelemetry[key] = telemetry
            while (lastResolvedTelemetry.size > maxCachedStreams) {
                lastResolvedTelemetry.remove(lastResolvedTelemetry.keys.first())
            }
        }
    }

    private fun cacheResolvedStream(key: StreamCacheKey, media: ResolvedStreamMedia) {
        // Stateful SABR launch configs are strictly no-store (0s reuse) and never need the
        // progressive 30s single-open handoff cache.
        if (media.isSabr) {
            synchronized(streamCacheLock) {
                resolvedStreams.remove(key)
            }
            return
        }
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
            while (resolvedStreams.size > maxCachedStreams) {
                resolvedStreams.remove(resolvedStreams.keys.first())
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_KNOWN_SONGS: Int = 512
        const val DEFAULT_MAX_CACHED_STREAMS: Int = 128
        const val DEFAULT_PREWARM_ADAPTIVE_MAX_TTL_MS: Long = InMemoryAdaptivePrefetchCache.DEFAULT_MAX_TTL_MS
    }
}
