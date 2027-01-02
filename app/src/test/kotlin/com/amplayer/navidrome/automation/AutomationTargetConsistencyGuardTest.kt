package com.amplayer.navidrome.automation

import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiTargetCatalogSpec
import com.amplayer.navidrome.core.automation.navigation.UiTargetDescriptor
import com.amplayer.navidrome.core.automation.registry.NavigationNodeContributor
import com.amplayer.navidrome.core.automation.registry.NavigationNodeEdge
import com.amplayer.navidrome.core.automation.registry.NavigationRegistry
import com.amplayer.navidrome.core.automation.registry.TargetCatalogContributor
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiSourceKind
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import com.amplayer.navidrome.ui.library.LibraryAutomationContributor
import com.amplayer.navidrome.ui.player.PlayerAutomationContributor
import com.amplayer.navidrome.ui.plugin.PluginAutomationContributor
import com.amplayer.navidrome.ui.server.ServersAndOnboardingAutomationContributor
import com.amplayer.navidrome.ui.settings.HifiDspAutomationContributor
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import com.amplayer.navidrome.ui.settings.SettingsSubPage
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automated read-only consistency guard across [UiTargetCatalogSpec] (including extended targets),
 * all multibound domain [TargetCatalogContributor] / [NavigationNodeContributor] implementations,
 * [TargetRegistry], [NavigationRegistry], [UiNavigationPlanner], and UI source-level target
 * registrations.
 *
 * Distinguishes static, dynamic-templated, legacy-alias, and conditional targets, fails closed on
 * unambiguous integrity errors and new catalog/UI regressions, and exports a deterministic
 * read-only Markdown report when `-Dweilox.automationReportOut=<path>` or
 * `WEILOX_AUTOMATION_REPORT_OUT` is configured.
 */
class AutomationTargetConsistencyGuardTest {

    private enum class TargetClassification {
        STATIC,
        ALIAS,
        CONDITIONAL,
    }

    private data class OverlapDriftRecord(
        val targetId: String,
        val contributorId: String,
        val droppedParamNames: List<String>,
        val droppedActions: List<String>,
        val droppedVia: List<String>,
        val weakensProtectedFromMutation: Boolean,
        val weakensRequiresLogin: Boolean,
    )

    private data class EdgeAuditRecord(
        val nodeId: String,
        val parentId: String,
        val contributorId: String,
        val hijacksBuiltIn: Boolean,
        val stricterRequiredParams: List<String>,
    )

    private data class UiRegistrationScan(
        val staticTargets: Map<String, Set<String>>,
        val dynamicTargetTemplates: Map<String, Set<String>>,
        val staticOverlays: Map<String, Set<String>>,
    )

    private data class ConsistencyAuditReport(
        val builtInTargetCount: Int,
        val contributorTargetCount: Int,
        val mergedTargetCount: Int,
        val staticCount: Int,
        val aliasCount: Int,
        val conditionalCount: Int,
        val dynamicUiTemplates: Map<String, Set<String>>,
        val malformedIds: List<String>,
        val duplicateIdsInBuiltIn: List<String>,
        val duplicateIdsInSingleContributor: List<String>,
        val duplicateIdsAcrossContributors: List<String>,
        val duplicateEdgeNodeIds: List<String>,
        val invalidEdges: List<String>,
        val cyclicEdges: List<String>,
        val overlapDrifts: List<OverlapDriftRecord>,
        val edgeAudits: List<EdgeAuditRecord>,
        val unregisteredStaticUiTargets: Map<String, Set<String>>,
        val unregisteredStaticUiOverlays: Map<String, Set<String>>,
    ) {
        val hasHardIntegrityErrors: Boolean
            get() = malformedIds.isNotEmpty() ||
                duplicateIdsInBuiltIn.isNotEmpty() ||
                duplicateIdsInSingleContributor.isNotEmpty() ||
                duplicateIdsAcrossContributors.isNotEmpty() ||
                duplicateEdgeNodeIds.isNotEmpty() ||
                invalidEdges.isNotEmpty() ||
                cyclicEdges.isNotEmpty() ||
                overlapDrifts.any { it.weakensProtectedFromMutation || it.weakensRequiresLogin }
    }

    private companion object {
        val TARGET_ID_REGEX = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)*$")
        val CONST_STRING_REGEX = Regex("""const\s+val\s+(\w+)\s*(?::\s*String)?\s*=\s*"([^"]+)"""")
        val UI_TARGET_CALL_REGEX = Regex(
            """\b(?:automationTarget|uiAutomationTarget|AutomationTargetHookSpec)\s*\(\s*(?:(?:id|targetId)\s*=\s*)?("[^"]+"|[A-Za-z_][A-Za-z0-9_.]*)""",
        )
        val UI_TARGET_ID_PROP_REGEX = Regex("""\bautomationTargetId\s*=\s*("[^"]+"|[A-Za-z_][A-Za-z0-9_.]*)""")
        val UI_OVERLAY_CALL_REGEX = Regex(
            """\bRegisterAutomationOverlay\s*\(\s*(?:overlayId\s*=\s*)?("[^"]+"|[A-Za-z_][A-Za-z0-9_.]*)""",
        )
        val MODULE_CONTRIBUTOR_BIND_REGEX = Regex(
            """abstract\s+fun\s+\w+\s*\(\s*impl\s*:\s*([A-Za-z0-9_]+)\s*\)\s*:\s*(TargetCatalogContributor|NavigationNodeContributor)""",
        )
        val CANONICAL_ROOT_IDS = setOf(
            "home",
            "library",
            "search",
            "player",
            "settings",
            "servers",
            "onboarding",
        )
        val SOURCE_GATED_BUILTIN_IDS = setOf(
            "plugin.library.section",
            "plugin.library.section.item",
            "plugin.library.section.item.more",
            "plugin.home.section",
            "plugin.search.tab",
            "library.local_folder",
            "settings.local_scanner",
            "library.folders",
            "library.podcasts",
            "library.podcast.detail",
            "servers.shares",
            "servers.shares.sheet",
        )

        /**
         * Current observed overlapping target IDs declared in both [UiTargetCatalogSpec] and a
         * domain contributor. Any newly introduced duplicate fails closed; cleaning up existing
         * overlaps monotonically shrinks this set.
         */
        val OBSERVED_BUILTIN_CONTRIBUTOR_OVERLAPS: Set<String> = setOf(
            "library",
            "library.albums.item",
            "library.artist.detail.back",
            "library.artist.detail.bio",
            "library.artist.detail.favorite",
            "library.artist.detail.info",
            "library.artist.detail.latest_release",
            "library.artist.detail.more",
            "library.artist.detail.play",
            "library.artist.detail.section_all",
            "library.artist.detail.section_all.back",
            "library.artist.detail.share",
            "library.artist.detail.top_songs",
            "library.header.title",
            "library.playlist.track.more.cache",
            "library.playlists",
            "player",
            "player.controls",
            "player.lyrics",
            "player.lyrics.more",
            "player.lyrics.share",
            "player.queue",
            "player.queue.current",
            "player.signal_path.dsd_fallback_reason",
            "player.subview.header.current",
            "player.subview.header.more",
            "plugin.library.section",
            "plugin.library.section.item",
            "plugin.library.section.item.more",
            "servers.quick_switcher.item",
            "settings",
            "settings.about",
            "settings.adb_test_session",
            "settings.adb_test_session.mcp_bridge",
            "settings.adb_test_session.playlist_grants",
            "settings.adb_test_session.plugin_test_scope",
            "settings.adb_test_session.preauth_permissions",
            "settings.appearance",
            "settings.appearance.assets",
            "settings.audio_output",
            "settings.backup",
            "settings.gestures.predictive_back",
            "settings.hifi_dsp",
            "settings.local_scanner",
            "settings.lyrics",
            "settings.personalization",
            "settings.personalization.artist_page_style",
            "settings.playback_audio",
            "settings.storage",
            "settings.system",
        )

        /**
         * Current observed built-in targets whose contributor [NavigationNodeEdge] enforces
         * stricter required parameters than [UiTargetCatalogSpec]. No new conflicts are allowed.
         */
        val OBSERVED_EDGE_HIJACK_PARAM_CONFLICTS: Set<String> = setOf(
            "servers.plugin.detail",
        )

        /**
         * Current observed static UI target registrations absent from [TargetRegistry].
         * Any newly added UI target without a catalog/contributor descriptor fails immediately.
         */
        val OBSERVED_UNREGISTERED_STATIC_UI_TARGETS: Set<String> = setOf(
            "adb.plugin_install.confirm",
            "dialog.artist_picker",
            "dialog.artist_picker.cancel",
            "dialog.artist_picker.item",
            "dialog.media_info",
            "dialog.song_rating",
            "home.customize",
            "home.header.avatar",
            "home.header.title",
            "home.section.header",
            "home.section_editor.reset",
            "home.section_editor.row",
            "home.section_editor.sheet",
            "library.artist.detail.bio.dialog",
            "overlay.artwork_viewer",
            "overlay.artwork_viewer.close",
            "player.hifi_dsp.sheet",
            "player.rating.clear",
            "player.rating.popover",
            "playlist.editor.cancel",
            "playlist.editor.create",
            "playlist.editor.name_field",
            "playlist.editor.new_and_add",
            "playlist.editor.sheet",
            "servers.quick_route.auto",
            "servers.quick_route.endpoint",
            "servers.quick_route.lock",
            "servers.quick_route.panel",
            "servers.quick_route.probe_all",
            "settings.adb_test_session.plugin_test_allowlist",
            "settings.adb_test_session.plugin_test_preauth",
            "settings.bottom_bar_editor.reset",
            "settings.bottom_bar_editor.sheet",
            "settings.bottom_bar_editor.tab",
        )

        /**
         * Current observed static `RegisterAutomationOverlay` IDs absent from [TargetRegistry].
         * Any newly added overlay without a catalog/contributor descriptor fails immediately.
         */
        val OBSERVED_UNREGISTERED_STATIC_UI_OVERLAYS: Set<String> = setOf(
            "adb.plugin_install.confirm",
            "dialog.artist_picker",
            "dialog.media_info",
            "dialog.song_rating",
            "home.section_editor.sheet",
            "library.artist.detail.bio.dialog",
            "overlay.artwork_viewer",
            "player.hifi_dsp.sheet",
            "player.rating.popover",
            "playlist.editor.sheet",
            "servers.add_chooser",
            "servers.confirm_delete",
            "servers.legacy_upgrade.clear_confirm",
            "servers.plugin.auth",
            "servers.plugin.delete_instance_confirm",
            "servers.plugin.enhancer_picker",
            "servers.plugin.import_confirm",
            "servers.plugin.instance_create",
            "servers.plugin.instance_rename",
            "servers.plugin.uninstall_confirm",
            "servers.quick_route.panel",
            "servers.quick_switcher",
            "settings.bottom_bar_editor.sheet",
        )
    }

    private fun productionContributors(): Pair<Set<TargetCatalogContributor>, Set<NavigationNodeContributor>> {
        val settings = SettingsAutomationContributor()
        val hifiDsp = HifiDspAutomationContributor()
        val player = PlayerAutomationContributor()
        val library = LibraryAutomationContributor()
        val plugin = PluginAutomationContributor()
        val servers = ServersAndOnboardingAutomationContributor()
        return linkedSetOf<TargetCatalogContributor>(
            settings,
            hifiDsp,
            player,
            library,
            plugin,
            servers,
        ) to linkedSetOf<NavigationNodeContributor>(
            settings,
            hifiDsp,
            player,
            library,
            plugin,
            servers,
        )
    }

    private fun scanUiRegistrations(repoRoot: File): UiRegistrationScan {
        val productionFiles = KotlinHygieneScanner.productionKotlinFiles(repoRoot)
        val strippedByRelPath = linkedMapOf<String, String>()
        val constValues = linkedMapOf<String, String>()

        for (file in productionFiles) {
            val relPath = file.relativeTo(repoRoot).invariantSeparatorsPath
            val stripped = KotlinHygieneScanner.stripCommentsOnly(file.readText())
            strippedByRelPath[relPath] = stripped
            for (m in CONST_STRING_REGEX.findAll(stripped)) {
                constValues[m.groupValues[1]] = m.groupValues[2]
            }
        }

        fun resolveExpr(rawExpr: String): String? {
            val expr = rawExpr.trim()
            if (expr.length >= 2 && expr.startsWith("\"") && expr.endsWith("\"") &&
                !expr.substring(1, expr.length - 1).contains('"')
            ) {
                return expr.substring(1, expr.length - 1)
            }
            val simpleName = expr.substringAfterLast('.')
            return constValues[simpleName]
        }

        val staticTargets = linkedMapOf<String, MutableSet<String>>()
        val dynamicTemplates = linkedMapOf<String, MutableSet<String>>()
        val staticOverlays = linkedMapOf<String, MutableSet<String>>()

        fun recordTarget(value: String, relPath: String) {
            if ('$' in value) {
                dynamicTemplates.getOrPut(value) { linkedSetOf() } += relPath
            } else if ('.' in value || value in CANONICAL_ROOT_IDS) {
                staticTargets.getOrPut(value) { linkedSetOf() } += relPath
            }
        }

        for ((relPath, stripped) in strippedByRelPath) {
            for (m in UI_TARGET_CALL_REGEX.findAll(stripped)) {
                val resolved = resolveExpr(m.groupValues[1]) ?: continue
                recordTarget(resolved, relPath)
            }
            for (m in UI_TARGET_ID_PROP_REGEX.findAll(stripped)) {
                val resolved = resolveExpr(m.groupValues[1]) ?: continue
                recordTarget(resolved, relPath)
            }
            for (m in UI_OVERLAY_CALL_REGEX.findAll(stripped)) {
                val resolved = resolveExpr(m.groupValues[1]) ?: continue
                if ('$' !in resolved) {
                    staticOverlays.getOrPut(resolved) { linkedSetOf() } += relPath
                }
            }
        }

        return UiRegistrationScan(
            staticTargets = staticTargets.toSortedMap().mapValues { it.value.sorted().toSet() },
            dynamicTargetTemplates = dynamicTemplates.toSortedMap().mapValues { it.value.sorted().toSet() },
            staticOverlays = staticOverlays.toSortedMap().mapValues { it.value.sorted().toSet() },
        )
    }

    private fun audit(
        builtInTargets: List<UiTargetDescriptor>,
        targetContributors: Set<TargetCatalogContributor>,
        navContributors: Set<NavigationNodeContributor>,
        uiScan: UiRegistrationScan,
    ): ConsistencyAuditReport {
        val malformedIds = mutableListOf<String>()
        val duplicateIdsInBuiltIn = mutableListOf<String>()
        val duplicateIdsInSingleContributor = mutableListOf<String>()
        val duplicateIdsAcrossContributors = mutableListOf<String>()
        val duplicateEdgeNodeIds = mutableListOf<String>()
        val invalidEdges = mutableListOf<String>()
        val cyclicEdges = mutableListOf<String>()

        fun validateId(sourceLabel: String, rawId: String) {
            val trimmed = rawId.trim()
            if (rawId.isBlank() || rawId != trimmed || !TARGET_ID_REGEX.matches(trimmed)) {
                malformedIds += "$sourceLabel:'$rawId'"
            }
        }

        val builtInById = linkedMapOf<String, UiTargetDescriptor>()
        for (descriptor in builtInTargets) {
            validateId("UiTargetCatalogSpec", descriptor.id)
            if (descriptor.id in builtInById) {
                duplicateIdsInBuiltIn += descriptor.id
            } else {
                builtInById[descriptor.id] = descriptor
            }
        }

        val contributorById = linkedMapOf<String, Pair<String, UiTargetDescriptor>>()
        var contributorTargetTotal = 0
        for (contributor in targetContributors.sortedBy { it.contributorId }) {
            val seenInSingle = hashSetOf<String>()
            for (descriptor in contributor.targets()) {
                contributorTargetTotal++
                validateId("contributor:${contributor.contributorId}", descriptor.id)
                if (!seenInSingle.add(descriptor.id)) {
                    duplicateIdsInSingleContributor += "${contributor.contributorId}:${descriptor.id}"
                }
                val previous = contributorById[descriptor.id]
                if (previous != null && previous.first != contributor.contributorId) {
                    duplicateIdsAcrossContributors += "${descriptor.id}(${previous.first},${contributor.contributorId})"
                } else {
                    contributorById[descriptor.id] = contributor.contributorId to descriptor
                }
            }
        }

        val mergedRegistry = TargetRegistry.createForTesting(targetContributors)
        val mergedIds = (builtInById.keys + contributorById.keys).toSet()

        val overlapDrifts = mutableListOf<OverlapDriftRecord>()
        for ((id, contribPair) in contributorById.entries.sortedBy { it.key }) {
            val builtIn = builtInById[id] ?: continue
            val (contribId, contrib) = contribPair
            val builtInParams = builtIn.params.map { it.name }.toSet()
            val contribParams = contrib.params.map { it.name }.toSet()
            val builtInActions = builtIn.supportedActions.toSet()
            val contribActions = contrib.supportedActions.toSet()
            val builtInVia = builtIn.supportedVia.toSet()
            val contribVia = contrib.supportedVia.toSet()
            overlapDrifts += OverlapDriftRecord(
                targetId = id,
                contributorId = contribId,
                droppedParamNames = (builtInParams - contribParams).sorted(),
                droppedActions = (builtInActions - contribActions).sorted(),
                droppedVia = (builtInVia - contribVia).sorted(),
                weakensProtectedFromMutation = builtIn.protectedFromMutation && !contrib.protectedFromMutation,
                weakensRequiresLogin = builtIn.requiresLogin && !contrib.requiresLogin,
            )
        }

        val edgeOwnerByNodeId = linkedMapOf<String, Pair<String, NavigationNodeEdge>>()
        for (contributor in navContributors.sortedBy { it.contributorId }) {
            for (edge in contributor.edges()) {
                val nodeId = edge.nodeId.trim()
                val parentId = edge.parentId.trim()
                if (nodeId.isEmpty() || parentId.isEmpty() || edge.entryAction.isBlank()) {
                    invalidEdges += "${contributor.contributorId}:blank_field(node='$nodeId',parent='$parentId',action='${edge.entryAction}')"
                    continue
                }
                if (nodeId in edgeOwnerByNodeId) {
                    val prev = edgeOwnerByNodeId.getValue(nodeId).first
                    duplicateEdgeNodeIds += "$nodeId($prev,${contributor.contributorId})"
                } else {
                    edgeOwnerByNodeId[nodeId] = contributor.contributorId to edge
                }
                if (nodeId !in mergedIds && !mergedRegistry.isKnownTarget(nodeId)) {
                    invalidEdges += "${contributor.contributorId}:unknown_nodeId('$nodeId')"
                }
            }
        }

        val edgeAudits = mutableListOf<EdgeAuditRecord>()
        for ((nodeId, ownerAndEdge) in edgeOwnerByNodeId.entries.sortedBy { it.key }) {
            val (contribId, edge) = ownerAndEdge
            val visited = linkedSetOf(nodeId)
            var cursor = edge.parentId.trim()
            var hops = 0
            while (cursor in edgeOwnerByNodeId && hops < 16) {
                if (!visited.add(cursor)) {
                    cyclicEdges += "$nodeId->...->$cursor"
                    break
                }
                if (cursor in builtInById) break
                cursor = edgeOwnerByNodeId.getValue(cursor).second.parentId.trim()
                hops++
            }
            if (cursor !in builtInById && cursor !in edgeOwnerByNodeId) {
                invalidEdges += "$contribId:unresolved_parent('$nodeId'->'$cursor')"
            }

            val builtIn = builtInById[nodeId]
            val builtInRequiredParams = builtIn?.params?.filter { it.required }?.map { it.name }?.toSet().orEmpty()
            val stricterRequired = if (builtIn != null) {
                edge.requiredParams.filter { it !in builtInRequiredParams }.sorted()
            } else {
                emptyList()
            }
            edgeAudits += EdgeAuditRecord(
                nodeId = nodeId,
                parentId = edge.parentId,
                contributorId = contribId,
                hijacksBuiltIn = builtIn != null,
                stricterRequiredParams = stricterRequired,
            )
        }

        var staticCount = 0
        var aliasCount = 0
        var conditionalCount = 0
        val mergedDescriptors = linkedMapOf<String, UiTargetDescriptor>().apply {
            builtInById.forEach { (id, desc) -> put(id, desc) }
            contributorById.forEach { (id, pair) -> put(id, pair.second) }
        }
        for ((id, desc) in mergedDescriptors) {
            val edge = edgeOwnerByNodeId[id]?.second
            val isAlias = desc.description.lowercase(Locale.ROOT).contains("legacy alias")
            val isConditional = desc.requiresLogin ||
                desc.protectedFromMutation ||
                (edge != null && (edge.requiredSourceKinds.isNotEmpty() || edge.requiresLogin)) ||
                id in SOURCE_GATED_BUILTIN_IDS
            val kind = when {
                isAlias -> TargetClassification.ALIAS
                isConditional -> TargetClassification.CONDITIONAL
                else -> TargetClassification.STATIC
            }
            when (kind) {
                TargetClassification.STATIC -> staticCount++
                TargetClassification.ALIAS -> aliasCount++
                TargetClassification.CONDITIONAL -> conditionalCount++
            }
        }

        val unregisteredTargets = uiScan.staticTargets.filterKeys { it !in mergedIds }
        val unregisteredOverlays = uiScan.staticOverlays.filterKeys { it !in mergedIds }

        return ConsistencyAuditReport(
            builtInTargetCount = builtInById.size,
            contributorTargetCount = contributorTargetTotal,
            mergedTargetCount = mergedIds.size,
            staticCount = staticCount,
            aliasCount = aliasCount,
            conditionalCount = conditionalCount,
            dynamicUiTemplates = uiScan.dynamicTargetTemplates,
            malformedIds = malformedIds.sorted(),
            duplicateIdsInBuiltIn = duplicateIdsInBuiltIn.sorted(),
            duplicateIdsInSingleContributor = duplicateIdsInSingleContributor.sorted(),
            duplicateIdsAcrossContributors = duplicateIdsAcrossContributors.sorted(),
            duplicateEdgeNodeIds = duplicateEdgeNodeIds.sorted(),
            invalidEdges = invalidEdges.sorted(),
            cyclicEdges = cyclicEdges.sorted(),
            overlapDrifts = overlapDrifts,
            edgeAudits = edgeAudits,
            unregisteredStaticUiTargets = unregisteredTargets,
            unregisteredStaticUiOverlays = unregisteredOverlays,
        )
    }

    private fun renderConciseSummary(report: ConsistencyAuditReport): String {
        val paramDropCount = report.overlapDrifts.count { it.droppedParamNames.isNotEmpty() }
        val hijackedEdges = report.edgeAudits.count { it.hijacksBuiltIn }
        val strictConflicts = report.edgeAudits.count { it.stricterRequiredParams.isNotEmpty() }
        return buildString {
            appendLine("Automation Target Consistency Summary (read-only)")
            appendLine(
                "  builtIn=${report.builtInTargetCount}, contributorTargets=${report.contributorTargetCount}, " +
                    "mergedUnique=${report.mergedTargetCount} " +
                    "(static=${report.staticCount}, alias=${report.aliasCount}, conditional=${report.conditionalCount})",
            )
            appendLine(
                "  overlaps=${report.overlapDrifts.size} (withDroppedParams=$paramDropCount), " +
                    "edges=${report.edgeAudits.size} (builtInOverlaps=$hijackedEdges, stricterParamConflicts=$strictConflicts)",
            )
            appendLine(
                "  uiRegistrations: dynamicTemplates=${report.dynamicUiTemplates.size}, " +
                    "unregisteredStaticTargets=${report.unregisteredStaticUiTargets.size}, " +
                    "unregisteredStaticOverlays=${report.unregisteredStaticUiOverlays.size}",
            )
        }.trimEnd()
    }

    private fun renderMarkdownReport(report: ConsistencyAuditReport): String = buildString {
        appendLine("# Automation Target Consistency Read-Only Report")
        appendLine()
        appendLine("## Overview")
        appendLine()
        appendLine("- Built-in `UiTargetCatalogSpec` targets (including extended targets): **${report.builtInTargetCount}**")
        appendLine("- Domain contributor targets (6 multibound contributors): **${report.contributorTargetCount}**")
        appendLine("- Merged unique targets: **${report.mergedTargetCount}** (static: **${report.staticCount}**, legacy alias: **${report.aliasCount}**, conditional/protected: **${report.conditionalCount}**)")
        appendLine("- Hard integrity errors: **${if (report.hasHardIntegrityErrors) "FAILED" else "0"}**")
        appendLine("- Built-in vs contributor overlaps: **${report.overlapDrifts.size}** (dropping params: **${report.overlapDrifts.count { it.droppedParamNames.isNotEmpty() }}**)")
        appendLine("- Navigation edges: **${report.edgeAudits.size}** (overlapping built-in: **${report.edgeAudits.count { it.hijacksBuiltIn }}**, stricter param conflicts: **${report.edgeAudits.count { it.stricterRequiredParams.isNotEmpty() }}**)")
        appendLine("- Dynamic UI target templates: **${report.dynamicUiTemplates.size}**")
        appendLine("- Unregistered static UI targets: **${report.unregisteredStaticUiTargets.size}**")
        appendLine("- Unregistered static UI overlays: **${report.unregisteredStaticUiOverlays.size}**")
        appendLine()
        appendLine("## Built-In vs Contributor Overlap Metadata Drift")
        appendLine()
        val driftsWithLoss = report.overlapDrifts.filter {
            it.droppedParamNames.isNotEmpty() || it.droppedActions.isNotEmpty() || it.droppedVia.isNotEmpty()
        }
        if (driftsWithLoss.isEmpty()) {
            appendLine("No metadata loss detected on overlapping target IDs.")
        } else {
            appendLine("| Target ID | Contributor | Dropped Params | Dropped Actions | Dropped Via |")
            appendLine("| :--- | :--- | :--- | :--- | :--- |")
            for (d in driftsWithLoss) {
                appendLine(
                    "| `${d.targetId}` | `${d.contributorId}` | " +
                        "${d.droppedParamNames.joinToString(", ").ifEmpty { "—" }} | " +
                        "${d.droppedActions.joinToString(", ").ifEmpty { "—" }} | " +
                        "${d.droppedVia.joinToString(", ").ifEmpty { "—" }} |",
                )
            }
        }
        appendLine()
        appendLine("## Built-In Targets With Contributor Navigation Edges")
        appendLine()
        val hijacked = report.edgeAudits.filter { it.hijacksBuiltIn }
        if (hijacked.isEmpty()) {
            appendLine("No built-in targets carry overlapping contributor navigation edges.")
        } else {
            appendLine("| Node ID | Parent ID | Contributor | Stricter Required Params |")
            appendLine("| :--- | :--- | :--- | :--- |")
            for (e in hijacked) {
                appendLine(
                    "| `${e.nodeId}` | `${e.parentId}` | `${e.contributorId}` | " +
                        "${e.stricterRequiredParams.joinToString(", ").ifEmpty { "—" }} |",
                )
            }
        }
        appendLine()
        appendLine("## Dynamic UI Target Templates")
        appendLine()
        for ((template, files) in report.dynamicUiTemplates) {
            appendLine("- `$template` (${files.joinToString(", ") { "`$it`" }})")
        }
        appendLine()
        appendLine("## Unregistered Static UI Targets")
        appendLine()
        if (report.unregisteredStaticUiTargets.isEmpty()) {
            appendLine("None.")
        } else {
            for ((id, files) in report.unregisteredStaticUiTargets) {
                appendLine("- `$id` (${files.joinToString(", ") { "`$it`" }})")
            }
        }
        appendLine()
        appendLine("## Unregistered Static UI Overlays")
        appendLine()
        if (report.unregisteredStaticUiOverlays.isEmpty()) {
            appendLine("None.")
        } else {
            for ((id, files) in report.unregisteredStaticUiOverlays) {
                appendLine("- `$id` (${files.joinToString(", ") { "`$it`" }})")
            }
        }
    }.trimEnd() + "\n"

    @Test
    fun appAutomationHostModuleBindingsMatchAuditedContributorSet() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val moduleFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/automation/AppAutomationHostModule.kt",
        )
        assertTrue("Missing AppAutomationHostModule.kt", moduleFile.isFile)
        val stripped = KotlinHygieneScanner.stripCommentsOnly(moduleFile.readText())

        val boundTargetContributors = linkedSetOf<String>()
        val boundNavContributors = linkedSetOf<String>()
        for (m in MODULE_CONTRIBUTOR_BIND_REGEX.findAll(stripped)) {
            when (m.groupValues[2]) {
                "TargetCatalogContributor" -> boundTargetContributors += m.groupValues[1]
                "NavigationNodeContributor" -> boundNavContributors += m.groupValues[1]
            }
        }

        val (targetContributors, navContributors) = productionContributors()
        assertEquals(
            "All @IntoSet TargetCatalogContributors in AppAutomationHostModule must be audited",
            boundTargetContributors,
            targetContributors.map { it::class.java.simpleName }.toSet(),
        )
        assertEquals(
            "All @IntoSet NavigationNodeContributors in AppAutomationHostModule must be audited",
            boundNavContributors,
            navContributors.map { it::class.java.simpleName }.toSet(),
        )
    }

    @Test
    fun fullCatalogContributorsPlannerAndUiRegistrationsPassConsistencyGuard() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val (targetContributors, navContributors) = productionContributors()
        val uiScan = scanUiRegistrations(repoRoot)

        val report1 = audit(UiTargetCatalogSpec.ALL_TARGETS, targetContributors, navContributors, uiScan)
        val report2 = audit(UiTargetCatalogSpec.ALL_TARGETS, targetContributors, navContributors, uiScan)
        assertEquals("Consistency audit report must be deterministic", report1, report2)

        val markdown1 = renderMarkdownReport(report1)
        val markdown2 = renderMarkdownReport(report2)
        assertEquals("Rendered Markdown report must be byte-for-byte deterministic", markdown1, markdown2)

        assertTrue("Malformed target IDs: ${report1.malformedIds}", report1.malformedIds.isEmpty())
        assertTrue("Duplicate IDs in UiTargetCatalogSpec: ${report1.duplicateIdsInBuiltIn}", report1.duplicateIdsInBuiltIn.isEmpty())
        assertTrue(
            "Duplicate IDs inside a single contributor: ${report1.duplicateIdsInSingleContributor}",
            report1.duplicateIdsInSingleContributor.isEmpty(),
        )
        assertTrue(
            "Duplicate IDs across different contributors: ${report1.duplicateIdsAcrossContributors}",
            report1.duplicateIdsAcrossContributors.isEmpty(),
        )
        assertTrue("Duplicate NavigationNodeEdge nodeIds: ${report1.duplicateEdgeNodeIds}", report1.duplicateEdgeNodeIds.isEmpty())
        assertTrue("Invalid NavigationNodeEdges: ${report1.invalidEdges}", report1.invalidEdges.isEmpty())
        assertTrue("Cyclic NavigationNodeEdges: ${report1.cyclicEdges}", report1.cyclicEdges.isEmpty())

        val weakenedSecurity = report1.overlapDrifts.filter {
            it.weakensProtectedFromMutation || it.weakensRequiresLogin
        }
        assertTrue("Contributor overwrote built-in security/auth flag: $weakenedSecurity", weakenedSecurity.isEmpty())

        val newOverlaps = report1.overlapDrifts.map { it.targetId }.toSet() - OBSERVED_BUILTIN_CONTRIBUTOR_OVERLAPS
        assertTrue(
            "New built-in vs contributor duplicate target IDs introduced (avoid shadowing UiTargetCatalogSpec): $newOverlaps",
            newOverlaps.isEmpty(),
        )

        val newEdgeParamConflicts = report1.edgeAudits
            .filter { it.stricterRequiredParams.isNotEmpty() }
            .map { it.nodeId }
            .toSet() - OBSERVED_EDGE_HIJACK_PARAM_CONFLICTS
        assertTrue(
            "New contributor NavigationNodeEdge enforces stricter requiredParams than UiTargetCatalogSpec: $newEdgeParamConflicts",
            newEdgeParamConflicts.isEmpty(),
        )

        val newUnregisteredTargets = report1.unregisteredStaticUiTargets.keys - OBSERVED_UNREGISTERED_STATIC_UI_TARGETS
        assertTrue(
            "New static UI automationTarget IDs missing from TargetRegistry: $newUnregisteredTargets",
            newUnregisteredTargets.isEmpty(),
        )

        val newUnregisteredOverlays = report1.unregisteredStaticUiOverlays.keys - OBSERVED_UNREGISTERED_STATIC_UI_OVERLAYS
        assertTrue(
            "New static RegisterAutomationOverlay IDs missing from TargetRegistry: $newUnregisteredOverlays",
            newUnregisteredOverlays.isEmpty(),
        )

        // Verify all 18 SettingsSubPages and core production routes plan cleanly with full registries.
        val targetRegistry = TargetRegistry.createForTesting(targetContributors)
        val navRegistry = NavigationRegistry.createForTesting(navContributors)
        val localSnapshot = UiHostSnapshot(
            revision = 1L,
            currentPage = "home",
            currentTab = "home",
            activeSourceKind = UiSourceKind.LOCAL,
            hasLocalSource = true,
        )
        for (page in SettingsSubPage.entries) {
            assertTrue(
                "Missing SettingsSubPage '${page.automationPageId}' in merged TargetRegistry",
                targetRegistry.isKnownTarget(page.automationPageId),
            )
            val plan = UiNavigationPlanner.plan(
                snapshot = localSnapshot,
                targetId = page.automationPageId,
                targetRegistry = targetRegistry,
                navigationRegistry = navRegistry,
            )
            assertTrue("Production planner failed for '${page.automationPageId}': $plan", plan.ok && plan.reachable)
        }

        val representativeRoutes = listOf(
            "home" to emptyMap(),
            "library" to emptyMap(),
            "library.albums" to emptyMap(),
            "search" to emptyMap(),
            "player" to emptyMap(),
            "player.queue" to emptyMap(),
            "player.lyrics" to emptyMap(),
            "player.lyrics.share" to emptyMap(),
            "settings.appearance.theme_mode" to emptyMap(),
            "settings.hifi_dsp" to emptyMap(),
            "hifi_dsp.peq.add_band" to emptyMap(),
            "servers" to emptyMap(),
            "servers.plugin.detail" to mapOf("pluginId" to "demo"),
        )
        for ((targetId, args) in representativeRoutes) {
            val plan = UiNavigationPlanner.plan(
                snapshot = localSnapshot,
                targetId = targetId,
                args = args,
                targetRegistry = targetRegistry,
                navigationRegistry = navRegistry,
            )
            assertTrue("Production planner failed for '$targetId': $plan", plan.ok && plan.reachable)
        }

        val summary = renderConciseSummary(report1)
        assertTrue(summary.contains("Automation Target Consistency Summary"))
        println(summary)

        val reportOutPath = System.getProperty("weilox.automationReportOut")?.takeIf { it.isNotBlank() }
            ?: System.getenv("WEILOX_AUTOMATION_REPORT_OUT")?.takeIf { it.isNotBlank() }
        if (reportOutPath != null) {
            val outFile = File(reportOutPath)
            outFile.parentFile?.mkdirs()
            outFile.writeText(markdown1)
            assertFalse("Written automation consistency report must not be empty", outFile.readText().isEmpty())
        }
    }

    @Test
    fun counterexamplesCatchDuplicateMalformedCyclicAndUnregisteredTargets() {
        val badContributor = object : TargetCatalogContributor, NavigationNodeContributor {
            override val contributorId: String = "synthetic_bad"

            override fun targets(): List<UiTargetDescriptor> = listOf(
                UiTargetDescriptor(id = "synthetic.dup", category = "test", description = "first"),
                UiTargetDescriptor(id = "synthetic.dup", category = "test", description = "second"),
                UiTargetDescriptor(id = " Bad ID ", category = "test", description = "malformed"),
            )

            override fun edges(): List<NavigationNodeEdge> = listOf(
                NavigationNodeEdge(nodeId = "synthetic.orphan", parentId = "settings", entryAction = "scroll_to_target"),
                NavigationNodeEdge(nodeId = "synthetic.cycle_a", parentId = "synthetic.cycle_b", entryAction = "open"),
                NavigationNodeEdge(nodeId = "synthetic.cycle_b", parentId = "synthetic.cycle_a", entryAction = "open"),
            )
        }

        val uiScan = UiRegistrationScan(
            staticTargets = mapOf("synthetic.unregistered_button" to setOf("app/src/main/kotlin/SyntheticScreen.kt")),
            dynamicTargetTemplates = emptyMap(),
            staticOverlays = mapOf("synthetic.unregistered_sheet" to setOf("app/src/main/kotlin/SyntheticScreen.kt")),
        )

        val report = audit(
            builtInTargets = UiTargetCatalogSpec.ALL_TARGETS,
            targetContributors = setOf(badContributor),
            navContributors = setOf(badContributor),
            uiScan = uiScan,
        )

        assertTrue("Synthetic errors must trigger hasHardIntegrityErrors", report.hasHardIntegrityErrors)
        assertTrue(report.duplicateIdsInSingleContributor.contains("synthetic_bad:synthetic.dup"))
        assertTrue(report.malformedIds.any { it.contains(" Bad ID ") })
        assertTrue(report.invalidEdges.any { it.contains("synthetic.orphan") })
        assertTrue(report.cyclicEdges.isNotEmpty())
        assertTrue("synthetic.unregistered_button" in report.unregisteredStaticUiTargets)
        assertTrue("synthetic.unregistered_sheet" in report.unregisteredStaticUiOverlays)
    }
}
