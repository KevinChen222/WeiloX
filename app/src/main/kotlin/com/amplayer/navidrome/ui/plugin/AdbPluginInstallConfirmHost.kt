package com.amplayer.navidrome.ui.plugin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.AdbAutomationEntryPoint
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.plugins.PendingPluginInstallConfirmation
import com.amplayer.navidrome.core.automation.plugins.PluginInstallConfirmationDecision
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogScrollContent
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.source.PluginInstallSecurityDelta
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginSecurityTrigger
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme

/**
 * Global host collecting pending ADB plugin installation confirmations and presenting a Mochi
 * confirmation dialog with per-install, session-scoped, and persistent pre-auth choices.
 */
@Composable
internal fun AdbPluginInstallConfirmHost() {
    val appContext = LocalContext.current.applicationContext
    val coordinator = remember(appContext) {
        EntryPointAccessors.fromApplication(
            appContext,
            AdbAutomationEntryPoint::class.java,
        ).adbPluginInstallCoordinator()
    }
    val pending by coordinator.pendingConfirmation.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()

    var lastPending by remember { mutableStateOf<PendingPluginInstallConfirmation?>(null) }
    var isSubmitting by remember { mutableStateOf(false) }

    if (pending != null) {
        lastPending = pending
    }
    LaunchedEffect(pending?.requestId) {
        isSubmitting = false
    }

    val shown = pending ?: lastPending ?: return
    val submitDecision: (PluginInstallConfirmationDecision) -> Unit = { decision ->
        val activeRequestId = pending?.requestId
        if (!isSubmitting && activeRequestId != null) {
            isSubmitting = true
            coroutineScope.launch {
                try {
                    coordinator.submitConfirmationDecision(activeRequestId, decision)
                } finally {
                    isSubmitting = false
                }
            }
        }
    }

    AdbPluginInstallConfirmDialog(
        visible = pending != null,
        confirmation = shown,
        isSubmitting = isSubmitting,
        onDecision = submitDecision,
    )
}

@Composable
private fun AdbPluginInstallConfirmDialog(
    visible: Boolean,
    confirmation: PendingPluginInstallConfirmation,
    isSubmitting: Boolean,
    onDecision: (PluginInstallConfirmationDecision) -> Unit,
) {
    val colors = AmTheme.colors
    val unknownText = stringResource(R.string.plugin_import_unknown)
    val noneDeclaredText = stringResource(R.string.plugin_import_meta_none)

    val title = when {
        confirmation.isUpdate && confirmation.securityDelta.requiresReconfirmation ->
            stringResource(R.string.adb_plugin_install_title_security_update)
        confirmation.isUpdate ->
            stringResource(R.string.adb_plugin_install_title_update)
        else ->
            stringResource(R.string.adb_plugin_install_title_install)
    }
    val versionSummary = formatVersionSummary(
        previousVersion = confirmation.previousVersion,
        incomingVersion = confirmation.version,
        isUpdate = confirmation.isUpdate,
        unknownLabel = unknownText,
    )
    val formatSummary = formatPluginPackageFormatSummary(
        packageFormat = confirmation.packageFormat,
        packageFileCount = confirmation.packageFileCount,
        zipPackageLabel = if (confirmation.packageFileCount <= 1) {
            stringResource(R.string.plugin_format_zip_package_single)
        } else {
            stringResource(R.string.plugin_format_zip_package, confirmation.packageFileCount)
        },
        singleJsLabel = stringResource(R.string.plugin_format_single_js),
    )
    val domainsSummary = remember(confirmation.declaredDomains, noneDeclaredText) {
        normalizeDeclaredPluginDomains(confirmation.declaredDomains)
            .joinToString(", ")
            .ifBlank { noneDeclaredText }
    }
    val triggerLines = formatSecurityDeltaLines(confirmation.securityDelta)

    val actions = buildList {
        add(
            weiloDialogAction(
                label = stringResource(R.string.adb_plugin_install_action_install_once),
                role = MochiDialogActionRole.Primary,
                enabled = !isSubmitting,
                dismissOnClick = false,
                onClick = { onDecision(PluginInstallConfirmationDecision.INSTALL_ONCE) },
            ),
        )
        add(
            weiloDialogAction(
                label = stringResource(R.string.adb_plugin_install_action_allow_session),
                role = MochiDialogActionRole.Default,
                enabled = !isSubmitting,
                dismissOnClick = false,
                onClick = { onDecision(PluginInstallConfirmationDecision.ALLOW_UPDATES_FOR_SESSION) },
            ),
        )
        if (confirmation.canPersistAutoUpdate) {
            add(
                weiloDialogAction(
                    label = stringResource(R.string.adb_plugin_install_action_allow_persistent),
                    role = MochiDialogActionRole.Default,
                    enabled = !isSubmitting,
                    dismissOnClick = false,
                    onClick = { onDecision(PluginInstallConfirmationDecision.ALLOW_UPDATES_PERSISTENT_PREAUTH) },
                ),
            )
        }
        add(
            weiloDialogAction(
                label = stringResource(R.string.adb_plugin_install_action_cancel),
                role = MochiDialogActionRole.Cancel,
                enabled = !isSubmitting,
                dismissOnClick = false,
                onClick = { onDecision(PluginInstallConfirmationDecision.REJECT) },
            ),
        )
    }

    if (visible) {
        RegisterAutomationOverlay(
            overlayId = "adb.plugin_install.confirm",
            occludedTargetPrefix = "*",
            onBack = { if (!isSubmitting) onDecision(PluginInstallConfirmationDecision.REJECT) },
            allowedTargetPrefixes = listOf("adb.plugin_install."),
        )
    }

    WeiloMochiDialog(
        visible = visible,
        onDismissRequest = {
            if (!isSubmitting) onDecision(PluginInstallConfirmationDecision.REJECT)
        },
        title = title,
        message = stringResource(R.string.adb_plugin_install_subtitle),
        icon = {
            PluginIconBadge(
                iconBase64 = confirmation.iconBase64,
                size = 44.dp,
                isEnhancer = confirmation.kind == PluginKind.LX_ENHANCER,
                hasPermissionWarning = confirmation.securityDelta.requiresReconfirmation,
                modifier = Modifier.testTag("adb_plugin_install_confirm_icon"),
            )
        },
        dismissOnOutsideTap = !isSubmitting,
        dismissOnBack = !isSubmitting,
        modifier = Modifier
            .automationTarget("adb.plugin_install.confirm", AutomationTargetType.DIALOG, label = title, interactive = false)
            .testTag("adb_plugin_install_confirm_dialog"),
        actions = actions,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WeiloMochiDialogScrollContent(maxHeight = 260.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (triggerLines.isNotEmpty()) {
                        val header = stringResource(R.string.adb_plugin_install_security_header)
                        val bannerText = buildString {
                            append(header)
                            for (line in triggerLines) {
                                append("\n• ")
                                append(line)
                            }
                        }
                        WeiloMochiTipBanner(
                            title = bannerText,
                            tone = WeiloTipBannerTone.Warning,
                            modifier = Modifier.testTag("adb_plugin_install_security_delta_banner"),
                        )
                    }

                    WeiloMochiListCard(
                        modifier = Modifier.fillMaxWidth(),
                        showDividers = false,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            AdbConfirmMetaRow(
                                label = stringResource(R.string.plugin_import_meta_name),
                                value = confirmation.pluginName,
                            )
                            AdbConfirmMetaRow(
                                label = stringResource(R.string.adb_plugin_install_meta_plugin_id),
                                value = confirmation.pluginId,
                            )
                            AdbConfirmMetaRow(
                                label = stringResource(R.string.plugin_import_meta_version),
                                value = versionSummary,
                            )
                            AdbConfirmMetaRow(
                                label = stringResource(R.string.plugin_import_meta_format),
                                value = formatSummary,
                            )
                            AdbConfirmMetaRow(
                                label = stringResource(R.string.plugin_import_meta_domains),
                                value = domainsSummary,
                            )
                        }
                    }

                    if (confirmation.warnings.isNotEmpty()) {
                        WeiloMochiTipBanner(
                            title = confirmation.warnings.joinToString("\n"),
                            tone = WeiloTipBannerTone.Warning,
                            modifier = Modifier.testTag("adb_plugin_install_warnings_banner"),
                        )
                    }
                }
            }

            if (isSubmitting) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    WeiloMochiActivityIndicator(size = 16.dp, color = colors.brandPrimary)
                    Text(
                        text = stringResource(R.string.adb_plugin_install_applying),
                        style = MochiTheme.textStyles.footnote,
                        color = colors.labelSecondary,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun formatVersionSummary(
    previousVersion: String?,
    incomingVersion: String?,
    isUpdate: Boolean,
    unknownLabel: String,
): String {
    val cleanIncoming = incomingVersion?.takeIf { it.isNotBlank() } ?: unknownLabel
    val cleanPrevious = previousVersion?.takeIf { it.isNotBlank() }
    return if (isUpdate && cleanPrevious != null && cleanPrevious != cleanIncoming) {
        stringResource(R.string.adb_plugin_install_version_change, cleanPrevious, cleanIncoming)
    } else {
        cleanIncoming
    }
}

@Composable
private fun formatSecurityDeltaLines(delta: PluginInstallSecurityDelta): List<String> {
    if (!delta.requiresReconfirmation) return emptyList()
    return delta.triggers.map { trigger ->
        when (trigger) {
            PluginSecurityTrigger.NETWORK_SCOPE_EXPANDED -> {
                val added = delta.networkDiff.addedDomains
                if (added.isNotEmpty()) {
                    stringResource(
                        R.string.adb_plugin_install_trigger_network_scope_domains,
                        added.joinToString(", "),
                    )
                } else {
                    stringResource(R.string.adb_plugin_install_trigger_network_scope)
                }
            }
            PluginSecurityTrigger.SENSITIVE_CAPABILITY_OR_HEADERS_ADDED ->
                stringResource(R.string.adb_plugin_install_trigger_sensitive_capability)
            PluginSecurityTrigger.AUTH_METHOD_CHANGED ->
                stringResource(R.string.adb_plugin_install_trigger_auth_changed)
            PluginSecurityTrigger.VERSION_DOWNGRADE ->
                stringResource(R.string.adb_plugin_install_trigger_version_downgrade)
            PluginSecurityTrigger.SOURCE_CONFLICT ->
                stringResource(R.string.adb_plugin_install_trigger_source_conflict)
        }
    }
}

@Composable
private fun AdbConfirmMetaRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.Medium),
            color = colors.labelSecondary,
            modifier = Modifier.width(104.dp),
        )
        Text(
            text = value,
            style = MochiTheme.textStyles.footnote,
            color = colors.labelPrimary,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
