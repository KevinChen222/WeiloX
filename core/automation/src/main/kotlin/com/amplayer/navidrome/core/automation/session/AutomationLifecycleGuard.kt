package com.amplayer.navidrome.core.automation.session

import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Guards automation operations against foreground loss, window focus loss, keyguard lock,
 * non-interactive display state, sensitive screens, and real user touch while strictly
 * separating the five [AutomationInterruptCategory] outcomes.
 */
@Singleton
class AutomationLifecycleGuard private constructor(
    private val clock: MonotonicClock,
) {
    @Inject
    constructor(
        sessionManager: AdbAutomationSessionManager,
        clock: MonotonicClock,
    ) : this(clock) {
        sessionManager.addRevocationListener { event ->
            onSessionRevoked(event.reason)
        }
    }

    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<AutomationLifecycleListener>()

    // Single volatile fast-path flags allow 120Hz touch dispatch to bail out without locking when idle.
    @Volatile
    private var hasActiveNavigation: Boolean = false

    @Volatile
    private var hasActiveVisualCapture: Boolean = false

    private var isForeground: Boolean = false
    private var hasWindowFocus: Boolean = false
    private var isKeyguardLocked: Boolean = false
    private var isInteractive: Boolean = true
    private val sensitiveScreenTags = LinkedHashSet<String>()
    private val activeNavigationIds = LinkedHashSet<String>()
    private val activeVisualCaptureIds = LinkedHashSet<String>()
    private val awaitingConfirmationIds = LinkedHashSet<String>()
    private val committedMutationIds = LinkedHashSet<String>()

    private val _state = MutableStateFlow(AutomationLifecycleState())
    val state: StateFlow<AutomationLifecycleState> = _state.asStateFlow()

    fun isFastPathIdle(): Boolean = !hasActiveNavigation && !hasActiveVisualCapture

    /**
     * Real user touch interrupts active navigation only; it never cancels pending user
     * confirmations (for example tapping Allow install or granting permissions), never
     * revokes the session, and never discards committed mutations.
     */
    fun onUserTouchDown(): List<AutomationLifecycleEvent> {
        if (!hasActiveNavigation) return emptyList()
        val events = synchronized(lock) {
            if (activeNavigationIds.isEmpty()) {
                hasActiveNavigation = false
                return@synchronized emptyList()
            }
            val interruptedNav = activeNavigationIds.toSet()
            activeNavigationIds.clear()
            hasActiveNavigation = false
            val emitted = listOf(
                AutomationLifecycleEvent(
                    category = AutomationInterruptCategory.NAVIGATION_INTERRUPTED,
                    reason = REASON_USER_TOUCH_DOWN,
                    affectedRequestIds = interruptedNav,
                    occurredAtElapsedMs = clock.elapsedRealtimeMillis(),
                ),
            )
            publishStateLocked()
            emitted
        }
        notifyListeners(events)
        return events
    }

    fun onForegroundChanged(foreground: Boolean): List<AutomationLifecycleEvent> =
        updateEnvironmentFlag(
            current = { isForeground },
            apply = { isForeground = foreground },
            shouldInterrupt = !foreground,
            reason = REASON_APP_BACKGROUNDED,
        )

    fun onWindowFocusChanged(focused: Boolean): List<AutomationLifecycleEvent> =
        updateEnvironmentFlag(
            current = { hasWindowFocus },
            apply = { hasWindowFocus = focused },
            shouldInterrupt = !focused,
            reason = REASON_WINDOW_FOCUS_LOST,
        )

    fun onKeyguardLockedChanged(locked: Boolean): List<AutomationLifecycleEvent> =
        updateEnvironmentFlag(
            current = { isKeyguardLocked },
            apply = { isKeyguardLocked = locked },
            shouldInterrupt = locked,
            reason = REASON_DEVICE_LOCKED,
        )

    fun onInteractiveChanged(interactive: Boolean): List<AutomationLifecycleEvent> =
        updateEnvironmentFlag(
            current = { isInteractive },
            apply = { isInteractive = interactive },
            shouldInterrupt = !interactive,
            reason = REASON_SCREEN_NON_INTERACTIVE,
        )

    fun enterSensitiveScreen(tag: String): List<AutomationLifecycleEvent> {
        val normalized = tag.trim()
        require(normalized.isNotEmpty()) { "Sensitive screen tag must not be blank" }
        val events = synchronized(lock) {
            sensitiveScreenTags.add(normalized)
            val emitted = if (activeVisualCaptureIds.isNotEmpty()) {
                val interrupted = activeVisualCaptureIds.toSet()
                activeVisualCaptureIds.clear()
                hasActiveVisualCapture = false
                listOf(
                    AutomationLifecycleEvent(
                        category = AutomationInterruptCategory.VISUAL_CAPTURE_INTERRUPTED,
                        reason = "$REASON_SENSITIVE_SCREEN_PREFIX$normalized",
                        affectedRequestIds = interrupted,
                        occurredAtElapsedMs = clock.elapsedRealtimeMillis(),
                    ),
                )
            } else {
                emptyList()
            }
            publishStateLocked()
            emitted
        }
        notifyListeners(events)
        return events
    }

    fun exitSensitiveScreen(tag: String) {
        val normalized = tag.trim()
        if (normalized.isEmpty()) return
        synchronized(lock) {
            if (sensitiveScreenTags.remove(normalized)) {
                publishStateLocked()
            }
        }
    }

    fun onSessionRevoked(reason: String): List<AutomationLifecycleEvent> {
        val events = synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val emitted = mutableListOf<AutomationLifecycleEvent>()
            val revokedAffected = LinkedHashSet<String>().apply {
                addAll(activeNavigationIds)
                addAll(activeVisualCaptureIds)
                addAll(awaitingConfirmationIds)
            }
            activeNavigationIds.clear()
            activeVisualCaptureIds.clear()
            awaitingConfirmationIds.clear()
            hasActiveNavigation = false
            hasActiveVisualCapture = false

            emitted += AutomationLifecycleEvent(
                category = AutomationInterruptCategory.SESSION_REVOKED,
                reason = reason,
                affectedRequestIds = revokedAffected,
                occurredAtElapsedMs = now,
            )
            if (committedMutationIds.isNotEmpty()) {
                emitted += AutomationLifecycleEvent(
                    category = AutomationInterruptCategory.COMMITTED_MUTATION_PRESERVED,
                    reason = reason,
                    affectedRequestIds = committedMutationIds.toSet(),
                    occurredAtElapsedMs = now,
                )
            }
            publishStateLocked()
            emitted
        }
        notifyListeners(events)
        return events
    }

    fun canStartNavigation(): GuardDecision = synchronized(lock) { evaluateNavigationReadinessLocked() }

    fun canStartVisualCapture(): GuardDecision = synchronized(lock) { evaluateVisualCaptureReadinessLocked() }

    fun beginNavigation(requestId: String): GuardDecision {
        require(requestId.isNotBlank()) { "requestId must not be blank" }
        return synchronized(lock) {
            val readiness = evaluateNavigationReadinessLocked()
            if (!readiness.allowed) return@synchronized readiness
            activeNavigationIds.add(requestId)
            hasActiveNavigation = true
            publishStateLocked()
            GuardDecision.Allowed
        }
    }

    fun endNavigation(requestId: String) {
        synchronized(lock) {
            if (activeNavigationIds.remove(requestId)) {
                hasActiveNavigation = activeNavigationIds.isNotEmpty()
                publishStateLocked()
            }
        }
    }

    fun beginVisualCapture(requestId: String): GuardDecision {
        require(requestId.isNotBlank()) { "requestId must not be blank" }
        return synchronized(lock) {
            val readiness = evaluateVisualCaptureReadinessLocked()
            if (!readiness.allowed) return@synchronized readiness
            activeVisualCaptureIds.add(requestId)
            hasActiveVisualCapture = true
            publishStateLocked()
            GuardDecision.Allowed
        }
    }

    fun endVisualCapture(requestId: String) {
        synchronized(lock) {
            if (activeVisualCaptureIds.remove(requestId)) {
                hasActiveVisualCapture = activeVisualCaptureIds.isNotEmpty()
                publishStateLocked()
            }
        }
    }

    fun beginAwaitingUserConfirmation(requestId: String): AutomationLifecycleEvent {
        require(requestId.isNotBlank()) { "requestId must not be blank" }
        val event = synchronized(lock) {
            awaitingConfirmationIds.add(requestId)
            publishStateLocked()
            AutomationLifecycleEvent(
                category = AutomationInterruptCategory.AWAITING_USER_CONFIRMATION,
                reason = REASON_AWAITING_USER_CONFIRMATION,
                affectedRequestIds = setOf(requestId),
                occurredAtElapsedMs = clock.elapsedRealtimeMillis(),
            )
        }
        notifyListeners(listOf(event))
        return event
    }

    fun endAwaitingUserConfirmation(requestId: String) {
        synchronized(lock) {
            if (awaitingConfirmationIds.remove(requestId)) {
                publishStateLocked()
            }
        }
    }

    fun recordCommittedMutation(requestId: String): AutomationLifecycleEvent {
        require(requestId.isNotBlank()) { "requestId must not be blank" }
        val event = synchronized(lock) {
            awaitingConfirmationIds.remove(requestId)
            committedMutationIds.add(requestId)
            publishStateLocked()
            AutomationLifecycleEvent(
                category = AutomationInterruptCategory.COMMITTED_MUTATION_PRESERVED,
                reason = REASON_MUTATION_COMMITTED,
                affectedRequestIds = setOf(requestId),
                occurredAtElapsedMs = clock.elapsedRealtimeMillis(),
            )
        }
        notifyListeners(listOf(event))
        return event
    }

    fun clearCommittedMutation(requestId: String) {
        synchronized(lock) {
            if (committedMutationIds.remove(requestId)) {
                publishStateLocked()
            }
        }
    }

    fun addListener(listener: AutomationLifecycleListener): () -> Unit {
        listeners.addIfAbsent(listener)
        return { listeners.remove(listener) }
    }

    fun removeListener(listener: AutomationLifecycleListener) {
        listeners.remove(listener)
    }

    private inline fun updateEnvironmentFlag(
        current: () -> Boolean,
        apply: () -> Unit,
        shouldInterrupt: Boolean,
        reason: String,
    ): List<AutomationLifecycleEvent> {
        val events = synchronized(lock) {
            val before = current()
            apply()
            if (before == current()) return@synchronized emptyList()
            val emitted = if (shouldInterrupt) {
                interruptCaptureAndNavigationLocked(reason)
            } else {
                emptyList()
            }
            publishStateLocked()
            emitted
        }
        notifyListeners(events)
        return events
    }

    private fun evaluateNavigationReadinessLocked(): GuardDecision = when {
        !isForeground -> GuardDecision.blocked(AutomationInterruptCategory.NAVIGATION_INTERRUPTED, REASON_APP_BACKGROUNDED)
        !hasWindowFocus -> GuardDecision.blocked(AutomationInterruptCategory.NAVIGATION_INTERRUPTED, REASON_WINDOW_FOCUS_LOST)
        isKeyguardLocked -> GuardDecision.blocked(AutomationInterruptCategory.NAVIGATION_INTERRUPTED, REASON_DEVICE_LOCKED)
        !isInteractive -> GuardDecision.blocked(AutomationInterruptCategory.NAVIGATION_INTERRUPTED, REASON_SCREEN_NON_INTERACTIVE)
        else -> GuardDecision.Allowed
    }

    private fun evaluateVisualCaptureReadinessLocked(): GuardDecision = when {
        !isForeground -> GuardDecision.blocked(AutomationInterruptCategory.VISUAL_CAPTURE_INTERRUPTED, REASON_APP_BACKGROUNDED)
        !hasWindowFocus -> GuardDecision.blocked(AutomationInterruptCategory.VISUAL_CAPTURE_INTERRUPTED, REASON_WINDOW_FOCUS_LOST)
        isKeyguardLocked -> GuardDecision.blocked(AutomationInterruptCategory.VISUAL_CAPTURE_INTERRUPTED, REASON_DEVICE_LOCKED)
        !isInteractive -> GuardDecision.blocked(AutomationInterruptCategory.VISUAL_CAPTURE_INTERRUPTED, REASON_SCREEN_NON_INTERACTIVE)
        sensitiveScreenTags.isNotEmpty() -> GuardDecision.blocked(
            AutomationInterruptCategory.VISUAL_CAPTURE_INTERRUPTED,
            "$REASON_SENSITIVE_SCREEN_PREFIX${sensitiveScreenTags.first()}",
        )
        else -> GuardDecision.Allowed
    }

    private fun interruptCaptureAndNavigationLocked(reason: String): List<AutomationLifecycleEvent> {
        val now = clock.elapsedRealtimeMillis()
        val emitted = mutableListOf<AutomationLifecycleEvent>()
        if (activeVisualCaptureIds.isNotEmpty()) {
            emitted += AutomationLifecycleEvent(
                category = AutomationInterruptCategory.VISUAL_CAPTURE_INTERRUPTED,
                reason = reason,
                affectedRequestIds = activeVisualCaptureIds.toSet(),
                occurredAtElapsedMs = now,
            )
            activeVisualCaptureIds.clear()
            hasActiveVisualCapture = false
        }
        if (activeNavigationIds.isNotEmpty()) {
            emitted += AutomationLifecycleEvent(
                category = AutomationInterruptCategory.NAVIGATION_INTERRUPTED,
                reason = reason,
                affectedRequestIds = activeNavigationIds.toSet(),
                occurredAtElapsedMs = now,
            )
            activeNavigationIds.clear()
            hasActiveNavigation = false
        }
        if (awaitingConfirmationIds.isNotEmpty()) {
            emitted += AutomationLifecycleEvent(
                category = AutomationInterruptCategory.AWAITING_USER_CONFIRMATION,
                reason = reason,
                affectedRequestIds = awaitingConfirmationIds.toSet(),
                occurredAtElapsedMs = now,
            )
        }
        if (committedMutationIds.isNotEmpty()) {
            emitted += AutomationLifecycleEvent(
                category = AutomationInterruptCategory.COMMITTED_MUTATION_PRESERVED,
                reason = reason,
                affectedRequestIds = committedMutationIds.toSet(),
                occurredAtElapsedMs = now,
            )
        }
        return emitted
    }

    private fun publishStateLocked() {
        _state.value = AutomationLifecycleState(
            isForeground = isForeground,
            hasWindowFocus = hasWindowFocus,
            isKeyguardLocked = isKeyguardLocked,
            isInteractive = isInteractive,
            sensitiveScreenTags = sensitiveScreenTags.toSet(),
            activeNavigationRequestIds = activeNavigationIds.toSet(),
            activeVisualCaptureRequestIds = activeVisualCaptureIds.toSet(),
            awaitingUserConfirmationRequestIds = awaitingConfirmationIds.toSet(),
            committedMutationRequestIds = committedMutationIds.toSet(),
        )
    }

    private fun notifyListeners(events: List<AutomationLifecycleEvent>) {
        if (events.isEmpty()) return
        for (event in events) {
            for (listener in listeners) {
                listener.onLifecycleEvent(event)
            }
        }
    }

    companion object {
        const val REASON_USER_TOUCH_DOWN: String = "user_touch_down"
        const val REASON_APP_BACKGROUNDED: String = "app_backgrounded"
        const val REASON_WINDOW_FOCUS_LOST: String = "window_focus_lost"
        const val REASON_DEVICE_LOCKED: String = "device_locked"
        const val REASON_SCREEN_NON_INTERACTIVE: String = "screen_non_interactive"
        const val REASON_SENSITIVE_SCREEN_PREFIX: String = "sensitive_screen:"
        const val REASON_AWAITING_USER_CONFIRMATION: String = "awaiting_user_confirmation"
        const val REASON_MUTATION_COMMITTED: String = "mutation_committed"

        fun createForTesting(clock: MonotonicClock): AutomationLifecycleGuard =
            AutomationLifecycleGuard(clock)
    }
}
