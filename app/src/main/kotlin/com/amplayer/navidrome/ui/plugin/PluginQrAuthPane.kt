package com.amplayer.navidrome.ui.plugin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButtonGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiProgressRing
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloSwitchGreenDark
import com.amplayer.navidrome.core.designsystem.mochi.WeiloSwitchGreenLight
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginQrAuthSpec
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginQrStatus
import com.amplayer.navidrome.ui.common.ArtworkSaveGuard
import com.amplayer.navidrome.ui.common.saveArtworkToGallery
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiFramedAvatar
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme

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
 * Drives a single QR login session lifecycle using a monotonic clock ([monotonicClockMs]) so
 * wall-clock adjustments cannot skew countdown progress, and terminates polling as
 * [QrPanelPhase.EXPIRED] once `elapsedMs >= totalWindowMs` even if the plugin keeps returning
 * [PluginQrStatus.WAITING] or [PluginQrStatus.SCANNED].
 */
internal suspend fun runPluginQrPollingSession(
    pluginId: String,
    qrSpec: PluginQrAuthSpec,
    onStartQrLogin: suspend (pluginId: String) -> Result<PluginQrSession>,
    onPollQrLogin: suspend (pluginId: String, key: String) -> Result<PluginQrPollResult>,
    onStateChanged: (QrPanelState) -> Unit,
    onAuthorized: suspend () -> Unit,
    monotonicClockMs: () -> Long = SystemClock::elapsedRealtime,
    isLifecycleStarted: () -> Boolean = { true },
    awaitLifecycleStarted: suspend () -> Unit = {},
) {
    var currentState = QrPanelState(phase = QrPanelPhase.LOADING)
    onStateChanged(currentState)

    val sessionResult = try {
        onStartQrLogin(pluginId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }
    val session = sessionResult.getOrElse { error ->
        onStateChanged(
            QrPanelState(
                phase = QrPanelPhase.ERROR,
                message = error.message?.takeIf { it.isNotBlank() },
            ),
        )
        return
    }

    val startedAtMs = monotonicClockMs()
    val totalWindowMs = session.expiresInSec?.takeIf { it > 0 }?.times(1_000L)
    val pollIntervalMs = qrSpec.pollIntervalMs.coerceAtLeast(1_000L)
    currentState = QrPanelState(
        phase = QrPanelPhase.WAITING,
        qrUrl = session.qrUrl,
        remainingFraction = if (totalWindowMs != null) 1f else null,
    )
    onStateChanged(currentState)

    var consecutiveErrors = 0
    var pollImmediatelyOnNextIteration = false

    while (true) {
        if (!isLifecycleStarted()) {
            awaitLifecycleStarted()
            pollImmediatelyOnNextIteration = true
        }
        val resumedFromBackground = pollImmediatelyOnNextIteration
        if (!pollImmediatelyOnNextIteration) {
            delay(pollIntervalMs)
            if (!isLifecycleStarted()) {
                awaitLifecycleStarted()
            }
        }
        pollImmediatelyOnNextIteration = false

        val elapsedMs = (monotonicClockMs() - startedAtMs).coerceAtLeast(0L)
        if (!resumedFromBackground && totalWindowMs != null && elapsedMs >= totalWindowMs) {
            currentState = currentState.copy(
                phase = QrPanelPhase.EXPIRED,
                remainingFraction = 0f,
            )
            onStateChanged(currentState)
            return
        }

        val remainingFrac = totalWindowMs?.let { total ->
            (1f - elapsedMs.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        }
        val pollResult = try {
            onPollQrLogin(pluginId, session.key)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(error)
        }

        val postPollElapsedMs = (monotonicClockMs() - startedAtMs).coerceAtLeast(0L)
        val windowExpired = totalWindowMs != null && postPollElapsedMs >= totalWindowMs

        val poll = pollResult.getOrElse { error ->
            if (windowExpired) {
                currentState = currentState.copy(
                    phase = QrPanelPhase.EXPIRED,
                    remainingFraction = 0f,
                )
                onStateChanged(currentState)
                return
            }
            val step = resolveQrPollFailureStep(
                currentState = currentState,
                previousConsecutiveErrors = consecutiveErrors,
                errorMessage = error.message,
                remainingFraction = remainingFrac,
            )
            consecutiveErrors = step.consecutiveErrors
            currentState = step.nextState
            onStateChanged(currentState)
            if (step.shouldStopPolling) {
                return
            }
            continue
        }

        consecutiveErrors = 0
        when (poll.status) {
            PluginQrStatus.WAITING -> {
                if (windowExpired) {
                    currentState = currentState.copy(
                        phase = QrPanelPhase.EXPIRED,
                        remainingFraction = 0f,
                    )
                    onStateChanged(currentState)
                    return
                }
                currentState = currentState.copy(
                    phase = QrPanelPhase.WAITING,
                    message = poll.message,
                    remainingFraction = remainingFrac,
                )
                onStateChanged(currentState)
            }

            PluginQrStatus.SCANNED -> {
                if (windowExpired) {
                    currentState = currentState.copy(
                        phase = QrPanelPhase.EXPIRED,
                        remainingFraction = 0f,
                        scannedAccount = poll.account ?: currentState.scannedAccount,
                    )
                    onStateChanged(currentState)
                    return
                }
                currentState = currentState.copy(
                    phase = QrPanelPhase.SCANNED,
                    message = poll.message,
                    remainingFraction = remainingFrac,
                    scannedAccount = poll.account ?: currentState.scannedAccount,
                )
                onStateChanged(currentState)
            }

            PluginQrStatus.EXPIRED -> {
                currentState = currentState.copy(
                    phase = QrPanelPhase.EXPIRED,
                    message = poll.message,
                    remainingFraction = 0f,
                )
                onStateChanged(currentState)
                return
            }

            PluginQrStatus.AUTHORIZED -> {
                currentState = currentState.copy(
                    phase = QrPanelPhase.AUTHORIZED,
                    message = poll.message,
                    remainingFraction = 1f,
                    scannedAccount = poll.account ?: currentState.scannedAccount,
                )
                onStateChanged(currentState)
                onAuthorized()
                return
            }

            PluginQrStatus.ERROR -> {
                currentState = currentState.copy(
                    phase = QrPanelPhase.ERROR,
                    message = poll.message,
                    remainingFraction = remainingFrac,
                )
                onStateChanged(currentState)
                return
            }
        }
    }
}

@Composable
internal fun rememberPluginQrSessionController(
    visible: Boolean,
    isQrTabSelected: Boolean,
    pluginId: String,
    qrSpec: PluginQrAuthSpec?,
    onStartQrLogin: suspend (pluginId: String) -> Result<PluginQrSession>,
    onPollQrLogin: suspend (pluginId: String, key: String) -> Result<PluginQrPollResult>,
    onAuthChanged: () -> Unit,
    onDismissRequest: () -> Unit,
): Pair<QrPanelState, () -> Unit> {
    var qrReloadEpoch by remember(pluginId) { mutableIntStateOf(0) }
    var qrState by remember(pluginId) { mutableStateOf(QrPanelState()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val toastController = LocalWeiloToastController.current
    val qrSuccessToast = stringResource(R.string.plugin_auth_qr_authorized)

    LaunchedEffect(visible, isQrTabSelected, pluginId, qrReloadEpoch) {
        if (!visible || !isQrTabSelected || qrSpec == null) return@LaunchedEffect
        runPluginQrPollingSession(
            pluginId = pluginId,
            qrSpec = qrSpec,
            onStartQrLogin = onStartQrLogin,
            onPollQrLogin = onPollQrLogin,
            onStateChanged = { next -> qrState = next },
            onAuthorized = {
                toastController.showSuccess(qrSuccessToast)
                onAuthChanged()
                delay(700L)
                onDismissRequest()
            },
            isLifecycleStarted = {
                lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            },
            awaitLifecycleStarted = {
                lifecycleOwner.lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
            },
        )
    }
    return qrState to { qrReloadEpoch += 1 }
}

@Composable
internal fun PluginQrTabContent(
    pluginId: String,
    pluginName: String,
    state: QrPanelState,
    hint: String?,
    onRefreshQr: () -> Unit,
) {
    var isSavingQr by remember(pluginId) { mutableStateOf(false) }
    val qrSaveGuard = remember(pluginId) { ArtworkSaveGuard() }
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val qrSavedToast = stringResource(R.string.plugin_auth_qr_saved_toast)
    val qrSaveFailedToast = stringResource(R.string.plugin_auth_qr_save_failed_toast)

    PluginQrAuthPane(
        state = state,
        hint = hint,
        isSavingQr = isSavingQr,
        onRefreshQr = onRefreshQr,
        onSaveQr = {
            val targetUrl = state.qrUrl ?: return@PluginQrAuthPane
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
                                title = "${pluginName}_QR",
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

@Composable
internal fun PluginQrAuthPane(
    state: QrPanelState,
    hint: String?,
    isSavingQr: Boolean,
    onRefreshQr: () -> Unit,
    onSaveQr: () -> Unit,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val successGreen = if (colors.isDark) WeiloSwitchGreenDark else WeiloSwitchGreenLight
    val scrollState = rememberScrollState()
    RegisterAutomationScrollContainer("servers.plugin.auth.qr.scroll", scrollState = scrollState)
    val copiedToast = stringResource(R.string.plugin_qr_copied_toast)
    val openFailedToast = stringResource(R.string.plugin_qr_open_link_failed_toast)
    val qrClipboardLabel = stringResource(R.string.plugin_qr_login_cd)

    val classifiedPayload = remember(state.qrUrl) {
        state.qrUrl?.let(::classifyQrPayload)
    }
    val scannedNickname = state.scannedAccount?.nickname?.takeIf { it.isNotBlank() }
    val scannedAvatarUrl = state.scannedAccount?.avatarUrl?.takeIf { it.isNotBlank() }
    val scannedPrompt = if (scannedNickname != null) {
        stringResource(R.string.plugin_auth_qr_scanned_as, scannedNickname)
    } else {
        stringResource(R.string.plugin_auth_qr_scanned)
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(scrollState).testTag("plugin_auth_qr_pane").automationTarget("servers.plugin.auth.qr.pane"),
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
                            onOpenOversizedUrl = { targetUrl ->
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
                                }.onFailure {
                                    toastController.showError(openFailedToast)
                                }
                            },
                            onCopyOversizedContent = { rawContent ->
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                if (clipboard != null) {
                                    clipboard.setPrimaryClip(ClipData.newPlainText(qrClipboardLabel, rawContent))
                                    toastController.showSuccess(copiedToast)
                                }
                            },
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
                            val waitingLabel = when (classifiedPayload) {
                                is QrRenderablePayload.OversizedContent -> {
                                    stringResource(R.string.plugin_qr_open_or_copy_hint)
                                }
                                is QrRenderablePayload.InvalidDataImage -> {
                                    stringResource(R.string.plugin_qr_image_parse_failed)
                                }
                                else -> {
                                    state.message?.takeIf { it.isNotBlank() }
                                        ?: hint?.takeIf { it.isNotBlank() }
                                        ?: stringResource(R.string.plugin_auth_qr_waiting)
                                }
                            }
                            Text(
                                text = waitingLabel,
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

                val canSaveQr = classifiedPayload?.isSavableAsQrImage == true &&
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
                        modifier = Modifier.weight(1f).testTag("plugin_auth_qr_save_btn").automationTarget("servers.plugin.auth.qr.save", enabled = canSaveQr && !isSavingQr),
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
                        modifier = Modifier.weight(1f).testTag("plugin_auth_qr_refresh_btn").automationTarget("servers.plugin.auth.qr.refresh", enabled = state.phase != QrPanelPhase.LOADING && state.phase != QrPanelPhase.AUTHORIZED),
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
