import com.amplayer.navidrome.buildlogic.libs
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

class AndroidHiltConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.google.devtools.ksp")
            pluginManager.apply("com.google.dagger.hilt.android")

            val kotlinMetadata = libs.findLibrary("kotlin-metadata-jvm").get()
            dependencies {
                add("implementation", libs.findLibrary("hilt-android").get())
                add("ksp", libs.findLibrary("hilt-compiler").get())
                add("ksp", kotlinMetadata)
            }

            // Ensure Hilt's javac aggregation processor (hiltJavaCompile*) also sees the
            // Kotlin 2.3.x kotlin-metadata-jvm version matching the project's Kotlin compiler.
            val kotlinVersion = libs.findVersion("kotlin").get().requiredVersion
            configurations.configureEach {
                resolutionStrategy.force("org.jetbrains.kotlin:kotlin-metadata-jvm:$kotlinVersion")
            }
        }
    }
}
