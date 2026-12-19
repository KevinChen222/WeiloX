package com.amplayer.navidrome.core.recommendations

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** Playback or user-intent outcome feeding [DailyRecommendationRanker]. */
enum class ListenOutcome {
    QUALIFIED,
    COMPLETED,
    REPLAY,
    PLAY_NEXT,
    ADD_TO_PLAYLIST,
    MID_ABANDON,
    EARLY_SKIP,
    DISLIKE,
}

/** A bounded local playback or intent signal used by the daily ranking algorithm. */
data class ListenSignal(
    val songId: String,
    val occurredAtMs: Long,
    val heardMs: Long,
    val earlySkip: Boolean,
    val outcome: ListenOutcome = if (earlySkip) ListenOutcome.EARLY_SKIP else ListenOutcome.QUALIFIED,
) {
    init {
        require(songId.isNotBlank()) { "ListenSignal songId must not be blank" }
        require(heardMs >= 0L) { "ListenSignal heardMs must be >= 0" }
    }
}

/** Album-level context for a candidate song's parent album. */
data class AlbumSignal(
    val isStarred: Boolean = false,
    val playCount: Long = 0L,
    val year: Int? = null,
)

/**
 * Optional server-derived per-song signals decoupled from [Song] so callers can pass server play
 * timestamps and explicit ratings independently of [Song] schema evolution.
 */
data class SongServerSignal(
    val playedAtEpochMs: Long? = null,
    val userRating: Int? = null,
)

/** One ranked daily recommendation song with its assigned lane and primary reason code. */
data class RankedDailySong(
    val song: Song,
    val lane: String,
    val reasonCode: String,
)

/**
 * The complete, deterministic input to [DailyRecommendationRanker]. The caller scopes songs and
 * signals before ranking; a Song's musicFolderId alone is not proof of directory membership.
 * [day] and [zoneId] are the local calendar basis for snapshots and per-song event caps.
 * When [accountScopeKey] is non-blank, the deterministic seed uses it instead of the local
 * [serverId] UUID so devices signed into the same account agree on offline fallback order.
 */
data class RankInput(
    val serverId: ServerId,
    val folderKey: String,
    val day: Long,
    val nowMs: Long,
    val manualOrdinal: Int,
    val songs: List<Song>,
    val events: List<ListenSignal>,
    val exposedIds: Set<String> = emptySet(),
    val algorithmVersion: Int = 1,
    val zoneId: ZoneId = ZoneOffset.UTC,
    val albumSignals: Map<String, AlbumSignal> = emptyMap(),
    val starredArtistIds: Set<String> = emptySet(),
    val userPlaylistSongIds: Set<String> = emptySet(),
    val legacyHistoryTimestamps: Map<String, Long> = emptyMap(),
    val similarSongIds: Set<String> = emptySet(),
    val signalSongs: List<Song> = emptyList(),
    val songSignals: Map<String, SongServerSignal> = emptyMap(),
    val accountScopeKey: String? = null,
    val weights: DailyRecommendationWeights = DailyRecommendationWeights(),
    val recentExposureDaysAgo: Map<String, Int> = emptyMap(),
    /** Metadata of recently exposed songs, used for cross-day artist rotation. */
    val recentExposedSongs: List<Song> = emptyList(),
    /**
     * Share of the scoped catalog carrying each genre key (`genre:<case-folded name>`). Genres
     * broader than [DailyRecommendationWeights.genreSpecificityReferenceShare] contribute less
     * genre affinity; an empty map disables the adjustment.
     */
    val genreCatalogShare: Map<String, Double> = emptyMap(),
) {
    init {
        require(folderKey.isNotBlank()) { "RankInput folderKey must not be blank" }
        require(manualOrdinal >= 0) { "RankInput manualOrdinal must be >= 0" }
        require(algorithmVersion > 0) { "RankInput algorithmVersion must be > 0" }
    }
}

data class BpmAffinityPeak(
    val center: Double,
    val strength: Double,
)

data class DailyRankingResult(
    val items: List<RankedDailySong>,
    val artistAffinity: Map<String, Double>,
    val genreAffinity: Map<String, Double>,
    val decadeAffinity: Map<Int, Double> = emptyMap(),
    val composerAffinity: Map<String, Double> = emptyMap(),
    val labelAffinity: Map<String, Double> = emptyMap(),
    val bpmPeaks: List<BpmAffinityPeak> = emptyList(),
    /** Learned negative style evidence (genre or category key to penalty basis), strongest first. */
    val styleAversion: Map<String, Double> = emptyMap(),
    /** Learned negative artist evidence (artist key to penalty basis), strongest first. */
    val artistAversion: Map<String, Double> = emptyMap(),
) {
    val songs: List<Song>
        get() = items.map { it.song }
}

/** Pure JVM ranking for one already-scoped candidate pool. */
object DailyRecommendationRanker {
    internal const val MAX_RESULTS = 24
    internal const val DAY_MS = 86_400_000L
    internal const val FORTY_FIVE_DAYS_MS = 45L * DAY_MS
    internal const val THIRTY_DAYS_MS = 30L * DAY_MS

    internal const val BPM_MIN = 20
    internal const val BPM_MAX = 300
    internal const val BPM_CLUSTER_SIGMA = 12.0

    private const val COLD_START_EVENT_THRESHOLD = 10
    internal const val FNV_OFFSET = -3750763034362895579L
    private const val FNV_PRIME = 1_099_511_628_211L

    fun rank(input: RankInput): List<Song> = rankWithAffinity(input).songs

    fun rankWithAffinity(input: RankInput): DailyRankingResult {
        val scopedSongs = input.songs
            .asSequence()
            .filter { it.serverId == input.serverId }
            .groupBy { it.id }
            .values
            .map { songs -> songs.reduce(::betterSong) }
            .sortedBy { it.id }
            .toList()
        if (scopedSongs.isEmpty()) return DailyRankingResult(emptyList(), emptyMap(), emptyMap())

        val songById = scopedSongs.associateBy { it.id }
        val knownSongsById = LinkedHashMap<String, Song>(songById.size + input.signalSongs.size)
        input.signalSongs
            .asSequence()
            .filter { it.serverId == input.serverId }
            .groupBy { it.id }
            .values
            .map { songs -> songs.reduce(::betterSong) }
            .sortedBy { it.id }
            .forEach { song -> knownSongsById[song.id] = song }
        for (song in scopedSongs) {
            val existing = knownSongsById[song.id]
            knownSongsById[song.id] = if (existing == null) song else betterSong(song, existing)
        }
        val acceptedSignals = AffinityProfileBuilder.collectAcceptedSignals(input, knownSongsById)
        val positiveEventCount = acceptedSignals.count { it.positive }
        val legacyWeights = if (positiveEventCount < COLD_START_EVENT_THRESHOLD) {
            AffinityProfileBuilder.collectLegacyHistoryWeights(input, knownSongsById)
        } else {
            emptyMap()
        }
        val signalStats = AffinityProfileBuilder.buildSignalStats(acceptedSignals, legacyWeights)
        val affinity = AffinityProfileBuilder.buildAffinity(
            songs = scopedSongs,
            acceptedSignals = acceptedSignals,
            legacyWeights = legacyWeights,
            signalStats = signalStats,
            songById = knownSongsById,
            input = input,
        )
        val seedScope = input.accountScopeKey?.takeUnless(String::isBlank) ?: input.serverId.value
        val seed = stableHash(
            seedScope,
            input.folderKey,
            input.day.toString(),
            input.algorithmVersion.toString(),
            input.manualOrdinal.toString(),
        )
        val artistExposureCounts = HashMap<String, Int>()
        for (song in input.recentExposedSongs.distinctBy { it.id }) {
            val daysAgo = effectiveExposureDaysAgo(song.id, input) ?: continue
            if (daysAgo > input.weights.artistFatigueWindowDays) continue
            artistKeys(song).firstOrNull()?.let { artistExposureCounts[it] = (artistExposureCounts[it] ?: 0) + 1 }
        }

        val candidates = CandidateScorer.buildCandidates(
            scopedSongs = scopedSongs,
            signalStats = signalStats,
            affinity = affinity,
            input = input,
            seed = seed,
            artistExposureCounts = artistExposureCounts,
        )

        val selected = SlotDiversificationSelector.select(candidates, input.weights)
        return DailyRankingResult(
            items = selected.map { slot ->
                RankedDailySong(
                    song = slot.candidate.song,
                    lane = slot.lane.name,
                    reasonCode = slot.candidate.reasonCode,
                )
            },
            artistAffinity = affinity.artists.topWeights(64),
            genreAffinity = affinity.genres.topWeights(32),
            decadeAffinity = affinity.decades.entries
                .asSequence()
                .filter { it.value > 0.0 }
                .sortedWith(compareByDescending<Map.Entry<Int, Double>> { it.value }.thenBy { it.key })
                .take(16)
                .associate { it.key to it.value },
            composerAffinity = affinity.composers.topWeights(32),
            labelAffinity = affinity.labels.topWeights(32),
            bpmPeaks = affinity.bpmPeaks.map { BpmAffinityPeak(center = it.center, strength = it.strength) },
            styleAversion = affinity.unabsorbedGenreDislike.topWeights(16),
            artistAversion = affinity.unabsorbedArtistDislike.topWeights(16),
        )
    }

    internal fun effectiveExposureDaysAgo(songId: String, input: RankInput): Int? {
        val explicit = input.recentExposureDaysAgo[songId]
        if (explicit != null) return explicit.takeIf { it > 0 }
        return if (songId in input.exposedIds) 1 else null
    }

    internal fun styleKeys(
        song: Song,
        input: RankInput,
        genres: Set<String> = genreKeys(song),
        decade: Int? = resolveDecade(song, song.albumId?.let(input.albumSignals::get)),
    ): Set<String> {
        val categories = RecommendationTrackTraits.categoryKeys(song, decade)
        return if (categories.isEmpty()) genres else genres + categories
    }

    internal fun resolveDecade(song: Song, albumSignal: AlbumSignal?): Int? {
        val year = song.year?.takeIf { it in 1900..2100 }
            ?: parseYear(song.originalReleaseDate)
            ?: albumSignal?.year?.takeIf { it in 1900..2100 }
            ?: return null
        return (year / 10) * 10
    }

    internal fun artistKeys(song: Song): Set<String> {
        // Album artists (e.g. a compilation's Various Artists) are not track artists.
        if (song.artists.isNotEmpty()) return song.artists.map { "id:${it.id}" }.toSet()
        song.artistId?.takeUnless(String::isBlank)?.let { return setOf("id:$it") }
        val fallback = normalized(song.displayArtist)
        return if (fallback.isEmpty()) emptySet() else setOf("name:$fallback")
    }

    internal fun genreKeys(song: Song): Set<String> = song.genres
        .map(::normalized)
        .filter(String::isNotEmpty)
        .map { "genre:$it" }
        .toSet()

    internal fun composerKeys(song: Song): Set<String> = song.composers
        .map(::normalized)
        .filter(String::isNotEmpty)
        .toSet()

    internal fun labelKey(song: Song): String? =
        song.recordLabel?.let(::normalized)?.takeIf(String::isNotEmpty)

    internal fun albumKey(song: Song, artist: String?): String? {
        song.albumId?.takeUnless(String::isBlank)?.let { return "id:$it" }
        val title = normalized(song.albumTitle.orEmpty())
        return if (artist != null && title.isNotEmpty()) "title:${artist.length}:$artist$title" else null
    }

    internal fun ageMs(nowMs: Long, timestampMs: Long): Long? =
        if (timestampMs > nowMs) null else (nowMs - timestampMs).takeIf { it >= 0L }

    internal fun decay(ageMs: Long, halfLifeMs: Double): Double = StrictMath.pow(2.0, -ageMs / halfLifeMs)

    internal fun normalized(value: String): String {
        if (value.isEmpty()) return ""
        val nfkc = if (isPureAscii(value)) value else Normalizer.normalize(value, Normalizer.Form.NFKC)
        return nfkc.trim().lowercase(Locale.ROOT)
    }

    internal fun stableHash(vararg parts: String): Long {
        var hash = FNV_OFFSET
        for (part in parts) {
            hash = fnvUpdatePart(hash, part)
        }
        return hash
    }

    internal fun fnvUpdatePart(initialHash: Long, part: String): Long {
        var hash = initialHash
        if (isPureAscii(part)) {
            for (i in 0 until part.length) {
                hash = (hash xor part[i].code.toLong()) * FNV_PRIME
            }
        } else {
            for (byte in part.toByteArray(StandardCharsets.UTF_8)) {
                hash = (hash xor (byte.toLong() and 0xffL)) * FNV_PRIME
            }
        }
        return (hash xor 0xffL) * FNV_PRIME
    }

    private fun isPureAscii(value: String): Boolean {
        for (i in 0 until value.length) {
            if (value[i].code >= 0x80) return false
        }
        return true
    }

    // Avalanche before extracting the jitter bits; adjacent IDs otherwise get correlated jitter.
    internal fun mixHash(value: Long): Long {
        var mixed = (value xor (value ushr 30)) * -4658895280553007687L
        mixed = (mixed xor (mixed ushr 27)) * -7723592293110705685L
        return mixed xor (mixed ushr 31)
    }

    internal fun unitHash(value: Long): Double = (value ushr 11).toDouble() / 9_007_199_254_740_992.0

    private fun Map<String, Double>.topWeights(limit: Int): Map<String, Double> = entries
        .asSequence()
        .filter { it.value > 0.0 }
        .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
        .take(limit)
        .associate { it.key to it.value }

    private fun parseYear(raw: String?): Int? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.length < 4) return null
        return trimmed.take(4).toIntOrNull()?.takeIf { it in 1900..2100 }
    }

    private fun betterSong(first: Song, second: Song): Song {
        return if (compareSongQuality(first, second) >= 0) first else second
    }

    private fun compareSongQuality(first: Song, second: Song): Int {
        fun Boolean.asInt() = if (this) 1 else 0
        val qualityComparison = compareValuesBy(
            first,
            second,
            { it.isStarred.asInt() },
            { it.userRating ?: 0 },
            { it.playCount },
            { it.musicBrainzId?.isNotBlank() == true },
            { metadataCount(it) },
        )
        return if (qualityComparison != 0) qualityComparison else {
            stableSongKey(second).compareTo(stableSongKey(first))
        }
    }

    private fun metadataCount(song: Song): Int = listOf(
        song.albumId,
        song.albumTitle,
        song.artistId,
        song.coverArtId,
        song.musicFolderId,
        song.createdAtEpochMs?.toString(),
        song.musicBrainzId,
    ).count { !it.isNullOrBlank() }

    // Include the complete projection, not just score fields: rank returns Song, not songId.
    // Length prefixes distinguish nullable/empty fields and names containing delimiters.
    private fun stableSongKey(song: Song): String = buildString {
        fun field(value: Any?) {
            val text = value?.toString()
            append(text?.length ?: -1).append(':')
            if (text != null) append(text)
        }
        with(song) {
            listOf(
                title, albumId, albumTitle, displayArtist, artistId, displayAlbumArtist, coverArtId,
                trackNumber, discNumber, year, durationMs, sizeBytes, suffix, contentType, bitRateKbps,
                bitDepth, samplingRateHz, channelCount, replayGain, playCount, isStarred, starredAtEpochMs,
                userRating, path, musicFolderId, isExplicit, createdAtEpochMs, relativeDirectoryPath,
                fileName, isHiRes, recordLabel, catalogNumber, releaseVersion, originalReleaseDate,
                musicBrainzId, dynamicRangeDr, dynamicRangeSource, cueFrameRate75Start,
                cueFrameRate75End, cuePregapFrames75, bpm,
            ).forEach(::field)
            listOf(artists, albumArtists).forEach { refs ->
                field(refs.size)
                refs.forEach { field(it.id); field(it.name) }
            }
            listOf(genres, composers).forEach { names ->
                field(names.size)
                names.forEach(::field)
            }
        }
    }
}
