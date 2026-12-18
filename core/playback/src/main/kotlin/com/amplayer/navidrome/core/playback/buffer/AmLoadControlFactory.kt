package com.amplayer.navidrome.core.playback.buffer

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.playback.PlaybackModuleContract

/**
 * Creates Media3 [LoadControl] instances enforcing the configured [AudioBufferProfile]
 * ceiling (12 MB standard or 32 MB hi-res resilient) and radio-friendly buffering window (M2.2).
 */
@UnstableApi
object AmLoadControlFactory {
    const val TARGET_BUFFER_BYTES: Int = PlaybackModuleContract.AUDIO_BUFFER_TARGET_BYTES
    const val MIN_BUFFER_MS: Int = 15_000
    const val MAX_BUFFER_MS: Int = 60_000
    const val BUFFER_FOR_PLAYBACK_MS: Int = 900
    const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS: Int = 3_000
    const val PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS: Boolean = false

    fun create(profile: AudioBufferProfile = AudioBufferProfile.STANDARD): LoadControl =
        DefaultLoadControl.Builder()
            .setTargetBufferBytes(profile.targetBufferBytes)
            .setBufferDurationsMs(
                profile.minBufferMs,
                profile.maxBufferMs,
                profile.bufferForPlaybackMs,
                profile.bufferForPlaybackAfterRebufferMs,
            )
            .setPrioritizeTimeOverSizeThresholds(PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS)
            .build()
}
