package com.amplayer.navidrome.core.playback.usb

import java.util.Locale

enum class UsbAudioClassVersion(val wireKey: String) {
    UAC1("uac1"),
    UAC2("uac2"),
}

enum class UsbAudioFormatKind {
    PCM,
    PCM_BIG_ENDIAN,
    NATIVE_DSD_BE,
    NATIVE_DSD_LE,
}

enum class UsbSyncType {
    NONE,
    ASYNCHRONOUS,
    ADAPTIVE,
    SYNCHRONOUS,
}

data class UsbIsoEndpointSpec(
    val address: Int,
    val maxPacketSize: Int,
    val interval: Int,
    val syncType: UsbSyncType = UsbSyncType.ASYNCHRONOUS,
    val feedbackEndpointAddress: Int = 0,
    val feedbackMaxPacketSize: Int = 0,
) {
    val hasExplicitFeedback: Boolean
        get() = feedbackEndpointAddress != 0 && feedbackMaxPacketSize >= 3
}

data class UsbAudioClockSource(
    val clockId: Int,
    val attributes: Int,
    val hasFrequencyControl: Boolean,
    val sampleRatesHz: List<Int> = emptyList(),
)

data class UsbAudioAltSetting(
    val interfaceNumber: Int,
    val alternateSetting: Int,
    val uacVersion: UsbAudioClassVersion,
    val formatKind: UsbAudioFormatKind,
    val channels: Int,
    val subframeSizeBytes: Int,
    val bitResolution: Int,
    val terminalLink: Int = 0,
    val clockSourceId: Int = 0,
    val sampleRatesHz: List<Int> = emptyList(),
    val isContinuousSampleRate: Boolean = false,
    val minSampleRateHz: Int = 0,
    val maxSampleRateHz: Int = 0,
    val outEndpoint: UsbIsoEndpointSpec? = null,
    val rawFormatTag: Long = 0L,
    val isExplicitNativeDsd: Boolean = false,
) {
    val isPcmInteger: Boolean
        get() = formatKind == UsbAudioFormatKind.PCM && subframeSizeBytes in 2..4 && bitResolution in 16..32

    val isNativeDsd: Boolean
        get() = isExplicitNativeDsd &&
            (formatKind == UsbAudioFormatKind.NATIVE_DSD_BE || formatKind == UsbAudioFormatKind.NATIVE_DSD_LE) &&
            subframeSizeBytes == 4 &&
            bitResolution == 32

    fun supportsSampleRate(rateHz: Int): Boolean {
        if (rateHz <= 0) return false
        if (rateHz in sampleRatesHz) return true
        return isContinuousSampleRate && rateHz in minSampleRateHz..maxSampleRateHz
    }

    /**
     * Native 32-bit raw DSD transports 32 1-bit DSD samples per channel per USB frame,
     * so DSD64 (2.8224 MHz) uses an 88.2 kHz USB frame clock, DSD128 uses 176.4 kHz, etc.
     */
    fun supportsDsdBitRate(dsdBitRateHz: Int): Boolean {
        if (!isNativeDsd || dsdBitRateHz <= 0 || dsdBitRateHz % 32 != 0) return false
        return supportsSampleRate(dsdBitRateHz / 32)
    }
}

data class UsbDacCapabilities(
    val deviceKey: String,
    val displayName: String,
    val vendorId: Int,
    val productId: Int,
    val uacVersion: UsbAudioClassVersion,
    val controlInterfaceNumber: Int,
    val clockSources: List<UsbAudioClockSource> = emptyList(),
    val altSettings: List<UsbAudioAltSetting> = emptyList(),
    val verifiedDopCapable: Boolean = false,
    val dacLockStatusReadable: Boolean = false,
) {
    val pcmAltSettings: List<UsbAudioAltSetting>
        get() = altSettings.filter { it.isPcmInteger && it.outEndpoint != null }

    val nativeDsdAltSettings: List<UsbAudioAltSetting>
        get() = altSettings.filter { it.isNativeDsd && it.outEndpoint != null }

    val supportedPcmSampleRatesHz: List<Int>
        get() = pcmAltSettings.flatMap { it.sampleRatesHz }.distinct().sorted()

    val supportedPcmBitDepths: List<Int>
        get() = pcmAltSettings.map { it.bitResolution }.distinct().sorted()

    val maxPcmSampleRateHz: Int
        get() = pcmAltSettings.maxOfOrNull { alt ->
            maxOf(alt.sampleRatesHz.maxOrNull() ?: 0, if (alt.isContinuousSampleRate) alt.maxSampleRateHz else 0)
        } ?: 0

    val supportsVerifiedNativeDsd: Boolean
        get() = nativeDsdAltSettings.isNotEmpty()

    /**
     * DoP support is NEVER inferred solely from 176.4/352.8 kHz PCM capability.
     * It requires explicit device verification plus >=24-bit integer PCM at >=176.4 kHz.
     */
    val supportsVerifiedDop: Boolean
        get() = verifiedDopCapable &&
            pcmAltSettings.any { alt ->
                alt.bitResolution >= 24 &&
                    alt.subframeSizeBytes >= 3 &&
                    alt.supportsSampleRate(176_400)
            }

    fun supportsDopForDsdRate(dsdBitRateHz: Int, channels: Int): Boolean {
        if (!verifiedDopCapable || dsdBitRateHz <= 0 || dsdBitRateHz % 16 != 0) return false
        val carrierHz = dsdBitRateHz / 16
        if (carrierHz < 176_400) return false
        return selectDopAltSetting(dsdBitRateHz, channels) != null
    }

    fun selectNativeDsdAltSetting(dsdBitRateHz: Int, channels: Int): UsbAudioAltSetting? =
        nativeDsdAltSettings
            .filter { it.channels >= channels && it.supportsDsdBitRate(dsdBitRateHz) }
            .minByOrNull { it.channels - channels }

    fun selectDopAltSetting(dsdBitRateHz: Int, channels: Int): UsbAudioAltSetting? {
        if (!verifiedDopCapable || dsdBitRateHz <= 0 || dsdBitRateHz % 16 != 0) return null
        val carrierHz = dsdBitRateHz / 16
        if (carrierHz < 176_400) return null
        return pcmAltSettings
            .filter {
                it.channels >= channels &&
                    it.bitResolution >= 24 &&
                    it.subframeSizeBytes >= 3 &&
                    it.supportsSampleRate(carrierHz)
            }
            .sortedWith(
                compareBy<UsbAudioAltSetting> { it.channels - channels }
                    .thenByDescending { it.bitResolution }
                    .thenByDescending { it.subframeSizeBytes },
            )
            .firstOrNull()
    }

    fun selectPcmAltSetting(
        targetRateHz: Int,
        channels: Int,
        preferredBitDepth: Int,
    ): Pair<UsbAudioAltSetting, Int>? {
        val candidates = pcmAltSettings.filter { it.channels >= channels }
        if (candidates.isEmpty()) return null

        val exactRateMatches = candidates.filter { it.supportsSampleRate(targetRateHz) }
        if (exactRateMatches.isNotEmpty()) {
            val chosen = exactRateMatches
                .sortedWith(
                    compareBy<UsbAudioAltSetting> { it.channels - channels }
                        .thenByDescending { it.bitResolution >= preferredBitDepth }
                        .thenByDescending { it.bitResolution }
                        .thenByDescending { it.subframeSizeBytes },
                )
                .first()
            return chosen to targetRateHz
        }

        // Fall back to the nearest supported integer PCM rate in the same clock family when possible.
        val sameFamily = targetRateHz % 44_100 == 0
        var bestAlt: UsbAudioAltSetting? = null
        var bestRate = 0
        var bestScore = Long.MAX_VALUE
        for (alt in candidates) {
            val rates = alt.sampleRatesHz.ifEmpty {
                STANDARD_PCM_RATES.filter { alt.supportsSampleRate(it) }
            }
            for (rate in rates) {
                val familyPenalty = if ((rate % 44_100 == 0) == sameFamily) 0L else 1_000_000L
                val distance = kotlin.math.abs(rate - targetRateHz).toLong()
                val downPenalty = if (rate < targetRateHz) 100_000L else 0L
                val bitPenalty = if (alt.bitResolution >= preferredBitDepth) 0L else 50_000L
                val score = familyPenalty + downPenalty + bitPenalty + distance
                if (score < bestScore) {
                    bestScore = score
                    bestAlt = alt
                    bestRate = rate
                }
            }
        }
        return if (bestAlt != null && bestRate > 0) bestAlt to bestRate else null
    }

    companion object {
        val STANDARD_PCM_RATES: List<Int> = listOf(
            44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000, 705_600, 768_000,
        )
    }
}

enum class UsbFallbackReason(val wireKey: String) {
    NONE("none"),
    DAC_UNVERIFIED_FOR_DOP("dac_unverified_for_dop"),
    UNSUPPORTED_SAMPLE_RATE("unsupported_sample_rate"),
    UNSUPPORTED_BIT_DEPTH("unsupported_bit_depth"),
    EQ_OR_DSP_ENABLED("eq_or_dsp_enabled"),
    USB_INTERFACE_BUSY("usb_interface_busy"),
    USB_PERMISSION_REQUIRED("usb_permission_required"),
    USB_PERMISSION_DENIED("usb_permission_denied"),
    USB_DISCONNECTED("usb_disconnected"),
    SOURCE_NOT_BIT_PERFECT("source_not_bit_perfect"),
    PLAYBACK_SPEED_NON_UNITY("playback_speed_non_unity"),
    SOFTWARE_VOLUME_NON_UNITY("software_volume_non_unity"),
    USER_SELECTED_ALWAYS_PCM("user_selected_always_pcm"),
    STREAM_OPEN_FAILED("stream_open_failed"),
    AUDIO_FOCUS_LOST("audio_focus_lost"),
}

data class UsbDacQuirk(
    val verifiedDopCapable: Boolean = false,
    val nativeDsdLittleEndian: Boolean = false,
)

/**
 * Clean-room registry of explicitly verified USB DAC hardware quirks keyed solely by VID/PID.
 * Unknown hardware ALWAYS resolves to `verifiedDopCapable = false` so DoP is never guessed.
 */
object UsbDacCatalog {
    private val knownDevices: Map<Long, UsbDacQuirk> = mapOf(
        vidPidKey(0x20B1, 0x3008) to UsbDacQuirk(verifiedDopCapable = true),
        vidPidKey(0x20B1, 0x300A) to UsbDacQuirk(verifiedDopCapable = true),
        vidPidKey(0x20B1, 0x000A) to UsbDacQuirk(verifiedDopCapable = true),
        vidPidKey(0x152A, 0x8750) to UsbDacQuirk(verifiedDopCapable = true),
        vidPidKey(0x152A, 0x85DF) to UsbDacQuirk(verifiedDopCapable = true),
        vidPidKey(0x2972, 0x0047) to UsbDacQuirk(verifiedDopCapable = true),
        vidPidKey(0x2972, 0x0053) to UsbDacQuirk(verifiedDopCapable = true),
        vidPidKey(0x2FC6, 0xF001) to UsbDacQuirk(verifiedDopCapable = true),
        vidPidKey(0x3302, 0x0001) to UsbDacQuirk(verifiedDopCapable = true),
        vidPidKey(0x0D8C, 0x013C) to UsbDacQuirk(verifiedDopCapable = false),
    )

    fun lookup(vendorId: Int, productId: Int): UsbDacQuirk =
        knownDevices[vidPidKey(vendorId, productId)] ?: UsbDacQuirk(verifiedDopCapable = false)

    fun buildPrivacySafeDeviceKey(
        vendorId: Int,
        productId: Int,
        uacVersion: UsbAudioClassVersion = UsbAudioClassVersion.UAC2,
    ): String = String.format(
        Locale.ROOT,
        "usb:%04x:%04x:%s",
        vendorId and 0xFFFF,
        productId and 0xFFFF,
        uacVersion.wireKey,
    )

    private fun vidPidKey(vendorId: Int, productId: Int): Long =
        ((vendorId.toLong() and 0xFFFFL) shl 16) or (productId.toLong() and 0xFFFFL)
}
