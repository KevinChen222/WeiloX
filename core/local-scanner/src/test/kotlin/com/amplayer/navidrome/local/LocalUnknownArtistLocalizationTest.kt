package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.ServerId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LocalUnknownArtistLocalizationTest {

    @Test
    fun `defaultArtistName resolves English and Chinese by locale`() {
        assertEquals("Unknown Artist", LocalAudioTagParser.defaultArtistName(Locale.US))
        assertEquals("Unknown Artist", LocalAudioTagParser.defaultArtistName(Locale.UK))
        assertEquals("未知艺人", LocalAudioTagParser.defaultArtistName(Locale.SIMPLIFIED_CHINESE))
        assertEquals("未知艺人", LocalAudioTagParser.defaultArtistName(Locale.CHINESE))
    }

    @Test
    fun `untagged local files use English Unknown Artist under en-US locale`() {
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val meta = LocalAudioFileMetadata(
                uriString = "content://local/untagged/song.flac",
                relativeKey = "Justin_Bieber/song.flac",
                displayName = "song.flac",
                parentFolderName = "Justin_Bieber",
                sizeBytes = 1024L,
                lastModifiedMs = 1_700_000_000_000L,
                title = "song",
                artist = null,
                albumArtist = null,
                album = null,
                genre = null,
                year = null,
                trackNumber = null,
                discNumber = null,
                durationMs = 180_000L,
                bitRateKbps = 1000,
                samplingRateHz = 44_100,
                mimeType = "audio/flac",
                hasEmbeddedArtwork = false,
                relativeDir = "Justin_Bieber",
            )
            val built = LocalAudioTagParser.buildLibrary(ServerId("local_folder:test"), listOf(meta))
            val song = built.songs.single()
            assertEquals("Unknown Artist", song.displayArtist)
            assertFalse(song.displayArtist.contains("未知"))
            val album = built.albums.single()
            assertEquals("Unknown Artist", album.displayArtist)
        } finally {
            Locale.setDefault(prev)
        }
    }

    @Test
    fun `cue sheet without performer uses locale default artist name`() {
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val source = LocalAudioFileMetadata(
                uriString = "content://local/cue/image.flac",
                relativeKey = "Album/image.flac",
                displayName = "image.flac",
                parentFolderName = "Album",
                sizeBytes = 2048L,
                lastModifiedMs = 1_700_000_000_000L,
                title = null,
                artist = null,
                albumArtist = null,
                album = null,
                genre = null,
                year = null,
                trackNumber = null,
                discNumber = null,
                durationMs = 300_000L,
                bitRateKbps = 1000,
                samplingRateHz = 44_100,
                mimeType = "audio/flac",
                hasEmbeddedArtwork = false,
                relativeDir = "Album",
            )
            val cueText = """
                TITLE "Untagged CUE"
                FILE "image.flac" WAVE
                  TRACK 01 AUDIO
                    TITLE "Opening"
                    INDEX 01 00:00:00
                  TRACK 02 AUDIO
                    TITLE "Second"
                    INDEX 01 02:30:00
            """.trimIndent()
            val sheet = LocalCueParser.parse(cueText)
            val expansion = LocalCueExpander.expand(
                files = listOf(source),
                cueSheets = listOf(
                    LocalCueInput(
                        relativeKey = "Album/image.cue",
                        relativeDir = "Album",
                        sourceFolderUri = null,
                        sheet = sheet,
                        isEmbedded = false,
                    ),
                ),
            )
            assertEquals(2, expansion.files.size)
            assertEquals("Unknown Artist", expansion.files.first().albumArtist)
        } finally {
            Locale.setDefault(prev)
        }
    }
}
