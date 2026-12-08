package com.amplayer.navidrome.core.playback

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelectorResult
import androidx.media3.exoplayer.upstream.BandwidthMeter
import com.amplayer.navidrome.core.model.AudioDeviceCategory

/** Lets normal mapping select FFmpeg for the retry period while preserving renderer indices. */
@UnstableApi
internal class AudioDecoderRetryTrackSelector(
    context: Context,
    private val retry: AudioDecoderRetryState,
    private val directPlayback: () -> Boolean,
    private val preferFfmpegForLossless: () -> Boolean = {
        PlaybackOutputRoutes.activeCategory.value == AudioDeviceCategory.USB_DAC
    },
) : TrackSelector() {
    private val delegate = DefaultTrackSelector(context)
    private val period = Timeline.Period()
    private val window = Timeline.Window()

    override fun selectTracks(
        rendererCapabilities: Array<RendererCapabilities>,
        trackGroups: TrackGroupArray,
        mediaPeriodId: MediaPeriodId,
        timeline: Timeline,
    ): TrackSelectorResult {
        val periodIndex = timeline.getIndexOfPeriod(mediaPeriodId.periodUid)
        val failedFormat = if (periodIndex != C.INDEX_UNSET && !mediaPeriodId.isAd) {
            val windowIndex = timeline.getPeriod(periodIndex, period).windowIndex
            retry.formatFor(timeline.getWindow(windowIndex, window).mediaItem.mediaId)
        } else {
            null
        }
        val capabilities = if (failedFormat != null) {
            ffmpegRetryCapabilities(rendererCapabilities, failedFormat)
        } else if (directPlayback() || preferFfmpegForLossless()) {
            directLosslessCapabilities(rendererCapabilities)
        } else {
            rendererCapabilities
        }
        return delegate.selectTracks(capabilities, trackGroups, mediaPeriodId, timeline)
    }

    override fun init(listener: InvalidationListener, bandwidthMeter: BandwidthMeter) {
        super.init(listener, bandwidthMeter)
        delegate.init(listener, bandwidthMeter)
    }

    override fun release() {
        delegate.release()
        super.release()
    }

    override fun onSelectionActivated(info: Any?) = delegate.onSelectionActivated(info)
    override fun onParametersActivated(parameters: TrackSelectionParameters?) = delegate.onParametersActivated(parameters)
    override fun getParameters(): TrackSelectionParameters = delegate.parameters
    override fun setParameters(parameters: TrackSelectionParameters) = delegate.setParameters(parameters)
    override fun isSetParametersSupported(): Boolean = delegate.isSetParametersSupported
    override fun setAudioAttributes(audioAttributes: AudioAttributes) = delegate.setAudioAttributes(audioAttributes)
    override fun getRendererCapabilitiesListener(): RendererCapabilities.Listener? = delegate.rendererCapabilitiesListener
}

/**
 * In Direct or USB DAC playback, prefer bundled FFmpeg for integer lossless formats whose bit depth
 * is known from headers (16/20/24/32-bit FLAC/ALAC/APE/WavPack). This avoids OEM MediaCodec
 * Float32 round-trips and silent 24->16-bit truncation while keeping platform decoders for formats
 * without declared integer depth.
 */
@UnstableApi
internal fun directLosslessCapabilities(capabilities: Array<RendererCapabilities>): Array<RendererCapabilities> {
    val ffmpeg = capabilities.firstOrNull { it.name == FFMPEG_AUDIO_RENDERER } ?: return capabilities
    return Array(capabilities.size) { index ->
        val renderer = capabilities[index]
        if (renderer.name != MEDIA_CODEC_AUDIO_RENDERER) renderer else object : RendererCapabilities by renderer {
            override fun supportsFormat(format: Format): Int =
                if (format.cryptoType == C.CRYPTO_TYPE_NONE && FfmpegLibrary.getSourceBitDepth(format) > 0 &&
                    RendererCapabilities.getFormatSupport(ffmpeg.supportsFormat(format)) == C.FORMAT_HANDLED
                ) RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE) else renderer.supportsFormat(format)
        }
    }
}

@UnstableApi
internal fun ffmpegRetryCapabilities(
    capabilities: Array<RendererCapabilities>,
    failedFormat: Format,
): Array<RendererCapabilities> {
    val ffmpeg = capabilities.firstOrNull { it.name == FFMPEG_AUDIO_RENDERER } ?: return capabilities
    if (RendererCapabilities.getFormatSupport(ffmpeg.supportsFormat(failedFormat)) != C.FORMAT_HANDLED) {
        return capabilities
    }
    return Array(capabilities.size) { index ->
        val capability = capabilities[index]
        if (capability.name == MEDIA_CODEC_AUDIO_RENDERER) {
            object : RendererCapabilities by capability {
                override fun supportsFormat(format: Format): Int = RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
            }
        } else {
            capability
        }
    }
}
