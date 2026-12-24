package com.amplayer.navidrome.ui.artist.ios27

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.ui.ARTIST_DETAIL_MORE_ANCHOR_ID
import com.amplayer.navidrome.ui.DetailCornerActionCapsule
import com.amplayer.navidrome.ui.DetailCornerChromeMetrics
import com.amplayer.navidrome.ui.DetailCornerGlassSpec
import com.amplayer.navidrome.ui.DetailCornerMoreButton
import com.amplayer.navidrome.ui.DrawPhaseTintedVectorIcon

internal val IOS27_TOP_BAR_HORIZONTAL_INSET: Dp = 16.dp

/**
 * Trailing iOS 27 artist top-bar controls (`[Share | More]` or standalone `[More]`) rendered
 * inside the hoisted [com.amplayer.navidrome.ui.artist.ArtistSharedTopChrome] with draw-phase
 * continuous glass and icon tinting.
 */
@Composable
internal fun ArtistIos27TrailingTopActions(
    showShareButton: Boolean,
    interactive: Boolean,
    staticSpec: DetailCornerGlassSpec,
    liveSpecProvider: () -> DetailCornerGlassSpec,
    backdrop: LiquidBackdrop?,
    canSampleBackdrop: () -> Boolean,
    shareIcon: ImageVector,
    shareLabel: String,
    moreDescription: String,
    onShareAction: (() -> Unit)?,
    onOpenMoreMenu: (Rect) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    var moreAnchorBounds by remember { mutableStateOf<Rect?>(null) }
    val gatedOpenMore: (Rect) -> Unit = { bounds ->
        if (interactive) onOpenMoreMenu(bounds)
    }

    Box(modifier = modifier) {
        if (showShareButton && onShareAction != null) {
            DetailCornerActionCapsule(
                spec = staticSpec,
                backdrop = backdrop,
                canSampleBackdrop = canSampleBackdrop,
                liveSpecProvider = liveSpecProvider,
                primaryActionContentDescription = shareLabel,
                primaryActionTestTag = "artist_detail_share",
                primaryActionEnabled = interactive,
                onPrimaryActionClick = { if (interactive) onShareAction() },
                moreAnchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                moreTestTag = "artist_detail_more",
                moreIconTint = staticSpec.iconTint,
                onOpenMoreMenu = gatedOpenMore,
            ) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .then(
                            if (interactive) {
                                Modifier.automationTarget(
                                    id = "library.artist.detail.share",
                                    type = AutomationTargetType.BUTTON,
                                    label = shareLabel,
                                    enabled = true,
                                    onClick = onShareAction,
                                )
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    DrawPhaseTintedVectorIcon(
                        vector = shareIcon,
                        tintProvider = { liveSpecProvider().iconTint },
                        modifier = Modifier
                            .offset(x = (-1).dp)
                            .size(21.dp),
                    )
                }
            }
            if (interactive) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .size(
                            width = DetailCornerChromeMetrics.PillSlotWidth,
                            height = DetailCornerChromeMetrics.ControlHeight,
                        )
                        .onGloballyPositioned { coords ->
                            if (coords.isAttached) moreAnchorBounds = coords.boundsInRoot()
                        }
                        .automationTarget(
                            id = "library.artist.detail.more",
                            type = AutomationTargetType.BUTTON,
                            label = moreDescription,
                            onClick = {
                                val fallbackBounds = Rect(0f, 0f, view.width.toFloat(), 120f)
                                gatedOpenMore(moreAnchorBounds ?: fallbackBounds)
                            },
                        ),
                )
            }
        } else {
            DetailCornerMoreButton(
                spec = staticSpec,
                iconTint = staticSpec.iconTint,
                backdrop = backdrop,
                anchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                contentDescription = moreDescription,
                testTag = "artist_detail_more",
                enabled = interactive,
                canSampleBackdrop = canSampleBackdrop,
                liveSpecProvider = liveSpecProvider,
                onOpenMenu = { _, bounds -> gatedOpenMore(bounds) },
                modifier = Modifier
                    .onGloballyPositioned { coords ->
                        if (coords.isAttached) moreAnchorBounds = coords.boundsInRoot()
                    }
                    .then(
                        if (interactive) {
                            Modifier.automationTarget(
                                id = "library.artist.detail.more",
                                type = AutomationTargetType.BUTTON,
                                label = moreDescription,
                                onClick = {
                                    val fallbackBounds = Rect(0f, 0f, view.width.toFloat(), 120f)
                                    gatedOpenMore(moreAnchorBounds ?: fallbackBounds)
                                },
                            )
                        } else {
                            Modifier
                        },
                    ),
            )
        }
    }
}
