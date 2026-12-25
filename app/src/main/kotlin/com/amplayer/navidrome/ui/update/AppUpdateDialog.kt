package com.amplayer.navidrome.ui.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.automation.LocalAutomationOverlayRegistrar
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiProgressBar
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.update.ApkDownloadProgress
import com.amplayer.navidrome.update.AppUpdateAutomationState
import com.amplayer.navidrome.update.AppUpdateDialogState
import com.amplayer.navidrome.update.AppUpdateRelease
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme

/**
 * Native Mochi / Liquid Glass in-app update dialog handling update confirmation, post-update
 * success notes, up-to-date changelog display, real-time APK download progress, install
 * permission guidance, ready-to-install handoff, and retryable error feedback.
 *
 * Mounts zero UI work and zero idle animation frames until an update dialog is actually shown.
 */
@Composable
internal fun AppUpdateDialog(
    currentVersionName: String,
    dialogState: AppUpdateDialogState,
    onConfirmUpdate: () -> Unit,
    onDismissLater: () -> Unit,
    onCancelDownload: () -> Unit,
    onOpenInstallSettings: () -> Unit,
    onInstallNow: () -> Unit,
    onRetry: () -> Unit,
) {
    val visible = dialogState !is AppUpdateDialogState.Hidden
    var lastShownState by remember { mutableStateOf<AppUpdateDialogState?>(null) }
    if (visible) {
        lastShownState = dialogState
    }
    val shown = if (visible) dialogState else lastShownState
    if (shown == null || shown is AppUpdateDialogState.Hidden) return

    val context = LocalContext.current
    val colors = AmTheme.colors

    val title = when (shown) {
        is AppUpdateDialogState.UpdateAvailable -> stringResource(R.string.update_dialog_title_available)
        is AppUpdateDialogState.UpToDate -> stringResource(
            if (shown.isPrerelease) {
                R.string.update_dialog_title_up_to_date_prerelease
            } else {
                R.string.update_dialog_title_up_to_date_stable
            },
        )
        is AppUpdateDialogState.UpdateSucceeded -> stringResource(R.string.update_dialog_title_succeeded)
        is AppUpdateDialogState.Downloading -> stringResource(R.string.update_dialog_title_downloading)
        is AppUpdateDialogState.PermissionRequired -> stringResource(R.string.update_dialog_title_permission)
        is AppUpdateDialogState.ReadyToInstall -> stringResource(R.string.update_dialog_title_ready)
        is AppUpdateDialogState.Error -> stringResource(R.string.update_dialog_title_error)
        AppUpdateDialogState.Hidden -> ""
    }

    val iconSpec = when (shown) {
        is AppUpdateDialogState.UpdateAvailable,
        is AppUpdateDialogState.Downloading,
        -> WeiloMochiIcons.CloudDownload
        is AppUpdateDialogState.PermissionRequired -> WeiloMochiIcons.ShieldCheckmark
        is AppUpdateDialogState.UpToDate,
        is AppUpdateDialogState.UpdateSucceeded,
        is AppUpdateDialogState.ReadyToInstall,
        -> WeiloMochiIcons.CheckmarkCircle
        is AppUpdateDialogState.Error -> WeiloMochiIcons.Warning
        AppUpdateDialogState.Hidden -> WeiloMochiIcons.CloudDownload
    }

    val iconTint = when (shown) {
        is AppUpdateDialogState.Error -> colors.destructive
        is AppUpdateDialogState.PermissionRequired ->
            if (colors.isDark) UpdatePrereleaseBadgeAmberDark else UpdatePrereleaseBadgeAmberLight
        is AppUpdateDialogState.UpToDate,
        is AppUpdateDialogState.UpdateSucceeded,
        is AppUpdateDialogState.ReadyToInstall,
        -> if (colors.isDark) UpdateStableBadgeGreenDark else UpdateStableBadgeGreenLight
        else -> colors.brandPrimary
    }

    val isDownloading = shown is AppUpdateDialogState.Downloading
    val dismissSpec: Pair<String, () -> Unit> = when (shown) {
        is AppUpdateDialogState.Downloading -> stringResource(R.string.update_action_cancel) to onCancelDownload
        is AppUpdateDialogState.UpToDate,
        is AppUpdateDialogState.UpdateSucceeded,
        -> stringResource(R.string.update_action_got_it) to onDismissLater
        is AppUpdateDialogState.Error -> stringResource(R.string.update_action_close) to onDismissLater
        else -> stringResource(R.string.update_action_later) to onDismissLater
    }
    val confirmSpec: Pair<String, () -> Unit>? = when (shown) {
        is AppUpdateDialogState.UpdateAvailable -> stringResource(R.string.update_action_update) to onConfirmUpdate
        is AppUpdateDialogState.PermissionRequired -> stringResource(R.string.update_action_open_settings) to onOpenInstallSettings
        is AppUpdateDialogState.ReadyToInstall -> stringResource(R.string.update_action_install) to onInstallNow
        is AppUpdateDialogState.Error -> stringResource(R.string.update_action_retry) to onRetry
        else -> null
    }

    val dismissIsPrimary = shown is AppUpdateDialogState.UpToDate || shown is AppUpdateDialogState.UpdateSucceeded

    if (visible) {
        RegisterAutomationOverlay(
            overlayId = "app.update.dialog",
            occludedTargetPrefix = "*",
            onBack = { if (!isDownloading) onDismissLater() },
            allowedTargetPrefixes = listOf("app.update."),
        )
    }

    val dialogModifier = Modifier
        .automationTarget(
            id = "app.update.dialog",
            type = AutomationTargetType.DIALOG,
            label = title,
            value = AppUpdateAutomationState.mapDialogKind(shown),
            interactive = false,
        )
        .testTag("app_update_dialog")

    // Suppress generic mochi_dialog overlay hook so app.update.dialog remains the sole active overlay
    // and never occludes its own app.update.* targets.
    CompositionLocalProvider(LocalAutomationOverlayRegistrar provides null) {
        WeiloMochiDialog(
            visible = visible,
            onDismissRequest = { if (!isDownloading) onDismissLater() },
            title = title,
            icon = { WeiloMochiIcon(spec = iconSpec, selected = true, tint = iconTint, size = 28.dp) },
            dismissOnOutsideTap = !isDownloading,
            dismissOnBack = !isDownloading,
            actions = emptyList(),
            modifier = dialogModifier,
        ) {
            when (shown) {
                is AppUpdateDialogState.UpdateAvailable -> {
                    UpdateAvailableBody(
                        currentVersionName = currentVersionName,
                        release = shown.release,
                    )
                }

                is AppUpdateDialogState.UpToDate -> {
                    UpdateUpToDateBody(
                        versionName = shown.versionName,
                        isPrerelease = shown.isPrerelease,
                        releaseNotes = shown.releaseNotes,
                    )
                }

                is AppUpdateDialogState.UpdateSucceeded -> {
                    UpdateSucceededBody(
                        versionName = shown.versionName,
                        isPrerelease = shown.isPrerelease,
                        releaseNotes = shown.releaseNotes,
                    )
                }

                is AppUpdateDialogState.Downloading -> {
                    UpdateDownloadingBody(
                        currentVersionName = currentVersionName,
                        release = shown.release,
                        progress = shown.progress,
                    )
                }

                is AppUpdateDialogState.PermissionRequired -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        UpdateVersionSummaryCard(
                            currentVersionName = currentVersionName,
                            release = shown.release,
                        )
                        WeiloMochiTipBanner(
                            title = stringResource(R.string.update_permission_banner_title),
                            message = stringResource(R.string.update_permission_banner_message),
                            tone = WeiloTipBannerTone.Warning,
                            modifier = Modifier.testTag("app_update_permission_banner"),
                        )
                    }
                }

                is AppUpdateDialogState.ReadyToInstall -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        UpdateVersionSummaryCard(
                            currentVersionName = currentVersionName,
                            release = shown.release,
                        )
                        WeiloMochiTipBanner(
                            title = stringResource(R.string.update_ready_banner_title),
                            message = stringResource(
                                if (shown.checksumVerified) {
                                    R.string.update_ready_banner_message_verified
                                } else {
                                    R.string.update_ready_banner_message
                                },
                            ),
                            tone = WeiloTipBannerTone.Success,
                            modifier = Modifier.testTag("app_update_ready_banner"),
                        )
                    }
                }

                is AppUpdateDialogState.Error -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        shown.release?.let { release ->
                            UpdateVersionSummaryCard(
                                currentVersionName = currentVersionName,
                                release = release,
                            )
                        }
                        WeiloMochiTipBanner(
                            title = formatUpdateErrorMessage(context, shown.error),
                            tone = WeiloTipBannerTone.Error,
                            modifier = Modifier.testTag("app_update_error_banner"),
                        )
                    }
                }

                AppUpdateDialogState.Hidden -> Unit
            }

            UpdateDialogActionsRow(
                dismissLabel = dismissSpec.first,
                dismissIsPrimary = dismissIsPrimary,
                onDismiss = dismissSpec.second,
                confirmLabel = confirmSpec?.first,
                onConfirm = confirmSpec?.second,
            )
        }
    }
}

@Composable
private fun UpdateDialogActionsRow(
    dismissLabel: String,
    dismissIsPrimary: Boolean,
    onDismiss: () -> Unit,
    confirmLabel: String?,
    onConfirm: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WeiloMochiButton(
            onClick = onDismiss,
            style = if (dismissIsPrimary) MochiButtonStyle.Filled else MochiButtonStyle.Tonal,
            minHeight = 46.dp,
            modifier = Modifier
                .weight(1f)
                .automationTarget(
                    id = "app.update.dialog.dismiss",
                    type = AutomationTargetType.BUTTON,
                    label = dismissLabel,
                    onClick = onDismiss,
                )
                .testTag("app_update_dismiss_button"),
        ) {
            Text(
                text = dismissLabel,
                style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
            )
        }
        if (confirmLabel != null && onConfirm != null) {
            WeiloMochiButton(
                onClick = onConfirm,
                style = MochiButtonStyle.Filled,
                minHeight = 46.dp,
                modifier = Modifier
                    .weight(1f)
                    .automationTarget(
                        id = "app.update.dialog.confirm",
                        type = AutomationTargetType.BUTTON,
                        label = confirmLabel,
                        onClick = onConfirm,
                    )
                    .testTag("app_update_confirm_button"),
            ) {
                Text(
                    text = confirmLabel,
                    style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun UpdateDownloadingBody(
    currentVersionName: String,
    release: AppUpdateRelease,
    progress: ApkDownloadProgress,
) {
    val colors = AmTheme.colors
    val fraction = progress.fraction
    val percent = progress.percent

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("app_update_downloading_body"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        UpdateVersionSummaryCard(
            currentVersionName = currentVersionName,
            release = release,
        )

        WeiloMochiListCard(
            showDividers = false,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (fraction != null) {
                    WeiloMochiProgressBar(
                        progress = fraction,
                        height = 6.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("app_update_progress_bar"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.update_downloading_percent, percent ?: 0),
                            style = MochiTheme.textStyles.footnote.tabularNumbers.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = colors.labelPrimary,
                        )
                        Text(
                            text = stringResource(
                                R.string.update_downloading_bytes_progress,
                                formatUpdateByteSize(progress.downloadedBytes),
                                formatUpdateByteSize(progress.totalBytes),
                            ),
                            style = MochiTheme.textStyles.footnote.tabularNumbers,
                            color = colors.labelSecondary,
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WeiloMochiActivityIndicator(size = 16.dp, color = colors.brandPrimary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (progress.downloadedBytes > 0L) {
                                formatUpdateByteSize(progress.downloadedBytes)
                            } else {
                                stringResource(R.string.update_downloading_connecting)
                            },
                            style = MochiTheme.textStyles.footnote.tabularNumbers,
                            color = colors.labelSecondary,
                        )
                    }
                }
            }
        }
    }
}
