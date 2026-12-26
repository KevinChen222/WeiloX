package com.amplayer.navidrome.core.playback.media.dsd

import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import com.amplayer.navidrome.core.mediacontainer.DstDecodeException
import com.amplayer.navidrome.core.mediacontainer.DstFrameDecoder
import com.amplayer.navidrome.core.mediacontainer.SacdAudioSectorParser
import com.amplayer.navidrome.core.mediacontainer.SacdEncryptedIsoException
import com.amplayer.navidrome.core.mediacontainer.SacdIsoPlaybackPath
import com.amplayer.navidrome.core.playback.media.dsd.DsdFormatSupport.durationUs
import com.amplayer.navidrome.core.playback.media.dsd.DsdFormatSupport.frameTimeUs
import java.io.EOFException

/**
 * Sector-level SACD ISO virtual-track decoder for `"WLXSACD1"` streams opened by
 * [SacdIsoDataSource].
 *
 * Supports both plain DSD sectors (`DSD_3_IN_14` / `DSD_3_IN_16`) and packetized MPEG-4 DST
 * sectors (`DST`), handling multi-sector DST frame reassembly, exact within-track seeking,
 * pause/resume, and strict end-of-track sector isolation.
 */
@UnstableApi
internal class SacdIsoTrackExtractor(
    private val path: SacdIsoPlaybackPath,
    private val decimationBytesPerSample: Int,
    private val totalPcmFrames: Long,
) {
    private val dstDecoder: DstFrameDecoder? = if (path.frameFormat.isDst) DstFrameDecoder() else null
    private val dstBytesPerChannel: Int = if (path.frameFormat.isDst) {
        DstFrameDecoder.bytesPerChannelForRate(path.sampleRateHz, 75)
    } else {
        0
    }
    private val dstDecodedFrameSize: Int = dstBytesPerChannel * path.channelCount
    private val sectorBuf = ByteArray(path.sectorSize)
    private val dataStart: Long = SacdIsoPlaybackPath.STREAM_HEADER_BYTES.toLong()
    private val dataEnd: Long = dataStart + path.trackByteLength

    private var rawCarry = ByteArray(maxOf(dstDecodedFrameSize * 2, 16 * 1024))
    private var rawCarryReadPos: Int = 0
    private var rawCarryWritePos: Int = 0

    private var dstFrameBuf = ByteArray(if (path.frameFormat.isDst) 32 * 1024 else 0)
    private var dstFrameLen: Int = 0
    private var dstSynced: Boolean = true
    private var validatedFirstSector: Boolean = false
    private var flushedTrailingDst: Boolean = false

    /**
     * Produces interleaved MSB-first raw DSD bytes into [dest] aligned to [alignmentBytes].
     * Returns `0` when all sectors in `[startLsn, startLsn + lengthLsn)` are exhausted.
     */
    fun readDecodedBytes(
        input: ExtractorInput,
        dest: ByteArray,
        maxBytes: Int,
        alignmentBytes: Int,
    ): Int {
        val alignedMax = (maxBytes / alignmentBytes) * alignmentBytes
        if (alignedMax <= 0) return 0

        var written = 0
        while (written < alignedMax) {
            val avail = rawCarryWritePos - rawCarryReadPos
            if (avail >= alignmentBytes) {
                val take = minOf((avail / alignmentBytes) * alignmentBytes, alignedMax - written)
                rawCarry.copyInto(dest, written, rawCarryReadPos, rawCarryReadPos + take)
                rawCarryReadPos += take
                written += take
                if (rawCarryReadPos == rawCarryWritePos) {
                    rawCarryReadPos = 0
                    rawCarryWritePos = 0
                }
            } else {
                compactCarry()
                if (!consumeNextSector(input)) {
                    break
                }
            }
        }
        return (written / alignmentBytes) * alignmentBytes
    }

    /**
     * Resets stream buffers and maps [targetPcmFrame] to its exact sector-aligned byte offset
     * inside the `"WLXSACD1"` virtual track stream.
     */
    fun prepareSeek(targetPcmFrame: Long): Pair<Long, Long> {
        rawCarryReadPos = 0
        rawCarryWritePos = 0
        dstFrameLen = 0
        flushedTrailingDst = false
        val clampedFrame = targetPcmFrame.coerceIn(0L, totalPcmFrames)
        val targetSector = if (totalPcmFrames <= 0L || clampedFrame == 0L) {
            0L
        } else {
            ((clampedFrame * path.lengthLsn) / totalPcmFrames)
                .coerceIn(0L, (path.lengthLsn - 1L).coerceAtLeast(0L))
        }
        // When seeking mid-track into a DST stream, wait for the next frame_start == 1 packet.
        dstSynced = targetSector == 0L
        val alignedPcmFrame = if (path.lengthLsn > 0L) {
            (targetSector * totalPcmFrames) / path.lengthLsn
        } else {
            0L
        }
        val bytePos = dataStart + targetSector * path.sectorSize.toLong()
        return alignedPcmFrame to bytePos
    }

    private fun consumeNextSector(input: ExtractorInput): Boolean {
        if (input.position + path.sectorSize.toLong() > dataEnd) {
            return flushPendingDstFrame()
        }
        try {
            input.readFully(sectorBuf, 0, path.sectorSize)
        } catch (_: EOFException) {
            return flushPendingDstFrame()
        }

        if (path.sectorDataOffset >= SacdAudioSectorParser.RAW_SECTOR_DATA_OFFSET &&
            (sectorBuf[6].toInt() and 0x80) != 0
        ) {
            throw ParserException.createForMalformedContainer(
                "Encrypted SACD raw sector encountered",
                SacdEncryptedIsoException("Encrypted SACD ISO images are not supported"),
            )
        }

        val layout = SacdAudioSectorParser.parse(
            sectorPayload = sectorBuf,
            offset = path.sectorDataOffset,
            expectedDst = path.frameFormat.isDst,
        )
        if (layout == null) {
            if (!validatedFirstSector) {
                throw ParserException.createForMalformedContainer(
                    "Encrypted or unsupported SACD audio sector",
                    SacdEncryptedIsoException("Encrypted SACD ISO images are not supported"),
                )
            }
            throw ParserException.createForMalformedContainer(
                "Corrupted SACD audio sector at position ${input.position}",
                DsdMalformedContainerException("Corrupted SACD audio sector"),
            )
        }
        validatedFirstSector = true

        if (!path.frameFormat.isDst) {
            for (pkt in layout.packets) {
                if (pkt.dataType == SacdAudioSectorParser.DATA_TYPE_AUDIO && pkt.payloadLength > 0) {
                    appendRawCarry(sectorBuf, pkt.payloadOffset, pkt.payloadLength)
                }
            }
            return true
        }

        for (pkt in layout.packets) {
            if (pkt.dataType != SacdAudioSectorParser.DATA_TYPE_AUDIO || pkt.payloadLength <= 0) continue
            if (pkt.frameStart) {
                if (dstSynced && dstFrameLen > 0) {
                    decodeAccumulatedDstFrame()
                }
                dstFrameLen = 0
                dstSynced = true
                appendDstPacket(sectorBuf, pkt.payloadOffset, pkt.payloadLength)
            } else if (dstSynced) {
                appendDstPacket(sectorBuf, pkt.payloadOffset, pkt.payloadLength)
            }
        }
        return true
    }

    private fun flushPendingDstFrame(): Boolean {
        if (!path.frameFormat.isDst || flushedTrailingDst || !dstSynced || dstFrameLen <= 0) {
            return false
        }
        flushedTrailingDst = true
        decodeAccumulatedDstFrame()
        dstFrameLen = 0
        return rawCarryWritePos > rawCarryReadPos
    }

    private fun decodeAccumulatedDstFrame() {
        val decoder = checkNotNull(dstDecoder)
        ensureRawCarryCapacity(dstDecodedFrameSize)
        val written = try {
            decoder.decodeFrameInto(
                frameData = dstFrameBuf,
                channelCount = path.channelCount,
                output = rawCarry,
                bytesPerChannel = dstBytesPerChannel,
                inputOffset = 0,
                inputLength = dstFrameLen,
                outputOffset = rawCarryWritePos,
            )
        } catch (ex: DstDecodeException) {
            throw ParserException.createForMalformedContainer(
                "Corrupted SACD DST frame: ${ex.message}",
                DsdMalformedContainerException("Corrupted SACD DST frame", ex),
            )
        }
        rawCarryWritePos += written
    }

    private fun appendDstPacket(src: ByteArray, offset: Int, length: Int) {
        val needed = dstFrameLen + length
        if (needed > DstFrameDecoder.MAX_DST_FRAME_BYTES) {
            throw ParserException.createForMalformedContainer(
                "SACD DST packet exceeds maximum frame size ($needed bytes)",
                DsdMalformedContainerException("Oversized SACD DST frame packet"),
            )
        }
        if (dstFrameBuf.size < needed) {
            dstFrameBuf = dstFrameBuf.copyOf(maxOf(needed, dstFrameBuf.size * 2))
        }
        src.copyInto(dstFrameBuf, dstFrameLen, offset, offset + length)
        dstFrameLen = needed
    }

    private fun appendRawCarry(src: ByteArray, offset: Int, length: Int) {
        ensureRawCarryCapacity(length)
        src.copyInto(rawCarry, rawCarryWritePos, offset, offset + length)
        rawCarryWritePos += length
    }

    private fun ensureRawCarryCapacity(extraBytes: Int) {
        compactCarry()
        val needed = rawCarryWritePos + extraBytes
        if (rawCarry.size < needed) {
            rawCarry = rawCarry.copyOf(maxOf(needed, rawCarry.size * 2))
        }
    }

    private fun compactCarry() {
        if (rawCarryReadPos == 0) return
        val remaining = rawCarryWritePos - rawCarryReadPos
        if (remaining > 0) {
            rawCarry.copyInto(rawCarry, 0, rawCarryReadPos, rawCarryWritePos)
        }
        rawCarryReadPos = 0
        rawCarryWritePos = remaining
    }

    class SacdSeekMap(
        private val info: DsdExtractor.DsdHeaderInfo,
        private val path: SacdIsoPlaybackPath,
    ) : SeekMap {
        override fun isSeekable(): Boolean = true
        override fun getDurationUs(): Long = info.durationUs()
        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            val clamped = timeUs.coerceIn(0L, info.durationUs())
            val rawFrame = (clamped / C.MICROS_PER_SECOND) * info.pcmSampleRateHz +
                ((clamped % C.MICROS_PER_SECOND) * info.pcmSampleRateHz) / C.MICROS_PER_SECOND
            val targetSector = if (info.totalPcmFrames <= 0L || rawFrame <= 0L) {
                0L
            } else {
                ((rawFrame * path.lengthLsn) / info.totalPcmFrames)
                    .coerceIn(0L, (path.lengthLsn - 1L).coerceAtLeast(0L))
            }
            val alignedFrame = if (path.lengthLsn > 0L) {
                (targetSector * info.totalPcmFrames) / path.lengthLsn
            } else {
                0L
            }
            val pos = SacdIsoPlaybackPath.STREAM_HEADER_BYTES.toLong() + targetSector * path.sectorSize.toLong()
            return SeekMap.SeekPoints(SeekPoint(info.frameTimeUs(alignedFrame), pos))
        }
    }

    companion object {
        fun parseHeader(
            header64: ByteArray,
            resolveSpec: (dsdRateHz: Int, sourceChannels: Int) -> DsdExtractor.DeliverySpec,
        ): Pair<DsdExtractor.DsdHeaderInfo, SacdIsoTrackExtractor> {
            val path = SacdIsoPlaybackPath.fromStreamHeaderBytes(header64)
                ?: throw ParserException.createForMalformedContainer(
                    "Invalid SACD virtual stream header",
                    DsdMalformedContainerException("Invalid SACD virtual stream header"),
                )
            if (path.encrypted) {
                throw ParserException.createForMalformedContainer(
                    "Encrypted SACD ISO images are not supported",
                    SacdEncryptedIsoException("Encrypted SACD ISO images are not supported"),
                )
            }
            val spec = resolveSpec(path.sampleRateHz, path.channelCount)
            val totalPcmFrames = if (path.durationMs > 0L) {
                (path.durationMs / 1_000L) * spec.pcmSampleRateHz.toLong() +
                    ((path.durationMs % 1_000L) * spec.pcmSampleRateHz.toLong()) / 1_000L
            } else {
                val approxBytes = path.lengthLsn * 2032L
                approxBytes / (path.channelCount.toLong() * spec.decimationBytesPerSample.toLong())
            }.coerceAtLeast(1L)

            val dataStart = SacdIsoPlaybackPath.STREAM_HEADER_BYTES.toLong()
            val info = DsdExtractor.DsdHeaderInfo(
                kind = DsdExtractor.ContainerKind.SACD_ISO,
                sourceChannels = path.channelCount,
                outputChannels = spec.outputChannels,
                dsdSampleRateHz = path.sampleRateHz,
                pcmSampleRateHz = spec.pcmSampleRateHz,
                decimationBytesPerSample = spec.decimationBytesPerSample,
                lsbFirst = false,
                blockSizePerChannel = 1,
                dataStart = dataStart,
                dataEnd = dataStart + path.trackByteLength,
                totalPcmFrames = totalPcmFrames,
                pcmEncoding = spec.pcmEncoding,
                deliveryMode = spec.deliveryMode,
                downmixedToStereo = spec.downmixedToStereo,
                conversionReason = spec.conversionReason,
                dffSpeakerIds = speakerIdsForSacdChannels(path.channelCount),
                sacdPath = path,
            )
            val extractor = SacdIsoTrackExtractor(
                path = path,
                decimationBytesPerSample = spec.decimationBytesPerSample,
                totalPcmFrames = totalPcmFrames,
            )
            return info to extractor
        }

        private fun speakerIdsForSacdChannels(channels: Int): List<String>? = when (channels) {
            2 -> listOf("SLFT", "SRGT")
            5 -> listOf("MLFT", "MRGT", "C   ", "LS  ", "RS  ")
            6 -> listOf("MLFT", "MRGT", "C   ", "LFE ", "LS  ", "RS  ")
            else -> null
        }
    }
}
