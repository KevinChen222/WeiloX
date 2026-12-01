package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import kotlinx.coroutines.delay
import java.util.Locale

internal val audioCachePresets = listOf(256, 512, 1024, 2048)
internal val imageCachePresets = listOf(128, 256, 512, 1024)

internal fun quotaLabel(mb: Int): String = when {
    mb == 0 -> "关闭"
    mb % 1024 == 0 -> "${mb / 1024} GB"
    else -> "$mb MB"
}

internal fun cacheUsageLabel(bytes: Long): String = when {
    bytes <= 0 -> "0 B"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

@Composable
internal fun SettingsCacheQuotaBlock(
    title: String,
    usedBytes: Long,
    selectedQuotaMb: Int,
    presets: List<Int>,
    blockTestTag: String,
    clearTestTag: String,
    onSelectQuotaMb: (Int) -> Unit,
    onClear: () -> Unit,
    onRefresh: () -> Unit,
) {
    val colors = AmTheme.colors
    var checking by rememberSaveable { mutableStateOf(false) }
    val refresh by rememberUpdatedState(onRefresh)
    val measured by rememberUpdatedState(usedBytes)
    // The player queues cache eviction. Recheck briefly after a request and report measured usage.
    LaunchedEffect(checking) {
        if (checking) {
            for (delayMs in listOf(300L, 800L, 1600L)) {
                delay(delayMs)
                refresh()
                if (measured == 0L) break
            }
            checking = false
        }
    }
    Column(Modifier.fillMaxWidth().testTag(blockTestTag).padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = AmTheme.typography.body, color = colors.labelPrimary)
                val status = if (checking) "已请求清理，正在更新用量" else "已用 ${cacheUsageLabel(usedBytes)}"
                Text(status, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = AmTheme.typography.caption1, color = colors.labelSecondary)
            }
            TextButton(
                enabled = usedBytes > 0 && !checking,
                modifier = Modifier.testTag(clearTestTag),
                onClick = {
                    if (!checking) {
                        checking = true
                        onClear()
                    }
                },
            ) { Text("清理", color = if (usedBytes > 0 && !checking) colors.brandPrimary else colors.labelTertiary) }
        }
        SettingsChoices(includingCurrent(presets, selectedQuotaMb), selectedQuotaMb, ::quotaLabel, onSelectQuotaMb,
            tag = { "${blockTestTag}_$it" })
    }
}
