package com.amplayer.navidrome.ui.navigation

import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseBackStackTest {

    private val srv = ServerId("srv-1")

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
}
