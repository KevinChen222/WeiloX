package com.amplayer.navidrome.ui.settings

import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.playback.PlaybackSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
            "已同步的曲库索引、永久离线下载（已用 42.0 MB）、本地曲库、设备歌单与歌词手调偏移不受清理影响",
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

    @Test
    fun dsdOutputModeDisplayNamesAreConcisePcmAndDop() {
        assertEquals("PCM", DsdOutputMode.PCM_CONVERSION.displayName)
        assertEquals("DoP", DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT.displayName)
    }

    @Test
    fun liquidMenuActionsMarkOnlyCurrentSelectionAndResolveByActionId() {
        val options = DsdOutputMode.entries
        val actions = buildSettingsLiquidMenuActions(
            options = options,
            current = DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT,
            label = { it.displayName },
            optionTestTag = { "tag_${it.name}" },
            selectedIcon = null,
            unselectedIcon = null,
        )

        assertEquals(2, actions.size)
        assertEquals("PCM", actions[0].label)
        assertFalse(actions[0].isActive)
        assertEquals("tag_PCM_CONVERSION", actions[0].testTag)

        assertEquals("DoP", actions[1].label)
        assertTrue(actions[1].isActive)
        assertEquals("tag_DOP_WHEN_VERIFIED_BIT_PERFECT", actions[1].testTag)

        assertEquals(DsdOutputMode.PCM_CONVERSION, resolveSettingsLiquidMenuSelection(options, actions[0].id))
        assertEquals(DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT, resolveSettingsLiquidMenuSelection(options, actions[1].id))
        assertNull(resolveSettingsLiquidMenuSelection(options, "invalid"))
        assertNull(resolveSettingsLiquidMenuSelection(options, "opt_99"))
    }

    @Test
    fun themeAndReplayGainAndDirectStatusLabelsMatchRequirements() {
        assertEquals("跟随系统", themeModeDisplayName(AmThemeMode.SYSTEM))
        assertEquals("浅色", themeModeDisplayName(AmThemeMode.LIGHT))
        assertEquals("深色", themeModeDisplayName(AmThemeMode.DARK))
        assertEquals("OLED 黑", themeModeDisplayName(AmThemeMode.OLED_BLACK))

        assertEquals("关闭", replayGainModeLabel(ReplayGainMode.OFF))
        assertEquals("单曲", replayGainModeLabel(ReplayGainMode.TRACK))
        assertEquals("专辑", replayGainModeLabel(ReplayGainMode.ALBUM))
        assertEquals("智能", replayGainModeLabel(ReplayGainMode.AUTO))

        assertEquals("音频直通", summarizeHifiDspStatus(PlaybackSettings(directBypass = true)))
        assertEquals("默认", summarizeHifiDspStatus(PlaybackSettings(directBypass = false)))
    }
}
