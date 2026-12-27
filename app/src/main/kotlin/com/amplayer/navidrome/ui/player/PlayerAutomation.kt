package com.amplayer.navidrome.ui.player

import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiTargetDescriptor
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.NavigationNodeContributor
import com.amplayer.navidrome.core.automation.registry.NavigationNodeEdge
import com.amplayer.navidrome.core.automation.registry.TargetCatalogContributor
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Domain automation contributor for Now Playing, Up Next queue, and synchronized lyrics surfaces.
 */
@Singleton
class PlayerAutomationContributor @Inject constructor() :
    TargetCatalogContributor,
    NavigationNodeContributor {

    override val contributorId: String = "player"

    override fun targets(): List<UiTargetDescriptor> = listOf(
        UiTargetDescriptor(
            id = "player",
            category = "player",
            description = "Now Playing full-screen sheet",
            supportedActions = listOf(UiNavActions.CLICK, UiNavActions.SCROLL, UiNavActions.DISMISS),
            type = AutomationTargetType.PAGE.wireName,
        ),
        UiTargetDescriptor(
            id = "player.controls",
            category = "player",
            description = "Now Playing transport and seek controls",
            supportedActions = listOf(UiNavActions.CLICK, UiNavActions.SET_SLIDER),
            supportedVia = listOf("player"),
            type = AutomationTargetType.CUSTOM.wireName,
        ),
        UiTargetDescriptor(
            id = "player.queue",
            category = "player",
            description = "Now Playing Up Next queue panel",
            supportedActions = AutomationTargetType.LIST.defaultActions + listOf(UiNavActions.CLICK),
            supportedVia = listOf("player"),
            type = AutomationTargetType.LIST.wireName,
        ),
        UiTargetDescriptor(
            id = "player.queue.current",
            category = "player",
            description = "Currently playing item inside the Up Next queue",
            supportedActions = listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("player", "player.queue"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "player.lyrics",
            category = "player",
            description = "Now Playing synchronized lyrics panel",
            supportedActions = listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("player"),
            type = AutomationTargetType.PAGE.wireName,
        ),
        UiTargetDescriptor(
            id = "player.lyrics.share",
            category = "player",
            description = "Lyrics share card sheet",
            supportedActions = listOf("read", UiNavActions.CLICK, UiNavActions.SCROLL, UiNavActions.DISMISS),
            supportedVia = listOf("player", "player.lyrics"),
            type = AutomationTargetType.DIALOG.wireName,
        ),
        UiTargetDescriptor(
            id = "player.signal_path.dsd_fallback_reason",
            category = "player",
            description = "DSD conversion or fallback reason banner inside signal path sheet",
            supportedActions = listOf("read"),
            supportedVia = listOf("player.signal_path.sheet"),
            type = AutomationTargetType.CUSTOM.wireName,
        ),
    )

    override fun edges(): List<NavigationNodeEdge> = listOf(
        NavigationNodeEdge(
            nodeId = "player.queue",
            parentId = "player",
            entryAction = UiNavigationPlanner.STEP_OPEN_QUEUE,
        ),
        NavigationNodeEdge(
            nodeId = "player.lyrics",
            parentId = "player",
            entryAction = UiNavigationPlanner.STEP_OPEN_LYRICS,
        ),
        NavigationNodeEdge(
            nodeId = "player.lyrics.share",
            parentId = "player.lyrics",
            entryAction = UiNavigationPlanner.STEP_OPEN_LYRICS_SHARE,
        ),
    )
}
