package com.amplayer.navidrome.ui.settings

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.lyrics.LyricsViewModel

@Immutable
data class SettingsLyricsActions(
    val setShowTranslation: (Boolean) -> Unit = {},
    val setShowRomanization: (Boolean) -> Unit = {},
    val setInactiveLineBlurEnabled: (Boolean) -> Unit = {},
    val setKeepScreenOn: (Boolean) -> Unit = {},
    val setStatusBarLyricsEnabled: (Boolean) -> Unit = {},
    val setLockscreenLyricsEnabled: (Boolean) -> Unit = {},
    val setEnableLrcLib: (Boolean) -> Unit = {},
    val setEnableAmllTtmlDb: (Boolean) -> Unit = {},
)

internal fun bindSettingsLyricsActions(
    lyricsViewModel: LyricsViewModel,
    downloadsViewModel: DownloadsViewModel,
): SettingsLyricsActions = SettingsLyricsActions(
    setShowTranslation = lyricsViewModel::setShowTranslation,
    setShowRomanization = lyricsViewModel::setShowRomanization,
    setInactiveLineBlurEnabled = lyricsViewModel::setInactiveLineBlurEnabled,
    setKeepScreenOn = lyricsViewModel::setKeepScreenOn,
    setStatusBarLyricsEnabled = downloadsViewModel::setStatusBarLyricsEnabled,
    setLockscreenLyricsEnabled = downloadsViewModel::setLockscreenLyricsEnabled,
    setEnableLrcLib = lyricsViewModel::setEnableLrcLib,
    setEnableAmllTtmlDb = lyricsViewModel::setEnableAmllTtmlDb,
)
