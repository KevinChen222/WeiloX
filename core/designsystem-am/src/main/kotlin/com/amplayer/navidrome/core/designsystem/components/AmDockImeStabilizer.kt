package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.offset
import kotlin.math.roundToInt

/**
 * Layout-phase IME lift stabilizer preventing transient 1–2 frame downward bounces when the soft
 * keyboard opens and focus/layout settles, while allowing immediate downward tracking once settled
 * or when search input exits.
 */
internal class DockImeLiftStabilizer(
    private val settleHoldMs: Long = DEFAULT_SETTLE_HOLD_MS,
    private val riseGuardMs: Long = DEFAULT_RISE_GUARD_MS,
    private val maxTransientDipFrames: Int = DEFAULT_MAX_TRANSIENT_DIP_FRAMES,
) {
    private enum class Phase {
        IDLE,
        RISING,
        SETTLED_OPEN,
        CLOSING,
    }

    private var phase: Phase = Phase.IDLE
    private var lastFocusToken: Int = Int.MIN_VALUE
    private var lastRiseMs: Long = 0L
    private var consecutiveOppositeFrames: Int = 0

    var currentLiftPx: Int = 0
        private set

    fun reset() {
        phase = Phase.IDLE
        currentLiftPx = 0
        consecutiveOppositeFrames = 0
        lastRiseMs = 0L
    }

    fun stabilize(
        rawLiftPx: Int,
        isSearchActive: Boolean,
        focusRequestToken: Int,
        nowUptimeMs: Long,
    ): Int {
        if (!isSearchActive) {
            lastFocusToken = focusRequestToken
            reset()
            return 0
        }
        val safeRaw = rawLiftPx.coerceAtLeast(0)
        if (focusRequestToken != lastFocusToken) {
            lastFocusToken = focusRequestToken
            if (safeRaw >= currentLiftPx) {
                phase = Phase.RISING
                currentLiftPx = safeRaw
                lastRiseMs = nowUptimeMs
                consecutiveOppositeFrames = 0
                return currentLiftPx
            }
            phase = Phase.RISING
            lastRiseMs = nowUptimeMs
            consecutiveOppositeFrames = 0
        }

        when (phase) {
            Phase.IDLE -> {
                if (safeRaw > 0) {
                    phase = Phase.RISING
                    currentLiftPx = safeRaw
                    lastRiseMs = nowUptimeMs
                    consecutiveOppositeFrames = 0
                } else {
                    currentLiftPx = 0
                }
            }

            Phase.RISING -> {
                when {
                    safeRaw > currentLiftPx -> {
                        currentLiftPx = safeRaw
                        lastRiseMs = nowUptimeMs
                        consecutiveOppositeFrames = 0
                    }

                    safeRaw == currentLiftPx -> {
                        consecutiveOppositeFrames = 0
                        if (currentLiftPx > 0 && nowUptimeMs - lastRiseMs >= settleHoldMs) {
                            phase = Phase.SETTLED_OPEN
                        }
                    }

                    else -> {
                        consecutiveOppositeFrames += 1
                        val withinRiseGuard = nowUptimeMs - lastRiseMs < riseGuardMs
                        if (withinRiseGuard && consecutiveOppositeFrames <= maxTransientDipFrames) {
                            return currentLiftPx
                        }
                        phase = if (safeRaw == 0) Phase.IDLE else Phase.CLOSING
                        currentLiftPx = safeRaw
                        consecutiveOppositeFrames = 0
                    }
                }
            }

            Phase.SETTLED_OPEN -> {
                when {
                    safeRaw > currentLiftPx -> {
                        phase = Phase.RISING
                        currentLiftPx = safeRaw
                        lastRiseMs = nowUptimeMs
                        consecutiveOppositeFrames = 0
                    }

                    safeRaw < currentLiftPx -> {
                        phase = if (safeRaw == 0) Phase.IDLE else Phase.CLOSING
                        currentLiftPx = safeRaw
                        consecutiveOppositeFrames = 0
                    }

                    else -> Unit
                }
            }

            Phase.CLOSING -> {
                when {
                    safeRaw <= 0 -> {
                        reset()
                    }

                    safeRaw <= currentLiftPx -> {
                        currentLiftPx = safeRaw
                        consecutiveOppositeFrames = 0
                    }

                    else -> {
                        consecutiveOppositeFrames += 1
                        if (consecutiveOppositeFrames <= maxTransientDipFrames) {
                            return currentLiftPx
                        }
                        phase = Phase.RISING
                        currentLiftPx = safeRaw
                        lastRiseMs = nowUptimeMs
                        consecutiveOppositeFrames = 0
                    }
                }
            }
        }
        return currentLiftPx
    }

    companion object {
        internal const val DEFAULT_SETTLE_HOLD_MS: Long = 120L
        internal const val DEFAULT_RISE_GUARD_MS: Long = 450L
        internal const val DEFAULT_MAX_TRANSIENT_DIP_FRAMES: Int = 2
    }
}

/**
 * Layout-phase placement modifier for the 4-state Search dock capsules so spring updates to left
 * tab collapse and right close button reveal never recompose `AmSplitGlassBottomDock` or its
 * `BasicTextField` during IME animation.
 */
internal fun Modifier.placeSplitDockCapsulePx(
    readStartPx: () -> Float,
    readWidthPx: () -> Float,
    readHeightPx: () -> Float,
): Modifier = this
    .offset {
        IntOffset(x = readStartPx().roundToInt(), y = 0)
    }
    .layout { measurable, _ ->
        val w = readWidthPx().roundToInt().coerceAtLeast(1)
        val h = readHeightPx().roundToInt().coerceAtLeast(1)
        val placeable = measurable.measure(Constraints.fixed(w, h))
        layout(w, h) { placeable.place(0, 0) }
    }
