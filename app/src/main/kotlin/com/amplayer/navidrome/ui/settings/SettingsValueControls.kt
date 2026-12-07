package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSlider
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import kotlin.math.roundToInt
import ui.feice.mochi.basic.MochiButtonStyle

/** Keep a previously saved non-preset visible without normalizing it on screen entry. */
internal fun <T> includingCurrent(presets: List<T>, current: T): List<T> =
    if (current in presets) presets else presets + listOf(current)

internal fun snapSetting(value: Float, range: ClosedFloatingPointRange<Float>, step: Float): Float {
    val ticks = ((value.coerceIn(range) - range.start) / step).roundToInt()
    return (range.start + ticks * step).coerceIn(range)
}

@Composable
internal fun <T> SettingsChoices(
    options: List<T>,
    current: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    tag: ((T) -> String)? = null,
    enabled: Boolean = true,
) {
    WeiloMochiChipGroup(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        wrap = true,
        contentPadding = PaddingValues(0.dp),
        spacing = 6.dp,
    ) {
        options.forEach { option ->
            val selected = option == current
            WeiloMochiChip(
                label = label(option),
                selected = selected,
                enabled = enabled,
                onClick = { if (!selected) onSelect(option) },
                modifier = Modifier
                    .then(tag?.let { Modifier.testTag(it(option)) } ?: Modifier)
                    .semantics { role = Role.RadioButton },
            )
        }
    }
}

@Composable
internal fun SettingsSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    format: (Float) -> String,
    onCommit: (Float) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    default: Float? = null,
    origin: Float? = null,
    detents: List<Float> = emptyList(),
) {
    var lastSelection by remember(value) { mutableStateOf(value.coerceIn(range)) }
    var draft by remember { mutableStateOf<Float?>(null) }
    val shown = draft ?: lastSelection
    fun finish(selection: Float) {
        draft = null
        if (selection != lastSelection) {
            lastSelection = selection
            onCommit(selection)
        }
    }
    val colors = AmTheme.colors
    Column(modifier = modifier) {
        Row(modifier = Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, modifier = Modifier.weight(1f), style = AmTheme.typography.body, color = colors.labelPrimary)
            if (default != null && shown != default) {
                WeiloMochiButton(
                    onClick = { finish(default) },
                    style = MochiButtonStyle.Text,
                    minHeight = 34.dp,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    yieldToScroll = true,
                    modifier = Modifier.testTag("${tag}_reset"),
                ) {
                    Text(
                        text = "重置",
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                        color = colors.brandText,
                    )
                }
            }
            Text(format(shown), modifier = Modifier.testTag("${tag}_value"), style = AmTheme.typography.subhead.tabularNumbers, color = colors.brandText)
        }
        WeiloMochiSlider(
            value = shown,
            valueRange = range,
            steps = ((range.endInclusive - range.start) / step).roundToInt() - 1,
            origin = origin,
            detents = detents,
            onValueChange = { draft = snapSetting(it, range, step) },
            onValueChangeFinished = { draft?.let(::finish) },
            modifier = Modifier.fillMaxWidth().testTag("${tag}_slider").semantics {
                contentDescription = title
                stateDescription = format(shown)
            },
        )
    }
}
