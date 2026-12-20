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
import androidx.compose.ui.platform.LocalContext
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
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.ui.SettingsNavigationRow
import com.amplayer.navidrome.ui.common.labelRes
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
    profile.isOriginalStream -> "Original Quality"
    profile.maxBitRateKbps == 0 -> profile.format.displayName
    else -> "${profile.format.displayName} ${profile.maxBitRateKbps}k"
}

internal fun localizedProfileLabel(
    profile: TranscodeProfile,
    originalQualityLabel: String,
): String = when {
    profile.isOriginalStream -> originalQualityLabel
    profile.maxBitRateKbps == 0 -> profile.format.displayName
    else -> "${profile.format.displayName} ${profile.maxBitRateKbps}k"
}

internal fun streamingQualityCeilingLabel(tier: AudioQualityTier): String = when (tier) {
    AudioQualityTier.HI_RES -> "Hi-Res Lossless"
    AudioQualityTier.LOSSLESS -> "Lossless FLAC"
    AudioQualityTier.HIGH -> "High Quality"
    AudioQualityTier.STANDARD -> "Standard"
    AudioQualityTier.LOW -> "Data Saver"
}

internal fun replayGainModeLabel(mode: ReplayGainMode): String = when (mode) {
    ReplayGainMode.OFF -> "Off"
    ReplayGainMode.TRACK -> "Track"
    ReplayGainMode.ALBUM -> "Album"
    ReplayGainMode.AUTO -> "Auto"
}

@androidx.annotation.StringRes
internal fun replayGainModeLabelRes(mode: ReplayGainMode): Int = when (mode) {
    ReplayGainMode.OFF -> R.string.settings_audio_replaygain_off
    ReplayGainMode.TRACK -> R.string.settings_audio_replaygain_track
    ReplayGainMode.ALBUM -> R.string.settings_audio_replaygain_album
    ReplayGainMode.AUTO -> R.string.settings_audio_replaygain_auto
}

@Composable
private fun ProfileRow(
    title: String,
    presets: List<TranscodeProfile>,
    current: TranscodeProfile,
    anchorId: String,
    onChange: (TranscodeProfile) -> Unit,
) {
    val originalQualityLabel = stringResource(R.string.settings_audio_original_quality)
    val selected = presets.firstOrNull { it.cacheKeySegment == current.cacheKeySegment } ?: current
    SettingsLiquidOptionMenuRow(
        title = title,
        options = includingCurrent(presets, selected),
        current = selected,
        label = { localizedProfileLabel(it, originalQualityLabel) },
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
    val context = LocalContext.current
    AudioSection(stringResource(R.string.settings_audio_network_quality_section)) {
        SettingsLiquidOptionMenuRow(
            title = stringResource(R.string.settings_audio_streaming_ceiling_title),
            options = AudioQualityTier.CEILING_ORDER,
            current = settings.streamingQualityCeiling,
            label = { context.getString(it.labelRes()) },
            onSelect = onStreamingQualityCeiling,
            rowTestTag = "settings_streaming_quality_ceiling",
            triggerTestTag = "settings_streaming_quality_ceiling_trigger",
            optionTestTag = { "settings_streaming_quality_ceiling_${it.wireKey}" },
            anchorId = "settings_streaming_quality_ceiling",
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        ProfileRow("Wi-Fi", wifiPresets, settings.wifiProfile, "settings_wifi_quality", onWifi)
        ProfileRow(
            stringResource(R.string.settings_audio_cellular_title),
            cellularPresets,
            settings.cellularProfile,
            "settings_cellular_quality",
            onCellular,
        )
    }
}

@Composable
internal fun HifiOutputSection(
    settings: PlaybackSettings,
    onOutputBackend: (AudioOutputBackendPreference) -> Unit,
    onBufferProfile: (AudioBufferProfile) -> Unit,
    onDsdOutputMode: (DsdOutputMode) -> Unit = {},
) {
    val context = LocalContext.current
    val backendTitle = stringResource(R.string.hifi_output_backend_title)
    val bufferTitle = stringResource(R.string.hifi_buffer_profile_title)
    val dsdTitle = stringResource(R.string.hifi_dsd_output_mode_title)
    val audioTrackDesc = stringResource(R.string.settings_audio_backend_audiotrack_desc)
    val aaudioDesc = stringResource(R.string.settings_audio_backend_aaudio_desc)
    val bitPerfectDesc = stringResource(R.string.settings_audio_backend_bitperfect_desc)
    val backendPoints = remember(audioTrackDesc, aaudioDesc, bitPerfectDesc) {
        listOf(
            "AudioTrack" to audioTrackDesc,
            "AAudio MMAP" to aaudioDesc,
            "Bit-Perfect" to bitPerfectDesc,
        )
    }
    val dsdDopDesc = stringResource(R.string.settings_audio_dsd_dop_desc)
    val dsdPcmDesc = stringResource(R.string.settings_audio_dsd_pcm_desc)
    val dsdPoints = remember(dsdDopDesc, dsdPcmDesc) {
        listOf(
            "DoP" to dsdDopDesc,
            "PCM" to dsdPcmDesc,
        )
    }

    AudioSection(stringResource(R.string.hifi_output_section_title)) {
        AudiophileOptionMenuRow(
            title = backendTitle,
            options = AudioOutputBackendPreference.entries,
            current = settings.outputBackendPreference,
            label = { context.getString(it.labelRes()) },
            onSelect = onOutputBackend,
            rowTestTag = "settings_output_backend",
            triggerTestTag = "settings_output_backend_trigger",
            optionTestTag = { "settings_output_backend_${it.name}" },
            anchorId = "settings_output_backend",
            infoTitle = backendTitle,
            infoSummary = stringResource(R.string.settings_audio_backend_summary),
            infoPoints = backendPoints,
            infoTestTag = "settings_output_backend_info",
        )
        AudiophileOptionMenuRow(
            title = bufferTitle,
            options = AudioBufferProfile.entries,
            current = settings.bufferProfile,
            label = { context.getString(it.labelRes()) },
            onSelect = onBufferProfile,
            rowTestTag = "settings_buffer_profile",
            triggerTestTag = "settings_buffer_profile_trigger",
            optionTestTag = { "settings_buffer_profile_${it.name}" },
            anchorId = "settings_buffer_profile",
            infoTitle = bufferTitle,
            infoSummary = stringResource(R.string.settings_audio_buffer_summary),
            infoTestTag = "settings_buffer_profile_info",
        )
        AudiophileOptionMenuRow(
            title = dsdTitle,
            options = DsdOutputMode.entries,
            current = settings.dsdOutputMode,
            label = { context.getString(it.labelRes()) },
            onSelect = onDsdOutputMode,
            rowTestTag = "settings_dsd_output_mode",
            triggerTestTag = "settings_dsd_output_mode_trigger",
            optionTestTag = { "settings_dsd_output_mode_${it.name}" },
            anchorId = "settings_dsd_output_mode",
            infoTitle = dsdTitle,
            infoSummary = stringResource(R.string.settings_audio_dsd_summary),
            infoPoints = dsdPoints,
            infoTestTag = "settings_dsd_output_mode_info",
        )
    }
}

internal fun summarizeHifiDspStatus(
    settings: PlaybackSettings,
    context: android.content.Context? = null,
): String {
    if (settings.directBypass) {
        return context?.getString(R.string.settings_dsp_status_direct_bypass) ?: "Audio Direct"
    }
    val dsp = settings.dspSettings
    val parts = buildList {
        if (dsp.parametricEq.enabled && dsp.parametricEq.bands.isNotEmpty()) {
            add(
                context?.getString(R.string.settings_dsp_status_peq_bands, dsp.parametricEq.bands.size)
                    ?: "PEQ ${dsp.parametricEq.bands.size}-band",
            )
        }
        if (dsp.crossfeed > 0.001f) add("Crossfeed")
        if (abs(dsp.balance) > 0.001f) {
            add(context?.getString(R.string.settings_dsp_status_balance) ?: "Balance")
        }
        if (dsp.mono) {
            add(context?.getString(R.string.settings_dsp_status_mono) ?: "Mono")
        }
        if (dsp.limiter.enabled) add("Limiter")
        if (dsp.dither == DitherMode.TPDF) add("TPDF")
        if (settings.perDeviceProfilesEnabled) {
            add(context?.getString(R.string.settings_dsp_status_per_device) ?: "Per-Device")
        }
    }
    val defaultLabel = context?.getString(R.string.settings_dsp_status_default) ?: "Default"
    return if (parts.isEmpty()) defaultLabel else parts.joinToString(" · ")
}

@Composable
internal fun PlaybackSettingsSection(
    settings: PlaybackSettings,
    onMode: (ReplayGainMode) -> Unit,
    onGain: (Double) -> Unit,
    onCrossfade: (Int) -> Unit,
    onDirectBypass: (Boolean) -> Unit,
    onOpenHifiDsp: (() -> Unit)? = null,
    onCrossfadeMode: (CrossfadeMode, Int?) -> Unit = { mode, sec ->
        when (mode) {
            CrossfadeMode.OFF -> onCrossfade(0)
            CrossfadeMode.FIXED -> onCrossfade((sec ?: PlaybackSettings.DEFAULT_ENABLED_FIXED_CROSSFADE_SEC).coerceAtLeast(1))
            CrossfadeMode.AUTOMIX -> Unit
        }
    },
) {
    val context = LocalContext.current
    val directTitle = stringResource(R.string.audio_direct_title)
    val directSummary = stringResource(R.string.audio_direct_summary)
    val directRowInteraction = remember { MutableInteractionSource() }
    val directPointTitle = stringResource(R.string.settings_audio_direct_point_title)
    val directPointDesc = stringResource(R.string.settings_audio_direct_point_desc)
    val directPoints = remember(directPointTitle, directPointDesc) {
        listOf(directPointTitle to directPointDesc)
    }
    val rgTrackAlbumTitle = stringResource(R.string.settings_audio_replaygain_point_track_album_title)
    val rgTrackAlbumDesc = stringResource(R.string.settings_audio_replaygain_point_track_album_desc)
    val rgAutoTitle = stringResource(R.string.settings_audio_replaygain_point_auto_title)
    val rgAutoDesc = stringResource(R.string.settings_audio_replaygain_point_auto_desc)
    val replayGainPoints = remember(rgTrackAlbumTitle, rgTrackAlbumDesc, rgAutoTitle, rgAutoDesc) {
        listOf(
            rgTrackAlbumTitle to rgTrackAlbumDesc,
            rgAutoTitle to rgAutoDesc,
        )
    }
    val zeroDetents = remember { listOf(0f) }
    val crossfadeOffLabel = stringResource(R.string.settings_audio_replaygain_off)
    val cfOffTitle = stringResource(R.string.settings_audio_crossfade_mode_info_off_label)
    val cfOffDesc = stringResource(R.string.settings_audio_crossfade_mode_info_off_body)
    val cfFixedTitle = stringResource(R.string.settings_audio_crossfade_mode_info_fixed_label)
    val cfFixedDesc = stringResource(R.string.settings_audio_crossfade_mode_info_fixed_body)
    val cfAutomixTitle = stringResource(R.string.settings_audio_crossfade_mode_info_automix_label)
    val cfAutomixDesc = stringResource(R.string.settings_audio_crossfade_mode_info_automix_body)
    val crossfadeModePoints = remember(cfOffTitle, cfOffDesc, cfFixedTitle, cfFixedDesc, cfAutomixTitle, cfAutomixDesc) {
        listOf(
            cfOffTitle to cfOffDesc,
            cfFixedTitle to cfFixedDesc,
            cfAutomixTitle to cfAutomixDesc,
        )
    }

    AudioSection(stringResource(R.string.settings_audio_effects_section)) {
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
                trailingText = summarizeHifiDspStatus(settings, context),
                testTag = "settings_open_hifi_dsp",
                onClick = onOpenHifiDsp,
            )
        }
        if (settings.directBypass) return@AudioSection
        AudiophileOptionMenuRow(
            title = stringResource(R.string.settings_audio_replaygain_title),
            options = ReplayGainMode.entries,
            current = settings.replayGainMode,
            label = { context.getString(replayGainModeLabelRes(it)) },
            onSelect = onMode,
            rowTestTag = "settings_replay_gain",
            triggerTestTag = "settings_replay_gain_trigger",
            optionTestTag = { "settings_replay_gain_${it.name}" },
            anchorId = "settings_replay_gain",
            infoTitle = stringResource(R.string.settings_audio_replaygain_info_title),
            infoSummary = stringResource(R.string.settings_audio_replaygain_info_summary),
            infoPoints = replayGainPoints,
            infoTestTag = "settings_replay_gain_info",
        )
        if (settings.replayGainMode != ReplayGainMode.OFF) {
            SettingsSlider(
                title = stringResource(R.string.settings_audio_preamp_title),
                value = settings.replayGainPreAmpDb.toFloat(),
                range = PlaybackSettings.MIN_PRE_AMP_DB.toFloat()..PlaybackSettings.MAX_PRE_AMP_DB.toFloat(),
                step = 0.5f, format = { String.format(Locale.US, "%+.1f dB", it) },
                onCommit = { onGain((it * 2).roundToInt() / 2.0) }, tag = "settings_preamp",
                default = PlaybackSettings.DEFAULT_PRE_AMP_DB.toFloat(),
                origin = 0f,
                detents = zeroDetents,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        val effectiveCrossfadeMode = settings.effectiveCrossfadeMode
        AudiophileOptionMenuRow(
            title = stringResource(R.string.settings_audio_crossfade_mode_title),
            options = CrossfadeMode.entries,
            current = effectiveCrossfadeMode,
            label = { mode ->
                when (mode) {
                    CrossfadeMode.OFF -> context.getString(R.string.crossfade_mode_off)
                    CrossfadeMode.FIXED -> context.getString(R.string.crossfade_mode_fixed)
                    CrossfadeMode.AUTOMIX -> context.getString(R.string.crossfade_mode_automix)
                }
            },
            onSelect = { mode ->
                val fixedSec = if (mode == CrossfadeMode.FIXED) {
                    settings.crossfadeDurationSec.takeIf { it > 0 }
                        ?: PlaybackSettings.DEFAULT_ENABLED_FIXED_CROSSFADE_SEC
                } else {
                    null
                }
                onCrossfadeMode(mode, fixedSec)
            },
            rowTestTag = "settings_crossfade_mode",
            triggerTestTag = "settings_crossfade_mode_trigger",
            optionTestTag = { "settings_crossfade_mode_${it.name}" },
            anchorId = "settings_crossfade_mode",
            infoTitle = stringResource(R.string.settings_audio_crossfade_mode_info_title),
            infoSummary = stringResource(R.string.settings_audio_crossfade_mode_info_summary),
            infoPoints = crossfadeModePoints,
            infoTestTag = "settings_crossfade_mode_info",
        )
        if (effectiveCrossfadeMode == CrossfadeMode.FIXED) {
            SettingsSlider(
                title = stringResource(R.string.settings_audio_crossfade_title),
                value = settings.crossfadeDurationSec.toFloat(),
                range = PlaybackSettings.MIN_CROSSFADE_DURATION_SEC.toFloat()..PlaybackSettings.MAX_CROSSFADE_DURATION_SEC.toFloat(),
                step = 1f,
                format = {
                    val sec = it.roundToInt()
                    if (sec == 0) crossfadeOffLabel else context.getString(R.string.settings_audio_crossfade_seconds, sec)
                },
                onCommit = { onCrossfade(it.roundToInt()) }, tag = "settings_crossfade",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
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
    val infoContentDescription = stringResource(R.string.settings_audiophile_term_info_cd, title)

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
            .semantics { contentDescription = infoContentDescription },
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
