package com.amplayer.navidrome.ui.artist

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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.components.DEFAULT_TOP_PROGRESSIVE_BLUR_RADIUS
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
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
import com.amplayer.navidrome.ui.DrawPhaseTintedVectorIcon
import com.amplayer.navidrome.ui.artist.ios27.ArtistIos27TrailingTopActions
import com.amplayer.navidrome.ui.artist.ios27.IOS27_TOP_BAR_HORIZONTAL_INSET
import com.amplayer.navidrome.ui.buildArtistMoreMenuActions
import com.amplayer.navidrome.ui.lerpDetailCornerGlassSpec
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.resolveArtistAlbumSortOrderFromMenuAction
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.mochiBounce
import ui.feice.mochi.navigation.MochiNavigator

/**
 * Isolated leaf observer forwarding [MochiNavigator.isTransitioning] to [AmDockBackdropScrollSignal]
 * so transition-edge flips never recompose [com.amplayer.navidrome.ui.ArtistDetailScreen].
 */
@Composable
internal fun ArtistSectionNavBackdropObserver(
    sectionNav: MochiNavigator,
    dockBackdropSignal: AmDockBackdropScrollSignal?,
) {
    val signalKey = remember { Any() }
    val isTransitioning = sectionNav.isTransitioning
    DisposableEffect(dockBackdropSignal, signalKey, isTransitioning) {
        dockBackdropSignal?.setSourceScrolling(signalKey, isTransitioning)
        onDispose { dockBackdropSignal?.setSourceScrolling(signalKey, false) }
    }
}

/**
 * Single hoisted Artist top chrome shared across both the root page (iOS 26 / iOS 27) and pushed
 * SectionAll pages inside `MochiNavHost`. All scroll luminance, blur progression, slide morphing,
 * and icon tint interpolation execute strictly in draw/layer phase for zero scroll recomposition.
 */
@Composable
internal fun ArtistSharedTopChrome(
    state: ArtistTopChromeUiState,
    actions: ArtistTopChromeActions,
    modifier: Modifier = Modifier,
) {
    val amColors = AmTheme.colors
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val view = LocalView.current
    val density = LocalDensity.current
    val statusBarTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val favoriteActiveTint = amColors.brandPrimary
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
    val favoriteDescription = stringResource(
        if (isStarred) R.string.bm_artist_unfavorite else R.string.bm_artist_favorite,
    )
    val horizontalInset = if (state.isIos27Style) {
        IOS27_TOP_BAR_HORIZONTAL_INSET
    } else {
        DetailCornerChromeMetrics.HorizontalPadding
    }
    val titleShiftPx = with(density) { 16.dp.toPx() }
    val bridge = state.chromeBridge
    val isRootInteractive = !state.isSectionAllOpen
    var moreAnchorBounds by remember { mutableStateOf<Rect?>(null) }
    var lastActiveTitle by remember { mutableStateOf("") }
    if (state.sectionAllTitle.isNotBlank()) {
        lastActiveTitle = state.sectionAllTitle
    }

    val openArtistMoreMenu: (Rect) -> Unit = { bounds ->
        if (isRootInteractive) {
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
                canShare = state.canShare && actions.onShareArtist != null,
                shareLabel = shareLabel,
                shareIcon = shareIcon,
            )
            contextMenu?.show(
                header = null,
                actions = menuActions,
                anchorYFraction = anchorY,
                anchorBoundsInRoot = bounds,
                anchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                isDarkSurface = amColors.isDark,
                backdrop = appMenuBackdrop,
                onAction = { action ->
                    when (action.id) {
                        ARTIST_MENU_ACTION_PLAY -> actions.onPlay()
                        ARTIST_MENU_ACTION_SHUFFLE -> actions.onShuffle()
                        ARTIST_MENU_ACTION_FAVORITE -> actions.onToggleFavorite?.invoke()
                        ARTIST_MENU_ACTION_SHARE -> actions.onShareArtist?.invoke()
                        ARTIST_MENU_ACTION_CUSTOM_PHOTO -> actions.onPickCustomPhoto()
                        ARTIST_MENU_ACTION_RESET_PHOTO -> actions.onResetCustomPhoto()
                        else -> resolveArtistAlbumSortOrderFromMenuAction(action.id)
                            ?.let(actions.onSelectSortOrder)
                    }
                },
            )
        }
    }

    val liveLeftSpecProvider: () -> com.amplayer.navidrome.ui.DetailCornerGlassSpec = {
        lerpDetailCornerGlassSpec(
            start = bridge.rootLeftSpecProvider(),
            stop = state.sectionAllCanvasSpec,
            fraction = state.slideCoverProvider(),
        )
    }
    val liveRightSpecProvider: () -> com.amplayer.navidrome.ui.DetailCornerGlassSpec = {
        bridge.rootRightSpecProvider()
    }
    val trailingCanSampleBackdrop: () -> Boolean = {
        state.buttonsCanSampleBackdrop() && state.slideCoverProvider() < 0.99f
    }
    val showTrailingControls by remember(isRootInteractive, state.slideCoverProvider) {
        derivedStateOf { isRootInteractive || state.slideCoverProvider() < 0.999f }
    }
    val showSectionAllTitle by remember(state.isSectionAllOpen, state.slideCoverProvider) {
        derivedStateOf { state.isSectionAllOpen || state.slideCoverProvider() > 0.001f }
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
            baseColor = amColors.bgCanvas,
            alphaProvider = {
                val p = state.slideCoverProvider().coerceIn(0f, 1f)
                lerp(bridge.rootScrimAlphaProvider(), bridge.sectionAllScrimAlphaProvider(), p)
            },
            scrimOverlayAlphaProvider = {
                val p = state.slideCoverProvider().coerceIn(0f, 1f)
                lerp(bridge.rootScrimOverlayAlphaProvider(), bridge.sectionAllScrimAlphaProvider(), p)
            },
            baseColorProvider = {
                val p = state.slideCoverProvider().coerceIn(0f, 1f)
                lerpColor(bridge.rootScrimBaseColorProvider(), amColors.bgCanvas, p)
            },
            backdrop = state.backdrop,
            enableProgressiveBlur = browseBackdropAllowed(),
            maxBlurRadius = DEFAULT_TOP_PROGRESSIVE_BLUR_RADIUS,
            canSampleBackdrop = state.scrimCanSampleBackdrop,
        )

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(
                    top = DetailCornerChromeMetrics.TopOffset,
                    start = horizontalInset,
                    end = horizontalInset,
                )
                .height(DetailCornerChromeMetrics.ControlHeight),
        ) {
            DetailCornerBackButton(
                onClick = actions.onBack,
                spec = state.staticFallbackSpec,
                iconTint = state.staticFallbackSpec.iconTint,
                backdrop = state.backdrop,
                canSampleBackdrop = state.buttonsCanSampleBackdrop,
                liveSpecProvider = liveLeftSpecProvider,
                testTag = if (state.isSectionAllOpen) "artist_full_list_back" else "artist_detail_back",
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .automationTarget(
                        id = if (state.isSectionAllOpen) {
                            "library.artist.detail.section_all.back"
                        } else {
                            "library.artist.detail.back"
                        },
                        type = AutomationTargetType.BUTTON,
                        label = backDescription,
                        onClick = actions.onBack,
                    ),
            )

            if (showSectionAllTitle && lastActiveTitle.isNotBlank()) {
                Text(
                    text = lastActiveTitle,
                    style = AmTheme.typography.navInlineTitle,
                    color = amColors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 56.dp)
                        .graphicsLayer {
                            val p = state.slideCoverProvider().coerceIn(0f, 1f)
                            alpha = artistSmoothstep(0.45f, 0.85f, p)
                            translationX = (1f - p) * titleShiftPx
                        }
                        .then(if (state.isSectionAllOpen) Modifier else Modifier.clearAndSetSemantics {}),
                )
            }

            if (showTrailingControls) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .graphicsLayer {
                            val p = state.slideCoverProvider().coerceIn(0f, 1f)
                            val e = 1f - artistSmoothstep(0.15f, 1f, p)
                            alpha = e
                            val s = 0.62f + 0.38f * e
                            scaleX = s
                            scaleY = s
                        }
                        .then(if (isRootInteractive) Modifier else Modifier.clearAndSetSemantics {}),
                ) {
                    if (state.isIos27Style) {
                        ArtistIos27TrailingTopActions(
                            showShareButton = state.canShare && actions.onShareArtist != null,
                            interactive = isRootInteractive,
                            staticSpec = state.staticFallbackSpec,
                            liveSpecProvider = liveRightSpecProvider,
                            backdrop = state.backdrop,
                            canSampleBackdrop = trailingCanSampleBackdrop,
                            shareIcon = shareIcon,
                            shareLabel = shareLabel,
                            moreDescription = moreDescription,
                            onShareAction = actions.onShareArtist,
                            onOpenMoreMenu = openArtistMoreMenu,
                        )
                    } else {
                        DetailCornerActionCapsule(
                            spec = state.staticFallbackSpec,
                            backdrop = state.backdrop,
                            canSampleBackdrop = trailingCanSampleBackdrop,
                            liveSpecProvider = liveRightSpecProvider,
                            primaryActionContentDescription = favoriteDescription,
                            primaryActionTestTag = "artist_detail_favorite",
                            primaryActionEnabled = isRootInteractive && state.canToggleFavorite,
                            onPrimaryActionClick = { if (isRootInteractive) actions.onToggleFavorite?.invoke() },
                            moreAnchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                            moreTestTag = "artist_detail_more",
                            moreIconTint = state.staticFallbackSpec.iconTint,
                            onOpenMoreMenu = openArtistMoreMenu,
                        ) {
                            Box(
                                modifier = Modifier
                                    .matchParentSize()
                                    .then(
                                        if (isRootInteractive) {
                                            Modifier.automationTarget(
                                                id = "library.artist.detail.favorite",
                                                type = AutomationTargetType.BUTTON,
                                                label = favoriteDescription,
                                                enabled = state.canToggleFavorite,
                                                checked = isStarred,
                                                onClick = { actions.onToggleFavorite?.invoke() },
                                            )
                                        } else {
                                            Modifier
                                        },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                DrawPhaseTintedVectorIcon(
                                    vector = starIcon,
                                    tintProvider = {
                                        if (isStarred) favoriteActiveTint else liveRightSpecProvider().iconTint
                                    },
                                    modifier = Modifier
                                        .offset(x = (-1).dp)
                                        .size(22.dp)
                                        .mochiBounce(trigger = isStarred),
                                )
                            }
                        }
                        if (isRootInteractive) {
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
                        }
                    }
                }
            }
        }
    }
}
