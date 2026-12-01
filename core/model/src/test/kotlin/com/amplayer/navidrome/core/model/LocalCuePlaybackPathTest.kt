package com.amplayer.navidrome.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalCuePlaybackPathTest {
    @Test
    fun `encoding preserves raw SAF URI including opaque delimiters`() {
        val uri = "content://provider/tree/primary%3AMusic/document/primary%3AMusic%2Fa.flac?tag=a:b#document"
        for (end in listOf(28_012L, null)) {
            val clip = LocalCuePlaybackPath(uri, 1_013, end)
            assertEquals(clip, LocalCuePlaybackPath.decode(clip.encode()))
            assertEquals(uri, LocalCuePlaybackPath.sourceUri(clip.encode()))
        }
    }

    @Test
    fun `legacy paths pass through and malformed clip paths do not decode`() {
        val path = "file:///music/normal.flac"
        assertEquals(path, LocalCuePlaybackPath.sourceUri(path))
        assertNull(LocalCuePlaybackPath.sourceUri(null))
        val malformed = listOf(
            path,
            "local-cue:v2:0:1:$path",
            "local-cue:v1:-1:23:$path",
            "local-cue:v1:3:2:$path",
            "local-cue:v1:0:bogus:$path",
            "local-cue:v1:0:2:",
            "local-cue:v1:9223372036854775807::$path",
        )
        malformed.forEach { assertNull(it, LocalCuePlaybackPath.decode(it)) }
    }
}
