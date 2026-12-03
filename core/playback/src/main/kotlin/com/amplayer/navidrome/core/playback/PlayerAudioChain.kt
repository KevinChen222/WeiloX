package com.amplayer.navidrome.core.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.playback.dsp.ReplayGainAudioProcessor

/** The processor installed on this player's sink. Never shared with another player. */
@UnstableApi
internal data class PlayerAudioChain(val player: ExoPlayer, val replayGain: ReplayGainAudioProcessor)
