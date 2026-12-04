package com.amplayer.navidrome.core.playback.output

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothCodecConfig
import android.bluetooth.BluetoothCodecStatus
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Observes the active Bluetooth A2DP negotiated codec using only public Android APIs and
 * existing permissions. Never requests permissions or guesses when the codec is unexposed.
 */
internal class BluetoothCodecObserver(
    private val context: Context,
    private val publishLabel: (String?) -> Unit,
) {
    private var observedAddress: String? = null
    private var codecReceiver: BroadcastReceiver? = null

    @SuppressLint("MissingPermission")
    fun observe(address: String?) {
        val nextAddress = address?.takeIf(String::isNotBlank)
        if (codecReceiver != null && nextAddress.equals(observedAddress, ignoreCase = true) &&
            hasBluetoothPermission(context)
        ) return
        stop()
        if (nextAddress == null || !hasBluetoothPermission(context)) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (codecReceiver !== this || intent == null) return
                if (!hasBluetoothPermission(context)) {
                    stop()
                    return
                }
                if (!extractDevice(intent)?.address.equals(nextAddress, ignoreCase = true)) return
                when (intent.action) {
                    ACTION_CODEC_CONFIG_CHANGED -> publishLabel(extractCodecStatus(intent)?.codecConfig?.let(::formatCodecConfigLabel))
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                        val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                        if (state != BluetoothProfile.STATE_CONNECTED) publishLabel(null)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_CODEC_CONFIG_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        }
        if (runCatching {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        }.isSuccess) {
            observedAddress = nextAddress
            codecReceiver = receiver
        }
    }

    fun stop() {
        val previous = codecReceiver
        codecReceiver = null
        observedAddress = null
        if (previous != null) runCatching { context.unregisterReceiver(previous) }
        publishLabel(null)
    }

    @Suppress("DEPRECATION")
    private fun extractDevice(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    @Suppress("DEPRECATION")
    private fun extractCodecStatus(intent: Intent): BluetoothCodecStatus? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothCodecStatus.EXTRA_CODEC_STATUS, BluetoothCodecStatus::class.java)
        } else {
            intent.getParcelableExtra(BluetoothCodecStatus.EXTRA_CODEC_STATUS)
        }

    private fun formatCodecConfigLabel(config: BluetoothCodecConfig): String? {
        val extendedName = if (Build.VERSION.SDK_INT >= 33) {
            config.extendedCodecType?.codecName
        } else {
            null
        }
        return BluetoothCodecFormatter.format(
            codecType = config.codecType,
            extendedCodecName = extendedName,
            sampleRateFlags = config.sampleRate,
            bitsPerSampleFlags = config.bitsPerSample,
        )
    }

    companion object {
        // Standard system broadcast string matching BluetoothA2dp.ACTION_CODEC_CONFIG_CHANGED.
        internal const val ACTION_CODEC_CONFIG_CHANGED =
            "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"

        fun hasBluetoothPermission(context: Context): Boolean {
            val perm = if (Build.VERSION.SDK_INT >= 31) {
                Manifest.permission.BLUETOOTH_CONNECT
            } else {
                Manifest.permission.BLUETOOTH
            }
            return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }
    }
}

internal object BluetoothCodecFormatter {
    fun format(
        codecType: Int,
        extendedCodecName: String?,
        sampleRateFlags: Int,
        bitsPerSampleFlags: Int,
    ): String? {
        val baseName = resolveCodecName(codecType, extendedCodecName) ?: return null
        val rate = formatSampleRate(sampleRateFlags)
        val bits = formatBitsPerSample(bitsPerSampleFlags)
        return buildString {
            append(baseName)
            if (rate != null || bits != null) {
                append(" (")
                if (rate != null) append(rate)
                if (rate != null && bits != null) append(" / ")
                if (bits != null) append(bits)
                append(')')
            }
        }
    }

    fun resolveCodecName(codecType: Int, extendedCodecName: String?): String? {
        val cleanExtended = extendedCodecName?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanExtended != null) {
            val upper = cleanExtended.uppercase()
            return when {
                "LHDC" in upper -> cleanExtended
                "LDAC" in upper -> "LDAC"
                "APTX_HD" in upper || "APTX HD" in upper -> "aptX HD"
                "APTX_ADAPTIVE" in upper || "APTX ADAPTIVE" in upper -> "aptX Adaptive"
                "APTX_LOSSLESS" in upper || "APTX LOSSLESS" in upper -> "aptX Lossless"
                "APTX" in upper -> "aptX"
                "LC3" in upper -> "LC3"
                "OPUS" in upper -> "Opus"
                "AAC" in upper -> "AAC"
                "SBC" in upper -> "SBC"
                else -> cleanExtended
            }
        }
        return when (codecType) {
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_LDAC -> "LDAC"
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_APTX_HD -> "aptX HD"
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_APTX -> "aptX"
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_AAC -> "AAC"
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_SBC -> "SBC"
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_LC3 -> "LC3"
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_OPUS -> "Opus"
            BluetoothCodecConfig.SOURCE_CODEC_TYPE_INVALID -> null
            else -> null
        }
    }

    private fun formatSampleRate(flags: Int): String? = when (flags) {
        BluetoothCodecConfig.SAMPLE_RATE_192000 -> "192 kHz"
        BluetoothCodecConfig.SAMPLE_RATE_176400 -> "176.4 kHz"
        BluetoothCodecConfig.SAMPLE_RATE_96000 -> "96 kHz"
        BluetoothCodecConfig.SAMPLE_RATE_88200 -> "88.2 kHz"
        BluetoothCodecConfig.SAMPLE_RATE_48000 -> "48 kHz"
        BluetoothCodecConfig.SAMPLE_RATE_44100 -> "44.1 kHz"
        else -> null
    }

    private fun formatBitsPerSample(flags: Int): String? = when (flags) {
        BluetoothCodecConfig.BITS_PER_SAMPLE_32 -> "32-bit"
        BluetoothCodecConfig.BITS_PER_SAMPLE_24 -> "24-bit"
        BluetoothCodecConfig.BITS_PER_SAMPLE_16 -> "16-bit"
        else -> null
    }
}
