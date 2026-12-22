package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.ui.LibrarySubPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IosNavTransitionStateTest {

    private fun sampleAnchorRect(left: Float = 40f): AnchorCardHostRect = AnchorCardHostRect(
        left = left,
        top = 560f,
        right = left + 480f,
        bottom = 960f,
        cornerRadiusDp = 18f,
    )

    private fun sampleTitleZoomSource(
        sourceId: String = "library_cat_songs",
        label: String = "Songs",
    ): LibraryTitleZoomSourceHostGeometry = LibraryTitleZoomSourceHostGeometry(
        payload = LibraryTitleZoomSourcePayload(
            key = LibraryTitleZoomKey.Category(LibrarySubPage.ALL_SONGS),
            parentRoute = BrowseRoute.TabRoot,
            sourceId = sourceId,
            label = label,
            textStyle = TextStyle(fontSize = 18.sp),
            textColor = Color.Black,
        ),
        titleRectInHost = Rect(168f, 520f, 640f, 588f),
        iconRectInHost = Rect(72f, 514f, 156f, 598f),
        rowRectInHost = Rect(60f, 488f, 1020f, 624f),
    )

    private fun sampleTitleZoomTarget(
        label: String = "Songs",
    ): LibraryTitleZoomTargetHostGeometry = LibraryTitleZoomTargetHostGeometry(
        key = LibraryTitleZoomKey.Category(LibrarySubPage.ALL_SONGS),
        label = label,
        titleRectInHost = Rect(48f, 160f, 420f, 240f),
        textStyle = TextStyle(fontSize = 32.sp),
        textColor = Color.Black,
    )

    @Test
    fun midFlightInterruptionAToBByCProtectsNewLayerFromStaleCompletion() {
        val anchorB = sampleAnchorRect(left = 24f)
        val anchorC = sampleAnchorRect(left = 120f)
        val titleSourceC = sampleTitleZoomSource(sourceId = "library_cat_c", label = "Albums")
        val titleTargetC = sampleTitleZoomTarget(label = "Albums")

        // Case 1: A -> B (ANCHOR_EXPAND v1) interrupted mid-flight by C (LIBRARY_TITLE_EXPAND v2)
        val state = IosNavTransitionState(initialState = "A", initialKey = "A")
        assertTrue(
            state.onTargetChanged(
                nextState = "B",
                nextKey = "B",
                isRootSwitch = false,
                isForward = true,
                currentProgress = 1f,
                anchorRect = anchorB,
            ),
        )
        assertEquals(1, state.transitionVersion)
        assertEquals("A", state.outgoingKey)
        assertEquals("B", state.activeKey)
        assertEquals(NavTransitionMode.ANCHOR_EXPAND, state.mode)
        assertEquals(anchorB, state.activeAnchorRect)

        assertTrue(
            state.onTargetChanged(
                nextState = "C",
                nextKey = "C",
                isRootSwitch = false,
                isForward = true,
                currentProgress = 0.42f,
                titleZoomSource = titleSourceC,
                titleZoomTarget = titleTargetC,
            ),
        )
        assertEquals(2, state.transitionVersion)
        assertEquals("B", state.outgoingState)
        assertEquals("B", state.outgoingKey)
        assertEquals("C", state.activeState)
        assertEquals("C", state.activeKey)
        assertEquals(NavTransitionMode.LIBRARY_TITLE_EXPAND, state.mode)
        assertEquals(0f, state.pendingStartProgress, 1e-4f)
        assertNull(state.activeAnchorRect)
        assertEquals(titleSourceC, state.activeTitleZoomSource)
        assertEquals(titleTargetC, state.activeTitleZoomTarget)

        // Stale v1 completion must never clear C's outgoing layer or title-zoom geometry.
        state.onTransitionFinished(completedVersion = 1)
        assertTrue(state.isTransitioning)
        assertEquals("B", state.outgoingState)
        assertEquals("B", state.outgoingKey)
        assertEquals(titleSourceC, state.activeTitleZoomSource)
        assertEquals(titleTargetC, state.activeTitleZoomTarget)

        // Current v2 completion clears all in-flight state cleanly.
        state.onTransitionFinished(completedVersion = 2)
        assertFalse(state.isTransitioning)
        assertNull(state.outgoingState)
        assertNull(state.outgoingKey)
        assertNull(state.activeAnchorRect)
        assertNull(state.activeTitleZoomSource)
        assertNull(state.activeTitleZoomTarget)
        assertEquals(0f, state.activeLayerZIndex(), 1e-4f)

        // Case 2: A -> B (v1) interrupted mid-flight by suppressed override PUSH to C (v2)
        val suppressedState = IosNavTransitionState(initialState = "A", initialKey = "A")
        suppressedState.onTargetChanged(
            nextState = "B",
            nextKey = "B",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 1f,
            anchorRect = anchorB,
        )
        suppressedState.onTargetChanged(
            nextState = "C",
            nextKey = "C",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 0.35f,
            outgoingOverrideState = "B_promoted",
            outgoingOverrideKey = "B_promoted",
            suppressOutgoing = true,
            anchorRect = anchorC,
        )
        assertEquals(2, suppressedState.transitionVersion)
        assertEquals(2, suppressedState.suppressOutgoingVersion)
        assertTrue(suppressedState.isSuppressingOutgoing)
        assertEquals("B_promoted", suppressedState.outgoingKey)
        assertEquals(0f, suppressedState.pendingStartProgress, 1e-4f)
        assertEquals(anchorC, suppressedState.activeAnchorRect)

        // Stale v1 completion must preserve suppressOutgoingVersion and activeAnchorRect.
        suppressedState.onTransitionFinished(completedVersion = 1)
        assertTrue(suppressedState.isTransitioning)
        assertTrue(suppressedState.isSuppressingOutgoing)
        assertEquals(2, suppressedState.suppressOutgoingVersion)
        assertEquals(anchorC, suppressedState.activeAnchorRect)

        suppressedState.onTransitionFinished(completedVersion = 2)
        assertFalse(suppressedState.isTransitioning)
        assertFalse(suppressedState.isSuppressingOutgoing)
        assertEquals(-1, suppressedState.suppressOutgoingVersion)
        assertNull(suppressedState.activeAnchorRect)
    }

    @Test
    fun exactMidFlightReversalsComputeClampedProgressPreserveMetadataAndKeepMonotonicZOrder() {
        // 1. PUSH -> POP and POP -> PUSH (including out-of-range progress clamping)
        val pushPop = IosNavTransitionState(initialState = "root", initialKey = "root")
        pushPop.onTargetChanged(
            nextState = "detail",
            nextKey = "detail",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 1f,
        )
        assertEquals(NavTransitionMode.PUSH, pushPop.mode)
        assertEquals(1f, pushPop.activeLayerZIndex(), 1e-4f)
        assertEquals(0f, pushPop.outgoingLayerZIndex(), 1e-4f)

        pushPop.onTargetChanged(
            nextState = "root",
            nextKey = "root",
            isRootSwitch = false,
            isForward = false,
            currentProgress = 0.30f,
        )
        assertEquals(NavTransitionMode.POP, pushPop.mode)
        assertEquals(0.70f, pushPop.pendingStartProgress, 1e-4f)
        assertEquals(0f, pushPop.activeLayerZIndex(), 1e-4f)
        assertEquals(1f, pushPop.outgoingLayerZIndex(), 1e-4f)

        pushPop.onTargetChanged(
            nextState = "detail",
            nextKey = "detail",
            isRootSwitch = false,
            isForward = true,
            currentProgress = -0.25f,
        )
        assertEquals(NavTransitionMode.PUSH, pushPop.mode)
        assertEquals(1f, pushPop.pendingStartProgress, 1e-4f)
        assertEquals(1f, pushPop.activeLayerZIndex(), 1e-4f)
        assertEquals(0f, pushPop.outgoingLayerZIndex(), 1e-4f)

        pushPop.onTargetChanged(
            nextState = "root",
            nextKey = "root",
            isRootSwitch = false,
            isForward = false,
            currentProgress = 1.4f,
        )
        assertEquals(NavTransitionMode.POP, pushPop.mode)
        assertEquals(0f, pushPop.pendingStartProgress, 1e-4f)
        assertEquals(0f, pushPop.activeLayerZIndex(), 1e-4f)
        assertEquals(1f, pushPop.outgoingLayerZIndex(), 1e-4f)

        // 2. ANCHOR_EXPAND -> ANCHOR_COLLAPSE (preserves activeAnchorRect when reversal passes null)
        val anchor = sampleAnchorRect()
        val anchorState = IosNavTransitionState(initialState = "home", initialKey = "home")
        anchorState.onTargetChanged(
            nextState = "daily",
            nextKey = "daily",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 1f,
            anchorRect = anchor,
        )
        assertEquals(NavTransitionMode.ANCHOR_EXPAND, anchorState.mode)
        assertEquals(anchor, anchorState.activeAnchorRect)
        assertEquals(1f, anchorState.activeLayerZIndex(), 1e-4f)
        assertEquals(0f, anchorState.outgoingLayerZIndex(), 1e-4f)

        anchorState.onTargetChanged(
            nextState = "home",
            nextKey = "home",
            isRootSwitch = false,
            isForward = false,
            currentProgress = 0.65f,
            anchorRect = null,
        )
        assertEquals(NavTransitionMode.ANCHOR_COLLAPSE, anchorState.mode)
        assertEquals(anchor, anchorState.activeAnchorRect)
        assertEquals(0.35f, anchorState.pendingStartProgress, 1e-4f)
        assertEquals(0f, anchorState.activeLayerZIndex(), 1e-4f)
        assertEquals(1f, anchorState.outgoingLayerZIndex(), 1e-4f)

        // Reverse again ANCHOR_COLLAPSE -> ANCHOR_EXPAND while still passing null
        anchorState.onTargetChanged(
            nextState = "daily",
            nextKey = "daily",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 0.25f,
            anchorRect = null,
        )
        assertEquals(NavTransitionMode.ANCHOR_EXPAND, anchorState.mode)
        assertEquals(anchor, anchorState.activeAnchorRect)
        assertEquals(0.75f, anchorState.pendingStartProgress, 1e-4f)
        assertEquals(1f, anchorState.activeLayerZIndex(), 1e-4f)
        assertEquals(0f, anchorState.outgoingLayerZIndex(), 1e-4f)

        // 3. LIBRARY_TITLE_EXPAND -> LIBRARY_TITLE_COLLAPSE (preserves source & target geometry)
        val titleSource = sampleTitleZoomSource()
        val titleTarget = sampleTitleZoomTarget()
        val titleState = IosNavTransitionState(initialState = "library", initialKey = "library")
        titleState.onTargetChanged(
            nextState = "songs",
            nextKey = "songs",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 1f,
            titleZoomSource = titleSource,
            titleZoomTarget = titleTarget,
        )
        assertEquals(NavTransitionMode.LIBRARY_TITLE_EXPAND, titleState.mode)
        assertEquals(titleSource, titleState.activeTitleZoomSource)
        assertEquals(titleTarget, titleState.activeTitleZoomTarget)
        assertEquals(1f, titleState.activeLayerZIndex(), 1e-4f)
        assertEquals(0f, titleState.outgoingLayerZIndex(), 1e-4f)

        titleState.onTargetChanged(
            nextState = "library",
            nextKey = "library",
            isRootSwitch = false,
            isForward = false,
            currentProgress = 0.40f,
            titleZoomSource = null,
            titleZoomTarget = null,
        )
        assertEquals(NavTransitionMode.LIBRARY_TITLE_COLLAPSE, titleState.mode)
        assertEquals(titleSource, titleState.activeTitleZoomSource)
        assertEquals(titleTarget, titleState.activeTitleZoomTarget)
        assertEquals(0.60f, titleState.pendingStartProgress, 1e-4f)
        assertEquals(0f, titleState.activeLayerZIndex(), 1e-4f)
        assertEquals(1f, titleState.outgoingLayerZIndex(), 1e-4f)

        // Reverse again LIBRARY_TITLE_COLLAPSE -> LIBRARY_TITLE_EXPAND
        titleState.onTargetChanged(
            nextState = "songs",
            nextKey = "songs",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 0.20f,
            titleZoomSource = null,
            titleZoomTarget = null,
        )
        assertEquals(NavTransitionMode.LIBRARY_TITLE_EXPAND, titleState.mode)
        assertEquals(titleSource, titleState.activeTitleZoomSource)
        assertEquals(titleTarget, titleState.activeTitleZoomTarget)
        assertEquals(0.80f, titleState.pendingStartProgress, 1e-4f)
        assertEquals(1f, titleState.activeLayerZIndex(), 1e-4f)
        assertEquals(0f, titleState.outgoingLayerZIndex(), 1e-4f)

        // 4. ROOT_FADE -> ROOT_FADE
        val rootState = IosNavTransitionState(initialState = "tab_home", initialKey = "tab_home")
        rootState.onTargetChanged(
            nextState = "tab_library",
            nextKey = "tab_library",
            isRootSwitch = true,
            isForward = true,
            currentProgress = 1f,
        )
        assertEquals(NavTransitionMode.ROOT_FADE, rootState.mode)
        assertEquals(1f, rootState.activeLayerZIndex(), 1e-4f)
        assertEquals(0f, rootState.outgoingLayerZIndex(), 1e-4f)

        rootState.onTargetChanged(
            nextState = "tab_home",
            nextKey = "tab_home",
            isRootSwitch = true,
            isForward = true,
            currentProgress = 0.25f,
        )
        assertEquals(NavTransitionMode.ROOT_FADE, rootState.mode)
        assertEquals(0.75f, rootState.pendingStartProgress, 1e-4f)
        assertEquals(1f, rootState.activeLayerZIndex(), 1e-4f)
        assertEquals(0f, rootState.outgoingLayerZIndex(), 1e-4f)
    }

    @Test
    fun sameKeyUpdateMutatesActiveStateInPlaceWithoutStartingTransition() {
        val state = IosNavTransitionState(initialState = "route_v1", initialKey = "route")
        assertEquals(0, state.transitionVersion)
        assertFalse(state.isTransitioning)

        val started = state.onTargetChanged(
            nextState = "route_v2",
            nextKey = "route",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 1f,
            anchorRect = sampleAnchorRect(),
        )
        assertFalse(started)
        assertEquals("route_v2", state.activeState)
        assertEquals("route", state.activeKey)
        assertEquals(0, state.transitionVersion)
        assertFalse(state.isTransitioning)
        assertNull(state.outgoingState)
        assertNull(state.outgoingKey)
        assertNull(state.activeAnchorRect)
    }

    @Test
    fun outgoingOverrideAndSuppressOutgoingScopeToSinglePushAndRootSwitchClearsMetadata() {
        val state = IosNavTransitionState(initialState = "tab_home", initialKey = "tab_home")

        // Non-root PUSH with outgoingOverride + suppressOutgoing activates suppression for this version only.
        assertTrue(
            state.onTargetChanged(
                nextState = "artist_1",
                nextKey = "artist_1",
                isRootSwitch = false,
                isForward = true,
                currentProgress = 1f,
                outgoingOverrideState = "album_1",
                outgoingOverrideKey = "album_1",
                suppressOutgoing = true,
            ),
        )
        assertEquals(NavTransitionMode.PUSH, state.mode)
        assertEquals("album_1", state.outgoingState)
        assertEquals("album_1", state.outgoingKey)
        assertEquals("artist_1", state.activeKey)
        assertEquals(1, state.transitionVersion)
        assertEquals(1, state.suppressOutgoingVersion)
        assertTrue(state.isSuppressingOutgoing)
        assertEquals(0f, state.pendingStartProgress, 1e-4f)

        // Finishing clears suppression cleanly.
        state.onTransitionFinished(completedVersion = 1)
        assertFalse(state.isTransitioning)
        assertFalse(state.isSuppressingOutgoing)
        assertEquals(-1, state.suppressOutgoingVersion)

        // Starting another suppressed PUSH and interrupting with a new PUSH without suppression clears it.
        state.onTargetChanged(
            nextState = "artist_2",
            nextKey = "artist_2",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 1f,
            outgoingOverrideState = "album_2",
            outgoingOverrideKey = "album_2",
            suppressOutgoing = true,
        )
        assertTrue(state.isSuppressingOutgoing)

        state.onTargetChanged(
            nextState = "album_3",
            nextKey = "album_3",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 0.5f,
            anchorRect = sampleAnchorRect(),
            titleZoomSource = sampleTitleZoomSource(),
            titleZoomTarget = sampleTitleZoomTarget(),
        )
        assertFalse(state.isSuppressingOutgoing)
        assertEquals(-1, state.suppressOutgoingVersion)
        assertEquals(NavTransitionMode.LIBRARY_TITLE_EXPAND, state.mode)
        assertEquals(sampleTitleZoomSource(), state.activeTitleZoomSource)
        assertEquals(sampleTitleZoomTarget(), state.activeTitleZoomTarget)

        // Root switch ignores outgoingOverride/suppressOutgoing and clears anchor & title-zoom metadata.
        assertTrue(
            state.onTargetChanged(
                nextState = "tab_search",
                nextKey = "tab_search",
                isRootSwitch = true,
                isForward = true,
                currentProgress = 0.4f,
                outgoingOverrideState = "ignored_override",
                outgoingOverrideKey = "ignored_override",
                suppressOutgoing = true,
                anchorRect = sampleAnchorRect(),
                titleZoomSource = sampleTitleZoomSource(),
                titleZoomTarget = sampleTitleZoomTarget(),
            ),
        )
        assertEquals(NavTransitionMode.ROOT_FADE, state.mode)
        assertEquals("album_3", state.outgoingState)
        assertEquals("album_3", state.outgoingKey)
        assertEquals("tab_search", state.activeKey)
        assertFalse(state.isSuppressingOutgoing)
        assertEquals(-1, state.suppressOutgoingVersion)
        assertNull(state.activeAnchorRect)
        assertNull(state.activeTitleZoomSource)
        assertNull(state.activeTitleZoomTarget)
        assertEquals(0f, state.pendingStartProgress, 1e-4f)
    }
}
