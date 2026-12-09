package com.amplayer.navidrome.core.recommendations

import com.amplayer.navidrome.core.model.DailyRecommendationRollover
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** Candidate assembly mode for [OfflineRecommendationEvaluator]. */
enum class OfflineCandidateMode {
    /** Reproduces production `DailyRecommendationStore.readInput()` bounded candidate assembly. */
    PRODUCTION_SAMPLED,

    /** Evaluates `DailyRecommendationRanker` across every song in the snapshot for comparison. */
    FULL_CATALOG,

    /**
     * Production sampling plus index-friendly targeted recall: songs of the listener's top seed
     * artists and top seed genres, read as several short id-ordered windows at day-seeded offsets.
     */
    TARGETED_RECALL,
}

data class OfflineEvaluationOptions(
    val mode: OfflineCandidateMode = OfflineCandidateMode.PRODUCTION_SAMPLED,
    val dayOverride: Long? = null,
    val manualOrdinal: Int = 0,
    val algorithmVersion: Int = 3,
    val weights: DailyRecommendationWeights = DailyRecommendationWeights(),
    /** Replaces the snapshot export time, e.g. when replaying later days. */
    val nowMsOverride: Long? = null,
    /** Replaces the snapshot's 45-day exposure history (songId to days ago). */
    val exposureOverride: Map<String, Int>? = null,
    /** Replaces the snapshot's production sampling cursor. */
    val cursorOverride: String? = null,
)

data class OfflineDatasetStats(
    val totalSongs: Int,
    val candidateSongs: Int,
    val signalSongs: Int,
    val totalAlbums: Int,
    val starredSongs: Int,
    val starredArtists: Int,
    val userPlaylistSongs: Int,
    val totalListenEvents: Int,
    val outcomeCounts: Map<ListenOutcome, Int>,
    val acceptedPositiveEvents: Int,
    val coldStart: Boolean,
    val legacyHistoryUsed: Int,
    val recentExposureCount: Int,
)

data class OfflineDiversityMetrics(
    val rankedCount: Int,
    val laneCounts: Map<String, Int>,
    val reasonCounts: Map<String, Int>,
    val uniqueArtists: Int,
    val maxSongsPerArtist: Int,
    val adjacentSameArtistCount: Int,
    val uniqueAlbums: Int,
    val maxSongsPerAlbum: Int,
    val uniqueGenres: Int,
    val maxSongsPerGenre: Int,
    val starredCount: Int,
    val unplayedCount: Int,
    val recentExposureOverlapCount: Int,
    val dislikedHitCount: Int,
    val unlabeledCount: Int = 0,
    val classicalCount: Int = 0,
    val soundtrackCount: Int = 0,
    val versionVariantCount: Int = 0,
)

data class OfflineEvaluationReport(
    val snapshot: RecommendationDebugSnapshot,
    val mode: OfflineCandidateMode,
    val evaluatedDay: Long,
    val evaluatedZone: ZoneId,
    val manualOrdinal: Int,
    val stats: OfflineDatasetStats,
    val ranking: DailyRankingResult,
    val diversity: OfflineDiversityMetrics,
    val artistNameByKey: Map<String, String>,
    /** Production cursor value after this day's sampling (last sampled id). */
    val nextCursor: String? = null,
)

/** Day-independent snapshot preparation shared across repeated evaluations of one snapshot. */
class PreparedSnapshot internal constructor(
    val snapshot: RecommendationDebugSnapshot,
    internal val serverId: ServerId,
    internal val isLocal: Boolean,
    internal val zoneId: ZoneId,
    internal val allSongsSorted: List<Song>,
    internal val songById: Map<String, Song>,
    internal val albumSignalById: Map<String, AlbumSignal>,
    internal val artistNameByKey: Map<String, String>,
) {
    internal val starredPool: List<Song> by lazy {
        allSongsSorted.filter { it.isStarred }
            .sortedWith(compareByDescending<Song> { it.starredAtEpochMs ?: 0L }.thenByDescending { it.id })
    }
    internal val frequentPool: List<Song> by lazy {
        allSongsSorted.filter { it.playCount > 0L }
            .sortedWith(compareByDescending<Song> { it.playCount }.thenByDescending { it.id })
    }
    internal val newestPool: List<Song> by lazy {
        allSongsSorted.filter { it.createdAtEpochMs != null }
            .sortedWith(compareByDescending<Song> { it.createdAtEpochMs ?: Long.MIN_VALUE }.thenByDescending { it.id })
    }

    /** Catalog share per ranker genre key (`genre:` + NFKC case-folded name). */
    internal val genreCatalogShare: Map<String, Double> by lazy {
        val counts = HashMap<String, Int>()
        for (song in allSongsSorted) {
            song.genres.filter(String::isNotBlank).distinct().forEach { counts[it] = (counts[it] ?: 0) + 1 }
        }
        TargetedRecallPlanner.genreCatalogShare(counts, allSongsSorted.size)
    }

    /** Song ids per artist id, ascending by id. */
    internal val songIdsByArtist: Map<String, List<String>> by lazy {
        val result = HashMap<String, MutableList<String>>()
        for (song in allSongsSorted) {
            val ids = song.artists.map { it.id }.ifEmpty { listOfNotNull(song.artistId) }
            ids.distinct().forEach { result.getOrPut(it) { mutableListOf() } += song.id }
        }
        result
    }

    /** Song ids per raw genre name, ascending by id. */
    internal val songIdsByGenre: Map<String, List<String>> by lazy {
        val result = HashMap<String, MutableList<String>>()
        for (song in allSongsSorted) {
            song.genres.filter(String::isNotBlank).distinct()
                .forEach { result.getOrPut(it) { mutableListOf() } += song.id }
        }
        result
    }
}

/**
 * Pure-JVM offline evaluator that loads a [RecommendationDebugSnapshot], assembles a [RankInput]
 * using either exact production `DailyRecommendationStore.readInput()` semantics or full-catalog
 * mode, runs production [DailyRecommendationRanker.rankWithAffinity], and renders a readable
 * structured report.
 */
object OfflineRecommendationEvaluator {
    private const val SAMPLE_SIZE = 256
    private const val SIGNAL_SIZE = 64
    private const val MAX_EVENTS = 4096
    private const val MAX_EXPOSED_IDS = 2048
    private const val MAX_STARRED_SIGNALS = 512
    private const val MAX_PLAYLIST_SIGNALS = 512
    private const val MAX_LEGACY_HISTORY = 256
    private const val COLD_START_EVENT_THRESHOLD = 10
    private const val MAX_POSITIVE_EVENTS_PER_SONG_DAY = 3
    private const val EXPOSURE_DAYS = 45
    private const val DAY_MS = 24L * 60L * 60L * 1_000L
    private const val EVENT_RETENTION_MS = 90L * DAY_MS
    private const val LEGACY_HISTORY_RETENTION_MS = 180L * DAY_MS
    private const val FNV_OFFSET = -3750763034362895579L
    private const val FNV_PRIME = 1_099_511_628_211L


    private val PLAYBACK_POSITIVE_OUTCOMES = setOf(
        ListenOutcome.QUALIFIED,
        ListenOutcome.COMPLETED,
        ListenOutcome.REPLAY,
    )

    private val POSITIVE_OUTCOMES = setOf(
        ListenOutcome.QUALIFIED,
        ListenOutcome.COMPLETED,
        ListenOutcome.REPLAY,
        ListenOutcome.PLAY_NEXT,
        ListenOutcome.ADD_TO_PLAYLIST,
    )

    fun evaluate(
        snapshot: RecommendationDebugSnapshot,
        options: OfflineEvaluationOptions = OfflineEvaluationOptions(),
    ): OfflineEvaluationReport = evaluate(prepare(snapshot), options)

    fun prepare(snapshot: RecommendationDebugSnapshot): PreparedSnapshot {
        val isLocal = snapshot.serverKind.equals("LOCAL_FOLDER", ignoreCase = true) ||
            snapshot.folderKey == "local"
        val serverId = if (isLocal) ServerId("local:snapshot") else ServerId("snapshot:${snapshot.serverName.ifBlank { "server" }}")
        val zoneId = runCatching { ZoneId.of(snapshot.zoneId) }.getOrDefault(ZoneOffset.UTC)
        val allSongsSorted = snapshot.songs
            .asSequence()
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
            .sortedBy { it.id }
            .map { it.toDomain(serverId) }
            .toList()
        return PreparedSnapshot(
            snapshot = snapshot,
            serverId = serverId,
            isLocal = isLocal,
            zoneId = zoneId,
            allSongsSorted = allSongsSorted,
            songById = allSongsSorted.associateBy { it.id },
            albumSignalById = snapshot.albums.associate { alb ->
                alb.id to AlbumSignal(isStarred = alb.isStarred, playCount = alb.playCount, year = alb.year)
            },
            artistNameByKey = buildArtistNameLookup(allSongsSorted),
        )
    }

    fun evaluate(
        prepared: PreparedSnapshot,
        options: OfflineEvaluationOptions = OfflineEvaluationOptions(),
    ): OfflineEvaluationReport {
        val snapshot = prepared.snapshot
        val isLocal = prepared.isLocal
        val serverId = prepared.serverId
        val zoneId = prepared.zoneId
        val nowMs = (options.nowMsOverride ?: snapshot.exportedAtEpochMs).coerceAtLeast(0L)
        val evaluatedDay = options.dayOverride
            ?: DailyRecommendationRollover.epochDay(nowMs, zoneId)

        val allSongsSorted = prepared.allSongsSorted
        val songById = prepared.songById

        val cutoff = nowMs - EVENT_RETENTION_MS
        val parsedEvents = snapshot.listenEvents
            .asSequence()
            .filter { it.songId in songById && it.occurredAtMs >= 0L && it.heardMs >= 0L }
            .mapNotNull { ev ->
                val outcome = parseOutcome(ev.outcome) ?: return@mapNotNull null
                ParsedEvent(
                    eventId = ev.eventId,
                    songId = ev.songId,
                    occurredAtMs = ev.occurredAtMs,
                    heardMs = ev.heardMs,
                    outcome = outcome,
                )
            }
            .toList()

        val nonDislikeEvents = parsedEvents
            .asSequence()
            .filter { it.outcome != ListenOutcome.DISLIKE && it.occurredAtMs in cutoff..nowMs }
            .sortedWith(compareByDescending<ParsedEvent> { it.occurredAtMs }.thenByDescending { it.eventId })
            .take(MAX_EVENTS)
            .toList()
        val dislikeEvents = parsedEvents
            .asSequence()
            .filter { it.outcome == ListenOutcome.DISLIKE && it.occurredAtMs <= nowMs }
            .sortedWith(compareByDescending<ParsedEvent> { it.occurredAtMs }.thenByDescending { it.eventId })
            .toList()

        val positiveEventCount = countAcceptedPositiveEvents(nonDislikeEvents, nowMs, zoneId)
        val coldStart = positiveEventCount < COLD_START_EVENT_THRESHOLD

        val legacyCutoff = nowMs - LEGACY_HISTORY_RETENTION_MS
        val legacyHistory: Map<String, Long> = if (coldStart) {
            snapshot.legacyHistory.entries
                .asSequence()
                .filter { (songId, ts) -> songId in songById && ts in legacyCutoff..nowMs }
                .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
                .take(MAX_LEGACY_HISTORY)
                .associate { it.key to it.value }
        } else {
            emptyMap()
        }

        val recentExposureDaysAgo: Map<String, Int> = (options.exposureOverride ?: snapshot.recentExposureDaysAgo).entries
            .asSequence()
            .filter { (songId, daysAgo) -> songId in songById && daysAgo in 1..EXPOSURE_DAYS }
            .sortedWith(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(MAX_EXPOSED_IDS)
            .associate { it.key to it.value }

        val userPlaylistIds = snapshot.userPlaylistSongIds
            .asSequence()
            .filter { it in songById }
            .distinct()
            .take(MAX_PLAYLIST_SIGNALS)
            .toList()

        val production = when (options.mode) {
            OfflineCandidateMode.FULL_CATALOG -> null
            OfflineCandidateMode.PRODUCTION_SAMPLED,
            OfflineCandidateMode.TARGETED_RECALL,
            -> assembleProductionCandidates(
                prepared = prepared,
                folderKey = snapshot.folderKey,
                day = evaluatedDay,
                cursor = options.cursorOverride ?: snapshot.samplingCursor.orEmpty(),
                nonDislikeEvents = nonDislikeEvents,
                dislikeEvents = dislikeEvents,
                legacyHistory = legacyHistory,
                userPlaylistIds = userPlaylistIds,
                targeted = options.mode == OfflineCandidateMode.TARGETED_RECALL,
            )
        }
        val candidateSongs = production?.candidates ?: allSongsSorted
        val signalSongs = production?.signalSongs ?: emptyList()

        val albumSignalById = prepared.albumSignalById
        val usedAlbumIds = (candidateSongs.asSequence() + signalSongs.asSequence())
            .mapNotNull { it.albumId?.takeIf(String::isNotBlank) }
            .toSet()
        val scopedAlbumSignals = albumSignalById.filterKeys { it in usedAlbumIds }

        val songServerSignals = buildMap {
            for (song in candidateSongs) {
                if (song.playedAtEpochMs != null || song.userRating != null) {
                    put(song.id, SongServerSignal(song.playedAtEpochMs, song.userRating))
                }
            }
            for (song in signalSongs) {
                if (song.playedAtEpochMs != null || song.userRating != null) {
                    putIfAbsent(song.id, SongServerSignal(song.playedAtEpochMs, song.userRating))
                }
            }
        }

        val listenSignals = (nonDislikeEvents + dislikeEvents).map { ev ->
            ListenSignal(
                songId = ev.songId,
                occurredAtMs = ev.occurredAtMs,
                heardMs = ev.heardMs,
                earlySkip = ev.outcome == ListenOutcome.EARLY_SKIP,
                outcome = ev.outcome,
            )
        }

        val rankInput = RankInput(
            serverId = serverId,
            folderKey = snapshot.folderKey.ifBlank { "all" },
            day = evaluatedDay,
            nowMs = nowMs,
            manualOrdinal = options.manualOrdinal,
            songs = candidateSongs,
            events = listenSignals,
            exposedIds = recentExposureDaysAgo.keys,
            recentExposureDaysAgo = recentExposureDaysAgo,
            recentExposedSongs = recentExposureDaysAgo.keys.mapNotNull(songById::get),
            genreCatalogShare = prepared.genreCatalogShare,
            algorithmVersion = options.algorithmVersion,
            zoneId = zoneId,
            albumSignals = scopedAlbumSignals,
            starredArtistIds = snapshot.starredArtistIds.filter(String::isNotBlank).toSet(),
            userPlaylistSongIds = userPlaylistIds.toSet(),
            legacyHistoryTimestamps = legacyHistory,
            signalSongs = signalSongs,
            songSignals = songServerSignals,
            weights = options.weights,
        )

        val ranking = DailyRecommendationRanker.rankWithAffinity(rankInput)

        val outcomeCounts = (nonDislikeEvents + dislikeEvents).groupingBy { it.outcome }.eachCount()
        val dislikedIds = dislikeEvents.mapTo(HashSet(dislikeEvents.size)) { it.songId }
        val stats = OfflineDatasetStats(
            totalSongs = allSongsSorted.size,
            candidateSongs = candidateSongs.size,
            signalSongs = signalSongs.size,
            totalAlbums = snapshot.albums.size,
            starredSongs = allSongsSorted.count { it.isStarred },
            starredArtists = snapshot.starredArtistIds.distinct().size,
            userPlaylistSongs = userPlaylistIds.size,
            totalListenEvents = nonDislikeEvents.size + dislikeEvents.size,
            outcomeCounts = outcomeCounts,
            acceptedPositiveEvents = positiveEventCount,
            coldStart = coldStart,
            legacyHistoryUsed = legacyHistory.size,
            recentExposureCount = recentExposureDaysAgo.size,
        )

        val diversity = computeDiversityMetrics(
            items = ranking.items,
            recentExposureDaysAgo = recentExposureDaysAgo,
            dislikedSongIds = dislikedIds,
            albumSignals = albumSignalById,
        )

        return OfflineEvaluationReport(
            snapshot = snapshot,
            mode = options.mode,
            evaluatedDay = evaluatedDay,
            evaluatedZone = zoneId,
            manualOrdinal = options.manualOrdinal,
            stats = stats,
            ranking = ranking,
            diversity = diversity,
            artistNameByKey = prepared.artistNameByKey,
            nextCursor = production?.nextCursor,
        )
    }

    fun formatReport(report: OfflineEvaluationReport): String = buildString {
        val snap = report.snapshot
        val dateStr = LocalDate.ofEpochDay(report.evaluatedDay).toString()
        appendLine("========================================================================")
        appendLine(" WeiloX Offline Daily Recommendation Evaluation Report")
        appendLine("========================================================================")
        appendLine("Server         : ${snap.serverName} (${snap.serverKind}) | folderKey=${snap.folderKey}")
        appendLine("Mode           : ${report.mode.name} | day=$dateStr (epochDay=${report.evaluatedDay}) | ordinal=${report.manualOrdinal} | tz=${report.evaluatedZone.id}")
        appendLine("Exported At    : ${Instant.ofEpochMilli(snap.exportedAtEpochMs)} (cursor=${snap.samplingCursor ?: "<start>"})")
        appendLine()

        val s = report.stats
        appendLine("--- 1. Dataset & Signal Stats ---")
        appendLine("Catalog Songs  : ${s.totalSongs} (albums=${s.totalAlbums}, starredSongs=${s.starredSongs}, starredArtists=${s.starredArtists}, playlistSongs=${s.userPlaylistSongs})")
        appendLine("Ranker Pool    : candidates=${s.candidateSongs}, offPoolSignalSongs=${s.signalSongs}")
        val outcomeSummary = ListenOutcome.entries
            .mapNotNull { out -> s.outcomeCounts[out]?.let { "${out.name}=$it" } }
            .joinToString(", ")
            .ifEmpty { "none" }
        appendLine("Listen Events  : total=${s.totalListenEvents} [$outcomeSummary]")
        appendLine("Profile Mode   : ${if (s.coldStart) "COLD_START" else "WARM_START"} (acceptedPositiveEvents=${s.acceptedPositiveEvents}, legacyHistoryUsed=${s.legacyHistoryUsed}, recentExposed45d=${s.recentExposureCount})")
        appendLine()

        appendLine("--- 2. Computed User Affinity Profile ---")
        val topArtists = report.ranking.artistAffinity.entries.take(10)
        appendLine("Top Artists    : " + if (topArtists.isEmpty()) "(none)" else topArtists.joinToString(", ") { (key, w) ->
            val display = report.artistNameByKey[key]
            if (display != null && !key.endsWith(display, ignoreCase = true)) {
                "$display [$key]=${fmtScore(w)}"
            } else {
                "$key=${fmtScore(w)}"
            }
        })
        val topGenres = report.ranking.genreAffinity.entries.take(10)
        appendLine("Top Genres     : " + if (topGenres.isEmpty()) "(none)" else topGenres.joinToString(", ") { (k, w) ->
            "${k.removePrefix("genre:")}=${fmtScore(w)}"
        })
        val topDecades = report.ranking.decadeAffinity.entries.take(8)
        appendLine("Top Decades    : " + if (topDecades.isEmpty()) "(none)" else topDecades.joinToString(", ") { (d, w) ->
            "${d}s=${fmtScore(w)}"
        })
        val topComposers = report.ranking.composerAffinity.entries.take(8)
        appendLine("Top Composers  : " + if (topComposers.isEmpty()) "(none)" else topComposers.joinToString(", ") { (k, w) ->
            "$k=${fmtScore(w)}"
        })
        val topLabels = report.ranking.labelAffinity.entries.take(8)
        appendLine("Top Labels     : " + if (topLabels.isEmpty()) "(none)" else topLabels.joinToString(", ") { (k, w) ->
            "$k=${fmtScore(w)}"
        })
        val bpmPeaks = report.ranking.bpmPeaks
        appendLine("Style Aversion : " + report.ranking.styleAversion.entries.take(10).joinToString(", ") { (k, w) ->
            "${k.removePrefix("genre:")}=-${fmtScore(w)}"
        }.ifEmpty { "(none)" })
        appendLine("Artist Aversion: " + report.ranking.artistAversion.entries.take(10).joinToString(", ") { (k, w) ->
            "${report.artistNameByKey[k] ?: k}=-${fmtScore(w)}"
        }.ifEmpty { "(none)" })
        appendLine("BPM Peaks      : " + if (bpmPeaks.isEmpty()) "(none)" else bpmPeaks.joinToString(", ") { peak ->
            String.format(Locale.ROOT, "%.1f BPM (strength=%.3f)", peak.center, peak.strength)
        })
        appendLine()

        appendLine("--- 3. Ranked Slate (${report.ranking.items.size} tracks) ---")
        appendLine(
            String.format(
                Locale.ROOT,
                "%-4s | %-28s | %-20s | %-22s | %-4s | %-14s | %-8s | %-14s | %-5s | %-4s | %-4s",
                "Rank", "Title", "Artist", "Album", "Year", "Genre", "Lane", "Reason", "Plays", "Star", "Rate",
            ),
        )
        appendLine("-".repeat(156))
        report.ranking.items.forEachIndexed { index, item ->
            val song = item.song
            appendLine(
                String.format(
                    Locale.ROOT,
                    "#%02d  | %-28s | %-20s | %-22s | %-4s | %-14s | %-8s | %-14s | %5d | %-4s | %-4s",
                    index + 1,
                    truncate(song.title, 28),
                    truncate(song.displayArtist, 20),
                    truncate(song.albumTitle.orEmpty().ifEmpty { "-" }, 22),
                    song.year?.toString() ?: "-",
                    truncate(song.genres.firstOrNull().orEmpty().ifEmpty { "-" }, 14),
                    item.lane,
                    item.reasonCode,
                    song.playCount,
                    if (song.isStarred) "YES" else "-",
                    song.userRating?.let { "${it}*" } ?: "-",
                ),
            )
        }
        appendLine()

        val d = report.diversity
        appendLine("--- 4. Diversity & Safety Metrics ---")
        appendLine("Ranked Count   : ${d.rankedCount}")
        appendLine("Lanes          : ${d.laneCounts.entries.joinToString(", ") { "${it.key}=${it.value}" }.ifEmpty { "none" }}")
        appendLine("Reason Codes   : ${d.reasonCounts.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key}=${it.value}" }.ifEmpty { "none" }}")
        appendLine("Artists        : unique=${d.uniqueArtists}, maxPerArtist=${d.maxSongsPerArtist}, adjacentSameArtist=${d.adjacentSameArtistCount}")
        appendLine("Albums         : unique=${d.uniqueAlbums}, maxPerAlbum=${d.maxSongsPerAlbum}")
        appendLine("Genres         : unique=${d.uniqueGenres}, maxPerGenre=${d.maxSongsPerGenre}")
        appendLine("Mix Balance    : starred=${d.starredCount}, unplayed(playCount=0)=${d.unplayedCount}, recentExposure45dOverlap=${d.recentExposureOverlapCount}, dislikedHits=${d.dislikedHitCount}")
        appendLine("Content Types  : unlabeled(noGenre&noYear)=${d.unlabeledCount}, classical=${d.classicalCount}, soundtrack/anime/game=${d.soundtrackCount}, remix/live/inst/spoken=${d.versionVariantCount}")
        appendLine("========================================================================")
    }

    /**
     * Renders every raw user signal in [snapshot] (starred songs and artists, playlist songs,
     * listen events grouped by outcome, legacy history, exposures) with song metadata, plus the
     * dislike breakdown and catalog tag coverage used to judge ranking quality.
     */
    fun formatSignalProfile(snapshot: RecommendationDebugSnapshot): String = buildString {
        val songById = HashMap<String, SnapshotSong>(snapshot.songs.size * 2)
        snapshot.songs.forEach { songById.putIfAbsent(it.id, it) }
        val albumYear = snapshot.albums.associate { it.id to it.year }

        fun yearOf(song: SnapshotSong): Int? = song.year?.takeIf { it in 1900..2100 }
            ?: song.originalReleaseDate?.trim()?.take(4)?.toIntOrNull()?.takeIf { it in 1900..2100 }
            ?: song.albumId?.let(albumYear::get)?.takeIf { it in 1900..2100 }

        fun describe(song: SnapshotSong?, id: String): String {
            if (song == null) return "<missing $id>"
            val genre = song.genres.joinToString("/").ifEmpty { "-" }
            val minutes = song.durationMs / 60_000L
            val seconds = (song.durationMs / 1_000L) % 60L
            return String.format(
                Locale.ROOT,
                "%-30s | %-22s | %-24s | %-4s | %-18s | %2d:%02d | plays=%d",
                truncate(song.title, 30),
                truncate(song.displayArtist, 22),
                truncate(song.albumTitle.orEmpty().ifEmpty { "-" }, 24),
                yearOf(song)?.toString() ?: "-",
                truncate(genre, 18),
                minutes,
                seconds,
                song.playCount,
            )
        }

        fun <K> topCounts(keys: List<K>, limit: Int): String = keys
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<K, Int>> { it.value }.thenBy { it.key.toString() })
            .take(limit)
            .joinToString(", ") { "${it.key}=${it.value}" }
            .ifEmpty { "(none)" }

        fun genreLabel(song: SnapshotSong): String = song.genres.firstOrNull()?.trim()?.takeIf(String::isNotEmpty) ?: "(no genre)"
        fun decadeLabel(song: SnapshotSong): String = yearOf(song)?.let { "${it / 10 * 10}s" } ?: "(no year)"

        appendLine("========================================================================")
        appendLine(" Snapshot Signal Profile")
        appendLine("========================================================================")
        val total = snapshot.songs.size.coerceAtLeast(1)
        val noGenre = snapshot.songs.count { it.genres.none(String::isNotBlank) }
        val noYear = snapshot.songs.count { yearOf(it) == null }
        val bothMissing = snapshot.songs.count { it.genres.none(String::isNotBlank) && yearOf(it) == null }
        appendLine(
            String.format(
                Locale.ROOT,
                "Catalog        : songs=%d, noGenre=%d (%.1f%%), noYear=%d (%.1f%%), noGenre&noYear=%d (%.1f%%), withBpm=%d",
                snapshot.songs.size, noGenre, noGenre * 100.0 / total, noYear, noYear * 100.0 / total,
                bothMissing, bothMissing * 100.0 / total, snapshot.songs.count { (it.bpm ?: 0) > 0 },
            ),
        )
        appendLine("Catalog Genres : " + topCounts(snapshot.songs.map(::genreLabel), 25))
        appendLine("Catalog Decades: " + topCounts(snapshot.songs.map(::decadeLabel), 12))
        appendLine()

        val starred = snapshot.songs.filter { it.isStarred }.sortedByDescending { it.starredAtEpochMs ?: 0L }
        appendLine("--- Starred Songs (${starred.size}) ---")
        starred.forEach { appendLine("  ${describe(it, it.id)}") }
        appendLine()

        val songsByArtistId = HashMap<String, MutableList<SnapshotSong>>()
        snapshot.songs.forEach { song ->
            val ids = song.artists.map { it.id }.ifEmpty { listOfNotNull(song.artistId) }
            ids.distinct().forEach { songsByArtistId.getOrPut(it) { mutableListOf() } += song }
        }
        val heardIds = (snapshot.listenEvents.map { it.songId } + snapshot.legacyHistory.keys).toHashSet()
        appendLine("--- Starred Artists (${snapshot.starredArtistIds.size}) ---")
        snapshot.starredArtistIds.forEach { artistId ->
            val songs = songsByArtistId[artistId].orEmpty()
            val name = songs.firstNotNullOfOrNull { s -> s.artists.firstOrNull { it.id == artistId }?.name }
                ?: songs.firstOrNull()?.displayArtist ?: "<unknown>"
            val unheard = songs.count { it.id !in heardIds && it.playCount == 0L }
            appendLine("  ${truncate(name, 28)} | catalogSongs=${songs.size}, unheard=$unheard | genres: ${topCounts(songs.map(::genreLabel), 4)}")
        }
        appendLine()

        appendLine("--- User Playlist Songs (${snapshot.userPlaylistSongIds.size}) ---")
        snapshot.userPlaylistSongIds.forEach { appendLine("  ${describe(songById[it], it)}") }
        appendLine()

        val events = snapshot.listenEvents.sortedByDescending { it.occurredAtMs }
        appendLine("--- Listen Events (${events.size}) by outcome ---")
        for ((outcome, group) in events.groupBy { it.outcome.uppercase(Locale.ROOT) }.entries.sortedByDescending { it.value.size }) {
            appendLine("[$outcome] ${group.size}")
            group.forEach { ev ->
                val date = Instant.ofEpochMilli(ev.occurredAtMs).toString().take(10)
                appendLine("  $date heard=${ev.heardMs / 1000}s | ${describe(songById[ev.songId], ev.songId)}")
            }
        }
        appendLine()

        val disliked = events.filter { it.outcome.equals("DISLIKE", ignoreCase = true) }
            .mapNotNull { songById[it.songId] }
            .distinctBy { it.id }
        appendLine("--- DISLIKE Distribution (${disliked.size} songs) ---")
        appendLine("By Genre       : " + topCounts(disliked.map(::genreLabel), 20))
        appendLine("By Decade      : " + topCounts(disliked.map(::decadeLabel), 12))
        appendLine("By Artist      : " + topCounts(disliked.map { it.displayArtist.ifBlank { "-" } }, 20))
        appendLine("By Album       : " + topCounts(disliked.map { it.albumTitle.orEmpty().ifBlank { "-" } }, 20))
        appendLine("noGenre&noYear : ${disliked.count { it.genres.none(String::isNotBlank) && yearOf(it) == null }}")
        appendLine()

        val positive = events.filter { parseOutcome(it.outcome)?.let(POSITIVE_OUTCOMES::contains) == true }
            .mapNotNull { songById[it.songId] }
        appendLine("--- Positive Events Distribution (${positive.size} events) ---")
        appendLine("By Genre       : " + topCounts(positive.map(::genreLabel), 15))
        appendLine("By Decade      : " + topCounts(positive.map(::decadeLabel), 10))
        appendLine("By Artist      : " + topCounts(positive.map { it.displayArtist.ifBlank { "-" } }, 15))
        appendLine()

        val legacy = snapshot.legacyHistory.keys.mapNotNull(songById::get)
        appendLine("--- Legacy History (${snapshot.legacyHistory.size}, inCatalog=${legacy.size}) ---")
        appendLine("By Genre       : " + topCounts(legacy.map(::genreLabel), 15))
        appendLine("By Decade      : " + topCounts(legacy.map(::decadeLabel), 10))
        appendLine("By Artist      : " + topCounts(legacy.map { it.displayArtist.ifBlank { "-" } }, 20))
        appendLine()

        appendLine("--- Recent Exposures (${snapshot.recentExposureDaysAgo.size}) ---")
        snapshot.recentExposureDaysAgo.entries.sortedBy { it.value }.forEach { (id, days) ->
            appendLine("  d-$days | ${describe(songById[id], id)}")
        }
        appendLine("========================================================================")
    }

    private class ProductionCandidates(
        val candidates: List<Song>,
        val signalSongs: List<Song>,
        val nextCursor: String?,
    )

    private fun assembleProductionCandidates(
        prepared: PreparedSnapshot,
        folderKey: String,
        day: Long,
        cursor: String,
        nonDislikeEvents: List<ParsedEvent>,
        dislikeEvents: List<ParsedEvent>,
        legacyHistory: Map<String, Long>,
        userPlaylistIds: List<String>,
        targeted: Boolean,
    ): ProductionCandidates {
        val serverId = prepared.serverId
        val allSongsSorted = prepared.allSongsSorted
        val songById = prepared.songById
        val tail = allSongsSorted
            .asSequence()
            .filter { it.id > cursor }
            .take(SAMPLE_SIZE)
            .map { it.id }
            .toList()
        val sampled = if (tail.size == SAMPLE_SIZE || cursor.isEmpty()) {
            tail
        } else {
            val wrap = allSongsSorted
                .asSequence()
                .take(SAMPLE_SIZE - tail.size)
                .map { it.id }
                .toList()
            (tail + wrap).distinct()
        }

        val dislikedSongIds = dislikeEvents.mapTo(HashSet(dislikeEvents.size)) { it.songId }
        val recent = nonDislikeEvents
            .asSequence()
            .map { it.songId }
            .filter { it !in dislikedSongIds }
            .distinct()
            .take(SIGNAL_SIZE)
            .toList()
        val legacyCandidates = legacyHistory.keys.take(SIGNAL_SIZE)
        val starredPool = prepared.starredPool.asSequence().take(MAX_STARRED_SIGNALS).map { it.id }.toList()
        val starredSeed = stableHash(serverId.value, folderKey, day.toString(), "starred")
        val playlistSeed = stableHash(serverId.value, folderKey, day.toString(), "playlist")
        val starredCandidates = sampleStarredCandidates(starredPool, SIGNAL_SIZE, starredSeed)
        val playlistCandidates = deterministicSample(userPlaylistIds, SIGNAL_SIZE, playlistSeed)
        val frequentCandidates = if (prepared.isLocal) {
            emptyList()
        } else {
            prepared.frequentPool.asSequence().take(SIGNAL_SIZE).map { it.id }.toList()
        }
        val newestCandidates = prepared.newestPool.asSequence().take(SIGNAL_SIZE).map { it.id }.toList()

        val signals = recent + starredCandidates + frequentCandidates + newestCandidates + playlistCandidates + legacyCandidates
        val baseIds = (signals + sampled).distinct()
        val baseIdSet = baseIds.toHashSet()
        val extraSignalIds = buildList {
            val seen = HashSet<String>()
            fun addExtra(songId: String) {
                if (songId !in baseIdSet && seen.add(songId)) add(songId)
            }
            nonDislikeEvents.forEach { addExtra(it.songId) }
            dislikeEvents.forEach { addExtra(it.songId) }
            legacyHistory.keys.forEach { addExtra(it) }
        }
        val baseSongs = baseIds.mapNotNull(songById::get)
        val signalSongs = extraSignalIds.mapNotNull(songById::get)
        val targetedSongs = if (targeted) {
            targetedRecall(
                prepared = prepared,
                seedText = TargetedRecallPlanner.seedText(serverId.value, folderKey, day),
                knownSongs = baseSongs + signalSongs,
                events = (nonDislikeEvents + dislikeEvents).map { it.toSignal() },
                legacySongIds = legacyHistory.keys,
                userPlaylistIds = userPlaylistIds.toSet(),
            ).filter { it.id !in baseIdSet }
        } else {
            emptyList()
        }
        return ProductionCandidates(
            candidates = baseSongs + targetedSongs,
            signalSongs = signalSongs,
            nextCursor = sampled.lastOrNull(),
        )
    }

    /**
     * Mirrors production targeted recall with [TargetedRecallPlanner]. Production reads each window
     * from the cross-ref index in storage order starting at the planned fraction of its rowid range;
     * offline, the same fraction indexes the key's id-sorted song list.
     */
    private fun targetedRecall(
        prepared: PreparedSnapshot,
        seedText: String,
        knownSongs: List<Song>,
        events: List<ListenSignal>,
        legacySongIds: Collection<String>,
        userPlaylistIds: Set<String>,
    ): List<Song> {
        val plan = TargetedRecallPlanner.plan(
            knownSongs = knownSongs,
            starredArtistIds = prepared.snapshot.starredArtistIds,
            userPlaylistSongIds = userPlaylistIds,
            events = events,
            legacySongIds = legacySongIds,
            seedText = seedText,
        )
        val result = LinkedHashSet<String>()
        fun readWindows(seed: TargetedRecallPlanner.Seed, ids: List<String>?) {
            if (ids.isNullOrEmpty()) return
            for (start in seed.windowStarts) {
                val offset = (start * ids.size).toInt().coerceIn(0, ids.size - 1)
                for (step in 0 until minOf(seed.windowSize, ids.size)) result += ids[(offset + step) % ids.size]
            }
        }
        plan.artists.forEach { readWindows(it, prepared.songIdsByArtist[it.key]) }
        plan.genres.forEach { readWindows(it, prepared.songIdsByGenre[it.key]) }
        return result.mapNotNull(prepared.songById::get)
    }

    private fun ParsedEvent.toSignal(): ListenSignal = ListenSignal(
        songId = songId,
        occurredAtMs = occurredAtMs,
        heardMs = heardMs,
        earlySkip = outcome == ListenOutcome.EARLY_SKIP,
        outcome = outcome,
    )

    private fun computeDiversityMetrics(
        items: List<RankedDailySong>,
        recentExposureDaysAgo: Map<String, Int>,
        dislikedSongIds: Set<String>,
        albumSignals: Map<String, AlbumSignal> = emptyMap(),
    ): OfflineDiversityMetrics {
        val laneCounts = LinkedHashMap<String, Int>()
        val reasonCounts = LinkedHashMap<String, Int>()
        val artistCounts = LinkedHashMap<String, Int>()
        val albumCounts = LinkedHashMap<String, Int>()
        val genreCounts = LinkedHashMap<String, Int>()
        var adjacentSameArtist = 0
        var prevArtistKey: String? = null
        var starred = 0
        var unplayed = 0
        var exposureOverlap = 0
        var dislikedHits = 0
        var unlabeled = 0
        var classical = 0
        var soundtrack = 0
        var variants = 0

        for (item in items) {
            val song = item.song
            val year = song.year?.takeIf { it in 1900..2100 }
                ?: song.originalReleaseDate?.trim()?.take(4)?.toIntOrNull()?.takeIf { it in 1900..2100 }
                ?: song.albumId?.let(albumSignals::get)?.year?.takeIf { it in 1900..2100 }
            val categories = RecommendationTrackTraits.categoryKeys(song, year)
            if (RecommendationTrackTraits.CATEGORY_UNLABELED in categories) unlabeled++
            if (RecommendationTrackTraits.CATEGORY_CLASSICAL in categories) classical++
            if (RecommendationTrackTraits.CATEGORY_SOUNDTRACK in categories) soundtrack++
            if (RecommendationTrackTraits.isVersionVariant(song)) variants++
            laneCounts[item.lane] = (laneCounts[item.lane] ?: 0) + 1
            reasonCounts[item.reasonCode] = (reasonCounts[item.reasonCode] ?: 0) + 1
            val artistKey = primaryArtistKey(song)
            if (artistKey != null) {
                artistCounts[artistKey] = (artistCounts[artistKey] ?: 0) + 1
                if (artistKey == prevArtistKey) adjacentSameArtist++
            }
            prevArtistKey = artistKey
            val albumKey = song.albumId?.takeIf(String::isNotBlank)
                ?: song.albumTitle?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty)
            if (albumKey != null) {
                albumCounts[albumKey] = (albumCounts[albumKey] ?: 0) + 1
            }
            song.genres
                .map { it.trim().lowercase(Locale.ROOT) }
                .filter(String::isNotEmpty)
                .distinct()
                .forEach { genre ->
                    genreCounts[genre] = (genreCounts[genre] ?: 0) + 1
                }
            if (song.isStarred) starred++
            if (song.playCount == 0L) unplayed++
            if (song.id in recentExposureDaysAgo) exposureOverlap++
            if (song.id in dislikedSongIds) dislikedHits++
        }

        return OfflineDiversityMetrics(
            rankedCount = items.size,
            laneCounts = laneCounts,
            reasonCounts = reasonCounts,
            uniqueArtists = artistCounts.size,
            maxSongsPerArtist = artistCounts.values.maxOrNull() ?: 0,
            adjacentSameArtistCount = adjacentSameArtist,
            uniqueAlbums = albumCounts.size,
            maxSongsPerAlbum = albumCounts.values.maxOrNull() ?: 0,
            uniqueGenres = genreCounts.size,
            maxSongsPerGenre = genreCounts.values.maxOrNull() ?: 0,
            starredCount = starred,
            unplayedCount = unplayed,
            recentExposureOverlapCount = exposureOverlap,
            dislikedHitCount = dislikedHits,
            unlabeledCount = unlabeled,
            classicalCount = classical,
            soundtrackCount = soundtrack,
            versionVariantCount = variants,
        )
    }

    private fun buildArtistNameLookup(songs: List<Song>): Map<String, String> = buildMap {
        for (song in songs) {
            for (ref in song.artists) {
                putIfAbsent("id:${ref.id}", ref.name)
            }
            val artistId = song.artistId?.takeIf(String::isNotBlank)
            if (artistId != null && song.displayArtist.isNotBlank()) {
                putIfAbsent("id:$artistId", song.displayArtist)
            }
        }
    }

    private fun primaryArtistKey(song: Song): String? {
        song.artists.firstOrNull()?.let { return "id:${it.id}" }
        song.artistId?.takeIf(String::isNotBlank)?.let { return "id:$it" }
        return song.displayArtist.trim().lowercase(Locale.ROOT).takeIf(String::isNotEmpty)?.let { "name:$it" }
    }

    private fun countAcceptedPositiveEvents(
        events: List<ParsedEvent>,
        nowMs: Long,
        zoneId: ZoneId,
    ): Int {
        val cutoff = nowMs - EVENT_RETENTION_MS
        val perSongDayCount = HashMap<Pair<String, Long>, Int>()
        var accepted = 0
        for (event in events) {
            if (event.outcome !in POSITIVE_OUTCOMES) continue
            if (event.occurredAtMs < cutoff || event.occurredAtMs > nowMs) continue
            if (event.outcome in PLAYBACK_POSITIVE_OUTCOMES && event.heardMs <= 0L) continue
            val epochDay = DailyRecommendationRollover.epochDay(event.occurredAtMs, zoneId)
            val bucket = event.songId to epochDay
            val used = perSongDayCount[bucket] ?: 0
            if (used >= MAX_POSITIVE_EVENTS_PER_SONG_DAY) continue
            perSongDayCount[bucket] = used + 1
            accepted += 1
        }
        return accepted
    }

    private fun sampleStarredCandidates(
        orderedStarredIds: List<String>,
        limit: Int,
        seed: Long,
    ): List<String> {
        if (orderedStarredIds.size <= limit) return orderedStarredIds
        val recentCount = (limit / 2).coerceAtMost(orderedStarredIds.size)
        val recent = orderedStarredIds.take(recentCount)
        val remaining = orderedStarredIds.drop(recentCount)
        return recent + deterministicSample(remaining, limit - recentCount, seed)
    }

    private fun deterministicSample(
        ids: List<String>,
        limit: Int,
        seed: Long,
    ): List<String> {
        if (ids.size <= limit) return ids
        val seedText = seed.toString()
        return ids
            .sortedWith(compareBy<String> { mixHash(stableHash(seedText, it)) }.thenBy { it })
            .take(limit)
    }

    private fun stableHash(vararg parts: String): Long {
        var hash = FNV_OFFSET
        for (part in parts) {
            for (byte in part.toByteArray(StandardCharsets.UTF_8)) {
                hash = (hash xor (byte.toLong() and 0xffL)) * FNV_PRIME
            }
            hash = (hash xor 0xffL) * FNV_PRIME
        }
        return hash
    }

    private fun mixHash(value: Long): Long {
        var mixed = (value xor (value ushr 30)) * -4658895280553007687L
        mixed = (mixed xor (mixed ushr 27)) * -7723592293110705685L
        return mixed xor (mixed ushr 31)
    }

    private fun parseOutcome(raw: String): ListenOutcome? =
        ListenOutcome.entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }

    private fun fmtScore(value: Double): String = String.format(Locale.ROOT, "%.3f", value)

    private fun truncate(text: String, maxLen: Int): String =
        if (text.length <= maxLen) text else text.take(maxLen - 1) + "…"

    private data class ParsedEvent(
        val eventId: String,
        val songId: String,
        val occurredAtMs: Long,
        val heardMs: Long,
        val outcome: ListenOutcome,
    )
}
