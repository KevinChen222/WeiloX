package com.amplayer.navidrome

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.lyrics.ui.NowPlayingLyricsSlot
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.ui.player.NowPlayingDetailPanelStack
import com.amplayer.navidrome.ui.player.NowPlayingDetailSwitchMath
import com.amplayer.navidrome.ui.player.NowPlayingQueueView
import com.amplayer.navidrome.ui.player.resolveLyricsPanelVisible
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NowPlayingDetailPanelUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun compactLayoutTransitionsLyricsQueueLyricsAndPreservesUnmergedLyricsTags() {
        var targetPanel by mutableStateOf(NowPlayingDetailSwitchMath.Panel.LYRICS)
        var lyricsContainerTaps = 0
        val samplePlayback = samplePlaybackState()
        val sampleLyrics = sampleLyricsState(samplePlayback.currentSong!!)

        composeRule.setContent {
            PanelTestHost {
                val progress = remember {
                    Animatable(NowPlayingDetailSwitchMath.targetProgressFor(targetPanel))
                }
                LaunchedEffect(targetPanel) {
                    progress.animateTo(
                        targetValue = NowPlayingDetailSwitchMath.targetProgressFor(targetPanel),
                        animationSpec = spring(
                            dampingRatio = NowPlayingDetailSwitchMath.SWITCH_SPRING_DAMPING,
                            stiffness = NowPlayingDetailSwitchMath.SWITCH_SPRING_STIFFNESS,
                            visibilityThreshold = 0.0005f,
                        ),
                    )
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    NowPlayingDetailPanelStack(
                        targetPanel = targetPanel,
                        detailProgressProvider = { progress.value },
                        modifier = Modifier.fillMaxSize(),
                        queueContent = {
                            NowPlayingQueueView(
                                playbackState = samplePlayback,
                                recentHistory = persistentListOf(),
                                showHistorySection = false,
                                onToggleHistory = {},
                                onToggleShuffle = {},
                                onCycleRepeatMode = {},
                                onToggleAutoplay = {},
                                onSkipToQueueIndex = {},
                                onRemoveQueueItem = {},
                                onMoveQueueItem = { _, _ -> },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 24.dp)
                                    .padding(bottom = 148.dp),
                            )
                        },
                        lyricsContent = {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerInput(Unit) {
                                        detectTapGestures(onTap = { lyricsContainerTaps += 1 })
                                    },
                            ) {
                                NowPlayingLyricsSlot(
                                    lyricsState = sampleLyrics,
                                    isPlaying = false,
                                    positionProvider = { 1_000L },
                                    isExpandedLayout = false,
                                    showInternalBottomControls = false,
                                    isActive = targetPanel == NowPlayingDetailSwitchMath.Panel.LYRICS,
                                    onSeekTo = {},
                                    onToggleTranslation = {},
                                    onToggleRomanization = {},
                                    onAdjustOffsetMs = {},
                                    onResetOffsetMs = {},
                                    onRetryFetch = {},
                                    onOpenShareSheet = {},
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        },
                    )
                }
            }
        }

        // Initial Lyrics state: Lyrics + unmerged child line tag mounted, Queue unmounted.
        composeRule.onNodeWithTag("apple_music_lyrics_view").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_line_0").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_queue_mode_bar").assertDoesNotExist()

        // Switch Lyrics -> Queue
        composeRule.runOnIdle { targetPanel = NowPlayingDetailSwitchMath.Panel.QUEUE }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("now_playing_queue_mode_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("apple_music_lyrics_view").assertDoesNotExist()

        // Switch Queue -> Lyrics
        composeRule.runOnIdle { targetPanel = NowPlayingDetailSwitchMath.Panel.LYRICS }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("apple_music_lyrics_view").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_line_0").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_queue_mode_bar").assertDoesNotExist()
        assertEquals(0, lyricsContainerTaps)
    }

    @Test
    fun wideLayoutTransitionsQueueLyricsQueueCleanly() {
        var targetPanel by mutableStateOf(NowPlayingDetailSwitchMath.Panel.QUEUE)
        val samplePlayback = samplePlaybackState()
        val sampleLyrics = sampleLyricsState(samplePlayback.currentSong!!)

        composeRule.setContent {
            PanelTestHost {
                val progress = remember {
                    Animatable(NowPlayingDetailSwitchMath.targetProgressFor(targetPanel))
                }
                LaunchedEffect(targetPanel) {
                    progress.animateTo(
                        targetValue = NowPlayingDetailSwitchMath.targetProgressFor(targetPanel),
                        animationSpec = spring(
                            dampingRatio = NowPlayingDetailSwitchMath.SWITCH_SPRING_DAMPING,
                            stiffness = NowPlayingDetailSwitchMath.SWITCH_SPRING_STIFFNESS,
                            visibilityThreshold = 0.0005f,
                        ),
                    )
                }

                Row(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.weight(0.46f).fillMaxHeight())
                    NowPlayingDetailPanelStack(
                        targetPanel = targetPanel,
                        detailProgressProvider = { progress.value },
                        modifier = Modifier
                            .weight(0.54f)
                            .fillMaxHeight(),
                        queueContent = {
                            NowPlayingQueueView(
                                playbackState = samplePlayback,
                                recentHistory = persistentListOf(),
                                showHistorySection = false,
                                onToggleHistory = {},
                                onToggleShuffle = {},
                                onCycleRepeatMode = {},
                                onToggleAutoplay = {},
                                onSkipToQueueIndex = {},
                                onRemoveQueueItem = {},
                                onMoveQueueItem = { _, _ -> },
                                modifier = Modifier.fillMaxSize(),
                            )
                        },
                        lyricsContent = {
                            NowPlayingLyricsSlot(
                                lyricsState = sampleLyrics,
                                isPlaying = false,
                                positionProvider = { 1_000L },
                                isExpandedLayout = true,
                                showInternalBottomControls = false,
                                isActive = targetPanel == NowPlayingDetailSwitchMath.Panel.LYRICS,
                                onSeekTo = {},
                                onToggleTranslation = {},
                                onToggleRomanization = {},
                                onAdjustOffsetMs = {},
                                onResetOffsetMs = {},
                                onRetryFetch = {},
                                onOpenShareSheet = {},
                                modifier = Modifier.fillMaxSize(),
                            )
                        },
                    )
                }
            }
        }

        // Initial Queue state
        composeRule.onNodeWithTag("now_playing_queue_mode_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("apple_music_lyrics_view").assertDoesNotExist()

        // Switch Queue -> Lyrics
        composeRule.runOnIdle { targetPanel = NowPlayingDetailSwitchMath.Panel.LYRICS }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("apple_music_lyrics_view").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_queue_mode_bar").assertDoesNotExist()

        // Switch Lyrics -> Queue
        composeRule.runOnIdle { targetPanel = NowPlayingDetailSwitchMath.Panel.QUEUE }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("now_playing_queue_mode_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("apple_music_lyrics_view").assertDoesNotExist()
    }

    @Test
    fun outgoingPanelBlocksClicksAndMidTransitionReversalFlipsTargetInteractivity() {
        var targetPanel by mutableStateOf(NowPlayingDetailSwitchMath.Panel.LYRICS)
        var progress by mutableFloatStateOf(0f)
        var lyricsClicks = 0
        var queueClicks = 0

        composeRule.setContent {
            PanelTestHost {
                NowPlayingDetailPanelStack(
                    targetPanel = targetPanel,
                    detailProgressProvider = { progress },
                    modifier = Modifier.size(width = 320.dp, height = 400.dp),
                    lyricsContent = {
                        // Top region only, so transparent bottom whitespace never covers Queue's button.
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .size(width = 200.dp, height = 80.dp)
                                .testTag("lyrics_panel_action")
                                .clickable { lyricsClicks += 1 },
                        ) {
                            Text("Lyrics Action")
                        }
                    },
                    queueContent = {
                        // Bottom region only, so transparent top whitespace never covers Lyrics' button.
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .size(width = 200.dp, height = 80.dp)
                                .testTag("queue_panel_action")
                                .clickable { queueClicks += 1 },
                        ) {
                            Text("Queue Action")
                        }
                    },
                )
            }
        }

        // Settled on Lyrics (p = 0f): only Lyrics is mounted and clickable.
        composeRule.onNodeWithTag("lyrics_panel_action").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("queue_panel_action").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(1, lyricsClicks)
            assertEquals(0, queueClicks)
        }

        // Mid-transition LYRICS -> QUEUE at p = 0.5f: both mounted, outgoing Lyrics must block clicks,
        // while incoming Queue receives clicks.
        composeRule.runOnIdle {
            targetPanel = NowPlayingDetailSwitchMath.Panel.QUEUE
            progress = 0.5f
        }
        composeRule.onNodeWithTag("lyrics_panel_action").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("queue_panel_action").assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertEquals("Outgoing Lyrics must not receive clicks", 1, lyricsClicks)
            assertEquals("Incoming Queue must receive clicks", 1, queueClicks)
        }

        // Mid-transition reversal back to LYRICS at p = 0.5f: target/outgoing roles flip immediately.
        composeRule.runOnIdle {
            targetPanel = NowPlayingDetailSwitchMath.Panel.LYRICS
        }
        composeRule.onNodeWithTag("queue_panel_action").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("lyrics_panel_action").assertIsDisplayed().performClick()
        composeRule.runOnIdle {
            assertEquals("Outgoing Queue must not receive clicks after reversal", 1, queueClicks)
            assertEquals("Incoming Lyrics must receive clicks after reversal", 2, lyricsClicks)
        }

        // Crossing QUEUE_MOUNT_THRESHOLD (0.004f) unmounts outgoing Queue cleanly.
        composeRule.runOnIdle {
            progress = NowPlayingDetailSwitchMath.QUEUE_MOUNT_THRESHOLD
        }
        composeRule.onNodeWithTag("queue_panel_action").assertDoesNotExist()
        composeRule.onNodeWithTag("lyrics_panel_action").assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(3, lyricsClicks) }
    }

    @Test
    fun midTransitionProgressUpdatesDoNotRecomposeMountedPanels() {
        var progress by mutableFloatStateOf(0.5f)
        var lyricsCompositions = 0
        var queueCompositions = 0

        composeRule.setContent {
            PanelTestHost {
                NowPlayingDetailPanelStack(
                    targetPanel = NowPlayingDetailSwitchMath.Panel.QUEUE,
                    detailProgressProvider = { progress },
                    modifier = Modifier.size(width = 320.dp, height = 400.dp),
                    lyricsContent = {
                        SideEffect { lyricsCompositions += 1 }
                        Box(modifier = Modifier.fillMaxSize().testTag("recomp_lyrics"))
                    },
                    queueContent = {
                        SideEffect { queueCompositions += 1 }
                        Box(modifier = Modifier.fillMaxSize().testTag("recomp_queue"))
                    },
                )
            }
        }

        val initialLyrics = composeRule.runOnIdle { lyricsCompositions }
        val initialQueue = composeRule.runOnIdle { queueCompositions }
        assertTrue(initialLyrics >= 1)
        assertTrue(initialQueue >= 1)

        // Sweep progress within (QUEUE_MOUNT_THRESHOLD, LYRICS_UNMOUNT_THRESHOLD):
        // must drive graphicsLayer only with zero panel recompositions.
        for (p in listOf(0.1f, 0.25f, 0.5f, 0.75f, 0.9f)) {
            composeRule.runOnIdle { progress = p }
            composeRule.waitForIdle()
        }

        composeRule.runOnIdle {
            assertEquals(initialLyrics, lyricsCompositions)
            assertEquals(initialQueue, queueCompositions)
        }
    }

    @Test
    fun queueRemoveActionFiresExactlyOnceWithoutDuplication() {
        var targetPanel by mutableStateOf(NowPlayingDetailSwitchMath.Panel.LYRICS)
        val removedIds = mutableListOf<String>()
        val samplePlayback = samplePlaybackState()
        val sampleLyrics = sampleLyricsState(samplePlayback.currentSong!!)

        composeRule.setContent {
            PanelTestHost {
                val progress = remember {
                    Animatable(NowPlayingDetailSwitchMath.targetProgressFor(targetPanel))
                }
                LaunchedEffect(targetPanel) {
                    progress.animateTo(
                        targetValue = NowPlayingDetailSwitchMath.targetProgressFor(targetPanel),
                        animationSpec = spring(
                            dampingRatio = NowPlayingDetailSwitchMath.SWITCH_SPRING_DAMPING,
                            stiffness = NowPlayingDetailSwitchMath.SWITCH_SPRING_STIFFNESS,
                            visibilityThreshold = 0.0005f,
                        ),
                    )
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    NowPlayingDetailPanelStack(
                        targetPanel = targetPanel,
                        detailProgressProvider = { progress.value },
                        modifier = Modifier.fillMaxSize(),
                        queueContent = {
                            NowPlayingQueueView(
                                playbackState = samplePlayback,
                                recentHistory = persistentListOf(),
                                showHistorySection = false,
                                onToggleHistory = {},
                                onToggleShuffle = {},
                                onCycleRepeatMode = {},
                                onToggleAutoplay = {},
                                onSkipToQueueIndex = {},
                                onRemoveQueueItem = { id -> removedIds += id },
                                onMoveQueueItem = { _, _ -> },
                                modifier = Modifier.fillMaxSize(),
                            )
                        },
                        lyricsContent = {
                            NowPlayingLyricsSlot(
                                lyricsState = sampleLyrics,
                                isPlaying = false,
                                positionProvider = { 0L },
                                isExpandedLayout = false,
                                showInternalBottomControls = false,
                                isActive = false,
                                onSeekTo = {},
                                onToggleTranslation = {},
                                onToggleRomanization = {},
                                onAdjustOffsetMs = {},
                                onResetOffsetMs = {},
                                onRetryFetch = {},
                                onOpenShareSheet = {},
                                modifier = Modifier.fillMaxSize(),
                            )
                        },
                    )
                }
            }
        }

        // Transition Lyrics -> Queue and verify only a single Queue node exists.
        composeRule.runOnIdle { targetPanel = NowPlayingDetailSwitchMath.Panel.QUEUE }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("queue_item_q-next-1").assertCountEquals(1)

        // Swipe-reveal and tap trash button on q-next-1 -> fires exactly once.
        composeRule.onNodeWithTag("queue_item_q-next-1").performTouchInput {
            swipeLeft(startX = centerX, endX = left + 12f)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("queue_remove_q-next-1").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(listOf("q-next-1"), removedIds)
        }

        // Custom accessibility remove action on q-next-2 -> also fires exactly once.
        val expectedRemoveLabel = ApplicationProvider.getApplicationContext<Context>()
            .getString(R.string.player_queue_remove)
        val removeAction = composeRule.onNodeWithTag("queue_item_q-next-2")
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
            .single { it.label == expectedRemoveLabel }
        composeRule.runOnIdle {
            assertTrue(removeAction.action())
            assertEquals(listOf("q-next-1", "q-next-2"), removedIds)
        }
    }

    @Test
    fun expandAndCollapseDriveLyricsDemandCallbackForCompactAndWideHosts() {
        var isWideLayout by mutableStateOf(false)
        var isExpanded by mutableStateOf(false)
        // Compact tracks CONTROLS / LYRICS / QUEUE separately from activeDetailPanel
        var compactShowsControls by mutableStateOf(true)
        val compactDetailPanel = NowPlayingDetailSwitchMath.Panel.LYRICS
        var wideTargetPanel by mutableStateOf(NowPlayingDetailSwitchMath.Panel.LYRICS)
        val visibilityHistory = mutableListOf<Boolean>()
        var observedLyricsSlotActive by mutableStateOf(false)
        var composeHost by mutableStateOf(true)

        composeRule.setContent {
            PanelTestHost {
                if (composeHost) {
                    val isLyricsMode = if (isWideLayout) {
                        wideTargetPanel == NowPlayingDetailSwitchMath.Panel.LYRICS
                    } else {
                        !compactShowsControls && compactDetailPanel == NowPlayingDetailSwitchMath.Panel.LYRICS
                    }
                    val isLyricsPanelVisible = resolveLyricsPanelVisible(
                        isExpanded = isExpanded,
                        isLyricsMode = isLyricsMode,
                        isHostStarted = true,
                    )
                    LaunchedEffect(isLyricsPanelVisible) {
                        visibilityHistory += isLyricsPanelVisible
                    }
                    DisposableEffect(Unit) {
                        onDispose { visibilityHistory += false }
                    }

                    val targetPanel = if (isWideLayout) wideTargetPanel else compactDetailPanel
                    val progress = NowPlayingDetailSwitchMath.targetProgressFor(targetPanel)
                    NowPlayingDetailPanelStack(
                        targetPanel = targetPanel,
                        detailProgressProvider = { progress },
                        modifier = Modifier.size(width = 390.dp, height = 500.dp),
                        lyricsContent = {
                            val isActive = if (isWideLayout) {
                                isExpanded && wideTargetPanel == NowPlayingDetailSwitchMath.Panel.LYRICS
                            } else {
                                isExpanded && !compactShowsControls &&
                                    compactDetailPanel == NowPlayingDetailSwitchMath.Panel.LYRICS
                            }
                            SideEffect { observedLyricsSlotActive = isActive }
                            Box(modifier = Modifier.fillMaxSize().testTag("demand_lyrics_slot"))
                        },
                        queueContent = {
                            Box(modifier = Modifier.fillMaxSize().testTag("demand_queue_slot"))
                        },
                    )
                }
            }
        }

        // Compact: collapsed -> false
        composeRule.runOnIdle {
            assertEquals(listOf(false), visibilityHistory)
            assertFalse(observedLyricsSlotActive)
        }

        // Compact: expanded on CONTROLS while activeDetailPanel stays LYRICS -> MUST remain false!
        composeRule.runOnIdle { isExpanded = true }
        composeRule.runOnIdle {
            assertEquals(listOf(false), visibilityHistory)
            assertFalse(observedLyricsSlotActive)
        }

        // Compact: enter LYRICS -> true
        composeRule.runOnIdle { compactShowsControls = false }
        composeRule.runOnIdle {
            assertEquals(listOf(false, true), visibilityHistory)
            assertTrue(observedLyricsSlotActive)
        }

        // Compact: return to CONTROLS (activeDetailPanel remains LYRICS) -> false
        composeRule.runOnIdle { compactShowsControls = true }
        composeRule.runOnIdle {
            assertEquals(listOf(false, true, false), visibilityHistory)
            assertFalse(observedLyricsSlotActive)
        }

        // Compact: re-enter LYRICS -> true, then collapse -> false
        composeRule.runOnIdle { compactShowsControls = false }
        composeRule.runOnIdle { assertTrue(observedLyricsSlotActive) }
        composeRule.runOnIdle { isExpanded = false }
        composeRule.runOnIdle {
            assertEquals(listOf(false, true, false, true, false), visibilityHistory)
            assertFalse(observedLyricsSlotActive)
        }

        // Wide: collapsed on LYRICS -> false, expand -> true, switch to QUEUE -> false,
        // switch back to LYRICS -> true, collapse -> false
        composeRule.runOnIdle {
            visibilityHistory.clear()
            isWideLayout = true
            wideTargetPanel = NowPlayingDetailSwitchMath.Panel.LYRICS
            isExpanded = true
        }
        composeRule.runOnIdle {
            assertEquals(listOf(true), visibilityHistory)
            assertTrue(observedLyricsSlotActive)
        }
        composeRule.runOnIdle { wideTargetPanel = NowPlayingDetailSwitchMath.Panel.QUEUE }
        composeRule.runOnIdle {
            assertEquals(listOf(true, false), visibilityHistory)
        }
        composeRule.runOnIdle { wideTargetPanel = NowPlayingDetailSwitchMath.Panel.LYRICS }
        composeRule.runOnIdle {
            assertEquals(listOf(true, false, true), visibilityHistory)
            assertTrue(observedLyricsSlotActive)
        }
        composeRule.runOnIdle { isExpanded = false }
        composeRule.runOnIdle {
            assertEquals(listOf(true, false, true, false), visibilityHistory)
            assertFalse(observedLyricsSlotActive)
        }

        // Dispose cleanly emits false fallback
        composeRule.runOnIdle { composeHost = false }
        composeRule.runOnIdle {
            assertFalse(visibilityHistory.last())
        }
    }

    @Composable
    private fun PanelTestHost(content: @Composable () -> Unit) {
        AppleMusicTheme(themeMode = AmThemeMode.DARK) {
            val backdrop = rememberLiquidBackdrop()
            CompositionLocalProvider(LocalLiquidBackdrop provides backdrop) {
                content()
            }
        }
    }

    private fun samplePlaybackState(): PlaybackUiState {
        val srv = ServerId("srv-ui-test")
        val current = Song(
            id = "sg-now",
            serverId = srv,
            title = "Glass Resonance",
            displayArtist = "Aurora",
            albumTitle = "Prism",
        )
        val next1 = Song(
            id = "sg-next-1",
            serverId = srv,
            title = "Velvet Drift",
            displayArtist = "Aurora",
            albumTitle = "Prism",
        )
        val next2 = Song(
            id = "sg-next-2",
            serverId = srv,
            title = "Silent Horizon",
            displayArtist = "Aurora",
            albumTitle = "Prism",
        )
        val snapshot = PlaybackQueueSnapshot(
            items = persistentListOf(
                PlaybackQueueItem("q-now", current, QueueSection.CURRENT, originalIndex = 0),
                PlaybackQueueItem("q-next-1", next1, QueueSection.CONTINUATION, originalIndex = 1),
                PlaybackQueueItem("q-next-2", next2, QueueSection.CONTINUATION, originalIndex = 2),
            ),
            currentIndex = 0,
        )
        return PlaybackUiState(
            currentSong = current,
            isPlaying = false,
            queueSnapshot = snapshot,
        )
    }

    private fun sampleLyricsState(song: Song): LyricsUiState = LyricsUiState(
        song = song,
        track = LyricsTrack(
            songId = song.id,
            serverId = song.serverId,
            lines = persistentListOf(
                LyricLine(
                    startTimeMs = 0L,
                    endTimeMs = 4_000L,
                    text = "Starlight falls across the glass",
                ),
                LyricLine(
                    startTimeMs = 4_500L,
                    endTimeMs = 9_000L,
                    text = "Floating softly through the night",
                ),
            ),
            source = LyricsSource.LOCAL_CACHE,
            isSynced = true,
        ),
        isLoading = false,
    )
}
