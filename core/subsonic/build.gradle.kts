plugins {
    id("amplayer.android.library")
    id("amplayer.android.hilt")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.amplayer.navidrome.core.subsonic"
}

dependencies {
    api(projects.core.model)
    api(projects.core.network)
    implementation(projects.core.common)
    implementation(projects.core.source)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.okhttp.tls)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
