package com.amplayer.navidrome.core.lyrics.data

import com.amplayer.navidrome.core.lyrics.parser.LyricsRubyParser
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricRubySpan
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.VoiceAgent
import kotlinx.collections.immutable.toImmutableList
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Compact JSON serializer for normalized [LyricsTrack] payloads stored in Room cache.
 */
object LyricsTrackSerializer {

    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    fun encode(track: LyricsTrack): String {
        val dto = SerializedLyricsTrack(
            source = track.source.name,
            language = track.language,
            displayTitle = track.displayTitle,
            displayArtist = track.displayArtist,
            offsetMs = track.offsetMs,
            isSynced = track.isSynced,
            lines = track.lines.map { it.toDto() },
        )
        return json.encodeToString(SerializedLyricsTrack.serializer(), dto)
    }

    fun decode(
        payload: String,
        songId: String,
        serverId: ServerId,
        userOffsetMs: Long = 0L,
        overrideSource: LyricsSource? = null,
    ): LyricsTrack? = runCatching {
        val dto = json.decodeFromString(SerializedLyricsTrack.serializer(), payload)
        val source = overrideSource
            ?: runCatching { LyricsSource.valueOf(dto.source) }.getOrDefault(LyricsSource.LOCAL_CACHE)
        val decodedLines = LyricsRubyParser.extractTrackFurigana(dto.lines.map { it.toDomain() })
        LyricsTrack(
            songId = songId,
            serverId = serverId,
            lines = decodedLines.toImmutableList(),
            source = source,
            language = dto.language,
            displayTitle = dto.displayTitle,
            displayArtist = dto.displayArtist,
            offsetMs = dto.offsetMs + userOffsetMs,
            isSynced = dto.isSynced,
        )
    }.getOrNull()

    private fun LyricLine.toDto(): SerializedLyricLine = SerializedLyricLine(
        s = startTimeMs,
        e = endTimeMs,
        t = text,
        w = words.map { word ->
            SerializedLyricWord(
                t = word.text,
                s = word.startTimeMs,
                e = word.endTimeMs,
                sp = word.isTrailingSpace,
                rm = word.romanization,
                rb = word.rubySpans.map { SerializedRubySpan(s = it.startIndex, e = it.endIndex, t = it.text) },
            )
        },
        tr = translation,
        rm = romanization,
        a = voiceAgent.name,
        bg = backgroundLines.map { it.toDto() },
        rb = rubySpans.map { SerializedRubySpan(s = it.startIndex, e = it.endIndex, t = it.text) },
    )

    private fun SerializedLyricLine.toDomain(): LyricLine {
        val safeStart = s.coerceAtLeast(0L)
        val safeEnd = e?.coerceAtLeast(safeStart)
        return LyricLine(
            startTimeMs = safeStart,
            endTimeMs = safeEnd,
            text = t,
            words = w.map { word ->
                val ws = word.s.coerceAtLeast(0L)
                LyricWord(
                    text = word.t,
                    startTimeMs = ws,
                    endTimeMs = word.e.coerceAtLeast(ws),
                    isTrailingSpace = word.sp,
                    romanization = word.rm?.trim()?.takeIf { it.isNotEmpty() },
                    rubySpans = word.rb.toValidRubySpans(word.t.length),
                )
            }.toImmutableList(),
            translation = tr,
            romanization = rm,
            voiceAgent = runCatching { VoiceAgent.valueOf(a) }.getOrDefault(VoiceAgent.PRIMARY),
            backgroundLines = bg.map { it.toDomain() }.toImmutableList(),
            rubySpans = rb.toValidRubySpans(t.length),
        )
    }

    private fun List<SerializedRubySpan>.toValidRubySpans(textLength: Int) =
        mapNotNull { span ->
            val trimmed = span.t.trim()
            if (span.s >= 0 && span.e > span.s && span.e <= textLength && trimmed.isNotEmpty()) {
                LyricRubySpan(startIndex = span.s, endIndex = span.e, text = trimmed)
            } else {
                null
            }
        }.toImmutableList()
}

@Serializable
private data class SerializedLyricsTrack(
    val source: String = LyricsSource.LOCAL_CACHE.name,
    val language: String? = null,
    val displayTitle: String? = null,
    val displayArtist: String? = null,
    val offsetMs: Long = 0L,
    val isSynced: Boolean = false,
    val lines: List<SerializedLyricLine> = emptyList(),
)

@Serializable
private data class SerializedLyricLine(
    val s: Long,
    val e: Long? = null,
    val t: String = "",
    val w: List<SerializedLyricWord> = emptyList(),
    val tr: String? = null,
    val rm: String? = null,
    val a: String = VoiceAgent.PRIMARY.name,
    val bg: List<SerializedLyricLine> = emptyList(),
    val rb: List<SerializedRubySpan> = emptyList(),
)

@Serializable
private data class SerializedLyricWord(
    val t: String,
    val s: Long,
    val e: Long,
    val sp: Boolean = false,
    val rm: String? = null,
    val rb: List<SerializedRubySpan> = emptyList(),
)

@Serializable
private data class SerializedRubySpan(
    val s: Int,
    val e: Int,
    val t: String,
)
