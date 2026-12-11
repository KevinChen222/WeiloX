package com.amplayer.navidrome.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.ui.player.SongProbeCacheKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val MAX_OPAQUE_ATMOS_VERIFY_SONGS: Int = 24

internal data class AlbumQualityProbeSnapshot(
    val key: SongProbeCacheKey? = null,
    val badge: AudioQualityBadge? = null,
    val hasResolved: Boolean = false,
)

internal fun resolveAlbumQualityBadgeForProbedTracks(
    songs: List<Song>,
    candidateSongId: String?,
    probedTracks: List<AudioTrackInfo>,
): AudioQualityBadge? {
    val selectedTrack = AlbumMetadataFormatter.selectPrimaryProbedTrack(probedTracks)
    val probedBySongId = if (candidateSongId != null && selectedTrack != null) {
        mapOf(candidateSongId to selectedTrack)
    } else {
        emptyMap()
    }
    return AlbumMetadataFormatter.resolveAlbumQualityBadge(songs, probedBySongId)
}

private fun collectCachedProbedTracksBySongId(
    songs: List<Song>,
    offlineMode: Boolean,
    cachedTracks: (song: Song, offlineMode: Boolean) -> List<AudioTrackInfo>?,
): Map<String, AudioTrackInfo> {
    var result: MutableMap<String, AudioTrackInfo>? = null
    for (song in songs) {
        val cached = cachedTracks(song, offlineMode) ?: continue
        val primary = AlbumMetadataFormatter.selectPrimaryProbedTrack(cached) ?: continue
        if (result == null) result = HashMap()
        result[song.id] = primary
    }
    return result ?: emptyMap()
}

private fun remainingOpaqueAtmosVerifyCandidates(
    songs: List<Song>,
    primarySong: Song,
    primaryTrack: AudioTrackInfo?,
    probedBySongId: Map<String, AudioTrackInfo>,
): List<Song> {
    if (primaryTrack == null) return emptyList()
    if (AlbumMetadataFormatter.resolveSongQualityBadge(primarySong, primaryTrack) !is AudioQualityBadge.DolbyAtmos) {
        return emptyList()
    }
    if (songs.size !in 2..MAX_OPAQUE_ATMOS_VERIFY_SONGS) return emptyList()
    val hasKnownNonDolby = songs.any { song ->
        val probed = probedBySongId[song.id]
        if (probed != null) {
            AlbumMetadataFormatter.resolveSongQualityBadge(song, probed) !is AudioQualityBadge.DolbyAtmos
        } else {
            song.sourceQualityBadge !is AudioQualityBadge.DolbyAtmos &&
                !AlbumMetadataFormatter.isOpaqueIsoContainer(song)
        }
    }
    if (hasKnownNonDolby) return emptyList()
    return songs.filter { song ->
        song.id != primarySong.id &&
            song.id !in probedBySongId &&
            AlbumMetadataFormatter.isOpaqueIsoContainer(song)
    }
}

/**
 * Pure-Kotlin state coordinator for album detail audio-quality probing.
 *
 * Enforces:
 * - 5-field probe identity (`serverId`, `songId`, `path`, `sizeBytes`, `offlineMode`) via [SongProbeCacheKey]
 * - Zero-flicker synchronous cache hits with zero extra probe calls
 * - Zoom-transition gating (`!isZoomTransitioning`) so remote probing never runs mid-transition
 * - Cancellation and stale-result rejection when switching albums or toggling offline mode
 * - All-Dolby verification across opaque ISO containers when the primary candidate probes as Dolby Atmos
 */
internal class AlbumQualityProbeCoordinator(
    private val scope: CoroutineScope,
    private val cachedTracks: (song: Song, offlineMode: Boolean) -> List<AudioTrackInfo>?,
    private val probeTracks: suspend (song: Song, offlineMode: Boolean) -> List<AudioTrackInfo>,
) {
    private val _snapshot = MutableStateFlow(AlbumQualityProbeSnapshot())
    val snapshot: StateFlow<AlbumQualityProbeSnapshot> = _snapshot.asStateFlow()

    val currentBadge: AudioQualityBadge?
        get() = _snapshot.value.badge

    private var activeKey: SongProbeCacheKey? = null
    private var activeSongs: List<Song> = emptyList()
    private var activeProbeJob: Job? = null
    private var lastResolvedKey: SongProbeCacheKey? = null
    private var lastProbedBySongId: Map<String, AudioTrackInfo> = emptyMap()

    fun update(
        songs: List<Song>,
        offlineMode: Boolean,
        isZoomTransitioning: Boolean,
    ) {
        val candidate = AlbumMetadataFormatter.selectSongForQualityProbe(songs)
        val key = candidate?.let { SongProbeCacheKey.from(it, offlineMode) }

        if (key != activeKey) {
            activeProbeJob?.cancel()
            activeProbeJob = null
            activeKey = key
            lastResolvedKey = null
            lastProbedBySongId = emptyMap()
        }
        activeSongs = songs

        if (candidate == null || key == null) {
            activeProbeJob?.cancel()
            activeProbeJob = null
            _snapshot.value = AlbumQualityProbeSnapshot(
                key = null,
                badge = AlbumMetadataFormatter.resolveAlbumQualityBadge(songs),
                hasResolved = true,
            )
            return
        }

        val cachedPrimary = cachedTracks(candidate, offlineMode)
        if (cachedPrimary != null) {
            val cachedBySongId = collectCachedProbedTracksBySongId(songs, offlineMode, cachedTracks)
            val primarySelected = AlbumMetadataFormatter.selectPrimaryProbedTrack(cachedPrimary)
            val remainingForAtmos = remainingOpaqueAtmosVerifyCandidates(
                songs = songs,
                primarySong = candidate,
                primaryTrack = primarySelected,
                probedBySongId = cachedBySongId,
            )
            if (remainingForAtmos.isEmpty()) {
                activeProbeJob?.cancel()
                activeProbeJob = null
                lastResolvedKey = key
                lastProbedBySongId = cachedBySongId
                _snapshot.value = AlbumQualityProbeSnapshot(
                    key = key,
                    badge = AlbumMetadataFormatter.resolveAlbumQualityBadge(songs, cachedBySongId),
                    hasResolved = true,
                )
                return
            }
            _snapshot.value = AlbumQualityProbeSnapshot(
                key = key,
                badge = AlbumMetadataFormatter.resolveAlbumQualityBadge(songs, cachedBySongId),
                hasResolved = true,
            )
            if (isZoomTransitioning) {
                activeProbeJob?.cancel()
                activeProbeJob = null
                return
            }
            if (activeProbeJob?.isActive == true) return
            val expectedKey = key
            activeProbeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val merged = cachedBySongId.toMutableMap()
                for (other in remainingForAtmos) {
                    val probed = probeTracks(other, offlineMode)
                    val selected = AlbumMetadataFormatter.selectPrimaryProbedTrack(probed)
                    if (selected != null) {
                        merged[other.id] = selected
                        if (AlbumMetadataFormatter.resolveSongQualityBadge(other, selected) !is AudioQualityBadge.DolbyAtmos) {
                            break
                        }
                    } else {
                        break
                    }
                }
                if (activeKey == expectedKey) {
                    lastResolvedKey = expectedKey
                    lastProbedBySongId = merged
                    _snapshot.value = AlbumQualityProbeSnapshot(
                        key = expectedKey,
                        badge = AlbumMetadataFormatter.resolveAlbumQualityBadge(activeSongs, merged),
                        hasResolved = true,
                    )
                }
            }
            return
        }

        if (lastResolvedKey == key) {
            _snapshot.value = AlbumQualityProbeSnapshot(
                key = key,
                badge = AlbumMetadataFormatter.resolveAlbumQualityBadge(songs, lastProbedBySongId),
                hasResolved = true,
            )
            return
        }

        _snapshot.value = AlbumQualityProbeSnapshot(
            key = key,
            badge = AlbumMetadataFormatter.resolveAlbumQualityBadge(songs),
            hasResolved = true,
        )

        if (isZoomTransitioning) {
            activeProbeJob?.cancel()
            activeProbeJob = null
            return
        }

        if (activeProbeJob?.isActive == true) {
            return
        }

        val expectedKey = key
        activeProbeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val probed = probeTracks(candidate, offlineMode)
            if (activeKey != expectedKey) return@launch
            val merged = collectCachedProbedTracksBySongId(activeSongs, offlineMode, cachedTracks).toMutableMap()
            val primarySelected = AlbumMetadataFormatter.selectPrimaryProbedTrack(probed)
            if (primarySelected != null) {
                merged[candidate.id] = primarySelected
            }
            val remainingForAtmos = remainingOpaqueAtmosVerifyCandidates(
                songs = activeSongs,
                primarySong = candidate,
                primaryTrack = primarySelected,
                probedBySongId = merged,
            )
            for (other in remainingForAtmos) {
                if (activeKey != expectedKey) return@launch
                val otherProbed = cachedTracks(other, offlineMode) ?: probeTracks(other, offlineMode)
                val otherSelected = AlbumMetadataFormatter.selectPrimaryProbedTrack(otherProbed)
                if (otherSelected != null) {
                    merged[other.id] = otherSelected
                    if (AlbumMetadataFormatter.resolveSongQualityBadge(other, otherSelected) !is AudioQualityBadge.DolbyAtmos) {
                        break
                    }
                } else {
                    break
                }
            }
            if (activeKey == expectedKey) {
                lastResolvedKey = expectedKey
                lastProbedBySongId = merged
                _snapshot.value = AlbumQualityProbeSnapshot(
                    key = expectedKey,
                    badge = AlbumMetadataFormatter.resolveAlbumQualityBadge(activeSongs, merged),
                    hasResolved = true,
                )
            }
        }
    }

    fun cancel() {
        activeProbeJob?.cancel()
        activeProbeJob = null
    }
}

@Composable
internal fun rememberAlbumQualityBadge(
    songs: List<Song>,
    offlineMode: Boolean,
    isZoomTransitioning: Boolean,
    cachedTracks: (song: Song, offlineMode: Boolean) -> List<AudioTrackInfo>?,
    probeTracks: suspend (song: Song, offlineMode: Boolean) -> List<AudioTrackInfo>,
): AudioQualityBadge? {
    val probeCandidate = remember(songs) {
        AlbumMetadataFormatter.selectSongForQualityProbe(songs)
    }
    val probeKey = remember(
        probeCandidate?.serverId,
        probeCandidate?.id,
        probeCandidate?.path,
        probeCandidate?.sizeBytes,
        offlineMode,
    ) {
        probeCandidate?.let { SongProbeCacheKey.from(it, offlineMode) }
    }
    val cachedBySongId = remember(songs, probeKey, offlineMode, cachedTracks) {
        collectCachedProbedTracksBySongId(songs, offlineMode, cachedTracks)
    }
    val immediateBadge = remember(songs, cachedBySongId) {
        AlbumMetadataFormatter.resolveAlbumQualityBadge(songs, cachedBySongId)
    }

    val scope = rememberCoroutineScope()
    val coordinator = remember(scope, cachedTracks, probeTracks) {
        AlbumQualityProbeCoordinator(
            scope = scope,
            cachedTracks = cachedTracks,
            probeTracks = probeTracks,
        )
    }
    DisposableEffect(coordinator) {
        onDispose { coordinator.cancel() }
    }
    LaunchedEffect(coordinator, songs, offlineMode, isZoomTransitioning) {
        coordinator.update(
            songs = songs,
            offlineMode = offlineMode,
            isZoomTransitioning = isZoomTransitioning,
        )
    }

    val snapshot by coordinator.snapshot.collectAsState()
    return if (probeKey != null && snapshot.hasResolved && snapshot.key == probeKey) {
        snapshot.badge
    } else {
        immediateBadge
    }
}
