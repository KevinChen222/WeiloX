package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiHoldButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTextField
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.ui.settings.HifiDspAutomationTargets
import kotlin.math.abs
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.MochiBlurVisibility
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiTheme

private val PeqFilterShortLabels = listOf("PK", "LS", "HS")
private val EqEditorInsetShape: Shape by lazy(LazyThreadSafetyMode.PUBLICATION) {
    MochiRoundedRectangle(14.dp)
}

@Composable
internal fun HifiDspPeqSection(
    dspSettings: DspSettings,
    dspInteractive: Boolean,
    onDarkGlass: Boolean,
    showAutoEqImporter: Boolean,
    onToggleAutoEqImporter: () -> Unit,
    autoEqText: String,
    onAutoEqTextChange: (String) -> Unit,
    expandedBandIndex: Int?,
    onExpandedBandIndexChange: (Int?) -> Unit,
    onUpdateDspSettings: (DspSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val peq = dspSettings.parametricEq
    val amColors = AmTheme.colors
    val autoEqPreview = remember(autoEqText) { HifiDspUiReducer.previewAutoEq(autoEqText) }
    val activeExpandedBand = expandedBandIndex?.takeIf { it in peq.bands.indices }
    val gainThreshold = HifiDspPeqParameterFormat.GAIN_COLOR_THRESHOLD_DB
    val hasNonFlatAdjustments = abs(peq.preampDb) > gainThreshold || peq.bands.any { abs(it.gainDb) > gainThreshold }
    val secondaryColor = if (onDarkGlass) Color.White.copy(alpha = 0.64f) else amColors.labelSecondary
    val accentColor = if (onDarkGlass) AmDarkColors.brandPrimary else amColors.brandText
    var pendingNumericInput by remember { mutableStateOf<PeqNumericInputRequest?>(null) }

    LaunchedEffect(dspInteractive) {
        if (!dspInteractive) pendingNumericInput = null
    }

    HifiDspPeqNumericInputDialog(
        request = pendingNumericInput,
        onConfirm = { req, parsedValue ->
            val nextPeq = HifiDspPeqParameterFormat.applyNumericInput(peq, req.field, req.bandIndex, parsedValue)
            onUpdateDspSettings(dspSettings.copy(parametricEq = nextPeq))
            pendingNumericInput = null
        },
        onDismiss = { pendingNumericInput = null },
    )

    WeiloMochiListSection(
        header = stringResource(R.string.hifi_dsp_peq_title),
        footer = if (peq.bands.isEmpty()) stringResource(R.string.hifi_dsp_peq_empty_footer) else null,
        onDarkGlass = onDarkGlass,
        animateHeight = false,
        modifier = modifier.fillMaxWidth().alpha(if (dspInteractive) 1f else 0.48f),
    ) {
        // Master PEQ Switch Row
        DspMochiSwitchRow(
            title = stringResource(R.string.hifi_dsp_peq_title),
            subtitle = if (peq.bands.isEmpty()) {
                stringResource(R.string.hifi_dsp_peq_band_count_empty, ParametricEqSettings.MAX_BANDS)
            } else {
                stringResource(
                    R.string.hifi_dsp_peq_band_count_preamp,
                    peq.bands.size,
                    ParametricEqSettings.MAX_BANDS,
                    HifiDspPeqParameterFormat.formatDb(peq.preampDb),
                )
            },
            checked = peq.enabled,
            enabled = dspInteractive,
            onDarkGlass = onDarkGlass,
            testTag = "hifi_peq_enable_switch",
            onCheckedChange = { enabled ->
                onUpdateDspSettings(dspSettings.copy(parametricEq = peq.copy(enabled = enabled)))
            },
        )

        // Interactive Frequency Response Curve + Action Toolbar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PeqFrequencyResponseChart(
                peq = peq,
                active = dspInteractive && peq.enabled,
                selectedBandIndex = activeExpandedBand,
                onDarkGlass = onDarkGlass,
                onSelectBand = { bandIdx ->
                    if (dspInteractive && peq.enabled) {
                        onExpandedBandIndexChange(if (activeExpandedBand == bandIdx) null else bandIdx)
                    }
                },
            )

            WeiloMochiChipGroup(
                wrap = true, contentPadding = PaddingValues(0.dp),
                spacing = 8.dp,
            ) {
                val canAddBand = dspInteractive && peq.bands.size < ParametricEqSettings.MAX_BANDS
                val addBandAction: () -> Unit = {
                    val nextIndex = peq.bands.size
                    onUpdateDspSettings(dspSettings.copy(parametricEq = HifiDspUiReducer.addDefaultPeqBand(peq)))
                    onExpandedBandIndexChange(nextIndex)
                }
                WeiloMochiChip(
                    label = stringResource(R.string.hifi_dsp_peq_add_band),
                    selected = false,
                    enabled = canAddBand,
                    onDarkGlass = onDarkGlass,
                    onClick = addBandAction,
                    modifier = Modifier
                        .automationTarget(HifiDspAutomationTargets.PEQ_ADD_BAND, AutomationTargetType.BUTTON, enabled = canAddBand, onClick = addBandAction)
                        .testTag("hifi_peq_add_band"),
                )
                WeiloMochiChip(
                    label = stringResource(R.string.hifi_dsp_peq_autoeq_toggle),
                    selected = showAutoEqImporter,
                    enabled = dspInteractive,
                    onDarkGlass = onDarkGlass,
                    onClick = onToggleAutoEqImporter,
                    modifier = Modifier
                        .automationTarget(HifiDspAutomationTargets.PEQ_AUTOEQ_TOGGLE, AutomationTargetType.BUTTON, enabled = dspInteractive, selected = showAutoEqImporter, onClick = onToggleAutoEqImporter)
                        .testTag("hifi_peq_autoeq_toggle"),
                )
            }

            if (hasNonFlatAdjustments) {
                val resetFlatAction: () -> Unit = {
                    onUpdateDspSettings(dspSettings.copy(parametricEq = HifiDspUiReducer.resetPeqGainsToFlat(peq)))
                }
                WeiloMochiHoldButton(
                    onConfirm = resetFlatAction,
                    enabled = dspInteractive,
                    destructive = true,
                    onDarkGlass = onDarkGlass,
                    minHeight = 42.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .automationTarget(HifiDspAutomationTargets.PEQ_RESET_FLAT, AutomationTargetType.BUTTON, enabled = dspInteractive, onClick = resetFlatAction)
                        .testTag("hifi_peq_reset_flat"),
                ) {
                    WeiloMochiIcon(spec = WeiloMochiIcons.Refresh, size = 16.dp)
                    Text(
                        text = stringResource(R.string.hifi_dsp_peq_reset_flat),
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            MochiBlurVisibility(visible = showAutoEqImporter && dspInteractive) {
                AutoEqImportCard(
                    text = autoEqText,
                    preview = autoEqPreview,
                    onDarkGlass = onDarkGlass,
                    onTextChange = onAutoEqTextChange,
                    onApply = {
                        onUpdateDspSettings(HifiDspUiReducer.applyAutoEq(dspSettings, autoEqPreview))
                        onExpandedBandIndexChange(0)
                        onToggleAutoEqImporter()
                    },
                )
            }
        }

        // Pre-amp Mochi Slider Row (0.1 dB slider step, 0.01 dB manual entry, origin tick without dead-zone detent)
        DspMochiSliderRow(
            title = stringResource(R.string.hifi_dsp_peq_preamp),
            valueText = HifiDspPeqParameterFormat.formatDb(peq.preampDb),
            value = peq.preampDb.toFloat(),
            range = -24f..24f,
            enabled = dspInteractive,
            onDarkGlass = onDarkGlass,
            testTag = "hifi_peq_preamp_slider",
            origin = 0f,
            valueColor = if (abs(peq.preampDb) > gainThreshold) accentColor else secondaryColor,
            sliderAutomationTargetId = HifiDspAutomationTargets.PEQ_PREAMP_SLIDER,
            valueAutomationTargetId = HifiDspAutomationTargets.PEQ_PREAMP_VALUE,
            onValueClick = { pendingNumericInput = PeqNumericInputRequest(PeqNumericField.PREAMP_DB, peq.preampDb) },
            onValueChange = { raw ->
                onUpdateDspSettings(dspSettings.copy(parametricEq = peq.copy(preampDb = HifiDspPeqParameterFormat.snapSliderDb(raw.toDouble()))))
            },
        )

        // Keep collapsed/inactive PEQ bands lightweight so 32 AutoEQ bands never compose 96 sliders at once.
        peq.bands.forEachIndexed { index, band ->
            val isBandExpanded = peq.enabled && dspInteractive && activeExpandedBand == index
            PeqBandRow(
                index = index,
                band = band,
                enabled = dspInteractive,
                expanded = isBandExpanded,
                onDarkGlass = onDarkGlass,
                onToggleExpand = {
                    if (peq.enabled && dspInteractive) {
                        onExpandedBandIndexChange(if (activeExpandedBand == index) null else index)
                    }
                },
                onUpdate = { updated ->
                    onUpdateDspSettings(
                        dspSettings.copy(parametricEq = HifiDspUiReducer.updatePeqBand(peq, index) { updated }),
                    )
                },
                onRemove = {
                    if (pendingNumericInput?.bandIndex == index) pendingNumericInput = null
                    onExpandedBandIndexChange(
                        when {
                            activeExpandedBand == null -> null
                            activeExpandedBand == index -> null
                            activeExpandedBand > index -> activeExpandedBand - 1
                            else -> activeExpandedBand
                        },
                    )
                    onUpdateDspSettings(dspSettings.copy(parametricEq = HifiDspUiReducer.removePeqBand(peq, index)))
                },
                onRequestNumericInput = { field, currentVal ->
                    pendingNumericInput = PeqNumericInputRequest(field = field, currentValue = currentVal, bandIndex = index)
                },
            )
        }
    }
}

@Composable
private fun AutoEqImportCard(
    text: String,
    preview: AutoEqPreviewUiState,
    onDarkGlass: Boolean,
    onTextChange: (String) -> Unit,
    onApply: () -> Unit,
) {
    val amColors = AmTheme.colors
    val cardBg = when {
        onDarkGlass -> Color.White.copy(alpha = 0.08f)
        amColors.isOled -> Color(0xFF16161A)
        amColors.isDark -> Color(0xFF1E1E22)
        else -> amColors.bgGroupedPrimary
    }
    val cardBorder = if (onDarkGlass) Color.White.copy(alpha = 0.16f) else amColors.separatorHairline.copy(alpha = 0.45f)
    val previewColor = when {
        preview.canApply -> if (onDarkGlass || amColors.isDark) Color(0xFF30D158) else Color(0xFF1F9D42)
        onDarkGlass -> Color.White.copy(alpha = 0.60f)
        else -> amColors.labelSecondary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(EqEditorInsetShape)
            .background(cardBg, EqEditorInsetShape)
            .border(0.75.dp, cardBorder, EqEditorInsetShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        WeiloMochiTextField(
            value = text, onValueChange = onTextChange,
            placeholder = stringResource(R.string.hifi_dsp_peq_autoeq_hint),
            singleLine = false, maxLines = 6, onDarkGlass = onDarkGlass,
            textStyle = MochiTheme.textStyles.footnote,
            modifier = Modifier.fillMaxWidth().testTag("hifi_autoeq_input"),
        )
        Text(
            text = if (preview.canApply) {
                stringResource(R.string.hifi_dsp_peq_autoeq_preview, preview.parsedBandCount, preview.recommendedPreampDb)
            } else {
                stringResource(R.string.hifi_dsp_peq_autoeq_empty)
            },
            style = MochiTheme.textStyles.footnote.tabularNumbers,
            color = previewColor,
            modifier = Modifier.testTag("hifi_autoeq_preview"),
        )
        WeiloMochiButton(
            onClick = onApply, enabled = preview.canApply, style = MochiButtonStyle.Filled,
            onDarkGlass = onDarkGlass, minHeight = 38.dp,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            modifier = Modifier.testTag("hifi_autoeq_apply"),
        ) {
            Text(
                text = stringResource(R.string.hifi_dsp_peq_autoeq_apply),
                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun PeqBandRow(
    index: Int,
    band: PeqBand,
    enabled: Boolean,
    expanded: Boolean,
    onDarkGlass: Boolean,
    onToggleExpand: () -> Unit,
    onUpdate: (PeqBand) -> Unit,
    onRemove: () -> Unit,
    onRequestNumericInput: (PeqNumericField, Double) -> Unit,
) {
    val amColors = AmTheme.colors
    val primaryColor = if (onDarkGlass) Color.White else amColors.labelPrimary
    val secondaryColor = if (onDarkGlass) Color.White.copy(alpha = 0.64f) else amColors.labelSecondary
    val accentColor = if (onDarkGlass) AmDarkColors.brandPrimary else amColors.brandText
    val shortType = when (band.type) {
        PeqFilterType.PEAK -> "PK"
        PeqFilterType.LOW_SHELF -> "LS"
        PeqFilterType.HIGH_SHELF -> "HS"
    }
    val gainThreshold = HifiDspPeqParameterFormat.GAIN_COLOR_THRESHOLD_DB
    val gainColor = when {
        band.gainDb > gainThreshold -> if (onDarkGlass || amColors.isDark) Color(0xFF5EE87F) else Color(0xFF1F9D42)
        band.gainDb < -gainThreshold -> if (onDarkGlass || amColors.isDark) Color(0xFFFFB84D) else Color(0xFFC96A00)
        else -> secondaryColor
    }
    val freqDisplay = HifiDspPeqParameterFormat.formatFrequency(band.frequencyHz)
    val gainDisplay = HifiDspPeqParameterFormat.formatDb(band.gainDb)
    val qDisplay = HifiDspPeqParameterFormat.formatQ(band.q)
    val chipBg = when {
        expanded -> accentColor.copy(alpha = if (onDarkGlass) 0.24f else 0.14f)
        onDarkGlass -> Color.White.copy(alpha = 0.12f)
        amColors.isDark -> Color.White.copy(alpha = 0.10f)
        else -> Color.Black.copy(alpha = 0.06f)
    }
    val chipFg = if (expanded) accentColor else primaryColor.copy(alpha = 0.85f)

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .automationTarget(
                    id = HifiDspAutomationTargets.PEQ_BAND_HEADER, type = AutomationTargetType.BUTTON,
                    label = freqDisplay, entryId = index.toString(), selected = expanded, enabled = enabled,
                    value = "$freqDisplay / $gainDisplay / Q $qDisplay", onClick = onToggleExpand,
                )
                .testTag("hifi_peq_band_${index}_header")
                .clickable(enabled = enabled, onClick = onToggleExpand)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(if (expanded) accentColor.copy(alpha = 0.20f) else secondaryColor.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "${index + 1}",
                    style = MochiTheme.textStyles.labelSmall.tabularNumbers.copy(fontWeight = FontWeight.Bold),
                    color = if (expanded) accentColor else secondaryColor,
                )
            }

            MochiListStatusChip(text = shortType, containerColor = chipBg, contentColor = chipFg)

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = freqDisplay,
                    style = AmTheme.typography.subhead.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                    color = primaryColor, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = HifiDspPeqParameterFormat.formatQLabel(band.q),
                    style = AmTheme.typography.caption1.tabularNumbers, color = secondaryColor, maxLines = 1,
                )
            }

            Text(
                text = gainDisplay,
                style = AmTheme.typography.subhead.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                color = gainColor, maxLines = 1,
            )

            Image(
                painter = rememberVectorPainter(if (expanded) WeiloMochiIcons.chevronDown() else WeiloMochiIcons.chevronForward()),
                contentDescription = null, colorFilter = ColorFilter.tint(secondaryColor), modifier = Modifier.size(13.dp),
            )

            Box(
                modifier = Modifier
                    .testTag("hifi_peq_band_${index}_remove")
                    .clip(CircleShape)
                    .clickable(enabled = enabled, onClick = onRemove)
                    .padding(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                WeiloMochiIcon(
                    spec = WeiloMochiIcons.Close,
                    tint = if (onDarkGlass) Color(0xFFFF6961) else amColors.destructive,
                    size = 14.dp,
                    contentDescription = stringResource(R.string.hifi_dsp_peq_remove_band),
                )
            }
        }

        if (expanded) {
            val editorBg = when {
                onDarkGlass -> Color.White.copy(alpha = 0.06f)
                amColors.isOled -> Color(0xFF141418)
                amColors.isDark -> Color(0xFF232328)
                else -> amColors.bgGroupedPrimary.copy(alpha = 0.72f)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
                    .clip(EqEditorInsetShape)
                    .background(editorBg, EqEditorInsetShape)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.hifi_dsp_peq_filter_type),
                        style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.Medium),
                        color = secondaryColor,
                    )
                    val selectedFilterIdx = PeqFilterType.entries.indexOf(band.type).coerceAtLeast(0)
                    WeiloMochiSegmentedControl(
                        items = PeqFilterShortLabels, selectedIndex = selectedFilterIdx,
                        onSelect = { idx -> PeqFilterType.entries.getOrNull(idx)?.let { onUpdate(band.copy(type = it)) } },
                        enabled = enabled, onDarkGlass = onDarkGlass, height = 32.dp,
                        optionTestTag = { idx -> "hifi_peq_band_${index}_${PeqFilterType.entries[idx].name}" },
                        modifier = Modifier.width(156.dp),
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                // Frequency (log scale 20..20000 Hz, exact 1 Hz step)
                DspMochiSliderRow(
                    title = stringResource(R.string.hifi_dsp_peq_center_freq), valueText = freqDisplay,
                    value = HifiDspUiReducer.normalizedLogFrequency(band.frequencyHz), range = 0f..1f,
                    enabled = enabled, onDarkGlass = onDarkGlass, testTag = "hifi_peq_band_${index}_freq", compactInset = true,
                    sliderAutomationTargetId = HifiDspAutomationTargets.PEQ_BAND_FREQ_SLIDER,
                    valueAutomationTargetId = HifiDspAutomationTargets.PEQ_BAND_FREQ_VALUE,
                    onValueClick = { onRequestNumericInput(PeqNumericField.FREQUENCY_HZ, band.frequencyHz) },
                    onValueChange = { t ->
                        onUpdate(band.copy(frequencyHz = HifiDspPeqParameterFormat.snapFrequencyHz(HifiDspUiReducer.frequencyFromNormalizedLog(t))))
                    },
                )

                // Gain (-24..+24 dB, 0.1 dB slider step, 0.01 dB manual entry, origin tick without dead-zone detent)
                DspMochiSliderRow(
                    title = stringResource(R.string.hifi_dsp_peq_gain), valueText = gainDisplay,
                    value = band.gainDb.toFloat(), range = -24f..24f, origin = 0f,
                    enabled = enabled, onDarkGlass = onDarkGlass, testTag = "hifi_peq_band_${index}_gain",
                    valueColor = gainColor, compactInset = true,
                    sliderAutomationTargetId = HifiDspAutomationTargets.PEQ_BAND_GAIN_SLIDER,
                    valueAutomationTargetId = HifiDspAutomationTargets.PEQ_BAND_GAIN_VALUE,
                    onValueClick = { onRequestNumericInput(PeqNumericField.GAIN_DB, band.gainDb) },
                    onValueChange = { raw -> onUpdate(band.copy(gainDb = HifiDspPeqParameterFormat.snapSliderDb(raw.toDouble()))) },
                )

                // Q (log scale 0.10..16.00, 0.01 step, %.2f display)
                DspMochiSliderRow(
                    title = stringResource(R.string.hifi_dsp_peq_q_factor), valueText = qDisplay,
                    value = HifiDspPeqParameterFormat.normalizedLogQ(band.q), range = 0f..1f,
                    enabled = enabled, onDarkGlass = onDarkGlass, testTag = "hifi_peq_band_${index}_q", compactInset = true,
                    sliderAutomationTargetId = HifiDspAutomationTargets.PEQ_BAND_Q_SLIDER,
                    valueAutomationTargetId = HifiDspAutomationTargets.PEQ_BAND_Q_VALUE,
                    onValueClick = { onRequestNumericInput(PeqNumericField.Q_FACTOR, band.q) },
                    onValueChange = { t -> onUpdate(band.copy(q = HifiDspPeqParameterFormat.qFromNormalizedLog(t))) },
                )
            }
        }
    }
}
