plugins {
    id("amplayer.module.boundaries")
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.room) apply false
    alias(libs.plugins.aboutlibraries) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
}

val verifyJvm = tasks.register("verifyJvm") {
    group = "verification"
    description = "Runs module boundary checks and JVM unit tests across all Android application/library and pure JVM modules."
    dependsOn("verifyModuleBoundaries")
}

subprojects {
    pluginManager.withPlugin("com.android.application") {
        verifyJvm.configure { dependsOn("${this@subprojects.path}:testDebugUnitTest") }
    }
    pluginManager.withPlugin("com.android.library") {
        verifyJvm.configure { dependsOn("${this@subprojects.path}:testDebugUnitTest") }
    }
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        verifyJvm.configure { dependsOn("${this@subprojects.path}:test") }
    }
}
