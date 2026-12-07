package com.amplayer.navidrome.ui.player

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.amplayer.navidrome.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSlider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import ui.feice.mochi.effect.overscroll.mochiContainedScroll
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerMode
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import java.util.Locale
import kotlin.math.roundToInt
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
private val SpeedPresets = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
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
 * M6.6 ~ M6.8 Player Extras Toolbox Sheet (Sleep Timer, Crossfade, Speed & Pitch, 5-Band Equalizer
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
    crossfadeDurationSec: Int = 0,
    onUpdateCrossfadeDurationSec: (Int) -> Unit = {},
    sleepTimerSource: SleepTimerSource? = null,
    directBypass: Boolean = false,
    onOpenHifiDsp: (() -> Unit)? = null,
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
            title = "播放工具箱",
            doneLabel = "完成",
            onDismiss = onDismiss,
            titleTestTag = "player_extras_sheet",
            doneTestTag = "player_extras_close",
        )

        AmHairlineDivider(color = Color(0x22FFFFFF))

        val sheetScrollState = rememberScrollState()
        val sheetOverscroll = rememberMochiOverscrollEffect()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 460.dp)
                .mochiContainedScroll(sheetOverscroll)
                .verticalScroll(sheetScrollState, overscrollEffect = sheetOverscroll)
                .padding(top = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
                // --- 1. Sleep Timer (M6.6) ---
                WeiloMochiListSection(
                    header = "睡眠定时（最后 10s 对数渐弱）",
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
                                val badge = when (liveSleepTimerState.mode) {
                                    SleepTimerMode.END_OF_CURRENT_TRACK -> "本曲结束"
                                    else -> "${liveSleepTimerState.remainingMinutesRoundedUp}m"
                                }
                                Text(
                                    text = badge,
                                    style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.Bold),
                                    color = accentRed,
                                    modifier = Modifier.testTag("sleep_timer_active_badge"),
                                )
                                Text(
                                    text = "取消定时",
                                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color(0xFFFF6961),
                                    modifier = Modifier
                                        .testTag("sleep_timer_cancel")
                                        .clickable(onClick = onCancelSleepTimer)
                                        .padding(vertical = 2.dp),
                                )
                            }
                        }

                        WeiloMochiChipGroup(
                            contentPadding = PaddingValues(0.dp),
                            spacing = 6.dp,
                        ) {
                            SleepPresetsMin.forEach { mins ->
                                WeiloMochiChip(
                                    label = "${mins}分钟",
                                    selected = liveSleepTimerState.mode == SleepTimerMode.FIXED_DURATION &&
                                        liveSleepTimerState.totalDurationMs == mins * 60_000L,
                                    onDarkGlass = true,
                                    onClick = { onStartSleepTimer(mins) },
                                    modifier = Modifier.testTag("sleep_timer_${mins}m"),
                                )
                            }
                            WeiloMochiChip(
                                label = "播完当前曲",
                                selected = liveSleepTimerState.mode == SleepTimerMode.END_OF_CURRENT_TRACK,
                                onDarkGlass = true,
                                onClick = onStartSleepTimerEndOfTrack,
                                modifier = Modifier.testTag("sleep_timer_end_of_track"),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "自定义 ${customMinutes}m",
                                style = AmTheme.typography.caption1.tabularNumbers,
                                color = Color(0xB3FFFFFF),
                            )
                            WeiloMochiSlider(
                                value = customMinutes.toFloat(),
                                onValueChange = { customMinutes = it.roundToInt().coerceIn(5, 120) },
                                valueRange = 5f..120f,
                                detents = listOf(15f, 30f, 45f, 60f, 90f),
                                onDarkGlass = true,
                                modifier = Modifier.weight(1f),
                            )
                            WeiloMochiChip(
                                label = "启用",
                                selected = false,
                                onDarkGlass = true,
                                onClick = { onStartSleepTimer(customMinutes) },
                                modifier = Modifier.testTag("sleep_timer_custom_apply"),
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

                // --- 2. Crossfade ---
                WeiloMochiListSection(
                    header = "交叉淡入淡出",
                    onDarkGlass = true,
                    animateHeight = false,
                ) {
                    val isCrossfadeEnabled = crossfadeDurationSec > 0
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "交叉淡入淡出",
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                            )
                            Text(
                                text = if (isCrossfadeEnabled) {
                                    "切歌时重叠淡化 ${crossfadeDurationSec} 秒"
                                } else {
                                    "关闭"
                                },
                                fontSize = 11.sp,
                                color = if (isCrossfadeEnabled) accentRed else Color(0x99FFFFFF),
                                modifier = Modifier.testTag("crossfade_duration_label"),
                            )
                        }
                        WeiloMochiSwitch(
                            checked = isCrossfadeEnabled,
                            onCheckedChange = { enabled ->
                                onUpdateCrossfadeDurationSec(
                                    resolveToggledCrossfadeDurationSec(
                                        enabled = enabled,
                                        lastEnabledDurationSec = lastEnabledCrossfadeSec,
                                    ),
                                )
                            },
                            onDarkGlass = true,
                            modifier = Modifier.testTag("crossfade_enable_switch"),
                        )
                    }

                    if (isCrossfadeEnabled) {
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
                                Text(
                                    text = "1s",
                                    style = AmTheme.typography.caption1.tabularNumbers,
                                    color = Color(0x99FFFFFF),
                                )
                                WeiloMochiSlider(
                                    value = crossfadeDurationSec
                                        .coerceIn(1, PlaybackSettings.MAX_CROSSFADE_DURATION_SEC)
                                        .toFloat(),
                                    onValueChange = { raw ->
                                        val sec = raw.roundToInt()
                                            .coerceIn(1, PlaybackSettings.MAX_CROSSFADE_DURATION_SEC)
                                        if (sec != crossfadeDurationSec) {
                                            onUpdateCrossfadeDurationSec(sec)
                                        }
                                    },
                                    valueRange = 1f..PlaybackSettings.MAX_CROSSFADE_DURATION_SEC.toFloat(),
                                    steps = PlaybackSettings.MAX_CROSSFADE_DURATION_SEC - 2,
                                    onDarkGlass = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("crossfade_duration_slider"),
                                )
                                Text(
                                    text = "${PlaybackSettings.MAX_CROSSFADE_DURATION_SEC}s",
                                    style = AmTheme.typography.caption1.tabularNumbers,
                                    color = Color(0x99FFFFFF),
                                )
                            }
                        }
                    }
                }

                // --- 3. Playback Speed & Pitch (M6.7) ---
                WeiloMochiListSection(
                    header = "倍速播放",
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
                                text = "当前倍速",
                                style = AmTheme.typography.caption1,
                                color = Color(0xB3FFFFFF),
                            )
                            Text(
                                text = String.format(Locale.US, "%.2fx", playbackSpeed),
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
                            value = playbackSpeed.coerceIn(0.5f, 2.0f),
                            onValueChange = { raw ->
                                val snapped = (raw * 20f).roundToInt() / 20f
                                onSetPlaybackSpeed(snapped)
                            },
                            valueRange = 0.5f..2.0f,
                            detents = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f),
                            onDarkGlass = true,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("锁定原音高", style = AmTheme.typography.caption1, color = Color.White)
                            Text("关闭后将模拟黑胶变速同步变调", fontSize = 11.sp, color = Color(0x99FFFFFF))
                        }
                        WeiloMochiSwitch(
                            checked = lockPitch,
                            onCheckedChange = onSetLockPitch,
                            onDarkGlass = true,
                            modifier = Modifier.testTag("lock_pitch_switch"),
                        )
                    }
                }

                // --- 4. 5-Band Equalizer & System/Wavelet EQ (M6.8) ---
                WeiloMochiListSection(
                    header = "均衡器（5 段 EQ）",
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
                            text = "启用均衡器",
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
                                    label = preset.displayName,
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
                        title = "打开系统 / Wavelet 外部音效器",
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
