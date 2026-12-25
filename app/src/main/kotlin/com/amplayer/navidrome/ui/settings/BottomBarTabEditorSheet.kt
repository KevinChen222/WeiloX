package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.components.amTabDestinationIcon
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheet
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiCheckbox
import ui.feice.mochi.basic.MochiCheckboxColors
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import ui.feice.mochi.list.MochiListColors
import ui.feice.mochi.list.mochiListDivider
import ui.feice.mochi.list.mochiReorderable
import ui.feice.mochi.list.rememberMochiReorderState
import ui.feice.mochi.shape.MochiContinuity
import ui.feice.mochi.shape.MochiRoundedRectangle

private val BottomBarEditorCardCorner = 16.dp
private val BottomBarEditorRowHeight = 52.dp

/**
 * Pure JVM helper that toggles [target] inside the pinned extra bottom-bar tab list (`0..2` items).
 * Returns `null` when [target] is not pinnable or the max-2 limit is already reached on add.
 */
internal fun togglePinnedBottomBarTabList(
    current: List<AmTabDestination>,
    target: AmTabDestination,
): List<AmTabDestination>? {
    if (!target.isPinnableExtra) return null
    val sanitized = AmTabDestination.sanitizeExtraPinnedTabs(current).toMutableList()
    return if (target in sanitized) {
        sanitized.remove(target)
        sanitized
    } else if (sanitized.size < AmTabDestination.MAX_EXTRA_PINNED_TABS) {
        sanitized.add(target)
        sanitized
    } else {
        null
    }
}

/**
 * Pure JVM helper that reorders the pinned extra bottom-bar tabs when dragging from [fromIndex]
 * to [toIndex]. Returns `null` if indices are identical or out of bounds.
 */
internal fun reorderPinnedBottomBarTabs(
    current: List<AmTabDestination>,
    fromIndex: Int,
    toIndex: Int,
): List<AmTabDestination>? {
    val sanitized = AmTabDestination.sanitizeExtraPinnedTabs(current)
    if (sanitized.size <= 1) return null
    if (fromIndex !in sanitized.indices || toIndex !in sanitized.indices || fromIndex == toIndex) return null
    val mutable = sanitized.toMutableList()
    val moved = mutable.removeAt(fromIndex)
    mutable.add(toIndex, moved)
    return mutable
}

/**
 * Mochi bottom sheet allowing users to pin up to 2 additional Library tabs onto the left bottom
 * navigation capsule (alongside fixed Home, Library, and the separate right Search circle),
 * reorder pinned tabs by drag, preview the live split-bar layout, or reset to defaults.
 */
@Composable
internal fun BottomBarTabEditorSheet(
    visible: Boolean,
    pinnedTabs: ImmutableList<AmTabDestination>,
    onToggleTab: (AmTabDestination) -> Unit,
    onSetPinnedTabs: (List<AmTabDestination>) -> Unit,
    onResetToDefault: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val haptics = rememberAmHaptics()
    val toastController = LocalWeiloToastController.current
    val sanitizedPinned = remember(pinnedTabs) { AmTabDestination.sanitizeExtraPinnedTabs(pinnedTabs) }
    var workingPinned by remember { mutableStateOf(sanitizedPinned.toList()) }
    var pendingCommitted by remember { mutableStateOf<List<AmTabDestination>?>(null) }

    LaunchedEffect(sanitizedPinned, visible) {
        if (pendingCommitted != null && sanitizedPinned == pendingCommitted) {
            pendingCommitted = null
        }
        if (pendingCommitted == null) {
            workingPinned = sanitizedPinned.toList()
        }
    }

    val currentOnSetPinned by rememberUpdatedState(onSetPinnedTabs)
    val reorderState = rememberMochiReorderState { from, to ->
        val updated = reorderPinnedBottomBarTabs(workingPinned, from, to) ?: return@rememberMochiReorderState
        workingPinned = updated
        pendingCommitted = updated
        currentOnSetPinned(updated)
    }

    val isDefault = workingPinned.isEmpty()
    val isAtMaxLimit = workingPinned.size >= AmTabDestination.MAX_EXTRA_PINNED_TABS
    val previewPrimaryTabs = remember(workingPinned) { AmTabDestination.resolvePrimaryTabs(workingPinned) }
    val limitReachedMessage = stringResource(R.string.bottom_bar_editor_limit_reached)

    val listColors = weiloMochiListColors()
    val cardContainerColor = if (colors.isDark) listColors.container else colors.surfaceCard
    val cardListColors = remember(listColors, cardContainerColor) {
        if (listColors.container == cardContainerColor) {
            listColors
        } else {
            MochiListColors(
                container = cardContainerColor,
                content = listColors.content,
                secondary = listColors.secondary,
                divider = listColors.divider,
                highlight = listColors.highlight,
                accent = listColors.accent,
                destructive = listColors.destructive,
                chevron = listColors.chevron,
            )
        }
    }
    val draggedRowContainerColor = if (colors.isDark) colors.surfaceElevated else colors.bgGroupedPrimary
    val checkboxColors = remember(colors.brandPrimary, colors.onBrandPrimary, colors.labelTertiary) {
        MochiCheckboxColors(
            checked = colors.brandPrimary,
            checkmark = colors.onBrandPrimary,
            ring = colors.labelTertiary,
        )
    }
    val hoistedReorderIcon = WeiloMochiIcons.reorderThree()
    val hoistedRemoveIcon = WeiloMochiIcons.remove()
    val overscroll = rememberMochiOverscrollEffect()
    val listState = rememberLazyListState()
    if (visible) {
        RegisterAutomationOverlay("settings.bottom_bar_editor.sheet", "*", onDismiss, listOf("settings.bottom_bar_editor."))
        RegisterAutomationScrollContainer(containerId = "settings.bottom_bar_editor.sheet", listState = listState)
    }

    WeiloMochiSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        detents = listOf(MochiSheetDetent.Large),
        initialDetent = MochiSheetDetent.Large,
        title = stringResource(R.string.bottom_bar_editor_title),
        modifier = modifier
            .automationTarget("settings.bottom_bar_editor.sheet", AutomationTargetType.DIALOG, interactive = false)
            .testTag("bottom_bar_editor_sheet"),
    ) {
        LazyColumn(
            state = listState,
            userScrollEnabled = !reorderState.isDragging,
            overscrollEffect = if (reorderState.isDragging) null else overscroll,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth().navigationBarsPadding()
                .testTag("bottom_bar_editor_list"),
        ) {
            item(key = "bottom_bar_editor_subtitle") {
                Text(
                    text = stringResource(R.string.bottom_bar_editor_subtitle),
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            item(key = "bottom_bar_editor_preview") {
                BottomBarLivePreviewCard(
                    primaryTabs = previewPrimaryTabs,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            item(key = "bottom_bar_editor_pinned_section") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(
                            R.string.bottom_bar_editor_pinned_section_header,
                            workingPinned.size,
                            AmTabDestination.MAX_EXTRA_PINNED_TABS,
                        ),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.labelSecondary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    if (workingPinned.isEmpty()) {
                        WeiloMochiListCard(
                            modifier = Modifier.fillMaxWidth(),
                            showDividers = false,
                            animateHeight = false,
                            colors = cardListColors,
                        ) {
                            Text(
                                text = stringResource(R.string.bottom_bar_editor_pinned_empty),
                                style = AmTheme.typography.caption1,
                                color = colors.labelSecondary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                            )
                        }
                    } else {
                        WeiloMochiListCard(
                            modifier = Modifier.fillMaxWidth(),
                            showDividers = !reorderState.isDragging,
                            animateHeight = false,
                            colors = cardListColors,
                        ) {
                            workingPinned.forEachIndexed { index, tab ->
                                key("pinned_tab_${tab.wireKey}") {
                                    val isDraggingThis = reorderState.draggingKey == tab
                                    val rowShape = editorCardRowShape(index, workingPinned.size)
                                    val dividerMod = remember { Modifier.mochiListDivider(56.dp) }
                                    PinnedBottomBarOrderRow(
                                        tab = tab,
                                        icon = amTabDestinationIcon(tab, selected = true),
                                        removeIcon = hoistedRemoveIcon,
                                        reorderIcon = hoistedReorderIcon,
                                        canReorder = workingPinned.size > 1,
                                        isDragging = isDraggingThis,
                                        rowShape = rowShape,
                                        onRemove = {
                                            if (!reorderState.isDragging) {
                                                haptics.tick()
                                                val updated = togglePinnedBottomBarTabList(workingPinned, tab)
                                                if (updated != null) {
                                                    workingPinned = updated
                                                    pendingCommitted = updated
                                                    onToggleTab(tab)
                                                }
                                            }
                                        },
                                        modifier = dividerMod.mochiReorderable(
                                            state = reorderState,
                                            key = tab,
                                            index = index,
                                            liftedColor = draggedRowContainerColor,
                                            enabled = workingPinned.size > 1,
                                        ),
                                    )
                                }
                            }
                        }
                        if (workingPinned.size > 1) {
                            Text(
                                text = stringResource(R.string.bottom_bar_editor_pinned_reorder_hint),
                                style = AmTheme.typography.caption1,
                                color = colors.labelSecondary,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                        }
                    }
                }
            }

            item(key = "bottom_bar_editor_available_section") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.bottom_bar_editor_available_section_header),
                        style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.labelSecondary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    WeiloMochiListCard(
                        modifier = Modifier.fillMaxWidth(),
                        showDividers = true,
                        animateHeight = false,
                        colors = cardListColors,
                    ) {
                        val candidates = AmTabDestination.PinnableExtraTabs
                        candidates.forEachIndexed { index, tab ->
                            key("candidate_tab_${tab.wireKey}") {
                                val isPinned = tab in workingPinned
                                val blockedByLimit = isAtMaxLimit && !isPinned
                                val rowShape = editorCardRowShape(index, candidates.size)
                                val dividerMod = remember { Modifier.mochiListDivider(56.dp) }
                                AvailableBottomBarTabRow(
                                    tab = tab,
                                    icon = amTabDestinationIcon(tab, selected = isPinned),
                                    isPinned = isPinned,
                                    blockedByLimit = blockedByLimit,
                                    checkboxColors = checkboxColors,
                                    rowShape = rowShape,
                                    modifier = dividerMod,
                                    onClick = {
                                        if (reorderState.isDragging) return@AvailableBottomBarTabRow
                                        if (blockedByLimit) {
                                            toastController.showInfo(limitReachedMessage)
                                            return@AvailableBottomBarTabRow
                                        }
                                        haptics.tick()
                                        val updated = togglePinnedBottomBarTabList(workingPinned, tab)
                                        if (updated != null) {
                                            workingPinned = updated
                                            pendingCommitted = updated
                                            onToggleTab(tab)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "bottom_bar_editor_reset_action") {
                val resetAction = {
                    haptics.tick()
                    workingPinned = emptyList()
                    pendingCommitted = emptyList()
                    onResetToDefault()
                }
                WeiloMochiButton(
                    onClick = resetAction, enabled = !isDefault, style = MochiButtonStyle.Tonal,
                    modifier = Modifier.fillMaxWidth()
                        .automationTarget("settings.bottom_bar_editor.reset", AutomationTargetType.BUTTON, enabled = !isDefault, onClick = resetAction)
                        .testTag("bottom_bar_editor_reset"),
                ) {
                    Text(
                        text = stringResource(R.string.bottom_bar_editor_reset),
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = if (isDefault) colors.labelTertiary else colors.brandText,
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomBarLivePreviewCard(
    primaryTabs: ImmutableList<AmTabDestination>,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val capsuleBg = if (colors.isDark) colors.surfaceElevated else colors.surfaceCard
    val capsuleBorder = if (colors.isDark) {
        colors.separatorHairline.copy(alpha = 0.55f)
    } else {
        colors.separatorHairline.copy(alpha = 0.40f)
    }
    val activePillBg = if (colors.isDark) {
        colors.labelPrimary.copy(alpha = 0.14f)
    } else {
        colors.labelPrimary.copy(alpha = 0.09f)
    }
    val tabHorizontalPad = when {
        primaryTabs.size <= 2 -> 8.dp
        primaryTabs.size == 3 -> 5.dp
        else -> 3.dp
    }
    val iconSize = when {
        primaryTabs.size <= 2 -> 20.dp
        primaryTabs.size == 3 -> 19.dp
        else -> 18.dp
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.bottom_bar_editor_preview_label),
            style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
            color = colors.labelSecondary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .testTag("bottom_bar_editor_preview_row"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(AmShapes.Pill)
                    .background(capsuleBg, AmShapes.Pill)
                    .border(0.75.dp, capsuleBorder, AmShapes.Pill)
                    .padding(horizontal = 3.5.dp, vertical = 3.5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                primaryTabs.forEachIndexed { index, tab ->
                    val isHome = index == 0
                    val tint = if (isHome) colors.brandPrimary else colors.labelPrimary
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .then(
                                if (isHome) {
                                    Modifier.background(activePillBg, AmShapes.Pill)
                                } else {
                                    Modifier
                                },
                            )
                            .padding(horizontal = tabHorizontalPad, vertical = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Image(
                            painter = rememberVectorPainter(amTabDestinationIcon(tab, selected = true)),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(tint),
                            modifier = Modifier.size(iconSize),
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = stringResource(tab.labelRes),
                            style = AmTheme.typography.caption1.copy(
                                fontSize = 9.sp,
                                lineHeight = 10.5.sp,
                                fontWeight = if (isHome) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = tint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(capsuleBg, CircleShape)
                    .border(0.75.dp, capsuleBorder, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(AmIcons.Search),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelPrimary),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun PinnedBottomBarOrderRow(
    tab: AmTabDestination,
    icon: ImageVector,
    removeIcon: ImageVector,
    reorderIcon: ImageVector,
    canReorder: Boolean,
    isDragging: Boolean,
    rowShape: Shape,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val tabLabel = stringResource(tab.labelRes)
    val removeA11y = stringResource(R.string.bottom_bar_editor_remove_a11y, tabLabel)
    val dragShape: Shape = remember { MochiRoundedRectangle(12.dp) }
    val activeShape = if (isDragging) dragShape else rowShape

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(BottomBarEditorRowHeight)
            .clip(activeShape)
            .testTag("bottom_bar_pinned_row_${tab.wireKey}")
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(colors.brandPrimary.copy(alpha = 0.14f), CircleShape)
                .testTag("bottom_bar_unpin_${tab.wireKey}")
                .semantics {
                    role = Role.Button
                    contentDescription = removeA11y
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onRemove,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(removeIcon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.brandPrimary),
                modifier = Modifier.size(14.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Box(
            modifier = Modifier.size(26.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(colors.brandPrimary),
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = tabLabel,
            style = AmTheme.typography.body,
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (canReorder) {
            Box(
                modifier = Modifier
                    .size(width = 36.dp, height = BottomBarEditorRowHeight)
                    .testTag("bottom_bar_drag_${tab.wireKey}"),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Image(
                    painter = rememberVectorPainter(reorderIcon),
                    contentDescription = stringResource(R.string.bottom_bar_editor_drag_a11y),
                    colorFilter = ColorFilter.tint(
                        if (isDragging) colors.brandPrimary else colors.labelTertiary,
                    ),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun AvailableBottomBarTabRow(
    tab: AmTabDestination,
    icon: ImageVector,
    isPinned: Boolean,
    blockedByLimit: Boolean,
    checkboxColors: MochiCheckboxColors,
    rowShape: Shape,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val interactionSource = remember { MutableInteractionSource() }

    val tabLabel = stringResource(tab.labelRes)
    Row(
        modifier = modifier.fillMaxWidth().height(BottomBarEditorRowHeight).clip(rowShape)
            .weiloTrackRowPressFeedback(shape = rowShape, interactionSource = interactionSource, enabled = !blockedByLimit)
            .graphicsLayer { alpha = if (blockedByLimit) 0.45f else 1f }
            .automationTarget("settings.bottom_bar_editor.tab", AutomationTargetType.SWITCH, label = tabLabel, entryId = tab.wireKey, enabled = !blockedByLimit, checked = isPinned, onClick = onClick)
            .testTag("bottom_bar_candidate_row_${tab.wireKey}")
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MochiCheckbox(
            checked = isPinned,
            onCheckedChange = null,
            colors = checkboxColors,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Box(
            modifier = Modifier.size(26.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(icon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(
                    if (isPinned) colors.brandPrimary else colors.labelTertiary,
                ),
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = stringResource(tab.labelRes),
            style = AmTheme.typography.body,
            color = if (isPinned) colors.labelPrimary else colors.labelSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun editorCardRowShape(index: Int, totalCount: Int): Shape = remember(index, totalCount) {
    when {
        totalCount <= 1 -> AmHardwareShapes.SettingsSectionCard
        index == 0 -> ContinuousRoundedRectangle(
            topStart = BottomBarEditorCardCorner,
            topEnd = BottomBarEditorCardCorner,
            bottomEnd = 0.dp,
            bottomStart = 0.dp,
            continuity = MochiContinuity,
        )
        index == totalCount - 1 -> ContinuousRoundedRectangle(
            topStart = 0.dp,
            topEnd = 0.dp,
            bottomEnd = BottomBarEditorCardCorner,
            bottomStart = BottomBarEditorCardCorner,
            continuity = MochiContinuity,
        )
        else -> RectangleShape
    }
}
