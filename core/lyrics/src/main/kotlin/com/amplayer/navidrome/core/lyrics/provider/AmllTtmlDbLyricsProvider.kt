package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.lyrics.parser.LyricsParseContext
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
        if (!options.enableAmllTtmlDb) return null

        val matchedFile = findMatchingTtmlFilename(song) ?: return null
        val request = Request.Builder().url("$baseUrl/raw-lyrics/$matchedFile").build()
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
        if (targetTitle.isEmpty()) return null
        val entries = getIndex()

        var fallbackFile: String? = null
        val context = currentCoroutineContext()
        for (entry in entries) {
            context.ensureActive()
            val rawName = entry.rawLyricFile?.takeIf { it.isNotBlank() } ?: continue
            val names = entry.metadata.firstOrNull { it.size >= 2 && it[0].equals("musicName", true) }
                ?.drop(1).orEmpty()
            val artists = entry.metadata.firstOrNull { it.size >= 2 && it[0].equals("artists", true) }
                ?.drop(1).orEmpty()

            val titleMatches = names.any { normalizeKey(it) == targetTitle }
            if (!titleMatches) continue

            val artistMatches = targetArtist.isEmpty() || artists.any { candidate ->
                val norm = normalizeKey(candidate)
                norm == targetArtist || norm.contains(targetArtist) || targetArtist.contains(norm)
            }
            if (artistMatches) return rawName
            if (fallbackFile == null) fallbackFile = rawName
        }
        return fallbackFile
    }

    private suspend fun getIndex(): List<AmllIndexEntry> = indexMutex.withLock {
        val previous = cachedIndex
        if (previous != null && elapsedMs() - previous.checkedAtMs < INDEX_TTL_MS) {
            return@withLock previous.entries
        }
        val request = Request.Builder().url("$baseUrl/metadata/raw-lyrics-index.jsonl")
        previous?.etag?.let { request.header("If-None-Match", it) }
        val next = okHttpClient.readLyricsResponse(request.build()) { response ->
            if (response.code == 304 && previous != null) {
                previous.copy(checkedAtMs = elapsedMs())
            } else {
                val entries = response.readLyricsText(MAX_INDEX_BYTES).lineSequence()
                    .filter { it.isNotBlank() }
                    .mapNotNull { line ->
                        runCatching { json.decodeFromString(AmllIndexEntry.serializer(), line) }.getOrNull()
                    }.toList()
                if (entries.isEmpty()) throw IOException("AMLL returned an empty or invalid lyrics index")
                CachedIndex(entries, response.header("ETag"), elapsedMs())
            }
        }
        cachedIndex = next
        next.entries
    }

    private data class CachedIndex(
        val entries: List<AmllIndexEntry>,
        val etag: String?,
        val checkedAtMs: Long,
    )

    private fun normalizeKey(raw: String): String =
        raw.lowercase().replace(Regex("[\\s\\p{Punct}]+"), "")

    @Serializable
    private data class AmllIndexEntry(
        val rawLyricFile: String? = null,
        val metadata: List<List<String>> = emptyList(),
    )

    companion object {
        const val PRIORITY: Int = 30
        private const val INDEX_TTL_MS = 30 * 60_000L
        private const val MAX_INDEX_BYTES = 16 * 1024 * 1024L
        private const val MAX_TTML_BYTES = 2 * 1024 * 1024L
        const val DEFAULT_BASE_URL: String =
            "https://raw.githubusercontent.com/Steve-xmh/amll-ttml-db/main"
    }
}
