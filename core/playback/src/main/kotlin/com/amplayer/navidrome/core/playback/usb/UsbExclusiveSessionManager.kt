package com.amplayer.navidrome.core.playback.usb

import com.amplayer.navidrome.core.model.UsbDeviceSummary
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UsbExclusiveSessionSnapshot(
    val enabled: Boolean = false,
    val state: UsbExclusiveConnectionState = UsbExclusiveConnectionState.DISABLED,
    val attachedDevices: List<UsbDeviceSummary> = emptyList(),
    val selectedDeviceKey: String? = null,
    val activeDeviceKey: String? = null,
    val activeDeviceName: String? = null,
    val capabilities: UsbDacCapabilities? = null,
    val lastFallbackReason: UsbFallbackReason = UsbFallbackReason.NONE,
    val lastErrorMessage: String? = null,
    val sessionGeneration: Long = 0L,
    val permissionDeniedByUser: Boolean = false,
    val volumeWarningAcknowledged: Boolean = false,
) {
    val isReadyForExclusiveAudio: Boolean
        get() = enabled && capabilities != null &&
            (state == UsbExclusiveConnectionState.CONNECTED || state == UsbExclusiveConnectionState.PLAYING)
}

/**
 * Owns the USB DAC exclusive lifecycle, permission negotiation, non-forcing interface claiming,
 * sample-rate control transfers, monotonic callback generation guards, and clean release.
 *
 * Strict invariants:
 * - Default OFF: never claims a DAC unless `usbExclusiveEnabled` is explicitly enabled.
 * - One-shot permission denial memory: refusing permission never triggers repeated dialog spam.
 * - Never force-steals a busy interface (`claimInterface(force = false)` -> `BUSY_BY_OTHER_APP`).
 * - Detach, permission revocation, or audio focus loss immediately invokes [onUrgentPauseRequested]
 *   to preserve position and prevent accidental playback through phone speakers.
 */
class UsbExclusiveSessionManager(
    private val gateway: UsbHostGateway,
    private val onUrgentPauseRequested: (UsbFallbackReason) -> Unit = {},
) {
    private val lock = Any()
    private val generationCounter = AtomicLong(0L)
    private val deniedPermissionDeviceKeys = HashSet<String>()

    private var activeSystemDeviceId: Int? = null
    private var activeConnection: UsbDeviceConnectionHandle? = null
    private var claimedControlInterface: Int? = null
    private var claimedStreamingInterface: Int? = null
    private var listenersRegistered: Boolean = false

    private val _snapshot = MutableStateFlow(UsbExclusiveSessionSnapshot())
    val snapshot: StateFlow<UsbExclusiveSessionSnapshot> = _snapshot.asStateFlow()

    val currentGeneration: Long
        get() = generationCounter.get()

    fun startMonitoring() {
        synchronized(lock) {
            if (listenersRegistered) return
            listenersRegistered = true
            gateway.registerListeners(
                onAttached = ::handleDeviceAttached,
                onDetached = ::handleDeviceDetached,
                onPermissionResult = ::handlePermissionResult,
            )
            refreshAttachedDevicesLocked(autoConnectIfEnabled = false)
        }
    }

    fun stopMonitoringAndRelease() {
        synchronized(lock) {
            releaseActiveConnectionLocked(
                targetState = idleStateLocked(),
                reason = UsbFallbackReason.NONE,
                detail = null,
            )
            if (listenersRegistered) {
                gateway.unregisterListeners()
                listenersRegistered = false
            }
        }
    }

    fun setExclusiveEnabled(enabled: Boolean, selectedDeviceKey: String? = _snapshot.value.selectedDeviceKey) {
        synchronized(lock) {
            val cleanKey = UsbSettingsCodec.sanitizeDeviceKey(selectedDeviceKey)
            if (!enabled) {
                releaseActiveConnectionLocked(UsbExclusiveConnectionState.DISABLED, UsbFallbackReason.NONE, null)
                _snapshot.value = _snapshot.value.copy(
                    enabled = false,
                    selectedDeviceKey = cleanKey,
                    state = UsbExclusiveConnectionState.DISABLED,
                    lastFallbackReason = UsbFallbackReason.NONE,
                    lastErrorMessage = null,
                    sessionGeneration = generationCounter.incrementAndGet(),
                )
                UsbAudioDiagnosticsBridge.recordState(UsbExclusiveConnectionState.DISABLED, null)
                return
            }
            _snapshot.value = _snapshot.value.copy(
                enabled = true,
                selectedDeviceKey = cleanKey,
                lastFallbackReason = UsbFallbackReason.NONE,
                lastErrorMessage = null,
            )
            refreshAttachedDevicesLocked(autoConnectIfEnabled = true)
        }
    }

    fun refreshAttachedDevices(autoConnectIfEnabled: Boolean = false) =
        synchronized(lock) { refreshAttachedDevicesLocked(autoConnectIfEnabled = autoConnectIfEnabled) }

    fun selectAndConnectDevice(deviceKey: String? = _snapshot.value.selectedDeviceKey): UsbExclusiveConnectionState {
        synchronized(lock) {
            val cleanKey = UsbSettingsCodec.sanitizeDeviceKey(deviceKey)
            if (cleanKey != null) deniedPermissionDeviceKeys.remove(cleanKey) else deniedPermissionDeviceKeys.clear()
            _snapshot.value = _snapshot.value.copy(
                enabled = true,
                selectedDeviceKey = cleanKey,
                permissionDeniedByUser = false,
                lastFallbackReason = UsbFallbackReason.NONE,
                lastErrorMessage = null,
            )
            refreshAttachedDevicesLocked(autoConnectIfEnabled = true, allowPromptPermission = true)
            return _snapshot.value.state
        }
    }

    fun retryConnection(): UsbExclusiveConnectionState =
        selectAndConnectDevice(_snapshot.value.selectedDeviceKey ?: _snapshot.value.activeDeviceKey)

    fun releaseDevice(disableExclusive: Boolean = false) {
        synchronized(lock) {
            val targetState = if (disableExclusive) UsbExclusiveConnectionState.DISABLED else UsbExclusiveConnectionState.RELEASED
            releaseActiveConnectionLocked(targetState, UsbFallbackReason.NONE, "Released by user")
            if (disableExclusive) _snapshot.value = _snapshot.value.copy(enabled = false)
        }
    }

    fun acknowledgeVolumeWarning() = synchronized(lock) { _snapshot.value = _snapshot.value.copy(volumeWarningAcknowledged = true) }

    fun releaseForIdleOrStop() = synchronized(lock) {
        if (activeConnection != null) {
            releaseActiveConnectionLocked(idleStateLocked(), UsbFallbackReason.NONE, "Released on idle/stop")
        }
    }

    fun onAudioFocusLostWhilePlaying() {
        val shouldPause = synchronized(lock) {
            val wasPlaying = _snapshot.value.state == UsbExclusiveConnectionState.PLAYING
            if (wasPlaying || activeConnection != null) {
                releaseActiveConnectionLocked(idleStateLocked(), UsbFallbackReason.AUDIO_FOCUS_LOST, "Audio focus lost")
            }
            wasPlaying
        }
        if (shouldPause) onUrgentPauseRequested(UsbFallbackReason.AUDIO_FOCUS_LOST)
    }

    fun onPermissionRevoked(deviceKey: String? = _snapshot.value.activeDeviceKey) {
        val shouldPause = synchronized(lock) {
            val wasActive = isConnectedOrPlayingLocked()
            if (deviceKey != null) deniedPermissionDeviceKeys.add(deviceKey)
            releaseActiveConnectionLocked(
                UsbExclusiveConnectionState.PERMISSION_REQUIRED,
                UsbFallbackReason.USB_PERMISSION_DENIED,
                "USB permission revoked",
            )
            _snapshot.value = _snapshot.value.copy(permissionDeniedByUser = true)
            wasActive
        }
        if (shouldPause) onUrgentPauseRequested(UsbFallbackReason.USB_PERMISSION_DENIED)
    }

    fun markPlayingState(playing: Boolean, expectedGeneration: Long) {
        synchronized(lock) {
            if (expectedGeneration != generationCounter.get()) return
            val current = _snapshot.value
            if (!current.enabled || activeConnection == null) return
            val next = if (playing) UsbExclusiveConnectionState.PLAYING else UsbExclusiveConnectionState.CONNECTED
            if (current.state != next) {
                _snapshot.value = current.copy(state = next)
                UsbAudioDiagnosticsBridge.recordState(next, current.activeDeviceKey)
            }
        }
    }

    fun onStreamDisconnectedError(expectedGeneration: Long) {
        val shouldPause = synchronized(lock) {
            if (expectedGeneration != generationCounter.get()) return
            val wasActive = isConnectedOrPlayingLocked()
            releaseActiveConnectionLocked(
                UsbExclusiveConnectionState.ERROR,
                UsbFallbackReason.USB_DISCONNECTED,
                "USB stream disconnected",
            )
            wasActive
        }
        if (shouldPause) onUrgentPauseRequested(UsbFallbackReason.USB_DISCONNECTED)
    }

    /**
     * Claims/configures the target AudioStreaming alt-setting and programs the UAC1/UAC2 sample rate.
     * Returns `(fileDescriptor, sessionGeneration)` on success, or null if busy/failed.
     */
    fun configureStreamingAltSetting(
        altSetting: UsbAudioAltSetting,
        wireSampleRateHz: Int,
    ): Pair<Int, Long>? = synchronized(lock) {
        val current = _snapshot.value
        if (!current.enabled) return null
        val conn = activeConnection ?: run {
            refreshAttachedDevicesLocked(autoConnectIfEnabled = true, allowPromptPermission = false)
            activeConnection
        } ?: return null

        val gen = generationCounter.get()
        if (claimedStreamingInterface != null && claimedStreamingInterface != altSetting.interfaceNumber) {
            conn.releaseInterface(claimedStreamingInterface!!)
            claimedStreamingInterface = null
        }
        if (claimedStreamingInterface == null) {
            if (!conn.claimInterfaceNonForcing(altSetting.interfaceNumber, altSetting.alternateSetting)) {
                handleInterfaceBusyLocked(current.activeDeviceKey)
                return null
            }
            claimedStreamingInterface = altSetting.interfaceNumber
        }
        if (!conn.setAlternateSetting(altSetting.interfaceNumber, altSetting.alternateSetting)) {
            markErrorLocked(
                current.activeDeviceKey,
                current.activeDeviceName,
                gen,
                UsbFallbackReason.STREAM_OPEN_FAILED,
                "Failed to select USB alt-setting ${altSetting.alternateSetting}",
            )
            return null
        }
        if (!UsbAudioControlTransfers.applySampleRate(conn, current.capabilities, altSetting, wireSampleRateHz)) {
            markErrorLocked(
                current.activeDeviceKey,
                current.activeDeviceName,
                gen,
                UsbFallbackReason.UNSUPPORTED_SAMPLE_RATE,
                "DAC rejected ${UsbDirectOutputNegotiator.formatKhz(wireSampleRateHz)}",
            )
            return null
        }
        val fd = conn.fileDescriptor
        if (fd < 0) return null
        _snapshot.value = _snapshot.value.copy(
            state = UsbExclusiveConnectionState.CONNECTED,
            lastFallbackReason = UsbFallbackReason.NONE,
            lastErrorMessage = null,
        )
        fd to gen
    }

    fun resetStreamingAltToZero(expectedGeneration: Long) {
        synchronized(lock) {
            if (expectedGeneration != generationCounter.get()) return
            val conn = activeConnection ?: return
            val streamIntf = claimedStreamingInterface ?: return
            conn.setAlternateSetting(streamIntf, 0)
        }
    }

    internal fun handlePermissionResult(systemDeviceId: Int, granted: Boolean, callbackGeneration: Long) {
        synchronized(lock) {
            if (callbackGeneration >= 0L && callbackGeneration != generationCounter.get()) return
            if (!_snapshot.value.enabled) return
            val attached = gateway.listAttachedAudioDevices()
            val target = attached.firstOrNull { it.systemDeviceId == systemDeviceId } ?: return
            if (!granted) {
                deniedPermissionDeviceKeys.add(target.deviceKey)
                _snapshot.value = _snapshot.value.copy(
                    state = UsbExclusiveConnectionState.PERMISSION_REQUIRED,
                    activeDeviceKey = target.deviceKey,
                    activeDeviceName = target.displayName,
                    permissionDeniedByUser = true,
                    lastFallbackReason = UsbFallbackReason.USB_PERMISSION_DENIED,
                    lastErrorMessage = "USB permission denied",
                )
                UsbAudioDiagnosticsBridge.recordState(
                    UsbExclusiveConnectionState.PERMISSION_REQUIRED,
                    target.deviceKey,
                    UsbFallbackReason.USB_PERMISSION_DENIED,
                )
                return
            }
            deniedPermissionDeviceKeys.remove(target.deviceKey)
            _snapshot.value = _snapshot.value.copy(
                state = UsbExclusiveConnectionState.AUTHORIZED,
                permissionDeniedByUser = false,
            )
            UsbAudioDiagnosticsBridge.recordState(UsbExclusiveConnectionState.AUTHORIZED, target.deviceKey)
            openAndInspectDeviceLocked(target, attached)
        }
    }

    internal fun handleDeviceAttached(info: UsbAttachedDeviceInfo) {
        synchronized(lock) {
            refreshAttachedDevicesLocked(
                autoConnectIfEnabled = _snapshot.value.enabled && activeConnection == null,
                allowPromptPermission = false,
            )
        }
    }

    internal fun handleDeviceDetached(systemDeviceId: Int) {
        val shouldPause = synchronized(lock) {
            val isActiveDevice = activeSystemDeviceId == systemDeviceId
            val wasActive = isActiveDevice && isConnectedOrPlayingLocked()
            if (isActiveDevice) {
                releaseActiveConnectionLocked(idleStateLocked(), UsbFallbackReason.USB_DISCONNECTED, "USB DAC unplugged")
            }
            refreshAttachedDevicesLocked(autoConnectIfEnabled = false)
            wasActive
        }
        if (shouldPause) onUrgentPauseRequested(UsbFallbackReason.USB_DISCONNECTED)
    }

    private fun refreshAttachedDevicesLocked(
        autoConnectIfEnabled: Boolean,
        allowPromptPermission: Boolean = false,
    ) {
        val attached = gateway.listAttachedAudioDevices()
        val current = _snapshot.value
        _snapshot.value = current.copy(
            attachedDevices = UsbAudioControlTransfers.buildSummaries(attached, current.capabilities),
        )
        if (!current.enabled || !autoConnectIfEnabled) return
        val target = UsbAudioControlTransfers.selectTarget(attached, current.selectedDeviceKey) ?: run {
            releaseActiveConnectionLocked(
                UsbExclusiveConnectionState.RELEASED,
                UsbFallbackReason.USB_DISCONNECTED,
                "No USB audio DAC attached",
            )
            return
        }
        if (activeSystemDeviceId == target.systemDeviceId && activeConnection != null && current.capabilities != null) {
            return
        }
        if (!gateway.hasPermission(target.systemDeviceId)) {
            val alreadyDenied = target.deviceKey in deniedPermissionDeviceKeys
            val gen = generationCounter.incrementAndGet()
            _snapshot.value = _snapshot.value.copy(
                state = UsbExclusiveConnectionState.PERMISSION_REQUIRED,
                activeDeviceKey = target.deviceKey,
                activeDeviceName = target.displayName,
                sessionGeneration = gen,
                permissionDeniedByUser = alreadyDenied,
                lastFallbackReason = if (alreadyDenied) UsbFallbackReason.USB_PERMISSION_DENIED else UsbFallbackReason.USB_PERMISSION_REQUIRED,
            )
            UsbAudioDiagnosticsBridge.recordState(UsbExclusiveConnectionState.PERMISSION_REQUIRED, target.deviceKey)
            if (allowPromptPermission && !alreadyDenied) {
                gateway.requestPermission(target.systemDeviceId, gen)
            }
            return
        }
        openAndInspectDeviceLocked(target, attached)
    }

    private fun openAndInspectDeviceLocked(
        target: UsbAttachedDeviceInfo,
        attached: List<UsbAttachedDeviceInfo>,
    ) {
        releaseActiveConnectionLocked(UsbExclusiveConnectionState.AUTHORIZED, UsbFallbackReason.NONE, null)
        val gen = generationCounter.incrementAndGet()
        val conn = gateway.openDevice(target.systemDeviceId) ?: run {
            markErrorLocked(target.deviceKey, target.displayName, gen, UsbFallbackReason.STREAM_OPEN_FAILED, "Failed to open USB device")
            return
        }
        val rawDescriptors = conn.rawDescriptors
        val initialCaps = rawDescriptors?.takeIf { it.isNotEmpty() }?.let {
            UsbAudioDescriptorParser.parse(it, target.vendorId, target.productId, target.displayName)
        }
        if (rawDescriptors == null || initialCaps == null) {
            conn.close()
            markErrorLocked(target.deviceKey, target.displayName, gen, UsbFallbackReason.STREAM_OPEN_FAILED, "No compatible USB Audio Streaming interface found")
            return
        }

        val probeAlt = initialCaps.altSettings.first()
        if (!conn.claimInterfaceNonForcing(probeAlt.interfaceNumber, 0)) {
            conn.close()
            handleInterfaceBusyLocked(target.deviceKey, target.displayName, gen)
            return
        }
        claimedStreamingInterface = probeAlt.interfaceNumber

        val caps = if (initialCaps.uacVersion == UsbAudioClassVersion.UAC2 && initialCaps.clockSources.isNotEmpty()) {
            val clockRates = UsbAudioControlTransfers.queryUac2ClockSampleRates(conn, initialCaps)
            if (clockRates.isNotEmpty()) {
                UsbAudioDescriptorParser.parse(
                    rawDescriptors = rawDescriptors,
                    vendorId = target.vendorId,
                    productId = target.productId,
                    displayName = target.displayName,
                    uac2ClockRatesByClockId = clockRates,
                ) ?: initialCaps
            } else initialCaps
        } else initialCaps

        activeSystemDeviceId = target.systemDeviceId
        activeConnection = conn
        _snapshot.value = _snapshot.value.copy(
            state = UsbExclusiveConnectionState.CONNECTED,
            attachedDevices = UsbAudioControlTransfers.buildSummaries(attached, caps),
            selectedDeviceKey = caps.deviceKey,
            activeDeviceKey = caps.deviceKey,
            activeDeviceName = caps.displayName,
            capabilities = caps,
            sessionGeneration = gen,
            lastFallbackReason = UsbFallbackReason.NONE,
            lastErrorMessage = null,
        )
        UsbAudioDiagnosticsBridge.recordState(UsbExclusiveConnectionState.CONNECTED, caps.deviceKey)
    }

    private fun handleInterfaceBusyLocked(
        deviceKey: String?,
        displayName: String? = _snapshot.value.activeDeviceName,
        gen: Long = generationCounter.incrementAndGet(),
    ) {
        releaseActiveConnectionLocked(UsbExclusiveConnectionState.BUSY_BY_OTHER_APP, UsbFallbackReason.USB_INTERFACE_BUSY, "USB interface busy")
        _snapshot.value = _snapshot.value.copy(
            state = UsbExclusiveConnectionState.BUSY_BY_OTHER_APP,
            activeDeviceKey = deviceKey,
            activeDeviceName = displayName,
            sessionGeneration = gen,
            lastFallbackReason = UsbFallbackReason.USB_INTERFACE_BUSY,
            lastErrorMessage = "USB interface busy",
        )
    }

    private fun markErrorLocked(
        deviceKey: String?,
        displayName: String?,
        gen: Long,
        reason: UsbFallbackReason,
        detail: String,
    ) {
        _snapshot.value = _snapshot.value.copy(
            state = UsbExclusiveConnectionState.ERROR,
            activeDeviceKey = deviceKey,
            activeDeviceName = displayName,
            sessionGeneration = gen,
            lastFallbackReason = reason,
            lastErrorMessage = detail,
        )
        UsbAudioDiagnosticsBridge.recordState(UsbExclusiveConnectionState.ERROR, deviceKey, reason, detail)
    }

    private fun releaseActiveConnectionLocked(
        targetState: UsbExclusiveConnectionState,
        reason: UsbFallbackReason,
        detail: String?,
    ) {
        val prevKey = _snapshot.value.activeDeviceKey
        val conn = activeConnection
        activeConnection = null
        activeSystemDeviceId = null
        val streamIntf = claimedStreamingInterface
        val ctrlIntf = claimedControlInterface
        claimedStreamingInterface = null
        claimedControlInterface = null
        val gen = generationCounter.incrementAndGet()

        if (conn != null) {
            if (streamIntf != null) conn.releaseInterface(streamIntf)
            if (ctrlIntf != null) conn.releaseInterface(ctrlIntf)
            conn.close()
        }
        _snapshot.value = _snapshot.value.copy(
            state = targetState,
            capabilities = null,
            sessionGeneration = gen,
            lastFallbackReason = reason,
            lastErrorMessage = detail,
        )
        UsbAudioDiagnosticsBridge.recordState(targetState, prevKey, reason, detail)
    }

    private fun isConnectedOrPlayingLocked(): Boolean =
        _snapshot.value.state == UsbExclusiveConnectionState.PLAYING ||
            _snapshot.value.state == UsbExclusiveConnectionState.CONNECTED

    private fun idleStateLocked(): UsbExclusiveConnectionState =
        if (_snapshot.value.enabled) UsbExclusiveConnectionState.RELEASED else UsbExclusiveConnectionState.DISABLED
}
