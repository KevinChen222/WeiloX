package com.amplayer.navidrome.core.playback.artwork

/** Queued Album Detail acquire deferred while Now Playing still owns the sole decoder. */
data class PendingAnimatedArtworkAcquire(
    val owner: AnimatedArtworkOwner,
    val requestKey: String,
    val mediaUrl: String,
    val generation: Long,
)

/**
 * Pure session state tracking decoder ownership, desired playback intent, per-owner surface
 * availability, and deterministic PLAYER -> ALBUM handback across overlay cycles.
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
    val isDecoding: Boolean = false,
    val hasError: Boolean = false,
    val albumSurfaceValid: Boolean = false,
    val playerSurfaceValid: Boolean = false,
    val pendingAlbumAcquire: PendingAnimatedArtworkAcquire? = null,
) {
    val activeDecoderCount: Int
        get() = if (isDecoding && hasValidSurface && boundSurfaceOwner == activeOwner && !hasError) 1 else 0

    val firstFrameReady: Boolean
        get() = hasRenderedFrameForMedia && hasValidSurface && boundSurfaceOwner == activeOwner && !hasError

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

    fun isSamePreparedMedia(
        owner: AnimatedArtworkOwner,
        requestKey: String,
        mediaUrl: String,
        generation: Long,
    ): Boolean = activeOwner == owner &&
        this.requestKey == requestKey &&
        this.mediaUrl == mediaUrl &&
        this.generation == generation &&
        !hasError

    fun onAcquire(
        owner: AnimatedArtworkOwner,
        requestKey: String,
        mediaUrl: String,
        generation: Long,
    ): AnimatedArtworkPoolSessionState {
        if (owner == AnimatedArtworkOwner.NONE) return this
        if (owner == AnimatedArtworkOwner.ALBUM && activeOwner == AnimatedArtworkOwner.PLAYER) {
            return copy(
                pendingAlbumAcquire = PendingAnimatedArtworkAcquire(
                    owner = owner,
                    requestKey = requestKey,
                    mediaUrl = mediaUrl,
                    generation = generation,
                ),
            )
        }
        val ownerSurfaceValid = hasValidSurfaceFor(owner)
        val effectiveBoundOwner = if (ownerSurfaceValid) owner else AnimatedArtworkOwner.NONE
        val clearedPending = if (owner == AnimatedArtworkOwner.ALBUM) null else pendingAlbumAcquire
        if (isSamePreparedMedia(owner, requestKey, mediaUrl, generation)) {
            return copy(
                desiredPlayingOwner = owner,
                boundSurfaceOwner = effectiveBoundOwner,
                hasValidSurface = ownerSurfaceValid,
                pendingAlbumAcquire = clearedPending,
            )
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
            isDecoding = false,
            hasError = false,
            pendingAlbumAcquire = clearedPending,
        )
    }

    fun onPause(owner: AnimatedArtworkOwner): AnimatedArtworkPoolSessionState {
        val clearedPending = if (owner == AnimatedArtworkOwner.ALBUM) null else pendingAlbumAcquire
        if (activeOwner != owner) return copy(pendingAlbumAcquire = clearedPending)
        return copy(
            desiredPlayingOwner = if (desiredPlayingOwner == owner) AnimatedArtworkOwner.NONE else desiredPlayingOwner,
            isDecoding = false,
            pendingAlbumAcquire = clearedPending,
        )
    }

    fun onSurfaceAttached(owner: AnimatedArtworkOwner, valid: Boolean): AnimatedArtworkPoolSessionState {
        if (owner == AnimatedArtworkOwner.NONE) return this
        val nextAlbumValid = if (owner == AnimatedArtworkOwner.ALBUM) valid else albumSurfaceValid
        val nextPlayerValid = if (owner == AnimatedArtworkOwner.PLAYER) valid else playerSurfaceValid
        if (owner == AnimatedArtworkOwner.ALBUM && activeOwner == AnimatedArtworkOwner.PLAYER) {
            return copy(albumSurfaceValid = nextAlbumValid)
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

    fun onFirstFrameRendered(): AnimatedArtworkPoolSessionState =
        if (activeOwner == AnimatedArtworkOwner.NONE || hasError) this else copy(
            hasRenderedFrameForMedia = true,
            isDecoding = hasValidSurface && boundSurfaceOwner == activeOwner,
        )

    fun onIsPlayingChanged(isPlaying: Boolean): AnimatedArtworkPoolSessionState =
        if (activeOwner == AnimatedArtworkOwner.NONE) this else copy(
            isDecoding = isPlaying && hasValidSurface && boundSurfaceOwner == activeOwner && !hasError,
        )

    fun onRelease(
        owner: AnimatedArtworkOwner,
        clearStoredSurface: Boolean = false,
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
        return clearedSurface.copy(
            activeOwner = AnimatedArtworkOwner.NONE,
            desiredPlayingOwner = AnimatedArtworkOwner.NONE,
            requestKey = null,
            mediaUrl = null,
            hasRenderedFrameForMedia = false,
            isDecoding = false,
            hasError = false,
        )
    }
}
