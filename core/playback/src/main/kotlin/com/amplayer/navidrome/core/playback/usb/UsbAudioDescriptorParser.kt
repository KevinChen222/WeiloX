package com.amplayer.navidrome.core.playback.usb

/**
 * Pure-Kotlin USB Audio Class 1.0 / 2.0 raw descriptor parser and sample-rate control transfer codec.
 * Operates directly on `UsbDeviceConnection.rawDescriptors` byte arrays with zero Android dependencies.
 */
object UsbAudioDescriptorParser {
    const val USB_CLASS_AUDIO: Int = 0x01
    const val USB_SUBCLASS_AUDIOCONTROL: Int = 0x01
    const val USB_SUBCLASS_AUDIOSTREAMING: Int = 0x02

    const val USB_PROTOCOL_UAC1: Int = 0x00
    const val USB_PROTOCOL_UAC2: Int = 0x20

    const val DESC_TYPE_CONFIG: Int = 0x02
    const val DESC_TYPE_INTERFACE: Int = 0x04
    const val DESC_TYPE_ENDPOINT: Int = 0x05
    const val DESC_TYPE_CS_INTERFACE: Int = 0x24
    const val DESC_TYPE_CS_ENDPOINT: Int = 0x25

    const val AC_HEADER: Int = 0x01
    const val AC_INPUT_TERMINAL: Int = 0x02
    const val AC_CLOCK_SOURCE: Int = 0x0A

    const val AS_GENERAL: Int = 0x01
    const val AS_FORMAT_TYPE: Int = 0x02

    const val FORMAT_TYPE_I: Int = 0x01
    const val FORMAT_TYPE_III: Int = 0x03

    const val UAC1_FORMAT_TAG_PCM: Long = 0x0001L
    const val UAC1_FORMAT_TAG_DSD_RAW: Long = 0x8000L
    const val UAC2_FORMAT_PCM_BIT: Long = 0x00000001L
    const val UAC2_FORMAT_RAW_DATA_BIT: Long = 0x80000000L

    // USB Audio Control Transfer Constants
    const val USB_REQ_TYPE_CLASS_INTERFACE_OUT: Int = 0x21
    const val USB_REQ_TYPE_CLASS_INTERFACE_IN: Int = 0xA1
    const val USB_REQ_TYPE_CLASS_ENDPOINT_OUT: Int = 0x22
    const val USB_REQ_TYPE_CLASS_ENDPOINT_IN: Int = 0xA2

    const val UAC1_SET_CUR: Int = 0x01
    const val UAC1_GET_CUR: Int = 0x81
    const val UAC2_CUR: Int = 0x01
    const val UAC2_RANGE: Int = 0x02

    const val UAC1_SAMPLING_FREQ_CONTROL: Int = 0x01
    const val UAC2_CS_SAM_FREQ_CONTROL: Int = 0x01

    private data class MutableAltBuilder(
        val interfaceNumber: Int,
        val alternateSetting: Int,
        val uacVersion: UsbAudioClassVersion,
        var terminalLink: Int = 0,
        var formatType: Int = 0,
        var rawFormatTag: Long = 0L,
        var channels: Int = 0,
        var subframeSizeBytes: Int = 0,
        var bitResolution: Int = 0,
        val sampleRatesHz: MutableList<Int> = mutableListOf(),
        var isContinuousSampleRate: Boolean = false,
        var minSampleRateHz: Int = 0,
        var maxSampleRateHz: Int = 0,
        var outEndpointAddress: Int = 0,
        var outMaxPacketSize: Int = 0,
        var outInterval: Int = 1,
        var outSyncType: UsbSyncType = UsbSyncType.ASYNCHRONOUS,
        var outSynchAddress: Int = 0,
        var feedbackEndpointAddress: Int = 0,
        var feedbackMaxPacketSize: Int = 0,
    )

    fun parse(
        rawDescriptors: ByteArray,
        vendorId: Int,
        productId: Int,
        displayName: String,
        verifiedDopOverride: Boolean? = null,
        uac2ClockRatesByClockId: Map<Int, List<Int>> = emptyMap(),
    ): UsbDacCapabilities? {
        if (rawDescriptors.size < 9) return null

        var detectedVersion = UsbAudioClassVersion.UAC1
        var controlInterfaceNumber = 0
        var hasAudioControl = false

        val clockSources = LinkedHashMap<Int, UsbAudioClockSource>()
        val terminalClockMap = HashMap<Int, Int>()
        val altBuilders = mutableListOf<MutableAltBuilder>()
        var currentAlt: MutableAltBuilder? = null
        var currentInterfaceClass = -1
        var currentInterfaceSubClass = -1

        var offset = 0
        while (offset + 2 <= rawDescriptors.size) {
            val length = rawDescriptors[offset].toInt() and 0xFF
            if (length < 2 || offset + length > rawDescriptors.size) break
            val descType = rawDescriptors[offset + 1].toInt() and 0xFF

            when (descType) {
                DESC_TYPE_INTERFACE -> if (length >= 9) {
                    val ifNum = rawDescriptors[offset + 2].toInt() and 0xFF
                    val altSetting = rawDescriptors[offset + 3].toInt() and 0xFF
                    val ifClass = rawDescriptors[offset + 5].toInt() and 0xFF
                    val ifSubClass = rawDescriptors[offset + 6].toInt() and 0xFF
                    val ifProtocol = rawDescriptors[offset + 7].toInt() and 0xFF

                    currentInterfaceClass = ifClass
                    currentInterfaceSubClass = ifSubClass
                    currentAlt = null

                    if (ifClass == USB_CLASS_AUDIO) {
                        val isUac2 = ifProtocol == USB_PROTOCOL_UAC2
                        if (isUac2) detectedVersion = UsbAudioClassVersion.UAC2
                        if (ifSubClass == USB_SUBCLASS_AUDIOCONTROL) {
                            hasAudioControl = true
                            controlInterfaceNumber = ifNum
                        } else if (ifSubClass == USB_SUBCLASS_AUDIOSTREAMING && altSetting > 0) {
                            val builder = MutableAltBuilder(
                                interfaceNumber = ifNum,
                                alternateSetting = altSetting,
                                uacVersion = if (isUac2) UsbAudioClassVersion.UAC2 else UsbAudioClassVersion.UAC1,
                            )
                            altBuilders += builder
                            currentAlt = builder
                        }
                    }
                }

                DESC_TYPE_CS_INTERFACE -> if (length >= 3 && currentInterfaceClass == USB_CLASS_AUDIO) {
                    val subtype = rawDescriptors[offset + 2].toInt() and 0xFF
                    if (currentInterfaceSubClass == USB_SUBCLASS_AUDIOCONTROL) {
                        parseAudioControlCsDescriptor(
                            buf = rawDescriptors,
                            offset = offset,
                            length = length,
                            subtype = subtype,
                            clockSources = clockSources,
                            terminalClockMap = terminalClockMap,
                            uac2ClockRatesByClockId = uac2ClockRatesByClockId,
                            onVersionDetected = { detectedVersion = it },
                        )
                    } else if (currentInterfaceSubClass == USB_SUBCLASS_AUDIOSTREAMING && currentAlt != null) {
                        parseAudioStreamingCsDescriptor(
                            buf = rawDescriptors,
                            offset = offset,
                            length = length,
                            subtype = subtype,
                            alt = currentAlt,
                        )
                    }
                }

                DESC_TYPE_ENDPOINT -> if (length >= 7 &&
                    currentInterfaceClass == USB_CLASS_AUDIO &&
                    currentInterfaceSubClass == USB_SUBCLASS_AUDIOSTREAMING &&
                    currentAlt != null
                ) {
                    parseEndpointDescriptor(rawDescriptors, offset, length, currentAlt)
                }
            }
            offset += length
        }

        if (!hasAudioControl && altBuilders.isEmpty()) return null

        val quirk = UsbDacCatalog.lookup(vendorId, productId)
        val verifiedDop = verifiedDopOverride ?: quirk.verifiedDopCapable

        val parsedAlts = altBuilders.mapNotNull { b ->
            buildAltSetting(
                b = b,
                clockSources = clockSources,
                terminalClockMap = terminalClockMap,
                quirk = quirk,
            )
        }
        if (parsedAlts.isEmpty()) return null

        val finalVersion = if (parsedAlts.any { it.uacVersion == UsbAudioClassVersion.UAC2 }) {
            UsbAudioClassVersion.UAC2
        } else {
            detectedVersion
        }
        val deviceKey = UsbDacCatalog.buildPrivacySafeDeviceKey(vendorId, productId, finalVersion)
        return UsbDacCapabilities(
            deviceKey = deviceKey,
            displayName = UsbSettingsCodec.sanitizeDisplayName(displayName),
            vendorId = vendorId and 0xFFFF,
            productId = productId and 0xFFFF,
            uacVersion = finalVersion,
            controlInterfaceNumber = controlInterfaceNumber,
            clockSources = clockSources.values.toList(),
            altSettings = parsedAlts,
            verifiedDopCapable = verifiedDop,
            dacLockStatusReadable = false,
        )
    }

    /**
     * Parses a UAC2 `GET_RANGE` (`CS_SAM_FREQ_CONTROL`) control-transfer response into sorted
     * discrete PCM/DSD sample rates.
     */
    fun parseUac2SampleRateRange(response: ByteArray, length: Int = response.size): List<Int> {
        if (length < 2 || response.size < length) return emptyList()
        val numSubRanges = readU16Le(response, 0)
        val rates = LinkedHashSet<Int>()
        var pos = 2
        for (i in 0 until numSubRanges) {
            if (pos + 12 > length) break
            val minHz = readU32Le(response, pos).toInt()
            val maxHz = readU32Le(response, pos + 4).toInt()
            val resHz = readU32Le(response, pos + 8).toInt()
            if (minHz > 0 && maxHz >= minHz) {
                if (minHz == maxHz || resHz <= 0) {
                    rates += minHz
                } else {
                    for (std in UsbDacCapabilities.STANDARD_PCM_RATES) {
                        if (std in minHz..maxHz && (std - minHz) % resHz == 0) {
                            rates += std
                        }
                    }
                    rates += minHz
                    rates += maxHz
                }
            }
            pos += 12
        }
        return rates.sorted()
    }

    /** Builds a 3-byte 24-bit little-endian sample-rate payload for UAC1 endpoint `SET_CUR`. */
    fun encodeUac1SampleRatePayload(sampleRateHz: Int): ByteArray = byteArrayOf(
        (sampleRateHz and 0xFF).toByte(),
        ((sampleRateHz ushr 8) and 0xFF).toByte(),
        ((sampleRateHz ushr 16) and 0xFF).toByte(),
    )

    /** Builds a 4-byte 32-bit little-endian sample-rate payload for UAC2 clock-source `SET_CUR`. */
    fun encodeUac2SampleRatePayload(sampleRateHz: Int): ByteArray = byteArrayOf(
        (sampleRateHz and 0xFF).toByte(),
        ((sampleRateHz ushr 8) and 0xFF).toByte(),
        ((sampleRateHz ushr 16) and 0xFF).toByte(),
        ((sampleRateHz ushr 24) and 0xFF).toByte(),
    )

    /** Builds UAC2 `wIndex` targeting `(clockSourceId << 8) | controlInterfaceNumber`. */
    fun buildUac2ClockIndex(clockSourceId: Int, controlInterfaceNumber: Int): Int =
        ((clockSourceId and 0xFF) shl 8) or (controlInterfaceNumber and 0xFF)

    /** Builds `wValue` for `CS_SAM_FREQ_CONTROL` (`0x0100`). */
    fun buildSampleRateControlValue(): Int = UAC2_CS_SAM_FREQ_CONTROL shl 8

    private fun parseAudioControlCsDescriptor(
        buf: ByteArray,
        offset: Int,
        length: Int,
        subtype: Int,
        clockSources: MutableMap<Int, UsbAudioClockSource>,
        terminalClockMap: MutableMap<Int, Int>,
        uac2ClockRatesByClockId: Map<Int, List<Int>>,
        onVersionDetected: (UsbAudioClassVersion) -> Unit,
    ) {
        when (subtype) {
            AC_HEADER -> if (length >= 5) {
                val bcdAdc = readU16Le(buf, offset + 3)
                if (bcdAdc >= 0x0200) {
                    onVersionDetected(UsbAudioClassVersion.UAC2)
                }
            }

            AC_CLOCK_SOURCE -> if (length >= 8) {
                val clockId = buf[offset + 3].toInt() and 0xFF
                val attributes = buf[offset + 4].toInt() and 0xFF
                val controls = buf[offset + 5].toInt() and 0xFF
                val hasFreqControl = (controls and 0x03) != 0
                clockSources[clockId] = UsbAudioClockSource(
                    clockId = clockId,
                    attributes = attributes,
                    hasFrequencyControl = hasFreqControl,
                    sampleRatesHz = uac2ClockRatesByClockId[clockId].orEmpty().distinct().sorted(),
                )
            }

            AC_INPUT_TERMINAL -> if (length >= 17) {
                // UAC2 Input Terminal descriptor is 17 bytes and links bTerminalID -> bCSourceID at byte 7.
                val terminalId = buf[offset + 3].toInt() and 0xFF
                val clockId = buf[offset + 7].toInt() and 0xFF
                if (clockId > 0) {
                    terminalClockMap[terminalId] = clockId
                }
            }
        }
    }

    private fun parseAudioStreamingCsDescriptor(
        buf: ByteArray,
        offset: Int,
        length: Int,
        subtype: Int,
        alt: MutableAltBuilder,
    ) {
        when (subtype) {
            AS_GENERAL -> {
                if (alt.uacVersion == UsbAudioClassVersion.UAC2 && length >= 16) {
                    alt.terminalLink = buf[offset + 3].toInt() and 0xFF
                    alt.formatType = buf[offset + 5].toInt() and 0xFF
                    alt.rawFormatTag = readU32Le(buf, offset + 6)
                    alt.channels = buf[offset + 10].toInt() and 0xFF
                } else if (alt.uacVersion == UsbAudioClassVersion.UAC1 && length >= 7) {
                    alt.terminalLink = buf[offset + 3].toInt() and 0xFF
                    alt.rawFormatTag = readU16Le(buf, offset + 5).toLong()
                }
            }

            AS_FORMAT_TYPE -> if (length >= 6) {
                val fmtType = buf[offset + 3].toInt() and 0xFF
                alt.formatType = fmtType
                if (fmtType != FORMAT_TYPE_I) {
                    // Reject non-Type-I streams (e.g. Type III IEC1937 compressed payloads) as PCM/DSD.
                    return
                }
                if (alt.uacVersion == UsbAudioClassVersion.UAC2) {
                    alt.subframeSizeBytes = buf[offset + 4].toInt() and 0xFF
                    alt.bitResolution = buf[offset + 5].toInt() and 0xFF
                } else if (length >= 8) {
                    alt.channels = buf[offset + 4].toInt() and 0xFF
                    alt.subframeSizeBytes = buf[offset + 5].toInt() and 0xFF
                    alt.bitResolution = buf[offset + 6].toInt() and 0xFF
                    val samFreqType = buf[offset + 7].toInt() and 0xFF
                    if (samFreqType == 0 && length >= 14) {
                        val minHz = readU24Le(buf, offset + 8)
                        val maxHz = readU24Le(buf, offset + 11)
                        alt.isContinuousSampleRate = true
                        alt.minSampleRateHz = minHz
                        alt.maxSampleRateHz = maxHz
                        for (rate in UsbDacCapabilities.STANDARD_PCM_RATES) {
                            if (rate in minHz..maxHz) alt.sampleRatesHz += rate
                        }
                    } else if (samFreqType > 0) {
                        var pos = offset + 8
                        for (i in 0 until samFreqType) {
                            if (pos + 3 > offset + length) break
                            val rate = readU24Le(buf, pos)
                            if (rate > 0) alt.sampleRatesHz += rate
                            pos += 3
                        }
                    }
                }
            }
        }
    }

    private fun parseEndpointDescriptor(
        buf: ByteArray,
        offset: Int,
        length: Int,
        alt: MutableAltBuilder,
    ) {
        val address = buf[offset + 2].toInt() and 0xFF
        val attributes = buf[offset + 3].toInt() and 0xFF
        val transferType = attributes and 0x03
        if (transferType != 0x01) return // Isochronous endpoints only

        val rawMaxPkt = readU16Le(buf, offset + 4)
        val maxPacketSize = (rawMaxPkt and 0x07FF) * (1 + ((rawMaxPkt ushr 11) and 0x03))
        val interval = (buf[offset + 6].toInt() and 0xFF).coerceAtLeast(1)
        val isIn = (address and 0x80) != 0

        if (!isIn) {
            val syncBits = (attributes ushr 2) and 0x03
            alt.outEndpointAddress = address
            alt.outMaxPacketSize = maxPacketSize
            alt.outInterval = interval
            alt.outSyncType = when (syncBits) {
                1 -> UsbSyncType.ASYNCHRONOUS
                2 -> UsbSyncType.ADAPTIVE
                3 -> UsbSyncType.SYNCHRONOUS
                else -> UsbSyncType.NONE
            }
            if (length >= 9) {
                alt.outSynchAddress = buf[offset + 8].toInt() and 0xFF
            }
        } else {
            val matchesSynch = alt.outSynchAddress == 0 || alt.outSynchAddress == address
            if (matchesSynch && maxPacketSize >= 3) {
                alt.feedbackEndpointAddress = address
                alt.feedbackMaxPacketSize = maxPacketSize
            }
        }
    }

    private fun buildAltSetting(
        b: MutableAltBuilder,
        clockSources: Map<Int, UsbAudioClockSource>,
        terminalClockMap: Map<Int, Int>,
        quirk: UsbDacQuirk,
    ): UsbAudioAltSetting? {
        if (b.outEndpointAddress == 0 || b.outMaxPacketSize <= 0 || b.channels <= 0) return null
        if (b.formatType != FORMAT_TYPE_I) return null
        if (b.subframeSizeBytes <= 0 || b.bitResolution <= 0) return null

        val isExplicitNativeDsd = when (b.uacVersion) {
            UsbAudioClassVersion.UAC2 ->
                (b.rawFormatTag and UAC2_FORMAT_RAW_DATA_BIT) != 0L &&
                    b.subframeSizeBytes == 4 &&
                    b.bitResolution == 32
            UsbAudioClassVersion.UAC1 ->
                b.rawFormatTag == UAC1_FORMAT_TAG_DSD_RAW &&
                    b.subframeSizeBytes == 4 &&
                    b.bitResolution == 32
        }
        val isPcm = when (b.uacVersion) {
            UsbAudioClassVersion.UAC2 -> (b.rawFormatTag and UAC2_FORMAT_PCM_BIT) != 0L
            UsbAudioClassVersion.UAC1 -> b.rawFormatTag == UAC1_FORMAT_TAG_PCM
        }
        if (!isExplicitNativeDsd && !isPcm) return null

        val formatKind = when {
            isExplicitNativeDsd && quirk.nativeDsdLittleEndian -> UsbAudioFormatKind.NATIVE_DSD_LE
            isExplicitNativeDsd -> UsbAudioFormatKind.NATIVE_DSD_BE
            else -> UsbAudioFormatKind.PCM
        }

        val clockId = terminalClockMap[b.terminalLink] ?: clockSources.keys.firstOrNull() ?: 0
        val resolvedRates = if (b.sampleRatesHz.isNotEmpty()) {
            b.sampleRatesHz.distinct().sorted()
        } else {
            clockSources[clockId]?.sampleRatesHz.orEmpty()
        }

        return UsbAudioAltSetting(
            interfaceNumber = b.interfaceNumber,
            alternateSetting = b.alternateSetting,
            uacVersion = b.uacVersion,
            formatKind = formatKind,
            channels = b.channels,
            subframeSizeBytes = b.subframeSizeBytes,
            bitResolution = b.bitResolution,
            terminalLink = b.terminalLink,
            clockSourceId = clockId,
            sampleRatesHz = resolvedRates,
            isContinuousSampleRate = b.isContinuousSampleRate,
            minSampleRateHz = b.minSampleRateHz,
            maxSampleRateHz = b.maxSampleRateHz,
            outEndpoint = UsbIsoEndpointSpec(
                address = b.outEndpointAddress,
                maxPacketSize = b.outMaxPacketSize,
                interval = b.outInterval,
                syncType = b.outSyncType,
                feedbackEndpointAddress = b.feedbackEndpointAddress,
                feedbackMaxPacketSize = b.feedbackMaxPacketSize,
            ),
            rawFormatTag = b.rawFormatTag,
            isExplicitNativeDsd = isExplicitNativeDsd,
        )
    }

    private fun readU16Le(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)

    private fun readU24Le(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or
            ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16)

    private fun readU32Le(buf: ByteArray, off: Int): Long =
        (buf[off].toLong() and 0xFFL) or
            ((buf[off + 1].toLong() and 0xFFL) shl 8) or
            ((buf[off + 2].toLong() and 0xFFL) shl 16) or
            ((buf[off + 3].toLong() and 0xFFL) shl 24)
}
