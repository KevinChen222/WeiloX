package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.registry.NavigationRegistry
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot

/**
 * Pure, deterministic navigation planner that computes the minimal normal-path step sequence
 * from any current [UiHostSnapshot] to any canonical target in [UiTargetCatalogSpec].
 */
object UiNavigationPlanner {

    const val STEP_CLOSE_LYRICS_SHARE = "close_lyrics_share"
    const val STEP_CLOSE_LYRICS = "close_lyrics"
    const val STEP_CLOSE_QUEUE = "close_queue"
    const val STEP_COLLAPSE_PLAYER = "collapse_player"
    const val STEP_EXPAND_PLAYER = "expand_player"
    const val STEP_OPEN_LYRICS = "open_lyrics"
    const val STEP_OPEN_LYRICS_SHARE = "open_lyrics_share"
    const val STEP_OPEN_QUEUE = "open_queue"
    const val STEP_DISMISS_MENU = "dismiss_context_menu"
    const val STEP_OPEN_SETTINGS = "open_settings"
    const val STEP_OPEN_SETTINGS_SUBPAGE = "open_settings_subpage"
    const val STEP_CLOSE_SETTINGS = "close_settings"
    const val STEP_OPEN_SERVERS = "open_servers"
    const val STEP_OPEN_PLUGIN_DETAIL = "open_plugin_detail"
    const val STEP_OPEN_SHARES = "open_shares"
    const val STEP_CLOSE_SERVERS = "close_servers"
    const val STEP_SELECT_TAB = "select_tab"
    const val STEP_OPEN_SUBPAGE = "open_subpage"
    const val STEP_OPEN_ITEM = "open_item"
    const val STEP_SCROLL_TO_SECTION = "scroll_to_section"
    const val STEP_SCROLL_TO_ITEM = "scroll_to_item"
    const val STEP_SCROLL_TO_TARGET = "scroll_to_target"
    const val STEP_SCROLL_TO_CURRENT_QUEUE = "scroll_to_current_queue_item"
    const val STEP_OPEN_MORE_MENU = "open_more_menu"
    const val STEP_LOCATE_MENU_ITEM = "locate_menu_item"
    const val STEP_INPUT_SEARCH_QUERY = "input_search_query"
    const val STEP_SELECT_SEARCH_TAB = "select_search_tab"
    const val STEP_OPEN_SEARCH_RESULT = "open_search_result"
    const val STEP_ALIGN_STICKY_TITLE = "align_sticky_title"
    const val STEP_NAVIGATE_BACK = "navigate_back"

    private val LIBRARY_SIMPLE_SUBPAGES: Set<String> = setOf(
        "library.playlists", "library.albums", "library.artists", "library.songs",
        "library.genres", "library.starred", "library.folders", "library.local_folder",
        "library.podcasts", "library.downloads",
    )

    private val PLAYER_TARGETS: Set<String> = setOf(
        "player", "player.controls", "player.queue", "player.queue.current",
        "player.queue.item", "player.lyrics", "player.lyrics.share",
        "player.subview.header.current", "player.subview.header.more",
    )

    private val SECTION_KEYS: Set<String> = setOf("sectionId", "sectionTitle", "title", "index", "align", "offsetDp")
    private val ITEM_KEYS: Set<String> = setOf(
        "sectionId", "itemId", "trackId", "albumId", "entryId", "occurrence", "title", "index", "align", "offsetDp",
    )

    fun plan(
        snapshot: UiHostSnapshot,
        targetId: String,
        args: Map<String, String> = emptyMap(),
        via: String? = null,
        expectedRevision: Long? = null,
        targetRegistry: TargetRegistry = TargetRegistry.Empty,
        navigationRegistry: NavigationRegistry = NavigationRegistry.Empty,
    ): UiPlanResponse {
        val target = targetId.trim()
        val from = snapshot.currentPage.ifBlank { snapshot.currentTab }

        if (expectedRevision != null && expectedRevision != snapshot.revision) {
            return blocked(snapshot, from, target, UiNavErrorCodes.STALE_TARGET, "Expected revision $expectedRevision does not match live revision ${snapshot.revision}")
        }
        val descriptor = targetRegistry.findTarget(target) ?: UiTargetCatalogSpec.findTarget(target)
            ?: return blocked(snapshot, from, target, UiNavErrorCodes.TARGET_NOT_FOUND, "Unknown UI target '$target'")
        if (!snapshot.blockingDialogTag.isNullOrBlank() && target != "navigation.back") {
            return blocked(snapshot, from, target, UiNavErrorCodes.BLOCKED_BY_DIALOG, "Navigation blocked by modal dialog '${snapshot.blockingDialogTag}'")
        }
        UiTargetCatalogSpec.evaluateAvailability(descriptor, snapshot)?.let { (code, reason) -> return blocked(snapshot, from, target, code, reason) }
        val normalizedVia = via?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedVia != null && descriptor.supportedVia.isNotEmpty() && normalizedVia !in descriptor.supportedVia) {
            return blocked(snapshot, from, target, UiNavErrorCodes.INVALID_ARGUMENT, "Unsupported via '$normalizedVia' for '$target'; supported: ${descriptor.supportedVia.joinToString()}")
        }
        val s = UiNavigationPlannerOverlays.normalizeSnapshotFlags(snapshot)
        if (!UiTargetCatalogSpec.isKnownTarget(target) || navigationRegistry.hasEdge(target)) {
            return planDynamicTarget(snapshot, s, from, target, args, normalizedVia, navigationRegistry)
        }
        val missing = UiNavigationPlannerOverlays.findMissingRequiredParams(target, snapshot, args)
        if (missing.isNotEmpty()) {
            return UiPlanResponse(ok = false, revision = snapshot.revision, from = from, targetId = target, reachable = false, missingParams = missing,
                blockerCode = UiNavErrorCodes.MISSING_REQUIRED_PARAM, blockerReason = "Missing required parameter(s) for '$target': ${missing.joinToString()}")
        }
        val b = StepBuilder(from)
        planBuiltInTarget(b, s, target, args, normalizedVia)
        return UiPlanResponse(ok = true, revision = snapshot.revision, from = from, targetId = target, reachable = true, steps = b.build())
    }

    private fun planBuiltInTarget(
        b: StepBuilder,
        s: UiHostSnapshot,
        target: String,
        args: Map<String, String>,
        via: String?,
    ) {
        when {
            target == "navigation.back" -> b.add(STEP_NAVIGATE_BACK, "previous", "navigation.back")
            target in PLAYER_TARGETS || UiNavigationPlannerOverlays.isPlayerOverlayOrControl(target) -> planPlayerTarget(b, s, target, args)
            UiNavigationPlannerOverlays.isLicensesTarget(target) -> {
                exitPlayerAndMenu(b, s)
                UiNavigationPlannerOverlays.planLicensesTarget(s, target, args, b::add)
            }
            target == "settings" || target.startsWith("settings.") -> planSettingsTarget(b, s, target, args)
            target == "servers" || target.startsWith("servers.") -> planServersTarget(b, s, target, args)
            else -> planShellTarget(b, s, target, args, via)
        }
    }

    private fun planDynamicTarget(
        rawSnapshot: UiHostSnapshot,
        s: UiHostSnapshot,
        from: String,
        target: String,
        args: Map<String, String>,
        via: String?,
        navigationRegistry: NavigationRegistry,
    ): UiPlanResponse {
        val cleanOfBlockingOverlays = (target == "player" || target.startsWith("player.") || !s.isPlayerExpanded) &&
            s.openMenuOwner.isNullOrBlank()
        if (cleanOfBlockingOverlays && s.currentPage == target) {
            return UiPlanResponse(ok = true, revision = rawSnapshot.revision, from = from, targetId = target, reachable = true)
        }
        val stopAtAncestors = if (cleanOfBlockingOverlays) setOfNotNull(s.currentPage, s.settingsSubPage) else emptySet()
        val chain = navigationRegistry.resolveChain(target, s, args, stopAtAncestors)
            ?: return blocked(rawSnapshot, from, target, UiNavErrorCodes.STEP_FAILED,
                "No navigation path registered for '$target'")
        if (chain.blockerCode != null) {
            return blocked(rawSnapshot, from, target, chain.blockerCode, chain.blockerReason ?: "Target blocked")
        }
        if (chain.missingParams.isNotEmpty()) {
            return UiPlanResponse(
                ok = false, revision = rawSnapshot.revision, from = from, targetId = target,
                reachable = false, missingParams = chain.missingParams,
                blockerCode = UiNavErrorCodes.MISSING_REQUIRED_PARAM,
                blockerReason = "Missing required parameter(s) for '$target': ${chain.missingParams.joinToString()}",
            )
        }
        val b = StepBuilder(from)
        if (chain.anchorParentId !in stopAtAncestors) {
            planBuiltInTarget(b, s, chain.anchorParentId, args, via)
        }
        for (edge in chain.edges) {
            val forwarded = args.filterKeys { it in edge.requiredParams || it == "align" || it == "offsetDp" }
            b.add(edge.entryAction, edge.nodeId, edge.nodeId, edge.entryParams + forwarded)
        }
        return UiPlanResponse(ok = true, revision = rawSnapshot.revision, from = from, targetId = target,
            reachable = true, steps = b.build())
    }

    private fun planPlayerTarget(b: StepBuilder, s: UiHostSnapshot, target: String, args: Map<String, String>) {
        dismissUnrelatedMenu(b, s, null)
        if (!s.isPlayerExpanded) b.add(STEP_EXPAND_PLAYER, "player", "player")
        when (target) {
            "player", "player.controls" -> {
                if (s.isLyricsShareOpen) b.add(STEP_CLOSE_LYRICS_SHARE, "player.lyrics")
                if (s.isLyricsOpen) b.add(STEP_CLOSE_LYRICS, "player")
                if (s.isQueueOpen) b.add(STEP_CLOSE_QUEUE, "player")
            }
            "player.lyrics" -> {
                if (s.isLyricsShareOpen) b.add(STEP_CLOSE_LYRICS_SHARE, "player.lyrics")
                if (s.isQueueOpen) b.add(STEP_CLOSE_QUEUE, "player")
                if (!s.isLyricsOpen) b.add(STEP_OPEN_LYRICS, "player.lyrics", "player.lyrics")
            }
            "player.lyrics.share" -> {
                if (s.isQueueOpen) b.add(STEP_CLOSE_QUEUE, "player")
                if (!s.isLyricsOpen) b.add(STEP_OPEN_LYRICS, "player.lyrics", "player.lyrics")
                if (!s.isLyricsShareOpen) b.add(STEP_OPEN_LYRICS_SHARE, "player.lyrics.share", "player.lyrics.share")
            }
            "player.queue", "player.queue.current", "player.queue.item" -> {
                if (s.isLyricsShareOpen) b.add(STEP_CLOSE_LYRICS_SHARE, "player.lyrics")
                if (s.isLyricsOpen) b.add(STEP_CLOSE_LYRICS, "player")
                if (!s.isQueueOpen) b.add(STEP_OPEN_QUEUE, "player.queue", "player.queue")
                if (target == "player.queue.current") {
                    b.add(STEP_SCROLL_TO_CURRENT_QUEUE, target, target, alignSubset(args))
                } else if (target == "player.queue.item") {
                    b.add(STEP_SCROLL_TO_ITEM, target, target, itemSubset(args))
                }
            }
            "player.subview.header.current", "player.subview.header.more" -> {
                if (s.isLyricsShareOpen) b.add(STEP_CLOSE_LYRICS_SHARE, "player.lyrics")
                if (!s.isQueueOpen && !s.isLyricsOpen) b.add(STEP_OPEN_QUEUE, "player.queue", "player.queue")
            }
            else -> UiNavigationPlannerOverlays.planExtendedPlayerTarget(s, target, b::add)
        }
    }

    private fun planSettingsTarget(b: StepBuilder, s: UiHostSnapshot, target: String, args: Map<String, String>) {
        exitPlayerAndMenu(b, s)
        UiNavigationPlannerOverlays.closeShellModalsIfNeeded(s, target, b::add)
        if (s.isServersOpen) b.add(STEP_CLOSE_SERVERS, s.currentTab)
        val isPersonalizationChild = target == "settings.gestures.predictive_back" ||
            target == "settings.personalization.artist_page_style"
        val isBackupChild = target.startsWith("settings.backup.")
        val extendedSubpage = UiNavigationPlannerOverlays.resolveExtendedSettingsSubpage(target)
        val desiredSubpage = when {
            target == "settings" -> null
            isPersonalizationChild -> "settings.personalization"
            isBackupChild -> "settings.backup"
            extendedSubpage != null -> extendedSubpage
            else -> target
        }
        if (!s.isSettingsOpen) {
            b.add(STEP_OPEN_SETTINGS, "settings", "settings")
        } else if (desiredSubpage == null && s.settingsSubPage != null) {
            b.add(STEP_OPEN_SETTINGS_SUBPAGE, "settings", "settings", mapOf("subPage" to "root"))
        }
        if (desiredSubpage != null && (!s.isSettingsOpen || s.settingsSubPage != desiredSubpage)) {
            b.add(STEP_OPEN_SETTINGS_SUBPAGE, desiredSubpage, desiredSubpage, mapOf("subPage" to desiredSubpage.removePrefix("settings.")))
        }
        if ((isPersonalizationChild || isBackupChild || extendedSubpage != null) && (s.currentPage != target || alignSubset(args).isNotEmpty())) {
            b.add(STEP_SCROLL_TO_TARGET, target, target, alignSubset(args))
        }
    }

    private fun planServersTarget(b: StepBuilder, s: UiHostSnapshot, target: String, args: Map<String, String>) {
        exitPlayerAndMenu(b, s)
        UiNavigationPlannerOverlays.closeShellModalsIfNeeded(s, target, b::add)
        if (s.isSettingsOpen) b.add(STEP_CLOSE_SETTINGS, s.currentTab)
        if (!s.isServersOpen) {
            b.add(STEP_OPEN_SERVERS, "servers", "servers")
        } else if (target == "servers" && s.currentPage == "servers.plugin.detail") {
            b.add(STEP_NAVIGATE_BACK, "servers", "navigation.back")
        }
        if (target == "servers.plugin.detail") {
            val scopeKey = UiAutomationSupport.resolvePluginScopeKey(args)
            val alreadySame = s.isServersOpen && s.currentPage == target && s.currentEntityId == scopeKey
            if (!alreadySame) {
                if (s.isServersOpen && s.currentPage == target) b.add(STEP_NAVIGATE_BACK, "servers", "navigation.back")
                b.add(STEP_OPEN_PLUGIN_DETAIL, target, target, UiAutomationSupport.buildPluginDetailParams(args))
            }
        } else if (target == "servers.shares") {
            if (s.isServersOpen && s.currentPage == "servers.plugin.detail") b.add(STEP_NAVIGATE_BACK, "servers", "navigation.back")
            b.add(STEP_OPEN_SHARES, target, "servers.manage.shares")
        }
    }

    private fun planShellTarget(
        b: StepBuilder,
        s: UiHostSnapshot,
        target: String,
        args: Map<String, String>,
        via: String?,
    ) {
        val isTrackMenuItem = target.startsWith("library.playlist.track.more.")
        val expectedOwner = if (isTrackMenuItem) firstParam(args, "entryId", "trackId") else null
        val keepMenu = isTrackMenuItem && s.openMenuOwner != null &&
            (expectedOwner == null || s.openMenuOwner == expectedOwner) &&
            !s.isPlayerExpanded && !s.isSettingsOpen && !s.isServersOpen && !s.isLicensesOpen && !s.isDownloadsOpen
        if (!keepMenu) {
            exitPlayerAndMenu(b, s)
            UiNavigationPlannerOverlays.closeShellModalsIfNeeded(s, target, b::add)
            if (s.isSettingsOpen) b.add(STEP_CLOSE_SETTINGS, s.currentTab)
            if (s.isServersOpen) b.add(STEP_CLOSE_SERVERS, s.currentTab)
        }
        when {
            target == "onboarding" -> Unit
            target == "home" -> ensureTabRoot(b, s, "home")
            target == "home.section" || target == "plugin.home.section" -> {
                ensureTabRoot(b, s, "home")
                b.add(STEP_SCROLL_TO_SECTION, target, target, sectionSubset(args))
            }
            target == "home.hero.card" -> {
                ensureTabRoot(b, s, "home")
                b.add(STEP_SCROLL_TO_TARGET, target, target, itemSubset(args))
            }
            target == "home.section.item" -> {
                ensureTabRoot(b, s, "home")
                if (hasAny(args, "sectionId", "sectionTitle")) {
                    b.add(STEP_SCROLL_TO_SECTION, "home.section", "home.section", sectionSubset(args))
                }
                b.add(STEP_SCROLL_TO_ITEM, target, target, itemSubset(args))
            }
            target == "search" -> ensureTabRoot(b, s, "search")
            target == "search.input" -> {
                ensureTabRoot(b, s, "search")
                val q = args["query"]?.trim().orEmpty()
                if (q.isNotEmpty() && q != s.searchQuery) b.add(STEP_INPUT_SEARCH_QUERY, target, target, mapOf("query" to q))
            }
            target == "search.tab" || target == "plugin.search.tab" -> {
                ensureTabRoot(b, s, "search")
                val tabId = firstParam(args, "tabId", "tab").orEmpty()
                if (tabId != s.activeSearchTab) b.add(STEP_SELECT_SEARCH_TAB, target, target, mapOf("tabId" to tabId))
            }
            target == "search.result.item" -> {
                ensureTabRoot(b, s, "search")
                val q = args["query"]?.trim().orEmpty()
                if (q.isNotEmpty() && q != s.searchQuery) b.add(STEP_INPUT_SEARCH_QUERY, "search", "search.input", mapOf("query" to q))
                val tabId = firstParam(args, "tabId", "tab")
                if (!tabId.isNullOrEmpty() && tabId != s.activeSearchTab) {
                    b.add(STEP_SELECT_SEARCH_TAB, "search.tab", "search.tab", mapOf("tabId" to tabId))
                }
                b.add(STEP_SCROLL_TO_ITEM, target, target, itemSubset(args))
            }
            target == "library" -> ensureTabRoot(b, s, "library")
            target == "library.header.title" -> {
                ensureTabRoot(b, s, "library")
                args["stickyState"]?.trim()?.takeIf { it.isNotEmpty() }?.let { sticky ->
                    b.add(STEP_ALIGN_STICKY_TITLE, target, target, mapOf("stickyState" to sticky))
                }
            }
            target in LIBRARY_SIMPLE_SUBPAGES -> ensureLibrarySubpage(b, s, target)
            target == "library.albums.item" -> { ensureLibrarySubpage(b, s, "library.albums"); b.add(STEP_SCROLL_TO_TARGET, target, target, itemSubset(args)) }
            target.startsWith("library.downloads.") -> { ensureLibrarySubpage(b, s, "library.downloads"); b.add(STEP_SCROLL_TO_TARGET, target, target, alignSubset(args)) }
            target == "library.starred.tab" -> { ensureLibrarySubpage(b, s, "library.starred"); b.add(STEP_SCROLL_TO_TARGET, target, target, alignSubset(args)) }
            target == "library.edit" || target.startsWith("library.row.") -> { ensureTabRoot(b, s, "library"); b.add(STEP_SCROLL_TO_TARGET, target, target, alignSubset(args)) }
            target == "tab.home" || target == "tab.library" || target == "tab.search" -> ensureTabRoot(b, s, target.removePrefix("tab."))
            target.startsWith("tab.") || target.startsWith("mini_player.") -> Unit
            target.startsWith("library.playlist.") -> planPlaylistTarget(b, s, target, args, via, keepMenu)
            target == "library.album.detail" || target.startsWith("library.album.detail.") -> {
                planDetailVia(b, s, "library.album.detail", "library.albums", "albumId", args, via?.takeUnless { it == "library.album.detail" })
                when (target) {
                    "library.album.detail.track", "library.album.detail.track_more" ->
                        b.add(STEP_SCROLL_TO_ITEM, target, target, itemSubset(args))
                    "library.album.detail" -> Unit
                    else -> b.add(STEP_SCROLL_TO_TARGET, target, target, alignSubset(args))
                }
            }
            target == "library.artist.detail" || target.startsWith("library.artist.detail.") -> {
                planDetailVia(b, s, "library.artist.detail", "library.artists", "artistId", args, via?.takeUnless { it == "library.artist.detail" })
                if (target != "library.artist.detail") UiNavigationPlannerOverlays.planArtistSubTarget(s, target, args, b::add)
            }
            target == "library.genre.detail" -> planDetailVia(b, s, target, "library.genres", "genreId", args, via)
            target == "library.podcast.detail" -> planDetailVia(b, s, target, "library.podcasts", "podcastId", args, via)
            target.startsWith("plugin.library.section") -> planPluginLibraryTarget(b, s, target, args)
        }
    }

    private fun planPlaylistTarget(
        b: StepBuilder,
        s: UiHostSnapshot,
        target: String,
        args: Map<String, String>,
        via: String?,
        keepMenu: Boolean,
    ) {
        val isMenuItem = target.startsWith("library.playlist.track.more.")
        if (!keepMenu) {
            val playlistId = firstParam(args, "playlistId", "id")
            if (!isOnEntity(s, "library.playlist.detail", playlistId)) {
                planDetailVia(b, s, "library.playlist.detail", "library.playlists", "playlistId", args, via)
            }
            if (target == "library.playlist.detail.play" || target == "library.playlist.detail.shuffle") {
                b.add(STEP_SCROLL_TO_TARGET, target, target, alignSubset(args))
            } else if (target != "library.playlist.detail") {
                b.add(STEP_SCROLL_TO_ITEM, "library.playlist.track", "library.playlist.track", itemSubset(args))
            }
            if (target == "library.playlist.track.more" || isMenuItem) {
                b.add(STEP_OPEN_MORE_MENU, "library.playlist.track.more", "library.playlist.track.more", itemSubset(args))
            }
        }
        if (isMenuItem) {
            val actionKey = target.removePrefix("library.playlist.track.more.")
            b.add(STEP_LOCATE_MENU_ITEM, target, target, mapOf("actionId" to actionKey) + itemSubset(args))
        }
    }

    private fun planPluginLibraryTarget(b: StepBuilder, s: UiHostSnapshot, target: String, args: Map<String, String>) {
        ensureTabRoot(b, s, "library")
        b.add(STEP_SCROLL_TO_SECTION, "plugin.library.section", "plugin.library.section", sectionSubset(args))
        if (target == "plugin.library.section.item" || target == "plugin.library.section.item.more") {
            b.add(STEP_SCROLL_TO_ITEM, "plugin.library.section.item", "plugin.library.section.item", itemSubset(args))
        }
        if (target == "plugin.library.section.item.more") {
            b.add(STEP_OPEN_MORE_MENU, target, target, itemSubset(args))
        }
    }

    private fun planDetailVia(
        b: StepBuilder,
        s: UiHostSnapshot,
        detailTarget: String,
        parentSubpage: String,
        idKey: String,
        args: Map<String, String>,
        via: String?,
    ) {
        if (isOnEntity(s, detailTarget, firstParam(args, idKey, "id"))) return
        val openParams = buildMap {
            firstParam(args, idKey, "id")?.let { put(idKey, it) }
            firstParam(args, "title", "name", "playlistTitle")?.let { put("title", it) }
            args["index"]?.trim()?.takeIf { it.isNotEmpty() }?.let { put("index", it) }
            args["noZoom"]?.trim()?.takeIf { it.isNotEmpty() }?.let { put("noZoom", it) }
        }
        when (via) {
            "search" -> {
                ensureTabRoot(b, s, "search")
                val query = firstParam(args, "query", "title", "name").orEmpty()
                if (query.isNotEmpty() && query != s.searchQuery) {
                    b.add(STEP_INPUT_SEARCH_QUERY, "search", "search.input", mapOf("query" to query))
                }
                b.add(STEP_OPEN_SEARCH_RESULT, detailTarget, detailTarget, openParams)
            }
            "home" -> {
                ensureTabRoot(b, s, "home")
                if (hasAny(args, "sectionId", "sectionTitle")) {
                    b.add(STEP_SCROLL_TO_SECTION, "home.section", "home.section", sectionSubset(args))
                }
                b.add(STEP_OPEN_ITEM, detailTarget, detailTarget, openParams)
            }
            "library.artist.detail" -> {
                if (!isOnEntity(s, "library.artist.detail", args["artistId"])) {
                    ensureLibrarySubpage(b, s, "library.artists")
                    b.add(STEP_OPEN_ITEM, "library.artist.detail", "library.artist.detail", openParams)
                }
                b.add(STEP_OPEN_ITEM, detailTarget, detailTarget, openParams)
            }
            else -> {
                ensureLibrarySubpage(b, s, parentSubpage)
                b.add(STEP_OPEN_ITEM, detailTarget, detailTarget, openParams)
            }
        }
    }

    private fun ensureLibrarySubpage(b: StepBuilder, s: UiHostSnapshot, subpage: String) {
        val cleanShell = !s.isPlayerExpanded && !s.isSettingsOpen && !s.isServersOpen && !s.isLicensesOpen
        if (cleanShell && (s.currentPage == subpage || (subpage == "library.downloads" && s.isDownloadsOpen))) return
        val needsReset = s.currentTab != "library" || (!s.isDownloadsOpen && (!cleanShell || isDetailOrZoomOverlay(s)))
        if (needsReset) {
            b.add(STEP_SELECT_TAB, "library", "library", mapOf("tab" to "library"))
        } else if (cleanShell && !s.isDownloadsOpen && s.currentPage.startsWith("library.") && s.currentPage != subpage) {
            b.add(STEP_NAVIGATE_BACK, "library", "navigation.back")
        }
        b.add(STEP_OPEN_SUBPAGE, subpage, subpage, mapOf("subPage" to subpage))
    }

    private fun ensureTabRoot(b: StepBuilder, s: UiHostSnapshot, tab: String) {
        val closedModal = s.isSettingsOpen || s.isServersOpen || s.isPlayerExpanded || s.isLicensesOpen
        if (s.currentTab != tab || (!s.isDownloadsOpen && (closedModal || isDetailOrZoomOverlay(s)))) {
            b.add(STEP_SELECT_TAB, tab, tab, mapOf("tab" to tab))
        } else if (s.currentPage != tab && !s.isDownloadsOpen) {
            b.add(STEP_NAVIGATE_BACK, tab, "navigation.back")
        }
    }

    private fun isDetailOrZoomOverlay(s: UiHostSnapshot): Boolean =
        s.currentPage.endsWith(".detail") || s.activeOverlay == "library.album.detail" || s.activeOverlay == "library.podcast.detail"

    private fun exitPlayerAndMenu(b: StepBuilder, s: UiHostSnapshot) {
        dismissUnrelatedMenu(b, s, null)
        if (s.isLyricsShareOpen) b.add(STEP_CLOSE_LYRICS_SHARE, "player.lyrics")
        if (s.isLyricsOpen) b.add(STEP_CLOSE_LYRICS, "player")
        if (s.isQueueOpen) b.add(STEP_CLOSE_QUEUE, "player")
        if (s.isPlayerExpanded) b.add(STEP_COLLAPSE_PLAYER, s.currentTab)
    }

    private fun dismissUnrelatedMenu(b: StepBuilder, s: UiHostSnapshot, expectedOwner: String?) {
        val openOwner = s.openMenuOwner
        if (!openOwner.isNullOrBlank() && openOwner != expectedOwner) b.add(STEP_DISMISS_MENU, b.currentPage)
    }

    private fun isOnEntity(s: UiHostSnapshot, page: String, requestedId: String?): Boolean =
        !s.isPlayerExpanded && !s.isSettingsOpen && !s.isServersOpen && !s.isLicensesOpen && !s.isDownloadsOpen &&
            s.currentPage == page && (requestedId == null || s.currentEntityId == requestedId)

    private fun hasAny(args: Map<String, String>, vararg keys: String): Boolean = keys.any { !args[it].isNullOrBlank() }

    private fun firstParam(args: Map<String, String>, vararg keys: String): String? =
        keys.firstNotNullOfOrNull { args[it]?.trim()?.takeIf { v -> v.isNotEmpty() } }

    private fun alignSubset(args: Map<String, String>): Map<String, String> =
        args.filterKeys { it == "align" || it == "offsetDp" }

    private fun sectionSubset(args: Map<String, String>): Map<String, String> = args.filterKeys { it in SECTION_KEYS }

    private fun itemSubset(args: Map<String, String>): Map<String, String> = args.filterKeys { it in ITEM_KEYS }

    private fun blocked(s: UiHostSnapshot, from: String, target: String, code: String, reason: String): UiPlanResponse =
        UiPlanResponse(ok = false, revision = s.revision, from = from, targetId = target,
            reachable = false, blockerCode = code, blockerReason = reason)

    private class StepBuilder(initialPage: String) {
        var currentPage: String = initialPage
            private set
        private val steps = mutableListOf<UiNavStepSpec>()

        fun add(action: String, to: String, targetId: String? = null, params: Map<String, String> = emptyMap()) {
            steps += UiNavStepSpec(steps.size + 1, action, currentPage, to, targetId, params)
            currentPage = to
        }

        fun build(): List<UiNavStepSpec> = steps.toList()
    }
}
