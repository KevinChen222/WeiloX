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
import androidx.compose.runtime.remember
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
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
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
    val hasNonFlatAdjustments = abs(peq.preampDb) > 0.01 || peq.bands.any { abs(it.gainDb) > 0.01 }
    val secondaryColor = if (onDarkGlass) Color.White.copy(alpha = 0.64f) else amColors.labelSecondary
    val accentColor = if (onDarkGlass) AmDarkColors.brandPrimary else amColors.brandText

    WeiloMochiListSection(
        header = stringResource(R.string.hifi_dsp_peq_title),
        footer = if (peq.bands.isEmpty()) {
            stringResource(R.string.hifi_dsp_peq_empty_footer)
        } else {
            null
        },
        onDarkGlass = onDarkGlass,
        animateHeight = false,
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (dspInteractive) 1f else 0.48f),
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
                    peq.preampDb,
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
                WeiloMochiChip(
                    label = stringResource(R.string.hifi_dsp_peq_add_band),
                    selected = false,
                    enabled = dspInteractive && peq.bands.size < ParametricEqSettings.MAX_BANDS,
                    onDarkGlass = onDarkGlass,
                    onClick = {
                        val nextIndex = peq.bands.size
                        onUpdateDspSettings(
                            dspSettings.copy(parametricEq = HifiDspUiReducer.addDefaultPeqBand(peq)),
                        )
                        onExpandedBandIndexChange(nextIndex)
                    },
                    modifier = Modifier.testTag("hifi_peq_add_band"),
                )
                WeiloMochiChip(
                    label = stringResource(R.string.hifi_dsp_peq_autoeq_toggle),
                    selected = showAutoEqImporter,
                    enabled = dspInteractive,
                    onDarkGlass = onDarkGlass,
                    onClick = onToggleAutoEqImporter,
                    modifier = Modifier.testTag("hifi_peq_autoeq_toggle"),
                )
            }

            if (hasNonFlatAdjustments) {
                WeiloMochiHoldButton(
                    onConfirm = {
                        onUpdateDspSettings(
                            dspSettings.copy(parametricEq = HifiDspUiReducer.resetPeqGainsToFlat(peq)),
                        )
                    },
                    enabled = dspInteractive,
                    destructive = true,
                    onDarkGlass = onDarkGlass,
                    minHeight = 42.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("hifi_peq_reset_flat"),
                ) {
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.Refresh,
                        size = 16.dp,
                    )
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

        // Pre-amp Mochi Slider Row
        DspMochiSliderRow(
            title = stringResource(R.string.hifi_dsp_peq_preamp),
            valueText = String.format(Locale.US, "%+.1f dB", peq.preampDb),
            value = peq.preampDb.toFloat(),
            range = -24f..24f,
            enabled = dspInteractive,
            onDarkGlass = onDarkGlass,
            testTag = "hifi_peq_preamp_slider",
            origin = 0f,
            detents = listOf(0f),
            valueColor = if (abs(peq.preampDb) > 0.05) accentColor else secondaryColor,
            onValueChange = { raw ->
                val snapped = ((raw * 2f).roundToInt() / 2.0).coerceIn(-24.0, 24.0)
                onUpdateDspSettings(dspSettings.copy(parametricEq = peq.copy(preampDb = snapped)))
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
                        dspSettings.copy(
                            parametricEq = HifiDspUiReducer.updatePeqBand(peq, index) { updated },
                        ),
                    )
                },
                onRemove = {
                    onExpandedBandIndexChange(
                        when {
                            activeExpandedBand == null -> null
                            activeExpandedBand == index -> null
                            activeExpandedBand > index -> activeExpandedBand - 1
                            else -> activeExpandedBand
                        },
                    )
                    onUpdateDspSettings(
                        dspSettings.copy(parametricEq = HifiDspUiReducer.removePeqBand(peq, index)),
                    )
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
            value = text,
            onValueChange = onTextChange,
            placeholder = stringResource(R.string.hifi_dsp_peq_autoeq_hint),
            singleLine = false,
            maxLines = 6,
            onDarkGlass = onDarkGlass,
            textStyle = MochiTheme.textStyles.footnote,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("hifi_autoeq_input"),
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
            onClick = onApply,
            enabled = preview.canApply,
            style = MochiButtonStyle.Filled,
            onDarkGlass = onDarkGlass,
            minHeight = 38.dp,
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
    val gainColor = when {
        band.gainDb > 0.05 -> if (onDarkGlass || amColors.isDark) Color(0xFF5EE87F) else Color(0xFF1F9D42)
        band.gainDb < -0.05 -> if (onDarkGlass || amColors.isDark) Color(0xFFFFB84D) else Color(0xFFC96A00)
        else -> secondaryColor
    }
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
                    .background(
                        if (expanded) accentColor.copy(alpha = 0.20f) else secondaryColor.copy(alpha = 0.14f),
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "${index + 1}",
                    style = MochiTheme.textStyles.labelSmall.tabularNumbers.copy(fontWeight = FontWeight.Bold),
                    color = if (expanded) accentColor else secondaryColor,
                )
            }

            MochiListStatusChip(
                text = shortType,
                containerColor = chipBg,
                contentColor = chipFg,
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = HifiDspUiReducer.formatFrequency(band.frequencyHz),
                    style = AmTheme.typography.subhead.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                    color = primaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = String.format(Locale.US, "Q %.1f", band.q),
                    style = AmTheme.typography.caption1.tabularNumbers,
                    color = secondaryColor,
                    maxLines = 1,
                )
            }

            Text(
                text = String.format(Locale.US, "%+.1f dB", band.gainDb),
                style = AmTheme.typography.subhead.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                color = gainColor,
                maxLines = 1,
            )

            Image(
                painter = rememberVectorPainter(
                    if (expanded) WeiloMochiIcons.chevronDown() else WeiloMochiIcons.chevronForward(),
                ),
                contentDescription = null,
                colorFilter = ColorFilter.tint(secondaryColor),
                modifier = Modifier.size(13.dp),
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
                        items = PeqFilterShortLabels,
                        selectedIndex = selectedFilterIdx,
                        onSelect = { idx ->
                            PeqFilterType.entries.getOrNull(idx)?.let { filterType ->
                                onUpdate(band.copy(type = filterType))
                            }
                        },
                        enabled = enabled,
                        onDarkGlass = onDarkGlass,
                        height = 32.dp,
                        optionTestTag = { idx -> "hifi_peq_band_${index}_${PeqFilterType.entries[idx].name}" },
                        modifier = Modifier.width(156.dp),
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                // Frequency (log scale 20..20000 Hz)
                val freqPos = HifiDspUiReducer.normalizedLogFrequency(band.frequencyHz)
                DspMochiSliderRow(
                    title = stringResource(R.string.hifi_dsp_peq_center_freq),
                    valueText = HifiDspUiReducer.formatFrequency(band.frequencyHz),
                    value = freqPos,
                    range = 0f..1f,
                    enabled = enabled,
                    onDarkGlass = onDarkGlass,
                    testTag = "hifi_peq_band_${index}_freq",
                    horizontalPadding = 0.dp,
                    verticalPadding = 4.dp,
                    onValueChange = { t ->
                        val hz = HifiDspUiReducer.frequencyFromNormalizedLog(t)
                        onUpdate(band.copy(frequencyHz = hz.roundToInt().toDouble().coerceIn(20.0, 20_000.0)))
                    },
                )

                // Gain (-24..+24 dB)
                DspMochiSliderRow(
                    title = stringResource(R.string.hifi_dsp_peq_gain),
                    valueText = String.format(Locale.US, "%+.1f dB", band.gainDb),
                    value = band.gainDb.toFloat(),
                    range = -24f..24f,
                    origin = 0f,
                    detents = listOf(0f),
                    enabled = enabled,
                    onDarkGlass = onDarkGlass,
                    testTag = "hifi_peq_band_${index}_gain",
                    valueColor = gainColor,
                    horizontalPadding = 0.dp,
                    verticalPadding = 4.dp,
                    onValueChange = { raw ->
                        val snapped = ((raw * 2f).roundToInt() / 2.0).coerceIn(-24.0, 24.0)
                        onUpdate(band.copy(gainDb = snapped))
                    },
                )

                // Q (0.1..10.0)
                DspMochiSliderRow(
                    title = stringResource(R.string.hifi_dsp_peq_q_factor),
                    valueText = String.format(Locale.US, "%.1f", band.q),
                    value = band.q.toFloat().coerceIn(0.1f, 10f),
                    range = 0.1f..10f,
                    enabled = enabled,
                    onDarkGlass = onDarkGlass,
                    testTag = "hifi_peq_band_${index}_q",
                    horizontalPadding = 0.dp,
                    verticalPadding = 4.dp,
                    onValueChange = { raw ->
                        val snapped = ((raw * 10f).roundToInt() / 10.0).coerceIn(0.1, 10.0)
                        onUpdate(band.copy(q = snapped))
                    },
                )
            }
        }
    }
}
