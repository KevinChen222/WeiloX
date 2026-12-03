package com.amplayer.navidrome.core.playback.crossfade

import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadePolicyTest {

    private val serverId = ServerId("srv-1")

    private fun track(
        id: String,
        albumId: String?,
        trackNumber: Int?,
        discNumber: Int = 1,
    ): Song = Song(
        id = id,
        serverId = serverId,
        title = "Track $id",
        albumId = albumId,
        displayArtist = "Artist",
        trackNumber = trackNumber,
        discNumber = discNumber,
        durationMs = 200_000L,
    )

    @Test
    fun sequentialSameAlbumTracks_automaticallyExemptCrossfadeForGapless() {
        val track1 = track("t1", albumId = "alb-dark-side", trackNumber = 1, discNumber = 1)
        val track2 = track("t2", albumId = "alb-dark-side", trackNumber = 2, discNumber = 1)
        val disc2Track1 = track("t3", albumId = "alb-dark-side", trackNumber = 1, discNumber = 2)

        assertEquals(
            0,
            CrossfadePolicy.resolveEffectiveCrossfadeSec(
                configuredDurationSec = 6,
                currentSong = track1,
                nextSong = track2,
                isShuffleEnabled = false,
            ),
        )
        // Sequential disc transition (disc 1 -> disc 2 track 1) is also exempted.
        assertEquals(
            0,
            CrossfadePolicy.resolveEffectiveCrossfadeSec(
                configuredDurationSec = 6,
                currentSong = track2,
                nextSong = disc2Track1,
                isShuffleEnabled = false,
            ),
        )
    }

    @Test
    fun shuffleEnabledOrPlaylistDifferentAlbums_enablesConfiguredCrossfade() {
        val albumTrack1 = track("t1", albumId = "alb-1", trackNumber = 1)
        val albumTrack2 = track("t2", albumId = "alb-1", trackNumber = 2)
        val otherAlbumTrack = track("t3", albumId = "alb-2", trackNumber = 2)
        val nonConsecutiveSameAlbum = track("t5", albumId = "alb-1", trackNumber = 5)

        // Shuffle ON -> crossfade applies even between consecutive album tracks
        assertEquals(
            8,
            CrossfadePolicy.resolveEffectiveCrossfadeSec(
                configuredDurationSec = 8,
                currentSong = albumTrack1,
                nextSong = albumTrack2,
                isShuffleEnabled = true,
            ),
        )

        // Different albums (playlist / radio) -> crossfade applies
        assertEquals(
            8,
            CrossfadePolicy.resolveEffectiveCrossfadeSec(
                configuredDurationSec = 8,
                currentSong = albumTrack1,
                nextSong = otherAlbumTrack,
                isShuffleEnabled = false,
            ),
        )

        // Same album but skipped track (1 -> 5) -> crossfade applies
        assertEquals(
            8,
            CrossfadePolicy.resolveEffectiveCrossfadeSec(
                configuredDurationSec = 8,
                currentSong = albumTrack1,
                nextSong = nonConsecutiveSameAlbum,
                isShuffleEnabled = false,
            ),
        )

        // RepeatMode.ONE -> crossfade disabled
        assertEquals(
            0,
            CrossfadePolicy.resolveEffectiveCrossfadeSec(
                configuredDurationSec = 8,
                currentSong = albumTrack1,
                nextSong = otherAlbumTrack,
                isShuffleEnabled = false,
                repeatMode = RepeatMode.ONE,
            ),
        )
    }

    @Test
    fun directSessionEqAndSameSourceCueUseThePrimaryPlaylist() {
        val first = track("one", "album-1", 1)
        val second = track("two", "album-2", 1)
        assertEquals(0, CrossfadePolicy.resolveEffectiveCrossfadeSec(5, first, second, true, directBypass = true))
        assertEquals(0, CrossfadePolicy.resolveEffectiveCrossfadeSec(5, first, second, true, hasSessionEqualizer = true))

        val local = ServerId("local:cue")
        val uri = "content://documents/disc.flac"
        val cue1 = first.copy(serverId = local, path = LocalCuePlaybackPath(uri, 0, 1_013).encode())
        val cue2 = second.copy(serverId = local, path = LocalCuePlaybackPath(uri, 1_013, null).encode())
        assertEquals(0, CrossfadePolicy.resolveEffectiveCrossfadeSec(5, cue1, cue2, true))
        assertEquals(5, CrossfadePolicy.resolveEffectiveCrossfadeSec(5, cue1, second, true))
        assertEquals(5, CrossfadePolicy.resolveEffectiveCrossfadeSec(5, first, second.copy(
            albumId = first.albumId, trackNumber = 2, serverId = ServerId("another-server"),
        ), false))
    }

    @Test
    fun logarithmicCurves_areBoundedAndMonotonic() {
        assertEquals(0f, CrossfadePolicy.logarithmicFadeInGain(0f), 1e-6f)
        assertEquals(1f, CrossfadePolicy.logarithmicFadeInGain(1f), 1e-6f)
        assertEquals(1f, CrossfadePolicy.logarithmicFadeOutGain(0f), 1e-6f)
        assertEquals(0f, CrossfadePolicy.logarithmicFadeOutGain(1f), 1e-6f)

        var prevIn = -1f
        var prevOut = 2f
        for (i in 0..20) {
            val p = i / 20f
            val gainIn = CrossfadePolicy.logarithmicFadeInGain(p)
            val gainOut = CrossfadePolicy.logarithmicFadeOutGain(p)
            assertTrue(gainIn >= prevIn)
            assertTrue(gainOut <= prevOut)
            prevIn = gainIn
            prevOut = gainOut
        }
    }
}
