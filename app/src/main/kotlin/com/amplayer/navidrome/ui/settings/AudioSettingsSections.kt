package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.ui.SettingsNavigationRow
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import ui.feice.mochi.basic.MochiAlign
import ui.feice.mochi.basic.MochiDropdownDefaults
import ui.feice.mochi.basic.MochiOpenMode
import ui.feice.mochi.basic.MochiPopoverButton
import ui.feice.mochi.basic.MochiPressStyle
import ui.feice.mochi.basic.MochiTrigger
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme

private val opus160 = TranscodeProfile(AudioFormat.OPUS, 160)
internal val wifiPresets = listOf(TranscodeProfile.WiFiDefault, opus160, TranscodeProfile(AudioFormat.AAC, 256))
internal val cellularPresets = listOf(TranscodeProfile.CellularDefault, opus160, TranscodeProfile.DataSaver)

internal fun profileLabel(profile: TranscodeProfile): String = when {
    profile.isOriginalStream -> "原始音质"
    profile.maxBitRateKbps == 0 -> profile.format.displayName
    else -> "${profile.format.displayName} ${profile.maxBitRateKbps}k"
}

internal fun streamingQualityCeilingLabel(tier: AudioQualityTier): String = when (tier) {
    AudioQualityTier.HI_RES -> "Hi-Res 无损"
    AudioQualityTier.LOSSLESS -> "无损 FLAC"
    AudioQualityTier.HIGH -> "极高音质"
    AudioQualityTier.STANDARD -> "标准音质"
    AudioQualityTier.LOW -> "流畅省流"
}

internal fun replayGainModeLabel(mode: ReplayGainMode): String = when (mode) {
    ReplayGainMode.OFF -> "关闭"
    ReplayGainMode.TRACK -> "单曲"
    ReplayGainMode.ALBUM -> "专辑"
    ReplayGainMode.AUTO -> "智能"
}

@Composable
private fun ProfileRow(
    title: String,
    presets: List<TranscodeProfile>,
    current: TranscodeProfile,
    anchorId: String,
    onChange: (TranscodeProfile) -> Unit,
) {
    val selected = presets.firstOrNull { it.cacheKeySegment == current.cacheKeySegment } ?: current
    SettingsLiquidOptionMenuRow(
        title = title,
        options = includingCurrent(presets, selected),
        current = selected,
        label = ::profileLabel,
        onSelect = onChange,
        rowTestTag = anchorId,
        triggerTestTag = "${anchorId}_trigger",
        optionTestTag = { "${anchorId}_${it.cacheKeySegment}" },
        anchorId = anchorId,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
internal fun NetworkQualitySection(
    settings: PlaybackSettings,
    onWifi: (TranscodeProfile) -> Unit,
    onCellular: (TranscodeProfile) -> Unit,
    onStreamingQualityCeiling: (AudioQualityTier) -> Unit = {},
) {
    AudioSection("在线播放音质") {
        SettingsLiquidOptionMenuRow(
            title = "流媒体 / 插件音质上限",
            options = AudioQualityTier.CEILING_ORDER,
            current = settings.streamingQualityCeiling,
            label = ::streamingQualityCeilingLabel,
            onSelect = onStreamingQualityCeiling,
            rowTestTag = "settings_streaming_quality_ceiling",
            triggerTestTag = "settings_streaming_quality_ceiling_trigger",
            optionTestTag = { "settings_streaming_quality_ceiling_${it.wireKey}" },
            anchorId = "settings_streaming_quality_ceiling",
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        ProfileRow("Wi-Fi", wifiPresets, settings.wifiProfile, "settings_wifi_quality", onWifi)
        ProfileRow("移动网络", cellularPresets, settings.cellularProfile, "settings_cellular_quality", onCellular)
    }
}

@Composable
internal fun HifiOutputSection(
    settings: PlaybackSettings,
    onOutputBackend: (AudioOutputBackendPreference) -> Unit,
    onBufferProfile: (AudioBufferProfile) -> Unit,
    onDsdOutputMode: (DsdOutputMode) -> Unit = {},
) {
    val backendTitle = stringResource(R.string.hifi_output_backend_title)
    val bufferTitle = stringResource(R.string.hifi_buffer_profile_title)
    val dsdTitle = stringResource(R.string.hifi_dsd_output_mode_title)
    val backendPoints = remember {
        listOf(
            "AudioTrack" to "兼容性最广，支持系统混音与蓝牙设备。",
            "AAudio MMAP" to "低延迟内存映射路径，绕过部分系统音频服务缓冲。",
            "Bit-Perfect" to "Android 14+ USB DAC 支持请求 HAL 原生采样率与位深直通。",
        )
    }
    val dsdPoints = remember {
        listOf(
            "DoP" to "将 DSD 比特流封装在 24-bit PCM 帧中透传给支持 DoP 的外置 DAC；若不满足直通条件将自动回退 PCM。",
            "PCM" to "内置解码器实时转为高精度 PCM 输出，兼容所有输出设备。",
        )
    }

    AudioSection(stringResource(R.string.hifi_output_section_title)) {
        AudiophileOptionMenuRow(
            title = backendTitle,
            options = AudioOutputBackendPreference.entries,
            current = settings.outputBackendPreference,
            label = { it.displayName },
            onSelect = onOutputBackend,
            rowTestTag = "settings_output_backend",
            triggerTestTag = "settings_output_backend_trigger",
            optionTestTag = { "settings_output_backend_${it.name}" },
            anchorId = "settings_output_backend",
            infoTitle = backendTitle,
            infoSummary = "决定音频数据写入 Android 音频驱动的方式，可根据外设与稳定性按需选择。",
            infoPoints = backendPoints,
            infoTestTag = "settings_output_backend_info",
        )
        AudiophileOptionMenuRow(
            title = bufferTitle,
            options = AudioBufferProfile.entries,
            current = settings.bufferProfile,
            label = { it.displayName },
            onSelect = onBufferProfile,
            rowTestTag = "settings_buffer_profile",
            triggerTestTag = "settings_buffer_profile_trigger",
            optionTestTag = { "settings_buffer_profile_${it.name}" },
            anchorId = "settings_buffer_profile",
            infoTitle = bufferTitle,
            infoSummary = "较小缓冲可加快起播与切歌响应，但在高码率或省电调度下更易欠载（XRun）；若出现断音爆音建议调大缓冲档位。",
            infoTestTag = "settings_buffer_profile_info",
        )
        AudiophileOptionMenuRow(
            title = dsdTitle,
            options = DsdOutputMode.entries,
            current = settings.dsdOutputMode,
            label = { it.displayName },
            onSelect = onDsdOutputMode,
            rowTestTag = "settings_dsd_output_mode",
            triggerTestTag = "settings_dsd_output_mode_trigger",
            optionTestTag = { "settings_dsd_output_mode_${it.name}" },
            anchorId = "settings_dsd_output_mode",
            infoTitle = dsdTitle,
            infoSummary = "控制播放 DSF / DFF 音轨时的输出封装策略。",
            infoPoints = dsdPoints,
            infoTestTag = "settings_dsd_output_mode_info",
        )
    }
}

internal fun summarizeHifiDspStatus(settings: PlaybackSettings): String {
    if (settings.directBypass) return "音频直通"
    val dsp = settings.dspSettings
    val parts = buildList {
        if (dsp.parametricEq.enabled && dsp.parametricEq.bands.isNotEmpty()) {
            add("PEQ ${dsp.parametricEq.bands.size}段")
        }
        if (dsp.crossfeed > 0.001f) add("Crossfeed")
        if (abs(dsp.balance) > 0.001f) add("平衡")
        if (dsp.mono) add("单声道")
        if (dsp.limiter.enabled) add("Limiter")
        if (dsp.dither == DitherMode.TPDF) add("TPDF")
        if (settings.perDeviceProfilesEnabled) add("外设配置")
    }
    return if (parts.isEmpty()) "默认" else parts.joinToString(" · ")
}

@Composable
internal fun PlaybackSettingsSection(
    settings: PlaybackSettings,
    onMode: (ReplayGainMode) -> Unit,
    onGain: (Double) -> Unit,
    onCrossfade: (Int) -> Unit,
    onDirectBypass: (Boolean) -> Unit,
    onOpenHifiDsp: (() -> Unit)? = null,
) {
    val directTitle = stringResource(R.string.audio_direct_title)
    val directSummary = stringResource(R.string.audio_direct_summary)
    val directRowInteraction = remember { MutableInteractionSource() }
    val directPoints = remember {
        listOf(
            "无损透传" to "搭配 Bit-Perfect / USB DAC 可最大限度保持原始采样率与位深。",
        )
    }
    val replayGainPoints = remember {
        listOf(
            "单曲 / 专辑" to "分别按单曲响度或整张专辑动态范围校准。",
            "智能" to "顺序播放专辑时使用专辑增益，随机或歌单播放时切换为单曲增益。",
        )
    }
    val zeroDetents = remember { listOf(0f) }

    AudioSection("播放效果") {
        WeiloMochiListRow(
            title = directTitle,
            trailing = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AudiophileTermPopoverButton(
                        title = directTitle,
                        summary = directSummary,
                        points = directPoints,
                        testTag = "settings_direct_bypass_info",
                    )
                    WeiloMochiSwitch(
                        checked = settings.directBypass,
                        onCheckedChange = onDirectBypass,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            },
            modifier = Modifier
                .testTag("settings_direct_bypass")
                .toggleable(
                    value = settings.directBypass,
                    interactionSource = directRowInteraction,
                    indication = null,
                    role = Role.Switch,
                    onValueChange = onDirectBypass,
                ),
        )
        if (onOpenHifiDsp != null) {
            SettingsNavigationRow(
                title = stringResource(R.string.hifi_dsp_entry_title),
                titleColor = AmTheme.colors.labelPrimary,
                trailingText = summarizeHifiDspStatus(settings),
                testTag = "settings_open_hifi_dsp",
                onClick = onOpenHifiDsp,
            )
        }
        if (settings.directBypass) return@AudioSection
        AudiophileOptionMenuRow(
            title = "响度归一化",
            options = ReplayGainMode.entries,
            current = settings.replayGainMode,
            label = ::replayGainModeLabel,
            onSelect = onMode,
            rowTestTag = "settings_replay_gain",
            triggerTestTag = "settings_replay_gain_trigger",
            optionTestTag = { "settings_replay_gain_${it.name}" },
            anchorId = "settings_replay_gain",
            infoTitle = "响度归一化 (ReplayGain)",
            infoSummary = "依据音频标签中的 ReplayGain 响度信息自动平衡不同专辑音量，避免切歌时忽大忽小。",
            infoPoints = replayGainPoints,
            infoTestTag = "settings_replay_gain_info",
        )
        if (settings.replayGainMode != ReplayGainMode.OFF) {
            SettingsSlider(
                title = "预增益", value = settings.replayGainPreAmpDb.toFloat(),
                range = PlaybackSettings.MIN_PRE_AMP_DB.toFloat()..PlaybackSettings.MAX_PRE_AMP_DB.toFloat(),
                step = 0.5f, format = { String.format(Locale.US, "%+.1f dB", it) },
                onCommit = { onGain((it * 2).roundToInt() / 2.0) }, tag = "settings_preamp",
                default = PlaybackSettings.DEFAULT_PRE_AMP_DB.toFloat(),
                origin = 0f,
                detents = zeroDetents,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        SettingsSlider(
            title = "歌曲交叉淡化", value = settings.crossfadeDurationSec.toFloat(),
            range = PlaybackSettings.MIN_CROSSFADE_DURATION_SEC.toFloat()..PlaybackSettings.MAX_CROSSFADE_DURATION_SEC.toFloat(),
            step = 1f, format = { if (it.roundToInt() == 0) "关闭" else "${it.roundToInt()} 秒" },
            onCommit = { onCrossfade(it.roundToInt()) }, tag = "settings_crossfade",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun AudioSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    WeiloMochiListSection(
        header = title,
        content = content,
    )
}

@Composable
private fun <T> AudiophileOptionMenuRow(
    title: String,
    options: List<T>,
    current: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    rowTestTag: String,
    triggerTestTag: String,
    optionTestTag: (T) -> String,
    anchorId: String,
    infoTitle: String,
    infoSummary: String,
    infoTestTag: String,
    infoPoints: List<Pair<String, String>> = emptyList(),
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SettingsLiquidOptionMenuRow(
            title = title,
            options = options,
            current = current,
            label = label,
            onSelect = onSelect,
            rowTestTag = rowTestTag,
            triggerTestTag = triggerTestTag,
            optionTestTag = optionTestTag,
            anchorId = anchorId,
            modifier = Modifier.weight(1f),
        )
        AudiophileTermPopoverButton(
            title = infoTitle,
            summary = infoSummary,
            points = infoPoints,
            testTag = infoTestTag,
        )
    }
}

/**
 * Ref-counted tracker signaling when any detached [AudiophileTermPopoverButton] overlay is open or
 * closing so `SettingsCenterScreen` activates `liquidGlassSource(settingsMenuBackdrop)` on demand
 * while preserving zero-overhead idle/scroll recording when all overlays are closed.
 */
@Stable
internal class SettingsPopoverBackdropTracker {
    private var activeCount by mutableIntStateOf(0)

    val isActive: Boolean
        get() = activeCount > 0

    fun acquire() {
        activeCount += 1
    }

    fun release() {
        activeCount = (activeCount - 1).coerceAtLeast(0)
    }
}

internal val LocalSettingsPopoverBackdropTracker:
    ProvidableCompositionLocal<SettingsPopoverBackdropTracker?> =
    staticCompositionLocalOf { null }

/**
 * Compact `ⓘ` help popover button for audiophile terminology.
 *
 * Strictly stays in non-overlapping [MochiOpenMode.Detach] with `liquidCover = false` (never
 * covering the `ⓘ` trigger button) while inheriting Mochi's live liquid glass material via
 * `ProvideWeiloMochiBackdrop` (falling back cleanly to opaque surface fills on API 29–32).
 */
@Composable
internal fun AudiophileTermPopoverButton(
    title: String,
    summary: String,
    modifier: Modifier = Modifier,
    points: List<Pair<String, String>> = emptyList(),
    align: MochiAlign = MochiAlign.End,
    width: Dp = 276.dp,
    testTag: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    val backdropTracker = LocalSettingsPopoverBackdropTracker.current
    DisposableEffect(backdropTracker, expanded) {
        if (backdropTracker != null && expanded) {
            backdropTracker.acquire()
            onDispose { backdropTracker.release() }
        } else {
            onDispose {}
        }
    }
    val amColors = AmTheme.colors
    val panelBg = when {
        amColors.isOled -> Color(0xFF1A1A20)
        amColors.isDark -> amColors.surfaceElevated
        else -> Color.White
    }
    val buttonBg = when {
        amColors.isOled -> Color(0xFF1E1E24)
        amColors.isDark -> Color(0xFF2C2C30)
        else -> Color(0xFFEAEAF0)
    }
    val popoverColors = MochiDropdownDefaults.dropdownColors(
        buttonColor = buttonBg,
        buttonContentColor = amColors.labelSecondary,
        panelColor = panelBg,
        panelContentColor = amColors.labelPrimary,
        shadowColor = Color.Black.copy(alpha = if (amColors.isDark) 0.45f else 0.16f),
        glowColor = Color.White.copy(alpha = if (amColors.isDark) 0.12f else 0.24f),
    )
    val behavior = remember(align) {
        MochiDropdownDefaults.behavior(
            openMode = MochiOpenMode.Detach,
            trigger = MochiTrigger.LongPress,
            pressStyle = MochiPressStyle.Grow,
            align = align,
            liquidCover = false,
        )
    }
    val infoIcon = WeiloMochiIcons.infoCircle(selected = expanded)

    MochiPopoverButton(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        width = width,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        colors = popoverColors,
        behavior = behavior,
        buttonPadding = PaddingValues(0.dp),
        buttonMinHeight = 28.dp,
        modifier = modifier
            .size(28.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .semantics { contentDescription = "$title 说明" },
        popover = {
            DisposableEffect(backdropTracker) {
                if (backdropTracker != null) {
                    backdropTracker.acquire()
                    onDispose { backdropTracker.release() }
                } else {
                    onDispose {}
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = title,
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = amColors.labelPrimary,
                )
                Text(
                    text = summary,
                    style = MochiTheme.textStyles.footnote.copy(lineHeight = 18.sp),
                    color = amColors.labelSecondary,
                )
                if (points.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        points.forEach { (term, desc) ->
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(
                                    text = term,
                                    style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                                    color = amColors.labelPrimary,
                                )
                                Text(
                                    text = desc,
                                    style = MochiTheme.textStyles.footnote.copy(lineHeight = 17.sp),
                                    color = amColors.labelSecondary,
                                )
                            }
                        }
                    }
                }
            }
        },
    ) {
        Image(
            painter = rememberVectorPainter(infoIcon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(
                if (expanded) amColors.brandPrimary else amColors.labelSecondary,
            ),
            modifier = Modifier.size(16.dp),
        )
    }
}
