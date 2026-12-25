package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.ListenNowScrollStates
import com.amplayer.navidrome.ui.UserAvatarButton
import com.amplayer.navidrome.ui.shouldAutoResetHeroCarouselToHead
import ui.feice.mochi.basic.Text as MochiText

@Immutable
internal data class HomeHeaderScrollFade(
    val titleAlpha: Float,
    val avatarAlpha: Float,
)

/**
 * Computes draw-phase fade alphas for the Home large title and circular avatar during initial
 * upward scroll so the avatar exits first while the large title fades smoothly in place with zero
 * layout height collapse or pinned duplicate title.
 */
internal fun computeHomeHeaderScrollFade(
    scrollYPx: Float,
    density: Float,
): HomeHeaderScrollFade {
    val safeDensity = if (density.isFinite() && density > 0f) density else 3f
    val yDp = if (scrollYPx.isFinite()) (scrollYPx / safeDensity).coerceAtLeast(0f) else 0f
    val avatarAlpha = when {
        yDp <= 6f -> 1f
        yDp >= 24f -> 0f
        else -> 1f - ((yDp - 6f) / 18f)
    }
    val titleAlpha = when {
        yDp <= 10f -> 1f
        yDp >= 38f -> 0f
        else -> 1f - ((yDp - 10f) / 28f)
    }
    return HomeHeaderScrollFade(
        titleAlpha = titleAlpha.coerceIn(0f, 1f),
        avatarAlpha = avatarAlpha.coerceIn(0f, 1f),
    )
}

@Composable
internal fun HomeTopChromeHeader(
    title: String,
    avatarInitial: String,
    listState: LazyListState,
    metrics: HomeResponsiveMetrics,
    onOpenSettings: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val typography = AmTheme.typography
    val density = LocalDensity.current.density
    val openSettingsDesc = stringResource(R.string.bm_home_open_settings_a11y)
    val largeTitleStyle = remember(typography) {
        typography.largeTitle.copy(
            fontSize = 34.sp,
            lineHeight = 40.sp,
            fontWeight = FontWeight.ExtraBold,
        )
    }
    val readScrollYPx: () -> Float = remember(listState) {
        {
            if (listState.firstVisibleItemIndex == 0) {
                listState.firstVisibleItemScrollOffset.toFloat()
            } else {
                200f
            }
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(
                start = metrics.horizontalMargin,
                top = metrics.headerTopOffset,
                end = metrics.avatarEndPadding,
            )
            .defaultMinSize(minHeight = metrics.avatarSize),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        MochiText(
            text = title,
            style = largeTitleStyle,
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            minFontScale = 0.85f,
            modifier = Modifier
                .weight(1f)
                .automationTarget(
                    id = "home.header.title",
                    type = AutomationTargetType.CUSTOM,
                    label = title,
                    interactive = false,
                )
                .graphicsLayer {
                    alpha = computeHomeHeaderScrollFade(readScrollYPx(), density).titleAlpha
                },
        )
        if (onOpenSettings != null) {
            Spacer(modifier = Modifier.width(12.dp))
            UserAvatarButton(
                initial = avatarInitial,
                onClick = onOpenSettings,
                size = metrics.avatarSize,
                modifier = Modifier
                    .automationTarget(
                        id = "home.header.avatar",
                        type = AutomationTargetType.BUTTON,
                        label = openSettingsDesc,
                        enabled = true,
                        onClick = onOpenSettings,
                    )
                    .graphicsLayer {
                        alpha = computeHomeHeaderScrollFade(readScrollYPx(), density).avatarAlpha
                    },
            )
        }
    }
}

@Composable
internal fun HomeHeroCarouselHeadResetEffect(
    activeServerId: ServerId,
    heroHeadKey: String?,
    scrollStates: ListenNowScrollStates,
) {
    LaunchedEffect(activeServerId, heroHeadKey) {
        val shouldReset = shouldAutoResetHeroCarouselToHead(
            previousServerId = scrollStates.lastHeroServerId,
            previousHeadKey = scrollStates.lastHeroHeadKey,
            currentServerId = activeServerId,
            currentHeadKey = heroHeadKey,
            isScrollInProgress = scrollStates.hero.isScrollInProgress,
            firstVisibleItemIndex = scrollStates.hero.firstVisibleItemIndex,
            firstVisibleItemScrollOffset = scrollStates.hero.firstVisibleItemScrollOffset,
        )
        if (scrollStates.lastHeroServerId != activeServerId) {
            scrollStates.lastHeroServerId = activeServerId
            scrollStates.lastHeroHeadKey = heroHeadKey
        } else if (heroHeadKey != null) {
            scrollStates.lastHeroHeadKey = heroHeadKey
        }
        if (shouldReset) {
            scrollStates.hero.scrollToItem(0)
            withFrameNanos { }
            if (
                !scrollStates.hero.isScrollInProgress &&
                (scrollStates.hero.firstVisibleItemIndex > 0 || scrollStates.hero.firstVisibleItemScrollOffset > 0)
            ) {
                scrollStates.hero.scrollToItem(0)
            }
        }
    }
}
