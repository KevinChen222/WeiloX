package com.amplayer.navidrome.core.lyrics.provider

import com.amplayer.navidrome.core.lyrics.parser.LyricsParseContext
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song

/**
 * Extension hook for reading embedded USLT/SYLT/LYRICS tags from offline downloaded audio files.
 *
 * M6 offline storage can replace the default no-op reader without changing the provider chain.
 */
fun interface EmbeddedLyricsReader {
    suspend fun readEmbeddedLyrics(song: Song): String?
}

/**
 * Priority-20 provider that extracts embedded lyrics tags from local downloaded audio files.
 */
class EmbeddedTagLyricsProvider(
    private val reader: EmbeddedLyricsReader = EmbeddedLyricsReader { null },
    private val parserRegistry: LyricsParserRegistry = LyricsParserRegistry(),
) : LyricsProvider {

    override val priority: Int = PRIORITY
    override val source: LyricsSource = LyricsSource.EMBEDDED_TAG
    override val requiresNetwork: Boolean = false

    override suspend fun fetch(
        song: Song,
        options: LyricsFetchOptions,
    ): LyricsTrack? {
        val raw = reader.readEmbeddedLyrics(song)?.trim()
        if (raw.isNullOrEmpty()) return null

        return parserRegistry.parse(
            rawText = raw,
            context = LyricsParseContext(
                songId = song.id,
                serverId = song.serverId,
                source = LyricsSource.EMBEDDED_TAG,
                displayTitle = song.title,
                displayArtist = song.displayArtist,
            ),
        )
    }

    companion object {
        const val PRIORITY: Int = 20
    }
}
