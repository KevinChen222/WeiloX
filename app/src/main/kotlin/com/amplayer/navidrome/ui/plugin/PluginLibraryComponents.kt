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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.ServerId
import ui.feice.mochi.basic.MochiButtonStyle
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
 * Reusable [PluginAuthSheet] host bound to the currently active plugin server so Library Root and
 * sub-pages can open the 3-state Mochi login sheet in one tap.
 */
@Composable
internal fun PluginActiveAuthSheetHost(
    visible: Boolean,
    activeServerId: ServerId,
    pluginViewModel: PluginSourceViewModel,
    onDismissRequest: () -> Unit,
    onAuthChanged: () -> Unit = {},
) {
    if (!activeServerId.isPluginId) return
    val installedPlugins by pluginViewModel.installedPlugins.collectAsStateWithLifecycle()
    val plugin = remember(installedPlugins, activeServerId) {
        installedPlugins.firstOrNull { it.serverId == activeServerId }
    }
    PluginAuthSheet(
        visible = visible && plugin != null,
        plugin = plugin,
        onDismissRequest = onDismissRequest,
        onStartQrLogin = pluginViewModel::startQrLogin,
        onPollQrLogin = pluginViewModel::pollQrLogin,
        onSubmitWebAuthCookies = pluginViewModel::submitWebAuthCookies,
        onLoadUserVariables = pluginViewModel::getUserVariables,
        onSaveUserVariables = pluginViewModel::saveUserVariables,
        onRefreshAuthStatus = pluginViewModel::refreshAuthStatus,
        onLogout = pluginViewModel::logoutPlugin,
        onAuthChanged = onAuthChanged,
    )
}
