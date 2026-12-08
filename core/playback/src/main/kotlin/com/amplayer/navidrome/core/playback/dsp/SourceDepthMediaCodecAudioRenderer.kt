package com.amplayer.navidrome.core.playback.dsp

import android.content.Context
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import java.io.IOException

@UnstableApi
internal class SourceDepthMediaCodecAudioRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    mediaCodecSelector: MediaCodecSelector,
    enableDecoderFallback: Boolean,
    eventHandler: Handler,
    eventListener: AudioRendererEventListener,
    private val sink: AudioSink,
    private val ffmpeg: FfmpegAudioRenderer?,
    private val pcm24Sink: CodecPcm24AudioSink = CodecPcm24AudioSink(sink),
) : MediaCodecAudioRenderer(
    context, sourceDepthCodecAdapterFactory(codecAdapterFactory, sink), mediaCodecSelector,
    enableDecoderFallback, eventHandler, eventListener, pcm24Sink,
) {
    override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
        val sourceBits = FfmpegLibrary.getSourceBitDepth(format)
        pcm24Sink.sourceBitDepth = sourceBits
        val actualOutputEncoding = when {
            mediaFormat != null && mediaFormat.containsKey(MediaFormat.KEY_PCM_ENCODING) ->
                mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            mediaFormat != null -> C.ENCODING_PCM_16BIT
            else -> format.pcmEncoding
        }
        if (shouldRejectTruncatedPlatformOutput(
                sourceBitDepth = sourceBits,
                outputPcmEncoding = actualOutputEncoding,
                cryptoType = format.cryptoType,
                drmInitDataPresent = format.drmInitData != null,
                supportsHighPrecisionSink = {
                    sink.decodedPcmSupport(format, C.ENCODING_PCM_24BIT) != AudioSink.SINK_FORMAT_UNSUPPORTED ||
                        sink.decodedPcmSupport(format, C.ENCODING_PCM_32BIT) != AudioSink.SINK_FORMAT_UNSUPPORTED ||
                        sink.decodedPcmSupport(format, C.ENCODING_PCM_FLOAT) != AudioSink.SINK_FORMAT_UNSUPPORTED
                },
                ffmpegSupport = { ffmpeg?.supportsFormat(format) },
            )
        ) {
            throw createRendererException(
                IllegalStateException("Platform decoder silently truncated $sourceBits-bit lossless audio to 16-bit PCM"),
                format,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
            )
        }
        super.onOutputFormatChanged(format, mediaFormat)
    }

    override fun supportsFormat(mediaCodecSelector: MediaCodecSelector, format: Format): Int =
        preferFullWidthFfmpeg(
            format, super.supportsFormat(mediaCodecSelector, format),
            supportsPcm32 = { sink.decodedPcmSupport(format, C.ENCODING_PCM_32BIT) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY },
            ffmpegSupport = { ffmpeg?.supportsFormat(format) },
        )
}

@UnstableApi
internal fun shouldRejectTruncatedPlatformOutput(
    sourceBitDepth: Int,
    outputPcmEncoding: Int,
    cryptoType: Int,
    drmInitDataPresent: Boolean,
    supportsHighPrecisionSink: () -> Boolean,
    ffmpegSupport: () -> Int?,
): Boolean {
    if (sourceBitDepth <= 16 || outputPcmEncoding != C.ENCODING_PCM_16BIT ||
        cryptoType != C.CRYPTO_TYPE_NONE || drmInitDataPresent || !supportsHighPrecisionSink()
    ) return false
    val softwareSupport = try {
        ffmpegSupport()
    } catch (_: LinkageError) {
        null
    }
    return softwareSupport != null && RendererCapabilities.getFormatSupport(softwareSupport) == C.FORMAT_HANDLED
}

@UnstableApi
internal fun preferFullWidthFfmpeg(
    format: Format,
    platformSupport: Int,
    supportsPcm32: () -> Boolean,
    ffmpegSupport: () -> Int?,
): Int {
    if (RendererCapabilities.getFormatSupport(platformSupport) != C.FORMAT_HANDLED ||
        format.cryptoType != C.CRYPTO_TYPE_NONE || format.drmInitData != null ||
        FfmpegLibrary.getSourceBitDepth(format) <= 24 || !supportsPcm32()
    ) return platformSupport

    val softwareSupport = try {
        ffmpegSupport()
    } catch (_: LinkageError) {
        null
    }
    // Mapping selects the fully supported renderer. The MediaCodec renderer stays in the list.
    return if (softwareSupport != null && RendererCapabilities.getFormatSupport(softwareSupport) == C.FORMAT_HANDLED) {
        RendererCapabilities.create(C.FORMAT_EXCEEDS_CAPABILITIES)
    } else {
        platformSupport
    }
}

@UnstableApi
internal fun preferredCodecPcmEncoding(
    format: Format,
    codecName: String,
    sdkInt: Int,
    pcmSupport: (Int) -> Int,
): Int? {
    val bits = FfmpegLibrary.getSourceBitDepth(format)
    if (bits in 1..16) return C.ENCODING_PCM_16BIT
    if (bits in 17..24) {
        val packedSupport = pcmSupport(C.ENCODING_PCM_24BIT)
        if (sdkInt >= 31 && packedSupport == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY && !isPlatformFlac(codecName)) {
            return C.ENCODING_PCM_24BIT
        }
        // The AOSP FLAC decoder only advertises PCM16 and float. Every 24-bit PCM value fits in float.
        if (packedSupport != AudioSink.SINK_FORMAT_UNSUPPORTED) return C.ENCODING_PCM_FLOAT
    }
    if (bits > 24 && sdkInt >= 31 && !isPlatformFlac(codecName) &&
        pcmSupport(C.ENCODING_PCM_32BIT) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
    ) return C.ENCODING_PCM_32BIT
    return null
}

private fun isPlatformFlac(codecName: String): Boolean = codecName == "c2.android.flac.decoder" ||
    codecName == "c2.google.flac.decoder" || codecName == "OMX.google.flac.decoder"

@UnstableApi
private fun AudioSink.decodedPcmSupport(format: Format, encoding: Int): Int = getFormatSupport(
    Util.getPcmFormat(encoding, format.channelCount, format.sampleRate),
)

/** Keep Media3's full configuration and retry its original PCM request if the codec rejects ours. */
@UnstableApi
private fun sourceDepthCodecAdapterFactory(delegate: MediaCodecAdapter.Factory, sink: AudioSink) =
    MediaCodecAdapter.Factory { configuration ->
        val format = configuration.format
        val encoding = preferredCodecPcmEncoding(
            format, configuration.codecInfo.name, Build.VERSION.SDK_INT,
            pcmSupport = { sink.decodedPcmSupport(format, it) },
        ) ?: return@Factory delegate.createAdapter(configuration)
        val mediaFormat = configuration.mediaFormat
        val original = mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING, C.ENCODING_INVALID)
        if (encoding == original) return@Factory delegate.createAdapter(configuration)

        mediaFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, encoding)
        val failure = try {
            return@Factory delegate.createAdapter(configuration)
        } catch (error: IOException) {
            error
        } catch (error: IllegalArgumentException) {
            error
        } catch (error: IllegalStateException) {
            error
        }
        if (original == C.ENCODING_INVALID) mediaFormat.removeKey(MediaFormat.KEY_PCM_ENCODING)
        else mediaFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, original)
        try {
            delegate.createAdapter(configuration)
        } catch (error: Exception) {
            if (error !== failure) error.addSuppressed(failure)
            throw error
        }
    }
