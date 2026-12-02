package com.amplayer.navidrome.ui.settings

import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherIconSwitcherTest {

    @Test
    fun eightManWIsDefaultAndPackExposesEightManWAndEightManVariants() {
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.DEFAULT)
        assertEquals(
            listOf(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.EIGHT_MAN),
            AppLauncherIcon.entries,
        )
        assertEquals(".Launcher8ManW", AppLauncherIcon.EIGHT_MAN_W.aliasSuffix)
        assertEquals(".Launcher8Man", AppLauncherIcon.EIGHT_MAN.aliasSuffix)
        assertEquals("8MAN-W", AppLauncherIcon.EIGHT_MAN_W.displayLabel)
        assertEquals("8MAN", AppLauncherIcon.EIGHT_MAN.displayLabel)
        assertNotEquals(
            AppLauncherIcon.EIGHT_MAN_W.foregroundRes,
            AppLauncherIcon.EIGHT_MAN.foregroundRes,
        )
        assertNotEquals(
            AppLauncherIcon.EIGHT_MAN_W.backgroundColorRes,
            AppLauncherIcon.EIGHT_MAN.backgroundColorRes,
        )
    }

    @Test
    fun fromNameOrDefaultSafelyHandlesCurrentLegacyAndInvalidNames() {
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault("EIGHT_MAN_W"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault("8MAN-W"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault(" 8man-w "))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault("Launcher8ManW"))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault("EIGHT_MAN"))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault("8MAN"))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault(" 8man "))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault("Launcher8Man"))

        // Legacy removed enum names and invalid values safely fall back to 8MAN-W default.
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault("RED"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault("LauncherRed"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault("PIXEL_04B"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault(null))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault(""))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault("UNKNOWN_ICON"))
    }

    @Test
    fun resolveCurrentIconMatchesPackageManagerAliasStates() {
        // Fresh install: Launcher8ManW default(true), Launcher8Man default(false)
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_W,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManWState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            ),
        )
        // Upgraded from old Red selection: Launcher8ManW default(true), Launcher8Man disabled
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_W,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManWState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            ),
        )
        // Explicitly switched to 8MAN-W
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_W,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManWState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            ),
        )
        // Explicitly switched to backup 8MAN
        assertEquals(
            AppLauncherIcon.EIGHT_MAN,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManWState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            ),
        )
    }

    @Test
    fun needsAliasReconcileDetectsDuplicateUpgradeOrDisabledAliasStatesOnly() {
        // Normal single-alias states require no PackageManager writes.
        assertFalse(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManWState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            ),
        )
        assertFalse(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManWState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            ),
        )
        assertFalse(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManWState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            ),
        )
        assertFalse(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManWState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            ),
        )

        // Upgrade from previous build where Launcher8Man retained explicit ENABLED override:
        // both aliases would appear in launcher unless reconciled.
        assertTrue(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManWState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            ),
        )
        assertTrue(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManWState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            ),
        )
        // Abnormal state where neither alias is enabled.
        assertTrue(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManWState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            ),
        )
        assertTrue(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManWState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            ),
        )
    }

    @Test
    fun adaptiveIconViewportScaleMatchesAndroidSafeZoneCrop() {
        assertEquals(1.5f, LauncherIconSwitcher.ADAPTIVE_ICON_VIEWPORT_SCALE, 1e-4f)
    }
}
