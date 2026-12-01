package com.amplayer.navidrome.core.liquidglass.physics

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import kotlin.math.hypot

/**
 * Attaches scroll-safe interactive press/drag/rebound gesture handling + single-fire click +
 * TalkBack/Compose UI test accessibility semantics (`Role.Button` / `Role.Tab`) to a Liquid Glass
 * button container.
 *
 * Uses [com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassEnvironment.onConfirmHaptic]
 * when provided, or falls back cleanly to Android's native `CONFIRM`/`CONTEXT_CLICK` haptic on
 * [LocalView].
 */
@Composable
fun Modifier.liquidButtonGesture(
    state: LiquidButtonState,
    enabled: Boolean,
    allowVerticalScrollYield: Boolean = true,
    role: Role = Role.Button,
    contentDescription: String? = null,
    onClick: () -> Unit,
): Modifier {
    val view = LocalView.current
    val customConfirmHaptic = LocalLiquidGlassEnvironment.current.onConfirmHaptic
    val currentHaptic by rememberUpdatedState(customConfirmHaptic)
    val currentOnClick by rememberUpdatedState(onClick)
    val currentEnabled by rememberUpdatedState(enabled)

    fun fireConfirmHaptic() {
        val custom = currentHaptic
        if (custom != null) {
            custom()
        } else {
            performDefaultConfirmHaptic(view)
        }
    }

    return this
        .semantics(mergeDescendants = true) {
            this.role = role
            if (contentDescription != null) {
                this.contentDescription = contentDescription
            }
            if (!enabled) {
                disabled()
            }
            onClick(label = contentDescription) {
                if (currentEnabled) {
                    fireConfirmHaptic()
                    currentOnClick()
                    true
                } else {
                    false
                }
            }
        }
        .pointerInput(state, allowVerticalScrollYield) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (!currentEnabled) return@awaitEachGesture

                val downTime = down.uptimeMillis
                val downPos = down.position
                state.onPressDown(downPos)

                var resolution = GestureResolution.UNDECIDED
                var cancelled = false
                var maxDist = 0f

                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: run {
                            cancelled = true
                            break
                        }
                        if (change.isConsumed && resolution != GestureResolution.LOCK_GLASS_DRAG) {
                            cancelled = true
                            break
                        }
                        if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                            val upDelta = change.position - downPos
                            val upDist = hypot(upDelta.x.toDouble(), upDelta.y.toDouble()).toFloat()
                            if (upDist > maxDist) maxDist = upDist
                            val isTapRelease = !cancelled &&
                                resolution == GestureResolution.UNDECIDED &&
                                maxDist < viewConfiguration.touchSlop
                            if (resolution == GestureResolution.LOCK_GLASS_DRAG || (isTapRelease && currentEnabled)) {
                                change.consume()
                            }
                            break
                        }

                        val delta = change.position - downPos
                        val dist = hypot(delta.x.toDouble(), delta.y.toDouble()).toFloat()
                        if (dist > maxDist) maxDist = dist
                        val elapsedMs = (change.uptimeMillis - downTime).coerceAtLeast(0L)

                        if (resolution == GestureResolution.UNDECIDED) {
                            resolution = LiquidTouchMath.resolveDragOrScroll(
                                dxPx = delta.x,
                                dyPx = delta.y,
                                touchSlopPx = viewConfiguration.touchSlop,
                                elapsedMs = elapsedMs,
                                allowVerticalScrollYield = allowVerticalScrollYield,
                            )
                            if (resolution == GestureResolution.YIELD_TO_SCROLL) {
                                cancelled = true
                                break
                            }
                        }

                        if (resolution == GestureResolution.LOCK_GLASS_DRAG) {
                            change.consume()
                            state.onDragMove(
                                pointerPosition = change.position,
                                deltaFromDown = delta,
                                elapsedSinceDownMs = elapsedMs,
                            )
                        } else {
                            state.onPressMoveWithinSlop(
                                pointerPosition = change.position,
                                deltaFromDown = delta,
                            )
                        }
                    }
                } finally {
                    state.onReleaseOrCancel()
                }

                val isCleanTap = !cancelled &&
                    resolution == GestureResolution.UNDECIDED &&
                    maxDist < viewConfiguration.touchSlop
                if (isCleanTap && currentEnabled) {
                    fireConfirmHaptic()
                    currentOnClick()
                }
            }
        }
}

private fun performDefaultConfirmHaptic(view: View) {
    val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        HapticFeedbackConstants.CONFIRM
    } else {
        HapticFeedbackConstants.CONTEXT_CLICK
    }
    view.performHapticFeedback(constant)
}
