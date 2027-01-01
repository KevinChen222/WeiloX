package com.amplayer.navidrome.ui.artwork

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSample
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import java.util.WeakHashMap

/** Lightweight immutable handoff entry owned by Now Playing for 0ms swipe-down collapse. */
internal data class PlayerAnimatedArtworkHandoffEntry(
    val token: Any, val albumKey: String, val mediaUrl: String?,
    val frameBitmap: ImageBitmap?, val frameProvider: (() -> ImageBitmap?)?,
    val edgeSample: AnimatedArtworkEdgeSample?, val edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
    val videoAspectRatio: Float? = null, val hasFreshPausedFrame: Boolean = false,
    val onCapturedFrame: ((ImageBitmap) -> Unit)? = null,
)

private val playerHandoffSlotsLock = Any()
private val playerHandoffSlots = WeakHashMap<AnimatedArtworkRuntime, NowPlayingAnimatedArtworkHandoffSlot>()

/** Decoupled Now Playing handoff slot on [AnimatedArtworkRuntime] (never overwrites `liveHandoff`). */
internal val AnimatedArtworkRuntime.playerHandoff: NowPlayingAnimatedArtworkHandoffSlot
    get() = synchronized(playerHandoffSlotsLock) {
        playerHandoffSlots.getOrPut(this) { NowPlayingAnimatedArtworkHandoffSlot() }
    }

/**
 * RAM-only frozen frame published by full-screen Now Playing on freeze/collapse so an underlying
 * Album Detail screen for the exact same canonical `(serverId:albumId, mediaUrl)` can adopt it on
 * Frame 0 without flashing its pre-expand frame and without ever mutating
 * `AnimatedArtworkWarmCache.firstFramePoster`.
 */
@Immutable
internal data class PublishedPlayerFrozenFrame(
    val albumKey: String,
    val mediaUrl: String,
    val frameBitmap: ImageBitmap,
    val generation: Long,
) {
    /**
     * Strictly matches canonical `serverId:albumId` (Plugin-First multi-instance isolated) plus
     * `mediaUrl`, while verifying [frameBitmap] is still non-recycled with positive dimensions.
     */
    fun matchesAlbumAndMedia(
        targetAlbumKey: String?,
        targetMediaUrl: String?,
        isBitmapValid: (ImageBitmap) -> Boolean = ::isValidHandoffImageBitmap,
    ): Boolean {
        if (generation <= 0L) return false
        if (albumKey.isBlank() || targetAlbumKey.isNullOrBlank() || albumKey != targetAlbumKey) return false
        if (mediaUrl.isBlank() || targetMediaUrl.isNullOrBlank() || mediaUrl != targetMediaUrl) return false
        return isBitmapValid(frameBitmap)
    }
}

/**
 * Validates that [bitmap] has positive dimensions and, when backed by an Android `Bitmap`, has not
 * been recycled. Safely falls back to dimension checks for pure-JVM test fake `ImageBitmap`s.
 */
internal fun isValidHandoffImageBitmap(bitmap: ImageBitmap?): Boolean {
    if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) return false
    val androidBitmap = try {
        bitmap.asAndroidBitmap()
    } catch (_: UnsupportedOperationException) {
        return true
    } catch (_: Throwable) {
        return false
    }
    return !androidBitmap.isRecycled && androidBitmap.width > 0 && androidBitmap.height > 0
}

/** Returns true when registering a new player entry should clear a stale/invalid published frame. */
internal fun shouldClearPublishedFrozenFrameOnRegister(
    published: PublishedPlayerFrozenFrame?,
    albumKey: String,
    mediaUrl: String?,
    isBitmapValid: (ImageBitmap) -> Boolean = ::isValidHandoffImageBitmap,
): Boolean {
    if (published == null) return false
    if (!isBitmapValid(published.frameBitmap)) return true
    if (published.albumKey != albumKey) return true
    return mediaUrl != null && published.mediaUrl != mediaUrl
}

/**
 * Seeds `lastConsumedPlayerHandoffGen` when Album Detail mounts: fresh non-occluded opens ignore
 * any older published frame from prior sessions, while occluded mounts remain eligible to adopt.
 */
internal fun initialConsumedPlayerHandoffGeneration(
    published: PublishedPlayerFrozenFrame?,
    nowPlayingExpanded: Boolean,
): Long = if (nowPlayingExpanded) 0L else (published?.generation ?: 0L)

/**
 * Resolves an unconsumed, strictly matching player frozen handoff frame for Album Detail exposure
 * and `OCCLUSION_RECOVERY`. Returns `null` during fresh `OPENING`, `FIRST_FRAME` (when not
 * occluded), `DRAGGING`, `CLOSING`, or after [lastConsumedGeneration] has already adopted the frame.
 */
internal fun resolvePendingPlayerFrozenFrame(
    published: PublishedPlayerFrozenFrame?,
    albumKey: String?,
    mediaUrl: String?,
    lastConsumedGeneration: Long,
    isOpening: Boolean,
    isDragging: Boolean,
    isClosing: Boolean,
    displayFrameRole: AnimatedArtworkDisplayFrameRole,
    nowPlayingExpanded: Boolean,
    isBitmapValid: (ImageBitmap) -> Boolean = ::isValidHandoffImageBitmap,
): PublishedPlayerFrozenFrame? {
    if (published == null || isOpening || isDragging || isClosing) return null
    if (displayFrameRole == AnimatedArtworkDisplayFrameRole.FIRST_FRAME && !nowPlayingExpanded) return null
    if (published.generation <= lastConsumedGeneration) return null
    return published.takeIf { it.matchesAlbumAndMedia(albumKey, mediaUrl, isBitmapValid) }
}

/** Publishes a non-null Now Playing frozen frame into [slot] when canonical metadata is present. */
internal fun publishNowPlayingFreezeHandoff(
    slot: NowPlayingAnimatedArtworkHandoffSlot,
    albumKey: String?,
    mediaUrl: String?,
    frameBitmap: ImageBitmap?,
    reason: String,
): PublishedPlayerFrozenFrame? {
    if (albumKey.isNullOrBlank() || mediaUrl.isNullOrBlank() || frameBitmap == null) return null
    return slot.publishFrozenFrame(albumKey = albumKey, mediaUrl = mediaUrl, frameBitmap = frameBitmap, reason = reason)
}

internal fun recordPlayerFreezeHandoffEvent(reason: String) {
    AnimatedArtworkDiagnosticsBridge.recordHandoffEvent(
        event = AnimatedArtworkDiagnosticsBridge.EVENT_PLAYER_FREEZE_HANDOFF,
        owner = AnimatedArtworkOwner.PLAYER,
        reason = reason,
    )
}

internal fun recordAlbumHandoffAdoptedEvent(reason: String = "player_frozen_handoff") {
    AnimatedArtworkDiagnosticsBridge.recordHandoffEvent(
        event = AnimatedArtworkDiagnosticsBridge.EVENT_ALBUM_HANDOFF_ADOPTED,
        owner = AnimatedArtworkOwner.ALBUM,
        reason = reason,
    )
}
