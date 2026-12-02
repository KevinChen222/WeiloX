package com.amplayer.navidrome.core.playback.media.probe

import android.media.MediaExtractor
import androidx.media3.common.util.ParsableBitArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Ac3Util
import androidx.media3.extractor.MpegAudioUtil
import java.nio.ByteBuffer

@androidx.annotation.OptIn(UnstableApi::class)
internal fun measurePlatformTracks(extractor: MediaExtractor, tracks: List<AudioTrackInfo>): List<AudioTrackInfo> =
    tracks.map { info ->
        when (info.codec) {
            AudioCodec.PCM -> info.copy(averageBitrateBps = pcmBitrate(info) ?: info.averageBitrateBps)
            AudioCodec.AC3, AudioCodec.EAC3, AudioCodec.MP3, AudioCodec.MP2, AudioCodec.AAC ->
                measureFramedTrack(extractor, info)
            else -> info
        }
    }

private fun pcmBitrate(info: AudioTrackInfo): Long? {
    val rate = info.sampleRateHz ?: return null
    val channels = info.channelCount ?: return null
    val bits = info.bitDepth ?: return null
    return rate.toLong() * channels * bits
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun measureFramedTrack(extractor: MediaExtractor, info: AudioTrackInfo): AudioTrackInfo {
    val index = info.trackIndex ?: return info
    val packet = ByteBuffer.allocate(MAX_PACKET_BYTES)
    var joc = info.profile == AudioTrackProfile.EAC3_JOC
    var totalBytes = 0L
    var totalSamples = 0L
    var sampleRate = info.sampleRateHz
    var complete = false
    extractor.selectTrack(index)
    try {
        extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        for (packetIndex in 0 until MAX_PACKETS) {
            if (Thread.currentThread().isInterrupted || extractor.sampleTrackIndex != index) break
            val size = extractor.sampleSize
            if (size !in 1L..MAX_PACKET_BYTES.toLong() || size > MAX_SCANNED_BYTES - totalBytes) break
            if (extractor.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
                break
            }
            packet.clear()
            if (extractor.readSampleData(packet, 0) != size.toInt()) break
            packet.position(0).limit(size.toInt())
            val timing = when (info.codec) {
                AudioCodec.AC3, AudioCodec.EAC3 -> dolbyPacketTiming(packet, info.codec)
                AudioCodec.AAC -> adtsPacketTiming(packet)
                else -> mpegPacketTiming(packet)
            } ?: break
            joc = joc || timing.joc
            if (sampleRate != null && timing.sampleRate != sampleRate) break
            if (totalSamples == 0L && timing.samples == 0L) break
            sampleRate = timing.sampleRate
            totalBytes += size
            totalSamples += timing.samples
            if (!extractor.advance()) {
                complete = extractor.sampleTrackIndex == -1
                break
            }
        }
    } catch (_: RuntimeException) {
        // Keep track metadata if an extractor cannot continue reading the encoded samples.
    } finally {
        extractor.unselectTrack(index)
    }
    val measuredBitrate = sampleRate?.takeIf { complete }?.let { averageBitrate(totalBytes, totalSamples, it.toLong()) }
    return info.copy(
        profile = if (joc) AudioTrackProfile.EAC3_JOC else info.profile,
        dolbyAtmos = if (joc) true else info.dolbyAtmos,
        sampleRateHz = sampleRate,
        averageBitrateBps = measuredBitrate ?: info.averageBitrateBps,
    )
}

private const val MAX_PACKET_BYTES = 256 * 1024
private const val MAX_PACKETS = 500_000
private const val MAX_SCANNED_BYTES = 512L * 1024 * 1024

internal data class PacketTiming(val samples: Long, val sampleRate: Int, val joc: Boolean = false)

@androidx.annotation.OptIn(UnstableApi::class)
internal fun dolbyPacketTiming(packet: ByteBuffer, codec: AudioCodec): PacketTiming? = parseOrNull {
    val data = packet.array()
    val base = packet.arrayOffset()
    var rate = 0
    var samples = 0L
    var joc = false
    var offset = packet.position()
    while (offset < packet.limit()) {
        require(packet.limit() - offset >= 6 && (packet.getShort(offset).toInt() and 0xffff) == 0x0b77)
        val bsid = (packet.get(offset + 5).toInt() and 0xff) ushr 3
        val ec3 = bsid in 11..16
        require((ec3 && codec == AudioCodec.EAC3) || (bsid <= 10 && codec == AudioCodec.AC3))
        val expectedSize = if (ec3) {
            ((packet.getShort(offset + 2).toInt() and 0x7ff) + 1) * 2
        } else {
            Ac3Util.parseAc3SyncframeSize(data.copyOfRange(base + offset, base + offset + 6))
        }
        require(expectedSize in 6..(packet.limit() - offset))
        val bits = ParsableBitArray(data, base + offset + expectedSize)
        bits.setPosition((base + offset) * 8)
        val frame = Ac3Util.parseAc3SyncframeInfo(bits)
        require(frame.frameSize == expectedSize && frame.sampleCount > 0 && frame.sampleRate > 0)
        require(rate == 0 || rate == frame.sampleRate)
        rate = frame.sampleRate
        val streamId = (packet.get(offset + 2).toInt() ushr 3) and 7
        if (!ec3 || (streamId == 0 && frame.streamType in setOf(
                Ac3Util.SyncFrameInfo.STREAM_TYPE_TYPE0,
                Ac3Util.SyncFrameInfo.STREAM_TYPE_TYPE2,
            ))) {
            samples += frame.sampleCount
        }
        if (frame.mimeType == "audio/eac3-joc") joc = true
        offset += expectedSize
    }
    PacketTiming(samples, rate, joc).takeIf { rate > 0 }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun mpegPacketTiming(packet: ByteBuffer): PacketTiming? = parseOrNull {
    var offset = packet.position()
    var samples = 0L
    var rate = 0
    while (offset < packet.limit()) {
        require(packet.limit() - offset >= 4)
        val header = packet.getInt(offset)
        val frameSize = MpegAudioUtil.getFrameSize(header)
        require(frameSize in 4..(packet.limit() - offset))
        val frameSamples = MpegAudioUtil.parseMpegAudioFrameSampleCount(header)
        require(frameSamples > 0)
        val baseRate = when ((header ushr 10) and 3) {
            0 -> 44100
            1 -> 48000
            2 -> 32000
            else -> error("Invalid MPEG audio sample rate")
        }
        val frameRate = when ((header ushr 19) and 3) {
            3 -> baseRate
            2 -> baseRate / 2
            else -> baseRate / 4
        }
        require(rate == 0 || rate == frameRate)
        rate = frameRate
        samples += frameSamples
        offset += frameSize
    }
    PacketTiming(samples, rate).takeIf { rate > 0 }
}

private val ADTS_SAMPLE_RATES = intArrayOf(
    96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350,
)

internal fun adtsPacketTiming(packet: ByteBuffer): PacketTiming? = parseOrNull {
    var offset = packet.position()
    var samples = 0L
    var rate = 0
    while (offset < packet.limit()) {
        require(packet.limit() - offset >= 7)
        val b0 = packet.get(offset).toInt() and 0xff
        val b1 = packet.get(offset + 1).toInt() and 0xff
        require(b0 == 0xff && (b1 and 0xf6) == 0xf0) // 12-bit syncword + layer == 0
        val headerSize = if ((b1 and 0x01) != 0) 7 else 9
        val b2 = packet.get(offset + 2).toInt() and 0xff
        val b3 = packet.get(offset + 3).toInt() and 0xff
        val b4 = packet.get(offset + 4).toInt() and 0xff
        val b5 = packet.get(offset + 5).toInt() and 0xff
        val b6 = packet.get(offset + 6).toInt() and 0xff
        val rateIndex = (b2 ushr 2) and 0x0f
        val frameRate = ADTS_SAMPLE_RATES.getOrNull(rateIndex) ?: error("Invalid ADTS sample rate")
        val frameLength = ((b3 and 0x03) shl 11) or (b4 shl 3) or ((b5 ushr 5) and 0x07)
        require(frameLength in headerSize..(packet.limit() - offset))
        val blocks = (b6 and 0x03) + 1
        require(rate == 0 || rate == frameRate)
        rate = frameRate
        samples += blocks * 1024L
        offset += frameLength
    }
    PacketTiming(samples, rate).takeIf { rate > 0 && samples > 0L }
}
