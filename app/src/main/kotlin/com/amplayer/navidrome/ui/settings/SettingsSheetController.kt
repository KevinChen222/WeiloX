package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.contextmenu.rememberAmContextMenuState

@Stable
internal class SettingsSheetController(
    val rootListState: LazyListState = LazyListState(),
    val hifiDspListState: LazyListState = LazyListState(),
    val personalizationListState: LazyListState = LazyListState(),
    val adbTestSessionListState: LazyListState = LazyListState(),
    val settingsContextMenuState: AmContextMenuState = AmContextMenuState(),
    initialSubPage: SettingsSubPage = SettingsSubPage.ROOT,
    private val onSubPageChanged: ((SettingsSubPage) -> Unit)? = null,
) {
    var activeSubPage: SettingsSubPage by mutableStateOf(initialSubPage)
        private set

    var subPageNavForward: Boolean by mutableStateOf(true)
        private set

    fun openSubPage(target: SettingsSubPage) {
        if (target == SettingsSubPage.ROOT) {
            popToRoot()
            return
        }
        val transition = openSettingsSubPage(target)
        subPageNavForward = transition.isForward
        activeSubPage = transition.activeSubPage
        onSubPageChanged?.invoke(activeSubPage)
    }

    fun popToRoot() {
        val transition = popSettingsSubPageToRoot()
        subPageNavForward = transition.isForward
        activeSubPage = transition.activeSubPage
        onSubPageChanged?.invoke(activeSubPage)
    }

    fun activeListState(): LazyListState = when (activeSubPage) {
        SettingsSubPage.ROOT -> rootListState
        SettingsSubPage.HIFI_DSP -> hifiDspListState
        SettingsSubPage.CUSTOMIZATION -> personalizationListState
        SettingsSubPage.ADB_TEST_SESSION -> adbTestSessionListState
    }

    fun handleBack(onDismissSheet: () -> Unit) {
        when {
            settingsContextMenuState.isVisible -> settingsContextMenuState.dismiss()
            activeSubPage != SettingsSubPage.ROOT -> popToRoot()
            else -> onDismissSheet()
        }
    }
}

@Composable
internal fun rememberSettingsSheetController(
    rootListState: LazyListState = rememberLazyListState(),
    hifiDspListState: LazyListState = rememberLazyListState(),
    personalizationListState: LazyListState = rememberLazyListState(),
    adbTestSessionListState: LazyListState = rememberLazyListState(),
    settingsContextMenuState: AmContextMenuState = rememberAmContextMenuState(),
    initialSubPage: SettingsSubPage = SettingsSubPage.ROOT,
): SettingsSheetController {
    val savedSubPageName = rememberSaveable { mutableStateOf(initialSubPage.name) }
    return remember(
        rootListState,
        hifiDspListState,
        personalizationListState,
        adbTestSessionListState,
        settingsContextMenuState,
    ) {
        val restored = SettingsSubPage.entries.firstOrNull { it.name == savedSubPageName.value }
            ?: SettingsSubPage.ROOT
        SettingsSheetController(
            rootListState = rootListState,
            hifiDspListState = hifiDspListState,
            personalizationListState = personalizationListState,
            adbTestSessionListState = adbTestSessionListState,
            settingsContextMenuState = settingsContextMenuState,
            initialSubPage = restored,
            onSubPageChanged = { savedSubPageName.value = it.name },
        )
    }
}

internal val LocalSettingsSheetController = staticCompositionLocalOf<SettingsSheetController?> { null }
