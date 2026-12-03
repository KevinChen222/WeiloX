package com.amplayer.navidrome.ui.player

import androidx.lifecycle.ViewModel
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.media.SourceAudioTrackProbe
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

internal data class SongProbeCacheKey(
    val serverId: ServerId,
    val songId: String,
    val path: String?,
    val sizeBytes: Long?,
    val offlineMode: Boolean,
) {
    companion object {
        fun from(song: Song, offlineMode: Boolean): SongProbeCacheKey = SongProbeCacheKey(
            serverId = song.serverId,
            songId = song.id,
            path = song.path,
            sizeBytes = song.sizeBytes,
            offlineMode = offlineMode,
        )
    }
}

/**
 * Bounded per-song in-memory LRU cache for non-empty source audio track probe results.
 *
 * Empty results are never cached here so transient network failures, offline-mode misses prior
 * to download completion, and lower-layer cooldown expiry are never permanently shadowed.
 * All entries automatically invalidate whenever [currentGeneration] advances (e.g. after clearing
 * "Other Cache").
 */
internal class SourceProbeResultCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val currentGeneration: () -> Long = { 0L },
) {
    private var lastGeneration: Long = currentGeneration()
    private val entries = object : LinkedHashMap<SongProbeCacheKey, List<AudioTrackInfo>>(
        maxEntries,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<SongProbeCacheKey, List<AudioTrackInfo>>?,
        ): Boolean = size > maxEntries
    }

    @Synchronized
    fun generationSnapshot(): Long {
        syncGenerationLocked()
        return lastGeneration
    }

    @Synchronized
    fun get(key: SongProbeCacheKey): List<AudioTrackInfo>? {
        syncGenerationLocked()
        return entries[key]
    }

    @Synchronized
    fun put(key: SongProbeCacheKey, tracks: List<AudioTrackInfo>) {
        syncGenerationLocked()
        if (tracks.isEmpty()) return
        entries[key] = tracks
    }

    @Synchronized
    fun putIfGenerationMatches(
        key: SongProbeCacheKey,
        tracks: List<AudioTrackInfo>,
        expectedGeneration: Long,
    ) {
        syncGenerationLocked()
        if (tracks.isEmpty() || lastGeneration != expectedGeneration) return
        entries[key] = tracks
    }

    @Synchronized
    fun clear() {
        entries.clear()
        lastGeneration = currentGeneration()
    }

    @Synchronized
    fun size(): Int {
        syncGenerationLocked()
        return entries.size
    }

    private fun syncGenerationLocked() {
        val current = currentGeneration()
        if (current != lastGeneration) {
            entries.clear()
            lastGeneration = current
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 64
    }
}

/**
 * Pure gate + cache coordinator for on-demand source probing:
 * returns cached non-empty tracks if already probed in the current cache generation, never invokes
 * [fetch] when [shouldProbe] is `false`, and only remembers non-empty results whose generation
 * matches the snapshot taken before [fetch] started.
 */
internal suspend fun resolveOnDemandProbedTracks(
    song: Song?,
    offlineMode: Boolean,
    shouldProbe: Boolean,
    cache: SourceProbeResultCache,
    fetch: suspend (Song, Boolean) -> List<AudioTrackInfo>,
): List<AudioTrackInfo> {
    if (song == null) return emptyList()
    val key = SongProbeCacheKey.from(song, offlineMode)
    cache.get(key)?.let { return it }
    if (!shouldProbe) return emptyList()
    val startGeneration = cache.generationSnapshot()
    val probed = fetch(song, offlineMode)
    if (probed.isNotEmpty()) {
        cache.putIfGenerationMatches(key, probed, expectedGeneration = startGeneration)
    }
    return probed
}

@HiltViewModel
class PlayerSourceProbeViewModel internal constructor(
    private val fetchTracks: suspend (Song, Boolean) -> List<AudioTrackInfo>,
    private val otherCacheRepository: OtherCacheRepository? = null,
) : ViewModel() {

    @Inject
    constructor(
        sourceProbe: SourceAudioTrackProbe,
        otherCacheRepository: OtherCacheRepository,
    ) : this(
        fetchTracks = sourceProbe::tracks,
        otherCacheRepository = otherCacheRepository,
    )

    private val cache = SourceProbeResultCache(
        currentGeneration = { otherCacheRepository?.currentGeneration() ?: 0L },
    )

    internal fun cachedTracks(song: Song, offlineMode: Boolean): List<AudioTrackInfo>? =
        cache.get(SongProbeCacheKey.from(song, offlineMode))

    internal suspend fun tracksIfRequested(
        song: Song?,
        offlineMode: Boolean,
        shouldProbe: Boolean,
    ): List<AudioTrackInfo> = resolveOnDemandProbedTracks(
        song = song,
        offlineMode = offlineMode,
        shouldProbe = shouldProbe,
        cache = cache,
        fetch = fetchTracks,
    )

    suspend fun tracks(song: Song, offlineMode: Boolean): List<AudioTrackInfo> =
        tracksIfRequested(song = song, offlineMode = offlineMode, shouldProbe = true)
}
