package com.amplayer.navidrome.automation.diagnostics

import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import com.amplayer.navidrome.core.playback.usb.UsbAudioDiagnosticsBridge
import com.amplayer.navidrome.core.playback.usb.UsbDiagnosticsSnapshot
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
private data class UsbAudioDiagnosticEventDto(
    val timestampMs: Long,
    val event: String,
    val deviceKey: String? = null,
    val state: String,
    val mode: String? = null,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val xruns: Int = 0,
    val reason: String? = null,
)

@Serializable
private data class UsbAudioDiagnosticsSnapshotDto(
    val sourceId: String,
    val schemaVersion: Int,
    val unitSummary: String,
    val supportedModes: List<String>,
    val costTier: String,
    val sensitivityLevel: String,
    val active: Boolean,
    val correlationId: String? = null,
    val connectionState: String,
    val activeDeviceKey: String? = null,
    val negotiatedMode: String,
    val wireSampleRateHz: Int = 0,
    val wireBitDepth: Int = 0,
    val bitPerfect: Boolean = false,
    val dacLockStatusKnown: Boolean = false,
    val totalXruns: Int = 0,
    val lastFallbackReason: String? = null,
    val lastDisconnectReason: String? = null,
    val recentEvents: List<UsbAudioDiagnosticEventDto> = emptyList(),
)

/**
 * Redacted L2 diagnostics source for USB DAC exclusive sessions.
 * Gated by [DiagnosticsGate.BIT_PLAYBACK]; emits only negotiated mode, sample rate, bit depth,
 * xruns, privacy-safe device VID:PID key, and redacted fallback/disconnect reasons — NEVER USB
 * serial numbers, private file paths, or credentialed URLs.
 */
@Singleton
class UsbAudioDiagnosticsSource internal constructor(
    private val snapshotProvider: () -> UsbDiagnosticsSnapshot,
) : DiagnosticsSource {

    @Inject
    constructor() : this(snapshotProvider = UsbAudioDiagnosticsBridge::snapshot)

    override val descriptor: DiagnosticsSourceDescriptor = DiagnosticsSourceDescriptor(
        id = SOURCE_ID,
        domain = DOMAIN,
        gateBit = DiagnosticsGate.BIT_PLAYBACK,
        summary = "USB DAC exclusive negotiated mode, sample rate, bit depth, xruns, and redacted disconnect/fallback reasons " +
            "(units=$UNIT_SUMMARY, modes=${SUPPORTED_MODES.joinToString(",")}, " +
            "cost=$COST_TIER, sensitivity=$SENSITIVITY_LEVEL)",
        redactionPolicy = SENSITIVITY_LEVEL,
        schemaVersion = SCHEMA_VERSION,
    )

    override suspend fun collectSnapshotJson(
        correlationId: String?,
        maxBytes: Int,
    ): String {
        val active = DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)
        val snap = if (active) snapshotProvider() else UsbDiagnosticsSnapshot(
            connectionState = "disabled",
            activeDeviceKey = null,
            negotiatedMode = "system",
            wireSampleRateHz = 0,
            wireBitDepth = 0,
            bitPerfect = false,
            dacLockStatusKnown = false,
            totalXruns = 0,
            lastFallbackReason = null,
            lastDisconnectReason = null,
            recentEvents = emptyList(),
        )
        val dto = UsbAudioDiagnosticsSnapshotDto(
            sourceId = SOURCE_ID,
            schemaVersion = SCHEMA_VERSION,
            unitSummary = UNIT_SUMMARY,
            supportedModes = SUPPORTED_MODES,
            costTier = COST_TIER,
            sensitivityLevel = SENSITIVITY_LEVEL,
            active = active,
            correlationId = correlationId,
            connectionState = snap.connectionState,
            activeDeviceKey = snap.activeDeviceKey,
            negotiatedMode = snap.negotiatedMode,
            wireSampleRateHz = snap.wireSampleRateHz,
            wireBitDepth = snap.wireBitDepth,
            bitPerfect = snap.bitPerfect,
            dacLockStatusKnown = snap.dacLockStatusKnown,
            totalXruns = snap.totalXruns,
            lastFallbackReason = UsbAudioDiagnosticsBridge.sanitizeRedactedText(snap.lastFallbackReason),
            lastDisconnectReason = UsbAudioDiagnosticsBridge.sanitizeRedactedText(snap.lastDisconnectReason),
            recentEvents = snap.recentEvents.map { ev ->
                UsbAudioDiagnosticEventDto(
                    timestampMs = ev.timestampMs,
                    event = ev.event,
                    deviceKey = ev.deviceKey,
                    state = ev.state,
                    mode = ev.mode,
                    sampleRateHz = ev.sampleRateHz,
                    bitDepth = ev.bitDepth,
                    xruns = ev.xruns,
                    reason = UsbAudioDiagnosticsBridge.sanitizeRedactedText(ev.reason),
                )
            },
        )
        return AutomationJson.encodeToString(dto)
    }

    companion object {
        const val SOURCE_ID: String = "playback.usb_audio"
        const val DOMAIN: String = "playback"
        const val SCHEMA_VERSION: Int = 1
        const val UNIT_SUMMARY: String = "hz,bits,count,enum"
        val SUPPORTED_MODES: List<String> = listOf("snapshot")
        const val COST_TIER: String = "low"
        const val SENSITIVITY_LEVEL: String = "redacted_device_key_no_serial_no_paths_no_urls"
    }
}
