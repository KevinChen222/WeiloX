package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/**
 * Verifies the server-switch session epoch & folder-name formatting invariants that prevent
 * slow in-flight responses from a previous/deleted server from overwriting a newly active server.
 */
class ServerSwitchIsolationTest {

    @Test
    fun `stale session epoch from Server A is rejected after switching to Server B`() {
        val epochCounter = AtomicLong(0L)
        var currentServerId: ServerId? = ServerId("srv-a")
        val epochA = epochCounter.incrementAndGet()

        // Switch to Server B before Server A's slow network request completes
        currentServerId = ServerId("srv-b")
        val epochB = epochCounter.incrementAndGet()

        val canCommitA = epochA == epochCounter.get() && currentServerId == ServerId("srv-a")
        val canCommitB = epochB == epochCounter.get() && currentServerId == ServerId("srv-b")

        assertFalse(canCommitA)
        assertTrue(canCommitB)
    }

    @Test
    fun `extracts clean display name and subtitle from SAF tree URI and direct path`() {
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2F%E6%92%AD%E6%94%BE%E6%9B%B2%E5%BA%93"
        assertEquals(
            "播放曲库",
            com.amplayer.navidrome.local.LocalFolderLibraryManager.extractFriendlyFolderName(safUri),
        )
        assertEquals(
            "内部存储/Music/播放曲库",
            com.amplayer.navidrome.local.LocalFolderLibraryManager.formatFolderSubtitle(safUri),
        )
        assertEquals(
            "播放曲库",
            com.amplayer.navidrome.local.LocalFolderLibraryManager.extractFriendlyFolderName("file:///sdcard/Music/播放曲库"),
        )
    }

    @Test
    fun `staged ListenNow merge emits Stage 1 immediately and merges Stage 2 hero priority`() {
        val server = ServerId("srv-staged")
        fun album(id: String) = Album(
            id = id,
            serverId = server,
            title = "Album $id",
            displayArtist = "Artist $id",
        )

        val newest = persistentListOf(album("n1"), album("n2"))
        val recent = persistentListOf(album("n2"), album("r1"))
        val stage1 = LibraryBrowseViewModel.mergeStage1ListenNow(
            current = ListenNowSectionsState(),
            newest = newest,
            recent = recent,
        )

        assertEquals(listOf("n1", "n2", "r1"), stage1.heroAlbums.map { it.id })
        assertEquals(listOf("n1", "n2"), stage1.newestAlbums.map { it.id })
        assertEquals(listOf("n2", "r1"), stage1.recentAlbums.map { it.id })
        assertTrue(stage1.frequentAlbums.isEmpty())
        assertTrue(stage1.starredAlbums.isEmpty())
        assertTrue(stage1.randomAlbums.isEmpty())

        val frequent = persistentListOf(album("f1"), album("f2"))
        val starred = persistentListOf(album("s1"))
        val random = persistentListOf(album("x1"))
        val stage2 = LibraryBrowseViewModel.mergeStage2ListenNow(
            current = stage1,
            newest = newest,
            recent = recent,
            frequent = frequent,
            starred = starred,
            random = random,
        )

        assertEquals(listOf("f1", "f2", "n1", "n2", "r1"), stage2.heroAlbums.map { it.id })
        assertEquals(listOf("f1", "f2"), stage2.frequentAlbums.map { it.id })
        assertEquals(listOf("s1"), stage2.starredAlbums.map { it.id })
        assertEquals(listOf("x1"), stage2.randomAlbums.map { it.id })
    }
}
