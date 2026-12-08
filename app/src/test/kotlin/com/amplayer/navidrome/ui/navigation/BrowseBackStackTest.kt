package com.amplayer.navidrome.ui.navigation

import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseBackStackTest {

    private val srv = ServerId("srv-1")

    @Test
    fun `recommendation route survives same scope but a folder change drops its descendants`() {
        val root = NavStackEntry(0L, BrowseRoute.TabRoot)
        val daily = BrowseRoute.DailyRecommendations(srv, "folder:a")
        val stack = mutableListOf(
            root,
            NavStackEntry(1L, daily),
            NavStackEntry(2L, BrowseRoute.AlbumDetail(srv, "album")),
        )

        assertFalse(BrowseBackStackLogic.discardDailyRecommendations(stack, daily))
        assertEquals(3, stack.size)
        assertTrue(BrowseBackStackLogic.discardDailyRecommendations(stack, daily.copy(folderKey = "folder:b")))
        assertEquals(listOf(root), stack)
        assertFalse(BrowseBackStackLogic.discardDailyRecommendations(stack, daily))
    }

    @Test
    fun `source switch and local manifest invalidation remove only the recommendation branch`() {
        val root = NavStackEntry(0L, BrowseRoute.TabRoot)
        val earlier = NavStackEntry(1L, BrowseRoute.ArtistDetail(srv, "artist"))
        val daily = BrowseRoute.DailyRecommendations(srv, "all")
        val stack = mutableListOf(root, earlier, NavStackEntry(2L, daily))
        assertTrue(BrowseBackStackLogic.discardDailyRecommendations(stack, daily.copy(serverId = ServerId("other"))))
        assertEquals(listOf(root, earlier), stack)

        stack.add(NavStackEntry(3L, BrowseRoute.DailyRecommendations(ServerId("local:source"), "local")))
        assertTrue(BrowseBackStackLogic.discardDailyRecommendations(stack, validScope = null))
        assertEquals(listOf(root, earlier), stack)
    }

    @Test
    fun `exact cycle Album A to Artist X to Album A unwinds cleanly without nesting`() {
        val stack = mutableListOf(NavStackEntry(0L, BrowseRoute.TabRoot))
        var nextId = 1L

        val r1 = BrowseBackStackLogic.push(stack, BrowseRoute.AlbumDetail(srv, "alb-A"), nextId)
        nextId = r1.nextEntryId
        assertTrue(r1.changed && r1.isForward)

        val r2 = BrowseBackStackLogic.push(stack, BrowseRoute.ArtistDetail(srv, "art-X", "Artist X"), nextId)
        nextId = r2.nextEntryId
        assertTrue(r2.changed && r2.isForward)
        assertEquals(3, stack.size)

        // Clicking Album A again unwinds back to [TabRoot, Album A]
        val r3 = BrowseBackStackLogic.push(stack, BrowseRoute.AlbumDetail(srv, "alb-A"), nextId)
        assertTrue(r3.changed)
        assertFalse(r3.isForward)
        assertEquals(listOf(BrowseRoute.TabRoot, BrowseRoute.AlbumDetail(srv, "alb-A")), stack.map { it.route })
    }

    @Test
    fun `alternating Album A to Artist X to Album B to Artist Y never accumulates cyclic nesting`() {
        val stack = mutableListOf(NavStackEntry(0L, BrowseRoute.TabRoot))
        var nextId = 1L

        nextId = BrowseBackStackLogic.push(stack, BrowseRoute.AlbumDetail(srv, "alb-A"), nextId).nextEntryId
        nextId = BrowseBackStackLogic.push(stack, BrowseRoute.ArtistDetail(srv, "art-X", "X"), nextId).nextEntryId
        nextId = BrowseBackStackLogic.push(stack, BrowseRoute.AlbumDetail(srv, "alb-B"), nextId).nextEntryId

        assertEquals(
            listOf(
                BrowseRoute.TabRoot,
                BrowseRoute.ArtistDetail(srv, "art-X", "X"),
                BrowseRoute.AlbumDetail(srv, "alb-B"),
            ),
            stack.map { it.route },
        )

        nextId = BrowseBackStackLogic.push(stack, BrowseRoute.ArtistDetail(srv, "art-Y", "Y"), nextId).nextEntryId
        assertEquals(
            listOf(
                BrowseRoute.TabRoot,
                BrowseRoute.AlbumDetail(srv, "alb-B"),
                BrowseRoute.ArtistDetail(srv, "art-Y", "Y"),
            ),
            stack.map { it.route },
        )
        assertTrue("Detail stack must stay strictly bounded <= 3 entries", stack.size <= 3)
    }

    @Test
    fun `pushPromotingParent promotes zoomed album beneath artist and respects anti-nesting bounds`() {
        // 1. From TabRoot: [TabRoot] -> [TabRoot, Album A, Artist X]
        val rootStack = mutableListOf(NavStackEntry(0L, BrowseRoute.TabRoot))
        val fromRoot = BrowseBackStackLogic.pushPromotingParent(
            backStack = rootStack,
            promotedRoute = BrowseRoute.AlbumDetail(srv, "alb-A"),
            targetRoute = BrowseRoute.ArtistDetail(srv, "art-X", "Artist X"),
            nextEntryId = 1L,
        )
        assertTrue(fromRoot.changed)
        assertTrue(fromRoot.isForward)
        assertEquals(BrowseRoute.AlbumDetail(srv, "alb-A"), fromRoot.promotedOutgoingEntry?.route)
        assertEquals(BrowseRoute.ArtistDetail(srv, "art-X", "Artist X"), fromRoot.targetEntry?.route)
        assertEquals(
            listOf(
                BrowseRoute.TabRoot,
                BrowseRoute.AlbumDetail(srv, "alb-A"),
                BrowseRoute.ArtistDetail(srv, "art-X", "Artist X"),
            ),
            rootStack.map { it.route },
        )

        // 2. From Artist A -> zoomed Album B -> collaborating Artist C evicts older Artist A cleanly
        val artistStack = mutableListOf(
            NavStackEntry(0L, BrowseRoute.TabRoot),
            NavStackEntry(1L, BrowseRoute.ArtistDetail(srv, "art-A", "Artist A")),
        )
        val crossArtist = BrowseBackStackLogic.pushPromotingParent(
            backStack = artistStack,
            promotedRoute = BrowseRoute.AlbumDetail(srv, "alb-B"),
            targetRoute = BrowseRoute.ArtistDetail(srv, "art-C", "Artist C"),
            nextEntryId = 2L,
        )
        assertTrue(crossArtist.changed && crossArtist.isForward)
        assertEquals(BrowseRoute.AlbumDetail(srv, "alb-B"), crossArtist.promotedOutgoingEntry?.route)
        assertEquals(
            listOf(
                BrowseRoute.TabRoot,
                BrowseRoute.AlbumDetail(srv, "alb-B"),
                BrowseRoute.ArtistDetail(srv, "art-C", "Artist C"),
            ),
            artistStack.map { it.route },
        )

        // 3. No-op when top already equals target
        val alreadyOnTarget = BrowseBackStackLogic.pushPromotingParent(
            backStack = artistStack,
            promotedRoute = BrowseRoute.AlbumDetail(srv, "alb-B"),
            targetRoute = BrowseRoute.ArtistDetail(srv, "art-C", "Artist C"),
            nextEntryId = crossArtist.nextEntryId,
        )
        assertFalse(alreadyOnTarget.changed)
    }
}
