package com.amplayer.navidrome.core.playback.dsp

import android.content.Context
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.playback.PlaybackOutputDeviceCapabilities
import com.amplayer.navidrome.core.playback.PlaybackOutputRoutes

/**
 * Shared decoded PCM path, independent of the media source or decoder used by each player.
 */
@UnstableApi
internal class AmRenderersFactory(
    context: Context,
    private val dspChain: DspProcessorChain,
    private val onOutputCreated: (AudioOutput) -> Unit = {},
    private val onDecodedPcmConfigured: ((AudioSink.AudioSinkConfig) -> Unit)? = null,
    private val createAudioOutputProvider: (Context) -> AudioOutputProvider = {
        AudioTrackAudioOutputProvider.Builder(it)
            .setMaxPlaybackSpeed(PlaybackSpeedConfig.MAX_SPEED)
            .build()
    },
    private val onOutputStreamOffsetChanged: (Long) -> Unit = {},
) : DefaultRenderersFactory(context) {

    constructor(
        context: Context,
        replayGainAudioProcessor: ReplayGainAudioProcessor,
        onOutputCreated: (AudioOutput) -> Unit = {},
        onDecodedPcmConfigured: ((AudioSink.AudioSinkConfig) -> Unit)? = null,
        createAudioOutputProvider: (Context) -> AudioOutputProvider = {
            AudioTrackAudioOutputProvider.Builder(it)
                .setMaxPlaybackSpeed(PlaybackSpeedConfig.MAX_SPEED)
                .build()
        },
        onOutputStreamOffsetChanged: (Long) -> Unit = {},
    ) : this(
        context = context,
        dspChain = DspProcessorChain(replayGainAudioProcessor),
        onOutputCreated = onOutputCreated,
        onDecodedPcmConfigured = onDecodedPcmConfigured,
        createAudioOutputProvider = createAudioOutputProvider,
        onOutputStreamOffsetChanged = onOutputStreamOffsetChanged,
    )

    init {
        // Try other MediaCodec decoders if the first decoder fails to initialize.
        setEnableDecoderFallback(true)
        setEnableAudioFloatOutput(true)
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
        val ffmpeg = try {
            if (FfmpegLibrary.isAvailable()) {
                FfmpegAudioRenderer(eventHandler, eventListener, audioSink) {
                    shouldPreferPcm32ForUsbDac(PlaybackOutputRoutes.currentTargetCapabilities())
                }
            } else {
                Log.w("AmRenderersFactory", "FFmpeg audio decoder unavailable on this device")
                null
            }
        } catch (error: LinkageError) {
            Log.w("AmRenderersFactory", "Could not link FFmpeg audio decoder", error)
            null
        }
        out.add(
            SourceDepthMediaCodecAudioRenderer(
                context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback,
                eventHandler, eventListener, audioSink, ffmpeg,
            ),
        )
        ffmpeg?.let(out::add)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink {
        val pcmChain = WideIntegerPcmChain()
        val outputProvider = PcmOutputProvider(
            delegate = createAudioOutputProvider(context),
            dspChain = dspChain,
            onOutputCreated = onOutputCreated,
            processPcm16 = true,
            capabilitiesProvider = PlaybackOutputRoutes::currentTargetCapabilities,
            dopWriteAllowed = PlaybackOutputRoutes::isDopAllowedNow,
            onDopSinkInvalidated = PlaybackOutputRoutes::notifyDopInvalidatedMidStream,
        )
        val sink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
            .setAudioProcessorChain(pcmChain)
            .setAudioOutputProvider(outputProvider)
            .build()
        return PlaybackPcmSink(sink, outputProvider, onDecodedPcmConfigured, pcmChain, onOutputStreamOffsetChanged)
    }
}

internal fun shouldPreferPcm32ForUsbDac(capabilities: PlaybackOutputDeviceCapabilities?): Boolean {
    if (capabilities == null || capabilities.category != AudioDeviceCategory.USB_DAC) return false
    val hasBitPerfect32 = capabilities.bitPerfectFormats.any { it.pcmEncoding == C.ENCODING_PCM_32BIT }
    val hasBitPerfect24 = capabilities.bitPerfectFormats.any { it.pcmEncoding == C.ENCODING_PCM_24BIT }
    if (hasBitPerfect32 && !hasBitPerfect24) return true
    return C.ENCODING_PCM_32BIT in capabilities.supportedPcmEncodings &&
        C.ENCODING_PCM_24BIT !in capabilities.supportedPcmEncodings
}
