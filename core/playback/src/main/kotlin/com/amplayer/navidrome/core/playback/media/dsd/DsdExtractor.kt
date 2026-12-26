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
import androidx.media3.extractor.TrackOutput
import com.amplayer.navidrome.core.mediacontainer.SacdIsoPlaybackPath
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.playback.DsdDeliveryObservation
import com.amplayer.navidrome.core.playback.PlaybackOutputRoutes
import com.amplayer.navidrome.core.playback.media.dsd.DsdFormatSupport.bytePosition
import com.amplayer.navidrome.core.playback.media.dsd.DsdFormatSupport.frameTimeUs
import com.amplayer.navidrome.core.playback.media.dsd.DsdFormatSupport.seekFrame
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin progressive DSD (Sony DSF, Philips DSDIFF plain & DST-compressed, and unencrypted
 * SACD ISO virtual tracks) extractor that decimates 1-bit PDM/DSD streams into 32-bit PCM Float
 * or packages raw 1-bit DSD frames as DoP v1.1 when [dopGateProvider] certifies bit-perfect USB DAC.
 */
@UnstableApi
internal class DsdExtractor(
    private val dopGateProvider: ((dsdSampleRateHz: Int) -> DopGateDecision)? = null,
    private val onDopInvalidatedMidStream: (() -> Unit)? = null,
    private val supportedSampleRatesProvider: (() -> List<Int>)? = null,
    private val downmixMultichannelToStereo: Boolean = true,
) : Extractor {

    internal enum class ContainerKind { DSF, DFF, DFF_DST, SACD_ISO }

    internal data class DsdHeaderInfo(
        val kind: ContainerKind,
        val sourceChannels: Int,
        val outputChannels: Int = sourceChannels,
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
        val downmixedToStereo: Boolean = false,
        val conversionReason: String? = null,
        val dsfChannelType: Int? = null,
        val dffSpeakerIds: List<String>? = null,
        val dstMetadata: DstDffMetadata? = null,
        val sacdPath: SacdIsoPlaybackPath? = null,
    )

    internal data class DeliverySpec(
        val pcmSampleRateHz: Int,
        val decimationBytesPerSample: Int,
        val pcmEncoding: Int,
        val deliveryMode: DsdDeliveryMode,
        val outputChannels: Int,
        val downmixedToStereo: Boolean,
        val conversionReason: String?,
    )

    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private var headerInfo: DsdHeaderInfo? = null
    private var dstReader: DstDffFrameReader? = null
    private var sacdTrackExtractor: SacdIsoTrackExtractor? = null
    private var converter: DsdToPcmConverter? = null
    private var downmixer: DsdMultichannelDownmixer? = null
    private var channelScratch: FloatArray = FloatArray(0)
    private val stereoScratch: FloatArray = FloatArray(2)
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
            if (fourCc == SacdIsoPlaybackPath.STREAM_MAGIC_HI &&
                scratchBuf.getInt(4) == SacdIsoPlaybackPath.STREAM_MAGIC_LO
            ) {
                return true
            }
            if (fourCc == DSF_MAGIC) {
                scratchBuf.order(ByteOrder.LITTLE_ENDIAN)
                if (scratchBuf.getLong(4) != 28L) return false
                if (!input.peekFully(scratch, 16, 16, true)) return false
                return scratchBuf.getInt(28) == FMT_MAGIC_LE
            }
            fourCc == FRM8_MAGIC && scratchBuf.getInt(12) == DSD_SUBTYPE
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
                downmixer = null
            } else {
                dopEncapsulator = null
                converter = DsdToPcmConverter(
                    channels = parsed.sourceChannels,
                    decimationBytesPerSample = parsed.decimationBytesPerSample,
                    lsbFirst = parsed.lsbFirst,
                )
                downmixer = if (parsed.downmixedToStereo) {
                    channelScratch = FloatArray(parsed.sourceChannels)
                    DsdMultichannelDownmixer.create(
                        sourceChannels = parsed.sourceChannels,
                        dsfChannelType = parsed.dsfChannelType,
                        dffSpeakerIds = parsed.dffSpeakerIds,
                    )
                } else {
                    null
                }
            }
            track.format(
                Format.Builder()
                    .setSampleMimeType(MimeTypes.AUDIO_RAW)
                    .setSampleRate(parsed.pcmSampleRateHz)
                    .setChannelCount(parsed.outputChannels)
                    .setPcmEncoding(parsed.pcmEncoding)
                    .setAverageBitrate((parsed.dsdSampleRateHz.toLong() * parsed.sourceChannels)
                        .takeIf { it <= Int.MAX_VALUE }?.toInt() ?: Format.NO_VALUE)
                    .setCustomData(
                        DsdDeliveryObservation(
                            mode = parsed.deliveryMode,
                            sourceSampleRateHz = parsed.dsdSampleRateHz,
                            sourceChannelCount = parsed.sourceChannels,
                            downmixedToStereo = parsed.downmixedToStereo,
                            conversionReason = parsed.conversionReason,
                        ),
                    )
                    .build(),
            )
            val seekMap = when (parsed.kind) {
                ContainerKind.DFF_DST -> DstDffFrameReader.DstSeekMap(parsed, checkNotNull(parsed.dstMetadata))
                ContainerKind.SACD_ISO -> SacdIsoTrackExtractor.SacdSeekMap(parsed, checkNotNull(parsed.sacdPath))
                else -> DsdFormatSupport.DsdSeekMap(parsed)
            }
            output.seekMap(seekMap)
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

        if (currentPcmFrame >= info.totalPcmFrames) {
            return Extractor.RESULT_END_OF_INPUT
        }
        if ((info.kind == ContainerKind.DSF || info.kind == ContainerKind.DFF) && input.position >= info.dataEnd) {
            return Extractor.RESULT_END_OF_INPUT
        }

        return when (info.kind) {
            ContainerKind.DSF -> readDsfBlocks(input, info)
            ContainerKind.DFF -> readDffChunk(input, info)
            ContainerKind.DFF_DST -> readStreamedInterleaved(input, info) { buf, maxBytes, groupBytes ->
                checkNotNull(dstReader).readDecodedBytes(input, buf, maxBytes, groupBytes)
            }
            ContainerKind.SACD_ISO -> readStreamedInterleaved(input, info) { buf, maxBytes, groupBytes ->
                checkNotNull(sacdTrackExtractor).readDecodedBytes(input, buf, maxBytes, groupBytes)
            }
        }
    }

    private fun readDsfBlocks(
        input: ExtractorInput,
        info: DsdHeaderInfo,
    ): Int {
        val srcChannels = info.sourceChannels
        val outChannels = info.outputChannels
        val blockGroupBytes = info.blockSizePerChannel.toLong() * srcChannels.toLong()
        val toRead = minOf(blockGroupBytes, info.dataEnd - input.position).toInt()
        if (ioBuffer.size < toRead) {
            ioBuffer = ByteArray(toRead)
        }
        input.readFully(ioBuffer, 0, toRead)

        val channelStride = if (toRead.toLong() == blockGroupBytes) info.blockSizePerChannel else info.tailChannelStride
        val bytesInLastChannel = toRead - (srcChannels - 1) * channelStride
        val decBytes = info.decimationBytesPerSample
        val usableSamples = (minOf(channelStride, bytesInLastChannel) / decBytes)
            .coerceAtMost((info.totalPcmFrames - currentPcmFrame).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        if (usableSamples <= 0) return Extractor.RESULT_END_OF_INPUT

        val bytesPerSample = dopEncapsulator?.bytesPerSample ?: Float.SIZE_BYTES
        val pcmOutBytes = usableSamples * outChannels * bytesPerSample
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
                channels = srcChannels,
                outBuffer = outBuf,
            )
        } else {
            val conv = checkNotNull(converter)
            val mix = downmixer
            if (mix != null) {
                for (s in 0 until usableSamples) {
                    val chByteOffset = s * decBytes
                    for (ch in 0 until srcChannels) {
                        channelScratch[ch] = conv.decimateOneSample(ch, ioBuffer, ch * channelStride + chByteOffset)
                    }
                    mix.downmixToStereo(channelScratch, stereoScratch)
                    outBuf.putFloat(stereoScratch[0])
                    outBuf.putFloat(stereoScratch[1])
                }
            } else {
                for (s in 0 until usableSamples) {
                    val chByteOffset = s * decBytes
                    for (ch in 0 until srcChannels) {
                        outBuf.putFloat(conv.decimateOneSample(ch, ioBuffer, ch * channelStride + chByteOffset))
                    }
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

    private fun readDffChunk(input: ExtractorInput, info: DsdHeaderInfo): Int {
        val groupBytes = info.decimationBytesPerSample * info.sourceChannels
        val remainingFrames = (info.totalPcmFrames - currentPcmFrame).coerceAtMost(512L).toInt()
        if (remainingFrames <= 0) return Extractor.RESULT_END_OF_INPUT
        val samplesToEmit = minOf(remainingFrames.toLong() * groupBytes, info.dataEnd - input.position).toInt() / groupBytes
        if (samplesToEmit <= 0) return Extractor.RESULT_END_OF_INPUT
        val exactRead = samplesToEmit * groupBytes
        if (ioBuffer.size < exactRead) ioBuffer = ByteArray(exactRead)
        input.readFully(ioBuffer, 0, exactRead)
        return emitInterleavedDsd(ioBuffer, samplesToEmit, info)
    }

    private inline fun readStreamedInterleaved(
        input: ExtractorInput,
        info: DsdHeaderInfo,
        fillBuffer: (ByteArray, Int, Int) -> Int,
    ): Int {
        val groupBytes = info.decimationBytesPerSample * info.sourceChannels
        val remainingFrames = (info.totalPcmFrames - currentPcmFrame).coerceAtMost(512L).toInt()
        if (remainingFrames <= 0) return Extractor.RESULT_END_OF_INPUT
        val requestedBytes = remainingFrames * groupBytes
        if (ioBuffer.size < requestedBytes) ioBuffer = ByteArray(requestedBytes)
        val decodedBytes = fillBuffer(ioBuffer, requestedBytes, groupBytes)
        val samplesToEmit = decodedBytes / groupBytes
        if (samplesToEmit <= 0) return Extractor.RESULT_END_OF_INPUT
        return emitInterleavedDsd(ioBuffer, samplesToEmit, info)
    }

    private fun emitInterleavedDsd(
        dsdBytes: ByteArray,
        samplesToEmit: Int,
        info: DsdHeaderInfo,
    ): Int {
        val srcChannels = info.sourceChannels
        val groupBytes = info.decimationBytesPerSample * srcChannels
        val bytesPerSample = dopEncapsulator?.bytesPerSample ?: Float.SIZE_BYTES
        val pcmOutBytes = samplesToEmit * info.outputChannels * bytesPerSample
        outPacket.reset(pcmOutBytes)
        val outBuf = ByteBuffer.wrap(outPacket.data, 0, pcmOutBytes).order(ByteOrder.nativeOrder())

        val invalidated = isDopInvalidatedNow(info)
        if (invalidated) {
            outPacket.data.fill(0, 0, pcmOutBytes)
        } else if (info.deliveryMode == DsdDeliveryMode.DOP) {
            checkNotNull(dopEncapsulator).encodeInterleaved(
                dsdBytes = dsdBytes,
                offset = 0,
                frames = samplesToEmit,
                channels = srcChannels,
                outBuffer = outBuf,
            )
        } else {
            val conv = checkNotNull(converter)
            val mix = downmixer
            if (mix != null) {
                for (s in 0 until samplesToEmit) {
                    val base = s * groupBytes
                    for (ch in 0 until srcChannels) {
                        channelScratch[ch] = conv.decimateOneSample(ch, dsdBytes, base + ch, srcChannels)
                    }
                    mix.downmixToStereo(channelScratch, stereoScratch)
                    outBuf.putFloat(stereoScratch[0])
                    outBuf.putFloat(stereoScratch[1])
                }
            } else {
                for (s in 0 until samplesToEmit) {
                    val base = s * groupBytes
                    for (ch in 0 until srcChannels) {
                        outBuf.putFloat(conv.decimateOneSample(ch, dsdBytes, base + ch, srcChannels))
                    }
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
        return if (currentPcmFrame >= info.totalPcmFrames) Extractor.RESULT_END_OF_INPUT else Extractor.RESULT_CONTINUE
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
        val targetFrame = info.seekFrame(timeUs)
        when (info.kind) {
            ContainerKind.DFF_DST -> {
                val (alignedFrame, bytePos) = checkNotNull(dstReader).prepareSeek(targetFrame, info.decimationBytesPerSample)
                currentPcmFrame = alignedFrame
                pendingSeekBytePosition = bytePos
            }
            ContainerKind.SACD_ISO -> {
                val (alignedFrame, bytePos) = checkNotNull(sacdTrackExtractor).prepareSeek(targetFrame)
                currentPcmFrame = alignedFrame
                pendingSeekBytePosition = bytePos
            }
            else -> {
                currentPcmFrame = targetFrame
                pendingSeekBytePosition = info.bytePosition(currentPcmFrame)
            }
        }
    }

    override fun release() = Unit

    private fun readHeader(input: ExtractorInput): DsdHeaderInfo = try {
        val peek = ByteArray(16)
        input.readFully(peek, 0, 12)
        val bb = ByteBuffer.wrap(peek).order(ByteOrder.BIG_ENDIAN)
        when (bb.getInt(0)) {
            SacdIsoPlaybackPath.STREAM_MAGIC_HI -> {
                if (bb.getInt(4) != SacdIsoPlaybackPath.STREAM_MAGIC_LO) malformed("Unrecognized DSD container")
                val header64 = ByteArray(SacdIsoPlaybackPath.STREAM_HEADER_BYTES)
                peek.copyInto(header64, 0, 0, 12)
                input.readFully(header64, 12, SacdIsoPlaybackPath.STREAM_HEADER_BYTES - 12)
                val (info, sacd) = SacdIsoTrackExtractor.parseHeader(header64) { rate, ch ->
                    resolveDeliverySpec(rate, sourceChannels = ch)
                }
                sacdTrackExtractor = sacd
                info
            }
            DSF_MAGIC -> parseDsfHeader(input, peek)
            FRM8_MAGIC -> parseDffHeader(input, peek)
            else -> malformed("Unrecognized DSD container")
        }
    } catch (eof: EOFException) {
        malformed("Truncated DSD container header", eof)
    }

    private fun malformed(message: String, cause: Throwable? = null): Nothing {
        throw ParserException.createForMalformedContainer(message, DsdMalformedContainerException(message, cause))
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
        if (dsdSize != 28L || totalFileSize < 92L) malformed("Invalid DSF DSD chunk")

        val fmtBytes = ByteArray(52)
        input.readFully(fmtBytes, 0, 52)
        val fmt = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
        if (fmt.getInt(0) != FMT_MAGIC_LE || fmt.getLong(4) != 52L ||
            fmt.getInt(12) != 1 || fmt.getInt(16) != 0
        ) malformed("Unsupported DSF format chunk")
        val channelType = fmt.getInt(20)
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
        if (dataHeader.getInt(0) != DATA_MAGIC_LE) malformed("Missing DSF data chunk")
        val dataChunkSize = dataHeader.getLong(4)
        val dataStart = 92L
        val metadataStart = dsdChunk.getLong(20)
        if (dataChunkSize < 12 || metadataStart != 0L && metadataStart < dataStart) {
            malformed("Invalid DSF data bounds")
        }
        val dataLimit = minOf(totalFileSize, input.length.takeIf { it >= 0 } ?: totalFileSize,
            metadataStart.takeIf { it > 0 } ?: totalFileSize)
        val payloadBytes = minOf(dataChunkSize - 12L, (dataLimit - dataStart).coerceAtLeast(0L))
        val spec = resolveDeliverySpec(dsdRate, sourceChannels = channels, maxDecimationBytes = blockSize.coerceAtMost(32))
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
            sourceChannels = channels,
            outputChannels = spec.outputChannels,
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
            downmixedToStereo = spec.downmixedToStereo,
            conversionReason = spec.conversionReason,
            dsfChannelType = channelType,
        )
    }

    private fun parseDffHeader(input: ExtractorInput, initial12: ByteArray): DsdHeaderInfo {
        val sub = ByteArray(4)
        input.readFully(sub, 0, 4)
        val formSize = ByteBuffer.wrap(initial12).order(ByteOrder.BIG_ENDIAN).getLong(4)
        if (ByteBuffer.wrap(sub).order(ByteOrder.BIG_ENDIAN).getInt(0) != DSD_SUBTYPE ||
            formSize !in 4..(Long.MAX_VALUE - 12)
        ) malformed("Invalid DFF FRM8 header")
        val formEnd = 12L + formSize
        var channels = 0
        var dffSpeakers: List<String>? = null
        var dsdRate = 0
        var compressedDst = false
        var dataStart = -1L
        var dataSize = 0L
        var preDstiEntries: List<Pair<Long, Int>>? = null

        val chunkHdr = ByteArray(12)
        val chunkBb = ByteBuffer.wrap(chunkHdr).order(ByteOrder.BIG_ENDIAN)
        while (formEnd - input.position >= 12L) {
            input.readFully(chunkHdr, 0, 12)
            val chunkId = chunkBb.getInt(0)
            val chunkSize = chunkBb.getLong(4)
            if (chunkSize !in 0..(formEnd - input.position)) malformed("Invalid DFF chunk size")
            val payloadStart = input.position
            when (chunkId) {
                PROP_MAGIC -> {
                    if (chunkSize < 4) malformed("Invalid DFF PROP chunk")
                    val sndId = ByteArray(4)
                    input.readFully(sndId, 0, 4)
                    if (ByteBuffer.wrap(sndId).order(ByteOrder.BIG_ENDIAN).getInt(0) != SND_MAGIC) {
                        malformed("Invalid DFF PROP/SND")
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
                                val speakerBytes = subSize - 2
                                if (channels in 1..8 && speakerBytes >= channels * 4L) {
                                    val idsBuf = ByteArray(channels * 4)
                                    input.readFully(idsBuf, 0, idsBuf.size)
                                    dffSpeakers = List(channels) { idx -> String(idsBuf, idx * 4, 4, Charsets.ISO_8859_1) }
                                    skipExact(input, speakerBytes - idsBuf.size)
                                } else skipExact(input, speakerBytes)
                            } else skipExact(input, subSize)
                            CMPR_MAGIC -> if (subSize >= 4) {
                                val buf = ByteArray(4)
                                input.readFully(buf, 0, 4)
                                val cmpr = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN).getInt(0)
                                if (cmpr == DST_SUBTYPE) compressedDst = true
                                else if (cmpr != DSD_SUBTYPE) throw ParserException.createForUnsupportedContainerFeature("Unsupported DFF compression")
                                skipExact(input, subSize - 4)
                            } else skipExact(input, subSize)
                            else -> skipExact(input, subSize)
                        }
                        if ((subSize and 1L) != 0L && input.position < propEnd) skipExact(input, 1L)
                    }
                    val remainingProp = propEnd - input.position
                    if (remainingProp > 0) skipExact(input, remainingProp)
                }
                DSTI_MAGIC -> preDstiEntries = DstDffFrameReader.parseDstiChunk(input, chunkSize)
                DST_SUBTYPE -> { compressedDst = true; dataStart = payloadStart; dataSize = chunkSize; break }
                DSD_SUBTYPE -> { dataStart = payloadStart; dataSize = chunkSize; break }
                else -> skipExact(input, chunkSize)
            }
            if ((chunkSize and 1L) != 0L && input.position < formEnd) skipExact(input, 1L)
        }
        if (channels !in 1..8 || dsdRate <= 0 || dataStart < 0 || dataSize <= 0) {
            malformed("Incomplete DFF stream properties")
        }
        val spec = resolveDeliverySpec(dsdRate, sourceChannels = channels)
        val dataEnd = minOf(dataStart + dataSize, input.length.takeIf { it >= 0 } ?: formEnd)
        val dstMeta = if (compressedDst) {
            DstDffFrameReader.parseMetadata(
                input = input, formEnd = formEnd,
                dstChunkStart = dataStart,
                dstChunkEnd = dataEnd,
                dsdRateHz = dsdRate,
                channels = channels,
                initialDstiEntries = preDstiEntries,
            ).also { dstReader = DstDffFrameReader(it, sourceChannels = channels) }
        } else null
        val totalPcmFrames = if (dstMeta != null) {
            dstMeta.numFrames * (dstMeta.bytesPerChannel / spec.decimationBytesPerSample).toLong()
        } else {
            (dataEnd - dataStart).coerceAtLeast(0L) / (channels * spec.decimationBytesPerSample)
        }
        return DsdHeaderInfo(
            kind = if (dstMeta != null) ContainerKind.DFF_DST else ContainerKind.DFF,
            sourceChannels = channels,
            outputChannels = spec.outputChannels,
            dsdSampleRateHz = dsdRate,
            pcmSampleRateHz = spec.pcmSampleRateHz,
            decimationBytesPerSample = spec.decimationBytesPerSample,
            lsbFirst = false,
            blockSizePerChannel = 1,
            dataStart = dstMeta?.firstFrameOffset ?: dataStart,
            dataEnd = dstMeta?.dstChunkEnd ?: dataEnd,
            totalPcmFrames = totalPcmFrames,
            pcmEncoding = spec.pcmEncoding,
            deliveryMode = spec.deliveryMode,
            downmixedToStereo = spec.downmixedToStereo,
            conversionReason = spec.conversionReason,
            dffSpeakerIds = dffSpeakers,
            dstMetadata = dstMeta,
        )
    }

    private fun skipExact(input: ExtractorInput, count: Long) {
        var remaining = count
        while (remaining > 0L) {
            val step = minOf(remaining, Int.MAX_VALUE.toLong()).toInt()
            input.skipFully(step)
            remaining -= step
        }
    }

    private fun resolveDeliverySpec(
        dsdSampleRateHz: Int,
        sourceChannels: Int,
        maxDecimationBytes: Int = 32,
    ): DeliverySpec {
        val gate = if (DsdFormatSupport.isStereoDopCompatible(sourceChannels)) {
            dopGateProvider?.invoke(dsdSampleRateHz)
        } else {
            null
        }
        if (gate != null && gate.allowed && gate.targetSampleRateHz != null && gate.targetPcmEncoding != null) {
            return DeliverySpec(
                pcmSampleRateHz = gate.targetSampleRateHz,
                decimationBytesPerSample = 2,
                pcmEncoding = gate.targetPcmEncoding,
                deliveryMode = DsdDeliveryMode.DOP,
                outputChannels = sourceChannels,
                downmixedToStereo = false,
                conversionReason = null,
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
        val downmix = DsdFormatSupport.shouldDownmixToStereo(
            sourceChannels = sourceChannels,
            deliveryMode = DsdDeliveryMode.DSD_TO_PCM,
            downmixEnabled = downmixMultichannelToStereo,
        )
        return DeliverySpec(
            pcmSampleRateHz = pcmRate,
            decimationBytesPerSample = decBytes,
            pcmEncoding = C.ENCODING_PCM_FLOAT,
            deliveryMode = DsdDeliveryMode.DSD_TO_PCM,
            outputChannels = if (downmix) 2 else sourceChannels,
            downmixedToStereo = downmix,
            conversionReason = if (downmix) DsdFormatSupport.REASON_MULTICHANNEL_DOWNMIX else null,
        )
    }

    companion object {
        private const val DSF_MAGIC = 0x44534420 // "DSD " BE
        private const val FRM8_MAGIC = 0x46524D38 // "FRM8" BE
        private const val DSD_SUBTYPE = 0x44534420 // "DSD " BE
        private const val DST_SUBTYPE = 0x44535420 // "DST " BE
        private const val DSTI_MAGIC = 0x44535449 // "DSTI" BE
        private const val FMT_MAGIC_LE = 0x20746D66 // "fmt " LE
        private const val DATA_MAGIC_LE = 0x61746164 // "data" LE
        private const val PROP_MAGIC = 0x50524F50 // "PROP"
        private const val SND_MAGIC = 0x534E4420 // "SND "
        private const val FS_MAGIC = 0x46532020 // "FS  "
        private const val CHNL_MAGIC = 0x43484E4C // "CHNL"
        private const val CMPR_MAGIC = 0x434D5052 // "CMPR"

        internal fun resolveTargetPcmRate(
            dsdSampleRateHz: Int,
            supportedSampleRatesHz: List<Int> = emptyList(),
            maxDecimationBytes: Int = 32,
        ): Pair<Int, Int> = DsdFormatSupport.resolveTargetPcmRate(
            dsdSampleRateHz = dsdSampleRateHz,
            supportedSampleRatesHz = supportedSampleRatesHz,
            maxDecimationBytes = maxDecimationBytes,
        )
    }
}
