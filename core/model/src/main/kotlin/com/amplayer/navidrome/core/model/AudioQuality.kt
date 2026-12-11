package com.amplayer.navidrome.core.model

import java.util.Locale
import kotlin.math.pow

/**
 * Known Dolby Atmos elementary-stream / profile variants signaled via suffixes, MIME types, or
 * RFC 6381 `codecs` parameters.
 */
enum class DolbyAtmosCodecProfile(val displayName: String) {
    EAC3_JOC("E-AC-3 JOC"),
    AC4_IMS("AC-4 IMS"),
    AC4_A_JOC("AC-4 A-JOC"),
}

/**
 * Pure-JVM matcher for Dolby Atmos codec/profile identifiers (`eac3joc`, `ac4ims`, `ac4ajoc` and
 * normalized case, delimiter, MIME, and RFC 6381 `codecs` parameter variants).
 */
object DolbyAtmosCodecMatcher {

    fun detect(
        suffix: String? = null,
        contentType: String? = null,
        codecs: String? = null,
    ): DolbyAtmosCodecProfile? {
        detectFromCodecTokens(codecs)?.let { return it }
        detectFromContentType(contentType)?.let { return it }
        detectFromCodecTokens(suffix)?.let { return it }
        return null
    }

    fun isDolbyAtmos(
        suffix: String? = null,
        contentType: String? = null,
        codecs: String? = null,
    ): Boolean = detect(suffix = suffix, contentType = contentType, codecs = codecs) != null

    fun detectFromContentType(contentType: String?): DolbyAtmosCodecProfile? {
        if (contentType.isNullOrBlank()) return null
        val codecsParam = AudioFormat.extractCodecsParam(contentType)
        detectFromCodecTokens(codecsParam)?.let { return it }
        val baseMime = contentType.substringBefore(';').trim()
        return detectSingleToken(baseMime)
    }

    fun detectFromCodecTokens(raw: String?): DolbyAtmosCodecProfile? {
        if (raw.isNullOrBlank()) return null
        for (part in raw.split(',')) {
            detectSingleToken(part)?.let { return it }
        }
        return null
    }

    private fun detectSingleToken(raw: String): DolbyAtmosCodecProfile? {
        val cleaned = raw
            .trim()
            .trim('"', '\'')
            .lowercase(Locale.ROOT)
            .removePrefix("audio/")
            .removePrefix("video/")
            .removePrefix("application/")
            .removePrefix(".")
            .trim()
        if (cleaned.isEmpty()) return null

        // RFC 6381 / ISO BMFF codec identifiers.
        if (cleaned == "ec+3") return DolbyAtmosCodecProfile.EAC3_JOC
        if (cleaned == "ac-4.02.02" || cleaned.startsWith("ac-4.02.02.")) {
            return DolbyAtmosCodecProfile.AC4_IMS
        }
        if (cleaned == "ac-4.02.01" || cleaned.startsWith("ac-4.02.01.")) {
            return DolbyAtmosCodecProfile.AC4_A_JOC
        }

        // Delimiter-insensitive alphanumeric form (handles eac3joc, eac3-joc, ec-3 joc, eac3_joc,
        // ac4ims, ac-4 ims, ac4ajoc, ac-4 ajoc, ac-4 a-joc, etc.).
        val compact = buildString(cleaned.length) {
            for (ch in cleaned) {
                if (ch.isLetterOrDigit()) append(ch)
            }
        }
        return when (compact) {
            "eac3joc", "ec3joc" -> DolbyAtmosCodecProfile.EAC3_JOC
            "ac4ims" -> DolbyAtmosCodecProfile.AC4_IMS
            "ac4ajoc" -> DolbyAtmosCodecProfile.AC4_A_JOC
            else -> null
        }
    }
}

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
            val normalizedSuffix = suffix?.trim()?.lowercase(Locale.ROOT)?.removePrefix(".")
            val codecsParam = extractCodecsParam(contentType)
            val normalizedMime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()

            // Respect explicit codec overrides inside container suffixes like .ogg carrying Opus.
            if (normalizedSuffix == "ogg" || normalizedSuffix == "oga") {
                if ("opus" in normalizedMime || codecsParam?.contains("opus", ignoreCase = true) == true) {
                    return OPUS
                }
                return OGG
            }

            when (normalizedSuffix) {
                "flac" -> return FLAC
                "alac" -> return ALAC
                "wav", "wave" -> return WAV
                "aiff", "aif" -> return AIFF
                "opus" -> return OPUS
                "aac" -> return AAC
                "mp3" -> return MP3
            }

            fromCodecsParam(codecsParam)?.let { return it }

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
         * Extracts the `codecs` parameter from a MIME string such as `audio/mp4; codecs="alac"`.
         */
        fun extractCodecsParam(contentType: String?): String? {
            if (contentType.isNullOrBlank() || ';' !in contentType) return null
            val params = contentType.substringAfter(';').split(';')
            for (param in params) {
                val trimmed = param.trim()
                val eq = trimmed.indexOf('=')
                if (eq <= 0) continue
                val key = trimmed.substring(0, eq).trim()
                if (key.equals("codecs", ignoreCase = true)) {
                    return trimmed.substring(eq + 1).trim().trim('"', '\'').takeIf { it.isNotEmpty() }
                }
            }
            return null
        }

        private fun fromCodecsParam(codecsParam: String?): AudioFormat? {
            if (codecsParam.isNullOrBlank()) return null
            for (part in codecsParam.split(',')) {
                val token = part.trim().trim('"', '\'').lowercase(Locale.ROOT)
                when {
                    token == "alac" -> return ALAC
                    token == "flac" -> return FLAC
                    token == "opus" -> return OPUS
                    token == "vorbis" -> return OGG
                    token == "aac" || token.startsWith("mp4a.40") || token.startsWith("mp4a.67") -> return AAC
                    token == "mp3" || token == "mp4a.6b" -> return MP3
                }
            }
            return null
        }

        /**
         * Returns true for lossless codecs outside the transcode-target [AudioFormat] enum
         * (APE, WavPack, DSD, PCM, Dolby TrueHD).
         */
        fun isAdditionalLossless(
            suffix: String?,
            contentType: String? = null,
        ): Boolean {
            val ext = suffix?.trim()?.lowercase(Locale.ROOT)?.removePrefix(".")
            if (ext in ADDITIONAL_LOSSLESS_SUFFIXES) return true
            val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return mime in ADDITIONAL_LOSSLESS_MIMES
        }

        /**
         * Resolves a human-readable codec/format label for formats outside the core [AudioFormat]
         * enum so known formats never degrade to generic `"Audio"`.
         */
        fun resolveKnownCodecLabel(
            suffix: String?,
            contentType: String? = null,
        ): String? {
            val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            when (mime) {
                "audio/ac3", "audio/ac-3" -> return "AC-3"
                "audio/eac3", "audio/ec-3", "audio/e-ac3" -> return "EAC-3"
                "audio/ac4", "audio/ac-4" -> return "AC-4"
                "audio/x-ms-wma", "audio/wma" -> return "WMA"
                "audio/vnd.dts", "audio/dts", "audio/vnd.dts.hd", "audio/vnd.dts.uhd" -> return "DTS"
                "audio/mpeg-l2", "audio/mp2" -> return "MP2"
                "audio/3gpp", "audio/amr", "audio/amr-wb" -> return "AMR"
                "audio/webm" -> return "WebM"
                "audio/dsd", "audio/x-dsd", "audio/dsf", "audio/x-dsf", "audio/dff", "audio/x-dff" -> return "DSD"
                "audio/wavpack", "audio/x-wavpack" -> return "WavPack"
                "audio/ape", "audio/x-ape" -> return "APE"
            }
            val ext = suffix?.trim()?.lowercase(Locale.ROOT)?.removePrefix(".")
            return when (ext) {
                "ac3" -> "AC-3"
                "eac3", "ec3" -> "EAC-3"
                "ac4" -> "AC-4"
                "wma" -> "WMA"
                "dts" -> "DTS"
                "mp2" -> "MP2"
                "amr" -> "AMR"
                "m4a", "m4b" -> "M4A"
                "mp4" -> "MP4"
                "mka", "webm" -> "WebM"
                "dsf", "dff" -> "DSD"
                "wv" -> "WavPack"
                "ape" -> "APE"
                else -> when (mime) {
                    "audio/m4a", "audio/x-m4a" -> "M4A"
                    "audio/mp4", "video/mp4", "application/mp4" -> "M4A"
                    else -> null
                }
            }
        }

        /**
         * Rounds an audio stream bitrate in bits per second to the nearest integer kbps.
         */
        fun bpsToRoundedKbps(bps: Long?): Int? {
            if (bps == null || bps <= 0L) return null
            return ((bps + 500L) / 1_000L).toInt().takeIf { it > 0 }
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
            val ext = lastSegment.substring(dotIndex + 1).lowercase(Locale.ROOT)
            return ext.takeIf { it.length in 1..8 && it.all(Char::isLetterOrDigit) }
        }

        private val ADDITIONAL_LOSSLESS_SUFFIXES = setOf("ape", "wv", "dsf", "dff", "pcm", "mlp")
        private val ADDITIONAL_LOSSLESS_MIMES = setOf(
            "audio/ape",
            "audio/x-ape",
            "audio/wavpack",
            "audio/x-wavpack",
            "audio/dsd",
            "audio/x-dsd",
            "audio/dsf",
            "audio/x-dsf",
            "audio/dff",
            "audio/x-dff",
            "audio/raw",
            "audio/pcm",
            "audio/true-hd",
            "audio/truehd",
            "audio/mlp",
        )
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
 * Apple Music-style audio quality classification shared across Album Detail and playback metadata.
 */
sealed interface AudioQualityBadge {
    val label: String
    val isLossless: Boolean

    data object DolbyAtmos : AudioQualityBadge {
        override val label: String = "Dolby Atmos"
        override val isLossless: Boolean = false
    }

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
        val codecLabel: String? = null,
    ) : AudioQualityBadge {
        val effectiveCodecLabel: String
            get() = codecLabel?.takeIf { it.isNotBlank() } ?: when (format) {
                AudioFormat.OGG -> "Vorbis"
                else -> format.displayName
            }

        override val label: String
            get() = if (bitRateKbps != null && bitRateKbps > 0) {
                "$effectiveCodecLabel ${bitRateKbps}kbps"
            } else {
                effectiveCodecLabel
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

        private val effectiveCodecLabel: String
            get() = when (format) {
                AudioFormat.OGG -> "Vorbis"
                else -> format.displayName
            }

        override val label: String
            get() = "$effectiveCodecLabel ${bitRateKbps}kbps"
        override val isLossless: Boolean = false
    }

    companion object {
        const val LOSSLESS_MIN_SAMPLING_RATE_HZ = 44_100
        const val HI_RES_MIN_SAMPLING_RATE_HZ = 88_200
        const val HI_RES_MIN_BIT_DEPTH = 24
        const val DSD_HI_RES_MIN_SAMPLING_RATE_HZ = 2_800_000

        /**
         * Resolves a single track's [AudioQualityBadge] independently of bit depth:
         * - Non-original lossy transcodes resolve to [Transcoded] / [Lossy].
         * - Dolby Atmos resolves to [DolbyAtmos].
         * - Lossless formats resolve to [HiResLossless] at `>= 88.2 kHz` (or DSD),
         *   [Lossless] at `>= 44.1 kHz` (or when lossless sample rate metadata is absent),
         *   and [Lossy] (codec + bitrate) when an explicit sample rate is below `44.1 kHz`.
         * - Non-lossless formats always resolve to [Lossy] (codec + bitrate).
         */
        @Suppress("UNUSED_PARAMETER")
        fun resolve(
            sourceFormat: AudioFormat,
            bitRateKbps: Int? = null,
            bitDepth: Int? = null,
            samplingRateHz: Int? = null,
            activeTranscodeProfile: TranscodeProfile? = null,
            isDolbyAtmos: Boolean = false,
            codecLabel: String? = null,
            isLosslessSource: Boolean = sourceFormat.isLossless,
            isDsdSource: Boolean = false,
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

            if (isDolbyAtmos) {
                return DolbyAtmos
            }

            if (isLosslessSource) {
                val rate = samplingRateHz?.takeIf { it > 0 }
                return when {
                    isDsdSource && (rate == null || rate >= HI_RES_MIN_SAMPLING_RATE_HZ) -> HiResLossless
                    rate == null -> Lossless
                    rate >= HI_RES_MIN_SAMPLING_RATE_HZ -> HiResLossless
                    rate >= LOSSLESS_MIN_SAMPLING_RATE_HZ -> Lossless
                    else -> Lossy(
                        format = sourceFormat,
                        bitRateKbps = bitRateKbps,
                        codecLabel = codecLabel,
                    )
                }
            }

            return Lossy(
                format = sourceFormat,
                bitRateKbps = bitRateKbps,
                codecLabel = codecLabel,
            )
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
