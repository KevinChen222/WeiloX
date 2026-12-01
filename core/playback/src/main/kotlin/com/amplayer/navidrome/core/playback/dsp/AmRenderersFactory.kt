package com.amplayer.navidrome.core.playback.dsp

import android.content.Context
import android.os.Handler
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * [DefaultRenderersFactory] subclass injecting [ReplayGainAudioProcessor] into the
 * Media3 [DefaultAudioSink] DSP chain (M2.7).
 */
@UnstableApi
internal class AmRenderersFactory(
    context: Context,
    private val replayGainAudioProcessor: ReplayGainAudioProcessor,
) : DefaultRenderersFactory(context) {

    init {
        // Try other MediaCodec decoders if the first decoder fails to initialize.
        setEnableDecoderFallback(true)
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        super.buildAudioRenderers(
            context, EXTENSION_RENDERER_MODE_OFF, mediaCodecSelector, enableDecoderFallback,
            audioSink, eventHandler, eventListener, out,
        )
        // Selection prefers the first renderer that fully handles a format. Both use the DSP sink.
        try {
            if (FfmpegLibrary.isAvailable()) {
                out.add(FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
            } else {
                Log.w("AmRenderersFactory", "FFmpeg audio decoder unavailable on this device")
            }
        } catch (error: LinkageError) {
            Log.w("AmRenderersFactory", "Could not link FFmpeg audio decoder", error)
        }
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioProcessors(arrayOf(replayGainAudioProcessor))
        .build()
}
