package com.amplayer.navidrome.automation.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.automation.navigation.UiAlignMode
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.model.Album
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal fun interface LibraryAlbumGridIndexResolver {
    fun resolveGridItemIndex(albumId: String): Int?
}

internal data class RegisteredAlbumGridBinding(
    val resolver: LibraryAlbumGridIndexResolver,
    val isLoadingMore: () -> Boolean = { false },
)

/**
 * Binds an ordered `albumId -> LazyVerticalGrid itemIndex` resolver (accounting for header slots)
 * and pagination loading probe for `library.albums` without triggering recomposition on scroll.
 */
@Composable
internal fun RegisterLibraryAlbumsGridIndexResolver(
    gridState: LazyGridState,
    resolver: LibraryAlbumGridIndexResolver,
    isLoadingMore: () -> Boolean = { false },
) {
    val currentResolver by rememberUpdatedState(resolver)
    val currentLoadingMore by rememberUpdatedState(isLoadingMore)
    val binding = remember(gridState) {
        RegisteredAlbumGridBinding(
            resolver = LibraryAlbumGridIndexResolver { albumId -> currentResolver.resolveGridItemIndex(albumId) },
            isLoadingMore = { currentLoadingMore() },
        )
    }
    DisposableEffect(gridState, binding) {
        AppUiAutomationAlbumZoomOpener.registerGridIndexBinding(gridState, binding)
        onDispose { AppUiAutomationAlbumZoomOpener.unregisterGridIndexBinding(gridState, binding) }
    }
}

/**
 * Resolves and clicks a mounted album card (`library.albums.item`, `home.section.item`, or
 * `home.hero.card`) so `goto library.album.detail` traverses the real shared-element Zoom anchor
 * (`openAlbumWithZoom`) instead of bypassing card bounds via horizontal route push.
 */
internal object AppUiAutomationAlbumZoomOpener {

    private const val TARGET_LIBRARY_ALBUMS_ITEM = "library.albums.item"
    private const val TARGET_HOME_SECTION_ITEM = "home.section.item"
    private const val TARGET_HOME_HERO_CARD = "home.hero.card"
    internal const val MAX_MOUNT_WAIT_FRAMES = 20
    private const val MAX_PAGING_FALLBACK_ROUNDS = 6
    private const val PAGING_WAIT_FRAMES_PER_ROUND = 8
    private const val PAGING_POLL_DELAY_MS = 32L
    private const val CENTER_OFFSET_FRACTION = 0.25f
    private const val BASE_HEADER_SLOTS = 1
    private const val PLUGIN_ALBUMS_HEADER_SLOTS = 1

    private val gridBindingsLock = Any()
    private val gridBindings: MutableMap<LazyGridState, RegisteredAlbumGridBinding> =
        Collections.synchronizedMap(WeakHashMap())
    private val activeGridBindingRef = AtomicReference<RegisteredAlbumGridBinding?>(null)
    private val lastAlbumZoomRef = AtomicReference<Pair<String, Boolean>?>(null)

    internal fun registerGridIndexBinding(gridState: LazyGridState, binding: RegisteredAlbumGridBinding) {
        synchronized(gridBindingsLock) { gridBindings[gridState] = binding }
        activeGridBindingRef.set(binding)
    }

    internal fun unregisterGridIndexBinding(gridState: LazyGridState, expected: RegisteredAlbumGridBinding) {
        synchronized(gridBindingsLock) {
            if (gridBindings[gridState] === expected) gridBindings.remove(gridState)
        }
        activeGridBindingRef.compareAndSet(expected, null)
    }

    internal fun resolveGridIndexBinding(gridState: LazyGridState?): RegisteredAlbumGridBinding? {
        if (gridState != null) {
            synchronized(gridBindingsLock) { gridBindings[gridState]?.let { return it } }
        }
        return activeGridBindingRef.get()
    }

    internal fun recordLastAlbumZoomUsed(albumId: String, usedZoom: Boolean) {
        lastAlbumZoomRef.set(albumId to usedZoom)
    }

    internal fun lastAlbumZoomUsedFor(albumId: String?): Boolean? {
        val recorded = lastAlbumZoomRef.get() ?: return null
        return if (albumId.isNullOrBlank() || recorded.first == albumId) recorded.second else null
    }

    internal fun resolveAlbumZoomUsed(bindings: AppShellAutomationBindings, entityId: String?): Boolean? {
        val activeZoomAlbumId = bindings.albumZoomController?.takeIf { it.isBlockingBackNavigation }?.activeAlbum?.id
        if (activeZoomAlbumId != null && (entityId.isNullOrBlank() || activeZoomAlbumId == entityId)) return true
        return lastAlbumZoomUsedFor(entityId)
    }

    internal fun clearForTesting() {
        synchronized(gridBindingsLock) { gridBindings.clear() }
        activeGridBindingRef.set(null)
        lastAlbumZoomRef.set(null)
    }

    /**
     * Pure grid-item index resolution for `library.albums` supporting both Plugin `savedAlbums`
     * and Room Paging3 snapshots while accounting for full-span header slots (`subpage_large_title`
     * and, for local servers, `local_tech_filter_bar`).
     */
    internal fun resolveLibraryAlbumGridItemIndex(
        albumId: String,
        usePluginSavedAlbums: Boolean,
        pluginSavedAlbums: List<Album>,
        pagedAlbumSnapshot: List<Album?>?,
        isLocalServer: Boolean,
        isLocalTechFilterActive: Boolean,
    ): Int? {
        val normalizedId = albumId.trim()
        if (normalizedId.isEmpty()) return null
        if (usePluginSavedAlbums) {
            val idx = pluginSavedAlbums.indexOfFirst { it.id == normalizedId }
            return if (idx >= 0) PLUGIN_ALBUMS_HEADER_SLOTS + idx else null
        }
        if (isLocalServer && isLocalTechFilterActive) return null
        val snapshot = pagedAlbumSnapshot ?: return null
        val headerSlots = BASE_HEADER_SLOTS + if (isLocalServer) 1 else 0
        for (i in snapshot.indices) {
            if (snapshot[i]?.id == normalizedId) return headerSlots + i
        }
        return null
    }

    internal fun computeCenterScrollOffsetPx(viewportHeightPx: Float, topInsetPx: Float, bottomInsetPx: Float): Int {
        if (viewportHeightPx <= 0f) return 0
        val safeTop = topInsetPx.coerceAtLeast(0f)
        val safeBottom = (viewportHeightPx - bottomInsetPx.coerceAtLeast(0f)).coerceAtLeast(safeTop)
        return -((safeBottom - safeTop).coerceAtLeast(0f) * CENTER_OFFSET_FRACTION).roundToInt()
    }

    internal fun isInSafeViewport(bounds: Rect?, viewportHeightPx: Float, topInsetPx: Float, bottomInsetPx: Float): Boolean {
        if (bounds == null || bounds.isEmpty) return false
        if (viewportHeightPx <= 0f) return true
        val safeTop = topInsetPx.coerceAtLeast(0f)
        val safeBottom = (viewportHeightPx - bottomInsetPx.coerceAtLeast(0f)).coerceAtLeast(safeTop)
        if (safeBottom <= safeTop) return bounds.bottom > 0f && bounds.top < viewportHeightPx
        val cardHeight = bounds.bottom - bounds.top
        return if (cardHeight <= safeBottom - safeTop) {
            bounds.top >= safeTop && bounds.bottom <= safeBottom
        } else {
            (bounds.top + bounds.bottom) * 0.5f in safeTop..safeBottom
        }
    }

    suspend fun tryOpenAlbumViaZoomCard(
        registry: UiAutomationRegistry,
        scrollExecutor: AppUiAutomationScrollExecutor,
        bindings: AppShellAutomationBindings,
        params: Map<String, String>,
        resolvedAlbumId: String,
    ): Boolean {
        val container = registry.findScrollContainer("library.albums")
        val gridState = container?.gridState
        val scrollAnchor = container?.scrollAnchor
        val gridBinding = resolveGridIndexBinding(gridState)
        return tryOpenAlbumViaZoomCard(
            registry = registry,
            currentPage = resolveHostPage(bindings).currentPage,
            viewportHeightPx = bindings.viewportHeightPxProvider(),
            params = params,
            resolvedAlbumId = resolvedAlbumId,
            topInsetPx = bindings.topInsetPxProvider(),
            bottomInsetPx = bindings.bottomInsetPxProvider(),
            resolveGridIndex = { id -> gridBinding?.resolver?.resolveGridItemIndex(id) },
            isPagingLoadingMore = { gridBinding?.isLoadingMore?.invoke() == true },
            scrollToGridIndex = { targetGridIndex, centerOffsetPx ->
                if (gridState == null) {
                    false
                } else {
                    scrollAnchor?.beginExplicitPositioning(targetGridIndex, 0)
                    try {
                        gridState.scrollToItem(targetGridIndex, centerOffsetPx)
                    } finally {
                        scrollAnchor?.commitExplicitPositioning(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
                    }
                    true
                }
            },
            nudgeScrollByPx = { deltaPx ->
                if (gridState == null || !deltaPx.isFinite() || abs(deltaPx) < 1f) {
                    false
                } else {
                    scrollAnchor?.beginExplicitPositioning(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
                    try {
                        gridState.scrollBy(deltaPx)
                    } finally {
                        scrollAnchor?.commitExplicitPositioning(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset)
                    }
                    true
                }
            },
            scrollToLibraryAlbumItem = { lookupParams ->
                scrollExecutor.executeScrollToTarget(
                    bindings = bindings,
                    step = UiNavStepSpec(
                        step = 1, action = UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
                        from = "library.albums", to = TARGET_LIBRARY_ALBUMS_ITEM, targetId = TARGET_LIBRARY_ALBUMS_ITEM,
                        params = lookupParams + ("align" to UiAlignMode.CENTER.wireName),
                    ),
                )
                withFrameNanos { }
            },
            awaitFrame = { withFrameNanos { } },
            pagingDelay = { delay(PAGING_POLL_DELAY_MS) },
        )
    }

    internal suspend fun tryOpenAlbumViaZoomCard(
        registry: UiAutomationRegistry,
        currentPage: String,
        viewportHeightPx: Float,
        params: Map<String, String>,
        resolvedAlbumId: String,
        topInsetPx: Float = 0f,
        bottomInsetPx: Float = 0f,
        resolveGridIndex: (String) -> Int? = { null },
        isPagingLoadingMore: () -> Boolean = { false },
        scrollToGridIndex: suspend (targetGridIndex: Int, centerOffsetPx: Int) -> Boolean = { _, _ -> false },
        nudgeScrollByPx: suspend (Float) -> Boolean = { false },
        scrollToLibraryAlbumItem: suspend (Map<String, String>) -> Unit = {},
        awaitFrame: suspend () -> Unit = {},
        pagingDelay: suspend () -> Unit = {},
    ): Boolean {
        if (params["noZoom"]?.trim()?.equals("true", ignoreCase = true) == true) return false
        val lookupParams = (params - "index") + ("albumId" to resolvedAlbumId)
        return when (currentPage) {
            "library.albums" -> openFromLibraryAlbums(
                registry, lookupParams, resolvedAlbumId, viewportHeightPx, topInsetPx, bottomInsetPx,
                resolveGridIndex, isPagingLoadingMore, scrollToGridIndex, nudgeScrollByPx,
                scrollToLibraryAlbumItem, awaitFrame, pagingDelay,
            )
            "home" -> {
                val match = findClickableCard(registry, TARGET_HOME_SECTION_ITEM, lookupParams, viewportHeightPx, topInsetPx, bottomInsetPx, false)
                    ?: findClickableCard(registry, TARGET_HOME_HERO_CARD, lookupParams, viewportHeightPx, topInsetPx, bottomInsetPx, false)
                invokeClick(match)
            }
            else -> false
        }
    }

    private suspend fun openFromLibraryAlbums(
        registry: UiAutomationRegistry,
        lookupParams: Map<String, String>,
        resolvedAlbumId: String,
        viewportHeightPx: Float,
        topInsetPx: Float,
        bottomInsetPx: Float,
        resolveGridIndex: (String) -> Int?,
        isPagingLoadingMore: () -> Boolean,
        scrollToGridIndex: suspend (targetGridIndex: Int, centerOffsetPx: Int) -> Boolean,
        nudgeScrollByPx: suspend (Float) -> Boolean,
        scrollToLibraryAlbumItem: suspend (Map<String, String>) -> Unit,
        awaitFrame: suspend () -> Unit,
        pagingDelay: suspend () -> Unit,
    ): Boolean {
        val immediate = findClickableCard(
            registry, TARGET_LIBRARY_ALBUMS_ITEM, lookupParams, viewportHeightPx, topInsetPx, bottomInsetPx, true,
        )
        if (immediate != null) return invokeClick(immediate)

        val centerOffsetPx = computeCenterScrollOffsetPx(viewportHeightPx, topInsetPx, bottomInsetPx)
        val initialIndex = resolveGridIndex(resolvedAlbumId)
        if (initialIndex != null && initialIndex >= 0 && scrollToGridIndex(initialIndex, centerOffsetPx)) {
            awaitCardInSafeViewport(registry, lookupParams, viewportHeightPx, topInsetPx, bottomInsetPx, nudgeScrollByPx, awaitFrame)
                ?.let { return invokeClick(it) }
        }

        // Fallback: progressive scan with Paging3 append-load wait.
        scrollToLibraryAlbumItem(lookupParams)
        awaitCardInSafeViewport(registry, lookupParams, viewportHeightPx, topInsetPx, bottomInsetPx, nudgeScrollByPx, awaitFrame)
            ?.let { return invokeClick(it) }

        for (round in 0 until MAX_PAGING_FALLBACK_ROUNDS) {
            coroutineContext.ensureActive()
            val newlyResolved = resolveGridIndex(resolvedAlbumId)
            if (newlyResolved != null && newlyResolved >= 0) {
                if (scrollToGridIndex(newlyResolved, centerOffsetPx)) {
                    awaitCardInSafeViewport(registry, lookupParams, viewportHeightPx, topInsetPx, bottomInsetPx, nudgeScrollByPx, awaitFrame)
                        ?.let { return invokeClick(it) }
                }
                break
            }
            if (!isPagingLoadingMore()) break
            repeat(PAGING_WAIT_FRAMES_PER_ROUND) {
                coroutineContext.ensureActive()
                awaitFrame()
                if (resolveGridIndex(resolvedAlbumId) != null || !isPagingLoadingMore()) return@repeat
                pagingDelay()
            }
            val afterWaitIndex = resolveGridIndex(resolvedAlbumId)
            if (afterWaitIndex != null && afterWaitIndex >= 0) {
                scrollToGridIndex(afterWaitIndex, centerOffsetPx)
            } else {
                scrollToLibraryAlbumItem(lookupParams)
            }
            awaitCardInSafeViewport(registry, lookupParams, viewportHeightPx, topInsetPx, bottomInsetPx, nudgeScrollByPx, awaitFrame)
                ?.let { return invokeClick(it) }
        }

        val edgeVisible = findVisibleIntersectingCard(registry, lookupParams, viewportHeightPx, topInsetPx, bottomInsetPx)
        return invokeClick(edgeVisible)
    }

    private suspend fun awaitCardInSafeViewport(
        registry: UiAutomationRegistry,
        lookupParams: Map<String, String>,
        viewportHeightPx: Float,
        topInsetPx: Float,
        bottomInsetPx: Float,
        nudgeScrollByPx: suspend (Float) -> Boolean,
        awaitFrame: suspend () -> Unit,
    ): RegisteredUiTarget? {
        var nudged = false
        for (frame in 0 until MAX_MOUNT_WAIT_FRAMES) {
            coroutineContext.ensureActive()
            findClickableCard(
                registry, TARGET_LIBRARY_ALBUMS_ITEM, lookupParams, viewportHeightPx, topInsetPx, bottomInsetPx, true,
            )?.let { return it }

            val anyMounted = findClickableCard(
                registry, TARGET_LIBRARY_ALBUMS_ITEM, lookupParams, viewportHeightPx, topInsetPx, bottomInsetPx, false,
            )
            val bounds = anyMounted?.boundsPx?.takeUnless { it.isEmpty }
            if (bounds != null && !nudged && viewportHeightPx > 0f) {
                val safeTop = topInsetPx.coerceAtLeast(0f)
                val safeBottom = (viewportHeightPx - bottomInsetPx.coerceAtLeast(0f)).coerceAtLeast(safeTop)
                val deltaPx = (bounds.top + bounds.bottom) * 0.5f - (safeTop + safeBottom) * 0.5f
                if (nudgeScrollByPx(deltaPx)) nudged = true
            }
            if (frame + 1 < MAX_MOUNT_WAIT_FRAMES) awaitFrame()
        }
        return null
    }

    private fun invokeClick(target: RegisteredUiTarget?): Boolean {
        val click = target?.onClick ?: return false
        click.invoke()
        return true
    }

    private fun findClickableCard(
        registry: UiAutomationRegistry,
        targetId: String,
        lookupParams: Map<String, String>,
        viewportHeightPx: Float,
        topInsetPx: Float,
        bottomInsetPx: Float,
        requireSafeViewport: Boolean,
    ): RegisteredUiTarget? {
        val matches = AppUiAutomationDetailAndServerSupport
            .filterTargetsWithParams(registry.findTargetsById(targetId), lookupParams)
            .filter { it.onClick != null && it.enabled }
        if (matches.isEmpty()) return null
        val inSafe = matches.firstOrNull { isInSafeViewport(it.boundsPx, viewportHeightPx, topInsetPx, bottomInsetPx) }
        return if (requireSafeViewport) inSafe else (inSafe ?: matches.firstOrNull())
    }

    private fun findVisibleIntersectingCard(
        registry: UiAutomationRegistry,
        lookupParams: Map<String, String>,
        viewportHeightPx: Float,
        topInsetPx: Float,
        bottomInsetPx: Float,
    ): RegisteredUiTarget? {
        val matches = AppUiAutomationDetailAndServerSupport
            .filterTargetsWithParams(registry.findTargetsById(TARGET_LIBRARY_ALBUMS_ITEM), lookupParams)
            .filter { it.onClick != null && it.enabled }
        val safeTop = topInsetPx.coerceAtLeast(0f)
        val safeBottom = if (viewportHeightPx > 0f) (viewportHeightPx - bottomInsetPx.coerceAtLeast(0f)).coerceAtLeast(safeTop) else Float.MAX_VALUE
        return matches.firstOrNull { target ->
            val bounds = target.boundsPx?.takeUnless { it.isEmpty } ?: return@firstOrNull false
            viewportHeightPx <= 0f || (bounds.bottom > safeTop && bounds.top < safeBottom)
        }
    }
}
