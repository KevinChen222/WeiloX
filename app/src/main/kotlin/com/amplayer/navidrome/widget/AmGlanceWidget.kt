package com.amplayer.navidrome.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.amplayer.navidrome.MainActivity
import com.amplayer.navidrome.R
import com.amplayer.navidrome.shortcuts.AmAppShortcuts
import com.amplayer.navidrome.util.runCatchingCancellable

private val KEY_TITLE = stringPreferencesKey("widget_title")
private val KEY_ARTIST = stringPreferencesKey("widget_artist")
private val KEY_IS_PLAYING = booleanPreferencesKey("widget_is_playing")

/**
 * Event-driven Apple Music style Jetpack Glance Widget (`M6.9`, 2×2 compact & 4×2 wide).
 * Zero background polling (`updatePeriodMillis = 0`); refreshed strictly on playback state changes.
 */
class AmGlanceWidget(
    private val isWide: Boolean = false,
) : GlanceAppWidget() {

    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val prefs = currentState<Preferences>()
            val title = prefs[KEY_TITLE] ?: context.getString(R.string.app_name)
            val artist = prefs[KEY_ARTIST] ?: context.getString(R.string.widget_tap_to_open)
            val isPlaying = prefs[KEY_IS_PLAYING] ?: false
            AmWidgetContent(
                context = context,
                title = title,
                artist = artist,
                isPlaying = isPlaying,
                isWide = isWide,
            )
        }
    }

    companion object {
        suspend fun updateAllFromPlayback(
            context: Context,
            title: String?,
            artist: String?,
            isPlaying: Boolean,
            stringContext: Context = context,
        ) {
            runCatchingCancellable {
                val manager = GlanceAppWidgetManager(context)
                val compactIds = manager.getGlanceIds(AmCompactGlanceWidget::class.java)
                val wideIds = manager.getGlanceIds(AmWideGlanceWidget::class.java)
                if (compactIds.isEmpty() && wideIds.isEmpty()) return@runCatchingCancellable
                val resolvedTitle = title?.ifBlank { null } ?: stringContext.getString(R.string.app_name)
                val resolvedArtist = artist?.ifBlank { null } ?: stringContext.getString(R.string.widget_not_playing)
                (compactIds + wideIds).forEach { glanceId ->
                    updateAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId) { prefs ->
                        prefs.toMutablePreferences().apply {
                            this[KEY_TITLE] = resolvedTitle
                            this[KEY_ARTIST] = resolvedArtist
                            this[KEY_IS_PLAYING] = isPlaying
                        }
                    }
                }
                compactIds.forEach { AmCompactGlanceWidget().update(context, it) }
                wideIds.forEach { AmWideGlanceWidget().update(context, it) }
            }
        }
    }
}

class AmCompactGlanceWidget : GlanceAppWidget() {
    private val delegate = AmGlanceWidget(isWide = false)
    override val stateDefinition = PreferencesGlanceStateDefinition
    override suspend fun provideGlance(context: Context, id: GlanceId) = delegate.provideGlance(context, id)
}

class AmWideGlanceWidget : GlanceAppWidget() {
    private val delegate = AmGlanceWidget(isWide = true)
    override val stateDefinition = PreferencesGlanceStateDefinition
    override suspend fun provideGlance(context: Context, id: GlanceId) = delegate.provideGlance(context, id)
}

@Composable
private fun AmWidgetContent(
    context: Context,
    title: String,
    artist: String,
    isPlaying: Boolean,
    isWide: Boolean,
) {
    val openAppIntent = Intent(context, MainActivity::class.java).apply {
        action = AmAppShortcuts.ACTION_RESUME
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val surfaceBg = Color(0xFF1C1C22)
    val accentRed = Color(0xFFFA233B)

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(22.dp)
            .background(surfaceBg)
            .clickable(actionStartActivity(openAppIntent))
            .padding(14.dp),
    ) {
        if (isWide) {
            Row(
                modifier = GlanceModifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = GlanceModifier
                        .size(64.dp)
                        .cornerRadius(12.dp)
                        .background(accentRed),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "♫",
                        style = TextStyle(
                            color = ColorProvider(Color.White),
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
                Spacer(modifier = GlanceModifier.width(12.dp))
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = title,
                        maxLines = 1,
                        style = TextStyle(
                            color = ColorProvider(Color.White),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    Spacer(modifier = GlanceModifier.height(2.dp))
                    Text(
                        text = artist,
                        maxLines = 1,
                        style = TextStyle(
                            color = ColorProvider(Color(0xB3EBEBF5)),
                            fontSize = 12.sp,
                        ),
                    )
                    Spacer(modifier = GlanceModifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        WidgetPillButton(
                            label = if (isPlaying) {
                                context.getString(R.string.widget_action_pause)
                            } else {
                                context.getString(R.string.widget_action_play)
                            },
                            highlight = true,
                            onClick = actionRunCallback<ResumeWidgetAction>(),
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = GlanceModifier.fillMaxSize(),
                verticalAlignment = Alignment.Vertical.CenterVertically,
            ) {
                Box(
                    modifier = GlanceModifier
                        .size(40.dp)
                        .cornerRadius(10.dp)
                        .background(accentRed),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "♫",
                        style = TextStyle(
                            color = ColorProvider(Color.White),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
                Spacer(modifier = GlanceModifier.height(8.dp))
                Text(
                    text = title,
                    maxLines = 1,
                    style = TextStyle(
                        color = ColorProvider(Color.White),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                Text(
                    text = artist,
                    maxLines = 1,
                    style = TextStyle(
                        color = ColorProvider(Color(0xB3EBEBF5)),
                        fontSize = 11.sp,
                    ),
                )
            }
        }
    }
}

@Composable
private fun WidgetPillButton(
    label: String,
    highlight: Boolean,
    onClick: androidx.glance.action.Action,
) {
    Box(
        modifier = GlanceModifier
            .cornerRadius(16.dp)
            .background(if (highlight) Color(0xFFFA233B) else Color(0x28FFFFFF))
            .clickable(onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(
                color = ColorProvider(Color.White),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            ),
        )
    }
}

class ResumeWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = AmAppShortcuts.ACTION_RESUME
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        context.startActivity(intent)
    }
}
