package com.amplayer.navidrome.ui.player

import androidx.lifecycle.ViewModel
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.media.SourceAudioTrackProbe
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class PlayerSourceProbeViewModel @Inject constructor(
    private val sourceProbe: SourceAudioTrackProbe,
) : ViewModel() {
    suspend fun tracks(song: Song, offlineMode: Boolean): List<AudioTrackInfo> =
        sourceProbe.tracks(song, offlineMode)
}
