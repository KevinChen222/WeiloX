package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.lyrics.parser.LyricsParseContext
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
) : LyricsProvider {

    override val priority: Int = PRIORITY
    override val source: LyricsSource = LyricsSource.AMLL_TTML_DB

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override suspend fun fetch(
        song: Song,
        options: LyricsFetchOptions,
    ): LyricsTrack? {
        if (!options.enableAmllTtmlDb) return null

        val matchedFile = findMatchingTtmlFilename(song) ?: return null
        val ttmlText = fetchText("$baseUrl/raw-lyrics/$matchedFile") ?: return null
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
        val indexText = fetchText("$baseUrl/metadata/raw-lyrics-index.jsonl") ?: return null
        val targetTitle = normalizeKey(song.title)
        val targetArtist = normalizeKey(song.displayArtist)
        if (targetTitle.isEmpty()) return null

        var fallbackFile: String? = null
        for (line in indexText.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val entry = runCatching { json.decodeFromString(AmllIndexEntry.serializer(), trimmed) }.getOrNull()
                ?: continue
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

    private suspend fun fetchText(url: String): String? = withContext(Dispatchers.IO) {
        val parsedUrl = url.toHttpUrlOrNull() ?: return@withContext null
        val request = Request.Builder()
            .url(parsedUrl)
            .get()
            .build()
        runCatching {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                response.body.string().takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    private fun normalizeKey(raw: String): String =
        raw.lowercase().replace(Regex("[\\s\\p{Punct}]+"), "")

    @Serializable
    private data class AmllIndexEntry(
        val rawLyricFile: String? = null,
        val metadata: List<List<String>> = emptyList(),
    )

    companion object {
        const val PRIORITY: Int = 30
        const val DEFAULT_BASE_URL: String =
            "https://raw.githubusercontent.com/Steve-xmh/amll-ttml-db/main"
    }
}
