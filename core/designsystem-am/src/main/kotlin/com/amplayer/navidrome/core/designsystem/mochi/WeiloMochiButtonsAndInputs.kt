package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.focused
import androidx.compose.ui.semantics.insertTextAtCursor
import androidx.compose.ui.semantics.isEditable
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.requestFocus
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setText
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmHaptics
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonBehavior
import ui.feice.mochi.basic.MochiButtonColors
import ui.feice.mochi.basic.MochiButtonDefaults
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogDefaults
import ui.feice.mochi.basic.MochiDialogTextField
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.basic.MochiTextFieldColors
import ui.feice.mochi.basic.MochiTextFieldDefaults
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme

/**
 * WeiloX-branded thin wrapper over [MochiButton] (G2 `MochiContinuity` geometry, elastic press
 * deformation, and finger-tracking luminance highlight).
 *
 * - Supports all 6 [MochiButtonStyle] variants (`Filled`, `Tonal`, `Outlined`, `Text`, `Glass`,
 *   `ProminentGlass`), optional [loading] spinner gating, and [onDarkGlass] contrast calibration.
 * - Defaults [yieldToScroll] to `true` so buttons inside scrolling forms, sheets, and lists yield
 *   cleanly to parent scrolling without accidental clicks.
 */
@Composable
fun WeiloMochiButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    style: MochiButtonStyle = MochiButtonStyle.Filled,
    destructive: Boolean = false,
    onDarkGlass: Boolean = false,
    yieldToScroll: Boolean = true,
    hapticOnClick: Boolean = false,
    cornerRadius: Dp? = null,
    contentPadding: PaddingValues = MochiButtonDefaults.ContentPadding,
    minHeight: Dp = MochiButtonDefaults.Height,
    colors: MochiButtonColors = weiloMochiButtonColors(
        style = style,
        destructive = destructive,
        onDarkGlass = onDarkGlass,
    ),
    behavior: MochiButtonBehavior = remember(yieldToScroll) {
        MochiButtonDefaults.behavior(yieldToScroll = yieldToScroll)
    },
    content: @Composable RowScope.() -> Unit,
) {
    val view = LocalView.current
    val effectiveEnabled = enabled && !loading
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
        enabled = effectiveEnabled,
        style = style,
        colors = colors,
        cornerRadius = cornerRadius,
        contentPadding = contentPadding,
        minHeight = minHeight,
        behavior = behavior,
        content = {
            if (loading) {
                WeiloMochiActivityIndicator(size = 16.dp)
            }
            content()
        },
    )
}

/**
 * Resolves [MochiButtonColors] aligned with WeiloX brand red, AA text contrast (`brandText`),
 * destructive semantics, and optional [onDarkGlass] contrast.
 */
@Composable
fun weiloMochiButtonColors(
    style: MochiButtonStyle = MochiButtonStyle.Filled,
    destructive: Boolean = false,
    onDarkGlass: Boolean = false,
): MochiButtonColors {
    val base = MochiButtonDefaults.colors(style)
    val amColors = AmTheme.colors
    return remember(base, amColors, style, destructive, onDarkGlass) {
        resolveWeiloMochiButtonColors(
            base = base,
            amColors = amColors,
            style = style,
            destructive = destructive,
            onDarkGlass = onDarkGlass,
        )
    }
}

/**
 * WeiloX-branded thin wrapper over [MochiIconButton] (G2 circular / rounded icon button with
 * elastic press deformation, fingertip glow, and optional [onDarkGlass] contrast).
 */
@Composable
fun WeiloMochiIconButton(
    onClick: () -> Unit,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = MochiButtonDefaults.IconSize,
    style: MochiButtonStyle = MochiButtonStyle.Tonal,
    destructive: Boolean = false,
    onDarkGlass: Boolean = false,
    yieldToScroll: Boolean = true,
    hapticOnClick: Boolean = false,
    cornerRadius: Dp? = null,
    colors: MochiButtonColors = weiloMochiButtonColors(
        style = style,
        destructive = destructive,
        onDarkGlass = onDarkGlass,
    ),
    behavior: MochiButtonBehavior = remember(yieldToScroll) {
        MochiButtonDefaults.behavior(yieldToScroll = yieldToScroll)
    },
    content: @Composable () -> Unit,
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
    val semanticsModifier = if (contentDescription != null) {
        modifier.semantics {
            this.contentDescription = contentDescription
            this.role = Role.Button
        }
    } else {
        modifier
    }
    MochiIconButton(
        onClick = wrappedOnClick,
        modifier = semanticsModifier,
        enabled = enabled,
        style = style,
        colors = colors,
        cornerRadius = cornerRadius,
        size = size,
        behavior = behavior,
        content = content,
    )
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
