package com.amplayer.navidrome.core.playback.media.opus

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.OpusUtil
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ogg.OggExtractor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Adds container-declared end padding to Media3's Ogg Opus format before decoding starts. */
@UnstableApi
internal class OggOpusPaddingExtractor(private val ogg: OggExtractor) : Extractor by ogg {
    private var streamSerial: Int? = null
    private var audioStart = 0L
    private var phase = Phase.START
    private var padding = 0

    override fun sniff(input: ExtractorInput): Boolean {
        streamSerial = null
        val header = ByteArray(28)
        if (input.peekFully(header, 0, header.size, true) &&
            header.startsWith(0, CAPTURE) && header[5].toInt() == 2 &&
            header[26].toInt() == 1 && (header[27].toInt() and 255) >= 19
        ) {
            val signature = ByteArray(8)
            input.peekFully(signature, 0, signature.size)
            if (signature.contentEquals(OPUS_HEAD)) {
                streamSerial = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(14)
            }
        }
        input.resetPeekPosition()
        return ogg.sniff(input)
    }

    override fun init(output: ExtractorOutput) {
        ogg.init(object : ExtractorOutput by output {
            override fun track(id: Int, type: Int): TrackOutput {
                val track = output.track(id, type)
                return object : TrackOutput by track {
                    override fun format(format: Format) = track.format(
                        if (padding == 0) format else format.buildUpon().setEncoderPadding(padding).build(),
                    )

                    override fun sampleData(data: DataReader, length: Int, allowEndOfInput: Boolean): Int =
                        track.sampleData(data, length, allowEndOfInput)

                    override fun sampleData(data: ParsableByteArray, length: Int) = track.sampleData(data, length)
                }
            }
        })
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val serial = streamSerial
        if (serial == null || input.length == C.LENGTH_UNSET.toLong() || phase == Phase.PLAYBACK) {
            return ogg.read(input, seekPosition)
        }
        if (phase == Phase.START) {
            audioStart = input.position
            val tailStart = maxOf(audioStart, input.length - TAIL_BYTES)
            if (tailStart != audioStart) {
                phase = Phase.TAIL
                seekPosition.position = tailStart
                return Extractor.RESULT_SEEK
            }
        }
        val size = input.length - input.position
        if (size in 1..TAIL_BYTES.toLong()) {
            val tail = ByteArray(size.toInt())
            if (input.peekFully(tail, 0, tail.size, true)) padding = opusPadding(tail, serial)
            input.resetPeekPosition()
        }
        phase = Phase.PLAYBACK
        if (input.position != audioStart) {
            seekPosition.position = audioStart
            return Extractor.RESULT_SEEK
        }
        return ogg.read(input, seekPosition)
    }

    private enum class Phase { START, TAIL, PLAYBACK }
}

private const val TAIL_BYTES = 2 * (27 + 255 + 255 * 255)
private val CAPTURE = "OggS".toByteArray(Charsets.US_ASCII)
private val OPUS_HEAD = "OpusHead".toByteArray(Charsets.US_ASCII)

/** RFC 7845 §4.4. Whole-packet regions without a reliable final trim fall back to Media3. */
@UnstableApi
internal fun opusPadding(tail: ByteArray, serial: Int): Int {
    val fields = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
    var previous: Page? = null
    var offset = 0
    while (offset + 27 <= tail.size) {
        if (!tail.startsWith(offset, CAPTURE) || fields.get(offset + 4).toInt() != 0) {
            offset++
            continue
        }
        val segmentCount = fields.get(offset + 26).toInt() and 255
        val body = offset + 27 + segmentCount
        if (body > tail.size) break
        var end = body
        for (segment in offset + 27 until body) end += tail[segment].toInt() and 255
        if (end > tail.size || !validCrc(tail, offset, end, fields.getInt(offset + 22))) {
            offset++
            continue
        }
        val flags = fields.get(offset + 5).toInt() and 255
        val granule = fields.getLong(offset + 6)
        val sequence = fields.getInt(offset + 18)
        if (fields.getInt(offset + 14) != serial) {
            previous = null
        } else if (flags and 4 != 0) {
            // Only a terminal page in the same logical stream can describe a track boundary.
            val prior = previous ?: return 0
            if (end != tail.size || prior.sequence + 1 != sequence || prior.granule !in 0..granule || flags and 1 != 0) return 0
            val packet = ByteArray(2)
            var packetStart = body
            var packetSize = 0
            var samples = 0L
            var lastPacketSamples = 0L
            for (segment in offset + 27 until body) {
                val lace = tail[segment].toInt() and 255
                packetSize += lace
                if (lace == 255) continue
                if (packetSize == 0) return 0
                packet[0] = tail[packetStart]
                packet[1] = if (packetSize >= 2) tail[packetStart + 1] else 0
                lastPacketSamples = OpusUtil.getPacketDurationUs(packet) * 48 / 1000
                if (lastPacketSamples !in 120..5760) return 0
                samples += lastPacketSamples
                packetStart += packetSize
                packetSize = 0
            }
            if (packetSize != 0) return 0
            val discard = samples - (granule - prior.granule)
            return if (discard in 0..lastPacketSamples) discard.toInt() else 0
        } else {
            previous = Page(sequence, granule)
        }
        offset = end
    }
    return 0
}

private data class Page(val sequence: Int, val granule: Long)

private fun ByteArray.startsWith(offset: Int, prefix: ByteArray): Boolean =
    prefix.indices.all { this[offset + it] == prefix[it] }

private val crcTable = IntArray(256) { index ->
    var value = index shl 24
    repeat(8) { value = (value shl 1) xor if (value < 0) 0x04c11db7 else 0 }
    value
}

private fun validCrc(bytes: ByteArray, start: Int, end: Int, expected: Int): Boolean {
    var checksum = 0
    for (position in start until end) {
        val value = if (position - start in 22..25) 0 else bytes[position].toInt() and 255
        checksum = (checksum shl 8) xor crcTable[(checksum ushr 24) xor value]
    }
    return checksum == expected
}
