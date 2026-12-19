package com.amplayer.navidrome.ui.player

import androidx.lifecycle.ViewModel
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackRemoteQueueSyncController
import com.amplayer.navidrome.core.playback.sync.RemotePlayQueuePrompt
import com.amplayer.navidrome.core.playback.sync.RemotePlayQueueSyncPolicy
import com.amplayer.navidrome.core.source.SourceRegistry
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Optional
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/**
 * Lightweight ViewModel exposing cross-player cloud play queue synchronization state and actions
 * for both the top shell prompt overlay and the Now Playing Queue panel.
 */
@HiltViewModel
class CloudQueueSyncViewModel @Inject constructor(
    private val syncController: PlaybackRemoteQueueSyncController,
    private val sourceRegistry: Optional<SourceRegistry>,
) : ViewModel() {

    val remotePlayQueuePrompt: StateFlow<RemotePlayQueuePrompt?> =
        syncController.remotePlayQueuePrompt

    val isSyncingRemotePlayQueue: StateFlow<Boolean> =
        syncController.isSyncingRemotePlayQueue

    fun canSyncRemotePlayQueue(
        serverId: ServerId?,
        isOfflineMode: Boolean,
        hasNetwork: Boolean = true,
    ): Boolean = RemotePlayQueueSyncPolicy.isSourceCapableAndOnline(
        serverId = serverId,
        capabilities = serverId?.let { sourceRegistry.orElse(null)?.capabilitiesFor(it) },
        isOfflineMode = isOfflineMode,
        hasNetwork = hasNetwork,
    )

    fun dismissRemotePlayQueuePrompt() = syncController.dismissRemotePlayQueuePrompt()

    fun adoptRemotePlayQueue(prompt: RemotePlayQueuePrompt) =
        syncController.adoptRemotePlayQueue(prompt)

    fun syncRemotePlayQueueNow() = syncController.syncRemotePlayQueueNow()

    fun setCloudQueueSyncConfig(enabled: Boolean, autoResumeOnPause: Boolean) =
        syncController.setCloudQueueSyncConfig(
            enabled = enabled,
            autoResumeOnPause = autoResumeOnPause,
        )

    fun onAppBackgrounded() = syncController.onAppBackgrounded()

    fun onAppForegrounded(serverId: ServerId) = syncController.onAppForegrounded(serverId)
}
