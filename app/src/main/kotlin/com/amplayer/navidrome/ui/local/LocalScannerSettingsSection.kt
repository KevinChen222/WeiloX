package com.amplayer.navidrome.ui.local

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogTextField
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.local.LocalScannerConfig
import com.amplayer.navidrome.ui.SettingsChip
import com.amplayer.navidrome.ui.SettingsNavigationRow
import com.amplayer.navidrome.ui.SettingsToggleRow
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import com.amplayer.navidrome.ui.settings.SettingsChoices
import com.amplayer.navidrome.ui.settings.includingCurrent
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text

private val TagEncodingKeys = listOf(
    "AUTO",
    "UTF-8",
    "GB18030",
    "Shift_JIS",
    "Big5",
    "windows-1251",
    "windows-1252",
)

private fun tagEncodingLabel(key: String, autoLabel: String): String = when (key) {
    "AUTO" -> autoLabel
    "Shift_JIS" -> "Shift-JIS"
    "windows-1251" -> "Windows-1251"
    "windows-1252" -> "Windows-1252"
    else -> key
}

@Composable
internal fun LocalScannerSettingsSection(
    canRescan: Boolean,
    onRescan: () -> Unit,
    onFullRescan: () -> Unit = onRescan,
) {
    val stateHolder: LocalScannerSettingsViewModel = viewModel()
    val state by stateHolder.state.collectAsStateWithLifecycle()
    val config = state.config
    var resetOpen by rememberSaveable { mutableStateOf(false) }

    WeiloMochiListSection(
        header = stringResource(R.string.local_scanner_section_header),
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
                ScannerCaption(state.readError ?: stringResource(R.string.local_scanner_loading))
                if (state.readError != null) {
                    WeiloMochiButton(
                        onClick = stateHolder::loadConfig,
                        style = MochiButtonStyle.Text,
                        minHeight = 36.dp,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        yieldToScroll = true,
                    ) {
                        Text(
                            stringResource(R.string.local_scanner_retry),
                            style = AmTheme.typography.subhead,
                            color = AmTheme.colors.brandText,
                        )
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
                        if (state.isSaving) stringResource(R.string.local_scanner_saving) else state.saveError.orEmpty(),
                    )
                    if (!state.isSaving && state.saveError != null) {
                        WeiloMochiButton(
                            onClick = stateHolder::dismissSaveError,
                            style = MochiButtonStyle.Text,
                            minHeight = 36.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            yieldToScroll = true,
                        ) {
                            Text(
                                stringResource(R.string.local_scanner_keep_saved),
                                style = AmTheme.typography.subhead,
                                color = AmTheme.colors.brandText,
                            )
                        }
                    }
                }
            }
            val rescanEnabled = canRescan && state.canRescan
            val triggerIncremental = { if (canRescan) stateHolder.rescan(onRescan) }
            val triggerFull = { if (canRescan) stateHolder.rescan(onFullRescan) }
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WeiloMochiButton(
                        onClick = triggerIncremental,
                        enabled = rescanEnabled,
                        style = MochiButtonStyle.Tonal,
                        minHeight = 38.dp,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        yieldToScroll = true,
                        modifier = Modifier.weight(1f).testTag("local_scanner_rescan").automationTarget(
                            SettingsAutomationContributor.TARGET_LOCAL_SCANNER_INCREMENTAL_RESCAN,
                            enabled = rescanEnabled,
                            onClick = triggerIncremental,
                        ),
                    ) {
                        Text(
                            stringResource(R.string.local_scanner_incremental_rescan),
                            style = AmTheme.typography.subhead,
                            color = actionColor(rescanEnabled),
                        )
                    }
                    WeiloMochiButton(
                        onClick = triggerFull,
                        enabled = rescanEnabled,
                        style = MochiButtonStyle.Outlined,
                        minHeight = 38.dp,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        yieldToScroll = true,
                        modifier = Modifier.weight(1f).testTag("local_scanner_full_rescan").automationTarget(
                            SettingsAutomationContributor.TARGET_LOCAL_SCANNER_FULL_RESCAN,
                            enabled = rescanEnabled,
                            onClick = triggerFull,
                        ),
                    ) {
                        Text(
                            stringResource(R.string.local_scanner_full_rescan),
                            style = AmTheme.typography.subhead,
                            color = if (rescanEnabled) AmTheme.colors.labelPrimary else AmTheme.colors.labelTertiary,
                        )
                    }
                }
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
                    Text(
                        stringResource(R.string.local_scanner_reset_defaults),
                        style = AmTheme.typography.subhead,
                        color = actionColor(!state.isSaving),
                    )
                }
            }
        }
    }

    val dismissReset: () -> Unit = { if (!state.isSaving) resetOpen = false }
    WeiloMochiDialog(
        visible = resetOpen && config != null,
        onDismissRequest = dismissReset,
        title = stringResource(R.string.local_scanner_reset_dialog_title),
        message = state.saveError ?: stringResource(R.string.local_scanner_reset_dialog_message),
        dismissOnOutsideTap = !state.isSaving,
        dismissOnBack = !state.isSaving,
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.local_scanner_cancel),
                role = MochiDialogActionRole.Cancel,
                enabled = !state.isSaving,
                onClick = dismissReset,
            ),
            weiloDialogAction(
                label = if (state.isSaving) {
                    stringResource(R.string.local_scanner_saving)
                } else {
                    stringResource(R.string.local_scanner_reset_defaults)
                },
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
    val autoEncodingLabel = stringResource(R.string.local_scanner_encoding_auto)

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
        title = stringResource(
            R.string.local_scanner_tag_encoding_title,
            tagEncodingLabel(config.tagEncoding, autoEncodingLabel),
        ),
        titleColor = AmTheme.colors.labelPrimary,
        testTag = "local_scanner_tag_encoding",
        enabled = enabled,
        onClick = {
            stateHolder.dismissSaveError()
            encodingPickerOpen = !encodingPickerOpen
        },
    )
    if (encodingPickerOpen) {
        val selected = TagEncodingKeys.firstOrNull { it.equals(config.tagEncoding, ignoreCase = true) } ?: config.tagEncoding
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            SettingsChoices(
                options = includingCurrent(TagEncodingKeys, selected),
                current = selected,
                label = { tagEncodingLabel(it, autoEncodingLabel) },
                enabled = enabled,
                onSelect = { encoding ->
                    stateHolder.updateConfig(onSaved = { encodingPickerOpen = false }) { it.copy(tagEncoding = encoding) }
                },
            )
        }
    }
    SettingsToggleRow(
        title = stringResource(R.string.local_scanner_m3u_utf8_title),
        checked = config.m3uAlwaysUtf8,
        testTag = "local_scanner_m3u_utf8",
        enabled = enabled,
        onCheckedChange = { checked -> stateHolder.updateConfig { it.copy(m3uAlwaysUtf8 = checked) } },
    )
    SettingsToggleRow(
        title = stringResource(R.string.local_scanner_parse_cue_title),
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
    val ruleTitle = stringResource(rule.titleRes)
    val addRuleCd = stringResource(R.string.local_scanner_add_rule_cd, ruleTitle)
    Text(ruleTitle, style = AmTheme.typography.subhead, color = AmTheme.colors.labelPrimary)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        values.forEach { value ->
            val editRuleCd = stringResource(R.string.local_scanner_edit_rule_cd, ruleTitle, value)
            SettingsChip(
                label = value,
                selected = false,
                enabled = enabled,
                onClick = { onEdit(value) },
                modifier = Modifier.semantics { contentDescription = editRuleCd },
            )
        }
        SettingsChip(
            label = stringResource(R.string.local_scanner_add_chip),
            selected = true,
            enabled = enabled,
            onClick = onAdd,
            modifier = Modifier
                .testTag("local_scanner_add_${rule.name}")
                .semantics { contentDescription = addRuleCd },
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
    val ruleTitle = stringResource(rule.titleRes)
    var input by rememberSaveable { mutableStateOf(original.orEmpty()) }
    val valid = rule.canEdit(config, original, input)
    val saving = state.isSaving
    val canSave = !saving && valid && input.trim() != original
    val saveLabel = when {
        saving -> stringResource(R.string.local_scanner_saving)
        original == null -> stringResource(R.string.local_scanner_add_action)
        else -> stringResource(R.string.local_scanner_save_action)
    }
    val cancelLabel = stringResource(R.string.local_scanner_cancel)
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
                label = stringResource(R.string.local_scanner_remove_entry),
                role = MochiDialogActionRole.Destructive,
                enabled = !saving,
                dismissOnClick = false,
                onClick = onRemove,
            ),
            weiloDialogAction(
                label = cancelLabel,
                role = MochiDialogActionRole.Cancel,
                enabled = !saving,
                onClick = onDismiss,
            ),
        )
    } else {
        listOf(
            weiloDialogAction(
                label = cancelLabel,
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
    val dialogTitle = if (original == null) {
        stringResource(R.string.local_scanner_dialog_add_title, ruleTitle)
    } else {
        stringResource(R.string.local_scanner_dialog_edit_title, ruleTitle)
    }
    WeiloMochiDialog(
        visible = visible,
        onDismissRequest = { if (!saving) onDismiss() },
        title = dialogTitle,
        dismissOnOutsideTap = !saving,
        dismissOnBack = !saving,
        actions = actions,
    ) {
        val fieldLabel = if (rule == LocalScannerRuleList.UNSPLIT_ARTISTS) {
            stringResource(R.string.local_scanner_field_unsplit_artist)
        } else {
            stringResource(R.string.local_scanner_field_delimiter)
        }
        val invalidError = stringResource(R.string.local_scanner_field_invalid)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            WeiloMochiDialogTextField(
                value = input,
                onValueChange = { input = it },
                enabled = !saving,
                singleLine = true,
                label = fieldLabel,
                placeholder = fieldLabel,
                error = if (input.isNotEmpty() && !valid) invalidError else null,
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

@get:StringRes
private val LocalScannerRuleList.titleRes: Int
    get() = when (this) {
        LocalScannerRuleList.ARTISTS -> R.string.local_scanner_rule_artists
        LocalScannerRuleList.COMPOSERS -> R.string.local_scanner_rule_composers
        LocalScannerRuleList.GENRES -> R.string.local_scanner_rule_genres
        LocalScannerRuleList.UNSPLIT_ARTISTS -> R.string.local_scanner_rule_unsplit_artists
    }
