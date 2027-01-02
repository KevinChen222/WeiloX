package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSliderRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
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
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.mask.mochiScrollFadeMask
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.theme.MochiTheme

private val SafeVolumePresets = listOf(null, 40, 50, 60, 75, 85)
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
    if (visible) RegisterAutomationOverlay("player.hifi_dsp.sheet", "*", onDismiss, listOf("player.hifi_dsp.", "hifi_dsp."))
    NowPlayingAnchoredGlassOverlay(
        visible = visible,
        onDismiss = onDismiss,
        anchorBoundsInRoot = anchorBoundsInRoot,
        backdrop = backdrop,
        interceptBack = interceptBack,
        onMountedChanged = onMountedChanged,
        modifier = Modifier.automationTarget("player.hifi_dsp.sheet", AutomationTargetType.DIALOG, interactive = false),
    ) {
        var selectedCategory by remember(activeDeviceCategory) {
            mutableStateOf(activeDeviceCategory?.takeIf { it in EditableDeviceCategories } ?: AudioDeviceCategory.WIRED)
        }
        var showAutoEqImporter by remember { mutableStateOf(false) }
        var autoEqText by remember { mutableStateOf("") }
        var expandedBandIndex by remember { mutableStateOf<Int?>(0) }

        NowPlayingGlassOverlayHeader(
            title = stringResource(R.string.hifi_dsp_sheet_title),
            doneLabel = stringResource(R.string.signal_done),
            onDismiss = onDismiss,
            titleTestTag = "hifi_dsp_sheet", doneTestTag = "hifi_dsp_done",
        )
        AmHairlineDivider(color = Color(0x22FFFFFF))
        val sheetScrollState = rememberScrollState()
        val sheetOverscroll = rememberMochiOverscrollEffect()
        if (visible) RegisterAutomationScrollContainer(containerId = "player.hifi_dsp.sheet", scrollState = sheetScrollState)
        Column(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 500.dp)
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

/**
 * Mochi iOS 26 stacked slider row unified onto [WeiloMochiListSliderRow] (`MochiListSliderRow`
 * geometry): baseline-aligned title + tabular numeric readout on top, full-width `WeiloMochiSlider`
 * underneath, and optional dark-glass / custom inset padding support.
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
    valueColor: Color = Color.Unspecified,
    compactInset: Boolean = false,
    sliderAutomationTargetId: String? = null,
    onValueClick: (() -> Unit)? = null,
    valueAutomationTargetId: String? = null,
) {
    val contentPadding = if (compactInset) PaddingValues(top = 4.dp, bottom = 2.dp) else PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 5.dp)
    val effectiveSliderModifier = if (sliderAutomationTargetId != null) {
        Modifier.testTag(testTag).automationTarget(
            id = sliderAutomationTargetId, type = AutomationTargetType.SLIDER,
            label = title, value = valueText, enabled = enabled, onSetSlider = onValueChange,
        )
    } else {
        Modifier.testTag(testTag)
    }
    WeiloMochiListSliderRow(
        value = value, onValueChange = onValueChange, valueRange = range, enabled = enabled,
        title = title, valueText = if (onValueClick == null) valueText else null,
        headerTrailing = onValueClick?.let { click ->
            { PeqEditableValuePill(title, valueText, enabled, onDarkGlass, valueColor, testTag, valueAutomationTargetId, click) }
        },
        origin = origin, detents = detents, onDarkGlass = onDarkGlass, valueColor = valueColor,
        contentPadding = contentPadding, sliderModifier = effectiveSliderModifier,
    )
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
            .automationTarget("player.hifi_dsp.$testTag", AutomationTargetType.SWITCH, label = title, enabled = enabled, checked = checked, onClick = { onCheckedChange(!checked) })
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
