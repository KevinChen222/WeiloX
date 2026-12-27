package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot

/**
 * Extended planning routines for modal overlays (`settings.licenses`, `library.downloads`,
 * `player.lyrics.controls_sheet`, `player.signal_path.sheet`, `player.toolbox.sheet`) and
 * artist `section_all` so [UiNavigationPlanner] stays concise and under the hygiene line limit.
 */
object UiNavigationPlannerOverlays {

    const val STEP_OPEN_LICENSES = "open_licenses"
    const val STEP_CLOSE_LICENSES = "close_licenses"
    const val STEP_CLOSE_DOWNLOADS = "close_downloads"
    const val STEP_OPEN_SECTION_ALL = "open_section_all"
    const val STEP_OPEN_LYRICS_CONTROLS = "open_lyrics_controls"
    const val STEP_OPEN_SIGNAL_PATH = "open_signal_path"
    const val STEP_OPEN_TOOLBOX = "open_toolbox"

    private val EXTENDED_PLAYER_SUBPAGES: Set<String> = setOf(
        "player.collapse", "player.play_pause", "player.previous", "player.next", "player.seek_bar",
        "player.favorite", "player.more", "player.signal_path", "player.toolbox",
        "player.lyrics_button", "player.queue_button",
        "player.queue.shuffle", "player.queue.repeat", "player.queue.autoplay", "player.queue.history",
        "player.lyrics.canvas", "player.lyrics.more", "player.lyrics.controls_sheet",
        "player.lyrics.toggle_translation", "player.lyrics.toggle_romanization",
        "player.lyrics.offset_minus", "player.lyrics.offset_value", "player.lyrics.offset_plus",
        "player.lyrics.blur_toggle", "player.lyrics.keep_screen_on_toggle",
        "player.lyrics.refetch", "player.lyrics.share_button", "player.lyrics.controls_close",
        "player.lyrics.share.sheet", "player.lyrics.share.close", "player.lyrics.share.selector",
        "player.lyrics.share.line", "player.lyrics.share.theme",
        "player.lyrics.share.toggle_translation", "player.lyrics.share.save_gallery",
        "player.lyrics.share.system_send", "player.lyrics.share.status",
        "player.signal_path.sheet", "player.signal_path.quality_cap",
        "player.signal_path.badge_mode", "player.signal_path.dsd_fallback_reason",
        "player.signal_path.done",
        "player.toolbox.sheet", "player.toolbox.sleep_timer.off",
        "player.toolbox.sleep_timer.preset", "player.toolbox.sleep_timer.end_of_track",
        "player.toolbox.crossfade.toggle", "player.toolbox.crossfade.slider", "player.toolbox.done",
    )

    fun isPlayerOverlayOrControl(target: String): Boolean =
        target in EXTENDED_PLAYER_SUBPAGES || target.startsWith("player.menu.")

    fun isLicensesTarget(target: String): Boolean =
        target == "settings.licenses" || target.startsWith("settings.licenses.")

    fun isExtendedSettingsChild(target: String): Boolean =
        target == "settings.about.licenses" ||
            target == "settings.appearance.theme_mode" ||
            target.startsWith("settings.system.")

    fun resolveExtendedSettingsSubpage(target: String): String? = when {
        target == "settings.about.licenses" -> "settings.about"
        target == "settings.appearance.theme_mode" -> "settings.appearance"
        target.startsWith("settings.system.") -> "settings.system"
        else -> null
    }

    fun closeShellModalsIfNeeded(
        s: UiHostSnapshot,
        target: String,
        addStep: (action: String, to: String, targetId: String?, params: Map<String, String>) -> Unit,
    ) {
        if (s.isLicensesOpen && !isLicensesTarget(target)) {
            addStep(STEP_CLOSE_LICENSES, s.currentTab, "navigation.back", emptyMap())
        }
        if (s.isDownloadsOpen && target != "library.downloads" && !target.startsWith("library.downloads.")) {
            addStep(STEP_CLOSE_DOWNLOADS, s.currentTab, "navigation.back", emptyMap())
        }
    }

    fun planLicensesTarget(
        s: UiHostSnapshot,
        target: String,
        args: Map<String, String>,
        addStep: (action: String, to: String, targetId: String?, params: Map<String, String>) -> Unit,
    ) {
        if (s.isServersOpen) addStep(UiNavigationPlanner.STEP_CLOSE_SERVERS, s.currentTab, null, emptyMap())
        if (s.isDownloadsOpen) addStep(STEP_CLOSE_DOWNLOADS, s.currentTab, "navigation.back", emptyMap())
        if (!s.isLicensesOpen) {
            addStep(STEP_OPEN_LICENSES, "settings.licenses", "settings.licenses", emptyMap())
        }
        if (target == "settings.licenses.item") {
            val itemParams = args.filterKeys { it in setOf("itemId", "entryId", "title", "index", "align", "offsetDp") }
            addStep(UiNavigationPlanner.STEP_SCROLL_TO_ITEM, target, target, itemParams)
        }
    }

    fun planExtendedPlayerTarget(
        s: UiHostSnapshot,
        target: String,
        addStep: (action: String, to: String, targetId: String?, params: Map<String, String>) -> Unit,
    ) {
        when {
            target == "player.collapse" -> {
                if (s.isLyricsShareOpen) addStep(UiNavigationPlanner.STEP_CLOSE_LYRICS_SHARE, "player.lyrics", null, emptyMap())
            }
            target.startsWith("player.queue.") -> {
                if (s.isLyricsShareOpen) addStep(UiNavigationPlanner.STEP_CLOSE_LYRICS_SHARE, "player.lyrics", null, emptyMap())
                if (s.isLyricsOpen) addStep(UiNavigationPlanner.STEP_CLOSE_LYRICS, "player", null, emptyMap())
                if (!s.isQueueOpen) addStep(UiNavigationPlanner.STEP_OPEN_QUEUE, "player.queue", "player.queue", emptyMap())
            }
            target.startsWith("player.lyrics.share.") -> {
                if (s.isQueueOpen) addStep(UiNavigationPlanner.STEP_CLOSE_QUEUE, "player", null, emptyMap())
                if (!s.isLyricsOpen) addStep(UiNavigationPlanner.STEP_OPEN_LYRICS, "player.lyrics", "player.lyrics", emptyMap())
                if (!s.isLyricsShareOpen) addStep(UiNavigationPlanner.STEP_OPEN_LYRICS_SHARE, "player.lyrics.share", "player.lyrics.share", emptyMap())
            }
            target.startsWith("player.lyrics.") -> {
                if (s.isLyricsShareOpen) addStep(UiNavigationPlanner.STEP_CLOSE_LYRICS_SHARE, "player.lyrics", null, emptyMap())
                if (s.isQueueOpen) addStep(UiNavigationPlanner.STEP_CLOSE_QUEUE, "player", null, emptyMap())
                if (!s.isLyricsOpen) addStep(UiNavigationPlanner.STEP_OPEN_LYRICS, "player.lyrics", "player.lyrics", emptyMap())
                val needsControlsSheet = target == "player.lyrics.controls_sheet" ||
                    target in LYRICS_CONTROLS_SHEET_CHILDREN
                if (needsControlsSheet && s.activeOverlay != "player.lyrics.controls_sheet") {
                    addStep(STEP_OPEN_LYRICS_CONTROLS, "player.lyrics.controls_sheet", "player.lyrics.controls_sheet", emptyMap())
                }
            }
            target.startsWith("player.signal_path.") -> {
                if (s.isLyricsShareOpen) addStep(UiNavigationPlanner.STEP_CLOSE_LYRICS_SHARE, "player.lyrics", null, emptyMap())
                if (s.isLyricsOpen) addStep(UiNavigationPlanner.STEP_CLOSE_LYRICS, "player", null, emptyMap())
                if (s.isQueueOpen) addStep(UiNavigationPlanner.STEP_CLOSE_QUEUE, "player", null, emptyMap())
                if (s.activeOverlay != "player.signal_path.sheet") {
                    addStep(STEP_OPEN_SIGNAL_PATH, "player.signal_path.sheet", "player.signal_path.sheet", emptyMap())
                }
            }
            target.startsWith("player.toolbox.") -> {
                if (s.isLyricsShareOpen) addStep(UiNavigationPlanner.STEP_CLOSE_LYRICS_SHARE, "player.lyrics", null, emptyMap())
                if (s.isLyricsOpen) addStep(UiNavigationPlanner.STEP_CLOSE_LYRICS, "player", null, emptyMap())
                if (s.isQueueOpen) addStep(UiNavigationPlanner.STEP_CLOSE_QUEUE, "player", null, emptyMap())
                if (s.activeOverlay != "player.toolbox.sheet") {
                    addStep(STEP_OPEN_TOOLBOX, "player.toolbox.sheet", "player.toolbox.sheet", emptyMap())
                }
            }
            else -> {
                if (s.isLyricsShareOpen) addStep(UiNavigationPlanner.STEP_CLOSE_LYRICS_SHARE, "player.lyrics", null, emptyMap())
                if (s.isLyricsOpen && !target.startsWith("player.menu.")) {
                    addStep(UiNavigationPlanner.STEP_CLOSE_LYRICS, "player", null, emptyMap())
                }
                if (s.isQueueOpen && !target.startsWith("player.menu.")) {
                    addStep(UiNavigationPlanner.STEP_CLOSE_QUEUE, "player", null, emptyMap())
                }
            }
        }
    }

    fun planArtistSubTarget(
        s: UiHostSnapshot,
        target: String,
        args: Map<String, String>,
        addStep: (action: String, to: String, targetId: String?, params: Map<String, String>) -> Unit,
    ) {
        if (target == "library.artist.detail.section_all" || target == "library.artist.detail.section_all.back") {
            if (s.activeOverlay != "library.artist.detail.section_all") {
                val sectionParams = args.filterKeys { it in setOf("sectionId", "title", "index") }
                addStep(STEP_OPEN_SECTION_ALL, "library.artist.detail.section_all", "library.artist.detail.section_all", sectionParams)
            }
            return
        }
        val params = args.filterKeys { it in setOf("align", "offsetDp", "sectionId", "title", "index") }
        addStep(UiNavigationPlanner.STEP_SCROLL_TO_TARGET, target, target, params)
    }

    private val LYRICS_CONTROLS_SHEET_CHILDREN: Set<String> = setOf(
        "player.lyrics.offset_minus",
        "player.lyrics.offset_value",
        "player.lyrics.offset_plus",
        "player.lyrics.blur_toggle",
        "player.lyrics.keep_screen_on_toggle",
        "player.lyrics.refetch",
        "player.lyrics.share_button",
        "player.lyrics.controls_close",
    )

    /**
     * Resolves the semantic dismiss step sequence for a supported overlay target
     * (`player.lyrics.share`, `player.lyrics.share.sheet`, or `player`) under `back`/`button`.
     */
    fun planSemanticDismiss(
        s: UiHostSnapshot,
        target: String,
        mode: String = "back",
    ): List<UiNavStepSpec> {
        val normalizedMode = mode.trim().lowercase().ifEmpty { "back" }
        val normalizedTarget = target.trim()
        return when {
            normalizedTarget == "player.lyrics.share" || normalizedTarget == "player.lyrics.share.sheet" -> {
                if (!s.isLyricsShareOpen && s.activeOverlay != "player.lyrics.share") {
                    emptyList()
                } else {
                    val stepTarget = if (normalizedMode == "button") "player.lyrics.share.close" else "player.lyrics.share"
                    listOf(
                        UiNavStepSpec(
                            step = 1,
                            action = UiNavigationPlanner.STEP_CLOSE_LYRICS_SHARE,
                            from = "player.lyrics.share",
                            to = "player.lyrics",
                            targetId = stepTarget,
                            params = mapOf("mode" to normalizedMode),
                        ),
                    )
                }
            }
            normalizedTarget == "player" || normalizedTarget == "player.collapse" -> {
                if (!s.isPlayerExpanded) {
                    emptyList()
                } else {
                    val stepTarget = if (normalizedMode == "button" || normalizedTarget == "player.collapse") "player.collapse" else "player"
                    listOf(
                        UiNavStepSpec(
                            step = 1,
                            action = UiNavigationPlanner.STEP_COLLAPSE_PLAYER,
                            from = s.currentPage.ifBlank { "player" },
                            to = s.currentTab,
                            targetId = stepTarget,
                            params = mapOf("mode" to normalizedMode),
                        ),
                    )
                }
            }
            else -> emptyList()
        }
    }

    fun normalizeSnapshotFlags(s: UiHostSnapshot): UiHostSnapshot {
        val p = s.currentPage
        val licenses = s.isLicensesOpen || p == "settings.licenses" || p.startsWith("settings.licenses.")
        val downloads = s.isDownloadsOpen || p == "library.downloads" || p.startsWith("library.downloads.")
        val lyricsShare = s.isLyricsShareOpen || p == "player.lyrics.share" || p.startsWith("player.lyrics.share.")
        val lyrics = s.isLyricsOpen || lyricsShare || p == "player.lyrics" || p.startsWith("player.lyrics.")
        val queue = s.isQueueOpen || p == "player.queue" || p.startsWith("player.queue.")
        val player = s.isPlayerExpanded || lyrics || queue || p == "player" || p.startsWith("player.")
        val settingsSub = s.settingsSubPage ?: when {
            licenses -> null
            p == "settings.gestures.predictive_back" || p == "settings.personalization.artist_page_style" -> "settings.personalization"
            p.startsWith("settings.") -> p
            else -> null
        }
        return s.copy(
            isPlayerExpanded = player,
            isQueueOpen = queue,
            isLyricsOpen = lyrics,
            isLyricsShareOpen = lyricsShare,
            isLicensesOpen = licenses,
            isDownloadsOpen = downloads,
            isSettingsOpen = !licenses && (s.isSettingsOpen || p == "settings" || p.startsWith("settings.")),
            settingsSubPage = settingsSub,
            isServersOpen = s.isServersOpen || p == "servers" || p.startsWith("servers."),
        )
    }

    fun findMissingRequiredParams(target: String, s: UiHostSnapshot, args: Map<String, String>): List<String> {
        fun hasAny(vararg keys: String): Boolean = keys.any { !args[it].isNullOrBlank() }
        return when (target) {
            "search.tab", "plugin.search.tab" -> if (hasAny("tabId", "tab")) emptyList() else listOf("tabId")
            "servers.plugin.detail" -> if (hasAny("pluginId", "serverId", "packageId")) emptyList() else listOf("pluginId")
            "library.album.detail" -> if (s.currentPage == target || hasAny("albumId", "id", "title", "index")) emptyList() else listOf("albumId")
            "library.artist.detail" -> if (s.currentPage == target || hasAny("artistId", "id", "name", "title", "index")) emptyList() else listOf("artistId")
            "library.genre.detail" -> if (s.currentPage == target || hasAny("genreId", "genre", "title", "index")) emptyList() else listOf("genreId")
            "library.podcast.detail" -> if (s.currentPage == target || hasAny("podcastId", "id", "title", "index")) emptyList() else listOf("podcastId")
            "library.playlist.detail" -> if (s.currentPage == target || hasAny("playlistId", "id", "title", "playlistTitle", "index")) emptyList() else listOf("playlistId")
            "library.playlist.track", "library.playlist.track.more" -> buildList {
                if (s.currentPage != "library.playlist.detail" && !hasAny("playlistId", "id", "playlistTitle")) add("playlistId")
                if (!hasAny("trackId", "entryId", "title", "index")) add("trackId")
            }
            "home.section", "plugin.home.section", "plugin.library.section" ->
                if (hasAny("sectionId", "title", "index")) emptyList() else listOf("sectionId")
            "home.section.item", "plugin.library.section.item", "plugin.library.section.item.more", "search.result.item" ->
                if (hasAny("itemId", "entryId", "title", "index")) emptyList() else listOf("itemId")
            "player.queue.item" -> if (hasAny("entryId", "trackId", "title", "index")) emptyList() else listOf("trackId")
            else -> when {
                target.startsWith("library.playlist.track.more.") -> buildList {
                    if (s.currentPage != "library.playlist.detail" && !hasAny("playlistId", "id", "playlistTitle")) add("playlistId")
                    if (!hasAny("trackId", "entryId", "title", "index")) add("trackId")
                }
                target.startsWith("library.artist.detail.") && s.currentPage != "library.artist.detail" &&
                    !hasAny("artistId", "id", "name", "title", "index") -> listOf("artistId")
                else -> emptyList()
            }
        }
    }
}
