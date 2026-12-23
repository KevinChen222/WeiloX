package com.amplayer.navidrome.automation

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.transport.DispatchResult
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackUiState
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeiloDebugBundleMapperTest {

    @Test
    fun `mapRawExtras converts primitive and string values and safely skips unsupported objects`() {
        val throwingObject = object {
            override fun toString(): String {
                throw AssertionError("Unsupported objects must never be stringified")
            }
        }
        val raw = linkedMapOf<String, Any?>(
            "target" to "nav.settings",
            " count " to 42,
            "waitMs" to 5_000L,
            "dryRun" to true,
            "ratio" to 1.5f,
            "precision" to 2.25,
            "shortVal" to 7.toShort(),
            "byteVal" to 3.toByte(),
            "charVal" to 'X',
            "charSeq" to StringBuilder("builder-text"),
            "nullValue" to null,
            "   " to "ignored-blank-key",
            "parcelableLike" to throwingObject,
            "nestedList" to listOf("a", "b"),
        )

        val mapped = WeiloDebugBundleMapper.mapRawExtras(raw)

        assertEquals(
            mapOf(
                "target" to "nav.settings",
                "count" to "42",
                "waitMs" to "5000",
                "dryRun" to "true",
                "ratio" to "1.5",
                "precision" to "2.25",
                "shortVal" to "7",
                "byteVal" to "3",
                "charVal" to "X",
                "charSeq" to "builder-text",
            ),
            mapped,
        )
    }

    @Test
    fun `mapRawExtras returns empty map for empty input`() {
        assertTrue(WeiloDebugBundleMapper.mapRawExtras(emptyMap()).isEmpty())
    }

    @Test
    fun `extractQueryParams skips blank names and null values`() {
        val values = mapOf(
            "waitMs" to "2500",
            "limit" to "16",
            "missing" to null,
            "  " to "ignored",
        )
        val extracted = WeiloDebugBundleMapper.extractQueryParams(values.keys) { values[it] }

        assertEquals(mapOf("waitMs" to "2500", "limit" to "16"), extracted)
    }

    @Test
    fun `toResultEntries includes errorCode only when present`() {
        val okResult = DispatchResult(ok = true, statusCode = 200, json = """{"ok":true}""")
        val okEntries = WeiloDebugBundleMapper.toResultEntries(okResult)
        assertEquals(true, okEntries[WeiloDebugBundleMapper.KEY_OK])
        assertEquals(200, okEntries[WeiloDebugBundleMapper.KEY_STATUS_CODE])
        assertEquals("""{"ok":true}""", okEntries[WeiloDebugBundleMapper.KEY_JSON])
        assertFalse(WeiloDebugBundleMapper.KEY_ERROR_CODE in okEntries)

        val errResult = DispatchResult(
            ok = false,
            statusCode = 403,
            json = """{"ok":false}""",
            errorCode = AutomationErrorCodes.SESSION_INACTIVE,
        )
        val errEntries = WeiloDebugBundleMapper.toResultEntries(errResult)
        assertEquals(false, errEntries[WeiloDebugBundleMapper.KEY_OK])
        assertEquals(403, errEntries[WeiloDebugBundleMapper.KEY_STATUS_CODE])
        assertEquals("""{"ok":false}""", errEntries[WeiloDebugBundleMapper.KEY_JSON])
        assertEquals(AutomationErrorCodes.SESSION_INACTIVE, errEntries[WeiloDebugBundleMapper.KEY_ERROR_CODE])
    }

    @Test
    fun `AppAutomationStateProvider maps idle playback and absent server cleanly`() {
        val provider = AppAutomationStateProvider(
            activeServerIdProvider = { null },
            sessionEpochProvider = { 0L },
            playbackStateProvider = { PlaybackUiState() },
            currentRouteProvider = { null },
        )

        val snapshot = provider.currentHostState()

        assertNull(snapshot.currentRoute)
        assertNull(snapshot.activeServerId)
        assertNull(snapshot.activeAccountRef)
        assertEquals(AppAutomationStateProvider.PLAYBACK_STATE_IDLE, snapshot.playbackState)
        assertEquals("0", snapshot.extras[AppAutomationStateProvider.EXTRA_SESSION_EPOCH])
        assertEquals(AppAutomationStateProvider.SERVER_KIND_NONE, snapshot.extras[AppAutomationStateProvider.EXTRA_SERVER_KIND])
        assertEquals("false", snapshot.extras[AppAutomationStateProvider.EXTRA_HAS_CURRENT_SONG])
        assertEquals("0", snapshot.extras[AppAutomationStateProvider.EXTRA_QUEUE_SIZE])
        assertFalse(AppAutomationStateProvider.EXTRA_CURRENT_SONG_ID in snapshot.extras)
    }

    @Test
    fun `AppAutomationStateProvider maps active server playback states and server kinds`() {
        val subsonicServer = ServerId("srv-prod-1")
        val song = Song(
            id = "song-42",
            serverId = subsonicServer,
            title = "Midnight",
            displayArtist = "Artist",
        )
        val queue = PlaybackQueueSnapshot(
            items = persistentListOf(
                PlaybackQueueItem(
                    queueItemId = "q-1",
                    song = song,
                    section = QueueSection.CURRENT,
                    originalIndex = 0,
                ),
            ),
            currentIndex = 0,
        )
        var currentServer: ServerId? = subsonicServer
        var currentPlayback = PlaybackUiState(
            currentSong = song,
            isPlaying = true,
            isConnected = true,
            offlineMode = true,
            queueSnapshot = queue,
        )

        val provider = AppAutomationStateProvider(
            activeServerIdProvider = { currentServer },
            sessionEpochProvider = { 7L },
            playbackStateProvider = { currentPlayback },
            currentRouteProvider = { "MainActivity" },
        )

        val playingSnapshot = provider.currentHostState()
        assertEquals("MainActivity", playingSnapshot.currentRoute)
        assertEquals("srv-prod-1", playingSnapshot.activeServerId)
        assertNull(playingSnapshot.activeAccountRef)
        assertEquals(AppAutomationStateProvider.PLAYBACK_STATE_PLAYING, playingSnapshot.playbackState)
        assertEquals(AppAutomationStateProvider.SERVER_KIND_SUBSONIC, playingSnapshot.extras[AppAutomationStateProvider.EXTRA_SERVER_KIND])
        assertEquals("7", playingSnapshot.extras[AppAutomationStateProvider.EXTRA_SESSION_EPOCH])
        assertEquals("true", playingSnapshot.extras[AppAutomationStateProvider.EXTRA_PLAYBACK_CONNECTED])
        assertEquals("true", playingSnapshot.extras[AppAutomationStateProvider.EXTRA_HAS_CURRENT_SONG])
        assertEquals("1", playingSnapshot.extras[AppAutomationStateProvider.EXTRA_QUEUE_SIZE])
        assertEquals("true", playingSnapshot.extras[AppAutomationStateProvider.EXTRA_OFFLINE_MODE])
        assertEquals("false", playingSnapshot.extras[AppAutomationStateProvider.EXTRA_HAS_PLAYBACK_ERROR])
        assertEquals("song-42", playingSnapshot.extras[AppAutomationStateProvider.EXTRA_CURRENT_SONG_ID])

        currentServer = ServerId("${ServerId.LOCAL_PREFIX}folder-1")
        currentPlayback = currentPlayback.copy(isPlaying = false, isBuffering = true)
        val bufferingSnapshot = provider.currentHostState()
        assertEquals(AppAutomationStateProvider.PLAYBACK_STATE_BUFFERING, bufferingSnapshot.playbackState)
        assertEquals(
            AppAutomationStateProvider.SERVER_KIND_LOCAL_FOLDER,
            bufferingSnapshot.extras[AppAutomationStateProvider.EXTRA_SERVER_KIND],
        )

        currentServer = ServerId.forPlugin("demo-source")
        currentPlayback = currentPlayback.copy(isBuffering = false)
        val pausedSnapshot = provider.currentHostState()
        assertEquals(AppAutomationStateProvider.PLAYBACK_STATE_PAUSED, pausedSnapshot.playbackState)
        assertEquals(
            AppAutomationStateProvider.SERVER_KIND_PLUGIN,
            pausedSnapshot.extras[AppAutomationStateProvider.EXTRA_SERVER_KIND],
        )

        currentPlayback = currentPlayback.copy(errorMessage = "decoder failed")
        val errorSnapshot = provider.currentHostState()
        assertEquals(AppAutomationStateProvider.PLAYBACK_STATE_ERROR, errorSnapshot.playbackState)
        assertEquals("true", errorSnapshot.extras[AppAutomationStateProvider.EXTRA_HAS_PLAYBACK_ERROR])
    }
}
