package com.amplayer.navidrome.ui.local

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogTextField
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.local.LocalScannerConfig
import com.amplayer.navidrome.ui.settings.SettingsChoices
import com.amplayer.navidrome.ui.settings.includingCurrent
import com.amplayer.navidrome.ui.SettingsChip
import com.amplayer.navidrome.ui.SettingsNavigationRow
import com.amplayer.navidrome.ui.SettingsToggleRow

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

    WeiloMochiListSection(
        header = "本地扫描规则",
        animateHeight = false,
        modifier = Modifier.testTag("local_scanner_settings"),
    ) {
        if (config == null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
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
            }
        } else {
            ScannerRuleControls(config, state, stateHolder)
            if (state.isSaving || state.saveError != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ScannerCaption(
                        if (state.isSaving) "保存中…" else state.saveError.orEmpty(),
                    )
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
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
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
        }
    }

    val dismissReset: () -> Unit = { if (!state.isSaving) resetOpen = false }
    WeiloMochiDialog(
        visible = resetOpen && config != null,
        onDismissRequest = dismissReset,
        title = "恢复默认扫描规则？",
        message = state.saveError ?: "自定义分隔符、不拆分名单、标签编码和扫描选项将恢复默认。",
        dismissOnOutsideTap = !state.isSaving,
        dismissOnBack = !state.isSaving,
        actions = listOf(
            weiloDialogAction(
                label = "取消",
                role = MochiDialogActionRole.Cancel,
                enabled = !state.isSaving,
                onClick = dismissReset,
            ),
            weiloDialogAction(
                label = if (state.isSaving) "保存中…" else "恢复默认",
                role = MochiDialogActionRole.Destructive,
                enabled = !state.isSaving,
                dismissOnClick = false,
                onClick = { stateHolder.reset { resetOpen = false } },
            ),
        ),
    )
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
    var lastEditor by remember { mutableStateOf<Pair<LocalScannerRuleList, String?>?>(null) }
    var encodingPickerOpen by rememberSaveable { mutableStateOf(false) }

    fun openEditor(rule: LocalScannerRuleList, value: String?) {
        stateHolder.dismissSaveError()
        original = value
        editor = rule
    }

    if (editor != null) {
        lastEditor = editor!! to original
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LocalScannerRuleList.entries.forEach { rule ->
            RuleChips(
                rule = rule,
                values = rule.valuesOf(config),
                enabled = enabled,
                onAdd = { openEditor(rule, null) },
                onEdit = { openEditor(rule, it) },
            )
        }
    }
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
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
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
    }
    SettingsToggleRow(
        title = ".m3u 总是使用 UTF-8",
        checked = config.m3uAlwaysUtf8,
        testTag = "local_scanner_m3u_utf8",
        enabled = enabled,
        onCheckedChange = { checked -> stateHolder.updateConfig { it.copy(m3uAlwaysUtf8 = checked) } },
    )
    SettingsToggleRow(
        title = "解析 CUE 文件",
        checked = config.parseCue,
        testTag = "local_scanner_parse_cue",
        enabled = enabled,
        onCheckedChange = { checked -> stateHolder.updateConfig { it.copy(parseCue = checked) } },
    )

    lastEditor?.let { (rule, value) ->
        key(rule, value) {
            EditRuleDialog(
                visible = editor != null,
                rule = rule,
                original = value,
                config = config,
                state = state,
                onDismiss = { if (!state.isSaving) editor = null },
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
    visible: Boolean,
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
    val canSave = !saving && valid && input.trim() != original
    val saveLabel = if (saving) "保存中…" else if (original == null) "添加" else "保存"
    val actions = if (onRemove != null) {
        listOf(
            weiloDialogAction(
                label = saveLabel,
                role = MochiDialogActionRole.Primary,
                enabled = canSave,
                dismissOnClick = false,
                onClick = { onSave(input) },
            ),
            weiloDialogAction(
                label = "移除条目",
                role = MochiDialogActionRole.Destructive,
                enabled = !saving,
                dismissOnClick = false,
                onClick = onRemove,
            ),
            weiloDialogAction(
                label = "取消",
                role = MochiDialogActionRole.Cancel,
                enabled = !saving,
                onClick = onDismiss,
            ),
        )
    } else {
        listOf(
            weiloDialogAction(
                label = "取消",
                role = MochiDialogActionRole.Cancel,
                enabled = !saving,
                onClick = onDismiss,
            ),
            weiloDialogAction(
                label = saveLabel,
                role = MochiDialogActionRole.Primary,
                enabled = canSave,
                dismissOnClick = false,
                onClick = { onSave(input) },
            ),
        )
    }
    WeiloMochiDialog(
        visible = visible,
        onDismissRequest = { if (!saving) onDismiss() },
        title = "${if (original == null) "添加" else "编辑"}${rule.title}",
        dismissOnOutsideTap = !saving,
        dismissOnBack = !saving,
        actions = actions,
    ) {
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
    }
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
