package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginRecentlyPlayedStateHelperTest {

    private val serverId = ServerId.forPlugin("helper_test_src")
    private val clockMs = AtomicLong(10_000L)

    private fun albumItem(id: String): HomeShelfItem.Album = HomeShelfItem.Album(
        Album(id = id, serverId = serverId, title = "Album $id", displayArtist = "Artist"),
    )

    private fun resumeEntry(id: String, pos: Long) = EpisodeResumeProgress(
        episodeId = id,
        podcastId = "pod_1",
        positionMs = pos,
        durationMs = 120_000L,
        updatedAtMs = clockMs.get(),
    )

    @Test
    fun `identity enrichment from nickname-only to concrete accountId preserves in-memory recent items and episode resume without flashing empty`() {
        val helper = PluginRecentlyPlayedStateHelper(clockMs::get)
        val nickOnly = PluginRecentlyPlayedStateHelper.fromAuthState(
            PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = null, nickname = "Alice")),
        )
        val enriched = PluginRecentlyPlayedStateHelper.fromAuthState(
            PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "uid_42", nickname = "Alice")),
        )
        val state = PluginLibraryState(
            serverId = serverId,
            isLoggedIn = true,
            recentlyPlayedItems = persistentListOf(albumItem("alb_1")),
            episodeResumeMap = persistentMapOf("ep_1" to resumeEntry("ep_1", 30_000L)),
        )

        val decision = helper.resolveAuthTransition(
            serverId = serverId,
            isSameServer = true,
            previousIdentity = nickOnly,
            nextIdentity = enriched,
            currentState = state,
        )

        assertEquals(listOf("album:alb_1"), decision.preservedRecentItems.map { it.stableKey })
        assertEquals(30_000L, decision.preservedEpisodeResumeMap["ep_1"]?.positionMs)
        assertTrue(decision.isIdentityEnrichmentCarryOver)
        assertFalse(decision.isAnonToAuthCarryOver)
    }

    @Test
    fun `switching between two distinct concrete accountIds with identical nickname strictly clears in-memory history`() {
        val helper = PluginRecentlyPlayedStateHelper(clockMs::get)
        val accountA = PluginRecentlyPlayedStateHelper.fromAuthState(
            PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "uid_a", nickname = "Alice")),
        )
        val accountB = PluginRecentlyPlayedStateHelper.fromAuthState(
            PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "uid_b", nickname = "Alice")),
        )
        val state = PluginLibraryState(
            serverId = serverId,
            isLoggedIn = true,
            recentlyPlayedItems = persistentListOf(albumItem("alb_a")),
            episodeResumeMap = persistentMapOf("ep_a" to resumeEntry("ep_a", 50_000L)),
        )

        val decision = helper.resolveAuthTransition(
            serverId = serverId,
            isSameServer = true,
            previousIdentity = accountA,
            nextIdentity = accountB,
            currentState = state,
        )

        assertTrue("Account A -> Account B must clear in-memory recently played", decision.preservedRecentItems.isEmpty())
        assertTrue("Account A -> Account B must clear in-memory episode resume", decision.preservedEpisodeResumeMap.isEmpty())
        assertFalse(decision.isIdentityEnrichmentCarryOver)
    }

    @Test
    fun `logout clears memory while same-account re-login hydrates from disk and cross-account re-login stays isolated`() =
        runBlocking {
            val helper = PluginRecentlyPlayedStateHelper(clockMs::get)
            val guest = PluginRecentlyPlayedStateHelper.fromAuthState(PluginAuthState(loggedIn = false))
            val accountA = PluginRecentlyPlayedStateHelper.fromAuthState(
                PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "uid_a", nickname = "Alice")),
            )
            val accountB = PluginRecentlyPlayedStateHelper.fromAuthState(
                PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "uid_b", nickname = "Bob")),
            )

            // Initial login as Account A records lastAuthenticatedIdentity
            var state = PluginLibraryState(
                serverId = serverId,
                isLoggedIn = true,
                recentlyPlayedItems = persistentListOf(albumItem("alb_a")),
                episodeResumeMap = persistentMapOf("ep_a" to resumeEntry("ep_a", 15_000L)),
            )
            helper.resolveAuthTransition(serverId, isSameServer = false, previousIdentity = null, nextIdentity = accountA, currentState = state)

            // Logout -> clears in-memory items immediately
            val onLogout = helper.resolveAuthTransition(serverId, isSameServer = true, previousIdentity = accountA, nextIdentity = guest, currentState = state)
            assertTrue(onLogout.preservedRecentItems.isEmpty())
            assertTrue(onLogout.preservedEpisodeResumeMap.isEmpty())
            state = state.copy(isLoggedIn = false, recentlyPlayedItems = onLogout.preservedRecentItems, episodeResumeMap = onLogout.preservedEpisodeResumeMap)

            // Guest records an item while logged out
            helper.recordInMemory(serverId, albumItem("alb_guest")) { transform -> state = transform(state) }
            assertEquals(listOf("album:alb_guest"), state.recentlyPlayedItems.map { it.stableKey })

            // Login as Account B -> must NOT carry over guest item from after Account A logout!
            val onLoginB = helper.resolveAuthTransition(serverId, isSameServer = true, previousIdentity = guest, nextIdentity = accountB, currentState = state)
            assertTrue("Account B must not carry over guest items after Account A session", onLoginB.preservedRecentItems.isEmpty())
            assertFalse(onLoginB.isAnonToAuthCarryOver)

            // Logout Account B -> Re-login Account A -> disk hydration restores Account A's persisted history cleanly!
            val onLogoutB = helper.resolveAuthTransition(serverId, isSameServer = true, previousIdentity = accountB, nextIdentity = guest, currentState = state)
            state = state.copy(isLoggedIn = false, recentlyPlayedItems = onLogoutB.preservedRecentItems)
            val onReloginA = helper.resolveAuthTransition(serverId, isSameServer = true, previousIdentity = guest, nextIdentity = accountA, currentState = state)
            state = state.copy(isLoggedIn = true, recentlyPlayedItems = onReloginA.preservedRecentItems)

            val persistedAlbum = PluginShelfItem.AlbumItem(Album(id = "alb_disk_a", serverId = serverId, title = "Disk A", displayArtist = "Artist"))
            val fakeStorage = fakeSnapshotStorage(
                loadedRecent = PluginSnapshotEntry<ImmutableList<PluginShelfItem>>(
                    data = persistentListOf(persistedAlbum),
                    savedAtEpochMs = 5_000L,
                ),
            )
            helper.hydrateFromStorage(
                serverId = serverId,
                storage = fakeStorage,
                isCurrent = { true },
                isStateCurrent = { it.serverId == serverId },
                persistPreservedToStorage = false,
                updateState = { transform -> state = transform(state) },
            )
            assertEquals(listOf("album:alb_disk_a"), state.recentlyPlayedItems.map { it.stableKey })
        }

    @Test
    fun `shouldPreserveAcrossAuthTransition handles transient drop and enrichment symmetry`() {
        val nickOnly = PluginLibraryCoordinator.PluginRecentAccountIdentity(
            isLoggedIn = true,
            accountKey = "Alice",
            accountId = null,
            nickname = "Alice",
        )
        val concreteA = PluginLibraryCoordinator.PluginRecentAccountIdentity(
            isLoggedIn = true,
            accountKey = "uid_a",
            accountId = "uid_a",
            nickname = "Alice",
        )
        val concreteB = PluginLibraryCoordinator.PluginRecentAccountIdentity(
            isLoggedIn = true,
            accountKey = "uid_b",
            accountId = "uid_b",
            nickname = "Alice",
        )
        val guest = PluginLibraryCoordinator.PluginRecentAccountIdentity(isLoggedIn = false, accountKey = null)

        assertTrue(PluginRecentlyPlayedStateHelper.shouldPreserveAcrossAuthTransition(nickOnly, concreteA, lastAuthenticatedIdentity = nickOnly))
        assertTrue(PluginRecentlyPlayedStateHelper.shouldPreserveAcrossAuthTransition(concreteA, nickOnly, lastAuthenticatedIdentity = concreteA))
        assertFalse(PluginRecentlyPlayedStateHelper.shouldPreserveAcrossAuthTransition(concreteA, concreteB, lastAuthenticatedIdentity = concreteA))
        assertFalse(PluginRecentlyPlayedStateHelper.shouldPreserveAcrossAuthTransition(concreteA, guest, lastAuthenticatedIdentity = concreteA))
        assertTrue(PluginRecentlyPlayedStateHelper.shouldPreserveAcrossAuthTransition(guest, concreteA, lastAuthenticatedIdentity = nickOnly))
        assertFalse(PluginRecentlyPlayedStateHelper.shouldPreserveAcrossAuthTransition(guest, concreteB, lastAuthenticatedIdentity = concreteA))
    }

    private fun fakeSnapshotStorage(
        loadedRecent: PluginSnapshotEntry<ImmutableList<PluginShelfItem>>?,
    ): PluginSnapshotStorageController = Proxy.newProxyInstance(
        PluginSnapshotStorageController::class.java.classLoader,
        arrayOf(PluginSnapshotStorageController::class.java),
    ) { _, method, _ ->
        when {
            method.name.startsWith("loadRecentlyPlayedItems") -> loadedRecent
            method.name.startsWith("saveRecentlyPlayedItems") -> Unit
            else -> null
        }
    } as PluginSnapshotStorageController
}
