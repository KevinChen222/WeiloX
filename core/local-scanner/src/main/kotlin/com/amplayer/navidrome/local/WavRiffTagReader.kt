package com.amplayer.navidrome.local

import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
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
    private const val MAX_ID3_FRAMES = 512
    private const val MAX_LIST_SUBCHUNKS = 256
    private const val MAX_TEXT_FRAME_BYTES = 64 * 1024
    private const val MAX_LYRICS_FRAME_BYTES = 256 * 1024
    private const val MAX_ARTWORK_FRAME_BYTES = 16 * 1024 * 1024
    private const val MAX_UNSYNC_TAG_BYTES = 2 * 1024 * 1024
    private const val MAX_STREAM_BYTES = 2L * 1024 * 1024
    private const val WAVE_FORMAT_EXTENSIBLE = 0xFFFE
    private val GENRE_PREFIX_REGEX = Regex("^\\(\\d+\\)(.+)$")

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
        readSource(ChannelByteSource(channel), LocalTextDecoder.decoding(tagEncoding))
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
            readSource(ChannelByteSource(bounded), LocalTextDecoder.decoding(tagEncoding))
        } finally {
            runCatching { channel.position(originalPos) }
        }
    }.getOrNull()

    fun read(stream: InputStream, tagEncoding: String = "AUTO"): WavTagMetadata? = runCatching {
        readSource(StreamByteSource(stream), LocalTextDecoder.decoding(tagEncoding))
    }.getOrNull()

    fun read(bytes: ByteArray, tagEncoding: String = "AUTO"): WavTagMetadata? =
        ByteArraySeekableChannel(bytes).use { channel -> read(channel, tagEncoding) }

    /**
     * Extracts embedded `APIC` / `PIC` cover art bytes from a RIFF/RF64 WAV file's `id3 ` / `ID3 `
     * chunk, preferring Front Cover (`picType == 3`) and seeking directly past large audio `data`
     * chunks without loading PCM samples into memory.
     */
    fun readEmbeddedArtwork(file: File): ByteArray? = runCatching {
        RandomAccessFile(file, "r").use { raf -> readEmbeddedArtwork(raf.channel) }
    }.getOrNull()

    fun readEmbeddedArtwork(channel: SeekableByteChannel): ByteArray? = runCatching {
        readEmbeddedArtworkSource(ChannelByteSource(channel))
    }.getOrNull()

    fun readEmbeddedArtwork(bytes: ByteArray): ByteArray? =
        ByteArraySeekableChannel(bytes).use { channel -> readEmbeddedArtwork(channel) }

    // Raw ID3v2 at the start of an MP3 uses the same frames as a WAV ID3 chunk.
    internal fun readLeadingId3(
        channel: SeekableByteChannel,
        end: Long,
        decoding: LegacyTextDecoding,
    ): LocalLegacyTags = readLeadingId3(ChannelByteSource(channel, end), end - channel.position(), decoding)

    internal fun readLeadingId3(stream: InputStream, decoding: LegacyTextDecoding): LocalLegacyTags =
        readLeadingId3(StreamByteSource(stream), MAX_STREAM_BYTES, decoding)

    private fun readLeadingId3(source: ByteSource, size: Long, decoding: LegacyTextDecoding): LocalLegacyTags {
        val tags = TagAccumulator()
        parseId3Chunk(source, size, tags, decoding, rawId3 = true)
        return LocalLegacyTags(
            title = tags.title,
            artist = tags.artist,
            album = tags.album,
            albumArtist = tags.albumArtist ?: tags.userAlbumArtist,
            genre = tags.genre,
            year = tags.year,
            trackNumber = tags.trackNumber,
            discNumber = tags.discNumber,
            composer = tags.composer,
            embeddedLyrics = tags.embeddedLyrics,
            copyright = tags.copyright ?: tags.userCopyright,
            hasEmbeddedArtwork = tags.hasEmbeddedArtwork,
            replayGainTrackGainDb = tags.replayGainTrackGainDb,
            replayGainTrackPeak = tags.replayGainTrackPeak,
            replayGainAlbumGainDb = tags.replayGainAlbumGainDb,
            replayGainAlbumPeak = tags.replayGainAlbumPeak,
            recordLabel = tags.recordLabel,
            catalogNumber = tags.catalogNumber,
            releaseVersion = tags.releaseVersion,
            originalReleaseDate = tags.originalReleaseDate,
            trackMusicBrainzId = tags.trackMusicBrainzId,
            albumMusicBrainzId = tags.albumMusicBrainzId,
            dynamicRangeDr = tags.dynamicRangeDr,
            dynamicRangeSource = if (tags.dynamicRangeDr != null) "TAG" else null,
            bpm = tags.bpm,
        )
    }

    private fun readSource(source: ByteSource, decoding: LegacyTextDecoding): WavTagMetadata? {
        val riffHeader = ByteArray(12)
        if (!source.readExact(riffHeader)) return null

        val containerId = ascii(riffHeader, 0, 4)
        if (containerId != "RIFF" && containerId != "RF64") return null
        val waveId = ascii(riffHeader, 8, 4)
        if (waveId != "WAVE") return null

        val id3Tags = TagAccumulator()
        val infoTags = TagAccumulator()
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
                    parseId3Chunk(source, effectiveSize, id3Tags, decoding)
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

    private fun readEmbeddedArtworkSource(source: ByteSource): ByteArray? {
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
                    val extracted = parseId3ChunkArtwork(source, effectiveSize)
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
        source: ByteSource,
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

    private fun parseId3Chunk(
        source: ByteSource,
        chunkSize: Long,
        out: TagAccumulator,
        decoding: LegacyTextDecoding,
        rawId3: Boolean = false,
    ) {
        if (chunkSize < 10L) return
        val header = ByteArray(10)
        if (!source.readExact(header)) return
        if (header[0] != 'I'.code.toByte() ||
            header[1] != 'D'.code.toByte() ||
            header[2] != '3'.code.toByte()
        ) {
            return
        }

        val majorVersion = header[3].toInt() and 0xFF
        if (majorVersion !in 2..4) return
        val flags = header[5].toInt() and 0xFF
        val unsyncGlobal = (flags and 0x80) != 0
        val hasExtendedHeader = (flags and 0x40) != 0

        if (majorVersion == 2 && hasExtendedHeader) return // v2.2 uses this bit for compression.
        if (rawId3 && (6..9).any { header[it] < 0 }) return
        val declaredTagSize = readSynchsafe32(header, 6)
        val maxAvailable = chunkSize - 10L
        // A forward-only source uses a scan budget, so it can still recover frames before the limit.
        val bodyLimit = when {
            declaredTagSize == 0L -> return
            declaredTagSize <= maxAvailable -> declaredTagSize
            rawId3 && source.canSeek -> return
            else -> maxAvailable
        }

        // ID3v2.2 / v2.3 global unsynchronisation spans frame headers and bodies alike.
        if (unsyncGlobal && majorVersion <= 3) {
            if (declaredTagSize > MAX_UNSYNC_TAG_BYTES || (rawId3 && declaredTagSize > bodyLimit)) return
            val rawBody = ByteArray(bodyLimit.toInt())
            if (!source.readExact(rawBody)) return
            val deUnsynced = deUnsync(rawBody)
            ByteArraySeekableChannel(deUnsynced).use { memChannel ->
                parseId3Frames(
                    source = ChannelByteSource(memChannel),
                    majorVersion = majorVersion,
                    bodyLimit = deUnsynced.size.toLong(),
                    hasExtendedHeader = hasExtendedHeader,
                    unsyncGlobal = false,
                    out = out,
                    decoding = decoding,
                )
            }
            return
        }

        parseId3Frames(
            source = source,
            majorVersion = majorVersion,
            bodyLimit = bodyLimit,
            hasExtendedHeader = hasExtendedHeader,
            unsyncGlobal = unsyncGlobal,
            out = out,
            decoding = decoding,
        )
    }

    private fun parseId3Frames(
        source: ByteSource,
        majorVersion: Int,
        bodyLimit: Long,
        hasExtendedHeader: Boolean,
        unsyncGlobal: Boolean,
        out: TagAccumulator,
        decoding: LegacyTextDecoding,
    ) {
        val bodyStart = source.position
        val bodyEnd = bodyStart + bodyLimit

        if (hasExtendedHeader && majorVersion >= 3) {
            if (bodyEnd - source.position < 4L) return
            val extSizeBuf = ByteArray(4)
            if (!source.readExact(extSizeBuf)) return
            val skipExt = if (majorVersion == 4) {
                val totalExt = readSynchsafe32(extSizeBuf, 0)
                if (totalExt < 4L) return
                totalExt - 4L
            } else {
                readUInt32BE(extSizeBuf, 0)
            }
            if (skipExt < 0L || skipExt > bodyEnd - source.position) return
            if (!source.skipBytes(skipExt)) return
        }

        val frameHeaderSize = if (majorVersion == 2) 6 else 10
        val frameHeader = ByteArray(frameHeaderSize)
        var framesRead = 0

        while (framesRead < MAX_ID3_FRAMES && bodyEnd - source.position >= frameHeaderSize) {
            if (!source.readExact(frameHeader)) break
            // Zero padding signals the end of ID3v2 frames.
            if (frameHeader[0] == 0.toByte()) break

            val idLen = if (majorVersion == 2) 3 else 4
            if (!isValidFrameId(frameHeader, idLen)) break
            val frameId = ascii(frameHeader, 0, idLen)

            val remaining = bodyEnd - source.position
            val frameSize: Long
            val frameFlags: Int

            if (majorVersion == 2) {
                frameSize = readUInt24BE(frameHeader, 3)
                frameFlags = 0
            } else if (majorVersion == 3) {
                frameSize = readUInt32BE(frameHeader, 4)
                frameFlags = readUInt16BE(frameHeader, 8)
            } else {
                frameSize = resolveId3v24FrameSize(source, frameHeader, remaining)
                frameFlags = readUInt16BE(frameHeader, 8)
            }

            if (frameSize <= 0L || frameSize > remaining) break
            framesRead++

            val isCompressed = if (majorVersion == 4) (frameFlags and 0x0008) != 0 else (frameFlags and 0x0080) != 0
            val isEncrypted = if (majorVersion == 4) (frameFlags and 0x0004) != 0 else (frameFlags and 0x0040) != 0
            val frameUnsync = majorVersion == 4 && (unsyncGlobal || (frameFlags and 0x0002) != 0)
            val hasDataLengthIndicator = majorVersion == 4 && (frameFlags and 0x0001) != 0
            val grouped = when (majorVersion) {
                3 -> (frameFlags and 0x0020) != 0
                4 -> (frameFlags and 0x0040) != 0
                else -> false
            }

            val isPictureFrame = (majorVersion == 2 && frameId == "PIC") || (majorVersion >= 3 && frameId == "APIC")
            if (isPictureFrame) {
                if (!out.hasEmbeddedArtwork && !isCompressed && !isEncrypted && frameSize > 4L) {
                    val peekLen = minOf(frameSize, 64L).toInt()
                    val peek = ByteArray(peekLen)
                    if (!source.readExact(peek)) break
                    val prefixOffset = (if (grouped) 1 else 0) + (if (hasDataLengthIndicator) 4 else 0)
                    if (isEmbeddedPictureHeader(peek, prefixOffset, isV22 = majorVersion == 2)) {
                        out.hasEmbeddedArtwork = true
                    }
                    val rest = frameSize - peekLen.toLong()
                    if (rest > 0L && !source.skipBytes(rest)) break
                } else {
                    if (!source.skipBytes(frameSize)) break
                }
                continue
            }

            val isLyricsFrame = (majorVersion == 2 && frameId == "ULT") || (majorVersion >= 3 && frameId == "USLT")
            val isUfidFrame = (majorVersion == 2 && frameId == "UFI") || (majorVersion >= 3 && frameId == "UFID")
            val isWantedTextFrame = isSupportedId3TextFrame(majorVersion, frameId)
            val maxAllowedBytes = if (isLyricsFrame) MAX_LYRICS_FRAME_BYTES else MAX_TEXT_FRAME_BYTES
            if ((!isWantedTextFrame && !isLyricsFrame && !isUfidFrame) || frameSize > maxAllowedBytes) {
                if (!source.skipBytes(frameSize)) break
                continue
            }

            if (isCompressed || isEncrypted) {
                if (!source.skipBytes(frameSize)) break
                continue
            }

            val rawFrame = ByteArray(frameSize.toInt())
            if (!source.readExact(rawFrame)) break

            val payload = if (frameUnsync) deUnsync(rawFrame) else rawFrame
            val textOffset = (if (grouped) 1 else 0) + (if (hasDataLengthIndicator) 4 else 0)
            if (textOffset >= payload.size) continue
            val textPayload = if (textOffset == 0) payload else payload.copyOfRange(textOffset, payload.size)
            when {
                isLyricsFrame -> if (out.embeddedLyrics == null) {
                    out.embeddedLyrics = decodeId3UsltFrame(textPayload, decoding)
                }
                isUfidFrame -> applyId3UfidFrame(textPayload, out)
                else -> applyId3TextFrame(frameId, textPayload, out, decoding)
            }
        }
    }

    private data class ExtractedArtwork(
        val bytes: ByteArray,
        val isFrontCover: Boolean,
    )

    private fun parseId3ChunkArtwork(
        source: ByteSource,
        chunkSize: Long,
    ): ExtractedArtwork? {
        if (chunkSize < 10L) return null
        val header = ByteArray(10)
        if (!source.readExact(header)) return null
        if (header[0] != 'I'.code.toByte() ||
            header[1] != 'D'.code.toByte() ||
            header[2] != '3'.code.toByte()
        ) {
            return null
        }

        val majorVersion = header[3].toInt() and 0xFF
        if (majorVersion !in 2..4) return null
        val flags = header[5].toInt() and 0xFF
        val unsyncGlobal = (flags and 0x80) != 0
        val hasExtendedHeader = (flags and 0x40) != 0
        if (majorVersion == 2 && hasExtendedHeader) return null

        val declaredTagSize = readSynchsafe32(header, 6)
        val maxAvailable = chunkSize - 10L
        val bodyLimit = when {
            declaredTagSize == 0L -> return null
            declaredTagSize <= maxAvailable -> declaredTagSize
            else -> maxAvailable
        }

        if (unsyncGlobal && majorVersion <= 3) {
            if (bodyLimit > MAX_ARTWORK_FRAME_BYTES) return null
            val rawBody = ByteArray(bodyLimit.toInt())
            if (!source.readExact(rawBody)) return null
            val deUnsynced = deUnsync(rawBody)
            return ByteArraySeekableChannel(deUnsynced).use { memChannel ->
                parseId3FramesArtwork(
                    source = ChannelByteSource(memChannel),
                    majorVersion = majorVersion,
                    bodyLimit = deUnsynced.size.toLong(),
                    hasExtendedHeader = hasExtendedHeader,
                    unsyncGlobal = false,
                )
            }
        }

        return parseId3FramesArtwork(
            source = source,
            majorVersion = majorVersion,
            bodyLimit = bodyLimit,
            hasExtendedHeader = hasExtendedHeader,
            unsyncGlobal = unsyncGlobal,
        )
    }

    private fun parseId3FramesArtwork(
        source: ByteSource,
        majorVersion: Int,
        bodyLimit: Long,
        hasExtendedHeader: Boolean,
        unsyncGlobal: Boolean,
    ): ExtractedArtwork? {
        val bodyStart = source.position
        val bodyEnd = bodyStart + bodyLimit

        if (hasExtendedHeader && majorVersion >= 3) {
            if (bodyEnd - source.position < 4L) return null
            val extSizeBuf = ByteArray(4)
            if (!source.readExact(extSizeBuf)) return null
            val skipExt = if (majorVersion == 4) {
                val totalExt = readSynchsafe32(extSizeBuf, 0)
                if (totalExt < 4L) return null
                totalExt - 4L
            } else {
                readUInt32BE(extSizeBuf, 0)
            }
            if (skipExt < 0L || skipExt > bodyEnd - source.position) return null
            if (!source.skipBytes(skipExt)) return null
        }

        val frameHeaderSize = if (majorVersion == 2) 6 else 10
        val frameHeader = ByteArray(frameHeaderSize)
        var framesRead = 0
        var fallback: ExtractedArtwork? = null

        while (framesRead < MAX_ID3_FRAMES && bodyEnd - source.position >= frameHeaderSize) {
            if (!source.readExact(frameHeader)) break
            if (frameHeader[0] == 0.toByte()) break

            val idLen = if (majorVersion == 2) 3 else 4
            if (!isValidFrameId(frameHeader, idLen)) break
            val frameId = ascii(frameHeader, 0, idLen)

            val remaining = bodyEnd - source.position
            val frameSize: Long
            val frameFlags: Int
            if (majorVersion == 2) {
                frameSize = readUInt24BE(frameHeader, 3)
                frameFlags = 0
            } else if (majorVersion == 3) {
                frameSize = readUInt32BE(frameHeader, 4)
                frameFlags = readUInt16BE(frameHeader, 8)
            } else {
                frameSize = resolveId3v24FrameSize(source, frameHeader, remaining)
                frameFlags = readUInt16BE(frameHeader, 8)
            }

            if (frameSize <= 0L || frameSize > remaining) break
            framesRead++

            val isPictureFrame = (majorVersion == 2 && frameId == "PIC") || (majorVersion >= 3 && frameId == "APIC")
            val isCompressed = if (majorVersion == 4) (frameFlags and 0x0008) != 0 else (frameFlags and 0x0080) != 0
            val isEncrypted = if (majorVersion == 4) (frameFlags and 0x0004) != 0 else (frameFlags and 0x0040) != 0
            if (!isPictureFrame || isCompressed || isEncrypted || frameSize < 5L || frameSize > MAX_ARTWORK_FRAME_BYTES) {
                if (!source.skipBytes(frameSize)) break
                continue
            }

            val rawFrame = ByteArray(frameSize.toInt())
            if (!source.readExact(rawFrame)) break
            val frameUnsync = majorVersion == 4 && (unsyncGlobal || (frameFlags and 0x0002) != 0)
            val hasDataLengthIndicator = majorVersion == 4 && (frameFlags and 0x0001) != 0
            val grouped = when (majorVersion) {
                3 -> (frameFlags and 0x0020) != 0
                4 -> (frameFlags and 0x0040) != 0
                else -> false
            }
            val payload = if (frameUnsync) deUnsync(rawFrame) else rawFrame
            val payloadOffset = (if (grouped) 1 else 0) + (if (hasDataLengthIndicator) 4 else 0)
            val parsed = extractPictureFromPayload(payload, payloadOffset, isV22 = majorVersion == 2)
            if (parsed != null) {
                if (parsed.isFrontCover) return parsed
                if (fallback == null) fallback = parsed
            }
        }
        return fallback
    }

    private fun isEmbeddedPictureHeader(bytes: ByteArray, offset: Int, isV22: Boolean): Boolean {
        if (offset >= bytes.size) return false
        val encoding = bytes[offset].toInt() and 0xFF
        if (encoding !in 0..3) return false
        return if (isV22) {
            if (offset + 5 > bytes.size) return false
            val fmt = ascii(bytes, offset + 1, 3)
            fmt != "-->"
        } else {
            var mimeEnd = offset + 1
            while (mimeEnd < bytes.size && bytes[mimeEnd] != 0.toByte()) {
                mimeEnd++
            }
            if (mimeEnd >= bytes.size) return true
            val mime = ascii(bytes, offset + 1, mimeEnd - (offset + 1)).trim()
            mime != "-->"
        }
    }

    private fun extractPictureFromPayload(
        payload: ByteArray,
        offset: Int,
        isV22: Boolean,
    ): ExtractedArtwork? {
        if (offset + 5 > payload.size) return null
        val encoding = payload[offset].toInt() and 0xFF
        val picTypeIndex: Int
        if (isV22) {
            val fmt = ascii(payload, offset + 1, 3)
            if (fmt == "-->") return null
            picTypeIndex = offset + 4
        } else {
            var mimeEnd = offset + 1
            while (mimeEnd < payload.size && payload[mimeEnd] != 0.toByte()) {
                mimeEnd++
            }
            if (mimeEnd + 2 >= payload.size) return null
            val mime = ascii(payload, offset + 1, mimeEnd - (offset + 1)).trim()
            if (mime == "-->") return null
            picTypeIndex = mimeEnd + 1
        }
        if (picTypeIndex >= payload.size) return null
        val picType = payload[picTypeIndex].toInt() and 0xFF
        val descStart = picTypeIndex + 1
        val imageStart = findTerminatedStringEnd(payload, descStart, encoding) ?: return null
        val imageSize = payload.size - imageStart
        if (imageSize < 8) return null
        return ExtractedArtwork(
            bytes = payload.copyOfRange(imageStart, payload.size),
            isFrontCover = picType == 3,
        )
    }

    private fun findTerminatedStringEnd(bytes: ByteArray, start: Int, encoding: Int): Int? {
        if (start >= bytes.size) return null
        return if (encoding == 1 || encoding == 2) {
            var i = start
            while (i + 1 < bytes.size) {
                if (bytes[i] == 0.toByte() && bytes[i + 1] == 0.toByte()) {
                    return i + 2
                }
                i += 2
            }
            null
        } else {
            var i = start
            while (i < bytes.size) {
                if (bytes[i] == 0.toByte()) {
                    return i + 1
                }
                i++
            }
            null
        }
    }

    private fun decodeId3UsltFrame(payload: ByteArray, decoding: LegacyTextDecoding): String? {
        if (payload.size < 5) return null
        val encoding = payload[0].toInt() and 0xFF
        // Bytes 1..3 are the ISO-639-2 language code; descriptor starts at byte 4.
        val lyricsStart = findTerminatedStringEnd(payload, 4, encoding) ?: return null
        if (lyricsStart >= payload.size) return null
        val decoded = when (encoding) {
            0 -> decoding.decode(payload.copyOfRange(lyricsStart, payload.size))
            1 -> decodeUtf16WithBomSegments(payload, lyricsStart, payload.size)
                .joinToString("\n")
            2 -> {
                val usableLen = ((payload.size - lyricsStart) / 2) * 2
                if (usableLen > 0) String(payload, lyricsStart, usableLen, Charsets.UTF_16BE) else ""
            }
            3 -> decoding.declaredUtf8(payload.copyOfRange(lyricsStart, payload.size))
            else -> return null
        }
        val cleaned = decoded
            .replace("\u0000", "")
            .replace("\uFEFF", "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }

    private fun resolveId3v24FrameSize(
        source: ByteSource,
        frameHeader: ByteArray,
        remaining: Long,
    ): Long {
        val hasHighBit = (frameHeader[4].toInt() and 0x80) != 0 ||
            (frameHeader[5].toInt() and 0x80) != 0 ||
            (frameHeader[6].toInt() and 0x80) != 0 ||
            (frameHeader[7].toInt() and 0x80) != 0
        val plain = readUInt32BE(frameHeader, 4)
        if (hasHighBit) return plain

        val synch = readSynchsafe32(frameHeader, 4)
        if (synch == plain || !source.canSeek) return synch

        // Some taggers write non-synchsafe sizes in ID3v2.4 even when bit 7 happens to be 0.
        val origin = source.position
        val synchLooksValid = synch <= remaining && looksLikeNextFrameOrEnd(source, origin + synch, remaining - synch)
        if (synchLooksValid) {
            source.seekTo(origin)
            return synch
        }
        val plainLooksValid = plain <= remaining && looksLikeNextFrameOrEnd(source, origin + plain, remaining - plain)
        source.seekTo(origin)
        return if (plainLooksValid) plain else synch
    }

    private fun looksLikeNextFrameOrEnd(
        source: ByteSource,
        targetPos: Long,
        bytesLeftAfterTarget: Long,
    ): Boolean {
        if (bytesLeftAfterTarget == 0L) return true
        if (bytesLeftAfterTarget < 4L) return false
        if (!source.seekTo(targetPos)) return false
        val peek = ByteArray(4)
        if (!source.readExact(peek)) return false
        val allZero = peek[0] == 0.toByte() && peek[1] == 0.toByte() && peek[2] == 0.toByte() && peek[3] == 0.toByte()
        return allZero || isValidFrameId(peek, 4)
    }

    private fun isSupportedId3TextFrame(majorVersion: Int, frameId: String): Boolean =
        if (majorVersion == 2) {
            frameId in ID3_V22_TEXT_FRAMES
        } else {
            frameId in ID3_V23_V24_TEXT_FRAMES
        }

    private fun applyId3TextFrame(
        frameId: String,
        payload: ByteArray,
        out: TagAccumulator,
        decoding: LegacyTextDecoding,
    ) {
        if (frameId == "TXXX" || frameId == "TXX") {
            val (description, value) = decodeId3TxxxFrame(payload, decoding) ?: return
            when (description.uppercase().replace(" ", "").replace("_", "").replace("-", "")) {
                "ALBUMARTIST" -> if (out.userAlbumArtist == null) out.userAlbumArtist = value
                "COMPOSER" -> if (out.composer == null) out.composer = value
                "COPYRIGHT", "COPYRIGHTMESSAGE", "PHONOGRAPHICCOPYRIGHT", "PLINE" ->
                    if (out.userCopyright == null) out.userCopyright = value
                "REPLAYGAINTRACKGAIN" -> if (out.replayGainTrackGainDb == null) {
                    out.replayGainTrackGainDb = LocalAudioTagParser.parseReplayGainDb(value)
                }
                "REPLAYGAINTRACKPEAK" -> if (out.replayGainTrackPeak == null) {
                    out.replayGainTrackPeak = LocalAudioTagParser.parseReplayGainPeak(value)
                }
                "REPLAYGAINALBUMGAIN" -> if (out.replayGainAlbumGainDb == null) {
                    out.replayGainAlbumGainDb = LocalAudioTagParser.parseReplayGainDb(value)
                }
                "REPLAYGAINALBUMPEAK" -> if (out.replayGainAlbumPeak == null) {
                    out.replayGainAlbumPeak = LocalAudioTagParser.parseReplayGainPeak(value)
                }
                "LABEL", "RECORDLABEL", "PUBLISHER", "ORGANIZATION" ->
                    if (out.recordLabel == null) out.recordLabel = value
                "CATALOGNUMBER", "CATALOG", "CATALOG#", "CATALOGNO", "LABELNO" ->
                    if (out.catalogNumber == null) out.catalogNumber = value
                "RELEASEVERSION", "EDITION", "VERSION", "ALBUMVERSION", "RELEASESUBTITLE" ->
                    if (out.releaseVersion == null) out.releaseVersion = value
                "ORIGINALDATE", "ORIGINALRELEASEDATE", "ORIGINALYEAR" ->
                    if (out.originalReleaseDate == null) out.originalReleaseDate = value
                "MUSICBRAINZALBUMID" -> if (out.albumMusicBrainzId == null) out.albumMusicBrainzId = value
                "MUSICBRAINZRELEASETRACKID", "MUSICBRAINZTRACKID" ->
                    if (out.trackMusicBrainzId == null) out.trackMusicBrainzId = value
                "DR", "DYNAMICRANGE", "ALBUMDYNAMICRANGE" ->
                    if (out.dynamicRangeDr == null) out.dynamicRangeDr = LocalAudioTagParser.parseDynamicRangeDr(value)
                "BPM", "TBPM", "TMPO", "TEMPO" ->
                    if (out.bpm == null) out.bpm = LocalAudioTagParser.parseBpm(value)
            }
            return
        }

        val text = decodeId3TextFrame(payload, decoding) ?: return
        when (frameId) {
            "TIT2", "TT2" -> if (out.title == null) out.title = text
            "TALB", "TAL" -> if (out.album == null) out.album = text
            "TPE1", "TP1" -> if (out.artist == null) out.artist = text
            "TPE2", "TP2" -> if (out.albumArtist == null) out.albumArtist = text
            "TCOM", "TCM" -> out.composer = text
            "TCOP", "TCR" -> if (out.copyright == null) out.copyright = text
            "TPUB", "TPB" -> if (out.recordLabel == null) out.recordLabel = text
            "TDOR", "TORY", "TOR" -> if (out.originalReleaseDate == null) out.originalReleaseDate = text
            "TCON", "TCO" -> if (out.genre == null) out.genre = normalizeGenre(text)
            "TYER", "TDRC", "TDAT", "TYE", "TDA" -> {
                if (out.year == null) {
                    out.year = LocalAudioTagParser.parseYear(text)
                }
            }
            "TRCK", "TRK" -> {
                if (out.trackNumber == null) {
                    out.trackNumber = LocalAudioTagParser.parseIndexNumber(text)
                }
            }
            "TPOS", "TPA" -> {
                if (out.discNumber == null) {
                    out.discNumber = LocalAudioTagParser.parseIndexNumber(text)
                }
            }
            "TBPM", "TBP" -> {
                if (out.bpm == null) {
                    out.bpm = LocalAudioTagParser.parseBpm(text)
                }
            }
        }
    }

    private fun decodeId3TxxxFrame(payload: ByteArray, decoding: LegacyTextDecoding): Pair<String, String>? {
        if (payload.size < 2) return null
        val encoding = payload[0].toInt() and 0xFF
        val segments = decodeId3Segments(encoding, payload, 1, payload.size, decoding)
        if (segments.size < 2) return null
        val desc = sanitizeDecodedTag(segments[0]) ?: return null
        val value = segments.drop(1).mapNotNull(::sanitizeDecodedTag)
            .joinToString(" / ").takeIf { it.isNotEmpty() } ?: return null
        return desc to value
    }

    private fun decodeId3TextFrame(payload: ByteArray, decoding: LegacyTextDecoding): String? {
        if (payload.size < 2) return null
        val encoding = payload[0].toInt() and 0xFF
        val segments = decodeId3Segments(encoding, payload, 1, payload.size, decoding)
            .mapNotNull(::sanitizeDecodedTag)
        if (segments.isEmpty()) return null
        return segments.joinToString(" / ")
    }

    private fun decodeId3Segments(
        encoding: Int,
        bytes: ByteArray,
        start: Int,
        end: Int,
        decoding: LegacyTextDecoding,
    ): List<String> {
        if (start >= end) return emptyList()
        return when (encoding) {
            0 -> splitSingleByteNul(bytes, start, end).map(decoding::decode)
            1 -> decodeUtf16WithBomSegments(bytes, start, end)
            2 -> splitDoubleByteNul(bytes, start, end).map { String(it, Charsets.UTF_16BE) }
            3 -> splitSingleByteNul(bytes, start, end).map(decoding::declaredUtf8)
            else -> emptyList()
        }
    }

    private fun decodeUtf16WithBomSegments(
        bytes: ByteArray,
        start: Int,
        end: Int,
    ): List<String> {
        val rawSegments = splitDoubleByteNul(bytes, start, end)
        var currentCharset = Charsets.UTF_16LE
        val result = ArrayList<String>(rawSegments.size)
        for (seg in rawSegments) {
            if (seg.isEmpty()) {
                result += ""
                continue
            }
            var offset = 0
            if (seg.size >= 2) {
                val b0 = seg[0].toInt() and 0xFF
                val b1 = seg[1].toInt() and 0xFF
                if (b0 == 0xFF && b1 == 0xFE) {
                    currentCharset = Charsets.UTF_16LE
                    offset = 2
                } else if (b0 == 0xFE && b1 == 0xFF) {
                    currentCharset = Charsets.UTF_16BE
                    offset = 2
                }
            }
            val usableLen = ((seg.size - offset) / 2) * 2
            if (usableLen > 0) {
                result += String(seg, offset, usableLen, currentCharset)
            } else {
                result += ""
            }
        }
        return result
    }

    private fun splitSingleByteNul(bytes: ByteArray, start: Int, end: Int): List<ByteArray> {
        val result = ArrayList<ByteArray>(2)
        var segStart = start
        var i = start
        while (i < end) {
            if (bytes[i] == 0.toByte()) {
                result += bytes.copyOfRange(segStart, i)
                segStart = i + 1
            }
            i++
        }
        if (segStart <= end) {
            result += bytes.copyOfRange(segStart, end)
        }
        return result
    }

    private fun splitDoubleByteNul(bytes: ByteArray, start: Int, end: Int): List<ByteArray> {
        val evenEnd = start + ((end - start) / 2) * 2
        val result = ArrayList<ByteArray>(2)
        var segStart = start
        var i = start
        while (i + 1 < evenEnd) {
            if (bytes[i] == 0.toByte() && bytes[i + 1] == 0.toByte()) {
                result += bytes.copyOfRange(segStart, i)
                segStart = i + 2
            }
            i += 2
        }
        if (segStart <= evenEnd) {
            result += bytes.copyOfRange(segStart, evenEnd)
        }
        return result
    }

    private fun parseListInfoChunk(
        source: ByteSource,
        payloadSize: Long,
        out: TagAccumulator,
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
            if (!isWanted || subSize == 0L || subSize > MAX_TEXT_FRAME_BYTES) {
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
                        "IGNR" -> if (out.genre == null) out.genre = normalizeGenre(text)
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

    private fun normalizeGenre(raw: String): String {
        val match = GENRE_PREFIX_REGEX.matchEntire(raw.trim())
        val extracted = match?.groupValues?.getOrNull(1)?.trim()
        return extracted?.takeIf { it.isNotEmpty() } ?: raw
    }

    private fun deUnsync(bytes: ByteArray): ByteArray {
        val out = ByteArray(bytes.size)
        var writeIdx = 0
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i]
            out[writeIdx++] = b
            if (b == 0xFF.toByte() && i + 1 < bytes.size && bytes[i + 1] == 0x00.toByte()) {
                i += 2
            } else {
                i++
            }
        }
        return if (writeIdx == bytes.size) out else out.copyOf(writeIdx)
    }

    private fun isValidFrameId(bytes: ByteArray, length: Int): Boolean {
        for (i in 0 until length) {
            val c = bytes[i].toInt() and 0xFF
            val isUpper = c in 'A'.code..'Z'.code
            val isDigit = c in '0'.code..'9'.code
            if (!isUpper && !isDigit) return false
        }
        return true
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

    private fun readUInt16BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or
            (bytes[offset + 1].toInt() and 0xFF)

    private fun readUInt24BE(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 2].toLong() and 0xFFL)

    private fun readUInt32BE(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)

    private fun readSynchsafe32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0x7FL) shl 21) or
            ((bytes[offset + 1].toLong() and 0x7FL) shl 14) or
            ((bytes[offset + 2].toLong() and 0x7FL) shl 7) or
            (bytes[offset + 3].toLong() and 0x7FL)

    private class TagAccumulator {
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var albumArtist: String? = null
        var userAlbumArtist: String? = null
        var composer: String? = null
        var genre: String? = null
        var year: Int? = null
        var trackNumber: Int? = null
        var discNumber: Int? = null
        var hasEmbeddedArtwork: Boolean = false
        var embeddedLyrics: String? = null
        var copyright: String? = null
        var userCopyright: String? = null
        var replayGainTrackGainDb: Double? = null
        var replayGainTrackPeak: Double? = null
        var replayGainAlbumGainDb: Double? = null
        var replayGainAlbumPeak: Double? = null
        var recordLabel: String? = null
        var catalogNumber: String? = null
        var releaseVersion: String? = null
        var originalReleaseDate: String? = null
        var trackMusicBrainzId: String? = null
        var albumMusicBrainzId: String? = null
        var dynamicRangeDr: Int? = null
        var bpm: Int? = null
    }

    private fun applyId3UfidFrame(payload: ByteArray, out: TagAccumulator) {
        val nulIdx = payload.indexOf(0.toByte())
        if (nulIdx <= 0 || nulIdx + 1 >= payload.size) return
        val owner = ascii(payload, 0, nulIdx).trim().lowercase()
        if ("musicbrainz" !in owner) return
        val id = LocalAudioTagParser.sanitizeTagText(
            String(payload, nulIdx + 1, payload.size - (nulIdx + 1), Charsets.ISO_8859_1),
        ) ?: return
        if (out.trackMusicBrainzId == null) {
            out.trackMusicBrainzId = id
        }
    }

    private interface ByteSource {
        val position: Long
        val canSeek: Boolean
        fun readExact(dst: ByteArray, offset: Int = 0, length: Int = dst.size): Boolean
        fun skipBytes(count: Long): Boolean
        fun seekTo(pos: Long): Boolean
    }

    private class ChannelByteSource(
        private val channel: SeekableByteChannel,
        private val totalSize: Long = channel.size(),
    ) : ByteSource {
        override var position: Long = channel.position()
            private set
        override val canSeek: Boolean = true

        override fun readExact(dst: ByteArray, offset: Int, length: Int): Boolean {
            if (length == 0) return true
            if (length < 0 || length.toLong() > totalSize - position) return false
            val buf = ByteBuffer.wrap(dst, offset, length)
            while (buf.hasRemaining()) {
                val read = channel.read(buf)
                if (read <= 0) return false
            }
            position += length.toLong()
            return true
        }

        override fun skipBytes(count: Long): Boolean {
            if (count == 0L) return true
            if (count < 0L || count > totalSize - position) return false
            val target = position + count
            channel.position(target)
            position = target
            return true
        }

        override fun seekTo(pos: Long): Boolean {
            if (pos < 0L || pos > totalSize) return false
            channel.position(pos)
            position = pos
            return true
        }
    }

    private class StreamByteSource(
        private val input: InputStream,
    ) : ByteSource {
        private val scratch = ByteArray(8_192)
        override var position: Long = 0L
            private set
        override val canSeek: Boolean = false

        override fun readExact(dst: ByteArray, offset: Int, length: Int): Boolean {
            if (length == 0) return true
            if (length < 0 || length > MAX_STREAM_BYTES - position) return false
            var remaining = length
            var curOffset = offset
            while (remaining > 0) {
                val read = input.read(dst, curOffset, remaining)
                if (read <= 0) return false
                curOffset += read
                remaining -= read
                position += read.toLong()
            }
            return true
        }

        override fun skipBytes(count: Long): Boolean {
            if (count == 0L) return true
            if (count < 0L || count > MAX_STREAM_BYTES - position) return false
            var remaining = count
            while (remaining > 0L) {
                // Pipes have no native seek. Discard in bounded blocks without relying on skip().
                val toRead = minOf(remaining, scratch.size.toLong()).toInt()
                val read = input.read(scratch, 0, toRead)
                if (read <= 0) return false
                remaining -= read.toLong()
                position += read.toLong()
            }
            return true
        }

        override fun seekTo(pos: Long): Boolean = false
    }

    private class ByteArraySeekableChannel(
        private val data: ByteArray,
    ) : SeekableByteChannel {
        private var open = true
        private var pos = 0

        override fun isOpen(): Boolean = open

        override fun close() {
            open = false
        }

        override fun read(dst: ByteBuffer): Int {
            if (pos >= data.size) return -1
            val toRead = minOf(dst.remaining(), data.size - pos)
            dst.put(data, pos, toRead)
            pos += toRead
            return toRead
        }

        override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException("Read-only channel")

        override fun position(): Long = pos.toLong()

        override fun position(newPosition: Long): SeekableByteChannel {
            require(newPosition in 0L..data.size.toLong()) { "Position out of bounds: $newPosition" }
            pos = newPosition.toInt()
            return this
        }

        override fun size(): Long = data.size.toLong()

        override fun truncate(size: Long): SeekableByteChannel =
            throw UnsupportedOperationException("Read-only channel")
    }

    private val ID3_V23_V24_TEXT_FRAMES: Set<String> = setOf(
        "TIT2",
        "TALB",
        "TPE1",
        "TPE2",
        "TCON",
        "TYER",
        "TDRC",
        "TDAT",
        "TRCK",
        "TPOS",
        "TCOM",
        "TCOP",
        "TPUB",
        "TDOR",
        "TORY",
        "TBPM",
        "TXXX",
    )

    private val ID3_V22_TEXT_FRAMES: Set<String> = setOf(
        "TT2",
        "TAL",
        "TP1",
        "TP2",
        "TCO",
        "TYE",
        "TDA",
        "TRK",
        "TPA",
        "TCM",
        "TCR",
        "TPB",
        "TOR",
        "TBP",
        "TXX",
    )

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
