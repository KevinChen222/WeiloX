package com.amplayer.navidrome.core.playback.artwork

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.network.SharedOkHttpClient
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.EnumMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient

/**
 * Single-decoder muted, zero-audio-focus Media3 video pool shared exclusively between
 * Album Detail and full-screen Now Playing.
 *
 * Hard invariants enforced by construction:
 * - At most ONE [ExoPlayer] video decoder exists process-wide (`maxActiveDecoders <= 1`).
 * - Audio and text tracks are disabled, `volume = 0f`, `setHandleAudioBecomingNoisy(false)`,
 *   and `handleAudioFocus = false` so animated artwork NEVER hijacks Android audio focus.
 * - Expanded [AnimatedArtworkOwner.PLAYER] exclusively preempts [AnimatedArtworkOwner.ALBUM].
 */
@OptIn(UnstableApi::class)
@Singleton
class AnimatedArtworkVideoPool @Inject constructor(
    @ApplicationContext private val context: Context,
    @SharedOkHttpClient private val okHttpClient: OkHttpClient,
    val diskCache: AnimatedArtworkDiskCache,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null

    @Volatile
    private var session = AnimatedArtworkPoolSessionState()
    private val surfacesByOwner = EnumMap<AnimatedArtworkOwner, Surface>(AnimatedArtworkOwner::class.java)
    private var boundExoSurface: Surface? = null
    private var pendingAlbumAcquire: AnimatedArtworkAcquireRequest? = null
    private var lastPreparedAspectRatio: Float? = null
    private var lastPublishedPauseReason: String? = null
    private var warmReleaseCleanupRunnable: Runnable? = null
    private var idleDecoderReleaseRunnable: Runnable? = null

    private val _state = MutableStateFlow(AnimatedArtworkDecoderState())
    val state: StateFlow<AnimatedArtworkDecoderState> = _state.asStateFlow()

    private val playerListener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            val posMs = AnimatedArtworkExoFactory.safeCurrentPositionMs(player)
            if (session.awaitingPostSeekFrame && posMs >= POST_SEEK_FRAME_POSITION_TOLERANCE_MS) return
            commitRenderedFrameOnMain(posMs)
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width <= 0 || videoSize.height <= 0) return
            val ratio = (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
            if (!ratio.isFinite() || ratio <= 0f) return
            lastPreparedAspectRatio = ratio
            val current = _state.value
            if (matchesCurrentState(current)) _state.value = current.copy(videoAspectRatio = ratio)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) lastPublishedPauseReason = null
            session = session.onIsPlayingChanged(isPlaying)
            val current = _state.value
            if (matchesCurrentState(current)) {
                _state.value = current.copy(
                    isDecoding = session.isDecoding,
                    firstFrameRendered = if (isPlaying) session.firstFrameReady else current.firstFrameRendered,
                    hasAttachedSurface = session.hasValidSurface && session.boundSurfaceOwner == session.activeOwner,
                    currentPositionMs = AnimatedArtworkExoFactory.safeCurrentPositionMs(player),
                )
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val code = error.errorCodeName
            Log.w(TAG, "Animated artwork decode failed (owner=${session.activeOwner.wireKey}, code=$code)")
            cancelWarmReleaseCleanup(); lastPreparedAspectRatio = null; lastPublishedPauseReason = null
            session = session.onError()
            _state.value = _state.value.copy(
                firstFrameRendered = false, isDecoding = false, hasError = true, errorCode = code, currentPositionMs = 0L,
            )
            AnimatedArtworkDiagnosticsBridge.updateState(
                owner = session.activeOwner, phase = AnimatedArtworkPlaybackPhase.ERROR,
                activeDecoders = 0, firstFrameRendered = false, pauseReason = code, eventName = "decode_error",
            )
            AnimatedArtworkExoFactory.pausePlayer(player)
        }
    }

    /**
     * Claims exclusive decoder ownership for [owner] and prepares/starts muted looping playback.
     * Reuses the warm prepared decoder across `ALBUM <-> PLAYER` when [mediaUrl] matches and is valid.
     * When [restartFromBeginning] is `true`, seeks explicitly to `0L` and withholds `firstFrameRendered`
     * until frame 0 actually commits to the destination surface.
     */
    fun acquireAndPlay(
        owner: AnimatedArtworkOwner,
        requestKey: String,
        generation: Long,
        mediaUrl: String,
        headers: Map<String, String>,
        allowDiskCacheWrite: Boolean,
        cacheOnly: Boolean = false,
        mimeType: String? = null,
        restartFromBeginning: Boolean = false,
    ) {
        val req = AnimatedArtworkAcquireRequest(
            owner, requestKey, generation, mediaUrl, headers, allowDiskCacheWrite, cacheOnly, mimeType, restartFromBeginning,
        )
        runOnMain { acquireAndPlayOnMain(req) }
    }

    /** Zero-recomposition live playback position lookup for [owner] without emitting `_state`. */
    fun currentPositionMsSync(owner: AnimatedArtworkOwner): Long {
        if (owner == AnimatedArtworkOwner.NONE || session.activeOwner != owner) return 0L
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            AnimatedArtworkExoFactory.safeCurrentPositionMs(player)
        } else {
            _state.value.takeIf { it.owner == owner }?.currentPositionMs ?: 0L
        }
    }

    /**
     * Lightweight hook invoked from `TextureView.SurfaceTextureListener.onSurfaceTextureUpdated`.
     * Returns immediately with zero allocations, locks, or StateFlow emissions during steady-state
     * playback; commits frame readiness when waiting on a post-seek frame (`seekTo(0L)`) or a
     * newly bound surface.
     */
    fun notifySurfaceTextureUpdated(owner: AnimatedArtworkOwner) {
        val snap = session
        if (owner == AnimatedArtworkOwner.NONE || snap.activeOwner != owner) return
        if (!snap.awaitingPostSeekFrame && snap.hasRenderedFrameForMedia) return
        if (Looper.myLooper() == Looper.getMainLooper()) notifySurfaceTextureUpdatedOnMain(owner)
        else mainHandler.post { notifySurfaceTextureUpdatedOnMain(owner) }
    }

    /** Attaches a [TextureView] [Surface] for [owner], resuming decoding if [owner] desires playback. */
    fun attachSurface(owner: AnimatedArtworkOwner, surface: Surface?) {
        runOnMain {
            if (owner == AnimatedArtworkOwner.NONE) return@runOnMain
            val validSurface = surface?.takeIf { it.isValid }
            val exo = player
            if (shouldSkipRedundantSurfaceAttach(
                    session = session, owner = owner,
                    hasSameValidStoredSurface = validSurface != null && surfacesByOwner[owner] === validSurface,
                    hasSameBoundExoSurface = validSurface != null && boundExoSurface === validSurface,
                    isPlayerCurrentlyPlaying = exo?.isPlaying == true,
                )
            ) return@runOnMain
            val isValid = validSurface != null
            if (validSurface != null) surfacesByOwner[owner] = validSurface else surfacesByOwner.remove(owner)
            session = session.onSurfaceAttached(owner, isValid)
            if (session.activeOwner != owner) return@runOnMain
            val nextSurface = validSurface
            val surfaceChanged = nextSurface != null && boundExoSurface !== nextSurface
            var resumedPlayback = false
            if (exo != null) {
                if (surfaceChanged && !session.awaitingPostSeekFrame) session = session.onSurfaceFrameInvalidated()
                bindVideoSurface(exo, nextSurface)
                if (session.shouldResumeOnSurfaceAttach(owner) && !exo.isPlaying) {
                    AnimatedArtworkExoFactory.resumePreparedPlayer(exo)
                    session = session.onIsPlayingChanged(exo.isPlaying)
                    resumedPlayback = true
                }
            } else {
                boundExoSurface = nextSurface
            }
            val current = _state.value
            val nextFirstFrame = when {
                surfaceChanged || session.awaitingPostSeekFrame -> false
                session.isDecoding -> session.firstFrameReady
                else -> current.firstFrameRendered
            }
            if (surfaceChanged || resumedPlayback || current.hasAttachedSurface != isValid ||
                current.isDecoding != session.isDecoding || current.firstFrameRendered != nextFirstFrame
            ) {
                _state.value = current.copy(
                    hasAttachedSurface = isValid, isDecoding = session.isDecoding,
                    firstFrameRendered = nextFirstFrame, currentPositionMs = AnimatedArtworkExoFactory.safeCurrentPositionMs(exo),
                )
            }
        }
    }

    /** Detaches [surface] if still bound to [owner] and marks decoder inactive until re-attached. */
    fun detachSurface(owner: AnimatedArtworkOwner, surface: Surface?) {
        runOnMain {
            val stored = surfacesByOwner[owner]
            if (surface == null || stored === surface) {
                surfacesByOwner.remove(owner)
                session = session.onSurfaceDetached(owner)
                if (session.activeOwner == owner && (surface == null || boundExoSurface === surface)) {
                    boundExoSurface = null
                    player?.clearVideoSurface()
                    _state.value = _state.value.copy(hasAttachedSurface = false, isDecoding = false)
                }
            }
        }
    }

    /** Pauses decoding for [owner] while keeping the last rendered texture frame intact for smooth rollback. */
    fun pauseOwner(owner: AnimatedArtworkOwner, reason: String) {
        runOnMain {
            if (AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderOnPause(reason)) {
                releaseDecoderOnMain(reason); return@runOnMain
            }
            if (owner == AnimatedArtworkOwner.ALBUM) pendingAlbumAcquire = null
            if (session.activeOwner != owner) { session = session.onPause(owner); return@runOnMain }
            when (decidePauseOwnerAction(session, owner, reason, lastPublishedPauseReason)) {
                PauseOwnerAction.SKIP_IDEMPOTENT -> return@runOnMain
                PauseOwnerAction.UPDATE_REASON_ONLY -> {
                    lastPublishedPauseReason = reason
                    AnimatedArtworkDiagnosticsBridge.updateState(
                        owner = owner, phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
                        activeDecoders = 0, firstFrameRendered = false, pauseReason = reason, eventName = "owner_paused",
                    )
                    return@runOnMain
                }
                PauseOwnerAction.PAUSE_AND_PUBLISH -> Unit
            }
            val posMs = AnimatedArtworkExoFactory.safeCurrentPositionMs(player)
            AnimatedArtworkExoFactory.pausePlayer(player)
            session = session.onPause(owner)
            lastPublishedPauseReason = reason
            _state.value = _state.value.copy(isDecoding = false, currentPositionMs = posMs)
            AnimatedArtworkDiagnosticsBridge.updateState(
                owner = owner, phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
                activeDecoders = 0, firstFrameRendered = false, pauseReason = reason, eventName = "owner_paused",
            )
        }
    }

    /** Releases ownership held by [owner], warm-pausing or hot-swapping to Album when safe. */
    fun releaseOwner(owner: AnimatedArtworkOwner, reason: String = "owner_released") {
        runOnMain {
            val storedSurfaceInvalid = surfacesByOwner[owner]?.isValid != true
            if (storedSurfaceInvalid) surfacesByOwner.remove(owner)
            if (owner == AnimatedArtworkOwner.ALBUM) pendingAlbumAcquire = null

            val handback = if (owner == AnimatedArtworkOwner.PLAYER) pendingAlbumAcquire else null
            val exo = player
            val releaseMode = session.decideReleaseMode(
                owner = owner,
                playerNotIdle = exo != null && exo.playbackState != Player.STATE_IDLE,
                hasPendingAlbumHandback = handback != null,
                pendingMediaUrl = handback?.mediaUrl,
                pendingCacheOnly = handback?.cacheOnly ?: false,
                albumSurfaceValidNow = validSurfaceFor(AnimatedArtworkOwner.ALBUM) != null,
            )
            if (releaseMode == AnimatedArtworkReleaseMode.IGNORE_INACTIVE) {
                session = session.onRelease(owner, clearStoredSurface = storedSurfaceInvalid)
                if (owner == AnimatedArtworkOwner.ALBUM && session.activeOwner == AnimatedArtworkOwner.NONE && warmReleaseCleanupRunnable != null) {
                    cancelWarmReleaseCleanup(); stopAndClearPrepared(); scheduleIdleDecoderRelease()
                }
                return@runOnMain
            }

            cancelWarmReleaseCleanup(); lastPublishedPauseReason = null
            val keepWarm = releaseMode == AnimatedArtworkReleaseMode.WARM_HANDBACK || releaseMode == AnimatedArtworkReleaseMode.WARM_PAUSE
            session = session.onRelease(owner, clearStoredSurface = storedSurfaceInvalid, keepPreparedWarm = keepWarm)
            _state.value = AnimatedArtworkDecoderState()

            when (releaseMode) {
                AnimatedArtworkReleaseMode.WARM_HANDBACK -> {
                    pendingAlbumAcquire = null; boundExoSurface = null; exo?.clearVideoSurface()
                    handback?.let(::acquireAndPlayOnMain)
                }
                AnimatedArtworkReleaseMode.WARM_PAUSE -> {
                    boundExoSurface = null; AnimatedArtworkExoFactory.warmPausePlayer(exo)
                    scheduleWarmReleaseCleanup(); publishOwnerReleased(reason)
                }
                else -> {
                    stopAndClearPrepared()
                    if (handback != null) { pendingAlbumAcquire = null; acquireAndPlayOnMain(handback) }
                    else { publishOwnerReleased(reason); scheduleIdleDecoderRelease() }
                }
            }
        }
    }

    /** Immediately pauses and releases the underlying MediaCodec decoder (background / screen off / trimMemory). */
    fun releaseDecoder(reason: String = "decoder_released") = runOnMain { releaseDecoderOnMain(reason) }

    private fun releaseDecoderOnMain(reason: String) {
        cancelWarmReleaseCleanup(); cancelIdleDecoderRelease()
        AnimatedArtworkExoFactory.releasePlayer(player, playerListener)
        player = null
        val previousOwner = session.activeOwner
        val validAlbum = surfacesByOwner[AnimatedArtworkOwner.ALBUM]?.isValid == true
        val validPlayer = surfacesByOwner[AnimatedArtworkOwner.PLAYER]?.isValid == true
        if (!validAlbum) surfacesByOwner.remove(AnimatedArtworkOwner.ALBUM)
        if (!validPlayer) surfacesByOwner.remove(AnimatedArtworkOwner.PLAYER)
        session = AnimatedArtworkPoolSessionState(albumSurfaceValid = validAlbum, playerSurfaceValid = validPlayer)
        boundExoSurface = null; pendingAlbumAcquire = null; lastPreparedAspectRatio = null; lastPublishedPauseReason = null
        _state.value = AnimatedArtworkDecoderState()
        val phase = if (previousOwner == AnimatedArtworkOwner.NONE) AnimatedArtworkPlaybackPhase.IDLE else AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.NONE, phase = phase, activeDecoders = 0,
            firstFrameRendered = false, pauseReason = reason, eventName = "decoder_released",
        )
    }

    private fun notifySurfaceTextureUpdatedOnMain(owner: AnimatedArtworkOwner) {
        val exo = player ?: return
        val posMs = AnimatedArtworkExoFactory.safeCurrentPositionMs(exo)
        if (!session.shouldCommitSurfaceTextureFrame(owner, exo.isPlaying, posMs, POST_SEEK_FRAME_POSITION_TOLERANCE_MS)) return
        commitRenderedFrameOnMain(posMs)
    }

    private fun commitRenderedFrameOnMain(posMs: Long) {
        val wasAlreadyReady = session.firstFrameReady
        session = session.onVideoFrameCommitted()
        val current = _state.value
        if (matchesCurrentState(current) && !current.hasError) {
            val hasSurface = session.hasValidSurface && session.boundSurfaceOwner == session.activeOwner
            _state.value = current.copy(
                firstFrameRendered = session.firstFrameReady, isDecoding = session.isDecoding,
                hasAttachedSurface = hasSurface, currentPositionMs = posMs,
            )
            if (!wasAlreadyReady && session.firstFrameReady && hasSurface) {
                val phase = if (session.isDecoding) AnimatedArtworkPlaybackPhase.PLAYING else AnimatedArtworkPlaybackPhase.LOADING
                publishPoolEvent(session.activeOwner, phase, if (session.isDecoding) 1 else 0, true, "first_frame_rendered")
            }
        }
    }

    private fun acquireAndPlayOnMain(req: AnimatedArtworkAcquireRequest) {
        val playerNotIdle = player?.let { it.playbackState != Player.STATE_IDLE } == true
        val mode = session.decideAcquireMode(req.owner, req.requestKey, req.mediaUrl, req.generation, req.cacheOnly, playerNotIdle)
        if (mode == AnimatedArtworkAcquireMode.IGNORE) return
        if (mode == AnimatedArtworkAcquireMode.DEFER_ALBUM_UNDER_PLAYER) {
            pendingAlbumAcquire = req
            session = session.onAcquire(req.owner, req.requestKey, req.mediaUrl, req.generation, req.cacheOnly, req.restartFromBeginning)
            return
        }
        if (req.owner == AnimatedArtworkOwner.ALBUM) pendingAlbumAcquire = null
        cancelWarmReleaseCleanup(); cancelIdleDecoderRelease(); lastPublishedPauseReason = null
        val previousOwner = session.activeOwner
        val exo = ensurePlayer()
        when (mode) {
            AnimatedArtworkAcquireMode.RESUME_SAME_OWNER_MEDIA -> resumeSameOwnerMedia(exo, req)
            AnimatedArtworkAcquireMode.HOT_SWAP_PREPARED_MEDIA -> hotSwapPreparedPlayer(exo, previousOwner, req)
            AnimatedArtworkAcquireMode.COLD_PREPARE -> coldPreparePlayer(exo, previousOwner, req)
        }
    }

    private fun resumeSameOwnerMedia(exo: ExoPlayer, req: AnimatedArtworkAcquireRequest) {
        val ownerSurface = validSurfaceFor(req.owner)
        val sameBoundSurface = ownerSurface != null && boundExoSurface === ownerSurface
        if (session.desiredPlayingOwner == req.owner && sameBoundSurface &&
            ((session.isDecoding && session.firstFrameReady && exo.isPlaying) ||
                (req.restartFromBeginning && session.awaitingPostSeekFrame))
        ) return
        val hadRenderedOnSameSurface = !req.restartFromBeginning && session.hasRenderedFrameForMedia && sameBoundSurface
        session = session.onAcquire(req.owner, req.requestKey, req.mediaUrl, req.generation, req.cacheOnly, req.restartFromBeginning)
        val surfaceReady = ownerSurface != null && session.boundSurfaceOwner == req.owner
        if (req.restartFromBeginning) { session = session.onRestartSeekRequested(); AnimatedArtworkExoFactory.seekToBeginningPaused(exo) }
        else if (!hadRenderedOnSameSurface) session = session.onSurfaceFrameInvalidated()
        if (surfaceReady) {
            bindVideoSurface(exo, ownerSurface); AnimatedArtworkExoFactory.resumePreparedPlayer(exo); session = session.onIsPlayingChanged(exo.isPlaying)
        }
        val firstFrame = !req.restartFromBeginning && session.firstFrameReady && (session.isDecoding || _state.value.firstFrameRendered)
        val posMs = if (req.restartFromBeginning) 0L else AnimatedArtworkExoFactory.safeCurrentPositionMs(exo)
        _state.value = _state.value.copy(
            owner = req.owner, requestKey = req.requestKey, requestGeneration = req.generation,
            isDecoding = session.isDecoding, firstFrameRendered = firstFrame, hasAttachedSurface = surfaceReady,
            videoAspectRatio = _state.value.videoAspectRatio ?: lastPreparedAspectRatio, hasError = false, errorCode = null, currentPositionMs = posMs,
        )
        val phase = if (session.isDecoding && firstFrame) AnimatedArtworkPlaybackPhase.PLAYING else AnimatedArtworkPlaybackPhase.LOADING
        publishPoolEvent(req.owner, phase, if (session.isDecoding) 1 else 0, firstFrame, "owner_acquired")
    }

    private fun hotSwapPreparedPlayer(exo: ExoPlayer, previousOwner: AnimatedArtworkOwner, req: AnimatedArtworkAcquireRequest) {
        val ownerSurface = validSurfaceFor(req.owner)
        val hadRenderedOnSameSurface = !req.restartFromBeginning && previousOwner == req.owner &&
            session.hasRenderedFrameForMedia && ownerSurface != null && boundExoSurface === ownerSurface
        session = session.onHotSwapOwner(req.owner, req.requestKey, req.mediaUrl, req.generation, req.restartFromBeginning)
        val surfaceReady = ownerSurface != null && session.boundSurfaceOwner == req.owner
        if (req.restartFromBeginning) { session = session.onRestartSeekRequested(); AnimatedArtworkExoFactory.seekToBeginningPaused(exo) }
        bindVideoSurface(exo, if (surfaceReady) ownerSurface else null)
        if (hadRenderedOnSameSurface) session = session.onFirstFrameRendered()
        if (surfaceReady) { AnimatedArtworkExoFactory.resumePreparedPlayer(exo); session = session.onIsPlayingChanged(exo.isPlaying) }
        val posMs = if (req.restartFromBeginning) 0L else AnimatedArtworkExoFactory.safeCurrentPositionMs(exo)
        _state.value = AnimatedArtworkDecoderState(
            owner = req.owner, requestKey = req.requestKey, requestGeneration = req.generation,
            firstFrameRendered = session.firstFrameReady, isDecoding = session.isDecoding, hasAttachedSurface = surfaceReady,
            videoAspectRatio = lastPreparedAspectRatio, hasError = false, errorCode = null, currentPositionMs = posMs,
        )
        val phase = if (session.isDecoding && session.firstFrameReady) AnimatedArtworkPlaybackPhase.PLAYING else AnimatedArtworkPlaybackPhase.HANDOFF
        publishPoolEvent(req.owner, phase, if (session.isDecoding) 1 else 0, session.firstFrameReady, "live_handoff")
    }

    private fun coldPreparePlayer(exo: ExoPlayer, previousOwner: AnimatedArtworkOwner, req: AnimatedArtworkAcquireRequest) {
        session = session.onAcquire(req.owner, req.requestKey, req.mediaUrl, req.generation, req.cacheOnly, req.restartFromBeginning)
        val ownerSurface = validSurfaceFor(req.owner)
        val surfaceReady = ownerSurface != null && session.boundSurfaceOwner == req.owner
        if (previousOwner != req.owner || !surfaceReady) bindVideoSurface(exo, null)
        lastPreparedAspectRatio = null
        _state.value = AnimatedArtworkDecoderState(
            owner = req.owner, requestKey = req.requestKey, requestGeneration = req.generation,
            firstFrameRendered = false, isDecoding = false, hasAttachedSurface = surfaceReady,
            videoAspectRatio = null, hasError = false, errorCode = null, currentPositionMs = 0L,
        )
        try {
            val mediaSource = AnimatedArtworkExoFactory.buildMediaSource(context, okHttpClient, diskCache, req)
            val targetSurface = if (surfaceReady) ownerSurface.also { boundExoSurface = it } else null
            AnimatedArtworkExoFactory.prepareColdMedia(exo, mediaSource, targetSurface)
            publishPoolEvent(req.owner, AnimatedArtworkPlaybackPhase.LOADING, 0, false, "owner_acquired")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to prepare animated artwork media source: ${t.javaClass.simpleName}")
            lastPreparedAspectRatio = null; session = session.onError()
            _state.value = _state.value.copy(firstFrameRendered = false, isDecoding = false, hasError = true, errorCode = t.javaClass.simpleName, currentPositionMs = 0L)
        }
    }

    private fun validSurfaceFor(owner: AnimatedArtworkOwner): Surface? = surfacesByOwner[owner]?.takeIf { it.isValid }
    private fun matchesCurrentState(current: AnimatedArtworkDecoderState): Boolean =
        session.activeOwner != AnimatedArtworkOwner.NONE && current.owner == session.activeOwner && current.requestGeneration == session.generation
    private fun bindVideoSurface(exo: ExoPlayer, surface: Surface?) {
        if (surface == null) { boundExoSurface = null; exo.clearVideoSurface() }
        else if (boundExoSurface !== surface) { boundExoSurface = surface; exo.setVideoSurface(surface) }
    }
    private fun publishPoolEvent(owner: AnimatedArtworkOwner, phase: AnimatedArtworkPlaybackPhase, activeDecoders: Int, firstFrame: Boolean, event: String) =
        AnimatedArtworkDiagnosticsBridge.updateState(owner, phase, activeDecoders, firstFrame, eventName = event)
    private fun publishOwnerReleased(reason: String) =
        AnimatedArtworkDiagnosticsBridge.updateState(AnimatedArtworkOwner.NONE, AnimatedArtworkPlaybackPhase.IDLE, 0, false, pauseReason = reason, eventName = "owner_released")

    private fun scheduleWarmReleaseCleanup() {
        cancelWarmReleaseCleanup()
        val runnable = Runnable { warmReleaseCleanupRunnable = null; if (session.activeOwner == AnimatedArtworkOwner.NONE) { stopAndClearPrepared(); scheduleIdleDecoderRelease() } }
        warmReleaseCleanupRunnable = runnable; mainHandler.postDelayed(runnable, WARM_RELEASE_TIMEOUT_MS)
    }
    private fun cancelWarmReleaseCleanup() { warmReleaseCleanupRunnable?.let(mainHandler::removeCallbacks); warmReleaseCleanupRunnable = null }

    private fun scheduleIdleDecoderRelease() {
        cancelIdleDecoderRelease()
        if (player == null) return
        val runnable = Runnable {
            idleDecoderReleaseRunnable = null
            if (player != null && AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderWhenIdle(session.activeOwner, pendingAlbumAcquire != null)) {
                releaseDecoderOnMain(AnimatedArtworkVideoPoolPolicy.REASON_NO_VISIBLE_OWNER)
            }
        }
        idleDecoderReleaseRunnable = runnable; mainHandler.postDelayed(runnable, AnimatedArtworkVideoPoolPolicy.IDLE_DECODER_RELEASE_TIMEOUT_MS)
    }
    private fun cancelIdleDecoderRelease() { idleDecoderReleaseRunnable?.let(mainHandler::removeCallbacks); idleDecoderReleaseRunnable = null }
    private fun stopAndClearPrepared() { boundExoSurface = null; lastPreparedAspectRatio = null; session = session.clearPreparedMedia(); AnimatedArtworkExoFactory.stopAndClearPlayer(player) }
    private fun ensurePlayer(): ExoPlayer = player ?: AnimatedArtworkExoFactory.createPlayer(context, playerListener).also { player = it }
    private fun runOnMain(block: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block) }

    internal companion object {
        const val TAG = "AnimatedArtworkPool"
        const val WARM_RELEASE_TIMEOUT_MS = 800L
        const val POST_SEEK_FRAME_POSITION_TOLERANCE_MS = AnimatedArtworkPoolSessionState.DEFAULT_POST_SEEK_POSITION_TOLERANCE_MS
    }
}

internal enum class PauseOwnerAction { SKIP_IDEMPOTENT, UPDATE_REASON_ONLY, PAUSE_AND_PUBLISH }

/** Pure fast-path gate preventing redundant `attachSurface` updates from triggering 120Hz `_state` churn or `exo.play()`. */
internal fun shouldSkipRedundantSurfaceAttach(
    session: AnimatedArtworkPoolSessionState, owner: AnimatedArtworkOwner,
    hasSameValidStoredSurface: Boolean, hasSameBoundExoSurface: Boolean, isPlayerCurrentlyPlaying: Boolean,
): Boolean {
    if (owner == AnimatedArtworkOwner.NONE || !hasSameValidStoredSurface || !session.hasValidSurfaceFor(owner)) return false
    if (session.activeOwner != owner) return true
    return hasSameBoundExoSurface && session.boundSurfaceOwner == owner && session.hasValidSurface &&
        (!session.shouldResumeOnSurfaceAttach(owner) || isPlayerCurrentlyPlaying)
}

/** Pure idempotency decision for `pauseOwner` avoiding duplicate `exo.pause()` / `_state` / diagnostics churn. */
internal fun decidePauseOwnerAction(
    session: AnimatedArtworkPoolSessionState, owner: AnimatedArtworkOwner, reason: String, lastPublishedPauseReason: String?,
): PauseOwnerAction {
    if (AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderOnPause(reason) || session.activeOwner != owner) return PauseOwnerAction.PAUSE_AND_PUBLISH
    val alreadyPaused = !session.isDecoding && session.desiredPlayingOwner == AnimatedArtworkOwner.NONE
    if (!alreadyPaused) return PauseOwnerAction.PAUSE_AND_PUBLISH
    return if (lastPublishedPauseReason == reason) PauseOwnerAction.SKIP_IDEMPOTENT else PauseOwnerAction.UPDATE_REASON_ONLY
}
