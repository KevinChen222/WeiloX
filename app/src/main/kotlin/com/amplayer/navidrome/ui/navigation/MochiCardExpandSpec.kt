package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.LibrarySubPage

/** Unscaled layer-local coordinate root placed inside a transition layer's transform box. */
@Stable
class MochiCardExpandCoordinateRootRef {
    var coordinates: LayoutCoordinates? = null
}

val LocalMochiCardExpandRegistry: ProvidableCompositionLocal<MochiCardExpandRegistry?> =
    staticCompositionLocalOf { null }

val LocalMochiCardExpandParentRoute: ProvidableCompositionLocal<BrowseRoute> =
    compositionLocalOf { BrowseRoute.TabRoot }

val LocalMochiCardExpandActiveDestinationKey: ProvidableCompositionLocal<MochiCardExpandKey?> =
    compositionLocalOf { null }

val LocalMochiCardExpandCoordinateRoot: ProvidableCompositionLocal<MochiCardExpandCoordinateRootRef?> =
    staticCompositionLocalOf { null }

/** True while [AppShellModalOverlayHost] owns Mochi predictive back for Library -> Downloads. */
val LocalSuppressDownloadsPlainBackHandler: ProvidableCompositionLocal<Boolean> =
    compositionLocalOf { false }

/**
 * Semantic identity for a vertical list row participating in Mochi's wide-card expand transition.
 * Value-based keys survive lazy-list recycling, category reordering, and screen remounts.
 */
@Immutable
sealed interface MochiCardExpandKey {
    @Immutable
    data class LibraryCategory(val subPage: LibrarySubPage) : MochiCardExpandKey

    @Immutable
    data object Downloads : MochiCardExpandKey

    @Immutable
    data class PlaylistRow(
        val serverId: ServerId,
        val playlistId: String,
    ) : MochiCardExpandKey

    @Immutable
    data class Genre(val genreName: String) : MochiCardExpandKey

    @Immutable
    data class LocalFolder(
        val rootId: String,
        val relativePath: String,
    ) : MochiCardExpandKey

    @Immutable
    data class ArtistRow(
        val serverId: ServerId,
        val artistId: String,
    ) : MochiCardExpandKey
}

/** Shared-element channel flown inside the expanding Mochi card container. */
enum class MochiCardExpandSharedSlot {
    COVER,
    TITLE,
}

/** Maps a browse route to its Mochi card-expand key, or null for non-card-expand destinations. */
fun mochiCardExpandKeyForBrowseRoute(route: BrowseRoute): MochiCardExpandKey? = when (route) {
    is BrowseRoute.PlaylistDetail -> MochiCardExpandKey.PlaylistRow(route.serverId, route.playlistId)
    is BrowseRoute.ArtistDetail -> MochiCardExpandKey.ArtistRow(route.serverId, route.artistId)
    is BrowseRoute.LibrarySub -> when (val page = route.page) {
        LibrarySubPage.ALL_PLAYLISTS,
        LibrarySubPage.ALL_ARTISTS,
        LibrarySubPage.ALL_ALBUMS,
        LibrarySubPage.ALL_SONGS,
        LibrarySubPage.ALL_GENRES,
        LibrarySubPage.STARRED,
        LibrarySubPage.MUSIC_FOLDERS,
        LibrarySubPage.ALL_PODCASTS,
        is LibrarySubPage.CUSTOM_SECTION,
        -> MochiCardExpandKey.LibraryCategory(page)

        is LibrarySubPage.GENRE_DETAIL -> MochiCardExpandKey.Genre(page.genreName)

        is LibrarySubPage.LOCAL_FOLDER -> MochiCardExpandKey.LocalFolder(
            rootId = page.rootId,
            relativePath = page.relativePath,
        )

        LibrarySubPage.GENRE_ALBUMS -> null
    }
    else -> null
}

internal fun mochiCardExpandParentMatches(
    sourceParentRoute: BrowseRoute?,
    expectedParentRoute: BrowseRoute?,
): Boolean {
    if (sourceParentRoute == null || expectedParentRoute == null) return true
    if (sourceParentRoute is BrowseRoute.LibrarySub && expectedParentRoute is BrowseRoute.LibrarySub) {
        val srcPage = sourceParentRoute.page
        val expPage = expectedParentRoute.page
        if (srcPage is LibrarySubPage.LOCAL_FOLDER && expPage is LibrarySubPage.LOCAL_FOLDER) {
            return srcPage.rootId == expPage.rootId && srcPage.relativePath == expPage.relativePath
        }
    }
    return sourceParentRoute == expectedParentRoute
}

@Immutable
data class MochiCardExpandSourceHostGeometry(
    val key: MochiCardExpandKey,
    val parentRoute: BrowseRoute,
    val sourceId: String,
    val rowRectInHost: Rect,
    val cornerRadiusDp: Float,
    val containerColor: Color,
    val topChromeKey: AlbumZoomTopChromeKey? = null,
    val topChromeBottomInHostPx: Float = 0f,
)

@Immutable
data class MochiCardExpandSharedElementGeometry(
    val slot: MochiCardExpandSharedSlot,
    val rectInHost: Rect,
    val cornerRadiusDp: Float,
    val contentScale: ContentScale,
    val isInlineTopBarTitle: Boolean = false,
)

@Immutable
data class MochiCardExpandOutline(
    val rect: Rect,
    val tl: Float,
    val tr: Float,
    val br: Float,
    val bl: Float,
) {
    val isRectangular: Boolean
        get() = tl <= 0.5f && tr <= 0.5f && br <= 0.5f && bl <= 0.5f
}

/**
 * Value-semantic hardware rounded-rect [Shape] so Compose's `OutlineResolver` re-evaluates on
 * every 120Hz frame without freezing stale corners or allocating software `Path` objects.
 */
@Immutable
internal data class MochiCardExpandOutlineShape(
    val outline: MochiCardExpandOutline,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val r = outline.rect
        val w = r.width.coerceAtLeast(1f)
        val h = r.height.coerceAtLeast(1f)
        val maxR = minOf(w, h) * 0.5f
        val tl = outline.tl.coerceIn(0f, maxR)
        val tr = outline.tr.coerceIn(0f, maxR)
        val br = outline.br.coerceIn(0f, maxR)
        val bl = outline.bl.coerceIn(0f, maxR)
        val clamped = Rect(r.left, r.top, r.left + w, r.top + h)
        if (tl <= 0.5f && tr <= 0.5f && br <= 0.5f && bl <= 0.5f) {
            return Outline.Rectangle(clamped)
        }
        return Outline.Rounded(
            RoundRect(
                rect = clamped,
                topLeft = CornerRadius(tl, tl),
                topRight = CornerRadius(tr, tr),
                bottomRight = CornerRadius(br, br),
                bottomLeft = CornerRadius(bl, bl),
            ),
        )
    }
}

@Immutable
data class MochiCardExpandFrame(
    val rect: Rect,
    val outline: MochiCardExpandOutline,
    val pageScale: Float,
    val containerAlpha: Float,
    val coverAlpha: Float,
    val coverColor: Color,
    val wideCardAlpha: Float,
    val underScrimAlpha: Float,
    val sharedFlightT: Float,
    val sharedCrossfadeMix: Float,
    val occluderAlpha: Float,
)
