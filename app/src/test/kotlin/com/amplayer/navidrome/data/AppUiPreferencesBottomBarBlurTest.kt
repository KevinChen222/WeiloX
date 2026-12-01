package com.amplayer.navidrome.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppUiPreferencesBottomBarBlurTest {

    @Test
    fun `snapshot defaults expose 10dp bottom bar blur and unset custom font`() {
        val snapshot = AppUiPrefsSnapshot()
        assertEquals(10f, snapshot.bottomBarBlurRadiusDp, 1e-4f)
        assertNull(snapshot.customFontPath)
        assertNull(snapshot.customFontName)
    }

    @Test
    fun `clampBottomBarBlurRadiusDp enforces 0 through 32 dp and handles non-finite values`() {
        assertEquals(0f, AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(-12f), 1e-4f)
        assertEquals(0f, AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(0f), 1e-4f)
        assertEquals(10f, AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(10f), 1e-4f)
        assertEquals(18f, AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(18f), 1e-4f)
        assertEquals(32f, AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(32f), 1e-4f)
        assertEquals(32f, AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(99f), 1e-4f)
        assertEquals(10f, AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(Float.NaN), 1e-4f)
        assertEquals(10f, AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(Float.POSITIVE_INFINITY), 1e-4f)
        assertEquals(10f, AppUiPrefsSnapshot.clampBottomBarBlurRadiusDp(Float.NEGATIVE_INFINITY), 1e-4f)
    }

    @Test
    fun `snapshot stores custom font path and display name`() {
        val snapshot = AppUiPrefsSnapshot(
            bottomBarBlurRadiusDp = 16f,
            customFontPath = "/data/user/0/app/files/custom_fonts/inter.ttf",
            customFontName = "Inter",
        )
        assertEquals(16f, snapshot.bottomBarBlurRadiusDp, 1e-4f)
        assertEquals("/data/user/0/app/files/custom_fonts/inter.ttf", snapshot.customFontPath)
        assertEquals("Inter", snapshot.customFontName)
    }
}
