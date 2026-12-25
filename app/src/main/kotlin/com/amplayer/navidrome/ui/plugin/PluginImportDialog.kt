package com.amplayer.navidrome.ui.plugin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.BuildConfig
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogScrollContent
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogTextField
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTipBanner
import com.amplayer.navidrome.core.designsystem.mochi.WeiloTipBannerTone
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.source.PluginHostVersionComparator
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPermissionDiff
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.SourceCapabilities
import java.net.URI
import java.util.Locale
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme

internal val PLUGIN_SCRIPT_MIME_TYPES: Array<String> = arrayOf(
    "application/zip",
    "application/x-zip-compressed",
    "application/octet-stream",
    "application/javascript",
    "text/javascript",
    "application/x-javascript",
    "text/plain",
    "*/*",
)

/**
 * Pure Mochi dialog prompting the user for a manual plugin script URL.
 */
@Composable
internal fun PluginUrlImportDialog(
    visible: Boolean,
    isLoading: Boolean,
    errorMessage: String?,
    onFetchPreview: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var urlInput by rememberSaveable(visible) { mutableStateOf("") }
    var localError by remember(visible) { mutableStateOf<String?>(null) }
    val colors = AmTheme.colors

    val trySubmit: () -> Unit = {
        val trimmed = urlInput.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true) &&
            !trimmed.startsWith("http://", ignoreCase = true)
        ) {
            localError = context.getString(R.string.plugin_import_invalid_http_url)
        } else {
            localError = null
            onFetchPreview(trimmed)
        }
    }

    if (visible) {
        RegisterAutomationOverlay("servers.plugin.import_url", "servers.manage") { if (!isLoading) onDismiss() }
    }
    WeiloMochiDialog(
        visible = visible,
        onDismissRequest = { if (!isLoading) onDismiss() },
        title = stringResource(R.string.plugin_import_url_title),
        message = stringResource(R.string.plugin_import_url_message),
        icon = { WeiloMochiIcon(spec = WeiloMochiIcons.Link, tint = colors.brandPrimary, size = 26.dp) },
        dismissOnOutsideTap = !isLoading,
        dismissOnBack = !isLoading,
        modifier = Modifier.testTag("plugin_url_import_dialog").automationTarget("servers.plugin.import_url.dialog"),
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.server_settings_cancel),
                role = MochiDialogActionRole.Cancel,
                enabled = !isLoading,
                onClick = onDismiss,
            ),
            weiloDialogAction(
                label = stringResource(R.string.plugin_import_url_action),
                role = MochiDialogActionRole.Primary,
                enabled = !isLoading && urlInput.isNotBlank(),
                dismissOnClick = false,
                onClick = trySubmit,
            ),
        ),
    ) {
        WeiloMochiDialogTextField(
            value = urlInput,
            onValueChange = {
                urlInput = it
                localError = null
            },
            placeholder = stringResource(R.string.plugin_import_url_placeholder),
            enabled = !isLoading,
            error = localError ?: errorMessage,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { trySubmit() }),
            modifier = Modifier.testTag("plugin_url_import_field").automationTarget("servers.plugin.import_url.field", enabled = !isLoading),
        )
        if (isLoading) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WeiloMochiActivityIndicator(size = 16.dp, color = colors.brandPrimary)
                Text(
                    text = stringResource(R.string.plugin_import_parsing),
                    style = MochiTheme.textStyles.footnote,
                    color = colors.labelSecondary,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

/**
 * Pure Mochi pre-import confirmation dialog displaying parsed plugin metadata, declared domains,
 * capabilities, auth modes, warnings, and the clean-room disclaimer before committing installation.
 */
@Composable
internal fun PluginImportConfirmDialog(
    preview: PluginPreviewInfo?,
    isConfirming: Boolean,
    errorMessage: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    permissionDiff: PluginPermissionDiff? = null,
    isUpdate: Boolean = false,
    currentHostVersion: String = BuildConfig.VERSION_NAME,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var lastPreview by remember { mutableStateOf<PluginPreviewInfo?>(null) }
    var lastDiff by remember { mutableStateOf<PluginPermissionDiff?>(null) }
    var lastIsUpdate by remember { mutableStateOf(false) }
    if (preview != null) {
        lastPreview = preview
        lastDiff = permissionDiff
        lastIsUpdate = isUpdate
    }
    val shown = preview ?: lastPreview ?: return
    val shownDiff = if (preview != null) permissionDiff else lastDiff
    val shownIsUpdate = if (preview != null) isUpdate else lastIsUpdate
    val colors = AmTheme.colors
    val unknownText = stringResource(R.string.plugin_import_unknown)
    val noneDeclaredText = stringResource(R.string.plugin_import_meta_none)

    val capabilitiesSummary = remember(shown, noneDeclaredText, context) {
        formatPluginCapabilitiesSummary(
            capabilities = shown.capabilities,
            kind = shown.kind,
            librarySectionsCount = shown.librarySections.size,
            customSearchTabsCount = shown.customSearchTabs.size,
            noneLabel = noneDeclaredText,
            context = context,
        )
    }

    val qrAuthLabel = stringResource(R.string.plugin_auth_method_qr)
    val webAuthLabel = stringResource(R.string.plugin_auth_method_web)
    val varsAuthLabel = stringResource(R.string.plugin_auth_method_variables)
    val authModesSummary = remember(shown, qrAuthLabel, webAuthLabel, varsAuthLabel, noneDeclaredText) {
        buildList {
            if (shown.authSpec.hasQrAuth) add(qrAuthLabel)
            if (shown.authSpec.hasWebAuth) add(webAuthLabel)
            if (shown.authSpec.hasUserVariables) add(varsAuthLabel)
        }.joinToString(" · ").ifBlank { noneDeclaredText }
    }

    val domainsSummary = remember(shown, noneDeclaredText) {
        normalizeDeclaredPluginDomains(shown.declaredDomains)
            .joinToString(", ")
            .ifBlank { noneDeclaredText }
    }

    val networkPolicySummary = remember(shown.networkPolicy, context) {
        formatPluginNetworkPolicySummary(shown.networkPolicy, context)
    }

    val requestPolicySummary = remember(shown.requestPolicy, context) {
        formatPluginRequestPolicySummary(shown.requestPolicy, context)
    }

    val packageFormatSummary = formatPluginPackageFormatSummary(
        packageFormat = shown.packageFormat,
        packageFileCount = shown.packageFileCount,
        zipPackageLabel = if (shown.packageFileCount <= 1) {
            stringResource(R.string.plugin_format_zip_package_single)
        } else {
            stringResource(R.string.plugin_format_zip_package, shown.packageFileCount)
        },
        singleJsLabel = stringResource(R.string.plugin_format_single_js),
    )

    val isHostCompatible = remember(shown.minHostVersion, currentHostVersion) {
        PluginHostVersionComparator.isHostCompatible(
            minHostVersion = shown.minHostVersion,
            currentHostVersion = currentHostVersion,
        )
    }

    val hasPermissionExpansion = shownDiff?.requiresConfirmation == true
    val dialogTitle = if (shownIsUpdate && hasPermissionExpansion) {
        stringResource(R.string.plugin_update_confirm_title)
    } else {
        stringResource(R.string.plugin_import_confirm_title)
    }
    val confirmLabel = if (shownIsUpdate) {
        stringResource(R.string.plugin_update_confirm_action)
    } else {
        stringResource(R.string.plugin_import_confirm_action)
    }

    if (preview != null) {
        RegisterAutomationOverlay("servers.plugin.import_confirm", "servers.manage") { if (!isConfirming) onDismiss() }
    }
    WeiloMochiDialog(
        visible = preview != null,
        onDismissRequest = { if (!isConfirming) onDismiss() },
        title = dialogTitle,
        icon = {
            PluginIconBadge(
                iconBase64 = shown.iconBase64, size = 44.dp, isEnhancer = shown.kind == PluginKind.LX_ENHANCER,
                hasPermissionWarning = hasPermissionExpansion, modifier = Modifier.testTag("plugin_import_confirm_icon"),
            )
        },
        dismissOnOutsideTap = !isConfirming,
        dismissOnBack = !isConfirming,
        modifier = Modifier.testTag("plugin_import_confirm_dialog").automationTarget("servers.plugin.import_confirm.dialog"),
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.server_settings_cancel),
                role = MochiDialogActionRole.Cancel,
                enabled = !isConfirming,
                onClick = onDismiss,
            ),
            weiloDialogAction(
                label = confirmLabel,
                role = MochiDialogActionRole.Primary,
                enabled = !isConfirming && isHostCompatible,
                dismissOnClick = false,
                onClick = onConfirm,
            ),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WeiloMochiDialogScrollContent(maxHeight = 290.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (shownDiff != null && shownDiff.requiresConfirmation) {
                        val diffLines = buildList {
                            if (shownDiff.addedDomains.isNotEmpty()) {
                                add(
                                    stringResource(
                                        R.string.plugin_update_diff_domains_added,
                                        shownDiff.addedDomains.joinToString(", "),
                                    ),
                                )
                            }
                            if (shownDiff.relaxedPrivateNetwork) {
                                add(stringResource(R.string.plugin_update_diff_private_network))
                            }
                        }
                        if (diffLines.isNotEmpty()) {
                            WeiloMochiTipBanner(
                                title = diffLines.joinToString("\n"),
                                tone = WeiloTipBannerTone.Warning,
                                modifier = Modifier.testTag("plugin_update_permission_diff_banner"),
                            )
                        }
                    }

                    if (!isHostCompatible && !shown.minHostVersion.isNullOrBlank()) {
                        WeiloMochiTipBanner(
                            title = stringResource(
                                R.string.plugin_min_host_version_incompatible,
                                shown.minHostVersion.orEmpty(),
                                currentHostVersion,
                            ),
                            tone = WeiloTipBannerTone.Error,
                            modifier = Modifier.testTag("plugin_min_host_version_banner"),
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
                            PreviewMetaRow(
                                label = stringResource(R.string.plugin_import_meta_name),
                                value = shown.name,
                            )
                            PreviewMetaRow(
                                label = stringResource(R.string.plugin_import_meta_kind),
                                value = stringResource(
                                    if (shown.kind == PluginKind.LX_ENHANCER) {
                                        R.string.plugin_import_meta_kind_enhancer
                                    } else {
                                        R.string.plugin_import_meta_kind_primary
                                    },
                                ),
                            )
                            PreviewMetaRow(
                                label = stringResource(R.string.plugin_import_meta_format),
                                value = packageFormatSummary,
                                modifier = Modifier.testTag("plugin_import_meta_format_row"),
                            )
                            PreviewMetaRow(
                                label = stringResource(R.string.plugin_import_meta_author),
                                value = shown.author?.takeIf { it.isNotBlank() } ?: unknownText,
                            )
                            PreviewMetaRow(
                                label = stringResource(R.string.plugin_import_meta_version),
                                value = shown.version?.takeIf { it.isNotBlank() } ?: unknownText,
                            )
                            if (!shown.minHostVersion.isNullOrBlank()) {
                                PreviewMetaRow(
                                    label = stringResource(R.string.plugin_import_meta_min_host_version),
                                    value = "v${shown.minHostVersion}",
                                )
                            }
                            PreviewMetaRow(
                                label = stringResource(R.string.plugin_import_meta_capabilities),
                                value = capabilitiesSummary,
                                maxLines = 8,
                            )
                            PreviewMetaRow(
                                label = stringResource(R.string.plugin_import_meta_auth_modes),
                                value = authModesSummary,
                            )
                            if (requestPolicySummary != null) {
                                PreviewMetaRow(
                                    label = stringResource(R.string.plugin_import_meta_request_policy),
                                    value = requestPolicySummary,
                                )
                            }
                            PreviewMetaRow(
                                label = stringResource(R.string.plugin_import_meta_network_policy),
                                value = networkPolicySummary,
                            )
                            PreviewMetaRow(
                                label = stringResource(R.string.plugin_import_meta_domains),
                                value = domainsSummary,
                            )
                        }
                    }

                    if (shown.warnings.isNotEmpty()) {
                        WeiloMochiTipBanner(
                            title = shown.warnings.joinToString("\n"),
                            tone = WeiloTipBannerTone.Warning,
                        )
                    }

                    if (!errorMessage.isNullOrBlank()) {
                        WeiloMochiTipBanner(
                            title = errorMessage,
                            tone = WeiloTipBannerTone.Error,
                        )
                    }
                }
            }

            WeiloMochiTipBanner(
                title = stringResource(R.string.plugin_import_disclaimer),
                tone = WeiloTipBannerTone.Info,
                modifier = Modifier.testTag("plugin_import_disclaimer_banner"),
            )
        }
    }
}

/**
 * Strips `http(s)://`, leading dots, paths, and ports from declared domains and deduplicates
 * hostnames case-insensitively while preserving declaration order.
 */
internal fun normalizeDeclaredPluginDomains(rawDomains: List<String>): List<String> {
    val seen = LinkedHashSet<String>(rawDomains.size)
    val result = ArrayList<String>(rawDomains.size)
    for (raw in rawDomains) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) continue
        val host = extractNormalizedHost(trimmed)
        if (host.isNotEmpty() && seen.add(host)) {
            result += host
        }
    }
    return result
}

private fun extractNormalizedHost(raw: String): String {
    val candidate = if ("://" in raw) raw else "https://${raw.trimStart('.')}"
    val parsedHost = runCatching { URI(candidate).host }.getOrNull()
    val cleaned = (parsedHost ?: raw)
        .removePrefix("https://")
        .removePrefix("http://")
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringBefore(':')
        .trimStart('.')
        .trimEnd('.')
        .lowercase(Locale.ROOT)
    return cleaned
}

/**
 * Concise summary of a plugin's enforced [PluginNetworkPolicy] (allowlist hosts + private-network
 * SSRF policy) for import previews and detail screens.
 */
internal fun formatPluginNetworkPolicySummary(
    policy: PluginNetworkPolicy,
    context: android.content.Context? = null,
): String {
    val normalized = policy.normalized()
    val privateLabel = if (normalized.allowPrivateNetwork) {
        context?.getString(R.string.plugin_network_private_allowed) ?: "Private Network Allowed"
    } else {
        context?.getString(R.string.plugin_network_private_blocked) ?: "Private Network Blocked"
    }
    return if (normalized.isRestricted) {
        val previewHosts = normalized.allowedHosts.take(4).joinToString(", ")
        val suffix = if (normalized.allowedHosts.size > 4) {
            context?.getString(R.string.plugin_network_hosts_more, normalized.allowedHosts.size)
                ?: " and ${normalized.allowedHosts.size} total"
        } else {
            ""
        }
        context?.getString(R.string.plugin_network_allowlist_summary, previewHosts, suffix, privateLabel)
            ?: "Allowed Hosts: $previewHosts$suffix · $privateLabel"
    } else if (normalized.allowPrivateNetwork) {
        context?.getString(R.string.plugin_network_public_and_private)
            ?: "Public & Private Networks (relaxed)"
    } else {
        context?.getString(R.string.plugin_network_public_compat, privateLabel)
            ?: "Public Network · $privateLabel"
    }
}

/**
 * Concise single-line summary for custom [PluginRequestPolicy] declarations (returns `null` when
 * the plugin relies on host defaults).
 */
internal fun formatPluginRequestPolicySummary(
    policy: PluginRequestPolicy,
    context: android.content.Context? = null,
): String? {
    if (!policy.isCustom) return null
    val parts = buildList {
        add(
            context?.getString(R.string.plugin_policy_concurrency, policy.effectiveMaxConcurrentRequests)
                ?: "Concurrency ≤ ${policy.effectiveMaxConcurrentRequests}",
        )
        if (policy.effectiveMinRequestIntervalMs > 0L) {
            add(
                context?.getString(R.string.plugin_policy_interval, policy.effectiveMinRequestIntervalMs)
                    ?: "Interval ${policy.effectiveMinRequestIntervalMs}ms",
            )
        }
        if (!policy.respectRetryAfter) {
            add(context?.getString(R.string.plugin_policy_ignore_429) ?: "Ignore 429 Backoff")
        }
        if (policy.allowPreload == false) {
            add(context?.getString(R.string.plugin_policy_disable_preload) ?: "Preload Disabled")
        }
        if (policy.allowDownload == false) {
            add(context?.getString(R.string.plugin_policy_disable_download) ?: "Downloads Disabled")
        }
    }
    return parts.joinToString(" · ")
}

/**
 * Formats a concise localized summary of a plugin's advertised music, podcast, and flexible
 * extension capabilities for both pre-import confirmation and installed plugin details.
 */
internal fun formatPluginCapabilitiesSummary(
    capabilities: SourceCapabilities,
    kind: PluginKind,
    librarySectionsCount: Int = 0,
    customSearchTabsCount: Int = 0,
    noneLabel: String? = null,
    context: android.content.Context? = null,
): String {
    val resolvedNoneLabel = noneLabel ?: context?.getString(R.string.plugin_cap_none) ?: "Not Declared"
    return buildList {
        if (capabilities.supportsSearch) {
            add(context?.getString(R.string.plugin_cap_search) ?: "Search")
        }
        if (capabilities.supportsSearchSuggestions) {
            add(context?.getString(R.string.plugin_cap_search_suggestions) ?: "Search Suggestions")
        }
        if (capabilities.supportsHomeFeed || capabilities.supportsRecommendSheets) {
            add(context?.getString(R.string.plugin_cap_home_feed) ?: "Home Recommendations")
        }
        if (capabilities.supportsCustomHomeSections) {
            add(context?.getString(R.string.plugin_cap_custom_home) ?: "Custom Home")
        }
        if (capabilities.supportsTopLists) {
            add(context?.getString(R.string.plugin_cap_top_lists) ?: "Charts")
        }
        if (capabilities.supportsPodcasts) {
            add(context?.getString(R.string.plugin_cap_podcasts) ?: "Podcasts")
        }
        if (capabilities.supportsUserSubscribedPodcasts) {
            add(context?.getString(R.string.plugin_cap_subscribed_podcasts) ?: "Subscribed Podcasts")
        }
        if (capabilities.supportsRecommendPodcasts) {
            add(context?.getString(R.string.plugin_cap_recommend_podcasts) ?: "Recommended Podcasts")
        }
        if (librarySectionsCount > 0) {
            add(
                context?.getString(R.string.plugin_cap_custom_library_count, librarySectionsCount)
                    ?: "Custom Library ($librarySectionsCount)",
            )
        } else if (capabilities.supportsCustomLibrarySections) {
            add(context?.getString(R.string.plugin_cap_custom_library) ?: "Custom Library")
        }
        if (customSearchTabsCount > 0) {
            add(
                context?.getString(R.string.plugin_cap_custom_search_count, customSearchTabsCount)
                    ?: "Custom Search ($customSearchTabsCount)",
            )
        }
        if (capabilities.supportsLyrics) {
            add(context?.getString(R.string.plugin_cap_lyrics) ?: "Lyrics")
        }
        if (capabilities.supportsDownload) {
            add(context?.getString(R.string.plugin_cap_download) ?: "Downloads")
        }
        if (capabilities.supportsImportLink) {
            add(context?.getString(R.string.plugin_cap_import_link) ?: "Link Import")
        }
        if (kind == PluginKind.LX_ENHANCER) {
            add(context?.getString(R.string.plugin_cap_lx_enhancer) ?: "Hi-Res Stream Resolver")
        }
    }.joinToString(" · ").ifBlank { resolvedNoneLabel }
}

/**
 * Formats a concise localized summary distinguishing modular `.zip` packages from single `.js` scripts.
 */
internal fun formatPluginPackageFormatSummary(
    packageFormat: PluginPackageFormat,
    packageFileCount: Int,
    zipPackageLabel: String = "Modular Package · ${packageFileCount.coerceAtLeast(1)} file(s)",
    singleJsLabel: String = "Single-File Script",
): String = when (packageFormat) {
    PluginPackageFormat.ZIP_PACKAGE -> zipPackageLabel
    PluginPackageFormat.SINGLE_JS -> singleJsLabel
}

@Composable
private fun PreviewMetaRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 4,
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
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
