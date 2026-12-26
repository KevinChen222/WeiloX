package com.amplayer.navidrome.core.designsystem.cover

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.painter.Painter
import coil3.Image as CoilImage
import coil3.compose.asPainter

/**
 * Bounded composition-scoped registry retaining the live decoded [Painter] for recent Now Playing
 * and MiniPlayer covers keyed by source-agnostic [SubsonicCoverRequest.artworkIdentityKey].
 *
 * Guarantees Frame-0 synchronous handoff across NowPlaying <-> MiniPlayer collapse/expand and
 * portrait Controls <-> Lyrics/Queue morphs even if Android or Coil clears the global `MemoryCache`
 * during a prolonged screen lock (`TRIM_MEMORY_BACKGROUND` / `TRIM_MEMORY_COMPLETE`).
 */
@Stable
class NowPlayingLiveCoverPainterHolder(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private data class Entry(
        val painter: Painter,
        val priority: Int,
        val aspectRatio: Float?,
    )

    private val entries = LinkedHashMap<String, Entry>(maxEntries + 1, 0.75f, true)
    private var revision by mutableIntStateOf(0)

    /**
     * Publishes a live decoded [painter] for [artworkIdentityKey]. Lower-priority painters (such as
     * a MiniPlayer thumbnail) never overwrite a higher-priority hero painter already cached for the
     * same identity key.
     */
    fun publish(
        artworkIdentityKey: String?,
        painter: Painter?,
        priority: Int = PRIORITY_HERO,
        aspectRatio: Float? = null,
    ) {
        val key = artworkIdentityKey?.takeIf { it.isNotBlank() } ?: return
        if (painter == null) return
        val safeAspect = aspectRatio?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.25f, 4f)
        val changed = synchronized(entries) {
            val existing = entries[key]
            if (existing != null && existing.priority > priority) {
                return@synchronized false
            }
            val mergedAspect = safeAspect ?: existing?.aspectRatio
            if (existing != null &&
                existing.painter === painter &&
                existing.priority == priority &&
                existing.aspectRatio == mergedAspect
            ) {
                return@synchronized false
            }
            entries[key] = Entry(painter = painter, priority = priority, aspectRatio = mergedAspect)
            val limit = maxEntries.coerceAtLeast(1)
            while (entries.size > limit) {
                entries.remove(entries.keys.first())
            }
            true
        }
        if (changed) {
            revision += 1
        }
    }

    /**
     * Returns the retained live [Painter] for [artworkIdentityKey], subscribing the caller to
     * updates when a new or higher-resolution painter is published for the track.
     */
    fun painterFor(artworkIdentityKey: String?): Painter? {
        val key = artworkIdentityKey?.takeIf { it.isNotBlank() } ?: return null
        revision
        return synchronized(entries) { entries[key]?.painter }
    }

    /** Non-reactive lookup for paths that must not subscribe to snapshot invalidations. */
    fun peekPainter(artworkIdentityKey: String?): Painter? {
        val key = artworkIdentityKey?.takeIf { it.isNotBlank() } ?: return null
        return synchronized(entries) { entries[key]?.painter }
    }

    /** Returns the retained natural aspect ratio (`width / height`) for [artworkIdentityKey], if known. */
    fun aspectRatioFor(artworkIdentityKey: String?): Float? {
        val key = artworkIdentityKey?.takeIf { it.isNotBlank() } ?: return null
        revision
        return synchronized(entries) { entries[key]?.aspectRatio }
    }

    fun size(): Int = synchronized(entries) { entries.size }

    fun clear() {
        val hadEntries = synchronized(entries) {
            val nonEmpty = entries.isNotEmpty()
            entries.clear()
            nonEmpty
        }
        if (hadEntries) {
            revision += 1
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 3
        const val PRIORITY_THUMBNAIL: Int = 1
        const val PRIORITY_PREVIEW: Int = 2
        const val PRIORITY_HERO: Int = 3
    }
}

val LocalNowPlayingLiveCoverPainterHolder =
    compositionLocalOf<NowPlayingLiveCoverPainterHolder?> { null }

/**
 * Resolves a synchronous Frame-0 [Painter] for [coverRequest], preferring Coil's [preview] when
 * available (and publishing it into [holder] post-composition so subsequent morphs stay warm) and
 * falling back to the live decoded [Painter] retained in [holder] when Coil's memory cache is empty.
 */
@Composable
fun rememberLiveNowPlayingCoverPainter(
    context: Context,
    coverRequest: SubsonicCoverRequest?,
    preview: CoilImage?,
    holder: NowPlayingLiveCoverPainterHolder? = LocalNowPlayingLiveCoverPainterHolder.current,
    previewPriority: Int = NowPlayingLiveCoverPainterHolder.PRIORITY_PREVIEW,
): Painter? {
    val previewPainter = remember(context, preview) {
        preview?.let { img -> runCatching { img.asPainter(context) }.getOrNull() }
    }
    val identityKey = coverRequest?.artworkIdentityKey
    if (previewPainter != null && holder != null && identityKey != null) {
        val aspect = preview?.let { img ->
            if (img.width > 0 && img.height > 0) img.width.toFloat() / img.height.toFloat() else null
        }
        SideEffect {
            holder.publish(
                artworkIdentityKey = identityKey,
                painter = previewPainter,
                priority = previewPriority,
                aspectRatio = aspect,
            )
        }
    }
    return previewPainter ?: holder?.painterFor(identityKey)
}
