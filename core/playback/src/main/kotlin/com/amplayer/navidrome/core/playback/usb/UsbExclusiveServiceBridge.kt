package com.amplayer.navidrome.core.playback.usb

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import com.amplayer.navidrome.core.playback.PlaybackEngine
import com.amplayer.navidrome.core.playback.PlaybackOutputRoutes

/**
 * Service-side helper keeping [com.amplayer.navidrome.core.playback.PlaybackService] concise
 * while wiring [UsbExclusiveAudioOutputProvider] onto the primary player.
 */
@UnstableApi
internal object UsbExclusiveServiceBridge {

    fun wrapOutputProvider(
        systemProvider: AudioOutputProvider,
        playbackEngine: PlaybackEngine,
        isPrimary: () -> Boolean,
    ): AudioOutputProvider {
        val manager = playbackEngine.usbSessionManager
        return UsbExclusiveAudioOutputProvider(
            systemFallback = systemProvider,
            sessionManager = manager,
            isPrimary = isPrimary,
            routingContextProvider = {
                val settings = playbackEngine.currentPlaybackSettings
                val activeKey = manager.snapshot.value.activeDeviceKey
                UsbExclusiveRoutingContext(
                    dsdOutputMode = settings.resolvedDsdOutputModeForUsb(activeKey),
                    pauseOnDirectOutputFailure = settings.pauseOnDirectOutputFailure,
                    sourceSupportsBitPerfect = playbackEngine.currentSourceSupportsBitPerfect(),
                    hasActiveDspOrEq = settings.dspSettings.hasActiveProcessing && !settings.directBypass,
                    playbackSpeed = playbackEngine.currentEffectivePlaybackSpeed,
                    softwareVolume = playbackEngine.currentPlayerVolume,
                    autoBypassDspForDirectDsd = false,
                )
            },
            onUsbOutputCreated = { output, telemetry ->
                if (isPrimary()) {
                    UsbExclusiveOutputBridge.onUsbStreamTelemetry(telemetry)
                    PlaybackOutputRoutes.onUsbExclusiveTelemetryUpdated(telemetry)
                }
            },
            onUsbOutputTelemetry = { telemetry ->
                if (isPrimary()) {
                    UsbExclusiveOutputBridge.onUsbStreamTelemetry(telemetry)
                    PlaybackOutputRoutes.onUsbExclusiveTelemetryUpdated(telemetry)
                }
            },
            onUsbOutputReleased = {
                if (isPrimary()) {
                    UsbExclusiveOutputBridge.clearActiveStream()
                    PlaybackOutputRoutes.onUsbExclusiveTelemetryCleared()
                }
            },
            onDirectFailurePauseRequested = { result ->
                if (isPrimary()) {
                    playbackEngine.onUsbDirectOutputFailurePauseRequested(result)
                }
            },
        )
    }
}
