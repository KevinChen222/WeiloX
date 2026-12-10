package com.amplayer.navidrome.core.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.playback.dsp.DspProcessorChain
import com.amplayer.navidrome.core.playback.dsp.ReplayGainAudioProcessor

/** The processor chain installed on this player's sink. Never shared with another player. */
@UnstableApi
internal data class PlayerAudioChain(
    val player: ExoPlayer,
    val dspChain: DspProcessorChain,
    val audioAnalytics: PlaybackAudioAnalytics? = null,
    val decoderRetry: AudioDecoderRetryState? = null,
) {
    constructor(player: ExoPlayer, replayGain: ReplayGainAudioProcessor) :
        this(player, DspProcessorChain(replayGain))

    val replayGain: ReplayGainAudioProcessor
        get() = dspChain.replayGain
}
