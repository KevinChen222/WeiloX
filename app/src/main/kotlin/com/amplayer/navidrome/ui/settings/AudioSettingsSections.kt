package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.amplayer.navidrome.R
import com.amplayer.navidrome.ui.SettingsToggleRow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.ui.SettingsSectionHeader
import com.kyant.capsule.ContinuousRoundedRectangle
import java.util.Locale
import kotlin.math.roundToInt

private val opus160 = TranscodeProfile(AudioFormat.OPUS, 160)
private val wifiPresets = listOf(TranscodeProfile.WiFiDefault, opus160, TranscodeProfile(AudioFormat.AAC, 256))
private val cellularPresets = listOf(TranscodeProfile.CellularDefault, opus160, TranscodeProfile.DataSaver)

private fun profileLabel(profile: TranscodeProfile): String = when {
    profile.isOriginalStream -> "原始音质"
    profile.maxBitRateKbps == 0 -> profile.format.displayName
    else -> "${profile.format.displayName} ${profile.maxBitRateKbps}k"
}

@Composable
private fun ProfileRow(title: String, presets: List<TranscodeProfile>, current: TranscodeProfile, onChange: (TranscodeProfile) -> Unit) {
    Column {
        Text(title, style = AmTheme.typography.body, color = AmTheme.colors.labelPrimary)
        val selected = presets.firstOrNull { it.cacheKeySegment == current.cacheKeySegment } ?: current
        SettingsChoices(includingCurrent(presets, selected), selected, ::profileLabel, onChange)
    }
}

@Composable
internal fun NetworkQualitySection(settings: PlaybackSettings, onWifi: (TranscodeProfile) -> Unit, onCellular: (TranscodeProfile) -> Unit) {
    AudioSection("在线播放音质") {
        ProfileRow("Wi-Fi", wifiPresets, settings.wifiProfile, onWifi)
        AmHairlineDivider()
        ProfileRow("移动网络", cellularPresets, settings.cellularProfile, onCellular)
    }
}

@Composable
internal fun PlaybackSettingsSection(settings: PlaybackSettings, onMode: (ReplayGainMode) -> Unit, onGain: (Double) -> Unit, onCrossfade: (Int) -> Unit, onDirectBypass: (Boolean) -> Unit) {
    AudioSection("播放效果") {
        SettingsToggleRow(
            title = stringResource(R.string.audio_direct_title),
            subtitle = stringResource(R.string.audio_direct_summary),
            checked = settings.directBypass,
            testTag = "settings_direct_bypass",
            onCheckedChange = onDirectBypass,
        )
        if (settings.directBypass) return@AudioSection
        AmHairlineDivider()
        Column {
            Text("响度归一化", style = AmTheme.typography.body, color = AmTheme.colors.labelPrimary)
            SettingsChoices(ReplayGainMode.entries, settings.replayGainMode, { mode ->
                when (mode) {
                    ReplayGainMode.OFF -> "关闭"
                    ReplayGainMode.TRACK -> "单曲"
                    ReplayGainMode.ALBUM -> "专辑"
                    ReplayGainMode.AUTO -> "智能"
                }
            }, onMode)
        }
        if (settings.replayGainMode != ReplayGainMode.OFF) {
            SettingsSlider(
                title = "预增益", value = settings.replayGainPreAmpDb.toFloat(),
                range = PlaybackSettings.MIN_PRE_AMP_DB.toFloat()..PlaybackSettings.MAX_PRE_AMP_DB.toFloat(),
                step = 0.5f, format = { String.format(Locale.US, "%+.1f dB", it) },
                onCommit = { onGain((it * 2).roundToInt() / 2.0) }, tag = "settings_preamp",
                default = PlaybackSettings.DEFAULT_PRE_AMP_DB.toFloat(),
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
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        }
    }
}
