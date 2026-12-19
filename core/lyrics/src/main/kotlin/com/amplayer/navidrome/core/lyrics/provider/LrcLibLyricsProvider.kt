package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.lyrics.parser.LyricsParseContext
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Priority-40 optional fallback provider querying LRCLIB (`https://lrclib.net/api/get`,
 * falling back to `/api/search` on 404 for minor album/duration metadata mismatches).
 *
 * Strictly opt-in via [LyricsFetchOptions.enableLrcLib], reuses `@SharedOkHttpClient`,
 * prefers synced LRC and gracefully falls back to plain lyrics.
 */
class LrcLibLyricsProvider(
    private val okHttpClient: OkHttpClient,
    private val parserRegistry: LyricsParserRegistry = LyricsParserRegistry(),
    private val baseUrl: String = DEFAULT_BASE_URL,
) : LyricsProvider {

    override val priority: Int = PRIORITY
    override val source: LyricsSource = LyricsSource.LRCLIB

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override suspend fun fetch(
        song: Song,
        options: LyricsFetchOptions,
    ): LyricsTrack? {
        if (!options.enableLrcLib || song.isPodcastEpisode || song.title.isBlank()) return null

        val payload = fetchExact(song) ?: searchBestMatch(song) ?: return null
        if (payload.instrumental) return null

        val rawLyrics = payload.syncedLyrics?.takeIf { it.isNotBlank() }
            ?: payload.plainLyrics?.takeIf { it.isNotBlank() }
            ?: return null

        return parserRegistry.parse(
            rawText = rawLyrics,
            context = LyricsParseContext(
                songId = song.id,
                serverId = song.serverId,
                source = LyricsSource.LRCLIB,
                displayTitle = payload.trackName ?: song.title,
                displayArtist = payload.artistName ?: song.displayArtist,
            ),
        )
    }

    private suspend fun fetchExact(song: Song): LrcLibResponse? {
        val urlBuilder = "$baseUrl/api/get".toHttpUrlOrNull()?.newBuilder() ?: return null
        urlBuilder.addQueryParameter("track_name", song.title)
        if (song.displayArtist.isNotBlank()) {
            urlBuilder.addQueryParameter("artist_name", song.displayArtist)
        }
        song.albumTitle?.takeIf { it.isNotBlank() }?.let {
            urlBuilder.addQueryParameter("album_name", it)
        }
        if (song.durationMs > 0L) {
            urlBuilder.addQueryParameter("duration", (song.durationMs / 1_000L).toString())
        }

        val request = Request.Builder().url(urlBuilder.build()).build()
        return okHttpClient.readLyricsResponse(request) { response ->
            if (response.code == 404) null else {
                val body = response.readLyricsText(MAX_RESPONSE_BYTES)
                json.decodeFromString(LrcLibResponse.serializer(), body)
            }
        }
    }

    private suspend fun searchBestMatch(song: Song): LrcLibResponse? {
        val urlBuilder = "$baseUrl/api/search".toHttpUrlOrNull()?.newBuilder() ?: return null
        urlBuilder.addQueryParameter("track_name", song.title)
        if (song.displayArtist.isNotBlank()) {
            urlBuilder.addQueryParameter("artist_name", song.displayArtist)
        }

        val request = Request.Builder().url(urlBuilder.build()).build()
        val candidates = okHttpClient.readLyricsResponse(request) { response ->
            if (response.code == 404) emptyList() else {
                val body = response.readLyricsText(MAX_RESPONSE_BYTES)
                json.decodeFromString(ListSerializer(LrcLibResponse.serializer()), body)
            }
        }
        return selectBestCandidate(candidates, song)
    }

    private fun selectBestCandidate(
        candidates: List<LrcLibResponse>,
        song: Song,
    ): LrcLibResponse? {
        val targetTitle = normalizeKey(song.title)
        if (targetTitle.isEmpty()) return null
        val targetAlbum = song.albumTitle?.let(::normalizeKey).orEmpty()
        val targetDurationSec = if (song.durationMs > 0L) song.durationMs / 1_000.0 else null

        var best: LrcLibResponse? = null
        var bestHasSynced = false
        var bestAlbumMatch = false
        var bestDurationDiff = Double.MAX_VALUE

        for (candidate in candidates) {
            if (candidate.instrumental) continue
            val hasSynced = !candidate.syncedLyrics.isNullOrBlank()
            val hasPlain = !candidate.plainLyrics.isNullOrBlank()
            if (!hasSynced && !hasPlain) continue

            val candTitle = candidate.trackName?.let(::normalizeKey).orEmpty()
            if (candTitle != targetTitle) continue

            if (!artistMatches(candidate.artistName, song.displayArtist)) continue

            val durationDiff = if (targetDurationSec != null && candidate.duration != null) {
                abs(candidate.duration - targetDurationSec)
            } else {
                0.0
            }
            if (targetDurationSec != null && candidate.duration != null && durationDiff > MAX_SEARCH_DURATION_DIFF_SEC) {
                continue
            }

            val albumMatch = targetAlbum.isNotEmpty() &&
                candidate.albumName?.let(::normalizeKey) == targetAlbum

            val isBetter = best == null ||
                (hasSynced && !bestHasSynced) ||
                (hasSynced == bestHasSynced && albumMatch && !bestAlbumMatch) ||
                (hasSynced == bestHasSynced && albumMatch == bestAlbumMatch && durationDiff < bestDurationDiff)
            if (isBetter) {
                best = candidate
                bestHasSynced = hasSynced
                bestAlbumMatch = albumMatch
                bestDurationDiff = durationDiff
            }
        }
        return best
    }

    private fun artistMatches(candidateArtistRaw: String?, targetArtistRaw: String): Boolean {
        val targetFull = normalizeKey(targetArtistRaw)
        if (targetFull.isEmpty()) return true
        val candidateFull = candidateArtistRaw?.let(::normalizeKey).orEmpty()
        if (candidateFull.isEmpty()) return false
        if (candidateFull == targetFull) return true

        val targetTokens = splitNormalizedArtists(targetArtistRaw)
        val candidateTokens = splitNormalizedArtists(candidateArtistRaw.orEmpty())
        return targetTokens.any { it in candidateTokens }
    }

    private fun splitNormalizedArtists(raw: String): Set<String> =
        raw.split(ARTIST_SPLIT_REGEX)
            .map(::normalizeKey)
            .filter { it.isNotEmpty() }
            .toSet()

    private fun normalizeKey(raw: String): String =
        raw.lowercase().replace(NORMALIZE_KEY_REGEX, "")

    @Serializable
    private data class LrcLibResponse(
        val trackName: String? = null,
        val artistName: String? = null,
        val albumName: String? = null,
        val duration: Double? = null,
        val instrumental: Boolean = false,
        val syncedLyrics: String? = null,
        val plainLyrics: String? = null,
    )

    companion object {
        const val PRIORITY: Int = 40
        private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024L
        private const val MAX_SEARCH_DURATION_DIFF_SEC = 15.0
        const val DEFAULT_BASE_URL: String = "https://lrclib.net"
        private val ARTIST_SPLIT_REGEX = Regex(
            "(?i)(?:\\s*(?:&|/|\\||,|、|;|\\+|×)\\s*|\\s+(?:feat\\.?|ft\\.?|featuring|with|and|x)\\s+)",
        )
        private val NORMALIZE_KEY_REGEX = Regex("[\\s\\p{Punct}]+")
    }
}
