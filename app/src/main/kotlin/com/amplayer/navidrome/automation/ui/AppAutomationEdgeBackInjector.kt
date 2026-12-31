package com.amplayer.navidrome.automation.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.window.BackEvent
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.withFrameNanos
import com.amplayer.navidrome.automation.AppAutomationLifecycleObserver
import com.amplayer.navidrome.core.automation.navigation.UiExecutionMode
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal enum class EdgeBackEdge(val wireName: String, val swipeEdge: Int) {
    LEFT("left", BackEventCompat.EDGE_LEFT),
    RIGHT("right", BackEventCompat.EDGE_RIGHT),
    ;

    companion object {
        fun fromWireName(raw: String?): EdgeBackEdge? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "", "left" -> LEFT
            "right" -> RIGHT
            else -> null
        }
    }
}

internal enum class EdgeBackReleaseMode(val wireName: String) {
    COMMIT("commit"),
    CANCEL("cancel"),
    ;

    companion object {
        fun fromWireName(raw: String?): EdgeBackReleaseMode? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "", "commit" -> COMMIT
            "cancel" -> CANCEL
            else -> null
        }
    }
}

internal data class EdgeBackGestureSpec(
    val edge: EdgeBackEdge = EdgeBackEdge.LEFT,
    val startYFrac: Float = DEFAULT_START_Y_FRAC,
    val peakProgress: Float = DEFAULT_PEAK_PROGRESS,
    val durationMs: Long = DragGestureSpec.DEFAULT_DURATION_MS,
    val holdMs: Long = DragGestureSpec.DEFAULT_HOLD_MS,
    val releaseMode: EdgeBackReleaseMode = EdgeBackReleaseMode.COMMIT,
    val delayBeforeMs: Long = 0L,
    val settle: Boolean = true,
) {
    companion object {
        const val DEFAULT_START_Y_FRAC: Float = 0.5f
        const val DEFAULT_PEAK_PROGRESS: Float = 0.45f
    }
}

internal sealed interface EdgeBackParseResult {
    data class Valid(val spec: EdgeBackGestureSpec) : EdgeBackParseResult
    data class Invalid(val errorCode: String, val message: String) : EdgeBackParseResult
}

internal interface SyntheticEdgeBackDispatcher {
    fun dispatchStarted(touchX: Float, touchY: Float, progress: Float, swipeEdge: Int): Boolean
    fun dispatchProgressed(touchX: Float, touchY: Float, progress: Float, swipeEdge: Int): Boolean
    fun dispatchCommit(): Boolean
    fun dispatchCancelled(): Boolean
}

private class ActivityEdgeBackDispatcher(
    private val activityProvider: () -> Activity?,
) : SyntheticEdgeBackDispatcher {

    @SuppressLint("VisibleForTests")
    override fun dispatchStarted(touchX: Float, touchY: Float, progress: Float, swipeEdge: Int): Boolean {
        val activity = activityProvider() as? ComponentActivity ?: return false
        activity.onBackPressedDispatcher.dispatchOnBackStarted(
            BackEventCompat(BackEvent(touchX, touchY, progress.coerceIn(0f, 1f), swipeEdge)),
        )
        return true
    }

    @SuppressLint("VisibleForTests")
    override fun dispatchProgressed(touchX: Float, touchY: Float, progress: Float, swipeEdge: Int): Boolean {
        val activity = activityProvider() as? ComponentActivity ?: return false
        activity.onBackPressedDispatcher.dispatchOnBackProgressed(
            BackEventCompat(BackEvent(touchX, touchY, progress.coerceIn(0f, 1f), swipeEdge)),
        )
        return true
    }

    override fun dispatchCommit(): Boolean {
        val activity = activityProvider() as? ComponentActivity ?: return false
        activity.onBackPressedDispatcher.onBackPressed()
        return true
    }

    @SuppressLint("VisibleForTests")
    override fun dispatchCancelled(): Boolean {
        val activity = activityProvider() as? ComponentActivity ?: return false
        activity.onBackPressedDispatcher.dispatchOnBackCancelled()
        return true
    }
}

/**
 * Main-thread 120Hz synthetic predictive edge-back injector that drives
 * [ComponentActivity.onBackPressedDispatcher] (`started -> progressed* -> onBackPressed / cancelled`)
 * on Android 14+ where in-process `Activity.dispatchTouchEvent` cannot traverse SystemUI's
 * `InputDispatcher` edge-back interceptor.
 *
 * Enforces identical security guards to [AppAutomationTouchInjector] (`UI_ACT`, non-sensitive
 * screen, foreground/focused/unlocked/interactive) plus a strict root-exit guard so synthetic
 * edge-back never backgrounds or finishes `MainActivity` when no in-app back consumer is active.
 */
@Singleton
class AppAutomationEdgeBackInjector internal constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val lifecycleGuard: AutomationLifecycleGuard,
    private val viewportSizeProvider: () -> Pair<Float, Float>?,
    private val hasInAppBackConsumerProvider: () -> Boolean,
    private val backDispatcher: SyntheticEdgeBackDispatcher,
    private val awaitFrameNanos: suspend () -> Long = { withFrameNanos { it } },
    private val delayProvider: suspend (Long) -> Unit = { delay(it) },
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager,
        lifecycleGuard: AutomationLifecycleGuard,
        lifecycleObserver: AppAutomationLifecycleObserver,
        registry: UiAutomationRegistry,
    ) : this(
        sessionManager = sessionManager,
        lifecycleGuard = lifecycleGuard,
        viewportSizeProvider = {
            val view = lifecycleObserver.currentActivity()?.window?.decorView
            if (view != null && view.width > 0 && view.height > 0) view.width.toFloat() to view.height.toFloat() else null
        },
        hasInAppBackConsumerProvider = { hasInAppBackConsumer(registry.bindings, registry) },
        backDispatcher = ActivityEdgeBackDispatcher(lifecycleObserver::currentActivity),
    )

    private class EdgeBackLoopState(
        val startX: Float,
        val endX: Float,
        val touchY: Float,
        val swipeEdge: Int,
        val startFrameNanos: Long,
    ) {
        var lastFrameNanos: Long = startFrameNanos
        var lastProgress: Float = 0f
        var started: Boolean = false
        var completed: Boolean = false
        var progressCount: Int = 0
    }

    suspend fun executeEdgeBack(targetId: String, params: Map<String, String>): UiActionExecutionOutcome {
        val normalizedTarget = targetId.trim()
        if (!isEdgeBackTargetSupported(normalizedTarget)) {
            return fail(UiNavErrorCodes.UNSUPPORTED_ACTION, "Action 'edge_back' is not supported on '$normalizedTarget'")
        }
        blockedOutcome()?.let { return it }
        val spec = when (val parsed = parseEdgeBackGestureSpec(params)) {
            is EdgeBackParseResult.Valid -> parsed.spec
            is EdgeBackParseResult.Invalid -> return fail(parsed.errorCode, parsed.message)
        }
        if (!hasInAppBackConsumerProvider()) {
            return fail(UiNavErrorCodes.STEP_FAILED, "Already at root with nothing to navigate back")
        }
        val viewport = viewportSizeProvider()
        if (viewport == null || viewport.first <= 0f || viewport.second <= 0f) {
            return fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "Active activity window viewport is unavailable")
        }
        if (spec.delayBeforeMs > 0L) {
            delayProvider(spec.delayBeforeMs)
            coroutineContext.ensureActive()
            blockedOutcome()?.let { return it }
            if (!hasInAppBackConsumerProvider()) {
                return fail(UiNavErrorCodes.STEP_FAILED, "Already at root with nothing to navigate back")
            }
        }

        val startFrameNanos = awaitFrameNanos()
        coroutineContext.ensureActive()
        blockedOutcome()?.let { return it }
        if (!hasInAppBackConsumerProvider()) {
            return fail(UiNavErrorCodes.STEP_FAILED, "Already at root with nothing to navigate back")
        }

        val state = createLoopState(spec, viewport, startFrameNanos)
        return try {
            runEdgeBackStream(spec, state)
        } finally {
            cancelIfNeeded(state)
        }
    }

    private fun createLoopState(
        spec: EdgeBackGestureSpec,
        viewport: Pair<Float, Float>,
        startFrameNanos: Long,
    ): EdgeBackLoopState {
        val maxX = (viewport.first - 1f).coerceAtLeast(0f)
        val maxY = (viewport.second - 1f).coerceAtLeast(0f)
        val edgeInset = (viewport.first * EDGE_START_INSET_FRAC).coerceIn(0f, maxX)
        val travelSpan = (viewport.first * spec.peakProgress).coerceIn(0f, maxX)
        val startX = if (spec.edge == EdgeBackEdge.LEFT) edgeInset else (maxX - edgeInset).coerceAtLeast(0f)
        val endX = if (spec.edge == EdgeBackEdge.LEFT) {
            (startX + travelSpan).coerceAtMost(maxX)
        } else {
            (startX - travelSpan).coerceAtLeast(0f)
        }
        val touchY = (spec.startYFrac * viewport.second).coerceIn(0f, maxY)
        return EdgeBackLoopState(
            startX = startX,
            endX = endX,
            touchY = touchY,
            swipeEdge = spec.edge.swipeEdge,
            startFrameNanos = startFrameNanos,
        )
    }

    private suspend fun runEdgeBackStream(
        spec: EdgeBackGestureSpec,
        state: EdgeBackLoopState,
    ): UiActionExecutionOutcome {
        if (!backDispatcher.dispatchStarted(state.startX, state.touchY, 0f, state.swipeEdge)) {
            return fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "Failed to dispatch synthetic predictive back start")
        }
        state.started = true

        runProgressPhase(spec, state)?.let { return it }
        if (spec.holdMs > 0L) {
            runHoldPhase(spec, state)?.let { return it }
        }

        val released = if (spec.releaseMode == EdgeBackReleaseMode.CANCEL) {
            backDispatcher.dispatchCancelled()
        } else {
            backDispatcher.dispatchCommit()
        }
        if (!released) {
            return fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "Failed to dispatch synthetic predictive back release")
        }
        state.completed = true

        return UiActionExecutionOutcome(
            ok = true,
            actionExecuted = true,
            executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
            visible = true,
            enabled = true,
            value = "edge_back:${spec.edge.wireName}:${spec.releaseMode.wireName}:steps=${state.progressCount}",
            mutationCommitted = spec.releaseMode == EdgeBackReleaseMode.COMMIT,
        )
    }

    private suspend fun runProgressPhase(
        spec: EdgeBackGestureSpec,
        state: EdgeBackLoopState,
    ): UiActionExecutionOutcome? {
        while (true) {
            val frameNanos = awaitFrameNanos()
            coroutineContext.ensureActive()
            blockedOutcome()?.let { return it }
            state.lastFrameNanos = frameNanos
            val elapsedMs = ((frameNanos - state.startFrameNanos) / NANOS_PER_MS).coerceAtLeast(0L)
            val fraction = (elapsedMs.toFloat() / spec.durationMs.toFloat()).coerceIn(0f, 1f)
            val progress = (spec.peakProgress * fraction).coerceIn(0f, 1f)
            val curX = state.startX + (state.endX - state.startX) * fraction
            state.lastProgress = progress
            if (!backDispatcher.dispatchProgressed(curX, state.touchY, progress, state.swipeEdge)) {
                return fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "Failed to dispatch synthetic predictive back progress")
            }
            state.progressCount += 1
            if (elapsedMs >= spec.durationMs) return null
        }
    }

    private suspend fun runHoldPhase(
        spec: EdgeBackGestureSpec,
        state: EdgeBackLoopState,
    ): UiActionExecutionOutcome? {
        val holdStartNanos = state.lastFrameNanos
        while (true) {
            val frameNanos = awaitFrameNanos()
            coroutineContext.ensureActive()
            blockedOutcome()?.let { return it }
            state.lastFrameNanos = frameNanos
            val holdElapsedMs = ((frameNanos - holdStartNanos) / NANOS_PER_MS).coerceAtLeast(0L)
            if (!backDispatcher.dispatchProgressed(state.endX, state.touchY, state.lastProgress, state.swipeEdge)) {
                return fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "Failed to dispatch synthetic predictive back hold")
            }
            state.progressCount += 1
            if (holdElapsedMs >= spec.holdMs) return null
        }
    }

    private fun cancelIfNeeded(state: EdgeBackLoopState) {
        if (state.started && !state.completed) {
            backDispatcher.dispatchCancelled()
        }
    }

    private fun blockedOutcome(): UiActionExecutionOutcome? =
        (AppAutomationTouchInjector.evaluateSecurityGuard(sessionManager, lifecycleGuard) as? TouchInjectionGuardResult.Blocked)
            ?.let { fail(it.errorCode, it.message) }

    private fun fail(errorCode: String, message: String): UiActionExecutionOutcome =
        UiActionExecutionOutcome(ok = false, actionExecuted = false, errorCode = errorCode, message = message)

    companion object {
        private const val NANOS_PER_MS: Long = 1_000_000L
        private const val EDGE_START_INSET_FRAC: Float = 0.01f

        val SUPPORTED_EDGE_BACK_TARGETS: Set<String> = AppAutomationTouchInjector.SUPPORTED_DRAG_TARGETS + setOf(
            "navigation.back",
            "library.artist.detail",
            "library.playlist.detail",
            "library.podcast.detail",
            "library.downloads",
            "settings",
            "servers",
        )

        fun isEdgeBackTargetSupported(targetId: String): Boolean = targetId.trim() in SUPPORTED_EDGE_BACK_TARGETS

        internal fun hasInAppBackConsumer(
            bindings: AppShellAutomationBindings?,
            registry: UiAutomationRegistry,
        ): Boolean {
            if (registry.topLocalOverlay() != null) return true
            val b = bindings ?: return false
            if (resolveActiveContextMenu(b) != null) return true
            if (b.playerSheetState.isExpanded) return true
            if (b.navState.isModalOpen) return true
            if (b.albumZoomController?.isBlockingBackNavigation == true) return true
            if (b.navState.canPopBrowseRoute) return true
            return b.navState.selectedTab == AmTabDestination.SEARCH
        }

        internal fun parseEdgeBackGestureSpec(params: Map<String, String>): EdgeBackParseResult {
            val edge = EdgeBackEdge.fromWireName(params["edge"])
                ?: return EdgeBackParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Unsupported edge '${params["edge"]}'; expected 'left' or 'right'")
            val startYFrac = parseOptionalFraction(params["startYFrac"], EdgeBackGestureSpec.DEFAULT_START_Y_FRAC, allowZero = true)
                ?: return EdgeBackParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Parameter 'startYFrac' ('${params["startYFrac"]}') must be a finite float in [0.0, 1.0]")
            val peakProgress = parseOptionalFraction(params["peakProgress"], EdgeBackGestureSpec.DEFAULT_PEAK_PROGRESS, allowZero = false)
                ?: return EdgeBackParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Parameter 'peakProgress' ('${params["peakProgress"]}') must be a finite float in (0.0, 1.0]")
            val durationMs = parseBoundedLong(params["durationMs"], DragGestureSpec.DEFAULT_DURATION_MS, DragGestureSpec.MIN_DURATION_MS, DragGestureSpec.MAX_DURATION_MS)
                ?: return EdgeBackParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Parameter 'durationMs' must be in [${DragGestureSpec.MIN_DURATION_MS}, ${DragGestureSpec.MAX_DURATION_MS}]")
            val holdMs = parseBoundedLong(params["holdMs"], DragGestureSpec.DEFAULT_HOLD_MS, DragGestureSpec.MIN_HOLD_MS, DragGestureSpec.MAX_HOLD_MS)
                ?: return EdgeBackParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Parameter 'holdMs' must be in [${DragGestureSpec.MIN_HOLD_MS}, ${DragGestureSpec.MAX_HOLD_MS}]")
            val delayBeforeMs = parseBoundedLong(params["delayBeforeMs"], 0L, DragGestureSpec.MIN_DELAY_BEFORE_MS, DragGestureSpec.MAX_DELAY_BEFORE_MS)
                ?: return EdgeBackParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Parameter 'delayBeforeMs' must be in [${DragGestureSpec.MIN_DELAY_BEFORE_MS}, ${DragGestureSpec.MAX_DELAY_BEFORE_MS}]")
            val releaseMode = EdgeBackReleaseMode.fromWireName(params["releaseMode"])
                ?: return EdgeBackParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Unsupported releaseMode '${params["releaseMode"]}'; expected 'commit' or 'cancel'")
            val settle = parseOptionalBoolean(params["settle"])
                ?: return EdgeBackParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Invalid boolean 'settle' value '${params["settle"]}'")
            return EdgeBackParseResult.Valid(
                EdgeBackGestureSpec(edge, startYFrac, peakProgress, durationMs, holdMs, releaseMode, delayBeforeMs, settle),
            )
        }

        private fun parseOptionalFraction(raw: String?, default: Float, allowZero: Boolean): Float? {
            val trimmed = raw?.trim()
            if (trimmed.isNullOrEmpty()) return default
            val v = trimmed.toFloatOrNull() ?: return null
            if (!v.isFinite() || v > 1f) return null
            return if (allowZero) v.takeIf { it >= 0f } else v.takeIf { it > 0f }
        }

        private fun parseBoundedLong(raw: String?, default: Long, min: Long, max: Long): Long? {
            val trimmed = raw?.trim()
            if (trimmed.isNullOrEmpty()) return default
            return trimmed.toLongOrNull()?.takeIf { it in min..max }
        }

        private fun parseOptionalBoolean(raw: String?): Boolean? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "", "true", "1" -> true
            "false", "0" -> false
            else -> null
        }
    }
}
