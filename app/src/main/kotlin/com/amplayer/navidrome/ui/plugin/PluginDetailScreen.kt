package com.amplayer.navidrome.ui.plugin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.BuildConfig
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginHostVersionComparator
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginWebAuthSessionMetadata
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.rememberTopChromeBackdropMaxRecordHeightPxProvider
import com.amplayer.navidrome.ui.settings.SettingsSubPageFloatingHeader
import com.amplayer.navidrome.ui.settings.SettingsSubPageMetrics
import com.amplayer.navidrome.ui.settings.computeSettingsSubPageTopClearance
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiTheme

@Stable
internal class PluginDiagnosticActions(
    val logCount: Int = 0,
    val onShareDiagnosticLog: () -> Unit = {},
    val onExportDiagnosticLogToFile: () -> Unit = {},
    val onClearDiagnosticLogs: () -> Unit = {},
)

@Stable
internal class PluginInstanceActions(
    val openVariablesInitially: Boolean = false,
    val onConsumedOpenVariables: () -> Unit = {},
    val onRenameInstance: (newName: String, onDone: () -> Unit, onError: (String) -> Unit) -> Unit = { _, onDone, _ -> onDone() },
    val onDeleteInstance: (() -> Unit)? = null,
    val onUninstallPackage: (() -> Unit)? = null,
)

/**
 * Pure Mochi management screen for a single installed plugin or multi-instance server.
 */
@Composable
internal fun PluginDetailScreen(
    plugin: InstalledPlugin,
    isActive: Boolean,
    availableEnhancers: ImmutableList<InstalledPlugin>,
    isUpdating: Boolean,
    onBack: () -> Unit,
    onSelectAsActive: () -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onAttachEnhancer: (String?) -> Unit,
    onUpdateFromUrl: () -> Unit,
    onUninstall: () -> Unit,
    onStartQrLogin: suspend (pluginId: String) -> Result<PluginQrSession>,
    onPollQrLogin: suspend (pluginId: String, key: String) -> Result<PluginQrPollResult>,
    onSubmitWebAuthCookies: suspend (
        pluginId: String,
        cookiesByDomain: Map<String, Map<String, String>>,
        rawCookieHeader: String?,
        sessionMetadata: PluginWebAuthSessionMetadata?,
    ) -> Result<PluginAuthState>,
    onLoadUserVariables: suspend (pluginId: String) -> Map<String, String>,
    onSaveUserVariables: suspend (pluginId: String, values: Map<String, String>) -> Result<PluginAuthState>,
    onRefreshAuthStatus: suspend (pluginId: String) -> Result<PluginAuthState>,
    onLogout: suspend (pluginId: String) -> Result<PluginAuthState>,
    onAuthChanged: () -> Unit = {},
    diagnosticActions: PluginDiagnosticActions = PluginDiagnosticActions(),
    instanceActions: PluginInstanceActions? = null,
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
    val detailListState = rememberLazyListState()
    var showAuthSheet by rememberSaveable(plugin.pluginId) { mutableStateOf(false) }
    var authInitialTab by remember(plugin.pluginId) { mutableStateOf<PluginAuthTab?>(null) }
    var showEnhancerPicker by rememberSaveable(plugin.pluginId) { mutableStateOf(false) }
    var showUninstallConfirm by rememberSaveable(plugin.pluginId) { mutableStateOf(false) }
    var showDeleteInstanceConfirm by rememberSaveable(plugin.pluginId) { mutableStateOf(false) }
    var showRenameDialog by rememberSaveable(plugin.pluginId) { mutableStateOf(false) }
    var isRenaming by remember(plugin.pluginId) { mutableStateOf(false) }
    var renameError by remember(plugin.pluginId) { mutableStateOf<String?>(null) }

    RegisterAutomationScrollContainer("servers.plugin.detail.list", listState = detailListState)
    LaunchedEffect(plugin.pluginId, instanceActions?.openVariablesInitially) {
        if (instanceActions?.openVariablesInitially == true && plugin.authSpec.hasUserVariables) {
            authInitialTab = PluginAuthTab.VARIABLES
            showAuthSheet = true
            instanceActions.onConsumedOpenVariables()
        }
    }

    val hasActiveOverlay = showAuthSheet ||
        showEnhancerPicker ||
        showUninstallConfirm ||
        showDeleteInstanceConfirm ||
        showRenameDialog ||
        dialogBackdropTracker.isActive
    BackHandler(enabled = !hasActiveOverlay) { onBack() }

    val attachedEnhancer = remember(plugin.attachedEnhancerId, availableEnhancers) {
        availableEnhancers.firstOrNull { it.pluginId == plugin.attachedEnhancerId }
    }
    val isHostCompatible = remember(plugin.minHostVersion) {
        PluginHostVersionComparator.isHostCompatible(
            minHostVersion = plugin.minHostVersion,
            currentHostVersion = BuildConfig.VERSION_NAME,
        )
    }
    val detailContext = androidx.compose.ui.platform.LocalContext.current
    val networkPolicySummary = remember(plugin.networkPolicy, detailContext) {
        formatPluginNetworkPolicySummary(plugin.networkPolicy, detailContext)
    }
    val noneDeclaredText = stringResource(R.string.plugin_import_meta_none)
    val capabilitiesSummary = remember(
        plugin.capabilities,
        plugin.kind,
        plugin.librarySections.size,
        plugin.customSearchTabs.size,
        noneDeclaredText,
        detailContext,
    ) {
        formatPluginCapabilitiesSummary(
            capabilities = plugin.capabilities,
            kind = plugin.kind,
            librarySectionsCount = plugin.librarySections.size,
            customSearchTabsCount = plugin.customSearchTabs.size,
            noneLabel = noneDeclaredText,
            context = detailContext,
        )
    }
    val packageFormatSummary = formatPluginPackageFormatSummary(
        packageFormat = plugin.packageFormat,
        packageFileCount = plugin.packageFileCount,
        zipPackageLabel = if (plugin.packageFileCount <= 1) {
            stringResource(R.string.plugin_format_zip_package_single)
        } else {
            stringResource(R.string.plugin_format_zip_package, plugin.packageFileCount)
        },
        singleJsLabel = stringResource(R.string.plugin_format_single_js),
    )
    val tileShape = remember { MochiRoundedRectangle(7.dp) }
    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()

    Box(
        modifier = modifier
            .fillMaxSize()
            .liquidGlassSource(
                backdrop = dialogBackdrop,
                enabled = dialogBackdropTracker.isActive,
            )
            .background(colors.bgGroupedPrimary)
            .testTag("plugin_detail_screen")
            .automationTarget("servers.plugin.detail.screen"),
    ) {
        LazyColumn(
            state = detailListState,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = topBarBackdrop,
                    enabled = true,
                    freezeRecording = { isNavTransitioning || hasActiveOverlay },
                    maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                )
                .testTag("plugin_detail_list"),
            contentPadding = PaddingValues(
                start = SettingsSubPageMetrics.HorizontalPadding,
                end = SettingsSubPageMetrics.HorizontalPadding,
                top = topContentClearance,
                bottom = navBottom + SettingsSubPageMetrics.BottomClearanceExtra,
            ),
            verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
        ) {
            if (!isHostCompatible && !plugin.minHostVersion.isNullOrBlank()) {
                item(key = "plugin_host_version_warning") {
                    WeiloMochiTipBanner(
                        title = stringResource(
                            R.string.plugin_min_host_version_incompatible,
                            plugin.minHostVersion.orEmpty(),
                            BuildConfig.VERSION_NAME,
                        ),
                        tone = WeiloTipBannerTone.Error,
                        modifier = Modifier.testTag("plugin_detail_min_host_warning"),
                    )
                }
            }

            item(key = "plugin_identity_header") {
                WeiloMochiListCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("plugin_detail_identity_card"),
                    showDividers = false,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PluginIconBadge(
                            iconFilePath = plugin.iconFilePath,
                            size = 48.dp,
                            isEnhancer = plugin.isLxEnhancer,
                            enabled = plugin.enabled,
                            cacheKeyToken = plugin.updatedAtEpochMs.toString(),
                            modifier = Modifier.testTag("plugin_detail_icon"),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = plugin.name,
                                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.labelPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                plugin.version?.takeIf { it.isNotBlank() }?.let { version ->
                                    Text(
                                        text = "v$version",
                                        style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.Medium),
                                        color = colors.labelSecondary,
                                        maxLines = 1,
                                    )
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = packageFormatSummary,
                                    style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.Medium),
                                    color = if (plugin.isZipPackage) colors.brandText else colors.labelSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .testTag("plugin_detail_format_badge")
                                        .clip(AmHardwareShapes.Capsule)
                                        .background(
                                            color = if (plugin.isZipPackage) colors.brandContainer else colors.surfaceElevated,
                                            shape = AmHardwareShapes.Capsule,
                                        )
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                            plugin.description?.takeIf { it.isNotBlank() }?.let { desc ->
                                Text(
                                    text = desc,
                                    style = MochiTheme.textStyles.footnote,
                                    color = colors.labelSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // Switch active source CTA for primary plugins
            if (plugin.isPrimarySource) {
                item(key = "plugin_active_cta") {
                    if (isActive) {
                        WeiloMochiTipBanner(
                            title = stringResource(R.string.plugin_detail_active_now),
                            tone = WeiloTipBannerTone.Success,
                        )
                    } else {
                        WeiloMochiButton(
                            onClick = onSelectAsActive,
                            enabled = plugin.enabled,
                            style = MochiButtonStyle.Filled,
                            hapticOnClick = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("plugin_detail_activate_btn")
                                .automationTarget("servers.plugin.detail.activate", enabled = plugin.enabled, onClick = onSelectAsActive),
                        ) {
                            Text(
                                text = stringResource(R.string.plugin_detail_switch_active),
                                style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                }
            }

            // Account & 3-state Login section
            if (plugin.authSpec.hasAnyAuthMethod || plugin.authSpec.supportsAuthStatus) {
                item(key = "plugin_account_section") {
                    val accountLabel = when {
                        plugin.authState.loggedIn && !plugin.authState.account?.nickname.isNullOrBlank() ->
                            plugin.authState.account!!.nickname!!
                        plugin.authState.loggedIn -> stringResource(R.string.plugin_logged_in_badge)
                        else -> stringResource(R.string.plugin_not_logged_in_badge)
                    }
                    WeiloMochiListSection(
                        header = stringResource(R.string.plugin_detail_account_section),
                        footer = stringResource(R.string.plugin_detail_security_footer),
                    ) {
                        WeiloMochiListRow(
                            title = stringResource(R.string.plugin_detail_login_action),
                            value = accountLabel,
                            chevron = true,
                            leading = {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .background(colors.brandContainer, tileShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WeiloMochiIcon(
                                        spec = WeiloMochiIcons.PersonCircle,
                                        selected = plugin.authState.loggedIn,
                                        tint = colors.brandPrimary,
                                        size = 17.dp,
                                    )
                                }
                            },
                            onClick = {
                                authInitialTab = null
                                showAuthSheet = true
                            },
                            modifier = Modifier
                                .testTag("plugin_detail_open_auth_row")
                                .automationTarget("servers.plugin.detail.auth", onClick = { authInitialTab = null; showAuthSheet = true }),
                        )
                        if (plugin.authSpec.hasUserVariables) {
                            WeiloMochiListRow(
                                title = stringResource(R.string.plugin_detail_configure_action),
                                chevron = true,
                                leading = {
                                    Box(
                                        modifier = Modifier.size(28.dp).background(colors.surfaceElevated, tileShape),
                                        contentAlignment = Alignment.Center,
                                    ) { WeiloMochiIcon(spec = WeiloMochiIcons.Key, tint = colors.labelPrimary, size = 16.dp) }
                                },
                                onClick = {
                                    authInitialTab = PluginAuthTab.VARIABLES
                                    showAuthSheet = true
                                },
                                modifier = Modifier
                                    .testTag("plugin_detail_open_vars_row")
                                    .automationTarget("servers.plugin.detail.variables", onClick = { authInitialTab = PluginAuthTab.VARIABLES; showAuthSheet = true }),
                            )
                        }
                    }
                }
            }

            // Optional LX Music high-quality enhancer attachment (primary plugins only)
            if (plugin.isPrimarySource) {
                item(key = "plugin_enhancer_section") {
                    WeiloMochiListSection(
                        header = stringResource(R.string.plugin_detail_enhancer_section),
                        footer = if (availableEnhancers.isEmpty()) {
                            stringResource(R.string.plugin_detail_enhancer_empty_hint)
                        } else {
                            null
                        },
                    ) {
                        WeiloMochiListRow(
                            title = stringResource(R.string.plugin_detail_enhancer_row),
                            value = attachedEnhancer?.name ?: stringResource(R.string.plugin_detail_enhancer_none),
                            chevron = true,
                            enabled = availableEnhancers.isNotEmpty() || attachedEnhancer != null,
                            leading = {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .background(colors.brandContainer, tileShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    WeiloMochiIcon(
                                        spec = WeiloMochiIcons.Sparkles,
                                        selected = attachedEnhancer != null,
                                        tint = colors.brandPrimary,
                                        size = 16.dp,
                                    )
                                }
                            },
                            onClick = { showEnhancerPicker = true },
                            modifier = Modifier.testTag("plugin_detail_enhancer_row"),
                        )
                    }
                }
            }

            // Lifecycle & Metadata
            item(key = "plugin_lifecycle_section") {
                val unknownText = stringResource(R.string.plugin_import_unknown)
                WeiloMochiListSection(header = stringResource(R.string.plugin_detail_script_section)) {
                    if (plugin.isMultiInstance && instanceActions != null) {
                        WeiloMochiListRow(
                            title = stringResource(R.string.plugin_multi_instance_rename_action),
                            value = plugin.name,
                            chevron = true,
                            onClick = { renameError = null; showRenameDialog = true },
                            modifier = Modifier
                                .testTag("plugin_detail_rename_instance_row")
                                .automationTarget("servers.plugin.detail.rename_instance", onClick = { renameError = null; showRenameDialog = true }),
                        )
                    }
                    val enabledToggleInteraction = remember { MutableInteractionSource() }
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_detail_enabled_title),
                        subtitle = stringResource(R.string.plugin_detail_enabled_subtitle),
                        trailing = {
                            WeiloMochiSwitch(
                                checked = plugin.enabled,
                                onCheckedChange = onSetEnabled,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        },
                        modifier = Modifier
                            .testTag("plugin_detail_enabled_switch")
                            .automationTarget("servers.plugin.detail.enabled", checked = plugin.enabled, onClick = { onSetEnabled(!plugin.enabled) })
                            .toggleable(
                                value = plugin.enabled,
                                interactionSource = enabledToggleInteraction,
                                indication = null,
                                role = Role.Switch,
                                onValueChange = onSetEnabled,
                            ),
                    )
                    if (!plugin.srcUrl.isNullOrBlank()) {
                        val updateSubtitle = if (plugin.hasAvailableUpdate) {
                            stringResource(
                                R.string.plugin_detail_update_available_subtitle,
                                plugin.availableUpdateVersion.orEmpty(),
                            ) + " · " + plugin.srcUrl
                        } else {
                            plugin.srcUrl
                        }
                        WeiloMochiListRow(
                            title = stringResource(R.string.plugin_check_updates_action),
                            subtitle = updateSubtitle,
                            value = if (plugin.hasAvailableUpdate) {
                                stringResource(R.string.plugin_update_available_badge)
                            } else {
                                null
                            },
                            loading = isUpdating,
                            enabled = !isUpdating,
                            chevron = !isUpdating,
                            onClick = onUpdateFromUrl,
                            modifier = Modifier.testTag("plugin_detail_update_row"),
                        )
                    } else {
                        WeiloMochiListRow(
                            title = stringResource(R.string.plugin_check_updates_action),
                            subtitle = stringResource(R.string.plugin_import_meta_none),
                            enabled = false,
                            modifier = Modifier.testTag("plugin_detail_update_row"),
                        )
                    }
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_import_meta_format),
                        value = packageFormatSummary,
                        modifier = Modifier.testTag("plugin_detail_format_row"),
                    )
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_import_meta_author),
                        value = plugin.author?.takeIf { it.isNotBlank() } ?: unknownText,
                    )
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_import_meta_version),
                        value = plugin.version?.takeIf { it.isNotBlank() } ?: unknownText,
                    )
                    if (!plugin.minHostVersion.isNullOrBlank()) {
                        WeiloMochiListRow(
                            title = stringResource(R.string.plugin_import_meta_min_host_version),
                            value = "v${plugin.minHostVersion}",
                            modifier = Modifier.testTag("plugin_detail_min_host_row"),
                        )
                    }
                    PluginDetailMultilineInfoRow(
                        title = stringResource(R.string.plugin_import_meta_capabilities),
                        subtitle = capabilitiesSummary,
                        modifier = Modifier.testTag("plugin_detail_capabilities_row"),
                    )
                    PluginDetailMultilineInfoRow(
                        title = stringResource(R.string.plugin_import_meta_network_policy),
                        subtitle = networkPolicySummary,
                        modifier = Modifier.testTag("plugin_detail_network_policy_row"),
                    )
                    if (plugin.declaredDomains.isNotEmpty()) {
                        val normalizedDomains = remember(plugin.declaredDomains) {
                            normalizeDeclaredPluginDomains(plugin.declaredDomains).joinToString(", ")
                        }
                        if (normalizedDomains.isNotEmpty()) {
                            PluginDetailMultilineInfoRow(
                                title = stringResource(R.string.plugin_import_meta_domains),
                                subtitle = normalizedDomains,
                            )
                        }
                    }
                    formatPluginRequestPolicySummary(plugin.requestPolicy, detailContext)?.let { policySummary ->
                        WeiloMochiListRow(
                            title = stringResource(R.string.plugin_import_meta_request_policy),
                            value = policySummary,
                        )
                    }
                }
            }

            // Diagnostic Logs section
            val diagnosticLogCount = diagnosticActions.logCount
            item(key = "plugin_diagnostics_section") {
                WeiloMochiListSection(
                    header = stringResource(R.string.plugin_diag_section_header),
                    footer = stringResource(R.string.plugin_diag_privacy_footer),
                ) {
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_diag_share_plugin_action),
                        value = stringResource(R.string.plugin_diag_entries_count, diagnosticLogCount),
                        chevron = true,
                        leading = {
                            Box(modifier = Modifier.size(28.dp).background(colors.brandContainer, tileShape), contentAlignment = Alignment.Center) {
                                Image(painter = rememberVectorPainter(AmIcons.Share), contentDescription = null, colorFilter = ColorFilter.tint(colors.brandPrimary), modifier = Modifier.size(16.dp))
                            }
                        },
                        onClick = diagnosticActions.onShareDiagnosticLog,
                        modifier = Modifier.testTag("plugin_detail_share_logs_row").automationTarget("servers.plugin.detail.share_logs", onClick = diagnosticActions.onShareDiagnosticLog),
                    )
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_diag_export_file_action),
                        chevron = true,
                        leading = {
                            Box(modifier = Modifier.size(28.dp).background(colors.surfaceElevated, tileShape), contentAlignment = Alignment.Center) {
                                WeiloMochiIcon(spec = WeiloMochiIcons.DocumentText, tint = colors.labelPrimary, size = 16.dp)
                            }
                        },
                        onClick = diagnosticActions.onExportDiagnosticLogToFile,
                        modifier = Modifier.testTag("plugin_detail_export_logs_row").automationTarget("servers.plugin.detail.export_logs", onClick = diagnosticActions.onExportDiagnosticLogToFile),
                    )
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_diag_clear_plugin_action),
                        enabled = diagnosticLogCount > 0,
                        leading = {
                            Box(modifier = Modifier.size(28.dp).background(colors.surfaceElevated, tileShape), contentAlignment = Alignment.Center) {
                                WeiloMochiIcon(spec = WeiloMochiIcons.Trash, tint = if (diagnosticLogCount > 0) colors.destructive else colors.labelTertiary, size = 16.dp)
                            }
                        },
                        onClick = diagnosticActions.onClearDiagnosticLogs,
                        modifier = Modifier.testTag("plugin_detail_clear_logs_row").automationTarget("servers.plugin.detail.clear_logs", enabled = diagnosticLogCount > 0, onClick = diagnosticActions.onClearDiagnosticLogs),
                    )
                }
            }

            // Destructive instance / package actions
            item(key = "plugin_uninstall_section") {
                WeiloMochiListCard(modifier = Modifier.fillMaxWidth()) {
                    if (plugin.isMultiInstance && instanceActions?.onDeleteInstance != null) {
                        WeiloMochiListButton(
                            text = stringResource(R.string.plugin_multi_instance_delete_action),
                            destructive = true,
                            centered = true,
                            onClick = { showDeleteInstanceConfirm = true },
                            modifier = Modifier
                                .testTag("plugin_detail_delete_instance_btn")
                                .automationTarget("servers.plugin.detail.delete_instance", onClick = { showDeleteInstanceConfirm = true }),
                        )
                    }
                    WeiloMochiListButton(
                        text = stringResource(
                            if (plugin.isMultiInstance && instanceActions?.onUninstallPackage != null) {
                                R.string.plugin_multi_instance_uninstall_package_action
                            } else {
                                R.string.plugin_detail_uninstall
                            },
                        ),
                        destructive = true,
                        centered = true,
                        onClick = { showUninstallConfirm = true },
                        modifier = Modifier
                            .testTag("plugin_detail_uninstall_btn")
                            .automationTarget("servers.plugin.detail.uninstall", onClick = { showUninstallConfirm = true }),
                    )
                }
            }
        }

        SettingsSubPageFloatingHeader(
            title = plugin.name,
            onBack = onBack,
            backTestTag = "plugin_detail_back_btn",
            topBarBackdrop = topBarBackdrop,
            canSampleBackdrop = { !isNavTransitioning && !hasActiveOverlay },
        )
    }

    CompositionLocalProvider(
        LocalLiquidBackdrop provides dialogBackdrop,
        LocalModalBackdropDemandTracker provides dialogBackdropTracker,
    ) {
        ProvideWeiloMochiBackdrop(dialogBackdrop) {
            val authActions = remember(
                onStartQrLogin,
                onPollQrLogin,
                onSubmitWebAuthCookies,
                onLoadUserVariables,
                onSaveUserVariables,
                onRefreshAuthStatus,
                onLogout,
            ) {
                PluginAuthActions(
                    onStartQrLogin = onStartQrLogin,
                    onPollQrLogin = onPollQrLogin,
                    onSubmitWebAuthCookies = onSubmitWebAuthCookies,
                    onLoadUserVariables = onLoadUserVariables,
                    onSaveUserVariables = onSaveUserVariables,
                    onRefreshAuthStatus = onRefreshAuthStatus,
                    onLogout = onLogout,
                )
            }
            PluginAuthSheet(
                visible = showAuthSheet,
                plugin = plugin,
                actions = authActions,
                initialTab = authInitialTab,
                onDismissRequest = { showAuthSheet = false },
                onAuthChanged = onAuthChanged,
            )

            PluginDetailSecondaryDialogs(
                plugin = plugin,
                availableEnhancers = availableEnhancers,
                state = PluginDetailDialogsState(
                    showEnhancerPicker = showEnhancerPicker,
                    showDeleteInstanceConfirm = showDeleteInstanceConfirm,
                    showUninstallConfirm = showUninstallConfirm,
                    showRenameDialog = showRenameDialog,
                    isRenaming = isRenaming,
                    renameError = renameError,
                ),
                instanceActions = instanceActions,
                callbacks = PluginDetailDialogsCallbacks(
                    onAttachEnhancer = onAttachEnhancer,
                    onUninstall = onUninstall,
                    onDismissEnhancerPicker = { showEnhancerPicker = false },
                    onDismissDeleteInstance = { showDeleteInstanceConfirm = false },
                    onDismissUninstall = { showUninstallConfirm = false },
                    onConfirmRename = { newName ->
                        isRenaming = true
                        renameError = null
                        instanceActions?.onRenameInstance?.invoke(
                            newName,
                            { isRenaming = false; showRenameDialog = false },
                            { err -> isRenaming = false; renameError = err },
                        )
                    },
                    onDismissRename = { showRenameDialog = false; renameError = null },
                ),
            )
        }
    }
}

@Composable
private fun PluginDetailMultilineInfoRow(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    subtitleMaxLines: Int = 4,
) {
    val colors = AmTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = MochiListDefaults.RowPadding,
                vertical = 12.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            style = MochiTheme.textStyles.body,
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = MochiTheme.textStyles.subhead,
            color = colors.labelSecondary,
            maxLines = subtitleMaxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
