package com.amplayer.navidrome.hygiene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoroutineCancellationScannerTest {

    private fun scan(source: String, path: String = "app/src/main/kotlin/Fixture.kt"): List<CoroutineCancellationFinding> {
        val stripped = KotlinHygieneScanner.stripCommentsAndStrings(source)
        return KotlinHygieneScanner.scanCoroutineCancellationFindings(path, source, stripped)
    }

    @Test
    fun sampleAUnrelatedCancellationExceptionAfterBareRunCatchingDoesNotExemptIt() {
        val source = """
            package demo
            import kotlinx.coroutines.CancellationException
            suspend fun sampleA() {
                runCatching { work() }
                other(CancellationException())
            }
        """.trimIndent()

        val findings = scan(source)
        assertEquals(listOf(CoroutineFindingKind.RUN_CATCHING to 4), findings.map { it.kind to it.lineNumber })
    }

    @Test
    fun sampleBLoggingCaughtCancellationExceptionWithoutRethrowIsFlagged() {
        val source = """
            package demo
            import kotlinx.coroutines.CancellationException
            suspend fun sampleB() {
                try {
                    work()
                } catch (e: Throwable) {
                    if (e is CancellationException) log(e)
                }
            }
        """.trimIndent()

        val findings = scan(source)
        assertEquals(listOf(CoroutineFindingKind.BROAD_CATCH to 6), findings.map { it.kind to it.lineNumber })
    }

    @Test
    fun sampleCExplicitCancellationRethrowIsAccepted() {
        val source = """
            package demo
            import kotlinx.coroutines.CancellationException
            suspend fun sampleC() {
                try {
                    work()
                } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    log(e)
                }
            }
        """.trimIndent()

        assertTrue(scan(source).isEmpty())
    }

    @Test
    fun ensureActiveOnlyInBroadCatchDoesNotSubstituteForRethrowingCaughtCancellation() {
        val source = """
            package demo
            import kotlinx.coroutines.currentCoroutineContext
            import kotlinx.coroutines.ensureActive
            suspend fun onlyLivenessCheck() {
                try {
                    work()
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    log(e)
                }
            }
        """.trimIndent()

        val findings = scan(source)
        assertEquals(listOf(CoroutineFindingKind.BROAD_CATCH to 7), findings.map { it.kind to it.lineNumber })
    }

    @Test
    fun timeoutCancellationPrecedingCatchDoesNotExemptSubsequentBroadCatch() {
        val source = """
            package demo
            import kotlinx.coroutines.TimeoutCancellationException
            suspend fun onlyTimeoutCaught() {
                try {
                    work()
                } catch (timeout: TimeoutCancellationException) {
                    log(timeout)
                } catch (e: Exception) {
                    log(e)
                }
            }
        """.trimIndent()

        val findings = scan(source)
        assertEquals(listOf(CoroutineFindingKind.BROAD_CATCH to 8), findings.map { it.kind to it.lineNumber })
    }

    @Test
    fun bracelessConditionalThrowIsDistinguishedFromUnconditionalTopLevelThrow() {
        val conditionalSource = """
            package demo
            suspend fun conditionalRethrow(flag: Boolean) {
                try {
                    work()
                } catch (e: Exception) {
                    if (flag) throw e
                    log(e)
                }
            }
        """.trimIndent()

        val conditionalMultilineSource = """
            package demo
            suspend fun conditionalMultiline(flag: Boolean) {
                try {
                    work()
                } catch (e: Exception) {
                    if (flag)
                        throw e
                    log(e)
                }
            }
        """.trimIndent()

        val elvisThrowSource = """
            package demo
            suspend fun elvisThrow(fallback: String?) {
                try {
                    work()
                } catch (e: Exception) {
                    val msg = fallback ?: throw e
                    log(msg)
                }
            }
        """.trimIndent()

        val unconditionalSource = """
            package demo
            suspend fun unconditionalRethrow(flag: Boolean) {
                try {
                    work()
                } catch (e: Exception) {
                    if (flag) {
                        log(e)
                    }
                    throw e
                }
            }
        """.trimIndent()

        assertEquals(listOf(CoroutineFindingKind.BROAD_CATCH to 5), scan(conditionalSource).map { it.kind to it.lineNumber })
        assertEquals(listOf(CoroutineFindingKind.BROAD_CATCH to 5), scan(conditionalMultilineSource).map { it.kind to it.lineNumber })
        assertEquals(listOf(CoroutineFindingKind.BROAD_CATCH to 5), scan(elvisThrowSource).map { it.kind to it.lineNumber })
        assertTrue(scan(unconditionalSource).isEmpty())
    }

    @Test
    fun commentsAndStringLiteralsIncludingRawStringsAreIgnored() {
        val source = """
            package demo
            suspend fun ignoredText() {
                // runCatching { work() }
                /* try { work() } catch (e: Throwable) { log(e) } */
                val single = "runCatching { work() } catch (e: Exception) { }"
                val raw = ${"\"\"\""}
                    runCatching { work() }
                    try { work() } catch (e: Throwable) { log(e) }
                ${"\"\"\""}
                log(single + raw)
            }
        """.trimIndent()

        assertTrue(scan(source).isEmpty())
    }

    @Test
    fun nestedTryCatchExpressionBodyMultilineGenericsLabeledReturnAndReceivers() {
        val source = """
            package demo
            import kotlinx.coroutines.CancellationException
            suspend fun <
                T : Any,
                R,
            > multiLineGeneric(item: T): R {
                try {
                    try {
                        work(item)
                    } catch (inner: Exception) {
                        log(inner)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (outer: Throwable) {
                    log(outer)
                }
                return compute(item)
            }

            suspend fun expressionBody() =
                runCatching {
                    return@runCatching work()
                }

            suspend fun receiverQualified(host: Any) {
                host.runCatching { work() }
                runSuspendCatching { work() }
            }
        """.trimIndent()

        assertEquals(
            listOf(
                CoroutineFindingKind.RUN_CATCHING to 22,
                CoroutineFindingKind.RUN_CATCHING to 27,
                CoroutineFindingKind.BROAD_CATCH to 10,
            ),
            scan(source).map { it.kind to it.lineNumber },
        )
    }

    @Test
    fun nestedNonSuspendDeclarationsAndAnonymousObjectsAreExcludedWhileBuildersAreScanned() {
        val source = """
            package demo
            import kotlinx.coroutines.CoroutineScope
            import kotlinx.coroutines.Dispatchers
            import kotlinx.coroutines.launch
            import kotlinx.coroutines.withContext

            suspend fun outerSuspend() {
                fun localSyncHelper() {
                    runCatching { syncWork() }
                }
                val callback = object : Runnable {
                    val initial = runCatching { syncInit() }
                    override fun run() {
                        runCatching { syncCallback() }
                    }
                }
                localSyncHelper()
                callback.run()
            }

            fun regularHost(scope: CoroutineScope) {
                scope.launch(Dispatchers.IO) label@{
                    runCatching {
                        return@runCatching work()
                    }
                    if (done()) return@launch
                }
            }

            fun <T> launch(value: T) {
                runCatching { syncLaunchNamedFunction(value) }
            }

            suspend fun withContextBuilder() = withContext(Dispatchers.IO) {
                try {
                    work()
                } catch (e: Exception) {
                    log(e)
                }
            }
        """.trimIndent()

        assertEquals(
            listOf(
                CoroutineFindingKind.RUN_CATCHING to 23,
                CoroutineFindingKind.BROAD_CATCH to 37,
            ),
            scan(source).map { it.kind to it.lineNumber },
        )
    }

    @Test
    fun whenBranchNegatedIfElseAndBlockIfCancellationRethrowsAreAccepted() {
        val source = """
            package demo
            import kotlinx.coroutines.CancellationException
            suspend fun acceptedForms() {
                try {
                    work()
                } catch (e: Throwable) {
                    if (e is CancellationException) {
                        log(e)
                        throw e
                    }
                    log(e)
                }

                try {
                    work()
                } catch (e: Throwable) {
                    if (e !is CancellationException) {
                        log(e)
                    } else {
                        throw e
                    }
                }

                try {
                    work()
                } catch (e: Throwable) {
                    when (e) {
                        is CancellationException -> throw e
                        else -> log(e)
                    }
                }
            }
        """.trimIndent()

        assertTrue(scan(source).isEmpty())
    }

    @Test
    fun allCommonCoroutineBuildersAreScannedForBareRunCatchingAndBroadCatch() {
        val source = """
            package demo
            import kotlinx.coroutines.*
            import kotlinx.coroutines.flow.flow
            import androidx.compose.runtime.LaunchedEffect
            import androidx.compose.runtime.produceState

            fun builders(scope: CoroutineScope) {
                scope.async { runCatching { work() } }
                runBlocking { try { work() } catch (e: Exception) { log(e) } }
                flow { runCatching { emit(1) } }
                LaunchedEffect(Unit) { runCatching { work() } }
                produceState(0) { try { work() } catch (e: Throwable) { log(e) } }
            }

            suspend fun scopingBuilders() {
                coroutineScope { runCatching { work() } }
                supervisorScope { withTimeout(1000L) { runCatching { work() } } }
                withTimeoutOrNull(1000L) { try { work() } catch (e: Exception) { log(e) } }
            }
        """.trimIndent()

        assertEquals(
            listOf(
                CoroutineFindingKind.RUN_CATCHING to 8,
                CoroutineFindingKind.RUN_CATCHING to 10,
                CoroutineFindingKind.RUN_CATCHING to 11,
                CoroutineFindingKind.RUN_CATCHING to 16,
                CoroutineFindingKind.RUN_CATCHING to 17,
                CoroutineFindingKind.BROAD_CATCH to 9,
                CoroutineFindingKind.BROAD_CATCH to 12,
                CoroutineFindingKind.BROAD_CATCH to 18,
            ),
            scan(source).map { it.kind to it.lineNumber },
        )
    }

    @Test
    fun advisoryScannerFlagsExplicitCancellationCatchesWithoutRethrowAndAcceptsRethrows() {
        val source = """
            package demo
            import kotlinx.coroutines.CancellationException
            import kotlinx.coroutines.TimeoutCancellationException
            suspend fun explicitCatches() {
                try {
                    work()
                } catch (ce: CancellationException) {
                    log(ce)
                } catch (e: Exception) {
                    log(e)
                }

                try {
                    work()
                } catch (ce: CancellationException) {
                    log(ce)
                    throw ce
                } catch (e: Exception) {
                    log(e)
                }

                try {
                    work()
                } catch (timeout: TimeoutCancellationException) {
                    log(timeout)
                }
            }
        """.trimIndent()

        val stripped = KotlinHygieneScanner.stripCommentsAndStrings(source)
        val reviewItems = KotlinHygieneScanner.scanExplicitCancellationCatchesWithoutRethrow(
            "app/src/main/kotlin/ExplicitCeFixture.kt",
            source,
            stripped,
        )
        assertEquals(listOf(7), reviewItems.map { it.lineNumber })
    }

    @Test
    fun realRepositoryHasZeroBlockingFindingsAndExactlyOneAdvisoryExplicitCancellationCatch() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val blocking = mutableListOf<String>()
        val advisory = mutableListOf<String>()

        for (file in KotlinHygieneScanner.productionKotlinFiles(repoRoot)) {
            val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
            val raw = file.readText()
            val stripped = KotlinHygieneScanner.stripCommentsAndStrings(raw)
            KotlinHygieneScanner.scanCoroutineCancellationFindings(relPath, raw, stripped).forEach {
                blocking += "${it.relativePath}:${it.lineNumber} (${it.kind})"
            }
            KotlinHygieneScanner.scanExplicitCancellationCatchesWithoutRethrow(relPath, raw, stripped).forEach {
                advisory += "${it.relativePath}:${it.lineNumber}"
            }
        }

        assertTrue("Unexpected blocking coroutine cancellation findings: $blocking", blocking.isEmpty())
        assertEquals(
            listOf("core/plugin-runtime/src/main/kotlin/com/amplayer/navidrome/core/pluginruntime/sandbox/QuickJsSandboxService.kt"),
            advisory.map { it.substringBefore(':') },
        )
    }
}
