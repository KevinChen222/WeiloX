package com.amplayer.navidrome.core.playback.dsp

import android.media.AudioTrack
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.playback.DsdDeliveryObservation
import com.amplayer.navidrome.core.playback.PlaybackOutputDeviceCapabilities
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.roundToLong

/** Keep Media3's PCM frame accounting independent of the AudioTrack encoding and sample rate it can open. */
@UnstableApi
internal class PcmOutputProvider(
    delegate: AudioOutputProvider,
    private val dspChain: DspProcessorChain,
    private val minBufferSize: (Int, Int, Int) -> Int = AudioTrack::getMinBufferSize,
    private val onOutputCreated: (AudioOutput) -> Unit = {},
    private val processPcm16: Boolean = true,
    private val capabilitiesProvider: () -> PlaybackOutputDeviceCapabilities? = { null },
    private val dopWriteAllowed: (dsdSampleRateHz: Int?) -> Boolean = { true },
    private val onDopSinkInvalidated: () -> Unit = {},
) : ForwardingAudioOutputProvider(delegate) {

    constructor(
        delegate: AudioOutputProvider,
        replayGain: ReplayGainAudioProcessor,
        minBufferSize: (Int, Int, Int) -> Int = AudioTrack::getMinBufferSize,
        onOutputCreated: (AudioOutput) -> Unit = {},
    ) : this(delegate, DspProcessorChain(replayGain), minBufferSize, onOutputCreated, processPcm16 = false)

    // Accessed on the playback thread during the sink's synchronous initialization callback.
    private var actualOutputConfig: AudioOutputProvider.OutputConfig? = null

    @Volatile
    private var currentStreamDop: Boolean = false

    @Volatile
    private var currentDopDsdRateHz: Int? = null

    fun setCurrentStreamDop(isDop: Boolean, dsdSampleRateHz: Int?) {
        currentStreamDop = isDop
        currentDopDsdRateHz = dsdSampleRateHz
    }

    override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport {
        val format = formatConfig.format
        val encoding = format.pcmEncoding
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW ||
            (!isHighResolutionOutput(encoding) && encoding != C.ENCODING_PCM_16BIT) ||
            format.sampleRate <= 0 || format.channelCount <= 0
        ) {
            return super.getFormatSupport(formatConfig)
        }
        val directSupport = super.getFormatSupport(formatConfig)
        if (directSupport.supportLevel != AudioOutputProvider.FORMAT_UNSUPPORTED) {
            return directSupport
        }
        if (currentStreamDop) return directSupport
        val channelMask = Util.getAudioTrackChannelConfig(format)
        if (channelMask == 0) return directSupport
        val capabilities = capabilitiesProvider()
        for (rate in PcmResampler.selectFallbackSampleRates(format.sampleRate, capabilities?.supportedSampleRatesHz.orEmpty())) {
            for (candidate in selectOutputEncodings(encoding, rate, channelMask, capabilities, isDopStream = false)) {
                if (minBufferSize(rate, channelMask, candidate) <= 0) continue
                val probeConfig = formatConfig.withFormat(
                    format.buildUpon().setSampleRate(rate).setPcmEncoding(candidate).build(),
                    preferredBufferSize = formatConfig.preferredBufferSize,
                )
                val support = super.getFormatSupport(probeConfig)
                if (support.supportLevel != AudioOutputProvider.FORMAT_UNSUPPORTED) {
                    return support
                }
            }
        }
        return directSupport
    }

    override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
        val format = formatConfig.format
        val encoding = format.pcmEncoding
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW ||
            (!isHighResolutionOutput(encoding) && encoding != C.ENCODING_PCM_16BIT)
        ) {
            return super.getOutputConfig(formatConfig)
        }
        val channelMask = Util.getAudioTrackChannelConfig(format)
        val sourceRate = format.sampleRate
        val sourceBytes = Util.getByteDepth(encoding)
        val capabilities = capabilitiesProvider()
        val isDop = currentStreamDop
        val candidateRates = candidateSampleRates(sourceRate, capabilities, isDop)

        // Fast path: unmodified PCM16 at native rate with no USB DAC promotion needed.
        if (encoding == C.ENCODING_PCM_16BIT) {
            val nativeEncodings = selectOutputEncodings(encoding, sourceRate, channelMask, capabilities, isDop)
            if (nativeEncodings.size == 1 && nativeEncodings[0] == C.ENCODING_PCM_16BIT &&
                minBufferSize(sourceRate, channelMask, C.ENCODING_PCM_16BIT) > 0
            ) {
                try {
                    return super.getOutputConfig(formatConfig)
                } catch (error: AudioOutputProvider.ConfigurationException) {
                    if (candidateRates.size <= 1) throw error
                }
            }
        }

        var failure: AudioOutputProvider.ConfigurationException? = null
        for (candidateRate in candidateRates) {
            for (candidate in selectOutputEncodings(encoding, candidateRate, channelMask, capabilities, isDop)) {
                if (minBufferSize(candidateRate, channelMask, candidate) <= 0) continue
                val candidateBytes = Util.getByteDepth(candidate)
                val preferredSize = formatConfig.preferredBufferSize
                val scaledPreferredSize = if (preferredSize == C.LENGTH_UNSET) {
                    preferredSize
                } else {
                    scaleBufferSize(preferredSize, sourceBytes, candidateBytes, sourceRate, candidateRate)
                }
                val request = formatConfig.withFormat(
                    format.buildUpon().setSampleRate(candidateRate).setPcmEncoding(candidate).build(),
                    preferredBufferSize = scaledPreferredSize,
                    forcePlaybackParameters = isHighResolutionOutput(encoding),
                )
                try {
                    val actual = super.getOutputConfig(request)
                    val actualBytes = Util.getByteDepth(actual.encoding)
                    val channels = Integer.bitCount(actual.channelMask).coerceAtLeast(1)
                    val inputFrameBytes = sourceBytes * channels
                    val scaledBack = alignToFrame(
                        scaleBufferSize(actual.bufferSize, actualBytes, sourceBytes, actual.sampleRate, sourceRate),
                        inputFrameBytes,
                    )
                    return actual.buildUpon()
                        .setEncoding(encoding)
                        .setSampleRate(sourceRate)
                        .setBufferSize(scaledBack)
                        .build()
                } catch (error: AudioOutputProvider.ConfigurationException) {
                    failure = error
                }
            }
        }
        throw failure ?: unavailableOutput(sourceRate, channelMask, encoding)
    }

    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val encoding = config.encoding
        if (!isHighResolutionOutput(encoding) && encoding != C.ENCODING_PCM_16BIT) {
            return createDelegate(config)
        }

        val sourceRate = config.sampleRate
        val sourceBytes = Util.getByteDepth(encoding)
        val channels = Integer.bitCount(config.channelMask).coerceAtLeast(1)
        val capabilities = capabilitiesProvider()
        val isDop = currentStreamDop
        val dsdRate = currentDopDsdRateHz
        val candidateRates = candidateSampleRates(sourceRate, capabilities, isDop)
        var failure: AudioOutputProvider.InitializationException? = null

        for (candidateRate in candidateRates) {
            for (candidate in selectOutputEncodings(encoding, candidateRate, config.channelMask, capabilities, isDop)) {
                val minimum = minBufferSize(candidateRate, config.channelMask, candidate)
                if (minimum <= 0) continue
                val candidateBytes = Util.getByteDepth(candidate)
                val frameBytes = candidateBytes * channels
                val scaledBufferSize = scaleBufferSize(config.bufferSize, sourceBytes, candidateBytes, sourceRate, candidateRate)
                val bufferSize = alignToFrame(maxOf(scaledBufferSize, minimum), frameBytes)
                val actual = if (candidate == encoding && candidateRate == sourceRate && bufferSize == config.bufferSize) {
                    config
                } else {
                    config.buildUpon()
                        .setEncoding(candidate)
                        .setSampleRate(candidateRate)
                        .setBufferSize(bufferSize)
                        .build()
                }
                val output = try {
                    createDelegate(actual)
                } catch (error: AudioOutputProvider.InitializationException) {
                    failure = error
                    continue
                }
                if (encoding == C.ENCODING_PCM_16BIT &&
                    candidate == C.ENCODING_PCM_16BIT &&
                    candidateRate == sourceRate &&
                    !processPcm16 &&
                    !isDop
                ) {
                    return output
                }
                configureStages(candidateRate, channels)
                return if (encoding == C.ENCODING_PCM_FLOAT &&
                    candidateRate == sourceRate &&
                    (candidate == C.ENCODING_PCM_FLOAT || candidate == C.ENCODING_PCM_16BIT) &&
                    !isDop
                ) {
                    FloatPcmOutput(output, dspChain, candidate == C.ENCODING_PCM_16BIT, config.channelMask)
                } else {
                    PcmDspOutput(
                        delegate = output,
                        dspChain = dspChain,
                        inputEncoding = encoding,
                        outputEncoding = candidate,
                        channelMask = config.channelMask,
                        inputSampleRateHz = sourceRate,
                        outputSampleRateHz = candidateRate,
                        isDopStream = isDop,
                        isNextStreamDop = { currentStreamDop },
                        dopWriteAllowed = { dopWriteAllowed(dsdRate) },
                        onDopSinkInvalidated = onDopSinkInvalidated,
                    )
                }
            }
        }
        throw failure ?: AudioOutputProvider.InitializationException(unavailableOutput(sourceRate, config.channelMask, encoding))
    }

    fun supportsNativeInteger(format: Format): Boolean {
        if (!isWideIntegerPcm(format.pcmEncoding) || format.sampleRate <= 0 || format.channelCount <= 0) return false
        val channelMask = Util.getAudioTrackChannelConfig(format)
        if (channelMask == 0) return false
        val capabilities = capabilitiesProvider()
        val isDop = currentStreamDop
        for (rate in candidateSampleRates(format.sampleRate, capabilities, isDop)) {
            for (candidate in selectOutputEncodings(format.pcmEncoding, rate, channelMask, capabilities, isDop)) {
                if (isWideIntegerPcm(candidate) && minBufferSize(rate, channelMask, candidate) > 0) {
                    return true
                }
            }
        }
        return false
    }

    private fun candidateSampleRates(
        sourceRate: Int,
        capabilities: PlaybackOutputDeviceCapabilities?,
        isDopStream: Boolean,
    ): List<Int> {
        if (sourceRate <= 0) return emptyList()
        if (isDopStream) return listOf(sourceRate)
        return buildList {
            add(sourceRate)
            addAll(PcmResampler.selectFallbackSampleRates(sourceRate, capabilities?.supportedSampleRatesHz.orEmpty()))
        }
    }

    private fun AudioOutputProvider.FormatConfig.withFormat(
        newFormat: Format,
        preferredBufferSize: Int,
        forcePlaybackParameters: Boolean = false,
    ): AudioOutputProvider.FormatConfig = AudioOutputProvider.FormatConfig.Builder(newFormat)
        .setAudioAttributes(audioAttributes)
        .setPreferredDevice(preferredDevice)
        .setEnableHighResolutionPcmOutput(enableHighResolutionPcmOutput)
        .setEnablePlaybackParameters(if (forcePlaybackParameters) true else enablePlaybackParameters)
        .setEnableOffload(enableOffload)
        .setAudioSessionId(audioSessionId)
        .setVirtualDeviceId(virtualDeviceId)
        .setEnableTunneling(enableTunneling)
        .setPreferredBufferSize(preferredBufferSize)
        .build()

    private fun unavailableOutput(sampleRate: Int, channelMask: Int, encoding: Int) =
        AudioOutputProvider.ConfigurationException("No PCM output at $sampleRate Hz (mask=$channelMask, encoding=$encoding)")

    private fun configureStages(sampleRateHz: Int, channels: Int) {
        dspChain.configureStages(sampleRateHz, channels.coerceAtLeast(1))
    }

    private fun createDelegate(config: AudioOutputProvider.OutputConfig): AudioOutput =
        super.getAudioOutput(config).also { output ->
            actualOutputConfig = config
            onOutputCreated(output)
        }

    fun actualTrackConfig(config: AudioTrackConfig): AudioTrackConfig {
        val actual = actualOutputConfig ?: return config
        if (actual.encoding == config.encoding &&
            actual.sampleRate == config.sampleRate &&
            actual.bufferSize == config.bufferSize
        ) return config
        return AudioTrackConfig(
            actual.encoding, actual.sampleRate, config.channelConfig, config.tunneling, config.offload, actual.bufferSize,
        )
    }

    private fun isHighResolutionOutput(encoding: Int): Boolean = encoding == C.ENCODING_PCM_FLOAT || isWideIntegerPcm(encoding)

    private fun scaleBufferSize(
        size: Int,
        sourceBytes: Int,
        targetBytes: Int,
        sourceRate: Int,
        targetRate: Int,
    ): Int {
        if (size <= 0) return size
        if (sourceBytes == targetBytes && sourceRate == targetRate) return size
        val scaled = ceil(size.toDouble() * targetBytes / sourceBytes * targetRate / sourceRate).toLong()
        return scaled.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun alignToFrame(size: Int, frameBytes: Int): Int {
        if (frameBytes <= 1) return size.coerceAtLeast(1)
        val positive = size.coerceAtLeast(frameBytes)
        return ((positive + frameBytes - 1) / frameBytes) * frameBytes
    }

    internal companion object {
        /**
         * Selects ordered wire PCM encodings for [sourceEncoding]. On USB DACs with probed
         * Bit-Perfect or integer PCM capabilities, promotes or aligns integer containers
         * (e.g. S16->S24/S32, S24->S32, Float32->S32/S24) so Android 14+ Bit-Perfect mixer
         * negotiation matches hardware formats instead of falling back to the 48 kHz mixer.
         */
        fun selectOutputEncodings(
            sourceEncoding: Int,
            sampleRateHz: Int,
            channelMask: Int,
            capabilities: PlaybackOutputDeviceCapabilities?,
            isDopStream: Boolean = false,
        ): IntArray {
            if (isDopStream) return intArrayOf(sourceEncoding)
            if (capabilities == null || capabilities.category != AudioDeviceCategory.USB_DAC) {
                return defaultEncodings(sourceEncoding)
            }
            val bpEncodings = capabilities.bitPerfectFormats
                .asSequence()
                .filter { it.sampleRateHz == sampleRateHz && it.channelMask == channelMask }
                .map { it.pcmEncoding }
                .toSet()
            val dacSupported = capabilities.supportedPcmEncodings.toSet()
            val ordered = LinkedHashSet<Int>()

            when (sourceEncoding) {
                C.ENCODING_PCM_16BIT -> {
                    if (C.ENCODING_PCM_16BIT in bpEncodings) {
                        ordered += C.ENCODING_PCM_16BIT
                    } else if (bpEncodings.isNotEmpty()) {
                        if (C.ENCODING_PCM_24BIT in bpEncodings) ordered += C.ENCODING_PCM_24BIT
                        if (C.ENCODING_PCM_32BIT in bpEncodings) ordered += C.ENCODING_PCM_32BIT
                    }
                    ordered += C.ENCODING_PCM_16BIT
                }

                C.ENCODING_PCM_24BIT -> {
                    if (C.ENCODING_PCM_24BIT in bpEncodings) ordered += C.ENCODING_PCM_24BIT
                    if (C.ENCODING_PCM_32BIT in bpEncodings) ordered += C.ENCODING_PCM_32BIT
                    if (bpEncodings.isEmpty() &&
                        C.ENCODING_PCM_32BIT in dacSupported &&
                        C.ENCODING_PCM_24BIT !in dacSupported
                    ) {
                        ordered += C.ENCODING_PCM_32BIT
                    }
                    ordered.addAll(defaultEncodings(sourceEncoding).toList())
                }

                C.ENCODING_PCM_32BIT -> {
                    if (C.ENCODING_PCM_32BIT in bpEncodings) ordered += C.ENCODING_PCM_32BIT
                    ordered.addAll(defaultEncodings(sourceEncoding).toList())
                }

                C.ENCODING_PCM_FLOAT -> {
                    if (C.ENCODING_PCM_32BIT in bpEncodings) ordered += C.ENCODING_PCM_32BIT
                    if (C.ENCODING_PCM_24BIT in bpEncodings) ordered += C.ENCODING_PCM_24BIT
                    if (C.ENCODING_PCM_FLOAT in bpEncodings) ordered += C.ENCODING_PCM_FLOAT
                    if (C.ENCODING_PCM_16BIT in bpEncodings) ordered += C.ENCODING_PCM_16BIT
                    ordered += C.ENCODING_PCM_FLOAT
                    if (C.ENCODING_PCM_32BIT in dacSupported) ordered += C.ENCODING_PCM_32BIT
                    if (C.ENCODING_PCM_24BIT in dacSupported) ordered += C.ENCODING_PCM_24BIT
                    ordered += C.ENCODING_PCM_16BIT
                }

                else -> ordered.addAll(defaultEncodings(sourceEncoding).toList())
            }
            return ordered.toIntArray()
        }

        private fun defaultEncodings(encoding: Int): IntArray = when (encoding) {
            C.ENCODING_PCM_16BIT -> intArrayOf(C.ENCODING_PCM_16BIT)
            C.ENCODING_PCM_FLOAT -> intArrayOf(encoding, C.ENCODING_PCM_16BIT)
            C.ENCODING_PCM_24BIT -> intArrayOf(encoding, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)
            else -> intArrayOf(encoding, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)
        }
    }
}

@UnstableApi
internal class FloatPcmOutput(
    delegate: AudioOutput,
    dspChain: DspProcessorChain,
    outputPcm16: Boolean,
    channelMask: Int,
) : PcmDspOutput(
    delegate, dspChain, C.ENCODING_PCM_FLOAT,
    if (outputPcm16) C.ENCODING_PCM_16BIT else C.ENCODING_PCM_FLOAT, channelMask,
) {
    constructor(
        delegate: AudioOutput,
        replayGain: ReplayGainAudioProcessor,
        outputPcm16: Boolean,
        channelMask: Int,
    ) : this(delegate, DspProcessorChain(replayGain), outputPcm16, channelMask)
}

@UnstableApi
internal open class PcmDspOutput(
    delegate: AudioOutput,
    private val dspChain: DspProcessorChain,
    private val inputEncoding: Int,
    private val outputEncoding: Int,
    channelMask: Int,
    private val inputSampleRateHz: Int = 0,
    private val outputSampleRateHz: Int = inputSampleRateHz,
    private val isDopStream: Boolean = false,
    private val isNextStreamDop: () -> Boolean = { false },
    private val dopWriteAllowed: () -> Boolean = { true },
    private val onDopSinkInvalidated: () -> Unit = {},
) : ForwardingAudioOutput(delegate) {
    private val channels = Integer.bitCount(channelMask).coerceAtLeast(1)
    private val inputSampleBytes = Util.getByteDepth(inputEncoding)
    private val inputFrameBytes = channels * inputSampleBytes
    private val outputFrameBytes = channels * Util.getByteDepth(outputEncoding)
    private val resampler: PcmResampler? =
        if (!isDopStream && inputSampleRateHz > 0 && outputSampleRateHz > 0 && inputSampleRateHz != outputSampleRateHz) {
            PcmResampler(inputSampleRateHz, outputSampleRateHz, channels)
        } else {
            null
        }
    private val floatScratch by lazy(LazyThreadSafetyMode.NONE) { allocateScratch() }
    private var resampleIn = FloatArray(0)
    private var resampleOut = FloatArray(0)
    private var staged = AudioProcessor.EMPTY_BUFFER
    private var source: ByteBuffer? = null
    private var rawWrite = false
    private var stageSourcePosition = 0
    private var stageSourceFrames = 0
    private var stageOutputBytes = 0
    private var presentationTimeUs = 0L
    private var accessUnitCount = 0
    private var dopMuted = false
    private var dopInvalidationNotified = false
    private var stopped = false
    private var totalInputFrames = 0L
    private var totalOutputFrames = 0L

    override fun getSampleRate(): Int = if (resampler != null) inputSampleRateHz else super.getSampleRate()

    override fun getBufferSizeInFrames(): Long {
        val delegateFrames = super.getBufferSizeInFrames()
        return if (resampler != null) {
            (delegateFrames * inputSampleRateHz / outputSampleRateHz).coerceAtLeast(1L)
        } else {
            delegateFrames
        }
    }

    override fun getPositionUs(): Long {
        val delegatePosUs = super.getPositionUs()
        if (resampler == null || !stopped) return delegatePosUs
        val outputDurationUs = Util.sampleCountToDurationUs(totalOutputFrames, outputSampleRateHz)
        if (delegatePosUs >= outputDurationUs) {
            val inputDurationUs = Util.sampleCountToDurationUs(totalInputFrames, inputSampleRateHz)
            val minCompleteUs = if (Util.durationUsToSampleCount(inputDurationUs, inputSampleRateHz) < totalInputFrames) {
                inputDurationUs + 1L
            } else {
                inputDurationUs
            }
            return maxOf(delegatePosUs, minCompleteUs)
        }
        return delegatePosUs
    }

    override fun canReuseAudioOutput(
        previousOutputConfig: AudioOutputProvider.OutputConfig,
        nextFormatConfig: AudioOutputProvider.FormatConfig,
        nextOutputConfig: AudioOutputProvider.OutputConfig,
    ): Boolean {
        val nextIsDop = (nextFormatConfig.format.customData as? DsdDeliveryObservation)?.mode == DsdDeliveryMode.DOP ||
            isNextStreamDop()
        if (isDopStream || nextIsDop || dopMuted) return false
        if (resampler != null || previousOutputConfig.sampleRate != nextOutputConfig.sampleRate) return false
        return super.canReuseAudioOutput(previousOutputConfig, nextFormatConfig, nextOutputConfig)
    }

    override fun stop() {
        stopped = true
        val activeResampler = resampler
        if (activeResampler != null && !isDopStream && totalInputFrames > 0L) {
            flushResamplerTail(activeResampler)
        }
        super.stop()
    }

    private fun flushResamplerTail(activeResampler: PcmResampler) {
        val maxTailOut = activeResampler.maxOutputFrames(16)
        val neededOut = maxTailOut * channels
        if (resampleOut.size < neededOut) resampleOut = FloatArray(neededOut)
        val outFrames = activeResampler.drainTail(resampleOut)
        if (outFrames <= 0) return
        val outBytes = outFrames * outputFrameBytes
        ensureStagedCapacity(outBytes)
        staged.clear()
        val sampleCount = outFrames * channels
        if (shouldProcess()) {
            val dspBuf = ensureFloatScratchCapacity(sampleCount * Float.SIZE_BYTES)
            dspBuf.clear()
            for (i in 0 until sampleCount) dspBuf.putFloat(resampleOut[i])
            dspBuf.flip()
            dspChain.processFloatBuffer(dspBuf, outputPcm16 = outputEncoding == C.ENCODING_PCM_16BIT)
            while (dspBuf.hasRemaining()) writeSample(dspBuf.float)
        } else {
            for (i in 0 until sampleCount) writeSample(resampleOut[i])
        }
        staged.flip()
        val beforePos = staged.position()
        runCatching {
            super.write(staged, 1, presentationTimeUs)
        }
        val acceptedFrames = (staged.position() - beforePos) / outputFrameBytes
        totalOutputFrames += acceptedFrames
        staged.limit(0)
    }

    override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
        if (source == null) {
            source = buffer
            rawWrite = false
            this.presentationTimeUs = presentationTimeUs
            accessUnitCount = encodedAccessUnitCount
        }
        check(source === buffer)
        while (rawWrite || staged.hasRemaining() || buffer.hasRemaining()) {
            if (isDopStream) {
                evaluateDopSinkSafety()
            }
            if (!staged.hasRemaining()) {
                if (isDopStream) {
                    if (dopMuted) {
                        rawWrite = false
                        stageSilence(buffer)
                    } else {
                        rawWrite = true
                        val complete = super.write(buffer, accessUnitCount, this.presentationTimeUs)
                        if (complete) source = null
                        return complete
                    }
                } else {
                    val process = !rawWrite && shouldProcess()
                    if (resampler == null && inputEncoding == outputEncoding && !process) {
                        if (!rawWrite && !dspChain.isDirectBypassed && dspChain.outroStatsTap.enabled) {
                            dspChain.outroStatsTap.observePcmBuffer(buffer, inputEncoding)
                        }
                        // Keep forwarding the same buffer on retries, even after a partial frame.
                        rawWrite = true
                        val complete = super.write(buffer, accessUnitCount, this.presentationTimeUs)
                        if (complete) source = null
                        return complete
                    }
                    stage(buffer, process)
                    if (!staged.hasRemaining()) {
                        // Resampler absorbed a very short tail without yet emitting a new output frame.
                        buffer.position(stageSourcePosition + stageSourceFrames * inputFrameBytes)
                        continue
                    }
                }
            }
            val complete = try {
                super.write(staged, accessUnitCount, this.presentationTimeUs)
            } finally {
                if (resampler == null) {
                    // Advance by whole source frames corresponding to cumulative output bytes.
                    // A delegate can short-write anywhere, including in the middle of a PCM24 sample.
                    buffer.position(stageSourcePosition + staged.position() / outputFrameBytes * inputFrameBytes)
                } else {
                    val consumedFrames = if (!staged.hasRemaining() || stageOutputBytes <= 0) {
                        stageSourceFrames
                    } else {
                        (staged.position().toLong() * stageSourceFrames / stageOutputBytes).toInt()
                            .coerceIn(0, stageSourceFrames)
                    }
                    buffer.position(stageSourcePosition + consumedFrames * inputFrameBytes)
                }
            }
            if (!complete) return false
            check(!staged.hasRemaining())
        }
        source = null
        return true
    }

    private fun evaluateDopSinkSafety() {
        if (dopMuted) return
        val safe = dspChain.isDirectBypassed &&
            inputEncoding == outputEncoding &&
            resampler == null &&
            dopWriteAllowed()
        if (!safe) {
            dopMuted = true
            staged.limit(0)
            if (!dopInvalidationNotified) {
                dopInvalidationNotified = true
                onDopSinkInvalidated()
            }
        }
    }

    private fun stageSilence(buffer: ByteBuffer) {
        val frames = minOf(buffer.remaining() / inputFrameBytes, SCRATCH_BYTES / outputFrameBytes)
        if (frames <= 0) {
            // Partial frame residue on disconnect: drain remainder safely without forwarding DoP bytes.
            buffer.position(buffer.limit())
            staged.limit(0)
            return
        }
        stageSourcePosition = buffer.position()
        stageSourceFrames = frames
        val bytes = frames * outputFrameBytes
        stageOutputBytes = bytes
        ensureStagedCapacity(bytes)
        staged.clear()
        for (i in 0 until bytes) staged.put(0)
        staged.flip()
    }

    private fun shouldProcess(): Boolean = !dspChain.isDirectBypassed && (
        !isUnity(dspChain.replayGain.effectiveLinearGain) || dspChain.eqStage.isActive ||
            dspChain.bassSwapStage.isActive ||
            dspChain.stereoStage.isActive || dspChain.limiterStage.isActive ||
            (inputEncoding != outputEncoding && outputEncoding == C.ENCODING_PCM_16BIT && dspChain.ditherStage.isActive)
        )

    private fun stage(buffer: ByteBuffer, process: Boolean) {
        val activeResampler = resampler
        val maxFrames = SCRATCH_BYTES / (channels * Float.SIZE_BYTES)
        val frames = minOf(buffer.remaining() / inputFrameBytes, maxFrames)
        check(frames > 0 && buffer.remaining() % inputFrameBytes == 0)
        stageSourcePosition = buffer.position()
        stageSourceFrames = frames

        if (activeResampler != null) {
            val neededIn = frames * channels
            if (resampleIn.size < neededIn) resampleIn = FloatArray(neededIn)
            var idx = 0
            for (offset in stageSourcePosition until stageSourcePosition + frames * inputFrameBytes step inputSampleBytes) {
                resampleIn[idx++] = readSample(buffer, offset)
            }
            val maxOutFrames = activeResampler.maxOutputFrames(frames)
            val neededOut = maxOutFrames * channels
            if (resampleOut.size < neededOut) resampleOut = FloatArray(neededOut)
            val outFrames = activeResampler.process(resampleIn, frames, resampleOut)
            totalInputFrames += frames
            totalOutputFrames += outFrames
            val outBytes = outFrames * outputFrameBytes
            stageOutputBytes = outBytes
            ensureStagedCapacity(outBytes)
            staged.clear()
            if (outFrames > 0) {
                if (process) {
                    val dspBuf = ensureFloatScratchCapacity(outFrames * channels * Float.SIZE_BYTES)
                    dspBuf.clear()
                    val sampleCount = outFrames * channels
                    for (i in 0 until sampleCount) dspBuf.putFloat(resampleOut[i])
                    dspBuf.flip()
                    dspChain.processFloatBuffer(dspBuf, outputPcm16 = outputEncoding == C.ENCODING_PCM_16BIT)
                    while (dspBuf.hasRemaining()) writeSample(dspBuf.float)
                } else {
                    val sampleCount = outFrames * channels
                    for (i in 0 until sampleCount) writeSample(resampleOut[i])
                }
            }
            staged.flip()
            return
        }

        val outBytes = frames * outputFrameBytes
        stageOutputBytes = outBytes
        ensureStagedCapacity(outBytes)
        staged.clear()
        if (process) {
            floatScratch.clear()
            for (offset in stageSourcePosition until stageSourcePosition + frames * inputFrameBytes step inputSampleBytes) {
                floatScratch.putFloat(readSample(buffer, offset))
            }
            floatScratch.flip()
            dspChain.processFloatBuffer(floatScratch, outputPcm16 = outputEncoding == C.ENCODING_PCM_16BIT)
            while (floatScratch.hasRemaining()) writeSample(floatScratch.float)
        } else {
            if (!dspChain.isDirectBypassed && dspChain.outroStatsTap.enabled) {
                val savedLimit = buffer.limit()
                val savedPos = buffer.position()
                buffer.position(stageSourcePosition)
                buffer.limit(stageSourcePosition + frames * inputFrameBytes)
                dspChain.outroStatsTap.observePcmBuffer(buffer, inputEncoding)
                buffer.limit(savedLimit)
                buffer.position(savedPos)
            }
            convertWithoutDsp(buffer, stageSourcePosition + frames * inputFrameBytes)
        }
        staged.flip()
    }

    private var dynamicFloatScratch: ByteBuffer? = null

    private fun ensureFloatScratchCapacity(bytes: Int): ByteBuffer {
        if (bytes <= floatScratch.capacity()) return floatScratch
        val existing = dynamicFloatScratch
        if (existing != null && existing.capacity() >= bytes) return existing
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN).also { dynamicFloatScratch = it }
    }

    private fun ensureStagedCapacity(bytes: Int) {
        if (staged === AudioProcessor.EMPTY_BUFFER || staged.capacity() < bytes) {
            staged = ByteBuffer.allocateDirect(maxOf(bytes, SCRATCH_BYTES)).order(ByteOrder.LITTLE_ENDIAN)
        }
    }

    private fun convertWithoutDsp(buffer: ByteBuffer, end: Int) {
        val wideInput = isWideIntegerPcm(inputEncoding)
        for (offset in stageSourcePosition until end step inputSampleBytes) {
            when {
                inputEncoding == C.ENCODING_PCM_16BIT && outputEncoding == C.ENCODING_PCM_32BIT -> {
                    staged.putInt(buffer.getShort(offset).toInt() shl 16)
                }
                inputEncoding == C.ENCODING_PCM_16BIT && outputEncoding == C.ENCODING_PCM_24BIT -> {
                    val s16 = buffer.getShort(offset).toInt()
                    staged.put(0).put(s16.toByte()).put((s16 ushr 8).toByte())
                }
                wideInput && outputEncoding == C.ENCODING_PCM_32BIT -> staged.putInt(readWideSample(buffer, offset))
                wideInput && outputEncoding == C.ENCODING_PCM_16BIT -> {
                    // Round once in the integer domain, with ties toward +infinity. Float would
                    // lose low PCM32 bits before rounding and could move samples across a tie.
                    val rounded = (readWideSample(buffer, offset).toLong() + 0x8000) shr 16
                    staged.putShort(rounded.coerceAtMost(Short.MAX_VALUE.toLong()).toShort())
                }
                else -> writeSample(readSample(buffer, offset))
            }
        }
    }

    private fun readWideSample(buffer: ByteBuffer, offset: Int): Int =
        if (inputEncoding == C.ENCODING_PCM_24BIT) {
            ((buffer.get(offset).toInt() and 0xff) shl 8) or
                ((buffer.get(offset + 1).toInt() and 0xff) shl 16) or (buffer.get(offset + 2).toInt() shl 24)
        } else {
            buffer.getInt(offset)
        }

    private fun readSample(buffer: ByteBuffer, offset: Int): Float = when (inputEncoding) {
        C.ENCODING_PCM_16BIT -> buffer.getShort(offset) * (1f / 32768f)
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT -> readWideSample(buffer, offset) * (1f / 2147483648f)
        else -> buffer.getFloat(offset)
    }

    private fun writeSample(sample: Float) {
        val value = if (sample.isNaN()) 0f else sample.coerceIn(-1f, 1f)
        when (outputEncoding) {
            C.ENCODING_PCM_16BIT -> staged.putShort(quantize(value, 1L shl 15).toShort())
            C.ENCODING_PCM_24BIT -> {
                val pcm = quantize(value, 1L shl 23)
                staged.put(pcm.toByte()).put((pcm shr 8).toByte()).put((pcm shr 16).toByte())
            }
            C.ENCODING_PCM_32BIT -> staged.putInt(quantize(value, 1L shl 31))
            else -> staged.putFloat(value)
        }
    }

    private fun quantize(sample: Float, scale: Long): Int =
        (sample.toDouble() * scale).roundToLong().coerceIn(-scale, scale - 1).toInt()

    override fun flush() {
        source = null
        staged.limit(0)
        stopped = false
        totalInputFrames = 0L
        totalOutputFrames = 0L
        resampler?.reset()
        super.flush()
    }

    private companion object {
        const val SCRATCH_BYTES = 16 * 1024

        fun allocateScratch(): ByteBuffer = ByteBuffer.allocateDirect(SCRATCH_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    }
}
