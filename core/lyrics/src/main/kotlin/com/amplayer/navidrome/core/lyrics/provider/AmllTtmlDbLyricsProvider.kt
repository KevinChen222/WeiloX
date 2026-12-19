package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.lyrics.parser.LyricsParseContext
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Priority-30 optional online word-synced TTML provider querying `amll-ttml-db` on demand.
 *
 * Strictly opt-in via [LyricsFetchOptions.enableAmllTtmlDb] and never bundles lyrics in the APK.
 * Reuses the application-wide `@SharedOkHttpClient`.
 */
class AmllTtmlDbLyricsProvider(
    private val okHttpClient: OkHttpClient,
    private val parserRegistry: LyricsParserRegistry = LyricsParserRegistry(),
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : LyricsProvider {

    override val priority: Int = PRIORITY
    override val source: LyricsSource = LyricsSource.AMLL_TTML_DB

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val indexMutex = Mutex()
    private var cachedIndex: CachedIndex? = null

    override suspend fun fetch(
        song: Song,
        options: LyricsFetchOptions,
    ): LyricsTrack? {
        if (!options.enableAmllTtmlDb || song.isPodcastEpisode) return null

        val matchedFile = findMatchingTtmlFilename(song) ?: return null
        if (matchedFile.contains('/') || matchedFile.contains('\\') || matchedFile == "." || matchedFile == "..") {
            return null
        }
        val ttmlUrl = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addPathSegment("raw-lyrics")
            ?.addPathSegment(matchedFile)
            ?.build()
            ?: return null
        val request = Request.Builder().url(ttmlUrl).build()
        val ttmlText = okHttpClient.readLyricsResponse(request) { response ->
            if (response.code == 404) null else response.readLyricsText(MAX_TTML_BYTES)
        } ?: return null
        return parserRegistry.parse(
            rawText = ttmlText,
            context = LyricsParseContext(
                songId = song.id,
                serverId = song.serverId,
                source = LyricsSource.AMLL_TTML_DB,
                displayTitle = song.title,
                displayArtist = song.displayArtist,
            ),
        )
    }

    private suspend fun findMatchingTtmlFilename(song: Song): String? {
        val targetTitle = normalizeKey(song.title)
        val targetArtist = normalizeKey(song.displayArtist)
        val targetAlbum = song.albumTitle?.let(::normalizeKey).orEmpty()
        if (targetTitle.isEmpty()) return null
        val entries = getIndex()

        var firstMatchedFile: String? = null
        val context = currentCoroutineContext()
        for (entry in entries) {
            context.ensureActive()
            val titleMatches = entry.musicNames.any { normalizeKey(it) == targetTitle }
            if (!titleMatches) continue

            val artistMatches = targetArtist.isEmpty() || entry.artists.any { candidate ->
                val norm = normalizeKey(candidate)
                norm.isNotEmpty() && (norm == targetArtist || norm.contains(targetArtist) || targetArtist.contains(norm))
            }
            if (!artistMatches) continue

            if (targetAlbum.isNotEmpty() && entry.albums.any { normalizeKey(it) == targetAlbum }) {
                return entry.rawLyricFile
            }
            if (firstMatchedFile == null) {
                firstMatchedFile = entry.rawLyricFile
                if (targetAlbum.isEmpty()) return firstMatchedFile
            }
        }
        return firstMatchedFile
    }

    private suspend fun getIndex(): List<AmllIndexEntry> = indexMutex.withLock {
        val previous = cachedIndex
        if (previous != null && elapsedMs() - previous.checkedAtMs < INDEX_TTL_MS) {
            return@withLock previous.entries
        }
        val indexUrl = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addPathSegment("metadata")
            ?.addPathSegment("raw-lyrics-index.jsonl")
            ?.build()
            ?: throw IOException("Invalid AMLL base URL")
        val request = Request.Builder().url(indexUrl)
        previous?.etag?.let { request.header("If-None-Match", it) }
        val next = okHttpClient.readLyricsResponse(request.build()) { response ->
            if (response.code == 304 && previous != null) {
                previous.copy(checkedAtMs = elapsedMs())
            } else {
                val entries = response.readLyricsText(MAX_INDEX_BYTES).lineSequence()
                    .filter { it.isNotBlank() }
                    .mapNotNull(::parseIndexLine)
                    .toList()
                if (entries.isEmpty()) throw IOException("AMLL returned an empty or invalid lyrics index")
                CachedIndex(entries, response.header("ETag"), elapsedMs())
            }
        }
        cachedIndex = next
        next.entries
    }

    /**
     * Parses a JSONL record from `amll-ttml-db`'s `metadata/raw-lyrics-index.jsonl`.
     *
     * Live index metadata tuples use `["key", ["v1", "v2"]]`; flat `["key", "v1"]` is also accepted.
     */
    private fun parseIndexLine(line: String): AmllIndexEntry? {
        val raw = runCatching { json.decodeFromString(AmllRawIndexLine.serializer(), line) }.getOrNull()
            ?: return null
        val file = raw.rawLyricFile?.trim()?.takeIf { it.isNotEmpty() } ?: return null

        val musicNames = ArrayList<String>(2)
        val artists = ArrayList<String>(2)
        val albums = ArrayList<String>(1)
        for (pair in raw.metadata) {
            if (pair.size < 2) continue
            val key = (pair[0] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val target = when {
                key.equals("musicName", ignoreCase = true) -> musicNames
                key.equals("artists", ignoreCase = true) -> artists
                key.equals("album", ignoreCase = true) -> albums
                else -> continue
            }
            when (val second = pair[1]) {
                is JsonArray -> {
                    for (element in second) {
                        val value = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
                        if (!value.isNullOrBlank()) target.add(value)
                    }
                }
                is JsonPrimitive -> {
                    for (i in 1 until pair.size) {
                        val value = (pair[i] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        if (!value.isNullOrBlank()) target.add(value)
                    }
                }
                else -> Unit
            }
        }
        if (musicNames.isEmpty()) return null
        return AmllIndexEntry(
            rawLyricFile = file,
            musicNames = musicNames,
            artists = artists,
            albums = albums,
        )
    }

    private data class CachedIndex(
        val entries: List<AmllIndexEntry>,
        val etag: String?,
        val checkedAtMs: Long,
    )

    private data class AmllIndexEntry(
        val rawLyricFile: String,
        val musicNames: List<String>,
        val artists: List<String>,
        val albums: List<String>,
    )

    private fun normalizeKey(raw: String): String =
        raw.lowercase().replace(NORMALIZE_KEY_REGEX, "")

    @Serializable
    private data class AmllRawIndexLine(
        val rawLyricFile: String? = null,
        val metadata: List<JsonArray> = emptyList(),
    )

    companion object {
        const val PRIORITY: Int = 30
        private const val INDEX_TTL_MS = 30 * 60_000L
        private const val MAX_INDEX_BYTES = 16 * 1024 * 1024L
        private const val MAX_TTML_BYTES = 2 * 1024 * 1024L
        const val DEFAULT_BASE_URL: String =
            "https://raw.githubusercontent.com/amll-dev/amll-ttml-db/main"
        private val NORMALIZE_KEY_REGEX = Regex("[\\s\\p{Punct}]+")
    }
}
