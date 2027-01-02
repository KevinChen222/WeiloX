package com.amplayer.navidrome

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHost
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuTrigger
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.ui.AlbumDetailScreen
import com.amplayer.navidrome.ui.PlaylistDetailScreen
import com.amplayer.navidrome.ui.album.AlbumDetailCollectionActions
import com.amplayer.navidrome.ui.common.AmTrackMoreButtonDefaults
import com.amplayer.navidrome.ui.common.DetailPlaybackState
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import com.amplayer.navidrome.ui.plugin.DetailLoadStatusState
import kotlin.math.abs
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackMoreButtonAccessibilityUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun albumDetailMoreButton_semanticsOnClickTouchTapEdgeSwipeAndFontScale() {
        val albumDetail = sampleAlbumDetail(count = 16)
        var fontScale by mutableStateOf(1.0f)
        var playAlbumCalls = 0
        val playNextSongs = mutableListOf<String>()
        var menuOpenCount = 0
        val menuState = AmContextMenuState()

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
            ) {
                TrackMenuTestHost(
                    menuState = menuState,
                    onMenuOpened = { menuOpenCount += 1 },
                ) {
                    AlbumDetailScreen(
                        albumSummary = albumDetail.album,
                        albumDetail = albumDetail,
                        loadStatus = DetailLoadStatusState(isLoading = false),
                        playbackState = DetailPlaybackState(currentPlayingSongId = "sg-3", isPlaying = true),
                        onBack = {},
                        collectionActions = AlbumDetailCollectionActions(
                            onPlayAlbum = { _, _, _, _ -> playAlbumCalls += 1 },
                        ),
                        songActions = object : SongActions {
                            override fun playNext(song: Song) {
                                playNextSongs += song.id
                            }
                        },
                        handleSystemBack = false,
                    )
                }
            }
        }

        // Scroll sg-1 to top so sg-3 and sg-4 sit unobstructed below the floating top bar
        composeRule.onNodeWithTag("album_detail_list").performScrollToKey("sg-1")
        composeRule.waitForIdle()

        val tagTrack3 = "track_menu_sg-3"
        val tagTrack4 = "track_menu_sg-4"

        // 1. Semantics assertions: Role.Button, contentDescription, Click action, >= 48dp touch area at 1.0x
        composeRule.onNodeWithTag(tagTrack3)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals(AmTrackMoreButtonDefaults.DefaultContentDescription)
            .assertHasClickAction()

        val bounds1x = composeRule.onNodeWithTag(tagTrack3).getUnclippedBoundsInRoot()
        assertTrue("Expected width >= 48dp at 1.0x, got ${bounds1x.width}", bounds1x.width >= 47.5.dp)
        assertTrue("Expected height >= 48dp at 1.0x, got ${bounds1x.height}", bounds1x.height >= 47.5.dp)
        assertTrue(
            "Expected square touch target at 1.0x (${bounds1x.width} x ${bounds1x.height})",
            abs(bounds1x.width.value - bounds1x.height.value) <= 0.5f,
        )

        // 2. TalkBack / SemanticsActions.OnClick opens track 3's menu exactly once with real anchorBounds
        composeRule.onNodeWithTag(tagTrack3).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("context_menu_action_play_next").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, menuOpenCount)
        assertEquals(0, playAlbumCalls)
        val req3 = menuState.currentRequest
        assertNotNull(req3)
        assertEquals(tagTrack3, req3!!.anchorId)
        val anchor3 = req3.anchorBoundsInRoot
        assertNotNull(anchor3)
        assertTrue("Expected non-empty anchor bounds for track 3", !anchor3!!.isEmpty)

        // Selecting Play Next verifies the menu belongs to sg-3 and dismisses cleanly
        composeRule.onNodeWithTag("context_menu_action_play_next").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !menuState.isOverlayActive &&
                composeRule.onAllNodesWithTag("am_context_menu_sheet").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(listOf("sg-3"), playNextSongs)

        // 3. Real touch tap opens track 4's menu exactly once with real (distinct) anchorBounds
        composeRule.onNodeWithTag(tagTrack4).performTouchInput { click() }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("context_menu_action_play_next").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, menuOpenCount)
        assertEquals(0, playAlbumCalls)
        val req4 = menuState.currentRequest
        assertNotNull(req4)
        assertEquals(tagTrack4, req4!!.anchorId)
        val anchor4 = req4.anchorBoundsInRoot
        assertNotNull(anchor4)
        assertTrue("Expected track 4 anchor below track 3 anchor", anchor4!!.center.y > anchor3.center.y)

        composeRule.onNodeWithTag("context_menu_action_play_next").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !menuState.isOverlayActive &&
                composeRule.onAllNodesWithTag("am_context_menu_sheet").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(listOf("sg-3", "sg-4"), playNextSongs)

        // 4. Vertical swipe starting from the left inner edge of the more button must NOT trigger playback or menu
        composeRule.onNodeWithTag(tagTrack3).performTouchInput {
            swipe(
                start = Offset(x = width * 0.08f, y = centerY),
                end = Offset(x = width * 0.08f, y = centerY - 260f),
                durationMillis = 80L,
            )
        }
        composeRule.waitForIdle()
        assertEquals("Edge vertical swipe must not play track", 0, playAlbumCalls)
        assertEquals("Edge vertical swipe must not open menu", 2, menuOpenCount)
        assertNull(menuState.currentRequest)

        // 5. At fontScale = 1.5f, touch target stays >= 48dp and square without vector distortion
        composeRule.runOnIdle { fontScale = 1.5f }
        composeRule.onNodeWithTag("album_detail_list").performScrollToKey("sg-1")
        composeRule.waitForIdle()
        val bounds15x = composeRule.onNodeWithTag(tagTrack3).getUnclippedBoundsInRoot()
        assertTrue("Expected width >= 48dp at 1.5x, got ${bounds15x.width}", bounds15x.width >= 47.5.dp)
        assertTrue("Expected height >= 48dp at 1.5x, got ${bounds15x.height}", bounds15x.height >= 47.5.dp)
        assertTrue(
            "Expected square touch target at 1.5x (${bounds15x.width} x ${bounds15x.height})",
            abs(bounds15x.width.value - bounds15x.height.value) <= 0.5f,
        )
        assertEquals(bounds1x.width.value, bounds15x.width.value, 0.5f)
        assertEquals(bounds1x.height.value, bounds15x.height.value, 0.5f)
    }

    @Test
    fun playlistDetailMoreButton_splitRowSemanticsOnClickTouchTapEdgeSwipeFontScaleAndPlayingWeight() {
        val playlistDetail = samplePlaylistDetail(count = 16)
        var fontScale by mutableStateOf(1.0f)
        var playPlaylistCalls = 0
        val playNextSongs = mutableListOf<String>()
        var menuOpenCount = 0
        val menuState = AmContextMenuState()

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
            ) {
                TrackMenuTestHost(
                    menuState = menuState,
                    onMenuOpened = { menuOpenCount += 1 },
                ) {
                    PlaylistDetailScreen(
                        playlistSummary = playlistDetail.playlist,
                        playlistDetail = playlistDetail,
                        loadStatus = DetailLoadStatusState(isLoading = false),
                        playbackState = DetailPlaybackState(currentPlayingSongId = "sg-3", isPlaying = true),
                        onBack = {},
                        onPlayPlaylist = { _, _, _, _ -> playPlaylistCalls += 1 },
                        songActions = object : SongActions {
                            override fun playNext(song: Song) {
                                playNextSongs += song.id
                            }
                        },
                        handleSystemBack = false,
                    )
                }
            }
        }

        // Scroll first song to top so track index 2 (sg-3) and index 3 (sg-4) sit clearly below the pinned top bar
        composeRule.onNodeWithTag("playlist_detail_list").performScrollToKey("0_sg-1")
        composeRule.waitForIdle()

        // R2-2: Verify no text-glyph "•••" remains anywhere (replaced by crisp vector AmTrackMoreButton)
        composeRule.onAllNodesWithText("•••", useUnmergedTree = true).assertCountEquals(0)

        // R2-3: Verify playing track title uses FontWeight.SemiBold (600) while non-playing uses Normal (400)
        val playingTitleWeight = resolveFontWeight("Track 03")
        val normalTitleWeight = resolveFontWeight("Track 04")
        assertEquals(FontWeight.SemiBold, playingTitleWeight)
        assertEquals(FontWeight.Normal, normalTitleWeight)

        val tagTrack3 = "playlist_track_menu_2_sg-3"
        val tagTrack4 = "playlist_track_menu_3_sg-4"

        // 1. Semantics assertions: Role.Button, contentDescription, Click action, >= 48dp at 1.0x
        composeRule.onNodeWithTag(tagTrack3)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertContentDescriptionEquals(AmTrackMoreButtonDefaults.DefaultContentDescription)
            .assertHasClickAction()

        val bounds1x = composeRule.onNodeWithTag(tagTrack3).getUnclippedBoundsInRoot()
        assertTrue("Expected width >= 48dp at 1.0x, got ${bounds1x.width}", bounds1x.width >= 47.5.dp)
        assertTrue("Expected height >= 48dp at 1.0x, got ${bounds1x.height}", bounds1x.height >= 47.5.dp)
        assertTrue(
            "Expected square touch target at 1.0x (${bounds1x.width} x ${bounds1x.height})",
            abs(bounds1x.width.value - bounds1x.height.value) <= 0.5f,
        )

        // 2. TalkBack / SemanticsActions.OnClick opens sg-3 menu once with real anchorBounds
        composeRule.onNodeWithTag(tagTrack3).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("context_menu_action_play_next").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, menuOpenCount)
        assertEquals(0, playPlaylistCalls)
        val req3 = menuState.currentRequest
        assertNotNull(req3)
        assertEquals(tagTrack3, req3!!.anchorId)
        val anchor3 = req3.anchorBoundsInRoot
        assertNotNull("Playlist menu must use real anchorBounds instead of null/hardcoded 0.5f", anchor3)
        assertTrue(!anchor3!!.isEmpty)

        composeRule.onNodeWithTag("context_menu_action_play_next").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !menuState.isOverlayActive &&
                composeRule.onAllNodesWithTag("am_context_menu_sheet").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(listOf("sg-3"), playNextSongs)

        // 3. Touch tap on split row's AmTrackMoreButton is NOT swallowed by combinedClickable and opens sg-4 once
        composeRule.onNodeWithTag(tagTrack4).performTouchInput { click() }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("context_menu_action_play_next").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, menuOpenCount)
        assertEquals(0, playPlaylistCalls)
        val req4 = menuState.currentRequest
        assertNotNull(req4)
        assertEquals(tagTrack4, req4!!.anchorId)
        val anchor4 = req4.anchorBoundsInRoot
        assertNotNull(anchor4)
        assertTrue("Expected track 4 anchor below track 3 anchor", anchor4!!.center.y > anchor3.center.y)

        composeRule.onNodeWithTag("context_menu_action_play_next").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            !menuState.isOverlayActive &&
                composeRule.onAllNodesWithTag("am_context_menu_sheet").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(listOf("sg-3", "sg-4"), playNextSongs)

        // 4. Vertical swipe from left inner edge of the more button must NOT play the track or open menu
        composeRule.onNodeWithTag(tagTrack3).performTouchInput {
            swipe(
                start = Offset(x = width * 0.08f, y = centerY),
                end = Offset(x = width * 0.08f, y = centerY - 260f),
                durationMillis = 80L,
            )
        }
        composeRule.waitForIdle()
        assertEquals("Edge vertical swipe must not play playlist track", 0, playPlaylistCalls)
        assertEquals("Edge vertical swipe must not open menu", 2, menuOpenCount)
        assertNull(menuState.currentRequest)

        // 5. At fontScale = 1.5f, button stays >= 48dp square with zero distortion
        composeRule.runOnIdle { fontScale = 1.5f }
        composeRule.onNodeWithTag("playlist_detail_list").performScrollToKey("0_sg-1")
        composeRule.waitForIdle()
        val bounds15x = composeRule.onNodeWithTag(tagTrack3).getUnclippedBoundsInRoot()
        assertTrue("Expected width >= 48dp at 1.5x, got ${bounds15x.width}", bounds15x.width >= 47.5.dp)
        assertTrue("Expected height >= 48dp at 1.5x, got ${bounds15x.height}", bounds15x.height >= 47.5.dp)
        assertTrue(
            "Expected square touch target at 1.5x (${bounds15x.width} x ${bounds15x.height})",
            abs(bounds15x.width.value - bounds15x.height.value) <= 0.5f,
        )
        assertEquals(bounds1x.width.value, bounds15x.width.value, 0.5f)
        assertEquals(bounds1x.height.value, bounds15x.height.value, 0.5f)
    }

    @Test
    fun liquidMenuTriggerAndContextMenuTrigger_exposeEnabledAndDisabledSemantics() {
        var liquidSemanticsOpens = 0
        var liquidTouchOpens = 0
        var lastLiquidBounds: Rect? = null
        var ctxTapCount = 0
        var ctxLongPressCount = 0
        var disabledCtxTapCount = 0
        var disabledCtxLongPressCount = 0

        composeRule.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("liquid_enabled")
                            .liquidMenuTrigger(
                                enabled = true,
                                accessibilityActionLabel = "打开菜单",
                                onOpen = { bounds ->
                                    liquidSemanticsOpens += 1
                                    lastLiquidBounds = bounds
                                },
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("liquid_touch")
                            .liquidMenuTrigger(
                                enabled = true,
                                onOpen = { liquidTouchOpens += 1 },
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("liquid_disabled")
                            .liquidMenuTrigger(
                                enabled = false,
                                onOpen = { liquidSemanticsOpens += 1 },
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("ctx_enabled")
                            .amContextMenuTrigger(
                                onTap = { ctxTapCount += 1 },
                                onOpenMenu = { ctxLongPressCount += 1 },
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("ctx_disabled")
                            .amContextMenuTrigger(
                                onTap = { disabledCtxTapCount += 1 },
                                onOpenMenu = { disabledCtxLongPressCount += 1 },
                                enabled = false,
                            ),
                    )
                }
            }
        }

        // Enabled liquidMenuTrigger via SemanticsActions.OnClick opens strictly once
        composeRule.onNodeWithTag("liquid_enabled")
            .assertHasClickAction()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, liquidSemanticsOpens)
        assertNotNull(lastLiquidBounds)
        assertTrue(!lastLiquidBounds!!.isEmpty)

        // Enabled liquidMenuTrigger via real touch click opens strictly once
        composeRule.onNodeWithTag("liquid_touch")
            .assertHasClickAction()
            .performTouchInput { click() }
        composeRule.waitForIdle()
        assertEquals(1, liquidTouchOpens)

        // Disabled liquidMenuTrigger exposes disabled() and no click action
        composeRule.onNodeWithTag("liquid_disabled")
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))

        // Enabled amContextMenuTrigger exposes both OnClick and OnLongClick
        composeRule.onNodeWithTag("ctx_enabled")
            .assertHasClickAction()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("ctx_enabled")
            .performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.waitForIdle()
        assertEquals(1, ctxTapCount)
        assertEquals(1, ctxLongPressCount)

        // Disabled amContextMenuTrigger exposes disabled() and no actions
        composeRule.onNodeWithTag("ctx_disabled")
            .assertIsNotEnabled()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnLongClick))
        assertEquals(0, disabledCtxTapCount)
        assertEquals(0, disabledCtxLongPressCount)
    }

    private fun resolveFontWeight(titleText: String): FontWeight? {
        val node = composeRule.onNodeWithText(titleText, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        val action = node.config[SemanticsActions.GetTextLayoutResult].action
        action?.invoke(results)
        return results.firstOrNull()?.layoutInput?.style?.fontWeight
    }

    @Composable
    private fun TrackMenuTestHost(
        menuState: AmContextMenuState,
        onMenuOpened: () -> Unit,
        content: @Composable () -> Unit,
    ) {
        AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
            val backdrop = rememberLiquidBackdrop()
            LaunchedEffect(menuState.currentRequest) {
                if (menuState.currentRequest != null) {
                    onMenuOpened()
                }
            }
            CompositionLocalProvider(
                LocalLiquidBackdrop provides backdrop,
                LocalAmBottomChromePadding provides 0.dp,
                LocalPlaylistActions provides NoOpPlaylistActions,
            ) {
                AmContextMenuHost(
                    state = menuState,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    content()
                }
            }
        }
    }

    private object NoOpPlaylistActions : PlaylistActions {
        override fun create(serverId: ServerId) = Unit
        override fun add(songs: List<Song>) = Unit
        override fun addAlbum(album: Album) = Unit
    }

    private fun sampleSongs(count: Int): List<Song> {
        val serverId = ServerId("srv-a11y")
        return (1..count).map { idx ->
            Song(
                id = "sg-$idx",
                serverId = serverId,
                title = "Track ${idx.toString().padStart(2, '0')}",
                albumId = "alb-a11y",
                albumTitle = "Accessibility Suite",
                displayArtist = "Artist $idx",
                trackNumber = idx,
                durationMs = 195_000L,
            )
        }
    }

    private fun sampleAlbumDetail(count: Int): AlbumWithSongs {
        val serverId = ServerId("srv-a11y")
        val songs = sampleSongs(count)
        return AlbumWithSongs(
            album = Album(
                id = "alb-a11y",
                serverId = serverId,
                title = "Accessibility Suite",
                displayArtist = "Test Ensemble",
                songCount = songs.size,
                durationSec = songs.size * 195,
            ),
            songs = songs.toImmutableList(),
        )
    }

    private fun samplePlaylistDetail(count: Int): PlaylistWithSongs {
        val serverId = ServerId("srv-a11y")
        val songs = sampleSongs(count)
        return PlaylistWithSongs(
            playlist = Playlist(
                id = "pl-a11y",
                serverId = serverId,
                name = "Accessibility Playlist",
                songCount = songs.size,
                durationSec = songs.size * 195,
            ),
            songs = songs.toImmutableList(),
        )
    }
}
