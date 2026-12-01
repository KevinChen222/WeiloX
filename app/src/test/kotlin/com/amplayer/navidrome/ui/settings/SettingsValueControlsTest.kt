package com.amplayer.navidrome.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsValueControlsTest {
    @Test
    fun quotasFromDownloadsRemainVisibleWithoutChangingTheSavedValue() {
        for (mb in listOf(0, 5120, 10240, 1536)) {
            val options = includingCurrent(audioCachePresets, mb)
            assertEquals(1, options.count { it == mb })
            assertEquals(audioCachePresets + mb, options)
        }
        assertEquals(audioCachePresets, includingCurrent(audioCachePresets, 1024))
        assertEquals("关闭", quotaLabel(0))
        assertEquals("10 GB", quotaLabel(10240))
        assertEquals("1536 MB", quotaLabel(1536))
    }

    @Test
    fun subMegabyteCacheUsageIsDistinguishableFromEmpty() {
        assertEquals("0 B", cacheUsageLabel(0))
        assertEquals("1 B", cacheUsageLabel(1))
        assertEquals("1.0 KB", cacheUsageLabel(1024))
        assertEquals("1.5 MB", cacheUsageLabel(1_572_864))
    }

    @Test
    fun gainSnapsToHalfDecibelsAcrossFullSupportedRange() {
        val range = -12f..12f
        assertEquals(-12f, snapSetting(-12.1f, range, 0.5f), 0f)
        assertEquals(-8.5f, snapSetting(-8.52f, range, 0.5f), 0f)
        assertEquals(0f, snapSetting(0.01f, range, 0.5f), 0f)
        assertEquals(12f, snapSetting(12.3f, range, 0.5f), 0f)
    }
}
