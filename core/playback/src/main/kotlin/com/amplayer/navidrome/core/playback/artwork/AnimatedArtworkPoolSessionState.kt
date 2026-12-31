package com.amplayer.navidrome.core.playback.artwork

/**
 * Immutable live state exposed by [AnimatedArtworkVideoPool] to UI hosts.
 * [firstFrameRendered] transitions to `true` STRICTLY once a live video frame commits to the bound
 * surface (via `Player.Listener.onRenderedFirstFrame()` or verified post-seek `SurfaceTexture`
 * update, never on `Player.STATE_READY`) so static-to-dynamic handoff never flashes stale/blank frames.
 */
data class AnimatedArtworkDecoderState(
    val owner: AnimatedArtworkOwner = AnimatedArtworkOwner.NONE,
    val requestKey: String? = null,
    val requestGeneration: Long = 0L,
    val firstFrameRendered: Boolean = false,
    val isDecoding: Boolean = false,
    val hasAttachedSurface: Boolean = false,
    val videoAspectRatio: Float? = null,
    val hasError: Boolean = false,
    val errorCode: String? = null,
    val currentPositionMs: Long = 0L,
) {
    val activeDecoderCount: Int
        get() = if (isDecoding && hasAttachedSurface && !hasError) 1 else 0
}

/** Full acquire parameters retained when Album Detail defers behind active Now Playing. */
internal data class AnimatedArtworkAcquireRequest(
    val owner: AnimatedArtworkOwner,
    val requestKey: String,
    val generation: Long,
    val mediaUrl: String,
    val headers: Map<String, String>,
    val allowDiskCacheWrite: Boolean,
    val cacheOnly: Boolean,
    val mimeType: String?,
    val restartFromBeginning: Boolean = false,
)

/** Queued Album Detail acquire deferred while Now Playing still owns the sole decoder. */
data class PendingAnimatedArtworkAcquire(
    val owner: AnimatedArtworkOwner,
    val requestKey: String,
    val mediaUrl: String,
    val generation: Long,
    val cacheOnly: Boolean = false,
    val restartFromBeginning: Boolean = false,
)

/** Acquire dispatch path chosen from pure session state and ExoPlayer idle status. */
enum class AnimatedArtworkAcquireMode {
    IGNORE,
    DEFER_ALBUM_UNDER_PLAYER,
    RESUME_SAME_OWNER_MEDIA,
    HOT_SWAP_PREPARED_MEDIA,
    COLD_PREPARE,
}

/** Release dispatch path chosen from pure session state, pending handback, and surface validity. */
enum class AnimatedArtworkReleaseMode {
    IGNORE_INACTIVE,
    WARM_HANDBACK,
    WARM_PAUSE,
    FULL_STOP,
}

/**
 * Pure session state tracking decoder ownership, desired playback intent, per-owner surface
 * availability, warm prepared media for same-URL cross-owner hot-swap, and deterministic
 * PLAYER -> ALBUM handback across overlay cycles.
 */
data class AnimatedArtworkPoolSessionState(
    val activeOwner: AnimatedArtworkOwner = AnimatedArtworkOwner.NONE,
    val desiredPlayingOwner: AnimatedArtworkOwner = AnimatedArtworkOwner.NONE,
    val requestKey: String? = null,
    val mediaUrl: String? = null,
    val generation: Long = 0L,
    val boundSurfaceOwner: AnimatedArtworkOwner = AnimatedArtworkOwner.NONE,
    val hasValidSurface: Boolean = false,
    val hasRenderedFrameForMedia: Boolean = false,
    val awaitingPostSeekFrame: Boolean = false,
    val isDecoding: Boolean = false,
    val hasError: Boolean = false,
    val albumSurfaceValid: Boolean = false,
    val playerSurfaceValid: Boolean = false,
    val pendingAlbumAcquire: PendingAnimatedArtworkAcquire? = null,
    val preparedMediaUrl: String? = null,
    val preparedCacheOnly: Boolean = false,
) {
    val activeDecoderCount: Int
        get() = if (isDecoding && hasValidSurface && boundSurfaceOwner == activeOwner && !hasError) 1 else 0

    val firstFrameReady: Boolean
        get() = hasRenderedFrameForMedia &&
            !awaitingPostSeekFrame &&
            hasValidSurface &&
            boundSurfaceOwner == activeOwner &&
            !hasError

    fun hasValidSurfaceFor(owner: AnimatedArtworkOwner): Boolean = when (owner) {
        AnimatedArtworkOwner.ALBUM -> albumSurfaceValid
        AnimatedArtworkOwner.PLAYER -> playerSurfaceValid
        AnimatedArtworkOwner.NONE -> false
    }

    fun shouldResumeOnSurfaceAttach(owner: AnimatedArtworkOwner): Boolean =
        owner != AnimatedArtworkOwner.NONE &&
            activeOwner == owner &&
            desiredPlayingOwner == owner &&
            boundSurfaceOwner == owner &&
            hasValidSurface &&
            !hasError

    /**
     * Pure predicate deciding whether a `TextureView.onSurfaceTextureUpdated` callback for [owner]
     * should commit frame readiness. Returns `false` in steady-state playback (zero-cost fast path)
     * and enforces `currentPositionMs < maxPostSeekPositionMs` while [awaitingPostSeekFrame] is set.
     */
    fun shouldCommitSurfaceTextureFrame(
        owner: AnimatedArtworkOwner,
        isPlaying: Boolean,
        currentPositionMs: Long,
        maxPostSeekPositionMs: Long = DEFAULT_POST_SEEK_POSITION_TOLERANCE_MS,
    ): Boolean {
        if (owner == AnimatedArtworkOwner.NONE || activeOwner != owner || hasError) return false
        if (!awaitingPostSeekFrame && hasRenderedFrameForMedia) return false
        if (!hasValidSurface || boundSurfaceOwner != owner || !isPlaying) return false
        if (awaitingPostSeekFrame && currentPositionMs >= maxPostSeekPositionMs) return false
        return true
    }

    fun isSamePreparedMedia(
        owner: AnimatedArtworkOwner,
        requestKey: String,
        mediaUrl: String,
        generation: Long,
        cacheOnly: Boolean = this.preparedCacheOnly,
    ): Boolean = activeOwner == owner &&
        this.requestKey == requestKey &&
        this.mediaUrl == mediaUrl &&
        this.generation == generation &&
        preparedMediaUrl == mediaUrl &&
        !hasError &&
        (!cacheOnly || preparedCacheOnly == cacheOnly)

    /**
     * Returns true when the currently prepared media source can transfer to another owner/surface
     * without tearing down and rebuilding the decoder.
     */
    fun canHotSwapPreparedMedia(mediaUrl: String, cacheOnly: Boolean = false): Boolean =
        preparedMediaUrl == mediaUrl &&
            !hasError &&
            (!cacheOnly || preparedCacheOnly == cacheOnly)

    fun decideAcquireMode(
        owner: AnimatedArtworkOwner,
        requestKey: String,
        mediaUrl: String,
        generation: Long,
        cacheOnly: Boolean,
        playerNotIdle: Boolean,
    ): AnimatedArtworkAcquireMode = when {
        owner == AnimatedArtworkOwner.NONE -> AnimatedArtworkAcquireMode.IGNORE
        owner == AnimatedArtworkOwner.ALBUM && activeOwner == AnimatedArtworkOwner.PLAYER ->
            AnimatedArtworkAcquireMode.DEFER_ALBUM_UNDER_PLAYER
        isSamePreparedMedia(owner, requestKey, mediaUrl, generation, cacheOnly) ->
            AnimatedArtworkAcquireMode.RESUME_SAME_OWNER_MEDIA
        playerNotIdle && canHotSwapPreparedMedia(mediaUrl, cacheOnly) ->
            AnimatedArtworkAcquireMode.HOT_SWAP_PREPARED_MEDIA
        else -> AnimatedArtworkAcquireMode.COLD_PREPARE
    }

    fun decideReleaseMode(
        owner: AnimatedArtworkOwner,
        playerNotIdle: Boolean,
        hasPendingAlbumHandback: Boolean,
        pendingMediaUrl: String?,
        pendingCacheOnly: Boolean,
        albumSurfaceValidNow: Boolean,
    ): AnimatedArtworkReleaseMode {
        if (activeOwner != owner) return AnimatedArtworkReleaseMode.IGNORE_INACTIVE
        if (owner == AnimatedArtworkOwner.PLAYER && playerNotIdle) {
            if (hasPendingAlbumHandback && pendingMediaUrl != null &&
                canHotSwapPreparedMedia(pendingMediaUrl, pendingCacheOnly)
            ) {
                return AnimatedArtworkReleaseMode.WARM_HANDBACK
            }
            if (!hasPendingAlbumHandback && albumSurfaceValidNow && preparedMediaUrl != null && !hasError) {
                return AnimatedArtworkReleaseMode.WARM_PAUSE
            }
        }
        return AnimatedArtworkReleaseMode.FULL_STOP
    }

    fun onAcquire(
        owner: AnimatedArtworkOwner,
        requestKey: String,
        mediaUrl: String,
        generation: Long,
        cacheOnly: Boolean = false,
        restartFromBeginning: Boolean = false,
    ): AnimatedArtworkPoolSessionState {
        if (owner == AnimatedArtworkOwner.NONE) return this
        if (owner == AnimatedArtworkOwner.ALBUM && activeOwner == AnimatedArtworkOwner.PLAYER) {
            return copy(
                pendingAlbumAcquire = PendingAnimatedArtworkAcquire(
                    owner = owner,
                    requestKey = requestKey,
                    mediaUrl = mediaUrl,
                    generation = generation,
                    cacheOnly = cacheOnly,
                    restartFromBeginning = restartFromBeginning,
                ),
            )
        }
        val ownerSurfaceValid = hasValidSurfaceFor(owner)
        val effectiveBoundOwner = if (ownerSurfaceValid) owner else AnimatedArtworkOwner.NONE
        val clearedPending = if (owner == AnimatedArtworkOwner.ALBUM) null else pendingAlbumAcquire
        if (isSamePreparedMedia(owner, requestKey, mediaUrl, generation, cacheOnly)) {
            val base = copy(
                desiredPlayingOwner = owner,
                boundSurfaceOwner = effectiveBoundOwner,
                hasValidSurface = ownerSurfaceValid,
                pendingAlbumAcquire = clearedPending,
            )
            return if (restartFromBeginning) base.onRestartSeekRequested() else base.copy(awaitingPostSeekFrame = false)
        }
        return copy(
            activeOwner = owner,
            desiredPlayingOwner = owner,
            requestKey = requestKey,
            mediaUrl = mediaUrl,
            generation = generation,
            boundSurfaceOwner = effectiveBoundOwner,
            hasValidSurface = ownerSurfaceValid,
            hasRenderedFrameForMedia = false,
            awaitingPostSeekFrame = false,
            isDecoding = false,
            hasError = false,
            pendingAlbumAcquire = clearedPending,
            preparedMediaUrl = mediaUrl,
            preparedCacheOnly = cacheOnly,
        )
    }

    /**
     * Transfers ownership to [owner] while retaining the warm [preparedMediaUrl], resetting
     * [hasRenderedFrameForMedia] so the destination surface emits its own frame commit callback.
     */
    fun onHotSwapOwner(
        owner: AnimatedArtworkOwner,
        requestKey: String,
        mediaUrl: String,
        generation: Long,
        restartFromBeginning: Boolean = false,
    ): AnimatedArtworkPoolSessionState {
        if (owner == AnimatedArtworkOwner.NONE) return this
        val ownerSurfaceValid = hasValidSurfaceFor(owner)
        val effectiveBoundOwner = if (ownerSurfaceValid) owner else AnimatedArtworkOwner.NONE
        val clearedPending = if (owner == AnimatedArtworkOwner.ALBUM) null else pendingAlbumAcquire
        return copy(
            activeOwner = owner,
            desiredPlayingOwner = owner,
            requestKey = requestKey,
            mediaUrl = mediaUrl,
            generation = generation,
            boundSurfaceOwner = effectiveBoundOwner,
            hasValidSurface = ownerSurfaceValid,
            hasRenderedFrameForMedia = false,
            awaitingPostSeekFrame = restartFromBeginning,
            isDecoding = false,
            hasError = false,
            pendingAlbumAcquire = clearedPending,
            preparedMediaUrl = preparedMediaUrl ?: mediaUrl,
        )
    }

    /**
     * Marks that an explicit `seekTo(0L)` restart was issued on an already-prepared player.
     * Resets [hasRenderedFrameForMedia] and arms [awaitingPostSeekFrame] so UI keeps
     * `firstFramePoster` covering `TextureView` until frame 0 actually commits.
     */
    fun onRestartSeekRequested(): AnimatedArtworkPoolSessionState =
        if (activeOwner == AnimatedArtworkOwner.NONE || hasError) this else copy(
            hasRenderedFrameForMedia = false,
            awaitingPostSeekFrame = true,
        )

    /**
     * Clears [hasRenderedFrameForMedia] without arming [awaitingPostSeekFrame] when resuming
     * in-place onto a freshly attached or previously unbound surface.
     */
    fun onSurfaceFrameInvalidated(): AnimatedArtworkPoolSessionState =
        if (activeOwner == AnimatedArtworkOwner.NONE || hasError) this else copy(
            hasRenderedFrameForMedia = false,
            awaitingPostSeekFrame = false,
        )

    /**
     * Marks that a decoded video frame has committed to the currently bound surface (either via
     * `onRenderedFirstFrame()` or a verified post-seek `TextureView` update), releasing
     * [awaitingPostSeekFrame] so UI can dissolve its static cover overlay.
     */
    fun onVideoFrameCommitted(): AnimatedArtworkPoolSessionState =
        if (activeOwner == AnimatedArtworkOwner.NONE || hasError) this else copy(
            hasRenderedFrameForMedia = true,
            awaitingPostSeekFrame = false,
            isDecoding = hasValidSurface && boundSurfaceOwner == activeOwner,
        )

    fun onPause(owner: AnimatedArtworkOwner): AnimatedArtworkPoolSessionState {
        val clearedPending = if (owner == AnimatedArtworkOwner.ALBUM) null else pendingAlbumAcquire
        if (activeOwner != owner) return copy(pendingAlbumAcquire = clearedPending)
        return copy(
            desiredPlayingOwner = if (desiredPlayingOwner == owner) AnimatedArtworkOwner.NONE else desiredPlayingOwner,
            awaitingPostSeekFrame = false,
            isDecoding = false,
            pendingAlbumAcquire = clearedPending,
        )
    }

    fun onSurfaceAttached(owner: AnimatedArtworkOwner, valid: Boolean): AnimatedArtworkPoolSessionState {
        if (owner == AnimatedArtworkOwner.NONE) return this
        val nextAlbumValid = if (owner == AnimatedArtworkOwner.ALBUM) valid else albumSurfaceValid
        val nextPlayerValid = if (owner == AnimatedArtworkOwner.PLAYER) valid else playerSurfaceValid
        if (activeOwner != AnimatedArtworkOwner.NONE && activeOwner != owner) {
            return copy(albumSurfaceValid = nextAlbumValid, playerSurfaceValid = nextPlayerValid)
        }
        return copy(
            boundSurfaceOwner = if (valid) owner else AnimatedArtworkOwner.NONE,
            hasValidSurface = valid,
            albumSurfaceValid = nextAlbumValid,
            playerSurfaceValid = nextPlayerValid,
        )
    }

    fun onSurfaceDetached(owner: AnimatedArtworkOwner): AnimatedArtworkPoolSessionState {
        val nextAlbumValid = if (owner == AnimatedArtworkOwner.ALBUM) false else albumSurfaceValid
        val nextPlayerValid = if (owner == AnimatedArtworkOwner.PLAYER) false else playerSurfaceValid
        if (boundSurfaceOwner != owner) {
            return copy(albumSurfaceValid = nextAlbumValid, playerSurfaceValid = nextPlayerValid)
        }
        return copy(
            boundSurfaceOwner = AnimatedArtworkOwner.NONE,
            hasValidSurface = false,
            isDecoding = if (activeOwner == owner) false else isDecoding,
            albumSurfaceValid = nextAlbumValid,
            playerSurfaceValid = nextPlayerValid,
        )
    }

    fun onFirstFrameRendered(): AnimatedArtworkPoolSessionState = onVideoFrameCommitted()

    fun onIsPlayingChanged(isPlaying: Boolean): AnimatedArtworkPoolSessionState =
        if (activeOwner == AnimatedArtworkOwner.NONE) this else copy(
            isDecoding = isPlaying && hasValidSurface && boundSurfaceOwner == activeOwner && !hasError,
        )

    fun onError(): AnimatedArtworkPoolSessionState = copy(
        desiredPlayingOwner = AnimatedArtworkOwner.NONE,
        hasRenderedFrameForMedia = false,
        awaitingPostSeekFrame = false,
        isDecoding = false,
        hasError = true,
        preparedMediaUrl = null,
        preparedCacheOnly = false,
    )

    fun clearPreparedMedia(): AnimatedArtworkPoolSessionState = copy(
        preparedMediaUrl = null,
        preparedCacheOnly = false,
    )

    fun onWarmReleaseExpired(): AnimatedArtworkPoolSessionState =
        if (activeOwner != AnimatedArtworkOwner.NONE) this else clearPreparedMedia()

    fun onRelease(
        owner: AnimatedArtworkOwner,
        clearStoredSurface: Boolean = false,
        keepPreparedWarm: Boolean = false,
    ): AnimatedArtworkPoolSessionState {
        val nextAlbumValid = if (clearStoredSurface && owner == AnimatedArtworkOwner.ALBUM) false else albumSurfaceValid
        val nextPlayerValid = if (clearStoredSurface && owner == AnimatedArtworkOwner.PLAYER) false else playerSurfaceValid
        val clearedPending = if (owner == AnimatedArtworkOwner.ALBUM) null else pendingAlbumAcquire
        val clearedSurface = if (boundSurfaceOwner == owner) {
            copy(
                boundSurfaceOwner = AnimatedArtworkOwner.NONE,
                hasValidSurface = false,
                albumSurfaceValid = nextAlbumValid,
                playerSurfaceValid = nextPlayerValid,
                pendingAlbumAcquire = clearedPending,
            )
        } else {
            copy(
                albumSurfaceValid = nextAlbumValid,
                playerSurfaceValid = nextPlayerValid,
                pendingAlbumAcquire = clearedPending,
            )
        }
        if (clearedSurface.activeOwner != owner) return clearedSurface
        val preservePrepared = keepPreparedWarm && !hasError && preparedMediaUrl != null
        return clearedSurface.copy(
            activeOwner = AnimatedArtworkOwner.NONE,
            desiredPlayingOwner = AnimatedArtworkOwner.NONE,
            requestKey = null,
            mediaUrl = null,
            boundSurfaceOwner = AnimatedArtworkOwner.NONE,
            hasValidSurface = false,
            hasRenderedFrameForMedia = false,
            awaitingPostSeekFrame = false,
            isDecoding = false,
            hasError = false,
            preparedMediaUrl = if (preservePrepared) preparedMediaUrl else null,
            preparedCacheOnly = if (preservePrepared) preparedCacheOnly else false,
        )
    }

    companion object {
        const val DEFAULT_POST_SEEK_POSITION_TOLERANCE_MS: Long = 500L
    }
}
