package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureMode
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsShotCheckpoints
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStepEntry
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavigationResult
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsCorrelationContext
import com.amplayer.navidrome.core.source.PluginDiagnosticCorrelationScope
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Executes `act` invocations and pre-/post-roll step logging inside an active diagnostics capture
 * session (`trace` | `shots` | `video`), recording `preRollMs`/`postRollMs` directly into
 * `steps.jsonl`.
 */
internal object DiagnosticsActExecution {

    const val METHOD_ACT: String = "act"
    const val EXTRA_METHOD: String = "method"
    const val EXTRA_ACTION: String = "action"

    fun isActSession(extras: Map<String, String>): Boolean =
        extras[EXTRA_METHOD]?.trim()?.equals(METHOD_ACT, ignoreCase = true) == true ||
            !extras[EXTRA_ACTION]?.trim().isNullOrEmpty()

    suspend fun runPreRoll(
        session: ActiveDiagnosticsSession,
        preRollMs: Long,
        lock: Any,
        sampleNow: (Int) -> Unit,
    ) {
        if (preRollMs <= 0L || synchronized(lock) { session.abortStatus != null }) return
        val tStart = session.clockAnchor.relativeMs()
        sampleNow(-1)
        delay(preRollMs)
        val tEnd = session.clockAnchor.relativeMs()
        synchronized(lock) {
            val route = session.appRouteStart.orEmpty()
            session.steps += DiagnosticsStepEntry(
                step = 0,
                action = "pre_roll",
                from = route,
                to = route,
                tStartMs = tStart,
                tEndMs = tEnd,
                durationMs = (tEnd - tStart).coerceAtLeast(0L),
                ok = true,
                preRollMs = preRollMs,
            )
        }
    }

    suspend fun runPostRoll(
        session: ActiveDiagnosticsSession,
        postRollMs: Long,
        lock: Any,
        sampleNow: (Int) -> Unit,
    ) {
        if (postRollMs <= 0L || synchronized(lock) { session.abortStatus != null }) return
        val tStart = session.clockAnchor.relativeMs()
        sampleNow(-1)
        delay(postRollMs)
        val tEnd = session.clockAnchor.relativeMs()
        synchronized(lock) {
            val nextIndex = (session.steps.maxOfOrNull { it.step } ?: 0) + 1
            val route = session.steps.lastOrNull()?.to ?: session.appRouteStart.orEmpty()
            session.steps += DiagnosticsStepEntry(
                step = nextIndex,
                action = "post_roll",
                from = route,
                to = route,
                tStartMs = tStart,
                tEndMs = tEnd,
                durationMs = (tEnd - tStart).coerceAtLeast(0L),
                ok = true,
                postRollMs = postRollMs,
            )
        }
    }

    suspend fun executeActTarget(
        session: ActiveDiagnosticsSession,
        targetId: String,
        extras: Map<String, String>,
        preRollMs: Long,
        postRollMs: Long,
        lock: Any,
        uiEngine: UiAutomationEngine,
        sampleNow: (Int) -> Unit,
    ): UiNavigationResult {
        val requestId = session.requestId
        val action = extras[EXTRA_ACTION]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            ?: UiNavActions.CLICK
        val beforeVisible = uiEngine.listVisible()
        val fromPage = beforeVisible.page.orEmpty()
        sampleNow(0)
        if (session.captureMode == DiagnosticsCaptureMode.SHOTS) {
            session.shotCoordinator?.requestCheckpoint(
                checkpoint = DiagnosticsShotCheckpoints.START,
                stepIndex = 0,
                layoutRevisionBefore = beforeVisible.revision,
            )
        }
        val tStart = session.clockAnchor.relativeMs()
        sampleNow(1)
        val navContext = DiagnosticsCorrelationContext(requestId) +
            PluginDiagnosticCorrelationScope.asContextElement(requestId)
        val result = withContext(navContext) {
            uiEngine.act(targetId, extras + ("requestId" to requestId) + ("action" to action))
        }
        val tEnd = session.clockAnchor.relativeMs()
        val checkpoint = if (result.ok) DiagnosticsShotCheckpoints.TARGET_STABLE else DiagnosticsShotCheckpoints.FAILURE
        synchronized(lock) {
            session.steps += DiagnosticsStepEntry(
                step = 1,
                action = "act:$action",
                from = result.from ?: fromPage,
                to = result.page ?: fromPage,
                tStartMs = tStart,
                tEndMs = tEnd,
                durationMs = (tEnd - tStart).coerceAtLeast(0L),
                ok = result.ok,
                checkpoint = checkpoint,
                errorCode = result.errorCode,
                preRollMs = preRollMs.takeIf { it > 0L },
                postRollMs = postRollMs.takeIf { it > 0L },
            )
        }
        sampleNow(1)
        if (session.captureMode == DiagnosticsCaptureMode.SHOTS) {
            session.shotCoordinator?.requestCheckpoint(
                checkpoint = checkpoint,
                stepIndex = 1,
                layoutRevisionBefore = result.revision,
            )
            for (cp in DiagnosticsSessionSupport.parseCustomCheckpoints(extras)) {
                session.shotCoordinator?.requestCheckpoint(cp, 1, result.revision)
            }
        }
        if (!result.ok) {
            session.videoCoordinator?.markFailed(result.errorCode ?: "act_failed")
        }
        return result
    }
}
