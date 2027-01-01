package com.amplayer.navidrome.core.liquidglass.optics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedBackdropSyncGuardTest {

    @Test
    fun `shouldSkipSharedBackdropHostRedraw rejects stale pre-draw bake when Layer-0 epoch advanced`() {
        // Exact reduceMotion collapse race: OnPreDraw baked epoch 30, then Layer 0 drew epoch 31
        // in dispatchDraw before SharedBlurredBackdropNode.draw() ran. Host MUST rebake epoch 31!
        assertFalse(
            shouldSkipSharedBackdropHostRedraw(
                didBakeOnCurrentPreDraw = true,
                hasRecorded = true,
                pendingFullRecord = false,
                pendingSlotRebake = false,
                isLayer0Frozen = false,
                layer0DrawEpoch = 31L,
                lastBakedDrawEpoch = 30L,
                geometryMatches = true,
            ),
        )

        // Matching epoch on pre-draw -> skip redundant host bake (120Hz steady-state single-bake)
        assertTrue(
            shouldSkipSharedBackdropHostRedraw(
                didBakeOnCurrentPreDraw = true,
                hasRecorded = true,
                pendingFullRecord = false,
                pendingSlotRebake = false,
                isLayer0Frozen = false,
                layer0DrawEpoch = 31L,
                lastBakedDrawEpoch = 31L,
                geometryMatches = true,
            ),
        )

        // Pending full record, pending slot rebake, or geometry mismatch always forces host bake
        assertFalse(shouldSkipSharedBackdropHostRedraw(true, true, true, false, false, 31L, 31L, true))
        assertFalse(shouldSkipSharedBackdropHostRedraw(true, true, false, true, false, 31L, 31L, true))
        assertFalse(shouldSkipSharedBackdropHostRedraw(true, true, false, false, false, 31L, 31L, false))

        // Frozen Layer 0 with matching epoch still skips without pre-draw
        assertTrue(shouldSkipSharedBackdropHostRedraw(false, true, false, false, true, 31L, 31L, true))
        // Frozen Layer 0 with diverged epoch MUST rebake
        assertFalse(shouldSkipSharedBackdropHostRedraw(false, true, false, false, true, 32L, 31L, true))
        // Unfrozen Layer 0 without pre-draw MUST bake
        assertFalse(shouldSkipSharedBackdropHostRedraw(false, true, false, false, false, 31L, 31L, true))
    }

    @Test
    fun `shouldNotifyConsumersAfterLayer0Record notifies on unfreeze, dirty epoch, or re-enable`() {
        assertFalse(shouldNotifyConsumersAfterLayer0Record(unfroze = false, epochDirty = false, reenabled = false))
        assertTrue(shouldNotifyConsumersAfterLayer0Record(unfroze = true, epochDirty = false, reenabled = false))
        assertTrue(shouldNotifyConsumersAfterLayer0Record(unfroze = false, epochDirty = true, reenabled = false))
        assertTrue(shouldNotifyConsumersAfterLayer0Record(unfroze = false, epochDirty = false, reenabled = true))
    }

    @Test
    fun `isSharedCapsuleSlotBakedForRect gates newly active, unbaked, and teleported slots while keeping steady-state and press swell zero-layer`() {
        // Freshly activated slot -> NOT baked yet
        assertFalse(
            isSharedCapsuleSlotBakedForRect(
                wasPreviouslyActive = false,
                bakedInStrip = false,
                bakedLeft = 0f,
                bakedTop = 0f,
                bakedWidth = 0f,
                bakedHeight = 0f,
                rectLeft = 48f,
                rectTop = 20f,
                rectWidth = 984f,
                rectHeight = 132f,
                stripBakedDrawEpoch = 31L,
            ),
        )

        // Strip invalidated (paused during Now Playing) -> NOT baked yet
        assertFalse(
            isSharedCapsuleSlotBakedForRect(
                wasPreviouslyActive = true,
                bakedInStrip = false,
                bakedLeft = 48f,
                bakedTop = 20f,
                bakedWidth = 984f,
                bakedHeight = 132f,
                rectLeft = 48f,
                rectTop = 20f,
                rectWidth = 984f,
                rectHeight = 132f,
                stripBakedDrawEpoch = -1L,
            ),
        )

        // Steady-state 120Hz frame -> READY_TO_BLIT
        assertTrue(
            isSharedCapsuleSlotBakedForRect(
                wasPreviouslyActive = true,
                bakedInStrip = true,
                bakedLeft = 48f,
                bakedTop = 20f,
                bakedWidth = 984f,
                bakedHeight = 132f,
                rectLeft = 48f,
                rectTop = 20f,
                rectWidth = 984f,
                rectHeight = 132f,
                stripBakedDrawEpoch = 31L,
            ),
        )

        // Subtle tactile press swell (~14px wider, ~4px taller) stays within 24px tolerance -> 0 standalone layers
        assertTrue(
            isSharedCapsuleSlotBakedForRect(
                wasPreviouslyActive = true,
                bakedInStrip = true,
                bakedLeft = 48f,
                bakedTop = 20f,
                bakedWidth = 984f,
                bakedHeight = 132f,
                rectLeft = 41f,
                rectTop = 18f,
                rectWidth = 998f,
                rectHeight = 136f,
                stripBakedDrawEpoch = 31L,
            ),
        )

        // Instant reduceMotion snap jump (252px vertical jump or 378px compact->regular jump) -> NOT baked
        assertFalse(
            isSharedCapsuleSlotBakedForRect(
                wasPreviouslyActive = true,
                bakedInStrip = true,
                bakedLeft = 48f,
                bakedTop = 272f,
                bakedWidth = 984f,
                bakedHeight = 132f,
                rectLeft = 48f,
                rectTop = 20f,
                rectWidth = 984f,
                rectHeight = 132f,
                stripBakedDrawEpoch = 31L,
            ),
        )
        assertFalse(
            isSharedCapsuleSlotBakedForRect(
                wasPreviouslyActive = true,
                bakedInStrip = true,
                bakedLeft = 220f,
                bakedTop = 20f,
                bakedWidth = 600f,
                bakedHeight = 132f,
                rectLeft = 48f,
                rectTop = 20f,
                rectWidth = 984f,
                rectHeight = 132f,
                stripBakedDrawEpoch = 31L,
            ),
        )
    }

    @Test
    fun `SharedBlurredBackdrop slot lifecycle guards Frame 1 unbaked blit and notifies consumer on Frame 2 bake`() {
        val shared = SharedBlurredBackdrop()
        val tabOwner = Any()
        val miniOwner = Any()
        var slotChanges = 0
        var miniBakedCallbacks = 0
        shared.onSlotsChanged = { slotChanges += 1 }

        // Frame 0: TabBar registers before initial bake -> REGISTERED_PENDING_BAKE (not baked yet)
        val tabFirst = shared.registerOrUpdateCapsuleForDraw(
            owner = tabOwner,
            rectLeft = 48f, rectTop = 200f, rectWidth = 700f, rectHeight = 180f,
            c0 = 90f, c1 = 90f, c2 = 90f, c3 = 90f,
            refrH = 18f, refrAmtSigned = -36f, depthEffect = 1f, applyVibrancy = 1f,
        )
        assertEquals(SharedCapsuleRegistrationStatus.REGISTERED_PENDING_BAKE, tabFirst)
        assertEquals(1, slotChanges)

        // SharedBlurredBackdropNode bakes strip at epoch 30 (only TabBar active)
        shared.markCurrentSlotsBaked(bakedDrawEpoch = 30L)
        assertEquals(30L, shared.lastBakedDrawEpoch)

        // Frame 1 (reduceMotion collapse): TabBar is already baked -> READY_TO_BLIT;
        // newly revealed MiniPlayerBar is NOT baked yet -> REGISTERED_PENDING_BAKE + registers callback
        val tabSteady = shared.registerOrUpdateCapsuleForDraw(
            owner = tabOwner,
            rectLeft = 48f, rectTop = 200f, rectWidth = 700f, rectHeight = 180f,
            c0 = 90f, c1 = 90f, c2 = 90f, c3 = 90f,
            refrH = 18f, refrAmtSigned = -36f, depthEffect = 1f, applyVibrancy = 1f,
        )
        assertEquals(SharedCapsuleRegistrationStatus.READY_TO_BLIT, tabSteady)

        val miniFirst = shared.registerOrUpdateCapsuleForDraw(
            owner = miniOwner,
            rectLeft = 48f, rectTop = 20f, rectWidth = 984f, rectHeight = 132f,
            c0 = 66f, c1 = 66f, c2 = 66f, c3 = 66f,
            refrH = 18f, refrAmtSigned = -36f, depthEffect = 1f, applyVibrancy = 1f,
            onSlotBaked = { miniBakedCallbacks += 1 },
        )
        assertEquals(SharedCapsuleRegistrationStatus.REGISTERED_PENDING_BAKE, miniFirst)
        assertEquals(2, slotChanges)
        assertEquals(0, miniBakedCallbacks)

        // Frame 2: SharedBlurredBackdropNode bakes epoch 31 with both slots -> invokes one-shot callback
        shared.markCurrentSlotsBaked(bakedDrawEpoch = 31L)
        assertEquals(31L, shared.lastBakedDrawEpoch)
        assertEquals(1, miniBakedCallbacks)

        // Frame 2 draw: MiniPlayerBar is now READY_TO_BLIT (zero-layer fast path) and callback does not re-fire
        val miniReady = shared.registerOrUpdateCapsuleForDraw(
            owner = miniOwner,
            rectLeft = 48f, rectTop = 20f, rectWidth = 984f, rectHeight = 132f,
            c0 = 66f, c1 = 66f, c2 = 66f, c3 = 66f,
            refrH = 18f, refrAmtSigned = -36f, depthEffect = 1f, applyVibrancy = 1f,
            onSlotBaked = { miniBakedCallbacks += 1 },
        )
        assertEquals(SharedCapsuleRegistrationStatus.READY_TO_BLIT, miniReady)
        shared.markCurrentSlotsBaked(bakedDrawEpoch = 32L)
        assertEquals(1, miniBakedCallbacks)

        // Pausing strip invalidates baked status while preserving active slots for fast resume pre-bake
        shared.invalidateBakedSlots()
        assertEquals(-1L, shared.lastBakedDrawEpoch)
        val miniWhileUnbaked = shared.registerOrUpdateCapsuleForDraw(
            owner = miniOwner,
            rectLeft = 48f, rectTop = 20f, rectWidth = 984f, rectHeight = 132f,
            c0 = 66f, c1 = 66f, c2 = 66f, c3 = 66f,
            refrH = 18f, refrAmtSigned = -36f, depthEffect = 1f, applyVibrancy = 1f,
        )
        assertEquals(SharedCapsuleRegistrationStatus.REGISTERED_PENDING_BAKE, miniWhileUnbaked)

        // Resuming host bakes all preserved slots BEFORE drawContent -> immediately READY_TO_BLIT on Frame 1
        shared.markCurrentSlotsBaked(bakedDrawEpoch = 33L)
        val miniAfterHostPreBake = shared.registerOrUpdateCapsuleForDraw(
            owner = miniOwner,
            rectLeft = 48f, rectTop = 20f, rectWidth = 984f, rectHeight = 132f,
            c0 = 66f, c1 = 66f, c2 = 66f, c3 = 66f,
            refrH = 18f, refrAmtSigned = -36f, depthEffect = 1f, applyVibrancy = 1f,
        )
        assertEquals(SharedCapsuleRegistrationStatus.READY_TO_BLIT, miniAfterHostPreBake)
    }

    @Test
    fun `shouldDrawUnreadyBackdropFallbackFill only triggers when caller wants live glass but source is transiently unready`() {
        // Caller wants glass, not self-recording, backdrop transiently unready, visible alpha -> draw fallback
        assertTrue(
            shouldDrawUnreadyBackdropFallbackFill(
                callerAllowsSampling = true,
                isRecordingSelf = false,
                isBackdropReady = false,
                alpha = 1f,
            ),
        )
        // Caller intentionally paused sampling (canSampleBackdrop = false) -> keep veil/contour policy, no extra fill
        assertFalse(shouldDrawUnreadyBackdropFallbackFill(false, false, false, 1f))
        // Self-recording Layer 0 -> never draw fallback fill into recorded backdrop
        assertFalse(shouldDrawUnreadyBackdropFallbackFill(true, true, false, 1f))
        // Normal ready backdrop -> 0 extra fill draw
        assertFalse(shouldDrawUnreadyBackdropFallbackFill(true, false, true, 1f))
        // Invisible or NaN alpha -> skip
        assertFalse(shouldDrawUnreadyBackdropFallbackFill(true, false, false, 0f))
        assertFalse(shouldDrawUnreadyBackdropFallbackFill(true, false, false, Float.NaN))
    }
}
