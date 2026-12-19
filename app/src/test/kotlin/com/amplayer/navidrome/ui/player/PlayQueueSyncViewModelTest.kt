package com.amplayer.navidrome.ui.player

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackRemoteQueueSyncController
import com.amplayer.navidrome.core.playback.sync.RemotePlayQueuePrompt
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import java.util.Optional
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayQueueSyncViewModelTest {

    @Test
    fun `canSyncRemotePlayQueue gates by source capability and online state and delegates actions cleanly`() {
        val subsonicId = ServerId("srv-1")
        val localId = ServerId("local:dir1")
        val pluginCapableId = ServerId.forPlugin("sync_plugin")
        val pluginPlainId = ServerId.forPlugin("plain_plugin")

        val promptFlow = MutableStateFlow<RemotePlayQueuePrompt?>(null)
        val syncingFlow = MutableStateFlow(false)
        var syncNowCount = 0
        var dismissedCount = 0
        val adopted = mutableListOf<RemotePlayQueuePrompt>()
        var lastConfig: Pair<Boolean, Boolean>? = null
        var bgCount = 0
        var fgServer: ServerId? = null

        val fakeController = object : PlaybackRemoteQueueSyncController {
            override val remotePlayQueuePrompt: StateFlow<RemotePlayQueuePrompt?> = promptFlow
            override val isSyncingRemotePlayQueue: StateFlow<Boolean> = syncingFlow
            override fun dismissRemotePlayQueuePrompt() {
                dismissedCount++
                promptFlow.value = null
            }
            override fun adoptRemotePlayQueue(prompt: RemotePlayQueuePrompt) {
                adopted.add(prompt)
            }
            override fun syncRemotePlayQueueNow() {
                syncNowCount++
            }
            override fun setCloudQueueSyncConfig(enabled: Boolean, autoResumeOnPause: Boolean) {
                lastConfig = enabled to autoResumeOnPause
            }
            override fun onAppBackgrounded() {
                bgCount++
            }
            override fun onAppForegrounded(serverId: ServerId) {
                fgServer = serverId
            }
        }

        val registry = object : SourceRegistry {
            override val sources = MutableStateFlow(persistentListOf<MusicSource>())
            override fun getSource(serverId: ServerId): MusicSource? = null
            override fun capabilitiesFor(serverId: ServerId): SourceCapabilities? = when (serverId) {
                subsonicId -> SourceCapabilities.SUBSONIC_DEFAULT
                localId -> SourceCapabilities.LOCAL_FOLDER_DEFAULT
                pluginCapableId -> SourceCapabilities.PLUGIN_DEFAULT.copy(supportsRemotePlayQueue = true)
                pluginPlainId -> SourceCapabilities.PLUGIN_DEFAULT
                else -> null
            }
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }

        val vm = CloudQueueSyncViewModel(fakeController, Optional.of(registry))

        assertTrue(vm.canSyncRemotePlayQueue(subsonicId, isOfflineMode = false, hasNetwork = true))
        assertFalse(vm.canSyncRemotePlayQueue(subsonicId, isOfflineMode = true, hasNetwork = true))
        assertFalse(vm.canSyncRemotePlayQueue(subsonicId, isOfflineMode = false, hasNetwork = false))
        assertFalse(vm.canSyncRemotePlayQueue(localId, isOfflineMode = false, hasNetwork = true))
        assertTrue(vm.canSyncRemotePlayQueue(pluginCapableId, isOfflineMode = false, hasNetwork = true))
        assertFalse(vm.canSyncRemotePlayQueue(pluginPlainId, isOfflineMode = false, hasNetwork = true))
        assertFalse(vm.canSyncRemotePlayQueue(null, isOfflineMode = false, hasNetwork = true))

        val prompt = RemotePlayQueuePrompt(
            serverId = subsonicId,
            entries = persistentListOf(Song(id = "s1", serverId = subsonicId, title = "Track", displayArtist = "Artist")),
            currentIndex = 0,
            currentSongId = "s1",
            positionMs = 12_000L,
            changedBy = "Feishin",
            changedEpochMs = 99_000L,
            signature = "sig1",
        )
        promptFlow.value = prompt
        assertEquals(prompt, vm.remotePlayQueuePrompt.value)

        vm.syncRemotePlayQueueNow()
        vm.adoptRemotePlayQueue(prompt)
        vm.dismissRemotePlayQueuePrompt()
        vm.setCloudQueueSyncConfig(enabled = true, autoResumeOnPause = true)
        vm.onAppBackgrounded()
        vm.onAppForegrounded(subsonicId)

        assertEquals(1, syncNowCount)
        assertEquals(listOf(prompt), adopted)
        assertEquals(1, dismissedCount)
        assertEquals(true to true, lastConfig)
        assertEquals(1, bgCount)
        assertEquals(subsonicId, fgServer)
    }
}
