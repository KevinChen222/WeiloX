package com.amplayer.navidrome.ui.player

import android.graphics.Bitmap
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.fluid.AmStableBitmap
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import com.amplayer.navidrome.ui.AmbientArtworkState
import java.io.File
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingShareOverlayLifecycleTest {

    private fun testSong(
        id: String,
        title: String,
        serverId: ServerId = ServerId("srv-1"),
        coverArtId: String? = "cov-$id",
    ): Song = Song(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = "Artist",
        albumTitle = "Album",
        albumId = "alb-1",
        coverArtId = coverArtId,
        durationMs = 200_000L,
    )

    private fun testTrack(song: Song): LyricsTrack = LyricsTrack(
        songId = song.id,
        serverId = song.serverId,
        lines = persistentListOf(LyricLine(startTimeMs = 1_000L, text = "Line for ${song.title}")),
        source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
        isSynced = true,
    )

    private fun jvmTestBitmap(): AmStableBitmap {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return AmStableBitmap(allocate.invoke(theUnsafe, Bitmap::class.java) as Bitmap)
    }

    private fun ambientFor(cacheId: String, bitmap: AmStableBitmap?): AmbientArtworkState =
        AmbientArtworkState(
            palette = ArtworkPalette.DefaultStandard.copy(coverArtId = cacheId),
            bitmap = bitmap,
        )

    private fun testPayload(song: Song, initialLineIndex: Int? = 0): ShareSheetOverlayPayload =
        ShareSheetOverlayPayload(
            songServerId = song.serverId,
            songId = song.id,
            track = LyricsTrack(
                songId = song.id,
                serverId = song.serverId,
                lines = persistentListOf(LyricLine(startTimeMs = 1_000L, text = "Line for ${song.title}")),
                source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
                isSynced = true,
            ),
            songTitle = song.title,
            artistName = song.displayArtist,
            albumTitle = song.albumTitle,
            palette = ArtworkPalette.DefaultStandard,
            coverRequest = null,
            initialLineIndex = initialLineIndex,
        )

    @Test
    fun `scenario 1 and 2 open on Song A then switch to Song B with lyrics dismisses cleanly and stays idempotent`() {
        val songA = testSong("song-a", "Song A")
        val songB = testSong("song-b", "Song B")
        val payloadA = testPayload(songA, initialLineIndex = 2)
        val payloadB = testPayload(songB, initialLineIndex = 0)

        // Scenario 1: Open on Song A with lyrics -> captures Song A, visible = true, shouldDismiss = false.
        val openStep = resolveNowPlayingShareOverlayStep(
            session = ShareOverlaySessionState(),
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = false,
            currentSong = songA,
            candidatePayload = payloadA,
        )
        assertTrue(openStep.visible)
        assertFalse(openStep.shouldDismiss)
        assertTrue(openStep.nextSession.sessionActive)
        assertFalse(openStep.nextSession.dismissPending)
        assertEquals(payloadA, openStep.nextSession.retainedPayload)

        // Scenario 2: Song A -> Song B (with lyrics) while Share is open ->
        // auto-dismisses, retains Song A for smooth retraction, never substitutes Song B.
        val switchStep = resolveNowPlayingShareOverlayStep(
            session = openStep.nextSession,
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = payloadB,
        )
        assertFalse(switchStep.visible)
        assertTrue(switchStep.shouldDismiss)
        assertTrue(switchStep.nextSession.dismissPending)
        assertEquals(payloadA, switchStep.nextSession.retainedPayload)

        // Idempotent across repeated recompositions before onDismiss() sets showShareSheet = false.
        val repeatedStep = resolveNowPlayingShareOverlayStep(
            session = switchStep.nextSession,
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = payloadB,
        )
        assertEquals(switchStep, repeatedStep)
        assertFalse(repeatedStep.visible)
        assertTrue(repeatedStep.shouldDismiss)
        assertEquals(payloadA, repeatedStep.nextSession.retainedPayload)
    }

    @Test
    fun `scenario 3 and 4 track switch to song without lyrics prevents phantom reopen and clears payload after unmount`() {
        val songA = testSong("song-a", "Song A")
        val songB = testSong("song-b", "Song B")
        val songC = testSong("song-c", "Song C")
        val payloadA = testPayload(songA)
        val payloadC = testPayload(songC)

        val openStep = resolveNowPlayingShareOverlayStep(
            session = ShareOverlaySessionState(),
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = songA,
            candidatePayload = payloadA,
        )

        // Song A -> Song B (no lyrics): requests dismissal while retaining Song A.
        val switchToNoLyrics = resolveNowPlayingShareOverlayStep(
            session = openStep.nextSession,
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = null,
        )
        assertFalse(switchToNoLyrics.visible)
        assertTrue(switchToNoLyrics.shouldDismiss)
        assertEquals(payloadA, switchToNoLyrics.nextSession.retainedPayload)

        // Scenario 4a: onDismiss() sets showShareSheet = false while exit spring is still mounted.
        val closingMounted = resolveNowPlayingShareOverlayStep(
            session = switchToNoLyrics.nextSession,
            isExpanded = true,
            showShareSheet = false,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = null,
        )
        assertFalse(closingMounted.visible)
        assertFalse(closingMounted.shouldDismiss)
        assertFalse(closingMounted.nextSession.sessionActive)
        assertFalse(closingMounted.nextSession.dismissPending)
        assertEquals(payloadA, closingMounted.nextSession.retainedPayload)

        // Scenario 4b: once exit spring finishes (isOverlayMounted = false), retainedPayload clears to null.
        val closedUnmounted = resolveNowPlayingShareOverlayStep(
            session = closingMounted.nextSession,
            isExpanded = true,
            showShareSheet = false,
            isOverlayMounted = false,
            currentSong = songB,
            candidatePayload = null,
        )
        assertFalse(closedUnmounted.visible)
        assertFalse(closedUnmounted.shouldDismiss)
        assertNull(closedUnmounted.nextSession.retainedPayload)

        // Scenario 3: Song C loads with lyrics -> stays closed (zero phantom reopen).
        val onSongC = resolveNowPlayingShareOverlayStep(
            session = closedUnmounted.nextSession,
            isExpanded = true,
            showShareSheet = false,
            isOverlayMounted = false,
            currentSong = songC,
            candidatePayload = payloadC,
        )
        assertFalse(onSongC.visible)
        assertFalse(onSongC.shouldDismiss)
        assertNull(onSongC.nextSession.retainedPayload)
    }

    @Test
    fun `scenario 5 6 and 7 handle mid-close reopen, same-song rotation restore, and empty-lyrics open`() {
        val songA = testSong("song-a", "Song A")
        val songB = testSong("song-b", "Song B")
        val payloadA = testPayload(songA)
        val payloadB = testPayload(songB)

        // Scenario 5: Reopen mid-close on Song B while Song A is still mounted closing -> fresh Song B session.
        val closingSessionA = ShareOverlaySessionState(
            sessionActive = false,
            dismissPending = false,
            retainedPayload = payloadA,
        )
        val reopenOnB = resolveNowPlayingShareOverlayStep(
            session = closingSessionA,
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = payloadB,
        )
        assertTrue(reopenOnB.visible)
        assertFalse(reopenOnB.shouldDismiss)
        assertTrue(reopenOnB.nextSession.sessionActive)
        assertEquals(payloadB, reopenOnB.nextSession.retainedPayload)

        // Scenario 6: Same-song screen rotation (fresh session state with saved showShareSheet = true).
        val afterRotation = resolveNowPlayingShareOverlayStep(
            session = ShareOverlaySessionState(),
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = false,
            currentSong = songA,
            candidatePayload = payloadA,
        )
        assertTrue(afterRotation.visible)
        assertFalse(afterRotation.shouldDismiss)
        assertTrue(afterRotation.nextSession.sessionActive)
        assertEquals(payloadA, afterRotation.nextSession.retainedPayload)

        // Scenario 7: Opening when lyrics are empty/null immediately emits shouldDismiss = true.
        val emptyLyricsOpen = resolveNowPlayingShareOverlayStep(
            session = ShareOverlaySessionState(),
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = false,
            currentSong = songA,
            candidatePayload = null,
        )
        assertFalse(emptyLyricsOpen.visible)
        assertTrue(emptyLyricsOpen.shouldDismiss)
        assertFalse(emptyLyricsOpen.nextSession.sessionActive)
        assertNull(emptyLyricsOpen.nextSession.retainedPayload)
    }

    @Test
    fun `share overlay holders preserve equality and NowPlayingModalOverlays has exact 26 params`() {
        val state1 = NowPlayingShareOverlayState(
            showShareSheet = true,
            initialLineIndex = 4,
            isOverlayMounted = true,
        )
        assertEquals(state1, state1.copy())
        assertEquals(state1.hashCode(), state1.copy().hashCode())
        assertNotEquals(state1, state1.copy(showShareSheet = false))

        val noopDismiss: () -> Unit = {}
        val noopMounted: (Boolean) -> Unit = {}
        val actions1 = NowPlayingShareOverlayActions(
            onDismiss = noopDismiss,
            onMountedChanged = noopMounted,
        )
        assertEquals(actions1, actions1.copy())
        assertEquals(actions1.hashCode(), actions1.copy().hashCode())
        assertNotEquals(actions1, actions1.copy(onDismiss = {}))

        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val overlaysFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingOverlaysAndMenus.kt",
        )
        val modelsFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingOverlayModels.kt",
        )
        val strippedOverlays = KotlinHygieneScanner.stripCommentsAndStrings(overlaysFile.readText())
        val composables = KotlinHygieneScanner.parseComposableFunctions(
            relativePath = "app/src/main/kotlin/com/amplayer/navidrome/ui/player/NowPlayingOverlaysAndMenus.kt",
            stripped = strippedOverlays,
        )
        val modalOverlaysInfo = composables.single { it.functionName == "NowPlayingModalOverlays" }
        assertTrue(
            "NowPlayingModalOverlays must stay <= 26 params after Share convergence, found ${modalOverlaysInfo.paramCount}",
            modalOverlaysInfo.paramCount <= 26,
        )

        val modelsSource = modelsFile.readText()
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+ShareSheetOverlayPayload\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+NowPlayingShareOverlayState\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Stable\\s+internal\\s+data\\s+class\\s+NowPlayingShareOverlayActions\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+ShareOverlaySessionState\\b")
                .containsMatchIn(modelsSource),
        )
        assertTrue(
            Regex("@Immutable\\s+internal\\s+data\\s+class\\s+ShareOverlayStepResult\\b")
                .containsMatchIn(modelsSource),
        )
    }

    @Test
    fun `resolveOwnedShareCoverBitmap covers warm hit, cold miss, cross-source same ID, no cover, and recycled bitmap`() {
        val bmpA = jvmTestBitmap()
        val bmpB = jvmTestBitmap()
        val srvA = ServerId("plugin_qq")
        val srvB = ServerId("plugin_netease")

        val reqA = SubsonicCoverRequest(srvA, "cov-shared", CoverArtTier.THUMBNAIL_240)
        val reqB = SubsonicCoverRequest(srvB, "cov-shared", CoverArtTier.THUMBNAIL_240)
        val reqBlank = SubsonicCoverRequest(srvA, "   ", CoverArtTier.THUMBNAIL_240)

        // 1. Warm cache hit on exact <serverId>:<coverArtId> returns owned bitmap.
        val warmHit = resolveOwnedShareCoverBitmap(
            coverRequest = reqA,
            ambient = ambientFor("plugin_qq:cov-shared", bmpA),
            isRecycled = { false },
        )
        assertSame(bmpA, warmHit)

        // 2. Cold cache miss retaining previous song A's AmbientArtworkState returns null for song B on same server.
        val reqOtherOnSameServer = SubsonicCoverRequest(srvA, "cov-other", CoverArtTier.THUMBNAIL_240)
        val coldMiss = resolveOwnedShareCoverBitmap(
            coverRequest = reqOtherOnSameServer,
            ambient = ambientFor("plugin_qq:cov-shared", bmpA),
            isRecycled = { false },
        )
        assertNull("Cold-miss retained bitmap from another song must be rejected", coldMiss)

        // 3. Cross-source identical coverArtId ("cov-shared" on plugin_qq vs plugin_netease) must NOT leak across sources.
        val crossSource = resolveOwnedShareCoverBitmap(
            coverRequest = reqB,
            ambient = ambientFor("plugin_qq:cov-shared", bmpA),
            isRecycled = { false },
        )
        assertNull("Cross-source identical coverArtId must never leak bitmap across servers", crossSource)

        // Once plugin_netease resolves its own cover, ownership matches and returns bmpB.
        val ownAfterLoad = resolveOwnedShareCoverBitmap(
            coverRequest = reqB,
            ambient = ambientFor("plugin_netease:cov-shared", bmpB),
            isRecycled = { false },
        )
        assertSame(bmpB, ownAfterLoad)

        // 4. No cover (null request or blank coverArtId) and fallback palettes ("default" / "default_oled") return null.
        assertNull(resolveOwnedShareCoverBitmap(null, ambientFor("plugin_qq:cov-shared", bmpA), isRecycled = { false }))
        assertNull(resolveOwnedShareCoverBitmap(reqBlank, ambientFor("plugin_qq:   ", bmpA), isRecycled = { false }))
        assertNull(resolveOwnedShareCoverBitmap(reqA, AmbientArtworkState(ArtworkPalette.DefaultStandard, bmpA), isRecycled = { false }))
        assertNull(resolveOwnedShareCoverBitmap(reqA, AmbientArtworkState(ArtworkPalette.DefaultOled, bmpA), isRecycled = { false }))

        // 5. Recycled bitmap returns null safely.
        assertNull(
            resolveOwnedShareCoverBitmap(
                coverRequest = reqA,
                ambient = ambientFor("plugin_qq:cov-shared", bmpA),
                isRecycled = { true },
            ),
        )
    }

    @Test
    fun `track switch warm hit freezes Song A bitmap and disables export while cold miss upgrades on same-song delayed load`() {
        val bmpA = jvmTestBitmap()
        val bmpB = jvmTestBitmap()
        val songA = testSong("song-a", "Song A", serverId = ServerId("srv-1"), coverArtId = "cov-a")
        val songB = testSong("song-b", "Song B", serverId = ServerId("srv-1"), coverArtId = "cov-b")
        val songNoCover = testSong("song-c", "Song C", serverId = ServerId("srv-1"), coverArtId = null)

        val ambientA = ambientFor("srv-1:cov-a", bmpA)
        val ambientB = ambientFor("srv-1:cov-b", bmpB)

        // 1. Open on Song A (warm hit) -> payload freezes bmpA and allows export.
        val openA = resolveNowPlayingShareOverlayStep(
            session = ShareOverlaySessionState(),
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = false,
            currentSong = songA,
            candidatePayload = buildShareSheetOverlayPayload(songA, testTrack(songA), ambientA, 0, isRecycled = { false }),
        )
        assertTrue(openA.visible)
        assertTrue(canStartShareSheetExport(openA))
        assertSame(bmpA, openA.nextSession.retainedPayload?.coverBitmap)

        // 2. Switch to Song B with B warm-cached -> auto-dismisses, retains Song A's bmpA (never bmpB), blocks new exports.
        val switchToWarmB = resolveNowPlayingShareOverlayStep(
            session = openA.nextSession,
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = buildShareSheetOverlayPayload(songB, testTrack(songB), ambientB, 0, isRecycled = { false }),
        )
        assertFalse(switchToWarmB.visible)
        assertTrue(switchToWarmB.nextSession.dismissPending)
        assertFalse("dismissPending=true / visible=false must block starting new exports", canStartShareSheetExport(switchToWarmB))
        assertSame(bmpA, switchToWarmB.nextSession.retainedPayload?.coverBitmap)
        assertEquals("Song A", switchToWarmB.nextSession.retainedPayload?.songTitle)

        // Once onDismiss sets showShareSheet = false while still animating out, retainedPayload keeps bmpA and export stays blocked.
        val closingMounted = resolveNowPlayingShareOverlayStep(
            session = switchToWarmB.nextSession,
            isExpanded = true,
            showShareSheet = false,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = null,
        )
        assertFalse(closingMounted.visible)
        assertFalse(canStartShareSheetExport(closingMounted))
        assertSame(bmpA, closingMounted.nextSession.retainedPayload?.coverBitmap)

        // 3. Open fresh session on Song B while AmbientArtworkLoader is cold-retaining Song A -> coverBitmap is null (no Song A leak!).
        val openColdB = resolveNowPlayingShareOverlayStep(
            session = ShareOverlaySessionState(),
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = false,
            currentSong = songB,
            candidatePayload = buildShareSheetOverlayPayload(songB, testTrack(songB), ambientA, 0, isRecycled = { false }),
        )
        assertTrue(openColdB.visible)
        assertTrue(canStartShareSheetExport(openColdB))
        assertNull("Cold-miss open on Song B must not freeze Song A's bitmap", openColdB.nextSession.retainedPayload?.coverBitmap)

        // 4. Same-song delayed cover load completes for Song B -> retainedPayload updates to bmpB seamlessly.
        val loadedB = resolveNowPlayingShareOverlayStep(
            session = openColdB.nextSession,
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = buildShareSheetOverlayPayload(songB, testTrack(songB), ambientB, 0, isRecycled = { false }),
        )
        assertTrue(loadedB.visible)
        assertTrue(canStartShareSheetExport(loadedB))
        assertSame(bmpB, loadedB.nextSession.retainedPayload?.coverBitmap)

        // 5. Same-song recomposition with temporary null ambient bitmap preserves verified bmpB while coverRequest matches.
        val tempNullB = resolveNowPlayingShareOverlayStep(
            session = loadedB.nextSession,
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = songB,
            candidatePayload = buildShareSheetOverlayPayload(songB, testTrack(songB), ambientFor("srv-1:cov-b", null), 0, isRecycled = { false }),
        )
        assertSame(bmpB, tempNullB.nextSession.retainedPayload?.coverBitmap)

        // 6. Song with no coverArtId always yields null coverBitmap even if ambient still holds another song's bitmap.
        val openNoCover = resolveNowPlayingShareOverlayStep(
            session = ShareOverlaySessionState(),
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = false,
            currentSong = songNoCover,
            candidatePayload = buildShareSheetOverlayPayload(songNoCover, testTrack(songNoCover), ambientB, 0, isRecycled = { false }),
        )
        assertNull(openNoCover.nextSession.retainedPayload?.coverBitmap)
        assertNull(openNoCover.nextSession.retainedPayload?.coverRequest)

        // 7. Cross-source switch with identical songId & coverArtId triggers auto-dismiss and freezes source A's bitmap.
        val sameIdSrcA = testSong("same-1", "Shared Track A", serverId = ServerId("plugin_qq"), coverArtId = "cov-same")
        val sameIdSrcB = testSong("same-1", "Shared Track B", serverId = ServerId("plugin_netease"), coverArtId = "cov-same")
        val openSrcA = resolveNowPlayingShareOverlayStep(
            session = ShareOverlaySessionState(),
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = false,
            currentSong = sameIdSrcA,
            candidatePayload = buildShareSheetOverlayPayload(sameIdSrcA, testTrack(sameIdSrcA), ambientFor("plugin_qq:cov-same", bmpA), 0, isRecycled = { false }),
        )
        assertSame(bmpA, openSrcA.nextSession.retainedPayload?.coverBitmap)
        val switchToSrcB = resolveNowPlayingShareOverlayStep(
            session = openSrcA.nextSession,
            isExpanded = true,
            showShareSheet = true,
            isOverlayMounted = true,
            currentSong = sameIdSrcB,
            candidatePayload = buildShareSheetOverlayPayload(sameIdSrcB, testTrack(sameIdSrcB), ambientFor("plugin_netease:cov-same", bmpB), 0, isRecycled = { false }),
        )
        assertFalse(switchToSrcB.visible)
        assertTrue(switchToSrcB.nextSession.dismissPending)
        assertFalse(canStartShareSheetExport(switchToSrcB))
        assertSame(bmpA, switchToSrcB.nextSession.retainedPayload?.coverBitmap)
        assertEquals(ServerId("plugin_qq"), switchToSrcB.nextSession.retainedPayload?.songServerId)
    }
}
