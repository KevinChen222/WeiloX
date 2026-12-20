package com.amplayer.navidrome.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_WIDTH_DP
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuPreviewScrimAlpha
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.jelly.JellyZoomTransitionMath
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuVerticalPreference
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.common.formatSongRatingStars
import com.amplayer.navidrome.ui.common.formatSongRatingSubtitle
import com.amplayer.navidrome.ui.common.resolveNextSongRating
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomEditorialOverlay
import com.amplayer.navidrome.ui.navigation.computePreviewOpeningScrimAlpha
import com.amplayer.navidrome.ui.navigation.refineZoomFrameForHost
import com.amplayer.navidrome.ui.navigation.withFloatingPreviewOpening
import com.amplayer.navidrome.ui.player.NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID
import com.amplayer.navidrome.ui.player.NOW_PLAYING_GOTO_MENU_ANCHOR_GAP_DP
import com.amplayer.navidrome.ui.player.NOW_PLAYING_GOTO_MENU_WIDTH_DP
import com.amplayer.navidrome.ui.player.NOW_PLAYING_GOTO_PANEL_TEST_TAG
import com.amplayer.navidrome.ui.player.showNowPlayingGoToMenu
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppleMusicContextMenusTest {

    private val srv = ServerId("srv-test")
    private val accent = Color(0xFFFA233B)

    private fun sampleSong(
        isStarred: Boolean = false,
        albumTitle: String? = "说到爱",
    ): Song = Song(
        id = "song-1",
        serverId = srv,
        title = "可爱",
        albumId = "album-1",
        albumTitle = albumTitle,
        displayArtist = "蔡健雅",
        artistId = "artist-1",
        artists = persistentListOf(ArtistRef("artist-1", "蔡健雅")),
        coverArtId = "cov-1",
        isStarred = isStarred,
    )

    private fun sampleAlbum(
        isStarred: Boolean = false,
    ): Album = Album(
        id = "album-1",
        serverId = srv,
        title = "说到爱",
        displayArtist = "蔡健雅",
        artistId = "artist-1",
        artists = persistentListOf(ArtistRef("artist-1", "蔡健雅")),
        coverArtId = "cov-1",
        isStarred = isStarred,
    )

    @Test
    fun `buildSongMoreMenuSpec produces exact video items without radio or suggest-less`() {
        val song = sampleSong(isStarred = true)
        val spec = buildSongMoreMenuSpec(
            song = song,
            isDownloaded = true,
            accentColor = accent,
        )

        // Top 3-column quick-action row
        assertEquals(
            listOf("add_to_library", "favorite", "share"),
            spec.quickActions.map { it.id },
        )
        assertEquals(
            listOf("Saved", "Favorited", "Share"),
            spec.quickActions.map { it.label },
        )
        assertEquals(
            listOf(AmIcons.AddCircleFilled, AmIcons.StarFilled, AmIcons.ShareSquareFilled),
            spec.quickActions.map { it.icon },
        )
        assertTrue(spec.quickActions[0].isActive)
        assertEquals(accent, spec.quickActions[0].activeTint)
        assertTrue(spec.quickActions[1].isActive)
        assertEquals(accent, spec.quickActions[1].activeTint)
        assertFalse(spec.quickActions[2].isActive)

        // Vertical action list (Group 1 + Group 2)
        assertEquals(
            listOf("add_to_playlist", "go_to_album", "go_to_artist", "media_info", "share_lyrics"),
            spec.actions.map { it.id },
        )
        assertEquals(
            listOf("Add to a Playlist", "Go to Album", "Go to Artist", "View Credits", "Share Lyrics"),
            spec.actions.map { it.label },
        )
        assertEquals(
            listOf(1, 2, 2, 2, 2),
            spec.actions.map { it.groupId },
        )
        assertEquals("说到爱", spec.actions[1].subtitle)
        assertEquals("蔡健雅", spec.actions[2].subtitle)
        assertNull(spec.actions[0].subtitle)
        assertNull(spec.actions[3].subtitle)
        assertNull(spec.actions[4].subtitle)
        assertTrue(spec.actions.none { it.showChevron })

        val allLabels = (spec.quickActions + spec.actions).map { it.label }
        assertFalse("Must exclude Create Station", "Create Station" in allLabels)
        assertFalse("Must exclude Suggest Less", "Suggest Less" in allLabels)
    }

    @Test
    fun `buildSongMoreMenuSpec uses albumSubtitleFallback when song albumTitle is blank`() {
        val song = sampleSong(albumTitle = "   ")
        val spec = buildSongMoreMenuSpec(
            song = song,
            albumSubtitleFallback = "说到爱",
        )
        val goToAlbum = spec.actions.first { it.id == "go_to_album" }
        assertEquals("说到爱", goToAlbum.subtitle)
    }

    @Test
    fun `buildAlbumMoreMenuSpec produces exact video items without suggest-less`() {
        val album = sampleAlbum(isStarred = true)
        val spec = buildAlbumMoreMenuSpec(
            album = album,
            isDownloaded = false,
            accentColor = accent,
        )

        // Top 3-column quick-action row
        assertEquals(
            listOf("add_to_library", "favorite", "share"),
            spec.quickActions.map { it.id },
        )
        assertEquals(
            listOf("Save Offline", "Favorited", "Share"),
            spec.quickActions.map { it.label },
        )
        assertEquals(
            listOf(AmIcons.AddCircleFilled, AmIcons.StarFilled, AmIcons.ShareSquareFilled),
            spec.quickActions.map { it.icon },
        )
        assertFalse(spec.quickActions[0].isActive)
        assertTrue(spec.quickActions[1].isActive)
        assertEquals(accent, spec.quickActions[1].activeTint)

        // Vertical action list (Group 1 + Group 2)
        assertEquals(
            listOf("add_to_playlist", "play_next", "play_later"),
            spec.actions.map { it.id },
        )
        assertEquals(
            listOf("Add to a Playlist", "Play Next", "Play Later"),
            spec.actions.map { it.label },
        )
        assertEquals(
            listOf(1, 2, 2),
            spec.actions.map { it.groupId },
        )
        assertEquals(
            listOf(AmIcons.PlaylistAdd, AmIcons.PlayNextQueue, AmIcons.PlayLaterQueue),
            spec.actions.map { it.icon },
        )
        assertEquals("说到爱", spec.actions[2].subtitle)
        assertTrue(spec.actions.none { it.showChevron })

        val allLabels = (spec.quickActions + spec.actions).map { it.label }
        assertFalse("Must exclude Suggest Less", "Suggest Less" in allLabels)
    }

    @Test
    fun `showSongMenu opens with null header, anchor bounds, and dispatches every action`() {
        val state = AmContextMenuState()
        val song = sampleSong()
        val anchor = Rect(left = 900f, top = 1400f, right = 1008f, bottom = 1508f)
        val events = mutableListOf<String>()

        state.showSongMenu(
            song = song,
            anchorBoundsInRoot = anchor,
            anchorId = "now_playing_more_portrait",
            onToggleStar = { events += "favorite:${it.id}" },
            onDownload = { events += "download:${it.id}" },
            onShare = { events += "share:${it.id}" },
            onAddToPlaylist = { events += "playlist:${it.id}" },
            onGoToAlbum = { _, id -> events += "album:$id" },
            onGoToArtists = { _, refs -> events += "artist:${refs.first().id}" },
            onShowMediaInfo = { events += "info:${it.id}" },
            onShareLyrics = { events += "lyrics" },
            mediaInfoLabel = "查看媒体信息",
        )

        val request = requireNotNull(state.currentRequest)
        assertNull("Song menu must have no album cover header", request.header)
        assertEquals(anchor, request.anchorBoundsInRoot)
        assertEquals("now_playing_more_portrait", request.anchorId)
        assertEquals("查看媒体信息", request.actions.single { it.id == "media_info" }.label)
        val liquidAnchor = request.toLiquidMenuAnchor()
        assertEquals("now_playing_more_portrait", liquidAnchor.anchorId)
        assertEquals(0f, liquidAnchor.anchorGapDp, 1e-4f)
        assertEquals(AM_CONTEXT_MENU_WIDTH_DP, liquidAnchor.preferredWidthDp, 1e-4f)

        (request.quickActions + request.actions).forEach { request.onAction(it) }
        assertEquals(
            listOf(
                "download:song-1",
                "favorite:song-1",
                "share:song-1",
                "playlist:song-1",
                "album:album-1",
                "artist:artist-1",
                "info:song-1",
                "lyrics",
            ),
            events,
        )
    }

    @Test
    fun `media info rows include available song metadata without playback metrics`() {
        val song = sampleSong().copy(
            artists = persistentListOf(ArtistRef("artist-1", "蔡健雅"), ArtistRef("artist-2", "合作艺人")),
            albumArtists = persistentListOf(ArtistRef("artist-1", "蔡健雅")),
            composers = persistentListOf("作曲甲", "作曲乙"),
            genres = persistentListOf("流行", "民谣"),
            year = 2011,
            trackNumber = 3,
            discNumber = 2,
            durationMs = 185_200L,
            sizeBytes = 2_097_152L,
            path = "音乐/说到爱/可爱.flac",
            bitRateKbps = 960,
            samplingRateHz = 48_000,
        )

        assertEquals(
            listOf(
                "Track" to "可爱",
                "Artist" to "蔡健雅, 合作艺人",
                "Album" to "说到爱",
                "Album Artist" to "蔡健雅",
                "Composer" to "作曲甲, 作曲乙",
                "Genre" to "流行, 民谣",
                "Year" to "2011",
                "Track #" to "3",
                "Disc #" to "2",
                "Duration" to "3:05",
                "File Size" to "2.00 MB",
                "Path" to "音乐/说到爱/可爱.flac",
                "Source" to "Server Library",
            ),
            buildMediaInfoRows(song),
        )
    }

    @Test
    fun `media info rows use display artist fallbacks and the local cue source path`() {
        val sourceUri = "content://library/album.flac"
        val song = sampleSong(albumTitle = null).copy(
            serverId = ServerId("local:test"),
            artists = persistentListOf(),
            displayAlbumArtist = "专辑主艺人",
            path = LocalCuePlaybackPath(sourceUri, startMs = 5_000L, endMs = null).encode(),
        )

        assertEquals(
            listOf(
                "Track" to "可爱",
                "Artist" to "蔡健雅",
                "Album Artist" to "专辑主艺人",
                "Disc #" to "1",
                "Path" to sourceUri,
                "Source" to "Local Folder",
            ),
            buildMediaInfoRows(song),
        )
    }

    @Test
    fun `showAlbumMenu opens with null header, anchor bounds, and dispatches every action`() {
        val state = AmContextMenuState()
        val album = sampleAlbum()
        val anchor = Rect(left = 920f, top = 120f, right = 1040f, bottom = 240f)
        val events = mutableListOf<String>()

        state.showAlbumMenu(
            album = album,
            anchorBoundsInRoot = anchor,
            anchorId = "album_detail_more",
            onDownloadAlbum = { events += "download:${it.id}" },
            onToggleFavorite = { events += "favorite:${it.id}" },
            onShare = { events += "share:${it.id}" },
            onAddToPlaylist = { events += "playlist:${it.id}" },
            onPlayNext = { events += "play_next:${it.id}" },
            onPlayLater = { events += "play_later:${it.id}" },
        )

        val request = requireNotNull(state.currentRequest)
        assertNull("Album menu must have no album cover header", request.header)
        assertEquals(anchor, request.anchorBoundsInRoot)
        assertEquals("album_detail_more", request.anchorId)
        val liquidAnchor = request.toLiquidMenuAnchor()
        assertEquals("album_detail_more", liquidAnchor.anchorId)
        assertEquals(0f, liquidAnchor.anchorGapDp, 1e-4f)
        assertEquals(AM_CONTEXT_MENU_WIDTH_DP, liquidAnchor.preferredWidthDp, 1e-4f)

        (request.quickActions + request.actions).forEach { request.onAction(it) }
        assertEquals(
            listOf(
                "download:album-1",
                "favorite:album-1",
                "share:album-1",
                "playlist:album-1",
                "play_next:album-1",
                "play_later:album-1",
            ),
            events,
        )
    }

    @Test
    fun `buildAlbumMoreMenuSpec conditionally includes play_next and play_later`() {
        val album = sampleAlbum()

        val nextOnly = buildAlbumMoreMenuSpec(
            album = album,
            includePlayNext = true,
            includePlayLater = false,
        )
        assertEquals(listOf("add_to_playlist", "play_next"), nextOnly.actions.map { it.id })

        val laterOnly = buildAlbumMoreMenuSpec(
            album = album,
            includePlayNext = false,
            includePlayLater = true,
        )
        assertEquals(listOf("add_to_playlist", "play_later"), laterOnly.actions.map { it.id })

        val neither = buildAlbumMoreMenuSpec(
            album = album,
            includePlayNext = false,
            includePlayLater = false,
        )
        assertEquals(listOf("add_to_playlist"), neither.actions.map { it.id })
    }

    @Test
    fun `showAlbumMenu omits play_later when null and performs zero silent fallback to play_next`() {
        val state = AmContextMenuState()
        val album = sampleAlbum()
        val events = mutableListOf<String>()

        state.showAlbumMenu(
            album = album,
            onPlayNext = { events += "play_next:${it.id}" },
            onPlayLater = null,
            onAddToPlaylist = { events += "playlist:${it.id}" },
        )

        val request = requireNotNull(state.currentRequest)
        assertEquals(listOf("add_to_playlist", "play_next"), request.actions.map { it.id })
        assertFalse(request.actions.any { it.id == "play_later" })

        // Even a direct synthetic play_later dispatch must perform ZERO silent fallback to onPlayNext
        request.onAction(AmContextMenuAction(id = "play_later", label = "随后播放"))
        assertTrue("Expected zero silent fallback when onPlayLater is null", events.isEmpty())

        request.onAction(request.actions.single { it.id == "play_next" })
        assertEquals(listOf("play_next:album-1"), events)
    }

    @Test
    fun `showAlbumMenu omits play_next when null and omits both queue items when both are null`() {
        val album = sampleAlbum()

        val laterOnlyState = AmContextMenuState()
        val laterOnlyEvents = mutableListOf<String>()
        laterOnlyState.showAlbumMenu(
            album = album,
            onPlayNext = null,
            onPlayLater = { laterOnlyEvents += "play_later:${it.id}" },
            onAddToPlaylist = { laterOnlyEvents += "playlist:${it.id}" },
        )
        val laterOnlyRequest = requireNotNull(laterOnlyState.currentRequest)
        assertEquals(listOf("add_to_playlist", "play_later"), laterOnlyRequest.actions.map { it.id })
        laterOnlyRequest.onAction(AmContextMenuAction(id = "play_next", label = "插播"))
        assertTrue("Expected zero dispatch for null onPlayNext", laterOnlyEvents.isEmpty())
        laterOnlyRequest.onAction(laterOnlyRequest.actions.single { it.id == "play_later" })
        assertEquals(listOf("play_later:album-1"), laterOnlyEvents)

        val neitherState = AmContextMenuState()
        val neitherEvents = mutableListOf<String>()
        neitherState.showAlbumMenu(
            album = album,
            onPlayNext = null,
            onPlayLater = null,
            onAddToPlaylist = { neitherEvents += "playlist:${it.id}" },
        )
        val neitherRequest = requireNotNull(neitherState.currentRequest)
        assertEquals(listOf("add_to_playlist"), neitherRequest.actions.map { it.id })
        neitherRequest.onAction(AmContextMenuAction(id = "play_next", label = "插播"))
        neitherRequest.onAction(AmContextMenuAction(id = "play_later", label = "随后播放"))
        assertTrue("Expected zero dispatch when both callbacks are null", neitherEvents.isEmpty())
    }

    @Test
    fun `showSongMenu omits add_to_library when onDownload is null and never falls back to onPlayNext`() {
        val state = AmContextMenuState()
        val song = sampleSong()
        val events = mutableListOf<String>()

        val specWithoutAdd = buildSongMoreMenuSpec(
            song = song,
            includeAddToLibrary = false,
        )
        assertEquals(listOf("favorite", "share"), specWithoutAdd.quickActions.map { it.id })

        state.showSongMenu(
            song = song,
            onPlayNext = { events += "play_next:${it.id}" },
            onPlayLater = { events += "play_later:${it.id}" },
            showQueueActions = true,
            onDownload = null,
            onAddToPlaylist = { events += "playlist:${it.id}" },
        )

        val request = requireNotNull(state.currentRequest)
        assertEquals(listOf("favorite", "share"), request.quickActions.map { it.id })
        assertFalse(request.quickActions.any { it.id == "add_to_library" })

        // Even a direct synthetic add_to_library dispatch must NEVER fall back to onPlayNext
        request.onAction(AmContextMenuAction(id = "add_to_library", label = "添加"))
        assertTrue("Expected zero silent fallback to onPlayNext when onDownload is null", events.isEmpty())

        request.onAction(request.actions.single { it.id == "play_next" })
        request.onAction(request.actions.single { it.id == "play_later" })
        assertEquals(listOf("play_next:song-1", "play_later:song-1"), events)
    }

    @Test
    fun `showNowPlayingGoToMenu configures press-slide LiquidMenu anchor and dispatches album and multi-artist actions`() {
        val state = AmContextMenuState()
        val multiArtistSong = sampleSong().copy(
            artists = persistentListOf(
                ArtistRef("artist-1", "蔡健雅"),
                ArtistRef("artist-2", "张震岳"),
            ),
        )
        val anchor = Rect(left = 78f, top = 1480f, right = 810f, bottom = 1620f)
        val events = mutableListOf<String>()

        val shown = state.showNowPlayingGoToMenu(
            song = multiArtistSong,
            anchorBoundsInRoot = anchor,
            anchorYFraction = 0.64f,
            anchorId = NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID,
            onGoToAlbum = { _, albumId -> events += "album:$albumId" },
            onGoToArtist = { _, artistRef -> events += "artist:${artistRef.id}:${artistRef.name}" },
        )

        assertTrue(shown)
        val request = requireNotNull(state.currentRequest)
        assertNull(request.header)
        assertEquals(anchor, request.anchorBoundsInRoot)
        assertEquals(0.64f, request.anchorYFraction, 1e-4f)
        assertEquals(NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID, request.anchorId)
        assertEquals(NOW_PLAYING_GOTO_PANEL_TEST_TAG, request.panelTestTag)
        assertFalse("Title/artist text must remain visible under Go-To popover", request.hideTriggerSource)

        val liquidAnchor = request.toLiquidMenuAnchor()
        assertEquals(LiquidMenuVerticalPreference.PREFER_ABOVE, liquidAnchor.verticalPreference)
        assertEquals(NOW_PLAYING_GOTO_MENU_WIDTH_DP, liquidAnchor.preferredWidthDp, 1e-4f)
        assertEquals(NOW_PLAYING_GOTO_MENU_ANCHOR_GAP_DP, liquidAnchor.anchorGapDp, 1e-4f)
        assertFalse(liquidAnchor.hideTriggerSource)

        assertEquals(listOf("Go to Album", "Go to Artist", "Go to Artist"), request.actions.map { it.label })
        assertEquals(listOf("说到爱", "蔡健雅", "张震岳"), request.actions.map { it.subtitle })
        request.actions.forEach { request.onAction(it) }
        assertEquals(
            listOf(
                "album:album-1",
                "artist:artist-1:蔡健雅",
                "artist:artist-2:张震岳",
            ),
            events,
        )

        // Song with no albumId and no artists returns false cleanly without opening an empty menu
        val emptyState = AmContextMenuState()
        val unnavigable = sampleSong().copy(albumId = null, artistId = null, artists = persistentListOf())
        assertFalse(
            emptyState.showNowPlayingGoToMenu(
                song = unnavigable,
                anchorBoundsInRoot = anchor,
                onGoToAlbum = { _, _ -> },
                onGoToArtist = { _, _ -> },
            ),
        )
        assertNull(emptyState.currentRequest)
    }

    @Test
    fun `buildSongMoreMenuSpec includes lyrics_controls in group 2 only when showLyricsControls is true`() {
        val song = sampleSong()

        val defaultSpec = buildSongMoreMenuSpec(song = song)
        assertFalse(defaultSpec.actions.any { it.id == "lyrics_controls" })

        val lyricsSpec = buildSongMoreMenuSpec(
            song = song,
            showLyricsControls = true,
            lyricsControlsSubtitle = "Tr · Rom · +0.2s",
        )
        assertEquals(
            listOf(
                "add_to_playlist",
                "go_to_album",
                "go_to_artist",
                "media_info",
                "share_lyrics",
                "lyrics_controls",
            ),
            lyricsSpec.actions.map { it.id },
        )
        val lyricsControlsAction = lyricsSpec.actions.last()
        assertEquals("Lyrics Controls", lyricsControlsAction.label)
        assertEquals("Tr · Rom · +0.2s", lyricsControlsAction.subtitle)
        assertEquals(AmIcons.AudioTune, lyricsControlsAction.icon)
        assertEquals(2, lyricsControlsAction.groupId)
        assertFalse(lyricsControlsAction.showChevron)

        val blankSubtitleSpec = buildSongMoreMenuSpec(
            song = song,
            showLyricsControls = true,
            lyricsControlsSubtitle = "   ",
        )
        assertNull(blankSubtitleSpec.actions.last().subtitle)
    }

    @Test
    fun `showSongMenu dispatches lyrics_controls to onOpenLyricsControls`() {
        val state = AmContextMenuState()
        val song = sampleSong()
        var openedLyricsControls = 0

        state.showSongMenu(
            song = song,
            onAddToPlaylist = {},
            showLyricsControls = true,
            lyricsControlsSubtitle = "Tr · +0.1s",
            onOpenLyricsControls = { openedLyricsControls += 1 },
        )

        val request = requireNotNull(state.currentRequest)
        val action = request.actions.single { it.id == "lyrics_controls" }
        assertEquals("Lyrics Controls", action.label)
        assertEquals("Tr · +0.1s", action.subtitle)
        assertEquals(2, action.groupId)

        request.onAction(action)
        assertEquals(1, openedLyricsControls)
    }

    @Test
    fun `formatLyricsControlsSubtitle summarizes active translation, romanization, and offset`() {
        assertNull(formatLyricsControlsSubtitle(LyricsUiState()))

        val plainSyncedTrack = LyricsTrack(
            songId = "song-1",
            serverId = srv,
            lines = persistentListOf(LyricLine(startTimeMs = 1_000L, text = "Hello")),
            source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
            isSynced = true,
        )
        assertNull(
            formatLyricsControlsSubtitle(
                LyricsUiState(
                    track = plainSyncedTrack,
                    showTranslation = true,
                    showRomanization = false,
                    userOffsetMs = 0L,
                ),
            ),
        )
        assertEquals(
            "-0.3s",
            formatLyricsControlsSubtitle(
                LyricsUiState(
                    track = plainSyncedTrack,
                    showTranslation = true,
                    showRomanization = false,
                    userOffsetMs = -300L,
                ),
            ),
        )

        val bilingualTrack = plainSyncedTrack.copy(
            lines = persistentListOf(
                LyricLine(
                    startTimeMs = 1_000L,
                    text = "こんにちは",
                    translation = "你好",
                    romanization = "Konnichiwa",
                ),
            ),
        )
        assertEquals(
            "Tr · Rom · +0.2s",
            formatLyricsControlsSubtitle(
                LyricsUiState(
                    track = bilingualTrack,
                    showTranslation = true,
                    showRomanization = true,
                    userOffsetMs = 200L,
                ),
            ),
        )
        assertNull(
            formatLyricsControlsSubtitle(
                LyricsUiState(
                    track = bilingualTrack,
                    showTranslation = false,
                    showRomanization = false,
                    userOffsetMs = 0L,
                ),
            ),
        )
    }

    @Test
    fun `showNowPlayingGoToMenu tears down menu immediately on album or artist navigation while normal dismiss stays animated`() {
        val state = AmContextMenuState()
        val song = sampleSong()
        val anchor = Rect(left = 78f, top = 1480f, right = 810f, bottom = 1620f)
        val navigated = mutableListOf<String>()

        assertTrue(
            state.showNowPlayingGoToMenu(
                song = song,
                anchorBoundsInRoot = anchor,
                anchorId = NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID,
                onGoToAlbum = { _, albumId -> navigated += "album:$albumId" },
                onGoToArtist = { _, artistRef -> navigated += "artist:${artistRef.id}" },
            ),
        )

        // Normal dismiss (tapping outside): keeps overlay mounted for absorb-back animation
        state.dismiss()
        assertFalse(state.isVisible)
        assertTrue(state.isOverlayActive)
        assertEquals(0L, state.immediateDismissEpoch)

        // Re-open and commit "前往专辑": must immediately tear down overlay (no stray capsule over Homepage)
        assertTrue(
            state.showNowPlayingGoToMenu(
                song = song,
                anchorBoundsInRoot = anchor,
                anchorId = NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID,
                onGoToAlbum = { _, albumId -> navigated += "album:$albumId" },
                onGoToArtist = { _, artistRef -> navigated += "artist:${artistRef.id}" },
            ),
        )
        val albumRequest = requireNotNull(state.currentRequest)
        albumRequest.onAction(albumRequest.actions.first { it.id == "goto_album" })
        assertEquals(listOf("album:album-1"), navigated)
        assertNull(state.currentRequest)
        assertFalse(state.isVisible)
        assertFalse(state.isOverlayActive)
        assertEquals(1L, state.immediateDismissEpoch)

        // Re-open and commit "前往艺人": also immediately tears down overlay
        assertTrue(
            state.showNowPlayingGoToMenu(
                song = song,
                anchorBoundsInRoot = anchor,
                anchorId = NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID,
                onGoToAlbum = { _, albumId -> navigated += "album:$albumId" },
                onGoToArtist = { _, artistRef -> navigated += "artist:${artistRef.id}" },
            ),
        )
        val artistRequest = requireNotNull(state.currentRequest)
        artistRequest.onAction(artistRequest.actions.first { it.id.startsWith("goto_artist_") })
        assertEquals(listOf("album:album-1", "artist:artist-1"), navigated)
        assertNull(state.currentRequest)
        assertFalse(state.isOverlayActive)
        assertEquals(2L, state.immediateDismissEpoch)
    }

    @Test
    fun `showSongMenu places playSingleSongOnly immediately above add_to_playlist and dispatches it`() {
        val state = AmContextMenuState()
        val song = sampleSong()
        val events = mutableListOf<String>()

        state.showSongMenu(
            song = song,
            onPlaySingleSongOnly = { events += "play_single:${it.id}" },
            onAddToPlaylist = { events += "playlist:${it.id}" },
        )

        val request = requireNotNull(state.currentRequest)
        val actionIds = request.actions.map { it.id }
        val playSingleIdx = actionIds.indexOf("play_single_song_only")
        val addToPlaylistIdx = actionIds.indexOf("add_to_playlist")
        assertTrue("play_single_song_only must be present", playSingleIdx >= 0)
        assertEquals(
            "play_single_song_only must sit immediately above add_to_playlist",
            addToPlaylistIdx - 1,
            playSingleIdx,
        )
        val playSingleAction = request.actions[playSingleIdx]
        assertEquals("Play Song", playSingleAction.label)
        assertEquals(AmIcons.Play, playSingleAction.icon)
        assertEquals(1, playSingleAction.groupId)

        request.onAction(playSingleAction)
        assertEquals(listOf("play_single:song-1"), events)
    }

    @Test
    fun `showSongMenu prepends leadingActions at index 0 and dispatches to onLeadingAction`() {
        val state = AmContextMenuState()
        val song = sampleSong()
        val dispatched = mutableListOf<String>()
        val leadingAction = AmContextMenuAction(
            id = "daily_reco_not_interested",
            label = "不感兴趣",
            icon = AmIcons.Close,
            groupId = 0,
        )

        state.showSongMenu(
            song = song,
            onAddToPlaylist = { dispatched += "playlist:${it.id}" },
            leadingActions = listOf(leadingAction),
            onLeadingAction = { dispatched += "leading:${it.id}" },
        )

        val request = requireNotNull(state.currentRequest)
        assertEquals(leadingAction, request.actions.first())
        assertEquals("add_to_playlist", request.actions[1].id)

        request.onAction(leadingAction)
        request.onAction(request.actions[1])
        assertEquals(
            listOf("leading:daily_reco_not_interested", "playlist:song-1"),
            dispatched,
        )
    }

    @Test
    fun `unfavorited song and album menus use outline star and unified favorite copy`() {
        val songSpec = buildSongMoreMenuSpec(song = sampleSong(isStarred = false), isDownloaded = false, accentColor = accent)
        val songFav = songSpec.quickActions.single { it.id == "favorite" }
        assertEquals("Favorite", songFav.label)
        assertEquals(AmIcons.StarOutline, songFav.icon)
        assertFalse(songFav.isActive)
        val songOffline = songSpec.quickActions.single { it.id == "add_to_library" }
        assertEquals("Save Offline", songOffline.label)
        assertFalse(songOffline.isActive)

        val albumSpec = buildAlbumMoreMenuSpec(album = sampleAlbum(isStarred = false), isDownloaded = true, accentColor = accent)
        val albumFav = albumSpec.quickActions.single { it.id == "favorite" }
        assertEquals("Favorite", albumFav.label)
        assertEquals(AmIcons.StarOutline, albumFav.icon)
        assertFalse(albumFav.isActive)
        val albumOffline = albumSpec.quickActions.single { it.id == "add_to_library" }
        assertEquals("Saved", albumOffline.label)
        assertTrue(albumOffline.isActive)
    }

    @Test
    fun `showFavoriteArtistMenu renders star icon by starred state and dispatches open and unstar`() {
        val state = AmContextMenuState()
        val starredArtist = Artist(
            id = "artist-1",
            serverId = srv,
            name = "蔡健雅",
            albumCount = 6,
            isStarred = true,
        )
        val events = mutableListOf<String>()

        state.showFavoriteArtistMenu(
            artist = starredArtist,
            activeTint = accent,
            onOpenArtist = { events += "open:${it.id}" },
            onToggleFavorite = { events += "toggle:${it.id}" },
        )

        val request = requireNotNull(state.currentRequest)
        assertEquals(
            listOf(FAVORITE_ARTIST_ACTION_OPEN, FAVORITE_ARTIST_ACTION_TOGGLE_STAR),
            request.actions.map { it.id },
        )
        val toggleAction = request.actions.single { it.id == FAVORITE_ARTIST_ACTION_TOGGLE_STAR }
        assertEquals("Remove from Favorites", toggleAction.label)
        assertEquals(AmIcons.StarFilled, toggleAction.icon)
        assertTrue(toggleAction.isActive)

        request.actions.forEach(request.onAction)
        assertEquals(listOf("open:artist-1", "toggle:artist-1"), events)

        val unstarredActions = buildFavoriteArtistMenuActions(isStarred = false, activeTint = accent)
        val unstarredToggle = unstarredActions.single { it.id == FAVORITE_ARTIST_ACTION_TOGGLE_STAR }
        assertEquals("Favorite", unstarredToggle.label)
        assertEquals(AmIcons.StarOutline, unstarredToggle.icon)
        assertFalse(unstarredToggle.isActive)
    }

    @Test
    fun `showAlbumMenu forwards previewCard to albumPreview and defaults to null`() {
        val album = sampleAlbum()
        val anchor = Rect(left = 48f, top = 320f, right = 480f, bottom = 752f)
        val livePreviewArtwork = Rect(left = 180f, top = 420f, right = 780f, bottom = 1020f)
        val coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400)
        var previewClicked = 0
        var receivedArtworkRect: Rect? = null
        val preview = AmContextMenuAlbumPreview(
            title = album.title,
            subtitle = album.displayArtist,
            coverRequest = coverRequest,
            sourceArtworkBoundsInRoot = anchor,
            sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
            onPreviewClick = { liveRect ->
                previewClicked += 1
                receivedArtworkRect = liveRect
                true
            },
        )

        val previewState = AmContextMenuState()
        previewState.showAlbumMenu(
            album = album,
            anchorBoundsInRoot = anchor,
            previewCard = preview,
            onAddToPlaylist = {},
        )
        val previewRequest = requireNotNull(previewState.currentRequest)
        assertEquals(preview, previewRequest.albumPreview)
        assertEquals(album.title, previewRequest.albumPreview?.title)
        assertEquals(album.displayArtist, previewRequest.albumPreview?.subtitle)
        assertEquals(coverRequest, previewRequest.albumPreview?.coverRequest)
        assertEquals(anchor, previewRequest.albumPreview?.sourceArtworkBoundsInRoot)
        assertEquals(AmArtworkRadii.GridCardDp, previewRequest.albumPreview?.sourceCornerRadiusDp ?: -1f, 1e-4f)
        assertEquals(true, previewRequest.albumPreview?.onPreviewClick?.invoke(livePreviewArtwork))
        assertEquals(1, previewClicked)
        assertEquals(livePreviewArtwork, receivedArtworkRect)

        val defaultState = AmContextMenuState()
        defaultState.showAlbumMenu(
            album = album,
            anchorBoundsInRoot = anchor,
            onAddToPlaylist = {},
        )
        assertNull(
            "Omitted previewCard must keep albumPreview null for Cover-mode button menus",
            requireNotNull(defaultState.currentRequest).albumPreview,
        )

        val explicitNullState = AmContextMenuState()
        explicitNullState.showAlbumMenu(
            album = album,
            anchorBoundsInRoot = anchor,
            previewCard = null,
            onAddToPlaylist = {},
        )
        assertNull(
            "Explicit previewCard = null must keep albumPreview null",
            requireNotNull(explicitNullState.currentRequest).albumPreview,
        )
    }

    @Test
    fun `floating preview zoom handoff preserves return grid anchor and carries Frame-0 scrim seamlessly`() {
        val gridCellRect = Rect(left = 560f, top = 1820f, right = 1020f, bottom = 2280f)
        val gridVisibleRect = Rect(left = 560f, top = 1820f, right = 1020f, bottom = 2200f)
        val liftedPreviewArtRect = Rect(left = 240f, top = 460f, right = 840f, bottom = 1060f)
        val editorial = AlbumZoomEditorialOverlay(
            genreLabel = "精选专辑",
            title = "说到爱",
            subtitle = "蔡健雅",
        )
        val baseAnchor = AlbumZoomAnchor(
            sourceKey = "home_hero_album-1",
            boundsInRoot = gridCellRect,
            cornerRadiusDp = AmArtworkRadii.HeroCardDp,
            visibleBoundsInRoot = gridVisibleRect,
            editorialOverlay = editorial,
        )

        val handoffAnchor = baseAnchor.withFloatingPreviewOpening(
            liveArtworkBoundsInRoot = liftedPreviewArtRect,
            cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
            scrimAlpha = resolveAmContextMenuPreviewScrimAlpha(isDarkSurface = true),
        )
        // Opening origin points at lifted floating preview artwork; return slot stays on original grid card.
        assertEquals(liftedPreviewArtRect, handoffAnchor.openingBoundsInRoot)
        assertEquals(AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP, handoffAnchor.openingCornerRadiusDp ?: -1f, 1e-4f)
        assertEquals(0.46f, handoffAnchor.openingScrimAlpha ?: -1f, 1e-4f)
        assertEquals(baseAnchor.sourceKey, handoffAnchor.sourceKey)
        assertEquals(gridCellRect, handoffAnchor.boundsInRoot)
        assertEquals(AmArtworkRadii.HeroCardDp, handoffAnchor.cornerRadiusDp, 1e-4f)
        assertEquals(gridVisibleRect, handoffAnchor.visibleBoundsInRoot)
        assertEquals(editorial, handoffAnchor.editorialOverlay)

        // Empty preview bounds are safely ignored without clobbering base anchor.
        assertEquals(baseAnchor, baseAnchor.withFloatingPreviewOpening(Rect.Zero))

        // Frame 0 scrim matches context menu dim scrim 1:1 and suppresses Hero editorial overlay during OPENING.
        val fullRect = Rect(0f, 0f, 1080f, 2400f)
        val heroRect = Rect(174f, 342f, 906f, 1074f)
        val rawOpenFrame0 = JellyZoomTransitionMath.computeFrame(
            rawProgress = 0f,
            offsetPx = Offset.Zero,
            phase = JellyZoomPhase.OPENING,
            sourceArtworkRect = liftedPreviewArtRect,
            fullViewportRect = fullRect,
            targetHeroArtworkRect = heroRect,
            sourceCornerDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
            screenCornerRadiusPx = 108f,
            densityPxPerDp = 3f,
        )
        val refinedOpenFrame0 = refineZoomFrameForHost(
            baseFrame = rawOpenFrame0,
            phase = JellyZoomPhase.OPENING,
            rawProgress = 0f,
            offsetPx = Offset.Zero,
            sourceRect = liftedPreviewArtRect,
            heroRect = heroRect,
            fullRect = fullRect,
            closingOriginRect = null,
            closingOriginCornerPx = null,
            sourceCornerDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
            targetHeroCornerDp = JellyZoomTransitionMath.DEFAULT_HERO_CORNER_DP,
            densityPxPerDp = 3f,
            settledHandoffLatched = false,
            isHandingOffToNavPush = false,
            isOpeningFromFloatingPreview = true,
            openingScrimAlpha = 0.46f,
        )
        assertEquals(liftedPreviewArtRect, refinedOpenFrame0.artworkRect)
        assertEquals(0.46f, refinedOpenFrame0.backdropScrimAlpha, 1e-4f)
        assertEquals(0f, refinedOpenFrame0.sourceOverlayAlpha, 1e-4f)
        assertEquals(0.34f, computePreviewOpeningScrimAlpha(1f, 0.46f, 0.34f), 1e-4f)
    }

    @Test
    fun `buildSongMoreMenuSpec includes rate_song in group 1 with star subtitle when showRating is true`() {
        val unratedSpec = buildSongMoreMenuSpec(
            song = sampleSong().copy(userRating = null),
            showRating = true,
        )
        val unratedAction = unratedSpec.actions.single { it.id == "rate_song" }
        assertEquals("Rate Song", unratedAction.label)
        assertEquals("Not Rated", unratedAction.subtitle)
        assertEquals(AmIcons.StarOutline, unratedAction.icon)
        assertEquals(1, unratedAction.groupId)
        assertFalse(unratedAction.showChevron)

        val ratedSpec = buildSongMoreMenuSpec(
            song = sampleSong().copy(userRating = 4),
            showRating = true,
        )
        val ratedAction = ratedSpec.actions.single { it.id == "rate_song" }
        assertEquals("★★★★☆", ratedAction.subtitle)
        assertEquals(AmIcons.StarFilled, ratedAction.icon)
        assertEquals(1, ratedAction.groupId)

        assertEquals("★☆☆☆☆", formatSongRatingStars(1))
        assertEquals("★★★★★", formatSongRatingStars(5))
        assertEquals("", formatSongRatingStars(null))
        assertEquals("Not Rated", formatSongRatingSubtitle(null))
        assertEquals("★★★☆☆", formatSongRatingSubtitle(3))
        assertEquals(0, resolveNextSongRating(currentRating = 4, tappedStar = 4))
        assertEquals(5, resolveNextSongRating(currentRating = 4, tappedStar = 5))
        assertEquals(3, resolveNextSongRating(currentRating = null, tappedStar = 3))
    }

    @Test
    fun `showSongMenu includes rate_song when onRateSong is provided and dispatches it`() {
        val state = AmContextMenuState()
        val song = sampleSong().copy(userRating = 3)
        val ratedSongs = mutableListOf<String>()

        state.showSongMenu(
            song = song,
            onAddToPlaylist = {},
            onRateSong = { ratedSongs += it.id },
        )

        val request = requireNotNull(state.currentRequest)
        val rateAction = request.actions.single { it.id == "rate_song" }
        assertEquals("Rate Song", rateAction.label)
        assertEquals("★★★☆☆", rateAction.subtitle)
        assertEquals(1, rateAction.groupId)

        request.onAction(rateAction)
        assertEquals(listOf("song-1"), ratedSongs)
    }

    @Test
    fun `showPlaylistMenu and detail more menu expose and dispatch share action when enabled`() {
        val state = AmContextMenuState()
        val playlist = com.amplayer.navidrome.core.model.Playlist(
            id = "pl-1",
            serverId = srv,
            name = "Late Night Mix",
            songCount = 12,
        )
        val sharedPlaylists = mutableListOf<String>()

        state.showPlaylistMenu(
            playlist = playlist,
            onPlayNow = {},
            onShuffle = {},
            onOpenDetail = {},
            onShare = { sharedPlaylists += it.id },
        )

        val request = requireNotNull(state.currentRequest)
        val shareAction = request.actions.single { it.id == "share_playlist" }
        assertEquals(1, shareAction.groupId)
        request.onAction(shareAction)
        assertEquals(listOf("pl-1"), sharedPlaylists)

        val detailActions = buildPlaylistDetailMoreMenuActions(
            hasSongs = true,
            canCustomizeCover = false,
            hasCustomCover = false,
            customCoverLabel = "Cover",
            resetCoverLabel = "Reset",
            includeShare = true,
            shareLabel = "Share",
        )
        assertTrue(detailActions.any { it.id == PLAYLIST_MENU_ACTION_SHARE && it.groupId == 1 })
    }

    @Test
    fun `buildSongMoreMenuSpec supports custom saveOfflineLabel for Now Playing while keeping download action`() {
        val song = sampleSong()
        val nowPlayingSpec = buildSongMoreMenuSpec(
            song = song,
            isDownloaded = false,
            saveOfflineLabel = "缓存",
        )
        val offlineAction = nowPlayingSpec.quickActions.single { it.id == "add_to_library" }
        assertEquals("缓存", offlineAction.label)
        assertFalse(offlineAction.isActive)

        val downloadedSpec = buildSongMoreMenuSpec(
            song = song,
            isDownloaded = true,
            saveOfflineLabel = "缓存",
        )
        assertEquals("Saved", downloadedSpec.quickActions.single { it.id == "add_to_library" }.label)

        val defaultSpec = buildSongMoreMenuSpec(
            song = song,
            isDownloaded = false,
        )
        assertEquals("Save Offline", defaultSpec.quickActions.single { it.id == "add_to_library" }.label)
    }
}
