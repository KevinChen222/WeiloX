import com.amplayer.navidrome.buildlogic.AndroidSdkConfig
import com.amplayer.navidrome.buildlogic.configureKotlinAndroid
import com.android.build.gradle.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            pluginManager.apply("com.android.library")
            pluginManager.apply("org.jetbrains.kotlin.android")

            extensions.configure<LibraryExtension> {
                configureKotlinAndroid(this)
                defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                testOptions.targetSdk = AndroidSdkConfig.TARGET_SDK
                lint {
                    targetSdk = AndroidSdkConfig.TARGET_SDK
                    lintConfig = rootProject.file("lint.xml")
                }
            }
        }
    }
}
