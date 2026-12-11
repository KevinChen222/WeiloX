package com.amplayer.navidrome.ui.plugin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import com.amplayer.navidrome.R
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
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import java.net.URI
import java.util.Locale
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import ui.feice.mochi.theme.MochiTheme

internal val PLUGIN_SCRIPT_MIME_TYPES: Array<String> = arrayOf(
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
    var urlInput by rememberSaveable(visible) { mutableStateOf("") }
    var localError by remember(visible) { mutableStateOf<String?>(null) }
    val colors = AmTheme.colors

    val trySubmit: () -> Unit = {
        val trimmed = urlInput.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true) &&
            !trimmed.startsWith("http://", ignoreCase = true)
        ) {
            localError = "请输入有效的 http(s):// 脚本链接"
        } else {
            localError = null
            onFetchPreview(trimmed)
        }
    }

    WeiloMochiDialog(
        visible = visible,
        onDismissRequest = { if (!isLoading) onDismiss() },
        title = stringResource(R.string.plugin_import_url_title),
        message = stringResource(R.string.plugin_import_url_message),
        icon = {
            WeiloMochiIcon(
                spec = WeiloMochiIcons.Link,
                tint = colors.brandPrimary,
                size = 26.dp,
            )
        },
        dismissOnOutsideTap = !isLoading,
        dismissOnBack = !isLoading,
        modifier = Modifier.testTag("plugin_url_import_dialog"),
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
            modifier = Modifier.testTag("plugin_url_import_field"),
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
) {
    var lastPreview by remember { mutableStateOf<PluginPreviewInfo?>(null) }
    if (preview != null) {
        lastPreview = preview
    }
    val shown = preview ?: lastPreview ?: return
    val colors = AmTheme.colors
    val unknownText = stringResource(R.string.plugin_import_unknown)
    val noneDeclaredText = stringResource(R.string.plugin_import_meta_none)

    val capabilitiesSummary = remember(shown) {
        buildList {
            if (shown.capabilities.supportsSearch) add("搜索")
            if (shown.capabilities.supportsHomeFeed || shown.capabilities.supportsRecommendSheets) add("首页推荐")
            if (shown.capabilities.supportsTopLists) add("榜单")
            if (shown.capabilities.supportsLyrics) add("歌词")
            if (shown.capabilities.supportsDownload) add("下载")
            if (shown.capabilities.supportsImportLink) add("链接导入")
            if (shown.kind == PluginKind.LX_ENHANCER) add("高音质流解析")
        }.joinToString(" · ").ifBlank { noneDeclaredText }
    }

    val authModesSummary = remember(shown) {
        buildList {
            if (shown.authSpec.hasQrAuth) add("扫码登录")
            if (shown.authSpec.hasWebAuth) add("网页登录")
            if (shown.authSpec.hasUserVariables) add("参数 / 凭据")
        }.joinToString(" · ").ifBlank { noneDeclaredText }
    }

    val domainsSummary = remember(shown, noneDeclaredText) {
        normalizeDeclaredPluginDomains(shown.declaredDomains)
            .joinToString(", ")
            .ifBlank { noneDeclaredText }
    }

    val requestPolicySummary = remember(shown.requestPolicy) {
        formatPluginRequestPolicySummary(shown.requestPolicy)
    }

    WeiloMochiDialog(
        visible = preview != null,
        onDismissRequest = { if (!isConfirming) onDismiss() },
        title = stringResource(R.string.plugin_import_confirm_title),
        icon = {
            WeiloMochiIcon(
                spec = WeiloMochiIcons.ExtensionPuzzle,
                selected = true,
                tint = colors.brandPrimary,
                size = 28.dp,
            )
        },
        dismissOnOutsideTap = !isConfirming,
        dismissOnBack = !isConfirming,
        modifier = Modifier.testTag("plugin_import_confirm_dialog"),
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.server_settings_cancel),
                role = MochiDialogActionRole.Cancel,
                enabled = !isConfirming,
                onClick = onDismiss,
            ),
            weiloDialogAction(
                label = stringResource(R.string.plugin_import_confirm_action),
                role = MochiDialogActionRole.Primary,
                enabled = !isConfirming,
                dismissOnClick = false,
                onClick = onConfirm,
            ),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WeiloMochiDialogScrollContent(maxHeight = 270.dp) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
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
                                label = stringResource(R.string.plugin_import_meta_author),
                                value = shown.author?.takeIf { it.isNotBlank() } ?: unknownText,
                            )
                            PreviewMetaRow(
                                label = stringResource(R.string.plugin_import_meta_version),
                                value = shown.version?.takeIf { it.isNotBlank() } ?: unknownText,
                            )
                            PreviewMetaRow(
                                label = stringResource(R.string.plugin_import_meta_capabilities),
                                value = capabilitiesSummary,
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
 * Concise single-line summary for custom [PluginRequestPolicy] declarations (returns `null` when
 * the plugin relies on host defaults).
 */
internal fun formatPluginRequestPolicySummary(policy: PluginRequestPolicy): String? {
    if (!policy.isCustom) return null
    val parts = buildList {
        add("并发 ≤ ${policy.effectiveMaxConcurrentRequests}")
        if (policy.effectiveMinRequestIntervalMs > 0L) {
            add("间隔 ${policy.effectiveMinRequestIntervalMs}ms")
        }
        if (!policy.respectRetryAfter) {
            add("忽略 429 退避")
        }
        if (policy.allowPreload == false) {
            add("禁用预加载")
        }
        if (policy.allowDownload == false) {
            add("禁用离线下载")
        }
    }
    return parts.joinToString(" · ")
}

@Composable
private fun PreviewMetaRow(
    label: String,
    value: String,
) {
    val colors = AmTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.Medium),
            color = colors.labelSecondary,
            modifier = Modifier.weight(0.36f),
        )
        Text(
            text = value,
            style = MochiTheme.textStyles.footnote,
            color = colors.labelPrimary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.64f),
        )
    }
}
