package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig
import androidx.media3.exoplayer.audio.AudioSink.ConfigurationException
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/** Supplies the terminal drain signal missing from Media3 1.11.1's PCM trimming pipeline. */
@UnstableApi
internal open class TerminalPaddingAudioSink(delegate: AudioSink) : ForwardingAudioSink(delegate) {
    private var paddedConfig: AudioSinkConfig? = null
    private var hasHandledPcm = false

    override fun configure(audioSinkConfig: AudioSinkConfig) {
        super.configure(audioSinkConfig)
        paddedConfig = audioSinkConfig.takeIf {
            it.format.sampleMimeType == MimeTypes.AUDIO_RAW && it.format.encoderPadding > 0
        }
        hasHandledPcm = false
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val hasPcm = paddedConfig != null && buffer.hasRemaining()
        return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount).also { handled ->
            if (handled && hasPcm) hasHandledPcm = true
        }
    }

    @Suppress("DEPRECATION")
    override fun playToEndOfStream() {
        val config = paddedConfig
        if (config != null && hasHandledPcm && !isEnded) {
            hasHandledPcm = false
            // With an active output, configure stages the next configuration. It also arms
            // TrimmingAudioProcessor to discard the current stream's tail on its next drain.
            // A subsequent seek can activate the staged config. The original delay was consumed
            // already, so only the padding carries over until the renderer sends a real config.
            val resumeFormat = config.format.buildUpon().setEncoderDelay(0).build()
            val resumeConfig = AudioSinkConfig.Builder(resumeFormat)
                .setPreferredBufferSizeOverride(config.preferredBufferSizeOverride)
                .setOutputChannelMapping(config.outputChannelMapping)
                .setTimeline(config.timeline)
                .setMediaPeriodId(config.mediaPeriodId)
                .build()
            try {
                super.configure(resumeConfig)
            } catch (error: ConfigurationException) {
                Log.w("TerminalPaddingAudioSink", "Could not arm PCM end trimming", error)
            }
        }
        super.playToEndOfStream()
    }

    override fun flush() {
        hasHandledPcm = false
        super.flush()
    }

    override fun reset() {
        paddedConfig = null
        hasHandledPcm = false
        super.reset()
    }
}
