package com.amplayer.navidrome.ui.artist.ios27

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.ui.DetailCornerChromeMetrics
import com.amplayer.navidrome.ui.DetailCornerGlassSpec
import com.amplayer.navidrome.ui.LocalAlbumBackdropPolarityRegistry
import com.amplayer.navidrome.ui.artist.ARTIST_BACKDROP_CROSSFADE_MS
import com.amplayer.navidrome.ui.artist.ArtistDetailContentState
import com.amplayer.navidrome.ui.artist.ArtistHeroLuminanceGrid
import com.amplayer.navidrome.ui.artist.ArtistResolvedPageData
import com.amplayer.navidrome.ui.artist.ArtistSharedShellState
import com.amplayer.navidrome.ui.artist.extractHeroLuminanceGrid
import com.amplayer.navidrome.ui.artist.resolveCornerIsLightSurface
import com.amplayer.navidrome.ui.artist.selectBestArtistHeroImage
import com.amplayer.navidrome.ui.rememberArtistBackdrop
import com.amplayer.navidrome.ui.resolveArtistTopBarIsOverHero
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec
import kotlinx.coroutines.launch

@Immutable
internal data class ArtistIos27PaletteTheme(
    val backdropColor: Color,
    val isDarkSurface: Boolean,
    val primaryInk: Color,
    val secondaryInk: Color,
    val dividerColor: Color,
    val artworkBorder: Color,
    val sideButtonFill: Color,
    val playIconTint: Color,
    val latestCardStyle: ArtistIos27LatestCardStyle,
    val glassPalette: LiquidGlassPalette?,
)

@Stable
internal class ArtistIos27OverscrollController(
    val connection: NestedScrollConnection,
    val stateProvider: () -> Ios27OverscrollState,
)

@Immutable
internal data class ArtistIos27ChromeGlassState(
    val leftSpec: DetailCornerGlassSpec,
    val rightSpec: DetailCornerGlassSpec,
    val topFeatherAlphaProvider: () -> Float,
)

@Composable
internal fun rememberArtistIos27PaletteTheme(
    contentState: ArtistDetailContentState,
    resolvedPage: ArtistResolvedPageData,
    shellState: ArtistSharedShellState,
): ArtistIos27PaletteTheme {
    val amColors = AmTheme.colors
    val polarityRegistry = LocalAlbumBackdropPolarityRegistry.current
    val preferredHero = remember(resolvedPage.heroImages) {
        selectBestArtistHeroImage(resolvedPage.heroImages, targetAspectRatio = 1f)
    }
    val backdropCoverId = preferredHero?.url?.takeUnless { it.isBlank() }
        ?: shellState.artist?.artistImageUrl?.takeUnless { it.isBlank() }
        ?: shellState.artist?.coverArtId?.takeUnless { it.isBlank() }
        ?: shellState.heroPlayableAlbums.firstOrNull()?.coverArtId
    val backdropServerId = shellState.artist?.serverId ?: shellState.heroPlayableAlbums.firstOrNull()?.serverId
    val backdropLoadState = rememberArtistBackdrop(
        artistKey = shellState.artistKey,
        customImagePath = shellState.customArtistImagePath,
        serverId = backdropServerId,
        coverArtId = backdropCoverId,
        isLoadingArtist = contentState.isLoading,
    )
    val targetBackdropColor = remember(backdropLoadState.palette, amColors.isDark, amColors.isOled, amColors.bgCanvas) {
        when {
            amColors.isOled -> lerp(backdropLoadState.palette.backgroundColor, Color(0xFF0A0A0D), 0.35f)
            amColors.isDark -> backdropLoadState.palette.backgroundColor
            else -> lerp(amColors.bgCanvas, backdropLoadState.palette.backgroundColor, 0.14f)
        }
    }
    val backdropColor by animateColorAsState(
        targetValue = targetBackdropColor,
        animationSpec = tween(durationMillis = ARTIST_BACKDROP_CROSSFADE_MS),
        label = "artist_ios27_backdrop_color",
    )

    val polarityToken = remember { Any() }
    SideEffect {
        polarityRegistry?.update(
            token = polarityToken,
            isLight = !amColors.isDark,
            backgroundColor = backdropColor,
            hasExtractedBackdrop = true,
            isArtist = true,
        )
    }
    DisposableEffect(polarityRegistry, polarityToken) {
        onDispose { polarityRegistry?.clear(polarityToken) }
    }

    val isDarkSurface = amColors.isDark
    val primaryInk = if (isDarkSurface) Color.White else amColors.labelPrimary
    val secondaryInk = if (isDarkSurface) Color.White.copy(alpha = 0.68f) else amColors.labelSecondary
    val dividerColor = if (isDarkSurface) Color.White.copy(alpha = 0.14f) else amColors.separatorHairline
    val artworkBorder = if (isDarkSurface) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
    val sideButtonFill = if (isDarkSurface) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.08f)
    val playIconTint = if (isDarkSurface) {
        lerp(backdropColor, Color.Black, 0.42f)
    } else {
        amColors.brandPrimary
    }
    val latestCardStyle = remember(isDarkSurface, primaryInk, secondaryInk, artworkBorder) {
        ArtistIos27LatestCardStyle(
            isDarkSurface = isDarkSurface,
            primaryInk = primaryInk,
            secondaryInk = secondaryInk,
            cardSurfaceColor = if (isDarkSurface) Color.White.copy(alpha = 0.11f) else Color.White.copy(alpha = 0.72f),
            cardBorderColor = if (isDarkSurface) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f),
            artworkBorder = artworkBorder,
        )
    }
    val glassPalette = remember(backdropLoadState.palette, isDarkSurface) {
        if (isDarkSurface) backdropLoadState.palette.toLiquidGlassPalette() else null
    }

    return ArtistIos27PaletteTheme(
        backdropColor = backdropColor,
        isDarkSurface = isDarkSurface,
        primaryInk = primaryInk,
        secondaryInk = secondaryInk,
        dividerColor = dividerColor,
        artworkBorder = artworkBorder,
        sideButtonFill = sideButtonFill,
        playIconTint = playIconTint,
        latestCardStyle = latestCardStyle,
        glassPalette = glassPalette,
    )
}

@Composable
internal fun rememberArtistIos27OverscrollController(
    artistKey: String?,
    listState: LazyListState,
): ArtistIos27OverscrollController {
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()
    val rawOverscrollPullPx = remember(artistKey) { Animatable(0f) }
    val maxRawPullPx = with(density) { 420.dp.toPx() }
    val connection = remember(listState, rawOverscrollPullPx, maxRawPullPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val current = rawOverscrollPullPx.value
                if (current > 0f && available.y < 0f) {
                    val consumedY = available.y.coerceAtLeast(-current)
                    coroutineScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        rawOverscrollPullPx.snapTo((current + consumedY).coerceAtLeast(0f))
                    }
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
                if (atTop && available.y > 0f) {
                    val next = (rawOverscrollPullPx.value + available.y).coerceAtMost(maxRawPullPx)
                    coroutineScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        rawOverscrollPullPx.snapTo(next)
                    }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (rawOverscrollPullPx.value > 0f) {
                    coroutineScope.launch {
                        rawOverscrollPullPx.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(dampingRatio = 0.88f, stiffness = 280f),
                        )
                    }
                    if (available.y > 0f) return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }
        }
    }
    return remember(connection, rawOverscrollPullPx, density) {
        ArtistIos27OverscrollController(
            connection = connection,
            stateProvider = { computeIos27OverscrollPull(rawOverscrollPullPx.value, density.density) },
        )
    }
}

@Composable
internal fun rememberArtistIos27ChromeGlassState(
    artistKey: String?,
    listState: LazyListState,
    heroBitmap: Bitmap?,
    heroHeightPx: Float,
    screenWidthPx: Float,
    statusBarTopDp: Dp,
    scrollOffsetProvider: () -> Float,
    isDarkSurface: Boolean,
    glassPalette: LiquidGlassPalette?,
): ArtistIos27ChromeGlassState {
    val density = LocalDensity.current
    val topBarTopPx = with(density) { (statusBarTopDp + DetailCornerChromeMetrics.TopOffset).toPx() }
    val topBarBottomPx = with(density) {
        (statusBarTopDp + DetailCornerChromeMetrics.TopOffset + DetailCornerChromeMetrics.ControlHeight).toPx()
    }
    val topBarMidYPx = with(density) {
        (statusBarTopDp + DetailCornerChromeMetrics.TopBarCenterOffsetFromStatusBar).toPx()
    }
    var heroLuminanceGrid by remember(artistKey) { mutableStateOf<ArtistHeroLuminanceGrid?>(null) }
    LaunchedEffect(heroBitmap) {
        heroLuminanceGrid = heroBitmap?.let { extractHeroLuminanceGrid(it) }
    }
    val isOverHero by remember(listState, heroHeightPx, topBarMidYPx) {
        derivedStateOf {
            resolveArtistTopBarIsOverHero(
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffsetPx = listState.firstVisibleItemScrollOffset,
                heroHeightPx = heroHeightPx,
                topBarCenterYPx = topBarMidYPx,
            )
        }
    }
    val topFeatherAlphaState = animateFloatAsState(
        targetValue = if (isOverHero) 0f else 1f,
        animationSpec = tween(durationMillis = DetailCornerChromeMetrics.MODE_TRANSITION_DURATION_MS),
        label = "artist_ios27_topbar_feather_alpha",
    )
    var leftIsLightHero by remember(artistKey) { mutableStateOf(!isDarkSurface) }
    var rightIsLightHero by remember(artistKey) { mutableStateOf(!isDarkSurface) }
    LaunchedEffect(
        listState,
        heroHeightPx,
        screenWidthPx,
        topBarTopPx,
        topBarBottomPx,
        heroLuminanceGrid,
        isOverHero,
        isDarkSurface,
    ) {
        // Stop scroll sampling once past the hero so lower-page scrolling does zero luminance work.
        if (!isOverHero) {
            val themeIsLight = !isDarkSurface
            if (leftIsLightHero != themeIsLight) leftIsLightHero = themeIsLight
            if (rightIsLightHero != themeIsLight) rightIsLightHero = themeIsLight
            return@LaunchedEffect
        }
        var leftPrevious = leftIsLightHero
        var rightPrevious = rightIsLightHero
        snapshotFlow { scrollOffsetProvider() }.collect { scrollPx ->
            val scrimProgress = computeIos27HeroScrimProgress(scrollPx, screenWidthPx)
            if (scrimProgress >= 0.55f) {
                val themeIsLight = !isDarkSurface
                leftPrevious = themeIsLight
                rightPrevious = themeIsLight
                if (leftIsLightHero != themeIsLight) leftIsLightHero = themeIsLight
                if (rightIsLightHero != themeIsLight) rightIsLightHero = themeIsLight
                return@collect
            }
            fun resolve(start: Float, end: Float, previous: Boolean): Boolean = resolveCornerIsLightSurface(
                isOverHero = true,
                isDarkTheme = isDarkSurface,
                grid = heroLuminanceGrid,
                scrollDistancePx = scrollPx,
                heroHeightPx = heroHeightPx,
                topBarTopPx = topBarTopPx,
                topBarBottomPx = topBarBottomPx,
                leftFraction = start,
                rightFraction = end,
                previousIsLight = previous,
                parallaxSpeedRatio = ARTIST_IOS27_HERO_PARALLAX_RATIO,
            )
            val nextLeft = resolve(0.04f, 0.18f, leftPrevious)
            val nextRight = resolve(0.70f, 0.96f, rightPrevious)
            leftPrevious = nextLeft
            rightPrevious = nextRight
            if (leftIsLightHero != nextLeft) leftIsLightHero = nextLeft
            if (rightIsLightHero != nextRight) rightIsLightHero = nextRight
        }
    }
    val leftSpec = remember(leftIsLightHero, isOverHero, glassPalette) {
        resolveDetailCornerGlassSpec(isLightSurface = leftIsLightHero, palette = glassPalette, isOverHeroArtwork = isOverHero)
    }
    val rightSpec = remember(rightIsLightHero, isOverHero, glassPalette) {
        resolveDetailCornerGlassSpec(isLightSurface = rightIsLightHero, palette = glassPalette, isOverHeroArtwork = isOverHero)
    }
    return ArtistIos27ChromeGlassState(
        leftSpec = leftSpec,
        rightSpec = rightSpec,
        topFeatherAlphaProvider = { topFeatherAlphaState.value },
    )
}
