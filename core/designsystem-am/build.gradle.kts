plugins {
    id("amplayer.android.library")
    id("amplayer.android.library.compose")
    id("amplayer.android.hilt")
}

android {
    namespace = "com.amplayer.navidrome.core.designsystem"
}

dependencies {
    implementation(projects.core.common)
    api(projects.core.model)
    api(projects.core.liquidglass)
    implementation(projects.core.subsonic)
    implementation(project(":core:media-container"))
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.ui.graphics)
    api(libs.androidx.compose.foundation)
    api(libs.androidx.lifecycle.runtime.compose)
    api(libs.kotlinx.collections.immutable)
    api(libs.kyant.capsule)
    api(libs.mochi.compose)
    api(libs.mochi.icons)
    implementation(libs.mochi.ios)
    api(libs.coil.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.coil.network.okhttp)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
}
