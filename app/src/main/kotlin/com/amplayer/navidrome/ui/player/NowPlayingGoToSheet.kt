package com.amplayer.navidrome.ui.player

import android.content.Context
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import ui.feice.mochi.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_SINGLE_ROW_HEIGHT_DP
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_TWO_LINE_ROW_HEIGHT_DP
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.contextmenu.AmContextMenuSurfaceTokens
import com.amplayer.navidrome.core.contextmenu.resolveAmContextMenuSurfaceTokens
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.toLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.asRawBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.backdropEpoch
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuVerticalPreference
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.ui.common.PluginAndPodcastIcons
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiAlign
import ui.feice.mochi.basic.MochiAnchoredMenuOverlay
import ui.feice.mochi.basic.MochiOpenMode
import ui.feice.mochi.basic.mochiMenuTarget
import ui.feice.mochi.basic.rememberMochiAnchoredMenuController
import ui.feice.mochi.effect.glass.mochiBackdropFromRaw
import kotlin.math.roundToLong

@Immutable
internal data class GoToSheetTargets(
    val serverId: ServerId?,
    val albumId: String?,
    val albumTitle: String?,
    val coverArtId: String?,
    val artists: List<ArtistRef>,
    val podcastId: String? = null,
    val podcastTitle: String? = null,
) {
    val hasAlbum: Boolean
        get() = serverId != null && !albumId.isNullOrBlank()

    val hasPodcast: Boolean
        get() = serverId != null && !podcastId.isNullOrBlank()

    val hasArtists: Boolean
        get() = serverId != null && artists.isNotEmpty()

    val hasAnyTarget: Boolean
        get() = hasPodcast || hasAlbum || hasArtists
}

/**
 * Pure resolver extracting navigable Podcast / Album and deduplicated Artist targets for [NowPlayingGoToSheet].
 */
internal fun resolveGoToTargets(song: Song?): GoToSheetTargets {
    if (song == null) {
        return GoToSheetTargets(
            serverId = null,
            albumId = null,
            albumTitle = null,
            coverArtId = null,
            artists = emptyList(),
        )
    }
    val podcastMeta = song.podcastEpisodeMeta
    val distinctArtists = song.effectiveArtists.distinctBy { it.id }
    if (podcastMeta != null) {
        val podcastId = podcastMeta.podcastId.takeIf { it.isNotBlank() }
            ?: song.albumId?.takeIf { it.isNotBlank() }
        val podcastTitle = podcastMeta.podcastTitle.takeIf { it.isNotBlank() }
            ?: song.albumTitle?.takeIf { it.isNotBlank() }
        return GoToSheetTargets(
            serverId = song.serverId,
            albumId = null,
            albumTitle = null,
            coverArtId = song.coverArtId?.takeIf { it.isNotBlank() },
            artists = distinctArtists,
            podcastId = podcastId,
            podcastTitle = podcastTitle,
        )
    }
    val albumId = song.albumId?.takeIf { it.isNotBlank() }
    val albumTitle = song.albumTitle?.takeIf { it.isNotBlank() }
    return GoToSheetTargets(
        serverId = song.serverId,
        albumId = albumId,
        albumTitle = albumTitle,
        coverArtId = song.coverArtId?.takeIf { it.isNotBlank() },
        artists = distinctArtists,
    )
}

internal fun buildFallbackPodcastSummary(
    song: Song?,
    serverId: ServerId,
    podcastId: String,
): Podcast? {
    if (song == null || podcastId.isBlank() || song.serverId != serverId) return null
    val meta = song.podcastEpisodeMeta ?: return null
    val title = meta.podcastTitle.trim().ifBlank { song.albumTitle?.trim().orEmpty() }
        .ifBlank { return null }
    return Podcast(
        id = podcastId,
        title = title,
        host = song.displayArtist,
        coverArt = song.coverArtId,
        serverId = serverId,
    )
}

/**
 * Builds a frame-0 fallback [Album] summary from the currently playing [Song] when pre-warming a
 * cross-album Go-To destination so the incoming album sheet never renders a blank frame before
 * Room/network detail loads.
 */
internal fun buildFallbackAlbumSummary(
    song: Song?,
    serverId: ServerId,
    albumId: String,
): Album? {
    if (song == null || albumId.isBlank()) return null
    if (song.serverId != serverId || song.albumId != albumId) return null
    val title = song.albumTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val displayArtist = song.displayAlbumArtist?.trim()?.takeIf { it.isNotEmpty() }
        ?: song.displayArtist
    return Album(
        id = albumId,
        serverId = serverId,
        title = title,
        displayArtist = displayArtist,
        artistId = song.artistId,
        artists = song.artists,
        albumArtists = song.albumArtists,
        coverArtId = song.coverArtId,
        year = song.year,
        genres = song.genres,
        musicFolderId = song.musicFolderId,
    )
}

@Immutable
internal data class GoToTransitionPlan(
    val commitImmediately: Boolean,
    val routePushDelayMs: Long,
)

/**
 * Single-shot, server-guarded two-phase gate for Now Playing Go-To transitions:
 * - Phase 1 (`prepare`) executes synchronously at `t = 0ms` to warm ONLY the destination route's
 *   isolated detail cache while the outgoing page remains visually frozen underneath the collapsing
 *   player sheet.
 * - Phase 2 (`commit`) executes at most once after the collapse overlap delay (or upon collapse
 *   unmount), and is automatically dropped if superseded or if the active server changed.
 */
internal class GoToTransitionGate {
    private var generation: Long = 0L
    private var pendingToken: Long = -1L
    private var pendingServerId: ServerId? = null
    private var pendingCommit: (() -> Unit)? = null

    val hasPendingCommit: Boolean
        get() = pendingCommit != null

    fun schedule(
        targetServerId: ServerId,
        prepare: () -> Unit,
        commit: () -> Unit,
    ): Long {
        val token = ++generation
        pendingToken = token
        pendingServerId = targetServerId
        pendingCommit = commit
        prepare()
        return token
    }

    fun commitIfPending(token: Long, activeServerId: ServerId?): Boolean {
        val action = pendingCommit ?: return false
        if (token != pendingToken) return false
        pendingCommit = null
        pendingToken = -1L
        val targetServer = pendingServerId
        pendingServerId = null
        if (activeServerId == null || activeServerId != targetServer) {
            return false
        }
        action()
        return true
    }

    fun flushOnCollapseComplete(activeServerId: ServerId?): Boolean {
        val token = pendingToken
        if (token < 0L) return false
        return commitIfPending(token = token, activeServerId = activeServerId)
    }

    fun cancel() {
        generation += 1L
        pendingToken = -1L
        pendingServerId = null
        pendingCommit = null
    }
}

@Immutable
internal data class GoToPopoverPlacement(
    val offsetX: Float,
    val offsetY: Float,
    val placedAbove: Boolean,
)

/**
 * Pure placement & timing math for the inline anchored Go-To glass popover.
 */
@Immutable
internal object GoToPopoverMath {
    const val OPEN_DURATION_MS: Int = 240
    const val DISMISS_DURATION_MS: Int = 150
    const val NAV_QUICK_FADE_DURATION_MS: Int = 115
    const val ROUTE_PUSH_OVERLAP_DELAY_MS: Long = 250L

    const val OPEN_INITIAL_SCALE: Float = 0.74f
    const val DISMISS_FINAL_SCALE: Float = 0.88f
    const val NAV_QUICK_FADE_SCALE: Float = 0.92f

    val OpenEasing: CubicBezierEasing = CubicBezierEasing(0.18f, 1.0f, 0.30f, 1.0f)
    val CloseEasing: CubicBezierEasing = CubicBezierEasing(0.32f, 0.0f, 0.24f, 1.0f)

    fun computeTransitionPlan(
        motionDurationScale: Float,
        systemAnimatorScale: Float,
        slowMotionFactor: Float,
    ): GoToTransitionPlan {
        if (motionDurationScale <= 0f || systemAnimatorScale <= 0f) {
            return GoToTransitionPlan(
                commitImmediately = true,
                routePushDelayMs = 0L,
            )
        }
        val safeSlowFactor = if (slowMotionFactor.isFinite()) {
            slowMotionFactor.coerceIn(0.2f, 2f)
        } else {
            1f
        }
        val overlapMs = (ROUTE_PUSH_OVERLAP_DELAY_MS / safeSlowFactor)
            .roundToLong()
            .coerceIn(60L, 900L)
        return GoToTransitionPlan(
            commitImmediately = false,
            routePushDelayMs = overlapMs,
        )
    }

    fun computePlacement(
        anchorBoundsInContainer: Rect?,
        popoverWidthPx: Float,
        popoverHeightPx: Float,
        containerWidthPx: Float,
        containerHeightPx: Float,
        edgeMarginPx: Float,
        gapPx: Float,
        topSafeInsetPx: Float,
        bottomSafeInsetPx: Float,
    ): GoToPopoverPlacement {
        val maxX = (containerWidthPx - popoverWidthPx - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val maxY = (containerHeightPx - bottomSafeInsetPx - popoverHeightPx).coerceAtLeast(topSafeInsetPx)

        if (anchorBoundsInContainer == null) {
            val fallbackY = (containerHeightPx * 0.56f - popoverHeightPx).coerceIn(topSafeInsetPx, maxY)
            return GoToPopoverPlacement(
                offsetX = edgeMarginPx.coerceIn(0f, maxX),
                offsetY = fallbackY,
                placedAbove = true,
            )
        }

        val alignedLeft = anchorBoundsInContainer.left.coerceIn(edgeMarginPx, maxX)
        val aboveTop = anchorBoundsInContainer.top - gapPx - popoverHeightPx
        return if (aboveTop >= topSafeInsetPx) {
            GoToPopoverPlacement(
                offsetX = alignedLeft,
                offsetY = aboveTop.coerceAtMost(maxY),
                placedAbove = true,
            )
        } else {
            val belowTop = (anchorBoundsInContainer.bottom + gapPx).coerceIn(topSafeInsetPx, maxY)
            GoToPopoverPlacement(
                offsetX = alignedLeft,
                offsetY = belowTop,
                placedAbove = false,
            )
        }
    }
}

internal const val NOW_PLAYING_GOTO_MENU_WIDTH_DP: Float = 224f
internal const val NOW_PLAYING_GOTO_MENU_CORNER_RADIUS_DP: Float = 28f
internal const val NOW_PLAYING_GOTO_MENU_ANCHOR_GAP_DP: Float = 8f
internal const val NOW_PLAYING_GOTO_PANEL_TEST_TAG: String = "now_playing_goto_sheet"
internal const val NOW_PLAYING_CONTROLS_GOTO_ANCHOR_ID: String = "now_playing_controls_goto"
internal const val NOW_PLAYING_COMPACT_GOTO_ANCHOR_ID: String = "now_playing_compact_goto"
internal const val NOW_PLAYING_GOTO_ALBUM_ACTION_ID: String = "goto_album"
internal const val NOW_PLAYING_GOTO_PODCAST_ACTION_ID: String = "goto_podcast"
internal const val NOW_PLAYING_GOTO_ARTIST_ACTION_PREFIX: String = "goto_artist_"
internal const val NOW_PLAYING_GOTO_TEXT_PRESSED_ALPHA: Float = 0.55f
internal const val NOW_PLAYING_GOTO_TEXT_PRESSED_SCALE: Float = 0.98f

/**
 * Builds unified [AmContextMenuAction] rows for the Now Playing title/artist Go-To popover.
 */
internal fun buildNowPlayingGoToActions(
    song: Song,
    context: Context? = null,
    goToPodcastLabel: String = context?.getString(R.string.player_goto_podcast) ?: "Go to Podcast",
    goToAlbumLabel: String = context?.getString(R.string.player_goto_album) ?: "Go to Album",
    goToArtistLabel: String = context?.getString(R.string.player_goto_artist) ?: "Go to Artist",
): ImmutableList<AmContextMenuAction> {
    val targets = resolveGoToTargets(song)
    val items = ArrayList<AmContextMenuAction>(1 + targets.artists.size)
    if (targets.hasPodcast) {
        items.add(
            AmContextMenuAction(
                id = NOW_PLAYING_GOTO_PODCAST_ACTION_ID,
                label = goToPodcastLabel,
                subtitle = targets.podcastTitle,
                icon = PluginAndPodcastIcons.PodcastRadioVector,
                groupId = 0,
                testTag = "goto_podcast_item",
            ),
        )
    } else if (targets.hasAlbum) {
        items.add(
            AmContextMenuAction(
                id = NOW_PLAYING_GOTO_ALBUM_ACTION_ID,
                label = goToAlbumLabel,
                subtitle = targets.albumTitle,
                icon = AmIcons.Library,
                groupId = 0,
                testTag = "goto_album_item",
            ),
        )
    }
    if (targets.hasArtists) {
        targets.artists.forEachIndexed { index, artist ->
            val rowTag = if (index == 0) {
                "goto_artist_item"
            } else {
                "goto_artist_item_$index"
            }
            items.add(
                AmContextMenuAction(
                    id = "$NOW_PLAYING_GOTO_ARTIST_ACTION_PREFIX$index",
                    label = goToArtistLabel,
                    subtitle = artist.name,
                    icon = AmIcons.MusicNote,
                    groupId = 0,
                    testTag = rowTag,
                ),
            )
        }
    }
    return items.toImmutableList()
}

/**
 * Presents the Now Playing title/artist Go-To popover through the app's unified `:core:contextmenu`
 * / `:core:liquidmenu` host so it shares the exact Liquid Glass backdrop refraction (including live
 * album artwork refraction via `nowPlayingMenuBackdrop`), jelly droplet bloom physics, sliding
 * highlight pill, elastic rubberband flex, and tap-anchor-to-dismiss behavior.
 *
 * Returns `true` when the song has at least one navigable target and the menu was shown.
 */
internal fun AmContextMenuState.showNowPlayingGoToMenu(
    song: Song,
    anchorBoundsInRoot: Rect?,
    anchorYFraction: Float = 0.45f,
    anchorId: String? = null,
    ambientPalette: ArtworkPalette? = null,
    backdrop: LiquidBackdrop? = null,
    context: Context? = null,
    onGoToAlbum: (ServerId, String) -> Unit,
    onGoToArtist: (ServerId, ArtistRef) -> Unit,
    onGoToPodcast: ((ServerId, String) -> Unit)? = null,
): Boolean {
    val targets = resolveGoToTargets(song)
    if (!targets.hasAnyTarget) return false
    val actions = buildNowPlayingGoToActions(song = song, context = context)
    if (actions.isEmpty()) return false

    show(
        header = null,
        actions = actions,
        anchorYFraction = anchorYFraction,
        anchorBoundsInRoot = anchorBoundsInRoot,
        anchorId = anchorId,
        isDarkSurface = true,
        ambientPalette = ambientPalette,
        backdrop = backdrop,
        preferredWidthDp = NOW_PLAYING_GOTO_MENU_WIDTH_DP,
        cornerRadiusDp = NOW_PLAYING_GOTO_MENU_CORNER_RADIUS_DP,
        anchorGapDp = NOW_PLAYING_GOTO_MENU_ANCHOR_GAP_DP,
        verticalPreference = LiquidMenuVerticalPreference.PREFER_ABOVE,
        hideTriggerSource = false,
        panelTestTag = NOW_PLAYING_GOTO_PANEL_TEST_TAG,
        onAction = { action ->
            val dispatched = dispatchGoToAction(
                actionId = action.id,
                targets = targets,
                onGoToAlbum = onGoToAlbum,
                onGoToArtist = onGoToArtist,
                onGoToPodcast = onGoToPodcast,
            )
            if (dispatched) {
                dismissImmediately()
            }
        },
    )
    return true
}

private fun dispatchGoToAction(
    actionId: String,
    targets: GoToSheetTargets,
    onGoToAlbum: (ServerId, String) -> Unit,
    onGoToArtist: (ServerId, ArtistRef) -> Unit,
    onGoToPodcast: ((ServerId, String) -> Unit)? = null,
): Boolean {
    val srv = targets.serverId ?: return false
    if (actionId == NOW_PLAYING_GOTO_PODCAST_ACTION_ID) {
        val podcastId = targets.podcastId ?: return false
        onGoToPodcast?.invoke(srv, podcastId) ?: return false
        return true
    }
    if (actionId == NOW_PLAYING_GOTO_ALBUM_ACTION_ID) {
        val albumId = targets.albumId ?: return false
        onGoToAlbum(srv, albumId)
        return true
    }
    if (actionId.startsWith(NOW_PLAYING_GOTO_ARTIST_ACTION_PREFIX)) {
        val index = actionId.removePrefix(NOW_PLAYING_GOTO_ARTIST_ACTION_PREFIX).toIntOrNull()
            ?: return false
        val artist = targets.artists.getOrNull(index) ?: return false
        onGoToArtist(srv, artist)
        return true
    }
    return false
}

/**
 * Liquid Glass inline popover anchored directly over the song title/artist capsule in Now Playing,
 * powered by Mochi's [MochiAnchoredMenuOverlay] with Cover-mode morph physics, dual-spring
 * highlight pill, fingertip glow, elastic rubberband flex, and tap-original-anchor-to-dismiss
 * anti-misclick protection.
 *
 * Selecting `前往专辑` or `前往艺人` triggers navigation + sheet collapse immediately (0ms wait)
 * while the menu tears down cleanly in parallel.
 */
@Composable
internal fun NowPlayingGoToSheet(
    song: Song,
    anchorBoundsInRoot: Rect?,
    onGoToAlbum: (ServerId, String) -> Unit,
    onGoToArtist: (ServerId, ArtistRef) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onGoToPodcast: ((ServerId, String) -> Unit)? = null,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    ambientPalette: ArtworkPalette? = null,
    @Suppress("UNUSED_PARAMETER") anchorId: String? = null,
) {
    val context = LocalContext.current
    val targets = remember(song) { resolveGoToTargets(song) }
    val actions = remember(song, context) { buildNowPlayingGoToActions(song = song, context = context) }
    if (actions.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val haptics = rememberAmHaptics()
    val controller = rememberMochiAnchoredMenuController()
    val externalBackdrop = remember(backdrop) {
        backdrop?.let { mochiBackdropFromRaw(it.asRawBackdrop()) { it.backdropEpoch() } }
    }

    var hostVisible by remember { mutableStateOf(false) }
    var hasDismissed by remember { mutableStateOf(false) }
    var immediateDismissEpoch by remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        hostVisible = true
    }

    val beginDismiss: () -> Unit = {
        if (!hasDismissed) {
            hasDismissed = true
            hostVisible = false
        }
    }

    val commitActionById: (String) -> Unit = { actionId ->
        if (!hasDismissed) {
            haptics.tick()
            controller.recordDismiss(anchorBoundsInRoot)
            hasDismissed = true
            hostVisible = false
            immediateDismissEpoch += 1L
            dispatchGoToAction(
                actionId = actionId,
                targets = targets,
                onGoToAlbum = onGoToAlbum,
                onGoToArtist = onGoToArtist,
                onGoToPodcast = onGoToPodcast,
            )
        }
    }

    val resolvedGlassPalette = remember(ambientPalette) {
        ambientPalette?.toLiquidGlassPalette()
    } ?: LocalLiquidGlassPalette.current

    MochiAnchoredMenuOverlay(
        visible = hostVisible,
        onDismissRequest = beginDismiss,
        modifier = modifier,
        anchorBoundsInWindow = anchorBoundsInRoot,
        anchorYFraction = 0.45f,
        openMode = MochiOpenMode.Cover,
        align = MochiAlign.Start,
        anchorGap = 0.dp,
        preferAbove = true,
        panelWidth = NOW_PLAYING_GOTO_MENU_WIDTH_DP.dp,
        maxHeight = 280.dp,
        panelCornerRadius = NOW_PLAYING_GOTO_MENU_CORNER_RADIUS_DP.dp,
        externalBackdrop = externalBackdrop,
        isDarkSurfaceOverride = true,
        controller = controller,
        immediateDismissEpoch = immediateDismissEpoch,
        onCollapseFinished = {
            if (hasDismissed) {
                onDismiss()
            }
        },
        scrimTestTag = "now_playing_goto_scrim",
        panelTestTag = NOW_PLAYING_GOTO_PANEL_TEST_TAG,
    ) {
        val tokens = remember(isDarkSurface, resolvedGlassPalette) {
            resolveAmContextMenuSurfaceTokens(
                isDarkSurface = isDarkSurface,
                glassPalette = resolvedGlassPalette,
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
        ) {
            actions.forEach { action ->
                GoToLiquidMenuRow(
                    action = action,
                    tokens = tokens,
                    onClick = { commitActionById(action.id) },
                )
            }
        }
    }
}

@Composable
private fun GoToLiquidMenuRow(
    action: AmContextMenuAction,
    tokens: AmContextMenuSurfaceTokens,
    onClick: () -> Unit,
) {
    val hasSubtitle = !action.subtitle.isNullOrBlank()
    val rowHeight = if (hasSubtitle) {
        AM_CONTEXT_MENU_TWO_LINE_ROW_HEIGHT_DP.dp
    } else {
        AM_CONTEXT_MENU_SINGLE_ROW_HEIGHT_DP.dp
    }
    val interactionSource = remember(action.id) { MutableInteractionSource() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .height(rowHeight)
            .testTag(action.testTag ?: "context_menu_action_${action.id}")
            .mochiMenuTarget(
                key = action.id,
                enabled = true,
                onSelect = onClick,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = action.icon
        if (icon != null) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(tokens.labelPrimary),
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = action.label,
                style = AmTheme.typography.body.copy(
                    fontSize = 16.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = tokens.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (hasSubtitle) {
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = action.subtitle.orEmpty(),
                    style = AmTheme.typography.subhead.copy(
                        fontSize = 12.5.sp,
                        lineHeight = 15.5.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    color = tokens.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
