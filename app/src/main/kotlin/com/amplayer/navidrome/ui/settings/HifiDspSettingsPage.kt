package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.ui.DetailCornerCircleButton
import com.amplayer.navidrome.ui.rememberTopChromeBackdropMaxRecordHeightPxProvider
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.player.EditableDeviceCategories
import com.amplayer.navidrome.ui.player.HifiDspAcousticsSection
import com.amplayer.navidrome.ui.player.HifiDspDirectBypassBanner
import com.amplayer.navidrome.ui.player.HifiDspPeqSection
import com.amplayer.navidrome.ui.player.HifiDspPerDeviceSection
import com.amplayer.navidrome.ui.player.HifiDspUiReducer
import kotlin.math.abs
import kotlin.math.roundToInt
import ui.feice.mochi.basic.MochiAlign
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.overscroll.mochiContainedScroll
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.theme.MochiTheme

/**
 * Secondary sub-page inside Settings for Hi-Fi DSP & 32-band Parametric EQ configuration.
 *
 * Uses native Mochi grouped cards, interactive PEQ frequency response visualization, and
 * `mochiContainedScroll` so horizontal sliders never fight with vertical scrolling or parent
 * Settings sheet dismissal.
 */
@Composable
internal fun HifiDspSettingsPage(
    dspSettings: DspSettings,
    directBypass: Boolean,
    perDeviceProfilesEnabled: Boolean,
    perDeviceProfiles: Map<AudioDeviceCategory, PerDeviceAudioProfile>,
    onDirectBypassChange: (Boolean) -> Unit,
    onUpdateDspSettings: (DspSettings) -> Unit,
    onSetPerDeviceProfilesEnabled: (Boolean) -> Unit,
    onUpdatePerDeviceProfile: (PerDeviceAudioProfile) -> Unit,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
    activeDeviceCategory: AudioDeviceCategory? = null,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val pageOverscroll = rememberMochiOverscrollEffect()
    val topBarBackdrop = rememberLiquidBackdrop()
    val isNavTransitioning = LocalIsNavTransitioning.current
    val popoverTracker = LocalSettingsPopoverBackdropTracker.current
    val freezeTopBlur = { isNavTransitioning || popoverTracker?.isActive == true }
    val canSampleTopBar = { !isNavTransitioning }

    var selectedCategory by remember(activeDeviceCategory) {
        mutableStateOf(
            activeDeviceCategory?.takeIf { it in EditableDeviceCategories } ?: AudioDeviceCategory.WIRED,
        )
    }
    var showAutoEqImporter by remember { mutableStateOf(false) }
    var autoEqText by remember { mutableStateOf("") }
    var expandedBandIndex by remember { mutableStateOf<Int?>(0) }

    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
    RegisterAutomationScrollContainer(containerId = "settings.hifi_dsp", listState = listState)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgGroupedPrimary)
            .testTag("settings_hifi_dsp_page"),
    ) {
        LazyColumn(
            state = listState,
            overscrollEffect = pageOverscroll,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = topBarBackdrop,
                    enabled = true,
                    freezeRecording = freezeTopBlur,
                    maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                )
                .mochiContainedScroll(pageOverscroll)
                .testTag("settings_hifi_dsp_list"),
            contentPadding = PaddingValues(
                start = SettingsSubPageMetrics.HorizontalPadding,
                end = SettingsSubPageMetrics.HorizontalPadding,
                top = 74.dp,
                bottom = navBottomPadding + SettingsSubPageMetrics.SheetBottomClearanceExtra,
            ),
            verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
        ) {
            item(key = "dsp_status_summary") {
                HifiDspOverviewBannerCard(
                    dspSettings = dspSettings,
                    directBypass = directBypass,
                    perDeviceProfilesEnabled = perDeviceProfilesEnabled,
                )
            }

            if (directBypass) {
                item(key = "dsp_direct_bypass_warning") {
                    HifiDspDirectBypassBanner(
                        onDarkGlass = false,
                        onDisableDirectBypass = { onDirectBypassChange(false) },
                    )
                }
            }

            item(key = "dsp_peq_section") {
                Box(modifier = Modifier.fillMaxWidth()) {
                    HifiDspPeqSection(
                        dspSettings = dspSettings,
                        dspInteractive = !directBypass,
                        onDarkGlass = false,
                        showAutoEqImporter = showAutoEqImporter,
                        onToggleAutoEqImporter = { showAutoEqImporter = !showAutoEqImporter },
                        autoEqText = autoEqText,
                        onAutoEqTextChange = { autoEqText = it },
                        expandedBandIndex = expandedBandIndex,
                        onExpandedBandIndexChange = { expandedBandIndex = it },
                        onUpdateDspSettings = onUpdateDspSettings,
                    )
                    AudiophileTermPopoverButton(
                        title = stringResource(R.string.hifi_dsp_peq_title),
                        summary = stringResource(R.string.settings_dsp_peq_info_summary),
                        points = listOf(
                            stringResource(R.string.hifi_dsp_peq_preamp) to
                                stringResource(R.string.settings_dsp_peq_info_preamp_desc),
                        ),
                        testTag = "hifi_dsp_peq_info",
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(end = 6.dp),
                    )
                }
            }

            item(key = "dsp_acoustics_section") {
                Box(modifier = Modifier.fillMaxWidth()) {
                    HifiDspAcousticsSection(
                        dspSettings = dspSettings,
                        dspInteractive = !directBypass,
                        onDarkGlass = false,
                        onUpdateDspSettings = onUpdateDspSettings,
                    )
                    val crossfeedLabel = stringResource(R.string.hifi_dsp_crossfeed)
                    val limiterLabel = stringResource(R.string.hifi_dsp_limiter)
                    val ditherLabel = stringResource(R.string.hifi_dsp_dither)
                    val ditherSummary = stringResource(R.string.hifi_dsp_dither_summary)
                    AudiophileTermPopoverButton(
                        title = stringResource(R.string.hifi_dsp_acoustics_title),
                        summary = stringResource(R.string.settings_dsp_acoustics_info_summary),
                        points = listOf(
                            crossfeedLabel to stringResource(R.string.settings_dsp_crossfeed_info_desc),
                            limiterLabel to stringResource(R.string.settings_dsp_limiter_info_desc),
                            ditherLabel to stringResource(R.string.settings_dsp_dither_info_desc, ditherSummary),
                        ),
                        testTag = "hifi_dsp_acoustics_info",
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(end = 6.dp),
                    )
                }
            }

            item(key = "dsp_per_device_section") {
                HifiDspPerDeviceSection(
                    enabled = perDeviceProfilesEnabled,
                    selectedCategory = selectedCategory,
                    activeDeviceCategory = activeDeviceCategory,
                    profile = HifiDspUiReducer.resolveProfile(perDeviceProfiles, selectedCategory),
                    onDarkGlass = false,
                    onToggleEnabled = onSetPerDeviceProfilesEnabled,
                    onSelectCategory = { selectedCategory = it },
                    onUpdateProfile = onUpdatePerDeviceProfile,
                )
            }
        }

        // Pinned top navigation bar aligned with SettingsCenterScreen chrome
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
        ) {
            AmTopProgressiveScrim(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(SettingsSubPageMetrics.SheetScrimHeight),
                baseColor = colors.bgGroupedPrimary,
                backdrop = topBarBackdrop,
                enableProgressiveBlur = true,
                canSampleBackdrop = canSampleTopBar,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(4.5.dp)
                        .clip(CircleShape)
                        .background(colors.labelTertiary.copy(alpha = 0.45f), CircleShape),
                )
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .padding(horizontal = 16.dp),
                ) {
                    val cornerGlassSpec = remember(colors.isDark) {
                        resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
                    }
                    DetailCornerCircleButton(
                        onClick = onBack,
                        spec = cornerGlassSpec,
                        backdrop = topBarBackdrop,
                        contentDescription = stringResource(R.string.hifi_dsp_back_to_settings),
                        testTag = "hifi_dsp_back_button",
                        size = 36.dp,
                        canSampleBackdrop = canSampleTopBar,
                        modifier = Modifier.align(Alignment.CenterStart),
                    ) {
                        Image(
                            painter = rememberVectorPainter(WeiloMochiIcons.chevronBack()),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(colors.labelPrimary),
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    Text(
                        text = stringResource(R.string.hifi_dsp_sheet_title),
                        style = AmTheme.typography.navInlineTitle,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .testTag("hifi_dsp_sheet"),
                    )

                    DetailCornerCircleButton(
                        onClick = onCloseSettings,
                        spec = cornerGlassSpec,
                        backdrop = topBarBackdrop,
                        contentDescription = stringResource(R.string.signal_done),
                        testTag = "hifi_dsp_done",
                        size = 36.dp,
                        canSampleBackdrop = canSampleTopBar,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    ) {
                        Image(
                            painter = rememberVectorPainter(AmIcons.Close),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(colors.labelPrimary),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HifiDspOverviewBannerCard(
    dspSettings: DspSettings,
    directBypass: Boolean,
    perDeviceProfilesEnabled: Boolean,
) {
    val colors = AmTheme.colors
    val balanceCenterLabel = stringResource(R.string.hifi_dsp_balance_center)
    val activeStages = if (directBypass) {
        emptyList()
    } else {
        buildList {
            if (dspSettings.parametricEq.enabled && dspSettings.parametricEq.bands.isNotEmpty()) {
                add(stringResource(R.string.hifi_dsp_overview_chip_peq, dspSettings.parametricEq.bands.size))
            }
            if (dspSettings.crossfeed > 0.001f) {
                add(
                    stringResource(
                        R.string.hifi_dsp_overview_chip_crossfeed,
                        (dspSettings.crossfeed * 100f).roundToInt(),
                    ),
                )
            }
            if (abs(dspSettings.balance) > 0.001f) {
                add(
                    stringResource(
                        R.string.hifi_dsp_overview_chip_balance,
                        HifiDspUiReducer.formatBalance(dspSettings.balance, balanceCenterLabel),
                    ),
                )
            }
            if (dspSettings.mono) add(stringResource(R.string.hifi_dsp_overview_chip_mono))
            if (dspSettings.limiter.enabled) add("Limiter")
            if (dspSettings.dither == DitherMode.TPDF) add("TPDF")
            if (perDeviceProfilesEnabled) add(stringResource(R.string.hifi_dsp_overview_chip_per_device))
        }
    }

    val (statusLabel, badgeBg, badgeFg) = when {
        directBypass -> Triple(
            stringResource(R.string.hifi_dsp_overview_status_direct),
            Color(0xFFFF9F0A).copy(alpha = if (colors.isDark) 0.22f else 0.14f),
            if (colors.isDark) Color(0xFFFFB84D) else Color(0xFFC96A00),
        )
        activeStages.isNotEmpty() -> Triple(
            stringResource(R.string.hifi_dsp_overview_status_active),
            colors.brandPrimary.copy(alpha = if (colors.isDark) 0.22f else 0.12f),
            if (colors.isDark) colors.brandPrimary else colors.brandText,
        )
        else -> Triple(
            stringResource(R.string.hifi_dsp_overview_status_lossless),
            Color(0xFF30D158).copy(alpha = if (colors.isDark) 0.20f else 0.13f),
            if (colors.isDark) Color(0xFF5EE87F) else Color(0xFF1F9D42),
        )
    }

    val summaryText = when {
        directBypass -> stringResource(R.string.hifi_dsp_overview_summary_direct)
        activeStages.isEmpty() -> stringResource(R.string.hifi_dsp_overview_summary_idle)
        else -> activeStages.joinToString(" · ")
    }

    WeiloMochiListCard(
        onDarkGlass = false,
        animateHeight = false,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.hifi_dsp_overview_title),
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.labelPrimary,
                    )
                    AudiophileTermPopoverButton(
                        title = stringResource(R.string.hifi_dsp_overview_title),
                        summary = stringResource(R.string.audio_direct_summary),
                        points = listOf(
                            stringResource(R.string.hifi_dsp_overview_status_direct) to
                                stringResource(R.string.hifi_dsp_overview_summary_direct),
                            stringResource(R.string.hifi_dsp_overview_status_lossless) to
                                stringResource(R.string.hifi_dsp_overview_summary_idle),
                        ),
                        align = MochiAlign.Start,
                        testTag = "hifi_dsp_overview_info",
                    )
                }
                Text(
                    text = summaryText,
                    style = MochiTheme.textStyles.footnote,
                    color = colors.labelSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            MochiListStatusChip(
                text = statusLabel,
                containerColor = badgeBg,
                contentColor = badgeFg,
                icon = { tint ->
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(tint, CircleShape),
                    )
                },
            )
        }
    }
}
