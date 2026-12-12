package com.amplayer.navidrome.ui.common

import android.content.Context
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

internal const val PODCAST_RESUME_MIN_SAVE_MS: Long = 5_000L
internal const val PODCAST_RESUME_COMPLETION_RATIO: Float = 0.95f
internal const val PODCAST_RESUME_COMPLETION_REMAINING_MS: Long = 10_000L
internal const val PODCAST_RESUME_PERIODIC_SAVE_INTERVAL_MS: Long = 10_000L

internal fun SubsonicCoverRequest.Companion.fromPodcast(
    podcast: Podcast,
    tier: CoverArtTier = CoverArtTier.GRID_400,
    fallbackServerId: ServerId? = null,
): SubsonicCoverRequest? {
    val cover = podcast.coverArt?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val resolvedServerId = podcast.serverId ?: fallbackServerId ?: return null
    return SubsonicCoverRequest(
        serverId = resolvedServerId,
        coverArtId = cover,
        tier = tier,
    )
}

internal fun Podcast.resolvedServerId(fallbackServerId: ServerId?): ServerId? =
    serverId ?: fallbackServerId

internal fun formatPodcastSubtitle(
    podcast: Podcast,
    context: Context? = null,
): String {
    val parts = buildList {
        podcast.host.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
        podcast.category.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
        if (podcast.episodeCount > 0) {
            add(
                context?.getString(R.string.bm_podcast_episodes_full, podcast.episodeCount)
                    ?: "${podcast.episodeCount} Episodes",
            )
        }
    }
    return parts.joinToString(" · ").ifEmpty {
        context?.getString(R.string.bm_podcast_fallback) ?: "Podcast"
    }
}

internal fun formatPodcastCompactMeta(
    podcast: Podcast,
    context: Context? = null,
): String {
    val parts = buildList {
        podcast.host.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
        if (podcast.episodeCount > 0) {
            add(
                context?.getString(R.string.bm_podcast_episodes_short, podcast.episodeCount)
                    ?: "${podcast.episodeCount} ep",
            )
        } else {
            podcast.category.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
        }
    }
    return parts.joinToString(" · ").ifEmpty {
        context?.getString(R.string.bm_podcast_fallback) ?: "Podcast"
    }
}

internal fun formatPodcastSubscriberCount(
    count: Long,
    context: Context? = null,
): String {
    if (count <= 0L) return ""
    val locale = context?.resources?.configuration?.locales?.get(0) ?: Locale.getDefault()
    val isZh = locale.language.equals("zh", ignoreCase = true)
    return if (context != null) {
        if (isZh) {
            when {
                count >= 100_000_000L -> context.getString(R.string.bm_podcast_subscribers_m, count / 100_000_000.0)
                count >= 10_000L -> context.getString(R.string.bm_podcast_subscribers_k, count / 10_000.0)
                else -> context.getString(R.string.bm_podcast_subscribers_exact, count)
            }
        } else {
            when {
                count >= 1_000_000L -> context.getString(R.string.bm_podcast_subscribers_m, count / 1_000_000.0)
                count >= 1_000L -> context.getString(R.string.bm_podcast_subscribers_k, count / 1_000.0)
                else -> context.getString(R.string.bm_podcast_subscribers_exact, count)
            }
        }
    } else {
        when {
            count >= 1_000_000L -> String.format(Locale.US, "%.1fM subscribers", count / 1_000_000.0)
            count >= 1_000L -> String.format(Locale.US, "%.1fK subscribers", count / 1_000.0)
            else -> "$count subscribers"
        }
    }
}

internal fun formatPodcastDuration(
    durationMs: Long,
    context: Context? = null,
): String {
    if (durationMs <= 0L) return ""
    val totalSeconds = (durationMs / 1_000L).coerceAtLeast(1L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (context != null) {
        when {
            hours > 0L && minutes > 0L -> context.getString(R.string.bm_podcast_duration_hm, hours, minutes)
            hours > 0L -> context.getString(R.string.bm_podcast_duration_h, hours)
            minutes > 0L -> context.getString(R.string.bm_podcast_duration_m, minutes)
            else -> context.getString(R.string.bm_podcast_duration_s, seconds)
        }
    } else {
        when {
            hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
            hours > 0L -> "${hours}h"
            minutes > 0L -> "$minutes min"
            else -> "${seconds}s"
        }
    }
}

internal fun formatEpisodePublishDate(
    epochMs: Long?,
    nowEpochMs: Long = System.currentTimeMillis(),
    context: Context? = null,
): String {
    if (epochMs == null || epochMs <= 0L) return ""
    val targetCal = Calendar.getInstance().apply { timeInMillis = epochMs }
    val nowCal = Calendar.getInstance().apply { timeInMillis = nowEpochMs }
    val sameYear = targetCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR)
    val pattern = if (context != null) {
        context.getString(
            if (sameYear) R.string.bm_podcast_date_same_year else R.string.bm_podcast_date_other_year,
        )
    } else {
        if (sameYear) "MMM d" else "MMM d, yyyy"
    }
    val locale = context?.resources?.configuration?.locales?.get(0) ?: Locale.US
    return SimpleDateFormat(pattern, locale).format(Date(epochMs))
}

internal fun formatEpisodeMetaLine(
    episode: Song,
    includePodcastTitle: Boolean = false,
    nowEpochMs: Long = System.currentTimeMillis(),
    context: Context? = null,
): String {
    val meta = episode.podcastEpisodeMeta
    val parts = buildList {
        if (includePodcastTitle) {
            val showTitle = meta?.podcastTitle?.takeIf { it.isNotBlank() }
                ?: episode.albumTitle?.takeIf { it.isNotBlank() }
                ?: episode.displayArtist.takeIf { it.isNotBlank() }
            showTitle?.let { add(it) }
        }
        formatEpisodePublishDate(meta?.publishedAtEpochMs, nowEpochMs, context = context)
            .takeIf { it.isNotEmpty() }
            ?.let { add(it) }
        formatPodcastDuration(episode.durationMs, context = context)
            .takeIf { it.isNotEmpty() }
            ?.let { add(it) }
    }
    return parts.joinToString(" · ").ifEmpty {
        episode.displayArtist.ifBlank {
            context?.getString(R.string.bm_podcast_episode_fallback) ?: "Podcast Episode"
        }
    }
}

/**
 * Pure policy determining whether a podcast episode checkpoint should be marked completed
 * (`>= 95%` played or `<= 10s` remaining once duration is known and > 0).
 */
internal fun shouldMarkEpisodeCompleted(
    positionMs: Long,
    durationMs: Long,
): Boolean {
    if (durationMs <= 0L || positionMs <= 0L) return false
    val clampedPos = positionMs.coerceAtMost(durationMs)
    val remainingMs = (durationMs - clampedPos).coerceAtLeast(0L)
    val ratio = clampedPos.toFloat() / durationMs.toFloat()
    return ratio >= PODCAST_RESUME_COMPLETION_RATIO ||
        (durationMs > PODCAST_RESUME_COMPLETION_REMAINING_MS * 2 && remainingMs <= PODCAST_RESUME_COMPLETION_REMAINING_MS)
}

/**
 * Resolves the initial playback seek offset (in ms) for [episode] from [resumeMap].
 * Returns `0L` when there is no saved progress, when the episode was already completed, or when
 * saved progress is `<= 5s`.
 */
internal fun resolveEpisodeResumePositionMs(
    episode: Song,
    resumeMap: Map<String, EpisodeResumeProgress>,
): Long = resolveEpisodeResumePositionMs(
    episode = episode,
    progress = findEpisodeResumeProgress(episode, resumeMap),
)

internal fun resolveEpisodeResumePositionMs(
    episode: Song,
    progress: EpisodeResumeProgress?,
): Long {
    if (progress == null || progress.completed || progress.positionMs <= PODCAST_RESUME_MIN_SAVE_MS) return 0L
    val durationMs = maxOf(episode.durationMs, progress.durationMs)
    if (durationMs > 0L && shouldMarkEpisodeCompleted(progress.positionMs, durationMs)) return 0L
    return if (durationMs > 0L) {
        progress.positionMs.coerceIn(0L, (durationMs - 1_000L).coerceAtLeast(0L))
    } else {
        progress.positionMs
    }
}

internal fun findEpisodeResumeProgress(
    episode: Song,
    resumeMap: Map<String, EpisodeResumeProgress>,
): EpisodeResumeProgress? {
    if (resumeMap.isEmpty()) return null
    resumeMap[episode.id]?.let { return it }
    val rawEpId = episode.podcastEpisodeMeta?.episodeId?.takeIf { it.isNotBlank() }
    if (rawEpId != null) {
        resumeMap[rawEpId]?.let { return it }
    }
    return null
}

/**
 * Computes fractional progress `(0f..1f)` for an in-progress podcast episode row, or `null` when
 * not started or already completed.
 */
internal fun computeEpisodeResumeFraction(
    episode: Song,
    progress: EpisodeResumeProgress?,
): Float? {
    if (progress == null || progress.completed || progress.positionMs <= PODCAST_RESUME_MIN_SAVE_MS) {
        return null
    }
    val durationMs = maxOf(episode.durationMs, progress.durationMs)
    if (durationMs <= 0L) return null
    return (progress.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0.02f, 0.99f)
}

internal fun formatEpisodeRemainingLabel(
    episode: Song,
    progress: EpisodeResumeProgress?,
    context: Context? = null,
): String? {
    if (progress == null) return null
    if (progress.completed) return context?.getString(R.string.bm_podcast_completed) ?: "Played"
    if (progress.positionMs <= PODCAST_RESUME_MIN_SAVE_MS) return null
    val durationMs = maxOf(episode.durationMs, progress.durationMs)
    if (durationMs <= 0L) return null
    val remainingMs = (durationMs - progress.positionMs).coerceAtLeast(0L)
    val formatted = formatPodcastDuration(remainingMs, context = context)
    return if (formatted.isNotEmpty()) {
        context?.getString(R.string.bm_podcast_remaining, formatted) ?: "$formatted left"
    } else {
        null
    }
}

internal fun buildEpisodeResumeProgress(
    song: Song,
    positionMs: Long,
    durationMs: Long,
    nowMs: Long,
): EpisodeResumeProgress? {
    val meta = song.podcastEpisodeMeta ?: return null
    val effectiveDuration = maxOf(durationMs, song.durationMs).coerceAtLeast(0L)
    val safePos = if (effectiveDuration > 0L) {
        positionMs.coerceIn(0L, effectiveDuration)
    } else {
        positionMs.coerceAtLeast(0L)
    }
    val completed = shouldMarkEpisodeCompleted(safePos, effectiveDuration)
    if (!completed && safePos <= PODCAST_RESUME_MIN_SAVE_MS) return null
    return EpisodeResumeProgress(
        episodeId = song.id,
        podcastId = meta.podcastId,
        positionMs = if (completed && effectiveDuration > 0L) effectiveDuration else safePos,
        durationMs = effectiveDuration,
        updatedAtMs = nowMs,
        completed = completed,
    )
}
