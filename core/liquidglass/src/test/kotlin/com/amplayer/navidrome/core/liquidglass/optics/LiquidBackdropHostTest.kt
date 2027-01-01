package com.amplayer.navidrome.core.liquidglass.optics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidBackdropHostTest {

    @Test
    fun `shouldSkipBackdropRecord allows single re-record when epochDirty is true even while frozen`() {
        // Frozen + recorded + clean epoch -> skip
        assertTrue(
            shouldSkipBackdropRecord(
                isFrozen = true,
                hasRecorded = true,
                isReleased = false,
                epochDirty = false,
            ),
        )
        // Frozen + recorded + dirty epoch -> MUST record once
        assertFalse(
            shouldSkipBackdropRecord(
                isFrozen = true,
                hasRecorded = true,
                isReleased = false,
                epochDirty = true,
            ),
        )
        // Default parameter preserves legacy behavior (epochDirty = false)
        assertTrue(shouldSkipBackdropRecord(isFrozen = true, hasRecorded = true, isReleased = false))
        assertFalse(shouldSkipBackdropRecord(isFrozen = false, hasRecorded = true, isReleased = false))
        assertFalse(shouldSkipBackdropRecord(isFrozen = true, hasRecorded = false, isReleased = false))
        assertFalse(shouldSkipBackdropRecord(isFrozen = true, hasRecorded = true, isReleased = true))
        assertFalse(shouldSkipBackdropRecord(isFrozen = false, hasRecorded = true, isReleased = false, epochDirty = true))
    }

    @Test
    fun `isBackdropInvalidationEpochDirty tracks record-only epoch consumption without Int_MIN_VALUE collisions`() {
        var lastRecorded = Long.MIN_VALUE

        // Initial node state is always dirty (including epoch == 0 and Int.MIN_VALUE)
        assertTrue(isBackdropInvalidationEpochDirty(invalidationEpoch = 0, lastRecordedInvalidationEpoch = lastRecorded))
        assertTrue(isBackdropInvalidationEpochDirty(invalidationEpoch = Int.MIN_VALUE, lastRecordedInvalidationEpoch = lastRecorded))

        // After recording epoch 0 (SETTLED): subsequent frozen frames skip
        lastRecorded = 0L
        assertFalse(isBackdropInvalidationEpochDirty(invalidationEpoch = 0, lastRecordedInvalidationEpoch = lastRecorded))
        assertTrue(
            shouldSkipBackdropRecord(
                isFrozen = true,
                hasRecorded = true,
                isReleased = false,
                epochDirty = isBackdropInvalidationEpochDirty(0, lastRecorded),
            ),
        )

        // SETTLED -> DRAGGING: non-zero patch epoch triggers exactly 1 record while frozen
        val dragEpoch = 42_197
        val dirtyOnDragEntry = isBackdropInvalidationEpochDirty(dragEpoch, lastRecorded)
        assertTrue(dirtyOnDragEntry)
        assertFalse(
            shouldSkipBackdropRecord(
                isFrozen = true,
                hasRecorded = true,
                isReleased = false,
                epochDirty = dirtyOnDragEntry,
            ),
        )

        // After draw() records the top band and updates lastRecorded: drag/rebound frames skip (0 re-records)
        lastRecorded = dragEpoch.toLong()
        assertFalse(isBackdropInvalidationEpochDirty(dragEpoch, lastRecorded))
        assertTrue(
            shouldSkipBackdropRecord(
                isFrozen = true,
                hasRecorded = true,
                isReleased = false,
                epochDirty = isBackdropInvalidationEpochDirty(dragEpoch, lastRecorded),
            ),
        )

        // CANCELING -> SETTLED: epoch resets to 0 -> triggers exactly 1 clean live re-record even if frozen
        val dirtyOnSettle = isBackdropInvalidationEpochDirty(0, lastRecorded)
        assertTrue(dirtyOnSettle)
        assertFalse(
            shouldSkipBackdropRecord(
                isFrozen = true,
                hasRecorded = true,
                isReleased = false,
                epochDirty = dirtyOnSettle,
            ),
        )
        lastRecorded = 0L
        assertFalse(isBackdropInvalidationEpochDirty(0, lastRecorded))

        // Reset on backdrop change / detach (Long.MIN_VALUE) makes epoch 0 dirty again
        lastRecorded = Long.MIN_VALUE
        assertTrue(isBackdropInvalidationEpochDirty(0, lastRecorded))
    }
}
