package com.amplayer.navidrome.core.liquidglass.optics

/**
 * Maximum edge growth (in shared-strip pixels) tolerated between a capsule's newly submitted rect
 * and the rect already baked into [SharedBlurredBackdrop.blurredLayer] before treating the current
 * frame's shared strip as unbaked for this capsule.
 *
 * Accommodates subtle 120Hz tactile press swell (`~3–18px`) without allocating standalone
 * `GraphicsLayer`s, while freshly activated slots (`!wasPreviouslyActive`), unbaked/resumed strips
 * (`!bakedInStrip || stripBakedDrawEpoch < 0L`), and large instant jumps (e.g. `reduceMotion`
 * `snapTo(0f)` collapse or compact↔regular width jumps) immediately route through
 * [SharedCapsuleRegistrationStatus.REGISTERED_PENDING_BAKE] so Frame 1 never blits transparent
 * `half4(0.0)` or stale unbaked pixels from `sharedLayer`.
 */
internal const val SHARED_STRIP_BAKED_RECT_TOLERANCE_PX: Float = 24.0f

internal enum class SharedCapsuleRegistrationStatus {
    /** Slot could not be registered (overlap, invalid bounds, shader unavailable, or slots full). */
    REJECTED,

    /**
     * Slot is registered for the next shared-strip rebake, but the currently baked
     * [SharedBlurredBackdrop.blurredLayer] does not yet cover this capsule's rect. The consumer
     * must not blit `sharedLayer` on this frame and must keep its slot registered so the scheduled
     * rebake bakes it in for the very next frame.
     */
    REGISTERED_PENDING_BAKE,

    /** Slot is registered and already baked into the current `blurredLayer`: safe for 0-layer blit. */
    READY_TO_BLIT,
}

internal fun shouldSkipFrozenSharedBackdropRedraw(
    hasRecorded: Boolean,
    pendingSlotRebake: Boolean,
    isLayer0Frozen: Boolean,
    layer0DrawEpoch: Long,
    lastBakedDrawEpoch: Long,
): Boolean = hasRecorded && !pendingSlotRebake && isLayer0Frozen && layer0DrawEpoch == lastBakedDrawEpoch

internal fun shouldInvalidateSharedBackdropOnLayer0Invalidation(
    isAttached: Boolean,
    hasRecorded: Boolean,
    lastBakedDrawEpoch: Long,
    layer0DrawEpoch: Long,
): Boolean = isAttached && hasRecorded && lastBakedDrawEpoch != layer0DrawEpoch

/**
 * Pure gate deciding whether [SharedBlurredBackdropNode.draw] may reuse its already-baked
 * [SharedBlurredBackdrop.blurredLayer] on the current frame.
 *
 * Rejects reuse whenever [layer0DrawEpoch] advanced past [lastBakedDrawEpoch] — even when
 * [didBakeOnCurrentPreDraw] is `true` — because `OnPreDrawListener` runs before Layer-0
 * `dispatchDraw()` and can bake a stale epoch right before Layer 0 records a fresh frame (e.g.
 * during `reduceMotion` instant collapse when no subsequent animation frames will follow).
 */
internal fun shouldSkipSharedBackdropHostRedraw(
    didBakeOnCurrentPreDraw: Boolean,
    hasRecorded: Boolean,
    pendingFullRecord: Boolean,
    pendingSlotRebake: Boolean,
    isLayer0Frozen: Boolean,
    layer0DrawEpoch: Long,
    lastBakedDrawEpoch: Long,
    geometryMatches: Boolean,
): Boolean {
    if (pendingFullRecord || pendingSlotRebake || !geometryMatches) return false
    if (layer0DrawEpoch != lastBakedDrawEpoch) return false
    return didBakeOnCurrentPreDraw ||
        shouldSkipFrozenSharedBackdropRedraw(
            hasRecorded = hasRecorded,
            pendingSlotRebake = pendingSlotRebake,
            isLayer0Frozen = isLayer0Frozen,
            layer0DrawEpoch = layer0DrawEpoch,
            lastBakedDrawEpoch = lastBakedDrawEpoch,
        )
}

/**
 * Pure gate deciding whether [FreezableLayerBackdropNode.draw] should notify registered backdrop
 * consumers after recording a fresh Layer-0 frame (unfreeze, explicit invalidation epoch change,
 * or re-enable after `enabled: false -> true` such as collapsing fullscreen Now Playing).
 */
internal fun shouldNotifyConsumersAfterLayer0Record(
    unfroze: Boolean,
    epochDirty: Boolean,
    reenabled: Boolean,
): Boolean = unfroze || epochDirty || reenabled

/**
 * Pure gate deciding whether a registered [SharedBlurredBackdrop] capsule slot already has valid
 * baked pixels covering [rectLeft]..[rectTop]+[rectHeight] inside the current `blurredLayer`.
 */
internal fun isSharedCapsuleSlotBakedForRect(
    wasPreviouslyActive: Boolean,
    bakedInStrip: Boolean,
    bakedLeft: Float,
    bakedTop: Float,
    bakedWidth: Float,
    bakedHeight: Float,
    rectLeft: Float,
    rectTop: Float,
    rectWidth: Float,
    rectHeight: Float,
    stripBakedDrawEpoch: Long,
    tolerancePx: Float = SHARED_STRIP_BAKED_RECT_TOLERANCE_PX,
): Boolean {
    if (!wasPreviouslyActive || !bakedInStrip || stripBakedDrawEpoch < 0L) return false
    if (
        !bakedLeft.isFinite() || !bakedTop.isFinite() ||
        !bakedWidth.isFinite() || !bakedHeight.isFinite() ||
        bakedWidth <= 1f || bakedHeight <= 1f
    ) {
        return false
    }
    val tol = tolerancePx.coerceAtLeast(0f)
    return rectLeft >= bakedLeft - tol &&
        rectTop >= bakedTop - tol &&
        (rectLeft + rectWidth) <= (bakedLeft + bakedWidth + tol) &&
        (rectTop + rectHeight) <= (bakedTop + bakedHeight + tol)
}

/**
 * Pure gate deciding whether [HalfResLiquidBackdropNode] should draw a translucent static glass
 * fallback fill when the caller expects live glass ([callerAllowsSampling] is `true`, not
 * self-recording) yet the source [LiquidBackdrop] is transiently unready on the first visible
 * frame (e.g. `reduceMotion` instant reveal before Layer 0 finishes its first re-enabled draw).
 */
internal fun shouldDrawUnreadyBackdropFallbackFill(
    callerAllowsSampling: Boolean,
    isRecordingSelf: Boolean,
    isBackdropReady: Boolean,
    alpha: Float,
): Boolean = callerAllowsSampling && !isRecordingSelf && !isBackdropReady && alpha.isFinite() && alpha > 0.001f
