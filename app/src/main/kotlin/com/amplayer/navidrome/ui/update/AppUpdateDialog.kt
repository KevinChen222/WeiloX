package com.amplayer.navidrome.ui.update

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogScrollContent
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiProgressBar
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.update.ApkDownloadProgress
import com.amplayer.navidrome.update.AppUpdateDialogState
import com.amplayer.navidrome.update.AppUpdateRelease
import com.amplayer.navidrome.update.ReleaseNoteBlock
import com.amplayer.navidrome.update.ReleaseNotesParser
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.theme.MochiTheme

private val StableBadgeGreenLight = Color(0xFF248A3D)
private val StableBadgeGreenDark = Color(0xFF30D158)
private val PrereleaseBadgeAmberLight = Color(0xFFB25000)
private val PrereleaseBadgeAmberDark = Color(0xFFFF9F0A)

/**
 * Native Mochi / Liquid Glass in-app update dialog handling update confirmation, real-time
 * streaming APK download progress, Android unknown-sources permission guidance, ready-to-install
 * handoff, and retryable error feedback.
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
        is AppUpdateDialogState.Downloading -> stringResource(R.string.update_dialog_title_downloading)
        is AppUpdateDialogState.PermissionRequired -> stringResource(R.string.update_dialog_title_permission)
        is AppUpdateDialogState.ReadyToInstall -> stringResource(R.string.update_dialog_title_ready)
        is AppUpdateDialogState.Error -> stringResource(R.string.update_dialog_title_error)
        AppUpdateDialogState.Hidden -> ""
    }

    val iconSpec = when (shown) {
        is AppUpdateDialogState.UpdateAvailable -> WeiloMochiIcons.CloudDownload
        is AppUpdateDialogState.Downloading -> WeiloMochiIcons.CloudDownload
        is AppUpdateDialogState.PermissionRequired -> WeiloMochiIcons.ShieldCheckmark
        is AppUpdateDialogState.ReadyToInstall -> WeiloMochiIcons.CheckmarkCircle
        is AppUpdateDialogState.Error -> WeiloMochiIcons.Warning
        AppUpdateDialogState.Hidden -> WeiloMochiIcons.CloudDownload
    }

    val iconTint = when (shown) {
        is AppUpdateDialogState.Error -> colors.destructive
        is AppUpdateDialogState.PermissionRequired ->
            if (colors.isDark) PrereleaseBadgeAmberDark else PrereleaseBadgeAmberLight
        is AppUpdateDialogState.ReadyToInstall ->
            if (colors.isDark) StableBadgeGreenDark else StableBadgeGreenLight
        else -> colors.brandPrimary
    }

    val isDownloading = shown is AppUpdateDialogState.Downloading

    val actions = when (shown) {
        is AppUpdateDialogState.UpdateAvailable -> listOf(
            weiloDialogAction(
                label = stringResource(R.string.update_action_later),
                role = MochiDialogActionRole.Cancel,
                onClick = onDismissLater,
            ),
            weiloDialogAction(
                label = stringResource(R.string.update_action_update),
                role = MochiDialogActionRole.Primary,
                dismissOnClick = false,
                onClick = onConfirmUpdate,
            ),
        )

        is AppUpdateDialogState.Downloading -> listOf(
            weiloDialogAction(
                label = stringResource(R.string.update_action_cancel),
                role = MochiDialogActionRole.Cancel,
                dismissOnClick = false,
                onClick = onCancelDownload,
            ),
        )

        is AppUpdateDialogState.PermissionRequired -> listOf(
            weiloDialogAction(
                label = stringResource(R.string.update_action_later),
                role = MochiDialogActionRole.Cancel,
                onClick = onDismissLater,
            ),
            weiloDialogAction(
                label = stringResource(R.string.update_action_open_settings),
                role = MochiDialogActionRole.Primary,
                dismissOnClick = false,
                onClick = onOpenInstallSettings,
            ),
        )

        is AppUpdateDialogState.ReadyToInstall -> listOf(
            weiloDialogAction(
                label = stringResource(R.string.update_action_later),
                role = MochiDialogActionRole.Cancel,
                onClick = onDismissLater,
            ),
            weiloDialogAction(
                label = stringResource(R.string.update_action_install),
                role = MochiDialogActionRole.Primary,
                dismissOnClick = false,
                onClick = onInstallNow,
            ),
        )

        is AppUpdateDialogState.Error -> listOf(
            weiloDialogAction(
                label = stringResource(R.string.update_action_close),
                role = MochiDialogActionRole.Cancel,
                onClick = onDismissLater,
            ),
            weiloDialogAction(
                label = stringResource(R.string.update_action_retry),
                role = MochiDialogActionRole.Primary,
                dismissOnClick = false,
                onClick = onRetry,
            ),
        )

        AppUpdateDialogState.Hidden -> emptyList()
    }

    if (visible) {
        RegisterAutomationOverlay("app.update.dialog", "*", { if (!isDownloading) onDismissLater() }, listOf("app.update."))
    }

    WeiloMochiDialog(
        visible = visible,
        onDismissRequest = { if (!isDownloading) onDismissLater() },
        title = title,
        icon = { WeiloMochiIcon(spec = iconSpec, selected = true, tint = iconTint, size = 28.dp) },
        dismissOnOutsideTap = !isDownloading, dismissOnBack = !isDownloading, actions = actions,
        modifier = Modifier
            .automationTarget("app.update.dialog", AutomationTargetType.DIALOG, label = title, interactive = false)
            .testTag("app_update_dialog"),
    ) {
        when (shown) {
            is AppUpdateDialogState.UpdateAvailable -> {
                UpdateAvailableBody(
                    currentVersionName = currentVersionName,
                    release = shown.release,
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
    }
}

@Composable
private fun UpdateAvailableBody(
    currentVersionName: String,
    release: AppUpdateRelease,
) {
    val colors = AmTheme.colors
    val parsedBlocks = remember(release.releaseNotes) {
        ReleaseNotesParser.parse(release.releaseNotes)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        UpdateVersionSummaryCard(
            currentVersionName = currentVersionName,
            release = release,
        )

        Text(
            text = stringResource(R.string.update_release_notes_header),
            style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
            color = colors.labelSecondary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        WeiloMochiDialogScrollContent(
            maxHeight = 220.dp,
            modifier = Modifier.testTag("app_update_release_notes"),
        ) {
            WeiloMochiListCard(
                showDividers = false,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (parsedBlocks.isEmpty()) {
                        Text(
                            text = stringResource(R.string.update_release_notes_empty),
                            style = MochiTheme.textStyles.footnote,
                            color = colors.labelSecondary,
                        )
                    } else {
                        parsedBlocks.forEach { block ->
                            ReleaseNoteBlockItem(block = block)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseNoteBlockItem(block: ReleaseNoteBlock) {
    val colors = AmTheme.colors
    when (block) {
        is ReleaseNoteBlock.Heading -> {
            Text(
                text = block.text,
                style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = colors.labelPrimary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }

        is ReleaseNoteBlock.Bullet -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .size(4.5.dp)
                        .clip(CircleShape)
                        .background(colors.brandPrimary, CircleShape),
                )
                Text(
                    text = block.text,
                    style = MochiTheme.textStyles.footnote,
                    color = colors.labelSecondary,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        is ReleaseNoteBlock.Numbered -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = "${block.number}.",
                    style = MochiTheme.textStyles.footnote.tabularNumbers.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = colors.brandPrimary,
                )
                Text(
                    text = block.text,
                    style = MochiTheme.textStyles.footnote,
                    color = colors.labelSecondary,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        is ReleaseNoteBlock.Paragraph -> {
            Text(
                text = block.text,
                style = MochiTheme.textStyles.footnote,
                color = colors.labelSecondary,
            )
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

@Composable
private fun UpdateVersionSummaryCard(
    currentVersionName: String,
    release: AppUpdateRelease,
) {
    val colors = AmTheme.colors
    val badgeAccent = if (release.isPrerelease) {
        if (colors.isDark) PrereleaseBadgeAmberDark else PrereleaseBadgeAmberLight
    } else {
        if (colors.isDark) StableBadgeGreenDark else StableBadgeGreenLight
    }
    val badgeContainer = badgeAccent.copy(alpha = if (colors.isDark) 0.18f else 0.12f)
    val sizeText = if (release.apkAsset.sizeBytes > 0L) {
        val formattedSize = formatUpdateByteSize(release.apkAsset.sizeBytes)
        val abi = release.apkAsset.matchedAbi
        if (!abi.isNullOrBlank()) {
            stringResource(R.string.update_apk_size_with_abi, formattedSize, abi)
        } else {
            stringResource(R.string.update_apk_size_label, formattedSize)
        }
    } else {
        release.apkAsset.matchedAbi.orEmpty()
    }

    WeiloMochiListCard(
        showDividers = false,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "v${release.version.rawNormalized}",
                    style = AmTheme.typography.headline.tabularNumbers.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                MochiListStatusChip(
                    text = stringResource(
                        if (release.isPrerelease) {
                            R.string.update_badge_prerelease
                        } else {
                            R.string.update_badge_stable
                        },
                    ),
                    containerColor = badgeContainer,
                    contentColor = badgeAccent,
                    modifier = Modifier.testTag("app_update_channel_badge"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        R.string.update_version_transition,
                        currentVersionName,
                        release.version.rawNormalized,
                    ),
                    style = MochiTheme.textStyles.footnote.tabularNumbers,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (sizeText.isNotBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = sizeText,
                        style = MochiTheme.textStyles.footnote.tabularNumbers,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
