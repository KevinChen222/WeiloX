package com.amplayer.navidrome.core.lyrics.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsSessionLayoutCacheTest {

    @Test
    fun `canonicalLyricsSessionKey uses serverId colon songId matching NowPlayingFullScreen`() {
        assertEquals("srv-1:song-42", canonicalLyricsSessionKey("srv-1", "song-42"))
        assertEquals("local:track_9", canonicalLyricsSessionKey("local", "track_9"))
    }

    @Test
    fun `resolveReusableSessionLayoutCache reuses cache on matching song and isolates different songs or servers`() {
        val sharedCache = LyricsLineLayoutCache(maxEntries = 192)
        val resources = LyricsSessionLayoutResources(
            songKey = canonicalLyricsSessionKey("srv-1", "song-1"),
            layoutCache = sharedCache,
        )

        assertSame(sharedCache, resolveReusableSessionLayoutCache(resources, "srv-1", "song-1"))
        assertNull(resolveReusableSessionLayoutCache(resources, "srv-1", "song-2"))
        assertNull(resolveReusableSessionLayoutCache(resources, "srv-2", "song-1"))
        assertNull(resolveReusableSessionLayoutCache(null, "srv-1", "song-1"))
        assertNull(
            resolveReusableSessionLayoutCache(
                LyricsSessionLayoutResources(songKey = null, layoutCache = sharedCache),
                "srv-1",
                "song-1",
            ),
        )
    }

    @Test
    fun `shouldRunLyricsBackgroundPrewarm defers while opening spring is active and resumes once settled`() {
        assertFalse(
            shouldRunLyricsBackgroundPrewarm(
                viewportWidthPx = 1080,
                lineCount = 32,
                isLyricsVisiblyActive = true,
                deferBackgroundPrewarm = true,
            ),
        )
        assertTrue(
            shouldRunLyricsBackgroundPrewarm(
                viewportWidthPx = 1080,
                lineCount = 32,
                isLyricsVisiblyActive = true,
                deferBackgroundPrewarm = false,
            ),
        )
        assertFalse(
            shouldRunLyricsBackgroundPrewarm(
                viewportWidthPx = 0,
                lineCount = 32,
                isLyricsVisiblyActive = true,
                deferBackgroundPrewarm = false,
            ),
        )
        assertFalse(
            shouldRunLyricsBackgroundPrewarm(
                viewportWidthPx = 1080,
                lineCount = 0,
                isLyricsVisiblyActive = true,
                deferBackgroundPrewarm = false,
            ),
        )
        assertFalse(
            shouldRunLyricsBackgroundPrewarm(
                viewportWidthPx = 1080,
                lineCount = 32,
                isLyricsVisiblyActive = false,
                deferBackgroundPrewarm = false,
            ),
        )
    }
}
