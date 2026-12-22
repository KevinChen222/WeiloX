package com.amplayer.navidrome.hygiene

/**
 * Pure comparison and canonical baseline rendering logic.
 * Enforces downward-only ratcheting (rejecting regressions, new violations, stale higher quotas,
 * obsolete entries, and ambiguous overload or rename identities without silent quota transfer).
 */
internal object HygieneBaselineComparator {

    private data class ComposableGroupKey(
        val relativePath: String,
        val functionName: String,
    ) : Comparable<ComposableGroupKey> {
        override fun compareTo(other: ComposableGroupKey): Int =
            compareValuesBy(this, other, ComposableGroupKey::relativePath, ComposableGroupKey::functionName)
    }

    private data class ParsedComposableEntry(
        val key: String,
        val group: ComposableGroupKey,
        val ordinal: Int,
        val value: Int,
    )

    fun compareBaseline(
        kind: BaselineKind,
        actualValues: Map<String, Int>,
        parsedBaseline: ParsedBaseline,
        defaultThreshold: Int = kind.defaultThreshold,
        scanErrors: List<BaselineScanError> = emptyList(),
        detailsByKey: Map<String, String> = emptyMap(),
    ): BaselineComparisonReport {
        if (scanErrors.isNotEmpty()) {
            return BaselineComparisonReport(
                kind = kind,
                defaultThreshold = defaultThreshold,
                formatErrors = parsedBaseline.formatErrors,
                scanErrors = scanErrors,
            )
        }

        val added = mutableListOf<BaselineEntryDiff>()
        val increased = mutableListOf<BaselineEntryDiff>()
        val tightenable = mutableListOf<BaselineEntryDiff>()
        val obsolete = mutableListOf<BaselineEntryDiff>()
        val manualReview = mutableListOf<BaselineEntryDiff>()

        for ((key, baselineVal) in parsedBaseline.entries) {
            val actualVal = actualValues[key]
            val coord = detailsByKey[key]
            when {
                actualVal == null -> {
                    obsolete += BaselineEntryDiff(
                        key = key,
                        oldValue = baselineVal,
                        newValue = 0,
                        action = BaselineAction.REMOVE_ENTRY,
                        detail = "Target no longer exists or has 0 findings; remove obsolete baseline entry.",
                    )
                }
                actualVal <= defaultThreshold -> {
                    obsolete += BaselineEntryDiff(
                        key = key,
                        oldValue = baselineVal,
                        newValue = actualVal,
                        action = BaselineAction.REMOVE_ENTRY,
                        detail = "Actual $actualVal is within default threshold $defaultThreshold; remove obsolete baseline entry.",
                    )
                }
                actualVal > baselineVal -> {
                    val locSuffix = if (coord != null) " at [$coord]" else ""
                    increased += BaselineEntryDiff(
                        key = key,
                        oldValue = baselineVal,
                        newValue = actualVal,
                        action = BaselineAction.REJECT_REGRESSION,
                        detail = "Actual $actualVal exceeded baseline $baselineVal$locSuffix. Do not raise the baseline.",
                    )
                }
                actualVal < baselineVal -> {
                    tightenable += BaselineEntryDiff(
                        key = key,
                        oldValue = baselineVal,
                        newValue = actualVal,
                        action = BaselineAction.TIGHTEN_VALUE,
                        detail = "Tighten baseline from $baselineVal to $actualVal; keeping stale quota is rejected.",
                    )
                }
            }
        }

        for ((key, actualVal) in actualValues.entries.sortedBy { it.key }) {
            if (key in parsedBaseline.entries) continue
            if (actualVal > defaultThreshold) {
                val coord = detailsByKey[key]
                val locSuffix = if (coord != null) " at [$coord]" else ""
                added += BaselineEntryDiff(
                    key = key,
                    oldValue = defaultThreshold,
                    newValue = actualVal,
                    action = BaselineAction.REJECT_NEW_VIOLATION,
                    detail = "New entry actual $actualVal exceeded default threshold $defaultThreshold$locSuffix.",
                )
            }
        }

        val deletedObsolete = obsolete.filter { it.newValue == 0 }
        if (added.isNotEmpty() && deletedObsolete.isNotEmpty()) {
            val matchedPairs = linkedSetOf<Pair<BaselineEntryDiff, BaselineEntryDiff>>()
            for (addedDiff in added) {
                val addedBase = addedDiff.key.substringAfterLast('/')
                for (obsoleteDiff in deletedObsolete) {
                    val obsoleteBase = obsoleteDiff.key.substringAfterLast('/')
                    if (addedBase == obsoleteBase || addedDiff.newValue == obsoleteDiff.oldValue) {
                        matchedPairs += obsoleteDiff to addedDiff
                    }
                }
            }
            val pairsToReport = if (matchedPairs.isNotEmpty()) {
                matchedPairs.toList()
            } else {
                listOf(deletedObsolete.first() to added.first())
            }
            for ((oldDiff, newDiff) in pairsToReport) {
                manualReview += formatRenameReview(oldDiff, newDiff, "rename or move")
            }
        }

        return BaselineComparisonReport(
            kind = kind,
            defaultThreshold = defaultThreshold,
            added = added,
            increased = increased,
            tightenable = tightenable,
            obsolete = obsolete,
            manualReview = manualReview,
            formatErrors = parsedBaseline.formatErrors,
            scanErrors = scanErrors,
        )
    }

    fun compareComposableBaseline(
        allComposables: List<ComposableParamInfo>,
        parsedBaseline: ParsedBaseline,
        defaultThreshold: Int = BaselineKind.COMPOSABLE_PARAM_COUNT.defaultThreshold,
        scanErrors: List<BaselineScanError> = emptyList(),
    ): BaselineComparisonReport {
        if (scanErrors.isNotEmpty()) {
            return BaselineComparisonReport(
                kind = BaselineKind.COMPOSABLE_PARAM_COUNT,
                defaultThreshold = defaultThreshold,
                formatErrors = parsedBaseline.formatErrors,
                scanErrors = scanErrors,
            )
        }

        val actualGroups = linkedMapOf<ComposableGroupKey, MutableList<ComposableParamInfo>>()
        for (info in allComposables) {
            val group = ComposableGroupKey(info.relativePath, info.functionName)
            actualGroups.getOrPut(group) { mutableListOf() } += info
        }

        val entryLineByKey = parsedBaseline.lines
            .filterIsInstance<BaselineLine.Entry>()
            .associateBy { it.key }
        val formatErrors = parsedBaseline.formatErrors.toMutableList()
        val baselineGroups = linkedMapOf<ComposableGroupKey, MutableList<ParsedComposableEntry>>()
        for ((key, value) in parsedBaseline.entries) {
            val parsedEntry = parseComposableKey(key, value)
            if (parsedEntry == null) {
                val entryLine = entryLineByKey[key]
                formatErrors += BaselineFormatError(
                    sourceName = parsedBaseline.sourceName,
                    lineNumber = entryLine?.lineNumber ?: 1,
                    rawLine = entryLine?.rawText ?: "$key=$value",
                    reason = "Malformed @Composable baseline key '$key' (expected <path.kt>::<functionName>[#N])",
                )
                continue
            }
            baselineGroups.getOrPut(parsedEntry.group) { mutableListOf() } += parsedEntry
        }

        val added = mutableListOf<BaselineEntryDiff>()
        val increased = mutableListOf<BaselineEntryDiff>()
        val tightenable = mutableListOf<BaselineEntryDiff>()
        val obsolete = mutableListOf<BaselineEntryDiff>()
        val manualReview = mutableListOf<BaselineEntryDiff>()

        val allGroups = (actualGroups.keys + baselineGroups.keys).sorted()
        for (group in allGroups) {
            val actuals = actualGroups[group].orEmpty()
            val overLimit = actuals.filter { it.paramCount > defaultThreshold }
            val baseList = baselineGroups[group].orEmpty().sortedBy { it.ordinal }

            val isSingleNonOverloaded = actuals.size <= 1 &&
                baseList.size <= 1 &&
                baseList.all { it.ordinal == 1 }

            if (isSingleNonOverloaded) {
                val base = baseList.firstOrNull()
                val actual = actuals.firstOrNull()
                val canonicalKey = "${group.relativePath}::${group.functionName}"
                when {
                    base == null && overLimit.size == 1 -> {
                        val info = overLimit.first()
                        added += BaselineEntryDiff(
                            key = canonicalKey,
                            oldValue = defaultThreshold,
                            newValue = info.paramCount,
                            action = BaselineAction.REJECT_NEW_VIOLATION,
                            detail = "${info.relativePath}:${info.lineNumber} — @Composable ${info.functionName} has ${info.paramCount} params (limit: $defaultThreshold).",
                        )
                    }
                    base != null && actual == null -> {
                        obsolete += BaselineEntryDiff(
                            key = base.key,
                            oldValue = base.value,
                            newValue = 0,
                            action = BaselineAction.REMOVE_ENTRY,
                            detail = "@Composable ${group.functionName} no longer exists in ${group.relativePath}; remove obsolete baseline entry.",
                        )
                    }
                    base != null && actual != null && actual.paramCount <= defaultThreshold -> {
                        obsolete += BaselineEntryDiff(
                            key = base.key,
                            oldValue = base.value,
                            newValue = actual.paramCount,
                            action = BaselineAction.REMOVE_ENTRY,
                            detail = "${actual.relativePath}:${actual.lineNumber} — @Composable ${actual.functionName} dropped to ${actual.paramCount} params (<= $defaultThreshold); remove obsolete baseline entry.",
                        )
                    }
                    base != null && actual != null && actual.paramCount > base.value -> {
                        increased += BaselineEntryDiff(
                            key = base.key,
                            oldValue = base.value,
                            newValue = actual.paramCount,
                            action = BaselineAction.REJECT_REGRESSION,
                            detail = "${actual.relativePath}:${actual.lineNumber} — @Composable ${actual.functionName} has ${actual.paramCount} params (baseline: ${base.value}).",
                        )
                    }
                    base != null && actual != null && actual.paramCount < base.value -> {
                        tightenable += BaselineEntryDiff(
                            key = base.key,
                            oldValue = base.value,
                            newValue = actual.paramCount,
                            action = BaselineAction.TIGHTEN_VALUE,
                            detail = "${actual.relativePath}:${actual.lineNumber} — tighten baseline from ${base.value} to ${actual.paramCount}; keeping stale quota is rejected.",
                        )
                    }
                }
                continue
            }

            // Conservative multi-overload handling: #N ordinal keys cannot distinguish reordered,
            // deleted, or partially <=15 overloads, so never allow silent quota inheritance.
            if (overLimit.isEmpty()) {
                for (base in baseList) {
                    val newVal = if (actuals.isEmpty()) 0 else actuals.maxOf { it.paramCount }
                    obsolete += BaselineEntryDiff(
                        key = base.key,
                        oldValue = base.value,
                        newValue = newVal,
                        action = BaselineAction.REMOVE_ENTRY,
                        detail = "All @Composable ${group.functionName} overloads in ${group.relativePath} are deleted or <= $defaultThreshold params; remove obsolete baseline entry.",
                    )
                }
                continue
            }

            if (baseList.isEmpty()) {
                overLimit.forEachIndexed { idx, info ->
                    val key = composableKey(group.relativePath, group.functionName, idx + 1)
                    added += BaselineEntryDiff(
                        key = key,
                        oldValue = defaultThreshold,
                        newValue = info.paramCount,
                        action = BaselineAction.REJECT_NEW_VIOLATION,
                        detail = "${info.relativePath}:${info.lineNumber} — @Composable ${info.functionName} overload #${idx + 1} has ${info.paramCount} params (limit: $defaultThreshold).",
                    )
                }
                continue
            }

            val expectedOrdinals = (1..baseList.size).toList()
            val isContiguous = baseList.map { it.ordinal } == expectedOrdinals
            val isExactUnchanged = isContiguous &&
                actuals.size == overLimit.size &&
                overLimit.size == baseList.size &&
                overLimit.zip(baseList).all { (actualInfo, baseEntry) -> actualInfo.paramCount == baseEntry.value }

            if (isExactUnchanged) {
                continue
            }

            if (overLimit.size > baseList.size) {
                for (idx in baseList.size until overLimit.size) {
                    val info = overLimit[idx]
                    added += BaselineEntryDiff(
                        key = composableKey(group.relativePath, group.functionName, idx + 1),
                        oldValue = defaultThreshold,
                        newValue = info.paramCount,
                        action = BaselineAction.REJECT_NEW_VIOLATION,
                        detail = "${info.relativePath}:${info.lineNumber} — additional over-limit @Composable ${info.functionName} overload has ${info.paramCount} params (limit: $defaultThreshold).",
                    )
                }
            }

            val minBaseline = baseList.minOf { it.value }
            if (overLimit.size == baseList.size && isContiguous) {
                overLimit.zip(baseList).forEach { (info, base) ->
                    if (info.paramCount > base.value) {
                        increased += BaselineEntryDiff(
                            key = base.key,
                            oldValue = base.value,
                            newValue = info.paramCount,
                            action = BaselineAction.REJECT_REGRESSION,
                            detail = "${info.relativePath}:${info.lineNumber} — @Composable ${info.functionName} has ${info.paramCount} params (exceeded ${base.key}=${base.value}).",
                        )
                    }
                }
            } else {
                overLimit.forEachIndexed { idx, info ->
                    if (info.paramCount > minBaseline) {
                        increased += BaselineEntryDiff(
                            key = composableKey(group.relativePath, group.functionName, idx + 1),
                            oldValue = minBaseline,
                            newValue = info.paramCount,
                            action = BaselineAction.REJECT_REGRESSION,
                            detail = "${info.relativePath}:${info.lineNumber} — @Composable ${info.functionName} has ${info.paramCount} params, exceeding conservative minimum overload baseline $minBaseline (refusing to inherit another overload's higher quota).",
                        )
                    }
                }
            }

            val reason = when {
                !isContiguous -> "non-contiguous #N baseline indices"
                actuals.size > overLimit.size -> "partial <=$defaultThreshold overload drop causes #N ordinal drift"
                overLimit.size != baseList.size -> "same-name overload deletion or over-limit count mismatch"
                else -> "overload parameter change or reorder cannot prove 1-to-1 identity"
            }
            val actualDesc = actuals.joinToString(", ") { "L${it.lineNumber}:${it.paramCount}" }
            val baselineDesc = baseList.joinToString(", ") { "${it.key}=${it.value}" }
            for (base in baseList) {
                manualReview += BaselineEntryDiff(
                    key = base.key,
                    oldValue = base.value,
                    newValue = overLimit.firstOrNull()?.paramCount,
                    action = BaselineAction.MANUAL_REVIEW_REQUIRED,
                    detail = "Overload group ${group.relativePath}::${group.functionName} requires manual review ($reason; actual=[$actualDesc], baseline=[$baselineDesc]); quota inheritance is forbidden.",
                )
            }
        }

        val deletedObsolete = obsolete.filter { it.newValue == 0 }
        if (added.isNotEmpty() && deletedObsolete.isNotEmpty()) {
            for (addedDiff in added) {
                val addedFn = addedDiff.key.substringAfter("::").substringBefore("#")
                for (obsoleteDiff in deletedObsolete) {
                    val obsoleteFn = obsoleteDiff.key.substringAfter("::").substringBefore("#")
                    if (addedFn == obsoleteFn || addedDiff.newValue == obsoleteDiff.oldValue) {
                        manualReview += formatRenameReview(obsoleteDiff, addedDiff, "file rename or Composable move")
                    }
                }
            }
        }

        return BaselineComparisonReport(
            kind = BaselineKind.COMPOSABLE_PARAM_COUNT,
            defaultThreshold = defaultThreshold,
            added = added,
            increased = increased,
            tightenable = tightenable,
            obsolete = obsolete,
            manualReview = manualReview,
            formatErrors = formatErrors,
            scanErrors = scanErrors,
        )
    }

    fun renderTightenedBaseline(
        parsedBaseline: ParsedBaseline,
        report: BaselineComparisonReport,
    ): String {
        require(report.canAutoTighten) {
            "Refusing to render tightened baseline for ${report.kind.fileName}: report is not eligible for auto-tightening."
        }
        val tightenByKey = report.tightenable.associate { diff ->
            val newVal = requireNotNull(diff.newValue) { "Missing newValue for tightenable key ${diff.key}" }
            val oldVal = requireNotNull(diff.oldValue) { "Missing oldValue for tightenable key ${diff.key}" }
            require(newVal < oldVal && newVal > report.defaultThreshold) {
                "Invalid tightening delta for ${diff.key}: old=$oldVal, new=$newVal, threshold=${report.defaultThreshold}"
            }
            diff.key to newVal
        }
        val obsoleteKeys = report.obsolete.map { it.key }.toSet()

        val renderedLines = mutableListOf<String>()
        for (line in parsedBaseline.lines) {
            when (line) {
                is BaselineLine.Trivia -> renderedLines += line.rawText
                is BaselineLine.Entry -> {
                    if (line.key in obsoleteKeys) continue
                    val tightened = tightenByKey[line.key]
                    if (tightened != null) {
                        renderedLines += "${line.key}=$tightened"
                    } else {
                        renderedLines += "${line.key}=${line.value}"
                    }
                }
                is BaselineLine.Invalid -> {
                    error("Unexpected invalid line while rendering ${parsedBaseline.sourceName}:${line.lineNumber}")
                }
            }
        }
        return if (renderedLines.isEmpty()) {
            ""
        } else {
            renderedLines.joinToString("\n") + "\n"
        }
    }

    private fun formatRenameReview(oldDiff: BaselineEntryDiff, newDiff: BaselineEntryDiff, label: String): BaselineEntryDiff =
        BaselineEntryDiff(
            key = "${oldDiff.key} -> ${newDiff.key}",
            oldValue = oldDiff.oldValue,
            newValue = newDiff.newValue,
            action = BaselineAction.MANUAL_REVIEW_REQUIRED,
            detail = "Possible $label between '${oldDiff.key}' and '${newDiff.key}'; verify both keys manually (no silent quota transfer).",
        )

    private fun composableKey(relativePath: String, functionName: String, ordinal: Int): String =
        if (ordinal == 1) "$relativePath::$functionName" else "$relativePath::$functionName#$ordinal"

    private fun parseComposableKey(key: String, value: Int): ParsedComposableEntry? {
        val sep = key.indexOf("::")
        if (sep <= 0 || sep != key.lastIndexOf("::")) return null
        val path = key.substring(0, sep)
        if (!path.endsWith(".kt")) return null
        val funcSpec = key.substring(sep + 2)
        if (funcSpec.isEmpty()) return null
        val hashIdx = funcSpec.indexOf('#')
        return if (hashIdx < 0) {
            ParsedComposableEntry(
                key = key,
                group = ComposableGroupKey(path, funcSpec),
                ordinal = 1,
                value = value,
            )
        } else {
            val funcName = funcSpec.substring(0, hashIdx)
            val ordinal = funcSpec.substring(hashIdx + 1).toIntOrNull() ?: return null
            if (funcName.isEmpty() || ordinal < 2) return null
            ParsedComposableEntry(
                key = key,
                group = ComposableGroupKey(path, funcName),
                ordinal = ordinal,
                value = value,
            )
        }
    }
}
