package com.amplayer.navidrome.ui.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbPreAuthConfig
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.PreAuthDurationPreset
import com.amplayer.navidrome.core.automation.session.PreAuthExpiryPreset
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChip
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiChipGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.SettingsChip
import com.amplayer.navidrome.ui.SettingsToggleRow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.theme.MochiTheme

private data class PreAuthDurationOption(
    val preset: PreAuthDurationPreset,
    @StringRes val labelRes: Int,
    val testTag: String,
)

private data class PreAuthExpiryOption(
    val preset: PreAuthExpiryPreset,
    @StringRes val labelRes: Int,
    val testTag: String,
)

private val PREAUTH_DURATION_OPTIONS: List<PreAuthDurationOption> = listOf(
    PreAuthDurationOption(PreAuthDurationPreset.MIN_15, R.string.settings_adb_preauth_duration_15m, "settings_adb_preauth_duration_15m"),
    PreAuthDurationOption(PreAuthDurationPreset.MIN_30, R.string.settings_adb_preauth_duration_30m, "settings_adb_preauth_duration_30m"),
    PreAuthDurationOption(PreAuthDurationPreset.MIN_60, R.string.settings_adb_preauth_duration_60m, "settings_adb_preauth_duration_60m"),
    PreAuthDurationOption(PreAuthDurationPreset.MIN_120, R.string.settings_adb_preauth_duration_120m, "settings_adb_preauth_duration_120m"),
)

private val PREAUTH_EXPIRY_OPTIONS: List<PreAuthExpiryOption> = listOf(
    PreAuthExpiryOption(PreAuthExpiryPreset.ONE_DAY, R.string.settings_adb_preauth_expiry_1d, "settings_adb_preauth_expiry_1d"),
    PreAuthExpiryOption(PreAuthExpiryPreset.SEVEN_DAYS, R.string.settings_adb_preauth_expiry_7d, "settings_adb_preauth_expiry_7d"),
    PreAuthExpiryOption(PreAuthExpiryPreset.THIRTY_DAYS, R.string.settings_adb_preauth_expiry_30d, "settings_adb_preauth_expiry_30d"),
    PreAuthExpiryOption(PreAuthExpiryPreset.PERMANENT, R.string.settings_adb_preauth_expiry_permanent, "settings_adb_preauth_expiry_permanent"),
)

private val PREAUTH_STANDARD_SCOPE_SPECS: List<AdbScopeToggleSpec> = listOf(
    AdbScopeToggleSpec(
        AdbAutomationScope.UI_READ_NAV,
        R.string.settings_adb_scope_ui_read_nav_title,
        R.string.settings_adb_scope_ui_read_nav_subtitle,
        "settings_adb_preauth_scope_ui_read_nav",
    ),
    AdbScopeToggleSpec(
        AdbAutomationScope.DIAGNOSTICS,
        R.string.settings_adb_scope_diagnostics_title,
        R.string.settings_adb_scope_diagnostics_subtitle,
        "settings_adb_preauth_scope_diagnostics",
    ),
    AdbScopeToggleSpec(
        AdbAutomationScope.SCREENSHOTS,
        R.string.settings_adb_scope_screenshots_title,
        R.string.settings_adb_scope_screenshots_subtitle,
        "settings_adb_preauth_scope_screenshots",
    ),
    AdbScopeToggleSpec(
        AdbAutomationScope.UI_ACT,
        R.string.settings_adb_scope_ui_act_title,
        R.string.settings_adb_scope_ui_act_subtitle,
        "settings_adb_preauth_scope_ui_act",
    ),
    AdbScopeToggleSpec(
        AdbAutomationScope.SCREENRECORD,
        R.string.settings_adb_scope_screenrecord_title,
        R.string.settings_adb_scope_screenrecord_subtitle,
        "settings_adb_preauth_scope_screenrecord",
    ),
    AdbScopeToggleSpec(
        AdbAutomationScope.PLUGIN_INSTALL,
        R.string.settings_adb_scope_plugin_install_title,
        R.string.settings_adb_scope_plugin_install_subtitle,
        "settings_adb_preauth_scope_plugin_install",
    ),
)

@Composable
internal fun AdbPreAuthSettingsSection(
    preAuthStore: AdbPreAuthStore?,
    preAuthSessionController: AdbPreAuthSessionController?,
    sessionActive: Boolean,
) {
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val fallbackFlow = remember { MutableStateFlow(AdbPreAuthConfig()) }
    val config by (preAuthStore?.configState ?: fallbackFlow).collectAsStateWithLifecycle()
    val nowEpochMs = remember(config) { System.currentTimeMillis() }
    val isExpired = config.enabled && config.isExpired(nowEpochMs)
    val controlsAvailable = preAuthStore != null

    Column(
        modifier = Modifier.fillMaxWidth().testTag("settings_adb_preauth_section"),
        verticalArrangement = Arrangement.spacedBy(SettingsSubPageMetrics.SectionSpacing),
    ) {
        AdbPreAuthMasterCard(
            config = config,
            isExpired = isExpired,
            controlsAvailable = controlsAvailable,
            sessionActive = sessionActive,
            onToggleEnabled = { enabled ->
                preAuthStore?.setEnabled(enabled)
                DebugEventRecorder.log("SETTINGS", "ADB pre-auth enabled -> $enabled")
            },
            onSelectDurationMinutes = { minutes ->
                preAuthStore?.setSessionDurationMinutes(minutes)
                DebugEventRecorder.log("SETTINGS", "ADB pre-auth duration -> ${minutes}m")
            },
            onSelectExpiryPreset = { preset ->
                preAuthStore?.setExpiryPreset(preset)
                DebugEventRecorder.log("SETTINGS", "ADB pre-auth expiry -> ${preset.wireName}")
            },
            onToggleAutoRenew = { allow ->
                preAuthStore?.setAllowAutoRenew(allow)
                DebugEventRecorder.log("SETTINGS", "ADB pre-auth auto-renew -> $allow")
            },
            onRevokeAuthorization = {
                if (preAuthSessionController != null) {
                    preAuthSessionController.revokeAutoStartAuthorization()
                } else {
                    preAuthStore?.revokeAll()
                }
                DebugEventRecorder.log("SETTINGS", "ADB auto-start authorization revoked by user")
                toastController.showInfo(context.getString(R.string.settings_adb_preauth_revoked_toast))
            },
        )
        AdbPreAuthScopesCard(
            config = config,
            controlsAvailable = controlsAvailable,
            onToggleScope = { scope, checked ->
                val current = config.resolvedAllowedScopes()
                val next = if (checked) current + scope else current - scope
                preAuthStore?.setAllowedScopes(next)
                DebugEventRecorder.log("SETTINGS", "ADB pre-auth scope ${scope.wireName} -> $checked")
            },
            onRemovePluginId = { pluginId ->
                if (preAuthSessionController != null) {
                    preAuthSessionController.removePreAuthorizedPluginId(pluginId)
                } else {
                    preAuthStore?.removeAllowedPluginId(pluginId)
                }
                DebugEventRecorder.log("SETTINGS", "ADB pre-auth plugin allowlist removed: $pluginId")
                toastController.showInfo(
                    context.getString(R.string.settings_adb_preauth_plugin_removed_toast, pluginId),
                )
            },
        )
        WeiloMochiTipBanner(
            title = stringResource(R.string.settings_adb_preauth_warning_title),
            message = stringResource(R.string.settings_adb_preauth_warning_message),
            tone = WeiloTipBannerTone.Warning,
            modifier = Modifier.testTag("settings_adb_preauth_security_banner"),
        )
    }
}

@Composable
private fun AdbPreAuthMasterCard(
    config: AdbPreAuthConfig,
    isExpired: Boolean,
    controlsAvailable: Boolean,
    sessionActive: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectDurationMinutes: (Int) -> Unit,
    onSelectExpiryPreset: (PreAuthExpiryPreset) -> Unit,
    onToggleAutoRenew: (Boolean) -> Unit,
    onRevokeAuthorization: () -> Unit,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val isEffective = config.enabled && !isExpired
    val statusText = stringResource(
        when {
            isEffective -> R.string.settings_adb_preauth_status_active
            isExpired -> R.string.settings_adb_preauth_status_expired
            else -> R.string.settings_adb_preauth_status_off
        },
    )
    val badgeContainer = when {
        isEffective -> colors.brandPrimary.copy(alpha = if (colors.isDark) 0.24f else 0.14f)
        isExpired -> colors.destructive.copy(alpha = if (colors.isDark) 0.24f else 0.14f)
        else -> colors.labelTertiary.copy(alpha = if (colors.isDark) 0.20f else 0.12f)
    }
    val badgeContent = when {
        isEffective -> colors.brandPrimary
        isExpired -> colors.destructive
        else -> colors.labelSecondary
    }
    val expiryDisplay = remember(context, config.enabled, config.expiryPreset, config.expiresAtEpochMs, isExpired) {
        formatPreAuthExpiryWindow(context, config, isExpired)
    }
    val canRevoke = controlsAvailable && (
        config.enabled ||
            config.allowedPluginIds.isNotEmpty() ||
            config.allowedPluginTestIds.isNotEmpty() ||
            config.allowedPlaylistReadAccounts.isNotEmpty() ||
            sessionActive
        )

    WeiloMochiListSection(
        header = stringResource(R.string.settings_adb_preauth_section_header),
        footer = stringResource(R.string.settings_adb_preauth_section_footer),
    ) {
        WeiloMochiListRow(
            title = stringResource(R.string.settings_adb_preauth_status_title),
            trailing = {
                MochiListStatusChip(
                    text = statusText,
                    containerColor = badgeContainer,
                    contentColor = badgeContent,
                    modifier = Modifier.testTag("settings_adb_preauth_status_badge"),
                )
            },
        )
        WeiloMochiListRow(
            title = stringResource(R.string.settings_adb_preauth_expiry_status_title),
            value = expiryDisplay,
            modifier = Modifier.testTag("settings_adb_preauth_expiry_status_row"),
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_adb_preauth_enable_title),
            subtitle = stringResource(R.string.settings_adb_preauth_enable_subtitle),
            checked = config.enabled,
            enabled = controlsAvailable,
            testTag = "settings_adb_preauth_master_switch",
            onCheckedChange = onToggleEnabled,
        )
        SettingsToggleRow(
            title = stringResource(R.string.settings_adb_preauth_auto_renew_title),
            subtitle = stringResource(R.string.settings_adb_preauth_auto_renew_subtitle),
            checked = config.allowAutoRenew,
            enabled = controlsAvailable,
            testTag = "settings_adb_preauth_auto_renew_switch",
            onCheckedChange = onToggleAutoRenew,
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_adb_preauth_duration_title),
                style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.Medium),
                color = colors.labelSecondary,
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (rowOptions in PREAUTH_DURATION_OPTIONS.chunked(2)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (option in rowOptions) {
                            SettingsChip(
                                label = stringResource(option.labelRes),
                                selected = config.sessionDurationMinutes == option.preset.minutes,
                                enabled = controlsAvailable,
                                onClick = { onSelectDurationMinutes(option.preset.minutes) },
                                modifier = Modifier.weight(1f).testTag(option.testTag),
                            )
                        }
                    }
                }
            }
            Text(
                text = stringResource(R.string.settings_adb_preauth_expiry_title),
                style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.Medium),
                color = colors.labelSecondary,
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (rowOptions in PREAUTH_EXPIRY_OPTIONS.chunked(2)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (option in rowOptions) {
                            SettingsChip(
                                label = stringResource(option.labelRes),
                                selected = config.expiryPreset == option.preset,
                                enabled = controlsAvailable,
                                onClick = { onSelectExpiryPreset(option.preset) },
                                modifier = Modifier.weight(1f).testTag(option.testTag),
                            )
                        }
                    }
                }
            }
            Text(
                text = stringResource(R.string.settings_adb_preauth_revoke_hint),
                style = MochiTheme.textStyles.footnote,
                color = colors.labelSecondary,
            )
            WeiloMochiButton(
                onClick = onRevokeAuthorization,
                enabled = canRevoke,
                style = if (canRevoke) MochiButtonStyle.Filled else MochiButtonStyle.Tonal,
                destructive = true,
                hapticOnClick = true,
                modifier = Modifier.fillMaxWidth().testTag("settings_adb_preauth_revoke_button"),
            ) {
                Text(
                    text = stringResource(R.string.settings_adb_preauth_revoke_button),
                    style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }
    }
}

@Composable
private fun AdbPreAuthScopesCard(
    config: AdbPreAuthConfig,
    controlsAvailable: Boolean,
    onToggleScope: (AdbAutomationScope, Boolean) -> Unit,
    onRemovePluginId: (String) -> Unit,
) {
    val allowedScopes = remember(config.allowedScopes) { config.resolvedAllowedScopes() }
    val showPluginAllowlist = AdbAutomationScope.PLUGIN_INSTALL in allowedScopes || config.allowedPluginIds.isNotEmpty()
    val playlistReadSubtitle = if (config.allowedPlaylistReadAccounts.isEmpty()) {
        stringResource(R.string.settings_adb_preauth_scope_playlist_read_subtitle)
    } else {
        stringResource(
            R.string.settings_adb_preauth_scope_playlist_read_accounts_count,
            config.allowedPlaylistReadAccounts.size,
        )
    }

    WeiloMochiListSection(
        header = stringResource(R.string.settings_adb_preauth_scopes_header),
        footer = stringResource(R.string.settings_adb_preauth_scopes_footer),
    ) {
        for (spec in PREAUTH_STANDARD_SCOPE_SPECS) {
            SettingsToggleRow(
                title = stringResource(spec.titleRes),
                subtitle = stringResource(spec.subtitleRes),
                checked = spec.scope in allowedScopes,
                enabled = controlsAvailable,
                testTag = spec.testTag,
                onCheckedChange = { onToggleScope(spec.scope, it) },
            )
        }
        if (showPluginAllowlist) {
            AdbPreAuthAllowedPluginsBlock(
                allowedPluginIds = config.allowedPluginIds,
                enabled = controlsAvailable,
                onRemovePluginId = onRemovePluginId,
            )
        }
        SettingsToggleRow(
            title = stringResource(R.string.settings_adb_scope_playlist_read_title),
            subtitle = playlistReadSubtitle,
            checked = AdbAutomationScope.PLAYLIST_READ in allowedScopes,
            enabled = controlsAvailable,
            testTag = "settings_adb_preauth_scope_playlist_read",
            onCheckedChange = { onToggleScope(AdbAutomationScope.PLAYLIST_READ, it) },
        )
        WeiloMochiListRow(
            title = stringResource(R.string.settings_adb_preauth_forbidden_title),
            subtitle = stringResource(R.string.settings_adb_preauth_forbidden_subtitle),
            modifier = Modifier.testTag("settings_adb_preauth_forbidden_row"),
        )
    }
}

@Composable
private fun AdbPreAuthAllowedPluginsBlock(
    allowedPluginIds: Set<String>,
    enabled: Boolean,
    onRemovePluginId: (String) -> Unit,
) {
    val colors = AmTheme.colors
    val sortedIds = remember(allowedPluginIds) { allowedPluginIds.sorted() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("settings_adb_preauth_allowed_plugins_block"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_adb_preauth_plugins_title, sortedIds.size),
            style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.Medium),
            color = colors.labelSecondary,
        )
        if (sortedIds.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_adb_preauth_plugins_empty),
                style = MochiTheme.textStyles.footnote,
                color = colors.labelTertiary,
            )
        } else {
            Text(
                text = stringResource(R.string.settings_adb_preauth_plugins_hint),
                style = MochiTheme.textStyles.footnote,
                color = colors.labelSecondary,
            )
            WeiloMochiChipGroup(
                wrap = true,
                contentPadding = PaddingValues(0.dp),
                spacing = 8.dp,
            ) {
                for (pluginId in sortedIds) {
                    WeiloMochiChip(
                        label = pluginId,
                        selected = true,
                        enabled = enabled,
                        onClick = { onRemovePluginId(pluginId) },
                        leadingIcon = {
                            Image(
                                painter = rememberVectorPainter(AmIcons.Close),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(colors.brandPrimary),
                                modifier = Modifier.size(12.dp),
                            )
                        },
                        modifier = Modifier.testTag("settings_adb_preauth_plugin_chip_$pluginId"),
                    )
                }
            }
        }
    }
}

private fun formatPreAuthExpiryWindow(
    context: Context,
    config: AdbPreAuthConfig,
    isExpired: Boolean,
): String {
    val expiresAt = config.expiresAtEpochMs
    return when {
        !config.enabled -> context.getString(R.string.settings_adb_preauth_expiry_status_off)
        config.expiryPreset == PreAuthExpiryPreset.PERMANENT ->
            context.getString(R.string.settings_adb_preauth_expiry_status_permanent)
        isExpired -> context.getString(R.string.settings_adb_preauth_expiry_status_expired)
        expiresAt != null -> {
            val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            context.getString(
                R.string.settings_adb_preauth_expiry_status_until,
                formatter.format(Date(expiresAt)),
            )
        }
        else -> context.getString(R.string.settings_adb_preauth_expiry_status_off)
    }
}
