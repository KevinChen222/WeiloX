package com.amplayer.navidrome.ui.update

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.update.AppUpdateRelease
import com.amplayer.navidrome.update.ReleaseNoteBlock
import com.amplayer.navidrome.update.ReleaseNotesParser
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.mask.mochiScrollFadeMask
import ui.feice.mochi.list.MochiListStatusChip
import ui.feice.mochi.theme.MochiTheme

internal val UpdateStableBadgeGreenLight = Color(0xFF248A3D)
internal val UpdateStableBadgeGreenDark = Color(0xFF30D158)
internal val UpdatePrereleaseBadgeAmberLight = Color(0xFFB25000)
internal val UpdatePrereleaseBadgeAmberDark = Color(0xFFFF9F0A)

@Composable
internal fun UpdateAvailableBody(
    currentVersionName: String,
    release: AppUpdateRelease,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        UpdateVersionSummaryCard(
            currentVersionName = currentVersionName,
            release = release,
        )
        ReleaseNotesScrollBox(releaseNotes = release.releaseNotes)
    }
}

@Composable
internal fun UpdateUpToDateBody(
    versionName: String,
    isPrerelease: Boolean,
    releaseNotes: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("app_update_up_to_date_body"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        UpdateCurrentVersionCard(
            versionName = versionName,
            isPrerelease = isPrerelease,
        )
        ReleaseNotesScrollBox(releaseNotes = releaseNotes)
    }
}

@Composable
internal fun UpdateSucceededBody(
    versionName: String,
    isPrerelease: Boolean?,
    releaseNotes: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("app_update_succeeded_body"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        UpdateCurrentVersionCard(
            versionName = versionName,
            isPrerelease = isPrerelease,
        )
        ReleaseNotesScrollBox(releaseNotes = releaseNotes)
    }
}

@Composable
internal fun ReleaseNotesScrollBox(
    releaseNotes: String,
) {
    val colors = AmTheme.colors
    val parsedBlocks = remember(releaseNotes) {
        ReleaseNotesParser.parse(releaseNotes)
    }
    val scrollState = rememberScrollState()
    RegisterAutomationScrollContainer(
        containerId = "app.update.dialog.notes",
        scrollState = scrollState,
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.update_release_notes_header),
            style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
            color = colors.labelSecondary,
            modifier = Modifier.padding(horizontal = 4.dp),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .mochiScrollFadeMask(scrollState)
                .verticalScroll(scrollState)
                .automationTarget(
                    id = "app.update.dialog.notes",
                    type = AutomationTargetType.LIST,
                    interactive = false,
                )
                .testTag("app_update_release_notes"),
        ) {
            WeiloMochiListCard(
                showDividers = false,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (parsedBlocks.isEmpty()) {
                        Text(
                            text = stringResource(R.string.update_release_notes_empty),
                            style = MochiTheme.textStyles.footnote,
                            color = colors.labelSecondary,
                        )
                    } else {
                        parsedBlocks.forEach { block ->
                            ReleaseNoteBlockItem(block = block)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseNoteBlockItem(block: ReleaseNoteBlock) {
    val colors = AmTheme.colors
    when (block) {
        is ReleaseNoteBlock.Heading -> {
            Text(
                text = block.text,
                style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = colors.labelPrimary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }

        is ReleaseNoteBlock.Bullet -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .size(4.5.dp)
                        .clip(CircleShape)
                        .background(colors.brandPrimary, CircleShape),
                )
                Text(
                    text = block.text,
                    style = MochiTheme.textStyles.footnote,
                    color = colors.labelSecondary,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        is ReleaseNoteBlock.Numbered -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = "${block.number}.",
                    style = MochiTheme.textStyles.footnote.tabularNumbers.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = colors.brandPrimary,
                )
                Text(
                    text = block.text,
                    style = MochiTheme.textStyles.footnote,
                    color = colors.labelSecondary,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        is ReleaseNoteBlock.Paragraph -> {
            Text(
                text = block.text,
                style = MochiTheme.textStyles.footnote,
                color = colors.labelSecondary,
            )
        }
    }
}

@Composable
internal fun UpdateCurrentVersionCard(
    versionName: String,
    isPrerelease: Boolean?,
) {
    val colors = AmTheme.colors
    val normalizedVersion = versionName.trim().removePrefix("v").removePrefix("V")
    val displayVersion = "v$normalizedVersion"
    val channelLabel = isPrerelease?.let { prerelease ->
        stringResource(
            if (prerelease) R.string.update_badge_prerelease else R.string.update_badge_stable,
        )
    }

    WeiloMochiListCard(
        showDividers = false,
        modifier = Modifier
            .fillMaxWidth()
            .automationTarget(
                id = "app.update.dialog.version",
                type = AutomationTargetType.CUSTOM,
                label = displayVersion,
                value = channelLabel,
                interactive = false,
            )
            .testTag("app_update_current_version_card"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = displayVersion,
                style = AmTheme.typography.headline.tabularNumbers.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (isPrerelease != null && channelLabel != null) {
                Spacer(modifier = Modifier.width(8.dp))
                val badgeAccent = if (isPrerelease) {
                    if (colors.isDark) UpdatePrereleaseBadgeAmberDark else UpdatePrereleaseBadgeAmberLight
                } else {
                    if (colors.isDark) UpdateStableBadgeGreenDark else UpdateStableBadgeGreenLight
                }
                val badgeContainer = badgeAccent.copy(alpha = if (colors.isDark) 0.18f else 0.12f)
                MochiListStatusChip(
                    text = channelLabel,
                    containerColor = badgeContainer,
                    contentColor = badgeAccent,
                    modifier = Modifier.testTag("app_update_channel_badge"),
                )
            }
        }
    }
}

@Composable
internal fun UpdateVersionSummaryCard(
    currentVersionName: String,
    release: AppUpdateRelease,
) {
    val colors = AmTheme.colors
    val badgeAccent = if (release.isPrerelease) {
        if (colors.isDark) UpdatePrereleaseBadgeAmberDark else UpdatePrereleaseBadgeAmberLight
    } else {
        if (colors.isDark) UpdateStableBadgeGreenDark else UpdateStableBadgeGreenLight
    }
    val badgeContainer = badgeAccent.copy(alpha = if (colors.isDark) 0.18f else 0.12f)
    val channelLabel = stringResource(
        if (release.isPrerelease) R.string.update_badge_prerelease else R.string.update_badge_stable,
    )
    val displayVersion = "v${release.version.rawNormalized}"
    val sizeText = if (release.apkAsset.sizeBytes > 0L) {
        val formattedSize = formatUpdateByteSize(release.apkAsset.sizeBytes)
        val abi = release.apkAsset.matchedAbi
        if (!abi.isNullOrBlank()) {
            stringResource(R.string.update_apk_size_with_abi, formattedSize, abi)
        } else {
            stringResource(R.string.update_apk_size_label, formattedSize)
        }
    } else {
        release.apkAsset.matchedAbi.orEmpty()
    }

    WeiloMochiListCard(
        showDividers = false,
        modifier = Modifier
            .fillMaxWidth()
            .automationTarget(
                id = "app.update.dialog.version",
                type = AutomationTargetType.CUSTOM,
                label = displayVersion,
                value = channelLabel,
                interactive = false,
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = displayVersion,
                    style = AmTheme.typography.headline.tabularNumbers.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(8.dp))
                MochiListStatusChip(
                    text = channelLabel,
                    containerColor = badgeContainer,
                    contentColor = badgeAccent,
                    modifier = Modifier.testTag("app_update_channel_badge"),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        R.string.update_version_transition,
                        currentVersionName,
                        release.version.rawNormalized,
                    ),
                    style = MochiTheme.textStyles.footnote.tabularNumbers,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (sizeText.isNotBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = sizeText,
                        style = MochiTheme.textStyles.footnote.tabularNumbers,
                        color = colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
