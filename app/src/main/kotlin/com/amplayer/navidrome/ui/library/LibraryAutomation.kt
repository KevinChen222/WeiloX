package com.amplayer.navidrome.ui.library

import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiTargetDescriptor
import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.NavigationNodeContributor
import com.amplayer.navidrome.core.automation.registry.NavigationNodeEdge
import com.amplayer.navidrome.core.automation.registry.TargetCatalogContributor
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Domain automation contributor for Library root, sticky header, playlists, and track context menus.
 */
@Singleton
class LibraryAutomationContributor @Inject constructor() :
    TargetCatalogContributor,
    NavigationNodeContributor {

    override val contributorId: String = "library"

    override fun targets(): List<UiTargetDescriptor> = listOf(
        UiTargetDescriptor(
            id = "library",
            category = "tab",
            description = "Library root tab",
            supportedActions = listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            type = AutomationTargetType.PAGE.wireName,
        ),
        UiTargetDescriptor(
            id = "library.header.title",
            category = "library",
            description = "Library collapsing large title and sticky header",
            params = listOf(
                UiTargetParamSpec(
                    name = "stickyState",
                    type = "enum",
                    description = "Sticky header threshold state",
                    allowedValues = listOf("before", "after"),
                ),
            ),
            supportedActions = listOf(UiNavActions.SCROLL),
            type = AutomationTargetType.SECTION.wireName,
        ),
        UiTargetDescriptor(
            id = "library.playlists",
            category = "library",
            description = "Library playlists list",
            supportedActions = AutomationTargetType.LIST.defaultActions + listOf(UiNavActions.CLICK),
            type = AutomationTargetType.LIST.wireName,
        ),
        UiTargetDescriptor(
            id = TARGET_LIBRARY_ALBUMS_ITEM,
            category = "library",
            description = "Album card or list row inside Library Albums",
            params = listOf(
                UiTargetParamSpec("albumId", "string", description = "Album ID"),
                UiTargetParamSpec("title", "string", description = "Album title"),
                UiTargetParamSpec("entryId", "string", description = "Server-scoped album entry ID (<serverId>:<albumId>)"),
                UiTargetParamSpec("occurrence", "int", description = "1-based occurrence among duplicate titles"),
                UiTargetParamSpec("index", "int", description = "0-based fallback visual index"),
            ),
            supportedActions = listOf(UiNavActions.CLICK, UiNavActions.LONG_CLICK, "read", "locate", UiNavActions.SCROLL),
            supportedVia = listOf("library.albums"),
            type = AutomationTargetType.ALBUM_CARD.wireName,
        ),
        UiTargetDescriptor(
            id = "library.playlist.track.more.cache",
            category = "library",
            description = "Cache or download menu item inside a playlist track more menu",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("library.playlists", "search"),
            type = AutomationTargetType.MENU_ITEM.wireName,
        ),
        UiTargetDescriptor(
            id = "library.artist.detail.back",
            category = "library",
            description = "Back navigation button on the artist detail page",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("library.artist.detail"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "library.artist.detail.play",
            category = "library",
            description = "Primary play button on the artist detail page",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("library.artist.detail"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "library.artist.detail.favorite",
            category = "library",
            description = "Favorite or follow button on the artist detail page",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("library.artist.detail"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "library.artist.detail.more",
            category = "library",
            description = "More options menu trigger on the artist detail page",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("library.artist.detail"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "library.artist.detail.share",
            category = "library",
            description = "Share artist action button on the artist detail page (iOS 27 style)",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("library.artist.detail"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "library.artist.detail.info",
            category = "library",
            description = "Artist info button opening biography or metadata details (iOS 27 style)",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("library.artist.detail"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "library.artist.detail.latest_release",
            category = "library",
            description = "Latest release spotlight card on the artist detail page (iOS 27 style)",
            supportedActions = AutomationTargetType.ALBUM_CARD.defaultActions + listOf(UiNavActions.CLICK, UiNavActions.SCROLL),
            supportedVia = listOf("library.artist.detail"),
            type = AutomationTargetType.ALBUM_CARD.wireName,
        ),
        UiTargetDescriptor(
            id = "library.artist.detail.top_songs",
            category = "library",
            description = "Top songs section on the artist detail page",
            supportedActions = AutomationTargetType.SECTION.defaultActions + listOf(UiNavActions.CLICK),
            supportedVia = listOf("library.artist.detail"),
            type = AutomationTargetType.SECTION.wireName,
        ),
        UiTargetDescriptor(
            id = "library.artist.detail.bio",
            category = "library",
            description = "Artist biography section on the artist detail page",
            supportedActions = AutomationTargetType.SECTION.defaultActions + listOf(UiNavActions.CLICK),
            supportedVia = listOf("library.artist.detail"),
            type = AutomationTargetType.SECTION.wireName,
        ),
        UiTargetDescriptor(
            id = "library.artist.detail.section_all",
            category = "library",
            description = "Expanded section-all overlay on the artist detail page",
            params = listOf(
                UiTargetParamSpec("sectionId", "string", description = "Artist section ID"),
                UiTargetParamSpec("title", "string", description = "Artist section title"),
                UiTargetParamSpec("index", "int", description = "0-based artist section index"),
            ),
            supportedActions = AutomationTargetType.DIALOG.defaultActions + listOf(
                UiNavActions.CLICK,
                UiNavActions.SCROLL,
                UiNavActions.DISMISS,
            ),
            supportedVia = listOf("library.artist.detail"),
            type = AutomationTargetType.DIALOG.wireName,
        ),
        UiTargetDescriptor(
            id = "library.artist.detail.section_all.back",
            category = "library",
            description = "Back button closing the section-all overlay on the artist detail page",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("library.artist.detail"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "library.album.detail.metadata",
            category = "library",
            description = "Genre, year, and audio quality metadata row below the album artist",
            supportedActions = AutomationTargetType.SECTION.defaultActions,
            supportedVia = listOf("library.album.detail"),
            type = AutomationTargetType.SECTION.wireName,
        ),
        UiTargetDescriptor(
            id = "library.album.detail.description",
            category = "library",
            description = "Editorial album description block in the album hero header",
            supportedActions = AutomationTargetType.SECTION.defaultActions + listOf(UiNavActions.CLICK),
            supportedVia = listOf("library.album.detail"),
            type = AutomationTargetType.SECTION.wireName,
        ),
        UiTargetDescriptor(
            id = "library.album.detail.description.toggle",
            category = "library",
            description = "Expand or collapse toggle for an overflowing album description",
            supportedActions = listOf(UiNavActions.CLICK),
            supportedVia = listOf("library.album.detail"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
        UiTargetDescriptor(
            id = "library.album.detail.footer",
            category = "library",
            description = "Album footer section showing release date, track count, copyright, and release details",
            supportedActions = AutomationTargetType.SECTION.defaultActions,
            supportedVia = listOf("library.album.detail"),
            type = AutomationTargetType.SECTION.wireName,
        ),
        UiTargetDescriptor(
            id = "library.album.detail.copyright",
            category = "library",
            description = "Multiline album copyright block supporting tap-to-expand when overflowing",
            supportedActions = AutomationTargetType.SECTION.defaultActions + listOf(UiNavActions.CLICK),
            supportedVia = listOf("library.album.detail"),
            type = AutomationTargetType.SECTION.wireName,
        ),
        UiTargetDescriptor(
            id = "library.album.detail.release_info",
            category = "library",
            description = "Collapsible release details toggle exposing secondary album metadata",
            supportedActions = listOf(UiNavActions.CLICK, "toggle"),
            supportedVia = listOf("library.album.detail"),
            type = AutomationTargetType.BUTTON.wireName,
        ),
    )

    override fun edges(): List<NavigationNodeEdge> = listOf(
        NavigationNodeEdge(
            nodeId = "library.playlists",
            parentId = "library",
            entryAction = UiNavigationPlanner.STEP_OPEN_SUBPAGE,
            entryParams = mapOf("subPage" to "library.playlists"),
        ),
        NavigationNodeEdge(
            nodeId = "library.albums",
            parentId = "library",
            entryAction = UiNavigationPlanner.STEP_OPEN_SUBPAGE,
            entryParams = mapOf("subPage" to "library.albums"),
        ),
        NavigationNodeEdge(
            nodeId = "library.artists",
            parentId = "library",
            entryAction = UiNavigationPlanner.STEP_OPEN_SUBPAGE,
            entryParams = mapOf("subPage" to "library.artists"),
        ),
        NavigationNodeEdge(
            nodeId = "library.album.detail.metadata",
            parentId = "library.album.detail",
            entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
        ),
        NavigationNodeEdge(
            nodeId = "library.album.detail.description",
            parentId = "library.album.detail",
            entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
        ),
        NavigationNodeEdge(
            nodeId = "library.album.detail.description.toggle",
            parentId = "library.album.detail",
            entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
        ),
        NavigationNodeEdge(
            nodeId = "library.album.detail.footer",
            parentId = "library.album.detail",
            entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
        ),
        NavigationNodeEdge(
            nodeId = "library.album.detail.copyright",
            parentId = "library.album.detail",
            entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
        ),
        NavigationNodeEdge(
            nodeId = "library.album.detail.release_info",
            parentId = "library.album.detail",
            entryAction = UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
        ),
    )
}
