package com.amplayer.navidrome.ui.artist.ios27

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.ui.ARTIST_DETAIL_MORE_ANCHOR_ID
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_CUSTOM_PHOTO
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_FAVORITE
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_PLAY
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_RESET_PHOTO
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_SHARE
import com.amplayer.navidrome.ui.ARTIST_MENU_ACTION_SHUFFLE
import com.amplayer.navidrome.ui.DetailCornerActionCapsule
import com.amplayer.navidrome.ui.DetailCornerBackButton
import com.amplayer.navidrome.ui.DetailCornerChromeMetrics
import com.amplayer.navidrome.ui.DetailCornerMoreButton
import com.amplayer.navidrome.ui.artist.ArtistTopChromeActions
import com.amplayer.navidrome.ui.artist.ArtistTopChromeUiState
import com.amplayer.navidrome.ui.buildArtistMoreMenuActions
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.resolveArtistAlbumSortOrderFromMenuAction

private val IOS27_TOP_BAR_HORIZONTAL_INSET = 16.dp

@Composable
internal fun ArtistIos27TopChrome(
    state: ArtistTopChromeUiState,
    actions: ArtistTopChromeActions,
    scrimBaseColor: Color,
    modifier: Modifier = Modifier,
) {
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val isDarkMenuSurface = AmTheme.colors.isDark
    val view = LocalView.current
    val statusBarTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val favoriteActiveTint = AmTheme.colors.brandPrimary
    val isStarred = state.isFavorite
    val starIcon = WeiloMochiIcons.star(selected = isStarred)
    val shareIcon = WeiloMochiIcons.share()
    val customPhotoIcon = WeiloMochiIcons.image(selected = false)
    val resetPhotoIcon = WeiloMochiIcons.refresh()
    val checkmarkIcon = WeiloMochiIcons.checkmark()
    val backDescription = stringResource(R.string.bm_back)
    val moreDescription = stringResource(R.string.bm_more)
    val shareLabel = stringResource(R.string.artist_action_share)
    val customPhotoLabel = stringResource(R.string.custom_artist_photo_action)
    val resetPhotoLabel = stringResource(R.string.reset_artist_photo_action)
    val onShareAction = actions.onShareArtist
    val showShareButton = state.canShare && onShareAction != null
    var moreAnchorBounds by remember { mutableStateOf<Rect?>(null) }

    val openArtistMoreMenu: (Rect) -> Unit = { bounds ->
        val rootHeight = view.height.coerceAtLeast(1).toFloat()
        val anchorY = (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
        val menuActions = buildArtistMoreMenuActions(
            hasAlbums = state.hasPlayableContent,
            canToggleFavorite = state.canToggleFavorite,
            isStarred = isStarred,
            selectedSortOrder = state.selectedSortOrder,
            activeTint = favoriteActiveTint,
            canCustomizePhoto = state.artist != null,
            hasCustomPhoto = state.hasCustomPhoto,
            customPhotoLabel = customPhotoLabel,
            resetPhotoLabel = resetPhotoLabel,
            starIcon = starIcon,
            customPhotoIcon = customPhotoIcon,
            resetPhotoIcon = resetPhotoIcon,
            selectedSortIcon = checkmarkIcon,
            canShare = showShareButton,
            shareLabel = shareLabel,
            shareIcon = shareIcon,
        )
        contextMenu?.show(
            header = null,
            actions = menuActions,
            anchorYFraction = anchorY,
            anchorBoundsInRoot = bounds,
            anchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
            isDarkSurface = isDarkMenuSurface,
            backdrop = appMenuBackdrop,
            onAction = { action ->
                when (action.id) {
                    ARTIST_MENU_ACTION_PLAY -> actions.onPlay()
                    ARTIST_MENU_ACTION_SHUFFLE -> actions.onShuffle()
                    ARTIST_MENU_ACTION_FAVORITE -> actions.onToggleFavorite?.invoke()
                    ARTIST_MENU_ACTION_SHARE -> onShareAction?.invoke()
                    ARTIST_MENU_ACTION_CUSTOM_PHOTO -> actions.onPickCustomPhoto()
                    ARTIST_MENU_ACTION_RESET_PHOTO -> actions.onResetCustomPhoto()
                    else -> resolveArtistAlbumSortOrderFromMenuAction(action.id)
                        ?.let(actions.onSelectSortOrder)
                }
            },
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .albumZoomSourceTopChrome(state.topChromeKey),
    ) {
        AmTopProgressiveScrim(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(AmTopChromeMetrics.progressiveScrimHeight(statusBarTopDp)),
            baseColor = scrimBaseColor,
            alphaProvider = state.topFeatherAlphaProvider,
            backdrop = state.backdrop,
            enableProgressiveBlur = !state.isNavTransitioning,
            canSampleBackdrop = state.canSampleBackdrop,
        )

        // Center stays intentionally empty on iOS 27 (no pinned top-bar artist title).
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(
                    top = DetailCornerChromeMetrics.TopOffset,
                    start = IOS27_TOP_BAR_HORIZONTAL_INSET,
                    end = IOS27_TOP_BAR_HORIZONTAL_INSET,
                )
                .height(DetailCornerChromeMetrics.ControlHeight),
        ) {
            DetailCornerBackButton(
                onClick = actions.onBack,
                spec = state.leftGlassSpec,
                iconTint = state.leftGlassSpec.iconTint,
                backdrop = state.backdrop,
                canSampleBackdrop = state.canSampleBackdrop,
                testTag = "artist_detail_back",
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .automationTarget(
                        id = "library.artist.detail.back",
                        type = AutomationTargetType.BUTTON,
                        label = backDescription,
                        onClick = actions.onBack,
                    ),
            )

            Box(modifier = Modifier.align(Alignment.CenterEnd)) {
                if (state.canShare && onShareAction != null) {
                    DetailCornerActionCapsule(
                        spec = state.rightGlassSpec,
                        backdrop = state.backdrop,
                        canSampleBackdrop = state.canSampleBackdrop,
                        primaryActionContentDescription = shareLabel,
                        primaryActionTestTag = "artist_detail_share",
                        primaryActionEnabled = true,
                        onPrimaryActionClick = onShareAction,
                        moreAnchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                        moreTestTag = "artist_detail_more",
                        moreIconTint = state.rightGlassSpec.iconTint,
                        onOpenMoreMenu = openArtistMoreMenu,
                    ) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .automationTarget(
                                    id = "library.artist.detail.share",
                                    type = AutomationTargetType.BUTTON,
                                    label = shareLabel,
                                    enabled = true,
                                    onClick = onShareAction,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = rememberVectorPainter(shareIcon),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(state.rightGlassSpec.iconTint),
                                modifier = Modifier
                                    .offset(x = (-1).dp)
                                    .size(21.dp),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .size(
                                width = DetailCornerChromeMetrics.PillSlotWidth,
                                height = DetailCornerChromeMetrics.ControlHeight,
                            )
                            .onGloballyPositioned { coords ->
                                if (coords.isAttached) moreAnchorBounds = coords.boundsInRoot()
                            }
                            .automationTarget(
                                id = "library.artist.detail.more",
                                type = AutomationTargetType.BUTTON,
                                label = moreDescription,
                                onClick = {
                                    val fallbackBounds = Rect(0f, 0f, view.width.toFloat(), 120f)
                                    openArtistMoreMenu(moreAnchorBounds ?: fallbackBounds)
                                },
                            ),
                    )
                } else {
                    DetailCornerMoreButton(
                        spec = state.rightGlassSpec,
                        iconTint = state.rightGlassSpec.iconTint,
                        backdrop = state.backdrop,
                        anchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                        contentDescription = moreDescription,
                        testTag = "artist_detail_more",
                        canSampleBackdrop = state.canSampleBackdrop,
                        onOpenMenu = { _, bounds -> openArtistMoreMenu(bounds) },
                        modifier = Modifier
                            .onGloballyPositioned { coords ->
                                if (coords.isAttached) moreAnchorBounds = coords.boundsInRoot()
                            }
                            .automationTarget(
                                id = "library.artist.detail.more",
                                type = AutomationTargetType.BUTTON,
                                label = moreDescription,
                                onClick = {
                                    val fallbackBounds = Rect(0f, 0f, view.width.toFloat(), 120f)
                                    openArtistMoreMenu(moreAnchorBounds ?: fallbackBounds)
                                },
                            ),
                    )
                }
            }
        }
    }
}
