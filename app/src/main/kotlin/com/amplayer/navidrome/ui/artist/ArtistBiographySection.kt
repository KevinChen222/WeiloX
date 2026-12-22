package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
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
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiDialogColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.Text

private const val BIOGRAPHY_BODY_LINES = 3

/**
 * Full-width tinted biography band with a 3-line preview, inline fade-out "More" cue, and optional
 * origin / birth-date metadata rows. Tapping the preview opens [ArtistBiographyDialog].
 */
@Composable
internal fun ArtistBiographySection(
    biography: String?,
    metrics: ArtistLayoutMetrics,
    onOpenFullBiography: () -> Unit,
    modifier: Modifier = Modifier,
    artistName: String? = null,
    origin: String? = null,
    birthDate: String? = null,
) {
    val cleanBio = biography?.trim()?.takeIf { it.isNotEmpty() } ?: return
    val bioBandColor = if (AmTheme.colors.isDark) {
        AmTheme.colors.surfaceElevated.copy(alpha = 0.45f)
    } else {
        Color(0xFFF5F4F8)
    }
    val primaryInk = AmTheme.colors.labelPrimary
    val secondaryInk = AmTheme.colors.labelSecondary
    val cleanName = artistName?.trim()?.takeIf { it.isNotEmpty() }
    val title = cleanName?.let {
        stringResource(R.string.artist_biography_title_format, it)
    } ?: stringResource(R.string.artist_about_section)
    var isTruncated by remember(cleanBio) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(bioBandColor)
            .padding(
                start = metrics.horizontalPadding,
                end = metrics.horizontalPadding,
                top = 24.dp,
                bottom = 28.dp,
            )
            .testTag("artist_biography_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            style = AmTheme.typography.title2.copy(
                fontSize = 21.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = primaryInk,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onOpenFullBiography),
        ) {
            BasicText(
                text = cleanBio,
                style = AmTheme.typography.body.copy(
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    color = primaryInk.copy(alpha = 0.88f),
                ),
                maxLines = BIOGRAPHY_BODY_LINES,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { layout -> isTruncated = layout.hasVisualOverflow },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("artist_biography_body"),
            )
            if (isTruncated) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(Color.Transparent, bioBandColor),
                            ),
                        )
                        .padding(start = 32.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.artist_about_more),
                        style = AmTheme.typography.body.copy(
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = primaryInk,
                        modifier = Modifier.testTag("artist_biography_more_label"),
                    )
                }
            }
        }
        val cleanOrigin = origin?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanOrigin != null) {
            BiographyFactRow(
                label = "Origin",
                value = cleanOrigin,
                primaryInk = primaryInk,
                secondaryInk = secondaryInk,
            )
        }
        val cleanBirthDate = birthDate?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanBirthDate != null) {
            BiographyFactRow(
                label = "Birth date",
                value = cleanBirthDate,
                primaryInk = primaryInk,
                secondaryInk = secondaryInk,
            )
        }
    }
}
@Composable
private fun BiographyFactRow(
    label: String,
    value: String,
    primaryInk: Color,
    secondaryInk: Color,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = AmTheme.typography.caption1.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = secondaryInk,
        )
        Text(
            text = value,
            style = AmTheme.typography.body.copy(
                fontSize = 16.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = primaryInk,
        )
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
    val cleanName = artistName?.trim()?.takeIf { it.isNotEmpty() }
    val dialogTitle = cleanName?.let { name ->
        stringResource(R.string.artist_biography_title_format, name)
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
        colors = weiloMochiDialogColors(amColors = AmTheme.colors),
    ) {
        WeiloMochiDialogScrollContent(maxHeight = 380.dp) {
            Text(
                text = cleanBio,
                style = AmTheme.typography.body.copy(
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                ),
                color = AmTheme.colors.labelPrimary,
                modifier = Modifier.testTag("artist_biography_dialog_body"),
            )
        }
    }
}
