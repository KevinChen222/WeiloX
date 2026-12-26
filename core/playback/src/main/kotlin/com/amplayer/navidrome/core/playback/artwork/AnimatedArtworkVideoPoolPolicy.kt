package com.amplayer.navidrome.core.playback.artwork

/**
 * Exclusive foreground owner of the single shared animated artwork video decoder.
 * At most one surface ([ALBUM] or [PLAYER]) may own the decoder at any instant.
 */
enum class AnimatedArtworkOwner(val wireKey: String) {
    NONE("none"),
    ALBUM("album"),
    PLAYER("player"),
}

/**
 * Observable lifecycle phase of animated album artwork exposed via `/v1/state` and L2 diagnostics.
 */
enum class AnimatedArtworkPlaybackPhase(val wireKey: String) {
    IDLE("idle"),
    LOADING("loading"),
    HANDOFF("handoff"),
    PLAYING("playing"),
    PAUSED_FALLBACK("paused_fallback"),
    ERROR("error"),
}

/**
 * Snapshot of all lifecycle, visibility, accessibility, playback, and network gates governing
 * whether the single shared video decoder is allowed to decode frames.
 */
data class AnimatedArtworkEligibilityInput(
    val featureEnabled: Boolean,
    val reduceMotionEnabled: Boolean,
    val isAppForeground: Boolean,
    val isScreenInteractive: Boolean = true,
    val wifiOnlyEnabled: Boolean = true,
    val isWifiConnected: Boolean = true,
    val albumDetailVisible: Boolean = false,
    val albumDetailHasAsset: Boolean = false,
    val albumDetailIsRemoteAsset: Boolean = false,
    val albumDetailIsDiskCached: Boolean = false,
    val nowPlayingExpanded: Boolean = false,
    val nowPlayingHasAsset: Boolean = false,
    val nowPlayingIsRemoteAsset: Boolean = false,
    val nowPlayingIsDiskCached: Boolean = false,
    val nowPlayingAudioPlaying: Boolean = false,
    val nowPlayingSubViewBlocking: Boolean = false,
)

/**
 * Deterministic decoder ownership and power-gating decision produced by [AnimatedArtworkVideoPoolPolicy].
 */
data class AnimatedArtworkPoolDecision(
    val activeOwner: AnimatedArtworkOwner,
    val shouldDecode: Boolean,
    val pauseReason: String? = null,
    val activeDecoderCount: Int = if (shouldDecode) 1 else 0,
) {
    init {
        require(activeDecoderCount in 0..AnimatedArtworkVideoPoolPolicy.MAX_ACTIVE_DECODERS) {
            "activeDecoderCount ($activeDecoderCount) must be in 0..${AnimatedArtworkVideoPoolPolicy.MAX_ACTIVE_DECODERS}"
        }
        require(!shouldDecode || activeOwner != AnimatedArtworkOwner.NONE) {
            "Cannot decode without an explicit foreground owner"
        }
        require(!shouldDecode || activeDecoderCount == 1) {
            "Decoding state must report exactly 1 active decoder"
        }
        require(shouldDecode || activeDecoderCount == 0) {
            "Non-decoding state must report 0 active decoders"
        }
    }
}

/**
 * Pure policy engine enforcing Issue #12 hardware, power, accessibility, and exclusivity invariants:
 * - Never exceeds [MAX_ACTIVE_DECODERS] (`1`).
 * - Expanded Now Playing exclusively owns the foreground and immediately preempts Album Detail.
 * - Audio pause (on Now Playing), Lyrics/Queue sub-views, collapse, background/screen-off,
 *   Reduce Motion, disabled setting, and Wi-Fi-only blocks stop decoding immediately (`0` decoders).
 */
object AnimatedArtworkVideoPoolPolicy {
    const val MAX_ACTIVE_DECODERS: Int = 1

    const val REASON_SETTING_DISABLED: String = "setting_disabled"
    const val REASON_REDUCE_MOTION: String = "reduce_motion"
    const val REASON_BACKGROUND_OR_SCREEN_OFF: String = "background_or_screen_off"
    const val REASON_LYRICS_OR_QUEUE_ACTIVE: String = "lyrics_or_queue_active"
    const val REASON_AUDIO_PAUSED: String = "audio_paused"
    const val REASON_WIFI_ONLY_BLOCKED: String = "wifi_only_blocked"
    const val REASON_NO_ASSET: String = "no_asset"
    const val REASON_NO_VISIBLE_OWNER: String = "no_visible_owner"
    const val REASON_OCCLUDED_BY_NOW_PLAYING: String = "occluded_by_now_playing"
    const val REASON_OCCLUDED_BY_MODAL: String = "occluded_by_modal"
    const val REASON_SURFACE_DETACHED: String = "surface_detached"

    fun evaluate(input: AnimatedArtworkEligibilityInput): AnimatedArtworkPoolDecision {
        if (!input.featureEnabled) {
            return stopped(AnimatedArtworkOwner.NONE, REASON_SETTING_DISABLED)
        }
        if (input.reduceMotionEnabled) {
            return stopped(AnimatedArtworkOwner.NONE, REASON_REDUCE_MOTION)
        }
        if (!input.isAppForeground || !input.isScreenInteractive) {
            return stopped(AnimatedArtworkOwner.NONE, REASON_BACKGROUND_OR_SCREEN_OFF)
        }

        // Expanded Now Playing always preempts occluded Album Detail so two decoders never run.
        if (input.nowPlayingExpanded) {
            if (input.nowPlayingSubViewBlocking) {
                return stopped(AnimatedArtworkOwner.PLAYER, REASON_LYRICS_OR_QUEUE_ACTIVE)
            }
            if (!input.nowPlayingAudioPlaying) {
                return stopped(AnimatedArtworkOwner.PLAYER, REASON_AUDIO_PAUSED)
            }
            if (!input.nowPlayingHasAsset) {
                return stopped(AnimatedArtworkOwner.NONE, REASON_NO_ASSET)
            }
            if (input.nowPlayingIsRemoteAsset && input.wifiOnlyEnabled && !input.isWifiConnected && !input.nowPlayingIsDiskCached) {
                return stopped(AnimatedArtworkOwner.PLAYER, REASON_WIFI_ONLY_BLOCKED)
            }
            return AnimatedArtworkPoolDecision(
                activeOwner = AnimatedArtworkOwner.PLAYER,
                shouldDecode = true,
                pauseReason = null,
                activeDecoderCount = 1,
            )
        }

        if (input.albumDetailVisible) {
            if (!input.albumDetailHasAsset) {
                return stopped(AnimatedArtworkOwner.NONE, REASON_NO_ASSET)
            }
            if (input.albumDetailIsRemoteAsset && input.wifiOnlyEnabled && !input.isWifiConnected && !input.albumDetailIsDiskCached) {
                return stopped(AnimatedArtworkOwner.ALBUM, REASON_WIFI_ONLY_BLOCKED)
            }
            return AnimatedArtworkPoolDecision(
                activeOwner = AnimatedArtworkOwner.ALBUM,
                shouldDecode = true,
                pauseReason = null,
                activeDecoderCount = 1,
            )
        }

        return stopped(AnimatedArtworkOwner.NONE, REASON_NO_VISIBLE_OWNER)
    }

    private fun stopped(owner: AnimatedArtworkOwner, reason: String): AnimatedArtworkPoolDecision =
        AnimatedArtworkPoolDecision(
            activeOwner = owner,
            shouldDecode = false,
            pauseReason = reason,
            activeDecoderCount = 0,
        )

    /**
     * Reconciles UI transition phase with live decoder hardware state so telemetry (`/v1/state`
     * and L2 diagnostics) can NEVER report `phase == PLAYING` while `activeDecoders == 0`.
     */
    fun reconcilePublishedState(
        owner: AnimatedArtworkOwner,
        requestedPhase: AnimatedArtworkPlaybackPhase,
        isOwnerEligible: Boolean,
        isDecoding: Boolean,
        hasAttachedSurface: Boolean,
        hasFirstFrame: Boolean,
        hasError: Boolean,
        hasAsset: Boolean,
        pauseReason: String?,
    ): PublishedArtworkTelemetry {
        val effectiveOwner = if (hasAsset) owner else AnimatedArtworkOwner.NONE
        val activeDecoders = if (isOwnerEligible && isDecoding && hasAttachedSurface && !hasError) 1 else 0
        val effectivePhase = when {
            hasError -> AnimatedArtworkPlaybackPhase.ERROR
            !hasAsset -> AnimatedArtworkPlaybackPhase.IDLE
            activeDecoders == 1 -> when (requestedPhase) {
                AnimatedArtworkPlaybackPhase.HANDOFF -> AnimatedArtworkPlaybackPhase.HANDOFF
                AnimatedArtworkPlaybackPhase.PLAYING -> AnimatedArtworkPlaybackPhase.PLAYING
                else -> if (hasFirstFrame) AnimatedArtworkPlaybackPhase.PLAYING else AnimatedArtworkPlaybackPhase.LOADING
            }
            !isOwnerEligible -> AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK
            requestedPhase == AnimatedArtworkPlaybackPhase.PLAYING ||
                requestedPhase == AnimatedArtworkPlaybackPhase.HANDOFF -> AnimatedArtworkPlaybackPhase.LOADING
            else -> requestedPhase
        }
        val effectiveReason = when {
            effectivePhase == AnimatedArtworkPlaybackPhase.PLAYING -> null
            !hasAttachedSurface && isOwnerEligible && hasAsset -> REASON_SURFACE_DETACHED
            else -> pauseReason
        }
        return PublishedArtworkTelemetry(
            owner = effectiveOwner,
            phase = effectivePhase,
            activeDecoders = activeDecoders,
            firstFrameRendered = activeDecoders == 1 && hasFirstFrame,
            pauseReason = effectiveReason,
        )
    }
}

/** Reconciled telemetry output guaranteeing `phase == PLAYING` implies `activeDecoders == 1`. */
data class PublishedArtworkTelemetry(
    val owner: AnimatedArtworkOwner,
    val phase: AnimatedArtworkPlaybackPhase,
    val activeDecoders: Int,
    val firstFrameRendered: Boolean,
    val pauseReason: String?,
) {
    init {
        require(activeDecoders in 0..AnimatedArtworkVideoPoolPolicy.MAX_ACTIVE_DECODERS) {
            "activeDecoders must stay in 0..${AnimatedArtworkVideoPoolPolicy.MAX_ACTIVE_DECODERS}"
        }
        require(phase != AnimatedArtworkPlaybackPhase.PLAYING || activeDecoders == 1) {
            "PLAYING telemetry must always report exactly 1 active decoder"
        }
    }
}

/**
 * Pure session state tracking decoder ownership, desired playback intent, and surface attachment
 * across modal overlay pause/resume and `TextureView` surface detach/re-attach cycles.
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
) {
    val activeDecoderCount: Int
        get() = if (isDecoding && hasValidSurface && boundSurfaceOwner == activeOwner && !hasError) 1 else 0

    val firstFrameReady: Boolean
        get() = hasRenderedFrameForMedia && hasValidSurface && boundSurfaceOwner == activeOwner && !hasError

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
        if (owner == AnimatedArtworkOwner.ALBUM && activeOwner == AnimatedArtworkOwner.PLAYER) return this
        if (isSamePreparedMedia(owner, requestKey, mediaUrl, generation)) {
            return copy(desiredPlayingOwner = owner)
        }
        return copy(
            activeOwner = owner,
            desiredPlayingOwner = owner,
            requestKey = requestKey,
            mediaUrl = mediaUrl,
            generation = generation,
            hasRenderedFrameForMedia = false,
            isDecoding = false,
            hasError = false,
        )
    }

    fun onPause(owner: AnimatedArtworkOwner): AnimatedArtworkPoolSessionState {
        if (activeOwner != owner) return this
        return copy(
            desiredPlayingOwner = if (desiredPlayingOwner == owner) AnimatedArtworkOwner.NONE else desiredPlayingOwner,
            isDecoding = false,
        )
    }

    fun onSurfaceAttached(owner: AnimatedArtworkOwner, valid: Boolean): AnimatedArtworkPoolSessionState {
        if (owner == AnimatedArtworkOwner.NONE) return this
        if (owner == AnimatedArtworkOwner.ALBUM && activeOwner == AnimatedArtworkOwner.PLAYER) return this
        return copy(
            boundSurfaceOwner = if (valid) owner else AnimatedArtworkOwner.NONE,
            hasValidSurface = valid,
        )
    }

    fun onSurfaceDetached(owner: AnimatedArtworkOwner): AnimatedArtworkPoolSessionState {
        if (boundSurfaceOwner != owner) return this
        return copy(
            boundSurfaceOwner = AnimatedArtworkOwner.NONE,
            hasValidSurface = false,
            isDecoding = if (activeOwner == owner) false else isDecoding,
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

    fun onRelease(owner: AnimatedArtworkOwner): AnimatedArtworkPoolSessionState {
        val clearedSurface = if (boundSurfaceOwner == owner) {
            copy(boundSurfaceOwner = AnimatedArtworkOwner.NONE, hasValidSurface = false)
        } else {
            this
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

data class AnimatedArtworkDiagnosticEvent(
    val timestampMs: Long,
    val event: String,
    val owner: String,
    val phase: String,
    val activeDecoders: Int,
    val reason: String? = null,
)

data class AnimatedArtworkDiagnosticsSnapshot(
    val owner: AnimatedArtworkOwner = AnimatedArtworkOwner.NONE,
    val phase: AnimatedArtworkPlaybackPhase = AnimatedArtworkPlaybackPhase.IDLE,
    val activeDecoders: Int = 0,
    val firstFrameRendered: Boolean = false,
    val lastPauseReason: String? = null,
    val totalHandoffs: Int = 0,
    val totalErrors: Int = 0,
    val recentEvents: List<AnimatedArtworkDiagnosticEvent> = emptyList(),
)

/**
 * Process-wide, lock-guarded telemetry bridge connecting `:core:playback` animated artwork
 * decoding with `:app` `/v1/state` extras and `DiagnosticsGate`-gated L2 diagnostics.
 * Never retains raw URLs, file paths, or user identifiers.
 */
object AnimatedArtworkDiagnosticsBridge {
    private const val MAX_RECENT_EVENTS: Int = 32
    private val URL_OR_PATH_REGEX = Regex("""(https?://\S+|file://\S+|content://\S+|/\S+)""", RegexOption.IGNORE_CASE)

    private val lock = Any()
    private var owner: AnimatedArtworkOwner = AnimatedArtworkOwner.NONE
    private var phase: AnimatedArtworkPlaybackPhase = AnimatedArtworkPlaybackPhase.IDLE
    private var activeDecoders: Int = 0
    private var firstFrameRendered: Boolean = false
    private var lastPauseReason: String? = null
    private var totalHandoffs: Int = 0
    private var totalErrors: Int = 0
    private val events = ArrayDeque<AnimatedArtworkDiagnosticEvent>(MAX_RECENT_EVENTS)

    fun updateState(
        owner: AnimatedArtworkOwner,
        phase: AnimatedArtworkPlaybackPhase,
        activeDecoders: Int,
        firstFrameRendered: Boolean,
        pauseReason: String? = null,
        eventName: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val clampedDecoders = activeDecoders.coerceIn(0, AnimatedArtworkVideoPoolPolicy.MAX_ACTIVE_DECODERS)
        val safeReason = sanitizeReason(pauseReason)
        synchronized(lock) {
            val prevPhase = this.phase
            this.owner = owner
            this.phase = phase
            this.activeDecoders = clampedDecoders
            this.firstFrameRendered = firstFrameRendered
            if (safeReason != null) {
                this.lastPauseReason = safeReason
            } else if (phase == AnimatedArtworkPlaybackPhase.PLAYING) {
                this.lastPauseReason = null
            }
            if (phase == AnimatedArtworkPlaybackPhase.HANDOFF && prevPhase != AnimatedArtworkPlaybackPhase.HANDOFF) {
                totalHandoffs++
            }
            if (phase == AnimatedArtworkPlaybackPhase.ERROR && prevPhase != AnimatedArtworkPlaybackPhase.ERROR) {
                totalErrors++
            }
            if (!eventName.isNullOrBlank()) {
                if (events.size >= MAX_RECENT_EVENTS) {
                    events.removeFirst()
                }
                events.addLast(
                    AnimatedArtworkDiagnosticEvent(
                        timestampMs = nowMs,
                        event = eventName.take(48),
                        owner = owner.wireKey,
                        phase = phase.wireKey,
                        activeDecoders = clampedDecoders,
                        reason = safeReason,
                    ),
                )
            }
        }
    }

    fun snapshot(): AnimatedArtworkDiagnosticsSnapshot = synchronized(lock) {
        AnimatedArtworkDiagnosticsSnapshot(
            owner = owner,
            phase = phase,
            activeDecoders = activeDecoders,
            firstFrameRendered = firstFrameRendered,
            lastPauseReason = lastPauseReason,
            totalHandoffs = totalHandoffs,
            totalErrors = totalErrors,
            recentEvents = events.toList(),
        )
    }

    fun resetForTesting() {
        synchronized(lock) {
            owner = AnimatedArtworkOwner.NONE
            phase = AnimatedArtworkPlaybackPhase.IDLE
            activeDecoders = 0
            firstFrameRendered = false
            lastPauseReason = null
            totalHandoffs = 0
            totalErrors = 0
            events.clear()
        }
    }

    fun sanitizeReason(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return URL_OR_PATH_REGEX.replace(trimmed, "<redacted>").take(96)
    }
}
