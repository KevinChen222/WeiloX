package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.Song
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * Originating playback surface attached to a scrobble event for annual reports and listening attribution.
 */
@Serializable
enum class ScrobbleSourceType(val wireKey: String) {
    ALBUM("album"),
    PLAYLIST("playlist"),
    ARTIST("artist"),
    GENRE("genre"),
    LIKED_SONGS("liked_songs"),
    LIBRARY_SONGS("library_songs"),
    SEARCH("search"),
    RADIO("radio"),
    OFFLINE_DOWNLOADS("offline_downloads"),
    DAILY_RECOMMENDATIONS("daily_recommendations"),
    PODCAST("podcast"),
    ;

    companion object {
        fun fromWireKey(raw: String?): ScrobbleSourceType? {
            val clean = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.wireKey == clean || it.name.equals(clean, ignoreCase = true) }
        }

        fun fromQueueSourceType(type: QueueSourceType): ScrobbleSourceType = when (type) {
            QueueSourceType.ALBUM -> ALBUM
            QueueSourceType.PLAYLIST -> PLAYLIST
            QueueSourceType.ARTIST -> ARTIST
            QueueSourceType.GENRE -> GENRE
            QueueSourceType.LIKED_SONGS -> LIKED_SONGS
            QueueSourceType.LIBRARY_SONGS -> LIBRARY_SONGS
            QueueSourceType.SEARCH -> SEARCH
            QueueSourceType.RADIO -> RADIO
            QueueSourceType.OFFLINE_DOWNLOADS -> OFFLINE_DOWNLOADS
            QueueSourceType.DAILY_RECOMMENDATIONS -> DAILY_RECOMMENDATIONS
            QueueSourceType.PODCAST -> PODCAST
        }
    }
}

/**
 * Container attribution describing where a scrobbled play originated.
 */
@Serializable
data class ScrobbleSourceContext(
    val type: ScrobbleSourceType,
    val sourceId: String? = null,
    val title: String? = null,
)

/**
 * Reason why a playback round terminated when settling a track-end or progress scrobble.
 */
@Serializable
enum class ScrobbleEndReason(val wireKey: String) {
    COMPLETED("completed"),
    SKIPPED("skipped"),
    STOPPED("stopped"),
    REPLACED("replaced"),
    ERROR("error"),
    ;

    companion object {
        fun fromWireKey(raw: String?): ScrobbleEndReason? {
            val clean = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.wireKey == clean || it.name.equals(clean, ignoreCase = true) }
        }
    }
}

/**
 * Lifecycle stage represented by a scrobble payload item.
 */
@Serializable
enum class ScrobbleEventType(val wireKey: String) {
    NOW_PLAYING("now_playing"),
    THRESHOLD("threshold"),
    ENDED("ended"),
    PROGRESS("progress"),
    ;

    companion object {
        fun fromWireKey(raw: String?): ScrobbleEventType? {
            val clean = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.wireKey == clean || it.name.equals(clean, ignoreCase = true) }
        }
    }
}

/**
 * Media kind reported on a scrobble payload item.
 */
@Serializable
enum class ScrobbleMediaType(val wireKey: String) {
    SONG("song"),
    PODCAST_EPISODE("podcast_episode"),
    ;

    companion object {
        fun fromWireKey(raw: String?): ScrobbleMediaType? {
            val clean = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.wireKey == clean || it.name.equals(clean, ignoreCase = true) }
        }
    }
}

/**
 * Selects when a plugin receives qualified play submissions.
 */
@Serializable
enum class ScrobbleSubmissionTiming(val wireKey: String) {
    /** Legacy Subsonic/Navidrome behavior: submit once listen duration crosses the threshold. */
    THRESHOLD("threshold"),

    /** Settle final listened duration, end position, and end reason when the track ends. */
    TRACK_END("track_end"),
    ;

    companion object {
        fun fromWireKey(raw: String?): ScrobbleSubmissionTiming? {
            val clean = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.wireKey == clean || it.name.equals(clean, ignoreCase = true) }
        }
    }
}

/**
 * Optional declarative scrobble policy declared in `plugin.json` or `module.exports.scrobblePolicy`.
 *
 * When omitted, [DEFAULT] preserves 100% legacy Subsonic/Navidrome scrobble behavior.
 */
@Serializable
data class PluginScrobblePolicy(
    val supportsNowPlaying: Boolean = DEFAULT_SUPPORTS_NOW_PLAYING,
    val submissionTiming: ScrobbleSubmissionTiming = DEFAULT_SUBMISSION_TIMING,
    val maxBatchSize: Int = DEFAULT_MAX_BATCH_SIZE,
    val minListenSeconds: Int = DEFAULT_MIN_LISTEN_SECONDS,
    val minListenRatio: Double = DEFAULT_MIN_LISTEN_RATIO,
    val supportsPodcastProgress: Boolean = DEFAULT_SUPPORTS_PODCAST_PROGRESS,
    val podcastProgressIntervalSec: Int = DEFAULT_PODCAST_PROGRESS_INTERVAL_SEC,
    val requiresAuth: Boolean = DEFAULT_REQUIRES_AUTH,
) {
    val effectiveMaxBatchSize: Int
        get() = maxBatchSize.coerceIn(MIN_BATCH_SIZE, MAX_BATCH_SIZE)

    val effectiveMinListenSeconds: Int
        get() = minListenSeconds.coerceIn(MIN_LISTEN_SECONDS, MAX_LISTEN_SECONDS)

    val effectiveMinListenRatio: Double
        get() = if (minListenRatio.isFinite()) {
            minListenRatio.coerceIn(MIN_LISTEN_RATIO, MAX_LISTEN_RATIO)
        } else {
            DEFAULT_MIN_LISTEN_RATIO
        }

    val effectivePodcastProgressIntervalSec: Int
        get() = podcastProgressIntervalSec.coerceIn(
            MIN_PODCAST_PROGRESS_INTERVAL_SEC,
            MAX_PODCAST_PROGRESS_INTERVAL_SEC,
        )

    fun normalized(): PluginScrobblePolicy = copy(
        maxBatchSize = effectiveMaxBatchSize,
        minListenSeconds = effectiveMinListenSeconds,
        minListenRatio = effectiveMinListenRatio,
        podcastProgressIntervalSec = effectivePodcastProgressIntervalSec,
    )

    val isCustom: Boolean
        get() = normalized() != DEFAULT

    companion object {
        const val DEFAULT_SUPPORTS_NOW_PLAYING: Boolean = true
        val DEFAULT_SUBMISSION_TIMING: ScrobbleSubmissionTiming = ScrobbleSubmissionTiming.THRESHOLD
        const val MIN_BATCH_SIZE: Int = 1
        const val DEFAULT_MAX_BATCH_SIZE: Int = 50
        const val MAX_BATCH_SIZE: Int = 50

        const val MIN_LISTEN_SECONDS: Int = 5
        const val DEFAULT_MIN_LISTEN_SECONDS: Int = 30
        const val MAX_LISTEN_SECONDS: Int = 240

        const val MIN_LISTEN_RATIO: Double = 0.0
        const val DEFAULT_MIN_LISTEN_RATIO: Double = 0.5
        const val MAX_LISTEN_RATIO: Double = 1.0

        const val DEFAULT_SUPPORTS_PODCAST_PROGRESS: Boolean = false
        const val MIN_PODCAST_PROGRESS_INTERVAL_SEC: Int = 15
        const val DEFAULT_PODCAST_PROGRESS_INTERVAL_SEC: Int = 60
        const val MAX_PODCAST_PROGRESS_INTERVAL_SEC: Int = 600

        const val DEFAULT_REQUIRES_AUTH: Boolean = true

        val DEFAULT: PluginScrobblePolicy = PluginScrobblePolicy()

        fun createClamped(
            supportsNowPlaying: Boolean? = null,
            submissionTiming: ScrobbleSubmissionTiming? = null,
            maxBatchSize: Int? = null,
            minListenSeconds: Int? = null,
            minListenRatio: Double? = null,
            supportsPodcastProgress: Boolean? = null,
            podcastProgressIntervalSec: Int? = null,
            requiresAuth: Boolean? = null,
        ): PluginScrobblePolicy = PluginScrobblePolicy(
            supportsNowPlaying = supportsNowPlaying ?: DEFAULT_SUPPORTS_NOW_PLAYING,
            submissionTiming = submissionTiming ?: DEFAULT_SUBMISSION_TIMING,
            maxBatchSize = (maxBatchSize ?: DEFAULT_MAX_BATCH_SIZE).coerceIn(MIN_BATCH_SIZE, MAX_BATCH_SIZE),
            minListenSeconds = (minListenSeconds ?: DEFAULT_MIN_LISTEN_SECONDS).coerceIn(
                MIN_LISTEN_SECONDS,
                MAX_LISTEN_SECONDS,
            ),
            minListenRatio = (minListenRatio ?: DEFAULT_MIN_LISTEN_RATIO)
                .takeIf { it.isFinite() }
                ?.coerceIn(MIN_LISTEN_RATIO, MAX_LISTEN_RATIO)
                ?: DEFAULT_MIN_LISTEN_RATIO,
            supportsPodcastProgress = supportsPodcastProgress ?: DEFAULT_SUPPORTS_PODCAST_PROGRESS,
            podcastProgressIntervalSec = (podcastProgressIntervalSec ?: DEFAULT_PODCAST_PROGRESS_INTERVAL_SEC)
                .coerceIn(MIN_PODCAST_PROGRESS_INTERVAL_SEC, MAX_PODCAST_PROGRESS_INTERVAL_SEC),
            requiresAuth = requiresAuth ?: DEFAULT_REQUIRES_AUTH,
        )

        /**
         * Validates raw declared `scrobblePolicy` values and returns human-readable errors for
         * any out-of-range or unsupported declaration.
         */
        fun validateRaw(
            submissionTimingRaw: String? = null,
            maxBatchSize: Int? = null,
            minListenSeconds: Int? = null,
            minListenRatio: Double? = null,
            podcastProgressIntervalSec: Int? = null,
        ): List<String> = buildList {
            if (submissionTimingRaw != null && ScrobbleSubmissionTiming.fromWireKey(submissionTimingRaw) == null) {
                add(
                    "Invalid scrobblePolicy.submissionTiming '$submissionTimingRaw' " +
                        "(expected 'threshold' or 'track_end')",
                )
            }
            if (maxBatchSize != null && maxBatchSize !in MIN_BATCH_SIZE..MAX_BATCH_SIZE) {
                add("Invalid scrobblePolicy.maxBatchSize=$maxBatchSize (must be in $MIN_BATCH_SIZE..$MAX_BATCH_SIZE)")
            }
            if (minListenSeconds != null && minListenSeconds !in MIN_LISTEN_SECONDS..MAX_LISTEN_SECONDS) {
                add(
                    "Invalid scrobblePolicy.minListenSeconds=$minListenSeconds " +
                        "(must be in $MIN_LISTEN_SECONDS..$MAX_LISTEN_SECONDS)",
                )
            }
            if (minListenRatio != null && (!minListenRatio.isFinite() || minListenRatio !in MIN_LISTEN_RATIO..MAX_LISTEN_RATIO)) {
                add(
                    "Invalid scrobblePolicy.minListenRatio=$minListenRatio " +
                        "(must be in $MIN_LISTEN_RATIO..$MAX_LISTEN_RATIO)",
                )
            }
            if (podcastProgressIntervalSec != null &&
                podcastProgressIntervalSec !in MIN_PODCAST_PROGRESS_INTERVAL_SEC..MAX_PODCAST_PROGRESS_INTERVAL_SEC
            ) {
                add(
                    "Invalid scrobblePolicy.podcastProgressIntervalSec=$podcastProgressIntervalSec " +
                        "(must be in $MIN_PODCAST_PROGRESS_INTERVAL_SEC..$MAX_PODCAST_PROGRESS_INTERVAL_SEC)",
                )
            }
        }
    }
}

/**
 * Single play/submission/progress entry sent to a source's `scrobble` hook.
 */
data class PluginScrobbleItem(
    val song: Song,
    val playedAtEpochMs: Long? = null,
    val startedAtEpochMs: Long? = null,
    val endedAtEpochMs: Long? = null,
    val playedDurationMs: Long? = null,
    val durationMs: Long? = null,
    val startPositionMs: Long? = null,
    val endPositionMs: Long? = null,
    val playbackSpeed: Float? = null,
    val endReason: ScrobbleEndReason? = null,
    val eventType: ScrobbleEventType? = null,
    val mediaType: ScrobbleMediaType? = null,
    val sourceContext: ScrobbleSourceContext? = null,
    val isOfflinePlayback: Boolean? = null,
)

/**
 * Scrobble / now-playing / podcast-progress batch request forwarded to [MusicScrobbleSource.scrobble].
 */
data class PluginScrobbleRequest(
    val items: List<PluginScrobbleItem>,
    val submission: Boolean = true,
) {
    init {
        require(items.isNotEmpty()) { "PluginScrobbleRequest items must not be empty" }
    }
}
