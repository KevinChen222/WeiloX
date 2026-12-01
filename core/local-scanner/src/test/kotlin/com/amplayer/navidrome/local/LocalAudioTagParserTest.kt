package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAudioTagParserTest {

    @Test
    fun `recognizes common lossless and lossy audio extensions and ignores playlists`() {
        assertTrue(LocalAudioTagParser.isSupportedAudioFile("01 - Track.flac"))
        assertTrue(LocalAudioTagParser.isSupportedAudioFile("track.OPUS"))
        assertTrue(LocalAudioTagParser.isSupportedAudioFile("demo.wav"))
        assertTrue(LocalAudioTagParser.isSupportedAudioFile("song.m4a"))
        assertFalse(LocalAudioTagParser.isSupportedAudioFile("cover.jpg"))
        assertFalse(LocalAudioTagParser.isSupportedAudioFile("playlist.m3u8", "audio/x-mpegurl"))
        assertTrue(LocalAudioTagParser.isCoverImageFile("Cover.JPG"))
        assertTrue(LocalAudioTagParser.isCoverImageFile("folder.png"))
        assertFalse(LocalAudioTagParser.isCoverImageFile("track.mp3"))
    }

    @Test
    fun `parses slash track numbers and four-digit years safely`() {
        assertEquals(3, LocalAudioTagParser.parseIndexNumber("3/12"))
        assertEquals(1, LocalAudioTagParser.parseIndexNumber(" 01 "))
        assertNull(LocalAudioTagParser.parseIndexNumber("0/10"))
        assertEquals(2024, LocalAudioTagParser.parseYear("2024-09-18"))
        assertNull(LocalAudioTagParser.parseYear("99"))
    }

    @Test
    fun `builds deterministic albums, artists, genres, and cover references from scanned files`() {
        val serverId = ServerId("local:test-folder")
        val files = listOf(
            LocalAudioFileMetadata(
                uriString = "file:///music/Midnight/01.flac",
                relativeKey = "Midnight/01.flac",
                displayName = "01.flac",
                parentFolderName = "Midnight",
                sizeBytes = 32_000_000L,
                lastModifiedMs = 1_700_000_100_000L,
                title = "Opening",
                artist = "Aimer",
                album = "Midnight Sun",
                albumArtist = "Aimer",
                genre = "J-Pop",
                year = 2023,
                trackNumber = 1,
                discNumber = 1,
                durationMs = 210_000L,
                bitRateKbps = 980,
                samplingRateHz = 44_100,
                mimeType = "audio/flac",
                hasEmbeddedArtwork = true,
                folderCoverUri = "file:///music/Midnight/cover.jpg",
            ),
            LocalAudioFileMetadata(
                uriString = "file:///music/Midnight/02.flac",
                relativeKey = "Midnight/02.flac",
                displayName = "02.flac",
                parentFolderName = "Midnight",
                sizeBytes = 28_000_000L,
                lastModifiedMs = 1_700_000_200_000L,
                title = null, // fallback to filename without extension
                artist = "Aimer",
                album = "Midnight Sun",
                albumArtist = "Aimer",
                genre = "J-Pop",
                year = 2023,
                trackNumber = 2,
                discNumber = 1,
                durationMs = 190_000L,
                bitRateKbps = 920,
                samplingRateHz = 44_100,
                mimeType = "audio/flac",
                hasEmbeddedArtwork = false,
                folderCoverUri = "file:///music/Midnight/cover.jpg",
            ),
        )

        val result = LocalAudioTagParser.buildLibrary(serverId, files)

        assertEquals(2, result.songs.size)
        assertEquals(1, result.albums.size)
        assertEquals(1, result.artists.size)
        assertEquals(1, result.genres.size)

        val first = result.songs[0]
        val second = result.songs[1]
        assertEquals("Opening", first.title)
        assertEquals("02", second.title)
        assertEquals("${LocalAudioTagParser.LOCAL_AUDIO_ART_PREFIX}file:///music/Midnight/01.flac", first.coverArtId)
        assertEquals("${LocalAudioTagParser.LOCAL_IMAGE_ART_PREFIX}file:///music/Midnight/cover.jpg", second.coverArtId)
        assertEquals(first.albumId, second.albumId)

        val album = result.albums.single()
        assertEquals("Midnight Sun", album.title)
        assertEquals(2, album.songCount)
        assertEquals(400, album.durationSec)
        assertEquals(first.coverArtId, album.coverArtId)

        val genre = result.genres.single()
        assertEquals("J-Pop", genre.name)
        assertEquals(2, genre.songCount)
        assertEquals(1, genre.albumCount)

        // Determinism check across rescans
        val rescan = LocalAudioTagParser.buildLibrary(serverId, files)
        assertEquals(result.songs.map { it.id }, rescan.songs.map { it.id })
        assertEquals(result.albums.map { it.id }, rescan.albums.map { it.id })
        assertEquals(result.artists.map { it.id }, rescan.artists.map { it.id })
    }

    @Test
    fun `default rules create separate credits and genre counts without changing album identity`() {
        val serverId = ServerId("local:credits")
        val files = listOf(
            track("01").copy(
                artist = "周杰伦 / 费玉清，Bill Withers FEAT. ac/dc & AC/DC × Aimer; Tyler, The Creator",
                albumArtist = "Prince & The Revolution with Black Country, New Road",
                composer = "作曲甲 & 作曲乙，作曲甲; 作曲丙 × 作曲丁",
                genre = "R&B / Pop, Jazz, r&b",
            ),
            track("02").copy(
                artist = "SOIL&\"PIMP\"SESSIONS",
                albumArtist = "Prince & The Revolution with Black Country, New Road",
                genre = "JAZZ",
            ),
        )
        val defaults = LocalAudioTagParser.buildLibrary(serverId, files)
        val unchangedTags = LocalAudioTagParser.buildLibrary(
            serverId, files, LocalScannerConfig(artistSeparators = emptyList()),
        )
        val song = defaults.songs.first()
        val second = defaults.songs.last()
        val album = defaults.albums.single()
        assertEquals(
            listOf("周杰伦", "费玉清", "Bill Withers", "ac/dc", "Aimer", "Tyler, The Creator"),
            song.artists.map { it.name },
        )
        assertEquals(song.artists.first().id, song.artistId)
        assertEquals(
            listOf("Prince & The Revolution", "Black Country, New Road"),
            song.albumArtists.map { it.name },
        )
        assertEquals(listOf("SOIL&\"PIMP\"SESSIONS"), second.artists.map { it.name })
        assertEquals(song.albumArtists, album.albumArtists)
        assertTrue(album.artists.any { it.name == "费玉清" })
        assertTrue(defaults.artists.all { it.albumCount == 1 })
        // '×' is only an artist separator, not a composer separator
        assertEquals(listOf("作曲甲", "作曲乙", "作曲丙 × 作曲丁"), song.composers)
        // '&' is intentionally NOT a genre separator so "R&B" stays intact
        assertEquals(listOf("R&B", "Pop", "Jazz"), song.genres)
        assertEquals(listOf("Jazz"), second.genres)
        assertEquals(listOf("R&B", "Pop", "Jazz"), album.genres)
        assertEquals(
            mapOf("R&B" to 1, "Pop" to 1, "Jazz" to 2),
            defaults.genres.associate { it.name to it.songCount },
        )
        assertTrue(defaults.genres.all { it.albumCount == 1 })
        assertEquals(unchangedTags.songs.map { it.id }, defaults.songs.map { it.id })
        assertEquals(unchangedTags.albums.single().id, album.id)
    }

    @Test
    fun `custom rules keep protected names and treat separators literally`() {
        val result = LocalAudioTagParser.buildLibrary(
            ServerId("local:credits"),
            listOf(track("01").copy(
                artist = "X / Y ; A++B ; C / D",
                composer = "A+B++C",
                genre = "Post/Rock;Pop，Jazz",
            )),
            LocalScannerConfig(
                artistSeparators = listOf("/", ";", "", " "),
                composerSeparators = listOf("+", "++"),
                genreSeparators = listOf(";", "，"),
                unsplitArtists = listOf("x / y"),
            ),
        )
        val song = result.songs.single()
        assertEquals(listOf("X / Y", "A++B", "C", "D"), song.artists.map { it.name })
        assertEquals(listOf("A", "B", "C"), song.composers)
        assertEquals(listOf("Post/Rock", "Pop", "Jazz"), song.genres)
    }

    private fun track(name: String): LocalAudioFileMetadata = LocalAudioFileMetadata(
        uriString = "file:///music/album/$name.flac",
        relativeKey = "album/$name.flac",
        displayName = "$name.flac",
        parentFolderName = "album",
        sizeBytes = 1,
        lastModifiedMs = 1,
        title = name,
        artist = null,
        album = "Album",
        albumArtist = null,
        genre = null,
        year = null,
        trackNumber = name.toInt(),
        discNumber = null,
        durationMs = 1,
        bitRateKbps = null,
        samplingRateHz = null,
        mimeType = "audio/flac",
        hasEmbeddedArtwork = false,
    )

    @Test
    fun `sanitizes embedded NUL and BOM characters in tag strings`() {
        assertEquals("アンハッピーリフレイン", LocalAudioTagParser.sanitizeTagText("\uFEFFアンハッピーリフレイン\u0000\u0000"))
        assertNull(LocalAudioTagParser.sanitizeTagText("\u0000 \uFEFF\u0000"))
        assertEquals(6, LocalAudioTagParser.parseIndexNumber("6/14\u0000"))
        assertEquals(2011, LocalAudioTagParser.parseYear("20110518\u0000"))
    }
}
