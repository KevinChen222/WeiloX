package com.amplayer.navidrome.core.playback.buffer

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import com.amplayer.navidrome.core.playback.PlaybackModuleContract

/**
 * Creates Media3 [LoadControl] instances enforcing the strict 12 MB audio buffer ceiling
 * and 15s-60s radio-friendly buffering window (M2.2).
 */
@UnstableApi
object AmLoadControlFactory {
    const val TARGET_BUFFER_BYTES: Int = PlaybackModuleContract.AUDIO_BUFFER_TARGET_BYTES
    const val MIN_BUFFER_MS: Int = 15_000
    const val MAX_BUFFER_MS: Int = 60_000
    const val BUFFER_FOR_PLAYBACK_MS: Int = 1_500
    const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS: Int = 3_000
    const val PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS: Boolean = false

    fun create(): LoadControl = DefaultLoadControl.Builder()
        .setTargetBufferBytes(TARGET_BUFFER_BYTES)
        .setBufferDurationsMs(
            MIN_BUFFER_MS,
            MAX_BUFFER_MS,
            BUFFER_FOR_PLAYBACK_MS,
            BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
        )
        .setPrioritizeTimeOverSizeThresholds(PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS)
        .build()
}
