package com.amplayer.navidrome.core.playback.cache

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.network.SubsonicTraffic
import com.amplayer.navidrome.core.subsonic.network.newSubsonicCall
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * Dynamically resolves logical `amplayer://stream` URIs into freshly authenticated Subsonic
 * `/rest/stream` URLs at open time (cache miss) while sharing the application-wide
 * `@SharedOkHttpClient` connection pool and TOFU TLS routing (M2.3).
 */
@UnstableApi
class SubsonicResolvingDataSourceFactory(
    okHttpClient: OkHttpClient,
    private val coverArtUrlProvider: CoverArtUrlProvider,
) : DataSource.Factory {

    private val upstreamFactory: DataSource.Factory = OkHttpDataSource.Factory(Call.Factory { request ->
        okHttpClient.newSubsonicCall(request.newBuilder().tag(SubsonicTraffic::class.java, SubsonicTraffic.PLAYBACK).build())
    })

    private val resolver = ResolvingDataSource.Resolver { dataSpec: DataSpec ->
        val rawUri = dataSpec.uri.toString()
        val request = PlaybackStreamUri.decode(rawUri) ?: return@Resolver dataSpec

        val resolvedUrl = runBlocking {
            coverArtUrlProvider.buildStreamUrl(
                serverId = request.serverId,
                songId = request.songId,
                transcodeProfile = request.transcodeProfile,
                timeOffsetSec = request.timeOffsetSec,
                estimateContentLength = request.estimateContentLength,
            )
        } ?: throw IOException(
            "Unable to resolve Subsonic stream URL for song=${request.songId} server=${request.serverId.value}",
        )

        val builder = dataSpec.buildUpon()
            .setUri(Uri.parse(resolvedUrl))

        if (request.isOffsetStream) {
            builder.setKey(null)
        } else if (dataSpec.key.isNullOrBlank()) {
            builder.setKey(request.cacheKey)
        }

        builder.build()
    }

    private val resolvingFactory = ResolvingDataSource.Factory(upstreamFactory, resolver)

    override fun createDataSource(): DataSource = resolvingFactory.createDataSource()
}
