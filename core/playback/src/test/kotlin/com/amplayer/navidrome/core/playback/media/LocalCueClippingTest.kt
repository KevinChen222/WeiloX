package com.amplayer.navidrome.core.playback.media

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@UnstableApi
class LocalCueClippingTest {
    @Test
    fun `clipping is absolute in the source and open end means end of source`() {
        val source = "file:///music/image.flac"
        val fixed = LocalCuePlaybackPath(source, 1_013, 5_986).toClippingConfiguration()
        assertEquals(1_013_000, fixed.startPositionUs)
        assertEquals(5_986_000, fixed.endPositionUs)
        assertFalse(fixed.relativeToDefaultPosition)
        assertFalse(fixed.relativeToLiveWindow)
        val last = LocalCuePlaybackPath(source, 5_986, null).toClippingConfiguration()
        assertEquals(5_986_000, last.startPositionUs)
        assertEquals(C.TIME_END_OF_SOURCE, last.endPositionUs)
    }
}
