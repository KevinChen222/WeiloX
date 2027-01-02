package com.amplayer.navidrome.core.database.mapper

import com.amplayer.navidrome.core.database.entity.AlbumArtistCrossRef
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.SongArtistCrossRef
import com.amplayer.navidrome.core.database.entity.SongGenreCrossRef
import com.amplayer.navidrome.core.database.entity.SongWithRelations
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ReplayGainInfo
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DatabaseMappersTest {

    private val serverA = ServerId("srv-a")
    private val serverB = ServerId("srv-b")

    @Test
    fun `album round-trip preserves multi-value artists, genres, discTitles and filters foreign server refs`() {
        val original = Album(
            id = "alb-1",
            serverId = serverA,
            title = "Random Access Memories",
            sortName = "random access memories",
            displayArtist = "Daft Punk feat. Pharrell Williams",
            artistId = "art-1",
            artists = persistentListOf(
                ArtistRef("art-1", "Daft Punk"),
                ArtistRef("art-2", "Pharrell Williams"),
            ),
            albumArtists = persistentListOf(
                ArtistRef("art-1", "Daft Punk"),
            ),
            coverArtId = "al-alb-1",
            year = 2013,
            genres = persistentListOf("Electronic", "Disco", "Funk"),
            songCount = 13,
            durationSec = 4464,
            playCount = 42L,
            isStarred = true,
            starredAtEpochMs = 1_700_000_000_000L,
            createdAtEpochMs = 1_690_000_000_000L,
            isCompilation = false,
            discTitles = persistentMapOf(1 to "Side A", 2 to "Bonus Disc"),
            musicFolderId = "folder-1",
            copyright = "℗ 2013 Daft Life Ltd. under exclusive license to Columbia Records",
            recordLabel = "Columbia",
            catalogNumber = "88883716862",
            releaseVersion = "Deluxe Edition",
            originalReleaseDate = "2013-05-17",
            musicBrainzId = "mb-alb-1",
            sourcePayloadJson = """{"albumKey":"alb-ext-1","sourceTag":"demo"}""",
            releaseTypes = persistentListOf("album", "live"),
            description = "Editorial liner notes for RAM",
            isExplicit = true,
        )

        val foreignRef = AlbumArtistCrossRef(
            serverId = serverB.value,
            albumId = original.id,
            artistId = "art-foreign",
            artistName = "Leaked Artist",
            role = AlbumArtistCrossRef.ROLE_ARTIST,
            position = 0,
        )

        val restored = AlbumWithRelations(
            album = original.toEntity(),
            artistRefs = original.toArtistCrossRefs().reversed() + foreignRef,
        ).toDomain()

        assertEquals(original, restored)
    }

    @Test
    fun `song round-trip preserves artists, composers, genres, replayGain and isolates servers`() {
        val original = Song(
            id = "song-42",
            serverId = serverA,
            title = "Get Lucky",
            albumId = "alb-1",
            albumTitle = "Random Access Memories",
            displayArtist = "Daft Punk, Pharrell Williams & Nile Rodgers",
            artistId = "art-1",
            artists = persistentListOf(
                ArtistRef("art-1", "Daft Punk"),
                ArtistRef("art-2", "Pharrell Williams"),
                ArtistRef("art-3", "Nile Rodgers"),
            ),
            albumArtists = persistentListOf(
                ArtistRef("art-1", "Daft Punk"),
            ),
            displayAlbumArtist = "Daft Punk",
            composers = persistentListOf("Thomas Bangalter", "Guy-Manuel de Homem-Christo"),
            genres = persistentListOf("Disco", "Funk"),
            coverArtId = "mf-song-42",
            trackNumber = 8,
            discNumber = 1,
            year = 2013,
            durationMs = 369_000L,
            sizeBytes = 65_000_000L,
            suffix = "flac",
            contentType = "audio/flac",
            bitRateKbps = 1411,
            bitDepth = 24,
            samplingRateHz = 88200,
            channelCount = 2,
            replayGain = ReplayGainInfo(
                trackGainDb = -7.25,
                albumGainDb = -6.80,
                trackPeak = 0.9885,
                albumPeak = 1.0,
                baseGainDb = 0.0,
                fallbackGainDb = -5.0,
            ),
            playCount = 19L,
            isStarred = true,
            starredAtEpochMs = 1_710_000_000_000L,
            userRating = 5,
            path = "/music/Daft Punk/RAM/08 Get Lucky.flac",
            musicFolderId = "folder-1",
            isExplicit = false,
            relativeDirectoryPath = "Daft Punk/RAM",
            fileName = "08 Get Lucky.flac",
            isHiRes = true,
            recordLabel = "Columbia",
            catalogNumber = "88883716862",
            releaseVersion = "24-bit Master",
            originalReleaseDate = "2013-05-17",
            musicBrainzId = "mb-trk-42",
            dynamicRangeDr = 9,
            dynamicRangeSource = "TAG",
            cueFrameRate75Start = 1234L,
            cueFrameRate75End = 5678L,
            cuePregapFrames75 = 150L,
            bpm = 116,
            playedAtEpochMs = 1_715_000_000_000L,
            sourcePayloadJson = """{"trackHash":"h-42","nested":{"tier":"lossless"}}""",
        )

        val foreignArtistRef = SongArtistCrossRef(
            serverId = serverB.value,
            songId = original.id,
            artistId = "art-b",
            artistName = "Other Server Artist",
            role = SongArtistCrossRef.ROLE_ARTIST,
            position = 0,
        )
        val foreignGenreRef = SongGenreCrossRef(
            serverId = serverB.value,
            songId = original.id,
            genreName = "Foreign Genre",
            position = 0,
        )

        val restored = SongWithRelations(
            song = original.toEntity(),
            artistRefs = original.toArtistCrossRefs().reversed() + foreignArtistRef,
            genreRefs = original.toGenreCrossRefs().reversed() + foreignGenreRef,
        ).toDomain()

        assertEquals(original, restored)
    }

    @Test
    fun `empty ReplayGainInfo maps to null embedded object`() {
        assertNull(ReplayGainInfo().toEmbedded())
    }

    @Test
    fun `artist, playlist, genre and musicFolder round-trip cleanly`() {
        val artist = Artist(
            id = "art-1",
            serverId = serverA,
            name = "宇多田ヒカル",
            sortName = "utada hikaru",
            albumCount = 9,
            coverArtId = "ar-1",
            artistImageUrl = "https://example.test/ar-1.jpg",
            isStarred = true,
            starredAtEpochMs = 12345L,
            roles = persistentListOf("artist", "composer"),
            sourcePayloadJson = """{"artistUid":"u-99"}""",
        )
        val playlist = Playlist(
            id = "pl-1",
            serverId = serverA,
            name = "Late Night Drive",
            comment = "Synthwave & City Pop",
            owner = "kevin",
            isPublic = true,
            songCount = 24,
            durationSec = 5400,
            coverArtId = "pl-1",
            createdAtEpochMs = 1000L,
            changedAtEpochMs = 2000L,
            sourcePayloadJson = """{"sheetId":"sh-1","extra":true}""",
        )
        val genre = Genre(name = "City Pop", serverId = serverA, songCount = 88, albumCount = 11)
        val folder = MusicFolder(id = "f-1", serverId = serverA, name = "Lossless NAS")

        assertEquals(artist, artist.toEntity().toDomain())
        assertEquals(playlist, playlist.toEntity().toDomain())
        assertEquals(genre, genre.toEntity().toDomain())
        assertEquals(folder, folder.toEntity().toDomain())
    }

    @Test
    fun `monotonic and empty relation fast-paths preserve exact domain equality and payloadAlreadySanitized avoids double pass`() {
        val emptySong = Song(
            id = "s-empty",
            serverId = ServerId("plugin:demo"),
            title = "Minimal",
            displayArtist = "Artist",
            durationMs = 120_000L,
            sourcePayloadJson = """{"id":"s-empty","playUrl":"https://secret.example/audio.mp3","token":"abc"}""",
        )
        val sanitizedEntity = emptySong.toEntity(payloadAlreadySanitized = false)
        assertEquals("""{"id":"s-empty"}""", sanitizedEntity.sourcePayloadJson)

        val preSanitizedSong = emptySong.copy(sourcePayloadJson = """{"id":"s-empty","source":"demo"}""")
        val skippedEntity = preSanitizedSong.toEntity(payloadAlreadySanitized = true)
        assertEquals("""{"id":"s-empty","source":"demo"}""", skippedEntity.sourcePayloadJson)

        val restoredEmpty = SongWithRelations(
            song = skippedEntity,
            artistRefs = emptyList(),
            genreRefs = emptyList(),
        ).toDomain()
        assertEquals(persistentListOf<ArtistRef>(), restoredEmpty.artists)
        assertEquals(persistentListOf<ArtistRef>(), restoredEmpty.albumArtists)
        assertEquals(persistentListOf<String>(), restoredEmpty.genres)
        assertEquals(persistentListOf<String>(), restoredEmpty.composers)

        val orderedSong = Song(
            id = "s-ordered",
            serverId = serverA,
            title = "Ordered",
            displayArtist = "A & B",
            artists = persistentListOf(ArtistRef("a1", "A"), ArtistRef("a2", "B")),
            albumArtists = persistentListOf(ArtistRef("aa1", "AA")),
            genres = persistentListOf("Pop", "Synth"),
            durationMs = 200_000L,
        )
        val restoredOrdered = SongWithRelations(
            song = orderedSong.toEntity(),
            artistRefs = orderedSong.toArtistCrossRefs(),
            genreRefs = orderedSong.toGenreCrossRefs(),
        ).toDomain()
        assertEquals(orderedSong, restoredOrdered)
    }

    @Test
    fun `album tri-state isExplicit and nullable description round-trip accurately`() {
        val cases = listOf(
            null to null,
            "Clean version" to false,
            "Explicit deluxe notes" to true,
        )
        for ((desc, explicit) in cases) {
            val album = Album(
                id = "alb-tri-$explicit",
                serverId = serverA,
                title = "Tri-State",
                displayArtist = "Artist",
                description = desc,
                isExplicit = explicit,
            )
            val restored = AlbumWithRelations(album = album.toEntity(), artistRefs = emptyList()).toDomain()
            assertEquals(desc, restored.description)
            assertEquals(explicit, restored.isExplicit)
            assertEquals(album, restored)
        }
    }
}
