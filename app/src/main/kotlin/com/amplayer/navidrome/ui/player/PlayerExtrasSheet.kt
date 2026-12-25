package com.amplayer.navidrome.ui.player

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSlider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiStepper
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import ui.feice.mochi.effect.content.MochiCounterText
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.picker.MochiWheelPicker
import ui.feice.mochi.picker.MochiWheelPickerDefaults
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.dsp.PlaybackSpeedConfig
import com.amplayer.navidrome.core.playback.timer.SleepTimerMode
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.StateFlow

/**
 * Reference-stable Compose wrapper around the ticking sleep-timer countdown stream so
 * [NowPlayingFullScreen] never recomposes on 200ms timer ticks while [PlayerExtrasSheet] is closed.
 */
@Immutable
data class SleepTimerSource(
    val sleepTimerFlow: StateFlow<SleepTimerState>,
)

private val SleepPresetsMin = listOf(15, 30, 45, 60)
private const val SLEEP_TIMER_MIN_MINUTES = 5
private const val SLEEP_TIMER_MAX_MINUTES = 120
private val SleepTimerMinuteItems = (SLEEP_TIMER_MIN_MINUTES..SLEEP_TIMER_MAX_MINUTES)
    .map { it.toString() }
    .toImmutableList()
internal val SpeedPresets = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f)
private val CrossfadePresetsSec = listOf(1, 3, 5, 8, 12)
private const val DEFAULT_ENABLED_CROSSFADE_SEC = 3
private val AppleEqPresets = listOf(
    EqPreset.FLAT,
    EqPreset.BASS_BOOST,
    EqPreset.VOCAL_BOOSTER,
    EqPreset.CLASSICAL,
    EqPreset.ROCK,
    EqPreset.ELECTRONIC,
)

/**
 * Resolves the next persisted crossfade duration when toggling the switch in [PlayerExtrasSheet].
 */
internal fun resolveToggledCrossfadeDurationSec(
    enabled: Boolean,
    lastEnabledDurationSec: Int,
): Int = if (!enabled) {
    0
} else {
    lastEnabledDurationSec.coerceIn(1, PlaybackSettings.MAX_CROSSFADE_DURATION_SEC)
}

/**
 * Resolves the `(mode, optionalFixedDurationSec)` transition when selecting one of the 3 states
 * (`OFF` / `FIXED` / `AUTOMIX`) in [PlayerExtrasSheet].
 */
internal fun resolveSelectedCrossfadeTransition(
    mode: CrossfadeMode,
    lastEnabledDurationSec: Int,
): Pair<CrossfadeMode, Int?> = when (mode) {
    CrossfadeMode.OFF -> CrossfadeMode.OFF to 0
    CrossfadeMode.FIXED -> CrossfadeMode.FIXED to lastEnabledDurationSec.coerceIn(
        1,
        PlaybackSettings.MAX_CROSSFADE_DURATION_SEC,
    )
    CrossfadeMode.AUTOMIX -> CrossfadeMode.AUTOMIX to null
}

/**
 * Player Extras Toolbox Sheet (Sleep Timer, Crossfade, Speed & Pitch, 5-Band Equalizer
 * & System/Wavelet AudioEffect launcher).
 */
@Composable
internal fun PlayerExtrasSheet(
    sleepTimerState: SleepTimerState,
    playbackSpeed: Float,
    lockPitch: Boolean,
    eqState: EqualizerState,
    onStartSleepTimer: (Int) -> Unit,
    onStartSleepTimerEndOfTrack: () -> Unit,
    onCancelSleepTimer: () -> Unit,
    onSetPlaybackSpeed: (Float) -> Unit,
    onSetLockPitch: (Boolean) -> Unit,
    onSetEqEnabled: (Boolean) -> Unit,
    onSelectEqPreset: (EqPreset) -> Unit,
    onSetEqBandLevel: (Int, Int) -> Unit,
    onCreateSystemEqIntent: () -> Intent,
    onDismiss: () -> Unit,
    isPodcastEpisode: Boolean = false,
    isPodcastOnlySpeedEnabled: Boolean = false,
    onSetPodcastOnlyPlaybackSpeedEnabled: (Boolean) -> Unit = {},
    crossfadeDurationSec: Int = 0,
    crossfadeMode: CrossfadeMode = CrossfadeMode.fromLegacyDurationSec(crossfadeDurationSec),
    onUpdateCrossfadeDurationSec: (Int) -> Unit = {},
    onUpdateCrossfadeMode: (CrossfadeMode, Int?) -> Unit = { mode, sec ->
        when (mode) {
            CrossfadeMode.OFF -> onUpdateCrossfadeDurationSec(0)
            CrossfadeMode.FIXED -> onUpdateCrossfadeDurationSec(
                (sec ?: DEFAULT_ENABLED_CROSSFADE_SEC).coerceIn(1, PlaybackSettings.MAX_CROSSFADE_DURATION_SEC),
            )
            CrossfadeMode.AUTOMIX -> Unit
        }
    },
    sleepTimerSource: SleepTimerSource? = null,
    directBypass: Boolean = false,
    onOpenHifiDsp: (() -> Unit)? = null,
    visible: Boolean = true,
    anchorBoundsInRoot: Rect? = null,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    interceptBack: Boolean = true,
    onMountedChanged: ((Boolean) -> Unit)? = null,
) {
    if (visible) RegisterAutomationOverlay("player.toolbox.sheet", "*", onDismiss, listOf("player.toolbox."))
    NowPlayingAnchoredGlassOverlay(
        visible = visible, onDismiss = onDismiss, anchorBoundsInRoot = anchorBoundsInRoot,
        backdrop = backdrop, interceptBack = interceptBack, onMountedChanged = onMountedChanged,
        modifier = Modifier.automationTarget("player.toolbox.sheet", AutomationTargetType.DIALOG, interactive = false),
    ) {
        val context = LocalContext.current
        val accentRed = AmTheme.colors.brandPrimary
        var customMinutes by remember { mutableIntStateOf(25) }
        var lastEnabledCrossfadeSec by remember {
            mutableIntStateOf(
                if (crossfadeDurationSec > 0) {
                    crossfadeDurationSec.coerceIn(1, PlaybackSettings.MAX_CROSSFADE_DURATION_SEC)
                } else {
                    DEFAULT_ENABLED_CROSSFADE_SEC
                },
            )
        }
        if (crossfadeDurationSec > 0) {
            lastEnabledCrossfadeSec = crossfadeDurationSec.coerceIn(1, PlaybackSettings.MAX_CROSSFADE_DURATION_SEC)
        }
        val liveSleepTimerState = sleepTimerSource?.sleepTimerFlow?.collectAsStateWithLifecycle()?.value
            ?: sleepTimerState

        NowPlayingGlassOverlayHeader(
            title = stringResource(R.string.player_extras_title), doneLabel = stringResource(R.string.player_extras_done),
            onDismiss = onDismiss,
            titleTestTag = "player_extras_sheet",
            doneTestTag = "player_extras_close",
        )

        AmHairlineDivider(color = Color(0x22FFFFFF))

        val sheetScrollState = rememberScrollState()
        if (visible) RegisterAutomationScrollContainer("player.toolbox.sheet", scrollState = sheetScrollState)
        val sheetOverscroll = rememberMochiOverscrollEffect()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 460.dp)
                .verticalScroll(sheetScrollState, overscrollEffect = sheetOverscroll)
                .padding(top = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
                // --- 1. Sleep Timer ---
                WeiloMochiListSection(
                    header = stringResource(R.string.player_extras_sleep_header),
                    onDarkGlass = true,
                    animateHeight = false,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (liveSleepTimerState.isActive) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (liveSleepTimerState.mode == SleepTimerMode.END_OF_CURRENT_TRACK) {
                                    Text(
                                        text = stringResource(R.string.player_extras_sleep_end_of_track_badge),
                                        style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.Bold),
                                        color = accentRed,
                                        modifier = Modifier.testTag("sleep_timer_active_badge"),
                                    )
                                } else {
                                    MochiCounterText(
                                        value = liveSleepTimerState.remainingMinutesRoundedUp.toLong(),
                                        format = { "${it}m" },
                                        style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.Bold),
                                        color = accentRed,
                                        modifier = Modifier.testTag("sleep_timer_active_badge"),
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.player_extras_sleep_cancel),
                                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color(0xFFFF6961),
                                    modifier = Modifier.testTag("sleep_timer_cancel")
                                        .automationTarget("player.toolbox.sleep_timer.off", AutomationTargetType.BUTTON, onClick = onCancelSleepTimer)
                                        .clickable(onClick = onCancelSleepTimer).padding(vertical = 2.dp),
                                )
                            }
                        }

                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SleepPresetsMin.forEach { mins ->
                                WeiloMochiChip(
                                    label = stringResource(R.string.player_extras_sleep_minutes_chip, mins),
                                    selected = liveSleepTimerState.mode == SleepTimerMode.FIXED_DURATION &&
                                        liveSleepTimerState.totalDurationMs == mins * 60_000L,
                                    onDarkGlass = true, onClick = { customMinutes = mins; onStartSleepTimer(mins) },
                                    modifier = Modifier.testTag("sleep_timer_${mins}m")
                                        .automationTarget("player.toolbox.sleep_timer.preset", AutomationTargetType.BUTTON, dataId = mins.toString(), entryId = "${mins}m", onClick = { customMinutes = mins; onStartSleepTimer(mins) }),
                                )
                            }
                            WeiloMochiChip(
                                label = stringResource(R.string.player_extras_sleep_end_of_track_chip),
                                selected = liveSleepTimerState.mode == SleepTimerMode.END_OF_CURRENT_TRACK,
                                onDarkGlass = true, onClick = onStartSleepTimerEndOfTrack,
                                modifier = Modifier.testTag("sleep_timer_end_of_track")
                                    .automationTarget("player.toolbox.sleep_timer.end_of_track", AutomationTargetType.BUTTON, selected = liveSleepTimerState.mode == SleepTimerMode.END_OF_CURRENT_TRACK, onClick = onStartSleepTimerEndOfTrack),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.player_extras_sleep_custom),
                                    style = AmTheme.typography.caption1,
                                    color = Color(0xB3FFFFFF),
                                )
                                MochiCounterText(
                                    value = customMinutes.toLong(),
                                    format = { "${it}m" },
                                    style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White,
                                    modifier = Modifier.testTag("sleep_timer_custom_minutes"),
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                WeiloMochiStepper(
                                    value = customMinutes,
                                    onValueChange = { customMinutes = it },
                                    range = 5..120,
                                    step = 1,
                                    showValue = false,
                                    onDarkGlass = true,
                                    yieldToScroll = true,
                                    buttonWidth = 36.dp,
                                    buttonHeight = 30.dp,
                                    minusContentDescription = stringResource(R.string.player_extras_sleep_custom_minus_a11y),
                                    plusContentDescription = stringResource(R.string.player_extras_sleep_custom_plus_a11y),
                                    minusTestTag = "sleep_timer_custom_minus",
                                    plusTestTag = "sleep_timer_custom_plus",
                                )
                                WeiloMochiChip(
                                    label = stringResource(R.string.player_extras_sleep_apply),
                                    selected = false,
                                    onDarkGlass = true,
                                    onClick = { onStartSleepTimer(customMinutes) },
                                    modifier = Modifier.testTag("sleep_timer_custom_apply"),
                                )
                            }
                        }

                        val wheelColors = MochiWheelPickerDefaults.colors(
                            content = Color.White,
                            disabledContent = Color.White.copy(alpha = 0.30f),
                            selection = Color.White.copy(alpha = 0.16f),
                        )
                        val baseWheelTextStyle = MochiWheelPickerDefaults.textStyle()
                        val wheelTextStyle = remember(baseWheelTextStyle) {
                            baseWheelTextStyle.tabularNumbers.copy(fontSize = 20.sp, lineHeight = 24.sp)
                        }
                        val wheelUnit = stringResource(R.string.player_extras_sleep_wheel_unit)
                        val wheelMinuteLabels = remember(wheelUnit) { SleepTimerMinuteItems.map { "$it $wheelUnit" }.toImmutableList() }
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            MochiWheelPicker(
                                items = wheelMinuteLabels,
                                selectedIndex = (customMinutes - SLEEP_TIMER_MIN_MINUTES).coerceIn(0, wheelMinuteLabels.lastIndex),
                                onSelectedIndexChange = { index ->
                                    customMinutes = (index + SLEEP_TIMER_MIN_MINUTES)
                                        .coerceIn(SLEEP_TIMER_MIN_MINUTES, SLEEP_TIMER_MAX_MINUTES)
                                },
                                cyclic = false, visibleCount = 3, itemHeight = 32.dp,
                                alignment = Alignment.CenterHorizontally, label = null,
                                colors = wheelColors, textStyle = wheelTextStyle,
                                modifier = Modifier
                                    .width(156.dp)
                                    .testTag("sleep_timer_custom_wheel"),
                            )
                        }
                    }
                }

                if (onOpenHifiDsp != null) {
                    WeiloMochiListSection(
                        onDarkGlass = true,
                        animateHeight = false,
                    ) {
                        WeiloMochiListRow(
                            title = stringResource(R.string.hifi_dsp_entry_title),
                            chevron = true,
                            onDarkGlass = true,
                            modifier = Modifier.testTag("player_extras_open_hifi_dsp"),
                            onClick = {
                                onDismiss()
                                onOpenHifiDsp()
                            },
                        )
                    }
                }

                if (directBypass) {
                    WeiloMochiTipBanner(
                        title = stringResource(R.string.audio_direct_active),
                        tone = WeiloTipBannerTone.Warning,
                        onDarkGlass = true,
                    )
                    return@Column
                }

                // --- 2. Crossfade & Automix (3-state) ---
                val crossfadeHeader = stringResource(R.string.player_extras_crossfade_header)
                val effectiveCrossfadeMode = when (crossfadeMode) {
                    CrossfadeMode.OFF -> CrossfadeMode.OFF
                    CrossfadeMode.FIXED -> if (crossfadeDurationSec > 0) CrossfadeMode.FIXED else CrossfadeMode.OFF
                    CrossfadeMode.AUTOMIX -> CrossfadeMode.AUTOMIX
                }
                WeiloMochiListSection(
                    header = crossfadeHeader,
                    onDarkGlass = true,
                    animateHeight = false,
                ) {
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
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = crossfadeHeader,
                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White,
                                )
                                when (effectiveCrossfadeMode) {
                                    CrossfadeMode.OFF -> {
                                        Text(
                                            text = stringResource(R.string.player_extras_crossfade_gapless_summary),
                                            style = LocalTextStyle.current.copy(fontSize = 11.sp),
                                            color = Color(0x99FFFFFF),
                                            modifier = Modifier.testTag("crossfade_duration_label"),
                                        )
                                    }

                                    CrossfadeMode.FIXED -> {
                                        MochiCounterText(
                                            value = crossfadeDurationSec.toLong(),
                                            format = { context.getString(R.string.player_extras_crossfade_overlap_sec, it) },
                                            style = AmTheme.typography.caption1.tabularNumbers.copy(fontSize = 11.sp),
                                            color = accentRed,
                                            modifier = Modifier.testTag("crossfade_duration_label"),
                                        )
                                    }

                                    CrossfadeMode.AUTOMIX -> {
                                        Text(
                                            text = stringResource(R.string.player_extras_crossfade_automix_summary),
                                            style = LocalTextStyle.current.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                                            color = accentRed,
                                            modifier = Modifier.testTag("crossfade_duration_label"),
                                        )
                                    }
                                }
                            }
                            if (effectiveCrossfadeMode != CrossfadeMode.OFF) {
                                Image(
                                    painter = painterResource(
                                        if (effectiveCrossfadeMode == CrossfadeMode.AUTOMIX) {
                                            R.drawable.ic_automix_mode
                                        } else {
                                            R.drawable.ic_crossfade_mode
                                        },
                                    ),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(accentRed),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        WeiloMochiChipGroup(
                            contentPadding = PaddingValues(0.dp),
                            spacing = 6.dp,
                        ) {
                            WeiloMochiChip(
                                label = stringResource(R.string.crossfade_mode_off), selected = effectiveCrossfadeMode == CrossfadeMode.OFF, onDarkGlass = true,
                                onClick = { val (m, s) = resolveSelectedCrossfadeTransition(CrossfadeMode.OFF, lastEnabledCrossfadeSec); onUpdateCrossfadeMode(m, s) },
                                modifier = Modifier.testTag("crossfade_mode_off").automationTarget("player.toolbox.crossfade.toggle", AutomationTargetType.SWITCH, checked = effectiveCrossfadeMode != CrossfadeMode.OFF, onClick = { val targetMode = if (effectiveCrossfadeMode == CrossfadeMode.OFF) CrossfadeMode.FIXED else CrossfadeMode.OFF; val (m, s) = resolveSelectedCrossfadeTransition(targetMode, lastEnabledCrossfadeSec); onUpdateCrossfadeMode(m, s) }),
                            )
                            WeiloMochiChip(
                                label = stringResource(R.string.crossfade_mode_fixed_short),
                                selected = effectiveCrossfadeMode == CrossfadeMode.FIXED,
                                onDarkGlass = true,
                                onClick = {
                                    val (mode, sec) = resolveSelectedCrossfadeTransition(
                                        mode = CrossfadeMode.FIXED,
                                        lastEnabledDurationSec = lastEnabledCrossfadeSec,
                                    )
                                    onUpdateCrossfadeMode(mode, sec)
                                },
                                modifier = Modifier.testTag("crossfade_mode_fixed"),
                            )
                            WeiloMochiChip(
                                label = stringResource(R.string.crossfade_mode_automix),
                                selected = effectiveCrossfadeMode == CrossfadeMode.AUTOMIX,
                                onDarkGlass = true,
                                onClick = {
                                    val (mode, sec) = resolveSelectedCrossfadeTransition(
                                        mode = CrossfadeMode.AUTOMIX,
                                        lastEnabledDurationSec = lastEnabledCrossfadeSec,
                                    )
                                    onUpdateCrossfadeMode(mode, sec)
                                },
                                modifier = Modifier.testTag("crossfade_mode_automix"),
                            )
                        }

                        if (effectiveCrossfadeMode == CrossfadeMode.FIXED) {
                            WeiloMochiChipGroup(
                                contentPadding = PaddingValues(0.dp),
                                spacing = 6.dp,
                            ) {
                                CrossfadePresetsSec.forEach { sec ->
                                    WeiloMochiChip(
                                        label = "${sec}s",
                                        selected = crossfadeDurationSec == sec,
                                        onDarkGlass = true,
                                        onClick = { onUpdateCrossfadeDurationSec(sec) },
                                        modifier = Modifier.testTag("crossfade_preset_${sec}s"),
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val clampedCrossfadeSec = crossfadeDurationSec
                                    .coerceIn(1, PlaybackSettings.MAX_CROSSFADE_DURATION_SEC)
                                MochiCounterText(
                                    value = clampedCrossfadeSec.toLong(),
                                    format = { "${it}s" },
                                    style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White,
                                    modifier = Modifier.widthIn(min = 24.dp),
                                )
                                WeiloMochiSlider(
                                    value = clampedCrossfadeSec.toFloat(),
                                    onValueChange = { raw -> val sec = raw.roundToInt().coerceIn(1, PlaybackSettings.MAX_CROSSFADE_DURATION_SEC); if (sec != crossfadeDurationSec) onUpdateCrossfadeDurationSec(sec) },
                                    valueRange = 1f..PlaybackSettings.MAX_CROSSFADE_DURATION_SEC.toFloat(),
                                    steps = PlaybackSettings.MAX_CROSSFADE_DURATION_SEC - 2,
                                    onDarkGlass = true,
                                    modifier = Modifier.weight(1f).testTag("crossfade_duration_slider")
                                        .automationTarget("player.toolbox.crossfade.slider", AutomationTargetType.SLIDER, value = clampedCrossfadeSec.toString(), onSetSlider = { v -> onUpdateCrossfadeDurationSec(v.roundToInt().coerceIn(1, PlaybackSettings.MAX_CROSSFADE_DURATION_SEC)) }),
                                )
                                WeiloMochiStepper(
                                    value = clampedCrossfadeSec,
                                    onValueChange = { sec ->
                                        if (sec != crossfadeDurationSec) {
                                            onUpdateCrossfadeDurationSec(sec)
                                        }
                                    },
                                    range = 1..PlaybackSettings.MAX_CROSSFADE_DURATION_SEC,
                                    step = 1,
                                    showValue = false,
                                    onDarkGlass = true,
                                    yieldToScroll = true,
                                    buttonWidth = 34.dp,
                                    buttonHeight = 28.dp,
                                    minusContentDescription = stringResource(R.string.player_extras_crossfade_minus_a11y),
                                    plusContentDescription = stringResource(R.string.player_extras_crossfade_plus_a11y),
                                    minusTestTag = "crossfade_duration_minus",
                                    plusTestTag = "crossfade_duration_plus",
                                )
                            }
                        } else if (effectiveCrossfadeMode == CrossfadeMode.AUTOMIX) {
                            Text(
                                text = stringResource(R.string.player_extras_crossfade_automix_detail),
                                style = LocalTextStyle.current.copy(fontSize = 11.sp, lineHeight = 16.sp),
                                color = Color(0xB3FFFFFF),
                                modifier = Modifier.testTag("crossfade_automix_detail"),
                            )
                        }
                    }
                }

                // --- 3. Playback Speed & Pitch ---
                WeiloMochiListSection(
                    header = stringResource(R.string.player_extras_speed_header),
                    onDarkGlass = true,
                    animateHeight = false,
                ) {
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
                                text = stringResource(R.string.player_extras_speed_current),
                                style = AmTheme.typography.caption1,
                                color = Color(0xB3FFFFFF),
                            )
                            MochiCounterText(
                                value = (playbackSpeed * 100f).roundToInt().toLong(),
                                format = { hundredths -> String.format(Locale.US, "%.2fx", hundredths / 100f) },
                                style = AmTheme.typography.subhead.tabularNumbers.copy(fontWeight = FontWeight.Bold),
                                color = accentRed,
                                modifier = Modifier.testTag("speed_value_label"),
                            )
                        }
                        WeiloMochiChipGroup(
                            contentPadding = PaddingValues(0.dp),
                            spacing = 6.dp,
                        ) {
                            SpeedPresets.forEach { sp ->
                                val tagSuffix = (sp * 100).roundToInt()
                                WeiloMochiChip(
                                    label = "${sp}x",
                                    selected = kotlin.math.abs(playbackSpeed - sp) < 0.02f,
                                    onDarkGlass = true,
                                    onClick = { onSetPlaybackSpeed(sp) },
                                    modifier = Modifier.testTag("speed_preset_$tagSuffix"),
                                )
                            }
                        }
                        WeiloMochiSlider(
                            value = playbackSpeed.coerceIn(
                                PlaybackSpeedConfig.MIN_SPEED,
                                PlaybackSpeedConfig.MAX_SPEED,
                            ),
                            onValueChange = { raw ->
                                val snapped = ((raw * 20f).roundToInt() / 20f).coerceIn(
                                    PlaybackSpeedConfig.MIN_SPEED,
                                    PlaybackSpeedConfig.MAX_SPEED,
                                )
                                onSetPlaybackSpeed(snapped)
                            },
                            valueRange = PlaybackSpeedConfig.MIN_SPEED..PlaybackSpeedConfig.MAX_SPEED,
                            detents = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f),
                            onDarkGlass = true,
                        )
                    }
                    if (isPodcastEpisode) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.player_extras_speed_podcast_only_title),
                                    style = AmTheme.typography.caption1,
                                    color = Color.White,
                                )
                                Text(
                                    text = stringResource(R.string.player_extras_speed_podcast_only_subtitle),
                                    style = LocalTextStyle.current.copy(fontSize = 11.sp),
                                    color = Color(0x99FFFFFF),
                                )
                            }
                            WeiloMochiSwitch(
                                checked = isPodcastOnlySpeedEnabled,
                                onCheckedChange = onSetPodcastOnlyPlaybackSpeedEnabled,
                                onDarkGlass = true,
                                modifier = Modifier.testTag("podcast_only_speed_switch"),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.player_extras_lock_pitch_title),
                                style = AmTheme.typography.caption1,
                                color = Color.White,
                            )
                            Text(
                                text = stringResource(R.string.player_extras_lock_pitch_subtitle),
                                style = LocalTextStyle.current.copy(fontSize = 11.sp),
                                color = Color(0x99FFFFFF),
                            )
                        }
                        WeiloMochiSwitch(
                            checked = lockPitch,
                            onCheckedChange = onSetLockPitch,
                            onDarkGlass = true,
                            modifier = Modifier.testTag("lock_pitch_switch"),
                        )
                    }
                }

                // --- 4. 5-Band Equalizer & System/Wavelet EQ ---
                WeiloMochiListSection(
                    header = stringResource(R.string.player_extras_eq_header),
                    onDarkGlass = true,
                    animateHeight = false,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.player_extras_eq_enable),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                        WeiloMochiSwitch(
                            checked = eqState.isEnabled,
                            onCheckedChange = onSetEqEnabled,
                            onDarkGlass = true,
                            modifier = Modifier.testTag("eq_enable_switch"),
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        WeiloMochiChipGroup(
                            contentPadding = PaddingValues(0.dp),
                            spacing = 6.dp,
                        ) {
                            AppleEqPresets.forEach { preset ->
                                WeiloMochiChip(
                                    label = stringResource(eqPresetLabelRes(preset)),
                                    selected = eqState.preset == preset,
                                    onDarkGlass = true,
                                    onClick = { onSelectEqPreset(preset) },
                                    modifier = Modifier.testTag("eq_preset_${preset.name}"),
                                )
                            }
                        }

                        if (eqState.isEnabled) {
                            eqState.bands.forEach { band ->
                                val freqLabel = if (band.centerFreqHz >= 1000) {
                                    String.format(Locale.US, "%.1fkHz", band.centerFreqHz / 1000f)
                                } else {
                                    "${band.centerFreqHz}Hz"
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = freqLabel,
                                        style = AmTheme.typography.caption1.tabularNumbers,
                                        color = Color(0xCCFFFFFF),
                                        modifier = Modifier.width(46.dp),
                                    )
                                    WeiloMochiSlider(
                                        value = band.levelMb.toFloat(),
                                        onValueChange = { onSetEqBandLevel(band.index, it.roundToInt()) },
                                        valueRange = band.minLevelMb.toFloat()..band.maxLevelMb.toFloat(),
                                        origin = 0f,
                                        detents = listOf(0f),
                                        onDarkGlass = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = String.format(Locale.US, "%+.0fdB", band.levelMb / 100f),
                                        style = AmTheme.typography.caption1.tabularNumbers,
                                        color = Color(0x99FFFFFF),
                                        modifier = Modifier.width(38.dp),
                                    )
                                }
                            }
                        }
                    }

                    WeiloMochiListRow(
                        title = stringResource(R.string.player_extras_open_system_eq),
                        chevron = true,
                        onDarkGlass = true,
                        modifier = Modifier.testTag("open_system_eq_button"),
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    onCreateSystemEqIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        },
                    )
                }
            }
    }
}

private fun eqPresetLabelRes(preset: EqPreset): Int = when (preset) {
    EqPreset.FLAT -> R.string.player_extras_eq_preset_flat
    EqPreset.BASS_BOOST -> R.string.player_extras_eq_preset_bass_boost
    EqPreset.VOCAL_BOOSTER -> R.string.player_extras_eq_preset_vocal
    EqPreset.CLASSICAL -> R.string.player_extras_eq_preset_classical
    EqPreset.ROCK -> R.string.player_extras_eq_preset_rock
    EqPreset.ELECTRONIC -> R.string.player_extras_eq_preset_electronic
    EqPreset.CUSTOM -> R.string.player_extras_eq_preset_custom
}
