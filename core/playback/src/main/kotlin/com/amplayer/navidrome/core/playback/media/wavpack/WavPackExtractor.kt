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
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val AUDIO_WAVPACK_MIME = "audio/x-wavpack"

/**
 * Progressive WavPack (`.wv`) Media3 [Extractor] emitting multi-block WavPack packets
 * compatible with FFmpeg's `wavpack` decoder.
 */
@UnstableApi
internal class WavPackExtractor : Extractor {

    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput

    private val headerBytes = ByteArray(WV_HEADER_SIZE)
    private val headerBb = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
    private val packetBuffer = ParsableByteArray()

    private var trackConfigured = false
    private var totalSamples: Long = 0L
    private var sampleRateHz: Int = 44_100
    private var channelCount: Int = 2
    private var audioDataStart: Long = 0L
    private var inputLength: Long = C.LENGTH_UNSET.toLong()
    private var pendingSeekPos: Long = -1L

    override fun sniff(input: ExtractorInput): Boolean {
        return try {
            val buf = ByteArray(WV_HEADER_SIZE)
            if (!input.peekFully(buf, 0, WV_HEADER_SIZE, true)) return false
            val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
            val magic = bb.getInt(0)
            val ckSize = bb.getInt(4).toLong() and 0xFFFF_FFFFL
            val version = bb.getShort(8).toInt() and 0xFFFF
            magic == WVPK_MAGIC_LE && ckSize in 24L..MAX_BLOCK_BYTES && version in 0x0402..0x0410
        } finally {
            input.resetPeekPosition()
        }
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        this.track = output.track(0, C.TRACK_TYPE_AUDIO)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        inputLength = input.length
        if (pendingSeekPos >= 0L) {
            val target = pendingSeekPos
            pendingSeekPos = -1L
            if (input.position != target) {
                seekPosition.position = target
                return Extractor.RESULT_SEEK
            }
        }

        val packetOut = ByteArrayOutputStream(8192)
        var frameSamples = 0L
        var frameBlockIndex = 0L
        var frameRate = 0
        var frameChannels = 0
        var frameVersion = 0x0410
        var isFirstBlockInPacket = true

        while (true) {
            val blockStartPos = input.position
            val readOk = try {
                input.readFully(headerBytes, 0, WV_HEADER_SIZE, true)
            } catch (_: EOFException) {
                false
            }
            if (!readOk) {
                return if (packetOut.size() == 0) Extractor.RESULT_END_OF_INPUT else break
            }

            if (headerBb.getInt(0) != WVPK_MAGIC_LE) {
                // Reached trailing APEv2/ID3 tag at end of file.
                if (trackConfigured && packetOut.size() == 0) {
                    return Extractor.RESULT_END_OF_INPUT
                }
                throw ParserException.createForMalformedContainer("Invalid WavPack block magic", null)
            }

            val ckSize = headerBb.getInt(4).toLong() and 0xFFFF_FFFFL
            val payloadSize = (ckSize - 24L).toInt()
            if (payloadSize < 0 || payloadSize > MAX_BLOCK_BYTES) {
                throw ParserException.createForMalformedContainer("Invalid WavPack block size: $ckSize", null)
            }
            val version = headerBb.getShort(8).toInt() and 0xFFFF
            val totalSamplesLow = headerBb.getInt(12).toLong() and 0xFFFF_FFFFL
            val blockIndexLow = headerBb.getInt(16).toLong() and 0xFFFF_FFFFL
            val blockSamples = headerBb.getInt(20).toLong() and 0xFFFF_FFFFL
            val flags = headerBb.getInt(24)

            val payload = ByteArray(payloadSize)
            if (payloadSize > 0) {
                input.readFully(payload, 0, payloadSize)
            }

            if (blockSamples == 0L) {
                continue
            }

            if (isFirstBlockInPacket) {
                isFirstBlockInPacket = false
                frameVersion = version
                frameSamples = blockSamples
                frameBlockIndex = blockIndexLow
                if (!trackConfigured) {
                    audioDataStart = blockStartPos
                    totalSamples = if (totalSamplesLow == 0xFFFF_FFFFL) 0L else totalSamplesLow
                }
                val isMono = (flags and WV_FLAG_MONO) != 0
                val isDsd = (flags and WV_FLAG_DSD) != 0
                val rateIdx = (flags ushr 23) and 0x0F
                var parsedRate = WV_SAMPLE_RATES[rateIdx]
                val rateMult = if (isDsd) 4 else 1
                var dsdMult = rateMult
                var parsedChannels = if (isMono) 1 else 2

                if (parsedRate <= 0 || isDsd || (flags and WV_FLAG_INITIAL) == 0 || (flags and WV_FLAG_FINAL) == 0) {
                    val subInfo = parseMetadataSubBlocks(payload)
                    subInfo.customRate?.let { parsedRate = it }
                    subInfo.dsdRateShift?.let { shift -> dsdMult = 1 shl shift }
                    subInfo.channelCount?.let { ch -> parsedChannels = ch }
                }
                frameRate = if (parsedRate > 0) parsedRate * dsdMult else 44_100
                frameChannels = parsedChannels.coerceAtLeast(1)
            } else {
                if ((flags and WV_FLAG_FINAL) == 0) {
                    // Multi-block multichannel frame; gather channel count from subsequent blocks if needed.
                    val isMono = (flags and WV_FLAG_MONO) != 0
                    frameChannels += if (isMono) 1 else 2
                }
            }

            packetOut.write(headerBytes)
            if (payloadSize > 0) {
                packetOut.write(payload)
            }

            if ((flags and WV_FLAG_FINAL) != 0) {
                break
            }
        }

        if (!trackConfigured) {
            trackConfigured = true
            sampleRateHz = frameRate
            channelCount = frameChannels
            val extraData = byteArrayOf(
                (frameVersion and 0xFF).toByte(),
                ((frameVersion ushr 8) and 0xFF).toByte(),
            )
            track.format(
                Format.Builder()
                    .setSampleMimeType(AUDIO_WAVPACK_MIME)
                    .setSampleRate(sampleRateHz)
                    .setChannelCount(channelCount)
                    .setInitializationData(listOf(extraData))
                    .build(),
            )
            output.seekMap(WavPackSeekMap())
            output.endTracks()
        }

        val packetBytes = packetOut.toByteArray()
        packetBuffer.reset(packetBytes, packetBytes.size)
        track.sampleData(packetBuffer, packetBytes.size)
        val ptsUs = (frameBlockIndex * C.MICROS_PER_SECOND) / sampleRateHz.coerceAtLeast(1)
        track.sampleMetadata(ptsUs, C.BUFFER_FLAG_KEY_FRAME, packetBytes.size, 0, null)
        return Extractor.RESULT_CONTINUE
    }

    override fun seek(position: Long, timeUs: Long) {
        if (!trackConfigured || totalSamples <= 0L || inputLength <= audioDataStart) {
            pendingSeekPos = audioDataStart.coerceAtLeast(0L)
            return
        }
        val durationUs = (totalSamples * C.MICROS_PER_SECOND) / sampleRateHz.coerceAtLeast(1)
        val ratio = if (durationUs > 0L) timeUs.coerceIn(0L, durationUs).toDouble() / durationUs.toDouble() else 0.0
        val approxPos = audioDataStart + ((inputLength - audioDataStart) * ratio).toLong()
        pendingSeekPos = approxPos.coerceIn(audioDataStart, inputLength - 1L)
    }

    override fun release() = Unit

    private inner class WavPackSeekMap : SeekMap {
        override fun isSeekable(): Boolean = totalSamples > 0L && inputLength > audioDataStart
        override fun getDurationUs(): Long =
            if (totalSamples > 0L) (totalSamples * C.MICROS_PER_SECOND) / sampleRateHz.coerceAtLeast(1)
            else C.TIME_UNSET

        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            if (!isSeekable) return SeekMap.SeekPoints(SeekPoint.START)
            val dur = durationUs
            val clamped = timeUs.coerceIn(0L, dur)
            val bytePos = audioDataStart + ((inputLength - audioDataStart) * (clamped.toDouble() / dur.toDouble())).toLong()
            return SeekMap.SeekPoints(SeekPoint(clamped, bytePos.coerceIn(audioDataStart, inputLength - 1L)))
        }
    }

    private data class SubBlockInfo(
        val channelCount: Int? = null,
        val customRate: Int? = null,
        val dsdRateShift: Int? = null,
    )

    private fun parseMetadataSubBlocks(payload: ByteArray): SubBlockInfo {
        var offset = 0
        var channels: Int? = null
        var customRate: Int? = null
        var dsdShift: Int? = null
        while (offset + 2 <= payload.size) {
            val id = payload[offset++].toInt() and 0xFF
            var sizeWords = if ((id and 0x80) != 0) {
                if (offset + 3 > payload.size) break
                val b0 = payload[offset++].toInt() and 0xFF
                val b1 = payload[offset++].toInt() and 0xFF
                val b2 = payload[offset++].toInt() and 0xFF
                b0 or (b1 shl 8) or (b2 shl 16)
            } else {
                payload[offset++].toInt() and 0xFF
            }
            var sizeBytes = sizeWords shl 1
            if ((id and 0x40) != 0 && sizeBytes > 0) {
                sizeBytes -= 1
            }
            if (offset + sizeBytes > payload.size) break
            when (id and 0x3F) {
                0x0D -> if (sizeBytes >= 1) {
                    channels = payload[offset].toInt() and 0xFF
                }
                0x0E -> if (sizeBytes >= 1) {
                    dsdShift = payload[offset].toInt() and 0x1F
                }
                0x27 -> if (sizeBytes >= 3) {
                    customRate = (payload[offset].toInt() and 0xFF) or
                        ((payload[offset + 1].toInt() and 0xFF) shl 8) or
                        ((payload[offset + 2].toInt() and 0xFF) shl 16)
                }
            }
            offset += sizeBytes
            if ((id and 0x40) != 0) offset += 1
        }
        return SubBlockInfo(channels, customRate, dsdShift)
    }

    companion object {
        private const val WV_HEADER_SIZE = 32
        private const val WVPK_MAGIC_LE = 0x6B707677 // "wvpk" LE
        private const val MAX_BLOCK_BYTES = 16L * 1024L * 1024L

        private const val WV_FLAG_MONO = 0x0004
        private const val WV_FLAG_INITIAL = 0x0800
        private const val WV_FLAG_FINAL = 0x1000
        private const val WV_FLAG_DSD = 0x8000_0000.toInt()

        private val WV_SAMPLE_RATES = intArrayOf(
            6000, 8000, 9600, 11025, 12000, 16000, 22050, 24000,
            32000, 44100, 48000, 64000, 88200, 96000, 192000, -1,
        )
    }
}
