package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import kotlin.math.roundToInt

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
    val colors = AmTheme.colors
    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { option ->
            val selected = option == current
            Box(
                modifier = Modifier.then(tag?.let { Modifier.testTag(it(option)) } ?: Modifier)
                    .heightIn(min = 48.dp)
                    .selectable(selected, enabled = enabled, role = Role.RadioButton) { if (!selected) onSelect(option) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label(option),
                    style = AmTheme.typography.subhead,
                    color = if (selected) Color.White else colors.labelPrimary,
                    modifier = Modifier.clip(AmShapes.Pill)
                        .background(if (selected) colors.brandPrimary else colors.surfaceElevated)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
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
    default: Float? = null,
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
    Column {
        Row(modifier = Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, modifier = Modifier.weight(1f), style = AmTheme.typography.body, color = colors.labelPrimary)
            if (default != null && shown != default) {
                TextButton(onClick = { finish(default) }, modifier = Modifier.testTag("${tag}_reset")) {
                    Text("重置", color = colors.brandPrimary)
                }
            }
            Text(format(shown), modifier = Modifier.testTag("${tag}_value"), style = AmTheme.typography.subhead.tabularNumbers, color = colors.brandPrimary)
        }
        Slider(
            value = shown,
            valueRange = range,
            steps = ((range.endInclusive - range.start) / step).roundToInt() - 1,
            onValueChange = { draft = snapSetting(it, range, step) },
            onValueChangeFinished = { draft?.let(::finish) },
            colors = SliderDefaults.colors(thumbColor = colors.brandPrimary, activeTrackColor = colors.brandPrimary),
            modifier = Modifier.fillMaxWidth().testTag("${tag}_slider").semantics {
                contentDescription = title
                stateDescription = format(shown)
            },
        )
    }
}
