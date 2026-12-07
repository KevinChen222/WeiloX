package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmOledBlackColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogColors
import ui.feice.mochi.list.MochiListColors

class WeiloMochiDialogToastListTest {

    @Test
    fun toastController_tracksSemanticShowsAndConsecutiveInPlaceServerSwitch() {
        val controller = WeiloToastController.createForTest()
        assertFalse(controller.isNoOp)
        assertNull(controller.activeToast)
        assertEquals(0L, controller.showCount)
        assertEquals(0L, controller.dismissCount)

        controller.showInfo(title = "已加入下一首播放", subtitle = "周杰伦")
        assertEquals(WeiloToastKind.Info, controller.activeToast?.kind)
        assertEquals("已加入下一首播放", controller.activeToast?.title)
        assertEquals("周杰伦", controller.activeToast?.subtitle)
        assertEquals(2200L, controller.activeToast?.durationMillis)
        assertEquals(1L, controller.showCount)

        controller.showSuccess(title = "已添加到喜爱")
        assertEquals(WeiloToastKind.Success, controller.activeToast?.kind)
        assertEquals("已添加到喜爱", controller.activeToast?.title)
        assertNull(controller.activeToast?.subtitle)
        assertEquals(2200L, controller.activeToast?.durationMillis)
        assertEquals(2L, controller.showCount)

        controller.showError(title = "连接失败", subtitle = "请检查网络")
        assertEquals(WeiloToastKind.Error, controller.activeToast?.kind)
        assertEquals(2800L, controller.activeToast?.durationMillis)
        assertEquals(3L, controller.showCount)

        // Consecutive server switches must morph in-place without invoking dismiss()
        controller.showServerSwitch(serverName = "家用 Navidrome", routeLabel = "内网直连")
        assertEquals(WeiloToastKind.ServerSwitch, controller.activeToast?.kind)
        assertEquals("家用 Navidrome", controller.activeToast?.title)
        assertEquals("内网直连", controller.activeToast?.subtitle)
        assertEquals(4L, controller.showCount)
        assertEquals(0L, controller.dismissCount)

        controller.showServerSwitch(serverName = "家用 Navidrome", routeLabel = "公网 HTTPS")
        assertEquals(WeiloToastKind.ServerSwitch, controller.activeToast?.kind)
        assertEquals("公网 HTTPS", controller.activeToast?.subtitle)
        assertEquals(5L, controller.showCount)
        assertEquals(0L, controller.dismissCount)

        // Blank routeLabel normalizes to null subtitle; blank title is safely ignored
        controller.showServerSwitch(serverName = "办公室曲库", routeLabel = "   ")
        assertEquals("办公室曲库", controller.activeToast?.title)
        assertNull(controller.activeToast?.subtitle)
        assertEquals(6L, controller.showCount)

        controller.showInfo(title = "   ")
        assertEquals(6L, controller.showCount)

        // Custom icon + onClick + duration clamping
        val dummyIcon = ImageVector.Builder(
            name = "TestIcon",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).build()
        controller.showCustom(
            title = "缓存已清理",
            subtitle = "释放 128 MB",
            icon = dummyIcon,
            durationMillis = 100L,
            onClick = {},
        )
        assertEquals(WeiloToastKind.Custom, controller.activeToast?.kind)
        assertTrue(controller.activeToast?.hasCustomIcon == true)
        assertTrue(controller.activeToast?.hasOnClick == true)
        assertTrue((controller.activeToast?.durationMillis ?: 0L) >= 400L)

        controller.dismiss()
        assertNull(controller.activeToast)
        assertEquals(1L, controller.dismissCount)
    }

    @Test
    fun toastController_noOpIsSafeForPreviewsAndJvmTests() {
        val noOp = WeiloToastController.NoOp
        assertTrue(noOp.isNoOp)

        noOp.showInfo("Info", "Sub")
        noOp.showSuccess("Success")
        noOp.showError("Error")
        noOp.showServerSwitch("Server A", "LAN")
        noOp.showCustom("Custom", onClick = {})
        noOp.dismiss()

        assertNull(noOp.activeToast)
        assertEquals(0L, noOp.showCount)
        assertEquals(0L, noOp.dismissCount)
    }

    @Test
    fun toastColors_adaptCleanlyToLightDarkAndOledBlack() {
        val light = resolveWeiloMochiToastColors(AmLightColors)
        assertEquals(AmDarkColors.surfaceCard, light.container)
        assertEquals(Color.White, light.content)

        val dark = resolveWeiloMochiToastColors(AmDarkColors)
        assertEquals(AmDarkColors.surfaceElevated, dark.container)
        assertEquals(Color.White, dark.content)

        val oled = resolveWeiloMochiToastColors(AmOledBlackColors)
        assertEquals(WeiloOledCardElevatedColor, oled.container)
        assertEquals(Color(0xFF16161A), oled.container)
        assertEquals(Color.White, oled.content)
    }

    @Test
    fun dialogActionBuilder_preservesRoleHoldToConfirmEnabledAndDismissOnClick() {
        var clicked = 0
        val defaultAction = weiloDialogAction(label = "继续", onClick = { clicked += 1 })
        assertEquals("继续", defaultAction.label)
        assertEquals(MochiDialogActionRole.Default, defaultAction.role)
        assertFalse(defaultAction.holdToConfirm)
        assertTrue(defaultAction.enabled)
        assertTrue(isWeiloDialogActionDismissOnClick(defaultAction))
        defaultAction.onClick()
        assertEquals(1, clicked)

        val destructiveHold = weiloDialogAction(
            label = "删除服务器",
            role = MochiDialogActionRole.Destructive,
            holdToConfirm = true,
            enabled = true,
            dismissOnClick = true,
            onClick = { clicked += 10 },
        )
        assertEquals(MochiDialogActionRole.Destructive, destructiveHold.role)
        assertTrue(destructiveHold.holdToConfirm)
        assertTrue(destructiveHold.enabled)
        assertTrue(isWeiloDialogActionDismissOnClick(destructiveHold))
        destructiveHold.onClick()
        assertEquals(11, clicked)

        val validatingPrimary = weiloDialogAction(
            label = "保存",
            role = MochiDialogActionRole.Primary,
            enabled = false,
            dismissOnClick = false,
            onClick = { clicked += 100 },
        )
        assertEquals(MochiDialogActionRole.Primary, validatingPrimary.role)
        assertFalse(validatingPrimary.enabled)
        assertFalse(isWeiloDialogActionDismissOnClick(validatingPrimary))
        assertNotNull(validatingPrimary.onClick)
    }

    @Test
    fun dialogAndSheetColors_applyBrandRedDestructiveAndOledElevatedContrast() {
        val baseDialog = MochiDialogColors(
            container = Color.Gray,
            title = Color.Black,
            message = Color.DarkGray,
            scrim = Color.Black.copy(alpha = 0.4f),
            button = Color.LightGray,
            buttonContent = Color.Black,
            primary = Color.Blue,
            onPrimary = Color.White,
            destructive = Color.Magenta,
        )

        val lightDialog = resolveWeiloMochiDialogColors(baseDialog, AmLightColors)
        assertEquals(AmLightColors.surfaceCard, lightDialog.container)
        assertEquals(AmLightColors.brandPrimary, lightDialog.primary)
        assertEquals(Color(0xFFD70015), lightDialog.destructive)

        val darkDialog = resolveWeiloMochiDialogColors(baseDialog, AmDarkColors)
        assertEquals(AmDarkColors.surfaceElevated, darkDialog.container)
        assertEquals(AmDarkColors.brandPrimary, darkDialog.primary)
        assertEquals(Color(0xFFFF4245), darkDialog.destructive)

        val oledDialog = resolveWeiloMochiDialogColors(baseDialog, AmOledBlackColors)
        assertEquals(Color(0xFF16161A), oledDialog.container)
        assertEquals(Color(0xFF232329), oledDialog.button)
        assertEquals(AmOledBlackColors.brandPrimary, oledDialog.primary)
        assertEquals(Color(0xFFFF4245), oledDialog.destructive)

        assertEquals(AmLightColors.bgGroupedPrimary, resolveWeiloMochiSheetBackgroundColor(AmLightColors))
        assertEquals(AmDarkColors.surfaceCard, resolveWeiloMochiSheetBackgroundColor(AmDarkColors))
        assertEquals(Color(0xFF16161A), resolveWeiloMochiSheetBackgroundColor(AmOledBlackColors))
    }

    @Test
    fun listAndTipBannerColors_coverLightDarkOledAndDarkGlassSurfaces() {
        val baseList = MochiListColors(
            container = Color.Gray,
            content = Color.Black,
            secondary = Color.DarkGray,
            divider = Color(0x1F3C3C43),
            highlight = Color.Black.copy(alpha = 0.1f),
            accent = Color.Blue,
            destructive = Color.Magenta,
            chevron = Color.Gray,
        )

        val lightList = resolveWeiloMochiListColors(baseList, AmLightColors)
        assertEquals(AmLightColors.surfaceCard, lightList.container)
        assertEquals(AmLightColors.brandPrimary, lightList.accent)
        assertEquals(AmLightColors.destructive, lightList.destructive)

        val darkList = resolveWeiloMochiListColors(baseList, AmDarkColors)
        assertEquals(AmDarkColors.surfaceCard, darkList.container)
        assertEquals(AmDarkColors.brandPrimary, darkList.accent)

        val darkElevatedList = resolveWeiloMochiListColors(baseList, AmDarkColors, elevated = true)
        assertEquals(AmDarkColors.surfaceElevated, darkElevatedList.container)

        val oledList = resolveWeiloMochiListColors(baseList, AmOledBlackColors)
        assertEquals(Color(0xFF0C0C0E), oledList.container)
        assertEquals(Color(0x2EFFFFFF), oledList.divider)
        assertEquals(AmOledBlackColors.destructive, oledList.destructive)

        val oledElevatedList = resolveWeiloMochiListColors(baseList, AmOledBlackColors, elevated = true)
        assertEquals(Color(0xFF1E1E22), oledElevatedList.container)

        // Dark-glass list remains translucent white over dark artwork even under Light theme
        val darkGlassList = resolveWeiloMochiListColors(baseList, AmLightColors, onDarkGlass = true)
        assertEquals(Color.White.copy(alpha = 0.09f), darkGlassList.container)
        assertEquals(Color.White.copy(alpha = 0.96f), darkGlassList.content)
        assertEquals(AmDarkColors.brandPrimary, darkGlassList.accent)
        assertEquals(AmDarkColors.destructive, darkGlassList.destructive)

        // Tip banners across tones & surfaces
        val oledInfoBanner = resolveWeiloTipBannerColors(AmOledBlackColors, tone = WeiloTipBannerTone.Info)
        assertEquals(Color(0xFF0C0C0E), oledInfoBanner.container)
        assertEquals(AmOledBlackColors.brandPrimary, oledInfoBanner.icon)

        val lightErrorBanner = resolveWeiloTipBannerColors(AmLightColors, tone = WeiloTipBannerTone.Error)
        assertEquals(AmLightColors.destructive, lightErrorBanner.icon)
        assertEquals(AmLightColors.destructive, lightErrorBanner.title)
        assertTrue(lightErrorBanner.container.alpha in 0.05f..0.25f)

        val darkGlassWarningBanner = resolveWeiloTipBannerColors(
            AmLightColors,
            tone = WeiloTipBannerTone.Warning,
            onDarkGlass = true,
        )
        assertEquals(Color(0xFFFF9230), darkGlassWarningBanner.icon)
        assertEquals(Color.White.copy(alpha = 0.96f), darkGlassWarningBanner.title)
        assertTrue(darkGlassWarningBanner.container.alpha in 0.10f..0.25f)
    }
}
