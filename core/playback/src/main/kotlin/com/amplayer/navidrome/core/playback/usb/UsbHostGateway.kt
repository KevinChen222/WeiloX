package com.amplayer.navidrome.core.playback.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log

/**
 * Hardware-facing description of an attached USB Audio device. Never includes USB serial numbers.
 */
data class UsbAttachedDeviceInfo(
    val systemDeviceId: Int,
    val deviceKey: String,
    val displayName: String,
    val vendorId: Int,
    val productId: Int,
    val isAudioClass: Boolean,
    val hasPermission: Boolean,
)

interface UsbDeviceConnectionHandle {
    val fileDescriptor: Int
    val rawDescriptors: ByteArray?
    fun claimInterfaceNonForcing(interfaceNumber: Int, alternateSetting: Int): Boolean
    fun setAlternateSetting(interfaceNumber: Int, alternateSetting: Int): Boolean
    fun releaseInterface(interfaceNumber: Int): Boolean
    fun controlTransfer(
        requestType: Int,
        request: Int,
        value: Int,
        index: Int,
        buffer: ByteArray?,
        length: Int,
        timeoutMs: Int,
    ): Int
    fun close()
}

interface UsbHostGateway {
    fun listAttachedAudioDevices(): List<UsbAttachedDeviceInfo>
    fun hasPermission(systemDeviceId: Int): Boolean
    fun requestPermission(systemDeviceId: Int, generation: Long)
    fun openDevice(systemDeviceId: Int): UsbDeviceConnectionHandle?
    fun registerListeners(
        onAttached: (UsbAttachedDeviceInfo) -> Unit,
        onDetached: (systemDeviceId: Int) -> Unit,
        onPermissionResult: (systemDeviceId: Int, granted: Boolean, generation: Long) -> Unit,
    )
    fun unregisterListeners()
}

/**
 * Production Android [UsbManager] gateway implementing safe non-forcing interface claiming,
 * UAC1/UAC2 descriptor access, and clean release without ever reading `UsbDevice.serialNumber`.
 */
internal class AndroidUsbHostGateway(
    private val context: Context,
) : UsbHostGateway {
    private val usbManager: UsbManager? = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private var receiver: BroadcastReceiver? = null

    override fun listAttachedAudioDevices(): List<UsbAttachedDeviceInfo> {
        val manager = usbManager ?: return emptyList()
        return manager.deviceList.values
            .filter(::isAudioDevice)
            .map { device -> toDeviceInfo(manager, device) }
            .sortedBy { it.displayName }
    }

    override fun hasPermission(systemDeviceId: Int): Boolean {
        val manager = usbManager ?: return false
        val device = findDevice(manager, systemDeviceId) ?: return false
        return manager.hasPermission(device)
    }

    override fun requestPermission(systemDeviceId: Int, generation: Long) {
        val manager = usbManager ?: return
        val device = findDevice(manager, systemDeviceId) ?: return
        val intent = Intent(ACTION_USB_PERMISSION).apply {
            setPackage(context.packageName)
            putExtra(EXTRA_DEVICE_ID, systemDeviceId)
            putExtra(EXTRA_GENERATION, generation)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            systemDeviceId,
            intent,
            flags,
        )
        runCatching { manager.requestPermission(device, pendingIntent) }
            .onFailure { Log.w(TAG, "USB requestPermission failed: ${it.message}") }
    }

    override fun openDevice(systemDeviceId: Int): UsbDeviceConnectionHandle? {
        val manager = usbManager ?: return null
        val device = findDevice(manager, systemDeviceId) ?: return null
        if (!manager.hasPermission(device)) return null
        val connection = runCatching { manager.openDevice(device) }.getOrNull() ?: return null
        return AndroidUsbDeviceConnectionHandle(device, connection)
    }

    override fun registerListeners(
        onAttached: (UsbAttachedDeviceInfo) -> Unit,
        onDetached: (systemDeviceId: Int) -> Unit,
        onPermissionResult: (systemDeviceId: Int, granted: Boolean, generation: Long) -> Unit,
    ) {
        unregisterListeners()
        val manager = usbManager ?: return
        val rx = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                val device = extractUsbDevice(intent)
                when (action) {
                    ACTION_USB_PERMISSION -> {
                        val deviceId = device?.deviceId ?: intent.getIntExtra(EXTRA_DEVICE_ID, -1)
                        if (deviceId < 0) return
                        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        val gen = intent.getLongExtra(EXTRA_GENERATION, -1L)
                        onPermissionResult(deviceId, granted, gen)
                    }
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                        if (device != null && isAudioDevice(device)) {
                            onAttached(toDeviceInfo(manager, device))
                        }
                    }
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        if (device != null) {
                            onDetached(device.deviceId)
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(rx, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(rx, filter)
        }
        receiver = rx
    }

    override fun unregisterListeners() {
        val rx = receiver ?: return
        receiver = null
        runCatching { context.unregisterReceiver(rx) }
    }

    private fun findDevice(manager: UsbManager, systemDeviceId: Int): UsbDevice? =
        manager.deviceList.values.firstOrNull { it.deviceId == systemDeviceId }

    private fun isAudioDevice(device: UsbDevice): Boolean {
        if (device.deviceClass == UsbConstants.USB_CLASS_AUDIO) return true
        for (i in 0 until device.interfaceCount) {
            if (device.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_AUDIO) {
                return true
            }
        }
        return false
    }

    private fun detectUacVersion(device: UsbDevice): UsbAudioClassVersion {
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            if (intf.interfaceClass == UsbConstants.USB_CLASS_AUDIO &&
                intf.interfaceProtocol == UsbAudioDescriptorParser.USB_PROTOCOL_UAC2
            ) {
                return UsbAudioClassVersion.UAC2
            }
        }
        return UsbAudioClassVersion.UAC1
    }

    private fun toDeviceInfo(manager: UsbManager, device: UsbDevice): UsbAttachedDeviceInfo {
        val version = detectUacVersion(device)
        val rawName = listOfNotNull(
            device.manufacturerName?.trim()?.takeIf { it.isNotEmpty() },
            device.productName?.trim()?.takeIf { it.isNotEmpty() },
        ).distinct().joinToString(" ").ifBlank {
            "USB DAC (${String.format("%04X:%04X", device.vendorId, device.productId)})"
        }
        return UsbAttachedDeviceInfo(
            systemDeviceId = device.deviceId,
            deviceKey = UsbDacCatalog.buildPrivacySafeDeviceKey(device.vendorId, device.productId, version),
            displayName = UsbSettingsCodec.sanitizeDisplayName(rawName),
            vendorId = device.vendorId,
            productId = device.productId,
            isAudioClass = true,
            hasPermission = manager.hasPermission(device),
        )
    }

    @Suppress("DEPRECATION")
    private fun extractUsbDevice(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    private class AndroidUsbDeviceConnectionHandle(
        private val device: UsbDevice,
        private val connection: UsbDeviceConnection,
    ) : UsbDeviceConnectionHandle {
        private val claimedInterfaces = LinkedHashMap<Int, UsbInterface>()

        override val fileDescriptor: Int get() = connection.fileDescriptor
        override val rawDescriptors: ByteArray? get() = connection.rawDescriptors

        override fun claimInterfaceNonForcing(interfaceNumber: Int, alternateSetting: Int): Boolean {
            val target = findInterface(interfaceNumber, alternateSetting)
                ?: findInterface(interfaceNumber, 0)
                ?: return false
            // Never force-steal a USB interface owned by another app or active Android audio client.
            val claimed = runCatching { connection.claimInterface(target, /* force= */ false) }
                .getOrDefault(false)
            if (claimed) {
                claimedInterfaces[interfaceNumber] = target
            }
            return claimed
        }

        override fun setAlternateSetting(interfaceNumber: Int, alternateSetting: Int): Boolean {
            val target = findInterface(interfaceNumber, alternateSetting) ?: return false
            val applied = runCatching { connection.setInterface(target) }.getOrDefault(false)
            if (applied) {
                claimedInterfaces[interfaceNumber] = target
            }
            return applied
        }

        override fun releaseInterface(interfaceNumber: Int): Boolean {
            val zeroAlt = findInterface(interfaceNumber, 0)
            if (zeroAlt != null) {
                runCatching { connection.setInterface(zeroAlt) }
            }
            val intf = claimedInterfaces.remove(interfaceNumber) ?: zeroAlt ?: return false
            return runCatching { connection.releaseInterface(intf) }.getOrDefault(false)
        }

        override fun controlTransfer(
            requestType: Int,
            request: Int,
            value: Int,
            index: Int,
            buffer: ByteArray?,
            length: Int,
            timeoutMs: Int,
        ): Int = runCatching {
            connection.controlTransfer(requestType, request, value, index, buffer, length, timeoutMs)
        }.getOrDefault(-1)

        override fun close() {
            val numbers = claimedInterfaces.keys.toList()
            for (num in numbers) {
                releaseInterface(num)
            }
            runCatching { connection.close() }
        }

        private fun findInterface(interfaceNumber: Int, alternateSetting: Int): UsbInterface? {
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.id == interfaceNumber && intf.alternateSetting == alternateSetting) {
                    return intf
                }
            }
            return null
        }
    }

    companion object {
        private const val TAG = "WeiloXUsbHost"
        const val ACTION_USB_PERMISSION = "com.amplayer.navidrome.action.USB_DAC_PERMISSION"
        private const val EXTRA_DEVICE_ID = "extra_usb_device_id"
        private const val EXTRA_GENERATION = "extra_usb_generation"
    }
}
