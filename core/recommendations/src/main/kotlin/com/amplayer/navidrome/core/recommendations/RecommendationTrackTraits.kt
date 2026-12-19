package com.amplayer.navidrome.core.recommendations

import com.amplayer.navidrome.core.model.Song
import java.text.Normalizer
import java.util.Locale

/**
 * Metadata-derived track traits shared by [DailyRecommendationRanker] and offline evaluation.
 *
 * Version variants (remix, live, instrumental/karaoke, spoken voice-over) are excluded from
 * discovery slots. Style categories are pseudo-genre keys that let dislike and skip feedback
 * accumulate on broad content types whose tags are inconsistent or missing.
 */
object RecommendationTrackTraits {
    const val CATEGORY_UNLABELED = "cat:unlabeled"
    const val CATEGORY_CLASSICAL = "cat:classical"
    const val CATEGORY_SOUNDTRACK = "cat:soundtrack"

    private val BRACKET_SEGMENT = Regex("""[(\[（【「『〔<＜]([^)\]）】」』〕>＞]*)[)\]）】」』〕>＞]""")
    private val TRAILING_DASH_SEGMENT = Regex("""\s[-–—~～]\s(.+)$""")

    /** Tokens that mark a non-original version when they appear in a title's qualifier segment. */
    private val VARIANT_SEGMENT_TOKENS = listOf(
        "live", "remix", "mix", "instrumental", "off vocal", "demo", "orchestra version", "orchestral version", "off-vocal", "karaoke",
        "backing track", "voice-over", "voice over", "voiceover", "narration", "spoken", "commentary",
        "interview", "现场", "現場", "伴奏", "纯音乐", "純音樂", "オリジナル・カラオケ", "カラオケ",
        "インスト", "旁白", "ライブ", "ライヴ", "演唱会", "演唱會",
    )

    // ASCII tokens match whole words only ("live" must not match "deliver"); CJK tokens match substrings.
    private val VARIANT_SEGMENT_REGEX: Regex = run {
        val (asciiTokens, nonAsciiTokens) = (VARIANT_SEGMENT_TOKENS + "inst")
            .partition { token -> token.all { it.code < 128 } }
        val asciiBranch = """(?:^|[^a-z])(?:""" +
            asciiTokens.sortedByDescending { it.length }.joinToString("|", transform = Regex::escape) +
            """)(?:[^a-z]|$)"""
        val nonAsciiBranch = nonAsciiTokens
            .sortedByDescending { it.length }
            .joinToString("|", transform = Regex::escape)
        Regex("(?:$asciiBranch)|(?:$nonAsciiBranch)")
    }

    /** Tokens that mark a variant anywhere in the title. */
    private val VARIANT_TITLE_TOKENS = listOf("remix", "voice-over", "voiceover", "karaoke", "off vocal", "interview")

    private val OST_WORD = Regex("""(^|[^a-z])ost([^a-z]|$)""")
    private val LIVE_ALBUM = Regex("""(^live\s(at|from|in|on)\b)|(\slive$)|(\(live\))|(\[live\])|unplugged|演唱会|演唱會|音乐会|コンサート|ライブ|ライヴ""")

    private val CLASSICAL_TOKENS = listOf(
        "classical", "symphony", "concerto", "opera", "sonata", "baroque",
        "古典", "交响", "交響", "协奏", "協奏", "奏鸣", "室内乐", "歌剧", "歌劇", "クラシック",
    )

    private val SOUNDTRACK_GENRE_TOKENS = listOf(
        "soundtrack", "score", "anime", "game", "film", "原声", "原聲", "影视", "动漫", "動漫",
        "アニメ", "サウンドトラック", "ゲーム", "映画", "サントラ", "音乐剧", "musical",
    )

    private val SOUNDTRACK_ALBUM_TOKENS = listOf(
        "soundtrack", "original score", "o.s.t", "game music", "サウンドトラック", "サントラ",
        "アニメ", "キャラクターソング", "キャラソン", "ドラマcd", "原声", "原聲", "配乐", "配樂",
    )

    fun isVersionVariant(song: Song): Boolean {
        val title = normalize(song.title)
        if (VARIANT_TITLE_TOKENS.any { it in title }) return true
        val segments = qualifierSegments(title) + listOfNotNull(song.releaseVersion?.let(::normalize))
        if (segments.any { segment -> VARIANT_SEGMENT_REGEX.containsMatchIn(segment) }) {
            return true
        }
        val album = normalize(song.albumTitle.orEmpty())
        return album.isNotEmpty() && LIVE_ALBUM.containsMatchIn(album)
    }

    /** Pseudo-genre category keys for [song]; empty for ordinary tagged songs. */
    fun categoryKeys(song: Song, resolvedYear: Int?): Set<String> {
        val genres = song.genres.map(::normalize).filter(String::isNotEmpty)
        val album = normalize(song.albumTitle.orEmpty())
        val keys = LinkedHashSet<String>(2)
        if (genres.isEmpty() && resolvedYear == null) keys += CATEGORY_UNLABELED
        if (genres.any { genre -> CLASSICAL_TOKENS.any { it in genre } }) keys += CATEGORY_CLASSICAL
        if (genres.any { genre -> SOUNDTRACK_GENRE_TOKENS.any { it in genre } || OST_WORD.containsMatchIn(genre) } ||
            SOUNDTRACK_ALBUM_TOKENS.any { it in album } || OST_WORD.containsMatchIn(album)
        ) {
            keys += CATEGORY_SOUNDTRACK
        }
        return keys
    }

    private fun qualifierSegments(title: String): List<String> = buildList {
        BRACKET_SEGMENT.findAll(title).forEach { add(it.groups[1]?.value.orEmpty()) }
        TRAILING_DASH_SEGMENT.find(title)?.let { add(it.groups[1]?.value.orEmpty()) }
    }

    const val LANGUAGE_JAPANESE = "ja"
    const val LANGUAGE_CHINESE = "zh"
    const val LANGUAGE_KOREAN = "ko"
    const val LANGUAGE_LATIN = "en"

    private val JAPANESE_GENRE_TOKENS = listOf("j-pop", "jpop", "j-rock", "ポップ", "ロック", "アニメ", "歌謡", "演歌", "アイドル")

    /**
     * Script-based language guess from title, artist and genre: Japanese when kana or a Japanese
     * genre tag is present, Korean for Hangul, Chinese for other CJK ideographs, and [LANGUAGE_LATIN]
     * when every letter is Latin script. Returns null when nothing can be inferred.
     */
    fun languageKey(song: Song): String? {
        val genres = song.genres.map(::normalize)
        if (genres.any { genre -> JAPANESE_GENRE_TOKENS.any { it in genre } }) return LANGUAGE_JAPANESE
        val text = song.title + " " + song.displayArtist
        var latin = 0
        var ideograph = false
        var hangul = false
        for (char in text) {
            when (Character.UnicodeScript.of(char.code)) {
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> return LANGUAGE_JAPANESE
                Character.UnicodeScript.HANGUL -> hangul = true
                Character.UnicodeScript.HAN -> ideograph = true
                Character.UnicodeScript.LATIN -> latin++
                else -> Unit
            }
        }
        return when {
            hangul -> LANGUAGE_KOREAN
            ideograph -> LANGUAGE_CHINESE
            latin > 0 -> LANGUAGE_LATIN
            else -> null
        }
    }

    private fun normalize(value: String): String {
        if (value.isEmpty()) return ""
        val nfkc = if (isPureAscii(value)) value else Normalizer.normalize(value, Normalizer.Form.NFKC)
        return nfkc.trim().lowercase(Locale.ROOT)
    }

    private fun isPureAscii(value: String): Boolean {
        for (i in 0 until value.length) {
            if (value[i].code >= 0x80) return false
        }
        return true
    }
}
