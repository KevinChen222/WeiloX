package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiSourceKind
import java.util.Locale

/**
 * Paginated slice of UI target descriptors returned by [UiTargetCatalogSpec.queryTargets].
 */
data class UiTargetPage(
    val totalCount: Int,
    val nextCursor: String?,
    val targets: List<UiTargetDescriptor>,
)

/**
 * Static canonical target catalog covering all language-, theme-, and tab-order-independent
 * UI navigation and interaction targets.
 */
object UiTargetCatalogSpec {

    const val DEFAULT_PAGE_SIZE: Int = 50
    const val MAX_PAGE_SIZE: Int = 100

    private val ACT_CLICK: List<String> = listOf(UiNavActions.CLICK)
    private val ACT_CLICK_SCROLL: List<String> = listOf(UiNavActions.CLICK, UiNavActions.SCROLL)
    private val ACT_ITEM: List<String> = listOf(UiNavActions.CLICK, UiNavActions.LONG_CLICK, UiNavActions.SCROLL)
    private val ACT_SCROLL: List<String> = listOf(UiNavActions.SCROLL)
    private val ALIGN_VALUES: List<String> = UiAlignMode.entries.map { it.wireName }
    private val STICKY_VALUES: List<String> = listOf("before", "after")

    private fun p(
        name: String,
        type: String = "string",
        required: Boolean = false,
        desc: String = "",
        allowed: List<String> = emptyList(),
    ): UiTargetParamSpec = UiTargetParamSpec(name, type, required, desc, allowed)

    private fun t(
        id: String,
        category: String,
        desc: String,
        params: List<UiTargetParamSpec> = emptyList(),
        actions: List<String> = ACT_CLICK,
        via: List<String> = emptyList(),
        requiresLogin: Boolean = false,
        protectedFromMutation: Boolean = false,
        type: String = "custom",
    ): UiTargetDescriptor = UiTargetDescriptor(
        id = id,
        category = category,
        description = desc,
        params = params,
        supportedActions = actions,
        supportedVia = via,
        requiresLogin = requiresLogin,
        protectedFromMutation = protectedFromMutation,
        type = type,
    )

    private val alignParams: List<UiTargetParamSpec> = listOf(
        p("align", "enum", false, "Viewport alignment mode", ALIGN_VALUES),
        p("offsetDp", "float", false, "Additional vertical offset in dp"),
    )

    private val disambigParams: List<UiTargetParamSpec> = listOf(
        p("entryId", "string", false, "Unique item entry identifier"),
        p("occurrence", "int", false, "1-based occurrence among duplicate items"),
        p("index", "int", false, "0-based fallback list index"),
    )

    private val artistDetailParams: List<UiTargetParamSpec> = listOf(
        p("artistId", desc = "Artist ID"),
        p("name", desc = "Artist name"),
        p("index", "int"),
    )

    private val artistSubTargetVia: List<String> = listOf("library.artist.detail")

    val ALL_TARGETS: List<UiTargetDescriptor> = listOf(
        // Top-level tabs and shell navigation
        t("home", "tab", "Home root tab", actions = ACT_CLICK_SCROLL),
        t("home.section", "home", "Named or indexed section on Home",
            params = listOf(p("sectionId", desc = "Section ID or key"), p("title", desc = "Section title"), p("index", "int")) + alignParams,
            actions = ACT_SCROLL),
        t("home.section.item", "home", "Item inside a Home section",
            params = listOf(p("sectionId", desc = "Parent section ID"), p("itemId", desc = "Item ID"), p("title", desc = "Item title")) + disambigParams + alignParams,
            actions = ACT_ITEM),
        t("library", "tab", "Library root tab", actions = ACT_CLICK_SCROLL),
        t("search", "tab", "Search root tab", actions = ACT_CLICK_SCROLL),
        t("search.input", "search", "Search query input field",
            params = listOf(p("query", desc = "Search text to enter"), p("submit", "bool", false, "Submit search immediately")),
            actions = listOf(UiNavActions.CLICK, UiNavActions.INPUT_TEXT, UiNavActions.SUBMIT)),
        t("search.tab", "search", "Search result category tab",
            params = listOf(p("tabId", required = true, desc = "Search category tab key")),
            actions = ACT_CLICK),
        t("search.result.item", "search", "Single search result row or card",
            params = listOf(p("query", desc = "Search query"), p("tabId", desc = "Category tab"), p("itemId", desc = "Result ID"), p("title", desc = "Result title")) + disambigParams + alignParams,
            actions = ACT_ITEM),
        t("navigation.back", "navigation", "Navigate back one level or close topmost overlay",
            actions = listOf(UiNavActions.BACK, UiNavActions.CLICK)),

        // Library subpages and detail views
        t("library.playlists", "library", "Library playlists list", actions = ACT_CLICK_SCROLL),
        t("library.playlist.detail", "library", "Playlist detail page",
            params = listOf(p("playlistId", desc = "Playlist ID"), p("title", desc = "Playlist title"), p("index", "int")),
            actions = ACT_CLICK_SCROLL,
            via = listOf("library.playlists", "search", "home")),
        t("library.playlist.track", "library", "Track row inside a playlist detail page",
            params = listOf(p("playlistId", desc = "Playlist ID"), p("trackId", desc = "Track ID"), p("title", desc = "Track title")) + disambigParams + alignParams,
            actions = ACT_ITEM,
            via = listOf("library.playlists", "search")),
        t("library.playlist.track.more", "library", "More context menu trigger for a playlist track",
            params = listOf(p("playlistId", desc = "Playlist ID"), p("trackId", desc = "Track ID"), p("title", desc = "Track title")) + disambigParams + alignParams,
            actions = ACT_CLICK,
            via = listOf("library.playlists", "search")),
        t("library.playlist.track.more.cache", "library", "Cache or download menu item inside a playlist track more menu",
            params = listOf(p("playlistId", desc = "Playlist ID"), p("trackId", desc = "Track ID"), p("title", desc = "Track title")) + disambigParams,
            actions = ACT_CLICK,
            via = listOf("library.playlists", "search")),
        t("library.albums", "library", "Library albums grid", actions = ACT_CLICK_SCROLL),
        t("library.albums.item", "library", "Album card or list row inside Library Albums",
            params = listOf(p("albumId", desc = "Album ID"), p("title", desc = "Album title")) + disambigParams + alignParams,
            actions = listOf(UiNavActions.CLICK, UiNavActions.LONG_CLICK, "read", "locate", UiNavActions.SCROLL),
            via = listOf("library.albums"), type = "album_card"),
        t("library.album.detail", "library", "Album detail page",
            params = listOf(p("albumId", desc = "Album ID"), p("title", desc = "Album title"), p("index", "int")),
            actions = ACT_CLICK_SCROLL,
            via = listOf("library.albums", "search", "home", "library.artist.detail")),
        t("library.artists", "library", "Library artists list", actions = ACT_CLICK_SCROLL),
        t("library.artist.detail", "library", "Artist detail page",
            params = artistDetailParams,
            actions = ACT_CLICK_SCROLL,
            via = listOf("library.artists", "search")),
        t("library.artist.detail.back", "library", "Back navigation button on artist detail page",
            params = artistDetailParams, actions = ACT_CLICK, via = artistSubTargetVia, type = "button"),
        t("library.artist.detail.play", "library", "Primary play button on artist detail page",
            params = artistDetailParams, actions = ACT_CLICK, via = artistSubTargetVia, type = "button"),
        t("library.artist.detail.favorite", "library", "Favorite or follow button on artist detail page",
            params = artistDetailParams, actions = ACT_CLICK, via = artistSubTargetVia, type = "button"),
        t("library.artist.detail.more", "library", "More options menu trigger on artist detail page",
            params = artistDetailParams, actions = ACT_CLICK, via = artistSubTargetVia, type = "button"),
        t("library.artist.detail.share", "library", "Share action button on artist detail page (iOS 27 style)",
            params = artistDetailParams, actions = ACT_CLICK, via = artistSubTargetVia, type = "button"),
        t("library.artist.detail.info", "library", "Artist info button on artist detail page (iOS 27 style)",
            params = artistDetailParams, actions = ACT_CLICK, via = artistSubTargetVia, type = "button"),
        t("library.artist.detail.latest_release", "library", "Latest release spotlight card on artist detail page (iOS 27 style)",
            params = artistDetailParams + alignParams, actions = ACT_ITEM, via = artistSubTargetVia, type = "album_card"),
        t("library.artist.detail.top_songs", "library", "Top songs section on artist detail page",
            params = artistDetailParams + alignParams, actions = ACT_CLICK_SCROLL, via = artistSubTargetVia, type = "section"),
        t("library.artist.detail.bio", "library", "Artist biography section on artist detail page",
            params = artistDetailParams + alignParams, actions = ACT_CLICK_SCROLL, via = artistSubTargetVia, type = "section"),
        t("library.artist.detail.section_all", "library", "Expanded section-all overlay on artist detail page",
            params = artistDetailParams + alignParams, actions = ACT_CLICK_SCROLL, via = artistSubTargetVia, type = "dialog"),
        t("library.artist.detail.section_all.back", "library", "Back button closing expanded section-all overlay on artist detail page",
            params = artistDetailParams, actions = ACT_CLICK, via = artistSubTargetVia, type = "button"),
        t("library.songs", "library", "Library all songs list", actions = ACT_CLICK_SCROLL),
        t("library.genres", "library", "Library genres directory", actions = ACT_CLICK_SCROLL),
        t("library.genre.detail", "library", "Genre detail page",
            params = listOf(p("genreId", desc = "Genre key or name"), p("title", desc = "Genre title")),
            actions = ACT_CLICK_SCROLL,
            via = listOf("library.genres")),
        t("library.starred", "library", "Starred favorites page", actions = ACT_CLICK_SCROLL),
        t("library.folders", "library", "Remote music folders browser", actions = ACT_CLICK_SCROLL),
        t("library.local_folder", "library", "Local device folders browser", actions = ACT_CLICK_SCROLL),
        t("library.podcasts", "library", "Podcasts channels list", actions = ACT_CLICK_SCROLL),
        t("library.podcast.detail", "library", "Podcast channel detail page",
            params = listOf(p("podcastId", desc = "Podcast channel ID"), p("title", desc = "Channel title"), p("index", "int")),
            actions = ACT_CLICK_SCROLL,
            via = listOf("library.podcasts")),
        t("library.downloads", "library", "Offline downloads and cache manager", actions = ACT_CLICK_SCROLL),
        t("library.header.title", "library", "Library collapsing large title and sticky header",
            params = listOf(p("stickyState", "enum", false, "Sticky header threshold state", STICKY_VALUES)),
            actions = ACT_SCROLL),

        // Plugin source sections and tabs
        t("plugin.library.section", "plugin", "Plugin-provided library section",
            params = listOf(p("sectionId", desc = "Plugin section ID"), p("title", desc = "Section title"), p("index", "int")) + alignParams,
            actions = ACT_SCROLL, requiresLogin = true),
        t("plugin.library.section.item", "plugin", "Item inside a plugin library section",
            params = listOf(p("sectionId", desc = "Plugin section ID"), p("itemId", desc = "Item ID"), p("title", desc = "Item title")) + disambigParams + alignParams,
            actions = ACT_ITEM, requiresLogin = true),
        t("plugin.library.section.item.more", "plugin", "More context menu trigger for a plugin library section item",
            params = listOf(p("sectionId", desc = "Plugin section ID"), p("itemId", desc = "Item ID"), p("title", desc = "Item title")) + disambigParams + alignParams,
            actions = ACT_CLICK, requiresLogin = true),
        t("plugin.home.section", "plugin", "Plugin-provided Home section",
            params = listOf(p("sectionId", desc = "Plugin section ID"), p("title", desc = "Section title"), p("index", "int")) + alignParams,
            actions = ACT_SCROLL, requiresLogin = true),
        t("plugin.search.tab", "plugin", "Plugin-provided search result tab",
            params = listOf(p("tabId", required = true, desc = "Plugin search tab ID")),
            actions = ACT_CLICK, requiresLogin = true),

        // Now Playing sheet, queue, and lyrics
        t("player", "player", "Now Playing full-screen sheet",
            params = listOf(p("mode", "enum", false, "Dismiss mode", listOf("scrim", "back", "button"))),
            actions = listOf(UiNavActions.CLICK, UiNavActions.SCROLL, UiNavActions.DISMISS)),
        t("player.controls", "player", "Now Playing transport and seek controls",
            params = listOf(p("control", desc = "Control identifier such as play_pause, next, previous, seek")),
            actions = listOf(UiNavActions.CLICK, UiNavActions.SET_SLIDER),
            via = listOf("player")),
        t("player.queue", "player", "Now Playing Up Next queue panel",
            actions = ACT_CLICK_SCROLL, via = listOf("player")),
        t("player.queue.current", "player", "Legacy alias for player.subview.header.current inside Up Next queue",
            params = alignParams, actions = ACT_CLICK_SCROLL, via = listOf("player", "player.queue")),
        t("player.queue.item", "player", "Track row inside the Up Next queue",
            params = listOf(p("trackId", desc = "Track ID"), p("title", desc = "Track title")) + disambigParams + alignParams,
            actions = ACT_ITEM, via = listOf("player", "player.queue")),
        t("player.lyrics", "player", "Now Playing synchronized lyrics panel",
            actions = ACT_CLICK_SCROLL, via = listOf("player")),
        t("player.lyrics.share", "player", "Lyrics share card sheet",
            params = listOf(p("mode", "enum", false, "Dismiss mode", listOf("scrim", "back", "button"))),
            actions = listOf("read", UiNavActions.CLICK, UiNavActions.SCROLL, UiNavActions.DISMISS),
            via = listOf("player", "player.lyrics"), type = "dialog"),

        // Settings and servers
        t("settings", "settings", "Settings root screen", actions = ACT_CLICK_SCROLL),
        t("settings.local_scanner", "settings", "Local folder scanner rules subpage",
            actions = ACT_CLICK_SCROLL, via = listOf("settings")),
        t("settings.backup", "settings", "Backup and restore subpage",
            actions = ACT_CLICK_SCROLL, via = listOf("settings")),
        t("settings.appearance", "settings", "Appearance and personalization subpage",
            actions = ACT_CLICK_SCROLL, via = listOf("settings")),
        t("settings.personalization", "settings", "Settings personalization subpage",
            actions = ACT_CLICK_SCROLL, via = listOf("settings", "settings.appearance")),
        t("settings.appearance.assets", "settings", "Custom avatar and font subpage",
            actions = ACT_CLICK_SCROLL, via = listOf("settings", "settings.appearance")),
        t("settings.gestures.predictive_back", "settings", "Predictive back gesture toggle inside personalization settings",
            params = alignParams, actions = ACT_CLICK_SCROLL, via = listOf("settings", "settings.appearance", "settings.personalization")),
        t("settings.personalization.artist_page_style", "settings", "Artist page layout style selector (iOS 26 / iOS 27) inside personalization settings",
            params = listOf(p("option", "enum", false, "Artist page layout style", listOf("ios26", "ios27"))) + alignParams,
            actions = listOf("read", UiNavActions.CLICK, UiNavActions.SET_OPTION, UiNavActions.SCROLL),
            via = listOf("settings", "settings.appearance", "settings.personalization"), type = "button"),
        t("settings.playback_audio", "settings", "Playback and audio quality subpage",
            actions = ACT_CLICK_SCROLL, via = listOf("settings")),
        t("settings.hifi_dsp", "settings", "Hi-Fi audio and DSP settings subpage",
            actions = ACT_CLICK_SCROLL, via = listOf("settings", "settings.playback_audio")),
        t("settings.audio_output", "settings", "Audio output backend, buffer and DSD subpage",
            actions = ACT_CLICK_SCROLL, via = listOf("settings", "settings.playback_audio")),
        t("settings.lyrics", "settings", "Lyrics display, system and online sources subpage",
            actions = ACT_CLICK_SCROLL, via = listOf("settings")),
        t("settings.storage", "settings", "Offline downloads and cache storage subpage",
            actions = ACT_CLICK_SCROLL, via = listOf("settings")),
        t("settings.system", "settings", "System compatibility and plugin diagnostics subpage",
            actions = ACT_CLICK_SCROLL, via = listOf("settings")),
        t("settings.adb_test_session", "settings", "ADB Test Session read-only status screen",
            actions = emptyList(), via = listOf("settings"), protectedFromMutation = true),
        t("settings.adb_test_session.preauth_permissions", "settings", "ADB pre-authorization and core permissions read-only subpage",
            actions = emptyList(), via = listOf("settings", "settings.adb_test_session"), protectedFromMutation = true),
        t("settings.adb_test_session.plugin_test_scope", "settings", "ADB plugin test scope read-only subpage",
            actions = emptyList(), via = listOf("settings", "settings.adb_test_session"), protectedFromMutation = true),
        t("settings.adb_test_session.mcp_bridge", "settings", "ADB local MCP bridge read-only subpage",
            actions = emptyList(), via = listOf("settings", "settings.adb_test_session"), protectedFromMutation = true),
        t("settings.adb_test_session.playlist_grants", "settings", "ADB playlist permissions and grants read-only subpage",
            actions = emptyList(), via = listOf("settings", "settings.adb_test_session"), protectedFromMutation = true),
        t("settings.about", "settings", "About WeiloX and app updates subpage",
            actions = ACT_CLICK_SCROLL, via = listOf("settings")),
        t("onboarding", "onboarding", "Local-First onboarding hub when no source is active", actions = ACT_CLICK_SCROLL),
        t("servers", "servers", "Servers and audio sources management screen", actions = ACT_CLICK_SCROLL),
        t("servers.shares", "servers", "Remote public shares management sheet inside Servers",
            actions = ACT_CLICK_SCROLL, via = listOf("servers")),
        t("servers.plugin.detail", "servers", "Installed plugin or instance detail screen inside Servers",
            params = listOf(
                p("pluginId", required = false, desc = "Installed plugin scopeKey (<packageId> or <packageId>@<instanceId>)"),
                p("serverId", required = false, desc = "Canonical plugin ServerId (plugin:<scopeKey>)"),
                p("packageId", required = false, desc = "Plugin package identifier"),
                p("instanceId", required = false, desc = "Multi-instance discriminator"),
            ),
            actions = ACT_CLICK_SCROLL, via = listOf("servers")),
    ) + UiTargetCatalogExtendedTargets.ALL

    private val targetsById: Map<String, UiTargetDescriptor> = ALL_TARGETS.associateBy { it.id }

    private val PLUGIN_ONLY_TARGETS: Set<String> = setOf(
        "plugin.library.section",
        "plugin.library.section.item",
        "plugin.library.section.item.more",
        "plugin.home.section",
        "plugin.search.tab",
    )

    fun isKnownTarget(targetId: String): Boolean = targetId in targetsById

    fun findTarget(
        targetId: String,
        snapshot: UiHostSnapshot? = null,
    ): UiTargetDescriptor? {
        val base = targetsById[targetId.trim()] ?: return null
        return if (snapshot == null) base else enrichWithSnapshot(base, snapshot)
    }

    fun queryTargets(
        query: String? = null,
        cursor: String? = null,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        snapshot: UiHostSnapshot? = null,
    ): UiTargetPage {
        val normalizedQuery = query?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val filtered = if (normalizedQuery.isEmpty()) {
            ALL_TARGETS
        } else {
            ALL_TARGETS.filter { descriptor ->
                descriptor.id.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                    descriptor.category.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                    descriptor.description.lowercase(Locale.ROOT).contains(normalizedQuery)
            }
        }
        val offset = cursor?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val limit = pageSize.coerceIn(1, MAX_PAGE_SIZE)
        val slice = if (offset >= filtered.size) {
            emptyList()
        } else {
            filtered.subList(offset, minOf(offset + limit, filtered.size))
        }
        val nextOffset = offset + slice.size
        val nextCursor = if (nextOffset < filtered.size) nextOffset.toString() else null
        val enriched = if (snapshot == null) slice else slice.map { enrichWithSnapshot(it, snapshot) }
        return UiTargetPage(
            totalCount = filtered.size,
            nextCursor = nextCursor,
            targets = enriched,
        )
    }

    internal fun evaluateAvailability(
        descriptor: UiTargetDescriptor,
        snapshot: UiHostSnapshot,
    ): Pair<String, String>? {
        val id = descriptor.id
        if (id in snapshot.unavailableTargets) {
            val detail = snapshot.unavailableTargetReasons[id]
            val msg = if (detail != null) "Target '$id' is unavailable ($detail)" else "Target '$id' is unavailable for the active source"
            return UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE to msg
        }
        if (id in PLUGIN_ONLY_TARGETS && snapshot.activeSourceKind != UiSourceKind.PLUGIN) {
            return UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE to "Target '$id' requires an active plugin source"
        }
        if (id == "library.local_folder" && snapshot.activeSourceKind != UiSourceKind.LOCAL && !snapshot.hasLocalSource) {
            return UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE to "Local folder view requires an active local source"
        }
        if (id == "settings.local_scanner" && snapshot.activeSourceKind != UiSourceKind.LOCAL) {
            return UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE to "Local scanner rules require an active local folder source"
        }
        if (id == "library.folders" && !snapshot.supportsMusicFolders) {
            return UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE to "Music folders are unavailable for the active source"
        }
        if ((id == "library.podcasts" || id == "library.podcast.detail") && !snapshot.supportsPodcasts) {
            return UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE to "Podcasts are unavailable for the active source"
        }
        if ((id == "servers.shares" || id == "servers.shares.sheet") && !snapshot.supportsShareManagement) {
            return UiNavErrorCodes.UNAVAILABLE_FOR_SOURCE to "Share management is unavailable for the active source"
        }
        val needsLogin = id in snapshot.loginRequiredTargets ||
            (descriptor.requiresLogin && snapshot.activeSourceKind == UiSourceKind.PLUGIN && !snapshot.isLoggedIn)
        if (needsLogin) {
            return UiNavErrorCodes.REQUIRES_LOGIN to "Target '$id' requires an authenticated source session"
        }
        return null
    }

    private fun enrichWithSnapshot(
        descriptor: UiTargetDescriptor,
        snapshot: UiHostSnapshot,
    ): UiTargetDescriptor {
        val blocker = evaluateAvailability(descriptor, snapshot)
        return if (blocker == null) {
            descriptor.copy(reachable = true, unavailableReason = null, unreachableReason = null)
        } else {
            descriptor.copy(
                reachable = false,
                unavailableReason = blocker.first,
                unreachableReason = UiTargetCatalogExtendedTargets.resolveUnreachableReason(descriptor, snapshot, blocker.first),
                requiresLogin = descriptor.requiresLogin || blocker.first == UiNavErrorCodes.REQUIRES_LOGIN,
            )
        }
    }
}

/**
 * Static feature coverage manifest enumerating automation reachability and actionability
 * across all routes, subpages, modals, settings, and Now Playing surfaces.
 */
object UiFeatureCoverageManifest {

    private fun cov(
        route: String,
        targetId: String,
        discoverable: Boolean = true,
        reachable: Boolean = true,
        actionable: Boolean = true,
        notes: String = "",
    ): UiFeatureCoverageEntry = UiFeatureCoverageEntry(route, targetId, discoverable, reachable, actionable, notes)

    val entries: List<UiFeatureCoverageEntry> = listOf(
        cov("shell.tab.home", "home", notes = "Root Home tab"),
        cov("shell.home.section", "home.section", notes = "Home feed sections with viewport alignment"),
        cov("shell.home.section.item", "home.section.item", notes = "Home section cards and rows"),
        cov("shell.tab.library", "library", notes = "Root Library tab"),
        cov("shell.library.header", "library.header.title", notes = "Sticky large title before/after collapse verification"),
        cov("shell.tab.search", "search", notes = "Root Search tab"),
        cov("shell.search.input", "search.input", notes = "Search query entry"),
        cov("shell.search.tab", "search.tab", notes = "Search category tabs"),
        cov("shell.search.result", "search.result.item", notes = "Search result rows with disambiguation"),
        cov("shell.navigation.back", "navigation.back", notes = "Back stack and overlay dismissal"),
        cov("library.subpage.playlists", "library.playlists", notes = "Playlists directory"),
        cov("library.detail.playlist", "library.playlist.detail", notes = "Playlist track listing"),
        cov("library.detail.playlist.track", "library.playlist.track", notes = "Playlist track row with duplicate disambiguation"),
        cov("modal.context_menu.track", "library.playlist.track.more", notes = "Track Liquid Glass context menu"),
        cov("modal.context_menu.track.cache", "library.playlist.track.more.cache", notes = "Track menu cache/download item"),
        cov("library.subpage.albums", "library.albums", notes = "Albums grid"),
        cov("library.subpage.albums.item", "library.albums.item", notes = "Album card or list row inside Library Albums"),
        cov("library.detail.album", "library.album.detail", notes = "Album detail view"),
        cov("library.subpage.artists", "library.artists", notes = "Artists list"),
        cov("library.detail.artist", "library.artist.detail", notes = "Artist detail view"),
        cov("library.detail.artist.back", "library.artist.detail.back", notes = "Artist detail back button"),
        cov("library.detail.artist.play", "library.artist.detail.play", notes = "Artist detail play action"),
        cov("library.detail.artist.favorite", "library.artist.detail.favorite", notes = "Artist detail favorite/follow action"),
        cov("library.detail.artist.more", "library.artist.detail.more", notes = "Artist detail more menu trigger"),
        cov("library.detail.artist.share", "library.artist.detail.share", notes = "Artist detail share action"),
        cov("library.detail.artist.info", "library.artist.detail.info", notes = "Artist detail info button"),
        cov("library.detail.artist.latest_release", "library.artist.detail.latest_release", notes = "Artist detail latest release card"),
        cov("library.detail.artist.top_songs", "library.artist.detail.top_songs", notes = "Artist detail top songs section"),
        cov("library.detail.artist.bio", "library.artist.detail.bio", notes = "Artist detail biography section"),
        cov("library.detail.artist.section_all", "library.artist.detail.section_all", notes = "Artist detail expanded section overlay"),
        cov("library.detail.artist.section_all.back", "library.artist.detail.section_all.back", notes = "Artist detail expanded section overlay back button"),
        cov("library.subpage.songs", "library.songs", notes = "All songs list"),
        cov("library.subpage.genres", "library.genres", notes = "Genres list"),
        cov("library.detail.genre", "library.genre.detail", notes = "Genre detail view"),
        cov("library.subpage.starred", "library.starred", notes = "Starred favorites"),
        cov("library.subpage.folders", "library.folders", notes = "Remote folders browser"),
        cov("library.subpage.local_folder", "library.local_folder", notes = "Local device folders"),
        cov("library.subpage.podcasts", "library.podcasts", notes = "Podcasts directory"),
        cov("library.detail.podcast", "library.podcast.detail", notes = "Podcast episodes view"),
        cov("library.subpage.downloads", "library.downloads", notes = "Offline downloads manager"),
        cov("plugin.library.section", "plugin.library.section", notes = "Plugin library section"),
        cov("plugin.library.section.item", "plugin.library.section.item", notes = "Plugin library section item"),
        cov("plugin.library.section.item.more", "plugin.library.section.item.more", notes = "Plugin item context menu"),
        cov("plugin.home.section", "plugin.home.section", notes = "Plugin Home section"),
        cov("plugin.search.tab", "plugin.search.tab", notes = "Plugin search result tab"),
        cov("nowplaying.sheet", "player", notes = "Now Playing expanded sheet"),
        cov("nowplaying.controls", "player.controls", notes = "Transport buttons and seek slider"),
        cov("nowplaying.queue", "player.queue", notes = "Up Next queue panel"),
        cov("nowplaying.queue.current", "player.queue.current", notes = "Active queue track"),
        cov("nowplaying.queue.item", "player.queue.item", notes = "Queue item with disambiguation"),
        cov("nowplaying.lyrics", "player.lyrics", notes = "Synchronized lyrics view"),
        cov("nowplaying.lyrics.share", "player.lyrics.share", notes = "Lyrics share card modal"),
        cov("settings.root", "settings", notes = "Settings root page"),
        cov("settings.local_scanner", "settings.local_scanner", notes = "Local folder scanner rules subpage"),
        cov("settings.backup", "settings.backup", notes = "Backup and restore subpage"),
        cov("settings.appearance", "settings.appearance", notes = "Appearance and personalization subpage"),
        cov("settings.personalization", "settings.personalization", notes = "Personalization subpage"),
        cov("settings.appearance.assets", "settings.appearance.assets", notes = "Custom avatar and font subpage"),
        cov("settings.gestures.predictive_back", "settings.gestures.predictive_back", notes = "Predictive back gesture toggle"),
        cov("settings.personalization.artist_page_style", "settings.personalization.artist_page_style", notes = "Artist page layout style selector"),
        cov("settings.playback_audio", "settings.playback_audio", notes = "Playback and audio quality subpage"),
        cov("settings.hifi_dsp", "settings.hifi_dsp", notes = "Hi-Fi audio and DSP subpage"),
        cov("settings.audio_output", "settings.audio_output", notes = "Audio output and decoding subpage"),
        cov("settings.lyrics", "settings.lyrics", notes = "Lyrics subpage"),
        cov("settings.storage", "settings.storage", notes = "Offline and storage subpage"),
        cov("settings.system", "settings.system", notes = "System compatibility and diagnostics subpage"),
        cov("settings.adb_test_session", "settings.adb_test_session", actionable = false, notes = "Read-only inspection; mutations blocked by SelfElevationGuard"),
        cov("settings.adb_test_session.preauth_permissions", "settings.adb_test_session.preauth_permissions", actionable = false, notes = "Read-only inspection; mutations blocked by SelfElevationGuard"),
        cov("settings.adb_test_session.plugin_test_scope", "settings.adb_test_session.plugin_test_scope", actionable = false, notes = "Read-only inspection; mutations blocked by SelfElevationGuard"),
        cov("settings.adb_test_session.mcp_bridge", "settings.adb_test_session.mcp_bridge", actionable = false, notes = "Read-only inspection; mutations blocked by SelfElevationGuard"),
        cov("settings.adb_test_session.playlist_grants", "settings.adb_test_session.playlist_grants", actionable = false, notes = "Read-only inspection; mutations blocked by SelfElevationGuard"),
        cov("settings.about", "settings.about", notes = "About and updates subpage"),
        cov("onboarding.root", "onboarding", notes = "Local-First onboarding hub"),
        cov("servers.root", "servers", notes = "Servers and source manager"),
        cov("servers.shares", "servers.shares", notes = "Remote public shares management sheet"),
        cov("servers.plugin.detail", "servers.plugin.detail", notes = "Installed plugin or instance detail view"),
    ) + UiTargetCatalogExtendedTargets.COVERAGE
}
