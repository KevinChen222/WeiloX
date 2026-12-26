package com.amplayer.navidrome.core.playback.usb

import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState

data class UsbDiagnosticEvent(
    val timestampMs: Long,
    val event: String,
    val deviceKey: String?,
    val state: String,
    val mode: String?,
    val sampleRateHz: Int,
    val bitDepth: Int,
    val xruns: Int,
    val reason: String?,
)

data class UsbDiagnosticsSnapshot(
    val connectionState: String,
    val activeDeviceKey: String?,
    val negotiatedMode: String,
    val wireSampleRateHz: Int,
    val wireBitDepth: Int,
    val bitPerfect: Boolean,
    val dacLockStatusKnown: Boolean,
    val totalXruns: Int,
    val lastFallbackReason: String?,
    val lastDisconnectReason: String?,
    val recentEvents: List<UsbDiagnosticEvent>,
)

/**
 * Redacted L2 diagnostics recorder for USB DAC exclusive sessions.
 * Never stores USB serial numbers, file paths, or credentialed URLs.
 */
object UsbAudioDiagnosticsBridge {
    private const val MAX_EVENTS = 24
    private val lock = Any()
    private val events = ArrayDeque<UsbDiagnosticEvent>(MAX_EVENTS)

    private val urlCredRegex = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val filePathRegex = Regex("""(?:/(?:storage|data|sdcard|mnt|home|Users)/\S+|[A-Za-z]:\\\S+)""")
    private val serialTokenRegex = Regex("""(?i)\b(?:serial|sn|s/n)\s*[:=]\s*\S+""")

    @Volatile private var connectionState: UsbExclusiveConnectionState = UsbExclusiveConnectionState.DISABLED
    @Volatile private var activeDeviceKey: String? = null
    @Volatile private var negotiatedMode: String = "system"
    @Volatile private var wireSampleRateHz: Int = 0
    @Volatile private var wireBitDepth: Int = 0
    @Volatile private var bitPerfect: Boolean = false
    @Volatile private var dacLockStatusKnown: Boolean = false
    @Volatile private var totalXruns: Int = 0
    @Volatile private var lastFallbackReason: String? = null
    @Volatile private var lastDisconnectReason: String? = null

    fun recordState(
        state: UsbExclusiveConnectionState,
        deviceKey: String?,
        reason: UsbFallbackReason = UsbFallbackReason.NONE,
        detail: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val safeKey = sanitizeDeviceKey(deviceKey)
        val safeReason = sanitizeReason(reason, detail)
        connectionState = state
        activeDeviceKey = safeKey
        if (reason != UsbFallbackReason.NONE) {
            lastFallbackReason = safeReason
            if (reason == UsbFallbackReason.USB_DISCONNECTED ||
                reason == UsbFallbackReason.USB_PERMISSION_DENIED ||
                reason == UsbFallbackReason.AUDIO_FOCUS_LOST
            ) {
                lastDisconnectReason = safeReason
            }
        }
        appendEvent(
            UsbDiagnosticEvent(
                timestampMs = nowMs,
                event = "state",
                deviceKey = safeKey,
                state = state.wireKey,
                mode = negotiatedMode,
                sampleRateHz = wireSampleRateHz,
                bitDepth = wireBitDepth,
                xruns = totalXruns,
                reason = safeReason,
            ),
        )
    }

    fun recordNegotiation(
        deviceKey: String?,
        result: UsbNegotiationResult,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val safeKey = sanitizeDeviceKey(deviceKey)
        val modeLabel = when (result.routeKind) {
            UsbNegotiatedRouteKind.USB_NATIVE_DSD -> "usb_exclusive_native_dsd"
            UsbNegotiatedRouteKind.USB_DOP -> "usb_exclusive_dop"
            UsbNegotiatedRouteKind.USB_PCM -> if (result.dsdDeliveryMode == DsdDeliveryMode.DSD_TO_PCM) {
                "usb_exclusive_dsd_to_pcm"
            } else {
                "usb_exclusive_pcm"
            }
            UsbNegotiatedRouteKind.PAUSE_ON_DIRECT_FAILURE -> "paused_direct_failure"
            UsbNegotiatedRouteKind.SYSTEM_FALLBACK -> "system"
        }
        negotiatedMode = modeLabel
        wireSampleRateHz = result.wireSampleRateHz
        wireBitDepth = result.wireBitDepth
        bitPerfect = result.isBitPerfect
        dacLockStatusKnown = result.dacLockStatusKnown
        val safeReason = sanitizeReason(result.fallbackReason, result.fallbackDetail)
        if (safeReason != null) {
            lastFallbackReason = safeReason
        }
        appendEvent(
            UsbDiagnosticEvent(
                timestampMs = nowMs,
                event = "negotiate",
                deviceKey = safeKey,
                state = connectionState.wireKey,
                mode = modeLabel,
                sampleRateHz = result.wireSampleRateHz,
                bitDepth = result.wireBitDepth,
                xruns = totalXruns,
                reason = safeReason,
            ),
        )
    }

    fun recordXruns(deltaOrTotal: Int, deviceKey: String? = activeDeviceKey, nowMs: Long = System.currentTimeMillis()) {
        if (deltaOrTotal < 0) return
        totalXruns = deltaOrTotal
        appendEvent(
            UsbDiagnosticEvent(
                timestampMs = nowMs,
                event = "xrun",
                deviceKey = sanitizeDeviceKey(deviceKey),
                state = connectionState.wireKey,
                mode = negotiatedMode,
                sampleRateHz = wireSampleRateHz,
                bitDepth = wireBitDepth,
                xruns = totalXruns,
                reason = null,
            ),
        )
    }

    fun snapshot(): UsbDiagnosticsSnapshot {
        val recent = synchronized(lock) { events.toList() }
        return UsbDiagnosticsSnapshot(
            connectionState = connectionState.wireKey,
            activeDeviceKey = activeDeviceKey,
            negotiatedMode = negotiatedMode,
            wireSampleRateHz = wireSampleRateHz,
            wireBitDepth = wireBitDepth,
            bitPerfect = bitPerfect,
            dacLockStatusKnown = dacLockStatusKnown,
            totalXruns = totalXruns,
            lastFallbackReason = lastFallbackReason,
            lastDisconnectReason = lastDisconnectReason,
            recentEvents = recent,
        )
    }

    fun resetForTest() {
        synchronized(lock) {
            events.clear()
        }
        connectionState = UsbExclusiveConnectionState.DISABLED
        activeDeviceKey = null
        negotiatedMode = "system"
        wireSampleRateHz = 0
        wireBitDepth = 0
        bitPerfect = false
        dacLockStatusKnown = false
        totalXruns = 0
        lastFallbackReason = null
        lastDisconnectReason = null
    }

    fun sanitizeRedactedText(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return raw
            .replace(urlCredRegex, "[redacted-url]")
            .replace(filePathRegex, "[redacted-path]")
            .replace(serialTokenRegex, "[redacted-serial]")
            .take(120)
    }

    private fun sanitizeDeviceKey(raw: String?): String? = UsbSettingsCodec.sanitizeDeviceKey(raw)

    private fun sanitizeReason(reason: UsbFallbackReason, detail: String?): String? {
        if (reason == UsbFallbackReason.NONE && detail.isNullOrBlank()) return null
        val safeDetail = sanitizeRedactedText(detail)
        return when {
            reason != UsbFallbackReason.NONE && safeDetail != null -> "${reason.wireKey}:$safeDetail"
            reason != UsbFallbackReason.NONE -> reason.wireKey
            else -> safeDetail
        }
    }

    private fun appendEvent(event: UsbDiagnosticEvent) {
        synchronized(lock) {
            if (events.size >= MAX_EVENTS) {
                events.removeFirst()
            }
            events.addLast(event)
        }
    }
}
