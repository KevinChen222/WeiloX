package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.core.automation.plugintest.PluginLyricsParseTestOutcome
import com.amplayer.navidrome.core.automation.plugintest.PluginLyricsParseTestRequest
import com.amplayer.navidrome.core.automation.plugintest.PluginPlaybackContextSnapshot
import com.amplayer.navidrome.core.automation.plugintest.PluginPlaybackTestOutcome
import com.amplayer.navidrome.core.automation.plugintest.PluginPlaybackTestRequest
import com.amplayer.navidrome.core.automation.plugintest.PluginPlaybackTestSpi
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.lyrics.PluginLyricsParseInspector
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Host implementation of [PluginPlaybackTestSpi] driving the real [PlaybackController] for
 * playback/buffering/pause/resume/seek/lyrics-sync verification with cancellation-safe context
 * snapshot and restore, plus real `:core:lyrics` parse inspection via [PluginLyricsParseInspector].
 */
@Singleton
class AppPluginPlaybackTestSpi internal constructor(
    private val playbackController: PlaybackController,
    private val pluginLyricsResolver: PluginLyricsResolver?,
    private val clock: MonotonicClock,
    private val streamMusicMuteGuard: TestStreamMusicMuteGuard,
    private val progressObserveWindowMs: Long,
    private val controlTransitionTimeoutMs: Long,
) : PluginPlaybackTestSpi {

    @Inject
    constructor(
        playbackController: PlaybackController,
        pluginLyricsResolver: PluginLyricsResolver,
        clock: MonotonicClock,
        streamMusicMuteGuard: TestStreamMusicMuteGuard,
    ) : this(
        playbackController = playbackController,
        pluginLyricsResolver = pluginLyricsResolver,
        clock = clock,
        streamMusicMuteGuard = streamMusicMuteGuard,
        progressObserveWindowMs = DEFAULT_PROGRESS_OBSERVE_MS,
        controlTransitionTimeoutMs = DEFAULT_CONTROL_TRANSITION_TIMEOUT_MS,
    )

    private data class CapturedPlaybackContext(
        val songs: List<Song>,
        val currentIndex: Int,
        val sourceContext: QueueSourceContext?,
        val wasPlaying: Boolean,
        val positionMs: Long,
        val shuffleEnabled: Boolean,
    )

    private val snapshotLock = Any()
    private val snapshotSeq = AtomicLong(0L)
    private val capturedSnapshots = object : LinkedHashMap<String, CapturedPlaybackContext>(8, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, CapturedPlaybackContext>?,
        ): Boolean = size > MAX_RETAINED_SNAPSHOTS
    }

    override suspend fun capturePlaybackContext(): PluginPlaybackContextSnapshot? {
        val state = playbackController.playbackState.value
        val songs = state.queueSnapshot.items.map { it.song }
        val positionMs = state.positionMs.coerceAtLeast(0L)
        val snapshotId = "pb_snap_${snapshotSeq.incrementAndGet()}"
        synchronized(snapshotLock) {
            capturedSnapshots[snapshotId] = CapturedPlaybackContext(
                songs = songs,
                currentIndex = state.queueSnapshot.currentIndex,
                sourceContext = state.queueSnapshot.sourceContext,
                wasPlaying = state.isPlaying,
                positionMs = positionMs,
                shuffleEnabled = state.isShuffleEnabled,
            )
        }
        return PluginPlaybackContextSnapshot(
            snapshotId = snapshotId,
            wasPlaying = state.isPlaying,
            queueSize = songs.size,
            currentSongId = state.currentSong?.id,
            positionMs = positionMs,
        )
    }

    override suspend fun restorePlaybackContext(snapshot: PluginPlaybackContextSnapshot): Boolean =
        withContext(NonCancellable) {
            val captured = synchronized(snapshotLock) { capturedSnapshots.remove(snapshot.snapshotId) }
                ?: return@withContext false
            runSuspendCatching {
                if (captured.songs.isEmpty()) {
                    playbackController.stopAndClearQueue()
                } else {
                    val safeIndex = captured.currentIndex.coerceIn(0, captured.songs.lastIndex)
                    playbackController.playSongsAtPosition(
                        songs = captured.songs,
                        startIndex = safeIndex,
                        sourceContext = captured.sourceContext,
                        shuffle = captured.shuffleEnabled,
                        initialPositionMs = captured.positionMs,
                    )
                    if (!captured.wasPlaying) {
                        playbackController.pause()
                    }
                }
            }.isSuccess
        }

    override suspend fun testTrackPlayback(request: PluginPlaybackTestRequest): PluginPlaybackTestOutcome =
        streamMusicMuteGuard.withMutedIfRequested(request.muteDuringTest) {
            testTrackPlaybackInternal(request)
        }.value

    private suspend fun testTrackPlaybackInternal(request: PluginPlaybackTestRequest): PluginPlaybackTestOutcome {
        val startMono = clock.elapsedRealtimeMillis()
        val effectiveTimeoutMs = request.timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        val song = Song(
            id = request.resolvedTrack.entityId,
            serverId = ServerId(request.serverId),
            title = request.resolvedTrack.title,
            displayArtist = request.resolvedTrack.subtitle.orEmpty(),
            sourcePayloadJson = request.resolvedTrack.sourcePayloadJson,
        )

        val checks = ArrayList<PluginTestContractCheck>()
        val hints = ArrayList<String>()
        var bufferingObserved = false
        var playingObserved = false
        var pauseResumeVerified = false
        var seekVerified = false
        var positionProgressedMs = 0L
        var lyricsLineCount: Int? = null
        var lyricsSyncVerified = false
        var streamFormat: String? = null
        var resolvedQuality: String? = null
        var playbackErrorCode: String? = null
        var businessErrorCode: String? = null
        var errorMessage: String? = null
        var failedStage: String? = null
        var rootCause: PluginTestRootCauseCategory? = null

        runSuspendCatching {
            playbackController.connect()
            playbackController.clearError()
            playbackController.playSongs(songs = listOf(song), startIndex = 0, shuffle = false)
        }.onFailure { err ->
            return PluginPlaybackTestOutcome(
                ok = false,
                durationMs = (clock.elapsedRealtimeMillis() - startMono).coerceAtLeast(0L),
                playbackErrorCode = "PLAYBACK_DISPATCH_ERROR",
                failedStage = "playback_dispatch",
                rootCauseCategory = PluginTestRootCauseCategory.PLAYBACK_ENGINE_ERROR,
                actual = "Failed to start playback: ${err.message ?: err.javaClass.simpleName}",
                contractChecks = listOf(
                    PluginTestContractCheck(
                        checkId = "playback_dispatch",
                        passed = false,
                        expected = "PlaybackController accepts playSongs",
                        actual = err.message ?: err.javaClass.simpleName,
                    ),
                ),
                verifiableFixHints = listOf("Verify PlaybackService connection and track sourcePayloadJson"),
            )
        }

        val playingState = withTimeoutOrNull(effectiveTimeoutMs) {
            playbackController.playbackState.firstOrNull { state ->
                val matchesSong = state.currentSong?.id == song.id
                if (matchesSong && state.isBuffering) {
                    bufferingObserved = true
                }
                if (state.errorMessage != null || state.errorPluginCode != null) {
                    errorMessage = state.errorMessage
                    businessErrorCode = state.errorPluginCode?.name
                    playbackErrorCode = state.errorPluginCode?.name ?: "PLAYBACK_ERROR"
                    true
                } else if (matchesSong && state.isPlaying) {
                    playingObserved = true
                    true
                } else {
                    false
                }
            }
        }

        if (playingState == null && errorMessage == null && !playingObserved) {
            failedStage = "playback_start_timeout"
            playbackErrorCode = "TIMEOUT"
            rootCause = PluginTestRootCauseCategory.PLAYBACK_ENGINE_ERROR
            errorMessage = "Track did not enter playing state within ${effectiveTimeoutMs}ms"
            hints += "Check stream URL reachability, headers, codec compatibility, and PlaybackService logs"
        } else if (errorMessage != null || playbackErrorCode != null) {
            failedStage = "playback_start"
            rootCause = classifyPlaybackRootCause(playingState?.errorPluginCode)
            hints += "Inspect playback error '${playbackErrorCode ?: errorMessage}' during track start"
        }

        val currentAfterStart = playbackController.playbackState.value
        streamFormat = currentAfterStart.activeStreamSpec?.activeFormat?.name?.lowercase()
        resolvedQuality = currentAfterStart.activeStreamSpec?.bitRateKbps?.let { "${it}kbps" }
            ?: currentAfterStart.streamingQualityCeiling.wireKey

        checks += PluginTestContractCheck(
            checkId = "playback_no_error",
            passed = errorMessage == null && playbackErrorCode == null,
            expected = "error=none",
            actual = playbackErrorCode ?: errorMessage ?: "none",
        )

        if (playingObserved && errorMessage == null) {
            val initialPos = currentAfterStart.positionMs.coerceAtLeast(0L)
            val progressedState = withTimeoutOrNull(progressObserveWindowMs) {
                playbackController.playbackState.firstOrNull { state ->
                    state.currentSong?.id == song.id && (
                        state.errorMessage != null ||
                            state.positionMs > initialPos
                        )
                }
            }
            if (progressedState?.errorMessage != null) {
                errorMessage = progressedState.errorMessage
                businessErrorCode = progressedState.errorPluginCode?.name
                playbackErrorCode = progressedState.errorPluginCode?.name ?: "PLAYBACK_ERROR"
                failedStage = "playback_progress"
                rootCause = classifyPlaybackRootCause(progressedState.errorPluginCode)
            } else {
                val endPos = (progressedState ?: playbackController.playbackState.value).positionMs.coerceAtLeast(0L)
                positionProgressedMs = (endPos - initialPos).coerceAtLeast(0L)
            }

            if (request.verifyPauseResume && errorMessage == null) {
                pauseResumeVerified = verifyPauseResume(song.id)
                checks += PluginTestContractCheck(
                    checkId = "playback_pause_resume",
                    passed = pauseResumeVerified,
                    expected = "pause -> !isPlaying, play -> isPlaying",
                    actual = "pauseResumeVerified=$pauseResumeVerified",
                )
                if (!pauseResumeVerified && failedStage == null) {
                    failedStage = "playback_pause_resume"
                    rootCause = PluginTestRootCauseCategory.PLAYBACK_ENGINE_ERROR
                    hints += "PlaybackController did not transition through pause and resume within ${controlTransitionTimeoutMs}ms"
                }
            }

            val seekTarget = request.seekTargetMs
            if (seekTarget != null && errorMessage == null) {
                val duration = playbackController.playbackState.value.durationMs
                val boundedTarget = if (duration > 0L) seekTarget.coerceIn(0L, duration) else seekTarget.coerceAtLeast(0L)
                seekVerified = verifySeek(song.id, boundedTarget)
                checks += PluginTestContractCheck(
                    checkId = "playback_seek",
                    passed = seekVerified,
                    expected = "positionMs near ${boundedTarget}ms",
                    actual = "positionMs=${playbackController.playbackState.value.positionMs}ms",
                )
                if (!seekVerified && failedStage == null) {
                    failedStage = "playback_seek"
                    rootCause = PluginTestRootCauseCategory.PLAYBACK_ENGINE_ERROR
                    hints += "Seek to ${boundedTarget}ms was not reflected in PlaybackController state"
                }
            }

            if (request.verifyLyricsSync && errorMessage == null) {
                val (lineCount, syncOk, syncNote) = verifyLyricsSync(song, playbackController.playbackState.value.positionMs)
                lyricsLineCount = lineCount
                lyricsSyncVerified = syncOk
                checks += PluginTestContractCheck(
                    checkId = "playback_lyrics_sync",
                    passed = syncOk,
                    expected = "synced lyrics parsed and resolvable at active playback position",
                    actual = syncNote,
                )
                if (!syncOk && failedStage == null) {
                    failedStage = "playback_lyrics_sync"
                    rootCause = PluginTestRootCauseCategory.HOST_PARSE_FAILURE
                    hints += "Verify plugin getLyric returns synced timestamps matching the playing track"
                }
            }
        }

        val allChecksPassed = checks.all { it.passed }
        val overallOk = playingObserved && errorMessage == null && allChecksPassed
        val actualSummary = errorMessage
            ?: "playing=$playingObserved, buffering=$bufferingObserved, progressedMs=$positionProgressedMs, pauseResume=$pauseResumeVerified, seek=$seekVerified"

        return PluginPlaybackTestOutcome(
            ok = overallOk,
            streamFormat = streamFormat,
            resolvedQuality = resolvedQuality,
            bufferingObserved = bufferingObserved,
            playingObserved = playingObserved,
            pauseResumeVerified = pauseResumeVerified,
            seekVerified = seekVerified,
            positionProgressedMs = positionProgressedMs,
            lyricsLineCount = lyricsLineCount,
            lyricsSyncVerified = lyricsSyncVerified,
            durationMs = (clock.elapsedRealtimeMillis() - startMono).coerceAtLeast(0L),
            businessErrorCode = businessErrorCode,
            playbackErrorCode = playbackErrorCode,
            failedStage = if (overallOk) null else failedStage,
            rootCauseCategory = if (overallOk) null else rootCause,
            actual = actualSummary,
            contractChecks = checks,
            verifiableFixHints = hints,
        )
    }

    override suspend fun inspectLyricsParse(request: PluginLyricsParseTestRequest): PluginLyricsParseTestOutcome {
        val probe = request.lyricProbe
        val song = Song(
            id = request.trackId,
            serverId = ServerId.forPlugin(request.pluginId),
            title = request.trackId,
            displayArtist = "",
        )
        val comparison = probe.rawLyrics?.let { raw ->
            PluginLyricsParseInspector.parseRawLyrics(song = song, raw = raw)
        } ?: PluginLyricsParseInspector.parseRawText(
            song = song,
            rawText = probe.rawLyricText,
            preferYrc = probe.hasRawYrc,
            translationText = probe.translationText,
        )
        val checks = buildList {
            add(
                PluginTestContractCheck(
                    checkId = "lyrics_non_empty",
                    passed = !comparison.isEmptyResult && comparison.contentLineCount > 0,
                    expected = "contentLineCount >= 1",
                    actual = "contentLineCount=${comparison.contentLineCount}",
                ),
            )
            add(
                PluginTestContractCheck(
                    checkId = "lyrics_timestamps_valid",
                    passed = comparison.timestampAnomalies.isEmpty(),
                    expected = "0 timestamp anomalies",
                    actual = if (comparison.timestampAnomalies.isEmpty()) {
                        "0 anomalies"
                    } else {
                        "${comparison.timestampAnomalies.size} anomalies (${comparison.timestampAnomalies.first()})"
                    },
                ),
            )
            if (probe.hasRawYrc) {
                add(
                    PluginTestContractCheck(
                        checkId = "lyrics_word_timing_parsed",
                        passed = comparison.wordTimedLineCount > 0,
                        expected = "wordTimedLineCount >= 1",
                        actual = "wordTimedLineCount=${comparison.wordTimedLineCount}",
                    ),
                )
            }
            if (probe.hasTranslation) {
                add(
                    PluginTestContractCheck(
                        checkId = "lyrics_translation_preserved",
                        passed = comparison.hasTranslation,
                        expected = "hasTranslation=true",
                        actual = "hasTranslation=${comparison.hasTranslation}",
                    ),
                )
            }
        }
        return PluginLyricsParseTestOutcome(
            ok = comparison.ok && checks.all { it.passed },
            parsedLineCount = comparison.contentLineCount,
            wordTimedLineCount = comparison.wordTimedLineCount,
            hasTranslation = comparison.hasTranslation,
            parserFormat = comparison.parserFormat,
            errorMessage = comparison.errorMessage,
            contractChecks = checks,
        )
    }

    private suspend fun verifyPauseResume(songId: String): Boolean {
        playbackController.pause()
        val paused = withTimeoutOrNull(controlTransitionTimeoutMs) {
            playbackController.playbackState.firstOrNull { state ->
                state.currentSong?.id == songId && !state.isPlaying && state.errorMessage == null
            }
        } != null
        if (!paused) return false
        playbackController.play()
        return withTimeoutOrNull(controlTransitionTimeoutMs) {
            playbackController.playbackState.firstOrNull { state ->
                state.currentSong?.id == songId && state.isPlaying && state.errorMessage == null
            }
        } != null
    }

    private suspend fun verifySeek(songId: String, targetMs: Long): Boolean {
        playbackController.seekTo(targetMs)
        return withTimeoutOrNull(controlTransitionTimeoutMs) {
            playbackController.playbackState.firstOrNull { state ->
                state.currentSong?.id == songId &&
                    state.errorMessage == null &&
                    abs(state.positionMs - targetMs) <= SEEK_TOLERANCE_MS
            }
        } != null
    }

    private suspend fun verifyLyricsSync(song: Song, positionMs: Long): Triple<Int?, Boolean, String> {
        val resolver = pluginLyricsResolver
            ?: return Triple(null, false, "PluginLyricsResolver is unavailable")
        val raw = runSuspendCatching { resolver.fetchRawLyrics(song) }.getOrNull()
            ?: return Triple(0, false, "getLyric returned null")
        val comparison = PluginLyricsParseInspector.parseRawLyrics(song, raw)
        val track = comparison.parsedTrack
        if (!comparison.ok || track == null || !comparison.isSynced) {
            return Triple(
                comparison.contentLineCount,
                false,
                comparison.errorMessage ?: "format=${comparison.parserFormat}, synced=${comparison.isSynced}",
            )
        }
        val activeIndex = track.activeLineIndexAt(positionMs)
        return Triple(
            comparison.contentLineCount,
            true,
            "format=${comparison.parserFormat}, lines=${comparison.contentLineCount}, activeIndex=$activeIndex",
        )
    }

    private fun classifyPlaybackRootCause(pluginCode: PluginErrorCode?): PluginTestRootCauseCategory = when (pluginCode) {
        PluginErrorCode.AUTH_REQUIRED,
        PluginErrorCode.AUTH_EXPIRED,
        PluginErrorCode.VERIFICATION_REQUIRED,
        -> PluginTestRootCauseCategory.AUTH_EXPIRED_OR_MISSING
        PluginErrorCode.RATE_LIMITED -> PluginTestRootCauseCategory.RATE_LIMITED
        PluginErrorCode.GEO_RESTRICTED,
        PluginErrorCode.SUBSCRIPTION_REQUIRED,
        PluginErrorCode.UNAVAILABLE,
        PluginErrorCode.NETWORK,
        -> PluginTestRootCauseCategory.UPSTREAM_PLATFORM_ERROR
        else -> PluginTestRootCauseCategory.PLAYBACK_ENGINE_ERROR
    }

    companion object {
        private const val MAX_RETAINED_SNAPSHOTS: Int = 8
        private const val MIN_TIMEOUT_MS: Long = 500L
        private const val MAX_TIMEOUT_MS: Long = 60_000L
        private const val DEFAULT_PROGRESS_OBSERVE_MS: Long = 1_500L
        private const val DEFAULT_CONTROL_TRANSITION_TIMEOUT_MS: Long = 3_000L
        private const val SEEK_TOLERANCE_MS: Long = 2_500L

        internal fun createForTesting(
            playbackController: PlaybackController,
            pluginLyricsResolver: PluginLyricsResolver? = null,
            clock: MonotonicClock = MonotonicClock { System.nanoTime() / 1_000_000L },
            streamMusicMuteGuard: TestStreamMusicMuteGuard = TestStreamMusicMuteGuard.NoOp,
            progressObserveWindowMs: Long = 200L,
            controlTransitionTimeoutMs: Long = 500L,
        ): AppPluginPlaybackTestSpi = AppPluginPlaybackTestSpi(
            playbackController = playbackController,
            pluginLyricsResolver = pluginLyricsResolver,
            clock = clock,
            streamMusicMuteGuard = streamMusicMuteGuard,
            progressObserveWindowMs = progressObserveWindowMs,
            controlTransitionTimeoutMs = controlTransitionTimeoutMs,
        )
    }
}
