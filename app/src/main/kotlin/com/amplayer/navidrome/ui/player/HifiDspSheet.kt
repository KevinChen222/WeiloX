package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSlider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTextField
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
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
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.MochiBlurVisibility
import ui.feice.mochi.effect.mask.mochiScrollFadeMask
import ui.feice.mochi.effect.overscroll.mochiContainedScroll
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.theme.MochiTheme

private val SafeVolumePresets = listOf(null, 40, 50, 60, 75, 85)
private val PeqFilterShortLabels = listOf("PK", "LS", "HS")
internal val EditableDeviceCategories = listOf(
    AudioDeviceCategory.SPEAKER,
    AudioDeviceCategory.WIRED,
    AudioDeviceCategory.USB_DAC,
    AudioDeviceCategory.BLUETOOTH,
)

@Composable
private fun localizedDeviceCategoryLabels(): List<String> = listOf(
    stringResource(R.string.hifi_device_category_speaker),
    stringResource(R.string.hifi_device_category_wired),
    stringResource(R.string.hifi_device_category_usb_dac),
    stringResource(R.string.hifi_device_category_bluetooth),
)

private val EqChartGridFreqsHz = listOf(60.0, 250.0, 1_000.0, 4_000.0, 16_000.0)
private val EqChartGridLabels = listOf("60", "250", "1k", "4k", "16k")
private val EqChartShape = RoundedCornerShape(16.dp)
private val EqEditorInsetShape = RoundedCornerShape(14.dp)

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
        var selectedCategory by remember(activeDeviceCategory) {
            mutableStateOf(
                activeDeviceCategory?.takeIf { it in EditableDeviceCategories } ?: AudioDeviceCategory.WIRED,
            )
        }
        var showAutoEqImporter by remember { mutableStateOf(false) }
        var autoEqText by remember { mutableStateOf("") }
        var expandedBandIndex by remember { mutableStateOf<Int?>(0) }

        NowPlayingGlassOverlayHeader(
            title = stringResource(R.string.hifi_dsp_sheet_title),
            doneLabel = stringResource(R.string.signal_done),
            onDismiss = onDismiss,
            titleTestTag = "hifi_dsp_sheet",
            doneTestTag = "hifi_dsp_done",
        )

        AmHairlineDivider(color = Color(0x22FFFFFF))

        val sheetScrollState = rememberScrollState()
        val sheetOverscroll = rememberMochiOverscrollEffect()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 500.dp)
                .mochiContainedScroll(sheetOverscroll)
                .mochiScrollFadeMask(sheetScrollState, extent = 16.dp)
                .verticalScroll(sheetScrollState, overscrollEffect = sheetOverscroll)
                .padding(top = 14.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (directBypass) {
                HifiDspDirectBypassBanner(
                    onDarkGlass = true,
                    onDisableDirectBypass = null,
                )
            }

            HifiDspPeqSection(
                dspSettings = dspSettings,
                dspInteractive = !directBypass,
                onDarkGlass = true,
                showAutoEqImporter = showAutoEqImporter,
                onToggleAutoEqImporter = { showAutoEqImporter = !showAutoEqImporter },
                autoEqText = autoEqText,
                onAutoEqTextChange = { autoEqText = it },
                expandedBandIndex = expandedBandIndex,
                onExpandedBandIndexChange = { expandedBandIndex = it },
                onUpdateDspSettings = onUpdateDspSettings,
            )

            HifiDspAcousticsSection(
                dspSettings = dspSettings,
                dspInteractive = !directBypass,
                onDarkGlass = true,
                onUpdateDspSettings = onUpdateDspSettings,
            )

            HifiDspPerDeviceSection(
                enabled = perDeviceProfilesEnabled,
                selectedCategory = selectedCategory,
                activeDeviceCategory = activeDeviceCategory,
                profile = HifiDspUiReducer.resolveProfile(perDeviceProfiles, selectedCategory),
                onDarkGlass = true,
                onToggleEnabled = onSetPerDeviceProfilesEnabled,
                onSelectCategory = { selectedCategory = it },
                onUpdateProfile = onUpdatePerDeviceProfile,
            )
        }
    }
}

@Composable
internal fun HifiDspDirectBypassBanner(
    onDarkGlass: Boolean,
    onDisableDirectBypass: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    WeiloMochiTipBanner(
        title = stringResource(R.string.hifi_dsp_direct_bypass_banner),
        tone = WeiloTipBannerTone.Warning,
        actionLabel = if (onDisableDirectBypass != null) {
            stringResource(R.string.hifi_dsp_disable_direct_action)
        } else {
            null
        },
        onAction = onDisableDirectBypass,
        onDarkGlass = onDarkGlass,
        modifier = modifier
            .fillMaxWidth()
            .testTag("hifi_dsp_direct_banner"),
    )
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
                contentPadding = PaddingValues(0.dp),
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
                if (hasNonFlatAdjustments) {
                    WeiloMochiChip(
                        label = stringResource(R.string.hifi_dsp_peq_reset_flat),
                        selected = false,
                        enabled = dspInteractive,
                        onDarkGlass = onDarkGlass,
                        onClick = {
                            onUpdateDspSettings(
                                dspSettings.copy(parametricEq = HifiDspUiReducer.resetPeqGainsToFlat(peq)),
                            )
                        },
                        modifier = Modifier.testTag("hifi_peq_reset_flat"),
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
internal fun HifiDspAcousticsSection(
    dspSettings: DspSettings,
    dspInteractive: Boolean,
    onDarkGlass: Boolean,
    onUpdateDspSettings: (DspSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val amColors = AmTheme.colors
    val accentColor = if (onDarkGlass) AmDarkColors.brandPrimary else amColors.brandText
    val secondaryColor = if (onDarkGlass) Color.White.copy(alpha = 0.64f) else amColors.labelSecondary

    WeiloMochiListSection(
        header = stringResource(R.string.hifi_dsp_acoustics_title),
        onDarkGlass = onDarkGlass,
        animateHeight = false,
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (dspInteractive) 1f else 0.48f),
    ) {
        DspMochiSliderRow(
            title = stringResource(R.string.hifi_dsp_crossfeed),
            valueText = "${(dspSettings.crossfeed * 100f).roundToInt()}%",
            value = dspSettings.crossfeed,
            range = 0f..1f,
            enabled = dspInteractive,
            onDarkGlass = onDarkGlass,
            testTag = "hifi_crossfeed_slider",
            valueColor = if (dspSettings.crossfeed > 0.001f) accentColor else secondaryColor,
            onValueChange = { raw ->
                val snapped = (raw * 20f).roundToInt() / 20f
                onUpdateDspSettings(dspSettings.copy(crossfeed = DspSettings.sanitizeCrossfeed(snapped)))
            },
        )

        DspMochiSliderRow(
            title = stringResource(R.string.hifi_dsp_balance),
            valueText = HifiDspUiReducer.formatBalance(
                balance = dspSettings.balance,
                centerLabel = stringResource(R.string.hifi_dsp_balance_center),
            ),
            value = dspSettings.balance,
            range = -1f..1f,
            origin = 0f,
            detents = listOf(0f),
            enabled = dspInteractive,
            onDarkGlass = onDarkGlass,
            testTag = "hifi_balance_slider",
            valueColor = if (abs(dspSettings.balance) > 0.01f) accentColor else secondaryColor,
            onValueChange = { raw ->
                val snapped = (raw * 20f).roundToInt() / 20f
                onUpdateDspSettings(dspSettings.copy(balance = DspSettings.sanitizeBalance(snapped)))
            },
        )

        DspMochiSwitchRow(
            title = stringResource(R.string.hifi_dsp_mono),
            subtitle = stringResource(R.string.hifi_dsp_mono_summary),
            checked = dspSettings.mono,
            enabled = dspInteractive,
            onDarkGlass = onDarkGlass,
            testTag = "hifi_mono_switch",
            onCheckedChange = { onUpdateDspSettings(dspSettings.copy(mono = it)) },
        )

        DspMochiSwitchRow(
            title = stringResource(R.string.hifi_dsp_limiter),
            subtitle = if (dspSettings.limiter.enabled) {
                stringResource(R.string.hifi_dsp_limiter_subtitle, dspSettings.limiter.thresholdDb)
            } else {
                null
            },
            checked = dspSettings.limiter.enabled,
            enabled = dspInteractive,
            onDarkGlass = onDarkGlass,
            testTag = "hifi_limiter_switch",
            onCheckedChange = { enabled ->
                onUpdateDspSettings(
                    dspSettings.copy(limiter = dspSettings.limiter.copy(enabled = enabled)),
                )
            },
        )

        if (dspSettings.limiter.enabled) {
            DspMochiSliderRow(
                title = stringResource(R.string.hifi_dsp_limiter_threshold),
                valueText = String.format(Locale.US, "%.1f dB", dspSettings.limiter.thresholdDb),
                value = dspSettings.limiter.thresholdDb.toFloat(),
                range = -24f..0f,
                enabled = dspInteractive,
                onDarkGlass = onDarkGlass,
                testTag = "hifi_limiter_threshold_slider",
                valueColor = accentColor,
                onValueChange = { raw ->
                    val snapped = ((raw * 2f).roundToInt() / 2.0).coerceIn(-24.0, 0.0)
                    onUpdateDspSettings(
                        dspSettings.copy(limiter = dspSettings.limiter.copy(thresholdDb = snapped)),
                    )
                },
            )
        }

        DspMochiSwitchRow(
            title = stringResource(R.string.hifi_dsp_dither),
            subtitle = stringResource(R.string.hifi_dsp_dither_summary),
            checked = dspSettings.dither == DitherMode.TPDF,
            enabled = dspInteractive,
            onDarkGlass = onDarkGlass,
            testTag = "hifi_dither_switch",
            onCheckedChange = { enabled ->
                onUpdateDspSettings(
                    dspSettings.copy(dither = if (enabled) DitherMode.TPDF else DitherMode.OFF),
                )
            },
        )

        DspMochiSwitchRow(
            title = stringResource(R.string.hifi_dsp_rg_prevent_clipping),
            subtitle = null,
            checked = dspSettings.replayGainPreventClipping,
            enabled = dspInteractive,
            onDarkGlass = onDarkGlass,
            testTag = "hifi_rg_clip_switch",
            onCheckedChange = {
                onUpdateDspSettings(dspSettings.copy(replayGainPreventClipping = it))
            },
        )
    }
}

@Composable
internal fun HifiDspPerDeviceSection(
    enabled: Boolean,
    selectedCategory: AudioDeviceCategory,
    activeDeviceCategory: AudioDeviceCategory?,
    profile: PerDeviceAudioProfile,
    onDarkGlass: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectCategory: (AudioDeviceCategory) -> Unit,
    onUpdateProfile: (PerDeviceAudioProfile) -> Unit,
    modifier: Modifier = Modifier,
) {
    val amColors = AmTheme.colors
    val primaryColor = if (onDarkGlass) Color.White else amColors.labelPrimary
    val secondaryColor = if (onDarkGlass) Color.White.copy(alpha = 0.64f) else amColors.labelSecondary

    WeiloMochiListSection(
        header = stringResource(R.string.hifi_per_device_title),
        onDarkGlass = onDarkGlass,
        animateHeight = false,
        modifier = modifier.fillMaxWidth(),
    ) {
        DspMochiSwitchRow(
            title = stringResource(R.string.hifi_per_device_enable),
            subtitle = stringResource(R.string.hifi_per_device_enable_summary),
            checked = enabled,
            enabled = true,
            onDarkGlass = onDarkGlass,
            testTag = "hifi_per_device_enable_switch",
            onCheckedChange = onToggleEnabled,
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.hifi_per_device_select_category),
                    style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.Medium),
                    color = secondaryColor,
                )
                if (activeDeviceCategory != null && activeDeviceCategory == selectedCategory) {
                    MochiListStatusChip(
                        text = stringResource(R.string.hifi_per_device_active_badge),
                        containerColor = Color(0xFF30D158).copy(alpha = if (onDarkGlass) 0.22f else 0.14f),
                        contentColor = if (onDarkGlass || amColors.isDark) Color(0xFF5EE87F) else Color(0xFF1F9D42),
                    )
                }
            }
            val selectedCategoryIdx = EditableDeviceCategories.indexOf(selectedCategory).coerceAtLeast(0)
            val deviceCategoryLabels = localizedDeviceCategoryLabels()
            WeiloMochiSegmentedControl(
                items = deviceCategoryLabels,
                selectedIndex = selectedCategoryIdx,
                onSelect = { idx ->
                    EditableDeviceCategories.getOrNull(idx)?.let(onSelectCategory)
                },
                enabled = enabled,
                onDarkGlass = onDarkGlass,
                height = 36.dp,
                optionTestTag = { idx -> "hifi_device_tab_${EditableDeviceCategories[idx].name}" },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        DspMochiSwitchRow(
            title = stringResource(R.string.hifi_per_device_direct),
            subtitle = null,
            checked = profile.directBypass,
            enabled = enabled,
            onDarkGlass = onDarkGlass,
            testTag = "hifi_device_direct_switch",
            onCheckedChange = { onUpdateProfile(profile.copy(directBypass = it)) },
        )

        DspMochiSwitchRow(
            title = stringResource(R.string.hifi_per_device_peq),
            subtitle = null,
            checked = profile.peq.enabled,
            enabled = enabled && !profile.directBypass,
            onDarkGlass = onDarkGlass,
            testTag = "hifi_device_peq_switch",
            onCheckedChange = { peqOn ->
                onUpdateProfile(profile.copy(peq = profile.peq.copy(enabled = peqOn)))
            },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (enabled) 1f else 0.45f)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.hifi_per_device_safe_volume),
                    style = AmTheme.typography.body,
                    color = primaryColor,
                )
                Text(
                    text = profile.safeVolumeRestorePercent?.let { "$it%" }
                        ?: stringResource(R.string.hifi_per_device_safe_volume_off),
                    style = AmTheme.typography.subhead.tabularNumbers,
                    color = secondaryColor,
                )
            }
            WeiloMochiChipGroup(
                contentPadding = PaddingValues(0.dp),
                spacing = 8.dp,
            ) {
                SafeVolumePresets.forEach { pct ->
                    WeiloMochiChip(
                        label = pct?.let { "$it%" } ?: stringResource(R.string.hifi_per_device_safe_volume_off),
                        selected = profile.safeVolumeRestorePercent == pct,
                        enabled = enabled,
                        onDarkGlass = onDarkGlass,
                        onClick = { onUpdateProfile(profile.copy(safeVolumeRestorePercent = pct)) },
                        modifier = Modifier.testTag("hifi_device_safe_vol_${pct ?: "off"}"),
                    )
                }
            }
        }
    }
}

@Composable
private fun PeqFrequencyResponseChart(
    peq: ParametricEqSettings,
    active: Boolean,
    selectedBandIndex: Int?,
    onDarkGlass: Boolean,
    onSelectBand: (Int) -> Unit,
) {
    val amColors = AmTheme.colors
    val curveDb = remember(peq.bands, peq.preampDb) {
        HifiDspUiReducer.computePeqResponseCurveDb(peq, sampleCount = 88)
    }
    val chartBg = when {
        onDarkGlass -> Color.Black.copy(alpha = 0.28f)
        amColors.isOled -> Color(0xFF141418)
        amColors.isDark -> Color(0xFF1C1C20)
        else -> amColors.bgGroupedPrimary
    }
    val chartBorder = when {
        onDarkGlass -> Color.White.copy(alpha = 0.14f)
        amColors.isDark -> Color.White.copy(alpha = 0.10f)
        else -> amColors.separatorHairline.copy(alpha = 0.45f)
    }
    val gridColor = when {
        onDarkGlass -> Color.White.copy(alpha = 0.12f)
        amColors.isDark -> Color.White.copy(alpha = 0.10f)
        else -> Color.Black.copy(alpha = 0.08f)
    }
    val zeroLineColor = when {
        onDarkGlass -> Color.White.copy(alpha = 0.28f)
        amColors.isDark -> Color.White.copy(alpha = 0.22f)
        else -> Color.Black.copy(alpha = 0.18f)
    }
    val curveColor = when {
        !active -> if (onDarkGlass || amColors.isDark) Color.White.copy(alpha = 0.36f) else Color.Black.copy(alpha = 0.28f)
        onDarkGlass -> AmDarkColors.brandPrimary
        else -> amColors.brandPrimary
    }
    val labelColor = if (onDarkGlass) Color.White.copy(alpha = 0.56f) else amColors.labelTertiary
    val gridFractions = remember { EqChartGridFreqsHz.map(HifiDspUiReducer::normalizedLogFrequency) }
    val dashedEffect = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(EqChartShape)
            .background(chartBg, EqChartShape)
            .border(0.75.dp, chartBorder, EqChartShape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.hifi_dsp_peq_curve_title),
                style = MochiTheme.textStyles.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = labelColor,
            )
            Text(
                text = if (active) {
                    if (peq.bands.isEmpty()) {
                        stringResource(R.string.hifi_dsp_peq_curve_flat)
                    } else {
                        stringResource(R.string.hifi_dsp_peq_curve_active_bands, peq.bands.size)
                    }
                } else {
                    stringResource(R.string.hifi_dsp_peq_curve_off)
                },
                style = MochiTheme.textStyles.labelSmall.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                color = if (active && peq.bands.isNotEmpty()) curveColor else labelColor,
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(112.dp)
                .pointerInput(peq.bands, active) {
                    if (!active || peq.bands.isEmpty()) return@pointerInput
                    detectTapGestures { tapOffset ->
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        val padY = 8.dp.toPx()
                        val usableH = (h - padY * 2f).coerceAtLeast(1f)
                        var bestIdx = -1
                        var bestDist = 28.dp.toPx()
                        peq.bands.forEachIndexed { idx, band ->
                            val bx = HifiDspUiReducer.normalizedLogFrequency(band.frequencyHz) * w
                            val by = padY + (0.5f - (band.gainDb.toFloat() / 48f)) * usableH
                            val dist = hypot(tapOffset.x - bx, tapOffset.y - by)
                            if (dist < bestDist) {
                                bestDist = dist
                                bestIdx = idx
                            }
                        }
                        if (bestIdx >= 0) {
                            onSelectBand(bestIdx)
                        }
                    }
                }
                .drawWithCache {
                    val w = size.width.coerceAtLeast(1f)
                    val h = size.height.coerceAtLeast(1f)
                    val padY = 8.dp.toPx()
                    val usableH = (h - padY * 2f).coerceAtLeast(1f)
                    val zeroY = padY + usableH * 0.5f
                    val plus12Y = padY + usableH * 0.25f
                    val minus12Y = padY + usableH * 0.75f

                    val linePath = Path()
                    val fillPath = Path()
                    val n = curveDb.size
                    for (i in 0 until n) {
                        val x = (i.toFloat() / (n - 1).coerceAtLeast(1).toFloat()) * w
                        val y = padY + (0.5f - (curveDb[i] / 48f)) * usableH
                        if (i == 0) {
                            linePath.moveTo(x, y)
                            fillPath.moveTo(x, zeroY)
                            fillPath.lineTo(x, y)
                        } else {
                            linePath.lineTo(x, y)
                            fillPath.lineTo(x, y)
                        }
                    }
                    fillPath.lineTo(w, zeroY)
                    fillPath.close()

                    val fillBrush = Brush.verticalGradient(
                        colors = listOf(
                            curveColor.copy(alpha = 0.24f),
                            curveColor.copy(alpha = 0.03f),
                            curveColor.copy(alpha = 0.20f),
                        ),
                        startY = padY,
                        endY = h - padY,
                    )
                    val curveStroke = Stroke(
                        width = 2.2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    )
                    val gridStrokePx = 0.8.dp.toPx()
                    val dotRadiusPx = 4.dp.toPx()
                    val selectedDotRadiusPx = 6.dp.toPx()
                    val haloRadiusPx = 10.dp.toPx()

                    onDrawBehind {
                        // Horizontal dB guide lines (+12, 0, -12 dB)
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, plus12Y),
                            end = Offset(w, plus12Y),
                            strokeWidth = gridStrokePx,
                            pathEffect = dashedEffect,
                        )
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, minus12Y),
                            end = Offset(w, minus12Y),
                            strokeWidth = gridStrokePx,
                            pathEffect = dashedEffect,
                        )
                        drawLine(
                            color = zeroLineColor,
                            start = Offset(0f, zeroY),
                            end = Offset(w, zeroY),
                            strokeWidth = 1.dp.toPx(),
                        )

                        // Vertical log-frequency grid lines
                        gridFractions.forEach { frac ->
                            val gx = frac * w
                            drawLine(
                                color = gridColor,
                                start = Offset(gx, padY),
                                end = Offset(gx, h - padY),
                                strokeWidth = gridStrokePx,
                            )
                        }

                        // Filled response area + smooth stroke
                        drawPath(path = fillPath, brush = fillBrush)
                        drawPath(path = linePath, color = curveColor, style = curveStroke)

                        // Interactive band nodes
                        peq.bands.forEachIndexed { idx, band ->
                            val bx = HifiDspUiReducer.normalizedLogFrequency(band.frequencyHz) * w
                            val by = padY + (0.5f - (band.gainDb.toFloat() / 48f)) * usableH
                            val isSelected = selectedBandIndex == idx
                            if (isSelected) {
                                drawCircle(
                                    color = curveColor.copy(alpha = 0.24f),
                                    radius = haloRadiusPx,
                                    center = Offset(bx, by),
                                )
                            }
                            drawCircle(
                                color = curveColor,
                                radius = if (isSelected) selectedDotRadiusPx else dotRadiusPx,
                                center = Offset(bx, by),
                            )
                            drawCircle(
                                color = Color.White,
                                radius = if (isSelected) 2.6.dp.toPx() else 1.8.dp.toPx(),
                                center = Offset(bx, by),
                            )
                        }
                    }
                },
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            EqChartGridLabels.forEach { label ->
                Text(
                    text = label,
                    style = MochiTheme.textStyles.labelSmall.tabularNumbers,
                    color = labelColor,
                )
            }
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

/**
 * Mochi iOS 26 stacked slider row aligned with `MochiListSliderRow` geometry: baseline-aligned
 * title + tabular numeric value readout on top, full-width `WeiloMochiSlider` underneath.
 */
@Composable
internal fun DspMochiSliderRow(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onDarkGlass: Boolean,
    testTag: String,
    onValueChange: (Float) -> Unit,
    origin: Float? = null,
    detents: List<Float> = emptyList(),
    supportingText: String? = null,
    valueColor: Color = Color.Unspecified,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp,
    verticalPadding: androidx.compose.ui.unit.Dp = 12.dp,
) {
    val amColors = AmTheme.colors
    val primaryColor = if (onDarkGlass) Color.White else amColors.labelPrimary
    val secondaryColor = if (onDarkGlass) Color.White.copy(alpha = 0.64f) else amColors.labelSecondary
    val resolvedValueColor = if (valueColor == Color.Unspecified) secondaryColor else valueColor

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                style = AmTheme.typography.body,
                color = primaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .alignByBaseline(),
            )
            Text(
                text = valueText,
                style = AmTheme.typography.subhead.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                color = resolvedValueColor,
                maxLines = 1,
                modifier = Modifier.alignByBaseline(),
            )
        }
        WeiloMochiSlider(
            value = value.coerceIn(range),
            enabled = enabled,
            onValueChange = onValueChange,
            valueRange = range,
            origin = origin,
            detents = detents,
            onDarkGlass = onDarkGlass,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag),
        )
        if (!supportingText.isNullOrBlank()) {
            Text(
                text = supportingText,
                style = MochiTheme.textStyles.footnote,
                color = secondaryColor,
                maxLines = 2,
            )
        }
    }
}

@Composable
internal fun DspMochiSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    enabled: Boolean,
    onDarkGlass: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    val rowInteractionSource = remember { MutableInteractionSource() }
    WeiloMochiListRow(
        title = title,
        subtitle = subtitle?.takeIf { it.isNotBlank() },
        enabled = enabled,
        onDarkGlass = onDarkGlass,
        trailing = {
            WeiloMochiSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
                onDarkGlass = onDarkGlass,
                modifier = Modifier.clearAndSetSemantics {},
            )
        },
        modifier = Modifier
            .testTag(testTag)
            .toggleable(
                value = checked,
                enabled = enabled,
                interactionSource = rowInteractionSource,
                indication = null,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
    )
}
