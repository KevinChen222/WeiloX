package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.LibrarySubPage

/**
 * Identity-bearing browse navigation routes so detail back-stacks can be cleanly deduplicated and
 * restored without cyclic `Album -> Artist -> Album -> Artist` nesting.
 */
@Immutable
sealed interface BrowseRoute {
    data object TabRoot : BrowseRoute
    data class LibrarySub(val page: LibrarySubPage) : BrowseRoute
    data class DailyRecommendations(
        val serverId: ServerId,
        val folderKey: String,
    ) : BrowseRoute
    data class AlbumDetail(val serverId: ServerId, val albumId: String) : BrowseRoute
    data class ArtistDetail(
        val serverId: ServerId,
        val artistId: String,
        val artistName: String = "",
    ) : BrowseRoute

    data class PlaylistDetail(val serverId: ServerId, val playlistId: String) : BrowseRoute
    data class PodcastDetail(val serverId: ServerId, val podcastId: String) : BrowseRoute
}

@Immutable
data class NavStackEntry(
    val id: Long,
    val route: BrowseRoute,
)

@Immutable
data class BrowsePushOutcome(
    val changed: Boolean,
    val isForward: Boolean,
    val nextEntryId: Long,
)

@Immutable
data class BrowsePromotePushOutcome(
    val changed: Boolean,
    val isForward: Boolean,
    val nextEntryId: Long,
    val promotedOutgoingEntry: NavStackEntry?,
    val targetEntry: NavStackEntry?,
)

/**
 * Pure, unit-testable back-stack deduplication & anti-nesting rules:
 * 1. Exact duplicate on top -> no-op.
 * 2. Exact entity already earlier in stack (e.g. `Album A -> Artist X -> Album A`) -> unwinds
 *    cleanly back to the existing `Album A` entry (`isForward = false`) instead of nesting a cycle.
 * 3. Same detail route family earlier in stack (`Album A -> Artist X -> Album B`) -> evicts the
 *    older `Album A` entry before pushing `Album B` (`[TabRoot, Artist X, Album B]`), keeping
 *    detail depth strictly bounded so Back never replays endless ping-pong chains.
 */
object BrowseBackStackLogic {

    /** Drops an invalid recommendation page and anything opened from it. */
    internal fun discardDailyRecommendations(
        backStack: MutableList<NavStackEntry>,
        validScope: BrowseRoute.DailyRecommendations?,
    ): Boolean {
        val invalidIndex = backStack.indexOfFirst { entry ->
            val route = entry.route
            route is BrowseRoute.DailyRecommendations && route != validScope
        }
        if (invalidIndex < 0) return false
        backStack.subList(invalidIndex, backStack.size).clear()
        return true
    }

    private fun BrowseRoute.matchesEntity(other: BrowseRoute): Boolean = when {
        this is BrowseRoute.AlbumDetail && other is BrowseRoute.AlbumDetail ->
            this.serverId == other.serverId && this.albumId == other.albumId
        this is BrowseRoute.ArtistDetail && other is BrowseRoute.ArtistDetail ->
            this.serverId == other.serverId && this.artistId == other.artistId
        this is BrowseRoute.PlaylistDetail && other is BrowseRoute.PlaylistDetail ->
            this.serverId == other.serverId && this.playlistId == other.playlistId
        this is BrowseRoute.PodcastDetail && other is BrowseRoute.PodcastDetail ->
            this.serverId == other.serverId && this.podcastId == other.podcastId
        this is BrowseRoute.LibrarySub && other is BrowseRoute.LibrarySub &&
            this.page is LibrarySubPage.LOCAL_FOLDER && other.page is LibrarySubPage.LOCAL_FOLDER ->
            this.page.rootId == other.page.rootId && this.page.relativePath == other.page.relativePath
        else -> this == other
    }

    private fun BrowseRoute.isSameDetailFamily(other: BrowseRoute): Boolean =
        (this is BrowseRoute.AlbumDetail && other is BrowseRoute.AlbumDetail) ||
            (this is BrowseRoute.ArtistDetail && other is BrowseRoute.ArtistDetail) ||
            (this is BrowseRoute.PlaylistDetail && other is BrowseRoute.PlaylistDetail) ||
            (this is BrowseRoute.PodcastDetail && other is BrowseRoute.PodcastDetail)

    fun push(
        backStack: MutableList<NavStackEntry>,
        route: BrowseRoute,
        nextEntryId: Long,
    ): BrowsePushOutcome {
        val top = backStack.lastOrNull()?.route
        if (top != null && top.matchesEntity(route)) {
            return BrowsePushOutcome(changed = false, isForward = true, nextEntryId = nextEntryId)
        }

        // Exact entity cycle (e.g. Album A -> Artist X -> Album A): unwind cleanly back to Album A
        val existingExactIndex = backStack.indexOfFirst { it.route.matchesEntity(route) }
        if (existingExactIndex >= 0) {
            while (backStack.lastIndex > existingExactIndex) {
                backStack.removeAt(backStack.lastIndex)
            }
            return BrowsePushOutcome(changed = true, isForward = false, nextEntryId = nextEntryId)
        }

        // Prevent alternating Album -> Artist -> Album -> Artist nesting bloat by evicting any
        // older entry of the same detail route family before pushing the new target.
        backStack.removeAll { it.route.isSameDetailFamily(route) }
        backStack.add(NavStackEntry(id = nextEntryId, route = route))
        return BrowsePushOutcome(changed = true, isForward = true, nextEntryId = nextEntryId + 1L)
    }

    /**
     * Atomically promotes an overlay route (such as a zoomed [BrowseRoute.AlbumDetail]) onto
     * [backStack] as the parent of [targetRoute] and pushes [targetRoute] on top, preserving
     * anti-nesting guarantees and returning the exact [promotedOutgoingEntry] for zero-flash
     * parallax handoff.
     */
    fun pushPromotingParent(
        backStack: MutableList<NavStackEntry>,
        promotedRoute: BrowseRoute,
        targetRoute: BrowseRoute,
        nextEntryId: Long,
    ): BrowsePromotePushOutcome {
        val top = backStack.lastOrNull()?.route
        if (top != null && top.matchesEntity(targetRoute)) {
            return BrowsePromotePushOutcome(
                changed = false,
                isForward = true,
                nextEntryId = nextEntryId,
                promotedOutgoingEntry = null,
                targetEntry = backStack.lastOrNull(),
            )
        }
        if (promotedRoute.matchesEntity(targetRoute)) {
            val direct = push(backStack, targetRoute, nextEntryId)
            return BrowsePromotePushOutcome(
                changed = direct.changed,
                isForward = direct.isForward,
                nextEntryId = direct.nextEntryId,
                promotedOutgoingEntry = null,
                targetEntry = backStack.lastOrNull(),
            )
        }

        val promoteOutcome = push(backStack, promotedRoute, nextEntryId)
        val promotedEntry = backStack.lastOrNull()
        val targetOutcome = push(backStack, targetRoute, promoteOutcome.nextEntryId)
        return BrowsePromotePushOutcome(
            changed = targetOutcome.changed,
            isForward = targetOutcome.isForward,
            nextEntryId = targetOutcome.nextEntryId,
            promotedOutgoingEntry = if (targetOutcome.changed) promotedEntry else null,
            targetEntry = backStack.lastOrNull(),
        )
    }
}
