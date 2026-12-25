package com.amplayer.navidrome.core.miniplayer

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerCollapseDockClearanceTest {

    private val density = 2.625f
    private val fullRect = Rect(0f, 0f, 1080f, 2400f)
    private val miniContainer = Rect(42f, 2040f, 1038f, 2176f)
    private val miniArtwork = Rect(68f, 2060f, 162f, 2154f)
    private val heroArtwork = Rect(84f, 300f, 996f, 1212f)
    private val dockGapPx = 7f * density
    private val restingDockTopPx = miniContainer.bottom + dockGapPx

    @Test
    fun collapseContainerNeverOverlapsRestingBottomDockAcrossDescentAndCushion() {
        val velocities = listOf(0f, -1.5f, -3.2f, -5.5f)
        for (vel in velocities) {
            val profiles = MiniPlayerMorphEngine.selectCollapseProfiles(
                startProgress = 1f,
                initialVerticalVelocity = vel,
            )
            val traj = AmJellyPhysics.simulateSpringTrajectory(
                start = 1f,
                target = 0f,
                profile = profiles.vertical,
                initialVelocity = vel,
                durationSeconds = 0.85f,
                fps = 120,
            )
            for (i in traj.indices) {
                val rawP = traj[i]
                val frame = MiniPlayerMorphEngine.computeFrame(
                    rawProgress = rawP,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    miniContainerRect = miniContainer,
                    miniArtworkRect = miniArtwork,
                    fullContainerRect = fullRect,
                    targetArtworkRect = heroArtwork,
                    miniCornerRadiusPx = 68f,
                    screenCornerRadiusPx = 96f,
                    targetArtworkScale = 1f,
                    targetArtworkCornerDp = 12f,
                    densityPxPerDp = density,
                    isDragging = false,
                )
                // Once bottom dock begins appearing (p <= 0.35f) and throughout cushion rebound (p < 0f),
                // collapsing container bottom must stay strictly above the resting bottom dock top.
                if (rawP <= 0.35f) {
                    assertTrue(
                        "Collapse bottom (${frame.containerRect.bottom}) overlapped resting dock top ($restingDockTopPx) at vel=$vel frame=$i rawP=$rawP",
                        frame.containerRect.bottom < restingDockTopPx,
                    )
                }
                assertTrue(
                    "Artwork must remain contained inside container at vel=$vel frame=$i",
                    frame.artworkRect.bottom <= frame.containerRect.bottom + 0.5f &&
                        frame.artworkRect.top >= frame.containerRect.top - 0.5f,
                )
            }
        }
    }

    @Test
    fun extremeLowerBreachClampsBottomDipStrictlyInsideDockGap() {
        val frame = MiniPlayerMorphEngine.computeFrame(
            rawProgress = -0.25f,
            direction = MiniPlayerMorphDirection.COLLAPSING,
            miniContainerRect = miniContainer,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            targetArtworkRect = heroArtwork,
            miniCornerRadiusPx = 68f,
            screenCornerRadiusPx = 96f,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = density,
            isDragging = false,
        )
        val maxAllowedBottom = miniContainer.bottom + MiniPlayerMorphEngine.MAX_COLLAPSE_CUSHION_BOTTOM_DIP_DP * density + 0.1f
        assertTrue(
            "Extreme cushion bottom (${frame.containerRect.bottom}) must not exceed cap ($maxAllowedBottom)",
            frame.containerRect.bottom <= maxAllowedBottom,
        )
        assertTrue(
            "Extreme cushion bottom (${frame.containerRect.bottom}) must stay above dock top ($restingDockTopPx)",
            frame.containerRect.bottom < restingDockTopPx,
        )
    }
}
