package com.amplayer.navidrome.ui.common

import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.ui.player.NowPlayingIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class AmTrackMoreButtonContractTest {

    @Test
    fun trackMoreButtonDefaultsMeetAccessibilityAndOpticalSpec() {
        assertEquals(48.dp, AmTrackMoreButtonDefaults.TouchTargetSize)
        assertEquals(19.dp, AmTrackMoreButtonDefaults.IconSize)
        assertEquals("Track menu", AmTrackMoreButtonDefaults.DefaultContentDescription)
    }

    @Test
    fun moreHorizontalVectorIsDeduplicatedOntoAmIcons() {
        assertSame(AmIcons.MoreHorizontal, NowPlayingIcons.MoreHorizontal)
        assertEquals(24f, AmIcons.MoreHorizontal.viewportWidth, 1e-4f)
        assertEquals(24f, AmIcons.MoreHorizontal.viewportHeight, 1e-4f)
    }
}
