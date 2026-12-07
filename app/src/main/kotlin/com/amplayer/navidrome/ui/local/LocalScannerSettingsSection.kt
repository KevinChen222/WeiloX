package com.amplayer.navidrome.ui.local

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.core.designsystem.components.AmCard
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogTextField
import ui.feice.mochi.basic.MochiButtonStyle
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.local.LocalScannerConfig
import com.amplayer.navidrome.ui.settings.SettingsChoices
import com.amplayer.navidrome.ui.settings.includingCurrent
import com.amplayer.navidrome.ui.SettingsChip
import com.amplayer.navidrome.ui.SettingsNavigationRow
import com.amplayer.navidrome.ui.SettingsSectionHeader
import com.amplayer.navidrome.ui.SettingsToggleRow
import com.kyant.capsule.ContinuousRoundedRectangle

private val TagEncodings = linkedMapOf(
    "AUTO" to "自动识别",
    "UTF-8" to "UTF-8",
    "GB18030" to "GB18030",
    "Shift_JIS" to "Shift-JIS",
    "Big5" to "Big5",
    "windows-1251" to "Windows-1251",
    "windows-1252" to "Windows-1252",
)

@Composable
internal fun LocalScannerSettingsSection(
    canRescan: Boolean,
    onRescan: () -> Unit,
) {
    val stateHolder: LocalScannerSettingsViewModel = viewModel()
    val state by stateHolder.state.collectAsStateWithLifecycle()
    val config = state.config
    var resetOpen by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSectionHeader("本地扫描规则")
        AmCard(
            shape = ContinuousRoundedRectangle(18.dp),
            modifier = Modifier.fillMaxWidth().testTag("local_scanner_settings"),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (config == null) {
                    ScannerCaption(state.readError ?: "正在读取扫描规则…")
                    if (state.readError != null) {
                        WeiloMochiButton(
                            onClick = stateHolder::loadConfig,
                            style = MochiButtonStyle.Text,
                            minHeight = 36.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            yieldToScroll = true,
                        ) {
                            Text("重试", style = AmTheme.typography.subhead, color = AmTheme.colors.brandText)
                        }
                    }
                } else {
                    ScannerRuleControls(config, state, stateHolder)
                    if (state.isSaving || state.saveError != null) {
                        AmHairlineDivider()
                        ScannerCaption(
                            if (state.isSaving) "保存中…" else state.saveError.orEmpty(),
                        )
                    }
                    if (!state.isSaving && state.saveError != null) {
                        WeiloMochiButton(
                            onClick = stateHolder::dismissSaveError,
                            style = MochiButtonStyle.Text,
                            minHeight = 36.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            yieldToScroll = true,
                        ) {
                            Text("继续使用已保存的规则", style = AmTheme.typography.subhead, color = AmTheme.colors.brandText)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        WeiloMochiButton(
                            onClick = {
                                stateHolder.dismissSaveError()
                                resetOpen = true
                            },
                            enabled = !state.isSaving,
                            style = MochiButtonStyle.Text,
                            minHeight = 36.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            yieldToScroll = true,
                            modifier = Modifier.testTag("local_scanner_reset"),
                        ) {
                            Text("恢复默认", style = AmTheme.typography.subhead, color = actionColor(!state.isSaving))
                        }
                        val rescanEnabled = canRescan && state.canRescan
                        WeiloMochiButton(
                            onClick = { if (canRescan) stateHolder.rescan(onRescan) },
                            enabled = rescanEnabled,
                            style = MochiButtonStyle.Text,
                            minHeight = 36.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            yieldToScroll = true,
                            modifier = Modifier.testTag("local_scanner_rescan"),
                        ) {
                            Text("立即增量重扫", style = AmTheme.typography.subhead, color = actionColor(rescanEnabled))
                        }
                    }
                    if (resetOpen) {
                        val dismiss: () -> Unit = { if (!state.isSaving) resetOpen = false }
                        AlertDialog(
                            onDismissRequest = dismiss,
                            title = { Text("恢复默认扫描规则？") },
                            text = {
                                Text(state.saveError ?: "自定义分隔符、不拆分名单、标签编码和扫描选项将恢复默认。")
                            },
                            confirmButton = {
                                WeiloMochiButton(
                                    enabled = !state.isSaving,
                                    style = MochiButtonStyle.Text,
                                    destructive = true,
                                    minHeight = 40.dp,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                    yieldToScroll = true,
                                    onClick = { stateHolder.reset { resetOpen = false } },
                                ) {
                                    Text(
                                        text = if (state.isSaving) "保存中…" else "恢复默认",
                                        style = AmTheme.typography.subhead,
                                        color = if (!state.isSaving) AmTheme.colors.destructive else AmTheme.colors.labelTertiary,
                                    )
                                }
                            },
                            dismissButton = {
                                WeiloMochiButton(
                                    enabled = !state.isSaving,
                                    style = MochiButtonStyle.Text,
                                    minHeight = 40.dp,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                    yieldToScroll = true,
                                    onClick = dismiss,
                                ) {
                                    Text("取消", style = AmTheme.typography.subhead, color = actionColor(!state.isSaving))
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ScannerRuleControls(
    config: LocalScannerConfig,
    state: LocalScannerSettingsState,
    stateHolder: LocalScannerSettingsViewModel,
) {
    val enabled = !state.isSaving
    var editor by rememberSaveable { mutableStateOf<LocalScannerRuleList?>(null) }
    var original by rememberSaveable { mutableStateOf<String?>(null) }
    var encodingPickerOpen by rememberSaveable { mutableStateOf(false) }

    fun openEditor(rule: LocalScannerRuleList, value: String?) {
        stateHolder.dismissSaveError()
        original = value
        editor = rule
    }

    LocalScannerRuleList.entries.forEach { rule ->
        RuleChips(
            rule = rule,
            values = rule.valuesOf(config),
            enabled = enabled,
            onAdd = { openEditor(rule, null) },
            onEdit = { openEditor(rule, it) },
        )
    }
    AmHairlineDivider()
    SettingsNavigationRow(
        title = "标签编码 · ${TagEncodings[config.tagEncoding] ?: config.tagEncoding}",
        titleColor = AmTheme.colors.labelPrimary,
        testTag = "local_scanner_tag_encoding",
        enabled = enabled,
        onClick = {
            stateHolder.dismissSaveError()
            encodingPickerOpen = !encodingPickerOpen
        },
    )
    if (encodingPickerOpen) {
        val selected = TagEncodings.keys.firstOrNull { it.equals(config.tagEncoding, ignoreCase = true) } ?: config.tagEncoding
        SettingsChoices(
            options = includingCurrent(TagEncodings.keys.toList(), selected),
            current = selected,
            label = { TagEncodings[it] ?: it },
            enabled = enabled,
            onSelect = { encoding ->
                stateHolder.updateConfig(onSaved = { encodingPickerOpen = false }) { it.copy(tagEncoding = encoding) }
            },
        )
    }
    AmHairlineDivider()
    SettingsToggleRow(
        title = ".m3u 总是使用 UTF-8",
        checked = config.m3uAlwaysUtf8,
        testTag = "local_scanner_m3u_utf8",
        enabled = enabled,
        onCheckedChange = { checked -> stateHolder.updateConfig { it.copy(m3uAlwaysUtf8 = checked) } },
    )
    AmHairlineDivider()
    SettingsToggleRow(
        title = "解析 CUE 文件",
        checked = config.parseCue,
        testTag = "local_scanner_parse_cue",
        enabled = enabled,
        onCheckedChange = { checked -> stateHolder.updateConfig { it.copy(parseCue = checked) } },
    )

    editor?.let { rule ->
        val value = original
        key(rule, value) {
            EditRuleDialog(
                rule = rule,
                original = value,
                config = config,
                state = state,
                onDismiss = { editor = null },
                onSave = { input ->
                    stateHolder.updateConfig(onSaved = { editor = null }) {
                        require(rule.canEdit(it, value, input))
                        rule.edit(it, value, input)
                    }
                },
                onRemove = value?.let { entry ->
                    { stateHolder.updateConfig(onSaved = { editor = null }) { rule.remove(it, entry) } }
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleChips(
    rule: LocalScannerRuleList,
    values: List<String>,
    enabled: Boolean,
    onAdd: () -> Unit,
    onEdit: (String) -> Unit,
) {
    Text(rule.title, style = AmTheme.typography.subhead, color = AmTheme.colors.labelPrimary)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        values.forEach { value ->
            SettingsChip(
                label = value,
                selected = false,
                enabled = enabled,
                onClick = { onEdit(value) },
                modifier = Modifier.semantics { contentDescription = "编辑${rule.title}：$value" },
            )
        }
        SettingsChip(
            label = "+ 添加",
            selected = true,
            enabled = enabled,
            onClick = onAdd,
            modifier = Modifier
                .testTag("local_scanner_add_${rule.name}")
                .semantics { contentDescription = "添加${rule.title}" },
        )
    }
}

@Composable
private fun EditRuleDialog(
    rule: LocalScannerRuleList,
    original: String?,
    config: LocalScannerConfig,
    state: LocalScannerSettingsState,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onRemove: (() -> Unit)?,
) {
    var input by rememberSaveable { mutableStateOf(original.orEmpty()) }
    val valid = rule.canEdit(config, original, input)
    val saving = state.isSaving
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("${if (original == null) "添加" else "编辑"}${rule.title}") },
        text = {
            val fieldLabel = if (rule == LocalScannerRuleList.UNSPLIT_ARTISTS) "完整艺术家名称" else "分隔符"
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WeiloMochiDialogTextField(
                    value = input,
                    onValueChange = { input = it },
                    enabled = !saving,
                    singleLine = true,
                    label = fieldLabel,
                    placeholder = fieldLabel,
                    error = if (input.isNotEmpty() && !valid) "条目为空、重复或包含无效字符" else null,
                    applyDialogOutset = true,
                    modifier = Modifier.fillMaxWidth().testTag("local_scanner_rule_input"),
                )
                state.saveError?.let { ScannerCaption(it) }
            }
        },
        confirmButton = {
            val canSave = !saving && valid && input.trim() != original
            WeiloMochiButton(
                enabled = canSave,
                style = MochiButtonStyle.Text,
                minHeight = 40.dp,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                yieldToScroll = true,
                onClick = { onSave(input) },
            ) {
                Text(
                    text = if (saving) "保存中…" else if (original == null) "添加" else "保存",
                    style = AmTheme.typography.subhead,
                    color = actionColor(canSave),
                )
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (onRemove != null) {
                    WeiloMochiButton(
                        enabled = !saving,
                        style = MochiButtonStyle.Text,
                        destructive = true,
                        minHeight = 40.dp,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        yieldToScroll = true,
                        onClick = onRemove,
                    ) {
                        Text(
                            text = "移除条目",
                            style = AmTheme.typography.subhead,
                            color = if (!saving) AmTheme.colors.destructive else AmTheme.colors.labelTertiary,
                        )
                    }
                }
                WeiloMochiButton(
                    enabled = !saving,
                    style = MochiButtonStyle.Text,
                    minHeight = 40.dp,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    yieldToScroll = true,
                    onClick = onDismiss,
                ) {
                    Text("取消", style = AmTheme.typography.subhead, color = actionColor(!saving))
                }
            }
        },
    )
}

@Composable
private fun ScannerCaption(text: String) {
    Text(text, style = AmTheme.typography.caption1, color = AmTheme.colors.labelSecondary)
}

@Composable
private fun actionColor(enabled: Boolean) =
    if (enabled) AmTheme.colors.brandText else AmTheme.colors.labelTertiary

private val LocalScannerRuleList.title: String
    get() = when (this) {
        LocalScannerRuleList.ARTISTS -> "艺术家分隔符"
        LocalScannerRuleList.COMPOSERS -> "作曲家分隔符"
        LocalScannerRuleList.GENRES -> "流派分隔符"
        LocalScannerRuleList.UNSPLIT_ARTISTS -> "不拆分艺术家"
    }
