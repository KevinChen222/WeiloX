package com.amplayer.navidrome.ui.local

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.local.LocalFolderScanStatus
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.local.LocalScannerConfig
import com.amplayer.navidrome.ui.browse.LocalScanDedupeGate
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalScannerSettingsTest {
    @Test
    fun listsCanBeEditedIndependentlyAndEmptied() {
        val original = LocalScannerConfig(
            artistSeparators = listOf("/"),
            composerSeparators = listOf("&"),
            genreSeparators = listOf(","),
            unsplitArtists = listOf("AC/DC"),
            tagEncoding = "Big5",
            parseCue = false,
        )
        val onlyComposersChanged = LocalScannerRuleList.COMPOSERS.add(original, " ; ")
        assertEquals(original.copy(composerSeparators = listOf("&", ";")), onlyComposersChanged)

        val noArtistSplits = LocalScannerRuleList.ARTISTS.remove(onlyComposersChanged, "/")
        assertEquals(onlyComposersChanged.copy(artistSeparators = emptyList()), noArtistSplits)

        val genresChanged = LocalScannerRuleList.GENRES.add(noArtistSplits, "，")
        assertEquals(noArtistSplits.copy(genreSeparators = listOf(",", "，")), genresChanged)

        val artistName = "Earth, Wind & Fire"
        val added = LocalScannerRuleList.UNSPLIT_ARTISTS.add(genresChanged, " $artistName ")
        assertEquals(genresChanged.copy(unsplitArtists = listOf("AC/DC", artistName)), added)
        assertEquals(genresChanged, LocalScannerRuleList.UNSPLIT_ARTISTS.remove(added, artistName))
    }

    @Test
    fun blankControlAndCaseInsensitiveDuplicateRulesAreRejected() {
        val original = LocalScannerConfig(artistSeparators = listOf("feat.", "/"))
        val editor = LocalScannerRuleList.ARTISTS
        for (invalid in listOf("   ", "a\nb", "tab\t", " FEAT. ", " / ")) {
            assertFalse(editor.canAdd(original, invalid))
            assertEquals(original, editor.add(original, invalid))
        }
        assertTrue(editor.canAdd(original, ";"))
    }

    @Test
    fun editingAnEntryPreservesOrderAndRejectsOtherDuplicatesAndStaleEntries() {
        val original = LocalScannerConfig(artistSeparators = listOf("/", "feat.", "with"))
        val editor = LocalScannerRuleList.ARTISTS
        assertEquals(
            original.copy(artistSeparators = listOf("/", "FEAT.", "with")),
            editor.edit(original, "feat.", " FEAT. "),
        )
        assertEquals(original, editor.edit(original, "feat.", " WITH "))
        assertEquals(original, editor.edit(original, ";", "&"))
    }

    @Test
    fun failedWriteDoesNotPublishDraftOrAllowRescanUntilRetryCommits() = runBlocking {
        val original = LocalScannerConfig()
        val writeAllowed = CompletableDeferred<Unit>()
        var attempts = 0
        var confirmations = 0
        var rescans = 0
        val viewModel = LocalScannerSettingsViewModel(
            configs = flowOf(original),
            persist = { transform ->
                transform(original)
                if (++attempts == 1) {
                    writeAllowed.await()
                    throw IOException("disk unavailable")
                }
            },
            settingsScope = this,
        )
        yield()

        fun submit() = viewModel.updateConfig(onSaved = { confirmations++ }) { it.copy(parseCue = false) }
        submit()
        yield()
        submit()
        viewModel.rescan { rescans++ }
        assertTrue(viewModel.state.value.isSaving)
        assertEquals(original, viewModel.state.value.config)
        assertEquals(0, confirmations)
        assertEquals(0, rescans)

        writeAllowed.complete(Unit)
        yield()
        assertFalse(viewModel.state.value.isSaving)
        assertNotNull(viewModel.state.value.saveError)
        assertEquals(original, viewModel.state.value.config)
        assertEquals(1, attempts)
        viewModel.rescan { rescans++ }
        assertEquals(0, rescans)

        submit()
        yield()
        assertEquals(original.copy(parseCue = false), viewModel.state.value.config)
        assertNull(viewModel.state.value.saveError)
        assertEquals(1, confirmations)
        viewModel.rescan { rescans++ }
        assertEquals(1, rescans)
    }

    @Test
    fun retryLoadsSavedConfigAndResetCommitsAllDefaults() = runBlocking {
        val custom = LocalScannerConfig(artistSeparators = emptyList(), tagEncoding = "Big5", parseCue = false)
        var reads = 0
        var resets = 0
        val viewModel = LocalScannerSettingsViewModel(
            configs = flow {
                if (++reads == 1) throw IOException("disk unavailable")
                emit(custom)
            },
            persist = { it(custom) },
            settingsScope = this,
        )
        yield()
        assertNull(viewModel.state.value.config)
        assertNotNull(viewModel.state.value.readError)
        assertFalse(viewModel.state.value.canRescan)
        viewModel.reset { resets++ }
        assertEquals(0, resets)

        viewModel.loadConfig()
        yield()
        assertNull(viewModel.state.value.readError)
        assertEquals(custom, viewModel.state.value.config)
        viewModel.reset { resets++ }
        yield()
        assertEquals(LocalScannerConfig(), viewModel.state.value.config)
        assertEquals(1, resets)
    }

    @Test
    fun folderChangesRequireTheRequestedUriAndManifestState() {
        val other = folder("other")
        val requested = folder("requested")
        val add = LocalFolderChange(requested.uri, true)
        val disable = LocalFolderChange(requested.uri, false)
        val remove = LocalFolderChange(requested.uri, null)

        assertFalse(add.isAppliedTo(listOf(other)))
        assertFalse(add.isAppliedTo(listOf(other, requested.copy(enabled = false))))
        assertTrue(add.isAppliedTo(listOf(other, requested)))
        assertFalse(disable.isAppliedTo(listOf(other)))
        assertTrue(disable.isAppliedTo(listOf(other, requested.copy(enabled = false))))
        assertFalse(remove.isAppliedTo(listOf(other, requested.copy(enabled = false))))
        assertTrue(remove.isAppliedTo(listOf(other)))
    }

    @Test
    fun selectingAnExistingFolderOnlyEnablesOrReauthorizesItWhenNeeded() {
        val ready = folder("ready", status = LocalFolderScanStatus.READY)
        val disabled = folder("disabled", enabled = false)
        val unavailable = folder("unavailable", status = LocalFolderScanStatus.PENDING_RECONNECT)
        val folders = listOf(ready, disabled, unavailable)

        assertEquals(LocalFolderSelection.ADD, localFolderSelection(folders, "new"))
        assertEquals(LocalFolderSelection.ALREADY_ADDED, localFolderSelection(folders, ready.uri))
        assertEquals(LocalFolderSelection.ENABLE, localFolderSelection(folders, disabled.uri))
        assertEquals(LocalFolderSelection.RESCAN_AFTER_GRANT, localFolderSelection(folders, unavailable.uri))
    }

    @Test
    fun localScanDedupeGateSuppressesInFlightAndCooldownDuplicatesButAllowsManualRescans() {
        var now = 10_000L
        val gate = LocalScanDedupeGate(clockMs = { now }, windowMs = 3_000L)
        val localA = ServerId("local:a")
        val localB = ServerId("local:b")

        // Cold start enters scan -> back-to-back ON_RESUME while in-flight is suppressed
        assertTrue(gate.tryBeginIncremental(localA))
        assertFalse(gate.tryBeginIncremental(localA))
        assertTrue(gate.tryBeginIncremental(localB))

        // Finish cold start -> ON_RESUME within < 3_000 ms is suppressed
        gate.finish(localA)
        now += 2_999L
        assertFalse(gate.tryBeginIncremental(localA))

        // Manual rescan always bypasses cooldown while suppressing concurrent ON_RESUME
        gate.beginManual(localA)
        assertFalse(gate.tryBeginIncremental(localA))
        gate.finish(localA)

        // After >= 3_000 ms elapsed, automatic incremental scan is allowed again
        now += 3_000L
        assertTrue(gate.tryBeginIncremental(localA))
        gate.finish(localA)
        gate.finish(localB)
    }

    private fun folder(
        uri: String,
        enabled: Boolean = true,
        status: LocalFolderScanStatus = LocalFolderScanStatus.IDLE,
    ) = LocalFolderStats(uri = uri, displayName = uri, subtitlePath = uri, enabled = enabled, status = status)
}
