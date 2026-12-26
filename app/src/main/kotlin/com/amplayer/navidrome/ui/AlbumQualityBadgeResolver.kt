package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProfile

/**
 * Resolves single or dual Apple Music-style album quality badges (e.g. `Dolby Atmos · Lossless`
 * or `Dolby Atmos · Hi-Res Lossless`) while preserving single-badge behavior when only one applies.
 */
internal object AlbumQualityBadgeResolver {

    private val ATMOS_TRACK_PROFILES = setOf(
        AudioTrackProfile.EAC3_JOC,
        AudioTrackProfile.AC4_IMS,
        AudioTrackProfile.AC4_A_JOC,
    )

    fun resolve(
        songs: List<Song>,
        primaryResolvedBadge: AudioQualityBadge?,
        probedTracksBySongId: Map<String, AudioTrackInfo> = emptyMap(),
        album: Album? = null,
    ): List<AudioQualityBadge> {
        val primaryIsAtmos = primaryResolvedBadge is AudioQualityBadge.DolbyAtmos
        val allSongsSpatial = songs.isNotEmpty() && songs.all { song ->
            val probed = probedTracksBySongId[song.id]
            song.hasSpatialAudio ||
                (probed != null && (probed.dolbyAtmos == true || probed.profile in ATMOS_TRACK_PROFILES))
        }
        val albumTraits = album?.audioTraits
        val hasSpatial = primaryIsAtmos || allSongsSpatial || albumTraits?.hasDolbyAtmos == true

        val secondaryLossless: AudioQualityBadge? = if (primaryResolvedBadge?.isLossless == true) {
            primaryResolvedBadge
        } else {
            val songsHaveHiRes = songs.any { it.isEffectiveHiRes || it.audioTraits.hasHiRes }
            val songsHaveLossless = songsHaveHiRes || songs.any { it.isLosslessAudio || it.audioTraits.hasLossless }
            val albumHasHiRes = albumTraits?.hasHiRes == true
            val albumHasLossless = albumHasHiRes || albumTraits?.hasLossless == true
            when {
                songsHaveHiRes || (songs.isEmpty() && albumHasHiRes) -> AudioQualityBadge.HiResLossless
                songsHaveLossless || (songs.isEmpty() && albumHasLossless) -> AudioQualityBadge.Lossless
                else -> null
            }
        }

        if (hasSpatial) {
            return if (secondaryLossless != null) {
                listOf(AudioQualityBadge.DolbyAtmos, secondaryLossless)
            } else {
                listOf(AudioQualityBadge.DolbyAtmos)
            }
        }

        return when {
            primaryResolvedBadge != null -> listOf(primaryResolvedBadge)
            secondaryLossless != null -> listOf(secondaryLossless)
            else -> emptyList()
        }
    }
}
