package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSlider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTextField
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.kyant.capsule.ContinuousRoundedRectangle
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

private val SafeVolumePresets = listOf(null, 40, 50, 60, 75, 85)
private val EditableDeviceCategories = listOf(
    AudioDeviceCategory.SPEAKER,
    AudioDeviceCategory.WIRED,
    AudioDeviceCategory.USB_DAC,
    AudioDeviceCategory.BLUETOOTH,
)

@Composable
internal fun HifiDspSheet(
    dspSettings: DspSettings,
    directBypass: Boolean,
    perDeviceProfilesEnabled: Boolean,
    perDeviceProfiles: Map<AudioDeviceCategory, PerDeviceAudioProfile>,
    activeDeviceCategory: AudioDeviceCategory? = null,
    onUpdateDspSettings: (DspSettings) -> Unit,
    onSetPerDeviceProfilesEnabled: (Boolean) -> Unit,
    onUpdatePerDeviceProfile: (PerDeviceAudioProfile) -> Unit,
    onDismiss: () -> Unit,
    visible: Boolean = true,
    anchorBoundsInRoot: Rect? = null,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    interceptBack: Boolean = true,
    onMountedChanged: ((Boolean) -> Unit)? = null,
) {
    NowPlayingAnchoredGlassOverlay(
        visible = visible,
        onDismiss = onDismiss,
        anchorBoundsInRoot = anchorBoundsInRoot,
        backdrop = backdrop,
        interceptBack = interceptBack,
        onMountedChanged = onMountedChanged,
    ) {
        val accentRed = AmTheme.colors.brandPrimary
        var selectedCategory by remember(activeDeviceCategory) {
            mutableStateOf(
                activeDeviceCategory?.takeIf { it in EditableDeviceCategories } ?: AudioDeviceCategory.WIRED,
            )
        }
        var showAutoEqImporter by remember { mutableStateOf(false) }
        var autoEqText by remember { mutableStateOf("") }
        var expandedBandIndex by remember { mutableStateOf<Int?>(0) }
        val autoEqPreview = remember(autoEqText) { HifiDspUiReducer.previewAutoEq(autoEqText) }
        val dspInteractive = !directBypass

        NowPlayingGlassOverlayHeader(
            title = stringResource(R.string.hifi_dsp_sheet_title),
            doneLabel = stringResource(R.string.signal_done),
            onDismiss = onDismiss,
            titleTestTag = "hifi_dsp_sheet",
            doneTestTag = "hifi_dsp_done",
        )

        AmHairlineDivider(color = Color(0x22FFFFFF))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 500.dp)
                .verticalScroll(rememberScrollState())
                .padding(top = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
                if (directBypass) {
                    Text(
                        text = stringResource(R.string.hifi_dsp_direct_bypass_banner),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = Color(0xFFFFD60A),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("hifi_dsp_direct_banner")
                            .clip(ContinuousRoundedRectangle(10.dp))
                            .background(Color(0x28FFD60A))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }

                // --- 1. 32-Band Parametric EQ + AutoEQ Import ---
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (dspInteractive) 1f else 0.45f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val peq = dspSettings.parametricEq
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.hifi_dsp_peq_title),
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                            )
                            Text(
                                text = "${peq.bands.size}/${ParametricEqSettings.MAX_BANDS}",
                                style = AmTheme.typography.caption1.tabularNumbers,
                                color = Color(0x99FFFFFF),
                            )
                        }
                        WeiloMochiSwitch(
                            checked = peq.enabled,
                            enabled = dspInteractive,
                            onCheckedChange = { enabled ->
                                onUpdateDspSettings(dspSettings.copy(parametricEq = peq.copy(enabled = enabled)))
                            },
                            onDarkGlass = true,
                            modifier = Modifier.testTag("hifi_peq_enable_switch"),
                        )
                    }

                    // Preamp slider
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.hifi_dsp_peq_preamp),
                            style = AmTheme.typography.caption1,
                            color = Color(0xCCFFFFFF),
                        )
                        WeiloMochiSlider(
                            value = peq.preampDb.toFloat(),
                            enabled = dspInteractive,
                            onValueChange = { raw ->
                                val snapped = ((raw * 2f).roundToInt() / 2.0).coerceIn(-24.0, 24.0)
                                onUpdateDspSettings(dspSettings.copy(parametricEq = peq.copy(preampDb = snapped)))
                            },
                            valueRange = -24f..24f,
                            origin = 0f,
                            detents = listOf(0f),
                            onDarkGlass = true,
                            modifier = Modifier.weight(1f).testTag("hifi_peq_preamp_slider"),
                        )
                        Text(
                            text = String.format(Locale.US, "%+.1fdB", peq.preampDb),
                            style = AmTheme.typography.caption1.tabularNumbers,
                            color = accentRed,
                            modifier = Modifier.width(56.dp),
                        )
                    }

                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DspPill(
                            label = stringResource(R.string.hifi_dsp_peq_add_band),
                            selected = false,
                            enabled = dspInteractive && peq.bands.size < ParametricEqSettings.MAX_BANDS,
                            testTag = "hifi_peq_add_band",
                            onClick = {
                                val nextIndex = peq.bands.size
                                onUpdateDspSettings(
                                    dspSettings.copy(parametricEq = HifiDspUiReducer.addDefaultPeqBand(peq)),
                                )
                                expandedBandIndex = nextIndex
                            },
                        )
                        DspPill(
                            label = stringResource(R.string.hifi_dsp_peq_autoeq_toggle),
                            selected = showAutoEqImporter,
                            enabled = dspInteractive,
                            testTag = "hifi_peq_autoeq_toggle",
                            onClick = { showAutoEqImporter = !showAutoEqImporter },
                        )
                    }

                    if (showAutoEqImporter && dspInteractive) {
                        AutoEqImportCard(
                            text = autoEqText,
                            preview = autoEqPreview,
                            onTextChange = { autoEqText = it },
                            onApply = {
                                onUpdateDspSettings(HifiDspUiReducer.applyAutoEq(dspSettings, autoEqPreview))
                                expandedBandIndex = 0
                                showAutoEqImporter = false
                            },
                        )
                    }

                    // Keep collapsed/inactive PEQ bands lightweight so 32 AutoEQ bands never compose 96 sliders at once.
                    val activeExpandedBand = expandedBandIndex?.takeIf { it in peq.bands.indices }
                    peq.bands.forEachIndexed { index, band ->
                        val isBandExpanded = peq.enabled && dspInteractive && activeExpandedBand == index
                        PeqBandEditorCard(
                            index = index,
                            band = band,
                            enabled = dspInteractive,
                            expanded = isBandExpanded,
                            onToggleExpand = {
                                if (peq.enabled && dspInteractive) {
                                    expandedBandIndex = if (activeExpandedBand == index) null else index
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
                                expandedBandIndex = when {
                                    activeExpandedBand == null -> null
                                    activeExpandedBand == index -> null
                                    activeExpandedBand > index -> activeExpandedBand - 1
                                    else -> activeExpandedBand
                                }
                                onUpdateDspSettings(
                                    dspSettings.copy(parametricEq = HifiDspUiReducer.removePeqBand(peq, index)),
                                )
                            },
                        )
                    }
                }

                AmHairlineDivider(color = Color(0x22FFFFFF))

                // --- 2. Acoustics & Output Protection ---
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (dspInteractive) 1f else 0.45f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.hifi_dsp_acoustics_title),
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                    )

                    // Crossfeed
                    LabeledSliderRow(
                        label = stringResource(R.string.hifi_dsp_crossfeed),
                        valueText = "${(dspSettings.crossfeed * 100f).roundToInt()}%",
                        value = dspSettings.crossfeed,
                        range = 0f..1f,
                        enabled = dspInteractive,
                        testTag = "hifi_crossfeed_slider",
                        onValueChange = { raw ->
                            val snapped = (raw * 20f).roundToInt() / 20f
                            onUpdateDspSettings(dspSettings.copy(crossfeed = DspSettings.sanitizeCrossfeed(snapped)))
                        },
                    )

                    // Balance
                    LabeledSliderRow(
                        label = stringResource(R.string.hifi_dsp_balance),
                        valueText = HifiDspUiReducer.formatBalance(dspSettings.balance),
                        value = dspSettings.balance,
                        range = -1f..1f,
                        origin = 0f,
                        detents = listOf(0f),
                        enabled = dspInteractive,
                        testTag = "hifi_balance_slider",
                        onValueChange = { raw ->
                            val snapped = (raw * 20f).roundToInt() / 20f
                            onUpdateDspSettings(dspSettings.copy(balance = DspSettings.sanitizeBalance(snapped)))
                        },
                    )

                    // Mono check
                    DspSwitchRow(
                        title = stringResource(R.string.hifi_dsp_mono),
                        subtitle = null,
                        checked = dspSettings.mono,
                        enabled = dspInteractive,
                        testTag = "hifi_mono_switch",
                        onCheckedChange = { onUpdateDspSettings(dspSettings.copy(mono = it)) },
                    )

                    // Limiter + Threshold
                    DspSwitchRow(
                        title = stringResource(R.string.hifi_dsp_limiter),
                        subtitle = null,
                        checked = dspSettings.limiter.enabled,
                        enabled = dspInteractive,
                        testTag = "hifi_limiter_switch",
                        onCheckedChange = { enabled ->
                            onUpdateDspSettings(
                                dspSettings.copy(limiter = dspSettings.limiter.copy(enabled = enabled)),
                            )
                        },
                    )
                    if (dspSettings.limiter.enabled) {
                        LabeledSliderRow(
                            label = stringResource(R.string.hifi_dsp_limiter_threshold),
                            valueText = String.format(Locale.US, "%.1f dB", dspSettings.limiter.thresholdDb),
                            value = dspSettings.limiter.thresholdDb.toFloat(),
                            range = -24f..0f,
                            enabled = dspInteractive,
                            testTag = "hifi_limiter_threshold_slider",
                            onValueChange = { raw ->
                                val snapped = ((raw * 2f).roundToInt() / 2.0).coerceIn(-24.0, 0.0)
                                onUpdateDspSettings(
                                    dspSettings.copy(limiter = dspSettings.limiter.copy(thresholdDb = snapped)),
                                )
                            },
                        )
                    }

                    // TPDF Dither
                    DspSwitchRow(
                        title = stringResource(R.string.hifi_dsp_dither),
                        subtitle = null,
                        checked = dspSettings.dither == DitherMode.TPDF,
                        enabled = dspInteractive,
                        testTag = "hifi_dither_switch",
                        onCheckedChange = { enabled ->
                            onUpdateDspSettings(
                                dspSettings.copy(dither = if (enabled) DitherMode.TPDF else DitherMode.OFF),
                            )
                        },
                    )

                    // ReplayGain prevent clipping
                    DspSwitchRow(
                        title = stringResource(R.string.hifi_dsp_rg_prevent_clipping),
                        subtitle = null,
                        checked = dspSettings.replayGainPreventClipping,
                        enabled = dspInteractive,
                        testTag = "hifi_rg_clip_switch",
                        onCheckedChange = {
                            onUpdateDspSettings(dspSettings.copy(replayGainPreventClipping = it))
                        },
                    )
                }

                AmHairlineDivider(color = Color(0x22FFFFFF))

                // --- 3. Per-Device Profile ---
                PerDeviceProfileSection(
                    enabled = perDeviceProfilesEnabled,
                    selectedCategory = selectedCategory,
                    profile = HifiDspUiReducer.resolveProfile(perDeviceProfiles, selectedCategory),
                    onToggleEnabled = onSetPerDeviceProfilesEnabled,
                    onSelectCategory = { selectedCategory = it },
                    onUpdateProfile = onUpdatePerDeviceProfile,
                )
            }
    }
}

@Composable
private fun AutoEqImportCard(
    text: String,
    preview: AutoEqPreviewUiState,
    onTextChange: (String) -> Unit,
    onApply: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ContinuousRoundedRectangle(12.dp))
            .background(Color(0x1FFFFFFF))
            .border(0.75.dp, Color(0x33FFFFFF), ContinuousRoundedRectangle(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WeiloMochiTextField(
            value = text,
            onValueChange = onTextChange,
            placeholder = stringResource(R.string.hifi_dsp_peq_autoeq_hint),
            singleLine = false,
            maxLines = 6,
            onDarkGlass = true,
            textStyle = AmTheme.typography.caption1,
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
            style = AmTheme.typography.caption1.tabularNumbers,
            color = if (preview.canApply) Color(0xFF30D158) else Color(0x99FFFFFF),
            modifier = Modifier.testTag("hifi_autoeq_preview"),
        )
        DspPill(
            label = stringResource(R.string.hifi_dsp_peq_autoeq_apply),
            selected = preview.canApply,
            enabled = preview.canApply,
            testTag = "hifi_autoeq_apply",
            onClick = onApply,
        )
    }
}

@Composable
private fun PeqBandEditorCard(
    index: Int,
    band: PeqBand,
    enabled: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onUpdate: (PeqBand) -> Unit,
    onRemove: () -> Unit,
) {
    val shortType = when (band.type) {
        PeqFilterType.PEAK -> "PK"
        PeqFilterType.LOW_SHELF -> "LS"
        PeqFilterType.HIGH_SHELF -> "HS"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ContinuousRoundedRectangle(10.dp))
            .background(Color(0x18FFFFFF))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("hifi_peq_band_${index}_header")
                .clickable(enabled = enabled, onClick = onToggleExpand),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = rememberVectorPainter(
                        if (expanded) WeiloMochiIcons.chevronDown() else WeiloMochiIcons.chevronForward(),
                    ),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(Color(0x99FFFFFF)),
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = "#${index + 1}",
                    style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                )
                if (expanded) {
                    PeqFilterType.entries.forEach { filterType ->
                        val shortLabel = when (filterType) {
                            PeqFilterType.PEAK -> "PK"
                            PeqFilterType.LOW_SHELF -> "LS"
                            PeqFilterType.HIGH_SHELF -> "HS"
                        }
                        DspPill(
                            label = shortLabel,
                            selected = band.type == filterType,
                            enabled = enabled,
                            testTag = "hifi_peq_band_${index}_${filterType.name}",
                            onClick = { onUpdate(band.copy(type = filterType)) },
                        )
                    }
                } else {
                    Text(
                        text = String.format(
                            Locale.US,
                            "%s · %s · %+.1fdB · Q%.1f",
                            shortType,
                            HifiDspUiReducer.formatFrequency(band.frequencyHz),
                            band.gainDb,
                            band.q,
                        ),
                        style = AmTheme.typography.caption1.tabularNumbers,
                        color = Color(0xB3FFFFFF),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .testTag("hifi_peq_band_${index}_remove")
                    .clickable(enabled = enabled, onClick = onRemove)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(WeiloMochiIcons.close()),
                    contentDescription = "删除频段",
                    colorFilter = ColorFilter.tint(Color(0xFFFF6961)),
                    modifier = Modifier.size(14.dp),
                )
            }
        }

        if (expanded) {
            // Frequency (log scale 20..20000 Hz)
            val logMin = ln(20.0)
            val logMax = ln(20_000.0)
            val freqPos = ((ln(band.frequencyHz.coerceIn(20.0, 20_000.0)) - logMin) / (logMax - logMin)).toFloat()
            LabeledSliderRow(
                label = "Fc",
                valueText = HifiDspUiReducer.formatFrequency(band.frequencyHz),
                value = freqPos,
                range = 0f..1f,
                enabled = enabled,
                testTag = "hifi_peq_band_${index}_freq",
                onValueChange = { t ->
                    val hz = kotlin.math.E.pow(logMin + t.coerceIn(0f, 1f) * (logMax - logMin))
                    onUpdate(band.copy(frequencyHz = hz.roundToInt().toDouble().coerceIn(20.0, 20_000.0)))
                },
            )

            // Gain (-24..+24 dB)
            LabeledSliderRow(
                label = "Gain",
                valueText = String.format(Locale.US, "%+.1fdB", band.gainDb),
                value = band.gainDb.toFloat(),
                range = -24f..24f,
                origin = 0f,
                detents = listOf(0f),
                enabled = enabled,
                testTag = "hifi_peq_band_${index}_gain",
                onValueChange = { raw ->
                    val snapped = ((raw * 2f).roundToInt() / 2.0).coerceIn(-24.0, 24.0)
                    onUpdate(band.copy(gainDb = snapped))
                },
            )

            // Q (0.1..10.0)
            LabeledSliderRow(
                label = "Q",
                valueText = String.format(Locale.US, "%.1f", band.q),
                value = band.q.toFloat().coerceIn(0.1f, 10f),
                range = 0.1f..10f,
                enabled = enabled,
                testTag = "hifi_peq_band_${index}_q",
                onValueChange = { raw ->
                    val snapped = ((raw * 10f).roundToInt() / 10.0).coerceIn(0.1, 10.0)
                    onUpdate(band.copy(q = snapped))
                },
            )
        }
    }
}

@Composable
private fun PerDeviceProfileSection(
    enabled: Boolean,
    selectedCategory: AudioDeviceCategory,
    profile: PerDeviceAudioProfile,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectCategory: (AudioDeviceCategory) -> Unit,
    onUpdateProfile: (PerDeviceAudioProfile) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.hifi_per_device_title),
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
        )
        DspSwitchRow(
            title = stringResource(R.string.hifi_per_device_enable),
            subtitle = null,
            checked = enabled,
            enabled = true,
            testTag = "hifi_per_device_enable_switch",
            onCheckedChange = onToggleEnabled,
        )

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            EditableDeviceCategories.forEach { category ->
                DspPill(
                    label = category.displayName,
                    selected = category == selectedCategory,
                    enabled = enabled,
                    testTag = "hifi_device_tab_${category.name}",
                    onClick = { onSelectCategory(category) },
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (enabled) 1f else 0.45f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DspSwitchRow(
                title = stringResource(R.string.hifi_per_device_direct),
                subtitle = null,
                checked = profile.directBypass,
                enabled = enabled,
                testTag = "hifi_device_direct_switch",
                onCheckedChange = { onUpdateProfile(profile.copy(directBypass = it)) },
            )
            DspSwitchRow(
                title = stringResource(R.string.hifi_per_device_peq),
                subtitle = null,
                checked = profile.peq.enabled,
                enabled = enabled && !profile.directBypass,
                testTag = "hifi_device_peq_switch",
                onCheckedChange = { peqOn ->
                    onUpdateProfile(profile.copy(peq = profile.peq.copy(enabled = peqOn)))
                },
            )
            Text(
                text = stringResource(R.string.hifi_per_device_safe_volume),
                style = AmTheme.typography.caption1,
                color = Color(0xCCFFFFFF),
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SafeVolumePresets.forEach { pct ->
                    DspPill(
                        label = pct?.let { "$it%" } ?: stringResource(R.string.hifi_per_device_safe_volume_off),
                        selected = profile.safeVolumeRestorePercent == pct,
                        enabled = enabled,
                        testTag = "hifi_device_safe_vol_${pct ?: "off"}",
                        onClick = { onUpdateProfile(profile.copy(safeVolumeRestorePercent = pct)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LabeledSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    testTag: String,
    onValueChange: (Float) -> Unit,
    origin: Float? = null,
    detents: List<Float> = emptyList(),
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            style = AmTheme.typography.caption1,
            color = Color(0xCCFFFFFF),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(68.dp),
        )
        WeiloMochiSlider(
            value = value.coerceIn(range),
            enabled = enabled,
            onValueChange = onValueChange,
            valueRange = range,
            origin = origin,
            detents = detents,
            onDarkGlass = true,
            modifier = Modifier
                .weight(1f)
                .testTag(testTag),
        )
        Text(
            text = valueText,
            style = AmTheme.typography.caption1.tabularNumbers,
            color = Color(0xCCFFFFFF),
            modifier = Modifier.width(56.dp),
        )
    }
}

@Composable
private fun DspSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    enabled: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(text = title, style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium), color = Color.White)
            if (!subtitle.isNullOrBlank()) {
                Text(text = subtitle, fontSize = 11.sp, color = Color(0x99FFFFFF))
            }
        }
        WeiloMochiSwitch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            onDarkGlass = true,
            modifier = Modifier.testTag(testTag),
        )
    }
}

@Composable
private fun DspPill(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    Text(
        text = label,
        style = AmTheme.typography.caption1.copy(
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        ),
        color = when {
            !enabled -> Color(0x66FFFFFF)
            selected -> Color.Black
            else -> Color.White
        },
        modifier = Modifier
            .testTag(testTag)
            .clip(AmShapes.Pill)
            .background(
                when {
                    !enabled -> Color(0x14FFFFFF)
                    selected -> Color.White
                    else -> Color(0x26FFFFFF)
                },
                AmShapes.Pill,
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}
