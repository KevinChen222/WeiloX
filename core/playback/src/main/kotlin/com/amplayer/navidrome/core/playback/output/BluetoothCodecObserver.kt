package com.amplayer.navidrome.core.playback.output

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothCodecConfig
import android.bluetooth.BluetoothCodecStatus
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Observes the active Bluetooth A2DP negotiated codec using only public Android APIs and
 * existing permissions. Never requests permissions or guesses when the codec is unexposed.
 */
internal class BluetoothCodecObserver(
    private val context: Context,
) {
    private val _activeCodecLabel = MutableStateFlow<String?>(null)
    val activeCodecLabel: StateFlow<String?> = _activeCodecLabel.asStateFlow()

    @Volatile
    private var started = false

    @Volatile
    private var a2dpProxy: BluetoothA2dp? = null

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile == BluetoothProfile.A2DP) {
                a2dpProxy = proxy as? BluetoothA2dp
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.A2DP) {
                a2dpProxy = null
                _activeCodecLabel.value = null
            }
        }
    }

    private val codecReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent == null) return
            when (intent.action) {
                ACTION_CODEC_CONFIG_CHANGED -> {
                    val status = extractCodecStatus(intent)
                    _activeCodecLabel.value = status?.codecConfig?.let(::formatCodecConfigLabel)
                }
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                    if (state != BluetoothProfile.STATE_CONNECTED) {
                        _activeCodecLabel.value = null
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (started || !hasBluetoothPermission(context)) return
        started = true
        val filter = IntentFilter().apply {
            addAction(ACTION_CODEC_CONFIG_CHANGED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                codecReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED,
            )
        }
        runCatching {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = manager?.adapter ?: BluetoothAdapter.getDefaultAdapter()
            adapter?.getProfileProxy(context, profileListener, BluetoothProfile.A2DP)
        }
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { context.unregisterReceiver(codecReceiver) }
        runCatching {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = manager?.adapter ?: BluetoothAdapter.getDefaultAdapter()
            val proxy = a2dpProxy
            if (proxy != null) {
                adapter?.closeProfileProxy(BluetoothProfile.A2DP, proxy)
            }
        }
        a2dpProxy = null
        _activeCodecLabel.value = null
    }

    fun currentCodecLabelIfPermitted(): String? {
        if (!hasBluetoothPermission(context)) {
            _activeCodecLabel.value = null
            return null
        }
        if (!started) start()
        return _activeCodecLabel.value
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
