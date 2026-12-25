package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.mediacontainer.DsdAudioHeaderReader
import com.amplayer.navidrome.core.mediacontainer.DsdContainerFormat
import java.io.InputStream
import java.nio.channels.SeekableByteChannel

/**
 * Memory-safe DSD (Sony DSF & Philips DSDIFF) header + ID3v2 tag reader supporting seekable
 * channels, byte arrays, and sequential-only [InputStream] sources.
 *
 * Never buffers multi-gigabyte DSD sample payloads into RAM, and always preserves already-parsed
 * DSD header parameters (sample rate, channels, duration, bitrate) when input is sequential-only
 * or ID3 tags are absent/unreadable.
 */
internal object LocalDsdTagReader {

    private const val MAX_STREAM_AUDIO_SKIP_BYTES: Long = 4L * 1024L * 1024L
    private const val MAX_STREAM_ID3_BYTES: Long = 24L * 1024L * 1024L
    private const val MAX_DFF_CHUNKS: Int = 256
    private const val MAX_PROP_SUBCHUNKS: Int = 64

    fun readSeekable(channel: SeekableByteChannel, tagEncoding: String): LocalExtraAudioTags? {
        val dsdHeader = DsdAudioHeaderReader.read(channel, 0L, channel.size()) ?: return null
        val id3Tags = dsdHeader.id3Offset?.let { offset ->
            Id3v2TagDecoder.decodeSlice(
                channel = channel,
                startOffset = offset,
                length = dsdHeader.id3Size ?: -1L,
                tagEncoding = tagEncoding,
            )
        }
        return combineHeaderAndTags(dsdHeader, id3Tags)
    }

    fun readBytes(rawBytes: ByteArray, tagEncoding: String): LocalExtraAudioTags? {
        val dsdHeader = DsdAudioHeaderReader.read(rawBytes) ?: return null
        val id3Tags = dsdHeader.id3Offset?.let { offset ->
            if (offset in 0L until rawBytes.size.toLong()) {
                val id3Len = dsdHeader.id3Size ?: -1L
                val end = if (id3Len > 0L) {
                    minOf(rawBytes.size.toLong(), offset + id3Len).toInt()
                } else {
                    rawBytes.size
                }
                Id3v2TagDecoder.decodeBytes(
                    bytes = rawBytes.copyOfRange(offset.toInt(), end),
                    tagEncoding = tagEncoding,
                    allowTruncated = true,
                )
            } else {
                null
            }
        }
        return combineHeaderAndTags(dsdHeader, id3Tags)
    }

    /**
     * Reads a sequential-only DSD [InputStream] from offset 0 (combining [prefetchedHeader] with
     * the remaining unread bytes of [remainingStream]). Discards audio payload only when small
     * enough to fit within [MAX_STREAM_AUDIO_SKIP_BYTES], using an 8 KiB scratch buffer so DSD
     * sample data is never retained in RAM.
     */
    fun readStream(
        prefetchedHeader: ByteArray,
        remainingStream: InputStream,
        tagEncoding: String,
    ): LocalExtraAudioTags? {
        val reader = ForwardStreamReader(prefetchedHeader, remainingStream)
        val magic16 = ByteArray(16)
        if (!reader.readExact(magic16)) return null
        val magic = ascii(magic16, 0, 4)
        return when {
            magic == "DSD " -> readDsfStream(magic16, reader, tagEncoding)
            magic == "FRM8" && ascii(magic16, 12, 4) == "DSD " -> readDffStream(magic16, reader, tagEncoding)
            else -> null
        }
    }

    private fun readDsfStream(
        first16: ByteArray,
        reader: ForwardStreamReader,
        tagEncoding: String,
    ): LocalExtraAudioTags? {
        val rest12 = ByteArray(12)
        if (!reader.readExact(rest12)) return null
        val dsdChunk = first16 + rest12
        val dsdChunkSize = readInt64LE(dsdChunk, 4)
        if (dsdChunkSize < 28L || dsdChunkSize > 1024L) return null
        val totalFileSize = readInt64LE(dsdChunk, 12)
        val id3Pointer = readInt64LE(dsdChunk, 20)
        if (dsdChunkSize > 28L && !reader.discardExact(dsdChunkSize - 28L)) return null

        val fmtChunk = ByteArray(52)
        if (!reader.readExact(fmtChunk)) return null
        if (ascii(fmtChunk, 0, 4) != "fmt ") return null
        val fmtChunkSize = readInt64LE(fmtChunk, 4)
        if (fmtChunkSize < 52L) return null
        if (readUInt32LE(fmtChunk, 12) != 1L || readUInt32LE(fmtChunk, 16) != 0L) return null

        val channels = readUInt32LE(fmtChunk, 24).toInt()
        val rate = readUInt32LE(fmtChunk, 28).toInt()
        val sampleCount = readInt64LE(fmtChunk, 36).coerceAtLeast(0L)
        if (channels !in 1..32 || rate <= 0) return null

        val base = LocalExtraAudioTags(
            samplingRateHz = rate,
            bitDepth = 1,
            channelCount = channels,
            durationMs = computeDurationMs(sampleCount, rate),
            bitRateKbps = ((rate.toLong() * channels.toLong()) / 1_000L).toInt().takeIf { it > 0 },
            mimeType = "audio/dsf",
        )

        // Probe data chunk header to learn exact data end when id3Pointer == 0.
        if (fmtChunkSize > 52L && !reader.discardExact(fmtChunkSize - 52L)) return base
        val dataHdr = ByteArray(12)
        val dataEnd: Long? = if (reader.readExact(dataHdr) && ascii(dataHdr, 0, 4) == "data") {
            val dataSize = readInt64LE(dataHdr, 4)
            if (dataSize >= 12L) reader.position - 12L + dataSize else null
        } else {
            null
        }

        val targetId3Offset = when {
            id3Pointer >= reader.position -> id3Pointer
            dataEnd != null && dataEnd >= reader.position -> dataEnd
            else -> return base
        }
        val bytesToSkip = targetId3Offset - reader.position
        if (bytesToSkip < 0L || bytesToSkip > MAX_STREAM_AUDIO_SKIP_BYTES) return base
        if (!reader.discardExact(bytesToSkip)) return base

        val declaredTail = if (totalFileSize > targetId3Offset) {
            minOf(totalFileSize - targetId3Offset, MAX_STREAM_ID3_BYTES)
        } else {
            MAX_STREAM_ID3_BYTES
        }
        val id3Tags = parseForwardId3(reader, declaredTail, tagEncoding)
        return LocalHiFiTagReader.mergeWithLegacyTags(base, id3Tags)
    }

    private fun readDffStream(
        frm8Header: ByteArray,
        reader: ForwardStreamReader,
        tagEncoding: String,
    ): LocalExtraAudioTags? {
        val formDataSize = readInt64BE(frm8Header, 4)
        if (formDataSize < 4L) return null
        val formEnd = if (formDataSize <= Long.MAX_VALUE - 12L) 12L + formDataSize else Long.MAX_VALUE

        var samplingRateHz: Int? = null
        var channelCount: Int? = null
        var compressionType: String? = null
        var soundDataBytes: Long? = null
        var dstNumFrames: Long? = null
        var dstFrameRate: Int? = null
        var id3Tags: LocalLegacyTags? = null
        var reachedFormEnd = false

        val chunkHdr = ByteArray(12)
        var chunks = 0
        while (chunks < MAX_DFF_CHUNKS && reader.position + 12L <= formEnd && reader.readExact(chunkHdr)) {
            chunks++
            val chunkId = ascii(chunkHdr, 0, 4)
            val dataSize = readInt64BE(chunkHdr, 4)
            if (dataSize < 0L) break
            val payloadStart = reader.position
            val pad = dataSize and 1L

            when {
                chunkId == "PROP" && dataSize in 4L..65_536L -> {
                    val propPayload = ByteArray(dataSize.toInt())
                    if (!reader.readExact(propPayload)) break
                    if (ascii(propPayload, 0, 4) == "SND ") {
                        var pos = 4
                        var subChunks = 0
                        while (subChunks < MAX_PROP_SUBCHUNKS && pos + 12 <= propPayload.size) {
                            subChunks++
                            val subId = ascii(propPayload, pos, 4)
                            val subSize = readInt64BE(propPayload, pos + 4)
                            pos += 12
                            if (subSize < 0L || pos + subSize > propPayload.size.toLong()) break
                            when (subId) {
                                "FS  " -> if (subSize >= 4L) {
                                    samplingRateHz = readUInt32BE(propPayload, pos).toInt().takeIf { it > 0 }
                                }
                                "CHNL" -> if (subSize >= 2L) {
                                    channelCount = readUInt16BE(propPayload, pos).takeIf { it in 1..32 }
                                }
                                "CMPR" -> if (subSize >= 4L) {
                                    compressionType = ascii(propPayload, pos, 4).trim()
                                }
                            }
                            pos += subSize.toInt()
                            if ((subSize and 1L) == 1L && pos < propPayload.size) pos++
                        }
                    }
                    if (pad == 1L && !reader.discardExact(1L)) break
                }
                chunkId.equals("ID3 ", ignoreCase = true) && dataSize >= 10L && dataSize <= MAX_STREAM_ID3_BYTES -> {
                    if (id3Tags == null) {
                        id3Tags = parseForwardId3(reader, dataSize, tagEncoding)
                    }
                    val consumed = reader.position - payloadStart
                    val rest = (dataSize - consumed).coerceAtLeast(0L) + pad
                    if (rest > 0L && !reader.discardExact(rest)) break
                }
                chunkId == "DSD " -> {
                    soundDataBytes = dataSize
                    if (id3Tags != null || dataSize > MAX_STREAM_AUDIO_SKIP_BYTES) {
                        break
                    }
                    if (!reader.discardExact(dataSize + pad)) break
                }
                chunkId == "DST " -> {
                    soundDataBytes = dataSize
                    var consumed = 0L
                    if (dataSize >= 18L) {
                        val frtePeek = ByteArray(18)
                        if (reader.readExact(frtePeek)) {
                            consumed = 18L
                            if (ascii(frtePeek, 0, 4) == "FRTE" && readInt64BE(frtePeek, 4) >= 6L) {
                                dstNumFrames = readUInt32BE(frtePeek, 12)
                                dstFrameRate = readUInt16BE(frtePeek, 16).takeIf { it > 0 }
                            }
                        }
                    }
                    if (id3Tags != null || dataSize > MAX_STREAM_AUDIO_SKIP_BYTES) {
                        break
                    }
                    val rest = (dataSize - consumed).coerceAtLeast(0L) + pad
                    if (rest > 0L && !reader.discardExact(rest)) break
                }
                else -> {
                    if (dataSize > MAX_STREAM_AUDIO_SKIP_BYTES) break
                    if (!reader.discardExact(dataSize + pad)) break
                }
            }
            if (reader.position >= formEnd) {
                reachedFormEnd = true
                break
            }
        }

        // Probe post-FRM8 appended ID3 when we cleanly reached formEnd without finding ID3 yet.
        if (id3Tags == null && reachedFormEnd) {
            id3Tags = readPostFormStreamId3(reader, tagEncoding)
        }

        val rate = samplingRateHz ?: return null
        val channels = channelCount ?: return null
        val isCompressed = compressionType.equals("DST", ignoreCase = true)
        val sampleCount = if (!isCompressed && soundDataBytes != null && soundDataBytes > 0L) {
            (soundDataBytes * 8L) / channels.toLong()
        } else {
            0L
        }
        val durationMs = when {
            !isCompressed && sampleCount > 0L -> computeDurationMs(sampleCount, rate)
            isCompressed && dstNumFrames != null && dstFrameRate != null -> computeDurationMs(dstNumFrames, dstFrameRate)
            else -> 0L
        }
        val bitRateKbps = if (!isCompressed) {
            ((rate.toLong() * channels.toLong()) / 1_000L).toInt().takeIf { it > 0 }
        } else if (soundDataBytes != null && durationMs > 0L) {
            ((soundDataBytes * 8L) / durationMs).toInt().takeIf { it > 0 }
        } else {
            null
        }
        val base = LocalExtraAudioTags(
            samplingRateHz = rate,
            bitDepth = 1,
            channelCount = channels,
            durationMs = durationMs,
            bitRateKbps = bitRateKbps,
            mimeType = "audio/dff",
        )
        return LocalHiFiTagReader.mergeWithLegacyTags(base, id3Tags)
    }

    private fun readPostFormStreamId3(
        reader: ForwardStreamReader,
        tagEncoding: String,
    ): LocalLegacyTags? {
        val peek = ByteArray(12)
        val read = reader.readUpTo(peek)
        if (read < 10) return null
        if (peek[0] == 'I'.code.toByte() && peek[1] == 'D'.code.toByte() && peek[2] == '3'.code.toByte()) {
            val combined = ForwardStreamReader(peek.copyOf(read), reader.asInputStream())
            return parseForwardId3(combined, MAX_STREAM_ID3_BYTES, tagEncoding)
        }
        if (read == 12 && ascii(peek, 0, 4).equals("ID3 ", ignoreCase = true)) {
            val chunkSize = readInt64BE(peek, 4)
            if (chunkSize in 10L..MAX_STREAM_ID3_BYTES) {
                return parseForwardId3(reader, chunkSize, tagEncoding)
            }
        }
        return null
    }

    private fun parseForwardId3(
        reader: ForwardStreamReader,
        maxBytes: Long,
        tagEncoding: String,
    ): LocalLegacyTags? {
        val tags = Id3v2TagAccumulator()
        val bounded = Id3v2StreamByteSource(reader.asBoundedInputStream(maxBytes), maxStreamBytes = maxBytes)
        Id3v2TagDecoder.parseChunk(
            source = bounded,
            chunkSize = maxBytes,
            out = tags,
            decoding = LocalTextDecoder.decoding(tagEncoding),
            rawId3 = true,
            allowTruncated = true,
        )
        return tags.toLocalLegacyTags().takeUnless { it == EMPTY_LEGACY_TAGS }
    }

    private fun combineHeaderAndTags(
        dsdHeader: com.amplayer.navidrome.core.mediacontainer.DsdAudioHeader,
        id3Tags: LocalLegacyTags?,
    ): LocalExtraAudioTags? {
        val mime = when (dsdHeader.format) {
            DsdContainerFormat.DSF -> "audio/dsf"
            DsdContainerFormat.DFF -> "audio/dff"
        }
        val base = LocalExtraAudioTags(
            samplingRateHz = dsdHeader.samplingRateHz,
            bitDepth = dsdHeader.bitsPerSample,
            channelCount = dsdHeader.channelCount,
            durationMs = dsdHeader.durationMs,
            bitRateKbps = dsdHeader.bitRateKbps,
            mimeType = mime,
        )
        return LocalHiFiTagReader.mergeWithLegacyTags(base, id3Tags)
    }

    private fun computeDurationMs(count: Long, rateHz: Int): Long {
        if (count <= 0L || rateHz <= 0) return 0L
        val rate = rateHz.toLong()
        return (count / rate) * 1_000L + ((count % rate) * 1_000L) / rate
    }

    private fun ascii(b: ByteArray, o: Int, len: Int): String = String(b, o, len, Charsets.ISO_8859_1)

    private fun readUInt16BE(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun readUInt32LE(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFFL) or
            ((b[o + 1].toLong() and 0xFFL) shl 8) or
            ((b[o + 2].toLong() and 0xFFL) shl 16) or
            ((b[o + 3].toLong() and 0xFFL) shl 24)

    private fun readInt64LE(b: ByteArray, o: Int): Long =
        readUInt32LE(b, o) or (readUInt32LE(b, o + 4) shl 32)

    private fun readUInt32BE(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFFL) shl 24) or
            ((b[o + 1].toLong() and 0xFFL) shl 16) or
            ((b[o + 2].toLong() and 0xFFL) shl 8) or
            (b[o + 3].toLong() and 0xFFL)

    private fun readInt64BE(b: ByteArray, o: Int): Long =
        (readUInt32BE(b, o) shl 32) or readUInt32BE(b, o + 4)

    private val EMPTY_LEGACY_TAGS = LocalLegacyTags()

    private class ForwardStreamReader(
        private val prefix: ByteArray,
        private val tail: InputStream,
    ) {
        private var prefixPos = 0
        private val discardBuf = ByteArray(8_192)
        var position: Long = 0L
            private set

        fun readExact(dst: ByteArray, offset: Int = 0, length: Int = dst.size): Boolean {
            var remaining = length
            var cur = offset
            while (remaining > 0) {
                val n = readChunk(dst, cur, remaining)
                if (n <= 0) return false
                cur += n
                remaining -= n
            }
            return true
        }

        fun readUpTo(dst: ByteArray): Int {
            var total = 0
            while (total < dst.size) {
                val n = readChunk(dst, total, dst.size - total)
                if (n <= 0) break
                total += n
            }
            return total
        }

        fun discardExact(count: Long): Boolean {
            var remaining = count
            while (remaining > 0L) {
                val step = minOf(remaining, discardBuf.size.toLong()).toInt()
                val n = readChunk(discardBuf, 0, step)
                if (n <= 0) return false
                remaining -= n.toLong()
            }
            return true
        }

        fun asInputStream(): InputStream = object : InputStream() {
            private val one = ByteArray(1)
            override fun read(): Int = if (read(one, 0, 1) == 1) one[0].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int = readChunk(b, off, len)
        }

        fun asBoundedInputStream(limit: Long): InputStream = object : InputStream() {
            private var left = limit
            private val one = ByteArray(1)
            override fun read(): Int = if (read(one, 0, 1) == 1) one[0].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0L) return -1
                val n = readChunk(b, off, minOf(len.toLong(), left).toInt())
                if (n > 0) left -= n.toLong()
                return n
            }
        }

        private fun readChunk(dst: ByteArray, offset: Int, length: Int): Int {
            if (length <= 0) return 0
            if (prefixPos < prefix.size) {
                val n = minOf(length, prefix.size - prefixPos)
                prefix.copyInto(dst, offset, prefixPos, prefixPos + n)
                prefixPos += n
                position += n.toLong()
                return n
            }
            val n = tail.read(dst, offset, length)
            if (n > 0) position += n.toLong()
            return n
        }
    }
}
