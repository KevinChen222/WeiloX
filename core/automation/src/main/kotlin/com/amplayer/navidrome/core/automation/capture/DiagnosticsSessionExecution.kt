package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureMode
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureStatuses
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockAnchor
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockSource
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaEncoder
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameRingBuffer
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsPrepareResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.MutationStatus
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.transport.AdbCallerGuard
import com.amplayer.navidrome.core.automation.transport.DebugProviderResponses
import com.amplayer.navidrome.core.automation.transport.RequestIdValidationResult
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import java.io.File
import java.util.Locale

internal object DiagnosticsSessionExecution {

    fun isVisualMode(mode: DiagnosticsCaptureMode): Boolean =
        mode == DiagnosticsCaptureMode.SHOTS || mode == DiagnosticsCaptureMode.VIDEO

    fun parseBooleanExtra(raw: String?): Boolean {
        val normalized = raw?.trim()?.lowercase(Locale.ROOT)
        return normalized == "true" || normalized == "1"
    }

    fun resolveCaptureMode(
        extras: Map<String, String>,
        defaultWhenUnspecified: DiagnosticsCaptureMode = DiagnosticsCaptureMode.OFF,
    ): DiagnosticsCaptureMode? {
        val rawCapture = extras["capture"]?.trim()?.takeIf { it.isNotEmpty() }
        if (rawCapture != null) return DiagnosticsCaptureMode.fromWireName(rawCapture)
        return if (parseBooleanExtra(extras["diagnose"])) DiagnosticsCaptureMode.TRACE else defaultWhenUnspecified
    }

    fun validatePrepareRequest(
        targetId: String?,
        extras: Map<String, String>,
        sessionManager: AdbAutomationSessionManager,
        lifecycleGuard: AutomationLifecycleGuard,
        zipPackager: StreamingDiagnosticsZipPackager,
        videoDependencies: VideoCaptureDependencies,
        nextRequestId: () -> String,
        recordUnavailable: (String, String) -> Unit,
    ): PrepareValidationResult {
        val cleanTarget = targetId?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras["target"]?.trim()?.takeIf { it.isNotEmpty() }
        val mode = resolveCaptureMode(extras, defaultWhenUnspecified = DiagnosticsCaptureMode.TRACE)
            ?: return PrepareValidationResult.Blocked(
                DiagnosticsPrepareOutcome.Denied(
                    DebugProviderResponses.HTTP_BAD_REQUEST, DiagnosticsErrorCodes.INVALID_CAPTURE_MODE,
                    "Unsupported capture mode '${extras["capture"].orEmpty()}'",
                ),
            )
        if (mode == DiagnosticsCaptureMode.OFF) {
            return PrepareValidationResult.Blocked(
                DiagnosticsPrepareOutcome.Denied(
                    DebugProviderResponses.HTTP_BAD_REQUEST, DiagnosticsErrorCodes.INVALID_CAPTURE_MODE,
                    "prepare requires capture mode trace, shots, or video",
                ),
            )
        }
        val callerId = extras["requestId"]?.trim()?.takeIf { it.isNotEmpty() }
        if (callerId != null) {
            val idCheck = AdbCallerGuard.validateRequestId(callerId)
            if (idCheck is RequestIdValidationResult.Invalid) {
                return PrepareValidationResult.Blocked(
                    DiagnosticsPrepareOutcome.Denied(DebugProviderResponses.HTTP_BAD_REQUEST, idCheck.errorCode, idCheck.reason),
                )
            }
        }
        if (cleanTarget != null) {
            val readCheck = SelfElevationGuard.checkReadTarget(cleanTarget)
            if (!readCheck.allowed) {
                return PrepareValidationResult.Blocked(
                    DiagnosticsPrepareOutcome.Denied(
                        DebugProviderResponses.HTTP_FORBIDDEN,
                        readCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                        readCheck.reason ?: "Target read is forbidden", callerId,
                    ),
                )
            }
        }

        val requiresAct = DiagnosticsActExecution.isActSession(extras)
        DiagnosticsSessionSupport.checkScopesForMode(sessionManager, mode, cleanTarget != null, callerId, requiresAct)
            ?.let { return PrepareValidationResult.Blocked(it) }
        DiagnosticsSessionSupport.checkLifecycleReadiness(lifecycleGuard, mode, callerId)
            ?.let { return PrepareValidationResult.Blocked(it) }

        val minFreeBytes = if (mode == DiagnosticsCaptureMode.VIDEO) {
            videoDependencies.minFreeStorageBytes
        } else {
            StreamingDiagnosticsZipPackager.DEFAULT_MIN_FREE_STORAGE_BYTES
        }
        if (!zipPackager.hasSufficientStorage(minFreeBytes)) {
            return PrepareValidationResult.Blocked(
                DiagnosticsPrepareOutcome.Denied(
                    DebugProviderResponses.HTTP_CONFLICT, DiagnosticsErrorCodes.INSUFFICIENT_STORAGE,
                    "Insufficient storage for diagnostics artifacts", callerId,
                ),
            )
        }

        val requestId = callerId ?: nextRequestId()
        if (mode == DiagnosticsCaptureMode.VIDEO && !videoDependencies.screenrecordProbe.isAvailable()) {
            recordUnavailable(requestId, DiagnosticsErrorCodes.SCREENRECORD_UNAVAILABLE)
            return PrepareValidationResult.Blocked(
                DiagnosticsPrepareOutcome.Unavailable(
                    DiagnosticsPrepareResponse(
                        ok = false, requestId = requestId, captureMode = mode, targetId = cleanTarget,
                        ready = false, readyReason = DiagnosticsErrorCodes.SCREENRECORD_UNAVAILABLE,
                        captureStatus = DiagnosticsCaptureStatuses.UNAVAILABLE,
                        artifactUri = "/v1/artifacts/$requestId", readyUri = "/v1/ready/$requestId",
                    ),
                ),
            )
        }
        return PrepareValidationResult.Valid(
            requestId = requestId,
            mode = mode,
            targetId = cleanTarget,
            syncMarkerEnabled = mode == DiagnosticsCaptureMode.VIDEO && parseBooleanExtra(extras["syncMarker"]),
        )
    }

    fun checkReadyLine(
        requestId: String,
        session: ActiveDiagnosticsSession?,
        unavailableReason: String?,
        abortStatus: String?,
        lifecycleGuard: AutomationLifecycleGuard,
        zipPackager: StreamingDiagnosticsZipPackager,
        videoDependencies: VideoCaptureDependencies,
    ): String {
        if (session == null) return "not_ready:${unavailableReason ?: "unknown_request"}\n"
        if (abortStatus != null) return "not_ready:$abortStatus\n"
        if (session.captureMode == DiagnosticsCaptureMode.VIDEO) {
            if (!videoDependencies.screenrecordProbe.isAvailable()) {
                return "not_ready:${DiagnosticsErrorCodes.SCREENRECORD_UNAVAILABLE}\n"
            }
            if (!zipPackager.hasSufficientStorage(videoDependencies.minFreeStorageBytes)) {
                return "not_ready:${DiagnosticsErrorCodes.INSUFFICIENT_STORAGE}\n"
            }
        }
        val guardDecision = if (isVisualMode(session.captureMode)) {
            lifecycleGuard.canStartVisualCapture()
        } else {
            lifecycleGuard.canStartNavigation()
        }
        return if (guardDecision.allowed) "ready\n" else "not_ready:${guardDecision.reason ?: "lifecycle_blocked"}\n"
    }

    fun buildPreparedResponse(session: ActiveDiagnosticsSession): DiagnosticsPrepareOutcome.Ready =
        DiagnosticsPrepareOutcome.Ready(
            DiagnosticsPrepareResponse(
                requestId = session.requestId,
                captureMode = session.captureMode,
                targetId = session.targetId,
                ready = true,
                captureStatus = DiagnosticsCaptureStatuses.PREPARED,
                artifactUri = "/v1/artifacts/${session.requestId}",
                readyUri = "/v1/ready/${session.requestId}",
                nextShotUri = if (session.captureMode == DiagnosticsCaptureMode.SHOTS) "/v1/next-shot/${session.requestId}" else null,
                uploadShotUriPrefix = if (session.captureMode == DiagnosticsCaptureMode.SHOTS) "/v1/shots/${session.requestId}/" else null,
                doneUri = if (session.captureMode == DiagnosticsCaptureMode.VIDEO) "/v1/done/${session.requestId}" else null,
                uploadRecordingUri = if (session.captureMode == DiagnosticsCaptureMode.VIDEO) "/v1/recording/${session.requestId}" else null,
                syncMarkerEnabled = session.syncMarkerEnabled,
            ),
        )

    fun commitUpdatedVideoBundle(
        session: ActiveDiagnosticsSession,
        outcome: VideoIngestResult,
        lock: Any,
        zipPackager: StreamingDiagnosticsZipPackager,
    ) {
        val base = synchronized(lock) { session.committedBasePayload } ?: return
        val updated = when (outcome) {
            is VideoIngestResult.Accepted -> base.copy(
                manifest = base.manifest.copy(
                    hasVideo = true,
                    videoFile = outcome.asset.fileName,
                    videoIndexFile = if (outcome.asset.videoIndexJsonl != null) {
                        StreamingDiagnosticsZipPackager.FILE_VIDEO_INDEX_JSONL
                    } else {
                        null
                    },
                    videoRedactedDropped = false,
                ),
                video = outcome.asset,
            )
            is VideoIngestResult.Rejected -> if (outcome.redactedDropped) {
                base.copy(
                    manifest = base.manifest.copy(
                        captureStatus = DiagnosticsCaptureStatuses.ABORTED_SENSITIVE,
                        hasVideo = false,
                        videoFile = null,
                        videoIndexFile = null,
                        videoRedactedDropped = true,
                    ),
                    video = null,
                )
            } else {
                null
            }
        }
        if (updated != null) {
            synchronized(lock) { session.committedBasePayload = updated }
            zipPackager.commitBundle(updated)
        }
        session.stagingDir?.let(zipPackager::cleanupTempSessionDir)
    }

    data class PrepareConflictCheckResult(
        val denied: DiagnosticsPrepareOutcome.Denied? = null,
        val staleStagingDirToDelete: File? = null,
    )

    fun resolvePrepareConflictOrCleanup(
        requestId: String,
        sessions: MutableMap<String, ActiveDiagnosticsSession>,
        unavailableReasons: MutableMap<String, String>,
        requestRegistry: AutomationRequestRegistry,
    ): PrepareConflictCheckResult {
        val existing = sessions[requestId]
        val regSummary = requestRegistry.getSummary(requestId)
        val committedMutation = regSummary?.mutationStatus == MutationStatus.COMMITTED ||
            regSummary?.mutationStatus == MutationStatus.COMMITTED_PRESERVED
        if (existing != null) {
            val isActive = existing.stage != DiagnosticsSessionStage.FINALIZED && existing.abortStatus == null
            if (isActive) {
                return PrepareConflictCheckResult(
                    denied = DiagnosticsPrepareOutcome.Denied(
                        DebugProviderResponses.HTTP_CONFLICT,
                        DiagnosticsErrorCodes.SESSION_ALREADY_ACTIVE,
                        "Diagnostics session '$requestId' is already active",
                        requestId,
                    ),
                )
            }
            if (committedMutation) {
                return PrepareConflictCheckResult(
                    denied = DiagnosticsPrepareOutcome.Denied(
                        DebugProviderResponses.HTTP_CONFLICT,
                        AutomationErrorCodes.REQUEST_CONFLICT,
                        "Duplicate requestId '$requestId' with committed mutation",
                        requestId,
                    ),
                )
            }
            if (regSummary != null && !requestRegistry.releaseNonCommittedTerminal(requestId)) {
                return PrepareConflictCheckResult(
                    denied = DiagnosticsPrepareOutcome.Denied(
                        DebugProviderResponses.HTTP_CONFLICT,
                        AutomationErrorCodes.REQUEST_CONFLICT,
                        "Duplicate active requestId '$requestId'",
                        requestId,
                    ),
                )
            }
            sessions.remove(requestId)
            unavailableReasons.remove(requestId)
            return PrepareConflictCheckResult(staleStagingDirToDelete = existing.stagingDir)
        }
        if (regSummary != null) {
            return PrepareConflictCheckResult(
                denied = DiagnosticsPrepareOutcome.Denied(
                    DebugProviderResponses.HTTP_CONFLICT,
                    AutomationErrorCodes.REQUEST_CONFLICT,
                    "Duplicate requestId '$requestId'",
                    requestId,
                ),
            )
        }
        return PrepareConflictCheckResult()
    }

    fun resolveStartDenied(
        requestId: String,
        found: ActiveDiagnosticsSession?,
    ): DiagnosticsStartOutcome.Denied? {
        if (found == null) {
            return DiagnosticsStartOutcome.Denied(
                DebugProviderResponses.HTTP_NOT_FOUND,
                DiagnosticsErrorCodes.SESSION_NOT_FOUND,
                "No prepared diagnostics session found for '$requestId'",
                requestId,
            )
        }
        if (found.abortStatus != null) {
            return DiagnosticsStartOutcome.Denied(
                DebugProviderResponses.HTTP_CONFLICT,
                DiagnosticsErrorCodes.SESSION_ABORTED,
                "Diagnostics session '$requestId' was aborted (${found.abortStatus})",
                requestId,
            )
        }
        return when (found.stage) {
            DiagnosticsSessionStage.PREPARED -> null
            DiagnosticsSessionStage.RUNNING -> DiagnosticsStartOutcome.Denied(
                DebugProviderResponses.HTTP_CONFLICT,
                DiagnosticsErrorCodes.SESSION_ALREADY_STARTED,
                "Diagnostics session '$requestId' has already started",
                requestId,
            )
            DiagnosticsSessionStage.FINALIZED -> DiagnosticsStartOutcome.Denied(
                DebugProviderResponses.HTTP_CONFLICT,
                DiagnosticsErrorCodes.SESSION_FINALIZED,
                "Diagnostics session '$requestId' is already finalized",
                requestId,
            )
        }
    }

    fun markSessionStarted(session: ActiveDiagnosticsSession) {
        val startRelMs = session.clockAnchor.relativeMs()
        session.runStartedAtRelativeMs = startRelMs
        if (session.captureMode == DiagnosticsCaptureMode.VIDEO && session.syncMarkerEnabled) {
            session.syncMarkerActivatedRelativeMs = startRelMs
        }
        session.stage = DiagnosticsSessionStage.RUNNING
    }

    fun markSessionEnded(session: ActiveDiagnosticsSession): Long {
        val relMs = session.clockAnchor.relativeMs()
        if (session.doneSignaledAtRelativeMs == null) session.doneSignaledAtRelativeMs = relMs
        if (session.syncMarkerActivatedRelativeMs != null && session.syncMarkerDeactivatedRelativeMs == null) {
            session.syncMarkerDeactivatedRelativeMs = relMs
        }
        return relMs
    }

    fun buildVideoAlignmentWindow(session: ActiveDiagnosticsSession): VideoAlignmentWindow =
        VideoAlignmentWindow(
            steps = session.steps.toList(),
            sessionDurationMs = session.sessionDurationMs,
            runStartedAtRelativeMs = session.runStartedAtRelativeMs,
            syncMarkerActivatedRelativeMs = session.syncMarkerActivatedRelativeMs,
            syncMarkerDeactivatedRelativeMs = session.syncMarkerDeactivatedRelativeMs,
            doneSignaledAtRelativeMs = session.doneSignaledAtRelativeMs,
        )

    fun parseRequestedSourceIds(extras: Map<String, String>): Set<String>? {
        val raw = extras["sources"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val ids = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toCollection(LinkedHashSet())
        return ids.takeIf { it.isNotEmpty() }
    }

    fun resolveActiveSamplers(
        frameSamplers: Set<DiagnosticsFrameSourceSampler>,
        requestedSourceIds: Set<String>?,
    ): Set<DiagnosticsFrameSourceSampler> {
        if (requestedSourceIds == null) return frameSamplers
        return frameSamplers.filterTo(LinkedHashSet()) { it.samplerId in requestedSourceIds }
    }

    fun createSession(
        valid: PrepareValidationResult.Valid,
        extras: Map<String, String>,
        clock: MonotonicClock,
        clockSource: DiagnosticsClockSource,
        sessionManager: AdbAutomationSessionManager,
        diagnosticsCatalog: AutomationDiagnosticsCatalog,
        hostStateProvider: AutomationHostStateProvider,
        frameSamplers: Set<DiagnosticsFrameSourceSampler>,
        zipPackager: StreamingDiagnosticsZipPackager,
        videoDependencies: VideoCaptureDependencies,
        shotUploadTimeoutMs: Long,
    ): ActiveDiagnosticsSession {
        val clockAnchor = DiagnosticsClockAnchor.capture(clockSource)
        val requestedSourceIds = parseRequestedSourceIds(extras)
        val activeSamplers = resolveActiveSamplers(frameSamplers, requestedSourceIds)
        val stagingDir = if (isVisualMode(valid.mode)) zipPackager.createTempSessionDir(valid.requestId) else null
        val shotCoordinator = if (valid.mode == DiagnosticsCaptureMode.SHOTS && stagingDir != null) {
            ShotCaptureCoordinator(valid.requestId, stagingDir, clockAnchor, shotUploadTimeoutMs)
        } else {
            null
        }
        val videoCoordinator = if (valid.mode == DiagnosticsCaptureMode.VIDEO && stagingDir != null) {
            VideoCaptureCoordinator(valid.requestId, stagingDir, valid.syncMarkerEnabled, videoDependencies)
        } else {
            null
        }
        return ActiveDiagnosticsSession(
            requestId = valid.requestId, captureMode = valid.mode, targetId = valid.targetId, extras = extras,
            clockAnchor = clockAnchor, startedAtElapsedMs = clock.elapsedRealtimeMillis(),
            gateMask = computeGateMask(valid.mode, sessionManager, diagnosticsCatalog, activeSamplers, requestedSourceIds),
            ringBuffer = DiagnosticsFrameRingBuffer(),
            deltaEncoder = DiagnosticsFrameDeltaEncoder(clockAnchor.t0MonoNanos),
            stagingDir = stagingDir, shotCoordinator = shotCoordinator, videoCoordinator = videoCoordinator,
            syncMarkerEnabled = valid.syncMarkerEnabled,
            appRouteStart = hostStateProvider.currentHostState().currentRoute,
            requestedSourceIds = requestedSourceIds,
            activeSamplers = activeSamplers,
        )
    }

    fun computeGateMask(
        mode: DiagnosticsCaptureMode,
        sessionManager: AdbAutomationSessionManager,
        diagnosticsCatalog: AutomationDiagnosticsCatalog,
        frameSamplers: Set<DiagnosticsFrameSourceSampler>,
        requestedSourceIds: Set<String>? = null,
    ): Long {
        if (requestedSourceIds != null) {
            var mask = if (isVisualMode(mode)) DiagnosticsGate.BIT_VISUAL_CAPTURE else DiagnosticsGate.BIT_NONE
            for (sampler in frameSamplers) {
                if (sampler.samplerId in requestedSourceIds) {
                    mask = mask or sampler.requiredGateBits
                }
            }
            if (sessionManager.hasScope(AdbAutomationScope.DIAGNOSTICS)) {
                for (source in diagnosticsCatalog.listSources()) {
                    if (source.descriptor.id in requestedSourceIds) {
                        mask = mask or source.descriptor.gateBit
                    }
                }
            }
            return mask
        }
        var mask = DiagnosticsGate.BIT_UI_STATE or DiagnosticsGate.BIT_NAVIGATION or
            DiagnosticsGate.BIT_RENDER_METRICS or DiagnosticsGate.BIT_AUTOMATION_IPC
        if (isVisualMode(mode)) mask = mask or DiagnosticsGate.BIT_VISUAL_CAPTURE
        for (sampler in frameSamplers) mask = mask or sampler.requiredGateBits
        if (sessionManager.hasScope(AdbAutomationScope.DIAGNOSTICS)) {
            for (source in diagnosticsCatalog.listSources()) mask = mask or source.descriptor.gateBit
        }
        return mask
    }

    sealed interface PrepareValidationResult {
        data class Valid(
            val requestId: String,
            val mode: DiagnosticsCaptureMode,
            val targetId: String?,
            val syncMarkerEnabled: Boolean,
        ) : PrepareValidationResult

        data class Blocked(val outcome: DiagnosticsPrepareOutcome) : PrepareValidationResult
    }
}
