package com.amplayer.navidrome.ui.lyrics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.core.lyrics.data.LyricsLoadResult
import com.amplayer.navidrome.core.lyrics.data.LyricsLookupMode
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.lyrics.data.LyricsRepository
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Dedicated Hilt ViewModel for M5 Live Lyrics state, per-song timing offset persistence, and
 * optional external provider preferences — cleanly isolated from [com.amplayer.navidrome.ui.LibraryBrowseViewModel],
 * [com.amplayer.navidrome.ui.ServerSessionViewModel], and [com.amplayer.navidrome.ui.UiSettingsViewModel].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LyricsViewModel @Inject constructor(
    private val playbackController: PlaybackController,
    private val lyricsRepository: LyricsRepository,
    private val lyricsPreferencesRepository: LyricsPreferencesRepository,
    playbackSettingsRepository: PlaybackSettingsRepository,
    networkStreamPolicy: NetworkStreamPolicy,
) : ViewModel() {

    // Null keeps retry usable for older hosts that haven't connected panel visibility yet.
    private val panelVisible = MutableStateFlow<Boolean?>(null)
    private val refreshRequests = MutableSharedFlow<LyricsSongKey>(extraBufferCapacity = 1)

    val preferences: StateFlow<LyricsPreferences> = lyricsPreferencesRepository.preferences
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LyricsPreferences(),
        )

    private val remoteAvailable = combine(
        playbackSettingsRepository.settings.map { !it.offlineMode }.distinctUntilChanged(),
        networkStreamPolicy.hasNetwork,
    ) { onlineMode, hasNetwork -> onlineMode && hasNetwork }
        .onStart { emit(false) }
        .distinctUntilChanged()

    private val requests = combine(
        playbackController.playbackState,
        panelVisible,
        remoteAvailable,
    ) { playback, visible, remoteAllowed ->
        playback.currentSong?.let { song ->
            LyricsRequest.forPlayback(
                song = song,
                panelVisible = visible,
                statusBarEnabled = playback.statusBarLyricsEnabled,
                remoteAllowed = remoteAllowed && !playback.offlineMode,
            )
        }
    }

    val lyricsState: StateFlow<LyricsUiState> = combine(
        observeRequestedLyrics(requests, refreshRequests, lyricsRepository),
        preferences,
    ) { (song, loadResult), prefs ->
        LyricsUiState(
            song = song,
            track = loadResult.track,
            userOffsetMs = loadResult.userOffsetMs,
            isLoading = loadResult.isLoading,
            showTranslation = prefs.showTranslation,
            showRomanization = prefs.showRomanization,
        )
    }.stateIn(
        scope = viewModelScope,
        // The host collects even in controls and queue mode. Request modes alone gate providers.
        started = SharingStarted.Eagerly,
        initialValue = LyricsUiState(),
    )

    /** Supply actual lyric-panel visibility, including false when the panel leaves the screen. */
    fun setLyricsPanelVisible(visible: Boolean) {
        panelVisible.value = visible
    }

    init {
        // M6.12: Forward active lyric line to StatusBarLyricsBridge ONLY when explicitly enabled
        viewModelScope.launch {
            combine(
                playbackController.playbackState,
                lyricsState,
            ) { playback, lyrics ->
                if (!playback.statusBarLyricsEnabled) {
                    null
                } else {
                    val track = lyrics.track
                    if (track == null || !track.isSynced || !playback.isPlaying ||
                        lyrics.song?.lyricsKey() != playback.currentSong?.lyricsKey()
                    ) {
                        ""
                    } else {
                        val effectiveMs = (playback.positionMs + lyrics.userOffsetMs).coerceAtLeast(0L)
                        val active = track.lines.lastOrNull { !it.isInterlude && it.startTimeMs <= effectiveMs }
                        active?.text.orEmpty()
                    }
                }
            }.collect { lineText ->
                if (lineText != null) {
                    playbackController.updateLiveLyricLine(lineText.ifBlank { null })
                }
            }
        }
    }

    /** Zero-recomposition high-precision read for `AppleMusicLyricsView`'s `PositionProvider` lambda. */
    fun currentPositionMs(): Long = playbackController.currentInterpolatedPositionMs()

    fun toggleTranslation() {
        val next = !preferences.value.showTranslation
        viewModelScope.launch {
            lyricsPreferencesRepository.setShowTranslation(next)
        }
    }

    fun toggleRomanization() {
        val next = !preferences.value.showRomanization
        viewModelScope.launch {
            lyricsPreferencesRepository.setShowRomanization(next)
        }
    }

    fun adjustOffsetMs(deltaMs: Long) {
        val state = lyricsState.value
        val song = state.song ?: return
        val nextOffset = (state.userOffsetMs + deltaMs).coerceIn(MIN_OFFSET_MS, MAX_OFFSET_MS)
        viewModelScope.launch {
            lyricsRepository.updateUserOffsetMs(
                serverId = song.serverId,
                songId = song.id,
                offsetMs = nextOffset,
            )
        }
    }

    fun resetOffsetMs() {
        val song = lyricsState.value.song ?: return
        viewModelScope.launch {
            lyricsRepository.updateUserOffsetMs(
                serverId = song.serverId,
                songId = song.id,
                offsetMs = 0L,
            )
        }
    }

    fun refreshLyrics() {
        val song = playbackController.playbackState.value.currentSong ?: return
        refreshRequests.tryEmit(song.lyricsKey())
    }

    fun setEnableLrcLib(enabled: Boolean) {
        viewModelScope.launch {
            lyricsPreferencesRepository.setEnableLrcLib(enabled)
        }
    }

    fun setEnableAmllTtmlDb(enabled: Boolean) {
        viewModelScope.launch {
            lyricsPreferencesRepository.setEnableAmllTtmlDb(enabled)
        }
    }

    fun setShowTranslation(show: Boolean) {
        viewModelScope.launch {
            lyricsPreferencesRepository.setShowTranslation(show)
        }
    }

    fun setShowRomanization(show: Boolean) {
        viewModelScope.launch {
            lyricsPreferencesRepository.setShowRomanization(show)
        }
    }

    companion object {
        private const val MIN_OFFSET_MS = -2_000L
        private const val MAX_OFFSET_MS = 2_000L
    }
}

internal typealias LyricsSongKey = Pair<ServerId, String>

internal fun Song.lyricsKey(): LyricsSongKey = serverId to id

internal data class LyricsRequest(
    val song: Song,
    val automaticMode: LyricsLookupMode,
    val refreshMode: LyricsLookupMode?,
) {
    companion object {
        fun forPlayback(
            song: Song,
            panelVisible: Boolean?,
            statusBarEnabled: Boolean,
            remoteAllowed: Boolean,
        ): LyricsRequest {
            val mode = if (remoteAllowed) LyricsLookupMode.ONLINE else LyricsLookupMode.LOCAL_ONLY
            return LyricsRequest(
                song = song,
                automaticMode = if (panelVisible == true || statusBarEnabled) mode else LyricsLookupMode.CACHE_ONLY,
                refreshMode = mode.takeUnless { panelVisible == false },
            )
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeRequestedLyrics(
    requests: Flow<LyricsRequest?>,
    refreshRequests: Flow<LyricsSongKey>,
    repository: LyricsRepository,
): Flow<Pair<Song?, LyricsLoadResult>> = requests
    .distinctUntilChanged { previous, next ->
        previous?.song?.lyricsKey() == next?.song?.lyricsKey() &&
            previous?.automaticMode == next?.automaticMode && previous?.refreshMode == next?.refreshMode
    }
    .flatMapLatest { request ->
        if (request == null) {
            flowOf<Pair<Song?, LyricsLoadResult>>(null to LyricsLoadResult())
        } else {
            channelFlow {
                val refreshing = MutableStateFlow(false)
                val song = request.song
                request.refreshMode?.let { mode ->
                    launch {
                        var refreshJob: Job? = null
                        refreshRequests.collect { key ->
                            if (key == song.lyricsKey() && refreshJob?.isActive != true) {
                                refreshJob = launch {
                                    refreshing.value = true
                                    try {
                                        repository.refreshLyrics(song, mode)
                                    } finally {
                                        refreshing.value = false
                                    }
                                }
                            }
                        }
                    }
                }
                combine(repository.observeLyrics(song, request.automaticMode), refreshing) { result, isRefreshing ->
                    song to result.copy(isLoading = result.isLoading || isRefreshing)
                }.collect { send(it) }
            }
        }
    }
