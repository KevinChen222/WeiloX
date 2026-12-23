plugins {
    id("amplayer.android.library")
    id("amplayer.android.library.compose")
}

android {
    namespace = "com.amplayer.navidrome.core.liquidglass"
}

dependencies {
    api(projects.core.jelly)
    implementation(projects.core.common)
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.ui.graphics)
    api(libs.androidx.compose.foundation)
    api(libs.kyant.capsule)
    implementation(libs.kyant.backdrop)

    testImplementation(libs.junit)
}
