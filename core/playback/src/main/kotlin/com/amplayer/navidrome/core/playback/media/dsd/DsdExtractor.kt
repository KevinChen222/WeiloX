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
import com.amplayer.navidrome.core.playback.PlaybackOutputRoutes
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
    private val supportedSampleRatesProvider: (() -> List<Int>)? = null,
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
        val tailChannelStride: Int = blockSizePerChannel,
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
                    .setAverageBitrate((parsed.dsdSampleRateHz.toLong() * parsed.channels)
                        .takeIf { it <= Int.MAX_VALUE }?.toInt() ?: Format.NO_VALUE)
                    .setCustomData(DsdDeliveryObservation(parsed.deliveryMode, parsed.dsdSampleRateHz))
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
        val toRead = minOf(blockGroupBytes, info.dataEnd - input.position).toInt()
        if (ioBuffer.size < toRead) {
            ioBuffer = ByteArray(toRead)
        }
        input.readFully(ioBuffer, 0, toRead)

        val channelStride = if (toRead.toLong() == blockGroupBytes) info.blockSizePerChannel else info.tailChannelStride
        val bytesInLastChannel = toRead - (info.channels - 1) * channelStride
        val decBytes = info.decimationBytesPerSample
        val usableSamples = (minOf(channelStride, bytesInLastChannel) / decBytes)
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

        val ptsUs = info.frameTimeUs(currentPcmFrame)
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
            for (s in 0 until samplesToEmit) {
                val base = s * groupBytes
                for (ch in 0 until info.channels) {
                    val pcmSample = conv.decimateOneSample(ch, ioBuffer, base + ch, info.channels)
                    outBuf.putFloat(pcmSample)
                }
            }
        }

        val ptsUs = info.frameTimeUs(currentPcmFrame)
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
        currentPcmFrame = info.seekFrame(timeUs)
        pendingSeekBytePosition = info.bytePosition(currentPcmFrame)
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
        val dataStart = 92L
        val metadataStart = dsdChunk.getLong(20)
        if (dataChunkSize < 12 || metadataStart != 0L && metadataStart < dataStart) {
            throw ParserException.createForMalformedContainer("Invalid DSF data bounds", null)
        }
        val dataLimit = minOf(totalFileSize, input.length.takeIf { it >= 0 } ?: totalFileSize,
            metadataStart.takeIf { it > 0 } ?: totalFileSize)
        val payloadBytes = minOf(dataChunkSize - 12L, (dataLimit - dataStart).coerceAtLeast(0L))
        val spec = resolveDeliverySpec(dsdRate, maxDecimationBytes = blockSize.coerceAtMost(32))
        val decBytes = spec.decimationBytesPerSample
        if (blockSize % decBytes != 0) {
            throw ParserException.createForUnsupportedContainerFeature("Misaligned DSF channel blocks")
        }
        val blockGroupSize = blockSize.toLong() * channels
        val finalGroupBytes = payloadBytes % blockGroupSize
        val bitsInLastBlock = sampleCount % (blockSize * 8L)
        val wholeTailBytes = bitsInLastBlock / 8
        val roundedTailBytes = (bitsInLastBlock + 7) / 8
        // Compact tails can omit the last partial byte in each channel.
        val tailStride = when {
            roundedTailBytes > 0 && finalGroupBytes == roundedTailBytes * channels -> roundedTailBytes.toInt()
            wholeTailBytes > 0 && finalGroupBytes == wholeTailBytes * channels -> wholeTailBytes.toInt()
            else -> blockSize
        }
        val lastChannelBytes = (finalGroupBytes - (channels - 1L) * tailStride).coerceIn(0L, tailStride.toLong())
        val availableBytesPerChannel = payloadBytes / blockGroupSize * blockSize + lastChannelBytes
        val totalPcmFrames = minOf(sampleCount / (8L * decBytes), availableBytesPerChannel / decBytes)

        return DsdHeaderInfo(
            kind = ContainerKind.DSF,
            channels = channels,
            dsdSampleRateHz = dsdRate,
            pcmSampleRateHz = spec.pcmSampleRateHz,
            decimationBytesPerSample = spec.decimationBytesPerSample,
            lsbFirst = bitOrder == 1,
            blockSizePerChannel = blockSize,
            tailChannelStride = tailStride,
            dataStart = dataStart,
            dataEnd = dataStart + payloadBytes,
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
        if (ByteBuffer.wrap(sub).order(ByteOrder.BIG_ENDIAN).getInt(0) != DSD_SUBTYPE || formSize !in 4..(Long.MAX_VALUE - 12)) {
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
        while (formEnd - input.position >= 12L) {
            input.readFully(chunkHdr, 0, 12)
            val chunkId = chunkBb.getInt(0)
            val chunkSize = chunkBb.getLong(4)
            if (chunkSize !in 0..(formEnd - input.position)) {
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
                    while (propEnd - input.position >= 12L) {
                        input.readFully(chunkHdr, 0, 12)
                        val subId = chunkBb.getInt(0)
                        val subSize = chunkBb.getLong(4)
                        if (subSize !in 0..(propEnd - input.position)) break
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
        val dataEnd = minOf(dataStart + dataSize, input.length.takeIf { it >= 0 } ?: formEnd)
        val totalPcmFrames = (dataEnd - dataStart).coerceAtLeast(0L) / (channels * spec.decimationBytesPerSample)

        return DsdHeaderInfo(
            kind = ContainerKind.DFF,
            channels = channels,
            dsdSampleRateHz = dsdRate,
            pcmSampleRateHz = spec.pcmSampleRateHz,
            decimationBytesPerSample = spec.decimationBytesPerSample,
            lsbFirst = false,
            blockSizePerChannel = 1,
            dataStart = dataStart,
            dataEnd = dataEnd,
            totalPcmFrames = totalPcmFrames,
            pcmEncoding = spec.pcmEncoding,
            deliveryMode = spec.deliveryMode,
        )
    }

    private fun resolveDeliverySpec(dsdSampleRateHz: Int, maxDecimationBytes: Int = 32): DeliverySpec {
        val gate = dopGateProvider?.invoke(dsdSampleRateHz)
        if (gate != null && gate.allowed && gate.targetSampleRateHz != null && gate.targetPcmEncoding != null) {
            return DeliverySpec(
                pcmSampleRateHz = gate.targetSampleRateHz,
                decimationBytesPerSample = 2,
                pcmEncoding = gate.targetPcmEncoding,
                deliveryMode = DsdDeliveryMode.DOP,
            )
        }
        val supportedRates = supportedSampleRatesProvider?.invoke()
            ?: if (dopGateProvider != null) {
                PlaybackOutputRoutes.currentTargetCapabilities()?.supportedSampleRatesHz.orEmpty()
            } else {
                emptyList()
            }
        val (pcmRate, decBytes) = resolveTargetPcmRate(
            dsdSampleRateHz = dsdSampleRateHz,
            supportedSampleRatesHz = supportedRates,
            maxDecimationBytes = maxDecimationBytes,
        )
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
            val frame = info.seekFrame(timeUs)
            return SeekMap.SeekPoints(SeekPoint(info.frameTimeUs(frame), info.bytePosition(frame)))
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
         * Maps DSD sampling rate to target PCM Float rate and decimation bytes per sample.
         * When [supportedSampleRatesHz] is provided (e.g. from a connected USB DAC), prefers the
         * highest exact power-of-two decimation rate (>= 32x) directly supported by the DAC
         * (up to 384 kHz) so DSD avoids unnecessary OS resampling or unsupported rates.
         */
        internal fun resolveTargetPcmRate(
            dsdSampleRateHz: Int,
            supportedSampleRatesHz: List<Int> = emptyList(),
            maxDecimationBytes: Int = 32,
        ): Pair<Int, Int> {
            val cappedMaxDec = maxDecimationBytes.coerceIn(4, 32)
            val validSupported = supportedSampleRatesHz.filter { it in 1..384_000 }.toSet()
            if (validSupported.isNotEmpty()) {
                var decBytes = 4
                while (decBytes <= cappedMaxDec) {
                    val ratio = decBytes * 8
                    if (dsdSampleRateHz % ratio == 0) {
                        val pcmRate = dsdSampleRateHz / ratio
                        if (pcmRate in validSupported) {
                            return pcmRate to decBytes
                        }
                    }
                    decBytes *= 2
                }
                val maxRate = validSupported.max().coerceIn(44_100, 384_000)
                var dec = 4
                while (dsdSampleRateHz > maxRate * (dec * 8) && dec < cappedMaxDec) dec *= 2
                val ratio = dec * 8
                val pcmRate = dsdSampleRateHz / ratio
                if (pcmRate in 1..384_000 && dsdSampleRateHz % ratio == 0) {
                    return pcmRate to dec
                }
            }
            var decBytes = 4
            while (dsdSampleRateHz > 192_000 * (decBytes * 8) && decBytes < cappedMaxDec) decBytes *= 2
            val ratio = decBytes * 8
            val pcmRate = dsdSampleRateHz / ratio
            if (pcmRate !in 1..192_000 || dsdSampleRateHz % ratio != 0) {
                throw ParserException.createForUnsupportedContainerFeature("Unsupported DSD rate $dsdSampleRateHz Hz")
            }
            return pcmRate to decBytes
        }

        private fun DsdHeaderInfo.durationUs(): Long = frameTimeUs(totalPcmFrames)

        private fun DsdHeaderInfo.frameTimeUs(frame: Long): Long {
            val seconds = frame / pcmSampleRateHz
            val micros = frame % pcmSampleRateHz * C.MICROS_PER_SECOND / pcmSampleRateHz
            if (seconds > (Long.MAX_VALUE - micros) / C.MICROS_PER_SECOND) return Long.MAX_VALUE
            return seconds * C.MICROS_PER_SECOND + micros
        }

        private fun DsdHeaderInfo.seekFrame(timeUs: Long): Long {
            val clamped = timeUs.coerceIn(0L, durationUs())
            // Floor against the same whole-microsecond timestamps emitted by the extractor.
            val target = clamped / C.MICROS_PER_SECOND * pcmSampleRateHz +
                ((clamped % C.MICROS_PER_SECOND + 1) * pcmSampleRateHz - 1) / C.MICROS_PER_SECOND
            val frame = minOf(target, totalPcmFrames)
            if (kind == ContainerKind.DFF) return frame
            val framesPerBlock = blockSizePerChannel / decimationBytesPerSample
            return frame / framesPerBlock * framesPerBlock
        }

        private fun DsdHeaderInfo.bytePosition(frame: Long): Long =
            dataStart + frame * (decimationBytesPerSample.toLong() * channels)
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
    // Preserve a minimum of four output samples of filter history at every supported ratio.
    private val historyBytes = maxOf(16, decimationBytesPerSample * 4)
    private val historyMask = historyBytes - 1
    private val silenceByte = if (lsbFirst) 0x96.toByte() else 0x69.toByte()
    private val ring = Array(channels) { ByteArray(historyBytes) { silenceByte } }
    private val ringPos = IntArray(channels)
    private val lut = lookupTable(historyBytes, decimationBytesPerSample, lsbFirst)

    fun reset() {
        for (ch in 0 until channels) {
            ring[ch].fill(silenceByte)
            ringPos[ch] = 0
        }
    }

    fun decimateOneSample(channel: Int, dsdBytes: ByteArray, offset: Int, stride: Int = 1): Float {
        val chRing = ring[channel]
        val pos = ringPos[channel]
        var src = offset
        // Writes are always one whole decimation group, and the ring holds whole groups.
        for (i in 0 until decimationBytesPerSample) {
            chRing[pos + i] = dsdBytes[src]
            src += stride
        }
        val next = (pos + decimationBytesPerSample) and historyMask
        ringPos[channel] = next

        var acc = 0.0
        var tap = 0
        for (i in next until historyBytes) acc += lut[tap++][chRing[i].toInt() and 255]
        for (i in 0 until next) acc += lut[tap++][chRing[i].toInt() and 255]
        return acc.coerceIn(-1.0, 1.0).toFloat()
    }

    companion object {
        // Consecutive tracks can share immutable coefficients. Each channel keeps its own history.
        private val tables = LinkedHashMap<Pair<Int, Boolean>, Array<DoubleArray>>(2, 0.75f, true)

        @Synchronized
        private fun lookupTable(historyBytes: Int, decimationBytes: Int, lsbFirst: Boolean): Array<DoubleArray> {
            val key = decimationBytes to lsbFirst
            tables[key]?.let { return it }
            if (tables.size == 2) tables.remove(tables.keys.first())
            return buildLookupTable(historyBytes, decimationBytes, lsbFirst).also { tables[key] = it }
        }

        private fun buildLookupTable(
            historyBytes: Int,
            decimationBytes: Int,
            lsbFirst: Boolean,
        ): Array<DoubleArray> {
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
                DoubleArray(256) { byteVal ->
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
                    acc
                }
            }
        }
    }
}
