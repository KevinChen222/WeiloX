package com.amplayer.navidrome.core.playback.usb

import android.media.AudioDeviceInfo
import androidx.media3.common.C
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import com.amplayer.navidrome.core.playback.PlaybackOutputDevice
import com.amplayer.navidrome.core.playback.PlaybackPcmEncoding
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.media.dsd.DopGateDecision
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Runtime coordinator bridging [UsbExclusiveSessionManager] and [UsbExclusiveAudioOutput]
 * with [PlaybackOutputRoutes], DSP bypass controllers, and Signal Path telemetry without
 * inflating baselined files.
 */
object UsbExclusiveOutputBridge {
    private val _activeStream = MutableStateFlow<UsbExclusiveStreamTelemetry?>(null)
    val activeStream: StateFlow<UsbExclusiveStreamTelemetry?> = _activeStream.asStateFlow()

    @Volatile private var sessionManager: UsbExclusiveSessionManager? = null
    @Volatile private var sourceSupportsBitPerfectProvider: (() -> Boolean)? = null
    @Volatile private var activeDirectDsdOrDopFlag: Boolean = false
    @Volatile private var lastFallbackReason: UsbFallbackReason = UsbFallbackReason.NONE
    @Volatile private var lastFallbackDetail: String? = null

    /**
     * True whenever USB DAC Exclusive Native DSD or DoP direct transport is active and
     * software volume, PEQ, ReplayGain, speed, play/pause fade, and crossfade MUST be bypassed.
     */
    val isDirectDsdOrDopActive: Boolean
        get() = activeDirectDsdOrDopFlag

    fun bind(
        manager: UsbExclusiveSessionManager,
        sourceSupportsBitPerfect: () -> Boolean,
    ) {
        sessionManager = manager
        sourceSupportsBitPerfectProvider = sourceSupportsBitPerfect
    }

    fun unbind() {
        sessionManager = null
        sourceSupportsBitPerfectProvider = null
        clearActiveStream()
    }

    fun onUsbStreamTelemetry(telemetry: UsbExclusiveStreamTelemetry) {
        _activeStream.value = telemetry
        activeDirectDsdOrDopFlag = telemetry.routeKind == UsbNegotiatedRouteKind.USB_NATIVE_DSD ||
            telemetry.routeKind == UsbNegotiatedRouteKind.USB_DOP
        lastFallbackReason = telemetry.fallbackReason
        lastFallbackDetail = telemetry.fallbackDetail
    }

    fun clearActiveStream() {
        _activeStream.value = null
        activeDirectDsdOrDopFlag = false
        lastFallbackReason = UsbFallbackReason.NONE
        lastFallbackDetail = null
    }

    fun isUsbExclusiveReady(): Boolean = sessionManager?.snapshot?.value?.isReadyForExclusiveAudio == true

    fun currentSessionSnapshot(): UsbExclusiveSessionSnapshot =
        sessionManager?.snapshot?.value ?: UsbExclusiveSessionSnapshot()

    fun currentFallbackDetail(): String? = lastFallbackDetail

    internal fun evaluateUsbDopGateOrNull(
        dsdSampleRateHz: Int,
        settings: PlaybackSettings,
        playerVolume: Float,
    ): DopGateDecision? {
        val snap = sessionManager?.snapshot?.value ?: return null
        if (!snap.enabled) return null

        val sourceBitPerfect = sourceSupportsBitPerfectProvider?.invoke() ?: true
        val effectiveDsdMode = settings.resolvedDsdOutputModeForUsb(snap.activeDeviceKey)
        val hasDsp = settings.dspSettings.hasActiveProcessing && !settings.directBypass

        val result = UsbDirectOutputNegotiator.negotiate(
            UsbNegotiationRequest(
                isDsdSource = true,
                sourceSampleRateHz = dsdSampleRateHz,
                sourceChannelCount = 2,
                sourceBitDepth = 1,
                capabilities = snap.capabilities,
                connectionState = snap.state,
                dsdOutputMode = effectiveDsdMode,
                pauseOnDirectOutputFailure = settings.pauseOnDirectOutputFailure,
                sourceSupportsBitPerfect = sourceBitPerfect,
                hasActiveDspOrEq = hasDsp,
                playbackSpeed = settings.playbackSpeed,
                softwareVolume = playerVolume,
                autoBypassDspForDirectDsd = false,
            ),
        )

        lastFallbackReason = result.fallbackReason
        lastFallbackDetail = result.fallbackDetail
        UsbAudioDiagnosticsBridge.recordNegotiation(snap.activeDeviceKey, result)

        return when (result.routeKind) {
            UsbNegotiatedRouteKind.USB_NATIVE_DSD -> {
                activeDirectDsdOrDopFlag = true
                DopGateDecision(
                    allowed = true,
                    targetSampleRateHz = dsdSampleRateHz / 16,
                    targetPcmEncoding = C.ENCODING_PCM_32BIT,
                    deliveryMode = DsdDeliveryMode.NATIVE_DSD,
                    reason = "USB Exclusive Native DSD (${dsdSampleRateHz} Hz)",
                )
            }
            UsbNegotiatedRouteKind.USB_DOP -> {
                activeDirectDsdOrDopFlag = true
                val targetEnc = if (result.wireBitDepth >= 32) C.ENCODING_PCM_32BIT else C.ENCODING_PCM_24BIT
                DopGateDecision(
                    allowed = true,
                    targetSampleRateHz = result.wireSampleRateHz,
                    targetPcmEncoding = targetEnc,
                    deliveryMode = DsdDeliveryMode.DOP,
                    reason = "USB Exclusive DoP (${UsbDirectOutputNegotiator.formatKhz(result.wireSampleRateHz)})",
                )
            }
            else -> {
                activeDirectDsdOrDopFlag = false
                DopGateDecision(
                    allowed = false,
                    deliveryMode = DsdDeliveryMode.DSD_TO_PCM,
                    reason = result.fallbackDetail ?: result.fallbackReason.wireKey,
                )
            }
        }
    }

    internal fun overlaySnapshot(base: PlaybackOutputDevice?): PlaybackOutputDevice? {
        val stream = _activeStream.value
        val snap = sessionManager?.snapshot?.value
        if (stream != null) {
            val wireEncoding = when (stream.wireBitDepth) {
                16 -> PlaybackPcmEncoding.PCM_16_BIT
                24 -> PlaybackPcmEncoding.PCM_24_BIT
                else -> PlaybackPcmEncoding.PCM_32_BIT
            }
            return (base ?: PlaybackOutputDevice(
                type = AudioDeviceInfo.TYPE_USB_DEVICE,
                productName = stream.deviceName,
                category = AudioDeviceCategory.USB_DAC,
            )).copy(
                type = AudioDeviceInfo.TYPE_USB_DEVICE,
                productName = stream.deviceName,
                category = AudioDeviceCategory.USB_DAC,
                backendKind = OutputBackendKind.USB_EXCLUSIVE,
                xRunCount = stream.xRunCount,
                hardwareSampleRateHz = stream.wireSampleRateHz,
                hardwarePcmEncoding = wireEncoding,
                negotiatedSampleRateHz = stream.wireSampleRateHz,
                negotiatedPcmEncoding = wireEncoding,
                dopFallbackReason = stream.fallbackDetail ?: lastFallbackDetail ?: base?.dopFallbackReason,
            )
        }
        if (snap != null && snap.enabled && lastFallbackDetail != null && base != null) {
            return base.copy(dopFallbackReason = lastFallbackDetail)
        }
        return base
    }
}
