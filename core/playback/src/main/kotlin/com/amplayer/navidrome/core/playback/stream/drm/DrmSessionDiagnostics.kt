package com.amplayer.navidrome.core.playback.stream.drm

import android.media.MediaDrm
import android.media.MediaDrmThrowable
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticFailureSummary
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticRedactor
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Explicit DRM lifecycle stages tracked per playback attempt so diagnostics and error
 * classification never rely on guessing from generic Media3 codes (such as `1004`) or
 * bare exception class names.
 */
internal enum class DrmOperationStage(val wireName: String) {
    INIT_DRM("initDrm"),
    OPEN_SESSION("openSession"),
    GET_PROVISION_REQUEST("getProvisionRequest"),
    PROVISION_HTTP("provisionHttp"),
    PROVIDE_PROVISION_RESPONSE("provideProvisionResponse"),
    GET_KEY_REQUEST("getKeyRequest"),
    LICENSE_HTTP("licenseHttp"),
    PROVIDE_KEY_RESPONSE("provideKeyResponse"),
    CREATE_CRYPTO_CONFIG("createCryptoConfig"),
    CLOSE_SESSION("closeSession"),
    RELEASE("release"),
}

/**
 * Actual per-session DRM security level read strictly from an opened session via
 * [MediaDrm.getSecurityLevel]. Never substituted from device-level capabilities or
 * `MediaDrm.getPropertyString("securityLevel")`.
 */
internal sealed interface DrmSessionSecurityLevel {
    val wireValue: String

    data object SessionNotOpened : DrmSessionSecurityLevel {
        override val wireValue: String = PluginDiagnosticFailureSummary.SECURITY_LEVEL_SESSION_NOT_OPENED
    }

    data object ReadFailed : DrmSessionSecurityLevel {
        override val wireValue: String = PluginDiagnosticFailureSummary.SECURITY_LEVEL_READ_FAILED
    }

    data class Actual(
        val levelName: String,
        val apiConstant: Int,
    ) : DrmSessionSecurityLevel {
        override val wireValue: String = levelName
    }

    companion object {
        fun fromMediaDrmConstant(apiConstant: Int): Actual {
            val label = when (apiConstant) {
                MediaDrm.SECURITY_LEVEL_HW_SECURE_ALL -> "HW_SECURE_ALL(L1)"
                MediaDrm.SECURITY_LEVEL_HW_SECURE_DECODE -> "HW_SECURE_DECODE"
                MediaDrm.SECURITY_LEVEL_HW_SECURE_CRYPTO -> "HW_SECURE_CRYPTO"
                MediaDrm.SECURITY_LEVEL_SW_SECURE_DECODE -> "SW_SECURE_DECODE"
                MediaDrm.SECURITY_LEVEL_SW_SECURE_CRYPTO -> "SW_SECURE_CRYPTO(L3)"
                MediaDrm.SECURITY_LEVEL_UNKNOWN -> "UNKNOWN"
                else -> "LEVEL_$apiConstant"
            }
            return Actual(levelName = label, apiConstant = apiConstant)
        }
    }
}

/**
 * Redacted structured diagnostic fields extracted from [MediaDrm.MediaDrmStateException] /
 * [MediaDrmThrowable]. Nullable integer fields strictly distinguish absent (`null`) from `0`.
 */
internal data class MediaDrmStateDiagnostic(
    val diagnosticInfo: String? = null,
    val errorCode: Int? = null,
    val vendorError: Int? = null,
    val oemError: Int? = null,
    val errorContext: Int? = null,
    val isTransient: Boolean? = null,
    val redactedStackFrames: List<String> = emptyList(),
) {
    fun formatCompactDetails(): String = buildString {
        append("diagInfo=").append(diagnosticInfo ?: "absent")
        append(" cdmErr=").append(errorCode?.toString() ?: "absent")
        append(" vendorErr=").append(vendorError?.toString() ?: "absent")
        append(" oemErr=").append(oemError?.toString() ?: "absent")
        append(" ctx=").append(errorContext?.toString() ?: "absent")
        if (isTransient != null) {
            append(" transient=").append(isTransient)
        }
    }
}

/**
 * Pure-JVM seam enabling deterministic unit tests to supply structured MediaDrm state fields
 * without needing Android framework's package-private `MediaDrmStateException` constructor.
 */
internal interface MediaDrmStateFieldsProvider {
    fun toMediaDrmStateDiagnostic(): MediaDrmStateDiagnostic
}

/**
 * Redacted native DRM stage exception preserving explicit [stage], per-playback [correlationId],
 * actual [sessionSecurityLevel], ordered [stageSequence], and extracted [mediaDrmState] across
 * Media3's `DefaultDrmSession` error pipeline.
 */
internal class DrmNativeStageException(
    val correlationId: String,
    val stage: DrmOperationStage,
    val scheme: PluginDrmScheme,
    val sessionSecurityLevel: DrmSessionSecurityLevel,
    val stageSequence: List<String>,
    val mediaDrmState: MediaDrmStateDiagnostic? = null,
    val rootCauseName: String,
    cause: Throwable? = null,
) : RuntimeException(
    buildString {
        append("drmCid=").append(correlationId)
        append(" stage=").append(stage.wireName)
        append(" scheme=").append(scheme.wireKey)
        append(" secLevel=").append(sessionSecurityLevel.wireValue)
        append(" error=").append(rootCauseName)
        if (mediaDrmState != null) {
            append(' ').append(mediaDrmState.formatCompactDetails())
        }
    },
    cause,
)

/**
 * Pure cause-chain walker extracting [MediaDrmStateDiagnostic] and redacted key stack frames
 * from [MediaDrm.MediaDrmStateException], [MediaDrmThrowable], [DrmNativeStageException], or
 * [MediaDrmStateFieldsProvider].
 */
internal object MediaDrmErrorExtractor {
    private const val MAX_CAUSE_DEPTH: Int = 16
    private const val MAX_STACK_FRAMES: Int = 8

    fun walkCauseChain(error: Throwable): List<Throwable> {
        val result = ArrayList<Throwable>(8)
        val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = error
        while (current != null && result.size < MAX_CAUSE_DEPTH && visited.add(current)) {
            result.add(current)
            current = current.cause
        }
        return result
    }

    fun isMediaDrmStateThrowable(throwable: Throwable): Boolean =
        throwable is MediaDrm.MediaDrmStateException ||
            throwable is MediaDrmThrowable ||
            throwable is MediaDrmStateFieldsProvider

    fun extract(error: Throwable): MediaDrmStateDiagnostic? {
        val chain = walkCauseChain(error)
        for (item in chain) {
            if (item is DrmNativeStageException && item.mediaDrmState != null) {
                return item.mediaDrmState
            }
        }
        for (item in chain) {
            when (item) {
                is MediaDrmStateFieldsProvider -> {
                    val provided = item.toMediaDrmStateDiagnostic()
                    return if (provided.redactedStackFrames.isNotEmpty()) {
                        provided
                    } else {
                        provided.copy(redactedStackFrames = extractRedactedStackFrames(item))
                    }
                }
                is MediaDrm.MediaDrmStateException -> return extractFromPlatformStateException(item)
                is MediaDrmThrowable -> return extractFromMediaDrmThrowable(item)
            }
        }
        return null
    }

    fun extractRedactedStackFrames(error: Throwable, maxFrames: Int = MAX_STACK_FRAMES): List<String> {
        val frames = runCatching { error.stackTrace }.getOrNull() ?: return emptyList()
        val out = ArrayList<String>(minOf(frames.size, maxFrames))
        for (frame in frames) {
            if (out.size >= maxFrames) break
            val location = when {
                frame.isNativeMethod -> "Native Method"
                frame.fileName != null && frame.lineNumber >= 0 -> "${frame.fileName}:${frame.lineNumber}"
                frame.fileName != null -> frame.fileName
                else -> "Unknown Source"
            }
            val raw = "${frame.className}.${frame.methodName}($location)"
            val sanitized = PluginDiagnosticRedactor.redactText(raw)
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim()
            if (sanitized.isNotEmpty()) {
                out.add(sanitized)
            }
        }
        return out
    }

    private fun extractFromPlatformStateException(ex: MediaDrm.MediaDrmStateException): MediaDrmStateDiagnostic {
        val diagInfo = runCatching { ex.diagnosticInfo }
            .getOrNull()
            ?.let { PluginDiagnosticRedactor.redactText(it).replace('\r', ' ').replace('\n', ' ').trim() }
            ?.takeIf { it.isNotEmpty() }
        return MediaDrmStateDiagnostic(
            diagnosticInfo = diagInfo,
            errorCode = runCatching { ex.errorCode }.getOrNull(),
            vendorError = runCatching { ex.vendorError }.getOrNull(),
            oemError = runCatching { ex.oemError }.getOrNull(),
            errorContext = runCatching { ex.errorContext }.getOrNull(),
            isTransient = runCatching { ex.isTransient }.getOrNull(),
            redactedStackFrames = extractRedactedStackFrames(ex),
        )
    }

    private fun extractFromMediaDrmThrowable(ex: MediaDrmThrowable): MediaDrmStateDiagnostic {
        val throwable = ex as? Throwable
        return MediaDrmStateDiagnostic(
            diagnosticInfo = null,
            errorCode = null,
            vendorError = runCatching { ex.vendorError }.getOrNull(),
            oemError = runCatching { ex.oemError }.getOrNull(),
            errorContext = runCatching { ex.errorContext }.getOrNull(),
            isTransient = null,
            redactedStackFrames = throwable?.let(::extractRedactedStackFrames).orEmpty(),
        )
    }
}

/**
 * Per-playback DRM lifecycle & diagnostic tracker maintaining an ordered stage sequence,
 * actual opened-session security level, temporary correlation ID, and safe local provisioning
 * failure handoff for Media3 `DefaultDrmSession`.
 *
 * Strictly secret-free: never stores or logs raw session IDs, device IDs, challenges, license
 * payloads, URLs, headers, or account credentials.
 */
internal class DrmSessionDiagnosticTracker(
    private val serverId: ServerId,
    val scheme: PluginDrmScheme,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    val correlationId: String = newCorrelationId(),
    private val nowEpochMsProvider: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val stageHistory = ArrayList<String>(12)
    private var sessionSecurityLevel: DrmSessionSecurityLevel = DrmSessionSecurityLevel.SessionNotOpened
    private var latestStageFailure: DrmNativeStageException? = null
    private val pendingProvisionFailure = AtomicReference<DrmNativeStageException?>(null)

    fun currentSecurityLevel(): DrmSessionSecurityLevel = synchronized(lock) { sessionSecurityLevel }

    fun stageSequenceSnapshot(): List<String> = synchronized(lock) { stageHistory.toList() }

    fun latestFailure(): DrmNativeStageException? = synchronized(lock) { latestStageFailure }

    fun recordSessionSecurityLevel(level: DrmSessionSecurityLevel) {
        synchronized(lock) {
            sessionSecurityLevel = level
        }
    }

    fun recordStageEvent(
        stage: DrmOperationStage,
        outcome: String,
        level: PluginLogLevel = PluginLogLevel.DEBUG,
        detail: String? = null,
    ) {
        val step = "${stage.wireName}($outcome)"
        val secLevel = synchronized(lock) {
            if (stageHistory.size >= MAX_STAGE_STEPS) {
                stageHistory.removeAt(0)
            }
            stageHistory.add(step)
            sessionSecurityLevel.wireValue
        }
        val mergedDetail = buildString {
            append("scheme=").append(scheme.wireKey)
            append(" secLevel=").append(secLevel)
            if (!detail.isNullOrBlank()) {
                append(' ').append(detail)
            }
        }
        diagnosticLogger.log(
            level = level,
            category = PluginLogCategory.DRM,
            pluginId = serverId.pluginIdOrNull,
            event = "drm_stage",
            message = "cid=$correlationId stage=${stage.wireName} outcome=$outcome",
            detail = mergedDetail,
        )
    }

    fun buildAndRecordStageFailure(
        stage: DrmOperationStage,
        cause: Throwable,
        recordSummary: Boolean = true,
    ): DrmNativeStageException {
        val stateDiag = MediaDrmErrorExtractor.extract(cause)
        val causeName = cause.javaClass.simpleName.ifBlank { "Exception" }
        val step = "${stage.wireName}(FAILED:$causeName)"
        val (secLevel, sequence) = synchronized(lock) {
            if (stageHistory.size >= MAX_STAGE_STEPS) {
                stageHistory.removeAt(0)
            }
            stageHistory.add(step)
            sessionSecurityLevel to stageHistory.toList()
        }
        val exception = DrmNativeStageException(
            correlationId = correlationId,
            stage = stage,
            scheme = scheme,
            sessionSecurityLevel = secLevel,
            stageSequence = sequence,
            mediaDrmState = stateDiag,
            rootCauseName = causeName,
            cause = cause,
        )
        synchronized(lock) {
            latestStageFailure = exception
        }
        val detail = buildString {
            append("scheme=").append(scheme.wireKey)
            append(" secLevel=").append(secLevel.wireValue)
            if (stateDiag != null) {
                append(' ').append(stateDiag.formatCompactDetails())
            }
            append(" seq=").append(sequence.joinToString(" -> "))
        }
        diagnosticLogger.log(
            level = PluginLogLevel.ERROR,
            category = PluginLogCategory.DRM,
            pluginId = serverId.pluginIdOrNull,
            event = "drm_stage_failed",
            message = "cid=$correlationId stage=${stage.wireName} error=$causeName",
            detail = detail,
        )
        if (recordSummary) {
            recordFailureSummary(exception)
        }
        return exception
    }

    fun recordPendingProvisionFailure(failure: DrmNativeStageException) {
        pendingProvisionFailure.set(failure)
    }

    fun consumePendingProvisionFailure(): DrmNativeStageException? =
        pendingProvisionFailure.getAndSet(null)

    fun clearPendingProvisionFailure() {
        pendingProvisionFailure.set(null)
    }

    private fun recordFailureSummary(failure: DrmNativeStageException) {
        val stateDiag = failure.mediaDrmState
        val phase = when (failure.stage) {
            DrmOperationStage.GET_PROVISION_REQUEST,
            DrmOperationStage.PROVISION_HTTP,
            DrmOperationStage.PROVIDE_PROVISION_RESPONSE,
            -> "PROVISIONING"
            else -> "LICENSE"
        }
        val failureKind = when (failure.stage) {
            DrmOperationStage.GET_PROVISION_REQUEST -> "DRM_PROVISION_REQUEST_FAILED"
            DrmOperationStage.PROVIDE_PROVISION_RESPONSE -> "DRM_PROVISION_RESPONSE_FAILED"
            else -> "DRM_SESSION_FAILED"
        }
        val frames = stateDiag?.redactedStackFrames
            ?.takeIf { it.isNotEmpty() }
            ?: MediaDrmErrorExtractor.extractRedactedStackFrames(failure.cause ?: failure)
        diagnosticLogger.recordFailureSummary(
            PluginDiagnosticFailureSummary(
                timestampEpochMs = nowEpochMsProvider(),
                pluginId = serverId.pluginIdOrNull,
                correlationId = failure.correlationId,
                phase = phase,
                failureKind = failureKind,
                drmScheme = failure.scheme.wireKey,
                sessionSecurityLevel = failure.sessionSecurityLevel.wireValue,
                failureStage = failure.stage.wireName,
                stageSequence = failure.stageSequence,
                mediaDrmDiagnosticInfo = stateDiag?.diagnosticInfo,
                mediaDrmErrorCode = stateDiag?.errorCode,
                mediaDrmVendorError = stateDiag?.vendorError,
                mediaDrmOemError = stateDiag?.oemError,
                mediaDrmErrorContext = stateDiag?.errorContext,
                mediaDrmIsTransient = stateDiag?.isTransient,
                redactedStackFrames = frames,
                summaryMessage = "DRM native stage ${failure.stage.wireName} failed (${failure.rootCauseName})",
            ),
        )
    }

    companion object {
        const val LOCAL_PROVISION_FAILURE_SENTINEL: String = "drm-local-failure://get-provision-request"
        private const val MAX_STAGE_STEPS: Int = 24

        fun newCorrelationId(): String =
            "drm-${UUID.randomUUID().toString().replace("-", "").take(8)}"
    }
}
