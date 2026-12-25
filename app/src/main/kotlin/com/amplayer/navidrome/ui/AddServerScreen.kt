package com.amplayer.navidrome.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.server.LegacyArchitectureUpgradeNoticeCard
import com.amplayer.navidrome.ui.server.displayName
import com.amplayer.navidrome.ui.server.rememberLegacyMigrationUiBridge
import com.amplayer.navidrome.ui.server.shouldShowLegacyUpgradeNotice
import com.amplayer.navidrome.ui.settings.SettingsSubPageFloatingHeader
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.computeSettingsSubPageTopClearance
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListSectionHeader
import ui.feice.mochi.shape.MochiRoundedRectangle

/**
 * Local-First Add Source screen (`server == null`) and read-only Legacy Server migration/removal
 * screen (`server != null`). Native Subsonic server creation has been retired in favor of
 * multi-instance music source plugins.
 */
@Composable
internal fun AddServerScreen(
    formState: ServerFormUiState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    server: ServerConfig? = null,
    onDelete: () -> Unit = {},
    onRequestServerRemoval: ((ServerId) -> Unit)? = null,
    onAddLocalFolder: () -> Unit = {},
    onImportPluginFile: () -> Unit = {},
    onImportPluginUrl: () -> Unit = {},
    multiInstancePackages: ImmutableList<InstalledPluginPackage> = persistentListOf(),
    onAddPluginInstance: (InstalledPluginPackage) -> Unit = {},
) {
    val colors = AmTheme.colors
    val backdrop = rememberLiquidBackdrop()
    val topBarBackdrop = rememberLiquidBackdrop()
    val dialogBackdropTracker = rememberModalBackdropDemandTracker()
    val isNavTransitioning = LocalIsNavTransitioning.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topContentClearance = computeSettingsSubPageTopClearance(statusBarTop)
    val scrollState = rememberScrollState()
    val migrationBridge = rememberLegacyMigrationUiBridge()
    val pendingLegacyCount by migrationBridge.pendingLegacyCount.collectAsStateWithLifecycle()
    val showLegacyNotice = shouldShowLegacyUpgradeNotice(server?.isSubsonic == true, pendingLegacyCount)
    val busy = formState.isSubmitting
    var pendingServerRemoval by rememberSaveable { mutableStateOf(false) }

    RegisterAutomationScrollContainer("servers.add.scroll", scrollState = scrollState)

    CompositionLocalProvider(
        LocalLiquidBackdrop provides backdrop,
        LocalModalBackdropDemandTracker provides dialogBackdropTracker,
    ) {
        ProvideWeiloMochiBackdrop(backdrop) {
            ServerConfirmationHost(
                modifier = modifier.fillMaxSize(),
                confirmation = if (pendingServerRemoval && server != null) {
                    ServerConfirmation.deleteLibrary(server.name)
                } else {
                    null
                },
                backdrop = backdrop,
                isSubmitting = busy,
                onDismiss = { pendingServerRemoval = false },
                onConfirm = {
                    pendingServerRemoval = false
                    onDelete()
                },
            ) { confirmationVisible ->
                val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .liquidGlassSource(backdrop, enabled = confirmationVisible || dialogBackdropTracker.isActive)
                        .background(colors.bgGroupedPrimary)
                        .testTag("add_server_screen")
                        .automationTarget("servers.add.screen"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .liquidGlassSource(
                                backdrop = topBarBackdrop,
                                enabled = true,
                                freezeRecording = {
                                    isNavTransitioning || confirmationVisible || dialogBackdropTracker.isActive
                                },
                                maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                            )
                            .verticalScroll(scrollState)
                            .testTag("add_server_form_scroll")
                            .padding(
                                start = SettingsSubPageMetrics.HorizontalPadding,
                                end = SettingsSubPageMetrics.HorizontalPadding,
                                top = topContentClearance,
                                bottom = navBottom + SettingsSubPageMetrics.BottomClearanceExtra,
                            ),
                        verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
                    ) {
                        if (showLegacyNotice) {
                            LegacyArchitectureUpgradeNoticeCard(
                                bridge = migrationBridge,
                                activeServerIsLegacy = server?.isSubsonic == true,
                                onExportBackup = onBack,
                            )
                        }

                        if (server == null) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                MochiListSectionHeader(
                                    text = stringResource(R.string.server_local_first_add_header),
                                    color = colors.labelSecondary,
                                )
                                WeiloMochiListCard(animateHeight = false) {
                                    OnboardingActionRow(
                                        title = stringResource(R.string.server_settings_add_source_local),
                                        subtitle = stringResource(R.string.server_onboarding_local_music_subtitle),
                                        enabled = !busy,
                                        onClick = onAddLocalFolder,
                                        modifier = Modifier
                                            .testTag("add_server_local_folder_row")
                                            .automationTarget("servers.add.local_folder", enabled = !busy, onClick = onAddLocalFolder),
                                    )
                                    multiInstancePackages.forEach { pkg ->
                                        OnboardingActionRow(
                                            title = stringResource(R.string.plugin_multi_instance_add_for_package, pkg.name),
                                            subtitle = pkg.description?.takeIf { it.isNotBlank() }
                                                ?: stringResource(R.string.plugin_multi_instance_dialog_message),
                                            enabled = !busy,
                                            onClick = { onAddPluginInstance(pkg) },
                                            modifier = Modifier
                                                .testTag("add_server_plugin_instance_${pkg.packageId}")
                                                .automationTarget(
                                                    id = "servers.add.plugin_instance",
                                                    entryId = pkg.packageId,
                                                    enabled = !busy,
                                                    onClick = { onAddPluginInstance(pkg) },
                                                ),
                                        )
                                    }
                                    OnboardingActionRow(
                                        title = stringResource(R.string.plugin_add_from_file),
                                        subtitle = stringResource(R.string.server_onboarding_plugin_file_subtitle),
                                        enabled = !busy,
                                        onClick = onImportPluginFile,
                                        modifier = Modifier
                                            .testTag("add_server_import_plugin_file_row")
                                            .automationTarget("servers.add.import_plugin_file", enabled = !busy, onClick = onImportPluginFile),
                                    )
                                    OnboardingActionRow(
                                        title = stringResource(R.string.plugin_add_from_url),
                                        subtitle = stringResource(R.string.server_onboarding_plugin_url_subtitle),
                                        enabled = !busy,
                                        onClick = onImportPluginUrl,
                                        modifier = Modifier
                                            .testTag("add_server_import_plugin_url_row")
                                            .automationTarget("servers.add.import_plugin_url", enabled = !busy, onClick = onImportPluginUrl),
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.server_local_first_add_subtitle),
                                    style = AmTheme.typography.caption1,
                                    color = colors.labelSecondary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                                )
                            }
                        } else {
                            ServerFormCard {
                                Text(
                                    text = stringResource(R.string.server_legacy_readonly_title),
                                    style = AmTheme.typography.headline,
                                    color = colors.labelPrimary,
                                )
                                Text(
                                    text = stringResource(R.string.server_legacy_readonly_body),
                                    style = AmTheme.typography.subhead,
                                    color = colors.labelSecondary,
                                )
                                WeiloMochiListRow(
                                    title = stringResource(R.string.server_settings_name),
                                    value = server.displayName(),
                                )
                                if (server.primaryUrl.isNotBlank()) {
                                    WeiloMochiListRow(
                                        title = stringResource(R.string.server_settings_primary),
                                        value = server.primaryUrl,
                                    )
                                }
                                if (server.username.isNotBlank()) {
                                    WeiloMochiListRow(
                                        title = stringResource(R.string.server_settings_username),
                                        value = server.username,
                                    )
                                }
                            }

                            val dangerShape = remember { MochiRoundedRectangle(26.dp) }
                            WeiloMochiListCard(
                                showDividers = false,
                                animateHeight = false,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(0.75.dp, colors.destructive.copy(alpha = 0.28f), dangerShape),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.server_settings_danger_zone_title),
                                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.destructive,
                                    )
                                    Text(
                                        text = stringResource(R.string.server_settings_danger_zone_desc),
                                        style = AmTheme.typography.caption1,
                                        color = colors.labelSecondary,
                                    )
                                    WeiloMochiButton(
                                        onClick = {
                                            if (onRequestServerRemoval != null) {
                                                onRequestServerRemoval(server.id)
                                            } else {
                                                pendingServerRemoval = true
                                            }
                                        },
                                        enabled = !busy,
                                        style = MochiButtonStyle.Text,
                                        destructive = true,
                                        yieldToScroll = true,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("server_edit_delete_button")
                                            .automationTarget("servers.legacy.delete", enabled = !busy),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.server_settings_remove_server),
                                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (!busy) colors.destructive else colors.destructive.copy(alpha = 0.45f),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    SettingsSubPageFloatingHeader(
                        title = stringResource(if (server == null) R.string.server_settings_add else R.string.server_settings_edit),
                        onBack = onBack,
                        backTestTag = "add_server_back_button",
                        backEnabled = !busy,
                        topBarBackdrop = topBarBackdrop,
                        canSampleBackdrop = { !isNavTransitioning && !confirmationVisible && !dialogBackdropTracker.isActive },
                    )
                }
            }
        }
    }
}
