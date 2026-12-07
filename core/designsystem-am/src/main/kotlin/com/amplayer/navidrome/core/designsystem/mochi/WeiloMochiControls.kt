package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.focused
import androidx.compose.ui.semantics.insertTextAtCursor
import androidx.compose.ui.semantics.isEditable
import androidx.compose.ui.semantics.requestFocus
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setText
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmHaptics
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.basic.MochiActivityIndicator
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonBehavior
import ui.feice.mochi.basic.MochiButtonColors
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiCheckboxColors
import ui.feice.mochi.basic.MochiDialogDefaults
import ui.feice.mochi.basic.MochiDialogTextField
import ui.feice.mochi.basic.MochiProgressBar
import ui.feice.mochi.basic.MochiProgressDefaults
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.MochiSlider
import ui.feice.mochi.basic.MochiSliderColors
import ui.feice.mochi.basic.MochiSliderDefaults
import ui.feice.mochi.basic.MochiStepSlider
import ui.feice.mochi.basic.MochiStepSliderColors
import ui.feice.mochi.basic.MochiStepSliderDefaults
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.basic.MochiSwitchColors
import ui.feice.mochi.basic.MochiSwitchDefaults
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.basic.MochiTextFieldColors
import ui.feice.mochi.basic.MochiTextFieldDefaults
import ui.feice.mochi.effect.elastic.MochiPressDefaults
import ui.feice.mochi.effect.elastic.mochiPressDeform
import ui.feice.mochi.effect.glow.MochiGlowDefaults
import ui.feice.mochi.effect.glow.mochiPressGlow
import ui.feice.mochi.effect.glow.rememberMochiGlowState
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.LocalContentColor
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.utils.MochiHapticProfile
import ui.feice.mochi.utils.rememberMochiHaptics

/** iOS 26 system green switch active track for Light theme (`#34C759`). */
val WeiloSwitchGreenLight: Color = Color(0xFF34C759)

/** iOS 26 system green switch active track for Dark, OLED, and dark translucent glass (`#30D158`). */
val WeiloSwitchGreenDark: Color = Color(0xFF30D158)

private val WeiloOledDialogFieldContainerColor: Color = Color(0xFF1E1E22)

/**
 * Resolved colors for [WeiloMochiProgressBar] and [WeiloMochiProgressRing].
 */
@Immutable
data class WeiloMochiProgressColors(
    val color: Color,
    val trackColor: Color,
)

/**
 * Resolved colors for [WeiloMochiRadioRow].
 */
@Immutable
data class WeiloMochiRadioColors(
    val checkbox: MochiCheckboxColors,
    val title: Color,
    val subtitle: Color,
    val pressTint: Color,
)

/**
 * Pure helper resolving [MochiSwitchColors] with iOS 26 system green (`#34C759` Light / `#30D158`
 * Dark & `onDarkGlass`) by default, optional WeiloX brand red via [useBrandAccent], and high-contrast
 * inactive tracks on dark translucent glass sheets.
 */
fun resolveWeiloMochiSwitchColors(
    base: MochiSwitchColors,
    amColors: AmColors,
    onDarkGlass: Boolean = false,
    useBrandAccent: Boolean = false,
): MochiSwitchColors {
    val checkedTrack = when {
        useBrandAccent && onDarkGlass -> AmDarkColors.brandPrimary
        useBrandAccent -> amColors.brandPrimary
        amColors.isDark || onDarkGlass -> WeiloSwitchGreenDark
        else -> WeiloSwitchGreenLight
    }
    return base.copy(
        checkedTrack = checkedTrack,
        uncheckedTrack = if (onDarkGlass) Color.White.copy(alpha = 0.26f) else base.uncheckedTrack,
        thumb = if (onDarkGlass) Color.White else base.thumb,
    )
}

/**
 * Pure helper resolving [MochiSliderColors] with WeiloX brand red active track and high-contrast
 * dark translucent glass tracks/ticks when [onDarkGlass] is `true`.
 */
fun resolveWeiloMochiSliderColors(
    base: MochiSliderColors,
    amColors: AmColors,
    onDarkGlass: Boolean = false,
): MochiSliderColors = base.copy(
    activeTrack = if (onDarkGlass) AmDarkColors.brandPrimary else amColors.brandPrimary,
    inactiveTrack = if (onDarkGlass) Color.White.copy(alpha = 0.24f) else base.inactiveTrack,
    thumb = if (onDarkGlass) Color.White else base.thumb,
    tick = if (onDarkGlass) Color.White.copy(alpha = 0.48f) else base.tick,
)

/**
 * Pure helper resolving [MochiStepSliderColors] aligned with WeiloX brand red fill, OLED card
 * depth, and optional dark-glass surface contrast.
 */
fun resolveWeiloMochiStepSliderColors(
    base: MochiStepSliderColors,
    amColors: AmColors,
    onDarkGlass: Boolean = false,
): MochiStepSliderColors = base.copy(
    container = when {
        onDarkGlass -> Color.White.copy(alpha = 0.14f)
        amColors.isOled -> WeiloOledCardSurfaceColor
        else -> base.container
    },
    fill = if (onDarkGlass) AmDarkColors.brandPrimary else amColors.brandPrimary,
    tick = if (onDarkGlass) Color.White.copy(alpha = 0.30f) else base.tick,
)

/**
 * Pure helper resolving [MochiTextFieldColors] with WeiloX brand cursor/error tokens and
 * dark-glass legibility for translucent player/DSP sheets.
 */
fun resolveWeiloMochiTextFieldColors(
    base: MochiTextFieldColors,
    amColors: AmColors,
    onDarkGlass: Boolean = false,
    isDialogSurface: Boolean = false,
): MochiTextFieldColors {
    if (onDarkGlass) {
        return MochiTextFieldColors(
            container = Color.White.copy(alpha = 0.12f),
            content = Color.White,
            placeholder = Color.White.copy(alpha = 0.56f),
            cursor = AmDarkColors.brandPrimary,
            icon = Color.White.copy(alpha = 0.72f),
            error = AmDarkColors.destructive,
            errorContainer = AmDarkColors.destructive.copy(alpha = 0.20f),
            supporting = Color.White.copy(alpha = 0.68f),
        )
    }
    return base.copy(
        container = if (isDialogSurface && amColors.isOled) {
            WeiloOledDialogFieldContainerColor
        } else {
            base.container
        },
        cursor = amColors.brandPrimary,
        error = amColors.destructive,
        errorContainer = amColors.destructive.copy(alpha = 0.12f),
    )
}

/**
 * Pure helper resolving progress bar / ring colors for standard theme surfaces and dark glass.
 */
fun resolveWeiloMochiProgressColors(
    amColors: AmColors,
    onDarkGlass: Boolean = false,
): WeiloMochiProgressColors {
    val active = if (onDarkGlass) AmDarkColors.brandPrimary else amColors.brandPrimary
    val track = if (onDarkGlass) {
        Color.White.copy(alpha = 0.22f)
    } else {
        active.copy(alpha = active.alpha * MochiProgressDefaults.TrackAlpha)
    }
    return WeiloMochiProgressColors(color = active, trackColor = track)
}

/**
 * Pure helper resolving [WeiloMochiRadioColors] for Light, Dark, OLED, and dark-glass sheets.
 */
fun resolveWeiloMochiRadioColors(
    amColors: AmColors,
    onDarkGlass: Boolean = false,
): WeiloMochiRadioColors {
    if (onDarkGlass) {
        return WeiloMochiRadioColors(
            checkbox = MochiCheckboxColors(
                checked = AmDarkColors.brandPrimary,
                checkmark = Color.White,
                ring = Color.White.copy(alpha = 0.45f),
            ),
            title = Color.White,
            subtitle = Color.White.copy(alpha = 0.68f),
            pressTint = Color.White,
        )
    }
    return WeiloMochiRadioColors(
        checkbox = MochiCheckboxColors(
            checked = amColors.brandPrimary,
            checkmark = amColors.onBrandPrimary,
            ring = amColors.labelTertiary,
        ),
        title = amColors.labelPrimary,
        subtitle = amColors.labelSecondary,
        pressTint = amColors.labelPrimary,
    )
}

internal fun applyWeiloTextInputMutation(
    current: String,
    inserted: String,
    maxLength: Int?,
): String {
    val combined = current + inserted
    return if (maxLength != null) combined.take(maxLength.coerceAtLeast(0)) else combined
}

internal fun clampWeiloTextReplacement(
    replacement: String,
    maxLength: Int?,
): String = if (maxLength != null) replacement.take(maxLength.coerceAtLeast(0)) else replacement

/**
 * WeiloX-branded thin wrapper over [MochiButton] (G2 `MochiContinuity` geometry, elastic press
 * deformation, and finger-tracking luminance highlight).
 *
 * - Automatically uses `AmTheme.colors.brandText` on `Outlined` / `Text` styles for WCAG AA light
 *   contrast while keeping `AmTheme.colors.brandPrimary` on `Filled` / `ProminentGlass` surfaces.
 * - Set [yieldToScroll] to `true` when placed inside scrolling forms or lists so vertical drags
 *   never trigger accidental clicks.
 */
@Composable
fun WeiloMochiButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: MochiButtonStyle = MochiButtonStyle.Filled,
    destructive: Boolean = false,
    yieldToScroll: Boolean = false,
    hapticOnClick: Boolean = false,
    cornerRadius: Dp? = null,
    contentPadding: PaddingValues = MochiButtonDefaults.ContentPadding,
    minHeight: Dp = MochiButtonDefaults.Height,
    colors: MochiButtonColors = weiloMochiButtonColors(style = style, destructive = destructive),
    behavior: MochiButtonBehavior = remember(yieldToScroll) {
        MochiButtonDefaults.behavior(yieldToScroll = yieldToScroll)
    },
    content: @Composable RowScope.() -> Unit,
) {
    val view = LocalView.current
    val wrappedOnClick = remember(onClick, hapticOnClick, view) {
        {
            if (hapticOnClick) {
                AmHaptics.confirm(view)
            }
            onClick()
        }
    }
    MochiButton(
        onClick = wrappedOnClick,
        modifier = modifier,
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

/**
 * Resolves [MochiButtonColors] aligned with WeiloX brand red, AA text contrast (`brandText`),
 * and destructive semantics.
 */
@Composable
fun weiloMochiButtonColors(
    style: MochiButtonStyle = MochiButtonStyle.Filled,
    destructive: Boolean = false,
): MochiButtonColors {
    val base = MochiButtonDefaults.colors(style)
    val amColors = AmTheme.colors
    return remember(base, amColors, style, destructive) {
        when {
            destructive && (style == MochiButtonStyle.Filled || style == MochiButtonStyle.ProminentGlass) ->
                base.copy(container = amColors.destructive, content = amColors.onBrandPrimary)

            destructive ->
                base.copy(
                    content = amColors.destructive,
                    pressedContainer = amColors.destructive.copy(alpha = 0.12f),
                    glow = amColors.destructive.copy(alpha = 0.20f),
                )

            style == MochiButtonStyle.Outlined || style == MochiButtonStyle.Text ->
                base.copy(
                    content = amColors.brandText,
                    pressedContainer = amColors.brandPrimary.copy(alpha = 0.10f),
                    glow = amColors.brandPrimary.copy(alpha = 0.18f),
                )

            else -> base
        }
    }
}

/**
 * WeiloX-branded thin wrapper over iOS 26 [MochiSwitch] (`64x28dp` track + `38x24dp` G2 capsule
 * thumb, elastic stretch, and midpoint haptic tick).
 *
 * Uses iOS 26 system green active track (`#34C759` Light / `#30D158` Dark & `onDarkGlass`).
 * Set [onDarkGlass] to `true` inside dark translucent sheets (such as `HifiDspSheet` or
 * `PlayerExtrasSheet`) so the unchecked track stays crisp over dark blurred album art.
 */
@Composable
fun WeiloMochiSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onDarkGlass: Boolean = false,
    useBrandAccent: Boolean = false,
    gel: Float = 0.6f,
    hapticProfile: MochiHapticProfile = MochiHapticProfile.IosLike,
    colors: MochiSwitchColors = weiloMochiSwitchColors(
        onDarkGlass = onDarkGlass,
        useBrandAccent = useBrandAccent,
    ),
) {
    MochiSwitch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = colors,
        gel = gel,
        hapticProfile = hapticProfile,
    )
}

/**
 * Resolves [MochiSwitchColors] keeping iOS 26 system green (`#34C759` Light / `#30D158` Dark &
 * `onDarkGlass`) by default, or WeiloX brand red when [useBrandAccent] is requested, and raising
 * unchecked track legibility on dark glass overlays.
 */
@Composable
fun weiloMochiSwitchColors(
    onDarkGlass: Boolean = false,
    useBrandAccent: Boolean = false,
): MochiSwitchColors {
    val base = MochiSwitchDefaults.colors()
    val amColors = AmTheme.colors
    return remember(base, amColors, onDarkGlass, useBrandAccent) {
        resolveWeiloMochiSwitchColors(
            base = base,
            amColors = amColors,
            onDarkGlass = onDarkGlass,
            useBrandAccent = useBrandAccent,
        )
    }
}

/**
 * WeiloX-branded thin wrapper over iOS 26 [MochiSlider] (relative touch tracking, vertical scroll
 * yielding, end-stop rubber banding, optional center [origin], and magnetic [detents] haptics).
 */
@Composable
fun WeiloMochiSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    origin: Float? = null,
    detents: List<Float> = emptyList(),
    onValueChangeFinished: (() -> Unit)? = null,
    onDarkGlass: Boolean = false,
    gel: Float = 0.6f,
    hapticProfile: MochiHapticProfile = MochiHapticProfile.IosLike,
    colors: MochiSliderColors = weiloMochiSliderColors(onDarkGlass = onDarkGlass),
) {
    MochiSlider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        origin = origin,
        detents = detents,
        onValueChangeFinished = onValueChangeFinished,
        colors = colors,
        gel = gel,
        hapticProfile = hapticProfile,
    )
}

/**
 * Resolves [MochiSliderColors] with WeiloX brand red active track and optional dark-glass contrast.
 */
@Composable
fun weiloMochiSliderColors(onDarkGlass: Boolean = false): MochiSliderColors {
    val base = MochiSliderDefaults.colors()
    val amColors = AmTheme.colors
    return remember(base, amColors, onDarkGlass) {
        resolveWeiloMochiSliderColors(
            base = base,
            amColors = amColors,
            onDarkGlass = onDarkGlass,
        )
    }
}

/**
 * WeiloX-branded thin wrapper over iOS 26 [MochiStepSlider] (`56dp` concentric G2 capsule step bar
 * with tap-to-jump and per-step haptic ticks).
 */
@Composable
fun WeiloMochiStepSlider(
    value: Int,
    onValueChange: (Int) -> Unit,
    count: Int,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onDarkGlass: Boolean = false,
    colors: MochiStepSliderColors = weiloMochiStepSliderColors(onDarkGlass = onDarkGlass),
) {
    MochiStepSlider(
        value = value,
        onValueChange = onValueChange,
        count = count,
        modifier = modifier,
        enabled = enabled,
        colors = colors,
    )
}

/**
 * Resolves [MochiStepSliderColors] aligned with WeiloX brand red fill and active theme surface.
 */
@Composable
fun weiloMochiStepSliderColors(onDarkGlass: Boolean = false): MochiStepSliderColors {
    val base = MochiStepSliderDefaults.colors()
    val amColors = AmTheme.colors
    return remember(base, amColors, onDarkGlass) {
        resolveWeiloMochiStepSliderColors(
            base = base,
            amColors = amColors,
            onDarkGlass = onDarkGlass,
        )
    }
}

/**
 * Resolves [MochiTextFieldColors] with WeiloX brand red caret/selection, destructive error state,
 * and optional dark translucent glass contrast.
 */
@Composable
fun weiloMochiTextFieldColors(onDarkGlass: Boolean = false): MochiTextFieldColors {
    val base = MochiTextFieldDefaults.colors()
    val amColors = AmTheme.colors
    return remember(base, amColors, onDarkGlass) {
        resolveWeiloMochiTextFieldColors(
            base = base,
            amColors = amColors,
            onDarkGlass = onDarkGlass,
            isDialogSurface = false,
        )
    }
}

/**
 * Resolves [MochiTextFieldColors] tuned for modal dialogs (matching [MochiDialogTextField] button
 * surface contrast across Light, Dark, OLED Black, and dark-glass overlays).
 */
@Composable
fun weiloMochiDialogTextFieldColors(onDarkGlass: Boolean = false): MochiTextFieldColors {
    val container = MochiTheme.colorScheme.run {
        if (isDark) surfaceContainerHighest else surfaceContainerHigh
    }
    val base = MochiTextFieldDefaults.colors(container = container)
    val amColors = AmTheme.colors
    return remember(base, amColors, onDarkGlass) {
        resolveWeiloMochiTextFieldColors(
            base = base,
            amColors = amColors,
            onDarkGlass = onDarkGlass,
            isDialogSurface = true,
        )
    }
}

/**
 * WeiloX-branded thin wrapper over iOS 26 [MochiTextField] (`48dp` borderless capsule / smooth
 * `24dp` multiline expansion, built-in CJK IME composition safety, [secure] eye toggle, [error]
 * shake + blur supporting message, and `BringIntoView` keyboard clearance).
 *
 * Preserves caller [modifier] (including `testTag` for Compose UI tests `performTextInput` /
 * `performTextClearance`), supports optional iOS caption [label], [readOnly], and [onDarkGlass].
 */
@Composable
fun WeiloMochiTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    label: String? = null,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else 6,
    secure: Boolean = false,
    error: String? = null,
    supportingText: String? = null,
    maxLength: Int? = null,
    clearButton: Boolean = true,
    onDarkGlass: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    shakeTrigger: Any? = error,
    shape: Shape = MochiTextFieldDefaults.Shape,
    textStyle: TextStyle = AmTheme.typography.body,
    colors: MochiTextFieldColors = weiloMochiTextFieldColors(onDarkGlass = onDarkGlass),
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    selectAllOnFocus: Boolean = false,
    leadingInset: Dp = MochiTextFieldDefaults.LeadingIconInset,
    onRevealChange: ((Boolean) -> Unit)? = null,
    onFocusChange: ((Boolean) -> Unit)? = null,
) {
    val editable = enabled && !readOnly
    val internalFocusRequester = remember { FocusRequester() }
    var isFocused by remember { mutableStateOf(false) }
    val currentValue by rememberUpdatedState(value)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentEditable by rememberUpdatedState(editable)
    val currentMaxLength by rememberUpdatedState(maxLength)

    val effectiveOnValueChange: (String) -> Unit = remember {
        { next ->
            if (currentEditable) {
                currentOnValueChange(next)
            }
        }
    }

    val testInputSemantics = Modifier.semantics {
        isEditable = currentEditable
        focused = isFocused
        if (!enabled) disabled()
        requestFocus {
            if (enabled) {
                internalFocusRequester.requestFocus()
                true
            } else {
                false
            }
        }
        setText { annotated ->
            if (!currentEditable) return@setText false
            currentOnValueChange(clampWeiloTextReplacement(annotated.text, currentMaxLength))
            true
        }
        insertTextAtCursor { annotated ->
            if (!currentEditable) return@insertTextAtCursor false
            currentOnValueChange(
                applyWeiloTextInputMutation(
                    current = currentValue,
                    inserted = annotated.text,
                    maxLength = currentMaxLength,
                ),
            )
            true
        }
    }

    val handleFocusChange: (Boolean) -> Unit = { nowFocused ->
        if (isFocused != nowFocused) {
            isFocused = nowFocused
            onFocusChange?.invoke(nowFocused)
        }
    }

    if (label == null) {
        MochiTextField(
            value = value,
            onValueChange = effectiveOnValueChange,
            modifier = modifier
                .focusRequester(internalFocusRequester)
                .onFocusChanged { isFocused = it.hasFocus }
                .then(testInputSemantics),
            placeholder = placeholder,
            enabled = enabled,
            singleLine = singleLine,
            maxLines = maxLines,
            secure = secure,
            error = error,
            supportingText = supportingText,
            maxLength = maxLength,
            clearButton = clearButton && !readOnly,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            shakeTrigger = shakeTrigger,
            shape = shape,
            textStyle = textStyle,
            colors = colors,
            leading = leading,
            trailing = trailing,
            selectAllOnFocus = selectAllOnFocus,
            leadingInset = leadingInset,
            onRevealChange = onRevealChange,
            onFocusChange = handleFocusChange,
        )
    } else {
        val amColors = AmTheme.colors
        val caption1Style = AmTheme.typography.caption1
        val labelColor = (if (onDarkGlass) Color.White.copy(alpha = 0.72f) else amColors.labelSecondary)
            .let { if (enabled) it else it.copy(alpha = it.alpha * MochiDefaults.DisabledAlpha) }
        val labelStyle = remember(caption1Style, labelColor) {
            caption1Style.copy(
                fontWeight = FontWeight.Medium,
                color = labelColor,
            )
        }
        Column(
            modifier = modifier
                .then(testInputSemantics),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BasicText(
                text = label,
                style = labelStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            MochiTextField(
                value = value,
                onValueChange = effectiveOnValueChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(internalFocusRequester)
                    .onFocusChanged { isFocused = it.hasFocus },
                placeholder = placeholder,
                enabled = enabled,
                singleLine = singleLine,
                maxLines = maxLines,
                secure = secure,
                error = error,
                supportingText = supportingText,
                maxLength = maxLength,
                clearButton = clearButton && !readOnly,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
                shakeTrigger = shakeTrigger,
                shape = shape,
                textStyle = textStyle,
                colors = colors,
                leading = leading,
                trailing = trailing,
                selectAllOnFocus = selectAllOnFocus,
                leadingInset = leadingInset,
                onRevealChange = onRevealChange,
                onFocusChange = handleFocusChange,
            )
        }
    }
}

/**
 * WeiloX-branded dialog text field wrapping [MochiDialogTextField] (concentric dialog button
 * alignment, optional [autoFocus], WeiloX brand caret/error colors, and full `testTag` input
 * semantics).
 *
 * When [enabled], [readOnly], [label], [supportingText], multiline, or custom [applyDialogOutset]
 * are used, automatically applies the matching dialog outset and [autoFocus] over
 * [WeiloMochiTextField] so no parameter is silently ignored.
 */
@Composable
fun WeiloMochiDialogTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    label: String? = null,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else 6,
    secure: Boolean = false,
    autoFocus: Boolean = true,
    error: String? = null,
    supportingText: String? = null,
    clearButton: Boolean = true,
    onDarkGlass: Boolean = false,
    applyDialogOutset: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    colors: MochiTextFieldColors = weiloMochiDialogTextFieldColors(onDarkGlass = onDarkGlass),
) {
    val useDirectMochiDialogField = enabled &&
        !readOnly &&
        label == null &&
        supportingText == null &&
        singleLine &&
        clearButton &&
        applyDialogOutset

    if (useDirectMochiDialogField) {
        val focusRequester = remember { FocusRequester() }
        var isFocused by remember { mutableStateOf(false) }
        val currentValue by rememberUpdatedState(value)
        val currentOnValueChange by rememberUpdatedState(onValueChange)

        MochiDialogTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier
                .focusRequester(focusRequester)
                .onFocusChanged { isFocused = it.hasFocus }
                .semantics {
                    isEditable = true
                    focused = isFocused
                    requestFocus {
                        focusRequester.requestFocus()
                        true
                    }
                    setText { annotated ->
                        currentOnValueChange(annotated.text)
                        true
                    }
                    insertTextAtCursor { annotated ->
                        currentOnValueChange(currentValue + annotated.text)
                        true
                    }
                },
            placeholder = placeholder,
            secure = secure,
            autoFocus = autoFocus,
            error = error,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            colors = colors,
        )
        return
    }

    val autoFocusRequester = remember { FocusRequester() }
    if (autoFocus && enabled && !readOnly) {
        LaunchedEffect(Unit) {
            withFrameNanos { }
            autoFocusRequester.requestFocus()
        }
    }
    val outset = 24.dp - MochiDialogDefaults.ButtonInset
    val dialogModifier = if (applyDialogOutset) {
        modifier
            .padding(top = 8.dp)
            .layout { measurable, constraints ->
                val o = outset.roundToPx()
                val placeable = measurable.measure(
                    constraints.copy(
                        minWidth = (constraints.minWidth + o * 2).coerceAtMost(constraints.maxWidth + o * 2),
                        maxWidth = constraints.maxWidth + o * 2,
                    ),
                )
                layout((placeable.width - o * 2).coerceAtLeast(0), placeable.height) {
                    placeable.place(-o, 0)
                }
            }
            .focusRequester(autoFocusRequester)
    } else {
        modifier.focusRequester(autoFocusRequester)
    }

    WeiloMochiTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = dialogModifier,
        placeholder = placeholder,
        label = label,
        enabled = enabled,
        readOnly = readOnly,
        singleLine = singleLine,
        maxLines = maxLines,
        secure = secure,
        error = error,
        supportingText = supportingText,
        clearButton = clearButton,
        onDarkGlass = onDarkGlass,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        colors = colors,
    )
}

/**
 * WeiloX-branded thin wrapper over iOS 26 [MochiActivityIndicator] (8 G2 capsule spokes with smooth
 * clockwise sweep and optional pull-to-refresh [reveal] lambda).
 *
 * Defaults to [LocalContentColor.current] so spinners automatically adapt inside filled buttons,
 * dark artwork overlays, and Light / Dark / OLED surfaces.
 */
@Composable
fun WeiloMochiActivityIndicator(
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    color: Color = LocalContentColor.current,
    reveal: (() -> Float)? = null,
) {
    MochiActivityIndicator(
        modifier = modifier,
        size = size,
        color = color,
        reveal = reveal,
    )
}

/**
 * WeiloX-branded thin wrapper over iOS 26 [MochiProgressBar] (G2 continuous capsule track +
 * spring-animated progress fill).
 */
@Composable
fun WeiloMochiProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    height: Dp = 6.dp,
    color: Color = Color.Unspecified,
    trackColor: Color = Color.Unspecified,
    onDarkGlass: Boolean = false,
) {
    val amColors = AmTheme.colors
    val defaults = remember(amColors, onDarkGlass) {
        resolveWeiloMochiProgressColors(amColors = amColors, onDarkGlass = onDarkGlass)
    }
    val resolvedColor = if (color == Color.Unspecified) defaults.color else color
    val resolvedTrackColor = when {
        trackColor != Color.Unspecified -> trackColor
        color == Color.Unspecified -> defaults.trackColor
        else -> resolvedColor.copy(alpha = resolvedColor.alpha * MochiProgressDefaults.TrackAlpha)
    }
    MochiProgressBar(
        progress = progress,
        modifier = modifier,
        color = resolvedColor,
        trackColor = resolvedTrackColor,
        height = height,
    )
}

/**
 * WeiloX-branded thin wrapper over iOS 26 [MochiProgressRing] (spring-animated determinate arc or
 * smooth indeterminate 90-degree sweep when [progress] is `null`).
 */
@Composable
fun WeiloMochiProgressRing(
    progress: Float?,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    strokeWidth: Dp = 2.5.dp,
    color: Color = Color.Unspecified,
    trackColor: Color = Color.Unspecified,
    sweep: Float = 360f,
    onDarkGlass: Boolean = false,
    content: (@Composable () -> Unit)? = null,
) {
    val amColors = AmTheme.colors
    val defaults = remember(amColors, onDarkGlass) {
        resolveWeiloMochiProgressColors(amColors = amColors, onDarkGlass = onDarkGlass)
    }
    val resolvedColor = if (color == Color.Unspecified) defaults.color else color
    val resolvedTrackColor = when {
        trackColor != Color.Unspecified -> trackColor
        color == Color.Unspecified -> defaults.trackColor
        else -> resolvedColor.copy(alpha = resolvedColor.alpha * MochiProgressDefaults.TrackAlpha)
    }
    MochiProgressRing(
        progress = progress,
        modifier = modifier,
        size = size,
        strokeWidth = strokeWidth,
        color = resolvedColor,
        trackColor = resolvedTrackColor,
        sweep = sweep,
        content = content,
    )
}

/**
 * iOS 26 single-choice selection row replacing Material 3 `RadioButton`: pairs Mochi's animated
 * checkmark circle ([MochiCheckbox] in display-only mode for `MochiCheckCircle` stroke-draw
 * animation) with whole-row `Role.RadioButton` accessibility semantics, Apple Music press feedback,
 * and confirmation haptics.
 */
@Composable
fun WeiloMochiRadioRow(
    selected: Boolean,
    onClick: () -> Unit,
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onDarkGlass: Boolean = false,
) {
    val amColors = AmTheme.colors
    val radioColors = remember(amColors, onDarkGlass) {
        resolveWeiloMochiRadioColors(amColors = amColors, onDarkGlass = onDarkGlass)
    }
    val haptics = rememberMochiHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val contentAlpha = if (enabled) 1f else MochiDefaults.DisabledAlpha
    val bodyStyle = AmTheme.typography.body
    val captionStyle = AmTheme.typography.caption1
    val titleStyle = remember(bodyStyle, radioColors.title, contentAlpha) {
        bodyStyle.copy(color = radioColors.title.copy(alpha = radioColors.title.alpha * contentAlpha))
    }
    val subtitleStyle = remember(captionStyle, radioColors.subtitle, contentAlpha) {
        captionStyle.copy(
            color = radioColors.subtitle.copy(alpha = radioColors.subtitle.alpha * contentAlpha),
        )
    }

    val rowShape = remember { MochiRoundedRectangle(14.dp) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(rowShape)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                interactionSource = interactionSource,
                indication = amTrackRowPressIndication(
                    tint = radioColors.pressTint,
                    alpha = 0.10f,
                ),
                onClick = {
                    if (!selected) {
                        haptics.confirm()
                    }
                    onClick()
                },
            )
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MochiCheckbox(
            checked = selected,
            onCheckedChange = null,
            enabled = enabled,
            colors = radioColors.checkbox,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            BasicText(
                text = title,
                style = titleStyle,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                BasicText(
                    text = subtitle,
                    style = subtitleStyle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Tactile iOS 26 card press deformation (`mochiPressDeform`) and optional fingertip luminance glow
 * (`mochiPressGlow`) with automatic [ui.feice.mochi.anim.LocalMochiReduceMotion] gating.
 *
 * - Allocates **zero** hardware layers and **zero** coroutines while at rest.
 * - Non-consuming pointer observer with automatic 90ms scroll-container rhythm, safe to combine with
 *   `clickable`, `combinedClickable`, `amContextMenuAnchorTrigger`, and `albumZoomSourceArtwork`.
 */
@Composable
fun Modifier.weiloCardPressFeedback(
    shape: Shape,
    scale: Float = MochiPressDefaults.Scale,
    follow: Dp = MochiPressDefaults.Follow,
    enableGlow: Boolean = true,
    enabled: Boolean = true,
): Modifier {
    if (!enabled) return this
    val reduceMotion = mochiReduceMotion()
    if (reduceMotion) return this
    val deformed = this.mochiPressDeform(scale = scale, follow = follow)
    if (!enableGlow) return deformed
    val glowState = rememberMochiGlowState()
    return deformed.mochiPressGlow(state = glowState, shape = shape)
}

/**
 * Unified Apple Music track/list row press feedback combining `amTrackRowPressIndication`
 * (instant touch-down highlight + 120ms smooth release fade, zero Material ripple) with subtle
 * fingertip [mochiPressGlow] gated by [ui.feice.mochi.anim.LocalMochiReduceMotion].
 *
 * Pass [interactionSource] to attach `amTrackRowPressIndication` directly, or omit it when the
 * caller already passes `indication = amTrackRowPressIndication()` to its own `clickable` /
 * `combinedClickable` modifier.
 */
@Composable
fun Modifier.weiloTrackRowPressFeedback(
    shape: Shape = RectangleShape,
    interactionSource: MutableInteractionSource? = null,
    tint: Color = AmTheme.colors.labelPrimary,
    alpha: Float = 0.11f,
    enableGlow: Boolean = true,
    enabled: Boolean = true,
): Modifier {
    if (!enabled) return this
    val withRowIndication = if (interactionSource != null) {
        this.indication(
            interactionSource = interactionSource,
            indication = amTrackRowPressIndication(tint = tint, alpha = alpha),
        )
    } else {
        this
    }
    if (!enableGlow || mochiReduceMotion()) return withRowIndication
    val glowColor = remember(tint, alpha) {
        tint.copy(alpha = (alpha * 1.45f).coerceIn(0.08f, 0.24f))
    }
    val glowState = rememberMochiGlowState(spec = MochiGlowDefaults.spec(color = glowColor))
    return withRowIndication.mochiPressGlow(state = glowState, shape = shape)
}
