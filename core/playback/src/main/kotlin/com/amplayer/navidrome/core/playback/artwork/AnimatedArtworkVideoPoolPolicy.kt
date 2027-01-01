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
    const val IDLE_DECODER_RELEASE_TIMEOUT_MS: Long = 5_000L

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
    const val REASON_TRANSITION_SCALING: String = "transition_scaling"
    const val REASON_TRANSITION_DRAGGING: String = "transition_dragging"

    /** Backgrounding / screen-off must tear down MediaCodec immediately rather than holding a paused ExoPlayer. */
    fun shouldReleaseDecoderOnPause(reason: String?): Boolean =
        reason == REASON_BACKGROUND_OR_SCREEN_OFF

    /** Releases the idle ExoPlayer once no owner is active and no Album Detail handback is queued. */
    fun shouldReleaseDecoderWhenIdle(
        activeOwner: AnimatedArtworkOwner,
        hasPendingAlbumHandback: Boolean,
    ): Boolean = activeOwner == AnimatedArtworkOwner.NONE && !hasPendingAlbumHandback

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

    /**
     * Pure ownership guard ensuring an occluded/paused [AnimatedArtworkOwner.ALBUM] surface cannot
     * overwrite a diagnostics bridge snapshot already owned by [AnimatedArtworkOwner.PLAYER] or
     * cleared to [AnimatedArtworkOwner.NONE] while Now Playing is expanded.
     */
    fun shouldAllowDiagnosticsUpdate(
        currentOwner: AnimatedArtworkOwner,
        incomingOwner: AnimatedArtworkOwner,
        incomingPhase: AnimatedArtworkPlaybackPhase,
        incomingActiveDecoders: Int,
        incomingPauseReason: String? = null,
        nowPlayingExpanded: Boolean = false,
    ): Boolean {
        if (incomingOwner != AnimatedArtworkOwner.ALBUM) return true
        val isStoppedOrOccluded = incomingActiveDecoders == 0 ||
            incomingPhase == AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK ||
            incomingPhase == AnimatedArtworkPlaybackPhase.IDLE ||
            incomingPauseReason == REASON_OCCLUDED_BY_NOW_PLAYING
        if (!isStoppedOrOccluded) return true
        if (currentOwner == AnimatedArtworkOwner.PLAYER) return false
        if (nowPlayingExpanded && currentOwner != AnimatedArtworkOwner.ALBUM) return false
        return true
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
    val cacheHit: Boolean = false,
    val visualDynamicActive: Boolean = false,
)

/**
 * Process-wide, lock-guarded telemetry bridge connecting `:core:playback` animated artwork
 * decoding with `:app` `/v1/state` extras and `DiagnosticsGate`-gated L2 diagnostics.
 * Never retains raw URLs, file paths, or user identifiers.
 */
object AnimatedArtworkDiagnosticsBridge {
    const val EVENT_PLAYER_FREEZE_HANDOFF: String = "player_freeze_handoff"
    const val EVENT_ALBUM_HANDOFF_ADOPTED: String = "album_handoff_adopted"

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
    private var cacheHit: Boolean = false
    private var visualDynamicActive: Boolean = false
    private var nowPlayingExpanded: Boolean = false
    private var pendingCrossOwnerHandoff: Boolean = false
    private val events = ArrayDeque<AnimatedArtworkDiagnosticEvent>(MAX_RECENT_EVENTS)

    fun setNowPlayingExpanded(expanded: Boolean) {
        synchronized(lock) {
            nowPlayingExpanded = expanded
        }
    }

    /**
     * Records a lightweight handoff diagnostic event into the bounded [recentEvents] ring buffer
     * without mutating active owner, phase, decoder count, or handoff counters.
     */
    fun recordHandoffEvent(
        event: String,
        owner: AnimatedArtworkOwner = AnimatedArtworkOwner.NONE,
        reason: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val safeEvent = event.trim().take(48)
        if (safeEvent.isEmpty()) return
        val safeReason = sanitizeReason(reason)
        synchronized(lock) {
            val effectiveOwner = if (owner != AnimatedArtworkOwner.NONE) owner else this.owner
            if (events.size >= MAX_RECENT_EVENTS) {
                events.removeFirst()
            }
            events.addLast(
                AnimatedArtworkDiagnosticEvent(
                    timestampMs = nowMs,
                    event = safeEvent,
                    owner = effectiveOwner.wireKey,
                    phase = this.phase.wireKey,
                    activeDecoders = this.activeDecoders,
                    reason = safeReason,
                ),
            )
        }
    }

    fun updateState(
        owner: AnimatedArtworkOwner,
        phase: AnimatedArtworkPlaybackPhase,
        activeDecoders: Int,
        firstFrameRendered: Boolean,
        pauseReason: String? = null,
        eventName: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        cacheHit: Boolean? = null,
        visualDynamicActive: Boolean? = null,
    ) {
        val clampedDecoders = activeDecoders.coerceIn(0, AnimatedArtworkVideoPoolPolicy.MAX_ACTIVE_DECODERS)
        val safeReason = sanitizeReason(pauseReason)
        synchronized(lock) {
            if (!AnimatedArtworkVideoPoolPolicy.shouldAllowDiagnosticsUpdate(
                    currentOwner = this.owner,
                    incomingOwner = owner,
                    incomingPhase = phase,
                    incomingActiveDecoders = clampedDecoders,
                    incomingPauseReason = safeReason,
                    nowPlayingExpanded = this.nowPlayingExpanded,
                )
            ) {
                return
            }
            val prevOwner = this.owner
            val prevPhase = this.phase
            this.owner = owner
            this.phase = phase
            this.activeDecoders = clampedDecoders
            this.firstFrameRendered = firstFrameRendered
            val isClearedState = owner == AnimatedArtworkOwner.NONE ||
                phase == AnimatedArtworkPlaybackPhase.IDLE ||
                phase == AnimatedArtworkPlaybackPhase.ERROR
            if (cacheHit != null) {
                this.cacheHit = cacheHit
            } else if (isClearedState) {
                this.cacheHit = false
            }
            if (visualDynamicActive != null) {
                this.visualDynamicActive = visualDynamicActive
            } else if (phase == AnimatedArtworkPlaybackPhase.PLAYING ||
                phase == AnimatedArtworkPlaybackPhase.HANDOFF
            ) {
                this.visualDynamicActive = true
            } else if (isClearedState) {
                this.visualDynamicActive = false
            }
            val preserveOccludedReason = this.nowPlayingExpanded &&
                this.lastPauseReason == AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING &&
                safeReason == AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET &&
                owner == AnimatedArtworkOwner.NONE &&
                phase == AnimatedArtworkPlaybackPhase.IDLE
            if (safeReason != null && !preserveOccludedReason) {
                this.lastPauseReason = safeReason
            } else if (phase == AnimatedArtworkPlaybackPhase.PLAYING) {
                this.lastPauseReason = null
            }
            val isActiveVisualPhase = phase == AnimatedArtworkPlaybackPhase.HANDOFF ||
                phase == AnimatedArtworkPlaybackPhase.PLAYING
            val isCrossOwnerSwitch = prevOwner != AnimatedArtworkOwner.NONE &&
                owner != AnimatedArtworkOwner.NONE &&
                prevOwner != owner
            val isColdHandoffEdge = phase == AnimatedArtworkPlaybackPhase.HANDOFF &&
                prevPhase != AnimatedArtworkPlaybackPhase.HANDOFF
            val isLiveHandoffEvent = eventName == "live_handoff"
            val isCrossOwnerTakeover = isActiveVisualPhase &&
                (isCrossOwnerSwitch || (pendingCrossOwnerHandoff && owner != AnimatedArtworkOwner.NONE))
            if (isColdHandoffEdge || isLiveHandoffEvent || isCrossOwnerTakeover) {
                totalHandoffs++
                pendingCrossOwnerHandoff = false
            } else if (isCrossOwnerSwitch && phase == AnimatedArtworkPlaybackPhase.LOADING) {
                pendingCrossOwnerHandoff = true
            } else if (isClearedState) {
                pendingCrossOwnerHandoff = false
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
            cacheHit = cacheHit,
            visualDynamicActive = visualDynamicActive,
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
            cacheHit = false
            visualDynamicActive = false
            nowPlayingExpanded = false
            pendingCrossOwnerHandoff = false
            events.clear()
        }
    }

    fun sanitizeReason(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return URL_OR_PATH_REGEX.replace(trimmed, "<redacted>").take(96)
    }
}
