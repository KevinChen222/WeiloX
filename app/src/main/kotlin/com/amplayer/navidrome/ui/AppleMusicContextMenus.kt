package com.amplayer.navidrome.ui

import android.content.Context
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.jelly.JellyOverlayTransition
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiContract
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.core.playback.timer.SleepTimerMode
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.ui.common.PluginAndPodcastIcons
import com.amplayer.navidrome.ui.common.ShareMediaHelper
import com.amplayer.navidrome.ui.common.formatSongRatingSubtitle
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Holds the active Activity/UI [Context] while the app shell is composed so non-Composable
 * context menu helpers resolve localized Android string resources even when callers omit `context`.
 */
internal object AppContextMenuLocaleBridge {
    @Volatile
    var currentContext: Context? = null
}

/**
 * Process-scoped share handler registered by [AppleMusicAppShell] so every context menu Share
 * action routes through [com.amplayer.navidrome.ui.common.ShareMediaCoordinator] (Subsonic
 * `createShare` -> Plugin `getShareLink` / entity `shareUrl` -> plain-text fallback), while
 * standalone previews and JVM tests still degrade safely to [ShareMediaHelper].
 */
internal interface AppShareHandler {
    fun shareSong(context: Context, song: Song, toastController: WeiloToastController?)
    fun shareAlbum(context: Context, album: Album, toastController: WeiloToastController?)
    fun sharePlaylist(context: Context, playlist: Playlist, toastController: WeiloToastController?)
}

internal object AppShareBridge {
    @Volatile
    var handler: AppShareHandler? = null

    fun shareSong(context: Context?, song: Song, toastController: WeiloToastController? = AppToastBridge.current) {
        val ctx = resolveMenuContext(context) ?: return
        val active = handler
        if (active != null) {
            active.shareSong(ctx, song, toastController)
        } else {
            ShareMediaHelper.shareSong(ctx, song)
        }
    }

    fun shareAlbum(context: Context?, album: Album, toastController: WeiloToastController? = AppToastBridge.current) {
        val ctx = resolveMenuContext(context) ?: return
        val active = handler
        if (active != null) {
            active.shareAlbum(ctx, album, toastController)
        } else {
            ShareMediaHelper.shareAlbum(ctx, album)
        }
    }

    fun sharePlaylist(context: Context?, playlist: Playlist, toastController: WeiloToastController? = AppToastBridge.current) {
        val ctx = resolveMenuContext(context) ?: return
        val active = handler
        if (active != null) {
            active.sharePlaylist(ctx, playlist, toastController)
        } else {
            ShareMediaHelper.sharePlaylist(ctx, playlist)
        }
    }
}

internal fun resolveMenuContext(context: Context?): Context? =
    context ?: AppContextMenuLocaleBridge.currentContext

internal fun Context?.menuStr(resId: Int, fallback: String, vararg args: Any): String =
    this?.let { ctx -> if (args.isEmpty()) ctx.getString(resId) else ctx.getString(resId, *args) } ?: fallback

internal data class BuiltContextMenuSpec(
    val quickActions: ImmutableList<AmContextMenuAction>,
    val actions: ImmutableList<AmContextMenuAction>,
)

internal fun formatPlaybackSpeedSubtitle(speed: Float): String {
    val safe = if (speed.isFinite() && speed > 0f) speed else 1.0f
    val roundedTenths = (safe * 10f).roundToInt() / 10f
    return if (abs(safe - roundedTenths) < 0.015f) {
        String.format(Locale.US, "%.1fx", roundedTenths)
    } else {
        String.format(Locale.US, "%.2fx", safe)
    }
}

internal fun formatSleepTimerSubtitle(
    state: SleepTimerState,
    context: Context? = null,
): String {
    val ctx = resolveMenuContext(context)
    return when (state.mode) {
        SleepTimerMode.OFF -> ctx.menuStr(R.string.bm_menu_sleep_off, "Off")
        SleepTimerMode.END_OF_CURRENT_TRACK -> ctx.menuStr(R.string.bm_menu_sleep_end_of_track, "After current track")
        SleepTimerMode.FIXED_DURATION -> {
            val mins = state.remainingMinutesRoundedUp.coerceAtLeast(1)
            ctx.menuStr(R.string.bm_menu_sleep_minutes_left, "Off in $mins min", mins)
        }
    }
}

internal fun formatLyricsControlsSubtitle(
    lyricsState: LyricsUiState,
    context: Context? = null,
): String? {
    val ctx = resolveMenuContext(context)
    val track = lyricsState.track ?: return null
    if (track.isEmpty) return null
    val parts = buildList {
        if (track.hasTranslation && lyricsState.showTranslation) {
            add(ctx.menuStr(R.string.bm_menu_lyrics_translation_badge, "Tr"))
        }
        if (track.hasRomanization && lyricsState.showRomanization) {
            add(ctx.menuStr(R.string.bm_menu_lyrics_romanization_badge, "Rom"))
        }
        if (track.isSynced && lyricsState.userOffsetMs != 0L) {
            val clamped = lyricsState.userOffsetMs.coerceIn(
                LyricsUiContract.MIN_USER_OFFSET_MS,
                LyricsUiContract.MAX_USER_OFFSET_MS,
            )
            val sign = if (clamped >= 0L) "+" else "-"
            add(String.format(Locale.US, "%s%.1fs", sign, abs(clamped / 1000.0)))
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/**
 * Pure builder for the iOS 26 Song More Menu (Now Playing `...` & Album Detail track row `...`).
 * Opens directly on the 3-column quick-action row (`header = null`) and omits radio/suggest-less.
 */
internal fun buildSongMoreMenuSpec(
    song: Song,
    isDownloaded: Boolean = false,
    accentColor: Color? = null,
    albumSubtitleFallback: String? = null,
    mediaInfoLabel: String? = null,
    saveOfflineLabel: String? = null,
    showLyricsControls: Boolean = false,
    lyricsControlsSubtitle: String? = null,
    includeAddToLibrary: Boolean = !song.serverId.isLocalFolderId,
    includeShare: Boolean = !song.serverId.isLocalFolderId,
    includePlaySingleSongOnly: Boolean = false,
    showRating: Boolean = false,
    context: Context? = null,
): BuiltContextMenuSpec {
    val ctx = resolveMenuContext(context)
    val resolvedMediaInfoLabel = mediaInfoLabel?.takeIf { it.isNotBlank() }
        ?: ctx.menuStr(R.string.bm_menu_view_credits, "View Credits")
    val quickActions = buildList {
        if (includeAddToLibrary && !song.serverId.isLocalFolderId) {
            add(
                AmContextMenuAction(
                    id = "add_to_library",
                    label = if (isDownloaded) {
                        ctx.menuStr(R.string.bm_saved_offline, "Saved")
                    } else {
                        saveOfflineLabel?.takeIf { it.isNotBlank() }
                            ?: ctx.menuStr(R.string.bm_save_offline, "Save Offline")
                    },
                    icon = AmIcons.AddCircleFilled,
                    isActive = isDownloaded,
                    activeTint = accentColor,
                ),
            )
        }
        add(
            AmContextMenuAction(
                id = "favorite",
                label = if (song.isStarred) {
                    ctx.menuStr(R.string.bm_favorited, "Favorited")
                } else {
                    ctx.menuStr(R.string.bm_favorite, "Favorite")
                },
                icon = if (song.isStarred) AmIcons.StarFilled else AmIcons.StarOutline,
                isActive = song.isStarred,
                activeTint = accentColor,
            ),
        )
        if (includeShare) {
            add(AmContextMenuAction(id = "share", label = ctx.menuStr(R.string.bm_share, "Share"), icon = AmIcons.ShareSquareFilled))
        }
    }.toImmutableList()

    val albumSubtitle = song.albumTitle?.takeIf { it.isNotBlank() }
        ?: albumSubtitleFallback?.takeIf { it.isNotBlank() }
    val artistSubtitle = song.displayArtist.takeIf { it.isNotBlank() }

    val actions = buildList {
        // Group 1
        if (includePlaySingleSongOnly) {
            add(
                AmContextMenuAction(
                    id = "play_single_song_only",
                    label = ctx.menuStr(R.string.bm_menu_play_current_song, "Play Song"),
                    icon = AmIcons.Play,
                    showChevron = false,
                    groupId = 1,
                ),
            )
        }
        add(
            AmContextMenuAction(
                id = "add_to_playlist",
                label = ctx.menuStr(R.string.bm_menu_add_to_playlist, "Add to a Playlist"),
                icon = AmIcons.PlaylistAdd,
                showChevron = false,
                groupId = 1,
            ),
        )
        if (showRating) {
            add(
                AmContextMenuAction(
                    id = "rate_song",
                    label = ctx.menuStr(R.string.song_rating_menu_label, "Rate Song"),
                    subtitle = formatSongRatingSubtitle(song.userRating, ctx),
                    icon = if ((song.userRating ?: 0) in 1..5) AmIcons.StarFilled else AmIcons.StarOutline,
                    showChevron = false,
                    groupId = 1,
                ),
            )
        }
        // Group 2 (4 items by default, plus optional lyrics controls entry on the Lyrics page)
        if (song.isPodcastEpisode) {
            val podcastSubtitle = song.podcastEpisodeMeta?.podcastTitle?.takeIf { it.isNotBlank() }
                ?: albumSubtitle
            add(
                AmContextMenuAction(
                    id = "go_to_podcast",
                    label = ctx.menuStr(R.string.bm_menu_go_to_podcast, "Go to Podcast"),
                    subtitle = podcastSubtitle,
                    icon = PluginAndPodcastIcons.PodcastRadioVector,
                    showChevron = false,
                    groupId = 2,
                ),
            )
        } else {
            add(
                AmContextMenuAction(
                    id = "go_to_album",
                    label = ctx.menuStr(R.string.bm_menu_go_to_album, "Go to Album"),
                    subtitle = albumSubtitle,
                    icon = AmIcons.AlbumNote,
                    showChevron = false,
                    groupId = 2,
                ),
            )
        }
        add(
            AmContextMenuAction(
                id = "go_to_artist",
                label = ctx.menuStr(R.string.bm_menu_go_to_artist, "Go to Artist"),
                subtitle = artistSubtitle,
                icon = AmIcons.ArtistMic,
                showChevron = false,
                groupId = 2,
            ),
        )
        add(
            AmContextMenuAction(
                id = "media_info",
                label = resolvedMediaInfoLabel,
                icon = AmIcons.InfoCircle,
                showChevron = false,
                groupId = 2,
            ),
        )
        add(
            AmContextMenuAction(
                id = "share_lyrics",
                label = ctx.menuStr(R.string.bm_menu_share_lyrics, "Share Lyrics"),
                icon = AmIcons.ShareLyrics,
                showChevron = false,
                groupId = 2,
            ),
        )
        if (showLyricsControls) {
            add(
                AmContextMenuAction(
                    id = "lyrics_controls",
                    label = ctx.menuStr(R.string.bm_menu_lyrics_controls, "Lyrics Controls"),
                    subtitle = lyricsControlsSubtitle?.takeIf { it.isNotBlank() },
                    icon = AmIcons.AudioTune,
                    showChevron = false,
                    groupId = 2,
                ),
            )
        }
    }.toImmutableList()

    return BuiltContextMenuSpec(quickActions = quickActions, actions = actions)
}

/**
 * Pure builder for the iOS 26 Album More Menu (Album Detail top-right `...`).
 * Opens directly on the 3-column quick-action row (`header = null`) and omits suggest-less.
 */
internal fun buildAlbumMoreMenuSpec(
    album: Album,
    isDownloaded: Boolean = false,
    accentColor: Color? = null,
    includePlayNext: Boolean = true,
    includePlayLater: Boolean = true,
    includeAddToLibrary: Boolean = !album.serverId.isLocalFolderId,
    includeShare: Boolean = !album.serverId.isLocalFolderId,
    context: Context? = null,
): BuiltContextMenuSpec {
    val ctx = resolveMenuContext(context)
    val quickActions = buildList {
        if (includeAddToLibrary) {
            add(
                AmContextMenuAction(
                    id = "add_to_library",
                    label = if (isDownloaded) {
                        ctx.menuStr(R.string.bm_saved_offline, "Saved")
                    } else {
                        ctx.menuStr(R.string.bm_save_offline, "Save Offline")
                    },
                    icon = AmIcons.AddCircleFilled,
                    isActive = isDownloaded,
                    activeTint = accentColor,
                ),
            )
        }
        add(
            AmContextMenuAction(
                id = "favorite",
                label = if (album.isStarred) ctx.menuStr(R.string.bm_favorited, "Favorited") else ctx.menuStr(R.string.bm_favorite, "Favorite"),
                icon = if (album.isStarred) AmIcons.StarFilled else AmIcons.StarOutline,
                isActive = album.isStarred,
                activeTint = accentColor,
            ),
        )
        if (includeShare) {
            add(AmContextMenuAction(id = "share", label = ctx.menuStr(R.string.bm_share, "Share"), icon = AmIcons.ShareSquareFilled))
        }
    }.toImmutableList()

    val actions = buildList {
        // Group 1
        add(
            AmContextMenuAction(
                id = "add_to_playlist",
                label = ctx.menuStr(R.string.bm_menu_add_to_playlist, "Add to a Playlist"),
                icon = AmIcons.PlaylistAdd,
                showChevron = false,
                groupId = 1,
            ),
        )
        // Group 2 (conditionally included only when backed by real queue callbacks)
        if (includePlayNext) {
            add(
                AmContextMenuAction(
                    id = "play_next",
                    label = ctx.menuStr(R.string.bm_menu_play_next, "Play Next"),
                    icon = AmIcons.PlayNextQueue,
                    showChevron = false,
                    groupId = 2,
                ),
            )
        }
        if (includePlayLater) {
            add(
                AmContextMenuAction(
                    id = "play_later",
                    label = ctx.menuStr(R.string.bm_menu_play_later, "Play Later"),
                    subtitle = album.title.takeIf { it.isNotBlank() },
                    icon = AmIcons.PlayLaterQueue,
                    showChevron = false,
                    groupId = 2,
                ),
            )
        }
    }.toImmutableList()

    return BuiltContextMenuSpec(quickActions = quickActions, actions = actions)
}

internal fun AmContextMenuState.showSongMenu(
    song: Song,
    anchorYFraction: Float = 0.5f,
    anchorBoundsInRoot: Rect? = null,
    anchorId: String? = null,
    isDarkSurface: Boolean? = null,
    ambientPalette: ArtworkPalette? = null,
    backdrop: LiquidBackdrop? = null,
    transition: JellyOverlayTransition? = null,
    context: Context? = null,
    toastController: WeiloToastController? = null,
    isDownloaded: Boolean = false,
    accentColor: Color? = null,
    albumSubtitleFallback: String? = null,
    onPlaySingleSongOnly: ((Song) -> Unit)? = null,
    onPlayNext: (Song) -> Unit = {},
    onPlayLater: (Song) -> Unit = {},
    showQueueActions: Boolean = false,
    onToggleStar: (Song) -> Unit = {},
    onDownload: ((Song) -> Unit)? = null,
    onShare: ((Song) -> Unit)? = null,
    onAddToPlaylist: (Song) -> Unit,
    onGoToAlbum: ((ServerId, String) -> Unit)? = null,
    onGoToPodcast: ((ServerId, String, Podcast?) -> Unit)? = null,
    onGoToArtists: ((ServerId, ImmutableList<ArtistRef>) -> Unit)? = null,
    onShowMediaInfo: (Song) -> Unit = {},
    playbackSpeed: Float? = null,
    sleepTimerState: SleepTimerState? = null,
    onOpenPlaybackSpeed: (() -> Unit)? = null,
    onOpenSleepTimer: (() -> Unit)? = null,
    onShareLyrics: (() -> Unit)? = null,
    mediaInfoLabel: String? = null,
    saveOfflineLabel: String? = null,
    showLyricsControls: Boolean = false,
    lyricsControlsSubtitle: String? = null,
    onOpenLyricsControls: (() -> Unit)? = null,
    showRating: Boolean = false,
    onRateSong: ((Song) -> Unit)? = null,
    leadingActions: List<AmContextMenuAction> = emptyList(),
    onLeadingAction: ((AmContextMenuAction) -> Unit)? = null,
) {
    val ctx = resolveMenuContext(context)
    val spec = buildSongMoreMenuSpec(
        song = song,
        isDownloaded = isDownloaded,
        accentColor = accentColor,
        albumSubtitleFallback = albumSubtitleFallback,
        mediaInfoLabel = mediaInfoLabel,
        saveOfflineLabel = saveOfflineLabel,
        showLyricsControls = showLyricsControls,
        lyricsControlsSubtitle = lyricsControlsSubtitle,
        includeAddToLibrary = onDownload != null && !song.serverId.isLocalFolderId,
        includeShare = !song.serverId.isLocalFolderId,
        includePlaySingleSongOnly = onPlaySingleSongOnly != null,
        showRating = showRating || onRateSong != null,
        context = ctx,
    )
    val baseActions = if (showQueueActions) {
        spec.actions + listOf(
            AmContextMenuAction("play_next", ctx.menuStr(R.string.bm_menu_play_next, "Play Next"), AmIcons.PlayNextQueue, groupId = 3),
            AmContextMenuAction("play_later", ctx.menuStr(R.string.bm_menu_play_later, "Play Later"), AmIcons.PlayLaterQueue, groupId = 3),
        )
    } else {
        spec.actions
    }
    val actions = if (leadingActions.isNotEmpty()) {
        (leadingActions + baseActions).toImmutableList()
    } else {
        baseActions.toImmutableList()
    }
    val leadingActionIds = if (leadingActions.isNotEmpty()) {
        leadingActions.mapTo(HashSet(leadingActions.size)) { it.id }
    } else {
        emptySet()
    }

    val activeToast = toastController ?: AppToastBridge.current
    show(
        header = null,
        actions = actions,
        quickActions = spec.quickActions,
        anchorYFraction = anchorYFraction,
        anchorBoundsInRoot = anchorBoundsInRoot,
        anchorId = anchorId,
        isDarkSurface = isDarkSurface,
        ambientPalette = ambientPalette,
        backdrop = backdrop,
        transition = transition,
        onAction = { action ->
            if (action.id in leadingActionIds) {
                onLeadingAction?.invoke(action)
                return@show
            }
            when (action.id) {
                "add_to_library" -> onDownload?.invoke(song)
                "favorite" -> onToggleStar(song)
                "share" -> {
                    if (onShare != null) {
                        onShare(song)
                    } else {
                        AppShareBridge.shareSong(ctx, song, activeToast)
                    }
                }
                "play_single_song_only" -> onPlaySingleSongOnly?.invoke(song)
                "add_to_playlist" -> onAddToPlaylist(song)
                "rate_song" -> onRateSong?.invoke(song)
                "play_next" -> onPlayNext(song)
                "play_later" -> onPlayLater(song)
                "go_to_album" -> {
                    val albumId = song.albumId?.takeIf { it.isNotBlank() }
                    if (albumId != null && onGoToAlbum != null) {
                        onGoToAlbum(song.serverId, albumId)
                    } else {
                        activeToast?.showInfo(ctx.menuStr(R.string.bm_menu_no_album_info, "No album information available"))
                    }
                }
                "go_to_podcast" -> {
                    val podcastId = song.podcastEpisodeMeta?.podcastId?.takeIf { it.isNotBlank() }
                        ?: song.albumId?.takeIf { it.isNotBlank() }
                    if (podcastId != null && onGoToPodcast != null) {
                        onGoToPodcast(song.serverId, podcastId, null)
                    } else {
                        activeToast?.showInfo(ctx.menuStr(R.string.bm_menu_no_podcast_info, "No podcast information available"))
                    }
                }
                "go_to_artist" -> {
                    if (song.effectiveArtists.isNotEmpty() && onGoToArtists != null) {
                        onGoToArtists(song.serverId, song.effectiveArtists)
                    } else {
                        activeToast?.showInfo(ctx.menuStr(R.string.bm_menu_no_artist_info, "No artist information available"))
                    }
                }
                "media_info" -> onShowMediaInfo(song)
                "share_lyrics" -> {
                    if (onShareLyrics != null) {
                        onShareLyrics()
                    } else {
                        activeToast?.showInfo(ctx.menuStr(R.string.bm_menu_no_shareable_lyrics, "No shareable lyrics available for this song"))
                    }
                }
                "lyrics_controls" -> onOpenLyricsControls?.invoke()
            }
        },
    )
}

internal fun AmContextMenuState.showAlbumMenu(
    album: Album,
    anchorYFraction: Float = 0.45f,
    anchorBoundsInRoot: Rect? = null,
    anchorId: String? = null,
    isDarkSurface: Boolean? = null,
    ambientPalette: ArtworkPalette? = null,
    backdrop: LiquidBackdrop? = null,
    transition: JellyOverlayTransition? = null,
    context: Context? = null,
    toastController: WeiloToastController? = null,
    isDownloaded: Boolean = false,
    accentColor: Color? = null,
    previewCard: AmContextMenuAlbumPreview? = null,
    onPlayNext: ((Album) -> Unit)? = null,
    onPlayLater: ((Album) -> Unit)? = null,
    onOpenDetail: (Album) -> Unit = {},
    onDownloadAlbum: ((Album) -> Unit)? = null,
    onToggleFavorite: ((Album) -> Unit)? = null,
    onShare: ((Album) -> Unit)? = null,
    onAddToPlaylist: (Album) -> Unit,
    onGoToArtists: ((ServerId, ImmutableList<ArtistRef>) -> Unit)? = null,
) {
    val ctx = resolveMenuContext(context)
    val spec = buildAlbumMoreMenuSpec(
        album = album,
        isDownloaded = isDownloaded,
        accentColor = accentColor,
        includePlayNext = onPlayNext != null,
        includePlayLater = onPlayLater != null,
        context = ctx,
    )
    val activeToast = toastController ?: AppToastBridge.current

    show(
        header = null,
        actions = spec.actions,
        quickActions = spec.quickActions,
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
                "add_to_library" -> {
                    if (onDownloadAlbum != null) {
                        onDownloadAlbum(album)
                    } else {
                        onOpenDetail(album)
                    }
                }
                "favorite" -> {
                    if (onToggleFavorite != null) {
                        onToggleFavorite(album)
                    } else {
                        activeToast?.showInfo(ctx.menuStr(R.string.bm_menu_album_favorite_unsupported, "Favoriting this album is not supported"))
                    }
                }
                "share" -> {
                    if (onShare != null) {
                        onShare(album)
                    } else {
                        AppShareBridge.shareAlbum(ctx, album, activeToast)
                    }
                }
                "add_to_playlist" -> onAddToPlaylist(album)
                "play_next" -> onPlayNext?.invoke(album)
                "play_later" -> onPlayLater?.invoke(album)
            }
        },
    )
}
