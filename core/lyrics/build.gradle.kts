plugins {
    id("amplayer.android.library")
    id("amplayer.android.hilt")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.amplayer.navidrome.core.lyrics"
}

dependencies {
    // Strictly UI-free lyrics data, parser, provider, and cache engine (no Compose dependency)
    api(projects.core.model)
    implementation(projects.core.source)
    implementation(projects.core.network)
    implementation(projects.core.subsonic)
    implementation(projects.core.database)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
