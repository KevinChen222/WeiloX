package com.amplayer.navidrome.core.playback.media.probe

import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Reads a seekable ISO BMFF asset. Offsets are relative to the asset, including for SAF file slices. */
internal object IsoAudioTracks {
    fun read(channel: FileChannel, start: Long, length: Long): List<AudioTrackInfo>? {
        if (start < 0 || length < 8 || length > Long.MAX_VALUE - start) return null
        return read(length) { offset, target ->
            val initialPosition = target.position()
            while (target.hasRemaining()) {
                val filePosition = start + offset + (target.position() - initialPosition)
                if (channel.read(target, filePosition) <= 0) throw java.io.EOFException()
            }
        }
    }

    /**
     * Reads top-level headers and the movie metadata. [length] is the full asset length in bytes.
     * [readAt] starts at an asset-relative offset and fills the buffer up to its original limit.
     * Advance the buffer with put/read operations and leave flipping to this parser. Read errors propagate.
     */
    fun read(length: Long, readAt: (Long, ByteBuffer) -> Unit): List<AudioTrackInfo>? {
        if (length < 8) return null
        fun readFully(offset: Long, target: ByteBuffer) {
            val end = target.limit()
            if (!target.hasRemaining()) return
            readAt(offset, target)
            if (target.limit() != end || target.position() != end) throw java.io.EOFException("Incomplete ISO BMFF range")
            target.flip()
        }

        var position = 0L
        var mediaBytes = 0L
        var movie: ByteBuffer? = null
        var fragmented = false
        val header = ByteBuffer.allocate(16)
        var boxCount = 0
        while (position < length) {
            if (++boxCount > 4096 || length - position < 8) return null
            header.clear().limit(8)
            readFully(position, header)
            val size32 = header.u32
            val type = header.fourCc()
            var headerSize = 8
            val size = when (size32) {
                0L -> length - position
                1L -> {
                    if (length - position < 16) return null
                    header.clear().limit(8)
                    readFully(position + 8, header)
                    headerSize = 16
                    header.long
                }
                else -> size32
            }
            if (size < headerSize || size > length - position) return null
            val payloadSize = size - headerSize
            when (type) {
                "moov" -> {
                    if (movie != null || payloadSize > 24 * 1024 * 1024) return null
                    movie = ByteBuffer.allocate(payloadSize.toInt())
                    readFully(position + headerSize, movie)
                }
                "moof" -> fragmented = true
                "mdat" -> mediaBytes += payloadSize
            }
            position += size
        }
        return movie?.let { parseMovie(it, fragmented, mediaBytes) }
    }

    private fun parseMovie(movie: ByteBuffer, fragmented: Boolean, mediaBytes: Long): List<AudioTrackInfo>? =
        parseOrNull {
            val children = movie.boxes()
            val complete = !fragmented && children.none { it.type == "mvex" }
            children.filter { it.type == "trak" }.mapNotNull { track ->
                parseOrNull { parseTrack(track.payload, complete, mediaBytes) }
            }
        }

    private fun parseTrack(track: ByteBuffer, complete: Boolean, mediaBytes: Long): AudioTrackInfo? {
        val boxes = track.boxes()
        val mdia = boxes.payload("mdia")?.boxes() ?: return null
        val handler = mdia.payload("hdlr") ?: return null
        handler.position(8)
        if (handler.fourCc() != "soun") return null
        val table = mdia.payload("minf")?.boxes()?.payload("stbl")?.boxes().orEmpty()
        val descriptions = table.payload("stsd")?.let { parseOrNull { parseDescriptions(it) } }
        val info = descriptions ?: AudioTrackInfo(AudioCodec.UNKNOWN)
        val trackId = boxes.payload("tkhd")?.let { parseOrNull { it.readTrackId() } }
        val bitrate = if (complete) {
            parseOrNull { trackBitrate(table, mdia.payload("mdhd"), info, mediaBytes) }
        } else {
            null
        }
        return info.copy(trackId = trackId, averageBitrateBps = bitrate)
    }

    private fun parseDescriptions(stsd: ByteBuffer): AudioTrackInfo? {
        require(stsd.int == 0) // FullBox version and flags
        val count = stsd.u32
        val entries = stsd.boxes()
        require(count == entries.size.toLong())
        return entries.map(::parseAudioSampleEntry).reduceOrNull { first, next ->
            AudioTrackInfo(
                codec = first.codec.takeIf { it == next.codec } ?: AudioCodec.UNKNOWN,
                profile = first.profile.takeIf { it == next.profile },
                dolbyAtmos = true.takeIf { first.dolbyAtmos == true || next.dolbyAtmos == true },
                sampleRateHz = first.sampleRateHz.takeIf { it == next.sampleRateHz },
                channelCount = first.channelCount.takeIf { it == next.channelCount },
                bitDepth = first.bitDepth.takeIf { it == next.bitDepth },
                sampleEntry = first.sampleEntry.takeIf { it == next.sampleEntry },
                channelLayout = first.channelLayout.takeIf { it == next.channelLayout },
            )
        }
    }

    private fun trackBitrate(table: List<ProbeBox>, mdhd: ByteBuffer?, info: AudioTrackInfo, mediaBytes: Long): Long? {
        val timeScale = mdhd?.readTimeScale() ?: return null
        val sizes = table.filter { it.type == "stsz" || it.type == "stz2" }.singleOrNull() ?: return null
        val (count, bytes) = sizes.readSampleSizes()
        if (count == 0L || bytes > mediaBytes) return null
        val times = table.payload("stts") ?: return null
        require(times.int == 0)
        val entries = times.u32
        require(entries * 8 == times.remaining().toLong())
        var samplesTimed = 0L
        var duration = 0L
        val dolbyUnit = dolbyAccessUnitDuration(info, timeScale)
        repeat(entries.toInt()) { index ->
            val samples = times.u32
            val delta = times.u32
            require(samples > 0 && delta > 0 && samples <= count - samplesTimed)
            // ETSI TS 102 366 F.2: each ISO AC-3/E-AC-3 sample carries six audio blocks.
            // Some muxers shorten the last stts delta to express presentation trimming.
            if (dolbyUnit != null && delta != dolbyUnit) {
                require(index == entries.toInt() - 1 && samples == 1L && delta < dolbyUnit)
            }
            samplesTimed += samples
            duration = Math.addExact(duration, Math.multiplyExact(samples, dolbyUnit ?: delta))
        }
        if (samplesTimed != count) return null
        return averageBitrate(bytes, duration, timeScale)
    }

    private fun dolbyAccessUnitDuration(info: AudioTrackInfo, timeScale: Long): Long? {
        if (info.codec != AudioCodec.AC3 && info.codec != AudioCodec.EAC3) return null
        val sampleRate = info.sampleRateHz ?: return null
        val ticksPerUnit = timeScale * 1536L
        return (ticksPerUnit / sampleRate).takeIf { ticksPerUnit % sampleRate == 0L }
    }

    private fun ProbeBox.readSampleSizes(): Pair<Long, Long> {
        val data = payload
        require(data.int == 0)
        val field = data.u32
        val count = data.u32
        if (type == "stsz" && field != 0L) {
            require(!data.hasRemaining())
            return count to Math.multiplyExact(count, field)
        }
        val width = if (type == "stsz") 32L else field
        require(width == 4L || width == 8L || width == 16L || type == "stsz")
        require((width * count + 7) / 8 == data.remaining().toLong())
        var bytes = 0L
        when (width) {
            4L -> repeat(data.remaining()) { i ->
                val packed = data.u8
                bytes += packed ushr 4
                if (i * 2L + 1 < count) bytes += packed and 0x0f
            }
            8L -> repeat(count.toInt()) { bytes += data.u8 }
            16L -> repeat(count.toInt()) { bytes += data.u16 }
            32L -> repeat(count.toInt()) { bytes += data.u32 }
        }
        return count to bytes
    }

    private fun ByteBuffer.readTimeScale(): Long? = when (u8) {
        0 -> apply { position(12) }.u32
        1 -> apply { position(20) }.u32
        else -> null
    }

    private fun ByteBuffer.readTrackId(): Long? = readTimeScale()?.takeIf { it > 0 }
}

internal data class ProbeBox(val type: String, val payload: ByteBuffer)

internal fun ByteBuffer.boxes(): List<ProbeBox> = buildList {
    while (hasRemaining()) {
        require(size < 4096 && remaining() >= 8)
        val size32 = u32
        val type = fourCc()
        val payloadSize = when (size32) {
            0L -> remaining().toLong()
            1L -> {
                val extendedSize = long
                require(extendedSize >= 16)
                extendedSize - 16
            }
            else -> size32 - 8
        }
        require(payloadSize in 0..remaining().toLong())
        val end = position() + payloadSize.toInt()
        add(ProbeBox(type, duplicate().apply { limit(end) }.slice()))
        position(end)
    }
}

internal fun List<ProbeBox>.payload(type: String): ByteBuffer? =
    singleOrNull { it.type == type }?.payload?.duplicate()

internal val ByteBuffer.u8 get() = get().toInt() and 0xff
internal val ByteBuffer.u16 get() = short.toInt() and 0xffff
internal val ByteBuffer.u32 get() = int.toLong() and 0xffff_ffffL
internal fun ByteBuffer.fourCc(): String = ByteArray(4).also(::get).toString(Charsets.ISO_8859_1)

internal inline fun <T> parseOrNull(parse: () -> T): T? = try {
    parse()
} catch (_: IllegalArgumentException) {
    null
} catch (_: IndexOutOfBoundsException) {
    null
} catch (_: java.nio.BufferUnderflowException) {
    null
} catch (_: ArithmeticException) {
    null
}
