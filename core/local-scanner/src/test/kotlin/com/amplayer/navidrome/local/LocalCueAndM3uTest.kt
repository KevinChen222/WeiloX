package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalCueAndM3uTest {
    private val serverId = ServerId("local:test")

    @Test
    fun `CUE expands multi-file albums using INDEX 01 and source-local boundaries`() {
        val firstUri = "content://library/tree/primary%3AMusic/document/primary%3AMusic%2FDisc%2Fdisc%20A.flac"
        val first = audio("Disc/disc A.flac", firstUri).copy(hasEmbeddedArtwork = true)
        val second = audio("Disc/discB.wav").copy(durationMs = 45_000, sidecarCoverUri = "file:///music/Disc/discB.jpg")
        val loose = audio("loose.flac").copy(folderCoverUri = "file:///music/folder.jpg")
        val cue = cue(
            """
            REM GENRE "Rock"
            REM DATE 2001-05-06
            PERFORMER "Various Artists"
            TITLE "Live Album"
            file "disc A.flac" WAVE
              TRACK 01 AUDIO
                TITLE "Opening"
                PERFORMER "Band 1"
                INDEX 00 00:00:00
                INDEX 01 00:02:01
              TRACK 02 AUDIO
                TITLE Closing
                INDEX 00 00:58:00
                INDEX 01 01:00:74
            FILE discB.wav WAVE
              TRACK 03 AUDIO
                INDEX 01 00:00:00
            """,
        )
        val expanded = LocalCueExpander.expand(listOf(first, second, loose), listOf(cue))
        val built = expanded.applyPlaybackPaths(LocalAudioTagParser.buildLibrary(serverId, expanded.files))
        val songs = built.songs.filter { it.albumTitle == "Live Album" }.sortedBy { it.trackNumber }
        assertEquals(listOf("Opening", "Closing", "Track 3"), songs.map { it.title })
        assertEquals(listOf("Band 1", "Various Artists", "Various Artists"), songs.map { it.displayArtist })
        assertEquals(listOf(2001, 2001, 2001), songs.map { it.year })
        assertEquals(listOf("Rock", "Rock", "Rock"), songs.map { it.primaryGenre })
        assertEquals(1, songs.map { it.albumId }.distinct().size)
        assertEquals(listOf(58_973L, 59_014L, 45_000L), songs.map { it.durationMs })
        assertEquals(
            listOf(
                LocalCuePlaybackPath(firstUri, 2_013, 60_986),
                LocalCuePlaybackPath(firstUri, 60_986, 120_000),
                LocalCuePlaybackPath(second.uriString, 0, 45_000),
            ),
            songs.map { LocalCuePlaybackPath.decode(it.path) },
        )
        assertEquals("local-art:audio:$firstUri", songs[0].coverArtId)
        assertEquals("local-art:img:${second.sidecarCoverUri}", songs[2].coverArtId)
        val looseSong = built.songs.single { it.path == loose.uriString }
        assertEquals("local-art:img:${loose.folderCoverUri}", looseSong.coverArtId)
        assertEquals("loose", looseSong.albumTitle)
        assertEquals(songs.take(2).map { it.id }, expanded.songIdsFor(first))
        assertEquals(listOf(songs[2].id), expanded.songIdsFor(second))
        assertEquals(listOf(looseSong.id), expanded.songIdsFor(loose))
    }

    @Test
    fun `same named cue albums in separate folders keep independent track lists`() {
        val sources = listOf(audio("Disc/image.flac"), audio("Other/image.flac"))
        val first = cue("TITLE \"Live\"\n$twoTracks")
        val second = first.copy(relativeKey = "Other/image.cue", relativeDir = "Other")
        val expanded = LocalCueExpander.expand(sources, listOf(first, second))
        val built = LocalAudioTagParser.buildLibrary(serverId, expanded.files)
        assertEquals(2, built.albums.size)
        assertTrue(built.albums.all { it.title == "Live" && it.songCount == 2 })
    }

    @Test
    fun `changing cue metadata or timestamps preserves IDs and the last unknown end uses EOF`() {
        val source = audio("Disc/image.flac").copy(durationMs = 0)
        val original = cue(twoTracks)
        val edited = cue(twoTracks.replace("01:00:00", "00:30:00").replace("TRACK 02 AUDIO", "TRACK 02 AUDIO\nTITLE New"))
        val before = LocalCueExpander.expand(listOf(source), listOf(original))
        val after = LocalCueExpander.expand(listOf(source), listOf(edited))
        assertEquals(before.songIdsFor(source), after.songIdsFor(source))
        val built = after.applyPlaybackPaths(LocalAudioTagParser.buildLibrary(serverId, after.files))
        val last = built.songs.single { it.trackNumber == 2 }
        assertEquals("New", last.title)
        assertEquals(0L, last.durationMs)
        assertEquals(LocalCuePlaybackPath(source.uriString, 30_000, null), LocalCuePlaybackPath.decode(last.path))
    }

    @Test
    fun `disabled malformed or incomplete sheets keep all physical tracks`() {
        val sources = listOf(audio("Disc/image.flac"))
        assertSame(sources, LocalCueExpander.expand(sources, emptyList()).files)
        val invalid = listOf(
            twoTracks.replace("01:00:00", "00:00:00"),
            twoTracks.replace("01:00:00", "01:00:75"),
            twoTracks.replace("01:00:00", "00:60:00"),
            twoTracks.replace("01:00:00", "02:00:00"),
            twoTracks.replace("INDEX 01 01:00:00", "INDEX 00 01:00:00"),
            twoTracks.replace("TRACK 02", "TRACK 01"),
            twoTracks.substringBefore("TRACK 02"),
            "$twoTracks\nFILE missing.flac WAVE\nTRACK 03 AUDIO\nINDEX 01 00:00:00",
        )
        for (text in invalid) {
            assertSame(text, sources, LocalCueExpander.expand(sources, listOf(cue(text))).files)
        }
    }

    @Test
    fun `CUE prefers one sheet per source deterministically and a data track ends preceding audio`() {
        val source = audio("Disc/image.flac")
        val preferred = cue("$twoTracks\nTRACK 03 MODE1/2352\nINDEX 01 01:30:00", name = "a.cue")
        val second = cue(twoTracks, name = "b.cue")
        val expanded = LocalCueExpander.expand(listOf(source), listOf(second, preferred))
        assertEquals(2, expanded.files.size)
        assertEquals(30_000L, expanded.files.single { it.trackNumber == 2 }.durationMs)
        assertEquals(LocalCueExpander.expand(listOf(source), listOf(preferred)).songIdsFor(source), expanded.songIdsFor(source))
    }

    @Test
    fun `each CUE album stays separate from same-named virtual and physical albums`() {
        val image = audio("Disc/image.flac")
        val secondImage = audio("Disc/other.flac")
        val ordinary = audio("Disc/single.flac").copy(album = "Shared", artist = "Artist")
        val sheetText = "TITLE Shared\nPERFORMER Artist\n$twoTracks"
        val expansion = LocalCueExpander.expand(
            listOf(image, secondImage, ordinary),
            listOf(cue(sheetText), cue(sheetText.replace("image.flac", "other.flac"), name = "other.cue")),
        )
        val built = expansion.applyPlaybackPaths(LocalAudioTagParser.buildLibrary(serverId, expansion.files))
        assertEquals(listOf(1, 2, 2), built.songs.groupingBy { it.albumId }.eachCount().values.sorted())
        assertEquals(setOf("Shared"), built.songs.map { it.albumTitle }.toSet())
    }

    @Test
    fun `M3U selects the encoding by extension and force switch`() {
        val path = "日文·曲目.flac"
        val gb18030 = charset("GB18030")
        fun entry(bytes: ByteArray, name: String, forceUtf8: Boolean) = LocalM3uParser.parse(
            LocalTextDecoder.decodePlaylist(bytes, name, "GB18030", forceUtf8),
        ).single().reference
        assertEquals(path, entry(path.toByteArray(gb18030), "songs.m3u", false))
        val utf8 = "\uFEFF$path".toByteArray()
        assertEquals(path, entry(utf8, "songs.M3U8", false))
        assertEquals(path, entry(utf8, "songs.m3u", true))
    }

    @Test
    fun `M3U matches exact and uniquely folded paths in root and preserves order and repeats`() {
        val otherRoot = audio("Music/A Song.flac").copy(sourceFolderUri = "file:///other")
        val a = audio("Music/A Song.flac", "file:///music/Music/A%20Song.flac").copy(relativeKey = "prefix/Music/A Song.flac")
        val b = audio("lists/B.flac", "content://library/document/music%3AB.flac")
        val entries = LocalM3uParser.parse(
            "\uFEFF#EXTM3U\r\n#EXTINF:120,One, Two\r\n\"..\\Music\\a song.flac\"\r\n" +
                "# comment\r\nhttps://example.test/Music/A%20Song.flac\r\n./B.flac\r\n" +
                "file:///music/Music/A%20Song.flac\r\n/music/Music/A Song.flac\r\n${b.uriString}\r\n",
        )
        assertEquals(LocalM3uEntry("..\\Music\\a song.flac", "One, Two", 120), entries.first())
        assertNull(entries[1].title)
        val index = LocalAudioPathIndex(listOf(a, b, otherRoot))
        assertEquals(listOf(a, b, a, a, b), LocalM3uParser.match(entries, "lists", a.sourceFolderUri, index))
        assertNull(index.match("../../Music/A Song.flac", "lists", a.sourceFolderUri))
        assertNull(index.match("A Song.flac", "lists", a.sourceFolderUri))
        assertEquals(otherRoot, index.match("../Music/A Song.flac", "lists", otherRoot.sourceFolderUri))
        val caseTwin = audio("Music/a Song.flac")
        val ambiguous = LocalAudioPathIndex(listOf(a, caseTwin))
        assertNull(ambiguous.match("A SONG.flac", "Music", a.sourceFolderUri))
        assertEquals(a, ambiguous.match("A Song.flac", "Music", a.sourceFolderUri))
        assertTrue(LocalM3uParser.parse("#EXTM3U\n#EXTINF:-1,title").isEmpty())
    }

    private fun cue(text: String, name: String = "image.cue") = LocalCueInput(
        relativeKey = "Disc/$name",
        relativeDir = "Disc",
        sourceFolderUri = "file:///music",
        sheet = LocalCueParser.parse("\uFEFF" + text.trimIndent()),
    )

    private fun audio(path: String, uri: String = "file:///music/$path") = LocalAudioFileMetadata(
        uriString = uri,
        relativeKey = path,
        displayName = path.substringAfterLast('/'),
        parentFolderName = path.substringBeforeLast('/', "Music"),
        sizeBytes = 1_000,
        lastModifiedMs = 20,
        title = null,
        artist = null,
        album = null,
        albumArtist = null,
        genre = null,
        year = null,
        trackNumber = null,
        discNumber = null,
        durationMs = 120_000,
        bitRateKbps = 900,
        samplingRateHz = 44_100,
        mimeType = "audio/flac",
        hasEmbeddedArtwork = false,
        sourceFolderUri = "file:///music",
    )

    private val twoTracks = """
        FILE image.flac WAVE
        TRACK 01 AUDIO
        INDEX 01 00:00:00
        TRACK 02 AUDIO
        INDEX 01 01:00:00
    """.trimIndent()
}
