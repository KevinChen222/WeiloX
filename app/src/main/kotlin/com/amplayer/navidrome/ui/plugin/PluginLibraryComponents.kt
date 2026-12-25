package com.amplayer.navidrome.ui.plugin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.ServerId
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiTheme

/**
 * Compact 100% Mochi sign-in CTA card shown on plugin Library screens when the active plugin
 * supports user authentication and the user is currently browsing as a guest.
 */
@Composable
internal fun PluginLibrarySignInCard(
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val iconShape = remember { MochiRoundedRectangle(12.dp) }
    WeiloMochiListCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("plugin_library_signin_card"),
        showDividers = false,
        animateHeight = false,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(iconShape)
                    .background(colors.brandContainer, iconShape),
                contentAlignment = Alignment.Center,
            ) {
                WeiloMochiIcon(
                    spec = WeiloMochiIcons.PersonCircle,
                    selected = false,
                    size = 22.dp,
                    tint = colors.brandPrimary,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = stringResource(R.string.plugin_library_signin_title),
                    style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.plugin_library_signin_body),
                    style = MochiTheme.textStyles.footnote,
                    color = colors.labelSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            WeiloMochiButton(
                onClick = onSignIn,
                style = MochiButtonStyle.Filled,
                minHeight = 34.dp,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.testTag("plugin_library_signin_btn"),
            ) {
                Text(
                    text = stringResource(R.string.plugin_library_signin_action),
                    style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Compact 100%-Mochi error banner for plugin library slices, surfacing a retry button and an
 * optional remediation CTA (`SIGN_IN` -> Login tab, `CONFIGURE_VARS` -> Variables tab).
 */
@Composable
internal fun PluginErrorBanner(
    message: String,
    remediation: PluginErrorRemediation? = null,
    onRetry: (() -> Unit)? = null,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val iconShape = remember { MochiRoundedRectangle(12.dp) }
    WeiloMochiListCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("plugin_library_error_banner"),
        showDividers = false,
        animateHeight = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(iconShape)
                        .background(colors.destructive.copy(alpha = 0.14f), iconShape),
                    contentAlignment = Alignment.Center,
                ) {
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.AlertCircle,
                        selected = true,
                        size = 20.dp,
                        tint = colors.destructive,
                    )
                }
                Text(
                    text = message,
                    style = MochiTheme.textStyles.footnote,
                    color = colors.labelPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            if ((remediation != null && onOpenPluginAuth != null) || onRetry != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (remediation != null && onOpenPluginAuth != null) {
                        val actionLabel = when (remediation) {
                            PluginErrorRemediation.SIGN_IN ->
                                stringResource(R.string.plugin_error_action_sign_in)
                            PluginErrorRemediation.CONFIGURE_VARS ->
                                stringResource(R.string.plugin_error_action_configure)
                        }
                        WeiloMochiButton(
                            onClick = { onOpenPluginAuth(remediation.toInitialAuthTab()) },
                            style = MochiButtonStyle.Filled,
                            minHeight = 34.dp,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("plugin_error_banner_remediate_btn"),
                        ) {
                            Text(
                                text = actionLabel,
                                style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                            )
                        }
                    }
                    if (onRetry != null) {
                        WeiloMochiButton(
                            onClick = onRetry,
                            style = MochiButtonStyle.Tonal,
                            minHeight = 34.dp,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("plugin_error_banner_retry_btn"),
                        ) {
                            Text(
                                text = stringResource(R.string.plugin_home_retry),
                                style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.labelPrimary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Reusable [PluginAuthSheet] host bound to the currently active plugin server so Library Root and
 * sub-pages can open the 3-state Mochi login sheet in one tap.
 */
@Composable
internal fun PluginActiveAuthSheetHost(
    visible: Boolean,
    activeServerId: ServerId,
    pluginViewModel: PluginSourceViewModel,
    onDismissRequest: () -> Unit,
    initialTab: PluginAuthTab? = null,
    onAuthChanged: () -> Unit = {},
    occludedTargetPrefix: String = "home",
) {
    if (!activeServerId.isPluginId) return
    val installedPlugins by pluginViewModel.installedPlugins.collectAsStateWithLifecycle()
    val plugin = remember(installedPlugins, activeServerId) {
        installedPlugins.firstOrNull { it.serverId == activeServerId }
    }
    PluginAuthSheet(
        visible = visible && plugin != null,
        plugin = plugin,
        initialTab = initialTab,
        onDismissRequest = onDismissRequest,
        onStartQrLogin = pluginViewModel::startQrLogin,
        onPollQrLogin = pluginViewModel::pollQrLogin,
        onSubmitWebAuthCookies = pluginViewModel::submitWebAuthCookies,
        onLoadUserVariables = pluginViewModel::getUserVariables,
        onSaveUserVariables = pluginViewModel::saveUserVariables,
        onRefreshAuthStatus = pluginViewModel::refreshAuthStatus,
        onLogout = pluginViewModel::logoutPlugin,
        onAuthChanged = onAuthChanged,
        occludedTargetPrefix = occludedTargetPrefix,
    )
}

/**
 * Confirmation-gated host for `weilox://install-plugin?url=<https-url>` deep links.
 *
 * Strictly rejects non-HTTPS URLs, runs sandbox `previewPluginFromUrl`, and always presents
 * [PluginImportConfirmDialog] with metadata, network policy, and clean-room disclaimer (never
 * silent installs).
 */
@Composable
internal fun PluginDeepLinkImportHost(
    pendingDeepLink: PendingPluginDeepLink?,
    onConsumeDeepLink: (Long) -> Unit,
) {
    val pluginViewModel: PluginSourceViewModel = viewModel()
    val importState by pluginViewModel.importState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val colors = AmTheme.colors

    LaunchedEffect(pendingDeepLink?.token) {
        val link = pendingDeepLink ?: return@LaunchedEffect
        onConsumeDeepLink(link.token)
        val httpsUrl = PluginDeepLinkParser.extractPluginScriptUrl(link.rawUri)
        if (httpsUrl == null) {
            toastController.showError(context.getString(R.string.plugin_deeplink_invalid_url))
        } else {
            pluginViewModel.previewScriptUrl(
                rawUrl = httpsUrl,
                origin = PluginImportOrigin.DEEP_LINK,
            )
        }
    }

    if (importState.origin != PluginImportOrigin.DEEP_LINK) return

    WeiloMochiDialog(
        visible = importState.isLoading && importState.pendingPreview == null,
        onDismissRequest = pluginViewModel::dismissImportPreview,
        title = stringResource(R.string.plugin_deeplink_loading_title),
        icon = {
            WeiloMochiIcon(
                spec = WeiloMochiIcons.Link,
                tint = colors.brandPrimary,
                size = 26.dp,
            )
        },
        modifier = Modifier.testTag("plugin_deeplink_loading_dialog"),
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.server_settings_cancel),
                role = MochiDialogActionRole.Cancel,
                onClick = pluginViewModel::dismissImportPreview,
            ),
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeiloMochiActivityIndicator(size = 18.dp, color = colors.brandPrimary)
            Text(
                text = stringResource(R.string.plugin_import_parsing),
                style = MochiTheme.textStyles.footnote,
                color = colors.labelSecondary,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }

    WeiloMochiDialog(
        visible = !importState.isLoading && importState.pendingPreview == null && !importState.errorMessage.isNullOrBlank(),
        onDismissRequest = pluginViewModel::dismissImportPreview,
        title = stringResource(R.string.plugin_deeplink_error_title),
        message = importState.errorMessage.orEmpty(),
        icon = {
            WeiloMochiIcon(
                spec = WeiloMochiIcons.AlertCircle,
                selected = true,
                tint = colors.destructive,
                size = 26.dp,
            )
        },
        modifier = Modifier.testTag("plugin_deeplink_error_dialog"),
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.plugin_auth_close),
                role = MochiDialogActionRole.Cancel,
                onClick = pluginViewModel::dismissImportPreview,
            ),
        ),
    )

    PluginImportConfirmDialog(
        preview = importState.pendingPreview,
        isConfirming = importState.isConfirmingInstall,
        errorMessage = importState.errorMessage,
        permissionDiff = importState.pendingPermissionDiff,
        isUpdate = importState.isPendingUpdate,
        onConfirm = {
            pluginViewModel.confirmPendingImport(activateIfFirstSource = true) { installed ->
                toastController.showSuccess(
                    context.getString(R.string.plugin_import_success, installed.name),
                )
            }
        },
        onDismiss = pluginViewModel::dismissImportPreview,
    )
}
