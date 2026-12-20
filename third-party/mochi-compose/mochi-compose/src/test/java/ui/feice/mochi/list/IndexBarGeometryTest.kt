// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.list

import org.junit.Assert.assertEquals
import org.junit.Test

class IndexBarGeometryTest {
    @Test
    fun fingerToLetter() {
        assertEquals(0, IndexBarGeometry.indexAt(-10f, 520f, 26))
        assertEquals(0, IndexBarGeometry.indexAt(5f, 520f, 26))
        assertEquals(1, IndexBarGeometry.indexAt(25f, 520f, 26))
        assertEquals(25, IndexBarGeometry.indexAt(519f, 520f, 26))
        assertEquals(25, IndexBarGeometry.indexAt(900f, 520f, 26))
        for (i in 0 until 26) {
            assertEquals(i, IndexBarGeometry.indexAt(IndexBarGeometry.centerOf(i, 520f, 26), 520f, 26))
        }
    }

    @Test
    fun emptyAndDegenerateBoundsStaySafe() {
        assertEquals(0, IndexBarGeometry.indexAt(50f, 520f, 0))
        assertEquals(0, IndexBarGeometry.indexAt(50f, 0f, 26))
        assertEquals(0, IndexBarGeometry.indexAt(50f, -10f, 26))
        assertEquals(0f, IndexBarGeometry.centerOf(0, 520f, 0), 1e-4f)
        assertEquals(0, IndexBarGeometry.indexAt(999f, 40f, 1))
    }

    @Test
    fun gestureDisambiguationYieldsHorizontalAndEngagesVertical() {
        assertEquals(
            IndexBarGestureDecision.UNDECIDED,
            IndexBarGestureSession.evaluateDirection(4f, 6f, 16f),
        )
        assertEquals(
            IndexBarGestureDecision.YIELD,
            IndexBarGestureSession.evaluateDirection(-20f, 2f, 16f),
        )
        assertEquals(
            IndexBarGestureDecision.YIELD,
            IndexBarGestureSession.evaluateDirection(-14f, 16f, 16f),
        )
        assertEquals(
            IndexBarGestureDecision.ENGAGE_VERTICAL_DRAG,
            IndexBarGestureSession.evaluateDirection(-4f, 24f, 16f),
        )
    }
}
