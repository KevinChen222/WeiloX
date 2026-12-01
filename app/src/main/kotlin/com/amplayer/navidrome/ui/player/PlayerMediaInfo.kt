package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProbe

internal data class PlayerMediaInfo(
    val badgeLabel: String,
    val isAtmos: Boolean,
    val sourceRows: List<Pair<String, String>>,
    val decoderRows: List<Pair<String, String>>,
)

@Composable
internal fun rememberPlayerMediaInfo(song: Song?, playbackState: PlaybackUiState): PlayerMediaInfo {
    val probe: PlayerSourceProbeViewModel = viewModel()
    // Keying the state itself also clears the old result synchronously across track changes.
    val tracks by key(song?.serverId, song?.id, song?.path, song?.sizeBytes, playbackState.offlineMode) {
        produceState<List<AudioTrackInfo>>(emptyList()) {
            if (song != null) value = probe.tracks(song, playbackState.offlineMode)
        }
    }
    val current = song != null && song.serverId == playbackState.currentSong?.serverId &&
        song.id == playbackState.currentSong?.id
    val telemetry = playbackState.audioTelemetry.takeIf { current }
    val original = song?.serverId?.isLocalFolderId == true || telemetry?.isSourceOriginal == true
    val sourceInput = telemetry?.input.takeIf { original }
    val appliedGainDb = playbackState.activeStreamSpec?.appliedReplayGainDb.takeIf { current && telemetry != null }
    val activeTranscodeProfile = playbackState.activeTranscodeProfile.takeIf {
        current && song?.serverId?.isLocalFolderId != true
    }
    return remember(song, tracks, telemetry, sourceInput, appliedGainDb, activeTranscodeProfile) {
        val track = if (sourceInput == null && tracks.size == 1) tracks.single() else {
            AudioTrackProbe.matchCurrentTrack(tracks, sourceInput?.formatId, sourceInput?.mimeType,
                sourceInput?.sampleRateHz, sourceInput?.channelCount)
        }
        playerMediaInfo(
            song = song,
            track = track,
            sourceInput = sourceInput,
            telemetry = telemetry,
            appliedGainDb = appliedGainDb,
            activeTranscodeProfile = activeTranscodeProfile,
        )
    }
}
