package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.ui.SettingsNavigationRow
import com.amplayer.navidrome.ui.SettingsSectionHeader
import com.amplayer.navidrome.ui.SettingsToggleRow
import com.kyant.capsule.ContinuousRoundedRectangle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val opus160 = TranscodeProfile(AudioFormat.OPUS, 160)
private val wifiPresets = listOf(TranscodeProfile.WiFiDefault, opus160, TranscodeProfile(AudioFormat.AAC, 256))
private val cellularPresets = listOf(TranscodeProfile.CellularDefault, opus160, TranscodeProfile.DataSaver)

private fun profileLabel(profile: TranscodeProfile): String = when {
    profile.isOriginalStream -> "原始音质"
    profile.maxBitRateKbps == 0 -> profile.format.displayName
    else -> "${profile.format.displayName} ${profile.maxBitRateKbps}k"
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
    )
}

@Composable
internal fun NetworkQualitySection(
    settings: PlaybackSettings,
    onWifi: (TranscodeProfile) -> Unit,
    onCellular: (TranscodeProfile) -> Unit,
) {
    AudioSection("在线播放音质") {
        ProfileRow("Wi-Fi", wifiPresets, settings.wifiProfile, "settings_wifi_quality", onWifi)
        AmHairlineDivider()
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
    AudioSection(stringResource(R.string.hifi_output_section_title)) {
        SettingsLiquidOptionMenuRow(
            title = stringResource(R.string.hifi_output_backend_title),
            options = AudioOutputBackendPreference.entries,
            current = settings.outputBackendPreference,
            label = { it.displayName },
            onSelect = onOutputBackend,
            rowTestTag = "settings_output_backend",
            triggerTestTag = "settings_output_backend_trigger",
            optionTestTag = { "settings_output_backend_${it.name}" },
            anchorId = "settings_output_backend",
        )
        AmHairlineDivider()
        SettingsLiquidOptionMenuRow(
            title = stringResource(R.string.hifi_buffer_profile_title),
            options = AudioBufferProfile.entries,
            current = settings.bufferProfile,
            label = { it.displayName },
            onSelect = onBufferProfile,
            rowTestTag = "settings_buffer_profile",
            triggerTestTag = "settings_buffer_profile_trigger",
            optionTestTag = { "settings_buffer_profile_${it.name}" },
            anchorId = "settings_buffer_profile",
        )
        AmHairlineDivider()
        SettingsLiquidOptionMenuRow(
            title = stringResource(R.string.hifi_dsd_output_mode_title),
            options = DsdOutputMode.entries,
            current = settings.dsdOutputMode,
            label = { it.displayName },
            onSelect = onDsdOutputMode,
            rowTestTag = "settings_dsd_output_mode",
            triggerTestTag = "settings_dsd_output_mode_trigger",
            optionTestTag = { "settings_dsd_output_mode_${it.name}" },
            anchorId = "settings_dsd_output_mode",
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
    AudioSection("播放效果") {
        SettingsToggleRow(
            title = stringResource(R.string.audio_direct_title),
            checked = settings.directBypass,
            testTag = "settings_direct_bypass",
            onCheckedChange = onDirectBypass,
        )
        if (onOpenHifiDsp != null) {
            AmHairlineDivider()
            SettingsNavigationRow(
                title = stringResource(R.string.hifi_dsp_entry_title),
                titleColor = AmTheme.colors.labelPrimary,
                trailingText = summarizeHifiDspStatus(settings),
                testTag = "settings_open_hifi_dsp",
                onClick = onOpenHifiDsp,
            )
        }
        if (settings.directBypass) return@AudioSection
        AmHairlineDivider()
        SettingsLiquidOptionMenuRow(
            title = "响度归一化",
            options = ReplayGainMode.entries,
            current = settings.replayGainMode,
            label = ::replayGainModeLabel,
            onSelect = onMode,
            rowTestTag = "settings_replay_gain",
            triggerTestTag = "settings_replay_gain_trigger",
            optionTestTag = { "settings_replay_gain_${it.name}" },
            anchorId = "settings_replay_gain",
        )
        if (settings.replayGainMode != ReplayGainMode.OFF) {
            SettingsSlider(
                title = "预增益", value = settings.replayGainPreAmpDb.toFloat(),
                range = PlaybackSettings.MIN_PRE_AMP_DB.toFloat()..PlaybackSettings.MAX_PRE_AMP_DB.toFloat(),
                step = 0.5f, format = { String.format(Locale.US, "%+.1f dB", it) },
                onCommit = { onGain((it * 2).roundToInt() / 2.0) }, tag = "settings_preamp",
                default = PlaybackSettings.DEFAULT_PRE_AMP_DB.toFloat(),
                origin = 0f,
                detents = listOf(0f),
            )
        }
        AmHairlineDivider()
        SettingsSlider(
            title = "歌曲交叉淡化", value = settings.crossfadeDurationSec.toFloat(),
            range = PlaybackSettings.MIN_CROSSFADE_DURATION_SEC.toFloat()..PlaybackSettings.MAX_CROSSFADE_DURATION_SEC.toFloat(),
            step = 1f, format = { if (it.roundToInt() == 0) "关闭" else "${it.roundToInt()} 秒" },
            onCommit = { onCrossfade(it.roundToInt()) }, tag = "settings_crossfade",
        )
    }
}

@Composable
private fun AudioSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSectionHeader(title)
        AmCard(shape = ContinuousRoundedRectangle(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { content() }
        }
    }
}
