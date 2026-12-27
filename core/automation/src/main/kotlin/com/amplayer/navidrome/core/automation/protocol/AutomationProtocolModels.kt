package com.amplayer.navidrome.core.automation.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val AUTOMATION_PROTOCOL_VERSION: Int = 1

/**
 * Shared JSON configuration for automation protocol DTO serialization.
 */
val AutomationJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * Standard machine-readable error codes returned by automation IPC endpoints.
 */
object AutomationErrorCodes {
    const val SESSION_INACTIVE: String = "session_inactive"
    const val SCOPE_DENIED: String = "scope_denied"
    const val SELF_ELEVATION_FORBIDDEN: String = "self_elevation_forbidden"
    const val CALLER_DENIED: String = "caller_denied"
    const val INVALID_REQUEST_ID: String = "invalid_request_id"
    const val REQUEST_CONFLICT: String = "request_conflict"
    const val REQUEST_NOT_FOUND: String = "request_not_found"
    const val RESULT_NOT_READY: String = "result_not_ready"
    const val RESULT_TOO_LARGE: String = "result_too_large"
    const val REGISTRY_FULL: String = "registry_full"
    const val NOT_FOUND: String = "not_found"
    const val NOT_IMPLEMENTED: String = "not_implemented"
    const val BAD_REQUEST: String = "bad_request"
    const val EXECUTION_FAILED: String = "execution_failed"
    const val LIFECYCLE_INTERRUPTED: String = "lifecycle_interrupted"
    const val AWAITING_USER_CONFIRMATION: String = "awaiting_user_confirmation"
    const val PREAUTH_DISABLED: String = "preauth_disabled"
    const val PREAUTH_EXPIRED: String = "preauth_expired"
    const val DEVICE_LOCKED: String = "device_locked"
    const val APP_NOT_IN_FOREGROUND: String = "app_not_in_foreground"
    const val SCOPE_NOT_PREAUTHORIZED: String = "scope_not_preauthorized"
    const val AUTO_RENEW_DISABLED: String = "auto_renew_disabled"
}

@Serializable
enum class NavigationStatus {
    @SerialName("idle")
    IDLE,

    @SerialName("running")
    RUNNING,

    @SerialName("succeeded")
    SUCCEEDED,

    @SerialName("interrupted")
    INTERRUPTED,

    @SerialName("failed")
    FAILED,

    @SerialName("cancelled")
    CANCELLED,
}

@Serializable
enum class CaptureStatus {
    @SerialName("idle")
    IDLE,

    @SerialName("capturing")
    CAPTURING,

    @SerialName("captured")
    CAPTURED,

    @SerialName("interrupted")
    INTERRUPTED,

    @SerialName("blocked_sensitive")
    BLOCKED_SENSITIVE,

    @SerialName("failed")
    FAILED,
}

@Serializable
enum class MutationStatus {
    @SerialName("none")
    NONE,

    @SerialName("pending")
    PENDING,

    @SerialName("awaiting_confirmation")
    AWAITING_CONFIRMATION,

    @SerialName("committed")
    COMMITTED,

    @SerialName("committed_preserved")
    COMMITTED_PRESERVED,

    @SerialName("rejected")
    REJECTED,

    @SerialName("failed")
    FAILED,
}

@Serializable
enum class RequestLifecycleState {
    @SerialName("accepted")
    ACCEPTED,

    @SerialName("running")
    RUNNING,

    @SerialName("awaiting_user_confirmation")
    AWAITING_USER_CONFIRMATION,

    @SerialName("succeeded")
    SUCCEEDED,

    @SerialName("failed")
    FAILED,

    @SerialName("interrupted")
    INTERRUPTED,

    @SerialName("cancelled")
    CANCELLED,

    @SerialName("expired")
    EXPIRED,
    ;

    val isTerminal: Boolean
        get() = when (this) {
            SUCCEEDED, FAILED, INTERRUPTED, CANCELLED, EXPIRED -> true
            ACCEPTED, RUNNING, AWAITING_USER_CONFIRMATION -> false
        }
}

@Serializable
data class DiagnosticsSourceSummaryDto(
    val id: String,
    val domain: String,
    val gateBit: Long,
    val active: Boolean,
    val summary: String,
    val redactionPolicy: String,
    val schemaVersion: Int,
)

@Serializable
data class CapabilitiesResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val sessionActive: Boolean,
    val sessionId: String? = null,
    val remainingDurationMs: Long = 0L,
    val grantedScopes: List<String> = emptyList(),
    val supportedEndpoints: List<String> = emptyList(),
    val supportedMethods: List<String> = emptyList(),
    val mcpBridgeEnabled: Boolean = false,
    val diagnosticsGateMask: Long = 0L,
    val diagnosticsSources: List<DiagnosticsSourceSummaryDto> = emptyList(),
    val extensions: List<String> = emptyList(),
)

@Serializable
data class DiagnosticsSourcesResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val activeGateMask: Long,
    val sources: List<DiagnosticsSourceSummaryDto>,
)

@Serializable
data class StateResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val sessionActive: Boolean,
    val remainingDurationMs: Long,
    val grantedScopes: List<String>,
    val isForeground: Boolean,
    val hasWindowFocus: Boolean,
    val isKeyguardLocked: Boolean,
    val isInteractive: Boolean,
    val sensitiveScreenActive: Boolean,
    val awaitingUserConfirmationCount: Int,
    val navigationStatus: NavigationStatus,
    val captureStatus: CaptureStatus,
    val mutationStatus: MutationStatus,
    val currentRoute: String? = null,
    val activeServerId: String? = null,
    val playbackState: String? = null,
    val activeRequestCount: Int = 0,
    val positionMs: Long? = null,
    val durationMs: Long? = null,
    val bufferedPositionMs: Long? = null,
    val playbackSpeed: Float? = null,
    val currentTrackTitle: String? = null,
    val currentTrackArtist: String? = null,
    val currentAlbumTitle: String? = null,
    val shuffleEnabled: Boolean? = null,
    val repeatMode: String? = null,
    val autoplayEnabled: Boolean? = null,
    val isFavorite: Boolean? = null,
    val activeOverlay: String? = null,
    val lyricsOffsetMs: Long? = null,
    val lyricsBlurEnabled: Boolean? = null,
    val lyricsImmersive: Boolean? = null,
    val lyricsShowTranslation: Boolean? = null,
    val lyricsShowRomanization: Boolean? = null,
    val lyricsHasTranslation: Boolean? = null,
    val lyricsHasRomanization: Boolean? = null,
    val lyricsHasFurigana: Boolean? = null,
    val activeAudioFocus: Boolean? = null,
    val hostExtras: Map<String, String> = emptyMap(),
)

@Serializable
data class AutomationRequestSummary(
    val requestId: String,
    val operation: String,
    val state: RequestLifecycleState,
    val navigationStatus: NavigationStatus = NavigationStatus.IDLE,
    val captureStatus: CaptureStatus = CaptureStatus.IDLE,
    val mutationStatus: MutationStatus = MutationStatus.NONE,
    val interruptCategory: String? = null,
    val createdAtElapsedMs: Long,
    val updatedAtElapsedMs: Long,
    val hasResult: Boolean = false,
    val errorCode: String? = null,
    val message: String? = null,
)

@Serializable
data class RequestsListResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val totalCount: Int,
    val requests: List<AutomationRequestSummary>,
)

@Serializable
data class CancelRequestResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val requestId: String,
    val cancelled: Boolean,
    val state: RequestLifecycleState,
    val message: String,
)

@Serializable
data class AutomationErrorResponse(
    val ok: Boolean = false,
    val protocolVersion: Int = AUTOMATION_PROTOCOL_VERSION,
    val errorCode: String,
    val message: String,
    val requestId: String? = null,
    val category: String? = null,
    val retryable: Boolean = false,
)

/**
 * Minimal sanitized record of a committed mutation handed to [CommittedMutationRecorder].
 */
data class CommittedMutationRecord(
    val requestId: String,
    val operation: String,
    val targetKind: String,
    val committedAtElapsedMs: Long,
    val sanitizedSummary: String,
)

/**
 * SPI hook for optional minimal sanitized persistence or audit recording of committed mutations.
 */
fun interface CommittedMutationRecorder {
    fun recordCommittedMutation(record: CommittedMutationRecord)
}

/**
 * Default no-op [CommittedMutationRecorder] used when the host binds no recorder.
 */
object NoOpCommittedMutationRecorder : CommittedMutationRecorder {
    override fun recordCommittedMutation(record: CommittedMutationRecord) = Unit
}

sealed interface RequestRegistrationResult {
    data class Registered(val summary: AutomationRequestSummary) : RequestRegistrationResult
    data class Conflict(val existing: AutomationRequestSummary) : RequestRegistrationResult
    data class CapacityExceeded(val maxEntries: Int) : RequestRegistrationResult
}

sealed interface AwaitResultOutcome {
    data class Ready(val resultJson: String, val summary: AutomationRequestSummary) : AwaitResultOutcome
    data class Pending(val summary: AutomationRequestSummary) : AwaitResultOutcome
    data object NotFound : AwaitResultOutcome
}

sealed interface CancelRequestOutcome {
    data class Cancelled(val summary: AutomationRequestSummary) : CancelRequestOutcome
    data class PreservedCommitted(val summary: AutomationRequestSummary) : CancelRequestOutcome
    data class AwaitingConfirmationPreserved(val summary: AutomationRequestSummary) : CancelRequestOutcome
    data class AlreadyTerminal(val summary: AutomationRequestSummary) : CancelRequestOutcome
    data object NotFound : CancelRequestOutcome
}
