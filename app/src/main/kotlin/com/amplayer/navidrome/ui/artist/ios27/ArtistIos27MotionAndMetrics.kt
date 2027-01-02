package com.amplayer.navidrome.ui.artist.ios27

import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ReleaseDateUtils
import com.amplayer.navidrome.core.source.PluginArtistHeroImage
import com.amplayer.navidrome.core.source.PluginArtistSectionKind
import com.amplayer.navidrome.core.source.PluginNormalizedPoint
import com.amplayer.navidrome.ui.artist.ArtistHeroLuminanceGrid
import com.amplayer.navidrome.ui.artist.ArtistLayoutMetrics
import com.amplayer.navidrome.ui.artist.ArtistResolvedPluginSection
import com.amplayer.navidrome.ui.artist.ArtistUiDiscographySection
import com.amplayer.navidrome.ui.artist.ArtistUiSectionKind
import com.amplayer.navidrome.ui.artist.mapLuminanceToLightWeight
import com.amplayer.navidrome.ui.artist.resolveHeroImageAlignment
import com.amplayer.navidrome.ui.artist.sampleRegionLuminanceBilinear
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

internal const val ARTIST_IOS27_HERO_PARALLAX_RATIO = 0.40f
private const val HERO_PARALLAX_SPEED_RATIO = ARTIST_IOS27_HERO_PARALLAX_RATIO
private const val HERO_BLUR_START_WIDTH_FRACTION = 0.45f
private const val HERO_BLUR_END_WIDTH_FRACTION = 0.53f
private const val HERO_SCRIM_START_WIDTH_FRACTION = 0.45f
private const val HERO_SCRIM_END_WIDTH_FRACTION = 0.85f
private const val BACKDROP_DEPTH_START_WIDTH_FRACTION = 0.50f
private const val BACKDROP_DEPTH_END_WIDTH_FRACTION = 3.00f
private const val OVERSCROLL_MAX_SHIFT_DP = 72f
private const val OVERSCROLL_INITIAL_DAMPING = 0.55f
private const val OVERSCROLL_SCALE_PER_DP = 0.00202f

internal val IOS27_HERO_MAX_BLUR_DP: Dp = 24.dp
internal const val IOS27_HERO_OPAQUE_VEIL_THRESHOLD: Float = 0.999f
private const val IOS27_HERO_VEIL_BASE_SCALE: Float = 0.92f
private const val IOS27_HERO_VEIL_TAIL_START: Float = 0.85f
private const val IOS27_HERO_VEIL_TAIL_BOOST: Float = 1f - IOS27_HERO_VEIL_BASE_SCALE
private const val IOS27_HERO_BLUR_ACTIVE_THRESHOLD: Float = 0.005f
internal val IOS27_ACTION_SIDE_BUTTON_SIZE: Dp = 48.dp
internal val IOS27_ACTION_PLAY_BUTTON_SIZE: Dp = 72.dp
internal val IOS27_ACTION_ROW_SPACING: Dp = 24.dp
internal const val IOS27_TOP_SONGS_PREVIEW_LIMIT: Int = 5

@Immutable
internal data class ArtistIos27LayoutMetrics(
    val screenWidth: Dp,
    val horizontalPadding: Dp,
    val cardSpacing: Dp,
    val thirdItemStart: Dp,
    val squareCardSize: Dp,
    val similarAvatarSize: Dp,
    val heroHeight: Dp,
    val heroTitleTopOffset: Dp,
) {
    val latestCardCoverSize: Dp = 96.dp
    val latestCardCornerRadius: Dp = 24.dp
    val latestCardCoverRadius: Dp = 9.dp
    val latestCardMinHeight: Dp = 120.dp
    val songCoverSize: Dp = 46.dp
    val songCoverRadius: Dp = 5.dp
    val songRowMinHeight: Dp = 54.dp
    val songTextGap: Dp = 12.dp
    val cardCornerRadius: Dp = 6.dp
    val sectionInterGroupGap: Dp = 36.dp
    val sectionHeaderToContentGap: Dp = 15.dp

    fun toSharedArtistLayoutMetrics(): ArtistLayoutMetrics = ArtistLayoutMetrics(
        horizontalPadding = horizontalPadding,
        cardSpacing = cardSpacing,
        nextPeekWidth = (screenWidth - thirdItemStart).coerceAtLeast(24.dp),
        largeColumnWidth = (screenWidth - horizontalPadding * 2).coerceAtLeast(240.dp),
        regularCardWidth = squareCardSize,
        heroHeight = heroHeight,
    )
}

internal fun resolveArtistIos27LayoutMetrics(screenWidthDp: Float): ArtistIos27LayoutMetrics {
    val safeWidth = if (screenWidthDp.isFinite()) screenWidthDp.coerceAtLeast(320f) else 402f
    val horizontalPadding = (safeWidth * 0.05f).roundToInt().toFloat().coerceIn(16f, 28f)
    val cardSpacing = (safeWidth * 0.03f).roundToInt().toFloat().coerceIn(10f, 16f)
    val thirdItemStart = safeWidth * 0.883f
    val squareCardSize = ((thirdItemStart - horizontalPadding - 2f * cardSpacing) / 2f)
        .coerceIn(136f, 210f)
    val similarAvatarSize = ((thirdItemStart - horizontalPadding - 3f * cardSpacing) / 3f)
        .coerceIn(84f, 124f)
    val heroHeight = (safeWidth * 1.16f).coerceIn(380f, 520f)
    val heroTitleTopOffset = (heroHeight - 105.5f).coerceAtLeast(220f)
    return ArtistIos27LayoutMetrics(
        screenWidth = safeWidth.dp,
        horizontalPadding = horizontalPadding.dp,
        cardSpacing = cardSpacing.dp,
        thirdItemStart = thirdItemStart.dp,
        squareCardSize = squareCardSize.dp,
        similarAvatarSize = similarAvatarSize.dp,
        heroHeight = heroHeight.dp,
        heroTitleTopOffset = heroTitleTopOffset.dp,
    )
}

@Immutable
internal data class Ios27OverscrollState(
    val foregroundShiftPx: Float,
    val heroScale: Float,
) {
    companion object {
        val Rest: Ios27OverscrollState = Ios27OverscrollState(foregroundShiftPx = 0f, heroScale = 1f)
    }
}

private fun smoothstep(edge0: Float, edge1: Float, value: Float): Float {
    if (!value.isFinite() || !edge0.isFinite() || !edge1.isFinite() || edge1 <= edge0) return 0f
    val t = ((value - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal fun computeIos27HeroParallaxTranslationPx(scrollOffsetPx: Float): Float {
    if (!scrollOffsetPx.isFinite()) return 0f
    val clamped = scrollOffsetPx.coerceAtLeast(0f)
    return if (clamped == 0f) 0f else -(clamped * HERO_PARALLAX_SPEED_RATIO)
}

internal fun computeIos27HeroBlurProgress(
    scrollOffsetPx: Float,
    screenWidthPx: Float,
): Float {
    if (!scrollOffsetPx.isFinite() || !screenWidthPx.isFinite() || screenWidthPx <= 0f) return 0f
    return smoothstep(
        edge0 = screenWidthPx * HERO_BLUR_START_WIDTH_FRACTION,
        edge1 = screenWidthPx * HERO_BLUR_END_WIDTH_FRACTION,
        value = scrollOffsetPx.coerceAtLeast(0f),
    )
}

internal fun computeIos27HeroScrimProgress(
    scrollOffsetPx: Float,
    screenWidthPx: Float,
): Float {
    if (!scrollOffsetPx.isFinite() || !screenWidthPx.isFinite() || screenWidthPx <= 0f) return 0f
    return smoothstep(
        edge0 = screenWidthPx * HERO_SCRIM_START_WIDTH_FRACTION,
        edge1 = screenWidthPx * HERO_SCRIM_END_WIDTH_FRACTION,
        value = scrollOffsetPx.coerceAtLeast(0f),
    )
}

/**
 * Computes the scroll-driven dissolution veil alpha over the iOS 27 hero stage:
 * - Preserves the original linear feel (`scrimProgress * 0.92f`) through `scrimProgress <= 0.85f`.
 * - Adds a C1-continuous smoothstep tail over `[0.85f, 1.0f]` so the veil converges smoothly to
 *   exact `1.0f` at `scrimProgress = 1.0f` with zero slope discontinuity or seam.
 * - On API < 31 (`supportsHardwareBlur == false`), keeps the `blurProgress * 0.45f` scrim fallback.
 */
internal fun computeIos27HeroVeilAlpha(
    scrimProgress: Float,
    blurProgress: Float = 0f,
    supportsHardwareBlur: Boolean = true,
): Float {
    val safeScrim = if (scrimProgress.isFinite()) scrimProgress.coerceIn(0f, 1f) else 0f
    val safeBlur = if (blurProgress.isFinite()) blurProgress.coerceIn(0f, 1f) else 0f
    val base = safeScrim * IOS27_HERO_VEIL_BASE_SCALE
    val tailBoost = IOS27_HERO_VEIL_TAIL_BOOST * smoothstep(IOS27_HERO_VEIL_TAIL_START, 1f, safeScrim)
    val apiFallbackBoost = if (supportsHardwareBlur) 0f else safeBlur * 0.45f
    return (base + tailBoost + apiFallbackBoost).coerceIn(0f, 1f)
}

/**
 * Returns `true` once the iOS 27 dissolution veil is opaque (`>= 0.999f`), so the hero
 * `graphicsLayer` can set `alpha = 0f` and `renderEffect = null` and let HWUI skip the
 * full-viewport `24.dp` Gaussian blur when scrolled into the discography section.
 */
internal fun shouldSkipIos27HeroBlur(veilAlpha: Float): Boolean =
    veilAlpha.isFinite() && veilAlpha >= IOS27_HERO_OPAQUE_VEIL_THRESHOLD

/**
 * Returns `true` when the iOS 27 hero is partially scrolled with an active hardware `BlurEffect`
 * still visible during an un-scrolled `AlbumZoom` transition. Wrapping the `Auto` blur-bearing
 * `RenderNode` in a `renderEffect = null` parent `Offscreen` layer caches the post-blur `VkImage`
 * across the zoom flight with exact pixel parity and zero idle/settled/full-veil VRAM overhead.
 */
internal fun shouldCacheHalfScrolledIos27HeroDuringAlbumZoom(
    supportsHardwareBlur: Boolean,
    blurProgress: Float,
    veilAlpha: Float,
    isAlbumZoomTransitioning: Boolean,
    hasAlbumZoomSourceScrolled: Boolean,
    overscrollShiftPx: Float,
): Boolean = supportsHardwareBlur &&
    isAlbumZoomTransitioning &&
    !hasAlbumZoomSourceScrolled &&
    blurProgress.isFinite() && blurProgress > IOS27_HERO_BLUR_ACTIVE_THRESHOLD &&
    !shouldSkipIos27HeroBlur(veilAlpha) &&
    (!overscrollShiftPx.isFinite() || overscrollShiftPx <= 0.5f)

internal fun computeIos27BackdropDepthDarkening(
    scrollOffsetPx: Float,
    screenWidthPx: Float,
): Float {
    if (!scrollOffsetPx.isFinite() || !screenWidthPx.isFinite() || screenWidthPx <= 0f) return 0f
    return smoothstep(
        edge0 = screenWidthPx * BACKDROP_DEPTH_START_WIDTH_FRACTION,
        edge1 = screenWidthPx * BACKDROP_DEPTH_END_WIDTH_FRACTION,
        value = scrollOffsetPx.coerceAtLeast(0f),
    )
}

internal fun computeIos27BackdropDarkenedColor(
    backdropColor: Color,
    isDarkSurface: Boolean,
    scrollOffsetPx: Float,
    screenWidthPx: Float,
): Color {
    val depth = computeIos27BackdropDepthDarkening(scrollOffsetPx, screenWidthPx)
    val factor = if (isDarkSurface) depth * 0.30f else depth * 0.03f
    return lerpColor(backdropColor, Color.Black, factor.coerceIn(0f, 1f))
}

internal fun computeIos27BottomMeltAlpha(yFraction: Float): Float {
    if (!yFraction.isFinite() || yFraction <= 0.62f) return 0f
    return when {
        yFraction <= 0.74f -> lerp(0f, 0.24f, (yFraction - 0.62f) / 0.12f)
        yFraction <= 0.84f -> lerp(0.24f, 0.62f, (yFraction - 0.74f) / 0.10f)
        yFraction <= 0.93f -> lerp(0.62f, 0.90f, (yFraction - 0.84f) / 0.09f)
        yFraction < 1.00f -> lerp(0.90f, 1.00f, (yFraction - 0.93f) / 0.07f)
        else -> 1f
    }.coerceIn(0f, 1f)
}

internal fun computeIos27HeroLightWeight(
    grid: ArtistHeroLuminanceGrid?,
    hasHeroImage: Boolean,
    heroGridReadyFraction: Float,
    isDarkSurface: Boolean,
    backdropLuminance: Float,
    scrollOffsetPx: Float,
    heroHeightPx: Float,
    screenWidthPx: Float,
    topBarTopPx: Float,
    topBarBottomPx: Float,
    leftFraction: Float,
    rightFraction: Float,
): Float {
    val canvasWeight = if (isDarkSurface) 0f else 1f
    val defaultHeroWeight = if (hasHeroImage) 0f else canvasWeight
    if (grid == null || !heroHeightPx.isFinite() || heroHeightPx <= 0f) return defaultHeroWeight
    val safeScroll = if (scrollOffsetPx.isFinite()) scrollOffsetPx.coerceAtLeast(0f) else 0f
    val safeBackdropLum = if (backdropLuminance.isFinite()) backdropLuminance.coerceIn(0f, 1f) else canvasWeight
    val imgTop = ((ARTIST_IOS27_HERO_PARALLAX_RATIO * safeScroll + topBarTopPx) / heroHeightPx).coerceIn(0f, 1f)
    val imgBottom = ((ARTIST_IOS27_HERO_PARALLAX_RATIO * safeScroll + topBarBottomPx) / heroHeightPx).coerceIn(0f, 1f)
    val rawLuminance = sampleRegionLuminanceBilinear(grid, leftFraction, rightFraction, imgTop, imgBottom)
    val meltAlpha = computeIos27BottomMeltAlpha((imgTop + imgBottom) * 0.5f)
    val afterMelt = rawLuminance * (1f - meltAlpha) + safeBackdropLum * meltAlpha
    val dissolveProgress = computeIos27HeroScrimProgress(safeScroll, screenWidthPx)
    val depth = computeIos27BackdropDepthDarkening(safeScroll, screenWidthPx)
    val darkenedCanvasLum = safeBackdropLum * (1f - depth * if (isDarkSurface) 0.30f else 0.03f)
    val veilAlpha = computeIos27HeroVeilAlpha(scrimProgress = dissolveProgress)
    val effectiveLuminance = afterMelt * (1f - veilAlpha) + darkenedCanvasLum * veilAlpha
    val sampledWeight = mapLuminanceToLightWeight(effectiveLuminance)
    val safeReady = if (heroGridReadyFraction.isFinite()) heroGridReadyFraction.coerceIn(0f, 1f) else 1f
    return lerp(defaultHeroWeight, sampledWeight, safeReady).coerceIn(0f, 1f)
}

internal fun computeIos27CornerLightWeight(
    grid: ArtistHeroLuminanceGrid?,
    hasHeroImage: Boolean,
    heroGridReadyFraction: Float,
    isDarkSurface: Boolean,
    backdropLuminance: Float,
    scrollOffsetPx: Float,
    heroHeightPx: Float,
    screenWidthPx: Float,
    topBarTopPx: Float,
    topBarBottomPx: Float,
    leftFraction: Float,
    rightFraction: Float,
): Float {
    val canvasWeight = if (isDarkSurface) 0f else 1f
    val dissolveProgress = computeIos27HeroScrimProgress(scrollOffsetPx, screenWidthPx)
    if (dissolveProgress >= 0.999f) return canvasWeight
    val heroWeight = computeIos27HeroLightWeight(
        grid = grid,
        hasHeroImage = hasHeroImage,
        heroGridReadyFraction = heroGridReadyFraction,
        isDarkSurface = isDarkSurface,
        backdropLuminance = backdropLuminance,
        scrollOffsetPx = scrollOffsetPx,
        heroHeightPx = heroHeightPx,
        screenWidthPx = screenWidthPx,
        topBarTopPx = topBarTopPx,
        topBarBottomPx = topBarBottomPx,
        leftFraction = leftFraction,
        rightFraction = rightFraction,
    )
    return lerp(heroWeight, canvasWeight, dissolveProgress).coerceIn(0f, 1f)
}

internal fun computeIos27HeroOverscrollScale(shiftDp: Float): Float {
    if (!shiftDp.isFinite() || shiftDp <= 0f) return 1f
    return 1f + shiftDp * OVERSCROLL_SCALE_PER_DP
}

internal fun computeIos27OverscrollPull(
    rawPullPx: Float,
    density: Float,
): Ios27OverscrollState {
    if (!rawPullPx.isFinite() || rawPullPx <= 0f || !density.isFinite() || density <= 0f) {
        return Ios27OverscrollState.Rest
    }
    val rawPullDp = rawPullPx / density
    val linear = rawPullDp * OVERSCROLL_INITIAL_DAMPING
    val shiftDp = (linear * OVERSCROLL_MAX_SHIFT_DP) / (linear + OVERSCROLL_MAX_SHIFT_DP)
    return Ios27OverscrollState(
        foregroundShiftPx = shiftDp * density,
        heroScale = computeIos27HeroOverscrollScale(shiftDp),
    )
}

internal fun computeIos27ScrollOffsetPx(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffsetPx: Int,
    heroForegroundHeightPx: Float,
    averageSectionHeightPx: Float,
): Float {
    val safeIndex = firstVisibleItemIndex.coerceAtLeast(0)
    val safeOffset = firstVisibleItemScrollOffsetPx.coerceAtLeast(0).toFloat()
    if (safeIndex == 0) return safeOffset
    val safeHero = heroForegroundHeightPx.coerceAtLeast(0f)
    val safeAvg = averageSectionHeightPx.coerceAtLeast(0f)
    return safeHero + (safeIndex - 1) * safeAvg + safeOffset
}

internal fun resolveIos27HeroAlignment(heroImage: PluginArtistHeroImage?): Alignment {
    if (heroImage == null) return Alignment.Center
    heroImage.focalPoint?.takeIf { it.x.isFinite() && it.y.isFinite() }?.let {
        return resolveHeroImageAlignment(it)
    }
    heroImage.safeBox?.takeIf {
        it.left.isFinite() && it.right.isFinite() && it.top.isFinite() && it.bottom.isFinite()
    }?.let { box ->
        val centerX = ((box.left + box.right) * 0.5f).coerceIn(0f, 1f)
        val centerY = ((box.top + box.bottom) * 0.5f).coerceIn(0f, 1f)
        return resolveHeroImageAlignment(PluginNormalizedPoint(centerX, centerY))
    }
    return Alignment.Center
}

@Immutable
internal data class Ios27SpotlightRelease(
    val album: Album,
    val isFeatured: Boolean,
)

internal fun resolveIos27SpotlightRelease(
    explicitLatest: Album?,
    explicitFeatured: Album?,
    primaryAlbums: List<Album>,
    hasMoreAlbums: Boolean,
): Ios27SpotlightRelease? {
    val safeLatest = ReleaseDateUtils.selectSafeLatestRelease(
        albums = primaryAlbums,
        explicitLatest = explicitLatest,
        hasMoreAlbums = hasMoreAlbums,
    )
    if (explicitLatest != null) {
        return Ios27SpotlightRelease(album = explicitLatest, isFeatured = false)
    }
    if (explicitFeatured != null && explicitFeatured.id != safeLatest?.id) {
        return Ios27SpotlightRelease(album = explicitFeatured, isFeatured = true)
    }
    return safeLatest?.let { Ios27SpotlightRelease(album = it, isFeatured = false) }
}

private val IOS27_DISCOGRAPHY_ORDER: List<ArtistUiSectionKind> = listOf(
    ArtistUiSectionKind.ALBUMS,
    ArtistUiSectionKind.SINGLES_AND_EPS,
    ArtistUiSectionKind.COMPILATIONS,
    ArtistUiSectionKind.LIVE,
    ArtistUiSectionKind.REMIXES,
    ArtistUiSectionKind.MIXTAPES,
    ArtistUiSectionKind.APPEARS_ON,
    ArtistUiSectionKind.OTHER,
)

@Immutable
internal sealed interface Ios27ContentRailItem {
    val stableKey: String

    @Immutable
    data class Discography(val section: ArtistUiDiscographySection) : Ios27ContentRailItem {
        override val stableKey: String get() = "ios27_discography_${section.kind.name}"
    }

    @Immutable
    data class Plugin(val section: ArtistResolvedPluginSection) : Ios27ContentRailItem {
        override val stableKey: String get() = "ios27_plugin_${section.id}"
    }
}

private fun PluginArtistSectionKind.toIos27CanonicalKind(): ArtistUiSectionKind? = when (this) {
    PluginArtistSectionKind.ALBUMS -> ArtistUiSectionKind.ALBUMS
    PluginArtistSectionKind.SINGLES_AND_EPS,
    PluginArtistSectionKind.SINGLES,
    PluginArtistSectionKind.EPS,
    -> ArtistUiSectionKind.SINGLES_AND_EPS
    PluginArtistSectionKind.COMPILATIONS -> ArtistUiSectionKind.COMPILATIONS
    PluginArtistSectionKind.LIVE -> ArtistUiSectionKind.LIVE
    PluginArtistSectionKind.REMIXES -> ArtistUiSectionKind.REMIXES
    PluginArtistSectionKind.MIXTAPES -> ArtistUiSectionKind.MIXTAPES
    PluginArtistSectionKind.APPEARS_ON -> ArtistUiSectionKind.APPEARS_ON
    else -> null
}

internal fun mergeIos27DiscographyAndPluginRails(
    discographySections: List<ArtistUiDiscographySection>,
    pluginSections: List<ArtistResolvedPluginSection>,
): ImmutableList<Ios27ContentRailItem> {
    val discographyByKind = discographySections
        .filter { it.albums.isNotEmpty() }
        .associateBy { it.kind }
    val pluginByKind = HashMap<ArtistUiSectionKind, MutableList<ArtistResolvedPluginSection>>()
    val trailingPluginRails = ArrayList<ArtistResolvedPluginSection>()
    for (section in pluginSections) {
        if (section.items.isEmpty() && !section.isLoadingMore && section.loadMoreError == null) continue
        val canonical = section.kind.toIos27CanonicalKind()
        if (canonical != null) {
            pluginByKind.getOrPut(canonical) { ArrayList() } += section
        } else {
            trailingPluginRails += section
        }
    }
    return buildList {
        for (kind in IOS27_DISCOGRAPHY_ORDER) {
            val pluginOverrides = pluginByKind[kind]
            if (!pluginOverrides.isNullOrEmpty()) {
                pluginOverrides.forEach { add(Ios27ContentRailItem.Plugin(it)) }
            } else {
                discographyByKind[kind]?.let { add(Ios27ContentRailItem.Discography(it)) }
            }
        }
        trailingPluginRails.forEach { add(Ios27ContentRailItem.Plugin(it)) }
    }.toImmutableList()
}
