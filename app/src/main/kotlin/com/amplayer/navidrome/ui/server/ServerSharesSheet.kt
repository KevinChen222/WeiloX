package com.amplayer.navidrome.ui.server

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheet
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheetContent
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.SubsonicShare
import com.amplayer.navidrome.ui.common.ShareMediaCoordinator
import com.amplayer.navidrome.ui.common.ShareMediaHelper
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiRoundedRectangle

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ServerSharesEntryPoint {
    fun subsonicApiClient(): SubsonicApiClient
}

@Immutable
internal sealed interface ServerSharesUiState {
    data object Loading : ServerSharesUiState
    data object Disabled : ServerSharesUiState
    data class Error(val message: String?) : ServerSharesUiState
    data class Loaded(val shares: ImmutableList<SubsonicShare>) : ServerSharesUiState
}

/**
 * Mochi bottom sheet under Server Management listing active Subsonic public shares (`getShares`),
 * with copy-link, system share, and confirmed deletion (`deleteShare`), plus empty and
 * sharing-disabled states.
 */
@Composable
internal fun ServerSharesSheet(
    server: ServerConfig?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    subsonicApiClientOverride: SubsonicApiClient? = null,
) {
    val visible = server != null
    var renderedServer by remember { mutableStateOf<ServerConfig?>(null) }
    if (server != null) renderedServer = server
    val activeServer = server ?: renderedServer ?: return

    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val coroutineScope = rememberCoroutineScope()
    val apiClient = remember(context, subsonicApiClientOverride) {
        subsonicApiClientOverride ?: EntryPointAccessors.fromApplication(
            context.applicationContext,
            ServerSharesEntryPoint::class.java,
        ).subsonicApiClient()
    }

    var uiState by remember(activeServer.id) { mutableStateOf<ServerSharesUiState>(ServerSharesUiState.Loading) }
    var reloadNonce by remember(activeServer.id) { mutableIntStateOf(0) }
    var deletingShareIds by remember(activeServer.id) { mutableStateOf<Set<String>>(emptySet()) }
    var pendingDeleteShare by remember(activeServer.id) { mutableStateOf<SubsonicShare?>(null) }

    LaunchedEffect(visible, activeServer.id, reloadNonce) {
        if (!visible) return@LaunchedEffect
        uiState = ServerSharesUiState.Loading
        uiState = try {
            val shares = apiClient.getShares(activeServer.id)
            ServerSharesUiState.Loaded(shares)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            if (ShareMediaCoordinator.isSubsonicSharingDisabled(err)) {
                ServerSharesUiState.Disabled
            } else {
                ServerSharesUiState.Error(err.message?.takeIf { it.isNotBlank() })
            }
        }
    }

    val colors = AmTheme.colors
    val sheetTitle = stringResource(R.string.server_shares_title)
    val copiedToast = stringResource(R.string.share_link_copied)
    val deletedToast = stringResource(R.string.server_shares_delete_success)
    val deleteFailedToast = stringResource(R.string.server_shares_delete_failed)
    val shareChooserTitle = stringResource(R.string.server_shares_share_action)

    WeiloMochiSheet(
        visible = visible,
        onDismissRequest = {
            pendingDeleteShare = null
            onDismiss()
        },
        detents = listOf(MochiSheetDetent.Medium, MochiSheetDetent.Large),
        initialDetent = MochiSheetDetent.Large,
        title = sheetTitle,
        actions = {
            WeiloMochiIconButton(
                onClick = { reloadNonce += 1 },
                contentDescription = stringResource(R.string.server_shares_refresh),
                enabled = uiState !is ServerSharesUiState.Loading,
                style = MochiButtonStyle.Tonal,
                size = 36.dp,
                modifier = Modifier.testTag("server_shares_refresh"),
            ) {
                WeiloMochiIcon(
                    spec = WeiloMochiIcons.Refresh,
                    tint = if (uiState !is ServerSharesUiState.Loading) colors.labelPrimary else colors.labelTertiary,
                    size = 18.dp,
                )
            }
        },
        modifier = modifier.testTag("server_shares_sheet"),
    ) {
        WeiloMochiSheetContent(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = activeServer.displayName(),
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                color = colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            when (val state = uiState) {
                ServerSharesUiState.Loading -> {
                    ServerSharesLoadingCard()
                }

                ServerSharesUiState.Disabled -> {
                    ServerSharesMessageCard(
                        iconSpec = WeiloMochiIcons.Lock,
                        title = stringResource(R.string.server_shares_disabled_title),
                        body = stringResource(R.string.server_shares_disabled_body),
                    )
                }

                is ServerSharesUiState.Error -> {
                    ServerSharesMessageCard(
                        iconSpec = WeiloMochiIcons.Warning,
                        title = stringResource(R.string.server_shares_error_title),
                        body = state.message ?: stringResource(R.string.server_shares_error_title),
                        actionLabel = stringResource(R.string.server_shares_retry),
                        onAction = { reloadNonce += 1 },
                    )
                }

                is ServerSharesUiState.Loaded -> {
                    if (state.shares.isEmpty()) {
                        ServerSharesMessageCard(
                            iconSpec = WeiloMochiIcons.Link,
                            title = stringResource(R.string.server_shares_empty_title),
                            body = stringResource(R.string.server_shares_empty_body),
                        )
                    } else {
                        state.shares.forEach { share ->
                            val isDeleting = share.id in deletingShareIds
                            ServerShareItemCard(
                                share = share,
                                isDeleting = isDeleting,
                                onCopyLink = {
                                    if (ShareMediaHelper.copyToClipboard(context, sheetTitle, share.url)) {
                                        toastController.showSuccess(copiedToast)
                                    }
                                },
                                onShareLink = {
                                    ShareMediaHelper.shareLink(
                                        context = context,
                                        url = share.url,
                                        title = share.description ?: share.entries.firstOrNull()?.title,
                                        fallbackText = share.description ?: share.entries.firstOrNull()?.title,
                                        chooserTitle = shareChooserTitle,
                                    )
                                },
                                onRequestDelete = {
                                    if (!isDeleting) {
                                        pendingDeleteShare = share
                                    }
                                },
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    val confirmTarget = pendingDeleteShare
    WeiloMochiDialog(
        visible = confirmTarget != null,
        onDismissRequest = { pendingDeleteShare = null },
        title = stringResource(R.string.server_shares_delete_confirm_title),
        message = stringResource(R.string.server_shares_delete_confirm_body),
        actions = listOf(
            weiloDialogAction(
                label = stringResource(R.string.server_settings_cancel),
                role = MochiDialogActionRole.Cancel,
                onClick = { pendingDeleteShare = null },
            ),
            weiloDialogAction(
                label = stringResource(R.string.server_shares_delete_action),
                role = MochiDialogActionRole.Destructive,
                onClick = {
                    val target = confirmTarget ?: return@weiloDialogAction
                    pendingDeleteShare = null
                    deletingShareIds = deletingShareIds + target.id
                    coroutineScope.launch {
                        try {
                            apiClient.deleteShare(activeServer.id, target.id)
                            val current = uiState
                            if (current is ServerSharesUiState.Loaded) {
                                uiState = ServerSharesUiState.Loaded(
                                    current.shares.filterNot { it.id == target.id }.toImmutableList(),
                                )
                            }
                            toastController.showSuccess(deletedToast)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (err: Throwable) {
                            toastController.showError(
                                title = deleteFailedToast,
                                subtitle = err.message?.takeIf { it.isNotBlank() },
                            )
                        } finally {
                            deletingShareIds = deletingShareIds - target.id
                        }
                    }
                },
            ),
        ),
    )
}

@Composable
private fun ServerSharesLoadingCard() {
    val colors = AmTheme.colors
    val shape = remember { MochiRoundedRectangle(22.dp) }
    val container = weiloMochiListColors().container
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(container, shape)
            .border(0.5.dp, colors.glassBorderHighlight, shape)
            .padding(horizontal = 18.dp, vertical = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WeiloMochiActivityIndicator(size = 20.dp, color = colors.labelSecondary)
        Text(
            text = stringResource(R.string.server_shares_loading),
            style = AmTheme.typography.subhead,
            color = colors.labelSecondary,
        )
    }
}

@Composable
private fun ServerSharesMessageCard(
    iconSpec: com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconSpec,
    title: String,
    body: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = AmTheme.colors
    val shape = remember { MochiRoundedRectangle(22.dp) }
    val container = weiloMochiListColors().container
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(container, shape)
            .border(0.5.dp, colors.glassBorderHighlight, shape)
            .padding(horizontal = 18.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            WeiloMochiIcon(
                spec = iconSpec,
                tint = colors.labelSecondary,
                size = 20.dp,
            )
            Text(
                text = title,
                style = AmTheme.typography.headline,
                color = colors.labelPrimary,
            )
        }
        Text(
            text = body,
            style = AmTheme.typography.subhead,
            color = colors.labelSecondary,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(modifier = Modifier.height(4.dp))
            WeiloMochiButton(
                onClick = onAction,
                style = MochiButtonStyle.Tonal,
                minHeight = 36.dp,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Text(
                    text = actionLabel,
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.brandText,
                )
            }
        }
    }
}

@Composable
private fun ServerShareItemCard(
    share: SubsonicShare,
    isDeleting: Boolean,
    onCopyLink: () -> Unit,
    onShareLink: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val colors = AmTheme.colors
    val shape = remember { MochiRoundedRectangle(20.dp) }
    val container = weiloMochiListColors().container
    val title = share.description
        ?: share.entries.firstOrNull()?.title
        ?: stringResource(R.string.server_shares_untitled)
    val visitsLabel = stringResource(R.string.server_shares_visits, share.visitCount)
    val tracksLabel = if (share.entries.isNotEmpty()) {
        stringResource(R.string.server_shares_tracks_count, share.entries.size)
    } else {
        null
    }
    val expiresFormatted = remember(share.expiresAtEpochMs, share.expires) {
        formatShareDate(share.expiresAtEpochMs, share.expires)
    }
    val expiresLabel = if (expiresFormatted != null) {
        stringResource(R.string.server_shares_expires, expiresFormatted)
    } else {
        stringResource(R.string.server_shares_never_expires)
    }
    val metadataLine = remember(tracksLabel, visitsLabel, expiresLabel) {
        listOfNotNull(tracksLabel, visitsLabel, expiresLabel).joinToString(" · ")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("server_share_row_${share.id}")
            .clip(shape)
            .background(container, shape)
            .border(0.5.dp, colors.glassBorderHighlight, shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = AmTheme.typography.headline,
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = share.url,
            style = AmTheme.typography.caption1,
            color = colors.brandText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = metadataLine,
            style = AmTheme.typography.caption1.tabularNumbers,
            color = colors.labelSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeiloMochiButton(
                onClick = onCopyLink,
                enabled = !isDeleting,
                style = MochiButtonStyle.Tonal,
                minHeight = 34.dp,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                yieldToScroll = true,
                modifier = Modifier.testTag("server_share_copy_${share.id}"),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    WeiloMochiIcon(
                        spec = WeiloMochiIcons.Link,
                        tint = if (!isDeleting) colors.brandText else colors.labelTertiary,
                        size = 15.dp,
                    )
                    Text(
                        text = stringResource(R.string.server_shares_copy_action),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = if (!isDeleting) colors.brandText else colors.labelTertiary,
                    )
                }
            }
            WeiloMochiButton(
                onClick = onShareLink,
                enabled = !isDeleting,
                style = MochiButtonStyle.Tonal,
                minHeight = 34.dp,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                yieldToScroll = true,
                modifier = Modifier.testTag("server_share_send_${share.id}"),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Image(
                        painter = rememberVectorPainter(AmIcons.Share),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(
                            if (!isDeleting) colors.labelPrimary else colors.labelTertiary,
                        ),
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.server_shares_share_action),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = if (!isDeleting) colors.labelPrimary else colors.labelTertiary,
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            Box(contentAlignment = Alignment.Center) {
                if (isDeleting) {
                    WeiloMochiActivityIndicator(size = 18.dp, color = colors.destructive)
                } else {
                    WeiloMochiIconButton(
                        onClick = onRequestDelete,
                        contentDescription = stringResource(R.string.server_shares_delete_action),
                        style = MochiButtonStyle.Tonal,
                        destructive = true,
                        size = 34.dp,
                        yieldToScroll = true,
                        modifier = Modifier.testTag("server_share_delete_${share.id}"),
                    ) {
                        WeiloMochiIcon(
                            spec = WeiloMochiIcons.Trash,
                            tint = colors.destructive,
                            size = 16.dp,
                        )
                    }
                }
            }
        }
    }
}

private fun formatShareDate(epochMs: Long?, raw: String?): String? {
    if (epochMs != null && epochMs > 0L) {
        return runCatching {
            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                .withLocale(Locale.getDefault())
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(epochMs))
        }.getOrNull()
    }
    return raw?.trim()?.takeIf { it.isNotEmpty() }?.substringBefore('T')
}
