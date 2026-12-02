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

/**
 * Pure-Kotlin state coordinator for album detail audio-quality probing.
 *
 * Enforces:
 * - 5-field probe identity (`serverId`, `songId`, `path`, `sizeBytes`, `offlineMode`) via [SongProbeCacheKey]
 * - Zero-flicker synchronous cache hits with zero extra probe calls
 * - Zoom-transition gating (`!isZoomTransitioning`) so remote probing never runs mid-transition
 * - Cancellation and stale-result rejection when switching albums or toggling offline mode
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
    private var lastProbedTracks: List<AudioTrackInfo> = emptyList()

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
            lastProbedTracks = emptyList()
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

        val cached = cachedTracks(candidate, offlineMode)
        if (cached != null) {
            activeProbeJob?.cancel()
            activeProbeJob = null
            lastResolvedKey = key
            lastProbedTracks = cached
            _snapshot.value = AlbumQualityProbeSnapshot(
                key = key,
                badge = resolveAlbumQualityBadgeForProbedTracks(
                    songs = songs,
                    candidateSongId = candidate.id,
                    probedTracks = cached,
                ),
                hasResolved = true,
            )
            return
        }

        if (lastResolvedKey == key) {
            _snapshot.value = AlbumQualityProbeSnapshot(
                key = key,
                badge = resolveAlbumQualityBadgeForProbedTracks(
                    songs = songs,
                    candidateSongId = candidate.id,
                    probedTracks = lastProbedTracks,
                ),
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
        val expectedSongId = candidate.id
        activeProbeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val probed = probeTracks(candidate, offlineMode)
            if (activeKey == expectedKey) {
                lastResolvedKey = expectedKey
                lastProbedTracks = probed
                _snapshot.value = AlbumQualityProbeSnapshot(
                    key = expectedKey,
                    badge = resolveAlbumQualityBadgeForProbedTracks(
                        songs = activeSongs,
                        candidateSongId = expectedSongId,
                        probedTracks = probed,
                    ),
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
    val cachedProbedTracks = remember(probeKey, cachedTracks) {
        probeCandidate?.let { cachedTracks(it, offlineMode) }
    }
    val immediateBadge = remember(songs, probeCandidate?.id, cachedProbedTracks) {
        resolveAlbumQualityBadgeForProbedTracks(
            songs = songs,
            candidateSongId = probeCandidate?.id,
            probedTracks = cachedProbedTracks.orEmpty(),
        )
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
