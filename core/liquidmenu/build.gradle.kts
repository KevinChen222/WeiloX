plugins {
    id("amplayer.android.library")
    id("amplayer.android.library.compose")
}

android {
    namespace = "com.amplayer.navidrome.core.liquidmenu"
}

dependencies {
    api(projects.core.liquidglass)
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.ui.graphics)
    api(libs.androidx.compose.foundation)
    api("androidx.compose.runtime:runtime")
    api("androidx.compose.animation:animation")
    api(libs.kyant.capsule)

    testImplementation(libs.junit)
}
