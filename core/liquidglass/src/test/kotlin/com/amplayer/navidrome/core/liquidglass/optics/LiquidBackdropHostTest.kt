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

    @Test
    fun `shouldRefreshSharedBackdropOnPreDraw suppresses warmup grace rebakes while Layer 0 is frozen`() {
        val t0 = 50_000_000_000L
        val warmupUntil = t0 + LAYER0_INITIAL_WARMUP_GRACE_NS
        val midWarmupNow = t0 + 500_000_000L

        // Frozen Layer 0 inside 2.5s warmup grace with same epoch and no pending slot rebake -> false
        assertFalse(
            shouldRefreshSharedBackdropOnPreDraw(
                layer0DrawEpoch = 3L,
                lastBakedDrawEpoch = 3L,
                nowNs = midWarmupNow,
                layer0ActiveUntilNs = warmupUntil,
                pendingSlotRebake = false,
                isLayer0Frozen = true,
            ),
        )

        // Frozen Layer 0 with genuine draw epoch change (e.g. invalidateFrozenCapture) -> true
        assertTrue(
            shouldRefreshSharedBackdropOnPreDraw(
                layer0DrawEpoch = 4L,
                lastBakedDrawEpoch = 3L,
                nowNs = midWarmupNow,
                layer0ActiveUntilNs = warmupUntil,
                pendingSlotRebake = false,
                isLayer0Frozen = true,
            ),
        )

        // Frozen Layer 0 with pending slot geometry/recipe rebake -> true
        assertTrue(
            shouldRefreshSharedBackdropOnPreDraw(
                layer0DrawEpoch = 3L,
                lastBakedDrawEpoch = 3L,
                nowNs = midWarmupNow,
                layer0ActiveUntilNs = warmupUntil,
                pendingSlotRebake = true,
                isLayer0Frozen = true,
            ),
        )

        // Unfrozen Layer 0 inside 2.5s warmup grace -> true
        assertTrue(
            shouldRefreshSharedBackdropOnPreDraw(
                layer0DrawEpoch = 3L,
                lastBakedDrawEpoch = 3L,
                nowNs = midWarmupNow,
                layer0ActiveUntilNs = warmupUntil,
                pendingSlotRebake = false,
                isLayer0Frozen = false,
            ),
        )

        // Unfrozen Layer 0 after warmup grace expires -> false
        assertFalse(
            shouldRefreshSharedBackdropOnPreDraw(
                layer0DrawEpoch = 3L,
                lastBakedDrawEpoch = 3L,
                nowNs = warmupUntil + 1L,
                layer0ActiveUntilNs = warmupUntil,
                pendingSlotRebake = false,
                isLayer0Frozen = false,
            ),
        )
    }

    @Test
    fun `shouldSkipFrozenSharedBackdropRedraw skips only when recorded, frozen, clean slot, and same epoch`() {
        assertTrue(
            shouldSkipFrozenSharedBackdropRedraw(
                hasRecorded = true,
                pendingSlotRebake = false,
                isLayer0Frozen = true,
                layer0DrawEpoch = 7L,
                lastBakedDrawEpoch = 7L,
            ),
        )
        assertFalse(
            shouldSkipFrozenSharedBackdropRedraw(
                hasRecorded = false,
                pendingSlotRebake = false,
                isLayer0Frozen = true,
                layer0DrawEpoch = 7L,
                lastBakedDrawEpoch = 7L,
            ),
        )
        assertFalse(
            shouldSkipFrozenSharedBackdropRedraw(
                hasRecorded = true,
                pendingSlotRebake = true,
                isLayer0Frozen = true,
                layer0DrawEpoch = 7L,
                lastBakedDrawEpoch = 7L,
            ),
        )
        assertFalse(
            shouldSkipFrozenSharedBackdropRedraw(
                hasRecorded = true,
                pendingSlotRebake = false,
                isLayer0Frozen = false,
                layer0DrawEpoch = 7L,
                lastBakedDrawEpoch = 7L,
            ),
        )
        assertFalse(
            shouldSkipFrozenSharedBackdropRedraw(
                hasRecorded = true,
                pendingSlotRebake = false,
                isLayer0Frozen = true,
                layer0DrawEpoch = 8L,
                lastBakedDrawEpoch = 7L,
            ),
        )
    }
}
