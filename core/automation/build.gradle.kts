plugins {
    id("amplayer.android.library")
    id("amplayer.android.hilt")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.amplayer.navidrome.core.automation"

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    api(projects.core.common)
    implementation(projects.core.model)
    implementation(projects.core.source)

    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
