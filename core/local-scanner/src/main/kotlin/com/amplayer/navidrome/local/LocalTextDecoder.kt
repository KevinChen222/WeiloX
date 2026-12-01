package com.amplayer.navidrome.local

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/** Decodes local sidecars and legacy tag bytes before any platform extractor can replace them. */
object LocalTextDecoder {
    fun decodePlaylist(
        bytes: ByteArray,
        fileName: String,
        tagEncoding: String = "AUTO",
        m3uAlwaysUtf8: Boolean = false,
    ): String = if (fileName.endsWith(".m3u8", ignoreCase = true) || m3uAlwaysUtf8) {
        String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
    } else {
        decodeCue(bytes, tagEncoding)
    }

    fun decodeCue(bytes: ByteArray, tagEncoding: String = "AUTO"): String =
        decoding(tagEncoding).decode(bytes)

    internal fun decoding(tagEncoding: String): LegacyTextDecoding =
        LegacyTextDecoding(charsetOrNull(tagEncoding.trim()))
}

internal class LegacyTextDecoding(private val explicitCharset: Charset?) {
    fun declaredUtf8(bytes: ByteArray): String =
        strictDecode(bytes, Charsets.UTF_8)?.removePrefix("\uFEFF") ?: decode(bytes)

    fun decode(bytes: ByteArray): String {
        detectBom(bytes)?.let { (charset, length) ->
            return String(bytes, length, bytes.size - length, charset)
        }
        explicitCharset?.let { return String(bytes, it) }
        if (bytes.all { it >= 0 }) return String(bytes, Charsets.US_ASCII)
        strictDecode(bytes, Charsets.UTF_8)?.let { return it }

        // Short tags cannot always distinguish Big5 from GB18030, or Latin from Cyrillic.
        // Prefer strict decodes with positive script evidence and keep a stable fallback.
        val sample = if (bytes.size > DETECTION_BYTES) bytes.copyOf(DETECTION_BYTES) else bytes
        val best = LEGACY_CANDIDATES.mapNotNull { candidate ->
            // The sample may end inside a multibyte character. Retry without the last few bytes.
            val decoded = strictDecode(sample, candidate.charset) ?: if (sample === bytes) {
                null
            } else {
                (1..3).firstNotNullOfOrNull { tail ->
                    strictDecode(sample, candidate.charset, sample.size - tail)
                }
            } ?: return@mapNotNull null
            val score = candidate.score(decoded)
            if (score > 0) candidate.charset to score else null
        }.maxByOrNull { it.second }?.first

        return best?.let { strictDecode(bytes, it) }
            ?: WINDOWS_1252?.let { strictDecode(bytes, it) }
            ?: String(bytes, Charsets.ISO_8859_1)
    }
}

internal fun sanitizeDecodedTag(text: String): String? {
    if (text.any { it == '\uFFFD' || (it.isISOControl() && it !in "\u0000\t\r\n") }) return null
    return LocalAudioTagParser.sanitizeTagText(text)
}

private const val DETECTION_BYTES = 8_192
private val WINDOWS_1252 = charsetOrNull("windows-1252")
private val UTF32_BE = charsetOrNull("UTF-32BE")
private val UTF32_LE = charsetOrNull("UTF-32LE")

private fun charsetOrNull(name: String): Charset? = runCatching { Charset.forName(name) }.getOrNull()

private fun detectBom(bytes: ByteArray): Pair<Charset, Int>? {
    fun startsWith(vararg prefix: Int): Boolean = bytes.size >= prefix.size &&
        prefix.indices.all { (bytes[it].toInt() and 0xFF) == prefix[it] }

    return when {
        UTF32_BE != null && startsWith(0, 0, 0xFE, 0xFF) -> UTF32_BE to 4
        UTF32_LE != null && startsWith(0xFF, 0xFE, 0, 0) -> UTF32_LE to 4
        startsWith(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8 to 3
        startsWith(0xFE, 0xFF) -> Charsets.UTF_16BE to 2
        startsWith(0xFF, 0xFE) -> Charsets.UTF_16LE to 2
        else -> null
    }
}

private fun strictDecode(bytes: ByteArray, charset: Charset, length: Int = bytes.size): String? = try {
    charset.newDecoder().decode(ByteBuffer.wrap(bytes, 0, length)).toString()
} catch (_: CharacterCodingException) {
    null
}

private class LegacyCandidate(val charset: Charset, val score: (String) -> Int)

private val LEGACY_CANDIDATES = listOfNotNull(
    charsetOrNull("GB18030")?.let { LegacyCandidate(it) { text -> cjkScore(text, false) } },
    charsetOrNull("Big5")?.let { LegacyCandidate(it) { text -> cjkScore(text, true) } },
    charsetOrNull("Shift_JIS")?.let { LegacyCandidate(it, ::japaneseScore) },
    charsetOrNull("windows-1251")?.let { LegacyCandidate(it, ::cyrillicScore) },
)

private fun isHan(ch: Char): Boolean = ch in '\u3400'..'\u4DBF' || ch in '\u4E00'..'\u9FFF'

// A short frequency list helps distinguish plausible text from rare Han characters when both
// Chinese encodings accept the same bytes. Shared characters count for either encoding.
private const val COMMON_HAN = "的一是在了我不人有他這这个中大來来上国國個到說说們们為为子和你地出道也時时年得就那要下以生會会自著着去之過过家學学對对可她里後后小心多天而能好都然沒没日於于起還还發发成事只作當当想看文無无開开手十用主行方又如前所本見见經经情意明長长回眼實实問问力點点心愛爱夢梦樂乐音曲歌唱夜海風风月光星雨春花雪夏秋冬白黑山水東东西南北安靜静影世只知紅红灣湾臺台驚惊黃黄金色華华龍龙語语聲声別别離离記记憶忆灣聽听專专輯辑測测試试標标籤签題题藝術艺术故鄉乡龍龙周杰倫伦晴無时中文歌曲凱凯薛張张陳陈劉刘體体東京京國国語语圖图龍龙"
private const val HAN_TRADITIONAL = "這來國個說們為時會過學對後沒於還發當無開見經長實問點愛夢樂風東靜紅灣臺驚黃華龍語聲別離記憶聽專輯測試標籤題藝鄉倫凱張陳劉體圖繁龍驛"
private const val HAN_SIMPLIFIED = "这来国个说们为时会过学对后没于还发当无开见经长实问点爱梦乐风东静红湾台惊黄华龙语声别离记忆听专辑测试标签题艺乡伦凯张陈刘体图简驿"

private fun cjkScore(text: String, traditional: Boolean): Int {
    var han = 0
    var kana = 0
    var score = 0
    val script = if (traditional) HAN_TRADITIONAL else HAN_SIMPLIFIED
    for (ch in text) {
        when {
            isHan(ch) -> {
                han++
                score += if (ch in COMMON_HAN) 4 else 1
                if (ch in script) score += 2
            }
            ch in '\u3041'..'\u30FA' || ch == 'ー' -> {
                kana++
                score += 5
            }
            ch in '\uFF01'..'\uFF60' || ch in '\u3000'..'\u303F' -> Unit
            ch > '\u007F' -> score -= 3
        }
    }
    // Both Chinese charsets include kana, and some GBK tags contain Japanese titles.
    return if (han + kana >= 2 || (han + kana == 1 && score >= 4)) score else 0
}

private fun japaneseScore(text: String): Int {
    var kana = 0
    var han = 0
    var score = 0
    for (ch in text) {
        when {
            ch in '\u3041'..'\u30FA' || ch == 'ー' -> {
                kana++
                score += 5
            }
            isHan(ch) -> {
                han++
                score += if (ch in COMMON_HAN) 4 else 1
            }
            ch in '\uFF61'..'\uFF9F' -> score -= 2
            ch > '\u007F' && ch !in '\u3000'..'\u303F' -> score -= 3
        }
    }
    return if (kana > 0 || han >= 2) score else 0
}

private val CYRILLIC_WORD = Regex("[А-Яа-яЁёІіЇїЄєҐґ]+")
private val CYRILLIC_BIGRAM = Regex("ст|но|ен|то|на|ов|ни|ра|во|ко|ро|по|ре|пр|ри|ос|ал|ли|от|го|ер|ве|ив|ет|ая|ый|ль|нь|юб|ую|ёт|ия|ся|ын|му|уз|зы|ык")

private fun cyrillicScore(text: String): Int {
    // A run with vowels plus common letter pairs is stronger evidence than isolated high bytes.
    return CYRILLIC_WORD.findAll(text).sumOf { match ->
        val word = match.value.lowercase()
        val vowels = word.count { it in "аеёиоуыэюяіїє" }
        val pairs = CYRILLIC_BIGRAM.findAll(word).count()
        if (word.length >= 3 && vowels in 1 until word.length && pairs > 0) word.length + pairs * 3 else 0
    }
}
