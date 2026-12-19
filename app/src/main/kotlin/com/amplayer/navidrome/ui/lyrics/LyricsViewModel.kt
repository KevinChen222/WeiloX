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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Dedicated Hilt ViewModel for M5 Live Lyrics state, per-song timing offset persistence, and
 * optional external provider preferences — cleanly isolated from [com.amplayer.navidrome.ui.LibraryBrowseViewModel],
 * [com.amplayer.navidrome.ui.ServerSessionViewModel], and [com.amplayer.navidrome.ui.UiSettingsViewModel].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LyricsViewModel internal constructor(
    private val playbackController: PlaybackController,
    private val lyricsRepository: LyricsRepository,
    private val lyricsPreferencesRepository: LyricsPreferencesRepository,
    playbackSettingsRepository: PlaybackSettingsRepository,
    networkStreamPolicy: NetworkStreamPolicy,
    scopeOverride: CoroutineScope?,
    preloadDebounceMs: Long = LYRICS_PRELOAD_DEBOUNCE_MS,
) : ViewModel() {

    @Inject
    constructor(
        playbackController: PlaybackController,
        lyricsRepository: LyricsRepository,
        lyricsPreferencesRepository: LyricsPreferencesRepository,
        playbackSettingsRepository: PlaybackSettingsRepository,
        networkStreamPolicy: NetworkStreamPolicy,
    ) : this(
        playbackController = playbackController,
        lyricsRepository = lyricsRepository,
        lyricsPreferencesRepository = lyricsPreferencesRepository,
        playbackSettingsRepository = playbackSettingsRepository,
        networkStreamPolicy = networkStreamPolicy,
        scopeOverride = null,
        preloadDebounceMs = LYRICS_PRELOAD_DEBOUNCE_MS,
    )

    private val scope: CoroutineScope = scopeOverride ?: viewModelScope

    // Null keeps retry usable for older hosts that haven't connected panel visibility yet.
    private val panelVisible = MutableStateFlow<Boolean?>(null)
    private val refreshRequests = MutableSharedFlow<LyricsSongKey>(extraBufferCapacity = 1)
    private val offsetCommands = Channel<OffsetCommand>(Channel.UNLIMITED)

    val preferences: StateFlow<LyricsPreferences> = lyricsPreferencesRepository.preferences
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LyricsPreferences(),
        )

    private val remoteAvailable = combine(
        playbackSettingsRepository.settings.map { !it.offlineMode }.distinctUntilChanged(),
        networkStreamPolicy.hasNetwork,
    ) { onlineMode, hasNetwork -> onlineMode && hasNetwork }
        .onStart { emit(false) }
        .distinctUntilChanged()

    private val playbackSignal = playbackController.playbackState
        .map { playback ->
            PlaybackLyricsSignal(
                song = playback.currentSong,
                isPlaying = playback.isPlaying,
                isBuffering = playback.isBuffering,
                statusBarEnabled = playback.statusBarLyricsEnabled,
                offlineMode = playback.offlineMode,
            )
        }
        .distinctUntilChanged()

    private val requests = combine(
        playbackSignal,
        panelVisible,
        remoteAvailable,
    ) { signal, visible, remoteAllowed ->
        signal.song?.let { song ->
            LyricsRequest.forPlayback(
                song = song,
                panelVisible = visible,
                statusBarEnabled = signal.statusBarEnabled,
                remoteAllowed = remoteAllowed && !signal.offlineMode,
                isPlaybackActive = signal.isPlaying || signal.isBuffering,
                isPlaying = signal.isPlaying,
                isBuffering = signal.isBuffering,
                preloadDebounceMs = preloadDebounceMs,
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
            inactiveLineBlurEnabled = prefs.inactiveLineBlurEnabled,
            keepScreenOn = prefs.keepScreenOn,
        )
    }.stateIn(
        scope = scope,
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
        scope.launch {
            playbackController.playbackState
                .map { it.statusBarLyricsEnabled }
                .distinctUntilChanged()
                .flatMapLatest { enabled ->
                    if (!enabled) {
                        emptyFlow()
                    } else {
                        combine(
                            playbackController.playbackState,
                            lyricsState,
                        ) { playback, lyrics ->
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
                        }.distinctUntilChanged()
                    }
                }
                .collect { lineText ->
                    playbackController.updateLiveLyricLine(lineText.ifBlank { null })
                }
        }

        // Process offset deltas and resets sequentially in tap order without reading stale UI state.
        scope.launch {
            for (command in offsetCommands) {
                try {
                    when (command) {
                        is OffsetCommand.Adjust -> lyricsRepository.adjustUserOffsetMs(
                            serverId = command.serverId,
                            songId = command.songId,
                            deltaMs = command.deltaMs,
                        )
                        is OffsetCommand.Reset -> lyricsRepository.updateUserOffsetMs(
                            serverId = command.serverId,
                            songId = command.songId,
                            offsetMs = 0L,
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // Preserve the consumer loop so later offset commands still execute.
                }
            }
        }
    }

    /** Zero-recomposition high-precision read for `AppleMusicLyricsView`'s `PositionProvider` lambda. */
    fun currentPositionMs(): Long = playbackController.currentInterpolatedPositionMs()

    fun toggleTranslation() {
        val next = !preferences.value.showTranslation
        scope.launch {
            lyricsPreferencesRepository.setShowTranslation(next)
        }
    }

    fun toggleRomanization() {
        val next = !preferences.value.showRomanization
        scope.launch {
            lyricsPreferencesRepository.setShowRomanization(next)
        }
    }

    fun toggleInactiveLineBlur() {
        val next = !preferences.value.inactiveLineBlurEnabled
        scope.launch {
            lyricsPreferencesRepository.setInactiveLineBlurEnabled(next)
        }
    }

    fun toggleKeepScreenOn() {
        val next = !preferences.value.keepScreenOn
        scope.launch {
            lyricsPreferencesRepository.setKeepScreenOn(next)
        }
    }

    fun adjustOffsetMs(deltaMs: Long) {
        val song = lyricsState.value.song ?: return
        offsetCommands.trySend(
            OffsetCommand.Adjust(
                serverId = song.serverId,
                songId = song.id,
                deltaMs = deltaMs,
            ),
        )
    }

    fun resetOffsetMs() {
        val song = lyricsState.value.song ?: return
        offsetCommands.trySend(
            OffsetCommand.Reset(
                serverId = song.serverId,
                songId = song.id,
            ),
        )
    }

    fun refreshLyrics() {
        val song = playbackController.playbackState.value.currentSong ?: return
        refreshRequests.tryEmit(song.lyricsKey())
    }

    fun setEnableLrcLib(enabled: Boolean) {
        scope.launch {
            lyricsPreferencesRepository.setEnableLrcLib(enabled)
        }
    }

    fun setEnableAmllTtmlDb(enabled: Boolean) {
        scope.launch {
            lyricsPreferencesRepository.setEnableAmllTtmlDb(enabled)
        }
    }

    fun setShowTranslation(show: Boolean) {
        scope.launch {
            lyricsPreferencesRepository.setShowTranslation(show)
        }
    }

    fun setShowRomanization(show: Boolean) {
        scope.launch {
            lyricsPreferencesRepository.setShowRomanization(show)
        }
    }

    fun setInactiveLineBlurEnabled(enabled: Boolean) {
        scope.launch {
            lyricsPreferencesRepository.setInactiveLineBlurEnabled(enabled)
        }
    }

    fun setKeepScreenOn(enabled: Boolean) {
        scope.launch {
            lyricsPreferencesRepository.setKeepScreenOn(enabled)
        }
    }

    private data class PlaybackLyricsSignal(
        val song: Song?,
        val isPlaying: Boolean,
        val isBuffering: Boolean,
        val statusBarEnabled: Boolean,
        val offlineMode: Boolean,
    )

    private sealed interface OffsetCommand {
        val serverId: ServerId
        val songId: String

        data class Adjust(
            override val serverId: ServerId,
            override val songId: String,
            val deltaMs: Long,
        ) : OffsetCommand

        data class Reset(
            override val serverId: ServerId,
            override val songId: String,
        ) : OffsetCommand
    }
}

internal typealias LyricsSongKey = Pair<ServerId, String>

internal fun Song.lyricsKey(): LyricsSongKey = serverId to id

internal const val LYRICS_PRELOAD_DEBOUNCE_MS: Long = 200L

internal data class LyricsRequest(
    val song: Song,
    val automaticMode: LyricsLookupMode,
    val refreshMode: LyricsLookupMode?,
    val preloadDebounceMs: Long = 0L,
) {
    companion object {
        fun forPlayback(
            song: Song,
            panelVisible: Boolean?,
            statusBarEnabled: Boolean,
            remoteAllowed: Boolean,
            isPlaybackActive: Boolean = false,
            isPlaying: Boolean = isPlaybackActive,
            isBuffering: Boolean = false,
            preloadDebounceMs: Long = LYRICS_PRELOAD_DEBOUNCE_MS,
        ): LyricsRequest {
            val mode = if (remoteAllowed) LyricsLookupMode.ONLINE else LyricsLookupMode.LOCAL_ONLY
            // Defer background plugin lyrics lookups until audio is actually ready/playing so
            // getLyric never contends with getMediaSource during buffering/resolution, unless
            // the user explicitly has the lyrics panel open.
            val isPluginReady = isPlaying && !isBuffering
            val immediateDemand = if (song.serverId.isPluginId) {
                panelVisible == true || (statusBarEnabled && isPluginReady)
            } else {
                panelVisible == true || statusBarEnabled
            }
            val effectivePlaybackActive = if (song.serverId.isPluginId) {
                isPluginReady
            } else {
                isPlaybackActive || isPlaying || isBuffering
            }
            val shouldAutoLoad = immediateDemand || effectivePlaybackActive
            return LyricsRequest(
                song = song,
                automaticMode = if (shouldAutoLoad) mode else LyricsLookupMode.CACHE_ONLY,
                refreshMode = mode.takeUnless { panelVisible == false },
                preloadDebounceMs = if (shouldAutoLoad && !immediateDemand) {
                    preloadDebounceMs.coerceAtLeast(0L)
                } else {
                    0L
                },
            )
        }
    }
}

private sealed interface LyricsRequestSlot {
    data object Pending : LyricsRequestSlot
    data class Value(val request: LyricsRequest?) : LyricsRequestSlot
}

internal fun observeRequestedLyrics(
    requests: Flow<LyricsRequest?>,
    refreshRequests: Flow<LyricsSongKey>,
    repository: LyricsRepository,
): Flow<Pair<Song?, LyricsLoadResult>> = channelFlow {
    val latestSlot = MutableStateFlow<LyricsRequestSlot>(LyricsRequestSlot.Pending)
    launch(start = CoroutineStart.UNDISPATCHED) {
        requests.collect { req ->
            latestSlot.value = LyricsRequestSlot.Value(req)
        }
    }

    val latestRequests = latestSlot
        .filterIsInstance<LyricsRequestSlot.Value>()
        .map { it.request }
    val refreshing = MutableStateFlow(false)

    // Manual retry pipeline: cancelled when song changes, panel closes, or online eligibility changes.
    launch(start = CoroutineStart.UNDISPATCHED) {
        latestRequests
            .map { req -> req?.refreshMode?.let { mode -> req.song to mode } }
            .distinctUntilChanged { prev, next ->
                prev?.first?.lyricsKey() == next?.first?.lyricsKey() && prev?.second == next?.second
            }
            .collectLatest { target ->
                refreshing.value = false
                if (target == null) return@collectLatest
                val (song, mode) = target
                coroutineScope {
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
    }

    // Automatic lyrics pipeline: keyed ONLY by (songKey, automaticMode) so opening or closing the
    // lyrics panel while a playback-triggered preload is in-flight or cached never cancels or
    // duplicates the repository lookup.
    latestRequests
        .map { req -> req?.let { it.song to it.automaticMode } }
        .distinctUntilChanged { prev, next ->
            prev?.first?.lyricsKey() == next?.first?.lyricsKey() && prev?.second == next?.second
        }
        .collectLatest { target ->
            if (target == null) {
                send(null to LyricsLoadResult())
                return@collectLatest
            }
            val (song, mode) = target
            val debounceMs = (latestSlot.value as? LyricsRequestSlot.Value)
                ?.request
                ?.takeIf { it.song.lyricsKey() == song.lyricsKey() && it.automaticMode == mode }
                ?.preloadDebounceMs
                ?: 0L
            if (debounceMs > 0L && mode != LyricsLookupMode.CACHE_ONLY) {
                send(song to LyricsLoadResult(isLoading = refreshing.value))
                // Wake up immediately if the user opens the lyrics panel during the debounce window.
                withTimeoutOrNull(debounceMs) {
                    latestRequests.first { req ->
                        req != null &&
                            req.song.lyricsKey() == song.lyricsKey() &&
                            req.automaticMode == mode &&
                            req.preloadDebounceMs == 0L
                    }
                }
            }
            combine(repository.observeLyrics(song, mode), refreshing) { result, isRefreshing ->
                song to result.copy(isLoading = result.isLoading || isRefreshing)
            }.collect { send(it) }
        }
}
