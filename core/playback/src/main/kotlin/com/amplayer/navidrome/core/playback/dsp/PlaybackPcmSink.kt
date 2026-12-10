package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.playback.DsdDeliveryObservation
import com.google.common.primitives.ImmutableIntArray
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

@UnstableApi
internal class PlaybackPcmSink(
    sink: AudioSink,
    private val outputs: PcmOutputProvider,
    private val onDecodedPcmConfigured: ((AudioSink.AudioSinkConfig) -> Unit)? = null,
    private val pcmChain: WideIntegerPcmChain,
    private val onOutputStreamOffsetChanged: (Long) -> Unit = {},
) : TerminalPaddingAudioSink(sink) {
    private val period = Timeline.Period()
    private val window = Timeline.Window()
    private var streamOffsetUs = 0L
    private var clipEndUs = C.TIME_UNSET
    private var pcmFrameSize = 0
    private var inputFormat: Format? = null
    private var sampleRate = 0
    private var inputBuffer: ByteBuffer? = null
    private var inputLimit = 0
    private var carrierInputEncoding = C.ENCODING_INVALID
    private var carrierBuffer: ByteBuffer? = null
    private var scratch = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)
    private var deferredConfig: AudioSink.AudioSinkConfig? = null

    // Passthrough and offload would bypass DSP and software gapless trimming.
    override fun getFormatSupport(format: Format): Int {
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW) return AudioSink.SINK_FORMAT_UNSUPPORTED
        if (usesWideCarrier(format) && outputs.supportsNativeInteger(format)) {
            return AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        }
        return super.getFormatSupport(format)
    }

    // Media3 drops explicit masks when a processor changes channel count. Preserve the
    // stock pipeline for layouts whose explicit mask differs from the default layout.
    private fun usesWideCarrier(format: Format): Boolean =
        format.sampleMimeType == MimeTypes.AUDIO_RAW && format.channelCount > 0 &&
            nativePcmEncoding(format.pcmEncoding) != C.ENCODING_INVALID &&
            (format.channelMask == Format.NO_VALUE || format.channelMask == Util.getAudioTrackChannelConfig(format.channelCount))

    override fun supportsFormat(format: Format): Boolean =
        getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport = AudioOffloadSupport.DEFAULT_UNSUPPORTED

    override fun setListener(listener: AudioSink.Listener) {
        super.setListener(object : AudioSink.Listener by listener {
            override fun onAudioTrackInitialized(audioTrackConfig: AudioSink.AudioTrackConfig) {
                listener.onAudioTrackInitialized(outputs.actualTrackConfig(audioTrackConfig))
            }
        })
    }

    @Suppress("DEPRECATION")
    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        if (inputBuffer != null) {
            deferredConfig = audioSinkConfig
            return
        }
        deferredConfig = null
        val format = audioSinkConfig.format
        val dsdObs = format.customData as? DsdDeliveryObservation
        outputs.setCurrentStreamDop(
            isDop = dsdObs?.mode == DsdDeliveryMode.DOP,
            dsdSampleRateHz = dsdObs?.sourceSampleRateHz,
        )
        val wide = usesWideCarrier(format)
        val channelMapping = audioSinkConfig.outputChannelMapping
        // An even number of packed PCM24 samples fills whole PCM16 slots. With no remapping,
        // Media3 can trim those original bytes as-is using the same frame size.
        val packed24 = wide && format.pcmEncoding == C.ENCODING_PCM_24BIT && format.channelCount % 2 == 0 &&
            (channelMapping == null || channelMapping.length() == format.channelCount &&
                (0 until channelMapping.length()).all { channelMapping[it] == it })
        val previousEncoding = pcmChain.configuringEncoding
        val previousPacked24 = pcmChain.configuringPacked24
        pcmChain.configuringEncoding = if (wide) nativePcmEncoding(format.pcmEncoding) else C.ENCODING_INVALID
        pcmChain.configuringPacked24 = packed24
        try {
            val carrier = if (wide) {
                val channelMap = if (packed24) null else channelMapping?.let { mapping ->
                    ImmutableIntArray.copyOf(IntArray(mapping.length() * 2) { slot -> mapping[slot / 2] * 2 + slot % 2 })
                }
                val carrierChannels = if (packed24) format.channelCount * 3 / 2 else format.channelCount * 2
                AudioSink.AudioSinkConfig.Builder(
                    format.buildUpon().setPcmEncoding(C.ENCODING_PCM_16BIT)
                        .setChannelCount(carrierChannels).setChannelMask(Format.NO_VALUE).build(),
                ).setOutputChannelMapping(channelMap)
                    .setPreferredBufferSizeOverride(audioSinkConfig.preferredBufferSizeOverride)
                    .setTimeline(audioSinkConfig.timeline)
                    .setMediaPeriodId(audioSinkConfig.mediaPeriodId)
                    .build()
            } else {
                audioSinkConfig
            }
            super.configure(carrier)
        } catch (error: AudioSink.ConfigurationException) {
            pcmChain.configuringEncoding = previousEncoding
            pcmChain.configuringPacked24 = previousPacked24
            throw error
        }
        carrierInputEncoding = if (wide && !packed24) format.pcmEncoding else C.ENCODING_INVALID
        onDecodedPcmConfigured?.invoke(audioSinkConfig)
        val config = audioSinkConfig
        inputFormat = format.takeIf { it.sampleMimeType == MimeTypes.AUDIO_RAW }
        pcmFrameSize = inputFormat?.let { Util.getPcmFrameSize(it.pcmEncoding, it.channelCount) } ?: 0
        val index = config.mediaPeriodId?.let { config.timeline.getIndexOfPeriod(it.periodUid) } ?: C.INDEX_UNSET
        clipEndUs = C.TIME_UNSET
        if (index == C.INDEX_UNSET || config.format.sampleMimeType != MimeTypes.AUDIO_RAW) return
        config.timeline.getPeriod(index, period)
        config.timeline.getWindow(period.windowIndex, window)
        if (window.mediaItem.clippingConfiguration.endPositionUs != C.TIME_END_OF_SOURCE) {
            clipEndUs = period.durationUs
            sampleRate = config.format.sampleRate
        }
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        streamOffsetUs = outputStreamOffsetUs
        onOutputStreamOffsetChanged(outputStreamOffsetUs)
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (inputBuffer == null) {
            applyDeferredConfig()
            val format = inputFormat
            if (format != null && pcmFrameSize > 0 && buffer.remaining() % pcmFrameSize != 0) {
                throw AudioSink.WriteException(android.media.AudioTrack.ERROR_BAD_VALUE, format, false)
            }
            inputBuffer = buffer
            inputLimit = buffer.limit()
            // ClippingMediaSource stops at packet timestamps. Trim a straddling packet
            // in the original format before frame accounting and encoder-padding trimming.
            if (clipEndUs != C.TIME_UNSET) {
                val remainingUs = clipEndUs - (presentationTimeUs - streamOffsetUs)
                val frames = buffer.remaining() / pcmFrameSize
                val durationUs = Util.sampleCountToDurationUs(frames.toLong(), sampleRate)
                if (remainingUs < durationUs) {
                    val keptFrames = (remainingUs.coerceAtLeast(0L) * (sampleRate / 1_000_000.0)).roundToLong()
                    buffer.limit(buffer.position() + keptFrames.coerceIn(0L, frames.toLong()).toInt() * pcmFrameSize)
                }
            }
            if (carrierInputEncoding != C.ENCODING_INVALID && carrierInputEncoding != C.ENCODING_PCM_32BIT) {
                carrierBuffer = packWideInput(buffer, carrierInputEncoding)
            }
        }
        check(buffer === inputBuffer)
        if (!super.handleBuffer(carrierBuffer ?: buffer, presentationTimeUs, encodedAccessUnitCount)) return false
        finishInput(consumed = true)
        return true
    }

    private fun packWideInput(buffer: ByteBuffer, encoding: Int): ByteBuffer {
        val sampleBytes = Util.getByteDepth(encoding)
        val carrierBytes = buffer.remaining() / sampleBytes * Int.SIZE_BYTES
        if (scratch.capacity() < carrierBytes) {
            scratch = ByteBuffer.allocateDirect(carrierBytes).order(ByteOrder.LITTLE_ENDIAN)
        }
        scratch.clear()
        for (offset in buffer.position() until buffer.limit() step sampleBytes) {
            when (encoding) {
                C.ENCODING_PCM_24BIT -> scratch.put(buffer.get(offset)).put(buffer.get(offset + 1)).put(buffer.get(offset + 2)).put(0)
                C.ENCODING_PCM_24BIT_BIG_ENDIAN -> scratch.put(buffer.get(offset + 2)).put(buffer.get(offset + 1)).put(buffer.get(offset)).put(0)
                C.ENCODING_PCM_32BIT_BIG_ENDIAN -> scratch.putInt(Integer.reverseBytes(buffer.getInt(offset)))
            }
        }
        scratch.flip()
        return scratch
    }

    private fun applyDeferredConfig() {
        val config = deferredConfig ?: return
        deferredConfig = null
        configure(config)
    }

    private fun finishInput(consumed: Boolean) {
        inputBuffer?.let {
            it.limit(inputLimit)
            if (consumed) it.position(inputLimit)
        }
        inputBuffer = null
        carrierBuffer = null
    }

    override fun flush() {
        super.flush()
        finishInput(consumed = false)
        applyDeferredConfig()
    }

    override fun reset() {
        deferredConfig = null
        outputs.setCurrentStreamDop(isDop = false, dsdSampleRateHz = null)
        super.reset()
        finishInput(consumed = false)
        pcmChain.configuringEncoding = C.ENCODING_INVALID
        pcmChain.configuringPacked24 = false
        carrierInputEncoding = C.ENCODING_INVALID
        inputFormat = null
        clipEndUs = C.TIME_UNSET
    }
}
