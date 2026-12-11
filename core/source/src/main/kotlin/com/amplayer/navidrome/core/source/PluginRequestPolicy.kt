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
) {
    /** Clamped concurrent HTTP request limit enforced by the host (`1..8`). */
    val effectiveMaxConcurrentRequests: Int
        get() = clampMaxConcurrentRequests(maxConcurrentRequests)

    /** Clamped minimum interval between consecutive outbound requests (`0..5000` ms). */
    val effectiveMinRequestIntervalMs: Long
        get() = clampMinRequestIntervalMs(minRequestIntervalMs)

    /** Returns a copy with all numeric bounds clamped into the host-enforced ranges. */
    fun normalized(): PluginRequestPolicy = copy(
        maxConcurrentRequests = effectiveMaxConcurrentRequests,
        minRequestIntervalMs = effectiveMinRequestIntervalMs,
    )

    /** True when the clamped policy differs from [DEFAULT] (useful for concise UI summaries). */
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

        const val DEFAULT_MAX_RETRY_AFTER_MS: Long = 10_000L

        val DEFAULT: PluginRequestPolicy = PluginRequestPolicy()

        fun clampMaxConcurrentRequests(value: Int): Int =
            value.coerceIn(MIN_CONCURRENT_REQUESTS, MAX_CONCURRENT_REQUESTS)

        fun clampMinRequestIntervalMs(value: Long): Long =
            value.coerceIn(MIN_REQUEST_INTERVAL_MS, MAX_REQUEST_INTERVAL_MS)

        /**
         * Builds a [PluginRequestPolicy] from optional raw plugin declarations, falling back to
         * host defaults and clamping numeric fields into safe ranges.
         */
        fun createClamped(
            maxConcurrentRequests: Int? = null,
            minRequestIntervalMs: Long? = null,
            respectRetryAfter: Boolean? = null,
            allowPreload: Boolean? = null,
            allowDownload: Boolean? = null,
        ): PluginRequestPolicy = PluginRequestPolicy(
            maxConcurrentRequests = clampMaxConcurrentRequests(
                maxConcurrentRequests ?: DEFAULT_MAX_CONCURRENT_REQUESTS,
            ),
            minRequestIntervalMs = clampMinRequestIntervalMs(
                minRequestIntervalMs ?: DEFAULT_MIN_REQUEST_INTERVAL_MS,
            ),
            respectRetryAfter = respectRetryAfter ?: true,
            allowPreload = allowPreload,
            allowDownload = allowDownload,
        )
    }
}
