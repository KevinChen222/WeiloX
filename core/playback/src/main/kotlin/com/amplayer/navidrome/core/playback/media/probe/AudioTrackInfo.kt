package com.amplayer.navidrome.core.playback.media.probe

import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.DolbyAtmosCodecMatcher
import com.amplayer.navidrome.core.model.DolbyAtmosCodecProfile
import java.math.BigInteger
import java.util.Locale

enum class AudioCodec(val mimeType: String?) {
    AAC("audio/mp4a-latm"), ALAC("audio/alac"), FLAC("audio/flac"), MP3("audio/mpeg"), MP2("audio/mpeg-L2"),
    OPUS("audio/opus"), VORBIS("audio/vorbis"), PCM("audio/raw"), AC3("audio/ac3"), EAC3("audio/eac3"),
    AC4("audio/ac4"), TRUEHD("audio/true-hd"), DTS("audio/vnd.dts"), APE("audio/ape"), WMA("audio/x-ms-wma"),
    AMR_NB("audio/3gpp"), AMR_WB("audio/amr-wb"), DSD("audio/dsd"), DST("audio/dst"), UNKNOWN(null);

    companion object {
        fun fromMimeType(mimeType: String?): AudioCodec {
            val raw = mimeType?.trim()?.takeIf { it.isNotEmpty() } ?: return UNKNOWN
            val mime = raw.substringBefore(';').trim().lowercase(Locale.ROOT)
            val direct = when (mime) {
                "audio/aac", "audio/aac-adts", "audio/x-aac" -> AAC
                "audio/x-alac" -> ALAC
                "audio/x-flac" -> FLAC
                "audio/mp3", "audio/x-mp3" -> MP3
                "audio/mp2" -> MP2
                "audio/pcm" -> PCM
                "audio/ac-3" -> AC3
                "audio/ec-3", "audio/e-ac3", "audio/eac3-joc", "audio/e-ac3-joc",
                "audio/eac3joc", "audio/ec3-joc", "audio/ec3joc", "audio/e-ac-3-joc" -> EAC3
                "audio/ac-4", "audio/ac4-ims", "audio/ac4ims", "audio/ac-4-ims",
                "audio/ac4-ajoc", "audio/ac4ajoc", "audio/ac-4-ajoc", "audio/ac-4-a-joc" -> AC4
                "audio/truehd", "audio/mlp" -> TRUEHD
                "audio/dts", "audio/vnd.dts.hd", "audio/vnd.dts.uhd" -> DTS
                "audio/x-ape" -> APE
                "audio/amr" -> AMR_NB
                "audio/x-dsd", "audio/dsf", "audio/x-dsf", "audio/dff", "audio/x-dff" -> DSD
                else -> entries.firstOrNull { it.mimeType?.lowercase(Locale.ROOT) == mime } ?: UNKNOWN
            }
            if (direct != UNKNOWN) return direct

            // Resolve codec from RFC 6381 `codecs=...` parameter when wrapped in a container MIME.
            val codecsParam = AudioFormat.extractCodecsParam(raw) ?: return UNKNOWN
            return when (DolbyAtmosCodecMatcher.detectFromCodecTokens(codecsParam)) {
                DolbyAtmosCodecProfile.EAC3_JOC -> EAC3
                DolbyAtmosCodecProfile.AC4_IMS, DolbyAtmosCodecProfile.AC4_A_JOC -> AC4
                null -> when (AudioFormat.fromSuffixOrMime(suffix = null, contentType = raw)) {
                    AudioFormat.ALAC -> ALAC
                    AudioFormat.FLAC -> FLAC
                    AudioFormat.OPUS -> OPUS
                    AudioFormat.AAC -> AAC
                    AudioFormat.MP3 -> MP3
                    AudioFormat.OGG -> VORBIS
                    else -> UNKNOWN
                }
            }
        }
    }
}

internal fun isJocMime(mimeType: String?): Boolean =
    DolbyAtmosCodecMatcher.detectFromContentType(mimeType) == DolbyAtmosCodecProfile.EAC3_JOC

enum class AudioTrackProfile(val displayName: String) {
    AAC_MAIN("AAC Main"),
    AAC_LC("AAC LC"),
    AAC_SSR("AAC SSR"),
    AAC_LTP("AAC LTP"),
    HE_AAC("HE-AAC"),
    HE_AAC_V2("HE-AAC v2"),
    AAC_LD("AAC LD"),
    AAC_ELD("AAC ELD"),
    XHE_AAC("xHE-AAC"),
    EAC3_JOC("E-AC-3 JOC"),
    AC4_IMS("AC-4 IMS"),
    AC4_A_JOC("AC-4 A-JOC"),
}

/** Properties of one encoded audio track. All rates are in bits per second or Hz, as named. */
data class AudioTrackInfo(
    val codec: AudioCodec,
    val profile: AudioTrackProfile? = null,
    /** Positive Atmos signaling in the track. Null means there is no affirmative evidence. */
    val dolbyAtmos: Boolean? = null,
    /** Whole coded track average, rounded to the nearest bit/s. Null if size or timing is unproven. */
    val averageBitrateBps: Long? = null,
    val sampleRateHz: Int? = null,
    val channelCount: Int? = null,
    val bitDepth: Int? = null,
    /** ISO BMFF track ID or the track ID supplied by the platform extractor. */
    val trackId: Long? = null,
    /** Platform extractor index, available when the result comes from that extractor. */
    val trackIndex: Int? = null,
    /** ISO BMFF sample-entry FourCC, when available. */
    val sampleEntry: String? = null,
    /** Exact MIME reported by the platform extractor, when available. */
    val sampleMimeType: String? = null,
    /** Slash-separated speaker positions from explicit track metadata. */
    val channelLayout: String? = null,
) {
    val codecMimeType: String?
        get() = if (codec == AudioCodec.EAC3 && profile == AudioTrackProfile.EAC3_JOC) {
            "audio/eac3-joc"
        } else {
            codec.mimeType
        }
}

internal fun matchAudioTrack(
    tracks: List<AudioTrackInfo>,
    formatId: String?,
    sampleMimeType: String?,
    sampleRateHz: Int?,
    channelCount: Int?,
): AudioTrackInfo? {
    val codec = AudioCodec.fromMimeType(sampleMimeType)
    val id = formatId?.toLongOrNull()?.takeIf { it > 0 }
    val exact = if (id != null) tracks.filter { it.trackId == id } else emptyList()
    if (exact.isNotEmpty()) {
        return exact.singleOrNull()?.takeIf { codec == AudioCodec.UNKNOWN || it.codec == codec || it.codec == AudioCodec.UNKNOWN }
    }
    if (codec == AudioCodec.UNKNOWN) return null
    val rate = sampleRateHz?.takeIf { it > 0 }
    val channels = channelCount?.takeIf { it > 0 }
    val compatible = tracks.filter { track ->
        track.codec == codec && (id == null || track.trackId == null) &&
            (rate == null || track.sampleRateHz == null || track.sampleRateHz == rate) &&
            (channels == null || track.channelCount == null || track.channelCount == channels)
    }
    return compatible.singleOrNull()
}

internal fun averageBitrate(bytes: Long, durationUnits: Long, unitsPerSecond: Long): Long? {
    if (bytes <= 0 || durationUnits <= 0 || unitsPerSecond <= 0) return null
    val denominator = BigInteger.valueOf(durationUnits)
    val rounded = BigInteger.valueOf(bytes).shiftLeft(3)
        .multiply(BigInteger.valueOf(unitsPerSecond))
        .add(denominator.shiftRight(1))
        .divide(denominator)
    return rounded.takeIf { it.signum() > 0 && it.bitLength() <= 63 }?.toLong()
}
