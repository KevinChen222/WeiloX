package com.amplayer.navidrome.core.contextmenu

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.toLiquidGlassPalette
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.effectiveLiquidStiffness
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuAnchor
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuDragSession
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuOverlayHost
import com.amplayer.navidrome.core.liquidmenu.LocalLiquidMenuDragSession
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTarget
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuDragSession
import kotlinx.collections.immutable.ImmutableList

/**
 * Root host rendering the iOS 26 Liquid Glass context menu overlay powered by `:core:liquidmenu`:
 * - Zero full-screen background blur, zero background recede scaling, and zero full-screen dim
 *   scrim — underlying screens remain 100% sharp and un-dimmed.
 * - Provides [LocalAmContextMenuState] and [LocalLiquidMenuDragSession] across both [content] and
 *   [LiquidMenuOverlayHost] so triggers using [Modifier.liquidMenuTrigger] /
 *   [Modifier.amContextMenuAnchorTrigger] hand off press-hold-drag seamlessly into the panel.
 * - Renders a `244.dp` wide, `34.dp` continuous-squircle frosted Liquid Glass panel with a single
 *   unified sliding highlight pill morphing continuously across top quick-action tiles and grouped
 *   vertical rows, plus elastic rubberband overscroll stretch and selection haptics.
 */
@Composable
fun AmContextMenuHost(
    state: AmContextMenuState,
    modifier: Modifier = Modifier,
    isDarkSurface: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val haptics = rememberAmHaptics()
    val dragSession = rememberLiquidMenuDragSession()
    val targetRequest = state.currentRequest
    val immediateDismissEpoch = state.immediateDismissEpoch

    var renderedRequest by remember { mutableStateOf<AmContextMenuRequest?>(null) }
    var lastObservedImmediateDismissEpoch by remember { mutableLongStateOf(immediateDismissEpoch) }
    if (targetRequest != null) {
        renderedRequest = targetRequest
        lastObservedImmediateDismissEpoch = immediateDismissEpoch
    } else if (immediateDismissEpoch != lastObservedImmediateDismissEpoch) {
        lastObservedImmediateDismissEpoch = immediateDismissEpoch
        renderedRequest = null
    }

    DisposableEffect(state) {
        onDispose {
            state.updateOverlayMounted(false)
        }
    }

    val currentHaptics by rememberUpdatedState(haptics)
    LaunchedEffect(targetRequest) {
        if (targetRequest != null) {
            currentHaptics.tick()
        }
    }

    CompositionLocalProvider(
        LocalAmContextMenuState provides state,
        LocalLiquidMenuDragSession provides dragSession,
    ) {
        Box(modifier = modifier.fillMaxSize()) {
            content()

            val active = renderedRequest
            val isVisible = targetRequest != null
            val useDarkCards = active?.isDarkSurface ?: isDarkSurface ?: AmTheme.colors.isDark
            val localGlassPalette = LocalLiquidGlassPalette.current
            val activeGlassPalette = remember(active?.ambientPalette, localGlassPalette) {
                active?.ambientPalette?.toLiquidGlassPalette() ?: localGlassPalette
            }
            val menuBackdrop = active?.backdrop ?: LocalLiquidBackdrop.current
            val anchor = remember(active) {
                active?.toLiquidMenuAnchor() ?: LiquidMenuAnchor(
                    preferredWidthDp = AM_CONTEXT_MENU_WIDTH_DP,
                    cornerRadiusDp = AM_CONTEXT_MENU_CORNER_RADIUS_DP,
                    anchorGapDp = 0f,
                )
            }

            LiquidMenuOverlayHost(
                visible = isVisible,
                anchor = anchor,
                onDismiss = { state.dismiss() },
                onCommitTarget = { targetId ->
                    val expected = renderedRequest ?: state.currentRequest ?: return@LiquidMenuOverlayHost
                    val matched = expected.findActionById(targetId) ?: return@LiquidMenuOverlayHost
                    dispatchAmContextMenuAction(
                        state = state,
                        dragSession = dragSession,
                        expectedRequest = expected,
                        action = matched,
                        onHapticTick = { currentHaptics.tick() },
                    )
                },
                backdrop = menuBackdrop,
                isDarkSurface = useDarkCards,
                ambientPalette = activeGlassPalette,
                dragSession = dragSession,
                immediateDismissEpoch = immediateDismissEpoch,
                onHoveredTargetChanged = { targetId ->
                    if (targetId != null) {
                        currentHaptics.tick()
                    }
                },
                onCollapseFinished = {
                    if (state.currentRequest == null) {
                        renderedRequest = null
                        state.updateOverlayMounted(false)
                    }
                },
                scrimTestTag = "am_context_menu_scrim",
                panelTestTag = active?.panelTestTag ?: "am_context_menu_sheet",
            ) { hostScope ->
                val req = renderedRequest ?: return@LiquidMenuOverlayHost
                val surfaceTokens = remember(hostScope.isDarkSurface, activeGlassPalette) {
                    resolveAmContextMenuSurfaceTokens(
                        isDarkSurface = hostScope.isDarkSurface,
                        glassPalette = activeGlassPalette,
                    )
                }
                val onSelectAction: (AmContextMenuAction) -> Unit = { action ->
                    dispatchAmContextMenuAction(
                        state = state,
                        dragSession = dragSession,
                        expectedRequest = req,
                        action = action,
                        onHapticTick = { currentHaptics.tick() },
                    )
                }
                AmContextMenuPanelContent(
                    request = req,
                    tokens = surfaceTokens,
                    hoveredTargetId = hostScope.hoveredTargetId,
                    onSelect = onSelectAction,
                )
            }
        }
    }
}

/**
 * Interior panel layout mounted inside [LiquidMenuOverlayHost]'s unified target registry,
 * sliding highlight pill, and panel drag surface.
 */
@Composable
private fun AmContextMenuPanelContent(
    request: AmContextMenuRequest,
    tokens: AmContextMenuSurfaceTokens,
    hoveredTargetId: String?,
    onSelect: (AmContextMenuAction) -> Unit,
) {
    val header = request.header?.takeIf { it.title.isNotBlank() }
    val promptTitle = request.promptTitle?.trim()?.takeIf { it.isNotEmpty() }
    val hasQuickActions = request.quickActions.isNotEmpty()
    val hasActions = request.actions.isNotEmpty()

    Column(modifier = Modifier.fillMaxWidth()) {
        if (header != null) {
            ContextMenuCompactHeader(
                header = header,
                tokens = tokens,
            )
            if (promptTitle != null || hasQuickActions || hasActions) {
                ContextMenuInsetDivider(color = tokens.dividerColor)
            }
        }

        if (promptTitle != null) {
            BasicText(
                text = promptTitle,
                style = AmTheme.typography.subhead.copy(
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.labelPrimary.copy(alpha = 0.90f),
                    textAlign = TextAlign.Center,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
            if (hasQuickActions || hasActions) {
                ContextMenuInsetDivider(color = tokens.dividerColor)
            }
        }

        if (hasQuickActions) {
            ContextMenuQuickActionStrip(
                quickActions = request.quickActions,
                tokens = tokens,
                hoveredTargetId = hoveredTargetId,
                onSelect = onSelect,
            )
            if (hasActions) {
                ContextMenuInsetDivider(color = tokens.dividerColor)
            }
        }

        if (hasActions) {
            ContextMenuActionList(
                actions = request.actions,
                tokens = tokens,
                hoveredTargetId = hoveredTargetId,
                hasSectionAbove = header != null || hasQuickActions,
                onSelect = onSelect,
            )
        }
    }
}

@Composable
private fun ContextMenuInsetDivider(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .height(0.5.dp)
            .background(color),
    )
}

@Composable
private fun ContextMenuCompactHeader(
    header: AmContextMenuHeader,
    tokens: AmContextMenuSurfaceTokens,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AmCoverArtwork(
            request = header.coverRequest,
            contentDescription = header.title,
            shape = AmShapes.ArtworkQueue,
            modifier = Modifier.size(40.dp),
            placeholderContent = {
                Image(
                    painter = rememberVectorPainter(AmIcons.MusicNote),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(tokens.labelTertiary),
                    modifier = Modifier.size(18.dp),
                )
            },
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                text = header.title,
                style = AmTheme.typography.headline.copy(
                    fontSize = 14.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.labelPrimary,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (header.subtitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(1.dp))
                BasicText(
                    text = header.subtitle,
                    style = AmTheme.typography.subhead.copy(
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        color = tokens.labelSecondary,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Top 3-column horizontal quick-action strip (`~68.dp` tall tiles with `24.dp` concentric pill
 * targets) sharing the same continuous sliding highlight pill as the vertical action list below.
 */
@Composable
private fun ContextMenuQuickActionStrip(
    quickActions: ImmutableList<AmContextMenuAction>,
    tokens: AmContextMenuSurfaceTokens,
    hoveredTargetId: String?,
    onSelect: (AmContextMenuAction) -> Unit,
) {
    val brandAccent = AmTheme.colors.brandPrimary
    val timeScale = LocalJellyTimeScale.current
    val isTextOnlyRow = quickActions.all { it.icon == null }
    val tileCornerRadius = if (isTextOnlyRow) 20.dp else AM_CONTEXT_MENU_QUICK_TILE_CORNER_RADIUS_DP.dp
    val tileHeight = if (isTextOnlyRow) 46.dp else AM_CONTEXT_MENU_QUICK_TILE_HEIGHT_DP.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("am_context_menu_quick_row")
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(if (isTextOnlyRow) 6.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        quickActions.take(3).forEach { action ->
            val isHovered = hoveredTargetId == action.id
            val hoverScale by animateFloatAsState(
                targetValue = if (isHovered) 1.055f else 1f,
                animationSpec = spring(
                    dampingRatio = 0.85f,
                    stiffness = effectiveLiquidStiffness(520f, timeScale),
                ),
                label = "context_menu_quick_hover_scale",
            )
            val iconTint = resolveActionIconTint(
                action = action,
                tokens = tokens,
                defaultActiveTint = brandAccent,
            )
            val labelTint = when {
                action.isDestructive -> tokens.destructive
                isTextOnlyRow && action.isActive -> action.activeTint ?: brandAccent
                isHovered -> tokens.labelPrimary
                else -> tokens.labelPrimary.copy(alpha = 0.94f)
            }
            val interactionSource = remember(action.id) { MutableInteractionSource() }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(tileHeight)
                    .testTag(action.testTag ?: "context_menu_action_${action.id}")
                    .liquidMenuTarget(
                        id = action.id,
                        cornerRadius = tileCornerRadius,
                    )
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.Button,
                        onClick = { onSelect(action) },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .graphicsLayer {
                            scaleX = hoverScale
                            scaleY = hoverScale
                        }
                        .padding(horizontal = 4.dp),
                ) {
                    if (action.icon != null) {
                        Image(
                            painter = rememberVectorPainter(action.icon),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(iconTint),
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.height(5.dp))
                    }
                    BasicText(
                        text = action.label,
                        style = AmTheme.typography.caption1.copy(
                            fontSize = if (isTextOnlyRow) 15.5.sp else 12.sp,
                            lineHeight = if (isTextOnlyRow) 19.sp else 14.5.sp,
                            color = labelTint,
                            fontWeight = if (isTextOnlyRow) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Grouped vertical action rows inset `8.dp` from panel walls with `12.dp` inner horizontal padding
 * (placing the `20.dp` leading icon center `30.dp` from the panel edge). Inset group hairlines
 * render only when `groupId` changes between adjacent actions.
 */
@Composable
private fun ContextMenuActionList(
    actions: ImmutableList<AmContextMenuAction>,
    tokens: AmContextMenuSurfaceTokens,
    hoveredTargetId: String?,
    hasSectionAbove: Boolean,
    onSelect: (AmContextMenuAction) -> Unit,
) {
    val brandAccent = AmTheme.colors.brandPrimary
    val timeScale = LocalJellyTimeScale.current
    val singleLineHeight = AM_CONTEXT_MENU_SINGLE_ROW_HEIGHT_DP.dp
    val twoLineHeight = AM_CONTEXT_MENU_TWO_LINE_ROW_HEIGHT_DP.dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                top = if (hasSectionAbove) 6.dp else 8.dp,
                bottom = 8.dp,
            ),
    ) {
        actions.forEachIndexed { index, action ->
            if (index > 0 && action.groupId != actions[index - 1].groupId) {
                ContextMenuInsetDivider(
                    color = tokens.dividerColor,
                    modifier = Modifier.padding(vertical = 5.dp),
                )
            }

            val hasSubtitle = !action.subtitle.isNullOrBlank()
            val rowHeight = if (hasSubtitle) twoLineHeight else singleLineHeight
            val isHovered = hoveredTargetId == action.id
            val hoverScale by animateFloatAsState(
                targetValue = if (isHovered) 1.032f else 1f,
                animationSpec = spring(
                    dampingRatio = 0.85f,
                    stiffness = effectiveLiquidStiffness(520f, timeScale),
                ),
                label = "context_menu_row_hover_scale",
            )
            val primaryTint = if (action.isDestructive) tokens.destructive else tokens.labelPrimary
            val iconTint = resolveActionIconTint(
                action = action,
                tokens = tokens,
                defaultActiveTint = brandAccent,
            )
            val secondaryTint = if (action.isDestructive) {
                tokens.destructive.copy(alpha = 0.72f)
            } else {
                tokens.labelSecondary
            }
            val interactionSource = remember(action.id) { MutableInteractionSource() }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .height(rowHeight)
                    .testTag(action.testTag ?: "context_menu_action_${action.id}")
                    .liquidMenuTarget(id = action.id)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.Button,
                        onClick = { onSelect(action) },
                    ),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            scaleX = hoverScale
                            scaleY = hoverScale
                        }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (action.icon != null) {
                        Image(
                            painter = rememberVectorPainter(action.icon),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(iconTint),
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        BasicText(
                            text = action.label,
                            style = AmTheme.typography.body.copy(
                                fontSize = 16.sp,
                                lineHeight = 20.sp,
                                color = primaryTint,
                                fontWeight = if (isHovered) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (hasSubtitle) {
                            Spacer(modifier = Modifier.height(1.dp))
                            BasicText(
                                text = action.subtitle.orEmpty(),
                                style = AmTheme.typography.subhead.copy(
                                    fontSize = 12.5.sp,
                                    lineHeight = 15.5.sp,
                                    color = secondaryTint,
                                    fontWeight = FontWeight.Normal,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (action.showChevron) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Image(
                            painter = rememberVectorPainter(AmIcons.ChevronRight),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(
                                primaryTint.copy(alpha = if (isHovered) 0.94f else 0.56f),
                            ),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
    }
}

internal fun dispatchAmContextMenuAction(
    state: AmContextMenuState,
    dragSession: LiquidMenuDragSession,
    expectedRequest: AmContextMenuRequest?,
    action: AmContextMenuAction,
    onHapticTick: () -> Unit = {},
): Boolean {
    val current = state.currentRequest ?: return false
    if (expectedRequest != null && current !== expectedRequest) return false
    onHapticTick()
    val epochBefore = state.immediateDismissEpoch
    current.onAction(action)
    when {
        state.currentRequest === current -> {
            dragSession.recordDismissedAnchor(
                anchorId = current.anchorId,
                anchorBoundsInRoot = current.anchorBoundsInRoot,
            )
            state.dismiss()
        }

        state.currentRequest == null -> {
            if (state.immediateDismissEpoch != epochBefore) {
                dragSession.notifyImmediateDismiss()
            } else {
                dragSession.recordDismissedAnchor(
                    anchorId = current.anchorId,
                    anchorBoundsInRoot = current.anchorBoundsInRoot,
                )
            }
        }

        else -> {
            // Callback synchronously replaced the menu with a new request (with or without
            // calling dismissImmediately() first): preserve the new menu and its drag session.
        }
    }
    return true
}

internal fun resolveActionIconTint(
    action: AmContextMenuAction,
    tokens: AmContextMenuSurfaceTokens,
    defaultActiveTint: Color,
): Color = when {
    action.isDestructive -> tokens.destructive
    action.isActive -> action.activeTint ?: defaultActiveTint
    else -> tokens.labelPrimary
}

/**
 * Convenience modifier adding iOS-style long-press gesture that automatically captures the item's
 * vertical screen fraction so [AmContextMenuHost] flips intelligently near the bottom edge.
 */
fun Modifier.amContextMenuTrigger(
    onTap: (() -> Unit)? = null,
    onOpenMenu: (anchorYFraction: Float) -> Unit,
    enabled: Boolean = true,
    onTapLabel: String? = null,
    onOpenMenuLabel: String? = null,
): Modifier = composed {
    val view = LocalView.current
    var centerYFraction by remember { mutableFloatStateOf(0.45f) }
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnOpenMenu by rememberUpdatedState(onOpenMenu)

    this
        .onGloballyPositioned { coords ->
            val rootHeight = view.height.coerceAtLeast(1).toFloat()
            val centerY = coords.positionInRoot().y + coords.size.height * 0.5f
            centerYFraction = (centerY / rootHeight).coerceIn(0.05f, 0.95f)
        }
        .semantics {
            if (currentEnabled) {
                if (currentOnTap != null) {
                    onClick(label = onTapLabel) {
                        currentOnTap?.invoke()
                        true
                    }
                }
                onLongClick(label = onOpenMenuLabel) {
                    currentOnOpenMenu(centerYFraction)
                    true
                }
            } else {
                disabled()
            }
        }
        .pointerInput(enabled, onTap, onOpenMenu) {
            if (!enabled) return@pointerInput
            detectTapGestures(
                onTap = onTap?.let { tap -> { tap() } },
                onLongPress = { onOpenMenu(centerYFraction) },
            )
        }
}

/**
 * Anchored Liquid Menu trigger modifier capturing both vertical screen fraction and root-space
 * bounding [Rect] so [AmContextMenuHost] expands directly from the trigger button.
 *
 * When [onTap] is `null` (dedicated `...` menu buttons), delegates directly to
 * [Modifier.liquidMenuTrigger] for press-hold radial glass bloom, lift scaling, vertical drag
 * auto-open, single-tap open, and zero-lift continuous drag selection.
 */
fun Modifier.amContextMenuAnchorTrigger(
    onTap: (() -> Unit)? = null,
    enabled: Boolean = true,
    isInScrollableContainer: Boolean = false,
    bloomShape: Shape = CircleShape,
    bloomLiftScale: Float = 1.12f,
    anchorId: String? = null,
    onTapLabel: String? = null,
    onOpenMenuLabel: String? = null,
    onOpenMenu: (anchorYFraction: Float, anchorBoundsInRoot: Rect) -> Unit,
): Modifier = composed {
    val view = LocalView.current
    if (onTap == null) {
        this.liquidMenuTrigger(
            enabled = enabled,
            isInScrollableContainer = isInScrollableContainer,
            bloomShape = bloomShape,
            bloomLiftScale = bloomLiftScale,
            anchorId = anchorId,
            accessibilityActionLabel = onOpenMenuLabel,
            onOpen = { boundsInRoot ->
                val rootHeight = view.height.coerceAtLeast(1).toFloat()
                val centerYFraction = (boundsInRoot.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                onOpenMenu(centerYFraction, boundsInRoot)
            },
        )
    } else {
        var centerYFraction by remember { mutableFloatStateOf(0.45f) }
        var boundsInRoot by remember { mutableStateOf(Rect.Zero) }
        val currentEnabled by rememberUpdatedState(enabled)
        val currentOnTap by rememberUpdatedState(onTap)
        val currentOnOpenMenu by rememberUpdatedState(onOpenMenu)

        this
            .onGloballyPositioned { coords ->
                val rootHeight = view.height.coerceAtLeast(1).toFloat()
                val rect = coords.boundsInRoot()
                boundsInRoot = rect
                centerYFraction = (rect.center.y / rootHeight).coerceIn(0.05f, 0.95f)
            }
            .semantics {
                if (currentEnabled) {
                    onClick(label = onTapLabel) {
                        currentOnTap()
                        true
                    }
                    onLongClick(label = onOpenMenuLabel) {
                        currentOnOpenMenu(centerYFraction, boundsInRoot)
                        true
                    }
                } else {
                    disabled()
                }
            }
            .pointerInput(enabled, onTap, onOpenMenu) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onTap = { onTap() },
                    onLongPress = { onOpenMenu(centerYFraction, boundsInRoot) },
                )
            }
    }
}
