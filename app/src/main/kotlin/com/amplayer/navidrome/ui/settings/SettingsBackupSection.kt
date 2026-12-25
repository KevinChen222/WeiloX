package com.amplayer.navidrome.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.backup.BackupExportCounts
import com.amplayer.navidrome.backup.BackupSectionSelection
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheet
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiBarIconButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiCheckboxDefaults
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.utils.rememberMochiHaptics

/** Register SAF callbacks at screen level so scrolling the entry off-screen cannot unregister them. */
@Composable
internal fun rememberSettingsBackupSection(onboarding: Boolean = false): @Composable () -> Unit {
    val model: BackupViewModel = viewModel(key = if (onboarding) "onboardingBackup" else "settingsBackup")
    val state by model.state.collectAsStateWithLifecycle()
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), model::exportTo)
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::readFrom)
    val launchImport = {
        model.chooseFile { importPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
    }

    BackupExportOptionsSheet(
        selecting = state as? BackupState.SelectingExport,
        onSelectionChange = model::updateExportSelection,
        onConfirmExport = {
            model.confirmExportSelection { suggestedFileName ->
                exportPicker.launch(suggestedFileName)
            }
        },
        onDismiss = model::dismiss,
    )

    BackupRestoreOptionsSheet(
        pending = state as? BackupState.ConfirmImport,
        includeEndpointSummary = true,
        onSelectionChange = model::updateRestoreSelection,
        onConfirm = model::confirmRestore,
        onDismiss = model::dismiss,
    )

    val pendingDowngrade = state as? BackupState.ConfirmV2Downgrade
    var lastDowngrade by remember { mutableStateOf<BackupState.ConfirmV2Downgrade?>(null) }
    if (pendingDowngrade != null) {
        lastDowngrade = pendingDowngrade
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val downgradeExportV5Label = stringResource(R.string.settings_backup_downgrade_export_v5)
    val downgradeExportV2Label = stringResource(R.string.settings_backup_downgrade_export_v2)
    lastDowngrade?.let { downgrade ->
        WeiloMochiDialog(
            visible = pendingDowngrade != null,
            onDismissRequest = model::dismiss,
            title = stringResource(R.string.settings_backup_v2_downgrade_title),
            message = formatV2DowngradeWarningMessage(downgrade.issues, context),
            actions = listOf(
                weiloDialogAction(
                    label = downgradeExportV5Label,
                    role = MochiDialogActionRole.Primary,
                    onClick = {
                        model.confirmV2DowngradeChoice(exportAsFull = true) { fileName ->
                            exportPicker.launch(fileName)
                        }
                    },
                ),
                weiloDialogAction(
                    label = downgradeExportV2Label,
                    role = MochiDialogActionRole.Default,
                    onClick = {
                        model.confirmV2DowngradeChoice(exportAsFull = false) { fileName ->
                            exportPicker.launch(fileName)
                        }
                    },
                ),
                weiloDialogAction(
                    label = stringResource(R.string.backup_export_sheet_cancel),
                    role = MochiDialogActionRole.Cancel,
                ),
            ),
        )
    }

    return {
        if (onboarding) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                WeiloMochiListCard(
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    WeiloMochiListButton(
                        text = stringResource(R.string.settings_backup_import_title),
                        onClick = launchImport,
                        modifier = Modifier.testTag("onboarding_backup_import"),
                    )
                }
                BackupStatus(state)
            }
        } else {
            val exportV2Label = stringResource(R.string.settings_backup_menu_export_v2)
            val moreIcon = WeiloMochiIcons.ellipsisHorizontal()
            val legacyMenuActions = remember(exportV2Label) {
                persistentListOf(
                    AmContextMenuAction(
                        id = "export_v2",
                        label = exportV2Label,
                        groupId = 0,
                        testTag = "settings_backup_export_v2",
                    ),
                )
            }
            WeiloMochiListSection(header = stringResource(R.string.settings_backup_section_header)) {
                val exportTitle = stringResource(R.string.backup_export_sheet_title)
                val importTitle = stringResource(R.string.settings_backup_menu_import)
                WeiloMochiListRow(
                    title = exportTitle,
                    subtitle = stringResource(R.string.settings_backup_export_subtitle),
                    chevron = true,
                    enabled = state.canChooseFile,
                    modifier = Modifier
                        .automationTarget("settings.backup.export", AutomationTargetType.BUTTON, label = exportTitle, enabled = state.canChooseFile, onClick = model::openExportOptions)
                        .testTag("settings_backup_export"),
                    onClick = model::openExportOptions,
                )
                WeiloMochiListRow(
                    title = importTitle,
                    subtitle = stringResource(R.string.settings_backup_import_subtitle),
                    chevron = true,
                    enabled = state.canChooseFile,
                    modifier = Modifier
                        .automationTarget("settings.backup.import", AutomationTargetType.BUTTON, label = importTitle, enabled = state.canChooseFile, onClick = launchImport)
                        .testTag("settings_backup_import"),
                    onClick = launchImport,
                )
                SettingsLiquidActionMenuRow(
                    title = stringResource(R.string.settings_backup_more_options_title),
                    currentValue = if (state is BackupState.Working) {
                        stringResource(R.string.settings_backup_working)
                    } else {
                        stringResource(R.string.settings_backup_compat_export)
                    },
                    trailingIcon = moreIcon,
                    actions = legacyMenuActions,
                    onAction = { action ->
                        if (action.id == "export_v2") {
                            model.requestV2Export { fileName ->
                                exportPicker.launch(fileName)
                            }
                        }
                    },
                    triggerTestTag = "settings_backup_legacy_menu",
                    anchorId = "settings_backup_legacy_actions",
                    enabled = state.canChooseFile,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                if (state is BackupState.Working || state is BackupState.Notice) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        BackupStatus(state)
                    }
                }
            }
        }
    }
}

@Composable
internal fun rememberBackupImportTrigger(
    key: String = "serverManagerBackup",
    includeEndpointSummary: Boolean = false,
): Pair<() -> Unit, @Composable () -> Unit> {
    val model: BackupViewModel = viewModel(key = key)
    val state by model.state.collectAsStateWithLifecycle()
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::readFrom)
    val launchImport = {
        model.chooseFile { importPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
    }

    BackupRestoreOptionsSheet(
        pending = state as? BackupState.ConfirmImport,
        includeEndpointSummary = includeEndpointSummary,
        onSelectionChange = model::updateRestoreSelection,
        onConfirm = model::confirmRestore,
        onDismiss = model::dismiss,
    )

    val statusContent: @Composable () -> Unit = {
        if (state is BackupState.Working || state is BackupState.Notice) {
            BackupStatusBanner(state = state, onDismiss = model::dismiss)
        }
    }
    return launchImport to statusContent
}

@Composable
internal fun BackupExportOptionsSheet(
    selecting: BackupState.SelectingExport?,
    onSelectionChange: (BackupSectionSelection) -> Unit,
    onConfirmExport: () -> Unit,
    onDismiss: () -> Unit,
) {
    var lastSelecting by remember { mutableStateOf<BackupState.SelectingExport?>(null) }
    if (selecting != null) {
        lastSelecting = selecting
    }
    val active = selecting ?: lastSelecting ?: return
    val counts = active.counts
    val selection = active.selection
    val colors = AmTheme.colors

    val summaryLine = formatBackupExportSummaryLine(counts = counts, selection = selection)
    val serverCountLabel = if (counts.totalRemoteEndpointCount > counts.remoteServerCount) {
        stringResource(
            R.string.backup_section_count_servers_endpoints,
            counts.remoteServerCount,
            counts.totalRemoteEndpointCount,
        )
    } else {
        stringResource(R.string.backup_section_count_servers, counts.remoteServerCount)
    }
    val localFolderCountLabel = pluralStringResource(
        R.plurals.backup_section_count_local_folders_plural,
        counts.localFolderCount,
        counts.localFolderCount,
    )
    val pluginCountLabel = if (counts.localOnlyPluginCount > 0) {
        stringResource(R.string.backup_section_count_plugins_with_scripts, counts.pluginCount, counts.localOnlyPluginCount)
    } else {
        stringResource(R.string.backup_section_count_plugins, counts.pluginCount)
    }
    val listeningCountLabel = stringResource(R.string.backup_section_count_listening, counts.listeningEventCount)
    val scrollState = rememberScrollState()
    if (selecting != null) {
        RegisterAutomationOverlay("settings.backup.export.sheet", "settings", onDismiss, listOf("settings.backup.export."))
        RegisterAutomationScrollContainer(containerId = "settings.backup.export.sheet", scrollState = scrollState)
    }

    WeiloMochiSheet(
        visible = selecting != null,
        onDismissRequest = onDismiss,
        detents = listOf(MochiSheetDetent.Large),
        initialDetent = MochiSheetDetent.Large,
        title = stringResource(R.string.backup_export_sheet_title),
        navigationIcon = {
            MochiBarIconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .automationTarget("settings.backup.export.close", AutomationTargetType.BUTTON, onClick = onDismiss)
                    .testTag("backup_export_close_btn"),
            ) {
                WeiloMochiIcon(
                    spec = WeiloMochiIcons.Close, size = 18.dp, tint = colors.labelPrimary,
                    contentDescription = stringResource(R.string.backup_export_sheet_cancel),
                )
            }
        },
    ) {
        Column(modifier = Modifier.fillMaxSize().testTag("backup_export_options_sheet")) {
            Column(
                modifier = Modifier.weight(1f).verticalScroll(scrollState)
                    .padding(horizontal = SettingsSubPageMetrics.HorizontalPadding, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.backup_export_sheet_header),
                            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                        )
                        val toggleAllAction = {
                            val next = if (selection.allTopLevelSelected) {
                                BackupSectionSelection.None
                            } else {
                                BackupSectionSelection.All.copy(
                                    includeLocalPluginScripts = selection.includeLocalPluginScripts && counts.hasLocalOnlyPlugins,
                                    includeSelfHostedPluginCredentials = selection.includeSelfHostedPluginCredentials && counts.hasSelfHostedPlugins,
                                )
                            }
                            onSelectionChange(next)
                        }
                        val toggleAllLabel = if (selection.allTopLevelSelected) {
                            stringResource(R.string.backup_export_sheet_clear_all)
                        } else {
                            stringResource(R.string.backup_export_sheet_select_all)
                        }
                        WeiloMochiButton(
                            onClick = toggleAllAction, style = MochiButtonStyle.Tonal, minHeight = 30.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), yieldToScroll = true,
                            modifier = Modifier
                                .automationTarget("settings.backup.export.toggle_all", AutomationTargetType.BUTTON, label = toggleAllLabel, onClick = toggleAllAction)
                                .testTag("backup_export_toggle_all_btn"),
                        ) {
                            Text(text = toggleAllLabel, style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold), color = colors.brandText, maxLines = 1)
                        }
                    }
                    Text(
                        text = summaryLine, style = AmTheme.typography.subhead, color = colors.labelPrimary,
                        modifier = Modifier.padding(horizontal = 4.dp).testTag("backup_export_live_summary"),
                    )
                }

                WeiloMochiListCard(modifier = Modifier.fillMaxWidth()) {
                    BackupChecklistRow(
                        title = stringResource(R.string.backup_section_appearance_title),
                        description = stringResource(R.string.backup_section_appearance_desc),
                        checked = selection.appearanceAndPrefs,
                        onCheckedChange = { onSelectionChange(selection.copy(appearanceAndPrefs = it)) },
                        testTag = "backup_export_section_appearance",
                        automationTargetId = "settings.backup.export.section_appearance",
                    )
                    BackupChecklistRow(
                        title = stringResource(R.string.backup_section_audio_title),
                        description = stringResource(R.string.backup_section_audio_desc),
                        checked = selection.audioAndHiFi,
                        onCheckedChange = { onSelectionChange(selection.copy(audioAndHiFi = it)) },
                        testTag = "backup_export_section_audio",
                        automationTargetId = "settings.backup.export.section_audio",
                    )
                    BackupChecklistRow(
                        title = stringResource(R.string.backup_section_servers_title),
                        description = stringResource(R.string.backup_section_servers_desc),
                        countLabel = serverCountLabel,
                        warningText = stringResource(R.string.backup_section_servers_credential_warning),
                        checked = selection.servers,
                        onCheckedChange = { onSelectionChange(selection.copy(servers = it)) },
                        testTag = "backup_export_section_servers",
                        automationTargetId = "settings.backup.export.section_servers",
                    )
                    BackupChecklistRow(
                        title = stringResource(R.string.backup_section_local_folders_title),
                        description = stringResource(R.string.backup_section_local_folders_desc),
                        countLabel = localFolderCountLabel,
                        checked = selection.localFolders,
                        onCheckedChange = { onSelectionChange(selection.copy(localFolders = it)) },
                        testTag = "backup_export_section_local_folders",
                        automationTargetId = "settings.backup.export.section_local_folders",
                    )
                    BackupChecklistRow(
                        title = stringResource(R.string.backup_section_plugins_title),
                        description = stringResource(R.string.backup_section_plugins_desc),
                        countLabel = pluginCountLabel,
                        checked = selection.plugins,
                        onCheckedChange = { checked ->
                            onSelectionChange(
                                selection.copy(
                                    plugins = checked,
                                    includeLocalPluginScripts = if (checked) selection.includeLocalPluginScripts else false,
                                    includeSelfHostedPluginCredentials = if (checked) selection.includeSelfHostedPluginCredentials else false,
                                ),
                            )
                        },
                        testTag = "backup_export_section_plugins",
                        automationTargetId = "settings.backup.export.section_plugins",
                    )
                    BackupNestedPluginToggleRow(
                        title = stringResource(R.string.backup_section_plugins_include_local_scripts_title),
                        subtitle = if (counts.hasLocalOnlyPlugins) {
                            stringResource(R.string.backup_section_plugins_include_local_scripts_desc)
                        } else {
                            stringResource(R.string.backup_section_plugins_include_local_scripts_none)
                        },
                        checked = selection.effectiveIncludeLocalPluginScripts && counts.hasLocalOnlyPlugins,
                        enabled = selection.plugins && counts.hasLocalOnlyPlugins,
                        testTag = "backup_export_include_local_scripts",
                        automationTargetId = "settings.backup.export.include_local_scripts",
                        onCheckedChange = { onSelectionChange(selection.copy(includeLocalPluginScripts = it)) },
                    )
                    if (counts.hasSelfHostedPlugins) {
                        BackupNestedPluginToggleRow(
                            title = stringResource(R.string.backup_section_plugins_include_self_hosted_credentials_title),
                            subtitle = stringResource(R.string.backup_section_plugins_include_self_hosted_credentials_desc),
                            checked = selection.effectiveIncludeSelfHostedPluginCredentials,
                            enabled = selection.plugins,
                            testTag = "backup_export_include_self_hosted_credentials",
                            automationTargetId = "settings.backup.export.include_self_hosted_credentials",
                            warningText = stringResource(R.string.backup_section_servers_credential_warning),
                            onCheckedChange = { onSelectionChange(selection.copy(includeSelfHostedPluginCredentials = it)) },
                        )
                    }
                    BackupChecklistRow(
                        title = stringResource(R.string.backup_section_listening_title),
                        description = stringResource(R.string.backup_section_listening_desc),
                        countLabel = listeningCountLabel,
                        checked = selection.listeningProfiles,
                        onCheckedChange = { onSelectionChange(selection.copy(listeningProfiles = it)) },
                        testTag = "backup_export_section_listening",
                        automationTargetId = "settings.backup.export.section_listening",
                    )
                }
            }

            AmHairlineDivider()
            Column(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding()
                    .padding(horizontal = SettingsSubPageMetrics.HorizontalPadding, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!selection.hasAnySelected) {
                    Text(
                        text = stringResource(R.string.backup_export_sheet_empty_hint),
                        style = AmTheme.typography.caption1, color = colors.destructive,
                        modifier = Modifier.testTag("backup_export_empty_hint"),
                    )
                }
                val confirmLabel = stringResource(R.string.backup_export_sheet_action)
                WeiloMochiButton(
                    onClick = onConfirmExport, enabled = selection.hasAnySelected,
                    style = MochiButtonStyle.Filled, hapticOnClick = true,
                    modifier = Modifier.fillMaxWidth()
                        .automationTarget("settings.backup.export.confirm", AutomationTargetType.BUTTON, label = confirmLabel, enabled = selection.hasAnySelected, onClick = onConfirmExport)
                        .testTag("backup_export_confirm_button"),
                ) {
                    Text(text = confirmLabel, style = AmTheme.typography.body.copy(fontWeight = FontWeight.SemiBold), maxLines = 1)
                }
            }
        }
    }
}

@Composable
internal fun BackupRestoreOptionsSheet(
    pending: BackupState.ConfirmImport?,
    includeEndpointSummary: Boolean,
    onSelectionChange: (BackupSectionSelection) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    var lastPending by remember { mutableStateOf<BackupState.ConfirmImport?>(null) }
    if (pending != null) {
        lastPending = pending
    }
    val active = pending ?: lastPending ?: return
    val payload = active.payload
    val availability = active.availability
    val available = availability.availableSelection
    val selection = active.selection
    val colors = AmTheme.colors

    val serverCountLabel = if (includeEndpointSummary && availability.totalRemoteEndpointCount > availability.remoteServerCount) {
        stringResource(
            R.string.backup_section_count_servers_endpoints,
            availability.remoteServerCount,
            availability.totalRemoteEndpointCount,
        )
    } else {
        stringResource(R.string.backup_section_count_servers, availability.remoteServerCount)
    }
    val localFolderCountLabel = if (availability.localFolderCount > 0) {
        pluralStringResource(R.plurals.backup_section_count_local_folders_plural, availability.localFolderCount, availability.localFolderCount)
    } else {
        null
    }
    val pluginCountLabel = if (availability.embeddedLocalScriptCount > 0) {
        stringResource(R.string.backup_section_count_plugins_with_scripts, availability.pluginCount, availability.embeddedLocalScriptCount)
    } else {
        stringResource(R.string.backup_section_count_plugins, availability.pluginCount)
    }
    val listeningCountLabel = stringResource(R.string.backup_section_count_listening, availability.listeningEventCount)

    val allAvailableSelected = selection.intersect(available) == available && available.hasAnySelected
    val availableSectionCount = listOf(
        available.appearanceAndPrefs, available.audioAndHiFi, available.servers,
        available.localFolders, available.plugins, available.listeningProfiles,
    ).count { it }
    val restoreScrollState = rememberScrollState()
    if (pending != null) {
        RegisterAutomationOverlay("settings.backup.restore.sheet", "settings", onDismiss, listOf("settings.backup.restore."))
        RegisterAutomationScrollContainer(containerId = "settings.backup.restore.sheet", scrollState = restoreScrollState)
    }

    WeiloMochiSheet(
        visible = pending != null,
        onDismissRequest = onDismiss,
        detents = listOf(MochiSheetDetent.Large),
        initialDetent = MochiSheetDetent.Large,
        title = stringResource(R.string.backup_restore_sheet_title, payload.schemaVersion),
        navigationIcon = {
            MochiBarIconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .automationTarget("settings.backup.restore.close", AutomationTargetType.BUTTON, onClick = onDismiss)
                    .testTag("backup_restore_close_btn"),
            ) {
                WeiloMochiIcon(
                    spec = WeiloMochiIcons.Close, size = 18.dp, tint = colors.labelPrimary,
                    contentDescription = stringResource(R.string.backup_export_sheet_cancel),
                )
            }
        },
    ) {
        Column(modifier = Modifier.fillMaxSize().testTag("backup_restore_options_sheet")) {
            Column(
                modifier = Modifier.weight(1f).verticalScroll(restoreScrollState)
                    .padding(horizontal = SettingsSubPageMetrics.HorizontalPadding, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.backup_restore_sheet_header),
                            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.labelSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                        )
                        if (availableSectionCount > 1) {
                            WeiloMochiButton(
                                onClick = {
                                    onSelectionChange(if (allAvailableSelected) BackupSectionSelection.None else available)
                                },
                                style = MochiButtonStyle.Tonal,
                                minHeight = 30.dp,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                yieldToScroll = true,
                                modifier = Modifier.testTag("backup_restore_toggle_all_btn"),
                            ) {
                                Text(
                                    text = if (allAvailableSelected) {
                                        stringResource(R.string.backup_export_sheet_clear_all)
                                    } else {
                                        stringResource(R.string.backup_export_sheet_select_all)
                                    },
                                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.brandText,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.backup_restore_sheet_subtitle),
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }

                if (payload.schemaVersion == 1) {
                    WeiloMochiTipBanner(
                        title = stringResource(R.string.backup_restore_sheet_v1_note),
                        tone = WeiloTipBannerTone.Info,
                    )
                }

                WeiloMochiListCard(modifier = Modifier.fillMaxWidth()) {
                    if (available.appearanceAndPrefs) {
                        BackupChecklistRow(
                            title = stringResource(R.string.backup_section_appearance_title),
                            description = stringResource(R.string.backup_section_appearance_desc),
                            checked = selection.appearanceAndPrefs,
                            onCheckedChange = { onSelectionChange(selection.copy(appearanceAndPrefs = it)) },
                            testTag = "backup_restore_section_appearance",
                        )
                    }
                    if (available.audioAndHiFi) {
                        BackupChecklistRow(
                            title = stringResource(R.string.backup_section_audio_title),
                            description = stringResource(R.string.backup_section_audio_desc),
                            checked = selection.audioAndHiFi,
                            onCheckedChange = { onSelectionChange(selection.copy(audioAndHiFi = it)) },
                            testTag = "backup_restore_section_audio",
                        )
                    }
                    if (available.servers) {
                        BackupChecklistRow(
                            title = stringResource(R.string.backup_section_servers_title),
                            description = stringResource(R.string.backup_section_servers_desc),
                            countLabel = serverCountLabel,
                            checked = selection.servers,
                            onCheckedChange = { onSelectionChange(selection.copy(servers = it)) },
                            testTag = "backup_restore_section_servers",
                        )
                    }
                    if (available.localFolders) {
                        BackupChecklistRow(
                            title = stringResource(R.string.backup_section_local_folders_title),
                            description = stringResource(R.string.backup_restore_sheet_local_regrant_note),
                            countLabel = localFolderCountLabel,
                            checked = selection.localFolders,
                            onCheckedChange = { onSelectionChange(selection.copy(localFolders = it)) },
                            testTag = "backup_restore_section_local_folders",
                        )
                    }
                    if (available.plugins) {
                        BackupChecklistRow(
                            title = stringResource(R.string.backup_section_plugins_title),
                            description = stringResource(R.string.backup_section_plugins_desc),
                            countLabel = pluginCountLabel,
                            checked = selection.plugins,
                            onCheckedChange = { onSelectionChange(selection.copy(plugins = it)) },
                            testTag = "backup_restore_section_plugins",
                        )
                    }
                    if (available.listeningProfiles) {
                        BackupChecklistRow(
                            title = stringResource(R.string.backup_section_listening_title),
                            description = stringResource(R.string.backup_section_listening_desc),
                            countLabel = listeningCountLabel,
                            checked = selection.listeningProfiles,
                            onCheckedChange = { onSelectionChange(selection.copy(listeningProfiles = it)) },
                            testTag = "backup_restore_section_listening",
                        )
                    }
                }
            }

            AmHairlineDivider()
            Column(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding()
                    .padding(horizontal = SettingsSubPageMetrics.HorizontalPadding, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!selection.hasAnySelected) {
                    Text(
                        text = stringResource(R.string.backup_restore_sheet_empty_hint),
                        style = AmTheme.typography.caption1, color = colors.destructive,
                        modifier = Modifier.testTag("backup_restore_empty_hint"),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    WeiloMochiButton(
                        onClick = onDismiss, style = MochiButtonStyle.Tonal,
                        modifier = Modifier.weight(1f).testTag("backup_restore_cancel_button"),
                    ) {
                        Text(text = stringResource(R.string.backup_export_sheet_cancel), style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium), maxLines = 1)
                    }
                    WeiloMochiButton(
                        onClick = onConfirm, enabled = selection.hasAnySelected,
                        style = MochiButtonStyle.Filled, hapticOnClick = true,
                        modifier = Modifier.weight(1.4f)
                            .automationTarget("settings.backup.restore.confirm", AutomationTargetType.BUTTON, enabled = selection.hasAnySelected, onClick = onConfirm)
                            .testTag("backup_restore_confirm_button"),
                    ) {
                        Text(text = stringResource(R.string.backup_restore_sheet_action), style = AmTheme.typography.body.copy(fontWeight = FontWeight.SemiBold), maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupChecklistRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
    countLabel: String? = null,
    warningText: String? = null,
    enabled: Boolean = true,
    automationTargetId: String? = null,
) {
    val colors = AmTheme.colors
    val haptics = rememberMochiHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val checkboxColors = MochiCheckboxDefaults.colors(
        checked = colors.brandPrimary, checkmark = colors.onBrandPrimary, ring = colors.labelTertiary,
    )
    val autoModifier = if (automationTargetId != null) {
        Modifier.automationTarget(
            id = automationTargetId, type = AutomationTargetType.SWITCH, label = title,
            enabled = enabled, checked = checked, onClick = { onCheckedChange(!checked) },
        )
    } else {
        Modifier
    }

    Row(
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 56.dp).then(autoModifier).testTag(testTag)
            .toggleable(
                value = checked, enabled = enabled, role = Role.Checkbox,
                interactionSource = interactionSource,
                indication = amTrackRowPressIndication(tint = colors.labelPrimary, alpha = 0.08f),
                onValueChange = { next -> haptics.confirm(); onCheckedChange(next) },
            )
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .then(if (enabled) Modifier else Modifier.alpha(MochiDefaults.DisabledAlpha)),
        verticalAlignment = Alignment.Top,
    ) {
        MochiCheckbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = checkboxColors,
            modifier = Modifier.padding(top = 1.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                )
                if (!countLabel.isNullOrBlank()) {
                    Text(
                        text = countLabel,
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                        color = colors.labelSecondary,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = description,
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
            )
            if (!warningText.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp)
                        .testTag("${testTag}_warning"),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.Warning,
                        selected = true,
                        tint = if (checked) colors.destructive else colors.labelSecondary,
                        size = 14.dp,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                    Text(
                        text = warningText,
                        style = AmTheme.typography.caption1.copy(
                            fontWeight = if (checked) FontWeight.Medium else FontWeight.Normal,
                        ),
                        color = if (checked) colors.destructive else colors.labelSecondary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun BackupNestedPluginToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit,
    automationTargetId: String? = null,
    warningText: String? = null,
) {
    val colors = AmTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val targetModifier = if (automationTargetId != null) {
        Modifier.automationTarget(
            id = automationTargetId,
            type = AutomationTargetType.SWITCH,
            label = title,
            enabled = enabled,
            checked = checked,
            onClick = { onCheckedChange(!checked) },
        )
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(targetModifier)
            .testTag(testTag)
            .toggleable(
                value = checked, enabled = enabled, interactionSource = interactionSource,
                indication = null, role = Role.Switch, onValueChange = onCheckedChange,
            )
            .padding(start = 52.dp, end = 16.dp, top = 10.dp, bottom = 12.dp)
            .then(if (enabled) Modifier else Modifier.alpha(MochiDefaults.DisabledAlpha)),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = title, style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium), color = colors.labelPrimary)
            Text(text = subtitle, style = AmTheme.typography.caption1, color = colors.labelSecondary)
            if (!warningText.isNullOrBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp).testTag("${testTag}_warning"),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.Warning, selected = true,
                        tint = if (checked) colors.destructive else colors.labelSecondary,
                        size = 14.dp, modifier = Modifier.padding(top = 1.dp),
                    )
                    Text(
                        text = warningText,
                        style = AmTheme.typography.caption1.copy(fontWeight = if (checked) FontWeight.Medium else FontWeight.Normal),
                        color = if (checked) colors.destructive else colors.labelSecondary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        WeiloMochiSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled, modifier = Modifier.clearAndSetSemantics {})
    }
}

@Composable
private fun formatBackupExportSummaryLine(
    counts: BackupExportCounts,
    selection: BackupSectionSelection,
): String {
    val parts = buildList {
        if (selection.servers && counts.remoteServerCount > 0) {
            add(stringResource(R.string.backup_export_summary_servers, counts.remoteServerCount))
        }
        if (selection.localFolders && counts.localFolderCount > 0) {
            add(pluralStringResource(R.plurals.backup_export_summary_local_folders_plural, counts.localFolderCount, counts.localFolderCount))
        }
        if (selection.plugins && counts.pluginCount > 0) {
            add(stringResource(R.string.backup_export_summary_plugins, counts.pluginCount))
        }
        if (selection.listeningProfiles && counts.listeningEventCount > 0) {
            add(stringResource(R.string.backup_export_summary_listening, counts.listeningEventCount))
        }
    }
    return if (parts.isNotEmpty()) {
        parts.joinToString(" · ")
    } else if (selection.hasAnySelected) {
        stringResource(R.string.backup_export_summary_empty_counts)
    } else {
        stringResource(R.string.backup_export_sheet_empty_hint)
    }
}

@Composable
private fun BackupStatusBanner(
    state: BackupState,
    onDismiss: () -> Unit,
) {
    when (state) {
        is BackupState.Working -> WeiloMochiTipBanner(
            title = state.message,
            tone = WeiloTipBannerTone.Info,
            icon = {
                WeiloMochiActivityIndicator(
                    size = 18.dp,
                    color = AmTheme.colors.brandPrimary,
                )
            },
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        is BackupState.Notice -> WeiloMochiTipBanner(
            title = state.message,
            tone = if (state.isError) WeiloTipBannerTone.Error else WeiloTipBannerTone.Success,
            onDismiss = onDismiss,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        else -> Unit
    }
}

@Composable
private fun BackupStatus(state: BackupState) {
    val status = when (state) {
        is BackupState.Working -> state.message
        is BackupState.Notice -> state.message
        else -> return
    }
    if (state is BackupState.Working) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeiloMochiActivityIndicator(size = 16.dp, color = AmTheme.colors.brandPrimary)
            Text(
                text = status,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = AmTheme.typography.subhead, color = AmTheme.colors.labelPrimary,
            )
        }
    } else {
        Text(
            text = status,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = AmTheme.typography.subhead,
            color = if (state is BackupState.Notice && state.isError) AmTheme.colors.destructive else AmTheme.colors.labelPrimary,
        )
    }
}
