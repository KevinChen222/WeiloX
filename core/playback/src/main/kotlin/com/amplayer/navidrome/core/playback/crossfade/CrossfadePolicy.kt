package com.amplayer.navidrome.core.playback.crossfade

import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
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
     * Sequential album and same-source CUE transitions stay on the primary player's playlist, as
     * do transitions in Direct mode or with effects that the secondary player cannot reproduce.
     */
    fun resolveEffectiveCrossfadeSec(
        configuredDurationSec: Int,
        currentSong: Song?,
        nextSong: Song?,
        isShuffleEnabled: Boolean,
        repeatMode: RepeatMode = RepeatMode.OFF,
        directBypass: Boolean = false,
        hasSessionEqualizer: Boolean = false,
        isBitPerfectOutput: Boolean = false,
    ): Int {
        if (directBypass || hasSessionEqualizer || isBitPerfectOutput) return 0
        val clamped = configuredDurationSec.coerceIn(
            PlaybackSettings.MIN_CROSSFADE_DURATION_SEC,
            PlaybackSettings.MAX_CROSSFADE_DURATION_SEC,
        )
        if (clamped == 0) return 0
        if (repeatMode == RepeatMode.ONE) return 0
        if (currentSong == null || nextSong == null) return 0
        if (currentSong.isPodcastEpisode || nextSong.isPodcastEpisode) return 0

        if (isSameCueSource(currentSong, nextSong) ||
            shouldExemptAlbumTransition(currentSong, nextSong, isShuffleEnabled)
        ) {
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
        if (isShuffleEnabled || currentSong.serverId != nextSong.serverId) return false
        val currentAlbumId = currentSong.albumId?.takeIf { it.isNotBlank() } ?: return false
        if (currentAlbumId != nextSong.albumId) return false
        return isConsecutiveAlbumTrack(currentSong, nextSong)
    }

    internal fun isSameCueSource(currentSong: Song, nextSong: Song): Boolean {
        if (!currentSong.serverId.isLocalFolderId || currentSong.serverId != nextSong.serverId) return false
        val current = LocalCuePlaybackPath.decode(currentSong.path) ?: return false
        val next = LocalCuePlaybackPath.decode(nextSong.path) ?: return false
        return current.sourceUri == next.sourceUri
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
