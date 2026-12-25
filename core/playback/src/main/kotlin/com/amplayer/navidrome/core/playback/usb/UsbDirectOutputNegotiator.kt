package com.amplayer.navidrome.core.playback.usb

import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import kotlin.math.abs

enum class UsbNegotiatedRouteKind {
    USB_NATIVE_DSD,
    USB_DOP,
    USB_PCM,
    PAUSE_ON_DIRECT_FAILURE,
    SYSTEM_FALLBACK,
}

data class UsbNegotiationRequest(
    val isDsdSource: Boolean,
    val sourceSampleRateHz: Int,
    val sourceChannelCount: Int,
    val sourceBitDepth: Int,
    val capabilities: UsbDacCapabilities?,
    val connectionState: UsbExclusiveConnectionState,
    val dsdOutputMode: DsdOutputMode = DsdOutputMode.AUTO,
    val pauseOnDirectOutputFailure: Boolean = false,
    val sourceSupportsBitPerfect: Boolean = true,
    val hasActiveDspOrEq: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val softwareVolume: Float = 1.0f,
    val isOffload: Boolean = false,
    val isTunneling: Boolean = false,
    val autoBypassDspForDirectDsd: Boolean = false,
)

data class UsbNegotiationResult(
    val routeKind: UsbNegotiatedRouteKind,
    val dsdDeliveryMode: DsdDeliveryMode,
    val altSetting: UsbAudioAltSetting? = null,
    val wireSampleRateHz: Int = 0,
    val wireBitDepth: Int = 0,
    val wireChannels: Int = 0,
    val isBitPerfect: Boolean = false,
    val requiresDspAndGainBypass: Boolean = false,
    val dacLockStatusKnown: Boolean = false,
    val fallbackReason: UsbFallbackReason = UsbFallbackReason.NONE,
    val fallbackDetail: String? = null,
) {
    val isUsbExclusiveActive: Boolean
        get() = routeKind == UsbNegotiatedRouteKind.USB_NATIVE_DSD ||
            routeKind == UsbNegotiatedRouteKind.USB_DOP ||
            routeKind == UsbNegotiatedRouteKind.USB_PCM

    val isDirectDsdOrDop: Boolean
        get() = routeKind == UsbNegotiatedRouteKind.USB_NATIVE_DSD ||
            routeKind == UsbNegotiatedRouteKind.USB_DOP
}

/**
 * Strict fail-closed USB DAC direct output policy negotiator.
 *
 * Key safety invariants:
 * - Unknown / unverified DACs NEVER activate DoP even if they support 176.4/352.8 kHz PCM.
 * - USB Exclusive ownership is tracked independently from Bit-Perfect status.
 * - Active Native DSD / DoP always demands fail-closed bypass of software EQ/DSP, ReplayGain,
 *   software volume, playback speed, play/pause fade, and crossfade/Automix.
 * - Plugin/source `supportsBitPerfectOutput == false` gracefully degrades to safe PCM/system path.
 */
object UsbDirectOutputNegotiator {

    fun negotiate(request: UsbNegotiationRequest): UsbNegotiationResult {
        when (request.connectionState) {
            UsbExclusiveConnectionState.BUSY_BY_OTHER_APP -> {
                return systemFallback(
                    isDsdSource = request.isDsdSource,
                    reason = UsbFallbackReason.USB_INTERFACE_BUSY,
                    detail = "USB interface busy",
                )
            }
            UsbExclusiveConnectionState.PERMISSION_REQUIRED -> {
                return systemFallback(
                    isDsdSource = request.isDsdSource,
                    reason = UsbFallbackReason.USB_PERMISSION_REQUIRED,
                    detail = "USB permission required",
                )
            }
            UsbExclusiveConnectionState.DISABLED,
            UsbExclusiveConnectionState.RELEASED,
            UsbExclusiveConnectionState.ERROR,
            -> {
                return systemFallback(
                    isDsdSource = request.isDsdSource,
                    reason = UsbFallbackReason.USB_DISCONNECTED,
                    detail = "USB DAC not connected",
                )
            }
            UsbExclusiveConnectionState.AUTHORIZED,
            UsbExclusiveConnectionState.CONNECTED,
            UsbExclusiveConnectionState.PLAYING,
            -> Unit
        }

        val caps = request.capabilities ?: return systemFallback(
            isDsdSource = request.isDsdSource,
            reason = UsbFallbackReason.USB_DISCONNECTED,
            detail = "USB DAC capabilities unavailable",
        )

        if (!request.isDsdSource) {
            return negotiatePcmOnUsb(request, caps)
        }
        return negotiateDsdOnUsb(request, caps)
    }

    private fun negotiatePcmOnUsb(
        request: UsbNegotiationRequest,
        caps: UsbDacCapabilities,
    ): UsbNegotiationResult {
        val channels = request.sourceChannelCount.coerceAtLeast(1)
        val preferredBits = request.sourceBitDepth.coerceIn(16, 32)
        val selection = caps.selectPcmAltSetting(
            targetRateHz = request.sourceSampleRateHz,
            channels = channels,
            preferredBitDepth = preferredBits,
        ) ?: return systemFallback(
            isDsdSource = false,
            reason = UsbFallbackReason.UNSUPPORTED_SAMPLE_RATE,
            detail = "Device does not support ${formatKhz(request.sourceSampleRateHz)}",
        )

        val (alt, chosenRate) = selection
        val exactRate = chosenRate == request.sourceSampleRateHz
        val bitDepthOk = alt.bitResolution >= preferredBits
        val unitySpeed = abs(request.playbackSpeed - 1.0f) <= 1e-5f
        val unityVolume = abs(request.softwareVolume - 1.0f) <= 1e-5f
        val bitPerfect = request.sourceSupportsBitPerfect &&
            exactRate &&
            bitDepthOk &&
            !request.hasActiveDspOrEq &&
            unitySpeed &&
            unityVolume &&
            !request.isOffload &&
            !request.isTunneling

        val reason = when {
            !request.sourceSupportsBitPerfect -> UsbFallbackReason.SOURCE_NOT_BIT_PERFECT
            !exactRate -> UsbFallbackReason.UNSUPPORTED_SAMPLE_RATE
            !bitDepthOk -> UsbFallbackReason.UNSUPPORTED_BIT_DEPTH
            request.hasActiveDspOrEq -> UsbFallbackReason.EQ_OR_DSP_ENABLED
            !unitySpeed -> UsbFallbackReason.PLAYBACK_SPEED_NON_UNITY
            !unityVolume -> UsbFallbackReason.SOFTWARE_VOLUME_NON_UNITY
            else -> UsbFallbackReason.NONE
        }
        val detail = when (reason) {
            UsbFallbackReason.UNSUPPORTED_SAMPLE_RATE ->
                "Device does not support ${formatKhz(request.sourceSampleRateHz)}"
            UsbFallbackReason.EQ_OR_DSP_ENABLED -> "EQ enabled; software processing active"
            else -> null
        }

        return UsbNegotiationResult(
            routeKind = UsbNegotiatedRouteKind.USB_PCM,
            dsdDeliveryMode = DsdDeliveryMode.NONE,
            altSetting = alt,
            wireSampleRateHz = chosenRate,
            wireBitDepth = alt.bitResolution,
            wireChannels = alt.channels,
            isBitPerfect = bitPerfect,
            requiresDspAndGainBypass = false,
            dacLockStatusKnown = true,
            fallbackReason = reason,
            fallbackDetail = detail,
        )
    }

    private fun negotiateDsdOnUsb(
        request: UsbNegotiationRequest,
        caps: UsbDacCapabilities,
    ): UsbNegotiationResult {
        val channels = request.sourceChannelCount.coerceAtLeast(1)
        val dsdRate = request.sourceSampleRateHz
        val dopCarrierHz = if (dsdRate > 0 && dsdRate % 16 == 0) dsdRate / 16 else 0

        if (request.dsdOutputMode == DsdOutputMode.ALWAYS_PCM) {
            return fallbackDsdToUsbPcm(
                request = request,
                caps = caps,
                reason = UsbFallbackReason.USER_SELECTED_ALWAYS_PCM,
                detail = "DSD output set to Always PCM",
                allowPauseOnFailure = false,
            )
        }

        if (!request.sourceSupportsBitPerfect) {
            return fallbackDsdToUsbPcm(
                request = request,
                caps = caps,
                reason = UsbFallbackReason.SOURCE_NOT_BIT_PERFECT,
                detail = "Source does not allow bit-perfect output",
                allowPauseOnFailure = false,
            )
        }

        if (request.hasActiveDspOrEq && !request.autoBypassDspForDirectDsd) {
            return fallbackDsdToUsbPcm(
                request = request,
                caps = caps,
                reason = UsbFallbackReason.EQ_OR_DSP_ENABLED,
                detail = "EQ enabled; converted to PCM",
                allowPauseOnFailure = request.dsdOutputMode != DsdOutputMode.AUTO,
            )
        }

        if (abs(request.playbackSpeed - 1.0f) > 1e-5f && !request.autoBypassDspForDirectDsd) {
            return fallbackDsdToUsbPcm(
                request = request,
                caps = caps,
                reason = UsbFallbackReason.PLAYBACK_SPEED_NON_UNITY,
                detail = "Playback speed != 1.0x; converted to PCM",
                allowPauseOnFailure = request.dsdOutputMode != DsdOutputMode.AUTO,
            )
        }

        if (abs(request.softwareVolume - 1.0f) > 1e-5f && !request.autoBypassDspForDirectDsd) {
            return fallbackDsdToUsbPcm(
                request = request,
                caps = caps,
                reason = UsbFallbackReason.SOFTWARE_VOLUME_NON_UNITY,
                detail = "Software volume attenuated; converted to PCM",
                allowPauseOnFailure = request.dsdOutputMode != DsdOutputMode.AUTO,
            )
        }

        val tryNativeFirst = request.dsdOutputMode == DsdOutputMode.AUTO ||
            request.dsdOutputMode == DsdOutputMode.PREFER_NATIVE_DSD

        if (tryNativeFirst) {
            val nativeAlt = caps.selectNativeDsdAltSetting(dsdRate, channels)
            if (nativeAlt != null) {
                return UsbNegotiationResult(
                    routeKind = UsbNegotiatedRouteKind.USB_NATIVE_DSD,
                    dsdDeliveryMode = DsdDeliveryMode.NATIVE_DSD,
                    altSetting = nativeAlt,
                    wireSampleRateHz = dsdRate / 32,
                    wireBitDepth = 32,
                    wireChannels = nativeAlt.channels,
                    isBitPerfect = true,
                    requiresDspAndGainBypass = true,
                    dacLockStatusKnown = true,
                    fallbackReason = UsbFallbackReason.NONE,
                )
            }
        }

        // Try verified DoP (for AUTO, PREFER_NATIVE_DSD fallback, or PREFER_DOP).
        val dopAlt = caps.selectDopAltSetting(dsdRate, channels)
        if (dopAlt != null && dopCarrierHz >= 176_400) {
            return UsbNegotiationResult(
                routeKind = UsbNegotiatedRouteKind.USB_DOP,
                dsdDeliveryMode = DsdDeliveryMode.DOP,
                altSetting = dopAlt,
                wireSampleRateHz = dopCarrierHz,
                wireBitDepth = dopAlt.bitResolution,
                wireChannels = dopAlt.channels,
                isBitPerfect = true,
                requiresDspAndGainBypass = true,
                dacLockStatusKnown = caps.dacLockStatusReadable,
                fallbackReason = UsbFallbackReason.NONE,
            )
        }

        // Determine exact honest reason why direct DSD / DoP could not activate.
        val reasonAndDetail = when {
            !caps.verifiedDopCapable ->
                UsbFallbackReason.DAC_UNVERIFIED_FOR_DOP to "DAC unverified for DoP"
            dopCarrierHz <= 0 || !caps.pcmAltSettings.any { it.supportsSampleRate(dopCarrierHz) } ->
                UsbFallbackReason.UNSUPPORTED_SAMPLE_RATE to "Device does not support ${formatKhz(dopCarrierHz)}"
            else ->
                UsbFallbackReason.UNSUPPORTED_BIT_DEPTH to "DAC lacks >=24-bit PCM support for DoP"
        }

        val strictDirectRequested = request.dsdOutputMode == DsdOutputMode.PREFER_NATIVE_DSD ||
            request.dsdOutputMode == DsdOutputMode.PREFER_DOP

        return fallbackDsdToUsbPcm(
            request = request,
            caps = caps,
            reason = reasonAndDetail.first,
            detail = reasonAndDetail.second,
            allowPauseOnFailure = strictDirectRequested,
        )
    }

    private fun fallbackDsdToUsbPcm(
        request: UsbNegotiationRequest,
        caps: UsbDacCapabilities,
        reason: UsbFallbackReason,
        detail: String,
        allowPauseOnFailure: Boolean,
    ): UsbNegotiationResult {
        if (allowPauseOnFailure && request.pauseOnDirectOutputFailure) {
            return UsbNegotiationResult(
                routeKind = UsbNegotiatedRouteKind.PAUSE_ON_DIRECT_FAILURE,
                dsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
                isBitPerfect = false,
                requiresDspAndGainBypass = false,
                dacLockStatusKnown = false,
                fallbackReason = reason,
                fallbackDetail = detail,
            )
        }

        // Convert DSD to PCM on the SAME USB DAC (never auto-blasting system speaker).
        val targetPcmHz = when {
            request.sourceSampleRateHz >= 5_644_800 && caps.supportedPcmSampleRatesHz.contains(176_400) -> 176_400
            caps.supportedPcmSampleRatesHz.contains(88_200) -> 88_200
            else -> 88_200
        }
        val selection = caps.selectPcmAltSetting(
            targetRateHz = targetPcmHz,
            channels = request.sourceChannelCount.coerceAtLeast(1),
            preferredBitDepth = 24,
        ) ?: return systemFallback(
            isDsdSource = true,
            reason = reason,
            detail = detail,
        )

        val (alt, chosenRate) = selection
        return UsbNegotiationResult(
            routeKind = UsbNegotiatedRouteKind.USB_PCM,
            dsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
            altSetting = alt,
            wireSampleRateHz = chosenRate,
            wireBitDepth = alt.bitResolution,
            wireChannels = alt.channels,
            isBitPerfect = false,
            requiresDspAndGainBypass = false,
            dacLockStatusKnown = true,
            fallbackReason = reason,
            fallbackDetail = detail,
        )
    }

    private fun systemFallback(
        isDsdSource: Boolean,
        reason: UsbFallbackReason,
        detail: String,
    ): UsbNegotiationResult = UsbNegotiationResult(
        routeKind = UsbNegotiatedRouteKind.SYSTEM_FALLBACK,
        dsdDeliveryMode = if (isDsdSource) DsdDeliveryMode.DSD_TO_PCM else DsdDeliveryMode.NONE,
        isBitPerfect = false,
        requiresDspAndGainBypass = false,
        dacLockStatusKnown = false,
        fallbackReason = reason,
        fallbackDetail = detail,
    )

    fun formatKhz(rateHz: Int): String = when {
        rateHz <= 0 -> "0 kHz"
        rateHz % 1000 == 0 -> "${rateHz / 1000} kHz"
        else -> "${rateHz / 1000.0} kHz"
    }
}
