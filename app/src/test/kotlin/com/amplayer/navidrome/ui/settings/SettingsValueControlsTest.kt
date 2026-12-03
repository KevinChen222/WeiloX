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
        assertEquals("1.50 GB", cacheUsageLabel(1_610_612_736L))
    }

    @Test
    fun otherCachePresetsAndStatusFormattingMatchExactCompletionSemantics() {
        assertEquals(listOf(128, 256, 512, 1024, 2048), otherCachePresets)
        assertEquals(
            "清理中…",
            formatCacheQuotaStatusText(
                usedBytes = 42_000_000L,
                isClearing = true,
                lastFreedBytes = null,
                usageSummarySuffix = "含封面、目录、歌词与探测",
            ),
        )
        assertEquals(
            "已用 10.0 MB · 含封面、目录、歌词与探测",
            formatCacheQuotaStatusText(
                usedBytes = 10L * 1024L * 1024L,
                isClearing = false,
                lastFreedBytes = null,
                usageSummarySuffix = "含封面、目录、歌词与探测",
            ),
        )
        assertEquals(
            "已释放 38.0 MB",
            formatCacheQuotaStatusText(
                usedBytes = 0L,
                isClearing = false,
                lastFreedBytes = 38L * 1024L * 1024L,
                usageSummarySuffix = "含封面、目录、歌词与探测",
            ),
        )
        assertEquals(
            "已释放 30.0 MB · 剩余 2.0 MB",
            formatCacheQuotaStatusText(
                usedBytes = 2L * 1024L * 1024L,
                isClearing = false,
                lastFreedBytes = 30L * 1024L * 1024L,
            ),
        )
        assertEquals(
            "永久离线下载（已用 42.0 MB）、本地曲库、设备歌单与歌词手调偏移不受清理影响",
            formatProtectedStorageNote(42L * 1024L * 1024L),
        )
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
