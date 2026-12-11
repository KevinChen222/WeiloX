package com.amplayer.navidrome.ui.plugin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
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
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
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
    ) -> Result<PluginAuthState>,
    onLoadUserVariables: suspend (pluginId: String) -> Map<String, String>,
    onSaveUserVariables: suspend (pluginId: String, values: Map<String, String>) -> Result<PluginAuthState>,
    onRefreshAuthStatus: suspend (pluginId: String) -> Result<PluginAuthState>,
    onLogout: suspend (pluginId: String) -> Result<PluginAuthState>,
    onAuthChanged: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    var showAuthSheet by rememberSaveable(plugin.pluginId) { mutableStateOf(false) }
    var authInitialTab by remember(plugin.pluginId) { mutableStateOf<PluginAuthTab?>(null) }
    var showEnhancerPicker by rememberSaveable(plugin.pluginId) { mutableStateOf(false) }
    var showUninstallConfirm by rememberSaveable(plugin.pluginId) { mutableStateOf(false) }

    BackHandler(enabled = !showAuthSheet && !showEnhancerPicker && !showUninstallConfirm) {
        onBack()
    }

    val attachedEnhancer = remember(plugin.attachedEnhancerId, availableEnhancers) {
        availableEnhancers.firstOrNull { it.pluginId == plugin.attachedEnhancerId }
    }
    val enhancerUpdatedToast = stringResource(R.string.plugin_detail_enhancer_updated)
    val tileShape = remember { MochiRoundedRectangle(7.dp) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgGroupedPrimary)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("plugin_detail_screen"),
    ) {
        // Pure Mochi top bar matching ServerManagementSheet
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .background(colors.surfaceCard)
                .padding(horizontal = 16.dp),
        ) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .height(48.dp)
                    .testTag("plugin_detail_back_btn")
                    .clickable(role = Role.Button, onClick = onBack)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                WeiloMochiIcon(
                    spec = WeiloMochiIcons.ChevronBack,
                    tint = colors.brandText,
                    size = 18.dp,
                )
                Text(
                    text = stringResource(R.string.server_settings_back),
                    style = AmTheme.typography.headline,
                    color = colors.brandText,
                )
            }
            Text(
                text = plugin.name,
                style = AmTheme.typography.navInlineTitle,
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 88.dp),
            )
        }
        AmHairlineDivider()

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .testTag("plugin_detail_list"),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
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
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_detail_enabled_title),
                        subtitle = stringResource(R.string.plugin_detail_enabled_subtitle),
                        trailing = {
                            WeiloMochiSwitch(
                                checked = plugin.enabled,
                                onCheckedChange = onSetEnabled,
                                modifier = Modifier.testTag("plugin_detail_enabled_switch"),
                            )
                        },
                    )
                    if (!plugin.srcUrl.isNullOrBlank()) {
                        WeiloMochiListRow(
                            title = stringResource(R.string.plugin_detail_update_url),
                            subtitle = plugin.srcUrl,
                            loading = isUpdating,
                            enabled = !isUpdating,
                            chevron = !isUpdating,
                            onClick = onUpdateFromUrl,
                            modifier = Modifier.testTag("plugin_detail_update_row"),
                        )
                    }
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_import_meta_author),
                        value = plugin.author?.takeIf { it.isNotBlank() } ?: unknownText,
                    )
                    WeiloMochiListRow(
                        title = stringResource(R.string.plugin_import_meta_version),
                        value = plugin.version?.takeIf { it.isNotBlank() } ?: unknownText,
                    )
                    if (plugin.declaredDomains.isNotEmpty()) {
                        val normalizedDomains = remember(plugin.declaredDomains) {
                            normalizeDeclaredPluginDomains(plugin.declaredDomains).joinToString(", ")
                        }
                        if (normalizedDomains.isNotEmpty()) {
                            WeiloMochiListRow(
                                title = stringResource(R.string.plugin_import_meta_domains),
                                subtitle = normalizedDomains,
                            )
                        }
                    }
                    formatPluginRequestPolicySummary(plugin.requestPolicy)?.let { policySummary ->
                        WeiloMochiListRow(
                            title = stringResource(R.string.plugin_import_meta_request_policy),
                            value = policySummary,
                        )
                    }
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
    }

    // Mochi 3-state Login Sheet
    PluginAuthSheet(
        visible = showAuthSheet,
        plugin = plugin,
        initialTab = authInitialTab,
        onDismissRequest = { showAuthSheet = false },
        onStartQrLogin = onStartQrLogin,
        onPollQrLogin = onPollQrLogin,
        onSubmitWebAuthCookies = onSubmitWebAuthCookies,
        onLoadUserVariables = onLoadUserVariables,
        onSaveUserVariables = onSaveUserVariables,
        onRefreshAuthStatus = onRefreshAuthStatus,
        onLogout = onLogout,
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
