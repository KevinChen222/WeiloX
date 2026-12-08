package com.amplayer.navidrome.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

@DisableCachingByDefault(because = "Fast in-memory verification of module dependency topology")
abstract class VerifyModuleBoundariesTask : DefaultTask() {

    @get:Input
    abstract val appliedPluginsByModule: MapProperty<String, List<String>>

    @get:Input
    abstract val projectDepsByModule: MapProperty<String, List<String>>

    @get:Input
    abstract val externalDepsByModule: MapProperty<String, List<String>>

    @TaskAction
    fun verify() {
        val plugins = appliedPluginsByModule.get()
        val projectDeps = projectDepsByModule.get()
        val externalDeps = externalDepsByModule.get()

        val violations = ModuleBoundaryRules.validate(
            appliedPluginsByModule = plugins,
            projectDepsByModule = projectDeps,
            externalDepsByModule = externalDeps,
        )

        if (violations.isNotEmpty()) {
            val details = violations.joinToString(separator = "\n") { "  - $it" }
            throw GradleException(
                "Module boundary verification failed with ${violations.size} violation(s):\n$details",
            )
        }

        logger.lifecycle(
            "Verified module boundaries across ${plugins.size} modules (0 violations, 0 cycles).",
        )
    }
}
