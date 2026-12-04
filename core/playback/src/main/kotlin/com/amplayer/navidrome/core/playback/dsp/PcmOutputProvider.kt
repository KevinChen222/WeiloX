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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

/** Keep Media3's PCM frame accounting independent of the AudioTrack encoding it can open. */
@UnstableApi
internal class PcmOutputProvider(
    delegate: AudioOutputProvider,
    private val dspChain: DspProcessorChain,
    private val minBufferSize: (Int, Int, Int) -> Int = AudioTrack::getMinBufferSize,
    private val onOutputCreated: (AudioOutput) -> Unit = {},
    private val processPcm16: Boolean = true,
) : ForwardingAudioOutputProvider(delegate) {

    constructor(
        delegate: AudioOutputProvider,
        replayGain: ReplayGainAudioProcessor,
        minBufferSize: (Int, Int, Int) -> Int = AudioTrack::getMinBufferSize,
        onOutputCreated: (AudioOutput) -> Unit = {},
    ) : this(delegate, DspProcessorChain(replayGain), minBufferSize, onOutputCreated, processPcm16 = false)

    // Accessed on the playback thread during the sink's synchronous initialization callback.
    private var actualOutputConfig: AudioOutputProvider.OutputConfig? = null

    override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
        val format = formatConfig.format
        val encoding = format.pcmEncoding
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW ||
            (!isHighResolutionOutput(encoding) && encoding != C.ENCODING_PCM_16BIT)
        ) {
            return super.getOutputConfig(formatConfig)
        }
        val channelMask = Util.getAudioTrackChannelConfig(format)
        if (encoding == C.ENCODING_PCM_16BIT) {
            if (minBufferSize(format.sampleRate, channelMask, encoding) <= 0) {
                throw unavailableOutput(format.sampleRate, channelMask, encoding)
            }
            return super.getOutputConfig(formatConfig)
        }
        val sourceBytes = Util.getByteDepth(encoding)
        var failure: AudioOutputProvider.ConfigurationException? = null
        for (candidate in outputEncodings(encoding)) {
            if (minBufferSize(format.sampleRate, channelMask, candidate) <= 0) continue
            val candidateBytes = Util.getByteDepth(candidate)
            val preferredSize = formatConfig.preferredBufferSize
            val request = AudioOutputProvider.FormatConfig.Builder(format.buildUpon().setPcmEncoding(candidate).build())
                .setAudioAttributes(formatConfig.audioAttributes)
                .setPreferredDevice(formatConfig.preferredDevice)
                .setEnableHighResolutionPcmOutput(formatConfig.enableHighResolutionPcmOutput)
                .setEnablePlaybackParameters(true)
                .setEnableOffload(formatConfig.enableOffload)
                .setAudioSessionId(formatConfig.audioSessionId)
                .setVirtualDeviceId(formatConfig.virtualDeviceId)
                .setEnableTunneling(formatConfig.enableTunneling)
                .setPreferredBufferSize(
                    if (preferredSize == C.LENGTH_UNSET) preferredSize else scaleSize(preferredSize, sourceBytes, candidateBytes),
                )
                .build()
            try {
                val actual = super.getOutputConfig(request)
                return actual.buildUpon().setEncoding(encoding)
                    .setBufferSize(scaleSize(actual.bufferSize, Util.getByteDepth(actual.encoding), sourceBytes))
                    .build()
            } catch (error: AudioOutputProvider.ConfigurationException) {
                failure = error
            }
        }
        throw failure ?: unavailableOutput(format.sampleRate, channelMask, encoding)
    }

    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val encoding = config.encoding
        if (!isHighResolutionOutput(encoding)) {
            if (encoding == C.ENCODING_PCM_16BIT && minBufferSize(config.sampleRate, config.channelMask, encoding) <= 0) {
                throw AudioOutputProvider.InitializationException(unavailableOutput(config.sampleRate, config.channelMask, encoding))
            }
            val output = createDelegate(config)
            return if (encoding == C.ENCODING_PCM_16BIT && processPcm16) {
                configureStages(config)
                PcmDspOutput(output, dspChain, encoding, encoding, config.channelMask)
            } else {
                output
            }
        }

        val sourceBytes = Util.getByteDepth(encoding)
        val channels = Integer.bitCount(config.channelMask).coerceAtLeast(1)
        var failure: AudioOutputProvider.InitializationException? = null
        for (candidate in outputEncodings(encoding)) {
            val minimum = minBufferSize(config.sampleRate, config.channelMask, candidate)
            if (minimum <= 0) continue
            val candidateBytes = Util.getByteDepth(candidate)
            val frameBytes = candidateBytes * channels
            val bufferSize = maxOf(scaleSize(config.bufferSize, sourceBytes, candidateBytes), minimum)
            val actual = config.buildUpon().setEncoding(candidate)
                .setBufferSize((bufferSize + frameBytes - 1) / frameBytes * frameBytes).build()
            val output = try {
                createDelegate(actual)
            } catch (error: AudioOutputProvider.InitializationException) {
                failure = error
                continue
            }
            configureStages(config)
            return if (encoding == C.ENCODING_PCM_FLOAT) {
                FloatPcmOutput(output, dspChain, candidate == C.ENCODING_PCM_16BIT, config.channelMask)
            } else {
                PcmDspOutput(output, dspChain, encoding, candidate, config.channelMask)
            }
        }
        throw failure ?: AudioOutputProvider.InitializationException(unavailableOutput(config.sampleRate, config.channelMask, encoding))
    }

    fun supportsNativeInteger(format: Format): Boolean = isWideIntegerPcm(format.pcmEncoding) &&
        format.sampleRate > 0 && format.channelCount > 0 &&
        minBufferSize(format.sampleRate, Util.getAudioTrackChannelConfig(format), format.pcmEncoding) > 0

    private fun unavailableOutput(sampleRate: Int, channelMask: Int, encoding: Int) =
        AudioOutputProvider.ConfigurationException("No PCM output at $sampleRate Hz (mask=$channelMask, encoding=$encoding)")

    private fun configureStages(config: AudioOutputProvider.OutputConfig) {
        dspChain.configureStages(config.sampleRate, Integer.bitCount(config.channelMask).coerceAtLeast(1))
    }

    private fun createDelegate(config: AudioOutputProvider.OutputConfig): AudioOutput =
        super.getAudioOutput(config).also { output ->
            actualOutputConfig = config
            onOutputCreated(output)
        }

    fun actualTrackConfig(config: AudioTrackConfig): AudioTrackConfig {
        val actual = actualOutputConfig ?: return config
        if (actual.encoding == config.encoding && actual.bufferSize == config.bufferSize) return config
        return AudioTrackConfig(
            actual.encoding, config.sampleRate, config.channelConfig, config.tunneling, config.offload, actual.bufferSize,
        )
    }

    private fun isHighResolutionOutput(encoding: Int): Boolean = encoding == C.ENCODING_PCM_FLOAT || isWideIntegerPcm(encoding)

    private fun outputEncodings(encoding: Int): IntArray = when (encoding) {
        C.ENCODING_PCM_FLOAT -> intArrayOf(encoding, C.ENCODING_PCM_16BIT)
        C.ENCODING_PCM_24BIT -> intArrayOf(encoding, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)
        else -> intArrayOf(encoding, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)
    }

    private fun scaleSize(size: Int, sourceBytes: Int, targetBytes: Int): Int = (size.toLong() * targetBytes / sourceBytes).toInt()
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
) : ForwardingAudioOutput(delegate) {
    private val channels = Integer.bitCount(channelMask).coerceAtLeast(1)
    private val inputSampleBytes = Util.getByteDepth(inputEncoding)
    private val inputFrameBytes = channels * inputSampleBytes
    private val outputFrameBytes = channels * Util.getByteDepth(outputEncoding)
    private val floatScratch by lazy(LazyThreadSafetyMode.NONE) { allocateScratch() }
    private var staged = AudioProcessor.EMPTY_BUFFER
    private var source: ByteBuffer? = null
    private var rawWrite = false
    private var stageSourcePosition = 0
    private var presentationTimeUs = 0L
    private var accessUnitCount = 0

    override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
        if (source == null) {
            source = buffer
            rawWrite = false
            this.presentationTimeUs = presentationTimeUs
            accessUnitCount = encodedAccessUnitCount
        }
        check(source === buffer)
        while (rawWrite || staged.hasRemaining() || buffer.hasRemaining()) {
            if (!staged.hasRemaining()) {
                val process = !rawWrite && shouldProcess()
                if (inputEncoding == outputEncoding && !process) {
                    // Keep forwarding the same buffer on retries, even after a partial frame.
                    rawWrite = true
                    val complete = super.write(buffer, accessUnitCount, this.presentationTimeUs)
                    if (complete) source = null
                    return complete
                }
                stage(buffer, process)
            }
            val complete = try {
                super.write(staged, accessUnitCount, this.presentationTimeUs)
            } finally {
                // Advance by whole source frames corresponding to cumulative output bytes.
                // A delegate can short-write anywhere, including in the middle of a PCM24 sample.
                buffer.position(stageSourcePosition + staged.position() / outputFrameBytes * inputFrameBytes)
            }
            if (!complete) return false
            check(!staged.hasRemaining())
        }
        source = null
        return true
    }

    private fun shouldProcess(): Boolean = !dspChain.isDirectBypassed && (
        !isUnity(dspChain.replayGain.effectiveLinearGain) || dspChain.eqStage.isActive ||
            dspChain.stereoStage.isActive || dspChain.limiterStage.isActive ||
            (inputEncoding != outputEncoding && outputEncoding == C.ENCODING_PCM_16BIT && dspChain.ditherStage.isActive)
        )

    private fun stage(buffer: ByteBuffer, process: Boolean) {
        val frames = minOf(buffer.remaining() / inputFrameBytes, SCRATCH_BYTES / (channels * Float.SIZE_BYTES))
        check(frames > 0 && buffer.remaining() % inputFrameBytes == 0)
        stageSourcePosition = buffer.position()
        if (staged === AudioProcessor.EMPTY_BUFFER) staged = allocateScratch()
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
            convertWithoutDsp(buffer, stageSourcePosition + frames * inputFrameBytes)
        }
        staged.flip()
    }

    private fun convertWithoutDsp(buffer: ByteBuffer, end: Int) {
        val wideInput = isWideIntegerPcm(inputEncoding)
        for (offset in stageSourcePosition until end step inputSampleBytes) {
            when {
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
        super.flush()
    }

    private companion object {
        const val SCRATCH_BYTES = 16 * 1024

        fun allocateScratch(): ByteBuffer = ByteBuffer.allocateDirect(SCRATCH_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    }
}
