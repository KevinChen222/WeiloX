package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogScrollContent
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.toHardwareClipShape
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.Text

/**
 * Translucent glass/veil "About Artist" card matching [ArtistLatestReleaseCard], displaying a
 * 4-line truncated sanitized biography with a "More" cue that opens [ArtistBiographyDialog].
 */
@Composable
internal fun ArtistBiographySection(
    biography: String?,
    primaryInk: Color,
    eyebrowInk: Color,
    latestReleaseFill: Color,
    latestReleaseBorder: Color,
    onOpenFullBiography: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cleanBio = biography?.trim()?.takeIf { it.isNotEmpty() } ?: return
    val cardShape = remember { AmShapes.PreviewCard.toHardwareClipShape() }
    val interactionSource = remember { MutableInteractionSource() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = ARTIST_CONTENT_HORIZONTAL_PADDING,
                end = ARTIST_CONTENT_HORIZONTAL_PADDING,
                top = 18.dp,
                bottom = 8.dp,
            )
            .testTag("artist_biography_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.artist_about_section),
            style = AmTheme.typography.title2.copy(
                fontSize = 21.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = primaryInk,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("artist_biography_card")
                .weiloCardPressFeedback(shape = cardShape)
                .clip(cardShape)
                .background(latestReleaseFill, cardShape)
                .border(width = 0.6.dp, color = latestReleaseBorder, shape = cardShape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onOpenFullBiography,
                )
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = cleanBio,
                style = AmTheme.typography.subhead.copy(
                    lineHeight = 21.sp,
                ),
                color = primaryInk.copy(alpha = 0.88f),
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.artist_about_more),
                style = AmTheme.typography.caption1.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
                color = eyebrowInk,
                modifier = Modifier
                    .align(Alignment.End)
                    .testTag("artist_biography_more_label"),
            )
        }
    }
}

/**
 * Full-biography modal dialog hosted outside the LazyColumn / backdrop source layer to prevent
 * item-recycling dismissal or backdrop self-sampling recursion.
 */
@Composable
internal fun ArtistBiographyDialog(
    visible: Boolean,
    artistName: String?,
    biography: String?,
    onDismiss: () -> Unit,
) {
    val cleanBio = biography?.trim().orEmpty()
    val dialogTitle = artistName?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
        stringResource(R.string.artist_about_title_format, name)
    } ?: stringResource(R.string.artist_about_section)

    WeiloMochiDialog(
        visible = visible && cleanBio.isNotEmpty(),
        onDismissRequest = onDismiss,
        title = dialogTitle,
        actions = listOf(
            MochiDialogAction(
                label = stringResource(R.string.artist_about_close),
                onClick = onDismiss,
            ),
        ),
    ) {
        WeiloMochiDialogScrollContent(maxHeight = 380.dp) {
            Text(
                text = cleanBio,
                style = AmTheme.typography.body.copy(
                    lineHeight = 22.sp,
                ),
                color = AmTheme.colors.labelPrimary,
                modifier = Modifier.testTag("artist_biography_dialog_body"),
            )
        }
    }
}
