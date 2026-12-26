package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.pluginruntime.pkg.ManifestScrobblePolicy
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.ScrobbleSubmissionTiming
import kotlinx.serialization.json.JsonObject

internal data class ParsedScrobblePolicy(
    val policy: PluginScrobblePolicy = PluginScrobblePolicy.DEFAULT,
    val errors: List<String> = emptyList(),
)

/**
 * Parses and validates optional `scrobblePolicy` declarations from `plugin.json` or JS
 * `module.exports.scrobblePolicy`, enforcing host safety bounds while preserving legacy defaults.
 */
internal object PluginScrobblePolicyParser {

    fun parseFromManifestOrJs(
        manifestPolicy: ManifestScrobblePolicy?,
        jsPolicyObj: JsonObject?,
    ): ParsedScrobblePolicy = if (manifestPolicy != null) {
        ParsedScrobblePolicy(
            policy = manifestPolicy.toDomain(),
            errors = manifestPolicy.validateErrors(),
        )
    } else {
        parseFromJs(jsPolicyObj)
    }

    fun parseFromJs(obj: JsonObject?): ParsedScrobblePolicy {
        if (obj == null) return ParsedScrobblePolicy()
        val timingRaw = obj.str("submissionTiming")
        val maxBatchSize = obj.int("maxBatchSize")
        val minListenSeconds = obj.int("minListenSeconds")
        val minListenRatio = obj.double("minListenRatio")
        val podcastIntervalSec = obj.int("podcastProgressIntervalSec")
        val errors = PluginScrobblePolicy.validateRaw(
            submissionTimingRaw = timingRaw,
            maxBatchSize = maxBatchSize,
            minListenSeconds = minListenSeconds,
            minListenRatio = minListenRatio,
            podcastProgressIntervalSec = podcastIntervalSec,
        )
        val policy = PluginScrobblePolicy.createClamped(
            supportsNowPlaying = obj.bool("supportsNowPlaying"),
            submissionTiming = timingRaw?.let(ScrobbleSubmissionTiming::fromWireKey),
            maxBatchSize = maxBatchSize,
            minListenSeconds = minListenSeconds,
            minListenRatio = minListenRatio,
            supportsPodcastProgress = obj.bool("supportsPodcastProgress"),
            podcastProgressIntervalSec = podcastIntervalSec,
            requiresAuth = obj.bool("requiresAuth"),
        )
        return ParsedScrobblePolicy(policy = policy, errors = errors)
    }
}
