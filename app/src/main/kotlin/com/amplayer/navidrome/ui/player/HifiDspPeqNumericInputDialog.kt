package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.automation.LocalAutomationOverlayRegistrar
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTextField
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiDialogTextFieldColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.ui.settings.HifiDspAutomationTargets
import java.util.Locale
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiTextFieldDefaults
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme

private val PeqValuePillShape: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
    MochiRoundedRectangle(10.dp)
}

@Immutable
internal data class PeqNumericInputRequest(
    val field: PeqNumericField,
    val currentValue: Double,
    val bandIndex: Int? = null,
)

/**
 * Compact clickable tabular-number readout pill rendered in [DspMochiSliderRow]'s header to open
 * exact keyboard entry via [HifiDspPeqNumericInputDialog].
 */
@Composable
internal fun PeqEditableValuePill(
    title: String,
    valueText: String,
    enabled: Boolean,
    onDarkGlass: Boolean,
    valueColor: Color,
    testTag: String,
    automationTargetId: String?,
    onClick: () -> Unit,
) {
    val amColors = AmTheme.colors
    val alpha = if (enabled) 1f else MochiDefaults.DisabledAlpha
    val pillBg = when {
        onDarkGlass -> Color.White.copy(alpha = 0.12f)
        amColors.isOled -> Color.White.copy(alpha = 0.10f)
        amColors.isDark -> Color.White.copy(alpha = 0.09f)
        else -> Color.Black.copy(alpha = 0.055f)
    }
    val resolvedColor = when {
        valueColor != Color.Unspecified -> valueColor
        onDarkGlass -> Color.White.copy(alpha = 0.78f)
        else -> amColors.labelSecondary
    }
    val editCd = stringResource(R.string.hifi_dsp_peq_tap_to_edit_cd, title, valueText)

    Box(
        modifier = Modifier
            .clip(PeqValuePillShape)
            .background(pillBg, PeqValuePillShape)
            .then(
                if (automationTargetId != null) {
                    Modifier.automationTarget(
                        id = automationTargetId,
                        type = AutomationTargetType.BUTTON,
                        label = title,
                        value = valueText,
                        enabled = enabled,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .testTag("${testTag}_value")
            .semantics { contentDescription = editCd }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = valueText,
            style = AmTheme.typography.subhead.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
            color = resolvedColor.copy(alpha = alpha),
            maxLines = 1,
        )
    }
}

/**
 * Exact numeric entry dialog for PEQ parameters (Pre-amp, Center Frequency, Gain, Q Factor).
 *
 * Uses [WeiloMochiDialog] with `weiloMochiDialogTextFieldColors()` + `selectAllOnFocus = true`,
 * adapts seamlessly across Settings Light/Dark/OLED and Now Playing dark glass hosts, exposes an
 * explicit `±` sign toggle beside Gain/Pre-amp inputs (covering Android IMEs that omit `-` on
 * decimal keypads) plus a quick-reset button, and keeps the dialog open with inline validation
 * feedback when the user submits an invalid or out-of-range value.
 */
@Composable
internal fun HifiDspPeqNumericInputDialog(
    request: PeqNumericInputRequest?,
    onConfirm: (PeqNumericInputRequest, Double) -> Unit,
    onDismiss: () -> Unit,
) {
    val visible = request != null
    var lastShownRequest by remember { mutableStateOf<PeqNumericInputRequest?>(null) }
    if (request != null) {
        lastShownRequest = request
    }
    val activeRequest = request ?: lastShownRequest ?: return

    var inputText by remember {
        mutableStateOf(
            HifiDspPeqParameterFormat.formatInputInitialText(activeRequest.field, activeRequest.currentValue),
        )
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var shakeNonce by remember { mutableIntStateOf(0) }
    var syncedOpenRequest by remember { mutableStateOf<PeqNumericInputRequest?>(null) }
    if (request != null && request !== syncedOpenRequest) {
        syncedOpenRequest = request
        inputText = HifiDspPeqParameterFormat.formatInputInitialText(request.field, request.currentValue)
        errorMessage = null
        shakeNonce = 0
    } else if (request == null) {
        syncedOpenRequest = null
    }

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(visible, request) {
        if (visible && request != null) {
            withFrameNanos { }
            focusRequester.requestFocus()
        }
    }

    val context = LocalContext.current
    val colors = AmTheme.colors
    val fieldLabel = when (activeRequest.field) {
        PeqNumericField.PREAMP_DB -> stringResource(R.string.hifi_dsp_peq_preamp)
        PeqNumericField.FREQUENCY_HZ -> stringResource(R.string.hifi_dsp_peq_center_freq)
        PeqNumericField.GAIN_DB -> stringResource(R.string.hifi_dsp_peq_gain)
        PeqNumericField.Q_FACTOR -> stringResource(R.string.hifi_dsp_peq_q_factor)
    }
    val dialogTitle = activeRequest.bandIndex?.let { idx ->
        stringResource(R.string.hifi_dsp_peq_input_band_title, idx + 1, fieldLabel)
    } ?: fieldLabel
    val rangeHint = when (activeRequest.field) {
        PeqNumericField.FREQUENCY_HZ -> stringResource(R.string.hifi_dsp_peq_input_range_freq)
        PeqNumericField.PREAMP_DB, PeqNumericField.GAIN_DB -> stringResource(R.string.hifi_dsp_peq_input_range_db)
        PeqNumericField.Q_FACTOR -> stringResource(R.string.hifi_dsp_peq_input_range_q)
    }
    val unitSuffix = when (activeRequest.field) {
        PeqNumericField.FREQUENCY_HZ -> "Hz"
        PeqNumericField.PREAMP_DB, PeqNumericField.GAIN_DB -> "dB"
        PeqNumericField.Q_FACTOR -> null
    }
    val defaultValue = HifiDspPeqParameterFormat.defaultResetValue(activeRequest.field, activeRequest.bandIndex)
    val resetDisplay = when (activeRequest.field) {
        PeqNumericField.FREQUENCY_HZ -> HifiDspPeqParameterFormat.formatFrequency(defaultValue)
        PeqNumericField.PREAMP_DB, PeqNumericField.GAIN_DB -> HifiDspPeqParameterFormat.formatDb(defaultValue)
        PeqNumericField.Q_FACTOR -> HifiDspPeqParameterFormat.formatQ(defaultValue)
    }
    val resetLabel = stringResource(R.string.hifi_dsp_peq_input_reset_value, resetDisplay)
    val cancelLabel = stringResource(R.string.hifi_dsp_peq_input_cancel)
    val confirmLabel = stringResource(R.string.hifi_dsp_peq_input_confirm)
    val toggleSignCd = stringResource(R.string.hifi_dsp_peq_input_toggle_sign_cd)
    val allowsNegative = HifiDspPeqParameterFormat.allowsNegative(activeRequest.field)
    // Decimal keyboard guarantees '.' on all Android IMEs; explicit '±' button handles minus.
    val keyboardType = if (activeRequest.field == PeqNumericField.FREQUENCY_HZ) {
        KeyboardType.Number
    } else {
        KeyboardType.Decimal
    }

    val trySubmit: () -> Unit = {
        when (val parsed = HifiDspPeqParameterFormat.parseNumericInput(activeRequest.field, inputText)) {
            is PeqNumericParseResult.Valid -> {
                errorMessage = null
                onConfirm(activeRequest, parsed.value)
            }
            is PeqNumericParseResult.Invalid -> {
                errorMessage = when (parsed.error) {
                    PeqNumericValidationError.Blank -> context.getString(R.string.hifi_dsp_peq_input_error_blank)
                    PeqNumericValidationError.Malformed -> context.getString(R.string.hifi_dsp_peq_input_error_malformed)
                    is PeqNumericValidationError.OutOfRange -> when (activeRequest.field) {
                        PeqNumericField.FREQUENCY_HZ -> context.getString(R.string.hifi_dsp_peq_input_error_range_freq)
                        PeqNumericField.PREAMP_DB, PeqNumericField.GAIN_DB -> context.getString(R.string.hifi_dsp_peq_input_error_range_db)
                        PeqNumericField.Q_FACTOR -> context.getString(R.string.hifi_dsp_peq_input_error_range_q)
                    }
                }
                shakeNonce += 1
            }
        }
    }

    val applyReset: () -> Unit = {
        inputText = HifiDspPeqParameterFormat.formatInputInitialText(activeRequest.field, defaultValue)
        errorMessage = null
    }
    val applyToggleSign: () -> Unit = {
        inputText = HifiDspPeqParameterFormat.toggleNumericSign(inputText)
        errorMessage = null
    }

    if (visible) {
        RegisterAutomationOverlay(
            overlayId = HifiDspAutomationTargets.PEQ_INPUT_DIALOG,
            occludedTargetPrefix = "*",
            onBack = onDismiss,
            allowedTargetPrefixes = listOf(HifiDspAutomationTargets.PEQ_INPUT_PREFIX),
        )
    }

    // Suppress WeiloMochiDialog's generic mochi_dialog overlay hook so hifi_dsp.peq.input.dialog
    // remains the sole active overlay and never occludes hifi_dsp.peq.input.* targets.
    CompositionLocalProvider(LocalAutomationOverlayRegistrar provides null) {
        WeiloMochiDialog(
            visible = visible,
            onDismissRequest = onDismiss,
            title = dialogTitle,
            message = rangeHint,
            dismissOnOutsideTap = true,
            dismissOnBack = true,
            actions = emptyList(),
            modifier = Modifier
                .automationTarget(
                    id = HifiDspAutomationTargets.PEQ_INPUT_DIALOG,
                    type = AutomationTargetType.DIALOG,
                    label = dialogTitle,
                    value = activeRequest.field.name.lowercase(Locale.US),
                    interactive = false,
                )
                .testTag("hifi_peq_input_dialog"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                WeiloMochiTextField(
                    value = inputText,
                    onValueChange = { next ->
                        inputText = next
                        errorMessage = null
                    },
                    placeholder = HifiDspPeqParameterFormat.formatInputInitialText(activeRequest.field, defaultValue),
                    singleLine = true,
                    clearButton = true,
                    selectAllOnFocus = true,
                    error = errorMessage,
                    shakeTrigger = shakeNonce,
                    colors = weiloMochiDialogTextFieldColors(onDarkGlass = false),
                    textStyle = AmTheme.typography.body.tabularNumbers,
                    trailing = unitSuffix?.let { suffix ->
                        {
                            Text(
                                text = suffix,
                                style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.Medium),
                                color = colors.labelSecondary,
                                modifier = Modifier.padding(end = 6.dp),
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = keyboardType,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { trySubmit() }),
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(focusRequester)
                        .testTag("hifi_peq_input_field")
                        .automationTarget(
                            id = HifiDspAutomationTargets.PEQ_INPUT_FIELD,
                            type = AutomationTargetType.TEXT_FIELD,
                            label = dialogTitle,
                            value = inputText,
                            onInputText = { next ->
                                inputText = next
                                errorMessage = null
                            },
                        ),
                )
                if (allowsNegative) {
                    WeiloMochiButton(
                        onClick = applyToggleSign,
                        style = MochiButtonStyle.Tonal,
                        minHeight = MochiTextFieldDefaults.Height,
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        modifier = Modifier
                            .testTag("hifi_peq_input_toggle_sign")
                            .semantics { contentDescription = toggleSignCd }
                            .automationTarget(
                                id = HifiDspAutomationTargets.PEQ_INPUT_TOGGLE_SIGN,
                                type = AutomationTargetType.BUTTON,
                                label = toggleSignCd,
                                onClick = applyToggleSign,
                            ),
                    ) {
                        Text(
                            text = "±",
                            style = AmTheme.typography.body.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
            ) {
                WeiloMochiButton(
                    onClick = applyReset,
                    style = MochiButtonStyle.Tonal,
                    minHeight = 36.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier
                        .testTag("hifi_peq_input_reset")
                        .automationTarget(
                            id = HifiDspAutomationTargets.PEQ_INPUT_RESET,
                            type = AutomationTargetType.BUTTON,
                            label = resetLabel,
                            onClick = applyReset,
                        ),
                ) {
                    Text(
                        text = resetLabel,
                        style = MochiTheme.textStyles.footnote.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WeiloMochiButton(
                    onClick = onDismiss,
                    style = MochiButtonStyle.Tonal,
                    minHeight = 46.dp,
                    modifier = Modifier
                        .weight(1f)
                        .automationTarget(
                            id = HifiDspAutomationTargets.PEQ_INPUT_CANCEL,
                            type = AutomationTargetType.BUTTON,
                            label = cancelLabel,
                            onClick = onDismiss,
                        )
                        .testTag("hifi_peq_input_cancel"),
                ) {
                    Text(
                        text = cancelLabel,
                        style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                    )
                }
                WeiloMochiButton(
                    onClick = trySubmit,
                    style = MochiButtonStyle.Filled,
                    minHeight = 46.dp,
                    modifier = Modifier
                        .weight(1f)
                        .automationTarget(
                            id = HifiDspAutomationTargets.PEQ_INPUT_CONFIRM,
                            type = AutomationTargetType.BUTTON,
                            label = confirmLabel,
                            onClick = trySubmit,
                        )
                        .testTag("hifi_peq_input_confirm"),
                ) {
                    Text(
                        text = confirmLabel,
                        style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
