package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialogScrollContent
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiDialogColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.Text

private const val BIOGRAPHY_BODY_LINES = 3

/**
 * Full-width tinted biography band with a 3-line preview, opaque-composited inline fade-out "More"
 * cue, and localized metadata rows (origin, birth date, aliases, region, genres).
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
    aliases: ImmutableList<String> = persistentListOf(),
    region: String? = null,
    genres: ImmutableList<String> = persistentListOf(),
    topSpacing: Dp = metrics.sectionInterGroupGap,
) {
    val cleanBio = biography?.trim()?.takeIf { it.isNotEmpty() }
    val cleanOrigin = origin?.trim()?.takeIf { it.isNotEmpty() }
    val cleanBirthDate = birthDate?.trim()?.takeIf { it.isNotEmpty() }
    val cleanRegion = region?.trim()?.takeIf { it.isNotEmpty() }
    val cleanAliases = remember(aliases) {
        aliases.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.distinct().joinToString(" · ")
            .takeIf { it.isNotEmpty() }
    }
    val cleanGenres = remember(genres) {
        genres.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.distinct().joinToString(" · ")
            .takeIf { it.isNotEmpty() }
    }
    if (
        cleanBio == null &&
        cleanOrigin == null &&
        cleanBirthDate == null &&
        cleanAliases == null &&
        cleanRegion == null &&
        cleanGenres == null
    ) {
        return
    }

    // Composite over bgCanvas so the dark-mode band is strictly opaque; otherwise the horizontal
    // fade behind "More" lets truncated glyphs bleed through.
    val solidBandColor = if (AmTheme.colors.isDark) {
        AmTheme.colors.surfaceElevated.copy(alpha = 0.45f).compositeOver(AmTheme.colors.bgCanvas)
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
            .padding(top = topSpacing)
            .background(solidBandColor)
            .padding(
                start = metrics.horizontalPadding,
                end = metrics.horizontalPadding,
                top = 24.dp,
                bottom = 28.dp,
            )
            .testTag("artist_biography_section")
            .automationTarget(
                id = "library.artist.detail.bio",
                type = AutomationTargetType.SECTION,
                label = title,
                onClick = if (cleanBio != null) onOpenFullBiography else null,
            ),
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
        if (cleanBio != null) {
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
                                    0.0f to Color.Transparent,
                                    0.42f to solidBandColor,
                                    1.0f to solidBandColor,
                                ),
                            )
                            .padding(start = 36.dp),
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
        }
        if (cleanOrigin != null) {
            BiographyFactRow(
                label = stringResource(R.string.artist_bio_origin),
                value = cleanOrigin,
                primaryInk = primaryInk,
                secondaryInk = secondaryInk,
            )
        }
        if (cleanBirthDate != null) {
            BiographyFactRow(
                label = stringResource(R.string.artist_bio_birth_date),
                value = cleanBirthDate,
                primaryInk = primaryInk,
                secondaryInk = secondaryInk,
            )
        }
        if (cleanAliases != null) {
            BiographyFactRow(
                label = stringResource(R.string.artist_bio_aliases),
                value = cleanAliases,
                primaryInk = primaryInk,
                secondaryInk = secondaryInk,
            )
        }
        if (cleanRegion != null && !cleanRegion.equals(cleanOrigin, ignoreCase = true)) {
            BiographyFactRow(
                label = stringResource(R.string.artist_bio_region),
                value = cleanRegion,
                primaryInk = primaryInk,
                secondaryInk = secondaryInk,
            )
        }
        if (cleanGenres != null) {
            BiographyFactRow(
                label = stringResource(R.string.artist_bio_genres),
                value = cleanGenres,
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
    val isDialogVisible = visible && cleanBio.isNotEmpty()
    if (isDialogVisible) {
        RegisterAutomationOverlay("library.artist.detail.bio.dialog", "*", onDismiss, listOf("library.artist.detail.bio.dialog"))
    }
    WeiloMochiDialog(
        visible = isDialogVisible,
        onDismissRequest = onDismiss,
        title = dialogTitle,
        modifier = Modifier.automationTarget("library.artist.detail.bio.dialog", AutomationTargetType.DIALOG, label = dialogTitle, interactive = false),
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
