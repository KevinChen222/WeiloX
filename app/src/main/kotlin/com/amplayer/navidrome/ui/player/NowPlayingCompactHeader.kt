package com.amplayer.navidrome.ui.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.util.lerp
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import ui.feice.mochi.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.automation.ui.uiAutomationTarget
import com.amplayer.navidrome.core.designsystem.components.AmFadingMarqueeText
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberFavoritePopScale
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.components.liquidGlassSurface
import com.amplayer.navidrome.core.liquidglass.components.liquidInteractiveGlass
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerContentRevealProvider
import com.amplayer.navidrome.core.miniplayer.LocalMiniPlayerHeroArtworkVisibleProvider
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.PlayerSheetMotionMath
import java.util.Locale

internal val NOW_PLAYING_ARTWORK_HORIZONTAL_PADDING = 22.dp
internal val NOW_PLAYING_HORIZONTAL_PADDING = 28.dp
internal val NOW_PLAYING_CIRCLE_BUTTON_SIZE = 32.dp
internal val NOW_PLAYING_CIRCLE_BUTTON_GAP = 14.dp

/**
 * Identity face recipe for circular Now Playing artwork pills (`★` Favorite and `•••` More).
 * Preserves blur and lens refraction while preventing Glasmio face blackpoint/white-veil lift from
 * brightening idle buttons when the internal fluid backdrop activates in Lyrics, Queue, or Wide views.
 */
internal val NOW_PLAYING_CIRCULAR_PILL_FACE_RECIPE: LiquidGlassFaceRecipe =
    LiquidGlassFaceRecipe.Disabled

/**
 * Compact `58dp` MeiloX-style top header shared by Queue and Live Lyrics views
 * inside the full-screen Now Playing sheet. Reports its artwork bounds for single-cover morphing.
 */
@Composable
internal fun NowPlayingCompactHeader(
    currentSong: Song?,
    isStarred: Boolean,
    onReturnToControls: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenMore: (Rect, String) -> Unit,
    modifier: Modifier = Modifier,
    onLongPressFavorite: ((Rect?) -> Unit)? = null,
    onOpenGoToSheet: (() -> Unit)? = null,
    onOpenGoToMenu: ((Rect, String) -> Unit)? = null,
    goToMenuAnchorId: String = NOW_PLAYING_COMPACT_GOTO_ANCHOR_ID,
    onGoToAnchorBoundsChanged: ((Rect) -> Unit)? = null,
    hideArtworkForMorphProvider: () -> Boolean = { false },
    onArtworkBoundsChanged: ((Rect) -> Unit)? = null,
    expandProgress: () -> Float = { 1f },
    rootCoordinatesProvider: (() -> LayoutCoordinates?)? = null,
) {
    val haptics = rememberAmHaptics()
    val favoriteScale = rememberFavoritePopScale(isFavorite = isStarred, trackKey = currentSong?.id)
    val revealProvider = LocalMiniPlayerContentRevealProvider.current
    val heroArtworkVisibleProvider = LocalMiniPlayerHeroArtworkVisibleProvider.current

    Row(
        modifier = modifier.fillMaxWidth().testTag("now_playing_compact_header")
            .uiAutomationTarget(PLAYER_SUBVIEW_HEADER_CURRENT_TARGET_ID, "card", currentSong?.title, currentSong?.id, enabled = currentSong != null, onClick = onReturnToControls)
            .clickable(remember { MutableInteractionSource() }, null, onClick = onReturnToControls).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AmCoverArtwork(
            request = currentSong?.let { SubsonicCoverRequest.from(it, CoverArtTier.THUMBNAIL_240) },
            contentDescription = currentSong?.title,
            shape = AmShapes.ArtworkQueue,
            borderColor = Color.White.copy(alpha = 0.14f),
            modifier = Modifier
                .size(58.dp)
                .onGloballyPositioned { coords ->
                    val steadyRect = computeSteadyStateBoundsInRoot(
                        targetCoords = coords,
                        containerRootCoords = rootCoordinatesProvider?.invoke(),
                        expandProgress = expandProgress(),
                    )
                    if (steadyRect != null) {
                        onArtworkBoundsChanged?.invoke(steadyRect)
                    }
                }
                .graphicsLayer {
                    val visibleForSheet = heroArtworkVisibleProvider?.invoke()
                        ?: PlayerSheetMotionMath.isHeroArtworkVisible(
                            progress = expandProgress(),
                            hideForSubViewMorph = false,
                        )
                    alpha = if (hideArtworkForMorphProvider() || !visibleForSheet) 0f else 1f
                },
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .graphicsLayer {
                    val t1 = computeRevealStage1(revealProvider())
                    alpha = PlayerSheetMotionMath.smoothstep(t1)
                    translationY = (1f - PlayerSheetMotionMath.easeOutCubic(t1)) * 14.dp.toPx()
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val hasGoToTargets = remember(currentSong) {
                resolveGoToTargets(currentSong).hasAnyTarget
            }
            val canOpenGoTo = hasGoToTargets && (onOpenGoToMenu != null || onOpenGoToSheet != null)
            val goToDesc = stringResource(R.string.player_a11y_go_to_album_or_artist)
            val notPlayingLabel = stringResource(R.string.player_not_playing)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .onGloballyPositioned { coords ->
                        if (coords.isAttached && coords.size.width > 0 && coords.size.height > 0) {
                            onGoToAnchorBoundsChanged?.invoke(coords.boundsInRoot())
                        }
                    }
                    .then(
                        if (canOpenGoTo) {
                            Modifier
                                .semantics {
                                    role = Role.Button
                                    contentDescription = goToDesc
                                }
                                .liquidMenuTrigger(
                                    enabled = true,
                                    isInScrollableContainer = false,
                                    drawBuiltInBloom = false,
                                    bloomLiftScale = NOW_PLAYING_GOTO_TEXT_PRESSED_SCALE,
                                    pressedAlpha = NOW_PLAYING_GOTO_TEXT_PRESSED_ALPHA,
                                    pressTransformOrigin = TransformOrigin(0f, 0.5f),
                                    anchorId = goToMenuAnchorId,
                                    onOpen = { bounds ->
                                        if (onOpenGoToMenu != null) {
                                            onOpenGoToMenu(bounds, goToMenuAnchorId)
                                        } else {
                                            onOpenGoToSheet?.invoke()
                                        }
                                    },
                                )
                        } else {
                            Modifier
                        },
                    ),
            ) {
                AmFadingMarqueeText(
                    text = currentSong?.title ?: notPlayingLabel,
                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    edgeFadeWidth = 12.dp,
                )
                AmFadingMarqueeText(
                    text = currentSong?.displayArtist ?: "",
                    style = AmTheme.typography.subhead.copy(
                        fontWeight = NOW_PLAYING_ARTIST_FONT_WEIGHT,
                    ),
                    color = Color.White.copy(alpha = 0.72f),
                    edgeFadeWidth = 12.dp,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NOW_PLAYING_CIRCLE_BUTTON_GAP),
            ) {
                var favoriteButtonRect by remember { mutableStateOf<Rect?>(null) }
                CircularArtworkPillButton(
                    icon = WeiloMochiIcons.star(selected = isStarred),
                    contentDescription = stringResource(
                        if (isStarred) R.string.player_a11y_unfavorite else R.string.player_a11y_favorite,
                    ),
                    tint = if (isStarred) Color.White else Color.White.copy(alpha = 0.92f),
                    activeBg = isStarred,
                    extraScaleProvider = favoriteScale,
                    testTag = "now_playing_compact_favorite",
                    onClick = {
                        haptics.tick()
                        onToggleFavorite()
                    },
                    onLongPress = onLongPressFavorite?.let { openRating ->
                        {
                            haptics.longPress()
                            openRating(favoriteButtonRect)
                        }
                    },
                    onBoundsChanged = if (onLongPressFavorite != null) {
                        { rect -> favoriteButtonRect = rect }
                    } else {
                        null
                    },
                )
                CircularArtworkMenuTriggerButton(
                    contentDescription = stringResource(R.string.player_a11y_more),
                    testTag = "now_playing_compact_more",
                    anchorId = "now_playing_compact_more",
                    enabled = currentSong != null,
                    onOpenMenu = onOpenMore,
                )
            }
        }
    }
}

/**
 * Circular translucent Liquid Glass `...` trigger on Now Playing (portrait controls, wide
 * controls, and compact header). Uses [Modifier.liquidMenuTrigger] directly with no competing
 * `clickable` or `liquidButtonGesture` so calibrated press bloom, press+drag open, continuous
 * drag-select, quick-tap open, and trigger handoff hiding all work cleanly with exact root-space
 * anchor bounds.
 */
@Composable
internal fun CircularArtworkMenuTriggerButton(
    contentDescription: String,
    testTag: String,
    anchorId: String = testTag,
    enabled: Boolean = true,
    onOpenMenu: (Rect, String) -> Unit,
) {
    val onArtworkBlur = LocalLiquidGlassTuning.current.optics.onArtworkButton.blurRadius
    val menuTargetId = if (testTag == "now_playing_compact_more") PLAYER_SUBVIEW_HEADER_MORE_TARGET_ID else "player.more"
    var triggerBounds by remember { mutableStateOf(Rect.Zero) }
    Box(
        modifier = Modifier.size(NOW_PLAYING_CIRCLE_BUTTON_SIZE).testTag(testTag)
            .onGloballyPositioned { if (it.isAttached) triggerBounds = it.boundsInRoot() }
            .automationTarget(menuTargetId, AutomationTargetType.BUTTON, label = contentDescription, enabled = enabled, onClick = { if (enabled) onOpenMenu(triggerBounds, anchorId) })
            .semantics { role = Role.Button; this.contentDescription = contentDescription }
            .liquidMenuTrigger(enabled = enabled, isInScrollableContainer = false, bloomShape = CircleShape, bloomLiftScale = 1.15f, anchorId = anchorId, onOpen = { bounds -> onOpenMenu(bounds, anchorId) })
            .liquidGlassSurface(shape = CircleShape, blurRadius = onArtworkBlur, tintColor = Color.White.copy(alpha = 0.14f), showBorder = false, refractionHeight = 6.dp, refractionAmount = 12.dp, dynamicRole = null, faceRecipeOverride = NOW_PLAYING_CIRCULAR_PILL_FACE_RECIPE),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = rememberVectorPainter(NowPlayingIcons.MoreHorizontal),
            contentDescription = null,
            colorFilter = ColorFilter.tint(Color.White),
            modifier = Modifier.size(19.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CircularArtworkPillButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    activeBg: Boolean,
    testTag: String,
    onClick: () -> Unit,
    extraScaleProvider: (() -> Float)? = null,
    onLongPress: (() -> Unit)? = null,
    onBoundsChanged: ((Rect) -> Unit)? = null,
) {
    val onArtworkBlur = LocalLiquidGlassTuning.current.optics.onArtworkButton.blurRadius
    val boundsModifier = if (onBoundsChanged != null) {
        Modifier.onGloballyPositioned { coords ->
            if (coords.isAttached && coords.size.width > 0 && coords.size.height > 0) {
                onBoundsChanged(coords.boundsInRoot())
            }
        }
    } else {
        Modifier
    }
    val interactionModifier = if (onLongPress != null) {
        val interactionSource = remember { MutableInteractionSource() }
        val isPressed by interactionSource.collectIsPressedAsState()
        val pressScale by animateFloatAsState(
            targetValue = if (isPressed) 0.92f else 1f,
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
            label = "np_pill_press_scale",
        )
        Modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .semantics {
                this.contentDescription = contentDescription
            }
            .clip(CircleShape)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = onClick,
                onLongClick = onLongPress,
            )
    } else {
        Modifier.liquidInteractiveGlass(
            onClick = onClick,
            shape = CircleShape,
            allowVerticalScrollYield = false,
            role = Role.Button,
            highlightColor = Color.White,
            isLightSurface = false,
            contentDescription = contentDescription,
        )
    }
    val favAutoMod = if (testTag == "now_playing_favorite" || testTag == "now_playing_compact_favorite") {
        Modifier.automationTarget("player.favorite", AutomationTargetType.SWITCH, label = contentDescription, checked = activeBg, onClick = onClick, onLongClick = onLongPress)
    } else Modifier
    Box(
        modifier = Modifier.size(NOW_PLAYING_CIRCLE_BUTTON_SIZE).then(boundsModifier).then(favAutoMod).testTag(testTag).then(interactionModifier)
            .liquidGlassSurface(shape = CircleShape, blurRadius = onArtworkBlur, tintColor = if (activeBg) Color.White.copy(alpha = 0.26f) else Color.White.copy(alpha = 0.14f), showBorder = false, refractionHeight = 6.dp, refractionAmount = 12.dp, dynamicRole = null, faceRecipeOverride = NOW_PLAYING_CIRCULAR_PILL_FACE_RECIPE),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(tint),
            modifier = Modifier
                .size(19.dp)
                .graphicsLayer {
                    val pop = extraScaleProvider?.invoke() ?: 1f
                    scaleX = pop
                    scaleY = pop
                },
        )
    }
}

/**
 * Bottom player dock Lyrics toggle button:
 * - Inactive: unbacked thick rounded speech-bubble outline with centered double quotes (`24.dp`).
 * - Active: translucent circular backing disc (`37.dp`) with an inverted speech-bubble cutout and
 *   bright solid double quotes, preserving identical physical bubble dimensions across states.
 */
@Composable
internal fun LyricsBottomDockButton(
    active: Boolean,
    testTag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val activeProgress by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 420f),
        label = "np_lyrics_dock_active",
    )

    val lyricsCd = stringResource(R.string.player_a11y_lyrics)
    Box(
        modifier = Modifier.size(44.dp).testTag(testTag)
            .automationTarget("player.lyrics_button", AutomationTargetType.BUTTON, label = lyricsCd, enabled = enabled, selected = active, onClick = onClick)
            .semantics { selected = active }
            .liquidInteractiveGlass(onClick = onClick, shape = CircleShape, enabled = enabled, allowVerticalScrollYield = false, role = Role.Button, highlightColor = Color.White, isLightSurface = false, contentDescription = lyricsCd)
            .clip(CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = rememberVectorPainter(NowPlayingIcons.LyricsBubble),
            contentDescription = null,
            colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.62f)),
            modifier = Modifier
                .size(NowPlayingIcons.LYRICS_INACTIVE_ICON_SIZE_DP.dp)
                .graphicsLayer {
                    alpha = (1f - activeProgress).coerceIn(0f, 1f)
                },
        )
        Image(
            painter = rememberVectorPainter(NowPlayingIcons.LyricsBubbleFilled),
            contentDescription = null,
            colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.78f)),
            modifier = Modifier
                .size(NowPlayingIcons.LYRICS_ACTIVE_ICON_SIZE_DP.dp)
                .graphicsLayer {
                    val p = activeProgress.coerceIn(0f, 1f)
                    alpha = p
                    val s = lerp(0.92f, 1f, p)
                    scaleX = s
                    scaleY = s
                },
        )
    }
}

/**
 * Clean translucent bottom player dock button: stays completely free of white background fill at
 * rest, plays the Liquid Glass press/rebound animation on tap, and signals active state solely via
 * a subtle icon luminance shift (`0.98f` active vs `0.60f` inactive) + accessibility `selected`.
 */
@Composable
internal fun BottomDockIconButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val iconTint by animateColorAsState(if (active) Color.White.copy(alpha = 0.98f) else Color.White.copy(alpha = 0.60f), spring(dampingRatio = 0.85f, stiffness = 420f), label = "np_dock_tint")

    val dockAutoId = when (testTag) {
        "now_playing_extras_btn" -> "player.toolbox"
        "now_playing_queue_btn" -> "player.queue_button"
        else -> null
    }
    Box(
        modifier = modifier.size(44.dp).testTag(testTag)
            .then(if (dockAutoId != null) Modifier.automationTarget(dockAutoId, AutomationTargetType.BUTTON, label = contentDescription, enabled = enabled, selected = active, onClick = onClick) else Modifier)
            .semantics { selected = active }
            .liquidInteractiveGlass(onClick = onClick, shape = CircleShape, enabled = enabled, allowVerticalScrollYield = false, role = Role.Button, highlightColor = Color.White, isLightSurface = false, contentDescription = contentDescription)
            .clip(CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = rememberVectorPainter(icon),
            contentDescription = null,
            colorFilter = ColorFilter.tint(iconTint),
            modifier = Modifier.size(23.dp),
        )
    }
}

@Composable
internal fun WidePanelPill(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
    automationTargetId: String? = null,
) {
    val onArtworkOptics = LocalLiquidGlassTuning.current.optics.onArtworkButton
    val autoMod = if (automationTargetId != null) {
        Modifier.automationTarget(automationTargetId, AutomationTargetType.BUTTON, label = label, selected = selected, onClick = onClick)
    } else Modifier
    LiquidGlassButton(
        onClick = onClick, shape = AmShapes.Pill,
        style = if (selected) LiquidGlassStyle.PROMINENT_LIGHT else LiquidGlassStyle.ON_ARTWORK,
        tintColor = if (selected) Color.White else Color.White.copy(alpha = 0.14f),
        blurRadius = onArtworkOptics.blurRadius, refractionHeight = onArtworkOptics.refractionHeight,
        refractionAmount = onArtworkOptics.refractionAmount, allowVerticalScrollYield = false,
        contentDescription = label, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
        minHeight = 32.dp,
        modifier = Modifier.testTag(testTag).then(autoMod),
    ) {
        Text(
            text = label,
            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
            color = if (selected) Color(0xFF141418) else Color.White,
        )
    }
}

internal fun formatPlayerTime(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%d:%02d", minutes, seconds)
}
