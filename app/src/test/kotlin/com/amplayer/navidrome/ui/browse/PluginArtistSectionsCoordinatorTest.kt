package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginArtistPaginationMode
import com.amplayer.navidrome.core.source.PluginArtistSectionKind
import com.amplayer.navidrome.core.source.PluginArtistSectionPage
import com.amplayer.navidrome.core.source.PluginArtistSectionSpec
import com.amplayer.navidrome.core.source.PluginArtistSectionsResult
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import java.io.IOException
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginArtistSectionsCoordinatorTest {

    private val pluginServerId = ServerId("plugin:demo")

    private fun songItem(id: String): PluginShelfItem.SongItem = PluginShelfItem.SongItem(
        song = Song(id = id, serverId = pluginServerId, title = "Song $id", displayArtist = "Artist"),
    )

    private fun artist(id: String) = Artist(id = id, serverId = pluginServerId, name = "Artist $id")

    private fun newSessionCoordinator(activeServerId: ServerId): ServerSessionCoordinator {
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        coordinator.activateServerSession(
            nextServerId = activeServerId,
            isLocalFolder = activeServerId.isLocalFolderId,
            onSameServerRefreshReset = {},
        )
        return coordinator
    }

    @Test
    fun `distinguishes Undeclared Loading Empty Error and Loaded states`() = runTest {
        val session = newSessionCoordinator(pluginServerId)
        val undeclaredRegistry = FakeSourceRegistry(
            FakeArtistSectionsSource(
                serverId = pluginServerId,
                capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsArtistSections = false),
            ),
        )
        val undeclaredCoord = PluginArtistSectionsCoordinator(
            scope = this,
            sessionCoordinator = session,
            sourceRegistry = undeclaredRegistry,
            isOfflineMode = { false },
        )
        undeclaredCoord.ensureLoaded(pluginServerId, artist("ar-1"))
        undeclaredCoord.awaitPendingForTest()
        assertEquals(
            PluginArtistSectionsLoadState.Undeclared,
            undeclaredCoord.observeArtistSections(pluginServerId, "ar-1").value,
        )

        val gate = CompletableDeferred<Unit>()
        var mode = "empty"
        val source = FakeArtistSectionsSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsArtistSections = true,
                supportsArtistSectionItems = true,
            ),
            onSections = {
                gate.await()
                when (mode) {
                    "empty" -> Result.success(PluginArtistSectionsResult())
                    "error" -> Result.failure(IOException("upstream down"))
                    else -> Result.success(
                        PluginArtistSectionsResult(
                            sections = persistentListOf(
                                PluginArtistSectionSpec(
                                    id = "top",
                                    kind = PluginArtistSectionKind.TOP_SONGS,
                                    title = "Top Songs",
                                    itemType = PluginItemType.SONG,
                                    items = persistentListOf(songItem("s1")),
                                    isEnd = true,
                                ),
                            ),
                        ),
                    )
                }
            },
        )
        val coord = PluginArtistSectionsCoordinator(
            scope = this,
            sessionCoordinator = session,
            sourceRegistry = FakeSourceRegistry(source),
            isOfflineMode = { false },
        )
        val stateFlow = coord.observeArtistSections(pluginServerId, "ar-1")
        coord.ensureLoaded(pluginServerId, artist("ar-1"))
        assertEquals(PluginArtistSectionsLoadState.Loading, stateFlow.value)

        gate.complete(Unit)
        coord.awaitPendingForTest()
        assertEquals(PluginArtistSectionsLoadState.Empty, stateFlow.value)

        mode = "error"
        coord.ensureLoaded(pluginServerId, artist("ar-1"), force = true)
        coord.awaitPendingForTest()
        assertTrue(stateFlow.value is PluginArtistSectionsLoadState.Error)
        assertEquals("upstream down", (stateFlow.value as PluginArtistSectionsLoadState.Error).message)

        mode = "loaded"
        coord.retrySection(pluginServerId, artist("ar-1"), "top")
        coord.awaitPendingForTest()
        val loaded = stateFlow.value as PluginArtistSectionsLoadState.Loaded
        assertEquals(1, loaded.sectionStates["top"]?.items?.size)
    }

    @Test
    fun `invalidates in-flight results on auth change and isolates cache by auth scope`() = runTest {
        val session = newSessionCoordinator(pluginServerId)
        var authScope = 0L to false
        val guestGate = CompletableDeferred<Unit>()
        val source = FakeArtistSectionsSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsArtistSections = true),
            onSections = {
                if (!authScope.second) {
                    guestGate.await()
                    Result.success(
                        PluginArtistSectionsResult(
                            sections = persistentListOf(
                                PluginArtistSectionSpec(
                                    id = "guest_sec",
                                    kind = PluginArtistSectionKind.CUSTOM,
                                    title = "Guest",
                                    itemType = PluginItemType.SONG,
                                    items = persistentListOf(songItem("guest-1")),
                                    isEnd = true,
                                ),
                            ),
                        ),
                    )
                } else {
                    Result.success(
                        PluginArtistSectionsResult(
                            sections = persistentListOf(
                                PluginArtistSectionSpec(
                                    id = "authed_sec",
                                    kind = PluginArtistSectionKind.TOP_SONGS,
                                    title = "Authed",
                                    itemType = PluginItemType.SONG,
                                    items = persistentListOf(songItem("auth-1")),
                                    isEnd = true,
                                ),
                            ),
                        ),
                    )
                }
            },
        )
        val coord = PluginArtistSectionsCoordinator(
            scope = this,
            sessionCoordinator = session,
            sourceRegistry = FakeSourceRegistry(source),
            isOfflineMode = { false },
            currentAuthScope = { authScope },
        )
        val observed = coord.observeArtistSections(pluginServerId, "ar-1")
        coord.ensureLoaded(pluginServerId, artist("ar-1"))
        assertEquals(PluginArtistSectionsLoadState.Loading, observed.value)

        // Switch auth before guest call finishes -> guest call must be discarded.
        authScope = 1L to true
        coord.onAuthStateChanged(pluginServerId)
        guestGate.complete(Unit)
        coord.awaitPendingForTest()
        assertEquals(PluginArtistSectionsLoadState.Undeclared, observed.value)

        // Load under authenticated scope
        coord.ensureLoaded(pluginServerId, artist("ar-1"))
        coord.awaitPendingForTest()
        val authedLoaded = observed.value as PluginArtistSectionsLoadState.Loaded
        assertEquals(listOf("authed_sec"), authedLoaded.result.sections.map { it.id })
    }

    @Test
    fun `pagination failure retries single section without losing siblings and stops on repeated cursor`() = runTest {
        val session = newSessionCoordinator(pluginServerId)
        var failNext = true
        var cursorCalls = 0
        val source = FakeArtistSectionsSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsArtistSections = true,
                supportsArtistSectionItems = true,
            ),
            onSections = {
                Result.success(
                    PluginArtistSectionsResult(
                        sections = persistentListOf(
                            PluginArtistSectionSpec(
                                id = "top",
                                kind = PluginArtistSectionKind.TOP_SONGS,
                                title = "Top Songs",
                                itemType = PluginItemType.SONG,
                                items = persistentListOf(songItem("s1")),
                                isEnd = false,
                                hasMore = true,
                                paginationMode = PluginArtistPaginationMode.CURSOR,
                                nextCursor = "c2",
                            ),
                            PluginArtistSectionSpec(
                                id = "picks",
                                kind = PluginArtistSectionKind.EDITORIAL,
                                title = "Picks",
                                itemType = PluginItemType.SONG,
                                items = persistentListOf(songItem("p1")),
                                isEnd = true,
                            ),
                        ),
                    ),
                )
            },
            onSectionItems = { _, sectionId, _, _, cursor ->
                assertEquals("top", sectionId)
                assertEquals("c2", cursor)
                cursorCalls++
                if (failNext) {
                    failNext = false
                    Result.failure(IOException("transient timeout"))
                } else {
                    // Returns duplicate s1 + new s2 AND repeats cursor "c2" -> coordinator must deduplicate & stop!
                    Result.success(
                        PluginArtistSectionPage(
                            sectionId = sectionId,
                            itemType = PluginItemType.SONG,
                            items = persistentListOf(songItem("s1"), songItem("s2")),
                            nextCursor = "c2",
                            isEnd = false,
                        ),
                    )
                }
            },
        )
        val coord = PluginArtistSectionsCoordinator(
            scope = this,
            sessionCoordinator = session,
            sourceRegistry = FakeSourceRegistry(source),
            isOfflineMode = { false },
        )
        val observed = coord.observeArtistSections(pluginServerId, "ar-1")
        coord.ensureLoaded(pluginServerId, artist("ar-1"))
        coord.awaitPendingForTest()

        // 1. Pagination fails on "top" -> sibling "picks" stays intact, "top" keeps s1 and sets loadMoreError.
        coord.loadMoreSection(pluginServerId, artist("ar-1"), "top")
        coord.awaitPendingForTest()
        val afterFail = observed.value as PluginArtistSectionsLoadState.Loaded
        assertEquals("transient timeout", afterFail.sectionStates["top"]?.loadMoreError)
        assertFalse(afterFail.sectionStates["top"]?.isLoadingMore ?: true)
        assertEquals(listOf("s1"), afterFail.sectionStates["top"]?.items?.map { (it as PluginShelfItem.SongItem).song.id })
        assertEquals(listOf("p1"), afterFail.sectionStates["picks"]?.items?.map { (it as PluginShelfItem.SongItem).song.id })

        // 2. Retry succeeds, deduplicates s1, appends s2, and stops because cursor "c2" repeated.
        coord.retrySection(pluginServerId, artist("ar-1"), "top")
        coord.awaitPendingForTest()
        val afterRetry = observed.value as PluginArtistSectionsLoadState.Loaded
        val topState = requireNotNull(afterRetry.sectionStates["top"])
        assertNull(topState.loadMoreError)
        assertEquals(listOf("s1", "s2"), topState.items.map { (it as PluginShelfItem.SongItem).song.id })
        assertTrue(topState.isEnd)
        assertNull(topState.nextCursor)
        assertEquals(2, cursorCalls)

        // 3. Subsequent loadMore is a no-op once isEnd is true.
        coord.loadMoreSection(pluginServerId, artist("ar-1"), "top")
        coord.awaitPendingForTest()
        assertEquals(2, cursorCalls)
    }

    @Test
    fun `cancelled root load resets to Undeclared rather than poisoning cache as Empty`() = runTest {
        val session = newSessionCoordinator(pluginServerId)
        val firstGate = CompletableDeferred<Unit>()
        var callCount = 0
        val source = FakeArtistSectionsSource(
            serverId = pluginServerId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsArtistSections = true),
            onSections = {
                callCount++
                if (callCount == 1) {
                    firstGate.await()
                }
                Result.success(
                    PluginArtistSectionsResult(
                        sections = persistentListOf(
                            PluginArtistSectionSpec(
                                id = "top",
                                kind = PluginArtistSectionKind.TOP_SONGS,
                                title = "Top Songs",
                                itemType = PluginItemType.SONG,
                                items = persistentListOf(songItem("s1")),
                                isEnd = true,
                            ),
                        ),
                    ),
                )
            },
        )
        val coord = PluginArtistSectionsCoordinator(
            scope = this,
            sessionCoordinator = session,
            sourceRegistry = FakeSourceRegistry(source),
            isOfflineMode = { false },
        )
        val observed = coord.observeArtistSections(pluginServerId, "ar-1")
        coord.ensureLoaded(pluginServerId, artist("ar-1"))
        testScheduler.runCurrent()
        assertEquals(PluginArtistSectionsLoadState.Loading, observed.value)

        coord.cancelAll()
        testScheduler.runCurrent()
        assertEquals(PluginArtistSectionsLoadState.Undeclared, observed.value)

        // Subsequent non-forced ensureLoaded must succeed rather than short-circuiting on Empty.
        coord.ensureLoaded(pluginServerId, artist("ar-1"))
        coord.awaitPendingForTest()
        assertTrue(observed.value is PluginArtistSectionsLoadState.Loaded)
        assertEquals(2, callCount)
    }

    private class FakeSourceRegistry(private val source: MusicSource) : SourceRegistry {
        override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(listOf(source).toImmutableList())
        override fun getSource(serverId: ServerId): MusicSource? = if (source.serverId == serverId) source else null
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }

    private class FakeArtistSectionsSource(
        override val serverId: ServerId,
        override val capabilities: SourceCapabilities,
        private val onSections: suspend (Artist) -> Result<PluginArtistSectionsResult?> = { Result.success(null) },
        private val onSectionItems: suspend (Artist, String, PluginItemType, Int, String?) -> Result<PluginArtistSectionPage> = { _, id, type, _, _ ->
            Result.success(PluginArtistSectionPage(sectionId = id, itemType = type, isEnd = true))
        },
    ) : MusicSource {
        override val displayName: String = "Fake"
        override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, forceRefresh: Boolean): ResolvedStreamMedia? = null
        override suspend fun getArtistSections(artist: Artist): Result<PluginArtistSectionsResult?> = onSections(artist)
        override suspend fun getArtistSectionItems(
            artist: Artist,
            sectionId: String,
            itemType: PluginItemType,
            page: Int,
            cursor: String?,
        ): Result<PluginArtistSectionPage> = onSectionItems(artist, sectionId, itemType, page, cursor)
    }
}
