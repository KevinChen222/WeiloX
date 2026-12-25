package com.amplayer.navidrome.core.liquidglass.optics

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackdropLayerRecordCacheTest {

    @Test
    fun `shouldRerecordStandaloneBackdropLayer skips re-record when frozen or idle and refreshes on epoch or scroll activity`() {
        // First draw always records.
        assertTrue(
            shouldRerecordStandaloneBackdropLayer(
                hasRecorded = false,
                sameLayerHandles = true,
                sameBackdropToken = true,
                layer0DrawEpoch = 1L,
                lastLayer0DrawEpoch = 1L,
                isLayer0Frozen = true,
                nowNs = 100L,
                layer0ActiveUntilNs = 0L,
                geometryOrEffectChanged = false,
            ),
        )

        // Frozen Layer 0 (Lyrics 2.5Hz throttle / Focus Mode) with unchanged epoch skips re-record
        // even if layer0ActiveUntilNs is still in the future.
        assertFalse(
            shouldRerecordStandaloneBackdropLayer(
                hasRecorded = true,
                sameLayerHandles = true,
                sameBackdropToken = true,
                layer0DrawEpoch = 6L,
                lastLayer0DrawEpoch = 6L,
                isLayer0Frozen = true,
                nowNs = 100L,
                layer0ActiveUntilNs = 500_000_000L,
                geometryOrEffectChanged = false,
            ),
        )

        // New Layer-0 draw epoch always triggers refresh (even if subsequently frozen).
        assertTrue(
            shouldRerecordStandaloneBackdropLayer(
                hasRecorded = true,
                sameLayerHandles = true,
                sameBackdropToken = true,
                layer0DrawEpoch = 7L,
                lastLayer0DrawEpoch = 6L,
                isLayer0Frozen = true,
                nowNs = 100L,
                layer0ActiveUntilNs = 0L,
                geometryOrEffectChanged = false,
            ),
        )

        // Unfrozen Layer 0 inside active scroll/touch grace window refreshes every frame at 120Hz.
        assertTrue(
            shouldRerecordStandaloneBackdropLayer(
                hasRecorded = true,
                sameLayerHandles = true,
                sameBackdropToken = true,
                layer0DrawEpoch = 6L,
                lastLayer0DrawEpoch = 6L,
                isLayer0Frozen = false,
                nowNs = 100L,
                layer0ActiveUntilNs = 200L,
                geometryOrEffectChanged = false,
            ),
        )

        // Unfrozen Layer 0 after grace window expires skips redundant blur/refraction re-records.
        assertFalse(
            shouldRerecordStandaloneBackdropLayer(
                hasRecorded = true,
                sameLayerHandles = true,
                sameBackdropToken = true,
                layer0DrawEpoch = 6L,
                lastLayer0DrawEpoch = 6L,
                isLayer0Frozen = false,
                nowNs = 300L,
                layer0ActiveUntilNs = 200L,
                geometryOrEffectChanged = false,
            ),
        )
    }

    @Test
    fun `BackdropLayerRecordCache detects position, size, layer handle, backdrop token, and invalidation changes`() {
        val cache = BackdropLayerRecordCache()
        val layer1 = Any()
        val layer2 = Any()
        val source1 = Any()
        val half1 = Any()
        val half2 = Any()
        val token1 = Any()
        val token2 = Any()

        assertTrue(
            cache.needsRecord(
                layerIdentity = layer1,
                secondaryLayerIdentity = source1,
                tertiaryLayerIdentity = half1,
                backdropToken = token1,
                layer0DrawEpoch = 10L,
                isLayer0Frozen = true,
                nowNs = 1_000L,
                layer0ActiveUntilNs = 0L,
                topLeft = Offset(100f, 50f),
                bottomRight = Offset(200f, 150f),
                layerW = 120,
                layerH = 120,
                secondaryW = 60,
                secondaryH = 60,
                variantFlag = true,
            ),
        )
        cache.markRecorded(
            layerIdentity = layer1,
            secondaryLayerIdentity = source1,
            tertiaryLayerIdentity = half1,
            backdropToken = token1,
            layer0DrawEpoch = 10L,
            topLeft = Offset(100f, 50f),
            bottomRight = Offset(200f, 150f),
            layerW = 120,
            layerH = 120,
            secondaryW = 60,
            secondaryH = 60,
            variantFlag = true,
        )

        // Exact hit skips re-record.
        assertFalse(
            cache.needsRecord(
                layerIdentity = layer1,
                secondaryLayerIdentity = source1,
                tertiaryLayerIdentity = half1,
                backdropToken = token1,
                layer0DrawEpoch = 10L,
                isLayer0Frozen = true,
                nowNs = 2_000L,
                layer0ActiveUntilNs = 0L,
                topLeft = Offset(100f, 50f),
                bottomRight = Offset(200f, 150f),
                layerW = 120,
                layerH = 120,
                secondaryW = 60,
                secondaryH = 60,
                variantFlag = true,
            ),
        )

        // Rotated 2-tier half-blur handle invalidates.
        assertTrue(
            cache.needsRecord(
                layerIdentity = layer1,
                secondaryLayerIdentity = source1,
                tertiaryLayerIdentity = half2,
                backdropToken = token1,
                layer0DrawEpoch = 10L,
                isLayer0Frozen = true,
                nowNs = 2_000L,
                layer0ActiveUntilNs = 0L,
                topLeft = Offset(100f, 50f),
                bottomRight = Offset(200f, 150f),
                layerW = 120,
                layerH = 120,
                secondaryW = 60,
                secondaryH = 60,
                variantFlag = true,
            ),
        )

        // Position move invalidates.
        assertTrue(
            cache.needsRecord(
                layerIdentity = layer1,
                secondaryLayerIdentity = source1,
                tertiaryLayerIdentity = half1,
                backdropToken = token1,
                layer0DrawEpoch = 10L,
                isLayer0Frozen = true,
                nowNs = 2_000L,
                layer0ActiveUntilNs = 0L,
                topLeft = Offset(101f, 50f),
                bottomRight = Offset(201f, 150f),
                layerW = 120,
                layerH = 120,
                secondaryW = 60,
                secondaryH = 60,
                variantFlag = true,
            ),
        )

        // Recreated layer handle invalidates.
        assertTrue(
            cache.needsRecord(
                layerIdentity = layer2,
                secondaryLayerIdentity = source1,
                tertiaryLayerIdentity = half1,
                backdropToken = token1,
                layer0DrawEpoch = 10L,
                isLayer0Frozen = true,
                nowNs = 2_000L,
                layer0ActiveUntilNs = 0L,
                topLeft = Offset(100f, 50f),
                bottomRight = Offset(200f, 150f),
                layerW = 120,
                layerH = 120,
                secondaryW = 60,
                secondaryH = 60,
                variantFlag = true,
            ),
        )

        // Swapped backdrop token invalidates.
        assertTrue(
            cache.needsRecord(
                layerIdentity = layer1,
                secondaryLayerIdentity = source1,
                tertiaryLayerIdentity = half1,
                backdropToken = token2,
                layer0DrawEpoch = 10L,
                isLayer0Frozen = true,
                nowNs = 2_000L,
                layer0ActiveUntilNs = 0L,
                topLeft = Offset(100f, 50f),
                bottomRight = Offset(200f, 150f),
                layerW = 120,
                layerH = 120,
                secondaryW = 60,
                secondaryH = 60,
                variantFlag = true,
            ),
        )

        // Explicit invalidate forces re-record on identical inputs.
        cache.invalidate()
        assertTrue(
            cache.needsRecord(
                layerIdentity = layer1,
                secondaryLayerIdentity = source1,
                tertiaryLayerIdentity = half1,
                backdropToken = token1,
                layer0DrawEpoch = 10L,
                isLayer0Frozen = true,
                nowNs = 2_000L,
                layer0ActiveUntilNs = 0L,
                topLeft = Offset(100f, 50f),
                bottomRight = Offset(200f, 150f),
                layerW = 120,
                layerH = 120,
                secondaryW = 60,
                secondaryH = 60,
                variantFlag = true,
            ),
        )
    }
}
