package com.amplayer.navidrome.core.playback.media.dsd

import android.media.AudioFormat
import androidx.media3.common.C
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Pure-algorithm DoP v1.1 (DSD over PCM) encapsulator packing 16 DSD bits per channel per
 * 24-bit or 32-bit integer PCM frame with alternating `0x05` / `0xFA` marker bytes in the MSB.
 */
internal class DopEncapsulator(
    private val pcmEncoding: Int,
    private val lsbFirst: Boolean,
) {
    init {
        require(pcmEncoding == C.ENCODING_PCM_24BIT || pcmEncoding == C.ENCODING_PCM_32BIT) {
            "DoP requires 24-bit or 32-bit integer PCM, got $pcmEncoding"
        }
    }

    val bytesPerSample: Int = if (pcmEncoding == C.ENCODING_PCM_32BIT) 4 else 3
    private var nextOddMarker = false

    fun reset() {
        nextOddMarker = false
    }

    /**
     * Encodes planar DSD channel blocks (e.g. DSF) into little-endian DoP integer PCM frames.
     * Consumes `frames * 2` DSD bytes per channel starting at `offsetInChannel`.
     */
    fun encodePlanar(
        dsdBytes: ByteArray,
        channelStride: Int,
        offsetInChannel: Int,
        frames: Int,
        channels: Int,
        outBuffer: ByteBuffer,
    ) {
        for (f in 0 until frames) {
            val marker = currentMarkerAndToggle()
            val chByteOffset = offsetInChannel + f * 2
            for (ch in 0 until channels) {
                val base = ch * channelStride + chByteOffset
                val b0 = normalizeDsdByte(dsdBytes[base])
                val b1 = normalizeDsdByte(dsdBytes[base + 1])
                writeDoPSample(outBuffer, marker, b0, b1)
            }
        }
    }

    /**
     * Encodes byte-interleaved DSD frames (e.g. DFF, 1 byte per channel interleaved) into
     * little-endian DoP integer PCM frames. Consumes `frames * 2 * channels` bytes from `offset`.
     */
    fun encodeInterleaved(
        dsdBytes: ByteArray,
        offset: Int,
        frames: Int,
        channels: Int,
        outBuffer: ByteBuffer,
    ) {
        val groupBytes = channels * 2
        for (f in 0 until frames) {
            val marker = currentMarkerAndToggle()
            val frameBase = offset + f * groupBytes
            for (ch in 0 until channels) {
                val b0 = normalizeDsdByte(dsdBytes[frameBase + ch])
                val b1 = normalizeDsdByte(dsdBytes[frameBase + channels + ch])
                writeDoPSample(outBuffer, marker, b0, b1)
            }
        }
    }

    private fun currentMarkerAndToggle(): Byte {
        val marker = if (nextOddMarker) MARKER_ODD else MARKER_EVEN
        nextOddMarker = !nextOddMarker
        return marker
    }

    private fun normalizeDsdByte(raw: Byte): Byte =
        if (lsbFirst) BIT_REVERSE_TABLE[raw.toInt() and 0xFF] else raw

    private fun writeDoPSample(outBuffer: ByteBuffer, marker: Byte, olderMsb: Byte, newerMsb: Byte) {
        if (pcmEncoding == C.ENCODING_PCM_32BIT) {
            outBuffer.put(0x00)
        }
        outBuffer.put(newerMsb)
        outBuffer.put(olderMsb)
        outBuffer.put(marker)
    }

    companion object {
        const val MARKER_EVEN: Byte = 0x05
        const val MARKER_ODD: Byte = 0xFA.toByte()

        private val BIT_REVERSE_TABLE = ByteArray(256) { value ->
            var b = value
            var rev = 0
            repeat(8) {
                rev = (rev shl 1) or (b and 1)
                b = b ushr 1
            }
            rev.toByte()
        }
    }
}

internal data class DopGateInput(
    val dsdOutputMode: DsdOutputMode,
    val directBypass: Boolean,
    val playbackSpeed: Float,
    val playerVolume: Float,
    val deviceCategory: AudioDeviceCategory?,
    val mixerStatus: MixerNegotiationStatus,
    val dsdSampleRateHz: Int,
    val supportedSampleRatesHz: List<Int>,
    val supportedPcmEncodings: List<Int>,
    val negotiatedMixerSampleRateHz: Int? = null,
    val negotiatedMixerEncoding: Int? = null,
    val isOffload: Boolean = false,
    val isTunneling: Boolean = false,
    val isUsbExclusiveActive: Boolean = false,
    val usbSupportsVerifiedDop: Boolean = false,
    val usbSupportsVerifiedNativeDsd: Boolean = false,
    val usbHasActiveDsp: Boolean = false,
    val sourceSupportsBitPerfect: Boolean = true,
)

internal data class DopGateDecision(
    val allowed: Boolean,
    val targetSampleRateHz: Int? = null,
    val targetPcmEncoding: Int? = null,
    val deliveryMode: DsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
    val reason: String,
)

/**
 * Strict fail-closed safety gate for DoP (DSD over PCM).
 * Any unmet requirement immediately forces safe [DsdDeliveryMode.DSD_TO_PCM] conversion.
 */
internal object DopSafetyGate {

    fun evaluate(input: DopGateInput): DopGateDecision {
        if (!input.sourceSupportsBitPerfect) {
            return fallback("Source does not allow bit-perfect output")
        }
        if (input.isUsbExclusiveActive) {
            return evaluateUsbExclusive(input)
        }
        if (input.dsdOutputMode != DsdOutputMode.PREFER_DOP) {
            return fallback("DoP output mode disabled")
        }
        if (!input.directBypass) {
            return fallback("Direct bypass required for DoP")
        }
        if (abs(input.playbackSpeed - 1.0f) > 1e-5f) {
            return fallback("Non-unity playback speed incompatible with DoP")
        }
        if (abs(input.playerVolume - 1.0f) > 1e-5f) {
            return fallback("Non-unity software volume incompatible with DoP")
        }
        if (input.isOffload || input.isTunneling) {
            return fallback("Offload/tunneling incompatible with DoP")
        }
        if (input.deviceCategory != AudioDeviceCategory.USB_DAC) {
            return fallback("USB DAC required for DoP")
        }
        if (input.mixerStatus != MixerNegotiationStatus.BIT_PERFECT_ACTIVE) {
            return fallback("Android 14+ Bit-Perfect mixer not active")
        }
        if (input.dsdSampleRateHz <= 0 || input.dsdSampleRateHz % 16 != 0) {
            return fallback("Invalid DSD sample rate for DoP: ${input.dsdSampleRateHz}")
        }
        val requiredDopRate = input.dsdSampleRateHz / 16
        if (requiredDopRate < 176_400) {
            return fallback("DoP rate $requiredDopRate Hz below minimum 176.4 kHz")
        }
        val rateSupported = requiredDopRate in input.supportedSampleRatesHz ||
            input.negotiatedMixerSampleRateHz == requiredDopRate
        if (!rateSupported) {
            return fallback("USB DAC does not report $requiredDopRate Hz support")
        }
        if (input.negotiatedMixerSampleRateHz != null && input.negotiatedMixerSampleRateHz != requiredDopRate) {
            return fallback("Bit-Perfect mixer rate ${input.negotiatedMixerSampleRateHz} Hz != $requiredDopRate Hz")
        }

        val targetEncoding = resolveHighPrecisionIntegerEncoding(
            negotiatedMixerEncoding = input.negotiatedMixerEncoding,
            supportedPcmEncodings = input.supportedPcmEncodings,
        ) ?: return fallback("USB DAC lacks >=24-bit integer PCM support for DoP")

        return DopGateDecision(
            allowed = true,
            targetSampleRateHz = requiredDopRate,
            targetPcmEncoding = targetEncoding,
            deliveryMode = DsdDeliveryMode.DOP,
            reason = "Verified Bit-Perfect DoP $requiredDopRate Hz",
        )
    }

    private fun evaluateUsbExclusive(input: DopGateInput): DopGateDecision {
        if (input.dsdOutputMode == DsdOutputMode.ALWAYS_PCM) {
            return fallback("DSD output mode set to Always PCM")
        }
        if (input.usbHasActiveDsp) {
            return fallback("EQ enabled; converted to PCM")
        }
        if (abs(input.playbackSpeed - 1.0f) > 1e-5f) {
            return fallback("Non-unity playback speed incompatible with DSD direct output")
        }
        if (abs(input.playerVolume - 1.0f) > 1e-5f) {
            return fallback("Non-unity software volume incompatible with DSD direct output")
        }
        if (input.isOffload || input.isTunneling) {
            return fallback("Offload/tunneling incompatible with USB exclusive direct output")
        }
        if (input.dsdSampleRateHz <= 0 || input.dsdSampleRateHz % 16 != 0) {
            return fallback("Invalid DSD sample rate: ${input.dsdSampleRateHz}")
        }
        val carrierRate = input.dsdSampleRateHz / 16
        if (carrierRate < 176_400) {
            return fallback("Carrier rate $carrierRate Hz below minimum 176.4 kHz")
        }
        val canNative = input.usbSupportsVerifiedNativeDsd &&
            (input.dsdOutputMode == DsdOutputMode.AUTO || input.dsdOutputMode == DsdOutputMode.PREFER_NATIVE_DSD)
        if (canNative) {
            return DopGateDecision(
                allowed = true,
                targetSampleRateHz = carrierRate,
                targetPcmEncoding = C.ENCODING_PCM_32BIT,
                deliveryMode = DsdDeliveryMode.NATIVE_DSD,
                reason = "USB Exclusive Native DSD (${input.dsdSampleRateHz} Hz)",
            )
        }
        val canDop = input.usbSupportsVerifiedDop &&
            (input.dsdOutputMode == DsdOutputMode.AUTO ||
                input.dsdOutputMode == DsdOutputMode.PREFER_DOP ||
                input.dsdOutputMode == DsdOutputMode.PREFER_NATIVE_DSD)
        if (!canDop) {
            return fallback("DAC unverified for DoP")
        }
        if (carrierRate !in input.supportedSampleRatesHz) {
            return fallback("Device does not support ${formatKhz(carrierRate)}")
        }
        val targetEncoding = resolveHighPrecisionIntegerEncoding(
            negotiatedMixerEncoding = input.negotiatedMixerEncoding,
            supportedPcmEncodings = input.supportedPcmEncodings,
        ) ?: return fallback("USB DAC lacks >=24-bit integer PCM support for DoP")
        return DopGateDecision(
            allowed = true,
            targetSampleRateHz = carrierRate,
            targetPcmEncoding = targetEncoding,
            deliveryMode = DsdDeliveryMode.DOP,
            reason = "USB Exclusive DoP ${formatKhz(carrierRate)}",
        )
    }

    private fun formatKhz(rateHz: Int): String =
        if (rateHz % 1000 == 0) "${rateHz / 1000} kHz" else "${rateHz / 1000.0} kHz"

    private fun resolveHighPrecisionIntegerEncoding(
        negotiatedMixerEncoding: Int?,
        supportedPcmEncodings: List<Int>,
    ): Int? {
        if (negotiatedMixerEncoding != null) {
            return when (negotiatedMixerEncoding) {
                AudioFormat.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT -> C.ENCODING_PCM_32BIT
                AudioFormat.ENCODING_PCM_24BIT_PACKED, C.ENCODING_PCM_24BIT -> C.ENCODING_PCM_24BIT
                else -> null
            }
        }
        val has32 = supportedPcmEncodings.any {
            it == AudioFormat.ENCODING_PCM_32BIT || it == C.ENCODING_PCM_32BIT
        }
        if (has32) return C.ENCODING_PCM_32BIT
        val has24 = supportedPcmEncodings.any {
            it == AudioFormat.ENCODING_PCM_24BIT_PACKED || it == C.ENCODING_PCM_24BIT
        }
        if (has24) return C.ENCODING_PCM_24BIT
        return null
    }

    private fun fallback(reason: String): DopGateDecision = DopGateDecision(
        allowed = false,
        targetSampleRateHz = null,
        targetPcmEncoding = null,
        deliveryMode = DsdDeliveryMode.DSD_TO_PCM,
        reason = reason,
    )
}
