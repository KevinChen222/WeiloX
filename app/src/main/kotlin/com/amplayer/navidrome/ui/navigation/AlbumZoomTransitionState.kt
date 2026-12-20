package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.unit.IntSize
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.common.fromPodcast

/**
 * Target entity hosted inside [AlbumZoomTransitionHost]: either an [Album] or a [Podcast].
 * Both share the exact same 120Hz open/close spring flight, floating-preview handoff, live
 * source-card tracking by `sourceKey`, and pull/swipe-to-dismiss gestures.
 */
@Immutable
sealed interface AlbumZoomTarget {
    val targetKey: String
    val title: String
    val serverId: ServerId?
    val coverArtId: String?

    fun toCoverRequest(tier: CoverArtTier): SubsonicCoverRequest?

    @Immutable
    data class AlbumTarget(val album: Album) : AlbumZoomTarget {
        override val targetKey: String get() = "album:${album.serverId.value}:${album.id}"
        override val title: String get() = album.title
        override val serverId: ServerId get() = album.serverId
        override val coverArtId: String? get() = album.coverArtId
        override fun toCoverRequest(tier: CoverArtTier): SubsonicCoverRequest? =
            SubsonicCoverRequest.from(album, tier)
    }

    @Immutable
    data class PodcastTarget(
        val podcast: Podcast,
        val fallbackServerId: ServerId? = null,
    ) : AlbumZoomTarget {
        override val serverId: ServerId? get() = podcast.serverId ?: fallbackServerId
        override val targetKey: String get() = "podcast:${serverId?.value.orEmpty()}:${podcast.id}"
        override val title: String get() = podcast.title
        override val coverArtId: String? get() = podcast.coverArt?.trim()?.takeIf { it.isNotEmpty() }
        override fun toCoverRequest(tier: CoverArtTier): SubsonicCoverRequest? =
            SubsonicCoverRequest.fromPodcast(
                podcast = podcast,
                tier = tier,
                fallbackServerId = fallbackServerId,
            )
    }
}

/**
 * Provides the shell's zoom-enabled podcast opener (`openPodcastWithZoom`) to podcast cards across
 * Home, Library, Favorites, Podcasts, Custom Library Sections, and Search without plumbing extra
 * callbacks through intermediate screens.
 */
val LocalAlbumZoomPodcastOpener: ProvidableCompositionLocal<((Podcast, AlbumZoomAnchor) -> Unit)?> =
    compositionLocalOf { null }

/**
 * Optional bottom-aligned editorial caption metadata carried by portrait featured cards
 * (such as Home "为你精选" `HeroAlbumCard`) so the zoom transition smoothly cross-fades the
 * card's bottom gradient scrim, genre badge, title, subtitle, and play button instead of
 * hiding them in a single abrupt frame.
 */
@Immutable
data class AlbumZoomEditorialOverlay(
    val genreLabel: String,
    val title: String,
    val subtitle: String,
)

/**
 * Stable per-screen identity token binding a browse screen's floating top chrome
 * (`AmTopProgressiveScrim` + `DetailCornerTopBar` / `AmPinnedGlassTopBar`) to the album cards
 * inside that exact screen instance so [AlbumZoomTransitionHost] Layer D can seamlessly proxy
 * the entire top chrome above the expanding/shrinking card without cross-screen collisions.
 */
@Stable
class AlbumZoomTopChromeKey(val stableId: String? = null) {
    override fun equals(other: Any?): Boolean =
        if (this === other) true else other is AlbumZoomTopChromeKey && stableId != null && stableId == other.stableId

    override fun hashCode(): Int = stableId?.hashCode() ?: System.identityHashCode(this)
}

/**
 * Live-recorded GPU layer state for a source screen's floating top chrome while proxied to
 * [AlbumZoomTransitionHost] Layer D (`zIndex = 1.8f`).
 *
 * Pre-recorded during resting draws so Open Frame 0 has zero composition/recording blackout and
 * frozen while proxied (unless the user scrolls Layer 0 underneath or viewport size changes) so
 * Liquid Glass buttons keep pristine artwork-refracted tint across Open and Close Landing.
 */
@Stable
internal class AlbumZoomSourceTopChromeState(
    val layer: GraphicsLayer,
) {
    var originInRoot: Offset by mutableStateOf(Offset.Zero)
    var hasRecorded: Boolean by mutableStateOf(false)
    var recordedSize: IntSize = IntSize.Zero
}

/**
 * Snapshot of the tapped album tile's root-space geometry on Home, Library, or Artist Detail.
 *
 * [boundsInRoot] always holds the full, unclipped artwork rectangle (`positionInRoot + size`) so
 * partially off-screen cards keep their true aspect ratio during open/close. [visibleBoundsInRoot]
 * records the ancestor-clipped visible slice (`coords.boundsInRoot()`) so interior scroll-container
 * clips (e.g. a grid below a pinned top bar) hand off cleanly without flicker.
 *
 * When launched from a lifted long-press floating preview card, [openingBoundsInRoot],
 * [openingCornerRadiusDp], and [openingScrimAlpha] override ONLY the initial `OPENING` flight
 * origin and backdrop scrim handoff while preserving [sourceKey], [boundsInRoot], [cornerRadiusDp],
 * [visibleBoundsInRoot], and [editorialOverlay] so pressing Back or dragging down returns smoothly
 * all the way to the original grid/list/hero album card.
 */
@Immutable
data class AlbumZoomAnchor(
    val sourceKey: String,
    val boundsInRoot: Rect,
    val cornerRadiusDp: Float = AmArtworkRadii.DetailHeroDp,
    val visibleBoundsInRoot: Rect? = null,
    val editorialOverlay: AlbumZoomEditorialOverlay? = null,
    val topChromeKey: AlbumZoomTopChromeKey? = null,
    val openingBoundsInRoot: Rect? = null,
    val openingCornerRadiusDp: Float? = null,
    val openingScrimAlpha: Float? = null,
)

/**
 * Attaches a lifted floating-preview artwork origin to this source-card [AlbumZoomAnchor] so
 * opening blooms directly from [liveArtworkBoundsInRoot] while closing returns cleanly to the
 * underlying source card.
 */
fun AlbumZoomAnchor.withFloatingPreviewOpening(
    liveArtworkBoundsInRoot: Rect,
    cornerRadiusDp: Float = 10f,
    scrimAlpha: Float? = null,
): AlbumZoomAnchor {
    if (
        liveArtworkBoundsInRoot.isEmpty ||
        !liveArtworkBoundsInRoot.left.isFinite() ||
        !liveArtworkBoundsInRoot.top.isFinite() ||
        !liveArtworkBoundsInRoot.right.isFinite() ||
        !liveArtworkBoundsInRoot.bottom.isFinite()
    ) {
        return this
    }
    return copy(
        openingBoundsInRoot = liveArtworkBoundsInRoot,
        openingCornerRadiusDp = if (cornerRadiusDp.isFinite()) cornerRadiusDp.coerceAtLeast(0f) else this.cornerRadiusDp,
        openingScrimAlpha = scrimAlpha?.takeIf { it.isFinite() }?.coerceIn(0f, 1f),
    )
}

/**
 * Zero-recomposition ref holder for a single album card's root-space artwork bounds.
 * Stores [LayoutCoordinates] lazily during scroll and resolves root-space geometry on demand
 * when tapped, avoiding per-frame coordinate tree walks.
 */
@Stable
class AlbumTileBoundsRef {
    var boundsInRoot: Rect? = null
    var visibleBoundsInRoot: Rect? = null
    internal var rawVisibleBoundsInRoot: Rect? = null
    internal var coordinates: LayoutCoordinates? = null
    internal var topOcclusionPxProvider: (() -> Float)? = null
    internal var topChromeKey: AlbumZoomTopChromeKey? = null

    /**
     * Resolves the artwork's live unclipped root-space bounds on demand (falling back to the last
     * observed non-empty bounds) so floating preview open/close flight lands pixel-exact even
     * when the card is partially scrolled off-screen under a top or bottom viewport edge.
     */
    fun currentUnclippedBoundsInRoot(): Rect? {
        val coords = coordinates?.takeIf { it.isAttached }
        if (coords != null) {
            val unclipped = coords.unclippedBoundsInRoot()
            if (!unclipped.isEmpty) {
                boundsInRoot = unclipped
                return unclipped
            }
        }
        return boundsInRoot?.takeIf { !it.isEmpty }
    }

    fun toAnchor(
        sourceKey: String,
        cornerRadiusDp: Float = AmArtworkRadii.DetailHeroDp,
        editorialOverlay: AlbumZoomEditorialOverlay? = null,
    ): AlbumZoomAnchor? {
        val chromeKey = topChromeKey
        val coords = coordinates?.takeIf { it.isAttached }
        if (coords != null) {
            val unclipped = coords.unclippedBoundsInRoot()
            if (!unclipped.isEmpty) {
                val rawVisible = coords.boundsInRoot().takeIf { !it.isEmpty }
                val effectiveVisible = applyTopOcclusionToVisibleRect(
                    unclippedBoundsInRoot = unclipped,
                    visibleBoundsInRoot = rawVisible,
                    topOcclusionBottomPx = topOcclusionPxProvider?.invoke() ?: 0f,
                )
                boundsInRoot = unclipped
                rawVisibleBoundsInRoot = rawVisible
                visibleBoundsInRoot = effectiveVisible
                return AlbumZoomAnchor(
                    sourceKey = sourceKey,
                    boundsInRoot = unclipped,
                    cornerRadiusDp = cornerRadiusDp,
                    visibleBoundsInRoot = effectiveVisible,
                    editorialOverlay = editorialOverlay,
                    topChromeKey = chromeKey,
                )
            }
        }
        val full = boundsInRoot?.takeIf { !it.isEmpty } ?: return null
        val baseVisible = rawVisibleBoundsInRoot ?: visibleBoundsInRoot
        val effectiveVisible = applyTopOcclusionToVisibleRect(
            unclippedBoundsInRoot = full,
            visibleBoundsInRoot = baseVisible,
            topOcclusionBottomPx = topOcclusionPxProvider?.invoke() ?: 0f,
        )
        return AlbumZoomAnchor(
            sourceKey = sourceKey,
            boundsInRoot = full,
            cornerRadiusDp = cornerRadiusDp,
            visibleBoundsInRoot = effectiveVisible,
            editorialOverlay = editorialOverlay,
            topChromeKey = chromeKey,
        )
    }
}

/**
 * Provides the root-space bottom Y coordinate (`px`) of an active opaque pinned sibling top bar
 * occluding scrolling album cards beneath it. Screens using transparent `AmTopProgressiveScrim`
 * keep the default `{ 0f }` and instead supply [LocalAlbumZoomTopChromeKey].
 */
val LocalAlbumZoomTopOcclusionPx: ProvidableCompositionLocal<() -> Float> =
    compositionLocalOf { { 0f } }

/**
 * Provides the per-screen [AlbumZoomTopChromeKey] whose floating top chrome (`AmTopProgressiveScrim`
 * plus floating `<` / inline title / `排序` / `[ ☆ | ••• ]` / server pill / avatar controls) is
 * proxied to [AlbumZoomTransitionHost] Layer D (`zIndex = 1.8f`) during album zoom open/close.
 */
val LocalAlbumZoomTopChromeKey: ProvidableCompositionLocal<AlbumZoomTopChromeKey?> =
    compositionLocalOf { null }
