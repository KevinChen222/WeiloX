package com.amplayer.navidrome.core.subsonic

import javax.inject.Qualifier

/**
 * Qualifier for the NAS spin-up resilient streaming [okhttp3.OkHttpClient] derived from
 * [@SharedOkHttpClient][SharedOkHttpClient].
 *
 * Reuses the exact same [okhttp3.ConnectionPool], dispatcher, and per-server TOFU TLS routing,
 * while extending `connectTimeout` (15s) and `readTimeout` (25s) so sleeping NAS mechanical
 * drives (6-12s spin-up) do not fail initial playback or offline download handshakes.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class StreamingOkHttpClient
