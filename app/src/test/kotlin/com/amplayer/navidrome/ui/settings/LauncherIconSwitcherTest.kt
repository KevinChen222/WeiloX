package com.amplayer.navidrome.ui.settings

import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherIconSwitcherTest {

    @Test
    fun eightManIsDefaultAndPackExposesEightManAndRedVariants() {
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.DEFAULT)
        assertEquals(
            listOf(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.RED),
            AppLauncherIcon.entries,
        )
        assertEquals(".Launcher8Man", AppLauncherIcon.EIGHT_MAN.aliasSuffix)
        assertEquals(".LauncherRed", AppLauncherIcon.RED.aliasSuffix)
        assertEquals("8MAN", AppLauncherIcon.EIGHT_MAN.displayLabel)
        assertEquals("经典红", AppLauncherIcon.RED.displayLabel)
        assertNotEquals(
            AppLauncherIcon.EIGHT_MAN.foregroundRes,
            AppLauncherIcon.RED.foregroundRes,
        )
        assertNotEquals(
            AppLauncherIcon.EIGHT_MAN.backgroundColorRes,
            AppLauncherIcon.RED.backgroundColorRes,
        )
    }

    @Test
    fun fromNameOrDefaultSafelyHandlesCurrentLegacyAndInvalidNames() {
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault("EIGHT_MAN"))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault("8MAN"))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault(" 8man "))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault("Launcher8Man"))
        assertEquals(AppLauncherIcon.RED, AppLauncherIcon.fromNameOrDefault("RED"))
        assertEquals(AppLauncherIcon.RED, AppLauncherIcon.fromNameOrDefault("red"))
        assertEquals(AppLauncherIcon.RED, AppLauncherIcon.fromNameOrDefault("LauncherRed"))

        // Legacy removed enum name and invalid values safely fall back to 8MAN default.
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault("PIXEL_04B"))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault(null))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault(""))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault("UNKNOWN_ICON"))
    }

    @Test
    fun resolveCurrentIconMatchesPackageManagerAliasStates() {
        // Fresh install: Launcher8Man default(true), LauncherRed default(false)
        assertEquals(
            AppLauncherIcon.EIGHT_MAN,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                redState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            ),
        )
        // Upgraded from old Pixel04b selection: Launcher8Man default(true), LauncherRed disabled
        assertEquals(
            AppLauncherIcon.EIGHT_MAN,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                redState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            ),
        )
        // Explicitly switched to 8MAN
        assertEquals(
            AppLauncherIcon.EIGHT_MAN,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                redState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            ),
        )
        // Explicitly switched to Red
        assertEquals(
            AppLauncherIcon.RED,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                redState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            ),
        )
    }

    @Test
    fun needsAliasReconcileDetectsDuplicateUpgradeOrDisabledAliasStatesOnly() {
        // Normal single-alias states require no PackageManager writes.
        assertFalse(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                redState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            ),
        )
        assertFalse(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                redState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            ),
        )
        assertFalse(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                redState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            ),
        )
        assertFalse(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                redState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            ),
        )

        // Upgrade from previous build where LauncherRed retained explicit ENABLED override:
        // both aliases would appear in launcher unless reconciled.
        assertTrue(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                redState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            ),
        )
        assertTrue(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                redState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            ),
        )
        // Abnormal state where neither alias is enabled.
        assertTrue(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                redState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            ),
        )
        assertTrue(
            LauncherIconSwitcher.needsAliasReconcile(
                eightManState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                redState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            ),
        )
    }

    @Test
    fun adaptiveIconViewportScaleMatchesAndroidSafeZoneCrop() {
        assertEquals(1.5f, LauncherIconSwitcher.ADAPTIVE_ICON_VIEWPORT_SCALE, 1e-4f)
    }
}
