package com.amplayer.navidrome.core.playback.lyrics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Coordinates status bar lyrics / OPPO ColorOS Fluid Cloud broadcasts across registered
 * [StatusBarLyricsSink] implementations (M6.12).
 *
 * Strict zero-overhead guarantee:
 * - Disabled by default (`isEnabled == false`).
 * - While disabled, **0 IPC / 0 broadcasts / 0 notifications** are dispatched on lyric updates,
 *   track transitions, or play/pause toggles.
 * - Switching from enabled -> disabled emits a single clear signal if a lyric was actively shown,
 *   then silences all further traffic.
 */
class StatusBarLyricsBridge(
    initialSinks: List<StatusBarLyricsSink> = emptyList(),
) {
    private val sinks = CopyOnWriteArrayList<StatusBarLyricsSink>(initialSinks)

    private val _isEnabled = MutableStateFlow(false)
    val isEnabled: StateFlow<Boolean> = _isEnabled.asStateFlow()

    private val _lastPublishedLine = MutableStateFlow<String?>(null)
    val lastPublishedLine: StateFlow<String?> = _lastPublishedLine.asStateFlow()

    @Volatile
    private var currentTitle: String? = null

    @Volatile
    private var currentArtist: String? = null

    @Volatile
    private var isPlaying: Boolean = false

    @Volatile
    private var hasActiveDisplay: Boolean = false

    fun registerSink(sink: StatusBarLyricsSink) {
        if (sinks.none { it.id == sink.id }) {
            sinks.add(sink)
        }
    }

    fun unregisterSink(sinkId: String) {
        sinks.removeAll { it.id == sinkId }
    }

    fun setEnabled(enabled: Boolean) {
        val previous = _isEnabled.value
        _isEnabled.value = enabled
        if (previous && !enabled && hasActiveDisplay) {
            clearInternal()
        }
    }

    /**
     * Updates active track metadata and clears stale status bar lyrics on track change.
     */
    fun onTrackChanged(
        title: String?,
        artist: String?,
    ) {
        currentTitle = title
        currentArtist = artist
        if (!_isEnabled.value) return
        if (hasActiveDisplay) {
            clearInternal()
        }
    }

    /**
     * Synchronizes playback pause/resume state; clears status bar lyric immediately on pause.
     */
    fun onPlaybackStateChanged(playing: Boolean) {
        isPlaying = playing
        if (!_isEnabled.value) return
        if (!playing && hasActiveDisplay) {
            clearInternal()
        }
    }

    /**
     * Pushes a live lyric line to all registered sinks when enabled and playing.
     * Blank/null lines clear the active display; duplicate lines are deduplicated.
     */
    fun updateLiveLyricLine(
        lyricLine: String?,
        title: String? = currentTitle,
        artist: String? = currentArtist,
    ) {
        if (!_isEnabled.value) return

        val normalized = lyricLine?.trim().orEmpty()
        if (normalized.isEmpty() || !isPlaying) {
            if (hasActiveDisplay) {
                clearInternal()
            }
            return
        }

        if (hasActiveDisplay && _lastPublishedLine.value == normalized && title == currentTitle && artist == currentArtist) {
            return
        }

        currentTitle = title
        currentArtist = artist
        val payload = LiveLyricPayload(
            lyricLine = normalized,
            title = title,
            artist = artist,
            isPlaying = true,
        )
        sinks.forEach { sink ->
            runCatching { sink.onLyricUpdate(payload) }
        }
        hasActiveDisplay = true
        _lastPublishedLine.value = normalized
    }

    fun clear() {
        if (!_isEnabled.value && !hasActiveDisplay) return
        if (hasActiveDisplay) {
            clearInternal()
        }
    }

    private fun clearInternal() {
        sinks.forEach { sink ->
            runCatching { sink.onClear() }
        }
        hasActiveDisplay = false
        _lastPublishedLine.value = null
    }
}
