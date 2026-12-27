package com.amplayer.navidrome.core.source.plugin.testing

import com.amplayer.navidrome.core.source.PluginDiagnosticRedactor
import com.amplayer.navidrome.core.source.PluginKind
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Current wire protocol version for plugin testing framework contracts and reports.
 */
const val PLUGIN_TEST_PROTOCOL_VERSION: Int = 1

/**
 * Strictly separated plugin test execution layers.
 * Load/manifest checks ([CONTRACT]), sandbox hook execution ([RUNTIME]), and full playback or UI
 * consistency verification ([INTEGRATION]) must never be conflated.
 */
@Serializable
enum class PluginTestLayer(val wireName: String) {
    @SerialName("contract")
    CONTRACT("contract"),

    @SerialName("runtime")
    RUNTIME("runtime"),

    @SerialName("integration")
    INTEGRATION("integration"),
    ;

    companion object {
        private val byWireName: Map<String, PluginTestLayer> = entries.associateBy { it.wireName }

        fun fromWireName(raw: String?): PluginTestLayer? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWireName::get)
    }
}

/**
 * Automated testability classification for a single exported or unexported plugin hook.
 * Always derived from real inspected hook exports rather than inferred from coarse capability flags.
 */
@Serializable
enum class PluginHookAvailability(val wireName: String) {
    @SerialName("auto_supported")
    AUTO_SUPPORTED("auto_supported"),

    @SerialName("requires_seed_data")
    REQUIRES_SEED_DATA("requires_seed_data"),

    @SerialName("requires_extra_scope")
    REQUIRES_EXTRA_SCOPE("requires_extra_scope"),

    @SerialName("requires_human_interaction")
    REQUIRES_HUMAN_INTERACTION("requires_human_interaction"),

    @SerialName("unsupported_with_reason")
    UNSUPPORTED_WITH_REASON("unsupported_with_reason"),
    ;

    companion object {
        private val byWireName: Map<String, PluginHookAvailability> = entries.associateBy { it.wireName }

        fun fromWireName(raw: String?): PluginHookAvailability? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWireName::get)
    }
}

/**
 * Machine-readable failure root-cause taxonomy with an explicit unverified fallback.
 */
@Serializable
enum class PluginTestRootCauseCategory(val wireName: String) {
    @SerialName("manifest_error")
    MANIFEST_ERROR("manifest_error"),

    @SerialName("js_syntax_or_runtime_error")
    JS_SYNTAX_OR_RUNTIME_ERROR("js_syntax_or_runtime_error"),

    @SerialName("hook_implementation_error")
    HOOK_IMPLEMENTATION_ERROR("hook_implementation_error"),

    @SerialName("upstream_platform_error")
    UPSTREAM_PLATFORM_ERROR("upstream_platform_error"),

    @SerialName("auth_expired_or_missing")
    AUTH_EXPIRED_OR_MISSING("auth_expired_or_missing"),

    @SerialName("rate_limited")
    RATE_LIMITED("rate_limited"),

    @SerialName("contract_mismatch")
    CONTRACT_MISMATCH("contract_mismatch"),

    @SerialName("host_parse_failure")
    HOST_PARSE_FAILURE("host_parse_failure"),

    @SerialName("stale_cache_interference")
    STALE_CACHE_INTERFERENCE("stale_cache_interference"),

    @SerialName("playback_engine_error")
    PLAYBACK_ENGINE_ERROR("playback_engine_error"),

    @SerialName("ui_or_data_inconsistency")
    UI_OR_DATA_INCONSISTENCY("ui_or_data_inconsistency"),

    @SerialName("unverified_root_cause")
    UNVERIFIED_ROOT_CAUSE("unverified_root_cause"),
    ;

    companion object {
        private val byWireName: Map<String, PluginTestRootCauseCategory> =
            entries.associateBy { it.wireName }

        fun fromWireName(raw: String?): PluginTestRootCauseCategory? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWireName::get)
    }
}

/**
 * Lifecycle state of an orchestrated plugin test run.
 */
@Serializable
enum class PluginTestRunStatus(val wireName: String) {
    @SerialName("running")
    RUNNING("running"),

    @SerialName("succeeded")
    SUCCEEDED("succeeded"),

    @SerialName("failed")
    FAILED("failed"),

    @SerialName("cancelled")
    CANCELLED("cancelled"),

    @SerialName("partial")
    PARTIAL("partial"),
    ;

    val isTerminal: Boolean
        get() = this != RUNNING

    companion object {
        private val byWireName: Map<String, PluginTestRunStatus> = entries.associateBy { it.wireName }

        fun fromWireName(raw: String?): PluginTestRunStatus? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWireName::get)
    }
}

/**
 * Outcome of an individual plugin test step.
 */
@Serializable
enum class PluginTestStepStatus(val wireName: String) {
    @SerialName("passed")
    PASSED("passed"),

    @SerialName("failed")
    FAILED("failed"),

    @SerialName("skipped")
    SKIPPED("skipped"),

    @SerialName("blocked")
    BLOCKED("blocked"),

    @SerialName("cancelled")
    CANCELLED("cancelled"),
    ;

    companion object {
        private val byWireName: Map<String, PluginTestStepStatus> = entries.associateBy { it.wireName }

        fun fromWireName(raw: String?): PluginTestStepStatus? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWireName::get)
    }
}

/**
 * Canonical built-in plugin test suites.
 */
@Serializable
enum class PluginTestSuiteId(val wireName: String, val description: String) {
    @SerialName("smoke")
    SMOKE("smoke", "Fast manifest, capability inspection, and non-destructive primary read sanity checks"),

    @SerialName("search")
    SEARCH("search", "Search, suggestions, custom search tabs, and discovery list/detail hooks"),

    @SerialName("playback")
    PLAYBACK("playback", "Media source resolution, quality catalog, DRM contract, and real playback lifecycle"),

    @SerialName("lyrics")
    LYRICS("lyrics", "Lyric hook contract, LX lyric enhancer, and host parser verification"),

    @SerialName("library")
    LIBRARY("library", "Account library reads, podcasts, custom library/home sections, and authorized mutations"),

    @SerialName("auth")
    AUTH("auth", "Authentication state, session status, and human-interaction boundary checks"),

    @SerialName("compatibility")
    COMPATIBILITY("compatibility", "Manifest schema, host version range, network policy, and alias compatibility"),

    @SerialName("regression")
    REGRESSION("regression", "Chained opaque entity flow, cache bypass isolation, and rate-limit safety"),

    @SerialName("full")
    FULL("full", "Comprehensive non-destructive and authorized suite across all available layers"),
    ;

    companion object {
        private val byWireName: Map<String, PluginTestSuiteId> = entries.associateBy { it.wireName }

        fun fromWireName(raw: String?): PluginTestSuiteId? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWireName::get)
    }
}

/**
 * Entity categories cached behind opaque handle references inside the host-side entity ref cache.
 */
@Serializable
enum class PluginTestEntityKind(val wireName: String) {
    @SerialName("song")
    SONG("song"),

    @SerialName("album")
    ALBUM("album"),

    @SerialName("artist")
    ARTIST("artist"),

    @SerialName("playlist")
    PLAYLIST("playlist"),

    @SerialName("podcast")
    PODCAST("podcast"),

    @SerialName("podcast_episode")
    PODCAST_EPISODE("podcast_episode"),

    @SerialName("library_section")
    LIBRARY_SECTION("library_section"),

    @SerialName("lyric")
    LYRIC("lyric"),

    @SerialName("media_source")
    MEDIA_SOURCE("media_source"),

    @SerialName("qr_session")
    QR_SESSION("qr_session"),
    ;

    companion object {
        private val byWireName: Map<String, PluginTestEntityKind> = entries.associateBy { it.wireName }

        fun fromWireName(raw: String?): PluginTestEntityKind? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWireName::get)
    }
}

/**
 * Individual schema or contract assertion recorded during a plugin test step.
 */
@Serializable
data class PluginTestContractCheck(
    val checkId: String,
    val passed: Boolean,
    val expected: String,
    val actual: String,
    val message: String? = null,
)

/**
 * Static descriptor for a canonical WeiloX plugin hook or LX enhancer action.
 */
@Serializable
data class PluginTestHookDescriptor(
    val hookName: String,
    val pluginKind: PluginKind = PluginKind.PRIMARY,
    val domain: String,
    val isMutation: Boolean = false,
    val requiresAuth: Boolean = false,
    val requiresHumanInteraction: Boolean = false,
    val requiresSeedData: Boolean = false,
    val aliases: List<String> = emptyList(),
    val defaultLayers: List<PluginTestLayer> = listOf(PluginTestLayer.CONTRACT, PluginTestLayer.RUNTIME),
    val defaultSuites: List<PluginTestSuiteId> = listOf(PluginTestSuiteId.FULL),
    val requiredScopeWireName: String = "plugin_test_read",
    val description: String = "",
)

/**
 * Per-hook capability and availability assessment produced by inspecting actual plugin exports.
 */
@Serializable
data class PluginTestCapabilityEntry(
    val hookName: String,
    val exported: Boolean,
    val availability: PluginHookAvailability,
    val reason: String? = null,
    val requiredScopes: List<String> = emptyList(),
    val supportedLayers: List<PluginTestLayer> = emptyList(),
)

/**
 * Pure-JVM privacy sanitizer ensuring plugin test parameters, telemetry, and reports never leak
 * cookies, tokens, sensitive headers, plaintext `userVariables`, `sourcePayloadJson`, or DRM keys.
 */
object PluginTestSanitizer {

    private val FORBIDDEN_PARAM_KEYWORDS: List<String> = listOf(
        "cookie",
        "token",
        "authorization",
        "password",
        "passwd",
        "secret",
        "uservariables",
        "user_variables",
        "sourcepayloadjson",
        "source_payload_json",
        "sourcepayload",
        "rawpayload",
        "raw_payload",
        "drmkey",
        "drm_key",
        "licensebase64",
        "license_base64",
        "keyrequestbase64",
        "key_request_base64",
        "potoken",
        "po_token",
        "ustreamer",
        "mediabytes",
        "media_bytes",
    )

    private val PAYLOAD_JSON_REGEX = Regex(
        """(?i)"(sourcePayloadJson|source_payload_json|userVariables|user_variables|rawPayload|raw_payload|drmKey|drm_key|protectedMediaBytes)"\s*:\s*("([^"\\]*(?:\\.[^"\\]*)*)"|\{[^}]*\}|\[[^\]]*\])""",
    )

    fun isSensitiveParamKey(key: String): Boolean {
        val normalized = key.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return false
        if (PluginDiagnosticRedactor.isSensitiveHeader(normalized)) return true
        if (PluginDiagnosticRedactor.isSensitiveQueryKey(normalized)) return true
        return FORBIDDEN_PARAM_KEYWORDS.any { keyword -> normalized.contains(keyword) }
    }

    fun sanitizeParams(params: Map<String, String>): Map<String, String> {
        if (params.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>(params.size)
        for ((key, value) in params) {
            out[key] = if (isSensitiveParamKey(key)) {
                PluginDiagnosticRedactor.redactedPlaceholder(value.length)
            } else {
                sanitizeText(value)
            }
        }
        return out
    }

    fun sanitizeText(raw: String): String {
        if (raw.isEmpty()) return raw
        val redactedBase = PluginDiagnosticRedactor.redactText(raw)
        return PAYLOAD_JSON_REGEX.replace(redactedBase) { match ->
            val fieldName = match.groupValues[1]
            val fieldVal = match.groupValues[2]
            "\"$fieldName\":\"${PluginDiagnosticRedactor.redactedPlaceholder(fieldVal.length)}\""
        }
    }

    private val URL_STRIP_REGEX = Regex("""https?://[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)

    fun sanitizeOptionalText(raw: String?): String? = raw?.let(::sanitizeText)

    fun redactUrlsAndSecrets(raw: String): String {
        if (raw.isEmpty()) return raw
        val withoutUrls = URL_STRIP_REGEX.replace(raw, "[REDACTED_URL]")
        return sanitizeText(withoutUrls)
    }

    fun redactOptionalUrlsAndSecrets(raw: String?): String? = raw?.let(::redactUrlsAndSecrets)

    fun sanitizeStringList(items: List<String>): List<String> =
        if (items.isEmpty()) emptyList() else items.map(::sanitizeText)
}
