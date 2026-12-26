package com.amplayer.navidrome.core.mediacontainer

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

enum class DsdContainerFormat {
    DSF,
    DFF,
}

data class DsdAudioHeader(
    val format: DsdContainerFormat,
    val samplingRateHz: Int,
    val channelCount: Int,
    val bitsPerSample: Int = 1,
    val sampleCountPerChannel: Long,
    val durationMs: Long,
    val bitRateKbps: Int?,
    val compressionType: String? = null,
    val isCompressed: Boolean = false,
    val id3Offset: Long? = null,
    val id3Size: Long? = null,
) {
    val dsdRateLabel: String
        get() = when (samplingRateHz) {
            in 2_800_000..3_100_000 -> "DSD64"
            in 5_600_000..6_200_000 -> "DSD128"
            in 11_200_000..12_400_000 -> "DSD256"
            in 22_400_000..24_800_000 -> "DSD512"
            in 44_800_000..49_600_000 -> "DSD1024"
            else -> "DSD"
        }
}

/**
 * Pure-JVM header parser for Sony DSF (`DSD ` + `fmt `) and Philips DSDIFF (`FRM8`/`DSD `)
 * audio containers. Seeks past large sample payloads on [SeekableByteChannel] without reading
 * audio sample data into memory.
 */
object DsdAudioHeaderReader {

    const val MAX_DFF_CHUNKS: Int = 256
    private const val MAX_PROP_SUBCHUNKS: Int = 64

    fun read(bytes: ByteArray): DsdAudioHeader? = runCatching {
        readSource(ByteArraySource(bytes))
    }.getOrNull()

    fun read(channel: SeekableByteChannel): DsdAudioHeader? = runCatching {
        readSource(ChannelSource(channel, startOffset = 0L, totalLength = channel.size()))
    }.getOrNull()

    fun read(
        channel: SeekableByteChannel,
        startOffset: Long,
        length: Long,
    ): DsdAudioHeader? = runCatching {
        if (startOffset < 0L || length < 16L || startOffset > channel.size()) return null
        val boundedLen = minOf(length, channel.size() - startOffset)
        val savedPos = channel.position()
        try {
            readSource(ChannelSource(channel, startOffset = startOffset, totalLength = boundedLen))
        } finally {
            runCatching { channel.position(savedPos) }
        }
    }.getOrNull()

    fun read(stream: InputStream): DsdAudioHeader? = runCatching {
        // Headers for DSF (`DSD ` + `fmt `) and DFF (`FRM8` + `FVER` + `PROP`) sit at the start of the stream.
        val prefix = ByteArray(16_384)
        var total = 0
        while (total < prefix.size) {
            val read = stream.read(prefix, total, prefix.size - total)
            if (read <= 0) break
            total += read
        }
        if (total < 16) return null
        readSource(ByteArraySource(if (total == prefix.size) prefix else prefix.copyOf(total), totalLength = null))
    }.getOrNull()

    private fun readSource(source: ByteSource): DsdAudioHeader? {
        val header = ByteArray(16)
        val peeked = source.peek(header)
        if (peeked < 16) return null
        val magic = ascii(header, 0, 4)
        return when {
            magic == "DSD " -> parseDsf(source)
            magic == "FRM8" && ascii(header, 12, 4) == "DSD " -> parseDff(source)
            else -> null
        }
    }

    private fun parseDsf(source: ByteSource): DsdAudioHeader? {
        val dsdChunk = ByteArray(28)
        if (!source.readExact(dsdChunk)) return null
        if (ascii(dsdChunk, 0, 4) != "DSD ") return null
        val dsdChunkSize = readInt64LE(dsdChunk, 4)
        if (dsdChunkSize < 28L || dsdChunkSize > 1024L) return null
        val totalFileSize = readInt64LE(dsdChunk, 12)
        val id3Pointer = readInt64LE(dsdChunk, 20)
        if (dsdChunkSize > 28L && !source.skipBytes(dsdChunkSize - 28L)) return null

        val fmtChunk = ByteArray(52)
        if (!source.readExact(fmtChunk)) return null
        if (ascii(fmtChunk, 0, 4) != "fmt ") return null
        val fmtChunkSize = readInt64LE(fmtChunk, 4)
        if (fmtChunkSize < 52L) return null
        val formatVersion = readUInt32LE(fmtChunk, 12)
        val formatId = readUInt32LE(fmtChunk, 16)
        if (formatVersion != 1L || formatId != 0L) return null

        val channelCount = readUInt32LE(fmtChunk, 24).toInt()
        val samplingRateHz = readUInt32LE(fmtChunk, 28).toInt()
        val rawSampleCount = readInt64LE(fmtChunk, 36)
        if (channelCount !in 1..32 || samplingRateHz <= 0) return null

        val sampleCountPerChannel = rawSampleCount.coerceAtLeast(0L)
        val durationMs = computeDurationMs(sampleCountPerChannel, samplingRateHz)
        val bitRateKbps = ((samplingRateHz.toLong() * channelCount.toLong()) / 1_000L)
            .toInt()
            .takeIf { it > 0 }
        val dataChunkOffset = dsdChunkSize + fmtChunkSize
        val dataEnd: Long? = run {
            if (fmtChunkSize > 52L && !source.skipBytes(fmtChunkSize - 52L)) {
                null
            } else {
                val dataHdr = ByteArray(12)
                if (source.readExact(dataHdr) && ascii(dataHdr, 0, 4) == "data") {
                    val dataChunkSize = readInt64LE(dataHdr, 4)
                    if (dataChunkSize >= 12L && dataChunkSize <= Long.MAX_VALUE - dataChunkOffset) {
                        dataChunkOffset + dataChunkSize
                    } else {
                        null
                    }
                } else {
                    null
                }
            }
        }

        val actualLength = source.totalLength
        val clampedDeclaredSize = when {
            actualLength != null && totalFileSize > 0L -> minOf(totalFileSize, actualLength)
            actualLength != null -> actualLength
            totalFileSize > 0L -> totalFileSize
            else -> null
        }
        val containerBound = actualLength ?: clampedDeclaredSize
        var validId3Offset: Long? = id3Pointer.takeIf {
            it > 80L && (containerBound == null || it <= containerBound - 10L)
        }
        if (validId3Offset != null && actualLength != null && source.canSeek &&
            !DsdHeaderTailProbe.hasId3v2At(source, validId3Offset, actualLength)
        ) {
            validId3Offset = null
        }
        var id3Size: Long? = if (validId3Offset != null && containerBound != null) {
            (containerBound - validId3Offset).takeIf { it >= 10L }
        } else if (validId3Offset != null && clampedDeclaredSize != null && clampedDeclaredSize > validId3Offset) {
            (clampedDeclaredSize - validId3Offset).takeIf { it >= 10L }
        } else {
            null
        }
        if (validId3Offset == null && actualLength != null && source.canSeek) {
            val probed = DsdHeaderTailProbe.probeDsfTrailingId3(
                source = source,
                actualLength = actualLength,
                dataEnd = dataEnd,
                declaredTotalFileSize = totalFileSize,
            )
            if (probed != null) {
                validId3Offset = probed.first
                id3Size = probed.second
            }
        }

        return DsdAudioHeader(
            format = DsdContainerFormat.DSF,
            samplingRateHz = samplingRateHz,
            channelCount = channelCount,
            bitsPerSample = 1,
            sampleCountPerChannel = sampleCountPerChannel,
            durationMs = durationMs,
            bitRateKbps = bitRateKbps,
            compressionType = "DSD",
            isCompressed = false,
            id3Offset = validId3Offset,
            id3Size = id3Size,
        )
    }

    private fun parseDff(source: ByteSource): DsdAudioHeader? {
        val frm8Header = ByteArray(16)
        if (!source.readExact(frm8Header)) return null
        if (ascii(frm8Header, 0, 4) != "FRM8" || ascii(frm8Header, 12, 4) != "DSD ") return null
        val formDataSize = readInt64BE(frm8Header, 4)
        if (formDataSize < 4L) return null
        val formEnd = minOf(source.totalLength ?: Long.MAX_VALUE, 12L + formDataSize)

        var samplingRateHz: Int? = null
        var channelCount: Int? = null
        var compressionType: String? = null
        var soundDataBytes: Long? = null
        var dstNumFrames: Long? = null
        var dstFrameRate: Int? = null
        var id3Offset: Long? = null
        var id3Size: Long? = null

        val chunkHdr = ByteArray(12)
        var chunks = 0
        while (chunks < MAX_DFF_CHUNKS && source.position + 12L <= formEnd && source.readExact(chunkHdr)) {
            chunks++
            val chunkId = ascii(chunkHdr, 0, 4)
            val dataSize = readInt64BE(chunkHdr, 4)
            if (dataSize < 0L) break
            val payloadStart = source.position
            val pad = dataSize and 1L

            when (chunkId) {
                "PROP" -> if (dataSize in 4L..65_536L) {
                    val propPayload = ByteArray(dataSize.toInt())
                    if (!source.readExact(propPayload)) break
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
                }
                "DSD " -> {
                    soundDataBytes = dataSize
                }
                "DST " -> {
                    if (dataSize >= 18L) {
                        val frtePeek = ByteArray(18)
                        if (source.readExact(frtePeek) && ascii(frtePeek, 0, 4) == "FRTE") {
                            val frteSize = readInt64BE(frtePeek, 4)
                            if (frteSize >= 6L) {
                                dstNumFrames = readUInt32BE(frtePeek, 12)
                                dstFrameRate = readUInt16BE(frtePeek, 16).takeIf { it > 0 }
                            }
                        }
                    }
                    soundDataBytes = dataSize
                }
                else -> if (chunkId.equals("ID3 ", ignoreCase = true) && dataSize >= 10L) {
                    val maxRemaining = (source.totalLength ?: formEnd) - payloadStart
                    val clampedSize = minOf(dataSize, maxRemaining)
                    if (clampedSize >= 10L) {
                        id3Offset = payloadStart
                        id3Size = clampedSize
                    }
                }
            }

            if (!source.canSeek && (chunkId == "DSD " || chunkId == "DST ")) {
                // In forward-only stream mode we cannot seek past multi-GB DSD data.
                break
            }
            val nextPos = payloadStart + dataSize + pad
            if (nextPos <= payloadStart || nextPos > formEnd) break
            if (!source.seekTo(nextPos)) break
        }

        val actualLength = source.totalLength
        if (id3Offset == null && source.canSeek && actualLength != null && actualLength > formEnd) {
            val postForm = DsdHeaderTailProbe.probeDffPostFormId3(source, formEnd, actualLength)
            if (postForm != null) {
                id3Offset = postForm.first
                id3Size = postForm.second
            }
        }

        val rate = samplingRateHz ?: return null
        val channels = channelCount ?: return null
        val isCompressed = compressionType.equals("DST", ignoreCase = true)
        val sampleCountPerChannel = when {
            !isCompressed && soundDataBytes != null && soundDataBytes > 0L ->
                (soundDataBytes * 8L) / channels.toLong()
            isCompressed && dstNumFrames != null && dstFrameRate != null ->
                (dstNumFrames / dstFrameRate.toLong()) * rate.toLong() +
                    ((dstNumFrames % dstFrameRate.toLong()) * rate.toLong()) / dstFrameRate.toLong()
            else -> 0L
        }
        val durationMs = when {
            !isCompressed && sampleCountPerChannel > 0L ->
                computeDurationMs(sampleCountPerChannel, rate)
            isCompressed && dstNumFrames != null && dstFrameRate != null ->
                computeDurationMs(dstNumFrames, dstFrameRate)
            else -> 0L
        }
        val bitRateKbps = if (!isCompressed) {
            ((rate.toLong() * channels.toLong()) / 1_000L).toInt().takeIf { it > 0 }
        } else if (soundDataBytes != null && durationMs > 0L) {
            ((soundDataBytes * 8L) / durationMs).toInt().takeIf { it > 0 }
        } else {
            null
        }

        return DsdAudioHeader(
            format = DsdContainerFormat.DFF,
            samplingRateHz = rate,
            channelCount = channels,
            bitsPerSample = 1,
            sampleCountPerChannel = sampleCountPerChannel,
            durationMs = durationMs,
            bitRateKbps = bitRateKbps,
            compressionType = compressionType ?: "DSD",
            isCompressed = isCompressed,
            id3Offset = id3Offset,
            id3Size = id3Size,
        )
    }

    private fun ascii(b: ByteArray, o: Int, len: Int): String =
        String(b, o, len, Charsets.ISO_8859_1)

    private fun readUInt16BE(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun readUInt32LE(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFFL) or
            ((b[o + 1].toLong() and 0xFFL) shl 8) or
            ((b[o + 2].toLong() and 0xFFL) shl 16) or
            ((b[o + 3].toLong() and 0xFFL) shl 24)

    private fun readInt64LE(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFFL) or
            ((b[o + 1].toLong() and 0xFFL) shl 8) or
            ((b[o + 2].toLong() and 0xFFL) shl 16) or
            ((b[o + 3].toLong() and 0xFFL) shl 24) or
            ((b[o + 4].toLong() and 0xFFL) shl 32) or
            ((b[o + 5].toLong() and 0xFFL) shl 40) or
            ((b[o + 6].toLong() and 0xFFL) shl 48) or
            ((b[o + 7].toLong() and 0xFFL) shl 56)

    private fun readUInt32BE(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFFL) shl 24) or
            ((b[o + 1].toLong() and 0xFFL) shl 16) or
            ((b[o + 2].toLong() and 0xFFL) shl 8) or
            (b[o + 3].toLong() and 0xFFL)

    private fun readInt64BE(b: ByteArray, o: Int): Long =
        (readUInt32BE(b, o) shl 32) or readUInt32BE(b, o + 4)

    private fun computeDurationMs(count: Long, rateHz: Int): Long {
        if (count <= 0L || rateHz <= 0) return 0L
        val rate = rateHz.toLong()
        return (count / rate) * 1_000L + ((count % rate) * 1_000L) / rate
    }

    internal interface ByteSource {
        val position: Long
        val totalLength: Long?
        val canSeek: Boolean
        fun peek(dest: ByteArray): Int
        fun readExact(dest: ByteArray): Boolean
        fun skipBytes(count: Long): Boolean
        fun seekTo(pos: Long): Boolean
    }

    private class ByteArraySource(
        private val data: ByteArray,
        override val totalLength: Long? = data.size.toLong(),
    ) : ByteSource {
        private var pos = 0
        override val position: Long get() = pos.toLong()
        override val canSeek: Boolean get() = true

        override fun peek(dest: ByteArray): Int {
            val avail = (data.size - pos).coerceAtLeast(0)
            val count = minOf(dest.size, avail)
            data.copyInto(dest, 0, pos, pos + count)
            return count
        }

        override fun readExact(dest: ByteArray): Boolean {
            if (pos + dest.size > data.size) return false
            data.copyInto(dest, 0, pos, pos + dest.size)
            pos += dest.size
            return true
        }

        override fun skipBytes(count: Long): Boolean {
            if (count < 0L || pos.toLong() + count > data.size.toLong()) return false
            pos += count.toInt()
            return true
        }

        override fun seekTo(pos: Long): Boolean {
            if (pos < 0L || pos > data.size.toLong()) return false
            this.pos = pos.toInt()
            return true
        }
    }

    private class ChannelSource(
        private val channel: SeekableByteChannel,
        private val startOffset: Long,
        override val totalLength: Long,
    ) : ByteSource {
        private var pos = 0L
        override val position: Long get() = pos
        override val canSeek: Boolean get() = true

        init {
            channel.position(startOffset)
        }

        override fun peek(dest: ByteArray): Int {
            val avail = (totalLength - pos).coerceAtLeast(0L)
            val toRead = minOf(dest.size.toLong(), avail).toInt()
            if (toRead <= 0) return 0
            channel.position(startOffset + pos)
            val buf = ByteBuffer.wrap(dest, 0, toRead)
            var total = 0
            while (buf.hasRemaining()) {
                val read = channel.read(buf)
                if (read <= 0) break
                total += read
            }
            channel.position(startOffset + pos)
            return total
        }

        override fun readExact(dest: ByteArray): Boolean {
            if (dest.isEmpty()) return true
            if (dest.size.toLong() > totalLength - pos) return false
            channel.position(startOffset + pos)
            val buf = ByteBuffer.wrap(dest)
            while (buf.hasRemaining()) {
                val read = channel.read(buf)
                if (read <= 0) return false
            }
            pos += dest.size.toLong()
            return true
        }

        override fun skipBytes(count: Long): Boolean {
            if (count < 0L || count > totalLength - pos) return false
            pos += count
            channel.position(startOffset + pos)
            return true
        }

        override fun seekTo(pos: Long): Boolean {
            if (pos < 0L || pos > totalLength) return false
            this.pos = pos
            channel.position(startOffset + pos)
            return true
        }
    }
}
