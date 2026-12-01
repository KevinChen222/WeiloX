package com.amplayer.navidrome.core.lyrics.parser

import com.amplayer.navidrome.core.lyrics.provider.EmbeddedAudioLyricsExtractor
import com.amplayer.navidrome.core.lyrics.provider.LyricsFetchOptions
import com.amplayer.navidrome.core.lyrics.provider.OpenSubsonicLyricsProvider
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.core.subsonic.model.SubsonicLegacyLyrics
import com.amplayer.navidrome.core.subsonic.model.SubsonicLyricLine
import com.amplayer.navidrome.core.subsonic.model.SubsonicStructuredLyrics
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsRecognitionAuditTest {

    private val registry = LyricsParserRegistry()
    private val serverId = ServerId("srv-audit")
    private val parseContext = LyricsParseContext(
        songId = "song-audit",
        serverId = serverId,
        source = LyricsSource.EMBEDDED_TAG,
        displayTitle = "The Beautiful Ones",
        displayArtist = "Prince/The Revolution",
    )

    @Test
    fun `parses thin-space U+2009 bilingual LRC into main text and translation`() {
        val raw = """
            [00:28.84]Baby, baby, baby${'\u2009'}宝贝，宝贝，宝贝
            [00:35.44]What's it gonna be?${'\u2009'}事情会变成什么样子？
            [00:41.92]Baby, baby, baby${'\u2009'}宝贝，宝贝，宝贝
            [00:47.96]Is it him or is it me?${'\u2009'}选他还是我？
        """.trimIndent()

        val track = registry.parse(raw, parseContext)
        assertNotNull(track)
        assertTrue(track!!.isSynced)
        assertTrue(track.hasTranslation)

        val content = track.lines.filterNot { it.isInterlude }
        assertEquals(4, content.size)
        assertEquals(28_840L, content[0].startTimeMs)
        assertEquals("Baby, baby, baby", content[0].text)
        assertEquals("宝贝，宝贝，宝贝", content[0].translation)
        assertEquals("What's it gonna be?", content[1].text)
        assertEquals("事情会变成什么样子？", content[1].translation)
        assertEquals("Is it him or is it me?", content[3].text)
        assertEquals("选他还是我？", content[3].translation)
    }

    @Test
    fun `does not false-positive split credits slash or French punctuation thin space`() {
        val credits = """
            Purple Rain / Prince & The Revolution

            Lead Guitar: Al Pitrelli, Andy Timmons
            Bass: Danny Miranda
        """.trimIndent()
        val creditsTrack = registry.parse(credits, parseContext)
        assertNotNull(creditsTrack)
        assertFalse(creditsTrack!!.hasTranslation)
        assertEquals("Purple Rain / Prince & The Revolution", creditsTrack.lines.first().text)

        val french = """
            [00:05.00]Quoi${'\u2009'}?
            [00:10.00]Bonjour${'\u2009'}!
        """.trimIndent()
        val frenchTrack = registry.parse(french, parseContext)
        assertNotNull(frenchTrack)
        assertFalse(frenchTrack!!.hasTranslation)
    }

    @Test
    fun `ElrcLyricsParser handles BOM, leading word before first word tag, leading spaces, bracket karaoke, and comma decimals`() {
        val raw = "\uFEFF[la:en]\n" +
            "[00:05,50]Hello <00:06,00>world<00:06,80>\n" +
            "[00:08.00]<00:08.00>Keep<00:08.40> space<00:09.00>\n" +
            "[00:10.00]Bracket [00:10.40]karaoke[00:11.00]"

        val track = registry.parse(raw, parseContext.copy(injectInterludes = false))
        assertNotNull(track)
        assertEquals("en", track!!.language)
        assertEquals(3, track.lines.size)

        // Line 0: leading word "Hello" before first `<00:06,00>` is preserved + comma decimals parsed
        val l0 = track.lines[0]
        assertEquals(5_500L, l0.startTimeMs)
        assertEquals("Hello world", l0.text)
        assertEquals(2, l0.words.size)
        assertEquals("Hello", l0.words[0].text)
        assertEquals(5_500L, l0.words[0].startTimeMs)
        assertEquals(6_000L, l0.words[0].endTimeMs)
        assertTrue(l0.words[0].isTrailingSpace)
        assertEquals("world", l0.words[1].text)
        assertEquals(6_000L, l0.words[1].startTimeMs)
        assertEquals(6_800L, l0.words[1].endTimeMs)

        // Line 1: leading space on second word preserved
        val l1 = track.lines[1]
        assertEquals("Keep space", l1.text)
        assertTrue(l1.words[0].isTrailingSpace)

        // Line 2: bracketed karaoke word timing
        val l2 = track.lines[2]
        assertEquals("Bracket karaoke", l2.text)
        assertEquals(2, l2.words.size)
        assertEquals(10_000L, l2.words[0].startTimeMs)
        assertEquals(10_400L, l2.words[1].startTimeMs)
        assertEquals(11_000L, l2.words[1].endTimeMs)
    }

    @Test
    fun `SrtLyricsParser parses SubRip synced bilingual cues and strips formatting tags`() {
        val srt = """
            1
            00:00:28,840 --> 00:00:35,000
            <i>Baby, baby, baby</i>
            宝贝，宝贝，宝贝

            2
            00:00:35,440 --> 00:00:41,000
            What's it gonna be?
            事情会变成什么样子？
        """.trimIndent()

        val track = registry.parse(srt, parseContext.copy(injectInterludes = false))
        assertNotNull(track)
        assertTrue(track!!.isSynced)
        assertEquals(2, track.lines.size)
        assertEquals(28_840L, track.lines[0].startTimeMs)
        assertEquals(35_000L, track.lines[0].endTimeMs)
        assertEquals("Baby, baby, baby", track.lines[0].text)
        assertEquals("宝贝，宝贝，宝贝", track.lines[0].translation)
    }

    @Test
    fun `OpenSubsonicLyricsProvider preserves synced inline ELRC tags, parses wrapped LRC, respects blank end markers, and ignores duplicate main tracks`() = runTest {
        val song = Song(
            id = "song-os-audit",
            serverId = serverId,
            title = "The Beautiful Ones",
            displayArtist = "Prince/The Revolution",
            albumTitle = "Purple Rain",
            durationMs = 314_000L,
        )

        // Case 1: Synced track with inline `<mm:ss.xx>` inside `line.value` (without `[mm:ss.xx]`)
        val inlineElrcApi = StubLyricsApi(
            structured = persistentListOf(
                SubsonicStructuredLyrics(
                    lang = "en",
                    synced = true,
                    kind = "main",
                    lines = persistentListOf(
                        SubsonicLyricLine(startMs = 10_000L, value = "<00:10.00>Hello <00:10.50>world<00:11.20>"),
                        SubsonicLyricLine(startMs = 12_000L, value = ""), // explicit blank end marker
                        SubsonicLyricLine(startMs = 20_000L, value = "Plain line after interlude"),
                    ),
                ),
                // Duplicate unsynced main track in same language must NOT become fake translation!
                SubsonicStructuredLyrics(
                    lang = "en",
                    synced = false,
                    kind = "main",
                    lines = persistentListOf(
                        SubsonicLyricLine(value = "Hello world"),
                        SubsonicLyricLine(value = "Plain line after interlude"),
                    ),
                ),
            ),
        )
        val inlineTrack = OpenSubsonicLyricsProvider(inlineElrcApi).fetch(song, LyricsFetchOptions())
        assertNotNull(inlineTrack)
        assertTrue(inlineTrack!!.isSynced)
        assertTrue(inlineTrack.isWordByWord)
        assertFalse(inlineTrack.hasTranslation)
        val contentLines = inlineTrack.lines.filterNot { it.isInterlude }
        assertEquals(2, contentLines.size)
        assertEquals("Hello world", contentLines[0].text)
        assertEquals(2, contentLines[0].words.size)
        assertTrue(inlineTrack.lines.any { it.isInterlude && it.startTimeMs >= 11_000L })

        // Case 2: Navidrome serving U+2009 bilingual lines in structuredLyrics
        val bilingualApi = StubLyricsApi(
            structured = persistentListOf(
                SubsonicStructuredLyrics(
                    lang = "xxx",
                    synced = true,
                    lines = persistentListOf(
                        SubsonicLyricLine(startMs = 28_840L, value = "Baby, baby, baby\u2009宝贝，宝贝，宝贝"),
                        SubsonicLyricLine(startMs = 35_440L, value = "What's it gonna be?\u2009事情会变成什么样子？"),
                    ),
                ),
            ),
        )
        val bilingualTrack = OpenSubsonicLyricsProvider(bilingualApi).fetch(song, LyricsFetchOptions())
        assertNotNull(bilingualTrack)
        assertTrue(bilingualTrack!!.hasTranslation)
        val bLines = bilingualTrack.lines.filterNot { it.isInterlude }
        assertEquals("Baby, baby, baby", bLines[0].text)
        assertEquals("宝贝，宝贝，宝贝", bLines[0].translation)

        // Case 3: Unsynced structuredLyrics wrapping raw LRC lines -> parsed as synced!
        val wrappedLrcApi = StubLyricsApi(
            structured = persistentListOf(
                SubsonicStructuredLyrics(
                    lang = "xxx",
                    synced = false,
                    lines = persistentListOf(
                        SubsonicLyricLine(value = "[00:28.84]Baby, baby, baby\u2009宝贝，宝贝，宝贝"),
                        SubsonicLyricLine(value = "[00:35.44]What's it gonna be?\u2009事情会变成什么样子？"),
                    ),
                ),
            ),
        )
        val wrappedTrack = OpenSubsonicLyricsProvider(wrappedLrcApi).fetch(song, LyricsFetchOptions())
        assertNotNull(wrappedTrack)
        assertTrue(wrappedTrack!!.isSynced)
        assertTrue(wrappedTrack.hasTranslation)
        assertEquals(28_840L, wrappedTrack.lines.first { !it.isInterlude }.startTimeMs)
    }

    @Test
    fun `EmbeddedAudioLyricsExtractor reads FLAC Vorbis comments, MP4 clyr, and ID3v2 USLT + SYLT`() {
        val flacBytes = buildSyntheticFlac(
            comments = listOf(
                "TITLE=The Beautiful Ones",
                "LYRICS=[00:28.84]Baby, baby, baby\u2009宝贝，宝贝，宝贝\n[00:35.44]What's it gonna be?\u2009事情会变成什么样子？",
            ),
        )
        val flacExtracted = EmbeddedAudioLyricsExtractor.read(flacBytes)
        assertNotNull(flacExtracted)
        val flacParsed = registry.parse(flacExtracted!!, parseContext)
        assertNotNull(flacParsed)
        assertTrue(flacParsed!!.isSynced)
        assertTrue(flacParsed.hasTranslation)
        assertEquals("Baby, baby, baby", flacParsed.lines.first { !it.isInterlude }.text)
        assertEquals("宝贝，宝贝，宝贝", flacParsed.lines.first { !it.isInterlude }.translation)

        val mp4Bytes = buildSyntheticMp4WithLyrics("[00:10.00]MP4 line")
        assertEquals("[00:10.00]MP4 line", EmbeddedAudioLyricsExtractor.read(mp4Bytes))

        val id3UsltBytes = buildSyntheticId3v2Uslt("[00:12.00]ID3 USLT line")
        assertEquals("[00:12.00]ID3 USLT line", EmbeddedAudioLyricsExtractor.read(id3UsltBytes))

        val id3v24DliBytes = buildSyntheticId3v24UsltWithDli("[00:15.00]ID3v2.4 DLI line")
        assertEquals("[00:15.00]ID3v2.4 DLI line", EmbeddedAudioLyricsExtractor.read(id3v24DliBytes))

        val opusBytes = buildSyntheticOggOpus(
            listOf("LYRICS=[00:20.00]Opus line\u2009Opus翻译"),
        )
        val opusRaw = EmbeddedAudioLyricsExtractor.read(opusBytes)
        assertNotNull(opusRaw)
        val opusParsed = registry.parse(opusRaw!!, parseContext.copy(injectInterludes = false))
        assertNotNull(opusParsed)
        assertTrue(opusParsed!!.isSynced)
        assertTrue(opusParsed.hasTranslation)
        assertEquals("Opus line", opusParsed.lines.single().text)
        assertEquals("Opus翻译", opusParsed.lines.single().translation)
    }

    @Test
    fun `TtmlLyricsParser accepts long XML comment headers over 256 chars and OpenSubsonic splits newline bilingual lines and preserves secondary tracks on raw LRC delegation`() = runTest {
        val longComment = "<!-- " + "x".repeat(320) + " -->"
        val ttml = """
            <?xml version="1.0" encoding="UTF-8"?>
            $longComment
            <tt xmlns="http://www.w3.org/ns/ttml" xml:lang="en">
              <body>
                <div>
                  <p begin="00:00:05.000" end="00:00:08.000">Long header line${'\u2009'}长头部翻译</p>
                </div>
              </body>
            </tt>
        """.trimIndent()
        val parsedTtml = registry.parse(ttml, parseContext.copy(injectInterludes = false))
        assertNotNull(parsedTtml)
        assertTrue(parsedTtml!!.isSynced)
        assertTrue(parsedTtml.hasTranslation)
        assertEquals("Long header line", parsedTtml.lines.single().text)
        assertEquals("长头部翻译", parsedTtml.lines.single().translation)

        val song = Song(
            id = "song-os-newline",
            serverId = serverId,
            title = "The Beautiful Ones",
            displayArtist = "Prince/The Revolution",
            albumTitle = "Purple Rain",
            durationMs = 314_000L,
        )

        // OpenSubsonic structured line with embedded `\n` bilingual cue
        val newlineApi = StubLyricsApi(
            structured = persistentListOf(
                SubsonicStructuredLyrics(
                    lang = "en",
                    synced = true,
                    lines = persistentListOf(
                        SubsonicLyricLine(startMs = 10_000L, value = "Baby, baby, baby\n宝贝，宝贝，宝贝"),
                        SubsonicLyricLine(startMs = 15_000L, value = "What's it gonna be?\n事情会变成什么样子？"),
                    ),
                ),
            ),
        )
        val newlineTrack = OpenSubsonicLyricsProvider(newlineApi).fetch(song, LyricsFetchOptions())
        assertNotNull(newlineTrack)
        assertTrue(newlineTrack!!.hasTranslation)
        val nlContent = newlineTrack.lines.filterNot { it.isInterlude }
        assertEquals("Baby, baby, baby", nlContent[0].text)
        assertEquals("宝贝，宝贝，宝贝", nlContent[0].translation)

        // Raw LRC primary wrapped in unsynced structuredLyrics + synced secondary translation track
        val rawWithSecondaryApi = StubLyricsApi(
            structured = persistentListOf(
                SubsonicStructuredLyrics(
                    lang = "en",
                    synced = false,
                    kind = "main",
                    lines = persistentListOf(
                        SubsonicLyricLine(value = "[00:10.00]Hello world\n[00:15.00]Second line"),
                    ),
                ),
                SubsonicStructuredLyrics(
                    lang = "zh",
                    synced = true,
                    kind = "translation",
                    lines = persistentListOf(
                        SubsonicLyricLine(startMs = 10_000L, value = "你好世界"),
                        SubsonicLyricLine(startMs = 15_000L, value = "第二行"),
                    ),
                ),
            ),
        )
        val delegatedWithSecondary = OpenSubsonicLyricsProvider(rawWithSecondaryApi).fetch(song, LyricsFetchOptions())
        assertNotNull(delegatedWithSecondary)
        assertTrue(delegatedWithSecondary!!.isSynced)
        assertTrue(delegatedWithSecondary.hasTranslation)
        val dsLines = delegatedWithSecondary.lines.filterNot { it.isInterlude }
        assertEquals("Hello world", dsLines[0].text)
        assertEquals("你好世界", dsLines[0].translation)
    }

    private fun buildSyntheticFlac(comments: List<String>): ByteArray {
        val vc = ByteArrayOutputStream()
        fun writeLe32(v: Int) {
            val b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
            vc.write(b)
        }
        val vendor = "test-flac".toByteArray(Charsets.UTF_8)
        writeLe32(vendor.size)
        vc.write(vendor)
        writeLe32(comments.size)
        for (c in comments) {
            val bytes = c.toByteArray(Charsets.UTF_8)
            writeLe32(bytes.size)
            vc.write(bytes)
        }
        val vcBytes = vc.toByteArray()

        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        // Dummy PICTURE block (type 6, 32 bytes) to verify skipping works
        out.write(byteArrayOf(6, 0, 0, 32))
        out.write(ByteArray(32))
        // Last metadata block: VORBIS_COMMENT (0x80 | 4)
        out.write(
            byteArrayOf(
                (0x80 or 4).toByte(),
                ((vcBytes.size ushr 16) and 0xFF).toByte(),
                ((vcBytes.size ushr 8) and 0xFF).toByte(),
                (vcBytes.size and 0xFF).toByte(),
            ),
        )
        out.write(vcBytes)
        return out.toByteArray()
    }

    private fun buildSyntheticMp4WithLyrics(lyrics: String): ByteArray {
        fun box(type: ByteArray, payload: ByteArray): ByteArray {
            val total = 8 + payload.size
            val buf = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
            buf.putInt(total)
            buf.put(type)
            buf.put(payload)
            return buf.array()
        }
        val textBytes = lyrics.toByteArray(Charsets.UTF_8)
        val dataPayload = ByteBuffer.allocate(8 + textBytes.size).order(ByteOrder.BIG_ENDIAN)
            .putInt(1) // UTF-8
            .putInt(0)
            .put(textBytes)
            .array()
        val dataBox = box("data".toByteArray(Charsets.US_ASCII), dataPayload)
        val lyrBox = box(byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte()), dataBox)
        val ilstBox = box("ilst".toByteArray(Charsets.US_ASCII), lyrBox)
        val metaPayload = ByteArray(4) + ilstBox // 4-byte FullBox version/flags
        val metaBox = box("meta".toByteArray(Charsets.US_ASCII), metaPayload)
        val udtaBox = box("udta".toByteArray(Charsets.US_ASCII), metaBox)
        val moovBox = box("moov".toByteArray(Charsets.US_ASCII), udtaBox)
        val ftypBox = box("ftyp".toByteArray(Charsets.US_ASCII), "M4A \u0000\u0000\u0000\u0000".toByteArray(Charsets.US_ASCII))
        return ftypBox + moovBox
    }

    private fun buildSyntheticId3v2Uslt(lyrics: String): ByteArray {
        val textBytes = lyrics.toByteArray(Charsets.UTF_8)
        // encoding=3 (UTF-8), lang="eng", empty desc + 0x00, lyrics
        val framePayload = byteArrayOf(3, 'e'.code.toByte(), 'n'.code.toByte(), 'g'.code.toByte(), 0) + textBytes
        val frameHeader = ByteBuffer.allocate(10).order(ByteOrder.BIG_ENDIAN)
            .put("USLT".toByteArray(Charsets.US_ASCII))
            .putInt(framePayload.size)
            .putShort(0)
            .array()
        val tagSize = frameHeader.size + framePayload.size
        val id3Header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
            3, 0, 0,
            ((tagSize ushr 21) and 0x7F).toByte(),
            ((tagSize ushr 14) and 0x7F).toByte(),
            ((tagSize ushr 7) and 0x7F).toByte(),
            (tagSize and 0x7F).toByte(),
        )
        return id3Header + frameHeader + framePayload
    }

    private fun buildSyntheticId3v24UsltWithDli(lyrics: String): ByteArray {
        val textBytes = lyrics.toByteArray(Charsets.UTF_8)
        val usltBody = byteArrayOf(3, 'e'.code.toByte(), 'n'.code.toByte(), 'g'.code.toByte(), 0) + textBytes
        // Prepend 4-byte syncsafe Data Length Indicator (`frameFlags = 0x0001`)
        val dli = byteArrayOf(
            ((usltBody.size ushr 21) and 0x7F).toByte(),
            ((usltBody.size ushr 14) and 0x7F).toByte(),
            ((usltBody.size ushr 7) and 0x7F).toByte(),
            (usltBody.size and 0x7F).toByte(),
        )
        val framePayload = dli + usltBody
        val frameHeader = byteArrayOf(
            'U'.code.toByte(), 'S'.code.toByte(), 'L'.code.toByte(), 'T'.code.toByte(),
            ((framePayload.size ushr 21) and 0x7F).toByte(),
            ((framePayload.size ushr 14) and 0x7F).toByte(),
            ((framePayload.size ushr 7) and 0x7F).toByte(),
            (framePayload.size and 0x7F).toByte(),
            0, 1, // Data Length Indicator flag
        )
        val tagSize = frameHeader.size + framePayload.size
        val id3Header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
            4, 0, 0,
            ((tagSize ushr 21) and 0x7F).toByte(),
            ((tagSize ushr 14) and 0x7F).toByte(),
            ((tagSize ushr 7) and 0x7F).toByte(),
            (tagSize and 0x7F).toByte(),
        )
        return id3Header + frameHeader + framePayload
    }

    private fun buildSyntheticOggOpus(comments: List<String>): ByteArray {
        fun oggPage(packet: ByteArray): ByteArray {
            require(packet.size < 255)
            val hdr = ByteArray(28)
            "OggS".toByteArray(Charsets.US_ASCII).copyInto(hdr, 0)
            hdr[26] = 1
            hdr[27] = packet.size.toByte()
            return hdr + packet
        }
        val opusHead = "OpusHead".toByteArray(Charsets.US_ASCII) + ByteArray(11)
        val tags = ByteArrayOutputStream()
        tags.write("OpusTags".toByteArray(Charsets.US_ASCII))
        fun writeLe32(v: Int) {
            tags.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        }
        val vendor = "opus-test".toByteArray(Charsets.UTF_8)
        writeLe32(vendor.size)
        tags.write(vendor)
        writeLe32(comments.size)
        for (c in comments) {
            val b = c.toByteArray(Charsets.UTF_8)
            writeLe32(b.size)
            tags.write(b)
        }
        return oggPage(opusHead) + oggPage(tags.toByteArray())
    }
}

private class StubLyricsApi(
    private val structured: ImmutableList<SubsonicStructuredLyrics> = persistentListOf(),
    private val legacy: SubsonicLegacyLyrics? = null,
) : SubsonicApiClient {
    override suspend fun getLyricsBySongId(serverId: ServerId, songId: String): ImmutableList<SubsonicStructuredLyrics> = structured
    override suspend fun getLyrics(serverId: ServerId, artist: String?, title: String?): SubsonicLegacyLyrics? = legacy
    override suspend fun getOpenSubsonicExtensions(baseUrl: String, fallbackUrl: String?, allowInsecureHttp: Boolean, pinnedCertSha256: String?): OpenSubsonicCapabilities = error("unused")
    override suspend fun ping(server: ServerConfig, secret: String): PingResult = error("unused")
    override suspend fun ping(serverId: ServerId): PingResult = error("unused")
    override suspend fun getAlbumList2(serverId: ServerId, type: AlbumListType, size: Int, offset: Int, genre: String?, musicFolderId: String?, fromYear: Int?, toYear: Int?): ImmutableList<Album> = error("unused")
    override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = error("unused")
    override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> = error("unused")
    override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
    override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> = error("unused")
    override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
    override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = error("unused")
    override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?): StarredItems = error("unused")
    override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = error("unused")
    override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?): IndexesResult = error("unused")
    override suspend fun search3(serverId: ServerId, query: String, artistCount: Int, artistOffset: Int, albumCount: Int, albumOffset: Int, songCount: Int, songOffset: Int, musicFolderId: String?): SearchResults = error("unused")
    override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = error("unused")
    override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?): ImmutableList<Song> = error("unused")
    override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = error("unused")
    override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = error("unused")
}
