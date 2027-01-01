package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureMode
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureStatuses
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockAnchor
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaEncoder
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaRecord
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameRingBuffer
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsLogLine
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsManifest
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsPrepareResponse
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsShotCheckpoints
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStartResponse
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStepEntry
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSummaryAnalyzer
import com.amplayer.navidrome.core.automation.navigation.UiNavStepRecord
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiNavStatuses
import com.amplayer.navidrome.core.automation.navigation.UiNavigationResult
import com.amplayer.navidrome.core.automation.navigation.UiNavigationStepObserver
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.CaptureStatus
import com.amplayer.navidrome.core.automation.protocol.NavigationStatus
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.transport.DebugProviderResponses
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticTapHandle
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.encodeToString

sealed interface DiagnosticsPrepareOutcome {
    data class Ready(val response: DiagnosticsPrepareResponse) : DiagnosticsPrepareOutcome
    data class Unavailable(
        val response: DiagnosticsPrepareResponse,
        val statusCode: Int = DebugProviderResponses.HTTP_CONFLICT,
        val errorCode: String = DiagnosticsErrorCodes.SCREENRECORD_UNAVAILABLE,
    ) : DiagnosticsPrepareOutcome
    data class Denied(
        val statusCode: Int,
        val errorCode: String,
        val message: String,
        val requestId: String? = null,
    ) : DiagnosticsPrepareOutcome
}

sealed interface DiagnosticsStartOutcome {
    data class Completed(val response: DiagnosticsStartResponse) : DiagnosticsStartOutcome
    data class Denied(
        val statusCode: Int,
        val errorCode: String,
        val message: String,
        val requestId: String? = null,
    ) : DiagnosticsStartOutcome
}

sealed interface ArtifactStreamOutcome {
    data object Streamed : ArtifactStreamOutcome
    data class Error(
        val statusCode: Int,
        val errorCode: String,
        val message: String,
        val requestId: String? = null,
    ) : ArtifactStreamOutcome
}

internal enum class DiagnosticsSessionStage { PREPARED, RUNNING, FINALIZED }

internal class ActiveDiagnosticsSession(
    val requestId: String,
    val captureMode: DiagnosticsCaptureMode,
    val targetId: String?,
    val extras: Map<String, String>,
    val clockAnchor: DiagnosticsClockAnchor,
    val startedAtElapsedMs: Long,
    val gateMask: Long,
    val ringBuffer: DiagnosticsFrameRingBuffer,
    val deltaEncoder: DiagnosticsFrameDeltaEncoder,
    val stagingDir: File?,
    val shotCoordinator: ShotCaptureCoordinator?,
    val videoCoordinator: VideoCaptureCoordinator? = null,
    val syncMarkerEnabled: Boolean = false,
    val appRouteStart: String?,
    val requestedSourceIds: Set<String>? = null,
    val activeSamplers: Set<DiagnosticsFrameSourceSampler> = emptySet(),
    val steps: MutableList<DiagnosticsStepEntry> = mutableListOf(),
    val logs: MutableList<DiagnosticsLogLine> = mutableListOf(),
    val frames: MutableList<DiagnosticsFrameDeltaRecord> = mutableListOf(),
    val finalizationDeferred: CompletableDeferred<Unit> = CompletableDeferred(),
    var stage: DiagnosticsSessionStage = DiagnosticsSessionStage.PREPARED,
    var abortStatus: String? = null,
    var visualCaptureRegistered: Boolean = false,
    var pluginLogTapHandle: PluginDiagnosticTapHandle? = null,
    var logSeq: Long = 0L,
    var committedBasePayload: DiagnosticsBundlePayload? = null,
    var sessionDurationMs: Long = 0L,
    var runStartedAtRelativeMs: Long? = null,
    var syncMarkerActivatedRelativeMs: Long? = null,
    var syncMarkerDeactivatedRelativeMs: Long? = null,
    var doneSignaledAtRelativeMs: Long? = null,
)

internal object DiagnosticsSessionSupport {

    private const val MAX_CAPTURED_PLUGIN_LOGS: Int = 2_000

    fun attachPluginLogTap(
        logger: PluginDiagnosticLogger?,
        session: ActiveDiagnosticsSession,
        lock: Any,
    ) {
        if (logger == null) return
        if (session.requestedSourceIds != null &&
            (session.gateMask and DiagnosticsGate.BIT_PLUGIN_SANDBOX) == DiagnosticsGate.BIT_NONE
        ) {
            return
        }
        val handle = logger.registerTap { entry ->
            synchronized(lock) {
                if (session.stage == DiagnosticsSessionStage.FINALIZED || session.abortStatus != null) return@synchronized
                if (session.logs.size >= MAX_CAPTURED_PLUGIN_LOGS) return@synchronized
                val tMs = entry.monotonicNanos
                    ?.let { (it - session.clockAnchor.t0MonoNanos) / DiagnosticsClockAnchor.NANOS_PER_MILLISECOND }
                    ?.coerceAtLeast(0L)
                    ?: session.clockAnchor.relativeMs()
                val fields = buildMap {
                    entry.pluginId?.let { put("pluginId", it) }
                    put("event", entry.event)
                    entry.detail?.takeIf { it.isNotBlank() }?.let { put("detail", it) }
                    entry.seq?.let { put("pluginSeq", it.toString()) }
                    entry.stepId?.let { put("stepId", it) }
                }
                session.logs += DiagnosticsLogLine(
                    seq = session.logSeq++,
                    tMs = tMs,
                    source = entry.pluginId?.let { "plugin.$it" } ?: "plugin.runtime",
                    level = entry.level.name.lowercase(Locale.ROOT),
                    domain = entry.category.name.lowercase(Locale.ROOT),
                    correlationId = entry.requestId ?: session.requestId,
                    message = entry.message,
                    fields = fields,
                )
            }
        }
        synchronized(lock) {
            if (session.stage == DiagnosticsSessionStage.FINALIZED || session.abortStatus != null) {
                handle.close()
            } else {
                session.pluginLogTapHandle = handle
            }
        }
    }

    fun detachPluginLogTap(session: ActiveDiagnosticsSession, lock: Any) {
        val handle = synchronized(lock) {
            val existing = session.pluginLogTapHandle
            session.pluginLogTapHandle = null
            existing
        }
        handle?.close()
    }

    fun checkScopesForMode(
        sessionManager: AdbAutomationSessionManager,
        mode: DiagnosticsCaptureMode,
        requiresNav: Boolean,
        requestId: String?,
        requiresAct: Boolean = false,
    ): DiagnosticsPrepareOutcome.Denied? {
        val session = sessionManager.currentSnapshot()
        if (!session.isActive) {
            return DiagnosticsPrepareOutcome.Denied(
                DebugProviderResponses.HTTP_FORBIDDEN,
                AutomationErrorCodes.SESSION_INACTIVE,
                "ADB automation session is inactive or expired",
                requestId,
            )
        }
        val required = LinkedHashSet<AdbAutomationScope>()
        when (mode) {
            DiagnosticsCaptureMode.OFF -> Unit
            DiagnosticsCaptureMode.TRACE -> required += AdbAutomationScope.DIAGNOSTICS
            DiagnosticsCaptureMode.SHOTS -> required += AdbAutomationScope.SCREENSHOTS
            DiagnosticsCaptureMode.VIDEO -> required += AdbAutomationScope.SCREENRECORD
        }
        if (requiresAct) required += AdbAutomationScope.UI_ACT else if (requiresNav) required += AdbAutomationScope.UI_READ_NAV
        val missing = required - session.grantedScopes
        if (missing.isNotEmpty()) {
            return DiagnosticsPrepareOutcome.Denied(
                DebugProviderResponses.HTTP_FORBIDDEN,
                AutomationErrorCodes.SCOPE_DENIED,
                "Missing required scope(s): ${missing.joinToString(",") { it.wireName }}",
                requestId,
            )
        }
        return null
    }

    fun checkLifecycleReadiness(
        lifecycleGuard: AutomationLifecycleGuard,
        mode: DiagnosticsCaptureMode,
        requestId: String?,
    ): DiagnosticsPrepareOutcome.Denied? {
        val decision = if (mode == DiagnosticsCaptureMode.SHOTS || mode == DiagnosticsCaptureMode.VIDEO) {
            lifecycleGuard.canStartVisualCapture()
        } else {
            lifecycleGuard.canStartNavigation()
        }
        if (decision.allowed) return null
        val reason = decision.reason.orEmpty()
        val errorCode = when {
            reason.startsWith(AutomationLifecycleGuard.REASON_SENSITIVE_SCREEN_PREFIX) ->
                DiagnosticsErrorCodes.SENSITIVE_SCREEN_ACTIVE
            reason == AutomationLifecycleGuard.REASON_DEVICE_LOCKED ||
                reason == AutomationLifecycleGuard.REASON_SCREEN_NON_INTERACTIVE -> AutomationErrorCodes.DEVICE_LOCKED
            else -> AutomationErrorCodes.APP_NOT_IN_FOREGROUND
        }
        return DiagnosticsPrepareOutcome.Denied(
            DebugProviderResponses.HTTP_CONFLICT,
            errorCode,
            "Diagnostics capture blocked by lifecycle state: $reason",
            requestId,
        )
    }

    fun mapAbortReasonToStatus(reason: String?): String {
        val raw = reason.orEmpty()
        return when {
            raw.startsWith(AutomationLifecycleGuard.REASON_SENSITIVE_SCREEN_PREFIX) ->
                DiagnosticsCaptureStatuses.ABORTED_SENSITIVE
            raw == AutomationLifecycleGuard.REASON_DEVICE_LOCKED ||
                raw == AutomationLifecycleGuard.REASON_SCREEN_NON_INTERACTIVE ->
                DiagnosticsCaptureStatuses.ABORTED_LOCKED
            else -> DiagnosticsCaptureStatuses.ABORTED_BACKGROUND
        }
    }

    fun mapRegistryCaptureStatus(captureStatus: String): CaptureStatus = when (captureStatus) {
        DiagnosticsCaptureStatuses.COMPLETE, DiagnosticsCaptureStatuses.PARTIAL -> CaptureStatus.CAPTURED
        DiagnosticsCaptureStatuses.ABORTED_SENSITIVE -> CaptureStatus.BLOCKED_SENSITIVE
        DiagnosticsCaptureStatuses.FAILED -> CaptureStatus.FAILED
        else -> CaptureStatus.INTERRUPTED
    }

    fun parseCustomCheckpoints(extras: Map<String, String>): List<String> =
        extras["checkpoints"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    suspend fun tapDiagnosticsSources(
        sessionManager: AdbAutomationSessionManager,
        diagnosticsCatalog: AutomationDiagnosticsCatalog,
        session: ActiveDiagnosticsSession,
        lock: Any,
        stageLabel: String,
    ) {
        if (!sessionManager.hasScope(AdbAutomationScope.DIAGNOSTICS)) return
        for (source in diagnosticsCatalog.listSources()) {
            if (session.requestedSourceIds != null && source.descriptor.id !in session.requestedSourceIds) continue
            if (!source.isActive()) continue
            val snapshot = runSuspendCatching {
                source.collectSnapshotJson(correlationId = session.requestId)
            }.getOrElse { err -> """{"error":"${err.message ?: "collect_failed"}"}""" }
            val parsedSnapshot = runSuspendCatching { AutomationJson.parseToJsonElement(snapshot) }.getOrNull()
            synchronized(lock) {
                session.logs += DiagnosticsLogLine(
                    seq = session.logSeq++,
                    tMs = session.clockAnchor.relativeMs(),
                    source = source.descriptor.id,
                    domain = source.descriptor.domain,
                    correlationId = session.requestId,
                    message = "snapshot:$stageLabel",
                    fields = if (parsedSnapshot == null) mapOf("rawSnapshot" to snapshot) else emptyMap(),
                    snapshot = parsedSnapshot,
                )
            }
        }
    }

    fun createStepObserver(
        session: ActiveDiagnosticsSession,
        extras: Map<String, String>,
        lock: Any,
        sampleNow: (stepIndex: Int) -> Unit,
    ): UiNavigationStepObserver {
        val stepStartMs = LinkedHashMap<Int, Long>()
        val issuedCheckpoints = LinkedHashSet<String>()
        val stickyState = extras["stickyState"]?.trim()?.lowercase(Locale.ROOT)
        val customCheckpoints = parseCustomCheckpoints(extras)
        suspend fun requestShotOnce(checkpoint: String, stepIndex: Int?, revision: Long) {
            if (session.captureMode != DiagnosticsCaptureMode.SHOTS) return
            if (issuedCheckpoints.add(checkpoint)) {
                session.shotCoordinator?.requestCheckpoint(checkpoint, stepIndex, revision)
            }
        }
        return object : UiNavigationStepObserver {
            override suspend fun onBeforeNavigation(requestId: String, targetId: String, snapshot: UiHostSnapshot) {
                sampleNow(0)
                requestShotOnce(DiagnosticsShotCheckpoints.START, stepIndex = 0, revision = snapshot.revision)
                if (stickyState == "before") {
                    requestShotOnce(DiagnosticsShotCheckpoints.STICKY_BEFORE, stepIndex = 0, revision = snapshot.revision)
                }
            }

            override suspend fun onStepStarted(requestId: String, step: UiNavStepSpec, snapshot: UiHostSnapshot) {
                stepStartMs[step.step] = session.clockAnchor.relativeMs()
                sampleNow(step.step)
            }

            override suspend fun onStepCompleted(
                requestId: String,
                step: UiNavStepSpec,
                record: UiNavStepRecord,
                settled: Boolean,
                snapshot: UiHostSnapshot,
            ) {
                val tEnd = session.clockAnchor.relativeMs()
                val tStart = stepStartMs[step.step] ?: (tEnd - record.durationMs).coerceAtLeast(0L)
                val checkpoint = when {
                    step.from != record.to && settled -> DiagnosticsShotCheckpoints.PAGE_STABLE
                    step.action.contains("sticky", ignoreCase = true) -> DiagnosticsShotCheckpoints.STICKY_AFTER
                    else -> null
                }
                synchronized(lock) {
                    session.steps += DiagnosticsStepEntry(
                        step = record.step, action = record.action, from = record.from, to = record.to,
                        tStartMs = tStart, tEndMs = tEnd, durationMs = record.durationMs,
                        ok = true, checkpoint = checkpoint,
                    )
                }
                sampleNow(record.step)
                if (session.captureMode == DiagnosticsCaptureMode.SHOTS && checkpoint != null) {
                    issuedCheckpoints += checkpoint
                    session.shotCoordinator?.requestCheckpoint(checkpoint, record.step, snapshot.revision)
                }
            }

            override suspend fun onStepFailed(
                requestId: String,
                step: UiNavStepSpec,
                errorCode: String?,
                snapshot: UiHostSnapshot,
            ) {
                val tEnd = session.clockAnchor.relativeMs()
                val tStart = stepStartMs[step.step] ?: tEnd
                synchronized(lock) {
                    session.steps += DiagnosticsStepEntry(
                        step = step.step, action = step.action, from = step.from, to = step.to,
                        tStartMs = tStart, tEndMs = tEnd, durationMs = (tEnd - tStart).coerceAtLeast(0L),
                        ok = false, checkpoint = DiagnosticsShotCheckpoints.FAILURE, errorCode = errorCode,
                    )
                }
                requestShotOnce(DiagnosticsShotCheckpoints.FAILURE, step.step, snapshot.revision)
            }

            override suspend fun onNavigationTargetStable(
                requestId: String,
                targetId: String,
                snapshot: UiHostSnapshot,
                extras: Map<String, String>,
            ) {
                sampleNow(-1)
                if (stickyState == "after") {
                    requestShotOnce(DiagnosticsShotCheckpoints.STICKY_AFTER, stepIndex = null, revision = snapshot.revision)
                }
                requestShotOnce(DiagnosticsShotCheckpoints.TARGET_STABLE, stepIndex = null, revision = snapshot.revision)
                for (cp in customCheckpoints) {
                    requestShotOnce(cp, stepIndex = null, revision = snapshot.revision)
                }
            }
        }
    }

    fun finalizeAndCommitBundle(
        session: ActiveDiagnosticsSession,
        targetId: String?,
        navResult: UiNavigationResult?,
        lock: Any,
        clock: MonotonicClock,
        hostStateProvider: AutomationHostStateProvider,
        zipPackager: StreamingDiagnosticsZipPackager,
        requestRegistry: AutomationRequestRegistry,
    ): DiagnosticsStartOutcome {
        val requestId = session.requestId
        val finishedAt = clock.elapsedRealtimeMillis()
        val durationMs = (finishedAt - session.startedAtElapsedMs).coerceAtLeast(0L)
        val navStatus = navResult?.navigationStatus ?: UiNavStatuses.IDLE
        val captureStatus = synchronized(lock) { session.abortStatus }
            ?: session.shotCoordinator?.currentCaptureStatus()
            ?: session.videoCoordinator?.currentCaptureStatus()
            ?: DiagnosticsCaptureStatuses.COMPLETE
        val videoRedactedDropped = session.videoCoordinator?.isRedactedDropped() == true
        val storedShots = session.shotCoordinator?.snapshotStoredShots().orEmpty()
        val storedVideo = if (videoRedactedDropped) null else session.videoCoordinator?.snapshotStoredVideo()
        val stepsSnapshot = synchronized(lock) { session.steps.toList() }
        val framesSnapshot = synchronized(lock) { session.frames.toList() }
        val logsSnapshot = synchronized(lock) { session.logs.toList() }

        val summary = DiagnosticsSummaryAnalyzer.analyze(
            requestId = requestId,
            captureMode = session.captureMode,
            navigationStatus = navStatus,
            captureStatus = captureStatus,
            durationMs = durationMs,
            steps = stepsSnapshot,
            frames = framesSnapshot,
            droppedFrames = session.ringBuffer.totalDroppedFrames(),
            metricsCallbacksDropped = session.ringBuffer.metricsCallbacksDroppedCount(),
            shotCount = storedShots.size,
            shotWaitWindows = session.shotCoordinator?.snapshotWaitWindows().orEmpty(),
            runStartedAtRelativeMs = synchronized(lock) { session.runStartedAtRelativeMs },
        )
        val manifest = DiagnosticsManifest(
            requestId = requestId,
            captureMode = session.captureMode,
            targetId = targetId,
            navigationStatus = navStatus,
            captureStatus = captureStatus,
            startedAtElapsedMs = session.startedAtElapsedMs,
            finishedAtElapsedMs = finishedAt,
            durationMs = durationMs,
            clockAnchor = session.clockAnchor.finish(),
            appRouteStart = session.appRouteStart,
            appRouteEnd = hostStateProvider.currentHostState().currentRoute,
            activeGateMaskDuringRun = session.gateMask,
            stepCount = stepsSnapshot.size,
            frameCount = summary.frameCount,
            droppedFrames = summary.droppedFrames,
            metricsCallbacksDropped = summary.metricsCallbacksDropped,
            logCount = logsSnapshot.size,
            shotCount = storedShots.size,
            hasVideo = storedVideo != null,
            videoFile = storedVideo?.fileName,
            videoIndexFile = if (storedVideo?.videoIndexJsonl != null) StreamingDiagnosticsZipPackager.FILE_VIDEO_INDEX_JSONL else null,
            videoRedactedDropped = videoRedactedDropped,
            errorCode = navResult?.errorCode,
            message = navResult?.message,
        )

        val basePayload = DiagnosticsBundlePayload(
            requestId, manifest, stepsSnapshot, framesSnapshot, logsSnapshot, summary, storedShots, storedVideo,
        )
        synchronized(lock) {
            session.committedBasePayload = basePayload
            session.sessionDurationMs = durationMs
        }
        val commitResult = runSuspendCatching { zipPackager.commitBundle(basePayload) }
        val keepStagingForRecording = session.captureMode == DiagnosticsCaptureMode.VIDEO &&
            !videoRedactedDropped && storedVideo == null
        if (!keepStagingForRecording) {
            session.stagingDir?.let(zipPackager::cleanupTempSessionDir)
        }
        session.finalizationDeferred.complete(Unit)

        val artifactReady = commitResult.isSuccess
        val overallOk = (navResult?.ok ?: true) && artifactReady && !captureStatus.startsWith("aborted_")
        val response = DiagnosticsStartResponse(
            ok = overallOk,
            requestId = requestId,
            captureMode = session.captureMode,
            targetId = targetId,
            navigationStatus = navStatus,
            captureStatus = if (artifactReady) captureStatus else DiagnosticsCaptureStatuses.FAILED,
            artifactReady = artifactReady,
            artifactUri = "/v1/artifacts/$requestId",
            navigationResult = navResult?.copy(captureStatus = captureStatus),
            summary = summary,
            errorCode = navResult?.errorCode ?: if (artifactReady) null else AutomationErrorCodes.EXECUTION_FAILED,
            message = navResult?.message ?: commitResult.exceptionOrNull()?.message,
        )
        if (targetId == null) {
            requestRegistry.completeSuccess(
                requestId = requestId,
                resultJson = AutomationJson.encodeToString(response),
                navigationStatus = NavigationStatus.IDLE,
                captureStatus = mapRegistryCaptureStatus(captureStatus),
            )
        }
        return DiagnosticsStartOutcome.Completed(response)
    }
}
