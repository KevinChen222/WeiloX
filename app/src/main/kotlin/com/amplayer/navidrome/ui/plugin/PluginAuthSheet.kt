package com.amplayer.navidrome.ui.plugin

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHost
import com.amplayer.navidrome.core.contextmenu.rememberAmContextMenuState
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButtonGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiConfirmationDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiProgressRing
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheet
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSwitch
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTextField
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloSwitchGreenDark
import com.amplayer.navidrome.core.designsystem.mochi.WeiloSwitchGreenLight
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiSheetBackgroundColor
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginQrStatus
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.ui.common.ArtworkSaveGuard
import com.amplayer.navidrome.ui.common.saveArtworkToGallery
import com.amplayer.navidrome.ui.settings.SettingsLiquidActionMenuRow
import com.amplayer.navidrome.ui.settings.buildSettingsLiquidMenuActions
import com.amplayer.navidrome.ui.settings.resolveSettingsLiquidMenuSelection
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

/**
 * Available authentication tabs dynamically rendered by [PluginAuthSheet] according to a plugin's
 * declared [PluginAuthSpec].
 */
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

internal const val MAX_CONSECUTIVE_QR_POLL_ERRORS: Int = 5

internal enum class QrPanelPhase {
    LOADING,
    WAITING,
    SCANNED,
    EXPIRED,
    AUTHORIZED,
    ERROR,
}

internal data class QrPanelState(
    val phase: QrPanelPhase = QrPanelPhase.LOADING,
    val qrUrl: String? = null,
    val message: String? = null,
    val remainingFraction: Float? = null,
    val scannedAccount: PluginAccountInfo? = null,
)

internal data class QrPollFailureStep(
    val consecutiveErrors: Int,
    val nextState: QrPanelState,
    val shouldStopPolling: Boolean,
)

/**
 * Pure transition helper for transient QR poll errors (e.g. brief socket freeze while switching to
 * an external app on the same phone to scan from gallery). Tolerates up to
 * [maxConsecutiveErrors] consecutive failures before entering [QrPanelPhase.ERROR].
 */
internal fun resolveQrPollFailureStep(
    currentState: QrPanelState,
    previousConsecutiveErrors: Int,
    errorMessage: String?,
    remainingFraction: Float?,
    maxConsecutiveErrors: Int = MAX_CONSECUTIVE_QR_POLL_ERRORS,
): QrPollFailureStep {
    val nextCount = previousConsecutiveErrors + 1
    return if (nextCount >= maxConsecutiveErrors) {
        QrPollFailureStep(
            consecutiveErrors = nextCount,
            nextState = currentState.copy(
                phase = QrPanelPhase.ERROR,
                message = errorMessage?.takeIf { it.isNotBlank() },
                remainingFraction = remainingFraction,
            ),
            shouldStopPolling = true,
        )
    } else {
        QrPollFailureStep(
            consecutiveErrors = nextCount,
            nextState = currentState.copy(remainingFraction = remainingFraction),
            shouldStopPolling = false,
        )
    }
}

internal fun shouldDimQrPlate(phase: QrPanelPhase): Boolean = when (phase) {
    QrPanelPhase.EXPIRED,
    QrPanelPhase.ERROR,
    QrPanelPhase.SCANNED,
    QrPanelPhase.AUTHORIZED,
    -> true
    QrPanelPhase.LOADING,
    QrPanelPhase.WAITING,
    -> false
}

internal fun shouldShowQrRefreshOverlay(phase: QrPanelPhase): Boolean =
    phase == QrPanelPhase.EXPIRED || phase == QrPanelPhase.ERROR

/**
 * 100% Mochi Compose 3-state plugin login sheet (`qrAuth` / `webAuth` / `userVariables`).
 *
 * Built exclusively with existing `third-party/mochi-compose` and `:core:designsystem-am/mochi/`
 * primitives (zero Material 3 widgets) and adapts automatically to Light, Dark, and OLED themes.
 */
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
    ) -> Result<PluginAuthState>,
    onLoadUserVariables: suspend (pluginId: String) -> Map<String, String>,
    onSaveUserVariables: suspend (pluginId: String, values: Map<String, String>) -> Result<PluginAuthState>,
    onRefreshAuthStatus: suspend (pluginId: String) -> Result<PluginAuthState>,
    onLogout: suspend (pluginId: String) -> Result<PluginAuthState>,
    onAuthChanged: () -> Unit = {},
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
    var isVarsLoading by remember(activePlugin.pluginId) { mutableStateOf(false) }
    var isVarsSaving by remember(activePlugin.pluginId) { mutableStateOf(false) }
    var varsFeedbackError by remember(activePlugin.pluginId) { mutableStateOf<String?>(null) }
    val variableInputs = remember(activePlugin.pluginId) { mutableStateMapOf<String, String>() }

    var qrReloadEpoch by remember(activePlugin.pluginId) { mutableIntStateOf(0) }
    var qrState by remember(activePlugin.pluginId) { mutableStateOf(QrPanelState()) }
    var isSavingQr by remember(activePlugin.pluginId) { mutableStateOf(false) }
    val qrSaveGuard = remember(activePlugin.pluginId) { ArtworkSaveGuard() }

    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val toastController = LocalWeiloToastController.current
    val colors = AmTheme.colors

    val qrSuccessToast = stringResource(R.string.plugin_auth_qr_authorized)
    val qrSavedToast = stringResource(R.string.plugin_auth_qr_saved_toast)
    val qrSaveFailedToast = stringResource(R.string.plugin_auth_qr_save_failed_toast)
    val webSuccessToast = stringResource(R.string.plugin_auth_web_captured)
    val webMissingCookiesMsg = stringResource(R.string.plugin_auth_web_missing_cookies)
    val varsSavedToast = stringResource(R.string.plugin_auth_vars_saved)
    val varsClearedToast = stringResource(R.string.plugin_auth_vars_cleared)
    val loggedOutToast = stringResource(R.string.plugin_auth_logged_out)

    // Load saved userVariables when sheet opens for this plugin.
    LaunchedEffect(visible, activePlugin.pluginId, activePlugin.authSpec.hasUserVariables) {
        if (!visible || !activePlugin.authSpec.hasUserVariables) return@LaunchedEffect
        isVarsLoading = true
        varsFeedbackError = null
        try {
            val saved = onLoadUserVariables(activePlugin.pluginId)
            variableInputs.clear()
            activePlugin.authSpec.userVariables.forEach { spec ->
                variableInputs[spec.key] = saved[spec.key].orEmpty()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep empty editable fields on transient read failure.
        } finally {
            isVarsLoading = false
        }
    }

    // Drive QR creation & polling strictly while sheet is visible and QR tab is selected.
    LaunchedEffect(visible, selectedTab, activePlugin.pluginId, qrReloadEpoch) {
        val qrSpec = activePlugin.authSpec.qrAuth
        if (!visible || selectedTab != PluginAuthTab.QR || qrSpec == null) return@LaunchedEffect
        qrState = QrPanelState(phase = QrPanelPhase.LOADING)
        val sessionResult = try {
            onStartQrLogin(activePlugin.pluginId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(error)
        }
        val session = sessionResult.getOrElse { error ->
            qrState = QrPanelState(
                phase = QrPanelPhase.ERROR,
                message = error.message?.takeIf { it.isNotBlank() },
            )
            return@LaunchedEffect
        }

        val startedAtMs = System.currentTimeMillis()
        val totalWindowMs = session.expiresInSec?.takeIf { it > 0 }?.times(1_000L)
        val pollIntervalMs = qrSpec.pollIntervalMs.coerceAtLeast(1_000L)
        qrState = QrPanelState(
            phase = QrPanelPhase.WAITING,
            qrUrl = session.qrUrl,
            remainingFraction = if (totalWindowMs != null) 1f else null,
        )

        var consecutiveErrors = 0
        var pollImmediatelyOnNextIteration = false

        while (true) {
            if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                lifecycleOwner.lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
                pollImmediatelyOnNextIteration = true
            }
            if (!pollImmediatelyOnNextIteration) {
                delay(pollIntervalMs)
                if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    lifecycleOwner.lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
                }
            }
            pollImmediatelyOnNextIteration = false

            val elapsedMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
            val remainingFrac = totalWindowMs?.let { total ->
                (1f - elapsedMs.toFloat() / total.toFloat()).coerceIn(0f, 1f)
            }
            val pollResult = try {
                onPollQrLogin(activePlugin.pluginId, session.key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Result.failure(error)
            }

            val poll = pollResult.getOrElse { error ->
                val step = resolveQrPollFailureStep(
                    currentState = qrState,
                    previousConsecutiveErrors = consecutiveErrors,
                    errorMessage = error.message,
                    remainingFraction = remainingFrac,
                )
                consecutiveErrors = step.consecutiveErrors
                qrState = step.nextState
                if (step.shouldStopPolling) {
                    return@LaunchedEffect
                }
                continue
            }

            consecutiveErrors = 0
            when (poll.status) {
                PluginQrStatus.WAITING -> {
                    qrState = qrState.copy(
                        phase = QrPanelPhase.WAITING,
                        message = poll.message,
                        remainingFraction = remainingFrac,
                    )
                }

                PluginQrStatus.SCANNED -> {
                    qrState = qrState.copy(
                        phase = QrPanelPhase.SCANNED,
                        message = poll.message,
                        remainingFraction = remainingFrac,
                        scannedAccount = poll.account ?: qrState.scannedAccount,
                    )
                }

                PluginQrStatus.EXPIRED -> {
                    qrState = qrState.copy(
                        phase = QrPanelPhase.EXPIRED,
                        message = poll.message,
                        remainingFraction = 0f,
                    )
                    return@LaunchedEffect
                }

                PluginQrStatus.AUTHORIZED -> {
                    qrState = qrState.copy(
                        phase = QrPanelPhase.AUTHORIZED,
                        message = poll.message,
                        remainingFraction = 1f,
                        scannedAccount = poll.account ?: qrState.scannedAccount,
                    )
                    toastController.showSuccess(qrSuccessToast)
                    onAuthChanged()
                    delay(700L)
                    onDismissRequest()
                    return@LaunchedEffect
                }

                PluginQrStatus.ERROR -> {
                    qrState = qrState.copy(
                        phase = QrPanelPhase.ERROR,
                        message = poll.message,
                        remainingFraction = remainingFrac,
                    )
                    return@LaunchedEffect
                }
            }
        }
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
                modifier = Modifier.testTag("plugin_auth_close_btn"),
            ) {
                WeiloMochiIcon(
                    spec = WeiloMochiIcons.Close,
                    size = 18.dp,
                    tint = colors.labelPrimary,
                    contentDescription = stringResource(R.string.plugin_auth_close),
                )
            }
        },
        actions = {
            MochiBarButton(
                text = stringResource(R.string.plugin_auth_done),
                onClick = onDismissRequest,
                modifier = Modifier.testTag("plugin_auth_done_btn"),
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
                .testTag("plugin_auth_sheet"),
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
                            onRefreshAuthStatus(activePlugin.pluginId).onSuccess {
                                onAuthChanged()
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
                                varsFeedbackError = null
                            }
                        },
                        height = 38.dp,
                        optionTestTag = { idx ->
                            "plugin_auth_tab_${availableTabs[idx].name.lowercase()}"
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("plugin_auth_mode_segmented"),
                    )
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    MochiBlurCrossfade(
                        targetState = selectedTab ?: availableTabs.first(),
                        modifier = Modifier.fillMaxSize(),
                    ) { tab ->
                        when (tab) {
                            PluginAuthTab.QR -> {
                                PluginQrAuthPane(
                                    state = qrState,
                                    hint = activePlugin.authSpec.qrAuth?.hint,
                                    isSavingQr = isSavingQr,
                                    onRefreshQr = { qrReloadEpoch += 1 },
                                    onSaveQr = {
                                        val targetUrl = qrState.qrUrl ?: return@PluginQrAuthPane
                                        if (!qrSaveGuard.tryBegin()) return@PluginQrAuthPane
                                        isSavingQr = true
                                        coroutineScope.launch {
                                            try {
                                                val bitmap = withContext(Dispatchers.Default) {
                                                    renderQrCodeToBitmap(targetUrl)
                                                }
                                                val saved = if (bitmap != null) {
                                                    try {
                                                        saveArtworkToGallery(
                                                            context = context,
                                                            originalBytes = null,
                                                            fallbackBitmap = bitmap,
                                                            title = "${activePlugin.name}_QR",
                                                        )
                                                    } finally {
                                                        bitmap.recycle()
                                                    }
                                                } else {
                                                    false
                                                }
                                                if (saved) {
                                                    toastController.showSuccess(qrSavedToast)
                                                } else {
                                                    toastController.showError(qrSaveFailedToast)
                                                }
                                            } finally {
                                                isSavingQr = false
                                                qrSaveGuard.finish()
                                            }
                                        }
                                    },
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
                                        onCaptureCookies = { byDomain, rawHeader ->
                                            coroutineScope.launch {
                                                isWebSubmitting = true
                                                webError = null
                                                try {
                                                    val res = onSubmitWebAuthCookies(
                                                        activePlugin.pluginId,
                                                        byDomain,
                                                        rawHeader,
                                                    )
                                                    res.onSuccess { authState ->
                                                        onAuthChanged()
                                                        if (authState.loggedIn) {
                                                            toastController.showSuccess(webSuccessToast)
                                                            onDismissRequest()
                                                        } else {
                                                            webError = authState.message?.takeIf { it.isNotBlank() }
                                                                ?: webMissingCookiesMsg
                                                        }
                                                    }.onFailure { err ->
                                                        webError = err.message?.takeIf { it.isNotBlank() }
                                                            ?: webMissingCookiesMsg
                                                    }
                                                } finally {
                                                    isWebSubmitting = false
                                                }
                                            }
                                        },
                                        onMissingCookies = {
                                            webError = webMissingCookiesMsg
                                        },
                                    )
                                }
                            }

                            PluginAuthTab.VARIABLES -> {
                                PluginUserVariablesPane(
                                    specs = activePlugin.authSpec.userVariables,
                                    values = variableInputs,
                                    isLoading = isVarsLoading,
                                    isSaving = isVarsSaving,
                                    errorMessage = varsFeedbackError,
                                    onValueChange = { key, next ->
                                        variableInputs[key] = next
                                        varsFeedbackError = null
                                    },
                                    onSave = {
                                        if (isVarsSaving) return@PluginUserVariablesPane
                                        coroutineScope.launch {
                                            isVarsSaving = true
                                            varsFeedbackError = null
                                            try {
                                                val payload = activePlugin.authSpec.userVariables.associate { spec ->
                                                    spec.key to normalizeVariableValueForSave(spec, variableInputs[spec.key])
                                                }
                                                val res = onSaveUserVariables(activePlugin.pluginId, payload)
                                                res.onSuccess {
                                                    toastController.showSuccess(varsSavedToast)
                                                    onAuthChanged()
                                                    onDismissRequest()
                                                }.onFailure { err ->
                                                    varsFeedbackError = err.message?.takeIf { it.isNotBlank() }
                                                        ?: err.javaClass.simpleName
                                                }
                                            } finally {
                                                isVarsSaving = false
                                            }
                                        }
                                    },
                                    onClear = {
                                        if (isVarsSaving) return@PluginUserVariablesPane
                                        coroutineScope.launch {
                                            isVarsSaving = true
                                            varsFeedbackError = null
                                            try {
                                                activePlugin.authSpec.userVariables.forEach { spec ->
                                                    variableInputs[spec.key] = ""
                                                }
                                                onSaveUserVariables(activePlugin.pluginId, emptyMap()).onSuccess {
                                                    toastController.showInfo(varsClearedToast)
                                                    onAuthChanged()
                                                }.onFailure { err ->
                                                    varsFeedbackError = err.message
                                                }
                                            } finally {
                                                isVarsSaving = false
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        }
        }

        // Compose logout confirmation inside MochiSheet so InWindowOverlay chains the full
        // sheet surface (header + background + cards) rather than falling back to Layer-0 Browse.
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
                                onLogout(activePlugin.pluginId).onSuccess {
                                    variableInputs.clear()
                                    toastController.showInfo(loggedOutToast)
                                    onAuthChanged()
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

@Composable
private fun PluginQrAuthPane(
    state: QrPanelState,
    hint: String?,
    isSavingQr: Boolean,
    onRefreshQr: () -> Unit,
    onSaveQr: () -> Unit,
) {
    val colors = AmTheme.colors
    val successGreen = if (colors.isDark) WeiloSwitchGreenDark else WeiloSwitchGreenLight
    val scrollState = rememberScrollState()
    val scannedNickname = state.scannedAccount?.nickname?.takeIf { it.isNotBlank() }
    val scannedAvatarUrl = state.scannedAccount?.avatarUrl?.takeIf { it.isNotBlank() }
    val scannedPrompt = if (scannedNickname != null) {
        stringResource(R.string.plugin_auth_qr_scanned_as, scannedNickname)
    } else {
        stringResource(R.string.plugin_auth_qr_scanned)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .testTag("plugin_auth_qr_pane"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        WeiloMochiListCard(
            modifier = Modifier.fillMaxWidth(),
            showDividers = false,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when {
                    state.qrUrl != null -> {
                        val showRefreshOverlay = shouldShowQrRefreshOverlay(state.phase)
                        val isScanned = state.phase == QrPanelPhase.SCANNED
                        val isAuthorized = state.phase == QrPanelPhase.AUTHORIZED
                        PluginQrCodeCanvas(
                            qrUrl = state.qrUrl,
                            dimmed = shouldDimQrPlate(state.phase),
                            modifier = Modifier.testTag("plugin_auth_qr_image"),
                            overlayContent = when {
                                showRefreshOverlay -> {
                                    {
                                        WeiloMochiButton(
                                            onClick = onRefreshQr,
                                            style = MochiButtonStyle.Filled,
                                            minHeight = 38.dp,
                                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                            modifier = Modifier.testTag("plugin_auth_qr_overlay_refresh_btn"),
                                        ) {
                                            Text(
                                                text = stringResource(R.string.plugin_auth_qr_refresh),
                                                style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.SemiBold),
                                                color = Color.White,
                                            )
                                        }
                                    }
                                }

                                isScanned || isAuthorized -> {
                                    {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            if (scannedAvatarUrl != null) {
                                                MochiFramedAvatar(size = 56.dp) {
                                                    AsyncImage(
                                                        model = scannedAvatarUrl,
                                                        contentDescription = scannedNickname,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier.fillMaxSize(),
                                                    )
                                                }
                                            } else {
                                                WeiloMochiIcon(
                                                    spec = WeiloMochiIcons.CheckmarkCircle,
                                                    selected = true,
                                                    size = 54.dp,
                                                    tint = successGreen,
                                                )
                                            }
                                            if (scannedNickname != null) {
                                                Text(
                                                    text = scannedNickname,
                                                    style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.SemiBold),
                                                    color = Color.White,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }

                                else -> null
                            },
                        )
                    }

                    state.phase == QrPanelPhase.LOADING -> {
                        Box(
                            modifier = Modifier.size(216.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            WeiloMochiProgressRing(
                                progress = null,
                                size = 40.dp,
                                strokeWidth = 3.5.dp,
                            )
                        }
                    }

                    else -> {
                        Box(
                            modifier = Modifier.size(160.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            WeiloMochiIcon(
                                spec = WeiloMochiIcons.AlertCircle,
                                selected = true,
                                size = 48.dp,
                                tint = colors.destructive,
                            )
                        }
                    }
                }

                // Live status indicator row with MochiProgressRing
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (state.phase) {
                        QrPanelPhase.LOADING -> {
                            WeiloMochiActivityIndicator(size = 18.dp, color = colors.brandPrimary)
                            Text(
                                text = stringResource(R.string.plugin_auth_qr_loading),
                                style = MochiTheme.textStyles.subhead,
                                color = colors.labelSecondary,
                            )
                        }

                        QrPanelPhase.WAITING -> {
                            WeiloMochiProgressRing(
                                progress = state.remainingFraction,
                                size = 20.dp,
                                strokeWidth = 2.5.dp,
                            )
                            Text(
                                text = state.message?.takeIf { it.isNotBlank() }
                                    ?: hint?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.plugin_auth_qr_waiting),
                                style = MochiTheme.textStyles.subhead.copy(textAlign = TextAlign.Center),
                                color = colors.labelPrimary,
                            )
                        }

                        QrPanelPhase.SCANNED -> {
                            WeiloMochiProgressRing(
                                progress = null,
                                size = 20.dp,
                                strokeWidth = 2.5.dp,
                                color = successGreen,
                            )
                            Text(
                                text = state.message?.takeIf { it.isNotBlank() }
                                    ?: scannedPrompt,
                                style = MochiTheme.textStyles.subhead.copy(
                                    fontWeight = FontWeight.Medium,
                                    textAlign = TextAlign.Center,
                                ),
                                color = successGreen,
                            )
                        }

                        QrPanelPhase.AUTHORIZED -> {
                            WeiloMochiIcon(
                                spec = WeiloMochiIcons.CheckmarkCircle,
                                selected = true,
                                size = 20.dp,
                                tint = successGreen,
                            )
                            Text(
                                text = stringResource(R.string.plugin_auth_qr_authorized),
                                style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.SemiBold),
                                color = successGreen,
                            )
                        }

                        QrPanelPhase.EXPIRED -> {
                            WeiloMochiIcon(
                                spec = WeiloMochiIcons.Warning,
                                selected = true,
                                size = 20.dp,
                                tint = colors.brandPrimary,
                            )
                            Text(
                                text = state.message?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.plugin_auth_qr_expired),
                                style = MochiTheme.textStyles.subhead,
                                color = colors.labelSecondary,
                            )
                        }

                        QrPanelPhase.ERROR -> {
                            WeiloMochiIcon(
                                spec = WeiloMochiIcons.AlertCircle,
                                selected = true,
                                size = 20.dp,
                                tint = colors.destructive,
                            )
                            Text(
                                text = state.message?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.plugin_auth_qr_error),
                                style = MochiTheme.textStyles.subhead.copy(textAlign = TextAlign.Center),
                                color = colors.destructive,
                            )
                        }
                    }
                }

                val canSaveQr = state.qrUrl != null &&
                    (state.phase == QrPanelPhase.WAITING || state.phase == QrPanelPhase.SCANNED)
                WeiloMochiButtonGroup(
                    modifier = Modifier.fillMaxWidth(),
                    spacing = 8.dp,
                ) {
                    WeiloMochiButton(
                        onClick = onSaveQr,
                        enabled = canSaveQr && !isSavingQr,
                        loading = isSavingQr,
                        style = MochiButtonStyle.Tonal,
                        minHeight = 42.dp,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("plugin_auth_qr_save_btn"),
                    ) {
                        WeiloMochiIcon(
                            spec = WeiloMochiIcons.Download,
                            size = 15.dp,
                        )
                        Text(
                            text = stringResource(R.string.plugin_auth_qr_save),
                            style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    WeiloMochiButton(
                        onClick = onRefreshQr,
                        enabled = state.phase != QrPanelPhase.LOADING && state.phase != QrPanelPhase.AUTHORIZED,
                        style = MochiButtonStyle.Tonal,
                        minHeight = 42.dp,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("plugin_auth_qr_refresh_btn"),
                    ) {
                        WeiloMochiIcon(
                            spec = WeiloMochiIcons.Reload,
                            size = 15.dp,
                        )
                        Text(
                            text = stringResource(R.string.plugin_auth_qr_refresh),
                            style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        if (state.phase == QrPanelPhase.SCANNED) {
            WeiloMochiTipBanner(
                title = scannedPrompt,
                tone = WeiloTipBannerTone.Success,
            )
        } else if (state.phase == QrPanelPhase.ERROR) {
            WeiloMochiTipBanner(
                title = stringResource(R.string.plugin_auth_qr_error),
                message = state.message,
                tone = WeiloTipBannerTone.Error,
                actionLabel = stringResource(R.string.plugin_auth_qr_refresh),
                onAction = onRefreshQr,
            )
        }

        Text(
            text = stringResource(R.string.plugin_auth_qr_security_note),
            style = AmTheme.typography.caption1.copy(textAlign = TextAlign.Center),
            color = colors.labelSecondary,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun PluginUserVariablesPane(
    specs: List<PluginUserVariableSpec>,
    values: Map<String, String>,
    isLoading: Boolean,
    isSaving: Boolean,
    errorMessage: String?,
    onValueChange: (key: String, value: String) -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    val selectPlaceholder = stringResource(R.string.plugin_var_select_placeholder)
    val checkmarkIcon = WeiloMochiIcons.checkmark()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .testTag("plugin_auth_vars_pane"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 32.dp),
                contentAlignment = Alignment.Center,
            ) {
                WeiloMochiActivityIndicator(size = 24.dp, color = colors.brandPrimary)
            }
        } else {
            WeiloMochiListCard(
                modifier = Modifier.fillMaxWidth(),
                showDividers = false,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    specs.forEach { spec ->
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            when (spec.effectiveType) {
                                PluginVariableType.BOOLEAN -> {
                                    val checked = normalizeBooleanVariableValue(values[spec.key])
                                    val toggleInteraction = remember(spec.key) { MutableInteractionSource() }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("plugin_var_switch_${spec.key}")
                                            .toggleable(
                                                value = checked,
                                                enabled = !isSaving,
                                                interactionSource = toggleInteraction,
                                                indication = null,
                                                role = Role.Switch,
                                                onValueChange = { next ->
                                                    onValueChange(spec.key, formatBooleanVariableValue(next))
                                                },
                                            )
                                            .padding(vertical = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(end = 12.dp),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = spec.name,
                                                style = MochiTheme.textStyles.body,
                                                color = colors.labelPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            spec.hint?.takeIf { it.isNotBlank() }?.let { hintText ->
                                                Text(
                                                    text = hintText,
                                                    style = AmTheme.typography.caption1,
                                                    color = colors.labelSecondary,
                                                    maxLines = 3,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        WeiloMochiSwitch(
                                            checked = checked,
                                            onCheckedChange = { next ->
                                                onValueChange(spec.key, formatBooleanVariableValue(next))
                                            },
                                            enabled = !isSaving,
                                            modifier = Modifier.clearAndSetSemantics {},
                                        )
                                    }
                                }

                                PluginVariableType.SELECT -> {
                                    val rawValue = values[spec.key].orEmpty()
                                    val matchedOption = remember(spec.options, rawValue) {
                                        spec.options.firstOrNull { it.value == rawValue }
                                    }
                                    val displayValue = remember(spec, rawValue, selectPlaceholder) {
                                        resolveSelectVariableRowValue(spec, rawValue, selectPlaceholder)
                                    }
                                    val menuActions = remember(spec.options, matchedOption, checkmarkIcon) {
                                        buildSettingsLiquidMenuActions(
                                            options = spec.options,
                                            current = matchedOption,
                                            label = { it?.label.orEmpty() },
                                            optionTestTag = { opt -> "plugin_var_opt_${spec.key}_${opt?.value.orEmpty()}" },
                                            selectedIcon = checkmarkIcon,
                                        )
                                    }
                                    SettingsLiquidActionMenuRow(
                                        title = spec.name,
                                        currentValue = displayValue,
                                        actions = menuActions,
                                        onAction = { action ->
                                            val chosen = resolveSettingsLiquidMenuSelection(spec.options, action.id)
                                            if (chosen != null) {
                                                onValueChange(spec.key, chosen.value)
                                            }
                                        },
                                        rowTestTag = "plugin_var_select_${spec.key}",
                                        triggerTestTag = "plugin_var_select_trigger_${spec.key}",
                                        anchorId = "plugin_var_select_${spec.key}",
                                        enabled = !isSaving,
                                    )
                                    spec.hint?.takeIf { it.isNotBlank() }?.let { hintText ->
                                        Text(
                                            text = hintText,
                                            style = AmTheme.typography.caption1,
                                            color = colors.labelSecondary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }

                                PluginVariableType.PASSWORD -> {
                                    WeiloMochiTextField(
                                        value = values[spec.key].orEmpty(),
                                        onValueChange = { next -> onValueChange(spec.key, next) },
                                        label = spec.name,
                                        placeholder = spec.hint.orEmpty(),
                                        secure = true,
                                        singleLine = true,
                                        maxLines = 1,
                                        enabled = !isSaving,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("plugin_var_field_${spec.key}"),
                                    )
                                }

                                PluginVariableType.TEXT -> {
                                    val isMultiline = isLikelyLongField(spec)
                                    WeiloMochiTextField(
                                        value = values[spec.key].orEmpty(),
                                        onValueChange = { next -> onValueChange(spec.key, next) },
                                        label = spec.name,
                                        placeholder = spec.hint.orEmpty(),
                                        secure = false,
                                        singleLine = !isMultiline,
                                        maxLines = if (isMultiline) 4 else 1,
                                        enabled = !isSaving,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("plugin_var_field_${spec.key}"),
                                    )
                                }
                            }

                            spec.safeHelpUrl?.let { safeUrl ->
                                val hostLabel = remember(safeUrl) { extractHelpLinkDisplayHost(safeUrl) }
                                val helpInteraction = remember(spec.key, safeUrl) { MutableInteractionSource() }
                                Row(
                                    modifier = Modifier
                                        .clip(MochiCapsule)
                                        .clickable(
                                            interactionSource = helpInteraction,
                                            indication = null,
                                            role = Role.Button,
                                            onClick = {
                                                runCatching {
                                                    context.startActivity(
                                                        Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)),
                                                    )
                                                }
                                            },
                                        )
                                        .padding(vertical = 2.dp)
                                        .testTag("plugin_var_help_${spec.key}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    WeiloMochiIcon(
                                        spec = WeiloMochiIcons.Link,
                                        tint = colors.brandText,
                                        size = 13.dp,
                                    )
                                    Text(
                                        text = stringResource(R.string.plugin_var_help_link, hostLabel),
                                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                                        color = colors.brandText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                WeiloMochiTipBanner(
                    title = errorMessage,
                    tone = WeiloTipBannerTone.Error,
                )
            }

            WeiloMochiButton(
                onClick = onSave,
                enabled = !isSaving,
                loading = isSaving,
                style = MochiButtonStyle.Filled,
                hapticOnClick = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("plugin_auth_vars_save_btn"),
            ) {
                Text(
                    text = stringResource(R.string.plugin_auth_vars_save),
                    style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                )
            }

            WeiloMochiButton(
                onClick = onClear,
                enabled = !isSaving && values.values.any { it.isNotBlank() },
                style = MochiButtonStyle.Tonal,
                destructive = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("plugin_auth_vars_clear_btn"),
            ) {
                Text(
                    text = stringResource(R.string.plugin_auth_vars_clear),
                    style = MochiTheme.textStyles.subhead.copy(fontWeight = FontWeight.SemiBold),
                )
            }

            Text(
                text = stringResource(R.string.plugin_auth_vars_security_hint),
                style = AmTheme.typography.caption1,
                color = colors.labelSecondary,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

internal fun normalizeBooleanVariableValue(raw: String?): Boolean {
    val cleaned = raw?.trim()?.lowercase(Locale.ROOT) ?: return false
    return cleaned == "true" || cleaned == "1" || cleaned == "yes" || cleaned == "on"
}

internal fun formatBooleanVariableValue(checked: Boolean): String =
    if (checked) "true" else "false"

internal fun normalizeVariableValueForSave(
    spec: PluginUserVariableSpec,
    raw: String?,
): String = when (spec.effectiveType) {
    PluginVariableType.BOOLEAN -> formatBooleanVariableValue(normalizeBooleanVariableValue(raw))
    PluginVariableType.TEXT,
    PluginVariableType.PASSWORD,
    PluginVariableType.SELECT,
    -> raw.orEmpty().trim()
}

internal fun resolveSelectVariableDisplayValue(
    spec: PluginUserVariableSpec,
    rawValue: String?,
): String? {
    val trimmed = rawValue?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return spec.options.firstOrNull { it.value == trimmed }?.label ?: trimmed
}

internal fun resolveSelectVariableRowValue(
    spec: PluginUserVariableSpec,
    rawValue: String?,
    placeholder: String,
): String = resolveSelectVariableDisplayValue(spec, rawValue) ?: placeholder

internal fun extractHelpLinkDisplayHost(safeUrl: String): String {
    val host = runCatching { URI(safeUrl).host }.getOrNull()?.trim()
    return if (!host.isNullOrBlank()) host else safeUrl.removePrefix("https://").substringBefore('/')
}

private fun isLikelyLongField(spec: PluginUserVariableSpec): Boolean {
    val keyLower = spec.key.lowercase()
    val nameLower = spec.name.lowercase()
    return "cookie" in keyLower || "cookie" in nameLower || "header" in keyLower || "json" in keyLower
}
