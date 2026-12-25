package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.mediacontainer.EmbeddedImageSignatureValidator
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.Locale

internal class Id3v2ChannelByteSource(
    private val channel: SeekableByteChannel,
    private val totalSize: Long = channel.size(),
) : Id3v2ByteSource {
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

internal class Id3v2StreamByteSource(
    private val input: InputStream,
    private val maxStreamBytes: Long = Id3v2TagDecoder.MAX_STREAM_BYTES,
) : Id3v2ByteSource {
    private val scratch = ByteArray(8_192)
    override var position: Long = 0L
        private set
    override val canSeek: Boolean = false

    override fun readExact(dst: ByteArray, offset: Int, length: Int): Boolean {
        if (length == 0) return true
        if (length < 0 || length > maxStreamBytes - position) return false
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
        if (count < 0L || count > maxStreamBytes - position) return false
        var remaining = count
        while (remaining > 0L) {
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

internal class Id3v2ByteArraySeekableChannel(
    private val data: ByteArray,
) : SeekableByteChannel {
    private var open = true
    private var pos = 0

    override fun isOpen(): Boolean = open
    override fun close() { open = false }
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
    override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException("Read-only channel")
}

/**
 * Streaming, O(1)-RAM de-unsynchronizer for globally unsynchronized ID3v2.2 / v2.3 tags.
 * Collapses `0xFF 0x00` sequences to `0xFF` on the fly without loading multi-megabyte covers
 * into heap memory.
 */
internal class DeUnsyncId3v2ByteSource(
    private val raw: Id3v2ByteSource,
    private val rawLimit: Long,
) : Id3v2ByteSource {
    private val rawBuf = ByteArray(8_192)
    private var rawBufPos = 0
    private var rawBufLen = 0
    private var rawConsumed = 0L
    private var prevWas0xFF = false

    override var position: Long = 0L
        private set
    override val canSeek: Boolean = false

    override fun readExact(dst: ByteArray, offset: Int, length: Int): Boolean {
        if (length == 0) return true
        if (length < 0) return false
        var written = 0
        while (written < length) {
            val next = nextDecodedByte()
            if (next < 0) return false
            dst[offset + written] = next.toByte()
            written++
            position++
        }
        return true
    }

    override fun skipBytes(count: Long): Boolean {
        if (count == 0L) return true
        if (count < 0L) return false
        var skipped = 0L
        while (skipped < count) {
            if (nextDecodedByte() < 0) return false
            skipped++
            position++
        }
        return true
    }

    override fun seekTo(pos: Long): Boolean = false

    private fun nextDecodedByte(): Int {
        while (true) {
            if (rawBufPos >= rawBufLen) {
                if (!refillRawBuffer()) return -1
            }
            val b = rawBuf[rawBufPos++].toInt() and 0xFF
            if (prevWas0xFF) {
                if (b == 0x00) {
                    prevWas0xFF = false
                    continue
                }
                prevWas0xFF = b == 0xFF
                return b
            }
            prevWas0xFF = b == 0xFF
            return b
        }
    }

    private fun refillRawBuffer(): Boolean {
        val remaining = rawLimit - rawConsumed
        if (remaining <= 0L) return false
        val toRead = minOf(rawBuf.size.toLong(), remaining).toInt()
        if (!raw.readExact(rawBuf, 0, toRead)) return false
        rawConsumed += toRead.toLong()
        rawBufPos = 0
        rawBufLen = toRead
        return true
    }
}

internal object Id3v2TagDecoderSupport {
    const val MAX_STREAMING_UNSYNC_TAG_BYTES: Long = 24L * 1024L * 1024L
    private const val INITIAL_APIC_PEEK_BYTES: Int = 64
    private const val EXTENDED_APIC_PEEK_BYTES: Int = 512

    fun mergeMultiTagValue(existing: String?, next: String): String {
        if (existing.isNullOrBlank()) return next
        val parts = existing.split(" / ")
        return if (parts.any { it.equals(next, ignoreCase = true) }) existing else "$existing / $next"
    }

    /**
     * Inspects an `APIC`/`PIC` frame with bounded peeking to verify it holds embedded image bytes
     * (rejecting external URLs `-->` and corrupted non-image payloads) without allocating full
     * cover buffers or aborting sibling text frames.
     *
     * Returns `false` only if underlying stream skipping fails (EOF).
     */
    fun inspectAndSkipPictureFrame(
        source: Id3v2ByteSource,
        frameSize: Long,
        grouped: Boolean,
        hasDataLengthIndicator: Boolean,
        isV22: Boolean,
        frameUnsync: Boolean,
        out: Id3v2TagAccumulator,
        deUnsync: (ByteArray) -> ByteArray,
    ): Boolean {
        if (out.hasEmbeddedArtwork || frameSize < 12L) {
            return source.skipBytes(frameSize)
        }
        val firstLen = minOf(frameSize, INITIAL_APIC_PEEK_BYTES.toLong()).toInt()
        var peek = ByteArray(firstLen)
        if (!source.readExact(peek)) return false
        var consumed = firstLen.toLong()

        val prefixOffset = (if (grouped) 1 else 0) + (if (hasDataLengthIndicator) 4 else 0)
        var status = inspectPicturePeek(
            rawPeek = peek,
            prefixOffset = prefixOffset,
            isV22 = isV22,
            frameUnsync = frameUnsync,
            isComplete = consumed >= frameSize,
            deUnsync = deUnsync,
        )
        if (status == PictureInspectStatus.NEED_MORE_BYTES && consumed < frameSize) {
            val extraLen = minOf(frameSize - consumed, EXTENDED_APIC_PEEK_BYTES.toLong()).toInt()
            val combined = ByteArray(firstLen + extraLen)
            peek.copyInto(combined, 0)
            if (!source.readExact(combined, firstLen, extraLen)) return false
            consumed += extraLen.toLong()
            peek = combined
            status = inspectPicturePeek(
                rawPeek = peek,
                prefixOffset = prefixOffset,
                isV22 = isV22,
                frameUnsync = frameUnsync,
                isComplete = consumed >= frameSize,
                deUnsync = deUnsync,
            )
        }
        if (status == PictureInspectStatus.VALID_IMAGE) {
            out.hasEmbeddedArtwork = true
        }
        val remaining = frameSize - consumed
        return remaining <= 0L || source.skipBytes(remaining)
    }

    private enum class PictureInspectStatus {
        VALID_IMAGE,
        INVALID,
        NEED_MORE_BYTES,
    }

    private fun inspectPicturePeek(
        rawPeek: ByteArray,
        prefixOffset: Int,
        isV22: Boolean,
        frameUnsync: Boolean,
        isComplete: Boolean,
        deUnsync: (ByteArray) -> ByteArray,
    ): PictureInspectStatus {
        val payload = if (frameUnsync) deUnsync(rawPeek) else rawPeek
        if (prefixOffset + 5 > payload.size) return if (isComplete) PictureInspectStatus.INVALID else PictureInspectStatus.NEED_MORE_BYTES
        val encoding = payload[prefixOffset].toInt() and 0xFF
        if (encoding !in 0..3) return PictureInspectStatus.INVALID
        val picTypeIndex: Int
        if (isV22) {
            val fmt = String(payload, prefixOffset + 1, 3, Charsets.ISO_8859_1)
            if (fmt == "-->") return PictureInspectStatus.INVALID
            picTypeIndex = prefixOffset + 4
        } else {
            var mimeEnd = prefixOffset + 1
            while (mimeEnd < payload.size && payload[mimeEnd] != 0.toByte()) {
                mimeEnd++
            }
            if (mimeEnd >= payload.size) return if (isComplete) PictureInspectStatus.INVALID else PictureInspectStatus.NEED_MORE_BYTES
            val mime = String(payload, prefixOffset + 1, mimeEnd - (prefixOffset + 1), Charsets.ISO_8859_1).trim()
            if (mime == "-->") return PictureInspectStatus.INVALID
            picTypeIndex = mimeEnd + 1
        }
        if (picTypeIndex + 1 >= payload.size) return if (isComplete) PictureInspectStatus.INVALID else PictureInspectStatus.NEED_MORE_BYTES
        val descStart = picTypeIndex + 1
        val imageStart = findTerminatedStringEnd(payload, descStart, encoding)
            ?: return if (isComplete) PictureInspectStatus.INVALID else PictureInspectStatus.NEED_MORE_BYTES
        val availableImageBytes = payload.size - imageStart
        if (availableImageBytes < 8) return if (isComplete) PictureInspectStatus.INVALID else PictureInspectStatus.NEED_MORE_BYTES
        if (EmbeddedImageSignatureValidator.isValidImagePayload(payload, imageStart, availableImageBytes)) {
            return PictureInspectStatus.VALID_IMAGE
        }
        return if (availableImageBytes < 12 && !isComplete) PictureInspectStatus.NEED_MORE_BYTES else PictureInspectStatus.INVALID
    }

    /**
     * Decodes an ID3v2 `SYLT` / `SLT` synchronized lyrics frame (millisecond timestamps) into LRC
     * `[mm:ss.SSS]` text while honoring the configured legacy text decoder.
     */
    fun decodeId3SyltFrame(
        payload: ByteArray,
        decoding: LegacyTextDecoding,
        decodeUtf16WithBom: (ByteArray, Int, Int) -> List<String>,
    ): String? {
        if (payload.size < 7) return null
        val encoding = payload[0].toInt() and 0xFF
        if (encoding !in 0..3) return null
        // Byte 1..3: language; byte 4: timestamp format (2 = ms); byte 5: content type.
        val timestampFormat = payload[4].toInt() and 0xFF
        if (timestampFormat != 2) return null
        var pos = findTerminatedStringEnd(payload, 6, encoding) ?: return null
        val isUtf16 = encoding == 1 || encoding == 2
        val sb = StringBuilder()

        while (pos < payload.size) {
            val nextPos = findTerminatedStringEnd(payload, pos, encoding) ?: break
            val strEnd = if (isUtf16) (nextPos - 2).coerceAtLeast(pos) else (nextPos - 1).coerceAtLeast(pos)
            if (nextPos + 4 > payload.size) break
            val decoded = decodeSegment(payload, pos, strEnd, encoding, decoding, decodeUtf16WithBom)
                .replace("\u0000", "")
                .replace("\uFEFF", "")
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .trim()
            val timeMs = readUInt32BE(payload, nextPos)
            pos = nextPos + 4
            if (decoded.isNotEmpty()) {
                val mins = timeMs / 60_000L
                val secs = (timeMs % 60_000L) / 1_000L
                val millis = timeMs % 1_000L
                val stamp = String.format(Locale.US, "[%02d:%02d.%03d]", mins, secs, millis)
                for (line in decoded.lineSequence()) {
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty()) {
                        sb.append(stamp).append(trimmed).append('\n')
                    }
                }
            }
        }
        return sb.toString().trim().takeIf { it.isNotEmpty() }
    }

    private fun decodeSegment(
        bytes: ByteArray,
        start: Int,
        end: Int,
        encoding: Int,
        decoding: LegacyTextDecoding,
        decodeUtf16WithBom: (ByteArray, Int, Int) -> List<String>,
    ): String {
        if (start >= end) return ""
        return when (encoding) {
            0 -> decoding.decode(bytes.copyOfRange(start, end))
            1 -> decodeUtf16WithBom(bytes, start, end).joinToString("")
            2 -> {
                val usableLen = ((end - start) / 2) * 2
                if (usableLen > 0) String(bytes, start, usableLen, Charsets.UTF_16BE) else ""
            }
            3 -> decoding.declaredUtf8(bytes.copyOfRange(start, end))
            else -> ""
        }
    }

    private fun findTerminatedStringEnd(bytes: ByteArray, start: Int, encoding: Int): Int? {
        if (start >= bytes.size) return null
        return if (encoding == 1 || encoding == 2) {
            var i = start
            while (i + 1 < bytes.size) {
                if (bytes[i] == 0.toByte() && bytes[i + 1] == 0.toByte()) return i + 2
                i += 2
            }
            null
        } else {
            var i = start
            while (i < bytes.size) {
                if (bytes[i] == 0.toByte()) return i + 1
                i++
            }
            null
        }
    }

    private fun readUInt32BE(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)
}
