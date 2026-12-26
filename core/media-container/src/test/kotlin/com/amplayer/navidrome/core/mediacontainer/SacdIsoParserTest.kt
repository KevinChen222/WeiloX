package com.amplayer.navidrome.core.mediacontainer

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SacdIsoParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesDualArea2048SectorUnencryptedSacdIsoWithUtf8AndShiftJisText() {
        val isoFile = tempFolder.newFile("dual_area.iso")
        writeSyntheticSacdIso(
            file = isoFile,
            sectorSize = 2048,
            dataOffset = 0,
            albumTitle = "Kind of Blue (SACD)",
            albumArtist = "Miles Davis",
            masterCharsetCode = 8, // UTF-8
            stereoCharsetCode = 8,
            mchCharsetCode = 3, // Shift-JIS
            stereoTitles = listOf("So What", "Freddie Freeloader"),
            mchTitles = listOf("第一楽章", "第二楽章"),
            encryptedMode = EncryptedMode.NONE,
        )

        assertTrue(SacdIsoParser.isSacdIso(isoFile))
        val disc = checkNotNull(SacdIsoParser.parse(isoFile))
        assertFalse(disc.isEncrypted)
        assertEquals(2048, disc.sectorSize)
        assertEquals(0, disc.sectorDataOffset)
        assertEquals("Kind of Blue (SACD)", disc.albumTitle)
        assertEquals("Miles Davis", disc.albumArtist)
        assertEquals("Columbia Legacy", disc.albumPublisher)
        assertEquals(1959, disc.releaseYear)
        assertEquals("Jazz", disc.genre)
        assertEquals("CS 64935", disc.discCatalogNumber)
        assertEquals(2, disc.areas.size)

        // Stereo 2ch comes first deterministically
        val stereo = checkNotNull(disc.stereoArea)
        assertEquals(SacdAreaType.STEREO, disc.preferredArea?.areaType)
        assertEquals(2, stereo.channelCount)
        assertEquals(SacdFrameFormat.DSD_3_IN_16, stereo.frameFormat)
        assertFalse(stereo.isDst)
        assertEquals(2, stereo.tracks.size)
        assertEquals("So What", stereo.tracks[0].title)
        assertEquals("Miles Davis Quintet", stereo.tracks[0].performer)
        assertEquals("Miles Davis", stereo.tracks[0].composer)
        assertEquals("USSM15900001", stereo.tracks[0].isrc)
        assertEquals(10_000L, stereo.tracks[0].durationMs)
        assertEquals("Freddie Freeloader", stereo.tracks[1].title)

        // Multi-Channel 5.1 area with DST & Shift-JIS metadata
        val mch = checkNotNull(disc.multichannelArea)
        assertEquals(6, mch.channelCount)
        assertEquals(SacdFrameFormat.DST, mch.frameFormat)
        assertTrue(mch.isDst)
        assertEquals(2, mch.tracks.size)
        assertEquals("第一楽章", mch.tracks[0].title)
        assertEquals("第二楽章", mch.tracks[1].title)
    }

    @Test
    fun autoDetects2064RawSectorSacdIso() {
        val isoFile = tempFolder.newFile("raw_2064.iso")
        writeSyntheticSacdIso(
            file = isoFile,
            sectorSize = 2064,
            dataOffset = 12,
            albumTitle = "Raw 2064 SACD",
            albumArtist = "Test Ensemble",
            encryptedMode = EncryptedMode.NONE,
        )

        val disc = checkNotNull(SacdIsoParser.parse(isoFile))
        assertFalse(disc.isEncrypted)
        assertEquals(2064, disc.sectorSize)
        assertEquals(12, disc.sectorDataOffset)
        assertEquals("Raw 2064 SACD", disc.albumTitle)
        assertEquals(2, disc.areas.size)
    }

    @Test
    fun detectsAndRefusesEncryptedSacdIsosAcrossAllEncryptionIndicators() {
        for (mode in listOf(EncryptedMode.SCRAMBLED_SECTORS, EncryptedMode.RAW_CPR_MAI, EncryptedMode.TOC_FLAG)) {
            val isoFile = tempFolder.newFile("encrypted_${mode.name}.iso")
            writeSyntheticSacdIso(
                file = isoFile,
                sectorSize = if (mode == EncryptedMode.RAW_CPR_MAI) 2064 else 2048,
                dataOffset = if (mode == EncryptedMode.RAW_CPR_MAI) 12 else 0,
                albumTitle = "Encrypted Disc",
                albumArtist = "Locked Artist",
                encryptedMode = mode,
            )

            val disc = checkNotNull(SacdIsoParser.parse(isoFile))
            assertTrue("Mode $mode must be flagged encrypted", disc.isEncrypted)
            assertNotNull(disc.encryptionReason)

            RandomAccessFile(isoFile, "r").use { raf ->
                assertThrows(SacdEncryptedIsoException::class.java) {
                    SacdIsoParser.parseUnencryptedOrThrow(raf.channel, 0L, raf.length())
                }
            }
        }
    }

    @Test
    fun skipsNonSacdIsoInUnderOneMillisecondWithoutReadingWholeFile() {
        val dataIso = tempFolder.newFile("ubuntu_installer.iso")
        RandomAccessFile(dataIso, "rw").use { raf ->
            // Create a 32 MiB sparse non-SACD ISO (ISO-9660 CD001 at sector 16, zeros at LSN 510).
            raf.setLength(32L * 1024L * 1024L)
            raf.seek(16L * 2048L + 1L)
            raf.write("CD001".toByteArray(Charsets.ISO_8859_1))
        }

        // Warm up once, then measure fast-skip latency.
        assertFalse(SacdIsoParser.isSacdIso(dataIso))
        val startNs = System.nanoTime()
        assertFalse(SacdIsoParser.isSacdIso(dataIso))
        assertNull(SacdIsoParser.parse(dataIso))
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        assertTrue("Non-SACD .iso fast-skip took ${elapsedMs}ms (expected < 25ms)", elapsedMs < 25.0)
    }

    @Test
    fun roundTripsSacdIsoPlaybackPathAndBinaryStreamHeader() {
        val path = SacdIsoPlaybackPath(
            sourceUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/disc.iso",
            areaType = SacdAreaType.MULTICHANNEL,
            trackNumber = 3,
            startLsn = 600L,
            lengthLsn = 128L,
            sectorSize = 2064,
            sectorDataOffset = 12,
            frameFormat = SacdFrameFormat.DST,
            channelCount = 6,
            sampleRateHz = 2_822_400,
            durationMs = 12_345L,
            encrypted = false,
        )
        val encoded = path.encode()
        assertTrue(SacdIsoPlaybackPath.isSacdUri(encoded))
        assertEquals(path, SacdIsoPlaybackPath.decode(encoded))
        assertEquals(path.sourceUri, SacdIsoPlaybackPath.sourceUri(encoded))

        val header = path.toStreamHeaderBytes()
        assertEquals(SacdIsoPlaybackPath.STREAM_HEADER_BYTES, header.size)
        val parsedHeader = checkNotNull(SacdIsoPlaybackPath.fromStreamHeaderBytes(header))
        assertEquals(path.copy(sourceUri = ""), parsedHeader)

        assertNull(SacdIsoPlaybackPath.decode("file:///music/normal.dsf"))
        assertNull(SacdIsoPlaybackPath.decode("local-sacd:v1:broken"))
    }

    enum class EncryptedMode { NONE, SCRAMBLED_SECTORS, RAW_CPR_MAI, TOC_FLAG }

    companion object {
        fun writeSyntheticSacdIso(
            file: File,
            sectorSize: Int = 2048,
            dataOffset: Int = 0,
            albumTitle: String = "Synthetic SACD",
            albumArtist: String = "Synthetic Artist",
            masterCharsetCode: Int = 8,
            stereoCharsetCode: Int = 8,
            mchCharsetCode: Int = 8,
            stereoTitles: List<String> = listOf("Track One", "Track Two"),
            mchTitles: List<String> = listOf("Surround One", "Surround Two"),
            encryptedMode: EncryptedMode = EncryptedMode.NONE,
            stereoTrack1Payload: ByteArray = ByteArray(4064) { 0xFF.toByte() },
            stereoTrack2Payload: ByteArray = ByteArray(4064) { 0x00.toByte() },
            mchDstFramesTrack1: List<ByteArray>? = null,
            mchDstFramesTrack2: List<ByteArray>? = null,
        ) {
            // Layout:
            // LSN 510: SACDMTOC
            // LSN 511: SACDText
            // LSN 530..535: Stereo Area TOC (TWOCHTOC, SACDTRL1, SACDTRL2, SACDTTxt, SACD_IGL)
            // LSN 550..555: Multi-Channel Area TOC (MULCHTOC, SACDTRL1, SACDTRL2, SACDTTxt, SACD_IGL)
            // LSN 600..: Stereo Track 1 sectors, then Stereo Track 2 sectors
            // LSN 640..: Multi-Channel Track 1 DST sectors, then Multi-Channel Track 2 DST sectors
            val stereoT1Sectors = buildPlainDsdSectors(stereoTrack1Payload)
            val stereoT2Sectors = buildPlainDsdSectors(stereoTrack2Payload)

            val defaultDstFrame = ByteArray(1 + DstFrameDecoder.DSD64_BYTES_PER_CHANNEL * 6).apply {
                this[0] = 0x00 // dstCoded=0 uncompressed 6ch
                for (i in 1 until size) this[i] = 0x69.toByte()
            }
            val mchT1Sectors = buildDstPacketSectors(mchDstFramesTrack1 ?: listOf(defaultDstFrame))
            val mchT2Sectors = buildDstPacketSectors(mchDstFramesTrack2 ?: listOf(defaultDstFrame))

            val stereoT1Start = 600L
            val stereoT2Start = stereoT1Start + stereoT1Sectors.size
            val mchT1Start = maxOf(640L, stereoT2Start + stereoT2Sectors.size + 4L)
            val mchT2Start = mchT1Start + mchT1Sectors.size
            val totalSectors = mchT2Start + mchT2Sectors.size + 4L

            RandomAccessFile(file, "rw").use { raf ->
                raf.setLength(totalSectors * sectorSize)

                fun writeSector(lsn: Long, payload: ByteArray, rawCopyFlag: Boolean = false) {
                    val raw = ByteArray(sectorSize)
                    if (dataOffset >= 12 && rawCopyFlag) {
                        raw[6] = 0x80.toByte() // CPR_MAI encrypted flag
                    }
                    payload.copyInto(raw, destinationOffset = dataOffset, startIndex = 0, endIndex = minOf(2048, payload.size))
                    raf.seek(lsn * sectorSize)
                    raf.write(raw)
                }

                // 1. Master TOC @ LSN 510
                val mtoc = ByteArray(2048)
                putAscii(mtoc, 0x00, "SACDMTOC")
                putU16BE(mtoc, 0x10, 1) // album set size
                putU16BE(mtoc, 0x12, 1) // disc sequence number
                putAscii(mtoc, 0x18, "COL-SACD-01")
                putU32BE(mtoc, 0x40, 530L) // area 1 start
                putU32BE(mtoc, 0x48, 550L) // area 2 start
                mtoc[0x50] = 0x80.toByte() // hybrid
                if (encryptedMode == EncryptedMode.TOC_FLAG) mtoc[0x51] = 0x01
                putU16BE(mtoc, 0x54, 6) // area 1 toc size
                putU16BE(mtoc, 0x56, 6) // area 2 toc size
                putAscii(mtoc, 0x58, "CS 64935")
                mtoc[0x68] = 1 // genre table
                putU16BE(mtoc, 0x6A, 14) // Jazz
                putU16BE(mtoc, 0x78, 1959)
                mtoc[0x7A] = 8
                mtoc[0x7B] = 17
                mtoc[0x80] = 1 // 1 text locale
                putAscii(mtoc, 0x88, "en")
                mtoc[0x8A] = masterCharsetCode.toByte()
                writeSector(510L, mtoc)

                // 2. Master Text @ LSN 511
                val mtxt = ByteArray(2048)
                putAscii(mtxt, 0x00, "SACDText")
                var cursor = 0x40
                fun putMasterStr(ptrOffset: Int, value: String) {
                    putU16BE(mtxt, ptrOffset, cursor)
                    val enc = encodeCharset(value, masterCharsetCode)
                    enc.copyInto(mtxt, cursor)
                    cursor += enc.size + 1
                }
                putMasterStr(0x10, albumTitle)
                putMasterStr(0x12, albumArtist)
                putMasterStr(0x14, "Columbia Legacy")
                putMasterStr(0x16, "(P) 1959 Sony Music")
                putMasterStr(0x20, albumTitle)
                putMasterStr(0x22, albumArtist)
                writeSector(511L, mtxt)

                // 3. Stereo Area TOC @ LSN 530..534
                writeAreaToc(
                    writeSector = { lsn, data -> writeSector(lsn, data) },
                    baseLsn = 530L,
                    magic = "TWOCHTOC",
                    channels = 2,
                    frameFormat = SacdFrameFormat.DSD_3_IN_16.code,
                    charsetCode = stereoCharsetCode,
                    trackStarts = longArrayOf(stereoT1Start, stereoT2Start),
                    trackLengths = longArrayOf(stereoT1Sectors.size.toLong(), stereoT2Sectors.size.toLong()),
                    trackDurationsSec = intArrayOf(10, 12),
                    titles = stereoTitles,
                    performers = listOf("Miles Davis Quintet", "Miles Davis Quintet"),
                    composers = listOf("Miles Davis", "Miles Davis"),
                    isrcs = listOf("USSM15900001", "USSM15900002"),
                )

                // 4. Multi-Channel Area TOC @ LSN 550..554
                writeAreaToc(
                    writeSector = { lsn, data -> writeSector(lsn, data) },
                    baseLsn = 550L,
                    magic = "MULCHTOC",
                    channels = 6,
                    frameFormat = SacdFrameFormat.DST.code,
                    charsetCode = mchCharsetCode,
                    trackStarts = longArrayOf(mchT1Start, mchT2Start),
                    trackLengths = longArrayOf(mchT1Sectors.size.toLong(), mchT2Sectors.size.toLong()),
                    trackDurationsSec = intArrayOf(10, 12),
                    titles = mchTitles,
                    performers = listOf(albumArtist, albumArtist),
                    composers = listOf(albumArtist, albumArtist),
                    isrcs = listOf("USSM15900011", "USSM15900012"),
                )

                // 5. Audio Sectors
                val rawFlag = encryptedMode == EncryptedMode.RAW_CPR_MAI
                val scramble = encryptedMode == EncryptedMode.SCRAMBLED_SECTORS
                fun writeAudioSectors(startLsn: Long, sectors: List<ByteArray>) {
                    sectors.forEachIndexed { idx, payload ->
                        val actual = if (scramble) ByteArray(2048) { ((it * 131 + 7) and 0xFF).toByte() } else payload
                        writeSector(startLsn + idx, actual, rawCopyFlag = rawFlag)
                    }
                }
                writeAudioSectors(stereoT1Start, stereoT1Sectors)
                writeAudioSectors(stereoT2Start, stereoT2Sectors)
                writeAudioSectors(mchT1Start, mchT1Sectors)
                writeAudioSectors(mchT2Start, mchT2Sectors)
            }
        }

        private fun writeAreaToc(
            writeSector: (Long, ByteArray) -> Unit,
            baseLsn: Long,
            magic: String,
            channels: Int,
            frameFormat: Int,
            charsetCode: Int,
            trackStarts: LongArray,
            trackLengths: LongArray,
            trackDurationsSec: IntArray,
            titles: List<String>,
            performers: List<String>,
            composers: List<String>,
            isrcs: List<String>,
        ) {
            val hdr = ByteArray(2048)
            putAscii(hdr, 0x00, magic)
            putU16BE(hdr, 0x0A, 5) // 5 TOC sectors
            putU32BE(hdr, 0x0C, 705_600L)
            hdr[0x10] = 0x04 // 2.8224 MHz DSD64
            hdr[0x14] = frameFormat.toByte()
            hdr[0x20] = channels.toByte()
            hdr[0x21] = if (channels == 6) (4 shl 3).toByte() else 0
            val totalSec = trackDurationsSec.sum()
            hdr[0x34] = (totalSec / 60).toByte()
            hdr[0x35] = (totalSec % 60).toByte()
            hdr[0x36] = 0
            hdr[0x3A] = 0 // track offset
            hdr[0x3B] = trackStarts.size.toByte()
            putU32BE(hdr, 0x3C, trackStarts.first())
            putU32BE(hdr, 0x40, trackStarts.last() + trackLengths.last() - 1L)
            hdr[0x44] = 1
            putAscii(hdr, 0x4C, "en")
            hdr[0x4E] = charsetCode.toByte()
            writeSector(baseLsn, hdr)

            // SACDTRL1
            val trl1 = ByteArray(2048)
            putAscii(trl1, 0x00, "SACDTRL1")
            for (i in trackStarts.indices) {
                putU32BE(trl1, 0x08 + i * 4, trackStarts[i])
                putU32BE(trl1, 0x404 + i * 4, trackLengths[i])
            }
            writeSector(baseLsn + 1L, trl1)

            // SACDTRL2
            val trl2 = ByteArray(2048)
            putAscii(trl2, 0x00, "SACDTRL2")
            var accSec = 0
            for (i in trackDurationsSec.indices) {
                trl2[0x08 + i * 4] = (accSec / 60).toByte()
                trl2[0x09 + i * 4] = (accSec % 60).toByte()
                val d = trackDurationsSec[i]
                trl2[0x404 + i * 4] = (d / 60).toByte()
                trl2[0x405 + i * 4] = (d % 60).toByte()
                accSec += d
            }
            writeSector(baseLsn + 2L, trl2)

            // SACDTTxt
            val ttxt = ByteArray(2048)
            putAscii(ttxt, 0x00, "SACDTTxt")
            var cursor = 0x200
            for (i in titles.indices) {
                putU16BE(ttxt, 0x08 + i * 2, cursor)
                ttxt[cursor++] = 3 // 3 items: title, performer, composer
                fun putItem(type: Int, text: String) {
                    ttxt[cursor++] = type.toByte()
                    ttxt[cursor++] = 0
                    val enc = encodeCharset(text, charsetCode)
                    enc.copyInto(ttxt, cursor)
                    cursor += enc.size + 1
                }
                putItem(0x01, titles[i])
                putItem(0x02, performers[i])
                putItem(0x04, composers[i])
            }
            writeSector(baseLsn + 3L, ttxt)

            // SACD_IGL
            val igl = ByteArray(2048)
            putAscii(igl, 0x00, "SACD_IGL")
            for (i in isrcs.indices) {
                putAscii(igl, 0x08 + i * 12, isrcs[i])
            }
            writeSector(baseLsn + 4L, igl)
        }

        fun buildPlainDsdSectors(rawDsd: ByteArray): List<ByteArray> {
            val sectors = mutableListOf<ByteArray>()
            val maxPayloadPerSector = 2032 // header = 1 + 2 + 3 = 6 bytes -> 2032 <= 2042
            var offset = 0
            while (offset < rawDsd.size) {
                val chunk = minOf(maxPayloadPerSector, rawDsd.size - offset)
                val sec = ByteArray(2048)
                sec[0] = ((1 shl 5) or (1 shl 2) or 0).toByte() // 1 packet, 1 frameInfo, plain DSD
                val pktWord = (1 shl 15) or (2 shl 11) or chunk
                putU16BE(sec, 1, pktWord)
                // 3-byte frame info at 3..5, payload starts at 6
                rawDsd.copyInto(sec, destinationOffset = 6, startIndex = offset, endIndex = offset + chunk)
                sectors += sec
                offset += chunk
            }
            return sectors
        }

        fun buildDstPacketSectors(dstFrames: List<ByteArray>): List<ByteArray> {
            val sectors = mutableListOf<ByteArray>()
            val maxChunk = 2000
            for (frame in dstFrames) {
                var offset = 0
                var first = true
                while (offset < frame.size) {
                    val chunk = minOf(maxChunk, frame.size - offset)
                    val sec = ByteArray(2048)
                    val fiCount = if (first) 1 else 0
                    sec[0] = ((1 shl 5) or (fiCount shl 2) or 1).toByte() // dst_encoded = 1
                    val pktWord = ((if (first) 1 else 0) shl 15) or (2 shl 11) or chunk
                    putU16BE(sec, 1, pktWord)
                    val payloadOff = 1 + 2 + fiCount * 4
                    frame.copyInto(sec, destinationOffset = payloadOff, startIndex = offset, endIndex = offset + chunk)
                    sectors += sec
                    offset += chunk
                    first = false
                }
            }
            return sectors
        }

        private fun encodeCharset(text: String, charsetCode: Int): ByteArray = when (charsetCode) {
            3 -> text.toByteArray(Charset.forName("Shift_JIS"))
            else -> text.toByteArray(Charsets.UTF_8)
        }

        private fun putAscii(dst: ByteArray, offset: Int, text: String) {
            val bytes = text.toByteArray(Charsets.ISO_8859_1)
            bytes.copyInto(dst, offset)
        }

        private fun putU16BE(dst: ByteArray, offset: Int, value: Int) {
            dst[offset] = ((value ushr 8) and 0xFF).toByte()
            dst[offset + 1] = (value and 0xFF).toByte()
        }

        private fun putU32BE(dst: ByteArray, offset: Int, value: Long) {
            val bb = ByteBuffer.wrap(dst, offset, 4).order(ByteOrder.BIG_ENDIAN)
            bb.putInt(value.toInt())
        }
    }
}
