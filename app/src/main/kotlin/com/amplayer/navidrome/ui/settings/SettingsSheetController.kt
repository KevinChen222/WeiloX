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
    private val listStatesByPage: MutableMap<SettingsSubPage, LazyListState> = mutableMapOf(
        SettingsSubPage.ROOT to rootListState,
        SettingsSubPage.HIFI_DSP to hifiDspListState,
        SettingsSubPage.CUSTOMIZATION to personalizationListState,
        SettingsSubPage.ADB_TEST_SESSION to adbTestSessionListState,
    )

    var backStack: List<SettingsSubPage> by mutableStateOf(initialSubPage.canonicalStack())
        private set

    val activeSubPage: SettingsSubPage
        get() = backStack.last()

    val parentSubPage: SettingsSubPage?
        get() = backStack.getOrNull(backStack.lastIndex - 1)

    val canPopBack: Boolean
        get() = backStack.size > 1

    var subPageNavForward: Boolean by mutableStateOf(true)
        private set

    private var pendingResetOnOpen: Boolean = false

    fun markDismissed() {
        pendingResetOnOpen = true
    }

    fun consumePendingResetOnOpen() {
        if (!pendingResetOnOpen) return
        pendingResetOnOpen = false
        if (backStack.size > 1 || activeSubPage != SettingsSubPage.ROOT) {
            subPageNavForward = true
            backStack = listOf(SettingsSubPage.ROOT)
            onSubPageChanged?.invoke(SettingsSubPage.ROOT)
        }
    }

    fun openSubPage(target: SettingsSubPage) {
        pendingResetOnOpen = false
        if (target == activeSubPage) return
        if (target == SettingsSubPage.ROOT) {
            popToRoot()
            return
        }
        val existingIdx = backStack.indexOf(target)
        if (existingIdx >= 0) {
            subPageNavForward = false
            backStack = backStack.subList(0, existingIdx + 1)
        } else {
            subPageNavForward = true
            backStack = target.canonicalStack()
        }
        onSubPageChanged?.invoke(activeSubPage)
    }

    fun popBack(): Boolean {
        if (backStack.size <= 1) return false
        subPageNavForward = false
        backStack = backStack.dropLast(1)
        onSubPageChanged?.invoke(activeSubPage)
        return true
    }

    fun popToRoot() {
        val transition = popSettingsSubPageToRoot()
        subPageNavForward = transition.isForward
        backStack = listOf(transition.activeSubPage)
        onSubPageChanged?.invoke(activeSubPage)
    }

    fun listStateFor(page: SettingsSubPage): LazyListState =
        listStatesByPage.getOrPut(page) { LazyListState() }

    fun activeListState(): LazyListState = listStateFor(activeSubPage)

    fun handleBack(onDismissSheet: () -> Unit) {
        when {
            settingsContextMenuState.isVisible -> settingsContextMenuState.dismiss()
            canPopBack -> popBack()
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
