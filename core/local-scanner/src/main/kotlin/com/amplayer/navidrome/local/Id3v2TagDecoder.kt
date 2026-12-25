package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.mediacontainer.EmbeddedImageSignatureValidator
import java.io.InputStream
import java.nio.channels.SeekableByteChannel

internal interface Id3v2ByteSource {
    val position: Long
    val canSeek: Boolean
    fun readExact(dst: ByteArray, offset: Int = 0, length: Int = dst.size): Boolean
    fun skipBytes(count: Long): Boolean
    fun seekTo(pos: Long): Boolean
}

internal class Id3v2TagAccumulator {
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
    var hasSyncedLyrics: Boolean = false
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

    fun toLocalLegacyTags(): LocalLegacyTags = LocalLegacyTags(
        title = title,
        artist = artist,
        album = album,
        albumArtist = albumArtist ?: userAlbumArtist,
        genre = genre,
        year = year,
        trackNumber = trackNumber,
        discNumber = discNumber,
        composer = composer,
        embeddedLyrics = embeddedLyrics,
        copyright = copyright ?: userCopyright,
        hasEmbeddedArtwork = hasEmbeddedArtwork,
        replayGainTrackGainDb = replayGainTrackGainDb,
        replayGainTrackPeak = replayGainTrackPeak,
        replayGainAlbumGainDb = replayGainAlbumGainDb,
        replayGainAlbumPeak = replayGainAlbumPeak,
        recordLabel = recordLabel,
        catalogNumber = catalogNumber,
        releaseVersion = releaseVersion,
        originalReleaseDate = originalReleaseDate,
        trackMusicBrainzId = trackMusicBrainzId,
        albumMusicBrainzId = albumMusicBrainzId,
        dynamicRangeDr = dynamicRangeDr,
        dynamicRangeSource = if (dynamicRangeDr != null) "TAG" else null,
        bpm = bpm,
    )
}

internal data class Id3v2ExtractedArtwork(
    val bytes: ByteArray,
    val isFrontCover: Boolean,
)

/**
 * Shared, bounds-checked ID3v2.2 / ID3v2.3 / ID3v2.4 tag & artwork decoder reused by
 * [WavRiffTagReader], [LocalHiFiTagReader], and [LocalLegacyTagReader].
 */
internal object Id3v2TagDecoder {
    const val MAX_STREAM_BYTES = 2L * 1024 * 1024
    const val MAX_TEXT_FRAME_BYTES = 64 * 1024

    private const val MAX_ID3_FRAMES = 512
    private const val MAX_LYRICS_FRAME_BYTES = 256 * 1024
    private const val MAX_ARTWORK_FRAME_BYTES = 16 * 1024 * 1024
    private val GENRE_PREFIX_REGEX = Regex("^\\(\\d+\\)(.+)$")
    private val EMPTY_TAGS = LocalLegacyTags()

    fun readLeadingId3(
        channel: SeekableByteChannel,
        end: Long,
        decoding: LegacyTextDecoding,
    ): LocalLegacyTags = readLeadingId3(Id3v2ChannelByteSource(channel, end), end - channel.position(), decoding)

    fun readLeadingId3(stream: InputStream, decoding: LegacyTextDecoding): LocalLegacyTags =
        readLeadingId3(Id3v2StreamByteSource(stream), MAX_STREAM_BYTES, decoding)

    fun decodeBytes(
        bytes: ByteArray,
        tagEncoding: String = "AUTO",
        allowTruncated: Boolean = true,
    ): LocalLegacyTags? = runCatching {
        val tags = Id3v2TagAccumulator()
        Id3v2ByteArraySeekableChannel(bytes).use { channel ->
            parseChunk(
                source = Id3v2ChannelByteSource(channel),
                chunkSize = bytes.size.toLong(),
                out = tags,
                decoding = LocalTextDecoder.decoding(tagEncoding),
                rawId3 = true,
                allowTruncated = allowTruncated,
            )
        }
        tags.toLocalLegacyTags().takeUnless { it == EMPTY_TAGS }
    }.getOrNull()

    fun decodeSlice(
        channel: SeekableByteChannel,
        startOffset: Long,
        length: Long,
        tagEncoding: String = "AUTO",
    ): LocalLegacyTags? = runCatching {
        val size = channel.size()
        if (startOffset !in 0L..size || length < -1L || length > size - startOffset) return null
        val end = if (length == -1L) size else startOffset + length
        val originalPosition = channel.position()
        val decoding = LocalTextDecoder.decoding(tagEncoding)
        try {
            channel.position(startOffset)
            val tags = Id3v2TagAccumulator()
            parseChunk(
                source = Id3v2ChannelByteSource(channel, end),
                chunkSize = end - startOffset,
                out = tags,
                decoding = decoding,
                rawId3 = true,
                allowTruncated = true,
            )
            tags.toLocalLegacyTags().takeUnless { it == EMPTY_TAGS }
        } finally {
            channel.position(originalPosition)
        }
    }.getOrNull()

    fun readDeclaredId3TotalSize(header: ByteArray): Long {
        if (header.size < 10) return 0L
        if (header[0] != 'I'.code.toByte() ||
            header[1] != 'D'.code.toByte() ||
            header[2] != '3'.code.toByte()
        ) {
            return 0L
        }
        return 10L + readSynchsafe32(header, 6)
    }

    fun readSynchsafe32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0x7FL) shl 21) or
            ((bytes[offset + 1].toLong() and 0x7FL) shl 14) or
            ((bytes[offset + 2].toLong() and 0x7FL) shl 7) or
            (bytes[offset + 3].toLong() and 0x7FL)

    fun normalizeGenre(raw: String): String {
        val match = GENRE_PREFIX_REGEX.matchEntire(raw.trim())
        val extracted = match?.groupValues?.getOrNull(1)?.trim()
        return extracted?.takeIf { it.isNotEmpty() } ?: raw
    }

    private fun readLeadingId3(
        source: Id3v2ByteSource,
        size: Long,
        decoding: LegacyTextDecoding,
    ): LocalLegacyTags {
        val tags = Id3v2TagAccumulator()
        parseChunk(source, size, tags, decoding, rawId3 = true)
        return tags.toLocalLegacyTags()
    }

    fun parseChunk(
        source: Id3v2ByteSource,
        chunkSize: Long,
        out: Id3v2TagAccumulator,
        decoding: LegacyTextDecoding,
        rawId3: Boolean = false,
        allowTruncated: Boolean = !source.canSeek,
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
            rawId3 && !allowTruncated -> return
            else -> maxAvailable
        }

        // ID3v2.2 / v2.3 global unsynchronisation spans frame headers and bodies alike.
        if (unsyncGlobal && majorVersion <= 3) {
            if (rawId3 && !allowTruncated && declaredTagSize > bodyLimit) return
            if (bodyLimit > Id3v2TagDecoderSupport.MAX_STREAMING_UNSYNC_TAG_BYTES) return
            parseFrames(
                source = DeUnsyncId3v2ByteSource(source, bodyLimit),
                majorVersion = majorVersion,
                bodyLimit = bodyLimit,
                hasExtendedHeader = hasExtendedHeader,
                unsyncGlobal = false,
                out = out,
                decoding = decoding,
            )
            return
        }

        parseFrames(
            source = source,
            majorVersion = majorVersion,
            bodyLimit = bodyLimit,
            hasExtendedHeader = hasExtendedHeader,
            unsyncGlobal = unsyncGlobal,
            out = out,
            decoding = decoding,
        )
    }

    private fun parseFrames(
        source: Id3v2ByteSource,
        majorVersion: Int,
        bodyLimit: Long,
        hasExtendedHeader: Boolean,
        unsyncGlobal: Boolean,
        out: Id3v2TagAccumulator,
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
                val ok = if (!isCompressed && !isEncrypted) {
                    Id3v2TagDecoderSupport.inspectAndSkipPictureFrame(
                        source = source,
                        frameSize = frameSize,
                        grouped = grouped,
                        hasDataLengthIndicator = hasDataLengthIndicator,
                        isV22 = majorVersion == 2,
                        frameUnsync = frameUnsync,
                        out = out,
                        deUnsync = ::deUnsync,
                    )
                } else {
                    source.skipBytes(frameSize)
                }
                if (!ok) break
                continue
            }

            val isUsltFrame = (majorVersion == 2 && frameId == "ULT") || (majorVersion >= 3 && frameId == "USLT")
            val isSyltFrame = (majorVersion == 2 && frameId == "SLT") || (majorVersion >= 3 && frameId == "SYLT")
            val isLyricsFrame = isUsltFrame || isSyltFrame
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
                isSyltFrame -> if (!out.hasSyncedLyrics) {
                    Id3v2TagDecoderSupport.decodeId3SyltFrame(textPayload, decoding, ::decodeUtf16WithBomSegments)?.let {
                        out.embeddedLyrics = it
                        out.hasSyncedLyrics = true
                    }
                }
                isUsltFrame -> if (out.embeddedLyrics == null) {
                    out.embeddedLyrics = decodeId3UsltFrame(textPayload, decoding)
                }
                isUfidFrame -> applyId3UfidFrame(textPayload, out)
                else -> applyId3TextFrame(frameId, textPayload, out, decoding)
            }
        }
    }

    fun parseChunkArtwork(
        source: Id3v2ByteSource,
        chunkSize: Long,
    ): Id3v2ExtractedArtwork? {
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
            return Id3v2ByteArraySeekableChannel(deUnsynced).use { memChannel ->
                parseFramesArtwork(
                    source = Id3v2ChannelByteSource(memChannel),
                    majorVersion = majorVersion,
                    bodyLimit = deUnsynced.size.toLong(),
                    hasExtendedHeader = hasExtendedHeader,
                    unsyncGlobal = false,
                )
            }
        }

        return parseFramesArtwork(
            source = source,
            majorVersion = majorVersion,
            bodyLimit = bodyLimit,
            hasExtendedHeader = hasExtendedHeader,
            unsyncGlobal = unsyncGlobal,
        )
    }

    private fun parseFramesArtwork(
        source: Id3v2ByteSource,
        majorVersion: Int,
        bodyLimit: Long,
        hasExtendedHeader: Boolean,
        unsyncGlobal: Boolean,
    ): Id3v2ExtractedArtwork? {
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
        var fallback: Id3v2ExtractedArtwork? = null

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

    private fun extractPictureFromPayload(
        payload: ByteArray,
        offset: Int,
        isV22: Boolean,
    ): Id3v2ExtractedArtwork? {
        if (offset + 5 > payload.size) return null
        val encoding = payload[offset].toInt() and 0xFF
        if (encoding !in 0..3) return null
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
        if (imageSize < 8 || !EmbeddedImageSignatureValidator.isValidImagePayload(payload, imageStart, imageSize)) {
            return null
        }
        return Id3v2ExtractedArtwork(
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
        source: Id3v2ByteSource,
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
        source: Id3v2ByteSource,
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
        out: Id3v2TagAccumulator,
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
                "SYNCEDLYRICS", "SYLT" -> if (!out.hasSyncedLyrics) {
                    out.embeddedLyrics = value
                    out.hasSyncedLyrics = true
                }
                "LYRICS", "UNSYNCEDLYRICS", "USLT" -> if (out.embeddedLyrics == null) {
                    out.embeddedLyrics = value
                }
            }
            return
        }

        val text = decodeId3TextFrame(payload, decoding) ?: return
        when (frameId) {
            "TIT2", "TT2" -> if (out.title == null) out.title = text
            "TALB", "TAL" -> if (out.album == null) out.album = text
            "TPE1", "TP1" -> out.artist = Id3v2TagDecoderSupport.mergeMultiTagValue(out.artist, text)
            "TPE2", "TP2" -> out.albumArtist = Id3v2TagDecoderSupport.mergeMultiTagValue(out.albumArtist, text)
            "TCOM", "TCM" -> out.composer = Id3v2TagDecoderSupport.mergeMultiTagValue(out.composer, text)
            "TCOP", "TCR" -> if (out.copyright == null) out.copyright = text
            "TPUB", "TPB" -> if (out.recordLabel == null) out.recordLabel = text
            "TDOR", "TORY", "TOR" -> if (out.originalReleaseDate == null) out.originalReleaseDate = text
            "TCON", "TCO" -> out.genre = Id3v2TagDecoderSupport.mergeMultiTagValue(out.genre, normalizeGenre(text))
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

    private fun applyId3UfidFrame(payload: ByteArray, out: Id3v2TagAccumulator) {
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
}
