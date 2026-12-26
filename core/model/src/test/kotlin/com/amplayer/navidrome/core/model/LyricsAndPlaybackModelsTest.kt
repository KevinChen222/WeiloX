package com.amplayer.navidrome.core.model

import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsAndPlaybackModelsTest {

    private val serverId = ServerId("srv-main")

    @Test
    fun lyricsTrackBinarySearchRespectsTimestampsAndOffset() {
        val track = LyricsTrack(
            songId = "song-1",
            serverId = serverId,
            source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
            language = "en",
            offsetMs = 200L,
            isSynced = true,
            lines = persistentListOf(
                LyricLine(
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    text = "Hello world",
                    words = persistentListOf(
                        LyricWord(text = "Hello", startTimeMs = 1_000L, endTimeMs = 1_800L, isTrailingSpace = true),
                        LyricWord(text = "world", startTimeMs = 1_800L, endTimeMs = 3_000L),
                    ),
                    translation = "你好世界",
                    voiceAgent = VoiceAgent.PRIMARY,
                ),
                LyricLine(
                    startTimeMs = 4_000L,
                    endTimeMs = 6_000L,
                    text = "",
                    voiceAgent = VoiceAgent.PRIMARY,
                ),
                LyricLine(
                    startTimeMs = 6_500L,
                    endTimeMs = 9_000L,
                    text = "Answer back",
                    voiceAgent = VoiceAgent.SECONDARY,
                ),
            ),
        )

        assertTrue(track.isWordByWord)
        assertTrue(track.hasDuet)
        assertTrue(track.hasTranslation)
        assertFalse(track.hasRomanization)
        assertTrue(track.lines[1].isInterlude)
        assertEquals(800L, track.lines[0].words[0].durationMs)

        // Because offsetMs = +200ms, playback position 799ms -> adjusted 999ms (< 1000ms)
        assertEquals(-1, track.activeLineIndexAt(799L))
        // Playback position 800ms -> adjusted 1000ms (exact start of line 0)
        assertEquals(0, track.activeLineIndexAt(800L))
        // Playback position 3_800ms -> adjusted 4_000ms (interlude line 1)
        assertEquals(1, track.activeLineIndexAt(3_800L))
        // Playback position 8_000ms -> adjusted 8_200ms (duet line 2)
        assertEquals(2, track.activeLineIndexAt(8_000L))

        val unsynced = track.copy(isSynced = false)
        assertEquals(-1, unsynced.activeLineIndexAt(5_000L))
    }

    @Test
    fun lyricWordAndLineRejectInvertedTimestamps() {
        assertThrows(IllegalArgumentException::class.java) {
            LyricWord(text = "Bad", startTimeMs = 2_000L, endTimeMs = 1_500L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LyricLine(startTimeMs = 3_000L, endTimeMs = 2_999L, text = "Inverted")
        }
    }

    @Test
    fun lyricRubySpanValidationAndTrackRomanizationDetection() {
        assertThrows(IllegalArgumentException::class.java) {
            LyricRubySpan(startIndex = -1, endIndex = 1, text = "a")
        }
        assertThrows(IllegalArgumentException::class.java) {
            LyricRubySpan(startIndex = 2, endIndex = 2, text = "a")
        }
        assertThrows(IllegalArgumentException::class.java) {
            LyricRubySpan(startIndex = 0, endIndex = 1, text = "   ")
        }

        val furiganaOnlyLine = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 2_000L,
            text = "落ちても",
            rubySpans = persistentListOf(LyricRubySpan(0, 1, "お")),
        )
        val furiganaOnlyTrack = LyricsTrack(
            songId = "song-furi",
            serverId = serverId,
            source = LyricsSource.PLUGIN,
            isSynced = true,
            lines = persistentListOf(furiganaOnlyLine),
        )
        assertTrue(furiganaOnlyLine.hasInlineRuby)
        assertFalse(furiganaOnlyLine.hasWordRomanization)
        assertFalse(furiganaOnlyTrack.hasRomanization)

        val wordRomanLine = LyricLine(
            startTimeMs = 1_000L,
            endTimeMs = 2_000L,
            text = "你好",
            words = persistentListOf(
                LyricWord("你", 1_000L, 1_500L, romanization = "nei5"),
                LyricWord("好", 1_500L, 2_000L, romanization = "hou2"),
            ),
        )
        val wordRomanTrack = LyricsTrack(
            songId = "song-jyut",
            serverId = serverId,
            source = LyricsSource.PLUGIN,
            isSynced = true,
            lines = persistentListOf(wordRomanLine),
        )
        assertTrue(wordRomanLine.hasWordRomanization)
        assertTrue(wordRomanTrack.hasRomanization)
    }

    @Test
    fun playbackQueueSnapshotPartitionsDualTierSectionsAndReplayGainPreference() {
        assertEquals(RepeatMode.ALL, RepeatMode.OFF.next())
        assertEquals(RepeatMode.ONE, RepeatMode.ALL.next())
        assertEquals(RepeatMode.OFF, RepeatMode.ONE.next())

        val songA = Song(id = "s-a", serverId = serverId, title = "Track 1", displayArtist = "Artist")
        val songB = Song(id = "s-b", serverId = serverId, title = "Track 2", displayArtist = "Artist")

        val snapshot = PlaybackQueueSnapshot(
            items = persistentListOf(
                PlaybackQueueItem("q-1", songA, QueueSection.CURRENT, originalIndex = 0),
                PlaybackQueueItem("q-2", songB, QueueSection.UP_NEXT_PRIORITY, originalIndex = 1),
                PlaybackQueueItem("q-3", songA, QueueSection.CONTINUATION, originalIndex = 2),
                PlaybackQueueItem("q-4", songB, QueueSection.AUTOPLAY, originalIndex = 3),
            ),
            currentIndex = 0,
            positionMs = 42_000L,
            repeatMode = RepeatMode.ALL,
            isShuffleEnabled = false,
            isAutoplayEnabled = true,
            sourceContext = QueueSourceContext(
                title = "Dark Side of the Moon",
                type = QueueSourceType.ALBUM,
                sourceId = "alb-dsotm",
            ),
        )

        assertEquals("q-1", snapshot.currentItem?.queueItemId)
        assertEquals(1, snapshot.priorityUpNextItems.size)
        assertEquals(1, snapshot.continuationItems.size)
        assertEquals(1, snapshot.autoplayItems.size)
        assertTrue(snapshot.preferAlbumReplayGain)

        val shuffled = snapshot.copy(isShuffleEnabled = true)
        assertFalse(shuffled.preferAlbumReplayGain)

        assertThrows(IllegalArgumentException::class.java) {
            snapshot.copy(currentIndex = 4)
        }
    }

    @Test
    fun crossfadeModeParsesWireKeysAndLegacyDurationCompatibly() {
        assertEquals(CrossfadeMode.OFF, CrossfadeMode.fromWireKey("off"))
        assertEquals(CrossfadeMode.FIXED, CrossfadeMode.fromWireKey("FIXED"))
        assertEquals(CrossfadeMode.AUTOMIX, CrossfadeMode.fromWireKey(" automix "))
        assertEquals(null, CrossfadeMode.fromWireKey("unknown"))
        assertEquals(null, CrossfadeMode.fromWireKey(""))
        assertEquals(CrossfadeMode.OFF, CrossfadeMode.fromLegacyDurationSec(0))
        assertEquals(CrossfadeMode.FIXED, CrossfadeMode.fromLegacyDurationSec(5))
    }
}
