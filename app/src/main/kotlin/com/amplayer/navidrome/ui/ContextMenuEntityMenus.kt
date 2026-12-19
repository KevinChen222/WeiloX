package com.amplayer.navidrome.ui

import android.content.Context
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHeader
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.jelly.JellyOverlayTransition
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuVerticalPreference
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.ui.common.PluginAndPodcastIcons
import com.amplayer.navidrome.ui.common.formatPodcastCompactMeta
import com.amplayer.navidrome.ui.common.fromPodcast
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

internal fun buildPlaylistContextMenuActions(
    playlist: Playlist,
    includePlayNext: Boolean = false,
    includePlayLater: Boolean = false,
    canToggleSubscribe: Boolean = false,
    isSubscribed: Boolean = false,
    subscribeLabel: String? = null,
    unsubscribeLabel: String? = null,
    accentColor: Color? = null,
    canCustomizeCover: Boolean = false,
    hasCustomCover: Boolean = false,
    customCoverLabel: String? = null,
    resetCoverLabel: String? = null,
    customCoverIcon: ImageVector? = null,
    resetCoverIcon: ImageVector? = null,
    canUnsubscribe: Boolean = false,
    canRename: Boolean = false,
    renameLabel: String? = null,
    renameIcon: ImageVector? = null,
    canDelete: Boolean = false,
    deleteLabel: String? = null,
    deleteIcon: ImageVector? = null,
    includeShare: Boolean = false,
    context: Context? = null,
): ImmutableList<AmContextMenuAction> {
    val ctx = resolveMenuContext(context)
    return buildList {
        add(
            AmContextMenuAction(
                id = "play_playlist",
                label = ctx.menuStr(R.string.bm_play_now, "Play Now"),
                icon = AmIcons.Play,
                groupId = 0,
            ),
        )
        add(
            AmContextMenuAction(
                id = "shuffle_playlist",
                label = ctx.menuStr(R.string.bm_shuffle, "Shuffle"),
                icon = AmIcons.Shuffle,
                groupId = 0,
            ),
        )
        if (includePlayNext) {
            add(
                AmContextMenuAction(
                    id = "play_playlist_next",
                    label = ctx.menuStr(R.string.bm_menu_play_next_queue, "Play Next"),
                    icon = AmIcons.PlayNextQueue,
                    groupId = 0,
                ),
            )
        }
        if (includePlayLater) {
            add(
                AmContextMenuAction(
                    id = "play_playlist_later",
                    label = ctx.menuStr(R.string.bm_menu_add_to_queue, "Add to Queue"),
                    icon = AmIcons.PlayLaterQueue,
                    groupId = 0,
                ),
            )
        }
        if (canToggleSubscribe) {
            val resolvedSubscribe = subscribeLabel?.takeIf { it.isNotBlank() }
                ?: ctx.menuStr(R.string.bm_menu_subscribe_playlist, "Save Playlist")
            val resolvedUnsubscribe = unsubscribeLabel?.takeIf { it.isNotBlank() }
                ?: ctx.menuStr(R.string.bm_menu_unsubscribe_playlist, "Remove Saved Playlist")
            add(
                AmContextMenuAction(
                    id = "toggle_subscribe_playlist",
                    label = if (isSubscribed) resolvedUnsubscribe else resolvedSubscribe,
                    icon = if (isSubscribed) AmIcons.StarFilled else AmIcons.StarOutline,
                    isActive = isSubscribed,
                    activeTint = accentColor,
                    groupId = 1,
                    testTag = "playlist_context_toggle_subscribe",
                ),
            )
        }
        add(
            AmContextMenuAction(
                id = "open_playlist",
                label = ctx.menuStr(R.string.bm_menu_view_playlist_detail, "View Playlist Details"),
                subtitle = if (playlist.songCount > 0) {
                    ctx.menuStr(R.string.bm_tracks_count, "${playlist.songCount} Tracks", playlist.songCount)
                } else {
                    null
                },
                icon = AmIcons.AlbumNote,
                showChevron = true,
                groupId = 1,
            ),
        )
        if (includeShare) {
            add(
                AmContextMenuAction(
                    id = "share_playlist",
                    label = ctx.menuStr(R.string.bm_share, "Share"),
                    icon = AmIcons.Share,
                    groupId = 1,
                    testTag = "playlist_context_share",
                ),
            )
        }
        if (canRename && !renameLabel.isNullOrBlank()) {
            add(
                AmContextMenuAction(
                    id = "rename_playlist",
                    label = renameLabel,
                    icon = renameIcon,
                    groupId = 2,
                    testTag = "playlist_context_rename",
                ),
            )
        }
        if (canCustomizeCover && !customCoverLabel.isNullOrBlank()) {
            add(
                AmContextMenuAction(
                    id = "custom_playlist_cover",
                    label = customCoverLabel,
                    icon = customCoverIcon,
                    groupId = 2,
                    testTag = "playlist_context_custom_cover",
                ),
            )
        }
        if (hasCustomCover && !resetCoverLabel.isNullOrBlank()) {
            add(
                AmContextMenuAction(
                    id = "reset_playlist_cover",
                    label = resetCoverLabel,
                    icon = resetCoverIcon,
                    isDestructive = true,
                    groupId = 2,
                    testTag = "playlist_context_reset_cover",
                ),
            )
        }
        if (!canToggleSubscribe && canUnsubscribe && !unsubscribeLabel.isNullOrBlank()) {
            add(
                AmContextMenuAction(
                    id = "unsubscribe_playlist",
                    label = unsubscribeLabel,
                    icon = AmIcons.StarFilled,
                    isDestructive = true,
                    groupId = 3,
                    testTag = "playlist_context_unsubscribe",
                ),
            )
        }
        if (canDelete && !deleteLabel.isNullOrBlank()) {
            add(
                AmContextMenuAction(
                    id = "delete_playlist",
                    label = deleteLabel,
                    icon = deleteIcon,
                    isDestructive = true,
                    groupId = 3,
                    testTag = "playlist_context_delete",
                ),
            )
        }
    }.toImmutableList()
}

internal fun AmContextMenuState.showPlaylistMenu(
    playlist: Playlist,
    anchorYFraction: Float = 0.45f,
    anchorBoundsInRoot: Rect? = null,
    anchorId: String? = null,
    isDarkSurface: Boolean? = null,
    ambientPalette: ArtworkPalette? = null,
    backdrop: LiquidBackdrop? = null,
    transition: JellyOverlayTransition? = null,
    accentColor: Color? = null,
    previewCard: AmContextMenuAlbumPreview? = null,
    onPlayNow: (Playlist) -> Unit,
    onShuffle: (Playlist) -> Unit,
    onPlayNext: ((Playlist) -> Unit)? = null,
    onPlayLater: ((Playlist) -> Unit)? = null,
    onOpenDetail: (Playlist) -> Unit,
    onShare: ((Playlist) -> Unit)? = null,
    canToggleSubscribe: Boolean = false,
    isSubscribed: Boolean = false,
    subscribeLabel: String? = null,
    onToggleSubscribe: ((Playlist) -> Unit)? = null,
    canCustomizeCover: Boolean = false,
    hasCustomCover: Boolean = false,
    customCoverLabel: String? = null,
    resetCoverLabel: String? = null,
    customCoverIcon: ImageVector? = null,
    resetCoverIcon: ImageVector? = null,
    onCustomizeCover: ((Playlist) -> Unit)? = null,
    onResetCover: ((Playlist) -> Unit)? = null,
    canUnsubscribe: Boolean = false,
    unsubscribeLabel: String? = null,
    onUnsubscribe: ((Playlist) -> Unit)? = null,
    canRename: Boolean = false,
    renameLabel: String? = null,
    renameIcon: ImageVector? = null,
    onRename: ((Playlist) -> Unit)? = null,
    canDelete: Boolean = false,
    deleteLabel: String? = null,
    deleteIcon: ImageVector? = null,
    onDelete: ((Playlist) -> Unit)? = null,
    context: Context? = null,
) {
    val ctx = resolveMenuContext(context)
    val actions = buildPlaylistContextMenuActions(
        playlist = playlist,
        includePlayNext = onPlayNext != null,
        includePlayLater = onPlayLater != null,
        canToggleSubscribe = canToggleSubscribe && onToggleSubscribe != null,
        isSubscribed = isSubscribed,
        subscribeLabel = subscribeLabel,
        unsubscribeLabel = unsubscribeLabel,
        accentColor = accentColor,
        canCustomizeCover = canCustomizeCover && onCustomizeCover != null,
        hasCustomCover = hasCustomCover && onResetCover != null,
        customCoverLabel = customCoverLabel,
        resetCoverLabel = resetCoverLabel,
        customCoverIcon = customCoverIcon,
        resetCoverIcon = resetCoverIcon,
        canUnsubscribe = canUnsubscribe && onUnsubscribe != null,
        canRename = canRename && onRename != null,
        renameLabel = renameLabel,
        renameIcon = renameIcon,
        canDelete = canDelete && onDelete != null,
        deleteLabel = deleteLabel,
        deleteIcon = deleteIcon,
        includeShare = onShare != null,
        context = ctx,
    )

    show(
        header = if (previewCard != null) {
            null
        } else {
            AmContextMenuHeader(
                title = playlist.name,
                subtitle = if (playlist.songCount > 0) {
                    ctx.menuStr(R.string.bm_tracks_count, "${playlist.songCount} Tracks", playlist.songCount)
                } else {
                    ""
                },
                coverRequest = playlist.coverArtId?.let {
                    SubsonicCoverRequest(playlist.serverId, it, CoverArtTier.THUMBNAIL_240)
                },
            )
        },
        actions = actions,
        anchorYFraction = anchorYFraction,
        anchorBoundsInRoot = anchorBoundsInRoot,
        anchorId = anchorId,
        isDarkSurface = isDarkSurface,
        ambientPalette = ambientPalette,
        backdrop = backdrop,
        transition = transition,
        albumPreview = previewCard,
        onAction = { action ->
            when (action.id) {
                "play_playlist" -> onPlayNow(playlist)
                "shuffle_playlist" -> onShuffle(playlist)
                "play_playlist_next" -> onPlayNext?.invoke(playlist)
                "play_playlist_later" -> onPlayLater?.invoke(playlist)
                "toggle_subscribe_playlist" -> onToggleSubscribe?.invoke(playlist)
                "open_playlist" -> onOpenDetail(playlist)
                "share_playlist" -> onShare?.invoke(playlist)
                "custom_playlist_cover" -> onCustomizeCover?.invoke(playlist)
                "reset_playlist_cover" -> onResetCover?.invoke(playlist)
                "rename_playlist" -> onRename?.invoke(playlist)
                "unsubscribe_playlist" -> onUnsubscribe?.invoke(playlist)
                "delete_playlist" -> onDelete?.invoke(playlist)
            }
        },
    )
}

internal const val PODCAST_CONTEXT_ACTION_PLAY_LATEST = "podcast_play_latest"
internal const val PODCAST_CONTEXT_ACTION_TOGGLE_SUBSCRIBE = "podcast_toggle_subscribe"
internal const val PODCAST_CONTEXT_ACTION_OPEN_DETAIL = "podcast_open_detail"

internal fun buildPodcastContextMenuActions(
    podcast: Podcast,
    canToggleSubscribe: Boolean = false,
    isSubscribed: Boolean = false,
    accentColor: Color? = null,
    playLatestLabel: String? = null,
    subscribeLabel: String? = null,
    unsubscribeLabel: String? = null,
    openDetailLabel: String? = null,
    context: Context? = null,
): ImmutableList<AmContextMenuAction> {
    val ctx = resolveMenuContext(context)
    val resolvedPlayLatest = playLatestLabel?.takeIf { it.isNotBlank() }
        ?: ctx.menuStr(R.string.bm_menu_play_latest, "Play Latest")
    val resolvedSubscribe = subscribeLabel?.takeIf { it.isNotBlank() }
        ?: ctx.menuStr(R.string.bm_menu_subscribe_podcast, "Subscribe")
    val resolvedUnsubscribe = unsubscribeLabel?.takeIf { it.isNotBlank() }
        ?: ctx.menuStr(R.string.bm_menu_unsubscribe_podcast, "Unsubscribe")
    val resolvedOpenDetail = openDetailLabel?.takeIf { it.isNotBlank() }
        ?: ctx.menuStr(R.string.bm_menu_go_to_podcast, "Go to Podcast")
    return buildList {
        add(
            AmContextMenuAction(
                id = PODCAST_CONTEXT_ACTION_PLAY_LATEST,
                label = resolvedPlayLatest,
                icon = AmIcons.Play,
                groupId = 0,
                testTag = "podcast_context_play_latest",
            ),
        )
        if (canToggleSubscribe) {
            add(
                AmContextMenuAction(
                    id = PODCAST_CONTEXT_ACTION_TOGGLE_SUBSCRIBE,
                    label = if (isSubscribed) resolvedUnsubscribe else resolvedSubscribe,
                    icon = if (isSubscribed) AmIcons.StarFilled else AmIcons.StarOutline,
                    isActive = isSubscribed,
                    activeTint = accentColor,
                    groupId = 1,
                    testTag = "podcast_context_toggle_subscribe",
                ),
            )
        }
        add(
            AmContextMenuAction(
                id = PODCAST_CONTEXT_ACTION_OPEN_DETAIL,
                label = resolvedOpenDetail,
                subtitle = if (podcast.episodeCount > 0) {
                    ctx.menuStr(R.string.bm_menu_podcast_episodes_count, "${podcast.episodeCount} Episodes", podcast.episodeCount)
                } else {
                    null
                },
                icon = PluginAndPodcastIcons.PodcastRadioVector,
                showChevron = true,
                groupId = 1,
                testTag = "podcast_context_open_detail",
            ),
        )
    }.toImmutableList()
}

internal fun AmContextMenuState.showPodcastMenu(
    podcast: Podcast,
    anchorYFraction: Float = 0.45f,
    anchorBoundsInRoot: Rect? = null,
    anchorId: String? = null,
    isDarkSurface: Boolean? = null,
    ambientPalette: ArtworkPalette? = null,
    backdrop: LiquidBackdrop? = null,
    transition: JellyOverlayTransition? = null,
    accentColor: Color? = null,
    previewCard: AmContextMenuAlbumPreview? = null,
    onPlayLatest: (Podcast) -> Unit,
    onOpenDetail: (Podcast) -> Unit,
    canToggleSubscribe: Boolean = false,
    isSubscribed: Boolean = false,
    onToggleSubscribe: ((Podcast) -> Unit)? = null,
    context: Context? = null,
) {
    val ctx = resolveMenuContext(context)
    val actions = buildPodcastContextMenuActions(
        podcast = podcast,
        canToggleSubscribe = canToggleSubscribe && onToggleSubscribe != null,
        isSubscribed = isSubscribed,
        accentColor = accentColor,
        context = ctx,
    )
    show(
        header = if (previewCard != null) {
            null
        } else {
            AmContextMenuHeader(
                title = podcast.title,
                subtitle = formatPodcastCompactMeta(podcast, context = ctx),
                coverRequest = SubsonicCoverRequest.fromPodcast(podcast, CoverArtTier.THUMBNAIL_240),
            )
        },
        actions = actions,
        anchorYFraction = anchorYFraction,
        anchorBoundsInRoot = anchorBoundsInRoot,
        anchorId = anchorId,
        isDarkSurface = isDarkSurface,
        ambientPalette = ambientPalette,
        backdrop = backdrop,
        transition = transition,
        albumPreview = previewCard,
        onAction = { action ->
            when (action.id) {
                PODCAST_CONTEXT_ACTION_PLAY_LATEST -> onPlayLatest(podcast)
                PODCAST_CONTEXT_ACTION_TOGGLE_SUBSCRIBE -> onToggleSubscribe?.invoke(podcast)
                PODCAST_CONTEXT_ACTION_OPEN_DETAIL -> onOpenDetail(podcast)
            }
        },
    )
}

internal const val FAVORITE_ARTIST_ACTION_OPEN = "favorite_artist_open"
internal const val FAVORITE_ARTIST_ACTION_TOGGLE_STAR = "favorite_artist_toggle_star"

internal fun buildFavoriteArtistMenuActions(
    isStarred: Boolean,
    activeTint: Color,
    openLabel: String? = null,
    unstarLabel: String? = null,
    starLabel: String? = null,
    context: Context? = null,
): ImmutableList<AmContextMenuAction> {
    val ctx = resolveMenuContext(context)
    val resolvedOpen = openLabel?.takeIf { it.isNotBlank() }
        ?: ctx.menuStr(R.string.bm_menu_go_to_artist, "Go to Artist")
    val resolvedUnstar = unstarLabel?.takeIf { it.isNotBlank() }
        ?: ctx.menuStr(R.string.bm_unfavorite, "Remove from Favorites")
    val resolvedStar = starLabel?.takeIf { it.isNotBlank() }
        ?: ctx.menuStr(R.string.bm_favorite, "Favorite")
    return listOf(
        AmContextMenuAction(
            id = FAVORITE_ARTIST_ACTION_OPEN,
            label = resolvedOpen,
            icon = AmIcons.ArtistMic,
            groupId = 0,
        ),
        AmContextMenuAction(
            id = FAVORITE_ARTIST_ACTION_TOGGLE_STAR,
            label = if (isStarred) resolvedUnstar else resolvedStar,
            icon = if (isStarred) AmIcons.StarFilled else AmIcons.StarOutline,
            isActive = isStarred,
            activeTint = activeTint,
            groupId = 0,
        ),
    ).toImmutableList()
}

internal fun AmContextMenuState.showFavoriteArtistMenu(
    artist: Artist,
    activeTint: Color,
    anchorYFraction: Float = 0.45f,
    anchorBoundsInRoot: Rect? = null,
    isDarkSurface: Boolean? = null,
    backdrop: LiquidBackdrop? = null,
    openLabel: String? = null,
    unstarLabel: String? = null,
    starLabel: String? = null,
    onOpenArtist: (Artist) -> Unit,
    onToggleFavorite: (Artist) -> Unit,
    context: Context? = null,
) {
    val ctx = resolveMenuContext(context)
    val actions = buildFavoriteArtistMenuActions(
        isStarred = artist.isStarred,
        activeTint = activeTint,
        openLabel = openLabel,
        unstarLabel = unstarLabel,
        starLabel = starLabel,
        context = ctx,
    )
    show(
        header = null,
        actions = actions,
        anchorYFraction = anchorYFraction,
        anchorBoundsInRoot = anchorBoundsInRoot,
        isDarkSurface = isDarkSurface,
        backdrop = backdrop,
        onAction = { action ->
            when (action.id) {
                FAVORITE_ARTIST_ACTION_OPEN -> onOpenArtist(artist)
                FAVORITE_ARTIST_ACTION_TOGGLE_STAR -> onToggleFavorite(artist)
            }
        },
    )
}

internal const val MINI_PLAYER_QUICK_ACTION_FAVORITE = "mini_quick_favorite"
internal const val MINI_PLAYER_QUICK_ACTION_SHARE = "mini_quick_share"
internal const val MINI_PLAYER_QUICK_ACTION_STATUS_BAR_LYRICS = "mini_quick_status_bar_lyrics"
internal const val MINI_PLAYER_QUICK_ACTION_GO_TO_ALBUM = "mini_quick_go_to_album"
internal const val MINI_PLAYER_QUICK_ACTION_GO_TO_PODCAST = "mini_quick_go_to_podcast"
internal const val MINI_PLAYER_QUICK_ACTION_OPEN_QUEUE = "mini_quick_open_queue"
internal const val MINI_PLAYER_QUICK_MENU_ANCHOR_ID = "mini_player_long_press_menu"

internal fun buildMiniPlayerQuickMenuActions(
    isStarred: Boolean,
    statusBarLyricsEnabled: Boolean,
    hasAlbum: Boolean,
    activeTint: Color,
    hasPodcast: Boolean = false,
    context: Context? = null,
): ImmutableList<AmContextMenuAction> {
    val ctx = resolveMenuContext(context)
    return buildList {
        add(
            AmContextMenuAction(
                id = MINI_PLAYER_QUICK_ACTION_FAVORITE,
                label = if (isStarred) {
                    ctx.menuStr(R.string.bm_unfavorite, "Remove from Favorites")
                } else {
                    ctx.menuStr(R.string.bm_favorite, "Favorite")
                },
                icon = if (isStarred) AmIcons.StarFilled else AmIcons.StarOutline,
                isActive = isStarred,
                activeTint = activeTint,
                groupId = 0,
            ),
        )
        add(
            AmContextMenuAction(
                id = MINI_PLAYER_QUICK_ACTION_SHARE,
                label = ctx.menuStr(R.string.bm_share, "Share"),
                icon = AmIcons.Share,
                groupId = 0,
            ),
        )
        add(
            AmContextMenuAction(
                id = MINI_PLAYER_QUICK_ACTION_STATUS_BAR_LYRICS,
                label = if (statusBarLyricsEnabled) {
                    ctx.menuStr(R.string.bm_menu_status_bar_lyrics_on, "Status Bar Lyrics · On")
                } else {
                    ctx.menuStr(R.string.bm_menu_status_bar_lyrics_off, "Status Bar Lyrics · Off")
                },
                icon = if (statusBarLyricsEnabled) AmIcons.LyricsBubbleFilled else AmIcons.LyricsBubble,
                isActive = statusBarLyricsEnabled,
                activeTint = activeTint,
                groupId = 1,
            ),
        )
        if (hasPodcast) {
            add(
                AmContextMenuAction(
                    id = MINI_PLAYER_QUICK_ACTION_GO_TO_PODCAST,
                    label = ctx.menuStr(R.string.bm_menu_go_to_podcast, "Go to Podcast"),
                    icon = PluginAndPodcastIcons.PodcastRadioVector,
                    groupId = 2,
                ),
            )
        } else if (hasAlbum) {
            add(
                AmContextMenuAction(
                    id = MINI_PLAYER_QUICK_ACTION_GO_TO_ALBUM,
                    label = ctx.menuStr(R.string.bm_menu_view_album, "View Album"),
                    icon = AmIcons.AlbumNote,
                    groupId = 2,
                ),
            )
        }
        add(
            AmContextMenuAction(
                id = MINI_PLAYER_QUICK_ACTION_OPEN_QUEUE,
                label = ctx.menuStr(R.string.bm_menu_playing_queue, "Playing Queue"),
                icon = AmIcons.QueueList,
                groupId = 2,
            ),
        )
    }.toImmutableList()
}

internal fun AmContextMenuState.showMiniPlayerQuickMenu(
    song: Song,
    statusBarLyricsEnabled: Boolean,
    activeTint: Color,
    anchorYFraction: Float,
    anchorBoundsInRoot: Rect?,
    isDarkSurface: Boolean? = null,
    ambientPalette: ArtworkPalette? = null,
    backdrop: LiquidBackdrop? = null,
    onToggleFavorite: () -> Unit,
    onShare: (Song) -> Unit,
    onToggleStatusBarLyrics: (Boolean) -> Unit,
    onGoToAlbum: ((ServerId, String) -> Unit)? = null,
    onGoToPodcast: ((ServerId, String, Podcast?) -> Unit)? = null,
    onOpenQueue: () -> Unit,
    context: Context? = null,
) {
    val ctx = resolveMenuContext(context)
    val podcastId = song.podcastEpisodeMeta?.podcastId?.takeIf { it.isNotBlank() }
    val albumId = song.albumId?.takeIf { it.isNotBlank() }
    val actions = buildMiniPlayerQuickMenuActions(
        isStarred = song.isStarred,
        statusBarLyricsEnabled = statusBarLyricsEnabled,
        hasAlbum = !song.isPodcastEpisode && albumId != null && onGoToAlbum != null,
        hasPodcast = song.isPodcastEpisode && podcastId != null && onGoToPodcast != null,
        activeTint = activeTint,
        context = ctx,
    )
    show(
        header = AmContextMenuHeader(
            title = song.title,
            subtitle = if (song.isPodcastEpisode) {
                song.podcastEpisodeMeta?.podcastTitle?.takeIf { it.isNotBlank() } ?: song.displayArtist
            } else {
                song.displayArtist
            },
            coverRequest = SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240),
        ),
        actions = actions,
        anchorYFraction = anchorYFraction,
        anchorBoundsInRoot = anchorBoundsInRoot,
        anchorId = MINI_PLAYER_QUICK_MENU_ANCHOR_ID,
        isDarkSurface = isDarkSurface,
        ambientPalette = ambientPalette,
        backdrop = backdrop,
        anchorGapDp = 10f,
        verticalPreference = LiquidMenuVerticalPreference.PREFER_ABOVE,
        hideTriggerSource = false,
        panelTestTag = "mini_player_quick_menu",
        onAction = { action ->
            when (action.id) {
                MINI_PLAYER_QUICK_ACTION_FAVORITE -> onToggleFavorite()
                MINI_PLAYER_QUICK_ACTION_SHARE -> onShare(song)
                MINI_PLAYER_QUICK_ACTION_STATUS_BAR_LYRICS -> onToggleStatusBarLyrics(!statusBarLyricsEnabled)
                MINI_PLAYER_QUICK_ACTION_GO_TO_ALBUM -> if (albumId != null) onGoToAlbum?.invoke(song.serverId, albumId)
                MINI_PLAYER_QUICK_ACTION_GO_TO_PODCAST -> if (podcastId != null) onGoToPodcast?.invoke(song.serverId, podcastId, null)
                MINI_PLAYER_QUICK_ACTION_OPEN_QUEUE -> onOpenQueue()
            }
        },
    )
}
