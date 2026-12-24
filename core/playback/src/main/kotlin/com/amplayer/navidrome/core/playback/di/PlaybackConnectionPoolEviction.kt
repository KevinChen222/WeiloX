package com.amplayer.navidrome.core.playback.di

import java.util.concurrent.RejectedExecutionException
import okhttp3.OkHttpClient

internal fun evictConnectionPoolOffMainThread(client: OkHttpClient) {
    // Non-blocking off-main-thread eviction prevents NetworkOnMainThreadException when
    // RealConnectionPool.evictAll() closes idle TLS/HTTP2 sockets after a network switch.
    try {
        client.dispatcher.executorService.execute {
            client.connectionPool.evictAll()
        }
    } catch (_: RejectedExecutionException) {
        // Dispatcher executor has already shut down.
    }
}
