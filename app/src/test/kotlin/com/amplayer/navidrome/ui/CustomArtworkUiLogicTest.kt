package com.amplayer.navidrome.ui

import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.data.CustomArtworkKind
import com.amplayer.navidrome.data.InvalidCustomArtwork
import com.amplayer.navidrome.data.InvalidCustomArtworkReason
import com.amplayer.navidrome.ui.common.PlaylistCustomCoverPolicy
import com.amplayer.navidrome.ui.common.toStringRes
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomArtworkUiLogicTest {

    private val remoteId = ServerId("srv-remote")
    private val otherRemoteId = ServerId("srv-other")
    private val localId = ServerId("local:folder-1")

    private val saltServer = ServerConfig(
        id = remoteId,
        name = "Navidrome",
        primaryUrl = "https://music.example.com",
        username = "alice",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
    )
    private val apiKeyServer = saltServer.copy(authMode = AuthMode.OPEN_SUBSONIC_API_KEY)
    private val localServer = ServerConfig(
        id = localId,
        name = "Local",
        primaryUrl = "content://local",
        username = "local",
        kind = ServerKind.LOCAL_FOLDER,
    )

    @Test
    fun `user-created playlist eligibility allows device and writable online playlists and rejects read-only, smart, m3u, and others`() {
        val deviceLocal = Playlist("device-playlist:local-1", localId, "My Local Mix")
        val deviceRemote = Playlist("device-playlist:remote-1", remoteId, "My Device Mix")
        val scannedM3u = Playlist("local-m3u:playlist-1", localId, "Imported M3U", isReadOnly = true)
        val scannedM3uNotMarkedReadOnly = Playlist("local-m3u:playlist-2", localId, "Scanned M3U", isReadOnly = false)
        val ownedOnline = Playlist("pl-owned", remoteId, "Roadtrip", owner = "alice")
        val otherUserOnline = Playlist("pl-public", remoteId, "Bob's Hits", owner = "bob", isPublic = true)
        val smartOwned = Playlist("pl-smart", remoteId, "Smart Top 25", owner = "alice", isSmart = true)
        val readOnlyOwned = Playlist("pl-ro", remoteId, "Read Only", owner = "alice", isReadOnly = true)

        val writableIds = setOf(deviceRemote.id, ownedOnline.id, smartOwned.id, readOnlyOwned.id)

        assertTrue(PlaylistCustomCoverPolicy.canCustomizeCover(deviceLocal, emptySet(), localServer))
        assertTrue(PlaylistCustomCoverPolicy.canCustomizeCover(deviceLocal, null, localServer))
        assertTrue(PlaylistCustomCoverPolicy.canCustomizeCover(deviceRemote, emptySet(), saltServer))
        assertFalse(PlaylistCustomCoverPolicy.canCustomizeCover(scannedM3u, setOf(scannedM3u.id), localServer))
        assertFalse(PlaylistCustomCoverPolicy.canCustomizeCover(scannedM3uNotMarkedReadOnly, setOf(scannedM3uNotMarkedReadOnly.id), localServer))

        assertTrue(PlaylistCustomCoverPolicy.canCustomizeCover(ownedOnline, writableIds, saltServer))
        assertTrue(PlaylistCustomCoverPolicy.canCustomizeCover(ownedOnline, writableIds, apiKeyServer))
        assertFalse(PlaylistCustomCoverPolicy.canCustomizeCover(otherUserOnline, writableIds, saltServer))
        assertFalse(PlaylistCustomCoverPolicy.canCustomizeCover(smartOwned, writableIds, saltServer))
        assertFalse(PlaylistCustomCoverPolicy.canCustomizeCover(readOnlyOwned, writableIds, saltServer))

        // Fallback before writableIds arrives: allow matching SUBSONIC_TOKEN_SALT owner, defer OPEN_SUBSONIC_API_KEY
        assertTrue(PlaylistCustomCoverPolicy.canCustomizeCover(ownedOnline, null, saltServer))
        assertFalse(PlaylistCustomCoverPolicy.canCustomizeCover(ownedOnline, null, apiKeyServer))
        assertFalse(PlaylistCustomCoverPolicy.canCustomizeCover(ownedOnline.copy(serverId = otherRemoteId), null, saltServer))
        assertFalse(PlaylistCustomCoverPolicy.canCustomizeCover(otherUserOnline, null, saltServer))
    }

    @Test
    fun `playlist detail more menu shows custom cover and destructive reset according to eligibility and active state`() {
        val editableNoCover = buildPlaylistDetailMoreMenuActions(
            hasSongs = true,
            canCustomizeCover = true,
            hasCustomCover = false,
            customCoverLabel = "Custom Playlist Cover",
            resetCoverLabel = "Reset Cover",
        )
        assertEquals(
            listOf(PLAYLIST_MENU_ACTION_PLAY, PLAYLIST_MENU_ACTION_SHUFFLE, PLAYLIST_MENU_ACTION_CUSTOM_COVER),
            editableNoCover.map { it.id },
        )
        assertEquals(listOf(0, 0, 1), editableNoCover.map { it.groupId })

        val editableWithCover = buildPlaylistDetailMoreMenuActions(
            hasSongs = false,
            canCustomizeCover = true,
            hasCustomCover = true,
            customCoverLabel = "自定义播放列表封面",
            resetCoverLabel = "恢复默认封面",
        )
        assertEquals(
            listOf(PLAYLIST_MENU_ACTION_CUSTOM_COVER, PLAYLIST_MENU_ACTION_RESET_COVER),
            editableWithCover.map { it.id },
        )
        assertFalse(editableWithCover[0].isDestructive)
        assertTrue(editableWithCover[1].isDestructive)

        val readOnlyNoCover = buildPlaylistDetailMoreMenuActions(
            hasSongs = true,
            canCustomizeCover = false,
            hasCustomCover = false,
            customCoverLabel = "Custom Playlist Cover",
            resetCoverLabel = "Reset Cover",
        )
        assertEquals(
            listOf(PLAYLIST_MENU_ACTION_PLAY, PLAYLIST_MENU_ACTION_SHUFFLE),
            readOnlyNoCover.map { it.id },
        )

        val readOnlyWithExistingCover = buildPlaylistDetailMoreMenuActions(
            hasSongs = false,
            canCustomizeCover = false,
            hasCustomCover = true,
            customCoverLabel = "Custom Playlist Cover",
            resetCoverLabel = "Reset Cover",
        )
        assertEquals(listOf(PLAYLIST_MENU_ACTION_RESET_COVER), readOnlyWithExistingCover.map { it.id })
    }

    @Test
    fun `playlist long-press context menu includes and dispatches custom cover actions only when enabled`() {
        val playlist = Playlist("device-playlist:1", remoteId, "Roadtrip", songCount = 8)
        val state = AmContextMenuState()
        val events = mutableListOf<String>()

        state.showPlaylistMenu(
            playlist = playlist,
            onPlayNow = { events += "play" },
            onShuffle = { events += "shuffle" },
            onOpenDetail = { events += "open" },
            canCustomizeCover = true,
            hasCustomCover = true,
            customCoverLabel = "自定义播放列表封面",
            resetCoverLabel = "恢复默认封面",
            onCustomizeCover = { events += "custom:${it.id}" },
            onResetCover = { events += "reset:${it.id}" },
        )

        val req = requireNotNull(state.currentRequest)
        assertEquals(
            listOf("play_playlist", "shuffle_playlist", "open_playlist", "custom_playlist_cover", "reset_playlist_cover"),
            req.actions.map { it.id },
        )
        assertEquals(listOf(0, 0, 1, 2, 2), req.actions.map { it.groupId })
        assertTrue(req.actions.last().isDestructive)

        req.actions.forEach { req.onAction(it) }
        assertEquals(
            listOf("play", "shuffle", "open", "custom:device-playlist:1", "reset:device-playlist:1"),
            events,
        )

        // When not eligible, cover actions are omitted
        val readOnlyState = AmContextMenuState()
        readOnlyState.showPlaylistMenu(
            playlist = playlist,
            onPlayNow = {},
            onShuffle = {},
            onOpenDetail = {},
            canCustomizeCover = false,
            hasCustomCover = false,
            customCoverLabel = "自定义播放列表封面",
            resetCoverLabel = "恢复默认封面",
            onCustomizeCover = {},
            onResetCover = {},
        )
        assertEquals(
            listOf("play_playlist", "shuffle_playlist", "open_playlist"),
            requireNotNull(readOnlyState.currentRequest).actions.map { it.id },
        )
    }

    @Test
    fun `artist more menu places custom photo actions in group 1 and preserves sort options cleanly`() {
        val withoutCustom = buildArtistMoreMenuActions(
            hasAlbums = true,
            canToggleFavorite = true,
            isStarred = false,
            selectedSortOrder = ArtistAlbumSortOrder.Default,
            activeTint = Color.Red,
            canCustomizePhoto = true,
            hasCustomPhoto = false,
            customPhotoLabel = "自定义歌手图片",
            resetPhotoLabel = "恢复默认歌手图片",
        )
        assertTrue(withoutCustom.any { it.id == ARTIST_MENU_ACTION_CUSTOM_PHOTO && it.groupId == 1 })
        assertFalse(withoutCustom.any { it.id == ARTIST_MENU_ACTION_RESET_PHOTO })
        val sortGroupsWithout = withoutCustom
            .filter { resolveArtistAlbumSortOrderFromMenuAction(it.id) != null }
            .map { it.groupId }
        assertEquals(listOf(2, 2, 3, 3, 3), sortGroupsWithout)

        val withCustom = buildArtistMoreMenuActions(
            hasAlbums = true,
            canToggleFavorite = true,
            isStarred = true,
            selectedSortOrder = ArtistAlbumSortOrder.TITLE_ASC,
            activeTint = Color.Red,
            canCustomizePhoto = true,
            hasCustomPhoto = true,
            customPhotoLabel = "Custom Artist Photo",
            resetPhotoLabel = "Reset Artist Photo",
        )
        val photoActions = withCustom.filter {
            it.id == ARTIST_MENU_ACTION_CUSTOM_PHOTO || it.id == ARTIST_MENU_ACTION_RESET_PHOTO
        }
        assertEquals(listOf(ARTIST_MENU_ACTION_CUSTOM_PHOTO, ARTIST_MENU_ACTION_RESET_PHOTO), photoActions.map { it.id })
        assertEquals(listOf(1, 1), photoActions.map { it.groupId })
        assertFalse(photoActions[0].isDestructive)
        assertTrue(photoActions[1].isDestructive)

        // Default call omits photo group and keeps sort groups at 1..2
        val legacyDefault = buildArtistMoreMenuActions(
            hasAlbums = true,
            canToggleFavorite = false,
            isStarred = false,
            selectedSortOrder = ArtistAlbumSortOrder.Default,
            activeTint = Color.Red,
        )
        assertFalse(legacyDefault.any { it.id == ARTIST_MENU_ACTION_CUSTOM_PHOTO })
        val legacySortGroups = legacyDefault
            .filter { resolveArtistAlbumSortOrderFromMenuAction(it.id) != null }
            .map { it.groupId }
        assertEquals(listOf(1, 1, 2, 2, 2), legacySortGroups)
    }

    @Test
    fun `artwork operations guard duplicate per-target runs, allow distinct targets, and map every feedback message`() = runBlocking {
        val job = Job(coroutineContext[Job])
        val operations = CustomArtworkOperations(CoroutineScope(coroutineContext + job))
        val gate = CompletableDeferred<Unit>()

        operations.run(CustomArtworkKind.PLAYLIST_COVER, remoteId, "pl-1", CustomArtworkOperationType.IMPORT) {
            gate.await()
        }
        var duplicateRan = false
        operations.run(CustomArtworkKind.PLAYLIST_COVER, remoteId, "pl-1", CustomArtworkOperationType.RESET) {
            duplicateRan = true
        }
        assertFalse("Duplicate operation on same target must be ignored while in-flight", duplicateRan)

        // Different entity runs concurrently without being blocked by pl-1
        var artistRan = false
        operations.run(CustomArtworkKind.ARTIST_IMAGE, remoteId, "ar-1", CustomArtworkOperationType.IMPORT) {
            artistRan = true
        }
        assertTrue(artistRan)
        val artistApplied = withTimeout(2_000L) { operations.events.first() }
        assertEquals(CustomArtworkFeedbackEvent(CustomArtworkFeedbackMessage.ARTIST_PHOTO_APPLIED, isError = false), artistApplied)

        gate.complete(Unit)
        val playlistApplied = withTimeout(2_000L) { operations.events.first() }
        assertEquals(CustomArtworkFeedbackEvent(CustomArtworkFeedbackMessage.PLAYLIST_COVER_APPLIED, isError = false), playlistApplied)

        // Error mapping: InvalidCustomArtwork, SecurityException, generic IOException
        operations.run(CustomArtworkKind.PLAYLIST_COVER, remoteId, "pl-1", CustomArtworkOperationType.IMPORT) {
            throw InvalidCustomArtwork(InvalidCustomArtworkReason.TOO_LARGE)
        }
        assertEquals(
            CustomArtworkFeedbackEvent(CustomArtworkFeedbackMessage.ERROR_TOO_LARGE, isError = true),
            withTimeout(2_000L) { operations.events.first() },
        )

        operations.run(CustomArtworkKind.ARTIST_IMAGE, remoteId, "ar-1", CustomArtworkOperationType.IMPORT) {
            throw SecurityException("denied")
        }
        assertEquals(
            CustomArtworkFeedbackEvent(CustomArtworkFeedbackMessage.ERROR_NO_PERMISSION, isError = true),
            withTimeout(2_000L) { operations.events.first() },
        )

        operations.run(CustomArtworkKind.ARTIST_IMAGE, remoteId, "ar-1", CustomArtworkOperationType.RESET) {
            throw IOException("disk error")
        }
        assertEquals(
            CustomArtworkFeedbackEvent(CustomArtworkFeedbackMessage.ERROR_ARTIST_RESET_FAILED, isError = true),
            withTimeout(2_000L) { operations.events.first() },
        )

        // Cancellation cleans up in-flight state
        operations.run(CustomArtworkKind.PLAYLIST_COVER, remoteId, "pl-2", CustomArtworkOperationType.RESET) {
            awaitCancellation()
        }
        assertTrue(operations.busyTargets.value.isNotEmpty())
        job.cancelAndJoin()
        assertTrue(operations.busyTargets.value.isEmpty())

        // Every enum value resolves to a real R.string resource
        for (msg in CustomArtworkFeedbackMessage.entries) {
            assertNotEquals(0, msg.toStringRes())
        }
    }
}
