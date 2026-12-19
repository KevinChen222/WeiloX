package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSheet
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiListColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.data.HomeSectionKey
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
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

private val HomeEditorCardCorner = 16.dp
private val HomeEditorRowHeight = 52.dp

/**
 * Pure JVM helper for reordering [order] when dragging a Home section from [fromIndex] to [toIndex].
 * Returns `null` when indices are out of bounds or identical.
 */
internal fun reorderHomeSections(
    order: List<HomeSectionKey>,
    fromIndex: Int,
    toIndex: Int,
): List<HomeSectionKey>? {
    if (order.size <= 1) return null
    if (fromIndex !in order.indices || toIndex !in order.indices || fromIndex == toIndex) return null
    val mutable = order.toMutableList()
    val moved = mutable.removeAt(fromIndex)
    mutable.add(toIndex, moved)
    return mutable
}

/**
 * Mochi bottom sheet allowing users to toggle each of the 11 Home screen shelves ON/OFF,
 * drag-to-reorder them at 120Hz (matching Library category editing aesthetics), or reset to defaults.
 */
@Composable
internal fun HomeSectionEditorSheet(
    visible: Boolean,
    sectionOrder: ImmutableList<HomeSectionKey>,
    hiddenSections: ImmutableSet<HomeSectionKey>,
    onToggleSection: (HomeSectionKey) -> Unit,
    onReorderSections: (List<HomeSectionKey>) -> Unit,
    onResetToDefault: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val haptics = rememberAmHaptics()
    val normalizedOrder = remember(sectionOrder) { HomeSectionKey.normalizeOrder(sectionOrder) }
    var workingOrder by remember { mutableStateOf(normalizedOrder.toList()) }
    var pendingCommittedOrder by remember { mutableStateOf<List<HomeSectionKey>?>(null) }

    LaunchedEffect(normalizedOrder, visible) {
        if (pendingCommittedOrder != null && normalizedOrder == pendingCommittedOrder) {
            pendingCommittedOrder = null
        }
        if (pendingCommittedOrder == null) {
            workingOrder = normalizedOrder.toList()
        }
    }

    val currentOnReorder by rememberUpdatedState(onReorderSections)
    val reorderState = rememberMochiReorderState { from, to ->
        val updated = reorderHomeSections(workingOrder, from, to) ?: return@rememberMochiReorderState
        workingOrder = updated
        pendingCommittedOrder = updated
        currentOnReorder(updated)
    }

    val isDefault = remember(workingOrder, hiddenSections) {
        workingOrder == HomeSectionKey.DefaultOrder && hiddenSections == HomeSectionKey.DefaultHidden
    }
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
    val overscroll = rememberMochiOverscrollEffect()

    WeiloMochiSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        detents = listOf(MochiSheetDetent.Large),
        initialDetent = MochiSheetDetent.Large,
        title = stringResource(R.string.home_editor_title),
        modifier = modifier.testTag("home_section_editor_sheet"),
    ) {
        LazyColumn(
            userScrollEnabled = !reorderState.isDragging,
            overscrollEffect = if (reorderState.isDragging) null else overscroll,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .testTag("home_section_editor_list"),
        ) {
            item(key = "home_editor_subtitle") {
                Text(
                    text = stringResource(R.string.home_editor_subtitle),
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            item(key = "home_editor_reorder_card") {
                WeiloMochiListCard(
                    modifier = Modifier.fillMaxWidth(),
                    showDividers = !reorderState.isDragging,
                    animateHeight = false,
                    colors = cardListColors,
                ) {
                    workingOrder.forEachIndexed { index, sectionKey ->
                        key("home_sec_${sectionKey.wireKey}") {
                            val isEnabled = sectionKey !in hiddenSections
                            val isDraggingThis = reorderState.draggingKey == sectionKey
                            val rowDividerModifier = remember {
                                Modifier.mochiListDivider(56.dp)
                            }
                            val rowShape: Shape = remember(index, workingOrder.size) {
                                when {
                                    workingOrder.size == 1 -> AmHardwareShapes.SettingsSectionCard
                                    index == 0 -> ContinuousRoundedRectangle(
                                        topStart = HomeEditorCardCorner,
                                        topEnd = HomeEditorCardCorner,
                                        bottomEnd = 0.dp,
                                        bottomStart = 0.dp,
                                        continuity = MochiContinuity,
                                    )
                                    index == workingOrder.lastIndex -> ContinuousRoundedRectangle(
                                        topStart = 0.dp,
                                        topEnd = 0.dp,
                                        bottomEnd = HomeEditorCardCorner,
                                        bottomStart = HomeEditorCardCorner,
                                        continuity = MochiContinuity,
                                    )
                                    else -> RectangleShape
                                }
                            }
                            HomeSectionEditorRow(
                                sectionKey = sectionKey,
                                icon = sectionKey.vectorIcon(),
                                reorderIcon = hoistedReorderIcon,
                                isEnabled = isEnabled,
                                isDragging = isDraggingThis,
                                checkboxColors = checkboxColors,
                                rowShape = rowShape,
                                modifier = rowDividerModifier.mochiReorderable(
                                    state = reorderState,
                                    key = sectionKey,
                                    index = index,
                                    liftedColor = draggedRowContainerColor,
                                    enabled = true,
                                ),
                                onToggle = {
                                    if (!reorderState.isDragging) {
                                        haptics.tick()
                                        onToggleSection(sectionKey)
                                    }
                                },
                            )
                        }
                    }
                }
            }

            item(key = "home_editor_reset_action") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    WeiloMochiButton(
                        onClick = {
                            haptics.tick()
                            workingOrder = HomeSectionKey.DefaultOrder.toList()
                            pendingCommittedOrder = null
                            onResetToDefault()
                        },
                        enabled = !isDefault,
                        style = MochiButtonStyle.Tonal,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_section_editor_reset"),
                    ) {
                        Text(
                            text = stringResource(R.string.home_editor_reset),
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = if (isDefault) colors.labelTertiary else colors.brandText,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeSectionEditorRow(
    sectionKey: HomeSectionKey,
    icon: ImageVector,
    reorderIcon: ImageVector,
    isEnabled: Boolean,
    isDragging: Boolean,
    checkboxColors: MochiCheckboxColors,
    rowShape: Shape,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val dragShape: Shape = remember { MochiRoundedRectangle(12.dp) }
    val activeShape = if (isDragging) dragShape else rowShape

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(HomeEditorRowHeight)
            .clip(activeShape)
            .weiloTrackRowPressFeedback(
                shape = activeShape,
                interactionSource = interactionSource,
                enabled = !isDragging,
            )
            .testTag("home_editor_row_${sectionKey.wireKey}")
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onToggle,
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MochiCheckbox(
            checked = isEnabled,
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
                    if (isEnabled) colors.brandPrimary else colors.labelTertiary,
                ),
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = stringResource(sectionKey.labelRes),
            style = AmTheme.typography.body,
            color = if (isEnabled) colors.labelPrimary else colors.labelSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .size(width = 36.dp, height = HomeEditorRowHeight)
                .testTag("home_editor_drag_${sectionKey.wireKey}"),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Image(
                painter = rememberVectorPainter(reorderIcon),
                contentDescription = stringResource(R.string.home_editor_drag_a11y),
                colorFilter = ColorFilter.tint(
                    if (isDragging) colors.brandPrimary else colors.labelTertiary,
                ),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun HomeSectionKey.vectorIcon(): ImageVector = when (this) {
    HomeSectionKey.RECENT -> WeiloMochiIcons.musicalNote(selected = false)
    HomeSectionKey.NEWEST -> WeiloMochiIcons.albums(selected = false)
    HomeSectionKey.FREQUENT -> WeiloMochiIcons.heart(selected = false)
    HomeSectionKey.STARRED_ALBUMS -> WeiloMochiIcons.star(selected = false)
    HomeSectionKey.RANDOM_ALBUMS -> WeiloMochiIcons.refresh()
    HomeSectionKey.RANDOM_SONGS -> WeiloMochiIcons.musicalNotes(selected = false)
    HomeSectionKey.RANDOM_ARTISTS -> WeiloMochiIcons.people(selected = false)
    HomeSectionKey.ARTIST_RADIO -> WeiloMochiIcons.musicalNotes(selected = true)
    HomeSectionKey.PLAYLISTS -> WeiloMochiIcons.listView(selected = false)
    HomeSectionKey.GENRES -> WeiloMochiIcons.folder(selected = false)
    HomeSectionKey.STARRED_SONGS -> WeiloMochiIcons.star(selected = true)
}
