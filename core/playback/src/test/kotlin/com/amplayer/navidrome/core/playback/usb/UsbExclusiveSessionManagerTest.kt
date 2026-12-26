package com.amplayer.navidrome.core.playback.usb

import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbExclusiveSessionManagerTest {

    @After
    fun tearDown() {
        UsbAudioDiagnosticsBridge.resetForTest()
    }

    @Test
    fun defaultIsDisabledAndPermissionRefusalNeverSpamsDialogs() {
        val gateway = FakeUsbHostGateway()
        gateway.devices += UsbAttachedDeviceInfo(
            systemDeviceId = 10,
            deviceKey = "usb:20b1:3008:uac2",
            displayName = "Reference DAC",
            vendorId = 0x20B1,
            productId = 0x3008,
            isAudioClass = true,
            hasPermission = false,
        )
        val manager = UsbExclusiveSessionManager(gateway)
        manager.startMonitoring()

        // Strictly default OFF: zero permission prompts or openDevice calls
        assertEquals(UsbExclusiveConnectionState.DISABLED, manager.snapshot.value.state)
        assertFalse(manager.snapshot.value.enabled)
        assertEquals(0, gateway.permissionRequestCount)
        assertEquals(0, gateway.openCount)

        // Explicit connect prompts permission ONCE
        manager.selectAndConnectDevice("usb:20b1:3008:uac2")
        assertEquals(UsbExclusiveConnectionState.PERMISSION_REQUIRED, manager.snapshot.value.state)
        assertEquals(1, gateway.permissionRequestCount)
        val reqGen = gateway.lastPermissionGeneration

        // User denies permission
        gateway.dispatchPermission(10, granted = false, generation = reqGen)
        assertEquals(UsbExclusiveConnectionState.PERMISSION_REQUIRED, manager.snapshot.value.state)
        assertTrue(manager.snapshot.value.permissionDeniedByUser)
        assertEquals(UsbFallbackReason.USB_PERMISSION_DENIED, manager.snapshot.value.lastFallbackReason)

        // Subsequent refreshes/re-attaches MUST NOT spam permission prompts
        manager.refreshAttachedDevices(autoConnectIfEnabled = true)
        gateway.dispatchAttached(gateway.devices.first())
        assertEquals(1, gateway.permissionRequestCount)

        // Only explicit user retry clears denial and prompts once more
        manager.retryConnection()
        assertEquals(2, gateway.permissionRequestCount)
    }

    @Test
    fun busyInterfaceReportsBusyWithoutForceStealingAndRecoversOnRetry() {
        val gateway = FakeUsbHostGateway(claimSucceeds = false)
        gateway.devices += UsbAttachedDeviceInfo(
            systemDeviceId = 20,
            deviceKey = "usb:20b1:3008:uac2",
            displayName = "Busy DAC",
            vendorId = 0x20B1,
            productId = 0x3008,
            isAudioClass = true,
            hasPermission = true,
        )
        val manager = UsbExclusiveSessionManager(gateway)
        manager.setExclusiveEnabled(true)

        assertEquals(UsbExclusiveConnectionState.BUSY_BY_OTHER_APP, manager.snapshot.value.state)
        assertEquals(UsbFallbackReason.USB_INTERFACE_BUSY, manager.snapshot.value.lastFallbackReason)
        assertTrue(gateway.lastConnection?.closed == true)

        // Other app releases DAC -> user taps Retry -> connects cleanly
        gateway.claimSucceeds = true
        val state = manager.retryConnection()
        assertEquals(UsbExclusiveConnectionState.CONNECTED, state)
        assertTrue(manager.snapshot.value.isReadyForExclusiveAudio)
    }

    @Test
    fun hotUnplugAndFocusLossImmediatelyTriggerUrgentPauseAndReleaseCleanly() {
        val pauseReasons = mutableListOf<UsbFallbackReason>()
        val gateway = FakeUsbHostGateway(claimSucceeds = true)
        gateway.devices += UsbAttachedDeviceInfo(
            systemDeviceId = 30,
            deviceKey = "usb:20b1:3008:uac2",
            displayName = "Desktop DAC",
            vendorId = 0x20B1,
            productId = 0x3008,
            isAudioClass = true,
            hasPermission = true,
        )
        val manager = UsbExclusiveSessionManager(gateway, onUrgentPauseRequested = { pauseReasons += it })
        manager.startMonitoring()
        manager.setExclusiveEnabled(true)
        val gen = manager.currentGeneration
        manager.markPlayingState(true, gen)
        assertEquals(UsbExclusiveConnectionState.PLAYING, manager.snapshot.value.state)

        // Hot-unplug while playing MUST pause immediately & release connection
        val connBeforeUnplug = gateway.lastConnection!!
        gateway.devices.clear()
        gateway.dispatchDetached(30)
        assertEquals(listOf(UsbFallbackReason.USB_DISCONNECTED), pauseReasons)
        assertTrue(connBeforeUnplug.closed)
        assertTrue(connBeforeUnplug.releasedInterfaces.isNotEmpty())
        assertEquals(UsbExclusiveConnectionState.RELEASED, manager.snapshot.value.state)

        // Re-attach + reconnect + test audio focus loss urgent pause
        gateway.devices += UsbAttachedDeviceInfo(
            systemDeviceId = 31,
            deviceKey = "usb:20b1:3008:uac2",
            displayName = "Desktop DAC",
            vendorId = 0x20B1,
            productId = 0x3008,
            isAudioClass = true,
            hasPermission = true,
        )
        manager.retryConnection()
        manager.markPlayingState(true, manager.currentGeneration)
        manager.onAudioFocusLostWhilePlaying()
        assertEquals(listOf(UsbFallbackReason.USB_DISCONNECTED, UsbFallbackReason.AUDIO_FOCUS_LOST), pauseReasons)
        assertEquals(UsbExclusiveConnectionState.RELEASED, manager.snapshot.value.state)
    }

    @Test
    fun staleAsyncCallbacksAreIgnoredByMonotonicSessionGeneration() {
        val gateway = FakeUsbHostGateway(claimSucceeds = true)
        gateway.devices += UsbAttachedDeviceInfo(
            systemDeviceId = 40,
            deviceKey = "usb:20b1:3008:uac2",
            displayName = "Gen DAC",
            vendorId = 0x20B1,
            productId = 0x3008,
            isAudioClass = true,
            hasPermission = false,
        )
        val manager = UsbExclusiveSessionManager(gateway)
        manager.selectAndConnectDevice("usb:20b1:3008:uac2")
        val staleGen = gateway.lastPermissionGeneration

        // User disables USB exclusive before stale OS permission broadcast arrives
        manager.setExclusiveEnabled(false)
        assertEquals(UsbExclusiveConnectionState.DISABLED, manager.snapshot.value.state)

        // Late permission callback from stale generation MUST be ignored
        gateway.devices[0] = gateway.devices[0].copy(hasPermission = true)
        gateway.dispatchPermission(40, granted = true, generation = staleGen)
        assertEquals(UsbExclusiveConnectionState.DISABLED, manager.snapshot.value.state)
        assertNull(manager.snapshot.value.capabilities)
        assertEquals(0, gateway.openCount)
    }

    @Test
    fun diagnosticsRedactsSerialsFilePathsAndCredentialedUrls() {
        UsbAudioDiagnosticsBridge.resetForTest()
        UsbAudioDiagnosticsBridge.recordState(
            state = UsbExclusiveConnectionState.ERROR,
            deviceKey = "usb:20b1:3008:uac2",
            reason = UsbFallbackReason.STREAM_OPEN_FAILED,
            detail = "serial=SECRET12345 failed /storage/emulated/0/Music/a.dsf https://user:pass@nas.local/stream?t=abc",
        )
        val snap = UsbAudioDiagnosticsBridge.snapshot()
        val combined = "${snap.lastFallbackReason} ${snap.recentEvents.joinToString { it.reason.orEmpty() }}"
        assertFalse(combined.contains("SECRET12345"))
        assertFalse(combined.contains("/storage/emulated"))
        assertFalse(combined.contains("user:pass"))
        assertEquals("usb:20b1:3008:uac2", snap.activeDeviceKey)
    }

    private class FakeUsbConnectionHandle(
        private val claimSucceeds: Boolean,
    ) : UsbDeviceConnectionHandle {
        override val fileDescriptor: Int = 99
        override val rawDescriptors: ByteArray = UsbAudioDescriptorParserTest.buildUac2DescriptorWithPcmAndNativeDsd()
        val releasedInterfaces = mutableListOf<Int>()
        var closed: Boolean = false

        override fun claimInterfaceNonForcing(interfaceNumber: Int, alternateSetting: Int): Boolean = claimSucceeds
        override fun setAlternateSetting(interfaceNumber: Int, alternateSetting: Int): Boolean = true
        override fun releaseInterface(interfaceNumber: Int): Boolean {
            releasedInterfaces += interfaceNumber
            return true
        }

        override fun controlTransfer(
            requestType: Int,
            request: Int,
            value: Int,
            index: Int,
            buffer: ByteArray?,
            length: Int,
            timeoutMs: Int,
        ): Int {
            if (requestType == UsbAudioDescriptorParser.USB_REQ_TYPE_CLASS_INTERFACE_IN && buffer != null) {
                val resp = UsbAudioDescriptorParserTest.buildUac2RangeResponse(listOf(44_100, 88_200, 176_400, 352_800))
                resp.copyInto(buffer)
                return resp.size
            }
            return length
        }

        override fun close() {
            closed = true
        }
    }

    private class FakeUsbHostGateway(
        var claimSucceeds: Boolean = true,
    ) : UsbHostGateway {
        val devices = mutableListOf<UsbAttachedDeviceInfo>()
        var permissionRequestCount: Int = 0
        var lastPermissionGeneration: Long = -1L
        var openCount: Int = 0
        var lastConnection: FakeUsbConnectionHandle? = null

        private var onAttachedCb: ((UsbAttachedDeviceInfo) -> Unit)? = null
        private var onDetachedCb: ((Int) -> Unit)? = null
        private var onPermissionCb: ((Int, Boolean, Long) -> Unit)? = null

        override fun listAttachedAudioDevices(): List<UsbAttachedDeviceInfo> = devices.toList()
        override fun hasPermission(systemDeviceId: Int): Boolean =
            devices.firstOrNull { it.systemDeviceId == systemDeviceId }?.hasPermission == true

        override fun requestPermission(systemDeviceId: Int, generation: Long) {
            permissionRequestCount++
            lastPermissionGeneration = generation
        }

        override fun openDevice(systemDeviceId: Int): UsbDeviceConnectionHandle? {
            if (!hasPermission(systemDeviceId)) return null
            openCount++
            return FakeUsbConnectionHandle(claimSucceeds).also { lastConnection = it }
        }

        override fun registerListeners(
            onAttached: (UsbAttachedDeviceInfo) -> Unit,
            onDetached: (Int) -> Unit,
            onPermissionResult: (Int, Boolean, Long) -> Unit,
        ) {
            onAttachedCb = onAttached
            onDetachedCb = onDetached
            onPermissionCb = onPermissionResult
        }

        override fun unregisterListeners() {
            onAttachedCb = null
            onDetachedCb = null
            onPermissionCb = null
        }

        fun dispatchAttached(info: UsbAttachedDeviceInfo) = onAttachedCb?.invoke(info)
        fun dispatchDetached(id: Int) = onDetachedCb?.invoke(id)
        fun dispatchPermission(id: Int, granted: Boolean, generation: Long) =
            onPermissionCb?.invoke(id, granted, generation)
    }
}
