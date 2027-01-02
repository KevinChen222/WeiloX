package com.amplayer.navidrome.ui.album

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTrackListSkeleton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.AlbumCacheConfirmOutcome
import com.amplayer.navidrome.ui.AlbumDetailTrackListState
import com.amplayer.navidrome.ui.AlbumMetadataFormatter
import com.amplayer.navidrome.ui.DetailCornerActionCapsule
import com.amplayer.navidrome.ui.DetailCornerBackButton
import com.amplayer.navidrome.ui.DetailCornerGlassSpec
import com.amplayer.navidrome.ui.DetailCornerMoreButton
import com.amplayer.navidrome.ui.DetailCornerTopBar
import com.amplayer.navidrome.ui.artwork.resolveAlbumDetailTopBarTitleHorizontalClearance
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import com.amplayer.navidrome.ui.resolveAlbumCacheConfirmOutcome
import com.amplayer.navidrome.ui.showAlbumMenu
import com.amplayer.navidrome.ui.showNotice
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.effect.mask.MochiSmoothGradient

@Composable
internal fun AlbumDetailLoadingSkeleton(
    isLightBackdrop: Boolean,
    hairlineDivider: Color,
) {
    val skeletonColor = if (isLightBackdrop) {
        Color.Black.copy(alpha = 0.085f)
    } else {
        Color.White.copy(alpha = 0.14f)
    }
    WeiloMochiTrackListSkeleton(
        loading = true,
        rowCount = 6,
        showRankSlot = true,
        rankSlotWidth = ALBUM_TRACK_NUMBER_SLOT_WIDTH,
        leadingStartGutter = ALBUM_CONTENT_HORIZONTAL_PADDING,
        showArtwork = false,
        showSubtitle = false,
        showTrailingActionSlot = true,
        rowMinHeight = ALBUM_TRACK_ROW_HEIGHT,
        horizontalPadding = 0.dp,
        verticalRowPadding = 0.dp,
        itemSpacing = ALBUM_TRACK_NUMBER_TITLE_GAP,
        showTopDivider = true,
        dividerStartIndent = ALBUM_TRACK_DIVIDER_START_INDENT,
        dividerEndIndent = ALBUM_CONTENT_HORIZONTAL_PADDING,
        dividerColor = hairlineDivider,
        skeletonColor = skeletonColor,
        modifier = Modifier.testTag("album_detail_loading"),
    )
}

@Composable
internal fun AlbumDiscHeader(
    discNum: Int,
    discTitle: String?,
    primaryInk: Color,
    hairlineDivider: Color,
) {
    Column(
        modifier = Modifier.padding(
            start = ALBUM_CONTENT_HORIZONTAL_PADDING,
            end = ALBUM_CONTENT_HORIZONTAL_PADDING,
            top = 14.dp,
            bottom = 4.dp,
        ),
    ) {
        Text(
            text = if (!discTitle.isNullOrBlank()) {
                stringResource(R.string.bm_disc_title_named, discNum, discTitle)
            } else {
                stringResource(R.string.bm_disc_title, discNum)
            },
            style = AmTheme.typography.headline,
            color = primaryInk,
            modifier = Modifier.testTag("disc_header_$discNum"),
        )
        Spacer(modifier = Modifier.height(6.dp))
        AmHairlineDivider(color = hairlineDivider)
    }
}

@Composable
internal fun AlbumSongsPaginationFooter(
    isLoadingMoreSongs: Boolean,
    hasMoreSongs: Boolean,
    loadMoreSongsError: String?,
    onLoadMoreSongs: (() -> Unit)?,
    primaryInk: Color,
    secondaryInk: Color,
    actionCircleFill: Color,
    actionCircleBorder: Color,
) {
    val footerButtonColors = weiloMochiButtonColors(style = MochiButtonStyle.Tonal).copy(
        container = actionCircleFill,
        content = primaryInk,
        outline = actionCircleBorder,
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = ALBUM_CONTENT_HORIZONTAL_PADDING,
                vertical = 12.dp,
            )
            .testTag("album_songs_pagination_footer"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (isLoadingMoreSongs) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WeiloMochiActivityIndicator(size = 16.dp, color = primaryInk)
                Text(
                    text = stringResource(R.string.album_songs_loading_more),
                    style = AmTheme.typography.caption1,
                    color = secondaryInk,
                )
            }
        } else if (hasMoreSongs && onLoadMoreSongs != null) {
            if (!loadMoreSongsError.isNullOrBlank()) {
                Text(
                    text = loadMoreSongsError,
                    style = AmTheme.typography.caption1.copy(textAlign = TextAlign.Center),
                    color = secondaryInk,
                )
            }
            WeiloMochiButton(
                onClick = onLoadMoreSongs,
                style = MochiButtonStyle.Tonal,
                colors = footerButtonColors,
                yieldToScroll = true,
                minHeight = 40.dp,
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                modifier = Modifier.testTag("album_load_more_songs_btn"),
            ) {
                Text(
                    text = stringResource(
                        if (!loadMoreSongsError.isNullOrBlank()) {
                            R.string.album_songs_retry_load_more
                        } else {
                            R.string.album_songs_load_more
                        },
                    ),
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = primaryInk,
                )
            }
        }
    }
}

@Composable
internal fun AlbumDetailFooterBlock(
    album: Album,
    songs: List<Song>,
    primaryInk: Color,
    secondaryInk: Color,
    hairlineDivider: Color,
    actionCircleFill: Color,
    hasMoreSongs: Boolean = false,
) {
    val context = LocalContext.current
    val releaseDateLabel = remember(album.originalReleaseDate, album.year, context) {
        AlbumDetailMetadataHelper.formatPrecisionReleaseDate(album, context)
    }
    val footerSummary = remember(songs, album.songCount, hasMoreSongs, context) {
        AlbumMetadataFormatter.formatPagedAlbumFooterSummary(
            loadedSongCount = songs.size,
            albumTotalSongCount = album.songCount,
            hasMoreSongs = hasMoreSongs,
            totalDurationMs = songs.sumOf { it.durationMs },
            context = context,
        )
    }
    val footerCopyright = remember(album.copyright) {
        AlbumMetadataFormatter.normalizeAlbumCopyright(album.copyright)
    }
    val releaseDetails = remember(album, songs, footerCopyright) {
        AlbumDetailMetadataHelper.resolveAlbumReleaseDetails(album, songs, footerCopyright)
    }
    val copyrightInk = remember(secondaryInk) {
        secondaryInk.copy(alpha = (secondaryInk.alpha * 0.85f).coerceIn(0.38f, 0.58f))
    }
    val footerLabel = remember(releaseDateLabel, footerSummary) {
        listOfNotNull(releaseDateLabel, footerSummary.takeIf { it.isNotEmpty() })
            .joinToString(AlbumMetadataFormatter.METADATA_DOT_SEPARATOR)
    }
    if (releaseDateLabel != null || footerSummary.isNotEmpty() || footerCopyright != null || releaseDetails.hasAny) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("album_detail_footer")
                .automationTarget("library.album.detail.footer", AutomationTargetType.SECTION, label = footerLabel, value = footerLabel, interactive = false)
                .padding(start = ALBUM_CONTENT_HORIZONTAL_PADDING, end = ALBUM_CONTENT_HORIZONTAL_PADDING, top = 2.dp),
        ) {
            AmHairlineDivider(color = hairlineDivider)
            Spacer(modifier = Modifier.height(14.dp))
            if (releaseDateLabel != null) {
                Text(
                    text = releaseDateLabel,
                    style = AmTheme.typography.caption1.copy(fontSize = 13.sp, lineHeight = 17.sp).tabularNumbers,
                    color = secondaryInk,
                    modifier = Modifier.testTag("album_detail_release_date"),
                )
                if (footerSummary.isNotEmpty()) Spacer(modifier = Modifier.height(2.dp))
            }
            if (footerSummary.isNotEmpty()) {
                Text(
                    text = footerSummary,
                    style = AmTheme.typography.caption1.copy(fontSize = 13.sp, lineHeight = 17.sp).tabularNumbers,
                    color = secondaryInk,
                    modifier = Modifier.testTag("album_detail_footer_summary"),
                )
            }
            if (footerCopyright != null) {
                if (releaseDateLabel != null || footerSummary.isNotEmpty()) Spacer(modifier = Modifier.height(6.dp))
                AlbumCopyrightBlock(copyright = footerCopyright, textColor = copyrightInk, actionColor = primaryInk)
            }
            if (releaseDetails.hasAny) {
                Spacer(modifier = Modifier.height(6.dp))
                AlbumReleaseDetailsBlock(details = releaseDetails, badgeFill = actionCircleFill, primaryInk = primaryInk, secondaryInk = copyrightInk)
            }
        }
    }
}

@Composable
internal fun AlbumDescriptionBlock(
    description: String,
    textColor: Color,
    actionColor: Color,
    modifier: Modifier = Modifier,
) {
    var expanded by remember(description) { mutableStateOf(false) }
    var isTruncated by remember(description) { mutableStateOf(false) }
    val showMoreButton = !expanded && isTruncated
    val bodyStyle = AmTheme.typography.subhead.copy(
        fontSize = 14.5.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    )

    val moreLabel = stringResource(R.string.bm_more)
    val collapseLabel = stringResource(R.string.bm_collapse)
    val canToggle = isTruncated || expanded
    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("album_detail_description")
                .automationTarget(
                    id = "library.album.detail.description",
                    type = AutomationTargetType.SECTION,
                    label = description.take(120),
                    selected = expanded,
                    value = if (expanded) "expanded" else "collapsed",
                    interactive = canToggle,
                    onClick = if (canToggle) { { expanded = !expanded } } else null,
                )
                .clickable(
                    enabled = canToggle,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    expanded = !expanded
                },
        ) {
            BasicText(
                text = description,
                style = bodyStyle.copy(color = textColor),
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Clip,
                onTextLayout = { layoutResult ->
                    if (!expanded) {
                        isTruncated = layoutResult.hasVisualOverflow
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        if (showMoreButton) {
                            compositingStrategy = CompositingStrategy.Offscreen
                        }
                    }
                    .drawWithCache {
                        val lineHeightPx = 21.dp.toPx().coerceAtMost(size.height)
                        val fadeTop = (size.height - lineHeightPx).coerceAtLeast(0f)
                        val maskWidth = 78.dp.toPx().coerceAtMost(size.width)
                        val maskStartX = (size.width - maskWidth).coerceAtLeast(0f)
                        val fadeSolidX = maskStartX + maskWidth * 0.64f
                        val maskBrush = if (size.width > 0f && size.height > 0f) {
                            MochiSmoothGradient.horizontal(
                                from = Color.Transparent,
                                to = Color.Black,
                                startX = maskStartX,
                                endX = fadeSolidX,
                            )
                        } else {
                            null
                        }
                        onDrawWithContent {
                            drawContent()
                            if (showMoreButton && maskBrush != null) {
                                drawRect(
                                    brush = maskBrush,
                                    topLeft = Offset(maskStartX, fadeTop),
                                    size = Size(maskWidth, size.height - fadeTop),
                                    blendMode = BlendMode.DstOut,
                                )
                            }
                        }
                    },
            )

            if (showMoreButton) {
                Text(
                    text = moreLabel,
                    style = bodyStyle.copy(fontWeight = FontWeight.Bold),
                    color = actionColor,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .testTag("album_detail_description_more")
                        .automationTarget(
                            id = "library.album.detail.description.toggle",
                            type = AutomationTargetType.BUTTON,
                            label = moreLabel,
                            selected = false,
                            value = "collapsed",
                            onClick = { expanded = true },
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = { expanded = true },
                        )
                        .padding(start = 6.dp),
                )
            }
        }

        if (expanded) {
            Text(
                text = collapseLabel,
                style = bodyStyle.copy(fontWeight = FontWeight.Bold),
                color = actionColor,
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(top = 4.dp)
                    .testTag("album_detail_description_collapse")
                    .automationTarget(
                        id = "library.album.detail.description.toggle",
                        type = AutomationTargetType.BUTTON,
                        label = collapseLabel,
                        selected = true,
                        value = "expanded",
                        onClick = { expanded = false },
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = { expanded = false },
                    ),
            )
        }
    }
}

@Composable
internal fun AlbumDetailEmptyStatusBlock(
    title: String?,
    message: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    primaryInk: Color,
    secondaryInk: Color,
    buttonFill: Color,
    buttonBorder: Color,
    containerTestTag: String,
    actionTestTag: String,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
    primaryActionTestTag: String = "",
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(containerTestTag)
            .padding(horizontal = ALBUM_CONTENT_HORIZONTAL_PADDING, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                style = AmTheme.typography.headline.copy(textAlign = TextAlign.Center),
                color = primaryInk,
            )
        }
        if (message.isNotBlank()) {
            Text(
                text = message,
                style = AmTheme.typography.subhead.copy(textAlign = TextAlign.Center),
                color = secondaryInk,
            )
        }
        val hasPrimary = !primaryActionLabel.isNullOrBlank() && onPrimaryAction != null
        val hasSecondary = !actionLabel.isNullOrBlank() && onAction != null
        if (hasPrimary || hasSecondary) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasPrimary) {
                    WeiloMochiButton(
                        onClick = onPrimaryAction!!,
                        style = MochiButtonStyle.Filled,
                        yieldToScroll = true,
                        minHeight = 40.dp,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                        modifier = Modifier.then(
                            if (primaryActionTestTag.isNotEmpty()) Modifier.testTag(primaryActionTestTag) else Modifier,
                        ),
                    ) {
                        Text(
                            text = primaryActionLabel!!,
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }
                }
                if (hasSecondary) {
                    val baseTonal = weiloMochiButtonColors(style = MochiButtonStyle.Tonal)
                    val actionColors = remember(baseTonal, buttonFill, primaryInk) {
                        baseTonal.copy(
                            container = buttonFill,
                            content = primaryInk,
                            glow = primaryInk.copy(alpha = 0.22f),
                        )
                    }
                    WeiloMochiButton(
                        onClick = onAction!!,
                        style = MochiButtonStyle.Tonal,
                        yieldToScroll = true,
                        minHeight = 40.dp,
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                        colors = actionColors,
                        modifier = Modifier.then(if (actionTestTag.isNotEmpty()) Modifier.testTag(actionTestTag) else Modifier),
                    ) {
                        Text(
                            text = actionLabel!!,
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = primaryInk,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun AlbumDetailRefreshErrorBanner(
    errorMessage: String,
    onRetry: () -> Unit,
    primaryInk: Color,
    secondaryInk: Color,
    bannerFill: Color,
    bannerBorder: Color,
) {
    val bannerShape = remember { ContinuousRoundedRectangle(14.dp) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ALBUM_CONTENT_HORIZONTAL_PADDING, vertical = 8.dp)
            .clip(bannerShape)
            .background(bannerFill, bannerShape)
            .border(0.75.dp, bannerBorder, bannerShape)
            .testTag("album_detail_refresh_error_banner")
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.bm_album_refresh_failed_cached),
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                color = primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = errorMessage,
                style = AmTheme.typography.caption1,
                color = secondaryInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val baseTonal = weiloMochiButtonColors(style = MochiButtonStyle.Tonal)
        val retryColors = remember(baseTonal, bannerFill, primaryInk) {
            baseTonal.copy(
                container = bannerFill,
                content = primaryInk,
                glow = primaryInk.copy(alpha = 0.22f),
            )
        }
        WeiloMochiButton(
            onClick = onRetry,
            style = MochiButtonStyle.Tonal,
            yieldToScroll = true,
            minHeight = 32.dp,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            colors = retryColors,
            modifier = Modifier.testTag("album_detail_refresh_retry_button"),
        ) {
            Text(
                text = stringResource(R.string.bm_retry),
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                color = primaryInk,
            )
        }
    }
}

private const val ALBUM_DETAIL_MORE_ANCHOR_ID: String = "album_detail_more"

@Composable
internal fun AlbumDetailNonContentStatusBlock(
    trackListState: AlbumDetailTrackListState,
    isLightBackdrop: Boolean,
    hairlineDivider: Color,
    errorMessage: String?,
    errorRemediation: PluginErrorRemediation?,
    onRetry: (() -> Unit)?,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)?,
    primaryInk: Color,
    secondaryInk: Color,
    actionCircleFill: Color,
    actionCircleBorder: Color,
) {
    when (trackListState) {
        AlbumDetailTrackListState.LOADING -> {
            AlbumDetailLoadingSkeleton(
                isLightBackdrop = isLightBackdrop,
                hairlineDivider = hairlineDivider,
            )
        }

        AlbumDetailTrackListState.EMPTY_ERROR -> {
            val remediationLabel = when (errorRemediation) {
                PluginErrorRemediation.SIGN_IN ->
                    stringResource(R.string.plugin_error_action_sign_in)
                PluginErrorRemediation.CONFIGURE_VARS ->
                    stringResource(R.string.plugin_error_action_configure)
                null -> null
            }
            AlbumDetailEmptyStatusBlock(
                title = stringResource(R.string.bm_album_load_failed_title),
                message = errorMessage.orEmpty(),
                actionLabel = if (onRetry != null) stringResource(R.string.bm_retry) else null,
                onAction = onRetry,
                primaryActionLabel = if (remediationLabel != null && onOpenPluginAuth != null) remediationLabel else null,
                onPrimaryAction = if (errorRemediation != null && onOpenPluginAuth != null) {
                    { onOpenPluginAuth(errorRemediation.toInitialAuthTab()) }
                } else {
                    null
                },
                primaryActionTestTag = "album_detail_remediate_button",
                primaryInk = primaryInk,
                secondaryInk = secondaryInk,
                buttonFill = actionCircleFill,
                buttonBorder = actionCircleBorder,
                containerTestTag = "album_detail_error_state",
                actionTestTag = "album_detail_retry_button",
            )
        }

        AlbumDetailTrackListState.EMPTY_OFFLINE -> {
            AlbumDetailEmptyStatusBlock(
                title = null,
                message = stringResource(R.string.bm_album_offline_not_cached),
                actionLabel = null,
                onAction = null,
                primaryInk = primaryInk,
                secondaryInk = secondaryInk,
                buttonFill = actionCircleFill,
                buttonBorder = actionCircleBorder,
                containerTestTag = "album_detail_offline_empty",
                actionTestTag = "",
            )
        }

        AlbumDetailTrackListState.EMPTY_NO_TRACKS -> {
            AlbumDetailEmptyStatusBlock(
                title = null,
                message = stringResource(R.string.bm_album_empty_tracks),
                actionLabel = if (onRetry != null) stringResource(R.string.bm_refresh_again) else null,
                onAction = onRetry,
                primaryInk = primaryInk,
                secondaryInk = secondaryInk,
                buttonFill = actionCircleFill,
                buttonBorder = actionCircleBorder,
                containerTestTag = "album_detail_empty_state",
                actionTestTag = "album_detail_refetch_button",
            )
        }

        AlbumDetailTrackListState.CONTENT -> Unit
    }
}

@Composable
internal fun AlbumDetailTopBar(
    album: Album?,
    songs: List<Song>,
    downloadedSongIds: ImmutableSet<String>,
    isLightBackdrop: Boolean,
    ambientPalette: ArtworkPalette,
    cornerGlassSpecProvider: () -> DetailCornerGlassSpec,
    animatedTopBarIconInk: Color,
    topScrimBaseColor: Color,
    topScrimAlphaProvider: () -> Float,
    enableTopProgressiveBlur: Boolean,
    canSampleTopProgressiveBlur: () -> Boolean,
    pinnedTitleAlphaState: State<Float>,
    topChromeAlphaProvider: (() -> Float)?,
    activeGlassBackdrop: LiquidBackdrop,
    appMenuBackdrop: LiquidBackdrop?,
    glassTier: LiquidGlassTier,
    contextMenu: AmContextMenuState?,
    toastController: WeiloToastController,
    playlistActions: PlaylistActions,
    onBack: () -> Unit,
    onPlayNext: (Song) -> Unit,
    onPlayLater: (Song) -> Unit,
    onPlayAlbumNext: ((List<Song>) -> Unit)?,
    onPlayAlbumLater: ((List<Song>) -> Unit)?,
    onDownloadAlbum: ((Album, List<Song>) -> Unit)?,
    onToggleFavoriteAlbum: ((Album) -> Unit)?,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val view = LocalView.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val cornerGlassSpec = cornerGlassSpecProvider()

    Box(modifier = Modifier.fillMaxWidth()) {
        AmTopProgressiveScrim(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(AmTopChromeMetrics.progressiveScrimHeight(statusBarTop)),
            baseColor = topScrimBaseColor,
            alphaProvider = topScrimAlphaProvider,
            backdrop = activeGlassBackdrop,
            enableProgressiveBlur = enableTopProgressiveBlur,
            canSampleBackdrop = canSampleTopProgressiveBlur,
        )

        DetailCornerTopBar(
            topChromeAlphaProvider = topChromeAlphaProvider,
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
        DetailCornerBackButton(
            onClick = onBack, spec = cornerGlassSpec, iconTint = animatedTopBarIconInk,
            backdrop = activeGlassBackdrop, glassTier = glassTier, canSampleBackdrop = { true },
            liveSpecProvider = cornerGlassSpecProvider, testTag = "album_detail_back",
            modifier = Modifier.align(Alignment.CenterStart).automationTarget("library.album.detail.back", AutomationTargetType.BUTTON, onClick = onBack),
        )

        MochiText(
            text = album?.title ?: "",
            style = AmTheme.typography.navInlineTitle.copy(textAlign = TextAlign.Center),
            color = animatedTopBarIconInk, maxLines = 1, overflow = TextOverflow.Ellipsis, minFontScale = 0.85f,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = resolveAlbumDetailTopBarTitleHorizontalClearance(album != null && !album.serverId.isLocalFolderId))
                .graphicsLayer { alpha = pinnedTitleAlphaState.value },
        )

        if (album != null) {
            val songActions = LocalSongActions.current
            val isLocalAlbum = album.serverId.isLocalFolderId
            val allDownloaded = songs.isNotEmpty() && songs.all { it.id in downloadedSongIds }
            val openAlbumMoreMenu: (Rect) -> Unit = { bounds ->
                val anchorY = (bounds.center.y / view.height.coerceAtLeast(1).toFloat()).coerceIn(0.05f, 0.95f)
                contextMenu?.showAlbumMenu(
                    album = album,
                    anchorYFraction = anchorY,
                    anchorBoundsInRoot = bounds,
                    anchorId = ALBUM_DETAIL_MORE_ANCHOR_ID,
                    isDarkSurface = !isLightBackdrop,
                    ambientPalette = ambientPalette,
                    backdrop = appMenuBackdrop,
                    context = context,
                    toastController = toastController,
                    isDownloaded = allDownloaded,
                    accentColor = colors.brandPrimary,
                    onPlayNext = {
                        if (songs.isNotEmpty()) {
                            if (onPlayAlbumNext != null) onPlayAlbumNext(songs) else songs.firstOrNull()?.let(onPlayNext)
                            toastController.showSuccess(context.getString(R.string.bm_toast_added_play_next), album.title)
                        }
                    },
                    onPlayLater = {
                        if (songs.isNotEmpty()) {
                            if (onPlayAlbumLater != null) onPlayAlbumLater(songs) else songs.firstOrNull()?.let(onPlayLater)
                            toastController.showSuccess(context.getString(R.string.bm_toast_added_play_later), album.title)
                        }
                    },
                    onOpenDetail = {},
                    onDownloadAlbum = if (!isLocalAlbum && onDownloadAlbum != null) { targetAlbum ->
                        val outcome = resolveAlbumCacheConfirmOutcome(false, allDownloaded, songs.isNotEmpty(), true)
                        if (outcome == AlbumCacheConfirmOutcome.START_DOWNLOAD) onDownloadAlbum(targetAlbum, songs)
                        outcome.showNotice(toastController, context)
                    } else null,
                    onToggleFavorite = onToggleFavoriteAlbum?.let { handler ->
                        { targetAlbum ->
                            handler(targetAlbum)
                            val msgRes = if (targetAlbum.isStarred) R.string.bm_album_unfavorited else R.string.bm_album_favorited
                            toastController.showSuccess(context.getString(msgRes), targetAlbum.title)
                        }
                    },
                    onShare = if (!isLocalAlbum) { targetAlbum -> songActions.shareAlbum(targetAlbum) } else null,
                    onAddToPlaylist = { targetAlbum ->
                        if (songs.isNotEmpty() && songs.size == targetAlbum.songCount) {
                            playlistActions.add(songs)
                        } else {
                            playlistActions.addAlbum(targetAlbum)
                        }
                    },
                    onGoToArtists = onGoToArtists,
                )
            }
            var moreTriggerBounds by remember { mutableStateOf(Rect.Zero) }
            if (isLocalAlbum) {
                DetailCornerMoreButton(
                    spec = cornerGlassSpec, iconTint = animatedTopBarIconInk, backdrop = activeGlassBackdrop,
                    anchorId = ALBUM_DETAIL_MORE_ANCHOR_ID, contentDescription = stringResource(R.string.bm_more_options),
                    testTag = "album_detail_more", onOpenMenu = { _, bounds -> openAlbumMoreMenu(bounds) },
                    glassTier = glassTier, canSampleBackdrop = { true }, liveSpecProvider = cornerGlassSpecProvider,
                    modifier = Modifier.align(Alignment.CenterEnd).onGloballyPositioned { if (it.isAttached) moreTriggerBounds = it.boundsInRoot() }
                        .automationTarget("library.album.detail.more", AutomationTargetType.BUTTON, onClick = { openAlbumMoreMenu(moreTriggerBounds) }),
                )
            } else {
                val shareLabel = stringResource(R.string.bm_album_share_a11y)
                DetailCornerActionCapsule(
                    spec = cornerGlassSpec, backdrop = activeGlassBackdrop, glassTier = glassTier,
                    canSampleBackdrop = { true }, liveSpecProvider = cornerGlassSpecProvider,
                    primaryActionContentDescription = shareLabel, primaryActionTestTag = "album_detail_share",
                    onPrimaryActionClick = { songActions.shareAlbum(album) }, moreAnchorId = ALBUM_DETAIL_MORE_ANCHOR_ID,
                    moreTestTag = "album_detail_more", moreIconTint = animatedTopBarIconInk, onOpenMoreMenu = openAlbumMoreMenu,
                    modifier = Modifier.align(Alignment.CenterEnd).onGloballyPositioned { if (it.isAttached) moreTriggerBounds = it.boundsInRoot() }
                        .automationTarget("library.album.detail.more", AutomationTargetType.BUTTON, onClick = { openAlbumMoreMenu(moreTriggerBounds) }),
                ) {
                    Box(
                        modifier = Modifier.matchParentSize().automationTarget("library.album.detail.share", AutomationTargetType.BUTTON, label = shareLabel, onClick = { songActions.shareAlbum(album) }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(painter = rememberVectorPainter(AmIcons.Share), contentDescription = null, colorFilter = ColorFilter.tint(animatedTopBarIconInk), modifier = Modifier.offset(x = (-1).dp, y = (-0.5).dp).size(22.dp))
                    }
                }
            }
        }
    }
    }
}
