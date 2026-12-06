package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.kyant.capsule.ContinuousRoundedRectangle
import com.mikepenz.aboutlibraries.ui.compose.android.produceLibraries
import com.mikepenz.aboutlibraries.ui.compose.m3.LibrariesContainer

@Composable
fun OpenSourceLicensesScreen(
    onBack: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)

    val colors = LocalAmM0Colors.current
    val libraries by produceLibraries(R.raw.aboutlibraries)
    val bannerShape = ContinuousRoundedRectangle(14.dp)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgGrouped)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Apple Music inline navigation bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(colors.surfaceCard)
                .padding(horizontal = 16.dp),
        ) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .clip(ContinuousRoundedRectangle(8.dp))
                    .clickable(onClick = onBack)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Image(
                    painter = rememberVectorPainter(WeiloMochiIcons.chevronBack()),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.brandPrimary),
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "返回",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.brandPrimary,
                )
            }
            Text(
                text = "开源许可与致谢",
                style = MaterialTheme.typography.titleMedium,
                color = colors.labelPrimary,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        HorizontalDivider(
            thickness = 0.5.dp,
            color = colors.separatorHairline,
        )

        // Project license & compliance banner
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .clip(bannerShape)
                .background(colors.surfaceCard, bannerShape)
                .border(0.5.dp, colors.cardBorder, bannerShape)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.labelPrimary,
                )
                Text(
                    text = "GPL-3.0-or-later",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = colors.brandPrimary,
                )
            }
            Text(
                text = "以下第三方依赖清单由 AboutLibraries 在编译期自动收集生成；另见仓库根目录 LICENSE 与 NOTICE.md。",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.labelSecondary,
            )
        }

        LibrariesContainer(
            libraries = libraries,
            lazyListState = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .testTag("about_libraries_list"),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            showAuthor = true,
            showVersion = true,
            showLicenseBadges = true,
        )
    }
}
