package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LocalContainerCopyrightReaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `extracts ID3v2 TCOP, ID3v2_2 TCR, and TXXX COPYRIGHT from MP3`() {
        val mp3V23 = buildId3v23(
            "TIT2" to utf8TextFrame("Track"),
            "TCOP" to utf8TextFrame("℗ 2023 Universal Music Ltd."),
        )
        assertEquals("℗ 2023 Universal Music Ltd.", LocalLegacyTagReader.read(mp3V23.inputStream())?.copyright)
        assertEquals("℗ 2023 Universal Music Ltd.", LocalContainerCopyrightReader.read(mp3V23))

        val mp3V22 = buildId3v22(
            "TT2" to isoTextFrame("Old Track"),
            "TCR" to isoTextFrame("© 1998 Indie Label"),
        )
        assertEquals("© 1998 Indie Label", LocalLegacyTagReader.read(mp3V22.inputStream())?.copyright)

        val mp3Txxx = buildId3v23(
            "TXXX" to txxxUtf8Frame("COPYRIGHT", "℗ 2021 Custom Records"),
        )
        assertEquals("℗ 2021 Custom Records", LocalLegacyTagReader.read(mp3Txxx.inputStream())?.copyright)

        val mp3NoCopyright = buildId3v23(
            "TIT2" to utf8TextFrame("No Copyright"),
            "TCOP" to utf8TextFrame("   "),
        )
        assertNull(LocalLegacyTagReader.read(mp3NoCopyright.inputStream())?.copyright)
    }

    @Test
    fun `extracts WAV LIST INFO ICOP and prefers ID3 TCOP over ICOP even after large data chunk`() {
        val infoOnly = buildWav(
            pcmBytes = ByteArray(1024),
            infoSubchunks = listOf(
                "INAM" to "Sunset",
                "ICOP" to "© 2020 Wave Studio",
            ),
        )
        assertEquals("© 2020 Wave Studio", WavRiffTagReader.read(infoOnly)?.copyright)
        assertEquals("© 2020 Wave Studio", LocalContainerCopyrightReader.read(infoOnly))

        val id3AndInfo = buildWav(
            pcmBytes = ByteArray(64 * 1024),
            infoSubchunks = listOf("ICOP" to "Fallback INFO Copyright"),
            id3Chunk = buildId3v23("TCOP" to utf8TextFrame("℗ 2024 Mastered Records")),
        )
        val wavFile = tempFolder.newFile("master.wav").apply { writeBytes(id3AndInfo) }
        assertEquals("℗ 2024 Mastered Records", WavRiffTagReader.read(wavFile)?.copyright)
        assertEquals("℗ 2024 Mastered Records", LocalContainerCopyrightReader.read(wavFile))
    }

    @Test
    fun `extracts Vorbis COPYRIGHT from FLAC, OGG Vorbis, Opus, and ID3-wrapped FLAC`() {
        val flac = buildFlac(
            listOf(
                "TITLE=Starlight",
                "copyright=℗ 2022 Flac Label",
            ),
        )
        assertEquals("℗ 2022 Flac Label", LocalContainerCopyrightReader.read(flac))
        assertEquals("℗ 2022 Flac Label", LocalContainerCopyrightReader.read(flac.inputStream()))

        val flacBlank = buildFlac(listOf("TITLE=Empty", "COPYRIGHT=   "))
        assertNull(LocalContainerCopyrightReader.read(flacBlank))

        // Leading ID3 + FLAC prefers Vorbis COPYRIGHT when both exist, and falls back to ID3 TCOP when Vorbis lacks it
        val id3Header = buildId3v23("TCOP" to utf8TextFrame("ID3 Fallback"))
        val wrappedWithBoth = id3Header + flac
        assertEquals("℗ 2022 Flac Label", LocalContainerCopyrightReader.read(wrappedWithBoth))
        val wrappedId3Only = id3Header + flacBlank
        assertEquals("ID3 Fallback", LocalContainerCopyrightReader.read(wrappedId3Only))

        val oggVorbis = buildOggCommentStream(
            headerPrefix = byteArrayOf(3) + "vorbis".toByteArray(Charsets.US_ASCII),
            comments = listOf("ARTIST=Ogg Artist", "COPYRIGHT=© 2019 Vorbis Collective"),
        )
        assertEquals("© 2019 Vorbis Collective", LocalContainerCopyrightReader.read(oggVorbis))

        val opus = buildOggCommentStream(
            headerPrefix = "OpusTags".toByteArray(Charsets.US_ASCII),
            comments = listOf("TITLE=Opus Track", "COPYRIGHT=℗ 2025 Opus Music Group"),
        )
        assertEquals("℗ 2025 Opus Music Group", LocalContainerCopyrightReader.read(opus))
    }

    @Test
    fun `extracts MP4 cprt, copyright-symbol cpy, udta cprt, freeform COPYRIGHT, and non-faststart moov`() {
        val ilstCprt = buildMp4WithIlst(
            mp4Box("cprt", mp4DataAtom(typeIndicator = 1, text = "℗ 2023 Apple Digital Master")),
        )
        assertEquals("℗ 2023 Apple Digital Master", LocalContainerCopyrightReader.read(ilstCprt))

        val ilstCprtUtf16 = buildMp4WithIlst(
            mp4Box("cprt", mp4DataAtom(typeIndicator = 2, text = "℗ 2024 滚石唱片")),
        )
        assertEquals("℗ 2024 滚石唱片", LocalContainerCopyrightReader.read(ilstCprtUtf16))

        val ilstCpy = buildMp4WithIlst(
            mp4RawBox(
                byteArrayOf(0xA9.toByte(), 'c'.code.toByte(), 'p'.code.toByte(), 'y'.code.toByte()),
                mp4DataAtom(typeIndicator = 1, text = "© 2018 QuickTime Studio"),
            ),
        )
        assertEquals("© 2018 QuickTime Studio", LocalContainerCopyrightReader.read(ilstCpy))

        val freeform = buildMp4WithIlst(
            mp4Box(
                "----",
                mp4Box("mean", ByteArray(4) + "com.apple.iTunes".toByteArray(Charsets.UTF_8)) +
                    mp4Box("name", ByteArray(4) + "COPYRIGHT".toByteArray(Charsets.UTF_8)) +
                    mp4DataAtom(typeIndicator = 1, text = "℗ 2020 Freeform Label"),
            ),
        )
        assertEquals("℗ 2020 Freeform Label", LocalContainerCopyrightReader.read(freeform))

        // ISO 14496-12 moov -> udta -> cprt FullBox
        val udtaCprtPayload = ByteArray(6) + "℗ 2017 ISO Box Records\u0000".toByteArray(Charsets.UTF_8)
        val isoUdtaCprt = mp4Box("ftyp", "M4A ".toByteArray(Charsets.US_ASCII) + ByteArray(8)) +
            mp4Box("moov", mp4Box("udta", mp4Box("cprt", udtaCprtPayload)))
        assertEquals("℗ 2017 ISO Box Records", LocalContainerCopyrightReader.read(isoUdtaCprt))

        // Non-faststart MP4 with mdat BEFORE moov -> O(1) seek over mdat via File / SeekableByteChannel
        val nonFastStart = mp4Box("ftyp", "M4A ".toByteArray(Charsets.US_ASCII) + ByteArray(8)) +
            mp4Box("mdat", ByteArray(32 * 1024)) +
            mp4Box("moov", mp4Box("meta", ByteArray(4) + mp4Box("ilst", mp4Box("cprt", mp4DataAtom(1, "℗ 2025 Late Moov")))))
        val mp4File = tempFolder.newFile("late_moov.m4a").apply { writeBytes(nonFastStart) }
        assertEquals("℗ 2025 Late Moov", LocalContainerCopyrightReader.read(mp4File))
    }

    @Test
    fun `extracts AIFF copyright chunk and aggregates local album copyright cleanly`() {
        val aiff = buildAiff(copyrightText = "© 2016 AIFF Press")
        assertEquals("© 2016 AIFF Press", LocalContainerCopyrightReader.read(aiff))

        val serverId = ServerId("local:copyright-test")
        val tracks = listOf(
            sampleLocalFile("a/01.flac", album = "Album With Copyright", copyright = "   "),
            sampleLocalFile("a/02.flac", album = "Album With Copyright", copyright = "℗ 2023 Label B"),
            sampleLocalFile("a/03.flac", album = "Album With Copyright", copyright = "℗ 2023 Label A"),
            sampleLocalFile("a/04.flac", album = "Album With Copyright", copyright = "℗ 2023 Label A"),
            sampleLocalFile("b/01.flac", album = "Album Without Copyright", copyright = null),
            sampleLocalFile("b/02.flac", album = "Album Without Copyright", copyright = "\u0000  "),
        )
        val built = LocalAudioTagParser.buildLibrary(serverId = serverId, files = tracks)
        val byTitle = built.albums.associateBy { it.title }
        assertEquals("℗ 2023 Label A", byTitle.getValue("Album With Copyright").copyright)
        assertNull(byTitle.getValue("Album Without Copyright").copyright)
    }

    @Test
    fun `CUE REM COPYRIGHT propagates to expanded virtual album`() {
        val cueText = """
            REM GENRE Jazz
            REM DATE 2021
            REM COPYRIGHT "℗ 2021 Blue Note Records"
            PERFORMER "Miles"
            TITLE "Live Session"
            FILE "session.flac" WAVE
              TRACK 01 AUDIO
                TITLE "Opening"
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                TITLE "Encore"
                INDEX 01 03:00:00
        """.trimIndent()
        val sheet = LocalCueParser.parse(cueText)
        assertEquals("℗ 2021 Blue Note Records", sheet.copyright)

        val source = sampleLocalFile(
            relativeKey = "jazz/session.flac",
            album = "Live Session",
            copyright = null,
            durationMs = 420_000L,
        )
        val expansion = LocalCueExpander.expand(
            files = listOf(source),
            cueSheets = listOf(
                LocalCueInput(
                    relativeKey = "jazz/session.cue",
                    relativeDir = "jazz",
                    sourceFolderUri = "file:///music",
                    sheet = sheet,
                ),
            ),
        )
        val built = LocalAudioTagParser.buildLibrary(ServerId("local:cue"), expansion.files)
        assertEquals("℗ 2021 Blue Note Records", built.albums.single().copyright)
    }

    // -------------------------------------------------------------------------
    // Binary fixture builders
    // -------------------------------------------------------------------------

    private fun sampleLocalFile(
        relativeKey: String,
        album: String,
        copyright: String?,
        durationMs: Long = 180_000L,
    ) = LocalAudioFileMetadata(
        uriString = "file:///music/$relativeKey",
        relativeKey = relativeKey,
        displayName = relativeKey.substringAfterLast('/'),
        parentFolderName = relativeKey.substringBeforeLast('/', ""),
        sizeBytes = 10_000L,
        lastModifiedMs = 1_700_000_000_000L,
        title = relativeKey.substringAfterLast('/').substringBeforeLast('.'),
        artist = "Artist",
        album = album,
        albumArtist = "Artist",
        genre = "Pop",
        year = 2023,
        trackNumber = 1,
        discNumber = 1,
        durationMs = durationMs,
        bitRateKbps = 900,
        samplingRateHz = 44_100,
        mimeType = "audio/flac",
        hasEmbeddedArtwork = false,
        sourceFolderUri = "file:///music",
        copyright = copyright,
    )

    private fun utf8TextFrame(text: String): ByteArray =
        byteArrayOf(3) + text.toByteArray(Charsets.UTF_8)

    private fun isoTextFrame(text: String): ByteArray =
        byteArrayOf(0) + text.toByteArray(Charsets.ISO_8859_1)

    private fun txxxUtf8Frame(description: String, value: String): ByteArray =
        byteArrayOf(3) +
            description.toByteArray(Charsets.UTF_8) +
            byteArrayOf(0) +
            value.toByteArray(Charsets.UTF_8)

    private fun buildId3v23(vararg frames: Pair<String, ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        for ((id, payload) in frames) {
            body.write(id.toByteArray(Charsets.US_ASCII))
            body.write(be32(payload.size))
            body.write(byteArrayOf(0, 0))
            body.write(payload)
        }
        val bodyBytes = body.toByteArray()
        return "ID3".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(3, 0, 0) +
            syncSafe32(bodyBytes.size) +
            bodyBytes
    }

    private fun buildId3v22(vararg frames: Pair<String, ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        for ((id, payload) in frames) {
            body.write(id.toByteArray(Charsets.US_ASCII))
            body.write(
                byteArrayOf(
                    ((payload.size ushr 16) and 0xFF).toByte(),
                    ((payload.size ushr 8) and 0xFF).toByte(),
                    (payload.size and 0xFF).toByte(),
                ),
            )
            body.write(payload)
        }
        val bodyBytes = body.toByteArray()
        return "ID3".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(2, 0, 0) +
            syncSafe32(bodyBytes.size) +
            bodyBytes
    }

    private fun buildWav(
        pcmBytes: ByteArray,
        infoSubchunks: List<Pair<String, String>> = emptyList(),
        id3Chunk: ByteArray? = null,
    ): ByteArray {
        val chunks = ByteArrayOutputStream()
        // Minimal 16-byte PCM fmt chunk
        val fmt = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1) // PCM
            .putShort(2) // stereo
            .putInt(44_100)
            .putInt(176_400)
            .putShort(4)
            .putShort(16)
            .array()
        writeRiffChunk(chunks, "fmt ", fmt)
        writeRiffChunk(chunks, "data", pcmBytes)

        if (infoSubchunks.isNotEmpty()) {
            val listBody = ByteArrayOutputStream()
            listBody.write("INFO".toByteArray(Charsets.US_ASCII))
            for ((id, value) in infoSubchunks) {
                writeRiffChunk(listBody, id, value.toByteArray(Charsets.UTF_8) + byteArrayOf(0))
            }
            writeRiffChunk(chunks, "LIST", listBody.toByteArray())
        }
        if (id3Chunk != null) {
            writeRiffChunk(chunks, "id3 ", id3Chunk)
        }
        val body = chunks.toByteArray()
        return "RIFF".toByteArray(Charsets.US_ASCII) +
            le32(4 + body.size) +
            "WAVE".toByteArray(Charsets.US_ASCII) +
            body
    }

    private fun writeRiffChunk(out: ByteArrayOutputStream, id: String, payload: ByteArray) {
        out.write(id.toByteArray(Charsets.US_ASCII))
        out.write(le32(payload.size))
        out.write(payload)
        if ((payload.size and 1) == 1) out.write(0)
    }

    private fun buildFlac(comments: List<String>): ByteArray {
        val vc = buildVorbisCommentPayload(comments)
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        // Last metadata block (0x80) | VORBIS_COMMENT (4)
        out.write(0x84)
        out.write((vc.size ushr 16) and 0xFF)
        out.write((vc.size ushr 8) and 0xFF)
        out.write(vc.size and 0xFF)
        out.write(vc)
        return out.toByteArray()
    }

    private fun buildVorbisCommentPayload(comments: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        val vendor = "WeiloXTest".toByteArray(Charsets.UTF_8)
        out.write(le32(vendor.size))
        out.write(vendor)
        out.write(le32(comments.size))
        for (c in comments) {
            val bytes = c.toByteArray(Charsets.UTF_8)
            out.write(le32(bytes.size))
            out.write(bytes)
        }
        return out.toByteArray()
    }

    private fun buildOggCommentStream(headerPrefix: ByteArray, comments: List<String>): ByteArray {
        val packet = headerPrefix + buildVorbisCommentPayload(comments)
        val segments = ArrayList<Int>()
        var rem = packet.size
        while (rem >= 255) {
            segments += 255
            rem -= 255
        }
        segments += rem
        val out = ByteArrayOutputStream()
        out.write("OggS".toByteArray(Charsets.US_ASCII))
        out.write(ByteArray(22)) // version, flags, granule, serial, page seq, crc
        out.write(segments.size)
        for (seg in segments) out.write(seg)
        out.write(packet)
        return out.toByteArray()
    }

    private fun buildMp4WithIlst(vararg ilstChildren: ByteArray): ByteArray {
        val ilstPayload = ilstChildren.fold(ByteArray(0)) { acc, next -> acc + next }
        val metaPayload = ByteArray(4) + mp4Box("ilst", ilstPayload)
        val udta = mp4Box("udta", mp4Box("meta", metaPayload))
        return mp4Box("ftyp", "M4A ".toByteArray(Charsets.US_ASCII) + ByteArray(8)) +
            mp4Box("moov", udta)
    }

    private fun mp4Box(type: String, payload: ByteArray): ByteArray =
        mp4RawBox(type.toByteArray(Charsets.ISO_8859_1), payload)

    private fun mp4RawBox(typeBytes: ByteArray, payload: ByteArray): ByteArray =
        be32(8 + payload.size) + typeBytes + payload

    private fun mp4DataAtom(typeIndicator: Int, text: String): ByteArray {
        val textBytes = if (typeIndicator == 2) {
            text.toByteArray(Charsets.UTF_16BE)
        } else {
            text.toByteArray(Charsets.UTF_8)
        }
        val payload = be32(typeIndicator) + ByteArray(4) + textBytes
        return mp4Box("data", payload)
    }

    private fun buildAiff(copyrightText: String): ByteArray {
        val cBytes = copyrightText.toByteArray(Charsets.UTF_8)
        val chunk = ByteArrayOutputStream()
        chunk.write("(c) ".toByteArray(Charsets.US_ASCII))
        chunk.write(be32(cBytes.size))
        chunk.write(cBytes)
        if ((cBytes.size and 1) == 1) chunk.write(0)
        val body = chunk.toByteArray()
        return "FORM".toByteArray(Charsets.US_ASCII) +
            be32(4 + body.size) +
            "AIFF".toByteArray(Charsets.US_ASCII) +
            body
    }

    private fun le32(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte(),
    )

    private fun be32(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )

    private fun syncSafe32(v: Int): ByteArray = byteArrayOf(
        ((v ushr 21) and 0x7F).toByte(),
        ((v ushr 14) and 0x7F).toByte(),
        ((v ushr 7) and 0x7F).toByte(),
        (v and 0x7F).toByte(),
    )
}
