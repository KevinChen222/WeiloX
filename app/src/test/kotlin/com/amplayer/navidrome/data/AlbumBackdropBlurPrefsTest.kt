package com.amplayer.navidrome.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AlbumBackdropBlurPrefsTest {

    @Test
    fun `snapshot defaults use unified liquid glass and 256 MB image cache`() {
        val snapshot = AppUiPrefsSnapshot()
        assertEquals(AppUiPrefsSnapshot.DEFAULT_THEME_MODE_NAME, snapshot.themeModeName)
        assertEquals(AppUiPrefsSnapshot.DEFAULT_GLASS_TIER_NAME, snapshot.glassTierName)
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
}
