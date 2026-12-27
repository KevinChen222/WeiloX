package com.amplayer.navidrome.core.automation.plugins

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginInstallSecurityDelta
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginSecurityTrigger
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Outcome status for ADB plugin preview and installation requests.
 */
@Serializable
enum class AdbPluginInstallStatus {
    @SerialName("pending")
    PENDING,

    @SerialName("installed")
    INSTALLED,

    @SerialName("updated")
    UPDATED,

    @SerialName("unchanged")
    UNCHANGED,

    @SerialName("validated")
    VALIDATED,

    @SerialName("confirmation_required")
    CONFIRMATION_REQUIRED,

    @SerialName("rejected_by_user")
    REJECTED_BY_USER,

    @SerialName("failed")
    FAILED,

    @SerialName("request_expired")
    REQUEST_EXPIRED,
    ;

    val isTerminal: Boolean
        get() = this != PENDING && this != CONFIRMATION_REQUIRED
}

/**
 * Machine-readable security delta summary exposed to ADB clients without leaking secrets.
 */
@Serializable
data class AdbPluginSecurityDeltaDto(
    val requiresReconfirmation: Boolean = false,
    val triggers: List<String> = emptyList(),
)

/**
 * Redacted wire-format result returned from `/v1/install/<requestId>/result` and
 * `/v1/preview/<requestId>/result`. Never contains raw script source, cookies, tokens,
 * declarative header values, or user variable values.
 */
@Serializable
data class AdbPluginInstallResult(
    val schemaVersion: Int = SCHEMA_VERSION,
    val requestId: String,
    val ok: Boolean,
    val status: AdbPluginInstallStatus,
    val pluginId: String? = null,
    val packageId: String? = null,
    val supportsMultiInstance: Boolean? = null,
    val previousVersion: String? = null,
    val version: String? = null,
    val contentSha256: String? = null,
    val contentChanged: Boolean? = null,
    val enabled: Boolean? = null,
    val securityDelta: AdbPluginSecurityDeltaDto? = null,
    val remainingTtlMs: Long? = null,
    val isForeground: Boolean? = null,
    val warnings: List<String> = emptyList(),
    val errorCode: String? = null,
    val failedStage: String? = null,
    val hint: String? = null,
) {
    companion object {
        const val SCHEMA_VERSION: Int = 1
    }
}

/**
 * Redacted summary of an active in-flight upload or confirmation-waiting install request returned
 * by `GET /v1/install/pending`. Contains zero local paths, script source, cookies, or credentials.
 */
@Serializable
data class AdbPendingPluginInstallItemDto(
    val requestId: String,
    val status: AdbPluginInstallStatus,
    val previewOnly: Boolean = false,
    val pluginId: String? = null,
    val packageId: String? = null,
    val pluginName: String? = null,
    val previousVersion: String? = null,
    val version: String? = null,
    val contentSha256: String? = null,
    val supportsMultiInstance: Boolean? = null,
    val isUpdate: Boolean? = null,
    val securityDelta: AdbPluginSecurityDeltaDto? = null,
    val warnings: List<String> = emptyList(),
    val remainingTtlMs: Long,
    val isForeground: Boolean,
    val hint: String? = null,
)

/**
 * Redacted wire payload for `GET /v1/install/pending`.
 */
@Serializable
data class AdbPendingPluginInstallsResponse(
    val schemaVersion: Int = AdbPluginInstallResult.SCHEMA_VERSION,
    val ok: Boolean = true,
    val isForeground: Boolean,
    val totalCount: Int,
    val items: List<AdbPendingPluginInstallItemDto> = emptyList(),
    val errorCode: String? = null,
    val failedStage: String? = null,
    val hint: String? = null,
)

/**
 * Redacted confirmation payload exposed to the local UI confirmation dialog.
 * Intentionally excludes raw script source, package archive bytes, credentials, cookies,
 * tokens, header values, and user variable values.
 */
data class PendingPluginInstallConfirmation(
    val requestId: String,
    val pluginId: String,
    val pluginName: String,
    val author: String? = null,
    val version: String? = null,
    val previousVersion: String? = null,
    val minHostVersion: String? = null,
    val kind: PluginKind = PluginKind.PRIMARY,
    val packageFormat: PluginPackageFormat = PluginPackageFormat.SINGLE_JS,
    val packageFileCount: Int = 1,
    val iconBase64: String? = null,
    val declaredDomains: List<String> = emptyList(),
    val isUpdate: Boolean = false,
    val securityDelta: PluginInstallSecurityDelta = PluginInstallSecurityDelta(isNewInstall = true),
    val warnings: List<String> = emptyList(),
    val canPersistAutoUpdate: Boolean = false,
    val createdAtElapsedMs: Long = 0L,
    val expiresAtElapsedMs: Long = 0L,
)

/**
 * User decision submitted from the local confirmation dialog for a pending ADB plugin install.
 */
enum class PluginInstallConfirmationDecision {
    INSTALL_ONCE,
    ALLOW_UPDATES_FOR_SESSION,
    ALLOW_UPDATES_PERSISTENT_PREAUTH,
    REJECT,
}

/**
 * Outcome of registering an incoming pipe upload before returning the pipe write descriptor.
 */
sealed interface PluginTransferRegistration {
    data class Accepted(
        val requestId: String,
        val uploadBarrier: CompletableDeferred<Unit>,
    ) : PluginTransferRegistration

    data class Rejected(
        val result: AdbPluginInstallResult,
    ) : PluginTransferRegistration
}

/**
 * Canonical error codes, stage labels, and confirmation hints for ADB plugin install flows.
 */
object AdbPluginInstallErrorCodes {
    const val SESSION_INACTIVE: String = AutomationErrorCodes.SESSION_INACTIVE
    const val SCOPE_DENIED: String = AutomationErrorCodes.SCOPE_DENIED
    const val INVALID_REQUEST_ID: String = AutomationErrorCodes.INVALID_REQUEST_ID
    const val REQUEST_ID_CONFLICT: String = "request_id_conflict"
    const val REQUEST_NOT_FOUND: String = AutomationErrorCodes.REQUEST_NOT_FOUND
    const val REQUEST_EXPIRED: String = "request_expired"
    const val PAYLOAD_EMPTY: String = "payload_empty"
    const val PAYLOAD_TOO_LARGE: String = "payload_too_large"
    const val PLUGIN_MANAGER_UNAVAILABLE: String = "plugin_manager_unavailable"
    const val PREVIEW_FAILED: String = "preview_failed"
    const val INSTALL_FAILED: String = "install_failed"
    const val REJECTED_BY_USER: String = "rejected_by_user"
    const val SESSION_REVOKED: String = "session_revoked"
    const val UPLOAD_FAILED: String = "upload_failed"
    const val UPLOAD_TIMEOUT: String = "upload_timeout"

    const val STAGE_AUTH: String = "auth"
    const val STAGE_UPLOAD: String = "upload"
    const val STAGE_VALIDATE: String = "validate"
    const val STAGE_PREVIEW: String = "preview"
    const val STAGE_CONFIRMATION: String = "confirmation"
    const val STAGE_INSTALL: String = "install"

    const val HINT_APP_NOT_IN_FOREGROUND: String = "app_not_in_foreground"
    const val HINT_AWAITING_USER_CONFIRMATION: String = "awaiting_user_confirmation"
    const val HINT_UPLOAD_IN_PROGRESS: String = "upload_in_progress"
    const val HINT_PROCESSING_IN_PROGRESS: String = "processing_in_progress"
}

/**
 * Maps a domain [PluginInstallSecurityDelta] to its wire DTO representation.
 */
fun PluginInstallSecurityDelta.toAdbDto(): AdbPluginSecurityDeltaDto =
    AdbPluginSecurityDeltaDto(
        requiresReconfirmation = requiresReconfirmation,
        triggers = triggers.map(PluginSecurityTrigger::toWireName),
    )

/**
 * Canonical snake_case wire name for a [PluginSecurityTrigger].
 */
fun PluginSecurityTrigger.toWireName(): String = name.lowercase(Locale.ROOT)

internal object AdbPluginInstallRedactor {
    private const val MAX_HINT_LENGTH: Int = 160

    private val SENSITIVE_PATTERN: Regex = Regex(
        pattern = "(?i)(cookie|set-cookie|authorization|bearer|token|password|secret|api[_-]?key|x-auth[^=:\\s]*|uservariables)\\s*([=:]\\s*[^\\s,;\"']+)?",
    )

    fun sanitizeWarnings(warnings: List<String>): List<String> =
        warnings.mapNotNull(::sanitizeText)

    fun sanitizeText(raw: String?): String? {
        val cleaned = raw?.replace('\r', ' ')?.replace('\n', ' ')?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
        val redacted = SENSITIVE_PATTERN.replace(cleaned, "<redacted>")
        return if (redacted.length > MAX_HINT_LENGTH) redacted.take(MAX_HINT_LENGTH) else redacted
    }

    fun isZipMagic(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()

    fun validatePayloadBytes(
        requestId: String,
        bytes: ByteArray,
    ): AdbPluginInstallResult? {
        if (bytes.isEmpty()) {
            return failedResult(
                requestId = requestId,
                errorCode = AdbPluginInstallErrorCodes.PAYLOAD_EMPTY,
                failedStage = AdbPluginInstallErrorCodes.STAGE_VALIDATE,
            )
        }
        val limit = if (isZipMagic(bytes)) {
            AdbPluginInstallCoordinator.MAX_ZIP_BYTES
        } else {
            AdbPluginInstallCoordinator.MAX_SINGLE_JS_BYTES
        }
        if (bytes.size > limit) {
            return failedResult(
                requestId = requestId,
                errorCode = AdbPluginInstallErrorCodes.PAYLOAD_TOO_LARGE,
                failedStage = AdbPluginInstallErrorCodes.STAGE_VALIDATE,
                hint = "Payload exceeds $limit bytes",
            )
        }
        return null
    }

    fun failedResult(
        requestId: String,
        errorCode: String,
        failedStage: String? = null,
        hint: String? = null,
        preview: PluginPreviewInfo? = null,
        existing: InstalledPlugin? = null,
        delta: PluginInstallSecurityDelta? = null,
    ): AdbPluginInstallResult = AdbPluginInstallResult(
        requestId = requestId,
        ok = false,
        status = AdbPluginInstallStatus.FAILED,
        pluginId = preview?.pluginId,
        previousVersion = existing?.version,
        version = preview?.version,
        contentSha256 = preview?.sha256Digest,
        contentChanged = if (preview != null) false else null,
        securityDelta = delta?.toAdbDto(),
        warnings = preview?.let { sanitizeWarnings(it.warnings) }.orEmpty(),
        errorCode = errorCode,
        failedStage = failedStage,
        hint = sanitizeText(hint),
    )

    fun expiredResult(
        requestId: String,
        preview: PluginPreviewInfo? = null,
        existing: InstalledPlugin? = null,
        delta: PluginInstallSecurityDelta? = null,
    ): AdbPluginInstallResult = AdbPluginInstallResult(
        requestId = requestId,
        ok = false,
        status = AdbPluginInstallStatus.REQUEST_EXPIRED,
        pluginId = preview?.pluginId,
        previousVersion = existing?.version,
        version = preview?.version,
        contentSha256 = preview?.sha256Digest,
        securityDelta = delta?.toAdbDto(),
        errorCode = AdbPluginInstallErrorCodes.REQUEST_EXPIRED,
        failedStage = if (preview != null) AdbPluginInstallErrorCodes.STAGE_CONFIRMATION else null,
    )

    fun rejectedByUserResult(
        requestId: String,
        preview: PluginPreviewInfo,
        existing: InstalledPlugin?,
        delta: PluginInstallSecurityDelta,
    ): AdbPluginInstallResult = AdbPluginInstallResult(
        requestId = requestId,
        ok = false,
        status = AdbPluginInstallStatus.REJECTED_BY_USER,
        pluginId = preview.pluginId,
        previousVersion = existing?.version,
        version = preview.version,
        contentSha256 = preview.sha256Digest,
        contentChanged = false,
        securityDelta = delta.toAdbDto(),
        warnings = sanitizeWarnings(preview.warnings),
        errorCode = AdbPluginInstallErrorCodes.REJECTED_BY_USER,
        failedStage = AdbPluginInstallErrorCodes.STAGE_CONFIRMATION,
    )

    fun buildPendingUiModel(
        requestId: String,
        preview: PluginPreviewInfo,
        existing: InstalledPlugin?,
        delta: PluginInstallSecurityDelta,
        canPersistAutoUpdate: Boolean,
        nowMs: Long,
        confirmationTimeoutMs: Long,
    ): PendingPluginInstallConfirmation = PendingPluginInstallConfirmation(
        requestId = requestId,
        pluginId = preview.pluginId,
        pluginName = preview.name,
        author = preview.author,
        version = preview.version,
        previousVersion = existing?.version,
        minHostVersion = preview.minHostVersion,
        kind = preview.kind,
        packageFormat = preview.packageFormat,
        packageFileCount = preview.packageFileCount,
        iconBase64 = preview.iconBase64,
        declaredDomains = preview.declaredDomains.toList(),
        isUpdate = existing != null,
        securityDelta = delta,
        warnings = sanitizeWarnings(preview.warnings),
        canPersistAutoUpdate = canPersistAutoUpdate,
        createdAtElapsedMs = nowMs,
        expiresAtElapsedMs = nowMs + confirmationTimeoutMs,
    )
}
