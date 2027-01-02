package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloThemeRevealState
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.core.designsystem.mochi.triggerWeiloThemeChange
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.data.AppLanguagePreference
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.ui.SettingsLyricsSection
import com.amplayer.navidrome.ui.local.LocalScannerSettingsSection
import kotlin.math.roundToInt
import ui.feice.mochi.anim.mochiReduceMotion

@Composable
internal fun SettingsBackupSubPage(
    backup: @Composable () -> Unit,
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_home_backup_title),
        pageId = SettingsSubPage.BACKUP_RESTORE.automationPageId,
        pageTestTag = "settings_backup_page",
        listTestTag = "settings_backup_list",
        backTestTag = "settings_backup_back_button",
        doneTestTag = "settings_backup_done_button",
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
    ) {
        item(key = "settings_backup") {
            backup()
        }
    }
}

@Composable
internal fun SettingsLocalScannerSubPage(
    sourceState: SettingsSourceState,
    onRescan: () -> Unit,
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
    onFullRescan: () -> Unit = onRescan,
) {
    val activeServer = sourceState.activeServer
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_home_local_scanner_title),
        pageId = SettingsSubPage.LOCAL_SCANNER.automationPageId,
        pageTestTag = "settings_local_scanner_page",
        listTestTag = "settings_local_scanner_list",
        backTestTag = "settings_local_scanner_back_button",
        doneTestTag = "settings_local_scanner_done_button",
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
    ) {
        if (activeServer != null && activeServer.isLocalFolder) {
            item(key = "settings_local_scanner_${activeServer.id.value}") {
                val hasEnabledFolders = remember(activeServer.primaryUrl) {
                    LocalFolderManifestCodec.enabledFolders(activeServer.primaryUrl).isNotEmpty()
                }
                LocalScannerSettingsSection(
                    canRescan = hasEnabledFolders && !sourceState.isLocalScanning,
                    onRescan = onRescan,
                    onFullRescan = onFullRescan,
                )
            }
        }
    }
}

@Composable
internal fun SettingsAppearanceSubPage(
    appearanceState: SettingsAppearanceState,
    appearanceActions: SettingsAppearanceActions,
    resolvedAppLanguage: AppLanguagePreference,
    onSelectAppLanguage: (AppLanguagePreference) -> Unit,
    onOpenPersonalization: () -> Unit,
    onOpenAppearanceAssets: () -> Unit,
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    val context = LocalContext.current
    val colors = AmTheme.colors
    val toastController = LocalWeiloToastController.current
    val themeRevealState = LocalWeiloThemeRevealState.current
    val systemInDarkTheme = isSystemInDarkTheme()
    val reduceMotion = mochiReduceMotion()
    val tileBgAlpha = if (colors.isDark) 0.22f else 0.12f
    val followSystemLanguageLabel = stringResource(R.string.settings_language_follow_system)
    val zhCnLanguageLabel = stringResource(R.string.settings_language_zh_cn)
    val enLanguageLabel = stringResource(R.string.settings_language_en)
    val glassTintedLabel = stringResource(R.string.settings_glass_style_tinted)
    val glassClearLabel = stringResource(R.string.settings_glass_style_clear)

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_home_appearance_title),
        pageId = SettingsSubPage.APPEARANCE.automationPageId,
        pageTestTag = "settings_appearance_page",
        listTestTag = "settings_appearance_list",
        backTestTag = "settings_appearance_back_button",
        doneTestTag = "settings_appearance_done_button",
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
    ) {
        item(key = "appearance_theme_icon") {
            WeiloMochiListSection(header = stringResource(R.string.settings_appearance_section_theme_icon)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_theme_status")
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    ThemeModeMiniatureSelector(
                        selectedMode = appearanceState.themeMode,
                        onSelectMode = { next, origin ->
                            DebugEventRecorder.log("SETTINGS", "ThemeMode -> ${next.name}")
                            triggerWeiloThemeChange(
                                revealState = themeRevealState,
                                fromMode = appearanceState.themeMode,
                                toMode = next,
                                systemIsDark = systemInDarkTheme,
                                reduceMotion = reduceMotion,
                                origin = origin,
                            ) {
                                appearanceActions.onSelectThemeMode(next)
                            }
                        },
                    )
                }

                var activeLauncherIcon by remember(context) {
                    mutableStateOf(LauncherIconSwitcher.currentIcon(context))
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    AppLauncherIconSelector(
                        selectedIcon = activeLauncherIcon,
                        onSelectIcon = { nextIcon ->
                            if (LauncherIconSwitcher.applyIcon(context, nextIcon)) {
                                activeLauncherIcon = nextIcon
                                DebugEventRecorder.log("SETTINGS", "LauncherIcon -> ${nextIcon.name}")
                                toastController.showSuccess(
                                    title = context.getString(
                                        R.string.settings_app_icon_switched_title,
                                        nextIcon.displayLabel,
                                    ),
                                    subtitle = context.getString(R.string.settings_app_icon_switched_subtitle),
                                )
                            } else {
                                toastController.showError(
                                    context.getString(R.string.settings_app_icon_switch_failed),
                                )
                            }
                        },
                    )
                }
            }
        }

        item(key = "appearance_language_glass") {
            WeiloMochiListSection(header = stringResource(R.string.settings_appearance_section_language_glass)) {
                SettingsLiquidOptionMenuRow(
                    title = stringResource(R.string.settings_language_title),
                    options = AppLanguagePreference.entries,
                    current = resolvedAppLanguage,
                    label = { pref ->
                        when (pref) {
                            AppLanguagePreference.SYSTEM -> followSystemLanguageLabel
                            AppLanguagePreference.ZH_CN -> zhCnLanguageLabel
                            AppLanguagePreference.EN -> enLanguageLabel
                        }
                    },
                    onSelect = onSelectAppLanguage,
                    rowTestTag = "settings_app_language",
                    triggerTestTag = "settings_app_language_trigger",
                    optionTestTag = { "settings_app_language_${it.wireKey}" },
                    anchorId = "settings_app_language",
                    modifier = Modifier.padding(horizontal = 16.dp),
                )

                SettingsLiquidOptionMenuRow(
                    title = stringResource(R.string.settings_glass_style_title),
                    options = listOf(LiquidGlassTier.BALANCED_HAZE, LiquidGlassTier.ULTRA_LIQUID_GLASS),
                    current = appearanceState.glassTier.normalizedMode(),
                    label = { tier ->
                        if (tier.normalizedMode() == LiquidGlassTier.BALANCED_HAZE) glassTintedLabel else glassClearLabel
                    },
                    onSelect = appearanceActions.onSelectGlassTier,
                    rowTestTag = "settings_glass_style",
                    triggerTestTag = "settings_glass_style_trigger",
                    optionTestTag = { "settings_glass_style_${it.name.lowercase()}" },
                    anchorId = "settings_glass_style",
                    modifier = Modifier.padding(horizontal = 16.dp),
                )

                SettingsSlider(
                    title = stringResource(R.string.settings_glass_blur_strength_title),
                    value = appearanceState.glassBlurStrength,
                    range = AppUiPrefsSnapshot.MIN_GLASS_BLUR_STRENGTH..AppUiPrefsSnapshot.MAX_GLASS_BLUR_STRENGTH,
                    step = 0.1f,
                    default = AppUiPrefsSnapshot.DEFAULT_GLASS_BLUR_STRENGTH,
                    detents = listOf(0.5f, 1.0f, 1.5f),
                    format = { "${(it * 100f).roundToInt()}%" },
                    onCommit = appearanceActions.onSetGlassBlurStrength,
                    tag = "settings_glass_blur_strength",
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }

        item(key = "appearance_animated_artwork") {
            AnimatedArtworkSettingsSection()
        }

        item(key = "appearance_subpages") {
            WeiloMochiListSection(header = stringResource(R.string.settings_appearance_section_customization)) {
                SettingsCategoryEntryRow(
                    title = stringResource(R.string.settings_appearance_personalization_entry),
                    subtitle = stringResource(R.string.settings_appearance_personalization_subtitle),
                    iconSpec = WeiloMochiIcons.Sparkles,
                    iconTint = Color(0xFF5856D6),
                    iconContainerColor = Color(0xFF5856D6).copy(alpha = tileBgAlpha),
                    testTag = "settings_open_personalization",
                    automationTargetId = "settings.personalization",
                    onClick = onOpenPersonalization,
                )
                SettingsCategoryEntryRow(
                    title = stringResource(R.string.settings_appearance_assets_title),
                    subtitle = stringResource(R.string.settings_appearance_assets_subtitle),
                    iconSpec = WeiloMochiIcons.Font,
                    iconTint = Color(0xFFAF52DE),
                    iconContainerColor = Color(0xFFAF52DE).copy(alpha = tileBgAlpha),
                    testTag = "settings_open_visual_assets",
                    automationTargetId = "settings.appearance.assets",
                    onClick = onOpenAppearanceAssets,
                )
            }
        }
    }
}

@Composable
internal fun SettingsAppearanceAssetsSubPage(
    avatarSection: @Composable () -> Unit,
    fontSection: @Composable () -> Unit,
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_appearance_assets_title),
        pageId = SettingsSubPage.APPEARANCE_ASSETS.automationPageId,
        pageTestTag = "settings_appearance_assets_page",
        listTestTag = "settings_appearance_assets_list",
        backTestTag = "settings_appearance_assets_back_button",
        doneTestTag = "settings_appearance_assets_done_button",
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
    ) {
        item(key = "settings_custom_avatar") {
            avatarSection()
        }
        item(key = "settings_custom_font") {
            fontSection()
        }
    }
}

@Composable
internal fun SettingsLyricsSubPage(
    lyricsPreferences: LyricsPreferences,
    statusBarLyricsEnabled: Boolean,
    lockscreenLyricsEnabled: Boolean,
    lyricsActions: SettingsLyricsActions,
    listState: LazyListState,
    onBack: () -> Unit,
    onCloseSettings: () -> Unit,
) {
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_home_lyrics_title),
        pageId = SettingsSubPage.LYRICS.automationPageId,
        pageTestTag = "settings_lyrics_page",
        listTestTag = "settings_lyrics_list",
        backTestTag = "settings_lyrics_back_button",
        doneTestTag = "settings_lyrics_done_button",
        listState = listState,
        onBack = onBack,
        onCloseSettings = onCloseSettings,
    ) {
        item(key = "settings_lyrics") {
            SettingsLyricsSection(
                lyricsPreferences = lyricsPreferences,
                statusBarLyricsEnabled = statusBarLyricsEnabled,
                lockscreenLyricsEnabled = lockscreenLyricsEnabled,
                actions = lyricsActions,
            )
        }
    }
}
