package com.amplayer.navidrome.core.contextmenu

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuDragSession
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextMenuActionDispatchTest {

    private val anchorBounds = Rect(400f, 120f, 444f, 164f)

    @Test
    fun normalActionDismissesMenuAndRecordsReopenSuppression() {
        var nowMs = 1_000L
        val state = AmContextMenuState()
        val dragSession = LiquidMenuDragSession(uptimeMsProvider = { nowMs })
        val action = AmContextMenuAction(id = "fav", label = "喜爱")
        var receivedAction: AmContextMenuAction? = null
        var haptics = 0

        state.show(
            actions = persistentListOf(action),
            anchorId = "track_more_1",
            anchorBoundsInRoot = anchorBounds,
            onAction = { receivedAction = it },
        )
        dragSession.updateOverlayVisibility(visible = true, anchorId = "track_more_1", anchorBoundsInRoot = anchorBounds)
        val initialRequest = requireNotNull(state.currentRequest)

        val dispatched = dispatchAmContextMenuAction(
            state = state,
            dragSession = dragSession,
            expectedRequest = initialRequest,
            action = action,
            onHapticTick = { haptics++ },
        )

        assertTrue(dispatched)
        assertEquals(1, haptics)
        assertEquals(action, receivedAction)
        assertNull("Menu must dismiss after normal action", state.currentRequest)
        assertTrue(
            "Reopen suppression must be armed on normal dismissal",
            dragSession.isReopenSuppressed(anchorId = "track_more_1", triggerBoundsInRoot = anchorBounds),
        )
        assertEquals(0L, dragSession.immediateDismissEpoch)
    }

    @Test
    fun synchronousNewMenuFromCallbackIsNotDismissedAndDoesNotArmReopenSuppression() {
        var nowMs = 1_000L
        val state = AmContextMenuState()
        val dragSession = LiquidMenuDragSession(uptimeMsProvider = { nowMs })
        val openSubmenu = AmContextMenuAction(id = "speed", label = "播放速度")
        val subAction = AmContextMenuAction(id = "speed_1_5", label = "1.5x")
        var replacementRequest: AmContextMenuRequest? = null

        state.show(
            actions = persistentListOf(openSubmenu),
            anchorId = "player_more",
            anchorBoundsInRoot = anchorBounds,
            onAction = {
                state.show(
                    actions = persistentListOf(subAction),
                    anchorId = "player_more",
                    anchorBoundsInRoot = anchorBounds,
                    onAction = {},
                )
                replacementRequest = state.currentRequest
            },
        )
        dragSession.updateOverlayVisibility(visible = true, anchorId = "player_more", anchorBoundsInRoot = anchorBounds)
        val oldRequest = requireNotNull(state.currentRequest)

        assertTrue(
            dispatchAmContextMenuAction(
                state = state,
                dragSession = dragSession,
                expectedRequest = oldRequest,
                action = openSubmenu,
            ),
        )

        assertNotNull(replacementRequest)
        assertSame("Old menu completion must not dismiss newly opened menu", replacementRequest, state.currentRequest)
        assertTrue(state.isVisible)
        assertTrue(dragSession.isOverlayVisible)
        assertFalse(
            "Replacing menu must not arm reopen suppression for the shared anchor",
            dragSession.isReopenSuppressed(anchorId = "player_more", triggerBoundsInRoot = anchorBounds),
        )
        assertEquals(0L, dragSession.immediateDismissEpoch)
    }

    @Test
    fun synchronousDismissImmediatelyThenShowPreservesNewMenuAndDragSession() {
        var nowMs = 1_000L
        val state = AmContextMenuState()
        val dragSession = LiquidMenuDragSession(uptimeMsProvider = { nowMs })
        val triggerAction = AmContextMenuAction(id = "confirm_step", label = "继续")
        val followUpAction = AmContextMenuAction(id = "confirm_delete", label = "确认删除", isDestructive = true)
        var followUpRequest: AmContextMenuRequest? = null

        state.show(
            actions = persistentListOf(triggerAction),
            anchorId = "anchor_a",
            anchorBoundsInRoot = anchorBounds,
            onAction = {
                state.dismissImmediately()
                state.show(
                    actions = persistentListOf(followUpAction),
                    anchorId = "anchor_b",
                    anchorBoundsInRoot = anchorBounds,
                    onAction = {},
                )
                followUpRequest = state.currentRequest
            },
        )
        dragSession.updateOverlayVisibility(visible = true, anchorId = "anchor_a", anchorBoundsInRoot = anchorBounds)
        val oldRequest = requireNotNull(state.currentRequest)

        assertTrue(
            dispatchAmContextMenuAction(
                state = state,
                dragSession = dragSession,
                expectedRequest = oldRequest,
                action = triggerAction,
            ),
        )

        assertNotNull(followUpRequest)
        assertSame("Newly shown menu after dismissImmediately must remain active", followUpRequest, state.currentRequest)
        assertTrue(state.isVisible)
        assertTrue(
            "dragSession.notifyImmediateDismiss() must not clobber newly opened menu",
            dragSession.isOverlayVisible,
        )
        assertEquals(0L, dragSession.immediateDismissEpoch)
        assertFalse(dragSession.isReopenSuppressed(anchorId = "anchor_a", triggerBoundsInRoot = anchorBounds))
    }

    @Test
    fun callbackCallingDismissImmediatelyAloneNotifiesDragSession() {
        val state = AmContextMenuState()
        val dragSession = LiquidMenuDragSession()
        val goToAlbum = AmContextMenuAction(id = "goto_album", label = "前往专辑")

        state.show(
            actions = persistentListOf(goToAlbum),
            anchorId = "now_playing_goto",
            anchorBoundsInRoot = anchorBounds,
            onAction = { state.dismissImmediately() },
        )
        dragSession.updateOverlayVisibility(visible = true, anchorId = "now_playing_goto", anchorBoundsInRoot = anchorBounds)
        val current = requireNotNull(state.currentRequest)

        assertTrue(
            dispatchAmContextMenuAction(
                state = state,
                dragSession = dragSession,
                expectedRequest = current,
                action = goToAlbum,
            ),
        )

        assertNull(state.currentRequest)
        assertFalse(dragSession.isOverlayVisible)
        assertEquals(1L, dragSession.immediateDismissEpoch)
    }

    @Test
    fun staleExpectedRequestIsIgnoredWithoutFiringCallbackOrDismissingActiveMenu() {
        val state = AmContextMenuState()
        val dragSession = LiquidMenuDragSession()
        val actionA = AmContextMenuAction(id = "a", label = "A")
        val actionB = AmContextMenuAction(id = "b", label = "B")
        var firedA = 0
        var firedB = 0

        state.show(actions = persistentListOf(actionA), onAction = { firedA++ })
        val requestA = requireNotNull(state.currentRequest)
        state.show(actions = persistentListOf(actionB), onAction = { firedB++ })
        val requestB = requireNotNull(state.currentRequest)

        assertFalse(
            dispatchAmContextMenuAction(
                state = state,
                dragSession = dragSession,
                expectedRequest = requestA,
                action = actionA,
            ),
        )
        assertEquals(0, firedA)
        assertEquals(0, firedB)
        assertSame(requestB, state.currentRequest)
    }

    @Test
    fun observableSettledMenuStatePopulatesOnlyWhileSettledOpenAndClearsOnDismiss() {
        val state = AmContextMenuState()
        assertFalse(state.isSettledOpen)
        assertNull(state.activeAnchorId)
        assertTrue(state.visibleMenuItems.isEmpty())

        val quick = AmContextMenuAction(id = "fav", label = "Favorite")
        val row = AmContextMenuAction(id = "cache", label = "Cache")
        var invokedId: String? = null
        state.show(
            actions = persistentListOf(row),
            quickActions = persistentListOf(quick),
            anchorId = "track_more_42",
            onAction = { invokedId = it.id },
        )
        assertEquals("track_more_42", state.activeAnchorId)
        assertFalse(state.isSettledOpen)
        assertTrue(state.visibleMenuItems.isEmpty())

        state.updateSettledMenuState(settledOpen = true, request = state.currentRequest)
        assertTrue(state.isSettledOpen)
        assertEquals("track_more_42", state.activeAnchorId)
        assertEquals(listOf("fav", "cache"), state.visibleMenuItems.map { it.id })
        assertTrue(state.visibleMenuItems.all { it.enabled })

        assertTrue(state.invokeActionById("cache"))
        assertEquals("cache", invokedId)
        assertFalse(state.isSettledOpen)
        assertNull(state.activeAnchorId)
        assertTrue(state.visibleMenuItems.isEmpty())
    }
}
