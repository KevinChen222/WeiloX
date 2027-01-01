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

    @Test
    fun `shouldInvalidateSharedBackdropOnLayer0Invalidation invalidates only when attached, recorded, and epoch diverged`() {
        // Unfreeze recorded fresh Layer-0 epoch 6 while shared dock still holds stale epoch 5 -> invalidateDraw
        assertTrue(
            shouldInvalidateSharedBackdropOnLayer0Invalidation(
                isAttached = true,
                hasRecorded = true,
                lastBakedDrawEpoch = 5L,
                layer0DrawEpoch = 6L,
            ),
        )

        // Matching epoch -> no-op
        assertFalse(
            shouldInvalidateSharedBackdropOnLayer0Invalidation(
                isAttached = true,
                hasRecorded = true,
                lastBakedDrawEpoch = 5L,
                layer0DrawEpoch = 5L,
            ),
        )

        // Strip has not recorded yet -> no-op
        assertFalse(
            shouldInvalidateSharedBackdropOnLayer0Invalidation(
                isAttached = true,
                hasRecorded = false,
                lastBakedDrawEpoch = -1L,
                layer0DrawEpoch = 6L,
            ),
        )

        // Detached node -> no-op
        assertFalse(
            shouldInvalidateSharedBackdropOnLayer0Invalidation(
                isAttached = false,
                hasRecorded = true,
                lastBakedDrawEpoch = 5L,
                layer0DrawEpoch = 6L,
            ),
        )
    }

    @Test
    fun `shared backdrop consumer invalidates draw on Layer-0 unfreeze epoch advance and stays no-op otherwise`() {
        val registry = Layer0DrawObserverRegistry()
        var isAttached = true
        var hasRecorded = true
        var lastBakedEpoch = 5L
        var layer0Epoch = 5L
        var drawInvalidations = 0

        val sharedConsumer = object : Layer0BackdropConsumer {
            override fun onLayer0Draw(layer0DrawEpoch: Long) = Unit

            override fun onLayer0Invalidated() {
                if (shouldInvalidateSharedBackdropOnLayer0Invalidation(isAttached, hasRecorded, lastBakedEpoch, layer0Epoch)) {
                    drawInvalidations += 1
                }
            }
        }

        registry.register(sharedConsumer)

        // Regular Layer-0 draw notifications are no-op (zero scroll/idle overhead)
        registry.notifyDraw(6L)
        assertTrue(drawInvalidations == 0)

        // Invalidation while epochs still match (pre-draw) is a no-op
        registry.notifyInvalidated()
        assertTrue(drawInvalidations == 0)

        // Unfreeze records fresh browse grid (epoch 5 -> 6) then calls invalidateConsumers() -> invalidates once
        layer0Epoch = 6L
        registry.notifyInvalidated()
        assertTrue(drawInvalidations == 1)

        // Once dock re-bakes epoch 6, duplicate invalidation is a no-op
        lastBakedEpoch = 6L
        registry.notifyInvalidated()
        assertTrue(drawInvalidations == 1)

        // Unrecorded strip ignores invalidation even when epoch diverges
        hasRecorded = false
        layer0Epoch = 7L
        registry.notifyInvalidated()
        assertTrue(drawInvalidations == 1)

        // Detached or unregistered consumer ignores invalidation
        hasRecorded = true
        isAttached = false
        registry.notifyInvalidated()
        assertTrue(drawInvalidations == 1)

        isAttached = true
        registry.unregister(sharedConsumer)
        registry.notifyInvalidated()
        assertTrue(drawInvalidations == 1)
    }

    @Test
    fun `BackdropLayerRecordingScope restores state across nesting, exceptions, and live texture stage refcounts`() {
        assertFalse(BackdropLayerRecordingScope.isRecording)
        assertFalse(BackdropLayerRecordingScope.hasMountedLiveTextureStage)

        BackdropLayerRecordingScope.withRecording {
            assertTrue(BackdropLayerRecordingScope.isRecording)
            BackdropLayerRecordingScope.withRecording {
                assertTrue(BackdropLayerRecordingScope.isRecording)
            }
            assertTrue(BackdropLayerRecordingScope.isRecording)
        }
        assertFalse(BackdropLayerRecordingScope.isRecording)

        var caught = false
        try {
            BackdropLayerRecordingScope.withRecording {
                assertTrue(BackdropLayerRecordingScope.isRecording)
                throw IllegalStateException("boom")
            }
        } catch (_: IllegalStateException) {
            caught = true
        }
        assertTrue(caught)
        assertFalse(BackdropLayerRecordingScope.isRecording)

        // Single-pass backdrop recording is disabled while a live TextureView stage is mounted
        BackdropLayerRecordingScope.registerLiveTextureStage()
        assertTrue(BackdropLayerRecordingScope.hasMountedLiveTextureStage)
        assertFalse(
            shouldUseSinglePassBackdropRecord(
                isFrozen = false,
                hasOverlay = false,
                isReleased = false,
                isHeightCapped = false,
                hasLiveTextureStage = BackdropLayerRecordingScope.hasMountedLiveTextureStage,
            ),
        )
        BackdropLayerRecordingScope.unregisterLiveTextureStage()
        assertFalse(BackdropLayerRecordingScope.hasMountedLiveTextureStage)
        // Extra unregister clamps safely at 0
        BackdropLayerRecordingScope.unregisterLiveTextureStage()
        assertFalse(BackdropLayerRecordingScope.hasMountedLiveTextureStage)
        assertTrue(
            shouldUseSinglePassBackdropRecord(
                isFrozen = false,
                hasOverlay = false,
                isReleased = false,
                isHeightCapped = false,
                hasLiveTextureStage = BackdropLayerRecordingScope.hasMountedLiveTextureStage,
            ),
        )
    }

    @Test
    fun `shouldRequestFrozenBackdropBitmap requests one-shot GPU snapshot only when frozen, settled, and uncaptured`() {
        assertTrue(
            shouldRequestFrozenBackdropBitmap(
                isAttached = true,
                isLayer0Frozen = true,
                hasRecorded = true,
                pendingFullRecord = false,
                pendingSlotRebake = false,
                layerWidth = 1126,
                layerHeight = 431,
                hasValidSnapshotForKey = false,
                isCaptureInFlightForKey = false,
            ),
        )
        // Unfrozen (Home idle / scroll) never captures -> 0 C7 idle frames
        assertFalse(shouldRequestFrozenBackdropBitmap(true, false, true, false, false, 1126, 431, false, false))
        // Already captured or in flight -> no duplicate capture
        assertFalse(shouldRequestFrozenBackdropBitmap(true, true, true, false, false, 1126, 431, true, false))
        assertFalse(shouldRequestFrozenBackdropBitmap(true, true, true, false, false, 1126, 431, false, true))
        // Pending full record, pending slot rebake, unrecorded, detached, or zero size -> skip
        assertFalse(shouldRequestFrozenBackdropBitmap(true, true, true, true, false, 1126, 431, false, false))
        assertFalse(shouldRequestFrozenBackdropBitmap(true, true, true, false, true, 1126, 431, false, false))
        assertFalse(shouldRequestFrozenBackdropBitmap(true, true, false, false, false, 1126, 431, false, false))
        assertFalse(shouldRequestFrozenBackdropBitmap(false, true, true, false, false, 1126, 431, false, false))
        assertFalse(shouldRequestFrozenBackdropBitmap(true, true, true, false, false, 0, 431, false, false))

        // Failed capture attempts latch the (epoch, slotGen, size) key until invalidate() so we never retry every 41.7ms
        val cache = FrozenBackdropBitmapCache()
        val size = androidx.compose.ui.unit.IntSize(1126, 431)
        assertFalse(cache.hasValidSnapshotFor(epoch = 5L, slotGen = 2L, size = size))
        // Cancelled / stale attempt must NOT latch
        assertFalse(cache.recordAttemptCompletion(epoch = 5L, slotGen = 2L, size = size, isStillValid = false))
        assertFalse(cache.hasValidSnapshotFor(epoch = 5L, slotGen = 2L, size = size))
        // Valid attempt (even if bitmap == null) latches the key so retries are suppressed
        assertTrue(cache.recordAttemptCompletion(epoch = 5L, slotGen = 2L, size = size, isStillValid = true))
        assertTrue(cache.hasValidSnapshotFor(epoch = 5L, slotGen = 2L, size = size))
        assertFalse(shouldRequestFrozenBackdropBitmap(true, true, true, false, false, size.width, size.height, cache.hasValidSnapshotFor(5L, 2L, size), false))
        // Different epoch / slotGen or invalidate() clears the latch
        assertFalse(cache.hasValidSnapshotFor(epoch = 6L, slotGen = 2L, size = size))
        assertFalse(cache.hasValidSnapshotFor(epoch = 5L, slotGen = 3L, size = size))
        cache.invalidate {}
        assertFalse(cache.hasValidSnapshotFor(epoch = 5L, slotGen = 2L, size = size))
    }

    @Test
    fun `shouldUseStandaloneFrozenBitmap and isStandaloneBackdropRestingScale gate top-bar frozen snapshots across idle, press, scroll, epoch, and theme`() {
        // Resting scale check: 1.0f passes; press swell (1.035f / 1.07f) or zoom scale fails immediately
        assertTrue(isStandaloneBackdropRestingScale(1f, 1f))
        assertTrue(isStandaloneBackdropRestingScale(1.001f, 0.999f))
        assertFalse(isStandaloneBackdropRestingScale(1.035f, 1.035f))
        assertFalse(isStandaloneBackdropRestingScale(1.07f, 1.07f))
        assertFalse(isStandaloneBackdropRestingScale(Float.NaN, 1f))

        // Frozen + resting + valid cached bitmap + unchanged geometry/effect -> use frozen drawImage (0 flush layers)
        assertTrue(
            shouldUseStandaloneFrozenBitmap(
                isLayer0Frozen = true,
                isRestingScale = true,
                hasFrozenBitmap = true,
                matchesCacheKey = true,
                geometryOrEffectChanged = false,
            ),
        )
        // Unfrozen (TC-5 scroll / C7 Home idle) -> false
        assertFalse(shouldUseStandaloneFrozenBitmap(false, true, true, true, false))
        // Press swell / drag deformation -> false
        assertFalse(shouldUseStandaloneFrozenBitmap(true, false, true, true, false))
        // No bitmap captured yet -> false
        assertFalse(shouldUseStandaloneFrozenBitmap(true, true, false, true, false))
        // Epoch / contentGen / size mismatch (TC-2 rebound / theme switch) -> false
        assertFalse(shouldUseStandaloneFrozenBitmap(true, true, true, false, false))
        // Geometry / RenderEffect / faceRecipe change -> false
        assertFalse(shouldUseStandaloneFrozenBitmap(true, true, true, true, true))

        // StandaloneFrozenBackdropState invalidation bumps contentGen and clears snapshot cleanly
        val state = StandaloneFrozenBackdropState()
        val gen0 = state.contentGen
        state.invalidate()
        assertTrue(state.contentGen > gen0)
        assertTrue(state.frozenBitmap == null)
        val gen1 = state.contentGen
        state.release()
        assertTrue(state.contentGen > gen1)
        assertTrue(state.frozenBitmap == null)
    }

    @Test
    fun `runSafeApi34SnapshotTeardown detaches rootNode before closing HardwareBufferRenderer and closes buffer last`() {
        val order = mutableListOf<String>()
        runSafeApi34SnapshotTeardown(
            discardRootDisplayList = { order += "discard" },
            detachRendererContentRoot = { order += "detach" },
            closeRenderer = { order += "closeRenderer" },
            closeBuffer = { order += "closeBuffer" },
        )
        assertTrue(
            "Expected strict teardown order [discard, detach, closeRenderer, closeBuffer], got $order",
            order == listOf("discard", "detach", "closeRenderer", "closeBuffer"),
        )

        // Fault in an earlier step still runs remaining teardown steps cleanly
        val faultOrder = mutableListOf<String>()
        runSafeApi34SnapshotTeardown(
            discardRootDisplayList = { faultOrder += "discard"; throw IllegalStateException("discard") },
            detachRendererContentRoot = { faultOrder += "detach" },
            closeRenderer = { faultOrder += "closeRenderer" },
            closeBuffer = { faultOrder += "closeBuffer" },
        )
        assertTrue(faultOrder == listOf("discard", "detach", "closeRenderer", "closeBuffer"))
    }

    @Test
    fun `awaitSettledFramesForFrozenSnapshot waits 2 MonotonicFrameClock frames and never runs synchronously`() {
        var frameTicks = 0
        val fakeClock = object : androidx.compose.runtime.MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                frameTicks += 1
                return onFrame(frameTicks * 16_666_666L)
            }
        }
        kotlinx.coroutines.runBlocking(fakeClock) {
            awaitSettledFramesForFrozenSnapshot(FrozenBackdropBitmapCache.SETTLE_FRAMES_BEFORE_CAPTURE)
        }
        assertTrue("Expected 2 settled frames before GPU capture, got $frameTicks", frameTicks == 2)
        assertFalse(FrozenBackdropBitmapCache.captureMutex.isLocked)
    }
}
