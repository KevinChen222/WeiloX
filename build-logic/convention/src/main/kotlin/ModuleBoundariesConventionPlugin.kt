import com.amplayer.navidrome.buildlogic.ModuleBoundaryRules
import com.amplayer.navidrome.buildlogic.VerifyModuleBoundariesTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.ProjectDependency

class ModuleBoundariesConventionPlugin : Plugin<Project> {

    override fun apply(target: Project) {
        require(target == target.rootProject) {
            "Plugin 'amplayer.module.boundaries' must be applied to the root project."
        }

        val verifyTask = target.tasks.register(
            "verifyModuleBoundaries",
            VerifyModuleBoundariesTask::class.java,
        ) {
            group = "verification"
            description = "Verifies module dependency topology, pure-JVM/0-Compose isolation, and cycle-free boundaries."
        }

        target.gradle.projectsEvaluated {
            val leafModules = target.subprojects
                .filter { it.subprojects.isEmpty() }
                .sortedBy { it.path }

            val pluginsSnapshot = linkedMapOf<String, List<String>>()
            val projectDepsSnapshot = linkedMapOf<String, List<String>>()
            val externalDepsSnapshot = linkedMapOf<String, List<String>>()

            for (module in leafModules) {
                pluginsSnapshot[module.path] = ModuleBoundaryRules.TRACKED_PLUGINS
                    .filter { pluginId -> module.pluginManager.hasPlugin(pluginId) }
                    .sorted()

                val productionConfigs = module.configurations
                    .filter { config -> config.name in ModuleBoundaryRules.PRODUCTION_CONFIGURATION_NAMES }

                projectDepsSnapshot[module.path] = productionConfigs
                    .flatMap { config -> config.dependencies.withType(ProjectDependency::class.java) }
                    .map { dep -> dep.path }
                    .distinct()
                    .sorted()

                externalDepsSnapshot[module.path] = productionConfigs
                    .flatMap { config -> config.dependencies.withType(ExternalModuleDependency::class.java) }
                    .mapNotNull { dep ->
                        val group = dep.group?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        "$group:${dep.name}"
                    }
                    .distinct()
                    .sorted()
            }

            verifyTask.configure {
                appliedPluginsByModule.set(pluginsSnapshot)
                projectDepsByModule.set(projectDepsSnapshot)
                externalDepsByModule.set(externalDepsSnapshot)
            }
        }
    }
}
