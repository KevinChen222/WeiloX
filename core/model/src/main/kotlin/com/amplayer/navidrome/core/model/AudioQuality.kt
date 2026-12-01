package com.amplayer.navidrome.core.model

import kotlin.math.pow

/**
 * Known audio container / codec formats supported by Navidrome streaming and transcoding.
 */
enum class AudioFormat(
    val apiFormatParam: String,
    val isLossless: Boolean,
    val displayName: String,
) {
    RAW(apiFormatParam = "raw", isLossless = true, displayName = "Original"),
    FLAC(apiFormatParam = "flac", isLossless = true, displayName = "FLAC"),
    ALAC(apiFormatParam = "alac", isLossless = true, displayName = "ALAC"),
    WAV(apiFormatParam = "wav", isLossless = true, displayName = "WAV"),
    AIFF(apiFormatParam = "aiff", isLossless = true, displayName = "AIFF"),
    OPUS(apiFormatParam = "opus", isLossless = false, displayName = "Opus"),
    AAC(apiFormatParam = "aac", isLossless = false, displayName = "AAC"),
    MP3(apiFormatParam = "mp3", isLossless = false, displayName = "MP3"),
    OGG(apiFormatParam = "ogg", isLossless = false, displayName = "Ogg Vorbis"),
    UNKNOWN(apiFormatParam = "", isLossless = false, displayName = "Audio");

    companion object {
        fun fromSuffixOrMime(
            suffix: String?,
            contentType: String? = null,
        ): AudioFormat {
            val normalizedSuffix = suffix?.trim()?.lowercase()?.removePrefix(".")
            when (normalizedSuffix) {
                "flac" -> return FLAC
                "alac" -> return ALAC
                "wav", "wave" -> return WAV
                "aiff", "aif" -> return AIFF
                "opus" -> return OPUS
                "aac" -> return AAC
                "mp3" -> return MP3
                "ogg", "oga" -> return OGG
            }

            val normalizedMime = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            return when {
                "flac" in normalizedMime -> FLAC
                "alac" in normalizedMime -> ALAC
                "wav" in normalizedMime -> WAV
                "aiff" in normalizedMime -> AIFF
                "opus" in normalizedMime -> OPUS
                "aac" in normalizedMime || normalizedMime == "audio/mp4a-latm" -> AAC
                "mpeg" in normalizedMime || "mp3" in normalizedMime -> MP3
                "ogg" in normalizedMime || "vorbis" in normalizedMime -> OGG
                else -> UNKNOWN
            }
        }

        /**
         * Best-effort file extension extraction from a local/remote path or CUE virtual URI when
         * explicit `suffix` metadata is absent.
         */
        fun extractExtensionFromPath(path: String?): String? {
            val raw = LocalCuePlaybackPath.sourceUri(path)?.trim()?.takeIf { it.isNotEmpty() }
                ?: return null
            val withoutQuery = raw.substringBefore('?').substringBefore('#')
            val lastSegment = withoutQuery
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .substringAfterLast("%2F")
                .substringAfterLast("%2f")
            val dotIndex = lastSegment.lastIndexOf('.')
            if (dotIndex <= 0 || dotIndex >= lastSegment.lastIndex) return null
            val ext = lastSegment.substring(dotIndex + 1).lowercase()
            return ext.takeIf { it.length in 1..6 && it.all(Char::isLetterOrDigit) }
        }
    }
}

/**
 * Network-specific streaming / transcoding preference (e.g., Wi-Fi vs. metered cellular).
 */
data class TranscodeProfile(
    val format: AudioFormat,
    val maxBitRateKbps: Int = 0,
    val estimateContentLength: Boolean = false,
) {
    init {
        require(maxBitRateKbps >= 0) { "maxBitRateKbps must be >= 0" }
    }

    /** True when requesting the unmodified source file without server-side transcoding. */
    val isOriginalStream: Boolean
        get() = format == AudioFormat.RAW && maxBitRateKbps == 0

    /** Stable segment used in Media3 `SimpleCache` keys (`format:maxBitRate`). */
    val cacheKeySegment: String
        get() {
            val formatKey = format.apiFormatParam.ifEmpty { AudioFormat.RAW.apiFormatParam }
            return "$formatKey:$maxBitRateKbps"
        }

    companion object {
        val WiFiDefault = TranscodeProfile(
            format = AudioFormat.RAW,
            maxBitRateKbps = 0,
        )

        val CellularDefault = TranscodeProfile(
            format = AudioFormat.RAW,
            maxBitRateKbps = 0,
        )

        val DataSaver = TranscodeProfile(
            format = AudioFormat.OPUS,
            maxBitRateKbps = 96,
        )
    }
}

/**
 * Loudness normalization policy aligned with OpenSubsonic `replayGain` metadata.
 */
enum class ReplayGainMode {
    OFF,
    TRACK,
    ALBUM,
    /** Uses album gain for sequential album playback and track gain for playlists/shuffle. */
    AUTO,
}

/**
 * OpenSubsonic ReplayGain metadata for a track and its parent album.
 */
data class ReplayGainInfo(
    val trackGainDb: Double? = null,
    val albumGainDb: Double? = null,
    val trackPeak: Double? = null,
    val albumPeak: Double? = null,
    val baseGainDb: Double? = null,
    val fallbackGainDb: Double? = null,
) {
    val hasData: Boolean
        get() = trackGainDb != null || albumGainDb != null || fallbackGainDb != null

    fun resolveGainDb(
        mode: ReplayGainMode,
        preferAlbumGain: Boolean = false,
    ): Double? = when (mode) {
        ReplayGainMode.OFF -> null
        ReplayGainMode.TRACK -> trackGainDb ?: albumGainDb ?: fallbackGainDb
        ReplayGainMode.ALBUM -> albumGainDb ?: trackGainDb ?: fallbackGainDb
        ReplayGainMode.AUTO -> if (preferAlbumGain) {
            albumGainDb ?: trackGainDb ?: fallbackGainDb
        } else {
            trackGainDb ?: albumGainDb ?: fallbackGainDb
        }
    }

    fun resolvePeak(
        mode: ReplayGainMode,
        preferAlbumGain: Boolean = false,
    ): Double? = when (mode) {
        ReplayGainMode.OFF -> null
        ReplayGainMode.TRACK -> trackPeak ?: albumPeak
        ReplayGainMode.ALBUM -> albumPeak ?: trackPeak
        ReplayGainMode.AUTO -> if (preferAlbumGain) {
            albumPeak ?: trackPeak
        } else {
            trackPeak ?: albumPeak
        }
    }

    /**
     * Computes linear amplitude multiplier `10^((gainDb + preAmpDb) / 20)` with optional
     * peak-based clipping protection (`<= 1.0 / peak`).
     */
    fun computeLinearGain(
        mode: ReplayGainMode,
        preferAlbumGain: Boolean = false,
        preAmpDb: Double = 0.0,
        preventClipping: Boolean = true,
    ): Double {
        if (mode == ReplayGainMode.OFF) return 1.0
        val gainDb = resolveGainDb(mode = mode, preferAlbumGain = preferAlbumGain) ?: return 1.0
        if (!gainDb.isFinite() || !preAmpDb.isFinite()) return 1.0

        val rawLinear = 10.0.pow((gainDb + preAmpDb) / 20.0)
        if (!rawLinear.isFinite() || rawLinear <= 0.0) return 1.0

        if (!preventClipping) return rawLinear
        val peak = resolvePeak(mode = mode, preferAlbumGain = preferAlbumGain)
        return if (peak != null && peak.isFinite() && peak > 0.0) {
            minOf(rawLinear, 1.0 / peak)
        } else {
            rawLinear
        }
    }
}

/**
 * Apple Music-style audio quality pill classification rendered on the Now Playing screen.
 */
sealed interface AudioQualityBadge {
    val label: String
    val isLossless: Boolean

    data object HiResLossless : AudioQualityBadge {
        override val label: String = "Hi-Res Lossless"
        override val isLossless: Boolean = true
    }

    data object Lossless : AudioQualityBadge {
        override val label: String = "Lossless"
        override val isLossless: Boolean = true
    }

    data class Lossy(
        val format: AudioFormat,
        val bitRateKbps: Int? = null,
    ) : AudioQualityBadge {
        override val label: String
            get() = if (bitRateKbps != null && bitRateKbps > 0) {
                "${format.displayName} ${bitRateKbps}k"
            } else {
                format.displayName
            }
        override val isLossless: Boolean = false
    }

    data class Transcoded(
        val format: AudioFormat,
        val bitRateKbps: Int,
    ) : AudioQualityBadge {
        init {
            require(bitRateKbps > 0) { "Transcoded bitRateKbps must be > 0" }
        }

        override val label: String
            get() = "${format.displayName} ${bitRateKbps}k"
        override val isLossless: Boolean = false
    }

    companion object {
        const val HI_RES_MIN_SAMPLING_RATE_HZ = 48_001
        const val HI_RES_MIN_BIT_DEPTH = 24

        fun resolve(
            sourceFormat: AudioFormat,
            bitRateKbps: Int? = null,
            bitDepth: Int? = null,
            samplingRateHz: Int? = null,
            activeTranscodeProfile: TranscodeProfile? = null,
        ): AudioQualityBadge {
            if (activeTranscodeProfile != null && !activeTranscodeProfile.isOriginalStream) {
                val targetFormat = activeTranscodeProfile.format
                if (!targetFormat.isLossless && activeTranscodeProfile.maxBitRateKbps > 0) {
                    return Transcoded(
                        format = targetFormat,
                        bitRateKbps = activeTranscodeProfile.maxBitRateKbps,
                    )
                }
                if (!targetFormat.isLossless) {
                    return Lossy(format = targetFormat, bitRateKbps = bitRateKbps)
                }
            }

            if (sourceFormat.isLossless) {
                val isHighSampleRate = (samplingRateHz ?: 0) >= HI_RES_MIN_SAMPLING_RATE_HZ
                val isHighBitDepth = (bitDepth ?: 0) >= HI_RES_MIN_BIT_DEPTH
                return if (isHighSampleRate && (bitDepth == null || isHighBitDepth)) {
                    HiResLossless
                } else {
                    Lossless
                }
            }

            return Lossy(format = sourceFormat, bitRateKbps = bitRateKbps)
        }
    }
}

/**
 * Full technical specification of the currently active audio stream shown in the quality sheet.
 */
data class AudioStreamSpec(
    val sourceFormat: AudioFormat,
    val activeFormat: AudioFormat,
    val bitRateKbps: Int? = null,
    val bitDepth: Int? = null,
    val samplingRateHz: Int? = null,
    val channelCount: Int? = null,
    val fileSizeBytes: Long? = null,
    val isTranscoded: Boolean = false,
    val appliedReplayGainDb: Double? = null,
    val badge: AudioQualityBadge = AudioQualityBadge.resolve(
        sourceFormat = sourceFormat,
        bitRateKbps = bitRateKbps,
        bitDepth = bitDepth,
        samplingRateHz = samplingRateHz,
    ),
)
