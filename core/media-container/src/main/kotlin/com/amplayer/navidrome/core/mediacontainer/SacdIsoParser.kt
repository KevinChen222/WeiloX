package com.amplayer.navidrome.core.mediacontainer

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

/**
 * Pure-JVM Scarlet Book SACD ISO parser supporting both standard 2048-byte sectors and
 * 2064-byte raw sectors (auto-detected).
 *
 * Performs cheap LSN-510 (`SACDMTOC`) sector seeks so non-SACD `.iso` files are rejected in
 * `< 1 ms` without reading full disc images, and detects copy-protected/encrypted SACD ISOs
 * via raw sector CPR_MAI flags, TOC encryption markers, and structural audio sector checks.
 */
object SacdIsoParser {

    const val MASTER_TOC_LSN: Long = 510L
    const val BACKUP_MASTER_TOC_LSN: Long = 520L
    const val SECTOR_SIZE_2048: Int = 2048
    const val SECTOR_SIZE_2064: Int = 2064
    const val RAW_DATA_OFFSET: Int = 12
    const val DSD64_SAMPLE_RATE_HZ: Int = 2_822_400
    const val SACD_FRAMES_PER_SECOND: Long = 75L

    private const val MAGIC_MTOC = "SACDMTOC"
    private const val MAGIC_TWOCH_TOC = "TWOCHTOC"
    private const val MAGIC_TWOCH_ALIAS = "SACDTwoC"
    private const val MAGIC_MULCH_TOC = "MULCHTOC"
    private const val MAGIC_MULCH_ALIAS = "SACDMChC"
    private const val MAGIC_TRL1 = "SACDTRL1"
    private const val MAGIC_TRL2 = "SACDTRL2"
    private const val MAGIC_TTXT = "SACDTTxt"
    private const val MAGIC_IGL = "SACD_IGL"
    private const val MAX_AREA_TOC_SECTORS = 128

    /** Fast `< 1 ms` probe checking whether [file] begins with a Scarlet Book `SACDMTOC`. */
    fun isSacdIso(file: File): Boolean = runCatching {
        if (!file.isFile || file.length() < (MASTER_TOC_LSN + 1L) * SECTOR_SIZE_2048) return false
        RandomAccessFile(file, "r").use { raf ->
            detectGeometry(ChannelSectorReader(raf.channel, 0L, raf.length())) != null
        }
    }.getOrDefault(false)

    fun isSacdIso(
        channel: SeekableByteChannel,
        startOffset: Long = 0L,
        length: Long = channel.size() - startOffset,
    ): Boolean = runCatching {
        if (startOffset < 0L || length < (MASTER_TOC_LSN + 1L) * SECTOR_SIZE_2048) return false
        detectGeometry(ChannelSectorReader(channel, startOffset, length)) != null
    }.getOrDefault(false)

    fun parse(file: File): SacdIsoDiscInfo? {
        if (!file.isFile || file.length() < (MASTER_TOC_LSN + 1L) * SECTOR_SIZE_2048) return null
        return RandomAccessFile(file, "r").use { raf ->
            parseReader(ChannelSectorReader(raf.channel, 0L, raf.length()))
        }
    }

    fun parse(
        channel: SeekableByteChannel,
        startOffset: Long = 0L,
        length: Long = channel.size() - startOffset,
    ): SacdIsoDiscInfo? {
        if (startOffset < 0L || length < (MASTER_TOC_LSN + 1L) * SECTOR_SIZE_2048) return null
        return parseReader(ChannelSectorReader(channel, startOffset, length))
    }

    fun parse(bytes: ByteArray): SacdIsoDiscInfo? {
        if (bytes.size.toLong() < (MASTER_TOC_LSN + 1L) * SECTOR_SIZE_2048) return null
        return parseReader(ByteArraySectorReader(bytes))
    }

    /**
     * Parses [channel] and throws [SacdEncryptedIsoException] if the image is copy-protected.
     */
    fun parseUnencryptedOrThrow(
        channel: SeekableByteChannel,
        startOffset: Long = 0L,
        length: Long = channel.size() - startOffset,
    ): SacdIsoDiscInfo? {
        val disc = parse(channel, startOffset, length) ?: return null
        if (disc.isEncrypted) {
            throw SacdEncryptedIsoException(
                disc.encryptionReason ?: "Encrypted SACD ISO images are not supported",
            )
        }
        return disc
    }

    private data class SectorGeometry(
        val sectorSize: Int,
        val dataOffset: Int,
        val masterTocLsn: Long,
    )

    private fun detectGeometry(reader: SectorReader): SectorGeometry? {
        val magicBuf = ByteArray(8)
        for (lsn in longArrayOf(MASTER_TOC_LSN, BACKUP_MASTER_TOC_LSN)) {
            if (reader.readAt(lsn * SECTOR_SIZE_2048, magicBuf, 8) && ascii(magicBuf, 0, 8) == MAGIC_MTOC) {
                return SectorGeometry(SECTOR_SIZE_2048, 0, lsn)
            }
            val rawPos = lsn * SECTOR_SIZE_2064 + RAW_DATA_OFFSET
            if (reader.readAt(rawPos, magicBuf, 8) && ascii(magicBuf, 0, 8) == MAGIC_MTOC) {
                return SectorGeometry(SECTOR_SIZE_2064, RAW_DATA_OFFSET, lsn)
            }
        }
        return null
    }

    private fun parseReader(reader: SectorReader): SacdIsoDiscInfo? {
        val geom = detectGeometry(reader) ?: return null
        val mtoc = readSectorPayload(reader, geom, geom.masterTocLsn) ?: return null
        if (ascii(mtoc, 0, 8) != MAGIC_MTOC) return null

        val albumSetSize = readU16BE(mtoc, 0x10).takeIf { it in 1..255 } ?: 1
        val discSeqNum = readU16BE(mtoc, 0x12).takeIf { it in 1..255 } ?: 1
        val albumCatalog = readAsciiTrimmed(mtoc, 0x18, 16)
        val albumGenre = SacdIsoTextDecoder.parseGenreCode(mtoc, 0x28)
        val area1Start1 = readU32BE(mtoc, 0x40)
        val area1Start2 = readU32BE(mtoc, 0x44)
        val area2Start1 = readU32BE(mtoc, 0x48)
        val area2Start2 = readU32BE(mtoc, 0x4C)
        val isHybrid = (mtoc[0x50].toInt() and 0x80) != 0
        val explicitMtocEncrypted = (mtoc[0x51].toInt() and 0x01) != 0
        val area1Size = readU16BE(mtoc, 0x54)
        val area2Size = readU16BE(mtoc, 0x56)
        val discCatalog = readAsciiTrimmed(mtoc, 0x58, 16)
        val discGenre = SacdIsoTextDecoder.parseGenreCode(mtoc, 0x68)
        val year = readU16BE(mtoc, 0x78).takeIf { it in 1900..2100 }
        val month = (mtoc[0x7A].toInt() and 0xFF).takeIf { it in 1..12 }
        val day = (mtoc[0x7B].toInt() and 0xFF).takeIf { it in 1..31 }

        val textAreaCount = (mtoc[0x80].toInt() and 0xFF).coerceAtMost(8)
        val masterCharsetCode = if (textAreaCount > 0) (mtoc[0x8A].toInt() and 0xFF) else 8
        val masterText = SacdIsoTextDecoder.parseMasterTextSector(
            sector = readSectorPayload(reader, geom, geom.masterTocLsn + 1L),
            charsetCode = masterCharsetCode,
        )

        val areas = mutableListOf<SacdAreaInfo>()
        var areaTocEncrypted = false

        fun tryParseArea(primaryStart: Long, backupStart: Long, declaredSize: Int) {
            val lsn = when {
                primaryStart > 0L -> primaryStart
                backupStart > 0L -> backupStart
                else -> return
            }
            val parsed = parseAreaToc(reader, geom, lsn, declaredSize) ?: return
            if (parsed.explicitEncrypted) areaTocEncrypted = true
            if (parsed.area.tracks.isNotEmpty()) {
                areas += parsed.area
            }
        }

        tryParseArea(area1Start1, area1Start2, area1Size)
        tryParseArea(area2Start1, area2Start2, area2Size)

        val orderedAreas = areas.sortedBy { if (it.areaType == SacdAreaType.STEREO) 0 else 1 }
        val encryptionReason = detectEncryptionReason(
            reader = reader,
            geom = geom,
            explicitMtocEncrypted = explicitMtocEncrypted,
            areaTocEncrypted = areaTocEncrypted,
            areas = orderedAreas,
        )

        return SacdIsoDiscInfo(
            sectorSize = geom.sectorSize,
            sectorDataOffset = geom.dataOffset,
            isHybrid = isHybrid,
            isEncrypted = encryptionReason != null,
            encryptionReason = encryptionReason,
            albumTitle = masterText.albumTitle,
            albumArtist = masterText.albumArtist,
            albumPublisher = masterText.albumPublisher,
            albumCopyright = masterText.albumCopyright,
            discTitle = masterText.discTitle,
            discArtist = masterText.discArtist,
            discPublisher = masterText.discPublisher,
            discCopyright = masterText.discCopyright,
            albumCatalogNumber = albumCatalog,
            discCatalogNumber = discCatalog,
            discSequenceNumber = discSeqNum,
            albumSetSize = albumSetSize,
            releaseYear = year,
            releaseMonth = month,
            releaseDay = day,
            genre = discGenre ?: albumGenre,
            areas = orderedAreas,
        )
    }

    private data class ParsedAreaResult(
        val area: SacdAreaInfo,
        val explicitEncrypted: Boolean,
    )

    private fun parseAreaToc(
        reader: SectorReader,
        geom: SectorGeometry,
        areaTocLsn: Long,
        declaredSectors: Int,
    ): ParsedAreaResult? {
        val hdr = readSectorPayload(reader, geom, areaTocLsn) ?: return null
        val areaType = when (ascii(hdr, 0, 8)) {
            MAGIC_TWOCH_TOC, MAGIC_TWOCH_ALIAS -> SacdAreaType.STEREO
            MAGIC_MULCH_TOC, MAGIC_MULCH_ALIAS -> SacdAreaType.MULTICHANNEL
            else -> return null
        }

        val tocSectors = (readU16BE(hdr, 0x0A).takeIf { it > 0 } ?: declaredSectors)
            .coerceIn(1, MAX_AREA_TOC_SECTORS)
        val maxByteRate = readU32BE(hdr, 0x0C)
        val sampleRateHz = when (hdr[0x10].toInt() and 0xFF) {
            0x04 -> DSD64_SAMPLE_RATE_HZ
            0x05 -> DSD64_SAMPLE_RATE_HZ * 2
            else -> DSD64_SAMPLE_RATE_HZ
        }
        val frameFormat = SacdFrameFormat.fromCode(hdr[0x14].toInt() and 0x0F) ?: return null
        val explicitEncrypted = (hdr[0x15].toInt() and 0x01) != 0
        val rawChannels = hdr[0x20].toInt() and 0xFF
        val channelCount = when {
            rawChannels in 1..8 -> rawChannels
            areaType == SacdAreaType.STEREO -> 2
            else -> 6
        }
        val loudspeakerConfig = (hdr[0x21].toInt() ushr 3) and 0x1F
        val totalPlaytimeMs = msfToMs(
            hdr[0x34].toInt() and 0xFF,
            hdr[0x35].toInt() and 0xFF,
            hdr[0x36].toInt() and 0xFF,
        )
        val trackOffset = hdr[0x3A].toInt() and 0xFF
        val trackCount = (hdr[0x3B].toInt() and 0xFF).coerceIn(0, 255)
        val trackStartLsn = readU32BE(hdr, 0x3C)
        val trackEndLsn = readU32BE(hdr, 0x40)
        val textAreaCount = (hdr[0x44].toInt() and 0xFF).coerceAtMost(8)
        val areaCharsetCode = if (textAreaCount > 0) (hdr[0x4E].toInt() and 0xFF) else 8

        var trl1: ByteArray? = null
        var trl2: ByteArray? = null
        var igl: ByteArray? = null
        var ttxtStartSector = -1

        val sectors = ArrayList<ByteArray>(tocSectors)
        sectors += hdr
        for (i in 1 until tocSectors) {
            val sec = readSectorPayload(reader, geom, areaTocLsn + i.toLong()) ?: break
            sectors += sec
            when (ascii(sec, 0, 8)) {
                MAGIC_TRL1 -> if (trl1 == null) trl1 = sec
                MAGIC_TRL2 -> if (trl2 == null) trl2 = sec
                MAGIC_IGL -> if (igl == null) igl = sec
                MAGIC_TTXT -> if (ttxtStartSector < 0) ttxtStartSector = i
            }
        }

        val trackTexts = if (ttxtStartSector >= 0 && trackCount > 0) {
            SacdIsoTextDecoder.parseTrackTextTable(sectors, ttxtStartSector, trackCount, areaCharsetCode)
        } else {
            emptyList()
        }

        val tracks = ArrayList<SacdTrackInfo>(trackCount)
        for (i in 0 until trackCount) {
            val startLsn = trl1?.let { readU32BE(it, 0x08 + i * 4) } ?: 0L
            val lengthLsn = trl1?.let { readU32BE(it, 0x404 + i * 4) } ?: 0L
            if (startLsn == 0L || lengthLsn == 0L) continue

            val startFrames75 = trl2?.let {
                msfToFrames75(
                    it[0x08 + i * 4].toInt() and 0xFF,
                    it[0x09 + i * 4].toInt() and 0xFF,
                    it[0x0A + i * 4].toInt() and 0xFF,
                )
            } ?: 0L
            val durationMs = trl2?.let {
                msfToMs(
                    it[0x404 + i * 4].toInt() and 0xFF,
                    it[0x405 + i * 4].toInt() and 0xFF,
                    it[0x406 + i * 4].toInt() and 0xFF,
                )
            }?.takeIf { it > 0L }
                ?: estimateDurationMsFromSectors(lengthLsn, channelCount, sampleRateHz, frameFormat)

            val meta = trackTexts.getOrNull(i)
            val isrc = igl?.let { readAsciiTrimmed(it, 0x08 + i * 12, 12) }

            tracks += SacdTrackInfo(
                trackNumber = trackOffset + i + 1,
                areaType = areaType,
                startLsn = startLsn,
                lengthLsn = lengthLsn,
                startTimeFrames75 = startFrames75,
                durationMs = durationMs,
                title = meta?.title,
                performer = meta?.performer,
                songwriter = meta?.songwriter,
                composer = meta?.composer,
                arranger = meta?.arranger,
                message = meta?.message,
                extraMessage = meta?.extraMessage,
                isrc = isrc,
                channelCount = channelCount,
                sampleRateHz = sampleRateHz,
                frameFormat = frameFormat,
            )
        }

        val resolvedPlaytimeMs = totalPlaytimeMs.takeIf { it > 0L } ?: tracks.sumOf { it.durationMs }
        return ParsedAreaResult(
            area = SacdAreaInfo(
                areaType = areaType,
                channelCount = channelCount,
                loudspeakerConfig = loudspeakerConfig,
                sampleRateHz = sampleRateHz,
                frameFormat = frameFormat,
                maxByteRate = maxByteRate,
                totalPlaytimeMs = resolvedPlaytimeMs,
                trackStartLsn = trackStartLsn,
                trackEndLsn = trackEndLsn,
                tracks = tracks,
            ),
            explicitEncrypted = explicitEncrypted,
        )
    }

    private fun detectEncryptionReason(
        reader: SectorReader,
        geom: SectorGeometry,
        explicitMtocEncrypted: Boolean,
        areaTocEncrypted: Boolean,
        areas: List<SacdAreaInfo>,
    ): String? {
        if (explicitMtocEncrypted || areaTocEncrypted) {
            return "Encrypted SACD ISO flag detected in disc TOC"
        }
        val rawHeader = if (geom.dataOffset >= RAW_DATA_OFFSET) ByteArray(RAW_DATA_OFFSET) else null
        val payload = ByteArray(SECTOR_SIZE_2048)

        for (area in areas) {
            val firstTrack = area.tracks.firstOrNull() ?: continue
            val sampleCount = minOf(firstTrack.lengthLsn, 3L).toInt()
            var readAnySector = false
            var foundValidUnencryptedSector = false
            for (delta in 0 until sampleCount) {
                val sectorByteStart = (firstTrack.startLsn + delta.toLong()) * geom.sectorSize
                if (sectorByteStart + geom.sectorSize > reader.totalLength) break
                if (rawHeader != null && reader.readAt(sectorByteStart, rawHeader, RAW_DATA_OFFSET)) {
                    // 2064-byte raw DVD/SACD sector: CPR_MAI copy-protection/PSP flag in byte 6 bit 7.
                    if ((rawHeader[6].toInt() and 0x80) != 0) {
                        return "Encrypted SACD raw sector copy-protection (CPR_MAI) flag detected"
                    }
                }
                if (reader.readAt(sectorByteStart + geom.dataOffset, payload, SECTOR_SIZE_2048)) {
                    readAnySector = true
                    if (SacdAudioSectorParser.parse(payload, 0, expectedDst = area.isDst) != null) {
                        foundValidUnencryptedSector = true
                        break
                    }
                }
            }
            if (readAnySector && !foundValidUnencryptedSector) {
                return "Encrypted or unreadable SACD audio sectors in ${area.areaType.badgeLabel} area"
            }
        }
        return null
    }

    private fun estimateDurationMsFromSectors(
        lengthLsn: Long,
        channelCount: Int,
        sampleRateHz: Int,
        frameFormat: SacdFrameFormat,
    ): Long {
        if (lengthLsn <= 0L || channelCount <= 0 || sampleRateHz <= 0 || frameFormat.isDst) return 0L
        val estSamples = ((lengthLsn * 2032L) / channelCount.toLong()) * 8L
        return (estSamples / sampleRateHz.toLong()) * 1_000L +
            ((estSamples % sampleRateHz.toLong()) * 1_000L) / sampleRateHz.toLong()
    }

    private fun readSectorPayload(reader: SectorReader, geom: SectorGeometry, lsn: Long): ByteArray? {
        if (lsn < 0L) return null
        val byteOffset = lsn * geom.sectorSize + geom.dataOffset
        if (byteOffset + SECTOR_SIZE_2048 > reader.totalLength) return null
        val buf = ByteArray(SECTOR_SIZE_2048)
        return if (reader.readAt(byteOffset, buf, SECTOR_SIZE_2048)) buf else null
    }

    private fun msfToFrames75(minutes: Int, seconds: Int, frames: Int): Long =
        ((minutes.toLong() * 60L) + seconds.toLong()) * SACD_FRAMES_PER_SECOND + frames.toLong()

    private fun msfToMs(minutes: Int, seconds: Int, frames: Int): Long {
        val totalFrames = msfToFrames75(minutes, seconds, frames)
        if (totalFrames <= 0L) return 0L
        return (totalFrames / SACD_FRAMES_PER_SECOND) * 1_000L +
            ((totalFrames % SACD_FRAMES_PER_SECOND) * 1_000L) / SACD_FRAMES_PER_SECOND
    }

    private fun ascii(b: ByteArray, o: Int, len: Int): String = String(b, o, len, Charsets.ISO_8859_1)

    private fun readAsciiTrimmed(b: ByteArray, o: Int, len: Int): String? {
        if (o < 0 || o + len > b.size) return null
        var end = o
        while (end < o + len && b[end] != 0.toByte()) end++
        return String(b, o, end - o, Charsets.ISO_8859_1).trim().takeIf { it.isNotEmpty() }
    }

    private fun readU16BE(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun readU32BE(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFFL) shl 24) or
            ((b[o + 1].toLong() and 0xFFL) shl 16) or
            ((b[o + 2].toLong() and 0xFFL) shl 8) or
            (b[o + 3].toLong() and 0xFFL)

    private interface SectorReader {
        val totalLength: Long
        fun readAt(byteOffset: Long, dest: ByteArray, length: Int): Boolean
    }

    private class ByteArraySectorReader(private val data: ByteArray) : SectorReader {
        override val totalLength: Long get() = data.size.toLong()
        override fun readAt(byteOffset: Long, dest: ByteArray, length: Int): Boolean {
            if (byteOffset < 0L || length < 0 || byteOffset + length > data.size.toLong()) return false
            data.copyInto(dest, 0, byteOffset.toInt(), byteOffset.toInt() + length)
            return true
        }
    }

    private class ChannelSectorReader(
        private val channel: SeekableByteChannel,
        private val baseOffset: Long,
        override val totalLength: Long,
    ) : SectorReader {
        override fun readAt(byteOffset: Long, dest: ByteArray, length: Int): Boolean {
            if (byteOffset < 0L || length < 0 || byteOffset + length > totalLength) return false
            channel.position(baseOffset + byteOffset)
            val buf = ByteBuffer.wrap(dest, 0, length)
            while (buf.hasRemaining()) {
                val read = channel.read(buf)
                if (read <= 0) return false
            }
            return true
        }
    }
}
