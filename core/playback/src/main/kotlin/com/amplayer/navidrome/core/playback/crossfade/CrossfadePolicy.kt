package com.amplayer.navidrome.core.playback.crossfade

import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import kotlin.math.pow

/**
 * Apple Music-style crossfade decision policy with automatic sequential album exemption
 * and logarithmic volume ramp curves (M2.6).
 */
object CrossfadePolicy {
    private const val MIN_GAIN_DB: Double = -48.0
    private val MIN_LINEAR: Double = 10.0.pow(MIN_GAIN_DB / 20.0)

    /**
     * Resolves the effective crossfade duration (in seconds) for the transition from
     * [currentSong] to [nextSong].
     *
     * Smart Album Exemption: when shuffle is OFF and [currentSong] and [nextSong] belong to the
     * same album in consecutive track order, crossfade is automatically bypassed (returns `0`)
     * so ExoPlayer performs sample-accurate Gapless playback.
     */
    fun resolveEffectiveCrossfadeSec(
        configuredDurationSec: Int,
        currentSong: Song?,
        nextSong: Song?,
        isShuffleEnabled: Boolean,
        repeatMode: RepeatMode = RepeatMode.OFF,
    ): Int {
        val clamped = configuredDurationSec.coerceIn(
            PlaybackSettings.MIN_CROSSFADE_DURATION_SEC,
            PlaybackSettings.MAX_CROSSFADE_DURATION_SEC,
        )
        if (clamped == 0) return 0
        if (repeatMode == RepeatMode.ONE) return 0
        if (currentSong == null || nextSong == null) return 0

        if (shouldExemptAlbumTransition(currentSong, nextSong, isShuffleEnabled)) {
            return 0
        }
        return clamped
    }

    /**
     * Returns true when the transition is a sequential album playback step that must preserve
     * Gapless album continuity instead of crossfading.
     */
    fun shouldExemptAlbumTransition(
        currentSong: Song,
        nextSong: Song,
        isShuffleEnabled: Boolean,
    ): Boolean {
        if (isShuffleEnabled) return false
        val currentAlbumId = currentSong.albumId?.takeIf { it.isNotBlank() } ?: return false
        if (currentAlbumId != nextSong.albumId) return false
        return isConsecutiveAlbumTrack(currentSong, nextSong)
    }

    fun isConsecutiveAlbumTrack(
        currentSong: Song,
        nextSong: Song,
    ): Boolean {
        val currentTrack = currentSong.trackNumber ?: return false
        val nextTrack = nextSong.trackNumber ?: return false
        if (currentSong.discNumber == nextSong.discNumber) {
            return nextTrack == currentTrack + 1
        }
        return nextSong.discNumber == currentSong.discNumber + 1 && nextTrack == 1
    }

    /**
     * Logarithmic fade-in gain curve mapped over [progress] in `0f..1f`.
     * Returns `0f` at `progress = 0f` and `1f` at `progress = 1f`.
     */
    fun logarithmicFadeInGain(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f).toDouble()
        if (p <= 0.0) return 0f
        if (p >= 1.0) return 1f
        val db = MIN_GAIN_DB * (1.0 - p)
        val raw = 10.0.pow(db / 20.0)
        val normalized = (raw - MIN_LINEAR) / (1.0 - MIN_LINEAR)
        return normalized.toFloat().coerceIn(0f, 1f)
    }

    /**
     * Logarithmic fade-out gain curve mapped over [progress] in `0f..1f`.
     * Returns `1f` at `progress = 0f` and `0f` at `progress = 1f`.
     */
    fun logarithmicFadeOutGain(progress: Float): Float =
        logarithmicFadeInGain(1f - progress.coerceIn(0f, 1f))
}
