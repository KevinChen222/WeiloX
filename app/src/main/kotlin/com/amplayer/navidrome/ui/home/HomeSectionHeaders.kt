package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.cachedMochiRoundedRectangle
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginSectionAttribution
import com.amplayer.navidrome.ui.HomeCarouselCardSpec

private val ExplicitBadgeShape = cachedMochiRoundedRectangle(2.5.dp)

@Composable
internal fun HomeStandardSectionHeader(
    sectionId: String,
    title: String,
    subtitle: String?,
    metrics: HomeResponsiveMetrics,
    onSeeAll: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val typography = AmTheme.typography
    val titleStyle = remember(typography, colors.labelPrimary, metrics.sectionTitleSize, metrics.sectionTitleLineHeight) {
        typography.title2.copy(
            fontSize = metrics.sectionTitleSize,
            lineHeight = metrics.sectionTitleLineHeight,
            fontWeight = FontWeight.Bold,
            color = colors.labelPrimary,
            platformStyle = HomeCarouselCardSpec.TextPlatformStyle,
            lineHeightStyle = HomeCarouselCardSpec.TextLineHeightStyle,
        )
    }
    val subtitleStyle = remember(typography, colors.labelSecondary) {
        typography.subhead.copy(
            fontSize = 13.sp,
            lineHeight = 16.sp,
            color = colors.labelSecondary,
        )
    }
    val chevronIcon = WeiloMochiIcons.chevronForward()
    val seeAllA11y = if (onSeeAll != null) stringResource(R.string.home_section_see_all_a11y, title) else null
    val interactionSource = remember { MutableInteractionSource() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .automationTarget(
                id = "home.section.header",
                type = AutomationTargetType.SECTION,
                label = title,
                dataId = sectionId,
                entryId = sectionId,
                enabled = onSeeAll != null,
                interactive = onSeeAll != null,
                onClick = onSeeAll,
            )
            .then(
                if (onSeeAll != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = seeAllA11y,
                        onClick = onSeeAll,
                    )
                } else {
                    Modifier
                },
            )
            .padding(horizontal = metrics.horizontalMargin),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            BasicText(
                text = title,
                style = titleStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (onSeeAll != null) {
                Spacer(modifier = Modifier.width(3.dp))
                Image(
                    painter = rememberVectorPainter(chevronIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelSecondary.copy(alpha = 0.72f)),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        val cleanSubtitle = subtitle?.trim().orEmpty()
        if (cleanSubtitle.isNotEmpty()) {
            BasicText(
                text = cleanSubtitle,
                style = subtitleStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun HomeAttributedSectionHeader(
    sectionId: String,
    serverId: ServerId,
    attribution: PluginSectionAttribution,
    metrics: HomeResponsiveMetrics,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val typography = AmTheme.typography
    val labelStyle = remember(typography, colors.labelSecondary) {
        typography.caption1.copy(
            fontSize = 13.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Normal,
            color = colors.labelSecondary,
            platformStyle = HomeCarouselCardSpec.TextPlatformStyle,
        )
    }
    val titleStyle = remember(typography, colors.labelPrimary, metrics.sectionTitleSize) {
        typography.title2.copy(
            fontSize = metrics.sectionTitleSize,
            lineHeight = 23.sp,
            fontWeight = FontWeight.Bold,
            color = colors.labelPrimary,
            platformStyle = HomeCarouselCardSpec.TextPlatformStyle,
        )
    }
    val coverRequest = remember(serverId, attribution.coverArtId) {
        attribution.coverArtId?.takeIf { it.isNotBlank() }?.let { artId ->
            SubsonicCoverRequest(serverId = serverId, coverArtId = artId, tier = CoverArtTier.THUMBNAIL_240)
        }
    }
    val chevronIcon = WeiloMochiIcons.chevronForward()
    val placeholderIcon = WeiloMochiIcons.musicalNotes(selected = false)
    val interactionSource = remember { MutableInteractionSource() }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .automationTarget(
                id = "home.section.header",
                type = AutomationTargetType.SECTION,
                label = "${attribution.label} ${attribution.title}",
                dataId = sectionId,
                entryId = sectionId,
                enabled = true,
                interactive = true,
                onClick = onClick,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = metrics.horizontalMargin),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AmCoverArtwork(
            request = coverRequest,
            contentDescription = null,
            shape = AmArtworkRadii.ListThumbShape,
            modifier = Modifier.size(40.dp),
            placeholderContent = {
                Image(
                    painter = rememberVectorPainter(placeholderIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(18.dp),
                )
            },
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            BasicText(
                text = attribution.label,
                style = labelStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                BasicText(
                    text = attribution.title,
                    style = titleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(modifier = Modifier.width(3.dp))
                Image(
                    painter = rememberVectorPainter(chevronIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelSecondary.copy(alpha = 0.72f)),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
internal fun HomeCardTitleWithExplicitBadge(
    text: String,
    style: TextStyle,
    slotHeight: Dp,
    isExplicit: Boolean,
) {
    if (!isExplicit) {
        HomeCarouselSingleLineText(text = text, style = style, slotHeight = slotHeight)
        return
    }
    val colors = AmTheme.colors
    val explicitLabel = stringResource(R.string.home_explicit_badge_label)
    val explicitA11y = stringResource(R.string.home_explicit_badge_a11y)
    val badgeBg = colors.labelSecondary.copy(alpha = if (colors.isDark) 0.32f else 0.22f)
    val badgeFg = if (colors.isDark) colors.bgCanvas else colors.surfaceElevated
    val badgeTextStyle = remember(badgeFg) {
        TextStyle(
            fontSize = 8.5.sp,
            lineHeight = 9.sp,
            fontWeight = FontWeight.Bold,
            color = badgeFg,
            platformStyle = HomeCarouselCardSpec.TextPlatformStyle,
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(slotHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = text,
            style = style,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f, fill = false)
                .wrapContentHeight(align = Alignment.CenterVertically, unbounded = true),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .size(13.dp)
                .clip(ExplicitBadgeShape)
                .background(badgeBg, ExplicitBadgeShape)
                .semantics { contentDescription = explicitA11y },
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = explicitLabel,
                style = badgeTextStyle,
                maxLines = 1,
            )
        }
    }
}
