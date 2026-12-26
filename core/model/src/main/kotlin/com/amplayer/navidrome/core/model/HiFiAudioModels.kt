package com.amplayer.navidrome.core.model

import java.util.Locale
import kotlin.math.max

/**
 * Preferred audio output backend selected by the user.
 */
enum class AudioOutputBackendPreference(val displayName: String) {
    AUTO("Smart Auto"),
    AAUDIO_LOW_LATENCY("AAudio Low Latency"),
    ANDROID14_BIT_PERFECT("Android 14+ Bit-Perfect Preferred"),
    AUDIOTRACK_STANDARD("Standard AudioTrack"),
}

/**
 * ExoPlayer buffer allocation profile balancing memory consumption and hi-res resilience.
 */
enum class AudioBufferProfile(
    val displayName: String,
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val targetBufferBytes: Int,
    val bufferForPlaybackAfterRebufferMs: Int = bufferForPlaybackMs * 2,
) {
    STANDARD(
        displayName = "Standard (Low Overhead)",
        minBufferMs = 15_000,
        maxBufferMs = 60_000,
        bufferForPlaybackMs = 900,
        targetBufferBytes = 12 * 1024 * 1024,
        bufferForPlaybackAfterRebufferMs = 3_000,
    ),
    HIRES_RESILIENT(
        displayName = "Hi-Res Resilient",
        minBufferMs = 30_000,
        maxBufferMs = 120_000,
        bufferForPlaybackMs = 2_500,
        targetBufferBytes = 32 * 1024 * 1024,
        bufferForPlaybackAfterRebufferMs = 5_000,
    ),
}

/**
 * Logical output device category used for per-device Hi-Fi profile memory and safe volume limits.
 */
enum class AudioDeviceCategory(val displayName: String) {
    SPEAKER("Speaker"),
    WIRED("Wired Headphones / Line Out"),
    USB_DAC("USB DAC"),
    BLUETOOTH("Bluetooth Audio"),
    OTHER("Other Output"),
}

/**
 * Active native or framework audio sink backend observed during playback.
 */
enum class OutputBackendKind {
    AUDIOTRACK,
    AAUDIO_MMAP_EXCLUSIVE,
    AAUDIO_MMAP_SHARED,
    AAUDIO_LEGACY_LOW_LATENCY,
    USB_EXCLUSIVE,
}

/**
 * Logical output routing mode separating normal Android system audio from direct USB DAC exclusive ownership.
 */
enum class AudioOutputDeviceMode(
    val displayName: String,
    val wireKey: String,
) {
    SYSTEM("System Output", "system"),
    USB_EXCLUSIVE("USB DAC Exclusive", "usb_exclusive"),
}

/**
 * Lifecycle state of the USB DAC exclusive session.
 */
enum class UsbExclusiveConnectionState(val wireKey: String) {
    DISABLED("disabled"),
    PERMISSION_REQUIRED("permission_required"),
    AUTHORIZED("authorized"),
    CONNECTED("connected"),
    PLAYING("playing"),
    BUSY_BY_OTHER_APP("busy_by_other_app"),
    ERROR("error"),
    RELEASED("released"),
}

/**
 * Negotiation outcome for Android 14+ (API 34+) `AudioMixerAttributes`.
 */
enum class MixerNegotiationStatus {
    UNSUPPORTED_API,
    NOT_APPLICABLE,
    DEFAULT_MIXER,
    BIT_PERFECT_ACTIVE,
    NATIVE_RATE_MATCHED,
    FAILED_FALLBACK,
}

/**
 * User preference for DSD playback output delivery.
 */
enum class DsdOutputMode(
    val displayName: String,
    val wireKey: String,
) {
    AUTO("Auto", "auto"),
    PREFER_NATIVE_DSD("Prefer Native DSD", "prefer_native_dsd"),
    PREFER_DOP("Prefer DoP", "prefer_dop"),
    ALWAYS_PCM("Always PCM", "always_pcm"),
    ;

    companion object {
        val PCM_CONVERSION: DsdOutputMode get() = ALWAYS_PCM
        val DOP_WHEN_VERIFIED_BIT_PERFECT: DsdOutputMode get() = PREFER_DOP

        fun fromWireOrLegacy(raw: String?): DsdOutputMode? {
            val normalized = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return when (normalized.uppercase(Locale.ROOT)) {
                "AUTO" -> AUTO
                "PREFER_NATIVE_DSD", "NATIVE_DSD" -> PREFER_NATIVE_DSD
                "PREFER_DOP", "DOP", "DOP_WHEN_VERIFIED_BIT_PERFECT" -> PREFER_DOP
                "ALWAYS_PCM", "PCM", "PCM_CONVERSION" -> ALWAYS_PCM
                else -> entries.firstOrNull {
                    it.wireKey.equals(normalized, ignoreCase = true) ||
                        it.name.equals(normalized, ignoreCase = true)
                }
            }
        }
    }
}

/**
 * Observed DSD delivery path active for the current track.
 */
enum class DsdDeliveryMode {
    NONE,
    DSD_TO_PCM,
    DOP,
    NATIVE_DSD,
}

/**
 * Remembered per-DAC preference keyed by a privacy-safe hardware identifier (VID:PID:class),
 * never storing private USB serial numbers.
 */
data class UsbDacDevicePreference(
    val deviceKey: String,
    val displayName: String,
    val exclusiveEnabled: Boolean = false,
    val preferredDsdMode: DsdOutputMode = DsdOutputMode.AUTO,
) {
    init {
        require(deviceKey.isNotBlank()) { "deviceKey must not be blank" }
        require(displayName.isNotBlank()) { "displayName must not be blank" }
    }
}

/**
 * Privacy-safe summary of an attached USB Audio Class device for UI selection and state display.
 */
data class UsbDeviceSummary(
    val deviceKey: String,
    val displayName: String,
    val vendorId: Int,
    val productId: Int,
    val hasPermission: Boolean = false,
    val isAudioClass: Boolean = true,
    val supportsNativeDsd: Boolean = false,
    val supportsVerifiedDop: Boolean = false,
    val maxPcmSampleRateHz: Int = 0,
)

/** Filter shapes supported by the software parametric equalizer. */
enum class PeqFilterType {
    PEAK,
    LOW_SHELF,
    HIGH_SHELF,
}

data class PeqBand(
    val type: PeqFilterType = PeqFilterType.PEAK,
    val frequencyHz: Double = 1_000.0,
    val q: Double = 1.0,
    val gainDb: Double = 0.0,
) {
    init {
        require(frequencyHz.isFinite() && frequencyHz in 20.0..20_000.0) {
            "frequencyHz must be in 20.0..20000.0"
        }
        require(q.isFinite() && q > 0.0) { "q must be > 0.0" }
        require(gainDb.isFinite() && gainDb in -24.0..24.0) { "gainDb must be in -24.0..24.0" }
    }
}

data class ParametricEqSettings(
    val enabled: Boolean = false,
    val preampDb: Double = 0.0,
    val bands: List<PeqBand> = emptyList(),
) {
    init {
        require(preampDb.isFinite() && preampDb in -24.0..24.0) {
            "preampDb must be in -24.0..24.0"
        }
        require(bands.size <= MAX_BANDS) { "bands size must be <= $MAX_BANDS" }
    }

    companion object {
        const val MAX_BANDS: Int = 32
    }
}

enum class DitherMode {
    OFF,
    TPDF,
}

data class LimiterSettings(
    val enabled: Boolean = false,
    val thresholdDb: Double = -1.0,
) {
    init {
        require(thresholdDb.isFinite() && thresholdDb in -24.0..0.0) {
            "thresholdDb must be in -24.0..0.0"
        }
    }
}

data class DspSettings(
    val parametricEq: ParametricEqSettings = ParametricEqSettings(),
    val limiter: LimiterSettings = LimiterSettings(),
    val replayGainPreventClipping: Boolean = true,
    val balance: Float = 0f,
    val mono: Boolean = false,
    val crossfeed: Float = 0f,
    val dither: DitherMode = DitherMode.OFF,
) {
    init {
        require(balance.isFinite() && balance in -1f..1f) { "balance must be in -1f..1f" }
        require(crossfeed.isFinite() && crossfeed in 0f..1f) { "crossfeed must be in 0f..1f" }
    }

    val hasActiveProcessing: Boolean
        get() = parametricEq.enabled ||
            limiter.enabled ||
            balance != 0f ||
            mono ||
            crossfeed > 0f ||
            dither != DitherMode.OFF

    companion object {
        fun sanitizeBalance(value: Float): Float = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
        fun sanitizeCrossfeed(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
    }
}

data class AutoEqImportResult(
    val settings: ParametricEqSettings,
    val recommendedPreampDb: Double,
    val ignoredLines: Int,
)

/**
 * Remembered Hi-Fi audio profile scoped to a specific [AudioDeviceCategory].
 */
data class PerDeviceAudioProfile(
    val category: AudioDeviceCategory,
    val directBypass: Boolean = false,
    val peq: ParametricEqSettings = ParametricEqSettings(),
    val replayGainMode: ReplayGainMode? = null,
    val crossfeed: Float = 0f,
    val safeVolumeRestorePercent: Int? = 60,
) {
    init {
        require(crossfeed.isFinite() && crossfeed in 0f..1f) { "crossfeed must be in 0f..1f" }
        require(safeVolumeRestorePercent == null || safeVolumeRestorePercent in 0..100) {
            "safeVolumeRestorePercent must be null or in 0..100"
        }
    }
}

/** Parses common AutoEQ `Filter N: ON ...` and two-column formats without Android APIs. */
object AutoEqParser {
    private val preampRegex = Regex(
        """(?i)^\s*Preamp\s*:\s*([-+]?[0-9]+(?:\.[0-9]+)?)\s*dB\s*(?:#.*)?$""",
    )
    private val filterRegex = Regex(
        """(?i)Filter\s+\d+\s*:\s*(ON|OFF)\s+(PK|PEQ|LS|LSC|HS|HSC)\s+Fc\s+([0-9]+(?:\.[0-9]+)?)\s*Hz\s+Gain\s+([-+]?[0-9]+(?:\.[0-9]+)?)\s*dB\s+Q\s+([0-9]+(?:\.[0-9]+)?)""",
    )
    private val columnsRegex = Regex(
        """^\s*([0-9]+(?:\.[0-9]+)?)\s+([-+]?[0-9]+(?:\.[0-9]+)?)(?:\s+.*)?$""",
    )

    fun parse(text: String): AutoEqImportResult {
        val bands = ArrayList<PeqBand>()
        var explicitPreampDb: Double? = null
        var ignored = 0

        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach

            val preampMatch = preampRegex.matchEntire(trimmed)
            if (preampMatch != null) {
                val parsedPreamp = preampMatch.groupValues[1].toDoubleOrNull()
                if (parsedPreamp != null && parsedPreamp.isFinite()) {
                    explicitPreampDb = parsedPreamp.coerceIn(-24.0, 24.0)
                } else {
                    ignored++
                }
                return@forEach
            }

            val filter = filterRegex.find(trimmed)
            if (filter != null) {
                val (status, type, frequency, gain, q) = filter.destructured
                if (status.equals("OFF", ignoreCase = true)) return@forEach
                val bandType = when (type.uppercase(Locale.ROOT)) {
                    "LS", "LSC" -> PeqFilterType.LOW_SHELF
                    "HS", "HSC" -> PeqFilterType.HIGH_SHELF
                    else -> PeqFilterType.PEAK
                }
                runCatching {
                    bands += PeqBand(
                        type = bandType,
                        frequencyHz = frequency.toDouble(),
                        q = q.toDouble(),
                        gainDb = gain.toDouble(),
                    )
                }.onFailure { ignored++ }
            } else {
                val columns = columnsRegex.matchEntire(trimmed)
                if (columns == null) {
                    ignored++
                } else {
                    val (frequency, gain) = columns.destructured
                    runCatching {
                        bands += PeqBand(
                            frequencyHz = frequency.toDouble(),
                            gainDb = gain.toDouble(),
                        )
                    }.onFailure { ignored++ }
                }
            }
        }

        val bounded = bands.take(ParametricEqSettings.MAX_BANDS)
        val positiveResponseDb = bounded.sumOf { max(0.0, it.gainDb) }
        val calculatedPreamp = (-positiveResponseDb).coerceIn(-24.0, 0.0)
        val recommended = (explicitPreampDb ?: calculatedPreamp).coerceIn(-24.0, 0.0)
        return AutoEqImportResult(
            settings = ParametricEqSettings(
                enabled = bounded.isNotEmpty(),
                preampDb = recommended,
                bands = bounded,
            ),
            recommendedPreampDb = recommended,
            ignoredLines = ignored,
        )
    }
}
