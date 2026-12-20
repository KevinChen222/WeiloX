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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.LocalModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.ProvideWeiloMochiBackdrop
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogScrollContent
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiRadioRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.mochi.rememberModalBackdropDemandTracker
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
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
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiTheme

/**
 * Pure Mochi management screen for a single installed plugin (primary source or LX enhancer):
 * - Activate as active source (primary sources)
 * - Open Mochi 3-state Account Sign-In / Parameter Config sheet
 * - Attach / detach LX Music high-quality stream enhancer
 * - Enable / disable toggle, update from URL, metadata summary, and hold-to-confirm uninstall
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
    diagnosticLogCount: Int = 0,
    onShareDiagnosticLog: () -> Unit = {},
    onExportDiagnosticLogToFile: () -> Unit = {},
    onClearDiagnosticLogs: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    val topBarBackdrop = rememberLiquidBackdrop()
    val dialogBackdrop = rememberLiquidBackdrop()
    val dialogBackdropTracker = rememberModalBackdropDemandTracker()
    val isNavTransitioning = LocalIsNavTransitioning.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topContentClearance = computeSettingsSubPageTopClearance(statusBarTop)
    var showAuthSheet by rememberSaveable(plugin.pluginId) { mutableStateOf(false) }
    var authInitialTab by remember(plugin.pluginId) { mutableStateOf<PluginAuthTab?>(null) }
    var showEnhancerPicker by rememberSaveable(plugin.pluginId) { mutableStateOf(false) }
    var showUninstallConfirm by rememberSaveable(plugin.pluginId) { mutableStateOf(false) }

    val hasActiveOverlay = showAuthSheet ||
        showEnhancerPicker ||
        showUninstallConfirm ||
        dialogBackdropTracker.isActive
    BackHandler(enabled = !hasActiveOverlay) {
        onBack()
    }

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
    val enhancerUpdatedToast = stringResource(R.string.plugin_detail_enhancer_updated)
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
            .testTag("plugin_detail_screen"),
    ) {
        LazyColumn(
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
                                .testTag("plugin_detail_activate_btn"),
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
                            modifier = Modifier.testTag("plugin_detail_open_auth_row"),
                        )
                        if (plugin.authSpec.hasUserVariables) {
                            WeiloMochiListRow(
                                title = stringResource(R.string.plugin_detail_configure_action),
                                chevron = true,
                                leading = {
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .background(colors.surfaceElevated, tileShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        WeiloMochiIcon(
                                            spec = WeiloMochiIcons.Key,
                                            tint = colors.labelPrimary,
                                            size = 16.dp,
                                        )
                                    }
                                },
                                onClick = {
                                    authInitialTab = PluginAuthTab.VARIABLES
                                    showAuthSheet = true
                                },
                                modifier = Modifier.testTag("plugin_detail_open_vars_row"),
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
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .background(colors.brandContainer, tileShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    painter = rememberVectorPainter(AmIcons.Share),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(colors.brandPrimary),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        },
                        onClick = onShareDiagnosticLog,
                        modifier = Modifier.testTag("plugin_detail_share_logs_row"),
                    )
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_diag_export_file_action),
                        chevron = true,
                        leading = {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .background(colors.surfaceElevated, tileShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                WeiloMochiIcon(
                                    spec = WeiloMochiIcons.DocumentText,
                                    tint = colors.labelPrimary,
                                    size = 16.dp,
                                )
                            }
                        },
                        onClick = onExportDiagnosticLogToFile,
                        modifier = Modifier.testTag("plugin_detail_export_logs_row"),
                    )
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_diag_clear_plugin_action),
                        enabled = diagnosticLogCount > 0,
                        leading = {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .background(colors.surfaceElevated, tileShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                WeiloMochiIcon(
                                    spec = WeiloMochiIcons.Trash,
                                    tint = if (diagnosticLogCount > 0) colors.destructive else colors.labelTertiary,
                                    size = 16.dp,
                                )
                            }
                        },
                        onClick = onClearDiagnosticLogs,
                        modifier = Modifier.testTag("plugin_detail_clear_logs_row"),
                    )
                }
            }

            // Destructive uninstall card
            item(key = "plugin_uninstall_section") {
                WeiloMochiListCard(modifier = Modifier.fillMaxWidth()) {
                    WeiloMochiListButton(
                        text = stringResource(R.string.plugin_detail_uninstall),
                        destructive = true,
                        centered = true,
                        onClick = { showUninstallConfirm = true },
                        modifier = Modifier.testTag("plugin_detail_uninstall_btn"),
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
            // Mochi 3-state Login Sheet
            PluginAuthSheet(
                visible = showAuthSheet,
                plugin = plugin,
                actions = authActions,
                initialTab = authInitialTab,
                onDismissRequest = { showAuthSheet = false },
                onAuthChanged = onAuthChanged,
            )

            // Mochi Enhancer Picker Dialog
            WeiloMochiDialog(
                visible = showEnhancerPicker,
                onDismissRequest = { showEnhancerPicker = false },
                title = stringResource(R.string.plugin_detail_enhancer_picker_title),
                modifier = Modifier.testTag("plugin_enhancer_picker_dialog"),
                actions = listOf(
                    weiloDialogAction(
                        label = stringResource(R.string.plugin_auth_close),
                        role = MochiDialogActionRole.Cancel,
                    ),
                ),
            ) {
                WeiloMochiDialogScrollContent(maxHeight = 260.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        WeiloMochiRadioRow(
                            selected = plugin.attachedEnhancerId == null,
                            title = stringResource(R.string.plugin_detail_enhancer_detach),
                            subtitle = stringResource(R.string.plugin_detail_enhancer_none),
                            onClick = {
                                showEnhancerPicker = false
                                onAttachEnhancer(null)
                                toastController.showInfo(enhancerUpdatedToast)
                            },
                        )
                        availableEnhancers.forEach { enhancer ->
                            WeiloMochiRadioRow(
                                selected = plugin.attachedEnhancerId == enhancer.pluginId,
                                title = enhancer.name,
                                subtitle = listOfNotNull(
                                    enhancer.version?.takeIf { it.isNotBlank() }?.let { "v$it" },
                                    enhancer.author?.takeIf { it.isNotBlank() },
                                ).joinToString(" · ").takeIf { it.isNotBlank() },
                                enabled = enhancer.enabled,
                                onClick = {
                                    showEnhancerPicker = false
                                    onAttachEnhancer(enhancer.pluginId)
                                    toastController.showSuccess(enhancerUpdatedToast)
                                },
                            )
                        }
                    }
                }
            }

            // Mochi Uninstall Hold-to-Confirm Dialog
            WeiloMochiDialog(
                visible = showUninstallConfirm,
                onDismissRequest = { showUninstallConfirm = false },
                title = stringResource(R.string.plugin_detail_uninstall_title),
                message = stringResource(R.string.plugin_detail_uninstall_body, plugin.name),
                modifier = Modifier.testTag("plugin_uninstall_confirm_dialog"),
                actions = listOf(
                    weiloDialogAction(
                        label = stringResource(R.string.server_settings_cancel),
                        role = MochiDialogActionRole.Cancel,
                    ),
                    weiloDialogAction(
                        label = stringResource(R.string.plugin_detail_uninstall),
                        role = MochiDialogActionRole.Destructive,
                        holdToConfirm = true,
                        onClick = {
                            showUninstallConfirm = false
                            onUninstall()
                        },
                    ),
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
