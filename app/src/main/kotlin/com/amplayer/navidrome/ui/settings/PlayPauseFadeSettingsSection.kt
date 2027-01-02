package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSliderRow
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.SettingsToggleRow
import kotlin.math.roundToInt
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.MochiCounterText

internal const val TARGET_PLAY_PAUSE_FADE_ENABLED: String = "settings.personalization.play_pause_fade_enabled"
internal const val TARGET_PLAY_PAUSE_FADE_DURATION_MS: String = "settings.personalization.play_pause_fade_duration_ms"
internal const val TARGET_PLAY_PAUSE_FADE_RESET: String = "settings.personalization.play_pause_fade_reset"

/**
 * Resolves either a normalized slider fraction (`0.0..1.0`) or a direct millisecond value
 * (`50..1000`) supplied by ADB Automation `set_slider` into a snapped valid fade duration.
 */
internal fun resolveAutomationFadeDurationMs(rawValue: Float): Int {
    if (!rawValue.isFinite()) return PlaybackSettings.DEFAULT_PLAY_PAUSE_FADE_MS
    val rawMs = if (rawValue in 0f..1f) {
        val span = (PlaybackSettings.MAX_PLAY_PAUSE_FADE_MS - PlaybackSettings.MIN_PLAY_PAUSE_FADE_MS).toFloat()
        (PlaybackSettings.MIN_PLAY_PAUSE_FADE_MS + rawValue * span).roundToInt()
    } else {
        rawValue.roundToInt()
    }
    return PlaybackSettings.sanitizePlayPauseFadeDurationMs(rawMs)
}

@Composable
internal fun PlayPauseFadeSettingsSection(
    playPauseFadeEnabled: Boolean,
    playPauseFadeDurationMs: Int,
    onSetPlayPauseFadeEnabled: (Boolean) -> Unit,
    onSetPlayPauseFadeDurationMs: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onResetPlayPauseFadeDurationMs: () -> Unit = { onSetPlayPauseFadeDurationMs(PlaybackSettings.DEFAULT_PLAY_PAUSE_FADE_MS) },
) {
    val colors = AmTheme.colors
    val minMs = PlaybackSettings.MIN_PLAY_PAUSE_FADE_MS
    val maxMs = PlaybackSettings.MAX_PLAY_PAUSE_FADE_MS
    val stepMs = PlaybackSettings.PLAY_PAUSE_FADE_STEP_MS
    val defaultMs = PlaybackSettings.DEFAULT_PLAY_PAUSE_FADE_MS
    val sanitizedPersistedMs = PlaybackSettings.sanitizePlayPauseFadeDurationMs(playPauseFadeDurationMs)

    var lastCommittedMs by remember(sanitizedPersistedMs) { mutableIntStateOf(sanitizedPersistedMs) }
    var draftMs by remember { mutableStateOf<Int?>(null) }
    val shownMs = draftMs ?: lastCommittedMs
    val previousShown = remember { FadeDurationIntRef(shownMs) }
    val counterDirection = remember(shownMs) {
        val dir = shownMs.compareTo(previousShown.value)
        previousShown.value = shownMs
        dir
    }

    fun commitDuration(targetMs: Int) {
        val snapped = PlaybackSettings.sanitizePlayPauseFadeDurationMs(targetMs)
        draftMs = null
        if (snapped != lastCommittedMs || snapped != sanitizedPersistedMs) {
            lastCommittedMs = snapped
            DebugEventRecorder.log("SETTINGS", "PlayPauseFadeDurationMs -> $snapped")
            onSetPlayPauseFadeDurationMs(snapped)
        }
    }

    fun resetDuration() {
        draftMs = null
        if (lastCommittedMs != defaultMs || sanitizedPersistedMs != defaultMs) {
            lastCommittedMs = defaultMs
            DebugEventRecorder.log("SETTINGS", "PlayPauseFadeDurationMs -> reset($defaultMs)")
            onResetPlayPauseFadeDurationMs()
        }
    }

    WeiloMochiListSection(
        header = stringResource(R.string.settings_play_pause_fade_section_header),
        footer = stringResource(R.string.settings_play_pause_fade_section_footer),
        modifier = modifier,
    ) {
        SettingsToggleRow(
            title = stringResource(R.string.settings_play_pause_fade_toggle_title),
            subtitle = stringResource(R.string.settings_play_pause_fade_toggle_subtitle),
            checked = playPauseFadeEnabled,
            testTag = "settings_play_pause_fade_enabled_switch",
            automationTargetId = TARGET_PLAY_PAUSE_FADE_ENABLED,
            onCheckedChange = { enabled ->
                DebugEventRecorder.log("SETTINGS", "PlayPauseFadeEnabled -> $enabled")
                onSetPlayPauseFadeEnabled(enabled)
            },
        )

        if (playPauseFadeEnabled) {
            val durationTitle = stringResource(R.string.settings_play_pause_fade_duration_title)
            val resetLabel = stringResource(R.string.settings_play_pause_fade_reset)
            val formattedMs = stringResource(R.string.settings_play_pause_fade_duration_ms, shownMs)
            val isResetEnabled = shownMs != defaultMs
            val sliderRange = minMs.toFloat()..maxMs.toFloat()
            val sliderSteps = ((maxMs - minMs) / stepMs) - 1

            WeiloMochiListSliderRow(
                value = shownMs.toFloat(),
                onValueChange = { raw ->
                    draftMs = PlaybackSettings.sanitizePlayPauseFadeDurationMs(raw.roundToInt())
                },
                valueRange = sliderRange,
                steps = sliderSteps,
                title = durationTitle,
                origin = defaultMs.toFloat(),
                detents = listOf(defaultMs.toFloat()),
                onValueChangeFinished = { draftMs?.let(::commitDuration) },
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 8.dp),
                headerTrailing = {
                    WeiloMochiButton(
                        onClick = ::resetDuration,
                        enabled = isResetEnabled,
                        style = MochiButtonStyle.Text,
                        minHeight = 34.dp,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        yieldToScroll = true,
                        modifier = Modifier
                            .automationTarget(
                                id = TARGET_PLAY_PAUSE_FADE_RESET,
                                type = AutomationTargetType.BUTTON,
                                label = resetLabel,
                                enabled = isResetEnabled,
                                value = defaultMs.toString(),
                                onClick = ::resetDuration,
                            )
                            .testTag("settings_play_pause_fade_reset"),
                    ) {
                        Text(
                            text = resetLabel,
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                            color = if (isResetEnabled) colors.brandText else colors.labelTertiary,
                        )
                    }
                    MochiCounterText(
                        text = formattedMs,
                        direction = counterDirection,
                        modifier = Modifier.testTag("settings_play_pause_fade_duration_value"),
                        color = colors.brandText,
                        style = AmTheme.typography.subhead.tabularNumbers,
                    )
                },
                sliderModifier = Modifier
                    .automationTarget(
                        id = TARGET_PLAY_PAUSE_FADE_DURATION_MS,
                        type = AutomationTargetType.SLIDER,
                        label = durationTitle,
                        enabled = true,
                        value = shownMs.toString(),
                        onSetSlider = { raw -> commitDuration(resolveAutomationFadeDurationMs(raw)) },
                    )
                    .testTag("settings_play_pause_fade_duration_slider")
                    .semantics {
                        contentDescription = durationTitle
                        stateDescription = formattedMs
                    },
            )
        }
    }
}

private class FadeDurationIntRef(var value: Int)
