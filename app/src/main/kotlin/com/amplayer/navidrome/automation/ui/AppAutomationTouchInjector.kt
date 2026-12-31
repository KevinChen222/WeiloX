package com.amplayer.navidrome.automation.ui

import android.app.Activity
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.runtime.withFrameNanos
import com.amplayer.navidrome.automation.AppAutomationLifecycleObserver
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiExecutionMode
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal enum class TouchReleaseMode(val wireName: String) {
    UP("up"),
    CANCEL("cancel"),
    ;

    companion object {
        fun fromWireName(raw: String?): TouchReleaseMode? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "", "up" -> UP
            "cancel" -> CANCEL
            else -> null
        }
    }
}

internal data class DragGestureSpec(
    val startXFrac: Float,
    val startYFrac: Float,
    val endXFrac: Float,
    val endYFrac: Float,
    val durationMs: Long = DEFAULT_DURATION_MS,
    val holdMs: Long = DEFAULT_HOLD_MS,
    val releaseMode: TouchReleaseMode = TouchReleaseMode.UP,
    val delayBeforeMs: Long = 0L,
    val settle: Boolean = true,
) {
    companion object {
        const val MIN_DURATION_MS: Long = 30L
        const val MAX_DURATION_MS: Long = 3_000L
        const val DEFAULT_DURATION_MS: Long = 240L
        const val MIN_HOLD_MS: Long = 0L
        const val MAX_HOLD_MS: Long = 1_500L
        const val DEFAULT_HOLD_MS: Long = 0L
        const val MIN_DELAY_BEFORE_MS: Long = 0L
        const val MAX_DELAY_BEFORE_MS: Long = 5_000L
    }
}

internal sealed interface DragGestureParseResult {
    data class Valid(val spec: DragGestureSpec) : DragGestureParseResult
    data class Invalid(val errorCode: String, val message: String) : DragGestureParseResult
}

internal sealed interface TouchInjectionGuardResult {
    data object Allowed : TouchInjectionGuardResult
    data class Blocked(val errorCode: String, val message: String) : TouchInjectionGuardResult
}

internal fun interface SyntheticTouchEventDispatcher {
    fun dispatch(downTimeMs: Long, eventTimeMs: Long, action: Int, x: Float, y: Float): Boolean
}

/**
 * Main-thread 120Hz synthetic touch injector that dispatches monotonic [MotionEvent] streams
 * directly into the active [Activity.dispatchTouchEvent] while guarding against sensitive screens,
 * missing [AdbAutomationScope.UI_ACT], and real-user touch preemption.
 */
@Singleton
class AppAutomationTouchInjector internal constructor(
    private val sessionManager: AdbAutomationSessionManager,
    private val lifecycleGuard: AutomationLifecycleGuard,
    private val viewportSizeProvider: () -> Pair<Float, Float>?,
    private val eventDispatcher: SyntheticTouchEventDispatcher,
    private val awaitFrameNanos: suspend () -> Long = { withFrameNanos { it } },
    private val uptimeMillisProvider: () -> Long = { SystemClock.uptimeMillis() },
    private val delayProvider: suspend (Long) -> Unit = { delay(it) },
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager,
        lifecycleGuard: AutomationLifecycleGuard,
        lifecycleObserver: AppAutomationLifecycleObserver,
    ) : this(
        sessionManager = sessionManager,
        lifecycleGuard = lifecycleGuard,
        viewportSizeProvider = {
            val view = lifecycleObserver.currentActivity()?.window?.decorView
            if (view != null && view.width > 0 && view.height > 0) view.width.toFloat() to view.height.toFloat() else null
        },
        eventDispatcher = SyntheticTouchEventDispatcher { downTimeMs, eventTimeMs, action, x, y ->
            dispatchMotionEventToActivity(lifecycleObserver::currentActivity, downTimeMs, eventTimeMs, action, x, y)
        },
    )

    private class DragLoopState(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val startFrameNanos: Long,
        val downTimeMs: Long,
    ) {
        var lastEventTimeMs: Long = downTimeMs
        var lastFrameNanos: Long = startFrameNanos
        var lastX: Float = startX
        var lastY: Float = startY
        var downDispatched: Boolean = false
        var released: Boolean = false
        var moveCount: Int = 0
    }

    suspend fun executeDrag(targetId: String, params: Map<String, String>): UiActionExecutionOutcome {
        val normalizedTarget = targetId.trim()
        if (!isDragTargetSupported(normalizedTarget)) {
            return fail(UiNavErrorCodes.UNSUPPORTED_ACTION, "Action 'drag' is not supported on '$normalizedTarget'")
        }
        blockedOutcome()?.let { return it }
        val spec = when (val parsed = parseDragGestureSpec(params)) {
            is DragGestureParseResult.Valid -> parsed.spec
            is DragGestureParseResult.Invalid -> return fail(parsed.errorCode, parsed.message)
        }
        val viewport = viewportSizeProvider()
        if (viewport == null || viewport.first <= 0f || viewport.second <= 0f) {
            return fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "Active activity window viewport is unavailable")
        }
        if (spec.delayBeforeMs > 0L) {
            delayProvider(spec.delayBeforeMs)
            coroutineContext.ensureActive()
            blockedOutcome()?.let { return it }
        }

        val startFrameNanos = awaitFrameNanos()
        coroutineContext.ensureActive()
        blockedOutcome()?.let { return it }

        val state = createDragLoopState(spec, viewport, startFrameNanos)
        return try {
            runDragStream(spec, state)
        } finally {
            cancelIfNeeded(state)
        }
    }

    private fun createDragLoopState(
        spec: DragGestureSpec,
        viewport: Pair<Float, Float>,
        startFrameNanos: Long,
    ): DragLoopState {
        val maxX = (viewport.first - 1f).coerceAtLeast(0f)
        val maxY = (viewport.second - 1f).coerceAtLeast(0f)
        return DragLoopState(
            startX = (spec.startXFrac * viewport.first).coerceIn(0f, maxX),
            startY = (spec.startYFrac * viewport.second).coerceIn(0f, maxY),
            endX = (spec.endXFrac * viewport.first).coerceIn(0f, maxX),
            endY = (spec.endYFrac * viewport.second).coerceIn(0f, maxY),
            startFrameNanos = startFrameNanos,
            downTimeMs = uptimeMillisProvider(),
        )
    }

    private suspend fun runDragStream(
        spec: DragGestureSpec,
        state: DragLoopState,
    ): UiActionExecutionOutcome {
        if (!dispatchSynthetic(state.downTimeMs, state.downTimeMs, MotionEvent.ACTION_DOWN, state.startX, state.startY)) {
            return fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "Failed to dispatch synthetic ACTION_DOWN")
        }
        state.downDispatched = true

        runMovePhase(spec, state)?.let { return it }
        if (spec.holdMs > 0L) {
            runHoldPhase(spec, state)?.let { return it }
        }

        val releaseAction = if (spec.releaseMode == TouchReleaseMode.CANCEL) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
        val totalElapsedMs = ((state.lastFrameNanos - state.startFrameNanos) / NANOS_PER_MS).coerceAtLeast(0L)
        state.lastEventTimeMs = nextMonotonicEventTimeMs(state.downTimeMs, state.lastEventTimeMs, totalElapsedMs)
        if (!dispatchSynthetic(state.downTimeMs, state.lastEventTimeMs, releaseAction, state.endX, state.endY)) {
            return fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "Failed to dispatch synthetic release event")
        }
        state.released = true

        return UiActionExecutionOutcome(
            ok = true, actionExecuted = true, executionMode = UiExecutionMode.SEMANTIC_CALLBACK,
            visible = true, enabled = true, value = "drag:${spec.releaseMode.wireName}:moves=${state.moveCount}",
            mutationCommitted = true,
        )
    }

    private suspend fun runMovePhase(
        spec: DragGestureSpec,
        state: DragLoopState,
    ): UiActionExecutionOutcome? {
        while (true) {
            val frameNanos = awaitFrameNanos()
            coroutineContext.ensureActive()
            blockedOutcome()?.let { return it }
            state.lastFrameNanos = frameNanos
            val elapsedMs = ((frameNanos - state.startFrameNanos) / NANOS_PER_MS).coerceAtLeast(0L)
            val fraction = (elapsedMs.toFloat() / spec.durationMs.toFloat()).coerceIn(0f, 1f)
            state.lastX = state.startX + (state.endX - state.startX) * fraction
            state.lastY = state.startY + (state.endY - state.startY) * fraction
            state.lastEventTimeMs = nextMonotonicEventTimeMs(state.downTimeMs, state.lastEventTimeMs, elapsedMs)
            if (!dispatchSynthetic(state.downTimeMs, state.lastEventTimeMs, MotionEvent.ACTION_MOVE, state.lastX, state.lastY)) {
                return fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "Failed to dispatch synthetic ACTION_MOVE")
            }
            state.moveCount += 1
            if (elapsedMs >= spec.durationMs) return null
        }
    }

    private suspend fun runHoldPhase(
        spec: DragGestureSpec,
        state: DragLoopState,
    ): UiActionExecutionOutcome? {
        val holdStartNanos = state.lastFrameNanos
        while (true) {
            val frameNanos = awaitFrameNanos()
            coroutineContext.ensureActive()
            blockedOutcome()?.let { return it }
            state.lastFrameNanos = frameNanos
            val holdElapsedMs = ((frameNanos - holdStartNanos) / NANOS_PER_MS).coerceAtLeast(0L)
            val totalElapsedMs = ((frameNanos - state.startFrameNanos) / NANOS_PER_MS).coerceAtLeast(0L)
            state.lastX = state.endX
            state.lastY = state.endY
            state.lastEventTimeMs = nextMonotonicEventTimeMs(state.downTimeMs, state.lastEventTimeMs, totalElapsedMs)
            if (!dispatchSynthetic(state.downTimeMs, state.lastEventTimeMs, MotionEvent.ACTION_MOVE, state.endX, state.endY)) {
                return fail(UiNavErrorCodes.BRIDGE_UNAVAILABLE, "Failed to dispatch synthetic hold ACTION_MOVE")
            }
            state.moveCount += 1
            if (holdElapsedMs >= spec.holdMs) return null
        }
    }

    private fun cancelIfNeeded(state: DragLoopState) {
        if (state.downDispatched && !state.released) {
            val cancelTimeMs = maxOf(state.lastEventTimeMs + 1L, uptimeMillisProvider())
            dispatchSynthetic(state.downTimeMs, cancelTimeMs, MotionEvent.ACTION_CANCEL, state.lastX, state.lastY)
        }
    }

    private fun blockedOutcome(): UiActionExecutionOutcome? =
        (evaluateSecurityGuard(sessionManager, lifecycleGuard) as? TouchInjectionGuardResult.Blocked)
            ?.let { fail(it.errorCode, it.message) }

    private fun nextMonotonicEventTimeMs(downTimeMs: Long, previousEventTimeMs: Long, elapsedFromStartMs: Long): Long =
        maxOf(previousEventTimeMs + 1L, maxOf(downTimeMs + elapsedFromStartMs, uptimeMillisProvider()))

    private fun dispatchSynthetic(downTimeMs: Long, eventTimeMs: Long, action: Int, x: Float, y: Float): Boolean {
        isDispatchingSyntheticTouch = true
        return try {
            eventDispatcher.dispatch(downTimeMs, eventTimeMs, action, x, y)
        } finally {
            isDispatchingSyntheticTouch = false
        }
    }

    private fun fail(errorCode: String, message: String): UiActionExecutionOutcome =
        UiActionExecutionOutcome(ok = false, actionExecuted = false, errorCode = errorCode, message = message)

    companion object {
        const val TARGET_UI_VIEWPORT: String = "ui.viewport"
        private const val NANOS_PER_MS: Long = 1_000_000L

        val SUPPORTED_DRAG_TARGETS: Set<String> = setOf(
            TARGET_UI_VIEWPORT, "library.album.detail", "album.detail", "player", "player.controls",
        )

        /**
         * Main-thread volatile guard checked only on the slow path of `MainActivity.dispatchTouchEvent`
         * when automation is active, preventing synthetic touch streams from triggering `onUserTouchDown()`.
         */
        @Volatile
        var isDispatchingSyntheticTouch: Boolean = false
            internal set

        fun isDragTargetSupported(targetId: String): Boolean = targetId.trim() in SUPPORTED_DRAG_TARGETS

        internal fun evaluateSecurityGuard(
            sessionManager: AdbAutomationSessionManager,
            lifecycleGuard: AutomationLifecycleGuard,
        ): TouchInjectionGuardResult {
            val session = sessionManager.currentSnapshot()
            if (!session.isActive) {
                return TouchInjectionGuardResult.Blocked(AutomationErrorCodes.SESSION_INACTIVE, "ADB automation session is inactive or expired")
            }
            if (AdbAutomationScope.UI_ACT !in session.grantedScopes) {
                return TouchInjectionGuardResult.Blocked(AutomationErrorCodes.SCOPE_DENIED, "Missing required scope: ${AdbAutomationScope.UI_ACT.wireName}")
            }
            val lifecycle = lifecycleGuard.state.value
            if (lifecycle.isSensitiveScreenActive) {
                return TouchInjectionGuardResult.Blocked(
                    DiagnosticsErrorCodes.SENSITIVE_SCREEN_ACTIVE,
                    "Synthetic touch injection is forbidden while a sensitive screen is active",
                )
            }
            if (!lifecycle.isForeground || !lifecycle.hasWindowFocus || lifecycle.isKeyguardLocked || !lifecycle.isInteractive) {
                return TouchInjectionGuardResult.Blocked(
                    AutomationErrorCodes.LIFECYCLE_INTERRUPTED,
                    "Synthetic touch injection requires foreground, focused, unlocked, interactive display state",
                )
            }
            return TouchInjectionGuardResult.Allowed
        }

        internal fun parseDragGestureSpec(params: Map<String, String>): DragGestureParseResult {
            val startX = parseRequiredFraction(params, "startXFrac") ?: return missingOrInvalidFraction(params, "startXFrac")
            val startY = parseRequiredFraction(params, "startYFrac") ?: return missingOrInvalidFraction(params, "startYFrac")
            val endX = parseRequiredFraction(params, "endXFrac") ?: return missingOrInvalidFraction(params, "endXFrac")
            val endY = parseRequiredFraction(params, "endYFrac") ?: return missingOrInvalidFraction(params, "endYFrac")
            val durationMs = parseBoundedLong(params, "durationMs", DragGestureSpec.DEFAULT_DURATION_MS, DragGestureSpec.MIN_DURATION_MS, DragGestureSpec.MAX_DURATION_MS)
                ?: return DragGestureParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Parameter 'durationMs' must be in [${DragGestureSpec.MIN_DURATION_MS}, ${DragGestureSpec.MAX_DURATION_MS}]")
            val holdMs = parseBoundedLong(params, "holdMs", DragGestureSpec.DEFAULT_HOLD_MS, DragGestureSpec.MIN_HOLD_MS, DragGestureSpec.MAX_HOLD_MS)
                ?: return DragGestureParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Parameter 'holdMs' must be in [${DragGestureSpec.MIN_HOLD_MS}, ${DragGestureSpec.MAX_HOLD_MS}]")
            val delayBeforeMs = parseBoundedLong(params, "delayBeforeMs", 0L, DragGestureSpec.MIN_DELAY_BEFORE_MS, DragGestureSpec.MAX_DELAY_BEFORE_MS)
                ?: return DragGestureParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Parameter 'delayBeforeMs' must be in [${DragGestureSpec.MIN_DELAY_BEFORE_MS}, ${DragGestureSpec.MAX_DELAY_BEFORE_MS}]")
            val releaseMode = TouchReleaseMode.fromWireName(params["releaseMode"])
                ?: return DragGestureParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Unsupported releaseMode '${params["releaseMode"]}'; expected 'up' or 'cancel'")
            val settle = parseOptionalBoolean(params["settle"])
                ?: return DragGestureParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Invalid boolean 'settle' value '${params["settle"]}'")
            return DragGestureParseResult.Valid(DragGestureSpec(startX, startY, endX, endY, durationMs, holdMs, releaseMode, delayBeforeMs, settle))
        }

        private fun parseRequiredFraction(params: Map<String, String>, key: String): Float? {
            val raw = params[key]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return raw.toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..1f }
        }

        private fun missingOrInvalidFraction(params: Map<String, String>, key: String): DragGestureParseResult.Invalid {
            val raw = params[key]?.trim()
            return if (raw.isNullOrEmpty()) {
                DragGestureParseResult.Invalid(UiNavErrorCodes.MISSING_REQUIRED_PARAM, "Action 'drag' requires normalized parameter '$key' in [0.0, 1.0]")
            } else {
                DragGestureParseResult.Invalid(UiNavErrorCodes.INVALID_ARGUMENT, "Parameter '$key' ('$raw') must be a finite float in [0.0, 1.0]")
            }
        }

        private fun parseBoundedLong(params: Map<String, String>, key: String, default: Long, min: Long, max: Long): Long? {
            val raw = params[key]?.trim()
            if (raw.isNullOrEmpty()) return default
            return raw.toLongOrNull()?.takeIf { it in min..max }
        }

        private fun parseOptionalBoolean(raw: String?): Boolean? = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            null, "", "true", "1" -> true
            "false", "0" -> false
            else -> null
        }

        private fun dispatchMotionEventToActivity(
            activityProvider: () -> Activity?,
            downTimeMs: Long,
            eventTimeMs: Long,
            action: Int,
            x: Float,
            y: Float,
        ): Boolean {
            val activity = activityProvider() ?: return false
            val event = MotionEvent.obtain(downTimeMs, eventTimeMs, action, x, y, 0) ?: return false
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            return try {
                activity.dispatchTouchEvent(event)
                true
            } finally {
                event.recycle()
            }
        }

        internal fun resolveIsDarkTheme(themeMode: AmThemeMode, systemDark: Boolean): Boolean = when (themeMode) {
            AmThemeMode.SYSTEM -> systemDark
            AmThemeMode.LIGHT -> false
            AmThemeMode.DARK, AmThemeMode.OLED_BLACK -> true
        }

        internal fun buildThemeInspectionProperties(
            themeMode: AmThemeMode,
            systemDark: Boolean,
            includeValue: Boolean = false,
        ): Map<String, String> {
            val wire = themeMode.name.lowercase(Locale.ROOT)
            val isDark = resolveIsDarkTheme(themeMode, systemDark)
            return if (includeValue) mapOf("value" to wire, "themeMode" to wire, "isDarkTheme" to isDark.toString())
            else mapOf("themeMode" to wire, "isDarkTheme" to isDark.toString())
        }

        internal fun inspectThemeModeTarget(
            registry: UiAutomationRegistry,
            bindings: AppShellAutomationBindings,
            density: Float,
            viewportHeight: Float,
            settled: Boolean,
            settleReason: String?,
            activeOverlay: String?,
            systemDark: Boolean,
        ): UiTargetInspection {
            val target = registry.findTargetsById(SettingsAutomationContributor.TARGET_THEME_MODE).firstOrNull()
            val rect = target?.boundsPx
            val visible = rect != null && !rect.isEmpty && (viewportHeight <= 0f || (rect.bottom > 0f && rect.top < viewportHeight))
            val occluded = target != null && isTargetOccludedByOverlay(target.targetId, bindings, registry)
            return UiTargetInspection(
                found = true, visible = visible, enabled = target?.enabled ?: true, occluded = occluded,
                settled = settled, settleReason = settleReason, activeOverlay = activeOverlay,
                label = target?.label, boundsDp = rect?.toUiRectDp(density),
                properties = buildThemeInspectionProperties(bindings.uiSettingsViewModel.themeMode.value, systemDark, includeValue = true),
            )
        }
    }
}
