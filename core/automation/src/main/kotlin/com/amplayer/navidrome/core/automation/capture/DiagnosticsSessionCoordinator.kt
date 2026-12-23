package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureMode
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureStatuses
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockAnchor
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockSource
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaEncoder
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameRingBuffer
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsLogLine
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsPrepareResponse
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsShotCheckpoints
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavigationResult
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.CaptureStatus
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationInterruptCategory
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleEvent
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.session.SelfElevationGuard
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.EmptyAutomationHostStateProvider
import com.amplayer.navidrome.core.automation.transport.AdbCallerGuard
import com.amplayer.navidrome.core.automation.transport.DebugProviderResponses
import com.amplayer.navidrome.core.automation.transport.RequestIdValidationResult
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsCorrelationContext
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.source.PluginDiagnosticCorrelationScope
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.Optional
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Orchestrates `off` / `trace` / `shots` diagnostics capture sessions alongside [UiAutomationEngine],
 * gating [DiagnosticsGate] strictly while active, handling lifecycle aborts without mixing capture
 * and navigation statuses, and committing streaming ZIP bundles into [StreamingDiagnosticsZipPackager].
 */
@Singleton
class DiagnosticsSessionCoordinator private constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val lifecycleGuard: AutomationLifecycleGuard,
    private val requestRegistry: AutomationRequestRegistry,
    private val uiEngine: UiAutomationEngine,
    private val diagnosticsCatalog: AutomationDiagnosticsCatalog,
    private val hostStateProvider: AutomationHostStateProvider,
    private val frameSamplers: Set<DiagnosticsFrameSourceSampler>,
    private val zipPackager: StreamingDiagnosticsZipPackager,
    private val pluginDiagnosticLogger: PluginDiagnosticLogger?,
    private val clock: MonotonicClock,
    private val clockSource: DiagnosticsClockSource,
    private val defaultPreRollMs: Long,
    private val defaultPostRollMs: Long,
    private val shotUploadTimeoutMs: Long,
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager,
        lifecycleGuard: AutomationLifecycleGuard,
        requestRegistry: AutomationRequestRegistry,
        uiEngine: UiAutomationEngine,
        diagnosticsCatalog: AutomationDiagnosticsCatalog,
        optionalHostStateProvider: Optional<AutomationHostStateProvider>,
        frameSamplers: Set<@JvmSuppressWildcards DiagnosticsFrameSourceSampler>,
        zipPackager: StreamingDiagnosticsZipPackager,
        optionalPluginDiagnosticLogger: Optional<PluginDiagnosticLogger>,
        clock: MonotonicClock,
    ) : this(
        sessionManager, lifecycleGuard, requestRegistry, uiEngine, diagnosticsCatalog,
        optionalHostStateProvider.orElse(EmptyAutomationHostStateProvider),
        frameSamplers, zipPackager, optionalPluginDiagnosticLogger.orElse(null), clock, DiagnosticsClockSource.SystemDefault,
        DEFAULT_PRE_ROLL_MS, DEFAULT_POST_ROLL_MS, ShotCaptureCoordinator.DEFAULT_SHOT_UPLOAD_TIMEOUT_MS,
    )

    private val lock = Any()
    private val sessions = LinkedHashMap<String, ActiveDiagnosticsSession>()
    private val requestSeq = AtomicLong(0L)

    init {
        lifecycleGuard.addListener(::onLifecycleEvent)
    }

    suspend fun prepare(
        targetId: String?,
        extras: Map<String, String> = emptyMap(),
    ): DiagnosticsPrepareOutcome {
        val cleanTarget = targetId?.trim()?.takeIf { it.isNotEmpty() }
            ?: extras["target"]?.trim()?.takeIf { it.isNotEmpty() }
        val mode = resolveCaptureMode(extras, defaultWhenUnspecified = DiagnosticsCaptureMode.TRACE)
            ?: return deniedPrepare(
                DebugProviderResponses.HTTP_BAD_REQUEST, DiagnosticsErrorCodes.INVALID_CAPTURE_MODE,
                "Unsupported capture mode '${extras["capture"].orEmpty()}'",
            )
        if (mode == DiagnosticsCaptureMode.OFF) {
            return deniedPrepare(
                DebugProviderResponses.HTTP_BAD_REQUEST, DiagnosticsErrorCodes.INVALID_CAPTURE_MODE,
                "prepare requires capture mode trace or shots",
            )
        }
        val callerId = extras["requestId"]?.trim()?.takeIf { it.isNotEmpty() }
        if (callerId != null) {
            val idCheck = AdbCallerGuard.validateRequestId(callerId)
            if (idCheck is RequestIdValidationResult.Invalid) {
                return deniedPrepare(DebugProviderResponses.HTTP_BAD_REQUEST, idCheck.errorCode, idCheck.reason)
            }
        }
        if (cleanTarget != null) {
            val readCheck = SelfElevationGuard.checkReadTarget(cleanTarget)
            if (!readCheck.allowed) {
                return deniedPrepare(
                    DebugProviderResponses.HTTP_FORBIDDEN,
                    readCheck.errorCode ?: AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
                    readCheck.reason ?: "Target read is forbidden", callerId,
                )
            }
        }

        DiagnosticsSessionSupport.checkScopesForMode(sessionManager, mode, cleanTarget != null, callerId)
            ?.let { return it }
        if (mode == DiagnosticsCaptureMode.VIDEO) {
            return deniedPrepare(
                DebugProviderResponses.HTTP_NOT_IMPLEMENTED, AutomationErrorCodes.NOT_IMPLEMENTED,
                "Video capture mode is not yet enabled", callerId,
            )
        }
        DiagnosticsSessionSupport.checkLifecycleReadiness(lifecycleGuard, mode, callerId)?.let { return it }
        if (!zipPackager.hasSufficientStorage()) {
            return deniedPrepare(
                DebugProviderResponses.HTTP_CONFLICT, DiagnosticsErrorCodes.INSUFFICIENT_STORAGE,
                "Insufficient storage for diagnostics artifacts", callerId,
            )
        }

        val requestId = callerId ?: "diag-${requestSeq.incrementAndGet()}"
        synchronized(lock) {
            if (requestId in sessions || requestRegistry.getSummary(requestId) != null) {
                return deniedPrepare(
                    DebugProviderResponses.HTTP_CONFLICT, AutomationErrorCodes.REQUEST_CONFLICT,
                    "Duplicate requestId '$requestId'", requestId,
                )
            }
        }

        val clockAnchor = DiagnosticsClockAnchor.capture(clockSource)
        val stagingDir = if (mode == DiagnosticsCaptureMode.SHOTS) zipPackager.createTempSessionDir(requestId) else null
        val shotCoordinator = if (mode == DiagnosticsCaptureMode.SHOTS && stagingDir != null) {
            ShotCaptureCoordinator(requestId, stagingDir, clockAnchor, shotUploadTimeoutMs)
        } else {
            null
        }
        val session = ActiveDiagnosticsSession(
            requestId = requestId, captureMode = mode, targetId = cleanTarget, extras = extras,
            clockAnchor = clockAnchor, startedAtElapsedMs = clock.elapsedRealtimeMillis(),
            gateMask = computeGateMask(mode), ringBuffer = DiagnosticsFrameRingBuffer(),
            deltaEncoder = DiagnosticsFrameDeltaEncoder(clockAnchor.t0MonoNanos),
            stagingDir = stagingDir, shotCoordinator = shotCoordinator,
            appRouteStart = hostStateProvider.currentHostState().currentRoute,
        )

        if (mode == DiagnosticsCaptureMode.SHOTS) {
            val visualDecision = lifecycleGuard.beginVisualCapture(requestId)
            if (!visualDecision.allowed) {
                stagingDir?.let(zipPackager::cleanupTempSessionDir)
                return deniedPrepare(
                    DebugProviderResponses.HTTP_CONFLICT,
                    DiagnosticsErrorCodes.SENSITIVE_SCREEN_ACTIVE,
                    "Visual capture blocked: ${visualDecision.reason.orEmpty()}", requestId,
                )
            }
            session.visualCaptureRegistered = true
        }

        synchronized(lock) {
            sessions[requestId] = session
            refreshDiagnosticsGateLocked()
        }
        for (sampler in frameSamplers) sampler.start(session.ringBuffer)
        DiagnosticsSessionSupport.attachPluginLogTap(pluginDiagnosticLogger, session, lock)
        DiagnosticsSessionSupport.tapDiagnosticsSources(sessionManager, diagnosticsCatalog, session, lock, "prepare")

        return DiagnosticsPrepareOutcome.Ready(
            DiagnosticsPrepareResponse(
                requestId = requestId, captureMode = mode, targetId = cleanTarget, ready = true,
                captureStatus = DiagnosticsCaptureStatuses.PREPARED,
                artifactUri = "/v1/artifacts/$requestId", readyUri = "/v1/ready/$requestId",
                nextShotUri = if (mode == DiagnosticsCaptureMode.SHOTS) "/v1/next-shot/$requestId" else null,
                uploadShotUriPrefix = if (mode == DiagnosticsCaptureMode.SHOTS) "/v1/shots/$requestId/" else null,
            ),
        )
    }

    fun checkReadyLine(requestId: String): String {
        val session = synchronized(lock) { sessions[requestId] } ?: return "not_ready:unknown_request\n"
        val abort = synchronized(lock) { session.abortStatus }
        if (abort != null) return "not_ready:$abort\n"
        val guardDecision = if (session.captureMode == DiagnosticsCaptureMode.SHOTS) {
            lifecycleGuard.canStartVisualCapture()
        } else {
            lifecycleGuard.canStartNavigation()
        }
        return if (guardDecision.allowed) "ready\n" else "not_ready:${guardDecision.reason ?: "lifecycle_blocked"}\n"
    }

    suspend fun start(
        requestId: String,
        targetIdOverride: String? = null,
        extrasOverride: Map<String, String> = emptyMap(),
    ): DiagnosticsStartOutcome {
        val session = synchronized(lock) {
            val found = sessions[requestId] ?: return DiagnosticsStartOutcome.Denied(
                DebugProviderResponses.HTTP_NOT_FOUND, DiagnosticsErrorCodes.SESSION_NOT_FOUND,
                "No prepared diagnostics session found for '$requestId'", requestId,
            )
            if (found.stage != DiagnosticsSessionStage.PREPARED) {
                return DiagnosticsStartOutcome.Denied(
                    DebugProviderResponses.HTTP_CONFLICT, DiagnosticsErrorCodes.SESSION_ALREADY_STARTED,
                    "Diagnostics session '$requestId' has already started", requestId,
                )
            }
            found.stage = DiagnosticsSessionStage.RUNNING
            found
        }
        val effectiveTarget = targetIdOverride?.trim()?.takeIf { it.isNotEmpty() } ?: session.targetId
        return executeActiveSession(session, effectiveTarget, session.extras + extrasOverride)
    }

    suspend fun runOneShotGoto(targetId: String, extras: Map<String, String>): DiagnosticsStartOutcome =
        when (val prepared = prepare(targetId, extras)) {
            is DiagnosticsPrepareOutcome.Denied -> DiagnosticsStartOutcome.Denied(
                prepared.statusCode, prepared.errorCode, prepared.message, prepared.requestId,
            )
            is DiagnosticsPrepareOutcome.Ready -> start(prepared.response.requestId, targetId, extras)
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

    suspend fun streamArtifactsZip(requestId: String, outputStream: OutputStream): ArtifactStreamOutcome {
        val activeSession = synchronized(lock) { sessions[requestId] }
        if (activeSession != null && !activeSession.finalizationDeferred.isCompleted) {
            activeSession.shotCoordinator?.awaitInFlightUploads(INFLIGHT_AWAIT_TIMEOUT_MS)
            val finalized = withTimeoutOrNull(INFLIGHT_AWAIT_TIMEOUT_MS) { activeSession.finalizationDeferred.await(); true }
            if (finalized == null) {
                return ArtifactStreamOutcome.Error(
                    DebugProviderResponses.HTTP_ACCEPTED, DiagnosticsErrorCodes.ARTIFACT_NOT_READY,
                    "Diagnostics bundle '$requestId' is still finalizing", requestId,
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
    ): DiagnosticsCaptureMode? {
        val rawCapture = extras["capture"]?.trim()?.takeIf { it.isNotEmpty() }
        if (rawCapture != null) return DiagnosticsCaptureMode.fromWireName(rawCapture)
        val diagnose = extras["diagnose"]?.trim()?.lowercase(Locale.ROOT)
        return if (diagnose == "true" || diagnose == "1") DiagnosticsCaptureMode.TRACE else defaultWhenUnspecified
    }

    private suspend fun executeActiveSession(
        session: ActiveDiagnosticsSession,
        targetId: String?,
        extras: Map<String, String>,
    ): DiagnosticsStartOutcome {
        val requestId = session.requestId
        val preRollMs = extras["preRollMs"]?.trim()?.toLongOrNull()?.coerceIn(0L, MAX_ROLL_MS) ?: defaultPreRollMs
        val postRollMs = extras["postRollMs"]?.trim()?.toLongOrNull()?.coerceIn(0L, MAX_ROLL_MS) ?: defaultPostRollMs
        var navResult: UiNavigationResult? = null

        try {
            if (session.captureMode == DiagnosticsCaptureMode.SHOTS && !session.visualCaptureRegistered) {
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

            if (preRollMs > 0L && synchronized(lock) { session.abortStatus == null }) {
                sampleAllSamplersNow(session, -1)
                delay(preRollMs)
            }

            if (targetId != null) {
                val observer = DiagnosticsSessionSupport.createStepObserver(session, extras, lock) { stepIdx ->
                    sampleAllSamplersNow(session, stepIdx)
                }
                val navContext = DiagnosticsCorrelationContext(requestId) +
                    PluginDiagnosticCorrelationScope.asContextElement(requestId)
                navResult = withContext(navContext) {
                    uiEngine.goto(targetId, extras + ("requestId" to requestId), observer)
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

            if (postRollMs > 0L && synchronized(lock) { session.abortStatus == null }) {
                sampleAllSamplersNow(session, -1)
                delay(postRollMs)
            }
            session.shotCoordinator?.awaitInFlightUploads(INFLIGHT_AWAIT_TIMEOUT_MS)
            session.shotCoordinator?.finish()
            DiagnosticsSessionSupport.tapDiagnosticsSources(sessionManager, diagnosticsCatalog, session, lock, "finish")
        } finally {
            DiagnosticsSessionSupport.detachPluginLogTap(session, lock)
            stopSamplersIfIdle(session)
            session.shotCoordinator?.finish()
            val endVisual = synchronized(lock) {
                val active = session.visualCaptureRegistered
                session.visualCaptureRegistered = false
                active
            }
            if (endVisual) lifecycleGuard.endVisualCapture(requestId)
            synchronized(lock) {
                session.ringBuffer.drainAll(session.deltaEncoder) { rec -> session.frames += rec }
                session.stage = DiagnosticsSessionStage.FINALIZED
                refreshDiagnosticsGateLocked()
            }
        }

        return DiagnosticsSessionSupport.finalizeAndCommitBundle(
            session, targetId, navResult, lock, clock, hostStateProvider, zipPackager, requestRegistry,
        )
    }

    private fun computeGateMask(mode: DiagnosticsCaptureMode): Long {
        var mask = DiagnosticsGate.BIT_UI_STATE or DiagnosticsGate.BIT_NAVIGATION or
            DiagnosticsGate.BIT_RENDER_METRICS or DiagnosticsGate.BIT_AUTOMATION_IPC
        if (mode == DiagnosticsCaptureMode.SHOTS || mode == DiagnosticsCaptureMode.VIDEO) {
            mask = mask or DiagnosticsGate.BIT_VISUAL_CAPTURE
        }
        for (sampler in frameSamplers) mask = mask or sampler.requiredGateBits
        if (sessionManager.hasScope(AdbAutomationScope.DIAGNOSTICS)) {
            for (source in diagnosticsCatalog.listSources()) mask = mask or source.descriptor.gateBit
        }
        return mask
    }

    private fun refreshDiagnosticsGateLocked() {
        var combined = DiagnosticsGate.BIT_NONE
        for (s in sessions.values) {
            if (s.stage != DiagnosticsSessionStage.FINALIZED && s.abortStatus == null) {
                combined = combined or s.gateMask
            }
        }
        if (combined == DiagnosticsGate.BIT_NONE) DiagnosticsGate.reset() else DiagnosticsGate.setMask(combined)
    }

    private fun stopSamplersIfIdle(endingSession: ActiveDiagnosticsSession) {
        val otherActive = synchronized(lock) {
            sessions.values.any { it !== endingSession && it.stage != DiagnosticsSessionStage.FINALIZED && it.abortStatus == null }
        }
        if (!otherActive) {
            for (sampler in frameSamplers) sampler.stop()
        }
    }

    private fun sampleAllSamplersNow(session: ActiveDiagnosticsSession, stepIndex: Int) {
        val nowMono = clockSource.monoNanos()
        for (sampler in frameSamplers) sampler.sampleNow(session.ringBuffer, nowMono, stepIndex)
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
                s.stage != DiagnosticsSessionStage.FINALIZED &&
                    (event.affectedRequestIds.isEmpty() || s.requestId in event.affectedRequestIds)
            }
        }
        for (session in targets) abortSession(session, status, purgeSensitive, event.reason)
    }

    private fun abortSession(session: ActiveDiagnosticsSession, status: String, purgeSensitive: Boolean, reason: String?) {
        val shouldEndVisual = synchronized(lock) {
            if (session.abortStatus == null) session.abortStatus = status
            val wasVisual = session.visualCaptureRegistered
            session.visualCaptureRegistered = false
            session.logs += DiagnosticsLogLine(
                seq = session.logSeq++, tMs = session.clockAnchor.relativeMs(),
                source = "diagnostics.lifecycle", level = "warn", correlationId = session.requestId,
                message = "capture_aborted:$status",
                fields = if (reason != null) mapOf("reason" to reason) else emptyMap(),
            )
            refreshDiagnosticsGateLocked()
            wasVisual
        }
        if (shouldEndVisual) lifecycleGuard.endVisualCapture(session.requestId)
        DiagnosticsSessionSupport.detachPluginLogTap(session, lock)
        stopSamplersIfIdle(session)
        session.shotCoordinator?.abort(status = status, purgeCapturedFiles = purgeSensitive)
    }

    private fun deniedPrepare(statusCode: Int, errorCode: String, message: String, requestId: String? = null) =
        DiagnosticsPrepareOutcome.Denied(statusCode, errorCode, message, requestId)

    companion object {
        const val DEFAULT_PRE_ROLL_MS: Long = 100L
        const val DEFAULT_POST_ROLL_MS: Long = 100L
        const val MAX_ROLL_MS: Long = 2_000L
        const val INFLIGHT_AWAIT_TIMEOUT_MS: Long = 15_000L

        fun createForTesting(
            sessionManager: AdbAutomationSessionManager,
            lifecycleGuard: AutomationLifecycleGuard,
            requestRegistry: AutomationRequestRegistry,
            uiEngine: UiAutomationEngine,
            diagnosticsCatalog: AutomationDiagnosticsCatalog = object : AutomationDiagnosticsCatalog {
                override fun listSources() = emptyList<DiagnosticsSource>()
            },
            hostStateProvider: AutomationHostStateProvider = EmptyAutomationHostStateProvider,
            frameSamplers: Set<DiagnosticsFrameSourceSampler> = emptySet(),
            zipPackager: StreamingDiagnosticsZipPackager,
            clock: MonotonicClock,
            pluginDiagnosticLogger: PluginDiagnosticLogger? = null,
            clockSource: DiagnosticsClockSource = DiagnosticsClockSource.SystemDefault,
            defaultPreRollMs: Long = 0L,
            defaultPostRollMs: Long = 0L,
            shotUploadTimeoutMs: Long = ShotCaptureCoordinator.DEFAULT_SHOT_UPLOAD_TIMEOUT_MS,
        ): DiagnosticsSessionCoordinator = DiagnosticsSessionCoordinator(
            sessionManager, lifecycleGuard, requestRegistry, uiEngine, diagnosticsCatalog, hostStateProvider,
            frameSamplers, zipPackager, pluginDiagnosticLogger, clock, clockSource,
            defaultPreRollMs, defaultPostRollMs, shotUploadTimeoutMs,
        )
    }
}
