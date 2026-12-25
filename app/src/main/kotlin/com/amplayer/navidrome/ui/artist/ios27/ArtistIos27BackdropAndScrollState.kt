package com.amplayer.navidrome.ui.artist.ios27

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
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
import com.amplayer.navidrome.ui.artist.resolveArtistStatusBarIsLight
import com.amplayer.navidrome.ui.artist.selectBestArtistHeroImage
import com.amplayer.navidrome.ui.computeAlbumTopScrimAlpha
import com.amplayer.navidrome.ui.lerpDetailCornerGlassSpec
import com.amplayer.navidrome.ui.rememberArtistBackdrop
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
    val leftSpecProvider: () -> DetailCornerGlassSpec,
    val rightSpecProvider: () -> DetailCornerGlassSpec,
    val scrimAlphaProvider: () -> Float,
    val scrimOverlayAlphaProvider: () -> Float,
    val scrimBaseColorProvider: () -> Color,
)

@Composable
internal fun rememberArtistIos27PaletteTheme(
    contentState: ArtistDetailContentState,
    resolvedPage: ArtistResolvedPageData,
    shellState: ArtistSharedShellState,
): ArtistIos27PaletteTheme {
    val amColors = AmTheme.colors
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

    val isDarkSurface = amColors.isDark
    val primaryInk = if (isDarkSurface) Color.White else amColors.labelPrimary
    val secondaryInk = if (isDarkSurface) Color.White.copy(alpha = 0.68f) else amColors.labelSecondary
    val dividerColor = if (isDarkSurface) Color.White.copy(alpha = 0.14f) else amColors.separatorHairline
    val artworkBorder = if (isDarkSurface) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
    val sideButtonFill = if (isDarkSurface) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.08f)
    val playIconTint = if (isDarkSurface) {
        lerp(backdropColor, Color.Black, 0.42f)
    } else {
        Color.White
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
    hasHeroImage: Boolean,
    heroTargetAspectRatio: Float,
    heroAlignment: Alignment,
    heroHeightPx: Float,
    screenWidthPx: Float,
    statusBarTopDp: Dp,
    scrollOffsetProvider: () -> Float,
    backdropColor: Color,
    isDarkSurface: Boolean,
    glassPalette: LiquidGlassPalette?,
): ArtistIos27ChromeGlassState {
    val density = LocalDensity.current
    val topBarTopPx = with(density) { (statusBarTopDp + DetailCornerChromeMetrics.TopOffset).toPx() }
    val topBarBottomPx = with(density) {
        (statusBarTopDp + DetailCornerChromeMetrics.TopOffset + DetailCornerChromeMetrics.ControlHeight).toPx()
    }
    val topScrimRampPx = with(density) { 18.dp.toPx() }
    var heroLuminanceGrid by remember(artistKey) { mutableStateOf<ArtistHeroLuminanceGrid?>(null) }
    val heroGridReadyAnim = remember(artistKey) { Animatable(0f) }
    LaunchedEffect(heroBitmap, heroTargetAspectRatio, heroAlignment) {
        if (heroBitmap == null) {
            heroLuminanceGrid = null
            heroGridReadyAnim.snapTo(0f)
        } else {
            val extracted = extractHeroLuminanceGrid(
                bitmap = heroBitmap,
                targetAspectRatio = heroTargetAspectRatio,
                alignment = heroAlignment,
            )
            heroLuminanceGrid = extracted
            if (extracted != null) {
                heroGridReadyAnim.animateTo(1f, animationSpec = tween(durationMillis = 220))
            }
        }
    }
    val darkHeroSpec = remember(glassPalette) {
        resolveDetailCornerGlassSpec(isLightSurface = false, palette = glassPalette, isOverHeroArtwork = true)
    }
    val lightHeroSpec = remember(glassPalette) {
        resolveDetailCornerGlassSpec(isLightSurface = true, palette = glassPalette, isOverHeroArtwork = true)
    }
    val canvasSpec = remember(isDarkSurface, glassPalette) {
        resolveDetailCornerGlassSpec(isLightSurface = !isDarkSurface, palette = glassPalette, isOverHeroArtwork = false)
    }
    val backdropLuminance = remember(backdropColor) { backdropColor.luminance() }
    val resolveCornerSpec: (Float, Float) -> DetailCornerGlassSpec = remember(
        darkHeroSpec,
        lightHeroSpec,
        canvasSpec,
        hasHeroImage,
        isDarkSurface,
        backdropLuminance,
        heroHeightPx,
        screenWidthPx,
        topBarTopPx,
        topBarBottomPx,
        scrollOffsetProvider,
        heroGridReadyAnim,
    ) {
        { leftFraction, rightFraction ->
            val scrollPx = scrollOffsetProvider()
            val dissolveProgress = computeIos27HeroScrimProgress(scrollPx, screenWidthPx)
            if (dissolveProgress >= 0.999f) {
                canvasSpec
            } else {
                val heroWeight = computeIos27HeroLightWeight(
                    grid = heroLuminanceGrid,
                    hasHeroImage = hasHeroImage,
                    heroGridReadyFraction = heroGridReadyAnim.value,
                    isDarkSurface = isDarkSurface,
                    backdropLuminance = backdropLuminance,
                    scrollOffsetPx = scrollPx,
                    heroHeightPx = heroHeightPx,
                    screenWidthPx = screenWidthPx,
                    topBarTopPx = topBarTopPx,
                    topBarBottomPx = topBarBottomPx,
                    leftFraction = leftFraction,
                    rightFraction = rightFraction,
                )
                val heroSpec = lerpDetailCornerGlassSpec(darkHeroSpec, lightHeroSpec, heroWeight)
                lerpDetailCornerGlassSpec(heroSpec, canvasSpec, dissolveProgress)
            }
        }
    }
    val leftSpecProvider = remember(resolveCornerSpec) { { resolveCornerSpec(0.04f, 0.18f) } }
    val rightSpecProvider = remember(resolveCornerSpec) { { resolveCornerSpec(0.70f, 0.96f) } }
    val scrimAlphaProvider = remember(listState, topScrimRampPx) {
        {
            computeAlbumTopScrimAlpha(
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                rampPx = topScrimRampPx,
            )
        }
    }
    val scrimOverlayAlphaProvider = remember(scrollOffsetProvider, screenWidthPx) {
        { computeIos27HeroScrimProgress(scrollOffsetProvider(), screenWidthPx) }
    }
    val scrimBaseColorProvider = remember(backdropColor, isDarkSurface, scrollOffsetProvider, screenWidthPx) {
        {
            computeIos27BackdropDarkenedColor(
                backdropColor = backdropColor,
                isDarkSurface = isDarkSurface,
                scrollOffsetPx = scrollOffsetProvider(),
                screenWidthPx = screenWidthPx,
            )
        }
    }
    val statusBarBottomPx = with(density) { statusBarTopDp.toPx().coerceAtLeast(24.dp.toPx()) }
    val statusBarIsLight by remember(
        hasHeroImage, isDarkSurface, backdropLuminance, heroHeightPx, screenWidthPx, statusBarBottomPx, scrollOffsetProvider, heroGridReadyAnim,
    ) {
        derivedStateOf {
            val scrollPx = scrollOffsetProvider()
            val dissolveProgress = computeIos27HeroScrimProgress(scrollPx, screenWidthPx)
            val heroWeight = computeIos27HeroLightWeight(
                grid = heroLuminanceGrid, hasHeroImage = hasHeroImage, heroGridReadyFraction = heroGridReadyAnim.value,
                isDarkSurface = isDarkSurface, backdropLuminance = backdropLuminance, scrollOffsetPx = scrollPx,
                heroHeightPx = heroHeightPx, screenWidthPx = screenWidthPx,
                topBarTopPx = 0f, topBarBottomPx = statusBarBottomPx, leftFraction = 0.05f, rightFraction = 0.95f,
            )
            resolveArtistStatusBarIsLight(heroWeight, dissolveProgress, isDarkSurface)
        }
    }
    val polarityRegistry = LocalAlbumBackdropPolarityRegistry.current
    val polarityToken = remember { Any() }
    SideEffect {
        polarityRegistry?.update(
            token = polarityToken,
            isLight = statusBarIsLight,
            backgroundColor = backdropColor,
            hasExtractedBackdrop = true,
            isArtist = true,
        )
    }
    DisposableEffect(polarityRegistry, polarityToken) { onDispose { polarityRegistry?.clear(polarityToken) } }
    return ArtistIos27ChromeGlassState(
        leftSpecProvider = leftSpecProvider,
        rightSpecProvider = rightSpecProvider,
        scrimAlphaProvider = scrimAlphaProvider,
        scrimOverlayAlphaProvider = scrimOverlayAlphaProvider,
        scrimBaseColorProvider = scrimBaseColorProvider,
    )
}
