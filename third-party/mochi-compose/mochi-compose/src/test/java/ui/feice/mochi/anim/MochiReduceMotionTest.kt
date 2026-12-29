// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.anim

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MochiReduceMotionTest {

    @Test
    fun settingsScalePrioritizedOverLaggedAnimatorsEnabledFallback() {
        // 0.75 -> 0.0 -> 0.75 even while ValueAnimator.areAnimatorsEnabled() lags behind as false
        assertFalse(
            resolveSystemAnimatorDisabled(
                settingsScale = 0.75f,
                animatorsEnabledFallback = false,
            ),
        )
        assertTrue(
            resolveSystemAnimatorDisabled(
                settingsScale = 0.0f,
                animatorsEnabledFallback = false,
            ),
        )
        assertFalse(
            resolveSystemAnimatorDisabled(
                settingsScale = 0.75f,
                animatorsEnabledFallback = false,
            ),
        )
    }

    @Test
    fun zeroScaleDisablesAnimatorsEvenWhenFallbackReportsEnabled() {
        assertTrue(
            resolveSystemAnimatorDisabled(
                settingsScale = 0f,
                animatorsEnabledFallback = true,
            ),
        )
        assertFalse(
            resolveSystemAnimatorDisabled(
                settingsScale = 1f,
                animatorsEnabledFallback = true,
            ),
        )
    }

    @Test
    fun nullScaleFallsBackToAnimatorsEnabledFlag() {
        assertTrue(
            resolveSystemAnimatorDisabled(
                settingsScale = null,
                animatorsEnabledFallback = false,
            ),
        )
        assertFalse(
            resolveSystemAnimatorDisabled(
                settingsScale = null,
                animatorsEnabledFallback = true,
            ),
        )
    }

    @Test
    fun nonFiniteScaleFallsBackToAnimatorsEnabledFlag() {
        assertTrue(
            resolveSystemAnimatorDisabled(
                settingsScale = Float.NaN,
                animatorsEnabledFallback = false,
            ),
        )
        assertFalse(
            resolveSystemAnimatorDisabled(
                settingsScale = Float.NaN,
                animatorsEnabledFallback = true,
            ),
        )
        assertTrue(
            resolveSystemAnimatorDisabled(
                settingsScale = Float.POSITIVE_INFINITY,
                animatorsEnabledFallback = false,
            ),
        )
        assertFalse(
            resolveSystemAnimatorDisabled(
                settingsScale = Float.NEGATIVE_INFINITY,
                animatorsEnabledFallback = true,
            ),
        )
    }
}
