package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogScrollContent
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.settings.SettingsSubPageFloatingHeader
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.computeSettingsSubPageTopClearance
import com.mikepenz.aboutlibraries.entity.Library
import com.mikepenz.aboutlibraries.ui.compose.android.produceLibraries
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import com.amplayer.navidrome.automation.ui.AutomationLicenseEntry
import com.amplayer.navidrome.automation.ui.LocalUiAutomationRegistry
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import ui.feice.mochi.list.LocalMochiListItemSpacing
import ui.feice.mochi.list.mochiListSection
import ui.feice.mochi.list.rows

internal fun formatOpenSourceLibraryAuthorLine(
    developerNames: List<String>,
    organizationName: String?,
): String? {
    val cleanedDevs = developerNames.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.distinct()
    if (cleanedDevs.isNotEmpty()) return cleanedDevs.joinToString(", ")
    return organizationName?.trim()?.takeIf(String::isNotEmpty)
}

internal fun formatOpenSourceLibraryLicenseNames(
    licenseNames: List<String>,
): List<String> = licenseNames
    .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
    .distinct()

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OpenSourceLicensesScreen(
    onBack: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val libraries by produceLibraries(R.raw.aboutlibraries)
    val topBarBackdrop = rememberLiquidBackdrop()
    val dialogBackdrop = rememberLiquidBackdrop()
    val dialogBackdropTracker = rememberModalBackdropDemandTracker()
    val isNavTransitioning = LocalIsNavTransitioning.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topContentClearance = computeSettingsSubPageTopClearance(statusBarTop)
    val listColors = weiloMochiListColors()
    var selectedLibrary by remember { mutableStateOf<Library?>(null) }
    var lastSelectedLibrary by remember { mutableStateOf<Library?>(null) }
    if (selectedLibrary != null) {
        lastSelectedLibrary = selectedLibrary
    }

    BackHandler(enabled = selectedLibrary == null, onBack = onBack)
    RegisterAutomationScrollContainer(containerId = "settings.licenses", listState = listState)
    val automationRegistry = LocalUiAutomationRegistry.current
    val loadedLibraries = libraries?.libraries
    androidx.compose.runtime.LaunchedEffect(automationRegistry, loadedLibraries) {
        automationRegistry?.openSourceLicenseItems = loadedLibraries.orEmpty().map { lib ->
            AutomationLicenseEntry(
                id = lib.uniqueId,
                name = lib.name,
                version = lib.artifactVersion?.trim()?.takeIf(String::isNotEmpty),
                licenses = formatOpenSourceLibraryLicenseNames(lib.licenses.map { it.name }),
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .liquidGlassSource(
                backdrop = dialogBackdrop,
                enabled = dialogBackdropTracker.isActive,
            )
            .background(colors.bgGroupedPrimary)
            .automationTarget("settings.licenses", AutomationTargetType.DIALOG, interactive = false)
            .testTag("open_source_licenses_screen"),
    ) {
        val componentsHeader = loadedLibraries
            ?.takeIf { it.isNotEmpty() }
            ?.let { stringResource(R.string.licenses_components_header, it.size) }
        val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
        CompositionLocalProvider(LocalMochiListItemSpacing provides SettingsSubPageMetrics.SectionSpacing) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .liquidGlassSource(
                        backdrop = topBarBackdrop,
                        enabled = true,
                        freezeRecording = {
                            isNavTransitioning || selectedLibrary != null || dialogBackdropTracker.isActive
                        },
                        maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                    )
                    .testTag("about_libraries_list"),
                contentPadding = PaddingValues(
                    start = SettingsSubPageMetrics.HorizontalPadding,
                    end = SettingsSubPageMetrics.HorizontalPadding,
                    top = topContentClearance,
                    bottom = navBottom + SettingsSubPageMetrics.BottomClearanceExtra,
                ),
                verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
            ) {
                item(key = "project_license_banner") {
                    WeiloMochiListCard(
                        showDividers = false,
                        animateHeight = false,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = AmTheme.typography.headline,
                                    color = colors.labelPrimary,
                                )
                                Text(
                                    text = "GPL-3.0-or-later",
                                    style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.brandText,
                                    modifier = Modifier
                                        .clip(AmHardwareShapes.Capsule)
                                        .background(colors.brandContainer, AmHardwareShapes.Capsule)
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                            Text(
                                text = stringResource(R.string.licenses_intro_notice),
                                style = AmTheme.typography.subhead,
                                color = colors.labelSecondary,
                            )
                        }
                    }
                }

                if (loadedLibraries == null) {
                    item(key = "licenses_loading") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WeiloMochiActivityIndicator(size = 18.dp, color = colors.brandPrimary)
                            Text(
                                text = stringResource(R.string.licenses_loading),
                                style = AmTheme.typography.subhead,
                                color = colors.labelSecondary,
                            )
                        }
                    }
                } else if (loadedLibraries.isNotEmpty()) {
                    mochiListSection(
                        key = "third_party_licenses_section",
                        header = componentsHeader,
                        colors = listColors,
                    ) {
                        rows(
                            items = loadedLibraries,
                            key = { "${it.uniqueId}:${it.artifactVersion.orEmpty()}" },
                            contentType = { "open_source_library_row" },
                        ) { library ->
                            OpenSourceLibraryRow(
                                library = library,
                                onClick = { selectedLibrary = library },
                            )
                        }
                    }
                }
            }
        }

        SettingsSubPageFloatingHeader(
            title = stringResource(R.string.licenses_title),
            onBack = onBack,
            backTestTag = "licenses_back",
            topBarBackdrop = topBarBackdrop,
            canSampleBackdrop = {
                !isNavTransitioning && selectedLibrary == null && !dialogBackdropTracker.isActive
            },
        )
    }

    val shownLibrary = selectedLibrary ?: lastSelectedLibrary
    if (selectedLibrary != null) {
        RegisterAutomationOverlay(
            overlayId = "settings.licenses.dialog",
            occludedTargetPrefix = "*",
            onBack = { selectedLibrary = null },
            allowedTargetPrefixes = listOf("settings.licenses.dialog"),
        )
    }
    val closeLicenseLabel = stringResource(R.string.licenses_close)
    CompositionLocalProvider(
        LocalLiquidBackdrop provides dialogBackdrop,
        LocalModalBackdropDemandTracker provides dialogBackdropTracker,
    ) {
        ProvideWeiloMochiBackdrop(dialogBackdrop) {
            WeiloMochiDialog(
                visible = selectedLibrary != null,
                onDismissRequest = { selectedLibrary = null },
                title = shownLibrary?.name.orEmpty(),
                modifier = Modifier
                    .testTag("license_detail_dialog")
                    .automationTarget(
                        id = "settings.licenses.dialog",
                        type = AutomationTargetType.DIALOG,
                        label = shownLibrary?.name,
                        interactive = false,
                    )
                    .automationTarget(
                        id = "settings.licenses.dialog.close",
                        type = AutomationTargetType.BUTTON,
                        label = closeLicenseLabel,
                        onClick = { selectedLibrary = null },
                    ),
                actions = listOf(
                    weiloDialogAction(
                        label = closeLicenseLabel,
                        role = MochiDialogActionRole.Cancel,
                        onClick = { selectedLibrary = null },
                    ),
                ),
            ) {
                if (shownLibrary != null) {
                    OpenSourceLibraryDialogContent(library = shownLibrary)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpenSourceLibraryRow(
    library: Library,
    onClick: () -> Unit,
) {
    val colors = AmTheme.colors
    val authorLine = remember(library.developers, library.organization) {
        formatOpenSourceLibraryAuthorLine(
            developerNames = library.developers.mapNotNull { it.name },
            organizationName = library.organization?.name,
        )
    }
    val licenseNames = remember(library.licenses) {
        formatOpenSourceLibraryLicenseNames(library.licenses.map { it.name })
    }
    val versionText = library.artifactVersion?.trim()?.takeIf(String::isNotEmpty)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .automationTarget(
                id = "settings.licenses.item",
                type = AutomationTargetType.BUTTON,
                label = library.name,
                dataId = library.uniqueId,
                entryId = library.uniqueId,
                onClick = onClick,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = library.name,
                    style = AmTheme.typography.headline,
                    color = colors.labelPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (versionText != null) {
                    Text(
                        text = versionText,
                        style = AmTheme.typography.caption1.tabularNumbers,
                        color = colors.labelTertiary,
                        maxLines = 1,
                    )
                }
            }

            if (authorLine != null) {
                Text(
                    text = authorLine,
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (licenseNames.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    licenseNames.forEach { licenseName ->
                        Text(
                            text = licenseName,
                            style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.Medium),
                            color = colors.brandText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(AmHardwareShapes.Capsule)
                                .background(colors.brandContainer, AmHardwareShapes.Capsule)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }

        WeiloMochiIcon(
            spec = WeiloMochiIcons.ChevronForward,
            tint = colors.labelTertiary,
            size = 15.dp,
        )
    }
}

@Composable
private fun OpenSourceLibraryDialogContent(library: Library) {
    val colors = AmTheme.colors
    val authorLine = remember(library.developers, library.organization) {
        formatOpenSourceLibraryAuthorLine(
            developerNames = library.developers.mapNotNull { it.name },
            organizationName = library.organization?.name,
        )
    }
    WeiloMochiDialogScrollContent(maxHeight = 360.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val metaLine = listOfNotNull(
                library.artifactVersion?.trim()?.takeIf(String::isNotEmpty)?.let { "v$it" },
                authorLine,
            ).joinToString(" · ")
            if (metaLine.isNotEmpty()) {
                Text(
                    text = metaLine,
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                )
            }
            library.description?.trim()?.takeIf(String::isNotEmpty)?.let { desc ->
                Text(
                    text = desc,
                    style = AmTheme.typography.subhead,
                    color = colors.labelPrimary,
                )
            }
            library.website?.trim()?.takeIf(String::isNotEmpty)?.let { site ->
                Text(
                    text = site,
                    style = AmTheme.typography.caption1.copy(fontFamily = FontFamily.Monospace),
                    color = colors.brandText,
                )
            }
            library.licenses.forEach { license ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = license.name,
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.labelPrimary,
                    )
                    val licenseBody = license.licenseContent?.trim()?.takeIf(String::isNotEmpty)
                        ?: license.url?.trim()?.takeIf(String::isNotEmpty)
                    if (licenseBody != null) {
                        Text(
                            text = licenseBody,
                            style = AmTheme.typography.caption1,
                            color = colors.labelSecondary,
                        )
                    }
                }
            }
        }
    }
}
