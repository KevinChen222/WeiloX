package com.amplayer.navidrome.core.playback.media.aiff

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import java.nio.ByteBuffer

/** Progressive AIFF/AIFC PCM reader. Byte ranges and timestamps are indexed by whole PCM frames. */
@UnstableApi
internal class AiffExtractor : Extractor {
    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private val header = ByteArray(22)
    private val fields = ByteBuffer.wrap(header)
    private var formEnd = 0L
    private var compressedForm = false
    private var pcm: Pcm? = null
    private var dataStart = 0L
    private var dataEnd = 0L
    private var pendingPosition = 0L

    override fun sniff(input: ExtractorInput): Boolean =
        input.peekFully(header, 0, 12, true) && fields.getInt(0) == FORM &&
            (fields.getInt(8) == AIFF || fields.getInt(8) == AIFC)

    override fun init(output: ExtractorOutput) {
        this.output = output
        track = output.track(0, C.TRACK_TYPE_AUDIO)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (dataStart == 0L) return readHeader(input, seekPosition)
        val format = checkNotNull(pcm)
        val position = input.position
        if (position >= dataEnd) return Extractor.RESULT_END_OF_INPUT
        if (position < dataStart || (position - dataStart) % format.frameBytes != 0L) {
            return requestPosition(dataStart, input, seekPosition)
        }
        val frames = minOf((dataEnd - position) / format.frameBytes, 1024).toInt()
        val bytes = frames * format.frameBytes
        buffers.reset(bytes)
        input.readFully(buffers.data, 0, bytes)
        if (format.encoding == C.ENCODING_PCM_8BIT) {
            // AIFF stores signed bytes. Media3 uses unsigned PCM8.
            for (i in 0 until bytes) buffers.data[i] = (buffers.data[i].toInt() xor 0x80).toByte()
        }
        track.sampleData(buffers, bytes)
        track.sampleMetadata(format.timeUs((position - dataStart) / format.frameBytes), C.BUFFER_FLAG_KEY_FRAME,
            bytes, 0, null)
        return Extractor.RESULT_CONTINUE
    }

    private val buffers = androidx.media3.common.util.ParsableByteArray()

    private fun readHeader(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (pendingPosition > input.position) return requestPosition(pendingPosition, input, seekPosition)
        if (formEnd == 0L) {
            input.readFully(header, 0, 12)
            val type = fields.getInt(8)
            if (fields.getInt(0) != FORM || (type != AIFF && type != AIFC)) malformed("Invalid AIFF FORM")
            val declaredEnd = 8 + unsignedInt(4)
            formEnd = if (input.length == C.LENGTH_UNSET.toLong()) declaredEnd else minOf(input.length, declaredEnd)
            compressedForm = type == AIFC
        }
        if (input.position + 8 > formEnd) malformed("Missing AIFF COMM or SSND")
        input.readFully(header, 0, 8)
        val type = fields.getInt(0)
        val size = unsignedInt(4)
        val chunkEnd = input.position + size
        if (chunkEnd > formEnd) malformed("AIFF chunk exceeds FORM or input length")
        when (type) {
            COMM -> {
                val sizeNeeded = if (compressedForm) 22 else 18
                if (size < sizeNeeded) malformed("Incomplete AIFF COMM")
                input.readFully(header, 0, sizeNeeded)
                pcm = parsePcm()
            }
            SSND -> {
                val format = pcm ?: malformed("AIFF COMM must precede SSND")
                if (size < 8) malformed("Incomplete AIFF SSND")
                input.readFully(header, 0, 8)
                val offset = unsignedInt(0)
                if (offset > size - 8) malformed("Invalid AIFF SSND offset")
                dataStart = input.position + offset
                val frames = format.frameCount
                if (frames == 0L || frames > (chunkEnd - dataStart) / format.frameBytes) {
                    malformed("AIFF PCM frame count exceeds SSND or is empty")
                }
                dataEnd = dataStart + frames * format.frameBytes
                track.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                    .setSampleRate(format.rate).setChannelCount(format.channels).setPcmEncoding(format.encoding).build())
                output.seekMap(PcmSeekMap(format, dataStart))
                output.endTracks()
                return requestPosition(dataStart, input, seekPosition)
            }
        }
        pendingPosition = chunkEnd + (size and 1)
        return requestPosition(pendingPosition, input, seekPosition)
    }

    private fun requestPosition(target: Long, input: ExtractorInput, seekPosition: PositionHolder): Int {
        val distance = target - input.position
        if (distance in 0..8192) {
            input.skipFully(distance.toInt())
            return Extractor.RESULT_CONTINUE
        }
        seekPosition.position = target
        return Extractor.RESULT_SEEK
    }

    private fun parsePcm(): Pcm {
        val channels = fields.getShort(0).toInt() and 0xffff
        val frames = unsignedInt(2)
        val bits = fields.getShort(6).toInt() and 0xffff
        val exponent = fields.getShort(8).toInt() and 0xffff
        // Extended80 values for supported sample rates are positive, normalized integers.
        if (exponent !in 16383..16402) malformed("Invalid AIFF sample rate")
        val mantissa = fields.getLong(10)
        val shift = 63 - (exponent - 16383)
        val rate = (mantissa ushr shift).toInt()
        if (mantissa >= 0 || mantissa != (rate.toLong() shl shift)) malformed("Invalid AIFF sample rate")
        if (channels !in 1..8) malformed("Unsupported AIFF channel count")
        val compression = if (compressedForm) fields.getInt(18) else NONE
        val encoding = when (compression) {
            NONE, TWOS -> when (bits) {
                8 -> C.ENCODING_PCM_8BIT
                16 -> C.ENCODING_PCM_16BIT_BIG_ENDIAN
                24 -> C.ENCODING_PCM_24BIT_BIG_ENDIAN
                32 -> C.ENCODING_PCM_32BIT_BIG_ENDIAN
                else -> C.ENCODING_INVALID
            }
            SOWT -> when (bits) {
                8 -> C.ENCODING_PCM_8BIT
                16 -> C.ENCODING_PCM_16BIT
                24 -> C.ENCODING_PCM_24BIT
                32 -> C.ENCODING_PCM_32BIT
                else -> C.ENCODING_INVALID
            }
            FL32, FL32_UPPER -> if (bits == 32) C.ENCODING_PCM_FLOAT_BIG_ENDIAN else C.ENCODING_INVALID
            else -> C.ENCODING_INVALID
        }
        if (encoding == C.ENCODING_INVALID) {
            throw ParserException.createForUnsupportedContainerFeature("Unsupported AIFF/AIFC compression or sample size")
        }
        return Pcm(channels, rate, frames, channels * (bits / 8), encoding)
    }

    private fun unsignedInt(start: Int) = fields.getInt(start).toLong() and 0xffffffffL

    override fun seek(position: Long, timeUs: Long) = Unit
    override fun release() = Unit

    private data class Pcm(val channels: Int, val rate: Int, val frameCount: Long, val frameBytes: Int, val encoding: Int) {
        fun timeUs(frame: Long): Long = (frame * C.MICROS_PER_SECOND + rate - 1) / rate
    }

    private class PcmSeekMap(private val pcm: Pcm, private val start: Long) : SeekMap {
        override fun isSeekable() = true
        override fun getDurationUs() = pcm.timeUs(pcm.frameCount)
        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            val frame = timeUs.coerceIn(0, durationUs) * pcm.rate / C.MICROS_PER_SECOND
            val previous = frame.coerceAtMost(pcm.frameCount - 1)
            val point = point(previous)
            return if (point.timeUs < timeUs && previous + 1 < pcm.frameCount) {
                SeekMap.SeekPoints(point, point(previous + 1))
            } else SeekMap.SeekPoints(point)
        }

        private fun point(frame: Long) = SeekPoint(pcm.timeUs(frame), start + frame * pcm.frameBytes)
    }

    private companion object {
        const val FORM = 0x464f524d
        const val AIFF = 0x41494646
        const val AIFC = 0x41494643
        const val COMM = 0x434f4d4d
        const val SSND = 0x53534e44
        const val NONE = 0x4e4f4e45
        const val TWOS = 0x74776f73
        const val SOWT = 0x736f7774
        const val FL32 = 0x666c3332
        const val FL32_UPPER = 0x464c3332

        fun malformed(message: String): Nothing = throw ParserException.createForMalformedContainer(message, null)
    }
}
