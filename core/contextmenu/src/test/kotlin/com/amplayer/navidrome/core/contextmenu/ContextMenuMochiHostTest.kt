package com.amplayer.navidrome.core.contextmenu

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuDragSession
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuVerticalPreference
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.basic.MochiAlign
import ui.feice.mochi.basic.MochiAnchoredMenuController
import ui.feice.mochi.basic.MochiOpenMode

class ContextMenuMochiHostTest {

    @Test
    fun standardButtonMenuUsesCoverModeWithZeroGapAndSourceHiding() {
        val rightButton = Rect(left = 930f, top = 120f, right = 1038f, bottom = 228f)
        val request = AmContextMenuRequest(
            actions = persistentListOf(AmContextMenuAction(id = "next", label = "插播")),
            anchorBoundsInRoot = rightButton,
            anchorGapDp = 0f,
            verticalPreference = LiquidMenuVerticalPreference.PREFER_BELOW,
            hideTriggerSource = true,
            onAction = {},
        )

        val spec = resolveAmMochiMenuPlacementSpec(
            request = request,
            anchorBoundsInWindow = rightButton,
            hostWidthPx = 1080f,
            density = 3f,
        )

        assertEquals(MochiOpenMode.Cover, spec.openMode)
        assertEquals(0f, spec.anchorGapDp, 1e-4f)
        assertFalse(spec.preferAbove)
        assertEquals(MochiAlign.End, spec.align)
        assertTrue(spec.shouldHideTriggerSource)
    }

    @Test
    fun leftSideCompactButtonAlignsStartInCoverMode() {
        val leftButton = Rect(left = 48f, top = 120f, right = 156f, bottom = 228f)
        val request = AmContextMenuRequest(
            actions = persistentListOf(AmContextMenuAction(id = "sort", label = "排序")),
            anchorBoundsInRoot = leftButton,
            anchorGapDp = 0f,
            onAction = {},
        )

        val spec = resolveAmMochiMenuPlacementSpec(
            request = request,
            anchorBoundsInWindow = leftButton,
            hostWidthPx = 1080f,
            density = 3f,
        )

        assertEquals(MochiOpenMode.Cover, spec.openMode)
        assertEquals(MochiAlign.Start, spec.align)
        assertTrue(spec.shouldHideTriggerSource)
    }

    @Test
    fun wideMiniPlayerBarUsesDetachModeAboveCenterWithoutHidingSource() {
        val miniPlayerBar = Rect(left = 36f, top = 1980f, right = 1044f, bottom = 2160f)
        val request = AmContextMenuRequest(
            actions = persistentListOf(AmContextMenuAction(id = "fav", label = "喜爱")),
            anchorBoundsInRoot = miniPlayerBar,
            anchorGapDp = 10f,
            verticalPreference = LiquidMenuVerticalPreference.PREFER_ABOVE,
            hideTriggerSource = false,
            onAction = {},
        )

        val spec = resolveAmMochiMenuPlacementSpec(
            request = request,
            anchorBoundsInWindow = miniPlayerBar,
            hostWidthPx = 1080f,
            density = 3f,
        )

        assertEquals(MochiOpenMode.Detach, spec.openMode)
        assertEquals(10f, spec.anchorGapDp, 1e-4f)
        assertTrue(spec.preferAbove)
        assertEquals(MochiAlign.Center, spec.align)
        assertFalse(spec.shouldHideTriggerSource)
    }

    @Test
    fun explicitGapPopoverUsesDetachModeRespectingVerticalPreference() {
        val titleAnchor = Rect(left = 72f, top = 1500f, right = 420f, bottom = 1600f)
        val request = AmContextMenuRequest(
            actions = persistentListOf(AmContextMenuAction(id = "goto_album", label = "前往专辑")),
            anchorBoundsInRoot = titleAnchor,
            anchorGapDp = 8f,
            verticalPreference = LiquidMenuVerticalPreference.PREFER_ABOVE,
            hideTriggerSource = false,
            onAction = {},
        )

        val spec = resolveAmMochiMenuPlacementSpec(
            request = request,
            anchorBoundsInWindow = titleAnchor,
            hostWidthPx = 1080f,
            density = 3f,
        )

        assertEquals(MochiOpenMode.Detach, spec.openMode)
        assertEquals(8f, spec.anchorGapDp, 1e-4f)
        assertTrue(spec.preferAbove)
        assertEquals(MochiAlign.Start, spec.align)
        assertFalse(spec.shouldHideTriggerSource)
    }

    @Test
    fun buildMochiAnchoredMenuItemsPreservesMetadataGroupsTintsAndTestTags() {
        val brandAccent = Color(0xFFFA233B)
        val customGold = Color(0xFFFFD60A)
        val selected = mutableListOf<String>()
        val actions = listOf(
            AmContextMenuAction(
                id = "play_next",
                label = "插播",
                icon = AmIcons.MusicNote,
                groupId = 0,
            ),
            AmContextMenuAction(
                id = "favorite",
                label = "喜爱",
                icon = AmIcons.StarFilled,
                isActive = true,
                activeTint = customGold,
                groupId = 0,
                testTag = "custom_fav_tag",
            ),
            AmContextMenuAction(
                id = "speed",
                label = "播放速度",
                subtitle = "1.0x",
                showChevron = true,
                isActive = true,
                groupId = 1,
            ),
            AmContextMenuAction(
                id = "delete",
                label = "删除",
                isDestructive = true,
                isActive = true,
                activeTint = customGold,
                groupId = 2,
            ),
        )

        val items = buildMochiAnchoredMenuItems(
            actions = actions,
            brandAccent = brandAccent,
            onSelect = { selected.add(it.id) },
        )

        assertEquals(4, items.size)

        assertEquals("play_next", items[0].id)
        assertEquals("插播", items[0].label)
        assertEquals(AmIcons.MusicNote, items[0].icon)
        assertEquals(0, items[0].groupIndex)
        assertNull(items[0].activeTint)
        assertEquals("context_menu_action_play_next", items[0].testTag)

        assertEquals("custom_fav_tag", items[1].testTag)
        assertEquals(customGold, items[1].activeTint)
        assertFalse(items[1].destructive)

        assertEquals("1.0x", items[2].subtitle)
        assertTrue(items[2].showChevron)
        assertEquals(brandAccent, items[2].activeTint)
        assertEquals(1, items[2].groupIndex)

        assertTrue(items[3].destructive)
        assertNull("Destructive item must not be overridden by activeTint", items[3].activeTint)
        assertEquals(2, items[3].groupIndex)

        items[2].onClick()
        assertEquals(listOf("speed"), selected)
    }

    @Test
    fun dispatchActionArmsMochiReopenSuppressionOnNormalDismissOnly() {
        val state = AmContextMenuState()
        val dragSession = LiquidMenuDragSession()
        val mochiController = MochiAnchoredMenuController()
        val anchorWindow = Rect(left = 910f, top = 110f, right = 1020f, bottom = 220f)
        val action = AmContextMenuAction(id = "share", label = "共享")

        state.show(
            actions = persistentListOf(action),
            anchorId = "more_btn",
            anchorBoundsInRoot = anchorWindow,
            onAction = {},
        )
        val req = requireNotNull(state.currentRequest)

        assertTrue(
            dispatchAmContextMenuAction(
                state = state,
                dragSession = dragSession,
                expectedRequest = req,
                action = action,
                mochiController = mochiController,
                anchorBoundsInWindow = anchorWindow,
            ),
        )

        assertNull(state.currentRequest)
        assertTrue(
            "Normal dismissal must arm Mochi 280ms reopen suppression for anchor",
            mochiController.isReopenSuppressed(anchorWindow),
        )
    }
}
