package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureMode
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureStatuses
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockSource
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsLogLine
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsShotCheckpoints
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavigationResult
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.CaptureStatus
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationInterruptCategory
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleEvent
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.EmptyAutomationHostStateProvider
import com.amplayer.navidrome.core.automation.transport.DebugProviderResponses
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsCorrelationContext
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.source.PluginDiagnosticCorrelationScope
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import java.io.InputStream
import java.io.OutputStream
import java.util.Optional
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Orchestrates `off` / `trace` / `shots` / `video` diagnostics capture sessions alongside
 * [UiAutomationEngine], gating [DiagnosticsGate] strictly while active, handling lifecycle aborts
 * without mixing capture and navigation statuses, and committing streaming ZIP bundles.
 */
@Singleton
class DiagnosticsSessionCoordinator private constructor(
    private val sessionManager: AdbAutomationSessionManager, private val lifecycleGuard: AutomationLifecycleGuard,
    private val requestRegistry: AutomationRequestRegistry, private val uiEngine: UiAutomationEngine,
    private val diagnosticsCatalog: AutomationDiagnosticsCatalog, private val hostStateProvider: AutomationHostStateProvider,
    private val frameSamplers: Set<DiagnosticsFrameSourceSampler>, private val zipPackager: StreamingDiagnosticsZipPackager,
    private val pluginDiagnosticLogger: PluginDiagnosticLogger?, private val clock: MonotonicClock,
    private val clockSource: DiagnosticsClockSource, private val videoDependencies: VideoCaptureDependencies,
    private val defaultPreRollMs: Long, private val defaultPostRollMs: Long,
    private val defaultVideoPreRollMs: Long, private val defaultVideoPostRollMs: Long,
    private val shotUploadTimeoutMs: Long,
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager, lifecycleGuard: AutomationLifecycleGuard,
        requestRegistry: AutomationRequestRegistry, uiEngine: UiAutomationEngine,
        diagnosticsCatalog: AutomationDiagnosticsCatalog, optionalHostStateProvider: Optional<AutomationHostStateProvider>,
        frameSamplers: Set<@JvmSuppressWildcards DiagnosticsFrameSourceSampler>, zipPackager: StreamingDiagnosticsZipPackager,
        optionalPluginDiagnosticLogger: Optional<PluginDiagnosticLogger>,
        optionalSyncMarkerVerifier: Optional<SyncMarkerAlignmentVerifier>, clock: MonotonicClock,
    ) : this(
        sessionManager, lifecycleGuard, requestRegistry, uiEngine, diagnosticsCatalog,
        optionalHostStateProvider.orElse(EmptyAutomationHostStateProvider),
        frameSamplers, zipPackager, optionalPluginDiagnosticLogger.orElse(null),
        clock, DiagnosticsClockSource.SystemDefault,
        VideoCaptureDependencies(syncMarkerVerifier = optionalSyncMarkerVerifier.orElse(VideoCaptureDependencies.SystemDefault.syncMarkerVerifier)),
        DEFAULT_PRE_ROLL_MS, DEFAULT_POST_ROLL_MS,
        VideoCaptureCoordinator.DEFAULT_VIDEO_PRE_ROLL_MS, VideoCaptureCoordinator.DEFAULT_VIDEO_POST_ROLL_MS,
        ShotCaptureCoordinator.DEFAULT_SHOT_UPLOAD_TIMEOUT_MS,
    )

    private val lock = Any()
    private val sessions = LinkedHashMap<String, ActiveDiagnosticsSession>()
    private val unavailableReasons = LinkedHashMap<String, String>()
    private val requestSeq = AtomicLong(0L)
    private val _syncMarkerActive = MutableStateFlow(false)
    val syncMarkerActive: StateFlow<Boolean> = _syncMarkerActive.asStateFlow()

    init { lifecycleGuard.addListener(::onLifecycleEvent) }

    suspend fun prepare(
        targetId: String?,
        extras: Map<String, String> = emptyMap(),
    ): DiagnosticsPrepareOutcome {
        val validated = DiagnosticsSessionExecution.validatePrepareRequest(
            targetId = targetId, extras = extras, sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard, zipPackager = zipPackager,
            videoDependencies = videoDependencies,
            nextRequestId = { "diag-${requestSeq.incrementAndGet()}" },
            recordUnavailable = { id, reason -> synchronized(lock) { unavailableReasons[id] = reason } },
        )
        if (validated is DiagnosticsSessionExecution.PrepareValidationResult.Blocked) return validated.outcome
        val valid = validated as DiagnosticsSessionExecution.PrepareValidationResult.Valid

        val conflict = synchronized(lock) {
            DiagnosticsSessionExecution.resolvePrepareConflictOrCleanup(
                valid.requestId, sessions, unavailableReasons, requestRegistry,
            )
        }
        conflict.denied?.let { return it }
        conflict.staleStagingDirToDelete?.let(zipPackager::cleanupTempSessionDir)

        val session = DiagnosticsSessionExecution.createSession(
            valid, extras, clock, clockSource, sessionManager, diagnosticsCatalog,
            hostStateProvider, frameSamplers, zipPackager, videoDependencies, shotUploadTimeoutMs,
        )

        if (DiagnosticsSessionExecution.isVisualMode(valid.mode)) {
            val visualDecision = lifecycleGuard.beginVisualCapture(valid.requestId)
            if (!visualDecision.allowed) {
                session.stagingDir?.let(zipPackager::cleanupTempSessionDir)
                return DiagnosticsPrepareOutcome.Denied(
                    DebugProviderResponses.HTTP_CONFLICT, DiagnosticsErrorCodes.SENSITIVE_SCREEN_ACTIVE,
                    "Visual capture blocked: ${visualDecision.reason.orEmpty()}", valid.requestId,
                )
            }
            session.visualCaptureRegistered = true
        }

        synchronized(lock) {
            unavailableReasons.remove(valid.requestId)
            sessions[valid.requestId] = session
            refreshDiagnosticsGateLocked()
        }
        for (sampler in session.activeSamplers) sampler.start(session.ringBuffer)
        DiagnosticsSessionSupport.attachPluginLogTap(pluginDiagnosticLogger, session, lock)
        DiagnosticsSessionSupport.tapDiagnosticsSources(sessionManager, diagnosticsCatalog, session, lock, "prepare")
        return DiagnosticsSessionExecution.buildPreparedResponse(session)
    }

    fun checkReadyLine(requestId: String): String {
        val (session, unavailable, abort) = synchronized(lock) {
            Triple(sessions[requestId], unavailableReasons[requestId], sessions[requestId]?.abortStatus)
        }
        return DiagnosticsSessionExecution.checkReadyLine(
            requestId, session, unavailable, abort, lifecycleGuard, zipPackager, videoDependencies,
        )
    }

    suspend fun start(
        requestId: String, targetIdOverride: String? = null, extrasOverride: Map<String, String> = emptyMap(),
    ): DiagnosticsStartOutcome = startInternal(requestId, targetIdOverride, extrasOverride, oneShot = false)

    private suspend fun startInternal(
        requestId: String, targetIdOverride: String?, extrasOverride: Map<String, String>, oneShot: Boolean,
    ): DiagnosticsStartOutcome {
        val session = synchronized(lock) {
            val found = sessions[requestId]
            DiagnosticsSessionExecution.resolveStartDenied(requestId, found)?.let { return it }
            val ready = requireNotNull(found)
            DiagnosticsSessionExecution.markSessionStarted(ready)
            // One-shot trace has no host prepare->start gap; keep runStartedAtRelativeMs anchored at 0ms.
            if (oneShot && ready.captureMode == DiagnosticsCaptureMode.TRACE) ready.runStartedAtRelativeMs = 0L
            refreshSyncMarkerLocked()
            ready
        }
        val effectiveTarget = targetIdOverride?.trim()?.takeIf { it.isNotEmpty() } ?: session.targetId
        return executeActiveSession(session, effectiveTarget, session.extras + extrasOverride)
    }

    suspend fun runOneShotGoto(targetId: String, extras: Map<String, String>): DiagnosticsStartOutcome = runOneShot(targetId, extras)

    suspend fun runOneShotAct(targetId: String, action: String, extras: Map<String, String>): DiagnosticsStartOutcome = runOneShot(
        targetId, extras + mapOf(DiagnosticsActExecution.EXTRA_METHOD to DiagnosticsActExecution.METHOD_ACT, DiagnosticsActExecution.EXTRA_ACTION to action),
    )

    private suspend fun runOneShot(targetId: String, extras: Map<String, String>): DiagnosticsStartOutcome = when (val p = prepare(targetId, extras)) {
        is DiagnosticsPrepareOutcome.Denied -> DiagnosticsStartOutcome.Denied(p.statusCode, p.errorCode, p.message, p.requestId)
        is DiagnosticsPrepareOutcome.Unavailable -> DiagnosticsStartOutcome.Denied(
            p.statusCode, p.errorCode, p.response.readyReason ?: DiagnosticsErrorCodes.SCREENRECORD_UNAVAILABLE, p.response.requestId,
        )
        is DiagnosticsPrepareOutcome.Ready -> startInternal(p.response.requestId, targetId, extras, oneShot = true)
    }

    suspend fun awaitNextShotLine(requestId: String): Pair<Boolean, String> {
        val coordinator = synchronized(lock) { sessions[requestId] }?.shotCoordinator
            ?: return true to ShotCaptureCoordinator.DONE_LINE
        return true to coordinator.awaitNextShotLine()
    }

    suspend fun ingestShotStream(requestId: String, node: Int, inputStream: InputStream): ShotIngestResult {
        val session = synchronized(lock) { sessions[requestId] } ?: return ShotIngestResult.Rejected(
            DiagnosticsErrorCodes.SESSION_NOT_FOUND, "No diagnostics session found for '$requestId'",
        )
        val coordinator = session.shotCoordinator ?: return ShotIngestResult.Rejected(
            DiagnosticsErrorCodes.INVALID_CAPTURE_MODE, "Session '$requestId' is not in shots capture mode",
        )
        return coordinator.ingestShotStream(node, inputStream, uiEngine.listVisible().revision)
    }

    suspend fun awaitDoneLine(requestId: String): String {
        val session = synchronized(lock) { sessions[requestId] } ?: return "aborted:unknown_request\n"
        val coordinator = session.videoCoordinator ?: return "aborted:${DiagnosticsErrorCodes.INVALID_CAPTURE_MODE}\n"
        return coordinator.awaitDoneLine()
    }

    fun registerRecordingUpload(requestId: String): RecordingUploadRegistration {
        val session = synchronized(lock) { sessions[requestId] } ?: return RecordingUploadRegistration.Rejected(
            DebugProviderResponses.HTTP_NOT_FOUND, DiagnosticsErrorCodes.SESSION_NOT_FOUND,
            "No diagnostics session found for '$requestId'",
        )
        val coordinator = session.videoCoordinator ?: return RecordingUploadRegistration.Rejected(
            DebugProviderResponses.HTTP_BAD_REQUEST, DiagnosticsErrorCodes.INVALID_CAPTURE_MODE,
            "Session '$requestId' is not in video capture mode",
        )
        return coordinator.registerUpload()
    }

    suspend fun ingestRecordingStream(requestId: String, inputStream: InputStream): VideoIngestResult {
        val session = synchronized(lock) { sessions[requestId] } ?: return VideoIngestResult.Rejected(
            DiagnosticsErrorCodes.SESSION_NOT_FOUND, "No diagnostics session found for '$requestId'",
        )
        val coordinator = session.videoCoordinator ?: return VideoIngestResult.Rejected(
            DiagnosticsErrorCodes.INVALID_CAPTURE_MODE, "Session '$requestId' is not in video capture mode",
        )
        return coordinator.ingestRecordingStream(
            inputStream = inputStream,
            alignmentProvider = {
                withTimeoutOrNull(INFLIGHT_AWAIT_TIMEOUT_MS) { session.finalizationDeferred.await() }
                synchronized(lock) { DiagnosticsSessionExecution.buildVideoAlignmentWindow(session) }
            },
            onFinalized = { outcome ->
                withTimeoutOrNull(INFLIGHT_AWAIT_TIMEOUT_MS) { session.finalizationDeferred.await() }
                DiagnosticsSessionExecution.commitUpdatedVideoBundle(session, outcome, lock, zipPackager)
            },
        )
    }

    suspend fun streamArtifactsZip(requestId: String, outputStream: OutputStream): ArtifactStreamOutcome {
        val activeSession = synchronized(lock) { sessions[requestId] }
        if (activeSession != null) {
            if (!activeSession.finalizationDeferred.isCompleted) {
                activeSession.shotCoordinator?.awaitInFlightUploads(INFLIGHT_AWAIT_TIMEOUT_MS)
                val finalized = withTimeoutOrNull(INFLIGHT_AWAIT_TIMEOUT_MS) {
                    activeSession.finalizationDeferred.await(); true
                }
                if (finalized == null) {
                    return ArtifactStreamOutcome.Error(
                        DebugProviderResponses.HTTP_ACCEPTED, DiagnosticsErrorCodes.ARTIFACT_NOT_READY,
                        "Diagnostics bundle '$requestId' is still finalizing", requestId,
                    )
                }
            }
            val videoReady = activeSession.videoCoordinator?.awaitPendingIngestion(INFLIGHT_AWAIT_TIMEOUT_MS) ?: true
            if (!videoReady) {
                return ArtifactStreamOutcome.Error(
                    DebugProviderResponses.HTTP_ACCEPTED, DiagnosticsErrorCodes.ARTIFACT_NOT_READY,
                    "Video recording ingestion for '$requestId' is still running", requestId,
                )
            }
        }
        return if (zipPackager.streamBundleZip(requestId, outputStream)) {
            ArtifactStreamOutcome.Streamed
        } else {
            ArtifactStreamOutcome.Error(
                DebugProviderResponses.HTTP_NOT_FOUND, DiagnosticsErrorCodes.ARTIFACT_NOT_FOUND,
                "No diagnostics artifact bundle found for '$requestId'", requestId,
            )
        }
    }

    fun hasArtifactBundle(requestId: String): Boolean = zipPackager.hasBundle(requestId)

    fun cancelSession(requestId: String, reason: String = "cancelled_by_caller") {
        val session = synchronized(lock) { sessions[requestId] } ?: return
        abortSession(session, DiagnosticsCaptureStatuses.ABORTED_REVOKED, purgeSensitive = false, reason = reason)
    }

    fun resolveCaptureMode(
        extras: Map<String, String>,
        defaultWhenUnspecified: DiagnosticsCaptureMode = DiagnosticsCaptureMode.OFF,
    ): DiagnosticsCaptureMode? = DiagnosticsSessionExecution.resolveCaptureMode(extras, defaultWhenUnspecified)

    private suspend fun executeActiveSession(
        session: ActiveDiagnosticsSession,
        targetId: String?,
        extras: Map<String, String>,
    ): DiagnosticsStartOutcome {
        val requestId = session.requestId
        val defaultPre = if (session.captureMode == DiagnosticsCaptureMode.VIDEO) defaultVideoPreRollMs else defaultPreRollMs
        val defaultPost = if (session.captureMode == DiagnosticsCaptureMode.VIDEO) defaultVideoPostRollMs else defaultPostRollMs
        val preRollMs = extras["preRollMs"]?.trim()?.toLongOrNull()?.coerceIn(0L, MAX_ROLL_MS) ?: defaultPre
        val postRollMs = extras["postRollMs"]?.trim()?.toLongOrNull()?.coerceIn(0L, MAX_ROLL_MS) ?: defaultPost
        var navResult: UiNavigationResult? = null

        try {
            if (DiagnosticsSessionExecution.isVisualMode(session.captureMode) && !session.visualCaptureRegistered) {
                val decision = lifecycleGuard.beginVisualCapture(requestId)
                if (!decision.allowed) {
                    val abortStatus = DiagnosticsSessionSupport.mapAbortReasonToStatus(decision.reason)
                    abortSession(
                        session, abortStatus,
                        purgeSensitive = abortStatus == DiagnosticsCaptureStatuses.ABORTED_SENSITIVE,
                        reason = decision.reason,
                    )
                } else {
                    synchronized(lock) { session.visualCaptureRegistered = true }
                }
            }

            DiagnosticsActExecution.runPreRoll(session, preRollMs, lock) { stepIdx -> sampleAllSamplersNow(session, stepIdx) }

            if (targetId != null && DiagnosticsActExecution.isActSession(extras)) {
                navResult = DiagnosticsActExecution.executeActTarget(
                    session, targetId, extras, preRollMs, postRollMs, lock, uiEngine,
                ) { stepIdx -> sampleAllSamplersNow(session, stepIdx) }
            } else if (targetId != null) {
                val observer = DiagnosticsSessionSupport.createStepObserver(session, extras, lock) { stepIdx ->
                    sampleAllSamplersNow(session, stepIdx)
                }
                val navContext = DiagnosticsCorrelationContext(requestId) +
                    PluginDiagnosticCorrelationScope.asContextElement(requestId)
                navResult = withContext(navContext) {
                    uiEngine.goto(targetId, extras + ("requestId" to requestId), observer)
                }
                if (navResult?.ok == false) {
                    session.videoCoordinator?.markFailed(navResult.errorCode ?: "navigation_failed")
                }
            } else {
                requestRegistry.register(requestId, "diagnostics:${session.captureMode.wireName}")
                requestRegistry.markRunning(requestId, captureStatus = CaptureStatus.CAPTURING)
                if (session.captureMode == DiagnosticsCaptureMode.SHOTS) {
                    val checkpoints = DiagnosticsSessionSupport.parseCustomCheckpoints(extras)
                        .ifEmpty { listOf(DiagnosticsShotCheckpoints.START) }
                    for (cp in checkpoints) {
                        if (synchronized(lock) { session.abortStatus != null }) break
                        session.shotCoordinator?.requestCheckpoint(cp, null, uiEngine.listVisible().revision)
                    }
                }
            }

            val navSucceeded = navResult?.ok ?: true
            if (navSucceeded) DiagnosticsActExecution.runPostRoll(session, postRollMs, lock) { sampleAllSamplersNow(session, it) }
            if (navSucceeded && synchronized(lock) { session.abortStatus == null }) {
                synchronized(lock) { session.doneSignaledAtRelativeMs = session.clockAnchor.relativeMs() }
                session.videoCoordinator?.markCompleted()
            }
            session.shotCoordinator?.awaitInFlightUploads(INFLIGHT_AWAIT_TIMEOUT_MS)
            session.shotCoordinator?.finish()
            DiagnosticsSessionSupport.tapDiagnosticsSources(sessionManager, diagnosticsCatalog, session, lock, "finish")
        } finally {
            DiagnosticsSessionSupport.detachPluginLogTap(session, lock)
            stopSamplersIfIdle(session)
            session.shotCoordinator?.finish()
            session.videoCoordinator?.markFailed(synchronized(lock) { session.abortStatus } ?: "execution_aborted")
            val endVisual = synchronized(lock) {
                val active = session.visualCaptureRegistered
                session.visualCaptureRegistered = false
                active
            }
            if (endVisual) lifecycleGuard.endVisualCapture(requestId)
            synchronized(lock) {
                DiagnosticsSessionExecution.markSessionEnded(session)
                session.ringBuffer.drainAll(session.deltaEncoder) { rec -> session.frames += rec }
                alignStepWindowsLocked(session)
                session.stage = DiagnosticsSessionStage.FINALIZED
                refreshDiagnosticsGateLocked()
                refreshSyncMarkerLocked()
            }
        }

        return DiagnosticsSessionSupport.finalizeAndCommitBundle(
            session, targetId, navResult, lock, clock, hostStateProvider, zipPackager, requestRegistry,
        )
    }

    private fun alignStepWindowsLocked(session: ActiveDiagnosticsSession) {
        val actionSteps = session.steps.filter { it.action != "pre_roll" && it.action != "post_roll" }
        if (actionSteps.isEmpty()) return
        val firstActionStart = actionSteps.minOf { it.tStartMs }
        val lastActionEnd = actionSteps.maxOf { it.tEndMs }
        for (i in session.steps.indices) {
            val step = session.steps[i]
            if (step.action == "pre_roll" && step.tEndMs >= firstActionStart && step.tStartMs < firstActionStart) {
                session.steps[i] = step.copy(tEndMs = firstActionStart - 1L)
            } else if (step.action == "post_roll" && step.tStartMs <= lastActionEnd && step.tEndMs > lastActionEnd) {
                session.steps[i] = step.copy(tStartMs = lastActionEnd + 1L)
            }
        }
        if (session.captureMode == DiagnosticsCaptureMode.TRACE) {
            val runStart = session.runStartedAtRelativeMs
            if (runStart != null && runStart > firstActionStart) {
                session.runStartedAtRelativeMs = firstActionStart
            }
        }
    }

    private fun refreshDiagnosticsGateLocked() {
        var combined = DiagnosticsGate.BIT_NONE
        for (s in sessions.values) {
            if (s.stage != DiagnosticsSessionStage.FINALIZED && s.abortStatus == null) combined = combined or s.gateMask
        }
        if (combined == DiagnosticsGate.BIT_NONE) DiagnosticsGate.reset() else DiagnosticsGate.setMask(combined)
    }

    private fun refreshSyncMarkerLocked() {
        _syncMarkerActive.value = sessions.values.any { s ->
            s.captureMode == DiagnosticsCaptureMode.VIDEO && s.syncMarkerEnabled &&
                s.stage == DiagnosticsSessionStage.RUNNING && s.abortStatus == null
        }
    }

    private fun stopSamplersIfIdle(endingSession: ActiveDiagnosticsSession) {
        val stillNeeded = synchronized(lock) {
            sessions.values
                .filter { it !== endingSession && it.stage != DiagnosticsSessionStage.FINALIZED && it.abortStatus == null }
                .flatMapTo(LinkedHashSet()) { it.activeSamplers }
        }
        for (sampler in endingSession.activeSamplers) {
            if (sampler !in stillNeeded) sampler.stop()
        }
    }

    private fun sampleAllSamplersNow(session: ActiveDiagnosticsSession, stepIndex: Int) {
        val nowMono = clockSource.monoNanos()
        for (sampler in session.activeSamplers) sampler.sampleNow(session.ringBuffer, nowMono, stepIndex)
    }

    private fun onLifecycleEvent(event: AutomationLifecycleEvent) {
        if (event.category != AutomationInterruptCategory.VISUAL_CAPTURE_INTERRUPTED &&
            event.category != AutomationInterruptCategory.SESSION_REVOKED
        ) return
        val status = if (event.category == AutomationInterruptCategory.SESSION_REVOKED) {
            DiagnosticsCaptureStatuses.ABORTED_REVOKED
        } else {
            DiagnosticsSessionSupport.mapAbortReasonToStatus(event.reason)
        }
        val purgeSensitive = status == DiagnosticsCaptureStatuses.ABORTED_SENSITIVE
        val targets = synchronized(lock) {
            sessions.values.filter { s ->
                val pendingVideoPurge = purgeSensitive && s.videoCoordinator != null && s.videoCoordinator.snapshotStoredVideo() == null
                (s.stage != DiagnosticsSessionStage.FINALIZED || pendingVideoPurge) &&
                    (event.affectedRequestIds.isEmpty() || s.requestId in event.affectedRequestIds)
            }
        }
        for (session in targets) abortSession(session, status, purgeSensitive, event.reason)
    }

    private fun abortSession(session: ActiveDiagnosticsSession, status: String, purgeSensitive: Boolean, reason: String?) {
        val shouldEndVisual = synchronized(lock) {
            if (session.abortStatus == null) session.abortStatus = status
            val abortRelMs = DiagnosticsSessionExecution.markSessionEnded(session)
            val wasVisual = session.visualCaptureRegistered
            session.visualCaptureRegistered = false
            session.logs += DiagnosticsLogLine(
                seq = session.logSeq++, tMs = abortRelMs, source = "diagnostics.lifecycle", level = "warn",
                correlationId = session.requestId, message = "capture_aborted:$status",
                fields = if (reason != null) mapOf("reason" to reason) else emptyMap(),
            )
            refreshDiagnosticsGateLocked(); refreshSyncMarkerLocked(); wasVisual
        }
        if (shouldEndVisual) lifecycleGuard.endVisualCapture(session.requestId)
        DiagnosticsSessionSupport.detachPluginLogTap(session, lock)
        stopSamplersIfIdle(session)
        session.shotCoordinator?.abort(status = status, purgeCapturedFiles = purgeSensitive)
        session.videoCoordinator?.abort(status = status, purgeCapturedFiles = purgeSensitive)
    }

    companion object {
        const val DEFAULT_PRE_ROLL_MS: Long = 100L
        const val DEFAULT_POST_ROLL_MS: Long = 100L
        const val MAX_ROLL_MS: Long = 2_000L
        const val INFLIGHT_AWAIT_TIMEOUT_MS: Long = 15_000L

        fun createForTesting(
            sessionManager: AdbAutomationSessionManager, lifecycleGuard: AutomationLifecycleGuard,
            requestRegistry: AutomationRequestRegistry, uiEngine: UiAutomationEngine,
            diagnosticsCatalog: AutomationDiagnosticsCatalog = object : AutomationDiagnosticsCatalog {
                override fun listSources() = emptyList<DiagnosticsSource>()
            },
            hostStateProvider: AutomationHostStateProvider = EmptyAutomationHostStateProvider,
            frameSamplers: Set<DiagnosticsFrameSourceSampler> = emptySet(),
            zipPackager: StreamingDiagnosticsZipPackager, clock: MonotonicClock,
            pluginDiagnosticLogger: PluginDiagnosticLogger? = null,
            clockSource: DiagnosticsClockSource = DiagnosticsClockSource.SystemDefault,
            videoDependencies: VideoCaptureDependencies = VideoCaptureDependencies.SystemDefault,
            defaultPreRollMs: Long = 0L, defaultPostRollMs: Long = 0L,
            defaultVideoPreRollMs: Long = 0L, defaultVideoPostRollMs: Long = 0L,
            shotUploadTimeoutMs: Long = ShotCaptureCoordinator.DEFAULT_SHOT_UPLOAD_TIMEOUT_MS,
        ): DiagnosticsSessionCoordinator = DiagnosticsSessionCoordinator(
            sessionManager, lifecycleGuard, requestRegistry, uiEngine, diagnosticsCatalog, hostStateProvider,
            frameSamplers, zipPackager, pluginDiagnosticLogger, clock, clockSource, videoDependencies,
            defaultPreRollMs, defaultPostRollMs, defaultVideoPreRollMs, defaultVideoPostRollMs, shotUploadTimeoutMs,
        )
    }
}
