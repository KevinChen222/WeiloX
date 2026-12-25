plugins {
    id("amplayer.android.library")
    id("amplayer.android.hilt")
}

android {
    namespace = "com.amplayer.navidrome.core.playback"

    // AGP compiles the vendored 1.11.1 classes from src/main/java and consumes
    // the prebuilt shared libraries from src/main/jniLibs for every variant.
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro", "third_party/ffmpeg/consumer-rules.pro")
    }
}

dependencies {
    // Strictly UI-free playback engine (no Compose dependency)
    api(projects.core.model)
    api(projects.core.source)
    implementation(projects.core.common)
    implementation(projects.core.network)
    implementation(projects.core.subsonic)
    api(projects.core.database)
    implementation(project(":core:media-container"))
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.database)
    implementation(libs.media3.common)
    // Media3's Guava dependency excludes this compile-time annotation artifact.
    compileOnly("org.checkerframework:checker-qual:3.43.0")
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
