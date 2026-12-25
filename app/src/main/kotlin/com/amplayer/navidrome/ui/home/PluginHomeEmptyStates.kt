package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginUiError
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.Text

internal enum class PluginHomeEmptyDisplayKind {
    ERROR,
    SETUP_OR_SIGN_IN,
    READY_EMPTY,
}

internal fun resolvePluginHomeEmptyDisplayKind(
    homeError: PluginUiError?,
    needsConfiguration: Boolean,
    needsSignIn: Boolean,
    canOpenPluginAuth: Boolean,
): PluginHomeEmptyDisplayKind = when {
    homeError != null -> PluginHomeEmptyDisplayKind.ERROR
    canOpenPluginAuth && (needsConfiguration || needsSignIn) -> PluginHomeEmptyDisplayKind.SETUP_OR_SIGN_IN
    else -> PluginHomeEmptyDisplayKind.READY_EMPTY
}

/**
 * Empty and error fallback on Home for plugin sources.
 *
 * When a plugin requires server configuration or sign-in, displays an actionable
 * `"Configure Server / Sign In"` CTA (`home.plugin.configure`) instead of a misleading
 * `"Ready to Explore"` message.
 */
@Composable
internal fun PluginHomeEmptyOrErrorState(
    homeError: PluginUiError?,
    onRefresh: () -> Unit,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)?,
    modifier: Modifier = Modifier,
    needsConfiguration: Boolean = false,
    needsSignIn: Boolean = false,
) {
    val colors = AmTheme.colors
    val kind = resolvePluginHomeEmptyDisplayKind(
        homeError = homeError,
        needsConfiguration = needsConfiguration,
        needsSignIn = needsSignIn,
        canOpenPluginAuth = onOpenPluginAuth != null,
    )
    val title = when (kind) {
        PluginHomeEmptyDisplayKind.ERROR -> stringResource(R.string.plugin_home_error_title)
        PluginHomeEmptyDisplayKind.SETUP_OR_SIGN_IN -> stringResource(R.string.plugin_home_setup_required_title)
        PluginHomeEmptyDisplayKind.READY_EMPTY -> stringResource(R.string.plugin_home_empty_title)
    }
    val message = when (kind) {
        PluginHomeEmptyDisplayKind.ERROR -> homeError?.message ?: stringResource(R.string.plugin_home_empty_body)
        PluginHomeEmptyDisplayKind.SETUP_OR_SIGN_IN -> stringResource(R.string.plugin_home_setup_required_body)
        PluginHomeEmptyDisplayKind.READY_EMPTY -> stringResource(R.string.plugin_home_empty_body)
    }
    val iconSpec = when (kind) {
        PluginHomeEmptyDisplayKind.ERROR -> WeiloMochiIcons.AlertCircle
        PluginHomeEmptyDisplayKind.SETUP_OR_SIGN_IN -> WeiloMochiIcons.Key
        PluginHomeEmptyDisplayKind.READY_EMPTY -> WeiloMochiIcons.ExtensionPuzzle
    }

    MochiEmptyState(
        title = title,
        message = message,
        icon = {
            WeiloMochiIcon(
                spec = iconSpec,
                size = 40.dp,
                tint = if (kind == PluginHomeEmptyDisplayKind.SETUP_OR_SIGN_IN) {
                    colors.brandPrimary
                } else {
                    colors.labelTertiary
                },
            )
        },
        action = {
            when (kind) {
                PluginHomeEmptyDisplayKind.SETUP_OR_SIGN_IN -> {
                    val targetTab = if (needsConfiguration) PluginAuthTab.VARIABLES else null
                    val openConfigure: () -> Unit = { onOpenPluginAuth?.invoke(targetTab) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        WeiloMochiButton(
                            onClick = openConfigure,
                            style = MochiButtonStyle.Filled,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("plugin_home_configure_btn")
                                .automationTarget(
                                    id = "home.plugin.configure",
                                    type = AutomationTargetType.BUTTON,
                                    onClick = openConfigure,
                                ),
                        ) {
                            Text(
                                text = stringResource(R.string.plugin_home_configure_action),
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onBrandPrimary,
                            )
                        }
                        WeiloMochiButton(
                            onClick = onRefresh,
                            style = MochiButtonStyle.Tonal,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(R.string.plugin_home_retry),
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.brandText,
                            )
                        }
                    }
                }
                PluginHomeEmptyDisplayKind.ERROR,
                PluginHomeEmptyDisplayKind.READY_EMPTY,
                -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val remediation = homeError?.remediation
                        if (remediation != null && onOpenPluginAuth != null) {
                            val actionLabel = when (remediation) {
                                PluginErrorRemediation.SIGN_IN ->
                                    stringResource(R.string.plugin_error_action_sign_in)
                                PluginErrorRemediation.CONFIGURE_VARS ->
                                    stringResource(R.string.plugin_error_action_configure)
                            }
                            val openRemediation: () -> Unit = {
                                onOpenPluginAuth(remediation.toInitialAuthTab())
                            }
                            WeiloMochiButton(
                                onClick = openRemediation,
                                style = MochiButtonStyle.Filled,
                                modifier = Modifier
                                    .testTag("plugin_home_remediate_btn")
                                    .automationTarget(
                                        id = "home.plugin.configure",
                                        type = AutomationTargetType.BUTTON,
                                        onClick = openRemediation,
                                    ),
                            ) {
                                Text(
                                    text = actionLabel,
                                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.onBrandPrimary,
                                )
                            }
                        }
                        WeiloMochiButton(
                            onClick = onRefresh,
                            style = MochiButtonStyle.Tonal,
                        ) {
                            Text(
                                text = stringResource(R.string.plugin_home_retry),
                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.brandText,
                            )
                        }
                    }
                }
            }
        },
        modifier = modifier
            .padding(top = 48.dp)
            .testTag("plugin_home_empty_state"),
    )
}
