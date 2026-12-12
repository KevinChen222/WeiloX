package com.amplayer.navidrome.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger

internal object AmTrackMoreButtonDefaults {
    val TouchTargetSize: Dp = 48.dp
    val IconSize: Dp = 19.dp
    const val DefaultContentDescription: String = "Track menu"
    const val DefaultBloomLiftScale: Float = 1.15f
}

/**
 * Shared trailing `•••` track-row context menu trigger with an accessible `48.dp × 48.dp` touch
 * target, crisp `19.dp` [AmIcons.MoreHorizontal] vector glyph (unaffected by font scaling),
 * merged [Role.Button] accessibility semantics, and [Modifier.liquidMenuTrigger] integration for
 * calibrated press bloom, 110ms vertical scroll yield, press+drag-to-select, and real root-space
 * `anchorBounds` positioning.
 */
@Composable
internal fun AmTrackMoreButton(
    tint: Color,
    onOpenMenu: (anchorYFraction: Float, anchorBoundsInRoot: Rect) -> Unit,
    modifier: Modifier = Modifier,
    anchorId: String? = null,
    testTag: String? = null,
    contentDescription: String = stringResource(R.string.bm_track_menu_a11y),
    onClickLabel: String? = null,
    enabled: Boolean = true,
    isInScrollableContainer: Boolean = true,
    bloomLiftScale: Float = AmTrackMoreButtonDefaults.DefaultBloomLiftScale,
) {
    val view = LocalView.current
    Box(
        modifier = modifier
            .size(AmTrackMoreButtonDefaults.TouchTargetSize)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .liquidMenuTrigger(
                enabled = enabled,
                isInScrollableContainer = isInScrollableContainer,
                bloomShape = CircleShape,
                bloomLiftScale = bloomLiftScale,
                anchorId = anchorId,
                accessibilityActionLabel = onClickLabel,
                onOpen = { bounds ->
                    val rootHeight = view.height.coerceAtLeast(1).toFloat()
                    val anchorYFraction = if (bounds.isEmpty || !bounds.center.y.isFinite()) {
                        0.5f
                    } else {
                        (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                    }
                    onOpenMenu(anchorYFraction, bounds)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = rememberVectorPainter(AmIcons.MoreHorizontal),
            contentDescription = null,
            colorFilter = ColorFilter.tint(tint),
            modifier = Modifier.size(AmTrackMoreButtonDefaults.IconSize),
        )
    }
}
