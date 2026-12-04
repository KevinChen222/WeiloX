package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidMenuTargetAndSessionTest {

    private fun buildSampleRegistry(): LiquidMenuTargetRegistry {
        val registry = LiquidMenuTargetRegistry()
        registry.updatePanelFrame(
            originInRoot = Offset(300f, 200f),
            widthPx = 708f, // 236dp @ 3x
            heightPx = 900f,
        )
        // Top 3-column quick-action tiles (concentric corner radius ~24dp = 72px)
        registry.register(
            LiquidMenuTarget(
                id = "quick_add",
                boundsInContainer = Rect(24f, 24f, 236f, 198f),
                cornerRadiusPx = 72f,
            ),
        )
        registry.register(
            LiquidMenuTarget(
                id = "quick_favorite",
                boundsInContainer = Rect(248f, 24f, 460f, 198f),
                cornerRadiusPx = 72f,
            ),
        )
        registry.register(
            LiquidMenuTarget(
                id = "quick_share",
                boundsInContainer = Rect(472f, 24f, 684f, 198f),
                cornerRadiusPx = 72f,
            ),
        )
        // 1-line row (full capsule radius = height / 2)
        registry.register(
            LiquidMenuTarget(
                id = "add_to_playlist",
                boundsInContainer = Rect(24f, 222f, 684f, 354f),
                cornerRadiusPx = 66f,
            ),
        )
        // 2-line row (full capsule radius = height / 2)
        registry.register(
            LiquidMenuTarget(
                id = "go_to_album",
                boundsInContainer = Rect(24f, 378f, 684f, 546f),
                cornerRadiusPx = 84f,
            ),
        )
        // Disabled target should never hit-test
        registry.register(
            LiquidMenuTarget(
                id = "disabled_row",
                boundsInContainer = Rect(24f, 550f, 684f, 682f),
                cornerRadiusPx = 66f,
                isEnabled = false,
            ),
        )
        return registry
    }

    @Test
    fun hitTestsAcrossThreeColumnQuickRowSingleLineTwoLineAndDisabledTargets() {
        val registry = buildSampleRegistry()

        // Root coordinate = panelOrigin (300, 200) + local coordinate
        assertEquals("quick_add", registry.hitTestInRoot(Offset(300f + 100f, 200f + 100f))?.id)
        assertEquals("quick_favorite", registry.hitTestInRoot(Offset(300f + 350f, 200f + 100f))?.id)
        assertEquals("quick_share", registry.hitTestInRoot(Offset(300f + 580f, 200f + 100f))?.id)
        assertEquals("add_to_playlist", registry.hitTestInRoot(Offset(300f + 300f, 200f + 290f))?.id)
        assertEquals("go_to_album", registry.hitTestInRoot(Offset(300f + 300f, 200f + 460f))?.id)
        assertNull("Disabled row must not hit-test", registry.hitTestInRoot(Offset(300f + 300f, 200f + 600f)))
        assertNull("Outside panel must return null", registry.hitTestInRoot(Offset(50f, 50f)))
    }

    @Test
    fun readinessGateDelaysHoverUntilContentProgressUnlocksScrubbing() {
        val registry = buildSampleRegistry()
        val session = LiquidMenuDragSession()
        session.targetRegistry = registry

        val token = Any()
        val pointOnShare = Offset(300f + 580f, 200f + 100f)

        session.beginDrag(
            token = token,
            originInRoot = Offset(950f, 150f),
            initialPositionInRoot = pointOnShare,
            movedBeyondThreshold = true,
        )

        // Not ready yet -> hoveredTargetId stays null
        assertNull(session.hoveredTargetId)

        // Unlock readiness once morph passes 0.45f -> immediately resolves live drag position
        session.updateMenuReadyForScrub(true)
        assertEquals("quick_share", session.hoveredTargetId)
    }

    @Test
    fun holdOpenAndLiftAtTriggerKeepsMenuOpenWithoutCommittingOrDismissing() {
        val registry = buildSampleRegistry()
        val session = LiquidMenuDragSession()
        session.targetRegistry = registry
        session.updateMenuReadyForScrub(true)

        var committed: String? = null
        var releasedOutsideCount = 0
        session.onCommitHovered = { committed = it }
        session.onReleaseOutside = { releasedOutsideCount++ }

        val token = Any()
        val triggerPos = Offset(980f, 150f) // outside panel targets, on trigger
        session.beginDrag(
            token = token,
            originInRoot = triggerPos,
            initialPositionInRoot = triggerPos,
            movedBeyondThreshold = false,
        )
        // Small micro-jitter under dragThresholdPx (18px)
        session.updateDrag(token, triggerPos + Offset(2f, 3f), dragThresholdPx = 18f)

        val outcome = session.finishDrag(token, triggerPos + Offset(2f, 3f))
        assertEquals(LiquidMenuDragOutcome.StayOpenAtTrigger, outcome)
        assertNull(committed)
        assertEquals(0, releasedOutsideCount)
        assertFalse(session.isDragging)
    }

    @Test
    fun dragOntoTargetAndLiftCommitsHoveredTarget() {
        val registry = buildSampleRegistry()
        val session = LiquidMenuDragSession()
        session.targetRegistry = registry
        session.updateMenuReadyForScrub(true)

        var committed: String? = null
        var releasedOutsideCount = 0
        session.onCommitHovered = { committed = it }
        session.onReleaseOutside = { releasedOutsideCount++ }

        val token = Any()
        val triggerPos = Offset(980f, 150f)
        val albumRowPos = Offset(300f + 320f, 200f + 460f)

        session.beginDrag(token, originInRoot = triggerPos)
        session.updateDrag(token, albumRowPos, dragThresholdPx = 18f)
        assertEquals("go_to_album", session.hoveredTargetId)

        val outcome = session.finishDrag(token, albumRowPos)
        assertEquals(LiquidMenuDragOutcome.Committed("go_to_album"), outcome)
        assertEquals("go_to_album", committed)
        assertEquals(0, releasedOutsideCount)
        assertNull(session.hoveredTargetId)
        assertFalse(session.isDragging)
    }

    @Test
    fun dragAwayAndReleaseOutsideInvokesReleaseOutsideCallback() {
        val registry = buildSampleRegistry()
        val session = LiquidMenuDragSession()
        session.targetRegistry = registry
        session.updateMenuReadyForScrub(true)

        var committed: String? = null
        var releasedOutsideCount = 0
        session.onCommitHovered = { committed = it }
        session.onReleaseOutside = { releasedOutsideCount++ }

        val token = Any()
        val triggerPos = Offset(980f, 150f)
        val insidePos = Offset(300f + 320f, 200f + 290f)
        val outsidePos = Offset(300f + 320f, 200f + 1100f)

        session.beginDrag(token, originInRoot = triggerPos)
        session.updateDrag(token, insidePos, dragThresholdPx = 18f)
        assertEquals("add_to_playlist", session.hoveredTargetId)

        session.updateDrag(token, outsidePos, dragThresholdPx = 18f)
        assertNull(session.hoveredTargetId)

        val outcome = session.finishDrag(token, outsidePos)
        assertEquals(LiquidMenuDragOutcome.ReleasedOutside, outcome)
        assertNull(committed)
        assertEquals(1, releasedOutsideCount)
    }

    @Test
    fun cancelDragAndForeignTokenAreHandledSafely() {
        val registry = buildSampleRegistry()
        val session = LiquidMenuDragSession()
        session.targetRegistry = registry
        session.updateMenuReadyForScrub(true)

        var callbackFired = false
        session.onCommitHovered = { callbackFired = true }
        session.onReleaseOutside = { callbackFired = true }

        val owner = Any()
        val stranger = Any()
        session.beginDrag(owner, Offset(980f, 150f))
        assertEquals(LiquidMenuDragOutcome.Ignored, session.finishDrag(stranger))
        assertTrue(session.isDragging)

        session.cancelDrag(owner)
        assertFalse(session.isDragging)
        assertNull(session.hoveredTargetId)
        assertFalse(callbackFired)
    }

    @Test
    fun outOfOrderChildRegistrationRecomputesUntransformedBoundsOnceContainerAttaches() {
        val registry = LiquidMenuTargetRegistry()
        registry.updatePanelFrame(
            originInRoot = Offset(300f, 200f),
            widthPx = 708f,
            heightPx = 900f,
        )

        val expectedRowBounds = Rect(24f, 222f, 684f, 354f)
        val fakeChild = FakeLayoutCoordinates(size = IntSize(660, 132))
        val fakeContainer = FakeLayoutCoordinates(
            size = IntSize(708, 900),
            childBoxes = mapOf(fakeChild to expectedRowBounds),
        )

        // Child registers BEFORE container onPlaced attaches (after clear())
        registry.registerLayoutNode(
            id = "add_to_playlist",
            childCoords = fakeChild,
            explicitCornerRadiusPx = null,
            enabled = true,
        )
        assertNull("Target must not bake scaled fallback bounds before container attaches", registry.get("add_to_playlist"))

        // Container onPlaced attaches -> immediately resolves exact untransformed local rect
        registry.setContainerCoordinates(fakeContainer)
        val resolved = registry.get("add_to_playlist")
        assertEquals(expectedRowBounds, resolved?.boundsInContainer)
        assertEquals(66f, resolved?.cornerRadiusPx ?: 0f, 0.01f)
        assertEquals("add_to_playlist", registry.hitTestInRoot(Offset(300f + 300f, 200f + 290f))?.id)
    }

    @Test
    fun setContainerCoordinatesSkipsRedundantBoundsRecomputeWhenContainerSizeIsUnchanged() {
        val registry = LiquidMenuTargetRegistry()
        val childBox = Rect(24f, 100f, 684f, 232f)
        val child = FakeLayoutCoordinates(size = IntSize(660, 132))
        val container = FakeLayoutCoordinates(
            size = IntSize(708, 900),
            childBoxes = mapOf(child to childBox),
        )

        registry.setContainerCoordinates(container)
        registry.registerLayoutNode("row_1", child, null, enabled = true)
        assertEquals(1, container.localBoundingBoxCalls)

        // Repeated onPlaced calls at the same container size during 120Hz shell movement must not
        // re-query localBoundingBoxOf for already-resolved targets.
        registry.setContainerCoordinates(container)
        registry.setContainerCoordinates(container)
        assertEquals(1, container.localBoundingBoxCalls)

        // Resizing the container forces recomputation as expected.
        val resizedContainer = FakeLayoutCoordinates(
            size = IntSize(708, 960),
            childBoxes = mapOf(child to childBox),
        )
        registry.setContainerCoordinates(resizedContainer)
        assertEquals(1, resizedContainer.localBoundingBoxCalls)
    }

    @Test
    fun dragHitTestBridgesSectionDividersQuickStripGapsAndSidePaddingWhileRejectingDisabledAndOutside() {
        val registry = buildSampleRegistry()

        // 1. Section divider between add_to_playlist (bottom=354) and go_to_album (top=378):
        // strict hitTestInRoot returns null, while drag hit-test bridges seamlessly at midpoint (366)
        assertNull(registry.hitTestInRoot(Offset(300f + 350f, 200f + 362f)))
        assertEquals("add_to_playlist", registry.hitTestForDragInRoot(Offset(300f + 350f, 200f + 362f))?.id)
        assertEquals("go_to_album", registry.hitTestForDragInRoot(Offset(300f + 350f, 200f + 370f))?.id)

        // 2. Quick-strip to action-list gap (y=198..222): bridges cleanly without dropping hover
        assertEquals("quick_favorite", registry.hitTestForDragInRoot(Offset(300f + 350f, 200f + 206f))?.id)
        assertEquals("add_to_playlist", registry.hitTestForDragInRoot(Offset(300f + 350f, 200f + 216f))?.id)

        // 3. Inter-tile horizontal gap between quick_add (right=236) and quick_favorite (left=248)
        assertEquals("quick_add", registry.hitTestForDragInRoot(Offset(300f + 240f, 200f + 100f))?.id)
        assertEquals("quick_favorite", registry.hitTestForDragInRoot(Offset(300f + 244f, 200f + 100f))?.id)

        // 4. Inner horizontal panel side padding (x=12 inside 0..24 left inset) bridges to row
        assertEquals("add_to_playlist", registry.hitTestForDragInRoot(Offset(300f + 12f, 200f + 290f))?.id)

        // 5. Disabled row, non-interactive header area above top target, and outside panel remain null
        assertNull("Disabled row must still reject drag hit", registry.hitTestForDragInRoot(Offset(300f + 350f, 200f + 600f)))
        assertNull("Above enabled targets envelope (header area) returns null", registry.hitTestForDragInRoot(Offset(300f + 350f, 200f + 8f)))
        assertNull("Outside left wall returns null", registry.hitTestForDragInRoot(Offset(300f - 20f, 200f + 290f)))
        assertNull("Outside bottom returns null", registry.hitTestForDragInRoot(Offset(300f + 350f, 200f + 1100f)))

        // 6. Drag session wired to hitTestForDragInRoot never drops hoveredTargetId when scrubbing across divider
        val session = LiquidMenuDragSession()
        session.targetRegistry = registry
        session.updateMenuReadyForScrub(true)
        val token = Any()
        session.beginDrag(token, originInRoot = Offset(300f + 350f, 200f + 290f))
        assertEquals("add_to_playlist", session.hoveredTargetId)

        session.updateDrag(token, Offset(300f + 350f, 200f + 362f))
        assertEquals("add_to_playlist", session.hoveredTargetId)

        session.updateDrag(token, Offset(300f + 350f, 200f + 370f))
        assertEquals("go_to_album", session.hoveredTargetId)
    }

    @Test
    fun notifyImmediateDismissClearsOverlayAnchorDragStateAndIncrementsEpoch() {
        val registry = buildSampleRegistry()
        val session = LiquidMenuDragSession()
        session.targetRegistry = registry
        val anchorBounds = Rect(78f, 1480f, 810f, 1620f)
        val triggerToken = Any()
        val dragToken = Any()

        session.notifyTriggerOpening(
            triggerToken = triggerToken,
            anchorId = "now_playing_controls_goto",
            anchorBoundsInRoot = anchorBounds,
        )
        session.updateOverlayVisibility(
            visible = true,
            anchorId = "now_playing_controls_goto",
            anchorBoundsInRoot = anchorBounds,
        )
        session.updateMountedAnchor(
            anchorId = "now_playing_controls_goto",
            anchorBoundsInRoot = anchorBounds,
            hidden = true,
        )
        session.updateMenuReadyForScrub(true)
        session.beginDrag(
            token = dragToken,
            originInRoot = Offset(300f + 350f, 200f + 460f),
            initialPositionInRoot = Offset(300f + 350f, 200f + 460f),
            movedBeyondThreshold = true,
        )

        assertEquals(0L, session.immediateDismissEpoch)
        assertTrue(session.isOverlayVisible)
        assertTrue(session.isOverlayHidingSource)
        assertTrue(session.isDragging)
        assertEquals("go_to_album", session.hoveredTargetId)

        session.notifyImmediateDismiss()

        assertEquals(1L, session.immediateDismissEpoch)
        assertFalse(session.isOverlayVisible)
        assertFalse(session.isOverlayHidingSource)
        assertFalse(session.isMenuReadyForScrub)
        assertFalse(session.isDragging)
        assertNull(session.activeAnchorId)
        assertNull(session.activeAnchorBoundsInRoot)
        assertNull(session.mountedAnchorId)
        assertNull(session.mountedAnchorBoundsInRoot)
        assertNull(session.hoveredTargetId)
    }

    @Test
    fun panelDragLifecycleUnifiesTokenAcrossPreviewClaimFinishAndCancellation() {
        val registry = buildSampleRegistry()
        val session = LiquidMenuDragSession()
        session.targetRegistry = registry
        session.updateMenuReadyForScrub(true)

        val commits = mutableListOf<String>()
        session.onCommitHovered = { commits += it }

        val origin = Offset(300f + 300f, 200f + 290f) // add_to_playlist
        val albumRow = Offset(300f + 300f, 200f + 460f) // go_to_album

        // 1. Preview -> claim -> update -> finish commits hovered target with the same token
        val lifecycle1 = LiquidMenuPanelDragLifecycle(session)
        lifecycle1.previewHover(origin)
        assertEquals("add_to_playlist", session.hoveredTargetId)
        assertFalse(lifecycle1.hasClaimedDrag)

        lifecycle1.claimDrag(originInRoot = origin, initialPositionInRoot = origin)
        assertTrue(lifecycle1.hasClaimedDrag)
        assertTrue(session.isDragging)

        lifecycle1.updateDrag(albumRow, dragThresholdPx = 18f)
        assertEquals("go_to_album", session.hoveredTargetId)

        val outcome = lifecycle1.finishDrag(albumRow)
        assertEquals(LiquidMenuDragOutcome.Committed("go_to_album"), outcome)
        assertEquals(listOf("go_to_album"), commits)
        assertTrue(lifecycle1.isFinished)
        // cancelIfUnfinished after normal finish is a strict no-op
        lifecycle1.cancelIfUnfinished()
        assertFalse(session.isDragging)

        // 2. Preview-only gesture cancelled abruptly clears preview without committing
        val lifecycle2 = LiquidMenuPanelDragLifecycle(session)
        lifecycle2.previewHover(origin)
        assertEquals("add_to_playlist", session.hoveredTargetId)
        lifecycle2.cancelIfUnfinished()
        assertNull(session.hoveredTargetId)
        assertFalse(session.isDragging)
        assertEquals(listOf("go_to_album"), commits)

        // 3. Claimed drag cancelled mid-flight cancels only its own token and never commits
        val lifecycle3 = LiquidMenuPanelDragLifecycle(session)
        lifecycle3.claimDrag(originInRoot = origin, initialPositionInRoot = albumRow)
        assertTrue(session.isDragging)
        lifecycle3.cancelIfUnfinished()
        assertFalse(session.isDragging)
        assertNull(session.hoveredTargetId)
        assertEquals(listOf("go_to_album"), commits)

        // 4. Quick-tap commit via session begins & finishes atomically on one token
        val lifecycle4 = LiquidMenuPanelDragLifecycle(session)
        assertEquals(
            LiquidMenuDragOutcome.Committed("add_to_playlist"),
            lifecycle4.commitQuickTap(originInRoot = origin, finalPositionInRoot = origin),
        )
        assertEquals(listOf("go_to_album", "add_to_playlist"), commits)
    }

    @Test
    fun flushButtonOriginAntiMisclickSuppressesHoverAndCommitAtOriginalButtonWhilePreservingDragSelect() {
        val registry = buildSampleRegistry()
        val session = LiquidMenuDragSession()
        session.targetRegistry = registry

        // Original compact `...` button overlaps the top-right quick-action tile ("quick_share": x=772..984, y=224..398)
        val buttonRect = Rect(left = 860f, top = 200f, right = 1008f, bottom = 332f)
        val triggerToken = Any()
        session.notifyTriggerOpening(
            triggerToken = triggerToken,
            anchorId = "detail_more",
            anchorBoundsInRoot = buttonRect,
            triggerButtonBoundsInRoot = buttonRect,
        )
        session.updateOverlayVisibility(
            visible = true,
            anchorId = "detail_more",
            anchorBoundsInRoot = buttonRect,
        )
        session.updateMenuReadyForScrub(true)

        val committed = mutableListOf<String>()
        session.onCommitHovered = { committed += it }

        val pointOnOverlappedButton = Offset(920f, 270f) // inside BOTH buttonRect AND quick_share!
        assertEquals("quick_share", registry.hitTestInRoot(pointOnOverlappedButton)?.id)

        // 1. Panel previewHover inside original button rect must suppress hover highlight
        val previewToken = Any()
        session.previewHover(previewToken, pointOnOverlappedButton)
        assertNull("Preview hover must be suppressed inside original button rect", session.hoveredTargetId)

        // Tap inside original button rect resolves strictly to DISMISS_AT_ANCHOR (never invokes quick_share)
        assertEquals(
            PanelQuickTapAction.DISMISS_AT_ANCHOR,
            LiquidMenuTapPolicy.evaluatePanelQuickTap(
                downInRoot = pointOnOverlappedButton,
                upInRoot = pointOnOverlappedButton + Offset(3f, 2f),
                anchorBoundsInRoot = session.resolveDismissZoneBoundsInRoot(buttonRect, "detail_more"),
                isMenuReadyForScrub = true,
                hitTargetId = "quick_share",
                commitQuickTapViaSession = true,
                anchorSlopPx = 24f,
            ),
        )

        // 2. Trigger-initiated hold-open with finger resting on original button must NOT hover or commit
        // the overlapped quick_share item when lifted without dragging.
        val holdToken = Any()
        session.beginDrag(
            token = holdToken,
            originInRoot = pointOnOverlappedButton,
            initialPositionInRoot = pointOnOverlappedButton,
            movedBeyondThreshold = false,
            panelInitiated = false,
        )
        assertNull("Hold-open at original button must suppress hover on overlapped item", session.hoveredTargetId)
        session.updateDrag(holdToken, pointOnOverlappedButton + Offset(4f, 4f), dragThresholdPx = 18f)
        assertNull("Small jitter under threshold inside original button must stay unhovered", session.hoveredTargetId)
        assertEquals(
            LiquidMenuDragOutcome.StayOpenAtTrigger,
            session.finishDrag(holdToken, pointOnOverlappedButton + Offset(4f, 4f)),
        )
        assertTrue("Lifting in place at original button must not commit any action", committed.isEmpty())

        // 3. Trigger-initiated press-and-hold drag past threshold onto another row (or scrubbing back) commits cleanly
        val dragToken = Any()
        val albumRowPoint = Offset(300f + 320f, 200f + 460f)
        session.beginDrag(
            token = dragToken,
            originInRoot = pointOnOverlappedButton,
            initialPositionInRoot = pointOnOverlappedButton,
            movedBeyondThreshold = false,
            panelInitiated = false,
        )
        session.updateDrag(dragToken, albumRowPoint, dragThresholdPx = 18f)
        assertEquals("go_to_album", session.hoveredTargetId)
        assertEquals(
            LiquidMenuDragOutcome.Committed("go_to_album"),
            session.finishDrag(dragToken, albumRowPoint),
        )
        assertEquals(listOf("go_to_album"), committed)
    }

    private class FakeLayoutCoordinates(
        override val size: IntSize,
        private val childBoxes: Map<LayoutCoordinates, Rect> = emptyMap(),
    ) : LayoutCoordinates {
        var localBoundingBoxCalls: Int = 0
            private set

        override val providedAlignmentLines: Set<AlignmentLine> = emptySet()
        override val parentLayoutCoordinates: LayoutCoordinates? = null
        override val parentCoordinates: LayoutCoordinates? = null
        override val isAttached: Boolean = true

        override fun windowToLocal(relativeToWindow: Offset): Offset = relativeToWindow
        override fun localToWindow(relativeToLocal: Offset): Offset = relativeToLocal
        override fun localToRoot(relativeToLocal: Offset): Offset = relativeToLocal
        override fun localPositionOf(sourceCoordinates: LayoutCoordinates, relativeToSource: Offset): Offset =
            childBoxes[sourceCoordinates]?.topLeft?.plus(relativeToSource) ?: relativeToSource

        override fun localBoundingBoxOf(sourceCoordinates: LayoutCoordinates, clipBounds: Boolean): Rect {
            localBoundingBoxCalls += 1
            return childBoxes[sourceCoordinates] ?: Rect.Zero
        }

        override fun get(alignmentLine: AlignmentLine): Int = AlignmentLine.Unspecified
    }
}
