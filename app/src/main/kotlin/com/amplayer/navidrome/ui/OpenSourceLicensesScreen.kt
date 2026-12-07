package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListCard
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.mikepenz.aboutlibraries.ui.compose.android.produceLibraries
import com.mikepenz.aboutlibraries.ui.compose.m3.LibrariesContainer

@Composable
fun OpenSourceLicensesScreen(
    onBack: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)

    val colors = AmTheme.colors
    val libraries by produceLibraries(R.raw.aboutlibraries)
    val topBarBackdrop = rememberLiquidBackdrop()
    val cornerGlassSpec = remember(colors.isDark) {
        resolveDetailCornerGlassSpec(isLightSurface = !colors.isDark)
    }
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topChromeClearance = statusBarTop + AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgGroupedPrimary),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(topBarBackdrop, enabled = true)
                .padding(top = topChromeClearance + 10.dp),
        ) {
            // Project license & compliance banner
            WeiloMochiListCard(
                showDividers = false,
                animateHeight = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = AmTheme.typography.headline,
                            color = colors.labelPrimary,
                        )
                        Text(
                            text = "GPL-3.0-or-later",
                            style = AmTheme.typography.caption1.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = colors.brandText,
                        )
                    }
                    Text(
                        text = "以下第三方依赖清单由 AboutLibraries 在编译期自动收集生成；另见仓库根目录 LICENSE 与 NOTICE.md。",
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                    )
                }
            }

            LibrariesContainer(
                libraries = libraries,
                lazyListState = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("about_libraries_list"),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    top = 4.dp,
                    bottom = navBottom + 16.dp,
                ),
                showAuthor = true,
                showVersion = true,
                showLicenseBadges = true,
            )
        }

        AmTopProgressiveScrim(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(topChromeClearance + 18.dp),
            baseColor = colors.bgGroupedPrimary,
            backdrop = topBarBackdrop,
            enableProgressiveBlur = true,
        )

        DetailCornerTopBar(
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            DetailCornerBackButton(
                onClick = onBack,
                spec = cornerGlassSpec,
                iconTint = colors.labelPrimary,
                backdrop = topBarBackdrop,
                testTag = "licenses_back",
                modifier = Modifier.align(Alignment.CenterStart),
            )
            Text(
                text = "开源许可与致谢",
                style = AmTheme.typography.navInlineTitle,
                color = colors.labelPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}
