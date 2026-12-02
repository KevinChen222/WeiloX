package com.amplayer.navidrome.core.playback.media.probe

import com.amplayer.navidrome.core.mediacontainer.IsoBox
import com.amplayer.navidrome.core.mediacontainer.IsoContainerWalker
import com.amplayer.navidrome.core.mediacontainer.boxes as containerBoxes
import com.amplayer.navidrome.core.mediacontainer.fourCc as containerFourCc
import com.amplayer.navidrome.core.mediacontainer.payload as containerPayload
import com.amplayer.navidrome.core.mediacontainer.u16 as containerU16
import com.amplayer.navidrome.core.mediacontainer.u32 as containerU32
import com.amplayer.navidrome.core.mediacontainer.u8 as containerU8
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Reads a seekable ISO BMFF asset. Offsets are relative to the asset, including for SAF file slices. */
internal object IsoAudioTracks {
    fun read(channel: FileChannel, start: Long, length: Long): List<AudioTrackInfo>? {
        val summary = IsoContainerWalker.read(channel, start, length) ?: return null
        val movie = summary.moov ?: return null
        return parseMovie(movie, summary.fragmented, summary.mediaBytes)
    }

    /**
     * Reads top-level headers and the movie metadata. [length] is the full asset length in bytes.
     * [readAt] starts at an asset-relative offset and fills the buffer up to its original limit.
     * Advance the buffer with put/read operations and leave flipping to this parser. Read errors propagate.
     */
    fun read(length: Long, readAt: (Long, ByteBuffer) -> Unit): List<AudioTrackInfo>? {
        val summary = IsoContainerWalker.read(length, readAt) ?: return null
        val movie = summary.moov ?: return null
        return parseMovie(movie, summary.fragmented, summary.mediaBytes)
    }

    private fun parseMovie(movie: ByteBuffer, fragmented: Boolean, mediaBytes: Long): List<AudioTrackInfo>? =
        parseOrNull {
            val children = movie.duplicate().boxes()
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

internal typealias ProbeBox = IsoBox

internal fun ByteBuffer.boxes(): List<ProbeBox> = containerBoxes()
internal fun List<ProbeBox>.payload(type: String): ByteBuffer? = containerPayload(type)
internal val ByteBuffer.u8: Int get() = containerU8()
internal val ByteBuffer.u16: Int get() = containerU16()
internal val ByteBuffer.u32: Long get() = containerU32()
internal fun ByteBuffer.fourCc(): String = containerFourCc()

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
