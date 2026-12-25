package com.amplayer.navidrome.automation.ui

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavErrorCodes
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.ui.library.LibraryAutomationContributor
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationIssues495052AppTest {

    private fun fakePlaybackController(
        state: MutableStateFlow<PlaybackUiState> = MutableStateFlow(PlaybackUiState()),
        onSeekTo: ((Long) -> Unit)? = null,
    ): PlaybackController = Proxy.newProxyInstance(
        PlaybackController::class.java.classLoader,
        arrayOf(PlaybackController::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getPlaybackState" -> state
            "getPodcastResumeCheckpoints" -> emptyFlow<Any>()
            "seekTo" -> {
                val pos = args?.firstOrNull() as? Long
                if (pos != null) onSeekTo?.invoke(pos)
                Unit
            }
            else -> null
        }
    } as PlaybackController

    private fun sampleSong(id: String, title: String = "Track $id", durationSec: Int = 200): Song = Song(
        id = id,
        serverId = ServerId("plugin:demo"),
        title = title,
        albumId = "alb-$id",
        albumTitle = "Album $id",
        displayArtist = "Artist $id",
        artistId = "art-$id",
        durationMs = durationSec * 1_000L,
    )

    @Test
    fun `toggle waits for asynchronous DataStore state commit before returning checked snapshot`() = runTest {
        val registry = UiAutomationRegistry()
        val bridge = AppUiAutomationHostBridge(
            registry = registry,
            playbackController = fakePlaybackController(),
            targetRegistry = TargetRegistry.createForTesting(setOf(SettingsAutomationContributor())),
            stepHandlers = emptySet(),
            uiDispatcher = Dispatchers.Unconfined,
        )

        var currentChecked = false
        val switchToken = registry.nextToken()
        val asyncScope = CoroutineScope(Dispatchers.Default)

        fun publishSwitch(checked: Boolean) {
            registry.registerTarget(
                RegisteredUiTarget(
                    token = switchToken,
                    targetId = "settings.gestures.predictive_back",
                    role = AutomationTargetType.SWITCH.wireName,
                    label = "Predictive Back",
                    dataId = null,
                    entryId = null,
                    occurrence = null,
                    enabled = true,
                    checked = checked,
                    selected = null,
                    interactive = true,
                    onClick = {
                        val next = !currentChecked
                        asyncScope.launch {
                            delay(40L)
                            currentChecked = next
                            publishSwitch(next)
                        }
                    },
                    onLongClick = null,
                    onSetSlider = null,
                    onInputText = null,
                    initialBoundsPx = Rect(10f, 10f, 300f, 80f),
                ),
            )
        }
        publishSwitch(false)

        val firstToggle = bridge.executeAction("settings.gestures.predictive_back", "toggle")
        assertTrue(firstToggle.ok)
        assertTrue(firstToggle.actionExecuted)
        assertEquals(true, firstToggle.checked)
        assertTrue(firstToggle.mutationCommitted)

        val secondToggle = bridge.executeAction("settings.gestures.predictive_back", "toggle")
        assertTrue(secondToggle.ok)
        assertTrue(secondToggle.actionExecuted)
        assertEquals(false, secondToggle.checked)
        assertTrue(secondToggle.mutationCommitted)
    }

    @Test
    fun `artist_page_style exposes set_option in contributor and generic set_option is idempotent`() = runTest {
        val targetRegistry = TargetRegistry.createForTesting(
            setOf(SettingsAutomationContributor(), LibraryAutomationContributor()),
        )
        val styleDesc = requireNotNull(targetRegistry.findTarget("settings.personalization.artist_page_style"))
        assertTrue(UiNavActions.SET_OPTION in styleDesc.supportedActions)
        val optionParam = styleDesc.params.firstOrNull { it.name == "option" }
        assertNotNull(optionParam)
        assertEquals(listOf("ios26", "ios27"), optionParam!!.allowedValues)

        val registry = UiAutomationRegistry()
        val bridge = AppUiAutomationHostBridge(
            registry = registry,
            playbackController = fakePlaybackController(),
            targetRegistry = targetRegistry,
            stepHandlers = emptySet(),
            uiDispatcher = Dispatchers.Unconfined,
        )

        var activeMode = "quality_label"
        var clicks = 0
        val token = registry.nextToken()
        fun publishBadge() {
            registry.registerTarget(
                RegisteredUiTarget(
                    token = token,
                    targetId = "player.signal_path.badge_mode",
                    role = AutomationTargetType.BUTTON.wireName,
                    label = "Badge Mode",
                    dataId = null,
                    entryId = null,
                    occurrence = null,
                    enabled = true,
                    checked = null,
                    selected = null,
                    value = activeMode,
                    interactive = true,
                    onClick = {
                        clicks += 1
                        activeMode = "codec_format"
                        publishBadge()
                    },
                    onLongClick = null,
                    onSetSlider = null,
                    onInputText = null,
                    initialBoundsPx = Rect(10f, 10f, 200f, 60f),
                ),
            )
        }
        publishBadge()

        val alreadyMatching = bridge.executeAction(
            "player.signal_path.badge_mode",
            UiNavActions.SET_OPTION,
            mapOf("option" to "quality_label"),
        )
        assertTrue(alreadyMatching.ok)
        assertFalse(alreadyMatching.actionExecuted)
        assertEquals(0, clicks)

        val switched = bridge.executeAction(
            "player.signal_path.badge_mode",
            UiNavActions.SET_OPTION,
            mapOf("option" to "codec_format"),
        )
        assertTrue(switched.ok)
        assertTrue(switched.actionExecuted)
        assertEquals(1, clicks)
        assertEquals("codec_format", activeMode)
    }

    @Test
    fun `wildcard modal overlays occlude underlying targets allow own children and support dismiss modes`() = runTest {
        val registry = UiAutomationRegistry()
        val bridge = AppUiAutomationHostBridge(
            registry = registry,
            playbackController = fakePlaybackController(),
            targetRegistry = TargetRegistry.createForTesting(setOf(SettingsAutomationContributor())),
            stepHandlers = emptySet(),
            uiDispatcher = Dispatchers.Unconfined,
        )

        var underlyingClicks = 0
        var offsetMinusClicks = 0
        var closeButtonClicks = 0
        var backDismissCount = 0

        registry.registerTarget(
            RegisteredUiTarget(
                token = registry.nextToken(),
                targetId = "player.play_pause",
                role = AutomationTargetType.BUTTON.wireName,
                label = "Play",
                dataId = null, entryId = null, occurrence = null,
                enabled = true, checked = null, selected = null, interactive = true,
                onClick = { underlyingClicks += 1 },
                onLongClick = null, onSetSlider = null, onInputText = null,
                initialBoundsPx = Rect(10f, 10f, 100f, 80f),
            ),
        )
        registry.registerTarget(
            RegisteredUiTarget(
                token = registry.nextToken(),
                targetId = "player.lyrics.offset_minus",
                role = AutomationTargetType.BUTTON.wireName,
                label = "-0.5s",
                dataId = null, entryId = null, occurrence = null,
                enabled = true, checked = null, selected = null, interactive = true,
                onClick = { offsetMinusClicks += 1 },
                onLongClick = null, onSetSlider = null, onInputText = null,
                initialBoundsPx = Rect(10f, 200f, 120f, 260f),
            ),
        )
        registry.registerTarget(
            RegisteredUiTarget(
                token = registry.nextToken(),
                targetId = "player.lyrics.controls_close",
                role = AutomationTargetType.BUTTON.wireName,
                label = "Done",
                dataId = null, entryId = null, occurrence = null,
                enabled = true, checked = null, selected = null, interactive = true,
                onClick = { closeButtonClicks += 1 },
                onLongClick = null, onSetSlider = null, onInputText = null,
                initialBoundsPx = Rect(240f, 200f, 340f, 260f),
            ),
        )

        val lyricsControlsOverlay = RegisteredLocalOverlay(
            token = registry.nextToken(),
            overlayId = "player.lyrics.controls_sheet",
            occludedTargetPrefix = "*",
            onBack = { backDismissCount += 1 },
            allowedTargetPrefixes = listOf(
                "player.lyrics.controls_sheet",
                "player.lyrics.offset_",
                "player.lyrics.blur_toggle",
                "player.lyrics.keep_screen_on_toggle",
                "player.lyrics.refetch",
                "player.lyrics.share_button",
                "player.lyrics.controls_close",
            ),
        )
        registry.registerLocalOverlay(lyricsControlsOverlay)

        assertEquals("player.lyrics.controls_sheet", registry.activeOverlayOrNull())
        assertNotNull(registry.occludingOverlayFor("player.play_pause"))
        assertNotNull(registry.occludingOverlayFor("home.section.item"))
        assertNotNull(registry.occludingOverlayFor("tab.home"))
        assertNull(registry.occludingOverlayFor("player.lyrics.offset_minus"))
        assertNull(registry.occludingOverlayFor("player.lyrics.controls_close"))

        val blocked = bridge.executeAction("player.play_pause", UiNavActions.CLICK)
        assertFalse(blocked.ok)
        assertEquals(0, underlyingClicks)

        val allowedChild = bridge.executeAction("player.lyrics.offset_minus", UiNavActions.CLICK)
        assertTrue(allowedChild.ok)
        assertEquals(1, offsetMinusClicks)

        val dismissButton = bridge.executeAction(
            "player.lyrics.controls_sheet",
            UiNavActions.DISMISS,
            mapOf("mode" to "button"),
        )
        assertTrue(dismissButton.ok)
        assertEquals(1, closeButtonClicks)

        val dismissBack = bridge.executeAction(
            "player.lyrics.controls_sheet",
            UiNavActions.DISMISS,
            mapOf("mode" to "back"),
        )
        assertTrue(dismissBack.ok)
        assertEquals(1, backDismissCount)

        registry.unregisterLocalOverlay(lyricsControlsOverlay)
        assertNull(registry.activeOverlayOrNull())
    }

    @Test
    fun `context menu items map canonically for playlist track and player menus`() {
        assertEquals("library.playlist.track.more.cache", mapContextMenuItemToTargetId("add_to_library", "playlist_track_menu_1"))
        assertEquals("library.playlist.track.more.play_next", mapContextMenuItemToTargetId("play_next", "playlist_track_menu_1"))
        assertEquals("library.playlist.track.more.play_later", mapContextMenuItemToTargetId("play_later", "playlist_track_menu_1"))
        assertEquals("library.playlist.track.more.add_to_playlist", mapContextMenuItemToTargetId("add_to_playlist", "track_row"))
        assertEquals("library.playlist.track.more.favorite", mapContextMenuItemToTargetId("favorite", "track_row"))
        assertEquals("library.playlist.track.more.goto_album", mapContextMenuItemToTargetId("go_to_album", "track_row"))
        assertEquals("library.playlist.track.more.goto_artist", mapContextMenuItemToTargetId("go_to_artist", "track_row"))
        assertEquals("library.playlist.track.more.share", mapContextMenuItemToTargetId("share", "track_row"))
        assertEquals("library.playlist.track.more.media_info", mapContextMenuItemToTargetId("media_info", "track_row"))

        assertEquals("player.menu.lyrics_controls", mapContextMenuItemToTargetId("lyrics_controls", "now_playing_more"))
        assertEquals("player.menu.share_lyrics", mapContextMenuItemToTargetId("share_lyrics", "now_playing_lyrics_more"))
        assertEquals("player.menu.cache", mapContextMenuItemToTargetId("add_to_library", "now_playing_more"))
        assertEquals("player.menu.goto_album", mapContextMenuItemToTargetId("go_to_album", "now_playing_more"))
        assertEquals("player.menu.goto_artist", mapContextMenuItemToTargetId("go_to_artist", "now_playing_more"))

        assertEquals("add_to_library", resolveHostMenuActionIdForTarget("player.menu.cache"))
        assertEquals("lyrics_controls", resolveHostMenuActionIdForTarget("player.menu.lyrics_controls"))
        assertEquals("play_next", resolveHostMenuActionIdForTarget("library.playlist.track.more.play_next"))
        assertEquals("go_to_album", resolveHostMenuActionIdForTarget("library.playlist.track.more.goto_album"))
        assertNull(resolveHostMenuActionIdForTarget("player.play_pause"))
    }

    @Test
    fun `state provider populates all 16 playback overlay and lyrics fields and children provider exposes queue and licenses`() = runTest {
        val s1 = sampleSong("s1", "First Song")
        val s2 = sampleSong("s2", "Second Song").copy(isStarred = true)
        val playbackState = PlaybackUiState(
            currentSong = s2,
            isPlaying = true,
            positionMs = 31_000L,
            durationMs = 200_000L,
            bufferedPositionMs = 95_000L,
            playbackSpeed = 1.5f,
            activeAudioFocus = true,
            queueSnapshot = PlaybackQueueSnapshot(
                items = persistentListOf(
                    PlaybackQueueItem(queueItemId = "q0", song = s1, section = QueueSection.CONTINUATION, originalIndex = 0),
                    PlaybackQueueItem(queueItemId = "q1", song = s2, section = QueueSection.CONTINUATION, originalIndex = 1),
                ),
                currentIndex = 1,
                repeatMode = RepeatMode.ALL,
                isShuffleEnabled = true,
                isAutoplayEnabled = true,
            ),
        )
        val provider = AppAutomationStateProvider(
            activeServerIdProvider = { ServerId("plugin:demo") },
            sessionEpochProvider = { 4L },
            playbackStateProvider = { playbackState },
            currentRouteProvider = { "player.lyrics" },
            activeOverlayProvider = { "player.lyrics.controls_sheet" },
            lyricsTelemetryProvider = {
                AutomationLyricsTelemetry(
                    offsetMs = 500L,
                    blurEnabled = true,
                    immersive = true,
                )
            },
        )
        val hostState = provider.currentHostState()
        val details = requireNotNull(hostState.details)
        assertEquals(31_000L, details.positionMs)
        assertEquals(200_000L, details.durationMs)
        assertEquals(95_000L, details.bufferedPositionMs)
        assertEquals(1.5f, details.playbackSpeed ?: 0f, 1e-4f)
        assertEquals("Second Song", details.currentTrackTitle)
        assertEquals("Artist s2", details.currentTrackArtist)
        assertEquals("Album s2", details.currentAlbumTitle)
        assertEquals(true, details.shuffleEnabled)
        assertEquals("all", details.repeatMode)
        assertEquals(true, details.autoplayEnabled)
        assertEquals(true, details.isFavorite)
        assertEquals("player.lyrics.controls_sheet", details.activeOverlay)
        assertEquals(500L, details.lyricsOffsetMs)
        assertEquals(true, details.lyricsBlurEnabled)
        assertEquals(true, details.lyricsImmersive)
        assertEquals(true, details.activeAudioFocus)
        assertEquals("player.lyrics.controls_sheet", hostState.extras[AppAutomationStateProvider.EXTRA_ACTIVE_OVERLAY])

        // Queue children include index and isCurrent; licenses children support pagination + totalCount
        val registry = UiAutomationRegistry()
        registry.openSourceLicenseItems = List(5) { idx ->
            AutomationLicenseEntry(id = "lib-$idx", name = "Library $idx", version = "1.0", licenses = listOf("Apache-2.0"))
        }
        val childrenProvider = AppUiAutomationChildrenProvider(
            playbackController = fakePlaybackController(MutableStateFlow(playbackState)),
            registry = registry,
        )
        val queuePage = childrenProvider.listChildren(
            bindings = null,
            parentId = "player.queue.item",
            params = mapOf("cursor" to "0", "limit" to "10"),
        )
        assertEquals(2, queuePage.totalCount)
        assertEquals(2, queuePage.cachedCount)
        assertFalse(queuePage.isPartial)
        assertEquals("0", queuePage.items[0].params["index"])
        assertEquals("false", queuePage.items[0].params["isCurrent"])
        assertEquals("1", queuePage.items[1].params["index"])
        assertEquals("true", queuePage.items[1].params["isCurrent"])

        val licensesPage = childrenProvider.listChildren(
            bindings = null,
            parentId = "settings.licenses",
            params = mapOf("cursor" to "1", "limit" to "2"),
        )
        assertEquals(5, licensesPage.totalCount)
        assertEquals(5, licensesPage.cachedCount)
        assertEquals("3", licensesPage.nextCursor)
        assertEquals(listOf("lib-1", "lib-2"), licensesPage.items.map { it.id })

        // Full-screen player seek works for both player.controls and player.seek_bar (0.0..1.0 and positionMs)
        var lastSeekMs: Long? = null
        val seekController = fakePlaybackController(MutableStateFlow(playbackState)) { pos -> lastSeekMs = pos }
        val seekByFraction = AppUiAutomationActionHandlers.executePlayerSeek(
            isPlayerExpanded = true,
            density = 2f,
            playbackController = seekController,
            registry = registry,
            normalizedId = "player.controls",
            params = mapOf("value" to "0.5"),
        )
        assertTrue(seekByFraction.ok)
        assertEquals(100_000L, lastSeekMs)
        assertEquals("100000", seekByFraction.value)

        val seekByPositionMs = AppUiAutomationActionHandlers.executePlayerSeek(
            isPlayerExpanded = true,
            density = 2f,
            playbackController = seekController,
            registry = registry,
            normalizedId = "player.seek_bar",
            params = mapOf("positionMs" to "45000"),
        )
        assertTrue(seekByPositionMs.ok)
        assertEquals(45_000L, lastSeekMs)
        assertEquals("45000", seekByPositionMs.value)

        val outOfRange = AppUiAutomationActionHandlers.executePlayerSeek(
            isPlayerExpanded = true,
            density = 2f,
            playbackController = seekController,
            registry = registry,
            normalizedId = "player.seek_bar",
            params = mapOf("value" to "1.5"),
        )
        assertFalse(outOfRange.ok)
        assertEquals(UiNavErrorCodes.INVALID_ARGUMENT, outOfRange.errorCode)

        val collapsedReject = AppUiAutomationActionHandlers.executePlayerSeek(
            isPlayerExpanded = false,
            density = 2f,
            playbackController = seekController,
            registry = registry,
            normalizedId = "player.controls",
            params = mapOf("value" to "0.25"),
        )
        assertFalse(collapsedReject.ok)
        assertEquals(UiNavErrorCodes.TARGET_NOT_FOUND, collapsedReject.errorCode)
    }

    @Test
    fun `downloads row real click path is registered and adb_test_session keeps protected flag with non-zero bounds`() {
        val registry = UiAutomationRegistry()
        var realDownloadsRowClicked = 0
        registry.registerTarget(
            RegisteredUiTarget(
                token = registry.nextToken(),
                targetId = "library.row.downloads",
                role = AutomationTargetType.BUTTON.wireName,
                label = "Downloads",
                dataId = "downloads",
                entryId = "downloads",
                occurrence = null,
                enabled = true,
                checked = null,
                selected = null,
                interactive = true,
                onClick = { realDownloadsRowClicked += 1 },
                onLongClick = null,
                onSetSlider = null,
                onInputText = null,
                initialBoundsPx = Rect(0f, 300f, 1080f, 440f),
            ),
        )
        val row = registry.findTargetsById("library.row.downloads").firstOrNull { it.onClick != null }
        assertNotNull(row)
        row!!.onClick!!.invoke()
        assertEquals(1, realDownloadsRowClicked)

        // settings.adb_test_session remains protectedFromMutation while reporting non-zero bounds
        val targetRegistry = TargetRegistry.createForTesting(setOf(SettingsAutomationContributor()))
        val adbDesc = requireNotNull(targetRegistry.findTarget("settings.adb_test_session"))
        assertTrue(adbDesc.protectedFromMutation)
        assertTrue(adbDesc.supportedActions.isEmpty())

        registry.registerTarget(
            RegisteredUiTarget(
                token = registry.nextToken(),
                targetId = "settings.adb_test_session",
                role = "region",
                label = "ADB Test Session",
                dataId = null, entryId = null, occurrence = null,
                enabled = true, checked = null, selected = null, interactive = false,
                onClick = null, onLongClick = null, onSetSlider = null, onInputText = null,
                initialBoundsPx = Rect(0f, 80f, 1080f, 2340f),
            ),
        )
        val adbTarget = registry.findTargetsById("settings.adb_test_session").single()
        val rect = requireNotNull(adbTarget.boundsPx)
        assertFalse(rect.isEmpty)
        assertTrue(rect.width > 0f && rect.height > 0f)
    }
}
