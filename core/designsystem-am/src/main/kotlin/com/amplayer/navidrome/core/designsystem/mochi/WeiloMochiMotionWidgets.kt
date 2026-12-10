package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonBehavior
import ui.feice.mochi.basic.MochiButtonColors
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonGroup
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.effect.content.MochiCounterText
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiIcon
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.utils.rememberMochiHaptics

private const val StepperRepeatDelayMs = 500L
private const val StepperRepeatStartMs = 180f
private const val StepperRepeatMinMs = 40f
private const val StepperRepeatDecayFactor = 0.86f

/**
 * WeiloX-themed stepper wrapping Mochi's [MochiButtonGroup] metaball capsule pair,
 * [MochiCounterText] rolling digits, haptic ticks, and iOS-style accelerating long-press repeat
 * (`500ms` hold -> `180ms..40ms` exponential ramp), with full [onDarkGlass] contrast support.
 */
@Composable
fun WeiloMochiStepper(
    value: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    range: IntRange = 0..Int.MAX_VALUE,
    step: Int = 1,
    showValue: Boolean = true,
    onDarkGlass: Boolean = false,
    yieldToScroll: Boolean = true,
    buttonWidth: Dp = 46.dp,
    buttonHeight: Dp = 34.dp,
    buttonSpacing: Dp = 2.dp,
    valueStyle: TextStyle = MochiTheme.textStyles.body,
    valueColor: Color = Color.Unspecified,
    format: (Long) -> String = { it.toString() },
    colors: MochiButtonColors = weiloMochiButtonColors(
        style = MochiButtonStyle.Tonal,
        onDarkGlass = onDarkGlass,
    ),
    minusContentDescription: String? = null,
    plusContentDescription: String? = null,
    minusTestTag: String? = null,
    plusTestTag: String? = null,
    valueTestTag: String? = null,
) {
    val current by rememberUpdatedState(value)
    val onChange by rememberUpdatedState(onValueChange)
    val haptics = rememberMochiHaptics()

    fun bump(sign: Int): Boolean {
        if (range.isEmpty() || step <= 0) return false
        val next = (current.toLong() + sign.toLong() * step)
            .coerceIn(range.first.toLong(), range.last.toLong())
            .toInt()
        if (next == current) return false
        haptics.tick()
        onChange(next)
        return true
    }

    val resolvedValueColor = when {
        valueColor != Color.Unspecified -> valueColor
        onDarkGlass -> Color.White
        else -> MochiTheme.colorScheme.onSurface
    }

    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        if (showValue) {
            MochiCounterText(
                value = value.toLong(),
                color = resolvedValueColor,
                style = valueStyle,
                format = format,
                modifier = if (valueTestTag != null) Modifier.testTag(valueTestTag) else Modifier,
            )
            Spacer(Modifier.width(12.dp))
        }
        MochiButtonGroup(
            spacing = buttonSpacing,
        ) {
            WeiloMochiStepperHalf(
                enabled = enabled && !range.isEmpty() && value > range.first,
                plus = false,
                colors = colors,
                yieldToScroll = yieldToScroll,
                buttonWidth = buttonWidth,
                buttonHeight = buttonHeight,
                contentDescription = minusContentDescription,
                testTag = minusTestTag,
                onStep = { bump(-1) },
            )
            WeiloMochiStepperHalf(
                enabled = enabled && !range.isEmpty() && value < range.last,
                plus = true,
                colors = colors,
                yieldToScroll = yieldToScroll,
                buttonWidth = buttonWidth,
                buttonHeight = buttonHeight,
                contentDescription = plusContentDescription,
                testTag = plusTestTag,
                onStep = { bump(1) },
            )
        }
    }
}

/**
 * Reusable [MochiButton] with iOS-style accelerating long-press repeat (`500ms` delay ->
 * `180ms..40ms` decay) designed to participate directly in a [MochiButtonGroup].
 *
 * [onStep] returns `true` while further steps remain available and `false` once a bound is reached,
 * immediately stopping background repeat without extra clicks on release.
 */
@Composable
fun WeiloMochiRepeatStepperButton(
    onStep: () -> Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: MochiButtonStyle = MochiButtonStyle.Tonal,
    onDarkGlass: Boolean = false,
    yieldToScroll: Boolean = true,
    cornerRadius: Dp? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    minHeight: Dp = 34.dp,
    colors: MochiButtonColors = weiloMochiButtonColors(
        style = style,
        onDarkGlass = onDarkGlass,
    ),
    behavior: MochiButtonBehavior = remember(yieldToScroll) {
        MochiButtonDefaults.behavior(maxGrow = 3.dp, yieldToScroll = yieldToScroll)
    },
    content: @Composable RowScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentStep by rememberUpdatedState(onStep)
    val held = remember { BooleanArray(1) }

    MochiButton(
        onClick = {
            if (held[0]) {
                held[0] = false
            } else {
                currentStep()
            }
        },
        modifier = modifier.pointerInput(enabled, yieldToScroll) {
            if (!enabled) return@pointerInput
            val slop = viewConfiguration.touchSlop
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                held[0] = false
                val job = scope.launch {
                    delay(StepperRepeatDelayMs)
                    held[0] = true
                    var interval = StepperRepeatStartMs
                    while (currentStep()) {
                        delay(interval.toLong())
                        interval = max(StepperRepeatMinMs, interval * StepperRepeatDecayFactor)
                    }
                }
                try {
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        if ((ch.position - down.position).getDistance() > slop) break
                        if (yieldToScroll) {
                            val final = awaitPointerEvent(PointerEventPass.Final)
                            val finalChange = final.changes.firstOrNull { it.id == down.id } ?: break
                            if (!finalChange.pressed || finalChange.isConsumed) break
                        }
                    }
                } finally {
                    job.cancel()
                }
            }
        },
        enabled = enabled,
        style = style,
        colors = colors,
        cornerRadius = cornerRadius,
        contentPadding = contentPadding,
        minHeight = minHeight,
        behavior = behavior,
        content = content,
    )
}

@Composable
private fun WeiloMochiStepperHalf(
    enabled: Boolean,
    plus: Boolean,
    colors: MochiButtonColors,
    yieldToScroll: Boolean,
    buttonWidth: Dp,
    buttonHeight: Dp,
    contentDescription: String?,
    testTag: String?,
    onStep: () -> Boolean,
) {
    val buttonModifier = Modifier
        .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
        .then(
            if (contentDescription != null) {
                Modifier.semantics { this.contentDescription = contentDescription }
            } else {
                Modifier
            },
        )
    WeiloMochiRepeatStepperButton(
        onStep = onStep,
        modifier = buttonModifier,
        enabled = enabled,
        style = MochiButtonStyle.Tonal,
        yieldToScroll = yieldToScroll,
        contentPadding = PaddingValues(0.dp),
        minHeight = buttonHeight,
        colors = colors,
    ) {
        val tint = LocalContentColor.current
        MochiIcon(
            key = if (plus) "control.plus" else "control.minus",
            modifier = Modifier.size(width = buttonWidth, height = buttonHeight),
            tint = tint,
        ) { slot ->
            Spacer(
                slot.drawBehind {
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val r = 6.dp.toPx()
                    val w = 2.dp.toPx()
                    drawLine(tint, c - Offset(r, 0f), c + Offset(r, 0f), w, StrokeCap.Round)
                    if (plus) drawLine(tint, c - Offset(0f, r), c + Offset(0f, r), w, StrokeCap.Round)
                },
            )
        }
    }
}
