package com.amplayer.navidrome.core.source

import kotlinx.serialization.Serializable

/**
 * Host-enforced per-plugin HTTP concurrency, request pacing, and cooldown policy.
 *
 * Plugins may optionally declare a `requestPolicy` object on `module.exports`; the host always
 * enforces safe clamped bounds (`maxConcurrentRequests` in `1..8`, `minRequestIntervalMs` in
 * `0..5000`) regardless of raw script input.
 */
@Serializable
data class PluginRequestPolicy(
    val maxConcurrentRequests: Int = DEFAULT_MAX_CONCURRENT_REQUESTS,
    val minRequestIntervalMs: Long = DEFAULT_MIN_REQUEST_INTERVAL_MS,
    val respectRetryAfter: Boolean = true,
    val allowPreload: Boolean? = null,
    val allowDownload: Boolean? = null,
    val maxPlaylistBatchSize: Int? = null,
    val rawMinRequestIntervalMs: Long = minRequestIntervalMs,
) {
    /** Clamped concurrent HTTP request limit enforced by the host (`1..8`). */
    val effectiveMaxConcurrentRequests: Int
        get() = clampMaxConcurrentRequests(maxConcurrentRequests)

    /** Clamped minimum interval between consecutive outbound requests (`0..5000` ms). */
    val effectiveMinRequestIntervalMs: Long
        get() = clampMinRequestIntervalMs(minRequestIntervalMs)

    /**
     * Effective pacing interval honoring stricter plugin-declared intervals above
     * [MAX_REQUEST_INTERVAL_MS] without truncating them downward.
     */
    val effectiveStrictMinRequestIntervalMs: Long
        get() = maxOf(
            rawMinRequestIntervalMs.coerceAtLeast(MIN_REQUEST_INTERVAL_MS),
            effectiveMinRequestIntervalMs,
        )

    /** Effective pacing interval for automated Agent traffic, enforcing a conservative floor. */
    val effectiveAgentMinRequestIntervalMs: Long
        get() = maxOf(
            effectiveStrictMinRequestIntervalMs,
            DEFAULT_AGENT_MIN_REQUEST_INTERVAL_MS,
        )

    /** Effective maximum songs per playlist write batch. */
    val effectiveMaxPlaylistBatchSize: Int
        get() = (maxPlaylistBatchSize ?: DEFAULT_MAX_PLAYLIST_BATCH_SIZE)
            .coerceIn(MIN_PLAYLIST_BATCH_SIZE, MAX_PLAYLIST_BATCH_SIZE)

    /** Returns a copy with all numeric bounds normalized into host-enforced ranges. */
    fun normalized(): PluginRequestPolicy = copy(
        maxConcurrentRequests = effectiveMaxConcurrentRequests,
        minRequestIntervalMs = effectiveMinRequestIntervalMs,
        maxPlaylistBatchSize = maxPlaylistBatchSize?.coerceIn(MIN_PLAYLIST_BATCH_SIZE, MAX_PLAYLIST_BATCH_SIZE),
        rawMinRequestIntervalMs = effectiveStrictMinRequestIntervalMs,
    )

    /** True when the normalized policy differs from [DEFAULT] (useful for concise UI summaries). */
    val isCustom: Boolean
        get() = normalized() != DEFAULT

    /** Applies optional [allowPreload] / [allowDownload] overrides onto [capabilities]. */
    fun applyTo(capabilities: SourceCapabilities): SourceCapabilities = capabilities.copy(
        supportsPreload = allowPreload ?: capabilities.supportsPreload,
        supportsDownload = allowDownload ?: capabilities.supportsDownload,
    )

    companion object {
        const val MIN_CONCURRENT_REQUESTS: Int = 1
        const val DEFAULT_MAX_CONCURRENT_REQUESTS: Int = 3
        const val MAX_CONCURRENT_REQUESTS: Int = 8

        const val MIN_REQUEST_INTERVAL_MS: Long = 0L
        const val DEFAULT_MIN_REQUEST_INTERVAL_MS: Long = 0L
        const val MAX_REQUEST_INTERVAL_MS: Long = 5_000L
        const val DEFAULT_AGENT_MIN_REQUEST_INTERVAL_MS: Long = 500L

        const val MIN_PLAYLIST_BATCH_SIZE: Int = 1
        const val DEFAULT_MAX_PLAYLIST_BATCH_SIZE: Int = 25
        const val MAX_PLAYLIST_BATCH_SIZE: Int = 100

        const val DEFAULT_MAX_RETRY_AFTER_MS: Long = 10_000L

        val DEFAULT: PluginRequestPolicy = PluginRequestPolicy()

        fun clampMaxConcurrentRequests(value: Int): Int =
            value.coerceIn(MIN_CONCURRENT_REQUESTS, MAX_CONCURRENT_REQUESTS)

        fun clampMinRequestIntervalMs(value: Long): Long =
            value.coerceIn(MIN_REQUEST_INTERVAL_MS, MAX_REQUEST_INTERVAL_MS)

        /**
         * Builds a [PluginRequestPolicy] from optional raw plugin declarations, falling back to
         * host defaults and preserving stricter plugin-declared intervals in [rawMinRequestIntervalMs].
         */
        fun createClamped(
            maxConcurrentRequests: Int? = null,
            minRequestIntervalMs: Long? = null,
            respectRetryAfter: Boolean? = null,
            allowPreload: Boolean? = null,
            allowDownload: Boolean? = null,
            maxPlaylistBatchSize: Int? = null,
        ): PluginRequestPolicy {
            val rawInterval = (minRequestIntervalMs ?: DEFAULT_MIN_REQUEST_INTERVAL_MS)
                .coerceAtLeast(MIN_REQUEST_INTERVAL_MS)
            return PluginRequestPolicy(
                maxConcurrentRequests = clampMaxConcurrentRequests(
                    maxConcurrentRequests ?: DEFAULT_MAX_CONCURRENT_REQUESTS,
                ),
                minRequestIntervalMs = clampMinRequestIntervalMs(rawInterval),
                respectRetryAfter = respectRetryAfter ?: true,
                allowPreload = allowPreload,
                allowDownload = allowDownload,
                maxPlaylistBatchSize = maxPlaylistBatchSize?.coerceIn(
                    MIN_PLAYLIST_BATCH_SIZE,
                    MAX_PLAYLIST_BATCH_SIZE,
                ),
                rawMinRequestIntervalMs = rawInterval,
            )
        }
    }
}
