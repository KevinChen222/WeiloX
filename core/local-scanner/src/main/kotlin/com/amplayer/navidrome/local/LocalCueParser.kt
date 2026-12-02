package com.amplayer.navidrome.local

data class LocalCueSheet(
    val title: String?,
    val performer: String?,
    val genre: String?,
    val year: Int?,
    val files: List<LocalCueFile>,
    val copyright: String? = null,
)

data class LocalCueFile(val reference: String, val tracks: List<LocalCueTrack>)

data class LocalCueTrack(
    val number: Int,
    val isAudio: Boolean,
    val title: String? = null,
    val performer: String? = null,
    val index01Ms: Long? = null,
)

/** Parses CUE directives after the scanner has decoded the file using its configured encoding. */
object LocalCueParser {
    private val fileArgument = Regex("""^(\"[^\"]*\"|.+?)\s+\S+$""")
    private val trackArgument = Regex("""^([0-9]{1,2})\s+(\S+)$""")
    private val indexArgument = Regex("""^01\s+([0-9]{1,8}):([0-9]{2}):([0-9]{2})$""")
    private val command = Regex("""^(\S+)(?:\s+(.*))?$""")

    fun parse(text: String): LocalCueSheet {
        var title: String? = null
        var performer: String? = null
        var genre: String? = null
        var year: Int? = null
        var copyright: String? = null
        val files = mutableListOf<LocalCueFile>()
        var reference: String? = null
        var track: LocalCueTrack? = null
        val tracks = mutableListOf<LocalCueTrack>()
        var inTrack = false
        var index01Seen = false

        fun finishTrack() {
            track?.let(tracks::add)
            track = null
            index01Seen = false
        }

        fun finishFile() {
            finishTrack()
            reference?.let { files += LocalCueFile(it, tracks.toList()) }
            tracks.clear()
            inTrack = false
        }

        for (line in text.removePrefix("\uFEFF").lineSequence()) {
            val parts = command.matchEntire(line.trim()) ?: continue
            val value = parts.groupValues[2]
            when (parts.groupValues[1].uppercase()) {
                "FILE" -> {
                    finishFile()
                    // An invalid FILE must remain visible to the expander so the sheet fails atomically.
                    reference = fileArgument.matchEntire(value)?.groupValues?.get(1)?.cueText().orEmpty()
                }
                "TRACK" -> {
                    finishTrack()
                    inTrack = true
                    val args = trackArgument.matchEntire(value)?.groupValues
                    track = LocalCueTrack(
                        number = args?.get(1)?.toInt() ?: 0,
                        isAudio = args?.get(2).equals("AUDIO", ignoreCase = true),
                    )
                }
                "TITLE" -> if (inTrack) {
                    track = track?.copy(title = value.cueText())
                } else {
                    title = value.cueText()
                }
                "PERFORMER" -> if (inTrack) {
                    track = track?.copy(performer = value.cueText())
                } else {
                    performer = value.cueText()
                }
                "INDEX" -> if (track != null && value.takeWhile { !it.isWhitespace() } == "01") {
                    track = track?.copy(index01Ms = if (index01Seen) null else parseIndex01Ms(value))
                    index01Seen = true
                }
                "REM" -> if (!inTrack) {
                    val remark = command.matchEntire(value) ?: continue
                    val data = remark.groupValues[2].cueText()
                    when (remark.groupValues[1].uppercase()) {
                        "GENRE" -> genre = data
                        "DATE" -> year = data?.take(4)?.toIntOrNull()?.takeIf { it in 1..9999 }
                        "COPYRIGHT" -> copyright = data
                    }
                }
            }
        }
        finishFile()
        return LocalCueSheet(title, performer, genre, year, files, copyright)
    }

    private fun parseIndex01Ms(value: String): Long? {
        val (minutes, seconds, frames) = indexArgument.matchEntire(value)?.destructured ?: return null
        val secondsPart = seconds.toInt().takeIf { it < 60 } ?: return null
        val framesPart = frames.toInt().takeIf { it < 75 } ?: return null
        return (minutes.toLong() * 60 + secondsPart) * 1_000 + framesPart * 1_000 / 75
    }

    private fun String.cueText(): String? = trim().removeSurrounding("\"").trim().ifEmpty { null }
}
