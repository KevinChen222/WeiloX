package com.amplayer.navidrome.core.playback.artwork

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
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
 * - Audio and text tracks are disabled in [DefaultTrackSelector], `volume = 0f`,
 *   `setHandleAudioBecomingNoisy(false)`, and `setAudioAttributes(..., handleAudioFocus = false)`
 *   so animated artwork NEVER requests or hijacks Android audio focus.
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
    private var session = AnimatedArtworkPoolSessionState()
    private val surfacesByOwner = EnumMap<AnimatedArtworkOwner, Surface>(AnimatedArtworkOwner::class.java)
    private var boundExoSurface: Surface? = null
    private var pendingAlbumAcquire: AnimatedArtworkAcquireRequest? = null
    private var lastPreparedAspectRatio: Float? = null
    private var warmReleaseCleanupRunnable: Runnable? = null
    private var idleDecoderReleaseRunnable: Runnable? = null

    private val _state = MutableStateFlow(AnimatedArtworkDecoderState())
    val state: StateFlow<AnimatedArtworkDecoderState> = _state.asStateFlow()

    private val playerListener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            session = session.onFirstFrameRendered()
            val current = _state.value
            if (matchesCurrentState(current) && !current.hasError) {
                val hasSurface = session.hasValidSurface && session.boundSurfaceOwner == session.activeOwner
                _state.value = current.copy(firstFrameRendered = session.firstFrameReady, isDecoding = session.isDecoding, hasAttachedSurface = hasSurface)
                if (session.firstFrameReady && hasSurface) {
                    val phase = if (session.isDecoding) AnimatedArtworkPlaybackPhase.PLAYING else AnimatedArtworkPlaybackPhase.LOADING
                    publishPoolEvent(session.activeOwner, phase, if (session.isDecoding) 1 else 0, true, "first_frame_rendered")
                }
            }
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
            session = session.onIsPlayingChanged(isPlaying)
            val current = _state.value
            if (matchesCurrentState(current)) {
                _state.value = current.copy(
                    isDecoding = session.isDecoding,
                    firstFrameRendered = if (isPlaying) session.firstFrameReady else current.firstFrameRendered,
                    hasAttachedSurface = session.hasValidSurface && session.boundSurfaceOwner == session.activeOwner,
                )
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val code = error.errorCodeName
            Log.w(TAG, "Animated artwork decode failed (owner=${session.activeOwner.wireKey}, code=$code)")
            cancelWarmReleaseCleanup()
            lastPreparedAspectRatio = null
            session = session.onError()
            _state.value = _state.value.copy(
                firstFrameRendered = false, isDecoding = false, hasError = true, errorCode = code,
            )
            AnimatedArtworkDiagnosticsBridge.updateState(
                owner = session.activeOwner, phase = AnimatedArtworkPlaybackPhase.ERROR,
                activeDecoders = 0, firstFrameRendered = false, pauseReason = code, eventName = "decode_error",
            )
            pauseInternal()
        }
    }

    /**
     * Claims exclusive decoder ownership for [owner] and prepares/starts muted looping playback.
     * Reuses the warm prepared decoder across `ALBUM <-> PLAYER` when [mediaUrl] matches and is valid.
     */
    fun acquireAndPlay(
        owner: AnimatedArtworkOwner, requestKey: String, generation: Long, mediaUrl: String,
        headers: Map<String, String>, allowDiskCacheWrite: Boolean, cacheOnly: Boolean = false, mimeType: String? = null,
    ) {
        val req = AnimatedArtworkAcquireRequest(
            owner, requestKey, generation, mediaUrl, headers, allowDiskCacheWrite, cacheOnly, mimeType,
        )
        runOnMain { acquireAndPlayOnMain(req) }
    }

    /** Attaches a [TextureView] [Surface] for [owner], resuming decoding if [owner] desires playback. */
    fun attachSurface(owner: AnimatedArtworkOwner, surface: Surface?) {
        runOnMain {
            if (owner == AnimatedArtworkOwner.NONE) return@runOnMain
            val isValid = surface?.isValid == true
            if (isValid && surface != null) surfacesByOwner[owner] = surface else surfacesByOwner.remove(owner)
            session = session.onSurfaceAttached(owner, isValid)
            if (session.activeOwner != owner) return@runOnMain
            val nextSurface = if (isValid) surface else null
            val exo = player
            if (exo != null) {
                bindVideoSurface(exo, nextSurface)
                if (session.shouldResumeOnSurfaceAttach(owner)) {
                    resumePreparedPlayer(exo)
                    session = session.onIsPlayingChanged(exo.isPlaying)
                }
            } else {
                boundExoSurface = nextSurface
            }
            val current = _state.value
            _state.value = current.copy(
                hasAttachedSurface = isValid,
                isDecoding = session.isDecoding,
                firstFrameRendered = if (session.isDecoding) session.firstFrameReady else current.firstFrameRendered,
            )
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
                releaseDecoderOnMain(reason)
                return@runOnMain
            }
            if (owner == AnimatedArtworkOwner.ALBUM) pendingAlbumAcquire = null
            if (session.activeOwner != owner) {
                session = session.onPause(owner)
                return@runOnMain
            }
            pauseInternal()
            session = session.onPause(owner)
            _state.value = _state.value.copy(isDecoding = false)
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
                if (owner == AnimatedArtworkOwner.ALBUM &&
                    session.activeOwner == AnimatedArtworkOwner.NONE &&
                    warmReleaseCleanupRunnable != null
                ) {
                    cancelWarmReleaseCleanup()
                    stopAndClearPrepared()
                    scheduleIdleDecoderRelease()
                }
                return@runOnMain
            }

            cancelWarmReleaseCleanup()
            val keepWarm = releaseMode == AnimatedArtworkReleaseMode.WARM_HANDBACK ||
                releaseMode == AnimatedArtworkReleaseMode.WARM_PAUSE
            session = session.onRelease(owner, clearStoredSurface = storedSurfaceInvalid, keepPreparedWarm = keepWarm)
            _state.value = AnimatedArtworkDecoderState()

            when (releaseMode) {
                AnimatedArtworkReleaseMode.WARM_HANDBACK -> {
                    pendingAlbumAcquire = null
                    boundExoSurface = null
                    exo?.clearVideoSurface()
                    handback?.let(::acquireAndPlayOnMain)
                }
                AnimatedArtworkReleaseMode.WARM_PAUSE -> {
                    boundExoSurface = null
                    exo?.apply { playWhenReady = false; pause(); clearVideoSurface() }
                    scheduleWarmReleaseCleanup()
                    publishOwnerReleased(reason)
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
        player?.apply { removeListener(playerListener); playWhenReady = false; clearVideoSurface(); release() }
        player = null
        val previousOwner = session.activeOwner
        val validAlbum = surfacesByOwner[AnimatedArtworkOwner.ALBUM]?.isValid == true
        val validPlayer = surfacesByOwner[AnimatedArtworkOwner.PLAYER]?.isValid == true
        if (!validAlbum) surfacesByOwner.remove(AnimatedArtworkOwner.ALBUM)
        if (!validPlayer) surfacesByOwner.remove(AnimatedArtworkOwner.PLAYER)
        session = AnimatedArtworkPoolSessionState(albumSurfaceValid = validAlbum, playerSurfaceValid = validPlayer)
        boundExoSurface = null; pendingAlbumAcquire = null; lastPreparedAspectRatio = null
        _state.value = AnimatedArtworkDecoderState()
        val phase = if (previousOwner == AnimatedArtworkOwner.NONE) AnimatedArtworkPlaybackPhase.IDLE else AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.NONE, phase = phase, activeDecoders = 0,
            firstFrameRendered = false, pauseReason = reason, eventName = "decoder_released",
        )
    }

    private fun acquireAndPlayOnMain(req: AnimatedArtworkAcquireRequest) {
        val playerNotIdle = player?.let { it.playbackState != Player.STATE_IDLE } == true
        val mode = session.decideAcquireMode(
            req.owner, req.requestKey, req.mediaUrl, req.generation, req.cacheOnly, playerNotIdle,
        )
        if (mode == AnimatedArtworkAcquireMode.IGNORE) return
        if (mode == AnimatedArtworkAcquireMode.DEFER_ALBUM_UNDER_PLAYER) {
            pendingAlbumAcquire = req
            session = session.onAcquire(req.owner, req.requestKey, req.mediaUrl, req.generation, req.cacheOnly)
            return
        }
        if (req.owner == AnimatedArtworkOwner.ALBUM) pendingAlbumAcquire = null
        cancelWarmReleaseCleanup()
        cancelIdleDecoderRelease()

        val previousOwner = session.activeOwner
        val exo = ensurePlayer()
        when (mode) {
            AnimatedArtworkAcquireMode.RESUME_SAME_OWNER_MEDIA -> resumeSameOwnerMedia(exo, req)
            AnimatedArtworkAcquireMode.HOT_SWAP_PREPARED_MEDIA -> hotSwapPreparedPlayer(exo, previousOwner, req)
            AnimatedArtworkAcquireMode.COLD_PREPARE -> coldPreparePlayer(exo, previousOwner, req)
            else -> Unit
        }
    }

    private fun resumeSameOwnerMedia(exo: ExoPlayer, req: AnimatedArtworkAcquireRequest) {
        session = session.onAcquire(req.owner, req.requestKey, req.mediaUrl, req.generation, req.cacheOnly)
        val ownerSurface = validSurfaceFor(req.owner)
        val surfaceReady = ownerSurface != null && session.boundSurfaceOwner == req.owner
        if (surfaceReady) bindVideoSurface(exo, ownerSurface)
        resumePreparedPlayer(exo)
        val nowPlaying = exo.isPlaying
        session = session.onIsPlayingChanged(nowPlaying)
        val firstFrame = session.firstFrameReady && (nowPlaying || _state.value.firstFrameRendered)
        _state.value = _state.value.copy(
            owner = req.owner, requestKey = req.requestKey, requestGeneration = req.generation,
            isDecoding = session.isDecoding, firstFrameRendered = firstFrame, hasAttachedSurface = surfaceReady,
            videoAspectRatio = _state.value.videoAspectRatio ?: lastPreparedAspectRatio, hasError = false,
        )
        val phase = if (session.isDecoding && firstFrame) AnimatedArtworkPlaybackPhase.PLAYING else AnimatedArtworkPlaybackPhase.LOADING
        publishPoolEvent(req.owner, phase, if (session.isDecoding) 1 else 0, firstFrame, "owner_acquired")
    }

    private fun hotSwapPreparedPlayer(exo: ExoPlayer, previousOwner: AnimatedArtworkOwner, req: AnimatedArtworkAcquireRequest) {
        val ownerSurface = validSurfaceFor(req.owner)
        val hadRenderedOnSameSurface = previousOwner == req.owner && session.hasRenderedFrameForMedia &&
            ownerSurface != null && boundExoSurface === ownerSurface
        session = session.onHotSwapOwner(req.owner, req.requestKey, req.mediaUrl, req.generation)
        val surfaceReady = ownerSurface != null && session.boundSurfaceOwner == req.owner
        bindVideoSurface(exo, if (surfaceReady) ownerSurface else null)
        if (hadRenderedOnSameSurface) session = session.onFirstFrameRendered()
        resumePreparedPlayer(exo)
        session = session.onIsPlayingChanged(exo.isPlaying)
        _state.value = AnimatedArtworkDecoderState(
            owner = req.owner, requestKey = req.requestKey, requestGeneration = req.generation,
            firstFrameRendered = session.firstFrameReady, isDecoding = session.isDecoding,
            hasAttachedSurface = surfaceReady, videoAspectRatio = lastPreparedAspectRatio, hasError = false, errorCode = null,
        )
        val phase = if (session.isDecoding && session.firstFrameReady) AnimatedArtworkPlaybackPhase.PLAYING else AnimatedArtworkPlaybackPhase.HANDOFF
        publishPoolEvent(req.owner, phase, if (session.isDecoding) 1 else 0, session.firstFrameReady, "live_handoff")
    }

    private fun coldPreparePlayer(exo: ExoPlayer, previousOwner: AnimatedArtworkOwner, req: AnimatedArtworkAcquireRequest) {
        session = session.onAcquire(req.owner, req.requestKey, req.mediaUrl, req.generation, req.cacheOnly)
        val ownerSurface = validSurfaceFor(req.owner)
        val surfaceReady = ownerSurface != null && session.boundSurfaceOwner == req.owner
        if (previousOwner != req.owner || !surfaceReady) bindVideoSurface(exo, null)
        lastPreparedAspectRatio = null
        _state.value = AnimatedArtworkDecoderState(
            owner = req.owner, requestKey = req.requestKey, requestGeneration = req.generation,
            firstFrameRendered = false, isDecoding = false, hasAttachedSurface = surfaceReady,
            videoAspectRatio = null, hasError = false, errorCode = null,
        )
        try {
            val mediaSource = buildMediaSource(req)
            exo.stop()
            exo.clearMediaItems()
            if (surfaceReady) { boundExoSurface = ownerSurface; exo.setVideoSurface(ownerSurface) }
            exo.apply { setMediaSource(mediaSource); repeatMode = Player.REPEAT_MODE_ONE; volume = 0f; playWhenReady = true; prepare() }
            publishPoolEvent(req.owner, AnimatedArtworkPlaybackPhase.LOADING, 0, false, "owner_acquired")
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to prepare animated artwork media source: ${t.javaClass.simpleName}")
            lastPreparedAspectRatio = null
            session = session.onError()
            _state.value = _state.value.copy(firstFrameRendered = false, isDecoding = false, hasError = true, errorCode = t.javaClass.simpleName)
        }
    }

    private fun validSurfaceFor(owner: AnimatedArtworkOwner): Surface? = surfacesByOwner[owner]?.takeIf { it.isValid }

    private fun matchesCurrentState(current: AnimatedArtworkDecoderState): Boolean =
        session.activeOwner != AnimatedArtworkOwner.NONE && current.owner == session.activeOwner && current.requestGeneration == session.generation

    private fun bindVideoSurface(exo: ExoPlayer, surface: Surface?) {
        if (surface == null) { boundExoSurface = null; exo.clearVideoSurface() }
        else if (boundExoSurface !== surface) { boundExoSurface = surface; exo.setVideoSurface(surface) }
    }

    private fun publishPoolEvent(
        owner: AnimatedArtworkOwner, phase: AnimatedArtworkPlaybackPhase, activeDecoders: Int, firstFrame: Boolean, event: String,
    ) = AnimatedArtworkDiagnosticsBridge.updateState(owner, phase, activeDecoders, firstFrame, eventName = event)

    private fun publishOwnerReleased(reason: String) = AnimatedArtworkDiagnosticsBridge.updateState(
        AnimatedArtworkOwner.NONE, AnimatedArtworkPlaybackPhase.IDLE, 0, false, pauseReason = reason, eventName = "owner_released",
    )

    private fun scheduleWarmReleaseCleanup() {
        cancelWarmReleaseCleanup()
        val runnable = Runnable {
            warmReleaseCleanupRunnable = null
            if (session.activeOwner != AnimatedArtworkOwner.NONE) return@Runnable
            stopAndClearPrepared()
            scheduleIdleDecoderRelease()
        }
        warmReleaseCleanupRunnable = runnable
        mainHandler.postDelayed(runnable, WARM_RELEASE_TIMEOUT_MS)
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
        idleDecoderReleaseRunnable = runnable
        mainHandler.postDelayed(runnable, AnimatedArtworkVideoPoolPolicy.IDLE_DECODER_RELEASE_TIMEOUT_MS)
    }

    private fun cancelIdleDecoderRelease() { idleDecoderReleaseRunnable?.let(mainHandler::removeCallbacks); idleDecoderReleaseRunnable = null }

    private fun stopAndClearPrepared() {
        boundExoSurface = null
        lastPreparedAspectRatio = null
        session = session.clearPreparedMedia()
        player?.apply { playWhenReady = false; pause(); stop(); clearMediaItems(); clearVideoSurface() }
    }

    private fun resumePreparedPlayer(exo: ExoPlayer) {
        exo.apply {
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            if (playbackState == Player.STATE_IDLE) prepare() else if (playbackState == Player.STATE_ENDED) seekTo(0L)
            playWhenReady = true
            play()
        }
    }

    private fun pauseInternal() {
        player?.apply { playWhenReady = false; pause() }
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val trackSelector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .setForceLowestBitrate(false)
                .build()
        }
        return ExoPlayer.Builder(context)
            .setTrackSelector(trackSelector)
            .setHandleAudioBecomingNoisy(false)
            // Hard invariant: animated artwork MUST NEVER request or hijack Android audio focus.
            .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus = */ false)
            .build()
            .apply { volume = 0f; repeatMode = Player.REPEAT_MODE_ONE; addListener(playerListener); player = this }
    }

    private fun buildMediaSource(req: AnimatedArtworkAcquireRequest): MediaSource {
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.parse(req.mediaUrl))
            .apply { if (!req.mimeType.isNullOrBlank()) setMimeType(req.mimeType) }
            .build()
        val isRemote = AnimatedArtworkCachePolicy.isRemoteUrl(req.mediaUrl)
        val dataSourceFactory: DataSource.Factory = if (isRemote) {
            val httpFactory = OkHttpDataSource.Factory(okHttpClient).apply {
                if (req.headers.isNotEmpty()) setDefaultRequestProperties(req.headers)
            }
            diskCache.wrapDataSourceFactory(httpFactory, allowWrite = req.allowDiskCacheWrite, cacheOnly = req.cacheOnly)
        } else {
            DefaultDataSource.Factory(context)
        }
        val cleanPath = req.mediaUrl.substringBefore('?').substringBefore('#').lowercase()
        return when {
            cleanPath.endsWith(".m3u8") -> HlsMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            !isRemote || cleanPath.endsWith(".mp4") || cleanPath.endsWith(".mov") ||
                cleanPath.endsWith(".m4v") || cleanPath.endsWith(".webm") ->
                ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            else -> DefaultMediaSourceFactory(dataSourceFactory).createMediaSource(mediaItem)
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    internal companion object {
        const val TAG = "AnimatedArtworkPool"
        const val WARM_RELEASE_TIMEOUT_MS = 500L
    }
}
