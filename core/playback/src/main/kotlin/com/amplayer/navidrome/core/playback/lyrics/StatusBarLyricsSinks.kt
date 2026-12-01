package com.amplayer.navidrome.core.playback.lyrics

import com.amplayer.navidrome.core.model.AppBrand

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.amplayer.navidrome.core.playback.compat.PromotedOngoingCompat

/**
 * Built-in status bar lyrics sinks supporting Lyricon, SuperLyricApi, Lyric-Getter,
 * Flyme `Notification.ticker`, and OPPO ColorOS Fluid Cloud / status bar lyrics (M6.12).
 *
 * All platform IPC calls are wrapped in `runCatching` so missing third-party plugins or
 * vendor ROM restrictions never impact audio playback.
 */
object BuiltInStatusBarLyricsSinks {

    const val ACTION_LYRICON_UPDATE: String = "io.github.proify.lyricon.ACTION_LYRIC_UPDATE"
    const val ACTION_SUPER_LYRIC_SEND: String = "com.hchen.superlyricapi.SEND_LYRIC"
    const val ACTION_LYRIC_GETTER_SEND: String = "Lyric_Server"
    const val ACTION_COLOROS_LYRIC_UPDATE: String = "com.oplus.media.ACTION_STATUS_BAR_LYRIC"

    const val FLYME_FLAG_ALWAYS_SHOW_TICKER: Int = 0x01000000
    const val FLYME_FLAG_ONLY_UPDATE_TICKER: Int = 0x02000000

    private const val TICKER_CHANNEL_ID: String = "amplayer_status_bar_lyrics"
    private const val TICKER_NOTIFICATION_ID: Int = 46_012

    fun createDefaults(context: Context): List<StatusBarLyricsSink> {
        val appContext = context.applicationContext
        return listOf(
            LyriconStatusBarSink(appContext),
            SuperLyricApiSink(appContext),
            LyricGetterSink(appContext),
            FlymeTickerNotificationSink(appContext),
            ColorOsFluidCloudLyricsSink(appContext),
        )
    }
}

internal class LyriconStatusBarSink(
    private val context: Context,
) : StatusBarLyricsSink {
    override val id: String = "lyricon"

    override fun onLyricUpdate(payload: LiveLyricPayload) {
        sendBroadcastSafely(
            context = context,
            intent = Intent(BuiltInStatusBarLyricsSinks.ACTION_LYRICON_UPDATE).apply {
                putExtra("package_name", context.packageName)
                putExtra("lyric", payload.lyricLine)
                putExtra("title", payload.title.orEmpty())
                putExtra("artist", payload.artist.orEmpty())
                putExtra("is_playing", payload.isPlaying)
                putExtra("clear", false)
            },
        )
    }

    override fun onClear() {
        sendBroadcastSafely(
            context = context,
            intent = Intent(BuiltInStatusBarLyricsSinks.ACTION_LYRICON_UPDATE).apply {
                putExtra("package_name", context.packageName)
                putExtra("lyric", "")
                putExtra("is_playing", false)
                putExtra("clear", true)
            },
        )
    }
}

internal class SuperLyricApiSink(
    private val context: Context,
) : StatusBarLyricsSink {
    override val id: String = "super_lyric_api"

    override fun onLyricUpdate(payload: LiveLyricPayload) {
        sendBroadcastSafely(
            context = context,
            intent = Intent(BuiltInStatusBarLyricsSinks.ACTION_SUPER_LYRIC_SEND).apply {
                putExtra("super_lyric_package", context.packageName)
                putExtra("super_lyric_text", payload.lyricLine)
                putExtra("super_lyric_title", payload.title.orEmpty())
                putExtra("super_lyric_artist", payload.artist.orEmpty())
                putExtra("super_lyric_playing", payload.isPlaying)
                putExtra("super_lyric_stop", false)
            },
        )
    }

    override fun onClear() {
        sendBroadcastSafely(
            context = context,
            intent = Intent(BuiltInStatusBarLyricsSinks.ACTION_SUPER_LYRIC_SEND).apply {
                putExtra("super_lyric_package", context.packageName)
                putExtra("super_lyric_text", "")
                putExtra("super_lyric_playing", false)
                putExtra("super_lyric_stop", true)
            },
        )
    }
}

internal class LyricGetterSink(
    private val context: Context,
) : StatusBarLyricsSink {
    override val id: String = "lyric_getter"

    override fun onLyricUpdate(payload: LiveLyricPayload) {
        sendBroadcastSafely(
            context = context,
            intent = Intent(BuiltInStatusBarLyricsSinks.ACTION_LYRIC_GETTER_SEND).apply {
                putExtra("Lyric_Type", "app")
                putExtra("Lyric_Data", payload.lyricLine)
                putExtra("Lyric_PackName", context.packageName)
                putExtra("Lyric_Title", payload.title.orEmpty())
                putExtra("Lyric_Artist", payload.artist.orEmpty())
                putExtra("Lyric_UseOwnMusicIcon", false)
            },
        )
    }

    override fun onClear() {
        sendBroadcastSafely(
            context = context,
            intent = Intent(BuiltInStatusBarLyricsSinks.ACTION_LYRIC_GETTER_SEND).apply {
                putExtra("Lyric_Type", "app_stop")
                putExtra("Lyric_Data", "")
                putExtra("Lyric_PackName", context.packageName)
            },
        )
    }
}

internal class FlymeTickerNotificationSink(
    private val context: Context,
) : StatusBarLyricsSink {
    override val id: String = "flyme_ticker"

    private var channelCreated: Boolean = false

    override fun onLyricUpdate(payload: LiveLyricPayload) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            ensureChannel(nm)
            val builder = Notification.Builder(context, "amplayer_status_bar_lyrics")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(payload.title.orEmpty().ifBlank { AppBrand.NAME })
                .setContentText(payload.lyricLine)
                .setTicker(payload.lyricLine)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addExtras(
                    Bundle().apply {
                        putBoolean("ticker_icon_switch", false)
                        putString("ticker_text", payload.lyricLine)
                    },
                )
            PromotedOngoingCompat.applyToBuilder(builder, context)
            val notification = builder.build()
            notification.flags = (
                notification.flags
                    or BuiltInStatusBarLyricsSinks.FLYME_FLAG_ALWAYS_SHOW_TICKER
                    or BuiltInStatusBarLyricsSinks.FLYME_FLAG_ONLY_UPDATE_TICKER
                )
            nm.notify(46_012, notification)
        }
    }

    override fun onClear() {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            nm.cancel(46_012)
        }
    }

    private fun ensureChannel(nm: NotificationManager) {
        if (channelCreated) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "amplayer_status_bar_lyrics",
                "状态栏歌词",
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
            }
            nm.createNotificationChannel(channel)
        }
        channelCreated = true
    }
}

internal class ColorOsFluidCloudLyricsSink(
    private val context: Context,
) : StatusBarLyricsSink {
    override val id: String = "coloros_fluid_cloud"

    override fun onLyricUpdate(payload: LiveLyricPayload) {
        sendBroadcastSafely(
            context = context,
            intent = Intent(BuiltInStatusBarLyricsSinks.ACTION_COLOROS_LYRIC_UPDATE).apply {
                putExtra("package", context.packageName)
                putExtra("oplus.media.lyric", payload.lyricLine)
                putExtra("title", payload.title.orEmpty())
                putExtra("artist", payload.artist.orEmpty())
                putExtra("playing", payload.isPlaying)
                putExtra("clear", false)
            },
        )
    }

    override fun onClear() {
        sendBroadcastSafely(
            context = context,
            intent = Intent(BuiltInStatusBarLyricsSinks.ACTION_COLOROS_LYRIC_UPDATE).apply {
                putExtra("package", context.packageName)
                putExtra("oplus.media.lyric", "")
                putExtra("playing", false)
                putExtra("clear", true)
            },
        )
    }
}

private fun sendBroadcastSafely(context: Context, intent: Intent) {
    runCatching { context.sendBroadcast(intent) }
}
