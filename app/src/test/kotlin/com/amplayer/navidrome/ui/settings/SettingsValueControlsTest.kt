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
        assertEquals("Off", quotaLabel(0))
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
            "Clearing…",
            formatCacheQuotaStatusText(
                usedBytes = 42_000_000L,
                isClearing = true,
                lastFreedBytes = null,
                usageSummarySuffix = "covers, catalog, lyrics & probes",
            ),
        )
        assertEquals(
            "Used 10.0 MB · covers, catalog, lyrics & probes",
            formatCacheQuotaStatusText(
                usedBytes = 10L * 1024L * 1024L,
                isClearing = false,
                lastFreedBytes = null,
                usageSummarySuffix = "covers, catalog, lyrics & probes",
            ),
        )
        assertEquals(
            "Freed 38.0 MB",
            formatCacheQuotaStatusText(
                usedBytes = 0L,
                isClearing = false,
                lastFreedBytes = 38L * 1024L * 1024L,
                usageSummarySuffix = "covers, catalog, lyrics & probes",
            ),
        )
        assertEquals(
            "Freed 30.0 MB · Remaining 2.0 MB",
            formatCacheQuotaStatusText(
                usedBytes = 2L * 1024L * 1024L,
                isClearing = false,
                lastFreedBytes = 30L * 1024L * 1024L,
            ),
        )
        assertEquals(
            "Synced library index, permanent offline downloads (used 42.0 MB), local library, device playlists, and manual lyric offsets are unaffected by cache cleanup.",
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
        assertEquals("Auto", DsdOutputMode.AUTO.displayName)
        assertEquals("Prefer Native DSD", DsdOutputMode.PREFER_NATIVE_DSD.displayName)
        assertEquals("Prefer DoP", DsdOutputMode.PREFER_DOP.displayName)
        assertEquals("Always PCM", DsdOutputMode.ALWAYS_PCM.displayName)
        assertEquals(DsdOutputMode.ALWAYS_PCM, DsdOutputMode.PCM_CONVERSION)
        assertEquals(DsdOutputMode.PREFER_DOP, DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT)
    }

    @Test
    fun liquidMenuActionsMarkOnlyCurrentSelectionAndResolveByActionId() {
        val options = DsdOutputMode.entries
        val actions = buildSettingsLiquidMenuActions(
            options = options,
            current = DsdOutputMode.PREFER_DOP,
            label = { it.displayName },
            optionTestTag = { "tag_${it.name}" },
            selectedIcon = null,
            unselectedIcon = null,
        )

        assertEquals(4, actions.size)
        assertEquals("Auto", actions[0].label)
        assertFalse(actions[0].isActive)
        assertEquals("tag_AUTO", actions[0].testTag)

        assertEquals("Prefer Native DSD", actions[1].label)
        assertFalse(actions[1].isActive)
        assertEquals("tag_PREFER_NATIVE_DSD", actions[1].testTag)

        assertEquals("Prefer DoP", actions[2].label)
        assertTrue(actions[2].isActive)
        assertEquals("tag_PREFER_DOP", actions[2].testTag)

        assertEquals("Always PCM", actions[3].label)
        assertFalse(actions[3].isActive)
        assertEquals("tag_ALWAYS_PCM", actions[3].testTag)

        assertEquals(DsdOutputMode.AUTO, resolveSettingsLiquidMenuSelection(options, actions[0].id))
        assertEquals(DsdOutputMode.PREFER_NATIVE_DSD, resolveSettingsLiquidMenuSelection(options, actions[1].id))
        assertEquals(DsdOutputMode.PREFER_DOP, resolveSettingsLiquidMenuSelection(options, actions[2].id))
        assertEquals(DsdOutputMode.ALWAYS_PCM, resolveSettingsLiquidMenuSelection(options, actions[3].id))
        assertNull(resolveSettingsLiquidMenuSelection(options, "invalid"))
        assertNull(resolveSettingsLiquidMenuSelection(options, "opt_99"))
    }

    @Test
    fun themeAndReplayGainAndDirectStatusLabelsMatchRequirements() {
        assertEquals("Follow System", themeModeDisplayName(AmThemeMode.SYSTEM))
        assertEquals("Light", themeModeDisplayName(AmThemeMode.LIGHT))
        assertEquals("Dark", themeModeDisplayName(AmThemeMode.DARK))
        assertEquals("OLED Black", themeModeDisplayName(AmThemeMode.OLED_BLACK))

        assertEquals("Off", replayGainModeLabel(ReplayGainMode.OFF))
        assertEquals("Track", replayGainModeLabel(ReplayGainMode.TRACK))
        assertEquals("Album", replayGainModeLabel(ReplayGainMode.ALBUM))
        assertEquals("Auto", replayGainModeLabel(ReplayGainMode.AUTO))

        assertEquals("Audio Direct", summarizeHifiDspStatus(PlaybackSettings(directBypass = true)))
        assertEquals("Default", summarizeHifiDspStatus(PlaybackSettings(directBypass = false)))
    }
}
