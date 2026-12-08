package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.ServerId
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalHiFiAndCueTest {

    private val serverId = ServerId("local:hifi-test")

    @Test
    fun `75fps CUE parser extracts INDEX 00-01, PREGAP, POSTGAP, CATALOG, and REM Hi-Fi metadata`() {
        val cueText = """
            REM GENRE "Jazz"
            REM DATE 2015
            REM ORIGINALDATE 1959-08-17
            REM DISCID 8F0B410B
            REM COMMENT "ExactAudioCopy v1.3"
            REM LABEL "Columbia"
            CATALOG 0074640816328
            PERFORMER "Miles Davis"
            TITLE "Kind of Blue"
            FILE "Kind of Blue.flac" WAVE
              TRACK 01 AUDIO
                TITLE "So What"
                ISRC USSM15900101
                PREGAP 00:02:00
                INDEX 01 00:00:00
              TRACK 02 AUDIO
                TITLE "Freddie Freeloader"
                INDEX 00 09:20:00
                INDEX 01 09:22:37
                POSTGAP 00:01:00
        """.trimIndent()

        val parsed = LocalCueParser.parse(cueText)
        assertEquals("Jazz", parsed.genre)
        assertEquals(2015, parsed.year)
        assertEquals("1959-08-17", parsed.originalReleaseDate)
        assertEquals("8F0B410B", parsed.discId)
        assertEquals("ExactAudioCopy v1.3", parsed.comment)
        assertEquals("Columbia", parsed.recordLabel)
        assertEquals("0074640816328", parsed.catalogNumber)

        val tracks = parsed.files.single().tracks
        assertEquals(2, tracks.size)
        assertEquals(0L, tracks[0].index01Frames75)
        assertEquals(150L, tracks[0].pregapFrames75)
        assertEquals("USSM15900101", tracks[0].isrc)

        val expectedT2Start = (9L * 60L + 22L) * 75L + 37L
        val expectedT2Idx00 = (9L * 60L + 20L) * 75L
        assertEquals(expectedT2Idx00, tracks[1].index00Frames75)
        assertEquals(expectedT2Start, tracks[1].index01Frames75)
        assertEquals(75L, tracks[1].postgapFrames75)

        val physical = LocalAudioFileMetadata(
            uriString = "file:///music/Jazz/Kind of Blue.flac",
            relativeKey = "dir-1/Jazz/Kind of Blue.flac",
            displayName = "Kind of Blue.flac",
            parentFolderName = "Jazz",
            sizeBytes = 500_000_000L,
            lastModifiedMs = 1_700_000_000_000L,
            title = null,
            artist = null,
            album = null,
            albumArtist = null,
            genre = null,
            year = null,
            trackNumber = null,
            discNumber = null,
            durationMs = 1_200_000L,
            bitRateKbps = 2_800,
            samplingRateHz = 44_100,
            bitDepth = 16,
            channelCount = 2,
            mimeType = "audio/flac",
            hasEmbeddedArtwork = true,
            relativeDir = "Jazz",
            sourceFolderUri = "file:///music",
        )
        val expansion = LocalCueExpander.expand(
            listOf(physical),
            listOf(LocalCueInput("dir-1/Jazz/Kind of Blue.cue", "Jazz", "file:///music", parsed)),
        )
        val built = expansion.applyPlaybackPaths(LocalAudioTagParser.buildLibrary(serverId, expansion.files))
        val songs = built.songs.sortedBy { it.trackNumber }
        assertEquals(2, songs.size)
        assertEquals("Jazz", songs[0].relativeDirectoryPath)
        assertEquals("Kind of Blue.flac", songs[0].fileName)
        assertEquals(0L, songs[0].cueFrameRate75Start)
        assertEquals(expectedT2Start, songs[0].cueFrameRate75End)
        assertEquals(150L, songs[0].cuePregapFrames75)
        assertEquals(expectedT2Start, songs[1].cueFrameRate75Start)
        assertEquals(expectedT2Start - expectedT2Idx00, songs[1].cuePregapFrames75)
        assertEquals("Columbia", built.albums.single().recordLabel)
        assertEquals("0074640816328", built.albums.single().catalogNumber)
        assertEquals("1959-08-17", built.albums.single().originalReleaseDate)
    }

    @Test
    fun `LocalTextDecoder decodes CUE across UTF-8, GB18030, Shift-JIS, and Windows-1252`() {
        val gbText = "TITLE \"测试专辑\"\nPERFORMER \"张学友\""
        assertEquals(gbText, LocalTextDecoder.decodeCue(gbText.toByteArray(charset("GB18030")), "AUTO"))

        val sjisText = "TITLE \"東京の夜\"\nPERFORMER \"宇多田ヒカル\""
        assertEquals(sjisText, LocalTextDecoder.decodeCue(sjisText.toByteArray(charset("Shift_JIS")), "AUTO"))

        val cp1252Text = "TITLE \"Café del Mar\"\nPERFORMER \"José Padilla\""
        assertEquals(cp1252Text, LocalTextDecoder.decodeCue(cp1252Text.toByteArray(charset("windows-1252")), "AUTO"))
    }

    @Test
    fun `FLAC embedded binary CUESHEET and Vorbis tags expand automatically in pipeline and external cue wins`(): Unit = runBlocking {
        val flacBytes = buildFlacWithEmbeddedCuesheetAndTags()
        val extra = LocalHiFiTagReader.read(flacBytes, displayName = "AlbumImage.flac")
        assertNotNull(extra)
        assertEquals(-6.25, extra!!.replayGainTrackGainDb!!, 1e-6)
        assertEquals(0.95, extra.replayGainTrackPeak!!, 1e-6)
        assertEquals(-5.90, extra.replayGainAlbumGainDb!!, 1e-6)
        assertEquals(0.98, extra.replayGainAlbumPeak!!, 1e-6)
        assertEquals("Blue Note", extra.recordLabel)
        assertEquals("BLP 4003", extra.catalogNumber)
        assertEquals("Japanese XRCD", extra.releaseVersion)
        assertEquals("1958-10-30", extra.originalReleaseDate)
        assertEquals("mb-alb-4003", extra.albumMusicBrainzId)
        assertEquals(12, extra.dynamicRangeDr)
        assertEquals("TAG", extra.dynamicRangeSource)
        assertNotNull(extra.embeddedCueSheet)

        val entry = DiscoveredAudioFile(
            uriString = "file:///music/Jazz/AlbumImage.flac",
            relativeKey = "dir-1/Jazz/AlbumImage.flac",
            relativeDir = "Jazz",
            displayName = "AlbumImage.flac",
            parentFolderName = "Jazz",
            mimeType = "audio/flac",
            sizeBytes = flacBytes.size.toLong(),
            lastModifiedMs = 1_700_000_000_000L,
            folderCoverUri = null,
            sidecarCoverUri = null,
            sourceFolderUri = "file:///music",
        )

        val pipeline = LocalFolderScanPipeline(LocalScanWorkers())
        var builtFromEmbedded: LocalLibraryBuildResult? = null
        pipeline.scan(
            serverId = serverId,
            revision = LocalScanRevision(
                config = LocalScannerConfig(parseCue = true),
                folders = listOf(LocalFolderEntry("file:///music", "Music")),
                audioFiles = listOf(entry),
                lyrics = emptyMap(),
                sidecarFiles = emptyList(),
            ),
            force = true,
            readAudio = { file, _ ->
                LocalHiFiTagReader.applyTo(
                    base = LocalAudioFileMetadata(
                        uriString = file.uriString,
                        relativeKey = file.relativeKey,
                        displayName = file.displayName,
                        parentFolderName = file.parentFolderName,
                        sizeBytes = file.sizeBytes,
                        lastModifiedMs = file.lastModifiedMs,
                        title = null,
                        artist = null,
                        album = null,
                        albumArtist = null,
                        genre = null,
                        year = null,
                        trackNumber = null,
                        discNumber = null,
                        durationMs = 0L,
                        bitRateKbps = 900,
                        samplingRateHz = null,
                        mimeType = file.mimeType,
                        hasEmbeddedArtwork = false,
                        relativeDir = file.relativeDir,
                        sourceFolderUri = file.sourceFolderUri,
                    ),
                    extra = extra,
                )
            },
            readSidecar = { _, _ -> null },
        ) { built, _ ->
            builtFromEmbedded = built
        }

        val embeddedResult = builtFromEmbedded!!
        assertEquals(2, embeddedResult.songs.size)
        assertEquals(1, embeddedResult.albums.size)
        assertEquals(listOf(1, 2), embeddedResult.songs.map { it.trackNumber })
        assertEquals("Jazz", embeddedResult.songs[0].relativeDirectoryPath)
        assertEquals("Blue Note", embeddedResult.albums.single().recordLabel)
        assertEquals(-5.90, embeddedResult.songs[0].replayGain?.albumGainDb!!, 1e-6)
        assertEquals(12, embeddedResult.songs[0].dynamicRangeDr)
        assertEquals("TAG", embeddedResult.songs[0].dynamicRangeSource)

        // When an external .cue file exists, it overrides the embedded FLAC CUESHEET.
        val externalCue = LocalLibrarySidecar(
            uri = "file:///music/Jazz/AlbumImage.cue",
            displayName = "AlbumImage.cue",
            relativeDir = "Jazz",
            sourceFolderUri = "file:///music",
            kind = LocalLibrarySidecarKind.CUE,
            fileStamp = LocalFileStamp(128L, 1_700_000_000_000L),
            rootId = "dir-1",
        )
        var builtFromExternal: LocalLibraryBuildResult? = null
        pipeline.scan(
            serverId = serverId,
            revision = LocalScanRevision(
                config = LocalScannerConfig(parseCue = true),
                folders = listOf(LocalFolderEntry("file:///music", "Music")),
                audioFiles = listOf(entry),
                lyrics = emptyMap(),
                sidecarFiles = listOf(externalCue),
            ),
            force = true,
            readAudio = { file, _ ->
                LocalHiFiTagReader.applyTo(
                    base = LocalAudioFileMetadata(
                        uriString = file.uriString,
                        relativeKey = file.relativeKey,
                        displayName = file.displayName,
                        parentFolderName = file.parentFolderName,
                        sizeBytes = file.sizeBytes,
                        lastModifiedMs = file.lastModifiedMs,
                        title = null,
                        artist = null,
                        album = null,
                        albumArtist = null,
                        genre = null,
                        year = null,
                        trackNumber = null,
                        discNumber = null,
                        durationMs = 120_000L,
                        bitRateKbps = 900,
                        samplingRateHz = 44_100,
                        mimeType = file.mimeType,
                        hasEmbeddedArtwork = false,
                        relativeDir = file.relativeDir,
                        sourceFolderUri = file.sourceFolderUri,
                    ),
                    extra = extra,
                )
            },
            readSidecar = { _, _ ->
                ParsedLibrarySidecar.Cue(
                    LocalCueParser.parse(
                        """
                        TITLE "External Override"
                        FILE "AlbumImage.flac" WAVE
                          TRACK 01 AUDIO
                            TITLE "External Track 1"
                            INDEX 01 00:00:00
                          TRACK 02 AUDIO
                            TITLE "External Track 2"
                            INDEX 01 00:45:00
                        """.trimIndent(),
                    ),
                )
            },
        ) { built, _ ->
            builtFromExternal = built
        }
        assertEquals("External Override", builtFromExternal!!.albums.single().title)
        assertEquals(listOf("External Track 1", "External Track 2"), builtFromExternal!!.songs.sortedBy { it.trackNumber }.map { it.title })
    }

    @Test
    fun `extracts ReplayGain and Hi-Fi tags from MP4, ID3v2, APEv2, and DSD files`() {
        // 1. MP4 freeform atoms
        val mp4 = buildMp4WithFreeformTags(
            "REPLAYGAIN_TRACK_GAIN" to "-4.10 dB",
            "REPLAYGAIN_TRACK_PEAK" to "0.91",
            "LABEL" to "ECM Records",
            "CATALOGNUMBER" to "ECM 1064",
            "DR" to "DR14",
        )
        val mp4Extra = LocalHiFiTagReader.read(mp4, displayName = "01.m4a")
        assertNotNull(mp4Extra)
        assertEquals(-4.10, mp4Extra!!.replayGainTrackGainDb!!, 1e-6)
        assertEquals(0.91, mp4Extra.replayGainTrackPeak!!, 1e-6)
        assertEquals("ECM Records", mp4Extra.recordLabel)
        assertEquals("ECM 1064", mp4Extra.catalogNumber)
        assertEquals(14, mp4Extra.dynamicRangeDr)

        // 2. APEv2 trailing tag on WavPack (.wv)
        val wvBytes = buildWavPackWithApeV2(
            "Title" to "Aja",
            "Artist" to "Steely Dan",
            "Album" to "Aja",
            "REPLAYGAIN_ALBUM_GAIN" to "-7.80 dB",
            "REPLAYGAIN_ALBUM_PEAK" to "0.99",
            "Label" to "ABC Records",
            "CatalogNumber" to "AB-1006",
            "DR" to "13",
        )
        val wvExtra = LocalHiFiTagReader.read(wvBytes, displayName = "01 Aja.wv")
        assertNotNull(wvExtra)
        assertEquals("Aja", wvExtra!!.title)
        assertEquals("ABC Records", wvExtra.recordLabel)
        assertEquals("AB-1006", wvExtra.catalogNumber)
        assertEquals(-7.80, wvExtra.replayGainAlbumGainDb!!, 1e-6)
        assertEquals(13, wvExtra.dynamicRangeDr)

        // 3. DSD (.dsf / .dff) discovery + header + ID3v2 tags
        assertTrue(LocalAudioTagParser.isSupportedAudioFile("01 Track.dsf"))
        assertTrue(LocalAudioTagParser.isSupportedAudioFile("02 Track.dff"))

        val id3 = buildId3v23(
            "TIT2" to "Waltz for Debby",
            "TPE1" to "Bill Evans Trio",
            "TALB" to "Waltz for Debby",
            "TPUB" to "Riverside Records",
            "TDOR" to "1962",
            "TXXX" to "REPLAYGAIN_TRACK_GAIN\u0000-3.20 dB",
            "TXXX" to "DR\u000014",
        )
        val dsfBytes = buildDsfWithId3(2_822_400, 2, 2_822_400L * 60L, id3)
        val dsfExtra = LocalHiFiTagReader.read(dsfBytes, displayName = "01.dsf")
        assertNotNull(dsfExtra)
        assertEquals(2_822_400, dsfExtra!!.samplingRateHz)
        assertEquals(1, dsfExtra.bitDepth)
        assertEquals(2, dsfExtra.channelCount)
        assertEquals(60_000L, dsfExtra.durationMs)
        assertEquals("Waltz for Debby", dsfExtra.title)
        assertEquals("Riverside Records", dsfExtra.recordLabel)
        assertEquals("1962", dsfExtra.originalReleaseDate)
        assertEquals(-3.20, dsfExtra.replayGainTrackGainDb!!, 1e-6)
        assertEquals(14, dsfExtra.dynamicRangeDr)

        val dsfMeta = LocalHiFiTagReader.applyTo(
            base = LocalAudioFileMetadata(
                uriString = "file:///music/DSD/01.dsf",
                relativeKey = "dir-1/DSD/01.dsf",
                displayName = "01.dsf",
                parentFolderName = "DSD",
                sizeBytes = dsfBytes.size.toLong(),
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
                mimeType = "audio/dsf",
                hasEmbeddedArtwork = false,
                relativeDir = "DSD",
                sourceFolderUri = "file:///music",
            ),
            extra = dsfExtra,
            preferStreamSpecs = true,
        )
        val builtDsd = LocalAudioTagParser.buildLibrary(serverId, listOf(dsfMeta))
        val dsdSong = builtDsd.songs.single()
        assertTrue(dsdSong.isHiRes)
        assertTrue(dsdSong.isDsdAudio)
        assertEquals("DSD", dsdSong.relativeDirectoryPath)
        assertEquals("01.dsf", dsdSong.fileName)
        assertEquals(1, dsdSong.bitDepth)
        assertEquals(2_822_400, dsdSong.samplingRateHz)
        assertEquals(-3.20, dsdSong.replayGain?.trackGainDb!!, 1e-6)
        assertEquals("Riverside Records", builtDsd.albums.single().recordLabel)
        assertNull(dsdSong.cueFrameRate75Start)
    }

    @Test
    fun `extracts and bounds BPM from FLAC Vorbis, MP4 tmpo, APEv2, and ID3v2 TBPM into Song`() {
        // 1. FLAC Vorbis BPM
        val flac = buildFlacWithEmbeddedCuesheetAndTags(extraComments = listOf("BPM=124.6"))
        val flacExtra = LocalHiFiTagReader.read(flac, displayName = "tempo.flac")
        assertEquals(125, flacExtra?.bpm)

        // 2. MP4 binary tmpo atom (16-bit big-endian integer)
        val mp4Tmpo = buildMp4WithTmpo(118)
        assertEquals(118, LocalHiFiTagReader.read(mp4Tmpo, displayName = "tempo.m4a")?.bpm)
        val mp4OutOfRange = buildMp4WithTmpo(999)
        assertNull(LocalHiFiTagReader.read(mp4OutOfRange, displayName = "bad.m4a")?.bpm)

        // 3. APEv2 BPM
        val ape = buildWavPackWithApeV2("Title" to "Groove", "BPM" to "96 BPM")
        assertEquals(96, LocalHiFiTagReader.read(ape, displayName = "groove.wv")?.bpm)

        // 4. ID3v2 TBPM (MP3 / DSF)
        val id3 = buildId3v23("TIT2" to "Pulse", "TBPM" to "132")
        val dsf = buildDsfWithId3(2_822_400, 2, 2_822_400L * 60L, id3)
        val dsfExtra = LocalHiFiTagReader.read(dsf, displayName = "pulse.dsf")
        assertEquals(132, dsfExtra?.bpm)
        val legacy = LocalLegacyTagReader.read(id3.inputStream())
        assertEquals(132, legacy?.bpm)

        val meta = LocalHiFiTagReader.applyTo(
            base = LocalAudioFileMetadata(
                uriString = "file:///music/pulse.dsf",
                relativeKey = "dir-1/pulse.dsf",
                displayName = "pulse.dsf",
                parentFolderName = "music",
                sizeBytes = dsf.size.toLong(),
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
                mimeType = "audio/dsf",
                hasEmbeddedArtwork = false,
                relativeDir = "",
                sourceFolderUri = "file:///music",
            ),
            extra = dsfExtra,
            preferStreamSpecs = true,
        )
        assertEquals(132, LocalAudioTagParser.buildLibrary(serverId, listOf(meta)).songs.single().bpm)
        assertNull(LocalAudioTagParser.parseBpm("15"))
        assertNull(LocalAudioTagParser.parseBpm("350"))
    }

    private fun buildFlacWithEmbeddedCuesheetAndTags(extraComments: List<String> = emptyList()): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.ISO_8859_1))

        fun writeBlock(type: Int, isLast: Boolean, payload: ByteArray) {
            out.write((if (isLast) 0x80 else 0) or type)
            out.write((payload.size ushr 16) and 0xFF)
            out.write((payload.size ushr 8) and 0xFF)
            out.write(payload.size and 0xFF)
            out.write(payload)
        }

        // STREAMINFO: 44100 Hz, 2 ch, 16-bit, 120s
        val streamInfo = ByteArray(34)
        val totalSamples = 44_100L * 120L
        val packed = (44_100 shl 12) or (1 shl 9) or (15 shl 4) or ((totalSamples ushr 32).toInt() and 0x0F)
        streamInfo[10] = ((packed ushr 24) and 0xFF).toByte()
        streamInfo[11] = ((packed ushr 16) and 0xFF).toByte()
        streamInfo[12] = ((packed ushr 8) and 0xFF).toByte()
        streamInfo[13] = (packed and 0xFF).toByte()
        streamInfo[14] = ((totalSamples ushr 24) and 0xFF).toByte()
        streamInfo[15] = ((totalSamples ushr 16) and 0xFF).toByte()
        streamInfo[16] = ((totalSamples ushr 8) and 0xFF).toByte()
        streamInfo[17] = (totalSamples and 0xFF).toByte()
        writeBlock(0, false, streamInfo)

        // VORBIS_COMMENT
        val vc = ByteArrayOutputStream()
        fun le32(v: Int) = vc.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        val comments = listOf(
            "ALBUM=Moanin'",
            "ALBUMARTIST=Art Blakey",
            "LABEL=Blue Note",
            "CATALOGNUMBER=BLP 4003",
            "EDITION=Japanese XRCD",
            "ORIGINALDATE=1958-10-30",
            "MUSICBRAINZ_ALBUMID=mb-alb-4003",
            "REPLAYGAIN_TRACK_GAIN=-6.25 dB",
            "REPLAYGAIN_TRACK_PEAK=0.95",
            "REPLAYGAIN_ALBUM_GAIN=-5.90 dB",
            "REPLAYGAIN_ALBUM_PEAK=0.98",
            "DR=12",
        ) + extraComments
        le32(0)
        le32(comments.size)
        for (c in comments) {
            val b = c.toByteArray(Charsets.UTF_8)
            le32(b.size)
            vc.write(b)
        }
        writeBlock(4, false, vc.toByteArray())

        // CUESHEET (type 5)
        val cs = ByteArrayOutputStream()
        cs.write(ByteArray(128))
        cs.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(88_200L).array())
        cs.write(0x80)
        cs.write(ByteArray(258))
        cs.write(3) // 2 audio + 1 lead-out
        fun writeTrack(num: Int, offset: Long, isAudio: Boolean, idx1Offset: Long?) {
            cs.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(offset).array())
            cs.write(num)
            cs.write(ByteArray(12))
            cs.write(if (isAudio) 0x00 else 0x80)
            cs.write(ByteArray(13))
            if (idx1Offset != null) {
                cs.write(1)
                cs.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(idx1Offset).array())
                cs.write(1)
                cs.write(ByteArray(3))
            } else {
                cs.write(0)
            }
        }
        writeTrack(1, 0L, true, 0L)
        writeTrack(2, 44_100L * 60L, true, 0L)
        writeTrack(170, 44_100L * 120L, false, null)
        writeBlock(5, true, cs.toByteArray())
        return out.toByteArray()
    }

    private fun buildMp4WithFreeformTags(vararg entries: Pair<String, String>): ByteArray {
        fun atom(type: String, payload: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(8 + payload.size).array())
            out.write(type.toByteArray(Charsets.ISO_8859_1))
            out.write(payload)
            return out.toByteArray()
        }
        val ilstBody = ByteArrayOutputStream()
        for ((key, value) in entries) {
            val mean = atom("mean", ByteArray(4) + "com.apple.iTunes".toByteArray(Charsets.UTF_8))
            val name = atom("name", ByteArray(4) + key.toByteArray(Charsets.UTF_8))
            val data = atom("data", byteArrayOf(0, 0, 0, 1, 0, 0, 0, 0) + value.toByteArray(Charsets.UTF_8))
            ilstBody.write(atom("----", mean + name + data))
        }
        val ilst = atom("ilst", ilstBody.toByteArray())
        val meta = atom("meta", ByteArray(4) + ilst)
        val udta = atom("udta", meta)
        val moov = atom("moov", udta)
        val ftyp = atom("ftyp", "M4A ".toByteArray(Charsets.ISO_8859_1) + ByteArray(4))
        return ftyp + moov
    }

    private fun buildMp4WithTmpo(bpm: Int): ByteArray {
        fun atom(type: String, payload: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(8 + payload.size).array())
            out.write(type.toByteArray(Charsets.ISO_8859_1))
            out.write(payload)
            return out.toByteArray()
        }
        val bpmBytes = byteArrayOf(((bpm ushr 8) and 0xFF).toByte(), (bpm and 0xFF).toByte())
        val data = atom("data", byteArrayOf(0, 0, 0, 21, 0, 0, 0, 0) + bpmBytes)
        val tmpo = atom("tmpo", data)
        val ilst = atom("ilst", tmpo)
        val meta = atom("meta", ByteArray(4) + ilst)
        val udta = atom("udta", meta)
        val moov = atom("moov", udta)
        val ftyp = atom("ftyp", "M4A ".toByteArray(Charsets.ISO_8859_1) + ByteArray(4))
        return ftyp + moov
    }

    private fun buildWavPackWithApeV2(vararg entries: Pair<String, String>): ByteArray {
        val items = ByteArrayOutputStream()
        fun le32(out: ByteArrayOutputStream, v: Int) =
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        for ((k, v) in entries) {
            val vb = v.toByteArray(Charsets.UTF_8)
            le32(items, vb.size)
            le32(items, 0) // UTF-8 text item
            items.write(k.toByteArray(Charsets.ISO_8859_1))
            items.write(0)
            items.write(vb)
        }
        val itemBytes = items.toByteArray()
        val footer = ByteArrayOutputStream()
        footer.write("APETAGEX".toByteArray(Charsets.ISO_8859_1))
        le32(footer, 2000)
        le32(footer, 32 + itemBytes.size)
        le32(footer, entries.size)
        le32(footer, 0)
        footer.write(ByteArray(8))
        return "wvpk".toByteArray(Charsets.ISO_8859_1) + ByteArray(28) + itemBytes + footer.toByteArray()
    }

    private fun buildId3v23(vararg frames: Pair<String, String>): ByteArray {
        val body = ByteArrayOutputStream()
        for ((id, text) in frames) {
            val payload = if (id == "TXXX") {
                byteArrayOf(3) + text.toByteArray(Charsets.UTF_8)
            } else {
                byteArrayOf(3) + text.toByteArray(Charsets.UTF_8)
            }
            body.write(id.toByteArray(Charsets.ISO_8859_1))
            body.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(payload.size).array())
            body.write(byteArrayOf(0, 0))
            body.write(payload)
        }
        val bodyBytes = body.toByteArray()
        val size = bodyBytes.size
        val header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0,
            ((size ushr 21) and 0x7F).toByte(),
            ((size ushr 14) and 0x7F).toByte(),
            ((size ushr 7) and 0x7F).toByte(),
            (size and 0x7F).toByte(),
        )
        return header + bodyBytes
    }

    private fun buildDsfWithId3(
        sampleRateHz: Int,
        channels: Int,
        sampleCount: Long,
        id3: ByteArray,
    ): ByteArray {
        val dataSize = 64
        val id3Offset = 28L + 52L + 12L + dataSize
        val totalSize = id3Offset + id3.size.toLong()
        val out = ByteArrayOutputStream()
        fun le32(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun le64(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        out.write("DSD ".toByteArray(Charsets.ISO_8859_1))
        le64(28L)
        le64(totalSize)
        le64(id3Offset)
        out.write("fmt ".toByteArray(Charsets.ISO_8859_1))
        le64(52L)
        le32(1)
        le32(0)
        le32(channels)
        le32(channels)
        le32(sampleRateHz)
        le32(1)
        le64(sampleCount)
        le32(4096)
        le32(0)
        out.write("data".toByteArray(Charsets.ISO_8859_1))
        le64(12L + dataSize)
        out.write(ByteArray(dataSize))
        out.write(id3)
        return out.toByteArray()
    }
}
