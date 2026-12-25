package com.amplayer.navidrome.core.automation.navigation

import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import java.util.Locale

internal sealed interface CandidateResolution {
    data object None : CandidateResolution
    data class Resolved(val candidate: UiCandidateItem) : CandidateResolution
    data class Ambiguous(val candidates: List<UiCandidateItem>) : CandidateResolution
    data class NotFound(val candidates: List<UiCandidateItem>, val reason: String) : CandidateResolution
}

internal data class WaitEval(
    val met: Boolean,
    val expected: String,
    val actual: String,
)

/**
 * Pure helpers for duplicate candidate disambiguation, wait-condition evaluation,
 * property assertions, and standardized [UiNavigationResult] construction.
 */
internal object UiAutomationSupport {

    private val NON_ASSERTION_KEYS: Set<String> = setOf(
        "target", "targetId", "requestId", "expectedRevision", "via", "align", "offsetDp",
        "playlistId", "trackId", "albumId", "artistId", "genreId", "podcastId", "sectionId",
        "itemId", "entryId", "occurrence", "index", "title", "query", "tabId", "tab", "pluginId",
        "serverId", "packageId", "instanceId", "stickyState",
    )

    fun resolvePluginScopeKey(args: Map<String, String>): String {
        args["pluginId"]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.removePrefix("plugin:") }
        args["serverId"]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it.removePrefix("plugin:") }
        val pkg = args["packageId"]?.trim()?.takeIf { it.isNotEmpty() } ?: return ""
        val inst = args["instanceId"]?.trim()?.takeIf { it.isNotEmpty() }
        return if (inst != null) "$pkg@$inst" else pkg
    }

    fun buildPluginDetailParams(args: Map<String, String>): Map<String, String> = buildMap {
        val scopeKey = resolvePluginScopeKey(args)
        if (scopeKey.isNotEmpty()) put("pluginId", scopeKey)
        args["serverId"]?.trim()?.takeIf { it.isNotEmpty() }?.let { put("serverId", it) }
        args["packageId"]?.trim()?.takeIf { it.isNotEmpty() }?.let { put("packageId", it) }
        args["instanceId"]?.trim()?.takeIf { it.isNotEmpty() }?.let { put("instanceId", it) }
    }

    /**
     * Resolves duplicate candidates strictly in order: `entryId` -> 1-based `occurrence` ->
     * [CandidateResolution.Ambiguous]. Never defaults to the first item when multiple match.
     */
    fun resolveDuplicateCandidate(
        candidates: List<UiCandidateItem>,
        params: Map<String, String>,
    ): CandidateResolution {
        if (candidates.isEmpty()) return CandidateResolution.None
        val requestedEntryId = params["entryId"]?.trim()?.takeIf { it.isNotEmpty() }
        val rawOccurrence = params["occurrence"]?.trim()?.takeIf { it.isNotEmpty() }

        if (candidates.size == 1) {
            val single = candidates.single()
            if (requestedEntryId != null && single.entryId != requestedEntryId) {
                return CandidateResolution.NotFound(candidates, "No candidate matches entryId '$requestedEntryId'")
            }
            val occ = rawOccurrence?.toIntOrNull()
            if (rawOccurrence != null && (occ == null || (occ != single.occurrence && occ != 1))) {
                return CandidateResolution.NotFound(candidates, "Occurrence '$rawOccurrence' is out of range")
            }
            return CandidateResolution.Resolved(single)
        }

        if (requestedEntryId != null) {
            val match = candidates.firstOrNull { it.entryId == requestedEntryId }
            return if (match != null) {
                CandidateResolution.Resolved(match)
            } else {
                CandidateResolution.NotFound(candidates, "No candidate matches entryId '$requestedEntryId' among ${candidates.size} items")
            }
        }
        if (rawOccurrence != null) {
            val occurrence = rawOccurrence.toIntOrNull()
            if (occurrence == null || occurrence < 1) {
                return CandidateResolution.NotFound(candidates, "Invalid 1-based occurrence '$rawOccurrence'")
            }
            val match = candidates.firstOrNull { it.occurrence == occurrence } ?: candidates.getOrNull(occurrence - 1)
            return if (match != null) {
                CandidateResolution.Resolved(match)
            } else {
                CandidateResolution.NotFound(candidates, "Occurrence $occurrence exceeds ${candidates.size} matching candidates")
            }
        }
        return CandidateResolution.Ambiguous(candidates)
    }

    fun checkDisambiguation(
        requestId: String,
        targetId: String,
        args: Map<String, String>,
        snapshot: UiHostSnapshot,
        candidates: List<UiCandidateItem>,
        steps: List<UiNavStepRecord> = emptyList(),
        onResolved: (UiCandidateItem) -> Unit,
    ): UiNavigationResult? = when (val res = resolveDuplicateCandidate(candidates, args)) {
        CandidateResolution.None -> null
        is CandidateResolution.Resolved -> {
            onResolved(res.candidate)
            null
        }
        is CandidateResolution.Ambiguous -> ambiguousResult(
            requestId, targetId, args, snapshot, snapshot, steps, null, res.candidates,
        )
        is CandidateResolution.NotFound -> failureResult(
            requestId = requestId, targetId = targetId, args = args,
            from = snapshot.currentPage, page = snapshot.currentPage, revision = snapshot.revision,
            steps = steps, candidates = res.candidates,
            errorCode = UiNavErrorCodes.TARGET_NOT_FOUND, message = res.reason,
        )
    }

    fun ambiguousResult(
        requestId: String,
        targetId: String,
        args: Map<String, String>,
        initialSnapshot: UiHostSnapshot,
        currentSnapshot: UiHostSnapshot,
        steps: List<UiNavStepRecord>,
        failedStep: Int?,
        candidates: List<UiCandidateItem>,
    ): UiNavigationResult = failureResult(
        requestId = requestId, targetId = targetId, args = args,
        from = initialSnapshot.currentPage, page = currentSnapshot.currentPage, revision = currentSnapshot.revision,
        steps = steps, failedStep = failedStep, candidates = candidates,
        status = UiNavErrorCodes.AMBIGUOUS_TARGET,
        errorCode = UiNavErrorCodes.AMBIGUOUS_TARGET,
        message = "Multiple items (${candidates.size}) match '$targetId'; specify entryId or 1-based occurrence",
    )

    fun failureResult(
        requestId: String? = null,
        targetId: String,
        args: Map<String, String> = emptyMap(),
        from: String? = null,
        page: String? = null,
        revision: Long = 0L,
        steps: List<UiNavStepRecord> = emptyList(),
        failedStep: Int? = null,
        candidates: List<UiCandidateItem> = emptyList(),
        status: String = UiNavStatuses.FAILED,
        navigationStatus: String = UiNavStatuses.FAILED,
        errorCode: String,
        message: String,
    ): UiNavigationResult = UiNavigationResult(
        requestId = requestId, ok = false, status = status, navigationStatus = navigationStatus,
        revision = revision, from = from, page = page, targetId = targetId, args = args,
        steps = steps, actionExecuted = false, candidates = candidates,
        failedStep = failedStep, errorCode = errorCode, message = message,
    )

    fun evaluateWaitCondition(
        condition: String,
        targetId: String?,
        extras: Map<String, String>,
        snapshot: UiHostSnapshot,
        inspection: UiTargetInspection?,
    ): WaitEval = when (condition.trim().lowercase(Locale.ROOT)) {
        "visible" -> {
            val actual = inspection?.visible == true && !inspection.occluded
            WaitEval(actual, "true", actual.toString())
        }
        "gone", "not_visible" -> {
            val actual = inspection == null || !inspection.visible
            WaitEval(actual, "gone", if (actual) "gone" else "visible")
        }
        "enabled" -> {
            val actual = inspection?.enabled == true
            WaitEval(actual, "true", actual.toString())
        }
        "settled" -> {
            val actual = snapshot.settled && (inspection == null || inspection.settled)
            WaitEval(actual, "true", actual.toString())
        }
        "page" -> {
            val expected = extras["page"]?.trim()?.takeIf { it.isNotEmpty() } ?: targetId?.trim().orEmpty()
            WaitEval(snapshot.currentPage == expected, expected, snapshot.currentPage)
        }
        "menu_open" -> {
            val expectedOwner = extras["menuOwner"]?.trim()?.takeIf { it.isNotEmpty() }
            val actualOwner = snapshot.openMenuOwner
            val met = if (expectedOwner != null) actualOwner == expectedOwner else !actualOwner.isNullOrBlank()
            WaitEval(met, expectedOwner ?: "open", actualOwner ?: "closed")
        }
        "menu_closed" -> {
            val actualOwner = snapshot.openMenuOwner
            WaitEval(actualOwner.isNullOrBlank(), "closed", actualOwner ?: "closed")
        }
        "checked" -> {
            val expected = extras["expected"]?.trim()?.lowercase(Locale.ROOT) ?: "true"
            val actual = inspection?.checked?.toString() ?: "null"
            WaitEval(actual == expected, expected, actual)
        }
        "selected" -> {
            val expected = extras["expected"]?.trim()?.lowercase(Locale.ROOT) ?: "true"
            val actual = inspection?.selected?.toString() ?: "null"
            WaitEval(actual == expected, expected, actual)
        }
        else -> WaitEval(false, condition, "unsupported_condition")
    }

    fun evaluateAssertions(
        extras: Map<String, String>,
        snapshot: UiHostSnapshot,
        inspection: UiTargetInspection,
    ): List<UiAssertCheck> {
        val checks = mutableListOf<UiAssertCheck>()
        for ((key, rawExpected) in extras) {
            if (key in NON_ASSERTION_KEYS) continue
            val expected = rawExpected.trim()
            val actual: String? = when (key) {
                "visible" -> inspection.visible.toString()
                "enabled" -> inspection.enabled.toString()
                "checked" -> inspection.checked?.toString()
                "selected" -> inspection.selected?.toString()
                "occluded" -> inspection.occluded.toString()
                "settled" -> (snapshot.settled && inspection.settled).toString()
                "label" -> inspection.label
                "page" -> snapshot.currentPage
                "menuOwner" -> inspection.menuOwner ?: snapshot.openMenuOwner
                "entryId" -> inspection.entryId
                "stickyPinned" -> inspection.stickyMetrics?.isPinned?.toString()
                else -> inspection.properties[key.removePrefix("prop.")]
            }
            val passed = when (key) {
                "visible", "enabled", "checked", "selected", "occluded", "settled", "stickyPinned" ->
                    actual?.lowercase(Locale.ROOT) == expected.lowercase(Locale.ROOT)
                else -> actual == expected
            }
            checks += UiAssertCheck(key, expected, actual, passed)
        }
        if (checks.isEmpty()) {
            checks += UiAssertCheck("visible", "true", inspection.visible.toString(), inspection.visible)
        }
        return checks
    }
}
