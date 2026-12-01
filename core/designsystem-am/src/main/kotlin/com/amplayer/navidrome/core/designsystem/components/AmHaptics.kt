package com.amplayer.navidrome.core.designsystem.components

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * Semantic haptic trigger helpers tuned for Android 15 + X-axis linear motors (e.g. ColorOS
 * O-Haptics), with safe API 29-36 constant fallbacks.
 */
@Immutable
object AmHaptics {
    fun tick(view: View) {
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
        } else {
            HapticFeedbackConstants.CLOCK_TICK
        }
        view.performHapticFeedback(constant)
    }

    fun segmentTick(view: View) {
        val constant = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                HapticFeedbackConstants.SEGMENT_TICK
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                HapticFeedbackConstants.GESTURE_START
            else ->
                HapticFeedbackConstants.CLOCK_TICK
        }
        view.performHapticFeedback(constant)
    }

    fun longPress(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    fun confirm(view: View) {
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.CONTEXT_CLICK
        }
        view.performHapticFeedback(constant)
    }

    fun reject(view: View) {
        val constant = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            HapticFeedbackConstants.REJECT
        } else {
            HapticFeedbackConstants.LONG_PRESS
        }
        view.performHapticFeedback(constant)
    }
}

/**
 * Stable Compose wrapper over [AmHaptics] bound to the current [LocalView].
 */
@Stable
class AmHapticController internal constructor(
    private val view: View,
) {
    fun tick() = AmHaptics.tick(view)
    fun segmentTick() = AmHaptics.segmentTick(view)
    fun longPress() = AmHaptics.longPress(view)
    fun confirm() = AmHaptics.confirm(view)
    fun reject() = AmHaptics.reject(view)
}

@Composable
fun rememberAmHaptics(): AmHapticController {
    val view = LocalView.current
    return remember(view) { AmHapticController(view) }
}
