package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ui.feice.mochi.anim.mochiReduceMotion

/**
 * Response-parameterized spring descriptor matching MeiloX / UIKit 27 bottom-accessory motion.
 */
@Immutable
data class AmResponseSpring(
    val dampingRatio: Float,
    val responseSec: Float,
) {
    fun toSpringSpec(slowMotionFactor: Float = 1.0f): SpringSpec<Float> {
        val omega = (2.0 * PI / responseSec.coerceAtLeast(0.05f)).toFloat()
        val baseStiffness = omega * omega
        val safeSlow = slowMotionFactor.coerceIn(0.05f, 2.0f)
        return spring(
            dampingRatio = dampingRatio.coerceIn(0.2f, 2.0f),
            stiffness = (baseStiffness * safeSlow * safeSlow).coerceAtLeast(0.5f),
            visibilityThreshold = 0.0005f,
        )
    }
}

@Immutable
data class AmMiniChromeFrame(
    val horizontalProgress: Float,
    val verticalProgress: Float,
)

@Immutable
data class AmMiniChromeTransition(
    val intermediate: AmMiniChromeFrame,
    val intermediateSpring: AmResponseSpring,
    val finalSpring: AmResponseSpring,
    val finalDelayMillis: Long,
)

/**
 * Pure Kotlin planner for the MeiloX dual-channel overlapping MiniPlayer chrome morph:
 * - **Collapse (Regular → Inline)**: X/width leads (`0.72 / 0.42s`), then Y+X settles 60ms later (`0.76 / 0.49s`).
 * - **Expand (Inline → Regular)**: Y/height leads (`0.72 / 0.35s`), then X+Y settles 60ms later (`0.72 / 0.42s`).
 * - Short vertical travels (`<= 15dp`) collapse into a single critical `1.0 / 0.35s` spring.
 */
@Immutable
object AmMiniPlayerChromeMath {
    const val FINAL_STAGE_DELAY_MS: Long = 60L
    const val SWIPE_VELOCITY_THRESHOLD_PX: Float = 520f

    fun planTransition(
        compact: Boolean,
        currentModel: AmMiniChromeFrame,
        verticalTravelDp: Dp = 64.dp,
    ): AmMiniChromeTransition {
        val target = if (compact) 1f else 0f
        if (abs(target - currentModel.verticalProgress) * abs(verticalTravelDp.value) <= 15f) {
            val critical = AmResponseSpring(dampingRatio = 1.0f, responseSec = 0.35f)
            return AmMiniChromeTransition(
                intermediate = AmMiniChromeFrame(target, target),
                intermediateSpring = critical,
                finalSpring = critical,
                finalDelayMillis = 0L,
            )
        }
        return if (compact) {
            AmMiniChromeTransition(
                intermediate = AmMiniChromeFrame(
                    horizontalProgress = target,
                    verticalProgress = currentModel.verticalProgress,
                ),
                intermediateSpring = AmResponseSpring(dampingRatio = 0.72f, responseSec = 0.42f),
                finalSpring = AmResponseSpring(dampingRatio = 0.76f, responseSec = 0.49f),
                finalDelayMillis = FINAL_STAGE_DELAY_MS,
            )
        } else {
            AmMiniChromeTransition(
                intermediate = AmMiniChromeFrame(
                    horizontalProgress = currentModel.horizontalProgress,
                    verticalProgress = target,
                ),
                intermediateSpring = AmResponseSpring(dampingRatio = 0.72f, responseSec = 0.35f),
                finalSpring = AmResponseSpring(dampingRatio = 0.72f, responseSec = 0.42f),
                finalDelayMillis = FINAL_STAGE_DELAY_MS,
            )
        }
    }

    /**
     * Resolves MiniPlayer horizontal swipe commit direction: `+1` = next track (swiped left),
     * `-1` = previous track (swiped right), `0` = snap back.
     */
    fun resolveSwipeDirection(
        offsetPx: Float,
        widthPx: Float,
        velocityXPxPerSec: Float,
    ): Int = when {
        widthPx <= 1f || !offsetPx.isFinite() || !velocityXPxPerSec.isFinite() -> 0
        abs(velocityXPxPerSec) >= SWIPE_VELOCITY_THRESHOLD_PX -> if (velocityXPxPerSec < 0f) 1 else -1
        abs(offsetPx) >= widthPx * 0.42f -> if (offsetPx < 0f) 1 else -1
        else -> 0
    }
}

private class ContinuityChannel(initial: Float) {
    val animatable: Animatable<Float, AnimationVector1D> = Animatable(initial)
    private var carriedVelocity: Float = 0f

    suspend fun animateTo(
        target: Float,
        spring: AmResponseSpring,
        slowMotionFactor: Float,
        reduceMotion: Boolean = false,
    ) {
        if (reduceMotion) {
            snapTo(target)
            return
        }
        animatable.animateTo(
            targetValue = target,
            animationSpec = spring.toSpringSpec(slowMotionFactor),
            initialVelocity = carriedVelocity,
        ) {
            carriedVelocity = velocity
        }
        carriedVelocity = 0f
    }

    suspend fun snapTo(target: Float) {
        carriedVelocity = 0f
        animatable.snapTo(target)
    }
}

/**
 * Continuous two-channel spring driver for morphing the floating MiniPlayer between its
 * regular two-tier bar (`0f`) and inline compact bar (`1f`) with velocity continuity on reversal.
 */
@Stable
class AmMiniPlayerChromeState(initialCompact: Boolean) {
    private val initial = if (initialCompact) 1f else 0f
    private val horizontalChannel = ContinuityChannel(initial)
    private val verticalChannel = ContinuityChannel(initial)
    private var model = AmMiniChromeFrame(initial, initial)

    val horizontalProgress: State<Float> = horizontalChannel.animatable.asState()
    val verticalProgress: State<Float> = verticalChannel.animatable.asState()

    val isAnimating: Boolean
        get() = horizontalChannel.animatable.isRunning || verticalChannel.animatable.isRunning

    suspend fun update(
        compact: Boolean,
        snapImmediately: Boolean,
        verticalTravelDp: Dp,
        slowMotionFactor: Float = 1.0f,
        reduceMotion: Boolean = false,
    ) {
        val target = if (compact) 1f else 0f
        if (snapImmediately || reduceMotion) {
            model = AmMiniChromeFrame(target, target)
            horizontalChannel.snapTo(target)
            verticalChannel.snapTo(target)
            return
        }
        val plan = AmMiniPlayerChromeMath.planTransition(
            compact = compact,
            currentModel = model,
            verticalTravelDp = verticalTravelDp,
        )
        model = AmMiniChromeFrame(target, target)
        coroutineScope {
            launch {
                horizontalChannel.animateTo(
                    plan.intermediate.horizontalProgress,
                    plan.intermediateSpring,
                    slowMotionFactor,
                    reduceMotion,
                )
            }
            launch {
                verticalChannel.animateTo(
                    plan.intermediate.verticalProgress,
                    plan.intermediateSpring,
                    slowMotionFactor,
                    reduceMotion,
                )
            }
            if (plan.finalDelayMillis > 0L) {
                delay((plan.finalDelayMillis / slowMotionFactor.coerceIn(0.25f, 2f)).toLong())
                launch {
                    horizontalChannel.animateTo(
                        target,
                        plan.finalSpring,
                        slowMotionFactor,
                        reduceMotion,
                    )
                }
                launch {
                    verticalChannel.animateTo(
                        target,
                        plan.finalSpring,
                        slowMotionFactor,
                        reduceMotion,
                    )
                }
            }
        }
    }
}

@Composable
fun rememberAmMiniPlayerChromeState(
    compact: Boolean,
    snapImmediately: Boolean = false,
    verticalTravelDp: Dp = 64.dp,
    slowMotionFactor: Float = 1.0f,
    reduceMotion: Boolean = false,
): AmMiniPlayerChromeState {
    val state = remember { AmMiniPlayerChromeState(initialCompact = compact) }
    val systemReduceMotion = mochiReduceMotion()
    val effectiveReduceMotion = reduceMotion || systemReduceMotion
    LaunchedEffect(
        compact,
        snapImmediately,
        verticalTravelDp,
        slowMotionFactor,
        effectiveReduceMotion,
    ) {
        state.update(
            compact = compact,
            snapImmediately = snapImmediately,
            verticalTravelDp = verticalTravelDp,
            slowMotionFactor = slowMotionFactor,
            reduceMotion = effectiveReduceMotion,
        )
    }
    return state
}
