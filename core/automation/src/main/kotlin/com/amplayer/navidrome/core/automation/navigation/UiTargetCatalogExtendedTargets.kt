package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiSourceKind

/**
 * Extended canonical P0/P1/P2 UI targets and coverage entries merged into [UiTargetCatalogSpec].
 */
internal object UiTargetCatalogExtendedTargets {

    private val ACT_CLICK = listOf(UiNavActions.CLICK)
    private val ACT_CLICK_SCROLL = listOf(UiNavActions.CLICK, UiNavActions.SCROLL)
    private val ACT_READ_CLICK = listOf("read", UiNavActions.CLICK)
    private val ACT_SWITCH = listOf("read", UiNavActions.CLICK, "toggle", "enable", "disable")
    private val ACT_OPTION = listOf("read", UiNavActions.CLICK, UiNavActions.SET_OPTION, UiNavActions.SCROLL)
    private val ACT_SLIDER = listOf("read", UiNavActions.SET_SLIDER, "set")
    private val ACT_OVERLAY = listOf("read", UiNavActions.DISMISS)
    private val ACT_ITEM = listOf(UiNavActions.CLICK, UiNavActions.LONG_CLICK, UiNavActions.SCROLL)

    private val ALIGN_PARAMS = listOf(
        UiTargetParamSpec("align", "enum", false, "Viewport alignment mode", UiAlignMode.entries.map { it.wireName }),
        UiTargetParamSpec("offsetDp", "float", false, "Additional vertical offset in dp"),
    )

    private val DISAMBIG_PARAMS = listOf(
        UiTargetParamSpec("entryId", "string", false, "Unique item entry identifier"),
        UiTargetParamSpec("occurrence", "int", false, "1-based occurrence among duplicate items"),
        UiTargetParamSpec("index", "int", false, "0-based fallback list index"),
    )

    private val TRACK_MENU_PARAMS = listOf(
        UiTargetParamSpec("playlistId", "string", false, "Playlist ID"),
        UiTargetParamSpec("trackId", "string", false, "Track ID"),
        UiTargetParamSpec("title", "string", false, "Track title"),
    ) + DISAMBIG_PARAMS

    private val ARTIST_PARAMS = listOf(
        UiTargetParamSpec("artistId", "string", false, "Artist ID"),
        UiTargetParamSpec("name", "string", false, "Artist name"),
        UiTargetParamSpec("index", "int", false, "0-based index"),
    )

    private val DISMISS_PARAMS = listOf(
        UiTargetParamSpec("mode", "enum", false, "Dismiss mode", listOf("scrim", "back", "button")),
    )

    private val DRAG_PARAMS = listOf(
        UiTargetParamSpec("startXFrac", "float", true, "Normalized drag start X in [0.0, 1.0]", min = 0.0, max = 1.0),
        UiTargetParamSpec("startYFrac", "float", true, "Normalized drag start Y in [0.0, 1.0]", min = 0.0, max = 1.0),
        UiTargetParamSpec("endXFrac", "float", true, "Normalized drag end X in [0.0, 1.0]", min = 0.0, max = 1.0),
        UiTargetParamSpec("endYFrac", "float", true, "Normalized drag end Y in [0.0, 1.0]", min = 0.0, max = 1.0),
        UiTargetParamSpec("durationMs", "int", false, "Drag sweep duration in ms [30, 3000]", min = 30.0, max = 3000.0),
        UiTargetParamSpec("holdMs", "int", false, "Optional endpoint hold duration in ms [0, 1500]", min = 0.0, max = 1500.0),
        UiTargetParamSpec("releaseMode", "enum", false, "Release mode ('up'|'cancel' for drag; 'commit'|'cancel' for edge_back)", listOf("up", "cancel", "commit")),
        UiTargetParamSpec("delayBeforeMs", "int", false, "Optional delay before gesture start in ms [0, 5000]", min = 0.0, max = 5000.0),
        UiTargetParamSpec("settle", "bool", false, "Wait for UI settle after gesture completes (default true)"),
    )

    private val EDGE_BACK_EXTRA_PARAMS = listOf(
        UiTargetParamSpec("edge", "enum", false, "Predictive back swipe edge (default 'left')", listOf("left", "right")),
        UiTargetParamSpec("peakProgress", "float", false, "Peak predictive back progress in (0.0, 1.0] (default 0.45)", min = 0.01, max = 1.0),
    )

    private fun t(
        id: String,
        category: String,
        desc: String,
        params: List<UiTargetParamSpec> = emptyList(),
        actions: List<String> = ACT_CLICK,
        via: List<String> = emptyList(),
        type: String = "button",
    ): UiTargetDescriptor = UiTargetDescriptor(
        id = id,
        category = category,
        description = desc,
        params = params,
        supportedActions = actions,
        supportedVia = via,
        type = type,
    )

    private fun cov(route: String, targetId: String, notes: String): UiFeatureCoverageEntry =
        UiFeatureCoverageEntry(route, targetId, discoverable = true, reachable = true, actionable = true, notes = notes)

    val PLAYLIST_TRACK_MENU_ACTION_IDS: Map<String, String> = linkedMapOf(
        "play_next" to "play_next",
        "play_later" to "play_later",
        "add_to_playlist" to "add_to_playlist",
        "cache" to "add_to_library",
        "favorite" to "favorite",
        "goto_album" to "go_to_album",
        "goto_artist" to "go_to_artist",
        "media_info" to "media_info",
        "rating" to "rate_song",
        "share" to "share",
        "remove_from_playlist" to "remove_from_playlist",
    )

    val PLAYER_MENU_ACTION_IDS: Map<String, String> = linkedMapOf(
        "lyrics_controls" to "lyrics_controls",
        "share_lyrics" to "share_lyrics",
        "media_info" to "media_info",
        "goto_album" to "go_to_album",
        "goto_artist" to "go_to_artist",
        "add_to_playlist" to "add_to_playlist",
        "cache" to "add_to_library",
        "favorite" to "favorite",
        "share" to "share",
    )

    val ALL: List<UiTargetDescriptor> = listOf(
        // Bottom bar tabs & mini player
        t("tab.home", "tab", "Bottom navigation Home tab", actions = ACT_READ_CLICK, type = "tab"),
        t("tab.library", "tab", "Bottom navigation Library tab", actions = ACT_READ_CLICK, type = "tab"),
        t("tab.search", "tab", "Bottom navigation Search tab", actions = ACT_READ_CLICK, type = "tab"),
        t("mini_player.root", "player", "Floating mini player container (click expands full-screen player)", actions = ACT_READ_CLICK, type = "custom"),
        t("mini_player.artwork", "player", "Floating mini player track artwork", actions = listOf("read", UiNavActions.CLICK), type = "custom"),
        t("mini_player.play_pause", "player", "Floating mini player play/pause button", actions = ACT_READ_CLICK),
        t("mini_player.next", "player", "Floating mini player next track button", actions = ACT_READ_CLICK),

        // P0 Full-screen player controls
        t("player.play_pause", "player", "Full-screen player play/pause button", actions = ACT_READ_CLICK, via = listOf("player")),
        t("player.previous", "player", "Full-screen player previous track button", actions = ACT_CLICK, via = listOf("player")),
        t("player.next", "player", "Full-screen player next track button", actions = ACT_CLICK, via = listOf("player")),
        t("player.seek_bar", "player", "Full-screen player seek slider (0.0..1.0 or positionMs)",
            params = listOf(
                UiTargetParamSpec("value", "float", false, "Normalized progress in [0.0, 1.0]", min = 0.0, max = 1.0),
                UiTargetParamSpec("positionMs", "int", false, "Target playback position in milliseconds", min = 0.0),
            ),
            actions = ACT_SLIDER, via = listOf("player"), type = "slider"),
        t("player.favorite", "player", "Full-screen player favorite toggle button", actions = ACT_SWITCH, via = listOf("player"), type = "switch"),
        t("player.more", "player", "Full-screen player more menu trigger", actions = ACT_CLICK, via = listOf("player")),
        t("player.signal_path", "player", "Full-screen player audio quality / signal path pill", actions = ACT_READ_CLICK, via = listOf("player")),
        t("player.toolbox", "player", "Full-screen player toolbox (sleep timer / crossfade) button", actions = ACT_CLICK, via = listOf("player")),
        t("player.lyrics_button", "player", "Full-screen player lyrics mode toggle button", actions = ACT_READ_CLICK, via = listOf("player")),
        t("player.queue_button", "player", "Full-screen player Up Next queue mode toggle button", actions = ACT_READ_CLICK, via = listOf("player")),

        // P0 Sub-view compact header (canonical IDs; legacy aliases: player.queue.current / player.lyrics.more)
        t("player.subview.header.current", "player", "Compact Now Playing header track card returning to controls",
            params = ALIGN_PARAMS, actions = listOf("read", UiNavActions.CLICK, UiNavActions.SCROLL), via = listOf("player", "player.queue", "player.lyrics")),
        t("player.subview.header.more", "player", "Compact Now Playing header more menu trigger",
            actions = ACT_READ_CLICK, via = listOf("player", "player.queue", "player.lyrics")),

        // P0 Lyrics & LyricsControlsSheet
        t("player.lyrics.canvas", "player", "Live lyrics viewport (click toggles immersive chrome; scroll browses)",
            actions = ACT_CLICK_SCROLL, via = listOf("player", "player.lyrics"), type = "custom"),
        t("player.lyrics.more", "player", "Legacy alias for player.subview.header.more inside lyrics view", actions = ACT_CLICK, via = listOf("player", "player.lyrics")),
        t("player.lyrics.controls_sheet", "player", "Lyrics controls modal sheet overlay",
            params = DISMISS_PARAMS, actions = ACT_OVERLAY, via = listOf("player", "player.lyrics"), type = "dialog"),
        t("player.lyrics.offset_minus", "player", "Decrease lyrics timing offset (-0.1s)", actions = ACT_CLICK, via = listOf("player.lyrics.controls_sheet")),
        t("player.lyrics.offset_value", "player", "Current lyrics timing offset display (click resets to 0)", actions = ACT_READ_CLICK, via = listOf("player.lyrics.controls_sheet")),
        t("player.lyrics.offset_plus", "player", "Increase lyrics timing offset (+0.1s)", actions = ACT_CLICK, via = listOf("player.lyrics.controls_sheet")),
        t("player.lyrics.blur_toggle", "player", "Toggle inactive lyrics line depth blur", actions = ACT_SWITCH, via = listOf("player.lyrics.controls_sheet"), type = "switch"),
        t("player.lyrics.keep_screen_on_toggle", "player", "Toggle keep screen awake while viewing lyrics", actions = ACT_SWITCH, via = listOf("player.lyrics.controls_sheet"), type = "switch"),
        t("player.lyrics.refetch", "player", "Re-fetch lyrics from providers", actions = ACT_CLICK, via = listOf("player.lyrics.controls_sheet")),
        t("player.lyrics.share_button", "player", "Open lyrics share card sheet from lyrics controls", actions = ACT_CLICK, via = listOf("player.lyrics.controls_sheet")),
        t("player.lyrics.controls_close", "player", "Close lyrics controls sheet", actions = ACT_CLICK, via = listOf("player.lyrics.controls_sheet")),

        // P1 Queue controls
        t("player.queue.shuffle", "player", "Toggle Up Next queue shuffle", actions = ACT_SWITCH, via = listOf("player", "player.queue"), type = "switch"),
        t("player.queue.repeat", "player", "Cycle Up Next queue repeat mode", actions = ACT_READ_CLICK, via = listOf("player", "player.queue")),
        t("player.queue.autoplay", "player", "Toggle Up Next infinite autoplay", actions = ACT_SWITCH, via = listOf("player", "player.queue"), type = "switch"),
        t("player.queue.history", "player", "Toggle Up Next playback history view", actions = ACT_READ_CLICK, via = listOf("player", "player.queue")),

        // P1 Player & lyrics context menu items
        t("player.menu.lyrics_controls", "player", "Player/lyrics menu item: Lyrics Settings", actions = ACT_READ_CLICK),
        t("player.menu.share_lyrics", "player", "Player/lyrics menu item: Share Lyrics", actions = ACT_READ_CLICK),
        t("player.menu.media_info", "player", "Player/lyrics menu item: Media Info", actions = ACT_READ_CLICK),
        t("player.menu.goto_album", "player", "Player/lyrics menu item: Go to Album", actions = ACT_READ_CLICK),
        t("player.menu.goto_artist", "player", "Player/lyrics menu item: Go to Artist", actions = ACT_READ_CLICK),
        t("player.menu.add_to_playlist", "player", "Player/lyrics menu item: Add to Playlist", actions = ACT_READ_CLICK),
        t("player.menu.cache", "player", "Player/lyrics menu item: Cache / Download", actions = ACT_READ_CLICK),
        t("player.menu.favorite", "player", "Player/lyrics menu item: Favorite / Unfavorite", actions = ACT_READ_CLICK),
        t("player.menu.share", "player", "Player/lyrics menu item: Share", actions = ACT_READ_CLICK),

        // P1 Playlist track context menu items
        t("library.playlist.track.more.play_next", "library", "Track menu: Play Next", params = TRACK_MENU_PARAMS, actions = ACT_READ_CLICK),
        t("library.playlist.track.more.play_later", "library", "Track menu: Play Last", params = TRACK_MENU_PARAMS, actions = ACT_READ_CLICK),
        t("library.playlist.track.more.add_to_playlist", "library", "Track menu: Add to Playlist", params = TRACK_MENU_PARAMS, actions = ACT_READ_CLICK),
        t("library.playlist.track.more.favorite", "library", "Track menu: Favorite", params = TRACK_MENU_PARAMS, actions = ACT_READ_CLICK),
        t("library.playlist.track.more.goto_album", "library", "Track menu: Go to Album", params = TRACK_MENU_PARAMS, actions = ACT_READ_CLICK),
        t("library.playlist.track.more.goto_artist", "library", "Track menu: Go to Artist", params = TRACK_MENU_PARAMS, actions = ACT_READ_CLICK),
        t("library.playlist.track.more.media_info", "library", "Track menu: Media Info", params = TRACK_MENU_PARAMS, actions = ACT_READ_CLICK),
        t("library.playlist.track.more.rating", "library", "Track menu: Rate Song", params = TRACK_MENU_PARAMS, actions = ACT_READ_CLICK),
        t("library.playlist.track.more.share", "library", "Track menu: Share", params = TRACK_MENU_PARAMS, actions = ACT_READ_CLICK),
        t("library.playlist.track.more.remove_from_playlist", "library", "Track menu: Remove from Playlist", params = TRACK_MENU_PARAMS, actions = ACT_READ_CLICK),

        // P1 Licenses & MochiDialog
        t("settings.about.licenses", "settings", "Open Source Licenses entry row in About settings", actions = ACT_CLICK_SCROLL, via = listOf("settings", "settings.about")),
        t("settings.licenses", "settings", "Open Source Licenses modal screen", actions = ACT_CLICK_SCROLL, via = listOf("settings", "settings.about"), type = "dialog"),
        t("settings.licenses.item", "settings", "Library entry row inside Open Source Licenses",
            params = listOf(UiTargetParamSpec("itemId", "string", false, "Library uniqueId"), UiTargetParamSpec("title", "string", false, "Library name")) + DISAMBIG_PARAMS + ALIGN_PARAMS,
            actions = ACT_ITEM, via = listOf("settings.licenses")),
        t("settings.licenses.dialog", "settings", "Open Source License text detail MochiDialog",
            params = DISMISS_PARAMS, actions = ACT_OVERLAY, via = listOf("settings.licenses"), type = "dialog"),
        t("settings.licenses.dialog.close", "settings", "Close button on Open Source License detail dialog", actions = ACT_CLICK, via = listOf("settings.licenses.dialog")),

        // P1 Artist section header
        t("library.artist.detail.section_header", "library", "Clickable section header on artist detail page opening SectionAll",
            params = ARTIST_PARAMS + listOf(UiTargetParamSpec("sectionId", "string", false, "Section identifier"), UiTargetParamSpec("title", "string", false, "Section title")) + ALIGN_PARAMS,
            actions = ACT_CLICK_SCROLL, via = listOf("library.artist.detail"), type = "section"),

        // P2 Signal path & Toolbox panels
        t("player.signal_path.sheet", "player", "Audio quality and signal path sheet overlay",
            params = DISMISS_PARAMS, actions = ACT_OVERLAY, via = listOf("player"), type = "dialog"),
        t("player.signal_path.quality_cap", "player", "Streaming quality cap selector inside signal path sheet",
            params = listOf(UiTargetParamSpec("option", "string", false, "Quality tier key")),
            actions = ACT_OPTION, via = listOf("player.signal_path.sheet")),
        t("player.signal_path.badge_mode", "player", "Quality badge display mode selector inside signal path sheet",
            params = listOf(UiTargetParamSpec("option", "string", false, "Badge mode key")),
            actions = ACT_OPTION, via = listOf("player.signal_path.sheet")),
        t("player.signal_path.dsd_fallback_reason", "player", "DSD conversion or fallback reason banner inside signal path sheet",
            actions = listOf("read"), via = listOf("player.signal_path.sheet"), type = "custom"),
        t("player.signal_path.done", "player", "Done button closing signal path sheet", actions = ACT_CLICK, via = listOf("player.signal_path.sheet")),
        t("player.toolbox.sheet", "player", "Now Playing toolbox sheet overlay",
            params = DISMISS_PARAMS, actions = ACT_OVERLAY, via = listOf("player"), type = "dialog"),
        t("player.toolbox.sleep_timer.off", "player", "Disable sleep timer in toolbox", actions = ACT_CLICK, via = listOf("player.toolbox.sheet")),
        t("player.toolbox.sleep_timer.preset", "player", "Sleep timer duration preset chip in toolbox",
            params = listOf(UiTargetParamSpec("minutes", "int", false, "Preset duration in minutes"), UiTargetParamSpec("entryId", "string", false, "Preset minutes key")),
            actions = ACT_CLICK, via = listOf("player.toolbox.sheet")),
        t("player.toolbox.sleep_timer.end_of_track", "player", "Sleep timer stop-at-end-of-track option in toolbox", actions = ACT_CLICK, via = listOf("player.toolbox.sheet")),
        t("player.toolbox.crossfade.toggle", "player", "Crossfade enable toggle in toolbox", actions = ACT_SWITCH, via = listOf("player.toolbox.sheet"), type = "switch"),
        t("player.toolbox.crossfade.slider", "player", "Crossfade duration slider in toolbox",
            params = listOf(UiTargetParamSpec("value", "float", false, "Crossfade seconds", min = 1.0, max = 12.0)),
            actions = ACT_SLIDER, via = listOf("player.toolbox.sheet"), type = "slider"),
        t("player.toolbox.done", "player", "Done button closing toolbox sheet", actions = ACT_CLICK, via = listOf("player.toolbox.sheet")),

        // P2 Settings & Library controls
        t("settings.appearance.theme_mode", "settings", "Theme mode selector (system/light/dark/oled_black)",
            params = listOf(UiTargetParamSpec("option", "enum", false, "Theme mode", listOf("system", "light", "dark", "oled_black"))),
            actions = ACT_OPTION, via = listOf("settings", "settings.appearance")),
        t("settings.system.export_plugin_logs", "settings", "Export plugin diagnostic logs action in System settings",
            actions = ACT_CLICK_SCROLL, via = listOf("settings", "settings.system")),
        t("settings.system.background_keepalive", "settings", "Background keep-alive / battery optimization entry in System settings",
            actions = ACT_CLICK_SCROLL, via = listOf("settings", "settings.system"), type = "button"),
        t("library.downloads.offline_mode", "library", "Offline mode toggle on Downloads screen",
            actions = ACT_SWITCH, via = listOf("library.downloads"), type = "switch"),
        t("library.downloads.wifi_only", "library", "Wi-Fi only download toggle on Downloads screen",
            actions = ACT_SWITCH, via = listOf("library.downloads"), type = "switch"),
        t("library.downloads.clear_cache", "library", "Clear playback cache action on Downloads screen",
            actions = ACT_CLICK_SCROLL, via = listOf("library.downloads")),
        t("library.starred.tab", "library", "Segmented tab on Starred favorites page (songs/albums/artists)",
            params = listOf(UiTargetParamSpec("tabId", "enum", false, "Starred tab", listOf("songs", "albums", "artists")), UiTargetParamSpec("option", "string", false, "Tab option")),
            actions = ACT_OPTION, via = listOf("library.starred"), type = "tab"),
        t("library.edit", "library", "Edit library categories button", actions = ACT_CLICK, via = listOf("library")),
        t("library.row.playlists", "library", "Library root Playlists category row", actions = ACT_CLICK_SCROLL, via = listOf("library")),
        t("library.row.albums", "library", "Library root Albums category row", actions = ACT_CLICK_SCROLL, via = listOf("library")),
        t("library.row.artists", "library", "Library root Artists category row", actions = ACT_CLICK_SCROLL, via = listOf("library")),
        t("library.row.songs", "library", "Library root Songs category row", actions = ACT_CLICK_SCROLL, via = listOf("library")),
        t("library.row.genres", "library", "Library root Genres category row", actions = ACT_CLICK_SCROLL, via = listOf("library")),
        t("library.row.starred", "library", "Library root Starred category row", actions = ACT_CLICK_SCROLL, via = listOf("library")),
        t("library.row.downloads", "library", "Library root Downloads category row (real Mochi transition anchor)", actions = ACT_CLICK_SCROLL, via = listOf("library")),
        t("library.row.folders", "library", "Library root Music Folders category row", actions = ACT_CLICK_SCROLL, via = listOf("library")),
        t("library.row.podcasts", "library", "Library root Podcasts category row", actions = ACT_CLICK_SCROLL, via = listOf("library")),

        // Full-screen player collapse, lyrics toggles, and share lyrics overlay
        t("player.collapse", "player", "Full-screen player semantic collapse handle",
            actions = listOf("read", UiNavActions.CLICK, UiNavActions.DISMISS), via = listOf("player")),
        t("player.lyrics.toggle_translation", "player", "Toggle bilingual lyrics translation display",
            actions = ACT_SWITCH, via = listOf("player", "player.lyrics"), type = "switch"),
        t("player.lyrics.toggle_romanization", "player", "Toggle lyrics romanization/pronunciation display",
            actions = ACT_SWITCH, via = listOf("player", "player.lyrics"), type = "switch"),
        t("player.lyrics.share.sheet", "player", "Share lyrics modal sheet container",
            params = DISMISS_PARAMS, actions = ACT_OVERLAY, via = listOf("player", "player.lyrics", "player.lyrics.share"), type = "dialog"),
        t("player.lyrics.share.close", "player", "Close share lyrics sheet button",
            actions = ACT_READ_CLICK, via = listOf("player.lyrics.share")),
        t("player.lyrics.share.selector", "player", "Share lyrics scrollable line selector list",
            actions = listOf("read", UiNavActions.SCROLL), via = listOf("player.lyrics.share"), type = "list"),
        t("player.lyrics.share.line", "player", "Selectable lyric line row inside share lyrics sheet",
            params = DISAMBIG_PARAMS + ALIGN_PARAMS, actions = ACT_CLICK_SCROLL, via = listOf("player.lyrics.share")),
        t("player.lyrics.share.theme", "player", "Share lyrics card theme chip",
            params = listOf(UiTargetParamSpec("option", "string", false, "Theme key (fluid_dark/fluid_light/obsidian)")) + DISAMBIG_PARAMS,
            actions = ACT_READ_CLICK, via = listOf("player.lyrics.share")),
        t("player.lyrics.share.toggle_translation", "player", "Include translation toggle chip inside share lyrics sheet",
            actions = ACT_SWITCH, via = listOf("player.lyrics.share"), type = "switch"),
        t("player.lyrics.share.save_gallery", "player", "Save rendered lyrics poster card to gallery",
            actions = ACT_READ_CLICK, via = listOf("player.lyrics.share")),
        t("player.lyrics.share.system_send", "player", "Send rendered lyrics poster card via system share sheet",
            actions = ACT_READ_CLICK, via = listOf("player.lyrics.share")),
        t("player.lyrics.share.status", "player", "Share lyrics export status feedback message",
            actions = listOf("read"), via = listOf("player.lyrics.share"), type = "custom"),

        // Browse, Album/Playlist Detail, Home Hero & Quick Switcher targets
        t("home.hero.card", "home", "Hero pick card inside Home Top Picks carousel",
            params = listOf(
                UiTargetParamSpec("itemId", "string", false, "Album, playlist, or media ID"),
                UiTargetParamSpec("title", "string", false, "Card title"),
            ) + DISAMBIG_PARAMS,
            actions = ACT_ITEM, via = listOf("home"), type = "album_card"),
        t("library.album.detail.back", "library", "Back navigation button on album detail page",
            actions = ACT_CLICK, via = listOf("library.album.detail")),
        t("library.album.detail.share", "library", "Share button on album detail top bar",
            actions = ACT_CLICK, via = listOf("library.album.detail")),
        t("library.album.detail.more", "library", "More options menu trigger on album detail top bar",
            actions = ACT_CLICK, via = listOf("library.album.detail")),
        t("library.album.detail.play", "library", "Primary Play button on album detail page",
            actions = ACT_READ_CLICK, via = listOf("library.album.detail")),
        t("library.album.detail.shuffle", "library", "Shuffle Play button on album detail page",
            actions = ACT_READ_CLICK, via = listOf("library.album.detail")),
        t("library.album.detail.artist", "library", "Artist navigation link on album detail hero",
            actions = ACT_READ_CLICK, via = listOf("library.album.detail")),
        t("library.album.detail.track", "library", "Track row inside album detail page",
            params = listOf(
                UiTargetParamSpec("songId", "string", false, "Track song ID"),
                UiTargetParamSpec("trackId", "string", false, "Track ID alias"),
                UiTargetParamSpec("title", "string", false, "Track title"),
            ) + DISAMBIG_PARAMS + ALIGN_PARAMS,
            actions = ACT_ITEM, via = listOf("library.album.detail"), type = "listitem"),
        t("library.album.detail.track_more", "library", "Track overflow menu trigger inside album detail page",
            params = listOf(
                UiTargetParamSpec("songId", "string", false, "Track song ID"),
                UiTargetParamSpec("trackId", "string", false, "Track ID alias"),
                UiTargetParamSpec("title", "string", false, "Track title"),
            ) + DISAMBIG_PARAMS + ALIGN_PARAMS,
            actions = ACT_CLICK_SCROLL, via = listOf("library.album.detail")),
        t("library.playlist.detail.play", "library", "Primary Play button on playlist detail page",
            actions = ACT_READ_CLICK, via = listOf("library.playlist.detail")),
        t("library.playlist.detail.shuffle", "library", "Shuffle Play button on playlist detail page",
            actions = ACT_READ_CLICK, via = listOf("library.playlist.detail")),
        t("servers.quick_switcher.item", "servers", "Selectable audio source item inside quick source switcher",
            params = listOf(
                UiTargetParamSpec("entryId", "string", false, "Source ServerId or action key"),
                UiTargetParamSpec("serverId", "string", false, "Source ServerId alias"),
                UiTargetParamSpec("title", "string", false, "Displayed source title"),
            ),
            actions = ACT_READ_CLICK, via = listOf("servers.quick_switcher.panel")),

        // Global viewport touch gesture & predictive edge-back surface
        t("ui.viewport", "navigation", "Global active window viewport for normalized continuous touch drag and predictive edge-back gestures",
            params = DRAG_PARAMS + EDGE_BACK_EXTRA_PARAMS, actions = listOf("read", UiNavActions.DRAG, UiNavActions.EDGE_BACK), type = "custom"),
    )

    val COVERAGE: List<UiFeatureCoverageEntry> = listOf(
        cov("modal.licenses", "settings.licenses", "Open Source Licenses full-screen modal with occlusion and pagination"),
        cov("settings.about.licenses", "settings.about.licenses", "Open Source Licenses entry in About settings"),
        cov("nowplaying.mini", "mini_player.root", "Mini player bar across root tabs"),
        cov("nowplaying.seek", "player.seek_bar", "Full-screen player seek slider"),
        cov("nowplaying.lyrics.controls", "player.lyrics.controls_sheet", "Lyrics controls modal sheet"),
        cov("nowplaying.signal_path", "player.signal_path.sheet", "Audio signal path & quality sheet"),
        cov("nowplaying.toolbox", "player.toolbox.sheet", "Now Playing sleep timer & crossfade toolbox sheet"),
        cov("nowplaying.collapse", "player.collapse", "Full-screen player semantic collapse handle"),
        cov("nowplaying.lyrics.toggle_translation", "player.lyrics.toggle_translation", "Lyrics floating/bottom translation toggle"),
        cov("nowplaying.lyrics.toggle_romanization", "player.lyrics.toggle_romanization", "Lyrics floating/bottom romanization toggle"),
        cov("nowplaying.lyrics.share.sheet", "player.lyrics.share.sheet", "Lyrics share card modal overlay and controls"),
        cov("nowplaying.subview.header.current", "player.subview.header.current", "Compact sub-view header track card returning to controls"),
        cov("nowplaying.subview.header.more", "player.subview.header.more", "Compact sub-view header more menu trigger"),
        cov("shell.viewport", "ui.viewport", "Global active viewport for continuous touch drag gestures"),
    )

    fun resolveUnreachableReason(
        descriptor: UiTargetDescriptor,
        snapshot: UiHostSnapshot,
        blockerCode: String,
    ): String {
        snapshot.unavailableTargetReasons[descriptor.id]?.let { return it }
        return when {
            blockerCode == UiNavErrorCodes.REQUIRES_LOGIN -> "requires_authenticated_source"
            descriptor.id.startsWith("player") && descriptor.id in snapshot.unavailableTargets -> "no_active_playback_queue"
            descriptor.id.startsWith("plugin.") && snapshot.activeSourceKind != UiSourceKind.PLUGIN -> "requires_plugin_source"
            descriptor.id == "library.local_folder" || descriptor.id == "settings.local_scanner" -> "requires_local_folder_source"
            descriptor.id == "library.folders" -> "source_lacks_music_folders"
            descriptor.id == "library.podcasts" || descriptor.id == "library.podcast.detail" -> "source_lacks_podcasts"
            descriptor.id == "servers.shares" || descriptor.id == "servers.shares.sheet" -> "source_lacks_share_management"
            else -> blockerCode
        }
    }
}
