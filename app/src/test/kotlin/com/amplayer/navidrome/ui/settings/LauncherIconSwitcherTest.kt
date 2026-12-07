package com.amplayer.navidrome.ui.settings

import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherIconSwitcherTest {

    @Test
    fun eightManW2IsDefaultAndPackExposesAllFourDistinctVariants() {
        assertEquals(AppLauncherIcon.EIGHT_MAN_W2, AppLauncherIcon.DEFAULT)
        assertEquals(
            listOf(
                AppLauncherIcon.EIGHT_MAN_W2,
                AppLauncherIcon.EIGHT_MAN_N,
                AppLauncherIcon.EIGHT_MAN_W,
                AppLauncherIcon.EIGHT_MAN,
            ),
            AppLauncherIcon.entries,
        )
        assertEquals(".Launcher8ManW2", AppLauncherIcon.EIGHT_MAN_W2.aliasSuffix)
        assertEquals(".Launcher8ManN", AppLauncherIcon.EIGHT_MAN_N.aliasSuffix)
        assertEquals(".Launcher8ManW", AppLauncherIcon.EIGHT_MAN_W.aliasSuffix)
        assertEquals(".Launcher8Man", AppLauncherIcon.EIGHT_MAN.aliasSuffix)
        assertEquals("8MAN-W2", AppLauncherIcon.EIGHT_MAN_W2.displayLabel)
        assertEquals("8MAN-N", AppLauncherIcon.EIGHT_MAN_N.displayLabel)
        assertEquals("8MAN-W", AppLauncherIcon.EIGHT_MAN_W.displayLabel)
        assertEquals("8MAN", AppLauncherIcon.EIGHT_MAN.displayLabel)

        assertEquals(4, AppLauncherIcon.entries.map { it.aliasSuffix }.toSet().size)
        assertEquals(4, AppLauncherIcon.entries.map { it.foregroundRes }.toSet().size)
        assertEquals(4, AppLauncherIcon.entries.map { it.backgroundColorRes }.toSet().size)
        assertTrue(LauncherIconSwitcher.isManifestDefaultEnabled(AppLauncherIcon.EIGHT_MAN_W2))
        assertFalse(LauncherIconSwitcher.isManifestDefaultEnabled(AppLauncherIcon.EIGHT_MAN_N))
        assertFalse(LauncherIconSwitcher.isManifestDefaultEnabled(AppLauncherIcon.EIGHT_MAN_W))
        assertFalse(LauncherIconSwitcher.isManifestDefaultEnabled(AppLauncherIcon.EIGHT_MAN))
    }

    @Test
    fun fromNameOrDefaultSafelyHandlesCurrentLegacyAndInvalidNames() {
        assertEquals(AppLauncherIcon.EIGHT_MAN_W2, AppLauncherIcon.fromNameOrDefault("EIGHT_MAN_W2"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W2, AppLauncherIcon.fromNameOrDefault("8MAN-W2"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W2, AppLauncherIcon.fromNameOrDefault(" 8man w2 "))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W2, AppLauncherIcon.fromNameOrDefault("8MAN_W2"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W2, AppLauncherIcon.fromNameOrDefault("Launcher8ManW2"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_N, AppLauncherIcon.fromNameOrDefault("EIGHT_MAN_N"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_N, AppLauncherIcon.fromNameOrDefault("8MAN-N"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_N, AppLauncherIcon.fromNameOrDefault(" 8man n "))
        assertEquals(AppLauncherIcon.EIGHT_MAN_N, AppLauncherIcon.fromNameOrDefault("Launcher8ManN"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault("EIGHT_MAN_W"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault("8MAN-W"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault(" 8man-w "))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W, AppLauncherIcon.fromNameOrDefault("Launcher8ManW"))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault("EIGHT_MAN"))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault("8MAN"))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault(" 8man "))
        assertEquals(AppLauncherIcon.EIGHT_MAN, AppLauncherIcon.fromNameOrDefault("Launcher8Man"))

        // Legacy removed enum names and invalid values safely fall back to 8MAN-W2 default.
        assertEquals(AppLauncherIcon.EIGHT_MAN_W2, AppLauncherIcon.fromNameOrDefault("RED"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W2, AppLauncherIcon.fromNameOrDefault("LauncherRed"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W2, AppLauncherIcon.fromNameOrDefault("PIXEL_04B"))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W2, AppLauncherIcon.fromNameOrDefault(null))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W2, AppLauncherIcon.fromNameOrDefault(""))
        assertEquals(AppLauncherIcon.EIGHT_MAN_W2, AppLauncherIcon.fromNameOrDefault("UNKNOWN_ICON"))
    }

    @Test
    fun resolveCurrentIconMatchesPackageManagerAliasStates() {
        val defaultState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        val enabledState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val disabledState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED

        // Fresh install or v1.x default-icon user upgrading in-place:
        // Launcher8ManW2 default(true), others default(false)
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_W2,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManW2State = defaultState,
                eightManNState = defaultState,
                eightManWState = defaultState,
                eightManState = defaultState,
            ),
        )
        // Legacy user upgraded from old Red selection (W2/N/W default, M disabled)
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_W2,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManW2State = defaultState,
                eightManNState = defaultState,
                eightManWState = defaultState,
                eightManState = disabledState,
            ),
        )
        // Explicitly switched to 8MAN-W2
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_W2,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManW2State = enabledState,
                eightManNState = disabledState,
                eightManWState = disabledState,
                eightManState = disabledState,
            ),
        )
        // Explicitly switched to 8MAN-N
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_N,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManW2State = disabledState,
                eightManNState = enabledState,
                eightManWState = disabledState,
                eightManState = disabledState,
            ),
        )
        // Explicitly switched to 8MAN-W
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_W,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManW2State = disabledState,
                eightManNState = disabledState,
                eightManWState = enabledState,
                eightManState = disabledState,
            ),
        )
        // Explicitly switched to 8MAN
        assertEquals(
            AppLauncherIcon.EIGHT_MAN,
            LauncherIconSwitcher.resolveCurrentIcon(
                eightManW2State = disabledState,
                eightManNState = disabledState,
                eightManWState = disabledState,
                eightManState = enabledState,
            ),
        )
    }

    @Test
    fun reconcileHandlesUpgradeTransitionsWithoutDuplicateOrZeroIcons() {
        val defaultState = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        val enabledState = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val disabledState = PackageManager.COMPONENT_ENABLED_STATE_DISABLED

        // Normal single-alias states require zero PackageManager writes.
        assertNull(LauncherIconSwitcher.resolveReconcileTarget(defaultState, defaultState, defaultState, defaultState))
        assertNull(LauncherIconSwitcher.resolveReconcileTarget(defaultState, defaultState, defaultState, disabledState))
        assertNull(LauncherIconSwitcher.resolveReconcileTarget(enabledState, disabledState, disabledState, disabledState))
        assertNull(LauncherIconSwitcher.resolveReconcileTarget(disabledState, enabledState, disabledState, disabledState))
        assertNull(LauncherIconSwitcher.resolveReconcileTarget(disabledState, disabledState, enabledState, disabledState))
        assertNull(LauncherIconSwitcher.resolveReconcileTarget(disabledState, disabledState, disabledState, enabledState))
        assertFalse(LauncherIconSwitcher.needsAliasReconcile(defaultState, defaultState, defaultState, defaultState))

        // Upgrade from v1.55 where user explicitly selected 8MAN-N (W2 defaults enabled, N explicitly enabled):
        // preserves 8MAN-N and disables W2 so there is only 1 launcher icon.
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_N,
            LauncherIconSwitcher.resolveReconcileTarget(defaultState, enabledState, disabledState, disabledState),
        )
        assertTrue(LauncherIconSwitcher.needsAliasReconcile(defaultState, enabledState, disabledState, disabledState))

        // Upgrade from v1.55 where user explicitly selected 8MAN-W (W2 defaults enabled, W explicitly enabled):
        // preserves 8MAN-W and disables W2 so there is only 1 launcher icon.
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_W,
            LauncherIconSwitcher.resolveReconcileTarget(defaultState, disabledState, enabledState, disabledState),
        )
        assertTrue(LauncherIconSwitcher.needsAliasReconcile(defaultState, disabledState, enabledState, disabledState))

        // Upgrade from v1.55 where user explicitly selected 8MAN (W2 defaults enabled, M explicitly enabled):
        // preserves 8MAN and disables W2 so there is only 1 launcher icon.
        assertEquals(
            AppLauncherIcon.EIGHT_MAN,
            LauncherIconSwitcher.resolveReconcileTarget(defaultState, disabledState, disabledState, enabledState),
        )
        assertTrue(LauncherIconSwitcher.needsAliasReconcile(defaultState, disabledState, disabledState, enabledState))

        // Abnormal zero-enabled or multi-explicit-enabled states reconcile cleanly to DEFAULT (8MAN-W2).
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_W2,
            LauncherIconSwitcher.resolveReconcileTarget(disabledState, defaultState, defaultState, defaultState),
        )
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_W2,
            LauncherIconSwitcher.resolveReconcileTarget(disabledState, disabledState, disabledState, disabledState),
        )
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_W2,
            LauncherIconSwitcher.resolveReconcileTarget(defaultState, enabledState, enabledState, disabledState),
        )
        assertEquals(
            AppLauncherIcon.EIGHT_MAN_W2,
            LauncherIconSwitcher.resolveReconcileTarget(enabledState, enabledState, disabledState, disabledState),
        )
    }

    @Test
    fun exhaustiveReconcileAlwaysConvergesToExactlyOneEnabledAlias() {
        val possibleStates = listOf(
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
        )
        for (w2State in possibleStates) {
            for (nState in possibleStates) {
                for (wState in possibleStates) {
                    for (mState in possibleStates) {
                        val states = mapOf(
                            AppLauncherIcon.EIGHT_MAN_W2 to w2State,
                            AppLauncherIcon.EIGHT_MAN_N to nState,
                            AppLauncherIcon.EIGHT_MAN_W to wState,
                            AppLauncherIcon.EIGHT_MAN to mState,
                        )
                        val activeBefore = AppLauncherIcon.entries.count { icon ->
                            LauncherIconSwitcher.isAliasEffectivelyEnabled(
                                states.getValue(icon),
                                LauncherIconSwitcher.isManifestDefaultEnabled(icon),
                            )
                        }
                        val reconcileTarget = LauncherIconSwitcher.resolveReconcileTarget(states)
                        if (activeBefore == 1) {
                            assertNull("Expected no reconcile for $states", reconcileTarget)
                        } else {
                            assertNotNull("Expected reconcile target for $states", reconcileTarget)
                            val statesAfter = AppLauncherIcon.entries.associateWith { icon ->
                                if (icon == reconcileTarget) {
                                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                                } else {
                                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                                }
                            }
                            val activeAfter = AppLauncherIcon.entries.count { icon ->
                                LauncherIconSwitcher.isAliasEffectivelyEnabled(
                                    statesAfter.getValue(icon),
                                    LauncherIconSwitcher.isManifestDefaultEnabled(icon),
                                )
                            }
                            assertEquals(1, activeAfter)
                            assertNull(LauncherIconSwitcher.resolveReconcileTarget(statesAfter))
                            assertEquals(reconcileTarget, LauncherIconSwitcher.resolveCurrentIcon(statesAfter))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun adaptiveIconViewportScaleMatchesAndroidSafeZoneCrop() {
        assertEquals(1.5f, LauncherIconSwitcher.ADAPTIVE_ICON_VIEWPORT_SCALE, 1e-4f)
    }
}
