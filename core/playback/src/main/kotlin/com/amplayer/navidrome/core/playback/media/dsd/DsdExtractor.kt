package com.amplayer.navidrome.core.playback.media.dsd

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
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
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.playback.DsdDeliveryObservation
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-Kotlin progressive DSD (Sony DSF & Philips DSDIFF) extractor that either decimates
 * 1-bit PDM/DSD streams into 32-bit PCM Float (88.2/96/176.4/192 kHz) via a lookup-table
 * Blackman-windowed sinc FIR low-pass filter, or packages raw 1-bit DSD frames as DoP v1.1
 * integer PCM when [dopGateProvider] certifies verified bit-perfect USB DAC delivery.
 */
@UnstableApi
internal class DsdExtractor(
    private val dopGateProvider: ((dsdSampleRateHz: Int) -> DopGateDecision)? = null,
    private val onDopInvalidatedMidStream: (() -> Unit)? = null,
) : Extractor {

    internal enum class ContainerKind { DSF, DFF }

    internal data class DsdHeaderInfo(
        val kind: ContainerKind,
        val channels: Int,
        val dsdSampleRateHz: Int,
        val pcmSampleRateHz: Int,
        val decimationBytesPerSample: Int,
        val lsbFirst: Boolean,
        val blockSizePerChannel: Int,
        val dataStart: Long,
        val dataEnd: Long,
        val totalPcmFrames: Long,
        val pcmEncoding: Int = C.ENCODING_PCM_FLOAT,
        val deliveryMode: DsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
    )

    private data class DeliverySpec(
        val pcmSampleRateHz: Int,
        val decimationBytesPerSample: Int,
        val pcmEncoding: Int,
        val deliveryMode: DsdDeliveryMode,
    )

    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private var headerInfo: DsdHeaderInfo? = null
    private var converter: DsdToPcmConverter? = null
    private var dopEncapsulator: DopEncapsulator? = null
    private var dopInvalidated: Boolean = false
    private var notifiedDopInvalidation: Boolean = false

    private var currentPcmFrame: Long = 0L
    private var pendingSeekBytePosition: Long = -1L

    private val scratch = ByteArray(64)
    private val scratchBuf = ByteBuffer.wrap(scratch)
    private var ioBuffer = ByteArray(16 * 1024)
    private val outPacket = ParsableByteArray()

    override fun sniff(input: ExtractorInput): Boolean {
        return try {
            if (!input.peekFully(scratch, 0, 16, true)) return false
            scratchBuf.order(ByteOrder.BIG_ENDIAN)
            val fourCc = scratchBuf.getInt(0)
            if (fourCc == DSF_MAGIC) {
                scratchBuf.order(ByteOrder.LITTLE_ENDIAN)
                val dsdChunkSize = scratchBuf.getLong(4)
                if (dsdChunkSize != 28L) return false
                if (!input.peekFully(scratch, 16, 16, true)) return false
                return scratchBuf.getInt(28) == FMT_MAGIC_LE
            }
            if (fourCc == FRM8_MAGIC) {
                return scratchBuf.getInt(12) == DSD_SUBTYPE
            }
            false
        } finally {
            input.resetPeekPosition()
        }
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        this.track = output.track(0, C.TRACK_TYPE_AUDIO)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val info = headerInfo ?: run {
            val parsed = readHeader(input)
            headerInfo = parsed
            if (parsed.deliveryMode == DsdDeliveryMode.DOP) {
                dopEncapsulator = DopEncapsulator(
                    pcmEncoding = parsed.pcmEncoding,
                    lsbFirst = parsed.lsbFirst,
                )
                converter = null
            } else {
                dopEncapsulator = null
                converter = DsdToPcmConverter(
                    channels = parsed.channels,
                    decimationBytesPerSample = parsed.decimationBytesPerSample,
                    lsbFirst = parsed.lsbFirst,
                )
            }
            track.format(
                Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_RAW)
                    .setSampleRate(parsed.pcmSampleRateHz)
                    .setChannelCount(parsed.channels)
                    .setPcmEncoding(parsed.pcmEncoding)
                    .setAverageBitrate(parsed.dsdSampleRateHz * parsed.channels)
                    .setCustomData(DsdDeliveryObservation(parsed.deliveryMode))
                    .build(),
            )
            output.seekMap(DsdSeekMap(parsed))
            output.endTracks()
            if (input.position != parsed.dataStart) {
                seekPosition.position = parsed.dataStart
                return Extractor.RESULT_SEEK
            }
            parsed
        }

        if (pendingSeekBytePosition >= 0L) {
            val target = pendingSeekBytePosition
            pendingSeekBytePosition = -1L
            if (input.position != target) {
                seekPosition.position = target
                return Extractor.RESULT_SEEK
            }
        }

        if (currentPcmFrame >= info.totalPcmFrames || input.position >= info.dataEnd) {
            return Extractor.RESULT_END_OF_INPUT
        }

        return when (info.kind) {
            ContainerKind.DSF -> readDsfBlocks(input, info)
            ContainerKind.DFF -> readDffChunk(input, info)
        }
    }

    private fun readDsfBlocks(
        input: ExtractorInput,
        info: DsdHeaderInfo,
    ): Int {
        val blockGroupBytes = info.blockSizePerChannel.toLong() * info.channels.toLong()
        val remainingInFile = info.dataEnd - input.position
        if (remainingInFile < blockGroupBytes && remainingInFile <= 0L) {
            return Extractor.RESULT_END_OF_INPUT
        }
        val toRead = minOf(blockGroupBytes, remainingInFile).toInt()
        if (ioBuffer.size < toRead) {
            ioBuffer = ByteArray(toRead)
        }
        input.readFully(ioBuffer, 0, toRead)

        val channelStride = if (toRead >= blockGroupBytes.toInt()) {
            info.blockSizePerChannel
        } else {
            toRead / info.channels
        }
        val decBytes = info.decimationBytesPerSample
        val usableSamples = (channelStride / decBytes)
            .coerceAtMost((info.totalPcmFrames - currentPcmFrame).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        if (usableSamples <= 0) return Extractor.RESULT_END_OF_INPUT

        val bytesPerSample = dopEncapsulator?.bytesPerSample ?: Float.SIZE_BYTES
        val pcmOutBytes = usableSamples * info.channels * bytesPerSample
        outPacket.reset(pcmOutBytes)
        val outBuf = ByteBuffer.wrap(outPacket.data, 0, pcmOutBytes).order(ByteOrder.nativeOrder())

        val invalidated = isDopInvalidatedNow(info)
        if (invalidated) {
            // Fail closed immediately on gate break so raw DoP is never heard as full-scale noise.
            outPacket.data.fill(0, 0, pcmOutBytes)
        } else if (info.deliveryMode == DsdDeliveryMode.DOP) {
            checkNotNull(dopEncapsulator).encodePlanar(
                dsdBytes = ioBuffer,
                channelStride = channelStride,
                offsetInChannel = 0,
                frames = usableSamples,
                channels = info.channels,
                outBuffer = outBuf,
            )
        } else {
            val conv = checkNotNull(converter)
            for (s in 0 until usableSamples) {
                val chByteOffset = s * decBytes
                for (ch in 0 until info.channels) {
                    val srcOffset = ch * channelStride + chByteOffset
                    val pcmSample = conv.decimateOneSample(ch, ioBuffer, srcOffset)
                    outBuf.putFloat(pcmSample)
                }
            }
        }

        val ptsUs = (currentPcmFrame * C.MICROS_PER_SECOND) / info.pcmSampleRateHz
        track.sampleData(outPacket, pcmOutBytes)
        track.sampleMetadata(ptsUs, C.BUFFER_FLAG_KEY_FRAME, pcmOutBytes, 0, null)
        currentPcmFrame += usableSamples
        if (invalidated && !notifiedDopInvalidation) {
            notifiedDopInvalidation = true
            onDopInvalidatedMidStream?.invoke()
        }
        return if (currentPcmFrame >= info.totalPcmFrames) {
            Extractor.RESULT_END_OF_INPUT
        } else {
            Extractor.RESULT_CONTINUE
        }
    }

    private fun readDffChunk(
        input: ExtractorInput,
        info: DsdHeaderInfo,
    ): Int {
        val decBytes = info.decimationBytesPerSample
        val groupBytes = decBytes * info.channels
        val maxSamplesPerRead = 512
        val remainingFrames = (info.totalPcmFrames - currentPcmFrame).coerceAtMost(maxSamplesPerRead.toLong()).toInt()
        if (remainingFrames <= 0) return Extractor.RESULT_END_OF_INPUT

        val bytesNeeded = minOf(
            remainingFrames.toLong() * groupBytes,
            info.dataEnd - input.position,
        ).toInt()
        val samplesToEmit = bytesNeeded / groupBytes
        if (samplesToEmit <= 0) return Extractor.RESULT_END_OF_INPUT

        val exactRead = samplesToEmit * groupBytes
        if (ioBuffer.size < exactRead) {
            ioBuffer = ByteArray(exactRead)
        }
        input.readFully(ioBuffer, 0, exactRead)

        val bytesPerSample = dopEncapsulator?.bytesPerSample ?: Float.SIZE_BYTES
        val pcmOutBytes = samplesToEmit * info.channels * bytesPerSample
        outPacket.reset(pcmOutBytes)
        val outBuf = ByteBuffer.wrap(outPacket.data, 0, pcmOutBytes).order(ByteOrder.nativeOrder())

        val invalidated = isDopInvalidatedNow(info)
        if (invalidated) {
            outPacket.data.fill(0, 0, pcmOutBytes)
        } else if (info.deliveryMode == DsdDeliveryMode.DOP) {
            checkNotNull(dopEncapsulator).encodeInterleaved(
                dsdBytes = ioBuffer,
                offset = 0,
                frames = samplesToEmit,
                channels = info.channels,
                outBuffer = outBuf,
            )
        } else {
            val conv = checkNotNull(converter)
            val chBytes = ByteArray(decBytes)
            for (s in 0 until samplesToEmit) {
                val base = s * groupBytes
                for (ch in 0 until info.channels) {
                    // DFF interleaves 1 byte (8 bits) per channel across channels.
                    for (b in 0 until decBytes) {
                        chBytes[b] = ioBuffer[base + b * info.channels + ch]
                    }
                    val pcmSample = conv.decimateOneSample(ch, chBytes, 0)
                    outBuf.putFloat(pcmSample)
                }
            }
        }

        val ptsUs = (currentPcmFrame * C.MICROS_PER_SECOND) / info.pcmSampleRateHz
        track.sampleData(outPacket, pcmOutBytes)
        track.sampleMetadata(ptsUs, C.BUFFER_FLAG_KEY_FRAME, pcmOutBytes, 0, null)
        currentPcmFrame += samplesToEmit
        if (invalidated && !notifiedDopInvalidation) {
            notifiedDopInvalidation = true
            onDopInvalidatedMidStream?.invoke()
        }
        return if (currentPcmFrame >= info.totalPcmFrames) {
            Extractor.RESULT_END_OF_INPUT
        } else {
            Extractor.RESULT_CONTINUE
        }
    }

    private fun isDopInvalidatedNow(info: DsdHeaderInfo): Boolean {
        if (info.deliveryMode != DsdDeliveryMode.DOP) return false
        if (dopInvalidated) return true
        val gate = dopGateProvider?.invoke(info.dsdSampleRateHz) ?: return false
        val valid = gate.allowed &&
            gate.targetSampleRateHz == info.pcmSampleRateHz &&
            gate.targetPcmEncoding == info.pcmEncoding
        if (!valid) {
            dopInvalidated = true
        }
        return !valid
    }

    override fun seek(position: Long, timeUs: Long) {
        val info = headerInfo ?: return
        converter?.reset()
        dopEncapsulator?.reset()
        val clampedUs = timeUs.coerceIn(0L, info.durationUs())
        val targetPcmFrame = (clampedUs * info.pcmSampleRateHz) / C.MICROS_PER_SECOND
        when (info.kind) {
            ContainerKind.DSF -> {
                val blockDsdBytes = info.blockSizePerChannel.toLong()
                val decBytes = info.decimationBytesPerSample.toLong()
                val pcmFramesPerBlock = (blockDsdBytes / decBytes).coerceAtLeast(1L)
                val blockIndex = targetPcmFrame / pcmFramesPerBlock
                currentPcmFrame = blockIndex * pcmFramesPerBlock
                pendingSeekBytePosition =
                    (info.dataStart + blockIndex * blockDsdBytes * info.channels).coerceAtMost(info.dataEnd)
            }
            ContainerKind.DFF -> {
                val groupBytes = info.decimationBytesPerSample.toLong() * info.channels
                currentPcmFrame = targetPcmFrame.coerceIn(0L, info.totalPcmFrames)
                pendingSeekBytePosition =
                    (info.dataStart + currentPcmFrame * groupBytes).coerceAtMost(info.dataEnd)
            }
        }
    }

    override fun release() = Unit

    private fun readHeader(input: ExtractorInput): DsdHeaderInfo {
        val peek = ByteArray(16)
        input.readFully(peek, 0, 12)
        val bb = ByteBuffer.wrap(peek).order(ByteOrder.BIG_ENDIAN)
        return when (bb.getInt(0)) {
            DSF_MAGIC -> parseDsfHeader(input, peek)
            FRM8_MAGIC -> parseDffHeader(input, peek)
            else -> throw ParserException.createForMalformedContainer("Unrecognized DSD container", null)
        }
    }

    private fun parseDsfHeader(input: ExtractorInput, initial12: ByteArray): DsdHeaderInfo {
        val dsdRest = ByteArray(16)
        input.readFully(dsdRest, 0, 16)
        val dsdChunk = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(initial12, 0, 12)
            put(dsdRest, 0, 16)
            flip()
        }
        val dsdSize = dsdChunk.getLong(4)
        val totalFileSize = dsdChunk.getLong(12)
        if (dsdSize != 28L || totalFileSize < 92L) {
            throw ParserException.createForMalformedContainer("Invalid DSF DSD chunk", null)
        }

        val fmtBytes = ByteArray(52)
        input.readFully(fmtBytes, 0, 52)
        val fmt = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
        if (fmt.getInt(0) != FMT_MAGIC_LE || fmt.getLong(4) != 52L ||
            fmt.getInt(12) != 1 || fmt.getInt(16) != 0
        ) {
            throw ParserException.createForMalformedContainer("Unsupported DSF format chunk", null)
        }
        // fmt.getInt(20) is channelType
        val channels = fmt.getInt(24)
        val dsdRate = fmt.getInt(28)
        val bitOrder = fmt.getInt(32)
        val sampleCount = fmt.getLong(36)
        val blockSize = fmt.getInt(44)
        if (channels !in 1..8 || dsdRate <= 0 || sampleCount <= 0L ||
            bitOrder !in setOf(1, 8) || blockSize <= 0 || blockSize > 1024 * 1024
        ) {
            throw ParserException.createForUnsupportedContainerFeature("Unsupported DSF parameters")
        }

        val dataHeaderBytes = ByteArray(12)
        input.readFully(dataHeaderBytes, 0, 12)
        val dataHeader = ByteBuffer.wrap(dataHeaderBytes).order(ByteOrder.LITTLE_ENDIAN)
        if (dataHeader.getInt(0) != DATA_MAGIC_LE) {
            throw ParserException.createForMalformedContainer("Missing DSF data chunk", null)
        }
        val dataChunkSize = dataHeader.getLong(4)
        val payloadBytes = (dataChunkSize - 12L).coerceAtLeast(0L)
        val dataStart = 92L
        val declaredSampleBytes = ((sampleCount - 1L) / 8L + 1L) * channels.toLong()
        val dataEnd = dataStart + minOf(payloadBytes, totalFileSize - dataStart).coerceAtLeast(declaredSampleBytes.coerceAtMost(payloadBytes))
        val spec = resolveDeliverySpec(dsdRate)
        val totalDsdBytesPerCh = minOf(payloadBytes / channels, (sampleCount + 7L) / 8L)
        val totalPcmFrames = (totalDsdBytesPerCh / spec.decimationBytesPerSample).coerceAtLeast(1L)

        return DsdHeaderInfo(
            kind = ContainerKind.DSF,
            channels = channels,
            dsdSampleRateHz = dsdRate,
            pcmSampleRateHz = spec.pcmSampleRateHz,
            decimationBytesPerSample = spec.decimationBytesPerSample,
            lsbFirst = bitOrder == 1,
            blockSizePerChannel = blockSize,
            dataStart = dataStart,
            dataEnd = dataEnd,
            totalPcmFrames = totalPcmFrames,
            pcmEncoding = spec.pcmEncoding,
            deliveryMode = spec.deliveryMode,
        )
    }

    private fun parseDffHeader(input: ExtractorInput, initial12: ByteArray): DsdHeaderInfo {
        val sub = ByteArray(4)
        input.readFully(sub, 0, 4)
        val hdr = ByteBuffer.wrap(initial12).order(ByteOrder.BIG_ENDIAN)
        val formSize = hdr.getLong(4)
        if (ByteBuffer.wrap(sub).order(ByteOrder.BIG_ENDIAN).getInt(0) != DSD_SUBTYPE || formSize < 12L) {
            throw ParserException.createForMalformedContainer("Invalid DFF FRM8 header", null)
        }
        val formEnd = 12L + formSize
        var channels = 0
        var dsdRate = 0
        var compressedDst = false
        var dataStart = -1L
        var dataSize = 0L

        val chunkHdr = ByteArray(12)
        val chunkBb = ByteBuffer.wrap(chunkHdr).order(ByteOrder.BIG_ENDIAN)
        while (input.position + 12L <= formEnd) {
            input.readFully(chunkHdr, 0, 12)
            val chunkId = chunkBb.getInt(0)
            val chunkSize = chunkBb.getLong(4)
            if (chunkSize < 0 || input.position + chunkSize > formEnd) {
                throw ParserException.createForMalformedContainer("Invalid DFF chunk size", null)
            }
            val payloadStart = input.position
            when (chunkId) {
                PROP_MAGIC -> {
                    if (chunkSize < 4) {
                        throw ParserException.createForMalformedContainer("Invalid DFF PROP chunk", null)
                    }
                    val sndId = ByteArray(4)
                    input.readFully(sndId, 0, 4)
                    if (ByteBuffer.wrap(sndId).order(ByteOrder.BIG_ENDIAN).getInt(0) != SND_MAGIC) {
                        throw ParserException.createForMalformedContainer("Invalid DFF PROP/SND", null)
                    }
                    val propEnd = payloadStart + chunkSize
                    while (input.position + 12L <= propEnd) {
                        input.readFully(chunkHdr, 0, 12)
                        val subId = chunkBb.getInt(0)
                        val subSize = chunkBb.getLong(4)
                        if (subSize < 0 || input.position + subSize > propEnd) break
                        when (subId) {
                            FS_MAGIC -> if (subSize >= 4) {
                                val buf = ByteArray(4)
                                input.readFully(buf, 0, 4)
                                dsdRate = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN).getInt(0)
                                skipExact(input, subSize - 4)
                            } else skipExact(input, subSize)
                            CHNL_MAGIC -> if (subSize >= 2) {
                                val buf = ByteArray(2)
                                input.readFully(buf, 0, 2)
                                channels = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN).getShort(0).toInt() and 0xFFFF
                                skipExact(input, subSize - 2)
                            } else skipExact(input, subSize)
                            CMPR_MAGIC -> if (subSize >= 4) {
                                val buf = ByteArray(4)
                                input.readFully(buf, 0, 4)
                                val cmpr = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN).getInt(0)
                                if (cmpr == DST_SUBTYPE) compressedDst = true
                                else if (cmpr != DSD_SUBTYPE) {
                                    throw ParserException.createForUnsupportedContainerFeature("Unsupported DFF compression")
                                }
                                skipExact(input, subSize - 4)
                            } else skipExact(input, subSize)
                            else -> skipExact(input, subSize)
                        }
                        if ((subSize and 1L) != 0L && input.position < propEnd) {
                            skipExact(input, 1L)
                        }
                    }
                    val remainingProp = propEnd - input.position
                    if (remainingProp > 0) skipExact(input, remainingProp)
                }
                DSD_SUBTYPE -> {
                    dataStart = payloadStart
                    dataSize = chunkSize
                    break
                }
                else -> {
                    skipExact(input, chunkSize)
                }
            }
            if ((chunkSize and 1L) != 0L && input.position < formEnd) {
                skipExact(input, 1L)
            }
        }

        if (compressedDst) {
            throw ParserException.createForUnsupportedContainerFeature("DST compressed DSDIFF is not supported")
        }
        if (channels !in 1..8 || dsdRate <= 0 || dataStart < 0 || dataSize <= 0) {
            throw ParserException.createForMalformedContainer("Incomplete DFF stream properties", null)
        }
        val spec = resolveDeliverySpec(dsdRate)
        val totalDsdBytesPerCh = dataSize / channels
        val totalPcmFrames = (totalDsdBytesPerCh / spec.decimationBytesPerSample).coerceAtLeast(1L)

        return DsdHeaderInfo(
            kind = ContainerKind.DFF,
            channels = channels,
            dsdSampleRateHz = dsdRate,
            pcmSampleRateHz = spec.pcmSampleRateHz,
            decimationBytesPerSample = spec.decimationBytesPerSample,
            lsbFirst = false,
            blockSizePerChannel = 1,
            dataStart = dataStart,
            dataEnd = dataStart + dataSize,
            totalPcmFrames = totalPcmFrames,
            pcmEncoding = spec.pcmEncoding,
            deliveryMode = spec.deliveryMode,
        )
    }

    private fun resolveDeliverySpec(dsdSampleRateHz: Int): DeliverySpec {
        val gate = dopGateProvider?.invoke(dsdSampleRateHz)
        if (gate != null && gate.allowed && gate.targetSampleRateHz != null && gate.targetPcmEncoding != null) {
            return DeliverySpec(
                pcmSampleRateHz = gate.targetSampleRateHz,
                decimationBytesPerSample = 2,
                pcmEncoding = gate.targetPcmEncoding,
                deliveryMode = DsdDeliveryMode.DOP,
            )
        }
        val (pcmRate, decBytes) = resolveTargetPcmRate(dsdSampleRateHz)
        return DeliverySpec(
            pcmSampleRateHz = pcmRate,
            decimationBytesPerSample = decBytes,
            pcmEncoding = C.ENCODING_PCM_FLOAT,
            deliveryMode = DsdDeliveryMode.DSD_TO_PCM,
        )
    }

    private fun skipExact(input: ExtractorInput, count: Long) {
        var remaining = count
        while (remaining > 0) {
            val step = minOf(remaining, Int.MAX_VALUE.toLong()).toInt()
            input.skipFully(step)
            remaining -= step
        }
    }

    private class DsdSeekMap(private val info: DsdHeaderInfo) : SeekMap {
        override fun isSeekable(): Boolean = true
        override fun getDurationUs(): Long = info.durationUs()
        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            val clampedUs = timeUs.coerceIn(0L, durationUs)
            val targetPcmFrame = (clampedUs * info.pcmSampleRateHz) / C.MICROS_PER_SECOND
            val bytePos = when (info.kind) {
                ContainerKind.DSF -> {
                    val pcmFramesPerBlock = (info.blockSizePerChannel / info.decimationBytesPerSample).coerceAtLeast(1)
                    val blockIndex = targetPcmFrame / pcmFramesPerBlock
                    (info.dataStart + blockIndex * info.blockSizePerChannel.toLong() * info.channels)
                        .coerceAtMost(info.dataEnd)
                }
                ContainerKind.DFF -> {
                    val groupBytes = info.decimationBytesPerSample.toLong() * info.channels
                    (info.dataStart + targetPcmFrame * groupBytes).coerceAtMost(info.dataEnd)
                }
            }
            return SeekMap.SeekPoints(SeekPoint(clampedUs, bytePos))
        }
    }

    companion object {
        private const val DSF_MAGIC = 0x44534420 // "DSD " BE
        private const val FRM8_MAGIC = 0x46524D38 // "FRM8" BE
        private const val DSD_SUBTYPE = 0x44534420 // "DSD " BE
        private const val DST_SUBTYPE = 0x44535420 // "DST " BE
        private const val FMT_MAGIC_LE = 0x20746D66 // "fmt " LE
        private const val DATA_MAGIC_LE = 0x61746164 // "data" LE
        private const val PROP_MAGIC = 0x50524F50 // "PROP"
        private const val SND_MAGIC = 0x534E4420 // "SND "
        private const val FS_MAGIC = 0x46532020 // "FS  "
        private const val CHNL_MAGIC = 0x43484E4C // "CHNL"
        private const val CMPR_MAGIC = 0x434D5052 // "CMPR"

        /**
         * Maps DSD sampling rate to target PCM Float rate and decimation bytes per sample:
         * - DSD64 (2.8224 / 3.072 MHz) -> 88.2 / 96 kHz (4 DSD bytes = 32 bits per PCM sample)
         * - DSD128 (5.6448 / 6.144 MHz) -> 176.4 / 192 kHz (4 DSD bytes = 32 bits per PCM sample)
         * - DSD256+ (11.2896+ MHz) -> 176.4 / 192 kHz (8+ DSD bytes per PCM sample)
         */
        internal fun resolveTargetPcmRate(dsdSampleRateHz: Int): Pair<Int, Int> {
            val decBytes = when {
                dsdSampleRateHz <= 6_400_000 -> 4 // 32x decimation -> 88.2k for DSD64, 176.4k for DSD128
                dsdSampleRateHz <= 12_800_000 -> 8 // 64x decimation -> 176.4k for DSD256
                else -> 16 // 128x decimation -> 176.4k for DSD512
            }
            val pcmRate = (dsdSampleRateHz / (decBytes * 8)).coerceAtLeast(44_100)
            return pcmRate to decBytes
        }

        private fun DsdHeaderInfo.durationUs(): Long =
            (totalPcmFrames * C.MICROS_PER_SECOND) / pcmSampleRateHz
    }
}

/**
 * Lookup-table polyphase Blackman-windowed sinc FIR DSD-to-PCM-Float decimator.
 * Operates with zero per-sample heap allocations.
 */
internal class DsdToPcmConverter(
    private val channels: Int,
    private val decimationBytesPerSample: Int,
    private val lsbFirst: Boolean,
) {
    // 128 taps (16 bytes) for decimationBytes <= 8; 256 taps (32 bytes) for DSD512.
    private val historyBytes = maxOf(16, decimationBytesPerSample * 2)
    private val historyMask = historyBytes - 1
    private val ring = Array(channels) { ByteArray(historyBytes) { DSD_SILENCE_BYTE } }
    private val ringPos = IntArray(channels)
    private val lut: Array<FloatArray> = buildLookupTable(historyBytes, decimationBytesPerSample, lsbFirst)

    fun reset() {
        for (ch in 0 until channels) {
            ring[ch].fill(DSD_SILENCE_BYTE)
            ringPos[ch] = 0
        }
    }

    fun decimateOneSample(channel: Int, dsdBytes: ByteArray, offset: Int): Float {
        val chRing = ring[channel]
        var pos = ringPos[channel]
        for (i in 0 until decimationBytesPerSample) {
            chRing[pos] = dsdBytes[offset + i]
            pos = (pos + 1) and historyMask
        }
        ringPos[channel] = pos

        var acc = 0f
        var readIdx = pos
        for (t in 0 until historyBytes) {
            val byteVal = chRing[readIdx].toInt() and 0xFF
            acc += lut[t][byteVal]
            readIdx = (readIdx + 1) and historyMask
        }
        return acc.coerceIn(-1f, 1f)
    }

    companion object {
        private const val DSD_SILENCE_BYTE: Byte = 0x69

        private fun buildLookupTable(
            historyBytes: Int,
            decimationBytes: Int,
            lsbFirst: Boolean,
        ): Array<FloatArray> {
            val numTaps = historyBytes * 8
            val taps = DoubleArray(numTaps)
            // Normalized cutoff below Nyquist of decimated PCM (0.42 / (decimationBytes * 8)).
            val fc = 0.42 / (decimationBytes * 8).toDouble()
            val mid = (numTaps - 1) / 2.0
            var sum = 0.0
            for (i in 0 until numTaps) {
                val n = i - mid
                val sinc = if (n == 0.0) 2.0 * fc else sin(2.0 * PI * fc * n) / (PI * n)
                val w = 0.42 - 0.5 * cos(2.0 * PI * i / (numTaps - 1)) +
                    0.08 * cos(4.0 * PI * i / (numTaps - 1))
                val valTap = sinc * w
                taps[i] = valTap
                sum += valTap
            }
            // Compensate DSD 50% modulation depth (+3.5 dB safe headroom) so SACD levels align near PCM.
            val gainScale = if (sum != 0.0) 1.5 / sum else 1.0
            for (i in 0 until numTaps) {
                taps[i] *= gainScale
            }

            return Array(historyBytes) { byteIdx ->
                FloatArray(256) { byteVal ->
                    var acc = 0.0
                    for (bit in 0 until 8) {
                        val isOne = if (lsbFirst) {
                            ((byteVal ushr bit) and 1) != 0
                        } else {
                            ((byteVal ushr (7 - bit)) and 1) != 0
                        }
                        val sample = if (isOne) 1.0 else -1.0
                        acc += sample * taps[byteIdx * 8 + bit]
                    }
                    acc.toFloat()
                }
            }
        }
    }
}
