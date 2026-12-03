package com.amplayer.navidrome.local

data class LocalCueSheet(
    val title: String?,
    val performer: String?,
    val genre: String?,
    val year: Int?,
    val files: List<LocalCueFile>,
    val copyright: String? = null,
    val discId: String? = null,
    val comment: String? = null,
    val recordLabel: String? = null,
    val catalogNumber: String? = null,
    val originalReleaseDate: String? = null,
)

data class LocalCueFile(val reference: String, val tracks: List<LocalCueTrack>)

data class LocalCueTrack(
    val number: Int,
    val isAudio: Boolean,
    val title: String? = null,
    val performer: String? = null,
    val index01Ms: Long? = null,
    val index00Frames75: Long? = null,
    val index01Frames75: Long? = null,
    val pregapFrames75: Long? = null,
    val postgapFrames75: Long? = null,
    val songWriter: String? = null,
    val isrc: String? = null,
)

/**
 * Parses CUE directives using exact 75fps CD-DA integer frames (588 samples/frame at 44.1 kHz)
 * while retaining integer-millisecond fields for Media3 clipping compatibility.
 */
object LocalCueParser {
    const val FRAMES_PER_SECOND: Long = 75L
    const val CD_SAMPLES_PER_FRAME: Long = 588L

    private val fileArgument = Regex("""^(\"[^\"]*\"|.+?)\s+\S+$""")
    private val trackArgument = Regex("""^([0-9]{1,2})\s+(\S+)$""")
    private val msfArgument = Regex("""^([0-9]{1,8}):([0-9]{2}):([0-9]{2})$""")
    private val indexArgument = Regex("""^([0-9]{2})\s+([0-9]{1,8}:[0-9]{2}:[0-9]{2})$""")
    private val command = Regex("""^(\S+)(?:\s+(.*))?$""")

    fun frames75ToMs(frames75: Long): Long = (frames75 * 1_000L) / FRAMES_PER_SECOND

    fun parseFrames75(msf: String): Long? {
        val (minutes, seconds, frames) = msfArgument.matchEntire(msf.trim())?.destructured ?: return null
        val secondsPart = seconds.toInt().takeIf { it < 60 } ?: return null
        val framesPart = frames.toInt().takeIf { it < FRAMES_PER_SECOND } ?: return null
        val mins = minutes.toLongOrNull() ?: return null
        return (mins * 60L + secondsPart.toLong()) * FRAMES_PER_SECOND + framesPart.toLong()
    }

    fun parse(text: String): LocalCueSheet {
        var title: String? = null
        var performer: String? = null
        var genre: String? = null
        var year: Int? = null
        var copyright: String? = null
        var discId: String? = null
        var comment: String? = null
        var recordLabel: String? = null
        var catalogNumber: String? = null
        var originalReleaseDate: String? = null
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
                "SONGWRITER" -> if (inTrack) {
                    track = track?.copy(songWriter = value.cueText())
                }
                "ISRC" -> if (inTrack) {
                    track = track?.copy(isrc = value.cueText())
                }
                "CATALOG" -> if (!inTrack) {
                    catalogNumber = value.cueText()
                }
                "PREGAP" -> if (inTrack && track != null) {
                    val frames = parseFrames75(value)
                    if (frames != null) {
                        track = track?.copy(pregapFrames75 = frames)
                    }
                }
                "POSTGAP" -> if (inTrack && track != null) {
                    val frames = parseFrames75(value)
                    if (frames != null) {
                        track = track?.copy(postgapFrames75 = frames)
                    }
                }
                "INDEX" -> if (track != null) {
                    val match = indexArgument.matchEntire(value.trim()) ?: continue
                    val idxNum = match.groupValues[1]
                    val frames = parseFrames75(match.groupValues[2])
                    when (idxNum) {
                        "00" -> if (frames != null) {
                            track = track?.copy(index00Frames75 = frames)
                        }
                        "01" -> {
                            track = if (index01Seen || frames == null) {
                                track?.copy(index01Ms = null, index01Frames75 = null)
                            } else {
                                track?.copy(
                                    index01Ms = frames75ToMs(frames),
                                    index01Frames75 = frames,
                                )
                            }
                            index01Seen = true
                        }
                    }
                }
                "REM" -> if (!inTrack) {
                    val remark = command.matchEntire(value) ?: continue
                    val data = remark.groupValues[2].cueText() ?: continue
                    when (remark.groupValues[1].uppercase()) {
                        "GENRE" -> genre = data
                        "DATE" -> year = data.take(4).toIntOrNull()?.takeIf { it in 1..9999 }
                        "ORIGINALDATE" -> {
                            originalReleaseDate = data
                            if (year == null) {
                                year = data.take(4).toIntOrNull()?.takeIf { it in 1..9999 }
                            }
                        }
                        "COPYRIGHT" -> copyright = data
                        "DISCID" -> discId = data
                        "COMMENT" -> comment = data
                        "LABEL" -> recordLabel = data
                        "CATALOG", "CATALOGNUMBER" -> if (catalogNumber == null) catalogNumber = data
                    }
                }
            }
        }
        finishFile()
        return LocalCueSheet(
            title = title,
            performer = performer,
            genre = genre,
            year = year,
            files = files,
            copyright = copyright,
            discId = discId,
            comment = comment,
            recordLabel = recordLabel,
            catalogNumber = catalogNumber,
            originalReleaseDate = originalReleaseDate,
        )
    }

    private fun String.cueText(): String? = trim().removeSurrounding("\"").trim().ifEmpty { null }
}
