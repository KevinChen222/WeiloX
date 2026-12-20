package com.amplayer.navidrome.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.SpringSpec
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.ui.LibrarySubPage
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Unified key identifying an anchor card that can morph into a full-page destination.
 * Keys intentionally describe the *semantic* category so a card survives list reordering and
 * recomposition (never keyed by a lazy-list index or a captured composable instance).
 */
sealed interface AnchorCardKey {
    data object DailyRecommendations : AnchorCardKey

    data class LibraryCategory(val subPage: LibrarySubPage) : AnchorCardKey

    data class Playlist(val serverId: ServerId, val playlistId: String) : AnchorCardKey
}

/**
 * Maps a browse route to the anchor card it grew out of, or `null` when the destination has no
 * matching card and must therefore use the standard horizontal Push/Pop transition.
 * Albums deliberately stay on [AlbumZoomController] and return `null` here.
 */
fun anchorCardKeyForBrowseRoute(route: BrowseRoute): AnchorCardKey? = when (route) {
    is BrowseRoute.DailyRecommendations -> AnchorCardKey.DailyRecommendations
    is BrowseRoute.PlaylistDetail -> AnchorCardKey.Playlist(route.serverId, route.playlistId)
    is BrowseRoute.LibrarySub -> when (val page = route.page) {
        LibrarySubPage.ALL_PLAYLISTS,
        LibrarySubPage.ALL_ARTISTS,
        LibrarySubPage.ALL_ALBUMS,
        LibrarySubPage.ALL_SONGS,
        LibrarySubPage.ALL_GENRES,
        LibrarySubPage.STARRED,
        LibrarySubPage.MUSIC_FOLDERS,
        LibrarySubPage.ALL_PODCASTS,
        -> AnchorCardKey.LibraryCategory(page)

        is LibrarySubPage.CUSTOM_SECTION -> AnchorCardKey.LibraryCategory(page)
        // Nested genre / local folder drill-downs use LibraryTitleZoom, not AnchorCard.
        LibrarySubPage.GENRE_ALBUMS,
        is LibrarySubPage.GENRE_DETAIL,
        is LibrarySubPage.LOCAL_FOLDER,
        -> null
    }
    else -> null
}

/** Maps a persisted library category tile back to its browse sub-page (Downloads is an overlay). */
fun libraryCategoryKeyToSubPage(key: LibraryCategoryKey): LibrarySubPage? = when (key) {
    LibraryCategoryKey.PLAYLISTS -> LibrarySubPage.ALL_PLAYLISTS
    LibraryCategoryKey.ARTISTS -> LibrarySubPage.ALL_ARTISTS
    LibraryCategoryKey.ALBUMS -> LibrarySubPage.ALL_ALBUMS
    LibraryCategoryKey.SONGS -> LibrarySubPage.ALL_SONGS
    LibraryCategoryKey.GENRES -> LibrarySubPage.ALL_GENRES
    LibraryCategoryKey.STARRED -> LibrarySubPage.STARRED
    LibraryCategoryKey.MUSIC_FOLDERS -> LibrarySubPage.MUSIC_FOLDERS
    LibraryCategoryKey.PODCASTS -> LibrarySubPage.ALL_PODCASTS
    LibraryCategoryKey.DOWNLOADS -> null
}

/** Latest measured source-card geometry in root/window coordinates. */
data class AnchorCardBounds(
    val rectInRoot: Rect,
    val cornerRadiusDp: Float,
    val isHeroCard: Boolean = false,
    val topChromeKey: AlbumZoomTopChromeKey? = null,
    val hasEditorialBridge: Boolean = isHeroCard,
)

/** Source-card geometry translated into the transition host's local coordinate space. */
data class AnchorCardHostRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val cornerRadiusDp: Float,
    val anchorKey: AnchorCardKey? = null,
    val isHeroCard: Boolean = false,
    val topChromeKey: AlbumZoomTopChromeKey? = null,
    val hasEditorialBridge: Boolean = isHeroCard,
    val sourceId: Any? = null,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

/**
 * Latched visual payload that lets the navigation host rebuild the hero card's 3-layer bridge
 * (cover + bottom blur + editorial overlay + play button) while the source card is hidden.
 */
data class AnchorHeroBridgeVisual(
    val painter: Painter?,
    val editorialOverlay: AlbumZoomEditorialOverlay?,
    val bottomBlurEffect: RenderEffect?,
    val showPlayButton: Boolean,
)

/**
 * Latched visual payload for a non-hero library list row so the navigation host can rebuild the
 * exact row surface (icon + label + count + chevron) on top of the expanding destination card.
 */
data class AnchorListRowBridgeVisual(
    val icon: ImageVector,
    val chevronIcon: ImageVector,
    val label: String,
    val countLabel: String,
    val containerColor: Color,
    val subtitle: String = "",
    val showCountAsBadge: Boolean = false,
)

/**
 * Shared registry of anchor card bounds.
 *
 * Deliberately backed by a plain [HashMap] instead of `mutableStateMapOf`: layout passes update
 * bounds on every scroll frame, and those writes must never schedule a recomposition. Consumers
 * read the registry only when a navigation transition actually starts.
 */
@Stable
class AnchorCardRegistry {
    internal class LiveAnchorSource(
        var coordinates: LayoutCoordinates? = null,
        var cornerRadiusDp: Float = 0f,
        var isHeroCard: Boolean = false,
        var topChromeKey: AlbumZoomTopChromeKey? = null,
        var hasEditorialBridge: Boolean = isHeroCard,
        val sourceId: Any = Any(),
    )

    private data class SourceSlotKey(
        val anchorKey: AnchorCardKey,
        val sourceId: Any,
    )

    private class ResolvedLiveCandidate(
        val sourceId: Any,
        val measured: AnchorCardBounds,
        val hostRect: AnchorCardHostRect,
        val visibleArea: Float,
    )

    private val bounds = HashMap<AnchorCardKey, AnchorCardBounds>()
    private val boundsBySource = HashMap<SourceSlotKey, AnchorCardBounds>()
    private val liveSources = HashMap<AnchorCardKey, MutableList<LiveAnchorSource>>()
    private val painterMap = HashMap<AnchorCardKey, Painter>()
    private val painterBySource = HashMap<SourceSlotKey, Painter>()
    private val heroBridgeMap = HashMap<AnchorCardKey, AnchorHeroBridgeVisual>()
    private val heroBridgeBySource = HashMap<SourceSlotKey, AnchorHeroBridgeVisual>()
    private val sourceCoverSignatureMap = HashMap<AnchorCardKey, String>()
    private val sourceCoverSignatureBySource = HashMap<SourceSlotKey, String>()
    private val destinationCoverSignatureMap = HashMap<AnchorCardKey, String>()
    private val listRowBridgeMap = HashMap<AnchorCardKey, AnchorListRowBridgeVisual>()
    private val topChromeBottomMap = HashMap<AlbumZoomTopChromeKey, Float>()

    var activeHiddenKey by mutableStateOf<AnchorCardKey?>(null)
    var activeTopChromeKey by mutableStateOf<AlbumZoomTopChromeKey?>(null)
    var liveActiveAnchorHostRect by mutableStateOf<AnchorCardHostRect?>(null)
        private set
    var liveActiveVisibleHostRect by mutableStateOf<Rect?>(null)
        private set
    var isActiveSourceAttached by mutableStateOf(false)
        private set
    var isOffscreenDissolving by mutableStateOf(false)
        private set
    var shouldFinishCollapseImmediately by mutableStateOf(false)
        private set

    internal var currentUnderlayScale: Float = 1f
    internal var underlayPivotInRoot: Offset = Offset.Zero
    internal var hostOriginInRoot: Offset = Offset.Zero
    internal var hostViewportSize: Size = Size.Zero

    private var activeHasSourceBridge by mutableStateOf(false)
    private var activeIsClosing by mutableStateOf(false)
    private var activeExpandFractionProvider by mutableStateOf<(() -> Float)?>(null)
    private var activeAnchorHostRect: AnchorCardHostRect? = null
    private var activeContainerColor: Color = Color.Black
    private var activeClosingStartRect: Rect? = null
    private var activeClosingStartCornerDp: Float? = null
    private var activeFlightSourceId: Any? = null
    private var pendingTapKey: AnchorCardKey? = null
    private var pendingTapSourceId: Any? = null
    private var wasSourceAttachedDuringFlight: Boolean = false
    private val retainedAnchorKeys = HashSet<AnchorCardKey>()
    private val retainedSourceIdByKey = HashMap<AnchorCardKey, Any>()
    private val lastResolvedSourceIdByKey = HashMap<AnchorCardKey, Any>()
    private val backdropPatchClipPath = Path()

    val isActiveFlightClosing: Boolean
        get() = activeHiddenKey != null && activeIsClosing

    /**
     * Records the exact card instance the user interacted with so duplicate cards sharing the
     * same [AnchorCardKey] (for example a playlist rendered in both the top hero carousel and a
     * lower shelf) resolve bounds, cover bridge, and hiding from the tapped card alone.
     */
    fun selectSourceForNextTransition(key: AnchorCardKey, sourceId: Any?) {
        if (sourceId == null) return
        pendingTapKey = key
        pendingTapSourceId = sourceId
    }

    internal fun isActiveFlightSource(key: AnchorCardKey, sourceId: Any): Boolean {
        if (activeHiddenKey != key) return false
        val pinned = activeFlightSourceId
        return pinned == null || pinned == sourceId
    }

    private fun hasAttachedSourceForActiveFlight(key: AnchorCardKey): Boolean {
        val sources = liveSources[key] ?: return false
        val pinned = activeFlightSourceId
        return if (pinned != null) {
            sources.any { it.sourceId == pinned && it.coordinates?.isAttached == true }
        } else {
            sources.any { it.coordinates?.isAttached == true }
        }
    }

    private fun preferredSourceIdForVisual(key: AnchorCardKey): Any? = when {
        activeHiddenKey == key && activeFlightSourceId != null -> activeFlightSourceId
        pendingTapKey == key && pendingTapSourceId != null -> pendingTapSourceId
        else -> lastResolvedSourceIdByKey[key] ?: retainedSourceIdByKey[key]
    }

    fun beginFlight(
        key: AnchorCardKey?,
        hasSourceBridge: Boolean,
        isClosing: Boolean,
        readExpandFraction: (() -> Float)?,
        topChromeKey: AlbumZoomTopChromeKey? = null,
        anchorRect: AnchorCardHostRect? = null,
        containerColor: Color = Color.Black,
        closingStartRect: Rect? = null,
        closingStartCornerDp: Float? = null,
    ) {
        val resolvedFlightSourceId = anchorRect?.sourceId
            ?: (if (key != null && pendingTapKey == key) pendingTapSourceId else null)
            ?: (if (key != null) lastResolvedSourceIdByKey[key] else null)
            ?: (if (key != null) retainedSourceIdByKey[key] else null)
        activeHiddenKey = key
        activeTopChromeKey = topChromeKey
        activeHasSourceBridge = hasSourceBridge
        activeIsClosing = isClosing
        activeExpandFractionProvider = readExpandFraction
        activeAnchorHostRect = anchorRect
        liveActiveAnchorHostRect = anchorRect
        liveActiveVisibleHostRect = null
        activeContainerColor = containerColor
        activeClosingStartRect = closingStartRect
        activeClosingStartCornerDp = closingStartCornerDp
        activeFlightSourceId = resolvedFlightSourceId
        pendingTapKey = null
        pendingTapSourceId = null
        isOffscreenDissolving = false
        shouldFinishCollapseImmediately = false
        val attachedNow = key != null && hasAttachedSourceForActiveFlight(key)
        isActiveSourceAttached = attachedNow
        wasSourceAttachedDuringFlight = attachedNow
        if (key != null && !isClosing) {
            retainedAnchorKeys.add(key)
            if (resolvedFlightSourceId != null) {
                retainedSourceIdByKey[key] = resolvedFlightSourceId
            }
        }
    }

    fun clearFlight(clearRetained: Boolean = false) {
        val previousKey = activeHiddenKey
        val wasClosing = activeIsClosing
        activeHiddenKey = null
        activeTopChromeKey = null
        activeHasSourceBridge = false
        activeIsClosing = false
        activeExpandFractionProvider = null
        activeAnchorHostRect = null
        liveActiveAnchorHostRect = null
        liveActiveVisibleHostRect = null
        activeClosingStartRect = null
        activeClosingStartCornerDp = null
        activeFlightSourceId = null
        isActiveSourceAttached = false
        wasSourceAttachedDuringFlight = false
        isOffscreenDissolving = false
        shouldFinishCollapseImmediately = false
        currentUnderlayScale = 1f
        if (clearRetained) {
            retainedAnchorKeys.clear()
            retainedSourceIdByKey.clear()
            lastResolvedSourceIdByKey.clear()
            pendingTapKey = null
            pendingTapSourceId = null
        } else if (wasClosing && previousKey != null) {
            retainedAnchorKeys.remove(previousKey)
            retainedSourceIdByKey.remove(previousKey)
            lastResolvedSourceIdByKey.remove(previousKey)
        }
    }

    /**
     * Latches offscreen dissolve once the collapsing target is scrolled out of view or missing
     * after Layer 0 mounts, matching AlbumZoom's monotonic dissolve behavior.
     */
    fun triggerOffscreenDissolveIfNeeded() {
        if (!isActiveFlightClosing || isOffscreenDissolving) return
        isOffscreenDissolving = true
    }

    /** True if the active anchor moved meaningfully from its flight-start rect (e.g. user scroll). */
    fun hasActiveSourceScrolled(): Boolean {
        val initial = activeAnchorHostRect ?: return false
        val live = liveActiveAnchorHostRect ?: return false
        return abs(live.left - initial.left) > 1f ||
            abs(live.top - initial.top) > 1f ||
            abs(live.right - initial.right) > 1f ||
            abs(live.bottom - initial.bottom) > 1f
    }

    internal fun registerLiveSource(key: AnchorCardKey, source: LiveAnchorSource) {
        val list = liveSources.getOrPut(key) { ArrayList(2) }
        if (list.none { it === source }) {
            list.add(source)
        }
        if (isActiveFlightSource(key, source.sourceId)) {
            isActiveSourceAttached = true
            wasSourceAttachedDuringFlight = true
        }
    }

    internal fun unregisterLiveSource(key: AnchorCardKey, source: LiveAnchorSource) {
        source.coordinates = null
        val list = liveSources[key]
        if (list != null) {
            list.removeAll { it === source }
            if (list.isEmpty()) {
                liveSources.remove(key)
            }
        }
        if (activeHiddenKey == key) {
            val remaining = liveSources[key]
            val pinned = activeFlightSourceId
            val stillPresent = if (pinned != null) {
                remaining?.any { it.sourceId == pinned } == true
            } else {
                !remaining.isNullOrEmpty()
            }
            if (!stillPresent) {
                isActiveSourceAttached = false
                if (activeIsClosing && wasSourceAttachedDuringFlight && !isOffscreenDissolving) {
                    isOffscreenDissolving = true
                }
            }
        }
        val isRetainedSource = key in retainedAnchorKeys &&
            (retainedSourceIdByKey[key] == null || retainedSourceIdByKey[key] == source.sourceId)
        val isActiveSource = isActiveFlightSource(key, source.sourceId)
        if (!isActiveSource && !isRetainedSource) {
            val slotKey = SourceSlotKey(key, source.sourceId)
            boundsBySource.remove(slotKey)
            painterBySource.remove(slotKey)
            heroBridgeBySource.remove(slotKey)
            sourceCoverSignatureBySource.remove(slotKey)
            if (lastResolvedSourceIdByKey[key] == source.sourceId) {
                lastResolvedSourceIdByKey.remove(key)
            }
        }
        // Drop stale key-level geometry only once the last mounted source for this key detaches
        // and no active or retained route still relies on it.
        if (liveSources[key].isNullOrEmpty() && activeHiddenKey != key && key !in retainedAnchorKeys) {
            bounds.remove(key)
            retainedSourceIdByKey.remove(key)
            lastResolvedSourceIdByKey.remove(key)
        }
    }

    /**
     * Updates the in-flight target rect on every layout/draw frame while [key] is actively flying,
     * undoing underlay depth scaling so scrolling during collapse tracks the target card at 120Hz.
     */
    fun updateLiveFlightBounds(
        key: AnchorCardKey,
        rawUnclippedInRoot: Rect,
        cornerRadiusDp: Float,
        isHeroCard: Boolean = false,
        topChromeKey: AlbumZoomTopChromeKey? = null,
        hasEditorialBridge: Boolean = isHeroCard,
        sourceId: Any? = null,
        rawVisibleInRoot: Rect? = null,
    ) {
        if (activeHiddenKey != key) return
        if (sourceId != null && activeFlightSourceId != null && activeFlightSourceId != sourceId) {
            return
        }
        val restingRect = if (abs(currentUnderlayScale - 1f) > 1e-4f) {
            unscaleRectAroundPivot(rawUnclippedInRoot, underlayPivotInRoot, currentUnderlayScale)
        } else {
            rawUnclippedInRoot
        }
        if (!isValidAnchorRect(restingRect)) {
            return
        }
        val restingVisible = rawVisibleInRoot?.takeIf {
            !it.isEmpty && it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite()
        }?.let { vis ->
            if (abs(currentUnderlayScale - 1f) > 1e-4f) {
                unscaleRectAroundPivot(vis, underlayPivotInRoot, currentUnderlayScale)
            } else {
                vis
            }
        }
        val resolvedSourceId = sourceId ?: activeFlightSourceId
        val safeCorner = if (cornerRadiusDp.isFinite()) cornerRadiusDp.coerceAtLeast(0f) else 0f
        isActiveSourceAttached = true
        wasSourceAttachedDuringFlight = true
        if (!hostOriginInRoot.x.isFinite() || !hostOriginInRoot.y.isFinite()) return

        val vw = hostViewportSize.width
        val vh = hostViewportSize.height
        val hasViewport = vw.isFinite() && vh.isFinite() && vw > 1f && vh > 1f
        val intersectsViewport = !hasViewport || (
            restingRect.right > hostOriginInRoot.x + 1f &&
                restingRect.left < hostOriginInRoot.x + vw - 1f &&
                restingRect.bottom > hostOriginInRoot.y + 1f &&
                restingRect.top < hostOriginInRoot.y + vh - 1f
            )

        if (activeIsClosing) {
            if (!intersectsViewport) {
                // Mirror AlbumZoom: freeze last valid target rect and dissolve smoothly off-edge
                // instead of snapping to off-screen coordinates or overlapping another row.
                isOffscreenDissolving = true
                liveActiveVisibleHostRect = null
                return
            }
            if (isOffscreenDissolving) {
                // Target scrolled back into view while dissolving -> hand off immediately so the
                // collapsing ghost and the live visible row never flash or coexist.
                shouldFinishCollapseImmediately = true
                return
            }
        }

        update(
            key = key,
            rectInRoot = restingRect,
            cornerRadiusDp = safeCorner,
            isHeroCard = isHeroCard,
            topChromeKey = topChromeKey,
            hasEditorialBridge = hasEditorialBridge,
        )
        if (resolvedSourceId != null) {
            boundsBySource[SourceSlotKey(key, resolvedSourceId)] = AnchorCardBounds(
                rectInRoot = restingRect,
                cornerRadiusDp = safeCorner,
                isHeroCard = isHeroCard,
                topChromeKey = topChromeKey,
                hasEditorialBridge = hasEditorialBridge,
            )
        }
        val next = AnchorCardHostRect(
            left = restingRect.left - hostOriginInRoot.x,
            top = restingRect.top - hostOriginInRoot.y,
            right = restingRect.right - hostOriginInRoot.x,
            bottom = restingRect.bottom - hostOriginInRoot.y,
            cornerRadiusDp = safeCorner,
            anchorKey = key,
            isHeroCard = isHeroCard,
            topChromeKey = topChromeKey,
            hasEditorialBridge = hasEditorialBridge,
            sourceId = resolvedSourceId,
        )
        val nextVisible = if (intersectsViewport && restingVisible != null) {
            Rect(
                left = restingVisible.left - hostOriginInRoot.x,
                top = restingVisible.top - hostOriginInRoot.y,
                right = restingVisible.right - hostOriginInRoot.x,
                bottom = restingVisible.bottom - hostOriginInRoot.y,
            )
        } else {
            null
        }
        val prev = liveActiveAnchorHostRect
        val prevVisible = liveActiveVisibleHostRect
        val visibleUnchanged = (prevVisible == null && nextVisible == null) ||
            (
                prevVisible != null &&
                    nextVisible != null &&
                    abs(prevVisible.left - nextVisible.left) <= BOUNDS_EPSILON_PX &&
                    abs(prevVisible.top - nextVisible.top) <= BOUNDS_EPSILON_PX &&
                    abs(prevVisible.right - nextVisible.right) <= BOUNDS_EPSILON_PX &&
                    abs(prevVisible.bottom - nextVisible.bottom) <= BOUNDS_EPSILON_PX
                )
        if (prev != null &&
            prev.anchorKey == next.anchorKey &&
            prev.sourceId == next.sourceId &&
            abs(prev.left - next.left) <= BOUNDS_EPSILON_PX &&
            abs(prev.top - next.top) <= BOUNDS_EPSILON_PX &&
            abs(prev.right - next.right) <= BOUNDS_EPSILON_PX &&
            abs(prev.bottom - next.bottom) <= BOUNDS_EPSILON_PX &&
            abs(prev.cornerRadiusDp - next.cornerRadiusDp) <= CORNER_EPSILON_DP &&
            prev.isHeroCard == next.isHeroCard &&
            prev.topChromeKey == next.topChromeKey &&
            prev.hasEditorialBridge == next.hasEditorialBridge &&
            visibleUnchanged
        ) {
            return
        }
        liveActiveAnchorHostRect = next
        liveActiveVisibleHostRect = nextVisible
    }

    /** Returns the latest live-tracked host rect for an in-flight card, or [fallback] if stationary. */
    fun resolveLiveHostRect(fallback: AnchorCardHostRect): AnchorCardHostRect {
        val live = liveActiveAnchorHostRect
        return if (
            live != null &&
            live.anchorKey == fallback.anchorKey &&
            (fallback.sourceId == null || live.sourceId == null || live.sourceId == fallback.sourceId)
        ) {
            live
        } else {
            fallback
        }
    }

    /**
     * True once the active collapse target has been scrolled completely outside the host viewport
     * or detached by lazy recycling after mounting, signaling the overlay to dissolve smoothly.
     */
    fun isLiveTargetOffscreen(fallback: AnchorCardHostRect): Boolean {
        val key = fallback.anchorKey ?: return false
        if (activeHiddenKey != key) return false
        if (isOffscreenDissolving) return true
        if (wasSourceAttachedDuringFlight && !isActiveSourceAttached) return true
        val vw = hostViewportSize.width
        val vh = hostViewportSize.height
        if (!vw.isFinite() || !vh.isFinite() || vw <= 1f || vh <= 1f) return false
        val rect = resolveLiveHostRect(fallback)
        return rect.right <= 1f || rect.left >= vw - 1f || rect.bottom <= 1f || rect.top >= vh - 1f
    }

    fun hasAnchor(key: AnchorCardKey): Boolean =
        bounds.containsKey(key) ||
            boundsBySource.keys.any { it.anchorKey == key } ||
            liveSources[key]?.any { it.coordinates?.isAttached == true } == true

    fun updateTopChromeBottom(key: AlbumZoomTopChromeKey, bottomInRoot: Float) {
        if (bottomInRoot.isFinite() && bottomInRoot > 0f) {
            topChromeBottomMap[key] = bottomInRoot
        }
    }

    fun resolveTopChromeBottom(key: AlbumZoomTopChromeKey): Float = topChromeBottomMap[key] ?: 0f

    fun currentTopChromeAlpha(): Float {
        if (activeTopChromeKey == null) return 0f
        return AnchorCardTransitionSpec.anchorSourceTopChromeAlpha(
            activeExpandFractionProvider?.invoke() ?: 0f,
        )
    }

    fun observeTopChromeMotionFrame(): Float = activeExpandFractionProvider?.invoke() ?: 0f

    fun shouldPatchTopChromeBackdrop(key: AlbumZoomTopChromeKey): Boolean =
        shouldProxyTopChrome(key) &&
            activeHiddenKey != null &&
            currentTopChromeAlpha() > 0.001f

    /**
     * True while [key]'s top chrome should be proxied above the flying anchor card. Re-checks the
     * live anchor card rect so scrolling a collapsing card under or clear of the top bar adapts
     * immediately without sticking.
     */
    fun shouldProxyTopChrome(key: AlbumZoomTopChromeKey): Boolean {
        if (activeTopChromeKey != key) return false
        if (isOffscreenDissolving) return false
        val baseRect = activeAnchorHostRect ?: return true
        if (isLiveTargetOffscreen(baseRect)) return false
        val liveRect = resolveLiveHostRect(baseRect)
        val topChromeBottom = resolveTopChromeBottom(key)
        if (topChromeBottom <= 0f) return true
        return AnchorCardTransitionSpec.shouldProxyAnchorTopChrome(
            anchorTopInRoot = hostOriginInRoot.y + liveRect.top,
            topChromeBottomInRoot = topChromeBottom,
        )
    }

    fun drawPatchedAnchorCardInBackdrop(
        key: AlbumZoomTopChromeKey,
        backdropOriginInRoot: Offset,
        drawScope: DrawScope,
    ) {
        if (!shouldPatchTopChromeBackdrop(key)) return
        val anchorKey = activeHiddenKey ?: return
        val source = activeAnchorHostRect?.let(::resolveLiveHostRect) ?: return
        val viewportWidth = hostViewportSize.width
        val viewportHeight = hostViewportSize.height
        if (!viewportWidth.isFinite() ||
            !viewportHeight.isFinite() ||
            viewportWidth <= 0f ||
            viewportHeight <= 0f
        ) {
            return
        }

        val expand = activeExpandFractionProvider?.invoke() ?: 0f
        val closingStartRect = activeClosingStartRect
        val reveal: Rect
        val cornerDp: Float
        if (activeIsClosing && closingStartRect != null) {
            reveal = AnchorCardTransitionSpec.anchorRevealRectFromStart(
                source = source,
                startRect = closingStartRect,
                expandFraction = expand,
            )
            cornerDp = AnchorCardTransitionSpec.anchorRevealCornerDpFromStart(
                sourceCornerDp = source.cornerRadiusDp,
                startCornerDp = activeClosingStartCornerDp
                    ?: AnchorCardTransitionSpec.PREDICTIVE_MAX_CORNER_DP,
                expandFraction = expand,
            )
        } else {
            reveal = AnchorCardTransitionSpec.anchorRevealRect(
                source = source,
                fullWidth = viewportWidth,
                fullHeight = viewportHeight,
                expandFraction = expand,
            )
            cornerDp = AnchorCardTransitionSpec.anchorRevealCornerDp(
                sourceCornerDp = source.cornerRadiusDp,
                expandFraction = expand,
            )
        }

        val restingBackdropOrigin = unscalePointAroundPivot(
            point = backdropOriginInRoot,
            pivot = underlayPivotInRoot,
            scale = currentUnderlayScale,
        )
        val dx = hostOriginInRoot.x - restingBackdropOrigin.x
        val dy = hostOriginInRoot.y - restingBackdropOrigin.y
        val left = reveal.left + dx
        val top = reveal.top + dy
        val right = reveal.right + dx
        val bottom = reveal.bottom + dy
        val dstW = right - left
        val dstH = bottom - top
        if (!dstW.isFinite() ||
            !dstH.isFinite() ||
            dstW <= 0.5f ||
            dstH <= 0.5f
        ) {
            return
        }
        val canvasWidth = drawScope.size.width
        val canvasHeight = drawScope.size.height
        if (!canvasWidth.isFinite() ||
            !canvasHeight.isFinite() ||
            bottom <= 0f ||
            top >= canvasHeight ||
            right <= 0f ||
            left >= canvasWidth
        ) {
            return
        }

        val cornerPx = with(drawScope) {
            cornerDp.coerceAtLeast(0f).dp.toPx()
        }.coerceIn(0f, minOf(dstW, dstH) * 0.5f)
        backdropPatchClipPath.reset()
        backdropPatchClipPath.addRoundRect(
            RoundRect(
                rect = Rect(left = left, top = top, right = right, bottom = bottom),
                cornerRadius = CornerRadius(cornerPx, cornerPx),
            ),
        )

        drawScope.clipPath(backdropPatchClipPath) {
            drawRect(color = activeContainerColor)
            val painter = if (source.isHeroCard) {
                (if (source.hasEditorialBridge) resolveHeroBridge(anchorKey, source.sourceId)?.painter else null)
                    ?: resolvePainter(anchorKey, source.sourceId)
            } else {
                null
            }
            val bridgeAlpha = if (isCoverMatchedBridge(anchorKey, source.sourceId)) {
                AnchorCardTransitionSpec.anchorSourceBridgeAlpha(
                    expandFraction = expand,
                    isClosing = activeIsClosing,
                )
            } else {
                AnchorCardTransitionSpec.anchorMismatchedBridgeAlpha(
                    expandFraction = expand,
                    isClosing = activeIsClosing,
                )
            }
            if (painter != null && bridgeAlpha > 0.001f) {
                val intrinsic = painter.intrinsicSize
                val bridgeSize = Size(dstW, dstH)
                val scaleFactor = if (
                    intrinsic.isSpecified &&
                    intrinsic.width > 0f &&
                    intrinsic.height > 0f
                ) {
                    ContentScale.Crop.computeScaleFactor(intrinsic, bridgeSize)
                } else {
                    ScaleFactor(1f, 1f)
                }
                val drawWidth = if (intrinsic.isSpecified && intrinsic.width > 0f) {
                    intrinsic.width * scaleFactor.scaleX
                } else {
                    dstW
                }
                val drawHeight = if (intrinsic.isSpecified && intrinsic.height > 0f) {
                    intrinsic.height * scaleFactor.scaleY
                } else {
                    dstH
                }
                val drawLeft = left + (dstW - drawWidth) * 0.5f
                val drawTop = top + (dstH - drawHeight) * 0.5f
                translate(left = drawLeft, top = drawTop) {
                    with(painter) {
                        draw(
                            size = Size(drawWidth, drawHeight),
                            alpha = bridgeAlpha,
                        )
                    }
                }
            }
        }
    }

    fun readSourceAlpha(key: AnchorCardKey, sourceId: Any? = null): Float {
        if (activeHiddenKey != key) return 1f
        if (isOffscreenDissolving) return 1f
        if (sourceId != null && activeFlightSourceId != null && activeFlightSourceId != sourceId) {
            return 1f
        }
        if (!activeHasSourceBridge) return 1f
        val readExpand = activeExpandFractionProvider ?: return 0f
        return AnchorCardTransitionSpec.anchorSourceCardAlpha(
            expandFraction = readExpand(),
            hasSourceBridge = activeHasSourceBridge,
            isClosing = activeIsClosing,
        )
    }

    fun update(
        key: AnchorCardKey,
        rectInRoot: Rect,
        cornerRadiusDp: Float,
        isHeroCard: Boolean = false,
        topChromeKey: AlbumZoomTopChromeKey? = null,
        hasEditorialBridge: Boolean = isHeroCard,
    ) {
        if (!isValidAnchorRect(rectInRoot)) {
            return
        }
        val safeCorner = if (cornerRadiusDp.isFinite()) cornerRadiusDp.coerceAtLeast(0f) else 0f
        val previous = bounds[key]
        if (previous != null &&
            abs(previous.rectInRoot.left - rectInRoot.left) <= BOUNDS_EPSILON_PX &&
            abs(previous.rectInRoot.top - rectInRoot.top) <= BOUNDS_EPSILON_PX &&
            abs(previous.rectInRoot.right - rectInRoot.right) <= BOUNDS_EPSILON_PX &&
            abs(previous.rectInRoot.bottom - rectInRoot.bottom) <= BOUNDS_EPSILON_PX &&
            abs(previous.cornerRadiusDp - safeCorner) <= CORNER_EPSILON_DP &&
            previous.isHeroCard == isHeroCard &&
            previous.topChromeKey == topChromeKey &&
            previous.hasEditorialBridge == hasEditorialBridge
        ) {
            return
        }
        bounds[key] = AnchorCardBounds(
            rectInRoot = rectInRoot,
            cornerRadiusDp = safeCorner,
            isHeroCard = isHeroCard,
            topChromeKey = topChromeKey,
            hasEditorialBridge = hasEditorialBridge,
        )
    }

    fun updatePainter(key: AnchorCardKey, painter: Painter?, sourceId: Any? = null) {
        if (sourceId != null) {
            val slotKey = SourceSlotKey(key, sourceId)
            if (painter != null) {
                painterBySource[slotKey] = painter
            } else if (!isActiveFlightSource(key, sourceId)) {
                painterBySource.remove(slotKey)
            }
            return
        }
        if (painter != null) {
            painterMap[key] = painter
        } else if (activeHiddenKey != key) {
            painterMap.remove(key)
        }
    }

    fun resolvePainter(key: AnchorCardKey, sourceId: Any? = null): Painter? {
        val targetSourceId = sourceId ?: preferredSourceIdForVisual(key)
        if (targetSourceId != null) {
            painterBySource[SourceSlotKey(key, targetSourceId)]?.let { return it }
        }
        return painterMap[key]
    }

    fun updateHeroBridge(
        key: AnchorCardKey,
        visual: AnchorHeroBridgeVisual,
        sourceId: Any? = null,
    ) {
        if (sourceId != null) {
            val slotKey = SourceSlotKey(key, sourceId)
            val existing = heroBridgeBySource[slotKey]
            heroBridgeBySource[slotKey] = if (
                visual.painter == null &&
                existing?.painter != null &&
                isActiveFlightSource(key, sourceId)
            ) {
                visual.copy(painter = existing.painter)
            } else {
                visual
            }
        } else {
            val existing = heroBridgeMap[key]
            heroBridgeMap[key] = if (
                visual.painter == null &&
                existing?.painter != null &&
                activeHiddenKey == key
            ) {
                visual.copy(painter = existing.painter)
            } else {
                visual
            }
        }
    }

    fun resolveHeroBridge(key: AnchorCardKey, sourceId: Any? = null): AnchorHeroBridgeVisual? {
        val targetSourceId = sourceId ?: preferredSourceIdForVisual(key)
        if (targetSourceId != null) {
            heroBridgeBySource[SourceSlotKey(key, targetSourceId)]?.let { return it }
        }
        return heroBridgeMap[key]
    }

    fun updateSourceCoverSignature(
        key: AnchorCardKey,
        signature: String?,
        sourceId: Any? = null,
    ) {
        val normalized = signature?.trim().orEmpty()
        if (sourceId != null) {
            val slotKey = SourceSlotKey(key, sourceId)
            if (normalized.isNotEmpty()) {
                sourceCoverSignatureBySource[slotKey] = normalized
            } else {
                sourceCoverSignatureBySource.remove(slotKey)
            }
            return
        }
        if (normalized.isNotEmpty()) {
            sourceCoverSignatureMap[key] = normalized
        } else {
            sourceCoverSignatureMap.remove(key)
        }
    }

    fun resolveSourceCoverSignature(key: AnchorCardKey, sourceId: Any? = null): String? {
        val targetSourceId = sourceId ?: preferredSourceIdForVisual(key)
        if (targetSourceId != null) {
            sourceCoverSignatureBySource[SourceSlotKey(key, targetSourceId)]?.let { return it }
        }
        return sourceCoverSignatureMap[key]
    }

    fun updateDestinationCoverSignature(key: AnchorCardKey, signature: String?) {
        destinationCoverSignatureMap[key] = signature?.trim().orEmpty()
    }

    /**
     * True when the destination screen's hero cover matches the tapped source card's cover.
     * Coverless destinations ([AnchorCardKey.DailyRecommendations]) and playlists whose detail
     * cover diverges from the home card cover return `false` so [IosParallaxNavHost] uses a
     * tight, zero-bleed container cross-dissolve instead of stretching a mismatched photo across
     * the full screen.
     */
    fun isCoverMatchedBridge(key: AnchorCardKey, sourceId: Any? = null): Boolean {
        if (key is AnchorCardKey.DailyRecommendations) return false
        val dst = destinationCoverSignatureMap[key] ?: return true
        if (dst.isEmpty()) return false
        val src = resolveSourceCoverSignature(key, sourceId) ?: return true
        return src == dst
    }

    fun updateListRowBridge(key: AnchorCardKey, visual: AnchorListRowBridgeVisual) {
        listRowBridgeMap[key] = visual
    }

    fun resolveListRowBridge(key: AnchorCardKey): AnchorListRowBridgeVisual? = listRowBridgeMap[key]

    fun resolveInHost(
        key: AnchorCardKey,
        hostOriginInRoot: Offset,
        hostWidthPx: Float,
        hostHeightPx: Float,
    ): AnchorCardHostRect? {
        if (!hostOriginInRoot.x.isFinite() ||
            !hostOriginInRoot.y.isFinite() ||
            !hostWidthPx.isFinite() ||
            !hostHeightPx.isFinite() ||
            hostWidthPx <= 0f ||
            hostHeightPx <= 0f
        ) {
            return null
        }

        val preferredSourceId: Any? = when {
            pendingTapKey == key && pendingTapSourceId != null -> pendingTapSourceId
            activeHiddenKey == key && activeFlightSourceId != null -> activeFlightSourceId
            else -> retainedSourceIdByKey[key]
        }

        val sources = liveSources[key]
        if (!sources.isNullOrEmpty()) {
            var hasAnyAttachedSource = false
            var preferredCandidate: ResolvedLiveCandidate? = null
            var bestVisibleCandidate: ResolvedLiveCandidate? = null

            for (i in 0 until sources.size) {
                val source = sources[i]
                val liveCoords = source.coordinates?.takeIf { it.isAttached } ?: continue
                hasAnyAttachedSource = true
                val rawRect = liveCoords.unclippedBoundsInRoot()
                val restingRect = if (abs(currentUnderlayScale - 1f) > 1e-4f) {
                    unscaleRectAroundPivot(rawRect, underlayPivotInRoot, currentUnderlayScale)
                } else {
                    rawRect
                }
                if (!isValidAnchorRect(restingRect)) continue
                val safeCorner = if (source.cornerRadiusDp.isFinite()) {
                    source.cornerRadiusDp.coerceAtLeast(0f)
                } else {
                    0f
                }
                val measured = AnchorCardBounds(
                    rectInRoot = restingRect,
                    cornerRadiusDp = safeCorner,
                    isHeroCard = source.isHeroCard,
                    topChromeKey = source.topChromeKey,
                    hasEditorialBridge = source.hasEditorialBridge,
                )
                boundsBySource[SourceSlotKey(key, source.sourceId)] = measured

                val hostRect = toVisibleHostRect(
                    key = key,
                    sourceId = source.sourceId,
                    stored = measured,
                    hostOriginInRoot = hostOriginInRoot,
                    hostWidthPx = hostWidthPx,
                    hostHeightPx = hostHeightPx,
                ) ?: continue

                val visibleArea = computeVisibleAreaInHost(hostRect, hostWidthPx, hostHeightPx)
                val candidate = ResolvedLiveCandidate(
                    sourceId = source.sourceId,
                    measured = measured,
                    hostRect = hostRect,
                    visibleArea = visibleArea,
                )
                if (preferredSourceId != null && source.sourceId == preferredSourceId) {
                    preferredCandidate = candidate
                    break
                }
                if (bestVisibleCandidate == null ||
                    candidate.visibleArea > bestVisibleCandidate.visibleArea + 1f ||
                    (abs(candidate.visibleArea - bestVisibleCandidate.visibleArea) <= 1f &&
                        candidate.hostRect.top < bestVisibleCandidate.hostRect.top)
                ) {
                    bestVisibleCandidate = candidate
                }
            }

            val winner = preferredCandidate ?: bestVisibleCandidate
            if (winner != null) {
                update(
                    key = key,
                    rectInRoot = winner.measured.rectInRoot,
                    cornerRadiusDp = winner.measured.cornerRadiusDp,
                    isHeroCard = winner.measured.isHeroCard,
                    topChromeKey = winner.measured.topChromeKey,
                    hasEditorialBridge = winner.measured.hasEditorialBridge,
                )
                lastResolvedSourceIdByKey[key] = winner.sourceId
                return winner.hostRect
            }
            if (hasAnyAttachedSource) {
                return null
            }
        }

        val fallbackSourceId = preferredSourceId ?: lastResolvedSourceIdByKey[key]
        val storedBySource = fallbackSourceId?.let { boundsBySource[SourceSlotKey(key, it)] }
        val stored = storedBySource ?: bounds[key] ?: return null
        val resolvedSourceId = if (storedBySource != null) fallbackSourceId else null
        val hostRect = toVisibleHostRect(
            key = key,
            sourceId = resolvedSourceId,
            stored = stored,
            hostOriginInRoot = hostOriginInRoot,
            hostWidthPx = hostWidthPx,
            hostHeightPx = hostHeightPx,
        ) ?: return null
        if (resolvedSourceId != null) {
            lastResolvedSourceIdByKey[key] = resolvedSourceId
        }
        return hostRect
    }

    private fun isValidAnchorRect(rect: Rect): Boolean =
        rect.left.isFinite() &&
            rect.top.isFinite() &&
            rect.right.isFinite() &&
            rect.bottom.isFinite() &&
            rect.width >= MIN_ANCHOR_SIZE_PX &&
            rect.height >= MIN_ANCHOR_SIZE_PX

    private fun toVisibleHostRect(
        key: AnchorCardKey,
        sourceId: Any?,
        stored: AnchorCardBounds,
        hostOriginInRoot: Offset,
        hostWidthPx: Float,
        hostHeightPx: Float,
    ): AnchorCardHostRect? {
        val left = stored.rectInRoot.left - hostOriginInRoot.x
        val top = stored.rectInRoot.top - hostOriginInRoot.y
        val right = stored.rectInRoot.right - hostOriginInRoot.x
        val bottom = stored.rectInRoot.bottom - hostOriginInRoot.y
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) {
            return null
        }
        val width = right - left
        val height = bottom - top
        if (width < MIN_ANCHOR_SIZE_PX || height < MIN_ANCHOR_SIZE_PX) {
            return null
        }
        // Fully scrolled out of the host viewport: morphing from an invisible rect looks broken.
        if (right <= 0f || left >= hostWidthPx || bottom <= 0f || top >= hostHeightPx) {
            return null
        }
        return AnchorCardHostRect(
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            cornerRadiusDp = stored.cornerRadiusDp,
            anchorKey = key,
            isHeroCard = stored.isHeroCard,
            topChromeKey = stored.topChromeKey,
            hasEditorialBridge = stored.hasEditorialBridge,
            sourceId = sourceId,
        )
    }

    private fun computeVisibleAreaInHost(
        rect: AnchorCardHostRect,
        hostWidthPx: Float,
        hostHeightPx: Float,
    ): Float {
        val visibleWidth = (minOf(rect.right, hostWidthPx) - maxOf(rect.left, 0f)).coerceAtLeast(0f)
        val visibleHeight = (minOf(rect.bottom, hostHeightPx) - maxOf(rect.top, 0f)).coerceAtLeast(0f)
        return visibleWidth * visibleHeight
    }

    private companion object {
        const val MIN_ANCHOR_SIZE_PX = 24f
        const val BOUNDS_EPSILON_PX = 0.5f
        const val CORNER_EPSILON_DP = 0.01f
    }
}

/** Provides the anchor-card registry to browse content; `null` disables anchor tracking. */
val LocalAnchorCardRegistry = staticCompositionLocalOf<AnchorCardRegistry?> { null }

/**
 * Passively tracks this composable's [LayoutCoordinates] for [key] via a zero-`composed {}`
 * [Modifier.Node] (`LayoutAwareModifierNode` + `DrawModifierNode`). Root bounds are resolved
 * lazily only when [AnchorCardRegistry.resolveInHost] is invoked, detached nodes clean up on
 * [Modifier.Node.onDetach], and draw/alpha gating runs only while [key] is actively hidden.
 */
fun Modifier.anchorCardSource(
    key: AnchorCardKey?,
    cornerRadiusDp: Dp,
    isHeroCard: Boolean = false,
    hasEditorialBridge: Boolean = isHeroCard,
    sourceId: String? = null,
): Modifier {
    val resolvedKey = key ?: return this
    return this then AnchorCardSourceElement(
        key = resolvedKey,
        cornerRadiusDp = cornerRadiusDp,
        isHeroCard = isHeroCard,
        hasEditorialBridge = hasEditorialBridge,
        sourceId = sourceId,
    )
}

private data class AnchorCardSourceElement(
    val key: AnchorCardKey,
    val cornerRadiusDp: Dp,
    val isHeroCard: Boolean,
    val hasEditorialBridge: Boolean,
    val sourceId: String?,
) : ModifierNodeElement<AnchorCardSourceNode>() {
    override fun create(): AnchorCardSourceNode = AnchorCardSourceNode(
        key = key,
        cornerRadiusDp = cornerRadiusDp,
        isHeroCard = isHeroCard,
        hasEditorialBridge = hasEditorialBridge,
        sourceId = sourceId,
    )

    override fun update(node: AnchorCardSourceNode) {
        node.update(
            key = key,
            cornerRadiusDp = cornerRadiusDp,
            isHeroCard = isHeroCard,
            hasEditorialBridge = hasEditorialBridge,
            sourceId = sourceId,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "anchorCardSource"
        properties["key"] = key
        properties["cornerRadiusDp"] = cornerRadiusDp
        properties["isHeroCard"] = isHeroCard
        properties["hasEditorialBridge"] = hasEditorialBridge
        properties["sourceId"] = sourceId
    }
}

private class AnchorCardSourceNode(
    private var key: AnchorCardKey,
    private var cornerRadiusDp: Dp,
    private var isHeroCard: Boolean,
    private var hasEditorialBridge: Boolean,
    private var sourceId: String?,
) : Modifier.Node(),
    CompositionLocalConsumerModifierNode,
    LayoutAwareModifierNode,
    DrawModifierNode,
    PointerInputModifierNode {

    private var registeredRegistry: AnchorCardRegistry? = null
    private var registeredKey: AnchorCardKey? = null
    private var sourceEntry: AnchorCardRegistry.LiveAnchorSource? = null
    private var fadePaint: Paint? = null

    // Fall back to the semantic AnchorCardKey (never a fresh per-node Any()) so unique cards that
    // omit sourceId survive screen unmount/remount and keep live scroll tracking on collapse.
    private fun effectiveSourceId(): Any = sourceId ?: key

    override fun onAttach() {
        syncBinding(coordinates = null)
    }

    override fun onDetach() {
        val oldKey = registeredKey
        val oldEntry = sourceEntry
        if (oldKey != null && oldEntry != null) {
            registeredRegistry?.unregisterLiveSource(oldKey, oldEntry)
        }
        oldEntry?.coordinates = null
        sourceEntry = null
        registeredKey = null
        registeredRegistry = null
        fadePaint = null
    }

    fun update(
        key: AnchorCardKey,
        cornerRadiusDp: Dp,
        isHeroCard: Boolean,
        hasEditorialBridge: Boolean,
        sourceId: String?,
    ) {
        this.key = key
        this.cornerRadiusDp = cornerRadiusDp
        this.isHeroCard = isHeroCard
        this.hasEditorialBridge = hasEditorialBridge
        this.sourceId = sourceId
        if (isAttached) {
            syncBinding(coordinates = sourceEntry?.coordinates)
        }
    }

    private fun syncBinding(coordinates: LayoutCoordinates?): AnchorCardRegistry? {
        val registry = currentValueOf(LocalAnchorCardRegistry)
        val topChromeKey = currentValueOf(LocalAlbumZoomTopChromeKey)
        val oldRegistry = registeredRegistry
        val oldKey = registeredKey
        val oldEntry = sourceEntry

        if (registry == null) {
            if (oldKey != null && oldEntry != null) {
                oldRegistry?.unregisterLiveSource(oldKey, oldEntry)
            }
            sourceEntry = null
            registeredKey = null
            registeredRegistry = null
            return null
        }

        val safeCorner = if (cornerRadiusDp.value.isFinite()) {
            cornerRadiusDp.value.coerceAtLeast(0f)
        } else {
            0f
        }
        val targetSourceId = effectiveSourceId()
        val entry = if (
            oldRegistry === registry &&
            oldKey == key &&
            oldEntry != null &&
            oldEntry.sourceId == targetSourceId
        ) {
            oldEntry.apply {
                if (coordinates != null) {
                    this.coordinates = coordinates
                }
                this.cornerRadiusDp = safeCorner
                this.isHeroCard = isHeroCard
                this.topChromeKey = topChromeKey
                this.hasEditorialBridge = hasEditorialBridge
            }
        } else {
            if (oldKey != null && oldEntry != null) {
                oldRegistry?.unregisterLiveSource(oldKey, oldEntry)
            }
            AnchorCardRegistry.LiveAnchorSource(
                coordinates = coordinates,
                cornerRadiusDp = safeCorner,
                isHeroCard = isHeroCard,
                topChromeKey = topChromeKey,
                hasEditorialBridge = hasEditorialBridge,
                sourceId = targetSourceId,
            ).also { created ->
                sourceEntry = created
                registeredKey = key
                registeredRegistry = registry
                registry.registerLiveSource(key, created)
            }
        }
        if (coordinates != null) {
            entry.coordinates = coordinates
        }
        return registry
    }

    private fun pushLiveBoundsIfActive(
        registry: AnchorCardRegistry?,
        coordinates: LayoutCoordinates?,
    ) {
        val entry = sourceEntry ?: return
        if (registry == null || !registry.isActiveFlightSource(key, entry.sourceId)) return
        val coords = coordinates?.takeIf { it.isAttached } ?: return
        val rawRect = coords.unclippedBoundsInRoot()
        val rawVisible = coords.boundsInRoot().takeIf { !it.isEmpty }
        if (!rawRect.isEmpty) {
            registry.updateLiveFlightBounds(
                key = key,
                rawUnclippedInRoot = rawRect,
                cornerRadiusDp = entry.cornerRadiusDp,
                isHeroCard = entry.isHeroCard,
                topChromeKey = entry.topChromeKey,
                hasEditorialBridge = entry.hasEditorialBridge,
                sourceId = entry.sourceId,
                rawVisibleInRoot = rawVisible,
            )
        }
    }

    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        if (pass == PointerEventPass.Initial && pointerEvent.type == PointerEventType.Press) {
            val registry = registeredRegistry ?: return
            val entry = sourceEntry ?: return
            registry.selectSourceForNextTransition(key, entry.sourceId)
        }
    }

    override fun onCancelPointerInput() = Unit

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        val registry = syncBinding(coordinates = coordinates)
        pushLiveBoundsIfActive(registry, coordinates)
    }

    override fun ContentDrawScope.draw() {
        val registry = registeredRegistry ?: currentValueOf(LocalAnchorCardRegistry)
        val entry = sourceEntry
        if (registry == null || entry == null || !registry.isActiveFlightSource(key, entry.sourceId)) {
            drawContent()
            return
        }
        pushLiveBoundsIfActive(registry, entry.coordinates)
        val alpha = registry.readSourceAlpha(key, entry.sourceId)
        when {
            alpha <= 0.001f -> Unit
            alpha >= 0.999f -> drawContent()
            else -> {
                val paint = fadePaint ?: Paint().also { fadePaint = it }
                paint.alpha = alpha
                drawContext.canvas.saveLayer(Rect(Offset.Zero, size), paint)
                try {
                    drawContent()
                } finally {
                    drawContext.canvas.restore()
                }
            }
        }
    }
}

/**
 * Pure geometry/timing constants and math for the anchor-card container transform.
 * Kept stateless and allocation-free so 120Hz transitions never allocate `Path` objects.
 */
object AnchorCardTransitionSpec {
    const val OPEN_DAMPING_RATIO: Float = 0.90f
    const val OPEN_STIFFNESS: Float = 310f
    const val VISIBILITY_THRESHOLD: Float = 0.004f

    const val EXIT_DAMPING_RATIO: Float = 0.98f
    const val EXIT_STIFFNESS: Float = 335f

    const val UNDERLAY_MAX_BLUR_DP: Float = 7f
    const val UNDERLAY_MIN_SCALE: Float = 0.955f
    const val UNDERLAY_MAX_SCRIM_ALPHA: Float = 0.18f

    const val PEAK_CORNER_DP: Float = 28f
    const val PREDICTIVE_MAX_CORNER_DP: Float = 32f
    const val PREDICTIVE_MIN_SCALE: Float = 0.86f
    const val PREDICTIVE_MAX_SHIFT_X_DP: Float = 28f
    const val PREDICTIVE_MAX_SHIFT_Y_DP: Float = 24f
    const val PREDICTIVE_UNDERLAY_BREATHE_FRACTION: Float = 0.35f
    const val PREDICTIVE_COMMIT_MIN_PROGRESS: Float = 0.01f
    const val PREDICTIVE_CANCEL_DAMPING_RATIO: Float = 0.90f
    const val PREDICTIVE_CANCEL_STIFFNESS: Float = 380f
    const val CORNER_RELAX_START: Float = 0.78f
    private const val CORNER_RISE_END: Float = 0.35f

    const val CONTENT_FOLLOW_MAX_PX: Float = 36f

    const val CARD_MAX_ELEVATION_DP: Float = 18f
    const val SOURCE_BRIDGE_FADE_END: Float = 0.44f
    const val SOURCE_TOP_CHROME_FADE_END: Float = 0.44f
    const val SURFACE_BLEND_END: Float = 0.55f

    const val LIST_ROW_MIN_CONTENT_SCALE: Float = 0.92f
    const val LIST_ROW_HANDOFF_OPEN_END: Float = 0.16f
    const val LIST_ROW_HANDOFF_CLOSE_END: Float = 0.28f
    const val LIST_ROW_BRIDGE_OPEN_END: Float = 0.28f
    const val LIST_ROW_BRIDGE_CLOSE_START: Float = 0.45f
    const val LIST_ROW_BRIDGE_CLOSE_END: Float = 0.04f
    const val HERO_CARD_MIN_CONTENT_SCALE: Float = 0.68f
    const val HERO_CARD_MAX_START_SCALE: Float = 0.92f

    /**
     * Interpolates the reveal window from the source card rect to the full host viewport with a
     * direct linear lerp on every edge. Pacing comes exclusively from the physics spring, so no
     * extra easing is stacked on top of the animated progress.
     * `NaN` is treated as `0f` (fully collapsed) so a bad read can never produce an invisible
     * zero-size clip that flashes the screen.
     */
    fun anchorRevealRect(
        source: AnchorCardHostRect,
        fullWidth: Float,
        fullHeight: Float,
        expandFraction: Float,
    ): Rect {
        val fraction = safeExpandFraction(expandFraction)
        val targetWidth = if (fullWidth.isFinite()) fullWidth.coerceAtLeast(0f) else 0f
        val targetHeight = if (fullHeight.isFinite()) fullHeight.coerceAtLeast(0f) else 0f
        val sourceLeft = finiteOrZero(source.left)
        val sourceTop = finiteOrZero(source.top)
        val sourceRight = finiteOrZero(source.right)
        val sourceBottom = finiteOrZero(source.bottom)
        return Rect(
            left = lerp(sourceLeft, 0f, fraction),
            top = lerp(sourceTop, 0f, fraction),
            right = lerp(sourceRight, targetWidth, fraction),
            bottom = lerp(sourceBottom, targetHeight, fraction),
        )
    }

    /**
     * Interpolates the reveal window from the source card rect to the predictive closing start
     * rect captured at drag-release, so the backdrop patch lands on the exact handoff geometry.
     */
    fun anchorRevealRectFromStart(
        source: AnchorCardHostRect,
        startRect: Rect,
        expandFraction: Float,
    ): Rect {
        val fraction = safeExpandFraction(expandFraction)
        return Rect(
            left = lerp(finiteOrZero(source.left), finiteOrZero(startRect.left), fraction),
            top = lerp(finiteOrZero(source.top), finiteOrZero(startRect.top), fraction),
            right = lerp(finiteOrZero(source.right), finiteOrZero(startRect.right), fraction),
            bottom = lerp(finiteOrZero(source.bottom), finiteOrZero(startRect.bottom), fraction),
        )
    }

    fun anchorRevealCornerDpFromStart(
        sourceCornerDp: Float,
        startCornerDp: Float,
        expandFraction: Float,
    ): Float {
        val fraction = safeExpandFraction(expandFraction)
        val src = if (sourceCornerDp.isFinite()) sourceCornerDp.coerceAtLeast(0f) else 0f
        val dst = if (startCornerDp.isFinite()) startCornerDp.coerceAtLeast(0f) else 0f
        return lerp(src, dst, smoothStep(fraction)).coerceAtLeast(0f)
    }

    /**
     * Floating-card geometry during the predictive back drag. The page shrinks around its center
     * toward [PREDICTIVE_MIN_SCALE], drifts slightly toward the opposite edge of the initiating
     * gesture, and vertically follows the finger through a bounded rubber-band.
     */
    fun predictiveFloatingCardRect(
        fullWidth: Float,
        fullHeight: Float,
        progress: Float,
        swipeEdge: Int,
        dragOffsetYPx: Float,
        densityPxPerDp: Float,
    ): Rect {
        val p = safeExpandFraction(progress)
        val safeW = if (fullWidth.isFinite()) fullWidth.coerceAtLeast(0f) else 0f
        val safeH = if (fullHeight.isFinite()) fullHeight.coerceAtLeast(0f) else 0f
        val safeDensity = if (densityPxPerDp.isFinite()) densityPxPerDp.coerceAtLeast(0f) else 1f
        val scale = lerp(1f, PREDICTIVE_MIN_SCALE, p)
        val w = safeW * scale
        val h = safeH * scale
        val edgeSign = if (swipeEdge == 1) -1f else 1f
        val shiftX = edgeSign * PREDICTIVE_MAX_SHIFT_X_DP * safeDensity * p
        val maxShiftY = PREDICTIVE_MAX_SHIFT_Y_DP * safeDensity
        val safeDy = if (dragOffsetYPx.isFinite()) dragOffsetYPx else 0f
        val rawDy = safeDy * 0.25f
        val shiftY = if (maxShiftY > 0f) rawDy / (1f + abs(rawDy) / maxShiftY) else 0f
        val cx = safeW * 0.5f + shiftX
        val cy = safeH * 0.5f + shiftY
        return Rect(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
    }

    fun predictiveFloatingCardCornerDp(progress: Float): Float =
        PREDICTIVE_MAX_CORNER_DP * smoothStep(safeExpandFraction(progress))

    fun predictiveFloatingCardElevationDp(progress: Float): Float =
        CARD_MAX_ELEVATION_DP * safeExpandFraction(progress)

    fun predictiveUnderlayExpandFraction(progress: Float): Float =
        (1f - PREDICTIVE_UNDERLAY_BREATHE_FRACTION * safeExpandFraction(progress))
            .coerceIn(0f, 1f)

    /**
     * Uniform destination-content scale for a predictive commit handoff. It starts at the release
     * card's scale and lands exactly on the source card's normal start scale at `expand = 0f`.
     */
    fun anchorContentScaleFromStart(
        source: AnchorCardHostRect,
        fullWidth: Float,
        startScale: Float,
        expandFraction: Float,
    ): Float {
        val sourceStartScale = anchorContentScale(
            source = source,
            fullWidth = fullWidth,
            expandFraction = 0f,
        )
        val safeEnd = if (startScale.isFinite()) startScale.coerceIn(0.5f, 1f) else 1f
        return lerp(sourceStartScale, safeEnd, safeExpandFraction(expandFraction))
    }

    /**
     * Uniform destination-content scale. Hero cards start from their measured cover width while
     * list rows start near full size so text is never rendered microscopic.
     */
    fun anchorContentScale(
        source: AnchorCardHostRect,
        fullWidth: Float,
        expandFraction: Float,
    ): Float {
        val fraction = safeExpandFraction(expandFraction)
        val sourceWidth = source.right - source.left
        val heroStartScale = if (
            source.isHeroCard &&
            fullWidth.isFinite() &&
            fullWidth > 1f &&
            sourceWidth.isFinite()
        ) {
            (sourceWidth / fullWidth).coerceIn(
                HERO_CARD_MIN_CONTENT_SCALE,
                HERO_CARD_MAX_START_SCALE,
            )
        } else {
            LIST_ROW_MIN_CONTENT_SCALE
        }
        val startScale = if (heroStartScale.isFinite()) {
            heroStartScale
        } else {
            LIST_ROW_MIN_CONTENT_SCALE
        }
        return lerp(startScale, 1f, fraction)
    }

    /**
     * Rounded-rect radius over the flight: rises from the source card's corners to [PEAK_CORNER_DP]
     * by 35%, holds until [CORNER_RELAX_START], then relaxes to square by landing.
     */
    fun anchorRevealCornerDp(sourceCornerDp: Float, expandFraction: Float): Float {
        val fraction = safeExpandFraction(expandFraction)
        val sourceCorner = if (sourceCornerDp.isFinite()) {
            sourceCornerDp.coerceIn(0f, PEAK_CORNER_DP)
        } else {
            0f
        }
        return when {
            fraction <= 0f -> sourceCorner
            fraction < CORNER_RISE_END -> lerp(
                sourceCorner,
                PEAK_CORNER_DP,
                smoothStep(fraction / CORNER_RISE_END),
            )
            fraction <= CORNER_RELAX_START -> PEAK_CORNER_DP
            fraction >= 1f -> 0f
            else -> PEAK_CORNER_DP * (
                1f - smoothStep((fraction - CORNER_RELAX_START) / (1f - CORNER_RELAX_START))
                )
        }
    }

    /**
     * Destination page content opacity for coverless / cover-mismatched cards (Daily Recs or a
     * playlist whose detail cover differs from its home card). Ramps in early on open (`0.00 ->
     * 0.14`) and stays full on close until `0.14` (`0.14 -> 0.04`), guaranteeing `~1.0` SrcOver
     * coverage under [anchorMismatchedBridgeAlpha] with zero mid-flight `bgCanvas` bleed.
     */
    fun anchorMismatchedContentAlpha(expandFraction: Float, isClosing: Boolean = false): Float {
        val fraction = safeExpandFraction(expandFraction)
        return if (isClosing) {
            smoothStep(((fraction - 0.04f) / 0.10f).coerceIn(0f, 1f))
        } else {
            smoothStep((fraction / 0.14f).coerceIn(0f, 1f))
        }
    }

    /**
     * Source-card bridge opacity for coverless / cover-mismatched cards. Confines the source card
     * face to the card-scale portion of the flight (`0.04 -> 0.32` open, `0.40 -> 0.08` close) so
     * an unrelated card photo never stretches across the full viewport over the detail tracklist.
     */
    fun anchorMismatchedBridgeAlpha(expandFraction: Float, isClosing: Boolean = false): Float {
        val fraction = safeExpandFraction(expandFraction)
        return if (isClosing) {
            1f - smoothStep(((fraction - 0.08f) / 0.32f).coerceIn(0f, 1f))
        } else {
            1f - smoothStep(((fraction - 0.04f) / 0.28f).coerceIn(0f, 1f))
        }
    }

    /**
     * Destination page content opacity for bridged list-row transitions (Library categories).
     * Keeps destination content crisp under the pixel-matched [anchorListRowBridgeAlpha] overlay
     * (`0.00 -> 0.14` open, `0.08 -> 0.02` close) so no blank white slab ever appears.
     */
    fun anchorListRowContentAlpha(expandFraction: Float, isClosing: Boolean = false): Float {
        val fraction = safeExpandFraction(expandFraction)
        return if (isClosing) {
            smoothStep(((fraction - 0.02f) / 0.06f).coerceIn(0f, 1f))
        } else {
            smoothStep((fraction / 0.14f).coerceIn(0f, 1f))
        }
    }

    /**
     * Incoming page content fades in smoothly once the card shell has lifted, and fades out
     * cleanly before a non-bridged list row shell dissolves onto the real row underneath.
     * Opening ramps `0.12 -> 0.50`, closing ramps `0.26 -> 0.84`.
     */
    fun anchorCardContentAlpha(expandFraction: Float, isClosing: Boolean = false): Float {
        val fraction = safeExpandFraction(expandFraction)
        return if (isClosing) {
            smoothStep(((fraction - 0.26f) / 0.58f).coerceIn(0f, 1f))
        } else {
            smoothStep(((fraction - 0.12f) / 0.38f).coerceIn(0f, 1f))
        }
    }

    /**
     * Source-cover bridge fades out as the destination fades in. Opening ramps `0.00 -> 0.55`,
     * closing ramps `0.05 -> 0.68`, keeping the combined `max(content, bridge)` bright throughout.
     */
    fun anchorSourceBridgeAlpha(expandFraction: Float, isClosing: Boolean = false): Float {
        val fraction = safeExpandFraction(expandFraction)
        return if (isClosing) {
            1f - smoothStep(((fraction - 0.05f) / 0.63f).coerceIn(0f, 1f))
        } else {
            1f - smoothStep((fraction / 0.55f).coerceIn(0f, 1f))
        }
    }

    /**
     * Replayed source top-chrome opacity: fully opaque on Open Frame 0 and gone by 44% of the
     * flight so the recorded chrome layer never lingers over the expanding page.
     */
    fun anchorSourceTopChromeAlpha(expandFraction: Float): Float =
        1f - smoothStep(
            (safeExpandFraction(expandFraction) / SOURCE_TOP_CHROME_FADE_END).coerceIn(0f, 1f),
        )

    fun shouldProxyAnchorTopChrome(
        anchorTopInRoot: Float,
        topChromeBottomInRoot: Float,
    ): Boolean {
        if (!anchorTopInRoot.isFinite() || !topChromeBottomInRoot.isFinite() || topChromeBottomInRoot <= 0f) {
            return false
        }
        return anchorTopInRoot < topChromeBottomInRoot + 4f
    }

    /**
     * Opacity of the pixel-matched list-row bridge. Opening fades it out over `0.00 -> 0.28`;
     * closing holds it fully visible through `0.04` then fades out by `0.45`, so the collapse
     * lands on the exact source row without a cross-dissolve gap.
     */
    fun anchorListRowBridgeAlpha(expandFraction: Float, isClosing: Boolean): Float {
        val fraction = safeExpandFraction(expandFraction)
        if (!isClosing) {
            return 1f - smoothStep((fraction / LIST_ROW_BRIDGE_OPEN_END).coerceIn(0f, 1f))
        }
        val closeProgress = (
            (fraction - LIST_ROW_BRIDGE_CLOSE_END) /
                (LIST_ROW_BRIDGE_CLOSE_START - LIST_ROW_BRIDGE_CLOSE_END)
            ).coerceIn(0f, 1f)
        return 1f - smoothStep(closeProgress)
    }

    /**
     * Editorial overlay alpha of the bridged hero card: fully opaque on the source card and gone by
     * 36% of the flight, keeping the 3-layer bridge visually identical at both ends.
     */
    fun anchorHeroEditorialAlpha(expandFraction: Float): Float {
        val fraction = safeExpandFraction(expandFraction)
        return 1f - smoothStep((fraction / 0.36f).coerceIn(0f, 1f))
    }

    /**
     * Vertical landing translation for the destination content. Compensates the status-bar inset
     * proportionally to the remaining collapse so the page starts inset-correct and lands at `0f`.
     */
    fun anchorContentTranslationY(
        revealTop: Float,
        statusBarTopPx: Float,
        expandFraction: Float,
    ): Float {
        val safeTop = if (revealTop.isFinite()) revealTop else 0f
        val safeInset = if (statusBarTopPx.isFinite()) statusBarTopPx.coerceAtLeast(0f) else 0f
        val f = safeExpandFraction(expandFraction)
        return (safeTop - safeInset * (1f - f)).coerceAtLeast(-safeInset)
    }

    /**
     * For cover-bridged cards (`hasSourceBridge == true`), the shell stays opaque while the source
     * card hides underneath. For list rows (`hasSourceBridge == false`), the real underlying row
     * and its dividers stay at `alpha = 1f` on every frame while the clipped surface shell smoothly
     * rises (`0.00 -> 0.16`) or dissolves (`0.28 -> 0.00`) over it — guaranteeing `1.0` SrcOver
     * coverage with zero opacity dip, zero text flash, and zero hairline divider pop.
     */
    fun anchorCardShellAlpha(
        expandFraction: Float,
        hasSourceBridge: Boolean = false,
        isClosing: Boolean = false,
    ): Float {
        if (hasSourceBridge) return 1f
        val span = if (isClosing) LIST_ROW_HANDOFF_CLOSE_END else LIST_ROW_HANDOFF_OPEN_END
        return smoothStep((safeExpandFraction(expandFraction) / span).coerceIn(0f, 1f))
    }

    /**
     * Hides the source card only when the flying card carries a pixel-matched cover bridge; list
     * rows remain opaque underneath so neither row text nor grouped-card dividers ever flash.
     */
    fun anchorSourceCardAlpha(
        expandFraction: Float,
        hasSourceBridge: Boolean,
        isClosing: Boolean,
    ): Float = if (hasSourceBridge) 0f else 1f

    /** Elevation peaks mid-flight and settles back to the flat detail surface on landing. */
    fun anchorCardElevationDp(expandFraction: Float): Float {
        val fraction = safeExpandFraction(expandFraction)
        return (CARD_MAX_ELEVATION_DP * sin(PI * fraction.toDouble()))
            .toFloat()
            .coerceAtLeast(0f)
    }

    /** Blends the browse surface colour into the destination colour during the opening arc. */
    fun anchorSurfaceBlendFraction(expandFraction: Float): Float {
        val fraction = safeExpandFraction(expandFraction)
        return smoothStep((fraction / SURFACE_BLEND_END).coerceIn(0f, 1f))
    }

    /**
     * Tiny vertical counter-drift so content starts visually centered on the source card and
     * settles at rest without any scale distortion of the 1:1 layout.
     */
    fun anchorContentFollowOffsetY(
        source: AnchorCardHostRect,
        fullHeight: Float,
        expandFraction: Float,
    ): Float {
        val fraction = safeExpandFraction(expandFraction)
        if (!fullHeight.isFinite() || fullHeight <= 0f) return 0f
        val sourceCenterY = (source.top + source.bottom) * 0.5f
        if (!sourceCenterY.isFinite()) return 0f
        val drift = ((sourceCenterY - fullHeight * 0.5f) * 0.12f)
            .coerceIn(-CONTENT_FOLLOW_MAX_PX, CONTENT_FOLLOW_MAX_PX)
        return drift * (1f - fraction)
    }

    fun anchorUnderlayBlurDp(expandFraction: Float, reduceMotion: Boolean): Float =
        if (reduceMotion) 0f else UNDERLAY_MAX_BLUR_DP * safeExpandFraction(expandFraction)

    fun anchorUnderlayScale(expandFraction: Float, reduceMotion: Boolean): Float =
        if (reduceMotion) {
            1f
        } else {
            lerp(1f, UNDERLAY_MIN_SCALE, safeExpandFraction(expandFraction))
        }

    fun anchorUnderlayScrimAlpha(expandFraction: Float): Float =
        UNDERLAY_MAX_SCRIM_ALPHA * safeExpandFraction(expandFraction)

    private fun safeExpandFraction(raw: Float): Float =
        if (raw.isNaN()) 0f else raw.coerceIn(0f, 1f)

    private fun finiteOrZero(value: Float): Float =
        if (value.isFinite()) value else 0f

    private fun lerp(start: Float, stop: Float, fraction: Float): Float =
        start + (stop - start) * fraction

    private fun smoothStep(fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/**
 * Gesture-scoped state for the ColorOS-style predictive back floating card.
 *
 * The card is driven directly by [Animatable] so drag updates never schedule a full recomposition
 * of the navigation host. Commit-start geometry is latched at release and consumed exactly once by
 * the incoming [NavTransitionMode.ANCHOR_COLLAPSE] flight, providing C0 continuity.
 */
@Stable
class AnchorPredictiveBackState<T> {
    data class PredictiveCommitStart(
        val key: AnchorCardKey,
        val startRect: Rect,
        val startCornerDp: Float,
        val startUnderlayExpand: Float,
    )

    var isActive: Boolean by mutableStateOf(false)
    var isDragging: Boolean by mutableStateOf(false)
    var previewUnderlayState: T? by mutableStateOf(null)
    var activeAnchorKey: AnchorCardKey? by mutableStateOf(null)
    var progressAnim: Animatable<Float, AnimationVector1D> by mutableStateOf(Animatable(0f))
        private set
    var liveDragProgress: Float by mutableFloatStateOf(0f)
        private set
    var swipeEdge: Int by mutableIntStateOf(0)
    var dragOffsetYPx: Float by mutableFloatStateOf(0f)

    val currentProgress: Float
        get() = if (isDragging) liveDragProgress else progressAnim.value

    private var gestureEpoch: Int = 0
    private var pendingCommitStart: PredictiveCommitStart? = null
    private var cancelJob: Job? = null

    private fun resetProgressAnimIfNeeded() {
        if (progressAnim.value != 0f || progressAnim.isRunning) {
            progressAnim = Animatable(0f)
        }
    }

    fun latchCommitStart(start: PredictiveCommitStart) {
        pendingCommitStart = start
    }

    fun clearPendingCommitStart() {
        pendingCommitStart = null
    }

    fun consumeCommitStart(key: AnchorCardKey): PredictiveCommitStart? {
        val current = pendingCommitStart
        pendingCommitStart = null
        return if (current != null && current.key == key) current else null
    }

    fun beginGesture(underlayState: T, anchorKey: AnchorCardKey): Int {
        gestureEpoch += 1
        cancelJob?.cancel()
        cancelJob = null
        resetProgressAnimIfNeeded()
        liveDragProgress = 0f
        isDragging = true
        isActive = true
        previewUnderlayState = underlayState
        activeAnchorKey = anchorKey
        dragOffsetYPx = 0f
        return gestureEpoch
    }

    fun updateGesture(progress: Float, swipeEdge: Int, dragOffsetYPx: Float) {
        this.swipeEdge = swipeEdge
        this.dragOffsetYPx = dragOffsetYPx
        this.liveDragProgress = progress.coerceIn(0f, 1f)
    }

    fun finishCommit(epoch: Int) {
        if (gestureEpoch == epoch) {
            cancelJob?.cancel()
            cancelJob = null
            resetProgressAnimIfNeeded()
            isDragging = false
            isActive = false
            previewUnderlayState = null
            activeAnchorKey = null
            liveDragProgress = 0f
            dragOffsetYPx = 0f
        }
    }

    fun scheduleCancelWithSpring(
        scope: CoroutineScope,
        epoch: Int,
        slowMotionFactor: Float = 1f,
    ) {
        if (gestureEpoch != epoch) return
        cancelJob?.cancel()
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            cancelWithSpring(epoch = epoch, slowMotionFactor = slowMotionFactor)
        }
        cancelJob = job
        job.invokeOnCompletion {
            if (cancelJob === job) {
                cancelJob = null
            }
        }
    }

    suspend fun cancelWithSpring(epoch: Int, slowMotionFactor: Float = 1f) {
        if (gestureEpoch != epoch) return
        val anim = progressAnim
        val startProgress = if (isDragging) liveDragProgress else anim.value
        anim.snapTo(startProgress)
        if (gestureEpoch != epoch) return
        isDragging = false
        anim.animateTo(
            targetValue = 0f,
            animationSpec = SpringSpec(
                dampingRatio = AnchorCardTransitionSpec.PREDICTIVE_CANCEL_DAMPING_RATIO,
                stiffness = scaledStiffness(
                    baseStiffness = AnchorCardTransitionSpec.PREDICTIVE_CANCEL_STIFFNESS,
                    slowMotionFactor = slowMotionFactor,
                ),
                visibilityThreshold = 0.002f,
            ),
        )
        if (gestureEpoch == epoch) {
            anim.snapTo(0f)
            isActive = false
            previewUnderlayState = null
            activeAnchorKey = null
            liveDragProgress = 0f
            dragOffsetYPx = 0f
        }
    }

    fun clearImmediately() {
        gestureEpoch += 1
        cancelJob?.cancel()
        cancelJob = null
        resetProgressAnimIfNeeded()
        liveDragProgress = 0f
        isDragging = false
        isActive = false
        previewUnderlayState = null
        activeAnchorKey = null
        dragOffsetYPx = 0f
        pendingCommitStart = null
    }
}

/**
 * Hardware rounded-rect clip (`Outline.Rounded`) whose rect and radius are read lazily per frame.
 * Zero `Path()` allocations, keeping the container transform cheap at 120Hz.
 */
class AnchorRevealClipShape(
    private val readSizeRect: (Size) -> Rect,
    private val readCornerPx: () -> Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val rect = readSizeRect(size)
        val width = rect.width.coerceAtLeast(1f)
        val height = rect.height.coerceAtLeast(1f)
        val rawCorner = readCornerPx()
        val corner = if (rawCorner.isFinite()) rawCorner.coerceAtLeast(0f) else 0f
        val radius = min(corner, min(width, height) * 0.5f)
        return Outline.Rounded(
            RoundRect(
                rect = rect,
                cornerRadius = CornerRadius(radius, radius),
            ),
        )
    }
}
