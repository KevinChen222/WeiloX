package com.amplayer.navidrome.ui.server

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.local.LocalScanMode
import com.amplayer.navidrome.ui.ServerFormCard
import com.amplayer.navidrome.ui.ServerFormError
import com.amplayer.navidrome.ui.rememberTopChromeBackdropMaxRecordHeightPxProvider
import com.amplayer.navidrome.ui.local.ConfirmedLocalFolderRemoval
import com.amplayer.navidrome.ui.local.LocalFolderManagerCard
import com.amplayer.navidrome.ui.local.LocalScannerSettingsSection
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.settings.SettingsSubPageFloatingHeader
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.computeSettingsSubPageTopClearance
import com.kyant.capsule.ContinuousCapsule
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiRoundedRectangle

/**
 * Consolidated detail screen for an on-device local music source:
 * - Hosts all root folders (enable/disable, append, re-authorize unavailable folder, remove),
 *   scan status, rescan entry, scanner rules (when active), and bottom danger zone.
 */
@Composable
internal fun LocalSourceDetailScreen(
    server: ServerConfig,
    isActive: Boolean,
    folders: ImmutableList<LocalFolderStats>,
    isScanning: Boolean,
    isSubmitting: Boolean,
    errorMessage: String?,
    confirmedLocalFolderRemoval: ConfirmedLocalFolderRemoval?,
    onBack: () -> Unit,
    onSelectAsActive: () -> Unit,
    onAddFolder: (folderUri: String) -> Unit,
    onToggleFolderEnabled: (folderUri: String, enabled: Boolean) -> Unit,
    onRemoveFolder: (folderUri: String) -> Unit,
    onRescan: (LocalScanMode) -> Unit,
    onRequestResetAllFolders: () -> Unit,
    onRequestRemoveSource: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val topBarBackdrop = rememberLiquidBackdrop()
    val dialogBackdrop = rememberLiquidBackdrop()
    val dialogBackdropTracker = rememberModalBackdropDemandTracker()
    val isNavTransitioning = LocalIsNavTransitioning.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topContentClearance = computeSettingsSubPageTopClearance(statusBarTop)
    val mergedFolders = remember(server.primaryUrl, folders) {
        LocalFolderManifestCodec.mergeWithStats(
            rawPrimaryUrl = server.primaryUrl,
            scannedStats = folders,
        ).toImmutableList()
    }
    val hasEnabledFolders = remember(server.primaryUrl) {
        LocalFolderManifestCodec.enabledFolders(server.primaryUrl).isNotEmpty()
    }

    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
    val scrollState = rememberScrollState()
    RegisterAutomationScrollContainer("servers.local.detail.scroll", scrollState = scrollState)

    Box(
        modifier = modifier
            .fillMaxSize()
            .liquidGlassSource(
                backdrop = dialogBackdrop,
                enabled = dialogBackdropTracker.isActive,
            )
            .background(colors.bgGroupedPrimary)
            .testTag("local_source_detail_screen")
            .automationTarget("servers.local.detail.screen"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = topBarBackdrop,
                    enabled = true,
                    freezeRecording = { isNavTransitioning || dialogBackdropTracker.isActive },
                    maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                )
                .verticalScroll(scrollState)
                .padding(
                    start = SettingsSubPageMetrics.HorizontalPadding,
                    end = SettingsSubPageMetrics.HorizontalPadding,
                    top = topContentClearance,
                    bottom = navBottom + SettingsSubPageMetrics.BottomClearanceExtra,
                ),
            verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
        ) {
            // Summary & Switch card
            ServerFormCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(
                                healthToneColor(resolveServerHealthTone(server, null)),
                                CircleShape,
                            ),
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = server.displayName(),
                            style = AmTheme.typography.title3,
                            color = colors.labelPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.server_settings_local_description),
                            style = AmTheme.typography.caption1,
                            color = colors.labelSecondary,
                        )
                    }
                    if (isActive) {
                        Text(
                            text = stringResource(R.string.server_settings_active),
                            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.brandText,
                            modifier = Modifier
                                .clip(ContinuousCapsule)
                                .background(colors.brandContainer, ContinuousCapsule)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                if (!isActive) {
                    WeiloMochiButton(
                        onClick = onSelectAsActive,
                        enabled = !isSubmitting,
                        style = MochiButtonStyle.Filled,
                        yieldToScroll = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("local_source_switch_active_button")
                            .automationTarget("servers.local.detail.activate", enabled = !isSubmitting, onClick = onSelectAsActive),
                    ) {
                        Text(
                            text = stringResource(R.string.server_settings_local_switch_action),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = if (!isSubmitting) colors.onBrandPrimary else colors.onBrandPrimary.copy(alpha = 0.65f),
                        )
                    }
                }
            }

            // Unified folder list, status, append/re-authorize/toggle/remove & rescan
            LocalFolderManagerCard(
                folders = mergedFolders,
                isScanning = isScanning,
                onAddFolder = onAddFolder,
                onToggleFolderEnabled = onToggleFolderEnabled,
                onRemoveFolder = onRemoveFolder,
                onRescan = { onRescan(LocalScanMode.INCREMENTAL) },
                onFullRescan = { onRescan(LocalScanMode.FULL) },
                confirmedRemoval = confirmedLocalFolderRemoval,
            )

            // Scanner rules available cleanly when viewing the active local source
            if (isActive) {
                CompositionLocalProvider(
                    LocalLiquidBackdrop provides dialogBackdrop,
                    LocalModalBackdropDemandTracker provides dialogBackdropTracker,
                ) {
                    ProvideWeiloMochiBackdrop(dialogBackdrop) {
                        LocalScannerSettingsSection(
                            canRescan = hasEnabledFolders && !isScanning,
                            onRescan = { onRescan(LocalScanMode.INCREMENTAL) },
                            onFullRescan = { onRescan(LocalScanMode.FULL) },
                        )
                    }
                }
            }

            errorMessage?.let { ServerFormError(it) }

            // Bottom Safe Danger Zone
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WeiloMochiButton(
                            onClick = onRequestResetAllFolders,
                            enabled = !isSubmitting,
                            style = MochiButtonStyle.Tonal,
                            yieldToScroll = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("local_source_reset_button")
                                .automationTarget("servers.local.detail.reset", enabled = !isSubmitting, onClick = onRequestResetAllFolders),
                        ) {
                            Text(
                                text = stringResource(R.string.server_settings_local_reset),
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                                color = if (!isSubmitting) colors.labelPrimary else colors.labelTertiary,
                            )
                        }
                        WeiloMochiButton(
                            onClick = onRequestRemoveSource,
                            enabled = !isSubmitting,
                            style = MochiButtonStyle.Text,
                            destructive = true,
                            yieldToScroll = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("server_edit_delete_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.server_settings_remove_local_source),
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                color = if (!isSubmitting) colors.destructive else colors.labelTertiary,
                            )
                        }
                    }
                }
            }
        }

        SettingsSubPageFloatingHeader(
            title = stringResource(R.string.server_settings_local_edit),
            onBack = onBack,
            backTestTag = "local_source_back_button",
            backEnabled = !isSubmitting,
            topBarBackdrop = topBarBackdrop,
            canSampleBackdrop = { !isNavTransitioning && !dialogBackdropTracker.isActive },
        )
    }
}
