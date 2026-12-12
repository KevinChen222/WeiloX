package com.amplayer.navidrome.local

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.SeekableByteChannel

/**
 * Metadata extracted directly from a RIFF/RF64 WAVE container's `id3 ` / `ID3 ` and `LIST`/`INFO`
 * chunks (plus `fmt ` + `data` audio parameter fallbacks).
 *
 * `id3 ` / `ID3 ` frames carry explicit text encodings (UTF-16, UTF-8, ISO-8859-1) and therefore
 * always take precedence over `LIST`/`INFO` subchunks regardless of chunk ordering inside the file.
 */
data class WavTagMetadata(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val genre: String? = null,
    val year: Int? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val durationMs: Long? = null,
    val bitRateKbps: Int? = null,
    val samplingRateHz: Int? = null,
    val composer: String? = null,
    val bitDepth: Int? = null,
    val channelCount: Int? = null,
    val hasEmbeddedArtwork: Boolean = false,
    val embeddedLyrics: String? = null,
    val copyright: String? = null,
    val replayGainTrackGainDb: Double? = null,
    val replayGainTrackPeak: Double? = null,
    val replayGainAlbumGainDb: Double? = null,
    val replayGainAlbumPeak: Double? = null,
    val recordLabel: String? = null,
    val catalogNumber: String? = null,
    val releaseVersion: String? = null,
    val originalReleaseDate: String? = null,
    val trackMusicBrainzId: String? = null,
    val albumMusicBrainzId: String? = null,
    val dynamicRangeDr: Int? = null,
    val dynamicRangeSource: String? = null,
    val bpm: Int? = null,
) {
    val hasAnyTag: Boolean
        get() = title != null ||
            artist != null ||
            album != null ||
            albumArtist != null ||
            composer != null ||
            genre != null ||
            year != null ||
            trackNumber != null ||
            discNumber != null ||
            hasEmbeddedArtwork ||
            embeddedLyrics != null ||
            copyright != null ||
            replayGainTrackGainDb != null ||
            replayGainAlbumGainDb != null ||
            recordLabel != null ||
            catalogNumber != null ||
            releaseVersion != null ||
            originalReleaseDate != null ||
            trackMusicBrainzId != null ||
            albumMusicBrainzId != null ||
            dynamicRangeDr != null ||
            bpm != null
}

/**
 * Memory-efficient, bounds-checked RIFF/RF64 WAV tag reader.
 *
 * Seeks directly past large `data` chunks and binary ID3 frames (such as `APIC`) on channels.
 * Forward-only streams scan progressively up to 2 MiB, retaining tags found before that limit.
 */
object WavRiffTagReader {

    private const val MAX_CHUNKS = 2_048
    private const val MAX_LIST_SUBCHUNKS = 256
    private const val WAVE_FORMAT_EXTENSIBLE = 0xFFFE

    fun isWavFile(displayName: String, mimeType: String? = null): Boolean {
        val ext = displayName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        if (ext == "wav" || ext == "wave") return true
        val mime = mimeType?.lowercase().orEmpty()
        return mime == "audio/wav" ||
            mime == "audio/x-wav" ||
            mime == "audio/vnd.wave" ||
            mime == "audio/wave"
    }

    fun read(file: File, tagEncoding: String = "AUTO"): WavTagMetadata? = runCatching {
        RandomAccessFile(file, "r").use { raf -> read(raf.channel, tagEncoding) }
    }.getOrNull()

    fun read(channel: SeekableByteChannel, tagEncoding: String = "AUTO"): WavTagMetadata? = runCatching {
        readSource(Id3v2ChannelByteSource(channel), LocalTextDecoder.decoding(tagEncoding))
    }.getOrNull()

    fun read(
        channel: SeekableByteChannel,
        startOffset: Long,
        length: Long,
        tagEncoding: String = "AUTO",
    ): WavTagMetadata? = runCatching {
        val slice = resolveLogicalFileSlice(startOffset, length, channel.size()) ?: return null
        val originalPos = channel.position()
        try {
            val bounded = BoundedSeekableByteChannel(channel, slice.startOffset, slice.length)
            readSource(Id3v2ChannelByteSource(bounded), LocalTextDecoder.decoding(tagEncoding))
        } finally {
            runCatching { channel.position(originalPos) }
        }
    }.getOrNull()

    fun read(stream: InputStream, tagEncoding: String = "AUTO"): WavTagMetadata? = runCatching {
        readSource(Id3v2StreamByteSource(stream), LocalTextDecoder.decoding(tagEncoding))
    }.getOrNull()

    fun read(bytes: ByteArray, tagEncoding: String = "AUTO"): WavTagMetadata? =
        Id3v2ByteArraySeekableChannel(bytes).use { channel -> read(channel, tagEncoding) }

    /**
     * Extracts embedded `APIC` / `PIC` cover art bytes from a RIFF/RF64 WAV file's `id3 ` / `ID3 `
     * chunk, preferring Front Cover (`picType == 3`) and seeking directly past large audio `data`
     * chunks without loading PCM samples into memory.
     */
    fun readEmbeddedArtwork(file: File): ByteArray? = runCatching {
        RandomAccessFile(file, "r").use { raf -> readEmbeddedArtwork(raf.channel) }
    }.getOrNull()

    fun readEmbeddedArtwork(channel: SeekableByteChannel): ByteArray? = runCatching {
        readEmbeddedArtworkSource(Id3v2ChannelByteSource(channel))
    }.getOrNull()

    fun readEmbeddedArtwork(bytes: ByteArray): ByteArray? =
        Id3v2ByteArraySeekableChannel(bytes).use { channel -> readEmbeddedArtwork(channel) }

    // Raw ID3v2 at the start of an MP3 uses the same frames as a WAV ID3 chunk.
    internal fun readLeadingId3(
        channel: SeekableByteChannel,
        end: Long,
        decoding: LegacyTextDecoding,
    ): LocalLegacyTags = Id3v2TagDecoder.readLeadingId3(channel, end, decoding)

    internal fun readLeadingId3(stream: InputStream, decoding: LegacyTextDecoding): LocalLegacyTags =
        Id3v2TagDecoder.readLeadingId3(stream, decoding)

    private fun readSource(source: Id3v2ByteSource, decoding: LegacyTextDecoding): WavTagMetadata? {
        val riffHeader = ByteArray(12)
        if (!source.readExact(riffHeader)) return null

        val containerId = ascii(riffHeader, 0, 4)
        if (containerId != "RIFF" && containerId != "RF64") return null
        val waveId = ascii(riffHeader, 8, 4)
        if (waveId != "WAVE") return null

        val id3Tags = Id3v2TagAccumulator()
        val infoTags = Id3v2TagAccumulator()
        var rf64DataSize: Long? = null
        var fmtSampleRateHz: Int? = null
        var fmtByteRate: Long? = null
        var fmtBitDepth: Int? = null
        var fmtChannelCount: Int? = null
        var dataChunkSize: Long? = null

        val chunkHeader = ByteArray(8)
        var chunkCount = 0
        while (chunkCount < MAX_CHUNKS && source.readExact(chunkHeader)) {
            chunkCount++
            val chunkId = ascii(chunkHeader, 0, 4)
            val rawSize = readUInt32LE(chunkHeader, 4)
            val effectiveSize = if (containerId == "RF64" &&
                chunkId == "data" &&
                rawSize == 0xFFFF_FFFFL &&
                rf64DataSize != null
            ) {
                rf64DataSize
            } else {
                rawSize
            }
            if (effectiveSize < 0L) break

            val chunkStart = source.position
            val padByte = effectiveSize and 1L

            when {
                chunkId == "ds64" && containerId == "RF64" && effectiveSize >= 24L -> {
                    val ds64Buf = ByteArray(24)
                    if (!source.readExact(ds64Buf)) break
                    val parsedDataSize = readInt64LE(ds64Buf, 8)
                    if (parsedDataSize >= 0L) {
                        rf64DataSize = parsedDataSize
                    }
                    if (!skipRemainingChunk(source, chunkStart, effectiveSize, padByte)) break
                }

                chunkId == "fmt " && effectiveSize >= 16L -> {
                    val fmtReadLen = minOf(effectiveSize, 24L).toInt()
                    val fmtBuf = ByteArray(fmtReadLen)
                    if (!source.readExact(fmtBuf)) break
                    val audioFormat = readUInt16LE(fmtBuf, 0)
                    val channels = readUInt16LE(fmtBuf, 2)
                    val sampleRate = readUInt32LE(fmtBuf, 4)
                    val byteRate = readUInt32LE(fmtBuf, 8)
                    val bitsPerSample = readUInt16LE(fmtBuf, 14)
                    val effectiveBits = if (audioFormat == WAVE_FORMAT_EXTENSIBLE && fmtReadLen >= 20) {
                        val cbSize = readUInt16LE(fmtBuf, 16)
                        val validBits = readUInt16LE(fmtBuf, 18)
                        if (cbSize >= 22 && validBits in 1..bitsPerSample) validBits else bitsPerSample
                    } else {
                        bitsPerSample
                    }
                    if (channels in 1..32) {
                        fmtChannelCount = channels
                    }
                    if (sampleRate in 1L..Int.MAX_VALUE.toLong()) {
                        fmtSampleRateHz = sampleRate.toInt()
                    }
                    if (byteRate > 0L) {
                        fmtByteRate = byteRate
                    }
                    if (effectiveBits in 1..64) {
                        fmtBitDepth = effectiveBits
                    }
                    if (!skipRemainingChunk(source, chunkStart, effectiveSize, padByte)) break
                }

                chunkId == "data" -> {
                    dataChunkSize = effectiveSize
                    if (!skipRemainingChunk(source, chunkStart, effectiveSize, padByte)) break
                }

                chunkId.equals("id3 ", ignoreCase = true) -> {
                    Id3v2TagDecoder.parseChunk(source, effectiveSize, id3Tags, decoding)
                    if (!skipRemainingChunk(source, chunkStart, effectiveSize, padByte)) break
                }

                chunkId.equals("LIST", ignoreCase = true) && effectiveSize >= 4L -> {
                    val listTypeBuf = ByteArray(4)
                    if (!source.readExact(listTypeBuf)) break
                    if (ascii(listTypeBuf, 0, 4).equals("INFO", ignoreCase = true)) {
                        parseListInfoChunk(source, effectiveSize - 4L, infoTags, decoding)
                    }
                    if (!skipRemainingChunk(source, chunkStart, effectiveSize, padByte)) break
                }

                else -> {
                    if (!skipRemainingChunk(source, chunkStart, effectiveSize, padByte)) break
                }
            }
        }

        val durationMs = if (dataChunkSize != null && fmtByteRate != null && fmtByteRate > 0L) {
            runCatching { Math.multiplyExact(dataChunkSize, 1_000L) / fmtByteRate }
                .getOrElse { (dataChunkSize / fmtByteRate) * 1_000L }
                .takeIf { it > 0L }
        } else {
            null
        }
        val bitRateKbps = fmtByteRate?.let { ((it * 8L) / 1_000L).toInt().takeIf { kbps -> kbps > 0 } }

        val merged = WavTagMetadata(
            title = id3Tags.title ?: infoTags.title,
            artist = id3Tags.artist ?: infoTags.artist,
            album = id3Tags.album ?: infoTags.album,
            albumArtist = id3Tags.albumArtist
                ?: id3Tags.userAlbumArtist
                ?: infoTags.albumArtist
                ?: infoTags.userAlbumArtist,
            composer = id3Tags.composer ?: infoTags.composer,
            genre = id3Tags.genre ?: infoTags.genre,
            year = id3Tags.year ?: infoTags.year,
            trackNumber = id3Tags.trackNumber ?: infoTags.trackNumber,
            discNumber = id3Tags.discNumber ?: infoTags.discNumber,
            durationMs = durationMs,
            bitRateKbps = bitRateKbps,
            samplingRateHz = fmtSampleRateHz,
            bitDepth = fmtBitDepth,
            channelCount = fmtChannelCount,
            hasEmbeddedArtwork = id3Tags.hasEmbeddedArtwork,
            embeddedLyrics = id3Tags.embeddedLyrics,
            copyright = id3Tags.copyright ?: id3Tags.userCopyright ?: infoTags.copyright,
            replayGainTrackGainDb = id3Tags.replayGainTrackGainDb,
            replayGainTrackPeak = id3Tags.replayGainTrackPeak,
            replayGainAlbumGainDb = id3Tags.replayGainAlbumGainDb,
            replayGainAlbumPeak = id3Tags.replayGainAlbumPeak,
            recordLabel = id3Tags.recordLabel,
            catalogNumber = id3Tags.catalogNumber,
            releaseVersion = id3Tags.releaseVersion,
            originalReleaseDate = id3Tags.originalReleaseDate,
            trackMusicBrainzId = id3Tags.trackMusicBrainzId,
            albumMusicBrainzId = id3Tags.albumMusicBrainzId,
            dynamicRangeDr = id3Tags.dynamicRangeDr,
            dynamicRangeSource = if (id3Tags.dynamicRangeDr != null) "TAG" else null,
            bpm = id3Tags.bpm,
        )
        return merged.takeIf {
            it.hasAnyTag || it.durationMs != null || it.samplingRateHz != null || it.bitDepth != null
        }
    }

    private fun readEmbeddedArtworkSource(source: Id3v2ByteSource): ByteArray? {
        val riffHeader = ByteArray(12)
        if (!source.readExact(riffHeader)) return null
        val containerId = ascii(riffHeader, 0, 4)
        if (containerId != "RIFF" && containerId != "RF64") return null
        if (ascii(riffHeader, 8, 4) != "WAVE") return null

        var rf64DataSize: Long? = null
        var fallbackArt: ByteArray? = null
        val chunkHeader = ByteArray(8)
        var chunkCount = 0
        while (chunkCount < MAX_CHUNKS && source.readExact(chunkHeader)) {
            chunkCount++
            val chunkId = ascii(chunkHeader, 0, 4)
            val rawSize = readUInt32LE(chunkHeader, 4)
            val effectiveSize = if (containerId == "RF64" &&
                chunkId == "data" &&
                rawSize == 0xFFFF_FFFFL &&
                rf64DataSize != null
            ) {
                rf64DataSize
            } else {
                rawSize
            }
            if (effectiveSize < 0L) break

            val chunkStart = source.position
            val padByte = effectiveSize and 1L

            when {
                chunkId == "ds64" && containerId == "RF64" && effectiveSize >= 24L -> {
                    val ds64Buf = ByteArray(24)
                    if (!source.readExact(ds64Buf)) break
                    val parsedDataSize = readInt64LE(ds64Buf, 8)
                    if (parsedDataSize >= 0L) rf64DataSize = parsedDataSize
                    if (!skipRemainingChunk(source, chunkStart, effectiveSize, padByte)) break
                }

                chunkId.equals("id3 ", ignoreCase = true) -> {
                    val extracted = Id3v2TagDecoder.parseChunkArtwork(source, effectiveSize)
                    if (extracted != null) {
                        if (extracted.isFrontCover) return extracted.bytes
                        if (fallbackArt == null) fallbackArt = extracted.bytes
                    }
                    if (!skipRemainingChunk(source, chunkStart, effectiveSize, padByte)) break
                }

                else -> {
                    if (!skipRemainingChunk(source, chunkStart, effectiveSize, padByte)) break
                }
            }
        }
        return fallbackArt
    }

    private fun skipRemainingChunk(
        source: Id3v2ByteSource,
        chunkStart: Long,
        chunkSize: Long,
        padByte: Long,
    ): Boolean {
        val consumed = source.position - chunkStart
        if (consumed < 0L || consumed > chunkSize) return false
        val remainingPayload = chunkSize - consumed
        if (remainingPayload > 0L && !source.skipBytes(remainingPayload)) {
            return false
        }
        if (padByte == 1L) {
            // Trailing pad byte may be omitted on the final chunk at EOF; treat EOF here as clean end.
            if (!source.skipBytes(1L)) return false
        }
        return true
    }

    private fun parseListInfoChunk(
        source: Id3v2ByteSource,
        payloadSize: Long,
        out: Id3v2TagAccumulator,
        decoding: LegacyTextDecoding,
    ) {
        val endPos = source.position + payloadSize
        val subHeader = ByteArray(8)
        var subCount = 0

        while (subCount < MAX_LIST_SUBCHUNKS && endPos - source.position >= 8L) {
            if (!source.readExact(subHeader)) break
            subCount++
            val subId = ascii(subHeader, 0, 4)
            val subSize = readUInt32LE(subHeader, 4)
            val remaining = endPos - source.position
            if (subSize < 0L || subSize > remaining) break

            val padByte = subSize and 1L
            val isWanted = subId in RIFF_INFO_SUBCHUNKS
            if (!isWanted || subSize == 0L || subSize > Id3v2TagDecoder.MAX_TEXT_FRAME_BYTES) {
                if (!source.skipBytes(subSize)) break
            } else {
                val raw = ByteArray(subSize.toInt())
                if (!source.readExact(raw)) break
                val text = decodeRiffInfoString(raw, decoding)
                if (text != null) {
                    when (subId) {
                        "INAM" -> if (out.title == null) out.title = text
                        "IPRD" -> if (out.album == null) out.album = text
                        "IART" -> if (out.artist == null) out.artist = text
                        "IAAR", "aART" -> if (out.albumArtist == null) out.albumArtist = text
                        "IPRO" -> if (out.userAlbumArtist == null) out.userAlbumArtist = text
                        "IMUS", "IWRI" -> if (out.composer == null) out.composer = text
                        "ICOP" -> if (out.copyright == null) out.copyright = text
                        "IGNR" -> if (out.genre == null) out.genre = Id3v2TagDecoder.normalizeGenre(text)
                        "ICRD" -> if (out.year == null) out.year = LocalAudioTagParser.parseYear(text)
                        "ITRK", "IPRT" -> {
                            if (out.trackNumber == null) {
                                out.trackNumber = LocalAudioTagParser.parseIndexNumber(text)
                            }
                        }
                    }
                }
            }

            if (padByte == 1L && endPos - source.position >= 1L) {
                if (!source.skipBytes(1L)) break
            }
        }
    }

    private fun decodeRiffInfoString(raw: ByteArray, decoding: LegacyTextDecoding): String? {
        // Strip NUL padding after decoding so UTF-16 code units keep both bytes.
        return sanitizeDecodedTag(decoding.decode(raw))
    }

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String =
        String(bytes, offset, length, Charsets.ISO_8859_1)

    private fun readUInt16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readUInt32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private fun readInt64LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 4].toLong() and 0xFFL) shl 32) or
            ((bytes[offset + 5].toLong() and 0xFFL) shl 40) or
            ((bytes[offset + 6].toLong() and 0xFFL) shl 48) or
            ((bytes[offset + 7].toLong() and 0xFFL) shl 56)

    private val RIFF_INFO_SUBCHUNKS: Set<String> = setOf(
        "INAM",
        "IPRD",
        "IART",
        "IAAR",
        "aART",
        "IPRO",
        "IMUS",
        "IWRI",
        "ICOP",
        "IGNR",
        "ICRD",
        "ITRK",
        "IPRT",
    )
}
