package com.amplayer.navidrome.core.playback.usb

import com.amplayer.navidrome.core.model.UsbDeviceSummary

/**
 * UAC1 / UAC2 sample-rate control-transfer helpers and privacy-safe device summary builders
 * shared by [UsbExclusiveSessionManager].
 */
internal object UsbAudioControlTransfers {
    private const val CONTROL_TRANSFER_TIMEOUT_MS = 300

    fun queryUac2ClockSampleRates(
        conn: UsbDeviceConnectionHandle,
        caps: UsbDacCapabilities,
    ): Map<Int, List<Int>> {
        val result = LinkedHashMap<Int, List<Int>>()
        val buf = ByteArray(256)
        for (clock in caps.clockSources) {
            val len = conn.controlTransfer(
                requestType = UsbAudioDescriptorParser.USB_REQ_TYPE_CLASS_INTERFACE_IN,
                request = UsbAudioDescriptorParser.UAC2_RANGE,
                value = UsbAudioDescriptorParser.buildSampleRateControlValue(),
                index = UsbAudioDescriptorParser.buildUac2ClockIndex(clock.clockId, caps.controlInterfaceNumber),
                buffer = buf,
                length = buf.size,
                timeoutMs = CONTROL_TRANSFER_TIMEOUT_MS,
            )
            if (len >= 14) {
                val parsed = UsbAudioDescriptorParser.parseUac2SampleRateRange(buf, len)
                if (parsed.isNotEmpty()) {
                    result[clock.clockId] = parsed
                }
            }
        }
        return result
    }

    fun applySampleRate(
        conn: UsbDeviceConnectionHandle,
        caps: UsbDacCapabilities?,
        alt: UsbAudioAltSetting,
        sampleRateHz: Int,
    ): Boolean {
        val endpointAddr = alt.outEndpoint?.address ?: return false
        return if (alt.uacVersion == UsbAudioClassVersion.UAC2) {
            val payload = UsbAudioDescriptorParser.encodeUac2SampleRatePayload(sampleRateHz)
            val clockId = alt.clockSourceId.takeIf { it > 0 }
                ?: caps?.clockSources?.firstOrNull()?.clockId
                ?: 1
            val ctrlIf = caps?.controlInterfaceNumber ?: 0
            conn.controlTransfer(
                requestType = UsbAudioDescriptorParser.USB_REQ_TYPE_CLASS_INTERFACE_OUT,
                request = UsbAudioDescriptorParser.UAC2_CUR,
                value = UsbAudioDescriptorParser.buildSampleRateControlValue(),
                index = UsbAudioDescriptorParser.buildUac2ClockIndex(clockId, ctrlIf),
                buffer = payload,
                length = payload.size,
                timeoutMs = CONTROL_TRANSFER_TIMEOUT_MS,
            ) >= payload.size
        } else {
            val payload = UsbAudioDescriptorParser.encodeUac1SampleRatePayload(sampleRateHz)
            conn.controlTransfer(
                requestType = UsbAudioDescriptorParser.USB_REQ_TYPE_CLASS_ENDPOINT_OUT,
                request = UsbAudioDescriptorParser.UAC1_SET_CUR,
                value = UsbAudioDescriptorParser.UAC1_SAMPLING_FREQ_CONTROL shl 8,
                index = endpointAddr,
                buffer = payload,
                length = payload.size,
                timeoutMs = CONTROL_TRANSFER_TIMEOUT_MS,
            ) >= payload.size
        }
    }

    fun buildSummaries(
        attached: List<UsbAttachedDeviceInfo>,
        activeCaps: UsbDacCapabilities?,
    ): List<UsbDeviceSummary> = attached.map { dev ->
        val matchedCaps = activeCaps?.takeIf { it.deviceKey == dev.deviceKey }
        UsbDeviceSummary(
            deviceKey = dev.deviceKey,
            displayName = dev.displayName,
            vendorId = dev.vendorId,
            productId = dev.productId,
            hasPermission = dev.hasPermission,
            isAudioClass = dev.isAudioClass,
            supportsNativeDsd = matchedCaps?.supportsVerifiedNativeDsd == true,
            supportsVerifiedDop = matchedCaps?.supportsVerifiedDop == true,
            maxPcmSampleRateHz = matchedCaps?.maxPcmSampleRateHz ?: 0,
        )
    }

    fun selectTarget(
        attached: List<UsbAttachedDeviceInfo>,
        preferredKey: String?,
    ): UsbAttachedDeviceInfo? {
        if (attached.isEmpty()) return null
        if (!preferredKey.isNullOrBlank()) {
            attached.firstOrNull { it.deviceKey == preferredKey }?.let { return it }
        }
        return attached.first()
    }
}
