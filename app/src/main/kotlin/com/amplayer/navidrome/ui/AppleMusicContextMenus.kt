package com.amplayer.navidrome.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.AmContextMenuHeader
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogScrollContent
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListRow
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheet
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheetContent
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.jelly.JellyOverlayTransition
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuVerticalPreference
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiContract
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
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
import com.amplayer.navidrome.ui.common.formatEpisodePublishDate
import com.amplayer.navidrome.ui.common.formatPodcastCompactMeta
import com.amplayer.navidrome.ui.common.fromPodcast
import com.amplayer.navidrome.ui.player.formatPlayerTime
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiSheetDetent
import kotlin.math.abs
import kotlin.math.roundToInt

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

internal fun formatSleepTimerSubtitle(state: SleepTimerState): String = when (state.mode) {
    SleepTimerMode.OFF -> "关闭"
    SleepTimerMode.END_OF_CURRENT_TRACK -> "本曲结束后"
    SleepTimerMode.FIXED_DURATION -> {
        val mins = state.remainingMinutesRoundedUp.coerceAtLeast(1)
        "${mins} 分钟后关闭"
    }
}

internal fun formatLyricsControlsSubtitle(lyricsState: LyricsUiState): String? {
    val track = lyricsState.track ?: return null
    if (track.isEmpty) return null
    val parts = buildList {
        if (track.hasTranslation && lyricsState.showTranslation) {
            add("译")
        }
        if (track.hasRomanization && lyricsState.showRomanization) {
            add("音")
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
    mediaInfoLabel: String = "查看制作人员",
    showLyricsControls: Boolean = false,
    lyricsControlsSubtitle: String? = null,
    includeAddToLibrary: Boolean = true,
    includePlaySingleSongOnly: Boolean = false,
): BuiltContextMenuSpec {
    val quickActions = buildList {
        if (includeAddToLibrary) {
            add(
                AmContextMenuAction(
                    id = "add_to_library",
                    label = "添加",
                    icon = AmIcons.AddCircleFilled,
                    isActive = isDownloaded,
                    activeTint = accentColor,
                ),
            )
        }
        add(
            AmContextMenuAction(
                id = "favorite",
                label = if (song.isStarred) "已收藏" else "收藏",
                icon = if (song.isStarred) AmIcons.StarFilled else AmIcons.StarOutline,
                isActive = song.isStarred,
                activeTint = accentColor,
            ),
        )
        add(
            AmContextMenuAction(
                id = "share",
                label = "共享",
                icon = AmIcons.ShareSquareFilled,
            ),
        )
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
                    label = "播放当前单曲",
                    icon = AmIcons.Play,
                    showChevron = false,
                    groupId = 1,
                ),
            )
        }
        add(
            AmContextMenuAction(
                id = "add_to_playlist",
                label = "添加到播放列表",
                icon = AmIcons.PlaylistAdd,
                showChevron = false,
                groupId = 1,
            ),
        )
        // Group 2 (4 items by default, plus optional lyrics controls entry on the Lyrics page)
        if (song.isPodcastEpisode) {
            val podcastSubtitle = song.podcastEpisodeMeta?.podcastTitle?.takeIf { it.isNotBlank() }
                ?: albumSubtitle
            add(
                AmContextMenuAction(
                    id = "go_to_podcast",
                    label = "前往播客",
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
                    label = "前往专辑",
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
                label = "前往艺人",
                subtitle = artistSubtitle,
                icon = AmIcons.ArtistMic,
                showChevron = false,
                groupId = 2,
            ),
        )
        add(
            AmContextMenuAction(
                id = "media_info",
                label = mediaInfoLabel,
                icon = AmIcons.InfoCircle,
                showChevron = false,
                groupId = 2,
            ),
        )
        add(
            AmContextMenuAction(
                id = "share_lyrics",
                label = "分享歌词",
                icon = AmIcons.ShareLyrics,
                showChevron = false,
                groupId = 2,
            ),
        )
        if (showLyricsControls) {
            add(
                AmContextMenuAction(
                    id = "lyrics_controls",
                    label = "歌词控件",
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
): BuiltContextMenuSpec {
    val quickActions = listOf(
        AmContextMenuAction(
            id = "add_to_library",
            label = "添加",
            icon = AmIcons.AddCircleFilled,
            isActive = isDownloaded,
            activeTint = accentColor,
        ),
        AmContextMenuAction(
            id = "favorite",
            label = if (album.isStarred) "已收藏" else "收藏",
            icon = if (album.isStarred) AmIcons.StarFilled else AmIcons.StarOutline,
            isActive = album.isStarred,
            activeTint = accentColor,
        ),
        AmContextMenuAction(
            id = "share",
            label = "共享",
            icon = AmIcons.ShareSquareFilled,
        ),
    ).toImmutableList()

    val actions = buildList {
        // Group 1
        add(
            AmContextMenuAction(
                id = "add_to_playlist",
                label = "添加到播放列表",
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
                    label = "插播",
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
                    label = "随后播放",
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
    mediaInfoLabel: String = "查看制作人员",
    showLyricsControls: Boolean = false,
    lyricsControlsSubtitle: String? = null,
    onOpenLyricsControls: (() -> Unit)? = null,
    leadingActions: List<AmContextMenuAction> = emptyList(),
    onLeadingAction: ((AmContextMenuAction) -> Unit)? = null,
) {
    val spec = buildSongMoreMenuSpec(
        song = song,
        isDownloaded = isDownloaded,
        accentColor = accentColor,
        albumSubtitleFallback = albumSubtitleFallback,
        mediaInfoLabel = mediaInfoLabel,
        showLyricsControls = showLyricsControls,
        lyricsControlsSubtitle = lyricsControlsSubtitle,
        includeAddToLibrary = onDownload != null,
        includePlaySingleSongOnly = onPlaySingleSongOnly != null,
    )
    val baseActions = if (showQueueActions) {
        spec.actions + listOf(
            AmContextMenuAction("play_next", "插播", AmIcons.PlayNextQueue, groupId = 3),
            AmContextMenuAction("play_later", "随后播放", AmIcons.PlayLaterQueue, groupId = 3),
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
                    } else if (context != null) {
                        ShareMediaHelper.shareSong(context, song)
                    }
                }
                "play_single_song_only" -> onPlaySingleSongOnly?.invoke(song)
                "add_to_playlist" -> onAddToPlaylist(song)
                "play_next" -> onPlayNext(song)
                "play_later" -> onPlayLater(song)
                "go_to_album" -> {
                    val albumId = song.albumId?.takeIf { it.isNotBlank() }
                    if (albumId != null && onGoToAlbum != null) {
                        onGoToAlbum(song.serverId, albumId)
                    } else {
                        activeToast?.showInfo("暂无可前往的专辑信息")
                    }
                }
                "go_to_podcast" -> {
                    val podcastId = song.podcastEpisodeMeta?.podcastId?.takeIf { it.isNotBlank() }
                        ?: song.albumId?.takeIf { it.isNotBlank() }
                    if (podcastId != null && onGoToPodcast != null) {
                        onGoToPodcast(song.serverId, podcastId, null)
                    } else {
                        activeToast?.showInfo("暂无可前往的播客信息")
                    }
                }
                "go_to_artist" -> {
                    if (song.effectiveArtists.isNotEmpty() && onGoToArtists != null) {
                        onGoToArtists(song.serverId, song.effectiveArtists)
                    } else {
                        activeToast?.showInfo("暂无可前往的艺人信息")
                    }
                }
                "media_info" -> onShowMediaInfo(song)
                "share_lyrics" -> {
                    if (onShareLyrics != null) {
                        onShareLyrics()
                    } else {
                        activeToast?.showInfo("当前歌曲暂无可分享歌词")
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
    val spec = buildAlbumMoreMenuSpec(
        album = album,
        isDownloaded = isDownloaded,
        accentColor = accentColor,
        includePlayNext = onPlayNext != null,
        includePlayLater = onPlayLater != null,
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
                        activeToast?.showInfo("暂不支持收藏此专辑")
                    }
                }
                "share" -> {
                    if (onShare != null) {
                        onShare(album)
                    } else if (context != null) {
                        ShareMediaHelper.shareAlbum(context, album)
                    }
                }
                "add_to_playlist" -> onAddToPlaylist(album)
                "play_next" -> onPlayNext?.invoke(album)
                "play_later" -> onPlayLater?.invoke(album)
            }
        },
    )
}

internal fun buildPlaylistContextMenuActions(
    playlist: Playlist,
    includePlayNext: Boolean = false,
    includePlayLater: Boolean = false,
    canToggleSubscribe: Boolean = false,
    isSubscribed: Boolean = false,
    subscribeLabel: String = "收藏歌单",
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
): ImmutableList<AmContextMenuAction> = buildList {
    add(
        AmContextMenuAction(
            id = "play_playlist",
            label = "立即播放",
            icon = AmIcons.Play,
            groupId = 0,
        ),
    )
    add(
        AmContextMenuAction(
            id = "shuffle_playlist",
            label = "随机播放",
            icon = AmIcons.Shuffle,
            groupId = 0,
        ),
    )
    if (includePlayNext) {
        add(
            AmContextMenuAction(
                id = "play_playlist_next",
                label = "下一首播放",
                icon = AmIcons.PlayNextQueue,
                groupId = 0,
            ),
        )
    }
    if (includePlayLater) {
        add(
            AmContextMenuAction(
                id = "play_playlist_later",
                label = "添加到队列",
                icon = AmIcons.PlayLaterQueue,
                groupId = 0,
            ),
        )
    }
    if (canToggleSubscribe) {
        val resolvedUnsubscribe = unsubscribeLabel?.takeIf { it.isNotBlank() } ?: "取消收藏歌单"
        add(
            AmContextMenuAction(
                id = "toggle_subscribe_playlist",
                label = if (isSubscribed) resolvedUnsubscribe else subscribeLabel,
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
            label = "查看歌单详情",
            subtitle = if (playlist.songCount > 0) "${playlist.songCount} 首曲目" else null,
            icon = AmIcons.AlbumNote,
            showChevron = true,
            groupId = 1,
        ),
    )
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
    canToggleSubscribe: Boolean = false,
    isSubscribed: Boolean = false,
    subscribeLabel: String = "收藏歌单",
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
) {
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
    )

    show(
        header = if (previewCard != null) {
            null
        } else {
            AmContextMenuHeader(
                title = playlist.name,
                subtitle = if (playlist.songCount > 0) "${playlist.songCount} 首曲目" else "",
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
    playLatestLabel: String = "播放最新",
    subscribeLabel: String = "订阅播客",
    unsubscribeLabel: String = "取消订阅",
    openDetailLabel: String = "前往播客",
): ImmutableList<AmContextMenuAction> = buildList {
    add(
        AmContextMenuAction(
            id = PODCAST_CONTEXT_ACTION_PLAY_LATEST,
            label = playLatestLabel,
            icon = AmIcons.Play,
            groupId = 0,
            testTag = "podcast_context_play_latest",
        ),
    )
    if (canToggleSubscribe) {
        add(
            AmContextMenuAction(
                id = PODCAST_CONTEXT_ACTION_TOGGLE_SUBSCRIBE,
                label = if (isSubscribed) unsubscribeLabel else subscribeLabel,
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
            label = openDetailLabel,
            subtitle = if (podcast.episodeCount > 0) "${podcast.episodeCount} 期单集" else null,
            icon = PluginAndPodcastIcons.PodcastRadioVector,
            showChevron = true,
            groupId = 1,
            testTag = "podcast_context_open_detail",
        ),
    )
}.toImmutableList()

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
) {
    val actions = buildPodcastContextMenuActions(
        podcast = podcast,
        canToggleSubscribe = canToggleSubscribe && onToggleSubscribe != null,
        isSubscribed = isSubscribed,
        accentColor = accentColor,
    )
    show(
        header = if (previewCard != null) {
            null
        } else {
            AmContextMenuHeader(
                title = podcast.title,
                subtitle = formatPodcastCompactMeta(podcast),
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
    openLabel: String = "前往艺人",
    unstarLabel: String = "取消收藏",
    starLabel: String = "收藏",
): ImmutableList<AmContextMenuAction> = listOf(
    AmContextMenuAction(
        id = FAVORITE_ARTIST_ACTION_OPEN,
        label = openLabel,
        icon = AmIcons.ArtistMic,
        groupId = 0,
    ),
    AmContextMenuAction(
        id = FAVORITE_ARTIST_ACTION_TOGGLE_STAR,
        label = if (isStarred) unstarLabel else starLabel,
        icon = if (isStarred) AmIcons.StarFilled else AmIcons.StarOutline,
        isActive = isStarred,
        activeTint = activeTint,
        groupId = 0,
    ),
).toImmutableList()

internal fun AmContextMenuState.showFavoriteArtistMenu(
    artist: Artist,
    activeTint: Color,
    anchorYFraction: Float = 0.45f,
    anchorBoundsInRoot: Rect? = null,
    isDarkSurface: Boolean? = null,
    backdrop: LiquidBackdrop? = null,
    openLabel: String = "前往艺人",
    unstarLabel: String = "取消收藏",
    starLabel: String = "收藏",
    onOpenArtist: (Artist) -> Unit,
    onToggleFavorite: (Artist) -> Unit,
) {
    val actions = buildFavoriteArtistMenuActions(
        isStarred = artist.isStarred,
        activeTint = activeTint,
        openLabel = openLabel,
        unstarLabel = unstarLabel,
        starLabel = starLabel,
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
): ImmutableList<AmContextMenuAction> = buildList {
    add(
        AmContextMenuAction(
            id = MINI_PLAYER_QUICK_ACTION_FAVORITE,
            label = if (isStarred) "取消收藏" else "收藏",
            icon = if (isStarred) AmIcons.StarFilled else AmIcons.StarOutline,
            isActive = isStarred,
            activeTint = activeTint,
            groupId = 0,
        ),
    )
    add(
        AmContextMenuAction(
            id = MINI_PLAYER_QUICK_ACTION_SHARE,
            label = "分享",
            icon = AmIcons.Share,
            groupId = 0,
        ),
    )
    add(
        AmContextMenuAction(
            id = MINI_PLAYER_QUICK_ACTION_STATUS_BAR_LYRICS,
            label = if (statusBarLyricsEnabled) "状态栏歌词 · 开" else "状态栏歌词 · 关",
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
                label = "前往播客",
                icon = PluginAndPodcastIcons.PodcastRadioVector,
                groupId = 2,
            ),
        )
    } else if (hasAlbum) {
        add(
            AmContextMenuAction(
                id = MINI_PLAYER_QUICK_ACTION_GO_TO_ALBUM,
                label = "查看专辑",
                icon = AmIcons.AlbumNote,
                groupId = 2,
            ),
        )
    }
    add(
        AmContextMenuAction(
            id = MINI_PLAYER_QUICK_ACTION_OPEN_QUEUE,
            label = "播放队列",
            icon = AmIcons.QueueList,
            groupId = 2,
        ),
    )
}.toImmutableList()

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
) {
    val podcastId = song.podcastEpisodeMeta?.podcastId?.takeIf { it.isNotBlank() }
    val albumId = song.albumId?.takeIf { it.isNotBlank() }
    val actions = buildMiniPlayerQuickMenuActions(
        isStarred = song.isStarred,
        statusBarLyricsEnabled = statusBarLyricsEnabled,
        hasAlbum = !song.isPodcastEpisode && albumId != null && onGoToAlbum != null,
        hasPodcast = song.isPodcastEpisode && podcastId != null && onGoToPodcast != null,
        activeTint = activeTint,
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

internal fun buildMediaInfoRows(song: Song): List<Pair<String, String>> = buildList {
    val podcastMeta = song.podcastEpisodeMeta
    if (podcastMeta != null) {
        add("单集" to song.title)
        val showTitle = podcastMeta.podcastTitle.trim().ifBlank { song.albumTitle?.trim().orEmpty() }
        showTitle.takeIf { it.isNotEmpty() }?.let { add("播客" to it) }
        val host = song.artists.joinToString("、") { it.name }.ifBlank { song.displayArtist }
        host.takeIf { it.isNotBlank() }?.let { add("主播" to it) }
        podcastMeta.episodeNumber?.takeIf { it > 0 }?.let { add("期数" to "#$it") }
        val publishDate = formatEpisodePublishDate(podcastMeta.publishedAtEpochMs)
        publishDate?.let { add("发布日期" to it) }
        song.durationMs.takeIf { it > 0L }?.let { add("时长" to formatPlayerTime(it)) }
        podcastMeta.episodeDescription?.trim()?.takeIf { it.isNotEmpty() }?.let {
            add("单集简介" to it)
        }
        add("来源" to if (song.serverId.isPluginId) "扩展插件" else "服务器曲库")
        return@buildList
    }
    add("曲目" to song.title)
    val artists = song.artists.joinToString("、") { it.name }.ifBlank { song.displayArtist }
    artists.takeIf { it.isNotBlank() }?.let { add("艺人" to it) }
    song.albumTitle?.takeIf { it.isNotBlank() }?.let { add("专辑" to it) }
    val albumArtists = song.albumArtists.joinToString("、") { it.name }.ifBlank { song.displayAlbumArtist.orEmpty() }
    albumArtists.takeIf { it.isNotBlank() }?.let { add("专辑艺人" to it) }
    song.composers.filter { it.isNotBlank() }.joinToString("、").takeIf { it.isNotEmpty() }?.let { add("作曲" to it) }
    song.genres.filter { it.isNotBlank() }.joinToString("、").takeIf { it.isNotEmpty() }?.let { add("流派" to it) }
    song.year?.takeIf { it > 0 }?.let { add("年份" to it.toString()) }
    song.trackNumber?.takeIf { it > 0 }?.let { add("轨号" to it.toString()) }
    add("碟号" to song.discNumber.toString())
    song.durationMs.takeIf { it > 0L }?.let { add("时长" to formatPlayerTime(it)) }
    song.sizeBytes.takeIf { it > 0L }?.let { bytes ->
        add("文件大小" to String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0)))
    }
    val isLocal = song.serverId.isLocalFolderId
    val path = if (isLocal) LocalCuePlaybackPath.sourceUri(song.path) else song.path
    path?.takeIf { it.isNotBlank() }?.let { add("路径" to it) }
    add(
        "来源" to when {
            isLocal -> "本地文件夹"
            song.serverId.isPluginId -> "扩展插件"
            else -> "服务器曲库"
        },
    )
}

@Composable
internal fun MediaInfoDialog(
    song: Song,
    onDismiss: () -> Unit,
    visible: Boolean = true,
) {
    val colors = AmTheme.colors
    val rows = buildMediaInfoRows(song)

    WeiloMochiDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "媒体信息",
        actions = listOf(
            weiloDialogAction(
                label = "好",
                role = MochiDialogActionRole.Primary,
                onClick = onDismiss,
            ),
        ),
        modifier = Modifier.testTag("media_info_dialog_title"),
    ) {
        WeiloMochiDialogScrollContent {
            rows.forEachIndexed { index, (label, value) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = label,
                        modifier = Modifier.weight(0.4f),
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                    )
                    Text(
                        text = value,
                        modifier = Modifier.weight(0.6f),
                        style = AmTheme.typography.subhead.tabularNumbers.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                        color = colors.labelPrimary,
                        textAlign = TextAlign.End,
                    )
                }
                if (index < rows.lastIndex) {
                    AmHairlineDivider()
                }
            }
        }
    }
}

@Composable
internal fun MultiArtistPickerDialog(
    artists: ImmutableList<ArtistRef>,
    onSelectArtist: (ArtistRef) -> Unit,
    onDismiss: () -> Unit,
    visible: Boolean = true,
) {
    val colors = AmTheme.colors
    WeiloMochiSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        detents = listOf(MochiSheetDetent.Medium, MochiSheetDetent.Large),
        initialDetent = MochiSheetDetent.Medium,
        title = "选择合作艺人",
        actions = {
            WeiloMochiButton(
                onClick = onDismiss,
                style = MochiButtonStyle.Text,
                minHeight = 36.dp,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text("取消", style = AmTheme.typography.subhead, color = colors.labelSecondary)
            }
        },
        modifier = Modifier.testTag("artist_picker_dialog_title"),
    ) {
        WeiloMochiSheetContent {
            WeiloMochiListCard {
                artists.forEach { ref ->
                    WeiloMochiListRow(
                        title = ref.name,
                        chevron = true,
                        modifier = Modifier.testTag("artist_picker_item_${ref.id}"),
                        onClick = {
                            onDismiss()
                            onSelectArtist(ref)
                        },
                    )
                }
            }
        }
    }
}
