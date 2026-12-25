package com.amplayer.navidrome.core.network

import javax.inject.Qualifier

/**
 * Qualifier for the single application-wide shared [okhttp3.OkHttpClient] instance
 * (with connection pool and dynamic per-server TOFU certificate routing) shared across
 * `:core:network`, `:core:subsonic`, Coil 3 (`:core:designsystem-am`), and Media3 (`:core:playback`).
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class SharedOkHttpClient
