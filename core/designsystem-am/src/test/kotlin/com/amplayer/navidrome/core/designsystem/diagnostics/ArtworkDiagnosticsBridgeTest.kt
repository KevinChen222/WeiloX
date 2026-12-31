package com.amplayer.navidrome.core.designsystem.diagnostics

import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ArtworkDiagnosticsBridgeTest {

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
        ArtworkDiagnosticsBridge.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
        ArtworkDiagnosticsBridge.reset()
    }

    @Test
    fun `cover and fluid recordings are complete no-ops when gate is zero`() {
        ArtworkDiagnosticsBridge.recordCoverLoadState(
            deferColdLoad = true,
            coverKey = "cover:s1:c1:400",
            tier = "grid_400",
            nowMonoNanos = 100L,
        )
        ArtworkDiagnosticsBridge.recordFluidPingPongState(
            activeSlot = 1,
            incomingProgress = 0.42f,
            pipeline = "agsl_shader",
            coverArtId = "c1",
            seedArgb = 0xFF123456.toInt(),
            nowMonoNanos = 200L,
        )
        ArtworkDiagnosticsBridge.recordPaletteComputed(
            coverArtId = "c1",
            seedArgb = 0xFF654321.toInt(),
            isAchromatic = true,
            nowMonoNanos = 300L,
        )

        val cover = ArtworkDiagnosticsBridge.snapshotCover()
        assertFalse(cover.deferColdLoad)
        assertEquals(ArtworkDiagnosticsBridge.ANIMATED_VIDEO_COVER_UNAVAILABLE, cover.animatedVideoCoverStatus)
        assertEquals(0L, cover.deferredLoadCount)
        assertNull(cover.activeCoverKey)
        assertEquals(0L, cover.updatedMonoNanos)

        val fluid = ArtworkDiagnosticsBridge.snapshotFluid()
        assertEquals(0, fluid.activeSlot)
        assertEquals(1f, fluid.incomingProgress, 1e-6f)
        assertEquals(0L, fluid.paletteRevision)
        assertEquals(0, fluid.seedArgb)
        assertEquals(ArtworkDiagnosticsBridge.PIPELINE_UNKNOWN, fluid.pipeline)
        assertEquals(0L, fluid.updatedMonoNanos)
    }

    @Test
    fun `cover and fluid gates remain strictly isolated from each other`() {
        DiagnosticsGate.enable(DiagnosticsGate.BIT_ARTWORK_COVER)
        ArtworkDiagnosticsBridge.recordCoverLoadState(
            deferColdLoad = true,
            coverKey = "cover:s1:c2:640",
            tier = "detail_640",
            nowMonoNanos = 1_000L,
        )
        ArtworkDiagnosticsBridge.recordFluidPingPongState(
            activeSlot = 1,
            incomingProgress = 0.5f,
            pipeline = "agsl_shader",
            coverArtId = "c2",
            seedArgb = 0xFFABCDEF.toInt(),
            nowMonoNanos = 1_100L,
        )

        val cover = ArtworkDiagnosticsBridge.snapshotCover()
        assertTrue(cover.deferColdLoad)
        assertEquals("unavailable", cover.animatedVideoCoverStatus)
        assertEquals("cover:s1:c2:640", cover.activeCoverKey)
        assertEquals("detail_640", cover.activeTier)
        assertEquals(1L, cover.deferredLoadCount)
        assertEquals(1_000L, cover.updatedMonoNanos)

        val fluidWhileCoverOnly = ArtworkDiagnosticsBridge.snapshotFluid()
        assertEquals(0, fluidWhileCoverOnly.activeSlot)
        assertEquals(0L, fluidWhileCoverOnly.paletteRevision)
        assertEquals(ArtworkDiagnosticsBridge.PIPELINE_UNKNOWN, fluidWhileCoverOnly.pipeline)

        DiagnosticsGate.setMask(DiagnosticsGate.BIT_ARTWORK_FLUID)
        ArtworkDiagnosticsBridge.recordCoverLoadState(
            deferColdLoad = false,
            coverKey = "cover:s1:ignored:240",
            tier = "thumbnail_240",
            nowMonoNanos = 2_000L,
        )
        ArtworkDiagnosticsBridge.recordFluidPingPongState(
            activeSlot = 1,
            incomingProgress = 0.35f,
            coverArtId = "c9",
            nowMonoNanos = 2_100L,
        )
        ArtworkDiagnosticsBridge.recordFluidPipelineState(
            pipeline = "agsl_shader",
            incomingProgress = 0.85f,
            seedArgb = 0xFF336699.toInt(),
            coverArtId = "c9",
            nowMonoNanos = 2_200L,
        )
        ArtworkDiagnosticsBridge.recordPaletteComputed(
            coverArtId = "c9",
            seedArgb = 0xFF224466.toInt(),
            isAchromatic = false,
            nowMonoNanos = 2_300L,
        )

        assertEquals("cover:s1:c2:640", ArtworkDiagnosticsBridge.snapshotCover().activeCoverKey)

        val fluid = ArtworkDiagnosticsBridge.snapshotFluid()
        assertEquals(1, fluid.activeSlot)
        assertEquals(0.85f, fluid.incomingProgress, 1e-6f)
        assertEquals(1L, fluid.paletteRevision)
        assertEquals(0xFF224466.toInt(), fluid.seedArgb)
        assertEquals("agsl_shader", fluid.pipeline)
        assertEquals("c9", fluid.coverArtId)
        assertFalse(fluid.isAchromatic)
        assertEquals(2_300L, fluid.updatedMonoNanos)
    }

    @Test
    fun `active backdrop registry enforces PLAYER over ALBUM over FLUID priority and merges into snapshotFluid`() {
        val fluidToken = Any()
        val albumToken = Any()
        val playerToken = Any()

        // Register while gate is 0 (app running normally before diagnostics session starts)
        ArtworkDiagnosticsBridge.registerActiveBackdropSeed(
            owner = ActiveBackdropOwner.FLUID,
            coverArtId = "cov-fluid",
            seedArgb = 0xFF102030.toInt(),
            pipeline = "agsl_shader",
            isAchromatic = false,
            token = fluidToken,
            nowMonoNanos = 100L,
        )
        // Zero seedArgb is ignored; identical re-registration does not bump revision
        ArtworkDiagnosticsBridge.registerActiveBackdropSeed(
            owner = ActiveBackdropOwner.FLUID,
            coverArtId = "cov-fluid",
            seedArgb = 0,
            pipeline = "agsl_shader",
            token = fluidToken,
            nowMonoNanos = 110L,
        )
        ArtworkDiagnosticsBridge.registerActiveBackdropSeed(
            owner = ActiveBackdropOwner.FLUID,
            coverArtId = "cov-fluid",
            seedArgb = 0xFF102030.toInt(),
            pipeline = "agsl_shader",
            isAchromatic = false,
            token = fluidToken,
            nowMonoNanos = 120L,
        )

        DiagnosticsGate.enable(DiagnosticsGate.BIT_ARTWORK_FLUID)
        val fluidSnap = ArtworkDiagnosticsBridge.snapshotFluid()
        assertEquals(0xFF102030.toInt(), fluidSnap.seedArgb)
        assertEquals("agsl_shader", fluidSnap.pipeline)
        assertEquals("cov-fluid", fluidSnap.coverArtId)
        assertEquals(1L, fluidSnap.paletteRevision)

        // ALBUM overrides FLUID
        ArtworkDiagnosticsBridge.registerActiveBackdropSeed(
            owner = ActiveBackdropOwner.ALBUM,
            coverArtId = "cov-album",
            seedArgb = 0xFF204060.toInt(),
            pipeline = ArtworkDiagnosticsBridge.PIPELINE_ANIMATED_MELT_BACKDROP,
            isAchromatic = false,
            token = albumToken,
            nowMonoNanos = 200L,
        )
        val albumSnap = ArtworkDiagnosticsBridge.snapshotFluid()
        assertEquals(0xFF204060.toInt(), albumSnap.seedArgb)
        assertEquals(ArtworkDiagnosticsBridge.PIPELINE_ANIMATED_MELT_BACKDROP, albumSnap.pipeline)
        assertEquals("cov-album", albumSnap.coverArtId)
        assertEquals(2L, albumSnap.paletteRevision)

        // PLAYER overrides ALBUM
        ArtworkDiagnosticsBridge.registerActiveBackdropSeed(
            owner = ActiveBackdropOwner.PLAYER,
            coverArtId = "cov-player",
            seedArgb = 0xFF445566.toInt(),
            pipeline = ArtworkDiagnosticsBridge.PIPELINE_ANIMATED_MELT_BACKDROP,
            isAchromatic = true,
            token = playerToken,
            nowMonoNanos = 300L,
        )
        val playerSnap = ArtworkDiagnosticsBridge.snapshotFluid()
        assertEquals(0xFF445566.toInt(), playerSnap.seedArgb)
        assertEquals(ArtworkDiagnosticsBridge.PIPELINE_ANIMATED_MELT_BACKDROP, playerSnap.pipeline)
        assertEquals("cov-player", playerSnap.coverArtId)
        assertTrue(playerSnap.isAchromatic)
        assertEquals(3L, playerSnap.paletteRevision)

        // Token-safe clear: stale token cannot clear PLAYER; matching token falls back to ALBUM
        ArtworkDiagnosticsBridge.clearActiveBackdropSeed(ActiveBackdropOwner.PLAYER, Any())
        assertEquals(0xFF445566.toInt(), ArtworkDiagnosticsBridge.snapshotFluid().seedArgb)
        ArtworkDiagnosticsBridge.clearActiveBackdropSeed(ActiveBackdropOwner.PLAYER, playerToken)
        assertEquals(0xFF204060.toInt(), ArtworkDiagnosticsBridge.snapshotFluid().seedArgb)

        // Clearing ALBUM falls back to FLUID; newer gated palette record overrides older active slot
        ArtworkDiagnosticsBridge.clearActiveBackdropSeed(ActiveBackdropOwner.ALBUM, albumToken)
        assertEquals(0xFF102030.toInt(), ArtworkDiagnosticsBridge.snapshotFluid().seedArgb)
        ArtworkDiagnosticsBridge.recordPaletteComputed(
            coverArtId = "cov-gated",
            seedArgb = 0xFF99AABB.toInt(),
            isAchromatic = true,
            nowMonoNanos = 500L,
        )
        val gatedNewerSnap = ArtworkDiagnosticsBridge.snapshotFluid()
        assertEquals(0xFF99AABB.toInt(), gatedNewerSnap.seedArgb)
        assertEquals("agsl_shader", gatedNewerSnap.pipeline)
        assertEquals("cov-gated", gatedNewerSnap.coverArtId)
        assertTrue(gatedNewerSnap.isAchromatic)
        assertTrue(gatedNewerSnap.paletteRevision >= 1L)
    }
}
