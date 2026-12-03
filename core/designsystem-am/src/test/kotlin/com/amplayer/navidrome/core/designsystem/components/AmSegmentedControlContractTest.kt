package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmSegmentedControlContractTest {

    @Test
    fun segmentedControlDefaultsPreserveCompactTrackWithAccessibleTouchHeight() {
        assertEquals(38.dp, AmSegmentedControlDefaults.VisualTrackHeight)
        assertEquals(44.dp, AmSegmentedControlDefaults.MinTouchHeight)
        assertTrue(
            "Touch height must be at least as tall as the visual track",
            AmSegmentedControlDefaults.MinTouchHeight >= AmSegmentedControlDefaults.VisualTrackHeight,
        )
        assertEquals(3.dp, AmSegmentedControlDefaults.TrackInset)
        assertEquals(1.5.dp, AmSegmentedControlDefaults.FocusOutlineWidth)
        assertTrue(
            "Disabled alpha should visibly dim without vanishing",
            AmSegmentedControlDefaults.DisabledAlpha in 0.4f..0.7f,
        )
    }
}
