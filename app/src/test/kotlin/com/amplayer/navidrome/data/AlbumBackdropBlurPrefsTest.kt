package com.amplayer.navidrome.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AlbumBackdropBlurPrefsTest {

    @Test
    fun `snapshot defaults use unified liquid glass, default bottom bar blur, and 256 MB image cache`() {
        val snapshot = AppUiPrefsSnapshot()
        assertEquals(AppUiPrefsSnapshot.DEFAULT_THEME_MODE_NAME, snapshot.themeModeName)
        assertEquals(AppUiPrefsSnapshot.DEFAULT_GLASS_TIER_NAME, snapshot.glassTierName)
        assertEquals(AppUiPrefsSnapshot.DEFAULT_BOTTOM_BAR_BLUR_RADIUS_DP, snapshot.bottomBarBlurRadiusDp, 1e-4f)
        assertEquals(256, snapshot.imageCacheLimitMb)
    }

    @Test
    fun `clampImageCacheLimitMb enforces 64 through 2048 MB bounds`() {
        assertEquals(64, AppUiPrefsSnapshot.clampImageCacheLimitMb(0))
        assertEquals(64, AppUiPrefsSnapshot.clampImageCacheLimitMb(32))
        assertEquals(128, AppUiPrefsSnapshot.clampImageCacheLimitMb(128))
        assertEquals(256, AppUiPrefsSnapshot.clampImageCacheLimitMb(256))
        assertEquals(1024, AppUiPrefsSnapshot.clampImageCacheLimitMb(1024))
        assertEquals(2048, AppUiPrefsSnapshot.clampImageCacheLimitMb(2048))
        assertEquals(2048, AppUiPrefsSnapshot.clampImageCacheLimitMb(8192))
    }

    @Test
    fun `clampBottomBarBlurRadiusDp bounds values safely and guards non-finite inputs`() {
        assertEquals(AppUiPrefsSnapshot.MIN_BOTTOM_BAR_BLUR_RADIUS_DP, AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(-5f), 1e-4f)
        assertEquals(AppUiPrefsSnapshot.DEFAULT_BOTTOM_BAR_BLUR_RADIUS_DP, AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(Float.NaN), 1e-4f)
        assertEquals(AppUiPrefsSnapshot.MAX_BOTTOM_BAR_BLUR_RADIUS_DP, AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(999f), 1e-4f)
    }
}
