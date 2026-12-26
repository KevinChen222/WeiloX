package com.amplayer.navidrome.core.model

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicModelsTest {

    private val serverId = ServerId("srv-main")

    @Test
    fun songPreservesMultiValueArtistsAndImmutableCollections() {
        val mutableArtists = mutableListOf(
            ArtistRef(id = "art-1", name = "Daft Punk"),
            ArtistRef(id = "art-2", name = "Pharrell Williams"),
        )
        val mutableGenres = mutableListOf("Electronic", "Funk", "Disco")

        val song = Song(
            id = "song-1",
            serverId = serverId,
            title = "Get Lucky",
            albumId = "alb-1",
            albumTitle = "Random Access Memories",
            displayArtist = "Daft Punk feat. Pharrell Williams",
            artists = mutableArtists.toImmutableList(),
            genres = mutableGenres.toImmutableList(),
            trackNumber = 8,
            discNumber = 1,
            year = 2013,
            durationMs = 369_000L,
            suffix = "flac",
            bitDepth = 24,
            samplingRateHz = 88_200,
            userRating = 5,
        )

        // Mutating original lists must not mutate the domain model's ImmutableList snapshots.
        mutableArtists.clear()
        mutableGenres.add("Mutated")

        assertEquals(2, song.artists.size)
        assertTrue(song.hasMultipleArtists)
        assertEquals("Daft Punk", song.effectiveArtists[0].name)
        assertEquals("Pharrell Williams", song.effectiveArtists[1].name)
        assertEquals(3, song.genres.size)
        assertEquals("Electronic", song.primaryGenre)
        assertEquals(369, song.durationSec)
        assertEquals(AudioQualityBadge.HiResLossless, song.sourceQualityBadge)
    }

    @Test
    fun songAndAlbumFallbackToLegacySingleArtistWhenOpenSubsonicArrayEmpty() {
        val album = Album(
            id = "alb-2",
            serverId = serverId,
            title = "Discovery",
            displayArtist = "Daft Punk",
            artistId = "art-1",
            genres = persistentListOf("French House"),
            songCount = 14,
            durationSec = 3654,
        )

        assertFalse(album.hasMultipleArtists)
        assertEquals(1, album.effectiveArtists.size)
        assertEquals(ArtistRef(id = "art-1", name = "Daft Punk"), album.effectiveArtists.first())
        assertEquals("French House", album.primaryGenre)
    }

    @Test
    fun coreMusicEntitiesEnforceBasicInvariants() {
        val artist = Artist(id = "art-1", serverId = serverId, name = "Daft Punk", albumCount = 4)
        val playlist = Playlist(id = "pl-1", serverId = serverId, name = "Late Night", songCount = 12)
        val genre = Genre(name = "Jazz", serverId = serverId, songCount = 50, albumCount = 6)
        val folder = MusicFolder(id = "0", serverId = serverId, name = "Lossless")

        assertEquals("Daft Punk", artist.name)
        assertEquals("Late Night", playlist.name)
        assertEquals("Jazz", genre.name)
        assertEquals("Lossless", folder.name)

        assertThrows(IllegalArgumentException::class.java) {
            Song(
                id = "song-bad",
                serverId = serverId,
                title = "Bad Rating",
                displayArtist = "Artist",
                userRating = 6,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            Song(
                id = "song-bad-disc",
                serverId = serverId,
                title = "Bad Disc",
                displayArtist = "Artist",
                discNumber = 0,
            )
        }
    }

    @Test
    fun songIsHiResParticipatesInSourceQualityBadgeWithoutOverridingExplicitLossyOrAtmos() {
        val hiResNoSuffix = Song(
            id = "s-hr-1",
            serverId = serverId,
            title = "Hi-Res Stream",
            displayArtist = "Artist",
            isHiRes = true,
        )
        assertEquals(AudioQualityBadge.HiResLossless, hiResNoSuffix.sourceQualityBadge)
        assertTrue(hiResNoSuffix.isLosslessAudio)

        val hiResFlacNoRate = Song(
            id = "s-hr-2",
            serverId = serverId,
            title = "Hi-Res FLAC Without Sample Rate",
            displayArtist = "Artist",
            suffix = "flac",
            isHiRes = true,
        )
        assertEquals(AudioQualityBadge.HiResLossless, hiResFlacNoRate.sourceQualityBadge)

        val hiResMp3DoesNotUpgradeLossy = Song(
            id = "s-hr-3",
            serverId = serverId,
            title = "MP3 Track",
            displayArtist = "Artist",
            suffix = "mp3",
            bitRateKbps = 320,
            isHiRes = true,
        )
        assertEquals(AudioQualityBadge.Lossy(AudioFormat.MP3, bitRateKbps = 320), hiResMp3DoesNotUpgradeLossy.sourceQualityBadge)

        val atmosWithHiResKeepsSingleAtmosBadge = Song(
            id = "s-hr-4",
            serverId = serverId,
            title = "Atmos + Hi-Res",
            displayArtist = "Artist",
            suffix = "eac3joc",
            isHiRes = true,
        )
        assertEquals(AudioQualityBadge.DolbyAtmos, atmosWithHiResKeepsSingleAtmosBadge.sourceQualityBadge)
        assertTrue(atmosWithHiResKeepsSingleAtmosBadge.hasSpatialAudio)
    }

    @Test
    fun audioTraitSummaryParsesStandardPluginQualitiesAndAudioTraitsCleanly() {
        val dualSong = Song(
            id = "s-dual",
            serverId = serverId,
            title = "Style (Taylor's Version)",
            displayArtist = "Taylor Swift",
            sourcePayloadJson = """{"audioTraits":["atmos","lossless","lossy-stereo"]}""",
        )
        assertTrue(dualSong.hasSpatialAudio)
        assertTrue(dualSong.audioTraits.hasDolbyAtmos)
        assertTrue(dualSong.audioTraits.hasLossless)
        assertFalse(dualSong.audioTraits.hasHiRes)
        assertEquals(AudioQualityBadge.Lossless, dualSong.sourceQualityBadge)

        val lossyOnly = AudioTraitSummary.fromTokens(listOf("lossy-stereo", "high", "standard", "320k"))
        assertFalse(lossyOnly.hasAny)

        val album = Album(
            id = "alb-1989",
            serverId = serverId,
            title = "1989 (Taylor's Version)",
            displayArtist = "Taylor Swift",
            sourcePayloadJson = """{"audioTraits":["dolby-atmos","hi-res-lossless"]}""",
        )
        assertTrue(album.audioTraits.hasDolbyAtmos)
        assertTrue(album.audioTraits.hasHiRes)
        assertTrue(album.audioTraits.hasLossless)
    }
}
