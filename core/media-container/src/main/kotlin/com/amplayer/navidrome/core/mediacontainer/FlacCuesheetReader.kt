package com.amplayer.navidrome.core.mediacontainer

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.Locale

data class FlacStreamInfo(
    val sampleRateHz: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val totalSamples: Long,
) {
    val durationMs: Long
        get() = if (sampleRateHz > 0 && totalSamples > 0L) {
            (totalSamples * 1_000L) / sampleRateHz
        } else {
            0L
        }
}

data class FlacCueIndexPoint(
    val number: Int,
    val offsetSamples: Long,
)

data class FlacCueTrack(
    val number: Int,
    val offsetSamples: Long,
    val isAudio: Boolean,
    val preEmphasis: Boolean,
    val isrc: String?,
    val indexPoints: List<FlacCueIndexPoint>,
) {
    /** Absolute sample offset for INDEX 00 if present in this track. */
    val index00SampleOffset: Long?
        get() = indexPoints.firstOrNull { it.number == 0 }?.let { offsetSamples + it.offsetSamples }

    /** Absolute sample offset for INDEX 01 if present, else the track's base offset. */
    val index01SampleOffset: Long
        get() = indexPoints.firstOrNull { it.number == 1 }?.let { offsetSamples + it.offsetSamples }
            ?: offsetSamples

    fun startFrame75(sampleRateHz: Int): Long? {
        if (sampleRateHz <= 0) return null
        return samplesToFrames75(index01SampleOffset, sampleRateHz)
    }

    fun pregapFrames75(sampleRateHz: Int): Long? {
        if (sampleRateHz <= 0) return null
        val idx00 = index00SampleOffset ?: return null
        val idx01 = index01SampleOffset
        if (idx01 <= idx00) return null
        return samplesToFrames75(idx01 - idx00, sampleRateHz)
    }
}

data class FlacCuesheet(
    val mediaCatalogNumber: String?,
    val leadInSamples: Long,
    val isCd: Boolean,
    val tracks: List<FlacCueTrack>,
) {
    /** Audio tracks excluding the CD lead-out track (170). */
    val audioTracks: List<FlacCueTrack>
        get() = tracks.filter { it.number in 1..99 && it.isAudio }
}

data class FlacPicture(
    val pictureType: Int,
    val mimeType: String,
    val description: String,
    val width: Int,
    val height: Int,
    val colorDepth: Int,
    val data: ByteArray,
)

data class FlacMetadataSummary(
    val streamInfo: FlacStreamInfo?,
    val vorbisVendor: String?,
    val vorbisComments: Map<String, List<String>>,
    val cuesheet: FlacCuesheet?,
    val hasEmbeddedArtwork: Boolean,
) {
    /** Embedded text CUE sheet stored inside Vorbis comment `CUESHEET`, if any. */
    val embeddedCueText: String?
        get() = vorbisComments["CUESHEET"]?.firstOrNull()?.takeIf { it.isNotBlank() }

    fun firstComment(vararg keys: String): String? {
        for (key in keys) {
            val value = vorbisComments[key.uppercase(Locale.ROOT)]?.firstOrNull { it.isNotBlank() }
            if (value != null) return value
        }
        return null
    }
}

/**
 * Pure-JVM, zero-Android-dependency reader for FLAC `STREAMINFO` (0), `VORBIS_COMMENT` (4),
 * `CUESHEET` (5), and `PICTURE` (6) metadata blocks, plus standalone Vorbis comment decoding.
 */
object FlacCuesheetReader {

    const val MAX_FLAC_BLOCKS: Int = 256
    const val MAX_VORBIS_COMMENT_BYTES: Int = 2 * 1024 * 1024
    const val MAX_CUESHEET_BYTES: Int = 1024 * 1024
    const val MAX_PICTURE_BYTES: Int = 16 * 1024 * 1024
    private const val MAX_STREAM_BYTES: Long = 8L * 1024 * 1024
    private const val CD_LEAD_OUT_TRACK = 170

    fun readMetadata(bytes: ByteArray): FlacMetadataSummary? = runCatching {
        readMetadataSource(ByteArraySource(bytes))
    }.getOrNull()

    fun readMetadata(channel: SeekableByteChannel): FlacMetadataSummary? = runCatching {
        readMetadataSource(ChannelSource(channel, startOffset = 0L, length = channel.size()))
    }.getOrNull()

    fun readMetadata(
        channel: SeekableByteChannel,
        startOffset: Long,
        length: Long,
    ): FlacMetadataSummary? = runCatching {
        if (startOffset < 0L || length <= 0L || startOffset > channel.size()) return null
        val boundedLen = minOf(length, channel.size() - startOffset)
        val savedPos = channel.position()
        try {
            readMetadataSource(ChannelSource(channel, startOffset = startOffset, length = boundedLen))
        } finally {
            runCatching { channel.position(savedPos) }
        }
    }.getOrNull()

    fun readMetadata(stream: InputStream): FlacMetadataSummary? = runCatching {
        readMetadataSource(StreamSource(stream, MAX_STREAM_BYTES))
    }.getOrNull()

    fun extractArtwork(bytes: ByteArray): ByteArray? = runCatching {
        extractArtworkSource(ByteArraySource(bytes))
    }.getOrNull()

    fun extractArtwork(channel: SeekableByteChannel): ByteArray? = runCatching {
        extractArtworkSource(ChannelSource(channel, startOffset = 0L, length = channel.size()))
    }.getOrNull()

    fun extractArtwork(
        channel: SeekableByteChannel,
        startOffset: Long,
        length: Long,
    ): ByteArray? = runCatching {
        if (startOffset < 0L || length <= 0L || startOffset > channel.size()) return null
        val boundedLen = minOf(length, channel.size() - startOffset)
        val savedPos = channel.position()
        try {
            extractArtworkSource(ChannelSource(channel, startOffset = startOffset, length = boundedLen))
        } finally {
            runCatching { channel.position(savedPos) }
        }
    }.getOrNull()

    fun extractArtwork(stream: InputStream): ByteArray? = runCatching {
        extractArtworkSource(StreamSource(stream, MAX_PICTURE_BYTES.toLong() + 4L * 1024 * 1024))
    }.getOrNull()

    /**
     * Parses a Vorbis Comment payload (used by FLAC block type 4, Ogg Vorbis `\x03vorbis`, and
     * `OpusTags`) into `(vendor, uppercasedKey -> values)`.
     */
    fun parseVorbisComments(
        data: ByteArray,
        offset: Int = 0,
    ): Pair<String?, Map<String, List<String>>>? {
        var pos = offset
        if (pos < 0 || pos + 4 > data.size) return null
        val vendorLen = readUInt32LE(data, pos)
        pos += 4
        if (vendorLen < 0L || pos + vendorLen + 4L > data.size) return null
        val vendor = if (vendorLen > 0L) {
            String(data, pos, vendorLen.toInt(), Charsets.UTF_8).trim().ifEmpty { null }
        } else {
            null
        }
        pos += vendorLen.toInt()

        val commentCount = readUInt32LE(data, pos)
        pos += 4
        if (commentCount < 0L || commentCount > 10_000L) return null

        val map = LinkedHashMap<String, MutableList<String>>()
        for (i in 0 until commentCount.toInt()) {
            if (pos + 4 > data.size) break
            val len = readUInt32LE(data, pos)
            pos += 4
            if (len < 0L || pos + len > data.size) break
            val entry = String(data, pos, len.toInt(), Charsets.UTF_8)
            pos += len.toInt()
            val eq = entry.indexOf('=')
            if (eq <= 0) continue
            val key = entry.substring(0, eq).trim().uppercase(Locale.ROOT)
            if (key.isEmpty()) continue
            val value = entry.substring(eq + 1).replace("\u0000", "").trim()
            if (value.isNotEmpty()) {
                map.getOrPut(key) { ArrayList(1) }.add(value)
            }
        }
        return vendor to map
    }

    /**
     * Parses a binary FLAC `METADATA_BLOCK_CUESHEET` (type 5) payload according to the Xiph FLAC
     * specification.
     */
    fun parseCuesheetBlock(data: ByteArray): FlacCuesheet? {
        if (data.size < 396) return null
        val catalog = asciiTrimNul(data, 0, 128)
        val leadInSamples = readInt64BE(data, 128)
        if (leadInSamples < 0L) return null
        val isCd = (data[136].toInt() and 0x80) != 0
        // Bytes 137..394 are reserved (258 bytes).
        val trackCount = data[395].toInt() and 0xFF
        if (trackCount == 0 || trackCount > 100) return null

        var pos = 396
        val tracks = ArrayList<FlacCueTrack>(trackCount)
        for (t in 0 until trackCount) {
            if (pos + 36 > data.size) return null
            val offsetSamples = readInt64BE(data, pos)
            if (offsetSamples < 0L) return null
            val trackNumber = data[pos + 8].toInt() and 0xFF
            val isrc = asciiTrimNul(data, pos + 9, 12)
            val flagsByte = data[pos + 21].toInt() and 0xFF
            val isAudio = (flagsByte and 0x80) == 0 // Bit 7: 0 = audio, 1 = non-audio
            val preEmphasis = (flagsByte and 0x40) != 0
            // Bytes pos+22 .. pos+34 are 13 reserved bytes.
            val numIndexPoints = data[pos + 35].toInt() and 0xFF
            pos += 36

            if (pos + numIndexPoints * 12 > data.size) return null
            val indices = ArrayList<FlacCueIndexPoint>(numIndexPoints)
            for (idx in 0 until numIndexPoints) {
                val indexOffset = readInt64BE(data, pos)
                if (indexOffset < 0L) return null
                val pointNumber = data[pos + 8].toInt() and 0xFF
                pos += 12
                indices += FlacCueIndexPoint(
                    number = pointNumber,
                    offsetSamples = indexOffset,
                )
            }
            tracks += FlacCueTrack(
                number = trackNumber,
                offsetSamples = offsetSamples,
                isAudio = isAudio,
                preEmphasis = preEmphasis,
                isrc = isrc,
                indexPoints = indices,
            )
        }
        return FlacCuesheet(
            mediaCatalogNumber = catalog,
            leadInSamples = leadInSamples,
            isCd = isCd,
            tracks = tracks,
        )
    }

    fun parseStreamInfo(data: ByteArray): FlacStreamInfo? {
        if (data.size < 34) return null
        val b10 = data[10].toInt() and 0xFF
        val b11 = data[11].toInt() and 0xFF
        val b12 = data[12].toInt() and 0xFF
        val b13 = data[13].toInt() and 0xFF
        val packed = (b10 shl 24) or (b11 shl 16) or (b12 shl 8) or b13
        val sampleRate = packed ushr 12
        val channels = ((packed ushr 9) and 0x07) + 1
        val bitsPerSample = ((packed ushr 4) and 0x1F) + 1
        val totalSamples = ((b13.toLong() and 0x0FL) shl 32) or
            ((data[14].toLong() and 0xFFL) shl 24) or
            ((data[15].toLong() and 0xFFL) shl 16) or
            ((data[16].toLong() and 0xFFL) shl 8) or
            (data[17].toLong() and 0xFFL)
        if (sampleRate <= 0 || channels <= 0 || bitsPerSample <= 0) return null
        return FlacStreamInfo(
            sampleRateHz = sampleRate,
            channels = channels,
            bitsPerSample = bitsPerSample,
            totalSamples = totalSamples,
        )
    }

    fun parsePictureBlock(data: ByteArray): FlacPicture? {
        if (data.size < 32) return null
        var pos = 0
        val pictureType = readUInt32BE(data, pos).toInt()
        pos += 4
        val mimeLen = readUInt32BE(data, pos)
        pos += 4
        if (mimeLen < 0L || pos + mimeLen + 4L > data.size) return null
        val mimeType = String(data, pos, mimeLen.toInt(), Charsets.ISO_8859_1).trim()
        pos += mimeLen.toInt()
        if (mimeType == "-->") return null

        val descLen = readUInt32BE(data, pos)
        pos += 4
        if (descLen < 0L || pos + descLen + 20L > data.size) return null
        val description = String(data, pos, descLen.toInt(), Charsets.UTF_8)
        pos += descLen.toInt()

        val width = readUInt32BE(data, pos).toInt()
        val height = readUInt32BE(data, pos + 4).toInt()
        val colorDepth = readUInt32BE(data, pos + 8).toInt()
        pos += 16 // width, height, colorDepth, indexedColorCount

        val dataLen = readUInt32BE(data, pos)
        pos += 4
        if (dataLen < 8L || pos + dataLen > data.size) return null
        return FlacPicture(
            pictureType = pictureType,
            mimeType = mimeType,
            description = description,
            width = width,
            height = height,
            colorDepth = colorDepth,
            data = data.copyOfRange(pos, pos + dataLen.toInt()),
        )
    }

    private fun readMetadataSource(source: ByteSource): FlacMetadataSummary? {
        if (!seekToFlacMagic(source)) return null
        val header = ByteArray(4)
        var streamInfo: FlacStreamInfo? = null
        var vendor: String? = null
        val comments = LinkedHashMap<String, MutableList<String>>()
        var cuesheet: FlacCuesheet? = null
        var hasArtwork = false

        var blocks = 0
        while (blocks < MAX_FLAC_BLOCKS && source.readExact(header)) {
            blocks++
            val isLast = (header[0].toInt() and 0x80) != 0
            val blockType = header[0].toInt() and 0x7F
            val length = ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or
                (header[3].toInt() and 0xFF)
            if (length < 0) return null

            when {
                blockType == 0 && length >= 34 && length <= 4096 -> {
                    val payload = ByteArray(length)
                    if (!source.readExact(payload)) return null
                    if (streamInfo == null) streamInfo = parseStreamInfo(payload)
                }
                blockType == 4 && length in 8..MAX_VORBIS_COMMENT_BYTES -> {
                    val payload = ByteArray(length)
                    if (!source.readExact(payload)) return null
                    parseVorbisComments(payload)?.let { (parsedVendor, parsedComments) ->
                        if (vendor == null) vendor = parsedVendor
                        for ((k, vals) in parsedComments) {
                            comments.getOrPut(k) { ArrayList(vals.size) }.addAll(vals)
                        }
                    }
                }
                blockType == 5 && length in 396..MAX_CUESHEET_BYTES -> {
                    val payload = ByteArray(length)
                    if (!source.readExact(payload)) return null
                    if (cuesheet == null) cuesheet = parseCuesheetBlock(payload)
                }
                blockType == 6 && length in 32..MAX_PICTURE_BYTES -> {
                    // Check header without allocating the full picture payload.
                    val peekLen = minOf(length, 256)
                    val peek = ByteArray(peekLen)
                    if (!source.readExact(peek)) return null
                    if (isEmbeddedFlacPictureHeader(peek)) {
                        hasArtwork = true
                    }
                    val remaining = length - peekLen
                    if (remaining > 0 && !source.skipBytes(remaining.toLong())) return null
                }
                else -> {
                    if (!source.skipBytes(length.toLong())) return null
                }
            }
            if (isLast) break
        }

        if (streamInfo == null && comments.isEmpty() && cuesheet == null && !hasArtwork) {
            return null
        }
        return FlacMetadataSummary(
            streamInfo = streamInfo,
            vorbisVendor = vendor,
            vorbisComments = comments,
            cuesheet = cuesheet,
            hasEmbeddedArtwork = hasArtwork,
        )
    }

    private fun extractArtworkSource(source: ByteSource): ByteArray? {
        if (!seekToFlacMagic(source)) return null
        val header = ByteArray(4)
        var fallback: ByteArray? = null
        var blocks = 0
        while (blocks < MAX_FLAC_BLOCKS && source.readExact(header)) {
            blocks++
            val isLast = (header[0].toInt() and 0x80) != 0
            val blockType = header[0].toInt() and 0x7F
            val length = ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or
                (header[3].toInt() and 0xFF)
            if (length < 0) break

            if (blockType == 6 && length in 40..MAX_PICTURE_BYTES) {
                val payload = ByteArray(length)
                if (!source.readExact(payload)) break
                val picture = parsePictureBlock(payload)
                if (picture != null) {
                    if (picture.pictureType == 3) return picture.data
                    if (fallback == null) fallback = picture.data
                }
            } else {
                if (!source.skipBytes(length.toLong())) break
            }
            if (isLast) break
        }
        return fallback
    }

    private fun seekToFlacMagic(source: ByteSource): Boolean {
        val header = ByteArray(10)
        val n = source.peek(header)
        if (n < 4) return false
        if (ascii(header, 0, 4) == "fLaC") {
            return source.skipBytes(4L)
        }
        if (n >= 10 && ascii(header, 0, 3) == "ID3") {
            val id3BodySize = readSynchsafe32(header, 6)
            val totalSkip = 10L + id3BodySize
            if (totalSkip <= 0L || !source.skipBytes(totalSkip)) return false
            val magic = ByteArray(4)
            if (!source.readExact(magic)) return false
            return ascii(magic, 0, 4) == "fLaC"
        }
        return false
    }

    private fun isEmbeddedFlacPictureHeader(peek: ByteArray): Boolean {
        if (peek.size < 12) return false
        val mimeLen = readUInt32BE(peek, 4)
        if (mimeLen < 0L || mimeLen > 128L) return false
        if (8 + mimeLen.toInt() > peek.size) return true
        val mime = String(peek, 8, mimeLen.toInt(), Charsets.ISO_8859_1).trim()
        return mime != "-->"
    }

    private fun asciiTrimNul(bytes: ByteArray, offset: Int, length: Int): String? {
        var end = offset
        val limit = offset + length
        while (end < limit && bytes[end] != 0.toByte()) {
            end++
        }
        if (end == offset) return null
        return String(bytes, offset, end - offset, Charsets.ISO_8859_1).trim().ifEmpty { null }
    }

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String =
        String(bytes, offset, length, Charsets.ISO_8859_1)

    private fun readUInt32LE(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFFL) or
            ((b[o + 1].toLong() and 0xFFL) shl 8) or
            ((b[o + 2].toLong() and 0xFFL) shl 16) or
            ((b[o + 3].toLong() and 0xFFL) shl 24)

    private fun readUInt32BE(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFFL) shl 24) or
            ((b[o + 1].toLong() and 0xFFL) shl 16) or
            ((b[o + 2].toLong() and 0xFFL) shl 8) or
            (b[o + 3].toLong() and 0xFFL)

    private fun readInt64BE(b: ByteArray, o: Int): Long =
        (readUInt32BE(b, o) shl 32) or readUInt32BE(b, o + 4)

    private fun readSynchsafe32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0x7FL) shl 21) or
            ((b[o + 1].toLong() and 0x7FL) shl 14) or
            ((b[o + 2].toLong() and 0x7FL) shl 7) or
            (b[o + 3].toLong() and 0x7FL)

    private interface ByteSource {
        fun peek(dest: ByteArray): Int
        fun readExact(dest: ByteArray): Boolean
        fun skipBytes(count: Long): Boolean
    }

    private class ByteArraySource(private val data: ByteArray) : ByteSource {
        private var pos = 0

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
    }

    private class ChannelSource(
        private val channel: SeekableByteChannel,
        private val startOffset: Long,
        private val length: Long,
    ) : ByteSource {
        private var pos = 0L

        init {
            channel.position(startOffset)
        }

        override fun peek(dest: ByteArray): Int {
            val avail = (length - pos).coerceAtLeast(0L)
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
            if (dest.size.toLong() > length - pos) return false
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
            if (count < 0L || count > length - pos) return false
            pos += count
            channel.position(startOffset + pos)
            return true
        }
    }

    private class StreamSource(
        private val input: InputStream,
        private val maxBytes: Long,
    ) : ByteSource {
        private val buffered = ByteArrayOutputStream(8192)
        private var data: ByteArray = ByteArray(0)
        private var eof = false
        private var pos = 0

        private fun ensureBuffered(target: Int): Boolean {
            if (target <= data.size) return true
            if (eof || target.toLong() > maxBytes) return false
            val chunk = ByteArray(8192)
            while (buffered.size() < target) {
                val maxRead = minOf(chunk.size.toLong(), maxBytes - buffered.size().toLong()).toInt()
                if (maxRead <= 0) {
                    eof = true
                    break
                }
                val read = input.read(chunk, 0, maxRead)
                if (read <= 0) {
                    eof = true
                    break
                }
                buffered.write(chunk, 0, read)
            }
            data = buffered.toByteArray()
            return data.size >= target
        }

        override fun peek(dest: ByteArray): Int {
            ensureBuffered(pos + dest.size)
            val avail = (data.size - pos).coerceAtLeast(0)
            val n = minOf(dest.size, avail)
            data.copyInto(dest, 0, pos, pos + n)
            return n
        }

        override fun readExact(dest: ByteArray): Boolean {
            if (!ensureBuffered(pos + dest.size)) return false
            data.copyInto(dest, 0, pos, pos + dest.size)
            pos += dest.size
            return true
        }

        override fun skipBytes(count: Long): Boolean {
            if (count < 0L || pos.toLong() + count > maxBytes) return false
            val target = pos + count.toInt()
            if (!ensureBuffered(target)) return false
            pos = target
            return true
        }
    }
}

private fun samplesToFrames75(samples: Long, sampleRateHz: Int): Long {
    if (sampleRateHz == 44_100) return samples / 588L
    return (samples * 75L) / sampleRateHz.toLong()
}
