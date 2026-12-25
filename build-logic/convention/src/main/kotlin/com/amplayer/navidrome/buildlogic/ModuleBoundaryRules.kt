package com.amplayer.navidrome.buildlogic

internal data class ModuleBoundaryRule(
    val modulePath: String,
    val requiredPlugins: Set<String> = emptySet(),
    val forbiddenPlugins: Set<String> = emptySet(),
    val allowedProjectDeps: Set<String>,
    val forbiddenExternalPrefixes: Set<String> = emptySet(),
    val allowKyantBackdrop: Boolean = false,
)

internal object ModuleBoundaryRules {

    const val KYANT_BACKDROP_COORDINATE: String = "io.github.kyant0:backdrop"

    val TRACKED_PLUGINS: List<String> = listOf(
        "com.android.application",
        "com.android.library",
        "com.android.test",
        "org.jetbrains.kotlin.jvm",
        "org.jetbrains.kotlin.android",
        "org.jetbrains.kotlin.plugin.compose",
        "com.google.dagger.hilt.android",
        "amplayer.android.application",
        "amplayer.android.application.compose",
        "amplayer.android.library",
        "amplayer.android.library.compose",
        "amplayer.android.hilt",
        "amplayer.jvm.library",
    )

    val PRODUCTION_CONFIGURATION_NAMES: Set<String> = setOf(
        "api",
        "implementation",
        "compileOnly",
        "runtimeOnly",
        "debugApi",
        "debugImplementation",
        "debugCompileOnly",
        "debugRuntimeOnly",
        "releaseApi",
        "releaseImplementation",
        "releaseCompileOnly",
        "releaseRuntimeOnly",
    )

    private val ANDROID_PLUGINS: Set<String> = setOf(
        "com.android.application",
        "com.android.library",
        "com.android.test",
        "org.jetbrains.kotlin.android",
    )

    private val COMPOSE_PLUGINS: Set<String> = setOf(
        "org.jetbrains.kotlin.plugin.compose",
        "amplayer.android.application.compose",
        "amplayer.android.library.compose",
    )

    private val HILT_PLUGINS: Set<String> = setOf(
        "com.google.dagger.hilt.android",
        "amplayer.android.hilt",
    )

    private val PURE_JVM_FORBIDDEN_PLUGINS: Set<String> =
        ANDROID_PLUGINS + COMPOSE_PLUGINS + HILT_PLUGINS

    private val PURE_JVM_FORBIDDEN_EXTERNAL: Set<String> = setOf(
        "com.android.",
        "androidx.",
        "com.google.dagger:",
        "io.coil-kt",
        "io.github.kyant0:",
        "io.github.feice11:",
        "com.squareup.okhttp3:",
    )

    private val NO_COMPOSE_FORBIDDEN_EXTERNAL: Set<String> = setOf(
        "androidx.compose:",
        "androidx.compose.",
        "io.coil-kt",
        "io.github.kyant0:",
        "io.github.feice11:",
    )

    private val ALL_CORE_MODULES: Set<String> = setOf(
        ":core:common",
        ":core:automation",
        ":core:model",
        ":core:source",
        ":core:plugin-runtime",
        ":core:recommendations",
        ":core:media-container",
        ":core:jelly",
        ":core:network",
        ":core:subsonic",
        ":core:database",
        ":core:playback",
        ":core:liquidglass",
        ":core:liquidmenu",
        ":core:designsystem-am",
        ":core:miniplayer",
        ":core:contextmenu",
        ":core:local-scanner",
        ":core:lyrics",
        ":core:lyrics-ui",
    )

    val RULES_BY_MODULE: Map<String, ModuleBoundaryRule> = listOf(
        ModuleBoundaryRule(
            modulePath = ":core:model",
            requiredPlugins = setOf("org.jetbrains.kotlin.jvm"),
            forbiddenPlugins = PURE_JVM_FORBIDDEN_PLUGINS,
            allowedProjectDeps = emptySet(),
            forbiddenExternalPrefixes = PURE_JVM_FORBIDDEN_EXTERNAL,
        ),
        ModuleBoundaryRule(
            modulePath = ":core:source",
            requiredPlugins = setOf("org.jetbrains.kotlin.jvm"),
            forbiddenPlugins = PURE_JVM_FORBIDDEN_PLUGINS,
            allowedProjectDeps = setOf(":core:model"),
            forbiddenExternalPrefixes = PURE_JVM_FORBIDDEN_EXTERNAL,
        ),
        ModuleBoundaryRule(
            modulePath = ":core:plugin-runtime",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = COMPOSE_PLUGINS,
            allowedProjectDeps = setOf(":core:model", ":core:source", ":core:common", ":core:network"),
            forbiddenExternalPrefixes = NO_COMPOSE_FORBIDDEN_EXTERNAL + setOf(
                "androidx.room:",
                "androidx.media3:",
            ),
        ),
        ModuleBoundaryRule(
            modulePath = ":core:media-container",
            requiredPlugins = setOf("org.jetbrains.kotlin.jvm"),
            forbiddenPlugins = PURE_JVM_FORBIDDEN_PLUGINS,
            allowedProjectDeps = emptySet(),
            forbiddenExternalPrefixes = PURE_JVM_FORBIDDEN_EXTERNAL,
        ),
        ModuleBoundaryRule(
            modulePath = ":core:recommendations",
            requiredPlugins = setOf("org.jetbrains.kotlin.jvm"),
            forbiddenPlugins = PURE_JVM_FORBIDDEN_PLUGINS,
            allowedProjectDeps = setOf(":core:model"),
            forbiddenExternalPrefixes = PURE_JVM_FORBIDDEN_EXTERNAL,
        ),
        ModuleBoundaryRule(
            modulePath = ":core:common",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = COMPOSE_PLUGINS,
            allowedProjectDeps = emptySet(),
            forbiddenExternalPrefixes = NO_COMPOSE_FORBIDDEN_EXTERNAL + setOf(
                "androidx.room:",
                "androidx.media3:",
                "com.squareup.okhttp3:",
            ),
        ),
        ModuleBoundaryRule(
            modulePath = ":core:automation",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = COMPOSE_PLUGINS,
            allowedProjectDeps = setOf(":core:model", ":core:source", ":core:common"),
            forbiddenExternalPrefixes = NO_COMPOSE_FORBIDDEN_EXTERNAL + setOf(
                "androidx.room:",
                "androidx.media3:",
                "com.squareup.okhttp3:",
            ),
        ),
        ModuleBoundaryRule(
            modulePath = ":core:jelly",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = HILT_PLUGINS,
            allowedProjectDeps = setOf(":core:common"),
            forbiddenExternalPrefixes = setOf(
                "com.google.dagger:",
                "androidx.compose.material3:",
                "io.coil-kt",
                "io.github.kyant0:",
                "io.github.feice11:",
                "androidx.room:",
                "androidx.media3:",
                "com.squareup.okhttp3:",
            ),
        ),
        ModuleBoundaryRule(
            modulePath = ":core:liquidglass",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = HILT_PLUGINS,
            allowedProjectDeps = setOf(":core:jelly", ":core:common"),
            forbiddenExternalPrefixes = setOf(
                "com.google.dagger:",
                "androidx.compose.material3:",
                "io.coil-kt",
                "dev.chrisbanes.haze:",
                "io.github.feice11:",
                "androidx.room:",
                "androidx.media3:",
                "com.squareup.okhttp3:",
            ),
            allowKyantBackdrop = true,
        ),
        ModuleBoundaryRule(
            modulePath = ":core:liquidmenu",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = HILT_PLUGINS,
            allowedProjectDeps = setOf(":core:liquidglass", ":core:common"),
            forbiddenExternalPrefixes = setOf(
                "com.google.dagger:",
                "androidx.compose.material3:",
                "io.coil-kt",
                "io.github.feice11:",
                "androidx.room:",
                "androidx.media3:",
                "com.squareup.okhttp3:",
            ),
        ),
        ModuleBoundaryRule(
            modulePath = ":core:network",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = COMPOSE_PLUGINS,
            allowedProjectDeps = setOf(":core:model", ":core:source", ":core:common"),
            forbiddenExternalPrefixes = NO_COMPOSE_FORBIDDEN_EXTERNAL + setOf(
                "androidx.room:",
                "androidx.media3:",
            ),
        ),
        ModuleBoundaryRule(
            modulePath = ":core:subsonic",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = COMPOSE_PLUGINS,
            allowedProjectDeps = setOf(":core:model", ":core:source", ":core:common", ":core:network"),
            forbiddenExternalPrefixes = NO_COMPOSE_FORBIDDEN_EXTERNAL + setOf(
                "androidx.room:",
                "androidx.media3:",
            ),
        ),
        ModuleBoundaryRule(
            modulePath = ":core:database",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = COMPOSE_PLUGINS,
            allowedProjectDeps = setOf(":core:model", ":core:source", ":core:network", ":core:subsonic", ":core:common"),
            forbiddenExternalPrefixes = NO_COMPOSE_FORBIDDEN_EXTERNAL + setOf("androidx.media3:"),
        ),
        ModuleBoundaryRule(
            modulePath = ":core:playback",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = COMPOSE_PLUGINS,
            allowedProjectDeps = setOf(
                ":core:model",
                ":core:source",
                ":core:network",
                ":core:subsonic",
                ":core:database",
                ":core:media-container",
                ":core:common",
            ),
            forbiddenExternalPrefixes = NO_COMPOSE_FORBIDDEN_EXTERNAL,
        ),
        ModuleBoundaryRule(
            modulePath = ":core:lyrics",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = COMPOSE_PLUGINS,
            allowedProjectDeps = setOf(":core:model", ":core:source", ":core:network", ":core:subsonic", ":core:database", ":core:common"),
            forbiddenExternalPrefixes = NO_COMPOSE_FORBIDDEN_EXTERNAL + setOf("androidx.media3:"),
        ),
        ModuleBoundaryRule(
            modulePath = ":core:local-scanner",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = COMPOSE_PLUGINS,
            allowedProjectDeps = setOf(
                ":core:model",
                ":core:database",
                ":core:lyrics",
                ":core:media-container",
                ":core:common",
            ),
            forbiddenExternalPrefixes = NO_COMPOSE_FORBIDDEN_EXTERNAL + setOf("androidx.media3:"),
        ),
        ModuleBoundaryRule(
            modulePath = ":core:designsystem-am",
            requiredPlugins = setOf("com.android.library"),
            allowedProjectDeps = setOf(
                ":core:model",
                ":core:source",
                ":core:liquidglass",
                ":core:network",
                ":core:media-container",
                ":core:common",
            ),
            forbiddenExternalPrefixes = setOf("androidx.room:", "androidx.media3:"),
        ),
        ModuleBoundaryRule(
            modulePath = ":core:miniplayer",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = HILT_PLUGINS,
            allowedProjectDeps = setOf(":core:designsystem-am", ":core:common"),
            forbiddenExternalPrefixes = setOf(
                "com.google.dagger:",
                "androidx.room:",
                "androidx.media3:",
                "com.squareup.okhttp3:",
            ),
        ),
        ModuleBoundaryRule(
            modulePath = ":core:contextmenu",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = HILT_PLUGINS,
            allowedProjectDeps = setOf(":core:liquidmenu", ":core:designsystem-am", ":core:common"),
            forbiddenExternalPrefixes = setOf(
                "com.google.dagger:",
                "androidx.room:",
                "androidx.media3:",
                "com.squareup.okhttp3:",
            ),
        ),
        ModuleBoundaryRule(
            modulePath = ":core:lyrics-ui",
            requiredPlugins = setOf("com.android.library"),
            forbiddenPlugins = HILT_PLUGINS,
            allowedProjectDeps = setOf(":core:model", ":core:designsystem-am", ":core:common"),
            forbiddenExternalPrefixes = setOf(
                "com.google.dagger:",
                "androidx.room:",
                "androidx.media3:",
                "com.squareup.okhttp3:",
            ),
        ),
        ModuleBoundaryRule(
            modulePath = ":app",
            requiredPlugins = setOf("com.android.application"),
            allowedProjectDeps = ALL_CORE_MODULES,
        ),
        ModuleBoundaryRule(
            modulePath = ":benchmark",
            requiredPlugins = setOf("com.android.test"),
            allowedProjectDeps = emptySet(),
        ),
    ).associateBy { it.modulePath }

    fun validate(
        appliedPluginsByModule: Map<String, List<String>>,
        projectDepsByModule: Map<String, List<String>>,
        externalDepsByModule: Map<String, List<String>>,
    ): List<String> {
        val violations = mutableListOf<String>()
        val modules = appliedPluginsByModule.keys.sorted()

        for (modulePath in modules) {
            val rule = RULES_BY_MODULE[modulePath]
            if (rule == null) {
                violations += "$modulePath has no registered boundary rule in ModuleBoundaryRules"
                continue
            }

            val appliedPlugins = appliedPluginsByModule[modulePath].orEmpty().toSet()
            val projectDeps = projectDepsByModule[modulePath].orEmpty()
            val externalDeps = externalDepsByModule[modulePath].orEmpty()

            for (requiredPlugin in rule.requiredPlugins.sorted()) {
                if (requiredPlugin !in appliedPlugins) {
                    violations += "$modulePath must apply required plugin '$requiredPlugin'"
                }
            }

            for (forbiddenPlugin in rule.forbiddenPlugins.sorted()) {
                if (forbiddenPlugin in appliedPlugins) {
                    violations += "$modulePath must not apply forbidden plugin '$forbiddenPlugin'"
                }
            }

            for (dep in projectDeps) {
                if (dep !in rule.allowedProjectDeps) {
                    violations += "$modulePath must not depend on project '$dep' (allowed: ${rule.allowedProjectDeps.sorted()})"
                }
            }

            for (coord in externalDeps) {
                if (!rule.allowKyantBackdrop && coord == KYANT_BACKDROP_COORDINATE) {
                    violations += "$modulePath must not depend directly on '$KYANT_BACKDROP_COORDINATE' (only :core:liquidglass may wrap it)"
                }
                val matchedPrefix = rule.forbiddenExternalPrefixes.firstOrNull { coord.startsWith(it) }
                if (matchedPrefix != null) {
                    violations += "$modulePath must not depend on forbidden external artifact '$coord' (blocked prefix '$matchedPrefix')"
                }
            }
        }

        violations += detectCycles(projectDepsByModule)
        return violations
    }

    private fun detectCycles(projectDepsByModule: Map<String, List<String>>): List<String> {
        val color = mutableMapOf<String, Int>() // 0 = unvisited, 1 = visiting, 2 = visited
        val stack = ArrayList<String>()
        val cycles = mutableListOf<String>()

        fun dfs(node: String) {
            color[node] = 1
            stack.add(node)
            for (next in projectDepsByModule[node].orEmpty().sorted()) {
                when (color[next] ?: 0) {
                    0 -> dfs(next)
                    1 -> {
                        val cycleStart = stack.indexOf(next)
                        if (cycleStart >= 0) {
                            val cyclePath = (stack.subList(cycleStart, stack.size) + next).joinToString(" -> ")
                            cycles += "Circular module dependency detected: $cyclePath"
                        }
                    }
                }
            }
            stack.removeAt(stack.lastIndex)
            color[node] = 2
        }

        for (modulePath in projectDepsByModule.keys.sorted()) {
            if ((color[modulePath] ?: 0) == 0) {
                dfs(modulePath)
            }
        }
        return cycles
    }
}
