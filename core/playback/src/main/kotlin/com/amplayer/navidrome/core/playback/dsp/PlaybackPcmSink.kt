package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import kotlin.math.roundToLong

@UnstableApi
internal class PlaybackPcmSink(
    sink: AudioSink,
    private val outputs: PcmOutputProvider,
    private val onDecodedPcmConfigured: ((AudioSink.AudioSinkConfig) -> Unit)? = null,
) : TerminalPaddingAudioSink(sink) {
    private val period = Timeline.Period()
    private val window = Timeline.Window()
    private var streamOffsetUs = 0L
    private var clipEndUs = C.TIME_UNSET
    private var pcmFrameSize = 0
    private var sampleRate = 0
    private var clippedBuffer: ByteBuffer? = null
    private var unclippedLimit = 0

    // Passthrough and offload would bypass DSP and software gapless trimming.
    override fun getFormatSupport(format: Format): Int =
        if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
        else AudioSink.SINK_FORMAT_UNSUPPORTED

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

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        super.configure(audioSinkConfig)
        onDecodedPcmConfigured?.invoke(audioSinkConfig)
        val config = audioSinkConfig
        val index = config.mediaPeriodId?.let { config.timeline.getIndexOfPeriod(it.periodUid) } ?: C.INDEX_UNSET
        clipEndUs = C.TIME_UNSET
        if (index == C.INDEX_UNSET || config.format.sampleMimeType != MimeTypes.AUDIO_RAW) return
        config.timeline.getPeriod(index, period)
        config.timeline.getWindow(period.windowIndex, window)
        if (window.mediaItem.clippingConfiguration.endPositionUs != C.TIME_END_OF_SOURCE) {
            clipEndUs = period.durationUs
            pcmFrameSize = Util.getPcmFrameSize(config.format.pcmEncoding, config.format.channelCount)
            sampleRate = config.format.sampleRate
        }
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        streamOffsetUs = outputStreamOffsetUs
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        // ClippingMediaSource stops at packet timestamps. Trim a PCM packet that straddles the end
        // before it reaches Media3's frame accounting, gain and encoder-padding processors.
        if (clippedBuffer == null && clipEndUs != C.TIME_UNSET) {
            val remainingUs = clipEndUs - (presentationTimeUs - streamOffsetUs)
            val frames = buffer.remaining() / pcmFrameSize
            if (remainingUs < Util.sampleCountToDurationUs(frames.toLong(), sampleRate)) {
                val keptFrames = (remainingUs.coerceAtLeast(0L) * (sampleRate / 1_000_000.0)).roundToLong().toInt()
                unclippedLimit = buffer.limit()
                clippedBuffer = buffer
                buffer.limit(buffer.position() + keptFrames.coerceIn(0, frames) * pcmFrameSize)
            }
        }
        if (!super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)) return false
        if (buffer === clippedBuffer) {
            buffer.limit(unclippedLimit)
            buffer.position(unclippedLimit)
            clippedBuffer = null
        }
        return true
    }

    override fun flush() {
        super.flush()
        clippedBuffer = null
    }

    override fun reset() {
        super.reset()
        clippedBuffer = null
        clipEndUs = C.TIME_UNSET
    }
}
