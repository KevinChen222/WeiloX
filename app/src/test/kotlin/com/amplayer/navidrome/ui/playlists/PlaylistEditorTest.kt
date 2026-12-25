package com.amplayer.navidrome.ui.playlists

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OnlinePlaylistSyncException
import com.amplayer.navidrome.core.database.PlaylistAddResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.data.recommendations.PlaylistPrivacyException
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlaylistEditorTest {
    private val online = ServerId("remote-a")
    private val local = ServerId("local:library")
    private val library = RecordingLibrary()
    private val editor = PlaylistEditor(CoroutineScope(Dispatchers.Unconfined), library)
    private val songs = listOf(song("b"), song("a"))
    private fun song(id: String, server: ServerId = online) = Song(id, server, id, displayArtist = "Artist")
    private fun target(id: String = "playlist", server: ServerId = online) = Playlist(id, server, "Roadtrip")

    @Test fun blankNameIsRejectedAndPrivateIsTheOnlineDefault() {
        editor.setServer(online)
        editor.create(online)
        assertFalse(editor.draft.value!!.deviceOnly)
        editor.createNamed("  ")
        assertTrue(library.calls.isEmpty())
        assertNotNull(editor.draft.value!!.error)
        editor.createNamed("  Roadtrip  ")
        assertEquals(listOf(Call("createRemote", online, "Roadtrip", emptyList())), library.calls)
        assertNull(editor.draft.value)
    }

    @Test fun explicitDeviceSaveAndLocalModeDispatchOnlyToDeviceStorage() {
        for (server in listOf(online, local)) {
            val track = song("a", server)
            editor.setServer(server)
            editor.add(listOf(track))
            editor.newWithSongs()
            editor.chooseDevice(server == online)
            assertTrue(editor.draft.value!!.deviceOnly)
            editor.createNamed("Roadtrip")
            editor.add(listOf(track))
            editor.select(target("device-playlist:example", server))
            assertEquals(listOf("createDevice", "appendDevice"), library.calls.takeLast(2).map { it.action })
            assertTrue(library.calls.takeLast(2).all { it.server == server && it.songs == listOf(track) })
        }
    }

    @Test fun denialOffersExplicitDeviceFallbackWithOriginalTracksAndName() {
        library.remoteError = PluginSourceException(PluginErrorCode.UNSUPPORTED, "Forbidden")
        editor.setServer(online)
        editor.add(songs)
        editor.newWithSongs()
        editor.createNamed("Roadtrip")
        assertEquals("Roadtrip", editor.draft.value!!.fallbackName)
        assertEquals(listOf("createRemote"), library.calls.map { it.action })
        editor.saveFallback()
        assertEquals(Call("createDevice", online, "Roadtrip", songs), library.calls.last())
        assertNull(editor.draft.value)
    }

    @Test fun localFallbackKeepsTheEditedNameAndStorageScopeOnRetry() {
        editor.setServer(online)
        editor.create(online)
        library.remoteError = PluginSourceException(PluginErrorCode.UNSUPPORTED, "Denied")
        editor.createNamed("First name")
        library.deviceError = java.io.IOException("device full")
        editor.saveFallback("  Roadtrip  ")
        assertTrue(editor.draft.value!!.deviceOnly)
        assertEquals("Roadtrip", editor.draft.value!!.initialName)
        library.deviceError = null
        editor.createNamed("Roadtrip")
        assertNull(editor.draft.value)
        assertEquals(listOf("createRemote", "createDevice", "createDevice"), library.calls.map { it.action })
        assertEquals("Roadtrip", library.calls.last().target)
    }

    @Test fun appendDeniedCanSaveJustThePendingSongsLocally() {
        library.remoteError = PluginSourceException(PluginErrorCode.UNSUPPORTED, "Forbidden")
        editor.setServer(online)
        editor.add(songs)
        editor.select(target())
        assertEquals("Roadtrip", editor.draft.value!!.fallbackName)
        assertEquals(listOf("appendRemote"), library.calls.map { it.action })
        editor.saveFallback()
        assertEquals(listOf("appendRemote", "createDevice"), library.calls.map { it.action })
        assertEquals(songs, library.calls.last().songs)
    }

    @Test fun songsAddedToPlaylistCallbackFiresOnSuccessfulSaveAndSkipsDuplicates() {
        val recorded = mutableListOf<Pair<ServerId, List<String>>>()
        val trackedEditor = PlaylistEditor(
            scope = CoroutineScope(Dispatchers.Unconfined),
            library = library,
            onSongsAddedToPlaylist = { server, added -> recorded += server to added.map(Song::id) },
        )
        trackedEditor.setServer(online)
        trackedEditor.add(songs)
        trackedEditor.select(target())
        assertEquals(listOf(online to listOf("b", "a")), recorded)

        // When all tracks are duplicates (added == 0), callback does not fire again.
        library.addResult = PlaylistAddResult(addedCount = 0, skippedCount = 2)
        trackedEditor.add(songs)
        trackedEditor.select(target())
        assertEquals(1, recorded.size)
    }

    @Test fun unknownPrivacyCanSaveOnDeviceWhileNetworkFailureRemainsRetryable() {
        editor.setServer(online)
        editor.create(online)
        library.remoteError = java.io.IOException("offline")
        editor.createNamed("Roadtrip")
        assertNull(editor.draft.value!!.fallbackName)
        assertNotNull(editor.draft.value!!.error)
        library.remoteError = PlaylistPrivacyException(playlistId = null, message = "Privacy unverified")
        editor.createNamed("Roadtrip")
        assertEquals("Roadtrip", editor.draft.value!!.fallbackName)
    }

    @Test fun noRetryOrFallbackAfterAcknowledgedRemoteCommit() = runBlocking {
        library.remoteError = OnlinePlaylistSyncException("p", java.io.IOException())
        editor.setServer(online)
        editor.create(online)
        editor.createNamed("Roadtrip")
        assertNull(editor.draft.value)
        assertTrue(editor.messages.first().contains("Saved on server"))
    }

    @Test fun duplicateResponseHasFriendlyFeedback() = runBlocking {
        library.addResult = PlaylistAddResult(0, 2)
        editor.setServer(online)
        editor.add(songs)
        editor.select(target())
        assertEquals(
            PlaylistEditorNotice("Song already exists!", PlaylistNoticeTone.INFO),
            editor.notices.first(),
        )
    }

    @Test fun partialAlbumCacheLoadsAllTracksInAlbumOrder() {
        val album = Album("album", online, "Album", displayArtist = "Artist", songCount = 2)
        library.cached = AlbumWithSongs(album, songs.take(1).toImmutableList())
        library.complete = AlbumWithSongs(album, songs.toImmutableList())
        editor.setServer(online)
        editor.addAlbum(album)
        assertEquals(1, library.refreshes)
        assertEquals(songs, editor.draft.value!!.songs)
        editor.select(target())
        assertEquals(songs, library.calls.single().songs)
    }

    @Test fun partialAlbumCacheRejectsWhenRefreshFails() = runBlocking {
        val album = Album("album", online, "Album", displayArtist = "Artist", songCount = 12)
        library.cached = AlbumWithSongs(album, songs.take(1).toImmutableList())
        library.albumRefreshError = java.io.IOException("offline")
        editor.setServer(online)
        editor.addAlbum(album)
        assertEquals(1, library.refreshes)
        assertNull(editor.draft.value)
        assertEquals("Unable to load album tracks. Please try again.", editor.messages.first())
    }

    @Test fun localAlbumUsesCacheDirectlyWithoutRefresh() {
        val localSongs = listOf(song("l1", local), song("l2", local))
        val album = Album("local-album", local, "Local Album", displayArtist = "Artist", songCount = 12)
        library.cached = AlbumWithSongs(album, localSongs.toImmutableList())
        editor.setServer(local)
        editor.addAlbum(album)
        assertEquals(0, library.refreshes)
        assertEquals(localSongs, editor.draft.value!!.songs)
    }

    @Test fun unknownSongCountAlbumFallsBackToCacheWhenRefreshFails() {
        val album = Album("unknown-count", online, "Album", displayArtist = "Artist", songCount = 0)
        library.cached = AlbumWithSongs(album, songs.toImmutableList())
        library.albumRefreshError = java.io.IOException("offline")
        editor.setServer(online)
        editor.addAlbum(album)
        assertEquals(1, library.refreshes)
        assertEquals(songs, editor.draft.value!!.songs)
    }

    @Test fun staleSummaryWithFresherCompleteCacheUsesCacheWithoutRefresh() {
        val thirteenSongs = (1..13).map { song("s$it") }
        val summaryAlbum = Album("stale-summary", online, "Album", displayArtist = "Artist", songCount = 12)
        val cachedAlbum = summaryAlbum.copy(songCount = 13)
        library.cached = AlbumWithSongs(cachedAlbum, thirteenSongs.toImmutableList())
        editor.setServer(online)
        editor.addAlbum(summaryAlbum)
        assertEquals(0, library.refreshes)
        assertEquals(thirteenSongs, editor.draft.value!!.songs)
    }

    @Test fun rejectsMixedLibrariesAndStaleTargetsAndIgnoresRepeatedSubmit() {
        editor.setServer(online)
        editor.add(listOf(song("a"), song("a", local)))
        assertNull(editor.draft.value)
        editor.add(songs)
        editor.select(target(server = local))
        assertTrue(library.calls.isEmpty())
        library.barrier = CompletableDeferred()
        editor.select(target())
        editor.select(target())
        assertEquals(1, library.calls.size)
        editor.setServer(local)
        editor.create(local)
        library.barrier!!.complete(Unit)
        assertEquals(local, editor.draft.value!!.serverId)
    }

    @Test fun removeFromPlaylistDispatchesOnlineAndDeviceAndReportsFeedback() = runBlocking {
        val track = song("track-1", online)
        editor.setServer(online)

        editor.removeFromPlaylist(target("pl-1", online), track, 2)
        assertEquals(listOf(Call("removeRemote", online, "pl-1:2", listOf(track))), library.calls)
        assertEquals("Removed from \"Roadtrip\"", editor.messages.first())

        val deviceTarget = target("device-playlist:local-1", online)
        editor.removeFromPlaylist(deviceTarget, track, 0)
        assertEquals(Call("removeDevice", online, "device-playlist:local-1:0", listOf(track)), library.calls.last())
        assertEquals("Removed from \"Roadtrip\"", editor.messages.first())

        library.remoteError = PluginSourceException(PluginErrorCode.UNSUPPORTED, "Forbidden")
        editor.removeFromPlaylist(target("pl-1", online), track, 1)
        assertEquals("Unable to modify this playlist; the server restricts writes.", editor.messages.first())
    }

    @Test fun openingPickerProactivelyRefreshesSubsonicPlaylistsTracksLoadingAndSupportsRetry() {
        library.playlistRefreshBarrier = CompletableDeferred()
        editor.setServer(online)
        editor.add(songs)

        // Immediately enters loading state and triggers refreshPlaylists without visiting Library -> Playlists first
        assertTrue(editor.loadingPlaylists.value)
        assertNull(editor.playlistsLoadError.value)
        assertEquals(1, library.playlistRefreshes)

        // Single-flight deduplication while in-flight
        editor.ensurePlaylistsLoaded(online, force = false)
        assertEquals(1, library.playlistRefreshes)

        library.playlistRefreshBarrier!!.complete(Unit)
        assertFalse(editor.loadingPlaylists.value)
        assertNull(editor.playlistsLoadError.value)

        // Failed refresh exposes retryable error; forced retry clears error on success
        library.playlistRefreshBarrier = null
        library.playlistRefreshError = java.io.IOException("timeout")
        editor.ensurePlaylistsLoaded(online, force = true)
        assertEquals(2, library.playlistRefreshes)
        assertFalse(editor.loadingPlaylists.value)
        assertNotNull(editor.playlistsLoadError.value)

        library.playlistRefreshError = null
        editor.ensurePlaylistsLoaded(online, force = true)
        assertEquals(3, library.playlistRefreshes)
        assertNull(editor.playlistsLoadError.value)

        // Local folder library never triggers remote refreshPlaylists
        editor.setServer(local)
        editor.add(listOf(song("local-1", local)))
        assertEquals(3, library.playlistRefreshes)
        assertFalse(editor.loadingPlaylists.value)
    }

    @Test fun openingPickerOnPluginServerDelegatesPlaylistPreloadCallback() {
        val pluginServer = ServerId("plugin:test.source")
        val preloadCalls = mutableListOf<Pair<ServerId, Boolean>>()
        val pluginEditor = PlaylistEditor(
            scope = CoroutineScope(Dispatchers.Unconfined),
            library = library,
            onEnsurePluginPlaylistsLoaded = { serverId, force -> preloadCalls += serverId to force },
        )
        pluginEditor.setServer(pluginServer)
        pluginEditor.add(listOf(song("p1", pluginServer)))
        assertEquals(listOf(pluginServer to false), preloadCalls)
        assertEquals(0, library.playlistRefreshes)

        pluginEditor.ensurePlaylistsLoaded(pluginServer, force = true)
        assertEquals(listOf(pluginServer to false, pluginServer to true), preloadCalls)
    }

    @Test fun selectMultipleBatchAddsAcrossPlaylistsWithCleanSummaryAndPartialRetry() = runBlocking {
        val recordedIntent = mutableListOf<Pair<ServerId, List<String>>>()
        val trackedEditor = PlaylistEditor(
            scope = CoroutineScope(Dispatchers.Unconfined),
            library = library,
            onSongsAddedToPlaylist = { server, added -> recordedIntent += server to added.map(Song::id) },
        )
        val p1 = target("pl-1", online).copy(name = "Gym")
        val p2 = target("pl-2", online).copy(name = "Commute")
        val p3 = target("device-playlist:local-mix", online).copy(name = "Local Mix")

        trackedEditor.setServer(online)
        trackedEditor.add(songs)
        trackedEditor.selectMultiple(listOf(p1, p2, p3))

        assertNull(trackedEditor.draft.value)
        assertEquals(listOf("pl-1", "pl-2", "device-playlist:local-mix"), library.calls.map { it.target })
        assertEquals(listOf("appendRemote", "appendRemote", "appendDevice"), library.calls.map { it.action })
        assertEquals(1, recordedIntent.size)
        assertEquals("Added to 3 playlists", trackedEditor.messages.first())

        // Mix of newly added and already-contained playlists
        library.perPlaylistAddResults["pl-1"] = PlaylistAddResult(addedCount = 0, skippedCount = 2)
        library.perPlaylistAddResults["pl-2"] = PlaylistAddResult(addedCount = 2, skippedCount = 0)
        trackedEditor.add(songs)
        trackedEditor.selectMultiple(listOf(p1, p2))
        assertNull(trackedEditor.draft.value)
        assertEquals("Added to 1 playlist(s) (1 already contained them)", trackedEditor.messages.first())

        // All selected playlists already contain the songs
        library.perPlaylistAddResults["pl-2"] = PlaylistAddResult(addedCount = 0, skippedCount = 2)
        trackedEditor.add(songs)
        trackedEditor.selectMultiple(listOf(p1, p2))
        assertNull(trackedEditor.draft.value)
        assertEquals("Tracks are already in the selected playlists", trackedEditor.messages.first())

        // Partial failure retains only failed playlist ID for retry
        library.perPlaylistAddResults.clear()
        library.perPlaylistErrors["pl-2"] = java.io.IOException("server busy")
        trackedEditor.add(songs)
        trackedEditor.selectMultiple(listOf(p1, p2))
        val failedDraft = trackedEditor.draft.value
        assertNotNull(failedDraft)
        assertEquals(setOf("pl-2"), failedDraft!!.failedBatchPlaylistIds)
        assertNotNull(failedDraft.error)

        // Retry only the failed playlist (delegates to single-select path cleanly)
        library.perPlaylistErrors.clear()
        trackedEditor.selectMultiple(listOf(p2))
        assertNull(trackedEditor.draft.value)
        assertEquals("Added to \"Commute\"", trackedEditor.messages.first())
    }

    @Test fun canonicalKeyDeduplicatesSongsAcrossQualityAndPayloadDifferences() {
        val flac = song(" track-42 ").copy(bitRateKbps = 1411, suffix = "flac", sourcePayloadJson = """{"q":"lossless"}""")
        val mp3 = song("track-42").copy(bitRateKbps = 320, suffix = "mp3", sourcePayloadJson = """{"q":"high"}""")
        val other = song("track-99")

        val deduped = deduplicatePlaylistSongs(listOf(flac, mp3, other))
        assertEquals(listOf(" track-42 ", "track-99"), deduped.map { it.id })

        val missing = filterMissingPlaylistSongs(
            requested = listOf(flac, mp3, other),
            existingSongIds = setOf("track-42"),
        )
        assertEquals(listOf("track-99"), missing.map { it.id })
    }

    @Test fun singleSelectAlreadyContainedShowsSongAlreadyExistsWithoutRemoving() = runBlocking {
        val track = song("s-1", online)
        val p1 = target("pl-1", online).copy(name = "Favorites Mix", songCount = 2)
        val p2 = target("device-playlist:local-1", online).copy(name = "Device Mix", songCount = 1)
        val p3 = target("pl-3", online).copy(name = "Workout", songCount = 4)
        library.containedPlaylistIds = setOf("pl-1", "device-playlist:local-1")

        editor.setServer(online)
        editor.add(listOf(track))
        editor.resolveMembershipFor(listOf(p1, p2, p3))
        assertEquals(setOf("pl-1", "device-playlist:local-1"), editor.draft.value!!.containingPlaylistIds)

        // Tapping an already-containing online playlist does NOT remove or duplicate; shows info toast
        editor.select(p1)
        assertNull(editor.draft.value)
        assertTrue(library.calls.isEmpty())
        assertEquals(
            PlaylistEditorNotice("Song already exists!", PlaylistNoticeTone.INFO),
            editor.notices.first(),
        )

        // Tapping an already-containing device playlist does NOT remove or duplicate; shows info toast
        editor.add(listOf(track))
        editor.resolveMembershipFor(listOf(p1, p2, p3))
        editor.select(p2)
        assertNull(editor.draft.value)
        assertTrue(library.calls.isEmpty())
        assertEquals(
            PlaylistEditorNotice("Song already exists!", PlaylistNoticeTone.INFO),
            editor.notices.first(),
        )

        // Tapping a playlist that does NOT contain the song still adds normally
        editor.add(listOf(track))
        editor.resolveMembershipFor(listOf(p1, p2, p3))
        editor.select(p3)
        assertNull(editor.draft.value)
        assertEquals(listOf("appendRemote"), library.calls.map { it.action })
        assertEquals("pl-3", library.calls.single().target)
        assertEquals(
            PlaylistEditorNotice("Added to \"Workout\"", PlaylistNoticeTone.SUCCESS),
            editor.notices.first(),
        )
    }

    @Test fun multiSelectPreCheckMergesAsyncDiscoveryAndAppliesAddRemoveDiff() = runBlocking {
        // Pure diff & async merge guards: preserve manual user uncheck while merging newly discovered playlists
        val merged = mergeDiscoveredMultiSelectSelection(
            selectedIds = setOf("pl-1"),
            discoveredContainedIds = setOf("pl-1", "pl-2", "pl-3"),
            userToggledIds = setOf("pl-2"),
        )
        assertEquals(setOf("pl-1", "pl-3"), merged)

        val diff = computePlaylistMultiSelectDiff(
            initialContainedIds = setOf("pl-1", "pl-2"),
            selectedIds = setOf("pl-2", "pl-3"),
        )
        assertEquals(setOf("pl-3"), diff.toAddIds)
        assertEquals(setOf("pl-1"), diff.toRemoveIds)
        assertTrue(diff.hasChanges)

        // End-to-end diff apply on PlaylistEditor: pl-1 unchecked -> remove, pl-2 kept -> no-op, pl-3 newly checked -> add
        val track = song("s-1", online)
        val p1 = target("pl-1", online).copy(name = "Gym", songCount = 1)
        val p2 = target("pl-2", online).copy(name = "Chill", songCount = 1)
        val p3 = target("pl-3", online).copy(name = "Focus", songCount = 0)
        library.containedPlaylistIds = setOf("pl-1", "pl-2")

        editor.setServer(online)
        editor.add(listOf(track))
        editor.resolveMembershipFor(listOf(p1, p2, p3))
        assertEquals(setOf("pl-1", "pl-2"), editor.draft.value!!.containingPlaylistIds)

        editor.applyMultiSelectChanges(
            allPlaylists = listOf(p1, p2, p3),
            selectedPlaylistIds = setOf("pl-2", "pl-3"),
        )
        assertNull(editor.draft.value)
        assertEquals(listOf("appendRemote", "removeRemoteBatch"), library.calls.map { it.action })
        assertEquals(listOf("pl-3", "pl-1"), library.calls.map { it.target })
        assertEquals("Added to 1 playlist(s), removed from 1", editor.messages.first())

        // No-change multi-select confirm produces clean info feedback and issues zero writes
        library.calls.clear()
        editor.add(listOf(track))
        editor.resolveMembershipFor(listOf(p1, p2, p3))
        editor.applyMultiSelectChanges(
            allPlaylists = listOf(p1, p2, p3),
            selectedPlaylistIds = setOf("pl-1", "pl-2"),
        )
        assertTrue(library.calls.isEmpty())
        assertEquals("No playlist changes to save", editor.messages.first())
    }

    @Test fun pluginPlaylistDedupPreventsDuplicateAddsAndPreservesSongOnSingleSelect() = runBlocking {
        val pluginServer = ServerId.forPlugin("editable-plugin")
        val s1High = song("p-1", pluginServer).copy(bitRateKbps = 900, sourcePayloadJson = """{"q":"flac"}""")
        val s1Low = song("p-1", pluginServer).copy(bitRateKbps = 128, sourcePayloadJson = """{"q":"mp3"}""")
        val s2 = song("p-2", pluginServer)
        val pl = Playlist("pl-plugin-1", pluginServer, "Cloud Playlist", songCount = 1, isReadOnly = false)

        val remoteTracks = mutableListOf(s1Low)
        val addCalls = mutableListOf<List<String>>()
        val removeCalls = mutableListOf<List<String>>()
        val mutationCallbacks = mutableListOf<Pair<String, Set<String>>>()

        val fakeSource = object : MusicSource {
            override val serverId: ServerId = pluginServer
            override val displayName: String = "Editable Plugin"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserPlaylists = true,
                supportsPlaylistEditTracks = true,
            )

            override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> =
                Result.success(
                    PluginPlaylistDetail(
                        playlist = playlist.copy(songCount = remoteTracks.size),
                        page = PluginCatalogPage(items = remoteTracks.toImmutableList(), page = 1, isEnd = true),
                        songsIsEnd = true,
                    ),
                )

            override suspend fun addSongsToPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> {
                addCalls += songs.map { it.id }
                remoteTracks += songs
                return Result.success(Unit)
            }

            override suspend fun removeSongsFromPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> {
                removeCalls += songs.map { it.id }
                val ids = songs.mapTo(HashSet()) { it.id.trim() }
                remoteTracks.removeAll { it.id.trim() in ids }
                return Result.success(Unit)
            }

            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia? = null
        }

        val fakeRegistry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> =
                MutableStateFlow(persistentListOf(fakeSource))
            override fun getSource(serverId: ServerId): MusicSource? =
                if (serverId == pluginServer) fakeSource else null
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }

        val pluginEditor = PlaylistEditor(
            scope = CoroutineScope(Dispatchers.Unconfined),
            library = library,
            sourceRegistry = fakeRegistry,
            isPluginLoggedIn = { true },
        ).apply {
            onPluginTracksRemovedCallback = { _, plId, removedIds ->
                mutationCallbacks += plId to removedIds
            }
        }
        pluginEditor.setServer(pluginServer)

        // 1. Adding [s1High, s2] when s1Low is already in playlist -> ONLY s2 is sent to plugin (no duplicate s1!)
        pluginEditor.add(listOf(s1High, s2))
        pluginEditor.select(pl)
        assertEquals(listOf(listOf("p-2")), addCalls)
        assertEquals(listOf("p-1", "p-2"), remoteTracks.map { it.id })
        assertEquals("Added 1 track(s) to \"Cloud Playlist\" (1 duplicate(s) skipped)", pluginEditor.messages.first())

        // 2. Re-adding s1High directly without resolving membership first -> dedup guard blocks duplicate add!
        pluginEditor.add(listOf(s1High))
        pluginEditor.select(pl)
        assertEquals(1, addCalls.size)
        assertTrue(removeCalls.isEmpty())
        assertEquals(listOf("p-1", "p-2"), remoteTracks.map { it.id })
        assertEquals(
            PlaylistEditorNotice("Song already exists!", PlaylistNoticeTone.INFO),
            pluginEditor.notices.first(),
        )

        // 3. With membership resolved, tapping pl in single-select does NOT remove s1High; order & count stay intact
        pluginEditor.add(listOf(s1High))
        pluginEditor.resolveMembershipFor(listOf(pl))
        assertEquals(setOf("pl-plugin-1"), pluginEditor.draft.value!!.containingPlaylistIds)
        pluginEditor.select(pl)
        assertNull(pluginEditor.draft.value)
        assertEquals(1, addCalls.size)
        assertTrue(removeCalls.isEmpty())
        assertTrue(mutationCallbacks.isEmpty())
        assertEquals(listOf("p-1", "p-2"), remoteTracks.map { it.id })
        assertEquals(
            PlaylistEditorNotice("Song already exists!", PlaylistNoticeTone.INFO),
            pluginEditor.notices.first(),
        )

        // 4. Explicit removal via multi-select diff still removes s1High cleanly and syncs cache
        pluginEditor.add(listOf(s1High))
        pluginEditor.resolveMembershipFor(listOf(pl))
        pluginEditor.applyMultiSelectChanges(allPlaylists = listOf(pl), selectedPlaylistIds = emptySet())
        assertEquals(listOf(listOf("p-1")), removeCalls)
        assertEquals(listOf("p-2"), remoteTracks.map { it.id })
        assertEquals(listOf("pl-plugin-1" to setOf("p-1")), mutationCallbacks)
        assertEquals("Removed from \"Cloud Playlist\"", pluginEditor.messages.first())
    }

    private data class Call(val action: String, val server: ServerId, val target: String, val songs: List<Song>)

    private class RecordingLibrary : LibraryRepository by unusedMethods() {
        val calls = mutableListOf<Call>()
        var remoteError: Exception? = null
        var deviceError: Exception? = null
        var barrier: CompletableDeferred<Unit>? = null
        var addResult = PlaylistAddResult(1, 0)
        val perPlaylistAddResults = mutableMapOf<String, PlaylistAddResult>()
        val perPlaylistErrors = mutableMapOf<String, Exception>()
        var cached: AlbumWithSongs? = null
        lateinit var complete: AlbumWithSongs
        var albumRefreshError: Exception? = null
        var refreshes = 0
        var playlistRefreshes = 0
        var playlistRefreshError: Exception? = null
        var playlistRefreshBarrier: CompletableDeferred<Unit>? = null
        var containedPlaylistIds: Set<String> = emptySet()

        override fun observeAlbumDetail(serverId: ServerId, albumId: String) = flowOf(cached)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> {
            refreshes++
            return albumRefreshError?.let { Result.failure(it) } ?: Result.success(complete)
        }
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> {
            playlistRefreshes++
            playlistRefreshBarrier?.await()
            return playlistRefreshError?.let { Result.failure(it) } ?: Result.success(Unit)
        }
        override suspend fun getPlaylistIdsContainingAllSongs(serverId: ServerId, songIds: List<String>): Set<String> =
            containedPlaylistIds
        override suspend fun getCachedPlaylistSongCounts(serverId: ServerId, playlistIds: List<String>): Map<String, Int> =
            playlistIds.associateWith { 10 }

        override suspend fun createOnlinePlaylist(serverId: ServerId, name: String, songs: List<Song>) = create("createRemote", serverId, name, songs, remoteError)
        override suspend fun createDevicePlaylist(serverId: ServerId, name: String, songs: List<Song>) = create("createDevice", serverId, name, songs, deviceError)
        override suspend fun addSongsToOnlinePlaylist(serverId: ServerId, playlistId: String, songs: List<Song>) = append("appendRemote", serverId, playlistId, songs, perPlaylistErrors[playlistId] ?: remoteError)
        override suspend fun addSongsToDevicePlaylist(serverId: ServerId, playlistId: String, songs: List<Song>) = append("appendDevice", serverId, playlistId, songs, perPlaylistErrors[playlistId])
        override suspend fun removeSongFromOnlinePlaylist(serverId: ServerId, playlistId: String, songId: String, songIndex: Int): Result<Boolean> {
            calls += Call("removeRemote", serverId, "$playlistId:$songIndex", listOf(Song(songId, serverId, songId, displayArtist = "Artist")))
            return remoteError?.let { Result.failure(it) } ?: Result.success(true)
        }
        override suspend fun removeSongsFromOnlinePlaylist(serverId: ServerId, playlistId: String, songIds: List<String>): Result<Int> {
            calls += Call("removeRemoteBatch", serverId, playlistId, songIds.map { Song(it, serverId, it, displayArtist = "Artist") })
            val err = perPlaylistErrors[playlistId] ?: remoteError
            return err?.let { Result.failure(it) } ?: Result.success(songIds.size)
        }
        override suspend fun removeSongFromDevicePlaylist(serverId: ServerId, playlistId: String, songId: String, songIndex: Int): Result<Boolean> {
            calls += Call("removeDevice", serverId, "$playlistId:$songIndex", listOf(Song(songId, serverId, songId, displayArtist = "Artist")))
            return deviceError?.let { Result.failure(it) } ?: Result.success(true)
        }
        override suspend fun removeSongsFromDevicePlaylist(serverId: ServerId, playlistId: String, songIds: List<String>): Result<Int> {
            calls += Call("removeDeviceBatch", serverId, playlistId, songIds.map { Song(it, serverId, it, displayArtist = "Artist") })
            val err = perPlaylistErrors[playlistId] ?: deviceError
            return err?.let { Result.failure(it) } ?: Result.success(songIds.size)
        }

        private fun create(action: String, server: ServerId, name: String, songs: List<Song>, failure: Exception?): Result<PlaylistWithSongs> {
            calls += Call(action, server, name, songs)
            return failure?.let { Result.failure(it) } ?: Result.success(PlaylistWithSongs(Playlist("id", server, name), songs.toImmutableList()))
        }

        private suspend fun append(action: String, server: ServerId, id: String, songs: List<Song>, failure: Exception?): Result<PlaylistAddResult> {
            calls += Call(action, server, id, songs)
            barrier?.await()
            return failure?.let { Result.failure(it) } ?: Result.success(perPlaylistAddResults[id] ?: addResult)
        }
    }

    companion object {
        private fun unusedMethods(): LibraryRepository = Proxy.newProxyInstance(
            LibraryRepository::class.java.classLoader, arrayOf(LibraryRepository::class.java),
        ) { _, method, _ -> error("Unexpected library access: ${method.name}") } as LibraryRepository
    }
}
