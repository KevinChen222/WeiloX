package com.amplayer.navidrome.ui.artwork

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSample
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.miniplayer.MiniPlayerDynamicArtworkSnapshot
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot

/**
 * Off-main analysis outcome for a captured animated video frame: detected baked top/bottom bar
 * margins plus the real trimmed video-frame edge sample (replacing 1:1 static cover estimates).
 */
@Immutable
data class WarmArtworkAnalysisResult(
    val edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
    val videoEdgeSample: AnimatedArtworkEdgeSample? = null,
)

/** Registered live-surface handoff entry owned by the currently visible Album Detail layer. */
internal data class LiveAnimatedArtworkHandoffEntry(
    val token: Any,
    val albumKey: String,
    val mediaUrl: String?,
    val frameProvider: () -> ImageBitmap?,
    val edgeSample: AnimatedArtworkEdgeSample?,
    val edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
    val videoAspectRatio: Float? = null,
)

/** Snapshot returned to MiniPlayer / NowPlaying when peeking a live Album Detail handoff slot. */
internal data class LiveAnimatedArtworkHandoffPayload(
    val albumKey: String,
    val mediaUrl: String?,
    val frameBitmap: ImageBitmap?,
    val edgeSample: AnimatedArtworkEdgeSample?,
    val edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
    val videoAspectRatio: Float? = null,
)

/**
 * Lightweight thread-safe single-slot in-memory handoff bridge held by [AnimatedArtworkRuntime].
 *
 * When `AlbumDetailAnimatedArtworkLayer` is visible, it registers its active album key, media URL,
 * live `TextureView` frame provider, edge sample, margins, and aspect ratio, and auto-unregisters
 * by identity [token] in `onDispose` so switching albums never leaks or wipes a newer screen.
 */
class AnimatedArtworkLiveHandoffSlot {
    private val lock = Any()
    private var activeEntry: LiveAnimatedArtworkHandoffEntry? = null

    fun register(
        token: Any,
        albumKey: String,
        mediaUrl: String?,
        frameProvider: () -> ImageBitmap?,
        edgeSample: AnimatedArtworkEdgeSample?,
        edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
        videoAspectRatio: Float? = null,
    ) {
        if (albumKey.isBlank()) return
        synchronized(lock) {
            activeEntry = LiveAnimatedArtworkHandoffEntry(
                token = token,
                albumKey = albumKey,
                mediaUrl = mediaUrl?.takeIf { it.isNotBlank() },
                frameProvider = frameProvider,
                edgeSample = edgeSample,
                edgeMargins = edgeMargins,
                videoAspectRatio = videoAspectRatio,
            )
        }
    }

    fun unregister(token: Any) {
        synchronized(lock) {
            if (activeEntry?.token === token) {
                activeEntry = null
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            activeEntry = null
        }
    }

    internal fun matchesAlbumOrMedia(albumKey: String?, mediaUrl: String? = null): Boolean {
        val entry = synchronized(lock) { activeEntry } ?: return false
        return entryMatches(entry, albumKey, mediaUrl)
    }

    internal fun peekFor(
        albumKey: String?,
        mediaUrl: String? = null,
        captureFrame: Boolean = true,
    ): LiveAnimatedArtworkHandoffPayload? {
        val entry = synchronized(lock) { activeEntry } ?: return null
        if (!entryMatches(entry, albumKey, mediaUrl)) return null
        val frame = if (captureFrame) {
            try {
                entry.frameProvider()
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        return LiveAnimatedArtworkHandoffPayload(
            albumKey = entry.albumKey,
            mediaUrl = entry.mediaUrl,
            frameBitmap = frame,
            edgeSample = entry.edgeSample,
            edgeMargins = entry.edgeMargins,
            videoAspectRatio = entry.videoAspectRatio,
        )
    }

    private fun entryMatches(
        entry: LiveAnimatedArtworkHandoffEntry,
        albumKey: String?,
        mediaUrl: String?,
    ): Boolean {
        if (!albumKey.isNullOrBlank()) {
            return entry.albumKey == albumKey
        }
        return !mediaUrl.isNullOrBlank() && entry.mediaUrl != null && entry.mediaUrl == mediaUrl
    }
}

internal fun buildAnimatedArtworkAlbumKey(serverId: ServerId, albumId: String): String =
    "${serverId.value}:$albumId"

internal fun buildAnimatedArtworkAlbumKey(album: Album): String =
    buildAnimatedArtworkAlbumKey(album.serverId, album.id)

internal fun buildAnimatedArtworkAlbumKey(song: Song): String =
    buildAnimatedArtworkAlbumKey(song.serverId, song.albumId?.takeIf { it.isNotBlank() } ?: song.id)

/**
 * Pure snapshot combiner preferring a live Album Detail handoff frame for the same album/media
 * over [warmHit], falling back to [fallbackEdgeSample] when neither source holds a sampled video
 * edge yet, and computing stage-anchored [NowPlayingMeltGradientSpec] for Layer 2.5 tall-card morphs.
 */
internal fun buildDynamicArtworkSnapshotFromSources(
    liveHit: LiveAnimatedArtworkHandoffPayload?,
    warmHit: WarmCachedArtwork?,
    fallbackEdgeSample: AnimatedArtworkEdgeSample? = null,
    viewportAspectRatio: Float = 0.45f,
    expectedAlbumKey: String? = null,
): MiniPlayerDynamicArtworkSnapshot? {
    val verifiedLiveHit = liveHit?.takeIf {
        expectedAlbumKey.isNullOrBlank() || it.albumKey == expectedAlbumKey
    }
    if (verifiedLiveHit == null && warmHit == null) return null
    val posterBitmap = verifiedLiveHit?.frameBitmap ?: warmHit?.posterBitmap
    val edgeMargins = when {
        verifiedLiveHit != null && verifiedLiveHit.edgeMargins.hasTrim -> verifiedLiveHit.edgeMargins
        warmHit != null && warmHit.edgeMargins.hasTrim -> warmHit.edgeMargins
        verifiedLiveHit != null -> verifiedLiveHit.edgeMargins
        else -> warmHit?.edgeMargins ?: VideoEdgeMargins()
    }
    val videoAspectRatio = verifiedLiveHit?.videoAspectRatio
        ?: warmHit?.spec?.normalizedAspectRatio
        ?: posterBitmap?.takeIf { it.height > 0 }?.let { it.width.toFloat() / it.height.toFloat() }
    val resolvedEdgeSample = verifiedLiveHit?.edgeSample ?: warmHit?.edgeSample ?: fallbackEdgeSample
    val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(
        videoAspectRatio = videoAspectRatio,
        viewportAspectRatio = viewportAspectRatio,
        isNowPlaying = true,
    )
    val meltSpec = resolvedEdgeSample?.let {
        AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(it, stageFraction = stageFraction)
    }
    return MiniPlayerDynamicArtworkSnapshot(
        posterBitmap = posterBitmap,
        meltSpec = meltSpec,
        edgeMargins = edgeMargins,
        videoAspectRatio = videoAspectRatio,
        isActive = true,
    )
}

/**
 * Zero-I/O check returning whether [song] has either an active live Album Detail handoff entry
 * or a persistent warm-cache hit ready for full-bleed dynamic tall-card morphing.
 */
internal fun AnimatedArtworkRuntime.hasActiveDynamicArtworkForSongSync(
    song: Song?,
    prefs: AnimatedArtworkPrefsSnapshot = preferencesRepository.latestSnapshot,
): Boolean {
    if (song == null || !prefs.enabled) return false
    val albumKey = buildAnimatedArtworkAlbumKey(song)
    if (liveHandoff.matchesAlbumOrMedia(albumKey = albumKey)) return true
    return hasCachedForSongSync(song, prefs)
}

/**
 * Synchronous Frame-0 snapshot lookup for MiniPlayer <-> Now Playing dynamic tall-card morphs.
 * Prefers an active live `AlbumDetail` frame for the same album/song, falls back to
 * [WarmCachedArtwork], and samples [fallbackStaticBitmap] only if no video edge sample exists yet.
 */
internal fun AnimatedArtworkRuntime.peekActiveDynamicSnapshotForSongSync(
    song: Song?,
    fallbackStaticBitmap: Bitmap? = null,
    viewportAspectRatio: Float = 0.45f,
    prefs: AnimatedArtworkPrefsSnapshot = preferencesRepository.latestSnapshot,
): MiniPlayerDynamicArtworkSnapshot? {
    if (song == null || !prefs.enabled) return null
    val albumKey = buildAnimatedArtworkAlbumKey(song)
    val resolvedAlbumId = song.albumId?.takeIf { it.isNotBlank() } ?: song.id
    val expectedWarmKeyPrefix = "${song.serverId.value}|$resolvedAlbumId|"
    val warmHit = lookupCachedForSongSync(song, prefs, includePoster = true)
        ?.takeIf { it.cacheKey.startsWith(expectedWarmKeyPrefix) }
    val warmUrl = warmHit?.spec?.preferredVideoUrl(preferTall = true)
    val liveHit = liveHandoff.peekFor(albumKey = albumKey, mediaUrl = warmUrl, captureFrame = true)
        ?.takeIf { it.albumKey == albumKey }
    if (liveHit == null && warmHit == null) return null
    val fallbackSample = if (liveHit?.edgeSample == null && warmHit?.edgeSample == null) {
        fallbackStaticBitmap?.let(::extractEdgeSampleFromBitmap)
    } else {
        null
    }
    return buildDynamicArtworkSnapshotFromSources(
        liveHit = liveHit,
        warmHit = warmHit,
        fallbackEdgeSample = fallbackSample,
        viewportAspectRatio = viewportAspectRatio,
        expectedAlbumKey = albumKey,
    )
}

/** Pure-JVM pixel analyzer cropping baked black bars before sampling the real video-frame edges. */
internal fun analyzeVideoFramePixels(
    pixels: IntArray,
    width: Int,
    height: Int,
    explicitEdgeMargins: VideoEdgeMargins? = null,
): WarmArtworkAnalysisResult {
    if (pixels.isEmpty() || width <= 0 || height <= 0 || pixels.size < width * height) {
        return WarmArtworkAnalysisResult(explicitEdgeMargins ?: VideoEdgeMargins(), null)
    }
    val margins = explicitEdgeMargins
        ?: AnimatedArtworkTopBorderDetector.detectUniformVideoEdgeMargins(pixels, width, height)
    val sample = sampleVideoEdgeSampleWithMargins(pixels, width, height, margins)
    return WarmArtworkAnalysisResult(edgeMargins = margins, videoEdgeSample = sample)
}

internal fun sampleVideoEdgeSampleWithMargins(
    pixels: IntArray,
    width: Int,
    height: Int,
    margins: VideoEdgeMargins,
): AnimatedArtworkEdgeSample {
    if (!margins.hasTrim) return AnimatedArtworkEdgeSampler.sampleEdges(pixels, width, height)
    val yTop = (height * margins.sanitizedTop).toInt().coerceIn(0, (height - 2).coerceAtLeast(0))
    val yBottom = (height * (1f - margins.sanitizedBottom)).toInt().coerceIn(yTop + 1, height)
    val sliceH = (yBottom - yTop).coerceAtLeast(1)
    return AnimatedArtworkEdgeSampler.sampleEdges(
        pixels.copyOfRange(yTop * width, (yTop + sliceH) * width),
        width,
        sliceH,
    )
}

internal fun analyzeVideoFrameBitmap(
    bitmap: Bitmap?,
    explicitEdgeMargins: VideoEdgeMargins? = null,
): WarmArtworkAnalysisResult {
    if (bitmap == null || bitmap.isRecycled) {
        return WarmArtworkAnalysisResult(explicitEdgeMargins ?: VideoEdgeMargins(), null)
    }
    val safe = (if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap)
        ?: return WarmArtworkAnalysisResult(explicitEdgeMargins ?: VideoEdgeMargins(), null)
    return try {
        val w = safe.width.coerceAtLeast(1)
        val h = safe.height.coerceAtLeast(1)
        val pixels = IntArray(w * h)
        safe.getPixels(pixels, 0, w, 0, 0, w, h)
        analyzeVideoFramePixels(pixels, w, h, explicitEdgeMargins)
    } catch (_: Throwable) {
        WarmArtworkAnalysisResult(explicitEdgeMargins ?: VideoEdgeMargins(), null)
    } finally {
        if (safe !== bitmap) safe.recycle()
    }
}

internal fun extractEdgeSampleFromBitmap(bitmap: Bitmap): AnimatedArtworkEdgeSample? {
    if (bitmap.isRecycled) return null
    val safeBitmap = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
    if (safeBitmap == null) return null
    return try {
        val w = safeBitmap.width.coerceAtLeast(1)
        val h = safeBitmap.height.coerceAtLeast(1)
        val pixels = IntArray(w * h)
        safeBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        AnimatedArtworkEdgeSampler.sampleEdges(pixels, w, h)
    } catch (_: Throwable) {
        null
    } finally {
        if (safeBitmap !== bitmap) safeBitmap.recycle()
    }
}
