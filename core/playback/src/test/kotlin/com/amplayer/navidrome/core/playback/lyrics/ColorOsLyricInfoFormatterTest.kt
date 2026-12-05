package com.amplayer.navidrome.core.playback.lyrics

import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricWord
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorOsLyricInfoFormatterTest {

    private fun testSong(
        id: String = "song-42",
        title: String = "Thriller",
        artist: String = "Michael Jackson",
        serverId: String = "srv-1",
    ): Song = Song(
        id = id,
        serverId = ServerId(serverId),
        title = title,
        displayArtist = artist,
        durationMs = 357_000L,
    )

    @Test
    fun format_syncedTrack_producesValidColorOsLyricInfoJson() {
        val song = testSong()
        val track = LyricsTrack(
            songId = "song-42",
            serverId = song.serverId,
            source = LyricsSource.LRCLIB,
            lines = persistentListOf(
                LyricLine(startTimeMs = 1_000L, text = "It's close to midnight"),
                LyricLine(startTimeMs = 65_250L, text = "And something evil's lurking in the dark"),
            ),
            isSynced = true,
        )

        val json = ColorOsLyricInfoFormatter.format(song, track)

        assertEquals(
            "{\"songName\":\"Thriller\",\"artist\":\"Michael Jackson\",\"songId\":\"srv-1:song-42\"," +
                "\"lyricType\":0,\"noLyric\":false," +
                "\"lyric\":\"[00:01.000]It's close to midnight\\n[01:05.250]And something evil's lurking in the dark\\n\"}",
            json,
        )
    }

    @Test
    fun format_appliesPositiveAndNegativeTrackOffsetWithZeroClamping() {
        val song = testSong()
        val positiveOffsetTrack = LyricsTrack(
            songId = "song-42",
            serverId = song.serverId,
            source = LyricsSource.EMBEDDED_TAG,
            lines = persistentListOf(
                LyricLine(startTimeMs = 300L, text = "Early"),
                LyricLine(startTimeMs = 10_000L, text = "Middle"),
            ),
            offsetMs = 500L,
            isSynced = true,
        )
        val positiveJson = ColorOsLyricInfoFormatter.format(song, positiveOffsetTrack)
        assertNotNull(positiveJson)
        assertTrue(positiveJson!!.contains("[00:00.000]Early\\n[00:09.500]Middle\\n"))

        val negativeOffsetTrack = positiveOffsetTrack.copy(offsetMs = -750L)
        val negativeJson = ColorOsLyricInfoFormatter.format(song, negativeOffsetTrack)
        assertNotNull(negativeJson)
        assertTrue(negativeJson!!.contains("[00:01.050]Early\\n[00:10.750]Middle\\n"))
    }

    @Test
    fun format_filtersInterludesBlankLinesAndUnsyncedTracks() {
        val song = testSong()
        val unsynced = LyricsTrack(
            songId = "song-42",
            serverId = song.serverId,
            source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
            lines = persistentListOf(LyricLine(startTimeMs = 0L, text = "Plain text")),
            isSynced = false,
        )
        assertNull(ColorOsLyricInfoFormatter.format(song, unsynced))
        assertNull(ColorOsLyricInfoFormatter.format(song, null))

        val onlyInterludes = LyricsTrack(
            songId = "song-42",
            serverId = song.serverId,
            source = LyricsSource.AMLL_TTML_DB,
            lines = persistentListOf(
                LyricLine(startTimeMs = 1_000L, endTimeMs = 4_000L, text = ""),
                LyricLine(startTimeMs = 2_000L, text = "   "),
            ),
            isSynced = true,
        )
        assertNull(ColorOsLyricInfoFormatter.format(song, onlyInterludes))

        val mixed = onlyInterludes.copy(
            lines = persistentListOf(
                LyricLine(startTimeMs = 1_000L, endTimeMs = 4_000L, text = ""),
                LyricLine(startTimeMs = 5_000L, text = "  Line\nwith\tbreaks  "),
                LyricLine(startTimeMs = 9_000L, text = ""),
            ),
        )
        val json = ColorOsLyricInfoFormatter.format(song, mixed)
        assertNotNull(json)
        assertTrue(json!!.contains("\"lyric\":\"[00:05.000]Line with breaks\\n\""))
    }

    @Test
    fun format_escapesJsonSpecialCharsAndControlCharacters() {
        val song = testSong(
            title = "Say \"Hi\" \\ \u0007",
            artist = "A\tB\nC",
        )
        val track = LyricsTrack(
            songId = song.id,
            serverId = song.serverId,
            source = LyricsSource.LRCLIB,
            lines = persistentListOf(
                LyricLine(startTimeMs = 12_345L, text = "\"Quoted\" \\ 歌词 🎵"),
            ),
            isSynced = true,
        )

        val json = ColorOsLyricInfoFormatter.format(song, track)
        assertNotNull(json)
        assertTrue(json!!.contains("\"songName\":\"Say \\\"Hi\\\" \\\\ \\u0007\""))
        assertTrue(json.contains("\"artist\":\"A\\tB\\nC\""))
        assertTrue(json.contains("[00:12.345]\\\"Quoted\\\" \\\\ 歌词 🎵\\n"))
    }

    @Test
    fun format_enforcesUtf8ByteBudgetWithoutTruncatingJson() {
        val song = testSong()
        val lines = (0 until 200).map { i ->
            LyricLine(startTimeMs = i * 1_000L, text = "这是一行较长的中文歌词用于测试字节上限_$i")
        }.toImmutableList()
        val track = LyricsTrack(
            songId = "song-42",
            serverId = song.serverId,
            source = LyricsSource.LRCLIB,
            lines = lines,
            isSynced = true,
        )

        val cap = 320
        val json = ColorOsLyricInfoFormatter.format(song, track, maxPayloadUtf8Bytes = cap)
        assertNotNull(json)
        assertTrue("Payload must stay within UTF-8 cap", json!!.toByteArray(Charsets.UTF_8).size <= cap)
        assertTrue("Payload must remain closed JSON", json.startsWith("{\"songName\":") && json.endsWith("\"}"))
        assertTrue(json.contains("[00:00.000]"))
    }

    @Test
    fun formatNoLyric_setsNoLyricTrueAndEmptyLyricString() {
        val json = ColorOsLyricInfoFormatter.formatNoLyric(testSong())
        assertEquals(
            "{\"songName\":\"Thriller\",\"artist\":\"Michael Jackson\",\"songId\":\"srv-1:song-42\"," +
                "\"lyricType\":0,\"noLyric\":true,\"lyric\":\"\"}",
            json,
        )

        val overriddenNoLyric = ColorOsLyricInfoFormatter.formatNoLyric(testSong(), artistOverride = "Live Lyric")
        assertTrue(overriddenNoLyric.contains("\"artist\":\"Live Lyric\""))
    }

    @Test
    fun format_artistOverrideReplacesJsonArtistAndRevertsWhenNullOrBlank() {
        val song = testSong()
        val track = LyricsTrack(
            songId = song.id,
            serverId = song.serverId,
            source = LyricsSource.LRCLIB,
            lines = persistentListOf(LyricLine(startTimeMs = 1_000L, text = "It's close to midnight")),
            isSynced = true,
        )

        val overridden = ColorOsLyricInfoFormatter.format(
            song = song,
            track = track,
            artistOverride = "It's close to midnight",
            revision = 10_002,
        )!!
        assertTrue(overridden.contains("\"artist\":\"It's close to midnight\""))
        assertTrue(overridden.contains("\"songId\":\"srv-1:song-42#10002\""))
        assertTrue(overridden.contains("\"songName\":\"Thriller\""))

        val reverted = ColorOsLyricInfoFormatter.format(
            song = song,
            track = track,
            artistOverride = null,
            revision = 10_003,
        )!!
        assertTrue(reverted.contains("\"artist\":\"Michael Jackson\""))
        assertTrue(reverted.contains("\"songId\":\"srv-1:song-42#10003\""))

        val revNoLyric = ColorOsLyricInfoFormatter.formatNoLyric(song, revision = 10_004)
        assertTrue(revNoLyric.contains("\"songId\":\"srv-1:song-42#10004\""))
        assertTrue(revNoLyric.contains("\"noLyric\":true"))
    }

    @Test
    fun format_includesTranslationAndWordTimedRawLyricWhenAvailableAndNeverFabricatesWords() {
        val song = testSong()
        val lineOnlyWithTranslation = LyricsTrack(
            songId = song.id,
            serverId = song.serverId,
            source = LyricsSource.LRCLIB,
            lines = persistentListOf(
                LyricLine(
                    startTimeMs = 10_000L,
                    text = "Hello world",
                    translation = "你好世界",
                ),
            ),
            offsetMs = 500L,
            isSynced = true,
        )

        val withTrans = ColorOsLyricInfoFormatter.format(song, lineOnlyWithTranslation, showTranslation = true)!!
        assertTrue(withTrans.contains("\"lyric\":\"[00:09.500]Hello world\\n\""))
        assertTrue(withTrans.contains("\"translationLyric\":\"[00:09.500]你好世界\\n\""))
        assertFalse("Line-only tracks must never fabricate rawLyric", withTrans.contains("\"rawLyric\""))

        val withoutTrans = ColorOsLyricInfoFormatter.format(song, lineOnlyWithTranslation, showTranslation = false)!!
        assertFalse(withoutTrans.contains("\"translationLyric\""))

        val wordSynced = LyricsTrack(
            songId = song.id,
            serverId = song.serverId,
            source = LyricsSource.AMLL_TTML_DB,
            lines = persistentListOf(
                LyricLine(
                    startTimeMs = 10_000L,
                    endTimeMs = 12_800L,
                    text = "First line",
                    words = persistentListOf(
                        LyricWord(text = "First", startTimeMs = 10_000L, endTimeMs = 10_700L, isTrailingSpace = true),
                        LyricWord(text = "line", startTimeMs = 10_700L, endTimeMs = 12_800L),
                    ),
                    translation = "第一行",
                ),
            ),
            offsetMs = 200L,
            isSynced = true,
        )

        val full = ColorOsLyricInfoFormatter.format(song, wordSynced, showTranslation = true)!!
        assertTrue(full.contains("\"lyric\":\"[00:09.800]First line\\n\""))
        assertTrue(full.contains("\"translationLyric\":\"[00:09.800]第一行\\n\""))
        assertTrue(
            full.contains("\"rawLyric\":\"[00:09.800]<00:09.800>First <00:10.500>line<00:12.600>\\n\""),
        )
    }

    @Test
    fun format_budgetPressureDropsRawLyricFirstThenTranslationBeforeTruncatingLyric() {
        val song = testSong()
        val track = LyricsTrack(
            songId = song.id,
            serverId = song.serverId,
            source = LyricsSource.AMLL_TTML_DB,
            lines = persistentListOf(
                LyricLine(
                    startTimeMs = 10_000L,
                    endTimeMs = 13_000L,
                    text = "First line",
                    words = persistentListOf(
                        LyricWord(text = "First", startTimeMs = 10_000L, endTimeMs = 11_000L, isTrailingSpace = true),
                        LyricWord(text = "line", startTimeMs = 11_000L, endTimeMs = 13_000L),
                    ),
                    translation = "第一行翻译",
                ),
            ),
            isSynced = true,
        )

        val fullJson = ColorOsLyricInfoFormatter.format(song, track, showTranslation = true)!!
        val fullBytes = fullJson.toByteArray(Charsets.UTF_8).size
        assertTrue(fullJson.contains("\"translationLyric\"") && fullJson.contains("\"rawLyric\""))

        // Budget slightly smaller than full -> drops rawLyric first, keeps lyric + translationLyric.
        val dropRawCap = fullBytes - 10
        val dropRawJson = ColorOsLyricInfoFormatter.format(song, track, showTranslation = true, maxPayloadUtf8Bytes = dropRawCap)!!
        assertTrue(dropRawJson.toByteArray(Charsets.UTF_8).size <= dropRawCap)
        assertTrue(dropRawJson.contains("\"lyric\":\"[00:10.000]First line\\n\""))
        assertTrue(dropRawJson.contains("\"translationLyric\":\"[00:10.000]第一行翻译\\n\""))
        assertFalse(dropRawJson.contains("\"rawLyric\""))

        // Tighter budget -> drops translationLyric too, keeps complete primary lyric.
        val dropTransCap = dropRawJson.toByteArray(Charsets.UTF_8).size - 10
        val dropTransJson = ColorOsLyricInfoFormatter.format(song, track, showTranslation = true, maxPayloadUtf8Bytes = dropTransCap)!!
        assertTrue(dropTransJson.toByteArray(Charsets.UTF_8).size <= dropTransCap)
        assertTrue(dropTransJson.contains("\"lyric\":\"[00:10.000]First line\\n\""))
        assertFalse(dropTransJson.contains("\"translationLyric\""))
        assertFalse(dropTransJson.contains("\"rawLyric\""))
    }

    @Test
    fun oplusNativeLyricsSupport_requiresApi35AndNonBlankOplusRomProperty() {
        assertTrue(OplusNativeLyricsSupport.isSupported(sdkInt = 37, oplusRomVersion = "V17.0.0"))
        assertTrue(OplusNativeLyricsSupport.isSupported(sdkInt = 35, oplusRomVersion = "V15.0.0"))
        assertFalse(OplusNativeLyricsSupport.isSupported(sdkInt = 34, oplusRomVersion = "V14.0.0"))
        assertFalse(OplusNativeLyricsSupport.isSupported(sdkInt = 36, oplusRomVersion = ""))
        assertFalse(OplusNativeLyricsSupport.isSupported(sdkInt = 36, oplusRomVersion = null))
    }
}
