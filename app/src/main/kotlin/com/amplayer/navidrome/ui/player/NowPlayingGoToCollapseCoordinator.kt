package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.withFrameNanos
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal const val OPAQUE_NOW_PLAYING_EXPAND_THRESHOLD: Float = 0.95f
internal const val GO_TO_UNDERNEATH_FRAME_FALLBACK_MS: Long = 48L

internal enum class GoToCollapseStrategy {
    IMMEDIATE_COMMIT_AND_COLLAPSE,
    COMMIT_UNDERNEATH_WAIT_FRAME_THEN_COLLAPSE,
    COLLAPSE_THEN_FLUSH_ON_SETTLE,
}

internal fun resolveGoToCollapseStrategy(
    commitImmediately: Boolean,
    expandProgress: Float,
): GoToCollapseStrategy = when {
    commitImmediately -> GoToCollapseStrategy.IMMEDIATE_COMMIT_AND_COLLAPSE
    expandProgress.isFinite() && expandProgress >= OPAQUE_NOW_PLAYING_EXPAND_THRESHOLD ->
        GoToCollapseStrategy.COMMIT_UNDERNEATH_WAIT_FRAME_THEN_COLLAPSE
    else -> GoToCollapseStrategy.COLLAPSE_THEN_FLUSH_ON_SETTLE
}

internal fun executeGoToCollapseTransition(
    scope: CoroutineScope,
    gate: GoToTransitionGate,
    targetServerId: ServerId,
    latestActiveServerId: () -> ServerId?,
    expandProgress: () -> Float,
    plan: GoToTransitionPlan,
    prepareDestination: () -> Unit,
    commitDestination: () -> Unit,
    onCollapse: () -> Unit,
    awaitMountedFrame: suspend () -> Unit = {
        withTimeoutOrNull(GO_TO_UNDERNEATH_FRAME_FALLBACK_MS) {
            withFrameNanos { }
        }
    },
    onBeforeAsyncCollapse: () -> Unit = {},
): Job? {
    val token = gate.schedule(
        targetServerId = targetServerId,
        prepare = prepareDestination,
        commit = commitDestination,
    )
    return when (resolveGoToCollapseStrategy(plan.commitImmediately, expandProgress())) {
        GoToCollapseStrategy.IMMEDIATE_COMMIT_AND_COLLAPSE -> {
            gate.commitIfPending(
                token = token,
                activeServerId = targetServerId,
            )
            onCollapse()
            null
        }
        GoToCollapseStrategy.COMMIT_UNDERNEATH_WAIT_FRAME_THEN_COLLAPSE -> {
            onBeforeAsyncCollapse()
            gate.commitIfPending(
                token = token,
                activeServerId = targetServerId,
            )
            scope.launch {
                awaitMountedFrame()
                onCollapse()
            }
        }
        GoToCollapseStrategy.COLLAPSE_THEN_FLUSH_ON_SETTLE -> {
            onBeforeAsyncCollapse()
            onCollapse()
            scope.launch {
                val safetyTimeoutMs = (plan.routePushDelayMs + 480L).coerceIn(680L, 1800L)
                delay(safetyTimeoutMs)
                if (expandProgress() <= 0.02f) {
                    gate.commitIfPending(
                        token = token,
                        activeServerId = latestActiveServerId(),
                    )
                }
            }
        }
    }
}
