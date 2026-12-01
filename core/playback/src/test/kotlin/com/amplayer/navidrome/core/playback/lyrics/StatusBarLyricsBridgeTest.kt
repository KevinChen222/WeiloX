package com.amplayer.navidrome.core.playback.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusBarLyricsBridgeTest {

    @Test
    fun disabledByDefault_emitsStrictlyZeroIpcOnAllEvents() {
        val sink = RecordingSink("test_sink")
        val bridge = StatusBarLyricsBridge(listOf(sink))

        assertFalse(bridge.isEnabled.value)

        bridge.onTrackChanged(title = "稻香", artist = "周杰伦")
        bridge.onPlaybackStateChanged(playing = true)
        bridge.updateLiveLyricLine("对这个世界如果你有太多的抱怨")
        bridge.onPlaybackStateChanged(playing = false)
        bridge.onTrackChanged(title = "晴天", artist = "周杰伦")

        assertEquals(0, sink.updates.size)
        assertEquals(0, sink.clearCount)
        assertNull(bridge.lastPublishedLine.value)
    }

    @Test
    fun enabledBridge_updatesDeduplicatesClearsOnPauseTrackChangeAndDisable() {
        val sinkA = RecordingSink("coloros")
        val sinkB = RecordingSink("lyricon")
        val bridge = StatusBarLyricsBridge(listOf(sinkA))
        bridge.registerSink(sinkB)

        bridge.setEnabled(true)
        assertTrue(bridge.isEnabled.value)

        bridge.onTrackChanged(title = "夜曲", artist = "周杰伦")
        bridge.onPlaybackStateChanged(playing = true)
        bridge.updateLiveLyricLine("一群嗜血的蚂蚁被腐肉所吸引")
        // Duplicate line should not spam sinks
        bridge.updateLiveLyricLine("一群嗜血的蚂蚁被腐肉所吸引")

        assertEquals(1, sinkA.updates.size)
        assertEquals(1, sinkB.updates.size)
        assertEquals("一群嗜血的蚂蚁被腐肉所吸引", sinkA.updates[0].lyricLine)
        assertEquals("夜曲", sinkA.updates[0].title)
        assertEquals("周杰伦", sinkA.updates[0].artist)

        // Pause clears immediately
        bridge.onPlaybackStateChanged(playing = false)
        assertEquals(1, sinkA.clearCount)
        assertEquals(1, sinkB.clearCount)
        assertNull(bridge.lastPublishedLine.value)

        // Update while paused should not emit
        bridge.updateLiveLyricLine("我面无表情")
        assertEquals(1, sinkA.updates.size)

        // Resume & update -> emits again
        bridge.onPlaybackStateChanged(playing = true)
        bridge.updateLiveLyricLine("为你弹奏肖邦的夜曲")
        assertEquals(2, sinkA.updates.size)

        // Track change clears stale lyric
        bridge.onTrackChanged(title = "七里香", artist = "周杰伦")
        assertEquals(2, sinkA.clearCount)

        // Emit on new track, then turn off switch -> single clear, then 0 IPC
        bridge.updateLiveLyricLine("窗外的麻雀在电线杆上多嘴")
        assertEquals(3, sinkA.updates.size)

        bridge.setEnabled(false)
        assertEquals(3, sinkA.clearCount)

        bridge.updateLiveLyricLine("你说的那句")
        assertEquals(3, sinkA.updates.size)
        assertEquals(3, sinkA.clearCount)
    }

    private class RecordingSink(override val id: String) : StatusBarLyricsSink {
        val updates = mutableListOf<LiveLyricPayload>()
        var clearCount: Int = 0

        override fun onLyricUpdate(payload: LiveLyricPayload) {
            updates.add(payload)
        }

        override fun onClear() {
            clearCount++
        }
    }
}
