package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.ServerId
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WavRiffTagReaderTest {

    @Test
    fun `parses id3 UTF-16LE tags followed by trailing GBK LIST INFO matching reported WAV structure`() {
        val wavBytes = buildTenohiraLikeWavFixture(
            includeId3 = true,
            includeGbkListInfo = true,
            id3ChunkId = "id3 ",
            dataSize = 176_400, // 1.0s of 44.1kHz 16-bit stereo PCM
            apicSize = 4_096,
        )

        val fromChannel = WavRiffTagReader.read(wavBytes)
        val fromStream = WavRiffTagReader.read(ByteArrayInputStream(wavBytes))

        for (parsed in listOf(fromChannel, fromStream)) {
            assertNotNull(parsed)
            parsed!!
            assertEquals("テノヒラ", parsed.title)
            assertEquals("アンハッピーリフレイン", parsed.album)
            assertEquals("wowaka/初音ミク", parsed.artist)
            assertEquals("wowaka", parsed.albumArtist)
            assertEquals("VOCALOID", parsed.genre)
            assertEquals(2011, parsed.year)
            assertEquals(6, parsed.trackNumber)
            assertEquals(1, parsed.discNumber)
            assertEquals(44_100, parsed.samplingRateHz)
            assertEquals(1_000L, parsed.durationMs)
            assertEquals(1_411, parsed.bitRateKbps)
        }
    }

    @Test
    fun `overrides both null AOSP retriever output and garbled FFmpeg mojibake when building library`() {
        val wavTags = WavRiffTagReader.read(
            buildTenohiraLikeWavFixture(includeId3 = true, includeGbkListInfo = true),
        )
        assertNotNull(wavTags)

        val aospNullBase = LocalAudioFileMetadata(
            uriString = "content://com.android.externalstorage.documents/document/06.wav",
            relativeKey = "Download/06. テノヒラ.wav",
            displayName = "06. テノヒラ.wav",
            parentFolderName = "Download",
            sizeBytes = 52_563_676L,
            lastModifiedMs = 1_700_000_000_000L,
            title = null,
            artist = null,
            album = null,
            albumArtist = null,
            genre = null,
            year = null,
            trackNumber = null,
            discNumber = null,
            durationMs = 297_666L,
            bitRateKbps = 1_411,
            samplingRateHz = 44_100,
            mimeType = "audio/wav",
            hasEmbeddedArtwork = false,
            folderCoverUri = null,
        )

        val oemMojibakeBase = aospNullBase.copy(
            title = "\uFFFDƥΥҥ\uFFFD",
            artist = "wowaka/\uFFFD\uFFFD\uFFFD\uFFFD\uFFFDߥ\uFFFD",
            album = "\uFFFD\uFFFD\uFFFD\uFFFD\uFFFDϥåԩ`\uFFFD\uFFFD\uFFFDե쥤\uFFFD\uFFFD",
            albumArtist = "wowaka",
            genre = "VOCALOID",
        )

        val serverId = ServerId("local:wav-test")
        for (base in listOf(aospNullBase, oemMojibakeBase)) {
            val merged = LocalAudioTagParser.applyWavTagFallback(base, wavTags)
            val library = LocalAudioTagParser.buildLibrary(serverId, listOf(merged))

            val song = library.songs.single()
            val album = library.albums.single()
            assertEquals("アンハッピーリフレイン", song.albumTitle)
            assertEquals("アンハッピーリフレイン", album.title)
            assertEquals("テノヒラ", song.title)
            assertEquals("wowaka/初音ミク", song.displayArtist)
            assertEquals("wowaka", song.displayAlbumArtist)
            assertEquals(6, song.trackNumber)
            assertEquals(1, song.discNumber)
            assertEquals(2011, song.year)
            assertEquals(listOf("VOCALOID"), song.genres)
            assertEquals(listOf("A", "B"), song.composers)
            // Retriever durationMs should be preserved when > 0
            assertEquals(297_666L, song.durationMs)
        }
    }

    @Test
    fun `decodes GBK LIST INFO chunks with odd-size RIFF alignment when id3 chunk is absent`() {
        val wavBytes = buildTenohiraLikeWavFixture(
            includeId3 = false,
            includeGbkListInfo = true,
        )

        val parsed = WavRiffTagReader.read(wavBytes)
        assertNotNull(parsed)
        parsed!!
        assertEquals("テノヒラ", parsed.title)
        assertEquals("アンハッピーリフレイン", parsed.album)
        assertEquals("wowaka/初音ミク", parsed.artist)
        assertEquals("VOCALOID", parsed.genre)
        assertEquals(2011, parsed.year)
        assertEquals(6, parsed.trackNumber)
    }

    @Test
    fun `parses uppercase ID3 v2_4 UTF-8 frames, TXXX albumArtist, and fills gaps from LIST INFO`() {
        val id3Body = ByteArrayOutputStream().apply {
            write(id3v24Frame("TIT2", byteArrayOf(0x03) + "夜に駆ける".toByteArray(Charsets.UTF_8)))
            write(id3v24Frame("TALB", byteArrayOf(0x03) + "THE BOOK".toByteArray(Charsets.UTF_8)))
            write(id3v24Frame("TPE1", byteArrayOf(0x03) + "YOASOBI".toByteArray(Charsets.UTF_8)))
            write(
                id3v24Frame(
                    "TXXX",
                    byteArrayOf(0x03) +
                        "ALBUMARTIST".toByteArray(Charsets.UTF_8) +
                        byteArrayOf(0x00) +
                        "YOASOBI".toByteArray(Charsets.UTF_8),
                ),
            )
            write(id3v24Frame("TDRC", byteArrayOf(0x03) + "2021-01-06".toByteArray(Charsets.UTF_8)))
            write(id3v24Frame("TCON", byteArrayOf(0x03) + "(17)J-Pop".toByteArray(Charsets.UTF_8)))
        }.toByteArray()
        val id3ChunkPayload = buildId3Header(versionMajor = 4, bodySize = id3Body.size) + id3Body

        // LIST/INFO appears BEFORE ID3 and supplies ITRK (track) while attempting a different IPRD (album)
        val infoPayload = ByteArrayOutputStream().apply {
            write("INFO".toByteArray(Charsets.US_ASCII))
            write(riffChunk("IPRD", "Stale Info Album\u0000".toByteArray(Charsets.UTF_8)))
            write(riffChunk("ITRK", "2/9\u0000".toByteArray(Charsets.UTF_8)))
        }.toByteArray()

        val wav = buildRiffWave(
            riffChunk("fmt ", buildPcmFmtChunk()),
            riffChunk("LIST", infoPayload),
            riffChunk("data", ByteArray(64)),
            riffChunk("ID3 ", id3ChunkPayload),
        )

        val parsed = WavRiffTagReader.read(wav)
        assertNotNull(parsed)
        parsed!!
        assertEquals("夜に駆ける", parsed.title)
        assertEquals("THE BOOK", parsed.album) // ID3 takes precedence over earlier LIST/INFO
        assertEquals("YOASOBI", parsed.artist)
        assertEquals("YOASOBI", parsed.albumArtist)
        assertEquals(2021, parsed.year)
        assertEquals("J-Pop", parsed.genre)
        assertEquals(2, parsed.trackNumber) // Filled from LIST/INFO gap
    }

    @Test
    fun `parses ID3v2_3 UTF-16BE and ID3v2_2 frames safely`() {
        val v23Body = ByteArrayOutputStream().apply {
            write(id3v23Frame("TIT2", byteArrayOf(0x01, 0xFE.toByte(), 0xFF.toByte()) + "千本桜".toByteArray(Charsets.UTF_16BE)))
            write(id3v23Frame("TALB", byteArrayOf(0x02) + "黒うさP".toByteArray(Charsets.UTF_16BE)))
        }.toByteArray()
        val v23Wav = buildRiffWave(
            riffChunk("fmt ", buildPcmFmtChunk()),
            riffChunk("data", ByteArray(16)),
            riffChunk("id3 ", buildId3Header(3, v23Body.size) + v23Body),
        )
        val v23 = WavRiffTagReader.read(v23Wav)
        assertNotNull(v23)
        assertEquals("千本桜", v23!!.title)
        assertEquals("黒うさP", v23.album)

        val v22Body = ByteArrayOutputStream().apply {
            write(id3v22Frame("TT2", byteArrayOf(0x00) + "Track Two".toByteArray(Charsets.ISO_8859_1)))
            write(id3v22Frame("TAL", byteArrayOf(0x00) + "Classic Album".toByteArray(Charsets.ISO_8859_1)))
            write(id3v22Frame("TP1", byteArrayOf(0x00) + "Vintage Artist".toByteArray(Charsets.ISO_8859_1)))
            write(id3v22Frame("TRK", byteArrayOf(0x00) + "4/10".toByteArray(Charsets.ISO_8859_1)))
            write(id3v22Frame("TYE", byteArrayOf(0x00) + "1999".toByteArray(Charsets.ISO_8859_1)))
        }.toByteArray()
        val v22Wav = buildRiffWave(
            riffChunk("fmt ", buildPcmFmtChunk()),
            riffChunk("data", ByteArray(16)),
            riffChunk("id3 ", buildId3Header(2, v22Body.size) + v22Body),
        )
        val v22 = WavRiffTagReader.read(v22Wav)
        assertNotNull(v22)
        assertEquals("Track Two", v22!!.title)
        assertEquals("Classic Album", v22.album)
        assertEquals("Vintage Artist", v22.artist)
        assertEquals(4, v22.trackNumber)
        assertEquals(1999, v22.year)
    }

    @Test
    fun `seeks over large data and APIC payloads without reading their bytes`() {
        val dataSize = 1_048_576 // 1MB synthetic audio payload
        val apicSize = 65_536
        val wavBytes = buildTenohiraLikeWavFixture(
            includeId3 = true,
            includeGbkListInfo = true,
            dataSize = dataSize,
            apicSize = apicSize,
        )

        val countingChannel = CountingSeekableChannel(wavBytes)
        val parsed = WavRiffTagReader.read(countingChannel)

        assertNotNull(parsed)
        assertEquals("アンハッピーリフレイン", parsed!!.album)
        assertEquals("VOCALOID", parsed.genre)
        assertEquals(2011, parsed.year)
        // Must have skipped both 1MB data chunk and 64KB APIC frame rather than reading them into RAM
        assertTrue(
            "Expected < 4096 bytes read, but read ${countingChannel.totalBytesRead} bytes",
            countingChannel.totalBytesRead < 4_096L,
        )
    }

    @Test
    fun `handles malformed, truncated, and non-WAV inputs without throwing`() {
        assertNull(WavRiffTagReader.read(ByteArray(0)))
        assertNull(WavRiffTagReader.read("ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0000".toByteArray()))
        assertNull(WavRiffTagReader.read("RIFF\u0010\u0000\u0000\u0000AVI ".toByteArray()))

        // Truncated chunk declaring a huge 1GB size
        val truncatedChunk = ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(Charsets.US_ASCII))
            write(int32LE(40))
            write("WAVE".toByteArray(Charsets.US_ASCII))
            write("data".toByteArray(Charsets.US_ASCII))
            write(int32LE(0x4000_0000))
            write(ByteArray(16))
        }.toByteArray()
        val truncatedParsed = WavRiffTagReader.read(truncatedChunk)
        assertTrue(truncatedParsed == null || !truncatedParsed.hasAnyTag)

        // Odd-sized final LIST/INFO chunk without trailing pad byte at EOF
        val unpaddedFinalInfo = ByteArrayOutputStream().apply {
            write("INFO".toByteArray(Charsets.US_ASCII))
            write("IPRD".toByteArray(Charsets.US_ASCII))
            write(int32LE(7)) // odd size, no trailing pad byte
            write("MyAlbum".toByteArray(Charsets.UTF_8))
        }.toByteArray()
        val unpaddedWav = ByteArrayOutputStream().apply {
            val body = ByteArrayOutputStream().apply {
                write("WAVE".toByteArray(Charsets.US_ASCII))
                write("LIST".toByteArray(Charsets.US_ASCII))
                write(int32LE(unpaddedFinalInfo.size))
                write(unpaddedFinalInfo)
            }.toByteArray()
            write("RIFF".toByteArray(Charsets.US_ASCII))
            write(int32LE(body.size))
            write(body)
        }.toByteArray()
        val unpaddedParsed = WavRiffTagReader.read(unpaddedWav)
        assertNotNull(unpaddedParsed)
        assertEquals("MyAlbum", unpaddedParsed!!.album)
    }

    @Test
    fun `identifies wav filenames and mime types accurately`() {
        assertTrue(WavRiffTagReader.isWavFile("06. テノヒラ.wav"))
        assertTrue(WavRiffTagReader.isWavFile("TRACK.WAV"))
        assertTrue(WavRiffTagReader.isWavFile("audio.bin", "audio/x-wav"))
        assertFalse(WavRiffTagReader.isWavFile("song.flac", "audio/flac"))
        assertFalse(WavRiffTagReader.isWavFile("song.mp3", "audio/mpeg"))
    }

    @Test
    fun `parses WAVE_FORMAT_EXTENSIBLE 32-bit float WAV with APIC cover, USLT lyrics, and odd id3 chunk`() {
        val fakeJpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
            0x00, 0x01, 0x01, 0x00, 0x00, 0x48, 0x00, 0x48, 0x00, 0x00,
            0xFF.toByte(), 0xD9.toByte(),
        )
        val apicPayload = ByteArrayOutputStream().apply {
            write(0x00) // ISO-8859-1
            write("image/jpeg".toByteArray(Charsets.US_ASCII))
            write(0x00)
            write(0x03) // Front Cover
            write(0x00) // Empty description
            write(fakeJpeg)
        }.toByteArray()
        val sampleLyrics = "[00:01.000]<00:01.000>Hello <00:01.500>world\n[00:03.000]Line two"
        val usltPayload = ByteArrayOutputStream().apply {
            write(0x01) // UTF-16 with BOM
            write("XXX".toByteArray(Charsets.US_ASCII))
            write(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00)) // Empty UTF-16LE descriptor
            write(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
            write(sampleLyrics.toByteArray(Charsets.UTF_16LE))
        }.toByteArray()

        val id3Body = ByteArrayOutputStream().apply {
            write(id3v23Frame("TIT2", utf16LeFrame("Sample Track")))
            write(id3v23Frame("TPE1", utf16LeFrame("Sample Artist")))
            write(id3v23Frame("TALB", utf16LeFrame("Sample Album ~Binaural~")))
            write(id3v23Frame("TRCK", utf16LeFrame("8")))
            write(id3v23Frame("TPOS", utf16LeFrame("1")))
            write(id3v23Frame("TCON", utf16LeFrame("Pop Rock")))
            write(id3v23Frame("TPE2", utf16LeFrame("Sample Artist")))
            write(id3v23Frame("TCOM", utf16LeFrame("Composer A/Composer B")))
            write(id3v23Frame("USLT", usltPayload))
            write(id3v23Frame("APIC", apicPayload))
            write(id3v23Frame("TYER", byteArrayOf(0x00) + "1991".toByteArray(Charsets.ISO_8859_1)))
            write(ByteArray(2)) // Keep total id3 chunk size odd so RIFF pad byte is exercised
        }.toByteArray()
        val id3Payload = buildId3Header(3, id3Body.size) + id3Body
        assertEquals(1, id3Payload.size and 1)

        val infoBody = ByteArrayOutputStream().apply {
            write("INFO".toByteArray(Charsets.US_ASCII))
            write(riffChunk("INAM", "Sample Track\u0000".toByteArray(Charsets.US_ASCII)))
            write(riffChunk("IMUS", "Composer A/Composer B\u0000".toByteArray(Charsets.US_ASCII)))
            write(riffChunk("IPRO", "Sample Artist\u0000".toByteArray(Charsets.US_ASCII)))
        }.toByteArray()

        val wavBytes = buildRiffWave(
            riffChunk("fmt ", buildExtensibleFloat32FmtChunk()),
            riffChunk("data", ByteArray(384_000)), // 1.0s @ 48kHz 32-bit stereo
            riffChunk("id3 ", id3Payload),
            riffChunk("LIST", infoBody),
        )

        val tagChannel = CountingSeekableChannel(wavBytes)
        val parsed = WavRiffTagReader.read(tagChannel)
        assertNotNull(parsed)
        parsed!!
        assertEquals("Sample Track", parsed.title)
        assertEquals("Sample Artist", parsed.artist)
        assertEquals("Sample Album ~Binaural~", parsed.album)
        assertEquals("Sample Artist", parsed.albumArtist)
        assertEquals("Composer A/Composer B", parsed.composer)
        assertEquals("Pop Rock", parsed.genre)
        assertEquals(1991, parsed.year)
        assertEquals(8, parsed.trackNumber)
        assertEquals(1, parsed.discNumber)
        assertEquals(48_000, parsed.samplingRateHz)
        assertEquals(3_072, parsed.bitRateKbps)
        assertEquals(32, parsed.bitDepth)
        assertEquals(2, parsed.channelCount)
        assertEquals(1_000L, parsed.durationMs)
        assertTrue(parsed.hasEmbeddedArtwork)
        assertEquals(sampleLyrics, parsed.embeddedLyrics)
        assertTrue(
            "Tag read must seek past 384KB data chunk, read=${tagChannel.totalBytesRead}",
            tagChannel.totalBytesRead < 4_096L,
        )

        // Embedded cover extraction returns exact JPEG payload while seeking past data
        val artChannel = CountingSeekableChannel(wavBytes)
        val extractedArt = WavRiffTagReader.readEmbeddedArtwork(artChannel)
        assertNotNull(extractedArt)
        assertEquals(fakeJpeg.toList(), extractedArt!!.toList())
        assertTrue(
            "Art extraction must seek past 384KB data chunk, read=${artChannel.totalBytesRead}",
            artChannel.totalBytesRead < 4_096L,
        )

        // End-to-end library build propagates coverArtId, bitDepth, channelCount, and embeddedLyrics
        val emptyRetrieverBase = LocalAudioFileMetadata(
            uriString = "file:///music/Sample.wav",
            relativeKey = "Sample.wav",
            displayName = "Sample.wav",
            parentFolderName = "music",
            sizeBytes = wavBytes.size.toLong(),
            lastModifiedMs = 1_700_000_000_000L,
            title = null,
            artist = null,
            album = null,
            albumArtist = null,
            genre = null,
            year = null,
            trackNumber = null,
            discNumber = null,
            durationMs = 0L,
            bitRateKbps = null,
            samplingRateHz = null,
            mimeType = "audio/wav",
            hasEmbeddedArtwork = false,
        )
        val merged = LocalAudioTagParser.applyWavTagFallback(emptyRetrieverBase, parsed)
        val built = LocalAudioTagParser.buildLibrary(ServerId("local:wav"), listOf(merged))
        val song = built.songs.single()
        assertEquals("local-art:audio:file:///music/Sample.wav", song.coverArtId)
        assertEquals(32, song.bitDepth)
        assertEquals(2, song.channelCount)
        assertEquals(48_000, song.samplingRateHz)
        assertEquals(3_072, song.bitRateKbps)
        assertEquals(listOf("Composer A", "Composer B"), song.composers)
        assertEquals(sampleLyrics, built.embeddedLyricsBySongId[song.id])
    }

    @Test
    fun `parses LIST INFO composer and album artist fallbacks and ignores URL APIC frames`() {
        val urlApic = byteArrayOf(0x00) +
            "-->".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(0x00, 0x03, 0x00) +
            "https://example.com/cover.jpg".toByteArray(Charsets.US_ASCII)
        val id3Body = id3v23Frame("APIC", urlApic)
        val infoBody = ByteArrayOutputStream().apply {
            write("INFO".toByteArray(Charsets.US_ASCII))
            write(riffChunk("INAM", "Info Only\u0000".toByteArray(Charsets.US_ASCII)))
            write(riffChunk("IMUS", "Musician Credit\u0000".toByteArray(Charsets.US_ASCII)))
            write(riffChunk("IPRO", "Album Owner\u0000".toByteArray(Charsets.US_ASCII)))
        }.toByteArray()
        val wav = buildRiffWave(
            riffChunk("fmt ", buildPcmFmtChunk()),
            riffChunk("id3 ", buildId3Header(3, id3Body.size) + id3Body),
            riffChunk("LIST", infoBody),
        )

        val parsed = WavRiffTagReader.read(wav)
        assertNotNull(parsed)
        parsed!!
        assertEquals("Info Only", parsed.title)
        assertEquals("Musician Credit", parsed.composer)
        assertEquals("Album Owner", parsed.albumArtist)
        assertEquals(16, parsed.bitDepth)
        assertEquals(2, parsed.channelCount)
        assertFalse(parsed.hasEmbeddedArtwork)
        assertNull(WavRiffTagReader.readEmbeddedArtwork(wav))
    }

    private fun buildTenohiraLikeWavFixture(
        includeId3: Boolean,
        includeGbkListInfo: Boolean,
        id3ChunkId: String = "id3 ",
        dataSize: Int = 256,
        apicSize: Int = 128,
    ): ByteArray {
        val chunks = mutableListOf<ByteArray>()
        chunks += riffChunk("fmt ", buildPcmFmtChunk())
        chunks += riffChunk("data", ByteArray(dataSize))

        if (includeId3) {
            val id3Body = ByteArrayOutputStream().apply {
                write(id3v23Frame("TIT2", utf16LeFrame("テノヒラ")))
                write(id3v23Frame("TALB", utf16LeFrame("アンハッピーリフレイン")))
                write(id3v23Frame("TRCK", utf16LeFrame("6/14")))
                write(id3v23Frame("TPE1", utf16LeFrame("wowaka/初音ミク")))
                write(id3v23Frame("TCOM", utf16LeFrame("A / B")))
                write(id3v23Frame("TPE2", utf16LeFrame("wowaka")))
                write(id3v23Frame("APIC", ByteArray(apicSize) { 0x42 }))
                write(id3v23Frame("USLT", ByteArray(64) { 0x20 }))
                write(id3v23Frame("TPOS", utf16LeFrame("1")))
                write(id3v23Frame("TCON", utf16LeFrame("VOCALOID")))
                write(id3v23Frame("TYER", byteArrayOf(0x00) + "20110518".toByteArray(Charsets.ISO_8859_1)))
                write(ByteArray(32)) // zero padding at end of ID3 tag
            }.toByteArray()
            chunks += riffChunk(id3ChunkId, buildId3Header(3, id3Body.size) + id3Body)
        }

        if (includeGbkListInfo) {
            val gbk = Charset.forName("GB18030")
            val infoBody = ByteArrayOutputStream().apply {
                write("INFO".toByteArray(Charsets.US_ASCII))
                write(riffChunk("IART", "wowaka/初音ミク\u0000".toByteArray(gbk)))
                write(riffChunk("ICRD", "20110518\u0000".toByteArray(Charsets.US_ASCII)))
                write(riffChunk("IGNR", "VOCALOID\u0000".toByteArray(Charsets.US_ASCII)))
                write(riffChunk("INAM", "テノヒラ\u0000".toByteArray(gbk)))
                write(riffChunk("IPRD", "アンハッピーリフレイン\u0000".toByteArray(gbk)))
                write(riffChunk("IPRO", "wowaka\u0000".toByteArray(Charsets.US_ASCII)))
                write(riffChunk("IPRT", "6/14\u0000".toByteArray(Charsets.US_ASCII)))
                write(riffChunk("ITRK", "6\u0000".toByteArray(Charsets.US_ASCII)))
            }.toByteArray()
            chunks += riffChunk("LIST", infoBody)
        }

        return buildRiffWave(*chunks.toTypedArray())
    }

    private fun buildRiffWave(vararg chunks: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().apply {
            write("WAVE".toByteArray(Charsets.US_ASCII))
            chunks.forEach { write(it) }
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(Charsets.US_ASCII))
            write(int32LE(body.size))
            write(body)
        }.toByteArray()
    }

    private fun buildPcmFmtChunk(): ByteArray = byteArrayOf(
        0x01, 0x00, // PCM
        0x02, 0x00, // Stereo
        0x44, 0xAC.toByte(), 0x00, 0x00, // 44100 Hz
        0x10, 0xB1.toByte(), 0x02, 0x00, // 176400 byte/sec
        0x04, 0x00, // block align
        0x10, 0x00, // 16 bits/sample
    )

    private fun buildExtensibleFloat32FmtChunk(): ByteArray = ByteArrayOutputStream().apply {
        write(byteArrayOf(0xFE.toByte(), 0xFF.toByte())) // WAVE_FORMAT_EXTENSIBLE (0xFFFE)
        write(byteArrayOf(0x02, 0x00)) // 2 channels
        write(int32LE(48_000)) // 48000 Hz
        write(int32LE(384_000)) // 384000 byte/sec (3072 kbps)
        write(byteArrayOf(0x08, 0x00)) // block align = 8
        write(byteArrayOf(0x20, 0x00)) // 32 bits/sample
        write(byteArrayOf(0x16, 0x00)) // cbSize = 22
        write(byteArrayOf(0x20, 0x00)) // validBitsPerSample = 32
        write(int32LE(0x00000003)) // stereo channel mask
        // KSDATAFORMAT_SUBTYPE_IEEE_FLOAT GUID
        write(
            byteArrayOf(
                0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10, 0x00,
                0x80.toByte(), 0x00, 0x00, 0xAA.toByte(), 0x00, 0x38, 0x9B.toByte(), 0x71,
            ),
        )
    }.toByteArray()

    private fun riffChunk(id: String, payload: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write(id.toByteArray(Charsets.US_ASCII))
        write(int32LE(payload.size))
        write(payload)
        if ((payload.size and 1) == 1) write(0)
    }.toByteArray()

    private fun buildId3Header(versionMajor: Int, bodySize: Int): ByteArray = byteArrayOf(
        'I'.code.toByte(),
        'D'.code.toByte(),
        '3'.code.toByte(),
        versionMajor.toByte(),
        0x00,
        0x00,
        ((bodySize ushr 21) and 0x7F).toByte(),
        ((bodySize ushr 14) and 0x7F).toByte(),
        ((bodySize ushr 7) and 0x7F).toByte(),
        (bodySize and 0x7F).toByte(),
    )

    private fun id3v23Frame(id: String, payload: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write(id.toByteArray(Charsets.US_ASCII))
        write(int32BE(payload.size))
        write(byteArrayOf(0x00, 0x00))
        write(payload)
    }.toByteArray()

    private fun id3v24Frame(id: String, payload: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write(id.toByteArray(Charsets.US_ASCII))
        write(synchsafe32(payload.size))
        write(byteArrayOf(0x00, 0x00))
        write(payload)
    }.toByteArray()

    private fun id3v22Frame(id: String, payload: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write(id.toByteArray(Charsets.US_ASCII))
        write(
            byteArrayOf(
                ((payload.size ushr 16) and 0xFF).toByte(),
                ((payload.size ushr 8) and 0xFF).toByte(),
                (payload.size and 0xFF).toByte(),
            ),
        )
        write(payload)
    }.toByteArray()

    private fun utf16LeFrame(text: String): ByteArray =
        byteArrayOf(0x01, 0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)

    private fun int32LE(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte(),
    )

    private fun int32BE(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )

    private fun synchsafe32(v: Int): ByteArray = byteArrayOf(
        ((v ushr 21) and 0x7F).toByte(),
        ((v ushr 14) and 0x7F).toByte(),
        ((v ushr 7) and 0x7F).toByte(),
        (v and 0x7F).toByte(),
    )

    private class CountingSeekableChannel(
        private val bytes: ByteArray,
    ) : SeekableByteChannel {
        private var open = true
        private var pos = 0
        var totalBytesRead: Long = 0L
            private set

        override fun isOpen(): Boolean = open

        override fun close() {
            open = false
        }

        override fun read(dst: ByteBuffer): Int {
            if (pos >= bytes.size) return -1
            val toRead = minOf(dst.remaining(), bytes.size - pos)
            dst.put(bytes, pos, toRead)
            pos += toRead
            totalBytesRead += toRead.toLong()
            return toRead
        }

        override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()

        override fun position(): Long = pos.toLong()

        override fun position(newPosition: Long): SeekableByteChannel {
            pos = newPosition.toInt()
            return this
        }

        override fun size(): Long = bytes.size.toLong()

        override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException()
    }
}
