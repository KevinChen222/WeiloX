package com.amplayer.navidrome

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.provider.MediaStore
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.amplayer.navidrome.core.designsystem.fluid.AmStableBitmap
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.lyrics.share.CoverBitmapProvider
import com.amplayer.navidrome.core.lyrics.share.LyricsShareCardSheet
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.AmbientArtworkState
import com.amplayer.navidrome.ui.player.NowPlayingFullScreenAnimatedOverlay
import com.amplayer.navidrome.ui.player.ShareOverlaySessionState
import com.amplayer.navidrome.ui.player.buildShareSheetOverlayPayload
import com.amplayer.navidrome.ui.player.canStartShareSheetExport
import com.amplayer.navidrome.ui.player.resolveNowPlayingShareOverlayStep
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LyricsShareOverlayInteractionUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val createdBitmaps = CopyOnWriteArrayList<Bitmap>()

    @After
    fun tearDown() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        runCatching {
            context.contentResolver.delete(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?",
                arrayOf("%TestShare31d%"),
            )
        }
        for (bmp in createdBitmaps) {
            if (!bmp.isRecycled) bmp.recycle()
        }
        createdBitmaps.clear()
    }

    private fun solidBitmap(color: Int): Bitmap =
        Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(color)
            createdBitmaps.add(this)
        }

    private fun testSong(
        id: String,
        title: String,
        serverId: ServerId = ServerId("srv-ui"),
        coverArtId: String? = "cov-$id",
    ): Song = Song(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = "Artist $id",
        albumTitle = "Album $id",
        albumId = "alb-$id",
        coverArtId = coverArtId,
        durationMs = 200_000L,
    )

    private fun testTrack(song: Song): LyricsTrack = LyricsTrack(
        songId = song.id,
        serverId = song.serverId,
        lines = persistentListOf(
            LyricLine(startTimeMs = 1_000L, text = "First lyric for ${song.title}"),
            LyricLine(startTimeMs = 5_000L, text = "Second lyric for ${song.title}"),
        ),
        source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
        isSynced = true,
    )

    private fun ambientFor(cacheId: String, bitmap: Bitmap?): AmbientArtworkState =
        AmbientArtworkState(
            palette = ArtworkPalette.DefaultStandard.copy(coverArtId = cacheId),
            bitmap = bitmap?.let(::AmStableBitmap),
        )

    @Composable
    private fun ShareOverlayTestHarness(
        currentSong: Song?,
        lyricsTrack: LyricsTrack?,
        ambient: AmbientArtworkState,
        showShareSheet: Boolean,
        onDismissShare: () -> Unit,
        onMountedChanged: (Boolean) -> Unit,
        onCoverProviderLoad: suspend (Bitmap?) -> Bitmap?,
    ) {
        AppleMusicTheme(themeMode = AmThemeMode.DARK) {
            val backdrop = rememberLiquidBackdrop()
            CompositionLocalProvider(LocalLiquidBackdrop provides backdrop) {
                var shareSession by remember { mutableStateOf(ShareOverlaySessionState()) }
                var isOverlayMounted by remember { mutableStateOf(false) }
                val candidatePayload = if (showShareSheet && lyricsTrack != null && !lyricsTrack.isEmpty && currentSong != null) {
                    buildShareSheetOverlayPayload(
                        song = currentSong,
                        track = lyricsTrack,
                        ambient = ambient,
                        initialLineIndex = 0,
                    )
                } else {
                    null
                }
                val shareStep = resolveNowPlayingShareOverlayStep(
                    session = shareSession,
                    isExpanded = true,
                    showShareSheet = showShareSheet,
                    isOverlayMounted = isOverlayMounted,
                    currentSong = currentSong,
                    candidatePayload = candidatePayload,
                )
                SideEffect { if (shareSession != shareStep.nextSession) shareSession = shareStep.nextSession }
                val latestOnDismiss by rememberUpdatedState(onDismissShare)
                LaunchedEffect(shareStep.shouldDismiss) { if (shareStep.shouldDismiss) latestOnDismiss() }
                val effectivePayload = shareStep.nextSession.retainedPayload
                val actionsEnabled = canStartShareSheetExport(shareStep)

                Box(modifier = Modifier.fillMaxSize().testTag("share_test_root")) {
                    NowPlayingFullScreenAnimatedOverlay(
                        visible = shareStep.visible,
                        onDismiss = onDismissShare,
                        interceptBack = true,
                        onMountedChanged = { mounted ->
                            isOverlayMounted = mounted
                            onMountedChanged(mounted)
                        },
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        effectivePayload?.let { payload ->
                            LyricsShareCardSheet(
                                track = payload.track,
                                songTitle = payload.songTitle,
                                artistName = payload.artistName,
                                albumTitle = payload.albumTitle,
                                palette = payload.palette,
                                coverRequest = payload.coverRequest,
                                initialLineIndex = payload.initialLineIndex,
                                coverBitmapProvider = CoverBitmapProvider {
                                    onCoverProviderLoad(payload.coverBitmap?.bitmap?.takeIf { !it.isRecycled })
                                },
                                actionsEnabled = actionsEnabled,
                                onDismiss = onDismissShare,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun pressDownSaveOnSongAThenSwitchToSongBAndReleaseDuringExitBlocksExport() {
        verifyPressDownSwitchAndReleaseBlocksExport("lyrics_share_save_gallery")
    }

    @Test
    fun pressDownShareOnSongAThenSwitchToSongBAndReleaseDuringExitBlocksExport() {
        verifyPressDownSwitchAndReleaseBlocksExport("lyrics_share_system_send")
    }

    private fun verifyPressDownSwitchAndReleaseBlocksExport(targetButtonTag: String) {
        val bmpA = solidBitmap(AndroidColor.RED)
        val bmpB = solidBitmap(AndroidColor.BLUE)
        val songA = testSong("song-a", "TestShare31d SongA", coverArtId = "cov-a")
        val songB = testSong("song-b", "TestShare31d SongB", coverArtId = "cov-b")

        var currentSong by mutableStateOf<Song?>(songA)
        var currentTrack by mutableStateOf<LyricsTrack?>(testTrack(songA))
        var currentAmbient by mutableStateOf(ambientFor("srv-ui:cov-a", bmpA))
        var showShare by mutableStateOf(true)
        val mounted = AtomicBoolean(false)
        val providerCalls = AtomicInteger(0)

        composeRule.mainClock.autoAdvance = true
        composeRule.setContent {
            ShareOverlayTestHarness(
                currentSong = currentSong,
                lyricsTrack = currentTrack,
                ambient = currentAmbient,
                showShareSheet = showShare,
                onDismissShare = { showShare = false },
                onMountedChanged = { mounted.set(it) },
                onCoverProviderLoad = { bmp ->
                    providerCalls.incrementAndGet()
                    bmp
                },
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(targetButtonTag).assertIsDisplayed()

        val bounds = composeRule.onNodeWithTag(targetButtonTag).getUnclippedBoundsInRoot()
        val buttonCenterX = with(composeRule.density) { ((bounds.left + bounds.right) / 2f).toPx() }
        val buttonCenterY = with(composeRule.density) { ((bounds.top + bounds.bottom) / 2f).toPx() }

        composeRule.mainClock.autoAdvance = false
        // 1. Real pointer DOWN on the action button while Song A is active.
        composeRule.onNodeWithTag("share_test_root").performTouchInput {
            down(pointerId = 0, position = androidx.compose.ui.geometry.Offset(buttonCenterX, buttonCenterY))
        }
        composeRule.mainClock.advanceTimeByFrame()

        // 2. Track switches to Song B (with B warm-cached) while finger is still pressed.
        composeRule.runOnUiThread {
            currentSong = songB
            currentTrack = testTrack(songB)
            currentAmbient = ambientFor("srv-ui:cov-b", bmpB)
        }
        composeRule.mainClock.advanceTimeBy(32L)
        assertTrue("Share overlay must still be mounted mid-exit", mounted.get())

        // 3. Real pointer UP during exit animation must NOT trigger export.
        composeRule.onNodeWithTag("share_test_root").performTouchInput {
            up(pointerId = 0)
        }
        composeRule.mainClock.advanceTimeBy(64L)
        assertEquals(
            "Releasing $targetButtonTag after track switch must not start export",
            0,
            providerCalls.get(),
        )
        composeRule.onAllNodesWithTag("lyrics_share_status").assertCountEquals(0)

        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals(0, providerCalls.get())
        composeRule.onAllNodesWithTag("lyrics_share_card_sheet").assertCountEquals(0)
    }

    @Test
    fun outgoingExitHidesSemanticsFromAccessibilityAndBlocksDirectActionWhenActionsDisabled() {
        val bmpA = solidBitmap(AndroidColor.RED)
        val bmpB = solidBitmap(AndroidColor.BLUE)
        val songA = testSong("song-a", "TestShare31d A11yA", coverArtId = "cov-a")
        val songB = testSong("song-b", "TestShare31d A11yB", coverArtId = "cov-b")

        var currentSong by mutableStateOf<Song?>(songA)
        var currentTrack by mutableStateOf<LyricsTrack?>(testTrack(songA))
        var currentAmbient by mutableStateOf(ambientFor("srv-ui:cov-a", bmpA))
        var showShare by mutableStateOf(true)
        var renderStandaloneDisabled by mutableStateOf(false)
        val mounted = AtomicBoolean(false)
        val providerCalls = AtomicInteger(0)

        composeRule.setContent {
            if (!renderStandaloneDisabled) {
                ShareOverlayTestHarness(
                    currentSong = currentSong,
                    lyricsTrack = currentTrack,
                    ambient = currentAmbient,
                    showShareSheet = showShare,
                    onDismissShare = { showShare = false },
                    onMountedChanged = { mounted.set(it) },
                    onCoverProviderLoad = { bmp ->
                        providerCalls.incrementAndGet()
                        bmp
                    },
                )
            } else {
                AppleMusicTheme(themeMode = AmThemeMode.DARK) {
                    LyricsShareCardSheet(
                        track = testTrack(songA),
                        songTitle = songA.title,
                        artistName = songA.displayArtist,
                        palette = ArtworkPalette.DefaultStandard,
                        coverRequest = null,
                        coverBitmapProvider = CoverBitmapProvider {
                            providerCalls.incrementAndGet()
                            bmpA
                        },
                        actionsEnabled = false,
                        onDismiss = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_share_save_gallery").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_share_system_send").assertIsDisplayed()

        // Freeze clock and switch Song A -> Song B so overlay enters outgoing closing animation.
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            currentSong = songB
            currentTrack = testTrack(songB)
            currentAmbient = ambientFor("srv-ui:cov-b", bmpB)
        }
        composeRule.mainClock.advanceTimeBy(32L)
        assertTrue("Overlay must remain mounted mid-exit while closing animation runs", mounted.get())

        // Merged accessibility tree must expose 0 actionable share buttons while outgoing (!visible).
        composeRule.onAllNodesWithTag("lyrics_share_save_gallery", useUnmergedTree = false).assertCountEquals(0)
        composeRule.onAllNodesWithTag("lyrics_share_system_send", useUnmergedTree = false).assertCountEquals(0)

        // Defense-in-depth: even if SemanticsActions.OnClick is invoked directly when actionsEnabled = false, 0 exports start.
        composeRule.mainClock.autoAdvance = true
        composeRule.runOnUiThread { renderStandaloneDisabled = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_share_save_gallery").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("lyrics_share_system_send").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("Disabled share actions must never start an export via SemanticsActions.OnClick", 0, providerCalls.get())
    }

    @Test
    fun alreadyLaunchedExportBeforeTrackSwitchKeepsFrozenSongABitmapWithoutPrematureBlock() {
        runBlocking {
        val bmpA = solidBitmap(AndroidColor.RED)
        val bmpB = solidBitmap(AndroidColor.BLUE)
        val songA = testSong("song-a", "TestShare31d InFlightA", coverArtId = "cov-a")
        val songB = testSong("song-b", "TestShare31d InFlightB", coverArtId = "cov-b")

        var currentSong by mutableStateOf<Song?>(songA)
        var currentTrack by mutableStateOf<LyricsTrack?>(testTrack(songA))
        var currentAmbient by mutableStateOf(ambientFor("srv-ui:cov-a", bmpA))
        var showShare by mutableStateOf(true)
        val mounted = AtomicBoolean(false)
        val exportStarted = CompletableDeferred<Unit>()
        val releaseExport = CompletableDeferred<Unit>()
        val exportCaptured = CompletableDeferred<Bitmap?>()

        composeRule.setContent {
            ShareOverlayTestHarness(
                currentSong = currentSong,
                lyricsTrack = currentTrack,
                ambient = currentAmbient,
                showShareSheet = showShare,
                onDismissShare = { showShare = false },
                onMountedChanged = { mounted.set(it) },
                onCoverProviderLoad = { bmp ->
                    exportStarted.complete(Unit)
                    releaseExport.await()
                    exportCaptured.complete(bmp)
                    bmp
                },
            )
        }
        composeRule.waitForIdle()

        // 1. Legitimate click while Song A is active starts async export.
        composeRule.onNodeWithTag("lyrics_share_save_gallery").performClick()
        withTimeout(5_000L) { exportStarted.await() }

        // 2. Track switches to Song B (warm-cached BLUE bitmap) while export is in-flight & overlay is animating out.
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread {
            currentSong = songB
            currentTrack = testTrack(songB)
            currentAmbient = ambientFor("srv-ui:cov-b", bmpB)
        }
        composeRule.mainClock.advanceTimeBy(32L)
        assertTrue("Overlay must stay mounted during exit animation", mounted.get())

        // 3. Release in-flight export -> receives Song A's frozen bmpA (never Song B's bmpB) and is not blocked.
        releaseExport.complete(Unit)
        val captured = withTimeout(5_000L) { exportCaptured.await() }
        assertSame("In-flight export started on Song A must keep Song A's frozen bitmap", bmpA, captured)

        // 4. Finish exit animation cleanly.
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("lyrics_share_card_sheet").assertCountEquals(0)
        }
    }

    @Test
    fun coldCacheRetainingPreviousSongDelayedSameSongLoadCrossSourceIsolationAndNormalExit() {
        val bmpA = solidBitmap(AndroidColor.RED)
        val bmpB = solidBitmap(AndroidColor.BLUE)
        val songB = testSong("song-b", "TestShare31d ColdB", serverId = ServerId("srv-ui"), coverArtId = "cov-b")
        val songCross = testSong("song-b", "TestShare31d CrossB", serverId = ServerId("plugin_netease"), coverArtId = "cov-shared")

        var currentSong by mutableStateOf<Song?>(songB)
        var currentTrack by mutableStateOf<LyricsTrack?>(testTrack(songB))
        // Start with AmbientArtworkLoader cold-retaining Song A ("srv-ui:cov-a").
        var currentAmbient by mutableStateOf(ambientFor("srv-ui:cov-a", bmpA))
        var showShare by mutableStateOf(true)
        val capturedBitmaps = CopyOnWriteArrayList<Bitmap?>()
        val providerCalls = AtomicInteger(0)

        composeRule.setContent {
            ShareOverlayTestHarness(
                currentSong = currentSong,
                lyricsTrack = currentTrack,
                ambient = currentAmbient,
                showShareSheet = showShare,
                onDismissShare = { showShare = false },
                onMountedChanged = {},
                onCoverProviderLoad = { bmp ->
                    capturedBitmaps.add(bmp)
                    providerCalls.incrementAndGet()
                    bmp
                },
            )
        }
        composeRule.waitForIdle()

        // 1. Song B opened while cold-retaining Song A -> real pointer down+up on share_test_root hits Save button
        //    (positive control proving exact root-coordinate injection triggers ButtonCore) and exports safe null fallback.
        val saveBounds = composeRule.onNodeWithTag("lyrics_share_save_gallery").getUnclippedBoundsInRoot()
        val saveCenterX = with(composeRule.density) { ((saveBounds.left + saveBounds.right) / 2f).toPx() }
        val saveCenterY = with(composeRule.density) { ((saveBounds.top + saveBounds.bottom) / 2f).toPx() }
        composeRule.onNodeWithTag("share_test_root").performTouchInput {
            down(pointerId = 0, position = androidx.compose.ui.geometry.Offset(saveCenterX, saveCenterY))
            up(pointerId = 0)
        }
        composeRule.waitUntil(5_000L) { providerCalls.get() == 1 }
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("lyrics_share_status").fetchSemanticsNodes().isNotEmpty()
        }
        assertNull("Cold-miss open on Song B must not export Song A's bitmap", capturedBitmaps[0])

        // 2. Same-song delayed cover load resolves Song B's own cover -> next export uses bmpB.
        composeRule.runOnUiThread {
            currentAmbient = ambientFor("srv-ui:cov-b", bmpB)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_share_save_gallery").performClick()
        composeRule.waitUntil(5_000L) { providerCalls.get() == 2 }
        composeRule.waitForIdle()
        assertSame("Delayed same-song cover load must update frozen bitmap to bmpB", bmpB, capturedBitmaps[1])

        // 3. Normal exit via Done button dismisses and unmounts overlay cleanly.
        composeRule.onNodeWithTag("lyrics_share_close").performClick()
        composeRule.waitForIdle()
        assertFalse(showShare)
        composeRule.onAllNodesWithTag("lyrics_share_card_sheet").assertCountEquals(0)

        // 4. Reopen on cross-source song ("plugin_netease:cov-shared") while ambient still holds "plugin_qq:cov-shared".
        composeRule.runOnUiThread {
            currentSong = songCross
            currentTrack = testTrack(songCross)
            currentAmbient = ambientFor("plugin_qq:cov-shared", bmpA)
            showShare = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_share_save_gallery").performClick()
        composeRule.waitUntil(5_000L) { providerCalls.get() == 3 }
        composeRule.waitForIdle()
        assertNull("Cross-source identical coverArtId must never leak another source's bitmap", capturedBitmaps[2])

        // Close cleanly.
        composeRule.onNodeWithTag("lyrics_share_close").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("lyrics_share_card_sheet").assertCountEquals(0)

        // 5. Reopen on song with no cover (coverArtId = null) while ambient still holds bmpB -> exports safe null fallback.
        val songNoCover = testSong("song-nocover", "TestShare31d NoCover", serverId = ServerId("srv-ui"), coverArtId = null)
        composeRule.runOnUiThread {
            currentSong = songNoCover
            currentTrack = testTrack(songNoCover)
            currentAmbient = ambientFor("srv-ui:cov-b", bmpB)
            showShare = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyrics_share_save_gallery").performClick()
        composeRule.waitUntil(5_000L) { providerCalls.get() == 4 }
        composeRule.waitForIdle()
        assertNull("No-cover song must export null coverBitmap even when ambient retains another bitmap", capturedBitmaps[3])

        composeRule.onNodeWithTag("lyrics_share_close").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("lyrics_share_card_sheet").assertCountEquals(0)
    }
}
