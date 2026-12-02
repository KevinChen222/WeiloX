package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.lyrics.parser.LyricsParseContext
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Priority-40 optional fallback provider querying LRCLIB (`https://lrclib.net/api/get`).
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
        if (!options.enableLrcLib) return null

        val urlBuilder = "$baseUrl/api/get".toHttpUrlOrNull()?.newBuilder() ?: return null
        urlBuilder.addQueryParameter("track_name", song.title)
        urlBuilder.addQueryParameter("artist_name", song.displayArtist)
        song.albumTitle?.takeIf { it.isNotBlank() }?.let {
            urlBuilder.addQueryParameter("album_name", it)
        }
        if (song.durationMs > 0L) {
            urlBuilder.addQueryParameter("duration", (song.durationMs / 1_000L).toString())
        }

        val request = Request.Builder().url(urlBuilder.build()).build()
        val payload = okHttpClient.readLyricsResponse(request) { response ->
            if (response.code == 404) null else {
                val body = response.readLyricsText(MAX_RESPONSE_BYTES)
                json.decodeFromString(LrcLibResponse.serializer(), body)
            }
        } ?: return null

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

    @Serializable
    private data class LrcLibResponse(
        val trackName: String? = null,
        val artistName: String? = null,
        val instrumental: Boolean = false,
        val syncedLyrics: String? = null,
        val plainLyrics: String? = null,
    )

    companion object {
        const val PRIORITY: Int = 40
        private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024L
        const val DEFAULT_BASE_URL: String = "https://lrclib.net"
    }
}
