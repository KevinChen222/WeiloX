package com.amplayer.navidrome.core.mediacontainer

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

internal data class SacdMasterTextFields(
    val albumTitle: String? = null,
    val albumArtist: String? = null,
    val albumPublisher: String? = null,
    val albumCopyright: String? = null,
    val discTitle: String? = null,
    val discArtist: String? = null,
    val discPublisher: String? = null,
    val discCopyright: String? = null,
)

internal data class SacdTrackTextFields(
    val title: String? = null,
    val performer: String? = null,
    val songwriter: String? = null,
    val composer: String? = null,
    val arranger: String? = null,
    val message: String? = null,
    val extraMessage: String? = null,
)

/**
 * Pure-JVM Scarlet Book SACD text, character-set, and genre table decoder supporting
 * ISO-646/ASCII, ISO-8859-1, Shift-JIS, EUC-KR, GBK, Big5, and UTF-8.
 */
internal object SacdIsoTextDecoder {

    private const val MAGIC_MASTER_TEXT = "SACDText"
    private const val MAGIC_TTXT = "SACDTTxt"

    private val SCARLET_BOOK_GENRES: List<String?> = listOf(
        null, "Not Defined", "Adult Contemporary", "Alternative Rock", "Children's Music",
        "Classical", "Contemporary Christian", "Country", "Dance", "Easy Listening",
        "Erotic", "Folk", "Gospel", "Hip Hop", "Jazz", "Latin", "Musical", "New Age",
        "Opera", "Operetta", "Pop Music", "RAP", "Reggae", "Rock Music", "Rhythm & Blues",
        "Sound Effects", "Sound Track", "Spoken Word", "World Music", "Blues",
    )

    fun parseMasterTextSector(sector: ByteArray?, charsetCode: Int): SacdMasterTextFields {
        if (sector == null || sector.size < 0x28) return SacdMasterTextFields()
        val id = String(sector, 0, 8, Charsets.ISO_8859_1)
        if (id != MAGIC_MASTER_TEXT && id != MAGIC_TTXT) return SacdMasterTextFields()
        return SacdMasterTextFields(
            albumTitle = readIndexedNulString(sector, readU16BE(sector, 0x10), charsetCode),
            albumArtist = readIndexedNulString(sector, readU16BE(sector, 0x12), charsetCode),
            albumPublisher = readIndexedNulString(sector, readU16BE(sector, 0x14), charsetCode),
            albumCopyright = readIndexedNulString(sector, readU16BE(sector, 0x16), charsetCode),
            discTitle = readIndexedNulString(sector, readU16BE(sector, 0x20), charsetCode),
            discArtist = readIndexedNulString(sector, readU16BE(sector, 0x22), charsetCode),
            discPublisher = readIndexedNulString(sector, readU16BE(sector, 0x24), charsetCode),
            discCopyright = readIndexedNulString(sector, readU16BE(sector, 0x26), charsetCode),
        )
    }

    fun parseTrackTextTable(
        sectors: List<ByteArray>,
        startSectorIdx: Int,
        trackCount: Int,
        charsetCode: Int,
    ): List<SacdTrackTextFields> {
        val endIdx = minOf(sectors.size, startSectorIdx + 8)
        val combined = ByteArray((endIdx - startSectorIdx) * SacdIsoParser.SECTOR_SIZE_2048)
        for (s in startSectorIdx until endIdx) {
            sectors[s].copyInto(combined, (s - startSectorIdx) * SacdIsoParser.SECTOR_SIZE_2048)
        }

        val result = ArrayList<SacdTrackTextFields>(trackCount)
        for (i in 0 until trackCount) {
            val offsetSlot = 0x08 + i * 2
            if (offsetSlot + 2 > combined.size) {
                result += SacdTrackTextFields()
                continue
            }
            val pos = readU16BE(combined, offsetSlot)
            if (pos <= 0 || pos + 1 >= combined.size) {
                result += SacdTrackTextFields()
                continue
            }
            val itemCount = (combined[pos].toInt() and 0xFF).coerceAtMost(16)
            var cursor = pos + 1
            var title: String? = null
            var performer: String? = null
            var songwriter: String? = null
            var composer: String? = null
            var arranger: String? = null
            var message: String? = null
            var extraMessage: String? = null

            repeat(itemCount) {
                if (cursor + 2 >= combined.size) return@repeat
                val itemType = combined[cursor].toInt() and 0xFF
                cursor += 2 // type + reserved byte
                val strStart = cursor
                while (cursor < combined.size && combined[cursor] != 0.toByte()) {
                    cursor++
                }
                val text = decodeTextBytes(combined, strStart, cursor - strStart, charsetCode)
                if (cursor < combined.size && combined[cursor] == 0.toByte()) {
                    cursor++
                }
                when (itemType) {
                    0x01 -> if (title == null) title = text
                    0x02 -> if (performer == null) performer = text
                    0x03 -> if (songwriter == null) songwriter = text
                    0x04 -> if (composer == null) composer = text
                    0x05 -> if (arranger == null) arranger = text
                    0x06 -> if (message == null) message = text
                    0x07 -> if (extraMessage == null) extraMessage = text
                }
            }
            result += SacdTrackTextFields(
                title = title,
                performer = performer,
                songwriter = songwriter,
                composer = composer,
                arranger = arranger,
                message = message,
                extraMessage = extraMessage,
            )
        }
        return result
    }

    fun parseGenreCode(mtoc: ByteArray, offset: Int): String? {
        if (offset + 4 > mtoc.size) return null
        val table = mtoc[offset].toInt() and 0xFF
        val index = readU16BE(mtoc, offset + 2)
        if (table == 0 || index == 0) return null
        return SCARLET_BOOK_GENRES.getOrNull(index)
    }

    fun decodeTextBytes(bytes: ByteArray, offset: Int, length: Int, charsetCode: Int): String? {
        if (length <= 0 || offset < 0 || offset + length > bytes.size) return null
        val decoded = when (charsetCode) {
            3 -> decodeWithCharset(bytes, offset, length, "Shift_JIS")
            4 -> decodeWithCharset(bytes, offset, length, "EUC-KR")
            5 -> decodeWithCharset(bytes, offset, length, "GBK")
            6 -> decodeWithCharset(bytes, offset, length, "Big5")
            else -> decodeStrictUtf8(bytes, offset, length)
                ?: String(bytes, offset, length, Charsets.ISO_8859_1)
        }
        return decoded.replace("\u0000", "").trim().takeIf { it.isNotEmpty() }
    }

    private fun readIndexedNulString(sector: ByteArray, offset: Int, charsetCode: Int): String? {
        if (offset <= 0 || offset >= sector.size) return null
        var end = offset
        while (end < sector.size && sector[end] != 0.toByte()) end++
        return decodeTextBytes(sector, offset, end - offset, charsetCode)
    }

    private fun decodeWithCharset(bytes: ByteArray, offset: Int, length: Int, name: String): String =
        runCatching { String(bytes, offset, length, Charset.forName(name)) }
            .getOrElse { String(bytes, offset, length, Charsets.UTF_8) }

    private fun decodeStrictUtf8(bytes: ByteArray, offset: Int, length: Int): String? = runCatching {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes, offset, length)).toString()
    }.getOrNull()

    private fun readU16BE(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
}
