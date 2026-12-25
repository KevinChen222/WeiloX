package com.amplayer.navidrome.core.mediacontainer

import java.io.File
import java.io.RandomAccessFile
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

/**
 * Pure-JVM, memory-safe, seek-based embedded cover art (`ID3v2` `APIC` / `PIC`) extractor for
 * containers whose artwork Android's `MediaMetadataRetriever` cannot decode:
 * - RIFF / RF64 WAVE (`id3 ` / `ID3 ` chunks)
 * - Sony DSF (`DSD ` -> trailing `ID3v2` via `metadata_ptr`)
 * - Philips DSDIFF (`FRM8`/`DSD ` -> `ID3 ` chunk)
 *
 * Seeks directly past large audio payloads via [SeekableByteChannel] without reading sample data
 * into memory, prefers Front Cover (`picType == 3`), rejects external URL references (`-->`), and
 * returns `null` cleanly on malformed, unsupported, oversized, or non-seekable inputs.
 */
object WavEmbeddedArtworkReader {

    const val MAX_CHUNKS: Int = 2_048
    const val MAX_ID3_FRAMES: Int = 512
    const val MAX_ARTWORK_FRAME_BYTES: Int = 16 * 1024 * 1024

    fun extract(
        bytes: ByteArray,
        maxArtworkBytes: Int = MAX_ARTWORK_FRAME_BYTES,
    ): ByteArray? =
        ByteArraySeekableChannel(bytes).use { channel -> extract(channel, maxArtworkBytes) }

    /**
     * Resolves a local `file:` URI or absolute filesystem path and extracts embedded cover art via
     * read-only seekable file access. Returns `null` for non-file URIs (such as `content:` or
     * `https:`), missing files, directories, or unsupported containers.
     */
    fun extractFromFileUriOrPath(
        uriOrPath: String,
        maxArtworkBytes: Int = MAX_ARTWORK_FRAME_BYTES,
    ): ByteArray? = runCatching {
        val file = resolveLocalFile(uriOrPath) ?: return@runCatching null
        if (!file.exists() || !file.isFile) return@runCatching null
        RandomAccessFile(file, "r").use { raf -> extract(raf.channel, maxArtworkBytes) }
    }.getOrNull()

    private fun resolveLocalFile(uriOrPath: String): File? = when {
        uriOrPath.startsWith("file:", ignoreCase = true) -> {
            runCatching { File(URI(uriOrPath)) }.getOrNull()
                ?: File(uriOrPath.substring(5).removePrefix("//"))
        }

        uriOrPath.startsWith("/") -> File(uriOrPath)

        else -> null
    }

    fun extract(
        channel: SeekableByteChannel,
        maxArtworkBytes: Int = MAX_ARTWORK_FRAME_BYTES,
    ): ByteArray? = runCatching {
        val effectiveMaxBytes = maxArtworkBytes.coerceIn(1, MAX_ARTWORK_FRAME_BYTES)
        val startPos = channel.position()
        val source = ChannelReader(channel)
        val header12 = ByteArray(12)
        if (!source.readExact(header12)) return@runCatching null
        val containerId = ascii(header12, 0, 4)

        if (containerId == "DSD ") {
            return@runCatching extractDsdArtwork(channel, startPos, effectiveMaxBytes)
        }
        if (containerId == "FRM8") {
            val formType = ByteArray(4)
            if (source.readExact(formType) && ascii(formType, 0, 4) == "DSD ") {
                return@runCatching extractDsdArtwork(channel, startPos, effectiveMaxBytes)
            }
            return@runCatching null
        }

        if (containerId != "RIFF" && containerId != "RF64") return@runCatching null
        if (ascii(header12, 8, 4) != "WAVE") return@runCatching null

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
                    val art = parseId3ChunkArtwork(source, effectiveSize, effectiveMaxBytes)
                    if (art != null) {
                        if (art.isFrontCover) return@runCatching art.bytes
                        if (fallbackArt == null) fallbackArt = art.bytes
                    }
                    if (!skipRemainingChunk(source, chunkStart, effectiveSize, padByte)) break
                }

                else -> {
                    if (!skipRemainingChunk(source, chunkStart, effectiveSize, padByte)) break
                }
            }
        }
        fallbackArt
    }.getOrNull()

    private fun extractDsdArtwork(
        channel: SeekableByteChannel,
        startPos: Long,
        maxArtworkBytes: Int,
    ): ByteArray? {
        val length = channel.size() - startPos
        if (length < 16L) return null
        val dsdHeader = DsdAudioHeaderReader.read(channel, startPos, length) ?: return null
        val id3Offset = dsdHeader.id3Offset ?: return null
        val id3Size = dsdHeader.id3Size ?: return null
        if (id3Offset < 0L || id3Size < 10L || id3Offset > length - 10L) return null
        channel.position(startPos + id3Offset)
        val boundedId3Size = minOf(id3Size, length - id3Offset)
        return parseId3ChunkArtwork(ChannelReader(channel), boundedId3Size, maxArtworkBytes)?.bytes
    }

    private data class PictureCandidate(val bytes: ByteArray, val isFrontCover: Boolean)

    private fun parseId3ChunkArtwork(
        source: ChannelReader,
        chunkSize: Long,
        maxArtworkBytes: Int,
    ): PictureCandidate? {
        if (chunkSize < 10L) return null
        val header = ByteArray(10)
        if (!source.readExact(header)) return null
        if (header[0] != 'I'.code.toByte() || header[1] != 'D'.code.toByte() || header[2] != '3'.code.toByte()) {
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
                parseId3FramesArtwork(ChannelReader(memChannel), majorVersion, deUnsynced.size.toLong(), hasExtendedHeader, false, maxArtworkBytes)
            }
        }

        return parseId3FramesArtwork(source, majorVersion, bodyLimit, hasExtendedHeader, unsyncGlobal, maxArtworkBytes)
    }

    private fun parseId3FramesArtwork(
        source: ChannelReader,
        majorVersion: Int,
        bodyLimit: Long,
        hasExtendedHeader: Boolean,
        unsyncGlobal: Boolean,
        maxArtworkBytes: Int,
    ): PictureCandidate? {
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
        var fallback: PictureCandidate? = null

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
            val frameCap = minOf(MAX_ARTWORK_FRAME_BYTES.toLong(), maxArtworkBytes.toLong() * 2L + 1_024L)
            if (!isPictureFrame || isCompressed || isEncrypted || frameSize < 5L || frameSize > frameCap) {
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
            val parsed = parsePicturePayload(payload, payloadOffset, isV22 = majorVersion == 2, maxArtworkBytes = maxArtworkBytes)
            if (parsed != null) {
                if (parsed.isFrontCover) return parsed
                if (fallback == null) fallback = parsed
            }
        }
        return fallback
    }

    private fun parsePicturePayload(
        payload: ByteArray,
        offset: Int,
        isV22: Boolean,
        maxArtworkBytes: Int,
    ): PictureCandidate? {
        if (offset + 5 > payload.size) return null
        val encoding = payload[offset].toInt() and 0xFF
        if (encoding !in 0..3) return null
        val picTypeIndex: Int
        if (isV22) {
            if (ascii(payload, offset + 1, 3) == "-->") return null
            picTypeIndex = offset + 4
        } else {
            var mimeEnd = offset + 1
            while (mimeEnd < payload.size && payload[mimeEnd] != 0.toByte()) {
                mimeEnd++
            }
            if (mimeEnd + 2 >= payload.size) return null
            if (ascii(payload, offset + 1, mimeEnd - (offset + 1)).trim() == "-->") return null
            picTypeIndex = mimeEnd + 1
        }
        if (picTypeIndex >= payload.size) return null
        val picType = payload[picTypeIndex].toInt() and 0xFF
        val descStart = picTypeIndex + 1
        val imageStart = findTerminatedStringEnd(payload, descStart, encoding) ?: return null
        val imageLen = payload.size - imageStart
        if (imageLen < 8 || imageLen > maxArtworkBytes) return null
        if (!EmbeddedImageSignatureValidator.isValidImagePayload(payload, imageStart, imageLen)) return null
        return PictureCandidate(
            bytes = payload.copyOfRange(imageStart, payload.size),
            isFrontCover = picType == 3,
        )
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

    private fun resolveId3v24FrameSize(
        source: ChannelReader,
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
        if (synch == plain) return synch

        val origin = source.position
        val synchValid = synch <= remaining && looksLikeNextFrameOrEnd(source, origin + synch, remaining - synch)
        if (synchValid) {
            source.seekTo(origin)
            return synch
        }
        val plainValid = plain <= remaining && looksLikeNextFrameOrEnd(source, origin + plain, remaining - plain)
        source.seekTo(origin)
        return if (plainValid) plain else synch
    }

    private fun looksLikeNextFrameOrEnd(source: ChannelReader, targetPos: Long, bytesLeft: Long): Boolean {
        if (bytesLeft == 0L) return true
        if (bytesLeft < 4L || !source.seekTo(targetPos)) return false
        val peek = ByteArray(4)
        if (!source.readExact(peek)) return false
        val allZero = peek[0] == 0.toByte() && peek[1] == 0.toByte() && peek[2] == 0.toByte() && peek[3] == 0.toByte()
        return allZero || isValidFrameId(peek, 4)
    }

    private fun skipRemainingChunk(
        source: ChannelReader,
        chunkStart: Long,
        chunkSize: Long,
        padByte: Long,
    ): Boolean {
        val consumed = source.position - chunkStart
        if (consumed < 0L || consumed > chunkSize) return false
        val remainingPayload = chunkSize - consumed
        if (remainingPayload > 0L && !source.skipBytes(remainingPayload)) return false
        if (padByte == 1L && !source.skipBytes(1L)) return false
        return true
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
            if (c !in 'A'.code..'Z'.code && c !in '0'.code..'9'.code) return false
        }
        return true
    }

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String =
        String(bytes, offset, length, Charsets.ISO_8859_1)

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
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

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

    private class ChannelReader(
        private val channel: SeekableByteChannel,
    ) {
        private val totalSize: Long = channel.size()
        var position: Long = channel.position()
            private set

        fun readExact(dst: ByteArray): Boolean {
            if (dst.isEmpty()) return true
            if (dst.size.toLong() > totalSize - position) return false
            val buf = ByteBuffer.wrap(dst)
            while (buf.hasRemaining()) {
                val read = channel.read(buf)
                if (read <= 0) return false
            }
            position += dst.size.toLong()
            return true
        }

        fun skipBytes(count: Long): Boolean {
            if (count == 0L) return true
            if (count < 0L || count > totalSize - position) return false
            val target = position + count
            channel.position(target)
            position = target
            return true
        }

        fun seekTo(pos: Long): Boolean {
            if (pos < 0L || pos > totalSize) return false
            channel.position(pos)
            position = pos
            return true
        }
    }

    private class ByteArraySeekableChannel(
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
        override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()
        override fun position(): Long = pos.toLong()
        override fun position(newPosition: Long): SeekableByteChannel {
            require(newPosition in 0L..data.size.toLong())
            pos = newPosition.toInt()
            return this
        }
        override fun size(): Long = data.size.toLong()
        override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException()
    }
}
