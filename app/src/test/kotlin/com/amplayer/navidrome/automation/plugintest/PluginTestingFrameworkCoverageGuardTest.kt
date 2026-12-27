package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.core.automation.plugintest.BuiltInPluginContractTestContributor
import com.amplayer.navidrome.core.automation.plugintest.BuiltInPluginIntegrationTestContributor
import com.amplayer.navidrome.core.automation.plugintest.BuiltInPluginRuntimeTestContributor
import com.amplayer.navidrome.core.automation.plugintest.PluginTestCaseContributor
import com.amplayer.navidrome.core.automation.plugintest.PluginTestCaseDefinition
import com.amplayer.navidrome.core.automation.plugintest.PluginTestCaseExecutionResult
import com.amplayer.navidrome.core.automation.plugintest.PluginTestCaseRegistry
import com.amplayer.navidrome.core.automation.plugintest.PluginTestEntityRefCache
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionOutcome
import com.amplayer.navidrome.core.automation.plugintest.PluginTestHookExecutionRequest
import com.amplayer.navidrome.core.automation.plugintest.PluginTestInspectionSnapshot
import com.amplayer.navidrome.core.automation.plugintest.PluginTestPluginSummary
import com.amplayer.navidrome.core.automation.plugintest.PluginTestRunner
import com.amplayer.navidrome.core.automation.plugintest.PluginTestRuntimeSpi
import com.amplayer.navidrome.core.automation.plugintest.PluginTestToolContributors
import com.amplayer.navidrome.core.automation.plugintest.PluginTestToolDispatcher
import com.amplayer.navidrome.core.automation.plugintest.PluginTestToolNames
import com.amplayer.navidrome.core.automation.plugintest.PluginTestCatalogToolResponse
import com.amplayer.navidrome.core.automation.plugintest.PluginTestRunToolResponse
import com.amplayer.navidrome.core.automation.plugintest.PluginTestSchemaToolResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestAssertion
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestPlan
import com.amplayer.navidrome.core.source.plugin.testing.PluginDeclarativeTestStep
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestHookCatalog
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestLayer
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestStepStatus
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSuiteId
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Permanent CI coverage and extensibility guard verifying real parity across:
 * - `docs/plugin-sdk/weilox-plugin.d.ts`
 * - `PluginHookRegistry.kt`
 * - `PluginTestHookCatalog` (62 primary hooks + 2 LX enhancer actions)
 * - Built-in `CONTRACT` and `RUNTIME` test contributors
 * - `AppPluginTestRuntimeSpi` dispatch tables
 * - `docs/plugin-sdk/demo-plugin-pkg` 62-hook export coverage
 * - Zero-central-edit extensibility via `@IntoSet PluginTestCaseContributor`
 */
class PluginTestingFrameworkCoverageGuardTest {

    @Test
    fun `weilox-plugin d ts PluginHookRegistry catalog contributors and AppPluginTestRuntimeSpi stay in 100 percent parity`() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val dtsFile = File(repoRoot, "docs/plugin-sdk/weilox-plugin.d.ts")
        assertTrue("Missing SDK declarations at ${dtsFile.absolutePath}", dtsFile.isFile)
        val dtsText = dtsFile.readText(Charsets.UTF_8)

        val dtsPrimaryTopLevel = extractInterfaceOptionalMethods(dtsText, "WeiloXPlugin")
        assertTrue("Expected WeiloXPlugin hook declarations in weilox-plugin.d.ts", dtsPrimaryTopLevel.isNotEmpty())
        assertTrue("Expected getShareUrl alias in WeiloXPlugin", "getShareUrl" in dtsPrimaryTopLevel)
        val canonicalDtsTopLevel = dtsPrimaryTopLevel - "getShareUrl"

        val dtsQrMethods = extractInterfaceMethods(dtsText, "PluginQrAuthSpec")
            .map { "qrAuth.$it" }
            .toSet()
        assertEquals(setOf("qrAuth.createQr", "qrAuth.pollQr"), dtsQrMethods)

        val dtsPrimaryAll = canonicalDtsTopLevel + dtsQrMethods
        val dtsLxActions = extractLxActionsFromDts(dtsText).map { "lx.$it" }.toSet()
        assertEquals("Expected exact 63 primary hooks in weilox-plugin.d.ts", 63, dtsPrimaryAll.size)
        assertEquals(setOf("lx.musicUrl", "lx.lyric"), dtsLxActions)

        // Cross-check against PluginHookRegistry.kt in :core:plugin-runtime.
        val hookRegistryFile = File(
            repoRoot,
            "core/plugin-runtime/src/main/kotlin/com/amplayer/navidrome/core/pluginruntime/adapter/PluginHookRegistry.kt",
        )
        assertTrue("Missing PluginHookRegistry.kt", hookRegistryFile.isFile)
        val registryPrimaryTopLevel = extractHookRegistryTopLevelHooks(hookRegistryFile.readText(Charsets.UTF_8))
        assertEquals(
            "Top-level primary hooks in weilox-plugin.d.ts must match PluginHookRegistry.ALL_HOOKS",
            canonicalDtsTopLevel,
            registryPrimaryTopLevel,
        )

        // Cross-check against shared PluginTestHookCatalog.
        val catalogPrimary = PluginTestHookCatalog.PRIMARY_HOOKS.map { it.hookName }.toSet()
        val catalogLx = PluginTestHookCatalog.LX_ENHANCER_ACTIONS.map { it.hookName }.toSet()
        assertEquals(
            "PluginTestHookCatalog.PRIMARY_HOOKS must match weilox-plugin.d.ts + qrAuth",
            dtsPrimaryAll,
            catalogPrimary,
        )
        assertEquals(
            "PluginTestHookCatalog.LX_ENHANCER_ACTIONS must match LxSourceConfig.actions",
            dtsLxActions,
            catalogLx,
        )
        assertEquals(65, PluginTestHookCatalog.ALL_HOOKS.size)
        assertEquals("getShareLink", PluginTestHookCatalog.findHook("getShareUrl")?.hookName)

        // Cross-check against built-in CONTRACT and RUNTIME contributors.
        val registry = PluginTestCaseRegistry.createForTesting(
            setOf(
                BuiltInPluginContractTestContributor(),
                BuiltInPluginRuntimeTestContributor(),
                BuiltInPluginIntegrationTestContributor(),
            ),
        )
        for (hook in dtsPrimaryAll) {
            assertNotNull("Missing CONTRACT case for primary hook '$hook'", registry.findCase("contract.hook.$hook"))
            assertNotNull("Missing RUNTIME case for primary hook '$hook'", registry.findCase("runtime.hook.$hook"))
        }
        for (lxHook in dtsLxActions) {
            assertNotNull("Missing CONTRACT case for LX action '$lxHook'", registry.findCase("contract.$lxHook"))
            assertNotNull("Missing RUNTIME case for LX action '$lxHook'", registry.findCase("runtime.$lxHook"))
        }

        // Cross-check against AppPluginTestRuntimeSpi real dispatch tables (zero silent fallthrough).
        val catalogDispatched = AppPluginTestCatalogHooks.SUPPORTED_HOOKS - "getShareUrl"
        val accountDispatched = AppPluginTestAccountAndMutationHooks.SUPPORTED_HOOKS
        assertTrue(
            "Catalog and account hook dispatchers must not overlap: ${catalogDispatched.intersect(accountDispatched)}",
            catalogDispatched.intersect(accountDispatched).isEmpty(),
        )
        assertEquals(
            "AppPluginTestRuntimeSpi must dispatch 100% of primary hooks declared in weilox-plugin.d.ts",
            dtsPrimaryAll,
            catalogDispatched + accountDispatched,
        )
        assertTrue("getShareUrl alias must be dispatched in AppPluginTestCatalogHooks", "getShareUrl" in AppPluginTestCatalogHooks.SUPPORTED_HOOKS)
    }

    @Test
    fun `demo-plugin-pkg exports all 62 primary hooks with zero real third-party domains`() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val demoDir = File(repoRoot, "docs/plugin-sdk/demo-plugin-pkg")
        val indexFile = File(demoDir, "src/index.js")
        assertTrue("Missing demo-plugin-pkg/src/index.js", indexFile.isFile)

        val exportedHooks = extractDemoPluginIndexExports(indexFile.readText(Charsets.UTF_8))
        val expectedPrimary = PluginTestHookCatalog.PRIMARY_HOOKS.map { it.hookName }.toSet()
        val missing = (expectedPrimary - exportedHooks).sorted()
        assertTrue(
            "demo-plugin-pkg/src/index.js must export all ${expectedPrimary.size} primary hooks; missing=$missing",
            missing.isEmpty(),
        )
        assertEquals(expectedPrimary, exportedHooks)

        // Ensure clean-room hygiene across all demo-plugin-pkg text files.
        val textFiles = demoDir.walkTopDown().filter { it.isFile && (it.extension == "js" || it.extension == "json") }.toList()
        val urlRegex = Regex("""https?://([^/"'\s:?]+)""", RegexOption.IGNORE_CASE)
        val loopbackHost = listOf("127", "0", "0", "1").joinToString(".")
        for (file in textFiles) {
            val content = file.readText(Charsets.UTF_8)
            assertFalse("Loopback IP literal forbidden in ${file.name}", content.contains(loopbackHost))
            for (match in urlRegex.findAll(content)) {
                val host = match.groupValues[1].lowercase()
                assertTrue(
                    "Demo plugin file ${file.name} references non-clean-room host '$host'",
                    host == "example.com" || host.endsWith(".example.com") || host == "json-schema.org",
                )
            }
        }
    }

    @Test
    fun `all registered test cases and all 13 plugin tools have valid schemas layers and scopes`() = runTest {
        val clock = MonotonicClock { 1_000L }
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)
        val registry = PluginTestCaseRegistry.createForTesting(
            setOf(
                BuiltInPluginContractTestContributor(),
                BuiltInPluginRuntimeTestContributor(),
                BuiltInPluginIntegrationTestContributor(),
            ),
        )
        val cases = registry.listCases()
        assertTrue("Expected built-in cases", cases.size >= 100)
        for (def in cases) {
            assertTrue("Blank caseId", def.caseId.isNotBlank())
            assertTrue("Blank title for ${def.caseId}", def.title.isNotBlank())
            assertTrue("Blank description for ${def.caseId}", def.description.isNotBlank())
            assertTrue("Empty suites for ${def.caseId}", def.suites.isNotEmpty())
            assertTrue("Empty requiredScopes for ${def.caseId}", def.requiredScopes.isNotEmpty())
            assertTrue("All cases must require PLUGIN_TEST_READ: ${def.caseId}", AdbAutomationScope.PLUGIN_TEST_READ in def.requiredScopes)
            assertNotNull("Case '${def.caseId}' must be resolvable in PluginTestCaseRegistry", registry.findCase(def.caseId))
            val dtoJson = AutomationJson.encodeToString(def.toSummaryDto())
            assertTrue("Summary JSON must parse as non-empty object for ${def.caseId}", AutomationJson.parseToJsonElement(dtoJson).jsonObject.isNotEmpty())
            for (param in def.parameterSpecs) {
                assertTrue("Blank param name in ${def.caseId}", param.name.isNotBlank())
                assertTrue("Blank param type in ${def.caseId}", param.type.isNotBlank())
                if (param.min != null && param.max != null) {
                    assertTrue("Invalid min>max in ${def.caseId}.${param.name}", param.min!! <= param.max!!)
                }
            }
        }
        val runner = PluginTestRunner.createForTesting(
            sessionManager = sessionManager,
            caseRegistry = registry,
            entityRefCache = PluginTestEntityRefCache.createForTesting(clock, sessionManager),
            clock = clock,
        )
        val dispatcher = PluginTestToolDispatcher.createForTesting(
            sessionManager = sessionManager,
            caseRegistry = registry,
            runner = runner,
        )
        val tools = PluginTestToolContributors.createAll(dispatcher)
        assertEquals(13, tools.size)
        assertEquals(PluginTestToolNames.ALL, tools.map { it.descriptor.id }.toSet())
        val scrobbleRuntime = registry.findCase("runtime.hook.scrobble")
        assertNotNull(scrobbleRuntime)
        assertEquals(
            setOf(AdbAutomationScope.PLUGIN_TEST_READ, AdbAutomationScope.PLUGIN_TEST_PLAYBACK),
            scrobbleRuntime!!.requiredScopes,
        )
        assertEquals(null, scrobbleRuntime.requiresAccountPlaylistGrant)
        for (tool in tools) {
            val d = tool.descriptor
            assertTrue("Blank description on ${d.id}", d.description.isNotBlank())
            assertTrue("Blank returnSchema on ${d.id}", d.returnSchema.isNotBlank())
            assertTrue("Blank sideEffectLevel on ${d.id}", d.sideEffectLevel.isNotBlank())
            assertTrue("Missing plugin_test_read scope on ${d.id}", AdbAutomationScope.PLUGIN_TEST_READ.wireName in d.requiredScopes)
            val descriptorJson = AutomationJson.encodeToString(d)
            assertTrue(
                "Descriptor JSON for ${d.id} must be valid non-empty JSON object",
                AutomationJson.parseToJsonElement(descriptorJson).jsonObject.isNotEmpty(),
            )
            for (param in d.parametersSchema) {
                assertTrue("Blank tool param name on ${d.id}", param.name.isNotBlank())
                assertTrue("Blank tool param type on ${d.id}", param.type.isNotBlank())
            }
        }

        // Verify plugin.test.schema emits valid non-empty Draft-07 JSON schemas.
        val schemaRes = dispatcher.invoke(AutomationToolRequest("guard-schema", PluginTestToolNames.PLUGIN_TEST_SCHEMA))
        assertTrue(schemaRes.ok)
        val schemaDto = AutomationJson.decodeFromString<PluginTestSchemaToolResponse>(schemaRes.payloadJson)
        val planSchemaObj = AutomationJson.parseToJsonElement(schemaDto.declarativePlanSchemaJson).jsonObject
        val reportSchemaObj = AutomationJson.parseToJsonElement(schemaDto.reportSchemaJson).jsonObject
        assertTrue("Declarative plan schema must declare properties", planSchemaObj.containsKey("properties"))
        assertTrue("Report schema must declare properties", reportSchemaObj.containsKey("properties"))
        assertEquals(PluginTestLayer.entries.map { it.wireName }, schemaDto.layers)
        assertEquals(PluginTestSuiteId.entries.map { it.wireName }, schemaDto.suites)
    }

    @Test
    fun `custom IntoSet PluginTestCaseContributor is auto discovered and executed without editing central runner or dispatcher`() = runTest {
        val clock = MonotonicClock { 10_000L }
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)

        var customInvocations = 0
        val syntheticContributor = object : PluginTestCaseContributor {
            override val contributorId: String = "synthetic.future_feature.contributor"
            override fun cases(): List<PluginTestCaseDefinition> = listOf(
                PluginTestCaseDefinition(
                    caseId = "runtime.custom.future_extension_probe",
                    title = "Synthetic future plugin extension probe",
                    description = "Verifies zero-central-edit discovery and execution through catalog, schema, run, and suite",
                    hookName = "getLibrarySectionItems",
                    pluginKind = PluginKind.PRIMARY,
                    layer = PluginTestLayer.RUNTIME,
                    suites = setOf(PluginTestSuiteId.SMOKE, PluginTestSuiteId.LIBRARY),
                    requiredScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ),
                    executor = { ctx ->
                        customInvocations++
                        PluginTestCaseExecutionResult(
                            status = PluginTestStepStatus.PASSED,
                            expected = "synthetic ok",
                            actual = "custom_probe_ran_for_${ctx.inspection.pluginId}",
                            entityCount = 3,
                        )
                    },
                ),
            )
        }

        val registry = PluginTestCaseRegistry.createForTesting(
            setOf(
                BuiltInPluginContractTestContributor(),
                BuiltInPluginRuntimeTestContributor(),
                BuiltInPluginIntegrationTestContributor(),
                syntheticContributor,
            ),
        )
        val fakeRuntimeSpi = object : PluginTestRuntimeSpi {
            override suspend fun listInstalledPlugins(): List<PluginTestPluginSummary> = emptyList()
            override suspend fun inspectPlugin(pluginId: String): PluginTestInspectionSnapshot =
                PluginTestInspectionSnapshot(
                    pluginId = pluginId,
                    serverId = "plugin:$pluginId",
                    name = "Synthetic Plugin",
                    version = "1.0.0",
                    exportedHooks = setOf("getLibrarySectionItems"),
                    hostVersion = "2.0.51",
                )
            override suspend fun executeHook(request: PluginTestHookExecutionRequest): PluginTestHookExecutionOutcome =
                PluginTestHookExecutionOutcome(ok = true, actual = "ok")
            override suspend fun queryRedactedLogs(pluginId: String?, startEpochMs: Long?, endEpochMs: Long?, limit: Int): List<PluginDiagnosticLogEntry> = emptyList()
        }
        val runner = PluginTestRunner.createForTesting(
            sessionManager = sessionManager,
            caseRegistry = registry,
            entityRefCache = PluginTestEntityRefCache.createForTesting(clock, sessionManager),
            clock = clock,
            runtimeSpi = fakeRuntimeSpi,
        )
        val dispatcher = PluginTestToolDispatcher.createForTesting(
            sessionManager = sessionManager,
            caseRegistry = registry,
            runner = runner,
            runtimeSpi = fakeRuntimeSpi,
        )

        // 1. Auto-discovered via plugin.test.catalog and described by plugin.test.schema.
        val catalogRes = dispatcher.invoke(AutomationToolRequest("ext-cat", PluginTestToolNames.PLUGIN_TEST_CATALOG))
        assertTrue(catalogRes.ok)
        val catalog = AutomationJson.decodeFromString<PluginTestCatalogToolResponse>(catalogRes.payloadJson).catalog
        assertTrue(catalog.cases.any { it.caseId == "runtime.custom.future_extension_probe" })

        val schemaRes = dispatcher.invoke(AutomationToolRequest("ext-schema", PluginTestToolNames.PLUGIN_TEST_SCHEMA))
        assertTrue(schemaRes.ok)
        val schemaDto = AutomationJson.decodeFromString<PluginTestSchemaToolResponse>(schemaRes.payloadJson)
        val planProps = AutomationJson.parseToJsonElement(schemaDto.declarativePlanSchemaJson).jsonObject["properties"]!!.jsonObject
        assertTrue("Schema must describe steps for custom caseIds", planProps.containsKey("steps"))

        // 2. Executed via plugin.test.run (declarative plan with assertion).
        val plan = PluginDeclarativeTestPlan(
            planId = "ext_plan",
            pluginId = "mf_ext",
            steps = listOf(
                PluginDeclarativeTestStep(
                    stepId = "s1",
                    caseId = "runtime.custom.future_extension_probe",
                    assertions = listOf(PluginDeclarativeTestAssertion("entityCount", "eq", "3")),
                ),
            ),
        )
        val runRes = dispatcher.invoke(
            AutomationToolRequest(
                requestId = "ext-run",
                toolId = PluginTestToolNames.PLUGIN_TEST_RUN,
                arguments = mapOf("planJson" to AutomationJson.encodeToString(plan)),
            ),
        )
        assertTrue(runRes.ok)
        val runDto = AutomationJson.decodeFromString<PluginTestRunToolResponse>(runRes.payloadJson)
        assertEquals(PluginTestRunStatus.SUCCEEDED, runDto.report.status)
        assertEquals("custom_probe_ran_for_mf_ext", runDto.report.steps.single().actual)

        // 3. Executed automatically inside plugin.test.suite (smoke, runtime layer).
        val suiteRes = dispatcher.invoke(
            AutomationToolRequest(
                requestId = "ext-suite",
                toolId = PluginTestToolNames.PLUGIN_TEST_SUITE,
                arguments = mapOf("pluginId" to "mf_ext", "suite" to "smoke", "layer" to "runtime"),
            ),
        )
        assertTrue(suiteRes.ok)
        val suiteDto = AutomationJson.decodeFromString<PluginTestRunToolResponse>(suiteRes.payloadJson)
        assertTrue(suiteDto.report.steps.any { it.caseId == "runtime.custom.future_extension_probe" && it.status == PluginTestStepStatus.PASSED })
        assertEquals(2, customInvocations)
    }

    private fun extractInterfaceBody(dtsText: String, interfaceName: String): String {
        val header = "export interface $interfaceName {"
        val startIdx = dtsText.indexOf(header)
        require(startIdx >= 0) { "Interface '$interfaceName' not found in weilox-plugin.d.ts" }
        return extractBalancedBraces(dtsText, startIdx, "interface '$interfaceName'")
    }

    private fun extractBalancedBraces(text: String, fromIndex: Int, label: String): String {
        var depth = 0
        var bodyStart = -1
        for (i in fromIndex until text.length) {
            when (text[i]) {
                '{' -> {
                    depth++
                    if (bodyStart < 0) bodyStart = i + 1
                }
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(bodyStart, i)
                }
            }
        }
        error("Unclosed block for $label")
    }

    private fun extractInterfaceOptionalMethods(dtsText: String, interfaceName: String): Set<String> {
        val body = extractInterfaceBody(dtsText, interfaceName)
        val regex = Regex("""(?m)^\s{2}([a-zA-Z0-9_]+)\?\s*\(""")
        return regex.findAll(body).map { it.groupValues[1] }.toSet()
    }

    private fun extractInterfaceMethods(dtsText: String, interfaceName: String): Set<String> {
        val body = extractInterfaceBody(dtsText, interfaceName)
        val regex = Regex("""(?m)^\s{2}([a-zA-Z0-9_]+)\??\s*\(""")
        return regex.findAll(body).map { it.groupValues[1] }.toSet()
    }

    private fun extractLxActionsFromDts(dtsText: String): Set<String> {
        val body = extractInterfaceBody(dtsText, "LxSourceConfig")
        val actionsLine = Regex("""actions:\s*Array<([^>]+)>""").find(body)?.groupValues?.get(1)
            ?: error("actions declaration not found in LxSourceConfig")
        return Regex(""""([a-zA-Z0-9_]+)"""").findAll(actionsLine).map { it.groupValues[1] }.toSet()
    }

    private fun extractHookRegistryTopLevelHooks(ktText: String): Set<String> {
        val constValues = Regex("""const\s+val\s+([A-Z0-9_]+)\s*=\s*"([^"]+)"""")
            .findAll(ktText)
            .associate { it.groupValues[1] to it.groupValues[2] }
        val allHooksBody = Regex("""val\s+ALL_HOOKS\s*:\s*List<String>\s*=\s*listOf\((.*?)\)""", RegexOption.DOT_MATCHES_ALL)
            .find(ktText)?.groupValues?.get(1)
            ?: error("ALL_HOOKS not found in PluginHookRegistry.kt")
        return Regex("""\b([A-Z][A-Z0-9_]+)\b""")
            .findAll(allHooksBody)
            .mapNotNull { constValues[it.groupValues[1]] }
            .toSet()
    }

    private fun extractDemoPluginIndexExports(indexJsText: String): Set<String> {
        val exportsIdx = indexJsText.indexOf("module.exports")
        require(exportsIdx >= 0) { "module.exports not found in demo-plugin-pkg/src/index.js" }
        val body = extractBalancedBraces(indexJsText, exportsIdx, "module.exports")
        val exported = LinkedHashSet<String>()

        // Match top-level property exports indented by 2 spaces inside module.exports = { ... }.
        val topLevelPropRegex = Regex("""(?m)^\s{2}([a-zA-Z0-9_]+)\s*:""")
        for (match in topLevelPropRegex.findAll(body)) {
            val propName = match.groupValues[1]
            if (propName == "qrAuth") {
                val qrBody = extractBalancedBraces(body, match.range.first, "qrAuth")
                val qrMethodRegex = Regex("""(?m)^\s{4}([a-zA-Z0-9_]+)\s*:""")
                for (qrMatch in qrMethodRegex.findAll(qrBody)) {
                    exported += "qrAuth.${qrMatch.groupValues[1]}"
                }
            } else {
                exported += propName
            }
        }
        return exported
    }
}
