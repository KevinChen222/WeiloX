package com.amplayer.navidrome.ui.lyrics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.core.lyrics.data.LyricsLoadResult
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.lyrics.data.LyricsRepository
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.playback.PlaybackController
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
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
) : ViewModel() {

    val preferences: StateFlow<LyricsPreferences> = lyricsPreferencesRepository.preferences
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LyricsPreferences(),
        )

    private val currentSongFlow = playbackController.playbackState
        .map { it.currentSong }
        .distinctUntilChangedBy { song -> song?.let { it.serverId.value to it.id } }

    private val loadedLyricsFlow = currentSongFlow.flatMapLatest { song ->
        if (song == null) {
            flowOf(null to LyricsLoadResult())
        } else {
            lyricsRepository.observeLyrics(song).map { result -> song to result }
        }
    }

    val lyricsState: StateFlow<LyricsUiState> = combine(
        loadedLyricsFlow,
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
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = LyricsUiState(),
    )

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
                    if (track == null || !track.isSynced || !playback.isPlaying) {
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
        val song = lyricsState.value.song ?: return
        viewModelScope.launch {
            lyricsRepository.refreshLyrics(song)
        }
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
