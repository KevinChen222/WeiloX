package com.amplayer.navidrome.core.automation.diagnostics

import com.amplayer.navidrome.core.automation.navigation.UiNavigationResult
import com.amplayer.navidrome.core.automation.protocol.AUTOMATION_PROTOCOL_VERSION
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

const val DIAGNOSTICS_SCHEMA_VERSION: Int = 1

/**
 * Compact JSON codec for high-frequency JSONL streams (`frames.jsonl`, `steps.jsonl`,
 * `logs.jsonl`, `shot-index.jsonl`) omitting default/null fields to keep bundles small.
 */
val DiagnosticsStreamJson: Json = Json {
    encodeDefaults = false
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * Capture modes accepted by diagnostics `prepare`, `start`, and `goto` calls.
 */
@Serializable
enum class DiagnosticsCaptureMode(val wireName: String) {
    @SerialName("off")
    OFF("off"),

    @SerialName("trace")
    TRACE("trace"),

    @SerialName("shots")
    SHOTS("shots"),

    @SerialName("video")
    VIDEO("video"),
    ;

    companion object {
        private val byWireName: Map<String, DiagnosticsCaptureMode> =
            entries.associateBy { it.wireName }

        fun fromWireName(raw: String?): DiagnosticsCaptureMode? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWireName::get)
    }
}

/**
 * Canonical capture status wire tokens kept strictly separate from navigation status.
 */
object DiagnosticsCaptureStatuses {
    const val IDLE: String = "idle"
    const val PREPARED: String = "prepared"
    const val CAPTURING: String = "capturing"
    const val COMPLETE: String = "complete"
    const val PARTIAL: String = "partial"
    const val UNAVAILABLE: String = "unavailable"
    const val FAILED: String = "failed"
    const val ABORTED_SENSITIVE: String = "aborted_sensitive"
    const val ABORTED_BACKGROUND: String = "aborted_background"
    const val ABORTED_LOCKED: String = "aborted_locked"
    const val ABORTED_REVOKED: String = "aborted_revoked"
}

/**
 * Machine-readable error codes specific to diagnostics sessions, shot ingestion, and packaging.
 */
object DiagnosticsErrorCodes {
    const val INVALID_CAPTURE_MODE: String = "invalid_capture_mode"
    const val SENSITIVE_SCREEN_ACTIVE: String = "sensitive_screen_active"
    const val INSUFFICIENT_STORAGE: String = "insufficient_storage"
    const val SESSION_NOT_FOUND: String = "diagnostics_session_not_found"
    const val SESSION_ALREADY_STARTED: String = "diagnostics_session_already_started"
    const val SESSION_ALREADY_ACTIVE: String = "diagnostics_session_already_active"
    const val SESSION_ABORTED: String = "diagnostics_session_aborted"
    const val SESSION_FINALIZED: String = "diagnostics_session_finalized"
    const val REQUEST_ID_ALREADY_USED: String = "diagnostics_request_id_already_used"
    const val CAPTURE_ABORTED: String = "capture_aborted"
    const val SHOT_NODE_INVALID: String = "shot_node_invalid"
    const val SHOT_NODE_REPLAY: String = "shot_node_replay"
    const val INVALID_PNG: String = "invalid_png"
    const val SHOT_LIMIT_EXCEEDED: String = "shot_limit_exceeded"
    const val ARTIFACT_NOT_FOUND: String = "artifact_not_found"
    const val ARTIFACT_NOT_READY: String = "artifact_not_ready"
    const val SCREENRECORD_UNAVAILABLE: String = "screenrecord_unavailable"
    const val VIDEO_UPLOAD_REPLAY: String = "video_upload_replay"
    const val INVALID_MP4: String = "invalid_mp4"
    const val VIDEO_SIZE_EXCEEDED: String = "video_size_exceeded"
}

/**
 * Standard checkpoint names emitted during `shots` mode capture.
 */
object DiagnosticsShotCheckpoints {
    const val START: String = "start"
    const val PAGE_STABLE: String = "pageStable"
    const val TARGET_STABLE: String = "targetStable"
    const val STICKY_BEFORE: String = "stickyBefore"
    const val STICKY_AFTER: String = "stickyAfter"
    const val FAILURE: String = "failure"
}

@Serializable
data class DiagnosticsClockAnchorDto(
    val t0MonoNanos: Long,
    val t0BootNanos: Long,
    val t0WallEpochMs: Long,
    val wallClockJumpMs: Long = 0L,
    val wallClockJumped: Boolean = false,
)

@Serializable
data class DiagnosticsManifest(
    val schemaVersion: Int = DIAGNOSTICS_SCHEMA_VERSION,
    val requestId: String,
    val captureMode: DiagnosticsCaptureMode,
    val targetId: String? = null,
    val navigationStatus: String,
    val captureStatus: String,
    val startedAtElapsedMs: Long,
    val finishedAtElapsedMs: Long,
    val durationMs: Long,
    val clockAnchor: DiagnosticsClockAnchorDto,
    val appRouteStart: String? = null,
    val appRouteEnd: String? = null,
    val activeGateMaskDuringRun: Long = 0L,
    val stepCount: Int = 0,
    val frameCount: Int = 0,
    val droppedFrames: Int = 0,
    val metricsCallbacksDropped: Int = 0,
    val logCount: Int = 0,
    val shotCount: Int = 0,
    val hasVideo: Boolean = false,
    val videoFile: String? = null,
    val videoIndexFile: String? = null,
    val videoRedactedDropped: Boolean = false,
    val files: List<String> = emptyList(),
    val errorCode: String? = null,
    val message: String? = null,
)

@Serializable
data class DiagnosticsStepEntry(
    val step: Int,
    val action: String,
    val from: String,
    val to: String,
    val tStartMs: Long,
    val tEndMs: Long,
    val durationMs: Long,
    val ok: Boolean = true,
    val checkpoint: String? = null,
    val errorCode: String? = null,
    val preRollMs: Long? = null,
    val postRollMs: Long? = null,
)

@Serializable
data class DiagnosticsFrameDeltaRecord(
    val seq: Long,
    val tMs: Long,
    val keyframe: Boolean = false,
    val gap: Boolean = false,
    val droppedFrames: Int = 0,
    val stepIndex: Int? = null,
    val janky: Boolean = false,
    val frameDurationMs: Float? = null,
    val changed: Map<String, Float> = emptyMap(),
    val removed: List<String> = emptyList(),
)

@Serializable
data class DiagnosticsLogLine(
    val seq: Long,
    val tMs: Long,
    val source: String,
    val level: String = "info",
    val domain: String = "diagnostics",
    val correlationId: String? = null,
    val message: String,
    val fields: Map<String, String> = emptyMap(),
    val snapshot: JsonElement? = null,
)

@Serializable
data class DiagnosticsObservation(
    val key: String,
    val value: String,
    val unit: String? = null,
    val stepIndex: Int? = null,
    val tStartMs: Long? = null,
    val tEndMs: Long? = null,
)

@Serializable
data class DiagnosticsInference(
    val code: String,
    val severity: String,
    val summary: String,
    val requiresPixelVerification: Boolean = true,
    val stepIndex: Int? = null,
    val tStartMs: Long? = null,
    val tEndMs: Long? = null,
    val elements: List<String> = emptyList(),
    val suggestedNextCaptureMode: DiagnosticsCaptureMode? = null,
    val evidence: Map<String, String> = emptyMap(),
)

@Serializable
data class DiagnosticsSummary(
    val schemaVersion: Int = DIAGNOSTICS_SCHEMA_VERSION,
    val requestId: String,
    val captureMode: DiagnosticsCaptureMode,
    val navigationStatus: String,
    val captureStatus: String,
    val durationMs: Long,
    val stepCount: Int,
    val frameCount: Int,
    val droppedFrames: Int,
    val metricsCallbacksDropped: Int,
    val jankyFrameCount: Int,
    val shotCount: Int,
    val hostWaitDurationMs: Long = 0L,
    val hostWaitDroppedFrames: Int = 0,
    val hostWaitGapEvents: Int = 0,
    val uiDroppedFrames: Int = droppedFrames,
    val timedFrameCount: Int = 0,
    val missedVsyncFrames: Int = 0,
    val telemetryDroppedFrames: Int = 0,
    val p50FrameMs: Float? = null,
    val p95FrameMs: Float? = null,
    val p99FrameMs: Float? = null,
    val maxFrameMs: Float? = null,
    val maxFrameIntervalMs: Long = 0L,
    val preSessionMetrics: DiagnosticsPhaseFrameMetrics? = null,
    val preRollMetrics: DiagnosticsPhaseFrameMetrics? = null,
    val actionMetrics: DiagnosticsPhaseFrameMetrics? = null,
    val postRollMetrics: DiagnosticsPhaseFrameMetrics? = null,
    val observations: List<DiagnosticsObservation> = emptyList(),
    val inferences: List<DiagnosticsInference> = emptyList(),
    val suggestedNextCaptureMode: DiagnosticsCaptureMode? = null,
)

@Serializable
data class ShotIndexEntry(
    val node: Int,
    val checkpoint: String,
    val fileName: String,
    val stepIndex: Int? = null,
    val tRequestedMs: Long,
    val tCapturedMs: Long,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val crc32: Long,
    val alignmentUncertain: Boolean = false,
    val status: String = "ok",
)

@Serializable
data class DiagnosticsPrepareResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val requestId: String,
    val captureMode: DiagnosticsCaptureMode,
    val targetId: String? = null,
    val ready: Boolean,
    val readyReason: String? = null,
    val captureStatus: String,
    val artifactUri: String,
    val readyUri: String,
    val nextShotUri: String? = null,
    val uploadShotUriPrefix: String? = null,
    val doneUri: String? = null,
    val uploadRecordingUri: String? = null,
    val syncMarkerEnabled: Boolean = false,
)

@Serializable
data class DiagnosticsStartResponse(
    val ok: Boolean,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val requestId: String,
    val captureMode: DiagnosticsCaptureMode,
    val targetId: String? = null,
    val navigationStatus: String,
    val captureStatus: String,
    val artifactReady: Boolean,
    val artifactUri: String,
    val navigationResult: UiNavigationResult? = null,
    val summary: DiagnosticsSummary? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

@Serializable
data class DiagnosticsShotUploadResponse(
    val ok: Boolean,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val requestId: String,
    val node: Int,
    val status: String,
    val sizeBytes: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val crc32: Long = 0L,
    val alignmentUncertain: Boolean = false,
    val errorCode: String? = null,
    val message: String? = null,
)

@Serializable
data class DiagnosticsRecordingUploadResponse(
    val ok: Boolean,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val requestId: String,
    val status: String,
    val sizeBytes: Long = 0L,
    val crc32: Long = 0L,
    val frameCount: Int = 0,
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val syncMethod: String? = null,
    val syncUncertain: Boolean = true,
    val syncErrorMs: Long = 0L,
    val errorCode: String? = null,
    val message: String? = null,
)
