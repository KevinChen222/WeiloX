package com.amplayer.navidrome.ui.plugin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHost
import com.amplayer.navidrome.core.contextmenu.rememberAmContextMenuState
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiConfirmationDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheet
import com.amplayer.navidrome.core.designsystem.mochi.WeiloSwitchGreenDark
import com.amplayer.navidrome.core.designsystem.mochi.WeiloSwitchGreenLight
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiSheetBackgroundColor
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginWebAuthSessionMetadata
import com.amplayer.navidrome.ui.common.ErrorMessages
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiAvatar
import ui.feice.mochi.basic.MochiBarButton
import ui.feice.mochi.basic.MochiBarIconButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.MochiFramedAvatar
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.MochiBlurCrossfade
import ui.feice.mochi.shape.MochiCapsule
import ui.feice.mochi.theme.MochiTheme

enum class PluginAuthTab {
    QR,
    WEB,
    VARIABLES,
}

internal fun resolveAvailableAuthTabs(spec: PluginAuthSpec): List<PluginAuthTab> = buildList {
    if (spec.hasQrAuth) add(PluginAuthTab.QR)
    if (spec.hasWebAuth) add(PluginAuthTab.WEB)
    if (spec.hasUserVariables) add(PluginAuthTab.VARIABLES)
}

@Stable
internal class PluginAuthActions(
    val onStartQrLogin: suspend (pluginId: String) -> Result<PluginQrSession>,
    val onPollQrLogin: suspend (pluginId: String, key: String) -> Result<PluginQrPollResult>,
    val onSubmitWebAuthCookies: suspend (
        pluginId: String,
        cookiesByDomain: Map<String, Map<String, String>>,
        rawCookieHeader: String?,
        sessionMetadata: PluginWebAuthSessionMetadata?,
    ) -> Result<PluginAuthState>,
    val onLoadUserVariables: suspend (pluginId: String) -> Map<String, String>,
    val onSaveUserVariables: suspend (pluginId: String, values: Map<String, String>) -> Result<PluginAuthState>,
    val onRefreshAuthStatus: suspend (pluginId: String) -> Result<PluginAuthState>,
    val onLogout: suspend (pluginId: String) -> Result<PluginAuthState>,
)

@Composable
internal fun PluginAuthSheet(
    visible: Boolean,
    plugin: InstalledPlugin?,
    initialTab: PluginAuthTab? = null,
    onDismissRequest: () -> Unit,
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
    occludedTargetPrefix: String = "servers.plugin.detail",
) {
    val actions = remember(onStartQrLogin, onPollQrLogin, onSubmitWebAuthCookies, onLoadUserVariables, onSaveUserVariables, onRefreshAuthStatus, onLogout) {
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
        visible = visible,
        plugin = plugin,
        actions = actions,
        initialTab = initialTab,
        onDismissRequest = onDismissRequest,
        onAuthChanged = onAuthChanged,
        occludedTargetPrefix = occludedTargetPrefix,
    )
}

/**
 * 100% Mochi Compose 3-state plugin login sheet (`qrAuth` / `webAuth` / `userVariables`).
 */
@Composable
internal fun PluginAuthSheet(
    visible: Boolean,
    plugin: InstalledPlugin?,
    actions: PluginAuthActions,
    initialTab: PluginAuthTab? = null,
    onDismissRequest: () -> Unit,
    onAuthChanged: () -> Unit = {},
    occludedTargetPrefix: String = "servers.plugin.detail",
) {
    var renderedPlugin by remember { mutableStateOf<InstalledPlugin?>(null) }
    if (plugin != null) {
        renderedPlugin = plugin
    }
    val activePlugin = plugin ?: renderedPlugin ?: return

    val availableTabs = remember(activePlugin.authSpec) {
        resolveAvailableAuthTabs(activePlugin.authSpec)
    }
    var selectedTab by remember(activePlugin.pluginId, initialTab, availableTabs) {
        mutableStateOf(
            initialTab?.takeIf { it in availableTabs } ?: availableTabs.firstOrNull(),
        )
    }
    var showLogoutConfirm by remember(activePlugin.pluginId) { mutableStateOf(false) }
    var isCheckingStatus by remember(activePlugin.pluginId) { mutableStateOf(false) }
    var isLoggingOut by remember(activePlugin.pluginId) { mutableStateOf(false) }
    var isWebSubmitting by remember(activePlugin.pluginId) { mutableStateOf(false) }
    var webError by remember(activePlugin.pluginId) { mutableStateOf<String?>(null) }

    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val colors = AmTheme.colors
    val webSuccessToast = stringResource(R.string.plugin_auth_web_captured)
    val webMissingCookiesMsg = stringResource(R.string.plugin_auth_web_missing_cookies)
    val webVerifyFailedMsg = stringResource(R.string.plugin_auth_web_verify_failed)
    val loggedOutToast = stringResource(R.string.plugin_auth_logged_out)
    val verifyValidToast = stringResource(R.string.plugin_auth_verify_valid_toast)
    val verifyExpiredToast = stringResource(R.string.plugin_auth_verify_expired_toast)

    val (variableInputs, isVarsLoading) = rememberLoadedPluginVariableInputs(
        visible = visible,
        pluginId = activePlugin.pluginId,
        specs = activePlugin.authSpec.userVariables,
        onLoadUserVariables = actions.onLoadUserVariables,
    )
    val (qrState, refreshQr) = rememberPluginQrSessionController(
        visible = visible,
        isQrTabSelected = selectedTab == PluginAuthTab.QR,
        pluginId = activePlugin.pluginId,
        qrSpec = activePlugin.authSpec.qrAuth,
        onStartQrLogin = actions.onStartQrLogin,
        onPollQrLogin = actions.onPollQrLogin,
        onAuthChanged = onAuthChanged,
        onDismissRequest = onDismissRequest,
    )

    if (visible) {
        RegisterAutomationOverlay("servers.plugin.auth", occludedTargetPrefix, onDismissRequest)
    }
    WeiloMochiSheet(
        visible = visible,
        onDismissRequest = onDismissRequest,
        detents = listOf(MochiSheetDetent.Large),
        initialDetent = MochiSheetDetent.Large,
        title = activePlugin.name,
        navigationIcon = {
            MochiBarIconButton(
                onClick = onDismissRequest,
                modifier = Modifier.testTag("plugin_auth_close_btn").automationTarget("servers.plugin.auth.close", onClick = onDismissRequest),
            ) {
                WeiloMochiIcon(spec = WeiloMochiIcons.Close, size = 18.dp, tint = colors.labelPrimary, contentDescription = stringResource(R.string.plugin_auth_close))
            }
        },
        actions = {
            MochiBarButton(
                text = stringResource(R.string.plugin_auth_done),
                onClick = onDismissRequest,
                modifier = Modifier.testTag("plugin_auth_done_btn").automationTarget("servers.plugin.auth.done", onClick = onDismissRequest),
            )
        },
    ) {
        val sheetMenuState = rememberAmContextMenuState()
        val sheetBackdrop = rememberLiquidBackdrop()
        val sheetMenuBackground = weiloMochiSheetBackgroundColor()
        CompositionLocalProvider(LocalLiquidBackdrop provides sheetBackdrop) {
            AmContextMenuHost(state = sheetMenuState) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (sheetMenuState.isOverlayActive) {
                                Modifier.background(sheetMenuBackground)
                            } else {
                                Modifier
                            },
                        )
                        .liquidGlassSource(
                            backdrop = sheetBackdrop,
                            enabled = sheetMenuState.isOverlayActive,
                        )
                        .padding(horizontal = 18.dp, vertical = 12.dp)
                        .testTag("plugin_auth_sheet")
                        .automationTarget("servers.plugin.auth.sheet"),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    PluginAccountStatusCard(
                        authState = activePlugin.authState,
                        supportsStatusRefresh = activePlugin.authSpec.supportsAuthStatus,
                        canLogout = activePlugin.authState.loggedIn && (
                            activePlugin.authSpec.supportsLogout || activePlugin.authSpec.hasAnyAuthMethod
                            ),
                        isCheckingStatus = isCheckingStatus,
                        isLoggingOut = isLoggingOut,
                        onRefreshStatus = {
                            if (isCheckingStatus) return@PluginAccountStatusCard
                            coroutineScope.launch {
                                isCheckingStatus = true
                                try {
                                    actions.onRefreshAuthStatus(activePlugin.pluginId).onSuccess { state ->
                                        onAuthChanged()
                                        if (state.loggedIn) {
                                            toastController.showSuccess(
                                                state.message?.takeIf { it.isNotBlank() } ?: verifyValidToast,
                                            )
                                        } else {
                                            toastController.showInfo(
                                                state.message?.takeIf { it.isNotBlank() } ?: verifyExpiredToast,
                                            )
                                        }
                                    }.onFailure { err ->
                                        val formatted = ErrorMessages.formatDetailLoadError(
                                            error = err,
                                            getString = { resId, args -> context.getString(resId, *args) },
                                        )
                                        toastController.showError(
                                            context.getString(R.string.plugin_auth_verify_failed_toast, formatted),
                                        )
                                    }
                                } finally {
                                    isCheckingStatus = false
                                }
                            }
                        },
                        onRequestLogout = { showLogoutConfirm = true },
                    )

                    if (availableTabs.isEmpty()) {
                        MochiEmptyState(
                            title = stringResource(R.string.plugin_auth_no_modes_title),
                            message = stringResource(R.string.plugin_auth_no_modes_message),
                            icon = {
                                WeiloMochiIcon(
                                    spec = WeiloMochiIcons.ShieldCheckmark,
                                    selected = true,
                                    size = 40.dp,
                                    tint = colors.labelSecondary,
                                )
                            },
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        if (availableTabs.size > 1) {
                            val tabLabels = availableTabs.map { tab ->
                                when (tab) {
                                    PluginAuthTab.QR -> stringResource(R.string.plugin_auth_tab_qr)
                                    PluginAuthTab.WEB -> stringResource(R.string.plugin_auth_tab_web)
                                    PluginAuthTab.VARIABLES -> stringResource(R.string.plugin_auth_tab_vars)
                                }
                            }
                            val currentIndex = availableTabs.indexOf(selectedTab).coerceAtLeast(0)
                            WeiloMochiSegmentedControl(
                                items = tabLabels,
                                selectedIndex = currentIndex,
                                onSelect = { idx ->
                                    availableTabs.getOrNull(idx)?.let { nextTab ->
                                        selectedTab = nextTab
                                        webError = null
                                    }
                                },
                                height = 38.dp,
                                optionTestTag = { idx ->
                                    "plugin_auth_tab_${availableTabs[idx].name.lowercase()}"
                                },
                                modifier = Modifier.fillMaxWidth().testTag("plugin_auth_mode_segmented").automationTarget("servers.plugin.auth.mode_tabs"),
                            )
                        }

                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            MochiBlurCrossfade(
                                targetState = selectedTab ?: availableTabs.first(),
                                modifier = Modifier.fillMaxSize(),
                            ) { tab ->
                                when (tab) {
                                    PluginAuthTab.QR -> {
                                        PluginQrTabContent(
                                            pluginId = activePlugin.pluginId,
                                            pluginName = activePlugin.name,
                                            state = qrState,
                                            hint = activePlugin.authSpec.qrAuth?.hint,
                                            onRefreshQr = refreshQr,
                                        )
                                    }

                                    PluginAuthTab.WEB -> {
                                        val webSpec = activePlugin.authSpec.webAuth
                                        if (webSpec != null) {
                                            PluginWebViewAuthPane(
                                                pluginId = activePlugin.pluginId,
                                                spec = webSpec,
                                                isSubmitting = isWebSubmitting,
                                                errorMessage = webError,
                                                onCaptureCookies = { byDomain, rawHeader, sessionMetadata, onCaptureResult ->
                                                    coroutineScope.launch {
                                                        isWebSubmitting = true
                                                        webError = null
                                                        var loggedIn = false
                                                        try {
                                                            actions.onSubmitWebAuthCookies(
                                                                activePlugin.pluginId,
                                                                byDomain,
                                                                rawHeader,
                                                                sessionMetadata,
                                                            ).onSuccess { authState ->
                                                                onAuthChanged()
                                                                if (authState.loggedIn) {
                                                                    loggedIn = true
                                                                    toastController.showSuccess(webSuccessToast)
                                                                    onDismissRequest()
                                                                } else {
                                                                    webError = authState.message?.takeIf { it.isNotBlank() }
                                                                        ?: webVerifyFailedMsg
                                                                }
                                                            }.onFailure { err ->
                                                                webError = ErrorMessages.formatDetailLoadError(
                                                                    error = err,
                                                                    getString = { resId, args -> context.getString(resId, *args) },
                                                                )
                                                            }
                                                        } finally {
                                                            onCaptureResult(loggedIn)
                                                            isWebSubmitting = false
                                                        }
                                                    }
                                                },
                                                onMissingCookies = { webError = webMissingCookiesMsg },
                                            )
                                        }
                                    }

                                    PluginAuthTab.VARIABLES -> {
                                        PluginVariablesTabContent(
                                            pluginId = activePlugin.pluginId,
                                            specs = activePlugin.authSpec.userVariables,
                                            variableInputs = variableInputs,
                                            isLoading = isVarsLoading,
                                            onSaveUserVariables = actions.onSaveUserVariables,
                                            onAuthChanged = onAuthChanged,
                                            onDismissRequest = onDismissRequest,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        WeiloMochiConfirmationDialog(
            visible = showLogoutConfirm,
            onDismissRequest = { showLogoutConfirm = false },
            title = stringResource(R.string.plugin_auth_logout_confirm_title),
            message = stringResource(R.string.plugin_auth_logout_confirm_body, activePlugin.name),
            actions = listOf(
                weiloDialogAction(
                    label = stringResource(R.string.server_settings_cancel),
                    role = MochiDialogActionRole.Cancel,
                ),
                weiloDialogAction(
                    label = stringResource(R.string.plugin_auth_logout),
                    role = MochiDialogActionRole.Destructive,
                    onClick = {
                        showLogoutConfirm = false
                        coroutineScope.launch {
                            isLoggingOut = true
                            try {
                                actions.onLogout(activePlugin.pluginId).onSuccess {
                                    variableInputs.clear()
                                    toastController.showInfo(loggedOutToast)
                                    onAuthChanged()
                                }.onFailure { err ->
                                    val formatted = ErrorMessages.formatDetailLoadError(
                                        error = err,
                                        getString = { resId, args -> context.getString(resId, *args) },
                                    )
                                    toastController.showError(
                                        context.getString(R.string.plugin_auth_logout_failed_toast, formatted),
                                    )
                                }
                            } finally {
                                isLoggingOut = false
                            }
                        }
                    },
                ),
            ),
        )
    }
}

@Composable
private fun PluginAccountStatusCard(
    authState: PluginAuthState,
    supportsStatusRefresh: Boolean,
    canLogout: Boolean,
    isCheckingStatus: Boolean,
    isLoggingOut: Boolean,
    onRefreshStatus: () -> Unit,
    onRequestLogout: () -> Unit,
) {
    val colors = AmTheme.colors
    val successGreen = if (colors.isDark) WeiloSwitchGreenDark else WeiloSwitchGreenLight
    val account = authState.account
    val displayTitle = when {
        authState.loggedIn && !account?.nickname.isNullOrBlank() ->
            stringResource(R.string.plugin_auth_status_signed_in, account.nickname.orEmpty())
        authState.loggedIn -> stringResource(R.string.plugin_auth_status_signed_in_generic)
        else -> stringResource(R.string.plugin_auth_status_guest)
    }

    WeiloMochiListCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("plugin_auth_status_card"),
        showDividers = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val avatarUrl = account?.avatarUrl?.takeIf { it.isNotBlank() }
                if (avatarUrl != null) {
                    MochiFramedAvatar(size = 44.dp) {
                        AsyncImage(
                            model = avatarUrl,
                            contentDescription = account.nickname,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else if (authState.loggedIn && !account?.nickname.isNullOrBlank()) {
                    MochiAvatar(
                        initials = account.nickname.orEmpty().trim().take(1).uppercase(),
                        size = 44.dp,
                    )
                } else {
                    MochiFramedAvatar(size = 44.dp) {
                        WeiloMochiIcon(
                            spec = WeiloMochiIcons.PersonCircle,
                            selected = authState.loggedIn,
                            size = 24.dp,
                            tint = if (authState.loggedIn) successGreen else colors.labelSecondary,
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = displayTitle,
                            style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.labelPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        account?.vipLabel?.takeIf { it.isNotBlank() }?.let { vip ->
                            Box(
                                modifier = Modifier
                                    .clip(MochiCapsule)
                                    .background(colors.brandContainer, MochiCapsule)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = vip,
                                    style = AmTheme.typography.badgeMicro.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.brandText,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    val subtitle = authState.message?.takeIf { it.isNotBlank() }
                        ?: if (authState.loggedIn) {
                            stringResource(R.string.plugin_logged_in_badge)
                        } else {
                            stringResource(R.string.plugin_auth_status_guest_hint)
                        }
                    Text(
                        text = subtitle,
                        style = MochiTheme.textStyles.footnote,
                        color = if (authState.loggedIn) successGreen else colors.labelSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (supportsStatusRefresh || canLogout) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (supportsStatusRefresh) {
                        WeiloMochiButton(
                            onClick = onRefreshStatus,
                            enabled = !isCheckingStatus && !isLoggingOut,
                            loading = isCheckingStatus,
                            style = MochiButtonStyle.Tonal,
                            minHeight = 36.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("plugin_auth_verify_btn"),
                        ) {
                            Text(
                                text = stringResource(R.string.plugin_auth_refresh_status),
                                style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (canLogout) {
                        WeiloMochiButton(
                            onClick = onRequestLogout,
                            enabled = !isLoggingOut,
                            loading = isLoggingOut,
                            style = MochiButtonStyle.Tonal,
                            destructive = true,
                            minHeight = 36.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("plugin_auth_logout_btn"),
                        ) {
                            Text(
                                text = stringResource(R.string.plugin_auth_logout),
                                style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
