package com.amplayer.navidrome.core.playback.usb

import android.content.Context
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.UsbDacDevicePreference
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import com.amplayer.navidrome.core.playback.PlaybackIoCoordinator
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.coroutines.flow.StateFlow

private object NoOpUsbHostGateway : UsbHostGateway {
    override fun listAttachedAudioDevices(): List<UsbAttachedDeviceInfo> = emptyList()
    override fun hasPermission(systemDeviceId: Int): Boolean = false
    override fun requestPermission(systemDeviceId: Int, generation: Long) = Unit
    override fun openDevice(systemDeviceId: Int): UsbDeviceConnectionHandle? = null
    override fun registerListeners(
        onAttached: (UsbAttachedDeviceInfo) -> Unit,
        onDetached: (systemDeviceId: Int) -> Unit,
        onPermissionResult: (systemDeviceId: Int, granted: Boolean, generation: Long) -> Unit,
    ) = Unit
    override fun unregisterListeners() = Unit
}

/**
 * Engine-side collaborator encapsulating USB DAC exclusive lifecycle, settings sync,
 * fail-closed urgent pause, and Plugin-First bit-perfect capability checks.
 */
internal class UsbExclusiveEngineCoordinator(
    gateway: UsbHostGateway?,
    private val ioCoordinator: PlaybackIoCoordinator,
    private val sourceRegistry: SourceRegistry?,
    private val currentSongProvider: () -> Song?,
    private val onRoutingInvalidated: () -> Unit,
    private val onUrgentPausePlayback: (reason: String) -> Unit,
) {
    val sessionManager: UsbExclusiveSessionManager = UsbExclusiveSessionManager(
        gateway = gateway ?: NoOpUsbHostGateway,
        onUrgentPauseRequested = { reason ->
            UsbExclusiveOutputBridge.clearActiveStream()
            onUrgentPausePlayback(reason.wireKey)
        },
    )

    val snapshot: StateFlow<UsbExclusiveSessionSnapshot> get() = sessionManager.snapshot

    init {
        UsbExclusiveOutputBridge.bind(
            manager = sessionManager,
            sourceSupportsBitPerfect = ::currentSourceSupportsBitPerfect,
        )
    }

    fun startMonitoring() = sessionManager.startMonitoring()

    fun stopMonitoringAndRelease() {
        UsbExclusiveOutputBridge.clearActiveStream()
        sessionManager.stopMonitoringAndRelease()
    }

    fun onSettingsUpdated(previous: PlaybackSettings, updated: PlaybackSettings) {
        if (previous.usbExclusiveEnabled != updated.usbExclusiveEnabled ||
            previous.selectedUsbDeviceKey != updated.selectedUsbDeviceKey
        ) {
            sessionManager.setExclusiveEnabled(updated.usbExclusiveEnabled, updated.selectedUsbDeviceKey)
            onRoutingInvalidated()
        } else if (previous.pauseOnDirectOutputFailure != updated.pauseOnDirectOutputFailure) {
            onRoutingInvalidated()
        }
    }

    fun setUsbExclusiveEnabled(enabled: Boolean, currentSettings: PlaybackSettings) {
        ioCoordinator.applySettingsTransform("setUsbExclusiveEnabled($enabled)") {
            it.copy(usbExclusiveEnabled = enabled)
        }
        sessionManager.setExclusiveEnabled(enabled, currentSettings.selectedUsbDeviceKey)
        if (!enabled) UsbExclusiveOutputBridge.clearActiveStream()
        onRoutingInvalidated()
    }

    fun setPauseOnDirectOutputFailure(enabled: Boolean) {
        ioCoordinator.applySettingsTransform("setPauseOnDirectOutputFailure($enabled)") {
            it.copy(pauseOnDirectOutputFailure = enabled)
        }
        onRoutingInvalidated()
    }

    fun selectAndConnectDevice(deviceKey: String?, currentSettings: PlaybackSettings) {
        val cleanKey = UsbSettingsCodec.sanitizeDeviceKey(deviceKey)
        val deviceName = sessionManager.snapshot.value.attachedDevices
            .firstOrNull { it.deviceKey == cleanKey }?.displayName
            ?: cleanKey
        ioCoordinator.applySettingsTransform("selectUsbDevice($cleanKey)") { settings ->
            val updatedPrefs = if (cleanKey != null && deviceName != null) {
                val existing = settings.usbDevicePreferences[cleanKey]
                val pref = (existing ?: UsbDacDevicePreference(
                    deviceKey = cleanKey,
                    displayName = deviceName,
                    exclusiveEnabled = true,
                    preferredDsdMode = settings.dsdOutputMode,
                )).copy(displayName = deviceName, exclusiveEnabled = true)
                settings.usbDevicePreferences + (cleanKey to pref)
            } else {
                settings.usbDevicePreferences
            }
            settings.copy(
                usbExclusiveEnabled = true,
                selectedUsbDeviceKey = cleanKey ?: settings.selectedUsbDeviceKey,
                usbDevicePreferences = updatedPrefs,
            )
        }
        sessionManager.selectAndConnectDevice(cleanKey ?: currentSettings.selectedUsbDeviceKey)
        onRoutingInvalidated()
    }

    fun retryConnection() {
        sessionManager.retryConnection()
        onRoutingInvalidated()
    }

    fun releaseDevice(disableExclusive: Boolean) {
        UsbExclusiveOutputBridge.clearActiveStream()
        sessionManager.releaseDevice(disableExclusive = disableExclusive)
        if (disableExclusive) {
            ioCoordinator.applySettingsTransform("releaseUsbDevice(disable=true)") {
                it.copy(usbExclusiveEnabled = false)
            }
        }
        onRoutingInvalidated()
    }

    fun refreshDevices() = sessionManager.refreshAttachedDevices(autoConnectIfEnabled = false)

    fun acknowledgeVolumeWarning() = sessionManager.acknowledgeVolumeWarning()

    fun updateDevicePreference(preference: UsbDacDevicePreference) {
        ioCoordinator.applySettingsTransform("updateUsbDevicePref(${preference.deviceKey})") {
            it.copy(usbDevicePreferences = it.usbDevicePreferences + (preference.deviceKey to preference))
        }
        onRoutingInvalidated()
    }

    fun onDirectOutputFailurePauseRequested(result: UsbNegotiationResult) {
        UsbExclusiveOutputBridge.clearActiveStream()
        onUrgentPausePlayback(result.fallbackDetail ?: result.fallbackReason.wireKey)
    }

    fun onAudioFocusLost() = sessionManager.onAudioFocusLostWhilePlaying()

    fun onPlaybackStoppedOrDetached() {
        UsbExclusiveOutputBridge.clearActiveStream()
        sessionManager.releaseForIdleOrStop()
    }

    fun currentSourceSupportsBitPerfect(): Boolean {
        val song = currentSongProvider() ?: return true
        val caps = sourceRegistry?.capabilitiesFor(song.serverId) ?: return true
        return caps.supportsBitPerfectOutput && !caps.isDelegatedDrm
    }

    fun isUsbExclusiveSwitchNeeded(
        previous: PlaybackSettings,
        updated: PlaybackSettings,
    ): Boolean = previous.usbExclusiveEnabled != updated.usbExclusiveEnabled ||
        previous.selectedUsbDeviceKey != updated.selectedUsbDeviceKey ||
        previous.pauseOnDirectOutputFailure != updated.pauseOnDirectOutputFailure ||
        previous.usbDevicePreferences != updated.usbDevicePreferences

    fun resolveEffectiveDsdMode(settings: PlaybackSettings): DsdOutputMode =
        settings.resolvedDsdOutputModeForUsb(sessionManager.snapshot.value.activeDeviceKey)

    companion object {
        fun createAndroidGateway(context: Context): UsbHostGateway = AndroidUsbHostGateway(context.applicationContext)
    }
}
