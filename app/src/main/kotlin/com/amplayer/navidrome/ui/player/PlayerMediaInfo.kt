package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProbe
import com.amplayer.navidrome.data.NowPlayingBadgeMode

@Immutable
internal data class PlayerMediaInfo(
    val badgeLabel: String,
    val isAtmos: Boolean,
    val sourceRows: List<SignalPathRow> = emptyList(),
    val decoderRows: List<SignalPathRow> = emptyList(),
    val sourceEvidence: List<Int> = emptyList(),
    val isLosslessBadge: Boolean = false,
    val isSourceLossless: Boolean = false,
)

@Composable
internal fun rememberPlayerMediaInfo(
    song: Song?,
    playbackState: PlaybackUiState,
    shouldProbeSource: Boolean = false,
    includeDetails: Boolean = shouldProbeSource,
    badgeMode: NowPlayingBadgeMode = NowPlayingBadgeMode.Default,
): PlayerMediaInfo {
    val probe: PlayerSourceProbeViewModel = viewModel()
    val hiResLosslessLabel = stringResource(R.string.player_badge_hi_res_lossless)
    val losslessLabel = stringResource(R.string.player_badge_lossless)
    val defaultAudioBadgeLabel = stringResource(R.string.player_badge_audio_default)
    val cachedTracks = remember(song?.serverId, song?.id, song?.path, song?.sizeBytes, playbackState.offlineMode) {
        song?.let { probe.cachedTracks(it, playbackState.offlineMode) }
    }
    // Keying the state by song identity clears stale results synchronously across track changes,
    // while deferring remote HTTP M4A/ISO Range probes until the audio quality dialog is opened.
    val tracks by key(song?.serverId, song?.id, song?.path, song?.sizeBytes, playbackState.offlineMode) {
        produceState<List<AudioTrackInfo>>(
            initialValue = cachedTracks.orEmpty(),
            key1 = shouldProbeSource,
        ) {
            if (song != null && shouldProbeSource) {
                value = probe.tracksIfRequested(
                    song = song,
                    offlineMode = playbackState.offlineMode,
                    shouldProbe = true,
                )
            }
        }
    }
    val current = song != null && song.serverId == playbackState.currentSong?.serverId &&
        song.id == playbackState.currentSong?.id
    val telemetry = playbackState.currentAudioTelemetry().takeIf { current }
    val original = song?.serverId?.isLocalFolderId == true || telemetry?.isSourceOriginal == true
    val sourceInput = telemetry?.input.takeIf { original }
    val activeTranscodeProfile = playbackState.activeTranscodeProfile.takeIf {
        current && !song.serverId.isLocalFolderId
    }
    return remember(
        song,
        tracks,
        telemetry,
        sourceInput,
        activeTranscodeProfile,
        includeDetails,
        badgeMode,
        hiResLosslessLabel,
        losslessLabel,
        defaultAudioBadgeLabel,
    ) {
        val track = if (sourceInput == null && tracks.size == 1) tracks.single() else {
            AudioTrackProbe.matchCurrentTrack(tracks, sourceInput?.formatId, sourceInput?.mimeType,
                sourceInput?.sampleRateHz, sourceInput?.channelCount)
        }
        playerMediaInfo(
            song = song,
            track = track,
            sourceInput = sourceInput,
            telemetry = telemetry,
            activeTranscodeProfile = activeTranscodeProfile,
            includeDetails = includeDetails,
            badgeMode = badgeMode,
            hiResLosslessLabel = hiResLosslessLabel,
            losslessLabel = losslessLabel,
            defaultBadgeLabel = defaultAudioBadgeLabel,
        )
    }
}
