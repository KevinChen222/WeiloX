package com.amplayer.navidrome.core.playback

import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.source.AudioQualityTier

/** Observations from the primary player for one queue entry. Null fields have no confirmed value. */
data class PlaybackAudioTelemetry(
    val queueItemId: String,
    val input: PlaybackAudioInput? = null,
    val decoderName: String? = null,
    /** Decoder or direct audio path confirmed during playback. */
    val decoderMode: PlaybackAudioDecoderMode? = null,
    val output: PlaybackAudioOutput? = null,
    /** Original-file status from the opened source's request or completed download record. */
    val isSourceOriginal: Boolean? = null,
    /** PCM delivered by the decoder to the sink, before sink processors. */
    val decodedPcm: PlaybackAudioOutput? = null,
    val sourceKind: PlaybackAudioSourceKind? = null,
    val backendKind: OutputBackendKind? = null,
    val mixerStatus: MixerNegotiationStatus? = null,
    val mixerDetail: String? = null,
    val bufferCapacityFrames: Int? = null,
    val xRunCount: Int? = null,
    val bluetoothCodecLabel: String? = null,
    val dsdDeliveryMode: DsdDeliveryMode = DsdDeliveryMode.NONE,
    /** Hardware values reported by the active AAudio endpoint, when available. */
    val hardwareSampleRateHz: Int? = null,
    val hardwarePcmEncoding: PlaybackPcmEncoding? = null,
    /** Negotiated USB mixer format (e.g. Android 14+ Bit-Perfect), when active. */
    val negotiatedSampleRateHz: Int? = null,
    val negotiatedPcmEncoding: PlaybackPcmEncoding? = null,
    /** Whether the routed USB DAC HAL advertises Android 14+ Bit-Perfect mixer support. */
    val supportsBitPerfectMixer: Boolean? = null,
    /** Honest diagnostic reason when user-requested DoP falls back to DSD→PCM. */
    val dopFallbackReason: String? = null,
    /** True when multi-channel (>2ch) DSD was downmixed to stereo PCM during DSD-to-PCM decoding. */
    val dsdDownmixedToStereo: Boolean = false,
    /** Structured or diagnostic reason describing active DSD conversion/downmix. */
    val dsdConversionReason: String? = null,
    /** Original source format reported by a plugin when server-side transcoding is active. */
    val pluginSourceFormat: String? = null,
    /** Actual stream quality tier reported by a plugin resolver, when available. */
    val resolvedQualityTier: AudioQualityTier? = null,
    /** Whether the active stream is a preview clip (e.g. guest 30s sample). */
    val isPreview: Boolean = false,
    /** True when audio is actively routed through direct USB DAC exclusive ownership. */
    val usbExclusiveActive: Boolean = false,
    /** True when the USB exclusive output is bit-perfect (native rate, unity volume, no DSP). */
    val usbBitPerfect: Boolean? = null,
    /** False when DoP is sent over USB without readable hardware DAC lock status. */
    val usbDacLockStatusKnown: Boolean? = null,
    /** Privacy-safe display name of the active USB DAC, when USB exclusive is active. */
    val usbDeviceName: String? = null,
)

enum class PlaybackAudioSourceKind { LOCAL_FILE, OFFLINE_DOWNLOAD, STREAM_OR_CACHE }

data class PlaybackAudioInput(
    val mimeType: String? = null,
    /** Codec string reported by the input format, if present. */
    val codecs: String? = null,
    /** Average audio track bitrate from the input format, in bits per second, when reported. */
    val bitrateBps: Int? = null,
    val sampleRateHz: Int? = null,
    val channelCount: Int? = null,
    val formatId: String? = null,
    val containerMimeType: String? = null,
    val pcmEncoding: PlaybackPcmEncoding? = null,
    val bitDepth: Int? = pcmEncoding?.bitDepth,
)

enum class PlaybackAudioDecoderMode {
    /** A MediaCodec component whose acceleration type is unavailable. */
    MEDIA_CODEC,
    MEDIA_CODEC_HARDWARE,
    MEDIA_CODEC_SOFTWARE,
    FFMPEG,
    DSD_EXTRACTOR,
    PCM,
    PASSTHROUGH,
    OFFLOAD,
}

/** Audio format observed at the decoder's PCM output or at the sink's write boundary. */
data class PlaybackAudioOutput(
    val sampleRateHz: Int?,
    val channelCount: Int?,
    val pcmEncoding: PlaybackPcmEncoding?,
)

enum class PlaybackPcmEncoding(val bitDepth: Int) {
    PCM_8_BIT(8),
    PCM_16_BIT(16),
    PCM_24_BIT(24),
    PCM_32_BIT(32),
    PCM_FLOAT(32),
    PCM_16_BIT_BIG_ENDIAN(16),
    PCM_24_BIT_BIG_ENDIAN(24),
    PCM_32_BIT_BIG_ENDIAN(32),
    PCM_FLOAT_BIG_ENDIAN(32),
    PCM_DOUBLE(64),
    PCM_DOUBLE_BIG_ENDIAN(64);

    internal val isFloatingPoint: Boolean
        get() = when (this) {
            PCM_FLOAT, PCM_FLOAT_BIG_ENDIAN, PCM_DOUBLE, PCM_DOUBLE_BIG_ENDIAN -> true
            else -> false
        }

    /** Significant bits available for integer PCM when converting to this encoding. */
    internal val precisionBits: Int
        get() = when (this) {
            PCM_FLOAT, PCM_FLOAT_BIG_ENDIAN -> 24
            PCM_DOUBLE, PCM_DOUBLE_BIG_ENDIAN -> 53
            else -> bitDepth
        }
}
