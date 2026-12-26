package com.amplayer.navidrome.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.sync.ScrobbleDiagnostics
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.SettingsToggleRow
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal const val TARGET_SCROBBLE_HISTORY_SYNC: String = "settings.playback_audio.scrobble_history_sync"

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ScrobbleUiEntryPoint {
    fun playbackSettingsRepository(): PlaybackSettingsRepository
    fun syncMutationRepository(): SyncMutationRepository
    fun scrobbleDiagnostics(): ScrobbleDiagnostics
}

@Composable
internal fun ScrobbleHistorySettingsSection(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val entryPoint: ScrobbleUiEntryPoint? = remember(context) {
        try {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                ScrobbleUiEntryPoint::class.java,
            )
        } catch (_: Throwable) {
            null
        }
    }
    val settings by (entryPoint?.playbackSettingsRepository()?.settings ?: remember { MutableStateFlow(PlaybackSettings()) })
        .collectAsStateWithLifecycle(initialValue = PlaybackSettings())
    val scope = rememberCoroutineScope()

    ScrobbleHistorySettingsContent(
        syncEnabled = settings.scrobbleHistorySyncEnabled,
        onSetSyncEnabled = { enabled ->
            DebugEventRecorder.log("SETTINGS", "ScrobbleHistorySyncEnabled -> $enabled")
            scope.launch {
                entryPoint?.playbackSettingsRepository()?.updateScrobbleHistorySyncEnabled(enabled)
            }
        },
        modifier = modifier,
    )
}

@Composable
internal fun ScrobbleHistorySettingsContent(
    syncEnabled: Boolean,
    onSetSyncEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    WeiloMochiListSection(
        header = stringResource(R.string.settings_scrobble_section_header),
        footer = stringResource(R.string.settings_scrobble_section_footer),
        modifier = modifier,
    ) {
        SettingsToggleRow(
            title = stringResource(R.string.settings_scrobble_sync_title),
            subtitle = stringResource(R.string.settings_scrobble_sync_subtitle),
            checked = syncEnabled,
            testTag = "settings_scrobble_history_sync_switch",
            automationTargetId = TARGET_SCROBBLE_HISTORY_SYNC,
            onCheckedChange = onSetSyncEnabled,
        )
    }
}
