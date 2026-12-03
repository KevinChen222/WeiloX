package com.amplayer.navidrome.core.playback.dsp

import android.media.AudioTrack
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/** Media3's Float branch bypasses its custom audio processor chain. Apply the full DSP chain at output. */
@UnstableApi
internal class PcmOutputProvider(
    delegate: AudioOutputProvider,
    private val dspChain: DspProcessorChain,
    private val minBufferSize: (Int, Int, Int) -> Int = AudioTrack::getMinBufferSize,
    private val onOutputCreated: (AudioOutput) -> Unit = {},
) : ForwardingAudioOutputProvider(delegate) {

    constructor(
        delegate: AudioOutputProvider,
        replayGain: ReplayGainAudioProcessor,
        minBufferSize: (Int, Int, Int) -> Int = AudioTrack::getMinBufferSize,
        onOutputCreated: (AudioOutput) -> Unit = {},
    ) : this(delegate, DspProcessorChain(replayGain), minBufferSize, onOutputCreated)

    // Accessed on the playback thread during the sink's synchronous initialization callback.
    private var actualOutputConfig: AudioOutputProvider.OutputConfig? = null

    override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
        val format = formatConfig.format
        if (format.pcmEncoding != C.ENCODING_PCM_FLOAT) return super.getOutputConfig(formatConfig)
        val channelMask = Util.getAudioTrackChannelConfig(format)
        // Sonic is retained for the integer branch. Float needs AudioTrack's speed/pitch support.
        val floatConfig = formatConfig.buildUpon().setEnablePlaybackParameters(true).build()
        if (minBufferSize(format.sampleRate, channelMask, C.ENCODING_PCM_FLOAT) > 0) {
            return super.getOutputConfig(floatConfig)
        }
        val pcm16Config = super.getOutputConfig(
            AudioOutputProvider.FormatConfig.Builder(format.buildUpon().setPcmEncoding(C.ENCODING_PCM_16BIT).build())
                .setAudioAttributes(formatConfig.audioAttributes)
                .setPreferredDevice(formatConfig.preferredDevice)
                .setAudioSessionId(formatConfig.audioSessionId)
                .setVirtualDeviceId(formatConfig.virtualDeviceId)
                .setPreferredBufferSize(formatConfig.preferredBufferSize)
                .setEnablePlaybackParameters(true)
                .build(),
        )
        // Keep Media3's frame accounting and gapless trimming in Float. Only the final write narrows.
        return pcm16Config.buildUpon()
            .setEncoding(C.ENCODING_PCM_FLOAT)
            .setBufferSize(pcm16Config.bufferSize * 2)
            .build()
    }

    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        if (config.encoding != C.ENCODING_PCM_FLOAT) {
            return createDelegate(config)
        }
        val channels = Integer.bitCount(config.channelMask).coerceAtLeast(1)
        dspChain.configureStages(config.sampleRate, channels)

        val output = if (minBufferSize(config.sampleRate, config.channelMask, C.ENCODING_PCM_FLOAT) > 0) {
            try {
                super.getAudioOutput(config)
            } catch (_: AudioOutputProvider.InitializationException) {
                null
            }
        } else {
            null
        }
        if (output != null) {
            actualOutputConfig = config
            onOutputCreated(output)
            return FloatPcmOutput(output, dspChain, outputPcm16 = false, config.channelMask)
        }
        val pcm16Config = config.buildUpon()
            .setEncoding(C.ENCODING_PCM_16BIT)
            .setBufferSize(maxOf(config.bufferSize / 2, minBufferSize(config.sampleRate, config.channelMask, C.ENCODING_PCM_16BIT)))
            .build()
        return FloatPcmOutput(createDelegate(pcm16Config), dspChain, outputPcm16 = true, config.channelMask)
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
}

@UnstableApi
internal class FloatPcmOutput(
    delegate: AudioOutput,
    private val dspChain: DspProcessorChain,
    private val outputPcm16: Boolean,
    channelMask: Int,
) : ForwardingAudioOutput(delegate) {

    constructor(
        delegate: AudioOutput,
        replayGain: ReplayGainAudioProcessor,
        outputPcm16: Boolean,
        channelMask: Int,
    ) : this(delegate, DspProcessorChain(replayGain), outputPcm16, channelMask)

    private val channels = Integer.bitCount(channelMask).coerceAtLeast(1)
    private val floatScratch = ByteBuffer.allocateDirect(16 * 1024).order(ByteOrder.nativeOrder()).apply { limit(0) }
    private val staged = ByteBuffer.allocateDirect(16 * 1024).order(ByteOrder.nativeOrder()).apply { limit(0) }
    private val outputSampleBytes = if (outputPcm16) Short.SIZE_BYTES else Float.SIZE_BYTES

    override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
        while (buffer.hasRemaining()) {
            if (!staged.hasRemaining()) {
                val direct = dspChain.isDirectBypassed
                val gain = dspChain.replayGain.effectiveLinearGain
                val unityGain = abs(gain - 1f) < 1e-5f
                val anyStageActive = !direct && (
                    !unityGain ||
                        dspChain.eqStage.isActive ||
                        dspChain.stereoStage.isActive ||
                        dspChain.limiterStage.isActive ||
                        (outputPcm16 && dspChain.ditherStage.isActive)
                    )

                if ((direct || !anyStageActive) && !outputPcm16) {
                    return super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
                }

                val maxSamplesByStaged = staged.capacity() / outputSampleBytes
                val maxSamplesByFloatScratch = floatScratch.capacity() / Float.SIZE_BYTES
                val samples = minOf(
                    buffer.remaining() / Float.SIZE_BYTES,
                    maxSamplesByStaged,
                    maxSamplesByFloatScratch,
                )
                val frameAlignedSamples = samples - samples % channels
                check(frameAlignedSamples > 0)

                floatScratch.clear()
                var readOffset = buffer.position()
                repeat(frameAlignedSamples) {
                    floatScratch.putFloat(buffer.getFloat(readOffset))
                    readOffset += Float.SIZE_BYTES
                }
                floatScratch.flip()

                if (!direct && anyStageActive) {
                    dspChain.processFloatBuffer(floatScratch, outputPcm16 = outputPcm16)
                }

                staged.clear()
                if (outputPcm16) {
                    var offset = 0
                    val limit = floatScratch.limit()
                    while (offset + Float.SIZE_BYTES <= limit) {
                        val sample = floatScratch.getFloat(offset)
                        val pcm = if (sample.isNaN()) 0 else (sample.coerceIn(-1f, 1f) * 32768f).roundToInt()
                        staged.putShort(pcm.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                        offset += Float.SIZE_BYTES
                    }
                } else {
                    staged.put(floatScratch)
                }
                staged.flip()
            }
            val before = staged.position()
            val complete = super.write(staged, encodedAccessUnitCount, presentationTimeUs)
            val written = staged.position() - before
            buffer.position(buffer.position() + written * Float.SIZE_BYTES / outputSampleBytes)
            if (!complete) return false
        }
        return true
    }

    override fun flush() {
        staged.limit(0)
        floatScratch.limit(0)
        super.flush()
    }
}
