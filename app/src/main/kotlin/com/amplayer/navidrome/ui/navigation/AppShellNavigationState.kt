package com.amplayer.navidrome.ui.navigation

import android.os.SystemClock
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.debug.DebugEventRecorder
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

enum class TabTapAction {
    EXPAND_MINIMIZED_DOCK,
    SWITCH_TAB,
    POP_TO_TAB_ROOT,
    RESELECT_TAB_ROOT,
    NO_OP,
}

enum class RootTabReselectOutcome {
    SCROLL_TO_TOP,
    REFRESH_HOME,
    NO_OP,
}

internal fun resolveTabTapAction(
    targetTab: AmTabDestination,
    currentTab: AmTabDestination,
    isDockVisuallyMinimized: Boolean,
    wasJustExpandedFromMinimized: Boolean,
    canPopBrowseRoute: Boolean,
    hasActiveZoomOverlay: Boolean,
): TabTapAction = when {
    targetTab != currentTab -> TabTapAction.SWITCH_TAB
    isDockVisuallyMinimized || wasJustExpandedFromMinimized -> TabTapAction.EXPAND_MINIMIZED_DOCK
    canPopBrowseRoute || hasActiveZoomOverlay -> TabTapAction.POP_TO_TAB_ROOT
    targetTab.isPrimaryTab -> TabTapAction.RESELECT_TAB_ROOT
    else -> TabTapAction.NO_OP
}

internal fun isScrollPositionAtTop(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    topEpsilonPx: Int = AppShellNavigationState.DEFAULT_SCROLL_TOP_EPSILON_PX,
): Boolean = firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset <= topEpsilonPx.coerceAtLeast(0)

internal fun resolveRootTabReselectOutcome(
    tab: AmTabDestination,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    isScrollToTopInProgress: Boolean,
    isHomeRefreshing: Boolean,
    isRefreshOnCooldown: Boolean = false,
    topEpsilonPx: Int = AppShellNavigationState.DEFAULT_SCROLL_TOP_EPSILON_PX,
): RootTabReselectOutcome {
    if (!tab.isPrimaryTab) {
        return RootTabReselectOutcome.NO_OP
    }
    if (isScrollToTopInProgress) {
        return RootTabReselectOutcome.NO_OP
    }
    if (!isScrollPositionAtTop(firstVisibleItemIndex, firstVisibleItemScrollOffset, topEpsilonPx)) {
        return RootTabReselectOutcome.SCROLL_TO_TOP
    }
    return if (tab == AmTabDestination.LISTEN_NOW && !isHomeRefreshing && !isRefreshOnCooldown) {
        RootTabReselectOutcome.REFRESH_HOME
    } else {
        RootTabReselectOutcome.NO_OP
    }
}

enum class AppShellModalOverlay {
    NONE,
    SETTINGS,
    SERVERS,
    DOWNLOADS,
    LICENSES,
}

/**
 * Paired outgoing parent override created when promoting a zoomed overlay route (e.g. AlbumDetail)
 * directly underneath an incoming pushed route (e.g. ArtistDetail) so the parallax transition
 * animates directly over the promoted route instead of flashing back to the previous page.
 */
@Immutable
data class PendingOutgoingRouteOverride(
    val targetEntryId: Long,
    val promotedOutgoingEntry: NavStackEntry,
)

/**
 * Snapshot-backed geometry & anchor flags shared between the Bottom Dock MiniPlayer and
 * Full-Screen Now Playing sheet. Held outside the root composition read scope so layout
 * measurement updates only recompose [com.amplayer.navidrome.ui.AppShellPlayerOverlayHost].
 */
@Stable
class PlayerMorphAnchorState {
    var miniArtworkBounds by mutableStateOf<Rect?>(null)
    var miniContainerBounds by mutableStateOf<Rect?>(null)
    var isMiniPlayerCompact by mutableStateOf(false)
    var heroArtworkBounds by mutableStateOf<Rect?>(null)
    var heroArtworkCoverKey: String? = null
    var compactArtworkBounds by mutableStateOf<Rect?>(null)
    var isNowPlayingSubViewActive by mutableStateOf(false)
    var isNowPlayingCompactArtworkActive by mutableStateOf(false)
    var openQueueRequestEpoch by mutableIntStateOf(0)
}

/**
 * Dedicated navigation, modal overlay, and dock-minimization state holder extracted from
 * `AppleMusicAppShell` so tab switches, back-stack pushes/pops, modal transitions, and
 * scroll-driven dock minimization only recompose the specific child hosts reading those fields.
 */
@Stable
class AppShellNavigationState(
    initialSelectedTab: AmTabDestination = AmTabDestination.LISTEN_NOW,
    initialClearSearchQueryOnNextOpen: Boolean = false,
    initialModalOverlay: AppShellModalOverlay = AppShellModalOverlay.NONE,
    initialDownloadsReturnTarget: AppShellModalOverlay = AppShellModalOverlay.NONE,
    initialServersReturnTarget: AppShellModalOverlay = AppShellModalOverlay.SETTINGS,
    initialDockMinimized: Boolean = false,
    initialLastPrimaryTab: AmTabDestination = if (initialSelectedTab == AmTabDestination.SEARCH) {
        AmTabDestination.LISTEN_NOW
    } else {
        initialSelectedTab
    },
    initialSearchActive: Boolean = false,
    private val uptimeMsProvider: () -> Long = SystemClock::uptimeMillis,
    private val eventLogger: (tag: String, message: String) -> Unit = { tag, msg ->
        DebugEventRecorder.log(tag, msg)
    },
) {
    var selectedTab by mutableStateOf(initialSelectedTab)
        private set

    var lastPrimaryTab by mutableStateOf(
        if (initialLastPrimaryTab == AmTabDestination.SEARCH) AmTabDestination.LISTEN_NOW else initialLastPrimaryTab,
    )
        private set

    var isSearchActive by mutableStateOf(initialSearchActive && initialSelectedTab == AmTabDestination.SEARCH)
        private set

    var searchAutoFocusToken by mutableIntStateOf(0)
        private set

    var searchCommitToken by mutableIntStateOf(0)
        private set

    var clearSearchQueryOnNextOpen by mutableStateOf(initialClearSearchQueryOnNextOpen)
        private set

    var modalOverlay by mutableStateOf(initialModalOverlay)
        private set

    var downloadsReturnTarget by mutableStateOf(initialDownloadsReturnTarget)
        private set

    var serversReturnTarget by mutableStateOf(initialServersReturnTarget)
        private set

    var modalNavForward by mutableStateOf(true)
        private set

    var renderedModalOverlay by mutableStateOf(AppShellModalOverlay.NONE)
        internal set

    var isDockMinimized by mutableStateOf(initialDockMinimized)
        private set

    val backStack: SnapshotStateList<NavStackEntry> = mutableStateListOf(
        NavStackEntry(0L, BrowseRoute.TabRoot),
    )

    private var nextNavEntryId by mutableLongStateOf(1L)
    private var lastPushUptimeMs by mutableLongStateOf(0L)
    private var lastExpandFromMinimizedUptimeMs: Long = Long.MIN_VALUE

    private val _tabReselectEvents = MutableSharedFlow<AmTabDestination>(
        replay = 0,
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val tabReselectEvents: SharedFlow<AmTabDestination> = _tabReselectEvents.asSharedFlow()

    var lastNavForward by mutableStateOf(true)
        private set

    var lastNavWasRootSwitch by mutableStateOf(true)
        private set

    var pendingOutgoingOverride by mutableStateOf<PendingOutgoingRouteOverride?>(null)
        private set

    val currentEntry: NavStackEntry
        get() = backStack.lastOrNull() ?: NavStackEntry(0L, BrowseRoute.TabRoot)

    val currentRoute: BrowseRoute
        get() = currentEntry.route

    val canPopBrowseRoute: Boolean
        get() = backStack.size > 1

    val isModalOpen: Boolean
        get() = modalOverlay != AppShellModalOverlay.NONE

    fun updateDockMinimized(minimized: Boolean) {
        if (minimized) {
            lastExpandFromMinimizedUptimeMs = Long.MIN_VALUE
        }
        if (isDockMinimized != minimized) {
            isDockMinimized = minimized
        }
    }

    fun expandDockFromMinimized() {
        if (isDockMinimized) {
            lastExpandFromMinimizedUptimeMs = uptimeMsProvider()
            isDockMinimized = false
        }
    }

    fun handleTabTap(
        tab: AmTabDestination,
        isDockVisuallyMinimized: Boolean,
        hasActiveZoomOverlay: Boolean = false,
        onClearSearchQuery: () -> Unit = {},
        onSyncRoute: (BrowseRoute) -> Unit = {},
    ): TabTapAction {
        val nowMs = uptimeMsProvider()
        val wasJustExpanded = lastExpandFromMinimizedUptimeMs != Long.MIN_VALUE &&
            (nowMs - lastExpandFromMinimizedUptimeMs) in 0L..EXPAND_TAP_COALESCE_WINDOW_MS
        val action = resolveTabTapAction(
            targetTab = tab,
            currentTab = selectedTab,
            isDockVisuallyMinimized = isDockVisuallyMinimized,
            wasJustExpandedFromMinimized = wasJustExpanded,
            canPopBrowseRoute = canPopBrowseRoute,
            hasActiveZoomOverlay = hasActiveZoomOverlay,
        )
        when (action) {
            TabTapAction.EXPAND_MINIMIZED_DOCK -> {
                if (isDockMinimized) {
                    lastExpandFromMinimizedUptimeMs = nowMs
                    isDockMinimized = false
                }
                eventLogger("TAB", "ExpandMinimizedDock (${tab.name})")
            }

            TabTapAction.SWITCH_TAB -> {
                lastExpandFromMinimizedUptimeMs = Long.MIN_VALUE
                selectTab(tab = tab, onClearSearchQuery = onClearSearchQuery)
            }

            TabTapAction.POP_TO_TAB_ROOT -> {
                lastExpandFromMinimizedUptimeMs = Long.MIN_VALUE
                isDockMinimized = false
                if (canPopBrowseRoute) {
                    pendingOutgoingOverride = null
                    lastNavForward = false
                    lastNavWasRootSwitch = false
                    resetBackStackToRoot()
                    onSyncRoute(BrowseRoute.TabRoot)
                    eventLogger("TAB", "PopToRoot -> ${tab.name}")
                } else {
                    eventLogger("TAB", "DismissZoomOverlay -> ${tab.name}")
                }
            }

            TabTapAction.RESELECT_TAB_ROOT -> {
                isDockMinimized = false
                eventLogger("TAB", "ReselectRoot -> ${tab.name}")
                _tabReselectEvents.tryEmit(tab)
            }

            TabTapAction.NO_OP -> {
                isDockMinimized = false
            }
        }
        return action
    }

    fun onSearchQueryEdited() {
        clearSearchQueryOnNextOpen = false
    }

    fun markClearSearchOnNextOpen() {
        clearSearchQueryOnNextOpen = true
    }

    fun selectTab(
        tab: AmTabDestination,
        onClearSearchQuery: () -> Unit,
    ) {
        eventLogger("TAB", "Select -> ${tab.name}")
        if (tab == AmTabDestination.SEARCH) {
            if (selectedTab != AmTabDestination.SEARCH) {
                lastPrimaryTab = selectedTab
            }
            if (clearSearchQueryOnNextOpen) {
                clearSearchQueryOnNextOpen = false
                onClearSearchQuery()
            }
            // Entering Search tab opens the Search Browse landing view first (matching reference
            // video) without auto-popping the soft keyboard until the user taps the Search Bar.
            isSearchActive = false
        } else {
            lastPrimaryTab = tab
            isSearchActive = false
        }
        selectedTab = tab
        isDockMinimized = false
        lastNavWasRootSwitch = true
        resetBackStackToRoot()
    }

    fun activateSearchInput() {
        if (selectedTab != AmTabDestination.SEARCH) {
            lastPrimaryTab = selectedTab
            selectedTab = AmTabDestination.SEARCH
            lastNavWasRootSwitch = true
            resetBackStackToRoot()
        }
        isDockMinimized = false
        isSearchActive = true
        searchAutoFocusToken += 1
    }

    fun exitSearchInput(onClearSearchQuery: () -> Unit) {
        isSearchActive = false
        clearSearchQueryOnNextOpen = false
        onClearSearchQuery()
    }

    fun exitSearchToPreviousTab() {
        selectTab(lastPrimaryTab) {}
    }

    /**
     * Keeps [selectedTab] and [lastPrimaryTab] aligned with the currently configured [primaryTabs]
     * so unpinning an active custom bottom-bar tab falls back cleanly to [AmTabDestination.LISTEN_NOW].
     */
    fun ensureValidSelectedTab(primaryTabs: List<AmTabDestination>) {
        val fallback = primaryTabs.firstOrNull { it.isPrimaryTab } ?: AmTabDestination.LISTEN_NOW
        if (lastPrimaryTab !in primaryTabs) {
            lastPrimaryTab = fallback
        }
        if (selectedTab != AmTabDestination.SEARCH && selectedTab !in primaryTabs) {
            selectedTab = fallback
            isSearchActive = false
            isDockMinimized = false
            lastNavWasRootSwitch = true
            resetBackStackToRoot()
        }
    }

    fun commitDockSearch() {
        searchCommitToken += 1
    }

    fun openSearchFromShortcut(onClearSearchQuery: () -> Unit) {
        if (selectedTab != AmTabDestination.SEARCH) {
            lastPrimaryTab = selectedTab
        }
        if (clearSearchQueryOnNextOpen) {
            clearSearchQueryOnNextOpen = false
            onClearSearchQuery()
        }
        selectedTab = AmTabDestination.SEARCH
        isDockMinimized = false
        isSearchActive = true
        searchAutoFocusToken += 1
        resetBackStackToRoot()
    }

    fun pushRoute(
        route: BrowseRoute,
        onSyncRoute: (BrowseRoute) -> Unit = {},
    ): Boolean {
        val nowMs = uptimeMsProvider()
        val topRoute = backStack.lastOrNull()?.route
        val isAccidentalDoublePush = topRoute == route && (nowMs - lastPushUptimeMs) < DOUBLE_PUSH_DEBOUNCE_MS
        if (isAccidentalDoublePush) return false

        val outcome = BrowseBackStackLogic.push(
            backStack = backStack,
            route = route,
            nextEntryId = nextNavEntryId,
        )
        if (!outcome.changed) return false

        pendingOutgoingOverride = null
        nextNavEntryId = outcome.nextEntryId
        lastNavForward = outcome.isForward
        lastNavWasRootSwitch = false
        lastPushUptimeMs = nowMs
        if (!outcome.isForward) {
            backStack.lastOrNull()?.route?.let(onSyncRoute)
        }
        eventLogger("NAV", "Push -> $route (forward=${outcome.isForward}, depth=${backStack.size})")
        return true
    }

    /**
     * Atomically promotes [promotedRoute] (e.g. a zoomed `AlbumDetail`) onto [backStack] right
     * beneath [targetRoute] (e.g. `ArtistDetail`) and records [pendingOutgoingOverride] so
     * [IosParallaxNavHost] transitions directly over [promotedRoute] with zero flash back to the
     * prior browse page, and pressing Back from [targetRoute] returns cleanly to [promotedRoute].
     */
    fun pushRoutePromotingParent(
        promotedRoute: BrowseRoute,
        targetRoute: BrowseRoute,
        onSyncRoute: (BrowseRoute) -> Unit = {},
    ): BrowsePromotePushOutcome? {
        val nowMs = uptimeMsProvider()
        val topRoute = backStack.lastOrNull()?.route
        val isAccidentalDoublePush = topRoute == targetRoute && (nowMs - lastPushUptimeMs) < DOUBLE_PUSH_DEBOUNCE_MS
        if (isAccidentalDoublePush) return null

        val outcome = BrowseBackStackLogic.pushPromotingParent(
            backStack = backStack,
            promotedRoute = promotedRoute,
            targetRoute = targetRoute,
            nextEntryId = nextNavEntryId,
        )
        if (!outcome.changed) return null

        nextNavEntryId = outcome.nextEntryId
        lastNavForward = outcome.isForward
        lastNavWasRootSwitch = false
        lastPushUptimeMs = nowMs
        val targetEntry = outcome.targetEntry
        val promotedEntry = outcome.promotedOutgoingEntry
        pendingOutgoingOverride = if (targetEntry != null && promotedEntry != null) {
            PendingOutgoingRouteOverride(
                targetEntryId = targetEntry.id,
                promotedOutgoingEntry = promotedEntry,
            )
        } else {
            null
        }
        if (!outcome.isForward) {
            backStack.lastOrNull()?.route?.let(onSyncRoute)
        }
        eventLogger(
            "NAV",
            "Promote+Push -> $promotedRoute -> $targetRoute (forward=${outcome.isForward}, depth=${backStack.size})",
        )
        return outcome
    }

    fun clearPendingOutgoingOverride(targetEntryId: Long? = null) {
        val current = pendingOutgoingOverride ?: return
        if (targetEntryId == null || current.targetEntryId == targetEntryId) {
            pendingOutgoingOverride = null
        }
    }

    fun popRoute(onSyncRoute: (BrowseRoute) -> Unit = {}): Boolean {
        if (backStack.size <= 1) return false
        pendingOutgoingOverride = null
        lastNavForward = false
        lastNavWasRootSwitch = false
        val popped = backStack.removeAt(backStack.lastIndex)
        backStack.lastOrNull()?.route?.let(onSyncRoute)
        eventLogger("NAV", "Pop <- ${popped.route} (depth=${backStack.size})")
        return true
    }

    internal fun discardDailyRecommendations(
        validScope: BrowseRoute.DailyRecommendations?,
        onSyncRoute: (BrowseRoute) -> Unit,
    ): Boolean {
        if (!BrowseBackStackLogic.discardDailyRecommendations(backStack, validScope)) return false
        pendingOutgoingOverride = null
        lastNavForward = false
        lastNavWasRootSwitch = true
        onSyncRoute(currentRoute)
        return true
    }

    fun openModal(
        target: AppShellModalOverlay,
        forward: Boolean,
        onRefreshStorageStats: () -> Unit = {},
    ) {
        if (target == AppShellModalOverlay.SETTINGS || target == AppShellModalOverlay.DOWNLOADS) {
            onRefreshStorageStats()
        }
        modalNavForward = forward
        modalOverlay = target
    }

    fun openDownloadsFrom(
        returnTarget: AppShellModalOverlay,
        onRefreshStorageStats: () -> Unit = {},
    ) {
        downloadsReturnTarget = returnTarget
        openModal(
            target = AppShellModalOverlay.DOWNLOADS,
            forward = true,
            onRefreshStorageStats = onRefreshStorageStats,
        )
    }

    fun openServersFrom(returnTarget: AppShellModalOverlay) {
        serversReturnTarget = returnTarget
        openModal(
            target = AppShellModalOverlay.SERVERS,
            forward = true,
        )
    }

    fun closeModal() {
        openModal(AppShellModalOverlay.NONE, forward = false)
    }

    fun resetForServerSwitch(
        nextServerId: ServerId?,
        onCollapseSheet: () -> Unit,
    ) {
        isDockMinimized = false
        isSearchActive = false
        onCollapseSheet()
        resetBackStackToRoot()
        if (nextServerId == null && modalOverlay != AppShellModalOverlay.LICENSES) {
            modalOverlay = AppShellModalOverlay.NONE
        }
    }

    private fun resetBackStackToRoot() {
        pendingOutgoingOverride = null
        if (backStack.size == 1 && backStack[0].id == 0L && backStack[0].route == BrowseRoute.TabRoot) {
            return
        }
        backStack.clear()
        backStack.add(NavStackEntry(0L, BrowseRoute.TabRoot))
    }

    companion object {
        const val DOUBLE_PUSH_DEBOUNCE_MS: Long = 280L
        const val EXPAND_TAP_COALESCE_WINDOW_MS: Long = 32L
        const val DEFAULT_SCROLL_TOP_EPSILON_PX: Int = 4
        const val HOME_RESELECT_REFRESH_COOLDOWN_MS: Long = 450L

        val Saver: Saver<AppShellNavigationState, Any> = listSaver(
            save = { state ->
                listOf(
                    state.selectedTab.name,
                    state.clearSearchQueryOnNextOpen,
                    state.modalOverlay.name,
                    state.downloadsReturnTarget.name,
                    state.isDockMinimized,
                    state.serversReturnTarget.name,
                    state.lastPrimaryTab.name,
                    state.isSearchActive,
                )
            },
            restore = { saved ->
                val restoredTab = runCatching {
                    AmTabDestination.valueOf(saved.getOrNull(0) as String)
                }.getOrDefault(AmTabDestination.LISTEN_NOW)
                val restoredLastPrimary = runCatching {
                    AmTabDestination.valueOf(saved.getOrNull(6) as String)
                }.getOrDefault(
                    if (restoredTab == AmTabDestination.SEARCH) AmTabDestination.LISTEN_NOW else restoredTab,
                )
                AppShellNavigationState(
                    initialSelectedTab = restoredTab,
                    initialClearSearchQueryOnNextOpen = saved.getOrNull(1) as? Boolean ?: false,
                    initialModalOverlay = runCatching {
                        AppShellModalOverlay.valueOf(saved.getOrNull(2) as String)
                    }.getOrDefault(AppShellModalOverlay.NONE),
                    initialDownloadsReturnTarget = runCatching {
                        AppShellModalOverlay.valueOf(saved.getOrNull(3) as String)
                    }.getOrDefault(AppShellModalOverlay.NONE),
                    initialServersReturnTarget = runCatching {
                        AppShellModalOverlay.valueOf(saved.getOrNull(5) as String)
                    }.getOrDefault(AppShellModalOverlay.SETTINGS),
                    initialDockMinimized = saved.getOrNull(4) as? Boolean ?: false,
                    initialLastPrimaryTab = restoredLastPrimary,
                    initialSearchActive = saved.getOrNull(7) as? Boolean ?: false,
                )
            },
        )
    }
}

@Composable
fun rememberAppShellNavigationState(): AppShellNavigationState = rememberSaveable(
    saver = AppShellNavigationState.Saver,
) {
    AppShellNavigationState()
}

@Composable
fun rememberPlayerMorphAnchorState(): PlayerMorphAnchorState = remember {
    PlayerMorphAnchorState()
}

/**
 * Bounded per-entry scroll & sort state store for pushed detail routes (e.g. [BrowseRoute.ArtistDetail])
 * hoisted above `IosParallaxNavHost` so pushing an album or other route and returning ALWAYS resumes
 * at the exact prior scroll offset without leaking state after entries are popped off [AppShellNavigationState.backStack].
 */
@Stable
class BrowseDetailScrollStates(
    private val maxEntries: Int = MAX_ENTRIES,
) {
    private val listStates = LinkedHashMap<Long, LazyListState>(maxEntries, 0.75f, true)
    private val artistSortOrders = LinkedHashMap<Long, ArtistAlbumSortOrder>(maxEntries, 0.75f, true)

    fun listStateFor(entryId: Long): LazyListState =
        listStates.getOrPut(entryId) { LazyListState() }.also { trimOverflow(keepKey = entryId) }

    fun artistSortOrderFor(
        entryId: Long,
        defaultOrder: ArtistAlbumSortOrder = ArtistAlbumSortOrder.Default,
    ): ArtistAlbumSortOrder = artistSortOrders[entryId] ?: defaultOrder

    fun updateArtistSortOrder(entryId: Long, order: ArtistAlbumSortOrder) {
        artistSortOrders[entryId] = order
        trimOverflow(keepKey = entryId)
    }

    fun remove(entryId: Long) {
        listStates.remove(entryId)
        artistSortOrders.remove(entryId)
    }

    /**
     * Keeps only entries still live on the navigation back-stack (plus an optional [protectedEntryId]
     * that is currently sliding out during a transition), preventing unbounded growth over long sessions.
     */
    fun retainEntries(
        activeEntryIds: Set<Long>,
        protectedEntryId: Long? = null,
    ) {
        val listIter = listStates.entries.iterator()
        while (listIter.hasNext()) {
            val id = listIter.next().key
            if (id !in activeEntryIds && id != protectedEntryId) {
                listIter.remove()
            }
        }
        val sortIter = artistSortOrders.entries.iterator()
        while (sortIter.hasNext()) {
            val id = sortIter.next().key
            if (id !in activeEntryIds && id != protectedEntryId) {
                sortIter.remove()
            }
        }
    }

    fun clear() {
        listStates.clear()
        artistSortOrders.clear()
    }

    internal val trackedListStateCount: Int
        get() = listStates.size

    internal val trackedSortOrderCount: Int
        get() = artistSortOrders.size

    private fun trimOverflow(keepKey: Long) {
        while (listStates.size > maxEntries) {
            val eldest = listStates.keys.firstOrNull { it != keepKey } ?: break
            listStates.remove(eldest)
        }
        while (artistSortOrders.size > maxEntries) {
            val eldest = artistSortOrders.keys.firstOrNull { it != keepKey } ?: break
            artistSortOrders.remove(eldest)
        }
    }

    companion object {
        const val MAX_ENTRIES: Int = 16
    }
}

@Composable
fun rememberBrowseDetailScrollStates(): BrowseDetailScrollStates = remember {
    BrowseDetailScrollStates()
}
