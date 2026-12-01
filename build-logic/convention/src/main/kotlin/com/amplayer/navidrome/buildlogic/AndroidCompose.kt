package com.amplayer.navidrome.buildlogic

import com.android.build.api.dsl.CommonExtension
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.jetbrains.kotlin.compose.compiler.gradle.ComposeCompilerGradlePluginExtension

internal fun Project.configureAndroidCompose(
    commonExtension: CommonExtension<*, *, *, *, *, *>,
) {
    commonExtension.apply {
        buildFeatures {
            compose = true
        }
    }

    dependencies {
        val bom = libs.findLibrary("androidx-compose-bom").get()
        add("implementation", platform(bom))
        add("androidTestImplementation", platform(bom))
    }

    extensions.configure<ComposeCompilerGradlePluginExtension> {
        // Strong Skipping Mode is enabled by default in Kotlin 2.0.20+ Compose Compiler.
        stabilityConfigurationFiles.add(
            rootProject.layout.projectDirectory.file("compose_stability_config.conf"),
        )

        val enableReports = providers.gradleProperty("composeCompilerReports")
            .map(String::toBoolean)
            .orElse(false)
        if (enableReports.get()) {
            val outputDir = layout.buildDirectory.dir("compose_compiler")
            reportsDestination.set(outputDir)
            metricsDestination.set(outputDir)
        }
    }
}
