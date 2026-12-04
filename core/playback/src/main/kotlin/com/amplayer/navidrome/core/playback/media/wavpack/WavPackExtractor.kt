package com.amplayer.navidrome.core.playback.media.wavpack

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
import com.amplayer.navidrome.core.mediacontainer.WavPackBlockReader
import java.io.EOFException
import java.util.TreeMap

internal const val AUDIO_WAVPACK_MIME = "audio/x-wavpack"

/** Emits one FFmpeg WavPack packet per complete INITIAL..FINAL block group. */
@UnstableApi
internal class WavPackExtractor : Extractor {
    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private val headerBytes = ByteArray(WavPackBlockReader.HEADER_SIZE)
    private val packetBuffer = ParsableByteArray()
    private var sampleRate = 0
    private var totalSamples = -1L
    private var inputLength = C.LENGTH_UNSET.toLong()
    private var pendingPosition: Long? = null
    private var seekTimeUs: Long? = null
    private val index = TreeMap<Long, Long>()

    override fun sniff(input: ExtractorInput): Boolean = try {
        input.peekFully(headerBytes, 0, headerBytes.size, true) &&
            WavPackBlockReader.readHeader(headerBytes) != null
    } catch (_: EOFException) {
        false
    } finally {
        input.resetPeekPosition()
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        track = output.track(0, C.TRACK_TYPE_AUDIO)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (input.length >= 0) inputLength = input.length
        pendingPosition?.let { target ->
            pendingPosition = null
            if (input.position != target) {
                seekPosition.position = target
                return Extractor.RESULT_SEEK
            }
        }

        val framePosition = input.position
        val first = readBlockHeader(input, allowEnd = true) ?: return Extractor.RESULT_END_OF_INPUT
        if (first.sampleCount == 0L) {
            input.skipFully(first.payloadSize)
            return Extractor.RESULT_CONTINUE
        }
        if (!first.initial) malformed("WavPack packet does not start with an INITIAL block")

        val skipFrame = seekTimeUs?.let { timeUs(first.sampleIndex + first.sampleCount) <= it } == true
        var metadata: WavPackBlockReader.Metadata? = null
        var channels = 0
        var frameBytes = 0
        var block = first
        do {
            frameBytes += headerBytes.size + block.payloadSize
            if (frameBytes > WavPackBlockReader.MAX_FRAME_BYTES) malformed("WavPack packet too large")
            channels += block.channels
            if (skipFrame) {
                input.skipFully(block.payloadSize)
            } else {
                packetBuffer.ensureCapacity(frameBytes)
                val payloadStart = frameBytes - block.payloadSize
                headerBytes.copyInto(packetBuffer.data, payloadStart - headerBytes.size)
                input.readFully(packetBuffer.data, payloadStart, block.payloadSize)
                if (sampleRate == 0) {
                    val blockMetadata = WavPackBlockReader.readMetadata(packetBuffer.data, payloadStart, frameBytes)
                    metadata = metadata?.merge(blockMetadata) ?: blockMetadata
                }
            }
            if (block.final) break
            block = checkNotNull(readBlockHeader(input, allowEnd = false))
            if (!block.continues(first)) malformed("Mismatched WavPack continuation block")
        } while (true)

        if (sampleRate == 0) {
            val info = checkNotNull(metadata)
            sampleRate = info.decoderRate(first) ?: malformed("Invalid or missing WavPack sample rate")
            if (info.channels != null && info.channels != channels) malformed("Mismatched WavPack channel count")
            totalSamples = first.totalSamples
            val version = byteArrayOf(first.version.toByte(), (first.version ushr 8).toByte())
            track.format(
                Format.Builder()
                    .setSampleMimeType(AUDIO_WAVPACK_MIME)
                    .setSampleRate(sampleRate)
                    .setChannelCount(channels)
                    // FFmpeg uses the version cookie. The first audio header describes the source PCM.
                    .setInitializationData(listOf(version, packetBuffer.data.copyOf(WavPackBlockReader.HEADER_SIZE)))
                    .build(),
            )
            remember(timeUs(first.sampleIndex), framePosition)
            output.seekMap(WavPackSeekMap())
            output.endTracks()
        }
        val ptsUs = timeUs(first.sampleIndex)
        remember(ptsUs, framePosition)
        if (!skipFrame) {
            seekTimeUs = null
            packetBuffer.reset(frameBytes)
            track.sampleData(packetBuffer, frameBytes)
            track.sampleMetadata(ptsUs, C.BUFFER_FLAG_KEY_FRAME, frameBytes, 0, null)
        }
        return Extractor.RESULT_CONTINUE
    }

    private fun readBlockHeader(input: ExtractorInput, allowEnd: Boolean): WavPackBlockReader.Header? = try {
        // Check the four-byte ID separately so a trailing tag needs no full block header.
        if (!input.readFully(headerBytes, 0, 4, allowEnd)) null
        else if (allowEnd && sampleRate > 0 && isTrailingTag()) null
        else {
            input.readFully(headerBytes, 4, headerBytes.size - 4)
            WavPackBlockReader.readHeader(headerBytes) ?: malformed("Invalid WavPack block header")
        }
    } catch (e: EOFException) {
        throw ParserException.createForMalformedContainer("Truncated WavPack block header", e)
    }

    private fun isTrailingTag(): Boolean = when (String(headerBytes, 0, 4, Charsets.US_ASCII)) {
        "APET" -> true
        else -> String(headerBytes, 0, 3, Charsets.US_ASCII) in listOf("TAG", "ID3")
    }

    override fun seek(position: Long, timeUs: Long) {
        if (index.isEmpty()) return
        val target = if (totalSamples > 0) timeUs.coerceIn(0, (durationUs() - 1).coerceAtLeast(0))
        else timeUs.coerceAtLeast(0)
        pendingPosition = pointAtOrBefore(target).position
        seekTimeUs = target
    }

    override fun release() = Unit

    private fun timeUs(sample: Long): Long = sample * C.MICROS_PER_SECOND / sampleRate
    private fun durationUs(): Long = if (totalSamples > 0) timeUs(totalSamples) else C.TIME_UNSET

    // Index only verified INITIAL positions. An uncached forward seek walks block headers
    // from the nearest checkpoint, so payload bytes and trailing tags cannot become seek points.
    private fun remember(time: Long, position: Long) = synchronized(index) {
        val last = index.floorKey(time)
        if (last == null || time - last >= C.MICROS_PER_SECOND) index[time] = position
    }

    private fun pointAtOrBefore(time: Long): SeekPoint = synchronized(index) {
        val entry = index.floorEntry(time) ?: index.firstEntry()
        SeekPoint(entry.key, entry.value)
    }

    private inner class WavPackSeekMap : SeekMap {
        override fun isSeekable(): Boolean = inputLength >= 0 && totalSamples > 0
        override fun getDurationUs(): Long = durationUs()
        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints =
            SeekMap.SeekPoints(pointAtOrBefore(timeUs))
    }

    private fun malformed(message: String): Nothing =
        throw ParserException.createForMalformedContainer(message, null)
}
