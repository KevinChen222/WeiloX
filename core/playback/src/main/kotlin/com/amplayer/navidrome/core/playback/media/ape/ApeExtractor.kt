package com.amplayer.navidrome.core.playback.media.ape

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Progressive Monkey's Audio extractor emitting FFmpeg-compatible packets. */
@UnstableApi
internal class ApeExtractor : Extractor {
    private data class Frame(val position: Long, val size: Int?, val skip: Int)

    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private var frames = emptyList<Frame>()
    private var frameIndex = 0
    private var sampleRate = 0
    private var blocksPerFrame = 0
    private var finalFrameBlocks = 0
    private var wavTailBytes = 0L
    private val packet = ParsableByteArray()

    override fun sniff(input: ExtractorInput): Boolean = sniffApe(input)

    override fun init(output: ExtractorOutput) {
        this.output = output
        track = output.track(0, C.TRACK_TYPE_AUDIO)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (frames.isEmpty()) parseHeaderAndSeekTable(input)
        val frame = frames.getOrNull(frameIndex) ?: return Extractor.RESULT_END_OF_INPUT
        if (input.position != frame.position) {
            seekPosition.position = frame.position
            return Extractor.RESULT_SEEK
        }

        val tail = if (frame.size == null) readLegacyTail(input) else null
        val size = frame.size ?: checkNotNull(tail).size
        // FFmpeg byte-swaps 32-bit words. Padding is in memory, outside the coded audio range.
        val packetSize = 8 + ((size + 3) and 3.inv())
        packet.reset(packetSize)
        val bytes = packet.data
        bytes.fill(0, 8 + size, packetSize)
        val blocks = if (frameIndex == frames.lastIndex) finalFrameBlocks else blocksPerFrame
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(blocks).putInt(frame.skip)
        if (tail == null) {
            val nextPosition = frames.getOrNull(frameIndex + 1)?.position
            val consumed = nextPosition?.let { minOf(size.toLong(), it - frame.position).toInt() } ?: size
            input.readFully(bytes, 8, consumed)
            if (consumed < size) {
                // The decoder needs the shared word in both packets. Leave it for the next frame.
                input.peekFully(bytes, 8 + consumed, size - consumed)
                input.resetPeekPosition()
            }
        } else {
            tail.copyInto(bytes, 8)
        }
        track.sampleData(packet, packetSize)
        track.sampleMetadata(timeUs(frameIndex), C.BUFFER_FLAG_KEY_FRAME, packetSize, 0, null)
        frameIndex++
        return Extractor.RESULT_CONTINUE
    }

    override fun seek(position: Long, timeUs: Long) {
        if (frames.isNotEmpty()) frameIndex = frameAt(timeUs)
    }

    override fun release() = Unit

    private fun timeUs(index: Int): Long = apeFrameTimeUs(index.toLong() * blocksPerFrame, sampleRate)

    private fun frameAt(targetUs: Long): Int {
        var low = 0
        var high = frames.lastIndex
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (timeUs(mid) <= targetUs) low = mid else high = mid - 1
        }
        return low
    }

    private fun parseHeaderAndSeekTable(input: ExtractorInput) {
        skipOptionalId3v2(input)
        val macStart = input.position
        val prefix = input.readLittleEndian(8)
        if (prefix.int != 0x2043414d) malformed("Invalid APE MAC header")
        val version = prefix.u16()
        val compression: Int
        val flags: Int
        val channels: Int
        val bitDepth: Int
        val frameCount: Int
        val seekBytes: Long
        var audioBytes: Long? = null
        var embeddedHeaderBytes = 0L

        if (version >= 3980) {
            val descriptor = input.readLittleEndian(44)
            val descriptorBytes = descriptor.u32()
            val headerBytes = descriptor.u32()
            seekBytes = descriptor.u32()
            embeddedHeaderBytes = descriptor.u32()
            val declaredAudioBytes = descriptor.long
            wavTailBytes = descriptor.u32()
            if (descriptorBytes < 52 || headerBytes < 24 || declaredAudioBytes < 0) malformed("Invalid APE descriptor")
            audioBytes = declaredAudioBytes.takeIf { it > 0 }
            skipExact(input, descriptorBytes - 52)
            val header = input.readLittleEndian(24)
            compression = header.u16()
            flags = header.u16()
            blocksPerFrame = header.int
            finalFrameBlocks = header.int
            frameCount = header.int
            bitDepth = header.u16()
            channels = header.u16()
            sampleRate = header.int
            skipExact(input, headerBytes - 24)
        } else {
            val header = input.readLittleEndian(24)
            compression = prefix.u16()
            flags = header.u16()
            channels = header.u16()
            sampleRate = header.int
            val wavHeaderBytes = header.u32()
            wavTailBytes = header.u32()
            frameCount = header.int
            finalFrameBlocks = header.int
            if (flags and 4 != 0) skipExact(input, 4)
            seekBytes = if (flags and 0x10 != 0) input.readLittleEndian(4).u32() * 4 else frameCount * 4L
            bitDepth = when {
                flags and 1 != 0 -> 8
                flags and 8 != 0 -> 24
                else -> 16
            }
            blocksPerFrame = when {
                version >= 3950 -> 73728 * 4
                version >= 3900 || (version >= 3800 && compression >= 4000) -> 73728
                else -> 9216
            }
            if (flags and 0x20 == 0) skipExact(input, wavHeaderBytes)
        }

        if (frameCount !in 1..2_000_000 || seekBytes / 4 < frameCount || sampleRate <= 0 || channels !in 1..2 ||
            blocksPerFrame !in 1..73728 * 4 || finalFrameBlocks !in 1..blocksPerFrame
        ) malformed("Invalid APE stream parameters")

        val seeks = input.readLittleEndian(frameCount * 4)
        skipExact(input, seekBytes - frameCount * 4L)
        val bitOffsets = if (version < 3810) ByteArray(frameCount).also { input.readFully(it, 0, it.size) } else null
        val firstPosition = input.position + embeddedHeaderBytes
        val audioEnd = audioBytes?.let {
            if (it > Long.MAX_VALUE - firstPosition) malformed("Invalid APE audio length")
            (firstPosition + it).also { end ->
                if (input.length >= 0 && end > input.length) malformed("Truncated APE audio data")
            }
        }

        val positions = LongArray(frameCount)
        positions[0] = firstPosition
        seeks.int // The first frame's position is derived from the header sizes.
        for (i in 1 until frameCount) {
            // Seek offsets are unsigned and wrap at 4 GiB. Each frame is smaller than that span.
            val delta = (seeks.u32() - (positions[i - 1] - macStart)) and UINT32_MASK
            if (delta !in 1..MAX_FRAME_BYTES.toLong()) malformed("Invalid APE seek entry")
            positions[i] = positions[i - 1] + delta
        }
        if (audioEnd != null && positions.last() >= audioEnd) malformed("APE seek entry past audio end")
        if (input.length >= 0 && positions.last() >= input.length) malformed("APE seek entry past end of input")
        frames = List(frameCount) { i ->
            val skipBytes = ((positions[i] - firstPosition) and 3).toInt()
            val pos = positions[i] - skipBytes
            val bitOffset = bitOffsets?.get(i)?.toInt() ?: 0
            if (bitOffset !in 0..7) malformed("Invalid APE bit offset")
            val size = if (i == positions.lastIndex) {
                audioEnd?.let { checkedFrameSize(it - pos) }
            } else {
                val alignedEnd = firstPosition + ((positions[i + 1] - firstPosition + 3) and 3L.inv())
                val bitOverlap = if (bitOffsets != null && bitOffsets[i + 1] != 0.toByte()) 4 else 0
                val end = alignedEnd + bitOverlap
                checkedFrameSize(minOf(end, audioEnd ?: input.length.takeIf { it >= 0 } ?: end) - pos)
            }
            Frame(pos, size, if (bitOffsets == null) skipBytes else skipBytes * 8 + bitOffset)
        }
        // Keep the normal forward path streaming, even on sources without range support.
        skipExact(input, embeddedHeaderBytes)
        val config = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(version.toShort()).putShort(compression.toShort()).putShort(flags.toShort()).putShort(bitDepth.toShort())
        track.format(
            Format.Builder().setSampleMimeType(LOCAL_APE_MIME).setSampleRate(sampleRate)
                .setChannelCount(channels).setInitializationData(listOf(config.array())).build(),
        )
        output.seekMap(ApeSeekMap())
        output.endTracks()
    }

    /** Legacy files have no coded byte length. Read at most one bounded tail and remove its tags. */
    private fun readLegacyTail(input: ExtractorInput): ByteArray {
        val tail = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer, 0, buffer.size)
            if (count == C.RESULT_END_OF_INPUT) break
            if (tail.size() + count > MAX_FRAME_BYTES) malformed("APE tail exceeds frame limit")
            tail.write(buffer, 0, count)
        }
        val bytes = tail.toByteArray()
        var end = bytes.size
        if (end >= 128 && String(bytes, end - 128, 3, Charsets.US_ASCII) == "TAG") end -= 128
        if (end >= 32 && String(bytes, end - 32, 8, Charsets.US_ASCII) == "APETAGEX") {
            val footer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val tagSize = footer.getInt(end - 20)
            val flags = footer.getInt(end - 12)
            if (tagSize in 32..end) {
                end -= tagSize
                if (flags < 0 && end >= 32 && String(bytes, end - 32, 8, Charsets.US_ASCII) == "APETAGEX") end -= 32
            }
        }
        return bytes.copyOf(checkedFrameSize(end - wavTailBytes))
    }

    private fun checkedFrameSize(size: Long): Int {
        if (size !in 1..MAX_FRAME_BYTES.toLong()) malformed("Invalid APE frame size: $size")
        return size.toInt()
    }

    private fun skipOptionalId3v2(input: ExtractorInput) {
        val header = ByteArray(10)
        while (true) {
            input.peekFully(header, 0, 4)
            if (String(header, 0, 3, Charsets.US_ASCII) != "ID3") {
                input.resetPeekPosition()
                return
            }
            input.peekFully(header, 4, 6)
            var size = 0
            for (i in 6..9) size = (size shl 7) or (header[i].toInt() and 0x7f)
            val footer = if (header[3] == 4.toByte() && header[5].toInt() and 0x10 != 0) 10 else 0
            input.resetPeekPosition()
            skipExact(input, 10L + size + footer)
        }
    }

    private fun skipExact(input: ExtractorInput, count: Long) {
        if (input.length >= 0 && count > input.length - input.position) malformed("Truncated APE header")
        var remaining = count
        while (remaining > 0) {
            val step = minOf(remaining, Int.MAX_VALUE.toLong()).toInt()
            input.skipFully(step)
            remaining -= step
        }
    }

    private fun ExtractorInput.readLittleEndian(size: Int): ByteBuffer =
        ByteBuffer.wrap(ByteArray(size).also { readFully(it, 0, size) }).order(ByteOrder.LITTLE_ENDIAN)

    private fun ByteBuffer.u16(): Int = short.toInt() and 0xffff
    private fun ByteBuffer.u32(): Long = int.toLong() and UINT32_MASK

    private inner class ApeSeekMap : SeekMap {
        override fun isSeekable(): Boolean = true
        override fun getDurationUs(): Long = apeFrameTimeUs(
            frames.lastIndex.toLong() * blocksPerFrame + finalFrameBlocks,
            sampleRate,
        )

        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            val index = frameAt(timeUs)
            return SeekMap.SeekPoints(SeekPoint(this@ApeExtractor.timeUs(index), frames[index].position))
        }
    }

    private fun malformed(message: String): Nothing = throw ParserException.createForMalformedContainer(message, null)

    companion object {
        private const val UINT32_MASK = 0xffff_ffffL
        private const val MAX_FRAME_BYTES = 16 * 1024 * 1024
    }
}
