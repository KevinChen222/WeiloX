package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.mediacontainer.DstFrameDecoder
import com.amplayer.navidrome.core.mediacontainer.SacdAreaType
import com.amplayer.navidrome.core.mediacontainer.SacdFrameFormat
import com.amplayer.navidrome.core.mediacontainer.SacdIsoParser
import com.amplayer.navidrome.core.mediacontainer.SacdIsoPlaybackPath
import com.amplayer.navidrome.core.model.ServerId
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SacdIsoParserAndExpanderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun expandsDualAreaSacdIsoSkipsNonSacdIsoAndRefusesEncryptedIso() = runBlocking {
        val albumDir = tempFolder.newFolder("MilesDavis_KindOfBlue")
        File(albumDir, "cover.jpg").writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()))

        val validIso = File(albumDir, "kind_of_blue.iso")
        writeSyntheticDualAreaSacdIso(validIso, encrypted = false)

        val encryptedIso = File(albumDir, "encrypted_copy.iso")
        writeSyntheticDualAreaSacdIso(encryptedIso, encrypted = true)

        val dataIso = File(albumDir, "linux_live.iso")
        RandomAccessFile(dataIso, "rw").use { raf ->
            raf.setLength(4L * 1024L * 1024L)
            raf.seek(16L * 2048L + 1L)
            raf.write("CD001".toByteArray(Charsets.ISO_8859_1))
        }

        // Verify sidecar reader classifies all three `.iso` files deterministically
        val sidecarReader = LocalSidecarReader(openContentStream = { null })
        val config = LocalScannerConfig()
        val folderUri = tempFolder.root.toURI().toString()
        val coverUri = File(albumDir, "cover.jpg").toURI().toString()

        fun makeSidecar(file: File) = LocalLibrarySidecar(
            uri = file.toURI().toString(),
            displayName = file.name,
            relativeDir = albumDir.name,
            sourceFolderUri = folderUri,
            kind = LocalLibrarySidecarKind.SACD_ISO,
            fileStamp = LocalFileStamp(file.length(), file.lastModified()),
            folderCoverUri = coverUri,
            parentFolderName = albumDir.name,
        )

        val validSidecar = makeSidecar(validIso)
        val encryptedSidecar = makeSidecar(encryptedIso)
        val nonSacdSidecar = makeSidecar(dataIso)

        val parsedValid = sidecarReader.readLibrarySidecar(validSidecar, config)
        assertTrue("Valid SACD ISO must parse as SacdIso", parsedValid is ParsedLibrarySidecar.SacdIso)
        val parsedEncrypted = sidecarReader.readLibrarySidecar(encryptedSidecar, config)
        assertTrue("Encrypted SACD ISO must be refused", parsedEncrypted is ParsedLibrarySidecar.EncryptedSacdIso)
        val parsedData = sidecarReader.readLibrarySidecar(nonSacdSidecar, config)
        assertTrue("Non-SACD .iso must be fast-skipped", parsedData is ParsedLibrarySidecar.NonSacdIso)

        // Run full scan pipeline (combining all three .iso sidecars)
        val pipeline = LocalFolderScanPipeline(LocalScanWorkers())
        val revision = LocalScanRevision(
            config = config,
            folders = listOf(LocalFolderEntry(uri = folderUri, displayName = "Root")),
            audioFiles = emptyList(),
            lyrics = emptyMap(),
            sidecarFiles = listOf(validSidecar, encryptedSidecar, nonSacdSidecar),
        )

        var publishedResult: LocalLibraryBuildResult? = null
        val summary = pipeline.scan(
            serverId = ServerId("local:music"),
            revision = revision,
            force = true,
            readAudio = { _, _ -> error("No non-ISO audio expected") },
            readSidecar = { sidecar, cfg -> sidecarReader.readLibrarySidecar(sidecar, cfg) },
        ) { built, _ ->
            publishedResult = built
        }

        // Only the 4 virtual tracks from the unencrypted dual-area SACD ISO are emitted (2 Stereo + 2 Multi-Ch)
        assertEquals(4, summary.songCount)
        assertEquals(2, summary.albumCount)
        val built = checkNotNull(publishedResult)
        assertEquals(4, built.songs.size)

        val stereoSongs = built.songs.filter { it.releaseVersion == LocalSacdIsoExpander.BADGE_STEREO }
        val mchSongs = built.songs.filter { it.releaseVersion == LocalSacdIsoExpander.BADGE_MULTICHANNEL }
        assertEquals(2, stereoSongs.size)
        assertEquals(2, mchSongs.size)

        // Stereo track metadata, DSD64 specs, cover art inheritance, and virtual URI encoding
        val stereo1 = stereoSongs.first { it.trackNumber == 1 }
        assertEquals("So What", stereo1.title)
        assertEquals("Kind of Blue (SACD)", stereo1.albumTitle)
        assertEquals("Miles Davis Quintet", stereo1.displayArtist)
        assertEquals("Miles Davis", stereo1.displayAlbumArtist)
        assertEquals(listOf("Miles Davis"), stereo1.composers)
        assertEquals(1959, stereo1.year)
        assertEquals(2_822_400, stereo1.samplingRateHz)
        assertEquals(1, stereo1.bitDepth)
        assertEquals(2, stereo1.channelCount)
        assertEquals(10_000L, stereo1.durationMs)
        assertEquals(LocalSacdIsoExpander.MIME_SACD_DSD, stereo1.contentType)
        assertTrue(stereo1.isHiRes)
        assertNotNull(stereo1.coverArtId)

        val stereo1Path = checkNotNull(SacdIsoPlaybackPath.decode(stereo1.path))
        val stereo2Path = checkNotNull(SacdIsoPlaybackPath.decode(stereoSongs.first { it.trackNumber == 2 }.path))
        assertEquals(SacdAreaType.STEREO, stereo1Path.areaType)
        assertEquals(SacdFrameFormat.DSD_3_IN_16, stereo1Path.frameFormat)
        assertFalse(stereo1Path.encrypted)
        assertEquals(stereo1Path.startLsn + stereo1Path.lengthLsn, stereo2Path.startLsn)

        // Multi-Channel 5.1 DST virtual tracks with distinct album badge and Shift-JIS titles
        val mch1 = mchSongs.first { it.trackNumber == 1 }
        assertEquals("第一楽章", mch1.title)
        assertEquals("Kind of Blue (SACD) (Multi-Ch)", mch1.albumTitle)
        assertEquals(6, mch1.channelCount)
        assertEquals(2_822_400, mch1.samplingRateHz)
        assertEquals(1, mch1.bitDepth)
        assertEquals(LocalSacdIsoExpander.MIME_SACD_DST, mch1.contentType)
        assertTrue(mch1.isHiRes)

        val mch1Path = checkNotNull(SacdIsoPlaybackPath.decode(mch1.path))
        assertEquals(SacdAreaType.MULTICHANNEL, mch1Path.areaType)
        assertEquals(SacdFrameFormat.DST, mch1Path.frameFormat)
        assertEquals(6, mch1Path.channelCount)
    }

    private fun writeSyntheticDualAreaSacdIso(file: File, encrypted: Boolean) {
        val sectorSize = SacdIsoParser.SECTOR_SIZE_2048
        val stereoT1Sectors = buildPlainDsdSectors(ByteArray(4064) { 0xFF.toByte() })
        val stereoT2Sectors = buildPlainDsdSectors(ByteArray(4064) { 0x00.toByte() })
        val dstFrame = ByteArray(1 + DstFrameDecoder.DSD64_BYTES_PER_CHANNEL * 6).apply {
            this[0] = 0x00
            for (i in 1 until size) this[i] = 0x69.toByte()
        }
        val mchT1Sectors = buildDstSectors(listOf(dstFrame))
        val mchT2Sectors = buildDstSectors(listOf(dstFrame))

        val s1 = 600L
        val s2 = s1 + stereoT1Sectors.size
        val m1 = 640L
        val m2 = m1 + mchT1Sectors.size

        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength((m2 + mchT2Sectors.size + 4L) * sectorSize)
            fun writeSec(lsn: Long, data: ByteArray) {
                raf.seek(lsn * sectorSize)
                raf.write(data, 0, sectorSize)
            }

            // Master TOC @ 510
            val mtoc = ByteArray(2048)
            putAscii(mtoc, 0x00, "SACDMTOC")
            putU16BE(mtoc, 0x10, 1)
            putU16BE(mtoc, 0x12, 1)
            putU32BE(mtoc, 0x40, 530L)
            putU32BE(mtoc, 0x48, 550L)
            mtoc[0x50] = 0x80.toByte()
            putU16BE(mtoc, 0x54, 5)
            putU16BE(mtoc, 0x56, 5)
            putAscii(mtoc, 0x58, "CS 64935")
            mtoc[0x68] = 1
            putU16BE(mtoc, 0x6A, 14) // Jazz
            putU16BE(mtoc, 0x78, 1959)
            mtoc[0x80] = 1
            putAscii(mtoc, 0x88, "en")
            mtoc[0x8A] = 8 // UTF-8
            writeSec(510L, mtoc)

            // Master Text @ 511
            val mtxt = ByteArray(2048)
            putAscii(mtxt, 0x00, "SACDText")
            var cursor = 0x40
            fun putStr(ptr: Int, s: String) {
                putU16BE(mtxt, ptr, cursor)
                val b = s.toByteArray(Charsets.UTF_8)
                b.copyInto(mtxt, cursor)
                cursor += b.size + 1
            }
            putStr(0x10, "Kind of Blue (SACD)")
            putStr(0x12, "Miles Davis")
            putStr(0x14, "Columbia Legacy")
            putStr(0x16, "(P) 1959 Sony Music")
            writeSec(511L, mtxt)

            writeArea(
                writeSec = ::writeSec,
                baseLsn = 530L,
                magic = "TWOCHTOC",
                channels = 2,
                formatCode = SacdFrameFormat.DSD_3_IN_16.code,
                charsetCode = 8,
                starts = longArrayOf(s1, s2),
                lengths = longArrayOf(stereoT1Sectors.size.toLong(), stereoT2Sectors.size.toLong()),
                titles = listOf("So What", "Freddie Freeloader"),
                performer = "Miles Davis Quintet",
                composer = "Miles Davis",
            )
            writeArea(
                writeSec = ::writeSec,
                baseLsn = 550L,
                magic = "MULCHTOC",
                channels = 6,
                formatCode = SacdFrameFormat.DST.code,
                charsetCode = 3, // Shift-JIS
                starts = longArrayOf(m1, m2),
                lengths = longArrayOf(mchT1Sectors.size.toLong(), mchT2Sectors.size.toLong()),
                titles = listOf("第一楽章", "第二楽章"),
                performer = "Miles Davis",
                composer = "Miles Davis",
            )

            fun writeAudio(startLsn: Long, sectors: List<ByteArray>) {
                sectors.forEachIndexed { idx, data ->
                    val actual = if (encrypted) ByteArray(2048) { ((it * 97 + 13) and 0xFF).toByte() } else data
                    writeSec(startLsn + idx, actual)
                }
            }
            writeAudio(s1, stereoT1Sectors)
            writeAudio(s2, stereoT2Sectors)
            writeAudio(m1, mchT1Sectors)
            writeAudio(m2, mchT2Sectors)
        }
    }

    private fun writeArea(
        writeSec: (Long, ByteArray) -> Unit,
        baseLsn: Long,
        magic: String,
        channels: Int,
        formatCode: Int,
        charsetCode: Int,
        starts: LongArray,
        lengths: LongArray,
        titles: List<String>,
        performer: String,
        composer: String,
    ) {
        val hdr = ByteArray(2048)
        putAscii(hdr, 0x00, magic)
        putU16BE(hdr, 0x0A, 4)
        hdr[0x10] = 0x04
        hdr[0x14] = formatCode.toByte()
        hdr[0x20] = channels.toByte()
        hdr[0x3B] = starts.size.toByte()
        putU32BE(hdr, 0x3C, starts.first())
        putU32BE(hdr, 0x40, starts.last() + lengths.last() - 1L)
        hdr[0x44] = 1
        hdr[0x4E] = charsetCode.toByte()
        writeSec(baseLsn, hdr)

        val trl1 = ByteArray(2048)
        putAscii(trl1, 0x00, "SACDTRL1")
        for (i in starts.indices) {
            putU32BE(trl1, 0x08 + i * 4, starts[i])
            putU32BE(trl1, 0x404 + i * 4, lengths[i])
        }
        writeSec(baseLsn + 1L, trl1)

        val trl2 = ByteArray(2048)
        putAscii(trl2, 0x00, "SACDTRL2")
        for (i in starts.indices) {
            trl2[0x09 + i * 4] = (i * 10).toByte()
            trl2[0x405 + i * 4] = 10 // 10s duration
        }
        writeSec(baseLsn + 2L, trl2)

        val ttxt = ByteArray(2048)
        putAscii(ttxt, 0x00, "SACDTTxt")
        val charset = if (charsetCode == 3) Charset.forName("Shift_JIS") else Charsets.UTF_8
        var cursor = 0x200
        for (i in titles.indices) {
            putU16BE(ttxt, 0x08 + i * 2, cursor)
            ttxt[cursor++] = 3
            for ((type, text) in listOf(1 to titles[i], 2 to performer, 4 to composer)) {
                ttxt[cursor++] = type.toByte()
                ttxt[cursor++] = 0
                val b = text.toByteArray(charset)
                b.copyInto(ttxt, cursor)
                cursor += b.size + 1
            }
        }
        writeSec(baseLsn + 3L, ttxt)
    }

    private fun buildPlainDsdSectors(raw: ByteArray): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        var off = 0
        while (off < raw.size) {
            val len = minOf(2032, raw.size - off)
            val sec = ByteArray(2048)
            sec[0] = ((1 shl 5) or (1 shl 2)).toByte()
            putU16BE(sec, 1, (1 shl 15) or (2 shl 11) or len)
            raw.copyInto(sec, 6, off, off + len)
            out += sec
            off += len
        }
        return out
    }

    private fun buildDstSectors(frames: List<ByteArray>): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        for (frame in frames) {
            var off = 0
            var first = true
            while (off < frame.size) {
                val len = minOf(2000, frame.size - off)
                val sec = ByteArray(2048)
                val fi = if (first) 1 else 0
                sec[0] = ((1 shl 5) or (fi shl 2) or 1).toByte()
                putU16BE(sec, 1, ((if (first) 1 else 0) shl 15) or (2 shl 11) or len)
                frame.copyInto(sec, 1 + 2 + fi * 4, off, off + len)
                out += sec
                off += len
                first = false
            }
        }
        return out
    }

    private fun putAscii(dst: ByteArray, offset: Int, text: String) =
        text.toByteArray(Charsets.ISO_8859_1).copyInto(dst, offset)

    private fun putU16BE(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 1] = (value and 0xFF).toByte()
    }

    private fun putU32BE(dst: ByteArray, offset: Int, value: Long) {
        ByteBuffer.wrap(dst, offset, 4).order(ByteOrder.BIG_ENDIAN).putInt(value.toInt())
    }
}
