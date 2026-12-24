package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiListSection
import com.amplayer.navidrome.data.ArtistPageStyle
import com.amplayer.navidrome.debug.DebugEventRecorder

@Composable
internal fun ArtistPageStyleSettingsSection(
    artistPageStyle: ArtistPageStyle,
    onSetArtistPageStyle: (ArtistPageStyle) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val title = stringResource(R.string.settings_artist_page_style_title)
    val nextStyle = if (artistPageStyle == ArtistPageStyle.IOS_26) {
        ArtistPageStyle.IOS_27
    } else {
        ArtistPageStyle.IOS_26
    }
    WeiloMochiListSection(
        header = stringResource(R.string.settings_personalization_artist_page_header),
        footer = stringResource(R.string.settings_personalization_artist_page_footer),
        modifier = modifier,
    ) {
        SettingsLiquidOptionMenuRow(
            title = title,
            options = ArtistPageStyle.entries,
            current = artistPageStyle,
            label = { style -> context.getString(style.labelRes) },
            onSelect = { next ->
                DebugEventRecorder.log("SETTINGS", "ArtistPageStyle -> ${next.wireKey}")
                onSetArtistPageStyle(next)
            },
            rowTestTag = "settings_artist_page_style",
            triggerTestTag = "settings_artist_page_style_trigger",
            optionTestTag = { "settings_artist_page_style_${it.wireKey}" },
            anchorId = "settings_artist_page_style",
            modifier = Modifier
                .automationTarget(
                    id = "settings.personalization.artist_page_style",
                    type = AutomationTargetType.BUTTON,
                    label = title,
                    dataId = artistPageStyle.wireKey,
                    value = artistPageStyle.wireKey,
                    onClick = {
                        DebugEventRecorder.log("SETTINGS", "ArtistPageStyle -> ${nextStyle.wireKey}")
                        onSetArtistPageStyle(nextStyle)
                    },
                )
                .padding(horizontal = 16.dp),
        )
    }
}
