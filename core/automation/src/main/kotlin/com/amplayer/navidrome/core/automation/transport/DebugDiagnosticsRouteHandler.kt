package com.amplayer.navidrome.core.automation.transport

import com.amplayer.navidrome.core.automation.capture.ArtifactStreamOutcome
import com.amplayer.navidrome.core.automation.capture.DiagnosticsPrepareOutcome
import com.amplayer.navidrome.core.automation.capture.DiagnosticsSessionCoordinator
import com.amplayer.navidrome.core.automation.capture.DiagnosticsStartOutcome
import com.amplayer.navidrome.core.automation.capture.RecordingUploadRegistration
import com.amplayer.navidrome.core.automation.capture.ShotIngestResult
import com.amplayer.navidrome.core.automation.capture.VideoIngestResult
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureMode
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsRecordingUploadResponse
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsShotUploadResponse
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSnapshotReadResult
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSnapshotReader
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.encodeToString

/**
 * Parsed target for `content write` screenshot uploads on `/v1/shots/<requestId>/<node>`.
 */
data class ShotWriteTarget(
    val requestId: String,
    val node: Int,
)

/**
 * Handles diagnostics read routes (`/v1/ready/<requestId>`, `/v1/next-shot/<requestId>`,
 * `/v1/artifacts/<requestId>`), shot binary write ingestion (`/v1/shots/<requestId>/<node>`),
 * and call methods (`prepare`, `start`, and diagnostic-enabled `goto`).
 */
@Singleton
class DebugDiagnosticsRouteHandler @Inject constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val coordinator: DiagnosticsSessionCoordinator,
    private val snapshotReader: DiagnosticsSnapshotReader?,
) {
    constructor(
        sessionManager: AdbAutomationSessionManager,
        coordinator: DiagnosticsSessionCoordinator,
    ) : this(sessionManager, coordinator, snapshotReader = null)

    fun handlesReadPath(path: String): Boolean =
        path.startsWith(PATH_READY_PREFIX) ||
            path.startsWith(PATH_NEXT_SHOT_PREFIX) ||
            path.startsWith(PATH_DONE_PREFIX) ||
            path.startsWith(PATH_ARTIFACTS_PREFIX) ||
            (snapshotReader != null && path.startsWith(PATH_DIAGNOSTICS_SNAPSHOT_PREFIX))

    fun isArtifactStreamPath(path: String): Boolean = path.startsWith(PATH_ARTIFACTS_PREFIX)

    fun parseArtifactRequestId(path: String): String? =
        if (path.startsWith(PATH_ARTIFACTS_PREFIX)) {
            path.removePrefix(PATH_ARTIFACTS_PREFIX).trim().takeIf { it.isNotEmpty() }
        } else {
            null
        }

    fun parseShotWritePath(path: String): ShotWriteTarget? {
        if (!path.startsWith(PATH_SHOTS_PREFIX)) return null
        val remainder = path.removePrefix(PATH_SHOTS_PREFIX)
        val slash = remainder.indexOf('/')
        if (slash <= 0 || slash >= remainder.lastIndex) return null
        val requestId = remainder.substring(0, slash).trim()
        val nodeStr = remainder.substring(slash + 1).trim()
        val node = nodeStr.toIntOrNull() ?: return null
        if (node <= 0 || !AdbCallerGuard.isValidRequestId(requestId)) return null
        return ShotWriteTarget(requestId = requestId, node = node)
    }

    fun parseRecordingWritePath(path: String): String? {
        if (!path.startsWith(PATH_RECORDING_PREFIX)) return null
        val requestId = path.removePrefix(PATH_RECORDING_PREFIX).trim()
        if ('/' in requestId || !AdbCallerGuard.isValidRequestId(requestId)) return null
        return requestId
    }

    fun handlesCallMethod(normalizedMethod: String, extras: Map<String, String>): Boolean = when (normalizedMethod) {
        METHOD_PREPARE, METHOD_START -> true
        DebugNavigationRouteHandler.METHOD_GOTO, DebugProviderDispatcher.METHOD_ACT -> shouldInterceptGoto(extras)
        else -> false
    }

    suspend fun handleReadUri(
        path: String,
        queryParams: Map<String, String>,
    ): DispatchResult = when {
        path.startsWith(PATH_READY_PREFIX) -> handleReady(path.removePrefix(PATH_READY_PREFIX).trim())
        path.startsWith(PATH_NEXT_SHOT_PREFIX) -> handleNextShot(path.removePrefix(PATH_NEXT_SHOT_PREFIX).trim())
        path.startsWith(PATH_DONE_PREFIX) -> handleDone(path.removePrefix(PATH_DONE_PREFIX).trim())
        path.startsWith(PATH_ARTIFACTS_PREFIX) -> handleArtifactDescriptor(path.removePrefix(PATH_ARTIFACTS_PREFIX).trim())
        path.startsWith(PATH_DIAGNOSTICS_SNAPSHOT_PREFIX) ->
            handleDiagnosticsSnapshot(path.removePrefix(PATH_DIAGNOSTICS_SNAPSHOT_PREFIX).trim(), queryParams)
        else -> DebugProviderResponses.error(
            DebugProviderResponses.HTTP_NOT_FOUND,
            AutomationErrorCodes.NOT_FOUND,
            "Unknown diagnostics read endpoint: $path",
        )
    }

    private suspend fun handleDiagnosticsSnapshot(
        sourceId: String,
        queryParams: Map<String, String>,
    ): DispatchResult {
        checkScope(AdbAutomationScope.DIAGNOSTICS)?.let { return it }
        val reader = snapshotReader ?: return DebugProviderResponses.error(
            DebugProviderResponses.HTTP_NOT_IMPLEMENTED,
            AutomationErrorCodes.NOT_IMPLEMENTED,
            "Diagnostics snapshot reader is unavailable",
        )
        val correlationId = queryParams[DiagnosticsSnapshotReader.ARG_CORRELATION_ID]
            ?: queryParams[DebugProviderDispatcher.PARAM_REQUEST_ID]
        val maxBytes = queryParams[DiagnosticsSnapshotReader.ARG_MAX_BYTES]?.trim()?.toIntOrNull()
            ?: DiagnosticsSource.DEFAULT_MAX_SNAPSHOT_BYTES
        return toSnapshotDispatchResult(reader.readSnapshot(sourceId, correlationId, maxBytes))
    }

    suspend fun handleCall(
        normalizedMethod: String,
        arg: String?,
        extras: Map<String, String>,
    ): DispatchResult = when (normalizedMethod) {
        METHOD_PREPARE -> handlePrepare(arg, extras)
        METHOD_START -> handleStart(arg, extras)
        DebugNavigationRouteHandler.METHOD_GOTO -> handleDiagnosticGoto(arg, extras)
        DebugProviderDispatcher.METHOD_ACT -> handleDiagnosticAct(arg, extras)
        else -> DebugProviderResponses.error(
            DebugProviderResponses.HTTP_NOT_IMPLEMENTED,
            AutomationErrorCodes.NOT_IMPLEMENTED,
            "Unsupported diagnostics call method: $normalizedMethod",
        )
    }

    suspend fun handleWriteShot(
        requestId: String,
        node: Int,
        inputStream: InputStream,
    ): DispatchResult {
        checkScope(AdbAutomationScope.SCREENSHOTS)?.let { return it }
        val idCheck = AdbCallerGuard.validateRequestId(requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST, idCheck.errorCode, idCheck.reason,
            )
        }
        if (node <= 0) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST,
                DiagnosticsErrorCodes.SHOT_NODE_INVALID,
                "Shot node must be a positive integer",
                requestId,
            )
        }
        return when (val res = coordinator.ingestShotStream(requestId, node, inputStream)) {
            is ShotIngestResult.Accepted -> DebugProviderResponses.ok(
                AutomationJson.encodeToString(
                    DiagnosticsShotUploadResponse(
                        ok = true,
                        requestId = requestId,
                        node = node,
                        status = res.entry.status,
                        sizeBytes = res.entry.sizeBytes,
                        width = res.entry.width,
                        height = res.entry.height,
                        crc32 = res.entry.crc32,
                        alignmentUncertain = res.entry.alignmentUncertain,
                    ),
                ),
            )
            is ShotIngestResult.Rejected -> {
                val status = when (res.errorCode) {
                    DiagnosticsErrorCodes.SHOT_NODE_REPLAY,
                    DiagnosticsErrorCodes.CAPTURE_ABORTED,
                    -> DebugProviderResponses.HTTP_CONFLICT
                    DiagnosticsErrorCodes.SESSION_NOT_FOUND -> DebugProviderResponses.HTTP_NOT_FOUND
                    else -> DebugProviderResponses.HTTP_BAD_REQUEST
                }
                DebugProviderResponses.error(status, res.errorCode, res.message, requestId)
            }
        }
    }

    fun registerRecordingUpload(requestId: String): RecordingUploadRegistration {
        checkScope(AdbAutomationScope.SCREENRECORD, requestId)?.let { err ->
            return RecordingUploadRegistration.Rejected(
                statusCode = err.statusCode,
                errorCode = err.errorCode ?: AutomationErrorCodes.SCOPE_DENIED,
                message = "Missing required scope: ${AdbAutomationScope.SCREENRECORD.wireName}",
            )
        }
        val idCheck = AdbCallerGuard.validateRequestId(requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return RecordingUploadRegistration.Rejected(
                statusCode = DebugProviderResponses.HTTP_BAD_REQUEST,
                errorCode = idCheck.errorCode,
                message = idCheck.reason,
            )
        }
        return coordinator.registerRecordingUpload(requestId)
    }

    suspend fun handleWriteRecording(
        requestId: String,
        inputStream: InputStream,
    ): DispatchResult {
        checkScope(AdbAutomationScope.SCREENRECORD, requestId)?.let { return it }
        val idCheck = AdbCallerGuard.validateRequestId(requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST, idCheck.errorCode, idCheck.reason,
            )
        }
        return when (val res = coordinator.ingestRecordingStream(requestId, inputStream)) {
            is VideoIngestResult.Accepted -> DebugProviderResponses.ok(
                AutomationJson.encodeToString(
                    DiagnosticsRecordingUploadResponse(
                        ok = true,
                        requestId = requestId,
                        status = "ok",
                        sizeBytes = res.asset.sizeBytes,
                        crc32 = res.asset.crc32,
                        frameCount = res.summary.frameCount,
                        durationMs = res.summary.durationMs,
                        width = res.summary.width,
                        height = res.summary.height,
                        syncMethod = res.summary.syncMethod,
                        syncUncertain = res.summary.syncUncertain,
                        syncErrorMs = res.summary.syncErrorMs,
                    ),
                ),
            )
            is VideoIngestResult.Rejected -> {
                val status = when (res.errorCode) {
                    DiagnosticsErrorCodes.VIDEO_UPLOAD_REPLAY,
                    DiagnosticsErrorCodes.CAPTURE_ABORTED,
                    -> DebugProviderResponses.HTTP_CONFLICT
                    DiagnosticsErrorCodes.SESSION_NOT_FOUND -> DebugProviderResponses.HTTP_NOT_FOUND
                    else -> DebugProviderResponses.HTTP_BAD_REQUEST
                }
                DebugProviderResponses.error(status, res.errorCode, res.message, requestId)
            }
        }
    }

    suspend fun streamArtifactZip(
        requestId: String,
        outputStream: OutputStream,
    ): ArtifactStreamOutcome {
        checkAnyDiagnosticsScope(requestId)?.let { err ->
            return ArtifactStreamOutcome.Error(
                err.statusCode,
                err.errorCode ?: AutomationErrorCodes.SCOPE_DENIED,
                "Diagnostics or screenshots scope required to read artifacts",
                requestId,
            )
        }
        val idCheck = AdbCallerGuard.validateRequestId(requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return ArtifactStreamOutcome.Error(
                DebugProviderResponses.HTTP_BAD_REQUEST, idCheck.errorCode, idCheck.reason, requestId,
            )
        }
        return coordinator.streamArtifactsZip(requestId, outputStream)
    }

    fun cancelSession(requestId: String, reason: String) {
        coordinator.cancelSession(requestId, reason)
    }

    private fun handleReady(requestId: String): DispatchResult {
        checkAnyDiagnosticsScope(requestId)?.let { return it }
        val idCheck = AdbCallerGuard.validateRequestId(requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST, idCheck.errorCode, idCheck.reason,
            )
        }
        val line = coordinator.checkReadyLine(requestId)
        return DebugProviderResponses.plainText(line)
    }

    private suspend fun handleNextShot(requestId: String): DispatchResult {
        checkScope(AdbAutomationScope.SCREENSHOTS, requestId)?.let { return it }
        val idCheck = AdbCallerGuard.validateRequestId(requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST, idCheck.errorCode, idCheck.reason,
            )
        }
        val (_, line) = coordinator.awaitNextShotLine(requestId)
        return DebugProviderResponses.plainText(line)
    }

    private suspend fun handleDone(requestId: String): DispatchResult {
        checkScope(AdbAutomationScope.SCREENRECORD, requestId)?.let { return it }
        val idCheck = AdbCallerGuard.validateRequestId(requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST, idCheck.errorCode, idCheck.reason,
            )
        }
        val line = coordinator.awaitDoneLine(requestId)
        return DebugProviderResponses.plainText(line)
    }

    private fun handleArtifactDescriptor(requestId: String): DispatchResult {
        checkAnyDiagnosticsScope(requestId)?.let { return it }
        val idCheck = AdbCallerGuard.validateRequestId(requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST, idCheck.errorCode, idCheck.reason,
            )
        }
        return if (coordinator.hasArtifactBundle(requestId)) {
            DebugProviderResponses.ok(
                """{"ok":true,"requestId":"$requestId","contentType":"application/zip","uri":"/v1/artifacts/$requestId"}""",
            )
        } else {
            DebugProviderResponses.error(
                DebugProviderResponses.HTTP_NOT_FOUND,
                DiagnosticsErrorCodes.ARTIFACT_NOT_FOUND,
                "No diagnostics artifact bundle found for '$requestId'",
                requestId,
            )
        }
    }

    private suspend fun handlePrepare(arg: String?, extras: Map<String, String>): DispatchResult {
        val targetId = arg?.trim()?.takeIf { it.isNotEmpty() } ?: extras["target"]?.trim()?.takeIf { it.isNotEmpty() }
        return when (val outcome = coordinator.prepare(targetId, extras)) {
            is DiagnosticsPrepareOutcome.Ready -> DebugProviderResponses.ok(
                AutomationJson.encodeToString(outcome.response),
            )
            is DiagnosticsPrepareOutcome.Unavailable -> DispatchResult(
                ok = false,
                statusCode = outcome.statusCode,
                json = AutomationJson.encodeToString(outcome.response),
                errorCode = outcome.errorCode,
            )
            is DiagnosticsPrepareOutcome.Denied -> DebugProviderResponses.error(
                outcome.statusCode, outcome.errorCode, outcome.message, outcome.requestId,
            )
        }
    }

    private suspend fun handleStart(arg: String?, extras: Map<String, String>): DispatchResult {
        val requestId = arg?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras[DebugProviderDispatcher.PARAM_REQUEST_ID]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST,
                AutomationErrorCodes.BAD_REQUEST,
                "Diagnostics 'start' requires a prepared requestId",
            )
        val idCheck = AdbCallerGuard.validateRequestId(requestId)
        if (idCheck is RequestIdValidationResult.Invalid) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST, idCheck.errorCode, idCheck.reason,
            )
        }
        val targetOverride = extras["target"]?.trim()?.takeIf { it.isNotEmpty() }
        return toStartDispatchResult(coordinator.start(requestId, targetOverride, extras))
    }

    private suspend fun handleDiagnosticGoto(arg: String?, extras: Map<String, String>): DispatchResult {
        val targetId = arg?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras["target"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras["targetId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST,
                AutomationErrorCodes.BAD_REQUEST,
                "Navigation 'goto' requires a target identifier",
            )
        return toStartDispatchResult(coordinator.runOneShotGoto(targetId, extras))
    }

    private suspend fun handleDiagnosticAct(arg: String?, extras: Map<String, String>): DispatchResult {
        val targetId = arg?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras["target"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras["targetId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST,
                AutomationErrorCodes.BAD_REQUEST,
                "Navigation 'act' requires a target identifier",
            )
        val action = extras["action"]?.trim()?.takeIf { it.isNotEmpty() } ?: "click"
        return toStartDispatchResult(coordinator.runOneShotAct(targetId, action, extras))
    }

    private fun toStartDispatchResult(outcome: DiagnosticsStartOutcome): DispatchResult = when (outcome) {
        is DiagnosticsStartOutcome.Completed -> DispatchResult(
            ok = outcome.response.ok,
            statusCode = if (outcome.response.ok) DebugProviderResponses.HTTP_OK else DebugProviderResponses.HTTP_CONFLICT,
            json = AutomationJson.encodeToString(outcome.response),
            errorCode = outcome.response.errorCode,
        )
        is DiagnosticsStartOutcome.Denied -> DebugProviderResponses.error(
            outcome.statusCode, outcome.errorCode, outcome.message, outcome.requestId,
        )
    }

    private fun shouldInterceptGoto(extras: Map<String, String>): Boolean {
        val mode = coordinator.resolveCaptureMode(extras, defaultWhenUnspecified = DiagnosticsCaptureMode.OFF)
        return mode != DiagnosticsCaptureMode.OFF
    }

    private fun checkScope(required: AdbAutomationScope, requestId: String? = null): DispatchResult? {
        val session = sessionManager.currentSnapshot()
        if (!session.isActive) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_FORBIDDEN,
                AutomationErrorCodes.SESSION_INACTIVE,
                "ADB automation session is inactive or expired",
                requestId,
            )
        }
        if (required !in session.grantedScopes) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_FORBIDDEN,
                AutomationErrorCodes.SCOPE_DENIED,
                "Missing required scope: ${required.wireName}",
                requestId,
            )
        }
        return null
    }

    private fun checkAnyDiagnosticsScope(requestId: String? = null): DispatchResult? {
        val session = sessionManager.currentSnapshot()
        if (!session.isActive) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_FORBIDDEN,
                AutomationErrorCodes.SESSION_INACTIVE,
                "ADB automation session is inactive or expired",
                requestId,
            )
        }
        val hasAccess = AdbAutomationScope.DIAGNOSTICS in session.grantedScopes ||
            AdbAutomationScope.SCREENSHOTS in session.grantedScopes ||
            AdbAutomationScope.SCREENRECORD in session.grantedScopes
        if (!hasAccess) {
            return DebugProviderResponses.error(
                DebugProviderResponses.HTTP_FORBIDDEN,
                AutomationErrorCodes.SCOPE_DENIED,
                "Missing required scope: diagnostics, screenshots, or screenrecord",
                requestId,
            )
        }
        return null
    }

    companion object {
        const val PATH_READY_PREFIX: String = "/v1/ready/"
        const val PATH_NEXT_SHOT_PREFIX: String = "/v1/next-shot/"
        const val PATH_DONE_PREFIX: String = "/v1/done/"
        const val PATH_ARTIFACTS_PREFIX: String = "/v1/artifacts/"
        const val PATH_SHOTS_PREFIX: String = "/v1/shots/"
        const val PATH_RECORDING_PREFIX: String = "/v1/recording/"
        const val PATH_DIAGNOSTICS_SNAPSHOT_PREFIX: String = "/v1/diagnostics/snapshot/"

        const val METHOD_PREPARE: String = "prepare"
        const val METHOD_START: String = "start"

        internal fun toSnapshotDispatchResult(outcome: DiagnosticsSnapshotReadResult): DispatchResult = when (outcome) {
            is DiagnosticsSnapshotReadResult.Success ->
                DebugProviderResponses.ok(AutomationJson.encodeToString(outcome.response))
            is DiagnosticsSnapshotReadResult.InvalidRequest -> DebugProviderResponses.error(
                DebugProviderResponses.HTTP_BAD_REQUEST, AutomationErrorCodes.BAD_REQUEST, outcome.message,
            )
            is DiagnosticsSnapshotReadResult.NotFound -> DebugProviderResponses.error(
                DebugProviderResponses.HTTP_NOT_FOUND, AutomationErrorCodes.NOT_FOUND,
                "Unknown diagnostics source '${outcome.sourceId}'",
            )
            is DiagnosticsSnapshotReadResult.Failed -> DebugProviderResponses.error(
                DebugProviderResponses.HTTP_INTERNAL_ERROR, AutomationErrorCodes.EXECUTION_FAILED, outcome.message,
            )
        }
    }
}
